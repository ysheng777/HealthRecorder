package com.healthmanager.app.ui.keys

import android.app.Application
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.domain.ExtensionLogic
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.ui.components.EmptyState
import com.healthmanager.app.ui.components.OnResume
import com.healthmanager.app.ui.types.ExtensionUiNotices
import com.healthmanager.app.ui.theme.AmberSoft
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

// ---------------------------------------------------------------------------
// Public entry point
// ---------------------------------------------------------------------------

/**
 * 「管理项目」列表页。
 *
 * @param onAddProject invoked when the user taps 「添加项目」; the caller opens the project type picker.
 * @param onEditKey invoked when a project card is tapped; the caller opens the matching edit page
 *   (extension project editor for extension projects, [KeyEditScreen] for base / drug-detail projects).
 */
@Composable
fun KeyListScreen(
    formId: String,
    onBack: () -> Unit,
    onAddProject: () -> Unit,
    onEditKey: (keyId: String, type: String) -> Unit,
) {
    val viewModelKey = rememberSaveable(formId) { "key_list_${UUID.randomUUID()}" }
    val vm: KeyListViewModel = viewModel(
        key = viewModelKey,
        factory = viewModelFactory {
            initializer { KeyListViewModel(HealthApp.instance, formId) }
        },
    )
    val state by vm.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    // Returning to 「管理项目」 means the type picker (if any) was left behind; drop any
    // pending auto-selection so it does not leak into a later add-project visit.
    OnResume { ExtensionUiNotices.clearPendingSelect() }

    // Operation errors (e.g. moving a key failed).
    LaunchedEffect(Unit) {
        vm.messages.collect { message -> snackbarHostState.showSnackbar(message) }
    }
    // Notices posted by the edit screen before it pops (saved / deleted). They are only
    // consumed while this screen is RESUMED, so a notice posted while the edit screen is
    // still on top is shown once the list becomes visible again.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            KeyChangeNotices.messages.filterNotNull().collect { message ->
                snackbarHostState.showSnackbar(message)
                KeyChangeNotices.consume()
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = PageBg,
        topBar = { KeysTopBar(title = "管理项目", onBack = onBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (!state.loading && !state.formMissing) {
                KeyListBottomBar(hasDrugKey = state.hasDrugKey, onAddProject = onAddProject)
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
                    CircularProgressIndicator(color = Primary)
                }
            }

            state.formMissing -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    EmptyState(
                        title = "表单不存在或已删除",
                        message = "无法管理该表单的项目，请返回重试。",
                        buttonText = "返回",
                        onButton = onBack,
                    )
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "header") { KeyListHeader(state) }
                    if (state.keys.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                title = "还没有项目",
                                message = "项目决定每条记录要填写什么",
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else {
                        itemsIndexed(
                            items = state.keys,
                            key = { _, key -> key.id },
                        ) { index, key ->
                            KeyCard(
                                key = key,
                                index = index,
                                lastIndex = state.keys.lastIndex,
                                options = state.optionsByKey[key.id].orEmpty(),
                                drugCount = state.drugCount,
                                comboCount = state.comboCount,
                                extensionItems = state.itemsByKey[key.id].orEmpty(),
                                isTimeKey = key.id == state.timeKeyId,
                                moving = state.movingKeyId != null,
                                onEdit = { onEditKey(key.id, key.type) },
                                onMoveUp = { vm.moveKey(key.id, up = true) },
                                onMoveDown = { vm.moveKey(key.id, up = false) },
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// ViewModel + state
// ---------------------------------------------------------------------------

data class KeyListUiState(
    val loading: Boolean = true,
    val formMissing: Boolean = false,
    val formName: String = "",
    val timeKeyId: String? = null,
    val keys: List<KeyEntity> = emptyList(),
    val optionsByKey: Map<String, List<OptionEntity>> = emptyMap(),
    val itemsByKey: Map<String, List<ProjectItemEntity>> = emptyMap(),
    val drugCount: Int = 0,
    val comboCount: Int = 0,
    val recordCount: Int = 0,
    val movingKeyId: String? = null,
) {
    val hasDrugKey: Boolean get() = keys.any { it.type == KeyTypes.DRUG_ITEMS }
}

private data class KeyListBase(
    val formName: String,
    val formExists: Boolean,
    val timeKeyId: String?,
    val keys: List<KeyEntity>,
    val optionsByKey: Map<String, List<OptionEntity>>,
    val drugCount: Int,
    val comboCount: Int,
)

class KeyListViewModel(
    application: Application,
    private val formId: String,
) : AndroidViewModel(application) {

    private val repository = HealthApp.instance.repository
    private val movingKeyId = MutableStateFlow<String?>(null)

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private val baseFlow = combine(
        repository.form(formId),
        repository.keys(formId),
        repository.options(formId),
        repository.drugs(formId),
        repository.combos(formId),
    ) { form, keys, options, drugs, combos ->
        KeyListBase(
            formName = form?.name.orEmpty(),
            formExists = form != null,
            timeKeyId = form?.timeKeyId,
            keys = keys.sortedWith(compareBy<KeyEntity> { it.position }.thenBy { it.createdAt }),
            optionsByKey = options.groupBy { it.keyId }
                .mapValues { (_, list) -> list.sortedBy { it.position } },
            drugCount = drugs.size,
            comboCount = combos.size,
        )
    }

    val uiState: StateFlow<KeyListUiState> = combine(
        baseFlow,
        repository.projectItems(formId),
        repository.records(formId),
        movingKeyId,
    ) { base, projectItems, records, moving ->
        KeyListUiState(
            loading = false,
            formMissing = !base.formExists,
            formName = base.formName,
            timeKeyId = base.timeKeyId,
            keys = base.keys,
            optionsByKey = base.optionsByKey,
            itemsByKey = projectItems.groupBy { it.projectId }
                .mapValues { (_, list) -> list.sortedBy { it.position } },
            drugCount = base.drugCount,
            comboCount = base.comboCount,
            recordCount = records.size,
            movingKeyId = moving,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = KeyListUiState(),
    )

    /** Moves a key up/down; repository swaps positions and the list re-sorts from Room. */
    fun moveKey(keyId: String, up: Boolean) {
        if (movingKeyId.value != null) return
        movingKeyId.value = keyId
        viewModelScope.launch {
            try {
                repository.moveKey(keyId, up)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.trySend(messageFor(e, "调整顺序失败，请重试"))
            } finally {
                movingKeyId.value = null
            }
        }
    }
}

// ---------------------------------------------------------------------------
// UI pieces
// ---------------------------------------------------------------------------

@Composable
private fun KeyListHeader(state: KeyListUiState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp),
    ) {
        Text(
            text = state.formName,
            style = MaterialTheme.typography.headlineSmall,
            color = MainText,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "共 ${state.keys.size} 个项目 · 共 ${state.recordCount} 条记录",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "点击项目可编辑；使用右侧上移/下移调整项目顺序。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyCard(
    key: KeyEntity,
    index: Int,
    lastIndex: Int,
    options: List<OptionEntity>,
    drugCount: Int,
    comboCount: Int,
    extensionItems: List<ProjectItemEntity>,
    isTimeKey: Boolean,
    moving: Boolean,
    onEdit: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val summary = keySummary(key, options, drugCount, comboCount, extensionItems)
    val hint = key.hint?.trim()?.takeIf { it.isNotEmpty() }
    val unit = key.unit?.trim()?.takeIf { it.isNotEmpty() }
    val extensionSnapshot = if (key.type == KeyTypes.EXTENSION) ExtensionLogic.snapshotOf(key) else null
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardBg),
        border = BorderStroke(1.dp, DividerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = key.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MainText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (key.type == KeyTypes.EXTENSION) {
                        Tag(
                            text = if (extensionSnapshot != null) {
                                "${extensionSnapshot.typeName} · v${extensionSnapshot.typeVersion}"
                            } else {
                                "扩展项目"
                            },
                            contentColor = PrimaryDark,
                            background = PrimarySoft,
                        )
                    } else {
                        Tag(KeyTypes.label(key.type), PrimaryDark, PrimarySoft)
                    }
                    if (key.required) Tag("必填", Danger, DangerSoft)
                    if (isTimeKey) Tag("记录时间", AmberText, AmberSoft)
                    if (unit != null) Tag("单位 $unit", SecondaryText, NeutralTagBg)
                }
                if (summary != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryText,
                    )
                }
                if (hint != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "提示：$hint",
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(2.dp))
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                MoveButton(
                    icon = Icons.Filled.KeyboardArrowUp,
                    label = "上移",
                    enabled = index > 0 && !moving,
                    onClick = onMoveUp,
                )
                MoveButton(
                    icon = Icons.Filled.KeyboardArrowDown,
                    label = "下移",
                    enabled = index < lastIndex && !moving,
                    onClick = onMoveDown,
                )
            }
        }
    }
}

@Composable
private fun MoveButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
        modifier = Modifier.widthIn(min = 68.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(1.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

private fun keySummary(
    key: KeyEntity,
    options: List<OptionEntity>,
    drugCount: Int,
    comboCount: Int,
    extensionItems: List<ProjectItemEntity>,
): String? = when (key.type) {
    KeyTypes.NUMBER -> {
        val min = key.minValue
        val max = key.maxValue
        when {
            min == null && max == null -> "范围：使用全局范围"
            min != null && max != null ->
                "范围：${FieldRules.formatNumber(min)} – ${FieldRules.formatNumber(max)}"

            min != null -> "范围：不小于 ${FieldRules.formatNumber(min)}"
            else -> "范围：不大于 ${FieldRules.formatNumber(max ?: 0.0)}"
        }
    }

    KeyTypes.TEXT -> if (key.multiline) "多行文本" else "单行文本"
    KeyTypes.SINGLE_SELECT, KeyTypes.MULTI_SELECT -> {
        val disabledCount = options.count { it.disabled }
        if (disabledCount > 0) {
            "选项 ${options.size} 个 · 已停用 $disabledCount 个"
        } else {
            "选项 ${options.size} 个"
        }
    }

    KeyTypes.DRUG_ITEMS -> "药品 $drugCount 种 · 快捷组合 $comboCount 个"
    KeyTypes.EXTENSION -> {
        val snapshot = ExtensionLogic.snapshotOf(key)
        if (snapshot == null) {
            "扩展项目配置异常"
        } else {
            val disabledCount = extensionItems.count { it.disabled }
            buildList {
                add("扩展项目")
                add("条目 ${extensionItems.size} 个")
                if (disabledCount > 0) add("已停用 $disabledCount 个")
                add("字段 ${snapshot.fields.size} 个")
                add(if (snapshot.variableRows) "数量可变" else "数量固定")
            }.joinToString(" · ")
        }
    }
    else -> null
}

@Composable
private fun KeyListBottomBar(hasDrugKey: Boolean, onAddProject: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = CardBg,
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            if (hasDrugKey) {
                Text(
                    text = "每个表单最多一个药品明细项目；仍可添加其他类型的项目。",
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            Button(
                onClick = onAddProject,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("添加项目", style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}
