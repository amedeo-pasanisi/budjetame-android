package com.budjetame.android.ui.transactions

import com.budjetame.android.data.transaction.SharedExpenseDraft
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * The Shared Expense part of the Transaction form (issues #90, #91, web
 * #153/#154): the "Split with others" switch and every field it adds, as
 * changes to the form the TransactionsViewModel holds. The ViewModel owns
 * the state and the Save; this owns what the switch's fields do to it.
 */
class SharedExpenseForm internal constructor(
    private val state: MutableStateFlow<TransactionsViewModel.UiState>,
) {
    private val wallets get() = state.value.wallets

    /** The "Split with others" switch: on, the form asks for a Shared
     * Expense — the paying Wallet becomes the picked one when it is my own
     * and active, else my first own Wallet; off, it is the Expense again.
     * Amount, date and Description survive either way. */
    fun onToggle() = updateModal { modal ->
        when {
            // A bundle's form (issue #98) stays a Shared Expense.
            modal.mode is TransactionFormMode.ApproveBundle -> modal
            modal.sharedExpense != null -> modal.copy(sharedExpense = null, fieldErrors = emptyMap(), error = null)
            !modal.sharedExpenseOffered -> modal
            else -> {
                val own = payingWallets(wallets)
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
    fun onIncludeMeChange(included: Boolean) = update { it.copy(includeMe = included) }

    fun onQueryChange(value: String) = update { it.copy(query = value) }

    /** Add a Contact Wallet to the people; the search clears. */
    fun onAdd(contactId: Int) {
        if (sharedExpenseContacts(wallets).none { it.id == contactId }) return
        update { it.copy(contactIds = it.contactIds + contactId, query = "") }
    }

    /** Enter in the search adds its first match, never saves the form. */
    fun onAddFirstMatch() {
        state.value.sharedExpenseView?.matches?.firstOrNull()?.let { onAdd(it.id) }
    }

    fun onRemove(contactId: Int) = update { it.copy(contactIds = it.contactIds - contactId) }

    /** "Split": Equally (false) or By amount (true); the typed Shares and
     * the Me box are both kept across the switch (issue #91). */
    fun onTypedChange(typed: Boolean) = update { it.copy(typed = typed) }

    /** A Share typed By amount: [contactId] null = mine, which also says
     * whether I am one of the people (filled in = I am). */
    fun onShareChange(contactId: Int?, value: String) = update { form ->
        if (contactId == null) {
            form.copy(myTypedShare = value)
        } else {
            form.copy(typedShares = form.typedShares + (contactId to value))
        }
    }

    /** "Paid by": null = me, else one of my active Contact Wallets — then
     * the form asks only my own Share and its Category. Everything else
     * stays as it was left, for switching back. */
    fun onPayerChange(payerId: Int?) {
        if (payerId != null && sharedExpenseContacts(wallets).none { it.id == payerId }) return
        update { it.copy(payerId = payerId) }
    }

    /** My own Share while a Contact Wallet paid ("Your share (€)"). */
    fun onOwnShareChange(value: String) = update { it.copy(ownShare = value) }

    /**
     * Fill the open form from [start] with the switch on (#98: the
     * Assistant's Shared Expense bundle opens it after a refusal): typed
     * Shares when `contactShares` is given, else the equal split; a
     * `paidByWalletId` makes that Contact Wallet the payer with `amount` as
     * my own Share. Inactive Wallets are left out — the paying Wallet falls
     * back to my first own one.
     */
    internal fun fillFrom(start: SharedExpenseDraft) {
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

    private fun update(transform: (SharedExpenseState) -> SharedExpenseState) = updateModal { modal ->
        modal.sharedExpense?.let { modal.copy(sharedExpense = transform(it), error = null) } ?: modal
    }

    private fun updateModal(transform: (TransactionsViewModel.ModalState) -> TransactionsViewModel.ModalState) {
        state.update { current -> current.modal?.let { current.copy(modal = transform(it)) } ?: current }
    }
}
