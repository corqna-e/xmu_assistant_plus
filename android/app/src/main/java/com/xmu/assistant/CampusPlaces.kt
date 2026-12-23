package com.xmu.assistant

import android.content.Context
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.util.Locale

/**
 * 校园地点目录：直接使用校园地图（map.xmu.edu.cn）的公开楼宇数据，坐标系与高德底图一致（GCJ-02）。
 *
 * 为什么换成这份数据：以前只有翔安校区一份手工整理的预存地点，其他校区的用户根本没法选；
 * 靠「给一栋楼推算出全校」也不现实 —— 楼与楼之间没有可推导的几何关系。
 * 官方接口一次就能返回全部校区楼宇，比推算可靠，也比手抄的列表完整。
 *
 * 数据来源：GET map.xmu.edu.cn/openmap/mapi/place/v3/search?q=<关键词>，抓取时间 2026-12-02，
 * 多关键词合并去重后 214 栋（思明 117 / 翔安 50 / 漳州 32 / 马来西亚分校 15）；
 * 再并入手工核对过的翔安书院楼群、嘉庚创新实验室等 18 栋（官方目录未收录），合计 232 栋。
 */
internal data class CampusPlace(
    val id: String,
    val name: String,
    val campus: String,
    val latitude: Double,
    val longitude: Double,
) {
    val coordinateText: String
        get() = String.format(Locale.US, "%.6f, %.6f", latitude, longitude)
}

private const val CAMPUS_PLACES_ASSET = "campus_places_gcj02.json"
internal const val CAMPUS_ALL = "全部"
private const val CAMPUS_ORDER = "思明校区,翔安校区,漳州校区,马来西亚分校"

@Volatile
private var campusPlacesCache: List<CampusPlace>? = null

