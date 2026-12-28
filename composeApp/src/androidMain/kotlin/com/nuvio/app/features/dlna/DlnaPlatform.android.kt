package com.nuvio.app.features.dlna

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * androidMain 的 DLNA 实现：SSDP M-SEARCH 发现 MediaRenderer，AVTransport SOAP 控制推流。
 * 推流 URL 由调用方给定（内置 115 源为 OpenList /p 代理地址）；字幕作为第二个 res 资源写进
 * DIDL-Lite（支持的渲染器会显示，不支持的忽略，不报错）。
 */
actual object DlnaPlatform {
    private const val ST_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
    private val xmlTag = Regex("<([A-Za-z0-9:]+)>([^<]+)</\\1>")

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
        val escapedTitle = title.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val subtitleRes = subtitleUrl?.takeIf { it.isNotBlank() }?.let { sub ->
            val escaped = sub.replace("&", "&amp;").replace("<", "&lt;")
            "<res protocolInfo=\"http-get:*:text/srt:*\">$escaped</res>"
        }.orEmpty()
        val didl = buildString {
            append("&lt;DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
            append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" ")
            append("xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\"&gt;")
            append("&lt;item id=\"nuvio115\" parentID=\"0\" restricted=\"1\"&gt;")
            append("&lt;dc:title&gt;").append(escapedTitle).append("&lt;/dc:title&gt;")
            append("&lt;upnp:class&gt;object.item.videoItem&lt;/upnp:class&gt;")
            append("&lt;res protocolInfo=\"http-get:*:video/*:*\"&gt;")
            append(mediaUrl.replace("&", "&amp;"))
            append("&lt;/res&gt;")
            if (subtitleRes.isNotEmpty()) append(subtitleRes.replace("&", "&amp;"))
            append("&lt;/item&gt;&lt;/DIDL-Lite&gt;")
        }
        val body = "<u:SetAVTransportURI xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
            "<InstanceID>0</InstanceID><CurrentURI>$mediaUrl</CurrentURI>" +
            "<CurrentURIMetaData>$didl</CurrentURIMetaData></u:SetAVTransportURI>"
        val (status, bodyText) = soap(controlUrl, "SetAVTransportURI", body)
        if (status in 200..299 && "UPnPError" !in bodyText) return null
        val fault = Regex("<faultstring>([^<]+)</faultstring>").find(bodyText)?.groupValues?.get(1)
        return "推流失败：渲染器返回 HTTP $status${fault?.let { "（$it）" } ?: ""}"
    }

    actual suspend fun transportCommand(controlUrl: String, action: String): String? {
        val body = "<u:$action xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID>" +
            if (action == "Play") "<Speed>1</Speed>" else "" + "</u:$action>"
        val (status, bodyText) = soap(controlUrl, action, body)
        if (status in 200..299 && "UPnPError" !in bodyText) return null
        return "控制失败：$action HTTP $status"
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
