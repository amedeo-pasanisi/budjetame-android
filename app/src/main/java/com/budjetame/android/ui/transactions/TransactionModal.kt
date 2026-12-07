package com.budjetame.android.ui.transactions

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.budjetame.android.R
import com.budjetame.android.data.api.CategoryDto
import com.budjetame.android.data.api.MirrorOwnLeg
import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringDefinition
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.RecurringKind
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.transaction.LatLng
import com.budjetame.android.data.transaction.Place
import com.budjetame.android.data.transaction.formatLocation
import com.budjetame.android.data.transaction.mapLink
import com.budjetame.android.ui.common.AccountLocaleResources
import com.budjetame.android.ui.common.LocalDisplayLocale
import com.budjetame.android.ui.common.SelectAction
import com.budjetame.android.ui.common.SelectField
import com.budjetame.android.ui.common.SelectOption
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.ui.common.fieldErrorSupportingText
import com.budjetame.android.ui.common.localized
import com.budjetame.android.ui.common.parseAmountInput
import com.budjetame.android.ui.common.resolve
import com.budjetame.android.ui.maps.MapPickerDialog
import com.budjetame.android.util.Dates
import com.budjetame.android.util.Money
import java.time.Instant

private val AMBER_50 = Color(0xFFFFFBEB)
private val AMBER_700 = Color(0xFFB45309)
private val RED_200 = Color(0xFFFECACA)
private val RED_600 = Color(0xFFDC2626)

/**
 * The create/edit/delete Transaction form inside an AlertDialog (ticket #20):
 * the Expense/Income/Transfer write path with the type-specific rules
 * (Transfer's distinct From/To Wallets and no Category; Contact Wallets only
 * on an Expense, ADR-0017; enforced by submit-and-validate, ADR-0009 — Save
 * is never gated on them, an invalid Save renders each Field Error under
 * its own field), the Europe/Rome-defaulted date, the Cash
 * negative-balance preview, and the single-tap delete (its Undo lives in
 * the shell's stack, ticket #58). The post-write warning flag from the API
 * surfaces as the screen's banner. The
 * Wallet and Category selects carry the inline-create sentinels (ADR-0013):
 * `onAddWallet` reports which field's sentinel was picked (the created
 * Wallet is auto-selected into exactly that field), `onAddCategory` opens
 * the Category create form locked to this form's type — the selects
 * themselves never change value on a sentinel pick. The Recurring links
 * are repeatable rows (web ADR-0041, [RecurringLinksField]): an Expense's
 * rows offer `recurringCosts`, an Income's `recurringIncomes`, each row
 * paying one Occurrence on save. A Transfer carries the rows of one kind
 * only while its chosen pair qualifies (ADR-0008): money in from a Contact
 * Wallet offers Recurring Incomes, money out to a Contact Wallet offers
 * Recurring Costs — own↔own and Contact↔Contact transfers carry none.
 */
