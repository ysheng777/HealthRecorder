package com.healthmanager.app.ui.form

import android.app.Application
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.HealthRepository
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.domain.FormIcons
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.ui.components.BackIconButton
import com.healthmanager.app.ui.components.ConfirmDialog
import com.healthmanager.app.ui.components.FormIconBadge
import com.healthmanager.app.ui.components.SimpleDropdown
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import kotlinx.coroutines.launch

data class FormEditUiState(
    val loading: Boolean = true,
    val isEdit: Boolean = false,
    val name: String = "",
    val icon: String = "form",
    val timeKeyId: String? = null,
    val datetimeKeys: List<KeyEntity> = emptyList(),
    val error: String? = null,
    val saving: Boolean = false,
    val dirty: Boolean = false,
    val savedId: String? = null,
    val missing: Boolean = false,
    val snackbar: String? = null,
)

class FormEditViewModel(app: Application, private val formId: String?) : AndroidViewModel(app) {
    private val repo: HealthRepository = HealthApp.instance.repository
    private val _state = mutableStateOf(FormEditUiState(isEdit = formId != null))
    val state = _state

    init {
        if (formId != null) {
            viewModelScope.launch {
                runCatching {
                    val form = repo.getForm(formId) ?: run {
                        _state.value = _state.value.copy(loading = false, missing = true)
                        return@launch
                    }
                    val keys = repo.getKeys(formId)
                    _state.value = FormEditUiState(
                        loading = false,
                        isEdit = true,
                        name = form.name,
                        icon = form.icon,
                        timeKeyId = form.timeKeyId,
                        datetimeKeys = keys.filter { it.type == KeyTypes.DATETIME },
                    )
                }.onFailure {
                    _state.value = _state.value.copy(loading = false, missing = true)
                }
            }
        } else {
            _state.value = _state.value.copy(loading = false)
        }
    }

    fun setName(value: String) = _state.value.let { s ->
        _state.value = s.copy(name = value, error = null, dirty = true)
    }

    fun setIcon(icon: String) = _state.value.let { s ->
        _state.value = s.copy(icon = icon, dirty = true)
    }

    fun setTimeKey(id: String?) = _state.value.let { s ->
        _state.value = s.copy(timeKeyId = id, dirty = true)
    }

    fun save(onSaved: (String, Boolean) -> Unit) {
        val s = _state.value
        if (s.saving) return
        val name = s.name.trim()
        val localError = when {
            name.isEmpty() -> "请输入表单名称"
            name.length > 20 -> "表单名称最多 20 个字符"
            else -> null
        }
        if (localError != null) {
            _state.value = s.copy(error = localError)
            return
        }
        _state.value = s.copy(saving = true, error = null)
        viewModelScope.launch {
            runCatching {
                if (formId == null) {
                    val id = repo.createForm(name, s.icon)
                    id to true
                } else {
                    repo.updateForm(formId, name, s.icon, s.timeKeyId)
                    formId to false
                }
            }.onSuccess { (id, isNew) ->
                _state.value = _state.value.copy(saving = false, dirty = false, savedId = id)
                onSaved(id, isNew)
            }.onFailure { e ->
                _state.value = _state.value.copy(saving = false, error = e.message ?: "保存失败，请重试")
            }
        }
    }

