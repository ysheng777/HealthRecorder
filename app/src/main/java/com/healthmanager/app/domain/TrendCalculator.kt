package com.healthmanager.app.domain

import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** Time range options for the Trends tab; [days] is null for "全部". */
enum class TrendRange(val label: String, val days: Int?) {
    LAST_7("近7天", 7),
    LAST_30("近30天", 30),
    LAST_90("近90天", 90),
    ALL("全部", null),
}

/** Chart types in display order. */
enum class TrendChartType(val label: String) {
    NUMERIC("数值趋势"),
    FREQUENCY("记录频次"),
    DISTRIBUTION("选项分布"),
}

/** Frequency bucket granularity; [label] is used in chart subtitles / chips. */
enum class BucketUnit(val label: String) {
    DAY("按日"),
    WEEK("按周"),
    MONTH("按月"),
}

enum class XAxisLabelMode { TIME_HH_MM, DATE_MM_DD }

/**
 * Pure domain logic for the Trends tab (PRD v1.3 chapter 9; v1.2 5.5.1-5.5.5; v1.2.1 errata).
 *
 * Nothing in here touches Android, Room or the current clock implicitly: every
 * entry point takes a [TrendScope] carrying the records, keys, options, drugs,
 * extension project items, record-time key and the local zone / "today" so the
 * rules stay unit-testable.
 *
 * Rules implemented here (UI only renders these results):
 *  - effective record time: value of the form's time key, otherwise `createdAt`;
 *  - natural-day ranges: last 7 / 30 / 90 days and "all" (earliest effective date .. today);
 *  - frequency buckets: day (span <= 31), calendar week Mon-Sun (32..120), month (> 120);
 *    every in-range record counts once (extension rows never add frequency);
 *  - numeric trend: only top-level numeric projects (extension projects and their numeric
 *    fields never participate), 1-2 same-unit metrics, v1.2.1 selection rules, X axis <= 48h
 *    rule, nice Y axis ticks and the "single point" flag;
 *  - distribution: base single/multi (including 仅本次 values and same-name merging), extension
 *    dictionary items (counted per non-empty row, same-name merging, disabled flag) and drug
 *    items (v1.2 rules); names aggregate case-insensitively after trimming;
 *  - range-aware availability + default/fallback rules for form, chart type, numeric metrics
 *    and distribution dimension.
 */
object TrendCalculator {

    /** X axis switches from `HH:mm` to `MM-dd` once the plotted time span exceeds 48 hours (PRD 7.7). */
    const val X_AXIS_SHORT_SPAN_MS: Long = 48L * 60L * 60L * 1000L

    private const val MAX_NUMERIC_SERIES = 2
    private const val MAX_X_LABELS = 5
    private const val DAY_MS: Long = 24L * 60L * 60L * 1000L

    // ---------------------------------------------------------------------
    // Public models
    // ---------------------------------------------------------------------

    data class TrendScope(
        val records: List<RecordEntity> = emptyList(),
        val keys: List<KeyEntity> = emptyList(),
        val options: List<OptionEntity> = emptyList(),
        val drugs: List<DrugEntity> = emptyList(),
        val timeKeyId: String? = null,
        val zone: ZoneId = ZoneId.systemDefault(),
        val today: LocalDate = LocalDate.now(zone),
        /**
         * Project dictionary items (条目) of extension projects, ordered by project position
         * then item position. Extension projects without a dictionary field never use them.
         */
        val projectItems: List<ProjectItemEntity> = emptyList(),
    )

    data class TrendDateRange(val start: LocalDate, val end: LocalDate) {
        /** Number of natural days from [start] to [end] inclusive. */
        val spanDays: Int get() = ChronoUnit.DAYS.between(start, end).toInt() + 1

        operator fun contains(date: LocalDate): Boolean = !date.isBefore(start) && !date.isAfter(end)
    }

    data class FrequencyBucket(
        val label: String,
        /** Full bucket start (for weeks: Monday; for months: the 1st; for days: the day itself). */
        val start: LocalDate,
        /** Full bucket end (for weeks: Sunday; for months: last day; for days: the day itself). */
        val end: LocalDate,
        val count: Int,
    )

    data class FrequencyChart(
        /** Resolved range; null only for "全部" with no records at all. */
        val range: TrendDateRange?,
        val bucketUnit: BucketUnit?,
        val buckets: List<FrequencyBucket>,
        /** Every in-range record counts once; equals the sum of bucket counts. */
        val totalRecords: Int,
    )

    data class TrendPoint(
        val recordId: String,
        val effectiveMs: Long,
        val createdAt: Long,
        val value: Double,
    )

    data class NumericSeries(
        val keyId: String,
        val name: String,
        val unit: String,
        /** 0 = coral (first selected metric), 1 = blue (second selected metric); UI maps the color. */
        val colorIndex: Int,
        val points: List<TrendPoint>,
        /**
         * 当前时间范围内该指标全部数据点的算术平均值（PRD v1.5）：
         * 对原始点值求和后四舍五入到最多 2 位小数（HALF_UP）；无数据点时为 null。
         * 只统计 [points]（与折线/图例/数据点完全同一口径），不补 0、不加权、不按日期去重。
         */
        val average: Double? = null,
    )

    data class AxisScale(
        val min: Double,
        val max: Double,
        val step: Double,
        val ticks: List<Double>,
        /** Decimal places used to format tick labels (0 for integer steps). */
        val decimals: Int,
    )

    data class XAxisTick(val ms: Long, val label: String)

    data class NumericTrend(
        val range: TrendDateRange?,
        /** Top statistic N: all in-range records, regardless of whether selected metrics have values. */
        val totalRecordCount: Int,
        /** Records with a value for at least one selected metric (also the legend "data points" count). */
        val includedRecordCount: Int,
        /** Sum of plotted points across the selected series. */
        val includedPointCount: Int,
        /** True when only one record contributes to the plot (one X position; no line segments). */
        val singlePoint: Boolean,
        val series: List<NumericSeries>,
        val xAxisLabelMode: XAxisLabelMode,
        val xAxisTicks: List<XAxisTick>,
        val yAxis: AxisScale?,
        /** Common unit of the plotted metrics; empty when the unit is empty. */
        val unit: String,
        val hasData: Boolean,
    )

    data class DistributionEntry(
        val id: String,
        val label: String,
        val count: Int,
        val disabled: Boolean,
        /**
         * Tie-breaker for equal counts: the saved option / item / drug order for saved-backed
         * names, or the 0-based first-appearance index in records for pure 仅本次 names.
         */
        val position: Int,
        /**
         * True when the label is backed by a saved option / dictionary item / drug
         * (config order applies); false for pure 仅本次 names (first-appearance order applies).
         */
        val saved: Boolean = true,
    )

