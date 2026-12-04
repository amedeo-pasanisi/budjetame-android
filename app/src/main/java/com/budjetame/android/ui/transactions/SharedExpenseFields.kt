package com.budjetame.android.ui.transactions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.budjetame.android.R
import com.budjetame.android.data.api.CategoryDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.ui.common.LocalDisplayLocale
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.ui.common.resolve
import com.budjetame.android.ui.common.fieldErrorSupportingText
import com.budjetame.android.util.Money
import java.math.BigDecimal

/** What the "Split with others" part of the form reports back (issue #90);
 * #91 adds the payer, the split mode and the typed Shares here. */
class SplitActions(
    val onToggle: () -> Unit = {},
    val onIncludeMeChange: (Boolean) -> Unit = {},
    val onQueryChange: (String) -> Unit = {},
    val onAdd: (Int) -> Unit = {},
    val onAddFirstMatch: () -> Unit = {},
    val onRemove: (Int) -> Unit = {},
)

/** The "Split with others" switch row under the type selector: the whole
 * row toggles it, announced as one switch. */
@Composable
internal fun SplitSwitch(on: Boolean, enabled: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = { onToggle() })
            .testTag("tx-split"),
    ) {
        Text(
            text = stringResource(R.string.transaction_form_split),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        // The row carries the toggle; the Switch only shows its state.
        Switch(checked = on, onCheckedChange = null, enabled = enabled)
    }
}

/**
 * The Shared Expense fields (web SharedExpenseForm.tsx), between the
 * Description and the error banner: the Wallet I paid with and its
 * balance preview (the Transaction form's Cash warning), the people it was
 * for with their Shares, my Share's Category while I am one of them, and
 * the line saying what Save writes.
 */
@Composable
internal fun SharedExpenseFields(
    modal: TransactionsViewModel.ModalState,
    split: SplitView,
    wallets: List<WalletDto>,
    categories: List<CategoryDto>,
    actions: SplitActions,
    onWalletChange: (Int) -> Unit,
    onCategoryChange: (Int?) -> Unit,
    onAddWallet: (WalletFieldTarget) -> Unit,
    onAddCategory: () -> Unit,
) {
    WalletSelectField(
        label = stringResource(R.string.shared_expense_form_wallet),
        wallets = split.payingWallets,
        value = modal.walletId,
        error = modal.fieldErrors[TransactionFields.WALLET],
        enabled = true,
        onChange = onWalletChange,
        onAdd = { onAddWallet(WalletFieldTarget.WALLET) },
        tag = "split-wallet",
        modifier = Modifier.padding(top = 12.dp),
    )

    // Paying the whole amount moves the paying Wallet like an Expense of it.
    BalancePreview(modal = modal, wallets = wallets)

    SplitPeople(split = split, error = modal.fieldErrors[TransactionFields.PEOPLE], actions = actions)

    if (split.includeMe) {
        CategoryField(
            categories = matchingCategories(categories, TransactionType.EXPENSE),
            value = modal.categoryId,
            onChange = onCategoryChange,
            onAdd = onAddCategory,
            label = stringResource(R.string.shared_expense_form_category),
            noneLabel = stringResource(R.string.common_uncategorized),
            modifier = Modifier.padding(top = 12.dp),
        )
    }

    Text(
        text = stringResource(
            if (split.includeMe) R.string.shared_expense_form_hint else R.string.shared_expense_form_hint_without_me,
        ),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp),
    )
}

/** "For": the Me box with my Share, the added people as chips (name,
 * Share, ✕) in wallet order, and the search with its suggestions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SplitPeople(split: SplitView, error: UiText?, actions: SplitActions) {
    Column(modifier = Modifier.padding(top = 12.dp)) {
        Text(
            text = stringResource(R.string.shared_expense_form_people),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = stringResource(R.string.shared_expense_form_people_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = split.includeMe,
                    role = Role.Checkbox,
                    onValueChange = actions.onIncludeMeChange,
                )
                .testTag("split-me"),
        ) {
            Checkbox(checked = split.includeMe, onCheckedChange = null)
            Text(
                text = stringResource(R.string.shared_expense_form_me),
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp),
            )
            split.myShare?.let { ShareText(it) }
        }

        if (split.people.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                split.people.forEach { person -> PersonChip(person, onRemove = { actions.onRemove(person.wallet.id) }) }
            }
        }

        if (split.contacts.isEmpty()) {
            Text(
                text = stringResource(R.string.shared_expense_form_no_contacts),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            PeoplePicker(split = split, actions = actions)
        }

        error?.let {
            Text(
                text = it.resolve(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .testTag("split-people-error"),
            )
        }
    }
}

@Composable
private fun ShareText(share: BigDecimal) {
    Text(
        text = Money.formatEuros(share.toPlainString(), LocalDisplayLocale.current),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PersonChip(person: SplitPerson, onRemove: () -> Unit) {
    val removeLabel = stringResource(R.string.shared_expense_form_remove, person.wallet.name)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.testTag("split-person-${person.wallet.id}"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
            Text(person.wallet.name, style = MaterialTheme.typography.bodySmall)
            person.share?.let {
                Text(" · ", style = MaterialTheme.typography.bodySmall)
                ShareText(it)
            }
            IconButton(onClick = onRemove, modifier = Modifier.semantics { contentDescription = removeLabel }) {
                Icon(Icons.Filled.Close, contentDescription = null)
            }
        }
    }
}

/** The "Add someone…" search: Enter adds the first match; while nothing
 * is typed, up to five one-tap suggestions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PeoplePicker(split: SplitView, actions: SplitActions) {
    val addLabel = stringResource(R.string.shared_expense_form_add_label)
    OutlinedTextField(
        value = split.query,
        onValueChange = actions.onQueryChange,
        placeholder = { Text(stringResource(R.string.shared_expense_form_add)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { actions.onAddFirstMatch() }),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .semantics { contentDescription = addLabel }
            .testTag("split-search"),
    )
    val offered = if (split.query.isBlank()) split.suggestions else split.matches
    if (split.query.isNotBlank() && offered.isEmpty()) {
        Text(
            text = stringResource(R.string.shared_expense_form_add_none),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    if (offered.isNotEmpty()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 4.dp),
        ) {
            if (split.query.isBlank()) {
                Text(
                    text = stringResource(R.string.shared_expense_form_suggested),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            offered.forEach { wallet ->
                val label = stringResource(R.string.shared_expense_form_add_person, wallet.name)
                TextButton(
                    onClick = { actions.onAdd(wallet.id) },
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .semantics { contentDescription = label }
                        .testTag("split-offer-${wallet.id}"),
                ) {
                    Text("+ ${wallet.name}")
                }
            }
        }
    }
}
