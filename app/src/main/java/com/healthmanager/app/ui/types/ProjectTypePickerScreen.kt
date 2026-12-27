package com.healthmanager.app.ui.types

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.domain.ExtensionTypeDefinition
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.ui.components.EmptyState
import com.healthmanager.app.ui.components.OnResume
import com.healthmanager.app.ui.keys.InfoBanner
import com.healthmanager.app.ui.keys.KeysTopBar
import com.healthmanager.app.ui.keys.SectionCard
import com.healthmanager.app.ui.keys.SoftCardBg
import com.healthmanager.app.ui.keys.Tag
import com.healthmanager.app.ui.keys.AmberText
import com.healthmanager.app.ui.keys.keyTypeDescription
import com.healthmanager.app.ui.theme.AmberSoft
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Danger
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

// ---------------------------------------------------------------------------
// State + ViewModel
// ---------------------------------------------------------------------------

data class ProjectTypePickerUiState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val formName: String = "",
    val types: List<ExtensionTypeDefinition> = emptyList(),
    val selectedTypeId: String? = null,
    val hasDrugProject: Boolean = false,
    val atTypeLimit: Boolean = false,
) {
    val selectedType: ExtensionTypeDefinition?
        get() = types.firstOrNull { it.id == selectedTypeId }
}

private data class RawPicker(
    val form: FormEntity?,
    val keys: List<KeyEntity>,
    val types: List<ExtensionTypeDefinition>,
    val selectedId: String?,
)

class ProjectTypePickerViewModel(
    application: Application,
    private val formId: String,
) : AndroidViewModel(application) {

    private val repository = HealthApp.instance.repository

    private val selectedId = MutableStateFlow<String?>(null)
    private var deferredPendingId: String? = null

    private val _uiState = MutableStateFlow(ProjectTypePickerUiState())
    val uiState: StateFlow<ProjectTypePickerUiState> = _uiState.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    init {
        viewModelScope.launch {
            combine(
                repository.form(formId),
                repository.keys(formId),
                repository.extensionTypes(),
                selectedId,
            ) { form, keys, types, selected ->
                RawPicker(form, keys, types.map { it.toDefinition() }, selected)
            }.collect { raw ->
                val validSelected = raw.selectedId?.takeIf { id -> raw.types.any { it.id == id } }
                var effectiveSelected = validSelected
                if (raw.selectedId != null && validSelected == null) {
                    _messages.trySend("所选扩展类型已被删除，请重新选择")
                    selectedId.value = null
                }
                val pending = deferredPendingId
                if (pending != null && raw.types.any { it.id == pending }) {
                    deferredPendingId = null
                    selectedId.value = pending
                    effectiveSelected = pending
                }
                _uiState.value = ProjectTypePickerUiState(
                    loading = false,
                    loadError = if (raw.form == null) "表单不存在或已删除" else null,
                    formName = raw.form?.name.orEmpty(),
                    types = raw.types,
                    selectedTypeId = effectiveSelected,
                    hasDrugProject = raw.keys.any { it.type == KeyTypes.DRUG_ITEMS },
                    atTypeLimit = raw.types.size >= ExtensionLimits.MAX_TYPES,
                )
            }
        }
    }

    fun selectType(typeId: String) {
        deferredPendingId = null
        selectedId.value = typeId
    }

    /**
     * Called on resume: applies a newly created type selection (from the designer), or
     * validates a previously deferred pending selection against refreshed types.
     */
    fun onResume() {
        val pendingCurrent = deferredPendingId
        if (pendingCurrent != null) {
            deferredPendingId = null
            if (_uiState.value.types.any { it.id == pendingCurrent }) {
                selectedId.value = pendingCurrent
            } else {
                _messages.trySend("所选扩展类型已被删除，请重新选择")
            }
        }
        val pending = ExtensionUiNotices.consumePendingSelect() ?: return
        if (_uiState.value.types.any { it.id == pending }) {
            selectedId.value = pending
        } else {
            deferredPendingId = pending
        }
    }
}

// ---------------------------------------------------------------------------
// Screen
// ---------------------------------------------------------------------------

/**
 * 「添加项目」类型选择页（PRD 5.1.1）。
 *
 * - Basic types / built-in drug detail → [onPickBasic] (opens the base project editor
 *   with the type preselected).
 * - User extension type → selected inline with snapshot/upgrade explanation, then
 *   「添加项目」 opens the extension project add page ([onAddExtension]).
 * - 「新建扩展类型」 opens the designer with `formId`; 「管理扩展类型」 opens the type library.
 */
