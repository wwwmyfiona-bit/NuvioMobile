package com.nuvio.app.features.aggregate

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.nuvio.app.core.ui.nuvio
import java.net.URLEncoder

/**
 * 找资源整页内置浏览器（bebe 定版，不爬取）：导航页而非弹窗，顶部栏返回箭头 / 标题 /
 * 教父·BT影视两个标签 / 右上角三点菜单（在浏览器中打开、复制链接、刷新）。
 *
 * WebView：Cookie 持久化（教父验证/登录状态保留）、站内导航留在 WebView、返回键先退网页历史、
 * 退到底回详情页；外链（magnet/ed2k/thunder/115 分享等）交给系统对应 App，无可用应用时弹提示。
 */
private enum class AggregateWebTab(val label: String) {
    Jiaofu("教父"),
    Btys("BT影视"),
}

private const val JIAOFU_HOME = "https://www.xn--wcv59z.com/"
private const val BT_SEARCH_PREFIX = "https://www.btbtla.com/search/"
private val allowedHosts = setOf("www.btbtla.com", "btbtla.com", "www.xn--wcv59z.com", "xn--wcv59z.com")

/** BT影视按 bebe 定版走电脑桌面版（自动搜索已验证可用）；教父保持移动版。 */
private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

private fun userAgentFor(tab: AggregateWebTab, mobileUa: String): String = when (tab) {
    AggregateWebTab.Btys -> DESKTOP_UA
    else -> mobileUa
}

private fun startUrl(tab: AggregateWebTab, query: String): String = when (tab) {
    AggregateWebTab.Btys -> BT_SEARCH_PREFIX + URLEncoder.encode(query, "UTF-8")
    AggregateWebTab.Jiaofu -> JIAOFU_HOME
}

private fun isInternalHost(url: Uri): Boolean = url.host?.lowercase() in allowedHosts

private fun is115ShareLink(url: Uri): Boolean {
    val host = url.host?.lowercase().orEmpty()
    return host == "115.com" || host.endsWith(".115.com") ||
        host == "115cdn.com" || host.endsWith(".115cdn.com")
}

/**
 * 教父自动搜索：找站内搜索框填入片名并提交（提交按钮 / form.submit / 回车事件依次兜底）。
 * 找不到搜索框（验证页 / DOM 形态不同）返回 "0"，由 Kotlin 侧在下次页面完成时再试；
 * 成功后本页面生命周期内不再注入（只填一次不循环）。验证页（无搜索框）不操作静等。
 */
