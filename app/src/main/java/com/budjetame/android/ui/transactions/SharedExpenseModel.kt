package com.budjetame.android.ui.transactions

import com.budjetame.android.R
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.api.WalletType
import com.budjetame.android.data.transaction.SharedExpenseDraft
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
 * "Add someone…" search; with #91 (web #154) the split mode and the typed
 * Shares, and who paid. Every field survives the others' changes: switching
 * Equally ↔ By amount keeps the typed Shares, and "Paid by" back to me finds
 * the full form as it was left.
 */
data class SplitState(
    /** The Me box of the equal split; By amount reads [myTypedShare]. */
    val includeMe: Boolean = true,
    /** The added Contact Wallets; the form lists them in wallet order. */
    val contactIds: Set<Int> = emptySet(),
    val query: String = "",
    /** "By amount": each Share typed instead of the equal split. */
    val typed: Boolean = false,
    /** My Share as typed By amount — I am one of the people exactly when
     * it is filled in. */
    val myTypedShare: String = "",
    /** Each added person's Share as typed, by Contact Wallet id. */
    val typedShares: Map<Int, String> = emptyMap(),
    /** The Contact Wallet that paid, null = I paid. */
    val payerId: Int? = null,
    /** My own Share when a Contact Wallet paid ("Your share (€)"), kept
     * apart from the amount so switching back finds the total as typed. */
    val ownShare: String = "",
) {
    /** Whether I am one of the people: the Me box, or By amount a Share of
     * mine typed. */
    val forMe: Boolean get() = if (typed) myTypedShare.isNotBlank() else includeMe
}

/** One added person: their Contact Wallet, their equal Share (null while
 * the amount gives no split: empty, invalid, or too small for a cent each,
 * and always By amount), and their Share as typed By amount. */
data class SplitPerson(val wallet: WalletDto, val share: BigDecimal?, val typedShare: String = "")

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
    /** "By amount" (#91): the Shares are typed one by one. */
    val typed: Boolean = false,
    /** My Share as typed By amount. */
    val myTypedShare: String = "",
    /** By amount, the amount minus the typed Shares — negative when they
     * go over; null unless the amount and every typed Share (mine when
     * filled in, each added person's) are valid amounts. */
    val leftToAssign: BigDecimal? = null,
    /** The "Paid by" options after Me: every active Contact Wallet. */
    val payers: List<WalletDto> = emptyList(),
    /** The Contact Wallet that paid, null = I paid. */
    val payer: WalletDto? = null,
    /** My own Share while a Contact Wallet paid, as typed. */
    val ownShare: String = "",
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

/** The added people, in wallet order — the form's, the server's order. */
fun splitPeople(split: SplitState, wallets: List<WalletDto>): List<WalletDto> =
    splitContacts(wallets).filter { it.id in split.contactIds }

/** The Contact Wallet that paid, while it is still an active one. */
fun splitPayer(split: SplitState, wallets: List<WalletDto>): WalletDto? =
    split.payerId?.let { id -> splitContacts(wallets).find { it.id == id } }

/**
 * The typed Shares in the form's order — mine first while filled in, then
 * each added person's — as integer cents, null for one that is not an
 * amount above zero (an added person with nothing typed included).
 */
fun typedShareCents(split: SplitState, wallets: List<WalletDto>): List<Long?> {
    val texts = (if (split.forMe) listOf(split.myTypedShare) else emptyList()) +
        splitPeople(split, wallets).map { split.typedShares[it.id].orEmpty() }
    return texts.map { text -> parseAmountInput(text)?.let(::amountCents) }
}

/** The split part of the form for [split], or what it shows. */
fun splitView(
    form: TransactionsViewModel.ModalState,
    split: SplitState,
    wallets: List<WalletDto>,
    rows: List<TransactionDto>,
): SplitView {
    val contacts = splitContacts(wallets)
    val people = splitPeople(split, wallets)
    val forMe = split.forMe
    val totalCents = parseAmountInput(form.amount)?.let(::amountCents)
    val shares = totalCents
        ?.takeIf { !split.typed }
        ?.let { splitEqually(it, people.size + if (forMe) 1 else 0) }
        ?.map { BigDecimal.valueOf(it, 2) }
    val contactShares = shares?.drop(if (forMe) 1 else 0)
    val typedCents = typedShareCents(split, wallets)
    val leftToAssign = if (split.typed && totalCents != null && typedCents.none { it == null }) {
        BigDecimal.valueOf(totalCents - typedCents.sumOf { it!! }, 2)
    } else {
        null
    }
    return SplitView(
        payingWallets = payingWallets(wallets),
        contacts = contacts,
        includeMe = forMe,
        myShare = if (forMe) shares?.first() else null,
        people = people.mapIndexed { index, wallet ->
            SplitPerson(wallet, contactShares?.get(index), split.typedShares[wallet.id].orEmpty())
        },
        suggestions = suggestedContacts(contacts, recentShareContacts(rows, contacts), split.contactIds),
        matches = matchingContacts(contacts, split.query, split.contactIds),
        query = split.query,
        typed = split.typed,
        myTypedShare = split.myTypedShare,
        leftToAssign = leftToAssign,
        payers = contacts,
        payer = splitPayer(split, wallets),
        ownShare = split.ownShare,
    )
}

