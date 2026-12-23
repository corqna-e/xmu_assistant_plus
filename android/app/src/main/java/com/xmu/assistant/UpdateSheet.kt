package com.xmu.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * 应用更新弹窗。
 *
 * 只在用户点「我的 → 检查更新」时打开，不做启动时静默检查 —— 本项目是单机工具，
 * 让它在后台悄悄连 GitHub 属于多余打扰。所有状态由 MainScreen 持有，这里只负责呈现。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UpdateSheet(
    currentVersion: Pair<String, Long>,
    state: UpdateUiState,
    autoCheckUpdate: Boolean,
    onAutoCheckUpdateChanged: (Boolean) -> Unit,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    PrivacyText(
                        "应用更新",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    PrivacyText(
                        "当前版本 ${currentVersion.first}（${currentVersion.second}）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // 自动更新从「关于」页移进检查更新弹窗右上。
                PrivacyText("自动更新", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Switch(
                    checked = autoCheckUpdate,
                    onCheckedChange = onAutoCheckUpdateChanged,
                    colors = SwitchDefaults.colors(checkedTrackColor = themePrimary()),
                )
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (state) {
                        UpdateUiState.Checking -> {
                            PrivacyText("正在检查更新…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }

                        is UpdateUiState.NoRelease -> {
                            PrivacyText("暂时没有可用的安装包", fontWeight = FontWeight.Bold)
                            PrivacyText(
                                "发布页还没有上传安装包。可以先继续使用当前版本，稍后再试。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        is UpdateUiState.UpToDate -> {
                            PrivacyText("已是最新版本", fontWeight = FontWeight.Bold)
                            PrivacyText(
                                "当前已安装 ${state.versionName}，没有更高版本可用。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        is UpdateUiState.Available -> {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PrivacyText("发现新版本", fontWeight = FontWeight.Bold)
                                PreviewBadge(state.info.versionName, PreviewBadgeTone.BLUE)
                            }
                            PrivacyText(
                                "安装包 ${formatUpdateSize(state.info.apkSizeBytes)}，下载后自动校验签名再安装。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (state.info.notes.isNotBlank()) {
                                UpdateNotes(state.info.notes)
                            }
                        }

                        is UpdateUiState.Downloading -> {
                            PrivacyText("正在下载更新包 ${state.progress}%", fontWeight = FontWeight.Bold)
                            LinearProgressIndicator(
                                progress = { state.progress / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            PrivacyText(
                                "下载在应用私有目录进行，不占用下载目录，也不需要存储权限。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        is UpdateUiState.Downloaded -> {
                            PrivacyText("下载完成，校验通过", fontWeight = FontWeight.Bold)
                            PrivacyText(
                                "版本 ${state.info.versionName}。点「安装」后交给系统安装器，覆盖安装不会清除本机数据。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        is UpdateUiState.Failed -> {
                            PrivacyText("没能完成", fontWeight = FontWeight.Bold, color = themeWarning())
                            PrivacyText(
                                state.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            when (state) {
                UpdateUiState.Checking, is UpdateUiState.Downloading -> Unit
                is UpdateUiState.NoRelease -> UpdateAction("重新检查", onCheck)
                is UpdateUiState.UpToDate -> UpdateAction("重新检查", onCheck)
                is UpdateUiState.Available -> UpdateAction("下载更新", onDownload)
                is UpdateUiState.Downloaded -> UpdateAction("安装", onInstall)
                is UpdateUiState.Failed -> UpdateAction("重试", onCheck)
            }
        }
    }
}

/** 更新说明：限制高度内部滚动，避免长 changelog 把按钮顶出屏幕。 */
@Composable
private fun UpdateNotes(notes: String) {
    PrivacyText(
        "更新说明",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 200.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        PrivacyText(notes, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun UpdateAction(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = themePrimary(),
        contentColor = Color.White,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(vertical = 13.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PrivacyText(text, fontWeight = FontWeight.Bold)
        }
    }
}

/** 安装包大小：不足 1 MB 时按 KB 显示，避免出现「0.0 MB」。 */
private fun formatUpdateSize(bytes: Long): String = when {
    bytes <= 0L -> "大小未知"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
}
