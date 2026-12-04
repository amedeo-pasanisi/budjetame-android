package com.budjetame.android.ui.transactions

import com.budjetame.android.R
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.api.WalletType
import com.budjetame.android.ui.common.FieldErrors
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.ui.common.amountFieldError
import com.budjetame.android.ui.common.parseAmountInput
import java.math.BigDecimal
import java.math.RoundingMode

/*
 * "Split with others" (issue #90, web #153): the Transaction form's switch
 * on a new Expense that turns it into a Shared Expense. Amount, date,
 * Description, the paying Wallet (the form's `walletId`) and my Share's
 * Category (the form's `categoryId`) are the Transaction form's own
 * fields, so what was typed survives toggling; [SplitState] holds only what
 * the split adds. Ported from the web's SharedExpenseForm.tsx and
 * sharedExpenses.ts.
 */

/**
 * What the switch adds to the form while it is on: whether I am one of the
 * people the Expense was for, the Contact Wallets it was also for, and the
 * "Add someone…" search. #91 (typed Shares, a Contact Wallet that paid)
 * adds its mode, typed Shares and payer here.
 */
data class SplitState(
    val includeMe: Boolean = true,
    /** The added Contact Wallets; the form lists them in wallet order. */
    val contactIds: Set<Int> = emptySet(),
    val query: String = "",
)

/** One added person: their Contact Wallet and their Share, null while the
 * amount gives no split (empty, invalid, or too small for a cent each). */
data class SplitPerson(val wallet: WalletDto, val share: BigDecimal?)

/** What the split part of the form shows, derived from the form and the
 * screen's Wallets and ledger rows. */
data class SplitView(
    /** My own active Wallets, the "Paid with" options. */
    val payingWallets: List<WalletDto>,
    /** Every active Contact Wallet, in wallet order: none = the picker is
     * replaced by the "no Contact wallet yet" line. */
    val contacts: List<WalletDto>,
    val includeMe: Boolean,
    /** My Share; null when I am not included or there is no split. */
    val myShare: BigDecimal?,
    /** The added people, in wallet order — the form's order. */
    val people: List<SplitPerson>,
    /** Up to [MAX_SUGGESTIONS] one-tap people while nothing is typed. */
    val suggestions: List<WalletDto>,
    /** The not-yet-added Contact Wallets whose name holds the query. */
    val matches: List<WalletDto>,
    val query: String,
)

/** How many people the "For" picker suggests before anything is typed. */
const val MAX_SUGGESTIONS = 5

/** My own Wallets a Shared Expense may be paid with: active, not Contact. */
fun payingWallets(wallets: List<WalletDto>): List<WalletDto> = spendableWallets(wallets)

/** The Contact Wallets a Shared Expense may be split with: active ones. */
fun splitContacts(wallets: List<WalletDto>): List<WalletDto> =
    activeWallets(wallets).filter { it.type == WalletType.CONTACT }

/**
 * The equal split in integer cents among [people] — the server's own rule,
 * repeated so the form can show the Shares before Save: each floored to
 * the cent, the leftover cents one each in the form's order (me first when
 * included, then the people in wallet order). Null when the amount cannot
 * give everyone a cent.
 */
fun splitEqually(cents: Long, people: Int): List<Long>? {
    if (people <= 0 || cents < people) return null
    val base = cents / people
    val rest = cents % people
    return List(people) { index -> base + if (index < rest) 1 else 0 }
}

/** A parsed amount as integer cents, the one place the form rounds. */
fun amountCents(amount: BigDecimal): Long = amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong()

/**
 * The Contact Wallets the ledger shows I shared an expense with, latest
 * first, each once (web `recentShareContacts`): a Share's Transfer names
 * who it was for, an Expense on a Contact Wallet who paid. A Transfer typed
 * by hand is no sharing. Read from the rows the screen already holds.
 */
