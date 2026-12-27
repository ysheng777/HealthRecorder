package com.healthmanager.app.ui.reminders

import android.Manifest
import android.app.Application
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Error
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerLayoutType
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.reminder.ReminderTime
import com.healthmanager.app.reminder.SystemAlarmCopy
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Danger
import com.healthmanager.app.ui.theme.DangerSoft
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import java.time.LocalTime

/**
 * 「添加/编辑提醒」页（PRD 5.6.2 / 5.6.4 / M01 / M02 / M04 / M05）。
 *
 * @param reminderId null 表示新建；非 null 表示编辑对应提醒。
 * @param onBack 返回提醒列表；保存成功/删除成功/放弃未保存修改时调用。
 *
 * 布局：自带 Scaffold（顶部返回 + 标题，底部固定「保存提醒」），表单区域可滚动，
 * 处理状态栏/导航栏/输入法 inset；编辑时底部提供「删除提醒」入口。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReminderEditScreen(reminderId: String?, onBack: () -> Unit) {
    val context = LocalContext.current
    val application = remember(context) { context.applicationContext as Application }
    val permissions = remember(context) { ReminderPermissions(context) }
    val currentOnBack by rememberUpdatedState(onBack)
    // 空字符串/纯空白按新建处理，避免路由参数异常时误入“编辑不存在的提醒”分支。
    val editId = remember(reminderId) { reminderId?.trim()?.takeIf { it.isNotEmpty() } }

    val viewModel: ReminderEditViewModel = viewModel(
        key = "reminder-edit-${editId ?: "new"}",
        factory = remember(application, editId) {
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    ReminderEditViewModel(application, editId) as T
            }
        },
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // 一次性的界面状态：完成标记、确认弹层、时间选择器。
    var completed by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    var pickerTarget by remember { mutableStateOf<TimePickerTarget?>(null) }
    var alarmWriteRequest by remember { mutableStateOf<SystemAlarmRequest?>(null) }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onNotificationPermissionResult(granted)
    }

    // 以 launcher/permissions 为 key：Activity 重建后重启收集，避免拿着旧的 ActivityResult 注册器/失效的 Activity。
    LaunchedEffect(viewModel, notificationLauncher, permissions) {
        viewModel.events.collect { event ->
            when (event) {
                ReminderEditEvent.RequestNotificationPermission -> {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }

                is ReminderEditEvent.Saved -> {
                    completed = true
                    Toast.makeText(context, "已保存", Toast.LENGTH_SHORT).show()
                    // 先完成保存/重排，再（按用户选择）跳转系统授权页并返回列表；
                    // 从设置返回后由列表 ON_RESUME 刷新权限、重排并更新提示卡。
                    if (event.openExactAlarmSettings) permissions.openExactAlarmSettings()
                    currentOnBack()
                }

                is ReminderEditEvent.Deleted -> {
                    completed = true
                    Toast.makeText(context, "已删除提醒", Toast.LENGTH_SHORT).show()
                    currentOnBack()
                }
            }
        }
    }

    val handleBack: () -> Unit = {
        when {
            completed -> Unit
            // 保存/删除进行中（含等待权限请求与说明对话框）不允许返回，避免取消进行中的事务。
            state.saving || state.deleting -> Unit
            state.loading || state.notFound -> currentOnBack()
            state.isDirty -> showDiscardDialog = true
            else -> currentOnBack()
        }
    }

        // 系统返回与顶栏返回一致：有未保存修改先确认「放弃未保存的内容？」。
    BackHandler {
        handleBack()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = PageBg,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (state.isEdit) "编辑提醒" else "添加提醒",
                        style = MaterialTheme.typography.titleLarge,
                        color = MainText,
                        fontWeight = FontWeight.Bold,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = handleBack,
                        enabled = !state.saving && !state.deleting,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "返回",
                            tint = MainText,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = PageBg,
                    titleContentColor = MainText,
                    navigationIconContentColor = MainText,
                ),
            )
        },
        bottomBar = {
            if (!state.loading && !state.notFound) {
                // 保存失败优先展示；否则把第一个字段校验错误同步到底部，避免表单较长时
                // 顶部字段报错滚出视野后用户看不到任何反馈（字段旁仍有就地错误）。
                val fieldError = state.nameError
                    ?: state.formError
                    ?: state.timesError
                    ?: state.weekdaysError
                EditBottomBar(
                    saving = state.saving,
                    deleting = state.deleting,
                    errorText = state.saveError ?: fieldError,
                    onSave = viewModel::requestSave,
                )
            }
        },
    ) { innerPadding ->
        when {
            state.loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = Primary, strokeWidth = 2.dp)
                }
            }

            state.notFound -> {
                ReminderNotFoundContent(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    onBack = { currentOnBack() },
                )
            }

            else -> {
                EditFormContent(
                    state = state,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    onNameChange = viewModel::updateName,
                    onFormChange = viewModel::updateFormId,
                    onAddTimeClick = {
                        pickerTarget = TimePickerTarget(
                            index = null,
                            initialTime = defaultNextReminderTime(),
                        )
                    },
                    onEditTimeClick = { index, time ->
                        pickerTarget = TimePickerTarget(index = index, initialTime = time)
                    },
                    onRemoveTime = viewModel::removeTime,
                    onToggleWeekday = viewModel::toggleWeekday,
                    onWeekdayPreset = viewModel::applyWeekdayPreset,
                    onEnabledChange = viewModel::setEnabled,
                    onWriteAlarmClick = {
                        alarmWriteRequest = SystemAlarmRequest(
                            name = state.name,
                            times = state.times,
                            weekdays = state.weekdays,
                            // 编辑已保存提醒（含未保存修改的草稿）在应用内已存在；新建草稿尚未保存。
                            saved = state.isEdit,
                            // 应用内通知当前按已保存的启用状态运行；草稿里的开关改动需保存后才生效。
                            enabled = state.initialDraft?.enabled ?: state.enabled,
                        )
                    },
                    onDelete = viewModel::requestDelete,
                )
            }
        }
    }

    // 时间选择器（添加/修改时间点）：本地校验重复后调用 VM 更新。
    pickerTarget?.let { target ->
        ReminderTimePickerDialog(
            initialTime = target.initialTime,
            existingTimes = state.times,
            editingIndex = target.index,
            onDismiss = { pickerTarget = null },
            onConfirm = { picked ->
                val ok = if (target.index == null) {
                    viewModel.addTime(picked)
                } else {
                    viewModel.updateTime(target.index, picked)
                }
                if (ok) pickerTarget = null
                ok
            },
        )
    }

    // 放弃未保存修改确认（PRD 5.6.2）。
    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = {
                Text(
                    text = "放弃未保存的内容？",
                    style = MaterialTheme.typography.titleLarge,
                    color = MainText,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = "当前修改尚未保存，返回后将丢失。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SecondaryText,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardDialog = false
                        currentOnBack()
                    },
                ) {
                    Text("放弃", color = Danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) {
                    Text("继续编辑", color = PrimaryDark)
                }
            },
            containerColor = CardBg,
        )
    }

    // 删除提醒二次确认（PRD 5.6.2）。
    if (state.showDeleteDialog) {
        val displayName = state.name.trim().ifEmpty { "未命名提醒" }
        AlertDialog(
            onDismissRequest = viewModel::dismissDeleteDialog,
            title = {
                Text(
                    text = "删除提醒『$displayName』？",
                    style = MaterialTheme.typography.titleLarge,
                    color = MainText,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = "删除后将不再提醒。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SecondaryText,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = viewModel::confirmDelete,
                    colors = ButtonDefaults.textButtonColors(contentColor = Danger),
                ) {
                    Text("删除", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissDeleteDialog) {
                    Text("取消", color = SecondaryText)
                }
            },
            containerColor = CardBg,
        )
    }

    // 精确闹钟一次性说明（保存启用提醒时展示；展示前 VM 已持久化标记）。
    if (state.showExactAlarmDialog) {
        ExactAlarmExplanationDialog(
            onGoToSettings = { viewModel.onExactAlarmChoice(goToSettings = true) },
            onSkip = { viewModel.onExactAlarmChoice(goToSettings = false) },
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
// 表单内容
// ---------------------------------------------------------------------------

private data class TimePickerTarget(
    val index: Int?,
    val initialTime: String,
)

/** 添加时间时的默认值：当前时间之后的最近整点；已过 23:00 则为 23:00（PRD 5.6.2）。 */
private fun defaultNextReminderTime(): String = FieldRules.defaultTimeAfterNow(LocalTime.now())