    fun consumeSnackbar() {
        _state.value = _state.value.copy(snackbar = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FormEditScreen(
    formId: String?,
    onBack: () -> Unit,
    onCreated: (String) -> Unit,
    onSaved: (String) -> Unit,
) {
    val vm: FormEditViewModel = viewModel(
        key = "form-edit-${formId ?: "new"}",
        factory = object : androidx.lifecycle.ViewModelProvider.Factory {
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return FormEditViewModel(HealthApp.instance, formId) as T
            }
        },
    )
    val state by vm.state
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var showDiscard by remember { mutableStateOf(false) }
    val requestBack: () -> Unit = {
        // Ignore back while a save is running so the save and navigation cannot race.
        if (!state.saving) {
            if (state.dirty && state.savedId == null) showDiscard = true else onBack()
        }
    }
    BackHandler(enabled = true) { requestBack() }

    LaunchedEffect(state.snackbar) {
        state.snackbar?.let {
            snackbar.showSnackbar(it)
            vm.consumeSnackbar()
        }
    }

    Scaffold(
        containerColor = PageBg,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFFF8FBFA), titleContentColor = MainText),
                navigationIcon = { BackIconButton(requestBack) },
                title = { Text(if (state.isEdit) "编辑表单" else "新建表单") },
            )
        },
        bottomBar = {
            Surface(color = Color(0xFFF8FBFA), shadowElevation = 6.dp) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Button(
                        onClick = {
                            vm.save { id, isNew ->
                                Toast.makeText(
                                    context,
                                    if (isNew) "已创建表单" else "已保存",
                                    Toast.LENGTH_SHORT,
                                ).show()
                                if (isNew) onCreated(id) else onSaved(id)
                            }
                        },
                        enabled = !state.saving && !state.loading && !state.missing,
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Primary),
                    ) { Text(if (state.saving) "保存中…" else if (state.isEdit) "保存表单" else "创建表单", fontWeight = FontWeight.SemiBold) }
                }
            }
        },
    ) { padding ->
        if (state.loading) {
            Text("加载中…", color = SecondaryText, modifier = Modifier.padding(padding).padding(24.dp))
            return@Scaffold
        }
        if (state.missing) {
            Column(Modifier.padding(padding).padding(24.dp)) {
                Text("表单不存在", style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onBack) { Text("返回") }
            }
            return@Scaffold
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(shape = RoundedCornerShape(16.dp), color = CardBg, border = BorderStroke(1.dp, DividerColor), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text("表单名称", style = MaterialTheme.typography.labelMedium, color = SecondaryText)
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(
                        value = state.name,
                        onValueChange = vm::setName,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("如：血压记录、血糖记录", color = SecondaryText) },
                        isError = state.error != null,
                        shape = RoundedCornerShape(12.dp),
                        supportingText = state.error?.let { { Text(it, color = MaterialTheme.colorScheme.error) } },
                    )
                }
            }
            Surface(shape = RoundedCornerShape(16.dp), color = CardBg, border = BorderStroke(1.dp, DividerColor), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text("表单图标", style = MaterialTheme.typography.labelMedium, color = SecondaryText)
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FormIcons.ALL.forEach { icon ->
                            val selected = state.icon == icon
                            Surface(
                                onClick = { vm.setIcon(icon) },
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) PrimarySoft else Color(0xFFF7FBFA),
                                border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) Primary else DividerColor),
                                modifier = Modifier.weight(1f),
                            ) {
                                Column(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    FormIconBadge(icon, size = 34)
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        FormIcons.label(icon),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) PrimaryDark else SecondaryText,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (state.isEdit) {
                Surface(shape = RoundedCornerShape(16.dp), color = CardBg, border = BorderStroke(1.dp, DividerColor), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        SimpleDropdown(
                    label = "记录时间项目",
                            selectedText = state.datetimeKeys.firstOrNull { it.id == state.timeKeyId }?.name ?: "不指定",
                            options = listOf("" to "不指定") + state.datetimeKeys.map { it.id to it.name },
                            onSelect = { id -> vm.setTimeKey(id.ifBlank { null }) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                        "记录时间项目用于列表排序、日期筛选、趋势横轴与 Excel 排序；指定后该项目自动设为必填，取消或更换后原项目自动取消必填。未指定时使用记录创建时间。",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                        )
                    }
                }
            } else {
                Surface(color = PrimarySoft, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "创建后将进入「管理项目」页添加项目。添加的第一个日期时间项目会自动设为记录时间项目，也可稍后在编辑表单中调整。",
                        style = MaterialTheme.typography.bodySmall,
                        color = PrimaryDark,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
    }

    if (showDiscard) {
        ConfirmDialog(
            title = "放弃未保存的内容？",
            message = "表单的修改还没有保存，返回后将丢失。",
            confirmText = "放弃",
            dismissText = "继续编辑",
            danger = true,
            onConfirm = { showDiscard = false; onBack() },
            onDismiss = { showDiscard = false },
        )
    }
}