    data class DistributionChart(
        val range: TrendDateRange?,
        val keyId: String,
        val keyName: String,
        val keyType: String,
        val isDrug: Boolean,
        val entries: List<DistributionEntry>,
        /** M: in-range records that have a value for the selected key. */
        val valuedRecordCount: Int,
        /** N: all in-range records. */
        val totalRecordCount: Int,
        val totalCount: Int,
        /** True when there is at least one entry to draw. */
        val hasData: Boolean,
        val hasValuedRecords: Boolean,
        /** True for an extension project dimension (extension item distribution). */
        val isExtension: Boolean = false,
        /** Card heading (PRD 9.4.3); base 「项目」选项分布, extension 「项目」条目分布, drug 药品品种分布. */
        val title: String = "",
        /** Card subtitle (PRD 9.4.3). */
        val subtitle: String = "",
    )

    // ---------------------------------------------------------------------
    // Effective time / ranges
    // ---------------------------------------------------------------------

    /**
     * Effective record time (PRD 7.3): the value of the form's record-time key when it
     * parses as an ISO instant; otherwise the record creation time.
     */
    fun effectiveTimeMs(record: RecordEntity, timeKeyId: String?): Long {
        if (timeKeyId == null) return record.createdAt
        val raw = RecordValues.rawObject(record.valuesJson)
        return effectiveTimeMs(record, timeKeyId, raw)
    }

