package com.budjetame.android.ui.dashboard

import com.budjetame.android.data.api.CategorySliceDto
import com.budjetame.android.data.api.CategoryType
import com.budjetame.android.ui.common.LedgerDateRange
import com.budjetame.android.ui.common.LedgerJump
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What a row under the dashboard's category pie asks of the ledger (ticket
 * #74, web issue #137): the row's Category and the month the pie is
 * showing, first day to last; the Uncategorized row asks for Uncategorized
 * with the type of the side showing.
 */
class PieLedgerJumpTest {

    private val food = CategorySliceDto(category_id = 7, name = "Food", icon = "🍕", color = "#ff0000", amount = "420.00")
    private val uncategorized = CategorySliceDto(category_id = null, name = "Uncategorized", amount = "12.00")
    private val december = LedgerDateRange(from = "2026-12-01", to = "2026-12-31")

    @Test
    fun `a Category row on the Expenses side jumps to that Category and the month's first and last day`() {
        assertEquals(
            LedgerJump.Category(7, december),
            pieRowLedgerJump(food, PieSide.EXPENSE, YearMonth.of(2026, 12)),
        )
    }

    @Test
    fun `a Category row on the Incomes side jumps the same way, with no type`() {
        assertEquals(
            LedgerJump.Category(7, december),
            pieRowLedgerJump(food, PieSide.INCOME, YearMonth.of(2026, 12)),
        )
    }

    @Test
    fun `the Uncategorized row jumps to Uncategorized with the type of the side showing`() {
        assertEquals(
            LedgerJump.Uncategorized(CategoryType.EXPENSE, december),
            pieRowLedgerJump(uncategorized, PieSide.EXPENSE, YearMonth.of(2026, 12)),
        )
        assertEquals(
            LedgerJump.Uncategorized(CategoryType.INCOME, december),
            pieRowLedgerJump(uncategorized, PieSide.INCOME, YearMonth.of(2026, 12)),
        )
    }

    @Test
    fun `the month's last day follows the calendar`() {
        assertEquals(
            LedgerJump.Category(7, LedgerDateRange(from = "2024-02-01", to = "2024-02-29")),
            pieRowLedgerJump(food, PieSide.EXPENSE, YearMonth.of(2024, 2)),
        )
        assertEquals(
            LedgerJump.Category(7, LedgerDateRange(from = "2026-04-01", to = "2026-04-30")),
            pieRowLedgerJump(food, PieSide.EXPENSE, YearMonth.of(2026, 4)),
        )
    }
}
