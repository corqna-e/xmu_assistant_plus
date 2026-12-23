package com.xmu.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

/**
 * 一次性的当前位置采样结果。
 * 已转成 GCJ-02，与瓦片、课程坐标、签到提交同一个坐标系，拿到就能直接提交。
 */
internal data class CapturedLocation(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
)

/**
 * 「按当前位置签到」用的轻量定位。
 *
 * 与课程坐标页的现场采点不同：那里要反复采样、要显示进度、要保存；
 * 这里只要一次结果，够准就走，超时就如实报失败，不做任何缓存 ——
 * 签到提交的位置必须是「此刻这里」，用旧缓存反而会把记录写脏。
 */
internal object LocationCapture {
    private const val TIMEOUT_MILLIS = 12_000L
    /** 精度优于这个值就提前结束，不再等第二个 provider。 */
    private const val GOOD_ACCURACY_METERS = 30f

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * 同时向网络与 GPS 要一次当前位置，取精度更好的一个。
     * [onResult] 在主线程回调；拿不到位置时参数为 null（调用方负责提示原因）。
     */
    fun request(context: Context, onResult: (CapturedLocation?) -> Unit) {
        if (!hasPermission(context)) {
            onResult(null)
            return
        }
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (manager == null) {
            onResult(null)
            return
        }
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .filter { provider -> runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false) }
        if (providers.isEmpty()) {
            onResult(null)
            return
        }

        var finished = false
        var pending = providers.size
        var best: CapturedLocation? = null
        val signals = providers.map { CancellationSignal() }
        val mainExecutor = ContextCompat.getMainExecutor(context)

        fun finish(result: CapturedLocation?) {
            if (finished) return
            finished = true
            signals.forEach { runCatching { it.cancel() } }
            onResult(result)
        }

        providers.zip(signals).forEach { (provider, signal) ->
            try {
                LocationManagerCompat.getCurrentLocation(manager, provider, signal, mainExecutor) { location: Location? ->
                    if (finished) return@getCurrentLocation
                    pending -= 1
                    if (location != null) {
                        val converted = wgs84ToGcj02(location.latitude, location.longitude)
                        val candidate = CapturedLocation(
                            converted.first,
                            converted.second,
                            location.accuracy.takeIf { location.hasAccuracy() },
                        )
                        val previous = best
                        if (previous == null || (candidate.accuracyMeters ?: Float.MAX_VALUE) <
                            (previous.accuracyMeters ?: Float.MAX_VALUE)
                        ) {
                            best = candidate
                        }
                        if ((candidate.accuracyMeters ?: Float.MAX_VALUE) <= GOOD_ACCURACY_METERS) {
                            finish(candidate)
                        }
                    }
                    if (pending <= 0) finish(best)
                }
            } catch (_: SecurityException) {
                pending -= 1
                if (pending <= 0) finish(best)
            } catch (_: Throwable) {
                pending -= 1
                if (pending <= 0) finish(best)
            }
        }

        // 室内常见：两个 provider 都不回包。超时后把已拿到的次优结果交出去，没有就报失败。
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
            { finish(best) },
            TIMEOUT_MILLIS,
        )
    }
}