    /** Effective record time converted to a local natural date in [zone]. */
    fun effectiveDate(record: RecordEntity, timeKeyId: String?, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
        Instant.ofEpochMilli(effectiveTimeMs(record, timeKeyId)).atZone(zone).toLocalDate()

    /**
     * Resolves the selected range to natural dates (inclusive, local zone).
     *  - LAST_7 / LAST_30 / LAST_90: today-(n-1) .. today;
     *  - ALL: earliest effective date .. today; returns null when there are no records.
     *    Future-dated records (possible only through imports) are outside every range.
     */
    fun resolveRange(range: TrendRange, scope: TrendScope): TrendDateRange? = scan(scope, range).range

    /** Number of records whose effective time falls inside the resolved range. */
    fun inRangeCount(range: TrendRange, scope: TrendScope): Int = scan(scope, range).inRange.size

    // ---------------------------------------------------------------------
    // Record frequency (5.5.3)
    // ---------------------------------------------------------------------

    /** Bucket unit for a range span: <=31 days daily, 32..120 weekly, >120 monthly. */
    fun bucketUnitForSpan(spanDays: Int): BucketUnit = when {
        spanDays <= 31 -> BucketUnit.DAY
        spanDays <= 120 -> BucketUnit.WEEK
        else -> BucketUnit.MONTH
    }

    /**
     * Frequency buckets for the resolved range. Every in-range record is counted once,
     * independent of which keys have values. "全部" with no records yields an empty chart.
     */
    fun frequency(scope: TrendScope, range: TrendRange): FrequencyChart {
        val scan = scan(scope, range)
        val resolved = scan.range
        val unit = resolved?.let { bucketUnitForSpan(it.spanDays) }
        if (resolved == null || unit == null) {
            return FrequencyChart(range = null, bucketUnit = null, buckets = emptyList(), totalRecords = 0)
        }
        val buckets = when (unit) {
            BucketUnit.DAY -> dayBuckets(resolved, scan.inRange)
            BucketUnit.WEEK -> weekBuckets(resolved, scan.inRange)
            BucketUnit.MONTH -> monthBuckets(resolved, scan.inRange)
        }
        return FrequencyChart(
            range = resolved,
            bucketUnit = unit,
            buckets = buckets,
            totalRecords = scan.inRange.size,
        )
    }

    private fun dayBuckets(range: TrendDateRange, records: List<ScannedRecord>): List<FrequencyBucket> {
        val counts = IntArray(range.spanDays)
        records.forEach { sr ->
            val index = ChronoUnit.DAYS.between(range.start, sr.date).toInt()
            if (index in counts.indices) counts[index]++
        }
        val result = ArrayList<FrequencyBucket>(counts.size)
        var date = range.start
        while (!date.isAfter(range.end)) {
            val index = ChronoUnit.DAYS.between(range.start, date).toInt()
            result.add(FrequencyBucket(label = TimeUtils.formatMd(date), start = date, end = date, count = counts[index]))
            date = date.plusDays(1)
        }
        return result
    }

    private fun weekBuckets(range: TrendDateRange, records: List<ScannedRecord>): List<FrequencyBucket> {
        val firstMonday = range.start.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val lastMonday = range.end.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val counts = LinkedHashMap<LocalDate, Int>()
        var week = firstMonday
        while (!week.isAfter(lastMonday)) {
            counts[week] = 0
            week = week.plusWeeks(1)
        }
        records.forEach { sr ->
            val monday = sr.date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            if (counts.containsKey(monday)) counts[monday] = counts.getValue(monday) + 1
        }
        return counts.map { (monday, count) ->
            FrequencyBucket(label = TimeUtils.formatMd(monday), start = monday, end = monday.plusDays(6), count = count)
        }
    }

    private fun monthBuckets(range: TrendDateRange, records: List<ScannedRecord>): List<FrequencyBucket> {
        val first = YearMonth.from(range.start)
        val last = YearMonth.from(range.end)
        val counts = LinkedHashMap<YearMonth, Int>()
        var month = first
        while (!month.isAfter(last)) {
            counts[month] = 0
            month = month.plusMonths(1)
        }
        records.forEach { sr ->
            val ym = YearMonth.from(sr.date)
            if (counts.containsKey(ym)) counts[ym] = counts.getValue(ym) + 1
        }
        return counts.map { (ym, count) ->
            FrequencyBucket(label = ym.toString(), start = ym.atDay(1), end = ym.atEndOfMonth(), count = count)
        }
    }

    // ---------------------------------------------------------------------
    // Numeric trend (5.5.2)
    // ---------------------------------------------------------------------

    /**
     * Builds the numeric line chart model.
     *
     * Selection rules are enforced defensively: only existing numeric keys are used, at most
     * two, in selection order, and every plotted series shares the unit of the first selected
     * key (empty units match each other). Missing values are skipped per series without
     * dropping the other series; a record counts as included when at least one selected
     * metric has a value. Records are ordered by effective time, then creation time.
     * Each series also carries its arithmetic average over its own in-range points
     * (PRD v1.5; rounded to 2 decimals, null when the metric has no points).
     */
    fun numericTrend(scope: TrendScope, range: TrendRange, selectedKeyIds: List<String>): NumericTrend {
        val scan = scan(scope, range)
        val numeric = numericKeys(scope)
        val selected = selectNumericKeys(numeric, selectedKeyIds)
        val total = scan.inRange.size
        if (selected.isEmpty()) {
            return NumericTrend(
                range = scan.range,
                totalRecordCount = total,
                includedRecordCount = 0,
                includedPointCount = 0,
                singlePoint = false,
                series = emptyList(),
                xAxisLabelMode = XAxisLabelMode.TIME_HH_MM,
                xAxisTicks = emptyList(),
                yAxis = null,
                unit = "",
                hasData = false,
            )
        }

        val pointsByKey = LinkedHashMap<String, MutableList<TrendPoint>>()
        selected.forEach { pointsByKey[it.id] = ArrayList() }
        var includedRecords = 0
        for (sr in scan.inRange) {
            val raw = sr.raw ?: continue
            var hasAny = false
            for (key in selected) {
                val value = readNumber(raw, key.id) ?: continue
                pointsByKey.getValue(key.id).add(
                    TrendPoint(
                        recordId = sr.record.id,
                        effectiveMs = sr.ms,
                        createdAt = sr.record.createdAt,
                        value = value,
                    )
                )
                hasAny = true
            }
            if (hasAny) includedRecords++
        }

        val series = selected.mapIndexed { index, key ->
            val points = pointsByKey.getValue(key.id).toList()
            NumericSeries(
                keyId = key.id,
                name = key.name,
                unit = normalizedUnit(key),
                colorIndex = index,
                points = points,
                average = numericAverage(points),
            )
        }
        val unit = normalizedUnit(selected.first())
        val allPoints = series.flatMap { it.points }
        if (allPoints.isEmpty()) {
            return NumericTrend(
                range = scan.range,
                totalRecordCount = total,
                includedRecordCount = 0,
                includedPointCount = 0,
                singlePoint = false,
                series = series,
                xAxisLabelMode = XAxisLabelMode.TIME_HH_MM,
                xAxisTicks = emptyList(),
                yAxis = null,
                unit = unit,
                hasData = false,
            )
        }

        val minMs = allPoints.minOf { it.effectiveMs }
        val maxMs = allPoints.maxOf { it.effectiveMs }
        val mode = xAxisLabelModeForSpan(maxMs - minMs)
        val ticks = buildXAxisTicks(minMs, maxMs, mode, scope.zone)
        val axis = axisScale(allPoints.map { it.value })
        return NumericTrend(
            range = scan.range,
            totalRecordCount = total,
            includedRecordCount = includedRecords,
            includedPointCount = allPoints.size,
            singlePoint = includedRecords == 1,
            series = series,
            xAxisLabelMode = mode,
            xAxisTicks = ticks,
            yAxis = axis,
            unit = unit,
            hasData = true,
        )
    }

    /**
     * 单个指标的算术平均值（PRD v1.5）：
     * 用 [BigDecimal] 对原始点值精确求和，再四舍五入到最多 2 位小数（HALF_UP）。
     * 无数据点返回 null；不补 0、不加权、不按日期去重；与 [NumericSeries.points] 完全对应。
     */
    internal fun numericAverage(points: List<TrendPoint>): Double? {
        if (points.isEmpty()) return null
        val sum = points.fold(BigDecimal.ZERO) { acc, point -> acc.add(BigDecimal.valueOf(point.value)) }
        return sum.divide(BigDecimal.valueOf(points.size.toLong()), 2, RoundingMode.HALF_UP).toDouble()
    }

    fun xAxisLabelModeForSpan(spanMs: Long): XAxisLabelMode =
        if (spanMs <= X_AXIS_SHORT_SPAN_MS) XAxisLabelMode.TIME_HH_MM else XAxisLabelMode.DATE_MM_DD

    /**
     * X axis label ticks. At most 5 labels, evenly spread over the plotted time span and
     * always including the first and the last point. `HH:mm` labels are de-duplicated for
     * very short spans; `MM-dd` label count is capped by the number of distinct local dates
     * so no date repeats.
     */
    private fun buildXAxisTicks(minMs: Long, maxMs: Long, mode: XAxisLabelMode, zone: ZoneId): List<XAxisTick> {
        fun label(ms: Long): String {
            val zdt = Instant.ofEpochMilli(ms).atZone(zone)
            return if (mode == XAxisLabelMode.TIME_HH_MM) zdt.format(TimeUtils.DISPLAY_TIME) else zdt.format(TimeUtils.DISPLAY_MD)
        }
        if (minMs == maxMs) return listOf(XAxisTick(minMs, label(minMs)))
        val span = maxMs - minMs
        val count = when (mode) {
            XAxisLabelMode.TIME_HH_MM -> MAX_X_LABELS
            XAxisLabelMode.DATE_MM_DD -> {
                val firstDate = Instant.ofEpochMilli(minMs).atZone(zone).toLocalDate()
                val lastDate = Instant.ofEpochMilli(maxMs).atZone(zone).toLocalDate()
                val distinctDays = ChronoUnit.DAYS.between(firstDate, lastDate).toInt() + 1
                minOf(MAX_X_LABELS, maxOf(2, distinctDays))
            }
        }
        val seen = ArrayList<XAxisTick>(count)
        for (i in 0 until count) {
            val ms = if (i == count - 1) maxMs else minMs + (span * i) / (count - 1)
            val text = label(ms)
            // Collapse only *consecutive* duplicate labels (very short spans where two ticks
            // fall in the same minute); repeated clock times across a >24h span are kept, and
            // the tick at the last point is always present.
            if (seen.isEmpty() || seen.last().label != text) {
                seen.add(XAxisTick(ms, text))
            } else if (i == count - 1) {
                seen.add(XAxisTick(ms, text))
            }
        }
        return seen
    }

    /**
     * Computes a readable Y axis that always contains every plotted value with a margin
     * above and below. The axis does not force zero; ticks use 1 / 2 / 2.5 / 5 / 10 steps.
     */
    fun axisScale(values: List<Double>, targetIntervals: Int = 5): AxisScale? {
        val finite = values.filter { it.isFinite() }
        if (finite.isEmpty()) return null
        val dataMin = finite.min()
        val dataMax = finite.max()
        val span = dataMax - dataMin
        val pad = when {
            span > 0.0 -> span * 0.1
            abs(dataMax) > 0.0 -> abs(dataMax) * 0.1
            else -> 1.0
        }
        val lo = dataMin - pad
        val hi = dataMax + pad
        val target = targetIntervals.coerceIn(2, 8)
        val step = niceStep((hi - lo) / target)
        val decimals = decimalsForStep(step)
        val intervals = ((ceil(hi / step) - floor(lo / step)).toInt()).coerceAtLeast(1)
        val firstTickIndex = floor(lo / step).toInt()
        val ticks = (0..intervals).map { i ->
            roundTo(firstTickIndex + i, step, decimals)
        }
        return AxisScale(
            min = ticks.first(),
            max = ticks.last(),
            step = roundTo(1, step, decimals),
            ticks = ticks,
            decimals = decimals,
        )
    }

    /** Formats an axis tick with the scale's decimal precision (no trailing zeros). */
    fun formatAxisTick(value: Double, decimals: Int): String {
        if (!value.isFinite()) return ""
        val scale = decimals.coerceIn(0, 6)
        val bd = BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (bd.compareTo(BigDecimal.ZERO) == 0) "0" else bd.toPlainString()
    }

    private fun roundTo(multiple: Int, step: Double, decimals: Int): Double {
        val value = BigDecimal.valueOf(multiple.toLong()).multiply(BigDecimal.valueOf(step))
            .setScale(decimals, RoundingMode.HALF_UP)
        val d = value.toDouble()
        return if (d == 0.0) 0.0 else d
    }

    private fun niceStep(raw: Double): Double {
        if (!raw.isFinite() || raw <= 0.0) return 1.0
        val exponent = floor(log10(raw))
        val magnitude = 10.0.pow(exponent)
        val fraction = raw / magnitude
        val epsilon = 1e-9
        val niceFraction = when {
            fraction <= 1.0 + epsilon -> 1.0
            fraction <= 2.0 + epsilon -> 2.0
            fraction <= 2.5 + epsilon -> 2.5
            fraction <= 5.0 + epsilon -> 5.0
            else -> 10.0
        }
        return niceFraction * magnitude
    }

    private fun decimalsForStep(step: Double): Int =
        runCatching { BigDecimal.valueOf(step).stripTrailingZeros().scale() }.getOrDefault(0).coerceIn(0, 6)

    // ---------------------------------------------------------------------
    // Option / item distribution (PRD 9.4, v1.2 5.5.4)
    // ---------------------------------------------------------------------

    /**
     * Counts how often each option / dictionary item / drug is selected inside the resolved
     * range (PRD 9.4.2 / 9.4.3).
     *
     *  - base single-select: one count per record for the selected name (saved option or
     *    仅本次 temp name); names merge case-insensitively after trimming;
     *  - base multi-select: each distinct name counts once per record (duplicates in one
     *    record and saved+temp names that normalize to the same name count once); can exceed M;
     *  - extension projects with a dictionary field: every non-empty row counts once (several
     *    rows with the same item in one record count several times); saved rows resolve
     *    itemId -> current item name, 仅本次 rows use itemName; empty rows and rows without a
     *    dictionary value are ignored for counts;
     *  - drug items (v1.2): each drug row counts once per record, the same drug at most once
     *    per record;
     *  - records without a value for the key are ignored; M is the number of valued records
     *    (extension: records with at least one non-empty row);
     *  - disabled saved options / items / drugs still count and are flagged; a name backed by
     *    an enabled saved entry is not flagged; pure temp names are never flagged;
     *  - zero-count entries are omitted;
     *  - sorted by count descending; ties keep option / item / drug configuration order for
     *    saved-backed names, then first appearance order for pure temp names.
     */
    fun distribution(scope: TrendScope, range: TrendRange, keyId: String): DistributionChart {
        val scan = scan(scope, range)
        val total = scan.inRange.size
        val key = scope.keys.firstOrNull { it.id == keyId }
        val isDrug = key?.type == KeyTypes.DRUG_ITEMS
        val isExtension = key?.type == KeyTypes.EXTENSION
        val snapshot = if (isExtension && key != null) ExtensionLogic.snapshotOf(key) else null
        val supported = key != null && when (key.type) {
            KeyTypes.SINGLE_SELECT, KeyTypes.MULTI_SELECT, KeyTypes.DRUG_ITEMS -> true
            KeyTypes.EXTENSION -> snapshot?.hasDictionary == true
            else -> false
        }
        val keyName = key?.name.orEmpty()
        val keyType = key?.type.orEmpty()
        if (!supported || key == null) {
            return DistributionChart(
                range = scan.range,
                keyId = keyId,
                keyName = keyName,
                keyType = keyType,
                isDrug = isDrug,
                entries = emptyList(),
                valuedRecordCount = 0,
                totalRecordCount = total,
                totalCount = 0,
                hasData = false,
                hasValuedRecords = false,
                isExtension = isExtension,
                title = distributionTitle(keyName, keyType),
                subtitle = distributionSubtitle(keyType, 0, range),
            )
        }

        val aggregate = when (key.type) {
            KeyTypes.SINGLE_SELECT -> aggregateSingle(scan, key.id, savedOptions(scope, key.id))
            KeyTypes.MULTI_SELECT -> aggregateMulti(scan, key.id, savedOptions(scope, key.id))
            KeyTypes.DRUG_ITEMS -> aggregateDrugs(scan, key.id, savedDrugs(scope))
            KeyTypes.EXTENSION -> aggregateExtension(scan, key, snapshot!!, savedItems(scope, key.id))
            else -> AggregateResult(emptyList(), 0)
        }
        val entries = aggregate.entries
        return DistributionChart(
            range = scan.range,
            keyId = key.id,
            keyName = key.name,
            keyType = key.type,
            isDrug = isDrug,
            entries = entries,
            valuedRecordCount = aggregate.valuedRecordCount,
            totalRecordCount = total,
            totalCount = entries.sumOf { it.count },
            hasData = entries.isNotEmpty(),
            hasValuedRecords = aggregate.valuedRecordCount > 0,
            isExtension = isExtension,
            title = distributionTitle(key.name, key.type),
            subtitle = distributionSubtitle(key.type, aggregate.valuedRecordCount, range),
        )
    }

    private fun distributionTitle(keyName: String, keyType: String): String = when (keyType) {
        KeyTypes.DRUG_ITEMS -> "药品品种分布"
        KeyTypes.EXTENSION -> "「${keyName.trim().ifEmpty { "项目" }}」条目分布"
        else -> "「${keyName.trim().ifEmpty { "项目" }}」选项分布"
    }

    private fun distributionSubtitle(keyType: String, valuedRecordCount: Int, range: TrendRange): String = when (keyType) {
        KeyTypes.DRUG_ITEMS -> "按所选范围（${range.label}）统计被选中次数 · 有值记录 $valuedRecordCount 条"
        KeyTypes.EXTENSION -> "按条目行统计，一行计 1 次；有值记录 $valuedRecordCount 条；含仅本次值"
        else -> "按所选范围统计被选中次数；有值记录 $valuedRecordCount 条；多选按每个选中名称各计 1 次（同名合并）；含仅本次值"
    }

    private data class AggregateResult(
        val entries: List<DistributionEntry>,
        val valuedRecordCount: Int,
    )

    /** One saved option / dictionary item / drug in configuration order. */
    private data class SavedName(
        val id: String,
        val label: String,
        val disabled: Boolean,
        val position: Int,
    )

    /**
     * Aggregates counts by display name (PRD 9.4.2):
     *  - names compare after trimming and case-insensitive for English (`lowercase(Locale.ROOT)`);
     *  - a saved-backed name keeps the current saved entry's name and configuration position;
     *    a temp name that matches a saved name merges into it;
     *  - pure temp names keep their first-seen temp spelling and first-appearance order;
     *  - a name is flagged disabled only when it is backed by saved entries and none of them
     *    is enabled (enabled saved + temp => not flagged; pure temp => never flagged).
     */
    private class NameAccumulator(savedNames: List<SavedName>) {
        private class Bucket(
            val norm: String,
            val saved: SavedName?,
            val label: String,
            val position: Int,
            val id: String,
            var anyEnabledSaved: Boolean,
            var count: Int = 0,
        )

        private val buckets = LinkedHashMap<String, Bucket>()
        private val savedIdToNorm = HashMap<String, String>()
        private var nextTempOrder = 0

        init {
            for (ref in savedNames) {
                val norm = normalizeName(ref.label)
                if (norm.isEmpty()) continue
                savedIdToNorm[ref.id] = norm
                val existing = buckets[norm]
                if (existing == null) {
                    buckets[norm] = Bucket(
                        norm = norm,
                        saved = ref,
                        label = ref.label.trim(),
                        position = ref.position,
                        id = ref.id,
                        anyEnabledSaved = !ref.disabled,
                    )
                } else if (!ref.disabled) {
                    existing.anyEnabledSaved = true
                }
            }
        }

        /** Returns the bucket for a saved option / item / drug ID without counting it. */
        private fun savedBucket(id: String): Bucket? = savedIdToNorm[id]?.let { buckets[it] }

        /** Returns (creating on first sight) the bucket for a 仅本次 name without counting it. */
        private fun tempBucket(rawLabel: String): Bucket? {
            val norm = normalizeName(rawLabel)
            if (norm.isEmpty()) return null
            return buckets[norm] ?: Bucket(
                norm = norm,
                saved = null,
                label = rawLabel.trim(),
                position = nextTempOrder++,
                id = "temp:$norm",
                anyEnabledSaved = false,
            ).also { buckets[norm] = it }
        }

        /** Counts a saved option / item / drug once. */
        fun countSaved(id: String) {
            savedBucket(id)?.let { it.count++ }
        }

        /** Counts a 仅本次 name once. */
        fun countTemp(rawLabel: String) {
            tempBucket(rawLabel)?.let { it.count++ }
        }

        /** Counts a saved option / item / drug at most once per record, keyed by name. */
        fun countSavedOnce(id: String, seen: MutableSet<String>) {
            val bucket = savedBucket(id) ?: return
            if (seen.add(bucket.norm)) bucket.count++
        }

        /** Counts a 仅本次 name at most once per record, keyed by normalized name. */
        fun countTempOnce(rawLabel: String, seen: MutableSet<String>) {
            val bucket = tempBucket(rawLabel) ?: return
            if (seen.add(bucket.norm)) bucket.count++
        }

        fun entries(): List<DistributionEntry> = buckets.values
            .filter { it.count > 0 }
            .map { bucket ->
                DistributionEntry(
                    id = bucket.id,
                    label = bucket.label,
                    count = bucket.count,
                    disabled = bucket.saved != null && !bucket.anyEnabledSaved,
                    position = bucket.position,
                    saved = bucket.saved != null,
                )
            }
            .sortedWith(DISTRIBUTION_ORDER)
    }

    private val DISTRIBUTION_ORDER: Comparator<DistributionEntry> = Comparator { a, b ->
        when {
            a.count != b.count -> b.count.compareTo(a.count)
            a.saved != b.saved -> if (a.saved) -1 else 1
            a.saved -> {
                val byPosition = a.position.compareTo(b.position)
                if (byPosition != 0) byPosition else a.id.compareTo(b.id)
            }
            else -> a.position.compareTo(b.position)
        }
    }

    private fun normalizeName(raw: String): String = raw.trim().lowercase(Locale.ROOT)

    private fun savedOptions(scope: TrendScope, keyId: String): List<SavedName> =
        scope.options
            .filter { it.keyId == keyId }
            .sortedWith(compareBy<OptionEntity>({ it.position }, { it.id }))
            .map { SavedName(id = it.id, label = it.label, disabled = it.disabled, position = it.position) }

    private fun savedItems(scope: TrendScope, keyId: String): List<SavedName> =
        scope.projectItems
            .filter { it.projectId == keyId }
            .sortedWith(compareBy<ProjectItemEntity>({ it.position }, { it.id }))
            .map { SavedName(id = it.id, label = it.name, disabled = it.disabled, position = it.position) }

    private fun savedDrugs(scope: TrendScope): List<SavedName> =
        scope.drugs
            .sortedWith(compareBy<DrugEntity>({ it.position }, { it.id }))
            .map { SavedName(id = it.id, label = it.name, disabled = it.disabled, position = it.position) }

    private fun aggregateSingle(scan: Scan, keyId: String, saved: List<SavedName>): AggregateResult {
        val names = NameAccumulator(saved)
        var valued = 0
        for (sr in scan.inRange) {
            val raw = sr.raw ?: continue
            when (val element = raw[keyId]) {
                null -> Unit
                is JsonObject -> {
                    val temp = (element["label"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    if (temp.isNotEmpty()) {
                        valued++
                        names.countTemp(temp)
                    }
                }
                is JsonPrimitive -> {
                    // 保存项 ID 按原始值精确匹配（不 trim）：与 options/记录的原始 ID 一致，
                    // 避免 " o1 " / " " 等合法非空 ID 漏计。
                    val id = element.contentOrNull.orEmpty()
                    if (id.isNotEmpty()) {
                        valued++
                        names.countSaved(id)
                    }
                }
                else -> Unit
            }
        }
        return AggregateResult(names.entries(), valued)
    }

    private fun aggregateMulti(scan: Scan, keyId: String, saved: List<SavedName>): AggregateResult {
        val names = NameAccumulator(saved)
        var valued = 0
        for (sr in scan.inRange) {
            val raw = sr.raw ?: continue
            val arr = raw[keyId] as? JsonArray ?: continue
            var present = false
            // A name counts at most once per record (PRD 9.4.2): saved IDs and temp names that
            // normalize to the same name share one bucket and are deduplicated via [seen].
            val seen = HashSet<String>()
            for (element in arr) {
                when (element) {
                    is JsonObject -> {
                        val temp = (element["label"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                        if (temp.isNotEmpty()) {
                            present = true
                            names.countTempOnce(temp, seen)
                        }
                    }
                    is JsonPrimitive -> {
                        val id = element.contentOrNull.orEmpty()
                        if (id.isNotEmpty()) {
                            present = true
                            names.countSavedOnce(id, seen)
                        }
                    }
                    else -> Unit
                }
            }
            if (present) valued++
        }
        return AggregateResult(names.entries(), valued)
    }

    private fun aggregateDrugs(scan: Scan, keyId: String, saved: List<SavedName>): AggregateResult {
        val names = NameAccumulator(saved)
        var valued = 0
        for (sr in scan.inRange) {
            val raw = sr.raw ?: continue
            val arr = raw[keyId] as? JsonArray ?: continue
            var present = false
            val seen = HashSet<String>()
            for (element in arr) {
                val row = element as? JsonObject ?: continue
                val drugId = (row["drugId"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (drugId.isEmpty()) continue
                present = true
                names.countSavedOnce(drugId, seen)
            }
            if (present) valued++
        }
        return AggregateResult(names.entries(), valued)
    }

    private fun aggregateExtension(
        scan: Scan,
        key: KeyEntity,
        snapshot: ExtensionSnapshot,
        saved: List<SavedName>,
    ): AggregateResult {
        val names = NameAccumulator(saved)
        val itemById = saved.associateBy { it.id }
        var valued = 0
        for (sr in scan.inRange) {
            val raw = sr.raw ?: continue
            val rows = raw[key.id] as? JsonArray ?: continue
            var recordValued = false
            for (element in rows) {
                val row = element as? JsonObject ?: continue
                val itemId = (row["itemId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                val itemName = (row["itemName"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                val valuesObj = row["values"] as? JsonObject
                val hasOtherValue = valuesObj != null && snapshot.fields.any { field ->
                    field.kind != ExtensionKinds.DICTIONARY &&
                        hasNonBlankExtensionField(field.kind, valuesObj[field.id])
                }
                // A row is non-empty when it has a dictionary value (saved or temp) or any
                // non-blank non-dictionary field value (PRD 7.5.1); empty rows never count.
                if (itemId == null && itemName == null && !hasOtherValue) continue
                recordValued = true
                // Same resolution rule as record cards/detail (RecordFormat): a known saved item
                // wins; otherwise a temp itemName is used; an unknown itemId alone adds no name.
                val savedItem = itemId?.let { itemById[it] }
                when {
                    savedItem != null -> names.countSaved(savedItem.id)
                    itemName != null -> names.countTemp(itemName)
                    else -> Unit
                }
            }
            if (recordValued) valued++
        }
        return AggregateResult(names.entries(), valued)
    }

    /** Mirrors RecordValues' extension field decoding: which raw values count as non-blank. */
    private fun hasNonBlankExtensionField(kind: String, element: JsonElement?): Boolean {
        if (element == null || element is JsonNull) return false
        return when (kind) {
            ExtensionKinds.NUMBER -> element is JsonPrimitive && element.doubleOrNull != null
            ExtensionKinds.TEXT, ExtensionKinds.DATETIME, ExtensionKinds.SINGLE_SELECT ->
                element is JsonPrimitive && !element.contentOrNull.isNullOrEmpty()
            ExtensionKinds.MULTI_SELECT -> element is JsonArray && element.any { item ->
                item is JsonPrimitive && !item.contentOrNull.isNullOrEmpty()
            }
            else -> false
        }
    }

    // ---------------------------------------------------------------------
    // Availability + defaults / fallbacks (5.5.1, 5.5.2, 5.5.4)
    // ---------------------------------------------------------------------

    /** Keys ordered as the user configured them. */
    fun orderedKeys(keys: List<KeyEntity>): List<KeyEntity> =
        keys.sortedWith(compareBy<KeyEntity>({ it.position }, { it.createdAt }, { it.id }))

    fun numericKeys(scope: TrendScope): List<KeyEntity> =
        orderedKeys(scope.keys).filter { it.type == KeyTypes.NUMBER }

    fun normalizedUnit(key: KeyEntity): String = key.unit?.trim().orEmpty()

    /**
     * A form is usable when it has at least one key other than the record-time key
     * (a form with no keys or only its record-time key shows the "no usable keys" empty state).
     */
    fun hasUsableKeys(keys: List<KeyEntity>, timeKeyId: String?): Boolean = keys.any { it.id != timeKeyId }

    /**
     * Distribution dimensions for [range], in project order (PRD 9.4.1):
     *
     *  - base single/multi-select: at least one option (enabled or disabled), or at least one
     *    in-range record carrying a 仅本次 value for that project;
     *  - extension project: its snapshot contains a dictionary field (the item list may be
     *    empty); extension child single/multi-select fields never become dimensions;
     *  - drug items: the form drug dictionary has at least one drug (enabled or disabled);
     *  - extension projects without a dictionary field and non-select base projects never
     *    become dimensions.
     */
    fun availableDistributionKeys(scope: TrendScope, range: TrendRange = TrendRange.ALL): List<KeyEntity> {
        val candidates = orderedKeys(scope.keys).filter { key ->
            when (key.type) {
                KeyTypes.SINGLE_SELECT, KeyTypes.MULTI_SELECT, KeyTypes.DRUG_ITEMS -> true
                KeyTypes.EXTENSION -> ExtensionLogic.snapshotOf(key)?.hasDictionary == true
                else -> false
            }
        }
        if (candidates.isEmpty()) return emptyList()
        val optionKeyIds = scope.options.mapTo(HashSet()) { it.keyId }
        val hasDrugs = scope.drugs.isNotEmpty()
        val selectKeysNeedingTempCheck = candidates.filter {
            (it.type == KeyTypes.SINGLE_SELECT || it.type == KeyTypes.MULTI_SELECT) && it.id !in optionKeyIds
        }
        val tempKeyIds = if (selectKeysNeedingTempCheck.isEmpty()) {
            emptySet()
        } else {
            keysWithTempValues(scope, range, selectKeysNeedingTempCheck)
        }
        return candidates.filter { key ->
            when (key.type) {
                KeyTypes.SINGLE_SELECT, KeyTypes.MULTI_SELECT -> key.id in optionKeyIds || key.id in tempKeyIds
                KeyTypes.DRUG_ITEMS -> hasDrugs
                KeyTypes.EXTENSION -> true
                else -> false
            }
        }
    }

    /**
     * Project ids among [candidates] that carry at least one 仅本次 value inside [range].
     * Base single uses `{"label":...}`; base multi has such an object in its array.
     */
    private fun keysWithTempValues(scope: TrendScope, range: TrendRange, candidates: List<KeyEntity>): Set<String> {
        if (candidates.isEmpty()) return emptySet()
        val scan = scan(scope, range)
        if (scan.inRange.isEmpty()) return emptySet()
        val pending = candidates.mapTo(LinkedHashSet()) { it.id }
        val found = HashSet<String>()
        for (sr in scan.inRange) {
            val raw = sr.raw ?: continue
            for (keyId in pending.toList()) {
                if (hasTempValue(raw[keyId])) {
                    pending.remove(keyId)
                    found.add(keyId)
                    if (pending.isEmpty()) return found
                }
            }
        }
        return found
    }

    private fun hasTempValue(element: JsonElement?): Boolean = when (element) {
        is JsonObject -> (element["label"] as? JsonPrimitive)?.contentOrNull?.trim()?.isNotEmpty() == true
        is JsonArray -> element.any { item ->
            item is JsonObject && (item["label"] as? JsonPrimitive)?.contentOrNull?.trim()?.isNotEmpty() == true
        }
        else -> false
    }

    fun defaultDimensionKeyId(form: FormEntity, scope: TrendScope, range: TrendRange = TrendRange.ALL): String? =
        defaultDimensionFrom(form, availableDistributionKeys(scope, range))

    /**
     * Default dimension: the first available dimension in project order; the preset medication
     * form prefers its 药品明细 dimension when available (PRD 9.4.1).
     */
    private fun defaultDimensionFrom(form: FormEntity, dims: List<KeyEntity>): String? {
        if (dims.isEmpty()) return null
        if (form.presetType == PresetTypes.MEDICATION) {
            dims.firstOrNull { it.type == KeyTypes.DRUG_ITEMS }?.let { return it.id }
        }
        return dims.first().id
    }

    /**
     * Remembered dimension when still available in [range]; otherwise the default dimension
     * rule (first available, or 药品明细 for the preset medication form).
     */
    fun resolveDimensionKeyId(form: FormEntity, scope: TrendScope, range: TrendRange, remembered: String?): String? {
        val dims = availableDistributionKeys(scope, range)
        dims.firstOrNull { it.id == remembered }?.let { return it.id }
        return defaultDimensionFrom(form, dims)
    }

    /**
     * Available chart types in display order: numeric (needs a top-level numeric project),
     * frequency (always), distribution (needs an available dimension in [range]).
     * Extension projects and their numeric fields never enable numeric trends (PRD 9.2).
     */
    fun availableChartTypes(scope: TrendScope, range: TrendRange = TrendRange.ALL): List<TrendChartType> {
        val result = ArrayList<TrendChartType>(3)
        if (scope.keys.any { it.type == KeyTypes.NUMBER }) result.add(TrendChartType.NUMERIC)
        result.add(TrendChartType.FREQUENCY)
        if (availableDistributionKeys(scope, range).isNotEmpty()) result.add(TrendChartType.DISTRIBUTION)
        return result
    }

    /**
     * Default chart type: preset blood-pressure -> numeric; preset medication -> frequency;
     * custom -> numeric if available, else distribution if available, else frequency.
     * A preset default that is no longer available falls through to the custom rule.
     */
    fun defaultChartType(form: FormEntity, scope: TrendScope, range: TrendRange = TrendRange.ALL): TrendChartType =
        defaultChartTypeFrom(form, availableChartTypes(scope, range))

    private fun defaultChartTypeFrom(form: FormEntity, available: List<TrendChartType>): TrendChartType {
        val presetDefault = when (form.presetType) {
            PresetTypes.BLOOD_PRESSURE -> TrendChartType.NUMERIC.takeIf { it in available }
            PresetTypes.MEDICATION -> TrendChartType.FREQUENCY.takeIf { it in available }
            else -> null
        }
        return presetDefault ?: when {
            TrendChartType.NUMERIC in available -> TrendChartType.NUMERIC
            TrendChartType.DISTRIBUTION in available -> TrendChartType.DISTRIBUTION
            else -> TrendChartType.FREQUENCY
        }
    }

    /** Remembered per-form chart type when still available for [range], else the default rule. */
    fun resolveChartType(
        form: FormEntity,
        scope: TrendScope,
        range: TrendRange,
        remembered: TrendChartType?,
    ): TrendChartType {
        val available = availableChartTypes(scope, range)
        if (remembered != null && remembered in available) return remembered
        return defaultChartTypeFrom(form, available)
    }

    /**
     * Default numeric metrics:
     *  - preset blood pressure: the first two numeric keys sharing a unit (usually 高压值/低压值);
     *    when no pair shares a unit, only the first numeric key;
     *  - any other form: the first numeric key.
     */
    fun defaultNumericKeyIds(form: FormEntity, scope: TrendScope): List<String> {
        val nums = numericKeys(scope)
        if (nums.isEmpty()) return emptyList()
        if (form.presetType == PresetTypes.BLOOD_PRESSURE) {
            for (i in nums.indices) {
                for (j in i + 1 until nums.size) {
                    if (normalizedUnit(nums[i]) == normalizedUnit(nums[j])) {
                        return listOf(nums[i].id, nums[j].id)
                    }
                }
            }
        }
        return listOf(nums.first().id)
    }

    /**
     * Resolves remembered metric ids against the current keys (PRD 5.5.2 / v1.2.1 errata):
     *
     *  - `null` — the user has never chosen metrics for this form: apply the default rule;
     *  - empty list — the user explicitly cleared all metrics: keep the empty selection (the
     *    chart then shows a "choose metrics" prompt and every numeric key is selectable);
     *  - non-empty — kept (in selection order) only while every id still refers to an existing
     *    numeric key, there are 1-2 of them and they share one unit; otherwise the whole
     *    selection is invalid and falls back to the default rule.
     */
    fun resolveNumericKeyIds(selected: List<String>?, form: FormEntity, scope: TrendScope): List<String> {
        if (selected == null) return defaultNumericKeyIds(form, scope)
        if (selected.isEmpty()) return emptyList()
        val nums = numericKeys(scope).associateBy { it.id }
        val distinct = selected.distinct()
        val valid = distinct.mapNotNull { nums[it] }
        if (valid.isEmpty() || valid.size != distinct.size || valid.size > MAX_NUMERIC_SERIES) {
            return defaultNumericKeyIds(form, scope)
        }
        val unit = normalizedUnit(valid.first())
        if (valid.any { normalizedUnit(it) != unit }) return defaultNumericKeyIds(form, scope)
        return valid.map { it.id }
    }

    /** True when [keyId] may be added to [selected]: unselected numeric key, room left, same unit. */
    fun canAddNumericKey(selected: List<String>, keyId: String, scope: TrendScope): Boolean {
        val nums = numericKeys(scope)
        val key = nums.firstOrNull { it.id == keyId } ?: return false
        if (selected.contains(keyId)) return false
        val current = selected.mapNotNull { id -> nums.firstOrNull { it.id == id } }
        if (current.size >= MAX_NUMERIC_SERIES) return false
        if (current.isEmpty()) return true
        return current.all { normalizedUnit(it) == normalizedUnit(key) }
    }

    /**
     * Applies a metric chip tap to the already-resolved current selection:
     *
     *  - tapping a selected key removes it; removing the last selected key is allowed and yields
     *    an empty selection (PRD v1.2.1: all metrics can be cleared so a metric of another unit
     *    group becomes reachable);
     *  - tapping an unselected key adds it while the current selection is empty, or while fewer
     *    than 2 same-unit keys are selected; different-unit / over-limit taps keep the current
     *    selection unchanged.
     */
    fun toggleNumericKey(current: List<String>, keyId: String, form: FormEntity, scope: TrendScope): List<String> {
        val sanitized = selectNumericKeys(numericKeys(scope), current).map { it.id }
        return when {
            keyId in sanitized -> if (sanitized.size <= 1) emptyList() else sanitized - keyId
            canAddNumericKey(sanitized, keyId, scope) -> sanitized + keyId
            else -> sanitized
        }
    }

    /**
     * Default form: the first form (in list/join order) that has records; if none has
     * records, the preset blood-pressure form; otherwise the first form. Null when empty.
     */
    fun defaultForm(forms: List<FormEntity>, recordCounts: Map<String, Int>): FormEntity? {
        val ordered = orderedForms(forms)
        if (ordered.isEmpty()) return null
        ordered.firstOrNull { (recordCounts[it.id] ?: 0) > 0 }?.let { return it }
        ordered.firstOrNull { it.presetType == PresetTypes.BLOOD_PRESSURE }?.let { return it }
        return ordered.first()
    }

    /** Remembered form when it still exists; otherwise the default form rule. */
    fun resolveForm(forms: List<FormEntity>, recordCounts: Map<String, Int>, rememberedFormId: String?): FormEntity? {
        orderedForms(forms).firstOrNull { it.id == rememberedFormId }?.let { return it }
        return defaultForm(forms, recordCounts)
    }

    private fun orderedForms(forms: List<FormEntity>): List<FormEntity> =
        forms.sortedWith(compareBy<FormEntity>({ it.position }, { it.createdAt }, { it.id }))

    // ---------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------

    private data class ScannedRecord(
        val record: RecordEntity,
        val ms: Long,
        val date: LocalDate,
        val raw: JsonObject?,
    )

    private data class Scan(
        val range: TrendDateRange?,
        val inRange: List<ScannedRecord>,
    )

    private fun effectiveTimeMs(record: RecordEntity, timeKeyId: String?, raw: JsonObject?): Long {
        if (timeKeyId == null) return record.createdAt
        val element = raw?.get(timeKeyId) as? JsonPrimitive ?: return record.createdAt
        if (!element.isString) return record.createdAt
        val text = element.contentOrNull?.trim().orEmpty()
        if (text.isEmpty()) return record.createdAt
        return TimeUtils.parseInstant(text)?.toEpochMilli() ?: record.createdAt
    }

    /**
     * Parses every record once (effective time + raw values), resolves the range and
     * returns the in-range records ordered by effective time, then creation time, then id.
     */
    private fun scan(scope: TrendScope, range: TrendRange): Scan {
        val zone = scope.zone
        val today = scope.today
        val scanned = scope.records.map { record ->
            val raw = RecordValues.rawObject(record.valuesJson)
            val ms = effectiveTimeMs(record, scope.timeKeyId, raw)
            ScannedRecord(
                record = record,
                ms = ms,
                date = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate(),
                raw = raw,
            )
        }
        val resolved: TrendDateRange? = when {
            range.days != null -> TrendDateRange(today.minusDays((range.days - 1).toLong()), today)
            scanned.isEmpty() -> null
            else -> TrendDateRange(minOf(scanned.minOf { it.date }, today), today)
        }
        val inRange = if (resolved == null) {
            emptyList()
        } else {
            scanned
                .filter { it.date in resolved }
                .sortedWith(
                    compareBy<ScannedRecord>({ it.ms }, { it.record.createdAt }, { it.record.id })
                )
        }
        return Scan(resolved, inRange)
    }

    private fun selectNumericKeys(numeric: List<KeyEntity>, selectedKeyIds: List<String>): List<KeyEntity> {
        val byId = numeric.associateBy { it.id }
        val result = ArrayList<KeyEntity>(MAX_NUMERIC_SERIES)
        var anchorUnit: String? = null
        for (id in selectedKeyIds) {
            if (result.size >= MAX_NUMERIC_SERIES) break
            val key = byId[id] ?: continue
            if (result.any { it.id == key.id }) continue
            val unit = normalizedUnit(key)
            if (anchorUnit == null) {
                anchorUnit = unit
                result.add(key)
            } else if (unit == anchorUnit) {
                result.add(key)
            }
        }
        return result
    }

    private fun readNumber(raw: JsonObject, keyId: String): Double? {
        val element = raw[keyId] as? JsonPrimitive ?: return null
        val value = element.doubleOrNull ?: element.contentOrNull?.trim()?.toDoubleOrNull() ?: return null
        return value.takeIf { it.isFinite() }
    }
}
