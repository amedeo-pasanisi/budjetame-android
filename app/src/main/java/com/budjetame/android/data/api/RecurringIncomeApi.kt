package com.budjetame.android.data.api

import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Query
import retrofit2.http.Path

/**
 * A Recurring Income as seen through the API (web issue #60), mirroring
 * RecurringCostDto (ADR-0011): the editable definition (name, amount,
 * interval, start date) plus the derived state — never stored, computed on
 * the backend from the definition and the stored link pins.
 * `next_due_date` is the next Occurrence's own date — its due date
 * (ADR-0024) — on or after today in Europe/Rome;
 * `next_unpaid_occurrence_date` is the Occurrence a new linked Income
 * would pay — the oldest Unpaid one's own date (web issue #61), what the
 * transaction form's picker shows; `backlog_count` is the Backlog (web
 * issue #62) — Unpaid Occurrences due today or earlier, the red "N
 * unpaid" badge (web ADR-0025 / ticket #45). The backend's derived
 * `overdue` field is no longer sent — the badge is the one Backlog
 * signal — so the DTO dropped it; a backend that still sends the field
 * parses cleanly (the JSON config ignores unknown keys).
 * `start_date` is the stored start date — every definition always carries
 * one (ADR-0024): left empty at creation it is set to the creation day,
 * and an Occurrence's due date is its own date, so the optional due-date
 * override is gone. The card Skip/Un-skip button is gone (web ADR-0026):
 * skip controls live per Occurrence on the Occurrences read, never on the
 * definition, so `next_skip_action` left the DTO — a backend that still
 * sends it parses cleanly the same way.
 */
@Serializable
data class RecurringIncomeDto(
    override val id: Int,
    override val name: String,
    val amount: String,
    val interval_value: Int,
    val interval_unit: IntervalUnit,
    val start_date: String,
    val next_due_date: String?,
    override val next_unpaid_occurrence_date: String?,
    val backlog_count: Int = 0,
    override val frozen: Boolean = false,
    /** The day the definition was frozen (web ADR-0028); null while
     * active. Carried so a delete's Undo restores it unchanged. */
    val freeze_date: String? = null,
    val created_at: String,
) : RecurringDefinition

/**
 * Create a Recurring Income (web issue #60): name (unique per Account,
 * case-insensitively), amount (a string on the wire, like every amount),
 * the repetition — every N days/weeks/months/years — and an optional
 * start date (ADR-0024): left empty at creation it is set to the creation
 * day, so every definition always carries one. A null `start_date` is
 * omitted from the wire body (the converter skips default-valued fields) —
 * "start today" needs no typing.
 */
@Serializable
data class RecurringIncomeCreateRequest(
    val name: String,
    val amount: String,
    val interval_value: Int,
    val interval_unit: IntervalUnit,
    val start_date: String? = null,
)

/**
 * Edit a Recurring Income: the form always sends the whole definition —
 * every field present (the converter's `explicitNulls`) — under the
 * TransactionUpdate contract (a field present is applied even when null).
 * `start_date` is the one exception to the null-clears rule and is
 * non-nullable here by type: a definition always carries a start date
 * (ADR-0024), it can be changed, never unset, and the backend answers 422
 * on an explicit null. The backend also answers 409 on a duplicate name.
 */
@Serializable
data class RecurringIncomeUpdateRequest(
    val name: String,
    val amount: String,
    val interval_value: Int,
    val interval_unit: IntervalUnit,
    val start_date: String,
)

/**
 * Recurring Incomes resource (web issue #60): the list, sorted by next due
 * date ascending (ties by name) — the Recurring screen re-orders it by the
 * oldest Unpaid Occurrence's date for its Due Month sections (web issue
 * #134) —
 * the create/edit/freeze writes, the delete of a frozen definition with no
 * linked Transaction and its undo (web ADR-0034: a delete never severs a
 * link), and the Occurrences read and its per-Occurrence skip write (web
 * ADR-0026) — the card Skip/Un-skip toggle is gone with the endpoint it
 * pressed.
 */
interface RecurringIncomeApi {

