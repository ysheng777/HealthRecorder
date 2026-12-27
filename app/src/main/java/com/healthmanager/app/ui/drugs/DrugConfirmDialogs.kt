package com.healthmanager.app.ui.drugs

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.healthmanager.app.data.DrugUsageSummary
import com.healthmanager.app.data.db.DrugEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Confirmation before disabling a drug. It always shows the usage counts fetched
 * with `getDrugUsage` (records and combos) so the user can judge the impact.
 */
@Composable
internal fun DisableDrugDialog(
    drug: DrugEntity,
    usage: DrugUsageSummary,
    onDismiss: () -> Unit,
    onConfirm: suspend () -> Unit,
    onSaved: () -> Unit,
) {
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AppAlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Text(
                text = "停用药品『${drug.name}』？",
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column {
                Text(
                    text = "已有 ${usage.recordCount} 条记录、${usage.comboCount} 个组合使用该药品。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "停用后，新记录不可选，复制上一条与套用组合时跳过该药品；" +
                        "历史记录仍保留并标注「已停用」，组合中保留并标注；可随时恢复。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    GeneralErrorBox(message = message)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (!busy) {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                onConfirm()
                                onSaved()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.toUserMessage("停用药品失败，请重试")
                                busy = false
                            }
                        }
                    }
                },
                enabled = !busy,
                colors = primaryTextButtonColors(),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(text = "停用中", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(text = "停用")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !busy,
                colors = primaryTextButtonColors(),
            ) {
                Text(text = "取消")
            }
        },
    )
}

/**
 * Confirmation before deleting a quick combo. Records never reference combos, so
 * deleting only affects the "使用组合" list from now on.
 */
@Composable
internal fun DeleteComboDialog(
    combo: ComboUi,
    onDismiss: () -> Unit,
    onConfirm: suspend () -> Unit,
    onDeleted: () -> Unit,
) {
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AppAlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Text(
                text = "删除快捷组合『${combo.name}』？",
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column {
                Text(
                    text = "删除后不影响已保存记录。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "该组合将从「使用组合」列表中移除，删除后无法恢复。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    GeneralErrorBox(message = message)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (!busy) {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                onConfirm()
                                onDeleted()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.toUserMessage("删除快捷组合失败，请重试")
                                busy = false
                            }
                        }
                    }
                },
                enabled = !busy,
                colors = dangerTextButtonColors(),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(text = "删除中", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(text = "删除")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !busy,
                colors = primaryTextButtonColors(),
            ) {
                Text(text = "取消")
            }
        },
    )
}