@Composable
fun ProjectTypePickerScreen(
    formId: String,
    onBack: () -> Unit,
    onPickBasic: (type: String) -> Unit,
    onAddExtension: (typeId: String) -> Unit,
    onNewType: () -> Unit,
    onManageTypes: () -> Unit,
) {
    val viewModelKey = rememberSaveable(formId) { "project_type_picker_${UUID.randomUUID()}" }
    val vm: ProjectTypePickerViewModel = viewModel(
        key = viewModelKey,
        factory = viewModelFactory {
            initializer { ProjectTypePickerViewModel(HealthApp.instance, formId) }
        },
    )
    val state by vm.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val selectedType = state.selectedType

    OnResume { vm.onResume() }
    LaunchedEffect(Unit) {
        vm.messages.collect { message -> snackbarHostState.showSnackbar(message) }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = PageBg,
        topBar = { KeysTopBar(title = "添加项目", onBack = onBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (!state.loading && state.loadError == null && selectedType != null) {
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
                        Text(
                            text = "已选：${selectedType.name} · v${selectedType.version}；下一步填写项目名称与记录时新增设置。",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                        Button(
                            onClick = { onAddExtension(selectedType.id) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                        ) {
                            Text("添加项目", style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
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

            state.loadError != null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    EmptyState(
                        title = state.loadError.orEmpty(),
                        message = "请返回重试。",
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
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "header") {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (state.formName.isNotBlank()) {
                                Text(
                                    text = "表单：${state.formName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SecondaryText,
                                )
                                Spacer(Modifier.height(2.dp))
                            }
                            Text(
                                text = "选择项目类型；基础类型与内置药品明细将进入项目编辑页，扩展类型将进入扩展项目添加页。",
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText,
                            )
                        }
                    }

                    item(key = "base") {
                        SectionCard(title = "基础类型") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                KeyTypes.BASE.chunked(2).forEach { rowTypes ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(IntrinsicSize.Min),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        rowTypes.forEach { type ->
                                            ProjectTypeChoiceCard(
                                                title = KeyTypes.label(type),
                                                description = keyTypeDescription(type),
                                                enabled = true,
                                                onClick = { onPickBasic(type) },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight(),
                                            )
                                        }
                                        if (rowTypes.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }

                    item(key = "extension") {
                        SectionCard(title = "扩展类型") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ProjectTypeChoiceCard(
                                    title = "药品明细（内置）",
                                    description = "按行记录药品，使用表单级药品字典与快捷组合；每个表单最多一个。",
                                    enabled = !state.hasDrugProject,
                                    badge = "内置",
                                    note = if (state.hasDrugProject) "每个表单最多一个药品明细项目" else null,
                                    onClick = { onPickBasic(KeyTypes.DRUG_ITEMS) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (state.types.isEmpty()) {
                                    Text(
                                        text = "还没有扩展类型；可点击下方「新建扩展类型」，用快捷模板创建「菜品明细」或从空白类型开始。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SecondaryText,
                                        modifier = Modifier.padding(vertical = 4.dp),
                                    )
                                } else {
                                    state.types.forEach { type ->
                                        val hasDict = type.fields.any { it.kind == ExtensionKinds.DICTIONARY }
                                        ExtensionTypeChoiceRow(
                                            name = type.name,
                                            version = type.version,
                                            fieldCount = type.fields.size,
                                            variableRows = type.variableRows,
                                            hasDictionary = hasDict,
                                            selected = state.selectedTypeId == type.id,
                                            onClick = { vm.selectType(type.id) },
                                        )
                                        if (state.selectedTypeId == type.id) {
                                            SelectedExtensionTypeDetail(type)
                                        }
                                    }
                                }
                                Spacer(Modifier.height(2.dp))
                                OutlinedButton(
                                    onClick = onNewType,
                                    enabled = !state.atTypeLimit,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text("新建扩展类型")
                                }
                                if (state.atTypeLimit) {
                                    Text(
                                        text = "最多创建 ${ExtensionLimits.MAX_TYPES} 个扩展类型。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Danger,
                                    )
                                }
                                OutlinedButton(
                                    onClick = onManageTypes,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text("管理扩展类型")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectedExtensionTypeDetail(type: ExtensionTypeDefinition) {
    val hasDict = type.fields.any { it.kind == ExtensionKinds.DICTIONARY }
    val dictField = type.fields.firstOrNull { it.kind == ExtensionKinds.DICTIONARY }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SoftCardBg)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "已选扩展类型",
                style = MaterialTheme.typography.titleSmall,
                color = MainText,
                modifier = Modifier.weight(1f),
            )
            Tag("${type.name} · v${type.version}", PrimaryDark, PrimarySoft)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (type.variableRows) {
                "数量可变：开启（每条记录可添加 1–30 行）"
            } else {
                "数量可变：关闭（每条记录固定 1 行）"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MainText,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "字典：${
                if (hasDict && dictField != null) {
                    "含字典字段「${dictField.label}」；下一步可设置「记录时新增条目」，默认保存到表单。"
                } else {
                    "没有字典字段，记录时不能新增条目。"
                }
            }",
            style = MaterialTheme.typography.bodySmall,
            color = MainText,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "字段（${type.fields.size} 个）",
            style = MaterialTheme.typography.titleSmall,
            color = MainText,
        )
        Spacer(Modifier.height(4.dp))
        ExtensionFieldPreview(fields = type.fields)
        Spacer(Modifier.height(8.dp))
        InfoBanner(
            text = "加入后按当前 v${type.version} 生成快照；之后类型更新不会自动影响本项目；本项目无记录值时可升级到最新版；有记录值后不可升级。",
            background = PrimarySoft,
            contentColor = PrimaryDark,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "下一步：项目名称默认「${type.name}」；若表单已有同名项目，需要修改项目名称。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
    }
}
