package com.healthmanager.app.trends

import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.domain.ExtensionCodec
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionSnapshot
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.PresetTypes
import com.healthmanager.app.domain.RecordValues
import com.healthmanager.app.domain.TrendCalculator
import com.healthmanager.app.domain.TrendCalculator.TrendScope
import com.healthmanager.app.domain.TrendChartType
import com.healthmanager.app.domain.TrendRange
import com.healthmanager.app.ui.trends.TrendSelection
import com.healthmanager.app.ui.trends.TrendSessionMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * Tests for the pure session-memory rules of the Trends tab (PRD 5.5.1 memory matrix,
 * T01/T05): current form, time range, per-form chart type and per-form metric/dimension
 * memories, default form fallback, and pruning of invalid memories when data changes.
 */
class TrendSessionMemoryTest {

    private val today: LocalDate = LocalDate.of(2026, 12, 26)

    private val time = key("t", KeyTypes.DATETIME, position = 0)
    private val high = key("high", KeyTypes.NUMBER, unit = "mmHg", position = 1)
    private val low = key("low", KeyTypes.NUMBER, unit = "mmHg", position = 2)
    private val pulse = key("pulse", KeyTypes.NUMBER, unit = "次/分", position = 3)
    private val selKey = key("sel", KeyTypes.SINGLE_SELECT, position = 4)
    private val selKey2 = key("sel2", KeyTypes.SINGLE_SELECT, position = 5)
    private val drugKey = key("drugs", KeyTypes.DRUG_ITEMS, position = 6)
    private val opt1 = option("o1", keyId = "sel", position = 0)
    private val opt2 = option("o2", keyId = "sel", position = 1)
    private val opt3 = option("o3", keyId = "sel2", position = 0)
    private val drug1 = drug("d1", position = 0)

    private fun form(
        id: String,
        name: String = id,
        presetType: String? = null,
        position: Int = 0,
        timeKeyId: String? = "t",
    ) = FormEntity(
        id = id,
        name = name,
        icon = "form",
        presetType = presetType,
        timeKeyId = timeKeyId,
        position = position,
        createdAt = 0L,
        updatedAt = 0L,
    )

    private fun key(
        id: String,
        type: String = KeyTypes.NUMBER,
        unit: String? = null,
        position: Int = 0,
    ) = KeyEntity(
        id = id,
        formId = "f",
        name = id,
        type = type,
        unit = unit,
        position = position,
    )

    private fun option(id: String, keyId: String = "sel", position: Int = 0, disabled: Boolean = false) =
        OptionEntity(id = id, keyId = keyId, label = id, disabled = disabled, position = position)

    private fun drug(id: String, position: Int = 0, disabled: Boolean = false) =
        DrugEntity(id = id, formId = "f", name = id, unit = "片", defaultQuantity = null, disabled = disabled, position = position)

    private fun extensionKey(
        id: String,
        position: Int,
        withDictionary: Boolean = true,
    ): KeyEntity {
        val fields = if (withDictionary) {
            listOf(
                ExtensionField(id = "f-name", label = "名称", kind = ExtensionKinds.DICTIONARY),
                ExtensionField(id = "f-qty", label = "数量", kind = ExtensionKinds.NUMBER, unit = "份"),
            )
        } else {
            listOf(ExtensionField(id = "f-note", label = "备注", kind = ExtensionKinds.TEXT))
        }
        val snapshot = ExtensionSnapshot(
            typeId = "type-dish",
            typeName = "菜品明细",
            typeVersion = 1,
            variableRows = true,
            fields = fields,
            addMode = "save",
        )
        return KeyEntity(
            id = id,
            formId = "f",
            name = id,
            type = KeyTypes.EXTENSION,
            addMode = "save",
            extensionJson = ExtensionCodec.encodeSnapshotForDb(snapshot, "save"),
            position = position,
        )
    }

    private fun item(id: String, projectId: String, position: Int = 0, disabled: Boolean = false) =
        ProjectItemEntity(id = id, projectId = projectId, name = id, disabled = disabled, position = position)

