package com.budjetame.android.ui.transactions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.api.WalletType
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The "Split with others" switch row (issue #90): tapping anywhere on the
 * row toggles it and brings in the Shared Expense fields; an edit never
 * shows it. The split rules themselves are covered by the ViewModel's seam
 * tests (SharedExpenseViewModelTest); this harness only toggles the state.
 */
@RunWith(AndroidJUnit4::class)
class SharedExpenseFormTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val card = WalletDto(1, "Card", WalletType.CHECKING, "100.00", false, "2026-08-01T10:00:00Z")
    private val marco = WalletDto(11, "Marco", WalletType.CONTACT, "0.00", false, "2026-08-01T10:00:00Z")
    private val wallets = listOf(card, marco)

    private fun setForm(initial: TransactionsViewModel.ModalState) {
        composeRule.setContent {
            var modal by remember { mutableStateOf(initial) }
            val sharedExpense = modal.sharedExpense
            TransactionForm(
                modal = modal,
                wallets = wallets,
                categories = emptyList(),
                onTypeChange = {},
                onAmountChange = { modal = modal.copy(amount = it) },
                onDateChange = {},
                onWalletChange = { modal = modal.copy(walletId = it) },
                onSourceWalletChange = {},
                onDestinationWalletChange = {},
                onCategoryChange = {},
                onDescriptionChange = {},
                onDelete = {},
                sharedExpenseView = sharedExpense?.let { sharedExpenseView(modal, it, wallets, emptyList()) },
                sharedExpenseActions = SharedExpenseActions(
                    onToggle = { modal = modal.copy(sharedExpense = if (modal.sharedExpense == null) SharedExpenseState() else null) },
                    onAdd = { id -> modal = modal.copy(sharedExpense = modal.sharedExpense?.let { it.copy(contactIds = it.contactIds + id) }) },
                    onTypedChange = { typed -> modal = modal.copy(sharedExpense = modal.sharedExpense?.copy(typed = typed)) },
                ),
            )
        }
    }

    @Test
    fun by_amount_shows_a_share_input_per_person_and_mine() {
        setForm(
            TransactionsViewModel.ModalState(
                walletId = 1, date = "2026-12-04", sharedExpense = SharedExpenseState(contactIds = setOf(11)),
            ),
        )

        composeRule.onNodeWithTag("split-mode-typed").performClick()

        composeRule.onNodeWithTag("split-share-me").assertIsDisplayed()
        composeRule.onNodeWithTag("split-share-11").assertIsDisplayed()
        composeRule.onNodeWithTag("split-me").assertDoesNotExist()
    }

    @Test
    fun a_contact_that_paid_shows_no_people_and_no_paying_wallet() {
        setForm(
            TransactionsViewModel.ModalState(
                walletId = 1, date = "2026-12-04", sharedExpense = SharedExpenseState(contactIds = setOf(11), payerId = 11),
            ),
        )

        composeRule.onNodeWithTag("split-payer").assertIsDisplayed()
        composeRule.onNodeWithTag("split-wallet").assertDoesNotExist()
        composeRule.onNodeWithTag("split-search").assertDoesNotExist()
        composeRule.onNodeWithTag("split-person-11").assertDoesNotExist()
    }

    @Test
    fun tapping_the_row_toggles_the_split_and_shows_its_fields() {
        setForm(TransactionsViewModel.ModalState(walletId = 1, date = "2026-12-04"))

        composeRule.onNodeWithTag("tx-split").assertIsOff().performClick()

        composeRule.onNodeWithTag("tx-split").assertIsOn()
        composeRule.onNodeWithTag("split-wallet").assertIsDisplayed()
        composeRule.onNodeWithTag("split-offer-11").performClick()
        composeRule.onNodeWithTag("split-person-11").assertIsDisplayed()

        composeRule.onNodeWithTag("tx-split").performClick()
        composeRule.onNodeWithTag("tx-split").assertIsOff()
        composeRule.onNodeWithTag("split-wallet").assertDoesNotExist()
    }

    @Test
    fun an_edit_never_offers_the_split() {
        val row = TransactionDto(
            id = 5, type = TransactionType.EXPENSE, amount = "9.00", date = "2026-12-01",
            wallet_id = 1, created_at = "2026-12-01T10:00:00Z",
        )
        setForm(TransactionsViewModel.ModalState(mode = TransactionFormMode.Edit(row), walletId = 1, amount = "9.00", date = "2026-12-01"))

        composeRule.onNodeWithTag("tx-split").assertDoesNotExist()
    }
}
