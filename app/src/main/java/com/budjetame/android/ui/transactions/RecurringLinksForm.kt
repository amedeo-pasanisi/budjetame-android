package com.budjetame.android.ui.transactions

import com.budjetame.android.R
import com.budjetame.android.data.api.ApiException
import com.budjetame.android.data.api.IntervalUnit
import com.budjetame.android.data.api.RecurringDefinition
import com.budjetame.android.data.api.RecurringKind
import com.budjetame.android.data.recurringcost.RecurringCostDraft
import com.budjetame.android.data.recurringcost.RecurringCostGateway
import com.budjetame.android.data.recurringincome.RecurringIncomeDraft
import com.budjetame.android.data.recurringincome.RecurringIncomeGateway
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.ui.common.apiErrorMessage
import com.budjetame.android.ui.common.parseAmountInput
import com.budjetame.android.ui.recurringcosts.RecurringCostModalState
import com.budjetame.android.ui.recurringcosts.RecurringCostsViewModel
import com.budjetame.android.ui.recurringcosts.parseIntervalValue
import com.budjetame.android.ui.recurringcosts.validateRecurringCostForm
import com.budjetame.android.ui.recurringincomes.RecurringIncomeModalState
import com.budjetame.android.ui.recurringincomes.RecurringIncomesViewModel
import com.budjetame.android.ui.recurringincomes.validateRecurringIncomeForm
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The inline "New recurring cost…" / "New recurring income…" form stacked
 * on the Transaction form (web ADR-0013, web issue #165): a create-only
 * draft of the definition's own modal, and the link row whose sentinel was
 * picked — the created definition lands in that row.
 */
sealed interface DefinitionCreateState {
    val rowKey: Int

    data class Cost(
        override val rowKey: Int,
        val modal: RecurringCostModalState = RecurringCostModalState(),
    ) : DefinitionCreateState

    data class Income(
        override val rowKey: Int,
        val modal: RecurringIncomeModalState = RecurringIncomeModalState(),
    ) : DefinitionCreateState
}

/**
 * The Recurring links part of the Transaction form (web ADR-0041, issue
 * #100): the link rows' pick, remove and "add another", and the inline
 * creation of a definition from a row, as changes to the form the
 * TransactionsViewModel holds. The ViewModel owns the state and the Save;
 * this owns what the rows do to it (RecurringLinkRows.kt has the rules).
 *
 * It also asks the server which Occurrences the new rows will pay (web
 * issue #166), whenever the open form's rows raise a question — however
 * they came to: a pick, a removal, a definition created inline, a Draft
 * Transaction's seeded rows.
 */
class RecurringLinksForm internal constructor(
    private val state: MutableStateFlow<TransactionsViewModel.UiState>,
    private val scope: CoroutineScope,
    private val recurringCosts: RecurringCostGateway,
    private val recurringIncomes: RecurringIncomeGateway,
) {
    init {
        // The questions as a value: a change that raises none anew —
        // typing an amount, an answer landing — asks nothing again, and a
        // question whose read failed is not asked in a loop.
        scope.launch {
            state.map { it.nextUnpaidQuestions() }
                .distinctUntilChanged()
                .collect { questions -> questions.forEach(::ask) }
        }
    }

    /** Ask the server [question] and keep its answer on the open form. A
     * read that fails leaves the row without a date: the Save still pays
     * the right Occurrence. */
    private fun ask(question: NextUnpaidQuestion) {
        val (kind, definitionId, freedLinkIds) = question.key
        scope.launch {
            val dates = try {
                when (kind) {
                    RecurringKind.COST ->
                        recurringCosts.fetchNextUnpaidOccurrences(definitionId, question.count, freedLinkIds)
                    RecurringKind.INCOME ->
                        recurringIncomes.fetchNextUnpaidOccurrences(definitionId, question.count, freedLinkIds)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@launch
            }
            state.update { current -> current.copy(modal = current.modal?.withNextUnpaidAnswer(question, dates)) }
        }
    }

    /** A pick in the row [key]: null empties it. Only a definition the row
     * offers lands — an active one of the form's kind; the same definition
     * may sit in several rows. */
    fun onPick(key: Int, definitionId: Int?) {
        val current = state.value
        val kind = current.modal?.linkKind(current.wallets) ?: return
        val offered = linkOptions(linkDefinitions(kind, current.recurringCosts, current.recurringIncomes))
        if (definitionId != null && offered.none { it.id == definitionId }) return
        updateRows { pickLink(it, key, definitionId) }
        // A row picked again ends the kind flip's notice (web issue #166).
        if (definitionId != null) clearLinksRemovedNotice()
    }

    /** The row's ✕: the row goes; a saved link's row going is how the Save
     * drops that link. */
    fun onRemove(key: Int) = updateRows { removeLinkRow(it, key) }

    /** "Add another": one more empty row, once every row is picked. */
    fun onAddRow() = updateRows(::addLinkRow)

    // --- Inline creation of a definition (web ADR-0013) ---

    /** The sentinel of the row [key]: stack the create form of the form's
     * kind on the Transaction form. The draft stays untouched until the
     * create form's save reports the new definition back. */
    fun onAddDefinition(key: Int) {
        state.update { current ->
            val modal = current.modal
            if (modal == null || modal.busy) return@update current
            if (current.definitionCreate != null || current.walletCreate != null || current.categoryCreate != null) {
                return@update current
            }
            when (modal.linkKind(current.wallets)) {
                RecurringKind.COST -> current.copy(definitionCreate = DefinitionCreateState.Cost(key))
                RecurringKind.INCOME -> current.copy(definitionCreate = DefinitionCreateState.Income(key))
                null -> current
            }
        }
    }

    fun onCreateNameChange(value: String) = updateCreate(
        cost = { it.copy(name = value.take(RecurringCostsViewModel.NAME_MAX_LENGTH), error = null) },
        income = { it.copy(name = value.take(RecurringIncomesViewModel.NAME_MAX_LENGTH), error = null) },
    )

    fun onCreateAmountChange(value: String) = updateCreate(
        cost = { it.copy(amount = value, error = null) },
        income = { it.copy(amount = value, error = null) },
    )

    fun onCreateIntervalValueChange(value: String) = updateCreate(
        cost = { it.copy(intervalValue = value, error = null) },
        income = { it.copy(intervalValue = value, error = null) },
    )

    fun onCreateIntervalUnitChange(value: IntervalUnit) = updateCreate(
        cost = { it.copy(intervalUnit = value, error = null) },
        income = { it.copy(intervalUnit = value, error = null) },
    )

    fun onCreateStartDateChange(value: String) = updateCreate(
        cost = { it.copy(startDate = value, error = null) },
        income = { it.copy(startDate = value, error = null) },
    )

    /** Cancel only the inline form: the Transaction draft stays as it was. */
    fun cancelCreate() {
        state.update { it.copy(definitionCreate = null) }
    }

    /**
     * Confirm the inline form: the definition is created for real through
     * the same endpoint the Recurring screen uses, appended to the form's
     * list, and picked in the row whose sentinel was pressed — the
     * Transaction draft's other fields untouched. Saving the Transaction
     * then links it, paying the new definition's oldest Unpaid Occurrence.
     */
    fun submitCreate() {
        when (val create = state.value.definitionCreate ?: return) {
            is DefinitionCreateState.Cost -> submitCost(create)
            is DefinitionCreateState.Income -> submitIncome(create)
        }
    }

    private fun submitCost(create: DefinitionCreateState.Cost) {
        val form = create.modal
        if (!form.canSave) return
        // Submit-and-validate (ADR-0009): the shared Recurring Cost validator.
        val fieldErrors = validateRecurringCostForm(form)
        updateCreate(cost = { it.copy(fieldErrors = fieldErrors) })
        if (fieldErrors.isNotEmpty()) return
        val draft = RecurringCostDraft(
            name = form.name.trim(),
            amount = parseAmountInput(form.amount)!!.toPlainString(),
            intervalValue = parseIntervalValue(form.intervalValue) ?: 0,
            intervalUnit = form.intervalUnit,
            startDate = form.startDate.trim().ifEmpty { null },
        )
        createAndPick(
            rowKey = create.rowKey,
            failed = UiText.of(R.string.errors_recurring_cost_create),
            conflict = UiText.of(R.string.errors_recurring_cost_conflict),
            create = { recurringCosts.createRecurringCost(draft) },
            listed = { current, created ->
                current.copy(recurringCosts = current.recurringCosts.filterNot { it.id == created.id } + created)
            },
            progress = { submitting, error ->
                updateCreate(cost = { it.copy(submitting = submitting, error = error) })
            },
        )
    }

    private fun submitIncome(create: DefinitionCreateState.Income) {
        val form = create.modal
        if (!form.canSave) return
        val fieldErrors = validateRecurringIncomeForm(form)
        updateCreate(income = { it.copy(fieldErrors = fieldErrors) })
        if (fieldErrors.isNotEmpty()) return
        val draft = RecurringIncomeDraft(
            name = form.name.trim(),
            amount = parseAmountInput(form.amount)!!.toPlainString(),
            intervalValue = parseIntervalValue(form.intervalValue) ?: 0,
            intervalUnit = form.intervalUnit,
            startDate = form.startDate.trim().ifEmpty { null },
        )
        createAndPick(
            rowKey = create.rowKey,
            failed = UiText.of(R.string.errors_recurring_income_create),
            conflict = UiText.of(R.string.errors_recurring_income_conflict),
            create = { recurringIncomes.createRecurringIncome(draft) },
            listed = { current, created ->
                current.copy(recurringIncomes = current.recurringIncomes.filterNot { it.id == created.id } + created)
            },
            progress = { submitting, error ->
                updateCreate(income = { it.copy(submitting = submitting, error = error) })
            },
        )
    }

    /**
     * The write both kinds share: [create] the definition, put it in the
     * form's list ([listed]) and pick it in the row [rowKey], closing the
     * inline form. A refusal stays on the inline form through [progress],
     * worded by [apiErrorMessage] — [conflict] for a duplicate name; any
     * other failure is [failed].
     */
    private fun <D : RecurringDefinition> createAndPick(
        rowKey: Int,
        failed: UiText,
        conflict: UiText,
        create: suspend () -> D,
        listed: (TransactionsViewModel.UiState, D) -> TransactionsViewModel.UiState,
        progress: (submitting: Boolean, error: UiText?) -> Unit,
    ) {
        scope.launch {
            progress(true, null)
            try {
                val created = create()
                state.update { current ->
                    listed(current, created).copy(
                        modal = current.modal?.withCreatedDefinition(rowKey, created.id),
                        definitionCreate = null,
                    )
                }
            } catch (error: ApiException) {
                progress(false, apiErrorMessage(error, conflict, failed))
            } catch (_: Exception) {
                progress(false, failed)
            }
        }
    }

    /** The form with the definition created from the row [rowKey] picked
     * in it; a pick ends the kind flip's notice and the banner. */
    private fun TransactionsViewModel.ModalState.withCreatedDefinition(rowKey: Int, definitionId: Int) =
        copy(linkRows = landCreatedDefinition(linkRows, rowKey, definitionId), linksRemovedByFlip = 0, error = null)

    private fun clearLinksRemovedNotice() {
        state.update { current -> current.copy(modal = current.modal?.copy(linksRemovedByFlip = 0)) }
    }

    private fun updateRows(transform: (List<LinkRow>) -> List<LinkRow>) {
        state.update { current ->
            current.modal?.let { current.copy(modal = it.copy(linkRows = transform(it.linkRows), error = null)) }
                ?: current
        }
    }

    private fun updateCreate(
        cost: (RecurringCostModalState) -> RecurringCostModalState = { it },
        income: (RecurringIncomeModalState) -> RecurringIncomeModalState = { it },
    ) {
        state.update { current ->
            when (val create = current.definitionCreate) {
                is DefinitionCreateState.Cost -> current.copy(definitionCreate = create.copy(modal = cost(create.modal)))
                is DefinitionCreateState.Income ->
                    current.copy(definitionCreate = create.copy(modal = income(create.modal)))
                null -> current
            }
        }
    }
}
