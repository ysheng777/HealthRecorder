package com.healthmanager.app.ui.trends

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.PresetTypes
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.domain.TrendCalculator
import com.healthmanager.app.domain.TrendCalculator.AxisScale
import com.healthmanager.app.domain.TrendCalculator.DistributionChart
import com.healthmanager.app.domain.TrendCalculator.FrequencyBucket
import com.healthmanager.app.domain.TrendCalculator.FrequencyChart
import com.healthmanager.app.domain.TrendCalculator.NumericSeries
import com.healthmanager.app.domain.TrendCalculator.NumericTrend
import com.healthmanager.app.domain.TrendCalculator.TrendPoint
import com.healthmanager.app.domain.TrendRange
import com.healthmanager.app.ui.theme.Blue
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Coral
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.min

// ---------------------------------------------------------------------------
// Shared card pieces
// ---------------------------------------------------------------------------

private val seriesColors = listOf(Coral, Blue)

private fun seriesColor(index: Int): Color = seriesColors.getOrElse(index) { Primary }

@Composable
internal fun TrendCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = CardBg,
        shadowElevation = 2.dp,
        tonalElevation = 0.dp,
    ) {
        Column(modifier = Modifier.padding(16.dp)) { content() }
    }
}

@Composable
private fun ChartCardHeader(title: String, subtitle: String, chip: String? = null) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold),
                color = MainText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = SecondaryText,
                )
            }
        }
        if (!chip.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(PrimarySoft.copy(alpha = 0.9f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = chip,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                    color = PrimaryDark,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun TrendNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
        color = SecondaryText,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ChartEmptyState(
    icon: ImageVector,
    message: String,
    canViewAll: Boolean,
    onViewAll: () -> Unit,
    onGoRecord: (() -> Unit)?,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.size(52.dp).clip(CircleShape).background(PrimarySoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = Primary, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = MainText,
            textAlign = TextAlign.Center,
        )
        if (canViewAll || onGoRecord != null) {
            Spacer(Modifier.height(14.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canViewAll) {
                    OutlinedButton(
                        onClick = onViewAll,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
                    ) {
                        Text("查看全部", style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp))
                    }
                }
                if (onGoRecord != null) {
                    Button(
                        onClick = onGoRecord,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
                    ) {
                        Text("去记录", style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp))
                    }
                }
            }
        }
    }
}

// ===========================================================================
// Numeric trend (Canvas line chart)
// ===========================================================================

@Composable
internal fun NumericTrendCard(
    form: FormEntity,
    range: TrendRange,
    trend: NumericTrend,
    selectedMetricNames: List<String>,
    canViewAll: Boolean,
    onViewAll: () -> Unit,
    onGoRecord: () -> Unit,
) {
    val title = numericChartTitle(form.name)
    var selectedRecordId by remember(trend) { mutableStateOf<String?>(null) }
    val baseSummary = remember(trend, title, range) { numericSummary(trend, title, range) }
    val summary = remember(baseSummary, trend, selectedRecordId) {
        val selectedId = selectedRecordId
        if (selectedId == null) {
            baseSummary
        } else {
            val points = trend.series.mapNotNull { s ->
                s.points.firstOrNull { it.recordId == selectedId }?.let { p -> s to p }
            }
            if (points.isEmpty()) {
                baseSummary
            } else {
                val time = TimeUtils.formatDisplay(points.first().second.effectiveMs)
                val values = trend.series.joinToString("、") { s ->
                    val point = points.firstOrNull { it.first.keyId == s.keyId }?.second
                    if (point == null) "${s.name} —"
                    else "${s.name} ${formatValueWithUnit(point.value, s.unit)}"
                }
                "$baseSummary；已选 $time：$values"
            }
        }
    }

    TrendCard {
        ChartCardHeader(
            title = title,
            subtitle = "",
            chip = trend.unit.takeIf { it.isNotBlank() },
        )
        if (!trend.hasData) {
            val noMetricSelected = selectedMetricNames.none { it.isNotBlank() }
            val names = selectedMetricNames.filter { it.isNotBlank() }.joinToString("、").ifEmpty { "指标" }
            ChartEmptyState(
                icon = Icons.Filled.BarChart,
                message = if (noMetricSelected) {
                    "请在上方选择 1–2 项指标（同一单位）"
                } else {
                    "该时间范围内暂无${names}数据"
                },
                canViewAll = !noMetricSelected && canViewAll,
                onViewAll = onViewAll,
                onGoRecord = if (noMetricSelected) null else onGoRecord,
            )
        } else {
            Spacer(Modifier.height(8.dp))
            NumericAverageSummary(trend)
            Spacer(Modifier.height(6.dp))
            NumericChartCanvas(
                trend = trend,
                selectedRecordId = selectedRecordId,
                summary = summary,
                onSelectRecord = { selectedRecordId = it },
                modifier = Modifier.fillMaxWidth().height(236.dp),
            )
            Spacer(Modifier.height(6.dp))
            NumericLegend(trend)
        }
    }
}

