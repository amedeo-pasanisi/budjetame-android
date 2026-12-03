package com.budjetame.android.ui.dashboard

import com.budjetame.android.data.api.CategorySliceDto
import com.budjetame.android.data.api.CategoryType
import com.budjetame.android.ui.common.LedgerDateRange
import com.budjetame.android.ui.common.LedgerJump
import com.budjetame.android.util.Dates
import java.time.YearMonth

/**
 * What a row under the category pie asks of the ledger (ADR-0011, ticket
 * #74, web issue #137): the row's Category and the month the pie is
 * showing, first day to last. The pie buckets months in Europe/Rome and
 * the ledger's from/to are inclusive Rome days, so the listed Transactions
 * add up to the row's figure. A Category implies its type, so its jump
 * sends none; the Uncategorized row (`category_id` null) has no Category
 * to imply one and sends the side showing instead. The month is copied
 * into the jump here, at the tap, and never tracked afterwards: the pie's
 * month and the ledger's dates change independently from then on.
 */
fun pieRowLedgerJump(slice: CategorySliceDto, side: PieSide, month: YearMonth): LedgerJump {
    val range = LedgerDateRange(
        from = Dates.toApiDay(month.atDay(1)),
        to = Dates.toApiDay(month.atEndOfMonth()),
    )
    val categoryId = slice.category_id
    return if (categoryId != null) {
        LedgerJump.Category(categoryId, range)
    } else {
        LedgerJump.Uncategorized(
            side = when (side) {
                PieSide.EXPENSE -> CategoryType.EXPENSE
                PieSide.INCOME -> CategoryType.INCOME
            },
            range = range,
        )
    }
}
