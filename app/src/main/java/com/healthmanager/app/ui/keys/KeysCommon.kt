package com.healthmanager.app.ui.keys

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.healthmanager.app.data.HealthException
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.Naming
import com.healthmanager.app.domain.OptionDraft
import com.healthmanager.app.ui.components.BackIconButton
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Coral
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Soft neutral tag background used for secondary chips. */
internal val NeutralTagBg = Color(0xFFF2F6F5)

/** Darker amber text for readable tags on [com.healthmanager.app.ui.theme.AmberSoft]. */
internal val AmberText = Color(0xFF95660F)

internal val SoftCardBg = Color(0xFFF8FBFA)

/** Maximum number of options one single/multi select key may hold (repository enforced). */
internal const val MAX_OPTIONS = 200

// ---------------------------------------------------------------------------
// Record-time add mode (base single/multi select + dictionary extension projects)
// ---------------------------------------------------------------------------

internal const val ADD_MODE_SAVE = "save"
internal const val ADD_MODE_TEMP = "temp"
internal const val ADD_MODE_FORBID = "forbid"

internal data class AddModeOption(
    val value: String,
    val label: String,
    val description: String,
)

/** PRD 3.3 / 6.2: mode labels and explanations. */
internal val ADD_MODE_OPTIONS = listOf(
    AddModeOption(
        value = ADD_MODE_SAVE,
        label = "保存到表单",
        description = "新增后立即写入项目配置，其他记录也可使用；取消本次记录不会撤销新增。",
    ),
    AddModeOption(
        value = ADD_MODE_TEMP,
        label = "仅本次",
        description = "只保存在当前记录中，不写入项目配置；详情与编辑会标注『仅本次』。",
    ),
    AddModeOption(
        value = ADD_MODE_FORBID,
        label = "不允许",
        description = "记录时不能新增；请先在项目编辑中维护。",
    ),
)

internal fun addModeLabel(mode: String?): String =
    ADD_MODE_OPTIONS.firstOrNull { it.value == mode }?.label ?: "保存到表单"

/** Coerces missing/unknown values to the default 「保存到表单」. */
internal fun normalizeAddMode(mode: String?): String =
    mode?.takeIf { it in ExtensionLimits.ADD_MODES } ?: ADD_MODE_SAVE

/**
 * Carries one-shot snackbar notices from [KeyEditScreen] / [ExtensionProjectEditScreen]
 * back to [KeyListScreen] (e.g. 「已保存项目」/「已删除项目」/「已添加项目」). The edit
 * screen pops immediately after a successful save/delete, so the snackbar is shown by the
 * list screen once it is visible again.
 */
internal object KeyChangeNotices {
    private val _messages = MutableStateFlow<String?>(null)
    val messages: StateFlow<String?> = _messages.asStateFlow()

    fun post(message: String) {
        _messages.value = message
    }

    fun consume() {
        _messages.value = null
    }
}

/** Turns a repository exception into a user-facing message; HealthException text is shown verbatim. */
internal fun messageFor(error: Throwable, fallback: String): String =
    if (error is HealthException) error.message?.takeIf { it.isNotBlank() } ?: fallback else fallback

/** 1–20 chars, unique inside the key (disabled options included, case-insensitive), no control chars. */
internal fun validateOptionLabel(raw: String, others: List<OptionDraft>): String? {
    val label = raw.trim()
    if (label.isEmpty()) return "请输入选项名称"
    if (label.length > 20) return "选项名称最多 20 个字符"
    if (raw.contains('\n') || raw.contains('\r') || Naming.hasControlChars(raw)) {
        return "选项名称不能包含换行或控制字符"
    }
    if (others.any { it.label.trim().lowercase() == label.lowercase() }) return "已有同名选项"
    return null
}

/** 1–20 chars, unique within the form (base, drug and extension projects), no control chars. */
internal fun validateProjectName(raw: String, others: List<String>): String? {
    if (Naming.hasControlChars(raw) || raw.contains('\n') || raw.contains('\r')) {
        return "项目名称不能包含换行或控制字符"
    }
    val name = raw.trim()
    if (name.isEmpty()) return "请输入项目名称"
    if (name.length > 20) return "项目名称最多 20 个字符"
    if (others.any { it.trim().equals(name, ignoreCase = true) }) return "已有同名项目"
    return null
}

