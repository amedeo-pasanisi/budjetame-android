package com.budjetame.android.ui.transactions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.budjetame.android.R
import com.budjetame.android.data.api.ApiException
import com.budjetame.android.data.api.CategoryDto
import com.budjetame.android.data.api.CategoryType
import com.budjetame.android.data.api.DataVersion
import com.budjetame.android.data.api.DataVersionClock
import com.budjetame.android.data.api.DraftTransactionDto
import com.budjetame.android.data.api.MirrorOwnLeg
import com.budjetame.android.data.api.MirrorSide
import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.api.WalletType
import com.budjetame.android.data.api.categoryType
import com.budjetame.android.data.api.isChange
import com.budjetame.android.data.api.isMirror
import com.budjetame.android.data.api.mirrorOwnLeg
import com.budjetame.android.data.api.mirrorSide
import com.budjetame.android.data.api.offersDiscard
import com.budjetame.android.data.api.offersEdit
import com.budjetame.android.data.api.transactionType
import com.budjetame.android.data.category.CategoryGateway
import com.budjetame.android.data.api.SharedExpenseResultDto
import com.budjetame.android.data.drafttransaction.BundleApproval
import com.budjetame.android.data.drafttransaction.DraftTransactionGateway
import com.budjetame.android.data.location.DeviceLocation
import com.budjetame.android.data.recurringcost.RecurringCostGateway
import com.budjetame.android.data.recurringincome.RecurringIncomeGateway
import com.budjetame.android.data.transaction.CategoryFilter
import com.budjetame.android.data.transaction.ExportFile
import com.budjetame.android.data.transaction.LatLng
import com.budjetame.android.data.transaction.Place
import com.budjetame.android.data.transaction.SharedExpenseDraft
import com.budjetame.android.data.transaction.TransactionDraft
import com.budjetame.android.data.transaction.TransactionFilters
import com.budjetame.android.data.transaction.TransactionGateway
import com.budjetame.android.data.transaction.latLngFromWire
import com.budjetame.android.data.transaction.placeFromWire
import com.budjetame.android.data.wallet.WalletGateway
import com.budjetame.android.ui.categories.CategoryModalState
import com.budjetame.android.ui.categories.validateCategoryForm
import com.budjetame.android.ui.common.FieldErrors
import com.budjetame.android.ui.common.LedgerJump
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.ui.common.apiErrorMessage
import com.budjetame.android.ui.common.parseAmountInput
import com.budjetame.android.ui.common.ruleMessage
import com.budjetame.android.ui.common.ruleMessageOr
import com.budjetame.android.ui.common.serverMessage
import com.budjetame.android.ui.undo.DeletedEntity
import com.budjetame.android.ui.undo.UndoSink
import com.budjetame.android.ui.wallets.WalletModalState
import com.budjetame.android.ui.wallets.validateWalletForm
import com.budjetame.android.ui.wallets.walletOpeningBalanceToSend
import com.budjetame.android.util.Dates
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The Recurring definition filter's kinds (web issue #86): the filter
 * bar's one select lists every Recurring Cost and every Recurring Income
 * (grouped under kind captions — names may collide across kinds), so a
 * pick names its kind alongside the definition's id.
 */
enum class RecurringFilterKind { COST, INCOME }

/**
 * A picked definition in the Recurring filter (web issue #86): the kind
 * says which definition list the id belongs to and which wire key it
 * travels under — recurring_cost_id for a Recurring Cost,
 * recurring_income_id for a Recurring Income — so a cost and an income
 * that share an id can never be confused, and the single pick always
 * sends at most one key.
 */
data class RecurringFilter(val kind: RecurringFilterKind, val id: Int)

/**
 * The Transactions ledger's state machine (ticket #19), ported from the web
 * app's TransactionsScreen read path: a newest-first list with cursor paging
 * (50 per page) and infinite scroll, the collapsible filter bar (wallet —
 * frozen ones included — date range, category, recurring definition (web
 * issue #86, ticket #25)), and the debounced description search — any
 * filter or search change refetches the first page with everything
 * applied, and further pages keep the filters and hand the opaque cursor
 * back verbatim. Data is refetched in the background when the global data
 * version bumps (ADR-0002).
 */