private fun numericChartTitle(formName: String): String {
    val base = formName.trim()
    return when {
        base.isEmpty() -> "数值趋势"
        base.endsWith("趋势") -> base
        base.endsWith("记录") -> base.removeSuffix("记录") + "趋势"
        else -> "${base}趋势"
    }
}

private fun formatValueWithUnit(value: Double, unit: String): String =
    FieldRules.formatNumber(value) + if (unit.isNotBlank()) " $unit" else ""

private fun numericSummary(trend: NumericTrend, title: String, range: TrendRange): String {
    if (!trend.hasData) return "${range.label}${title}，暂无数据"
    val latest = trend.series.mapNotNull { s ->
        s.points.lastOrNull()?.let { p -> "${s.name}最新 ${formatValueWithUnit(p.value, s.unit)}" }
    }
    val tail = if (latest.isEmpty()) "" else "，${latest.joinToString("，")}"
    return "${range.label}${title}，纳入 ${trend.includedRecordCount} 个数据点$tail"
}

/**
 * 数值趋势平均值摘要（PRD v1.5）：
 * 只展示当前所选指标（1–2 项，顺序与图例一致），每项显示「{指标名}平均值」+ 数值/单位；
 * 某指标当前范围无数据点时显示「—」；整体无数据时由上层空态处理，不显示本卡。
 */
@Composable
private fun NumericAverageSummary(trend: NumericTrend) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFFF7FBFA),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = "平均值",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = MainText,
            )
            Text(
                text = "按当前范围与所选指标计算",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = SecondaryText,
            )
            Spacer(Modifier.height(6.dp))
            trend.series.forEach { series ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(seriesColor(series.colorIndex)))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${series.name}平均值",
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                        color = MainText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    val average = series.average
                    Text(
                        text = average?.let { formatValueWithUnit(it, series.unit) } ?: "—",
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                        color = if (average == null) SecondaryText else MainText,
                        maxLines = 2,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
    }
}

@Composable
private fun NumericLegend(trend: NumericTrend) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            trend.series.forEach { series ->
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(seriesColor(series.colorIndex)))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = series.name,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                        color = MainText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = "${trend.includedRecordCount} 个数据点",
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            color = SecondaryText,
            maxLines = 1,
        )
    }
}

private data class PlotGeometry(
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
    val canvasWidth: Float,
    val canvasHeight: Float,
    val minMs: Long,
    val maxMs: Long,
    val yMin: Double,
    val yMax: Double,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun xFor(ms: Long): Float =
        if (maxMs == minMs) (left + right) / 2f
        else left + (ms - minMs).toFloat() / (maxMs - minMs).toFloat() * width

    fun yFor(value: Double): Float {
        val span = yMax - yMin
        return if (span <= 0.0) (top + bottom) / 2f
        else bottom - ((value - yMin) / span).toFloat() * height
    }
}

/** Shared geometry for drawing and hit-testing (no text measurement needed). */
private fun numericGeometry(
    width: Float,
    height: Float,
    trend: NumericTrend,
    axis: AxisScale,
    yTextPx: Float,
    dpPx: Float,
): PlotGeometry {
    val maxChars = axis.ticks.maxOf { TrendCalculator.formatAxisTick(it, axis.decimals).length }.coerceAtLeast(1)
    val gutter = maxChars * yTextPx * 0.62f + 8f * dpPx
    val left = gutter + 10f * dpPx
    val right = width - 16f * dpPx
    val top = 14f * dpPx
    val bottom = height - 30f * dpPx
    val minMs = trend.xAxisTicks.firstOrNull()?.ms ?: 0L
    val maxMs = trend.xAxisTicks.lastOrNull()?.ms ?: minMs
    return PlotGeometry(
        left = left,
        right = maxOf(left + 1f, right),
        top = top,
        bottom = maxOf(top + 1f, bottom),
        canvasWidth = width,
        canvasHeight = height,
        minMs = minMs,
        maxMs = maxMs,
        yMin = axis.min,
        yMax = axis.max,
    )
}

/** Geometry + measured text of the value pill drawn next to a series' last point. */
private data class ValuePill(
    val rect: androidx.compose.ui.geometry.Rect,
    val text: String,
    val paint: Paint,
)

/**
 * Shared by drawing and hit-testing: the pill sits to the left of the last point (or to
 * its right when there is no room), above it for the first series and below it for the
 * second series, and is clamped inside the plot area.
 */
