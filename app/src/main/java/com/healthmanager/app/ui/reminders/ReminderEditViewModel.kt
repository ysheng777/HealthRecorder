package com.healthmanager.app.ui.reminders

import android.app.Application
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.HealthException
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.domain.Naming
import com.healthmanager.app.reminder.NotificationHelper
import com.healthmanager.app.reminder.ReminderTime
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 编辑草稿：用于判断是否有未保存修改（与初始值逐字段比较）。 */
data class ReminderDraft(
    val name: String = "",
    val formId: String? = null,
    val times: List<String> = listOf(DEFAULT_REMINDER_TIME),
    val weekdays: Set<Int> = ALL_WEEKDAYS,
    val enabled: Boolean = true,
)

data class ReminderEditUiState(
    val isEdit: Boolean = false,
    val loading: Boolean = false,
    val notFound: Boolean = false,
    val initialDraft: ReminderDraft? = null,
    val name: String = "",
    val formId: String? = null,
    val times: List<String> = listOf(DEFAULT_REMINDER_TIME),
    val weekdays: Set<Int> = ALL_WEEKDAYS,
    val enabled: Boolean = true,
    val forms: List<FormEntity> = emptyList(),
    val formsLoaded: Boolean = false,
    val otherReminderNames: List<String> = emptyList(),
    val nameError: String? = null,
    val formError: String? = null,
    val timesError: String? = null,
    val weekdaysError: String? = null,
    /** 保存失败（含仓库校验异常）的就地提示；保留所有输入。 */
    val saveError: String? = null,
    val saving: Boolean = false,
    val deleting: Boolean = false,
    val showDeleteDialog: Boolean = false,
    val showExactAlarmDialog: Boolean = false,
) {
    val currentDraft: ReminderDraft
        get() = ReminderDraft(name = name, formId = formId, times = times, weekdays = weekdays, enabled = enabled)

    /** 有未保存修改：新建时与默认草稿比较；编辑时与加载到的初始值比较。 */
    val isDirty: Boolean get() = initialDraft != null && currentDraft != initialDraft

    val canAddTime: Boolean get() = times.size < MAX_REMINDER_TIMES

    val selectedForm: FormEntity? get() = formId?.let { id -> forms.firstOrNull { it.id == id } }

    val selectedFormLabel: String
        get() {
            val id = formId ?: return "不关联表单"
            val form = forms.firstOrNull { it.id == id }
            return when {
                form != null -> form.name
                !formsLoaded -> "加载中…"
                else -> "关联表单已不存在"
            }
        }

    /** 关联表单被删除（极端并发）时，即使未点保存也应就地提示。 */
    val selectedFormMissing: Boolean
        get() = formId != null && formsLoaded && selectedForm == null
}

sealed interface ReminderEditEvent {
    /** 保存流程需要发起 Android 13+ 首次通知权限请求（VM 已持久化 notif_requested）。 */
    data object RequestNotificationPermission : ReminderEditEvent

    /** 保存成功：返回列表；若为 true 同时跳转精确闹钟授权页。 */
    data class Saved(val openExactAlarmSettings: Boolean) : ReminderEditEvent

    /** 删除成功：返回列表并提示「已删除提醒」。 */
    data class Deleted(val reminderId: String) : ReminderEditEvent
}

/**
 * 添加/编辑提醒页 ViewModel（PRD 5.6.2 / 5.6.4 / M01 / M02 / M04 / M05）。
 *
 * 保存权限状态机（仅当保存启用中的提醒时）：
 * 1. 先校验并就地展示字段错误；校验失败不发权限请求、不落库。
 * 2. Android 13+ 且 `POST_NOTIFICATIONS` 未授予且从未请求过 → 置 `notif_requested`，通过事件让
 *    界面拉起系统权限请求；结果返回后（允许/拒绝均继续）进入步骤 3。
 *    （已拒绝/已请求过 → 不再请求，直接进入步骤 3；导入恢复不触发保存流程。）
 * 3. 若“通知已开启（或 Android <13）”、系统不允许精确闹钟且说明标记未写过 → 置说明标记
 *    并展示一次说明对话框；用户选「暂不开启」/「去开启」后再保存调度。通知未开启（Android 13+
 *    被拒/关闭）时不弹说明，等后续通知开启返回/再次保存时按规则补展示。
 * 4. 保存：`repository.saveReminder` → `scheduler.scheduleAll()` → 返回列表；若步骤 3 选择
 *    「去开启」，返回列表的同时跳转系统「闹钟和提醒」授权页，返回后由列表 ON_RESUME 刷新重排。
 * 5. 保存失败（含仓库校验异常）：保留输入并就地提示；不返回。
 *
 * 未保存修改由界面用 [ReminderEditUiState.isDirty] 控制「放弃未保存的内容？」确认。
 */
