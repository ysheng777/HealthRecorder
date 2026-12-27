package com.healthmanager.app.domain

import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

object RecordValues {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(values: Map<String, FieldValue>): String {
        val obj = buildJsonObject {
            values.forEach { (keyId, value) ->
                when (value) {
                    is FieldValue.Num -> put(keyId, value.value)
                    is FieldValue.Text -> put(keyId, value.value)
                    is FieldValue.DateTime -> put(keyId, value.value)
                    is FieldValue.Single -> {
                        if (value.isTemp) {
                            put(keyId, buildJsonObject { put("label", value.tempLabel.orEmpty()) })
                        } else {
                            put(keyId, value.optionId)
                        }
                    }
                    is FieldValue.Multi -> put(
                        keyId,
                        buildJsonArray {
                            value.optionIds.forEach { add(JsonPrimitive(it)) }
                            value.tempLabels.forEach { label ->
                                add(buildJsonObject { put("label", label) })
                            }
                        },
                    )
                    is FieldValue.Drugs -> put(
                        keyId,
                        buildJsonArray {
                            value.items.forEach { item ->
                                add(
                                    buildJsonObject {
                                        put("drugId", item.drugId)
                                        put("quantity", item.quantity)
                                    }
                                )
                            }
                        }
                    )
                    is FieldValue.Extension -> put(
                        keyId,
                        buildJsonArray {
                            value.rows.forEach { row ->
                                add(
                                    buildJsonObject {
                                        row.itemId?.takeIf { it.isNotEmpty() }?.let { put("itemId", it) }
                                        row.itemName?.takeIf { it.isNotEmpty() }?.let { put("itemName", it) }
                                        if (row.values.isNotEmpty()) {
                                            put(
                                                "values",
                                                buildJsonObject {
                                                    row.values.forEach { (fieldId, v) ->
                                                        encodeExtensionFieldValue(v)?.let { put(fieldId, it) }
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
            }
        }
        return obj.toString()
    }

    private fun encodeExtensionFieldValue(value: FieldValue): JsonElement? = when (value) {
        is FieldValue.Num -> JsonPrimitive(value.value)
        is FieldValue.Text -> if (value.value.isEmpty()) null else JsonPrimitive(value.value)
        is FieldValue.DateTime -> if (value.value.isEmpty()) null else JsonPrimitive(value.value)
        is FieldValue.Single -> when {
            value.isTemp -> buildJsonObject { put("label", value.tempLabel.orEmpty()) }
            value.optionId.isEmpty() -> null
            else -> JsonPrimitive(value.optionId)
        }
        is FieldValue.Multi -> {
            if (value.optionIds.isEmpty() && value.tempLabels.isEmpty()) null
            else buildJsonArray {
                value.optionIds.forEach { add(JsonPrimitive(it)) }
                value.tempLabels.forEach { add(buildJsonObject { put("label", it) }) }
            }
        }
        is FieldValue.Drugs -> null
        is FieldValue.Extension -> null
    }

    /**
     * 将单个值编码为备份/记录文档兼容的 JSON 值；空值返回 null。
     * 扩展行不应直接调用（由 [encode] 按行结构输出）。
     */
    fun encodeFieldValue(value: FieldValue): JsonElement? = when (value) {
        is FieldValue.Num -> JsonPrimitive(value.value)
        is FieldValue.Text -> if (value.value.isEmpty()) null else JsonPrimitive(value.value)
        is FieldValue.DateTime -> if (value.value.isEmpty()) null else JsonPrimitive(value.value)
        is FieldValue.Single -> when {
            value.isTemp -> buildJsonObject { put("label", value.tempLabel.orEmpty()) }
            value.optionId.isEmpty() -> null
            else -> JsonPrimitive(value.optionId)
        }
        is FieldValue.Multi -> {
            if (value.optionIds.isEmpty() && value.tempLabels.isEmpty()) null
            else buildJsonArray {
                value.optionIds.forEach { add(JsonPrimitive(it)) }
                value.tempLabels.forEach { add(buildJsonObject { put("label", it) }) }
            }
        }
        is FieldValue.Drugs -> buildJsonArray {
            value.items.forEach { item ->
                add(
                    buildJsonObject {
                        put("drugId", item.drugId)
                        put("quantity", item.quantity)
                    }
                )
            }
        }.takeIf { it.isNotEmpty() }
        is FieldValue.Extension -> null
    }

    fun decode(valuesJson: String, keys: List<KeyEntity>): Map<String, FieldValue> {
        val raw = runCatching { json.parseToJsonElement(valuesJson).jsonObject }.getOrNull()
            ?: return emptyMap()
        val result = linkedMapOf<String, FieldValue>()
        keys.forEach { key ->
            val element = raw[key.id] ?: return@forEach
            when (key.type) {
                KeyTypes.NUMBER -> {
                    val n = (element as? JsonPrimitive)?.doubleOrNull
                        ?: (element as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
                    if (n != null) result[key.id] = FieldValue.Num(n)
                }
                KeyTypes.TEXT -> {
                    val s = (element as? JsonPrimitive)?.contentOrNull
                    if (s != null) result[key.id] = FieldValue.Text(s)
                }
                KeyTypes.DATETIME -> {
                    val s = (element as? JsonPrimitive)?.contentOrNull
                    if (s != null) result[key.id] = FieldValue.DateTime(s)
                }
                KeyTypes.SINGLE_SELECT -> {
                    val s = (element as? JsonPrimitive)?.contentOrNull
                    val temp = (element as? JsonObject)?.get("label")
                        ?.let { (it as? JsonPrimitive)?.contentOrNull }
                    when {
                        s != null -> result[key.id] = FieldValue.Single(s)
                        !temp.isNullOrEmpty() -> result[key.id] = FieldValue.Single("", temp)
                    }
                }
                KeyTypes.MULTI_SELECT -> {
                    val arr = element as? JsonArray ?: return@forEach
                    val ids = ArrayList<String>()
                    val temps = ArrayList<String>()
                    arr.forEach { item ->
                        when (item) {
                            is JsonPrimitive -> item.contentOrNull?.let { ids.add(it) }
                            is JsonObject -> (item["label"] as? JsonPrimitive)?.contentOrNull
                                ?.takeIf { it.isNotEmpty() }?.let { temps.add(it) }
                            else -> Unit
                        }
                    }
                    if (ids.isNotEmpty() || temps.isNotEmpty()) {
                        result[key.id] = FieldValue.Multi(ids, temps)
                    }
                }
                KeyTypes.DRUG_ITEMS -> {
                    val arr = element as? JsonArray ?: return@forEach
                    val items = arr.mapNotNull { item ->
                        val o = item as? JsonObject ?: return@mapNotNull null
                        val drugId = o["drugId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        val qty = o["quantity"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                        DrugItemValue(
                            drugId = drugId,
                            quantity = qty,
                            drugName = o["drugName"]?.jsonPrimitive?.contentOrNull,
                            unit = o["unit"]?.jsonPrimitive?.contentOrNull,
                        )
                    }
                    if (items.isNotEmpty()) result[key.id] = FieldValue.Drugs(items)
                }
                KeyTypes.EXTENSION -> {
                    val arr = element as? JsonArray ?: return@forEach
                    val snapshot = ExtensionLogic.snapshotOf(key) ?: return@forEach
                    val fieldById = snapshot.fields.associateBy { it.id }
                    val rows = arr.mapNotNull { item ->
                        val o = item as? JsonObject ?: return@mapNotNull null
                        val itemId = o["itemId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
                        val itemName = o["itemName"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
                        val valuesObj = o["values"] as? JsonObject
                        val values = linkedMapOf<String, FieldValue>()
                        valuesObj?.forEach { (fieldId, raw) ->
                            val field = fieldById[fieldId] ?: return@forEach
                            if (field.kind == ExtensionKinds.DICTIONARY) return@forEach
                            decodeExtensionFieldValue(field, raw)?.let { values[fieldId] = it }
                        }
                        ExtensionRowValue(itemId = itemId, itemName = itemName, values = values)
                    }.filterNot { ExtensionLogic.isBlankRow(it) }
                    if (rows.isNotEmpty()) result[key.id] = FieldValue.Extension(rows)
                }
            }
        }
        return result
    }

    private fun decodeExtensionFieldValue(field: ExtensionField, element: JsonElement): FieldValue? = when (field.kind) {
        ExtensionKinds.NUMBER -> (element as? JsonPrimitive)?.doubleOrNull?.let { FieldValue.Num(it) }
        ExtensionKinds.TEXT -> (element as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { FieldValue.Text(it) }
        ExtensionKinds.DATETIME -> (element as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { FieldValue.DateTime(it) }
        ExtensionKinds.SINGLE_SELECT -> (element as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { FieldValue.Single(it) }
        ExtensionKinds.MULTI_SELECT -> {
            val arr = element as? JsonArray ?: return null
            val ids = arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter { it.isNotEmpty() }
            if (ids.isEmpty()) null else FieldValue.Multi(ids)
        }
        else -> null
    }

    fun rawObject(valuesJson: String): JsonObject? =
        runCatching { json.parseToJsonElement(valuesJson).jsonObject }.getOrNull()

    fun drugItems(valuesJson: String, drugKeyId: String?): List<DrugItemValue> {
        if (drugKeyId == null) return emptyList()
        val obj = rawObject(valuesJson) ?: return emptyList()
        val arr = obj[drugKeyId] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { item ->
            val o = item as? JsonObject ?: return@mapNotNull null
            val drugId = o["drugId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val qty = o["quantity"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val name = o["drugName"]?.jsonPrimitive?.contentOrNull
            val unit = o["unit"]?.jsonPrimitive?.contentOrNull
            DrugItemValue(drugId, qty, name, unit)
        }
    }

    /**
     * Convert stored values to the export/record-document shape: drug items gain
     * resolved drugName/unit. Other values are copied as-is.
     */
    fun enrichForExport(
        valuesJson: String,
        keys: List<KeyEntity>,
        drugs: List<DrugEntity>,
    ): JsonObject {
        val raw = rawObject(valuesJson) ?: return JsonObject(emptyMap())
        val drugById = drugs.associateBy { it.id }
        val drugKeyIds = keys.filter { it.type == KeyTypes.DRUG_ITEMS }.map { it.id }.toSet()
        return buildJsonObject {
            raw.forEach { (keyId, value) ->
                if (keyId in drugKeyIds && value is JsonArray) {
                    put(
                        keyId,
                        buildJsonArray {
                            value.forEach { item ->
                                val o = item as? JsonObject ?: return@forEach
                                val drugId = o["drugId"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                                val qty = o["quantity"]?.jsonPrimitive?.doubleOrNull ?: return@forEach
                                val drug = drugById[drugId]
                                add(
                                    buildJsonObject {
                                        put("drugId", drugId)
                                        if (drug != null) put("drugName", drug.name)
                                        put("quantity", qty)
                                        if (drug != null) put("unit", drug.unit)
                                    }
                                )
                            }
                        }
                    )
                } else {
                    put(keyId, value)
                }
            }
        }
    }
}