    private fun tempRecord(id: String, keyId: String, label: String, date: String = "2026-12-20T08:00:00+08:00") =
        RecordEntity(
            id = id,
            formId = "f",
            valuesJson = RecordValues.encode(
                linkedMapOf(
                    "t" to FieldValue.DateTime(date),
                    keyId to FieldValue.Single("", label),
                )
            ),
            createdAt = 0L,
            updatedAt = 0L,
        )

    private fun scope(
        keys: List<KeyEntity> = emptyList(),
        options: List<OptionEntity> = emptyList(),
        drugs: List<DrugEntity> = emptyList(),
        projectItems: List<ProjectItemEntity> = emptyList(),
        records: List<RecordEntity> = emptyList(),
    ) = TrendScope(
        records = records,
        keys = keys,
        options = options,
        drugs = drugs,
        timeKeyId = "t",
        zone = ZoneId.of("Asia/Shanghai"),
        today = today,
        projectItems = projectItems,
    )

    private fun normalize(
        current: TrendSelection,
        forms: List<FormEntity>,
        counts: Map<String, Int> = emptyMap(),
        scopes: Map<String, TrendScope> = emptyMap(),
    ): TrendSelection = TrendSessionMemory.normalize(current, forms, counts) { candidate ->
        scopes[candidate.id] ?: scope()
    }

    @Test
    fun `first entry picks the default form and stores no default chart metric or dimension`() {
        val f1 = form("f1", "自定义1", position = 0)
        val f2 = form("f2", "血压记录", PresetTypes.BLOOD_PRESSURE, position = 1)
        val f3 = form("f3", "自定义2", position = 2)
        val scopes = mapOf(
            "f2" to scope(listOf(time, high, low, selKey), options = listOf(opt1)),
            "f3" to scope(listOf(time, high, low, selKey), options = listOf(opt1)),
        )

        // Forms are passed out of order; the default is the first form (in position order) with records.
        val next = normalize(TrendSelection(), listOf(f3, f2, f1), mapOf("f3" to 2), scopes)
        assertEquals("f3", next.formId)
        assertEquals(TrendRange.LAST_30, next.range)
        // Defaults (chart type / metrics / dimension) are resolved dynamically, never stored.
        assertTrue(next.chartByForm.isEmpty())
        assertTrue(next.numericByForm.isEmpty())
        assertTrue(next.dimensionByForm.isEmpty())
    }

    @Test
    fun `without records the default form prefers the blood pressure preset then the first form`() {
        val f1 = form("f1", "自定义1", position = 0)
        val f2 = form("f2", "血压记录", PresetTypes.BLOOD_PRESSURE, position = 1)
        assertEquals("f2", normalize(TrendSelection(), listOf(f2, f1)).formId)
        assertEquals("f1", normalize(TrendSelection(), listOf(f2, f1), mapOf("f1" to 1)).formId)
        assertEquals("f1", normalize(TrendSelection(), listOf(f1, form("f3", "自定义2", position = 2))).formId)
    }

    @Test
    fun `remembered form and time range are kept while valid`() {
        val f1 = form("f1", position = 0)
        val f2 = form("f2", position = 1)
        val current = TrendSelection(formId = "f1", range = TrendRange.LAST_90)
        val next = normalize(current, listOf(f2, f1), mapOf("f2" to 5))
        assertEquals("f1", next.formId)
        assertEquals(TrendRange.LAST_90, next.range)
        assertEquals(current, next)
    }