fun recentShareContacts(rows: List<TransactionDto>, contacts: List<WalletDto>): List<Int> {
    val contactIds = contacts.map { it.id }.toSet()
    val latestFirst = rows.sortedWith(compareByDescending<TransactionDto> { it.date }.thenByDescending { it.id })
    return latestFirst.mapNotNull { row ->
        when (row.type) {
            TransactionType.TRANSFER -> row.destination_wallet_id.takeIf { row.is_share }
            TransactionType.EXPENSE -> row.wallet_id
            else -> null
        }
    }.filter { it in contactIds }.distinct()
}

/** The picker's suggestions: the recent people first, then the other
 * Contact Wallets in wallet order, leaving out who is in already. */
fun suggestedContacts(contacts: List<WalletDto>, recentIds: List<Int>, chosen: Set<Int>): List<WalletDto> {
    val free = contacts.filterNot { it.id in chosen }
    val recent = recentIds.mapNotNull { id -> free.find { it.id == id } }
    return (recent + free.filterNot { it in recent }).take(MAX_SUGGESTIONS)
}

/** The not-yet-added Contact Wallets whose name holds [query], ignoring
 * case; empty for a blank query. */
fun matchingContacts(contacts: List<WalletDto>, query: String, chosen: Set<Int>): List<WalletDto> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    return contacts.filter { it.id !in chosen && it.name.contains(needle, ignoreCase = true) }
}

/** The split part of the form for [split], or what it shows. */
fun splitView(
    form: TransactionsViewModel.ModalState,
    split: SplitState,
    wallets: List<WalletDto>,
    rows: List<TransactionDto>,
): SplitView {
    val contacts = splitContacts(wallets)
    val people = contacts.filter { it.id in split.contactIds }
    val shares = parseAmountInput(form.amount)
        ?.takeIf { it.signum() > 0 }
        ?.let { splitEqually(amountCents(it), people.size + if (split.includeMe) 1 else 0) }
        ?.map { BigDecimal.valueOf(it, 2) }
    val contactShares = shares?.drop(if (split.includeMe) 1 else 0)
    return SplitView(
        payingWallets = payingWallets(wallets),
        contacts = contacts,
        includeMe = split.includeMe,
        myShare = if (split.includeMe) shares?.first() else null,
        people = people.mapIndexed { index, wallet -> SplitPerson(wallet, contactShares?.get(index)) },
        suggestions = suggestedContacts(contacts, recentShareContacts(rows, contacts), split.contactIds),
        matches = matchingContacts(contacts, split.query, split.contactIds),
        query = split.query,
    )
}

/**
 * Submit-and-validate for a Shared Expense (ADR-0009, the web
 * SharedExpenseForm's `validate()`): the amount, the date, a paying Wallet
 * of my own, and at least one person; an amount that cannot give everyone
 * a cent is the amount's error.
 */
fun validateSharedExpenseForm(
    form: TransactionsViewModel.ModalState,
    split: SplitState,
    wallets: List<WalletDto>,
): FieldErrors = buildMap {
    val people = splitContacts(wallets).count { it.id in split.contactIds }
    val amountError = amountFieldError(form.amount)
    if (amountError != null) {
        put(TransactionFields.AMOUNT, amountError)
    } else if (people > 0) {
        val cents = amountCents(parseAmountInput(form.amount)!!)
        if (splitEqually(cents, people + if (split.includeMe) 1 else 0) == null) {
            put(TransactionFields.AMOUNT, UiText.of(R.string.field_error_shared_expense_too_small))
        }
    }
    if (form.date.isBlank()) put(TransactionFields.DATE, UiText.of(R.string.field_error_date_empty))
    if (payingWallets(wallets).none { it.id == form.walletId }) {
        put(TransactionFields.WALLET, UiText.of(R.string.field_error_wallet))
    }
    if (people == 0) put(TransactionFields.PEOPLE, UiText.of(R.string.field_error_shared_expense_contacts))
}
