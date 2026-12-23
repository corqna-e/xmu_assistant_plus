package com.xmu.assistant

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView

/**
 * 清掉 WebView 里的校内站点登录态。
 *
 * 统一认证与畅课/教务/教评共用 SSO：只清 App 自己的会话，WebView 仍能凭浏览器 cookie
 * 或 localStorage 直接进入校内页面，表现为「已经退出，网站却还是登录着」。
 * 这里在登出与切换 ids 账号时整体清除 WebView 存储；本应用的 WebView 只服务校内网站，
 * 不会波及其它应用。
 */
internal object WebLoginCookieCleaner {
    /**
     * 异步清完 cookie 后再回调（主线程）。
     *
     * `removeAllCookies` 本身是异步的：清完立刻重建 WebView 会把旧 cookie 又带进新页面，
     * 表现为「切换登录后网站还是原账号」。这里等系统回调再让调用方重建。
     * 1.5 秒兜底，避免系统回调异常时页面永远卡住。
     */
    fun clearAsync(context: Context, webView: WebView? = null, onDone: () -> Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var finished = false
        fun finish() {
            if (!finished) {
                finished = true
                onDone()
            }
        }
        if (webView != null) {
            runCatching {
                webView.clearCache(true)
                webView.clearFormData()
                webView.clearHistory()
            }
        }
        runCatching {
            val manager = CookieManager.getInstance()
            // SSO 站点会把登录标记写进 DOM storage；只清 cookie 时畅课仍显示已登录。
            WebStorage.getInstance().deleteAllData()
            manager.removeAllCookies {
                runCatching { manager.flush() }
                main.post { finish() }
            }
        }.onFailure { main.post { finish() } }
        main.postDelayed({ finish() }, 1500)
    }

    fun clear(context: Context, webView: WebView? = null) {
        runCatching {
            val manager = CookieManager.getInstance()
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
                manager.removeAllCookies(null)
            } else {
                @Suppress("DEPRECATION")
                manager.removeAllCookie()
            }
            manager.flush()
            // SSO 站点会把登录标记写进 DOM storage；只清 cookie 时畅课仍显示已登录。
            WebStorage.getInstance().deleteAllData()
        }
        if (webView != null) {
            runCatching {
                webView.clearCache(true)
                webView.clearFormData()
                webView.clearHistory()
            }
        }
    }
}
