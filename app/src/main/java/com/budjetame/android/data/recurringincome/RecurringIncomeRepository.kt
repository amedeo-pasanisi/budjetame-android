package com.budjetame.android.data.recurringincome

import com.budjetame.android.data.api.IntervalUnit
import com.budjetame.android.data.api.RecurringIncomeApi
import com.budjetame.android.data.api.RecurringIncomeCreateRequest
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.RecurringIncomeUpdateRequest
import com.budjetame.android.data.api.RecurringOccurrenceDto
import com.budjetame.android.data.api.RecurringOccurrenceUpdateRequest
import com.budjetame.android.data.api.toApiException
import retrofit2.HttpException

/**
 * The fields the Recurring Income form drafts (UI-independent, like
 * TransactionDraft — a future Gemini App Functions capability calls the same
 * gateway methods). `startDate` is null only ever as a creation-time
 * convenience: the backend sets it to the creation day (ADR-0024), and
 * afterwards the definition always carries one — an edit always sends a
 * date, never null.
 */
data class RecurringIncomeDraft(
    val name: String,
    val amount: String,
    val intervalValue: Int,
    val intervalUnit: IntervalUnit,
    val startDate: String? = null,
)

/** The recurring-income operations screens call (UI-independent). */
interface RecurringIncomeGateway {
    suspend fun fetchRecurringIncomes(includeFrozen: Boolean = false): List<RecurringIncomeDto>
    suspend fun createRecurringIncome(draft: RecurringIncomeDraft): RecurringIncomeDto
    suspend fun updateRecurringIncome(id: Int, draft: RecurringIncomeDraft): RecurringIncomeDto
    suspend fun freezeRecurringIncome(id: Int): RecurringIncomeDto
    suspend fun unfreezeRecurringIncome(id: Int): RecurringIncomeDto

    /** Delete a frozen definition with no linked Transaction (web
     * ADR-0034); answers the deleted row, kept for the Undo. */
    suspend fun deleteRecurringIncome(id: Int): RecurringIncomeDto

    /** Bring a deleted definition back from its held row, still frozen. */
    suspend fun undoRecurringIncomeDelete(row: RecurringIncomeDto): RecurringIncomeDto

    /** The Occurrences section's read (web ADR-0026), the mirror of the
     * Costs side: every non-Paid Occurrence with its skipped state,
     * newest first — the one order the edit modal renders. */
    suspend fun fetchOccurrences(id: Int): List<RecurringOccurrenceDto>

    /** The per-Occurrence skip write (web ADR-0026), the mirror of the
     * Costs side: state the row's skipped state — skip or un-skip — and
     * answer the refreshed read. */
    suspend fun setOccurrenceSkipped(id: Int, occurrenceDate: String, skipped: Boolean): List<RecurringOccurrenceDto>

    /** The dates of the Occurrences the next [count] new links to the
     * definition would pay, oldest first (web ADR-0041, web issue #166):
     * what the Transaction form names on its link rows. [freedLinkIds] are
     * the saved links the edit in progress removes — the Save frees them
     * before it resolves the new ones. */
    suspend fun fetchNextUnpaidOccurrences(id: Int, count: Int, freedLinkIds: List<Int>): List<String>
}

/** The API-backed RecurringIncomeGateway (web issue #60), the mirror of
 * ApiRecurringCostRepository (ADR-0011). */
class ApiRecurringIncomeRepository(private val api: RecurringIncomeApi) : RecurringIncomeGateway {

    override suspend fun fetchRecurringIncomes(includeFrozen: Boolean): List<RecurringIncomeDto> =
        call { api.list(includeFrozen) }

    override suspend fun createRecurringIncome(draft: RecurringIncomeDraft): RecurringIncomeDto =
        call {
            api.create(
                RecurringIncomeCreateRequest(
                    name = draft.name,
                    amount = draft.amount,
                    interval_value = draft.intervalValue,
                    interval_unit = draft.intervalUnit,
                    start_date = draft.startDate,
                ),
            )
        }

    override suspend fun updateRecurringIncome(id: Int, draft: RecurringIncomeDraft): RecurringIncomeDto =
        call {
            api.update(
                id,
                RecurringIncomeUpdateRequest(
                    name = draft.name,
                    amount = draft.amount,
                    interval_value = draft.intervalValue,
                    interval_unit = draft.intervalUnit,
                    // An edit always sends a date: a definition always
                    // carries its start date, it can be changed, never unset
                    // (ADR-0024) — the backend rejects an explicit null, so
                    // a null draft is a caller bug, failed here at the seam.
                    start_date = requireNotNull(draft.startDate) {
                        "An edited recurring income always carries its start date (ADR-0024)."
                    },
                ),
            )
        }

    override suspend fun freezeRecurringIncome(id: Int): RecurringIncomeDto =
        call { api.freeze(id) }

    override suspend fun unfreezeRecurringIncome(id: Int): RecurringIncomeDto =
        call { api.unfreeze(id) }

    override suspend fun deleteRecurringIncome(id: Int): RecurringIncomeDto =
        call { api.delete(id) }

    override suspend fun undoRecurringIncomeDelete(row: RecurringIncomeDto): RecurringIncomeDto =
        call { api.undo(row) }

    override suspend fun fetchOccurrences(id: Int): List<RecurringOccurrenceDto> =
        call { api.occurrences(id) }

    override suspend fun setOccurrenceSkipped(
        id: Int,
        occurrenceDate: String,
        skipped: Boolean,
    ): List<RecurringOccurrenceDto> =
        call { api.setOccurrenceSkipped(id, occurrenceDate, RecurringOccurrenceUpdateRequest(skipped)) }

    override suspend fun fetchNextUnpaidOccurrences(id: Int, count: Int, freedLinkIds: List<Int>): List<String> =
        call { api.nextUnpaidOccurrences(id, count, freedLinkIds) }

    private suspend fun <T> call(block: suspend () -> T): T = try {
        block()
    } catch (error: HttpException) {
        throw error.toApiException()
    }
}
