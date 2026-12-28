package com.nuvio.app.features.dlna

/** desktop 平台暂不支持 DLNA 投屏（TV 复用留口：接口已定义，后续可在此实现）。 */
actual object DlnaPlatform {
    actual suspend fun discover(timeoutMs: Long): List<DlnaRenderer> = emptyList()

    actual suspend fun setAvTransport(controlUrl: String, mediaUrl: String, title: String, subtitleUrl: String?): String? =
        "当前平台不支持 DLNA 投屏"

    actual suspend fun transportCommand(controlUrl: String, action: String): String? =
        "当前平台不支持 DLNA 投屏"

    actual suspend fun seek(controlUrl: String, positionSeconds: Long): String? =
        "当前平台不支持 DLNA 投屏"

    actual suspend fun positionInfo(controlUrl: String): Pair<Long, Long>? = null
}
