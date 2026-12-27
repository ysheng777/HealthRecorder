package com.healthmanager.app.ui.drugs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.healthmanager.app.data.db.DrugEntity

/**
 * "药品字典" section: description, count badge, drug rows (name / unit / default
 * quantity / disable-restore) and the "添加药品" action. There is intentionally
 * no delete affordance: drugs can only be disabled and restored.
 */
@Composable
internal fun DrugDictionarySection(
    drugs: List<DrugEntity>,
    onAdd: () -> Unit,
    onEdit: (DrugEntity) -> Unit,
    onDisableRequest: (DrugEntity) -> Unit,
    onRestore: (DrugEntity) -> Unit,
) {
    val atLimit = drugs.size >= MAX_DRUGS
    Column(modifier = Modifier.fillMaxWidth()) {
        SectionHeader(title = "药品字典", countText = "${drugs.size} 种")
        Spacer(Modifier.height(8.dp))
        AppCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                DescriptionText(text = "填写记录时直接引用药品名称与单位；默认数量选填，可修改")
                if (drugs.isEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    EmptyHint(
                        icon = Icons.Outlined.Medication,
                        title = "还没有药品",
                        message = "点击下方「添加药品」添加第一种药。添加后，填写记录时可直接引用药品名称、单位与默认数量。",
                    )
                } else {
                    Spacer(Modifier.height(2.dp))
                    drugs.forEachIndexed { index, drug ->
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        DrugRow(
                            drug = drug,
                            onEdit = { onEdit(drug) },
                            onDisableRequest = { onDisableRequest(drug) },
                            onRestore = { onRestore(drug) },
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                Spacer(Modifier.height(2.dp))
                TextButton(
                    onClick = onAdd,
                    enabled = !atLimit,
                    colors = primaryTextButtonColors(),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(text = "添加药品", style = MaterialTheme.typography.labelLarge)
                }
                if (atLimit) {
                    HelperText(
                        text = "每个表单最多添加 $MAX_DRUGS 种药品，已达上限",
                        color = AmberText,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DrugRow(
    drug: DrugEntity,
    onEdit: () -> Unit,
    onDisableRequest: () -> Unit,
    onRestore: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "编辑药品") { onEdit() }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = drug.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (drug.disabled) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (drug.disabled) {
                    Spacer(Modifier.width(6.dp))
                    StatusTag(text = "已停用")
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                UnitPill(unit = drug.unit)
                DefaultQtyPill(defaultQuantity = drug.defaultQuantity)
            }
        }
        Spacer(Modifier.width(4.dp))
        if (drug.disabled) {
            TextButton(
                onClick = onRestore,
                colors = primaryTextButtonColors(),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = "恢复", style = MaterialTheme.typography.labelLarge)
            }
        } else {
            TextButton(
                onClick = onDisableRequest,
                colors = primaryTextButtonColors(),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = "停用",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * "快捷组合" section: description, count badge, combo rows (name / composition /
 * edit-delete), "新建组合" and the explanatory note.
 *
 * [enabledDrugCount] drives whether a new combo can be created at all: a brand
 * new combo can only contain enabled drugs.
 */
@Composable
internal fun QuickComboSection(
    combos: List<ComboUi>,
    enabledDrugCount: Int,
    onAdd: () -> Unit,
    onEdit: (ComboUi) -> Unit,
    onDelete: (ComboUi) -> Unit,
) {
    val atLimit = combos.size >= MAX_COMBOS
    val hasEnabledDrugs = enabledDrugCount > 0
    val canAdd = !atLimit && hasEnabledDrugs
    Column(modifier = Modifier.fillMaxWidth()) {
        SectionHeader(title = "快捷组合", countText = "${combos.size} 个")
        Spacer(Modifier.height(8.dp))
        AppCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                DescriptionText(text = "常用多种药与用量存为组合，填写记录时快速带入")
                if (combos.isEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    EmptyHint(
                        icon = Icons.Outlined.Layers,
                        title = "还没有快捷组合",
                        message = if (hasEnabledDrugs) {
                    "点击下方「新建组合」，把常用药品与用量保存起来；填写记录时可快速带入多行，数量仍可修改。"
                        } else {
                            "请先添加或恢复药品，再把常用药品与用量保存为组合。"
                        },
                    )
                } else {
                    Spacer(Modifier.height(2.dp))
                    combos.forEachIndexed { index, combo ->
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        ComboRow(
                            combo = combo,
                            onEdit = { onEdit(combo) },
                            onDelete = { onDelete(combo) },
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                Spacer(Modifier.height(2.dp))
                TextButton(
                    onClick = onAdd,
                    enabled = canAdd,
                    colors = primaryTextButtonColors(),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(text = "新建组合", style = MaterialTheme.typography.labelLarge)
                }
                when {
                    atLimit -> HelperText(
                        text = "每个表单最多 $MAX_COMBOS 个快捷组合，已达上限",
                        color = AmberText,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                    !hasEnabledDrugs -> HelperText(
                        text = "没有可用的药品，请先添加或恢复药品后再新建组合",
                        color = AmberText,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                InfoBox(
                text = "记录页直接引用药品字典；点「使用组合」可快速带入多行，数量仍可修改；" +
                        "组合只是录入辅助，不写入记录；删除组合不影响已保存记录。",
                )
            }
        }
    }
}

@Composable
private fun ComboRow(
    combo: ComboUi,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "编辑快捷组合") { onEdit() }
            .padding(vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = combo.name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onEdit,
                colors = primaryTextButtonColors(),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = "编辑", style = MaterialTheme.typography.labelLarge)
            }
            TextButton(
                onClick = onDelete,
                colors = dangerTextButtonColors(),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = "删除", style = MaterialTheme.typography.labelLarge)
            }
        }
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (combo.hasDisabledDrug) {
                StatusTag(text = "含已停用药品")
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = combo.compositionText.ifEmpty { "暂无药品" },
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