private fun numericValuePill(
    series: NumericSeries,
    geometry: PlotGeometry,
    dpPx: Float,
    textSizePx: Float,
): ValuePill? {
    val last = series.points.lastOrNull() ?: return null
    val text = FieldRules.formatNumber(last.value)
    val paint = textPaint(textSizePx, seriesColor(series.colorIndex), bold = true, align = Paint.Align.LEFT)
    val fm = paint.fontMetrics
    val textWidth = paint.measureText(text)
    val textHeight = fm.descent - fm.ascent
    val padH = 6f * dpPx
    val padV = 3f * dpPx
    val pillWidth = textWidth + padH * 2f
    val pillHeight = textHeight + padV * 2f
    val px = geometry.xFor(last.effectiveMs)
    val py = geometry.yFor(last.value)
    var pillX = px - 8f * dpPx - pillWidth
    if (pillX < geometry.left) pillX = px + 8f * dpPx
    pillX = pillX.coerceIn(geometry.left, maxOf(geometry.left, geometry.right - pillWidth))
    val preferAbove = series.colorIndex == 0
    var pillY = if (preferAbove) py - 9f * dpPx - pillHeight else py + 9f * dpPx
    if (pillY < geometry.top) pillY = py + 9f * dpPx
    if (pillY + pillHeight > geometry.bottom) pillY = py - 9f * dpPx - pillHeight
    pillY = pillY.coerceIn(0f, maxOf(0f, geometry.canvasHeight - pillHeight))
    return ValuePill(
        rect = androidx.compose.ui.geometry.Rect(pillX, pillY, pillX + pillWidth, pillY + pillHeight),
        text = text,
        paint = paint,
    )
}

/** Hit radius for data points: 18dp radius -> 36dp diameter (larger than the 24dp minimum). */
private const val POINT_HIT_RADIUS_DP = 18f

