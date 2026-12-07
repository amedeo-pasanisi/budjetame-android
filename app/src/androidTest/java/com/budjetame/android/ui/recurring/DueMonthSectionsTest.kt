package com.budjetame.android.ui.recurring

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.budjetame.android.data.api.IntervalUnit
import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.RecurringOccurrenceDto
import com.budjetame.android.data.recurringcost.RecurringCostDraft
import com.budjetame.android.data.recurringcost.RecurringCostGateway
import com.budjetame.android.data.recurringincome.RecurringIncomeDraft
import com.budjetame.android.data.recurringincome.RecurringIncomeGateway
import com.budjetame.android.ui.common.LedgerJump
import com.budjetame.android.ui.common.ProvideAccountLocale
import com.budjetame.android.ui.recurringcosts.RecurringCostsScreen
import com.budjetame.android.ui.recurringincomes.RecurringIncomesScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Recurring screen's Due Month sections (web issue #134), on both
 * sides and in both locales. The seeded lists are the issue's own examples
 * with today as 2 December 2026: a definition unpaid for December, one
 * paid a month ahead, one late since October, and a yearly one — plus a
 * frozen definition, which has no Due Month. The lists arrive in the
 * server's next-due order, so the screen must re-order them itself.
 */
@RunWith(AndroidJUnit4::class)
class DueMonthSectionsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun waitForText(text: String) {
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** The y of the one node reading [text], for top-to-bottom order checks. */
    private fun topOf(text: String) =
        composeRule.onNodeWithText(text).getUnclippedBoundsInRoot().top

    private fun assertTopToBottom(vararg texts: String) {
        val tops = texts.map { topOf(it) }
        assertEquals("expected top to bottom: ${texts.toList()}", tops.sorted(), tops)
    }

    // --- Costs ---

