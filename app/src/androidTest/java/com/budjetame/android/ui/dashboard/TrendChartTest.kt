package com.budjetame.android.ui.dashboard

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.budjetame.android.data.api.BudgetDto
import com.budjetame.android.data.api.DashboardSummaryDto
import com.budjetame.android.data.api.IntervalUnit
import com.budjetame.android.data.api.MonthBucketDto
import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.RecurringOccurrenceDto
import com.budjetame.android.data.api.TrendDto
import com.budjetame.android.data.api.TrendKind
import com.budjetame.android.data.dashboard.DashboardGateway
import com.budjetame.android.data.recurringcost.RecurringCostDraft
import com.budjetame.android.data.recurringcost.RecurringCostGateway
import com.budjetame.android.data.recurringincome.RecurringIncomeDraft
import com.budjetame.android.data.recurringincome.RecurringIncomeGateway
import com.budjetame.android.util.Dates
import java.time.YearMonth
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The trend chart's press-and-hold value chip (ticket #42) through the real
 * DashboardScreen: a press on a column holds the amount chip above that
 * bar and the release hides it again — amount only, no readout line, zero
 * months included, and a full-height bar's chip is clamped inside the
 * chart's top edge. The chart's geometry constants are mirrored here (they
 * live privately in DashboardScreen.kt); all press positions derive from
 * the canvas' measured size, so the presses land on the bars at any screen
 * width.
 */
@RunWith(AndroidJUnit4::class)
class TrendChartTest {

    @get:Rule
    val composeRule = createComposeRule()

    // The chart geometry mirrored from DashboardScreen.kt, in dp.
    private val chartLeftPad = 30f
    private val chartBarWidth = 22f
    private val chartBarGap = 12f
    private val chartTopPad = 20f
    private val chartPlotHeight = 114f // ChartHeight − ChartTopPad − BarLabelHeight
    private val chartHeight = 150f

    /** One amount per month of the default trend range (now − 5 … now):
     * index 1 and 4 are zero months, index 2 is the tallest bar. */
    private val amounts = listOf("42.50", "0.00", "120.00", "3.00", "0.00", "7.25")

    /** The Savings view's Monthly Savings for the same six months (web
     * issue #135): index 0 is the largest month under Budget, index 1 the
     * largest over it, index 2 a month of exactly €0. */
    private val savingsAmounts = listOf("150.00", "-100.00", "0.00", "20.00", "-5.00", "60.00")

    private lateinit var dashboard: TrendFixtureGateway