internal fun validateProjectHint(raw: String): String? {
    if (raw.length > 40) return "填写提示最多 40 个字符"
    if (raw.contains('\n') || raw.contains('\r') || Naming.hasControlChars(raw)) {
        return "填写提示不能包含换行或控制字符"
    }
    return null
}

internal fun validateProjectUnit(raw: String): String? {
    if (raw.contains('\n') || raw.contains('\r') || Naming.hasControlChars(raw)) {
        return "单位不能包含换行或控制字符"
    }
    if (raw.trim().length > 16) return "单位最多 16 个字符"
    return null
}

/** Prefixes/removes a leading minus sign for the signed number range fields. */
internal fun toggleSign(text: String): String =
    if (text.startsWith("-")) text.substring(1) else "-$text"

/** Short description shown on the type picker cards. */
internal fun keyTypeDescription(type: String): String = when (type) {
    KeyTypes.NUMBER -> "数值、单位与范围"
    KeyTypes.TEXT -> "单行或多行文字"
    KeyTypes.DATETIME -> "日期与时间选择"
    KeyTypes.SINGLE_SELECT -> "从选项中选择一项"
    KeyTypes.MULTI_SELECT -> "从选项中选多项"
    KeyTypes.DRUG_ITEMS -> "从药品字典选药并填数量"
    KeyTypes.EXTENSION -> "按行填写多个字段"
    else -> ""
}

/** Label with a coral required asterisk, e.g. 「项目名称 *」. */
internal fun requiredLabel(text: String) = buildAnnotatedString {
    append(text)
    withStyle(SpanStyle(color = Coral)) { append(" *") }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KeysTopBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = { Text(title, style = MaterialTheme.typography.titleLarge, color = MainText) },
        navigationIcon = { BackIconButton(onBack = onBack) },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = PageBg,
            scrolledContainerColor = PageBg,
            titleContentColor = MainText,
            navigationIconContentColor = MainText,
            actionIconContentColor = MainText,
        ),
    )
}

@Composable
internal fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardBg),
        border = androidx.compose.foundation.BorderStroke(1.dp, DividerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
        ) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MainText)
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}

@Composable
internal fun InfoBanner(
    text: String,
    modifier: Modifier = Modifier,
    background: Color = PrimarySoft,
    contentColor: Color = PrimaryDark,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(text = text, style = MaterialTheme.typography.bodySmall, color = contentColor)
    }
}

@Composable
internal fun Tag(text: String, contentColor: Color, background: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(background)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            maxLines = 1,
        )
    }
}

@Composable
internal fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MainText else SecondaryText,
            )
            Spacer(Modifier.height(2.dp))
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = SecondaryText)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

/**
 * Three-way 「记录时新增选项 / 记录时新增条目」 selector shared by the base project editor
 * and the dictionary extension project editor. The whole row is selectable (radio role).
 */
@Composable
internal fun AddModeSection(
    noun: String,
    mode: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    SectionCard(title = "记录时新增$noun") {
        Text(
            text = "记录时可新增${noun}，并选择新增后的归属；修改设置不追溯已有记录。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        Spacer(Modifier.height(4.dp))
        ADD_MODE_OPTIONS.forEachIndexed { index, option ->
            val selected = mode == option.value
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .selectable(
                        selected = selected,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { onSelect(option.value) },
                    )
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected, onClick = null, enabled = enabled)
                Spacer(Modifier.width(4.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (enabled) MainText else SecondaryText,
                    )
                    Text(
                        text = option.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryText,
                    )
                }
            }
            if (index != ADD_MODE_OPTIONS.lastIndex) {
                HorizontalDivider(color = DividerColor)
            }
        }
    }
}

/** Pending option add/edit dialog state (local to [KeyEditScreen]). */
internal data class OptionEditorState(
    val optionId: String? = null,
    val label: String = "",
    val error: String? = null,
)
