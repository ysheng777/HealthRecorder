package com.healthmanager.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assignment
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.healthmanager.app.HealthApp
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.ui.drugs.DrugManagementScreen
import com.healthmanager.app.ui.form.FormDetailScreen
import com.healthmanager.app.ui.form.FormEditScreen
import com.healthmanager.app.ui.home.HomeScreen
import com.healthmanager.app.ui.keys.KeyChangeNotices
import com.healthmanager.app.ui.keys.KeyEditScreen
import com.healthmanager.app.ui.keys.KeyListScreen
import com.healthmanager.app.ui.record.RecordDetailScreen
import com.healthmanager.app.ui.record.RecordEditScreen
import com.healthmanager.app.ui.reminders.ReminderEditScreen
import com.healthmanager.app.ui.reminders.RemindersScreen
import com.healthmanager.app.ui.settings.PrivacyScreen
import com.healthmanager.app.ui.settings.SettingsScreen
import com.healthmanager.app.ui.settings.UpdateScreen
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import com.healthmanager.app.ui.trends.TrendsScreen
import kotlinx.coroutines.launch
import com.healthmanager.app.ui.types.ExtensionProjectEditScreen
import com.healthmanager.app.ui.types.ProjectTypePickerScreen
import com.healthmanager.app.ui.types.TypeDesignerScreen
import com.healthmanager.app.ui.types.TypeLibraryScreen

private fun enc(value: String): String = Uri.encode(value)

/** A record to locate and briefly highlight on its own form detail page (PRD v1.2 5.4.2). */
private data class RecordHighlight(val formId: String, val recordId: String)

private data class TabItem(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    TabItem("home", "记录", Icons.Filled.Assignment),
    TabItem("trends", "趋势", Icons.Filled.BarChart),
    TabItem("reminders", "提醒", Icons.Filled.Notifications),
    TabItem("settings", "设置", Icons.Filled.Settings),
)

