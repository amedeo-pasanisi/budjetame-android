package com.budjetame.android.data.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/** Transaction types (CONTEXT.md); the wire values match the backend's enum. */
@Serializable
enum class TransactionType {
    @SerialName("expense") EXPENSE,
    @SerialName("income") INCOME,
    @SerialName("opening_balance") OPENING_BALANCE,
    @SerialName("transfer") TRANSFER,
}

/**
 * The type's wire word outside a JSON body — the `type` query value: read
 * off the `@SerialName` above, so the backend's words are spelled once.
 */
val TransactionType.wireName: String
    get() = Json.encodeToJsonElement(TransactionType.serializer(), this).jsonPrimitive.content

/**
 * The Transaction type whose Transactions carry a Category of this type
 * (CONTEXT.md): an expense Category's are Expenses, an income one's
 * Incomes. The one place the two enums are matched up — [categoryType]
 * is this mapping read backwards.
 */
val CategoryType.transactionType: TransactionType
    get() = when (this) {
        CategoryType.EXPENSE -> TransactionType.EXPENSE
        CategoryType.INCOME -> TransactionType.INCOME
    }

/**
 * The Category type this Transaction type's Categories belong to — the
 * inverse of [transactionType]. A Transfer or an Opening Balance can never
 * carry a Category: null.
 */
val TransactionType.categoryType: CategoryType?
    get() = CategoryType.entries.find { it.transactionType == this }

/** The two kinds of Recurring definition a link can name (web ADR-0041);
 * the wire values match the backend's. */
@Serializable
enum class RecurringKind {
    @SerialName("cost") COST,
    @SerialName("income") INCOME,
}

/**
 * One Recurring link of a Transaction (web ADR-0041, web issue #165): the
 * link's own `id` — what an edit names to keep it — the `kind` and
 * `definition_id` of the Recurring Cost or Recurring Income it pays (the
 * two kinds number their definitions apart), and `occurrence_date`, the
 * Occurrence pinned at link time and never reassigned. A link stored
 * before a pin was required may carry none.
 */
@Serializable
data class RecurringLinkDto(
    val id: Int,
    val kind: RecurringKind,
    val definition_id: Int,
    val occurrence_date: String? = null,
)

/**
 * One entry of the list of links a write wants the Transaction to end with
 * (web ADR-0041): exactly one of the two — `link_id` keeps a link the
 * Transaction already has, with its pin; `definition_id` asks for a new
 * link, which pays that definition's oldest Unpaid, un-Skipped Occurrence.
 * The kind is never sent: the Transaction's type and, for a Transfer, its
 * direction pick it (ADR-0008). The unset one stays off the wire.
 */
@Serializable
data class RecurringLinkWrite(
    val link_id: Int? = null,
    val definition_id: Int? = null,
)

/**
 * A Transaction as seen through the API. Expense/Income/Opening Balance fill
 * `wallet_id`; a Transfer fills `source_wallet_id` and
 * `destination_wallet_id` and never carries a Category. Amounts travel as
 * strings ("12.50"); `date` is the calendar day in Europe/Rome (CONTEXT.md).
 */
@Serializable
data class TransactionDto(
    val id: Int,
    val type: TransactionType,
    val amount: String,
    val date: String,
    val wallet_id: Int? = null,
    val source_wallet_id: Int? = null,
    val destination_wallet_id: Int? = null,
    val category_id: Int? = null,
    /** The Recurring links, in the order they were made (web ADR-0041):
     * empty when the Transaction pays nothing recurring. */
    val links: List<RecurringLinkDto> = emptyList(),
    val description: String? = null,
    val latitude: String? = null,
    val longitude: String? = null,
    val place_name: String? = null,
    val place_id: String? = null,
    /** True on the Transfer of a Share a Shared Expense wrote (issue #90,
     * web #153): never shown, read for the "For" picker's suggestions and
     * sent back on Undo so the Share comes back a Share. */
    val is_share: Boolean = false,
    val warning: Boolean = false,
    val created_at: String,
    /** Mirroring (web #156; values and readers in Mirroring.kt): which half
     * of a live mirrored pair this is, and the other side's state. */
    val mirror_role: String? = null,
    val mirror_state: String? = null,
    /** Opaque pair key, kept only to send back on Undo (web #158). */
    val mirror_key: String? = null,
)

/**
 * One page of the Transactions list (cursor paging, web issue #30): the
 * page's rows, newest first, and the opaque `next_cursor` for the next page
 * — null exactly when this is the last page. Clients hand `next_cursor`
 * back verbatim; they never parse it.
 */
@Serializable
data class TransactionPageDto(
    val items: List<TransactionDto>,
    val next_cursor: String? = null,
)

/** Page size for the ledger, matching the backend default (web issue #30). */
const val TRANSACTION_PAGE_LIMIT = 50