    @Test
    fun `deleted remembered form falls back to default and its memories are pruned`() {
        val f1 = form("f1", position = 0)
        val f2 = form("f2", position = 1)
        val f3 = form("f3", position = 2)
        val f2Scope = scope(
            keys = listOf(time, high, low, selKey, drugKey),
            options = listOf(opt1),
            drugs = listOf(drug1),
        )
        val current = TrendSelection(
            formId = "gone",
            range = TrendRange.LAST_7,
            chartByForm = mapOf("gone" to TrendChartType.NUMERIC, "f2" to TrendChartType.DISTRIBUTION),
            numericByForm = mapOf("gone" to listOf("high"), "f2" to listOf("high", "low")),
            dimensionByForm = mapOf("gone" to "sel", "f2" to "sel"),
        )
        val next = normalize(current, listOf(f1, f2, f3), mapOf("f2" to 3), mapOf("f2" to f2Scope))

        assertEquals("f2", next.formId)
        assertEquals(TrendRange.LAST_7, next.range) // range is not form-scoped
        assertEquals(mapOf("f2" to TrendChartType.DISTRIBUTION), next.chartByForm)
        assertEquals(mapOf("f2" to listOf("high", "low")), next.numericByForm)
        assertEquals(mapOf("f2" to "sel"), next.dimensionByForm)
    }

    @Test
    fun `no forms clears form-scoped memory but keeps the range`() {
        val current = TrendSelection(
            formId = "f",
            range = TrendRange.LAST_90,
            chartByForm = mapOf("f" to TrendChartType.NUMERIC),
            numericByForm = mapOf("f" to listOf("high")),
            dimensionByForm = mapOf("f" to "sel"),
        )
        assertEquals(TrendSelection(range = TrendRange.LAST_90), normalize(current, emptyList()))

        // Already clean selection: range preserved, nothing added.
        assertEquals(TrendSelection(range = TrendRange.LAST_7), normalize(TrendSelection(range = TrendRange.LAST_7), emptyList()))
    }

    @Test
    fun `invalid chart type memory is pruned while a valid user choice is kept`() {
        val bp = form("bp", "血压记录", PresetTypes.BLOOD_PRESSURE, position = 0)
        val bpScope = scope(listOf(time, high, low))
        val scopes = mapOf("bp" to bpScope)

        // Valid user choices are kept.
        val freq = normalize(TrendSelection(formId = "bp", chartByForm = mapOf("bp" to TrendChartType.FREQUENCY)), listOf(bp), scopes = scopes)
        assertEquals(mapOf("bp" to TrendChartType.FREQUENCY), freq.chartByForm)
        val numeric = normalize(TrendSelection(formId = "bp", chartByForm = mapOf("bp" to TrendChartType.NUMERIC)), listOf(bp), scopes = scopes)
        assertEquals(mapOf("bp" to TrendChartType.NUMERIC), numeric.chartByForm)

        // Distribution is not available on this form -> memory dropped, default applies dynamically.
        val pruned = normalize(TrendSelection(formId = "bp", chartByForm = mapOf("bp" to TrendChartType.DISTRIBUTION)), listOf(bp), scopes = scopes)
        assertTrue(pruned.chartByForm.isEmpty())
        assertEquals(
            TrendChartType.NUMERIC,
            TrendCalculator.resolveChartType(bp, bpScope, TrendRange.ALL, pruned.chartByForm["bp"]),
        )
    }

