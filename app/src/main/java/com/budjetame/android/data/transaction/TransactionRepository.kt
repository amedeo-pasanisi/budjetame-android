package com.budjetame.android.data.transaction

import com.budjetame.android.data.api.RecurringLinkWrite
import com.budjetame.android.data.api.SharedExpenseCreateRequest
import com.budjetame.android.data.api.SharedExpenseResultDto
import com.budjetame.android.data.api.TRANSACTION_PAGE_LIMIT
import com.budjetame.android.data.api.TransactionApi
import com.budjetame.android.data.api.TransactionCreateRequest
import com.budjetame.android.data.api.TransactionDeleteResultDto
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionPageDto
import com.budjetame.android.data.api.TransactionTransferUpdateRequest
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.TransactionUndoRequest
import com.budjetame.android.data.api.TransactionUpdateRequest
import com.budjetame.android.data.api.toApiException
import com.budjetame.android.data.api.wireName
import retrofit2.HttpException

/**
 * The ledger's Category filter (web issue #136; CONTEXT.md, Rules): every
 * Category, one Category, or Uncategorized — the Expenses and Incomes with
 * no Category. One choice of the three, as the Filters panel's Category
 * select offers them; on the wire it is the `category_id` and
 * `uncategorized` query params, of which at most one is ever sent.
 */
sealed interface CategoryFilter {
    data object All : CategoryFilter
    data class One(val categoryId: Int) : CategoryFilter
    data object Uncategorized : CategoryFilter
}

/**
 * The ledger's filter set (web issues #17/#33/#54/#86): the same names the
 * backend accepts, so the listing and the export (M3) share them. Absent
 * values mean "all". The Recurring definition filter (web issue #86)
 * narrows to the Transactions that pay one definition:
 * `recurringCostId` a Recurring Cost, `recurringIncomeId` a Recurring
 * Income — a Transaction with several links is listed under each
 * definition it pays (web ADR-0041). At most one of the two is ever set —
 * the filter bar's Recurring select is a single pick — but
 * each is its own key so a cost and an income that share an id can never
 * be confused. Web issue #136 adds the Transaction type and Uncategorized.
 */
data class TransactionFilters(
    val walletId: Int? = null,
    val category: CategoryFilter = CategoryFilter.All,
    /** The Transaction type the list narrows to (web issue #136): null =
     * every type. */
    val type: TransactionType? = null,
    val fromDate: String? = null,
    val toDate: String? = null,
    /** The Recurring Cost definition the list narrows to (web issue #86). */
    val recurringCostId: Int? = null,
    /** The Recurring Income definition the list narrows to (web issue #86). */
    val recurringIncomeId: Int? = null,
    /** The Description needle (ADR-0009): sent only when non-blank; the
     * backend matches it case-insensitively as a literal substring. */
    val q: String? = null,
) {
    /** True when any Filters-bar field is set — the search needle is not a
     * filter-bar field, it rides along with them (ADR-0009). */
    val active: Boolean
        get() = walletId != null || category != CategoryFilter.All || type != null ||
            fromDate != null || toDate != null ||
            recurringCostId != null || recurringIncomeId != null

    /** The `category_id` query value: the one Category's id, else
     * omitted. */
    internal val categoryIdParam: Int?
        get() = (category as? CategoryFilter.One)?.categoryId

    /** The `type` query value: the backend's own word for the type. */
    internal val typeParam: String?
        get() = type?.wireName

    /** The `uncategorized` query value: `true` when set, else omitted —
     * never an explicit `false`. */
    internal val uncategorizedParam: Boolean?
        get() = if (category == CategoryFilter.Uncategorized) true else null
}

/** The transaction operations screens call (UI-independent). */
interface TransactionGateway {

    /** One page of the ledger, newest first. `cursor` is the opaque token
     * the previous page returned, handed back verbatim. */
    suspend fun fetchPage(
        filters: TransactionFilters,
        cursor: String? = null,
        limit: Int = TRANSACTION_PAGE_LIMIT,
    ): TransactionPageDto

    /** Record an Expense, Income, or Transfer. */
    suspend fun createTransaction(draft: TransactionDraft): TransactionDto

