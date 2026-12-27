package com.healthmanager.app.ui.reminders

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsRun
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.healthmanager.app.ui.theme.Amber
import com.healthmanager.app.ui.theme.AmberSoft
import com.healthmanager.app.ui.theme.Blue
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Coral
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import com.healthmanager.app.ui.theme.Success

/** PRD 5.6.2：每个提醒 1–6 个时间点；新建默认含 1 个 08:00。 */
internal const val MAX_REMINDER_TIMES = 6
internal const val DEFAULT_REMINDER_TIME = "08:00"
internal const val MAX_REMINDER_NAME_LENGTH = 20

/** 1=周一 … 7=周日。 */
internal val ALL_WEEKDAYS: Set<Int> = setOf(1, 2, 3, 4, 5, 6, 7)
internal val WORKDAY_WEEKDAYS: Set<Int> = setOf(1, 2, 3, 4, 5)
internal val WEEKEND_WEEKDAYS: Set<Int> = setOf(6, 7)

/** 卡片/编辑页图标配色：优先使用关联表单图标，未关联时使用铃铛。 */
internal data class ReminderIconStyle(
    val icon: ImageVector,
    val tint: Color,
    val background: Color,
)

internal fun reminderIconStyle(formIcon: String?): ReminderIconStyle = when (formIcon) {
    null -> ReminderIconStyle(Icons.Outlined.Notifications, Primary, PrimarySoft)
    "heart" -> ReminderIconStyle(Icons.Outlined.FavoriteBorder, Coral, Color(0xFFFFF1ED))
    "pill" -> ReminderIconStyle(Icons.Outlined.Medication, Primary, PrimarySoft)
    "drop" -> ReminderIconStyle(Icons.Outlined.WaterDrop, Blue, Color(0xFFEAF2FB))
    "thermo" -> ReminderIconStyle(Icons.Outlined.Thermostat, Amber, AmberSoft)
    "activity" -> ReminderIconStyle(Icons.AutoMirrored.Outlined.DirectionsRun, Success, Color(0xFFEAF6F0))
    else -> ReminderIconStyle(Icons.Outlined.Description, Primary, PrimarySoft)
}

@Composable
internal fun ReminderIconBadge(
    style: ReminderIconStyle,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.29f))
            .background(style.background),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = style.icon,
            contentDescription = null,
            tint = style.tint,
            modifier = Modifier.size(size * 0.52f),
        )
    }
}

/**
 * 精确闹钟一次性说明对话框（PRD 5.6.4 / M05）。
 * 文案、按钮与「去开启 / 暂不开启」的语义由调用方处理；展示前调用方需已持久化说明标记。
 */
@Composable
internal fun ExactAlarmExplanationDialog(
    onGoToSettings: () -> Unit,
    onSkip: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onSkip,
        title = {
            Text(
                text = "开启精确提醒",
                style = MaterialTheme.typography.titleLarge,
                color = MainText,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Text(
                text = "为了准时提醒，请在系统设置中允许『闹钟和提醒』。未开启时提醒可能延迟。",
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryText,
            )
        },
        confirmButton = {
            TextButton(onClick = onGoToSettings) {
                Text("去开启", color = PrimaryDark, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onSkip) {
                Text("暂不开启", color = SecondaryText)
            }
        },
        containerColor = CardBg,
    )
}

/** 从任意 Context（可能是 ContextThemeWrapper）向上找到 Activity，用于权限请求与跳转设置。 */
internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current != null) {
        if (current is Activity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}
