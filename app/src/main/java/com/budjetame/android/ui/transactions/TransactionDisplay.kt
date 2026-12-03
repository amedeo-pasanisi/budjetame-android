package com.budjetame.android.ui.transactions

import com.budjetame.android.R
import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.transaction.CategoryFilter
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.util.Money
import java.util.Locale

/**
 * Presentation-only logic for the ledger rows and the filter chrome
 * (ticket #19, web issue #92 / ticket #35), ported from the web app's
 * transactions.ts + TransactionsScreen: the description-led row title, the
 * signed amount, the frozen-wallet read-only determination (the edit/delete
 * entry points ticket #20 wires honor it), the filter options' labels, and
 * the filtered chips line's chips.
 */

/** Expense/Income show signs; a Transfer and an Opening Balance never do. */
fun signedAmount(transaction: TransactionDto, locale: Locale = Locale.US): String {
    val amount = Money.formatEuros(transaction.amount, locale)
    return when (transaction.type) {
        TransactionType.EXPENSE -> "-$amount"
        TransactionType.INCOME -> "+$amount"
        else -> amount
    }
}

/** The Description as display text: trimmed, or null when missing or blank —
 * a whitespace-only Description counts as blank (CONTEXT.md). */
fun descriptionText(description: String?): String? {
    val trimmed = description?.trim().orEmpty()
    return trimmed.ifEmpty { null }
}

/**
 * The ledger row's bold identifying line: an Opening Balance keeps its fixed
 * label; otherwise the Category leads (it implies the type) — an Expense
 * with no Category is labeled "Uncategorized" (ticket #19) — then the whole
 * Description, falling back to the type word only when neither exists.
 */
fun transactionTitle(transaction: TransactionDto, categoryName: String?): UiText {
    if (transaction.type == TransactionType.OPENING_BALANCE) return UiText.of(R.string.transactions_opening_balance)
    val description = descriptionText(transaction.description)
    val lead: UiText? = when {
        categoryName != null -> UiText.Raw(categoryName)
        transaction.type == TransactionType.EXPENSE -> UiText.of(R.string.common_uncategorized)
        else -> null
    }
    return when {
        lead != null && description != null -> UiText.of(R.string.transactions_joined, lead, description)
        lead != null -> lead
        description != null -> UiText.Raw(description)
        else -> rowTypeWord(transaction.type)
    }
}

/** The type word a row falls back to: Expense, Income, else Transfer. */
private fun rowTypeWord(type: TransactionType): UiText = UiText.of(
    when (type) {
        TransactionType.EXPENSE -> R.string.transactions_type_expense
        TransactionType.INCOME -> R.string.transactions_type_income
        else -> R.string.transactions_type_transfer
    },
)

fun hasLocation(transaction: TransactionDto): Boolean =
    transaction.latitude != null && transaction.longitude != null

/**
 * The ledger subtitle's location suffix (web issue #91): a Transaction
 * with coordinates appends a pin after `date · wallet` — bare when the
 * location has no Place (Leaflet taps, GPS and imports attach coordinates
 * alone), reading ` · 📍 <place_name>` when it carries one (the name is
 * the anchor, ADR-0005). A whitespace-only name counts as none
 * (CONTEXT.md), and null means no location at all (the subtitle then
 * ends at the wallet label).
 */
fun locationSuffix(transaction: TransactionDto): String? {
    if (!hasLocation(transaction)) return null
    val placeName = transaction.place_name?.trim().orEmpty()
    return if (placeName.isEmpty()) " · 📍" else " · 📍 $placeName"
}

/**
 * True when the Transaction sits on a Frozen Wallet and is therefore
 * read-only. A Transfer is frozen when either leg is frozen — a Wallet can
 * freeze after the Transfer exists, so the check must cover both legs. An
 * unknown Wallet counts as frozen (no entry points into absent data).
 */
fun isOnFrozenWallet(transaction: TransactionDto, wallets: List<WalletDto>): Boolean {
    if (transaction.type == TransactionType.TRANSFER) {
        val source = wallets.find { it.id == transaction.source_wallet_id }
        val destination = wallets.find { it.id == transaction.destination_wallet_id }
        return source == null || source.frozen || destination == null || destination.frozen
    }
    val wallet = wallets.find { it.id == transaction.wallet_id }
    return wallet == null || wallet.frozen
}

