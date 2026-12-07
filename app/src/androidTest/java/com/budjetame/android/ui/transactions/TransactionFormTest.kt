package com.budjetame.android.ui.transactions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.budjetame.android.R
import com.budjetame.android.data.api.CategoryDto
import com.budjetame.android.data.api.CategoryType
import com.budjetame.android.data.api.IntervalUnit
import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.RecurringKind
import com.budjetame.android.data.api.RecurringLinkDto
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.api.WalletType
import com.budjetame.android.ui.common.AmountInputMessages
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.ui.common.deviceText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Transaction form's fiddly validation rules (spec #13 testing
 * decisions: Compose UI tests for form validation): submit-and-validate
 * (ADR-0009, ticket #51) — Save always enabled, an invalid Save rendering
 * each Field Error under its own field — the Transfer's distinct-Wallet rule
 * and its absent Category field, and the Contact-Wallet eligibility split
 * (ADR-0017) — offered to an Expense, never to an Income. The modal is
 * driven with a local state harness; the type-change rules themselves live
 * in the ViewModel and are covered by the seam tests.
 */
@RunWith(AndroidJUnit4::class)
class TransactionFormTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val cash = WalletDto(1, "Cash", WalletType.CASH, "100.00", false, "2026-08-01T10:00:00Z")
    private val card = WalletDto(2, "Card", WalletType.CREDIT_CARD, "0.00", false, "2026-08-01T10:00:00Z")
    private val marco = WalletDto(3, "Marco", WalletType.CONTACT, "0.00", false, "2026-08-01T10:00:00Z")
    private val food = CategoryDto(1, "Food", CategoryType.EXPENSE, "🍕", "#ef4444", "2026-08-01T10:00:00Z")
    private val rent = RecurringCostDto(
        id = 1,
        name = "Rent",
        amount = "800.00",
        interval_value = 1,
        interval_unit = IntervalUnit.MONTHS,
        // Every definition always carries a start date (ADR-0024).
        start_date = "2026-08-01",
        next_due_date = "2026-09-01",
        next_unpaid_occurrence_date = "2026-08-01",
        created_at = "2026-08-01T10:00:00Z",
    )
    private val salary = RecurringIncomeDto(
        id = 1,
        name = "Salary",
        amount = "2500.00",
        interval_value = 1,
        interval_unit = IntervalUnit.MONTHS,
        // Every definition always carries a start date (ADR-0024).
        start_date = "2026-08-01",
        next_due_date = "2026-09-01",
        next_unpaid_occurrence_date = "2026-08-01",
        created_at = "2026-08-01T10:00:00Z",
    )

    /** Saves the harness let through: its Save mirrors the ViewModel's
     * submit-and-validate — the same validator, errors stored, a write
     * counted only for a valid form. */
    private var submitted = 0

    private val inError = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)

    private fun setForm(
        initial: TransactionsViewModel.ModalState,
        wallets: List<WalletDto>,
        categories: List<CategoryDto>,
        recurringCosts: List<RecurringCostDto> = emptyList(),
        recurringIncomes: List<RecurringIncomeDto> = emptyList(),
        onAddWallet: (WalletFieldTarget) -> Unit = {},
        onAddCategory: () -> Unit = {},
        onLinkPick: (Int?) -> Unit = {},
    ) {
        composeRule.setContent {
            var modal by remember { mutableStateOf(initial) }
            TransactionModal(
                modal = modal,
                wallets = wallets,
                categories = categories,
                recurringCosts = recurringCosts,
                recurringIncomes = recurringIncomes,
                onTypeChange = { modal = modal.copy(type = it) },
                onAmountChange = { modal = modal.copy(amount = it) },
                onDateChange = { modal = modal.copy(date = it) },
                onWalletChange = { modal = modal.copy(walletId = it) },
                onSourceWalletChange = { modal = modal.copy(sourceWalletId = it) },
                onDestinationWalletChange = { modal = modal.copy(destinationWalletId = it) },
                onCategoryChange = { modal = modal.copy(categoryId = it) },
                // The link rows' own rules (RecurringLinkRows.kt), as the
                // ViewModel applies them.
                linkActions = RecurringLinkActions(
                    onPick = { key, id ->
                        modal = modal.copy(linkRows = pickLink(modal.linkRows, key, id))
                        onLinkPick(id)
                    },
                    onRemove = { key -> modal = modal.copy(linkRows = removeLinkRow(modal.linkRows, key)) },
                    onAddRow = { modal = modal.copy(linkRows = addLinkRow(modal.linkRows)) },
                ),
                onDescriptionChange = { modal = modal.copy(description = it) },
                onAddWallet = onAddWallet,
                onAddCategory = onAddCategory,
                onSubmit = {
                    val errors = validateTransactionForm(modal, wallets)
                    modal = modal.copy(fieldErrors = errors)
                    if (errors.isEmpty()) submitted++
                },
                onDelete = {},
                onClose = {},
            )
        }
    }

    @Test
    fun the_wallet_select_offers_new_wallet_never_selecting_it() {
        var added: WalletFieldTarget? = null
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.EXPENSE,
                amount = "5.00",
                date = "2026-08-01",
                walletId = 1,
            ),
            wallets = listOf(cash),
            categories = emptyList(),
            onAddWallet = { added = it },
        )

        composeRule.onNodeWithTag("tx-wallet").performClick()
        composeRule.onNodeWithText(ADD_WALLET_OPTION).assertIsDisplayed().performClick()

        // Revert-on-pick (ADR-0013): the sentinel never becomes the field's
        // value — it only reports which field wants a new Wallet.
        assertEquals(WalletFieldTarget.WALLET, added)
        composeRule.onNodeWithText("Cash (€100.00)").assertIsDisplayed()
        composeRule.onNodeWithText("Save transaction").assertIsEnabled()
    }

    @Test
    fun the_wallet_sentinel_still_offers_creation_when_no_wallets_exist() {
        var added: WalletFieldTarget? = null
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.EXPENSE,
                amount = "5.00",
                date = "2026-08-01",
                walletId = null,
            ),
            wallets = emptyList(),
            categories = emptyList(),
            onAddWallet = { added = it },
        )

        composeRule.onNodeWithTag("tx-wallet").performClick()
        composeRule.onNodeWithText(ADD_WALLET_OPTION).assertIsDisplayed().performClick()
        assertEquals(WalletFieldTarget.WALLET, added)
    }

    @Test
    fun a_transfers_from_and_to_each_offer_the_new_wallet_sentinel_with_their_own_target() {
        val added = mutableListOf<WalletFieldTarget>()
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.TRANSFER,
                amount = "10.00",
                date = "2026-08-01",
                sourceWalletId = 1,
                destinationWalletId = 2,
            ),
            wallets = listOf(cash, card),
            categories = emptyList(),
            onAddWallet = { added.add(it) },
        )

        composeRule.onNodeWithTag("tx-source").performClick()
        composeRule.onNodeWithText(ADD_WALLET_OPTION).performClick()
        composeRule.onNodeWithTag("tx-destination").performClick()
        composeRule.onNodeWithText(ADD_WALLET_OPTION).performClick()

        assertEquals(listOf(WalletFieldTarget.SOURCE, WalletFieldTarget.DESTINATION), added)
        // Neither pick changed the draft's wallets.
        composeRule.onNodeWithText("Cash (€100.00)").assertIsDisplayed()
        composeRule.onNodeWithText("Save transaction").assertIsEnabled()
    }

    @Test
    fun the_category_select_offers_new_category_after_none_and_the_options() {
        var added = 0
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.EXPENSE,
                amount = "5.00",
                date = "2026-08-01",
                walletId = 1,
                categoryId = null,
            ),
            wallets = listOf(cash),
            categories = listOf(food),
            onAddCategory = { added++ },
        )

        composeRule.onNodeWithTag("tx-category").performClick()
        composeRule.onNodeWithText("None").assertIsDisplayed()
        composeRule.onNodeWithText("🍕 Food").assertIsDisplayed()
        composeRule.onNodeWithText(ADD_CATEGORY_OPTION).assertIsDisplayed().performClick()

        // Revert-on-pick: the Category field stays on None (its prior value).
        assertEquals(1, added)
        composeRule.onNodeWithText("None").assertIsDisplayed()
    }

    @Test
    fun the_wallet_select_is_locked_while_editing_but_the_category_sentinel_stays_live() {
        val transaction = TransactionDto(
            id = 1,
            type = TransactionType.EXPENSE,
            amount = "5.00",
            date = "2026-08-01",
            wallet_id = 1,
            category_id = null,
            description = null,
            created_at = "2026-08-01T10:00:00Z",
        )
        setForm(
            TransactionsViewModel.ModalState(
                mode = TransactionFormMode.Edit(transaction),
                type = TransactionType.EXPENSE,
                amount = "5.00",
                date = "2026-08-01",
                walletId = 1,
                categoryId = null,
            ),
            wallets = listOf(cash),
            categories = listOf(food),
        )

        // The Wallet fields freeze while editing (like the web app's
        // `disabled={isEditing}`): the sentinel is inert — the menu never
        // opens, so no inline creation can happen from a locked field.
        composeRule.onNodeWithTag("tx-wallet").assertIsNotEnabled()
        composeRule.onNodeWithTag("tx-wallet").performClick()
        composeRule.onNodeWithText(ADD_WALLET_OPTION).assertDoesNotExist()

        // The Category field stays live while editing, sentinel included.
        composeRule.onNodeWithTag("tx-category").performClick()
        composeRule.onNodeWithText(ADD_CATEGORY_OPTION).assertIsDisplayed()
    }

    @Test
    fun save_is_always_enabled_and_an_invalid_save_reveals_errors_under_each_field() {
        setForm(
            TransactionsViewModel.ModalState(type = TransactionType.EXPENSE, date = "2026-08-01", walletId = null),
            wallets = listOf(cash),
            categories = emptyList(),
        )

        // Never gated on validation (ADR-0009): nothing shows before a Save.
        composeRule.onNodeWithText("Save transaction").assertIsEnabled()
        composeRule.onNodeWithTag("tx-amount").assert(!inError)
        composeRule.onNodeWithText(AmountInputMessages.EMPTY.deviceText(), useUnmergedTree = true).assertDoesNotExist()

        composeRule.onNodeWithText("Save transaction").performClick()

        composeRule.onNodeWithTag("tx-amount").assert(inError).assert(hasText(AmountInputMessages.EMPTY.deviceText()))
        composeRule.onNodeWithTag("tx-wallet").assert(inError).assert(hasText("Choose a wallet."))
        assertEquals(0, submitted)
    }

    @Test
    fun a_field_error_stays_while_typing_and_the_next_valid_save_clears_it() {
        setForm(
            TransactionsViewModel.ModalState(type = TransactionType.EXPENSE, date = "2026-08-01", walletId = 1),
            wallets = listOf(cash),
            categories = emptyList(),
        )
        composeRule.onNodeWithTag("tx-amount").performTextInput("0")
        composeRule.onNodeWithText("Save transaction").performClick()
        composeRule.onNodeWithTag("tx-amount").assert(hasText(AmountInputMessages.NOT_POSITIVE.deviceText()))

        // Typing the fix leaves the error in place: only Save refreshes it.
        composeRule.onNodeWithTag("tx-amount").performTextClearance()
        composeRule.onNodeWithTag("tx-amount").performTextInput("17,5")
        composeRule.onNodeWithTag("tx-amount").assert(hasText(AmountInputMessages.NOT_POSITIVE.deviceText()))
        // The tolerant amount already drives the Balance preview.
        composeRule.onNodeWithText("Cash: €100.00 → €82.50").assertIsDisplayed()

        composeRule.onNodeWithText("Save transaction").performClick()

        composeRule.onNodeWithText(AmountInputMessages.NOT_POSITIVE.deviceText(), useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("tx-amount").assert(!inError)
        assertEquals(1, submitted)
    }

    @Test
    fun a_transfer_with_the_same_wallets_flags_both_legs_and_never_shows_a_category() {
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.TRANSFER,
                amount = "10.00",
                date = "2026-08-01",
                sourceWalletId = 1,
                destinationWalletId = 1,
            ),
            wallets = listOf(cash, card),
            categories = listOf(food),
        )

        // A Transfer carries no Category field — the form says so.
        composeRule.onNodeWithTag("tx-category").assertDoesNotExist()
        composeRule.onNodeWithText("Transfers never carry a category.").assertIsDisplayed()

        composeRule.onNodeWithText("Save transaction").assertIsEnabled().performClick()

        val same = "Source and destination must be different wallets."
        composeRule.onNodeWithTag("tx-source").assert(inError).assert(hasText(same))
        composeRule.onNodeWithTag("tx-destination").assert(inError).assert(hasText(same))
        assertEquals(0, submitted)

        composeRule.onNodeWithTag("tx-destination").performClick()
        composeRule.onNodeWithText("Card (€0.00)").performClick()
        composeRule.onNodeWithText("Save transaction").performClick()

        composeRule.onNodeWithTag("tx-source").assert(!inError)
        assertEquals(1, submitted)
    }

    @Test
    fun an_income_kept_on_a_contact_wallet_shows_it_and_flags_it_on_save() {
        setForm(
            TransactionsViewModel.ModalState(type = TransactionType.INCOME, amount = "5.00", date = "2026-08-01", walletId = 3),
            wallets = listOf(cash, marco),
            categories = emptyList(),
        )

        // The kept Contact Wallet stays visible in the field, though the
        // Income's list never offers it.
        composeRule.onNodeWithTag("tx-wallet").assert(hasText("Marco (€0.00)"))

        composeRule.onNodeWithText("Save transaction").performClick()

        composeRule.onNodeWithTag("tx-wallet")
            .assert(inError)
            .assert(hasText("Incomes can't be recorded on contact wallets."))
        assertEquals(0, submitted)
    }

    @Test
    fun a_rejected_drafts_errors_show_from_the_start_beside_the_rule_banner() {
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.EXPENSE,
                walletId = 1,
                error = UiText.Raw("Amount is required"),
                fieldErrors = mapOf(
                    TransactionFields.AMOUNT to AmountInputMessages.EMPTY,
                    TransactionFields.DATE to UiText.of(R.string.field_error_date_empty),
                ),
            ),
            wallets = listOf(cash),
            categories = emptyList(),
        )

        composeRule.onNodeWithText("Amount is required").assertIsDisplayed()
        composeRule.onNodeWithTag("tx-amount").assert(inError).assert(hasText(AmountInputMessages.EMPTY.deviceText()))
        composeRule.onNodeWithTag("tx-date").assert(inError).assert(hasText("Choose a date"))
    }

    @Test
    fun expense_offers_the_contact_wallet_income_never_does() {
        setForm(
            TransactionsViewModel.ModalState(type = TransactionType.EXPENSE, amount = "5.00", date = "2026-08-01", walletId = 1),
            wallets = listOf(cash, marco),
            categories = emptyList(),
        )

        // An Expense may record consumption a Contact paid for (ADR-0017).
        composeRule.onNodeWithTag("tx-wallet").performClick()
        composeRule.onNodeWithText("Marco (€0.00)").assertIsDisplayed()
        composeRule.onNodeWithText("Cash (€100.00)").assertIsDisplayed()
        composeRule.onNodeWithText("Cash (€100.00)").performClick()

        // The same draft as an Income must not offer the Contact Wallet.
        composeRule.onNodeWithText("Income").performClick()
        composeRule.onNodeWithText("Incomes can't be recorded on contact wallets.").assertIsDisplayed()
        composeRule.onNodeWithTag("tx-wallet").performClick()
        composeRule.onNodeWithText("Cash (€100.00)").assertIsDisplayed()
        composeRule.onNodeWithText("Marco (€0.00)").assertDoesNotExist()
    }

    @Test
    fun the_category_field_lists_only_categories_of_the_transaction_type() {
        val salary = CategoryDto(2, "Salary", CategoryType.INCOME, "💼", "#3b82f6", "2026-08-01T10:00:00Z")
        setForm(
            TransactionsViewModel.ModalState(type = TransactionType.EXPENSE, amount = "5.00", date = "2026-08-01", walletId = 1),
            wallets = listOf(cash),
            categories = listOf(food, salary),
        )

        composeRule.onNodeWithTag("tx-category").performClick()
        composeRule.onNodeWithText("🍕 Food").assertIsDisplayed()
        composeRule.onNodeWithText("💼 Salary").assertDoesNotExist()
    }

    @Test
    fun the_expense_recurring_cost_select_offers_the_definitions_and_names_the_occurrence() {
        val picked = mutableListOf<Int?>()
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.EXPENSE,
                amount = "800.00",
                date = "2026-08-01",
                walletId = 1,
            ),
            wallets = listOf(cash),
            categories = emptyList(),
            recurringCosts = listOf(rent),
            onLinkPick = { picked.add(it) },
        )

        // The None option unlinks; each definition pays its oldest Unpaid
        // Occurrence, named under the select (web issue #57).
        composeRule.onNodeWithTag("tx-recurring-cost").performClick()
        composeRule.onNodeWithText("None").assertIsDisplayed()
        composeRule.onNodeWithText("Rent").performClick()

        assertEquals(listOf(1), picked)
        composeRule.onNodeWithText("Pays the occurrence of 2026-08-01.").assertIsDisplayed()
        composeRule.onNodeWithText("Save transaction").assertIsEnabled()

        // Picking None unlinks again (freeing the Occurrence on save).
        composeRule.onNodeWithTag("tx-recurring-cost").performClick()
        composeRule.onNodeWithText("None").performClick()
        assertEquals(listOf(1, null), picked)
    }

    @Test
    fun link_rows_are_added_one_at_a_time_and_removed_alone() {
        val gym = rent.copy(id = 2, name = "Gym", next_unpaid_occurrence_date = "2026-07-15")
        val frozen = rent.copy(id = 3, name = "Old lease", frozen = true)
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.EXPENSE,
                amount = "800.00",
                date = "2026-08-01",
                walletId = 1,
            ),
            wallets = listOf(cash),
            categories = emptyList(),
            recurringCosts = listOf(rent, gym, frozen),
        )

        // At rest: one empty row, nothing to remove, nothing to add yet.
        composeRule.onNodeWithTag("tx-recurring-cost-add").assertDoesNotExist()
        composeRule.onNodeWithTag("tx-recurring-cost-remove").assertDoesNotExist()

        composeRule.onNodeWithTag("tx-recurring-cost").performClick()
        // A frozen definition is never offered to a new row.
        composeRule.onNodeWithText("Old lease").assertDoesNotExist()
        composeRule.onNodeWithText("Rent").performClick()

        composeRule.onNodeWithTag("tx-recurring-cost-add").performClick()
        composeRule.onNodeWithTag("tx-recurring-cost-2").performClick()
        // The same definition can be picked again in another row.
        composeRule.onNodeWithText("Rent").assertIsDisplayed()
        composeRule.onNodeWithText("Gym").performClick()
        composeRule.onNodeWithText("Pays the occurrence of 2026-07-15.").assertIsDisplayed()

        composeRule.onNodeWithTag("tx-recurring-cost-remove").performClick()
        composeRule.onNodeWithTag("tx-recurring-cost-2").assertDoesNotExist()
        composeRule.onNodeWithText("Pays the occurrence of 2026-07-15.").assertIsDisplayed()
    }

    @Test
    fun a_saved_link_to_a_frozen_definition_keeps_its_locked_row_and_a_refusal_shows_under_the_rows() {
        val frozen = rent.copy(frozen = true)
        val linked = TransactionDto(
            id = 9,
            type = TransactionType.EXPENSE,
            amount = "800.00",
            date = "2026-08-01",
            wallet_id = 1,
            links = listOf(RecurringLinkDto(31, RecurringKind.COST, 1, "2026-06-01")),
            created_at = "2026-08-01T10:00:00Z",
        )
        setForm(
            TransactionsViewModel.ModalState(
                mode = TransactionFormMode.Edit(linked),
                type = TransactionType.EXPENSE,
                amount = "800.00",
                date = "2026-08-01",
                walletId = 1,
                linkRows = savedLinkRows(linked),
                fieldErrors = mapOf(
                    TransactionFields.LINKS to UiText.of(R.string.transaction_form_links_refused),
                ),
            ),
            wallets = listOf(cash),
            categories = emptyList(),
            recurringCosts = listOf(frozen),
        )

        // The row names its definition and the Occurrence it pays.
        composeRule.onNodeWithText("Rent").assertIsDisplayed()
        composeRule.onNodeWithText("Pays the occurrence of 2026-06-01.").assertIsDisplayed()
        composeRule.onNodeWithTag("tx-recurring-cost-remove").assertIsDisplayed()
        composeRule.onNodeWithTag("tx-recurring-cost-add").assertIsDisplayed()
        composeRule.onNodeWithTag("tx-links-error").assertIsDisplayed()
        composeRule.onNodeWithText("These recurring links could not be saved.").assertIsDisplayed()
    }

    @Test
    fun rows_name_the_occurrences_the_server_answered_and_a_kind_flip_notice_shows_under_them() {
        // Rent picked twice: the second row's date is the server's answer
        // (web issue #166), and the notice of an earlier kind flip sits
        // under the field.
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.EXPENSE,
                amount = "800.00",
                date = "2026-08-01",
                walletId = 1,
                linkRows = listOf(LinkRow(key = 0, definitionId = 1), LinkRow(key = 1, definitionId = 1)),
                nextUnpaid = mapOf(
                    NextUnpaidKey(RecurringKind.COST, 1) to NextUnpaidAnswer(2, listOf("2026-08-01", "2026-10-01")),
                ),
                linksRemovedByFlip = 2,
            ),
            wallets = listOf(cash),
            categories = emptyList(),
            recurringCosts = listOf(rent),
        )

        composeRule.onNodeWithText("Pays the occurrence of 2026-08-01.").assertIsDisplayed()
        composeRule.onNodeWithText("Pays the occurrence of 2026-10-01.").assertIsDisplayed()
        composeRule.onNodeWithTag("tx-links-removed").assertIsDisplayed()
        composeRule.onNodeWithText(
            "2 recurring links were removed: the type or the wallets changed what this transaction can pay.",
        ).assertIsDisplayed()
    }

    @Test
    fun income_and_own_to_own_transfer_forms_never_carry_the_recurring_cost_field() {
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.INCOME,
                amount = "100.00",
                date = "2026-08-01",
                walletId = 1,
            ),
            wallets = listOf(cash),
            categories = emptyList(),
            recurringCosts = listOf(rent),
        )
        composeRule.onNodeWithTag("tx-recurring-cost").assertDoesNotExist()

        // The same draft as an own↔own Transfer carries no cost field
        // either: only a Transfer *to* a Contact Wallet pays a Recurring
        // Cost (web issue #99 / ADR-0027).
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.TRANSFER,
                amount = "50.00",
                date = "2026-08-01",
                sourceWalletId = cash.id,
                destinationWalletId = card.id,
            ),
            wallets = listOf(cash, card),
            categories = emptyList(),
            recurringCosts = listOf(rent),
        )
        composeRule.onNodeWithTag("tx-recurring-cost").assertDoesNotExist()
    }

    @Test
    fun the_income_recurring_income_select_offers_the_definitions_and_names_the_occurrence() {
        val picked = mutableListOf<Int?>()
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.INCOME,
                amount = "2500.00",
                date = "2026-08-01",
                walletId = 1,
            ),
            wallets = listOf(cash),
            categories = emptyList(),
            recurringIncomes = listOf(salary),
            onLinkPick = { picked.add(it) },
        )

        // The None option unlinks; each definition pays its oldest Unpaid
        // Occurrence, named under the select (web issue #61).
        composeRule.onNodeWithTag("tx-recurring-income").performClick()
        composeRule.onNodeWithText("None").assertIsDisplayed()
        composeRule.onNodeWithText("Salary").performClick()

        assertEquals(listOf(1), picked)
        composeRule.onNodeWithText("Pays the occurrence of 2026-08-01.").assertIsDisplayed()
        composeRule.onNodeWithText("Save transaction").assertIsEnabled()

        // Picking None unlinks again (freeing the Occurrence on save).
        composeRule.onNodeWithTag("tx-recurring-income").performClick()
        composeRule.onNodeWithText("None").performClick()
        assertEquals(listOf(1, null), picked)
    }

    @Test
    fun expense_and_own_to_own_transfer_forms_never_carry_the_recurring_income_field() {
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.EXPENSE,
                amount = "800.00",
                date = "2026-08-01",
                walletId = 1,
            ),
            wallets = listOf(cash, card),
            categories = emptyList(),
            recurringIncomes = listOf(salary),
        )
        composeRule.onNodeWithTag("tx-recurring-income").assertDoesNotExist()

        // The same draft as an own↔own Transfer carries no income link
        // either: only a Transfer *from* a Contact Wallet receives a
        // Recurring Income (web issue #99 / ADR-0027).
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.TRANSFER,
                amount = "50.00",
                date = "2026-08-01",
                sourceWalletId = cash.id,
                destinationWalletId = card.id,
            ),
            wallets = listOf(cash, card),
            categories = emptyList(),
            recurringIncomes = listOf(salary),
        )
        composeRule.onNodeWithTag("tx-recurring-income").assertDoesNotExist()
    }

    @Test
    fun a_transfer_from_a_contact_wallet_offers_recurring_incomes_and_names_the_occurrence() {
        val picked = mutableListOf<Int?>()
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.TRANSFER,
                amount = "300.00",
                date = "2026-08-01",
                sourceWalletId = marco.id,
                destinationWalletId = cash.id,
            ),
            wallets = listOf(cash, card, marco),
            categories = emptyList(),
            recurringCosts = listOf(rent),
            recurringIncomes = listOf(salary),
            onLinkPick = { picked.add(it) },
        )

        // Money in from a Contact Wallet receives a Recurring Income
        // (ADR-0027); the cost field never rides a Transfer.
        composeRule.onNodeWithTag("tx-recurring-cost").assertDoesNotExist()
        composeRule.onNodeWithTag("tx-recurring-income").performClick()
        composeRule.onNodeWithText("None").assertIsDisplayed()
        composeRule.onNodeWithText("Salary").performClick()

        assertEquals(listOf(1), picked)
        composeRule.onNodeWithText("Pays the occurrence of 2026-08-01.").assertIsDisplayed()

        // Picking None unlinks again (freeing the Occurrence on save).
        composeRule.onNodeWithTag("tx-recurring-income").performClick()
        composeRule.onNodeWithText("None").performClick()
        assertEquals(listOf(1, null), picked)
    }

    @Test
    fun a_transfer_to_a_contact_wallet_offers_recurring_costs_and_names_the_occurrence() {
        val picked = mutableListOf<Int?>()
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.TRANSFER,
                amount = "300.00",
                date = "2026-08-01",
                sourceWalletId = cash.id,
                destinationWalletId = marco.id,
            ),
            wallets = listOf(cash, card, marco),
            categories = emptyList(),
            recurringCosts = listOf(rent),
            recurringIncomes = listOf(salary),
            onLinkPick = { picked.add(it) },
        )

        // Money out to a Contact Wallet pays a Recurring Cost (ADR-0027);
        // the income field never rides a Transfer.
        composeRule.onNodeWithTag("tx-recurring-income").assertDoesNotExist()
        composeRule.onNodeWithTag("tx-recurring-cost").performClick()
        composeRule.onNodeWithText("None").assertIsDisplayed()
        composeRule.onNodeWithText("Rent").performClick()

        assertEquals(listOf(1), picked)
        composeRule.onNodeWithText("Pays the occurrence of 2026-08-01.").assertIsDisplayed()

        // Picking None unlinks again (freeing the Occurrence on save).
        composeRule.onNodeWithTag("tx-recurring-cost").performClick()
        composeRule.onNodeWithText("None").performClick()
        assertEquals(listOf(1, null), picked)
    }

    @Test
    fun contact_to_contact_transfers_never_carry_a_recurring_field() {
        val chiara = WalletDto(4, "Chiara", WalletType.CONTACT, "0.00", false, "2026-08-01T10:00:00Z")
        setForm(
            TransactionsViewModel.ModalState(
                type = TransactionType.TRANSFER,
                amount = "50.00",
                date = "2026-08-01",
                sourceWalletId = marco.id,
                destinationWalletId = chiara.id,
            ),
            wallets = listOf(cash, card, marco, chiara),
            categories = emptyList(),
            recurringCosts = listOf(rent),
            recurringIncomes = listOf(salary),
        )

        // Contact↔Contact is neither money in nor money out to the user:
        // neither picker renders (web issue #99 / ADR-0027).
        composeRule.onNodeWithTag("tx-recurring-cost").assertDoesNotExist()
        composeRule.onNodeWithTag("tx-recurring-income").assertDoesNotExist()
    }
}
