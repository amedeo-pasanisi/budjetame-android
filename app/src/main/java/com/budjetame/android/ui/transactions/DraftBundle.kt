package com.budjetame.android.ui.transactions

import com.budjetame.android.data.api.DraftBundleKind
import com.budjetame.android.data.api.DraftTransactionDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.api.WalletType
import com.budjetame.android.data.transaction.SharedExpenseDraft
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.ui.common.parseAmountInput
import java.math.BigDecimal

/*
 * A Shared Expense the Assistant wrote (issue #98, web #161, CONTEXT.md):
 * the Draft Transactions a Shared Expense would write — my Share as an
 * Expense and a Transfer to each Contact Wallet, or one Expense on the
 * Contact Wallet that paid — sharing a `bundle_key` with `bundle_kind`
 * `shared_expense`. They show as one card in the pinned Drafts block, asking
 * once for the paying Wallet and my Category, with one Approve and one
 * Discard for the whole. Ported from the web's draftTransactions.ts,
 * sharedExpenses.ts and DraftBundleCard.tsx.
 */

/** What the Drafts block lists, in the order the Drafts came: a row per
 * Draft, but one card per Shared Expense, where its first line was. */
sealed interface DraftItem {
    data class Row(val draft: DraftTransactionDto) : DraftItem
    data class Bundle(val card: DraftBundleCard) : DraftItem
}

/** What the card holds beyond its lines: the choices once touched, its
 * Field Error, its refusal and whether its Approve is in flight. */
data class BundleEdit(
    val walletTouched: Boolean = false,
    val walletId: Int? = null,
    val categoryTouched: Boolean = false,
    val categoryId: Int? = null,
    val walletError: UiText? = null,
    val error: UiText? = null,
    val approving: Boolean = false,
)

/** One card: the bundle's lines in the order they were written, who paid,
 * and the choices it asks for. */
data class DraftBundleCard(
    val key: String,
    val lines: List<DraftTransactionDto>,
    /** The Contact Wallet that paid; null when I did. */
    val payer: WalletDto?,
    /** My own active Wallets, the "Paid with" options. */
    val payingWallets: List<WalletDto>,
    val walletId: Int?,
    val categoryId: Int?,
    val walletError: UiText? = null,
    val error: UiText? = null,
    val approving: Boolean = false,
) {
    /** The paying Wallet is asked only when I paid. */
    val asksWallet: Boolean get() = payer == null

    /** My Category is asked only when there is an Expense line. */
    val asksCategory: Boolean get() = lines.any { it.type != TransactionType.TRANSFER }

    val first: DraftTransactionDto get() = lines.first()
}

/** The key of the Shared Expense the Draft is a line of, or null — a
 * mirrored pair's key never makes a card. */
val DraftTransactionDto.sharedExpenseKey: String?
    get() = bundle_key.takeIf { bundle_kind == DraftBundleKind.SHARED_EXPENSE }

/** The block's items: rows and cards, each card where its first line was. */
fun draftItemsOf(
    drafts: List<DraftTransactionDto>,
    wallets: List<WalletDto>,
    edits: Map<String, BundleEdit>,
): List<DraftItem> {
    val bundles = drafts.mapNotNull { draft -> draft.sharedExpenseKey?.let { it to draft } }
        .groupBy({ it.first }, { it.second })
    val seen = mutableSetOf<String>()
    return drafts.mapNotNull { draft ->
        val key = draft.sharedExpenseKey ?: return@mapNotNull DraftItem.Row(draft)
        if (!seen.add(key)) return@mapNotNull null
        DraftItem.Bundle(bundleCardOf(key, bundles.getValue(key), wallets, edits[key] ?: BundleEdit()))
    }
}

/** Who paid for a bundle: the Contact Wallet its one Expense is on when
 * there is no Transfer, else null — I paid (web `bundlePayer`). */