    @Test
    fun `invalid metric memory is pruned while valid selections keep their order`() {
        val bp = form("bp", "血压记录", PresetTypes.BLOOD_PRESSURE)
        val full = scope(listOf(time, high, low, pulse))
        val withoutLow = scope(listOf(time, high, pulse))
        val fullScopes = mapOf("bp" to full)

        // Valid selections (including order and a single selected metric) are kept.
        assertEquals(
            mapOf("bp" to listOf("low", "high")),
            normalize(TrendSelection(formId = "bp", numericByForm = mapOf("bp" to listOf("low", "high"))), listOf(bp), scopes = fullScopes).numericByForm,
        )
        assertEquals(
            mapOf("bp" to listOf("high")),
            normalize(TrendSelection(formId = "bp", numericByForm = mapOf("bp" to listOf("high"))), listOf(bp), scopes = fullScopes).numericByForm,
        )
        // A user-cleared selection (explicit empty list) is a valid choice and is kept
        // (PRD v1.2.1): it must not be treated as "no memory" and replaced by the defaults.
        assertEquals(
            mapOf("bp" to emptyList<String>()),
            normalize(TrendSelection(formId = "bp", numericByForm = mapOf("bp" to emptyList())), listOf(bp), scopes = fullScopes).numericByForm,
        )

        // A deleted key, mixed units or more than two metrics -> the whole memory is dropped.
        assertTrue(
            normalize(
                TrendSelection(formId = "bp", numericByForm = mapOf("bp" to listOf("high", "deleted"))),
                listOf(bp),
                scopes = fullScopes,
            ).numericByForm.isEmpty(),
        )
        assertTrue(
            normalize(
                TrendSelection(formId = "bp", numericByForm = mapOf("bp" to listOf("high", "pulse"))),
                listOf(bp),
                scopes = fullScopes,
            ).numericByForm.isEmpty(),
        )
        assertTrue(
            normalize(
                TrendSelection(formId = "bp", numericByForm = mapOf("bp" to listOf("high", "low", "pulse"))),
                listOf(bp),
                scopes = fullScopes,
            ).numericByForm.isEmpty(),
        )

        // 低压值 was deleted after the user had chosen [高压值, 低压值] -> memory dropped; the
        // default rule (now only 高压值) applies dynamically.
        assertTrue(
            normalize(
                TrendSelection(formId = "bp", numericByForm = mapOf("bp" to listOf("high", "low"))),
                listOf(bp),
                scopes = mapOf("bp" to withoutLow),
            ).numericByForm.isEmpty(),
        )
    }

    @Test
    fun `invalid dimension memory is pruned while a valid one is kept`() {
        val f = form("f", "自定义")
        val full = scope(
            keys = listOf(time, selKey, selKey2, drugKey),
            options = listOf(opt1, opt3),
            drugs = listOf(drug1),
        )
        fun normalizeDim(dim: String, s: TrendScope = full): TrendSelection =
            normalize(TrendSelection(formId = "f", dimensionByForm = mapOf("f" to dim)), listOf(f), scopes = mapOf("f" to s))

        assertEquals(mapOf("f" to "sel2"), normalizeDim("sel2").dimensionByForm)
        assertEquals(mapOf("f" to "drugs"), normalizeDim("drugs").dimensionByForm)
        assertTrue(normalizeDim("deleted").dimensionByForm.isEmpty())

        // sel2 lost its only option -> selection dropped; default (sel) applies dynamically.
        val noSel2Options = scope(
            keys = listOf(time, selKey, selKey2, drugKey),
            options = listOf(opt1),
            drugs = listOf(drug1),
        )
        assertTrue(normalizeDim("sel2", noSel2Options).dimensionByForm.isEmpty())

        // Drug dictionary emptied -> the drug dimension is unavailable.
        val noDrugs = scope(
            keys = listOf(time, selKey, selKey2, drugKey),
            options = listOf(opt1, opt3),
            drugs = emptyList(),
        )
        assertTrue(normalizeDim("drugs", noDrugs).dimensionByForm.isEmpty())
    }

    @Test
    fun `invalid memories of non-selected forms are pruned too`() {
        val f1 = form("f1", position = 0)
        val f2 = form("f2", position = 1)
        val scopes = mapOf(
            "f1" to scope(listOf(time, high, low, selKey), options = listOf(opt1)),
            "f2" to scope(listOf(time, selKey), options = listOf(opt1)), // no numeric keys
        )
        val current = TrendSelection(
            formId = "f1",
            chartByForm = mapOf("f1" to TrendChartType.NUMERIC, "f2" to TrendChartType.NUMERIC),
            numericByForm = mapOf("f1" to listOf("high", "low"), "f2" to listOf("high")),
            dimensionByForm = mapOf("f1" to "sel", "f2" to "sel"),
        )
        val next = normalize(current, listOf(f1, f2), scopes = scopes)

        assertEquals("f1", next.formId)
        assertEquals(mapOf("f1" to TrendChartType.NUMERIC), next.chartByForm)
        assertEquals(mapOf("f1" to listOf("high", "low")), next.numericByForm)
        // f2's dimension "sel" is valid (sel exists with an option) and is kept.
        assertEquals(mapOf("f1" to "sel", "f2" to "sel"), next.dimensionByForm)
    }

