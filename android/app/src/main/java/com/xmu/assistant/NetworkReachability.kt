package com.xmu.assistant

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * 顶栏「未联网」徽标用的网络可达状态。
 *
 * 判据与冷启动等待一致：必须 NET_CAPABILITY_VALIDATED（系统确认能出网），
 * 不是 INTERNET —— 校园网未认证时 Wi-Fi 已连、有默认路由，但仍上不了网，
 * 那种情况必须算「未联网」。
 *
 * 监听 default network 的可用性与能力变化，切 Wi-Fi/流量、开关飞行模式都能实时刷新。
 * 只读系统状态，不发任何探测请求。
 */
@Composable
internal fun rememberNetworkReachable(): Boolean {
    val context = LocalContext.current
    var reachable by remember { mutableStateOf(isNetworkReachable(context)) }
    DisposableEffect(context) {
        val manager = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        val callback = if (manager != null) object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                reachable = isNetworkReachable(context)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                reachable = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }

            override fun onLost(network: Network) {
                reachable = false
            }

            override fun onUnavailable() {
                reachable = false
            }
        } else null
        if (manager != null && callback != null) {
            runCatching { manager.registerDefaultNetworkCallback(callback) }
        }
        onDispose {
            if (manager != null && callback != null) {
                runCatching { manager.unregisterNetworkCallback(callback) }
            }
        }
    }
    return reachable
}

private fun isNetworkReachable(context: Context): Boolean = runCatching {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
    manager.activeNetwork?.let(manager::getNetworkCapabilities)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
}.getOrDefault(false)
