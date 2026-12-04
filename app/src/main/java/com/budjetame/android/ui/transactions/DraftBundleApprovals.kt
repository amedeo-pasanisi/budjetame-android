package com.budjetame.android.ui.transactions

import com.budjetame.android.R
import com.budjetame.android.data.api.ApiException
import com.budjetame.android.data.api.DraftTransactionDto
import com.budjetame.android.data.api.SharedExpenseResultDto
import com.budjetame.android.data.drafttransaction.BundleApproval
import com.budjetame.android.data.drafttransaction.DraftTransactionGateway
import com.budjetame.android.data.transaction.SharedExpenseDraft
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.ui.common.ruleMessage
import com.budjetame.android.ui.common.ruleMessageOr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * A Shared Expense the Assistant wrote, as one card in the pinned Drafts
 * block (issue #98, web #161): the card's choices, its one Approve of the
 * whole bundle and its one Discard. A refusal by a rule hands the bundle to
 * the Shared Expense form through [openForm], whose Save comes back through
 * the bundle Approve.
 */
class DraftBundleApprovals internal constructor(
    private val state: MutableStateFlow<TransactionsViewModel.UiState>,
    private val scope: CoroutineScope,
    private val drafts: DraftTransactionGateway,
    /** Opens the Shared Expense form on the bundle [key], filled from the
     * start, the refusal in its banner. */
    private val openForm: (start: SharedExpenseDraft, key: String, message: UiText) -> Unit,
) {
    /** The card's "Paid with" pick. */
    fun onWalletChange(key: String, walletId: Int?) = updateBundle(key) {
        it.copy(walletTouched = true, walletId = walletId)
    }

    /** The card's Category pick: null = Uncategorized. */
    fun onCategoryChange(key: String, categoryId: Int?) = updateBundle(key) {
        it.copy(categoryTouched = true, categoryId = categoryId)
    }

    /**
     * The card's Approve: the bundle whole, with the Wallet and Category
     * chosen once — every Transaction or none. A missing paying Wallet is a
     * Field Error on the card (ADR-0009). A refusal by a rule (a person still
     * to choose, a Frozen Wallet) opens the Shared Expense form pre-filled
     * from the lines and the card's choices, the rule in its banner, its Save
     * going back through the bundle Approve; any other failure stays on the
     * card.
     */
    fun approve(key: String) {
        val card = bundleCard(key) ?: return
        if (card.approving) return
        if (card.asksWallet && card.walletId == null) {
            updateBundle(key) { it.copy(walletError = UiText.of(R.string.field_error_wallet), error = null) }
            return
        }
        val choices = BundleApproval.Choices(if (card.asksWallet) card.walletId else null, card.categoryId)
        updateBundle(key) { it.copy(walletError = null, error = null, approving = true) }
        state.update { it.copy(draftError = null) }
        scope.launch {
            try {
                val result = drafts.approveBundle(key, choices)
                state.update { written(it, key, result) }
            } catch (error: ApiException) {
                updateBundle(key) { it.copy(approving = false) }
                if (error.status == 422) {
                    openForm(formStart(card, choices), key, error.ruleMessage() ?: UiText.of(R.string.drafts_bundle_complete))
                } else {
                    updateBundle(key) { it.copy(error = error.ruleMessageOr(TransactionsViewModel.DRAFT_APPROVE_ERROR)) }
                }
            } catch (_: Exception) {
                updateBundle(key) { it.copy(approving = false, error = TransactionsViewModel.DRAFT_APPROVE_ERROR) }
            }
        }
    }

    /** Discard of a bundle: every line goes at once with one request, no
     * Undo; a failure puts them back with a message. */
    fun discard(key: String) {
        val lines = state.value.drafts.filter { it.sharedExpenseKey == key }
        discardAtOnce(state, scope, lines, request = { drafts.discardBundle(key) }) {
            state.update { it.copy(bundleEdits = it.bundleEdits - key) }
        }
    }

    /** The form opened on a refused bundle: the lines read back, the card's
     * choices over theirs. */
    private fun formStart(card: DraftBundleCard, choices: BundleApproval.Choices): SharedExpenseDraft {
        val read = sharedExpenseStartOf(card.lines, sharedExpenseContacts(state.value.wallets))
        return read.copy(
            walletId = choices.walletId ?: read.walletId,
            categoryId = choices.categoryId ?: read.categoryId,
        )
    }

    private fun bundleCard(key: String): DraftBundleCard? =
        state.value.draftItems.filterIsInstance<DraftItem.Bundle>().find { it.card.key == key }?.card

    private fun updateBundle(key: String, transform: (BundleEdit) -> BundleEdit) {
        state.update { current ->
            current.copy(bundleEdits = current.bundleEdits + (key to transform(current.bundleEdits[key] ?: BundleEdit())))
        }
    }

    companion object {
        /** The bundle became Transactions, from the card or its form: its
         * lines go at once (the write's data-version bump reloads the ledger
         * and the Drafts), any form closes, and the save's Cash warning
         * shows. */
        internal fun written(
            state: TransactionsViewModel.UiState,
            key: String,
            result: SharedExpenseResultDto,
        ): TransactionsViewModel.UiState = state.copy(
            drafts = state.drafts.filterNot { it.sharedExpenseKey == key },
            bundleEdits = state.bundleEdits - key,
            modal = null,
            savedWarning = savedWarningOf(result.warning),
        )
    }
}

/**
 * Discard, the shape a Draft row and a bundle card share: [lines] leave the
 * block at once — a Draft has no history, so there is nothing to undo and no
 * reason to wait — and [request] follows; its success bumps the data version
 * like any write (ADR-0002) and runs [onDiscarded]. A failure puts back the
 * lines a refetch has not already, with the refusal's rule or the shared
 * Discard message.
 */
internal fun discardAtOnce(
    state: MutableStateFlow<TransactionsViewModel.UiState>,
    scope: CoroutineScope,
    lines: List<DraftTransactionDto>,
    request: suspend () -> Unit,
    onDiscarded: () -> Unit = {},
) {
    if (lines.isEmpty()) return
    val ids = lines.map { it.id }.toSet()
    state.update { it.copy(draftError = null, drafts = it.drafts.filterNot { draft -> draft.id in ids }) }
    scope.launch {
        try {
            request()
            onDiscarded()
        } catch (error: Exception) {
            state.update { current ->
                val missing = lines.filter { line -> current.drafts.none { it.id == line.id } }
                current.copy(
                    draftError = error.ruleMessageOr(TransactionsViewModel.DRAFT_DISCARD_ERROR),
                    drafts = if (missing.isEmpty()) current.drafts else (current.drafts + missing).sortedBy { it.id },
                )
            }
        }
    }
}
