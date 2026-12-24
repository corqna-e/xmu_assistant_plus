package com.xmu.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Message
import android.os.SystemClock
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

/** 内置网页：不做站点宫格、不让用户自建收藏（草案 2.1 功能 4）。 */
private data class BuiltInSite(val name: String, val url: String)

private val builtInSites = listOf(
    BuiltInSite("统一认证", "https://ids.xmu.edu.cn/authserver/login"),
    BuiltInSite("教务", "https://jw.xmu.edu.cn/"),
    // 畅课改用 c-mobile 移动版，并作为网站页默认首页。
    BuiltInSite("畅课", "https://c-mobile.xmu.edu.cn/"),
    BuiltInSite("密码", "https://pass.xmu.edu.cn"),
    BuiltInSite("图书馆", "https://library.xmu.edu.cn/"),
    BuiltInSite("校园网", "https://net.xmu.edu.cn/"),
    BuiltInSite("邮箱", "https://mail.xmu.edu.cn/"),
    BuiltInSite("搜索", "https://www.bing.com"),
)

/**
 * 起始页 / 回落页：统一认证登录页。
 *
 * 教务、畅课、教评、图书馆都走同一套 SSO，从统一认证登录一次，其余站点直接复用会话，
 * 比拿搜索引擎首页当起始页更贴合使用路径。
 */
private const val WEB_START_URL = "https://c-mobile.xmu.edu.cn/"
private const val IDS_LOGIN_URL = "https://ids.xmu.edu.cn/authserver/login"

/**
 * 是否停在畅课移动版的首页（站点根）。
 *
 * 畅课移动版是 vue-router history 模式：根路径 `/` 重定向到 `/home`，课程页都在
 * `/course/{courseId}/...` 下。只能把 `/` 与 `/home` 认作首页 —— 之前按整个 c-mobile
 * 域名判定，结果课程页（含最根页）全被当成「已在起始页」，系统返回键直接退出 App。
 *
 * 不能拿 URL 和 [WEB_START_URL] 做字符串相等：服务端会附带 query / 重定向参数，
 * 字符串比较一旦不等，`BackHandler` 就常驻把系统返回键吃掉，页面永远退不出去（v273 老坑）。
 */
private fun isChangkeHomeUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return false
    if (uri.host?.lowercase() != "c-mobile.xmu.edu.cn") return false
    val path = uri.path.orEmpty().trimEnd('/')
    return path.isEmpty() || path == "/home"
}

/** 是否是统一认证的账号密码登录页 —— 自动填充只在这里注入。 */
private fun isIdsLoginUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return false
    if (uri.host?.lowercase() != "ids.xmu.edu.cn") return false
    return uri.path.orEmpty().startsWith("/authserver/login")
}

/**
 * 把统一认证的 http 地址升级成 https。
 *
 * 统一认证在没带 service 参数时，会把自己重定向到 `http://ids.xmu.edu.cn/authserver/login?service=...`，
 * 而 App 的安全策略只允许 HTTPS（不许明文传密码），于是页面直接被 ERR_CLEARTEXT_NOT_PERMITTED 拦掉 ——
 * 表现为「网页无法打开」，连登录框都看不到。服务端 https 本身是通的，所以这里就地升级 scheme。
 *
 * 只处理 ids.xmu.edu.cn，其它站点的 http 一律不动（要不要允许明文是安全策略问题，不在这里放宽）。
 */
private fun upgradeIdsToHttps(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return null
    if (!uri.scheme.equals("http", ignoreCase = true)) return null
    if (uri.host?.lowercase() != "ids.xmu.edu.cn") return null
    return uri.buildUpon().scheme("https").build().toString()
}

/**
 * 在统一认证登录页外面挂一层监听：用户点「登录」时把填好的账号密码交给原生侧保存。
 *
 * 这样「在网站里登录一次」就等于记住了账号，不用再进收藏菜单手动录一遍。
 * 只读取、只上报，不碰提交行为 —— 点不点登录、什么时候点，仍然完全由用户决定。
 */
private fun loginCaptureScript(): String = """
(function () {
  if (window.__xmuLoginHooked) return;
  window.__xmuLoginHooked = true;
  function grab() {
    try {
      if (!window.XmuLoginBridge) return;
      var u = document.querySelector('input[id="username"]');
      var p = document.getElementById('password') || document.querySelector('input[name="passwordText"]');
      if (u && p && u.value && p.value) window.XmuLoginBridge.saveLogin(u.value, p.value);
    } catch (e) {}
  }
  document.addEventListener('submit', function () { grab(); }, true);
  document.addEventListener('click', function (e) {
    var t = e.target;
    while (t && t.nodeType === 1) {
      var tag = t.tagName;
      if (tag === 'BUTTON' || tag === 'INPUT' || tag === 'A') break;
      t = t.parentNode;
    }
    if (!t || t.nodeType !== 1) return;
    var type = (t.getAttribute('type') || '').toLowerCase();
    var text = (t.textContent || t.value || '').replace(/\s/g, '');
    if (type === 'submit' || t.id === 'login_submit' || text.indexOf('登录') === 0) {
      setTimeout(grab, 0);
    }
  }, true);
})()
""".trimIndent()

/** 教评系统域名：与 Chrome 扩展 content_scripts 的 matches 一致。 */
private fun isIqaHost(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val host = runCatching { android.net.Uri.parse(url).host }.getOrNull()
    return host.equals("iqa.xmu.edu.cn", ignoreCase = true)
}

