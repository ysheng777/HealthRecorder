package com.healthmanager.app.ui.types

import android.app.Application
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.healthmanager.app.data.HealthException
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.domain.ExtensionTypeDefinition
import com.healthmanager.app.domain.ExtensionTypeUsage
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.ui.components.ConfirmDialog
import com.healthmanager.app.ui.components.EmptyState
import com.healthmanager.app.ui.components.OnResume
import com.healthmanager.app.ui.keys.AmberText
import com.healthmanager.app.ui.keys.InfoBanner
import com.healthmanager.app.ui.keys.KeysTopBar
import com.healthmanager.app.ui.keys.NeutralTagBg
import com.healthmanager.app.ui.keys.Tag
import com.healthmanager.app.ui.keys.messageFor
import com.healthmanager.app.ui.theme.AmberSoft
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Danger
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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------
// State
// ---------------------------------------------------------------------------

data class TypeLibraryItem(
    val type: ExtensionTypeDefinition,
    val usage: ExtensionTypeUsage,
)

data class TypeDeleteBlocked(
    val name: String,
    val projectCount: Int,
)

data class TypeLibraryUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val userTypes: List<TypeLibraryItem> = emptyList(),
    val totalTypeCount: Int = 0,
    val atLimit: Boolean = false,
    val deleting: Boolean = false,
    val deleteConfirm: ExtensionTypeDefinition? = null,
    val deleteBlocked: TypeDeleteBlocked? = null,
)

class TypeLibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = HealthApp.instance.repository
    private val _uiState = MutableStateFlow(TypeLibraryUiState())
    val uiState: StateFlow<TypeLibraryUiState> = _uiState.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private val refreshTick = MutableStateFlow(0)
    private var types: List<ExtensionTypeDefinition> = emptyList()

    init {
        viewModelScope.launch {
            combine(repository.extensionTypes(), refreshTick) { entities, _ -> entities }
                .collectLatest { entities ->
                    types = entities.map { it.toDefinition() }
                    loadUsage()
                }
        }
    }

    /** Re-reads usage counts (project add/remove, imports, returning from other pages). */
    fun refresh() {
        refreshTick.value = refreshTick.value + 1
    }

    private suspend fun loadUsage() {
        val snapshotTypes = types
        try {
            val usage = repository.extensionTypeUsageMap()
            _uiState.update { state ->
                state.copy(
                    loading = false,
                    error = null,
                    userTypes = snapshotTypes.map { type ->
                        TypeLibraryItem(type, usage[type.id] ?: ExtensionTypeUsage())
                    },
                    totalTypeCount = snapshotTypes.size,
                    atLimit = snapshotTypes.size >= ExtensionLimits.MAX_TYPES,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update {
                it.copy(loading = false, error = messageFor(e, "加载失败，请重试"))
            }
        }
    }

    fun requestDelete(typeId: String) {
        val item = _uiState.value.userTypes.firstOrNull { it.type.id == typeId } ?: return
        if (_uiState.value.deleting) return
        if (item.usage.projectCount > 0) {
            _uiState.update {
                it.copy(
                    deleteBlocked = TypeDeleteBlocked(
                        name = item.type.name,
                        projectCount = item.usage.projectCount,
                    )
                )
            }
        } else {
            _uiState.update { it.copy(deleteConfirm = item.type) }
        }
    }

    fun dismissDeleteBlocked() {
        _uiState.update { it.copy(deleteBlocked = null) }
    }

    fun dismissDeleteConfirm() {
        _uiState.update { it.copy(deleteConfirm = null) }
    }

    fun confirmDelete() {
        val target = _uiState.value.deleteConfirm ?: return
        if (_uiState.value.deleting) return
        _uiState.update { it.copy(deleting = true, deleteConfirm = null) }
        viewModelScope.launch {
            try {
                repository.deleteExtensionType(target.id)
                _messages.trySend("已删除扩展类型")
                _uiState.update { it.copy(deleting = false) }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(deleting = false) }
                if (e is HealthException && e.message?.contains("个项目使用") == true) {
                    // Concurrent state change: re-check usage and show the blocking dialog.
                    val usage = runCatching { repository.extensionTypeUsage(target.id) }.getOrNull()
                    _uiState.update {
                        it.copy(
                            deleteBlocked = TypeDeleteBlocked(
                                name = target.name,
                                projectCount = usage?.projectCount ?: 1,
                            )
                        )
                    }
                } else {
                    _messages.trySend(messageFor(e, "删除失败，请重试"))
                }
                refresh()
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Screen
// ---------------------------------------------------------------------------

@Composable
fun TypeLibraryScreen(
    onBack: () -> Unit,
    onNew: () -> Unit,
    onEdit: (String) -> Unit,
    onCopy: (String) -> Unit,
) {
    val vm: TypeLibraryViewModel = viewModel(
        factory = viewModelFactory {
            initializer { TypeLibraryViewModel(HealthApp.instance) }
        },
    )
    val state by vm.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current

    OnResume { vm.refresh() }
    LaunchedEffect(Unit) {
        vm.messages.collect { message -> snackbarHostState.showSnackbar(message) }
    }
    // Notices posted by the designer before it pops (created / saved as vN / no change).
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            ExtensionUiNotices.typeMessages.filterNotNull().collect { message ->
                snackbarHostState.showSnackbar(message)
                ExtensionUiNotices.consumeTypeMessage()
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = PageBg,
        topBar = {
            KeysTopBar(
                title = "扩展类型",
                onBack = onBack,
                actions = {
                    TextButton(
                        onClick = onNew,
                        enabled = !state.loading && state.error == null && !state.atLimit,
                    ) {
                        Text(
                            text = "新建扩展类型",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (!state.loading && state.error == null && !state.atLimit) {
                                PrimaryDark
                            } else {
                                SecondaryText.copy(alpha = 0.5f)
                            },
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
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

            state.error != null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    EmptyState(
                        title = "加载失败",
                        message = state.error.orEmpty(),
                        buttonText = "重试",
                        onButton = vm::refresh,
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
                    item(key = "count") {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "${state.totalTypeCount} 个类型 · 最多 ${ExtensionLimits.MAX_TYPES} 个",
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText,
                            )
                            if (state.atLimit) {
                                Spacer(Modifier.height(8.dp))
                                InfoBanner(
                                    text = "已达到 ${ExtensionLimits.MAX_TYPES} 个类型上限；删除未使用的类型后可继续新建。",
                                    background = AmberSoft,
                                    contentColor = AmberText,
                                )
                            }
                        }
                    }
                    item(key = "builtin") { BuiltInTypeCard() }
                    item(key = "user-header") {
                        Text(
                            text = "我的扩展类型",
                            style = MaterialTheme.typography.titleMedium,
                            color = MainText,
                            modifier = Modifier.padding(top = 4.dp, start = 2.dp),
                        )
                    }
                    if (state.userTypes.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                title = "还没有扩展类型",
                                message = "可用快捷模板创建「菜品明细」，或从空白类型开始。",
                                buttonText = "新建扩展类型",
                                onButton = onNew,
                            )
                        }
                    } else {
                        items(
                            items = state.userTypes,
                            key = { item -> item.type.id },
                        ) { item ->
                            TypeCard(
                                item = item,
                                deleting = state.deleting,
                                onEdit = { onEdit(item.type.id) },
                                onCopy = { onCopy(item.type.id) },
                                onDelete = { vm.requestDelete(item.type.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    state.deleteBlocked?.let { blocked ->
        AlertDialog(
            onDismissRequest = vm::dismissDeleteBlocked,
            shape = RoundedCornerShape(20.dp),
            containerColor = CardBg,
            title = {
                Text(
                    text = "无法删除扩展类型",
                    style = MaterialTheme.typography.titleLarge,
                    color = MainText,
                )
            },
            text = {
                Text(
                    text = "该类型已被 ${blocked.projectCount} 个项目使用，无法删除；请先删除相关项目。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MainText,
                )
            },
            confirmButton = {
                TextButton(onClick = vm::dismissDeleteBlocked) { Text("知道了") }
            },
        )
    }

    state.deleteConfirm?.let { type ->
        ConfirmDialog(
            title = "删除扩展类型「${type.name}」？",
            message = "删除后无法恢复。",
            confirmText = "删除",
            dismissText = "取消",
            danger = true,
            onConfirm = vm::confirmDelete,
            onDismiss = vm::dismissDeleteConfirm,
        )
    }
}

// ---------------------------------------------------------------------------
// UI pieces
// ---------------------------------------------------------------------------

@Composable
private fun BuiltInTypeCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardBg),
        border = BorderStroke(1.dp, DividerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(PrimarySoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Medication,
                    contentDescription = null,
                    tint = Primary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "药品明细 · 内置",
                    style = MaterialTheme.typography.titleMedium,
                    color = MainText,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "按行记录药品，使用表单级药品字典与快捷组合；每个表单最多一个；不可编辑、复制或删除。",
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TypeCard(
    item: TypeLibraryItem,
    deleting: Boolean,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    val type = item.type
    val usage = item.usage
    val hasDict = type.fields.any { it.kind == com.healthmanager.app.domain.ExtensionKinds.DICTIONARY }
    val usageLines = buildList {
        if (usage.projectCount == 0) {
            add("未被项目使用")
        } else {
            add("${usage.projectCount} 个项目使用")
            add("旧版本 ${usage.oldVersionCount} 个，可升级 ${usage.upgradeableCount} 个")
            if (usage.newerVersionCount > 0) {
                add("来源较新 ${usage.newerVersionCount} 个")
            }
        }
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !deleting, onClick = onEdit),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardBg),
        border = BorderStroke(1.dp, DividerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = type.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MainText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                Tag("v${type.version}", PrimaryDark, PrimarySoft)
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Tag("字段 ${type.fields.size} 个", SecondaryText, NeutralTagBg)
                Tag(if (type.variableRows) "数量可变" else "数量固定", SecondaryText, NeutralTagBg)
                if (hasDict) {
                    Tag("含字典", PrimaryDark, PrimarySoft)
                } else {
                    Tag("无字典", SecondaryText, NeutralTagBg)
                }
            }
            Spacer(Modifier.height(8.dp))
            usageLines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (line == "未被项目使用") SecondaryText else MainText,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "最近修改：${TimeUtils.formatDisplay(type.updatedAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onEdit, enabled = !deleting) { Text("编辑") }
                TextButton(onClick = onCopy, enabled = !deleting) { Text("复制") }
                TextButton(onClick = onDelete, enabled = !deleting) {
                    Text(
                        text = "删除",
                        color = if (deleting) Danger.copy(alpha = 0.4f) else Danger,
                    )
                }
            }
        }
    }
}
