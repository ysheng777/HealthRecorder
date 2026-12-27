package com.healthmanager.app.domain

import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 记录文档 v2 投影（PRD v1.3 第 12 章/附录 F）：不落库、不做后台同步；
 * 供未来后台对接与格式验收使用。`fields` 排除药品明细与扩展项目；
 * 扩展项目进入 `extensionDetails`，药品明细保持 `drugItems`。
 */
object RecordDocumentBuilder {
    fun build(
        form: FormEntity,
        record: RecordEntity,
        keys: List<KeyEntity>,
        options: List<OptionEntity>,
        drugs: List<DrugEntity>,
        items: List<ProjectItemEntity>,
    ): JsonObject {
        val values = RecordValues.decode(record.valuesJson, keys)
        val drugKey = keys.firstOrNull { it.type == KeyTypes.DRUG_ITEMS }
        val extensionKeys = keys.filter { it.type == KeyTypes.EXTENSION }
        val effective = RecordFormat.effectiveTimeMs(record, form.timeKeyId)
        val itemsByKey = items.groupBy { it.projectId }

        val fields = buildJsonObject {
            keys.filter { it.type != KeyTypes.DRUG_ITEMS && it.type != KeyTypes.EXTENSION }
                .forEach { key ->
                    val value = values[key.id] ?: return@forEach
                    // 多选保存项按当前选项顺序输出并过滤未知项，与 JSON 备份/Excel 口径一致（PRD v1.3 12.3）。
                    val normalized = if (key.type == KeyTypes.MULTI_SELECT) {
                        orderMultiForDocument(key.id, value, options) ?: return@forEach
                    } else {
                        value
                    }
                    val encoded = RecordValues.encodeFieldValue(normalized) ?: return@forEach
                    put(key.id, encoded)
                }
        }

        val drugItems = buildJsonArray {
            if (drugKey != null) {
                val drugById = drugs.associateBy { it.id }
                val value = values[drugKey.id] as? FieldValue.Drugs
                value?.items?.forEachIndexed { index, item ->
                    val drug = drugById[item.drugId]
                    if (drug != null) {
                        add(
                            buildJsonObject {
                                put("position", index + 1)
                                put("drugId", item.drugId)
                                put("drugName", drug.name)
                                put("quantity", item.quantity)
                                put("unit", drug.unit)
                            }
                        )
                    }
                }
            }
        }

        val extensionDetails = buildJsonArray {
            for (key in extensionKeys) {
                val value = values[key.id] as? FieldValue.Extension ?: continue
                val rows = value.rows.filterNot { ExtensionLogic.isBlankRow(it) }
                if (rows.isEmpty()) continue
                val snapshot = ExtensionLogic.snapshotOf(key) ?: continue
                val projectItems = itemsByKey[key.id].orEmpty()
                val itemById = projectItems.associateBy { it.id }
                add(
                    buildJsonObject {
                        put("projectId", key.id)
                        put("projectName", key.name)
                        put("typeId", snapshot.typeId)
                        put("typeName", snapshot.typeName)
                        put("typeVersion", snapshot.typeVersion)
                        put("variableRows", snapshot.variableRows)
                        put(
                            "fields",
                            buildJsonArray {
                                snapshot.fields.forEach { field ->
                                    add(
                                        buildJsonObject {
                                            put("fieldId", field.id)
                                            put("label", field.label)
                                            put("kind", field.kind)
                                            put("required", field.required)
                                            field.unit?.takeIf { it.isNotBlank() }?.let { put("unit", it) }
                                            field.min?.let { put("min", it) }
                                            field.max?.let { put("max", it) }
                                            field.multiline?.let { put("multiline", it) }
                                            field.options?.takeIf { it.isNotEmpty() }?.let { opts ->
                                                put(
                                                    "options",
                                                    buildJsonArray {
                                                        opts.forEach { opt ->
                                                            add(
                                                                buildJsonObject {
                                                                    put("optionId", opt.id)
                                                                    put("label", opt.label)
                                                                }
                                                            )
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    )
                                }
                            },
                        )
                        put(
                            "rows",
                            buildJsonArray {
                                rows.forEachIndexed { index, row ->
                                    add(
                                        buildJsonObject {
                                            put("position", index + 1)
                                            row.itemId?.let { id ->
                                                put("itemId", id)
                                                itemById[id]?.let { put("itemName", it.name) }
                                            }
                                            if (row.itemId == null) {
                                                row.itemName?.takeIf { it.isNotBlank() }?.let { put("itemName", it) }
                                            }
                                            put("temp", row.itemId == null && !row.itemName.isNullOrBlank())
                                            if (row.values.isNotEmpty()) {
                                                put(
                                                    "values",
                                                    buildJsonObject {
                                                        row.values.forEach { (fieldId, fieldValue) ->
                                                            RecordValues.encodeFieldValue(fieldValue)?.let { put(fieldId, it) }
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    )
                                }
                            },
                        )
                    }
                )
            }
        }

        return buildJsonObject {
            put("recordId", record.id)
            put("formId", form.id)
            put("formName", form.name)
            put("effectiveTime", TimeUtils.isoMillis(effective))
            put("createdAt", TimeUtils.isoMillis(record.createdAt))
            put("updatedAt", TimeUtils.isoMillis(record.updatedAt))
            put("fields", fields)
            if (drugKey != null) put("drugDetailProjectId", drugKey.id) else put("drugDetailProjectId", JsonNull)
            put("drugItems", drugItems)
            put("extensionDetails", extensionDetails)
        }
    }

    /**
     * 多选保存项按传入 options 中该项目的当前顺序输出：已不存在的保存项 ID 被过滤
     * （与备份/Excel 一致），临时项按原顺序追加在后；单选保持原值输出。
     */
    private fun orderMultiForDocument(
        keyId: String,
        value: FieldValue,
        options: List<OptionEntity>,
    ): FieldValue.Multi? {
        val multi = value as? FieldValue.Multi ?: return null
        val chosen = multi.optionIds.toSet()
        val ordered = options.filter { it.keyId == keyId && it.id in chosen }.map { it.id }
        if (ordered.isEmpty() && multi.tempLabels.isEmpty()) return null
        return FieldValue.Multi(ordered, multi.tempLabels)
    }
}
