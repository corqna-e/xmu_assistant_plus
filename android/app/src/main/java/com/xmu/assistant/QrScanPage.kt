package com.xmu.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview as CameraPreview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 扫码签到页。
 *
 * 相机只负责把帧解成字符串，签到提交仍走 [RollcallEngine.answerQr]：
 * 二维码里带的是 rollcallId 与 data，解出来直接提交，不依赖当前签到列表。
 *
 * 解码用 ZXing 本地库（无 Google 服务依赖）。二维码本身是旋转无关的，
 * 所以不做方向修正，横竖都能读。
 */
@Composable
internal fun QrScanPage(
    onBack: () -> Unit,
    /** 返回 null 表示提交成功，否则是可展示的失败原因。会在 IO 线程调用。 */
    submit: (rollcallId: String, data: String) -> String?,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var hint by remember { mutableStateOf("对准老师屏幕上的二维码，识别后自动提交") }
    var busy by remember { mutableStateOf(false) }
    var torchOn by remember { mutableStateOf(false) }
    // 单击对焦的落点提示（短暂显示后自动消失）与触发序号。
    var focusRing by remember { mutableStateOf<Offset?>(null) }
    var focusSeq by remember { mutableStateOf(0) }
    LaunchedEffect(focusSeq) {
        if (focusRing != null) {
            delay(650)
            focusRing = null
        }
    }

    val submitNow by rememberUpdatedState(submit)
    // 相机回调是在非 Compose 的线程上触发的，用这个槽位拿到最新的处理函数。
    val handler = remember { object { var handle: (String) -> Unit = {} } }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        if (!granted) hint = "需要相机权限才能扫码，可在系统设置里开启后重试"
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    val controller = remember {
        QrCameraController(
            context = context,
            lifecycleOwner = lifecycleOwner,
            onText = { text -> handler.handle(text) },
            onError = { message -> hint = message },
        )
    }
    DisposableEffect(Unit) {
        onDispose { controller.release() }
    }

    handler.handle = { text ->
        val parsed = ChangkeQr.parse(text, "https://lnt.xmu.edu.cn")
        if (parsed == null) {
            hint = "这不是畅课签到二维码，请对准签到码再试"
            scope.launch {
                delay(1600)
                controller.unlock()
            }
        } else {
            busy = true
            hint = "已识别，正在提交签到…"
            scope.launch {
                val failure = withContext(Dispatchers.IO) {
                    runCatching { submitNow(parsed.rollcallId, parsed.data) }
                        .getOrElse { it.message ?: "提交出错，请重试" }
                }
                busy = false
                if (failure == null) {
                    hint = "签到成功"
                    delay(900)
                    onBack()
                } else {
                    hint = failure
                    delay(2200)
                    controller.unlock()
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (hasPermission) {
            AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    // 双指缩放：比例变化乘到当前目标倍率上。
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ ->
                            if (zoom != 1f) controller.zoomBy(zoom)
                        }
                    }
                    // 单击对焦：按点击位置在预览视图坐标系建测光点，触发 AF + AE。
                    .pointerInput(Unit) {
                        detectTapGestures { position ->
                            if (controller.focusAt(position.x, position.y)) {
                                focusRing = position
                                focusSeq += 1
                            }
                        }
                    },
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        controller.bind(this)
                    }
                },
            )
            // 对焦环：点在预览区后短暂画一圈白环，松开即散，不拦截触摸。
            focusRing?.let { center ->
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.9f),
                        radius = 34.dp.toPx(),
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
            // 取景框：只做视觉参考，解码用的是整帧。
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(0.68f)
                    .aspectRatio(1f)
                    .border(2.dp, Color.White.copy(alpha = 0.75f), RoundedCornerShape(18.dp)),
            )
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onBack) {
                    PrivacyText("返回", color = Color.White, fontWeight = FontWeight.Bold)
                }
                PrivacyText(
                    "扫码签到",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        val result = controller.toggleTorch()
                        torchOn = result ?: torchOn
                        if (result == null) hint = "这台设备没有闪光灯，无法补光"
                    },
                ) { PrivacyText(if (torchOn) "关灯" else "开灯", color = Color.White) }
            }

            Box(
                modifier = Modifier.fillMaxWidth().padding(bottom = 32.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Surface(
                    color = Color.Black.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        PrivacyText(hint, color = Color.White)
                        if (!hasPermission) {
                            Button(
                                onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                                modifier = Modifier.padding(top = 8.dp).width(160.dp),
                            ) { PrivacyText("授予相机权限") }
                        }
                        if (busy) {
                            PrivacyText(
                                "请勿关闭页面",
                                color = Color.White.copy(alpha = 0.7f),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 相机绑定与解码。脱离 Compose 生命周期放在普通类里，避免重组时反复 bind。
 */
private class QrCameraController(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val onText: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val locked = AtomicBoolean(false)
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
            ),
        )
    }
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var previewView: PreviewView? = null
    /** 手电筒意图：相机是异步就绪的，用户可能先按了按钮，套用时机由这里记着。 */
    private var torchWanted = false
    /** 双指缩放的目标倍率：连续手势中 zoomState 可能还没追上，用它累积。 */
    private var zoomTarget = Float.NaN

    fun bind(previewView: PreviewView) {
        this.previewView = previewView
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val cameraProvider = runCatching { future.get() }.getOrElse {
                onError("相机不可用：${it.javaClass.simpleName}")
                return@addListener
            }
            provider = cameraProvider
            val preview = CameraPreview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { proxy ->
                try {
                    if (!locked.get()) {
                        decode(proxy)?.let { text ->
                            // 解到一帧就锁住，避免同一张码连着提交好几次。
                            if (locked.compareAndSet(false, true)) onText(text)
                        }
                    }
                } finally {
                    proxy.close()
                }
            }
            runCatching {
                cameraProvider.unbindAll()
                val bound = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis,
                )
                camera = bound
                zoomTarget = Float.NaN
                // 绑定完成后补一次手电筒状态：绑定前按下的开关不能丢。
                if (torchWanted) bound.cameraControl.enableTorch(true)
            }.onFailure { onError("相机启动失败：${it.message.orEmpty()}") }
        }, ContextCompat.getMainExecutor(context))
    }

    /**
     * 切换手电筒。返回 null 表示这台设备没有闪光灯（或相机还没就绪到能判断），
     * 否则返回切换后的状态。
     */
    fun toggleTorch(): Boolean? {
        val bound = camera ?: return null
        if (!bound.cameraInfo.hasFlashUnit()) return null
        torchWanted = !torchWanted
        bound.cameraControl.enableTorch(torchWanted)
        return torchWanted
    }

    /** 双指缩放：当前目标准星按手势比例缩放，并钳制在设备支持的倍率区间内。 */
    fun zoomBy(scaleFactor: Float) {
        val bound = camera ?: return
        val state = bound.cameraInfo.zoomState.value ?: return
        val base = if (zoomTarget.isNaN()) state.zoomRatio else zoomTarget
        val next = (base * scaleFactor).coerceIn(state.minZoomRatio, state.maxZoomRatio)
        if (next == base) return
        zoomTarget = next
        runCatching { bound.cameraControl.setZoomRatio(next) }
    }

    /** 单击对焦：把点击坐标换算成预览视图上的测光点，同时触发对焦与测光。 */
    fun focusAt(x: Float, y: Float): Boolean {
        val bound = camera ?: return false
        val view = previewView ?: return false
        return runCatching {
            val point = view.meteringPointFactory.createPoint(x, y)
            bound.cameraControl.startFocusAndMetering(
                FocusMeteringAction.Builder(
                    point,
                    FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
                ).build(),
            )
        }.isSuccess
    }

    fun unlock() {
        locked.set(false)
    }

    fun release() {
        previewView = null
        runCatching { provider?.unbindAll() }
        executor.shutdown()
    }

    /** YUV_420_888 的 Y 平面就是灰度，按行拷贝成 ZXing 要的紧凑数组。 */
    private fun decode(proxy: ImageProxy): String? {
        val plane = proxy.planes.firstOrNull() ?: return null
        val width = proxy.width
        val height = proxy.height
        if (width <= 0 || height <= 0) return null
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val buffer = plane.buffer
        val data = ByteArray(width * height)
        val row = ByteArray(rowStride)
        buffer.rewind()
        var written = 0
        for (y in 0 until height) {
            val readable = minOf(rowStride, buffer.remaining())
            if (readable <= 0) break
            buffer.get(row, 0, readable)
            var x = 0
            while (x < width) {
                data[written++] = row[x * pixelStride]
                x++
            }
        }
        if (written < width * height) return null
        val source = PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false)
        return runCatching {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        }.getOrNull().also { reader.reset() }
    }
}
