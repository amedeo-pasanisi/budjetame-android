package com.budjetame.android.ui.transactions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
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

/** What the "Split with others" part of the form reports back (issues #90,
 * #91). */
class SharedExpenseActions(
    val onToggle: () -> Unit = {},
    val onIncludeMeChange: (Boolean) -> Unit = {},
    val onQueryChange: (String) -> Unit = {},
    val onAdd: (Int) -> Unit = {},
    val onAddFirstMatch: () -> Unit = {},
    val onRemove: (Int) -> Unit = {},
    /** "Paid by": null = me, else a Contact Wallet id. */
    val onPayerChange: (Int?) -> Unit = {},
    /** "Split": Equally (false) or By amount (true). */
    val onTypedChange: (Boolean) -> Unit = {},
    /** A typed Share: null = mine, else a Contact Wallet id. */
    val onShareChange: (Int?, String) -> Unit = { _, _ -> },
    /** My own Share while a Contact Wallet paid. */
    val onOwnShareChange: (String) -> Unit = {},
)

/** The "Split with others" switch row under the type selector: the whole
 * row toggles it, announced as one switch. */
@Composable
internal fun SharedExpenseSwitch(on: Boolean, enabled: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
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
    sharedExpense: SharedExpenseView,
    wallets: List<WalletDto>,
    categories: List<CategoryDto>,
    actions: SharedExpenseActions,
    onWalletChange: (Int) -> Unit,
    onCategoryChange: (Int?) -> Unit,
    onAddWallet: (WalletFieldTarget) -> Unit,
    onAddCategory: () -> Unit,
) {
    PayerField(sharedExpense = sharedExpense, onChange = actions.onPayerChange, modifier = Modifier.padding(top = 12.dp))

    // A Contact Wallet that paid (#91): only my own Share (the amount field,
    // relabelled) and its Category — no paying Wallet, no people.
    val payer = sharedExpense.payer
    if (payer != null) {
        CategoryField(
            categories = matchingCategories(categories, TransactionType.EXPENSE),
            value = modal.categoryId,
            onChange = onCategoryChange,
            onAdd = onAddCategory,
            label = stringResource(R.string.shared_expense_form_category),
            noneLabel = stringResource(R.string.common_uncategorized),
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            text = stringResource(R.string.shared_expense_form_hint_contact_paid, payer.name),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp),
        )
        return
    }

    WalletSelectField(
        label = stringResource(R.string.shared_expense_form_wallet),
        wallets = sharedExpense.payingWallets,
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

    ShareModeField(typed = sharedExpense.typed, onChange = actions.onTypedChange)

    PeopleField(sharedExpense = sharedExpense, error = modal.fieldErrors[TransactionFields.PEOPLE], actions = actions)

    if (sharedExpense.includeMe) {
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
            if (sharedExpense.includeMe) R.string.shared_expense_form_hint else R.string.shared_expense_form_hint_without_me,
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
private fun PeopleField(sharedExpense: SharedExpenseView, error: UiText?, actions: SharedExpenseActions) {
    Column(modifier = Modifier.padding(top = 12.dp)) {
        Text(
            text = stringResource(R.string.shared_expense_form_people),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = stringResource(
                if (sharedExpense.typed) R.string.shared_expense_form_people_hint_typed else R.string.shared_expense_form_people_hint,
            ),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (sharedExpense.typed) {
            TypedShares(sharedExpense = sharedExpense, actions = actions)
        } else {
            EqualPeople(sharedExpense = sharedExpense, actions = actions)
        }

        if (sharedExpense.contacts.isEmpty()) {
            Text(
                text = stringResource(R.string.shared_expense_form_no_contacts),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            PeoplePicker(sharedExpense = sharedExpense, actions = actions)
        }

        if (sharedExpense.typed) {
            sharedExpense.leftToAssign?.let { left ->
                Text(
                    text = stringResource(
                        R.string.shared_expense_form_shares_left,
                        Money.formatEuros(left.toPlainString(), LocalDisplayLocale.current),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .testTag("split-left"),
                )
            }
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

/** Equally: the Me box with my Share, and the added people as chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EqualPeople(sharedExpense: SharedExpenseView, actions: SharedExpenseActions) {
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = sharedExpense.includeMe,
                    role = Role.Checkbox,
                    onValueChange = actions.onIncludeMeChange,
                )
                .testTag("split-me"),
        ) {
            Checkbox(checked = sharedExpense.includeMe, onCheckedChange = null)
            Text(
                text = stringResource(R.string.shared_expense_form_me),
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp),
            )
            sharedExpense.myShare?.let { ShareText(it) }
        }

        if (sharedExpense.people.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                sharedExpense.people.forEach { person -> PersonChip(person, onRemove = { actions.onRemove(person.wallet.id) }) }
            }
        }
    }
}

/** By amount (#91): a Me row (no ✕) and one row per added person, each
 * with its Share in an Amount Input; I am in exactly when mine is filled. */
@Composable
private fun TypedShares(sharedExpense: SharedExpenseView, actions: SharedExpenseActions) {
    Column(modifier = Modifier.padding(top = 4.dp)) {
        TypedShareRow(
            name = stringResource(R.string.shared_expense_form_me),
            label = stringResource(R.string.shared_expense_form_share_me),
            value = sharedExpense.myTypedShare,
            onChange = { actions.onShareChange(null, it) },
            tag = "split-share-me",
            onRemove = null,
        )
        sharedExpense.people.forEach { person ->
            TypedShareRow(
                name = person.wallet.name,
                label = stringResource(R.string.shared_expense_form_share, person.wallet.name),
                value = person.typedShare,
                onChange = { actions.onShareChange(person.wallet.id, it) },
                tag = "split-share-${person.wallet.id}",
                onRemove = { actions.onRemove(person.wallet.id) },
                removeLabel = stringResource(R.string.shared_expense_form_remove, person.wallet.name),
            )
        }
    }
}

@Composable
private fun TypedShareRow(
    name: String,
    label: String,
    value: String,
    onChange: (String) -> Unit,
    tag: String,
    onRemove: (() -> Unit)?,
    removeLabel: String = "",
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            placeholder = { Text(stringResource(R.string.transaction_form_amount_placeholder)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier
                .width(120.dp)
                .semantics { contentDescription = label }
                .testTag(tag),
        )
        if (onRemove != null) {
            IconButton(onClick = onRemove, modifier = Modifier.semantics { contentDescription = removeLabel }) {
                Icon(Icons.Filled.Close, contentDescription = null)
            }
        } else {
            // The Me row has no ✕: a spacer of its width keeps the inputs aligned.
            Spacer(modifier = Modifier.size(48.dp))
        }
    }
}

/** "Split": Equally or By amount, as two radio buttons. */
@Composable
private fun ShareModeField(typed: Boolean, onChange: (Boolean) -> Unit) {
    Column(modifier = Modifier.padding(top = 12.dp)) {
        Text(
            text = stringResource(R.string.shared_expense_form_split),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Row(modifier = Modifier.selectableGroup()) {
            listOf(
                false to R.string.shared_expense_form_split_equal,
                true to R.string.shared_expense_form_split_typed,
            ).forEach { (option, label) ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .selectable(selected = typed == option, role = Role.RadioButton, onClick = { onChange(option) })
                        .padding(end = 16.dp)
                        .testTag(if (option) "split-mode-typed" else "split-mode-equal"),
                ) {
                    RadioButton(selected = typed == option, onClick = null)
                    Text(stringResource(label), modifier = Modifier.padding(start = 4.dp))
                }
            }
        }
    }
}

/** "Paid by": Me first, then my active Contact Wallets. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PayerField(sharedExpense: SharedExpenseView, onChange: (Int?) -> Unit, modifier: Modifier = Modifier) {
    // Resolved here: the menu is its own window (ADR-0010).
    val me = stringResource(R.string.shared_expense_form_me)
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }, modifier = modifier) {
        OutlinedTextField(
            value = sharedExpense.payer?.name ?: me,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(stringResource(R.string.shared_expense_form_payer)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .testTag("split-payer"),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(me) },
                onClick = {
                    onChange(null)
                    expanded = false
                },
            )
            sharedExpense.payers.forEach { wallet ->
                DropdownMenuItem(
                    text = { Text(wallet.name) },
                    onClick = {
                        onChange(wallet.id)
                        expanded = false
                    },
                )
            }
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
private fun PersonChip(person: SharedExpensePerson, onRemove: () -> Unit) {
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
private fun PeoplePicker(sharedExpense: SharedExpenseView, actions: SharedExpenseActions) {
    val addLabel = stringResource(R.string.shared_expense_form_add_label)
    OutlinedTextField(
        value = sharedExpense.query,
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
    val offered = if (sharedExpense.query.isBlank()) sharedExpense.suggestions else sharedExpense.matches
    if (sharedExpense.query.isNotBlank() && offered.isEmpty()) {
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
            if (sharedExpense.query.isBlank()) {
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
