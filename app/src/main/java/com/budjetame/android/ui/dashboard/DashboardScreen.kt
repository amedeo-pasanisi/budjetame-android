package com.budjetame.android.ui.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextPainter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.budjetame.android.R
import com.budjetame.android.data.api.CategorySliceDto
import com.budjetame.android.data.api.MonthBucketDto
import com.budjetame.android.data.api.TrendKind
import com.budjetame.android.data.dashboard.DashboardGateway
import com.budjetame.android.data.recurringcost.RecurringCostGateway
import com.budjetame.android.data.recurringincome.RecurringIncomeGateway
import com.budjetame.android.ui.common.LedgerJump
import com.budjetame.android.ui.common.LoadErrorBody
import com.budjetame.android.ui.common.LocalDisplayLocale
import com.budjetame.android.ui.common.MessageBody
import com.budjetame.android.ui.common.localized
import com.budjetame.android.ui.common.resolve
import com.budjetame.android.util.Dates
import com.budjetame.android.util.Money
import java.math.BigDecimal
import java.time.YearMonth
import kotlin.math.PI
import kotlin.math.round
import kotlin.math.roundToInt

/** The neutral gray for the "Uncategorized" slice — the backend sends no
 * color for it, and the rendering choice stays in the frontend (the web
 * app's slate-400). */
private val UncategorizedColor = Color(0xFF94A3B8)

/** slate-200, the web app's neutral fill/stroke for the charts. */
private val Slate200 = Color(0xFFE2E8F0)

// The trend bar chart's geometry and colors, mirrored from the web app's
// TrendChart SVG (column widths, gaps, padding, and the indigo palette).
private val BarWidth = 22.dp
private val BarGap = 12.dp
private val ChartLeftPad = 30.dp
private val ChartTopPad = 20.dp
private val BarLabelHeight = 16.dp
private val ChartHeight = 150.dp

/** A non-zero bar is never thinner than this, so a few cents still show. */
private val MinBarHeight = 2.dp

/** The pressed bar's value chip floats this high above the bar's top. */
private val ChipGap = 4.dp

/** slate-400: the Savings view's solid zero line, darker than the dashed
 * slate-200 gridlines. */
private val ZeroLineColor = Color(0xFF94A3B8)

/** A bar's fill at rest, and while pressed — the pressed fill is its
 * chip's too. */
private data class BarFill(val rest: Color, val pressed: Color)

/** Expenses and Incomes keep the web app's indigo. */
private val PlainBarFill = BarFill(rest = Color(0xFF4F46E5), pressed = Color(0xFF4338CA)) // indigo-600/700

/** The Savings view colours by sign (web issue #135): green for a month
 * under its Budget, red for a month over it. */
private val UnderBudgetBarFill = BarFill(rest = Color(0xFF059669), pressed = Color(0xFF047857)) // emerald-600/700
private val OverBudgetBarFill = BarFill(rest = Color(0xFFE11D48), pressed = Color(0xFFBE123C)) // rose-600/700

/** A Savings month of exactly €0 is neither: it draws no bar, and its chip
 * is neutral (slate-700). */
private val EvenBarFill = BarFill(rest = Slate200, pressed = Color(0xFF334155))

private fun barFill(signed: Boolean, value: Float): BarFill = when {
    !signed -> PlainBarFill
    value == 0f -> EvenBarFill
    value < 0f -> OverBudgetBarFill
    else -> UnderBudgetBarFill
}

/** A gridline's € label: whole euros, the sign ahead of the symbol. */
private fun tickLabel(value: Float): String = when {
    value == 0f -> "0"
    value < 0f -> "-€${Math.round(-value)}"
    else -> "€${Math.round(value)}"
}

/**
 * The Dashboard (tickets #17, #18): Net Worth front and center, the
 * category pie card with its own reference-month picker and
 * Expenses/Incomes toggle (web parity — the donut card owns its month
 * selector), the Budget card — the current Europe/Rome month's frame from
 * GET /dashboard/budget, rendered raw — and the monthly trend chart with
 * its own Expenses/Incomes/Savings toggle over a user-picked From/To month
 * range (GET /dashboard/expense-trend, /dashboard/income-trend and
 * /dashboard/savings-trend). Every number
 * comes from the API — the client only renders; the charts' geometry and
 * the month labels are the frontend's job (spec decision #14).
 *
 * The rows under the pie are a Ledger jump (ADR-0011, ticket #74): tapping
 * one asks the shell ([onLedgerJump]) for the Transactions tab filtered to
 * that row's Category and the month the pie is showing.
 */
