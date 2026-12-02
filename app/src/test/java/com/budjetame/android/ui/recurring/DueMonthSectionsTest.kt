package com.budjetame.android.ui.recurring

import com.budjetame.android.data.api.IntervalUnit
import com.budjetame.android.data.api.RecurringCostDto
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure JVM tests for the Recurring screen's one order and its Due Month
 * sections (web issue #134), shared by the Costs and the Incomes sides. */
class DueMonthSectionsTest {

    @Test
    fun `definitions order by their oldest unpaid occurrence, not the next due date, with case-insensitive name ties`() {
        val seeded = listOf(
            // Paid ahead: due again in September but nothing owed before October.
            cost(1, "Rent", nextDue = "2026-09-01", nextUnpaid = "2026-10-01"),
            cost(2, "Netflix", nextDue = "2026-09-15", nextUnpaid = "2026-08-15"),
            cost(3, "Gym", nextDue = "2026-09-15", nextUnpaid = "2026-08-15"),
            cost(4, "gym", nextDue = "2026-09-15", nextUnpaid = "2026-08-15"),
            // Late since July although its next due date is the latest.
            cost(5, "Insurance", nextDue = "2026-12-20", nextUnpaid = "2026-07-20"),
        )
        val sorted = sortByDueDate(seeded)
        assertEquals(listOf(5, 3, 4, 2, 1), sorted.map { it.id })
    }

    // --- Due Month sections: the issue's examples, today being 2 December 2026 ---

    @Test
    fun `definitions group into one section per Due Month, oldest month first`() {
        val sections = dueMonthSections(
            // In no particular order: the grouping keeps the one order itself.
            listOf(
                // Yearly, next unpaid in October 2027.
                cost(1, "Insurance", nextDue = "2027-10-15", nextUnpaid = "2027-10-15"),
                // January already paid in advance: the first month still owed.
                cost(2, "Rent", nextDue = "2027-01-01", nextUnpaid = "2027-02-01"),
                // Unpaid since October: once, under its oldest unpaid month.
                cost(3, "Gym", nextDue = "2027-01-05", nextUnpaid = "2026-10-05"),
                cost(4, "Phone", nextDue = "2026-12-20", nextUnpaid = "2026-12-20"),
                cost(5, "Car", nextDue = "2026-12-03", nextUnpaid = "2026-12-03"),
                cost(6, "Bus", nextDue = "2026-12-03", nextUnpaid = "2026-12-03"),
            ),
        )

        assertEquals(
            listOf(
                "2026-10" to listOf("Gym"),
                "2026-12" to listOf("Bus", "Car", "Phone"),
                "2027-02" to listOf("Rent"),
                "2027-10" to listOf("Insurance"),
            ),
            sections.map { section -> section.month to section.items.map { it.name } },
        )
    }

    @Test
    fun `no definitions make no sections`() {
        assertEquals(emptyList<DueMonthSection<RecurringCostDto>>(), dueMonthSections(emptyList<RecurringCostDto>()))
    }

    private fun cost(id: Int, name: String, nextDue: String, nextUnpaid: String) = RecurringCostDto(
        id = id,
        name = name,
        amount = "10.00",
        interval_value = 1,
        interval_unit = IntervalUnit.MONTHS,
        // Every definition always carries a start date (ADR-0024).
        start_date = "2026-08-01",
        next_due_date = nextDue,
        next_unpaid_occurrence_date = nextUnpaid,
        created_at = "2026-08-01T10:00:00Z",
    )
}