    /** Edit an Expense, Income, or Transfer; type and Wallets cannot change. */
    suspend fun updateTransaction(id: Int, draft: TransactionDraft): TransactionDto

    /** Delete a Transaction; the result carries the Cash negative-balance
     * indicator. */
    suspend fun deleteTransaction(id: Int): TransactionDeleteResultDto

    /** Undo a delete (web ADR-0031): send back the row held when it was
     * deleted; the server re-inserts the very same Transaction and answers
     * it. A failure carries the server's `detail` (403 foreign or missing
     * reference, 422 rule error) and restores nothing. */
    suspend fun undoTransaction(row: TransactionDto): TransactionDto

    /** The whole filtered ledger as the import template's .xlsx (US 7.3):
     * every Transaction matching `filters` — the same filter set the
     * listing uses, search included — not just the visible page. The file
     * and its dated name are exactly what the backend produced (the
     * client never reshapes the workbook). */
    suspend fun export(filters: TransactionFilters): ExportFile

    /** Record a Shared Expense (issue #90, web #153): the server writes my
     * Share as an Expense and a Share Transfer to each Contact Wallet, and
     * answers them with the Cash negative-balance indicator. A refused rule
     * carries its code (#89). The default body keeps the screen fakes that
     * never split an expense compiling. */
    suspend fun createSharedExpense(draft: SharedExpenseDraft): SharedExpenseResultDto =
        throw UnsupportedOperationException("This gateway records no Shared Expense")
}

/**
 * What the "Split with others" form drafts (issue #90) — UI-independent,
 * like [TransactionDraft]. `amount` is the total paid, `walletId` the Wallet
 * I paid with, `categoryId` my own Share's Category (dropped when I am not
 * included), `contactWalletIds` the people in the form's order — the order
 * the leftover cents of the equal split go in, after me.
 *
 * Typed Shares (#91, web #154): `contactShares` non-null, one per
 * `contactWalletIds` entry, and `myShare` non-null exactly when I am one of
 * the people. A Contact Wallet that paid (#91): `paidByWalletId`, with
 * `amount` my own Share and no paying Wallet, people or Shares.
 */
data class SharedExpenseDraft(
    val date: String,
    val amount: String,
    val description: String?,
    val walletId: Int?,
    val categoryId: Int?,
    val contactWalletIds: List<Int>,
    val includeMe: Boolean,
    val myShare: String? = null,
    val contactShares: List<String>? = null,
    val paidByWalletId: Int? = null,
)

/** The wire body of a Shared Expense — `POST /shared-expenses`, and the
 * bundle Approve's `shared_expense` (issue #98): my Share's Category only
 * when I am included. */
internal fun sharedExpenseRequestOf(draft: SharedExpenseDraft) = SharedExpenseCreateRequest(
    date = draft.date,
    amount = draft.amount,
    description = draft.description,
    wallet_id = draft.walletId,
    category_id = draft.categoryId.takeIf { draft.includeMe },
    contact_wallet_ids = draft.contactWalletIds,
    include_me = draft.includeMe,
    my_share = draft.myShare,
    contact_shares = draft.contactShares,
    paid_by_wallet_id = draft.paidByWalletId,
)

/**
 * The fields a create or edit form drafts — UI-independent, so a future
 * Gemini App Functions capability calls the same gateway methods. `type` is
 * one of EXPENSE, INCOME, or TRANSFER (an Opening Balance is never created
 * or edited here). Expense/Income fill `walletId` (plus an optional
 * `categoryId`); a Transfer fills `sourceWalletId` and `destinationWalletId`.
 * `links` is the complete ordered list of Recurring links the Transaction
 * should end with (web ADR-0041), of the one kind its type — and, for a
 * Transfer, its direction — carries (ADR-0008). On create every entry is a
 * [RecurringLinkInput.New] and null is no links. On edit null leaves the
 * stored links and their pins untouched — a mere amount or date edit never
 * sends them — and a list, empty included, replaces them: a
 * [RecurringLinkInput.Kept] keeps its pin, a [RecurringLinkInput.New] is
 * resolved by the server, a stored link left out is removed.
 * `location` is the optional Geographic Location's coordinates (ticket
 * #29); `place` is its optional Place reference (ADR-0005 parity). The
 * location keys are always sent on the wire — values or explicit nulls
 * (the backend applies a present key even when null, so a removed location
 * clears); the Place never travels without coordinates, and a
 * coordinates-only pick or GPS clears it.
 */