/** 读取内置的完整教评助手脚本（v4.7：批量评价、15 题评分设置、全自动/半自动、日志面板）。 */
private fun loadEvalAssistantScript(context: Context): String? = runCatching {
    context.assets.open("eval_assistant.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
}.getOrNull()

/** 教评系统评课列表页：课程表格（评价 / 已评价）在这里，教评助手也在这里工作。 */
private const val IQA_EVAL_URL = "https://iqa.xmu.edu.cn/pk/"

private fun isIqaPkUrl(url: String?): Boolean {
    if (!isIqaHost(url)) return false
    val path = runCatching { android.net.Uri.parse(url).path }.getOrNull().orEmpty()
    return path == "/pk" || path.startsWith("/pk/")
}

/**
 * 教评入口探测：只返回状态，不修改页面。
 * - eval：已在评课页且课程表格已渲染；
 * - login：厦大账号登录页（找到「使用厦门大学账号登录」链接时顺手点一次）；
 * - other：已登录但停在评课以外的页面（如 /xssy 学生首页）；
 * - wait：页面/登录回调仍在加载，稍后再探。
 */
private val IQA_ENTRY_PROBE_JS = """
(function () {
  try {
    var p = location.pathname || '';
    if (p.indexOf('/pk') === 0) {
      if (document.querySelector('.el-table__body') || document.querySelector('span.wpj, span.ypj')) return 'eval';
      return 'wait';
    }
    if (p.indexOf('/login') === 0 || p.indexOf('/cas') === 0) {
      var links = document.querySelectorAll('a.school-text, a');
      for (var i = 0; i < links.length; i++) {
        var a = links[i];
        if (a.offsetParent === null) continue;
        var t = (a.textContent || '').replace(/\s/g, '');
        if (t.indexOf('使用厦门大学账号登录') >= 0) {
          if (!window.__xmuIqaLoginClicked) {
            window.__xmuIqaLoginClicked = true;
            a.click();
          }
          return 'login';
        }
      }
      return 'wait';
    }
    return 'other';
  } catch (e) { return 'wait'; }
})()
""".trimIndent()

/**
 * 菜单点「教评助手」后的自动进入流程：
 * 评课页 → 未登录点「使用厦门大学账号登录」；已登录但不在评课页 → 跳到评课页；
 * 表格出现后清掉入口标记并注入教评助手脚本。
 */
private fun driveIqaEntry(
    view: WebView,
    ctx: Context,
    binding: SiteWebViewBinding,
    seq: Int,
    alive: () -> Boolean,
    attempt: Int,
) {
    if (!alive() || !binding.isEvalEntryPending()) return
    view.evaluateJavascript(IQA_ENTRY_PROBE_JS) { raw ->
        if (!alive() || !binding.isEvalEntryPending()) return@evaluateJavascript
        val state = raw?.trim()?.trim('"').orEmpty()
        when (state) {
            "eval" -> {
                binding.clearEvalEntry()
                if (!binding.nativeEval()) return@evaluateJavascript
                loadEvalAssistantScript(ctx)?.takeIf { it.isNotBlank() }?.let { script ->
                    val nativePrefix = if (binding.nativeEval()) "window.__xmuNativeEval = true;\n" else ""
                    view.evaluateJavascript(nativePrefix + script, null)
                }
            }
            "other" -> {
                if (attempt == 0) view.loadUrl(IQA_EVAL_URL)
            }
            "login" -> {
                // 探测脚本已点下厦大账号登录，等页面跳去统一认证；回到教评域后重新驱动。
            }
            else -> {
                if (attempt < 60) {
                    view.postDelayed({ driveIqaEntry(view, ctx, binding, seq, alive, attempt + 1) }, 350)
                } else {
                    binding.clearEvalEntry()
                }
            }
        }
    }
}

/**
 * 兜底：撑开被压扁的容器。
 *
 * 部分校方页面（统一认证是最典型的一个）把内容放在 `max-height:80vh` + `overflow:auto` 的卡片里。
 * WebView 视口高度若在初始化时为 0，这个 80vh 会被解析成 0，卡片只剩 padding 那么高的一条，
 * 里面的输入框全被裁掉 —— 元素、文字、按钮其实都在 DOM 里，和 Chrome／Edge 打开同一页完全不同。
 * 根因已在 WebView factory 里用显式 layoutParams 解决（见下），这里保留一层通用兜底：
 * 找出「max-height 为 0、但内部内容比可见高度更高」的容器，把上限改成一屏高度。
 * 判据同时要求 overflow 会裁剪，避免误伤正常的折叠面板（那些一展开就自己改 max-height）。
 */
/**
 * 只向网页传值，不覆盖校方页面配色：把 App 深浅主题写进 html 的 data 属性、
 * color-scheme 与 window 标记。网页或自有注入脚本想跟随就自己读，App 不注入 CSS。
 */
private fun themePushScript(dark: Boolean): String {
    val mode = if (dark) "dark" else "light"
    // 全模块 review 结论：LocalXmuDarkTheme 由 MainScreen 的 XmuMobileTheme(themeMode) 提供，
    // SideEffect 里 binding.update(dark = { darkTheme }) 闭包每次重组都是最新值，
    // onPageFinished / doUpdateVisitedHistory / LaunchedEffect(darkTheme, ...) 三处都推值，
    // 传值链路本身没断。真正原因是 v373 拍板「只传值、不注入 CSS」：校方页面从不读
    // data-xmu-theme / window.__xmuTheme，且统一认证在 onPageFinished 之后用 JS 重绘 DOM，
    // 新 DOM 不带标记，所以网页配色永远不跟随。用户授权「或者直接注入」后本轮直接注入。
    // 注入的 style 与 dataset 一起由持久 apply() 重推，DOM 重建也能补回。
    return """
(function () {
  var mode = '$mode';
  var darkCss = [
    ':root { color-scheme: dark; }',
    'html, body { background-color: #16212E !important; color: #E6EDF7 !important; }',
    'div, section, article, main, header, footer, aside, nav, form, table, tbody, tr, td, th,',
    'ul, ol, li, p, span, label, small, strong, em, h1, h2, h3, h4, h5, h6, a',
    '{ color: #E6EDF7 !important; }',
    'div, section, article, main, header, footer, aside, nav, form, ul, ol, li, p, h1, h2,',
    'h3, h4, h5, h6 { background-color: transparent !important; }',
    'input, textarea, select, option',
    '{ background-color: #20304A !important; color: #E6EDF7 !important; border-color: #3A4E68 !important; }',
    'table, tbody, tr, td, th, .card, .panel, .box, .container, .content, .modal, .dialog',
    '{ background-color: #1E2C3E !important; border-color: #3A4E68 !important; }'
  ].join('\n');
  function apply() {
    var h = document.documentElement;
    if (h == null) return 'no-html';
    h.dataset.xmuTheme = mode;
    h.style.setProperty('color-scheme', mode);
    window.__xmuTheme = mode;
    if (document.body) document.body.dataset.xmuTheme = mode;
    var m = document.querySelector('meta[name="color-scheme"]');
    if (m == null && document.head) {
      m = document.createElement('meta');
      m.setAttribute('name', 'color-scheme');
      document.head.appendChild(m);
    }
    if (m) m.setAttribute('content', mode);
    // 深色注入覆盖样式；浅色移除，回到校方页面原本配色。
    var st = document.getElementById('xmu-theme-inject');
    if (mode == 'dark') {
      if (st == null && document.head) {
        st = document.createElement('style');
        st.id = 'xmu-theme-inject';
        document.head.appendChild(st);
      }
      if (st && st.textContent != darkCss) st.textContent = darkCss;
    } else if (st) {
      st.parentNode && st.parentNode.removeChild(st);
    }
    return h.dataset.xmuTheme + ':' + window.__xmuTheme + ':' + (st ? 'css' : 'no-css');
  }
  window.__xmuThemeApply = apply;
  var r = apply();
  [150, 500, 1200, 2600].forEach(function (ms) { setTimeout(apply, ms); });
  document.addEventListener('DOMContentLoaded', apply);
  document.addEventListener('readystatechange', apply);
  return r + ':' + document.readyState;
})()
""".trimIndent()
}

/** 推值并回读：结果写 logcat（XmuThemePush），便于实测确认深色值是否真的进到网页。 */
private fun WebView.pushTheme(dark: Boolean) {
    evaluateJavascript(themePushScript(dark)) { raw ->
        android.util.Log.d("XmuThemePush", "window=$id theme=$dark readback=$raw")
    }
}

private val UNCLAMP_JS = """
(function () {
  var vh = window.innerHeight || 0;
  if (!vh || !document.body) return 'no-vh';
  var fixed = [];
  var all = document.body.querySelectorAll('*');
  for (var i = 0; i < all.length; i++) {
    var e = all[i];
    var st = getComputedStyle(e);
    if (st.maxHeight !== '0px') continue;
    if (st.overflowY !== 'auto' && st.overflowY !== 'scroll' && st.overflowY !== 'hidden') continue;
    if (e.scrollHeight <= e.clientHeight + 8) continue;
    if (e.clientHeight > vh * 0.7) continue;
    e.style.setProperty('max-height', Math.round(vh * 0.9) + 'px', 'important');
    if (st.backdropFilter && st.backdropFilter !== 'none') {
      e.style.setProperty('backdrop-filter', 'none', 'important');
      e.style.setProperty('-webkit-backdrop-filter', 'none', 'important');
    }
    fixed.push((e.className || e.tagName) + ':' + e.clientHeight + '->' + e.scrollHeight);
  }
  return fixed.length ? 'ok ' + fixed.join(' | ') : 'none';
})()
""".trimIndent()

/**
 * 统一认证自动填充脚本。
 *
 * 两个前提来自实测的登录页结构：
 * 1. 账号密码表单 `#pwdLoginDiv` 默认 `display:none`，页面先展开的是扫码／短信登录；
 *    要填密码就得先调它自己的 `showPcLogin()` 切过去（函数不存在时不动，避免报错）。
 * 2. 页面把密码加密进隐藏域 `#saltPassword` 是在点「登录」时由它自己的 JS 完成的，
 *    这里先往可见的 `#password` 填值并派发 input/change；只有跟随 App 登录且拿到密码时
 *    才自动点一下登录并提交，其余场景不点按钮。
 *
 * 没有密码（未勾选自动填密码、或只记了账号）时 pass 传 null，只填账号。
 */
/** 当前窗口的输入法是否真的可见（用于判断填充后键盘有没有被页面重排挤掉）。 */
private fun imeVisible(view: android.view.View): Boolean {
    val insets = ViewCompat.getRootWindowInsets(view) ?: return false
    return insets.isVisible(WindowInsetsCompat.Type.ime())
}

private fun autofillScript(user: String, pass: String?, autoLogin: Boolean = false): String {
    val userJson = org.json.JSONObject.quote(user)
    val passJson = org.json.JSONObject.quote(pass.orEmpty())
    val needPassword = pass != null
    val autoLoginJs = if (autoLogin && pass != null) "true" else "false"
    return """
(function () {
  try {
    var needPwd = $needPassword;
    var AUTO_LOGIN = $autoLoginJs;
    var tries = 0;
    // 页面刚 onPageFinished 时表单可能还没渲染出来（统一认证是 JS 拼的），
    // 找不到就每 250ms 再试一次，最多 12 次（约 3 秒）。找不到不会覆盖用户手输的内容。
    function attempt() {
      var box = document.getElementById('pwdLoginDiv');
      if (needPwd && box && getComputedStyle(box).display === 'none' && typeof showPcLogin === 'function') {
        showPcLogin();
      }
      function setv(el, v) {
        if (!el) return false;
        el.value = v;
        el.dispatchEvent(new Event('input', { bubbles: true }));
        el.dispatchEvent(new Event('change', { bubbles: true }));
        return true;
      }
      var filled = 0;
      var users = document.querySelectorAll('input[id="username"]');
      for (var i = 0; i < users.length; i++) {
        if (users[i].type !== 'text') continue;
        if (setv(users[i], $userJson)) filled++;
      }
      if (needPwd) {
        var pwd = document.getElementById('password');
        if (pwd && setv(pwd, $passJson)) filled++;
      }
      // 首次填入就把焦点留在学号框，输入法不会「填完立刻收起、要再点一次」。
      if (filled > 0 && users.length > 0) { try { users[0].focus(); } catch (e) {} }
      // 跟随 App 登录：账号与密码都填好后自动点页面自己的「登录」按钮。
      if (AUTO_LOGIN && needPwd && filled >= 2) {
        setTimeout(function () {
          try {
            var buttons = document.querySelectorAll('#pwdFromId #login_submit, #pwdLoginDiv #login_submit, #pwdFromId .login-btn, #pwdLoginDiv .login-btn, #login_submit');
            for (var bi = 0; bi < buttons.length; bi++) {
              var b = buttons[bi];
              if (b && b.offsetParent !== null) { b.click(); return; }
            }
          } catch (e) {}
        }, 200);
      }
      if (filled === 0 && tries++ < 12) setTimeout(attempt, 250);
      return 'filled:' + filled;
    }
    return attempt();
  } catch (e) { return 'err:' + e; }
})()
""".trimIndent()
}

/** 只接受网址：不拼百度／Bing 搜索 URL，关键词不当搜索词（草案 2.1 功能 1／2）。 */
private fun normalizeAddress(text: String): String? {
    val t = text.trim()
    if (t.isEmpty() || t.contains(' ')) return null
    val withScheme = if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
    val host = withScheme.substringAfter("://")
    if (!host.contains('.') || host.startsWith('.')) return null
    return withScheme
}

/**
 * 网站页与 WebViewClient 之间的状态桥。
 *
 * WebViewClient 在创建时就挂上了，那时页面状态可能还没定；把「当前地址 / 账号 / 回调」
 * 放进可变桥里，页面每次组合只更新桥、不重建 WebView。
 */
internal class SiteWebViewBinding {
    var currentUrl: () -> String = { WEB_START_URL }
    var appUsername: () -> String = { "" }
    var appPassword: () -> String = { "" }
    /** App 是否真已登录：决定「跟随 App 登录」是否生效（退出后不能拿残留的表单账号自动登录）。 */
    var appLoggedIn: () -> Boolean = { false }
    var rememberPassword: () -> Boolean = { false }
    var loginStore: AssistantSettings? = null
    var onUrlChanged: (Int, String) -> Unit = { _, _ -> }
    var onWindowHistoryChanged: (Int, Boolean, Boolean) -> Unit = { _, _, _ -> }
    /** 首次页面加载完成：通知页面撤掉 logo 遮罩。 */
    var onPageReady: (Int) -> Unit = {}
    /** 摄像头等 WebView 权限：交给页面申请运行时权限后再 grant/deny。 */
    var onPermissionRequest: (PermissionRequest) -> Unit = { it.deny() }
    /** 定位权限：同样走运行时授权。 */
    var onGeoPermission: (String, GeolocationPermissions.Callback) -> Unit = { _, cb -> cb.invoke(null, false, false) }
    /** 从菜单点「教评助手」后置位：自动切到评课页并处理厦大账号登录，完成后清掉。 */
    var isEvalEntryPending: () -> Boolean = { false }
    var clearEvalEntry: () -> Unit = {}
    /** 原生覆盖界面是否开启：教评脚本注入时带上原生标记，HTML 面板不再创建。 */
    var nativeEval: () -> Boolean = { false }
    /** App 当前深浅主题：只传给网页读取，不强制改网页配色。 */
    var darkTheme: () -> Boolean = { false }
    /** 当前显示中的窗口 id：非活动窗口的回调只记状态，不改地址栏与历史按钮。 */
    var activeId: () -> Int = { 0 }
    /** window.open / target=_blank：创建一个带窗口令牌的新 WebView。 */
    var createWindow: (Context) -> WebView? = { null }
    /** window.close：关掉对应窗口。 */
    var closeWindow: (Int) -> Unit = {}
    var onWindowUrl: (Int, String) -> Unit = { _, _ -> }
    var onWindowHistory: (Int, Boolean, Boolean) -> Unit = { _, _, _ -> }
    var onWindowReady: (Int) -> Unit = {}
    var onWindowTitle: (Int, String) -> Unit = { _, _ -> }
    /** 网页文件选择器：交给 Compose 的 StartActivityForResult 处理。 */
    var onFileChooser: (ValueCallback<Array<android.net.Uri>>, FileChooserParams) -> Boolean = { _, _ -> false }

    fun update(
        url: () -> String,
        username: () -> String,
        password: () -> String,
        loggedIn: () -> Boolean = { false },
        remember: () -> Boolean,
        store: AssistantSettings?,
        onUrl: (Int, String) -> Unit,
        onHistory: (Int, Boolean, Boolean) -> Unit,
        onReady: (Int) -> Unit = {},
        onPermission: (PermissionRequest) -> Unit = { it.deny() },
        onGeo: (String, GeolocationPermissions.Callback) -> Unit = { _, cb -> cb.invoke(null, false, false) },
        isEvalEntryPending: () -> Boolean = { false },
        clearEvalEntry: () -> Unit = {},
        nativeEval: () -> Boolean = { false },
        dark: () -> Boolean = { false },
        activeWindow: () -> Int = { 0 },
        newWindow: (Context) -> WebView? = { null },
        close: (Int) -> Unit = {},
        windowUrl: (Int, String) -> Unit = { _, _ -> },
        windowHistory: (Int, Boolean, Boolean) -> Unit = { _, _, _ -> },
        windowReady: (Int) -> Unit = {},
        windowTitle: (Int, String) -> Unit = { _, _ -> },
        fileChooser: (ValueCallback<Array<android.net.Uri>>, FileChooserParams) -> Boolean = { _, _ -> false },
    ) {
        currentUrl = url
        appUsername = username
        appPassword = password
        appLoggedIn = loggedIn
        rememberPassword = remember
        loginStore = store
        onUrlChanged = onUrl
        onWindowHistoryChanged = onHistory
        onPageReady = onReady
        onPermissionRequest = onPermission
        onGeoPermission = onGeo
        this.isEvalEntryPending = isEvalEntryPending
        this.clearEvalEntry = clearEvalEntry
        this.nativeEval = nativeEval
        darkTheme = dark
        activeId = activeWindow
        createWindow = newWindow
        closeWindow = close
        onWindowUrl = windowUrl
        onWindowHistory = windowHistory
        onWindowReady = windowReady
        onWindowTitle = windowTitle
        onFileChooser = fileChooser
    }

    fun reset() = update({ WEB_START_URL }, { "" }, { "" }, { false }, { false }, null,
        { _, _ -> }, { _, _, _ -> }, { _ -> })
}

/** 从 AndroidView factory 的 Context 链里取出 Activity（Compose 可能包了 ContextThemeWrapper）。 */
private fun activityFrom(context: Context): Activity? {
    var current: Context? = context
    while (current != null) {
        if (current is Activity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}

/**
 * WebView 的构造上下文：以 Activity 为 base 拿到窗口令牌，只把输入法服务交回 applicationContext。
 *
 * 真机结论（见《网页页交互bug-排查结论-v374回退.md》）：applicationContext 创建的 WebView
 * 没有 Activity 窗口令牌，原生 select 下拉及依赖窗口令牌的原生弹层会静默弹不出；
 * 整体换成 Activity 上下文虽修好 select，却让 IME/insets 关系发生变化，出现
 * 「无法正确调起输入法、底栏消失」的回归。这里保留 Activity 的窗口、布局、主题等
 * 服务（弹层按 ① 的口径正常创建），只把 INPUT_METHOD_SERVICE 贴回 v373 的应用上下文
 * 口径，目标是拿窗口令牌修 select 的同时不改动 IME/insets 分发。
 */
private fun siteWebViewContext(ctx: Context): Context {
    val activity = activityFrom(ctx) ?: return ctx.applicationContext
    val app = ctx.applicationContext
    return object : ContextWrapper(activity) {
        override fun getSystemService(name: String): Any? =
            if (name == Context.INPUT_METHOD_SERVICE) app.getSystemService(name)
            else super.getSystemService(name)
    }
}

/** 一个窗口：独立 WebView（各自历史、脚本、会话），容器里只挂活动窗口。 */
private class SiteWindow(val id: Int, val view: WebView, var url: String, var title: String = "")

/** 关闭教评覆盖层后不让脚本自带 HTML 面板再冒出来。 */
private const val EVAL_PANEL_HIDE_JS =
    "(function(){window.__xmuNativeEval=true;document.querySelectorAll('#xmu-panel').forEach(function(p){p.remove()});})()"

/** 构建一份配置完整的 WebView。 */
@SuppressLint("SetJavaScriptEnabled")
private fun createSiteWebView(
    ctx: Context,
    binding: SiteWebViewBinding,
    windowId: Int,
    initialUrl: String?,
): WebView {
    var loadStarted = false
    var filledUrl: String? = null
    var evalEntrySeq = 0
    return WebView(siteWebViewContext(ctx)).apply {
        // Compose 的 AndroidView factory 创建的 View 不带 layoutParams，WebView 初始视口
        // 高度会被固定成 0 —— 校方页面的 vh / height:100% 全算成 0，表现是白屏或压扁。
        layoutParams = android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
        )
        // 关闭 WebView 的系统自动填充：否则键盘上方会出现系统那条只认一个账号的建议，
        // 与 App 自己的账号建议条并排冲突。DOM 上的 autocomplete=off 浏览器并不保证遵守，
        // 必须在 View 层直接退出系统 autofill。
        importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.setGeolocationEnabled(true)
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        // 多窗口与原生能力：window.open / target=_blank 交给 onCreateWindow 建新窗口，
        // 网页自发的弹窗也允许；其余几项补齐「点了没反应」的常见缺口。
        settings.setSupportMultipleWindows(true)
        settings.setJavaScriptCanOpenWindowsAutomatically(true)
        settings.setMediaPlaybackRequiresUserGesture(false)
        settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                binding.onPermissionRequest(request)
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?,
            ) {
                if (origin != null && callback != null) binding.onGeoPermission(origin, callback)
            }

            /** window.open / target=_blank：新建带 Activity 窗口令牌的 WebView 并交给内核。 */
            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message,
            ): Boolean {
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val created = binding.createWindow(view.context) ?: return false
                transport.webView = created
                resultMsg.sendToTarget()
                return true
            }

            /** window.close：关掉这个窗口，回上一个窗口。 */
            override fun onCloseWindow(window: WebView) {
                binding.closeWindow(windowId)
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                binding.onWindowTitle(windowId, title.orEmpty())
            }

            // JS 弹框：applicationContext 下会静默吞掉，这里统一用原生对话框接住。
            override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult?): Boolean {
                val r = result ?: return false
                AlertDialog.Builder(view.context)
                    .setMessage(message.orEmpty())
                    .setPositiveButton("确定") { _, _ -> r.confirm() }
                    .setOnCancelListener { r.cancel() }
                    .show()
                return true
            }

            override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult?): Boolean {
                val r = result ?: return false
                AlertDialog.Builder(view.context)
                    .setMessage(message.orEmpty())
                    .setPositiveButton("确定") { _, _ -> r.confirm() }
                    .setNegativeButton("取消") { _, _ -> r.cancel() }
                    .setOnCancelListener { r.cancel() }
                    .show()
                return true
            }

            override fun onJsPrompt(
                view: WebView,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: JsPromptResult?,
            ): Boolean {
                val r = result ?: return false
                val input = EditText(view.context).apply { setText(defaultValue.orEmpty()) }
                AlertDialog.Builder(view.context)
                    .setMessage(message.orEmpty())
                    .setView(input)
                    .setPositiveButton("确定") { _, _ -> r.confirm(input.text.toString()) }
                    .setNegativeButton("取消") { _, _ -> r.cancel() }
                    .setOnCancelListener { r.cancel() }
                    .show()
                return true
            }

            /** <input type=file>：走系统文件选择，结果回传给网页。 */
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<android.net.Uri>>?,
                fileChooserParams: FileChooserParams?,
            ): Boolean {
                val cb = filePathCallback ?: return false
                val params = fileChooserParams ?: return false
                return binding.onFileChooser(cb, params)
            }
        }
        // 统一认证登录页点「登录」时把账号密码回传给原生（只写本地加密存储）。
        // 只接受 ids 域发起的调用，别的网页调了直接丢。
        addJavascriptInterface(object {
            @JavascriptInterface
            fun saveLogin(username: String?, password: String?) {
                val user = username?.trim().orEmpty()
                val secret = password.orEmpty()
                if (user.isEmpty() || secret.isEmpty()) return
                val host = runCatching { android.net.Uri.parse(url).host }.getOrNull()
                if (!host.equals("ids.xmu.edu.cn", ignoreCase = true)) return
                post {
                    val store = binding.loginStore ?: return@post
                    store.webLoginUser = user
                    if (store.webLoginFillPassword) store.webLoginPassword = secret
                }
            }
        }, "XmuLoginBridge")
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                val upgraded = upgradeIdsToHttps(request.url.toString())
                if (upgraded != null) {
                    view.loadUrl(upgraded)
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (!url.isNullOrBlank()) binding.onUrlChanged(windowId, url)
                binding.onWindowHistoryChanged(windowId, view.canGoBack(), view.canGoForward())
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                // SPA 路由（pushState 切课程页）不会触发 onPageStarted/onPageFinished，
                // 在这里同步真实地址与前进后退状态，地址栏与返回键判断才跟得上。
                if (!url.isNullOrBlank()) binding.onUrlChanged(windowId, url)
                binding.onWindowHistoryChanged(windowId, view.canGoBack(), view.canGoForward())
                view.pushTheme(binding.darkTheme())
            }

            override fun onPageFinished(view: WebView, url: String) {
                binding.onPageReady(windowId)
                view.pushTheme(binding.darkTheme())
                if (!url.isNullOrBlank()) binding.onUrlChanged(windowId, url)
                binding.onWindowHistoryChanged(windowId, view.canGoBack(), view.canGoForward())
                // 教评系统页面：从菜单进入时先自动走「评课页 + 厦大账号登录」，完成后注入教评助手；
                // 平时浏览教评站点则沿用原扩展做法直接注入。
                if (isIqaHost(url) && binding.nativeEval()) {
                    if (binding.isEvalEntryPending()) {
                        val seq = ++evalEntrySeq
                        driveIqaEntry(view, ctx, binding, seq, { seq == evalEntrySeq }, 0)
                    } else {
                        evalEntrySeq++
                        loadEvalAssistantScript(ctx)?.takeIf { it.isNotBlank() }?.let { script ->
                            val nativePrefix = if (binding.nativeEval()) "window.__xmuNativeEval = true;\n" else ""
                            view.evaluateJavascript(nativePrefix + script, null)
                        }
                    }
                } else {
                    // 离开教评域（如跳到统一认证）：停掉上一轮轮询，等回教评域后由新的 onPageFinished 重新驱动。
                    evalEntrySeq++
                }
                if (isIdsLoginUrl(url)) {
                    view.evaluateJavascript(loginCaptureScript(), null)
                    if (url != filledUrl) {
                        filledUrl = url
                        val store = binding.loginStore
                        val appUser = binding.appUsername()
                        // 「跟随 App」只在 App 真处于登录态时生效：退出登录后表单里仍留着上次输入的
                        // 账号（username/password 状态不清），不能拿它当作已登录继续自动登录。
                        val appActive = binding.appLoggedIn() && appUser.isNotBlank()
                        // 默认跟随 App 账号；从「更多 → 切换 ids 账号」选过之后，
                        // 改读网站自己的身份，不能被 App 账号盖掉（v330 未自动填入的根因）。
                        val followApp = store?.webLoginFollowApp ?: true
                        val account = when {
                            followApp && appActive -> appUser
                            // App 未登录时只预填上次真正用过的网站账号（仅账号、不填密码、不自动提交）。
                            followApp -> store?.lastWebLoginAccount.orEmpty()
                                .ifBlank { store?.webLoginUser.orEmpty() }
                            else -> store?.webLoginUser.orEmpty()
                        }
                        if (account.isNotBlank()) {
                            val secret = when {
                                // 跟随 App 且 App 已登录：用 App 记住的密码（关掉记住密码则只填账号）。
                                followApp && appActive ->
                                    if (binding.rememberPassword()) binding.appPassword().ifBlank { null } else null
                                // 跟随 App 但 App 已退出：不拿网站缓存密码代登，只留账号在框里。
                                followApp -> null
                                // 独立网站账号：只看网站自己的填密码开关，不自动提交。
                                store?.webLoginFillPassword == true -> store.webLoginPassword.ifBlank { null }
                                else -> null
                            }
                            val autoLogin = followApp && appActive && secret != null
                            view.postDelayed({
                                store?.lastWebLoginAccount = account
                                // 用户此前正在打字（键盘已弹）时，填充脚本会重排表单
                                // （showPcLogin 切换面板 → 焦点丢失 → 键盘收起），表现为
                                // 「第一次填完就得再点一次」。填完若键盘掉了，补弹一次。
                                val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE)
                                    as? android.view.inputmethod.InputMethodManager
                                val hadIme = imeVisible(view)
                                // 只有「跟随 App + App 已登录 + 拿到密码」才自动点登录；
                                // 其余情况（App 已退出 / 独立网站账号）只填不提交，等用户自己点。
                                view.evaluateJavascript(
                                    autofillScript(account, secret, autoLogin = autoLogin),
                                    null,
                                )
                                if (hadIme) {
                                    view.postDelayed({
                                        if (!imeVisible(view)) {
                                            view.requestFocus()
                                            imm?.showSoftInput(view, 0)
                                        }
                                    }, 700)
                                }
                            }, 350)
                        }
                    }
                }
                view.postDelayed({ view.evaluateJavascript(UNCLAMP_JS, null) }, 900)
                view.postDelayed({ view.evaluateJavascript(UNCLAMP_JS, null) }, 2600)
                view.postDelayed({ view.evaluateJavascript(UNCLAMP_JS, null) }, 4500)
            }
        }
        // 必须等 WebView 完成布局再加载：0 尺寸下 loadUrl 会让 vh 全算成 0。
        addOnLayoutChangeListener(object : android.view.View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: android.view.View,
                left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
            ) {
                if (v.width <= 0 || v.height <= 0 || loadStarted) return
                loadStarted = true
                v.removeOnLayoutChangeListener(this)
                // window.open 的新窗口由内核自己 loadUrl，这里不抢跑（0 尺寸下加载会算错 vh）。
                val target = initialUrl ?: return
                if (target.isNotBlank()) (v as WebView).loadUrl(upgradeIdsToHttps(target) ?: target)
            }
        })
    }
}