@Composable
private fun EditFormContent(
    state: ReminderEditUiState,
    modifier: Modifier,
    onNameChange: (String) -> Unit,
    onFormChange: (String?) -> Unit,
    onAddTimeClick: () -> Unit,
    onEditTimeClick: (Int, String) -> Unit,
    onRemoveTime: (Int) -> Unit,
    onToggleWeekday: (Int) -> Unit,
    onWeekdayPreset: (Set<Int>) -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onWriteAlarmClick: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BasicInfoSection(
            state = state,
            onNameChange = onNameChange,
            onFormChange = onFormChange,
        )
        TimesSection(
            times = state.times,
            timesError = state.timesError,
            canAdd = state.canAddTime,
            onAddClick = onAddTimeClick,
            onEditClick = onEditTimeClick,
            onRemove = onRemoveTime,
        )
        RepeatSection(
            weekdays = state.weekdays,
            weekdaysError = state.weekdaysError,
            onToggle = onToggleWeekday,
            onPreset = onWeekdayPreset,
        )
        SystemAlarmSection(
            enabled = state.times.isNotEmpty() && state.weekdays.isNotEmpty() &&
                !state.saving && !state.deleting,
            missingSetup = state.times.isEmpty() || state.weekdays.isEmpty(),
            saved = state.isEdit,
            reminderEnabled = state.initialDraft?.enabled ?: state.enabled,
            onClick = onWriteAlarmClick,
        )
        EnabledSection(
            enabled = state.enabled,
            onEnabledChange = onEnabledChange,
        )
        if (state.isEdit) {
            Spacer(Modifier.height(2.dp))
            OutlinedButton(
                onClick = onDelete,
                enabled = !state.saving && !state.deleting,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Danger.copy(alpha = 0.45f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = CardBg,
                    contentColor = Danger,
                    disabledContentColor = Danger.copy(alpha = 0.4f),
                ),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "删除提醒",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun BasicInfoSection(
    state: ReminderEditUiState,
    onNameChange: (String) -> Unit,
    onFormChange: (String?) -> Unit,
) {
    FormCard {
        SectionTitle(title = "基本信息")
        OutlinedTextField(
            value = state.name,
            onValueChange = onNameChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("提醒名称") },
            placeholder = { Text("如：早晚降压药") },
            singleLine = true,
            isError = state.nameError != null,
            supportingText = {
                val error = state.nameError
                if (error != null) {
                    Text(error, color = Danger)
                } else {
                    Text("必填，1–20 个字符；不可与已有提醒重名", color = SecondaryText)
                }
            },
            shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        FormDropdown(state = state, onFormChange = onFormChange)
    }
}

@Composable
private fun FormDropdown(
    state: ReminderEditUiState,
    onFormChange: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val checkIcon: @Composable () -> Unit = {
        Icon(
            imageVector = Icons.Outlined.Check,
            contentDescription = null,
            tint = Primary,
            modifier = Modifier.size(18.dp),
        )
    }
    // 未选中项保留同宽占位，避免文字左右跳动。
    val emptyIcon: @Composable () -> Unit = {
        Spacer(Modifier.size(18.dp))
    }
    val missing = state.formError != null || state.selectedFormMissing
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = "关联表单（选填）",
            style = MaterialTheme.typography.labelMedium,
            color = SecondaryText,
        )
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, if (missing) Danger.copy(alpha = 0.65f) else DividerColor),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = CardBg,
                    contentColor = MainText,
                ),
                contentPadding = PaddingValues(horizontal = 14.dp),
            ) {
                Text(
                    text = state.selectedFormLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = when {
                        missing -> Danger
                        state.formId == null -> SecondaryText
                        else -> MainText
                    },
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Start,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Outlined.ArrowDropDown,
                    contentDescription = "选择关联表单",
                    tint = SecondaryText,
                )
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.widthIn(min = 220.dp),
            ) {
                val unlinkedSelected = state.formId == null
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "不关联表单",
                            color = if (unlinkedSelected) PrimaryDark else MainText,
                            fontWeight = if (unlinkedSelected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    },
                    leadingIcon = if (unlinkedSelected) checkIcon else emptyIcon,
                    onClick = {
                        expanded = false
                        onFormChange(null)
                    },
                )
                state.forms.forEach { form ->
                    val selected = state.formId == form.id
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = form.name,
                                color = if (selected) PrimaryDark else MainText,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = if (selected) checkIcon else emptyIcon,
                        onClick = {
                            expanded = false
                            onFormChange(form.id)
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        when {
            state.formError != null -> Text(
                text = state.formError,
                style = MaterialTheme.typography.bodySmall,
                color = Danger,
            )

            state.selectedFormMissing -> Text(
                text = "关联表单已不存在，请重新选择",
                style = MaterialTheme.typography.bodySmall,
                color = Danger,
            )

            !state.formsLoaded -> Text(
                text = "正在加载表单…",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )

            state.forms.isEmpty() -> Text(
                text = "还没有表单，可先到「记录」页添加表单；当前仅可选择「不关联表单」。",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )

            else -> Text(
                text = "通知点击后，将打开该表单的新增记录页。",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )
        }
    }
}

