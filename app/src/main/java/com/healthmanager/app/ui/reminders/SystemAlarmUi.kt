package com.healthmanager.app.ui.reminders

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.healthmanager.app.reminder.ReminderTime
import com.healthmanager.app.reminder.SystemAlarm
import com.healthmanager.app.reminder.SystemAlarmCopy
import com.healthmanager.app.reminder.SystemAlarmLauncher
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.SecondaryText

/**
 * 一次「写入手机闹钟」请求：提醒名称、时间点列表与重复星期（来自列表卡片或编辑草稿），
 * 以及用于选择文案的保存/启用状态。
 *
 * @property saved 是否已保存到应用内：列表卡片恒为 true；编辑页新建草稿为 false，
 *   编辑已保存提醒（含未保存修改的草稿）为 true。
 * @property enabled 提醒当前是否启用：列表卡片取已保存提醒的状态；编辑页取草稿开关。
 */
data class SystemAlarmRequest(
    val name: String,
    val times: List<String>,
    val weekdays: Set<Int>,
    val saved: Boolean,
    val enabled: Boolean,
)

/**
 * 「写入手机闹钟」确认/选择时间点弹窗（PRD v1.3.1 增补）。
 *
 * - 展示将要预填的时间、重复、名称与限制说明；
 * - 多个时间点时逐个选择（一次写入一个，因为系统时钟 App 每次只能预填一个闹钟）；
 * - 确认后通过 [SystemAlarmLauncher] 打开系统时钟 App 界面（`EXTRA_SKIP_UI=false`）；
 *   是否自动保存或需确认保存、是否采用重复/标签由时钟 App 决定（AOSP DeskClock 实测自动保存，
 *   厂商兼容性未验证），写入结果以时钟 App 显示为准；
 * - 不修改应用内提醒与调度；限制说明由 [SystemAlarmCopy.dialogLimitation] 按
 *   [SystemAlarmRequest.saved] / [SystemAlarmRequest.enabled] 分三态输出，不对停用提醒或
 *   未保存草稿承诺应用内通知。
 */
@Composable
fun SystemAlarmWriteDialog(
    request: SystemAlarmRequest,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var selectedTime by remember(request) { mutableStateOf(request.times.firstOrNull()) }
    val repeatText = ReminderTime.repeatSummary(request.weekdays)
    val messageText = SystemAlarm.messageFor(request.name)
    val limitationText = SystemAlarmCopy.dialogLimitation(
        saved = request.saved,
        enabled = request.enabled,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardBg,
        title = {
            Text(
                text = "写入手机闹钟",
                style = MaterialTheme.typography.titleLarge,
                color = MainText,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "将打开系统时钟 App，并按以下内容预填；写入结果以时钟 App 显示为准（部分时钟 App 会自动写入，部分需确认保存）。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MainText,
                )
                if (request.times.size > 1) {
                    Text(
                        text = "选择要写入的时间点（多个时间点需逐个写入）",
                        style = MaterialTheme.typography.labelMedium,
                        color = SecondaryText,
                    )
                    request.times.forEach { time ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selectedTime == time,
                                    role = Role.RadioButton,
                                    onClick = { selectedTime = time },
                                )
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selectedTime == time,
                                onClick = null,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = time,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MainText,
                            )
                        }
                    }
                } else {
                    Text(
                        text = "时间：${request.times.firstOrNull() ?: "—"}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MainText,
                    )
                }
                Text(
                    text = "重复：$repeatText",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MainText,
                )
                Text(
                    text = "时钟标签：$messageText",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MainText,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = limitationText,
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val time = selectedTime
                    val spec = if (time != null) {
                        SystemAlarm.buildSpec(request.name, time, request.weekdays)
                    } else {
                        null
                    }
                    if (spec == null) {
                        Toast.makeText(context, "提醒时间或重复设置无效，无法写入手机闹钟", Toast.LENGTH_LONG).show()
                    } else {
                        val launched = SystemAlarmLauncher.launch(context, spec)
                        if (launched) {
                            Toast.makeText(context, "已打开系统时钟，请核对写入结果", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "未找到可用的系统时钟应用，无法写入手机闹钟", Toast.LENGTH_LONG).show()
                        }
                    }
                    onDismiss()
                },
                enabled = selectedTime != null,
            ) {
                Text(
                    text = "打开时钟写入",
                    color = Primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = PrimaryDark)
            }
        },
    )
}