/**
 * What Save sends for a valid form (web `input()`): a Contact Wallet that
 * paid → my own Share on it; I paid → the total, the paying Wallet and the
 * people in wallet order (the leftover cents' and the typed Shares' order),
 * plus By amount my Share (while filled in) and each person's.
 */
fun sharedExpenseDraftOf(
    form: TransactionsViewModel.ModalState,
    split: SplitState,
    wallets: List<WalletDto>,
): SharedExpenseDraft {
    val description = form.description.trim().ifEmpty { null }
    splitPayer(split, wallets)?.let { payer ->
        return SharedExpenseDraft(
            date = form.date,
            amount = parseAmountInput(split.ownShare)!!.toPlainString(),
            description = description,
            walletId = null,
            categoryId = form.categoryId,
            contactWalletIds = emptyList(),
            includeMe = true,
            paidByWalletId = payer.id,
        )
    }
    val people = splitPeople(split, wallets)
    return SharedExpenseDraft(
        date = form.date,
        amount = parseAmountInput(form.amount)!!.toPlainString(),
        description = description,
        walletId = form.walletId,
        categoryId = form.categoryId,
        contactWalletIds = people.map { it.id },
        includeMe = split.forMe,
        myShare = if (split.typed && split.forMe) parseAmountInput(split.myTypedShare)!!.toPlainString() else null,
        contactShares = if (split.typed) {
            people.map { parseAmountInput(split.typedShares[it.id].orEmpty())!!.toPlainString() }
        } else {
            null
        },
    )
}

/**
 * Submit-and-validate for a Shared Expense (ADR-0009, the web
 * SharedExpenseForm's `validate()`). A Contact Wallet that paid: the date
 * and my own Share only. I paid: the amount, the date, a paying Wallet of my
 * own, and at least one person; equally, an amount that cannot give
 * everyone a cent is the amount's error; By amount, every Share an amount
 * above zero, summing exactly to the amount.
 */
fun validateSharedExpenseForm(
    form: TransactionsViewModel.ModalState,
    split: SplitState,
    wallets: List<WalletDto>,
): FieldErrors = buildMap {
    if (form.date.isBlank()) put(TransactionFields.DATE, UiText.of(R.string.field_error_date_empty))
    if (splitPayer(split, wallets) != null) {
        amountFieldError(split.ownShare)?.let { put(TransactionFields.AMOUNT, it) }
        return@buildMap
    }
    val people = splitPeople(split, wallets).size
    val amountError = amountFieldError(form.amount)
    val totalCents = parseAmountInput(form.amount)?.let(::amountCents)
    if (amountError != null) {
        put(TransactionFields.AMOUNT, amountError)
    } else if (!split.typed && people > 0 && totalCents != null) {
        if (splitEqually(totalCents, people + if (split.forMe) 1 else 0) == null) {
            put(TransactionFields.AMOUNT, UiText.of(R.string.field_error_shared_expense_too_small))
        }
    }
    if (payingWallets(wallets).none { it.id == form.walletId }) {
        put(TransactionFields.WALLET, UiText.of(R.string.field_error_wallet))
    }
    val typedCents = typedShareCents(split, wallets)
    val typedSum = typedCents.sumOf { it ?: 0L }
    when {
        people == 0 -> put(TransactionFields.PEOPLE, UiText.of(R.string.field_error_shared_expense_contacts))
        split.typed && typedCents.any { it == null } ->
            put(TransactionFields.PEOPLE, UiText.of(R.string.field_error_shared_expense_share_invalid))
        split.typed && totalCents != null && typedSum != totalCents -> put(
            TransactionFields.PEOPLE,
            UiText.of(
                R.string.field_error_shared_expense_shares_sum,
                UiText.Euros(BigDecimal.valueOf(typedSum, 2).toPlainString()),
                UiText.Euros(BigDecimal.valueOf(totalCents, 2).toPlainString()),
            ),
        )
    }
}
