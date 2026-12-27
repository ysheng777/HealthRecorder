package com.healthmanager.app.ui.types

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.ui.keys.AmberText
import com.healthmanager.app.ui.keys.SoftCardBg
import com.healthmanager.app.ui.keys.Tag
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Danger
import com.healthmanager.app.ui.theme.DangerSoft
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One-shot UI notices shared by type library / designer / type picker.
 *
 * - [typeMessages]: consumed by [TypeLibraryScreen] once it is RESUMED again (e.g. after the
 *   designer saved a type and popped back).
 * - [pendingSelectTypeId]: set after creating a type from the add-project picker and consumed
 *   by [ProjectTypePickerScreen] on resume so the newly created type is selected if the user
 *   backs out of the extension project page.
 */
internal object ExtensionUiNotices {
    private val _typeMessages = MutableStateFlow<String?>(null)
    val typeMessages: StateFlow<String?> = _typeMessages.asStateFlow()

    fun postTypeMessage(message: String) {
        _typeMessages.value = message
    }

    fun consumeTypeMessage() {
        _typeMessages.value = null
    }

    private val _pendingSelectTypeId = MutableStateFlow<String?>(null)
    val pendingSelectTypeId: StateFlow<String?> = _pendingSelectTypeId.asStateFlow()

    fun requestSelectType(typeId: String) {
        _pendingSelectTypeId.value = typeId
    }

    fun consumePendingSelect(): String? {
        val current = _pendingSelectTypeId.value
        if (current != null) _pendingSelectTypeId.value = null
        return current
    }

    fun clearPendingSelect() {
        _pendingSelectTypeId.value = null
    }
}

/** Read-only field preview used by the type picker detail, snapshot section and summary. */
@Composable
internal fun ExtensionFieldPreview(
    fields: List<ExtensionField>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        fields.forEachIndexed { index, field ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(SoftCardBg)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${index + 1}. ${field.label}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MainText,
                        modifier = Modifier.weight(1f),
                    )
                    if (field.required) {
                        Tag("必填", Danger, DangerSoft)
                        Spacer(Modifier.width(4.dp))
                    }
                    Tag(ExtensionKinds.label(field.kind), PrimaryDark, PrimarySoft)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = fieldSummary(field),
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                )
                if (field.kind in ExtensionKinds.SELECTS) {
                    val labels = fieldOptionLabels(field)
                    if (labels.isNotEmpty()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "选项：$labels",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                        )
                    }
                }
            }
        }
    }
}

/** Selectable card for base types / built-in drug detail on the add-project type picker. */
@Composable
internal fun ProjectTypeChoiceCard(
    title: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badge: String? = null,
    note: String? = null,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (enabled) CardBg else SoftCardBg)
            .border(1.dp, DividerColor, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (enabled) MainText else SecondaryText.copy(alpha = 0.7f),
                modifier = Modifier.weight(1f),
            )
            if (badge != null) {
                Spacer(Modifier.width(6.dp))
                Tag(badge, AmberText, androidx.compose.ui.graphics.Color(0xFFFFF7E8))
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = note ?: description,
            style = MaterialTheme.typography.bodySmall,
            color = if (note != null) Danger.copy(alpha = 0.85f) else SecondaryText,
        )
    }
}

/**
 * Selectable row for a user extension type in the type picker: shows name, version, field
 * count, quantity mode and dictionary flag; selected state adds a check icon.
 */
@Composable
internal fun ExtensionTypeChoiceRow(
    name: String,
    version: Int,
    fieldCount: Int,
    variableRows: Boolean,
    hasDictionary: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    val background = if (selected) PrimarySoft else CardBg
    val borderColor = if (selected) Primary else DividerColor
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) PrimaryDark else MainText,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            Tag("v$version", PrimaryDark, PrimarySoft)
            if (selected) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "已选择",
                    tint = Primary,
                    modifier = Modifier.width(18.dp).height(18.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = buildString {
                append("字段 $fieldCount 个")
                append(" · ")
                append(if (variableRows) "数量可变" else "数量固定")
                append(" · ")
                append(if (hasDictionary) "含字典" else "无字典")
            },
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
    }
}
