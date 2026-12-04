package com.budjetame.android.ui.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.budjetame.android.R
import com.budjetame.android.data.api.CategoryDto
import com.budjetame.android.data.api.CategoryType
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.ui.common.LocalDisplayLocale
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.ui.common.fieldErrorSupportingText
import com.budjetame.android.ui.common.resolve
import com.budjetame.android.ui.theme.Red600
import com.budjetame.android.ui.theme.Slate500
import com.budjetame.android.util.Dates

/** What a Shared Expense card reports back (issue #98), by bundle key. */
class BundleCardActions(
    val onWalletChange: (String, Int?) -> Unit = { _, _ -> },
    val onCategoryChange: (String, Int?) -> Unit = { _, _ -> },
    val onApprove: (String) -> Unit = {},
    val onDiscard: (String) -> Unit = {},
)

private val CARD_SLATE_100 = Color(0xFFF1F5F9)

/**
 * A Shared Expense the Assistant wrote, as one card in the pinned Drafts
 * block (issue #98, web #161's DraftBundleCard): "Shared expense · its
 * Description" and the date, "Paid by …" when a contact paid, the lines —
 * "Transfer → person" (or "Person to choose") and "Expense · your share" —
 * each with its signed amount, then the "Paid with" and Category pickers
 * asked once, and one Approve and one Discard for the whole.
 */
@Composable
internal fun DraftBundleCardView(
    card: DraftBundleCard,
    wallets: List<WalletDto>,
    categories: List<CategoryDto>,
    actions: BundleCardActions,
) {
    val locale = LocalDisplayLocale.current
    val title = stringResource(R.string.drafts_bundle_title)
    val description = card.first.description?.trim()?.takeIf { it.isNotEmpty() }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("draft-bundle-${card.key}"),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (description == null) title else "$title · $description",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val date = card.first.date
                if (date == null) {
                    MissingMark(stringResource(R.string.drafts_missing_date), modifier = Modifier.padding(start = 8.dp))
                } else {
                    Text(
                        text = Dates.ledgerDate(date, locale),
                        fontSize = 12.sp,
                        color = Slate500,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            card.payer?.let { payer ->
                Text(
                    text = stringResource(R.string.drafts_bundle_paid_by, payer.name),
                    fontSize = 12.sp,
                    color = Slate500,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            val linesLabel = stringResource(R.string.drafts_bundle_lines)
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .padding(top = 8.dp)
                    .semantics { contentDescription = linesLabel },
            ) {
                card.lines.forEach { line ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            if (line.type == TransactionType.TRANSFER) {
                                LineText("${stringResource(R.string.drafts_type_transfer)} →")
                                val person = line.destination_wallet_id?.let { id -> wallets.find { it.id == id }?.name }
                                if (person == null) {
                                    MissingMark(stringResource(R.string.drafts_bundle_person_missing))
                                } else {
                                    LineText(person)
                                }
                            } else {
                                LineText(
                                    "${stringResource(R.string.drafts_type_expense)} · " +
                                        (card.payer?.name ?: stringResource(R.string.drafts_bundle_own_share)),
                                )
                            }
                        }
                        val amount = draftSignedAmount(line, locale)
                        if (amount == null) {
                            MissingMark(stringResource(R.string.drafts_missing_amount), modifier = Modifier.padding(start = 8.dp))
                        } else {
                            Text(
                                text = amount,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                }
            }

            if (card.asksWallet || card.asksCategory) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    if (card.asksWallet) {
                        BundleSelect(
                            label = stringResource(R.string.shared_expense_form_wallet),
                            none = stringResource(R.string.drafts_bundle_wallet_choose),
                            options = card.payingWallets.map { it.id to it.name },
                            selected = card.walletId,
                            offerNone = false,
                            error = card.walletError,
                            onSelect = { actions.onWalletChange(card.key, it) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("bundle-wallet-${card.key}"),
                        )
                    }
                    if (card.asksCategory) {
                        BundleSelect(
                            label = stringResource(R.string.shared_expense_form_category),
                            none = stringResource(R.string.common_uncategorized),
                            options = categories.filter { it.type == CategoryType.EXPENSE }.map { it.id to it.name },
                            selected = card.categoryId,
                            offerNone = true,
                            error = null,
                            onSelect = { actions.onCategoryChange(card.key, it) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("bundle-category-${card.key}"),
                        )
                    }
                }
            }

            card.error?.let {
                Text(
                    text = it.resolve(),
                    style = MaterialTheme.typography.bodySmall,
                    color = Red600,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            HorizontalDivider(modifier = Modifier.padding(top = 8.dp), color = CARD_SLATE_100)
            Text(
                text = stringResource(R.string.drafts_bundle_hint),
                fontSize = 12.sp,
                color = Slate500,
                modifier = Modifier.padding(top = 8.dp),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            ) {
                Button(
                    onClick = { actions.onApprove(card.key) },
                    enabled = !card.approving,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = BUNDLE_ACTION_PADDING,
                    modifier = Modifier.height(32.dp),
                ) { Text(stringResource(R.string.drafts_approve), fontSize = 12.sp) }
                OutlinedButton(
                    onClick = { actions.onDiscard(card.key) },
                    enabled = !card.approving,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = BUNDLE_ACTION_PADDING,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Red600),
                    modifier = Modifier.height(32.dp),
                ) { Text(stringResource(R.string.drafts_discard), fontSize = 12.sp) }
            }
        }
    }
}

private val BUNDLE_ACTION_PADDING = PaddingValues(horizontal = 12.dp)

@Composable
private fun LineText(text: String) {
    Text(text = text, fontSize = 13.sp, color = Slate500, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** A card picker: [none] is the empty choice — offered as an option only
 * when [offerNone] (Uncategorized), else just the placeholder text. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BundleSelect(
    label: String,
    none: String,
    options: List<Pair<Int, String>>,
    selected: Int?,
    offerNone: Boolean,
    error: UiText?,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }, modifier = modifier) {
        OutlinedTextField(
            value = options.find { it.first == selected }?.second ?: none,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            isError = error != null,
            supportingText = fieldErrorSupportingText(error),
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (offerNone) {
                DropdownMenuItem(text = { Text(none) }, onClick = {
                    onSelect(null)
                    expanded = false
                })
            }
            options.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = {
                    onSelect(id)
                    expanded = false
                })
            }
        }
    }
}