    @GET("recurring-incomes")
    suspend fun list(@Query("include_frozen") includeFrozen: Boolean = false): List<RecurringIncomeDto>

    /** 201 with the created Recurring Income; 409 duplicate name; 422 on a
     * start date that is not a Europe/Rome calendar day. */
    @POST("recurring-incomes")
    suspend fun create(@Body body: RecurringIncomeCreateRequest): RecurringIncomeDto

    /** 409 duplicate name; 422 on an invalid start date or an explicit
     * null one — a definition always carries its start date (ADR-0024). */
    @PATCH("recurring-incomes/{id}")
    suspend fun update(@Path("id") id: Int, @Body body: RecurringIncomeUpdateRequest): RecurringIncomeDto

    /** Freeze a Recurring Income (ADR-0028): clean up unpaid/skipped
     * Occurrences, stop generating new ones. All links to Transactions
     * survive intact. Returns the frozen definition. */
    @POST("recurring-incomes/{id}/freeze")
    suspend fun freeze(@Path("id") id: Int): RecurringIncomeDto

    /** Unfreeze a frozen Recurring Income (ADR-0028): restore editability
     * and resume Occurrence generation on the natural cycle. 409 if the
     * name collides with an active definition. */
    @POST("recurring-incomes/{id}/unfreeze")
    suspend fun unfreeze(@Path("id") id: Int): RecurringIncomeDto

    /** Delete a frozen Recurring Income no Transaction is linked to, for
     * good (web ADR-0034). Answers the full row — the Undo replay payload.
     * 422 with a rule `detail` on an active definition or one with linked
     * Transactions ("3 transactions are linked to this recurring income —
     * unlink them first"). */
    @DELETE("recurring-incomes/{id}")
    suspend fun delete(@Path("id") id: Int): RecurringIncomeDto

    /** Re-insert a deleted definition from the row [delete] answered: same
     * id, still frozen with its freeze date. 409 when its name was taken in
     * the meantime. */
    @POST("recurring-incomes/undo")
    suspend fun undo(@Body body: RecurringIncomeDto): RecurringIncomeDto

    /** The Occu section's read (web ADR-0026), the mirror of the
     * Costs side: every non-Paid Occurrence with its skipped state —
     * newest first, the one order the edit modal renders. The response is
     * the section's whole state; the order is server-computed and
     * authoritative — a client renders the list verbatim and never
     * re-sorts it. Foreign ids answer 403. */
    @GET("recurring-incomes/{id}/occurrences")
    suspend fun occurrences(@Path("id") id: Int): List<RecurringOccurrenceDto>

    /** The per-Occurrence skip write (web ADR-0026), the mirror of the
     * Costs side: state the row's skipped state — skip or un-skip —
     * idempotently (a double tap cannot double-flip). 422 on a Paid
     * Occurrence or a date that is not one of the definition's
     * Occurrences. The answer is the refreshed read, so the modal swaps
     * its rows in without a second fetch. Foreign ids answer 403. */
    @PUT("recurring-incomes/{id}/occurrences/{occurrenceDate}")
    suspend fun setOccurrenceSkipped(
        @Path("id") id: Int,
        @Path("occurrenceDate") occurrenceDate: String,
        @Body body: RecurringOccurrenceUpdateRequest,
    ): List<RecurringOccurrenceDto>

    /** The dates of the Occurrences the next [count] new links to the
     * definition would pay, in order (web ADR-0041, web issue #166): what
     * the Transaction form names on its link rows before the Save, the
     * same definition picked in several rows included. `freed_link_id`
     * (repeated) names the saved links the edit in progress removes: a
     * write frees them before it resolves its new links, so their
     * Occurrences are payable again. Skipped Occurrences are stepped over;
     * a frozen definition answers nothing. A read: the Save resolves
     * again, at its own time. Foreign ids answer 403. */
    @GET("recurring-incomes/{id}/next-unpaid-occurrences")
    suspend fun nextUnpaidOccurrences(
        @Path("id") id: Int,
        @Query("count") count: Int,
        @Query("freed_link_id") freedLinkIds: List<Int>,
    ): List<String>
}
