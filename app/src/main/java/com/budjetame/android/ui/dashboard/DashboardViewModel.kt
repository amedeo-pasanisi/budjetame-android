package com.budjetame.android.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.budjetame.android.R
import com.budjetame.android.data.api.BudgetDto
import com.budjetame.android.data.api.CategoryType
import com.budjetame.android.data.api.CategorySliceDto
import com.budjetame.android.data.api.DashboardSummaryDto
import com.budjetame.android.data.api.DataVersion
import com.budjetame.android.data.api.DataVersionClock
import com.budjetame.android.data.api.TrendDto
import com.budjetame.android.data.api.TrendKind
import com.budjetame.android.data.dashboard.DashboardGateway
import com.budjetame.android.data.recurringcost.RecurringCostGateway
import com.budjetame.android.data.recurringincome.RecurringIncomeGateway
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.util.Dates
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

/** The pie card's two sides, selected with the Expenses/Incomes toggle —
 * each the Category type whose slices it shows. */
enum class PieSide(val categoryType: CategoryType) {
    EXPENSE(CategoryType.EXPENSE),
    INCOME(CategoryType.INCOME),
}

/**
 * The Dashboard's state machine (tickets #17, #18), ported from the web
 * app's DashboardScreen: Net Worth plus the reference month's category pie
 * — the pie card owns its month picker and its Expenses/Incomes toggle
 * (web parity), one summary response serving the toggle's two pies — the
 * monthly trend chart with its own Expenses/Incomes/Savings toggle (web
 * issue #135: Savings is each month's Monthly Savings, served signed by
 * its own endpoint) over a user-picked From/To month range (T12, US28);
 * and the Budget card — the
 * current Europe/Rome month's Monthly Spendable, Daily Allowance, Spendable
 * Today, and Remaining Monthly Spendable, rendered raw from
 * GET /dashboard/budget (negative Spendable Today is the card's job to
 * floor, ADR-0012 semantics). The card also hides entirely when the
 * account has no Recurring definitions at all (web issue #66): the
 * ViewModel reads the two Recurring lists alongside the Budget and holds
 * `hasDefinitions` — null while unknown. The month defaults to the
 * current Europe/Rome one; the pie card's Month picker refetches the
 * summary for the picked month, and the card titles itself with the loaded
 * summary's month, never the requested one (US27). Data is refetched in
 * the background when the global data version bumps (ADR-0002).
 */