internal fun loadCampusPlaces(context: Context): List<CampusPlace> {
    campusPlacesCache?.let { return it }
    val loaded = runCatching {
        val raw = context.assets.open(CAMPUS_PLACES_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val rows = JSONObject(raw).getJSONArray("places")
        buildList {
            for (index in 0 until rows.length()) {
                val row = rows.getJSONObject(index)
                add(
                    CampusPlace(
                        id = row.optString("id"),
                        name = row.optString("name").trim(),
                        campus = row.optString("campus").trim(),
                        latitude = row.optDouble("latitude"),
                        longitude = row.optDouble("longitude"),
                    ),
                )
            }
        }.filter { it.name.isNotBlank() && it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 }
    }.getOrDefault(emptyList())
    campusPlacesCache = loaded
    return loaded
}

/** 校区筛选顺序固定：思明 → 翔安 → 漳州 → 马来西亚，其余校区按字母排在后面。 */
internal fun campusGroups(places: List<CampusPlace>): List<String> {
    val present = places.map { it.campus }.filter { it.isNotBlank() }.distinct()
    val ordered = CAMPUS_ORDER.split(',').filter { it in present }
    return ordered + present.filter { it !in ordered }.sorted()
}

/**
 * 地图上「全部」的范围：只装厦门周边的三个校区。
 * 马来西亚分校在赤道附近，拉进来会把三个校区挤成一个点、整屏只剩海，所以不进「全部」的地图，
 * 想看它就在校区筛选里单独选（那时地图会跟着移过去）。
 */
private val CAMPUS_NEAR = listOf("思明校区", "翔安校区", "漳州校区")

/** 「全部」地图上要画的楼：三个校区优先，若目录里没有这三个校区再退回全部。 */
internal fun mapVisiblePlaces(places: List<CampusPlace>, campus: String): List<CampusPlace> {
    if (campus != CAMPUS_ALL) return places
    val near = places.filter { it.campus in CAMPUS_NEAR }
    return near.ifEmpty { places }
}

/** 校区中心按目录内楼宇取均值 —— 比手写常量更贴合实际，新增校区也不会没中心。 */
internal fun campusCenter(places: List<CampusPlace>, campus: String): Pair<Double, Double>? {
    val rows = mapVisiblePlaces(places, campus)
    if (rows.isEmpty()) return null
    return rows.sumOf { it.latitude } / rows.size to rows.sumOf { it.longitude } / rows.size
}

internal fun searchCampusPlaces(places: List<CampusPlace>, query: String, campus: String): List<CampusPlace> {
    val keyword = query.trim()
    // 「全部」下按校区归堆再按楼名排：纯按字符串排会把四个校区的楼交错在一起。
    return places.asSequence()
        .filter { campus == CAMPUS_ALL || it.campus == campus }
        .filter { keyword.isEmpty() || it.name.contains(keyword, ignoreCase = true) }
        .sortedWith(compareBy({ campusRank(it.campus) }, { it.name }))
        .toList()
}

private fun campusRank(campus: String): Int {
    val order = CAMPUS_ORDER.split(',')
    val index = order.indexOf(campus)
    return if (index >= 0) index else order.size
}

/**
 * 校园地点选择器。
 *
 * 两种看法同一份数据：列表用来搜楼名（楼名基本靠记），地图用来看楼在哪（点标记直接选）。
 * 地图模式默认不画楼名标签 —— 一个校区上百栋楼同时带标签会糊成一片，只在结果较少时显示。
 */
@Composable
internal fun CampusPlacePickerDialog(
    initialCampus: String? = null,
    onPicked: (CampusPlace) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val places = remember(context) { loadCampusPlaces(context) }
    val groups = remember(places) { campusGroups(places) }
    var campus by rememberSaveable { mutableStateOf(initialCampus?.takeIf { it in groups } ?: CAMPUS_ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var mapMode by rememberSaveable { mutableStateOf(false) }
    // 楼名标签：空 = 自动（结果少就显示）。底图被网络挡掉时全靠它认楼，所以允许手动强制打开。
    var labelMode by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf<CampusPlace?>(null) }
    val results = remember(places, query, campus) { searchCampusPlaces(places, query, campus) }
    val labelsOn = when (labelMode) {
        "on" -> true
        "off" -> false
        // 默认开着：底图可能因为网络原因一片空白，没有楼名就完全认不出点。
        // 标签本身有重叠避让，画不下就自动少画，不会糊成一片。
        else -> true
    }

    val density = LocalDensity.current
    val insets = remember(context) {
        val decor = context.findHostActivity()?.window?.decorView
        decor?.let { ViewCompat.getRootWindowInsets(it) }?.getInsets(WindowInsetsCompat.Type.systemBars())
    }
    val leftInset = with(density) { (insets?.left ?: 0).toDp() }
    val rightInset = with(density) { (insets?.right ?: 0).toDp() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        LaunchedEffect(dialogWindow) {
            dialogWindow?.let { window ->
                // 与地图选点对话框同一套窗口修正：默认 Dialog 会带阴影背景与 surfaceInsets，
                // 里面的 AndroidView 会被整体上移，标题栏压到地图上。
                window.setBackgroundDrawableResource(android.R.color.transparent)
                window.setDimAmount(0f)
                window.setGravity(android.view.Gravity.TOP or android.view.Gravity.START)
                window.setLayout(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(
                Modifier.fillMaxSize().padding(start = leftInset, end = rightInset, bottom = 48.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        PrivacyText("校园地点", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        PrivacyText(
                            "来自校园地图 · ${places.size} 栋楼 · 坐标系 GCJ-02",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = onDismiss) { PrivacyText("关闭") }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { PrivacyText("搜索楼名") },
                    placeholder = { PrivacyText("如 南光、翔安、图书馆") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    (listOf(CAMPUS_ALL) + groups).forEach { item ->
                        FilterChip(
                            selected = campus == item,
                            onClick = {
                                campus = item
                                picked = null
                            },
                            label = { PrivacyText(item) },
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrivacyText(
                        if (mapMode) "${mapVisiblePlaces(results, campus).size} 栋 · 点圆点看楼名" else "${results.size} 栋",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (mapMode) {
                        TextButton(onClick = { labelMode = if (labelsOn) "off" else "on" }) {
                            PrivacyText(if (labelsOn) "楼名：开" else "楼名：关")
                        }
                    }
                    TextButton(onClick = { mapMode = !mapMode }) {
                        PrivacyText(if (mapMode) "看列表" else "在地图上看")
                    }
                }
                if (mapMode && campus == CAMPUS_ALL && "马来西亚分校" in groups) {
                    PrivacyText(
                        "地图只画思明／翔安／漳州三校区；马来西亚分校请在校区里单独选。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                    )
                }
                if (results.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        PrivacyText(
                            "没有匹配的楼名",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (mapMode) {
                    CampusPlaceMap(
                        places = results,
                        campus = campus,
                        picked = picked,
                        showLabels = labelsOn,
                        onPick = { picked = it },
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(14.dp),
                    )
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp)) {
                        items(results, key = { it.id.ifBlank { it.name + it.latitude } }) { place ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onPicked(place)
                                        onDismiss()
                                    }
                                    .padding(vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    PrivacyText(
                                        place.name,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    PrivacyText(
                                        "${place.campus} · ${place.coordinateText}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                PrivacyText("›", style = MaterialTheme.typography.titleMedium)
                            }
                            Spacer(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
                        }
                    }
                }
                val current = picked
                if (mapMode && current != null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            PrivacyText(current.name, fontWeight = FontWeight.Bold)
                            PrivacyText(
                                "${current.campus} · ${current.coordinateText}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Button(
                            onClick = {
                                onPicked(current)
                                onDismiss()
                            },
                        ) { PrivacyText("用这个地点") }
                    }
                }
            }
        }
    }
}

/** 地图模式：只画圆点（楼名标签在数量少时才显示），点标记选中，底部再确认一次。 */
@Composable
internal fun CampusPlaceMap(
    places: List<CampusPlace>,
    campus: String,
    picked: CampusPlace?,
    showLabels: Boolean,
    onPick: (CampusPlace) -> Unit,
    modifier: Modifier = Modifier,
    /** 嵌入可滚动页面时为 false：不消费触摸，页面正常滚动；点标记/拖动/缩放走全屏对话框。 */
    gesturesEnabled: Boolean = true,
) {
    // 「全部」只画厦门周边三校区：马来西亚分校隔着赤道，混进来三个校区会缩成一个点。
    val visible = remember(places, campus) { mapVisiblePlaces(places, campus) }
    val center = remember(visible, campus) { campusCenter(visible, campus) ?: (TILE_DEFAULT_LAT to TILE_DEFAULT_LNG) }
    // 「全部」跨校区（思明/翔安/漳州相距十几公里），拉远到 z12 刚好装下；选定校区才放大到楼一级。
    val zoom = when {
        campus == CAMPUS_ALL -> 12
        visible.size <= 120 -> 17
        else -> 16
    }
    val markers = remember(visible, picked, showLabels) {
        visible.map {
            TileMapMarker(
                id = it.id,
                latitude = it.latitude,
                longitude = it.longitude,
                // 选中的那一个始终带楼名：底图不可用时圆点全靠这个才认得出是哪栋。
                title = if (showLabels || picked?.id == it.id) it.name else "",
                preferred = picked?.id == it.id,
            )
        }
    }
    Box(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(themePrimarySoft()),
    ) {
        // key(center)：换校区必须重建视图，否则地图停在上一校区。
        key(center.first, center.second) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    TileMapView(ctx).apply {
                        setCenter(center.first, center.second, zoom)
                        this.markers = markers
                        this.gesturesEnabled = gesturesEnabled
                        onMarkerTap = { marker -> visible.firstOrNull { it.id == marker.id }?.let(onPick) }
                    }
                },
                update = { view ->
                    view.markers = markers
                    view.gesturesEnabled = gesturesEnabled
                    view.onMarkerTap = { marker -> visible.firstOrNull { it.id == marker.id }?.let(onPick) }
                },
            )
        }
    }
}