/**
 * Whether the row offers the edit/delete entry points (ticket #20 wires
 * them): an Opening Balance never does, and neither does a Transaction on a
 * frozen Wallet — including either leg of a Transfer.
 */
fun isEditable(transaction: TransactionDto, wallets: List<WalletDto>): Boolean =
    transaction.type != TransactionType.OPENING_BALANCE && !isOnFrozenWallet(transaction, wallets)

/**
 * The filtered line's chip keys (web issue #92, ticket #35; the type since
 * web issue #136): the panel filters collapse into at most five chips —
 * the date range's From and To merge into one, and Uncategorized is the
 * Category chip — and each key routes its chip's ✕ to the single filter
 * (or the date pair) it clears.
 */
enum class FilterChipKey { WALLET, TYPE, CATEGORY, DATES, RECURRING }

/** The Type filter's options (web issue #136), in the order the panel
 * lists them — all four Transaction types. */
val LEDGER_FILTER_TYPES: List<TransactionType> = listOf(
    TransactionType.EXPENSE,
    TransactionType.INCOME,
    TransactionType.TRANSFER,
    TransactionType.OPENING_BALANCE,
)

/** A Type filter option's label, the Type chip's too (web issue #136). */
fun ledgerTypeFilterLabel(type: TransactionType): UiText = UiText.of(
    when (type) {
        TransactionType.EXPENSE -> R.string.transactions_filter_type_expense
        TransactionType.INCOME -> R.string.transactions_filter_type_income
        TransactionType.TRANSFER -> R.string.transactions_filter_type_transfer
        TransactionType.OPENING_BALANCE -> R.string.transactions_filter_type_opening_balance
    },
)

/**
 * The Category filter's collapsed field text: "Uncategorized" for its own
 * entry (web issue #136), the picked Category's option label, else "All
 * categories" — also for a held pick the loaded list does not know.
 */
fun categoryFilterFieldLabel(state: TransactionsViewModel.UiState): UiText {
    val allCategories = UiText.of(R.string.transactions_filter_all_categories)
    return when (val choice = state.filterCategory) {
        CategoryFilter.All -> allCategories
        CategoryFilter.Uncategorized -> UiText.of(R.string.common_uncategorized)
        is CategoryFilter.One -> state.categories.find { it.id == choice.categoryId }
            ?.let { UiText.Raw(categoryFilterLabel(it.name, it.icon)) }
            ?: allCategories
    }
}

/** One filtered-line chip: which filter it stands for and its label. */
data class FilterChipSpec(val key: FilterChipKey, val label: UiText)

/**
 * The merged date chip's label (web issue #92): "From X" and "To Y"
 * alone, "X – Y" when both bounds are set (one chip, one ✕, one
 * date-range filter), null when neither is. The dates are the filter's
 * raw API-day strings, exactly as the web renders its date inputs'
 * values.
 */
fun filterDateChipLabel(fromDate: String?, toDate: String?): UiText? = when {
    fromDate != null && toDate != null -> UiText.Raw("$fromDate – $toDate")
    fromDate != null -> UiText.of(R.string.transactions_filter_date_from, fromDate)
    toDate != null -> UiText.of(R.string.transactions_filter_date_to, toDate)
    else -> null
}

/**
 * The filtered chips line's chips (web issue #92, ticket #35), in the
 * web's order — wallet, type, category (a Category or Uncategorized), the
 * merged date range, the recurring definition — labelled with the plain
 * names read from the already-loaded lists (the balance/frozen marks
 * belong to the panel options). A set filter whose entity the lists do
 * not know (still loading, or vanished) shows no chip — the line's
 * visibility is the panel filters' own count, like the web.
 */
