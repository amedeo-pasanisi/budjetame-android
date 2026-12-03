package com.budjetame.android.ui.common

import com.budjetame.android.data.api.CategoryType

/**
 * The ledger's date range a jump may carry (ticket #74, web issue #137):
 * two inclusive Europe/Rome days in the API's YYYY-MM-DD form. One value,
 * both days or neither — a jump never carries half a range.
 */
data class LedgerDateRange(val from: String, val to: String)

/**
 * A ledger jump (ADR-0004, web issue #90, extended to the Recurring cards
 * by web ADR-0026 / ticket #46, and to the dashboard pie's rows by
 * ADR-0011 / ticket #74): a Wallet, Category, or Recurring
 * definition row's whole-surface tap asks the Transactions tab to open its
 * ledger already filtered to exactly that entity — the previous filters,
 * search, and open Filters panel all reset with the jump, and a Frozen
 * Wallet's history lands read-only. The request is shell state: it is held
 * pending until the Transactions screen applies it (seeding a first-ever
 * visit's initial fetch, or replacing the filters of an already-alive
 * ViewModel) and consumes it exactly once.
 *
 * The dashboard pie's jumps are the only ones that carry dates — the month
 * the pie is showing — and, for its Uncategorized row, a type; every other
 * jump leaves both empty, which is also what clears the ones a pie jump
 * left behind.
 */
sealed interface LedgerJump {
    /** Filter the ledger to one Wallet (its type section row, frozen or
     * not — a frozen one lands on the read-only banner). */
    data class Wallet(val walletId: Int) : LedgerJump

    /** Filter the ledger to one Category. The Categories screen's row
     * sends no [range] — all time; a row under the dashboard pie sends the
     * pie's month. The Category already implies its type, so the jump
     * never names one. */
    data class Category(val categoryId: Int, val range: LedgerDateRange? = null) : LedgerJump

    /** Filter the ledger to the Uncategorized Expenses or Incomes of a
     * month — the dashboard pie's Uncategorized row. No Category is there
     * to imply the type, so the jump names the [side] that was showing: a
     * Category type, because only an Expense or an Income can be
     * Uncategorized (CONTEXT.md). */
    data class Uncategorized(val side: CategoryType, val range: LedgerDateRange) : LedgerJump

    /** Filter the ledger to one Recurring Cost — its linked Transactions
     * (the Recurring screen's card main tap, web ADR-0026). A Recurring
     * Cost and a Recurring Income may share an id, so the kinds stay
     * separate: each maps to its own recurring filter kind. */
    data class RecurringCost(val recurringCostId: Int) : LedgerJump

    /** Filter the ledger to one Recurring Income — its linked Transactions
     * (the Recurring screen's card main tap, web ADR-0026). */
    data class RecurringIncome(val recurringIncomeId: Int) : LedgerJump
}
