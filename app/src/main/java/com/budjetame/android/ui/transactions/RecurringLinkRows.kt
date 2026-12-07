package com.budjetame.android.ui.transactions

import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringDefinition
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.RecurringKind
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.transaction.RecurringLinkInput

/*
 * The Transaction form's Recurring links as rows (web ADR-0041, web issue
 * #165; the web's transactionFields.tsx `LinkRow` and the row rules of
 * TransactionForm.tsx), as pure functions: what a row is, which kind a form
 * carries, what the rows start as, what a pick, a removal and "add another"
 * do to them, and what Save sends. The phone resolves nothing: which
 * Occurrence a new link pays is the server's answer.
 */

/**
 * One row of the Recurring links field. A row with a [linkId] is a link the
 * edited Transaction already has: its definition is fixed and
 * [occurrenceDate] is its stored pin — remove it and add another to change
 * what is paid. A row without one is a link the Save will make;
 * [definitionId] is null until a definition is picked. [key] names the row
 * for as long as the form is open.
 */
data class LinkRow(
    val key: Int,
    val linkId: Int? = null,
    val definitionId: Int? = null,
    val occurrenceDate: String? = null,
) {
    /** True for a link the edited Transaction already carries. */
    val saved: Boolean get() = linkId != null
}

/** The field at rest: one empty row, like the single select it replaced.
 * An empty row is never sent. */
val EMPTY_LINK_ROWS: List<LinkRow> = listOf(LinkRow(key = 0))

private fun nextKey(rows: List<LinkRow>): Int = (rows.maxOfOrNull { it.key } ?: -1) + 1

/**
 * The kind of Recurring definition a Transaction's links name (ADR-0008,
 * web ADR-0041), picked by its type and, for a Transfer, its direction:
 * money going out pays Recurring Costs, money coming in Recurring Incomes.
 * Null for a Transfer that is not between one own Wallet and one Contact
 * Wallet — own↔own, Contact↔Contact, a missing leg: it carries no link.
 */
fun linkKindOf(type: TransactionType, source: WalletDto?, destination: WalletDto?): RecurringKind? = when {
    type == TransactionType.EXPENSE -> RecurringKind.COST
    type == TransactionType.INCOME -> RecurringKind.INCOME
    type != TransactionType.TRANSFER -> null
    transferCostLinkQualifies(source, destination) -> RecurringKind.COST
    transferIncomeLinkQualifies(source, destination) -> RecurringKind.INCOME
    else -> null
}

/** The kind of link this form carries, its Transfer legs resolved against
 * [wallets]. */
fun TransactionsViewModel.ModalState.linkKind(wallets: List<WalletDto>): RecurringKind? = linkKindOf(
    type,
    sourceWalletId?.let { id -> wallets.find { it.id == id } },
    destinationWalletId?.let { id -> wallets.find { it.id == id } },
)

/** The rows an edit starts from: one per link of [transaction], in the
 * order they read, each locked on its definition with its pin; the field
 * at rest when it has none. */
fun savedLinkRows(transaction: TransactionDto): List<LinkRow> =
    transaction.links.mapIndexed { index, link ->
        LinkRow(
            key = index,
            linkId = link.id,
            definitionId = link.definition_id,
            occurrenceDate = link.occurrence_date,
        )
    }.ifEmpty { EMPTY_LINK_ROWS }

/** The rows a form seeded with definitions starts from (a Draft's): one
 * new row each, in order — definitions, never pins: the Save pays what is
 * oldest then. */
fun seededLinkRows(definitionIds: List<Int>): List<LinkRow> =
    definitionIds.mapIndexed { index, id -> LinkRow(key = index, definitionId = id) }.ifEmpty { EMPTY_LINK_ROWS }

/** The definitions of [kind], frozen ones included when the lists hold
 * them: what a saved row reads its name from. */
fun linkDefinitions(
    kind: RecurringKind,
    costs: List<RecurringCostDto>,
    incomes: List<RecurringIncomeDto>,
): List<RecurringDefinition> = when (kind) {
    RecurringKind.COST -> costs
    RecurringKind.INCOME -> incomes
}

/** The definitions a new row offers: the active ones of the kind. A frozen
 * definition takes no new link (web ADR-0028), so it is never offered. */