@Composable
fun AppNav() {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val isRoot = route in setOf("home", "trends", "reminders", "settings")
    val context = LocalContext.current
    // Scoped to the form so a highlight can never be applied to an unrelated form detail page.
    var highlightTarget by remember { mutableStateOf<RecordHighlight?>(null) }
    val pendingRoute by HealthApp.instance.navigationBus.route.collectAsStateWithLifecycle()

    // PRD 6.2.3: leaving a record page for project editing discards the record draft; when
    // the project editor is left again (back / save / delete), re-open a fresh record page
    // (edit mode re-loads the saved values). Set when the editor is opened from record-edit,
    // consumed by the editor's back/save/delete callbacks; null for 管理项目 / 添加项目 flows.
    var projectEditReturnRoute by rememberSaveable { mutableStateOf<String?>(null) }

    fun finishProjectEdit(fallback: () -> Unit) {
        val returnRoute = projectEditReturnRoute
        if (returnRoute != null) {
            projectEditReturnRoute = null
            // The project list is not shown in this flow, so drop the list snackbar notice
            // (「已保存项目」/「已删除项目」) instead of showing it on a much later visit.
            KeyChangeNotices.consume()
            // record-edit was popped when entering the editor; pop the editor and open a
            // fresh record page under the same parent (form detail or home quick-add).
            nav.popBackStack()
            nav.navigate(returnRoute)
        } else {
            fallback()
        }
    }

    LaunchedEffect(pendingRoute) {
        val r = pendingRoute ?: return@LaunchedEffect
        HealthApp.instance.navigationBus.consume()
        when {
            r == "home" -> nav.navigate("home") {
                popUpTo(nav.graph.findStartDestination().id) { inclusive = false }
                launchSingleTop = true
            }
            r.startsWith("form/") -> {
                val id = r.removePrefix("form/")
                nav.navigate("form/${enc(id)}") {
                    popUpTo("home") { inclusive = false }
                    launchSingleTop = true
                }
            }
            r.startsWith("record-edit/") -> {
                val id = r.removePrefix("record-edit/")
                nav.navigate("form/${enc(id)}") {
                    popUpTo("home") { inclusive = false }
                }
                nav.navigate("record-edit/${enc(id)}")
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (isRoot) {
                NavigationBar(containerColor = androidx.compose.ui.graphics.Color.White) {
                    tabs.forEach { tab ->
                        val selected = route == tab.route
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                if (!selected) {
                                    nav.navigate(tab.route) {
                                        popUpTo(nav.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Primary,
                                selectedTextColor = Primary,
                                indicatorColor = PrimarySoft,
                                unselectedIconColor = SecondaryText,
                                unselectedTextColor = SecondaryText,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = "home",
            modifier = Modifier.padding(padding),
        ) {
            composable("home") {
                HomeScreen(
                    onOpenForm = { id -> nav.navigate("form/${enc(id)}") },
                    onQuickAdd = { id -> nav.navigate("record-edit/${enc(id)}") },
                    onAddForm = { nav.navigate("form-edit") },
                    onManageKeys = { id -> nav.navigate("keys/${enc(id)}") },
                )
            }
            // PRD 8.4: 根 Tab 按系统返回应退出应用；首页默认返回即退出。
            // BackHandler 放在目的地内容内，确保优先级高于 NavHost 自带的返回处理。
            composable("trends") {
                BackHandler { context.findActivity()?.finish() }
                TrendsScreen()
            }
            composable("reminders") {
                BackHandler { context.findActivity()?.finish() }
                RemindersScreen(onEditReminder = { id ->
                    nav.navigate(if (id == null) "reminder-edit" else "reminder-edit?reminderId=${enc(id)}")
                })
            }
            composable(
                route = "reminder-edit?reminderId={reminderId}",
                arguments = listOf(navArgument("reminderId") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { entry ->
                ReminderEditScreen(
                    reminderId = entry.arguments?.getString("reminderId"),
                    onBack = { nav.popBackStack() },
                )
            }
            composable("settings") {
                BackHandler { context.findActivity()?.finish() }
                SettingsScreen(
                    onOpenForm = { id -> nav.navigate("form/${enc(id)}") },
                    onGoHome = {
                        nav.navigate("home") {
                            popUpTo("home") { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                    onPrivacy = { nav.navigate("privacy") },
                    onOpenUpdate = { nav.navigate("update") },
                    onOpenTypes = { nav.navigate("types") },
                )
            }
            composable("privacy") { PrivacyScreen(onBack = { nav.popBackStack() }) }
            composable("update") { UpdateScreen(onBack = { nav.popBackStack() }) }

            composable(
                route = "form-edit?formId={formId}",
                arguments = listOf(navArgument("formId") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { entry ->
                val formId = entry.arguments?.getString("formId")
                FormEditScreen(
                    formId = formId,
                    onBack = { nav.popBackStack() },
                    onCreated = { id ->
                        nav.navigate("keys/${enc(id)}") {
                            popUpTo("home") { inclusive = false }
                        }
                    },
                    onSaved = { nav.popBackStack() },
                )
            }
            composable(
                route = "form/{formId}",
                arguments = listOf(navArgument("formId") { type = NavType.StringType }),
            ) { entry ->
                val formId = entry.arguments?.getString("formId").orEmpty()
                val highlightRecordId = highlightTarget?.takeIf { it.formId == formId }?.recordId
                // PRD v1.2 5.4.2: a pending highlight belongs to exactly one form. Ignore a target
                // addressed to another form, and drop an unconsumed target when this page is left
                // (e.g. the user backs out before the record loads) so it cannot light up an old
                // record on a later visit.
                LaunchedEffect(formId, highlightTarget) {
                    if (highlightTarget != null && highlightTarget?.formId != formId) {
                        highlightTarget = null
                    }
                }
                DisposableEffect(formId) {
                    onDispose {
                        if (highlightTarget?.formId == formId) highlightTarget = null
                    }
                }
                FormDetailScreen(
                    formId = formId,
                    highlightRecordId = highlightRecordId,
                    onHighlightConsumed = {
                        if (highlightTarget?.formId == formId) highlightTarget = null
                    },
                    onBack = { nav.popBackStack() },
                    onEditForm = { nav.navigate("form-edit?formId=${enc(formId)}") },
                    onManageKeys = { nav.navigate("keys/${enc(formId)}") },
                    onManageDrugs = { nav.navigate("drugs/${enc(formId)}?returnToRecord=0") },
                    onOpenRecord = { id -> nav.navigate("record/${enc(formId)}/${enc(id)}") },
                    onEditRecord = { id -> nav.navigate("record-edit/${enc(formId)}?recordId=${enc(id)}") },
                    onAddRecord = { nav.navigate("record-edit/${enc(formId)}") },
                    onCopyRecord = { id -> nav.navigate("record-edit/${enc(formId)}?copyFromId=${enc(id)}") },
                    onDeleted = {
                        nav.navigate("home") {
                            popUpTo("home") { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(
                route = "keys/{formId}",
                arguments = listOf(navArgument("formId") { type = NavType.StringType }),
            ) { entry ->
                val formId = entry.arguments?.getString("formId").orEmpty()
                KeyListScreen(
                    formId = formId,
                    onBack = {
                        nav.navigate("form/${enc(formId)}") {
                            popUpTo("home") { inclusive = false }
                            launchSingleTop = true
                        }
                    },
                    onAddProject = { nav.navigate("project-type/${enc(formId)}") },
                    onEditKey = { keyId, type ->
                        if (type == KeyTypes.EXTENSION) {
                            nav.navigate("extension-edit/${enc(formId)}?keyId=${enc(keyId)}")
                        } else {
                            nav.navigate("key-edit/${enc(formId)}?keyId=${enc(keyId)}")
                        }
                    },
                )
            }
            composable(
                route = "key-edit/{formId}?keyId={keyId}&type={type}",
                arguments = listOf(
                    navArgument("formId") { type = NavType.StringType },
                    navArgument("keyId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("type") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                val formId = entry.arguments?.getString("formId").orEmpty()
                val keyId = entry.arguments?.getString("keyId")?.takeIf { it.isNotBlank() }
                val initialType = entry.arguments?.getString("type")?.takeIf { it.isNotBlank() }
                KeyEditScreen(
                    formId = formId,
                    keyId = keyId,
                    initialType = initialType,
                    onBack = { finishProjectEdit { nav.popBackStack() } },
                    onManageDrugs = { nav.navigate("drugs/${enc(formId)}?returnToRecord=0") },
                    onDone = {
                        finishProjectEdit {
                            // After a successful save/delete land on 「管理项目」 with a fresh list
                            // (works both from 「管理项目」 and from the add-project type picker).
                            nav.navigate("keys/${enc(formId)}") {
                                popUpTo("keys/${enc(formId)}") { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    },
                )
            }
            composable("types") {
                TypeLibraryScreen(
                    onBack = { nav.popBackStack() },
                    onNew = { nav.navigate("type-edit") },
                    onEdit = { id -> nav.navigate("type-edit?typeId=${enc(id)}") },
                    onCopy = { id -> nav.navigate("type-edit?copyFromId=${enc(id)}") },
                )
            }
            composable(
                route = "type-edit?typeId={typeId}&copyFromId={copyFromId}&formId={formId}",
                arguments = listOf(
                    navArgument("typeId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("copyFromId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("formId") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                val typeId = entry.arguments?.getString("typeId")?.takeIf { it.isNotBlank() }
                val copyFromId = entry.arguments?.getString("copyFromId")?.takeIf { it.isNotBlank() }
                val formId = entry.arguments?.getString("formId")?.takeIf { it.isNotBlank() }
                TypeDesignerScreen(
                    typeId = typeId,
                    copyFromId = copyFromId,
                    formId = formId,
                    onBack = { nav.popBackStack() },
                    onSaved = { savedTypeId ->
                        if (formId != null) {
                            nav.navigate("extension-edit/${enc(formId)}?typeId=${enc(savedTypeId)}") {
                                popUpTo(entry.destination.id) { inclusive = true }
                            }
                        } else {
                            nav.popBackStack()
                        }
                    },
                )
            }
            composable(
                route = "project-type/{formId}",
                arguments = listOf(navArgument("formId") { type = NavType.StringType }),
            ) { entry ->
                val formId = entry.arguments?.getString("formId").orEmpty()
                ProjectTypePickerScreen(
                    formId = formId,
                    onBack = { nav.popBackStack() },
                    onPickBasic = { type ->
                        nav.navigate("key-edit/${enc(formId)}?type=${enc(type)}")
                    },
                    onAddExtension = { selectedTypeId ->
                        nav.navigate("extension-edit/${enc(formId)}?typeId=${enc(selectedTypeId)}")
                    },
                    onNewType = { nav.navigate("type-edit?formId=${enc(formId)}") },
                    onManageTypes = { nav.navigate("types") },
                )
            }
            composable(
                route = "extension-edit/{formId}?keyId={keyId}&typeId={typeId}",
                arguments = listOf(
                    navArgument("formId") { type = NavType.StringType },
                    navArgument("keyId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("typeId") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                val formId = entry.arguments?.getString("formId").orEmpty()
                val keyId = entry.arguments?.getString("keyId")?.takeIf { it.isNotBlank() }
                val typeId = entry.arguments?.getString("typeId")?.takeIf { it.isNotBlank() }
                ExtensionProjectEditScreen(
                    formId = formId,
                    keyId = keyId,
                    typeId = typeId,
                    onBack = { finishProjectEdit { nav.popBackStack() } },
                    onCreated = { newKeyId ->
                        // Replace the add form and the type picker with the edit page for the
                        // new project, so back/save lands on 「管理项目」 and shows 「已添加项目」.
                        // (A record-page origin is never an extension-project creation, so the
                        // return-to-record route is cleared defensively.)
                        projectEditReturnRoute = null
                        nav.navigate("extension-edit/${enc(formId)}?keyId=${enc(newKeyId)}") {
                            popUpTo("keys/${enc(formId)}") { inclusive = false }
                        }
                    },
                    onSaved = { finishProjectEdit { nav.popBackStack() } },
                    onDeleted = { finishProjectEdit { nav.popBackStack() } },
                )
            }
            composable(
                route = "drugs/{formId}?returnToRecord={returnToRecord}",
                arguments = listOf(
                    navArgument("formId") { type = NavType.StringType },
                    navArgument("returnToRecord") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                val formId = entry.arguments?.getString("formId").orEmpty()
                val returnToRecord = entry.arguments?.getString("returnToRecord") == "1"
                DrugManagementScreen(
                    formId = formId,
                    onBack = {
                        if (returnToRecord) {
                            nav.navigate("record-edit/${enc(formId)}") {
                                popUpTo(entry.destination.id) { inclusive = true }
                            }
                        } else {
                            nav.popBackStack()
                        }
                    },
                )
            }
            composable(
                route = "record/{formId}/{recordId}",
                arguments = listOf(
                    navArgument("formId") { type = NavType.StringType },
                    navArgument("recordId") { type = NavType.StringType },
                ),
            ) { entry ->
                val formId = entry.arguments?.getString("formId").orEmpty()
                val recordId = entry.arguments?.getString("recordId").orEmpty()
                RecordDetailScreen(
                    recordId = recordId,
                    onBack = { nav.popBackStack() },
                    onEdit = { nav.navigate("record-edit/${enc(formId)}?recordId=${enc(recordId)}") },
                    onDeleted = { nav.popBackStack() },
                )
            }
            composable(
                route = "record-edit/{formId}?recordId={recordId}&copyFromId={copyFromId}",
                arguments = listOf(
                    navArgument("formId") { type = NavType.StringType },
                    navArgument("recordId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("copyFromId") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                val formId = entry.arguments?.getString("formId").orEmpty()
                val recordId = entry.arguments?.getString("recordId")?.takeIf { it.isNotBlank() }
                val copyFromId = entry.arguments?.getString("copyFromId")?.takeIf { it.isNotBlank() }
                val scope = rememberCoroutineScope()
                RecordEditScreen(
                    formId = formId,
                    recordId = recordId,
                    copyFromId = copyFromId,
                    onBack = { nav.popBackStack() },
                    onSaved = { savedId, isNew ->
                        if (isNew) {
                            // PRD v1.2 5.4.2: after creating a record (FAB, home quick-add, copy,
                            // reminder...) always land on the form detail and locate/highlight it.
                            highlightTarget = RecordHighlight(formId, savedId)
                            val previous = nav.previousBackStackEntry
                            val fromOwnFormDetail = previous?.destination?.route == "form/{formId}" &&
                                previous.arguments?.getString("formId") == formId
                            if (fromOwnFormDetail) {
                                // The form detail page (and its filters) is already beneath the
                                // editor: simply return to it.
                                nav.popBackStack()
                            } else {
                                // Quick-add / reminder entry without a form detail beneath:
                                // replace the record editor with the form detail so pressing back
                                // never returns to a stale editor.
                                nav.navigate("form/${enc(formId)}") {
                                    popUpTo(entry.destination.id) { inclusive = true }
                                    launchSingleTop = true
                                }
                            }
                        } else {
                            nav.navigate("record/${enc(formId)}/${enc(savedId)}") {
                                popUpTo("form/${enc(formId)}") { inclusive = false }
                                launchSingleTop = true
                            }
                        }
                    },
                    onOpenDrugs = {
                        nav.navigate("drugs/${enc(formId)}?returnToRecord=1") {
                            popUpTo(entry.destination.id) { inclusive = true }
                        }
                    },
                    onOpenProjectEdit = { keyId ->
                        scope.launch {
                            val project = runCatching { HealthApp.instance.repository.getKey(keyId) }.getOrNull()
                            val route = if (project?.type == KeyTypes.EXTENSION) {
                                "extension-edit/${enc(formId)}?keyId=${enc(keyId)}"
                            } else {
                                "key-edit/${enc(formId)}?keyId=${enc(keyId)}"
                            }
                            // The record page is left (draft discarded) and re-opened fresh
                            // after the project edit: edit mode restores saved values, new/copy
                            // mode starts a new record without the previous draft.
                            projectEditReturnRoute = "record-edit/${enc(formId)}" +
                                (recordId?.let { "?recordId=${enc(it)}" } ?: "")
                            nav.navigate(route) {
                                popUpTo(entry.destination.id) { inclusive = true }
                            }
                        }
                    },
                )
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