class DashboardViewModel(
    private val dashboard: DashboardGateway,
    private val recurringCosts: RecurringCostGateway,
    private val recurringIncomes: RecurringIncomeGateway,
    private val currentMonth: () -> YearMonth = { Dates.currentMonthInRome() },
    /** The data version this screen refetches on (ADR-0002): the app's one,
     * unless a test isolates its own. */
    private val dataVersion: DataVersionClock = DataVersion,
) : ViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val loadError: UiText? = null,
        val requestedMonth: YearMonth,
        val summary: DashboardSummaryDto? = null,
        val pieSide: PieSide = PieSide.EXPENSE,
        val trendKind: TrendKind = TrendKind.EXPENSE,
        val trendFrom: YearMonth,
        val trendTo: YearMonth,
        val trend: LoadedTrend? = null,
        val trendError: UiText? = null,
        val budgetMonth: YearMonth,
        val budget: BudgetDto? = null,
        val budgetError: UiText? = null,
        /** Whether the account has any Recurring definitions at all — the
         * Budget card's hide rule (web issue #66). Null while unknown:
         * the card only hides once both Recurring lists have loaded and
         * proved empty, and a failed list keeps it visible. */
        val hasDefinitions: Boolean? = null,
    ) {
        /** A loaded trend tagged with the side it was fetched for — a stale
         * trend must never render under the toggle's current side (US28). */
        data class LoadedTrend(val kind: TrendKind, val data: TrendDto)

        /** The month the held summary describes; null before the first load. */
        val loadedMonth: YearMonth? get() = summary?.let { YearMonth.parse(it.month) }

        /**
         * True when the held summary is the requested month's — the
         * month-driven cards show "Loading…" until it is true again.
         */
        val monthInSync: Boolean get() = loadedMonth == requestedMonth

        /** The pie the toggle selects, from the one summary response. */
        val pieSlices: List<CategorySliceDto>
            get() = summary?.let {
                when (pieSide) {
                    PieSide.EXPENSE -> it.expenses_by_category
                    PieSide.INCOME -> it.incomes_by_category
                }
            } ?: emptyList()

        /** The pie center label: the month's total for the pie's side. */
        val pieTotal: String
            get() = summary?.let {
                when (pieSide) {
                    PieSide.EXPENSE -> it.expenses
                    PieSide.INCOME -> it.income
                }
            } ?: "0.00"

        /** True when the held trend matches the requested side and range —
         * the chart only renders then. */
        val trendInSync: Boolean
            get() = trend?.let {
                it.kind == trendKind &&
                    it.data.from_month == trendFrom.toString() &&
                    it.data.to_month == trendTo.toString()
            } == true
    }

    private val _uiState = MutableStateFlow(
        UiState(
            requestedMonth = currentMonth(),
            budgetMonth = currentMonth(),
            // The web app's default trend range: the current month minus
            // five months through the current month.
            trendFrom = currentMonth().minusMonths(5),
            trendTo = currentMonth(),
        )
    )
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    init {
        // ADR-0002: the transport bumps the data version after every write,
        // and this screen refetches in the background. The first emission
        // (the current version) is the initial load.
        viewModelScope.launch {
            dataVersion.version.collect { reload() }
        }
        // The Budget card's visibility check is its own effect, like the
        // web card's: it only decides whether the card shows at all, so a
        // slow list must never delay the cards' own data.
        viewModelScope.launch {
            dataVersion.version.collect { reloadDefinitions() }
        }
    }

    /** The pie card's month picker (web parity): picking a month refetches
     * the summary for it. Only the summary is month-driven: the Budget has
     * its own selector and the trend has its own range, so a month change
     * refetches the summary alone. */
    fun onPieMonthChange(month: YearMonth) {
        _uiState.update { it.copy(requestedMonth = month) }
        viewModelScope.launch { reloadSummary() }
    }

    /** The Budget card's month picker: picking a month refetches the Budget
     * frame for it. The Budget is no longer current-month-only: the endpoint
     * accepts `?month=YYYY-MM` and the card navigates any month. */
    fun onBudgetMonthChange(month: YearMonth) {
        _uiState.update { it.copy(budgetMonth = month) }
        viewModelScope.launch { reloadBudget() }
    }

    fun onPieSideChange(side: PieSide) {
        _uiState.update { it.copy(pieSide = side) }
    }

    fun onTrendKindChange(kind: TrendKind) {
        _uiState.update { it.copy(trendKind = kind) }
        viewModelScope.launch { reloadTrend() }
    }

    /** The web app's T12 rule: picking From after To swaps the two — the
     * user's intent was a range between the two months, never a reversed
     * request the endpoint would 422. */
    fun onTrendFromChange(month: YearMonth) {
        val state = _uiState.value
        val (from, to) =
            if (month.isAfter(state.trendTo)) state.trendTo to month else month to state.trendTo
        _uiState.update { it.copy(trendFrom = from, trendTo = to) }
        viewModelScope.launch { reloadTrend() }
    }

    /** The mirror rule: picking To before From swaps the two. */
    fun onTrendToChange(month: YearMonth) {
        val state = _uiState.value
        val (from, to) =
            if (month.isBefore(state.trendFrom)) month to state.trendFrom else state.trendFrom to month
        _uiState.update { it.copy(trendFrom = from, trendTo = to) }
        viewModelScope.launch { reloadTrend() }
    }

    fun retry() {
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true, loadError = null) }
            reload()
        }
    }

    /** Refetch every card: the summary for the requested month, the current
     * month's Budget, and the trend for the requested side and range. Each
     * card fails into its own error state, never blocking the others. */
    private suspend fun reload() {
        reloadSummary()
        reloadBudget()
        reloadTrend()
    }

    /**
     * Fetch the summary for the currently requested month. A response is
     * only applied when it still matches the requested month (a rapid
     * previous/next walk must never let a slow response overwrite the
     * newest one, US27). A failed month change reverts the selector to the
     * held month so the stale data never sits under the wrong title; a
     * failure with nothing to show surfaces the error.
     */
    private suspend fun reloadSummary() {
        val month = _uiState.value.requestedMonth
        try {
            val loaded = dashboard.fetchSummary(month.toString())
            _uiState.update { state ->
                if (state.requestedMonth == month) {
                    state.copy(summary = loaded, loadError = null, loading = false)
                } else {
                    state
                }
            }
        } catch (_: Exception) {
            _uiState.update { state ->
                if (state.requestedMonth != month) {
                    state
                } else if (state.summary == null) {
                    state.copy(loadError = UiText.of(R.string.errors_dashboard_load), loading = false)
                } else {
                    state.copy(requestedMonth = state.loadedMonth ?: month, loading = false)
                }
            }
        }
    }

    /** Fetch the Budget card's frame for the currently selected month
     * (`budgetMonth` in the state). The endpoint now accepts `?month=YYYY-MM`
     * to return any month's frame; when null (default) it returns the
     * current month. A failed load must never look like an empty Budget,
     * so the error is its own state. */
    private suspend fun reloadBudget() {
        val month = _uiState.value.budgetMonth
        _uiState.update { it.copy(budgetError = null) }
        try {
            val loaded = dashboard.fetchBudget(month.toString())
            _uiState.update { it.copy(budget = loaded, budgetError = null) }
        } catch (_: Exception) {
            _uiState.update { it.copy(budgetError = UiText.of(R.string.errors_dashboard_budget)) }
        }
    }

    /**
     * The Budget card's hide rule (web issue #66): whether the account has
     * any Recurring definitions at all — an all-zero Budget can't tell "no
     * definitions" from a month that nets to zero. `hasDefinitions` is
     * null while unknown: it only becomes false once both lists have
     * loaded and proved empty, so nothing hides on half the evidence. A
     * failed list is silent and keeps the held belief (null included) — a
     * failed load must never look like an empty Budget. Refetched with the
     * data version (ADR-0002), so the first definition created elsewhere
     * brings the card back without a restart.
     *
     * Both lists are fetched concurrently like the web card's `Promise.all`,
     * under a supervisor so one list's failure never cancels the other's
     * request — each failure is per-list and none reaches the scope.
     */
    private suspend fun reloadDefinitions() {
        val hasDefinitions = supervisorScope {
            val costs = async { fetchOrNull { recurringCosts.fetchRecurringCosts() } }
            val incomes = async { fetchOrNull { recurringIncomes.fetchRecurringIncomes() } }
            val loadedCosts = costs.await() ?: return@supervisorScope null
            val loadedIncomes = incomes.await() ?: return@supervisorScope null
            loadedCosts.isNotEmpty() || loadedIncomes.isNotEmpty()
        }
        if (hasDefinitions == null) return
        _uiState.update { it.copy(hasDefinitions = hasDefinitions) }
    }

    /** [fetch] mapped to null on any failure; cancellation still propagates
     * (the ViewModel's scope is going away, not a failed list). */
    private suspend fun <T> fetchOrNull(fetch: suspend () -> List<T>): List<T>? = try {
        fetch()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    /**
     * Fetch the trend for the currently requested side and range. A
     * response is only applied when it still matches the requested side and
     * range (a rapid toggle/picker walk must never let a slow response
     * overwrite the newest one, US28). The loaded trend keeps its own kind
     * and range, so a stale response can never render under the new title.
     */
    private suspend fun reloadTrend() {
        val state = _uiState.value
        val kind = state.trendKind
        val from = state.trendFrom.toString()
        val to = state.trendTo.toString()
        _uiState.update { it.copy(trendError = null) }
        try {
            val loaded = dashboard.fetchTrend(kind, from, to)
            _uiState.update { current ->
                if (current.trendKind == kind &&
                    current.trendFrom.toString() == from &&
                    current.trendTo.toString() == to
                ) {
                    current.copy(trend = UiState.LoadedTrend(kind, loaded), trendError = null)
                } else {
                    current
                }
            }
        } catch (_: Exception) {
            _uiState.update { current ->
                if (current.trendKind == kind &&
                    current.trendFrom.toString() == from &&
                    current.trendTo.toString() == to
                ) {
                    current.copy(trendError = UiText.of(R.string.errors_dashboard_trend))
                } else {
                    current
                }
            }
        }
    }
}