class TransactionsViewModel(
    private val transactions: TransactionGateway,
    private val wallets: WalletGateway,
    private val categories: CategoryGateway,
    private val recurringCosts: RecurringCostGateway,
    private val recurringIncomes: RecurringIncomeGateway,
    /** The Draft Transactions pinned above the ledger (ADR-0036 in the web
     * repo, ticket #67): listed on every reload, Approved, Edited into the
     * form, or Discarded from their own rows. */
    private val drafts: DraftTransactionGateway,
    private val searchDebounceMillis: Long = SEARCH_DEBOUNCE_MILLIS,
    /** The device GPS (ticket #29): the form's "Use my location" pick and
     * its first-save prefill. The permission *prompt* is a screen concern —
     * the ViewModel asks by raising the modal's
     * `requestingLocationPermission` flag, the screen launches the system
     * dialog, and reports the answer back through
     * `onLocationPermissionResult`. */
    private val location: DeviceLocation,
    /** The pending ledger jump this ViewModel was born with (ADR-0004,
     * extended to the Recurring cards by web ADR-0026 / ticket #46 and to
     * the dashboard pie's rows by ADR-0011 / ticket #74): a
     * Wallet, Category, or Recurring definition row asked for this ledger
     * pre-filtered to it and
     * the page had never been visited, so the ViewModel is created with the
     * jump already applied — its very first fetch carries the filter and
     * the ledger never flashes unfiltered. Null on a plain first visit. */
    seed: LedgerJump? = null,
    /** The shell's Undo stack (web ADR-0031 / ADR-0034, ticket #58): a
     * deleted Transaction is reported here, its held row the replay
     * payload. */
    private val undoSink: UndoSink = UndoSink.None,
    /** The data version this screen refetches on (ADR-0002): the app's one,
     * unless a test isolates its own. */
    private val dataVersion: DataVersionClock = DataVersion,
) : ViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val loadError: UiText? = null,
        val wallets: List<WalletDto> = emptyList(),
        val categories: List<CategoryDto> = emptyList(),
        /** The Recurring Cost definitions the filter bar's Recurring select
         * and the Expense form's link picker offer (web issues #86/#57) —
         * fetched on every reload, never required by the ledger itself (an
         * empty or failed list never blocks it). */
        val recurringCosts: List<RecurringCostDto> = emptyList(),
        /** The Recurring Income definitions the filter bar's Recurring
         * select and the Income form's link picker offer (web issues
         * #86/#61), the mirror — fetched on every reload, never required by
         * the ledger itself. */
        val recurringIncomes: List<RecurringIncomeDto> = emptyList(),
        val transactions: List<TransactionDto> = emptyList(),
        /** The Account's Draft Transactions, oldest first, pinned above the
         * ledger whatever the filters and search say — a Draft is not a
         * Transaction and is never filtered, counted or exported as one.
         * Fetched on every reload; a failed fetch keeps the held list. */
        val drafts: List<DraftTransactionDto> = emptyList(),
        /** The last failed Approve or Discard on a Draft row, shown in the
         * Drafts block; null = none. Cleared by the next Draft action. */
        val draftError: UiText? = null,
        /** What each Shared Expense card (issue #98) holds beyond its
         * lines, by bundle key: the touched choices, its errors, its
         * Approve in flight. */
        val bundleEdits: Map<String, BundleEdit> = emptyMap(),
        val nextCursor: String? = null,
        val loadingMore: Boolean = false,
        val loadMoreError: UiText? = null,
        val ledgerEmpty: Boolean = false,
        val filtersOpen: Boolean = false,
        val filterWalletId: Int? = null,
        val filterFromDate: String? = null,
        val filterToDate: String? = null,
        /** The Category select's one choice (web issue #136, CONTEXT.md):
         * every Category, one Category, or Uncategorized — the Expenses
         * and Incomes with no Category. */
        val filterCategory: CategoryFilter = CategoryFilter.All,
        /** The Transaction type filter (web issue #136): null = every
         * type, the ledger as it always was. */
        val filterType: TransactionType? = null,
        /** The Recurring definition filter (web issue #86, ticket #25): a
         * pick narrows the ledger to the Transactions linked to exactly
         * that Recurring Cost or Recurring Income; null = all. */
        val filterRecurring: RecurringFilter? = null,
        val search: String = "",
        val searchNeedle: String = "",
        val savedWarning: UiText? = null,
        /** True while the export request is in flight — the chips line's and
         * the panel footer's Export to Excel buttons show "Exporting…" and a
         * second press cannot fire a concurrent request (web parity: one
         * file per press). */
        val exporting: Boolean = false,
        /** A failed export's message (the web screen's export error line),
         * null = no failure. Cleared by the next Export press. */
        val exportError: UiText? = null,
        /** The fetched workbook, waiting for the screen to hand it to the
         * system share sheet (ticket #28). The screen shares it once and
         * reports back through `onExportHandled`, which clears it — a file
         * never leaves the app twice. */
        val exportFile: ExportFile? = null,
        val modal: ModalState? = null,
        /** The inline "New wallet…" modal stacked on the Transaction form
         * (ADR-0013), null = closed. */
        val walletCreate: WalletCreateState? = null,
        /** The inline "New category…" modal stacked on the Transaction form
         * (ADR-0013), null = closed. */
        val categoryCreate: CategoryCreateState? = null,
    ) {
        /** The Shared Expense part of the form while "Split with others" is on
         * (issue #90): the paying Wallets, the people with their Shares,
         * the suggestions — read from the ledger rows held here — and the
         * search matches. Null while the switch is off or the form closed. */
        val sharedExpenseView: SharedExpenseView?
            get() = modal?.let { form -> form.sharedExpense?.let { sharedExpenseView(form, it, wallets, transactions) } }

        /** What the pinned Drafts block lists (issue #98): a row per Draft,
         * one card per Shared Expense the Assistant wrote. */
        val draftItems: List<DraftItem>
            get() = draftItemsOf(drafts, wallets, bundleEdits)

        /** True when any Filters-bar field is set — the search needle is
         * separate, it rides along with the bar's fields (ADR-0009). */
        val filtersActive: Boolean
            get() = filterWalletId != null || filterFromDate != null ||
                filterToDate != null || filterCategory != CategoryFilter.All ||
                filterType != null || filterRecurring != null

        // The Type and Category filters never contradict each other (web
        // issue #136; CONTEXT.md, Rules). What one rules out stays listed
        // in the other's select but disabled: the way out of a constrained
        // choice is clearing the other filter first.

        /** False while the chosen type is a Transfer or an Opening
         * Balance: neither can carry a Category, so the Category filter
         * has nothing to offer and stays at "All categories". */
        val categoryFilterEnabled: Boolean
            get() = filterType == null || filterType.categoryType != null

        /** Whether the Type select offers [type]: a chosen Category leaves
         * only its own type, Uncategorized leaves Expense and Income. A
         * chosen Category the list does not know (still loading, or
         * vanished) rules out every type until it is known or cleared, so
         * no contradiction can be picked in the meantime. */
        fun typeSelectable(type: TransactionType): Boolean = when (val choice = filterCategory) {
            CategoryFilter.All -> true
            CategoryFilter.Uncategorized -> type.categoryType != null
            is CategoryFilter.One -> {
                val chosen = categories.find { it.id == choice.categoryId }?.type
                chosen != null && chosen == type.categoryType
            }
        }

        /** Whether the Category select offers [category]: a chosen type
         * leaves only the Categories of that type — none at all for a
         * Transfer or an Opening Balance. */
        fun categorySelectable(category: CategoryDto): Boolean =
            filterType == null || category.type == filterType.categoryType

        /** The Wallet the Wallet filter selects, for the frozen banner. */
        val selectedWallet: WalletDto?
            get() = wallets.find { it.id == filterWalletId }

        /** The empty-list message the screen shows, exactly like the web. */
        val emptyMessage: UiText
            get() = when {
                searchNeedle.isNotEmpty() -> UiText.of(R.string.transactions_empty_search)
                filtersActive -> UiText.of(R.string.transactions_empty_filters)
                else -> UiText.of(R.string.transactions_empty)
            }
    }

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    /**
     * The create/edit/delete Transaction form's draft (null = modal closed).
     * Create and edit share one modal: the Type selector appears only while
     * creating (type is immutable once recorded), and the single-tap
     * delete (its Undo in the shell's stack, ticket #58) only while
     * editing. `recurringCostId` is the Recurring
     * Cost link pick — an Expense's, or a Transfer-to-a-Contact-Wallet's
     * (web issue #99 / ADR-0027); null = none (web issue #57).
     * `recurringIncomeId` is the Recurring Income link pick, the mirror —
     * an Income's, or a Transfer-from-a-Contact-Wallet's (web issue #61/
     * #99). The wallet pair is frozen while editing, so a link can never be
     * re-pointed out of qualification: the backend rejects such a write.
     */
    data class ModalState(
        val editing: TransactionDto? = null,
        /** The Draft Transaction this form approves (ADR-0036 in the web
         * repo, ticket #67), null otherwise: the form is the create form,
         * pre-filled from the Draft, and its Save goes through Approve with
         * the edited fields instead of the plain create. */
        val approving: DraftTransactionDto? = null,
        val type: TransactionType = TransactionType.EXPENSE,
        val amount: String = "",
        val date: String = "",
        val walletId: Int? = null,
        val sourceWalletId: Int? = null,
        val destinationWalletId: Int? = null,
        val categoryId: Int? = null,
        val recurringCostId: Int? = null,
        val recurringIncomeId: Int? = null,
        val description: String = "",
        /** The Geographic Location's coordinates (ticket #29), null = none. */
        val location: LatLng? = null,
        /** The optional Place reference (ADR-0005): set by a pick that
         * carries one (a Google search pick or POI tap), cleared by a
         * coordinates-only pick (free-map tap, GPS) or a Remove. It always
         * accompanies coordinates — never the reverse. */
        val place: Place? = null,

        /** True while the "Use my location" lookup runs, so the button can
         * disable and read "Locating…" instead of failing silently. */
        val locating: Boolean = false,
        /** Inline GPS failure message (denied, timeout, unavailable),
         * cleared by a successful GPS pick, a map pick, or a Remove. */
        val gpsError: UiText? = null,
        /** True while the map picker dialog is open (the seam content). */
        val showingPicker: Boolean = false,
        /** True while the platform location-permission prompt is pending:
         * the screen watches this flag, launches the system request, and
         * reports the answer back through `onLocationPermissionResult`. */
        val requestingLocationPermission: Boolean = false,
        /** The server's rejection banner — never a Field Error. */
        val error: UiText? = null,
        /** What is left to do, as plain hint text (issue #94): a mirrored
         * Draft opened by Edit says to pick my own Wallet, or for a Share,
         * my Category. Null otherwise. */
        val hint: UiText? = null,
        /** The Field Errors the last Save revealed (ADR-0009), field key
         * ([TransactionFields]) → message; empty = none shown. Typing never
         * clears them — only the next Save refreshes them. */
        val fieldErrors: FieldErrors = emptyMap(),
        val submitting: Boolean = false,
        val deleting: Boolean = false,
        /** "Split with others" (issue #90, web #153): non-null while the
         * switch is on, and Save then records a Shared Expense. */
        val sharedExpense: SharedExpenseState? = null,
        /** The Shared Expense the Assistant wrote that this form completes
         * (issue #98), null otherwise: the switch stays on, there is no type
         * selector, and Save goes through the bundle Approve. */
        val bundleKey: String? = null,
    ) {
        val isEditing: Boolean get() = editing != null

        /** The switch is offered on a new Expense entered from nothing —
         * never while editing a Transaction or completing a Draft. */
        val sharedExpenseOffered: Boolean
            get() = editing == null && approving == null && bundleKey == null && type == TransactionType.EXPENSE

        val isTransfer: Boolean get() = type == TransactionType.TRANSFER

        /** True when the form completes a mirrored Draft (issue #93, web
         * #156): its type, amount, date and Contact Wallet are fixed; only
         * [mirrorOwnLeg] (and Category, Recurring link, Description,
         * Location) are mine to set. */
        val fixedByMirror: Boolean get() = approving?.isMirror == true

        /** The Transfer leg of a mirrored Draft that is mine to choose. */
        val mirrorOwnLeg: MirrorOwnLeg? get() = approving?.mirrorOwnLeg

        /** The other side of the edited Transaction, when it is half of a
         * live mirrored pair (issue #93). */
        val mirrorSide: MirrorSide? get() = editing?.mirrorSide

        /** "Your change: pending on their side" while a correction I made to
         * the edited mirrored Transaction waits (issue #95), else null. */
        val mirrorChange: UiText? get() = editing?.let(::mirrorChangePendingLine)

        val busy: Boolean get() = submitting || deleting

        /** Save is disabled only for in-flight work (ADR-0009) — a save or
         * delete, or the GPS lookup, mirroring the web form — never because
         * the form is invalid: an invalid Save reveals Field Errors. */
        val canSave: Boolean get() = !busy && !locating
    }

    /**
     * The inline "New wallet…" modal (ADR-0013): a create-only
     * WalletModalState draft plus the exact Wallet field whose sentinel was
     * picked — so the created Wallet is auto-selected into it — and the
     * eligibility lock (the Wallet types the originating field may create,
     * ADR-0017); null = unrestricted.
     */
    data class WalletCreateState(
        val target: WalletFieldTarget,
        val allowedTypes: Set<WalletType>?,
        val modal: WalletModalState,
    )

    /**
     * The inline "New category…" modal (ADR-0013): a create-only
     * CategoryModalState draft whose type is locked to the form's type —
     * Expense for an Expense, Income for an Income — so the created
     * Category always fits the Transaction being recorded.
     */
    data class CategoryCreateState(
        val lockedType: CategoryType,
        val modal: CategoryModalState,
    )

    /**
     * Monotonic reset counter: every reload (filter/search change, version
     * bump) starts a new generation, and a page fetch from an earlier
     * generation is discarded on arrival — so a further page still in
     * flight when a reset happens never appends its pre-reset rows.
     */
    private var generation = 0

    private var searchDebounceJob: Job? = null

    /** The session's location opt-out (web issue #25, ticket #29): once the
     * user removes a location from a new Transaction, the GPS prefill stays
     * off for the rest of the ViewModel's life (the app session) — a fresh
     * session clears it and the prefill returns. The modal state survives
     * tab switches in the ViewModel, so unlike the web's sessionStorage no
     * storage is needed for the form's own lifetime; the flag covers the
     * next form the user opens. */

    /** The in-flight location-permission prompt (ticket #29): one request at
     * a time — the screen launches the system dialog while the modal's
     * `requestingLocationPermission` flag is up and completes this with the
     * user's answer. */
    private var pendingLocationPermission: CompletableDeferred<Boolean>? = null

    init {
        // A seed jump (ADR-0004) is applied as initial state, never through
        // applyLedgerJump's reload: the collector below fires the first
        // fetch, and it must already carry the jump — one fetch, already
        // filtered, no unfiltered flash.
        seed?.let { jump ->
            _uiState.update { state -> ledgerJumpFilters(state, jump) }
        }
        // ADR-0002: the transport bumps the data version after every write,
        // and this screen refetches in the background. The first emission
        // (the current version) is the initial load.
        viewModelScope.launch {
            dataVersion.version.collect { reload() }
        }
    }

    fun toggleFilters() {
        _uiState.update { it.copy(filtersOpen = !it.filtersOpen) }
    }

    // --- Ledger jump (ADR-0004, ticket #44) ---

    /**
     * Apply a ledger jump to an already-alive ledger (ADR-0004): the jump
     * REPLACES the whole filter state — wallet, category, type, from/to
     * dates, and the recurring filter all reset to what the jump names —
     * clears the search (input and debounced needle together, so no late
     * debounce can resurrect it), closes the Filters panel, and refetches
     * the first page once with the new state. A state that already matches
     * the jump (a seeded first visit whose own fetch is already filtered —
     * the screen still calls this once to consume the request) never
     * refetches.
     */
    fun applyLedgerJump(jump: LedgerJump) {
        val current = _uiState.value
        if (ledgerJumpFilters(current, jump) == current) return
        searchDebounceJob?.cancel()
        _uiState.update { state -> ledgerJumpFilters(state, jump) }
        reload()
    }

    /**
     * The whole filter state a jump lands on (ADR-0004, ADR-0011): each
     * filter is either what the jump names or empty, with no search and
     * the panel closed. One mapping serves both places a jump is applied —
     * the seed of a first visit and [applyLedgerJump] on an alive ledger —
     * so the two can never disagree. Only the dashboard pie's jumps carry
     * dates and, for its Uncategorized row, a type (web issue #137); every
     * other jump leaves them empty, which is also what clears the dates a
     * pie jump left behind. A Recurring Cost and a Recurring Income may
     * share an id, so the recurring filter's kind comes from the jump's
     * own type.
     */
    private fun ledgerJumpFilters(state: UiState, jump: LedgerJump): UiState {
        val none = state.copy(
            filterWalletId = null,
            filterCategory = CategoryFilter.All,
            filterType = null,
            filterRecurring = null,
            filterFromDate = null,
            filterToDate = null,
            search = "",
            searchNeedle = "",
            filtersOpen = false,
        )
        return when (jump) {
            is LedgerJump.Wallet -> none.copy(filterWalletId = jump.walletId)
            // The Category already implies its type: the Type stays empty.
            is LedgerJump.Category -> none.copy(
                filterCategory = CategoryFilter.One(jump.categoryId),
                filterFromDate = jump.range?.from,
                filterToDate = jump.range?.to,
            )
            is LedgerJump.Uncategorized -> none.copy(
                filterCategory = CategoryFilter.Uncategorized,
                filterType = jump.side.transactionType,
                filterFromDate = jump.range.from,
                filterToDate = jump.range.to,
            )
            is LedgerJump.RecurringCost -> none.copy(
                filterRecurring = RecurringFilter(RecurringFilterKind.COST, jump.recurringCostId),
            )
            is LedgerJump.RecurringIncome -> none.copy(
                filterRecurring = RecurringFilter(RecurringFilterKind.INCOME, jump.recurringIncomeId),
            )
        }
    }

    fun onFilterWalletChange(walletId: Int?) {
        if (_uiState.value.filterWalletId == walletId) return
        changeFilters { it.copy(filterWalletId = walletId) }
    }

    fun onFilterFromDateChange(date: String?) {
        if (_uiState.value.filterFromDate == date) return
        changeFilters { it.copy(filterFromDate = date) }
    }

    fun onFilterToDateChange(date: String?) {
        if (_uiState.value.filterToDate == date) return
        changeFilters { it.copy(filterToDate = date) }
    }

    /**
     * The Category select's pick: null = "All categories", else one
     * Category. Either takes Uncategorized's place (web issue #136) — the
     * select holds one choice. An unchanged selection never refetches.
     */
    fun onFilterCategoryChange(categoryId: Int?) {
        val state = _uiState.value
        val choice = categoryId?.let(CategoryFilter::One) ?: CategoryFilter.All
        if (state.filterCategory == choice) return
        // A Category the chosen type rules out is disabled in the select;
        // a pick that arrives anyway is ignored, so the two filters can
        // never contradict each other (CONTEXT.md, Rules).
        if (categoryId != null && state.filterType != null) {
            val category = state.categories.find { it.id == categoryId }
            if (category == null || !state.categorySelectable(category)) return
        }
        changeFilters { it.copy(filterCategory = choice) }
    }

    /**
     * The Category select's Uncategorized entry (web issue #136): the
     * Expenses and Incomes with no Category, in place of any picked
     * Category. An unchanged selection never refetches, and it is ignored
     * while the type is a Transfer or an Opening Balance — neither is ever
     * Uncategorized.
     */
    fun onFilterUncategorized() {
        val state = _uiState.value
        if (state.filterCategory == CategoryFilter.Uncategorized || !state.categoryFilterEnabled) return
        changeFilters { it.copy(filterCategory = CategoryFilter.Uncategorized) }
    }

    /**
     * The Type select's pick (web issue #136): null = "All types", else one
     * Transaction type. An unchanged selection never refetches, and a type
     * the chosen Category (or Uncategorized) rules out is ignored — so a
     * Transfer or an Opening Balance can only ever be chosen over "All
     * categories", which is how they leave the Category filter empty.
     */
    fun onFilterTypeChange(type: TransactionType?) {
        val state = _uiState.value
        if (state.filterType == type) return
        if (type != null && !state.typeSelectable(type)) return
        changeFilters { it.copy(filterType = type) }
    }

    /**
     * The Recurring definition filter (web issue #86, ticket #25): null =
     * all; a pick narrows the ledger to the Transactions linked to exactly
     * that definition, replacing any previous pick (the bar's one select).
     * An unchanged selection never refetches.
     */
    fun onFilterRecurringChange(selection: RecurringFilter?) {
        if (_uiState.value.filterRecurring == selection) return
        changeFilters { it.copy(filterRecurring = selection) }
    }

    // --- Filtered-line and panel-footer clear actions (web issue #92, ticket #35) ---

    /**
     * The merged date-range chip's ✕ (web issue #92): one chip, one ✕, one
     * date-range filter — both bounds reset together in a single refetch,
     * like the web's one batched state update (two separate clears would
     * fetch twice). Nothing set: a no-op.
     */
    fun clearFilterDates() {
        val state = _uiState.value
        if (state.filterFromDate == null && state.filterToDate == null) return
        changeFilters { it.copy(filterFromDate = null, filterToDate = null) }
    }

    /**
     * Clear all filters (the panel footer, web issue #92): resets the
     * panel filters only — the search box keeps its text — in a single
     * refetch. Nothing set: a no-op (the footer hides the button then).
     */
    fun clearPanelFilters() {
        if (!_uiState.value.filtersActive) return
        changeFilters(::panelFiltersCleared)
    }

    /**
     * Clear all (the filtered line, web issue #92): the panel filters
     * AND the search — input and debounced needle together, so no late
     * debounce can resurrect the query (the pending job is cancelled
     * first) — one tap back to a fully clean list, in a single refetch.
     */
    fun clearFiltersAndSearch() {
        val state = _uiState.value
        if (!state.filtersActive && state.search.isEmpty() && state.searchNeedle.isEmpty()) return
        searchDebounceJob?.cancel()
        _uiState.update { panelFiltersCleared(it).copy(search = "", searchNeedle = "") }
        reload()
    }

    /**
     * The search input updates instantly; the request needle is trimmed and
     * debounced (~300ms, like the web app), then refetches the first page
     * like any filter. An unchanged needle never refetches.
     */
    fun onSearchChange(value: String) {
        _uiState.update { it.copy(search = value) }
        searchDebounceJob?.cancel()
        val needle = value.trim()
        if (searchDebounceMillis <= 0) {
            applyNeedle(needle)
        } else {
            searchDebounceJob = viewModelScope.launch {
                delay(searchDebounceMillis)
                applyNeedle(needle)
            }
        }
    }

    /**
     * Fetch the next page when more rows remain. The keyset cursor is never
     * parsed — it goes back verbatim. A failed load-more never auto-retries;
     * the screen offers an explicit retry.
     */
    fun loadMore() {
        val state = _uiState.value
        if (state.nextCursor == null || state.loadingMore || state.loadMoreError != null) return
        val cursor = state.nextCursor
        val filters = currentFilters()
        val gen = generation
        viewModelScope.launch {
            _uiState.update { it.copy(loadingMore = true) }
            try {
                val page = transactions.fetchPage(filters, cursor = cursor)
                if (gen != generation) return@launch
                _uiState.update { current ->
                    // The backend's keyset cursor never returns overlapping
                    // pages; the id-set is a defensive guard against stale
                    // responses.
                    val seen = current.transactions.mapTo(HashSet()) { it.id }
                    current.copy(
                        transactions = current.transactions + page.items.filter { seen.add(it.id) },
                        nextCursor = page.next_cursor,
                        loadingMore = false,
                    )
                }
            } catch (_: Exception) {
                if (gen != generation) return@launch
                _uiState.update {
                    it.copy(loadingMore = false, loadMoreError = UiText.of(R.string.errors_transactions_load_more))
                }
            }
        }
    }

    fun retryLoadMore() {
        _uiState.update { it.copy(loadMoreError = null) }
        loadMore()
    }

    fun retry() {
        _uiState.update { it.copy(loading = true, loadError = null) }
        reload()
    }

    // --- Transaction form (ticket #20) ---

    fun openCreate() {
        _uiState.update { state ->
            val active = activeWallets(state.wallets)
            val spendable = spendableWallets(state.wallets)
            state.copy(
                modal = ModalState(
                    type = TransactionType.EXPENSE,
                    date = Dates.toApiDay(Dates.todayInRome()),
                    walletId = spendable.firstOrNull()?.id,
                    sourceWalletId = active.firstOrNull()?.id,
                    destinationWalletId = active.getOrNull(1)?.id ?: active.firstOrNull()?.id,

                ),
            )
        }
        refreshRecurringCosts()
        refreshRecurringIncomes()
    }

    fun openEdit(transaction: TransactionDto) {
        _uiState.update { state ->
            state.copy(
                modal = ModalState(
                    editing = transaction,
                    type = when (transaction.type) {
                        TransactionType.TRANSFER -> TransactionType.TRANSFER
                        TransactionType.INCOME -> TransactionType.INCOME
                        else -> TransactionType.EXPENSE
                    },
                    amount = transaction.amount,
                    date = transaction.date,
                    walletId = if (transaction.type == TransactionType.TRANSFER) null else transaction.wallet_id,
                    sourceWalletId = transaction.source_wallet_id,
                    destinationWalletId = transaction.destination_wallet_id,
                    categoryId = transaction.category_id,
                    recurringCostId = transaction.recurring_cost_id,
                    recurringIncomeId = transaction.recurring_income_id,
                    description = transaction.description.orEmpty(),
                    // The stored Geographic Location seeds the form's
                    // location and its Place reference (ADR-0005) — an edit
                    // shows what the row carries until the user changes it.
                    location = latLngFromWire(transaction.latitude, transaction.longitude),
                    place = placeFromWire(transaction.place_name, transaction.place_id),
                ),
            )
        }
        refreshRecurringCosts()
        refreshRecurringIncomes()
    }

    fun closeModal() {
        _uiState.update { it.copy(modal = null) }
    }

    fun onTypeChange(value: TransactionType) {
        if (value == TransactionType.OPENING_BALANCE) return
        updateModal { modal ->
            if (modal.isEditing || modal.fixedByMirror || modal.bundleKey != null) {
                modal
            } else {
                val active = activeWallets(_uiState.value.wallets)
                val spendable = spendableWallets(_uiState.value.wallets)
                when (value) {
                    TransactionType.TRANSFER -> modal.copy(
                        type = value,
                        sharedExpense = null,
                        categoryId = null,
                        recurringCostId = null,
                        recurringIncomeId = null,
                        sourceWalletId = modal.sourceWalletId ?: active.firstOrNull()?.id,
                        destinationWalletId = modal.destinationWalletId
                            ?: (active.getOrNull(1)?.id ?: active.firstOrNull()?.id),
                        error = null,
                    )
                    // No silent swap (ADR-0009): a Contact Wallet picked for
                    // an Expense stays selected, and Save flags it with the
                    // "Incomes can't be recorded on contact wallets." Field
                    // Error — ADR-0017's rule, enforced at Save.
                    TransactionType.INCOME -> modal.copy(
                        type = value,
                        sharedExpense = null,
                        walletId = modal.walletId ?: spendable.firstOrNull()?.id,
                        categoryId = null,
                        recurringCostId = null,
                        error = null,
                    )
                    TransactionType.EXPENSE -> modal.copy(
                        type = value,
                        categoryId = null,
                        recurringIncomeId = null,
                        error = null,
                    )
                    TransactionType.OPENING_BALANCE -> modal
                }
            }
        }
    }

    // A mirrored Draft's fixed fields (issue #93) ignore edits: the form
    // shows them disabled, and the server would refuse a change anyway.

    fun onAmountChange(value: String) =
        updateModal { if (it.fixedByMirror) it else it.copy(amount = value, error = null) }

    fun onDateChange(value: String) =
        updateModal { if (it.fixedByMirror) it else it.copy(date = value, error = null) }

    fun onWalletChange(walletId: Int) =
        updateModal { if (it.fixedByMirror) it else it.copy(walletId = walletId, error = null) }

    fun onSourceWalletChange(walletId: Int) = updateModal {
        if (it.fixedByMirror && it.mirrorOwnLeg != MirrorOwnLeg.SOURCE) {
            it
        } else {
            it.copy(sourceWalletId = walletId, error = null)
        }
    }

    fun onDestinationWalletChange(walletId: Int) = updateModal {
        if (it.fixedByMirror && it.mirrorOwnLeg != MirrorOwnLeg.DESTINATION) {
            it
        } else {
            it.copy(destinationWalletId = walletId, error = null)
        }
    }

    fun onCategoryChange(categoryId: Int?) = updateModal { it.copy(categoryId = categoryId, error = null) }

    /** The Expense form's Recurring Cost link pick (web issue #57): null =
     * no link (or, on an edit of a linked Expense, unlinking). */
    fun onRecurringCostChange(costId: Int?) =
        updateModal { it.copy(recurringCostId = costId, error = null) }

    /** The Income form's Recurring Income link pick (web issue #61), the
     * mirror: null = no link (or, on an edit of a linked Income, unlinking). */
    fun onRecurringIncomeChange(incomeId: Int?) =
        updateModal { it.copy(recurringIncomeId = incomeId, error = null) }

    fun onDescriptionChange(value: String) =
        updateModal { it.copy(description = value.take(DESCRIPTION_MAX_LENGTH), error = null) }

    // --- Split with others (issue #90, web #153) ---

    /** The "Split with others" switch: on, the form asks for a Shared
     * Expense — the paying Wallet becomes the picked one when it is my own
     * and active, else my first own Wallet; off, it is the Expense again.
     * Amount, date and Description survive either way. */
    fun onSharedExpenseToggle() = updateModal { modal ->
        when {
            // A bundle's form (issue #98) stays a Shared Expense.
            modal.bundleKey != null -> modal
            modal.sharedExpense != null -> modal.copy(sharedExpense = null, fieldErrors = emptyMap(), error = null)
            !modal.sharedExpenseOffered -> modal
            else -> {
                val own = payingWallets(_uiState.value.wallets)
                modal.copy(
                    sharedExpense = SharedExpenseState(),
                    walletId = modal.walletId?.takeIf { id -> own.any { it.id == id } } ?: own.firstOrNull()?.id,
                    fieldErrors = emptyMap(),
                    error = null,
                )
            }
        }
    }

    /** The "Me" box: whether my own Share is part of the Shared Expense. */
    fun onSharedExpenseIncludeMeChange(included: Boolean) = updateSharedExpense { it.copy(includeMe = included) }

    fun onSharedExpenseQueryChange(value: String) = updateSharedExpense { it.copy(query = value) }

    /** Add a Contact Wallet to the people; the search clears. */
    fun onSharedExpenseAdd(contactId: Int) {
        if (sharedExpenseContacts(_uiState.value.wallets).none { it.id == contactId }) return
        updateSharedExpense { it.copy(contactIds = it.contactIds + contactId, query = "") }
    }

    /** Enter in the search adds its first match, never saves the form. */
    fun onSharedExpenseAddFirstMatch() {
        _uiState.value.sharedExpenseView?.matches?.firstOrNull()?.let { onSharedExpenseAdd(it.id) }
    }

    fun onSharedExpenseRemove(contactId: Int) = updateSharedExpense { it.copy(contactIds = it.contactIds - contactId) }

    /** "Split": Equally (false) or By amount (true); the typed Shares and
     * the Me box are both kept across the switch (issue #91). */
    fun onSharedExpenseTypedChange(typed: Boolean) = updateSharedExpense { it.copy(typed = typed) }

    /** A Share typed By amount: [contactId] null = mine, which also says
     * whether I am one of the people (filled in = I am). */
    fun onSharedExpenseShareChange(contactId: Int?, value: String) = updateSharedExpense { sharedExpense ->
        if (contactId == null) {
            sharedExpense.copy(myTypedShare = value)
        } else {
            sharedExpense.copy(typedShares = sharedExpense.typedShares + (contactId to value))
        }
    }

    /** "Paid by": null = me, else one of my active Contact Wallets — then
     * the form asks only my own Share and its Category. Everything else
     * stays as it was left, for switching back. */
    fun onSharedExpensePayerChange(payerId: Int?) {
        if (payerId != null && sharedExpenseContacts(_uiState.value.wallets).none { it.id == payerId }) return
        updateSharedExpense { it.copy(payerId = payerId) }
    }

    /** My own Share while a Contact Wallet paid ("Your share (€)"). */
    fun onSharedExpenseOwnShareChange(value: String) = updateSharedExpense { it.copy(ownShare = value) }

    /**
     * Open the create form with "Split with others" on, pre-filled from
     * [start] (#98: the Assistant's Shared Expense bundle opens this form
     * after a refusal): typed Shares when `contactShares` is given, else the
     * equal split; a `paidByWalletId` makes that Contact Wallet the payer
     * with `amount` as my own Share. Inactive Wallets are left out — the
     * paying Wallet falls back to my first own one.
     */
    fun openSharedExpense(start: SharedExpenseDraft) {
        openCreate()
        val wallets = _uiState.value.wallets
        val own = payingWallets(wallets)
        val contacts = sharedExpenseContacts(wallets).map { it.id }.toSet()
        val people = start.contactWalletIds.filter { it in contacts }
        val contactPaid = start.paidByWalletId?.takeIf { it in contacts }
        val typedShares = start.contactShares?.let { shares ->
            start.contactWalletIds.zip(shares).filter { (id, _) -> id in contacts }.toMap()
        }
        updateModal { modal ->
            modal.copy(
                amount = if (contactPaid != null) "" else start.amount,
                date = start.date.ifBlank { modal.date },
                description = start.description.orEmpty(),
                walletId = start.walletId?.takeIf { id -> own.any { it.id == id } } ?: own.firstOrNull()?.id,
                categoryId = start.categoryId,
                sharedExpense = SharedExpenseState(
                    includeMe = start.includeMe,
                    contactIds = people.toSet(),
                    typed = typedShares != null,
                    myTypedShare = start.myShare.orEmpty(),
                    typedShares = typedShares.orEmpty(),
                    payerId = contactPaid,
                    ownShare = if (contactPaid != null) start.amount else "",
                ),
            )
        }
    }

    private fun updateSharedExpense(transform: (SharedExpenseState) -> SharedExpenseState) = updateModal { modal ->
        modal.sharedExpense?.let { modal.copy(sharedExpense = transform(it), error = null) } ?: modal
    }

    // --- Location (ticket #29) ---

    /**
     * A pick from the map picker: the position always lands, and a pick
     * that carries a Place sets it — a coordinates-only pick (free-map tap
     * or a Google bare-map tap) clears any stored Place (ADR-0005), the
     * name must always match the coordinates. The pick closes the picker
     * and clears a GPS failure line.
     */
    fun onLocationPick(picked: LatLng, pickedPlace: Place?) =
        updateModal {
            it.copy(
                location = picked,
                place = pickedPlace,
                showingPicker = false,
                gpsError = null,
            )
        }

    /** The map picker's Cancel: the form's location is left untouched. */
    fun onLocationPickerCancel() = updateModal { it.copy(showingPicker = false) }

    /** The "Add location"/"Change location" press: opens the map picker
     * dialog behind the provider seam (ADR-0004). */
    fun onOpenLocationPicker() = updateModal { it.copy(showingPicker = true) }

    /**
     * Remove the location from the form: its Place goes with it (ADR-0005 —
     * a Place never survives without coordinates). On a new Transaction the
     * removal also opts the session out of the GPS prefill (web issue #25):
     * the first-save prompt must not silently re-attach a position the
     * user opted out of.
     */
    fun onRemoveLocation() {
        updateModal {
            it.copy(
                location = null,
                place = null,
                showingPicker = false,
                gpsError = null,
            )
        }
    }

    /**
     * The "Use my location" press: asks for the location permission when
     * it is not granted yet, then attaches the current position — a
     * coordinates-only pick that clears any stored Place (ADR-0005). While
     * the lookup runs the button reads "Locating…"; a denial, timeout, or
     * unavailable fix surfaces as the inline failure message, with the map
     * picker still one tap away.
     */
    fun onUseMyLocation() {
        val modal = _uiState.value.modal ?: return
        if (modal.locating || modal.busy) return
        updateModal { it.copy(locating = true, gpsError = null) }
        viewModelScope.launch {
            val granted = ensureLocationPermission()
            val position = if (granted) location.currentPosition() else null
            updateModal { current ->
                if (position == null) {
                    // Denied, timed out, or unavailable: say so instead of
                    // failing silently (the web form's exact copy).
                    current.copy(locating = false, gpsError = GPS_ERROR_TEXT)
                } else {
                    current.copy(
                        locating = false,
                        location = position,
                        // GPS is coordinates-only: any stored Place is stale
                        // the moment the coordinates move (ADR-0005).
                        place = null,
                        showingPicker = false,
                        gpsError = null,
                    )
                }
            }
        }
    }

    /**
     * The screen's answer to the system location-permission prompt (the
     * modal's `requestingLocationPermission` flag raised it): completes the
     * pending request so the waiting GPS flow continues with the answer.
     */
    fun onLocationPermissionResult(granted: Boolean) {
        pendingLocationPermission?.let { request ->
            pendingLocationPermission = null
            request.complete(granted)
        }
        updateModal { it.copy(requestingLocationPermission = false) }
    }

    /** Ask the platform for the location permission when it is not granted
     * yet: raises the modal's prompt flag for the screen and suspends until
     * the answer arrives. A second caller while a prompt is already up
     * waits on the same request — one system dialog at a time. */
    private suspend fun ensureLocationPermission(): Boolean {
        if (location.permissionGranted()) return true
        val pending = pendingLocationPermission
        if (pending != null) return pending.await()
        val request = CompletableDeferred<Boolean>()
        pendingLocationPermission = request
        updateModal { it.copy(requestingLocationPermission = true) }
        try {
            return request.await()
        } finally {
            if (pendingLocationPermission === request) pendingLocationPermission = null
        }
    }

    /**
     * GPS prefill (web parity): when a new Transaction form opens and the
     * device already holds the location permission, prefill the location
     * from the current position so recording takes one tap. No prompt is
     * raised here — the browser never prompts either; it only prompts on
     * the first save. A user-chosen or user-removed location is never
     * overwritten by a pending prefill.
     */

    // --- Inline entity creation (ADR-0013, ticket #21) ---

    /**
     * A "New wallet…" pick from a Wallet select (the form must be open and
     * creating — the Wallet fields freeze while editing): stack the create
     * form on the Transaction form, with the eligibility lock the originating
     * field applies. The draft stays untouched until the create form's save
     * reports the new Wallet back.
     */
    fun onWalletAdd(target: WalletFieldTarget) {
        _uiState.update { state ->
            val modal = state.modal
            if (modal == null || modal.isEditing || modal.busy) return@update state
            if (state.walletCreate != null || state.categoryCreate != null) return@update state
            state.copy(
                walletCreate = WalletCreateState(
                    target = target,
                    allowedTypes = walletCreateAllowedTypes(modal.type, target),
                    modal = WalletModalState(),
                ),
            )
        }
    }

    fun onWalletCreateNameChange(value: String) =
        updateWalletCreate { it.copy(name = value, error = null) }

    fun onWalletCreateTypeChange(value: WalletType) = updateWalletCreate {
        if (value == WalletType.CONTACT) {
            // A Contact wallet starts at €0: drop any drafted amount.
            it.copy(type = value, openingBalance = "", error = null)
        } else {
            it.copy(type = value, error = null)
        }
    }

    fun onWalletCreateOpeningBalanceChange(value: String) =
        updateWalletCreate { it.copy(openingBalance = value, error = null) }

    /** Cancel only the inline form: the Transaction draft stays as it was. */
    fun cancelWalletCreate() {
        _uiState.update { it.copy(walletCreate = null) }
    }

    /**
     * Confirm the inline "New wallet…" form: the Wallet is created for real
     * through the same endpoint the Wallets screen uses (ADR-0014), appended
     * to the form's list, and auto-selected into the exact field whose
     * sentinel was picked — the Transaction draft's other fields untouched,
     * so the form can be submitted immediately.
     */
    fun submitWalletCreate() {
        val create = _uiState.value.walletCreate ?: return
        val modal = create.modal
        if (modal.busy) return
        // Submit-and-validate (ADR-0009): the shared Wallet validator.
        val fieldErrors = validateWalletForm(modal)
        updateWalletCreate { it.copy(fieldErrors = fieldErrors) }
        if (fieldErrors.isNotEmpty()) return
        val openingBalance = walletOpeningBalanceToSend(modal)
        val target = create.target
        viewModelScope.launch {
            updateWalletCreate { it.copy(submitting = true, error = null) }
            try {
                val created = wallets.createWallet(modal.name.trim(), modal.type, openingBalance)
                _uiState.update { state ->
                    val transactionModal = state.modal?.let { form ->
                        when (target) {
                            WalletFieldTarget.WALLET -> form.copy(walletId = created.id)
                            WalletFieldTarget.SOURCE -> form.copy(sourceWalletId = created.id)
                            WalletFieldTarget.DESTINATION -> form.copy(destinationWalletId = created.id)
                        }
                    }
                    state.copy(
                        wallets = state.wallets + created,
                        modal = transactionModal ?: state.modal,
                        walletCreate = null,
                    )
                }
            } catch (error: ApiException) {
                updateWalletCreate {
                    it.copy(
                        submitting = false,
                        error = apiErrorMessage(
                            error,
                            UiText.of(R.string.errors_wallets_conflict),
                            UiText.of(R.string.errors_wallets_create),
                        ),
                    )
                }
            } catch (_: Exception) {
                updateWalletCreate { it.copy(submitting = false, error = UiText.of(R.string.errors_wallets_create)) }
            }
        }
    }

    /**
     * A "New category…" pick from the Category select (an Expense or Income
     * form — a Transfer never carries one): stack the create form on the
     * Transaction form, its type locked to the form's current type.
     */
    fun onCategoryAdd() {
        _uiState.update { state ->
            val modal = state.modal
            if (modal == null || modal.isTransfer || modal.busy) return@update state
            if (state.categoryCreate != null || state.walletCreate != null) return@update state
            val locked = when (modal.type) {
                TransactionType.INCOME -> CategoryType.INCOME
                else -> CategoryType.EXPENSE
            }
            state.copy(
                categoryCreate = CategoryCreateState(
                    lockedType = locked,
                    modal = CategoryModalState(type = locked),
                ),
            )
        }
    }

    fun onCategoryCreateNameChange(value: String) =
        updateCategoryCreate { it.copy(name = value, error = null) }

    fun onCategoryCreateIconChange(value: String) =
        updateCategoryCreate { it.copy(icon = value, error = null) }

    fun onCategoryCreateColorChange(value: String) =
        updateCategoryCreate { it.copy(color = value, error = null) }

    /** Cancel only the inline form: the Transaction draft stays as it was. */
    fun cancelCategoryCreate() {
        _uiState.update { it.copy(categoryCreate = null) }
    }

    /**
     * Confirm the inline "New category…" form: the Category is created for
     * real through the same endpoint the Categories screen uses (ADR-0014),
     * appended to the form's list, and auto-selected into the Category
     * field — the Transaction draft's other fields untouched.
     */
    fun submitCategoryCreate() {
        val create = _uiState.value.categoryCreate ?: return
        val modal = create.modal
        if (modal.busy) return
        // Submit-and-validate (ADR-0009): the shared Category validator.
        val fieldErrors = validateCategoryForm(modal)
        updateCategoryCreate { it.copy(fieldErrors = fieldErrors) }
        if (fieldErrors.isNotEmpty()) return
        val lockedType = create.lockedType
        viewModelScope.launch {
            updateCategoryCreate { it.copy(submitting = true, error = null) }
            try {
                val created = categories.createCategory(
                    modal.name.trim(),
                    lockedType,
                    modal.icon,
                    modal.color,
                )
                _uiState.update { state ->
                    state.copy(
                        categories = state.categories + created,
                        modal = state.modal?.copy(categoryId = created.id),
                        categoryCreate = null,
                    )
                }
            } catch (error: ApiException) {
                updateCategoryCreate {
                    it.copy(
                        submitting = false,
                        error = apiErrorMessage(
                            error,
                            UiText.of(R.string.errors_categories_conflict),
                            UiText.of(R.string.errors_categories_create),
                        ),
                    )
                }
            } catch (_: Exception) {
                updateCategoryCreate { it.copy(submitting = false, error = UiText.of(R.string.errors_categories_create)) }
            }
        }
    }

    /**
     * Export the ledger exactly as the filters and the search show it
     * (US 7.3, ticket #28): the whole matching set — not just the visible
     * page — fetched through the gateway and handed to the screen as a
     * pending `exportFile`. The screen's two Export to Excel buttons — the
     * filtered chips line and the filter panel's footer (web issue #92,
     * ticket #35) — are the web's only entry points; the header no longer
     * carries one. One press, one request: a press while one is
     * already in flight is ignored, and a press supersedes a file the
     * screen has not yet shared. A failure surfaces as the export error
     * line with the web's copy; the ledger itself is untouched (a GET
     * never bumps the data version, ADR-0002).
     */
    fun export() {
        if (_uiState.value.exporting) return
        val filters = currentFilters()
        viewModelScope.launch {
            // The in-flight guard, checked again under the launch: on a
            // confined Main dispatcher two taps in the same frame could
            // both pass the check above before the state lands.
            if (_uiState.value.exporting) return@launch
            _uiState.update { it.copy(exporting = true, exportError = null, exportFile = null) }
            try {
                val file = transactions.export(filters)
                _uiState.update { it.copy(exporting = false, exportFile = file) }
            } catch (error: ApiException) {
                _uiState.update {
                    it.copy(
                        exporting = false,
                        exportError = apiErrorMessage(
                            error,
                            UiText.of(R.string.errors_transactions_export),
                            UiText.of(R.string.errors_transactions_export),
                        ),
                    )
                }
            } catch (_: Exception) {
                _uiState.update { it.copy(exporting = false, exportError = UiText.of(R.string.errors_transactions_export)) }
            }
        }
    }

    /** The screen shared (or failed to share) the pending export: clear it
     * so the same file can never leave the app twice. */
    fun onExportHandled() {
        _uiState.update { it.copy(exportFile = null) }
    }

    /** A client-side failure while saving or sharing the fetched file (the
     * export request itself succeeded): surface it as the export error
     * line, the same place a failed request reports. */
    fun onExportError(message: UiText) {
        _uiState.update { it.copy(exportError = message) }
    }

    // --- Draft Transactions (ADR-0036 in the web repo, ticket #67) ---

    /**
     * Approve, the one tap: the atomic endpoint judges the Draft as it
     * stands, creates the Transaction and removes the Draft in one request.
     * The row goes at once on success, and the write's data-version bump
     * reloads the ledger, which now shows the Transaction.
     */
    fun approveDraft(draft: DraftTransactionDto) {
        if (draft.isChange) return approveDraftChange(draft)
        _uiState.update { it.copy(draftError = null) }
        viewModelScope.launch {
            try {
                val saved = drafts.approve(draft.id)
                onDraftApproved(draft, saved)
            } catch (error: ApiException) {
                // 422: the rules reject the Draft as it stands — a missing
                // field, a frozen Wallet, a Category of the wrong type. The
                // form opens pre-filled with the rule in its banner, and its
                // Save goes back through Approve.
                if (error.status == 422) {
                    openDraftForm(draft, draftApproveRuleMessage(draft, error))
                } else {
                    onDraftApproveFailed()
                }
            } catch (_: Exception) {
                onDraftApproveFailed()
            }
        }
    }

    /**
     * Approve of a correction or a removal (issue #95, web #158): it changes
     * or removes a Transaction I already have, so it goes as it stands
     * through `approve-change` and no form opens. The row goes, and the
     * write's data-version bump reloads the ledger; a refusal (a frozen
     * Wallet) is said under the block by its rule, and the refetch puts back
     * whatever is still pending.
     */
    private fun approveDraftChange(draft: DraftTransactionDto) {
        _uiState.update { it.copy(draftError = null) }
        viewModelScope.launch {
            try {
                val changed = drafts.approveChange(draft.id)
                _uiState.update { state ->
                    state.copy(
                        drafts = state.drafts.filterNot { it.id == draft.id },
                        savedWarning = if (changed.any { it.warning }) {
                            UiText.of(R.string.transactions_saved_cash_negative)
                        } else {
                            null
                        },
                    )
                }
            } catch (error: Exception) {
                _uiState.update { it.copy(draftError = error.ruleMessageOr(DRAFT_APPROVE_ERROR)) }
                refreshDrafts()
            }
        }
    }

    /**
     * Edit: the same pre-filled form, opened directly — no request first,
     * no message; its Save goes through Approve all the same.
     */
    fun editDraft(draft: DraftTransactionDto) {
        // A correction or a removal (issue #95) has no Edit.
        if (!draft.offersEdit) return
        _uiState.update { it.copy(draftError = null) }
        openDraftForm(draft, error = null)
    }

    /**
     * Discard: the row goes at once — a Draft has no history, so there is
     * nothing to undo and no reason to wait — and the request follows; its
     * success bumps the data version like any write (ADR-0002). A failure
     * puts the row back where it was, with a message.
     */
    fun discardDraft(draft: DraftTransactionDto) {
        // A mirrored Draft has no Discard (issue #93): the block offers none,
        // and the server would refuse it (`draft.no_discard`).
        if (!draft.offersDiscard) return
        _uiState.update { state ->
            state.copy(draftError = null, drafts = state.drafts.filterNot { it.id == draft.id })
        }
        viewModelScope.launch {
            try {
                drafts.discard(draft.id)
            } catch (error: Exception) {
                _uiState.update { state ->
                    state.copy(
                        // A refusal that names its rule says it (a mirrored
                        // Draft has no Discard: `draft.no_discard`).
                        draftError = error.ruleMessageOr(DRAFT_DISCARD_ERROR),
                        drafts = if (state.drafts.any { it.id == draft.id }) {
                            state.drafts
                        } else {
                            (state.drafts + draft).sortedBy { it.id }
                        },
                    )
                }
            }
        }
    }

    // --- A Shared Expense the Assistant wrote, one card (issue #98, web #161) ---

    /** The card's "Paid with" pick. */
    fun onBundleWalletChange(key: String, walletId: Int?) = updateBundle(key) {
        it.copy(walletTouched = true, walletId = walletId)
    }

    /** The card's Category pick: null = Uncategorized. */
    fun onBundleCategoryChange(key: String, categoryId: Int?) = updateBundle(key) {
        it.copy(categoryTouched = true, categoryId = categoryId)
    }

    /**
     * The card's Approve: the bundle whole, with the Wallet and Category
     * chosen once — every Transaction or none. A missing paying Wallet is a
     * Field Error on the card (ADR-0009). A refusal by a rule (a person still
     * to choose, a Frozen Wallet) opens the Shared Expense form pre-filled
     * from the lines and the card's choices, the rule in its banner, its Save
     * going back through this Approve; any other failure stays on the card.
     */
    fun approveBundle(key: String) {
        val card = bundleCard(key) ?: return
        if (card.approving) return
        if (card.asksWallet && card.walletId == null) {
            updateBundle(key) { it.copy(walletError = UiText.of(R.string.field_error_wallet), error = null) }
            return
        }
        val choices = BundleApproval.Choices(if (card.asksWallet) card.walletId else null, card.categoryId)
        updateBundle(key) { it.copy(walletError = null, error = null, approving = true) }
        _uiState.update { it.copy(draftError = null) }
        viewModelScope.launch {
            try {
                onBundleWritten(key, drafts.approveBundle(key, choices))
            } catch (error: ApiException) {
                updateBundle(key) { it.copy(approving = false) }
                if (error.status == 422) {
                    openBundleForm(card, choices, error.ruleMessage() ?: UiText.of(R.string.drafts_bundle_complete))
                } else {
                    updateBundle(key) { it.copy(error = error.ruleMessageOr(DRAFT_APPROVE_ERROR)) }
                }
            } catch (_: Exception) {
                updateBundle(key) { it.copy(approving = false, error = DRAFT_APPROVE_ERROR) }
            }
        }
    }

    /** Discard of a bundle: every line goes at once with one request, no
     * Undo; a failure puts them back with a message. */
    fun discardBundle(key: String) {
        val lines = _uiState.value.drafts.filter { it.sharedExpenseKey == key }
        if (lines.isEmpty()) return
        _uiState.update { state ->
            state.copy(draftError = null, drafts = state.drafts.filterNot { it.sharedExpenseKey == key })
        }
        viewModelScope.launch {
            try {
                drafts.discardBundle(key)
                _uiState.update { it.copy(bundleEdits = it.bundleEdits - key) }
            } catch (error: Exception) {
                _uiState.update { state ->
                    state.copy(
                        draftError = error.ruleMessageOr(DRAFT_DISCARD_ERROR),
                        drafts = (state.drafts.filterNot { it.sharedExpenseKey == key } + lines).sortedBy { it.id },
                    )
                }
            }
        }
    }

    /** The Shared Expense form opened on a refused bundle: the lines read
     * back, the card's choices over theirs. */
    private fun openBundleForm(card: DraftBundleCard, choices: BundleApproval.Choices, message: UiText) {
        val read = sharedExpenseStartOf(card.lines, sharedExpenseContacts(_uiState.value.wallets))
        openSharedExpense(
            read.copy(
                walletId = choices.walletId ?: read.walletId,
                categoryId = choices.categoryId ?: read.categoryId,
            ),
        )
        updateModal { it.copy(bundleKey = card.key, error = message) }
    }

    /** The bundle form's Save: the bundle Approve with the form's whole
     * Shared Expense, so the Drafts go in the same step. */
    private fun approveBundleFromForm(modal: ModalState, key: String, sharedExpense: SharedExpenseState) {
        val draft = sharedExpenseDraftOf(modal, sharedExpense, _uiState.value.wallets)
        viewModelScope.launch {
            updateModal { it.copy(submitting = true, error = null) }
            try {
                onBundleWritten(key, drafts.approveBundle(key, BundleApproval.Form(draft)))
            } catch (error: ApiException) {
                val fallback = UiText.of(R.string.errors_shared_expense_save)
                updateModal { it.copy(submitting = false, error = apiErrorMessage(error, fallback, fallback)) }
            } catch (_: Exception) {
                updateModal { it.copy(submitting = false, error = UiText.of(R.string.errors_shared_expense_save)) }
            }
        }
    }

    /** The bundle became Transactions: its lines go at once (the write's
     * data-version bump reloads the ledger and the Drafts), any form
     * closes, and the save's Cash warning shows. */
    private fun onBundleWritten(key: String, result: SharedExpenseResultDto) {
        _uiState.update { state ->
            state.copy(
                drafts = state.drafts.filterNot { it.sharedExpenseKey == key },
                bundleEdits = state.bundleEdits - key,
                modal = null,
                savedWarning = if (result.warning) UiText.of(R.string.transactions_saved_cash_negative) else null,
            )
        }
    }

    private fun bundleCard(key: String): DraftBundleCard? =
        _uiState.value.draftItems.filterIsInstance<DraftItem.Bundle>().find { it.card.key == key }?.card

    private fun updateBundle(key: String, transform: (BundleEdit) -> BundleEdit) {
        _uiState.update { state ->
            state.copy(bundleEdits = state.bundleEdits + (key to transform(state.bundleEdits[key] ?: BundleEdit())))
        }
    }

    /**
     * The Transaction form pre-filled from a Draft (the web form's seed
     * rules): the create form, type and Wallets choosable, each field the
     * Draft caught filled in. A missing date stays empty for a Field Error
     * to point at — never silently today; a missing type starts as an
     * Expense; a Wallet the Draft did not catch, or one that is frozen or
     * gone, falls back to the new form's default, like the web's.
     */
    private fun openDraftForm(draft: DraftTransactionDto, error: UiText?) {
        val type = when (draft.type) {
            TransactionType.INCOME -> TransactionType.INCOME
            TransactionType.TRANSFER -> TransactionType.TRANSFER
            else -> TransactionType.EXPENSE
        }
        val transfer = type == TransactionType.TRANSFER
        _uiState.update { state ->
            val active = activeWallets(state.wallets)
            val offered = { id: Int? -> id?.takeIf { wanted -> active.any { it.id == wanted } } }
            val ownDefault = spendableWallets(state.wallets).firstOrNull()?.id
            // A mirrored Draft (issue #93) keeps the other person's Contact
            // Wallet as sent; the leg left to me starts on a Wallet of my own.
            val form = if (draft.isMirror) {
                ModalState(
                    approving = draft,
                    type = type,
                    amount = draft.amount.orEmpty(),
                    date = draft.date.orEmpty(),
                    walletId = if (transfer) null else draft.wallet_id,
                    sourceWalletId = when {
                        !transfer -> null
                        draft.mirrorOwnLeg == MirrorOwnLeg.SOURCE -> offered(draft.source_wallet_id) ?: ownDefault
                        else -> draft.source_wallet_id
                    },
                    destinationWalletId = when {
                        !transfer -> null
                        draft.mirrorOwnLeg == MirrorOwnLeg.DESTINATION ->
                            offered(draft.destination_wallet_id) ?: ownDefault
                        else -> draft.destination_wallet_id
                    },
                    categoryId = if (transfer) null else draft.category_id,
                    recurringCostId = draft.recurring_cost_id,
                    recurringIncomeId = draft.recurring_income_id,
                    description = draft.description.orEmpty(),
                    error = error,
                    // Edit opens with no banner, but says what is left to do.
                    hint = if (error == null) mirrorLeftToDo(draft) else null,
                )
            } else ModalState(
                approving = draft,
                type = type,
                amount = draft.amount.orEmpty(),
                date = draft.date.orEmpty(),
                walletId = if (transfer) {
                    null
                } else {
                    offered(draft.wallet_id) ?: spendableWallets(state.wallets).firstOrNull()?.id
                },
                sourceWalletId = if (transfer) {
                    offered(draft.source_wallet_id) ?: active.firstOrNull()?.id
                } else {
                    null
                },
                destinationWalletId = if (transfer) {
                    offered(draft.destination_wallet_id)
                        ?: (active.getOrNull(1)?.id ?: active.firstOrNull()?.id)
                } else {
                    null
                },
                categoryId = if (transfer) null else draft.category_id,
                recurringCostId = draft.recurring_cost_id,
                recurringIncomeId = draft.recurring_income_id,
                description = draft.description.orEmpty(),
                error = error,
            )
            // A rejected Approve (error set) reveals the Field Errors on what
            // the Draft is missing at once, beside the rule banner; Edit opens
            // clean, and the user's own Save reveals them.
            state.copy(
                modal = if (error != null) form.copy(fieldErrors = validateTransactionForm(form, state.wallets)) else form,
            )
        }
        refreshRecurringCosts()
        refreshRecurringIncomes()
    }

    /** A Draft became a Transaction: its row goes at once (the write's
     * data-version bump reloads the ledger and the Drafts anyway), the form
     * closes, and the save's Cash warning shows. */
    private fun onDraftApproved(draft: DraftTransactionDto, saved: TransactionDto) {
        _uiState.update { state ->
            state.copy(
                drafts = state.drafts.filterNot { it.id == draft.id },
                modal = null,
                savedWarning = savedWarningOf(saved),
            )
        }
    }

    /** Any other Approve failure — the Draft approved or discarded from
     * another device (403), the network — leaves a message on the block and
     * refetches the Drafts, so a Draft that is gone leaves with it. */
    private fun onDraftApproveFailed() {
        _uiState.update { it.copy(draftError = DRAFT_APPROVE_ERROR) }
        refreshDrafts()
    }

    /** The pre-filled form's Save: Approve with the edited fields. A rule
     * error keeps the form open with its message, the Draft in place. */
    private fun approveFromForm(modal: ModalState) {
        val draft = modal.approving ?: return
        viewModelScope.launch {
            updateModal { it.copy(submitting = true, error = null) }
            try {
                val saved = drafts.approve(draft.id, draftOf(modal, _uiState.value.wallets))
                onDraftApproved(draft, saved)
            } catch (error: ApiException) {
                updateModal {
                    it.copy(
                        submitting = false,
                        error = if (error.status == 422) {
                            draftApproveRuleMessage(draft, error)
                        } else {
                            DRAFT_APPROVE_ERROR
                        },
                    )
                }
            } catch (_: Exception) {
                updateModal { it.copy(submitting = false, error = DRAFT_APPROVE_ERROR) }
            }
        }
    }

    /**
     * Save, submit-and-validate (ADR-0009): the form is judged first. Any
     * Field Error is revealed under its field and nothing is written; a
     * valid form clears them and saves exactly as before — Approve for a
     * Draft's form, the update for an edit, else the create.
     */
    fun submit() {
        val modal = _uiState.value.modal ?: return
        if (!modal.canSave) return
        val sharedExpense = modal.sharedExpense
        val fieldErrors = if (sharedExpense != null) {
            validateSharedExpenseForm(modal, sharedExpense, _uiState.value.wallets)
        } else {
            validateTransactionForm(modal, _uiState.value.wallets)
        }
        updateModal { it.copy(fieldErrors = fieldErrors) }
        if (fieldErrors.isNotEmpty()) return
        when {
            sharedExpense != null && modal.bundleKey != null -> approveBundleFromForm(modal, modal.bundleKey, sharedExpense)
            sharedExpense != null -> createSharedExpense(modal, sharedExpense)
            modal.approving != null -> approveFromForm(modal)
            modal.isEditing -> update(modal)
            else -> create()
        }
    }

    /** Delete at once — no confirm step (web #113, ticket #58): the row
     * this form holds enters the shell's Undo stack as the replay payload
     * (the delete answers only the Cash warning, never the row), and the
     * warning still surfaces as the banner. */
    fun onDeleteTap() {
        val modal = _uiState.value.modal ?: return
        val transaction = modal.editing ?: return
        if (modal.busy) return
        viewModelScope.launch {
            updateModal { it.copy(deleting = true, error = null) }
            try {
                val result = transactions.deleteTransaction(transaction.id)
                undoSink.pushDeleted(DeletedEntity.Transaction(transaction))
                _uiState.update { state ->
                    state.copy(
                        modal = null,
                        savedWarning = if (result.warning) {
                            UiText.of(R.string.transactions_deleted_cash_negative)
                        } else {
                            null
                        },
                    )
                }
            } catch (error: ApiException) {
                updateModal {
                    it.copy(
                        deleting = false,
                        error = apiErrorMessage(
                            error,
                            UiText.of(R.string.errors_transactions_conflict),
                            UiText.of(R.string.errors_transactions_delete),
                        ),
                    )
                }
            } catch (_: Exception) {
                updateModal {
                    it.copy(
                        deleting = false,
                        error = UiText.of(R.string.errors_transactions_delete),
                    )
                }
            }
        }
    }

    private fun create() {
        viewModelScope.launch {
            updateModal { it.copy(submitting = true, error = null) }
            val modal = _uiState.value.modal ?: return@launch
            try {
                val saved = transactions.createTransaction(draftOf(modal, _uiState.value.wallets))
                _uiState.update { state ->
                    state.copy(
                        modal = null,
                        savedWarning = savedWarningOf(saved),
                    )
                }
            } catch (error: ApiException) {
                updateModal {
                    it.copy(
                        submitting = false,
                        error = apiErrorMessage(
                            error,
                            UiText.of(R.string.errors_transactions_conflict),
                            UiText.of(R.string.errors_transactions_create),
                        ),
                    )
                }
            } catch (_: Exception) {
                updateModal { it.copy(submitting = false, error = UiText.of(R.string.errors_transactions_create)) }
            }
        }
    }

    /** Save with the switch on: one `POST /shared-expenses`, which writes
     * ordinary Transactions — the ledger and Balances follow through the
     * data version bump (ADR-0002); a refused rule is said by its code
     * (#89) in the form banner. */
    private fun createSharedExpense(modal: ModalState, sharedExpense: SharedExpenseState) {
        val draft = sharedExpenseDraftOf(modal, sharedExpense, _uiState.value.wallets)
        viewModelScope.launch {
            updateModal { it.copy(submitting = true, error = null) }
            try {
                val result = transactions.createSharedExpense(draft)
                _uiState.update { state ->
                    state.copy(
                        modal = null,
                        savedWarning = if (result.warning) UiText.of(R.string.transactions_saved_cash_negative) else null,
                    )
                }
            } catch (error: ApiException) {
                val fallback = UiText.of(R.string.errors_shared_expense_save)
                updateModal { it.copy(submitting = false, error = apiErrorMessage(error, fallback, fallback)) }
            } catch (_: Exception) {
                updateModal { it.copy(submitting = false, error = UiText.of(R.string.errors_shared_expense_save)) }
            }
        }
    }

    private fun update(modal: ModalState) {
        val transaction = modal.editing ?: return
        viewModelScope.launch {
            updateModal { it.copy(submitting = true, error = null) }
            try {
                val saved = transactions.updateTransaction(transaction.id, draftOf(modal, _uiState.value.wallets))
                _uiState.update { state ->
                    state.copy(
                        modal = null,
                        savedWarning = savedWarningOf(saved),
                    )
                }
            } catch (error: ApiException) {
                updateModal {
                    it.copy(
                        submitting = false,
                        error = apiErrorMessage(
                            error,
                            UiText.of(R.string.errors_transactions_conflict),
                            UiText.of(R.string.errors_transactions_save),
                        ),
                    )
                }
            } catch (_: Exception) {
                updateModal { it.copy(submitting = false, error = UiText.of(R.string.errors_transactions_save)) }
            }
        }
    }

    private fun draftOf(modal: ModalState, wallets: List<WalletDto>): TransactionDraft {
        val source = modal.sourceWalletId?.let { id -> wallets.find { it.id == id } }
        val destination = modal.destinationWalletId?.let { id -> wallets.find { it.id == id } }
        return TransactionDraft(
            type = modal.type,
            // The tolerant Amount Input (ADR-0009) sends the parsed value —
            // "17,5" reaches the API as "17.5" — never the typed text. Only
            // a validated form gets here, so the amount always parses.
            amount = parseAmountInput(modal.amount)!!.toPlainString(),
            date = modal.date,
            walletId = if (modal.isTransfer) null else modal.walletId,
            sourceWalletId = if (modal.isTransfer) modal.sourceWalletId else null,
            destinationWalletId = if (modal.isTransfer) modal.destinationWalletId else null,
            categoryId = if (modal.isTransfer) null else modal.categoryId,
            // A picked link rides only where the form may carry it — an
            // Expense on a Recurring Cost, an Income on a Recurring Income,
            // and a Transfer only on the qualifying pair and direction (web
            // issue #99 / ADR-0027: source = Contact Wallet receives a
            // Recurring Income, destination = Contact Wallet pays a
            // Recurring Cost) — so a stale pick (a pair changed after the
            // pick) can never ride along to the API. The type reset drops a
            // pick, and this guard keeps a stray one off the wire; a link
            // change is a PATCH key the form sends only when the pick
            // actually changed (the stored pin must survive a mere
            // amount/date edit).
            recurringCostId = when {
                modal.type == TransactionType.EXPENSE -> modal.recurringCostId
                modal.type == TransactionType.TRANSFER &&
                    transferCostLinkQualifies(source, destination) -> modal.recurringCostId
                else -> null
            },
            recurringCostTouched = modal.recurringCostId != modal.editing?.recurring_cost_id,
            recurringIncomeId = when {
                modal.type == TransactionType.INCOME -> modal.recurringIncomeId
                modal.type == TransactionType.TRANSFER &&
                    transferIncomeLinkQualifies(source, destination) -> modal.recurringIncomeId
                else -> null
            },
            recurringIncomeTouched = modal.recurringIncomeId != modal.editing?.recurring_income_id,
            description = modal.description.trim().ifEmpty { null },
            // The form's location rides as-is; the Place only ever travels with
            // coordinates — a locationless form clears the place keys on the
            // wire (ADR-0005: a Place without coordinates is outside the
            // model).
            location = modal.location,
            place = modal.place.takeIf { modal.location != null },
        )
    }

    /** The post-write Cash negative-balance banner of a save (ticket #20). */
    private fun savedWarningOf(saved: TransactionDto): UiText? =
        if (saved.warning) UiText.of(R.string.transactions_saved_cash_negative) else null

    /** A refused Approve's banner: a mirrored Draft (issue #93, web #156)
     * says the rule by its code, else what is left to do — pick my own
     * Wallet, or for one with no own leg, my Category; any other Draft says
     * the ledger's message, as the Transaction form does. */
    private fun draftApproveRuleMessage(draft: DraftTransactionDto, error: ApiException): UiText =
        if (draft.isMirror) {
            error.ruleMessage() ?: mirrorLeftToDo(draft)
        } else {
            approveRuleMessage(error)
        }

    /** What a mirrored Draft leaves to me (issue #94): my own Wallet, or
     * for a Share (no own leg), my Category. */
    private fun mirrorLeftToDo(draft: DraftTransactionDto): UiText = UiText.of(
        if (draft.mirrorOwnLeg == null) R.string.drafts_mirror_pick_category else R.string.drafts_mirror_pick_wallet,
    )

    /** The message a 422 from Approve carries: the rule its code names
     * (web #152), else the backend's `detail` through the error catalogue,
     * else the shared validation copy. */
    private fun approveRuleMessage(error: ApiException): UiText =
        error.ruleMessage() ?: error.detail?.let(::serverMessage) ?: UiText.of(R.string.errors_check_fields)

    /** The panel filters reset to "all" (web issue #92's taxonomy, plus
     * the type since web issue #136) — wallet, type, category (a Category
     * or Uncategorized), from-date, to-date, recurring. The search is
     * separate and untouched here: the panel footer's Clear all filters
     * clears exactly these, and the filtered line's Clear all clears the
     * search on top. */
    private fun panelFiltersCleared(state: UiState): UiState = state.copy(
        filterWalletId = null,
        filterFromDate = null,
        filterToDate = null,
        filterCategory = CategoryFilter.All,
        filterType = null,
        filterRecurring = null,
    )

    private fun changeFilters(transform: (UiState) -> UiState) {
        _uiState.update(transform)
        reload()
    }

    private fun updateModal(transform: (ModalState) -> ModalState) {
        _uiState.update { state ->
            state.modal?.let { state.copy(modal = transform(it)) } ?: state
        }
    }

    private fun updateWalletCreate(transform: (WalletModalState) -> WalletModalState) {
        _uiState.update { state ->
            state.walletCreate?.let { state.copy(walletCreate = it.copy(modal = transform(it.modal))) } ?: state
        }
    }

    private fun updateCategoryCreate(transform: (CategoryModalState) -> CategoryModalState) {
        _uiState.update { state ->
            state.categoryCreate?.let {
                state.copy(categoryCreate = it.copy(modal = transform(it.modal)))
            } ?: state
        }
    }

    private fun applyNeedle(needle: String) {
        if (needle == _uiState.value.searchNeedle) return
        _uiState.update { it.copy(searchNeedle = needle) }
        reload()
    }

    private fun currentFilters(): TransactionFilters {
        val state = _uiState.value
        val recurring = state.filterRecurring
        return TransactionFilters(
            walletId = state.filterWalletId,
            category = state.filterCategory,
            type = state.filterType,
            fromDate = state.filterFromDate,
            toDate = state.filterToDate,
            // The single pick travels under its kind's own key — a cost and
            // an income that share an id can never be confused, and at most
            // one key is ever on the wire (web issue #86).
            recurringCostId = if (recurring?.kind == RecurringFilterKind.COST) recurring.id else null,
            recurringIncomeId = if (recurring?.kind == RecurringFilterKind.INCOME) recurring.id else null,
            q = state.searchNeedle.ifEmpty { null },
        )
    }

    /**
     * Fetch the first page with the current filters and search applied,
     * together with the wallets and categories the rows and the filter bar
     * render from (one request set, like the web app's Promise.all). A
     * failed background refetch keeps the held data on screen (ADR-0002); a
     * failure with nothing to show surfaces the error.
     */
    private fun reload() {
        generation++
        val filters = currentFilters()
        val gen = generation
        _uiState.update { it.copy(loadingMore = false, loadMoreError = null) }
        viewModelScope.launch {
            try {
                val (loadedWallets, loadedCategories, page) = coroutineScope {
                    val walletsDeferred = async { wallets.fetchWallets() }
                    val categoriesDeferred = async { categories.fetchCategories() }
                    val pageDeferred = async { transactions.fetchPage(filters) }
                    Triple(walletsDeferred.await(), categoriesDeferred.await(), pageDeferred.await())
                }
                if (gen != generation) return@launch
                _uiState.update { state ->
                    state.copy(
                        wallets = loadedWallets,
                        categories = loadedCategories,
                        transactions = page.items,
                        nextCursor = page.next_cursor,
                        loadingMore = false,
                        loadMoreError = null,
                        loadError = null,
                        loading = false,
                        // The unfiltered, unsearched fetch is the truth about
                        // the ledger: only when it returns nothing is the
                        // ledger truly empty (and the search bar hidden).
                        ledgerEmpty = if (!filters.active && filters.q == null) {
                            page.items.isEmpty()
                        } else {
                            state.ledgerEmpty
                        },
                    )
                }
            } catch (_: Exception) {
                if (gen != generation) return@launch
                _uiState.update { state ->
                    // A failure before anything loaded surfaces the error; a
                    // failed background refetch keeps the held data (the
                    // `loading` flag tells the two apart).
                    if (state.loading) {
                        state.copy(loading = false, loadError = UiText.of(R.string.errors_transactions_load))
                    } else {
                        state.copy(loading = false)
                    }
                }
            }
            // The Recurring definitions ride on every reload (ADR-0002):
            // the filter bar's select and the form pickers list them, so a
            // definition created, edited, skipped, or deleted anywhere
            // reaches both without reopening anything — never the other way
            // around, an optional fetch failure is not a ledger error.
            refreshRecurringCosts()
            refreshRecurringIncomes()
            refreshDrafts()
        }
    }

    /**
     * The pinned Drafts (ADR-0036), fetched on every reload: the Assistant
     * writes them from any tab or device, and any write bumps the data
     * version (ADR-0002). Optional like the Recurring lists — a failed fetch
     * keeps the held Drafts and never becomes a ledger error.
     */
    private fun refreshDrafts() {
        viewModelScope.launch {
            try {
                val loaded = drafts.fetchDrafts()
                _uiState.update { it.copy(drafts = loaded) }
            } catch (_: Exception) {
                // The block keeps its held Drafts.
            }
        }
    }

    /**
     * The Recurring Cost definitions the filter bar's Recurring select and
     * the Expense form's link picker list (web issues #86/#57), fetched on
     * every reload — so a definition created, edited, skipped, or deleted
     * anywhere reaches both without reopening anything. The list is
     * optional: a failed fetch silently keeps the held definitions (an
     * empty or stale picker never blocks the ledger), unlike the
     * wallets/categories the screen itself renders from.
     */
    private fun refreshRecurringCosts() {
        viewModelScope.launch {
            try {
                val loaded = recurringCosts.fetchRecurringCosts()
                _uiState.update { it.copy(recurringCosts = loaded) }
            } catch (_: Exception) {
                // The picker keeps its held definitions.
            }
        }
    }

    /** The Recurring Income definitions the filter bar's Recurring select
     * and the Income form's link picker list (web issues #86/#61), the
     * mirror of the cost side: fetched on every reload; a failed fetch
     * silently keeps the held definitions. */
    private fun refreshRecurringIncomes() {
        viewModelScope.launch {
            try {
                val loaded = recurringIncomes.fetchRecurringIncomes()
                _uiState.update { it.copy(recurringIncomes = loaded) }
            } catch (_: Exception) {
                // The picker keeps its held definitions.
            }
        }
    }

    companion object {
        /** The web app's ~300ms debounce for the search needle. */
        const val SEARCH_DEBOUNCE_MILLIS = 300L

        /** A failed Approve that is not a rule error (the web's copy). */
        val DRAFT_APPROVE_ERROR: UiText = UiText.of(R.string.errors_drafts_approve)

        /** A failed Discard (the web's copy). */
        val DRAFT_DISCARD_ERROR: UiText = UiText.of(R.string.errors_drafts_discard)

        /** The Description field's cap (CONTEXT.md: up to 500 characters). */
        const val DESCRIPTION_MAX_LENGTH = 500

        /** The inline GPS failure line (the web form's exact copy): a
         * denied, timed-out, or unavailable fix — the map picker stays one
         * tap away. */
        val GPS_ERROR_TEXT: UiText =
            UiText.of(R.string.errors_transactions_gps)
    }
}
