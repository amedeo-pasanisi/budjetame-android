package com.budjetame.android.ui.transactions

import com.budjetame.android.ui.common.parseAmountInput
import java.math.BigDecimal
import java.math.RoundingMode

/*
 * Whole cents, the unit a Shared Expense splits in (the server's rule):
 * amounts typed or read from the wire become Long cents for the arithmetic
 * and go back to decimal text ("12.30") for the form and the wire.
 */

/** A parsed amount as integer cents, the one place the form rounds. */
fun amountCents(amount: BigDecimal): Long = amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong()

/** Typed or wire text as cents (the tolerant Amount Input: "12,3" too);
 * null for blank or invalid text. */
fun centsOf(text: String?): Long? = text?.let(::parseAmountInput)?.let(::amountCents)

/** Cents as an amount with two decimals. */
fun centsAmount(cents: Long): BigDecimal = BigDecimal.valueOf(cents, 2)

/** Cents as decimal text, "12.30". */
fun centsText(cents: Long): String = centsAmount(cents).toPlainString()