    // ------------------------------------------------------------------
    // v1.3: extension dimensions, temp-only dimensions and range fallback
    // ------------------------------------------------------------------

    @Test
    fun `extension project with a dictionary field is a valid remembered dimension even with no items`() {
        val f = form("f", "饮食记录", position = 0)
        val ext = extensionKey("ext", position = 1)
        val noDictExt = extensionKey("ext2", position = 2, withDictionary = false)
        // Empty item list: the dimension is structurally available (PRD 9.4.1).
        val sc = scope(keys = listOf(time, ext, noDictExt))

        val kept = normalize(
            TrendSelection(
                formId = "f",
                chartByForm = mapOf("f" to TrendChartType.DISTRIBUTION),
                dimensionByForm = mapOf("f" to "ext"),
            ),
            listOf(f),
            scopes = mapOf("f" to sc),
        )
        assertEquals(mapOf("f" to TrendChartType.DISTRIBUTION), kept.chartByForm)
        assertEquals(mapOf("f" to "ext"), kept.dimensionByForm)

        // An extension project without a dictionary field never is a dimension: its memory
        // is pruned and 选项分布 is unavailable when it is the only candidate.
        val pruned = normalize(
            TrendSelection(
                formId = "f",
                chartByForm = mapOf("f" to TrendChartType.DISTRIBUTION),
                dimensionByForm = mapOf("f" to "ext2"),
            ),
            listOf(f),
            scopes = mapOf("f" to scope(keys = listOf(time, noDictExt))),
        )
        assertTrue(pruned.chartByForm.isEmpty())
        assertTrue(pruned.dimensionByForm.isEmpty())
    }

    @Test
    fun `temp-only dimension memory is kept while a 仅本次 value exists and pruned once it disappears`() {
        val f = form("f", "自定义", position = 0)
        val tempSel = key("tempSel", KeyTypes.SINGLE_SELECT, position = 1)
        val withTemp = scope(
            keys = listOf(time, tempSel),
            records = listOf(tempRecord("r1", "tempSel", "临时项", date = "2026-12-10T08:00:00+08:00")),
        )
        val withoutTemp = scope(keys = listOf(time, tempSel))
        val current = TrendSelection(
            formId = "f",
            range = TrendRange.LAST_7, // temp is outside LAST_7 but inside ALL
            chartByForm = mapOf("f" to TrendChartType.DISTRIBUTION),
            dimensionByForm = mapOf("f" to "tempSel"),
        )

        // Validity is checked against "全部" (the superset of every range), so the memory is
        // kept across range changes; resolve* applies the range-specific fallback dynamically.
        val kept = normalize(current, listOf(f), scopes = mapOf("f" to withTemp))
        assertEquals(mapOf("f" to TrendChartType.DISTRIBUTION), kept.chartByForm)
        assertEquals(mapOf("f" to "tempSel"), kept.dimensionByForm)
        assertEquals(
            TrendChartType.FREQUENCY,
            TrendCalculator.resolveChartType(f, withTemp, TrendRange.LAST_7, kept.chartByForm["f"]),
        )
        assertEquals(
            TrendChartType.DISTRIBUTION,
            TrendCalculator.resolveChartType(f, withTemp, TrendRange.LAST_30, kept.chartByForm["f"]),
        )
        assertNull(TrendCalculator.resolveDimensionKeyId(f, withTemp, TrendRange.LAST_7, kept.dimensionByForm["f"]))
        assertEquals(
            "tempSel",
            TrendCalculator.resolveDimensionKeyId(f, withTemp, TrendRange.LAST_30, kept.dimensionByForm["f"]),
        )

        // The 仅本次 value disappears -> the dimension and chart type are no longer valid
        // anywhere and their memory is pruned ("非空失效回退", PRD 9.4.1).
        val pruned = normalize(kept, listOf(f), scopes = mapOf("f" to withoutTemp))
        assertTrue(pruned.chartByForm.isEmpty())
        assertTrue(pruned.dimensionByForm.isEmpty())
    }
}