@Composable
private fun TimesSection(
    times: List<String>,
    timesError: String?,
    canAdd: Boolean,
    onAddClick: () -> Unit,
    onEditClick: (Int, String) -> Unit,
    onRemove: (Int) -> Unit,
) {
    FormCard {
        SectionTitle(title = "提醒时间", icon = Icons.Outlined.AccessTime)
        Text(
            text = "至少 1 个、最多 6 个时间点；同一天多个时间点会分别提醒。点击时间可修改。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            times.forEachIndexed { index, time ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(PrimarySoft.copy(alpha = 0.65f))
                        .clickable { onEditClick(index, time) }
                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AccessTime,
                        contentDescription = null,
                        tint = Primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = time,
                        style = MaterialTheme.typography.titleMedium,
                        color = PrimaryDark,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "修改",
                        style = MaterialTheme.typography.labelMedium,
                        color = Primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(2.dp))
                    IconButton(
                        onClick = { onRemove(index) },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "删除时间 $time",
                            tint = SecondaryText,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        OutlinedButton(
            onClick = onAddClick,
            enabled = canAdd,
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, if (canAdd) Primary.copy(alpha = 0.5f) else DividerColor),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = CardBg,
                contentColor = Primary,
                disabledContentColor = SecondaryText,
            ),
        ) {
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = if (canAdd) "添加时间" else "最多添加 6 个时间点",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (timesError != null) {
            InlineError(message = timesError)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RepeatSection(
    weekdays: Set<Int>,
    weekdaysError: String?,
    onToggle: (Int) -> Unit,
    onPreset: (Set<Int>) -> Unit,
) {
    FormCard {
        SectionTitle(title = "重复", icon = Icons.Outlined.EventRepeat)
        Text(
            text = "至少选择 1 天；快捷选择仅改变当前勾选，可继续单独调整。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PresetChip(
                label = "每天",
                selected = weekdays == ALL_WEEKDAYS,
                onClick = { onPreset(ALL_WEEKDAYS) },
                modifier = Modifier.weight(1f),
            )
            PresetChip(
                label = "工作日",
                selected = weekdays == WORKDAY_WEEKDAYS,
                onClick = { onPreset(WORKDAY_WEEKDAYS) },
                modifier = Modifier.weight(1f),
            )
            PresetChip(
                label = "周末",
                selected = weekdays == WEEKEND_WEEKDAYS,
                onClick = { onPreset(WEEKEND_WEEKDAYS) },
                modifier = Modifier.weight(1f),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            (1..7).forEach { day ->
                WeekdayChip(
                    label = ReminderTime.weekdayLabel(day),
                    selected = day in weekdays,
                    onClick = { onToggle(day) },
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFFF6FAF9))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Repeat,
                contentDescription = null,
                tint = SecondaryText,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "重复摘要：",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )
            Text(
                text = if (weekdays.isEmpty()) "未选择" else ReminderTime.repeatSummary(weekdays),
                style = MaterialTheme.typography.bodySmall,
                color = if (weekdays.isEmpty()) Danger else MainText,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (weekdaysError != null) {
            InlineError(message = weekdaysError)
        }
    }
}

@Composable
private fun PresetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) PrimarySoft else CardBg)
            .border(1.dp, if (selected) Primary else DividerColor, RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) PrimaryDark else MainText,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun WeekdayChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Primary else CardBg)
            .border(1.dp, if (selected) Primary else DividerColor, RoundedCornerShape(50))
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onClick() })
            .padding(horizontal = 13.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) Color.White else MainText,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun EnabledSection(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = CardBg,
        border = BorderStroke(1.dp, DividerColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "启用提醒",
                    style = MaterialTheme.typography.titleSmall,
                    color = MainText,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "关闭后保存不会触发通知；可随时在提醒列表重新开启。",
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = enabled,
                onCheckedChange = onEnabledChange,
                colors = reminderSwitchColors(),
            )
        }
    }
}

