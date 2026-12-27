package com.healthmanager.app.ui.record

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.healthmanager.app.ui.theme.Amber
import com.healthmanager.app.ui.theme.AmberSoft
import com.healthmanager.app.ui.theme.Danger
import com.healthmanager.app.ui.theme.DangerSoft
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText

/** Record-page status tags shared by edit pickers and the detail page (PRD 8.6). */
enum class RecordBadge(val label: String) {
    DISABLED("已停用"),
    TEMP("仅本次"),
    MISSING("已不存在"),
}

@Composable
fun RecordTagPill(
    text: String,
    color: Color,
    background: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(background)
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

/** Colored status tag that never relies on color alone. */
@Composable
fun RecordBadgeTag(badge: RecordBadge, modifier: Modifier = Modifier) {
    val (color, background) = when (badge) {
        RecordBadge.DISABLED -> Amber to AmberSoft
        RecordBadge.TEMP -> Primary to PrimarySoft
        RecordBadge.MISSING -> Danger to DangerSoft
    }
    RecordTagPill(badge.label, color, background, modifier)
}

@Composable
fun PickerSectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = SecondaryText,
        modifier = modifier.padding(top = 2.dp, bottom = 2.dp),
    )
}

@Composable
fun PickerSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text(placeholder, color = SecondaryText) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = SecondaryText) },
        shape = RoundedCornerShape(11.dp),
    )
}

/**
 * One selectable row inside a record picker. For single-select rows the radio applies immediately;
 * for multi-select rows the checkbox/row toggles the picker's draft selection.
 */
@Composable
fun PickerChoiceRow(
    label: String,
    selected: Boolean,
    multi: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badge: RecordBadge? = null,
    note: String? = null,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) PrimarySoft else Color.Transparent,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (multi) {
                Checkbox(
                    checked = selected,
                    enabled = enabled,
                    onCheckedChange = { if (enabled) onClick() },
                )
            } else {
                RadioButton(selected = selected, onClick = onClick, enabled = enabled)
            }
            Column(Modifier.weight(1f).padding(start = 2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (enabled) MainText else SecondaryText,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (badge != null) {
                        Spacer(Modifier.width(6.dp))
                        RecordBadgeTag(badge)
                    }
                }
                if (note != null) {
                    Text(note, style = MaterialTheme.typography.labelSmall, color = SecondaryText)
                }
            }
        }
    }
}

@Composable
fun PickerEmptyHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = SecondaryText,
        modifier = modifier.padding(vertical = 4.dp),
    )
}

@Composable
fun PickerModeHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = SecondaryText,
        modifier = modifier.fillMaxWidth().padding(top = 2.dp),
    )
}

/** Inline "add" panel used by option and dictionary-item pickers. */
@Composable
fun PickerAddPanel(
    title: String,
    hint: String,
    nameLabel: String,
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
    submitting: Boolean,
    submitText: String,
    onBack: () -> Unit,
    onSubmit: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MainText)
        Text(hint, style = MaterialTheme.typography.bodySmall, color = SecondaryText)
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(nameLabel) },
            singleLine = true,
            enabled = !submitting,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(11.dp),
        )
        error?.let { Text(it, color = Danger, style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onBack, enabled = !submitting, modifier = Modifier.weight(1f)) {
                Text("返回列表")
            }
            Button(onClick = onSubmit, enabled = !submitting, modifier = Modifier.weight(1f)) {
                Text(if (submitting) "保存中…" else submitText)
            }
        }
    }
}