/**
 * Record an Expense, Income, or Transfer (never an Opening Balance — those
 * are created by the Wallet lifecycle). Expense/Income fill `wallet_id`
 * (plus an optional matching `category_id`); a Transfer fills
 * `source_wallet_id` and `destination_wallet_id` and never carries a
 * Category. `links` is the ordered list of Recurring links the Transaction
 * pays (web ADR-0041): each entry names a `definition_id` of the kind the
 * Transaction carries — a Recurring Cost for an Expense or a Transfer to a
 * Contact Wallet, a Recurring Income for an Income or a Transfer from one
 * (ADR-0008) — and pays its oldest Unpaid Occurrence, in list order.
 * Amounts travel as strings; `date` is the calendar day in Europe/Rome
 * (CONTEXT.md). Default-valued fields are omitted from the wire body (the
 * converter skips them), so a Transfer never sends
 * `wallet_id`/`category_id`, an Expense never sends the Transfer legs, and
 * an unlinked Transaction never sends `links` — on a create an absent
 * list is no links.
 */
@Serializable
data class TransactionCreateRequest(
    val type: TransactionType,
    val amount: String,
    val date: String,
    val wallet_id: Int? = null,
    val source_wallet_id: Int? = null,
    val destination_wallet_id: Int? = null,
    val category_id: Int? = null,
    val links: List<RecurringLinkWrite> = emptyList(),
    val description: String? = null,
    // The optional Geographic Location (ticket #29): coordinates as decimal
    // strings plus the Place reference (ADR-0005). Null = omitted from the
    // wire body (the converter skips default-valued fields) — a fresh
    // create carries no location at all; a located one sends the four keys.
    val latitude: String? = null,
    val longitude: String? = null,
    val place_name: String? = null,
    val place_id: String? = null,
)

/**
 * Edit an Expense or Income: amount, date, and description are always sent
 * (`null` description clears it); `category_id` is always sent too — a
 * field present in the PATCH is applied even when null, which is how
 * clearing the Category works.
 *
 * `links` is the complete ordered list of Recurring links the Transaction
 * should end with (web ADR-0041): an entry naming a `link_id` keeps that
 * link and its pin, one naming a `definition_id` adds a link, and a link
 * the list leaves out is removed, freeing its Occurrence. Left null it
 * stays off the wire and the stored links and their pins are untouched —
 * a date or amount edit never sends them; an empty list removes them all.
 *
 * The location's four keys are always on the wire (no defaults): values
 * set the Geographic Location, explicit nulls clear it — the backend
 * applies a present key even when null (ADR-0005 parity, ticket #29), so
 * an edit that removes the location clears it, and an untouched one keeps
 * it.
 */
@Serializable
data class TransactionUpdateRequest(
    val amount: String,
    val date: String,
    val category_id: Int?,
    val description: String?,
    val links: List<RecurringLinkWrite>? = null,
    val latitude: String?,
    val longitude: String?,
    val place_name: String?,
    val place_id: String?,
)

/**
 * Edit a Transfer: the Expense/Income edit without `category_id` — the
 * backend rejects that key on a Transfer even when it is null, so the
 * field must not exist on the wire. `links` follows the same contract as
 * [TransactionUpdateRequest]'s.
 */
@Serializable
data class TransactionTransferUpdateRequest(
    val amount: String,
    val date: String,
    val description: String?,
    val links: List<RecurringLinkWrite>? = null,
    val latitude: String?,
    val longitude: String?,
    val place_name: String?,
    val place_id: String?,
)

/**
 * Undo a Transaction delete (web ADR-0031, ticket #58): the row the client
 * held when the user deleted it, sent back field for field so the server
 * re-inserts the very same Transaction — same id, same date, and its
 * Recurring `links` as the row carried them, each back on the Occurrence it
 * paid (web ADR-0041; a link's former `id` is accepted and ignored). The
 * backend forbids extra keys, so only these fields exist. A field left at
 * its null default is dropped from the wire (the converter skips
 * default-valued fields even with `explicitNulls`), and the backend reads a
 * missing field as null.
 */
@Serializable
data class TransactionUndoRequest(
    val id: Int,
    val type: TransactionType,
    val amount: String,
    val date: String,
    val wallet_id: Int? = null,
    val source_wallet_id: Int? = null,
    val destination_wallet_id: Int? = null,
    val category_id: Int? = null,
    val links: List<RecurringLinkDto> = emptyList(),
    val description: String? = null,
    val latitude: String? = null,
    val longitude: String? = null,
    val place_name: String? = null,
    val place_id: String? = null,
    /** A Share's Transfer (issue #90) comes back a Share; false is the
     * server default and stays off the wire. */
    val is_share: Boolean = false,
    /** A half of a mirrored pair sends its pair key back, so the pair — or
     * the pending Draft — comes back instead of an unpaired Transaction
     * (issue #95, web #158). */
    val mirror_key: String? = null,
)