/**
 * -1 屏（网站）：左侧圆角地址框 + 整块 WebView。
 *
 * 只做五项：网址输入 / 确认后跳转 / 前进后退 / 收藏（内置网页）/ 脚本（内置教评助手）。
 * 不做站点宫格、不做搜索、不做多标签；关闭所有网页后回落 Bing 官网。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun WebSitesPage(
    /** 当前 App 登录账号：统一认证页直接填它，不再用网站页自己的登录信息。 */
    appUsername: String = "",
    appPassword: String = "",
    /** App 当前是否已登录；false 时「跟随 App 登录」不再自动填充密码/自动提交。 */
    appLoggedIn: Boolean = false,
    /** 是否记住密码：关掉时只填账号，密码框留空。 */
    rememberPassword: Boolean = false,
    /** 本机已记住的账号：供「更多 → 切换 ids 账号」选择网站自动填充身份。 */
    savedAccounts: List<Pair<String, String>> = emptyList(),
    /** 首页下拉刷新网站：序号变化时重载当前网页。 */
    refreshSeq: Int = 0,
    /** 外部页（作业页的测试条目）指定要打开的地址与请求序号；序号变化才消费一次。 */
    requestedUrl: String = "",
    requestedSeq: Int = 0,
    /** 首页「教评助手」入口：序号变化时自动切到评课页并处理登录/注入，只消费一次。 */
    evalEntrySeq: Int = 0,
    /** 底栏「网站」键在网站页重入：关掉教评覆盖层与教评页，正常进网页页。 */
    reenterSeq: Int = 0,
    /** 应用内提示（走 ToastBar，位于底栏上方，不遮挡底栏）。 */
    show: (String) -> Unit = {},
) {
    val context = LocalContext.current
    // 只传值：把 App 主题交给网页读取，不注入 CSS 覆盖校方页面配色。
    val darkTheme = LocalXmuDarkTheme.current
    // 摄像头 / 定位：全部站点都按用户口径放开，但仍走一次系统运行时授权。
    var pendingCameraRequest by remember { mutableStateOf<PermissionRequest?>(null) }
    var pendingGeoRequest by remember { mutableStateOf<Pair<String, GeolocationPermissions.Callback>?>(null) }
    val sitePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val cameraOk = results[Manifest.permission.CAMERA] == true
        pendingCameraRequest?.let { request ->
            val granted = request.resources.filter {
                it == PermissionRequest.RESOURCE_VIDEO_CAPTURE && cameraOk
            }
            if (granted.isNotEmpty()) request.grant(granted.toTypedArray()) else request.deny()
        }
        pendingCameraRequest = null
        val geoOk = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        pendingGeoRequest?.let { (origin, callback) -> callback.invoke(origin, geoOk, false) }
        pendingGeoRequest = null
    }
    fun requestSitePermissions() {
        sitePermissionLauncher.launch(
            arrayOf(
                Manifest.permission.CAMERA,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
        )
    }
    // 多窗口：每个窗口一个独立 WebView，容器内只挂活动窗口的 View，其余保留实例与历史。
    var windows by remember { mutableStateOf(listOf<SiteWindow>()) }
    var activeId by rememberSaveable { mutableIntStateOf(0) }
    var nextWindowId by rememberSaveable { mutableIntStateOf(1) }
    var windowsOpen by remember { mutableStateOf(false) }
    var exitConfirmOpen by remember { mutableStateOf(false) }
    // 现有代码里所有 webView?.xxx 自动指向活动窗口，无需逐处改。
    val webView: WebView? = windows.firstOrNull { it.id == activeId }?.view
    // ++/key 变化会重建 WebView：清掉 cookie 后旧 WebView 的内存会话仍可能免登，
    // 必须连内核实例一起换掉才真正退出旧账号。
    var webViewGeneration by remember { mutableIntStateOf(0) }
    // <input type=file> 的回调：由系统文件选择器结果回传网页。
    var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<android.net.Uri>>?>(null) }
    val fileChooserLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        pendingFileCallback?.onReceiveValue(FileChooserParams.parseResult(result.resultCode, result.data))
        pendingFileCallback = null
    }
    val binding = remember { SiteWebViewBinding() }
    // 见下方 AndroidView 处的注释：顶栏先出帧，WebView 晚一帧再创建。
    var webViewReady by remember { mutableStateOf(false) }
    // 首屏遮罩：Web 内核构造与首屏网络都要时间，先拿主题底色 + logo 盖住，避免闪白。
    var pageReady by remember { mutableStateOf(false) }
    val coverAlpha by animateFloatAsState(if (pageReady) 0f else 1f, label = "siteCover")
    LaunchedEffect(Unit) {
        // 加载失败（断网 / 错误页）时 onPageFinished 仍会来，这里兜底防遮罩永久盖住。
        delay(4000)
        pageReady = true
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        webViewReady = true
    }
    // 首页下拉刷新网站：序号变了就重载当前页。刚进入页面时 WebView 本来会按 currentUrl
    // 重新加载一次，所以首帧只需记下已消费的序号，不重复 reload。
    var appliedRefreshSeq by rememberSaveable { mutableIntStateOf(refreshSeq) }
    LaunchedEffect(refreshSeq, webViewReady, webView) {
        if (refreshSeq == appliedRefreshSeq || !webViewReady) return@LaunchedEffect
        val view = webView
        appliedRefreshSeq = refreshSeq
        if (view != null) view.reload()
    }
    // 外部指定打开（如作业页点测试）：若本次请求还没消费，首帧地址直接用请求地址，
    // 避免 WebView 先按保存的旧地址加载一次再被覆盖。
    var appliedRequestSeq by rememberSaveable { mutableIntStateOf(0) }
    val pendingOpenUrl = if (requestedSeq > appliedRequestSeq && requestedUrl.isNotBlank()) requestedUrl else ""
    var currentUrl by rememberSaveable { mutableStateOf(pendingOpenUrl.ifBlank { WEB_START_URL }) }
    // 工具行（v291 恢复）：后退 / 前进依赖 WebView 历史状态，地址框走 BasicTextField。
    val focus = LocalFocusManager.current
    // 地址框显示真实网址：未聚焦时只读展示 currentUrl，点进去才切到可编辑草稿（全选，键入即替换）。
    var addressFocused by remember { mutableStateOf(false) }
    // 单行显示完整网址：未聚焦时光标回到开头，地址栏总是从开头展示真实网址；
    // 聚焦后为单行横向滚动输入，拖选择手柄到行尾会自动滚动（不再换行撑高顶栏）。
    var addressDraft by remember { mutableStateOf(TextFieldValue(currentUrl, TextRange(0))) }
    LaunchedEffect(currentUrl, addressFocused) {
        if (!addressFocused && addressDraft.text != currentUrl) {
            addressDraft = TextFieldValue(currentUrl, TextRange(0))
        }
    }
    var canBack by remember { mutableStateOf(false) }
    var canForward by remember { mutableStateOf(false) }
    var bookmarksOpen by remember { mutableStateOf(false) }
    var scriptOpen by remember { mutableStateOf(false) }
    var idsAccountOpen by remember { mutableStateOf(false) }
    // 菜单点「教评助手」后：自动切评课页、未登录自动点厦大账号登录，完成后清掉。
    var evalEntryPending by remember { mutableStateOf(false) }
    // 教评助手原生覆盖界面：Compose 界面盖在 WebView 之上，脚本仍在底层 DOM 上跑。
    var evalOverlayOpen by rememberSaveable { mutableStateOf(false) }
    var evalState by remember { mutableStateOf(EvalNativeState()) }
    // 账号建议浮条：键盘弹出（网页输入框聚焦）时出现，键盘收起或点选后隐藏。
    // 不走网页 focus 事件：校方登录页会重建 DOM，监听器容易丢；原生看 IME 可见最可靠。
    var suggestHidden by remember { mutableStateOf(false) }
    // 加密 prefs 是进程级单例，主界面已预热；这里拿不到就退化成不填充。
    val loginStore = remember { runCatching { AssistantSettings(context) }.getOrNull() }
    fun updateWindowUrl(id: Int, url: String) {
        val w = windows.firstOrNull { it.id == id } ?: return
        w.url = url
        if (id == activeId) currentUrl = url
    }
    fun updateWindowTitle(id: Int, title: String) {
        windows.firstOrNull { it.id == id }?.title = title
    }
    fun attachActiveWindow(container: FrameLayout) {
        val active = windows.firstOrNull { it.id == activeId } ?: return
        if (active.view.parent !== container) {
            container.removeAllViews()
            container.addView(active.view)
        }
    }
    /** 新窗口：initialUrl 为空时由 window.open 内核自己 loadUrl。 */
    fun newWindow(ctx: Context, initialUrl: String?): SiteWindow? {
        val id = nextWindowId++
        val view = createSiteWebView(ctx, binding, id, initialUrl)
        val w = SiteWindow(id, view, initialUrl ?: WEB_START_URL)
        windows = windows + w
        activeId = id
        currentUrl = w.url
        return w
    }
    /** 关窗口：最后一个窗口不销毁，回畅课首页，保住「首页保持畅课」。 */
    fun closeWindow(id: Int) {
        val target = windows.firstOrNull { it.id == id } ?: return
        val rest = windows - target
        if (rest.isEmpty()) {
            target.url = WEB_START_URL
            target.view.loadUrl(WEB_START_URL)
            windows = listOf(target)
            activeId = id
            currentUrl = WEB_START_URL
            return
        }
        windows = rest
        target.view.destroy()
        if (activeId == id) {
            val next = rest.last()
            activeId = next.id
            currentUrl = next.url
        }
    }
    /** 关掉教评覆盖层：不显示脚本自带 HTML 面板，也不再驱动教评入口。 */
    fun closeEvalOverlay() {
        evalOverlayOpen = false
        evalEntryPending = false
        webView?.evaluateJavascript(EVAL_PANEL_HIDE_JS, null)
    }

    // 每次组合都刷新桥，避免页面参数（账号 / 记住密码）变了而 Client 仍读旧值。
    SideEffect {
        binding.update(
            url = { currentUrl },
            username = { appUsername },
            password = { appPassword },
            loggedIn = { appLoggedIn },
            remember = { rememberPassword },
            store = loginStore,
            onUrl = { id, url -> updateWindowUrl(id, url) },
            onHistory = { id, back, forward ->
                if (id == activeId) { canBack = back; canForward = forward }
            },
            onReady = { id -> if (id == activeId) pageReady = true },
            onPermission = { request ->
                pendingCameraRequest = request
                requestSitePermissions()
            },
            onGeo = { origin, callback ->
                pendingGeoRequest = origin to callback
                requestSitePermissions()
            },
            isEvalEntryPending = { evalEntryPending },
            clearEvalEntry = { evalEntryPending = false },
            nativeEval = { evalOverlayOpen },
            dark = { darkTheme },
            activeWindow = { activeId },
            newWindow = { c -> newWindow(c, null)?.view },
            close = { id -> closeWindow(id) },
            windowUrl = { id, url -> updateWindowUrl(id, url) },
            windowHistory = { id, back, forward ->
                if (id == activeId) { canBack = back; canForward = forward }
            },
            windowReady = { id -> if (id == activeId) pageReady = true },
            windowTitle = { id, title -> updateWindowTitle(id, title) },
            fileChooser = { cb, params ->
                pendingFileCallback = cb
                runCatching { fileChooserLauncher.launch(params.createIntent()) }.isSuccess
            },
        )
    }
    // 主题切换后不用重载网页：给全部窗口重推一次值（此前只推活动窗口，
    // 非活动窗口切回来时可能还留着旧主题），并在下一帧 DOM 就绪后再补推一次。
    LaunchedEffect(darkTheme, windows.size, activeId) {
        windows.forEach { w -> w.view.pushTheme(darkTheme) }
        webView?.post { windows.forEach { w -> w.view.pushTheme(darkTheme) } }
    }
    // 教评助手原生遮盖层只在教评域显示：外部跳转（点测试进网站页）或切到非教评地址时自动关闭。
    LaunchedEffect(currentUrl, evalOverlayOpen, evalEntryPending) {
        // 入口流程会经过统一认证（非教评域），此时不要误关覆盖层，否则首次进入像没弹出来。
        if (evalOverlayOpen && !evalEntryPending && !isIqaHost(currentUrl)) evalOverlayOpen = false
    }

    fun load(target: String) {
        // loadUrl 不经过 shouldOverrideUrlLoading，这里也要做一次 http→https 升级，
        // 否则恢复出来的旧地址（http://ids...）会被安全策略拦成错误页。
        val safe = upgradeIdsToHttps(target) ?: target
        currentUrl = safe
        webView?.loadUrl(safe)
    }

    // 外部请求（测试条目跳网站页）：页面可能是重建的（rememberSaveable 恢复旧地址），
    // 等 WebView 就绪后把地址切过去；已有 WebView 则直接 load。
    LaunchedEffect(requestedSeq, webViewReady) {
        if (requestedSeq <= appliedRequestSeq || requestedUrl.isBlank() || !webViewReady) return@LaunchedEffect
        val safe = upgradeIdsToHttps(requestedUrl) ?: requestedUrl
        appliedRequestSeq = requestedSeq
        if (currentUrl != safe) load(safe)
    }

    fun launchEvalAssistant() {
        val view = webView
        if (view == null) {
            show("网页还没准备好")
            return
        }
        val script = loadEvalAssistantScript(context)
        if (script.isNullOrBlank()) {
            show("教评助手脚本缺失")
            return
        }
        // 用 WebView 的真实地址：SPA 路由跳转（如未登录被守卫带到 /login_xd）后
        // 组件的 currentUrl 可能还停在旧路径上。
        val liveUrl = view.url ?: currentUrl
        if (isIqaPkUrl(liveUrl)) {
            // 已在评课页：不重载，直接注入（已加载过则只刷新原生界面状态）。
            evalEntryPending = false
            view.evaluateJavascript("window.__xmuNativeEval = true;\n" + script, null)
        } else {
            // 不在评课页（含不在教评站）：自动切到评课页，由入口流程处理登录与注入。
            evalEntryPending = true
            view.loadUrl(IQA_EVAL_URL)
        }
    }
    /** 向底层教评脚本下发原生指令（action + 字符串参数）。 */
    fun sendEvalCommand(action: String, arg: String = "") {
        val view = webView ?: return
        view.evaluateJavascript(evalNativeCmdScript(action, arg), null)
    }
    // 原生覆盖界面打开时轮询教评脚本状态：脚本在底层 DOM 执行，界面由这里的 Compose 渲染。
    LaunchedEffect(evalOverlayOpen, webViewReady, webView) {
        if (!evalOverlayOpen) return@LaunchedEffect
        var lastOkAt = 0L
        while (true) {
            val view = webView
            if (view != null) {
                view.evaluateJavascript("(window.__xmuEvalNative ? window.__xmuEvalNative.getState() : '')") { raw ->
                    val parsed = parseEvalNativeState(raw)
                    val now = SystemClock.uptimeMillis()
                    if (parsed != null) {
                        evalState = parsed
                        lastOkAt = now
                    } else if (lastOkAt == 0L || now - lastOkAt > 1200L) {
                        // 页面在跳转（如去统一认证）或脚本尚未注入：显示等待态而不是旧数据。
                        evalState = EvalNativeState(available = false)
                    }
                }
            }
            delay(600)
        }
    }
    // 首页「教评助手」：进网页页后自动进入评课页（未登录点厦大账号登录），注入脚本。
    // 等 WebView 真正创建后再消费序号；WebView 还没创建时保留序号，创建后重跑本 effect。
    var appliedEvalSeq by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(evalEntrySeq, webViewReady, webView) {
        if (evalEntrySeq <= appliedEvalSeq || !webViewReady) return@LaunchedEffect
        webView ?: return@LaunchedEffect
        appliedEvalSeq = evalEntrySeq
        evalOverlayOpen = true
        launchEvalAssistant()
    }
    // 底栏「网站」键在网站页重入：关闭覆盖层与教评页，收掉多余窗口，正常进网页页。
    var appliedReenterSeq by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(reenterSeq) {
        if (reenterSeq == 0 || reenterSeq <= appliedReenterSeq) return@LaunchedEffect
        appliedReenterSeq = reenterSeq
        evalOverlayOpen = false
        evalEntryPending = false
        webView?.evaluateJavascript(EVAL_PANEL_HIDE_JS, null)
        val all = windows
        val keep = all.firstOrNull()
        all.drop(1).forEach { it.view.destroy() }
        if (keep != null) {
            windows = listOf(keep)
            activeId = keep.id
            keep.url = WEB_START_URL
            currentUrl = WEB_START_URL
            addressDraft = TextFieldValue(WEB_START_URL, TextRange(0))
            keep.view.loadUrl(WEB_START_URL)
        }
    }

    // 重置换代：连续触发时只认最后一次回调，避免旧回调把新页面又重置掉。
    var resetSeq by remember { mutableIntStateOf(0) }

    /**
     * 清掉整个网站会话并重建 WebView，再从默认站点「畅课」开始；未登录由校方链路跳认证。
     *
     * 必须等 cookie 清理回调后再重建：`removeAllCookies` 是异步的，抢跑重建会让新 WebView
     * 带着旧 cookie 加载，表现为「切换登录后网站还是原账号」。
     */
    fun resetWebSession(message: String? = null, hideSuggest: Boolean = false) {
        resetSeq += 1
        val token = resetSeq
        pageReady = false
        WebLoginCookieCleaner.clearAsync(context, webView) {
            if (token != resetSeq) return@clearAsync
            webViewGeneration++
            currentUrl = WEB_START_URL
            addressDraft = TextFieldValue(WEB_START_URL, TextRange(0))
            addressFocused = false
            suggestHidden = hideSuggest
            if (message != null) show(message)
        }
    }

    // 登出时 Main 侧置位：网站页可能还没打开，下次进来也要丢掉旧 URL 与旧会话。
    // 页面正开着时 appUsername 由非空变空也会走到这里（两条路都覆盖）。
    // 登出时 Main 侧置位 invalidated；页面正开着时按「已登录 → 未登录」的跃迁兜底重置。
    // 注意不能拿 appUsername 是否为空当登录态：退出登录后表单仍保留上次输入的账号。
    var lastAppActive by remember { mutableStateOf(appLoggedIn && appUsername.isNotBlank()) }
    LaunchedEffect(appLoggedIn, appUsername) {
        val store = loginStore
        val invalidated = store?.webSessionInvalidated == true
        val nowActive = appLoggedIn && appUsername.isNotBlank()
        if (invalidated || (lastAppActive && !nowActive)) {
            resetWebSession()
            if (store != null) store.webSessionInvalidated = false
        }
        lastAppActive = nowActive
    }

    fun submitAddress() {
        val text = addressDraft.text.replace("\n", "").trim()
        if (text.isEmpty()) return
        val target = normalizeAddress(text)
        if (target == null) {
            show("只接受网址，不做搜索")
            return
        }
        addressDraft = TextFieldValue("")
        focus.clearFocus()
        load(target)
    }

    // 返回：先在网页历史里逐级退（课程页一路退回根页）；历史退到头且不在畅课首页 → 回畅课首页；
    // 畅课首页视为站点根，按返回需二次确认后再退出 App（不直接退）。
    fun navigateBack(): Boolean {
        val view = webView
        if (view != null && view.canGoBack()) {
            view.goBack()
            return true
        }
        // 多窗口：历史退到头就关掉当前窗口，退出动作变成关闭窗口。
        if (windows.size > 1) {
            closeWindow(activeId)
            return true
        }
        if (isChangkeHomeUrl(currentUrl)) return false
        // 历史到头且不在畅课首页：回到畅课首页。用 location.replace 不新增历史，
        // 避免「首页按返回又退回课程页」来回打转；也绝不清历史（清历史会把 SPA 已 push 的
        // 路由记录一并抹掉，表现为 /search 的「取消」(router.go(-1)) 退不回去）。
        addressDraft = TextFieldValue("")
        focus.clearFocus()
        val target = upgradeIdsToHttps(WEB_START_URL) ?: WEB_START_URL
        currentUrl = target
        if (view != null) {
            view.evaluateJavascript("location.replace('$target')", null)
        }
        return true
    }
    val atHomeRoot = isChangkeHomeUrl(currentUrl)
    val hostActivity = remember(context) { activityFrom(context) }
    BackHandler(enabled = atHomeRoot) {
        if (windows.size > 1) closeWindow(activeId) else exitConfirmOpen = true
    }
    // 首页退出不用 toast，改成确认/取消弹窗。
    if (exitConfirmOpen) {
        AppDialog(
            onDismissRequest = { exitConfirmOpen = false },
            title = { PrivacyText("退出应用") },
            text = { PrivacyText("确定退出虾大助手Plus吗") },
            dismissButton = {
                TextButton(onClick = { exitConfirmOpen = false }) { PrivacyText("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    exitConfirmOpen = false
                    hostActivity?.finish()
                }) { PrivacyText("确定") }
            },
        )
    }
    BackHandler(enabled = !atHomeRoot) {
        navigateBack()
    }

    // 底栏是浮层：网页整块铺满，必须自己让出栏高，否则最后一行被栏压住。
    Box(Modifier.fillMaxSize().padding(bottom = NavBarHeight)) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val backAvailable = !isChangkeHomeUrl(currentUrl)
            IconButton(
                onClick = { navigateBack() },
                enabled = backAvailable,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_nav_back),
                    contentDescription = "后退",
                    modifier = Modifier.size(17.dp),
                    tint = if (backAvailable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                )
            }
            IconButton(
                onClick = { webView?.goForward() },
                enabled = canForward,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_nav_forward),
                    contentDescription = "前进",
                    modifier = Modifier.size(17.dp),
                    tint = if (canForward) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                )
            }
            AddressField(
                value = addressDraft,
                hint = "输入网址",
                onValueChange = { addressDraft = it },
                onFocusChanged = { focused ->
                    if (focused) {
                        if (addressDraft.text != currentUrl) {
                            addressDraft = TextFieldValue(currentUrl, TextRange(currentUrl.length))
                        }
                        addressFocused = true
                    } else {
                        // 失焦即放弃未提交的编辑，恢复显示当前真实网址（光标放开头）。
                        addressFocused = false
                        addressDraft = TextFieldValue(currentUrl, TextRange(0))
                    }
                },
                onSubmit = { submitAddress() },
                modifier = Modifier.weight(1f),
            )
            Box {
                IconButton(onClick = { bookmarksOpen = true }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_nav_bookmark),
                        contentDescription = "收藏",
                        modifier = Modifier.size(17.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = bookmarksOpen, onDismissRequest = { bookmarksOpen = false }, containerColor = MaterialTheme.colorScheme.surface) {
                    builtInSites.forEach { site ->
                        DropdownMenuItem(
                            text = {
                                PrivacyText(
                                    // 收藏只显示域名，够辨识又不啰嗦（统一认证显示成 ids.xmu.edu.cn）。
                                    "${site.name} · ${android.net.Uri.parse(site.url).host ?: site.url}",
                                )
                            },
                            onClick = {
                                bookmarksOpen = false
                                addressDraft = TextFieldValue("")
                                focus.clearFocus()
                                // 书签默认新窗口打开，不影响畅课首页所在的窗口。
                                newWindow(context, site.url)
                            },
                        )
                    }
                }
            }
            Box {
                IconButton(onClick = { scriptOpen = true }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_nav_code),
                        contentDescription = "更多",
                        modifier = Modifier.size(17.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = scriptOpen, onDismissRequest = { scriptOpen = false }, containerColor = MaterialTheme.colorScheme.surface) {
                    DropdownMenuItem(
                        text = { PrivacyText("刷新") },
                        onClick = {
                            scriptOpen = false
                            webView?.reload()
                        },
                    )
                    DropdownMenuItem(
                        text = { PrivacyText("窗口 · ${windows.size}") },
                        onClick = {
                            scriptOpen = false
                            windowsOpen = true
                        },
                    )
                    DropdownMenuItem(
                        text = { PrivacyText("新建窗口") },
                        onClick = {
                            scriptOpen = false
                            newWindow(context, WEB_START_URL)
                        },
                    )
                    DropdownMenuItem(
                        text = { PrivacyText("切换登录") },
                        onClick = {
                            scriptOpen = false
                            idsAccountOpen = true
                        },
                    )
                }
            }
        }

        // 填入账号条：贴在网址栏正下方的一小行胶囊，统一认证登录页有已记住账号时出现。
        // 点选后用脚本填入网页输入框并收起本条；离开登录页自动复位。
        val onIdsLogin = isIdsLoginUrl(currentUrl)
        LaunchedEffect(onIdsLogin) {
            if (!onIdsLogin) suggestHidden = false
        }
        if (onIdsLogin && !suggestHidden && savedAccounts.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    // 胶囊下的底板用浅灰色，与顶部白色网址栏明确分开；胶囊本身为白底。
                    .background(Color(0xFFE6E6E6))
                    .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                savedAccounts.forEach { (account, secret) ->
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, Color(0xFFC8C8C8)),
                        shadowElevation = 0.dp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable {
                                loginStore?.lastWebLoginAccount = account
                                webView?.evaluateJavascript(autofillScript(account, secret), null)
                                suggestHidden = true
                            },
                    ) {
                        PrivacyText(
                            account,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFF1C1C1C),
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            // WebView 的构造 + 首次布局 + 首次加载都在主线程上做，几百毫秒起步。
            // 和顶栏挤在同一帧里，观感就是「顶栏绘制异常慢」—— 先让顶栏单独出一帧，下一帧再挂 WebView。
            if (webViewReady) key(webViewGeneration) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val container = FrameLayout(ctx)
                        newWindow(ctx, WEB_START_URL)
                        attachActiveWindow(container)
                        container
                    },
                    update = { container -> attachActiveWindow(container) },
                    onRelease = { _ ->
                        windows.forEach { it.view.destroy() }
                        windows = emptyList()
                        activeId = 0
                    },
                )
            }
        }
    }
        // 首屏遮罩盖在工具行 + WebView 之上；淡出结束即离组合，不拦触摸。
        if (coverAlpha > 0.01f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(themeSurface())
                    .alpha(coverAlpha),
                contentAlignment = Alignment.Center,
            ) {
                AppLogo(Modifier.size(96.dp))
            }
        }
        if (evalOverlayOpen) {
            EvalAssistantOverlay(
                state = evalState,
                onCommand = { action, arg -> sendEvalCommand(action, arg) },
                onEnterPk = {
                    evalEntryPending = true
                    load(IQA_EVAL_URL)
                },
                onSaveSettings = { scores, t16, t17 ->
                    sendEvalCommand("save", buildEvalSettingsJson(scores, t16, t17))
                },
                onShow = show,
                onClose = { closeEvalOverlay() },
                modifier = Modifier.fillMaxSize().imePadding(),
            )
        }
    }

    DisposableEffect(Unit) {
        // WebView 的销毁交给 AndroidView 的 onRelease（重建时会先释放旧实例）。
        onDispose { evalOverlayOpen = false; evalEntryPending = false }
    }

    if (windowsOpen) {
        AppDialog(
            onDismissRequest = { windowsOpen = false },
            title = { PrivacyText("窗口 · ${windows.size}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    windows.forEach { w ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            PrivacyText(
                                (w.title.ifBlank { android.net.Uri.parse(w.url).host ?: w.url }) +
                                    if (w.id == activeId) " · 当前" else "",
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            TextButton(onClick = {
                                activeId = w.id
                                currentUrl = w.url
                                windowsOpen = false
                            }) { PrivacyText("切换") }
                            TextButton(onClick = { closeWindow(w.id) }) { PrivacyText("关闭") }
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { windowsOpen = false }) { PrivacyText("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    newWindow(context, WEB_START_URL)
                    windowsOpen = false
                }) { PrivacyText("新建窗口") }
            },
        )
    }

    if (idsAccountOpen) {
        val store = loginStore
        // 每次打开按当前设置取初值；对话框关闭即离开组合，下次重开重新读取。
        var followApp by remember { mutableStateOf(store?.webLoginFollowApp ?: true) }
        AppDialog(
            onDismissRequest = { idsAccountOpen = false },
            title = { PrivacyText("切换登录") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (appLoggedIn && appUsername.isNotBlank()) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PrivacyText("跟随 App 登录账号", modifier = Modifier.weight(1f))
                            Switch(
                                checked = followApp,
                                onCheckedChange = { enabled ->
                                    followApp = enabled
                                    if (store == null) return@Switch
                                    if (enabled) {
                                        store.webLoginFollowApp = true
                                        resetWebSession("网站登录已跟随 App 账号")
                                    } else {
                                        store.webLoginFollowApp = false
                                        if (store.webLoginUser.isNotBlank()) {
                                            resetWebSession("网站登录已改为独立账号")
                                        }
                                    }
                                },
                            )
                        }
                    }
                    val accountsLocked = appLoggedIn && appUsername.isNotBlank() && followApp
                    savedAccounts.chunked(2).forEach { rowAccounts ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowAccounts.forEach { (account, secret) ->
                                val lockedColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                TextButton(
                                    onClick = {
                                        idsAccountOpen = false
                                        if (store != null) {
                                            store.webLoginFollowApp = false
                                            store.webLoginUser = account
                                            if (store.webLoginFillPassword) store.webLoginPassword = secret
                                            store.lastWebLoginAccount = account
                                        }
                                        resetWebSession("已切换网站登录账号")
                                    },
                                    enabled = !accountsLocked,
                                    colors = ButtonDefaults.textButtonColors(
                                        contentColor = themePrimary(),
                                        disabledContentColor = lockedColor,
                                    ),
                                    // 两列各占半宽：去掉默认左右内边距，否则学号尾部会被省略号吃掉。
                                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    PrivacyText(
                                        account,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (accountsLocked) lockedColor else Color.Unspecified,
                                        maxLines = 1,
                                    )
                                }
                            }
                            // 单数行补一个空位，避免最后一项被拉成满宽。
                            if (rowAccounts.size == 1) Box(Modifier.weight(1f))
                        }
                    }
                }
            },
            dismissButton = {
                // 退出登录放底部左侧，与右侧「关闭」同一行；清掉 WebView 内全部 xmu.edu.cn
                // 登录态（cookie + DOM storage）与网站自己的登录身份。
                TextButton(
                    onClick = {
                        idsAccountOpen = false
                        store?.webLoginFollowApp = false
                        store?.webLoginUser = ""
                        store?.webLoginPassword = ""
                        store?.lastWebLoginAccount = ""
                        resetWebSession("已退出网站登录", hideSuggest = true)
                    },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                ) {
                    PrivacyText(
                        "退出登录",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { idsAccountOpen = false }) { PrivacyText("关闭") } },
        )
    }


}

