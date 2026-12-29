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
import com.nuvio.app.features.search.encodeTmdbValue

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
    // encodeTmdbValue 按 RFC 3986 百分号编码：空格是 %20 而不是 +，中文 UTF-8 编码
    AggregateWebTab.Btys -> BT_SEARCH_PREFIX + encodeTmdbValue(query)
    AggregateWebTab.Jiaofu -> JIAOFU_HOME
}

private fun isInternalHost(url: Uri): Boolean = url.host?.lowercase() in allowedHosts

private fun is115ShareLink(url: Uri): Boolean {
    val host = url.host?.lowercase().orEmpty()
    return host == "115.com" || host.endsWith(".115.com") ||
        host == "115cdn.com" || host.endsWith(".115cdn.com")
}

/**
 * 教父自动搜索：找站内搜索框填入片名并真正提交（提交按钮 / form.requestSubmit / 回车事件依次兜底）。
 * 找不到搜索框（验证页 / DOM 形态不同）返回 "0"，由 Kotlin 侧在下次页面完成时再试；
 * Kotlin 侧在注入后校验 URL 是否跳转，未跳转才算没真正提交，最多重试 2 次（不无限循环）。
 */
private fun jiaofuAutoSearchJs(query: String): String {
    val q = org.json.JSONObject.quote(query)
    return "(function(){try{" +
        "var input=null;" +
        "var sels=['input[type=search]','input[name*=search]','input[name*=wd],input[name*=keyword]','input[name*=key]','input[id*=search]','input[id*=wd]','input[placeholder*=搜索]','input[placeholder*=片名]','form input[type=text]','input[type=text]'];" +
        "for(var s=0;s<sels.length&&!input;s++){var els=document.querySelectorAll(sels[s]);for(var j=0;j<els.length;j++){var el=els[j];if(el.getClientRects().length>0){input=el;break;}}}" +
        "if(!input){return '0';}" +
        "input.focus();" +
        "try{var setter=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;setter.call(input,$q);}catch(e){input.value=$q;}" +
        "input.dispatchEvent(new Event('input',{bubbles:true}));" +
        "input.dispatchEvent(new Event('change',{bubbles:true}));" +
        "var submitted=false;" +
        "var form=input.closest('form');" +
        "if(form){" +
        "var btns=form.querySelectorAll('button,input[type=submit],input[type=button],[role=button]');" +
        "for(var k=0;k<btns.length;k++){var b=btns[k];var t=(b.innerText||b.value||b.getAttribute('aria-label')||'').trim();" +
        "if(b.type==='submit'||t.indexOf('搜')>=0||/search/i.test(b.className||'')||/search/i.test(b.id||'')){b.click();submitted=true;break;}}" +
        "if(!submitted){try{if(form.requestSubmit){form.requestSubmit();submitted=true;}else{form.submit();submitted=true;}}catch(e){try{form.submit();submitted=true;}catch(e2){}}}" +
        "}" +
        "if(!submitted){" +
        "var scope=input.parentElement||document;" +
        "for(var p=0;p<4&&scope;p++){var cand=scope.querySelectorAll('button,input[type=submit],input[type=button],[role=button],a,[class*=search],[id*=search]');" +
        "for(var m=0;m<cand.length;m++){var c=cand[m];var ct=(c.innerText||c.value||c.getAttribute('aria-label')||'').trim();" +
        "if(ct.indexOf('搜')>=0||c.type==='submit'||/search/i.test(c.className||'')||/search/i.test(c.id||'')){c.click();submitted=true;break;}}" +
        "if(submitted)break;scope=scope.parentElement;}" +
        "}" +
        "if(!submitted){['keydown','keypress','keyup'].forEach(function(t){input.dispatchEvent(new KeyboardEvent(t,{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true}));});}" +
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
    // 默认直接打开 BT影视（桌面 UA + 桌面视口），打开即电脑端页面，无需手动切换
    var activeTab by remember { mutableStateOf(AggregateWebTab.Btys) }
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
        // 教父始终移动版 UA（保留可过人机验证的形态）；BT影视桌面 UA
        view.settings.userAgentString = userAgentFor(tab, mobileUa)
        // 桌面视口：BT影视开桌面宽度与缩放；教父保持移动版默认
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

    // 教父自动搜索：注入后校验 URL 是否跳走；停在首页说明没真正提交，最多重试 2 次
    fun attemptJiaofuSearch(view: WebView, attempt: Int) {
        if (activeTab != AggregateWebTab.Jiaofu || jiaofuSearchDone) return
        val beforeUrl = view.url
        view.evaluateJavascript(jiaofuAutoSearchJs(query)) { result ->
            if (result?.trim()?.removeSurrounding("\"") == "1") {
                view.postDelayed({
                    if (view.url != beforeUrl) {
                        jiaofuSearchDone = true
                    } else if (activeTab == AggregateWebTab.Jiaofu && !jiaofuSearchDone && attempt < 2) {
                        attemptJiaofuSearch(view, attempt + 1)
                    }
                }, 2500)
            }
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
                                // 教父自动搜索：验证过后（搜索框出现）填入片名并真正提交；停在首页会重试（上限 2 次）
                                if (activeTab == AggregateWebTab.Jiaofu && !jiaofuSearchDone) {
                                    val onHome = url.isNullOrBlank() || url.trimEnd('/') == JIAOFU_HOME.trimEnd('/')
                                    if (onHome) {
                                        attemptJiaofuSearch(view, 0)
                                    } else {
                                        jiaofuSearchDone = true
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
