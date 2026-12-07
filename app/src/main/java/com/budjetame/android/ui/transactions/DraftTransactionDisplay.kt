package com.budjetame.android.ui.transactions

import com.budjetame.android.R
import com.budjetame.android.data.api.DraftTransactionDto
import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.util.Money
import java.util.Locale

/**
 * Presentation-only logic for the pinned Drafts block (ADR-0036 in the web
 * repo, ticket #67), ported from the web's draftTransactions.ts: a Draft
 * reads like a ledger row, and differs only in what may still be missing.
 */

/** The row's amount, signed like a ledger row's; unsigned when the type is
 * unknown, and null when the Draft has no amount — the row marks it. */
fun draftSignedAmount(draft: DraftTransactionDto, locale: Locale = Locale.US): String? {
    val amount = Money.formatEuros(draft.amount ?: return null, locale)
    return when (draft.type) {
        TransactionType.EXPENSE -> "-$amount"
        TransactionType.INCOME -> "+$amount"
        else -> amount
    }
}

/** True when the Draft's Wallet side is a Transfer's two legs rather than
 * one Wallet: the type says so, or — type unknown — a leg was caught. */
fun draftIsTransfer(draft: DraftTransactionDto): Boolean {
    if (draft.type != null) return draft.type == TransactionType.TRANSFER
    return draft.source_wallet_id != null || draft.destination_wallet_id != null
}

/** The row's bold line: the Category and the Description when caught, else
 * the type word, else "Draft transaction" when not even the type is. */
fun draftTitle(draft: DraftTransactionDto, categoryName: String?): UiText {
    val parts = listOfNotNull(categoryName, descriptionText(draft.description))
    if (parts.isNotEmpty()) return UiText.Raw(parts.joinToString(" · "))
    return when (draft.type) {
        null -> UiText.of(R.string.drafts_untitled)
        TransactionType.INCOME -> UiText.of(R.string.transactions_type_income)
        TransactionType.TRANSFER -> UiText.of(R.string.transactions_type_transfer)
        else -> UiText.of(R.string.transactions_type_expense)
    }
}

/** The names of the Recurring definitions [draft] is meant to pay, in the
 * order it lists them (web ADR-0041, issue #102): the same one twice is
 * named twice — Approve pays two of its Occurrences. An entry says its own
 * kind, since a Draft may have no type yet. A definition the lists do not
 * hold is left out, as on a ledger row. */
fun draftLinkedDefinitionNames(
    draft: DraftTransactionDto,
    costs: List<RecurringCostDto>,
    incomes: List<RecurringIncomeDto>,
): List<String> = draft.links.mapNotNull { link ->
    linkDefinitions(link.kind, costs, incomes).find { it.id == link.definition_id }?.name
}