@Composable
private fun SystemAlarmSection(
    enabled: Boolean,
    missingSetup: Boolean,
    saved: Boolean,
    reminderEnabled: Boolean,
    onClick: () -> Unit,
) {
    FormCard {
        SectionTitle(title = "手机闹钟", icon = Icons.Outlined.Alarm)
        Text(
            text = SystemAlarmCopy.editSectionDescription(
                saved = saved,
                enabled = reminderEnabled,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, Primary.copy(alpha = 0.55f)),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = CardBg,
                contentColor = Primary,
                disabledContentColor = SecondaryText.copy(alpha = 0.6f),
            ),
        ) {
            Icon(
                imageVector = Icons.Outlined.Alarm,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "写入手机闹钟",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (missingSetup) {
            Text(
                text = "请先设置提醒时间与重复星期。",
                style = MaterialTheme.typography.bodySmall,
                color = Danger,
            )
        }
    }
}

@Composable
private fun FormCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = CardBg,
        border = BorderStroke(1.dp, DividerColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
private fun SectionTitle(title: String, icon: ImageVector? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MainText,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun InlineError(message: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(
            imageVector = Icons.Outlined.Error,
            contentDescription = null,
            tint = Danger,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(14.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = Danger,
        )
    }
}

// ---------------------------------------------------------------------------
// 底部保存栏 / 未找到
// ---------------------------------------------------------------------------

@Composable
private fun EditBottomBar(
    saving: Boolean,
    deleting: Boolean,
    errorText: String?,
    onSave: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = CardBg,
        shadowElevation = 10.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            if (errorText != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(DangerSoft)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Error,
                        contentDescription = null,
                        tint = Danger,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = Danger,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Button(
                onClick = onSave,
                enabled = !saving && !deleting,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Primary,
                    contentColor = Color.White,
                    disabledContainerColor = Primary.copy(alpha = 0.55f),
                    disabledContentColor = Color.White,
                ),
            ) {
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = Color.White,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = "保存提醒",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun ReminderNotFoundContent(
    modifier: Modifier,
    onBack: () -> Unit,
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(CircleShape)
                .background(DangerSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Error,
                contentDescription = null,
                tint = Danger,
                modifier = Modifier.size(38.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "提醒不存在或已被删除",
            style = MaterialTheme.typography.titleMedium,
            color = MainText,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "请返回提醒列表查看最新内容。",
            style = MaterialTheme.typography.bodyMedium,
            color = SecondaryText,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onBack,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = Color.White),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
        ) {
            Text("返回列表", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
    }
}

// ---------------------------------------------------------------------------
// Material3 时间选择器对话框
// ---------------------------------------------------------------------------

/**
 * 提醒时间选择对话框：24 小时制 Material3 [TimePicker]。
 * 确认时先校验：与其它时间点重复时留在对话框内提示；通过后调用 [onConfirm]，
 * 返回 false（VM 拒绝/状态变化）时同样留在对话框内提示。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderTimePickerDialog(
    initialTime: String,
    existingTimes: List<String>,
    editingIndex: Int?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Boolean,
) {
    val initial = ReminderTime.parseTime(initialTime) ?: LocalTime.of(8, 0)
    val timeState = rememberTimePickerState(
        initialHour = initial.hour,
        initialMinute = initial.minute,
        is24Hour = true,
    )
    var error by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            shape = RoundedCornerShape(24.dp),
            color = CardBg,
            tonalElevation = 2.dp,
            shadowElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = if (editingIndex == null) "添加提醒时间" else "修改提醒时间",
                    style = MaterialTheme.typography.titleLarge,
                    color = MainText,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(8.dp))
                TimePicker(
                    state = timeState,
                    layoutType = TimePickerLayoutType.Vertical,
                )
                if (error != null) {
                    Text(
                        text = error.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = Danger,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("取消", color = SecondaryText)
                    }
                    Spacer(Modifier.width(4.dp))
                    Button(
                        onClick = {
                            val picked = ReminderTime.formatTime(
                                LocalTime.of(timeState.hour, timeState.minute),
                            )
                            val duplicated = existingTimes.withIndex().any { (index, value) ->
                                index != editingIndex && value == picked
                            }
                            if (duplicated) {
                                error = "该时间已存在，请选择其他时间"
                            } else if (onConfirm(picked)) {
                                error = null
                            } else {
                                error = "无法保存该时间，请重试"
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Primary,
                            contentColor = Color.White,
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                    ) {
                        Text("确定", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
