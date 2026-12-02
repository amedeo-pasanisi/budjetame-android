package com.budjetame.android.ui.recurring

import com.budjetame.android.data.api.RecurringDefinition

/**
 * The Recurring screen's one order and its Due Month sections (web issue
 * #134, the web's recurringDisplay.ts), shared by the Costs and the Incomes
 * sides through the RecurringDefinition fields they read (ADR-0011 leaves
 * the display layer free to share pure logic).
 */

/**
 * Definitions ordered by the date of their oldest Unpaid, un-Skipped
 * Occurrence ascending, ties by name case-insensitively — the one order the
 * Recurring screen renders, and the date that places each one in its Due
 * Month section. Not the next due date: that one ignores payments, so a
 * definition paid ahead would sort into a month with nothing left to pay.
 * Locally upserted rows go through here too. A frozen definition carries
 * no such date; the Frozen Recurring section falls back to the name.
 */
fun <T : RecurringDefinition> sortByDueDate(definitions: List<T>): List<T> =
    definitions.sortedWith(
        compareBy<RecurringDefinition> { it.next_unpaid_occurrence_date ?: "" }
            .thenBy { it.name.lowercase() },
    )

/** One Due Month section of the Recurring screen: the month as "YYYY-MM"
 * and the definitions it holds, in the screen's one order. */
data class DueMonthSection<T>(val month: String, val items: List<T>)

/**
 * Active definitions grouped by Due Month (CONTEXT.md): the month of each
 * one's oldest Unpaid, un-Skipped Occurrence — past, current or future.
 * Sections run oldest month first, rows inside by that date and then by
 * name ([sortByDueDate]), whatever order the definitions arrive in. Each
 * definition appears once and only months that hold one appear. Frozen
 * definitions have no Due Month: pass the active ones only.
 */
fun <T : RecurringDefinition> dueMonthSections(definitions: List<T>): List<DueMonthSection<T>> =
    sortByDueDate(definitions)
        .groupBy { it.next_unpaid_occurrence_date.orEmpty().take(7) }
        .map { (month, items) -> DueMonthSection(month, items) }