data class TransactionDraft(
    val type: TransactionType,
    val amount: String,
    val date: String,
    val walletId: Int? = null,
    val sourceWalletId: Int? = null,
    val destinationWalletId: Int? = null,
    val categoryId: Int? = null,
    val links: List<RecurringLinkInput>? = null,
    val description: String? = null,
    /** The Geographic Location's coordinates (ticket #29), null = none. */
    val location: LatLng? = null,
    /** The optional Place reference (ADR-0005 parity); only meaningful
     * with `location` — the wire mapping never sends it without
     * coordinates. */
    val place: Place? = null,
)

/**
 * One entry of the list of Recurring links a write asks for (web ADR-0041):
 * a link the Transaction already has, kept with the Occurrence it pays, or
 * a new link to a definition, which pays its oldest Unpaid, un-Skipped
 * Occurrence. The kind is never named: the Transaction's own picks it.
 */
sealed interface RecurringLinkInput {
    data class Kept(val linkId: Int) : RecurringLinkInput
    data class New(val definitionId: Int) : RecurringLinkInput
}

/** The wire entries of a list of links, in order. */
private fun linkEntries(links: List<RecurringLinkInput>): List<RecurringLinkWrite> = links.map { link ->
    when (link) {
        is RecurringLinkInput.Kept -> RecurringLinkWrite(link_id = link.linkId)
        is RecurringLinkInput.New -> RecurringLinkWrite(definition_id = link.definitionId)
    }
}

/** The API-backed TransactionGateway (web issues #17/#30, #20's write path). */
class ApiTransactionRepository(private val api: TransactionApi) : TransactionGateway {

    override suspend fun fetchPage(
        filters: TransactionFilters,
        cursor: String?,
        limit: Int,
    ): TransactionPageDto = call {
        api.list(
            walletId = filters.walletId,
            categoryId = filters.categoryIdParam,
            type = filters.typeParam,
            uncategorized = filters.uncategorizedParam,
            fromDate = filters.fromDate,
            toDate = filters.toDate,
            recurringCostId = filters.recurringCostId,
            recurringIncomeId = filters.recurringIncomeId,
            // A blank or whitespace-only needle means no search (ADR-0009),
            // so the param is omitted rather than sent empty.
            q = filters.q?.takeIf { it.isNotBlank() },
            limit = limit,
            cursor = cursor,
        )
    }

    override suspend fun createTransaction(draft: TransactionDraft): TransactionDto =
        call { api.create(createRequestOf(draft)) }

    override suspend fun updateTransaction(id: Int, draft: TransactionDraft): TransactionDto {
        // The location is always sent on an edit — values set it, explicit
        // nulls clear it (the backend applies a present key even when null,
        // ADR-0005): the form holds the whole location state, so the stored
        // keys can never stay behind. The Place never travels without
        // coordinates: a coordinates-only pick (free-map tap, GPS) or a
        // Remove clears it with them.
        val wire = locationFields(draft)
        // The links ride only when the draft names them (web ADR-0041):
        // absent, the stored links and their pins stay as they are.
        val links = draft.links?.let(::linkEntries)
        return call {
            if (draft.type == TransactionType.TRANSFER) {
                api.updateTransfer(
                    id,
                    TransactionTransferUpdateRequest(
                        amount = draft.amount,
                        date = draft.date,
                        description = draft.description,
                        links = links,
                        latitude = wire.latitude,
                        longitude = wire.longitude,
                        place_name = wire.place_name,
                        place_id = wire.place_id,
                    ),
                )
            } else {
                api.update(
                    id,
                    TransactionUpdateRequest(
                        amount = draft.amount,
                        date = draft.date,
                        category_id = draft.categoryId,
                        description = draft.description,
                        links = links,
                        latitude = wire.latitude,
                        longitude = wire.longitude,
                        place_name = wire.place_name,
                        place_id = wire.place_id,
                    ),
                )
            }
        }
    }

