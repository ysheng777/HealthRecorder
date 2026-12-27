package com.healthmanager.app.ui.components

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DirectionsRun
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.ui.theme.Danger
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

fun formIconVector(icon: String): ImageVector = when (icon) {
    "heart" -> Icons.Filled.Favorite
    "pill" -> Icons.Filled.Medication
    "drop" -> Icons.Filled.WaterDrop
    "thermo" -> Icons.Filled.Thermostat
    "activity" -> Icons.Filled.DirectionsRun
    else -> Icons.Filled.Description
}

@Composable
fun FormIconBadge(icon: String, modifier: Modifier = Modifier, size: Int = 40) {
    Box(
        modifier = modifier
            .size(size.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(PrimarySoft),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = formIconVector(icon),
            contentDescription = null,
            tint = Primary,
            modifier = Modifier.size((size * 0.55f).dp),
        )
    }
}

@Composable
fun EmptyState(
    title: String,
    message: String,
    buttonText: String? = null,
    onButton: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MainText, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = SecondaryText, textAlign = TextAlign.Center)
        if (buttonText != null && onButton != null) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onButton) { Text(buttonText) }
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmText: String = "确定",
    dismissText: String = "取消",
    danger: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = { Text(message, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = if (danger) Danger else Primary,
                ),
            ) { Text(confirmText, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismissText) } },
    )
}

@Composable
fun SimpleDropdown(
    label: String,
    selectedText: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = modifier) {
        if (label.isNotBlank()) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = SecondaryText)
            Spacer(Modifier.height(4.dp))
        }
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                enabled = enabled,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    selectedText,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Start,
                    color = if (enabled) MainText else SecondaryText,
                )
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (value, text) ->
                    DropdownMenuItem(
                        text = { Text(text) },
                        onClick = {
                            expanded = false
                            onSelect(value)
                        },
                    )
                }
            }
        }
    }
}

fun showDateTimePicker(context: Context, initialIso: String?, onPicked: (String?) -> Unit) {
    val initial = TimeUtils.localDateTimeFromIso(initialIso)
    val now = java.time.LocalDateTime.now()
    val date = initial?.toLocalDate() ?: now.toLocalDate()
    val time = initial?.toLocalTime() ?: now.toLocalTime()
    DatePickerDialog(
        context,
        { _, year, month, day ->
            TimePickerDialog(
                context,
                { _, hour, minute ->
                    val pickedTime = LocalTime.of(hour, minute)
                    onPicked(TimeUtils.formatLocalDateTime(java.time.LocalDate.of(year, month + 1, day), pickedTime))
                },
                time.hour,
                time.minute,
                true,
            ).show()
        },
        date.year,
        date.monthValue - 1,
        date.dayOfMonth,
    ).show()
}

fun showDatePicker(context: Context, initialMillis: Long?, onPicked: (Long) -> Unit) {
    val zdt = (initialMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()) })
        ?: java.time.ZonedDateTime.now()
    DatePickerDialog(
        context,
        { _, year, month, day ->
            val date = java.time.LocalDate.of(year, month + 1, day)
            onPicked(TimeUtils.startOfDayMs(date))
        },
        zdt.year,
        zdt.monthValue - 1,
        zdt.dayOfMonth,
    ).show()
}

fun showTimePicker(context: Context, initialHHmm: String?, onPicked: (String) -> Unit) {
    val parsed = initialHHmm?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: LocalTime.of(8, 0)
    TimePickerDialog(
        context,
        { _, hour, minute ->
            onPicked("%02d:%02d".format(hour, minute))
        },
        parsed.hour,
        parsed.minute,
        true,
    ).show()
}

@Composable
fun ScreenHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = SecondaryText,
        modifier = modifier.padding(horizontal = 2.dp, vertical = 4.dp),
    )
}

@Composable
fun BackIconButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(
            imageVector = androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "返回",
            tint = MainText,
        )
    }
}

@Composable
fun OnResume(onResume: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) onResume()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}
