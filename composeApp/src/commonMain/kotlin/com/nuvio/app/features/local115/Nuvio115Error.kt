package com.nuvio.app.features.local115

/**
 * Failure of one OpenList call, classified so the UI can say what is wrong instead of a bare
 * "scan failed". The scanner never swallows these: the first failure aborts the walk and the
 * message reaches the settings card and the stream group.
 */
sealed class Nuvio115Error(message: String) : Exception(message) {
    /** Nothing answered at the configured address (OpenList app not running, wrong host/port). */
    class Unreachable(message: String) : Nuvio115Error(message)

    /** OpenList answered 401/403: the saved token is blank or not valid. */
    class Unauthorized(message: String) : Nuvio115Error(message)

    /** OpenList answered but the path is not there (code 500 "object not found" or similar). */
    class PathMissing(message: String) : Nuvio115Error(message)

    /** Any other non-200 OpenList code or a malformed reply. */
    class Upstream(message: String) : Nuvio115Error(message)

    val kind: String
        get() = when (this) {
            is Unreachable -> "unreachable"
            is Unauthorized -> "unauthorized"
            is PathMissing -> "path_missing"
            is Upstream -> "upstream"
        }

    companion object {
        /** Builds the right subclass from an HTTP status and the OpenList `code`/`message` pair. */
        fun fromResponse(httpStatus: Int, code: Int?, apiMessage: String?, path: String): Nuvio115Error {
            val detail = apiMessage?.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
            return when {
                httpStatus == 401 || httpStatus == 403 ->
                    Unauthorized("OpenList 拒绝访问（HTTP $httpStatus）：令牌为空或无效，请在上方重新填写令牌")
                code == null ->
                    Upstream("OpenList 返回了无法识别的内容（HTTP $httpStatus）")
                code == 500 && apiMessage.orEmpty().contains("object not found", ignoreCase = true) ->
                    PathMissing("OpenList 里没有这个路径：$path（请确认 115 挂载名与目录 /115/movies 存在）")
                code != 200 -> Upstream("OpenList $path 返回 code=$code$detail")
                else -> Upstream("OpenList $path 返回格式异常$detail")
            }
        }

        fun fromTransport(error: Throwable): Nuvio115Error =
            Unreachable("连不上 OpenList（${error::class.simpleName}：${error.message ?: "无回应"}），请确认 OpenList App 已启动且地址正确")
    }
}