    @Test
    fun costs_sit_under_their_due_month_oldest_first() {
        val jumps = mutableListOf<LedgerJump>()
        composeRule.setContent {
            ProvideAccountLocale("en") {
                RecurringCostsScreen(SeededCosts(), onLedgerJump = { jumps += it })
            }
        }
        waitForText("October 2026")

        // Sections oldest month first, each card under its own header.
        assertTopToBottom(
            "October 2026", "Gym",
            "December 2026", "Rent",
            "February 2027", "Storage",
            "October 2027", "Insurance",
            "Frozen recurring costs (1)",
        )
        // A month that holds no definition is not shown.
        composeRule.onNodeWithText("November 2026").assertDoesNotExist()
        composeRule.onNodeWithText("January 2027").assertDoesNotExist()

        // The card shows the date that places it, with the "due" wording.
        composeRule.onNodeWithText("Every month · due 2026-10-05").assertExists()
        composeRule.onNodeWithText("Every month · due 2026-12-01").assertExists()
        // Paid ahead: the first month still owed, not the next due date.
        composeRule.onNodeWithText("Every month · due 2027-02-01").assertExists()
        composeRule.onNodeWithText("Every year · due 2027-10-15").assertExists()

        // A late definition appears once and keeps its badge.
        assertEquals(1, composeRule.onAllNodesWithText("Gym").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("3 unpaid").assertExists()
        composeRule.onNodeWithText("1 unpaid").assertExists()

        // The whole row still jumps to the ledger.
        composeRule.onNodeWithText("Gym").performClick()
        assertEquals(listOf<LedgerJump>(LedgerJump.RecurringCost(3)), jumps)

        // The frozen definition stays in its collapsed block, in no section.
        composeRule.onNodeWithText("Old lease").assertDoesNotExist()
        composeRule.onNodeWithText("Frozen recurring costs (1)").performClick()
        waitForText("Old lease")
        assertTrue(topOf("Old lease") > topOf("Frozen recurring costs (1)"))
        // A frozen row has no date: its line reads "Frozen".
        composeRule.onNodeWithText("Every month · Frozen").assertExists()
    }

    @Test
    fun costs_render_italian_headers_and_wording() {
        composeRule.setContent {
            ProvideAccountLocale("it") { RecurringCostsScreen(SeededCosts()) }
        }
        waitForText("Ottobre 2026")

        assertTopToBottom("Ottobre 2026", "Dicembre 2026", "Febbraio 2027", "Ottobre 2027")
        composeRule.onNodeWithText("Ogni mese · scadenza 5 ott 2026").assertExists()
        composeRule.onNodeWithText("Ogni anno · scadenza 15 ott 2027").assertExists()
        composeRule.onNodeWithText("3 non pagate").assertExists()
        composeRule.onNodeWithText("Uscite ricorrenti congelate (1)").assertExists()
    }

    // --- Incomes ---

    @Test
    fun incomes_sit_under_their_due_month_oldest_first() {
        val jumps = mutableListOf<LedgerJump>()
        composeRule.setContent {
            ProvideAccountLocale("en") {
                RecurringIncomesScreen(SeededIncomes(), onLedgerJump = { jumps += it })
            }
        }
        waitForText("October 2026")

        assertTopToBottom(
            "October 2026", "Freelance",
            "December 2026", "Salary",
            "February 2027", "Dividend",
            "Frozen recurring incomes (1)",
        )
        composeRule.onNodeWithText("Every month · due 2026-10-05").assertExists()
        composeRule.onNodeWithText("Every month · due 2026-12-01").assertExists()
        composeRule.onNodeWithText("Every month · due 2027-02-01").assertExists()
        assertEquals(1, composeRule.onAllNodesWithText("Freelance").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("3 unpaid").assertExists()

        composeRule.onNodeWithText("Freelance").performClick()
        assertEquals(listOf<LedgerJump>(LedgerJump.RecurringIncome(3)), jumps)

        composeRule.onNodeWithText("Old job").assertDoesNotExist()
        composeRule.onNodeWithText("Frozen recurring incomes (1)").performClick()
        waitForText("Old job")
    }

    @Test
    fun incomes_render_italian_headers_and_wording() {
        composeRule.setContent {
            ProvideAccountLocale("it") { RecurringIncomesScreen(SeededIncomes()) }
        }
        waitForText("Ottobre 2026")

        assertTopToBottom("Ottobre 2026", "Dicembre 2026", "Febbraio 2027")
        composeRule.onNodeWithText("Ogni mese · scadenza 5 ott 2026").assertExists()
        composeRule.onNodeWithText("3 non pagate").assertExists()
        composeRule.onNodeWithText("Entrate ricorrenti congelate (1)").assertExists()
    }
}

private fun cost(
    id: Int,
    name: String,
    nextDue: String?,
    nextUnpaid: String?,
    backlog: Int = 0,
    unit: IntervalUnit = IntervalUnit.MONTHS,
    frozen: Boolean = false,
) = RecurringCostDto(
    id = id,
    name = name,
    amount = "10.00",
    interval_value = 1,
    interval_unit = unit,
    start_date = "2026-01-01",
    next_due_date = nextDue,
    next_unpaid_occurrence_date = nextUnpaid,
    backlog_count = backlog,
    frozen = frozen,
    created_at = "2026-01-01T10:00:00Z",
)

/** The issue's examples, in the server's next-due order. */
private class SeededCosts : RecurringCostGateway {
    override suspend fun fetchRecurringCosts(includeFrozen: Boolean): List<RecurringCostDto> = listOf(
        cost(1, "Rent", nextDue = "2026-12-01", nextUnpaid = "2026-12-01", backlog = 1),
        // January paid in advance: nothing owed before February.
        cost(2, "Storage", nextDue = "2027-01-01", nextUnpaid = "2027-02-01"),
        // Unpaid for October, November and December.
        cost(3, "Gym", nextDue = "2027-01-05", nextUnpaid = "2026-10-05", backlog = 3),
        cost(4, "Insurance", nextDue = "2027-10-15", nextUnpaid = "2027-10-15", unit = IntervalUnit.YEARS),
        cost(7, "Old lease", nextDue = null, nextUnpaid = null, frozen = true),
    )
    override suspend fun createRecurringCost(draft: RecurringCostDraft): RecurringCostDto = error("unused")
    override suspend fun updateRecurringCost(id: Int, draft: RecurringCostDraft): RecurringCostDto = error("unused")
    override suspend fun freezeRecurringCost(id: Int): RecurringCostDto = error("unused")
    override suspend fun unfreezeRecurringCost(id: Int): RecurringCostDto = error("unused")
    override suspend fun deleteRecurringCost(id: Int): RecurringCostDto = error("unused")
    override suspend fun undoRecurringCostDelete(row: RecurringCostDto): RecurringCostDto = error("unused")
    override suspend fun fetchOccurrences(id: Int): List<RecurringOccurrenceDto> = error("unused")
    override suspend fun fetchNextUnpaidOccurrences(
        id: Int,
        count: Int,
        freedLinkIds: List<Int>,
    ): List<String> = error("unused")
    override suspend fun setOccurrenceSkipped(id: Int, occurrenceDate: String, skipped: Boolean): List<RecurringOccurrenceDto> = error("unused")
}

private fun income(
    id: Int,
    name: String,
    nextDue: String?,
    nextUnpaid: String?,
    backlog: Int = 0,
    frozen: Boolean = false,
) = RecurringIncomeDto(
    id = id,
    name = name,
    amount = "10.00",
    interval_value = 1,
    interval_unit = IntervalUnit.MONTHS,
    start_date = "2026-01-01",
    next_due_date = nextDue,
    next_unpaid_occurrence_date = nextUnpaid,
    backlog_count = backlog,
    frozen = frozen,
    created_at = "2026-01-01T10:00:00Z",
)

private class SeededIncomes : RecurringIncomeGateway {
    override suspend fun fetchRecurringIncomes(includeFrozen: Boolean): List<RecurringIncomeDto> = listOf(
        income(1, "Salary", nextDue = "2026-12-01", nextUnpaid = "2026-12-01", backlog = 1),
        income(2, "Dividend", nextDue = "2027-01-01", nextUnpaid = "2027-02-01"),
        income(3, "Freelance", nextDue = "2027-01-05", nextUnpaid = "2026-10-05", backlog = 3),
        income(4, "Old job", nextDue = null, nextUnpaid = null, frozen = true),
    )
    override suspend fun createRecurringIncome(draft: RecurringIncomeDraft): RecurringIncomeDto = error("unused")
    override suspend fun updateRecurringIncome(id: Int, draft: RecurringIncomeDraft): RecurringIncomeDto = error("unused")
    override suspend fun freezeRecurringIncome(id: Int): RecurringIncomeDto = error("unused")
    override suspend fun unfreezeRecurringIncome(id: Int): RecurringIncomeDto = error("unused")
    override suspend fun deleteRecurringIncome(id: Int): RecurringIncomeDto = error("unused")
    override suspend fun undoRecurringIncomeDelete(row: RecurringIncomeDto): RecurringIncomeDto = error("unused")
    override suspend fun fetchOccurrences(id: Int): List<RecurringOccurrenceDto> = error("unused")
    override suspend fun fetchNextUnpaidOccurrences(
        id: Int,
        count: Int,
        freedLinkIds: List<Int>,
    ): List<String> = error("unused")
    override suspend fun setOccurrenceSkipped(id: Int, occurrenceDate: String, skipped: Boolean): List<RecurringOccurrenceDto> = error("unused")
}