/**
 * 紧凑地址框：OutlinedTextField 最小高度 56dp，压到 40dp 会把文字上下裁掉，
 * 所以这里用 BasicTextField 自绘 —— 圆角框 + 放大镜 + 单行输入 + 回车跳转，不占两行高度。
 */
@Composable
private fun AddressField(
    value: TextFieldValue,
    hint: String,
    onValueChange: (TextFieldValue) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val textStyle = MaterialTheme.typography.bodySmall.copy(
        color = MaterialTheme.colorScheme.onSurface,
    )
    Surface(
        modifier = modifier.height(40.dp),
        shape = RoundedCornerShape(11.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_nav_search),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp),
            )
            BoxWithConstraints(Modifier.weight(1f)) {
                val viewportWidth = maxWidth
                val viewportPx = with(density) { viewportWidth.toPx() }
                // 单行显示，整段网址不裁不换行：文本按自身宽度铺开，由外层横向滚动容器负责滚动。
                // 之前依赖 BasicTextField 内建滚动，拖选择手柄时文本不跟随滚动（v358 实测），
                // 这里改为显式横向滚动 + 按光标/选区位置自动滚动到可见区域。
                val textLayout = remember(value.text, textStyle) {
                    textMeasurer.measure(
                        text = AnnotatedString(value.text),
                        style = textStyle,
                        softWrap = false,
                        maxLines = 1,
                    )
                }
                LaunchedEffect(value.text, value.selection, viewportPx) {
                    val maxScroll = scrollState.maxValue
                    if (maxScroll <= 0 || viewportPx <= 0f) {
                        if (scrollState.value != 0) scrollState.scrollTo(0)
                        return@LaunchedEffect
                    }
                    val len = value.text.length
                    val end = if (value.selection.collapsed) value.selection.start else value.selection.max
                    val cursorX = textLayout
                        .getHorizontalPosition(end.coerceIn(0, len), usePrimaryDirection = true)
                        .toFloat()
                    val margin = with(density) { 14.dp.toPx() }
                    val current = scrollState.value.toFloat()
                    val target = when {
                        cursorX < current -> cursorX - margin
                        cursorX > current + viewportPx - margin -> cursorX - viewportPx + margin
                        else -> current
                    }
                    val clamped = target.coerceIn(0f, maxScroll.toFloat()).toInt()
                    if (clamped != scrollState.value) scrollState.scrollTo(clamped)
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(scrollState),
                ) {
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        modifier = Modifier
                            .widthIn(min = viewportWidth)
                            .onFocusChanged { onFocusChanged(it.isFocused) },
                        singleLine = true,
                        maxLines = 1,
                        textStyle = textStyle,
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { onSubmit() }),
                        decorationBox = { inner ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (value.text.isEmpty()) {
                                    PrivacyText(
                                        hint,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                }
            }
        }
    }
}
