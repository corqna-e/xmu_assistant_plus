package com.xmu.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class CapturedRadarPlace(val latitude: Double, val longitude: Double, val accuracyMeters: Float?)

private fun semesterKey(raw: String): String {
    val text = raw.trim()
    val year = Regex("20\\d{2}").find(text)?.value ?: return ""
    val number = Regex("([123])\\D*$").find(text)?.groupValues?.get(1)
    val semester = number ?: when {
        "第一" in text || "fall" in text.lowercase() || "autumn" in text.lowercase() -> "1"
        "第二" in text || "spring" in text.lowercase() -> "2"
        "第三" in text || "summer" in text.lowercase() -> "3"
        else -> return ""
    }
    return year + semester
}

/** Coordinate management is intentionally scoped to the active timetable term. */
internal fun currentTermCoordinateCourses(
    courses: List<CourseSummary>,
    termCode: String,
    scheduleEntries: List<XmuScheduleEntry>,
): List<CourseSummary> {
    val currentKey = semesterKey(termCode)
    if (currentKey.isBlank()) return emptyList()
    val scheduledTitles = scheduleEntries.asSequence()
        .filter { it.termCode.isBlank() || semesterKey(it.termCode) == currentKey }
        .map { normalizeCourseTitle(it.courseName) }
        .filter(String::isNotBlank)
        .toSet()
    return courses.filter { course ->
        val courseKey = semesterKey(course.semesterCode).ifBlank { semesterKey(course.term) }
        if (courseKey.isNotBlank()) courseKey == currentKey
        else normalizeCourseTitle(course.title) in scheduledTitles
    }.distinctBy { it.id.ifBlank { normalizeCourseTitle(it.title) } }
}

private fun sameCourse(left: CourseSummary, right: CourseSummary): Boolean =
    (left.id.isNotBlank() && left.id == right.id) ||
        normalizeCourseTitle(left.title) == normalizeCourseTitle(right.title)

private fun courseChoices(courses: List<CourseSummary>, initial: CourseSummary?): List<CourseSummary> = buildList {
    initial?.let { target -> courses.firstOrNull { sameCourse(it, target) }?.let(::add) }
    addAll(courses)
}.distinctBy { it.id.ifBlank { normalizeCourseTitle(it.title) } }

private fun selectedCourse(courses: List<CourseSummary>, initial: CourseSummary?): CourseSummary? =
    initial?.let { target -> courses.firstOrNull { sameCourse(it, target) } } ?: courses.firstOrNull()

