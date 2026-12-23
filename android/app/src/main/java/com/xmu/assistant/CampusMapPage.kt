package com.xmu.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 校园地图：三校区楼宇分布与定位。
 *
 * 直接复用「课程坐标」那一套数据与底图：`CampusPlaces.kt` 的 232 栋楼
 * （来自 map.xmu.edu.cn 公开接口，GCJ-02）+ `TileMapView` 自绘瓦片。
 * 支持搜楼名、按校区筛选、地图点标记看楼名与坐标，也可全屏浏览。
 */
@Composable
internal fun CampusMapPage(onOpenCourseLocation: () -> Unit) {
    val context = LocalContext.current
    val places = remember(context) { loadCampusPlaces(context) }
    val groups = remember(places) { campusGroups(places) }
    var campus by rememberSaveable {
        mutableStateOf(groups.firstOrNull { it == "思明校区" } ?: CAMPUS_ALL)
    }
    var query by rememberSaveable { mutableStateOf("") }
    var labelsOn by rememberSaveable { mutableStateOf(true) }
    var picked by remember { mutableStateOf<CampusPlace?>(null) }
    var fullMapOpen by remember { mutableStateOf(false) }
    val results = remember(places, query, campus) { searchCampusPlaces(places, query, campus) }

    // 换校区或改搜索词后，已选中的楼不在结果里就清掉，避免旧详情挂在新地图下方。
    LaunchedEffect(results) {
        if (picked != null && results.none { it.id == picked?.id }) picked = null
    }

    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { PrivacyText("搜索楼名") },
            placeholder = { PrivacyText("如 南光、翔安、图书馆") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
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
        if (places.isEmpty()) {
            PreviewCard {
                PrivacyText("地图数据未随安装包提供", fontWeight = FontWeight.Bold)
                PrivacyText(
                    "请重新安装完整安装包后再试。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            PreviewCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PrivacyText(
                        when {
                            results.isEmpty() -> "没有匹配的楼名"
                            query.isNotBlank() -> "「${query.trim()}」匹配 ${results.size} 栋"
                            else -> "$campus · ${results.size} 栋 · 双指拖动缩放"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    // 楼名开关：字号比普通按钮小半号；开=蓝底白字，关=白底蓝边。
                    Surface(
                        onClick = { labelsOn = !labelsOn },
                        shape = RoundedCornerShape(999.dp),
                        color = if (labelsOn) themePrimary() else MaterialTheme.colorScheme.surface,
                        contentColor = if (labelsOn) MaterialTheme.colorScheme.onPrimary else themePrimary(),
                        border = if (labelsOn) null else BorderStroke(1.dp, themePrimary()),
                    ) {
                        PrivacyText(
                            if (labelsOn) "楼名：开" else "楼名：关",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    TextButton(onClick = { fullMapOpen = true }, enabled = results.isNotEmpty()) {
                        PrivacyText("全屏")
                    }
                }
                if (results.isEmpty()) {
                    Box(
                        Modifier.fillMaxWidth().height(180.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        PrivacyText(
                            "换个关键词或校区试试",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    // 嵌入页面滚动容器：单指留给页面滚动，双指拖动/缩放与点标记选楼仍由地图处理；
                    // 需要单指拖动看地图就点上方「全屏」。
                    CampusPlaceMap(
                        places = results,
                        campus = campus,
                        picked = picked,
                        showLabels = labelsOn,
                        onPick = { picked = it },
                        modifier = Modifier.fillMaxWidth().height(360.dp),
                        gesturesEnabled = false,
                    )
                }
                val current = picked
                if (current != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            PrivacyText(
                                current.name,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            PrivacyText(
                                "${current.campus} · ${current.coordinateText} · GCJ-02",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else if (results.isNotEmpty()) {
                    PrivacyText(
                        "地图只画思明／翔安／漳州三校区；马来西亚分校请在校区里单独选。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        PreviewSectionHeader("定位")
        PreviewCard(spacing = 0.dp) {
            PreviewListRow(
                icon = R.drawable.ic_nav_location,
                title = "课程坐标",
                subtitle = "为每门课的上课地点绑定签到位置，供雷达签到使用",
                onClick = onOpenCourseLocation,
            )
        }
        PreviewCard {
            PrivacyText(
                "手机原始定位为 WGS-84，现场采点与「用当前位置」在采集时已转成 GCJ-02；地图、已存课程坐标与签到提交统一是 GCJ-02，直接对应，无需再换算。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (fullMapOpen) {
        val visible = remember(results, campus) { mapVisiblePlaces(results, campus) }
        val center = picked ?: visible.firstOrNull()
        TileMapPickerDialog(
            initialLatitude = center?.latitude,
            initialLongitude = center?.longitude,
            onPicked = { _, _ -> },
            onDismiss = { fullMapOpen = false },
            markers = visible.map {
                TileMapMarker(
                    id = it.id,
                    latitude = it.latitude,
                    longitude = it.longitude,
                    title = it.name,
                    preferred = picked?.id == it.id,
                )
            },
            onMarkerTap = { marker ->
                picked = results.firstOrNull { it.id == marker.id }
                fullMapOpen = false
            },
            title = "校园地图",
            subtitle = "${if (query.isBlank()) campus else "搜索「${query.trim()}」"} · ${visible.size} 栋 · 点标记看楼名",
        )
    }
}