    private fun launchDashboard(savings: List<String> = savingsAmounts) {
        dashboard = TrendFixtureGateway(amounts, savings)
        composeRule.setContent {
            DashboardScreen(
                dashboard = dashboard,
                recurringCosts = dashboard,
                recurringIncomes = dashboard,
            )
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("NET WORTH").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun chartNode() = composeRule.onNodeWithTag("trend-chart")

    /** The fixture's trend months (the range the ViewModel requested). */
    private fun fixtureMonths(): List<YearMonth> {
        val from = YearMonth.parse(dashboard.fetchedFrom!!)
        val to = YearMonth.parse(dashboard.fetchedTo!!)
        return generateSequence(from) { it.plusMonths(1) }
            .takeWhile { !it.isAfter(to) }
            .toList()
    }

    /** Scrolls the dashboard list until the whole chart is on screen. */
    private fun bringTrendChartIntoView() {
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("trend-chart").fetchSemanticsNodes().isNotEmpty()
        }
        repeat(12) {
            if (composeRule.onAllNodesWithTag("trend-chart").fetchSemanticsNodes().isEmpty()) {
                return@repeat
            }
            val bounds = chartNode().fetchSemanticsNode().boundsInRoot
            val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
            if (bounds.top >= root.top && bounds.bottom <= root.bottom) return
            composeRule.onRoot().performTouchInput { swipeUp() }
        }
        chartNode().assertIsDisplayed()
    }

    /** The canvas' pixel density, from its fixed 150 dp height. */
    private fun chartDensity(): Float =
        chartNode().fetchSemanticsNode().size.height / chartHeight

    private fun px(dp: Float): Float = dp * chartDensity()

    /** The center of column [index], from the canvas' measured width and
     * the same stretch rule TrendChartGeometry applies. */
    private fun columnCenterX(index: Int): Float {
        val node = chartNode().fetchSemanticsNode()
        val density = node.size.height / chartHeight
        val contentWidth = node.size.width.toFloat()
        val leftPad = chartLeftPad * density
        val barWidth = chartBarWidth * density
        val fixedWidth = leftPad + amounts.size * (barWidth + chartBarGap * density)
        val gap = if (contentWidth <= fixedWidth) chartBarGap * density
        else (contentWidth - leftPad - amounts.size * barWidth) / (amounts.size + 1)
        return leftPad + gap + index * (barWidth + gap) + barWidth / 2f
    }

    /** Puts the finger down in the middle of column [index]'s plot area. */
    private fun pressColumn(index: Int) {
        chartNode().performTouchInput {
            down(Offset(columnCenterX(index), px(chartTopPad + chartPlotHeight / 2f)))
        }
    }

    private fun release() {
        chartNode().performTouchInput { up() }
    }

    @Test
    fun pressing_a_column_holds_its_amount_chip_and_releasing_hides_it() {
        launchDashboard()
        bringTrendChartIntoView()

        pressColumn(0)
        composeRule.onNodeWithTag("trend-value-chip").assertIsDisplayed()
        composeRule.onNodeWithText("€42.50").assertIsDisplayed()
        // Amount only: the old "Month · €amount" readout line never shows.
        val oldReadout = "${Dates.monthLabel(fixtureMonths()[0].toString())} · €42.50"
        composeRule.onAllNodesWithText(oldReadout).assertCountEquals(0)
        // The chip floats over the bar's column, well below the chart's
        // top edge (only a near-full-height bar clamps up there).
        val chipTop = composeRule.onNodeWithText("€42.50").fetchSemanticsNode()
            .boundsInRoot.top - chartNode().fetchSemanticsNode().boundsInRoot.top
        assertTrue("chip should float above the bar, got top=$chipTop", chipTop > px(chartTopPad))

        release()
        composeRule.onNodeWithTag("trend-value-chip").assertDoesNotExist()
        composeRule.onNodeWithText("€42.50").assertDoesNotExist()
        // No readout line persists after the release either.
        composeRule.onAllNodesWithText(oldReadout).assertCountEquals(0)
    }

    @Test
    fun a_zero_month_stub_shows_its_0_00_chip_the_same_way() {
        launchDashboard()
        bringTrendChartIntoView()

        pressColumn(1)
        composeRule.onNodeWithText("€0.00").assertIsDisplayed()

        release()
        composeRule.onNodeWithText("€0.00").assertDoesNotExist()
    }

    @Test
    fun a_full_height_bars_chip_is_clamped_inside_the_charts_top_edge() {
        launchDashboard()
        bringTrendChartIntoView()

        pressColumn(2)
        composeRule.onNodeWithText("€120.00").assertIsDisplayed()
        // The tallest bar's top sits at the plot's top edge, so its chip
        // would start above the chart: it clamps flush inside the chart's
        // top edge — the chip's own 2 dp vertical padding included — and
        // never clips above it.
        val chipTop = composeRule.onNodeWithText("€120.00").fetchSemanticsNode()
            .boundsInRoot.top - chartNode().fetchSemanticsNode().boundsInRoot.top
        assertTrue("chip should be clamped at the chart's top, got top=$chipTop", chipTop >= 0f)
        assertTrue("chip should start at the chart's top edge, got top=$chipTop", chipTop <= px(4f))

        release()
        composeRule.onNodeWithText("€120.00").assertDoesNotExist()
    }

    /** Switches the trend card to its Savings view and waits for the
     * signed chart. */
    private fun showSavings() {
        bringTrendChartIntoView()
        composeRule.onNodeWithText("Savings").performClick()
        composeRule.waitUntil(5_000) { dashboard.fetchedKind == TrendKind.SAVINGS }
        composeRule.waitForIdle()
        bringTrendChartIntoView()
    }

    @Test
    fun the_savings_view_shows_signed_chips() {
        launchDashboard()
        showSavings()
        composeRule.onNodeWithText("Savings Trend", substring = true).assertExists()

        // A month under its Budget reads with a plus sign…
        pressColumn(0)
        composeRule.onNodeWithText("+€150.00").assertIsDisplayed()
        release()
        composeRule.onNodeWithText("+€150.00").assertDoesNotExist()

        // …and a month of exactly €0 with none.
        pressColumn(2)
        composeRule.onNodeWithText("€0.00").assertIsDisplayed()
        release()
    }

    @Test
    fun a_bar_below_the_zero_line_keeps_its_chip_inside_the_chart() {
        launchDashboard()
        showSavings()

        pressColumn(1)
        composeRule.onNodeWithText("-€100.00").assertIsDisplayed()
        // The bar hangs below the zero line (150 of the scale's 250 down
        // the plot), so its chip floats above that line: inside the plot,
        // clear of the month labels under it.
        val chart = chartNode().fetchSemanticsNode().boundsInRoot
        val chip = composeRule.onNodeWithTag("trend-value-chip").fetchSemanticsNode().boundsInRoot
        val zeroLine = px(chartTopPad + chartPlotHeight * 150f / 250f)
        assertTrue("chip should start inside the chart, got top=${chip.top - chart.top}", chip.top >= chart.top)
        assertTrue(
            "chip should sit above the zero line, got bottom=${chip.bottom - chart.top}",
            chip.bottom - chart.top <= zeroLine,
        )

        release()
        composeRule.onNodeWithTag("trend-value-chip").assertDoesNotExist()
    }

    @Test
    fun the_savings_empty_state_shows_only_when_every_month_is_zero() {
        launchDashboard(savings = List(6) { "0.00" })
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("trend-chart").fetchSemanticsNodes().isNotEmpty()
        }
        bringTrendChartIntoView()
        composeRule.onNodeWithText("Savings").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("No budget activity between", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("trend-chart").assertDoesNotExist()
    }

    @Test
    fun pressing_outside_the_columns_shows_no_chip() {
        launchDashboard()
        bringTrendChartIntoView()

        // The Y axis pad left of the first column belongs to no bar.
        chartNode().performTouchInput {
            down(Offset(px(chartLeftPad / 2f), px(chartTopPad + chartPlotHeight / 2f)))
        }
        composeRule.onNodeWithTag("trend-value-chip").assertDoesNotExist()
        release()
    }
}

/** The in-memory dashboard for the chart tests: a loaded summary and
 * budget (no €0.00 texts elsewhere on screen, so the zero stub's chip is
 * unambiguous) and a trend whose six default-range months carry the test's
 * amounts in range order — the Savings view its own signed ones. It also serves the two Recurring lists the
 * Budget card's hide rule reads — one definition on the costs side keeps
 * the card visible (its own rules are not under test here). */
private class TrendFixtureGateway(
    private val amounts: List<String>,
    private val savingsAmounts: List<String>,
) : DashboardGateway, RecurringCostGateway, RecurringIncomeGateway {
    @Volatile var fetchedKind: TrendKind? = null
    var fetchedFrom: String? = null
    var fetchedTo: String? = null

    override suspend fun fetchSummary(month: String): DashboardSummaryDto =
        DashboardSummaryDto(
            net_worth = "800.00",
            month = month,
            income = "0.00",
            expenses = "0.00",
            expenses_by_category = emptyList(),
            incomes_by_category = emptyList(),
        )

    override suspend fun fetchTrend(kind: TrendKind, fromMonth: String, toMonth: String): TrendDto {
        fetchedKind = kind
        fetchedFrom = fromMonth
        fetchedTo = toMonth
        val amounts = if (kind == TrendKind.SAVINGS) savingsAmounts else amounts
        val months = generateSequence(YearMonth.parse(fromMonth)) { it.plusMonths(1) }
            .takeWhile { !it.isAfter(YearMonth.parse(toMonth)) }
            .mapIndexed { index, month ->
                MonthBucketDto(month = month.toString(), amount = amounts.getOrElse(index) { "0.00" })
            }
            .toList()
        return TrendDto(from_month = fromMonth, to_month = toMonth, months = months)
    }

    override suspend fun fetchBudget(month: String?): BudgetDto =
        BudgetDto(
            month = Dates.currentMonthInRome().toString(),
            monthly_spendable = "61.50",
            recurring_incomes_total = "61.50",
            recurring_costs_total = "0.00",
            daily_allowance = "2.05",
            spendable_today = "12.30",
            remaining_monthly_spendable = "49.20",
        )

    /** One definition is enough for the hide rule: only the lists'
     * emptiness matters. */
    override suspend fun fetchRecurringCosts(includeFrozen: Boolean): List<RecurringCostDto> =
        listOf(costDefinition)
    override suspend fun fetchRecurringIncomes(includeFrozen: Boolean): List<RecurringIncomeDto> =
        emptyList()
    override suspend fun createRecurringCost(draft: RecurringCostDraft): RecurringCostDto =
        error("unused")
    override suspend fun updateRecurringCost(id: Int, draft: RecurringCostDraft): RecurringCostDto =
        error("unused")
    override suspend fun freezeRecurringCost(id: Int): RecurringCostDto = error("unused")
    override suspend fun unfreezeRecurringCost(id: Int): RecurringCostDto = error("unused")
    override suspend fun deleteRecurringCost(id: Int): RecurringCostDto = error("unused")
    override suspend fun undoRecurringCostDelete(row: RecurringCostDto): RecurringCostDto = error("unused")
    override suspend fun fetchOccurrences(id: Int): List<RecurringOccurrenceDto> = error("unused")
    override suspend fun fetchNextUnpaidOccurrences(
        id: Int,
        count: Int,
        freedLinkIds: List<Int>,
    ): List<String> = error("unused")
    override suspend fun setOccurrenceSkipped(
        id: Int,
        occurrenceDate: String,
        skipped: Boolean,
    ): List<RecurringOccurrenceDto> = error("unused")
    override suspend fun createRecurringIncome(draft: RecurringIncomeDraft): RecurringIncomeDto =
        error("unused")
    override suspend fun updateRecurringIncome(id: Int, draft: RecurringIncomeDraft): RecurringIncomeDto =
        error("unused")
    override suspend fun freezeRecurringIncome(id: Int): RecurringIncomeDto = error("unused")
    override suspend fun unfreezeRecurringIncome(id: Int): RecurringIncomeDto = error("unused")
    override suspend fun deleteRecurringIncome(id: Int): RecurringIncomeDto = error("unused")
    override suspend fun undoRecurringIncomeDelete(row: RecurringIncomeDto): RecurringIncomeDto = error("unused")

    private val costDefinition = RecurringCostDto(
        id = 1,
        name = "Rent",
        amount = "800.00",
        interval_value = 1,
        interval_unit = IntervalUnit.MONTHS,
        start_date = "2026-08-01",
        next_due_date = "2026-09-01",
        next_unpaid_occurrence_date = "2026-09-01",
        backlog_count = 0,
        created_at = "2026-08-01T10:00:00Z",
    )
}
