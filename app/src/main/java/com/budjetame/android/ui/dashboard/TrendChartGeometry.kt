package com.budjetame.android.ui.dashboard

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * The monthly trend plot's geometry in pixels — one shared description of
 * where bars, gridlines and columns sit, so drawing, month labels, and the
 * tap/press hit tests can never drift apart (the press-tooltip ticket #42
 * and the full-width ticket #40 land on the same geometry).
 *
 * The rule (ticket #40): the plot always fills the card's inner width —
 * the content width is max(fixed geometry, available card width). While
 * the fixed geometry ([fixedWidth]) fits, the bars keep the original
 * layout exactly: a [barGap] leading slot, then the bars with [barGap]
 * between them, the last bar flush with the plot's end. Once the canvas is
 * wider, the leftover width splits evenly across [count] + 1 slots —
 * leading, between the bars, and trailing all equal — so the bars spread
 * evenly across the full plot with their widths unchanged, the gaps grown
 * symmetrically, and the gridlines spanning the whole content width.
 */
internal class TrendChartGeometry(
    /** Number of bars (months). */
    val count: Int,
    /** Bar width, px. */
    val barWidth: Float,
    /** The fixed layout's gap between bars, px. */
    val barGap: Float,
    /** The left pad, px, reserved for the Y axis' € labels. */
    val leftPad: Float,
    /** The content (canvas) width, px, the plot must fill. */
    val contentWidth: Float,
) {
    init {
        require(count >= 1) { "a trend chart needs at least one bar" }
        require(barWidth > 0f) { "barWidth must be positive" }
        require(barGap >= 0f) { "barGap must be non-negative" }
        require(leftPad >= 0f) { "leftPad must be non-negative" }
        require(contentWidth >= 0f) { "contentWidth must be non-negative" }
    }

    /** The fixed geometry's content width: the left pad plus one full
     * bar+gap slot per bar. */
    val fixedWidth: Float get() = leftPad + count * (barWidth + barGap)

    /** True when the canvas is wider than the fixed geometry, so the slots
     * grow and the bars spread to fill it. */
    val stretched: Boolean get() = contentWidth > fixedWidth

    /** The slot between two bar starts minus the bar width: [barGap] while
     * the fixed geometry fits; once stretched, the whole leftover
     * (contentWidth − leftPad − count·barWidth) splits evenly across the
     * count + 1 slots, so the leading and trailing insets equal the gaps
     * between the bars. */
    val gap: Float
        get() = if (contentWidth <= fixedWidth) barGap
        else (contentWidth - leftPad - count * barWidth) / (count + 1)

    /** One column's pitch: the bar width plus the following slot. */
    val barStep: Float get() = barWidth + gap

    /** The left edge of bar [index]. */
    fun barLeft(index: Int): Float = leftPad + gap + index * barStep

    /** The horizontal center of bar [index]. */
    fun barCenter(index: Int): Float = barLeft(index) + barWidth / 2f

    /**
     * The bar whose column contains the x offset — a tap/press target is
     * the whole column (from the bar's left edge to the next bar's left
     * edge, the last one to the content width), like the web app's
     * transparent column rects. Null outside every column: the axis/label
     * pad and the leading slot before the first bar.
     */
    fun columnIndexAt(x: Float): Int? {
        if (x < barLeft(0)) return null
        val index = ((x - barLeft(0)) / barStep).toInt()
        return if (index in 0 until count) index else null
    }
}

/** One bar's vertical extent, px: its top edge and its height. */
internal data class TrendBar(val top: Float, val height: Float)

/**
 * The plot's vertical scale in pixels (web issue #135). The Expenses and
 * Incomes views only ever draw upwards from a baseline at the plot's
 * bottom; the Savings view's Monthly Savings are signed, so its bars rise
 * above a zero line and hang below it. One rule serves all three: the
 * scale runs from the smallest value (or 0) to the largest (or 0), and the
 * zero line sits where that puts it — at the bottom while nothing is
 * negative, at the top when nothing is positive, never forced to the
 * middle, so a range of months well under their Budget and one barely
 * over it does not waste half the plot on that one.
 */
internal class TrendChartScale(
    /** The bars' values, euros; negative only in the Savings view. */
    values: List<Float>,
    /** The plot's top edge, px. */
    private val plotTop: Float,
    /** The plot's height, px. */
    private val plotHeight: Float,
    /** The least height of a non-zero bar, px, so a few cents still show. */
    private val minBarHeight: Float = 0f,
) {
    private val top: Float
    private val bottom: Float

    init {
        val highest = maxOf(values.maxOrNull() ?: 0f, 0f)
        val lowest = minOf(values.minOrNull() ?: 0f, 0f)
        // Never scale to less than one euro on a one-sided range, so an
        // all-zero range still has a plot and cents do not fill the chart.
        top = if (lowest == 0f) maxOf(highest, 1f) else highest
        bottom = if (lowest != 0f && highest == 0f) minOf(lowest, -1f) else lowest
    }

    /** The y of [value], px. */
    fun y(value: Float): Float = plotTop + (top - value) / (top - bottom) * plotHeight

    /** The y of the zero line, px — the bars' baseline. */
    val zeroY: Float get() = y(0f)

    /** The values the gridlines sit at, lowest first: 0 and every step of
     * a quarter of the scale's larger side that falls inside the scale. */
    val ticks: List<Float> = run {
        val step = maxOf(top, -bottom) / 4f
        val first = ceil(bottom / step).toInt()
        val last = floor(top / step).toInt()
        (first..last).map { k -> if (k == 0) 0f else k * step }
    }

    /** The bar for [value]: from the zero line up to the value when
     * positive, from the zero line down to it when negative. A zero value
     * has no bar (height 0); any other is at least [minBarHeight] high,
     * growing away from the zero line. */
    fun bar(value: Float): TrendBar {
        if (value == 0f) return TrendBar(top = zeroY, height = 0f)
        val height = maxOf(abs(y(value) - zeroY), minBarHeight)
        return TrendBar(top = if (value > 0f) zeroY - height else zeroY, height = height)
    }
}

/**
 * The pressed bar's value chip top edge (ticket #42): the chip floats
 * [chipGapPx] above the bar's top — and never above the chart's top edge,
 * so a near-full-height bar's chip stays inside the chart. A Savings bar
 * hanging below the zero line has its top on that line, so its chip floats
 * above the zero line: inside the chart, clear of the month labels. In
 * content pixels, whose y = 0 is the chart's top edge.
 */
internal fun chipTopForBar(topOfBarPx: Float, chipHeightPx: Float, chipGapPx: Float): Float =
    (topOfBarPx - chipGapPx - chipHeightPx).coerceAtLeast(0f)

/**
 * The pressed bar's value chip left edge (ticket #42): centered on the
 * bar and kept inside the chart's sides — a chip wider than the first
 * bar's inset never starts left of the chart, and over the last
 * fixed-layout bar (flush with the content's end) it never runs past the
 * content's right edge.
 */
internal fun chipLeftForBar(barCenterPx: Float, chipWidthPx: Float, contentWidthPx: Float): Float =
    (barCenterPx - chipWidthPx / 2f)
        .coerceIn(0f, (contentWidthPx - chipWidthPx).coerceAtLeast(0f))
