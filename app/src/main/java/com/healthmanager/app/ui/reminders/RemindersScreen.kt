package com.healthmanager.app.ui.reminders

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.healthmanager.app.reminder.ReminderTime
import com.healthmanager.app.ui.theme.Amber
import com.healthmanager.app.ui.theme.AmberSoft
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText

/**
 * 「提醒」Tab 根页面（PRD 5.6.1 / 5.6.4 / 图 6）。
 *
 * 页面结构：
 * - TopAppBar：「提醒」+ 右上「添加提醒」；无返回按钮（底部 Tab 根页面）。
 * - 「我的提醒」标题与统计「N 个提醒 · M 个时间点」。
 * - 权限提示区（仅存在提醒且权限缺失时）：通知权限 / 精确闹钟提示卡 +「去开启」。
 * - 提醒卡片：启用中按下次触发时间升序在前，停用按创建时间倒序在后；点击进入编辑，
 *   开关即时启用/停用。
 * - 列表末尾「添加提醒」与本地触发说明；无提醒时显示空态（不显示权限提示卡）。
 *
 * 权限交互（5.6.4）：
 * - 通知「去开启」：Android 13+ 未授予且系统仍允许请求 → 发起 POST_NOTIFICATIONS（仅首次自动
 *   请求；首次由保存/开关流程负责，手动点击入口时按 shouldShowRequestPermissionRationale 判断），
 *   否则跳应用通知设置；Android 8–12 直接跳通知设置。
 * - 精确「去开启」：跳系统「闹钟和提醒」授权页（失败回退应用详情）。
 * - 每次 ON_RESUME 刷新权限状态并调用 scheduler.scheduleAll() 重排；若通知权限由关变开且存在
 *   启用提醒、精确闹钟未授权且未说明过，补展示一次精确闹钟说明（M05）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemindersScreen(onEditReminder: (String?) -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val permissions = remember(context) { ReminderPermissions(context) }
    val viewModel: RemindersViewModel = viewModel<RemindersViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var alarmWriteRequest by remember { mutableStateOf<SystemAlarmRequest?>(null) }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onNotificationPermissionResult(granted)
    }

    // 打开启用开关时首次通知权限请求由 VM 发起事件，这里负责拉起系统对话框。
    // 以 launcher 为 key：Activity 重建后重启收集，避免使用旧的 ActivityResult 注册器。
    LaunchedEffect(viewModel, notificationLauncher) {
        viewModel.events.collect { event ->
            when (event) {
                RemindersEvent.RequestNotificationPermission -> {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }

    // 从系统设置/权限对话框返回时刷新权限状态、重排提醒，并按规则补一次精确说明。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.onScreenResumed()
    }

    val onOpenNotificationEntry: () -> Unit = {
        if (permissions.canRequestNotificationFromSettingsEntry(activity)) {
            // 仅在系统仍允许展示权限请求时再次请求；已永久拒绝/被关闭则走系统通知设置。
            permissions.markNotificationRequested()
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            permissions.openNotificationSettings()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = PageBg,
        // 根 Tab 页面自管顶部 inset（TopAppBar 自带状态栏 inset）；底部由 AppNav 的
        // NavigationBar 占位，这里不再重复消费底部系统栏，避免双重留白。
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "提醒",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MainText,
                        fontWeight = FontWeight.Bold,
                    )
                },
                actions = {
                    TextButton(
                        onClick = { onEditReminder(null) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                            tint = Primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(2.dp))
                        Text(
                            text = "添加提醒",
                            style = MaterialTheme.typography.labelLarge,
                            color = Primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = PageBg,
                    titleContentColor = MainText,
                    actionIconContentColor = Primary,
                ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when {
                !state.loaded -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Primary, strokeWidth = 2.dp)
                    }
                }

                !state.hasReminders -> {
                    EmptyRemindersContent(onAdd = { onEditReminder(null) })
                }

                else -> {
                    RemindersListContent(
                        state = state,
                        onEditReminder = onEditReminder,
                        onToggle = { id, checked -> viewModel.setReminderEnabled(id, checked) },
                        onOpenNotificationEntry = onOpenNotificationEntry,
                        onOpenExactAlarmSettings = { permissions.openExactAlarmSettings() },
                        onWriteSystemAlarm = { card ->
                            alarmWriteRequest = SystemAlarmRequest(
                                name = card.reminder.name,
                                times = card.times,
                                weekdays = ReminderTime.parseWeekdaysJson(card.reminder.weekdaysJson).toSet(),
                                // 列表入口均取自已保存提醒；停用卡片保留入口，按 enabled=false 展示停用文案。
                                saved = true,
                                enabled = card.reminder.enabled,
                            )
                        },
                    )
                }
            }
        }
    }

    if (state.showExactAlarmDialog) {
        ExactAlarmExplanationDialog(
            onGoToSettings = {
                viewModel.dismissExactAlarmExplanation()
                permissions.openExactAlarmSettings()
            },
            onSkip = { viewModel.dismissExactAlarmExplanation() },
        )
    }

    // 写入手机闹钟（系统时钟 App）确认/时间点选择弹窗。
    alarmWriteRequest?.let { request ->
        SystemAlarmWriteDialog(
            request = request,
            onDismiss = { alarmWriteRequest = null },
        )
    }
}

// ---------------------------------------------------------------------------
// 列表
// ---------------------------------------------------------------------------

@Composable
private fun RemindersListContent(
    state: RemindersUiState,
    onEditReminder: (String?) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onOpenNotificationEntry: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onWriteSystemAlarm: (ReminderCardUi) -> Unit,
) {
    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "我的提醒",
                    style = MaterialTheme.typography.titleLarge,
                    color = MainText,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${state.cards.size} 个提醒 · ${state.totalTimes} 个时间点",
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                )
            }
        }

        // 权限提示区：仅当存在提醒且权限缺失时显示；权限齐全时自动消失。
        if (state.showNotificationPrompt) {
            item(key = "prompt-notification") {
                PermissionPromptCard(
                    icon = Icons.Outlined.Notifications,
                    message = "通知权限未开启，提醒可能不会显示",
                    onAction = onOpenNotificationEntry,
                )
            }
        }
        if (state.showExactAlarmPrompt) {
            item(key = "prompt-exact") {
                PermissionPromptCard(
                    icon = Icons.Outlined.Alarm,
                    message = "精确提醒未开启，提醒可能延迟",
                    onAction = onOpenExactAlarmSettings,
                )
            }
        }

        items(items = state.cards, key = { it.reminder.id }) { card ->
            ReminderCard(
                card = card,
                onClick = { onEditReminder(card.reminder.id) },
                onToggle = { checked -> onToggle(card.reminder.id, checked) },
                onWriteSystemAlarm = { onWriteSystemAlarm(card) },
            )
        }

        item(key = "add-reminder") {
            AddReminderButton(onClick = { onEditReminder(null) })
        }

        item(key = "local-note") {
            LocalTriggerNote(modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReminderCard(
    card: ReminderCardUi,
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onWriteSystemAlarm: () -> Unit,
) {
    val reminder = card.reminder
    val iconStyle = reminderIconStyle(card.formIcon)
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = CardBg,
        contentColor = MainText,
        border = BorderStroke(1.dp, DividerColor),
        shadowElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                ReminderIconBadge(style = iconStyle, size = 48.dp)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = reminder.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MainText,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.Link,
                            contentDescription = null,
                            tint = SecondaryText,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (card.formName != null) "关联表单：${card.formName}" else "未关联表单",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = card.effectiveEnabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.padding(top = 2.dp),
                    colors = reminderSwitchColors(),
                )
            }

            Spacer(Modifier.height(12.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                card.times.forEach { time -> ReminderTimeTag(time) }
                RepeatSummaryTag(card.repeatSummary)
            }

            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(DividerColor),
            )
            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.AccessTime,
                    contentDescription = null,
                    tint = SecondaryText,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = card.statusLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "编辑",
                    style = MaterialTheme.typography.labelMedium,
                    color = Primary,
                    fontWeight = FontWeight.SemiBold,
                )
                Icon(
                    imageVector = Icons.Outlined.ChevronRight,
                    contentDescription = null,
                    tint = Primary,
                    modifier = Modifier.size(16.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onWriteSystemAlarm,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Alarm,
                        contentDescription = null,
                        tint = Primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "写入手机闹钟",
                        style = MaterialTheme.typography.labelMedium,
                        color = Primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReminderTimeTag(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(PrimarySoft)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = PrimaryDark,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun RepeatSummaryTag(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, DividerColor, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = SecondaryText,
            fontWeight = FontWeight.Normal,
        )
    }
}

@Composable
private fun PermissionPromptCard(
    icon: ImageVector,
    message: String,
    actionLabel: String = "去开启",
    onAction: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = AmberSoft,
        border = BorderStroke(1.dp, Amber.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Amber,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MainText,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(4.dp))
            TextButton(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = PrimaryDark,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun AddReminderButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Primary.copy(alpha = 0.55f)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = CardBg,
            contentColor = Primary,
        ),
    ) {
        Icon(
            imageVector = Icons.Outlined.Add,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "添加提醒",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

// ---------------------------------------------------------------------------
// 空态与底部说明
// ---------------------------------------------------------------------------

@Composable
private fun EmptyRemindersContent(onAdd: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(56.dp))
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(PrimarySoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Notifications,
                contentDescription = null,
                tint = Primary,
                modifier = Modifier.size(44.dp),
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = "还没有提醒",
            style = MaterialTheme.typography.titleLarge,
            color = MainText,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "添加提醒后，将在设定的时间按重复规则提醒你记录健康数据。",
            style = MaterialTheme.typography.bodyMedium,
            color = SecondaryText,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onAdd,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = Color.White),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "添加提醒",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(32.dp))
        LocalTriggerNote()
        Spacer(Modifier.height(24.dp))
    }
}

/** PRD 5.6.1 底部说明：本地触发性质 + 权限/延迟提示。 */
@Composable
private fun LocalTriggerNote(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Outlined.Notifications,
            contentDescription = null,
            tint = Primary,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "提醒完全离线，由本机系统触发。若提醒延迟，请检查通知权限，并在系统设置中允许『闹钟和提醒』。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
            lineHeight = 18.sp,
        )
    }
}

/** 提醒开关配色：开启使用品牌主色，关闭使用浅灰轨道。 */
@Composable
internal fun reminderSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = Primary,
    checkedBorderColor = Primary,
    uncheckedThumbColor = Color.White,
    uncheckedTrackColor = Color(0xFFC9D6D2),
    uncheckedBorderColor = Color(0xFFC9D6D2),
)