/** The result of a Transaction delete (US10/ID8): the Cash negative-balance
 * indicator — true exactly when the delete left a Cash Wallet negative. */
@Serializable
data class TransactionDeleteResultDto(
    val warning: Boolean,
)

/**
 * Transactions resource (web issue #17): the ledger listing with cursor
 * paging and the shared filter set — a Wallet (frozen ones included,
 * matching a Transfer on either leg), a Category, an inclusive Europe/Rome
 * date range, the Description needle (case-insensitive, accent-exact,
 * literal), and the Recurring link (web issue #86): a specific definition
 * id narrows to the Transactions with a link to that Recurring Cost or
 * Recurring Income — a Transaction that pays several definitions is listed
 * under each (web ADR-0041). At most one of the two recurring keys is ever
 * sent — the filter bar's Recurring select is a single pick, and a
 * Transaction's links are one kind; a missing or foreign
 * definition id answers 403 like the other filters. Web issue #136 adds
 * the Transaction type (`type`, the backend's enum word; absent = every
 * type) and Uncategorized (`uncategorized=true`: the Expenses and Incomes
 * with no Category, never a Transfer or an Opening Balance). Absent query
 * params are omitted by Retrofit.
 */
interface TransactionApi {

    /**
     * The whole filtered ledger as the import template's .xlsx (US 7.3,
     * ticket #28): the export carries exactly the listing's filter set —
     * never the paging keys — and answers the raw workbook, not JSON, so
     * Retrofit returns the unparsed response: the file's bytes come from
     * the body, the dated filename from Content-Disposition. Absent query
     * params are omitted by Retrofit, like the listing's.
     */
    @GET("transactions/export")
    suspend fun export(
        @Query("wallet_id") walletId: Int? = null,
        @Query("category_id") categoryId: Int? = null,
        @Query("type") type: String? = null,
        @Query("uncategorized") uncategorized: Boolean? = null,
        @Query("from_date") fromDate: String? = null,
        @Query("to_date") toDate: String? = null,
        @Query("recurring_cost_id") recurringCostId: Int? = null,
        @Query("recurring_income_id") recurringIncomeId: Int? = null,
        @Query("q") q: String? = null,
    ): Response<ResponseBody>

    @GET("transactions")
    suspend fun list(
        @Query("wallet_id") walletId: Int? = null,
        @Query("category_id") categoryId: Int? = null,
        @Query("type") type: String? = null,
        @Query("uncategorized") uncategorized: Boolean? = null,
        @Query("from_date") fromDate: String? = null,
        @Query("to_date") toDate: String? = null,
        @Query("recurring_cost_id") recurringCostId: Int? = null,
        @Query("recurring_income_id") recurringIncomeId: Int? = null,
        @Query("q") q: String? = null,
        @Query("limit") limit: Int = TRANSACTION_PAGE_LIMIT,
        @Query("cursor") cursor: String? = null,
    ): TransactionPageDto

    /** 201 with the created Transaction; 422 on a type-rule violation. */
    @POST("transactions")
    suspend fun create(@Body body: TransactionCreateRequest): TransactionDto

    /** 201 with the Transactions a Shared Expense wrote (issue #90, web
     * #153); 422 with a rule code (`shared_expense.*`, `paying_wallet.*`,
     * `wallet.frozen`, …), 403 for a foreign Wallet or Category. */
    @POST("shared-expenses")
    suspend fun createSharedExpense(@Body body: SharedExpenseCreateRequest): SharedExpenseResultDto

    /** PATCH for an Expense or Income: `category_id` is always present. */
    @PATCH("transactions/{id}")
    suspend fun update(
        @Path("id") id: Int,
        @Body body: TransactionUpdateRequest,
    ): TransactionDto

    /** PATCH for a Transfer: no `category_id` key on the wire. */
    @PATCH("transactions/{id}")
    suspend fun updateTransfer(
        @Path("id") id: Int,
        @Body body: TransactionTransferUpdateRequest,
    ): TransactionDto

    /** 200 with the Cash negative-balance indicator; 422 on a frozen Wallet
     * or an Opening Balance (both are read-only). */
    @DELETE("transactions/{id}")
    suspend fun delete(@Path("id") id: Int): TransactionDeleteResultDto

    /** 201 with the re-inserted Transaction under its original id; 403 when
     * a referenced Wallet, Category or definition is foreign or gone, 422
     * on a rule error (a pinned Occurrence already paid, a frozen
     * Wallet); nothing is restored in part. */
    @POST("transactions/undo")
    suspend fun undo(@Body body: TransactionUndoRequest): TransactionDto
}
