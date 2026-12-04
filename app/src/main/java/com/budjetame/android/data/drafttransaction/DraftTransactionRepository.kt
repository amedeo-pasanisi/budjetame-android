package com.budjetame.android.data.drafttransaction

import com.budjetame.android.data.api.DraftBundleApproveRequest
import com.budjetame.android.data.api.DraftTransactionApi
import com.budjetame.android.data.api.DraftTransactionDto
import com.budjetame.android.data.api.SharedExpenseResultDto
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.toApiException
import com.budjetame.android.data.transaction.SharedExpenseDraft
import com.budjetame.android.data.transaction.TransactionDraft
import com.budjetame.android.data.transaction.createRequestOf
import com.budjetame.android.data.transaction.sharedExpenseRequestOf
import retrofit2.HttpException

/**
 * The Draft Transaction operations the Transactions tab calls (CONTEXT.md;
 * ADR-0036 in the web repo), UI-independent. A Draft counts toward nothing:
 * nothing here feeds a Balance, a Budget, a dashboard figure or an Export.
 */
interface DraftTransactionGateway {

    /** The Account's Drafts, oldest first. */
    suspend fun fetchDrafts(): List<DraftTransactionDto>

    /** Approve: one request creates the Transaction through the ledger's
     * create rules and removes the Draft. `edited` null judges the Draft as
     * it stands (the one tap); otherwise the form's fields replace the
     * Draft's. A broken rule is an ApiException with status 422 and the
     * rule as its `detail`; a Draft that is gone, 403. */
    suspend fun approve(id: Int, edited: TransactionDraft? = null): TransactionDto

    /** Discard: the Draft is removed, nothing is created, no Undo. */
    suspend fun discard(id: Int)

    /** Approve a correction or a removal of a mirrored pair as it stands
     * (issue #95, web #158): a replacement changes my Transaction in place
     * (`[changed]`), a removal removes it (`[]`). A refusal is an
     * ApiException naming its rule. */
    suspend fun approveChange(id: Int): List<TransactionDto> =
        throw UnsupportedOperationException("approveChange")

    /** Approve a Shared Expense the Assistant wrote, whole (issue #98, web
     * #161): every Transaction or none, the Drafts gone in the same step. A
     * refusal is an ApiException naming its rule (422); a bundle that is
     * gone, 403. The default body keeps the screen fakes compiling. */
    suspend fun approveBundle(key: String, approval: BundleApproval): SharedExpenseResultDto =
        throw UnsupportedOperationException("approveBundle")

    /** Discard a Shared Expense the Assistant wrote, whole: no Undo. */
    suspend fun discardBundle(key: String): Unit = throw UnsupportedOperationException("discardBundle")
}

/** What a bundle Approve sends (issue #98). */
sealed interface BundleApproval {
    /** From the card: the paying Wallet (null when a contact paid) and my
     * Share's Category (null = Uncategorized), chosen once. */
    data class Choices(val walletId: Int?, val categoryId: Int?) : BundleApproval

    /** From the Shared Expense form opened after a refusal: its whole
     * Shared Expense in place of the lines. */
    data class Form(val draft: SharedExpenseDraft) : BundleApproval
}

/** The API-backed DraftTransactionGateway (web issues #122/#123/#125). */
class ApiDraftTransactionRepository(private val api: DraftTransactionApi) : DraftTransactionGateway {

    override suspend fun fetchDrafts(): List<DraftTransactionDto> = call { api.list() }

    override suspend fun approve(id: Int, edited: TransactionDraft?): TransactionDto = call {
        if (edited == null) api.approve(id) else api.approveEdited(id, createRequestOf(edited))
    }

    override suspend fun approveChange(id: Int): List<TransactionDto> = call { api.approveChange(id) }

    override suspend fun discard(id: Int) {
        call { api.discard(id) }
    }

    override suspend fun approveBundle(key: String, approval: BundleApproval): SharedExpenseResultDto = call {
        api.approveBundle(
            key,
            when (approval) {
                is BundleApproval.Choices -> DraftBundleApproveRequest(approval.walletId, approval.categoryId)
                is BundleApproval.Form -> DraftBundleApproveRequest(shared_expense = sharedExpenseRequestOf(approval.draft))
            },
        )
    }

    override suspend fun discardBundle(key: String) {
        call { api.discardBundle(key) }
    }

    private suspend fun <T> call(block: suspend () -> T): T = try {
        block()
    } catch (error: HttpException) {
        throw error.toApiException()
    }
}