@Composable
fun DashboardScreen(
    dashboard: DashboardGateway,
    recurringCosts: RecurringCostGateway,
    recurringIncomes: RecurringIncomeGateway,
    onLedgerJump: (LedgerJump) -> Unit = {},
) {
    val viewModel: DashboardViewModel = viewModel {
        DashboardViewModel(dashboard, recurringCosts, recurringIncomes)
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Column(modifier = Modifier.fillMaxSize()) {
        DashboardHeader()

        val loadError = state.loadError
        when {
            state.summary == null && loadError != null -> LoadErrorBody(
                message = loadError.resolve(),
                onRetry = viewModel::retry,
                modifier = Modifier.weight(1f),
            )
            state.summary == null -> MessageBody(
                text = stringResource(R.string.common_loading),
                modifier = Modifier.weight(1f),
            )
            else -> DashboardContent(
                state = state,
                viewModel = viewModel,
                onLedgerJump = onLedgerJump,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DashboardHeader() {
    Text(
        text = stringResource(R.string.dashboard_title),
        style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun DashboardContent(
    state: DashboardViewModel.UiState,
    viewModel: DashboardViewModel,
    onLedgerJump: (LedgerJump) -> Unit,
    modifier: Modifier = Modifier,
) {
    val summary = state.summary ?: return
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Net Worth never waits on a month change: balances are current.
        item(key = "net-worth") { NetWorthCard(netWorth = summary.net_worth) }
        // The Budget is current-month-only: it ignores the pie card's month
        // selector below, exactly like the web app's card (web issue #66).
        // The card hides entirely when the account has no Recurring
        // definitions at all — an all-zero Budget can't tell "no
        // definitions" from a month that nets to zero. `hasDefinitions` is
        // null while unknown: nothing hides before both Recurring lists
        // have loaded and proved empty.
        if (state.hasDefinitions != false) {
            item(key = "budget") { BudgetCard(state = state, viewModel = viewModel) }
        }
        item(key = "pie") {
            PieCard(state = state, viewModel = viewModel, onLedgerJump = onLedgerJump)
        }
        item(key = "trend") { TrendCard(state = state, viewModel = viewModel) }
    }
}

/** The shared card chrome, mirroring the web app's white rounded cards —
 * no gray outline, the soft shadow alone separates the card from the page
 * (ticket #44). */
@Composable
private fun DashboardCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            content = content,
        )
    }
}

@Composable
private fun NetWorthCard(netWorth: String) {
    val locale = LocalDisplayLocale.current
    DashboardCard {
        Text(
            text = stringResource(R.string.dashboard_net_worth),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = Money.formatEuros(netWorth, locale),
            fontSize = 30.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = stringResource(R.string.dashboard_net_worth_description),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/**
 * The Budget card (web issues #65, #66): the selected Europe/Rome month's
 * frame — defaults to the current month, with its own month selector so
 * the user can browse previous and future months' Budget frames.
 * Spendable Today big, the frame line "€Y this month (€A income − €B costs)"
 * (Monthly Spendable, its recurring breakdown), "€X per day" (Daily
 * Allowance), a red "€X over today's budget" note when the bucket is
 * negative (the big number then shows 0: future accruals repay the debt),
 * and the Remaining Monthly Spendable line below it: "€X left this month",
 * muted. When the Remaining Monthly Spendable itself is negative the whole
 * frame is blown, so the month's bottom line replaces the bucket note: a
 * red "€X over this month's budget", never two over-notes at once (the
 * pure rules live in [budgetCardText]).). Everything is rendered from GET
 * /dashboard/budget raw; the client never computes the
 * frame, and a failed load never looks like an empty Budget (its own error
 * state). [DashboardContent] hides the card when the account has no
 * Recurring definitions at all (web issue #66).
 */
@Composable
private fun BudgetCard(
    state: DashboardViewModel.UiState,
    viewModel: DashboardViewModel,
) {
    val locale = LocalDisplayLocale.current
    DashboardCard {
        val budgetError = state.budgetError
        val budget = state.budget
        when {
            budgetError != null -> Text(
                text = budgetError.resolve(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )

            budget == null -> Text(
                text = stringResource(R.string.common_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            else -> {
                val text = budgetCardText(budget, locale)
                // Month selector at the top of the card.
                var monthPickerOpen by remember { mutableStateOf(false) }
                MonthField(
                    label = stringResource(R.string.dashboard_month),
                    month = state.budgetMonth,
                    onClick = { monthPickerOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (monthPickerOpen) {
                    MonthPickerDialog(
                        initial = state.budgetMonth,
                        onDismiss = { monthPickerOpen = false },
                        onSelect = { month ->
                            viewModel.onBudgetMonthChange(month)
                            monthPickerOpen = false
                        },
                    )
                }
                Text(
                    text = stringResource(R.string.dashboard_budget_spendable_today),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
                Text(
                    text = Money.formatEuros(text.spendableToday, locale),
                    fontSize = 30.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    text = text.frameLine.resolve(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    text = text.dailyLine.resolve(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val bucketNote = text.bucketNote
                if (bucketNote != null) {
                    Text(
                        text = bucketNote.resolve(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Text(
                    text = text.remainingLine.resolve(),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (text.remainingOver) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/** The pie's sides, and the trend card's views, each with its toggle
 * label: the trend adds Savings (web issue #135), which the pie cannot
 * show — Monthly Savings is a difference, with no Categories to slice. */
private val PieSideOptions = listOf(
    PieSide.EXPENSE to R.string.dashboard_kind_expenses,
    PieSide.INCOME to R.string.dashboard_kind_incomes,
)
private val TrendViewOptions = listOf(
    TrendKind.EXPENSE to R.string.dashboard_kind_expenses,
    TrendKind.INCOME to R.string.dashboard_kind_incomes,
    TrendKind.SAVINGS to R.string.dashboard_kind_savings,
)

/** The toggle shared by the pie and the trend cards — Expenses | Incomes
 * on the pie, plus Savings on the trend: a segmented control with the
 * active option highlighted — the web app's KindToggle. */
@Composable
private fun <K> KindToggle(
    options: List<Pair<K, Int>>,
    selected: K,
    onSelect: (K) -> Unit,
    modifier: Modifier = Modifier,
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier) {
        options.forEachIndexed { index, (option, label) ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                // Three options leave no room for the selected check
                // beside the label on a narrow phone: the highlight alone
                // marks the active one there.
                icon = {
                    if (options.size <= 2) SegmentedButtonDefaults.Icon(active = option == selected)
                },
                label = { Text(stringResource(label), maxLines = 1) },
            )
        }
    }
}

/**
 * The category pie card, self-contained (web parity, US27): it owns its
 * reference month — the title ("June 2026 · Expenses by Category"), the
 * Expenses/Incomes toggle, and a "Month" field opening the same
 * MonthPickerDialog the trend card's From/To fields use — with the donut
 * and legend below. Picking a month refetches the summary for it, driving
 * title, donut, and legend together; both pies arrive in one summary
 * response, so the toggle never refetches. The toggle and the month field
 * stay usable while the picked month's summary is in flight — only the
 * data area shows "Loading…" — and the card never titles itself with a
 * month whose data has not arrived: title, donut, and legend render only
 * once the held summary is the requested month's (US27, as before).
 *
 * The legend's rows are a Ledger jump (ADR-0011, ticket #74): the card
 * builds the request from the row, the side showing and the month — the
 * legend only renders once the held summary is that month's, so the month
 * the jump carries is always the one the figures belong to.
 */
@Composable
private fun PieCard(
    state: DashboardViewModel.UiState,
    viewModel: DashboardViewModel,
    onLedgerJump: (LedgerJump) -> Unit,
) {
    val locale = LocalDisplayLocale.current
    DashboardCard {
        // The title carries the month, so it only renders once that month's
        // summary has arrived — never the requested month over stale data.
        if (state.monthInSync) {
            val title = if (state.pieSide == PieSide.EXPENSE) {
                R.string.dashboard_pie_title_expenses
            } else {
                R.string.dashboard_pie_title_incomes
            }
            Text(
                text = stringResource(title, Dates.monthLabel(state.requestedMonth.toString(), locale)).uppercase(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        KindToggle(
            options = PieSideOptions,
            selected = state.pieSide,
            onSelect = viewModel::onPieSideChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
        )
        var monthPickerOpen by remember { mutableStateOf(false) }
        MonthField(
            label = stringResource(R.string.dashboard_month),
            month = state.requestedMonth,
            onClick = { monthPickerOpen = true },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
        )
        // The data area. While the picked month's summary is in flight, the
        // held slices are still the previous month's — show "Loading…"
        // instead of old data under the new month (US27); the toggle and
        // the month field above stay usable throughout.
        when {
            !state.monthInSync -> Text(
                text = stringResource(R.string.common_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )

            state.pieSlices.isEmpty() -> {
                val empty = if (state.pieSide == PieSide.EXPENSE) {
                    R.string.dashboard_pie_no_expenses
                } else {
                    R.string.dashboard_pie_no_incomes
                }
                Text(
                    text = stringResource(empty, Dates.monthLabel(state.requestedMonth.toString(), locale)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }

            else -> {
                DonutChart(
                    slices = state.pieSlices,
                    centerLabel = Money.formatEuros(state.pieTotal, locale),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                )
                PieLegend(
                    slices = state.pieSlices,
                    month = state.requestedMonth,
                    onRowJump = { slice ->
                        onLedgerJump(pieRowLedgerJump(slice, state.pieSide, state.requestedMonth))
                    },
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        if (monthPickerOpen) {
            MonthPickerDialog(
                initial = state.requestedMonth,
                onDismiss = { monthPickerOpen = false },
                onSelect = { month ->
                    viewModel.onPieMonthChange(month)
                    monthPickerOpen = false
                },
            )
        }
    }
}

/** A dependency-free donut (Compose Canvas): one stroke segment per slice,
 * laid out clockwise from 12 o'clock, like the web app's SVG. */
@Composable
private fun DonutChart(
    slices: List<CategorySliceDto>,
    centerLabel: String,
    modifier: Modifier = Modifier,
) {
    val backgroundRing = Slate200
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(176.dp)) {
            val strokeWidth = size.minDimension * 0.18f
            val radius = (size.minDimension - strokeWidth) / 2f
            val center = Offset(size.width / 2f, size.height / 2f)
            val circumference = 2f * PI.toFloat() * radius
            val total = slices.sumOf { BigDecimal(it.amount) }.toFloat()
            drawCircle(
                color = backgroundRing,
                radius = radius,
                center = center,
                style = Stroke(width = strokeWidth),
            )
            if (total > 0f) {
                var cumulative = 0f
                slices.forEach { slice ->
                    val length = BigDecimal(slice.amount).toFloat() / total * circumference
                    val startAngle = -90f + cumulative / circumference * 360f
                    val sweepAngle = length / circumference * 360f
                    drawArc(
                        color = sliceColor(slice),
                        startAngle = startAngle,
                        sweepAngle = sweepAngle,
                        useCenter = false,
                        topLeft = Offset(center.x - radius, center.y - radius),
                        size = Size(radius * 2f, radius * 2f),
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
                    )
                    cumulative += length
                }
            }
        }
        Text(
            text = centerLabel,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * The legend: color dot, icon + name, and "€amount · share%" — the share is
 * the slice's part of the slices' own sum, exactly like the web app.
 *
 * Each row is a Ledger jump (ADR-0011, ticket #74): the whole row is the
 * tap target — the slices above are not tappable — and hands its slice to
 * [onRowJump]; what the jump asks of the ledger is the card's business.
 * To TalkBack a row is one button named "Food, €420.00 · 35%: show the
 * transactions of December 2026"; the [month] is here only for that name.
 */
@Composable
private fun PieLegend(
    slices: List<CategorySliceDto>,
    month: YearMonth,
    onRowJump: (CategorySliceDto) -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = LocalDisplayLocale.current
    val total = slices.sumOf { BigDecimal(it.amount) }.toDouble()
    val monthName = Dates.monthLabel(month.toString(), locale)
    Column(modifier = modifier) {
        slices.forEach { slice ->
            val share =
                if (total > 0) round(BigDecimal(slice.amount).toDouble() / total * 100).toInt() else 0
            // The backend names the Uncategorized slice in English in
            // every locale; the row takes the word from the resources
            // instead — the ledger filter's own (web issue #136), so the
            // row and the chip it jumps to read alike.
            val name = if (slice.category_id == null) {
                stringResource(R.string.transactions_filter_uncategorized)
            } else {
                slice.name
            }
            val figure = "${Money.formatEuros(slice.amount, locale)} · $share%"
            val rowLabel = stringResource(R.string.dashboard_pie_row_label, name, figure, monthName)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                // The row is the button: its texts are folded into the one
                // name, so TalkBack reads it once and offers the click.
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = { onRowJump(slice) })
                    .clearAndSetSemantics { contentDescription = rowLabel }
                    .heightIn(min = 40.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(color = sliceColor(slice), shape = CircleShape),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = listOfNotNull(slice.icon, name).joinToString(" "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = figure,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** A slice's color; a malformed stored color falls back to the neutral gray. */
private fun sliceColor(slice: CategorySliceDto): Color {
    val hex = slice.color ?: return UncategorizedColor
    return try {
        Color(android.graphics.Color.parseColor(hex))
    } catch (_: IllegalArgumentException) {
        UncategorizedColor
    }
}

/**
 * The monthly trend card (T12, US28): the view toggle — Expenses, Incomes
 * or Savings (web issue #135: each month's Monthly Savings, signed) — the
 * From/To month range pickers (the web app's two month inputs), and the
 * bar chart — X months, Y totals, bucketed server-side in Europe/Rome.
 * While a new view/range's data is in flight, the loaded trend is still
 * the old one's: the title reads from the requested view and range but the
 * chart only renders when the loaded trend matches them.
 */
@Composable
private fun TrendCard(
    state: DashboardViewModel.UiState,
    viewModel: DashboardViewModel,
) {
    val locale = LocalDisplayLocale.current
    DashboardCard {
        val title = when (state.trendKind) {
            TrendKind.EXPENSE -> R.string.dashboard_trend_title_expenses
            TrendKind.INCOME -> R.string.dashboard_trend_title_incomes
            TrendKind.SAVINGS -> R.string.dashboard_trend_title_savings
        }
        Text(
            // Only the closing month is uppercased, exactly as before.
            text = stringResource(
                title,
                Dates.monthLabel(state.trendFrom.toString(), locale),
                Dates.monthLabel(state.trendTo.toString(), locale).uppercase(),
            ),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        KindToggle(
            options = TrendViewOptions,
            selected = state.trendKind,
            onSelect = viewModel::onTrendKindChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
        )
        TrendRangePickers(
            state = state,
            onFromChange = viewModel::onTrendFromChange,
            onToChange = viewModel::onTrendToChange,
            modifier = Modifier.padding(top = 12.dp),
        )
        // A failed load must never look like an empty trend: the error is
        // its own state, cleared before every refetch and re-set on failure.
        val trendError = state.trendError
        if (trendError != null) {
            Text(
                text = trendError.resolve(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        when {
            !state.trendInSync -> Text(
                text = stringResource(R.string.common_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )

            else -> {
                val months = state.trend?.data?.months.orEmpty()
                val empty = when (state.trendKind) {
                    TrendKind.EXPENSE -> R.string.dashboard_trend_no_expenses
                    TrendKind.INCOME -> R.string.dashboard_trend_no_incomes
                    TrendKind.SAVINGS -> R.string.dashboard_trend_no_savings
                }
                if (months.all { BigDecimal(it.amount).compareTo(BigDecimal.ZERO) == 0 }) {
                    Text(
                        text = stringResource(
                            empty,
                            Dates.monthLabel(state.trendFrom.toString(), locale),
                            Dates.monthLabel(state.trendTo.toString(), locale),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                } else {
                    TrendChart(
                        months = months,
                        signed = state.trendKind == TrendKind.SAVINGS,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                }
            }
        }
    }
}

/** Which range end a picker dialog edits. */
private enum class PickerTarget { FROM, TO }

/** The From/To range pickers, mirroring the web app's two month inputs.
 * The swap rule (From after To, or To before From) lives in the ViewModel. */
@Composable
private fun TrendRangePickers(
    state: DashboardViewModel.UiState,
    onFromChange: (YearMonth) -> Unit,
    onToChange: (YearMonth) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pickerTarget by remember { mutableStateOf<PickerTarget?>(null) }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MonthField(
            label = stringResource(R.string.dashboard_trend_from),
            month = state.trendFrom,
            onClick = { pickerTarget = PickerTarget.FROM },
            modifier = Modifier.weight(1f),
        )
        MonthField(
            label = stringResource(R.string.dashboard_trend_to),
            month = state.trendTo,
            onClick = { pickerTarget = PickerTarget.TO },
            modifier = Modifier.weight(1f),
        )
    }
    pickerTarget?.let { target ->
        MonthPickerDialog(
            initial = if (target == PickerTarget.FROM) state.trendFrom else state.trendTo,
            onDismiss = { pickerTarget = null },
            onSelect = { month ->
                if (target == PickerTarget.FROM) onFromChange(month) else onToChange(month)
                pickerTarget = null
            },
        )
    }
}

/** One range end: a label and a tappable field showing the compact month. */
@Composable
private fun MonthField(
    label: String,
    month: YearMonth,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = LocalDisplayLocale.current
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
        ) {
            Text(
                text = Dates.monthLabelCompact(month.toString(), locale),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
    }
}

/**
 * A month-only picker dialog — the web app's `<input type="month">`
 * ported to Material: a year stepper and a 12-month grid, and tapping a
 * month selects it immediately, like the browser widget commits on click.
 */
@Composable
private fun MonthPickerDialog(
    initial: YearMonth,
    onDismiss: () -> Unit,
    onSelect: (YearMonth) -> Unit,
) {
    val locale = LocalDisplayLocale.current
    var year by remember { mutableIntStateOf(initial.year) }
    AlertDialog(
        onDismissRequest = onDismiss,
        // Its own window: each slot re-applies the Account Locale (ADR-0010).
        confirmButton = localized {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
        title = localized { Text(stringResource(R.string.dashboard_month_picker_title)) },
        text = localized {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { year -= 1 }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = stringResource(R.string.dashboard_month_picker_previous_year_cd),
                        )
                    }
                    Text(
                        text = year.toString(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { year += 1 }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = stringResource(R.string.dashboard_month_picker_next_year_cd),
                        )
                    }
                }
                for (rowStart in listOf(1, 4, 7, 10)) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        for (monthValue in rowStart until rowStart + 3) {
                            val selected = year == initial.year && monthValue == initial.monthValue
                            Surface(
                                onClick = { onSelect(YearMonth.of(year, monthValue)) },
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    Color.Transparent
                                },
                                contentColor = if (selected) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(2.dp),
                            ) {
                                Text(
                                    text = Dates.shortMonthName(monthValue, locale),
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 10.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
    )
}

/** The pre-measured text and values a TrendChart draw needs — measured at
 * composition, not per frame. */
private data class ChartLayout(
    val values: List<Float>,
    /** The vertical scale: where the zero line, the gridlines and each
     * bar sit — shared by the draw and the chip placement. */
    val scale: TrendChartScale,
    /** True in the Savings view: bars coloured by sign around a solid
     * zero line, amounts shown with their sign. */
    val signed: Boolean,
    /** One label per `scale.ticks` entry. */
    val gridLabelLayouts: List<TextLayoutResult>,
    val monthLabelLayouts: List<TextLayoutResult>,
)

/**
 * A dependency-free bar chart (Compose Canvas): one bar per month, scaled
 * to the tallest, with a Y axis (gridlines + € labels) so the euro
 * magnitude is readable at a glance (T12 AC: X months, Y totals). Wide
 * ranges scroll horizontally so every month stays readable.
 *
 * The Savings view ([signed], web issue #135) draws signed bars: a solid
 * zero line sits where the data puts it (TrendChartScale), a month under
 * its Budget rises green above it and a month over it hangs red below it,
 * and the chip carries the sign ("+€150.00", "-€100.00"). A bar below the
 * zero line has its top on that line, so its chip floats above the zero
 * line — inside the chart, clear of the month labels. Expenses and
 * Incomes are never negative, so their zero line is the plot's bottom
 * edge and they draw exactly as before.
 *
 * The plot always fills the card's inner width (ticket #40): the content
 * width is max(fixed geometry, available card width). A short range
 * spreads its bars evenly across the full plot — bar widths unchanged,
 * the gaps grown symmetrically, gridlines spanning the whole plot — while
 * a wide range keeps the fixed geometry and scrolls, exactly as before.
 * Drawing and hit testing share one TrendChartGeometry, so press targets
 * always move with the bars (tickets #40 and #42 land on the same
 * geometry).
 *
 * The bars carry no always-on labels — an amount above every column was
 * wider than its column on a phone, so neighbouring labels collided. The
 * exact amount is read on demand while the finger is down (ticket #42):
 * pressing a column — the whole column is the target, like the web app's
 * transparent column rects — floats the amount chip just above that bar
 * and darkens the bar, and lifting the finger hides the chip again, even
 * when it lifts over the bar; nothing persists after the release. Zero
 * months draw no bar and read €0.00 the same way.
 */
@Composable
private fun TrendChart(
    months: List<MonthBucketDto>,
    signed: Boolean,
    modifier: Modifier = Modifier,
) {
    val locale = LocalDisplayLocale.current
    var pressed by remember(months) { mutableStateOf<Int?>(null) }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val labelStyle = MaterialTheme.typography.labelSmall
    val axisLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val layout = remember(months, signed, textMeasurer, density, locale) {
        val values = months.map { BigDecimal(it.amount).toFloat() }
        val scale = with(density) {
            TrendChartScale(
                values = values,
                plotTop = ChartTopPad.toPx(),
                plotHeight = (ChartHeight - ChartTopPad - BarLabelHeight).toPx(),
                minBarHeight = MinBarHeight.toPx(),
            )
        }
        ChartLayout(
            values = values,
            scale = scale,
            signed = signed,
            gridLabelLayouts = scale.ticks.map { tick ->
                textMeasurer.measure(
                    text = AnnotatedString(tickLabel(tick)),
                    style = labelStyle.copy(
                        fontSize = 8.sp,
                        color = axisLabelColor,
                    ),
                    density = density,
                )
            },
            monthLabelLayouts = months.map { bucket ->
                textMeasurer.measure(
                    text = AnnotatedString(Dates.shortMonthLabel(bucket.month, locale)),
                    style = labelStyle.copy(
                        fontSize = 9.sp,
                        color = axisLabelColor,
                    ),
                    density = density,
                )
            },
        )
    }
    // The measured content width: the card's inner width wins when it
    // is wider than the fixed geometry (short ranges stretch to fill),
    // the fixed geometry wins when the range outgrows the card (wide
    // ranges keep today's layout and scroll horizontally).
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val fixedWidth = ChartLeftPad + (BarWidth + BarGap) * months.size
        val contentWidth = if (fixedWidth > maxWidth) fixedWidth else maxWidth
        val geometry = remember(months.size, contentWidth, density) {
            TrendChartGeometry(
                count = months.size,
                barWidth = with(density) { BarWidth.toPx() },
                barGap = with(density) { BarGap.toPx() },
                leftPad = with(density) { ChartLeftPad.toPx() },
                contentWidth = with(density) { contentWidth.toPx() },
            )
        }
        // The chart scrolls horizontally, and the pressed bar's chip rides
        // inside the same scrollable content so it always sits over its
        // bar, wherever the range is scrolled to.
        Box(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .height(ChartHeight)
                .width(contentWidth),
        ) {
            Canvas(
                modifier = Modifier
                    .matchParentSize()
                    .testTag("trend-chart")
                    .pointerInput(geometry) {
                        awaitEachGesture {
                            // The press target is the whole column, like
                            // the web app's transparent column rects —
                            // the shared geometry keeps it under its bar.
                            // The chip lives only while this finger is
                            // down: releasing hides it (even over the
                            // bar), and a drag the scrollers win cancels
                            // the press, so the chip never sticks.
                            val down = awaitFirstDown()
                            val topPad = ChartTopPad.toPx()
                            val plotHeight =
                                (ChartHeight - ChartTopPad - BarLabelHeight).toPx()
                            val inPlot =
                                down.position.y >= topPad && down.position.y <= topPad + plotHeight
                            pressed =
                                if (inPlot) geometry.columnIndexAt(down.position.x) else null
                            waitForUpOrCancellation()
                            pressed = null
                        }
                    },
            ) {
                drawTrendChart(layout, pressed, geometry)
            }
            pressed?.let { index ->
                months.getOrNull(index)?.let { bucket ->
                    // The bar's top edge, from the same scale the draw
                    // uses — the zero line itself for a bar below it.
                    val value = layout.values[index]
                    TrendValueChip(
                        // Only the Savings view's amounts are signed, and
                        // only they say so.
                        amount = if (signed) {
                            Money.formatSignedEuros(bucket.amount, locale)
                        } else {
                            Money.formatEuros(bucket.amount, locale)
                        },
                        color = barFill(signed, value).pressed,
                        barCenterPx = geometry.barCenter(index),
                        barTopPx = layout.scale.bar(value).top,
                        chipGapPx = with(density) { ChipGap.toPx() },
                        contentWidthPx = with(density) { contentWidth.toPx() },
                    )
                }
            }
        }
    }
}

/**
 * The pressed bar's value chip (ticket #42): the month's amount alone,
 * floating just above its bar — its bottom [ChipGap] above the bar's top,
 * centered on the bar and clamped inside the chart's edges by the pure
 * rules in TrendChartGeometry (a near-full-height bar's chip never clips
 * above the chart). The chip handles no pointers itself — the press stays
 * on the chart underneath, so the chip is pure readout while the finger
 * is down.
 */
@Composable
private fun TrendValueChip(
    amount: String,
    color: Color,
    barCenterPx: Float,
    barTopPx: Float,
    chipGapPx: Float,
    contentWidthPx: Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .floatAboveBar(
                barCenterPx = barCenterPx,
                barTopPx = barTopPx,
                chipGapPx = chipGapPx,
                contentWidthPx = contentWidthPx,
            )
            .background(color = color, shape = RoundedCornerShape(3.dp))
            .testTag("trend-value-chip"),
    ) {
        Text(
            text = amount,
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** Places the chip over its pressed bar once the chip has measured itself:
 * centered on the bar's center, its bottom [chipGapPx] above the bar's top
 * — the TrendChartGeometry placement rules, applied in pixels. */
private fun Modifier.floatAboveBar(
    barCenterPx: Float,
    barTopPx: Float,
    chipGapPx: Float,
    contentWidthPx: Float,
) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        placeable.placeRelative(
            x = chipLeftForBar(barCenterPx, placeable.width.toFloat(), contentWidthPx).roundToInt(),
            y = chipTopForBar(barTopPx, placeable.height.toFloat(), chipGapPx).roundToInt(),
        )
    }
}

/** Paints a pre-measured label at a top-left position: the DrawScope text
 * API is gone in this Compose version, so the label goes through
 * TextPainter under a save/translate/restore. */
private fun DrawScope.paintLabel(layout: TextLayoutResult, topLeft: Offset) {
    drawIntoCanvas { canvas ->
        canvas.save()
        canvas.translate(topLeft.x, topLeft.y)
        TextPainter.paint(canvas, layout)
        canvas.restore()
    }
}

/** One draw of the bar chart: gridlines with € labels spanning the full
 * plot (the gridlines always run the content's whole width — flush with
 * the last bar in the fixed layout, to the card's inner edge once
 * stretched), the bars (the pressed one darkened while the finger is
 * down, zero months without a bar), and the month labels centered under
 * their bars. The Savings view's zero line is the bars' baseline wherever
 * it sits, so it is drawn solid and darker than the dashed gridlines.
 * Every horizontal position comes from the shared geometry, so the drawn
 * bars and the press columns can never drift apart. */
private fun DrawScope.drawTrendChart(
    layout: ChartLayout,
    pressed: Int?,
    geometry: TrendChartGeometry,
) {
    val labelHeight = BarLabelHeight.toPx()
    val height = ChartHeight.toPx()

    layout.gridLabelLayouts.forEachIndexed { index, label ->
        val tick = layout.scale.ticks[index]
        val y = layout.scale.y(tick)
        val baseline = layout.signed && tick == 0f
        drawLine(
            color = if (baseline) ZeroLineColor else Slate200,
            start = Offset(geometry.leftPad, y),
            end = Offset(geometry.contentWidth, y),
            strokeWidth = 1.dp.toPx(),
            pathEffect = if (baseline) {
                null
            } else {
                PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
            },
        )
        paintLabel(
            layout = label,
            topLeft = Offset(
                geometry.leftPad - 4.dp.toPx() - label.size.width,
                y - label.size.height / 2f,
            ),
        )
    }

    layout.values.forEachIndexed { index, value ->
        val bar = layout.scale.bar(value)
        val fill = barFill(layout.signed, value)
        drawRoundRect(
            color = if (pressed == index) fill.pressed else fill.rest,
            topLeft = Offset(geometry.barLeft(index), bar.top),
            size = Size(geometry.barWidth, bar.height),
            cornerRadius = CornerRadius(3.dp.toPx()),
        )
        val label = layout.monthLabelLayouts[index]
        paintLabel(
            layout = label,
            topLeft = Offset(
                geometry.barCenter(index) - label.size.width / 2f,
                height - labelHeight + (labelHeight - label.size.height) / 2f,
            ),
        )
    }
}

