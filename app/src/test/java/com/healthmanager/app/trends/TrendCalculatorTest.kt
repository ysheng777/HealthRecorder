package com.healthmanager.app.trends

import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.domain.BucketUnit
import com.healthmanager.app.domain.DrugItemValue
import com.healthmanager.app.domain.ExtensionCodec
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionOption
import com.healthmanager.app.domain.ExtensionRowValue
import com.healthmanager.app.domain.ExtensionSnapshot
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.PresetTypes
import com.healthmanager.app.domain.RecordValues
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.domain.TrendCalculator
import com.healthmanager.app.domain.TrendCalculator.TrendDateRange
import com.healthmanager.app.domain.TrendCalculator.TrendScope
import com.healthmanager.app.domain.TrendCalculator.XAxisTick
import com.healthmanager.app.domain.TrendChartType
import com.healthmanager.app.domain.TrendRange
import com.healthmanager.app.domain.XAxisLabelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Unit tests for [TrendCalculator] covering PRD v1.3 chapter 9 (X53-X56, B69) and the
 * retained v1.2 5.5.1-5.5.5 / v1.2.1 rules: ranges, effective time, frequency bucket
 * boundaries (31/32/120/121 days), top-level-only numeric trends, base/extension/drug
 * distribution counting, temp-value and disabled-item rules, M/N, ordering, defaults and
 * fallbacks.
 */
class TrendCalculatorTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val today: LocalDate = LocalDate.of(2026, 12, 26) // Saturday, matches PRD wireframe date

    // ------------------------------------------------------------------
    // Fixtures
    // ------------------------------------------------------------------

    private fun iso(date: LocalDate, hour: Int = 8, minute: Int = 0): String =
        OffsetDateTime.of(date, LocalTime.of(hour, minute), ZoneOffset.ofHours(8)).format(TimeUtils.ISO_SECONDS)

    private fun instantMs(date: LocalDate, hour: Int = 8, minute: Int = 0): Long =
        OffsetDateTime.of(date, LocalTime.of(hour, minute), ZoneOffset.ofHours(8)).toInstant().toEpochMilli()

    private fun values(vararg pairs: Pair<String, FieldValue>): String = RecordValues.encode(linkedMapOf(*pairs))

    private fun key(
        id: String,
        name: String = id,
        type: String = KeyTypes.NUMBER,
        unit: String? = null,
        position: Int = 0,
        addMode: String = "save",
        extensionJson: String? = null,
    ) = KeyEntity(
        id = id,
        formId = "f",
        name = name,
        type = type,
        unit = unit,
        addMode = addMode,
        extensionJson = extensionJson,
        position = position,
    )

    private fun form(
        id: String = "f",
        name: String = "表单",
        presetType: String? = null,
        timeKeyId: String? = "t",
        position: Int = 0,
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

    private fun option(
        id: String,
        label: String,
        position: Int,
        disabled: Boolean = false,
        keyId: String = "sel",
    ) = OptionEntity(id = id, keyId = keyId, label = label, disabled = disabled, position = position)

    private fun drug(
        id: String,
        name: String,
        position: Int,
        disabled: Boolean = false,
        unit: String = "片",
    ) = DrugEntity(
        id = id,
        formId = "f",
        name = name,
        unit = unit,
        defaultQuantity = null,
        disabled = disabled,
        position = position,
    )

    private fun rec(
        id: String,
        valuesJson: String,
        createdAt: Long = instantMs(LocalDate.of(2026, 11, 1), 12),
    ) = RecordEntity(id = id, formId = "f", valuesJson = valuesJson, createdAt = createdAt, updatedAt = createdAt)

    private fun dictField(id: String = "f-name", label: String = "名称") =
        ExtensionField(id = id, label = label, kind = ExtensionKinds.DICTIONARY)

    private fun numberField(id: String = "f-qty", label: String = "数量", unit: String? = "份") =
        ExtensionField(id = id, label = label, kind = ExtensionKinds.NUMBER, unit = unit)

    private fun extSnapshot(
        fields: List<ExtensionField> = listOf(dictField(), numberField()),
        variableRows: Boolean = true,
    ) = ExtensionSnapshot(
        typeId = "type-dish",
        typeName = "菜品明细",
        typeVersion = 1,
        variableRows = variableRows,
        fields = fields,
    )

    private fun extKey(
        id: String,
        name: String = "菜品明细",
        position: Int,
        fields: List<ExtensionField> = listOf(dictField(), numberField()),
        addMode: String = "save",
    ) = key(
        id = id,
        name = name,
        type = KeyTypes.EXTENSION,
        position = position,
        addMode = addMode,
        extensionJson = ExtensionCodec.encodeSnapshotForDb(extSnapshot(fields), addMode),
    )

    private fun item(
        id: String,
        name: String,
        position: Int,
        projectId: String = "ext",
        disabled: Boolean = false,
    ) = ProjectItemEntity(id = id, projectId = projectId, name = name, disabled = disabled, position = position)

    private fun extRows(vararg rows: ExtensionRowValue) = FieldValue.Extension(rows.toList())

    private fun row(
        itemId: String? = null,
        itemName: String? = null,
        qty: Double? = null,
    ) = ExtensionRowValue(
        itemId = itemId,
        itemName = itemName,
        values = if (qty == null) emptyMap() else mapOf("f-qty" to FieldValue.Num(qty)),
    )

    /** Record whose record-time key (`t`) is set to the given local date/time (Asia/Shanghai). */
    private fun dateRec(
        id: String,
        date: LocalDate,
        hour: Int = 8,
        minute: Int = 0,
        createdAt: Long = instantMs(date, hour, minute),
        extra: Map<String, FieldValue> = emptyMap(),
    ): RecordEntity {
        val map = linkedMapOf<String, FieldValue>("t" to FieldValue.DateTime(iso(date, hour, minute)))
        map.putAll(extra)
        return rec(id, RecordValues.encode(map), createdAt)
    }

    private fun scope(
        records: List<RecordEntity>,
        keys: List<KeyEntity>,
        options: List<OptionEntity> = emptyList(),
        drugs: List<DrugEntity> = emptyList(),
        timeKeyId: String? = "t",
        today: LocalDate = this.today,
        zone: ZoneId = this.zone,
        projectItems: List<ProjectItemEntity> = emptyList(),
    ) = TrendScope(
        records = records,
        keys = keys,
        options = options,
        drugs = drugs,
        timeKeyId = timeKeyId,
        zone = zone,
        today = today,
        projectItems = projectItems,
    )

    private fun assertDoubles(expected: List<Double>, actual: List<Double>, delta: Double = 1e-9) {
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (e, a) -> assertEquals(e, a, delta) }
    }

    private val timeKey = key("t", "记录时间", KeyTypes.DATETIME, position = 0)
    private val highKey = key("high", "高压值", KeyTypes.NUMBER, unit = "mmHg", position = 1)
    private val lowKey = key("low", "低压值", KeyTypes.NUMBER, unit = "mmHg", position = 2)
    private val pulseKey = key("pulse", "心率", KeyTypes.NUMBER, unit = "次/分", position = 3)

    // ------------------------------------------------------------------
    // Ranges + effective time (5.5.1, 7.3, 7.7)
    // ------------------------------------------------------------------

    @Test
    fun `fixed ranges are natural days inclusive`() {
        val sc = scope(emptyList(), listOf(timeKey))
        assertEquals(TrendDateRange(LocalDate.of(2026, 12, 20), today), TrendCalculator.resolveRange(TrendRange.LAST_7, sc))
        assertEquals(TrendDateRange(LocalDate.of(2026, 11, 27), today), TrendCalculator.resolveRange(TrendRange.LAST_30, sc))
        assertEquals(TrendDateRange(LocalDate.of(2026, 9, 28), today), TrendCalculator.resolveRange(TrendRange.LAST_90, sc))
        assertEquals(7, TrendCalculator.resolveRange(TrendRange.LAST_7, sc)!!.spanDays)
        assertEquals(30, TrendCalculator.resolveRange(TrendRange.LAST_30, sc)!!.spanDays)
        assertEquals(90, TrendCalculator.resolveRange(TrendRange.LAST_90, sc)!!.spanDays)
    }

    @Test
    fun `all range uses earliest effective date and keeps today as end`() {
        val records = listOf(
            dateRec("a", LocalDate.of(2026, 10, 1)),
            dateRec("b", LocalDate.of(2026, 12, 20)),
        )
        val sc = scope(records, listOf(timeKey))
        assertEquals(TrendDateRange(LocalDate.of(2026, 10, 1), today), TrendCalculator.resolveRange(TrendRange.ALL, sc))
        assertEquals(87, TrendCalculator.resolveRange(TrendRange.ALL, sc)!!.spanDays)
        // Fixed ranges stay anchored on today, not on the earliest record.
        assertEquals(TrendDateRange(LocalDate.of(2026, 11, 27), today), TrendCalculator.resolveRange(TrendRange.LAST_30, sc))
        assertEquals(1, TrendCalculator.inRangeCount(TrendRange.LAST_30, sc))
        assertEquals(2, TrendCalculator.inRangeCount(TrendRange.ALL, sc))
    }

    @Test
    fun `all range with no records is empty`() {
        val sc = scope(emptyList(), listOf(timeKey))
        assertNull(TrendCalculator.resolveRange(TrendRange.ALL, sc))
        assertEquals(0, TrendCalculator.inRangeCount(TrendRange.ALL, sc))
        val chart = TrendCalculator.frequency(sc, TrendRange.ALL)
        assertNull(chart.range)
        assertNull(chart.bucketUnit)
        assertTrue(chart.buckets.isEmpty())
        assertEquals(0, chart.totalRecords)
    }

    @Test
    fun `effective time falls back to createdAt when the time key is missing invalid or not the time key`() {
        val createdAt = instantMs(LocalDate.of(2026, 11, 5), 9, 0)
        val valueTime = instantMs(LocalDate.of(2026, 11, 1), 8, 0)

        val withValue = rec("value", values("t" to FieldValue.DateTime(iso(LocalDate.of(2026, 11, 1), 8))), createdAt)
        assertEquals(valueTime, TrendCalculator.effectiveTimeMs(withValue, "t"))

        val missing = rec("missing", values("high" to FieldValue.Num(120.0)), createdAt)
        assertEquals(createdAt, TrendCalculator.effectiveTimeMs(missing, "t"))

        val blank = rec("blank", values("t" to FieldValue.DateTime(""), "high" to FieldValue.Num(120.0)), createdAt)
        assertEquals(createdAt, TrendCalculator.effectiveTimeMs(blank, "t"))

        val invalid = rec("invalid", values("t" to FieldValue.Text("not-a-date"), "high" to FieldValue.Num(120.0)), createdAt)
        assertEquals(createdAt, TrendCalculator.effectiveTimeMs(invalid, "t"))

        val numericTime = rec("numericTime", """{"t":123,"high":120.0}""", createdAt)
        assertEquals(createdAt, TrendCalculator.effectiveTimeMs(numericTime, "t"))

        // No designated time key -> always createdAt, even when a datetime value exists.
        assertEquals(withValue.createdAt, TrendCalculator.effectiveTimeMs(withValue, null))
        assertEquals(TrendDateRange(LocalDate.of(2026, 11, 1), today), TrendCalculator.resolveRange(TrendRange.ALL, scope(listOf(withValue, missing), listOf(timeKey))))
        // Only the record whose time-key value parses contributes the earliest date; all three
        // records still fall inside the "all" range [earliest..today].
        assertEquals(3, TrendCalculator.inRangeCount(TrendRange.ALL, scope(listOf(withValue, missing, invalid), listOf(timeKey))))
    }

    @Test
    fun `effective date is computed in the local zone`() {
        // 2026-12-26T00:30+08:00 is still 2026-12-25 in UTC.
        val record = rec("r", """{"t":"2026-12-26T00:30:00+08:00"}""", instantMs(LocalDate.of(2026, 12, 20), 12))
        assertEquals(LocalDate.of(2026, 12, 26), TrendCalculator.effectiveDate(record, "t", zone))
        assertEquals(LocalDate.of(2026, 12, 25), TrendCalculator.effectiveDate(record, "t", ZoneId.of("UTC")))

        val keys = listOf(timeKey)
        val shanghai = scope(listOf(record), keys, zone = zone, today = today)
        val utc = scope(listOf(record), keys, zone = ZoneId.of("UTC"), today = today)
        assertEquals(TrendDateRange(LocalDate.of(2026, 12, 26), today), TrendCalculator.resolveRange(TrendRange.ALL, shanghai))
        assertEquals(TrendDateRange(LocalDate.of(2026, 12, 25), today), TrendCalculator.resolveRange(TrendRange.ALL, utc))
    }

    // ------------------------------------------------------------------
    // Frequency (5.5.3, T03)
    // ------------------------------------------------------------------

    @Test
    fun `bucket unit boundaries are 31 32 120 121 days`() {
        assertEquals(BucketUnit.DAY, TrendCalculator.bucketUnitForSpan(1))
        assertEquals(BucketUnit.DAY, TrendCalculator.bucketUnitForSpan(31))
        assertEquals(BucketUnit.WEEK, TrendCalculator.bucketUnitForSpan(32))
        assertEquals(BucketUnit.WEEK, TrendCalculator.bucketUnitForSpan(120))
        assertEquals(BucketUnit.MONTH, TrendCalculator.bucketUnitForSpan(121))
    }

    @Test
    fun `span 31 days buckets by day from earliest record`() {
        // earliest = today - 30 -> span 31 -> daily.
        val earliest = today.minusDays(30) // 2026-11-26
        val middle = today.minusDays(15) // 2026-12-11
        val records = listOf(
            dateRec("a", earliest),
            dateRec("b", middle),
            dateRec("c", today),
        )
        val chart = TrendCalculator.frequency(scope(records, listOf(timeKey)), TrendRange.ALL)
        assertEquals(TrendDateRange(earliest, today), chart.range)
        assertEquals(BucketUnit.DAY, chart.bucketUnit)
        assertEquals(31, chart.buckets.size)
        assertEquals("11-26", chart.buckets.first().label)
        assertEquals(earliest, chart.buckets.first().start)
        assertEquals(earliest, chart.buckets.first().end)
        assertEquals("12-26", chart.buckets.last().label)
        assertEquals(today, chart.buckets.last().end)
        assertEquals(1, chart.buckets.first().count)
        assertEquals(1, chart.buckets.first { it.start == middle }.count)
        assertEquals(1, chart.buckets.last().count)
        assertEquals(0, chart.buckets.first { it.start == today.minusDays(10) }.count)
        assertEquals(3, chart.totalRecords)
        assertEquals(3, chart.buckets.sumOf { it.count })
        assertEquals(31, chart.buckets.map { it.label }.distinct().size)
    }

    @Test
    fun `span 32 days buckets by calendar week monday to sunday`() {
        // earliest = today - 31 -> span 32 -> weekly (Monday-Sunday, aligned to calendar weeks).
        val earliest = today.minusDays(31) // 2026-11-25 (Wednesday)
        val monday = LocalDate.of(2026, 11, 30) // Monday
        val sunday = LocalDate.of(2026, 12, 6) // Sunday of that week
        val nextMonday = LocalDate.of(2026, 12, 7)
        val records = listOf(
            dateRec("a", earliest),
            dateRec("b", monday),
            dateRec("c", sunday),
            dateRec("d", nextMonday),
            dateRec("e", today),
        )
        val chart = TrendCalculator.frequency(scope(records, listOf(timeKey)), TrendRange.ALL)
        assertEquals(BucketUnit.WEEK, chart.bucketUnit)
        assertEquals(5, chart.buckets.size)
        assertEquals(listOf("11-23", "11-30", "12-07", "12-14", "12-21"), chart.buckets.map { it.label })
        chart.buckets.forEach { bucket ->
            assertEquals(DayOfWeek.MONDAY, bucket.start.dayOfWeek)
            assertEquals(DayOfWeek.SUNDAY, bucket.end.dayOfWeek)
            assertEquals(bucket.start.plusDays(6), bucket.end)
        }
        // First bucket starts on the Monday of the week containing the earliest record.
        assertEquals(LocalDate.of(2026, 11, 23), chart.buckets.first().start)
        assertEquals(LocalDate.of(2026, 11, 29), chart.buckets.first().end)
        assertEquals(LocalDate.of(2026, 12, 21), chart.buckets.last().start)
        assertEquals(LocalDate.of(2026, 12, 27), chart.buckets.last().end)
        assertEquals(listOf(1, 2, 1, 0, 1), chart.buckets.map { it.count })
        assertEquals(5, chart.totalRecords)
        assertEquals(5, chart.buckets.sumOf { it.count })
    }

    @Test
    fun `span 120 days buckets by week and span 121 days buckets by month`() {
        // span 120 -> weekly.
        val earliest120 = today.minusDays(119) // 2026-08-29 (Saturday)
        val records120 = listOf(
            dateRec("a", earliest120),
            dateRec("b", LocalDate.of(2026, 12, 21)), // Monday
            dateRec("c", today),
        )
        val weekly = TrendCalculator.frequency(scope(records120, listOf(timeKey)), TrendRange.ALL)
        assertEquals(BucketUnit.WEEK, weekly.bucketUnit)
        assertEquals(18, weekly.buckets.size)
        assertEquals("08-24", weekly.buckets.first().label) // Monday before 08-29
        assertEquals(LocalDate.of(2026, 8, 24), weekly.buckets.first().start)
        assertEquals("12-21", weekly.buckets.last().label)
        assertEquals(LocalDate.of(2026, 12, 21), weekly.buckets.last().start)
        assertEquals(1, weekly.buckets.first().count)
        assertEquals(2, weekly.buckets.last().count)
        assertEquals(3, weekly.totalRecords)
        assertEquals(3, weekly.buckets.sumOf { it.count })

        // span 121 -> monthly.
        val earliest121 = today.minusDays(120) // 2026-08-28 (Friday)
        val records121 = listOf(
            dateRec("a", earliest121),
            dateRec("b", LocalDate.of(2026, 9, 1)),
            dateRec("c", today),
        )
        val monthly = TrendCalculator.frequency(scope(records121, listOf(timeKey)), TrendRange.ALL)
        assertEquals(BucketUnit.MONTH, monthly.bucketUnit)
        assertEquals(listOf("2026-08", "2026-09", "2026-10", "2026-11", "2026-12"), monthly.buckets.map { it.label })
        assertEquals(LocalDate.of(2026, 8, 1), monthly.buckets.first().start)
        assertEquals(LocalDate.of(2026, 8, 31), monthly.buckets.first().end)
        assertEquals(LocalDate.of(2026, 12, 1), monthly.buckets.last().start)
        assertEquals(LocalDate.of(2026, 12, 31), monthly.buckets.last().end)
        assertEquals(listOf(1, 1, 0, 0, 1), monthly.buckets.map { it.count })
        assertEquals(3, monthly.totalRecords)
        assertEquals(3, monthly.buckets.sumOf { it.count })
    }

    @Test
    fun `fixed ranges include only in-range records and still return empty buckets`() {
        val old = dateRec("old", LocalDate.of(2026, 10, 1))
        val recent = dateRec("recent", today)
        val future = dateRec("future", today.plusDays(1)) // only possible via import
        val records = listOf(old, recent, future)
        val sc = scope(records, listOf(timeKey))

        val last30 = TrendCalculator.frequency(sc, TrendRange.LAST_30)
        assertEquals(TrendDateRange(LocalDate.of(2026, 11, 27), today), last30.range)
        assertEquals(BucketUnit.DAY, last30.bucketUnit)
        assertEquals(30, last30.buckets.size)
        assertEquals("11-27", last30.buckets.first().label)
        assertEquals("12-26", last30.buckets.last().label)
        assertEquals(1, last30.totalRecords) // Oct 1 and Dec 27 are outside
        assertEquals(1, last30.buckets.last().count)
        assertEquals(0, last30.buckets.first().count)
        assertEquals(1, last30.buckets.sumOf { it.count })

        val last90 = TrendCalculator.frequency(sc, TrendRange.LAST_90)
        assertEquals(BucketUnit.WEEK, last90.bucketUnit)
        assertEquals(13, last90.buckets.size)
        assertEquals("09-28", last90.buckets.first().label)
        assertEquals("12-21", last90.buckets.last().label)
        assertEquals(2, last90.totalRecords) // Oct 1 + Dec 26
        assertEquals(2, last90.buckets.sumOf { it.count })

        // "All" includes the old record but never future-dated ones.
        val all = TrendCalculator.frequency(sc, TrendRange.ALL)
        assertEquals(TrendDateRange(LocalDate.of(2026, 10, 1), today), all.range)
        assertEquals(BucketUnit.WEEK, all.bucketUnit)
        assertEquals(2, all.totalRecords)

        // No records in range: buckets cover the whole range with zero counts.
        val emptySc = scope(emptyList(), listOf(timeKey))
        val empty7 = TrendCalculator.frequency(emptySc, TrendRange.LAST_7)
        assertEquals(TrendDateRange(LocalDate.of(2026, 12, 20), today), empty7.range)
        assertEquals(BucketUnit.DAY, empty7.bucketUnit)
        assertEquals(7, empty7.buckets.size)
        assertEquals(listOf("12-20", "12-21", "12-22", "12-23", "12-24", "12-25", "12-26"), empty7.buckets.map { it.label })
        assertTrue(empty7.buckets.all { it.count == 0 })
        assertEquals(0, empty7.totalRecords)
        val empty30 = TrendCalculator.frequency(emptySc, TrendRange.LAST_30)
        assertEquals(30, empty30.buckets.size)
        assertEquals(0, empty30.totalRecords)
        val empty90 = TrendCalculator.frequency(emptySc, TrendRange.LAST_90)
        assertEquals(BucketUnit.WEEK, empty90.bucketUnit)
        assertEquals(13, empty90.buckets.size)
        assertEquals("09-28", empty90.buckets.first().label)
        assertEquals("12-21", empty90.buckets.last().label)
        assertTrue(empty90.buckets.all { it.count == 0 })
        assertEquals(0, empty90.totalRecords)
    }

    @Test
    fun `frequency counts every in-range record regardless of values`() {
        // A record without any stored values still counts; its effective time falls back to createdAt.
        val noValues = rec("noValues", "{}", instantMs(today, 9, 0))
        val onlyTime = dateRec("onlyTime", today, 10, 0)
        val withNote = dateRec("withNote", today, 11, 0, extra = mapOf("note" to FieldValue.Text("x")))
        val sc = scope(listOf(noValues, onlyTime, withNote), listOf(timeKey, key("note", "备注", KeyTypes.TEXT, position = 1)))
        val chart = TrendCalculator.frequency(sc, TrendRange.LAST_7)
        assertEquals(3, chart.totalRecords)
        assertEquals(3, chart.buckets.last().count)
        assertEquals(3, chart.buckets.sumOf { it.count })
    }

    // ------------------------------------------------------------------
    // Numeric trend (5.5.2, T02)
    // ------------------------------------------------------------------

    private fun numericExtra(high: Double? = null, low: Double? = null, pulse: Double? = null): Map<String, FieldValue> {
        val map = linkedMapOf<String, FieldValue>()
        if (high != null) map["high"] = FieldValue.Num(high)
        if (low != null) map["low"] = FieldValue.Num(low)
        if (pulse != null) map["pulse"] = FieldValue.Num(pulse)
        return map
    }

    @Test
    fun `dual series reduces counts and skips missing metrics per series`() {
        val records = listOf(
            dateRec("r1", LocalDate.of(2026, 12, 20), extra = numericExtra(high = 120.0, low = 80.0)),
            dateRec("r2", LocalDate.of(2026, 12, 21), extra = numericExtra(high = 125.0, low = 82.0)),
            dateRec("r3", LocalDate.of(2026, 12, 22), extra = numericExtra(high = 130.0)),
            dateRec("r4", LocalDate.of(2026, 12, 23), extra = mapOf("note" to FieldValue.Text("x"))),
            dateRec("r5", LocalDate.of(2026, 11, 1), extra = numericExtra(high = 999.0)), // outside 近30天
            dateRec("r6", LocalDate.of(2026, 12, 24), extra = numericExtra(low = 85.0)),
        )
        val keys = listOf(timeKey, highKey, lowKey, pulseKey, key("note", "备注", KeyTypes.TEXT, position = 4))
        val trend = TrendCalculator.numericTrend(scope(records, keys), TrendRange.LAST_30, listOf("high", "low"))

        assertEquals(TrendDateRange(LocalDate.of(2026, 11, 27), today), trend.range)
        assertEquals(5, trend.totalRecordCount) // r1,r2,r3,r4,r6
        assertEquals(4, trend.includedRecordCount) // records with at least one metric
        assertEquals(6, trend.includedPointCount)
        assertTrue(trend.hasData)
        assertFalse(trend.singlePoint)
        assertEquals("mmHg", trend.unit)
        assertEquals(2, trend.series.size)

        val high = trend.series[0]
        assertEquals("high", high.keyId)
        assertEquals("高压值", high.name)
        assertEquals("mmHg", high.unit)
        assertEquals(0, high.colorIndex)
        assertEquals(listOf("r1", "r2", "r3"), high.points.map { it.recordId })
        assertEquals(listOf(120.0, 125.0, 130.0), high.points.map { it.value })

        val low = trend.series[1]
        assertEquals("low", low.keyId)
        assertEquals("低压值", low.name)
        assertEquals(1, low.colorIndex)
        assertEquals(listOf("r1", "r2", "r6"), low.points.map { it.recordId })
        assertEquals(listOf(80.0, 82.0, 85.0), low.points.map { it.value })

        assertEquals(instantMs(LocalDate.of(2026, 12, 20)), high.points.first().effectiveMs)

        // X axis: 12-20 .. 12-24 (96h > 48h) -> MM-dd, one label per day.
        assertEquals(XAxisLabelMode.DATE_MM_DD, trend.xAxisLabelMode)
        assertEquals(listOf("12-20", "12-21", "12-22", "12-23", "12-24"), trend.xAxisTicks.map { it.label })
        assertEquals(instantMs(LocalDate.of(2026, 12, 20)), trend.xAxisTicks.first().ms)
        assertEquals(instantMs(LocalDate.of(2026, 12, 24)), trend.xAxisTicks.last().ms)

        // Y axis covers 80..130 with a margin, nice ticks, not forced to zero.
        val y = trend.yAxis!!
        assertEquals(60.0, y.min, 1e-9)
        assertEquals(140.0, y.max, 1e-9)
        assertEquals(20.0, y.step, 1e-9)
        assertEquals(listOf(60.0, 80.0, 100.0, 120.0, 140.0), y.ticks)
        assertTrue(y.min < 80.0 && y.max > 130.0)
        assertEquals(0, y.decimals)
    }

    @Test
    fun `single record is a single point and uses HH mm labels`() {
        val record = dateRec("only", LocalDate.of(2026, 12, 20), extra = numericExtra(high = 128.0, low = 82.0))
        val keys = listOf(timeKey, highKey, lowKey)
        val trend = TrendCalculator.numericTrend(scope(listOf(record), keys), TrendRange.LAST_7, listOf("high", "low"))

        assertTrue(trend.hasData)
        assertTrue(trend.singlePoint)
        assertEquals(1, trend.totalRecordCount)
        assertEquals(1, trend.includedRecordCount)
        assertEquals(2, trend.includedPointCount)
        assertEquals(listOf(1, 1), trend.series.map { it.points.size })
        assertEquals(XAxisLabelMode.TIME_HH_MM, trend.xAxisLabelMode)
        assertEquals(listOf(XAxisTick(instantMs(LocalDate.of(2026, 12, 20), 8), "08:00")), trend.xAxisTicks)
        val y = trend.yAxis!!
        assertTrue(y.min < 82.0 && y.max > 128.0)
        assertEquals(listOf(60.0, 80.0, 100.0, 120.0, 140.0), y.ticks)
    }

    @Test
    fun `x axis mode switches after 48 hours and short spans use HH mm`() {
        val keys = listOf(timeKey, highKey)

        // Exactly 48h -> HH:mm (48h is inclusive).
        val at48h = listOf(
            dateRec("a", LocalDate.of(2026, 12, 24), 8, 0, extra = numericExtra(high = 120.0)),
            dateRec("b", LocalDate.of(2026, 12, 26), 8, 0, extra = numericExtra(high = 130.0)),
        )
        val trend48 = TrendCalculator.numericTrend(scope(at48h, keys), TrendRange.LAST_7, listOf("high"))
        assertEquals(48L * 60 * 60 * 1000, trend48.series[0].points.last().effectiveMs - trend48.series[0].points.first().effectiveMs)
        assertEquals(XAxisLabelMode.TIME_HH_MM, trend48.xAxisLabelMode)
        assertEquals(5, trend48.xAxisTicks.size)
        assertTrue(trend48.xAxisTicks.all { Regex("""\d{2}:\d{2}""").matches(it.label) })
        assertEquals("08:00", trend48.xAxisTicks.first().label)
        assertEquals("08:00", trend48.xAxisTicks.last().label) // same clock time two days later
        assertEquals(at48h.first().let { TrendCalculator.effectiveTimeMs(it, "t") }, trend48.xAxisTicks.first().ms)
        assertEquals(at48h.last().let { TrendCalculator.effectiveTimeMs(it, "t") }, trend48.xAxisTicks.last().ms)

        // 48h + 1 minute -> MM-dd.
        val over48h = at48h + dateRec("c", LocalDate.of(2026, 12, 26), 8, 1, extra = numericExtra(high = 131.0))
        val trendOver = TrendCalculator.numericTrend(scope(over48h, keys), TrendRange.LAST_7, listOf("high"))
        assertEquals(XAxisLabelMode.DATE_MM_DD, trendOver.xAxisLabelMode)
        assertEquals(listOf("12-24", "12-25", "12-26"), trendOver.xAxisTicks.map { it.label })
        assertEquals(instantMs(LocalDate.of(2026, 12, 24), 8, 0), trendOver.xAxisTicks.first().ms)
        assertEquals(instantMs(LocalDate.of(2026, 12, 26), 8, 1), trendOver.xAxisTicks.last().ms)

        // Short span within one day: 2h -> 5 half-hour HH:mm labels.
        val short = listOf(
            dateRec("s1", LocalDate.of(2026, 12, 26), 8, 0, extra = numericExtra(high = 120.0)),
            dateRec("s2", LocalDate.of(2026, 12, 26), 10, 0, extra = numericExtra(high = 130.0)),
        )
        val trendShort = TrendCalculator.numericTrend(scope(short, keys), TrendRange.LAST_7, listOf("high"))
        assertEquals(XAxisLabelMode.TIME_HH_MM, trendShort.xAxisLabelMode)
        assertEquals(listOf("08:00", "08:30", "09:00", "09:30", "10:00"), trendShort.xAxisTicks.map { it.label })
    }

    @Test
    fun `points at the same effective time keep createdAt order and records sort by effective time first`() {
        val keys = listOf(timeKey, highKey)
        val r0 = dateRec("r0", LocalDate.of(2026, 12, 21), 8, 0, createdAt = instantMs(LocalDate.of(2026, 12, 20), 7, 0), extra = numericExtra(high = 140.0))
        val r1 = dateRec("r1", LocalDate.of(2026, 12, 20), 8, 0, createdAt = instantMs(LocalDate.of(2026, 12, 20), 9, 0), extra = numericExtra(high = 120.0))
        val r2 = dateRec("r2", LocalDate.of(2026, 12, 20), 8, 0, createdAt = instantMs(LocalDate.of(2026, 12, 20), 9, 5), extra = numericExtra(high = 130.0))
        val trend = TrendCalculator.numericTrend(scope(listOf(r0, r2, r1), keys), TrendRange.LAST_7, listOf("high"))

        assertEquals(listOf("r1", "r2", "r0"), trend.series[0].points.map { it.recordId })
        assertEquals(listOf(120.0, 130.0, 140.0), trend.series[0].points.map { it.value })
        assertEquals(3, trend.includedRecordCount)
        assertEquals(3, trend.includedPointCount)
        assertFalse(trend.singlePoint)
        // 24h span -> HH:mm; the first two points share the same x label.
        assertEquals(XAxisLabelMode.TIME_HH_MM, trend.xAxisLabelMode)
        assertEquals("08:00", trend.xAxisTicks.first().label)
        assertEquals(instantMs(LocalDate.of(2026, 12, 20), 8, 0), trend.xAxisTicks.first().ms)
        assertEquals(instantMs(LocalDate.of(2026, 12, 21), 8, 0), trend.xAxisTicks.last().ms)
    }

    @Test
    fun `zero and negative values are plotted normally`() {
        val keys = listOf(timeKey, highKey)
        val records = listOf(
            dateRec("zero", LocalDate.of(2026, 12, 24), extra = numericExtra(high = 0.0)),
            dateRec("neg", LocalDate.of(2026, 12, 25), extra = numericExtra(high = -5.0)),
        )
        val trend = TrendCalculator.numericTrend(scope(records, keys), TrendRange.LAST_7, listOf("high"))
        assertTrue(trend.hasData)
        assertEquals(2, trend.includedRecordCount)
        assertEquals(listOf(0.0, -5.0), trend.series[0].points.map { it.value })
        val y = trend.yAxis!!
        assertTrue(y.min <= -5.0)
        assertTrue(y.max >= 0.0)
        assertTrue(y.min < -5.0)
        assertTrue(y.max > 0.0)
        assertEquals(-6.0, y.min, 1e-9)
        assertEquals(2.0, y.max, 1e-9)
        assertEquals(listOf(-6.0, -4.0, -2.0, 0.0, 2.0), y.ticks)
    }

    @Test
    fun `invalid and mixed-unit metric selections are filtered defensively`() {
        val keys = listOf(timeKey, highKey, lowKey, pulseKey)
        val records = listOf(dateRec("r1", LocalDate.of(2026, 12, 20), extra = numericExtra(high = 120.0, low = 80.0, pulse = 70.0)))
        val sc = scope(records, keys)

        val mixed = TrendCalculator.numericTrend(sc, TrendRange.LAST_7, listOf("high", "pulse"))
        assertEquals(listOf("high"), mixed.series.map { it.keyId })
        assertEquals("mmHg", mixed.unit)
        assertEquals(1, mixed.includedPointCount)

        val mixedReverse = TrendCalculator.numericTrend(sc, TrendRange.LAST_7, listOf("pulse", "high"))
        assertEquals(listOf("pulse"), mixedReverse.series.map { it.keyId })
        assertEquals("次/分", mixedReverse.unit)

        val deleted = TrendCalculator.numericTrend(sc, TrendRange.LAST_7, listOf("missing", "high"))
        assertEquals(listOf("high"), deleted.series.map { it.keyId })

        val three = TrendCalculator.numericTrend(sc, TrendRange.LAST_7, listOf("high", "low", "pulse"))
        assertEquals(listOf("high", "low"), three.series.map { it.keyId })

        val duplicate = TrendCalculator.numericTrend(sc, TrendRange.LAST_7, listOf("high", "low", "high"))
        assertEquals(listOf("high", "low"), duplicate.series.map { it.keyId })

        val none = TrendCalculator.numericTrend(sc, TrendRange.LAST_7, emptyList())
        assertFalse(none.hasData)
        assertTrue(none.series.isEmpty())
        assertEquals(1, none.totalRecordCount)
        assertNull(none.yAxis)
        assertTrue(none.xAxisTicks.isEmpty())

        val nonNumeric = TrendCalculator.numericTrend(sc, TrendRange.LAST_7, listOf("t"))
        assertFalse(nonNumeric.hasData)
        assertTrue(nonNumeric.series.isEmpty())
    }

    @Test
    fun `numeric trend with no values or no records is empty`() {
        val keys = listOf(timeKey, highKey, lowKey)
        // In-range records exist, but the selected metric has no values.
        val records = listOf(
            dateRec("r1", LocalDate.of(2026, 12, 20), extra = numericExtra(low = 80.0)),
            dateRec("r2", LocalDate.of(2026, 12, 21), extra = mapOf("note" to FieldValue.Text("x"))),
        )
        val noValues = TrendCalculator.numericTrend(scope(records, keys), TrendRange.LAST_7, listOf("high"))
        assertFalse(noValues.hasData)
        assertFalse(noValues.singlePoint)
        assertEquals(2, noValues.totalRecordCount)
        assertEquals(0, noValues.includedRecordCount)
        assertEquals(0, noValues.includedPointCount)
        assertEquals(listOf("high"), noValues.series.map { it.keyId })
        assertEquals(1, noValues.series.size)
        assertTrue(noValues.series[0].points.isEmpty())
        assertNull(noValues.yAxis)
        assertTrue(noValues.xAxisTicks.isEmpty())
        assertNotNull(noValues.range)
        assertEquals("mmHg", noValues.unit)

        // No records at all: fixed range still resolves, "all" has no range.
        val empty = scope(emptyList(), keys)
        val emptyFixed = TrendCalculator.numericTrend(empty, TrendRange.LAST_30, listOf("high"))
        assertFalse(emptyFixed.hasData)
        assertEquals(0, emptyFixed.totalRecordCount)
        assertEquals(TrendDateRange(LocalDate.of(2026, 11, 27), today), emptyFixed.range)
        // Selected metrics are still reported as series, just with no points.
        assertEquals(listOf("high"), emptyFixed.series.map { it.keyId })
        assertTrue(emptyFixed.series[0].points.isEmpty())
        assertNull(emptyFixed.yAxis)
        val emptyAll = TrendCalculator.numericTrend(empty, TrendRange.ALL, listOf("high"))
        assertNull(emptyAll.range)
        assertFalse(emptyAll.hasData)
    }

    // ------------------------------------------------------------------
    // Numeric trend averages (PRD v1.5)
    // ------------------------------------------------------------------

    @Test
    fun `numeric trend averages each selected metric independently and skips missing values`() {
        val records = listOf(
            dateRec("r1", LocalDate.of(2026, 12, 20), extra = numericExtra(high = 120.0, low = 80.0)),
            dateRec("r2", LocalDate.of(2026, 12, 21), extra = numericExtra(high = 125.0, low = 82.0)),
            dateRec("r3", LocalDate.of(2026, 12, 22), extra = numericExtra(high = 130.0)),
            dateRec("r4", LocalDate.of(2026, 12, 23), extra = numericExtra(low = 85.0)),
            dateRec("r5", LocalDate.of(2026, 11, 1), extra = numericExtra(high = 999.0)), // outside 近30天
            dateRec("r6", LocalDate.of(2026, 12, 24), extra = mapOf("note" to FieldValue.Text("x"))),
        )
        val keys = listOf(timeKey, highKey, lowKey, pulseKey, key("note", "备注", KeyTypes.TEXT, position = 4))
        val sc = scope(records, keys)

        val both = TrendCalculator.numericTrend(sc, TrendRange.LAST_30, listOf("high", "low"))
        assertEquals(4, both.includedRecordCount) // r1,r2,r3,r4
        assertEquals(6, both.includedPointCount)
        assertEquals(2, both.series.size)
        val high = both.series.first { it.keyId == "high" }
        val low = both.series.first { it.keyId == "low" }
        assertEquals(listOf(120.0, 125.0, 130.0), high.points.map { it.value })
        assertEquals(listOf(80.0, 82.0, 85.0), low.points.map { it.value })
        assertEquals(125.0, high.average!!, 1e-9) // 375 / 3，不因 r4 缺高压而改变分母
        assertEquals(82.33, low.average!!, 1e-9) // 247 / 3 = 82.333... -> HALF_UP 82.33
        assertEquals("125", FieldRules.formatNumber(high.average!!))
        assertEquals("82.33", FieldRules.formatNumber(low.average!!))

        // 全部范围：r5 的 999 进入高压平均；低压不受影响。
        val all = TrendCalculator.numericTrend(sc, TrendRange.ALL, listOf("high", "low"))
        assertEquals(343.5, all.series.first { it.keyId == "high" }.average!!, 1e-9)
        assertEquals(82.33, all.series.first { it.keyId == "low" }.average!!, 1e-9)

        // 只选高压 / 只选低压：只返回所选指标及其平均。
        val highOnly = TrendCalculator.numericTrend(sc, TrendRange.LAST_30, listOf("high"))
        assertEquals(listOf("high"), highOnly.series.map { it.keyId })
        assertEquals(125.0, highOnly.series.single().average!!, 1e-9)
        val lowOnly = TrendCalculator.numericTrend(sc, TrendRange.LAST_30, listOf("low"))
        assertEquals(listOf("low"), lowOnly.series.map { it.keyId })
        assertEquals(82.33, lowOnly.series.single().average!!, 1e-9)

        // 选中但范围内无值的同单位指标：保留 series，但平均值为 null；高压正常。
        val emptyKey = key("empty", "空指标", KeyTypes.NUMBER, unit = "mmHg", position = 5)
        val scWithEmpty = scope(records, listOf(timeKey, highKey, lowKey, emptyKey))
        val highAndEmpty = TrendCalculator.numericTrend(scWithEmpty, TrendRange.LAST_30, listOf("high", "empty"))
        assertEquals(listOf("high", "empty"), highAndEmpty.series.map { it.keyId })
        assertEquals(125.0, highAndEmpty.series.first { it.keyId == "high" }.average!!, 1e-9)
        assertNull(highAndEmpty.series.first { it.keyId == "empty" }.average)
        assertTrue(highAndEmpty.series.first { it.keyId == "empty" }.points.isEmpty())
        assertTrue(highAndEmpty.hasData)
    }

    @Test
    fun `numeric trend average rounds half up to two decimals and formats zero negative and integers`() {
        fun averageFor(vararg values: Double): Double? {
            val vKey = key("v", "体重", KeyTypes.NUMBER, unit = "kg", position = 1)
            val recs = values.mapIndexed { index, value ->
                dateRec("r$index", LocalDate.of(2026, 12, 20 + index), extra = mapOf("v" to FieldValue.Num(value)))
            }
            val trend = TrendCalculator.numericTrend(scope(recs, listOf(timeKey, vKey)), TrendRange.LAST_30, listOf("v"))
            return trend.series.single().average
        }

        // 体重示例：62、63、64 -> 63；去尾零显示为 63。
        val weight = averageFor(62.0, 63.0, 64.0)!!
        assertEquals(63.0, weight, 1e-9)
        assertEquals("63", FieldRules.formatNumber(weight))

        // (1.00 + 1.01) / 2 = 1.005 -> HALF_UP 1.01（先求和后舍入）。
        val halfUp = averageFor(1.00, 1.01)!!
        assertEquals(1.01, halfUp, 1e-9)
        assertEquals("1.01", FieldRules.formatNumber(halfUp))

        // 0 与 1 的平均为 0.5；不把 0 当作缺失。
        val half = averageFor(0.0, 1.0)!!
        assertEquals(0.5, half, 1e-9)
        assertEquals("0.5", FieldRules.formatNumber(half))

        // 负数平均保留负号；整数平均不带 .0；单点平均等于该点。
        assertEquals(-2.0, averageFor(-1.5, -2.5)!!, 1e-9)
        assertEquals("-2", FieldRules.formatNumber(averageFor(-1.5, -2.5)!!))
        assertEquals("70.5", FieldRules.formatNumber(averageFor(70.0, 71.0)!!))
        assertEquals("70", FieldRules.formatNumber(averageFor(70.0)!!))
    }

    @Test
    fun `numeric trend average is null for metrics without points and for empty selections`() {
        val records = listOf(
            dateRec("r1", LocalDate.of(2026, 12, 20), extra = numericExtra(high = 128.0)),
            dateRec("r2", LocalDate.of(2026, 12, 21), extra = numericExtra(high = 126.0)),
        )
        val sc = scope(records, listOf(timeKey, highKey, lowKey))

        // 选中的低压值没有任何点：高压正常、低压为 null。
        val highLow = TrendCalculator.numericTrend(sc, TrendRange.LAST_30, listOf("high", "low"))
        assertEquals(127.0, highLow.series.first { it.keyId == "high" }.average!!, 1e-9)
        assertNull(highLow.series.first { it.keyId == "low" }.average)
        assertTrue(highLow.hasData)

        // 完全没有数值的选中指标：hasData=false，两个 average 都必须是 null，不显示 0。
        val noNumeric = scope(
            listOf(dateRec("r1", LocalDate.of(2026, 12, 20), extra = mapOf("note" to FieldValue.Text("x")))),
            listOf(timeKey, highKey, lowKey, key("note", "备注", KeyTypes.TEXT, position = 3)),
        )
        val emptyTrend = TrendCalculator.numericTrend(noNumeric, TrendRange.LAST_30, listOf("high", "low"))
        assertFalse(emptyTrend.hasData)
        assertEquals(2, emptyTrend.series.size)
        assertTrue(emptyTrend.series.all { it.average == null })

        // 空选择：不返回 series，也不产生平均。
        val none = TrendCalculator.numericTrend(sc, TrendRange.LAST_30, emptyList())
        assertFalse(none.hasData)
        assertTrue(none.series.isEmpty())
    }

    @Test
    fun `y axis scale uses nice ticks margins and formatting`() {
        val scale = TrendCalculator.axisScale(listOf(82.0, 128.0))!!
        assertEquals(60.0, scale.min, 1e-9)
        assertEquals(140.0, scale.max, 1e-9)
        assertEquals(20.0, scale.step, 1e-9)
        assertEquals(listOf(60.0, 80.0, 100.0, 120.0, 140.0), scale.ticks)
        assertEquals(0, scale.decimals)

        val single = TrendCalculator.axisScale(listOf(128.0))!!
        assertEquals(110.0, single.min, 1e-9)
        assertEquals(150.0, single.max, 1e-9)
        assertEquals(10.0, single.step, 1e-9)
        assertEquals(listOf(110.0, 120.0, 130.0, 140.0, 150.0), single.ticks)
        assertTrue(single.min < 128.0 && single.max > 128.0)

        val zero = TrendCalculator.axisScale(listOf(0.0))!!
        assertEquals(listOf(-1.0, -0.5, 0.0, 0.5, 1.0), zero.ticks)
        assertEquals(1, zero.decimals)
        assertEquals(-1.0, zero.min, 1e-9)
        assertEquals(1.0, zero.max, 1e-9)

        val decimal = TrendCalculator.axisScale(listOf(0.1, 0.2))!!
        assertTrue(decimal.min < 0.1 && decimal.max > 0.2)
        assertTrue(decimal.decimals >= 2)
        assertTrue(decimal.ticks.size in 3..8)
        assertTrue(decimal.ticks.zipWithNext().all { (a, b) -> b > a })

        assertNull(TrendCalculator.axisScale(emptyList()))
        assertNull(TrendCalculator.axisScale(listOf(Double.NaN)))

        assertEquals("0", TrendCalculator.formatAxisTick(0.0, 1))
        assertEquals("-0.5", TrendCalculator.formatAxisTick(-0.5, 1))
        assertEquals("60", TrendCalculator.formatAxisTick(60.0, 0))
        assertEquals("82.5", TrendCalculator.formatAxisTick(82.5, 1))
        assertEquals("0.25", TrendCalculator.formatAxisTick(0.25, 2))
    }

    // ------------------------------------------------------------------
    // Option distribution (5.5.4, T04)
    // ------------------------------------------------------------------

    @Test
    fun `single select counts disabled options sorts by count then original order and hides zero counts`() {
        val keys = listOf(
            timeKey,
            key("sel", "状态", KeyTypes.SINGLE_SELECT, position = 1),
        )
        val options = listOf(
            option("o1", "良好", 0),
            option("o2", "一般", 1, disabled = true),
            option("o3", "较差", 2),
            option("o4", "未使用", 3),
        option("ox", "其他项目的选项", 0, keyId = "other"),
        )
        val records = listOf(
            dateRec("r1", LocalDate.of(2026, 12, 20), extra = mapOf("sel" to FieldValue.Single("o1"))),
            dateRec("r2", LocalDate.of(2026, 12, 21), extra = mapOf("sel" to FieldValue.Single("o1"))),
            dateRec("r3", LocalDate.of(2026, 12, 22), extra = mapOf("sel" to FieldValue.Single("o1"))),
            dateRec("r4", LocalDate.of(2026, 12, 23), extra = mapOf("sel" to FieldValue.Single("o2"))),
            dateRec("r5", LocalDate.of(2026, 12, 24), extra = mapOf("sel" to FieldValue.Single("o2"))),
            dateRec("r6", LocalDate.of(2026, 12, 25), extra = mapOf("sel" to FieldValue.Single("o3"))),
            dateRec("r7", LocalDate.of(2026, 12, 25), 9, 0, extra = mapOf("sel" to FieldValue.Single("o3"))),
            dateRec("r8", LocalDate.of(2026, 12, 26)), // no value
            dateRec("rOut", LocalDate.of(2026, 10, 1), extra = mapOf("sel" to FieldValue.Single("o1"))),
        )
        val chart = TrendCalculator.distribution(scope(records, keys, options), TrendRange.LAST_30, "sel")

        assertEquals("sel", chart.keyId)
        assertEquals("状态", chart.keyName)
        assertEquals(KeyTypes.SINGLE_SELECT, chart.keyType)
        assertFalse(chart.isDrug)
        assertEquals(TrendDateRange(LocalDate.of(2026, 11, 27), today), chart.range)
        assertEquals(8, chart.totalRecordCount) // r1..r8
        assertEquals(7, chart.valuedRecordCount) // r1..r7
        assertEquals(7, chart.totalCount)
        assertTrue(chart.hasData)
        assertTrue(chart.hasValuedRecords)

        assertEquals(listOf("o1", "o2", "o3"), chart.entries.map { it.id })
        assertEquals(listOf("良好", "一般", "较差"), chart.entries.map { it.label })
        assertEquals(listOf(3, 2, 2), chart.entries.map { it.count })
        assertEquals(listOf(false, true, false), chart.entries.map { it.disabled })
        assertEquals(listOf(0, 1, 2), chart.entries.map { it.position })
        // o4 has 0 uses -> hidden; ox belongs to another key -> hidden.
        assertTrue(chart.entries.none { it.id == "o4" || it.id == "ox" })
        // Tie between o2 and o3 keeps option order (o2 position 1 before o3 position 2).
        assertEquals(listOf(2, 2), chart.entries.drop(1).map { it.count })
    }

    @Test
    fun `multi select counts each selected option once per record and can exceed M`() {
        val keys = listOf(timeKey, key("msel", "症状", KeyTypes.MULTI_SELECT, position = 1))
        val options = listOf(
            option("A", "头痛", 0, keyId = "msel"),
            option("B", "乏力", 1, keyId = "msel"),
            option("C", "恶心", 2, keyId = "msel"),
            option("D", "未选", 3, keyId = "msel"),
        )
        val records = listOf(
            dateRec("r1", LocalDate.of(2026, 12, 20), extra = mapOf("msel" to FieldValue.Multi(listOf("A", "B")))),
            dateRec("r2", LocalDate.of(2026, 12, 21), extra = mapOf("msel" to FieldValue.Multi(listOf("A", "B", "C")))),
            dateRec("r3", LocalDate.of(2026, 12, 22), extra = mapOf("msel" to FieldValue.Multi(listOf("B")))),
            dateRec("r4", LocalDate.of(2026, 12, 23), extra = mapOf("msel" to FieldValue.Multi(emptyList()))), // empty -> no value
            dateRec("r5", LocalDate.of(2026, 12, 24), extra = mapOf("msel" to FieldValue.Multi(listOf("A", "A", "B")))), // duplicates count once
            dateRec("r6", LocalDate.of(2026, 12, 25)),
            dateRec("rOut", LocalDate.of(2026, 10, 1), extra = mapOf("msel" to FieldValue.Multi(listOf("A", "B", "C", "D")))),
        )
        val chart = TrendCalculator.distribution(scope(records, keys, options), TrendRange.LAST_30, "msel")

        assertEquals(6, chart.totalRecordCount) // r1..r6
        assertEquals(4, chart.valuedRecordCount) // r1,r2,r3,r5 (r4 is empty -> no value)
        assertEquals(8, chart.totalCount) // sum of counts, > M
        assertEquals(listOf("B", "A", "C"), chart.entries.map { it.id })
        assertEquals(listOf(4, 3, 1), chart.entries.map { it.count })
        assertEquals(listOf("乏力", "头痛", "恶心"), chart.entries.map { it.label })
        assertTrue(chart.entries.none { it.id == "D" })
        assertTrue(chart.hasData)
        assertTrue(chart.hasValuedRecords)
    }

    @Test
    fun `drug items are counted per drug row once per record including disabled drugs`() {
        val keys = listOf(
            timeKey,
            key("drugs", "药品明细", KeyTypes.DRUG_ITEMS, position = 1),
            key("note", "备注", KeyTypes.TEXT, position = 2),
        )
        val drugs = listOf(
            drug("d1", "氨氯地平", 0),
            drug("d2", "缬沙坦", 1),
            drug("d3", "阿司匹林", 2, disabled = true),
            drug("d4", "二甲双胍", 3),
        )
        fun drugValue(vararg ids: String) = FieldValue.Drugs(ids.map { DrugItemValue(drugId = it, quantity = 1.0) })
        val records = listOf(
            dateRec("r1", LocalDate.of(2026, 12, 20), extra = mapOf("drugs" to drugValue("d1", "d2"))),
            dateRec("r2", LocalDate.of(2026, 12, 21), extra = mapOf("drugs" to drugValue("d1", "d2", "d3"))),
            dateRec("r3", LocalDate.of(2026, 12, 22), extra = mapOf("drugs" to drugValue("d3"))),
            dateRec("r4", LocalDate.of(2026, 12, 23), extra = mapOf("drugs" to drugValue("d1", "d1", "d2"))), // same drug twice -> once
            dateRec("r5", LocalDate.of(2026, 12, 24)), // no drugs
            dateRec("rOut", LocalDate.of(2026, 10, 1), extra = mapOf("drugs" to drugValue("d1", "d2", "d3", "d4"))),
        )
        val chart = TrendCalculator.distribution(scope(records, keys, drugs = drugs), TrendRange.LAST_30, "drugs")

        assertTrue(chart.isDrug)
        assertEquals("药品明细", chart.keyName)
        assertEquals(KeyTypes.DRUG_ITEMS, chart.keyType)
        assertEquals(5, chart.totalRecordCount) // r1..r5
        assertEquals(4, chart.valuedRecordCount) // r1..r4
        assertEquals(8, chart.totalCount) // d1:3 + d2:3 + d3:2
        // Ties keep the drug dictionary order (d1 before d2); disabled d3 still counted and flagged.
        assertEquals(listOf("d1", "d2", "d3"), chart.entries.map { it.id })
        assertEquals(listOf("氨氯地平", "缬沙坦", "阿司匹林"), chart.entries.map { it.label })
        assertEquals(listOf(3, 3, 2), chart.entries.map { it.count })
        assertEquals(listOf(false, false, true), chart.entries.map { it.disabled })
        assertTrue(chart.entries.none { it.id == "d4" })
        assertTrue(chart.hasData)
        assertTrue(chart.hasValuedRecords)
        // Drug titles / subtitles stay v1.2 (PRD 9.4.3).
        assertEquals("药品品种分布", chart.title)
        assertEquals("按所选范围（近30天）统计被选中次数 · 有值记录 4 条", chart.subtitle)
        assertFalse(chart.isExtension)
        assertEquals(listOf(true, true, true), chart.entries.map { it.saved })
    }

    @Test
    fun `distribution empty states and invalid dimension are safe`() {
        val keys = listOf(timeKey, key("sel", "状态", KeyTypes.SINGLE_SELECT, position = 1))
        val options = listOf(option("o1", "良好", 0))

        // Records in range but none has a value -> N > 0, M = 0, nothing to draw.
        val noValues = listOf(
            dateRec("r1", LocalDate.of(2026, 12, 20)),
            dateRec("r2", LocalDate.of(2026, 12, 21)),
        )
        val empty = TrendCalculator.distribution(scope(noValues, keys, options), TrendRange.LAST_30, "sel")
        assertEquals(2, empty.totalRecordCount)
        assertEquals(0, empty.valuedRecordCount)
        assertTrue(empty.entries.isEmpty())
        assertFalse(empty.hasData)
        assertFalse(empty.hasValuedRecords)
        assertEquals(0, empty.totalCount)

        // No records in range (fixed range still resolves; "all" has no range).
        val noRecords = scope(emptyList(), keys, options)
        val emptyFixed = TrendCalculator.distribution(noRecords, TrendRange.LAST_7, "sel")
        assertEquals(0, emptyFixed.totalRecordCount)
        assertEquals(0, emptyFixed.valuedRecordCount)
        assertNotNull(emptyFixed.range)
        val emptyAll = TrendCalculator.distribution(noRecords, TrendRange.ALL, "sel")
        assertEquals(0, emptyAll.totalRecordCount)
        assertNull(emptyAll.range)

        // An unknown option id still counts as a valued record (M), but produces no entry.
        val ghost = listOf(rec("ghost", """{"t":"${iso(today)}","sel":"ghost"}""", instantMs(today)))
        val ghostChart = TrendCalculator.distribution(scope(ghost, keys, options), TrendRange.LAST_7, "sel")
        assertEquals(1, ghostChart.totalRecordCount)
        assertEquals(1, ghostChart.valuedRecordCount)
        assertTrue(ghostChart.entries.isEmpty())
        assertFalse(ghostChart.hasData)
        assertTrue(ghostChart.hasValuedRecords)

        // Unknown / non-distribution key does not crash.
        val invalid = TrendCalculator.distribution(scope(noValues, keys, options), TrendRange.LAST_30, "missing")
        assertEquals(2, invalid.totalRecordCount)
        assertTrue(invalid.entries.isEmpty())
        assertFalse(invalid.hasData)
    }

    // ------------------------------------------------------------------
    // Availability and defaults (5.5.1, 5.5.2, 5.5.4, T01)
    // ------------------------------------------------------------------

    @Test
    fun `available chart types and distribution dimensions follow the rules`() {
        val num = key("n", "数值", KeyTypes.NUMBER, position = 1)
        val sel = key("sel", "单选", KeyTypes.SINGLE_SELECT, position = 2)
        val emptySel = key("emptySel", "空单选", KeyTypes.SINGLE_SELECT, position = 3)
        val drugKey = key("drugs", "药品明细", KeyTypes.DRUG_ITEMS, position = 4)
        val text = key("note", "备注", KeyTypes.TEXT, position = 5)

        // No keys -> frequency only, no dimension.
        val bare = scope(emptyList(), emptyList())
        assertEquals(listOf(TrendChartType.FREQUENCY), TrendCalculator.availableChartTypes(bare))
        assertTrue(TrendCalculator.availableDistributionKeys(bare).isEmpty())
        assertNull(TrendCalculator.defaultDimensionKeyId(form(), bare))
        assertNull(TrendCalculator.resolveDimensionKeyId(form(), bare, TrendRange.ALL, "x"))

        // Numeric key -> numeric + frequency; no distribution dimension yet.
        val numericOnly = scope(emptyList(), listOf(timeKey, num, text))
        assertEquals(listOf(TrendChartType.NUMERIC, TrendChartType.FREQUENCY), TrendCalculator.availableChartTypes(numericOnly))
        assertTrue(TrendCalculator.availableDistributionKeys(numericOnly).isEmpty())

        // Select key without options is not a dimension; adding an option makes it available.
        val noOption = scope(emptyList(), listOf(timeKey, num, sel, emptySel, text))
        assertEquals(listOf(TrendChartType.NUMERIC, TrendChartType.FREQUENCY), TrendCalculator.availableChartTypes(noOption))
        val withOption = scope(emptyList(), listOf(timeKey, num, sel, emptySel, text), options = listOf(option("o1", "A", 0, keyId = "sel")))
        assertEquals(listOf(TrendChartType.NUMERIC, TrendChartType.FREQUENCY, TrendChartType.DISTRIBUTION), TrendCalculator.availableChartTypes(withOption))
        assertEquals(listOf("sel"), TrendCalculator.availableDistributionKeys(withOption).map { it.id })
        assertEquals("sel", TrendCalculator.defaultDimensionKeyId(form(), withOption))

        // Drug key needs a non-empty drug dictionary.
        val drugNoDict = scope(emptyList(), listOf(timeKey, num, sel, drugKey), options = listOf(option("o1", "A", 0, keyId = "sel")))
        assertEquals(listOf("sel"), TrendCalculator.availableDistributionKeys(drugNoDict).map { it.id })
        val drugWithDict = scope(emptyList(), listOf(timeKey, num, sel, drugKey), options = listOf(option("o1", "A", 0, keyId = "sel")), drugs = listOf(drug("d1", "药A", 0)))
        assertEquals(listOf("sel", "drugs"), TrendCalculator.availableDistributionKeys(drugWithDict).map { it.id })
        assertTrue(TrendChartType.DISTRIBUTION in TrendCalculator.availableChartTypes(drugWithDict))

        // Drugs without a drug_items key do not create a dimension.
        val drugsNoKey = scope(emptyList(), listOf(timeKey, sel), options = listOf(option("o1", "A", 0, keyId = "sel")), drugs = listOf(drug("d1", "药A", 0)))
        assertEquals(listOf("sel"), TrendCalculator.availableDistributionKeys(drugsNoKey).map { it.id })

        // An option on another key does not enable an empty select key.
        val crossOption = scope(
            emptyList(),
            listOf(timeKey, sel, emptySel),
            options = listOf(option("o1", "A", 0, keyId = "sel"), option("o2", "B", 0, keyId = "other")),
        )
        assertEquals(listOf("sel"), TrendCalculator.availableDistributionKeys(crossOption).map { it.id })
    }

    @Test
    fun `distribution dimension default follows key order and remembered value falls back`() {
        val selB = key("b", "B", KeyTypes.SINGLE_SELECT, position = 1)
        val selA = key("a", "A", KeyTypes.SINGLE_SELECT, position = 2)
        val options = listOf(
            option("ob", "B1", 0, keyId = "b"),
            option("oa", "A1", 0, keyId = "a"),
        )
        val sc = scope(emptyList(), listOf(timeKey, selA, selB), options = options)
        assertEquals(listOf("b", "a"), TrendCalculator.availableDistributionKeys(sc).map { it.id })
        assertEquals("b", TrendCalculator.defaultDimensionKeyId(form(), sc))
        assertEquals("a", TrendCalculator.resolveDimensionKeyId(form(), sc, TrendRange.ALL, "a"))
        assertEquals("b", TrendCalculator.resolveDimensionKeyId(form(), sc, TrendRange.ALL, "deleted"))
        assertEquals("b", TrendCalculator.resolveDimensionKeyId(form(), sc, TrendRange.ALL, null))

        // Keys passed out of order are still ordered by their position.
        val unordered = scope(emptyList(), listOf(selA, selB, timeKey), options = options)
        assertEquals("b", TrendCalculator.defaultDimensionKeyId(form(), unordered))

        // Remembered key loses its only option -> falls back to the next available key.
        val withoutA = scope(emptyList(), listOf(timeKey, selA, selB), options = listOf(option("ob", "B1", 0, keyId = "b")))
        assertEquals(listOf("b"), TrendCalculator.availableDistributionKeys(withoutA).map { it.id })
        assertEquals("b", TrendCalculator.resolveDimensionKeyId(form(), withoutA, TrendRange.ALL, "a"))
    }

    @Test
    fun `default chart type follows presets and custom fallback order`() {
        val bp = form("bp", "血压记录", PresetTypes.BLOOD_PRESSURE)
        val med = form("med", "用药记录", PresetTypes.MEDICATION)
        val custom = form("custom", "自定义", null)

        val num = key("n", "数值", KeyTypes.NUMBER, position = 1)
        val sel = key("sel", "单选", KeyTypes.SINGLE_SELECT, position = 2)
        val text = key("note", "备注", KeyTypes.TEXT, position = 3)
        val drugKey = key("drugs", "药品明细", KeyTypes.DRUG_ITEMS, position = 2)
        val option = option("o1", "A", 0, keyId = "sel")
        val drugRow = drug("d1", "药A", 0)

        val numericOnly = scope(emptyList(), listOf(timeKey, num, text))
        val numericAndOptions = scope(emptyList(), listOf(timeKey, num, sel, text), options = listOf(option))
        val optionsOnly = scope(emptyList(), listOf(timeKey, sel, text), options = listOf(option))
        val frequencyOnly = scope(emptyList(), listOf(timeKey, text))
        val medScope = scope(emptyList(), listOf(timeKey, drugKey, text), drugs = listOf(drugRow))
        val medWithNumeric = scope(emptyList(), listOf(timeKey, num, drugKey), drugs = listOf(drugRow))

        // Presets.
        assertEquals(TrendChartType.NUMERIC, TrendCalculator.defaultChartType(bp, numericOnly))
        assertEquals(TrendChartType.NUMERIC, TrendCalculator.defaultChartType(bp, numericAndOptions))
        assertEquals(TrendChartType.FREQUENCY, TrendCalculator.defaultChartType(med, medScope))
        assertEquals(TrendChartType.FREQUENCY, TrendCalculator.defaultChartType(med, medWithNumeric)) // preset default wins over numeric availability

        // Custom: numeric -> distribution -> frequency.
        assertEquals(TrendChartType.NUMERIC, TrendCalculator.defaultChartType(custom, numericAndOptions))
        assertEquals(TrendChartType.DISTRIBUTION, TrendCalculator.defaultChartType(custom, optionsOnly))
        assertEquals(TrendChartType.FREQUENCY, TrendCalculator.defaultChartType(custom, frequencyOnly))

        // Preset defaults fall back when their type is unavailable.
        assertEquals(TrendChartType.DISTRIBUTION, TrendCalculator.defaultChartType(bp, optionsOnly)) // no numeric key
        assertEquals(TrendChartType.FREQUENCY, TrendCalculator.defaultChartType(bp, frequencyOnly))
        assertEquals(TrendChartType.FREQUENCY, TrendCalculator.defaultChartType(med, frequencyOnly))

        // Remembered chart type: used when available, otherwise default.
        assertEquals(TrendChartType.FREQUENCY, TrendCalculator.resolveChartType(bp, numericAndOptions, TrendRange.ALL, TrendChartType.FREQUENCY))
        assertEquals(TrendChartType.DISTRIBUTION, TrendCalculator.resolveChartType(bp, numericAndOptions, TrendRange.ALL, TrendChartType.DISTRIBUTION))
        assertEquals(TrendChartType.NUMERIC, TrendCalculator.resolveChartType(bp, numericAndOptions, TrendRange.ALL, null))
        // Remembered type unavailable -> custom fallback applies (numeric only -> numeric; freq only -> freq).
        assertEquals(TrendChartType.NUMERIC, TrendCalculator.resolveChartType(custom, numericAndOptions, TrendRange.ALL, TrendChartType.DISTRIBUTION.takeIf { false }))
        assertEquals(TrendChartType.FREQUENCY, TrendCalculator.resolveChartType(med, medScope, TrendRange.ALL, TrendChartType.NUMERIC))
        assertEquals(TrendChartType.DISTRIBUTION, TrendCalculator.resolveChartType(med, medScope, TrendRange.ALL, TrendChartType.DISTRIBUTION))
        assertEquals(TrendChartType.FREQUENCY, TrendCalculator.resolveChartType(custom, frequencyOnly, TrendRange.ALL, TrendChartType.DISTRIBUTION))
    }

    @Test
    fun `default numeric metrics prefer the first same-unit pair for blood pressure`() {
        val bp = form("bp", "血压记录", PresetTypes.BLOOD_PRESSURE)
        val custom = form("custom", "自定义", null)

        // Standard BP preset: 高压值 + 低压值 (same unit), 心率 is a different unit.
        assertEquals(listOf("high", "low"), TrendCalculator.defaultNumericKeyIds(bp, scope(emptyList(), listOf(timeKey, highKey, lowKey, pulseKey))))
        // Custom forms only take the first numeric key.
        assertEquals(listOf("high"), TrendCalculator.defaultNumericKeyIds(custom, scope(emptyList(), listOf(timeKey, highKey, lowKey, pulseKey))))

        // Keys passed out of order are sorted by position before selection.
        val unordered = scope(emptyList(), listOf(pulseKey, lowKey, highKey, timeKey))
        assertEquals(listOf("high", "low"), TrendCalculator.defaultNumericKeyIds(bp, unordered))
        assertEquals(listOf("high"), TrendCalculator.defaultNumericKeyIds(custom, unordered))

        // Blank units match each other (both "" -> same unit).
        val blankUnits = scope(
            emptyList(),
            listOf(
                timeKey,
                key("high", "高压值", KeyTypes.NUMBER, unit = null, position = 1),
                key("low", "低压值", KeyTypes.NUMBER, unit = "", position = 2),
                pulseKey,
            ),
        )
        assertEquals(listOf("high", "low"), TrendCalculator.defaultNumericKeyIds(bp, blankUnits))

        // Whitespace around units is ignored when comparing.
        val spacedUnits = scope(
            emptyList(),
            listOf(
                timeKey,
                key("high", "高压值", KeyTypes.NUMBER, unit = " mmHg ", position = 1),
                key("low", "低压值", KeyTypes.NUMBER, unit = "mmHg", position = 2),
            ),
        )
        assertEquals(listOf("high", "low"), TrendCalculator.defaultNumericKeyIds(bp, spacedUnits))

        // No same-unit pair -> only the first numeric key.
        val noPair = scope(emptyList(), listOf(timeKey, highKey, pulseKey))
        assertEquals(listOf("high"), TrendCalculator.defaultNumericKeyIds(bp, noPair))

        // The first pair sharing a unit wins even when units are unusual:
        // high(次/分), low(mmHg), pulse(次/分), extra(次/分) -> high + pulse.
        val weird = scope(
            emptyList(),
            listOf(
                timeKey,
                key("high", "高压值", KeyTypes.NUMBER, unit = "次/分", position = 1),
                key("low", "低压值", KeyTypes.NUMBER, unit = "mmHg", position = 2),
                key("pulse", "心率", KeyTypes.NUMBER, unit = "次/分", position = 3),
                key("extra", "额外", KeyTypes.NUMBER, unit = "次/分", position = 4),
            ),
        )
        assertEquals(listOf("high", "pulse"), TrendCalculator.defaultNumericKeyIds(bp, weird))

        // No numeric keys -> empty selection.
        assertTrue(TrendCalculator.defaultNumericKeyIds(bp, scope(emptyList(), listOf(timeKey, key("note", "备注", KeyTypes.TEXT, position = 1)))).isEmpty())
    }

    @Test
    fun `numeric selection resolves valid subsets and falls back on invalid state`() {
        val bp = form("bp", "血压记录", PresetTypes.BLOOD_PRESSURE)
        val custom = form("custom", "自定义", null)
        val sc = scope(emptyList(), listOf(timeKey, highKey, lowKey, pulseKey))

        assertEquals(listOf("high", "low"), TrendCalculator.resolveNumericKeyIds(listOf("high", "low"), bp, sc))
        // Selection order is preserved (it defines the series colors).
        assertEquals(listOf("low", "high"), TrendCalculator.resolveNumericKeyIds(listOf("low", "high"), bp, sc))
        // A valid selection of one key is kept.
        assertEquals(listOf("high"), TrendCalculator.resolveNumericKeyIds(listOf("high"), bp, sc))
        assertEquals(listOf("low"), TrendCalculator.resolveNumericKeyIds(listOf("low"), bp, sc))
        assertEquals(listOf("high"), TrendCalculator.resolveNumericKeyIds(listOf("high", "high"), bp, sc))
        // No remembered choice (null) -> default rule.
        assertEquals(listOf("high", "low"), TrendCalculator.resolveNumericKeyIds(null, bp, sc))
        assertEquals(listOf("high"), TrendCalculator.resolveNumericKeyIds(null, custom, sc))
        // An explicit empty selection (the user cleared every metric) stays empty (PRD v1.2.1).
        assertEquals(emptyList<String>(), TrendCalculator.resolveNumericKeyIds(emptyList(), bp, sc))
        assertEquals(emptyList<String>(), TrendCalculator.resolveNumericKeyIds(emptyList(), custom, sc))
        // If any remembered key was deleted (or is not numeric) the original non-empty
        // selection is no longer valid -> reset to the default rule, not a partial subset.
        assertEquals(listOf("high", "low"), TrendCalculator.resolveNumericKeyIds(listOf("missing", "low"), bp, sc))
        assertEquals(listOf("high", "low"), TrendCalculator.resolveNumericKeyIds(listOf("high", "missing"), bp, sc))
        assertEquals(listOf("high", "low"), TrendCalculator.resolveNumericKeyIds(listOf("missing"), bp, sc))
        // Keys without the deleted 低压值: default falls to the first numeric key.
        val withoutLow = scope(emptyList(), listOf(timeKey, highKey, pulseKey))
        assertEquals(listOf("high"), TrendCalculator.resolveNumericKeyIds(listOf("high", "low"), bp, withoutLow))
        // Mixed units / more than two ids -> default rule.
        assertEquals(listOf("high", "low"), TrendCalculator.resolveNumericKeyIds(listOf("high", "pulse"), bp, sc))
        assertEquals(listOf("high", "low"), TrendCalculator.resolveNumericKeyIds(listOf("high", "low", "pulse"), bp, sc))
        // Custom form defaults to the first numeric key and may keep any valid single metric.
        assertEquals(listOf("pulse"), TrendCalculator.resolveNumericKeyIds(listOf("pulse"), custom, sc))
        assertEquals(listOf("low"), TrendCalculator.resolveNumericKeyIds(listOf("low"), custom, sc))
        assertEquals(listOf("high"), TrendCalculator.resolveNumericKeyIds(listOf("high", "pulse"), custom, sc))
        assertEquals(listOf("high"), TrendCalculator.resolveNumericKeyIds(listOf("missing", "low"), custom, sc))

        // canAddNumericKey: same unit, room left, not already selected, must be numeric.
        assertTrue(TrendCalculator.canAddNumericKey(emptyList(), "pulse", sc))
        assertTrue(TrendCalculator.canAddNumericKey(listOf("high"), "low", sc))
        assertTrue(TrendCalculator.canAddNumericKey(listOf("low"), "high", sc))
        assertFalse(TrendCalculator.canAddNumericKey(listOf("high"), "pulse", sc)) // different unit
        assertFalse(TrendCalculator.canAddNumericKey(listOf("high", "low"), "pulse", sc)) // already 2
        assertFalse(TrendCalculator.canAddNumericKey(listOf("high"), "high", sc)) // already selected
        assertFalse(TrendCalculator.canAddNumericKey(listOf("high", "low"), "low", sc))
        assertFalse(TrendCalculator.canAddNumericKey(emptyList(), "missing", sc))
        assertFalse(TrendCalculator.canAddNumericKey(listOf("high", "low"), "t", sc)) // not a numeric key

        // Toggle (current selection is already resolved; empty means "nothing selected").
        assertEquals(listOf("high"), TrendCalculator.toggleNumericKey(listOf("high", "low"), "low", bp, sc))
        assertEquals(listOf("low"), TrendCalculator.toggleNumericKey(listOf("high", "low"), "high", bp, sc))
        // Last selected metric can be removed -> empty selection (PRD v1.2.1).
        assertEquals(emptyList<String>(), TrendCalculator.toggleNumericKey(listOf("high"), "high", bp, sc))
        assertEquals(emptyList<String>(), TrendCalculator.toggleNumericKey(listOf("low"), "low", bp, sc))
        assertEquals(emptyList<String>(), TrendCalculator.toggleNumericKey(emptyList(), "missing", bp, sc))
        assertEquals(listOf("high", "low"), TrendCalculator.toggleNumericKey(listOf("high"), "low", bp, sc))
        assertEquals(listOf("high"), TrendCalculator.toggleNumericKey(listOf("high"), "pulse", bp, sc)) // wrong unit
        assertEquals(listOf("high", "low"), TrendCalculator.toggleNumericKey(listOf("high", "low"), "pulse", bp, sc)) // max 2
        assertEquals(listOf("low", "high"), TrendCalculator.toggleNumericKey(listOf("low"), "high", bp, sc))
        // A stale remembered pair (one key deleted) resolves to the default before toggling.
        assertEquals(listOf("high"), TrendCalculator.toggleNumericKey(listOf("high", "low"), "low", bp, withoutLow))
        // Custom form: once the selection is empty, any single metric can be chosen.
        assertEquals(listOf("low"), TrendCalculator.toggleNumericKey(emptyList(), "low", custom, sc))
        assertEquals(emptyList<String>(), TrendCalculator.toggleNumericKey(listOf("high"), "high", custom, sc))
    }

    @Test
    fun `clearing all metrics makes every unit group reachable`() {
        val bp = form("bp", "血压记录", PresetTypes.BLOOD_PRESSURE)
        val sc = scope(emptyList(), listOf(timeKey, highKey, lowKey, pulseKey))

        // Default pair [高压值, 低压值] -> remove high -> remove low -> nothing selected.
        val afterHigh = TrendCalculator.toggleNumericKey(listOf("high", "low"), "high", bp, sc)
        assertEquals(listOf("low"), afterHigh)
        val cleared = TrendCalculator.toggleNumericKey(afterHigh, "low", bp, sc)
        assertEquals(emptyList<String>(), cleared)

        // The reported bug: once all metrics are cleared, 次/分 心率 is reachable.
        val heartOnly = TrendCalculator.toggleNumericKey(cleared, "pulse", bp, sc)
        assertEquals(listOf("pulse"), heartOnly)
        // While 心率 is selected, mmHg metrics stay disabled until it is cleared again.
        assertEquals(listOf("pulse"), TrendCalculator.toggleNumericKey(heartOnly, "high", bp, sc))
        assertEquals(emptyList<String>(), TrendCalculator.toggleNumericKey(heartOnly, "pulse", bp, sc))

        // A second 次/分 metric can be added alongside 心率; clearing again returns to mmHg.
        val heartAndExtra = scope(
            emptyList(),
            listOf(
                timeKey,
                highKey,
                lowKey,
                pulseKey,
                key("pulse2", "脉搏", KeyTypes.NUMBER, unit = "次/分", position = 4),
            ),
        )
        assertEquals(
            listOf("pulse", "pulse2"),
            TrendCalculator.toggleNumericKey(listOf("pulse"), "pulse2", bp, heartAndExtra),
        )
        val emptyAgain = TrendCalculator.toggleNumericKey(heartOnly, "pulse", bp, sc)
        assertEquals(emptyList<String>(), emptyAgain)
        val backToBp = TrendCalculator.toggleNumericKey(TrendCalculator.toggleNumericKey(emptyAgain, "high", bp, sc), "low", bp, sc)
        assertEquals(listOf("high", "low"), backToBp)

        // An empty selection produces no series and is rendered as the "choose metrics" prompt.
        val emptyTrend = TrendCalculator.numericTrend(sc, TrendRange.LAST_7, emptyList())
        assertFalse(emptyTrend.hasData)
        assertTrue(emptyTrend.series.isEmpty())
        assertEquals(0, emptyTrend.includedRecordCount)
    }

    @Test
    fun `default form prefers recorded forms then the blood pressure preset then the first form`() {
        val f1 = form("f1", "自定义1", null, position = 0)
        val f2 = form("f2", "血压记录", PresetTypes.BLOOD_PRESSURE, position = 1)
        val f3 = form("f3", "自定义2", null, position = 2)
        val f4 = form("f4", "自定义3", null, position = 3)
        val forms = listOf(f4, f2, f1, f3) // deliberately unsorted

        // 1) First form in list order that has records.
        assertEquals(f3, TrendCalculator.defaultForm(forms, mapOf("f3" to 2, "f4" to 5)))
        assertEquals(f1, TrendCalculator.defaultForm(forms, mapOf("f1" to 1, "f4" to 5)))
        // 2) No records at all -> preset blood pressure form (even if not first).
        assertEquals(f2, TrendCalculator.defaultForm(forms, emptyMap()))
        // 3) No preset BP -> first form in order.
        assertEquals(f1, TrendCalculator.defaultForm(listOf(f4, f1, f3), emptyMap()))
        // 4) No forms -> null.
        assertNull(TrendCalculator.defaultForm(emptyList(), emptyMap()))

        // Remembered form is kept when it still exists, even without records.
        assertEquals(f1, TrendCalculator.resolveForm(forms, mapOf("f3" to 2), "f1"))
        assertEquals(f3, TrendCalculator.resolveForm(forms, mapOf("f3" to 2), "deleted"))
        assertEquals(f3, TrendCalculator.resolveForm(forms, mapOf("f3" to 2), null))
        assertEquals(f2, TrendCalculator.resolveForm(forms, emptyMap(), "deleted"))
        assertNull(TrendCalculator.resolveForm(emptyList(), emptyMap(), "any"))
    }

    @Test
    fun `usable keys rule treats only the record time key as unusable`() {
        val note = key("note", "备注", KeyTypes.TEXT, position = 1)
        val otherDateTime = key("visit", "复诊时间", KeyTypes.DATETIME, position = 2)

        assertFalse(TrendCalculator.hasUsableKeys(emptyList(), "t"))
        assertFalse(TrendCalculator.hasUsableKeys(listOf(timeKey), "t"))
        assertTrue(TrendCalculator.hasUsableKeys(listOf(timeKey, note), "t"))
        // A datetime key that is not the record-time key is a usable field.
        assertTrue(TrendCalculator.hasUsableKeys(listOf(timeKey, otherDateTime), "t"))
        assertTrue(TrendCalculator.hasUsableKeys(listOf(otherDateTime), "t")) // no time key designated
        // No designated time key: all keys are usable.
        assertTrue(TrendCalculator.hasUsableKeys(listOf(timeKey, note), null))
        // A stale timeKeyId not present in the keys leaves all keys usable.
        assertTrue(TrendCalculator.hasUsableKeys(listOf(note), "deleted"))
    }

    @Test
    fun `large input stays linear and sums match for frequency`() {
        val keys = listOf(timeKey, highKey)
        val records = (0 until 10_000).map { i ->
            val day = today.minusDays((i % 30).toLong())
            dateRec("r$i", day, 8, i % 60, extra = numericExtra(high = (100 + i % 50).toDouble()))
        }
        val sc = scope(records, keys)
        val chart = TrendCalculator.frequency(sc, TrendRange.LAST_30)
        assertEquals(30, chart.buckets.size) // today-29..today -> 30 daily buckets
        assertEquals(10_000, chart.totalRecords)
        assertEquals(10_000, chart.buckets.sumOf { it.count })
        val trend = TrendCalculator.numericTrend(sc, TrendRange.LAST_30, listOf("high"))
        assertEquals(10_000, trend.includedRecordCount)
        assertEquals(10_000, trend.series[0].points.size)
        assertEquals(10_000, trend.totalRecordCount)
    }

    // ------------------------------------------------------------------
    // v1.3: numeric trend scope (X53)
    // ------------------------------------------------------------------

    @Test
    fun `numeric trend only uses top-level numeric projects and excludes extension fields`() {
        val ext = extKey(
            id = "ext",
            name = "菜品明细",
            position = 2,
            fields = listOf(dictField(), numberField(id = "f-qty", label = "热量", unit = "千卡")),
        )
        val extOnly = extKey(
            id = "extOnly",
            name = "运动明细",
            position = 3,
            fields = listOf(numberField(id = "f-min", label = "时长", unit = "分钟")),
        )
        val items = listOf(item("i1", "米饭", 0))
        fun extValue(qty: Double) = extRows(row(itemId = "i1", qty = qty))

        val records = listOf(
            dateRec(
                "r1", LocalDate.of(2026, 12, 20),
                extra = mapOf("high" to FieldValue.Num(120.0), "ext" to extValue(300.0)),
            ),
            dateRec("r2", LocalDate.of(2026, 12, 21), extra = mapOf("ext" to extValue(450.0))),
            dateRec("r3", LocalDate.of(2026, 12, 22), extra = mapOf("high" to FieldValue.Num(130.0))),
        )
        val sc = scope(records, listOf(timeKey, highKey, ext, extOnly), projectItems = items)

        // Only top-level numeric projects are candidates: extension projects and their
        // numeric sub-fields never enter the metric list.
        assertEquals(listOf("high"), TrendCalculator.numericKeys(sc).map { it.id })
        assertEquals(listOf("high"), TrendCalculator.defaultNumericKeyIds(form(), sc))

        val noTopNumeric = scope(records, listOf(timeKey, ext, extOnly), projectItems = items)
        assertTrue(TrendCalculator.numericKeys(noTopNumeric).isEmpty())
        assertFalse(TrendChartType.NUMERIC in TrendCalculator.availableChartTypes(noTopNumeric, TrendRange.LAST_30))
        // ext has a dictionary field -> custom default is distribution, never numeric.
        assertEquals(
            listOf(TrendChartType.FREQUENCY, TrendChartType.DISTRIBUTION),
            TrendCalculator.availableChartTypes(noTopNumeric, TrendRange.LAST_30),
        )
        assertEquals(
            TrendChartType.DISTRIBUTION,
            TrendCalculator.defaultChartType(form(), noTopNumeric, TrendRange.LAST_30),
        )
        assertEquals(
            TrendChartType.DISTRIBUTION,
            TrendCalculator.resolveChartType(form(), noTopNumeric, TrendRange.LAST_30, TrendChartType.NUMERIC),
        )
        // Extension projects without a dictionary field only leave frequency available.
        val noDictExtOnly = scope(emptyList(), listOf(timeKey, extOnly))
        assertEquals(listOf(TrendChartType.FREQUENCY), TrendCalculator.availableChartTypes(noDictExtOnly, TrendRange.LAST_30))
        assertEquals(TrendChartType.FREQUENCY, TrendCalculator.defaultChartType(form(), noDictExtOnly, TrendRange.LAST_30))

        // Numeric series / points / unit only come from top-level numeric projects:
        // passing extension ids is ignored and extension rows never add data points.
        val trend = TrendCalculator.numericTrend(sc, TrendRange.LAST_30, listOf("high", "ext", "extOnly"))
        assertEquals(listOf("high"), trend.series.map { it.keyId })
        assertEquals("mmHg", trend.unit)
        assertEquals(3, trend.totalRecordCount)
        assertEquals(2, trend.includedRecordCount) // r1 + r3; r2 only has extension rows
        assertEquals(2, trend.includedPointCount)
        assertEquals(listOf("r1", "r3"), trend.series.first().points.map { it.recordId })

        val extOnlyTrend = TrendCalculator.numericTrend(noTopNumeric, TrendRange.LAST_30, listOf("ext", "extOnly"))
        assertFalse(extOnlyTrend.hasData)
        assertTrue(extOnlyTrend.series.isEmpty())
        assertEquals(0, extOnlyTrend.includedRecordCount)
        assertEquals(0, extOnlyTrend.includedPointCount)
        assertNull(extOnlyTrend.yAxis)
        assertEquals(3, extOnlyTrend.totalRecordCount)
    }

    @Test
    fun `extension rows never increase record frequency`() {
        val ext = extKey("ext", position = 1)
        val items = listOf(item("i1", "米饭", 0), item("i2", "青菜", 1))
        val records = listOf(
            // One meal with three dish rows = one record = one frequency count.
            dateRec(
                "r1", LocalDate.of(2026, 12, 20),
                extra = mapOf(
                    "ext" to extRows(
                        row(itemId = "i1", qty = 1.0),
                        row(itemId = "i2", qty = 1.0),
                        row(itemId = "i1", qty = 2.0),
                    )
                ),
            ),
            dateRec("r2", LocalDate.of(2026, 12, 21), extra = mapOf("ext" to extRows(row(itemId = "i2", qty = 1.0)))),
            dateRec("r3", LocalDate.of(2026, 12, 22), extra = mapOf("ext" to extRows(row()))), // blank row, still a record
        )
        val sc = scope(records, listOf(timeKey, ext), projectItems = items)
        val last7 = TrendCalculator.frequency(sc, TrendRange.LAST_7)
        assertEquals(3, last7.totalRecords)
        assertEquals(3, last7.buckets.sumOf { it.count })
        val all = TrendCalculator.frequency(sc, TrendRange.ALL)
        assertEquals(3, all.totalRecords)
        assertEquals(3, all.buckets.sumOf { it.count })
    }

    // ------------------------------------------------------------------
    // v1.3: base single / multi distribution with 仅本次 values (X55)
    // ------------------------------------------------------------------

    @Test
    fun `base single distribution includes temp values merges names and flags disabled names`() {
        val keys = listOf(timeKey, key("sel", "状态", KeyTypes.SINGLE_SELECT, position = 1))
        val options = listOf(
            option("o1", "良好", 0),
            option("o2", "一般", 1, disabled = true),
            option("o3", "较差", 2),
            option("o4", "未使用", 3),
        )
        val records = listOf(
            dateRec("r1", LocalDate.of(2026, 12, 20), extra = mapOf("sel" to FieldValue.Single("o1"))),
            dateRec("r2", LocalDate.of(2026, 12, 21), extra = mapOf("sel" to FieldValue.Single("", "良好"))),
            dateRec("r3", LocalDate.of(2026, 12, 22), extra = mapOf("sel" to FieldValue.Single("o2"))),
            dateRec("r4", LocalDate.of(2026, 12, 23), extra = mapOf("sel" to FieldValue.Single("", "一般"))),
            dateRec("r5", LocalDate.of(2026, 12, 24), extra = mapOf("sel" to FieldValue.Single("", " 很好 "))),
            dateRec("r6", LocalDate.of(2026, 12, 25), extra = mapOf("sel" to FieldValue.Single("", "很好"))),
            dateRec("r7", LocalDate.of(2026, 12, 26)),
            dateRec("rOut", LocalDate.of(2026, 10, 1), extra = mapOf("sel" to FieldValue.Single("o3"))),
        )
        val chart = TrendCalculator.distribution(scope(records, keys, options), TrendRange.LAST_30, "sel")

        assertEquals(TrendDateRange(LocalDate.of(2026, 11, 27), today), chart.range)
        assertEquals(7, chart.totalRecordCount)
        assertEquals(6, chart.valuedRecordCount)
        assertEquals(6, chart.totalCount)
        assertTrue(chart.hasData)
        assertTrue(chart.hasValuedRecords)
        assertFalse(chart.isDrug)
        assertFalse(chart.isExtension)
        assertEquals(KeyTypes.SINGLE_SELECT, chart.keyType)
        assertEquals("「状态」选项分布", chart.title)
        assertEquals(
            "按所选范围统计被选中次数；有值记录 6 条；多选按每个选中名称各计 1 次（同名合并）；含仅本次值",
            chart.subtitle,
        )

        // 良好 (saved + temp), 一般 (disabled saved + temp), 很好 (pure temp) all count 2.
        // Ties keep saved option order first, then pure temp first-appearance order.
        assertEquals(listOf("o1", "o2", "temp:很好"), chart.entries.map { it.id })
        assertEquals(listOf("良好", "一般", "很好"), chart.entries.map { it.label })
        assertEquals(listOf(2, 2, 2), chart.entries.map { it.count })
        assertEquals(listOf(false, true, false), chart.entries.map { it.disabled })
        assertEquals(listOf(true, true, false), chart.entries.map { it.saved })
        assertEquals(listOf(0, 1, 0), chart.entries.map { it.position })
        assertTrue(chart.entries.none { it.id == "o4" || it.id == "o3" })
    }

    @Test
    fun `base multi distribution counts distinct names per record including temp values and merges same names`() {
        val keys = listOf(timeKey, key("msel", "症状", KeyTypes.MULTI_SELECT, position = 1))
        val options = listOf(
            option("s1", "头痛", 0, keyId = "msel"),
            option("s2", "乏力", 1, keyId = "msel"),
            option("s3", "恶心", 2, disabled = true, keyId = "msel"),
            option("s4", "未选", 3, keyId = "msel"),
        )
        val records = listOf(
            dateRec("r1", LocalDate.of(2026, 12, 20), extra = mapOf("msel" to FieldValue.Multi(listOf("s1"), listOf("头晕")))),
            dateRec("r2", LocalDate.of(2026, 12, 21), extra = mapOf("msel" to FieldValue.Multi(listOf("s1", "s2"), listOf("头痛", "头晕")))),
            dateRec("r3", LocalDate.of(2026, 12, 22), extra = mapOf("msel" to FieldValue.Multi(listOf("s1", "s1"), listOf("头晕", "头晕")))),
            dateRec("r4", LocalDate.of(2026, 12, 23), extra = mapOf("msel" to FieldValue.Multi(emptyList(), listOf("疲劳")))),
            dateRec("r5", LocalDate.of(2026, 12, 24), extra = mapOf("msel" to FieldValue.Multi(listOf("s3"), emptyList()))),
            dateRec("r6", LocalDate.of(2026, 12, 25), extra = mapOf("msel" to FieldValue.Multi(emptyList(), emptyList()))),
            dateRec("r7", LocalDate.of(2026, 12, 26)),
            dateRec("rOut", LocalDate.of(2026, 10, 1), extra = mapOf("msel" to FieldValue.Multi(listOf("s4")))),
        )
        val chart = TrendCalculator.distribution(scope(records, keys, options), TrendRange.LAST_30, "msel")

        assertEquals(7, chart.totalRecordCount)
        assertEquals(5, chart.valuedRecordCount) // r1..r5; r6 empty, r7 missing
        assertEquals(9, chart.totalCount) // 头痛3 + 头晕3 + 乏力1 + 恶心1 + 疲劳1 > M
        assertTrue(chart.hasData)
        assertTrue(chart.hasValuedRecords)
        assertEquals("「症状」选项分布", chart.title)
        assertEquals(
            "按所选范围统计被选中次数；有值记录 5 条；多选按每个选中名称各计 1 次（同名合并）；含仅本次值",
            chart.subtitle,
        )
        // 头痛: r1 saved, r2 saved+temp merged once, r3 duplicate saved once = 3.
        // 头晕: r1 temp, r2 temp, r3 duplicate temp once = 3 (pure temp, first seen in r1).
        // 乏力1 / 恶心1 (disabled) / 疲劳1: saved order before pure temp for the same count.
        assertEquals(listOf("s1", "temp:头晕", "s2", "s3", "temp:疲劳"), chart.entries.map { it.id })
        assertEquals(listOf("头痛", "头晕", "乏力", "恶心", "疲劳"), chart.entries.map { it.label })
        assertEquals(listOf(3, 3, 1, 1, 1), chart.entries.map { it.count })
        assertEquals(listOf(false, false, false, true, false), chart.entries.map { it.disabled })
        assertEquals(listOf(true, false, true, true, false), chart.entries.map { it.saved })
        assertEquals(listOf(0, 0, 1, 2, 1), chart.entries.map { it.position })
    }

    @Test
    fun `distribution keeps saved ids untrimmed so padded and whitespace-only ids still count`() {
        // L4：保存项 ID 按原始值精确匹配，不 trim；" o1 " / " " / "  " 等合法非空 ID 不应漏计，
        // 且 "o1" 不会被误并入 " o1 " 的桶。
        val selKey = key("sel", "状态", KeyTypes.SINGLE_SELECT, position = 1)
        val mselKey = key("msel", "症状", KeyTypes.MULTI_SELECT, position = 2)
        val drugKey = key("drugs", "药品明细", KeyTypes.DRUG_ITEMS, position = 3)
        val ext = extKey("ext", "带空格条目", position = 4)
        val keys = listOf(timeKey, selKey, mselKey, drugKey, ext)
        val options = listOf(
            option(" o1 ", "带空格", 0, keyId = "sel"),
            option(" ", "仅空格", 1, keyId = "sel"),
            option(" m1 ", "多选带空格", 0, keyId = "msel"),
            option("  ", "多选仅空格", 1, keyId = "msel"),
        )
        val drugs = listOf(drug(" d1 ", "带空格药", 0))
        val items = listOf(item(" i1 ", "带空格条目", 0, projectId = "ext"))
        val records = listOf(
            dateRec(
                "r1", LocalDate.of(2026, 12, 20),
                extra = mapOf(
                    "sel" to FieldValue.Single(" o1 "),
                    "msel" to FieldValue.Multi(listOf(" m1 ")),
                    "drugs" to FieldValue.Drugs(listOf(DrugItemValue(" d1 ", 1.0))),
                    "ext" to extRows(row(itemId = " i1 ", qty = 1.0)),
                ),
            ),
            dateRec(
                "r2", LocalDate.of(2026, 12, 21),
                extra = mapOf(
                    "sel" to FieldValue.Single(" "),
                    "msel" to FieldValue.Multi(listOf("  ")),
                    "drugs" to FieldValue.Drugs(listOf(DrugItemValue(" d1 ", 1.0))),
                    "ext" to extRows(row(itemId = " i1 ", qty = 1.0)),
                ),
            ),
            dateRec("r3", LocalDate.of(2026, 12, 22), extra = mapOf("sel" to FieldValue.Single("o1"))),
            dateRec("r4", LocalDate.of(2026, 12, 23)),
        )
        val sc = scope(records, keys, options = options, drugs = drugs, projectItems = items)

        // 单选：两个保存项 ID 各计 1；r3 的 "o1" 是未知 ID，计入有值记录但不并入 " o1 " 桶。
        val single = TrendCalculator.distribution(sc, TrendRange.LAST_30, "sel")
        assertEquals(listOf(" o1 ", " "), single.entries.map { it.id })
        assertEquals(listOf("带空格", "仅空格"), single.entries.map { it.label })
        assertEquals(listOf(1, 1), single.entries.map { it.count })
        assertEquals(listOf(0, 1), single.entries.map { it.position })
        assertEquals(2, single.totalCount)
        assertEquals(3, single.valuedRecordCount)
        assertEquals(4, single.totalRecordCount)

        // 多选：带空格 ID 与仅空格 ID 均精确命中。
        val multi = TrendCalculator.distribution(sc, TrendRange.LAST_30, "msel")
        assertEquals(listOf(" m1 ", "  "), multi.entries.map { it.id })
        assertEquals(listOf("多选带空格", "多选仅空格"), multi.entries.map { it.label })
        assertEquals(listOf(1, 1), multi.entries.map { it.count })
        assertEquals(2, multi.totalCount)
        assertEquals(2, multi.valuedRecordCount)

        // 药品明细：drugId 不 trim，带空格 ID 命中药品字典。
        val drugChart = TrendCalculator.distribution(sc, TrendRange.LAST_30, "drugs")
        assertTrue(drugChart.isDrug)
        assertEquals(listOf(" d1 "), drugChart.entries.map { it.id })
        assertEquals(listOf("带空格药"), drugChart.entries.map { it.label })
        assertEquals(listOf(2), drugChart.entries.map { it.count })
        assertEquals(2, drugChart.totalCount)
        assertEquals(2, drugChart.valuedRecordCount)

        // 扩展字典条目：itemId 不 trim，带空格 ID 命中项目字典条目。
        val extChart = TrendCalculator.distribution(sc, TrendRange.LAST_30, "ext")
        assertTrue(extChart.isExtension)
        assertEquals(listOf(" i1 "), extChart.entries.map { it.id })
        assertEquals(listOf("带空格条目"), extChart.entries.map { it.label })
        assertEquals(listOf(2), extChart.entries.map { it.count })
        assertEquals(2, extChart.totalCount)
        assertEquals(2, extChart.valuedRecordCount)
    }

    // ------------------------------------------------------------------
    // v1.3: extension item distribution (X55, B69)
    // ------------------------------------------------------------------

    @Test
    fun `extension item distribution counts non-empty rows merges names flags disabled and reports M and N`() {
        val ext = extKey("ext", "菜品明细", position = 1)
        val keys = listOf(timeKey, ext)
        val items = listOf(
            item("i1", "米饭", 0),
            item("i2", "清炒时蔬", 1),
            item("i3", "红烧肉", 2, disabled = true),
            item("i4", "未使用", 3),
        )
        val records = listOf(
            dateRec(
                "r1", LocalDate.of(2026, 12, 20),
                extra = mapOf("ext" to extRows(row(itemId = "i1", qty = 1.0), row(itemId = "i2", qty = 1.0))),
            ),
            dateRec(
                "r2", LocalDate.of(2026, 12, 21),
                extra = mapOf(
                    "ext" to extRows(
                        row(itemId = "i1", qty = 1.0),
                        row(itemId = "i1", qty = 2.0),
                        row(itemId = "i2", qty = 1.0),
                        row(itemName = "清炒时蔬", qty = 1.0),
                        row(itemName = "凉拌黄瓜", qty = 1.0),
                    )
                ),
            ),
            dateRec(
                "r3", LocalDate.of(2026, 12, 22),
                extra = mapOf(
                    "ext" to extRows(
                        row(itemId = "i3", qty = 1.0),
                        row(itemName = "红烧肉", qty = 1.0),
                        row(itemName = " 凉拌黄瓜 ", qty = 1.0),
                    )
                ),
            ),
            dateRec("r4", LocalDate.of(2026, 12, 23), extra = mapOf("ext" to extRows(row()))), // blank row only
            dateRec("r5", LocalDate.of(2026, 12, 24)), // no extension value
            dateRec("r6", LocalDate.of(2026, 12, 25), extra = mapOf("ext" to extRows(row(qty = 2.0)))), // non-empty row, no item
            dateRec("rOut", LocalDate.of(2026, 10, 1), extra = mapOf("ext" to extRows(row(itemId = "i4")))),
        )
        val chart = TrendCalculator.distribution(scope(records, keys, projectItems = items), TrendRange.LAST_30, "ext")

        assertTrue(chart.isExtension)
        assertFalse(chart.isDrug)
        assertEquals(KeyTypes.EXTENSION, chart.keyType)
        assertEquals("菜品明细", chart.keyName)
        assertEquals(6, chart.totalRecordCount) // r1..r6; rOut outside the range
        assertEquals(4, chart.valuedRecordCount) // r1, r2, r3, r6; r4 blank row, r5 no value
        assertEquals(10, chart.totalCount) // 米饭3 + 清炒时蔬3 + 红烧肉2 + 凉拌黄瓜2
        assertTrue(chart.hasData)
        assertTrue(chart.hasValuedRecords)
        assertEquals("「菜品明细」条目分布", chart.title)
        assertEquals("按条目行统计，一行计 1 次；有值记录 4 条；含仅本次值", chart.subtitle)

        // 米饭 3 (r1 + two rows in r2); 清炒时蔬 3 (saved rows + temp rows, merged);
        // 红烧肉 2 (disabled saved + temp, still flagged disabled); 凉拌黄瓜 2 (pure temp).
        assertEquals(listOf("i1", "i2", "i3", "temp:凉拌黄瓜"), chart.entries.map { it.id })
        assertEquals(listOf("米饭", "清炒时蔬", "红烧肉", "凉拌黄瓜"), chart.entries.map { it.label })
        assertEquals(listOf(3, 3, 2, 2), chart.entries.map { it.count })
        assertEquals(listOf(false, false, true, false), chart.entries.map { it.disabled })
        assertEquals(listOf(true, true, true, false), chart.entries.map { it.saved })
        assertEquals(listOf(0, 1, 2, 0), chart.entries.map { it.position })
        assertTrue(chart.entries.none { it.id == "i4" })
    }

    @Test
    fun `extension item tie order uses saved item order then temp first appearance in record order`() {
        val ext = extKey("ext", "菜品明细", position = 1)
        val items = listOf(
            item("iA", "A", 0),
            item("iB", "B", 1),
            item("iC", "C", 2),
        )
        val records = listOf(
            // Effective time order decides first appearance first; within the same effective
            // time createdAt then record id decide (scan order).
            dateRec("a", LocalDate.of(2026, 12, 20), extra = mapOf("ext" to extRows(row(itemName = "Temp1"), row(itemName = "B")))),
            dateRec(
                "b", LocalDate.of(2026, 12, 21),
                createdAt = 2000,
                extra = mapOf("ext" to extRows(row(itemName = "LateCreate"))),
            ),
            dateRec(
                "c", LocalDate.of(2026, 12, 21),
                createdAt = 1000,
                extra = mapOf("ext" to extRows(row(itemName = "EarlyCreate"))),
            ),
            dateRec(
                "d", LocalDate.of(2026, 12, 21),
                createdAt = 1000,
                extra = mapOf("ext" to extRows(row(itemName = "EarlyId"))),
            ),
        )
        val chart = TrendCalculator.distribution(
            scope(records, listOf(timeKey, ext), projectItems = items),
            TrendRange.LAST_30,
            "ext",
        )

        assertEquals(4, chart.totalRecordCount)
        assertEquals(4, chart.valuedRecordCount)
        assertEquals(5, chart.totalCount)
        // B is saved (item order) and merges the temp "B"; merged names use item order, so B
        // sorts before the pure temp names even though Temp1 first appeared in the same record.
        // Pure temps: Temp1 (12-20), EarlyCreate (c), EarlyId (d), LateCreate (b, createdAt 2000).
        assertEquals(listOf("iB", "temp:temp1", "temp:earlycreate", "temp:earlyid", "temp:latecreate"), chart.entries.map { it.id })
        assertEquals(listOf("B", "Temp1", "EarlyCreate", "EarlyId", "LateCreate"), chart.entries.map { it.label })
        assertEquals(listOf(1, 1, 1, 1, 1), chart.entries.map { it.count })
        assertEquals(listOf(true, false, false, false, false), chart.entries.map { it.saved })
        assertEquals(listOf(1, 0, 1, 2, 3), chart.entries.map { it.position })
        assertTrue(chart.entries.none { it.id == "iA" || it.id == "iC" }) // zero counts are hidden
    }

    @Test
    fun `extension item distribution with an empty dictionary uses temp names and falls back like record formatting`() {
        val ext = extKey("ext", "菜品明细", position = 1)
        val records = listOf(
            dateRec(
                "r1", LocalDate.of(2026, 12, 20),
                extra = mapOf("ext" to extRows(row(itemName = "清炒时蔬"), row(itemName = "清炒时蔬"))),
            ),
            dateRec(
                "r2", LocalDate.of(2026, 12, 21),
                extra = mapOf(
                    "ext" to extRows(
                        row(itemId = "ghost", itemName = "临时回退"), // unknown itemId -> itemName fallback
                        row(itemId = "ghost"), // unknown saved id only -> counts toward M, no entry
                        row(itemId = "otherItem"), // item of another project -> no name in this dimension
                        row(qty = 1.0), // non-dictionary value only -> counts toward M, no entry
                    )
                ),
            ),
        )
        // The current project's dictionary is empty; an item of another extension project must
        // not leak into this dimension.
        val sc = scope(
            records,
            listOf(timeKey, ext),
            projectItems = listOf(item("otherItem", "别项目条目", 0, projectId = "other")),
        )

        // Dimension availability is structural: a dictionary field with zero items is enough.
        assertEquals(listOf("ext"), TrendCalculator.availableDistributionKeys(sc, TrendRange.LAST_30).map { it.id })
        val chart = TrendCalculator.distribution(sc, TrendRange.LAST_30, "ext")
        assertEquals(2, chart.totalRecordCount)
        assertEquals(2, chart.valuedRecordCount)
        assertEquals(3, chart.totalCount)
        assertEquals(listOf("清炒时蔬", "临时回退"), chart.entries.map { it.label })
        assertEquals(listOf(2, 1), chart.entries.map { it.count })
        assertEquals(listOf(false, false), chart.entries.map { it.disabled })
        assertEquals(listOf(false, false), chart.entries.map { it.saved })
        assertEquals(listOf(0, 1), chart.entries.map { it.position })
        assertEquals("「菜品明细」条目分布", chart.title)
        assertEquals("按条目行统计，一行计 1 次；有值记录 2 条；含仅本次值", chart.subtitle)
    }

    @Test
    fun `distribution name aggregation trims and ignores English case for base and extension dimensions`() {
        // Extension: saved "Salad" + temp "salad"/" SALAD " merge; pure temp "Yogurt"/"yogurt" merge.
        val ext = extKey("ext", "菜品明细", position = 1)
        val items = listOf(item("i1", "Salad", 0))
        val extRecords = listOf(
            dateRec(
                "r1", LocalDate.of(2026, 12, 20),
                extra = mapOf("ext" to extRows(row(itemId = "i1"), row(itemName = "salad"))),
            ),
            dateRec(
                "r2", LocalDate.of(2026, 12, 21),
                extra = mapOf("ext" to extRows(row(itemName = " SALAD "), row(itemName = "Yogurt"))),
            ),
            dateRec("r3", LocalDate.of(2026, 12, 22), extra = mapOf("ext" to extRows(row(itemName = "yogurt")))),
        )
        val extChart = TrendCalculator.distribution(
            scope(extRecords, listOf(timeKey, ext), projectItems = items),
            TrendRange.LAST_30,
            "ext",
        )
        assertEquals(listOf("Salad", "Yogurt"), extChart.entries.map { it.label })
        assertEquals(listOf(3, 2), extChart.entries.map { it.count })
        assertEquals(listOf("i1", "temp:yogurt"), extChart.entries.map { it.id })
        assertEquals(listOf(false, false), extChart.entries.map { it.disabled })
        assertEquals(listOf(true, false), extChart.entries.map { it.saved })
        assertEquals(3, extChart.valuedRecordCount)
        assertEquals(5, extChart.totalCount)

        // Base multi: saved "Salad" + temp "salad" in one record counts once; " SALAD " merges;
        // pure temps "Yogurt"/"yogurt" merge.
        val keys = listOf(timeKey, key("msel", "食物", KeyTypes.MULTI_SELECT, position = 1))
        val options = listOf(option("o1", "Salad", 0, keyId = "msel"))
        val baseRecords = listOf(
            dateRec("b1", LocalDate.of(2026, 12, 20), extra = mapOf("msel" to FieldValue.Multi(listOf("o1"), listOf("salad")))),
            dateRec("b2", LocalDate.of(2026, 12, 21), extra = mapOf("msel" to FieldValue.Multi(emptyList(), listOf(" SALAD ")))),
            dateRec("b3", LocalDate.of(2026, 12, 22), extra = mapOf("msel" to FieldValue.Multi(emptyList(), listOf("Yogurt")))),
            dateRec("b4", LocalDate.of(2026, 12, 23), extra = mapOf("msel" to FieldValue.Multi(emptyList(), listOf("yogurt")))),
        )
        val baseChart = TrendCalculator.distribution(scope(baseRecords, keys, options), TrendRange.LAST_30, "msel")
        assertEquals(listOf("Salad", "Yogurt"), baseChart.entries.map { it.label })
        assertEquals(listOf(2, 2), baseChart.entries.map { it.count })
        assertEquals(listOf("o1", "temp:yogurt"), baseChart.entries.map { it.id })
        assertEquals(listOf(true, false), baseChart.entries.map { it.saved })
        assertEquals(4, baseChart.valuedRecordCount)
        assertEquals(4, baseChart.totalCount)
    }

    @Test
    fun `distribution uses current saved names and keeps temp names untouched after renames`() {
        // Extension: item i1 is currently named 白米饭; a historical temp row still says 米饭.
        val ext = extKey("ext", "菜品明细", position = 1)
        val items = listOf(item("i1", "白米饭", 0))
        val extRecords = listOf(
            dateRec("r1", LocalDate.of(2026, 12, 20), extra = mapOf("ext" to extRows(row(itemId = "i1")))),
            dateRec("r2", LocalDate.of(2026, 12, 21), extra = mapOf("ext" to extRows(row(itemName = "米饭")))),
        )
        val extChart = TrendCalculator.distribution(
            scope(extRecords, listOf(timeKey, ext), projectItems = items),
            TrendRange.LAST_30,
            "ext",
        )
        assertEquals(listOf("白米饭", "米饭"), extChart.entries.map { it.label })
        assertEquals(listOf(1, 1), extChart.entries.map { it.count })
        assertEquals(listOf(true, false), extChart.entries.map { it.saved })

        // Base single: option o1 is currently named 新状态; a temp value still says 旧状态.
        val keys = listOf(timeKey, key("sel", "状态", KeyTypes.SINGLE_SELECT, position = 1))
        val options = listOf(option("o1", "新状态", 0))
        val baseRecords = listOf(
            dateRec("b1", LocalDate.of(2026, 12, 20), extra = mapOf("sel" to FieldValue.Single("o1"))),
            dateRec("b2", LocalDate.of(2026, 12, 21), extra = mapOf("sel" to FieldValue.Single("", "旧状态"))),
        )
        val baseChart = TrendCalculator.distribution(scope(baseRecords, keys, options), TrendRange.LAST_30, "sel")
        assertEquals(listOf("新状态", "旧状态"), baseChart.entries.map { it.label })
        assertEquals(listOf(1, 1), baseChart.entries.map { it.count })
        assertEquals(listOf(true, false), baseChart.entries.map { it.saved })
    }

    // ------------------------------------------------------------------
    // v1.3: dimension availability, defaults and range fallbacks (X54)
    // ------------------------------------------------------------------

    @Test
    fun `distribution dimensions include dictionary extensions and exclude extension subfields`() {
        val dictExt = extKey("dictExt", "菜品明细", position = 1)
        val noDictExt = extKey(
            id = "noDictExt",
            name = "口味记录",
            position = 2,
            fields = listOf(
                ExtensionField(
                    id = "f-single",
                    label = "口味",
                    kind = ExtensionKinds.SINGLE_SELECT,
                    options = listOf(ExtensionOption("so1", "辣"), ExtensionOption("so2", "不辣")),
                ),
                ExtensionField(
                    id = "f-multi",
                    label = "配菜",
                    kind = ExtensionKinds.MULTI_SELECT,
                    options = listOf(ExtensionOption("mo1", "青菜"), ExtensionOption("mo2", "豆腐")),
                ),
                ExtensionField(id = "f-note", label = "备注", kind = ExtensionKinds.TEXT),
            ),
        )
        val malformedExt = key("broken", "损坏项目", KeyTypes.EXTENSION, position = 3)
        val sel = key("sel", "状态", KeyTypes.SINGLE_SELECT, position = 4)
        val drugKey = key("drugs", "药品明细", KeyTypes.DRUG_ITEMS, position = 5)
        val options = listOf(
            option("s1", "良好", 0, keyId = "sel"),
            option("s2", "一般", 1, disabled = true, keyId = "sel"),
        )
        val sc = scope(
            records = emptyList(),
            keys = listOf(drugKey, sel, malformedExt, noDictExt, dictExt, timeKey),
            options = options,
        )

        // Project order: dictExt (dictionary field), sel (>=1 option, even disabled-only),
        // drugs (no drug dictionary yet); noDictExt / broken / extension subfields excluded.
        assertEquals(listOf("dictExt", "sel"), TrendCalculator.availableDistributionKeys(sc, TrendRange.LAST_30).map { it.id })
        assertEquals("dictExt", TrendCalculator.defaultDimensionKeyId(form(), sc, TrendRange.LAST_30))

        // A drug dictionary with at least one (even disabled) drug makes the drug dimension available.
        val withDrug = scope(
            emptyList(),
            listOf(timeKey, sel, drugKey),
            options = options,
            drugs = listOf(drug("d1", "药A", 0, disabled = true)),
        )
        assertEquals(listOf("sel", "drugs"), TrendCalculator.availableDistributionKeys(withDrug, TrendRange.LAST_30).map { it.id })
        // A drug dictionary without a drug_items project adds no dimension.
        val drugsNoProject = scope(emptyList(), listOf(timeKey, sel), options = options, drugs = listOf(drug("d1", "药A", 0)))
        assertEquals(listOf("sel"), TrendCalculator.availableDistributionKeys(drugsNoProject, TrendRange.LAST_30).map { it.id })

        // A base select without options and without in-range temp values is unavailable.
        val noOptions = scope(emptyList(), listOf(timeKey, key("emptySel", "空单选", KeyTypes.SINGLE_SELECT, position = 1)))
        assertTrue(TrendCalculator.availableDistributionKeys(noOptions, TrendRange.LAST_30).isEmpty())
        assertTrue(TrendCalculator.availableDistributionKeys(noOptions, TrendRange.ALL).isEmpty())

        // Extension child single/multi-select options never become dimensions.
        assertEquals(
            listOf("dictExt"),
            TrendCalculator.availableDistributionKeys(scope(emptyList(), listOf(timeKey, dictExt, noDictExt)), TrendRange.LAST_30).map { it.id },
        )
        // Defensive distribution for an extension without a dictionary field is empty.
        val noDictChart = TrendCalculator.distribution(
            scope(emptyList(), listOf(timeKey, noDictExt)),
            TrendRange.LAST_30,
            "noDictExt",
        )
        assertTrue(noDictChart.entries.isEmpty())
        assertFalse(noDictChart.hasData)

        // A dictionary extension is available structurally even with zero items and zero records.
        val emptyDictChart = TrendCalculator.distribution(sc, TrendRange.LAST_30, "dictExt")
        assertEquals(0, emptyDictChart.valuedRecordCount)
        assertEquals(0, emptyDictChart.totalRecordCount)
        assertTrue(emptyDictChart.entries.isEmpty())
        assertFalse(emptyDictChart.hasData)
        assertFalse(emptyDictChart.hasValuedRecords)
        assertEquals("「菜品明细」条目分布", emptyDictChart.title)
        assertEquals("按条目行统计，一行计 1 次；有值记录 0 条；含仅本次值", emptyDictChart.subtitle)
    }

    @Test
    fun `temp-only base select availability and chart defaults follow the selected range`() {
        val custom = form("custom", "自定义", presetType = null)
        val tempSel = key("tempSel", "临时选择", KeyTypes.SINGLE_SELECT, position = 1)
        val ext = extKey("ext", "菜品明细", position = 2)
        val records = listOf(
            // Inside LAST_30 and ALL, but outside LAST_7 (12-20..12-26).
            dateRec("rOld", LocalDate.of(2026, 12, 10), extra = mapOf("tempSel" to FieldValue.Single("", "临时项"))),
            dateRec("rNew", LocalDate.of(2026, 12, 25)),
        )
        val sc = scope(records, listOf(timeKey, tempSel, ext))

        assertEquals(listOf("tempSel", "ext"), TrendCalculator.availableDistributionKeys(sc, TrendRange.LAST_30).map { it.id })
        assertEquals(listOf("ext"), TrendCalculator.availableDistributionKeys(sc, TrendRange.LAST_7).map { it.id })
        assertEquals(listOf("tempSel", "ext"), TrendCalculator.availableDistributionKeys(sc, TrendRange.ALL).map { it.id })
        // A remembered dimension that is unavailable in the new range falls back to the first
        // available dimension; the memory itself is retained for when the range includes temps.
        assertEquals("ext", TrendCalculator.resolveDimensionKeyId(custom, sc, TrendRange.LAST_7, "tempSel"))
        assertEquals("ext", TrendCalculator.defaultDimensionKeyId(custom, sc, TrendRange.LAST_7))
        assertEquals("tempSel", TrendCalculator.resolveDimensionKeyId(custom, sc, TrendRange.LAST_30, "tempSel"))
        assertEquals("tempSel", TrendCalculator.resolveDimensionKeyId(custom, sc, TrendRange.LAST_30, "deleted"))

        // When the temp-only project is the only candidate, LAST_7 has no dimension at all:
        // 选项分布 is hidden and the default chart falls back to 记录频次.
        val onlyTemp = scope(records, listOf(timeKey, tempSel))
        assertEquals(listOf("tempSel"), TrendCalculator.availableDistributionKeys(onlyTemp, TrendRange.LAST_30).map { it.id })
        assertTrue(TrendCalculator.availableDistributionKeys(onlyTemp, TrendRange.LAST_7).isEmpty())
        assertEquals(listOf(TrendChartType.FREQUENCY), TrendCalculator.availableChartTypes(onlyTemp, TrendRange.LAST_7))
        assertEquals(
            listOf(TrendChartType.FREQUENCY, TrendChartType.DISTRIBUTION),
            TrendCalculator.availableChartTypes(onlyTemp, TrendRange.LAST_30),
        )
        assertEquals(TrendChartType.FREQUENCY, TrendCalculator.defaultChartType(custom, onlyTemp, TrendRange.LAST_7))
        assertEquals(TrendChartType.DISTRIBUTION, TrendCalculator.defaultChartType(custom, onlyTemp, TrendRange.LAST_30))
        assertEquals(
            TrendChartType.FREQUENCY,
            TrendCalculator.resolveChartType(custom, onlyTemp, TrendRange.LAST_7, TrendChartType.DISTRIBUTION),
        )
        assertEquals(
            TrendChartType.DISTRIBUTION,
            TrendCalculator.resolveChartType(custom, onlyTemp, TrendRange.LAST_30, TrendChartType.DISTRIBUTION),
        )
        assertEquals(
            TrendChartType.DISTRIBUTION,
            TrendCalculator.resolveChartType(custom, onlyTemp, TrendRange.ALL, TrendChartType.NUMERIC),
        )

        // The dimension actually drawn in LAST_30 comes from 仅本次 values only.
        val chart = TrendCalculator.distribution(onlyTemp, TrendRange.LAST_30, "tempSel")
        assertEquals(listOf("临时项"), chart.entries.map { it.label })
        assertEquals(listOf(1), chart.entries.map { it.count })
        assertEquals(1, chart.valuedRecordCount)
        assertEquals(2, chart.totalRecordCount)
        assertEquals("「临时选择」选项分布", chart.title)

        // Base multi-select behaves the same for temp-only availability.
        val multiTemp = key("multiTemp", "临时多选", KeyTypes.MULTI_SELECT, position = 1)
        val multiScope = scope(
            records = listOf(
                dateRec(
                    "m1", LocalDate.of(2026, 12, 25),
                    extra = mapOf("multiTemp" to FieldValue.Multi(emptyList(), listOf("临时A", "临时B"))),
                )
            ),
            keys = listOf(timeKey, multiTemp),
        )
        assertEquals(listOf("multiTemp"), TrendCalculator.availableDistributionKeys(multiScope, TrendRange.LAST_7).map { it.id })
        val multiChart = TrendCalculator.distribution(multiScope, TrendRange.LAST_7, "multiTemp")
        assertEquals(listOf("临时A", "临时B"), multiChart.entries.map { it.label })
        assertEquals(listOf(1, 1), multiChart.entries.map { it.count })
        assertEquals(1, multiChart.valuedRecordCount)
        assertEquals(1, multiChart.totalRecordCount)
    }

    @Test
    fun `dimension order follows project order and preset medication prefers the drug dimension`() {
        val med = form("med", "用药记录", PresetTypes.MEDICATION)
        val custom = form("custom", "自定义", presetType = null)
        val sel = key("sel", "状态", KeyTypes.SINGLE_SELECT, position = 1)
        val ext = extKey("ext", "菜品明细", position = 2)
        val drugKey = key("drugs", "药品明细", KeyTypes.DRUG_ITEMS, position = 3)
        val options = listOf(option("o1", "良好", 0, keyId = "sel"))
        val drugs = listOf(drug("d1", "药A", 0))
        // Input keys are intentionally unsorted; project order comes from position.
        val sc = scope(emptyList(), listOf(drugKey, ext, sel, timeKey), options = options, drugs = drugs)

        assertEquals(listOf("sel", "ext", "drugs"), TrendCalculator.availableDistributionKeys(sc, TrendRange.LAST_30).map { it.id })
        assertEquals("sel", TrendCalculator.defaultDimensionKeyId(custom, sc, TrendRange.LAST_30))
        assertEquals("ext", TrendCalculator.resolveDimensionKeyId(custom, sc, TrendRange.LAST_30, "ext"))
        assertEquals("sel", TrendCalculator.resolveDimensionKeyId(custom, sc, TrendRange.LAST_30, "deleted"))

        // Preset medication default is 药品明细, including when a remembered choice is invalid.
        assertEquals("drugs", TrendCalculator.defaultDimensionKeyId(med, sc, TrendRange.LAST_30))
        assertEquals("drugs", TrendCalculator.resolveDimensionKeyId(med, sc, TrendRange.LAST_30, null))
        assertEquals("drugs", TrendCalculator.resolveDimensionKeyId(med, sc, TrendRange.LAST_30, "deleted"))
        // A valid remembered selection still wins.
        assertEquals("ext", TrendCalculator.resolveDimensionKeyId(med, sc, TrendRange.LAST_30, "ext"))
        // Without a drug dictionary the preference falls back to the first available dimension.
        val noDrugs = scope(emptyList(), listOf(drugKey, ext, sel, timeKey), options = options, drugs = emptyList())
        assertEquals(listOf("sel", "ext"), TrendCalculator.availableDistributionKeys(noDrugs, TrendRange.LAST_30).map { it.id })
        assertEquals("sel", TrendCalculator.defaultDimensionKeyId(med, noDrugs, TrendRange.LAST_30))
    }

    // ------------------------------------------------------------------
    // v1.2.1 regression: clearing all metrics / invalid non-empty fallback (X53)
    // ------------------------------------------------------------------

    @Test
    fun `v1_2_1 empty metric selection stays empty and extension projects are never selectable`() {
        val bp = form("bp", "血压记录", PresetTypes.BLOOD_PRESSURE)
        val ext = extKey("ext", "菜品明细", position = 4)
        val sc = scope(emptyList(), listOf(timeKey, highKey, lowKey, pulseKey, ext))

        // Explicit empty selection is preserved (all metrics cleared).
        assertEquals(emptyList<String>(), TrendCalculator.resolveNumericKeyIds(emptyList(), bp, sc))
        // While empty, any unit group is reachable; clearing the last metric again yields empty.
        assertEquals(listOf("pulse"), TrendCalculator.toggleNumericKey(emptyList(), "pulse", bp, sc))
        assertEquals(emptyList<String>(), TrendCalculator.toggleNumericKey(listOf("pulse"), "pulse", bp, sc))
        val high = TrendCalculator.toggleNumericKey(emptyList(), "high", bp, sc)
        assertEquals(listOf("high", "low"), TrendCalculator.toggleNumericKey(high, "low", bp, sc))

        // Non-empty invalid selections (mixed units, >2 metrics, deleted/extension id) fall back.
        assertEquals(listOf("high", "low"), TrendCalculator.resolveNumericKeyIds(listOf("high", "pulse"), bp, sc))
        assertEquals(listOf("high", "low"), TrendCalculator.resolveNumericKeyIds(listOf("high", "low", "pulse"), bp, sc))
        assertEquals(listOf("high", "low"), TrendCalculator.resolveNumericKeyIds(listOf("high", "ext"), bp, sc))

        // Empty selection draws no series and shows the "choose metrics" prompt (no Y axis).
        val emptyTrend = TrendCalculator.numericTrend(sc, TrendRange.LAST_7, emptyList())
        assertFalse(emptyTrend.hasData)
        assertTrue(emptyTrend.series.isEmpty())
        assertNull(emptyTrend.yAxis)

        // Same-unit / 2-metric / numeric-only rules still hold; extension projects are rejected.
        assertFalse(TrendCalculator.canAddNumericKey(listOf("high"), "pulse", sc))
        assertTrue(TrendCalculator.canAddNumericKey(listOf("high"), "low", sc))
        assertFalse(TrendCalculator.canAddNumericKey(listOf("high", "low"), "pulse", sc))
        assertFalse(TrendCalculator.canAddNumericKey(emptyList(), "ext", sc))
        assertFalse(TrendCalculator.canAddNumericKey(emptyList(), "t", sc))
        // Tapping a different-unit metric while another unit is selected is ignored.
        assertEquals(listOf("high"), TrendCalculator.toggleNumericKey(listOf("high"), "pulse", bp, sc))
    }

    // ------------------------------------------------------------------
    // v1.3 performance target (X56): 10k records / 200 items / 30 rows
    // ------------------------------------------------------------------

    @Test
    fun `extension distribution handles 10k records with 200 items and 30 rows within one second`() {
        val ext = extKey("ext", "菜品明细", position = 1)
        val items = (0 until 200).map { item("i$it", "条目$it", it) }
        val records = (0 until 10_000).map { r ->
            val day = today.minusDays((r % 30).toLong())
            val rows = (0 until 30).map { j -> row(itemId = "i${(r + j) % 200}") }
            dateRec("r$r", day, 8, r % 60, extra = mapOf("ext" to extRows(*rows.toTypedArray())))
        }
        val sc = scope(records, listOf(timeKey, ext), projectItems = items)

        val startNs = System.nanoTime()
        val chart = TrendCalculator.distribution(sc, TrendRange.LAST_30, "ext")
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000

        assertEquals(10_000, chart.totalRecordCount)
        assertEquals(10_000, chart.valuedRecordCount)
        assertEquals(300_000, chart.totalCount)
        assertEquals(200, chart.entries.size)
        assertTrue(chart.entries.all { it.count == 1_500 })
        // Every item appears `(r + j) % 200` for 30 of the 200 residue classes x 50 repeats.
        assertEquals("i0", chart.entries.first().id)
        assertEquals("i199", chart.entries.last().id)
        assertTrue("extension distribution took ${elapsedMs}ms, expected <= 1000ms", elapsedMs <= 1_000)
    }
}
