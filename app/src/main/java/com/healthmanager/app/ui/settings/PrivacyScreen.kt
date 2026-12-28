package com.healthmanager.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.healthmanager.app.BuildConfig
import com.healthmanager.app.ui.components.BackIconButton
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.SecondaryText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyScreen(onBack: () -> Unit) {
    Scaffold(
        containerColor = PageBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFFF8FBFA), titleContentColor = MainText),
                navigationIcon = { BackIconButton(onBack) },
                title = { Text("隐私与数据说明") },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(PaddingValues(horizontal = 18.dp, vertical = 12.dp)),
        ) {
            Section("离线、账号与联网", listOf(
                "核心功能（记录、趋势、提醒、备份、导出）离线可用；不需要账号，不包含广告、统计或推送 SDK。",
                "联网仅用于你主动触发的「检查更新」：访问 GitHub 获取最新正式版信息、下载安装包与校验文件；不会上传健康数据、账号或使用统计。",
                "不收集可识别个人身份的信息；健康数据仅保存在本机。",
            ))
            Section("本地数据与生命周期", listOf(
                "全部业务数据保存在应用私有目录中；卸载应用、系统「清除数据」或恢复出厂设置会删除全部数据且不可恢复。",
                "系统自动云备份已关闭；请通过「设置 → 导出全部备份」定期备份。",
            "应用不提供回收站、历史版本或撤销删除；删除表单、项目、记录、组合前会二次确认。",
            ))
            Section("权限用途", listOf(
                "通知权限：发送用药/测量提醒；拒绝后仍可保存提醒，但可能不显示通知。",
                "精确闹钟权限（Android 12+）：尽量准时提醒；未开启时降级调度，提醒可能延迟。",
                "开机广播：设备重启后恢复提醒调度。",
                "系统闹钟写入（SET_ALARM，普通权限）：仅在用户点击「写入手机闹钟」时打开系统时钟 App 并预填时间、重复与标签；应用不读取、不修改、不删除其他闹钟，也不自动同步系统闹钟。",
                "网络权限（INTERNET）：仅用于检查更新与下载安装包；无运行时弹窗，不用于其他功能。",
                "安装未知应用（REQUEST_INSTALL_PACKAGES）：仅用于打开系统安装器安装你主动下载的更新包；需在系统设置中允许本应用；应用不会静默安装，最终由系统确认。",
                "不申请存储、位置、通讯录、相机、麦克风、日历等权限；导入导出使用系统文件选择器（SAF）。",
            ))
            Section("检查更新与安装包", listOf(
                "仅在你点击「检查更新」或「下载并安装」时访问 GitHub；仅 HTTPS，仅访问 GitHub 相关域名；不发送健康数据、账号、设备标识或使用统计。",
                "下载完成后会校验安装包大小、SHA-256、包名、版本号与签名证书，并由系统安装器确认安装；应用不会静默安装。",
                "更新检查不自动进行，也不在后台运行；取消下载或离开页面会停止下载并清理未完成文件。",
                "调试包与正式版包名不同，不能互相覆盖；请按当前安装包类型更新。",
            ))
            Section("导出与备份风险", listOf(
                "Excel 与 JSON 导出文件均为明文，包含健康数据；请妥善保管，不要随意发送给不可信的人。",
                "通过系统文件选择器保存到云盘/同步目录，或导出后自行分享，会使文件离开本机并由相应服务存储或同步；应用无法控制第三方服务的隐私保护。",
                "完整备份导入会覆盖当前全部数据且不可恢复，覆盖前请先导出当前备份。",
                "本应用不提供加密备份、应用锁或数据库加密；数据保护依赖系统应用沙箱与设备锁屏。",
            ))
            Section("通知与屏幕隐私", listOf(
                "提醒名称与表单名称可能显示在通知栏、锁屏或最近任务缩略图中；应用不设置截屏限制。",
                "建议使用不含敏感药品信息的提醒名称，并在系统设置中开启“隐藏敏感通知内容”。",
            ))
            Section("医疗免责声明", listOf(
                "本应用仅用于个人健康数据的记录与管理，不能替代专业医疗意见、诊断或治疗。",
                "应用不内置真实药品名称或剂量推荐，不提供用药建议、剂量计算、药物相互作用提醒或紧急提示；所有药物、剂量与健康数值均由用户自行维护和填写。",
                "若出现不适或紧急情况，请及时咨询医生或就医。",
            ))
            Section("版本与许可", listOf(
                "健康管理 V${BuildConfig.VERSION_NAME}。",
                "开源组件：AndroidX、Jetpack Compose、Room、Kotlin、Kotlinx Serialization、DataStore（Apache 2.0 / 其他兼容许可）。",
            ))
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Section(title: String, paragraphs: List<String>) {
    Text(
        title,
        style = MaterialTheme.typography.titleMedium,
        color = PrimaryDark,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
    )
    paragraphs.forEach { p ->
        Text(
            "• $p",
            style = MaterialTheme.typography.bodyMedium,
            color = MainText,
            modifier = Modifier.padding(bottom = 6.dp),
        )
    }
    Text(
        "",
        style = MaterialTheme.typography.bodySmall,
        color = SecondaryText,
    )
}
