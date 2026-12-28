package com.nuvio.app.features.dlna

/**
 * DLNA 投屏（任务三）。commonMain 定义接口，androidMain 实现真实 SSDP 发现与 AVTransport 控制。
 * 推流地址由调用方给定（内置 115 源走 OpenList /p 代理路径，禁 /d 直链——115 CDN 直链 403 已实证）。
 * 非安卓平台返回空实现（TV 复用留口：后续 TV 端可直接复用同一接口）。
 */
data class DlnaRenderer(
    val friendlyName: String,
    /** AVTransport 控制地址（完整 URL，从设备描述 XML 解析）。 */
    val controlUrl: String,
    /** 设备描述 XML 的 LOCATION，便于排查。 */
    val location: String,
)

data class DlnaCastState(
    /** 当前进度（秒）/ 总时长（秒）；渲染器不支持时为 null。 */
    val positionSeconds: Long? = null,
    val durationSeconds: Long? = null,
    val error: String? = null,
)

/** 记住上次成功推流的渲染器名（真机默认创维）。 */
internal expect object DlnaCastPrefs {
    fun loadLastRendererName(): String?
    fun saveLastRendererName(value: String)
}

expect object DlnaPlatform {
    /** SSDP 发现局域网内的 MediaRenderer（ST: urn:schemas-upnp-org:device:MediaRenderer:1）。 */
    suspend fun discover(timeoutMs: Long): List<DlnaRenderer>

    /** SetAVTransportURI 推流（带字幕 res 资源），返回错误信息或 null=成功。 */
    suspend fun setAvTransport(
        controlUrl: String,
        mediaUrl: String,
        title: String,
        subtitleUrl: String?,
    ): String?

    /** AVTransport 播放控制：action = Play / Pause / Stop。返回错误信息或 null。 */
    suspend fun transportCommand(controlUrl: String, action: String): String?

    /** Seek 到指定秒数。返回错误信息或 null。 */
    suspend fun seek(controlUrl: String, positionSeconds: Long): String?

    /** GetPositionInfo：返回 (进度秒, 总时长秒)，失败为 null。 */
    suspend fun positionInfo(controlUrl: String): Pair<Long, Long>?
}
