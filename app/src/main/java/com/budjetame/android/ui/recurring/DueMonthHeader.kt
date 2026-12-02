package com.budjetame.android.ui.recurring

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.budjetame.android.ui.common.LocalDisplayLocale
import com.budjetame.android.ui.theme.Slate700
import com.budjetame.android.util.Dates

/**
 * One Due Month section's header on the Recurring screen (web issue #134),
 * shared by the Costs and the Incomes sides: the month and the year in the
 * Account's Locale ("December 2026" / "Dicembre 2026"), in the Wallets
 * section header's exact style — label only, no total, no collapse. A past
 * month looks like any other: the red "N unpaid" badge stays the one
 * Backlog signal (web ADR-0025).
 */
@Composable
fun DueMonthHeader(month: String, modifier: Modifier = Modifier) {
    Text(
        text = Dates.dueMonthLabel(month, LocalDisplayLocale.current),
        style = MaterialTheme.typography.titleSmall,
        color = Slate700,
        modifier = modifier.padding(top = 12.dp, bottom = 2.dp),
    )
}
