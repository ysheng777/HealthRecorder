package com.healthmanager.app.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 基础单选/多选项目的选项编辑规则（PRD v1.3.1 增补）：
 * - 启用选项可上移/下移调整顺序（跳过已停用选项；已停用选项保持原位，恢复后回到原位置）；
 * - 未被历史记录使用的选项可删除；已被记录引用的选项不可永久删除（只能停用/恢复），
 *   以保护历史记录与趋势/搜索的可解释性。
 *
 * 纯逻辑，供 ViewModel 与仓库保存校验共用，便于单测。
 */
object OptionManagement {
    /** PRD v1.3.1：每个单选/多选项目最多 200 个选项（含已停用与草稿项）。 */
    const val MAX_OPTIONS = 200

    /** 选项名称最大长度（与项目编辑页、记录页新增入口一致）。 */
    const val MAX_OPTION_LABEL_LENGTH = 20

    /** 选项数量超过上限时的统一提示；未超过返回 null。 */
    fun optionCountError(count: Int): String? =
        if (count > MAX_OPTIONS) "每个项目最多 $MAX_OPTIONS 个选项" else null

    /**
     * 记录页新增选项时的名称基本校验（空/长度/控制字符；去首尾空格后判断）。
     * 返回错误文案或 null；重名与已停用同名由 [optionNameConflict] 在读取现有选项后判断。
     */
    fun validateOptionName(raw: String): String? {
        val label = raw.trim()
        if (label.isEmpty()) return "请输入选项名称"
        if (label.length > MAX_OPTION_LABEL_LENGTH) return "选项名称最多 $MAX_OPTION_LABEL_LENGTH 个字符"
        if (raw.contains('\n') || raw.contains('\r') || Naming.hasControlChars(raw)) {
            return "选项名称不能包含换行或控制字符"
        }
        return null
    }

    /**
     * 记录页新增选项时的同名冲突判定（PRD 6.7；重名比较忽略首尾空格与英文大小写）：
     * - 存在同名且已停用的选项 → 提示先在项目编辑中恢复；
     * - 存在同名且启用的选项 → 提示已有同名选项；
     * - 无同名（或名称空白）→ null。
     *
     * 已停用优先于启用：历史数据若同时存在启用/停用同名项，仍引导用户去恢复，
     * 与「重名包含已停用项」的选项编辑规则保持一致。
     */
    fun optionNameConflict(rawLabel: String, existing: List<OptionDraft>): String? {
        val label = rawLabel.trim()
        if (label.isEmpty()) return null
        val sameName = existing.filter { it.label.trim().equals(label, ignoreCase = true) }
        if (sameName.isEmpty()) return null
        if (sameName.any { it.disabled }) return "该选项已停用，请在项目编辑中恢复"
        return "已有同名选项"
    }

    /**
     * 校验写入项目时传入的选项 ID 语义（L1/L4，采用「保留任意非空 ID」语义）：
     * - 空字符串 `""`：由仓库生成新 UUID，不参与重复/冲突校验；
     * - 非空 ID 必须唯一（重复报错）；
 * - 非空 ID 不得与其他项目的选项 ID 冲突（全局唯一）；
     * - 仅空白但非空的 ID（如 `" "`）只允许作为本项目旧 ID 保留（兼容旧数据/导入），
     *   作为新 ID 视为非法；
     * - 其他任意非空 ID（含 `" o1 "`）按原样保留，不改写、不 trim。
     *
     * 返回统一的用户可见错误文案或 null（不泄露内部细节）。
     */
    fun validateOptionIds(
        requestedIds: List<String>,
        previousIds: Set<String>,
        otherKeyIds: Set<String>,
    ): String? {
        val seen = HashSet<String>()
        for (id in requestedIds) {
            if (id.isEmpty()) continue
            if (!seen.add(id)) return OPTION_ID_ERROR
            if (id in otherKeyIds) return OPTION_ID_ERROR
            if (id !in previousIds && id.isBlank()) return OPTION_ID_ERROR
        }
        return null
    }

    private const val OPTION_ID_ERROR = "选项数据异常，请重试"

    /**
     * 将 [optionId] 对应的启用选项上移或下移一位，跳过相邻的已停用选项。
     * 边界处、未知 ID、已停用选项或列表无变化时返回原列表。
     */
    fun moveEnabled(options: List<OptionDraft>, optionId: String, up: Boolean): List<OptionDraft> {
        val index = options.indexOfFirst { it.id == optionId }
        if (index !in options.indices) return options
        val current = options[index]
        if (current.disabled) return options
        val step = if (up) -1 else 1
        var target = index + step
        while (target in options.indices && options[target].disabled) {
            target += step
        }
        if (target !in options.indices) return options
        val mutable = options.toMutableList()
        mutable[index] = options[target]
        mutable[target] = current
        return mutable
    }

    /** 选项未被任何记录使用时才允许删除。 */
    fun canDeleteOption(usage: Int): Boolean = usage <= 0

    /**
     * 统计某单选/多选项目各选项被多少条记录引用：
     * - 单选：保存项 optionId 计 1 次；仅本次对象 `{"label":...}` 不计；
     * - 多选：同一条记录内同一 optionId 只计 1 次；仅本次对象不计。
     */
    fun countUsage(
        valuesJsonList: List<String>,
        keyId: String,
        keyType: String,
    ): Map<String, Int> {
        if (keyType != KeyTypes.SINGLE_SELECT && keyType != KeyTypes.MULTI_SELECT) return emptyMap()
        val counts = mutableMapOf<String, Int>()
        valuesJsonList.forEach { valuesJson ->
            val raw = RecordValues.rawObject(valuesJson) ?: return@forEach
            val element = raw[keyId] ?: return@forEach
            when (keyType) {
                KeyTypes.SINGLE_SELECT -> {
                    val optionId = (element as? JsonPrimitive)?.contentOrNull ?: return@forEach
                    // 保留任意非空 ID 语义：仅空字符串忽略；空白-only ID（如 " "）仍计入使用数，
                    // 与保存/删除校验、趋势统计的精确 ID 比较保持一致。
                    if (optionId.isNotEmpty()) counts[optionId] = (counts[optionId] ?: 0) + 1
                }
                KeyTypes.MULTI_SELECT -> {
                    val array = element as? JsonArray ?: return@forEach
                    array.mapNotNull { item -> (item as? JsonPrimitive)?.contentOrNull }
                        .filter { it.isNotEmpty() }
                        .toSet()
                        .forEach { optionId -> counts[optionId] = (counts[optionId] ?: 0) + 1 }
                }
            }
        }
        return counts
    }

    /** 删除被历史记录引用的选项时的统一错误文案；[usage] 为 0 时返回 null。 */
    fun deleteBlockedMessage(label: String, usage: Int): String? {
        if (usage <= 0) return null
        return "选项「$label」已被 $usage 条记录使用，不能删除；可改为停用"
    }
}