@Composable
internal fun CourseCoordinatePage(
    courses: List<CourseSummary>,
    initialCourse: CourseSummary?,
    store: RadarCoordinateStore,
    show: (String) -> Unit,
    onCourseSelected: (CourseSummary) -> Unit = {},
    onAddPlace: () -> Unit = {},
    onCapture: () -> Unit = {},
) {
    val availableCourses = remember(courses, initialCourse) { courseChoices(courses, initialCourse) }
    var selectedCourseId by rememberSaveable(initialCourse?.id) { mutableStateOf(initialCourse?.id.orEmpty()) }
    var selectedCourseTitle by rememberSaveable(initialCourse?.title) { mutableStateOf(initialCourse?.title.orEmpty()) }
    var revision by remember { mutableIntStateOf(0) }
    val selectedCourse = availableCourses.firstOrNull {
        (selectedCourseId.isNotBlank() && it.id == selectedCourseId) ||
            normalizeCourseTitle(it.title) == normalizeCourseTitle(selectedCourseTitle)
    }
    LaunchedEffect(availableCourses, selectedCourse) {
        if (selectedCourse == null) {
            availableCourses.firstOrNull()?.let {
                selectedCourseId = it.id
                selectedCourseTitle = it.title
                onCourseSelected(it)
            }
        }
    }
    val places = remember(store, selectedCourseId, selectedCourseTitle, revision) {
        store.placesFor(selectedCourseId, selectedCourseTitle)
    }
    // 校园地图第一版落在签到位置内（草案拍板：不做独立入口、不进工具区）。
    // 只读浏览本课程已保存的地点，点标记即设为首选 —— 与列表里的单选同一语义。
    var mapOpen by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = PageBottomPadding),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        if (availableCourses.size > 1) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    availableCourses.forEach { course ->
                        FilterChip(
                            selected = course == selectedCourse,
                            onClick = {
                                selectedCourseId = course.id
                                selectedCourseTitle = course.title
                                onCourseSelected(course)
                            },
                            label = { PrivacyText(course.title, maxLines = 1) },
                        )
                    }
                }
            }
        }
        // 地图常驻显示：没保存地点时也给一张校区底图，否则新人进这一页看不到任何地图。
        item {
            CampusMapCard(
                places = places,
                onExpand = { mapOpen = true },
                onPick = { place ->
                    store.setPreferred(place.id)
                    revision++
                    show("已将「${place.name}」设为首选地点")
                },
            )
        }
        item { PreviewSectionHeader("已保存地点", "${places.size} 个") }
        if (selectedCourse == null) {
            item { EmptyState("本学期暂无课程", "刷新课表与课程后，即可为本学期课程保存常用地点。") }
        } else if (places.isEmpty()) {
            item { EmptyState("暂无地点", "可从校园地点目录中选择四校区楼宇，也可以在教室现场采点。") }
        } else {
            item {
                PreviewCard {
                    places.forEachIndexed { index, place ->
                        SavedRadarPlaceRow(
                            place = place,
                            showDivider = index < places.lastIndex,
                            onPreferred = {
                                store.setPreferred(place.id)
                                revision++
                                show("已设为首选地点")
                            },
                            onDelete = {
                                store.delete(place.id)
                                revision++
                                show("地点已删除")
                            },
                        )
                    }
                }
            }
        }
        if (selectedCourse != null) {
            item { Button(onClick = onAddPlace, modifier = Modifier.fillMaxWidth().height(46.dp)) { PrivacyText("添加地点") } }
            item { OutlinedButton(onClick = onCapture, modifier = Modifier.fillMaxWidth().height(46.dp)) { PrivacyText("现场采点") } }
        }
        item {
            PreviewCard(soft = true) {
                PrivacyText("教室临时变更时", fontWeight = FontWeight.Bold)
                PrivacyText(
                    "请在此切换首选地点；自动签到过程中不会弹出临时提示。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (mapOpen) {
        val center = places.firstOrNull { it.preferred } ?: places.firstOrNull()
        TileMapPickerDialog(
            initialLatitude = center?.latitude,
            initialLongitude = center?.longitude,
            onPicked = { _, _ -> },
            onDismiss = { mapOpen = false },
            markers = places.map {
                TileMapMarker(
                    id = it.id,
                    latitude = it.latitude,
                    longitude = it.longitude,
                    title = it.name,
                    preferred = it.preferred,
                )
            },
            onMarkerTap = { marker ->
                mapOpen = false
                store.setPreferred(marker.id)
                revision++
                show("已将「${marker.title}」设为首选地点")
            },
            title = "校园地图",
            subtitle = "本课程已保存地点 · 点标记设为首选",
        )
    }
}

/**
 * 课程坐标页的常驻地图卡。
 * 没保存地点时也给一张校区底图 —— 否则新用户进这一页完全看不到地图。
 * 点标记直接设首选，与列表里的单选同一语义；「全图」进只读对话框。
 */
@Composable
private fun CampusMapCard(
    places: List<RadarCoordinate>,
    onExpand: () -> Unit,
    onPick: (RadarCoordinate) -> Unit,
) {
    val markers = places.map {
        TileMapMarker(
            id = it.id,
            latitude = it.latitude,
            longitude = it.longitude,
            title = it.name,
            preferred = it.preferred,
        )
    }
    val center = places.firstOrNull { it.preferred } ?: places.firstOrNull()
    PreviewCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                PrivacyText("首选地点", fontWeight = FontWeight.Bold)
                PrivacyText(
                    when {
                        center == null -> "尚未保存地点，默认显示校区中心"
                        else -> "当前显示：${center.name} · 点标记设为首选"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onExpand) { PrivacyText("全图") }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(190.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(themePrimarySoft()),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    TileMapView(ctx).apply {
                        setCenter(
                            center?.latitude ?: TILE_DEFAULT_LAT,
                            center?.longitude ?: TILE_DEFAULT_LNG,
                            16,
                        )
                        this.markers = markers
                        onMarkerTap = { marker -> places.firstOrNull { it.id == marker.id }?.let(onPick) }
                    }
                },
                update = { view ->
                    // 首选变更或首次拿到地点后，地图重新对准首选坐标。
                    view.setCenter(
                        center?.latitude ?: TILE_DEFAULT_LAT,
                        center?.longitude ?: TILE_DEFAULT_LNG,
                        16,
                    )
                    view.markers = markers
                    view.onMarkerTap = { marker -> places.firstOrNull { it.id == marker.id }?.let(onPick) }
                },
            )
        }
    }
}