private fun jiaofuAutoSearchJs(query: String): String {
    val q = org.json.JSONObject.quote(query)
    return "(function(){try{" +
        "var i=document.querySelector(" +
        "'input[type=search],input[name*=search],input[name*=wd],input[name*=keyword],input[name*=key]," +
        "input[id*=search],input[id*=wd],input[placeholder*=搜索],input[placeholder*=片名],input[type=text]');" +
        "if(!i){return '0';}" +
        "i.focus();i.value=$q;i.dispatchEvent(new Event('input',{bubbles:true}));" +
        "var f=i.closest('form');" +
        "if(f){f.submit();return '1';}" +
        "var b=document.querySelector('button[type=submit],input[type=submit],[class*=search] button,[id*=search] button');" +
        "if(b){b.click();return '1';}" +
        "i.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',keyCode:13,which:13,bubbles:true}));" +
        "return '1';" +
        "}catch(e){return '0';}})()"
}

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
    var activeTab by remember { mutableStateOf(AggregateWebTab.Jiaofu) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var pageProgress by remember { mutableIntStateOf(0) }
    var currentUrl by remember { mutableStateOf(startUrl(activeTab, query)) }
    var menuExpanded by remember { mutableStateOf(false) }
    var linkMessage by remember { mutableStateOf<String?>(null) }
    // 教父自动搜索只成功填一次（含失败重试窗口）：成功后页面内不再注入
    var jiaofuSearchDone by remember { mutableStateOf(false) }
    // 教父保持移动版 UA（取 WebView 默认）；BT影视切桌面 UA
    var mobileUa by remember { mutableStateOf("") }

    fun applyTabSettings(view: WebView, tab: AggregateWebTab) {
        val desktop = tab == AggregateWebTab.Btys
        view.settings.userAgentString = userAgentFor(tab, mobileUa)
        view.settings.useWideViewPort = true
        view.settings.loadWithOverviewMode = true
        view.settings.setSupportZoom(desktop)
        view.settings.builtInZoomControls = desktop
        view.settings.displayZoomControls = false
    }

    fun openExternal(uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            linkMessage = "未找到可打开 ${uri.scheme ?: "该"} 链接的应用，请先安装对应 App"
        } catch (error: Exception) {
            linkMessage = "打开失败：${error.message ?: error.javaClass.simpleName}"
        }
    }

    fun copyLink() {
        val url = currentUrl.ifBlank { startUrl(activeTab, query) }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            linkMessage = "当前设备没有剪贴板服务"
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("url", url))
        Toast.makeText(context, "已复制链接", Toast.LENGTH_SHORT).show()
    }

    fun switchTab(tab: AggregateWebTab) {
        if (activeTab == tab) return
        activeTab = tab
        if (tab == AggregateWebTab.Jiaofu) {
            jiaofuSearchDone = false
        }
        val url = startUrl(tab, query)
        currentUrl = url
        pageProgress = 0
        webViewRef?.let { view ->
            applyTabSettings(view, tab)
            view.loadUrl(url)
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize().systemBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        val view = webViewRef
                        if (view != null && view.canGoBack()) view.goBack() else onDismiss()
                    },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.nuvio.colors.textPrimary,
                    )
                }
                Text(
                    text = "找资源",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.nuvio.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AggregateWebTab.entries.forEach { tab ->
                        val selected = activeTab == tab
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            modifier = Modifier.clickable { switchTab(tab) },
                        ) {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "更多",
                            tint = MaterialTheme.nuvio.colors.textPrimary,
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("在浏览器中打开") },
                            onClick = {
                                menuExpanded = false
                                openExternal(Uri.parse(currentUrl.ifBlank { startUrl(activeTab, query) }))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("复制链接") },
                            onClick = {
                                menuExpanded = false
                                copyLink()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("刷新") },
                            onClick = {
                                menuExpanded = false
                                webViewRef?.reload()
                            },
                        )
                    }
                }
            }

            if (pageProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { pageProgress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { viewContext ->
                    // Cookie 持久化：教父验证通行与站内登录态在 WebView 内自己产生并保留（不读外部 Cookie 文件）。
                    CookieManager.getInstance().setAcceptCookie(true)
                    WebView(viewContext).apply {
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        settings.setSupportMultipleWindows(false)
                        // 教父默认标签=移动版 UA；BT影视标签切桌面 UA 并开缩放
                        mobileUa = settings.userAgentString
                        applyTabSettings(this, activeTab)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest,
                            ): Boolean {
                                val uri = request.url
                                val scheme = uri.scheme?.lowercase().orEmpty()
                                val web = scheme == "http" || scheme == "https"
                                // 站内导航留在 WebView；外链（magnet/ed2k/thunder/115 分享/其它站）交给系统 App
                                if (web && isInternalHost(uri)) return false
                                openExternal(uri)
                                return true
                            }

                            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                                currentUrl = url ?: currentUrl
                                canGoBack = view.canGoBack()
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                if (!url.isNullOrBlank()) currentUrl = url
                                canGoBack = view.canGoBack()
                                // 验证通行/登录态落盘，重进 App 不丢
                                CookieManager.getInstance().flush()
                                view.evaluateJavascript(CLEANUP_JS, null)
                                // 教父自动搜索：验证过后（搜索框出现）填入片名并提交；只成功填一次
                                if (activeTab == AggregateWebTab.Jiaofu && !jiaofuSearchDone) {
                                    view.evaluateJavascript(jiaofuAutoSearchJs(query)) { result ->
                                        if (result?.trim()?.removeSurrounding("\"") == "1") {
                                            jiaofuSearchDone = true
                                        }
                                    }
                                }
                            }

                            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                                if (!url.isNullOrBlank()) currentUrl = url
                                canGoBack = view.canGoBack()
                            }
                        }
                        loadUrl(startUrl(activeTab, query))
                        webViewRef = this
                    }
                },
                update = { view -> view.layoutParams = view.layoutParams },
            )
        }
    }

    linkMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { linkMessage = null },
            title = { Text("提示") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { linkMessage = null }) { Text("知道了") }
            },
        )
    }

    // 页面关闭时把 WebView Cookie 刷盘（验证通行/登录态保留）
    DisposableEffect(Unit) {
        onDispose { CookieManager.getInstance().flush() }
    }

    // 返回键：WebView 能后退则回退网页历史，退到底回详情页
    BackHandler {
        val view = webViewRef
        if (view != null && view.canGoBack()) view.goBack() else onDismiss()
    }
}
