package com.budjetame.android.ui.transactions

import com.budjetame.android.data.api.DraftTransactionDto
import com.budjetame.android.data.api.TransactionDto

/**
 * What the Transaction form is for, one at a time: it says what the type
 * selector, the Wallets and the "Split with others" switch allow, the title,
 * and where Save goes.
 */
sealed interface TransactionFormMode {
    /** A new Transaction entered from nothing: Save creates it, and a new
     * Expense offers "Split with others". */
    data object Create : TransactionFormMode

    /** A recorded Transaction: its type and Wallets are fixed, Save updates
     * it, and it can be deleted. */
    data class Edit(val transaction: TransactionDto) : TransactionFormMode

    /** A Draft Transaction completed in the create form (ADR-0036 in the
     * web repo, ticket #67): Save goes through Approve with the edited
     * fields. A mirrored Draft (issue #93) also fixes its type, amount, date
     * and the other person's Contact Wallet. */
    data class ApproveDraft(val draft: DraftTransactionDto) : TransactionFormMode

    /** A Shared Expense the Assistant wrote (issue #98), completed in the
     * Shared Expense form: no type selector, the switch stays on, and Save
     * goes through the bundle Approve. */
    data class ApproveBundle(val key: String) : TransactionFormMode
}