fun activeFilterChips(state: TransactionsViewModel.UiState): List<FilterChipSpec> = buildList {
    state.filterWalletId?.let { id ->
        state.wallets.find { it.id == id }?.name?.let { name ->
            add(FilterChipSpec(FilterChipKey.WALLET, UiText.Raw(name)))
        }
    }
    // The Type chip (web issue #136) needs no lookup: its label is copy.
    state.filterType?.let { type ->
        add(FilterChipSpec(FilterChipKey.TYPE, ledgerTypeFilterLabel(type)))
    }
    when (val choice = state.filterCategory) {
        CategoryFilter.All -> Unit
        // Uncategorized is the Category chip too (web issue #136), under
        // the word the dashboard pie uses for the same rows.
        CategoryFilter.Uncategorized ->
            add(FilterChipSpec(FilterChipKey.CATEGORY, UiText.of(R.string.common_uncategorized)))
        is CategoryFilter.One ->
            state.categories.find { it.id == choice.categoryId }?.name?.let { name ->
                add(FilterChipSpec(FilterChipKey.CATEGORY, UiText.Raw(name)))
            }
    }
    filterDateChipLabel(state.filterFromDate, state.filterToDate)?.let { label ->
        add(FilterChipSpec(FilterChipKey.DATES, label))
    }
    state.filterRecurring?.let { selection ->
        // Each kind resolves against its own list — a Recurring Cost and a
        // Recurring Income may share a name — the same lookup the
        // recurring select's collapsed field does.
        val name = when (selection.kind) {
            RecurringFilterKind.COST -> state.recurringCosts.find { it.id == selection.id }?.name
            RecurringFilterKind.INCOME -> state.recurringIncomes.find { it.id == selection.id }?.name
        }
        if (name != null) add(FilterChipSpec(FilterChipKey.RECURRING, UiText.Raw(name)))
    }
}

/** The Wallet name for a row's subtitle; unknown → "Frozen wallet" (the web app). */
fun walletName(wallets: List<WalletDto>, walletId: Int?): UiText =
    walletId?.let { id -> wallets.find { it.id == id }?.name }?.let { UiText.Raw(it) }
        ?: UiText.of(R.string.transactions_frozen_wallet)

/** The row's wallet line: "Source → Destination" for a Transfer, else the Wallet. */
fun walletLabel(transaction: TransactionDto, wallets: List<WalletDto>): UiText =
    if (transaction.type == TransactionType.TRANSFER) {
        UiText.of(
            R.string.transactions_transfer_legs,
            walletName(wallets, transaction.source_wallet_id),
            walletName(wallets, transaction.destination_wallet_id),
        )
    } else {
        walletName(wallets, transaction.wallet_id)
    }

/** A Wallet option in the filter bar: "Name · Frozen (€balance)" — the
 * "· Frozen" mark is the filter bar's promise to include frozen wallets. */
fun walletFilterLabel(wallet: WalletDto, locale: Locale = Locale.US): UiText {
    val balance = Money.formatEuros(wallet.balance, locale)
    return if (wallet.frozen) {
        UiText.of(R.string.transactions_wallet_option_frozen, wallet.name, balance)
    } else {
        UiText.Raw("${wallet.name} ($balance)")
    }
}

/** A Category option in the filter bar: the icon leads when set. */
fun categoryFilterLabel(name: String, icon: String?): String =
    if (icon.isNullOrBlank()) name else "$icon $name"

/**
 * The Recurring filter's collapsed field text (web issue #86): "All
 * transactions" when no definition is picked — the web select's first
 * option — else the picked definition's name, resolved against the list of
 * its own kind (a Recurring Cost and a Recurring Income may share a name).
 * A pick whose definition is gone from the refreshed lists reads empty
 * (the pick itself is kept, like the web's held select value, until the
 * user clears it).
 */
fun recurringFilterLabel(
    selection: RecurringFilter?,
    costs: List<RecurringCostDto>,
    incomes: List<RecurringIncomeDto>,
): UiText {
    if (selection == null) return UiText.of(R.string.transactions_filter_all_transactions)
    // Each kind resolves against its own list: the two DTO types share no
    // common id-holding interface, so the lookup branches by kind.
    return UiText.Raw(
        when (selection.kind) {
            RecurringFilterKind.COST -> costs.find { it.id == selection.id }?.name
            RecurringFilterKind.INCOME -> incomes.find { it.id == selection.id }?.name
        } ?: "",
    )
}
