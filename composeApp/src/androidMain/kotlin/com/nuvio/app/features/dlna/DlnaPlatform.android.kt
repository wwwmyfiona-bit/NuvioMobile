package com.nuvio.app.features.dlna

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * androidMain 的 DLNA 实现：SSDP M-SEARCH 发现 MediaRenderer，AVTransport SOAP 控制推流。
 * 推流地址回环改写（FIX-DLNA-LAN-20261228）：媒体/字幕 URL 里的 127.0.0.1 在推流时运行时探测
 * 手机的局域网 IPv4 改写——OpenList(5244) 局域网可达则直连 /p，不可达则走 nuvio115 7001 中继
 * /relay/p（OpenList 只绑回环时不要放开 5244）；都不通如实提示。字幕作为第二个 res 资源写进
 * DIDL-Lite，mime 按 protocolInfo 规范给（srt→text/srt，vtt→text/vtt）；视频 mime 按扩展名。
 */
actual object DlnaPlatform {
    private const val ST_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
    private const val RELAY_PORT = 7001
    private const val OPENLIST_PORT = 5244
    private val xmlTag = Regex("<([A-Za-z0-9:]+)>([^<]+)</\\1>")

    /** 缓存一次局域网 IPv4（投屏会话内复用；换网重进对话框会重新探测）。 */
    private var cachedLanIp: String? = null

    /** 运行时探测本机局域网 IPv4：优先 wlan/eth，跳过回环、下行点对点（tun/vpn）与虚拟网卡。 */
    private fun resolveLanIpv4(): String? {
        cachedLanIp?.let { return it }
        var fallback: String? = null
        runCatching {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback || nif.isVirtual || nif.isPointToPoint) continue
                val name = nif.name.lowercase()
                for (addr in nif.inetAddresses) {
                    if (addr !is java.net.Inet4Address || !addr.isSiteLocalAddress) continue
                    val ip = addr.hostAddress ?: continue
                    if (name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap")) {
                        cachedLanIp = ip
                        return ip
                    }
                    if (fallback == null) fallback = ip
                }
            }
        }
        return fallback?.also { cachedLanIp = it }
    }

    private fun isLoopbackHost(host: String): Boolean =
        host == "localhost" || host == "::1" || host.startsWith("127.")

    /** 短连接探测手机自己的 <ip>:<port> 在局域网侧是否可达（OpenList 只绑回环时对 LAN IP 连接会拒绝）。 */
    private fun probeTcp(ip: String, port: Int, timeoutMs: Int = 900): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(ip, port), timeoutMs)
            true
        }
    }.getOrDefault(false)

    /**
     * 回环改写：127.0.0.1/localhost → 局域网 IP；5244 局域网可达保持，否则若 7001 中继可达
     * 则把 /p 路径改为 /relay/p（中继透传 query 里的 sign）。返回 (改写后URL, 提示或null)。
     */
    private suspend fun rewriteLoopbackUrl(url: String): Pair<String, String?> = withContext(Dispatchers.IO) {
        val parsed = runCatching { URL(url) }.getOrNull()
            ?: return@withContext url to "推流地址无法解析，按原样发送"
        val host = parsed.host ?: return@withContext url to null
        if (!isLoopbackHost(host)) return@withContext url to null

        val lanIp = resolveLanIpv4()
            ?: return@withContext url to "手机未探测到局域网 IPv4（未连 Wi-Fi？），推流地址仍是回环地址，电视无法访问"
        val path = parsed.path ?: "/"
        val query = parsed.query
        val openlistReachable = probeTcp(lanIp, OPENLIST_PORT)
        val rewritten: String
        val note: String?
        if (openlistReachable) {
            // OpenList 绑定了局域网：直连 /p（禁 /d 直链——115 CDN 403 已实证）
            rewritten = "http://$lanIp:$OPENLIST_PORT$path" + (query?.let { "?$it" } ?: "")
            note = null
        } else if (probeTcp(lanIp, RELAY_PORT)) {
            // 5244 只绑回环：走 nuvio115 7001 中继 /relay/p（不放开 5244）
            rewritten = "http://$lanIp:$RELAY_PORT/relay$path" + (query?.let { "?$it" } ?: "")
            note = null
        } else {
            rewritten = "http://$lanIp:$OPENLIST_PORT$path" + (query?.let { "?$it" } ?: "")
            note = "局域网侧 5244 与 7001 中继均探测不可达，仍按 $lanIp:$OPENLIST_PORT 构造，播放大概率失败"
        }
        rewritten to note
    }

    /** DIDL res 的 protocolInfo mime 按扩展名给规范值。 */
    private fun videoMime(url: String): String {
        val ext = url.substringBefore('?').substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "avi" -> "video/x-msvideo"
            "ts", "m2ts" -> "video/mp2t"
            "mov" -> "video/quicktime"
            "flv" -> "video/x-flv"
            "wmv" -> "video/x-ms-wmv"
            "webm" -> "video/webm"
            else -> "video/mpeg"
        }
    }

    private fun subtitleMime(url: String): String {
        val ext = url.substringBefore('?').substringAfterLast('.', "").lowercase()
        return when (ext) {
            "vtt" -> "text/vtt"
            else -> "text/srt"
        }
    }

    /** Play/SetAVTransportURI 失败原因：HTTP 状态 + SOAP faultstring + UPnPError code/description。 */
    private fun describeFault(action: String, status: Int, bodyText: String): String {
        val faultstring = Regex("<faultstring>([^<]+)</faultstring>", RegexOption.IGNORE_CASE)
            .find(bodyText)?.groupValues?.get(1)?.trim()
        val errorCode = Regex("<errorCode>([^<]+)</errorCode>", RegexOption.IGNORE_CASE)
            .find(bodyText)?.groupValues?.get(1)?.trim()
        val errorDescription = Regex("<errorDescription>([^<]+)</errorDescription>", RegexOption.IGNORE_CASE)
            .find(bodyText)?.groupValues?.get(1)?.trim()
        val details = listOfNotNull(
            faultstring?.let { "SOAP fault: $it" },
            errorCode?.let { "UPnPError $it" + (errorDescription?.let { desc -> "（$desc）" } ?: "") },
        )
        return "$action 失败 HTTP $status" + if (details.isEmpty()) "" else "；" + details.joinToString("；")
    }

    actual suspend fun discover(timeoutMs: Long): List<DlnaRenderer> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, DlnaRenderer>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 800
                val search = buildString {
                    append("M-SEARCH * HTTP/1.1\r\n")
                    append("HOST: 239.255.255.250:1900\r\n")
                    append("ST: $ST_RENDERER\r\n")
                    append("MAN: \"ssdp:discover\"\r\n")
                    append("MX: 2\r\n\r\n")
                }.toByteArray(StandardCharsets.UTF_8)
                val group = InetAddress.getByName("239.255.255.250")
                repeat(2) { socket.send(DatagramPacket(search, search.size, group, 1900)) }
                val buffer = ByteArray(4096)
                val deadline = System.currentTimeMillis() + timeoutMs
                val locations = mutableSetOf<String>()
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val text = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                        val location = Regex("LOCATION:\\s*(\\S+)", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)
                        if (location != null && ST_RENDERER in text) locations += location
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                }
                for (location in locations) {
                    runCatching { parseRenderer(location) }.getOrNull()?.let { renderer ->
                        found.putIfAbsent(renderer.controlUrl, renderer)
                    }
                }
            }
        }
        found.values.toList()
    }

    private fun parseRenderer(location: String): DlnaRenderer {
        val xml = location.let { url ->
            URL(url).openStream().use { stream -> stream.readBytes().toString(StandardCharsets.UTF_8) }
        }
        val friendly = xmlTag.findAll(xml)
            .firstOrNull { it.groupValues[1].endsWith("friendlyName") }
            ?.groupValues?.get(2)?.trim().orEmpty()
        // AVTransport 控制地址：找 serviceType 为 AVTransport 的 service 块里的 controlURL。
        val serviceBlocks = Regex("<service>(.*?)</service>", RegexOption.DOT_MATCHES_ALL).findAll(xml)
        var controlUrl = ""
        for (block in serviceBlocks) {
            val blockText = block.groupValues[1]
            if ("AVTransport" in blockText) {
                controlUrl = xmlTag.findAll(blockText)
                    .firstOrNull { it.groupValues[1].endsWith("controlURL") }
                    ?.groupValues?.get(2)?.trim().orEmpty()
                if (controlUrl.isNotEmpty()) break
            }
        }
        if (controlUrl.isNotEmpty() && !controlUrl.startsWith("http")) {
            val url = URL(location)
            controlUrl = "${url.protocol}://${url.host}:${url.port}" + (if (controlUrl.startsWith("/")) "" else "/") + controlUrl
        }
        return DlnaRenderer(
            friendlyName = friendly.ifBlank { location },
            controlUrl = controlUrl,
            location = location,
        )
    }

    private suspend fun soap(controlUrl: String, action: String, bodyXml: String): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val envelope = buildString {
                append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
                append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
                append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">")
                append("<s:Body>$bodyXml</s:Body></s:Envelope>")
            }
            val response = com.nuvio.app.features.addons.httpRequestRaw(
                method = "POST",
                url = controlUrl,
                headers = mapOf(
                    "SOAPACTION" to "\"urn:schemas-upnp-org:service:AVTransport:1#$action\"",
                    "Content-Type" to "text/xml; charset=\"utf-8\"",
                ),
                body = envelope,
            )
            response.status to response.body
        }

    actual suspend fun setAvTransport(
        controlUrl: String,
        mediaUrl: String,
        title: String,
        subtitleUrl: String?,
    ): String? {
        // 回环改写：媒体与字幕同样处理；探测提示拼进失败/成功文案
        val (mediaUrlLan, mediaNote) = rewriteLoopbackUrl(mediaUrl)
        val (subtitleUrlLan, subtitleNote) = subtitleUrl?.takeIf { it.isNotBlank() }
            ?.let { rewriteLoopbackUrl(it) } ?: (null to null)
        val notes = listOfNotNull(mediaNote, subtitleNote)

        val escapedTitle = title.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val escapedUri = mediaUrlLan.replace("&", "&amp;").replace("<", "&lt;")
        val subtitleRes = subtitleUrlLan?.let { sub ->
            val escaped = sub.replace("&", "&amp;").replace("<", "&lt;")
            "<res protocolInfo=\"http-get:*:${subtitleMime(sub)}:*\">$escaped</res>"
        }.orEmpty()
        val didl = buildString {
            append("&lt;DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
            append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" ")
            append("xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\"&gt;")
            append("&lt;item id=\"nuvio115\" parentID=\"0\" restricted=\"1\"&gt;")
            append("&lt;dc:title&gt;").append(escapedTitle).append("&lt;/dc:title&gt;")
            append("&lt;upnp:class&gt;object.item.videoItem&lt;/upnp:class&gt;")
            append("&lt;res protocolInfo=\"http-get:*:").append(videoMime(mediaUrlLan)).append(":*\"&gt;")
            append(escapedUri)
            append("&lt;/res&gt;")
            if (subtitleRes.isNotEmpty()) append(subtitleRes.replace("&", "&amp;"))
            append("&lt;/item&gt;&lt;/DIDL-Lite&gt;")
        }
        val body = "<u:SetAVTransportURI xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
            "<InstanceID>0</InstanceID><CurrentURI>$escapedUri</CurrentURI>" +
            "<CurrentURIMetaData>$didl</CurrentURIMetaData></u:SetAVTransportURI>"
        val (status, bodyText) = soap(controlUrl, "SetAVTransportURI", body)
        if (status in 200..299 && "UPnPError" !in bodyText) {
            return if (notes.isEmpty()) null else "推流已发送；" + notes.joinToString("；")
        }
        val fault = describeFault("SetAVTransportURI", status, bodyText)
        return "推流失败：$fault" + if (notes.isEmpty()) "" else "；" + notes.joinToString("；")
    }

    actual suspend fun transportCommand(controlUrl: String, action: String): String? {
        // 注意：原实现 Play 分支缺闭合标签（else "" + "</u:$action>" 优先级问题）——修掉
        val inner = if (action == "Play") "<Speed>1</Speed>" else ""
        val body = "<u:$action xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
            "<InstanceID>0</InstanceID>$inner</u:$action>"
        val (status, bodyText) = soap(controlUrl, action, body)
        if (status in 200..299 && "UPnPError" !in bodyText) return null
        return describeFault(action, status, bodyText)
    }

    actual suspend fun seek(controlUrl: String, positionSeconds: Long): String? {
        val target = formatDuration(positionSeconds)
        val body = "<u:Seek xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID>" +
            "<Unit>REL_TIME</Unit><Target>$target</Target></u:Seek>"
        val (status, _) = soap(controlUrl, "Seek", body)
        if (status in 200..299) return null
        return "Seek 失败：HTTP $status（部分渲染器不支持）"
    }

    actual suspend fun positionInfo(controlUrl: String): Pair<Long, Long>? = withContext(Dispatchers.IO) {
        val body = "<u:GetPositionInfo xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID></u:GetPositionInfo>"
        val (_, bodyText) = soap(controlUrl, "GetPositionInfo", body)
        val position = bodyText.extractTime("RelTime")
        val duration = bodyText.extractTime("TrackDuration")
        if (position == null && duration == null) null else (position ?: 0L) to (duration ?: 0L)
    }

    private fun String.extractTime(tag: String): Long? {
        val value = Regex("<$tag>([^<]+)</$tag>").find(this)?.groupValues?.get(1) ?: return null
        val parts = value.split(":")
        if (parts.size != 3) return null
        val hours = parts[0].toLongOrNull() ?: return null
        val minutes = parts[1].toLongOrNull() ?: return null
        val seconds = parts[2].toLongOrNull() ?: return null
        return hours * 3600 + minutes * 60 + seconds
    }

    private fun formatDuration(seconds: Long): String {
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val secs = seconds % 60
        return "%02d:%02d:%02d".format(hours, minutes, secs)
    }
}
