package com.nuvio.app.features.aggregate

import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nuvio.app.core.ui.nuvio
import java.net.URLEncoder

/**
 * 找资源原网页版（bebe 定版，不爬取）：内嵌 WebView 打开原站搜索结果，原站内容原样；
 * 教父验证页在 WebView 内自己跑（powSolve 是站点自带的客户端解题 JS，静等约 6 秒自动通过，
 * 不注入任何脚本、不操作验证）。外链（115 分享 / 磁力）交给系统处理，资源 bebe 自己存。
 *
 * 搜索 URL 实查（2026-12-28，Termux 显式代理）：
 * - BT影视 `https://www.btbtla.com/search/{词}` 200 且含条目卡 —— 已确认；
 * - 教父 10 种常见搜索路径形态全部 404 或仍在 PoW 门后 —— 搜索 URL 未确认，先开首页，
 *   放行后用站内搜索框（网页原样，不猜 URL）。
 */
private enum class AggregateWebTab(val label: String) {
    All("全部"),
    Jiaofu("教父网页"),
    Btys("BT影视网页"),
}

private const val JIAOFU_HOME = "https://www.xn--wcv59z.com/"
private const val BT_SEARCH_PREFIX = "https://www.btbtla.com/search/"
private val allowedHosts = setOf("www.btbtla.com", "btbtla.com", "www.xn--wcv59z.com", "xn--wcv59z.com")

private fun startUrl(tab: AggregateWebTab, query: String): String = when (tab) {
    AggregateWebTab.All, AggregateWebTab.Btys -> BT_SEARCH_PREFIX + URLEncoder.encode(query, "UTF-8")
    AggregateWebTab.Jiaofu -> JIAOFU_HOME
}

private fun isInternalHost(url: Uri): Boolean = url.host?.lowercase() in allowedHosts

/** 注入的渲染收拾脚本：补 viewport、隐藏广告位、正文宽度适配（原站内容与结构不动）。 */
private const val CLEANUP_JS = "(function(){try{" +
    "if(!document.querySelector('meta[name=viewport]')){var m=document.createElement('meta');" +
    "m.name='viewport';m.content='width=device-width,initial-scale=1';document.head.appendChild(m);}" +
    "document.querySelectorAll('iframe,ins,[id^=ad],[class^=ad],[id*=banner],[class*=banner]')" +
    ".forEach(function(e){e.style.display='none'});" +
    "if(document.body){document.body.style.maxWidth='100%';document.body.style.margin='0 auto';}" +
    "}catch(e){}})()"

@Composable
actual fun AggregateWebViewScreen(query: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var activeTab by remember { mutableStateOf(AggregateWebTab.All) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var pageProgress by remember { mutableIntStateOf(0) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(8.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "网页后退",
                        modifier = Modifier
                            .size(26.dp)
                            .clickable(enabled = canGoBack) { webViewRef?.goBack() },
                        tint = if (canGoBack) {
                            MaterialTheme.nuvio.colors.textPrimary
                        } else {
                            MaterialTheme.nuvio.colors.textMuted
                        },
                    )
                    Text(
                        text = "找资源（原网页）",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.nuvio.colors.textPrimary,
                        modifier = Modifier.weight(1f).padding(start = 10.dp),
                    )
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "关闭",
                        modifier = Modifier
                            .size(26.dp)
                            .clickable { onDismiss() },
                        tint = MaterialTheme.nuvio.colors.textPrimary,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AggregateWebTab.entries.forEach { tab ->
                        FilterChip(
                            selected = activeTab == tab,
                            onClick = {
                                if (activeTab != tab) {
                                    activeTab = tab
                                    webViewRef?.loadUrl(startUrl(tab, query))
                                }
                            },
                            label = {
                                Text(
                                    text = tab.label + if (tab == AggregateWebTab.Jiaofu) "（未确认搜索URL，先开首页）" else "",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                        )
                    }
                }

                if (pageProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { pageProgress / 100f },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                }

                AndroidView(
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp),
                    factory = { context ->
                        // Cookie 持久化：教父验证通行与站内登录态在 WebView 内自己产生并保留（不读外部 Cookie 文件）。
                        CookieManager.getInstance().setAcceptCookie(true)
                        WebView(context).apply {
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.cacheMode = WebSettings.LOAD_DEFAULT
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): Boolean {
                                    val uri = request.url
                                    val scheme = uri.scheme?.lowercase().orEmpty()
                                    // 外链交给系统：115 分享 / 磁力 / 其它站，资源 bebe 自己存
                                    if (scheme !in setOf("http", "https") || !isInternalHost(uri)) {
                                        runCatching {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                                        }
                                        return true
                                    }
                                    return false
                                }

                                override fun onPageFinished(view: WebView, url: String?) {
                                    canGoBack = view.canGoBack()
                                    // 验证通行/登录态落盘，重进 App 不丢
                                    CookieManager.getInstance().flush()
                                    view.evaluateJavascript(CLEANUP_JS, null)
                                }

                                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                                    canGoBack = view.canGoBack()
                                }
                            }
                            // 首次加载：默认「全部」= BT影视搜索结果（实查确认的 URL 形态）
                            loadUrl(startUrl(activeTab, query))
                            webViewRef = this
                        }
                    },
                    update = { view -> view.layoutParams = view.layoutParams },
                )

                Text(
                    text = "原站内容原样；115 分享 / 磁力链接交给系统打开，资源自己存。教父验证页在页面内静等自动通过。",
                    modifier = Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    // 对话框关闭时把 WebView Cookie 刷盘（验证通行/登录态保留）
    DisposableEffect(Unit) {
        onDispose { CookieManager.getInstance().flush() }
    }

    // 返回键：WebView 能后退则回退网页历史，否则关闭对话框
    BackHandler(enabled = canGoBack) {
        webViewRef?.goBack()
    }
}
