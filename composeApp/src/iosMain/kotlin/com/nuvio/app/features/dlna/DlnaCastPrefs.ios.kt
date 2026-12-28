package com.nuvio.app.features.dlna

/** iOS 平台内存实现（会话内记住；iOS 暂为留口）。 */
internal actual object DlnaCastPrefs {
    private var last: String? = null

    internal actual fun loadLastRendererName(): String? = last

    internal actual fun saveLastRendererName(value: String) {
        last = value
    }
}