    override suspend fun createSharedExpense(draft: SharedExpenseDraft): SharedExpenseResultDto = call {
        api.createSharedExpense(sharedExpenseRequestOf(draft))
    }

    override suspend fun deleteTransaction(id: Int): TransactionDeleteResultDto =
        call { api.delete(id) }

    override suspend fun undoTransaction(row: TransactionDto): TransactionDto =
        call { api.undo(undoRequestOf(row)) }

    override suspend fun export(filters: TransactionFilters): ExportFile {
        // A raw-body endpoint: Retrofit does not throw for a non-2xx (the
        // body is .xlsx, not JSON), so the mapping checks the response and
        // reuses the same detail parsing as the HttpException mapping.
        val response = api.export(
            walletId = filters.walletId,
            categoryId = filters.categoryIdParam,
            type = filters.typeParam,
            uncategorized = filters.uncategorizedParam,
            fromDate = filters.fromDate,
            toDate = filters.toDate,
            recurringCostId = filters.recurringCostId,
            recurringIncomeId = filters.recurringIncomeId,
            // A blank or whitespace-only needle means no search (ADR-0009),
            // so the param is omitted rather than sent empty.
            q = filters.q?.takeIf { it.isNotBlank() },
        )
        if (!response.isSuccessful) throw response.toApiException()
        return ExportFile(
            filename = exportFilename(response.headers()["Content-Disposition"]),
            content = response.body()?.bytes() ?: ByteArray(0),
        )
    }

    private suspend fun <T> call(block: suspend () -> T): T = try {
        block()
    } catch (error: HttpException) {
        throw error.toApiException()
    }
}

/** The undo body for a held row: exactly the fields the backend's
 * TransactionUndoRequest takes, nothing else (it forbids extra keys). */
internal fun undoRequestOf(row: TransactionDto): TransactionUndoRequest = TransactionUndoRequest(
    id = row.id,
    type = row.type,
    amount = row.amount,
    date = row.date,
    wallet_id = row.wallet_id,
    source_wallet_id = row.source_wallet_id,
    destination_wallet_id = row.destination_wallet_id,
    category_id = row.category_id,
    // Every link goes back as the row carried it, pin included (web
    // ADR-0041): the server restores them all or refuses the undo whole.
    links = row.links,
    description = row.description,
    latitude = row.latitude,
    longitude = row.longitude,
    place_name = row.place_name,
    place_id = row.place_id,
    is_share = row.is_share,
    mirror_key = row.mirror_key,
)

/**
 * The create body for a form draft — the ledger's create and the Draft
 * Transaction's edited Approve (ADR-0036) send the same shape. The
 * location's four keys travel whenever the form carries a location (a
 * fresh create has nothing to clear, so a locationless create omits them).
 */
internal fun createRequestOf(draft: TransactionDraft): TransactionCreateRequest {
    val location = locationFields(draft)
    return TransactionCreateRequest(
        type = draft.type,
        amount = draft.amount,
        date = draft.date,
        wallet_id = draft.walletId,
        source_wallet_id = draft.sourceWalletId,
        destination_wallet_id = draft.destinationWalletId,
        category_id = draft.categoryId,
        links = linkEntries(draft.links.orEmpty()),
        description = draft.description,
        latitude = location.latitude,
        longitude = location.longitude,
        place_name = location.place_name,
        place_id = location.place_id,
    )
}

/** The wire's four location keys for a draft (ticket #29): coordinates
 * serialized through the shared helpers, and the Place only when it can
 * accompany them — a Place without coordinates is outside the model
 * (CONTEXT.md), so a locationless draft clears the place keys too. */
private fun locationFields(draft: TransactionDraft): LocationFields {
    val wire = latLngToWire(draft.location)
    val place = draft.place.takeIf { draft.location != null }
    return LocationFields(
        latitude = wire.latitude,
        longitude = wire.longitude,
        place_name = place?.name,
        place_id = place?.placeId,
    )
}

/** The four location keys of a request body. */
private data class LocationFields(
    val latitude: String?,
    val longitude: String?,
    val place_name: String?,
    val place_id: String?,
)