@Composable
fun TransactionModal(
    modal: TransactionsViewModel.ModalState,
    wallets: List<WalletDto>,
    categories: List<CategoryDto>,
    recurringCosts: List<RecurringCostDto> = emptyList(),
    recurringIncomes: List<RecurringIncomeDto> = emptyList(),
    onTypeChange: (TransactionType) -> Unit,
    onAmountChange: (String) -> Unit,
    onDateChange: (String) -> Unit,
    onWalletChange: (Int) -> Unit,
    onSourceWalletChange: (Int) -> Unit,
    onDestinationWalletChange: (Int) -> Unit,
    onCategoryChange: (Int?) -> Unit,
    linkActions: RecurringLinkActions = RecurringLinkActions(),
    onDescriptionChange: (String) -> Unit,
    onAddWallet: (WalletFieldTarget) -> Unit = {},
    onAddCategory: () -> Unit = {},
    onSubmit: () -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
    // --- Location (ticket #29) ---
    onLocationPick: (LatLng, Place?) -> Unit = { _, _ -> },
    onRemoveLocation: () -> Unit = {},
    onUseMyLocation: () -> Unit = {},
    onOpenLocationPicker: () -> Unit = {},
    onCloseLocationPicker: () -> Unit = {},
    /** Opens the built maps link (CONTEXT.md: built client-side, never
     * stored as text) in the system browser/maps app. */
    onOpenMapLink: (String) -> Unit = {},
    /** The map picker behind the provider seam (ADR-0004): the default is
     * the real seam dialog; tests swap in a fake picker. */
    mapPicker: @Composable (
        position: LatLng?,
        onPick: (LatLng, Place?) -> Unit,
        onCancel: () -> Unit,
    ) -> Unit = { position, onPick, onCancel ->
        MapPickerDialog(position = position, onPick = onPick, onCancel = onCancel)
    },
    /** The Shared Expense part of the form while "Split with others" is on (issue
     * #90), null while it is off. */
    sharedExpenseView: SharedExpenseView? = null,
    sharedExpenseActions: SharedExpenseActions = SharedExpenseActions(),
) {
    val editing = modal.isEditing
    AlertDialog(
        onDismissRequest = { if (!modal.busy) onClose() },
        // Its own window: each slot re-applies the Account Locale (ADR-0010).
        title = localized {
            Text(
                stringResource(
                    when (modal.mode) {
                        // A Shared Expense the Assistant wrote (issue #98).
                        is TransactionFormMode.ApproveBundle -> R.string.drafts_bundle_title
                        is TransactionFormMode.Edit -> R.string.transaction_form_title_edit
                        else -> R.string.transaction_form_title_new
                    },
                ),
            )
        },
        text = localized {
            TransactionForm(
                modal = modal,
                wallets = wallets,
                categories = categories,
                recurringCosts = recurringCosts,
                recurringIncomes = recurringIncomes,
                onTypeChange = onTypeChange,
                onAmountChange = onAmountChange,
                onDateChange = onDateChange,
                onWalletChange = onWalletChange,
                onSourceWalletChange = onSourceWalletChange,
                onDestinationWalletChange = onDestinationWalletChange,
                onCategoryChange = onCategoryChange,
                linkActions = linkActions,
                onDescriptionChange = onDescriptionChange,
                onAddWallet = onAddWallet,
                onAddCategory = onAddCategory,
                onRemoveLocation = onRemoveLocation,
                onUseMyLocation = onUseMyLocation,
                onOpenLocationPicker = onOpenLocationPicker,
                onOpenMapLink = onOpenMapLink,
                onDelete = onDelete,
                sharedExpenseView = sharedExpenseView,
                sharedExpenseActions = sharedExpenseActions,
            )
        },
        confirmButton = localized {
            Button(onClick = onSubmit, enabled = modal.canSave, shape = RoundedCornerShape(8.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
                Text(
                    stringResource(
                        when {
                            modal.submitting -> R.string.common_saving
                            editing -> R.string.common_save
                            else -> R.string.transaction_form_save_transaction
                        },
                    ),
                )
            }
        },
        dismissButton = localized {
            TextButton(onClick = onClose, enabled = !modal.busy) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )

    // The map picker hosts its own window (the seam's dialog) above the
    // form; composed after the AlertDialog so it renders on top. A pick or
    // the Cancel closes it through the callbacks — the form draft stays.
    if (modal.showingPicker) {
        mapPicker(modal.location, onLocationPick, onCloseLocationPicker)
    }
}

/** The form body, split out so Compose UI tests can drive it directly. */
@Composable
internal fun TransactionForm(
    modal: TransactionsViewModel.ModalState,
    wallets: List<WalletDto>,
    categories: List<CategoryDto>,
    recurringCosts: List<RecurringCostDto> = emptyList(),
    recurringIncomes: List<RecurringIncomeDto> = emptyList(),
    onTypeChange: (TransactionType) -> Unit,
    onAmountChange: (String) -> Unit,
    onDateChange: (String) -> Unit,
    onWalletChange: (Int) -> Unit,
    onSourceWalletChange: (Int) -> Unit,
    onDestinationWalletChange: (Int) -> Unit,
    onCategoryChange: (Int?) -> Unit,
    linkActions: RecurringLinkActions = RecurringLinkActions(),
    onDescriptionChange: (String) -> Unit,
    onAddWallet: (WalletFieldTarget) -> Unit = {},
    onAddCategory: () -> Unit = {},
    onDelete: () -> Unit,
    onRemoveLocation: () -> Unit = {},
    onUseMyLocation: () -> Unit = {},
    onOpenLocationPicker: () -> Unit = {},
    onOpenMapLink: (String) -> Unit = {},
    sharedExpenseView: SharedExpenseView? = null,
    sharedExpenseActions: SharedExpenseActions = SharedExpenseActions(),
) {
    val editing = modal.isEditing
    // "Split with others" (issue #90): while on, the Shared Expense fields
    // replace the Expense's own below the amount and date.
    val sharedExpense = sharedExpenseView?.takeIf { modal.sharedExpense != null }

    // The kind of the links (ADR-0008, web ADR-0041): the field below
    // renders the rows of that kind, and none for a Transfer that is not
    // between one own Wallet and one Contact Wallet.
    val linkKind = modal.linkKind(wallets)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
    ) {
        // A mirrored Draft (issue #93, web #156) keeps its type, amount, date
        // and the other person's Contact Wallet: only the leg named by
        // `own_wallet_field` stays open.
        val fixed = modal.fixedByMirror
        // A bundle's Shared Expense form (issue #98) has no type selector.
        if (modal.showsTypeSelector) {
            TypeSelector(
                selected = modal.type,
                enabled = modal.typeChoosable,
                onSelect = onTypeChange,
            )
        }

        // The other side of an edited mirrored Transaction (issue #93).
        modal.mirrorSide?.let { side ->
            Text(
                text = mirrorSideText(side).resolve(),
                fontSize = 12.sp,
                color = MIRROR_INDIGO,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .testTag("tx-form-mirror"),
            )
        }

        // My correction waiting on the other side (issue #95).
        modal.mirrorChange?.let { line ->
            Text(
                text = line.resolve(),
                fontSize = 12.sp,
                color = MIRROR_AMBER,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .testTag("tx-form-mirror-change"),
            )
        }

        // What a mirrored Draft leaves to me (issue #94): hint text, not a banner.
        modal.hint?.let { hint ->
            Text(
                text = hint.resolve(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .testTag("tx-form-hint"),
            )
        }

        if (modal.sharedExpenseOffered) {
            SharedExpenseSwitch(
                on = modal.sharedExpense != null,
                enabled = !modal.busy,
                onToggle = sharedExpenseActions.onToggle,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(top = 12.dp),
        ) {
            val amountError = modal.fieldErrors[TransactionFields.AMOUNT]
            // A Contact Wallet that paid (#91): the field is my own Share,
            // held apart so switching back to me finds the total as typed.
            val contactPaid = sharedExpense?.payer != null
            OutlinedTextField(
                value = if (contactPaid) sharedExpense!!.ownShare else modal.amount,
                onValueChange = if (contactPaid) sharedExpenseActions.onOwnShareChange else onAmountChange,
                label = {
                    Text(
                        stringResource(
                            if (contactPaid) R.string.shared_expense_form_my_share else R.string.transaction_form_amount,
                        ),
                    )
                },
                placeholder = { Text(stringResource(R.string.transaction_form_amount_placeholder)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                enabled = !fixed,
                isError = amountError != null,
                supportingText = fieldErrorSupportingText(amountError),
                modifier = Modifier
                    .weight(1f)
                    .testTag("tx-amount"),
            )
            FormDateField(
                value = modal.date,
                error = modal.fieldErrors[TransactionFields.DATE],
                enabled = !fixed,
                onSelect = onDateChange,
                modifier = Modifier.weight(1f),
            )
        }

        if (sharedExpense != null) {
            DescriptionField(modal.description, onDescriptionChange)
            SharedExpenseFields(
                modal = modal,
                sharedExpense = sharedExpense,
                wallets = wallets,
                categories = categories,
                actions = sharedExpenseActions,
                onWalletChange = onWalletChange,
                onCategoryChange = onCategoryChange,
                onAddWallet = onAddWallet,
                onAddCategory = onAddCategory,
            )
        } else {
            if (modal.isTransfer) {
                TransferWalletFields(
                    wallets = activeWallets(wallets),
                    sourceWalletId = modal.sourceWalletId,
                    destinationWalletId = modal.destinationWalletId,
                    sourceError = modal.fieldErrors[TransactionFields.SOURCE],
                    destinationError = modal.fieldErrors[TransactionFields.DESTINATION],
                    sourceEnabled = modal.transferLegEditable(MirrorOwnLeg.SOURCE),
                    destinationEnabled = modal.transferLegEditable(MirrorOwnLeg.DESTINATION),
                    onSourceChange = onSourceWalletChange,
                    onDestinationChange = onDestinationWalletChange,
                    onAddWallet = onAddWallet,
                    modifier = Modifier.padding(top = 12.dp),
                )
            } else {
                SingleWalletField(
                    wallets = if (modal.type == TransactionType.EXPENSE) {
                        activeWallets(wallets)
                    } else {
                        spendableWallets(wallets)
                    },
                    type = modal.type,
                    value = modal.walletId?.let { id -> wallets.find { it.id == id } },
                    error = modal.fieldErrors[TransactionFields.WALLET],
                    enabled = !editing && !fixed,
                    onChange = onWalletChange,
                    onAdd = { onAddWallet(WalletFieldTarget.WALLET) },
                    modifier = Modifier.padding(top = 12.dp),
                )
            }

            BalancePreview(modal = modal, wallets = wallets)

            if (modal.isTransfer) {
                Text(
                    text = stringResource(R.string.transaction_form_transfer_no_category),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            } else {
                CategoryField(
                    categories = matchingCategories(categories, modal.type),
                    value = modal.categoryId,
                    onChange = onCategoryChange,
                    onAdd = onAddCategory,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }

            if (linkKind != null) {
                RecurringLinksField(
                    kind = linkKind,
                    definitions = linkDefinitions(linkKind, recurringCosts, recurringIncomes),
                    rows = modal.linkRows,
                    paying = payingOccurrenceDates(
                        modal.linkRows,
                        linkKind,
                        linkDefinitions(linkKind, recurringCosts, recurringIncomes),
                        modal.editing,
                        modal.nextUnpaid,
                    ),
                    error = modal.fieldErrors[TransactionFields.LINKS],
                    actions = linkActions,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            // Said where the rows were, even when the Transfer now carries
            // no link at all (web issue #166). Nothing is asked.
            modal.linksRemovedNotice()?.let { notice ->
                Text(
                    text = notice.resolve(),
                    style = MaterialTheme.typography.bodySmall,
                    color = AMBER_700,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("tx-links-removed"),
                )
            }

            DescriptionField(modal.description, onDescriptionChange)

            LocationSection(
                location = modal.location,
                place = modal.place,
                locating = modal.locating,
                gpsError = modal.gpsError?.resolve(),
                showingPicker = modal.showingPicker,
                onRemove = onRemoveLocation,
                onUseMyLocation = onUseMyLocation,
                onOpenPicker = onOpenLocationPicker,
                onOpenMapLink = onOpenMapLink,
                modifier = Modifier.padding(top = 12.dp),
            )
        }

        modal.error?.let { error ->
            Text(
                text = error.resolve(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 12.dp),
            )
        }

        if (editing) {
            DeleteSection(modal = modal, onDelete = onDelete)
        }
    }
}

@Composable
private fun DescriptionField(value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(R.string.transaction_form_description)) },
        placeholder = { Text(stringResource(R.string.transaction_form_description_placeholder)) },
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
    )
}

/**
 * The Expense/Income/Transfer picker, shared by the Transaction modal and
 * the Import row editor (ticket #36): the buttons keep their natural
 * width and sit in a FlowRow with 8dp spacing, so a label can never be
 * squeezed below one line — when the three do not fit the dialog, whole
 * buttons wrap onto further lines instead of breaking mid-word. The
 * selected type stays the filled Button; the others stay outlined.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TypeSelector(
    selected: TransactionType,
    enabled: Boolean,
    onSelect: (TransactionType) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(
            TransactionType.EXPENSE,
            TransactionType.INCOME,
            TransactionType.TRANSFER,
        ).forEach { type ->
            val isSelected = type == selected
            if (isSelected) {
                Button(
                    onClick = { onSelect(type) },
                    enabled = enabled,
                shape = RoundedCornerShape(8.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Text(stringResource(transactionTypeLabelRes(type)))
                }
            } else {
                OutlinedButton(
                    onClick = { onSelect(type) },
                    enabled = enabled,
                shape = RoundedCornerShape(8.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Text(stringResource(transactionTypeLabelRes(type)))
                }
            }
        }
    }
}

/** The type picker's word — "Expense", "Income", or "Transfer" — as a
 * string resource in the Account's Locale (ADR-0010). */
@StringRes
internal fun transactionTypeLabelRes(type: TransactionType): Int = when (type) {
    TransactionType.EXPENSE -> R.string.transaction_form_type_expense
    TransactionType.INCOME -> R.string.transaction_form_type_income
    TransactionType.TRANSFER -> R.string.transaction_form_type_transfer
    TransactionType.OPENING_BALANCE -> R.string.transaction_form_type_opening_balance
}

/** The single-Wallet select an Expense/Income moves money through, with the
 * inline "New wallet…" sentinel (ADR-0013): the option always sits last and
 * never becomes the field's value — picking it reverts the select and opens
 * the create form. An Expense may create a Contact Wallet (consumption the
 * contact paid for); an Income's sentinel locks Contact out (ADR-0017). */
@Composable
private fun SingleWalletField(
    wallets: List<WalletDto>,
    type: TransactionType,
    value: WalletDto?,
    error: UiText?,
    enabled: Boolean,
    onChange: (Int) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = LocalDisplayLocale.current
    Column(modifier = modifier) {
        SelectField(
            label = stringResource(R.string.transaction_form_wallet),
            // The selection shows even when the list does not offer it:
            // a Contact Wallet kept from an Expense switched to Income
            // stays visible for its Field Error to point at (ADR-0009).
            shown = value?.let { walletOptionLabel(it, locale) } ?: "",
            options = wallets.map { SelectOption(it.id, walletOptionLabel(it, locale)) },
            onSelect = onChange,
            enabled = enabled,
            placeholder = stringResource(R.string.transaction_form_wallet_placeholder),
            error = error,
            // Revert-on-pick: the sentinel never becomes the field's value;
            // it only opens the create form. Resolved here: the menu is its
            // own window (ADR-0010).
            action = SelectAction(stringResource(R.string.transaction_form_new_wallet), onAdd),
            tag = "tx-wallet",
        )
        Text(
            text = stringResource(
                if (type == TransactionType.EXPENSE) {
                    R.string.transaction_form_wallet_contact_explanation
                } else {
                    R.string.transaction_form_wallet_income_no_contact
                },
            ),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** The From/To Wallet selects a Transfer moves money between, each with the
 * inline "New wallet…" sentinel (ADR-0013) reporting the exact field whose
 * sentinel was picked. Both allow all four types — Contact included — since
 * Transfers are where Contact Wallets belong. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TransferWalletFields(
    wallets: List<WalletDto>,
    sourceWalletId: Int?,
    destinationWalletId: Int?,
    sourceError: UiText?,
    destinationError: UiText?,
    sourceEnabled: Boolean,
    destinationEnabled: Boolean,
    onSourceChange: (Int) -> Unit,
    onDestinationChange: (Int) -> Unit,
    onAddWallet: (WalletFieldTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier,
    ) {
        WalletSelectField(
            label = stringResource(R.string.transaction_form_from),
            wallets = wallets,
            value = sourceWalletId,
            error = sourceError,
            enabled = sourceEnabled,
            onChange = onSourceChange,
            onAdd = { onAddWallet(WalletFieldTarget.SOURCE) },
            tag = "tx-source",
            modifier = Modifier.weight(1f),
        )
        WalletSelectField(
            label = stringResource(R.string.transaction_form_to),
            wallets = wallets,
            value = destinationWalletId,
            error = destinationError,
            enabled = destinationEnabled,
            onChange = onDestinationChange,
            onAdd = { onAddWallet(WalletFieldTarget.DESTINATION) },
            tag = "tx-destination",
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun WalletSelectField(
    label: String,
    wallets: List<WalletDto>,
    value: Int?,
    error: UiText?,
    enabled: Boolean,
    onChange: (Int) -> Unit,
    onAdd: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
) {
    val locale = LocalDisplayLocale.current
    SelectField(
        label = label,
        shown = value?.let { id -> wallets.find { it.id == id }?.let { walletOptionLabel(it, locale) } } ?: "",
        options = wallets.map { SelectOption(it.id, walletOptionLabel(it, locale)) },
        onSelect = onChange,
        enabled = enabled,
        placeholder = stringResource(R.string.transaction_form_select),
        error = error,
        // Resolved here: the menu is its own window (ADR-0010).
        action = SelectAction(stringResource(R.string.transaction_form_new_wallet), onAdd),
        tag = tag,
        modifier = modifier,
    )
}

/** The Category select an Expense/Income carries (Transfers never do), with
 * the inline "New category…" sentinel (ADR-0013): it always sits last, after
 * None, and never becomes the field's value — picking it opens the create
 * form locked to this field's type. The select stays live while editing,
 * like the web app's. */
@Composable
internal fun CategoryField(
    categories: List<CategoryDto>,
    value: Int?,
    onChange: (Int?) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = stringResource(R.string.transaction_form_category),
    noneLabel: String = stringResource(R.string.transaction_form_none),
) {
    val options = categories.map { SelectOption<Int?>(it.id, categoryFilterLabel(it.name, it.icon)) }
    SelectField(
        label = label,
        shown = options.find { it.value == value && value != null }?.label ?: noneLabel,
        options = listOf(SelectOption<Int?>(null, noneLabel)) + options,
        onSelect = onChange,
        // Resolved here: the menu is its own window (ADR-0010).
        action = SelectAction(stringResource(R.string.transaction_form_new_category), onAdd),
        tag = "tx-category",
        modifier = modifier,
    )
}

/** What the Recurring link rows report (web ADR-0041): a pick in a row
 * (null = none), a row's removal, "add another", and a row's inline
 * "New recurring cost…" / "New recurring income…" sentinel — rows are named
 * by their key. */
data class RecurringLinkActions(
    val onPick: (key: Int, definitionId: Int?) -> Unit = { _, _ -> },
    val onRemove: (key: Int) -> Unit = {},
    val onAddRow: () -> Unit = {},
    val onAddDefinition: (key: Int) -> Unit = {},
)

/**
 * The Recurring links a Transaction carries, as repeatable rows (web
 * ADR-0041, web issue #165): Recurring Costs for an Expense or a Transfer
 * to a Contact Wallet, Recurring Incomes for an Income or a Transfer from
 * one (ADR-0008). Each row is a select of the active definitions of that
 * kind; the same definition may be picked in several rows, each paying one
 * more Occurrence. "Add another" appends a row once every row is picked, ✕
 * takes one away. A saved link's row is locked on its definition — frozen
 * or not — and names the Occurrence it pays; a new row names the Occurrence
 * the Save will pay ([paying], web issue #166), the same definition in
 * several rows its consecutive Unpaid ones. Every new
 * row's select carries the inline-create sentinel (web ADR-0013): the new
 * definition lands in the row it was asked from. A link the server refused
 * is said under the rows (ADR-0009).
 */
@Composable
private fun RecurringLinksField(
    kind: RecurringKind,
    definitions: List<RecurringDefinition>,
    rows: List<LinkRow>,
    /** The Occurrence date each row names, by row key; a row left out
     * names none. */
    paying: Map<Int, String>,
    error: UiText?,
    actions: RecurringLinkActions,
    modifier: Modifier = Modifier,
) {
    val cost = kind == RecurringKind.COST
    val tag = if (cost) "tx-recurring-cost" else "tx-recurring-income"
    // Resolved here: each menu is its own window (ADR-0010).
    val fieldLabel = stringResource(
        if (cost) R.string.transaction_form_recurring_cost else R.string.transaction_form_recurring_income,
    )
    val none = stringResource(R.string.transaction_form_none)
    val newDefinition = stringResource(
        if (cost) R.string.transaction_form_new_recurring_cost else R.string.transaction_form_new_recurring_income,
    )
    val offered = linkOptions(definitions).map { SelectOption<Int?>(it.id, it.name) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEachIndexed { index, row ->
            val label = if (index == 0) {
                fieldLabel
            } else {
                stringResource(R.string.transaction_form_links_numbered, fieldLabel, index + 1)
            }
            val rowTag = if (index == 0) tag else "$tag-${index + 1}"
            val name = definitions.find { it.id == row.definitionId }?.name
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SelectField(
                        label = label,
                        // A saved link keeps showing its definition, even
                        // one the list no longer offers.
                        shown = when {
                            row.definitionId == null -> none
                            else -> name ?: UNKNOWN_DEFINITION
                        },
                        options = if (row.saved) emptyList() else listOf(SelectOption<Int?>(null, none)) + offered,
                        onSelect = { picked -> actions.onPick(row.key, picked) },
                        enabled = !row.saved,
                        action = SelectAction(newDefinition) { actions.onAddDefinition(row.key) }
                            .takeIf { !row.saved },
                        tag = rowTag,
                        modifier = Modifier.weight(1f),
                    )
                    if (row.definitionId != null || rows.size > 1) {
                        val remove = stringResource(R.string.transaction_form_links_remove, label)
                        TextButton(
                            onClick = { actions.onRemove(row.key) },
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .semantics { contentDescription = remove }
                                .testTag("$rowTag-remove"),
                        ) {
                            Text("✕", color = RED_600)
                        }
                    }
                }
                paying[row.key]?.let { date ->
                    Text(
                        text = stringResource(R.string.transaction_form_pays_occurrence, date),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
        if (canAddLinkRow(rows)) {
            TextButton(
                onClick = actions.onAddRow,
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.testTag("$tag-add"),
            ) {
                Text(
                    stringResource(
                        if (cost) R.string.transaction_form_links_add_cost else R.string.transaction_form_links_add_income,
                    ),
                )
            }
        }
        if (error != null) {
            Text(
                text = error.resolve(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("tx-links-error"),
            )
        }
    }
}

/** What a saved row shows for a definition the list does not hold. */
private const val UNKNOWN_DEFINITION = "—"

@Composable
internal fun BalancePreview(
    modal: TransactionsViewModel.ModalState,
    wallets: List<WalletDto>,
) {
    val locale = LocalDisplayLocale.current
    val amount = parseAmountInput(modal.amount)
    val editedAmount = modal.editing?.let { parseAmountInput(it.amount) }

    if (modal.isTransfer) {
        val source = modal.sourceWalletId?.let { id -> wallets.find { it.id == id } }
        val destination = modal.destinationWalletId?.let { id -> wallets.find { it.id == id } }
        val projection = if (source != null && destination != null && amount != null) {
            projectTransfer(source.balance, destination.balance, amount, editedAmount)
        } else {
            null
        }
        if (projection != null && source != null && destination != null) {
            BalancePreviewCard(
                lines = listOf(
                    previewLine(source.name, projection.source.before, projection.source.after, locale),
                    previewLine(destination.name, projection.destination.before, projection.destination.after, locale),
                ),
                warn = isCashNegativeWarning(source, projection.source.after),
            )
        }
    } else {
        val wallet = modal.walletId?.let { id -> wallets.find { it.id == id } }
        val projection = if (wallet != null && amount != null) {
            projectBalance(wallet.balance, modal.type, amount, editedAmount)
        } else {
            null
        }
        if (projection != null && wallet != null) {
            BalancePreviewCard(
                lines = listOf(previewLine(wallet.name, projection.before, projection.after, locale)),
                warn = isCashNegativeWarning(wallet, projection.after),
            )
        }
    }
}

private fun previewLine(
    name: String,
    before: java.math.BigDecimal,
    after: java.math.BigDecimal,
    locale: java.util.Locale,
): String =
    "$name: ${Money.formatEuros(before.toPlainString(), locale)} → ${Money.formatEuros(after.toPlainString(), locale)}"

@Composable
private fun BalancePreviewCard(
    lines: List<String>,
    warn: Boolean,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            lines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (warn) {
                Text(
                    text = "⚠ " + stringResource(R.string.transaction_form_negative_cash_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = AMBER_700,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/**
 * The Add/Change location and "Use my location" button pair (ticket #37):
 * the two keep their natural width inside a FlowRow with 8dp spacing, so
 * they share one row at a dialog's width and a label is never squeezed
 * below one line by a cramped half-row — when the pair does not fit at a
 * larger font scale, whole buttons wrap onto further lines instead of
 * breaking mid-word. As the safety net at extreme scales — where even
 * one button cannot fit its label on a single line — each label centers
 * itself across its lines rather than hugging the left. The open button reads
 * "Add location", or "Change location" once a location is attached; the
 * GPS button reads "Locating…" and disables while the lookup runs. The
 * test tags tx-location-open and tx-location-gps ride the buttons for the
 * location section's UI tests.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocationButtons(
    location: LatLng?,
    locating: Boolean,
    onOpenPicker: () -> Unit,
    onUseMyLocation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier,
    ) {
        OutlinedButton(
            onClick = onOpenPicker,
            modifier = Modifier.testTag("tx-location-open"),
        shape = RoundedCornerShape(8.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
            Text(
                text = stringResource(
                    if (location != null) R.string.transaction_form_location_change else R.string.transaction_form_location_add,
                ),
                textAlign = TextAlign.Center,
            )
        }
        OutlinedButton(
            onClick = onUseMyLocation,
            enabled = !locating,
            modifier = Modifier.testTag("tx-location-gps"),
        shape = RoundedCornerShape(8.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
            Text(
                text = stringResource(
                    if (locating) R.string.transaction_form_location_locating else R.string.transaction_form_location_use_gps,
                ),
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * The Transaction form's Location section (ticket #29), mirroring the web
 * form's block: the attached location's chip — the Place's name when the
 * location carries one, else the coordinates — with the client-built maps
 * link (place_id → name → coordinates, never stored as text) and the
 * Remove action, then the Add/Change location and "Use my location"
 * buttons (the LocationButtons pair, ticket #37) with the locating state
 * and the inline GPS failure line. While the map picker dialog is open
 * the buttons give way to it, like the web's inline picker area.
 */
@Composable
private fun LocationSection(
    location: LatLng?,
    place: Place?,
    locating: Boolean,
    gpsError: String?,
    showingPicker: Boolean,
    onRemove: () -> Unit,
    onUseMyLocation: () -> Unit,
    onOpenPicker: () -> Unit,
    onOpenMapLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.transaction_form_location),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
        if (location != null) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
            ) {
                Column(modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 0.dp)) {
                    Text(
                        text = "📍 ${place?.name ?: formatLocation(location)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                    )
                    Row(modifier = Modifier.fillMaxWidth()) {
                        TextButton(
                            onClick = { onOpenMapLink(mapLink(location, place)) },
                            contentPadding = ButtonDefaults.TextButtonContentPadding,
                            modifier = Modifier.testTag("tx-location-link"),
                        ) {
                            Text(stringResource(R.string.transaction_form_location_open_maps))
                        }
                        TextButton(
                            onClick = onRemove,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = RED_600,
                            ),
                            contentPadding = ButtonDefaults.TextButtonContentPadding,
                            modifier = Modifier.testTag("tx-location-remove"),
                        ) {
                            Text(stringResource(R.string.transaction_form_location_remove))
                        }
                    }
                }
            }
        } else {
            Text(
                text = stringResource(R.string.transaction_form_location_none),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (!showingPicker) {
            LocationButtons(
                location = location,
                locating = locating,
                onOpenPicker = onOpenPicker,
                onUseMyLocation = onUseMyLocation,
                modifier = Modifier.padding(top = 8.dp),
            )
            gpsError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FormDateField(
    value: String,
    error: UiText?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var pickerOpen by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            enabled = false,
            singleLine = true,
            label = { Text(stringResource(R.string.transaction_form_date)) },
            trailingIcon = { Icon(Icons.Filled.CalendarMonth, contentDescription = null) },
            // Only a Draft that caught no date can leave it empty (ticket
            // #67); the field is disabled so the tap reaches the picker, and
            // the disabled colors carry the error state themselves.
            isError = error != null,
            supportingText = fieldErrorSupportingText(error),
            colors = OutlinedTextFieldDefaults.colors(
                disabledTextColor = MaterialTheme.colorScheme.onSurface,
                disabledBorderColor = if (error != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.outline
                },
                disabledLabelColor = if (error != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                disabledTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                disabledContainerColor = Color.Transparent,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("tx-date"),
        )
        Box(
            modifier = Modifier
                .matchParentSize()
                .clickable(enabled = enabled) { pickerOpen = true },
        )
    }

    if (pickerOpen) {
        val initialMillis = runCatching {
            Dates.parseApiDay(value).toEpochDay() * MILLIS_PER_DAY
        }.getOrNull()
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
        DatePickerDialog(
            onDismissRequest = { pickerOpen = false },
            // Its own window (ADR-0010): the buttons and the picker's
            // built-in month/day names follow the Account Locale.
            confirmButton = localized {
                TextButton(
                    onClick = {
                        pickerState.selectedDateMillis?.let { millis ->
                            val day = Instant.ofEpochMilli(millis).atZone(Dates.rome).toLocalDate()
                            onSelect(Dates.toApiDay(day))
                        }
                        pickerOpen = false
                    },
                ) {
                    Text(stringResource(R.string.transaction_form_date_ok))
                }
            },
            dismissButton = localized {
                TextButton(onClick = { pickerOpen = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        ) {
            AccountLocaleResources { DatePicker(state = pickerState) }
        }
    }
}

@Composable
private fun DeleteSection(
    modal: TransactionsViewModel.ModalState,
    onDelete: () -> Unit,
) {
    HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
    Text(
        text = stringResource(R.string.transaction_form_delete),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
    )
    Text(
        text = stringResource(R.string.transaction_form_delete_description),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
    Button(
        onClick = onDelete,
        enabled = !modal.busy,
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = RED_600),
        border = BorderStroke(1.dp, RED_200),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
    shape = RoundedCornerShape(8.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
        Text(stringResource(if (modal.deleting) R.string.common_deleting else R.string.transaction_form_delete))
    }
}

private const val MILLIS_PER_DAY = 86_400_000L