@Composable
private fun NumericChartCanvas(
    trend: NumericTrend,
    selectedRecordId: String?,
    summary: String,
    onSelectRecord: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val axis = trend.yAxis ?: return
    Canvas(
        modifier = modifier
            .semantics { contentDescription = summary }
            .pointerInput(trend, selectedRecordId) {
                detectTapGestures { position ->
                    val geometry = numericGeometry(
                        width = size.width.toFloat(),
                        height = size.height.toFloat(),
                        trend = trend,
                        axis = axis,
                        yTextPx = 10.sp.toPx(),
                        dpPx = density,
                    )
                    val hitRadius = POINT_HIT_RADIUS_DP * density
                    var bestRecordId: String? = null
                    var bestDistance = Float.MAX_VALUE
                    // Data points take priority (nearest within the touch radius)...
                    trend.series.forEach { series ->
                        series.points.forEach { point ->
                            val dx = geometry.xFor(point.effectiveMs) - position.x
                            val dy = geometry.yFor(point.value) - position.y
                            val distance = hypot(dx, dy)
                            if (distance <= hitRadius && distance < bestDistance) {
                                bestDistance = distance
                                bestRecordId = point.recordId
                            }
                        }
                    }
                    // ...and the value pills are part of the last point's touch target when
                    // the tap is not close to any point.
                    if (bestRecordId == null) {
                        trend.series.forEach { series ->
                            val pill = numericValuePill(series, geometry, density, 10.sp.toPx()) ?: return@forEach
                            if (pill.rect.contains(position)) {
                                bestRecordId = series.points.last().recordId
                            }
                        }
                    }
                    onSelectRecord(bestRecordId)
                }
            },
    ) {
        val dp = density
        val geometry = numericGeometry(
            width = size.width,
            height = size.height,
            trend = trend,
            axis = axis,
            yTextPx = 10.sp.toPx(),
            dpPx = dp,
        )
        val native = drawContext.canvas.nativeCanvas
        val gridColor = DividerColor
        val dash = PathEffect.dashPathEffect(floatArrayOf(4f * dp, 4f * dp), 0f)

        // Y grid + tick labels (right aligned in the gutter).
        val yPaint = textPaint(10.sp.toPx(), SecondaryText, align = Paint.Align.RIGHT)
        axis.ticks.forEach { tick ->
            val y = geometry.yFor(tick)
            drawLine(
                color = gridColor.copy(alpha = 0.8f),
                start = Offset(geometry.left, y),
                end = Offset(geometry.right, y),
                strokeWidth = 1f * dp,
                pathEffect = dash,
            )
            val baseline = y - (yPaint.ascent() + yPaint.descent()) / 2f
            native.drawText(TrendCalculator.formatAxisTick(tick, axis.decimals), geometry.left - 7f * dp, baseline, yPaint)
        }
        // X baseline.
        drawLine(
            color = DividerColor,
            start = Offset(geometry.left, geometry.bottom),
            end = Offset(geometry.right, geometry.bottom),
            strokeWidth = 1f * dp,
        )

        // X tick labels, clamped to the canvas.
        val xPaint = textPaint(10.sp.toPx(), SecondaryText, align = Paint.Align.CENTER)
        val xCenterY = geometry.bottom + 15f * dp
        trend.xAxisTicks.forEach { tick ->
            val labelWidth = xPaint.measureText(tick.label)
            val x = geometry.xFor(tick.ms).coerceIn(
                labelWidth / 2f + 2f * dp,
                maxOf(labelWidth / 2f + 2f * dp, size.width - labelWidth / 2f - 2f * dp),
            )
            val baseline = xCenterY - (xPaint.ascent() + xPaint.descent()) / 2f
            native.drawText(tick.label, x, baseline, xPaint)
        }

        // Soft area fill beneath the first series (visual only).
        val first = trend.series.firstOrNull()
        if (first != null && first.points.size >= 2) {
            val area = Path()
            val firstX = geometry.xFor(first.points.first().effectiveMs)
            area.moveTo(firstX, geometry.bottom)
            first.points.forEach { p -> area.lineTo(geometry.xFor(p.effectiveMs), geometry.yFor(p.value)) }
            area.lineTo(geometry.xFor(first.points.last().effectiveMs), geometry.bottom)
            area.close()
            val topY = first.points.minOf { geometry.yFor(it.value) }
            drawPath(
                path = area,
                brush = Brush.verticalGradient(
                    colors = listOf(Coral.copy(alpha = 0.16f), Coral.copy(alpha = 0.02f)),
                    startY = topY,
                    endY = geometry.bottom,
                ),
            )
        }

        // Lines (connected between available points; no line for a single point).
        trend.series.forEach { series ->
            if (series.points.size >= 2) {
                val color = seriesColor(series.colorIndex)
                val path = Path()
                series.points.forEachIndexed { index, point ->
                    val x = geometry.xFor(point.effectiveMs)
                    val y = geometry.yFor(point.value)
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    color = color,
                    style = Stroke(width = 2.2f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }

        // Data points on top of the lines.
        trend.series.forEach { series ->
            val color = seriesColor(series.colorIndex)
            series.points.forEach { point ->
                val center = Offset(geometry.xFor(point.effectiveMs), geometry.yFor(point.value))
                val selected = selectedRecordId != null && point.recordId == selectedRecordId
                if (selected) {
                    drawCircle(color = color.copy(alpha = 0.18f), radius = 9.5f * dp, center = center)
                }
                val radius = if (selected) 5.6f * dp else 4.2f * dp
                drawCircle(color = CardBg, radius = radius, center = center)
                drawCircle(
                    color = color,
                    radius = radius,
                    center = center,
                    style = Stroke(width = (if (selected) 2.8f else 2.2f) * dp),
                )
            }
        }

        // Value labels next to each series' last point.
        trend.series.forEach { series ->
            val pill = numericValuePill(series, geometry, dp, 10.sp.toPx()) ?: return@forEach
            val color = seriesColor(series.colorIndex)
            drawRoundRect(
                color = color.copy(alpha = 0.14f),
                topLeft = pill.rect.topLeft,
                size = pill.rect.size,
                cornerRadius = CornerRadius(6f * dp, 6f * dp),
            )
            val fm = pill.paint.fontMetrics
            val baseline = pill.rect.top + (pill.rect.height - (fm.descent - fm.ascent)) / 2f - fm.ascent
            native.drawText(pill.text, pill.rect.left + 6f * dp, baseline, pill.paint)
        }

        // Tooltip for the selected record: full `yyyy-MM-dd HH:mm` + all selected metric values.
        val selectedId = selectedRecordId
        if (selectedId != null) {
            drawNumericTooltip(trend = trend, geometry = geometry, selectedRecordId = selectedId, dp = dp)
        }
    }
}

private fun DrawScope.drawNumericTooltip(
    trend: NumericTrend,
    geometry: PlotGeometry,
    selectedRecordId: String,
    dp: Float,
) {
    val selectedPoints = trend.series.mapNotNull { series ->
        series.points.firstOrNull { it.recordId == selectedRecordId }?.let { series to it }
    }
    if (selectedPoints.isEmpty()) return

    val titlePaint = textPaint(11.sp.toPx(), MainText, bold = true, align = Paint.Align.LEFT)
    val namePaint = textPaint(10.5.sp.toPx(), SecondaryText, align = Paint.Align.LEFT)
    val valuePaint = textPaint(10.5.sp.toPx(), MainText, align = Paint.Align.LEFT)
    val title = TimeUtils.formatDisplay(selectedPoints.first().second.effectiveMs)
    val titleWidth = titlePaint.measureText(title)

    val padH = 10f * dp
    val padV = 8f * dp
    val rowHeight = (valuePaint.descent() - valuePaint.ascent()) + 4f * dp
    val titleHeight = (titlePaint.descent() - titlePaint.ascent()) + 3f * dp
    val rowGap = 4f * dp
    val dotSlot = 8f * dp
    val nameGap = 5f * dp
    val contentLimit = geometry.width - padH * 2f

    data class TooltipRow(val color: Color, val name: String, val value: String)

    val rows = trend.series.map { series ->
        val point = selectedPoints.firstOrNull { it.first.keyId == series.keyId }?.second
        val valueText = if (point == null) "—" else formatValueWithUnit(point.value, series.unit)
        val valueWidth = valuePaint.measureText(valueText)
        val allowedNameWidth = (contentLimit - dotSlot - nameGap - valueWidth - 4f * dp).coerceAtLeast(24f * dp)
        val nameText = ellipsize(namePaint, series.name, allowedNameWidth)
        TooltipRow(seriesColor(series.colorIndex), nameText, valueText)
    }

    val widestRow = rows.maxOf { row ->
        dotSlot + namePaint.measureText(row.name) + nameGap + valuePaint.measureText(row.value)
    }
    val boxWidth = min(maxOf(titleWidth, widestRow) + padH * 2f, geometry.width)
    val boxHeight = padV * 2f + titleHeight + rowGap + rows.size * rowHeight

    val anchorX = geometry.xFor(selectedPoints.first().second.effectiveMs)
    val anchorY = selectedPoints.minOf { geometry.yFor(it.second.value) }
    var boxX = anchorX - boxWidth / 2f
    boxX = boxX.coerceIn(geometry.left, maxOf(geometry.left, geometry.right - boxWidth))
    var boxY = anchorY - boxHeight - 12f * dp
    if (boxY < 2f * dp) boxY = anchorY + 12f * dp
    boxY = boxY.coerceIn(2f * dp, maxOf(2f * dp, size.height - boxHeight - 2f * dp))

    // Soft shadow, white card, hairline border.
    drawRoundRect(
        color = Color(0x1A000000),
        topLeft = Offset(boxX, boxY + 2f * dp),
        size = Size(boxWidth, boxHeight),
        cornerRadius = CornerRadius(12f * dp, 12f * dp),
    )
    drawRoundRect(
        color = CardBg,
        topLeft = Offset(boxX, boxY),
        size = Size(boxWidth, boxHeight),
        cornerRadius = CornerRadius(12f * dp, 12f * dp),
    )
    drawRoundRect(
        color = DividerColor,
        topLeft = Offset(boxX, boxY),
        size = Size(boxWidth, boxHeight),
        cornerRadius = CornerRadius(12f * dp, 12f * dp),
        style = Stroke(width = 1f * dp),
    )

    val native = drawContext.canvas.nativeCanvas
    native.drawText(title, boxX + padH, boxY + padV - titlePaint.ascent(), titlePaint)

    var rowTop = boxY + padV + titleHeight + rowGap
    rows.forEach { row ->
        val centerY = rowTop + rowHeight / 2f
        drawCircle(
            color = row.color,
            radius = 2.5f * dp,
            center = Offset(boxX + padH + 2.5f * dp, centerY),
        )
        val baseline = centerY - (valuePaint.ascent() + valuePaint.descent()) / 2f
        val nameX = boxX + padH + dotSlot
        native.drawText(row.name, nameX, baseline, namePaint)
        val nameWidth = namePaint.measureText(row.name)
        native.drawText(row.value, nameX + nameWidth + nameGap, baseline, valuePaint)
        rowTop += rowHeight
    }
}

private fun ellipsize(paint: Paint, text: String, maxWidth: Float): String {
    if (maxWidth <= 0f || paint.measureText(text) <= maxWidth) return text
    val ellipsis = "…"
    var end = text.length
    while (end > 0 && paint.measureText(text.substring(0, end) + ellipsis) > maxWidth) {
        end--
    }
    return if (end <= 0) ellipsis else text.substring(0, end) + ellipsis
}

private fun textPaint(
    sizePx: Float,
    color: Color,
    bold: Boolean = false,
    align: Paint.Align = Paint.Align.LEFT,
): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = sizePx
    this.color = color.toArgb()
    textAlign = align
    typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
    isSubpixelText = true
}

// ===========================================================================
// Record frequency (Canvas bar chart inside a LazyRow; Y axis stays fixed)
// ===========================================================================

private const val FREQUENCY_PLOT_TOP_DP = 20f
private const val FREQUENCY_PLOT_HEIGHT_DP = 180f
private const val FREQUENCY_X_LABEL_HEIGHT_DP = 22f
private const val FREQUENCY_Y_AXIS_WIDTH_DP = 34f
private const val FREQUENCY_SCROLL_THRESHOLD = 10
private const val FREQUENCY_SLOT_WIDTH_DP = 42f

@Composable
internal fun FrequencyCard(
    form: FormEntity,
    range: TrendRange,
    chart: FrequencyChart,
    canViewAll: Boolean,
    onViewAll: () -> Unit,
    onGoRecord: () -> Unit,
) {
    val isMedication = form.presetType == PresetTypes.MEDICATION
    val title = if (isMedication) "用药频次" else "记录频次"
    var selectedLabel by remember(chart) { mutableStateOf<String?>(null) }
    val selectedBucket = selectedLabel?.let { label -> chart.buckets.firstOrNull { it.label == label } }

    TrendCard {
        ChartCardHeader(
            title = title,
            subtitle = range.label,
            chip = chart.bucketUnit?.label,
        )
        if (chart.totalRecords == 0 || chart.bucketUnit == null) {
            ChartEmptyState(
                icon = Icons.Filled.BarChart,
                message = "该时间范围内还没有记录",
                canViewAll = canViewAll,
                onViewAll = onViewAll,
                onGoRecord = onGoRecord,
            )
            if (isMedication) {
                Spacer(Modifier.height(6.dp))
                TrendNote("按服药事件次数统计，一次服药含多种药仍计 1 次。")
            }
        } else {
            Spacer(Modifier.height(10.dp))
            FrequencyBars(
                chart = chart,
                summary = "$title，${range.label}，${chart.bucketUnit?.label ?: "按日"}分桶，共 ${chart.totalRecords} 条记录",
                selectedLabel = selectedBucket?.label,
                onSelect = { label -> selectedLabel = label },
                modifier = Modifier.fillMaxWidth(),
            )
            if (selectedBucket != null) {
                Spacer(Modifier.height(8.dp))
                BucketDetail(bucket = selectedBucket)
            }
            Spacer(Modifier.height(8.dp))
            TrendNote(
                if (isMedication) {
                    "按服药事件次数统计，一次服药含多种药仍计 1 次；共 ${chart.totalRecords} 条记录。"
                } else {
                    "按记录条数统计，范围内全部记录均计入；共 ${chart.totalRecords} 条记录。"
                }
            )
        }
    }
}

private fun countAxisScale(maxCount: Int): AxisScale {
    val maxValue = maxCount.coerceAtLeast(1)
    var magnitude = 1
    var step = 1
    loop@ while (true) {
        for (candidateMultiplier in intArrayOf(1, 2, 5)) {
            val candidate = candidateMultiplier * magnitude
            if (ceil(maxValue.toDouble() / candidate) <= 4.0) {
                step = candidate
                break@loop
            }
        }
        magnitude *= 10
    }
    val intervals = ceil(maxValue.toDouble() / step).toInt().coerceAtLeast(1)
    val ticks = (0..intervals).map { (it * step).toDouble() }
    return AxisScale(
        min = 0.0,
        max = (intervals * step).toDouble(),
        step = step.toDouble(),
        ticks = ticks,
        decimals = 0,
    )
}

private fun yForCount(count: Double, axis: AxisScale, top: Float, bottom: Float): Float {
    val span = axis.max - axis.min
    return if (span <= 0.0) bottom else bottom - ((count - axis.min) / span).toFloat() * (bottom - top)
}

@Composable
private fun FrequencyBars(
    chart: FrequencyChart,
    summary: String,
    selectedLabel: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val buckets = chart.buckets
    val n = buckets.size
    if (n == 0) return
    val axis = remember(buckets) { countAxisScale(buckets.maxOf { it.count }) }
    val maxTickChars = axis.ticks.maxOf { TrendCalculator.formatAxisTick(it, axis.decimals).length }
    val listState = rememberLazyListState()
    val labels = remember(buckets) { buckets.map { it.label } }
    LaunchedEffect(chart.bucketUnit, labels) {
        if (n > FREQUENCY_SCROLL_THRESHOLD) listState.scrollToItem(n - 1) else listState.scrollToItem(0)
    }
    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        // The Y axis stays visible; widen its gutter for large tick labels so they never clip.
        val yAxisWidth = with(density) {
            (maxTickChars * 10.sp.toPx() * 0.62f + 12.dp.toPx()).toDp()
        }.coerceAtLeast(FREQUENCY_Y_AXIS_WIDTH_DP.dp)
        val plotHeight = FREQUENCY_PLOT_HEIGHT_DP.dp
        val xLabelHeight = FREQUENCY_X_LABEL_HEIGHT_DP.dp
        val availablePlot = (maxWidth - yAxisWidth).coerceAtLeast(80.dp)
        val slotWidth = if (n > FREQUENCY_SCROLL_THRESHOLD) {
            FREQUENCY_SLOT_WIDTH_DP.dp
        } else {
            (availablePlot / n).coerceAtLeast(24.dp)
        }
        // Label thinning: hide labels that would collide with their neighbour.
        val maxLabelEm = buckets.maxOf { bucket ->
            bucket.label.sumOf { ch -> if (ch == '-') 0.34 else 0.56 }
        }.toFloat()
        val labelPx = with(density) { 10.sp.toPx() * maxLabelEm + 4.dp.toPx() }
        val slotPx = with(density) { slotWidth.toPx() }
        val step = ceil(labelPx / slotPx).toInt().coerceAtLeast(1)
        val offset = (n - 1) % step
        // Bar-top counts only when the bars are few and a count label fits in its slot.
        val maxCountDigits = buckets.maxOf { it.count }.toString().length
        val countLabelPx = with(density) { maxCountDigits * 10.sp.toPx() * 0.58f + 4.dp.toPx() }
        val showCounts = n <= FREQUENCY_SCROLL_THRESHOLD && countLabelPx <= slotPx

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = summary },
        ) {
            FrequencyYAxis(
                axis = axis,
                width = yAxisWidth,
                plotHeight = plotHeight,
                xLabelHeight = xLabelHeight,
                onBlank = { onSelect(null) },
            )
            LazyRow(
                state = listState,
                modifier = Modifier.weight(1f),
            ) {
                itemsIndexed(buckets, key = { _, bucket -> bucket.label }) { index, bucket ->
                    val showLabel = index >= offset && (index - offset) % step == 0
                    FrequencyBarItem(
                        bucket = bucket,
                        axis = axis,
                        slotWidth = slotWidth,
                        plotHeight = plotHeight,
                        xLabelHeight = xLabelHeight,
                        showCount = showCounts,
                        showXLabel = showLabel,
                        selected = bucket.label == selectedLabel,
                        onSelect = { onSelect(bucket.label) },
                        onBlank = { onSelect(null) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FrequencyYAxis(
    axis: AxisScale,
    width: Dp,
    plotHeight: Dp,
    xLabelHeight: Dp,
    onBlank: () -> Unit,
) {
    Canvas(
        modifier = Modifier
            .width(width)
            .height(plotHeight + xLabelHeight)
            .pointerInput(Unit) { detectTapGestures { onBlank() } },
    ) {
        val top = FREQUENCY_PLOT_TOP_DP.dp.toPx()
        val bottom = plotHeight.toPx()
        val axisX = size.width - 2.dp.toPx()
        val paint = textPaint(10.sp.toPx(), SecondaryText, align = Paint.Align.RIGHT)
        val native = drawContext.canvas.nativeCanvas
        axis.ticks.forEach { tick ->
            val y = yForCount(tick, axis, top, bottom)
            drawLine(
                color = DividerColor,
                start = Offset(axisX, y),
                end = Offset(size.width, y),
                strokeWidth = 1.dp.toPx(),
            )
            val baseline = y - (paint.ascent() + paint.descent()) / 2f
            native.drawText(TrendCalculator.formatAxisTick(tick, axis.decimals), axisX - 6.dp.toPx(), baseline, paint)
        }
        drawLine(
            color = DividerColor,
            start = Offset(axisX, top),
            end = Offset(axisX, bottom),
            strokeWidth = 1.dp.toPx(),
        )
    }
}

@Composable
private fun FrequencyBarItem(
    bucket: FrequencyBucket,
    axis: AxisScale,
    slotWidth: Dp,
    plotHeight: Dp,
    xLabelHeight: Dp,
    showCount: Boolean,
    showXLabel: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    onBlank: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(slotWidth)
            .semantics(mergeDescendants = true) {
                contentDescription = "${bucket.label}，${bucket.count} 条记录" + if (selected) "，已选中" else ""
                onClick(label = "查看分桶") {
                    onSelect()
                    true
                }
            }
            .pointerInput(bucket.label, bucket.count, axis, slotWidth, plotHeight) {
                detectTapGestures { position ->
                    val top = FREQUENCY_PLOT_TOP_DP.dp.toPx()
                    val bottom = plotHeight.toPx()
                    val ratio = if (axis.max > axis.min) (bucket.count / (axis.max - axis.min)).toFloat() else 0f
                    val barTop = bottom - (ratio * (bottom - top)).coerceAtLeast(0f)
                    // Hit area: the bar (8dp slop, at least 24dp tall) plus the bucket's label row.
                    val hitTop = minOf(barTop - 8.dp.toPx(), bottom - 24.dp.toPx())
                    val hitBottom = bottom + xLabelHeight.toPx()
                    if (position.y >= hitTop && position.y <= hitBottom) onSelect() else onBlank()
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(plotHeight)) {
            val top = FREQUENCY_PLOT_TOP_DP.dp.toPx()
            val bottom = plotHeight.toPx()
            val w = size.width
            val gridColor = DividerColor
            val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()), 0f)
            axis.ticks.forEach { tick ->
                val y = yForCount(tick, axis, top, bottom)
                if (y < bottom - 0.5f) {
                    drawLine(
                        color = gridColor.copy(alpha = 0.8f),
                        start = Offset(0f, y),
                        end = Offset(w, y),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = dash,
                    )
                }
            }
            drawLine(
                color = DividerColor,
                start = Offset(0f, bottom),
                end = Offset(w, bottom),
                strokeWidth = 1.dp.toPx(),
            )
            if (bucket.count > 0) {
                val barWidth = (w * 0.52f).coerceIn(10.dp.toPx(), 24.dp.toPx())
                val left = (w - barWidth) / 2f
                val ratio = if (axis.max > 0.0) (bucket.count / axis.max).toFloat() else 0f
                val barHeight = (ratio * (bottom - top)).coerceAtLeast(3.dp.toPx())
                val barTop = bottom - barHeight
                drawRoundRect(
                    color = if (selected) PrimaryDark else Primary,
                    topLeft = Offset(left, barTop),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                )
                if (showCount) {
                    val paint = textPaint(
                        sizePx = 10.sp.toPx(),
                        color = if (selected) PrimaryDark else SecondaryText,
                        bold = selected,
                        align = Paint.Align.CENTER,
                    )
                    drawContext.canvas.nativeCanvas.drawText(
                        bucket.count.toString(),
                        w / 2f,
                        barTop - 4.dp.toPx(),
                        paint,
                    )
                }
            }
        }
        Box(
            modifier = Modifier.fillMaxWidth().height(xLabelHeight),
            contentAlignment = Alignment.Center,
        ) {
            if (showXLabel) {
                Text(
                    text = bucket.label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (selected) PrimaryDark else SecondaryText,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Visible,
                    modifier = Modifier.wrapContentWidth(unbounded = true),
                )
            }
        }
    }
}

@Composable
private fun BucketDetail(bucket: FrequencyBucket) {
    val dateText = if (bucket.start == bucket.end) {
        TimeUtils.formatDate(bucket.start)
    } else {
        "${TimeUtils.formatDate(bucket.start)} 至 ${TimeUtils.formatDate(bucket.end)}"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(PrimarySoft.copy(alpha = 0.7f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(Primary))
        Spacer(Modifier.width(6.dp))
        Text(
            text = "$dateText · ${bucket.count} 条记录",
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 17.sp),
            color = PrimaryDark,
        )
    }
}

// ===========================================================================
// Option distribution (horizontal bars)
// ===========================================================================

@Composable
internal fun DistributionCard(
    chart: DistributionChart,
    canViewAll: Boolean,
    onViewAll: () -> Unit,
    onGoRecord: () -> Unit,
) {
    var expandedId by remember(chart) { mutableStateOf<String?>(null) }

    TrendCard {
        ChartCardHeader(
            title = chart.title,
            subtitle = chart.subtitle,
            chip = KeyTypes.label(chart.keyType).takeIf { chart.keyType.isNotBlank() },
        )
        when {
            chart.totalRecordCount == 0 -> {
                ChartEmptyState(
                    icon = Icons.Filled.PieChart,
                    message = "该时间范围内还没有记录",
                    canViewAll = canViewAll,
                    onViewAll = onViewAll,
                    onGoRecord = onGoRecord,
                )
            }

            !chart.hasData -> {
                ChartEmptyState(
                    icon = Icons.Filled.PieChart,
                    message = "所选范围内暂无选项数据",
                    canViewAll = canViewAll,
                    onViewAll = onViewAll,
                    onGoRecord = null,
                )
            }

            else -> {
                Spacer(Modifier.height(10.dp))
                DistributionBars(
                    chart = chart,
                    expandedId = expandedId,
                    onToggle = { id -> expandedId = if (expandedId == id) null else id },
                )
                Spacer(Modifier.height(8.dp))
                TrendNote(
                    when {
                        chart.isDrug -> "按药品行统计，一次服药含多种药时各计 1 次；合计 ${chart.totalCount} 次。"
                        chart.isExtension -> "按条目行统计，一行计 1 次（含仅本次值）；合计 ${chart.totalCount} 次。"
                        chart.keyType == KeyTypes.MULTI_SELECT ->
                            "多选按每个选中名称各计 1 次（同名合并，含仅本次值）；合计 ${chart.totalCount} 次。"
                        else -> "每个选项每被一条记录选中计 1 次（含仅本次值）；合计 ${chart.totalCount} 次。"
                    }
                )
            }
        }
    }
}

@Composable
private fun DistributionBars(
    chart: DistributionChart,
    expandedId: String?,
    onToggle: (String) -> Unit,
) {
    val maxCount = (chart.entries.maxOfOrNull { it.count } ?: 1).coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        chart.entries.forEach { entry ->
            val expanded = expandedId == entry.id
            val fraction = (entry.count.toFloat() / maxCount.toFloat()).coerceIn(0.05f, 1f)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (expanded) PrimarySoft.copy(alpha = 0.6f) else Color.Transparent)
                    .clickable(onClickLabel = if (expanded) "收起完整名称" else "查看完整名称") { onToggle(entry.id) }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.width(84.dp)) {
                        Text(
                            text = entry.label,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                            color = MainText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (entry.disabled) {
                            Text(
                                text = "（已停用）",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 14.sp),
                                color = SecondaryText,
                                maxLines = 1,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f).height(10.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .clip(RoundedCornerShape(50))
                                .background(PrimarySoft.copy(alpha = 0.85f)),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(10.dp)
                                .clip(RoundedCornerShape(50))
                                .background(if (entry.disabled) Primary.copy(alpha = 0.55f) else Primary),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${entry.count} 次",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                        color = MainText,
                        maxLines = 1,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(56.dp),
                    )
                }
                if (expanded) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (entry.disabled) "${entry.label}（已停用）" else entry.label,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                        color = SecondaryText,
                        modifier = Modifier.padding(start = 2.dp, end = 2.dp),
                    )
                }
            }
        }
    }
}
