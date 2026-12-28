package com.healthmanager.app.ui.home

import android.app.Application
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.HealthRepository
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.domain.RecordFormat
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.ui.components.EmptyState
import com.healthmanager.app.ui.components.FormIconBadge
import com.healthmanager.app.ui.components.OnResume
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

data class HomeFormCard(
    val form: FormEntity,
    val recordCount: Int,
    val latestMs: Long?,
    val hasUsableKeys: Boolean,
)

data class HomeUiState(
    val loading: Boolean = true,
    val cards: List<HomeFormCard> = emptyList(),
)

class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val repo: HealthRepository = HealthApp.instance.repository
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            runCatching {
                val forms = repo.getAllForms()
                val allRecords = repo.getAllRecords()
                val cards = forms.map { form ->
                    val keys = repo.getKeys(form.id)
                    val recs = allRecords.filter { it.formId == form.id }
                    val latest = recs.maxOfOrNull { RecordFormat.effectiveTimeMs(it, form.timeKeyId) }
                    HomeFormCard(
                        form = form,
                        recordCount = recs.size,
                        latestMs = latest,
                        hasUsableKeys = keys.any { it.id != form.timeKeyId },
                    )
                }
                _state.value = HomeUiState(loading = false, cards = cards)
            }.onFailure {
                _state.value = HomeUiState(loading = false, cards = emptyList())
            }
        }
    }
}

@Composable
fun HomeScreen(
    onOpenForm: (String) -> Unit,
    onQuickAdd: (String) -> Unit,
    onAddForm: () -> Unit,
    onManageKeys: (String) -> Unit,
) {
    val vm: HomeViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    OnResume { vm.refresh() }
    var unusableForm by remember { mutableStateOf<HomeFormCard?>(null) }

    Scaffold(
        containerColor = PageBg,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(listOf(Color(0xFFF9FCFB), PageBg))
                    )
                    .statusBarsPadding()
                    .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
            ) {
                Column {
                    Text(
                        text = TimeUtils.greetingDate(),
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryText,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "健康管理",
                                style = MaterialTheme.typography.headlineMedium,
                                color = MainText,
                            )
                            Text(
                                text = "把每天的健康，认真记下来",
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText,
                            )
                        }
                        IconButton(onClick = onAddForm) {
                            Icon(Icons.Filled.Add, contentDescription = "添加表单", tint = PrimaryDark)
                        }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "我的表单",
                        style = MaterialTheme.typography.titleMedium,
                        color = MainText,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${state.cards.size} 个", style = MaterialTheme.typography.bodySmall, color = SecondaryText)
                }
            }
            if (!state.loading && state.cards.isEmpty()) {
                item {
                    EmptyState(
                        title = "还没有表单",
                        message = "添加一个表单，开始记录血压、用药或你关心的健康数据。",
                        buttonText = "添加表单",
                        onButton = onAddForm,
                    )
                }
            }
            items(state.cards, key = { it.form.id }) { card ->
                HomeFormRow(
                    card = card,
                    onOpen = { onOpenForm(card.form.id) },
                    onQuickAdd = {
                        if (card.hasUsableKeys) onQuickAdd(card.form.id) else unusableForm = card
                    },
                )
            }
            item {
                Card(
                    onClick = onAddForm,
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFF7FBFA)),
                    border = BorderStroke(1.dp, DividerColor),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(PrimarySoft),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, tint = Primary, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("添加表单", style = MaterialTheme.typography.titleSmall, color = MainText)
                Text("自定义项目与记录内容，像搭积木一样", style = MaterialTheme.typography.bodySmall, color = SecondaryText)
                        }
                    }
                }
            }
            item {
                Spacer(Modifier.height(4.dp))
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFF7FBFA)),
                    border = BorderStroke(1.dp, DividerColor),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = PrimaryDark, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text("数据只保存在这台手机里", style = MaterialTheme.typography.labelMedium, color = PrimaryDark)
                            Text(
                                "无需账号；仅手动检查更新时联网；卸载前请到『设置』导出备份",
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText,
                            )
                        }
                    }
                }
            }
        }
    }

    unusableForm?.let { card ->
        AlertDialog(
            onDismissRequest = { unusableForm = null },
            title = { Text("暂时不能记一笔") },
            text = { Text("该表单还没有可用于记录的项目，请先添加项目。") },
            confirmButton = {
                TextButton(onClick = {
                    unusableForm = null
                    onManageKeys(card.form.id)
        }) { Text("去添加项目") }
            },
            dismissButton = { TextButton(onClick = { unusableForm = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun HomeFormRow(
    card: HomeFormCard,
    onOpen: () -> Unit,
    onQuickAdd: () -> Unit,
) {
    Card(
        onClick = onOpen,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = CardBg),
        border = BorderStroke(1.dp, DividerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FormIconBadge(card.form.icon, size = 42)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        card.form.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MainText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (card.form.presetType == null) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "自定义",
                            style = MaterialTheme.typography.labelSmall,
                            color = PrimaryDark,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(PrimarySoft)
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                val meta = if (card.recordCount == 0) "暂无记录" else {
                    val latestText = card.latestMs?.let { ms ->
                        val nowYear = Instant.now().atZone(ZoneId.systemDefault()).year
                        val year = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).year
                        val pattern = if (year == nowYear) TimeUtils.DISPLAY_MMDD_HHMM else TimeUtils.DISPLAY
                        "最近 " + Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(pattern)
                    } ?: ""
                    "共 ${card.recordCount} 条记录" + if (latestText.isNotBlank()) " · $latestText" else ""
                }
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onQuickAdd) {
                Icon(Icons.Filled.Add, contentDescription = "记一笔", tint = Primary)
            }
        }
    }
}