fun bundlePayer(lines: List<DraftTransactionDto>, contacts: List<WalletDto>): WalletDto? {
    if (lines.any { it.type == TransactionType.TRANSFER }) return null
    val mine = lines.firstOrNull { it.type != TransactionType.TRANSFER } ?: return null
    return contacts.find { it.id == mine.wallet_id }
}

private fun bundleCardOf(
    key: String,
    lines: List<DraftTransactionDto>,
    wallets: List<WalletDto>,
    edit: BundleEdit,
): DraftBundleCard {
    val own = payingWallets(wallets)
    val expense = lines.firstOrNull { it.type == TransactionType.EXPENSE }
    val transfers = lines.filter { it.type == TransactionType.TRANSFER }
    // The start value (web DraftBundleCard): the lines' own Wallet when it
    // is mine and active, else my only own Wallet, else none.
    val startWallet = (expense?.wallet_id ?: transfers.firstOrNull()?.source_wallet_id)
        ?.takeIf { id -> own.any { it.id == id } }
        ?: own.singleOrNull()?.id
    return DraftBundleCard(
        key = key,
        lines = lines,
        payer = bundlePayer(lines, wallets.filter { it.type == WalletType.CONTACT }),
        payingWallets = own,
        walletId = if (edit.walletTouched) edit.walletId else startWallet,
        categoryId = if (edit.categoryTouched) edit.categoryId else expense?.category_id,
        walletError = edit.walletError,
        error = edit.error,
        approving = edit.approving,
    )
}

/**
 * The bundle's lines read back as what the Shared Expense form starts from
 * (web `sharedExpenseStart`), for the form opened after a refusal: who paid,
 * the paying Wallet, the people and their Shares — typed unless they are the
 * form's own equal split. A person whose Contact Wallet is still to choose is
 * left out, for me to add; the amount is blank when a line has none.
 * [contacts] is the form's list (active Contact Wallets, wallet order).
 */
fun sharedExpenseStartOf(lines: List<DraftTransactionDto>, contacts: List<WalletDto>): SharedExpenseDraft {
    val cents = { amount: String? -> amount?.let(::parseAmountInput)?.let(::amountCents) ?: 0L }
    val text = { c: Long -> BigDecimal.valueOf(c, 2).toPlainString() }
    val first = lines.firstOrNull()
    val transfers = lines.filter { it.type == TransactionType.TRANSFER }
    val mine = lines.firstOrNull { it.type != TransactionType.TRANSFER }
    val payer = bundlePayer(lines, contacts)
    if (payer != null && mine != null) {
        return SharedExpenseDraft(
            date = first?.date.orEmpty(),
            amount = mine.amount.orEmpty(),
            description = first?.description,
            walletId = null,
            categoryId = mine.category_id,
            contactWalletIds = emptyList(),
            includeMe = true,
            paidByWalletId = payer.id,
        )
    }
    val total = lines.sumOf { cents(it.amount) }
    val known = transfers.filter { it.destination_wallet_id != null }
    val ids = contacts.map { it.id }.filter { id -> known.any { it.destination_wallet_id == id } }
    val shareOf = known.associate { it.destination_wallet_id!! to cents(it.amount) }
    val inOrder = listOfNotNull(mine?.let { cents(it.amount) }) + ids.map { shareOf[it] ?: 0L }
    val equal = known.size == transfers.size && inOrder.isNotEmpty() &&
        splitEqually(total, inOrder.size) == inOrder
    return SharedExpenseDraft(
        date = first?.date.orEmpty(),
        amount = if (lines.any { it.amount == null }) "" else text(total),
        description = first?.description,
        walletId = mine?.wallet_id ?: transfers.firstOrNull()?.source_wallet_id,
        categoryId = mine?.category_id,
        contactWalletIds = ids,
        includeMe = mine != null,
        myShare = if (!equal && mine != null) text(cents(mine.amount)) else null,
        contactShares = if (equal) null else ids.map { text(shareOf[it] ?: 0L) },
    )
}