class ReminderEditViewModel(
    application: Application,
    private val reminderId: String?,
) : AndroidViewModel(application) {
    private val repository = HealthApp.instance.repository
    private val scheduler = HealthApp.instance.scheduler
    private val preferences = HealthApp.instance.preferences
    private val permissions = ReminderPermissions(application)

    private val _uiState = MutableStateFlow(
        ReminderEditUiState(
            isEdit = reminderId != null,
            loading = reminderId != null,
            initialDraft = if (reminderId == null) ReminderDraft() else null,
        )
    )
    val uiState: StateFlow<ReminderEditUiState> = _uiState.asStateFlow()

    private val eventsChannel = Channel<ReminderEditEvent>(Channel.BUFFERED)
    val events: Flow<ReminderEditEvent> = eventsChannel.receiveAsFlow()

    private var pendingSave: PendingSave = PendingSave.None

    init {
        // 其他提醒名称：实时用于重名校验（保存时会再从仓库权威读取一次，避免并发竞态）。
        viewModelScope.launch {
            runCatching {
                repository.reminders.collect { reminders ->
                    _uiState.update { state ->
                        state.copy(
                            otherReminderNames = reminders
                                .filter { it.id != reminderId }
                                .map { it.name },
                        )
                    }
                }
            }.onFailure { Log.w(TAG, "observe reminders failed", it) }
        }
        // 关联表单下拉：全部表单，按加入顺序（DAO 按 position 排序）。
        viewModelScope.launch {
            runCatching {
                repository.forms.collect { forms ->
                    _uiState.update { state -> state.copy(forms = forms, formsLoaded = true) }
                }
            }.onFailure {
                Log.w(TAG, "observe forms failed", it)
                _uiState.update { state -> state.copy(formsLoaded = true) }
            }
        }
        if (reminderId != null) {
            viewModelScope.launch {
                val existing = runCatching { repository.getReminder(reminderId) }.getOrNull()
                if (existing == null) {
                    _uiState.update { it.copy(loading = false, notFound = true, initialDraft = null) }
                } else {
                    val draft = ReminderDraft(
                        name = existing.name,
                        formId = existing.formId,
                        times = ReminderTime.parseTimesJson(existing.timesJson)
                            .ifEmpty { listOf(DEFAULT_REMINDER_TIME) },
                        weekdays = ReminderTime.parseWeekdaysJson(existing.weekdaysJson)
                            .ifEmpty { ALL_WEEKDAYS },
                        enabled = existing.enabled,
                    )
                    _uiState.update {
                        it.copy(
                            loading = false,
                            notFound = false,
                            initialDraft = draft,
                            name = draft.name,
                            formId = draft.formId,
                            times = draft.times,
                            weekdays = draft.weekdays,
                            enabled = draft.enabled,
                        )
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 字段编辑
    // ---------------------------------------------------------------------

    fun updateName(value: String) {
        _uiState.update { it.copy(name = value, nameError = null, saveError = null) }
    }

    fun updateFormId(formId: String?) {
        _uiState.update { it.copy(formId = formId, formError = null, saveError = null) }
    }

    fun setEnabled(enabled: Boolean) {
        _uiState.update { it.copy(enabled = enabled, saveError = null) }
    }

    /** 添加一个时间点（规范化 HH:mm）；重复/超限/非法返回 false 且就地提示。 */
    fun addTime(raw: String): Boolean {
        val normalized = ReminderTime.normalizeTime(raw)
        if (normalized == null) {
            _uiState.update { it.copy(timesError = "提醒时间格式应为 HH:mm") }
            return false
        }
        val current = _uiState.value
        if (current.times.size >= MAX_REMINDER_TIMES) {
            _uiState.update { it.copy(timesError = "最多添加 6 个时间点") }
            return false
        }
        if (current.times.contains(normalized)) {
            _uiState.update { it.copy(timesError = "提醒时间不能重复") }
            return false
        }
        _uiState.update {
            it.copy(times = it.times + normalized, timesError = null, saveError = null)
        }
        return true
    }

    /** 修改第 [index] 个时间点；与其他时间点重复/非法返回 false 且就地提示。 */
    fun updateTime(index: Int, raw: String): Boolean {
        val normalized = ReminderTime.normalizeTime(raw)
        if (normalized == null) {
            _uiState.update { it.copy(timesError = "提醒时间格式应为 HH:mm") }
            return false
        }
        val current = _uiState.value
        if (index !in current.times.indices) return false
        if (current.times.indices.any { it != index && current.times[it] == normalized }) {
            _uiState.update { it.copy(timesError = "提醒时间不能重复") }
            return false
        }
        val updated = current.times.toMutableList().also { it[index] = normalized }
        _uiState.update {
            it.copy(times = updated, timesError = null, saveError = null)
        }
        return true
    }

    /** 删除第 [index] 个时间点；仅剩 1 个时拒绝并提示「至少保留一个提醒时间」。 */
    fun removeTime(index: Int) {
        val current = _uiState.value
        if (index !in current.times.indices) return
        if (current.times.size <= 1) {
            _uiState.update { it.copy(timesError = "至少保留一个提醒时间") }
            return
        }
        _uiState.update {
            it.copy(
                times = it.times.filterIndexed { i, _ -> i != index },
                timesError = null,
                saveError = null,
            )
        }
    }

    fun toggleWeekday(day: Int) {
        if (day !in 1..7) return
        _uiState.update { state ->
            val next = if (day in state.weekdays) state.weekdays - day else state.weekdays + day
            state.copy(
                weekdays = next,
                weekdaysError = if (next.isEmpty()) "请至少选择一天" else null,
                saveError = null,
            )
        }
    }

    /** 快捷项「每天」「工作日」「周末」：仅替换当前选择，不锁定后续调整。 */
    fun applyWeekdayPreset(days: Set<Int>) {
        val clean = days.filterTo(mutableSetOf()) { it in 1..7 }
        if (clean.isEmpty()) return
        _uiState.update {
            it.copy(weekdays = clean, weekdaysError = null, saveError = null)
        }
    }

    // ---------------------------------------------------------------------
    // 保存（含权限流程）
    // ---------------------------------------------------------------------

    fun requestSave() {
        val snapshot = _uiState.value
        if (snapshot.saving || snapshot.deleting || snapshot.loading || snapshot.notFound) return
        pendingSave = PendingSave.None
        _uiState.update {
            it.copy(
                saving = true,
                saveError = null,
                nameError = null,
                formError = null,
                timesError = null,
                weekdaysError = null,
            )
        }
        viewModelScope.launch {
            try {
                val errors = validate()
                if (errors.hasAny) {
                    _uiState.update {
                        it.copy(
                            saving = false,
                            nameError = errors.name,
                            formError = errors.form,
                            timesError = errors.times,
                            weekdaysError = errors.weekdays,
                        )
                    }
                    return@launch
                }
                if (!_uiState.value.enabled) {
                    // 停用状态保存：不处理权限、不弹任何权限请求/说明。
                    startSave(openExactAlarmSettings = false)
                    return@launch
                }
                // 步骤 2：Android 13+ 首次保存启用提醒 → 发起 POST_NOTIFICATIONS 请求。
                if (permissions.shouldAutoRequestNotificationOnSave()) {
                    pendingSave = PendingSave.Notification
                    permissions.markNotificationRequested()
                    eventsChannel.send(ReminderEditEvent.RequestNotificationPermission)
                    return@launch
                }
                // 步骤 3：通知已开（或 Android <13）且精确闹钟未授权且未说明 → 展示一次说明。
                if (shouldShowExactAlarmExplanation()) {
                    pendingSave = PendingSave.Exact
                    runCatching { preferences.setExactAlarmExplained(true) }
                        .onFailure { Log.w(TAG, "persist exact alarm explained flag failed", it) }
                    _uiState.update { it.copy(showExactAlarmDialog = true) }
                    return@launch
                }
                startSave(openExactAlarmSettings = false)
            } catch (t: Throwable) {
                Log.w(TAG, "save flow failed", t)
                pendingSave = PendingSave.None
                _uiState.update {
                    it.copy(saving = false, showExactAlarmDialog = false, saveError = "保存失败，请重试")
                }
            }
        }
    }

    /**
     * 通知权限请求结果返回（允许或拒绝都继续保存）：
     * - 继续前重新检查精确闹钟规则：若此时通知已开、精确未授权且未说明 → 展示一次说明；
     * - 否则（含被拒绝）直接保存并按当前能力调度（拒绝时列表会显示提示卡）。
     */
    fun onNotificationPermissionResult(granted: Boolean) {
        if (pendingSave != PendingSave.Notification) return
        pendingSave = PendingSave.None
        Log.d(TAG, "POST_NOTIFICATIONS result granted=$granted")
        viewModelScope.launch {
            try {
                if (shouldShowExactAlarmExplanation()) {
                    pendingSave = PendingSave.Exact
                    runCatching { preferences.setExactAlarmExplained(true) }
                        .onFailure { Log.w(TAG, "persist exact alarm explained flag failed", it) }
                    _uiState.update { it.copy(showExactAlarmDialog = true) }
                } else {
                    startSave(openExactAlarmSettings = false)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "continue save after notification permission failed", t)
                startSave(openExactAlarmSettings = false)
            }
        }
    }

    /** 精确闹钟说明对话框的选择：「去开启」保存后跳授权页；「暂不开启」/返回/点外部同样继续保存。 */
    fun onExactAlarmChoice(goToSettings: Boolean) {
        if (pendingSave != PendingSave.Exact) {
            _uiState.update { it.copy(showExactAlarmDialog = false) }
            return
        }
        pendingSave = PendingSave.None
        _uiState.update { it.copy(showExactAlarmDialog = false) }
        startSave(openExactAlarmSettings = goToSettings)
    }

    /** 精确闹钟说明的展示条件：通知已开启（或 Android <13）、精确未授权、说明标记未写过。 */
    private suspend fun shouldShowExactAlarmExplanation(): Boolean =
        permissions.isNotificationReadyForExactExplanation() &&
            !permissions.canScheduleExact() &&
            !runCatching { preferences.isExactAlarmExplained() }.getOrDefault(false)

    /**
     * 保存落库并调度。保存成功后保持 `saving = true` 防止重复点击，直到界面返回列表。
     * 保存失败（仓库校验/数据库异常）时保留输入并设置 [ReminderEditUiState.saveError]。
     */
    private fun startSave(openExactAlarmSettings: Boolean) {
        _uiState.update { it.copy(saving = true, showExactAlarmDialog = false, saveError = null) }
        viewModelScope.launch {
            try {
                val state = _uiState.value
                repository.saveReminder(
                    reminderId = reminderId,
                    name = state.name.trim(),
                    formId = state.formId,
                    times = state.times,
                    weekdays = state.weekdays,
                    enabled = state.enabled,
                )
                runCatching { scheduler.scheduleAll() }
                    .onFailure { Log.w(TAG, "reschedule after save failed", it) }
                eventsChannel.send(ReminderEditEvent.Saved(openExactAlarmSettings = openExactAlarmSettings))
            } catch (e: HealthException) {
                Log.w(TAG, "save reminder rejected", e)
                val message = e.message?.takeIf { it.isNotBlank() } ?: "保存失败，请重试"
                _uiState.update {
                    it.copy(saving = false, showExactAlarmDialog = false, saveError = message)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "save reminder failed", t)
                _uiState.update {
                    it.copy(saving = false, showExactAlarmDialog = false, saveError = "保存失败，请重试")
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 删除
    // ---------------------------------------------------------------------

    fun requestDelete() {
        val state = _uiState.value
        if (!state.isEdit || state.saving || state.deleting || state.loading || state.notFound) return
        _uiState.update { it.copy(showDeleteDialog = true) }
    }

    fun dismissDeleteDialog() {
        _uiState.update { it.copy(showDeleteDialog = false) }
    }

    fun confirmDelete() {
        val id = reminderId ?: return
        val state = _uiState.value
        if (state.deleting || state.saving) return
        _uiState.update { it.copy(showDeleteDialog = false, deleting = true, saveError = null) }
        viewModelScope.launch {
            try {
                repository.deleteReminder(id)
                // 清理该提醒已展示的通知（0..5 个时间点下标；不存在则无操作），并重排调度。
                runCatching { NotificationHelper.cancelAllForReminder(getApplication<Application>(), id) }
                    .onFailure { Log.w(TAG, "cancel reminder notifications failed", it) }
                runCatching { scheduler.scheduleAll() }
                    .onFailure { Log.w(TAG, "reschedule after delete failed", it) }
                eventsChannel.send(ReminderEditEvent.Deleted(id))
            } catch (t: Throwable) {
                Log.w(TAG, "delete reminder failed id=$id", t)
                _uiState.update { it.copy(deleting = false) }
                Toast.makeText(getApplication<Application>(), "删除失败，请重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ---------------------------------------------------------------------
    // 校验
    // ---------------------------------------------------------------------

    private data class FieldErrors(
        val name: String? = null,
        val form: String? = null,
        val times: String? = null,
        val weekdays: String? = null,
    ) {
        val hasAny: Boolean get() = name != null || form != null || times != null || weekdays != null
    }

    /**
     * 保存前校验。名称/表单/时间/星期规则与仓库一致；名称重名与关联表单存在性从仓库读取
     * 最新数据（并发删除/改名时能就地报错并阻止保存）；读取失败时退回当前 UI 已观察数据。
     */
    private suspend fun validate(): FieldErrors {
        val state = _uiState.value
        val freshReminders = runCatching { repository.getAllReminders() }.getOrNull()
        val freshForms = runCatching { repository.getAllForms() }.getOrNull()
        if (freshReminders != null) {
            _uiState.update { current ->
                current.copy(
                    otherReminderNames = freshReminders
                        .filter { it.id != reminderId }
                        .map { it.name },
                )
            }
        }
        if (freshForms != null) {
            _uiState.update { current -> current.copy(forms = freshForms, formsLoaded = true) }
        }
        val knownNames = if (freshReminders != null) {
            freshReminders.filter { it.id != reminderId }.map { it.name }
        } else {
            state.otherReminderNames
        }
        val nameError = validateReminderName(state.name, knownNames)

        val formError = when {
            state.formId == null -> null
            freshForms != null -> if (freshForms.none { it.id == state.formId }) {
                "关联表单已不存在，请重新选择"
            } else {
                null
            }
            state.formsLoaded -> if (state.forms.none { it.id == state.formId }) {
                "关联表单已不存在，请重新选择"
            } else {
                null
            }
            // 表单列表尚未读取成功时交给仓库 saveReminder 做最终校验。
            else -> null
        }

        val timesError = when {
            state.times.isEmpty() -> "至少保留一个提醒时间"
            state.times.size > MAX_REMINDER_TIMES -> "最多添加 6 个时间点"
            state.times.any { !FieldRules.isValidTimeHHmm(it) } -> "提醒时间格式应为 HH:mm"
            state.times.distinct().size != state.times.size -> "提醒时间不能重复"
            else -> null
        }

        val weekdaysError = when {
            state.weekdays.isEmpty() -> "请至少选择一天"
            state.weekdays.any { it !in 1..7 } -> "重复星期不合法"
            else -> null
        }

        return FieldErrors(
            name = nameError,
            form = formError,
            times = timesError,
            weekdays = weekdaysError,
        )
    }

    private fun validateReminderName(raw: String, existingNames: List<String>): String? {
        if (Naming.hasControlChars(raw) || raw.contains('\n') || raw.contains('\r')) {
            return "提醒名称不能包含换行或控制字符"
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "请输入提醒名称"
        if (trimmed.length > MAX_REMINDER_NAME_LENGTH) return "提醒名称最多 20 个字符"
        if (existingNames.any { it.trim().lowercase() == trimmed.lowercase() }) {
            return "已有同名提醒，请更换名称"
        }
        return null
    }

    private enum class PendingSave { None, Notification, Exact }

    companion object {
        private const val TAG = "ReminderEditViewModel"
    }
}