@Composable
private fun SavedRadarPlaceRow(place: RadarCoordinate, showDivider: Boolean, onPreferred: () -> Unit, onDelete: () -> Unit) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onPreferred).padding(vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            RadioButton(selected = place.preferred, onClick = onPreferred)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                PrivacyText(place.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                PrivacyText(
                    String.format(Locale.US, "%.6f, %.6f · %s", place.latitude, place.longitude, RADAR_COORDINATE_SYSTEM),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (place.preferred) PreviewBadge("首选", PreviewBadgeTone.GREEN) else TextButton(onClick = onDelete) { PrivacyText("删除") }
        }
        if (showDivider) Spacer(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
    }
}

@Composable
internal fun AddRadarPlacePage(
    courses: List<CourseSummary>,
    initialCourse: CourseSummary?,
    store: RadarCoordinateStore,
    show: (String) -> Unit,
    onSaved: () -> Unit,
    onCapture: () -> Unit,
) {
    val context = LocalContext.current
    // 校园地点目录（四校区 214 栋，来自校园地图公开接口），取代原先只覆盖翔安的手工预存表。
    val campusPlaces = remember(context) { loadCampusPlaces(context) }
    val availableCourses = remember(courses, initialCourse) { courseChoices(courses, initialCourse) }
    val selectedCourse = selectedCourse(availableCourses, initialCourse)
    var campusPickerOpen by rememberSaveable { mutableStateOf(false) }
    var campusPlaceId by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var latitude by rememberSaveable { mutableStateOf("") }
    var longitude by rememberSaveable { mutableStateOf("") }
    // 地图选点对话框开关（选完自动回填经纬度，名称仍需自己填）。
    var mapPickerOpen by rememberSaveable { mutableStateOf(false) }
    val lat = latitude.toDoubleOrNull()
    val lon = longitude.toDoubleOrNull()
    val placeName = name.trim()
    val valid = selectedCourse != null && placeName.isNotBlank() && lat != null && lat in -90.0..90.0 && lon != null && lon in -180.0..180.0
    val campusPlace = campusPlaces.firstOrNull { it.id == campusPlaceId }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = PageBottomPadding),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        item {
            // 主入口：官方校园地图的楼宇目录。搜到楼名 → 经纬度、名称一起填好，不用手抄。
            PreviewCard(onClick = { campusPickerOpen = true }) {
                PreviewListRow(
                    icon = R.drawable.ic_nav_location,
                    title = "从校园地点选择",
                    subtitle = if (campusPlaces.isEmpty()) "校园地点目录加载失败，可用下面的方式填写"
                    else "思明 · 翔安 · 漳州 · 马来西亚 ${campusPlaces.size} 栋，可搜索或在地图上看",
                    trailing = { PrivacyText("›", style = MaterialTheme.typography.headlineSmall) },
                )
                if (campusPlace != null) {
                    PrivacyText(
                        "已选：${campusPlace.name}（${campusPlace.campus}）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            PreviewCard {
                PreviewListRow(
                    icon = R.drawable.ic_nav_settings,
                    title = "地点名称与坐标",
                    subtitle = "从目录选择后自动填入，也可直接修改",
                    trailing = {},
                )
                OutlinedTextField(name, { name = it; campusPlaceId = "" }, label = { PrivacyText("地点名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        latitude,
                        { latitude = it; campusPlaceId = "" },
                        label = { PrivacyText("纬度") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        longitude,
                        { longitude = it; campusPlaceId = "" },
                        label = { PrivacyText("经度") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        item {
            // 地图选点与现场坐标左右各半同一行，去掉图标只留标题。
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    onClick = {
                        // 限额只在后台生效，界面不展示剩余次数/上限；
                        // 超限时给一句中性提示，不暴露额度信息。
                        if (!MapUsageGuard.tryConsume(context)) {
                            show("地图服务暂时不可用，请稍后再试")
                        } else {
                            mapPickerOpen = true
                        }
                    },
                    shape = AppCardShape,
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = AppCardElevation,
                    modifier = Modifier.weight(1f),
                ) {
                    Column(
                        Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        PrivacyText("地图选点", fontWeight = FontWeight.Bold)
                        PrivacyText(
                            "拖动地图对准地点，自动填入经纬度",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Surface(
                    onClick = onCapture,
                    shape = AppCardShape,
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = AppCardElevation,
                    modifier = Modifier.weight(1f),
                ) {
                    Column(
                        Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        PrivacyText("现场坐标", fontWeight = FontWeight.Bold)
                        PrivacyText(
                            "立即定位并保存，无需等到签到时",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item {
            Button(
                onClick = {
                    if (!valid) return@Button
                    store.add(
                        courseId = selectedCourse!!.id,
                        courseTitle = selectedCourse.title,
                        name = placeName,
                        latitude = lat!!,
                        longitude = lon!!,
                        source = if (campusPlace != null) "campus:${campusPlace.id}" else "custom",
                        makePreferred = true,
                    )
                    show("地点已保存并设为首选")
                    onSaved()
                },
                enabled = valid,
                modifier = Modifier.fillMaxWidth().height(46.dp),
            ) { PrivacyText("保存") }
        }
    }

    if (campusPickerOpen) {
        CampusPlacePickerDialog(
            onPicked = { picked ->
                campusPlaceId = picked.id
                name = picked.name
                latitude = String.format(Locale.US, "%.6f", picked.latitude)
                longitude = String.format(Locale.US, "%.6f", picked.longitude)
                campusPickerOpen = false
                show("已填入「${picked.name}」的坐标")
            },
            onDismiss = { campusPickerOpen = false },
        )
    }

    if (mapPickerOpen) {
        MapPickerDialog(
            initialLatitude = latitude.toDoubleOrNull(),
            initialLongitude = longitude.toDoubleOrNull(),
            onPicked = { pickedLat, pickedLng ->
                campusPlaceId = ""
                latitude = String.format(Locale.US, "%.6f", pickedLat)
                longitude = String.format(Locale.US, "%.6f", pickedLng)
                mapPickerOpen = false
                show("已填入地图坐标，可继续补充地点名称")
            },
            onDismiss = { mapPickerOpen = false },
        )
    }
}

@Composable
internal fun OnsiteRadarCapturePage(
    courses: List<CourseSummary>,
    initialCourse: CourseSummary?,
    store: RadarCoordinateStore,
    show: (String) -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val availableCourses = remember(courses, initialCourse) { courseChoices(courses, initialCourse) }
    val selectedCourse = selectedCourse(availableCourses, initialCourse)
    val scope = rememberCoroutineScope()
    var captured by remember { mutableStateOf<CapturedRadarPlace?>(null) }
    var locating by remember { mutableStateOf(false) }
    var placeName by rememberSaveable { mutableStateOf("") }
    var captureStatus by remember { mutableStateOf("等待定位") }
    var captureRequest by remember { mutableIntStateOf(0) }
    var activeSignals by remember { mutableStateOf<List<CancellationSignal>>(emptyList()) }

    fun convertedLocation(location: Location): CapturedRadarPlace {
        val converted = wgs84ToGcj02(location.latitude, location.longitude)
        return CapturedRadarPlace(converted.first, converted.second, location.accuracy)
    }
    fun capture() {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .filter { provider -> runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false) }
        if (providers.isEmpty()) {
            locating = false
            captureStatus = "手机定位未开启"
            show("请先打开手机定位")
            return
        }
        activeSignals.forEach(CancellationSignal::cancel)
        captureRequest += 1
        val request = captureRequest
        locating = true
        captureStatus = "正在同时使用网络与 GPS 定位"
        var pending = providers.size
        var best: CapturedRadarPlace? = null
        val signals = providers.map { CancellationSignal() }
        activeSignals = signals

        fun finish(message: String, notifyFailure: Boolean = false) {
            if (request != captureRequest) return
            activeSignals.forEach(CancellationSignal::cancel)
            activeSignals = emptyList()
            locating = false
            captureStatus = message
            if (notifyFailure) show(message)
        }

        fun locationRequestFailed() {
            pending -= 1
            if (pending == 0 && best == null) {
                finish("读取位置失败，请检查定位权限", notifyFailure = true)
            }
        }

        providers.zip(signals).forEach { (provider, signal) ->
            try {
                LocationManagerCompat.getCurrentLocation(
                    manager,
                    provider,
                    signal,
                    ContextCompat.getMainExecutor(context),
                ) { location: Location? ->
                    if (request != captureRequest) return@getCurrentLocation
                    pending -= 1
                    if (location != null) {
                        val candidate = convertedLocation(location)
                        if (best == null || candidate.accuracyMeters.orDefault() < best!!.accuracyMeters.orDefault()) {
                            best = candidate
                            captured = candidate
                        }
                        if (candidate.accuracyMeters.orDefault() <= 25f) {
                            finish("定位成功，精度良好")
                            return@getCurrentLocation
                        }
                    }
                    if (pending == 0) {
                        if (best != null) finish("定位成功")
                        else finish("暂时无法取得位置，请到室外或窗边重试", notifyFailure = true)
                    }
                }
            } catch (_: SecurityException) {
                locationRequestFailed()
            } catch (_: Throwable) {
                locationRequestFailed()
            }
        }
        scope.launch {
            delay(12_000)
            if (request == captureRequest && locating) {
                if (best != null) finish("定位完成，可保存当前结果")
                else finish("定位超时，请到窗边或室外重新采样", notifyFailure = true)
            }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.values.any { it }) capture() else {
            captureStatus = "定位权限未授予"
            show("需要定位权限才能现场采点")
        }
    }
    fun requestCapture() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (granted) capture() else launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    LaunchedEffect(Unit) { requestCapture() }
    DisposableEffect(Unit) {
        onDispose {
            captureRequest += 1
            activeSignals.forEach(CancellationSignal::cancel)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = PageBottomPadding),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        item {
            Surface(
                modifier = Modifier.fillMaxWidth().height(180.dp),
                shape = AppCardShape,
                color = themePrimarySoft(),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Box(Modifier.size(68.dp).background(themePrimary().copy(alpha = .14f), CircleShape))
                    Box(Modifier.size(18.dp).background(themePrimary(), CircleShape))
                    captured?.accuracyMeters?.let {
                        PreviewBadge("精度 ±${String.format(Locale.US, "%.1f", it)} 米", if (it <= 20f) PreviewBadgeTone.GREEN else PreviewBadgeTone.AMBER)
                    }
                }
            }
        }
        item {
            PreviewCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        PrivacyText(
                            when {
                                captured != null && locating -> "已获取位置，正在提高精度"
                                captured != null -> "当前位置已获取"
                                locating -> "正在获取当前位置"
                                else -> "尚未取得位置"
                            },
                            fontWeight = FontWeight.Bold,
                        )
                        PrivacyText("$RADAR_COORDINATE_SYSTEM · $captureStatus", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    PreviewBadge(
                        when {
                            captured != null -> "可保存"
                            locating -> "采样中"
                            else -> "待重试"
                        },
                        if (captured != null) PreviewBadgeTone.GREEN else if (locating) PreviewBadgeTone.BLUE else PreviewBadgeTone.AMBER,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    PreviewMetric("纬度", captured?.let { String.format(Locale.US, "%.6f", it.latitude) } ?: "—", Modifier.weight(1f))
                    PreviewMetric("经度", captured?.let { String.format(Locale.US, "%.6f", it.longitude) } ?: "—", Modifier.weight(1f))
                }
            }
        }
        item {
            PreviewCard {
                OutlinedTextField(placeName, { placeName = it }, label = { PrivacyText("地点名称") }, placeholder = { PrivacyText("例如 坤銮楼 B207") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(selectedCourse?.title.orEmpty(), {}, label = { PrivacyText("保存到课程") }, readOnly = true, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = ::requestCapture, enabled = !locating, modifier = Modifier.weight(1f).height(45.dp)) { PrivacyText(if (locating) "采样中" else "重新采样") }
                    Button(
                        onClick = {
                            val point = captured ?: return@Button
                            val course = selectedCourse ?: return@Button
                            store.add(course.id, course.title, placeName.trim(), point.latitude, point.longitude, "onsite", point.accuracyMeters, true)
                            show("现场地点已保存并设为首选")
                            onSaved()
                        },
                        enabled = captured != null && selectedCourse != null && placeName.isNotBlank(),
                        modifier = Modifier.weight(1f).height(45.dp),
                    ) { PrivacyText("保存") }
                }
            }
        }
        item {
            PreviewCard(soft = true) {
                PreviewListRow(R.drawable.ic_nav_help, "建议在常用教室内采点", "待精度稳定后再保存，减少楼间漂移。", trailing = {})
            }
        }
    }
}

private fun Float?.orDefault(): Float = this?.takeIf { it.isFinite() && it >= 0f } ?: Float.MAX_VALUE