fun linkOptions(definitions: List<RecurringDefinition>): List<RecurringDefinition> =
    definitions.filterNot { it.frozen }

/** A pick in the row [key]: [definitionId] null empties it. A saved row is
 * locked on its definition and ignores the pick. The same definition may be
 * picked in several rows — each pays one more Occurrence. */
fun pickLink(rows: List<LinkRow>, key: Int, definitionId: Int?): List<LinkRow> =
    rows.map { row -> if (row.key == key && !row.saved) row.copy(definitionId = definitionId) else row }

/** Remove the row [key]; the last row leaves the field at rest. Removing a
 * saved row is how its link is dropped — the Save leaves it out. */
fun removeLinkRow(rows: List<LinkRow>, key: Int): List<LinkRow> {
    val left = rows.filterNot { it.key == key }
    return left.ifEmpty { listOf(LinkRow(key = nextKey(rows))) }
}

/** Whether "Add another" is offered: only once every row names a
 * definition — one empty row at a time. */
fun canAddLinkRow(rows: List<LinkRow>): Boolean = rows.all { it.definitionId != null }

/** "Add another": one more empty row. */
fun addLinkRow(rows: List<LinkRow>): List<LinkRow> =
    if (canAddLinkRow(rows)) rows + LinkRow(key = nextKey(rows)) else rows

/** Where a definition created from the row [key] lands: that row while it
 * is still a new one, else the first empty row, else a row of its own. */
fun landCreatedDefinition(rows: List<LinkRow>, key: Int, definitionId: Int): List<LinkRow> {
    val target = rows.find { it.key == key && !it.saved }
        ?: rows.find { !it.saved && it.definitionId == null }
        ?: return rows + LinkRow(key = nextKey(rows), definitionId = definitionId)
    return rows.map { if (it.key == target.key) it.copy(definitionId = definitionId) else it }
}

/**
 * The links a Save sends (web ADR-0041): the complete list the Transaction
 * should end with, in row order — a saved link by its id, so its pin is
 * kept, a picked definition as a new link; empty rows are not links. Null
 * is "send none": a form that carries no link ([kind] null), and an edit
 * that touched no link — no new one, no saved one removed — so a date or
 * amount edit never sends them and no pin can move.
 */
fun linksToSend(
    rows: List<LinkRow>,
    kind: RecurringKind?,
    editing: TransactionDto?,
): List<RecurringLinkInput>? {
    if (kind == null) return null
    val links = rows.mapNotNull { row ->
        when {
            row.linkId != null -> RecurringLinkInput.Kept(row.linkId)
            row.definitionId != null -> RecurringLinkInput.New(row.definitionId)
            else -> null
        }
    }
    val untouched = editing != null &&
        links.none { it is RecurringLinkInput.New } && links.size == editing.links.size
    return if (untouched) null else links
}

/**
 * The Occurrence each row's caption names, by row key: a saved link's
 * stored pin, and for a new row the picked definition's oldest Unpaid
 * Occurrence — only for the first new row of its definition, since a
 * repeat pays a later one the list does not say (the web form's rule at
 * issue #165). A row left out names none.
 */
fun payingOccurrenceDates(rows: List<LinkRow>, definitions: List<RecurringDefinition>): Map<Int, String> {
    val named = mutableSetOf<Int>()
    return buildMap {
        for (row in rows) {
            val date = if (row.saved) {
                row.occurrenceDate
            } else {
                definitions.find { it.id == row.definitionId }
                    ?.takeIf { named.add(it.id) }
                    ?.next_unpaid_occurrence_date
            }
            if (date != null) put(row.key, date)
        }
    }
}

/** The names of the Recurring definitions [transaction] pays, in the order
 * of its links (web ADR-0041): the same one twice is named twice — it paid
 * two Occurrences. A definition the lists do not hold is left out. */
fun linkedDefinitionNames(
    transaction: TransactionDto,
    costs: List<RecurringCostDto>,
    incomes: List<RecurringIncomeDto>,
): List<String> = transaction.links.mapNotNull { link ->
    linkDefinitions(link.kind, costs, incomes).find { it.id == link.definition_id }?.name
}
