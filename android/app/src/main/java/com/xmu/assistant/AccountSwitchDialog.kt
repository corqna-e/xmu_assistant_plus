package com.xmu.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 切换账号弹窗：「我的」页与账号二级页共用同一款，避免两处列表口径分叉。
 *
 * [onLogout] 非空时底部多一行「用其他账号登录」；我的页原地切换不需要这一行。
 */
@Composable
internal fun AccountSwitchDialog(
    accounts: List<Pair<String, String>>,
    currentUsername: String,
    onDismiss: () -> Unit,
    onSelect: (String, String) -> Unit,
    onLogout: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    val others = accounts.filterNot { it.first == currentUsername }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { PrivacyText("切换账号") },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (others.isEmpty()) {
                    PrivacyText("本机尚未保存其他账号。退出后可输入新账号登录。")
                } else {
                    PrivacyText("选择已记住的账号直接登录（每行两个）：")
                    others.chunked(2).forEach { rowAccounts ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowAccounts.forEach { (account, secret) ->
                                TextButton(
                                    onClick = {
                                        onDismiss()
                                        onSelect(account, secret)
                                    },
                                    enabled = enabled,
                                    // 半宽按钮去掉默认左右内边距，避免学号尾部被省略号吃掉。
                                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    PrivacyText(
                                        account,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                    )
                                }
                            }
                            if (rowAccounts.size == 1) Box(Modifier.weight(1f))
                        }
                    }
                }
            }
        },
        // 只有账号二级页才多这一行；「我的」页原地切换时必须传 null，
        // 否则空 lambda 会占住右槽，把「取消」顶到左边。
        confirmButton = if (onLogout != null) {
            {
                TextButton(
                    onClick = {
                        onDismiss()
                        onLogout()
                    },
                    enabled = enabled,
                ) { PrivacyText("用其他账号登录") }
            }
        } else null,
        dismissButton = { TextButton(onClick = onDismiss) { PrivacyText("取消") } },
    )
}
