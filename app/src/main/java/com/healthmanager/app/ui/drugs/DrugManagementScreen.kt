package com.healthmanager.app.ui.drugs

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.db.DrugEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 药品管理 page (PRD 5.3.4 / 6.1 图 4 / 7.4): "药品字典" + "快捷组合" for one form.
 *
 * Entry point used by AppNav. The screen owns its own Scaffold + TopAppBar (back
 * button, title "药品管理", "完成" = leave) and therefore handles the status bar
 * and navigation bar insets itself; AppNav does not need to add padding.
 *
 * All edits are instant-save inside their dialogs; there is no global save
 * button. The page state is derived from the repository flows (collected
 * lifecycle-aware), so lists refresh as soon as a dialog writes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DrugManagementScreen(formId: String, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as HealthApp
    val viewModel: DrugManagementViewModel = viewModel(
        key = "drug-management-$formId",
        factory = viewModelFactory {
            initializer<DrugManagementViewModel> { DrugManagementViewModel(app, formId) }
        },
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // Only one top-level dialog can be open at a time; the drug picker and the
    // "name/unit changed" confirmation live inside their editor dialogs.
    var drugEditorRequest by remember { mutableStateOf<DrugEditorRequest?>(null) }
    var disableRequest by remember { mutableStateOf<DisableDrugRequest?>(null) }
    var comboEditorRequest by remember { mutableStateOf<ComboEditorRequest?>(null) }
    var deleteComboRequest by remember { mutableStateOf<ComboUi?>(null) }
    var usageLookupDrugId by remember { mutableStateOf<String?>(null) }

    fun showMessage(message: String, isError: Boolean = false) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = message,
                withDismissAction = true,
                duration = if (isError) SnackbarDuration.Long else SnackbarDuration.Short,
            )
        }
    }

    /** Disabling always asks first; the usage counts come from getDrugUsage. */
    fun requestDisable(drug: DrugEntity) {
        if (usageLookupDrugId != null) return
        usageLookupDrugId = drug.id
        scope.launch {
            try {
                val usage = viewModel.getDrugUsage(drug.id)
                disableRequest = DisableDrugRequest(drug = drug, usage = usage)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showMessage(e.toUserMessage("读取药品使用情况失败，请重试"), isError = true)
            } finally {
                usageLookupDrugId = null
            }
        }
    }

    /** Restoring needs no confirmation (PRD 7.5). */
    fun restoreDrug(drug: DrugEntity) {
        scope.launch {
            try {
                viewModel.setDrugDisabled(drug.id, false)
                showMessage("已恢复药品『${drug.name}』")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showMessage(e.toUserMessage("恢复药品失败，请重试"), isError = true)
            }
        }
    }

    // System back leaves directly: everything is saved already.
    BackHandler(onBack = onBack)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "药品管理",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                },
                actions = {
                    // Same as back: there is nothing left to save.
                    TextButton(
                        onClick = onBack,
                        colors = primaryTextButtonColors(),
                    ) {
                        Text(text = "完成", style = MaterialTheme.typography.labelLarge)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                    navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                    actionIconContentColor = MaterialTheme.colorScheme.secondary,
                ),
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        if (state.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 3.dp,
                )
            }
        } else {
            val enabledDrugCount = state.drugs.count { !it.disabled }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(top = 2.dp, bottom = 28.dp),
            ) {
                Text(
                    text = if (state.formName.isBlank()) {
                        "药品字典与快捷组合"
                    } else {
                        "${state.formName} · 药品字典与快捷组合"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 2.dp, bottom = 10.dp),
                )
                DrugDictionarySection(
                    drugs = state.drugs,
                    onAdd = { drugEditorRequest = DrugEditorRequest(editing = null) },
                    onEdit = { drug -> drugEditorRequest = DrugEditorRequest(editing = drug) },
                    onDisableRequest = { drug -> requestDisable(drug) },
                    onRestore = { drug -> restoreDrug(drug) },
                )
                Spacer(Modifier.height(20.dp))
                QuickComboSection(
                    combos = state.combos,
                    enabledDrugCount = enabledDrugCount,
                    onAdd = { comboEditorRequest = ComboEditorRequest(editing = null) },
                    onEdit = { combo -> comboEditorRequest = ComboEditorRequest(editing = combo) },
                    onDelete = { combo -> deleteComboRequest = combo },
                )
            }
        }
    }

    // --- Drug add/edit dialog (handles its own name/unit change confirmation) ---
    drugEditorRequest?.let { request ->
        key(request) {
            DrugEditorDialog(
                editing = request.editing,
                allDrugs = state.drugs,
                onDismiss = { drugEditorRequest = null },
                onSave = { name, unit, defaultQuantity ->
                    viewModel.saveDrug(request.editing?.id, name, unit, defaultQuantity)
                },
                onLoadUsage = { viewModel.getDrugUsage(request.editing?.id.orEmpty()) },
                onSaved = { message ->
                    drugEditorRequest = null
                    showMessage(message)
                },
            )
        }
    }

    // --- Disable drug confirmation ---
    disableRequest?.let { request ->
        key(request) {
            DisableDrugDialog(
                drug = request.drug,
                usage = request.usage,
                onDismiss = { disableRequest = null },
                onConfirm = { viewModel.setDrugDisabled(request.drug.id, true) },
                onSaved = {
                    disableRequest = null
                    showMessage("已停用药品『${request.drug.name}』")
                },
            )
        }
    }

    // --- Quick combo new/edit dialog (contains its drug picker + validation) ---
    comboEditorRequest?.let { request ->
        key(request) {
            ComboEditorDialog(
                editing = request.editing,
                drugs = state.drugs,
                otherComboNames = state.combos
                    .filter { it.id != request.editing?.id }
                    .map { it.name },
                onDismiss = { comboEditorRequest = null },
                onSave = { name, items ->
                    viewModel.saveCombo(request.editing?.id, name, items)
                },
                onSaved = { message ->
                    comboEditorRequest = null
                    showMessage(message)
                },
            )
        }
    }

    // --- Delete combo confirmation ---
    deleteComboRequest?.let { combo ->
        key(combo.id) {
            DeleteComboDialog(
                combo = combo,
                onDismiss = { deleteComboRequest = null },
                onConfirm = { viewModel.deleteCombo(combo.id) },
                onDeleted = {
                    deleteComboRequest = null
                    showMessage("已删除快捷组合『${combo.name}』")
                },
            )
        }
    }
}
