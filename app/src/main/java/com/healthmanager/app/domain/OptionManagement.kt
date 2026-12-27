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
                    if (optionId.isNotBlank()) counts[optionId] = (counts[optionId] ?: 0) + 1
                }
                KeyTypes.MULTI_SELECT -> {
                    val array = element as? JsonArray ?: return@forEach
                    array.mapNotNull { item -> (item as? JsonPrimitive)?.contentOrNull }
                        .filter { it.isNotBlank() }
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
