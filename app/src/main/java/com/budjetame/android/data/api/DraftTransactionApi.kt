package com.budjetame.android.data.api

import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

/**
 * A Draft Transaction as seen through the API (CONTEXT.md; ADR-0036 in the
 * web repo): the stored, unapproved record the Assistant produces — a
 * Transaction's fields, any of them still missing (null) — scoped to the
 * Account and counting toward nothing until Approved. `type` is never an
 * Opening Balance; `date` is the Europe/Rome calendar day.
 */
@Serializable
data class DraftTransactionDto(
    val id: Int,
    val type: TransactionType? = null,
    val amount: String? = null,
    val date: String? = null,
    val wallet_id: Int? = null,
    val source_wallet_id: Int? = null,
    val destination_wallet_id: Int? = null,
    val category_id: Int? = null,
    /** The Recurring definitions the Draft Transaction is meant to pay, in
     * order (web ADR-0041): none pinned to an Occurrence yet — Approve pins
     * them. */
    val links: List<DraftLinkDto> = emptyList(),
    val description: String? = null,
    val created_at: String,
    /** Mirroring (web #156; values and readers in Mirroring.kt). */
    val origin: String = DraftOrigin.ASSISTANT,
    val purpose: String = DraftPurpose.NEW,
    /** Opaque: group by it, never parse it. */
    val bundle_key: String? = null,
    val bundle_kind: String? = null,
    /** A mirrored Draft's author: the name I know the other person by. */
    val entered_by: String? = null,
    /** `source_wallet_id` / `destination_wallet_id`: the Transfer leg of a
     * mirrored Draft left for a Wallet of my own; null otherwise. */
    val own_wallet_field: String? = null,
)

/** One Recurring definition a Draft Transaction is meant to pay (web
 * ADR-0041): unlike a Transaction's write entry it states its `kind` — a
 * Draft Transaction may have no type yet to tell it. */
@Serializable
data class DraftLinkDto(
    val kind: RecurringKind,
    val definition_id: Int,
)

/**
 * Draft Transactions resource (web issues #122/#123/#125). Every write goes
 * through the transport, so it bumps the data version (ADR-0002).
 */
interface DraftTransactionApi {

    /** The Account's Drafts, oldest first; never paginated. */
    @GET("draft-transactions")
    suspend fun list(): List<DraftTransactionDto>

    /** Approve the Draft as it stands — the one tap. 201 with the created
     * Transaction (write warning included); 422 with the broken rule as
     * `detail`, the Draft left in place; 403 when it is gone. */
    @POST("draft-transactions/{id}/approve")
    suspend fun approve(@Path("id") id: Int): TransactionDto

    /** Approve with the form's edited fields — the full create body, used in
     * place of the Draft's. Same answers as the one tap. */
    @POST("draft-transactions/{id}/approve")
    suspend fun approveEdited(@Path("id") id: Int, @Body body: TransactionCreateRequest): TransactionDto

    /** Discard: 204; nothing is created, and there is no Undo. */
    /** Approve a correction or a removal of a mirrored pair as it stands
     * (issue #95, web #158): no body; answers `[changed]` for a
     * replacement, `[]` after a removal. */
    @POST("draft-transactions/{id}/approve-change")
    suspend fun approveChange(@Path("id") id: Int): List<TransactionDto>

    @DELETE("draft-transactions/{id}")
    suspend fun discard(@Path("id") id: Int)

    /** Approve a Shared Expense the Assistant wrote, whole (issue #98, web
     * #161): every Transaction its lines say, or none, answered like
     * `POST /shared-expenses`; the Drafts go in the same step. */
    @POST("draft-transactions/bundles/{key}/approve")
    suspend fun approveBundle(@Path("key") key: String, @Body body: DraftBundleApproveRequest): SharedExpenseResultDto

    /** Discard a Shared Expense the Assistant wrote, whole: 204, no Undo. */
    @DELETE("draft-transactions/bundles/{key}")
    suspend fun discardBundle(@Path("key") key: String)
}

/**
 * The bundle Approve's body (web `DraftBundleApprove`, extra="forbid"):
 * from the card, the paying Wallet and my Share's Category chosen once
 * (absent = keep what the lines carry); from the Shared Expense form opened
 * after a refusal, the form's whole Shared Expense in place of the lines.
 * Null fields stay off the wire.
 */
@Serializable
data class DraftBundleApproveRequest(
    val wallet_id: Int? = null,
    val category_id: Int? = null,
    val shared_expense: SharedExpenseCreateRequest? = null,
)
