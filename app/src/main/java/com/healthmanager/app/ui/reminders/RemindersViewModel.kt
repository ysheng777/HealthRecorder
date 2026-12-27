package com.healthmanager.app.ui.reminders

import android.app.Application
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.ReminderEntity
import com.healthmanager.app.reminder.ReminderTime
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZonedDateTime

/**
 * 提醒列表卡片（已按 PRD 5.6.1 排序并算好展示文案）。
 *
 * - 启用中的提醒按 `nextTriggerAtMillis` 升序在前（无有效触发时间点的排在同组末尾）；
 * - 已停用的提醒按创建时间倒序在后。
 */
data class ReminderCardUi(
    val reminder: ReminderEntity,
    /** 关联表单名；null 表示未关联或关联表单已被删除。 */
    val formName: String?,
    /** 关联表单图标 id；null 时卡片使用铃铛图标。 */
    val formIcon: String?,
    val times: List<String>,
    val repeatSummary: String,
    /** 启用：「下次提醒：今天 20:00」；停用：「已停用 · 开启后按每天 08:00 提醒」。 */
    val statusLine: String,
    /** 开关的即时展示值（切换请求在途时使用乐观值，失败会回滚）。 */
    val effectiveEnabled: Boolean,
    val toggling: Boolean,
    val nextTriggerAtMillis: Long?,
)

data class RemindersUiState(
    val loaded: Boolean = false,
    val cards: List<ReminderCardUi> = emptyList(),
    val totalTimes: Int = 0,
    val notificationsEnabled: Boolean = true,
    val exactAlarmEnabled: Boolean = true,
    val showExactAlarmDialog: Boolean = false,
) {
    val hasReminders: Boolean get() = cards.isNotEmpty()

    /** 权限提示卡仅在存在提醒且对应权限缺失时显示；权限齐全时都不显示。 */
    val showNotificationPrompt: Boolean get() = hasReminders && !notificationsEnabled
    val showExactAlarmPrompt: Boolean get() = hasReminders && !exactAlarmEnabled
}

sealed interface RemindersEvent {
    /** 需要界面拉起 Android 13+ 的 `POST_NOTIFICATIONS` 系统权限请求（VM 已持久化 notif_requested）。 */
    data object RequestNotificationPermission : RemindersEvent
}

/**
 * 提醒列表页 ViewModel（PRD 5.6.1 / 5.6.4 / M02 / M04 / M05）。
 *
 * 职责：
 * - 合并 `reminders`、`forms` 与时间刻度，按规则排序并生成卡片展示数据；
 * - 启用/停用开关：乐观更新 + 调 `repository.setReminderEnabled` + 协程调用 `scheduler.scheduleAll()`，
 *   失败回滚并提示；
 * - 首次打开启用开关时的权限流程：Android 13+ 首次通知权限请求、精确闹钟一次性说明；
 * - 从系统设置/权限对话框返回（ON_RESUME）时刷新权限状态、重排全部提醒，并在通知由关闭变为开启时
 *   补展示一次精确闹钟说明；
 * - 仅在用户主动操作（切换开关、点击“去开启”、通知权限结果返回）时触发权限弹窗/说明；
 *   单纯进入页面（含导入备份后）只显示提示卡，不自动弹窗。
 */
class RemindersViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = HealthApp.instance.repository
    private val scheduler = HealthApp.instance.scheduler
    private val preferences = HealthApp.instance.preferences
    private val permissions = ReminderPermissions(application)

    private val togglingIds = MutableStateFlow<Set<String>>(emptySet())
    private val overrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    private val exactDialogVisible = MutableStateFlow(false)
    private val eventsChannel = Channel<RemindersEvent>(Channel.BUFFERED)
    val events: Flow<RemindersEvent> = eventsChannel.receiveAsFlow()

    private val permissionSnapshot = MutableStateFlow(
        PermissionSnapshot(
            notificationsEnabled = permissions.areNotificationsEnabled(),
            exactAlarmEnabled = permissions.canScheduleExact(),
        )
    )
    private val exactDialogMutex = Mutex()

    /** 每 30 秒刷新一次“今天/明天/周X”的相对时间显示与排序基准。 */
    private val ticker: Flow<ZonedDateTime> = flow {
        while (true) {
            emit(ZonedDateTime.now())
            delay(30_000L)
        }
    }

    private val extras: Flow<Extras> = combine(
        permissionSnapshot,
        togglingIds,
        overrides,
        exactDialogVisible,
    ) { snapshot, toggling, overrideMap, dialogVisible ->
        Extras(snapshot, toggling, overrideMap, dialogVisible)
    }

    val uiState: StateFlow<RemindersUiState> = combine(
        repository.reminders,
        repository.forms,
        ticker,
        extras,
    ) { reminders, forms, now, extra ->
        buildState(reminders, forms, now, extra)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = RemindersUiState(),
    )

    private fun buildState(
        reminders: List<ReminderEntity>,
        forms: List<FormEntity>,
        now: ZonedDateTime,
        extra: Extras,
    ): RemindersUiState {
        val formMap = forms.associateBy { it.id }
        val cards = reminders.map { reminder ->
            val form = reminder.formId?.let { formMap[it] }
            val times = ReminderTime.parseTimesJson(reminder.timesJson)
            val weekdays = ReminderTime.parseWeekdaysJson(reminder.weekdaysJson)
            val summary = ReminderTime.repeatSummary(weekdays)
            val nextTriggerAt = if (reminder.enabled) {
                runCatching { ReminderTime.nextTriggerAt(reminder, now) }.getOrNull()
            } else {
                null
            }
            val statusLine = if (reminder.enabled) {
                if (nextTriggerAt != null) {
                    "下次提醒：${ReminderTime.formatNextTrigger(nextTriggerAt, now)}"
                } else {
                    "下次提醒：暂无可用时间点"
                }
            } else {
                val earliest = ReminderTime.earliestTime(reminder) ?: "--:--"
                "已停用 · 开启后按$summary $earliest 提醒"
            }
            ReminderCardUi(
                reminder = reminder,
                formName = form?.name,
                formIcon = form?.icon,
                times = times,
                repeatSummary = if (summary.isBlank()) "未选择" else summary,
                statusLine = statusLine,
                effectiveEnabled = extra.overrides[reminder.id] ?: reminder.enabled,
                toggling = reminder.id in extra.togglingIds,
                nextTriggerAtMillis = nextTriggerAt,
            )
        }
        val enabled = cards
            .filter { it.reminder.enabled }
            .sortedWith(
                compareBy<ReminderCardUi> { it.nextTriggerAtMillis == null }
                    .thenBy { it.nextTriggerAtMillis ?: Long.MAX_VALUE }
                    .thenBy { it.reminder.createdAt }
                    .thenBy { it.reminder.id }
            )
        val disabled = cards
            .filter { !it.reminder.enabled }
            .sortedWith(
                compareByDescending<ReminderCardUi> { it.reminder.createdAt }
                    .thenBy { it.reminder.id }
            )
        return RemindersUiState(
            loaded = true,
            cards = enabled + disabled,
            totalTimes = cards.sumOf { it.times.size },
            notificationsEnabled = extra.snapshot.notificationsEnabled,
            exactAlarmEnabled = extra.snapshot.exactAlarmEnabled,
            showExactAlarmDialog = extra.showExactAlarmDialog,
        )
    }

    /**
     * 列表页每次 ON_RESUME 调用：
     * 1. 重新读取通知/精确闹钟状态（从系统设置返回后提示卡即时刷新）；
     * 2. 协程重排启用中的提醒（授权后按精确/非精确新能力重新调度）；
     * 3. 若通知可用性由 false → true（从系统设置开启通知后返回），且仍有启用提醒、精确闹钟
     *    未授权且说明标记未写过，则补展示一次精确闹钟说明（M05）。
     *
     * 初始进入页面时 VM 已读取当前状态，previous == current，因此不会自动弹说明/权限请求
     * （含导入备份后首次进入；仅显示提示卡）。
     */
    fun onScreenResumed() {
        val previous = permissionSnapshot.value
        val current = PermissionSnapshot(
            notificationsEnabled = permissions.areNotificationsEnabled(),
            exactAlarmEnabled = permissions.canScheduleExact(),
        )
        permissionSnapshot.value = current
        viewModelScope.launch {
            runCatching { scheduler.scheduleAll() }
                .onFailure { Log.w(TAG, "reschedule on resume failed", it) }
        }
        if (!previous.notificationsEnabled && current.notificationsEnabled) {
            maybeShowExactAlarmExplanation()
        }
    }

    /**
     * 通知权限请求结果返回（列表页“去开启”弹系统请求、或打开启用开关时发起首次请求）。
     * 无论允许/拒绝都刷新状态并重排；允许（或通知已可用）后按规则补展示精确闹钟说明。
     */
    fun onNotificationPermissionResult(granted: Boolean) {
        Log.d(TAG, "POST_NOTIFICATIONS result granted=$granted")
        refreshPermissionState()
        viewModelScope.launch {
            runCatching { scheduler.scheduleAll() }
                .onFailure { Log.w(TAG, "reschedule after notification permission failed", it) }
        }
        if (granted || permissions.areNotificationsEnabled()) {
            maybeShowExactAlarmExplanation()
        }
    }

    /**
     * 启用/停用开关（PRD 5.6.1 / M02）：
     * - 先乐观更新开关显示并立即落库 `setReminderEnabled`；
     * - 随后协程调用 `scheduler.scheduleAll()` 重排（关闭即取消旧调度，开启按新状态排）；
     * - 任一步骤失败：回滚到原启用状态、尽量恢复原调度，并 Toast 提示；
     * - 打开开关且成功：按 5.6.4 处理通知权限（首次请求）/精确闹钟说明。
     */
    fun setReminderEnabled(reminderId: String, enabled: Boolean) {
        val card = uiState.value.cards.firstOrNull { it.reminder.id == reminderId } ?: return
        val previous = card.reminder.enabled
        if (previous == enabled) return
        if (reminderId in togglingIds.value) return

        togglingIds.update { it + reminderId }
        overrides.update { it + (reminderId to enabled) }
        viewModelScope.launch {
            var failed = false
            try {
                repository.setReminderEnabled(reminderId, enabled)
                scheduler.scheduleAll()
            } catch (t: Throwable) {
                failed = true
                Log.w(TAG, "toggle reminder failed id=$reminderId enabled=$enabled", t)
            }
            if (failed) {
                // 回滚：恢复数据库原状态并尽量重新调度，UI 乐观值随后移除、回到真实状态。
                runCatching { repository.setReminderEnabled(reminderId, previous) }
                    .onFailure { Log.w(TAG, "rollback reminder enabled state failed id=$reminderId", it) }
                runCatching { scheduler.scheduleAll() }
                    .onFailure { Log.w(TAG, "reschedule after rollback failed", it) }
                Toast.makeText(getApplication(), "操作失败，请重试", Toast.LENGTH_SHORT).show()
            } else {
                refreshPermissionState()
                if (enabled) handlePermissionAfterEnable()
            }
            overrides.update { it - reminderId }
            togglingIds.update { it - reminderId }
        }
    }

    /** 打开启用开关成功后：首次通知权限走系统请求；否则直接按“通知已开”规则尝试精确闹钟说明。 */
    private fun handlePermissionAfterEnable() {
        if (permissions.shouldAutoRequestNotificationOnSave()) {
            permissions.markNotificationRequested()
            if (eventsChannel.trySend(RemindersEvent.RequestNotificationPermission).isFailure) {
                Log.w(TAG, "dispatch notification permission request failed")
            }
        } else {
            maybeShowExactAlarmExplanation()
        }
    }

    /**
     * 精确闹钟一次性说明（PRD 5.6.4 / M05）：
     * 仅当（通知权限已开启 或 Android <13）、存在启用中的提醒、精确闹钟未授权、
     * 且说明标记未写过时展示一次；展示前即持久化标记。
     */
    private fun maybeShowExactAlarmExplanation() {
        viewModelScope.launch {
            exactDialogMutex.withLock {
                if (exactDialogVisible.value) return@withLock
                val notificationsOn = permissions.areNotificationsEnabled()
                val exactOn = permissions.canScheduleExact()
                permissionSnapshot.value = PermissionSnapshot(
                    notificationsEnabled = notificationsOn,
                    exactAlarmEnabled = exactOn,
                )
                if (!permissions.isNotificationReadyForExactExplanation() || exactOn) return@withLock
                if (runCatching { preferences.isExactAlarmExplained() }.getOrDefault(false)) return@withLock
                val hasEnabled = runCatching { repository.getAllReminders().any { it.enabled } }
                    .getOrDefault(false)
                if (!hasEnabled) return@withLock
                runCatching { preferences.setExactAlarmExplained(true) }
                    .onFailure { Log.w(TAG, "persist exact alarm explained flag failed", it) }
                exactDialogVisible.value = true
            }
        }
    }

    /** 关闭精确闹钟说明对话框（“暂不开启”或点击外部/返回）。提示卡继续按真实权限状态显示。 */
    fun dismissExactAlarmExplanation() {
        exactDialogVisible.value = false
        refreshPermissionState()
    }

    private fun refreshPermissionState() {
        permissionSnapshot.value = PermissionSnapshot(
            notificationsEnabled = permissions.areNotificationsEnabled(),
            exactAlarmEnabled = permissions.canScheduleExact(),
        )
    }

    private data class PermissionSnapshot(
        val notificationsEnabled: Boolean,
        val exactAlarmEnabled: Boolean,
    )

    private data class Extras(
        val snapshot: PermissionSnapshot,
        val togglingIds: Set<String>,
        val overrides: Map<String, Boolean>,
        val showExactAlarmDialog: Boolean,
    )

    companion object {
        private const val TAG = "RemindersViewModel"
    }
}
