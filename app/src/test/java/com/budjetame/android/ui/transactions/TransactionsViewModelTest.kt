package com.budjetame.android.ui.transactions

import androidx.lifecycle.viewModelScope
import com.budjetame.android.MainDispatcherRule
import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.CategoryApi
import com.budjetame.android.data.api.CategoryCreateRequest
import com.budjetame.android.data.api.CategoryDto
import com.budjetame.android.data.api.CategoryType
import com.budjetame.android.data.api.DataVersionClock
import com.budjetame.android.data.api.DraftTransactionApi
import com.budjetame.android.data.api.DraftTransactionDto
import com.budjetame.android.data.api.IntervalUnit
import com.budjetame.android.data.api.RecurringCostApi
import com.budjetame.android.data.api.RecurringCostCreateRequest
import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringIncomeApi
import com.budjetame.android.data.api.RecurringIncomeCreateRequest
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.RecurringOccurrenceDto
import com.budjetame.android.data.api.TransactionApi
import com.budjetame.android.data.api.TransactionCreateRequest
import com.budjetame.android.data.api.TransactionDeleteResultDto
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionExpenseIncomeUpdateRequest
import com.budjetame.android.data.api.TransactionExpenseLinkUpdateRequest
import com.budjetame.android.data.api.TransactionIncomeLinkUpdateRequest
import com.budjetame.android.data.api.TransactionPageDto
import com.budjetame.android.data.api.TransactionTransferCostLinkUpdateRequest
import com.budjetame.android.data.api.TransactionTransferIncomeLinkUpdateRequest
import com.budjetame.android.data.api.TransactionTransferUpdateRequest
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.TransactionUndoRequest
import com.budjetame.android.data.api.WalletApi
import com.budjetame.android.data.api.WalletCreateRequest
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.api.WalletType
import com.budjetame.android.data.category.ApiCategoryRepository
import com.budjetame.android.data.category.CategoryGateway
import com.budjetame.android.data.drafttransaction.ApiDraftTransactionRepository
import com.budjetame.android.data.drafttransaction.DraftTransactionGateway
import com.budjetame.android.data.location.DeviceLocation
import com.budjetame.android.data.recurringcost.ApiRecurringCostRepository
import com.budjetame.android.data.recurringcost.RecurringCostDraft
import com.budjetame.android.data.recurringcost.RecurringCostGateway
import com.budjetame.android.data.recurringincome.ApiRecurringIncomeRepository
import com.budjetame.android.data.recurringincome.RecurringIncomeDraft
import com.budjetame.android.data.recurringincome.RecurringIncomeGateway
import com.budjetame.android.data.transaction.ApiTransactionRepository
import com.budjetame.android.data.transaction.CategoryFilter
import com.budjetame.android.data.transaction.ExportFile
import com.budjetame.android.data.transaction.LatLng
import com.budjetame.android.data.transaction.Place
import com.budjetame.android.data.transaction.TransactionDraft
import com.budjetame.android.data.transaction.TransactionFilters
import com.budjetame.android.data.transaction.TransactionGateway
import com.budjetame.android.data.wallet.ApiWalletRepository
import com.budjetame.android.data.wallet.WalletGateway
import com.budjetame.android.ui.categories.CategoryFields
import com.budjetame.android.ui.common.AmountInputMessages
import com.budjetame.android.ui.common.LedgerDateRange
import com.budjetame.android.ui.common.LedgerJump
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.ui.common.english
import com.budjetame.android.ui.undo.DeletedEntity
import com.budjetame.android.ui.undo.UndoSink
import com.budjetame.android.ui.undo.UndoStack
import com.budjetame.android.ui.undo.undoReplayer
import com.budjetame.android.ui.wallets.WalletFields
import com.budjetame.android.util.Dates
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

private const val EXPORT_CONTENT_TYPE =
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

/** The backend's exact pin-taken detail for an undo (web ADR-0031,
 * services/transactions.py). */
private const val PIN_TAKEN = "This Occurrence was already paid by another Transaction"

/**
 * The Transactions ledger tested at the single seam (the HTTP API): the
 * ViewModel is driven through the real repository, Retrofit, OkHttp, and a
 * MockWebServer whose dispatcher is a small stateful fake of the
 * /transactions resource — the newest-first keyset paging listing over the
 * same filter set the backend applies (wallet on either leg of a Transfer,
 * category, inclusive date range, case-insensitive literal q), plus the
 * create/PATCH/delete writes with the backend's type rules (ticket #20), and
 * the /wallets and /categories resources the rows and the form render from.
 * Requests are captured for assertions (the cursor must be handed back
 * verbatim; the write bodies must carry exactly the type's fields).
 */
class TransactionsViewModelTest {

    /** This test's own data version (ADR-0002): a late write of another
     * test bumps the app's one, never this. */
    private val dataVersion = DataVersionClock()

    @get:Rule
    val mainRule = MainDispatcherRule()

    private data class RecordedCall(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val body: String = "",
    )

    private lateinit var server: MockWebServer
    private lateinit var viewModel: TransactionsViewModel
    private lateinit var transactionsRepository: ApiTransactionRepository
    private lateinit var walletsRepository: ApiWalletRepository
    private lateinit var recurringCostsRepository: ApiRecurringCostRepository
    private lateinit var recurringIncomesRepository: ApiRecurringIncomeRepository

    private val transactionStore = mutableListOf<TransactionDto>()
    private val walletStore = mutableListOf<WalletDto>()
    private val categoryStore = mutableListOf<CategoryDto>()
    private val recurringCostStore = mutableListOf<RecurringCostDto>()
    private val recurringIncomeStore = mutableListOf<RecurringIncomeDto>()
    private val calls = ConcurrentLinkedQueue<RecordedCall>()
    private var listStatus = 200
    private var loadMoreStatus = 200
    private var walletsStatus = 200
    private var categoriesStatus = 200
    private var recurringCostsStatus = 200
    private var recurringIncomesStatus = 200
    private var createStatus = 201

    /** A 422 body the create answers instead of its rules, when set: the
     * error shapes of web #152 (coded, with params, unknown code, schema). */
    private var createRefusal: String? = null
    private var walletCreateStatus = 201
    private var categoryCreateStatus = 201
    private var updateStatus = 200
    private var deleteStatus = 200
    private var undoStatus = 201
    private var exportStatus = 200
    private var createWarning = false
    private var updateWarning = false
    private var deleteWarning = false

    private val json = Json { ignoreUnknownKeys = true }

    /** The fake device GPS (ticket #29): permission state and a canned
     * position, plus an optional "ask" mode — when `granted` is false the
     * ViewModel raises the modal's requestingLocationPermission flag and
     * suspends until the test answers through `onLocationPermissionResult`
     * (the screen's half of the bridge). */
    private class FakeLocation : DeviceLocation {
        var granted = true
        var position: LatLng? = null
        var fetchCount = 0
            private set

        override fun permissionGranted(): Boolean = granted

        override suspend fun currentPosition(): LatLng? {
            fetchCount++
            return position
        }
    }

    private var location = FakeLocation()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        transactionStore.clear()
        walletStore.clear()
        categoryStore.clear()
        recurringCostStore.clear()
        recurringIncomeStore.clear()
        calls.clear()
        listStatus = 200
        loadMoreStatus = 200
        walletsStatus = 200
        categoriesStatus = 200
        recurringCostsStatus = 200
        recurringIncomesStatus = 200
        createStatus = 201
        createRefusal = null
        walletCreateStatus = 201
        categoryCreateStatus = 201
        updateStatus = 200
        deleteStatus = 200
        undoStatus = 201
        exportStatus = 200
        createWarning = false
        updateWarning = false
        deleteWarning = false
        location = FakeLocation()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = route(request)
        }
    }

    @After
    fun tearDown() {
        // Stop the ViewModel's DataVersion collector before the server goes
        // down: a leftover collector would wake on later tests' version bumps
        // and refetch against a dead server (cross-test contamination).
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        server.shutdown()
    }

    private fun createViewModel(
        searchDebounceMillis: Long = 0,
        seed: LedgerJump? = null,
        undo: UndoSink = UndoSink.None,
    ) {
        val client = ApiClient(server.url("/api/").toString(), dataVersion) { null }
        val transactions = ApiTransactionRepository(client.create(TransactionApi::class.java))
        transactionsRepository = transactions
        val wallets = ApiWalletRepository(client.create(WalletApi::class.java))
        walletsRepository = wallets
        val categories = ApiCategoryRepository(client.create(CategoryApi::class.java))
        val recurringCosts = ApiRecurringCostRepository(client.create(RecurringCostApi::class.java))
        val recurringIncomes = ApiRecurringIncomeRepository(client.create(RecurringIncomeApi::class.java))
        recurringCostsRepository = recurringCosts
        recurringIncomesRepository = recurringIncomes
        viewModel = TransactionsViewModel(
            dataVersion = dataVersion,
            transactions = transactions,
            wallets = wallets,
            categories = categories,
            recurringCosts = recurringCosts,
            recurringIncomes = recurringIncomes,
            // No /draft-transactions route here: the Drafts fetch fails and
            // the block stays empty, which the ledger never notices
            // (DraftTransactionsViewModelTest covers the Drafts).
            drafts = ApiDraftTransactionRepository(client.create(DraftTransactionApi::class.java)),
            searchDebounceMillis = searchDebounceMillis,
            location = location,
            seed = seed,
            undoSink = undo,
        )
    }

    private fun route(request: RecordedRequest): MockResponse {
        val method = request.method ?: "GET"
        val path = request.requestUrl?.encodedPath ?: request.path.orEmpty()
        val url = request.requestUrl
        val query = url?.queryParameterNames.orEmpty()
            .associateWith { name -> url!!.queryParameter(name) ?: "" }
        val body = request.body.readUtf8()
        calls.add(RecordedCall(method, path, query, body))

        return when {
            method == "GET" && path == "/api/wallets" -> when {
                walletsStatus != 200 -> jsonResponse(walletsStatus, """{"detail":"boom"}""")
                else -> jsonResponse(200, json.encodeToString(walletStore))
            }

            method == "GET" && path == "/api/categories" -> when {
                categoriesStatus != 200 -> jsonResponse(categoriesStatus, """{"detail":"boom"}""")
                else -> jsonResponse(200, json.encodeToString(categoryStore))
            }

            method == "GET" && path == "/api/recurring-costs" -> when {
                recurringCostsStatus != 200 -> jsonResponse(recurringCostsStatus, """{"detail":"boom"}""")
                else -> jsonResponse(200, json.encodeToString(recurringCostStore))
            }

            method == "GET" && path == "/api/recurring-incomes" -> when {
                recurringIncomesStatus != 200 -> jsonResponse(recurringIncomesStatus, """{"detail":"boom"}""")
                else -> jsonResponse(200, json.encodeToString(recurringIncomeStore))
            }

            method == "GET" && path == "/api/transactions/export" -> exportResponse()

            method == "GET" && path == "/api/transactions" -> listPage(query)

            method == "POST" && path == "/api/wallets" -> createWallet(body)

            method == "POST" && path == "/api/categories" -> createCategory(body)

            method == "POST" && path == "/api/transactions" -> createTransaction(body)

            method == "PATCH" && path.matches(Regex("/api/transactions/\\d+")) -> updateTransaction(path, body)

            method == "DELETE" && path.matches(Regex("/api/transactions/\\d+")) -> deleteTransaction(path)

            method == "POST" && path == "/api/transactions/undo" -> undoTransaction(body)

            else -> MockResponse().setResponseCode(404)
        }
    }

    /** The fake ledger listing, mirroring the backend's contract: filters
     * compose, rows come back newest-first ((date, id) descending), and the
     * opaque `cursor-N` token names the page boundary the fake slices from. */
    private fun listPage(query: Map<String, String>): MockResponse {
        val isMorePage = query.containsKey("cursor")
        val status = if (isMorePage) loadMoreStatus else listStatus
        if (status != 200) return jsonResponse(status, """{"detail":"boom"}""")

        val limit = (query["limit"] ?: "50").toInt()
        var filtered: List<TransactionDto> = transactionStore
        query["wallet_id"]?.let { id ->
            val walletId = id.toInt()
            filtered = filtered.filter {
                it.wallet_id == walletId ||
                    it.source_wallet_id == walletId ||
                    it.destination_wallet_id == walletId
            }
        }
        query["category_id"]?.let { id -> filtered = filtered.filter { it.category_id == id.toInt() } }
        // Web issue #136: the wire names a type by the backend's enum value,
        // and Uncategorized is the Expenses and Incomes with no Category —
        // never a Transfer or an Opening Balance, whatever `type` says.
        query["type"]?.let { type ->
            val wire = mapOf(
                "expense" to TransactionType.EXPENSE,
                "income" to TransactionType.INCOME,
                "transfer" to TransactionType.TRANSFER,
                "opening_balance" to TransactionType.OPENING_BALANCE,
            )
            val wanted = wire[type] ?: return jsonResponse(422, """{"detail":"bad type"}""")
            filtered = filtered.filter { it.type == wanted }
        }
        when (query["uncategorized"]) {
            null, "false" -> Unit
            "true" -> filtered = filtered.filter {
                it.category_id == null &&
                    (it.type == TransactionType.EXPENSE || it.type == TransactionType.INCOME)
            }
            else -> return jsonResponse(422, """{"detail":"bad uncategorized"}""")
        }
        query["from_date"]?.let { bound -> filtered = filtered.filter { it.date >= bound } }
        query["to_date"]?.let { bound -> filtered = filtered.filter { it.date <= bound } }
        query["recurring_cost_id"]?.let { id ->
            filtered = filtered.filter { it.recurring_cost_id == id.toInt() }
        }
        query["recurring_income_id"]?.let { id ->
            filtered = filtered.filter { it.recurring_income_id == id.toInt() }
        }
        query["q"]?.let { needle ->
            filtered = filtered.filter { it.description?.contains(needle, ignoreCase = true) == true }
        }
        val sorted = filtered.sortedWith(
            compareByDescending<TransactionDto> { it.date }.thenByDescending { it.id },
        )
        val start = query["cursor"]?.removePrefix("cursor-")?.toIntOrNull() ?: 0
        val page = sorted.drop(start).take(limit)
        val nextStart = start + page.size
        val nextCursor = if (nextStart < sorted.size) "cursor-$nextStart" else null
        return jsonResponse(200, json.encodeToString(TransactionPageDto(page, nextCursor)))
    }

    /** The fake inline Wallet create (ADR-0014): real at once — the Wallet
     * lands in the store the ledger and the fake validation read from. */
    private fun createWallet(body: String): MockResponse {
        if (walletCreateStatus != 201) return jsonResponse(walletCreateStatus, """{"detail":"boom"}""")
        val create = json.decodeFromString<WalletCreateRequest>(body)
        if (create.name.isBlank()) return jsonResponse(422, """{"detail":"Name is required"}""")
        if (walletStore.any { it.name.equals(create.name, ignoreCase = true) }) {
            return jsonResponse(409, """{"detail":"A Wallet with this name already exists"}""")
        }
        val id = (walletStore.maxOfOrNull { it.id } ?: 0) + 1
        val created = wallet(id, create.name, create.type, create.opening_balance)
        walletStore.add(created)
        return jsonResponse(201, json.encodeToString(created))
    }

    /** The fake inline Category create (ADR-0014): real at once — the
     * Category lands in the store the ledger and the fake validation read
     * from; a blank icon stores as null, like the backend. */
    private fun createCategory(body: String): MockResponse {
        if (categoryCreateStatus != 201) {
            return jsonResponse(categoryCreateStatus, """{"detail":"boom"}""")
        }
        val create = json.decodeFromString<CategoryCreateRequest>(body)
        if (create.name.isBlank()) return jsonResponse(422, """{"detail":"Name is required"}""")
        if (categoryStore.any {
                it.type == create.type && it.name.equals(create.name, ignoreCase = true)
            }
        ) {
            return jsonResponse(409, """{"detail":"A Category with this name already exists"}""")
        }
        val id = (categoryStore.maxOfOrNull { it.id } ?: 0) + 1
        val created = CategoryDto(
            id = id,
            name = create.name,
            type = create.type,
            icon = create.icon.ifBlank { null },
            color = create.color,
            created_at = "2026-08-01T10:00:00Z",
        )
        categoryStore.add(created)
        return jsonResponse(201, json.encodeToString(created))
    }

    /** The fake create, mirroring the backend's type rules just far enough
     * for the seam: the form itself gates the rest client-side. A linked
     * Expense receives the link's stored pin — the Occurrence the link pays
     * at link time (web issue #57): the fake names the cost's oldest Unpaid
     * Occurrence, exactly what its list view advertises. */
    private fun createTransaction(body: String): MockResponse {
        if (createStatus != 201) return jsonResponse(createStatus, """{"detail":"boom"}""")
        createRefusal?.let { return jsonResponse(422, it) }
        val create = json.decodeFromString<TransactionCreateRequest>(body)
        createRuleError(create)?.let { error ->
            return jsonResponse(422, """{"detail":"$error"}""")
        }
        if (create.recurring_cost_id != null && create.type == TransactionType.INCOME) {
            return jsonResponse(422, """{"detail":"Only Expenses can be linked to a Recurring Cost"}""")
        }
        if (create.recurring_income_id != null && create.type == TransactionType.EXPENSE) {
            return jsonResponse(422, """{"detail":"Only Incomes can be linked to a Recurring Income"}""")
        }
        val id = (transactionStore.maxOfOrNull { it.id } ?: 0) + 1
        val pin = create.recurring_cost_id?.let { costId ->
            recurringCostStore.find { it.id == costId }?.next_unpaid_occurrence_date
        } ?: create.recurring_income_id?.let { incomeId ->
            recurringIncomeStore.find { it.id == incomeId }?.next_unpaid_occurrence_date
        }
        val created = TransactionDto(
            id = id,
            type = create.type,
            amount = create.amount,
            date = create.date,
            wallet_id = create.wallet_id,
            source_wallet_id = create.source_wallet_id,
            destination_wallet_id = create.destination_wallet_id,
            category_id = create.category_id,
            recurring_cost_id = create.recurring_cost_id,
            recurring_income_id = create.recurring_income_id,
            occurrence_date = pin,
            description = create.description,
            latitude = create.latitude,
            longitude = create.longitude,
            place_name = create.place_name,
            place_id = create.place_id,
            warning = createWarning,
            created_at = "2026-08-01T10:00:00Z",
        )
        transactionStore.add(created)
        return jsonResponse(201, json.encodeToString(created))
    }

    private fun createRuleError(create: TransactionCreateRequest): String? {
        if (create.type == TransactionType.OPENING_BALANCE) {
            return "Type must be expense, income, or transfer"
        }
        if (create.type == TransactionType.TRANSFER) {
            if (create.wallet_id != null || create.category_id != null) {
                return "Transfers use source and destination Wallets and never carry a Category"
            }
            val source = create.source_wallet_id
            val destination = create.destination_wallet_id
            if (source == null || destination == null) {
                return "Transfers need source and destination Wallets"
            }
            if (source == destination) {
                return "Source and Destination must be different Wallets"
            }
            if (walletStore.find { it.id == source }?.frozen == true ||
                walletStore.find { it.id == destination }?.frozen == true
            ) {
                return "Frozen Wallets are read-only"
            }
            // ADR-0027 (web issue #99): a Transfer may carry a recurring
            // link only when its legs are exactly one own Wallet and one
            // Contact Wallet — destination Contact for a Recurring Cost,
            // source Contact for a Recurring Income — mirroring the
            // backend's pair-and-direction rule (the two checks are
            // mutually exclusive, so both keys set always trip one).
            val sourceWallet = walletStore.find { it.id == source }
            val destinationWallet = walletStore.find { it.id == destination }
            if (create.recurring_cost_id != null) {
                if (destinationWallet?.type != WalletType.CONTACT) {
                    return "A Transfer may carry a Recurring Cost link only when its destination is a Contact Wallet"
                }
                if (sourceWallet?.type == WalletType.CONTACT) {
                    return "Transfers between two Contact Wallets never carry a recurring link"
                }
            }
            if (create.recurring_income_id != null) {
                if (sourceWallet?.type != WalletType.CONTACT) {
                    return "A Transfer may carry a Recurring Income link only when its source is a Contact Wallet"
                }
                if (destinationWallet?.type == WalletType.CONTACT) {
                    return "Transfers between two Contact Wallets never carry a recurring link"
                }
            }
            return null
        }
        val walletId = create.wallet_id ?: return "wallet_id is required for Expense and Income"
        if (create.source_wallet_id != null || create.destination_wallet_id != null) {
            return "source and destination Wallets are only for Transfers"
        }
        val wallet = walletStore.find { it.id == walletId } ?: return "Wallet not found"
        if (wallet.frozen) return "Frozen Wallets are read-only"
        if (wallet.type == WalletType.CONTACT && create.type != TransactionType.EXPENSE) {
            return "Incomes can't be recorded on Contact Wallets"
        }
        create.category_id?.let { categoryId ->
            val category = categoryStore.find { it.id == categoryId } ?: return "Category not found"
            val expected = if (create.type == TransactionType.EXPENSE) {
                CategoryType.EXPENSE
            } else {
                CategoryType.INCOME
            }
            if (category.type != expected) {
                return "A Category attaches only to Transactions of its Type"
            }
        }
        return null
    }

    /** The fake update, mirroring the PATCH contract: the right body shape per
     * type, frozen/Opening Balance rejected, and the warning flag echoed. */
    private fun updateTransaction(path: String, body: String): MockResponse {
        if (updateStatus != 200) return jsonResponse(updateStatus, """{"detail":"boom"}""")
        val id = path.removePrefix("/api/transactions/").toInt()
        val index = transactionStore.indexOfFirst { it.id == id }
        if (index < 0) return jsonResponse(403, """{"detail":"Transaction not found"}""")
        val current = transactionStore[index]
        if (current.type == TransactionType.OPENING_BALANCE) {
            return jsonResponse(422, """{"detail":"Opening Balance Transactions are read-only"}""")
        }
        if (isFrozen(current)) return jsonResponse(422, """{"detail":"Frozen Wallets are read-only"}""")

        val updated = if (current.type == TransactionType.TRANSFER) {
            val bodyObject = json.parseToJsonElement(body).jsonObject
            val sourceWallet = walletStore.find { it.id == current.source_wallet_id }
            val destinationWallet = walletStore.find { it.id == current.destination_wallet_id }
            if (bodyObject.containsKey("recurring_cost_id")) {
                // ADR-0027 transfer link PATCH (web issue #99): a value
                // links only while the pair qualifies — destination a
                // Contact Wallet, source not; like the backend, a link-set
                // on a pair that does not qualify is rejected, never
                // silently severed. Null unlinks (freeing the pin).
                val update = json.decodeFromString<TransactionTransferCostLinkUpdateRequest>(body)
                if (update.recurring_cost_id != null &&
                    (destinationWallet?.type != WalletType.CONTACT ||
                        sourceWallet?.type == WalletType.CONTACT)
                ) {
                    return jsonResponse(
                        422,
                        """{"detail":"A Transfer may carry a Recurring Cost link only when its destination is a Contact Wallet"}""",
                    )
                }
                val pin = update.recurring_cost_id?.let { costId ->
                    recurringCostStore.find { it.id == costId }?.next_unpaid_occurrence_date
                }
                current.copy(
                    amount = update.amount,
                    date = update.date,
                    recurring_cost_id = update.recurring_cost_id,
                    occurrence_date = pin,
                    description = update.description,
                    latitude = update.latitude,
                    longitude = update.longitude,
                    place_name = update.place_name,
                    place_id = update.place_id,
                    warning = updateWarning,
                )
            } else if (bodyObject.containsKey("recurring_income_id")) {
                // ADR-0027 mirror: a value links only while the pair
                // qualifies — source a Contact Wallet, destination not.
                val update = json.decodeFromString<TransactionTransferIncomeLinkUpdateRequest>(body)
                if (update.recurring_income_id != null &&
                    (sourceWallet?.type != WalletType.CONTACT ||
                        destinationWallet?.type == WalletType.CONTACT)
                ) {
                    return jsonResponse(
                        422,
                        """{"detail":"A Transfer may carry a Recurring Income link only when its source is a Contact Wallet"}""",
                    )
                }
                val pin = update.recurring_income_id?.let { incomeId ->
                    recurringIncomeStore.find { it.id == incomeId }?.next_unpaid_occurrence_date
                }
                current.copy(
                    amount = update.amount,
                    date = update.date,
                    recurring_income_id = update.recurring_income_id,
                    occurrence_date = pin,
                    description = update.description,
                    latitude = update.latitude,
                    longitude = update.longitude,
                    place_name = update.place_name,
                    place_id = update.place_id,
                    warning = updateWarning,
                )
            } else {
                val update = json.decodeFromString<TransactionTransferUpdateRequest>(body)
                current.copy(
                    amount = update.amount,
                    date = update.date,
                    description = update.description,
                    latitude = update.latitude,
                    longitude = update.longitude,
                    place_name = update.place_name,
                    place_id = update.place_id,
                    warning = updateWarning,
                )
            }
        } else {
            // The Expense link PATCH carries the recurring_cost_id key — a
            // value links (paying the cost's oldest Unpaid Occurrence, the
            // pin the list advertises), null unlinks, freeing the pin; the
            // Income link PATCH carries the recurring_income_id key under
            // the same contract; without the key the stored link is
            // untouched. Expense PATCHes never carry the income key and
            // Income PATCHes never the cost key, like the backend's
            // contract (a mismatched key is rejected).
            val bodyObject = json.parseToJsonElement(body).jsonObject
            if (bodyObject.containsKey("recurring_income_id") &&
                current.type != TransactionType.INCOME
            ) {
                return jsonResponse(422, """{"detail":"Only Incomes can be linked to a Recurring Income"}""")
            }
            if (bodyObject.containsKey("recurring_cost_id") &&
                current.type != TransactionType.EXPENSE
            ) {
                return jsonResponse(422, """{"detail":"Only Expenses can be linked to a Recurring Cost"}""")
            }
            if (current.type == TransactionType.EXPENSE && bodyObject.containsKey("recurring_cost_id")) {
                val update = json.decodeFromString<TransactionExpenseLinkUpdateRequest>(body)
                val pin = update.recurring_cost_id?.let { costId ->
                    recurringCostStore.find { it.id == costId }?.next_unpaid_occurrence_date
                }
                current.copy(
                    amount = update.amount,
                    date = update.date,
                    category_id = update.category_id,
                    recurring_cost_id = update.recurring_cost_id,
                    occurrence_date = pin,
                    description = update.description,
                    latitude = update.latitude,
                    longitude = update.longitude,
                    place_name = update.place_name,
                    place_id = update.place_id,
                    warning = updateWarning,
                )
            } else if (current.type == TransactionType.INCOME && bodyObject.containsKey("recurring_income_id")) {
                val update = json.decodeFromString<TransactionIncomeLinkUpdateRequest>(body)
                val pin = update.recurring_income_id?.let { incomeId ->
                    recurringIncomeStore.find { it.id == incomeId }?.next_unpaid_occurrence_date
                }
                current.copy(
                    amount = update.amount,
                    date = update.date,
                    category_id = update.category_id,
                    recurring_income_id = update.recurring_income_id,
                    occurrence_date = pin,
                    description = update.description,
                    latitude = update.latitude,
                    longitude = update.longitude,
                    place_name = update.place_name,
                    place_id = update.place_id,
                    warning = updateWarning,
                )
            } else {
                val update = json.decodeFromString<TransactionExpenseIncomeUpdateRequest>(body)
                current.copy(
                    amount = update.amount,
                    date = update.date,
                    category_id = update.category_id,
                    description = update.description,
                    latitude = update.latitude,
                    longitude = update.longitude,
                    place_name = update.place_name,
                    place_id = update.place_id,
                    warning = updateWarning,
                )
            }
        }
        transactionStore[index] = updated
        return jsonResponse(200, json.encodeToString(updated))
    }

    private fun deleteTransaction(path: String): MockResponse {
        if (deleteStatus != 200) return jsonResponse(deleteStatus, """{"detail":"boom"}""")
        val id = path.removePrefix("/api/transactions/").toInt()
        val index = transactionStore.indexOfFirst { it.id == id }
        if (index < 0) return jsonResponse(403, """{"detail":"Transaction not found"}""")
        val current = transactionStore[index]
        if (current.type == TransactionType.OPENING_BALANCE) {
            return jsonResponse(422, """{"detail":"Opening Balance Transactions are read-only"}""")
        }
        if (isFrozen(current)) return jsonResponse(422, """{"detail":"Frozen Wallets are read-only"}""")
        transactionStore.removeAt(index)
        return jsonResponse(200, """{"warning":$deleteWarning}""")
    }

    /** The fake undo (web ADR-0031): the row comes back under its original
     * id, date and pin; a rule error answers the backend's pin-taken 422
     * with its exact detail and re-inserts nothing. */
    private fun undoTransaction(body: String): MockResponse {
        if (undoStatus != 201) {
            return jsonResponse(undoStatus, """{"detail":"$PIN_TAKEN"}""")
        }
        val undo = json.decodeFromString<TransactionUndoRequest>(body)
        val restored = TransactionDto(
            id = undo.id,
            type = undo.type,
            amount = undo.amount,
            date = undo.date,
            wallet_id = undo.wallet_id,
            source_wallet_id = undo.source_wallet_id,
            destination_wallet_id = undo.destination_wallet_id,
            category_id = undo.category_id,
            recurring_cost_id = undo.recurring_cost_id,
            recurring_income_id = undo.recurring_income_id,
            occurrence_date = undo.occurrence_date,
            description = undo.description,
            latitude = undo.latitude,
            longitude = undo.longitude,
            place_name = undo.place_name,
            place_id = undo.place_id,
            created_at = "2026-08-01T10:00:00Z",
        )
        transactionStore.add(restored)
        return jsonResponse(201, json.encodeToString(restored))
    }

    private fun isFrozen(transaction: TransactionDto): Boolean =
        if (transaction.type == TransactionType.TRANSFER) {
            val source = walletStore.find { it.id == transaction.source_wallet_id }
            val destination = walletStore.find { it.id == transaction.destination_wallet_id }
            source?.frozen == true || destination?.frozen == true
        } else {
            walletStore.find { it.id == transaction.wallet_id }?.frozen == true
        }

    /** The fake export (US 7.3, ticket #28): the file the backend produces
     * for the ledger under the current filters — a canned workbook
     * recorded from the import template's exporter (its cells are pinned
     * in ExportFileTest) — with the server's dated Content-Disposition
     * filename. The export's content contract — no Opening Balance rows,
     * no recurring links, Places flattened to coordinates — is applied
     * server-side (CONTEXT.md, verified end to end in the web repo's
     * backend suite); the seam test pins the client's half of it: the
     * request carries exactly the ledger's filters, and the mapping hands
     * the file through byte-for-byte under the server's name. */
    private fun exportResponse(): MockResponse {
        if (exportStatus != 200) return jsonResponse(exportStatus, """{"detail":"boom"}""")
        return MockResponse()
            .setResponseCode(200)
            .setHeader("Content-Type", EXPORT_CONTENT_TYPE)
            .setHeader("Content-Disposition", "attachment; filename=\"budjetame-2026-08-23.xlsx\"")
            .setBody(Buffer().write(exportFixture()))
    }

    /** The recorded export fixture (src/test/resources/export/ledger-export.xlsx). */
    private fun exportFixture(): ByteArray =
        checkNotNull(
            TransactionsViewModelTest::class.java.getResourceAsStream("/export/ledger-export.xlsx"),
        ) { "missing test resource export/ledger-export.xlsx" }.use { it.readBytes() }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse()
            .setResponseCode(code)
            .setHeader("Content-Type", "application/json")
            .setBody(body)

    private fun seedTransactions(vararg transactions: TransactionDto) {
        transactionStore.addAll(transactions)
    }

    private fun seedWallets(vararg wallets: WalletDto) {
        walletStore.addAll(wallets)
    }

    private fun seedCategories(vararg categories: CategoryDto) {
        categoryStore.addAll(categories)
    }

    private fun seedRecurringCosts(vararg costs: RecurringCostDto) {
        recurringCostStore.addAll(costs)
    }

    private fun seedRecurringIncomes(vararg incomes: RecurringIncomeDto) {
        recurringIncomeStore.addAll(incomes)
    }

    // --- Ledger jump (ADR-0004, ticket #44; the Recurring kinds are web
    // ADR-0026 / ticket #46) ---

    /** The ledger listing GETs so far — each reload is exactly one. */
    private fun ledgerFetchCount(): Int =
        calls.count { it.method == "GET" && it.path == "/api/transactions" }

    /** Wait until [count] ledger GETs have happened (the fetches run on
     * OkHttp's own threads, outside the test dispatcher). */
    private fun awaitLedgerFetches(count: Int) {
        runBlocking {
            withTimeout(5_000) {
                while (ledgerFetchCount() < count) delay(10)
            }
        }
    }

    @Test
    fun `a seed wallet jump loads the first page already filtered in one fetch`() {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "0.00"),
            wallet(5, "Marco", WalletType.CONTACT, "0.00"),
        )
        transactionStore += transaction(1, TransactionType.EXPENSE, "1.00", "2026-08-01", walletId = 1)
        transactionStore += transaction(2, TransactionType.EXPENSE, "2.00", "2026-08-02", walletId = 5)

        createViewModel(seed = LedgerJump.Wallet(5))
        awaitLedgerFetches(1)
        runBlocking { withTimeout(5_000) { viewModel.uiState.first { !it.loading } } }

        // One fetch, already filtered: the first-ever visit via a jump never
        // flashes the unfiltered ledger and never fetches twice.
        assertEquals(1, ledgerFetchCount())
        val ledger = calls.filter { it.method == "GET" && it.path == "/api/transactions" }.single()
        assertEquals("5", ledger.query["wallet_id"])
        assertNull(ledger.query["category_id"])
        assertNull(ledger.query["q"])
        assertEquals(listOf(2), viewModel.uiState.value.transactions.map { it.id })
        assertEquals(5, viewModel.uiState.value.filterWalletId)
        assertFalse(viewModel.uiState.value.filtersOpen)
    }

    @Test
    fun `applying the jump the state already carries never refetches`() {
        seedCategories(category(3, "Food", CategoryType.EXPENSE))

        createViewModel(seed = LedgerJump.Category(3))
        awaitLedgerFetches(1)
        runBlocking { withTimeout(5_000) { viewModel.uiState.first { !it.loading } } }
        assertEquals(1, ledgerFetchCount())

        // The screen still applies-and-consumes once on a seeded visit: the
        // state already matches, so the call is a no-op — no second fetch.
        viewModel.applyLedgerJump(LedgerJump.Category(3))
        assertEquals(1, ledgerFetchCount())
        assertEquals(CategoryFilter.One(3), viewModel.uiState.value.filterCategory)
        assertTrue(viewModel.uiState.value.search.isEmpty())
    }

    @Test
    fun `an applied jump replaces every filter clears the search and closes the panel in one refetch`() {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "0.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedCategories(category(3, "Food", CategoryType.EXPENSE))
        transactionStore += transaction(1, TransactionType.EXPENSE, "1.00", "2026-08-01", walletId = 1)
        transactionStore += transaction(2, TransactionType.EXPENSE, "2.00", "2026-08-02", walletId = 1, categoryId = 3)

        createViewModel()
        awaitLedgerFetches(1)
        viewModel.onFilterWalletChange(1)
        awaitLedgerFetches(2)
        viewModel.onSearchChange("food")
        awaitLedgerFetches(3)
        viewModel.toggleFilters()
        viewModel.onFilterFromDateChange("2026-08-01")
        awaitLedgerFetches(4)

        viewModel.applyLedgerJump(LedgerJump.Category(3))
        awaitLedgerFetches(5)
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.transactions.map { t -> t.id } == listOf(2) }
            }
        }

        val state = viewModel.uiState.value
        assertNull(state.filterWalletId)
        assertEquals(CategoryFilter.One(3), state.filterCategory)
        assertNull(state.filterFromDate)
        assertNull(state.filterToDate)
        assertNull(state.filterRecurring)
        assertTrue(state.search.isEmpty())
        assertTrue(state.searchNeedle.isEmpty())
        assertFalse(state.filtersOpen)
        val ledger = calls.filter { it.method == "GET" && it.path == "/api/transactions" }.last()
        assertEquals("3", ledger.query["category_id"])
        assertNull(ledger.query["wallet_id"])
        assertNull(ledger.query["q"])
        assertEquals(listOf(2), state.transactions.map { it.id })
    }

    @Test
    fun `a seed recurring-cost jump loads the first page already filtered in one fetch`() {
        seedRecurringCosts(recurringCost(3, "Rent"))
        transactionStore += transaction(1, TransactionType.EXPENSE, "1.00", "2026-08-01", walletId = 1, recurringCostId = 3)
        transactionStore += transaction(2, TransactionType.EXPENSE, "2.00", "2026-08-02", walletId = 1)

        createViewModel(seed = LedgerJump.RecurringCost(3))
        awaitLedgerFetches(1)
        runBlocking { withTimeout(5_000) { viewModel.uiState.first { !it.loading } } }

        // One fetch, already filtered: the first-ever visit via a jump never
        // flashes the unfiltered ledger and never fetches twice.
        assertEquals(1, ledgerFetchCount())
        val ledger = calls.filter { it.method == "GET" && it.path == "/api/transactions" }.single()
        assertEquals("3", ledger.query["recurring_cost_id"])
        assertNull(ledger.query["wallet_id"])
        assertNull(ledger.query["recurring_income_id"])
        assertEquals(listOf(1), viewModel.uiState.value.transactions.map { it.id })
        assertEquals(
            RecurringFilter(RecurringFilterKind.COST, 3),
            viewModel.uiState.value.filterRecurring,
        )
        assertFalse(viewModel.uiState.value.filtersOpen)
    }

    @Test
    fun `applying a recurring jump the state already carries never refetches`() {
        seedRecurringIncomes(recurringIncome(5, "Salary"))
        transactionStore += transaction(1, TransactionType.INCOME, "1.00", "2026-08-01", walletId = 1, recurringIncomeId = 5)

        createViewModel(seed = LedgerJump.RecurringIncome(5))
        awaitLedgerFetches(1)
        runBlocking { withTimeout(5_000) { viewModel.uiState.first { !it.loading } } }
        assertEquals(1, ledgerFetchCount())

        // The screen still applies-and-consumes once on a seeded visit: the
        // state already matches, so the call is a no-op — no second fetch.
        viewModel.applyLedgerJump(LedgerJump.RecurringIncome(5))
        assertEquals(1, ledgerFetchCount())
        assertEquals(
            RecurringFilter(RecurringFilterKind.INCOME, 5),
            viewModel.uiState.value.filterRecurring,
        )
        assertTrue(viewModel.uiState.value.search.isEmpty())
    }

    @Test
    fun `an applied recurring jump replaces every filter including a manual recurring pick in one refetch`() {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedRecurringCosts(recurringCost(3, "Rent"))
        seedRecurringIncomes(recurringIncome(5, "Salary"))
        transactionStore += transaction(1, TransactionType.EXPENSE, "1.00", "2026-08-01", walletId = 1, recurringCostId = 3)
        transactionStore += transaction(2, TransactionType.INCOME, "2.00", "2026-08-02", walletId = 1, recurringIncomeId = 5)

        createViewModel()
        awaitLedgerFetches(1)
        viewModel.onFilterWalletChange(1)
        awaitLedgerFetches(2)
        viewModel.onFilterRecurringChange(RecurringFilter(RecurringFilterKind.INCOME, 5))
        awaitLedgerFetches(3)

        viewModel.applyLedgerJump(LedgerJump.RecurringCost(3))
        awaitLedgerFetches(4)
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.transactions.map { t -> t.id } == listOf(1) }
            }
        }

        val state = viewModel.uiState.value
        assertNull(state.filterWalletId)
        assertEquals(CategoryFilter.All, state.filterCategory)
        assertNull(state.filterFromDate)
        assertNull(state.filterToDate)
        assertEquals(
            RecurringFilter(RecurringFilterKind.COST, 3),
            state.filterRecurring,
        )
        assertTrue(state.search.isEmpty())
        assertFalse(state.filtersOpen)
        val ledger = calls.filter { it.method == "GET" && it.path == "/api/transactions" }.last()
        assertEquals("3", ledger.query["recurring_cost_id"])
        assertNull(ledger.query["wallet_id"])
        assertNull(ledger.query["recurring_income_id"])
        assertEquals(listOf(1), state.transactions.map { it.id })
    }

    // --- The dashboard pie's jump (ticket #74, web issue #137): the one
    // jump that carries dates, and for the Uncategorized row a type ---

    private val december = LedgerDateRange(from = "2026-12-01", to = "2026-12-31")

    @Test
    fun `a seed pie jump loads the Category and the month in one fetch`() {
        seedCategories(category(3, "Food", CategoryType.EXPENSE))
        transactionStore += transaction(1, TransactionType.EXPENSE, "1.00", "2026-11-30", walletId = 1, categoryId = 3)
        transactionStore += transaction(2, TransactionType.EXPENSE, "2.00", "2026-12-01", walletId = 1, categoryId = 3)
        transactionStore += transaction(3, TransactionType.EXPENSE, "3.00", "2026-12-31", walletId = 1, categoryId = 3)
        transactionStore += transaction(4, TransactionType.EXPENSE, "4.00", "2027-01-01", walletId = 1, categoryId = 3)
        transactionStore += transaction(5, TransactionType.EXPENSE, "5.00", "2026-12-15", walletId = 1)

        createViewModel(seed = LedgerJump.Category(3, december))
        awaitLedgerFetches(1)
        runBlocking { withTimeout(5_000) { viewModel.uiState.first { !it.loading } } }

        // The very first fetch already carries the Category and the month:
        // the month's first and last day are both inside it.
        assertEquals(1, ledgerFetchCount())
        val ledger = calls.filter { it.method == "GET" && it.path == "/api/transactions" }.single()
        assertEquals("3", ledger.query["category_id"])
        assertEquals("2026-12-01", ledger.query["from_date"])
        assertEquals("2026-12-31", ledger.query["to_date"])
        assertNull(ledger.query["type"])
        assertNull(ledger.query["uncategorized"])
        val state = viewModel.uiState.value
        assertEquals(setOf(2, 3), state.transactions.map { it.id }.toSet())
        // The Category chip and the one date-range chip, each clearable.
        assertEquals(
            listOf(
                FilterChipSpec(FilterChipKey.CATEGORY, UiText.Raw("Food")),
                FilterChipSpec(FilterChipKey.DATES, UiText.Raw("2026-12-01 – 2026-12-31")),
            ),
            activeFilterChips(state),
        )

        // The screen's apply-and-consume on a seeded visit is a no-op.
        viewModel.applyLedgerJump(LedgerJump.Category(3, december))
        assertEquals(1, ledgerFetchCount())
    }

    @Test
    fun `a seed Uncategorized pie jump loads Uncategorized the side's type and the month in one fetch`() {
        seedCategories(category(3, "Food", CategoryType.EXPENSE))
        transactionStore += transaction(1, TransactionType.EXPENSE, "1.00", "2026-12-10", walletId = 1)
        transactionStore += transaction(2, TransactionType.INCOME, "2.00", "2026-12-11", walletId = 1)
        transactionStore += transaction(3, TransactionType.EXPENSE, "3.00", "2026-12-12", walletId = 1, categoryId = 3)
        transactionStore += transaction(4, TransactionType.INCOME, "4.00", "2026-11-30", walletId = 1)

        createViewModel(seed = LedgerJump.Uncategorized(CategoryType.INCOME, december))
        awaitLedgerFetches(1)
        runBlocking { withTimeout(5_000) { viewModel.uiState.first { !it.loading } } }

        assertEquals(1, ledgerFetchCount())
        val ledger = calls.filter { it.method == "GET" && it.path == "/api/transactions" }.single()
        assertEquals("true", ledger.query["uncategorized"])
        assertEquals("income", ledger.query["type"])
        assertEquals("2026-12-01", ledger.query["from_date"])
        assertEquals("2026-12-31", ledger.query["to_date"])
        assertNull(ledger.query["category_id"])
        val state = viewModel.uiState.value
        assertEquals(listOf(2), state.transactions.map { it.id })
        assertEquals(
            listOf(FilterChipKey.TYPE, FilterChipKey.CATEGORY, FilterChipKey.DATES),
            activeFilterChips(state).map { it.key },
        )

        viewModel.applyLedgerJump(LedgerJump.Uncategorized(CategoryType.INCOME, december))
        assertEquals(1, ledgerFetchCount())

        // Each chip clears its own filter and nothing else.
        viewModel.onFilterTypeChange(null)
        awaitLedgerFetches(2)
        assertEquals(CategoryFilter.Uncategorized, viewModel.uiState.value.filterCategory)
        assertEquals("2026-12-01", viewModel.uiState.value.filterFromDate)
        viewModel.clearFilterDates()
        awaitLedgerFetches(3)
        assertEquals(CategoryFilter.Uncategorized, viewModel.uiState.value.filterCategory)
        viewModel.onFilterCategoryChange(null)
        awaitLedgerFetches(4)
        assertFalse(viewModel.uiState.value.filtersActive)
    }

    @Test
    fun `an applied pie jump replaces the filters the type and the search and closes the panel in one refetch`() {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedCategories(category(3, "Food", CategoryType.EXPENSE))
        transactionStore += transaction(1, TransactionType.EXPENSE, "1.00", "2026-12-05", walletId = 1, categoryId = 3)
        transactionStore += transaction(2, TransactionType.EXPENSE, "2.00", "2026-10-05", walletId = 1, categoryId = 3)

        createViewModel()
        awaitLedgerFetches(1)
        viewModel.onFilterWalletChange(1)
        awaitLedgerFetches(2)
        viewModel.onFilterTypeChange(TransactionType.TRANSFER)
        awaitLedgerFetches(3)
        viewModel.onFilterFromDateChange("2026-01-01")
        awaitLedgerFetches(4)
        viewModel.onSearchChange("rent")
        awaitLedgerFetches(5)
        viewModel.toggleFilters()

        viewModel.applyLedgerJump(LedgerJump.Category(3, december))
        awaitLedgerFetches(6)
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.transactions.map { t -> t.id } == listOf(1) }
            }
        }

        assertEquals(6, ledgerFetchCount())
        val state = viewModel.uiState.value
        assertNull(state.filterWalletId)
        assertNull(state.filterType)
        assertEquals(CategoryFilter.One(3), state.filterCategory)
        assertEquals("2026-12-01", state.filterFromDate)
        assertEquals("2026-12-31", state.filterToDate)
        assertTrue(state.search.isEmpty())
        assertTrue(state.searchNeedle.isEmpty())
        assertFalse(state.filtersOpen)
        val ledger = calls.filter { it.method == "GET" && it.path == "/api/transactions" }.last()
        assertEquals("3", ledger.query["category_id"])
        assertEquals("2026-12-01", ledger.query["from_date"])
        assertEquals("2026-12-31", ledger.query["to_date"])
        assertNull(ledger.query["wallet_id"])
        assertNull(ledger.query["type"])
        assertNull(ledger.query["q"])
    }

    @Test
    fun `an applied Uncategorized pie jump replaces a picked Category and type`() {
        seedCategories(category(3, "Food", CategoryType.EXPENSE))
        transactionStore += transaction(1, TransactionType.EXPENSE, "1.00", "2026-12-05", walletId = 1)
        transactionStore += transaction(2, TransactionType.EXPENSE, "2.00", "2026-12-06", walletId = 1, categoryId = 3)

        createViewModel(seed = LedgerJump.Category(3, december))
        awaitLedgerFetches(1)

        viewModel.applyLedgerJump(LedgerJump.Uncategorized(CategoryType.EXPENSE, december))
        awaitLedgerFetches(2)
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.transactions.map { t -> t.id } == listOf(1) }
            }
        }

        val state = viewModel.uiState.value
        assertEquals(CategoryFilter.Uncategorized, state.filterCategory)
        assertEquals(TransactionType.EXPENSE, state.filterType)
        val ledger = calls.filter { it.method == "GET" && it.path == "/api/transactions" }.last()
        assertEquals("true", ledger.query["uncategorized"])
        assertEquals("expense", ledger.query["type"])
        assertNull(ledger.query["category_id"])
    }

    @Test
    fun `a Categories screen jump carries no dates and clears the ones a pie jump left`() {
        seedCategories(category(3, "Food", CategoryType.EXPENSE))
        transactionStore += transaction(1, TransactionType.EXPENSE, "1.00", "2026-12-05", walletId = 1, categoryId = 3)
        transactionStore += transaction(2, TransactionType.EXPENSE, "2.00", "2026-10-05", walletId = 1, categoryId = 3)

        createViewModel(seed = LedgerJump.Category(3, december))
        awaitLedgerFetches(1)

        // The same Category, all time: not the state the pie jump left, so
        // it refetches — and the dates are gone.
        viewModel.applyLedgerJump(LedgerJump.Category(3))
        awaitLedgerFetches(2)
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.transactions.map { t -> t.id }.toSet() == setOf(1, 2) }
            }
        }

        val state = viewModel.uiState.value
        assertEquals(CategoryFilter.One(3), state.filterCategory)
        assertNull(state.filterFromDate)
        assertNull(state.filterToDate)
        val ledger = calls.filter { it.method == "GET" && it.path == "/api/transactions" }.last()
        assertEquals("3", ledger.query["category_id"])
        assertNull(ledger.query["from_date"])
        assertNull(ledger.query["to_date"])
    }

    @Test
    fun `a Wallet jump clears the type and Uncategorized an Uncategorized pie jump left`() {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))

        createViewModel(seed = LedgerJump.Uncategorized(CategoryType.EXPENSE, december))
        awaitLedgerFetches(1)

        viewModel.applyLedgerJump(LedgerJump.Wallet(1))
        awaitLedgerFetches(2)

        val state = viewModel.uiState.value
        assertEquals(1, state.filterWalletId)
        assertEquals(CategoryFilter.All, state.filterCategory)
        assertNull(state.filterType)
        assertNull(state.filterFromDate)
        assertNull(state.filterToDate)
        val ledger = calls.filter { it.method == "GET" && it.path == "/api/transactions" }.last()
        assertEquals("1", ledger.query["wallet_id"])
        assertNull(ledger.query["uncategorized"])
        assertNull(ledger.query["type"])
        assertNull(ledger.query["from_date"])
    }

    private fun transaction(
        id: Int,
        type: TransactionType,
        amount: String,
        date: String,
        walletId: Int? = null,
        sourceWalletId: Int? = null,
        destinationWalletId: Int? = null,
        categoryId: Int? = null,
        recurringCostId: Int? = null,
        recurringIncomeId: Int? = null,
        occurrenceDate: String? = null,
        description: String? = null,
        latitude: String? = null,
        longitude: String? = null,
        placeName: String? = null,
        placeId: String? = null,
    ) = TransactionDto(
        id = id,
        type = type,
        amount = amount,
        date = date,
        wallet_id = walletId,
        source_wallet_id = sourceWalletId,
        destination_wallet_id = destinationWalletId,
        category_id = categoryId,
        recurring_cost_id = recurringCostId,
        recurring_income_id = recurringIncomeId,
        occurrence_date = occurrenceDate,
        description = description,
        latitude = latitude,
        longitude = longitude,
        place_name = placeName,
        place_id = placeId,
        created_at = "2026-08-01T10:00:00Z",
    )

    private fun wallet(id: Int, name: String, type: WalletType, balance: String, frozen: Boolean = false) =
        WalletDto(id, name, type, balance, frozen, "2026-08-01T10:00:00Z")

    private fun category(id: Int, name: String, type: CategoryType, icon: String? = null) =
        CategoryDto(id, name, type, icon, "#000000", "2026-08-01T10:00:00Z")

    private fun recurringCost(
        id: Int,
        name: String,
        nextUnpaid: String = "2026-08-05",
    ) = RecurringCostDto(
        id = id,
        name = name,
        amount = "10.00",
        interval_value = 1,
        interval_unit = IntervalUnit.MONTHS,
        // Every definition always carries a start date (ADR-0024).
        start_date = "2026-08-01",
        next_due_date = "2026-09-05",
        next_unpaid_occurrence_date = nextUnpaid,
        created_at = "2026-08-01T10:00:00Z",
    )

    private fun recurringIncome(
        id: Int,
        name: String,
        nextUnpaid: String = "2026-08-05",
    ) = RecurringIncomeDto(
        id = id,
        name = name,
        amount = "10.00",
        interval_value = 1,
        interval_unit = IntervalUnit.MONTHS,
        // Every definition always carries a start date (ADR-0024).
        start_date = "2026-08-01",
        next_due_date = "2026-09-05",
        next_unpaid_occurrence_date = nextUnpaid,
        created_at = "2026-08-01T10:00:00Z",
    )
    private suspend fun awaitLoaded() {
        withTimeout(5_000) { viewModel.uiState.first { !it.loading } }
    }

    private suspend fun awaitState(predicate: (TransactionsViewModel.UiState) -> Boolean) {
        withTimeout(5_000) { viewModel.uiState.first(predicate) }
    }

    /** The ledger GETs in the order they reached the fake server. That is NOT
     * the order the ViewModel issued them: back-to-back changes refetch
     * concurrently on separate OkHttp connections, so a superseded fetch can
     * land after the newest one. `last()` names the newest fetch only once
     * every earlier fetch has landed ([awaitLedgerFetches] — a state change
     * only proves the newest fetch answered, not that the superseded ones it
     * raced have landed); otherwise find the fetch by its content
     * ([awaitListCallWith]). */
    private fun listCalls(): List<RecordedCall> =
        calls.toList().filter { it.path == "/api/transactions" }

    /** Wait for the one ledger GET whose query is exactly [query] (`limit`
     * included), whatever order the concurrent fetches land in. Awaiting
     * the rows is not enough: a test thread preempted between back-to-back
     * changes lets an intermediate fetch answer first, and its rows can
     * already match before the newest fetch is even issued. */
    private suspend fun awaitListCallWith(query: Map<String, String>) {
        withTimeoutOrNull(5_000) {
            while (listCalls().none { it.query == query }) delay(10)
        }
        val matches = listCalls().filter { it.query == query }
        if (matches.size != 1) {
            throw AssertionError("expected one ledger GET with $query, got ${listCalls().map { it.query }}")
        }
    }

    private fun exportCalls(): List<RecordedCall> =
        calls.toList().filter { it.path == "/api/transactions/export" }

    private fun call(method: String, path: String): RecordedCall =
        calls.toList().first { it.method == method && it.path == path }

    /** The most recent request to a URL — later rounds hit the same path. */
    private fun lastCall(method: String, path: String): RecordedCall =
        calls.toList().last { it.method == method && it.path == path }

    // --- Initial load: newest first, with the wallets and categories ---

    @Test
    fun `the ledger loads newest-first with the wallets and categories the rows render from`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedCategories(category(1, "Food", CategoryType.EXPENSE, icon = "🍕"))
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-03", walletId = 1, categoryId = 1, description = "Old"),
            transaction(2, TransactionType.EXPENSE, "7.50", "2026-08-05", walletId = 1, description = "New"),
        )
        createViewModel()
        awaitLoaded()

        val state = viewModel.uiState.value
        assertEquals(listOf(2, 1), state.transactions.map { it.id })
        assertNull(state.nextCursor)
        assertEquals(listOf("Cash"), state.wallets.map { it.name })
        assertEquals(listOf("Food"), state.categories.map { it.name })
        // The unfiltered, unsearched fetch is the truth about the ledger.
        assertFalse(state.ledgerEmpty)

        val first = listCalls().first()
        assertEquals("50", first.query["limit"])
        assertNull(first.query["cursor"])
    }

    // --- Cursor paging ---

    @Test
    fun `paging hands the opaque cursor back verbatim and appends without duplicates`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedTransactions(
            *(1..55).map { transaction(it, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1) }.toTypedArray(),
        )
        createViewModel()
        awaitLoaded()

        val firstPage = viewModel.uiState.value
        assertEquals(50, firstPage.transactions.size)
        assertNotNull(firstPage.nextCursor)
        val cursor = firstPage.nextCursor ?: error("expected a next cursor")

        viewModel.loadMore()
        awaitState { it.transactions.size == 55 }

        val state = viewModel.uiState.value
        // Every row exactly once across the two pages.
        assertEquals(55, state.transactions.map { it.id }.toSet().size)
        assertNull(state.nextCursor)

        val calls = listCalls()
        assertEquals(2, calls.size)
        assertEquals("50", calls[0].query["limit"])
        assertNull(calls[0].query["cursor"])
        assertEquals("50", calls[1].query["limit"])
        // The opaque token from the first page travels back unchanged.
        assertEquals(cursor, calls[1].query["cursor"])

        // The last page ends paging: nothing further is fetched.
        val callCount = listCalls().size
        viewModel.loadMore()
        assertEquals(callCount, listCalls().size)
    }

    // --- Filters ---

    @Test
    fun `filters compose into one first-page refetch carrying every field`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "0.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedCategories(category(1, "Food", CategoryType.EXPENSE), category(2, "Fuel", CategoryType.EXPENSE))
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1, categoryId = 1, description = "Lunch"),
            transaction(2, TransactionType.EXPENSE, "7.00", "2026-08-02", walletId = 1, categoryId = 1, description = "Dinner"),
            transaction(3, TransactionType.EXPENSE, "9.00", "2026-08-02", walletId = 1, categoryId = 2, description = "Gas"),
            transaction(4, TransactionType.EXPENSE, "11.00", "2026-08-03", walletId = 2, categoryId = 1, description = "Trip"),
        )
        createViewModel()
        awaitLoaded()
        assertEquals(listOf(4, 3, 2, 1), viewModel.uiState.value.transactions.map { it.id })

        viewModel.onFilterWalletChange(1)
        viewModel.onFilterCategoryChange(1)
        viewModel.onFilterFromDateChange("2026-08-02")
        viewModel.onFilterToDateChange("2026-08-02")
        // Only the full filter set yields this row: wallet 1 ∧ category 1 ∧
        // exactly 2026-08-02 — every partial combination matches more rows.
        awaitState { it.transactions.map { t -> t.id } == listOf(2) }

        // Every field on one first-page fetch (no cursor).
        awaitListCallWith(
            mapOf(
                "limit" to "50",
                "wallet_id" to "1",
                "category_id" to "1",
                "from_date" to "2026-08-02",
                "to_date" to "2026-08-02",
            ),
        )
        assertTrue(viewModel.uiState.value.filtersActive)
        assertEquals("No transactions match these filters.", viewModel.uiState.value.emptyMessage?.english())
    }

    @Test
    fun `a filter change resets to the first page without a cursor`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "0.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedTransactions(
            *(1..55).map { transaction(it, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1) }.toTypedArray(),
        )
        createViewModel()
        awaitLoaded()
        assertNotNull(viewModel.uiState.value.nextCursor)

        viewModel.loadMore()
        awaitState { it.transactions.size == 55 }
        assertNull(viewModel.uiState.value.nextCursor)

        // Wallet 2 has no rows: the refetch resets to a filtered empty first page.
        viewModel.onFilterWalletChange(2)
        awaitState { it.transactions.isEmpty() }

        val last = listCalls().last()
        assertEquals("2", last.query["wallet_id"])
        assertNull(last.query["cursor"])
        assertNull(viewModel.uiState.value.nextCursor)
    }

    @Test
    fun `reselecting the same filter value does not refetch`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        createViewModel()
        awaitLoaded()

        viewModel.onFilterWalletChange(1)
        withTimeout(5_000) {
            while (listCalls().size < 2) delay(10)
        }
        // The same selection again is a no-op, like the web's React bail-out.
        viewModel.onFilterWalletChange(1)
        delay(100)
        assertEquals(2, listCalls().size)

        // A real change refetches.
        viewModel.onFilterWalletChange(null)
        withTimeout(5_000) {
            while (listCalls().size < 3) delay(10)
        }
    }

    // --- Type filter and Uncategorized (web issue #136) ---

    /** One row of each Transaction type, plus a categorized Expense and
     * Income: ids 1–2 Expenses (1 uncategorized, 2 Food), 3–4 Incomes
     * (3 uncategorized, 4 Salary), 5 a Transfer, 6 an Opening Balance. */
    private fun seedEveryType() {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "0.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedCategories(
            category(1, "Food", CategoryType.EXPENSE),
            category(2, "Salary", CategoryType.INCOME),
        )
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1),
            transaction(2, TransactionType.EXPENSE, "6.00", "2026-08-02", walletId = 1, categoryId = 1),
            transaction(3, TransactionType.INCOME, "7.00", "2026-08-03", walletId = 1),
            transaction(4, TransactionType.INCOME, "8.00", "2026-08-04", walletId = 1, categoryId = 2),
            transaction(5, TransactionType.TRANSFER, "9.00", "2026-08-05", sourceWalletId = 1, destinationWalletId = 2),
            transaction(6, TransactionType.OPENING_BALANCE, "10.00", "2026-08-06", walletId = 2),
        )
    }

    private fun shownIds(): List<Int> = viewModel.uiState.value.transactions.map { it.id }

    @Test
    fun `each type alone narrows the ledger under the backend's own word for it`() = runBlocking {
        seedEveryType()
        createViewModel()
        awaitLoaded()
        assertEquals(listOf(6, 5, 4, 3, 2, 1), shownIds())

        val expected = listOf(
            Triple(TransactionType.EXPENSE, "expense", listOf(2, 1)),
            Triple(TransactionType.INCOME, "income", listOf(4, 3)),
            Triple(TransactionType.TRANSFER, "transfer", listOf(5)),
            Triple(TransactionType.OPENING_BALANCE, "opening_balance", listOf(6)),
        )
        for ((type, wire, ids) in expected) {
            viewModel.onFilterTypeChange(type)
            awaitListCallWith(mapOf("limit" to "50", "type" to wire))
            awaitState { it.transactions.map { t -> t.id } == ids }
            assertTrue(viewModel.uiState.value.filtersActive)
            // Back to every type before the next pick, so each fetch above
            // is the one request carrying that type alone.
            viewModel.onFilterTypeChange(null)
            awaitState { it.transactions.size == 6 }
        }
        assertFalse(viewModel.uiState.value.filtersActive)
        assertNull(listCalls().last().query["type"])
    }

    @Test
    fun `Uncategorized narrows to the Expenses and Incomes with no Category and replaces a picked Category`() = runBlocking {
        seedEveryType()
        createViewModel()
        awaitLoaded()

        viewModel.onFilterCategoryChange(1)
        awaitState { it.transactions.map { t -> t.id } == listOf(2) }

        // The Category select's own entry: it takes the picked Category's
        // place — "one Category" and "no Category" are never both chosen.
        viewModel.onFilterUncategorized()
        awaitListCallWith(mapOf("limit" to "50", "uncategorized" to "true"))
        awaitState { it.transactions.map { t -> t.id } == listOf(3, 1) }
        val state = viewModel.uiState.value
        assertEquals(CategoryFilter.Uncategorized, state.filterCategory)
        assertTrue(state.filtersActive)
        assertEquals("No transactions match these filters.", state.emptyMessage.english())

        // A Category picked over Uncategorized takes its place back.
        viewModel.onFilterCategoryChange(2)
        awaitListCallWith(mapOf("limit" to "50", "category_id" to "2"))
        awaitState { it.transactions.map { t -> t.id } == listOf(4) }
        assertEquals(CategoryFilter.One(2), viewModel.uiState.value.filterCategory)

        // "All categories" clears Uncategorized like it clears a Category.
        viewModel.onFilterUncategorized()
        awaitState { it.transactions.map { t -> t.id } == listOf(3, 1) }
        viewModel.onFilterCategoryChange(null)
        awaitState { it.transactions.size == 6 }
        assertEquals(CategoryFilter.All, viewModel.uiState.value.filterCategory)
        assertFalse(viewModel.uiState.value.filtersActive)
    }

    @Test
    fun `Uncategorized composes with a type and a date range`() = runBlocking {
        seedEveryType()
        seedTransactions(
            transaction(7, TransactionType.EXPENSE, "5.00", "2026-09-01", walletId = 1),
        )
        createViewModel()
        awaitLoaded()

        viewModel.onFilterUncategorized()
        viewModel.onFilterTypeChange(TransactionType.EXPENSE)
        awaitListCallWith(mapOf("limit" to "50", "uncategorized" to "true", "type" to "expense"))
        awaitState { it.transactions.map { t -> t.id } == listOf(7, 1) }

        viewModel.onFilterFromDateChange("2026-08-01")
        viewModel.onFilterToDateChange("2026-08-31")
        awaitListCallWith(
            mapOf(
                "limit" to "50",
                "uncategorized" to "true",
                "type" to "expense",
                "from_date" to "2026-08-01",
                "to_date" to "2026-08-31",
            ),
        )
        awaitState { it.transactions.map { t -> t.id } == listOf(1) }

        viewModel.onFilterTypeChange(null)
        viewModel.onFilterTypeChange(TransactionType.INCOME)
        awaitState { it.transactions.map { t -> t.id } == listOf(3) }
    }

    @Test
    fun `reselecting the same type or Uncategorized does not refetch`() = runBlocking {
        seedEveryType()
        createViewModel()
        awaitLoaded()

        viewModel.onFilterTypeChange(TransactionType.EXPENSE)
        awaitLedgerFetches(2)
        viewModel.onFilterUncategorized()
        awaitLedgerFetches(3)

        viewModel.onFilterTypeChange(TransactionType.EXPENSE)
        viewModel.onFilterUncategorized()
        delay(100)
        assertEquals(3, listCalls().size)
    }

    // The two filters never contradict each other (CONTEXT.md, Rules).

    @Test
    fun `with neither chosen every type and every Category is selectable`() = runBlocking {
        seedEveryType()
        createViewModel()
        awaitLoaded()

        val state = viewModel.uiState.value
        assertEquals(TransactionType.entries, TransactionType.entries.filter(state::typeSelectable))
        assertEquals(state.categories, state.categories.filter(state::categorySelectable))
        assertTrue(state.categoryFilterEnabled)
    }

    @Test
    fun `a chosen type leaves only its own Categories selectable and a ruled-out pick is ignored`() = runBlocking {
        seedEveryType()
        createViewModel()
        awaitLoaded()

        viewModel.onFilterTypeChange(TransactionType.EXPENSE)
        awaitLedgerFetches(2)
        val state = viewModel.uiState.value
        assertEquals(listOf("Food"), state.categories.filter(state::categorySelectable).map { it.name })
        assertTrue(state.categoryFilterEnabled)

        // Salary is an Income Category: greyed in the select, and a pick
        // that reaches the ViewModel anyway changes nothing.
        viewModel.onFilterCategoryChange(2)
        delay(100)
        assertEquals(CategoryFilter.All, viewModel.uiState.value.filterCategory)
        assertEquals(2, listCalls().size)

        // Its own Category and Uncategorized both stay available.
        viewModel.onFilterCategoryChange(1)
        awaitListCallWith(mapOf("limit" to "50", "type" to "expense", "category_id" to "1"))
        viewModel.onFilterUncategorized()
        awaitListCallWith(mapOf("limit" to "50", "type" to "expense", "uncategorized" to "true"))
    }

    @Test
    fun `Transfer and Opening Balance leave the Category filter disabled and empty`() = runBlocking {
        seedEveryType()
        createViewModel()
        awaitLoaded()

        val types = listOf(TransactionType.TRANSFER, TransactionType.OPENING_BALANCE)
        for ((index, type) in types.withIndex()) {
            viewModel.onFilterTypeChange(type)
            // The initial load plus one fetch per type pick so far.
            awaitLedgerFetches(index + 2)
            val state = viewModel.uiState.value
            assertFalse(state.categoryFilterEnabled)
            assertTrue(state.categories.none(state::categorySelectable))

            val before = listCalls().size
            viewModel.onFilterCategoryChange(1)
            viewModel.onFilterUncategorized()
            delay(100)
            assertEquals(CategoryFilter.All, viewModel.uiState.value.filterCategory)
            assertEquals(before, listCalls().size)
        }
    }

    @Test
    fun `a chosen Category leaves only its own type selectable and a ruled-out pick is ignored`() = runBlocking {
        seedEveryType()
        createViewModel()
        awaitLoaded()

        viewModel.onFilterCategoryChange(2)
        awaitLedgerFetches(2)
        val state = viewModel.uiState.value
        assertEquals(listOf(TransactionType.INCOME), TransactionType.entries.filter(state::typeSelectable))

        for (type in listOf(TransactionType.EXPENSE, TransactionType.TRANSFER, TransactionType.OPENING_BALANCE)) {
            viewModel.onFilterTypeChange(type)
        }
        delay(100)
        assertNull(viewModel.uiState.value.filterType)
        assertEquals(CategoryFilter.One(2), viewModel.uiState.value.filterCategory)
        assertEquals(2, listCalls().size)

        viewModel.onFilterTypeChange(TransactionType.INCOME)
        awaitListCallWith(mapOf("limit" to "50", "type" to "income", "category_id" to "2"))

        // The way out of a constrained choice is clearing the other filter
        // first: with the Category gone, every type is back.
        viewModel.onFilterCategoryChange(null)
        awaitState { it.filterCategory == CategoryFilter.All }
        val cleared = viewModel.uiState.value
        assertEquals(TransactionType.entries, TransactionType.entries.filter(cleared::typeSelectable))
    }

    @Test
    fun `Uncategorized leaves only Expense and Income selectable`() = runBlocking {
        seedEveryType()
        createViewModel()
        awaitLoaded()

        viewModel.onFilterUncategorized()
        awaitLedgerFetches(2)
        val state = viewModel.uiState.value
        assertEquals(
            setOf(TransactionType.EXPENSE, TransactionType.INCOME),
            TransactionType.entries.filter(state::typeSelectable).toSet(),
        )

        viewModel.onFilterTypeChange(TransactionType.TRANSFER)
        viewModel.onFilterTypeChange(TransactionType.OPENING_BALANCE)
        delay(100)
        assertNull(viewModel.uiState.value.filterType)
        assertEquals(CategoryFilter.Uncategorized, viewModel.uiState.value.filterCategory)
        assertEquals(2, listCalls().size)
    }

    @Test
    fun `a chosen Category the list does not know rules out every type until it is cleared`() = runBlocking {
        seedEveryType()
        // A jump to a Category that has since vanished: the filter is held,
        // its type unknown — no type can be picked against it.
        createViewModel(seed = LedgerJump.Category(99))
        awaitLoaded()

        val state = viewModel.uiState.value
        assertTrue(TransactionType.entries.none(state::typeSelectable))
        viewModel.onFilterTypeChange(TransactionType.EXPENSE)
        delay(100)
        assertNull(viewModel.uiState.value.filterType)
    }

    @Test
    fun `both clear actions clear the type and Uncategorized`() = runBlocking {
        seedEveryType()
        createViewModel()
        awaitLoaded()

        viewModel.onFilterTypeChange(TransactionType.EXPENSE)
        viewModel.onFilterUncategorized()
        awaitState { it.transactions.map { t -> t.id } == listOf(1) }
        awaitLedgerFetches(3)

        viewModel.clearPanelFilters()
        awaitLedgerFetches(4)
        awaitState { it.transactions.size == 6 }
        var state = viewModel.uiState.value
        assertNull(state.filterType)
        assertEquals(CategoryFilter.All, state.filterCategory)
        assertFalse(state.filtersActive)
        assertEquals(mapOf("limit" to "50"), listCalls().last().query)

        viewModel.onFilterTypeChange(TransactionType.INCOME)
        viewModel.onFilterUncategorized()
        awaitState { it.transactions.map { t -> t.id } == listOf(3) }
        awaitLedgerFetches(6)

        viewModel.clearFiltersAndSearch()
        awaitLedgerFetches(7)
        awaitState { it.transactions.size == 6 }
        state = viewModel.uiState.value
        assertNull(state.filterType)
        assertEquals(CategoryFilter.All, state.filterCategory)
        assertEquals(mapOf("limit" to "50"), listCalls().last().query)
    }

    @Test
    fun `a type alone is enough for the clear actions to act`() = runBlocking {
        seedEveryType()
        createViewModel()
        awaitLoaded()

        viewModel.onFilterTypeChange(TransactionType.TRANSFER)
        awaitLedgerFetches(2)
        viewModel.clearPanelFilters()
        awaitLedgerFetches(3)
        assertNull(viewModel.uiState.value.filterType)

        viewModel.onFilterUncategorized()
        awaitLedgerFetches(4)
        viewModel.clearFiltersAndSearch()
        awaitLedgerFetches(5)
        assertEquals(CategoryFilter.All, viewModel.uiState.value.filterCategory)
    }

    @Test
    fun `every Ledger jump resets the type and Uncategorized`() {
        seedEveryType()
        seedRecurringCosts(recurringCost(1, "Rent"))
        seedRecurringIncomes(recurringIncome(1, "Pay"))
        createViewModel()
        awaitLedgerFetches(1)
        runBlocking { awaitLoaded() }

        val jumps = listOf(
            LedgerJump.Wallet(1) to "wallet_id",
            LedgerJump.Category(1) to "category_id",
            LedgerJump.RecurringCost(1) to "recurring_cost_id",
            LedgerJump.RecurringIncome(1) to "recurring_income_id",
        )
        var fetches = 1
        for ((jump, key) in jumps) {
            // Income + Uncategorized contradicts none of the jumps' own
            // filters being applied afterwards: the jump replaces them all.
            viewModel.clearPanelFilters()
            if (fetches > 1) awaitLedgerFetches(++fetches)
            viewModel.onFilterTypeChange(TransactionType.INCOME)
            awaitLedgerFetches(++fetches)
            viewModel.onFilterUncategorized()
            awaitLedgerFetches(++fetches)

            viewModel.applyLedgerJump(jump)
            awaitLedgerFetches(++fetches)

            val state = viewModel.uiState.value
            assertNull(state.filterType)
            assertNotEquals(CategoryFilter.Uncategorized, state.filterCategory)
            assertEquals(mapOf("limit" to "50", key to "1"), listCalls().last().query)
        }
    }

    @Test
    fun `a jump the state matches but for a set type still refetches without it`() {
        seedEveryType()
        createViewModel(seed = LedgerJump.Wallet(1))
        awaitLedgerFetches(1)
        runBlocking { awaitLoaded() }

        viewModel.onFilterTypeChange(TransactionType.EXPENSE)
        awaitLedgerFetches(2)

        viewModel.applyLedgerJump(LedgerJump.Wallet(1))
        awaitLedgerFetches(3)
        assertNull(viewModel.uiState.value.filterType)
        assertEquals(mapOf("limit" to "50", "wallet_id" to "1"), listCalls().last().query)
    }

    @Test
    fun `export honours the type and Uncategorized`() = runBlocking {
        seedEveryType()
        createViewModel()
        awaitLoaded()

        viewModel.onFilterTypeChange(TransactionType.INCOME)
        viewModel.onFilterUncategorized()
        awaitState { it.transactions.map { t -> t.id } == listOf(3) }

        viewModel.export()
        awaitState { it.exportFile != null }
        assertEquals(mapOf("type" to "income", "uncategorized" to "true"), exportCalls().single().query)

        // Opening Balances are never exported, so this type exports no
        // rows — the request still names it, the server answers the empty
        // workbook (accepted, web issue #136).
        viewModel.onExportHandled()
        viewModel.clearPanelFilters()
        viewModel.onFilterTypeChange(TransactionType.OPENING_BALANCE)
        awaitState { it.transactions.map { t -> t.id } == listOf(6) }
        viewModel.export()
        awaitState { it.exportFile != null }
        assertEquals(mapOf("type" to "opening_balance"), exportCalls().last().query)
    }

    // --- Recurring definition filter (web issue #86, ticket #25) ---

    @Test
    fun `the recurring filter narrows to exactly the picked definition under its own key`() = runBlocking {
        // A Recurring Cost and a Recurring Income may share an id (and a
        // name): the pick's kind decides the wire key, so the two can
        // never be confused.
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedRecurringCosts(recurringCost(1, "Rent"))
        seedRecurringIncomes(recurringIncome(1, "Salary"))
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "800.00", "2026-08-01", walletId = 1, recurringCostId = 1, occurrenceDate = "2026-08-01", description = "Linked rent"),
            transaction(2, TransactionType.INCOME, "2500.00", "2026-08-02", walletId = 1, recurringIncomeId = 1, occurrenceDate = "2026-08-02", description = "Linked salary"),
            transaction(3, TransactionType.EXPENSE, "5.00", "2026-08-03", walletId = 1, description = "Coffee"),
        )
        createViewModel()
        awaitLoaded()
        assertEquals(listOf(3, 2, 1), viewModel.uiState.value.transactions.map { it.id })

        // Picking the Rent cost narrows to its linked Expense and sends
        // recurring_cost_id — never the income key, despite the shared id.
        viewModel.onFilterRecurringChange(RecurringFilter(RecurringFilterKind.COST, 1))
        awaitState { it.transactions.map { t -> t.id } == listOf(1) }

        var last = listCalls().last()
        assertEquals("1", last.query["recurring_cost_id"])
        assertNull(last.query["recurring_income_id"])
        assertNull(last.query["cursor"])
        assertTrue(viewModel.uiState.value.filtersActive)
        assertEquals("No transactions match these filters.", viewModel.uiState.value.emptyMessage?.english())

        // Picking the same-id Salary income narrows to its own linked
        // Income and sends the income key instead.
        viewModel.onFilterRecurringChange(RecurringFilter(RecurringFilterKind.INCOME, 1))
        awaitState { it.transactions.map { t -> t.id } == listOf(2) }

        last = listCalls().last()
        assertEquals("1", last.query["recurring_income_id"])
        assertNull(last.query["recurring_cost_id"])
        assertNull(last.query["cursor"])

        // Clearing restores the full ledger with neither key.
        viewModel.onFilterRecurringChange(null)
        awaitState { it.transactions.map { t -> t.id } == listOf(3, 2, 1) }

        last = listCalls().last()
        assertNull(last.query["recurring_cost_id"])
        assertNull(last.query["recurring_income_id"])
        assertFalse(viewModel.uiState.value.filtersActive)
    }

    @Test
    fun `the recurring filter composes with wallet category date and search`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "0.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedCategories(category(1, "Housing", CategoryType.EXPENSE), category(2, "Food", CategoryType.EXPENSE))
        seedRecurringCosts(recurringCost(1, "Rent"))
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "800.00", "2026-08-01", walletId = 1, categoryId = 1, recurringCostId = 1, description = "Rent August"),
            transaction(2, TransactionType.EXPENSE, "800.00", "2026-08-02", walletId = 1, categoryId = 1, recurringCostId = 1, description = "Rent September"),
            transaction(3, TransactionType.EXPENSE, "6.00", "2026-08-01", walletId = 2, categoryId = 2, description = "Lunch"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.onFilterWalletChange(1)
        viewModel.onFilterCategoryChange(1)
        viewModel.onFilterFromDateChange("2026-08-01")
        viewModel.onFilterToDateChange("2026-08-01")
        viewModel.onFilterRecurringChange(RecurringFilter(RecurringFilterKind.COST, 1))
        viewModel.onSearchChange("august")
        // Only the row matching every bound survives: wallet 1 ∧ category 1
        // ∧ 2026-08-01 ∧ cost 1 ∧ the "august" needle.
        awaitState { it.transactions.map { t -> t.id } == listOf(1) }

        // One first-page fetch carries every bound — and never the income key.
        awaitListCallWith(
            mapOf(
                "limit" to "50",
                "wallet_id" to "1",
                "category_id" to "1",
                "from_date" to "2026-08-01",
                "to_date" to "2026-08-01",
                "recurring_cost_id" to "1",
                "q" to "august",
            ),
        )
    }

    @Test
    fun `paging under a recurring filter keeps the key and hands the cursor back`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedRecurringCosts(recurringCost(1, "Rent"))
        seedTransactions(
            *(1..55).map {
                transaction(it, TransactionType.EXPENSE, "800.00", "2026-08-01", walletId = 1, recurringCostId = 1)
            }.toTypedArray() + transaction(56, TransactionType.EXPENSE, "5.00", "2026-08-02", walletId = 1),
        )
        createViewModel()
        awaitLoaded()

        viewModel.onFilterRecurringChange(RecurringFilter(RecurringFilterKind.COST, 1))
        // The unlinked row never appears: only the definition's rows page.
        // (The predicate awaits the *filtered* first page — the unfiltered
        // load also holds 50 rows plus a cursor.)
        awaitState {
            it.transactions.size == 50 && it.nextCursor != null && it.transactions.none { t -> t.id == 56 }
        }
        val cursor = viewModel.uiState.value.nextCursor ?: error("expected a next cursor")

        viewModel.loadMore()
        awaitState { it.transactions.size == 55 }

        val calls = listCalls()
        assertEquals(3, calls.size)
        // The filter key rides on every page, and the first page's opaque
        // cursor travels back verbatim.
        assertEquals("1", calls[1].query["recurring_cost_id"])
        assertEquals("1", calls[2].query["recurring_cost_id"])
        assertEquals(cursor, calls[2].query["cursor"])
        assertNull(calls[2].query["recurring_income_id"])
        assertTrue(viewModel.uiState.value.transactions.all { it.recurring_cost_id == 1 })
        assertNull(viewModel.uiState.value.nextCursor)
    }

    @Test
    fun `reselecting the same recurring definition does not refetch`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedRecurringCosts(recurringCost(1, "Rent"))
        createViewModel()
        awaitLoaded()

        viewModel.onFilterRecurringChange(RecurringFilter(RecurringFilterKind.COST, 1))
        withTimeout(5_000) {
            while (listCalls().size < 2) delay(10)
        }
        // The same pick again is a no-op, like the web's React bail-out.
        viewModel.onFilterRecurringChange(RecurringFilter(RecurringFilterKind.COST, 1))
        delay(100)
        assertEquals(2, listCalls().size)

        // A real change refetches.
        viewModel.onFilterRecurringChange(null)
        withTimeout(5_000) {
            while (listCalls().size < 3) delay(10)
        }
    }

    @Test
    fun `the recurring options ride on the ledger load and every bump refreshes them`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedRecurringCosts(recurringCost(1, "Rent"))
        seedRecurringIncomes(recurringIncome(1, "Salary"))
        createViewModel()
        awaitLoaded()

        // No form is open: the filter bar's select is what the definitions
        // serve, so the ledger load fetches them like the wallets and the
        // categories.
        awaitState { it.recurringCosts.any { c -> c.name == "Rent" } && it.recurringIncomes.any { i -> i.name == "Salary" } }

        // A write elsewhere (the Recurring tab creating a definition) bumps
        // the data version; the background reload refreshes the options too.
        seedRecurringCosts(recurringCost(1, "Rent"), recurringCost(2, "Gym"))
        dataVersion.bump()
        awaitState { it.recurringCosts.any { c -> c.name == "Gym" } }
    }

    // --- Search ---

    @Test
    fun `search trims the needle composes with the filter bar and clearing restores the filtered list`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "0.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1, description = "Coffee"),
            transaction(2, TransactionType.EXPENSE, "6.00", "2026-08-02", walletId = 2, description = "Coffee at the bar"),
            transaction(3, TransactionType.EXPENSE, "7.00", "2026-08-02", walletId = 2, description = "Lunch"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.onFilterWalletChange(2)
        awaitState { it.transactions.size == 2 && it.transactions.all { t -> t.wallet_id == 2 } }

        viewModel.onSearchChange("  coffee ")
        assertEquals("  coffee ", viewModel.uiState.value.search)
        awaitState { it.searchNeedle == "coffee" && it.transactions.size == 1 }

        var last = listCalls().last()
        assertEquals("2", last.query["wallet_id"])
        assertEquals("coffee", last.query["q"])
        assertEquals(listOf(2), viewModel.uiState.value.transactions.map { it.id })
        assertEquals("No transactions match your search.", viewModel.uiState.value.emptyMessage?.english())

        // Clearing the search restores the filtered list, not the whole ledger.
        viewModel.onSearchChange("")
        awaitState { it.searchNeedle.isEmpty() && it.transactions.size == 2 }

        last = listCalls().last()
        assertEquals("2", last.query["wallet_id"])
        assertNull(last.query["q"])
        assertEquals(listOf(3, 2), viewModel.uiState.value.transactions.map { it.id })
    }

    @Test
    fun `a whitespace-only search means no filter`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1, description = "Lunch"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.onSearchChange("lunch")
        awaitState { it.searchNeedle == "lunch" }
        // The needle is set before its fetch lands: wait for it, so the blank
        // search's fetch is the newest one to reach the server.
        awaitLedgerFetches(2)
        viewModel.onSearchChange("   ")
        // The refetch lands but may conflate (same list content); await the
        // request instead of a state change.
        awaitLedgerFetches(3)

        assertEquals("", viewModel.uiState.value.searchNeedle)
        assertNull(listCalls().last().query["q"])
        assertEquals(listOf(1), viewModel.uiState.value.transactions.map { it.id })
    }

    @Test
    fun `the search needle is debounced across rapid typing into one refetch`() {
        val gateway = RecordingGateway()
        viewModel = TransactionsViewModel(gateway, gateway, gateway, gateway, gateway, gateway, location = location)
        mainRule.dispatcher.scheduler.runCurrent()
        val callsBefore = gateway.transactionCalls

        viewModel.onSearchChange("caf")
        viewModel.onSearchChange("caffe")
        // Two keystrokes inside one debounce window: nothing refetched yet.
        assertEquals(callsBefore, gateway.transactionCalls)

        mainRule.dispatcher.scheduler.advanceTimeBy(TransactionsViewModel.SEARCH_DEBOUNCE_MILLIS)
        mainRule.dispatcher.scheduler.runCurrent()

        assertEquals(callsBefore + 1, gateway.transactionCalls)
        assertEquals("caffe", gateway.lastFilters.q)
        assertEquals("caffe", viewModel.uiState.value.searchNeedle)
    }

    // --- Filtered-line and panel clears (web issue #92, ticket #35) ---

    @Test
    fun `the date chip's clear resets both bounds in one refetch`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1),
            transaction(2, TransactionType.EXPENSE, "6.00", "2026-09-01", walletId = 1),
        )
        createViewModel()
        awaitLoaded()

        viewModel.onFilterFromDateChange("2026-08-01")
        viewModel.onFilterToDateChange("2026-08-31")
        awaitState { it.transactions.map { t -> t.id } == listOf(1) }
        // The initial load and both bound changes have all landed — the
        // from-only fetch can still be in flight after the state settles.
        awaitLedgerFetches(3)

        val before = listCalls().size
        viewModel.clearFilterDates()
        awaitState { it.filterFromDate == null && it.filterToDate == null && it.transactions.size == 2 }

        // One chip, one ✕, one date-range filter: both bounds reset in a
        // single refetch, never two.
        withTimeout(5_000) {
            while (listCalls().size < before + 1) delay(10)
        }
        assertEquals(before + 1, listCalls().size)
        val last = listCalls().last()
        assertNull(last.query["from_date"])
        assertNull(last.query["to_date"])
        assertFalse(viewModel.uiState.value.filtersActive)
    }

    @Test
    fun `the panel footer's Clear all filters clears only the panel filters leaving the search`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "0.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedCategories(category(1, "Housing", CategoryType.EXPENSE))
        seedRecurringCosts(recurringCost(1, "Rent"))
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "800.00", "2026-08-01", walletId = 1, categoryId = 1, recurringCostId = 1, description = "Rent August"),
            transaction(2, TransactionType.EXPENSE, "6.00", "2026-09-01", walletId = 2, description = "Lunch"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.onFilterWalletChange(1)
        viewModel.onFilterCategoryChange(1)
        viewModel.onFilterFromDateChange("2026-08-01")
        viewModel.onFilterToDateChange("2026-08-31")
        viewModel.onFilterRecurringChange(RecurringFilter(RecurringFilterKind.COST, 1))
        viewModel.onSearchChange("august")
        awaitState { it.searchNeedle == "august" && it.transactions.map { t -> t.id } == listOf(1) }
        // The initial load and all six changes' fetches have landed.
        awaitLedgerFetches(7)

        val before = listCalls().size
        viewModel.clearPanelFilters()
        // The panel filters go, the search box keeps its text: one
        // refetch with the needle alone — the search's own match stays.
        withTimeout(5_000) {
            while (listCalls().size < before + 1) delay(10)
        }
        assertEquals(before + 1, listCalls().size)
        awaitState {
            !it.filtersActive && it.search == "august" && it.searchNeedle == "august" &&
                it.transactions.map { t -> t.id } == listOf(1)
        }
        val last = listCalls().last()
        assertNull(last.query["wallet_id"])
        assertNull(last.query["category_id"])
        assertNull(last.query["from_date"])
        assertNull(last.query["to_date"])
        assertNull(last.query["recurring_cost_id"])
        assertNull(last.query["recurring_income_id"])
        assertEquals("august", last.query["q"])
    }

    @Test
    fun `the filtered line's Clear all removes the panel filters and the search in one refetch`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "0.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "800.00", "2026-08-01", walletId = 1, description = "Rent August"),
            transaction(2, TransactionType.EXPENSE, "6.00", "2026-09-01", walletId = 2, description = "Lunch"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.onFilterWalletChange(1)
        viewModel.onSearchChange("  august ")
        awaitState { it.searchNeedle == "august" && it.transactions.map { t -> t.id } == listOf(1) }
        // The initial load and both changes' fetches have landed.
        awaitLedgerFetches(3)

        val before = listCalls().size
        viewModel.clearFiltersAndSearch()
        // Input and debounced needle go together, back to a fully clean
        // list — one refetch with no filters and no q.
        withTimeout(5_000) {
            while (listCalls().size < before + 1) delay(10)
        }
        assertEquals(before + 1, listCalls().size)
        awaitState {
            it.search.isEmpty() && it.searchNeedle.isEmpty() && !it.filtersActive &&
                it.transactions.map { t -> t.id } == listOf(2, 1)
        }
        val last = listCalls().last()
        assertNull(last.query["wallet_id"])
        assertNull(last.query["q"])
        assertNull(last.query["cursor"])
    }

    @Test
    fun `clearing with nothing set never refetches`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        createViewModel()
        awaitLoaded()

        val before = listCalls().size
        viewModel.clearFilterDates()
        viewModel.clearPanelFilters()
        viewModel.clearFiltersAndSearch()
        delay(100)
        assertEquals(before, listCalls().size)
    }

    @Test
    fun `Clear all cancels a pending search debounce so no late refetch resurrects the needle`() {
        val gateway = RecordingGateway()
        viewModel = TransactionsViewModel(gateway, gateway, gateway, gateway, gateway, gateway, location = location)
        mainRule.dispatcher.scheduler.runCurrent()
        val callsBefore = gateway.transactionCalls

        viewModel.onSearchChange("caffe")
        // The keystroke is still inside the debounce window: Clear all must
        // cancel the pending job, not leave it to fire afterwards.
        viewModel.clearFiltersAndSearch()
        mainRule.dispatcher.scheduler.advanceTimeBy(TransactionsViewModel.SEARCH_DEBOUNCE_MILLIS)
        mainRule.dispatcher.scheduler.runCurrent()

        // The clear's own single refetch is the only request: the stale
        // needle never comes back.
        assertEquals(callsBefore + 1, gateway.transactionCalls)
        assertEquals("", viewModel.uiState.value.search)
        assertEquals("", viewModel.uiState.value.searchNeedle)
        assertNull(gateway.lastFilters.q)
    }

    // --- Export (US 7.3, ticket #28) ---

    @Test
    fun `export carries the current filters and search and maps the file under the server's filename`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "0.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedCategories(category(1, "Housing", CategoryType.EXPENSE))
        seedRecurringCosts(recurringCost(1, "Rent"))
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "800.00", "2026-08-01", walletId = 1, categoryId = 1, recurringCostId = 1, description = "Rent August"),
            transaction(2, TransactionType.EXPENSE, "5.00", "2026-09-01", walletId = 2, description = "Lunch"),
        )
        createViewModel()
        awaitLoaded()

        // The ledger's current filters and search: the export must apply
        // exactly what the list shows — not just the visible page.
        viewModel.onFilterWalletChange(1)
        viewModel.onFilterCategoryChange(1)
        viewModel.onFilterFromDateChange("2026-08-01")
        viewModel.onFilterToDateChange("2026-08-31")
        viewModel.onFilterRecurringChange(RecurringFilter(RecurringFilterKind.COST, 1))
        viewModel.onSearchChange("rent")

        viewModel.export()
        awaitState { it.exportFile != null }

        val export = viewModel.uiState.value.exportFile ?: error("expected an export file")
        assertEquals("budjetame-2026-08-23.xlsx", export.filename)
        // The mapping passes the server's workbook through byte-for-byte.
        assertTrue(export.content.contentEquals(exportFixture()))
        assertNull(viewModel.uiState.value.exportError)
        assertFalse(viewModel.uiState.value.exporting)

        val last = exportCalls().last()
        assertEquals("1", last.query["wallet_id"])
        assertEquals("1", last.query["category_id"])
        assertEquals("2026-08-01", last.query["from_date"])
        assertEquals("2026-08-31", last.query["to_date"])
        assertEquals("1", last.query["recurring_cost_id"])
        assertNull(last.query["recurring_income_id"])
        assertEquals("rent", last.query["q"])
        // The export is the whole matching ledger, never paged.
        assertNull(last.query["limit"])
        assertNull(last.query["cursor"])
    }

    @Test
    fun `an unfiltered export sends no query params`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        createViewModel()
        awaitLoaded()

        viewModel.export()
        awaitState { it.exportFile != null }

        val export = viewModel.uiState.value.exportFile ?: error("expected an export file")
        assertEquals("budjetame-2026-08-23.xlsx", export.filename)
        assertTrue(export.content.contentEquals(exportFixture()))
        assertTrue(exportCalls().single().query.isEmpty())
    }

    @Test
    fun `a failed export surfaces the web's message and the next press can succeed`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        createViewModel()
        awaitLoaded()

        exportStatus = 500
        viewModel.export()
        awaitState { it.exportError != null }
        assertEquals("Could not export transactions.", viewModel.uiState.value.exportError?.english())
        assertNull(viewModel.uiState.value.exportFile)
        assertFalse(viewModel.uiState.value.exporting)

        // A 422 speaks the fields message like every screen's mapping.
        exportStatus = 422
        viewModel.export()
        awaitState { it.exportError?.english() == "Check the fields and try again." }
        assertNull(viewModel.uiState.value.exportFile)

        // The error clears on the next press, and a success lands the file.
        exportStatus = 200
        viewModel.export()
        awaitState { it.exportFile != null }
        assertNull(viewModel.uiState.value.exportError)
        assertEquals(3, exportCalls().size)
    }

    @Test
    fun `a double export press fires one request`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        createViewModel()
        awaitLoaded()

        // The first request's response is held until both presses have been
        // delivered, so the second press deterministically lands while the
        // first export is still in flight.
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.endsWith("/transactions/export") == true) {
                    release.await(5, TimeUnit.SECONDS)
                }
                return route(request)
            }
        }
        viewModel.export()
        viewModel.export()
        release.countDown()
        awaitState { it.exportFile != null }

        // One press, one request: the second press could not fire a
        // concurrent export.
        assertEquals(1, exportCalls().size)
        assertFalse(viewModel.uiState.value.exporting)
    }

    @Test
    fun `the shared file is consumed once and a later press fetches afresh`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        createViewModel()
        awaitLoaded()

        viewModel.export()
        awaitState { it.exportFile != null }
        val first = viewModel.uiState.value.exportFile ?: error("expected an export file")
        assertEquals(1, exportCalls().size)

        // The screen shared the file and reports back: it clears, so the
        // same file can never leave the app twice.
        viewModel.onExportHandled()
        assertNull(viewModel.uiState.value.exportFile)
        assertNull(viewModel.uiState.value.exportError)

        // A later press exports again — a fresh fetch, not the old file.
        viewModel.export()
        awaitState { it.exportFile != null && it.exportFile !== first }
        assertEquals(2, exportCalls().size)
    }

    // --- Empty ledger ---

    @Test
    fun `the truly empty ledger is told apart from a filtered miss`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        createViewModel()
        awaitLoaded()
        assertTrue(viewModel.uiState.value.ledgerEmpty)
        assertEquals("Nothing here yet.", viewModel.uiState.value.emptyMessage?.english())
        assertFalse(viewModel.uiState.value.filtersActive)

        viewModel.onFilterWalletChange(1)
        withTimeout(5_000) {
            while (listCalls().size < 2) delay(10)
        }
        // The ledger-empty truth comes only from unfiltered fetches: the
        // filtered miss stays a filter miss (search bar stays hidden either
        // way until an unfiltered fetch says otherwise).
        assertTrue(viewModel.uiState.value.ledgerEmpty)
        assertEquals("No transactions match these filters.", viewModel.uiState.value.emptyMessage?.english())
        assertTrue(viewModel.uiState.value.filtersActive)
    }

    // --- Errors ---

    @Test
    fun `a load failure shows the error and retry refetches`() = runBlocking {
        listStatus = 500
        createViewModel()
        awaitLoaded()
        assertEquals("Could not load your data.", viewModel.uiState.value.loadError?.english())

        listStatus = 200
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedTransactions(transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1))
        viewModel.retry()
        awaitState { !it.loading && it.transactions.isNotEmpty() }

        assertNull(viewModel.uiState.value.loadError)
        assertEquals(listOf(1), viewModel.uiState.value.transactions.map { it.id })
    }

    @Test
    fun `a failed load-more shows its error never auto-retries and retry resumes paging`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedTransactions(
            *(1..55).map { transaction(it, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1) }.toTypedArray(),
        )
        createViewModel()
        awaitLoaded()
        assertEquals(50, viewModel.uiState.value.transactions.size)

        loadMoreStatus = 500
        viewModel.loadMore()
        awaitState { it.loadMoreError != null }

        assertEquals("Could not load more transactions.", viewModel.uiState.value.loadMoreError?.english())
        assertEquals(50, viewModel.uiState.value.transactions.size)

        // A failed load-more never auto-retries from the same trigger.
        val callCount = listCalls().size
        viewModel.loadMore()
        assertEquals(callCount, listCalls().size)

        loadMoreStatus = 200
        viewModel.retryLoadMore()
        awaitState { it.transactions.size == 55 }

        assertNull(viewModel.uiState.value.loadMoreError)
        assertNull(viewModel.uiState.value.nextCursor)
    }

    @Test
    fun `a failed background refetch keeps the held list on screen`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "0.00"))
        seedTransactions(transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1))
        createViewModel()
        awaitLoaded()

        listStatus = 500
        dataVersion.bump()
        withTimeout(5_000) {
            while (listCalls().size < 2) delay(10)
        }

        // ADR-0002: the held data stays on screen; no error replaces it.
        assertEquals(listOf(1), viewModel.uiState.value.transactions.map { it.id })
        assertNull(viewModel.uiState.value.loadError)
        assertFalse(viewModel.uiState.value.loading)
    }

    // --- Transaction form write path (ticket #20) ---

    @Test
    fun `create an expense sends wallet and category and refetches via the data-version bump`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedCategories(category(1, "Food", CategoryType.EXPENSE))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.onDateChange("2026-08-05")
        viewModel.onWalletChange(1)
        viewModel.onCategoryChange(1)
        viewModel.onDescriptionChange("Lunch")
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.any { t -> t.id == 1 } }

        val create = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertEquals(TransactionType.EXPENSE, create.type)
        assertEquals("5.00", create.amount)
        assertEquals("2026-08-05", create.date)
        assertEquals(1, create.wallet_id)
        assertEquals(1, create.category_id)
        assertNull(create.source_wallet_id)
        assertNull(create.destination_wallet_id)
        assertEquals("Lunch", create.description)
        assertNull(viewModel.uiState.value.savedWarning)
        // The transport bumped the data version after the write, so the
        // ledger refetched in the background (ADR-0002).
        assertTrue(listCalls().size >= 2)
    }

    @Test
    fun `create a transfer sends the legs and never wallet or category`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "100.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedCategories(category(1, "Food", CategoryType.EXPENSE))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.TRANSFER)
        viewModel.onAmountChange("50.00")
        viewModel.onSourceWalletChange(1)
        viewModel.onDestinationWalletChange(2)
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.any { t -> t.type == TransactionType.TRANSFER } }

        val create = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertEquals(TransactionType.TRANSFER, create.type)
        assertEquals(1, create.source_wallet_id)
        assertEquals(2, create.destination_wallet_id)
        assertNull(create.wallet_id)
        assertNull(create.category_id)
    }

    // --- Submit-and-validate (ADR-0009, ticket #51) ---

    @Test
    fun `an invalid save reveals a field error under each wrong field and writes nothing`() = runBlocking {
        createViewModel()
        awaitLoaded()

        // No Wallets exist, so the Expense starts with none; the amount is empty.
        viewModel.openCreate()
        viewModel.submit()

        val modal = viewModel.uiState.value.modal!!
        assertEquals(
            mapOf(
                TransactionFields.AMOUNT to AmountInputMessages.EMPTY.english(),
                TransactionFields.WALLET to "Choose a wallet.",
            ),
            modal.fieldErrors?.english(),
        )
        // Field Errors are never the server banner.
        assertNull(modal.error)
        assertFalse(modal.submitting)
        assertTrue(calls.toList().none { it.method == "POST" && it.path == "/api/transactions" })
    }

    @Test
    fun `an unparseable or non-positive amount gets its own message`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("abc")
        viewModel.submit()
        assertEquals(
            mapOf(TransactionFields.AMOUNT to AmountInputMessages.INVALID),
            viewModel.uiState.value.modal!!.fieldErrors,
        )

        viewModel.onAmountChange("0")
        viewModel.submit()
        assertEquals(
            mapOf(TransactionFields.AMOUNT to AmountInputMessages.NOT_POSITIVE),
            viewModel.uiState.value.modal!!.fieldErrors,
        )
        assertTrue(calls.toList().none { it.method == "POST" && it.path == "/api/transactions" })
    }

    @Test
    fun `field errors stay while typing and the next valid save clears them and writes`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.submit()
        val revealed = mapOf(TransactionFields.AMOUNT to AmountInputMessages.EMPTY)
        assertEquals(revealed, viewModel.uiState.value.modal!!.fieldErrors)

        // Typing the fix never clears or recomputes the error.
        viewModel.onAmountChange("5.00")
        viewModel.onDescriptionChange("Lunch")
        assertEquals(revealed, viewModel.uiState.value.modal!!.fieldErrors)

        viewModel.submit()
        assertEquals(emptyMap<String, String>(), viewModel.uiState.value.modal?.fieldErrors ?: emptyMap<String, String>())
        awaitState { it.modal == null && it.transactions.any { t -> t.id == 1 } }
        val create = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertEquals("5.00", create.amount)
    }

    @Test
    fun `a comma amount saves as its canonical value`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("17,5")
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.any { t -> t.id == 1 } }

        // The wire carries the parsed value, never the typed text.
        val create = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertEquals("17.5", create.amount)
    }

    @Test
    fun `a transfer with the same source and destination flags both legs and writes nothing`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "100.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.TRANSFER)
        viewModel.onAmountChange("10.00")
        viewModel.onSourceWalletChange(1)
        viewModel.onDestinationWalletChange(1)
        viewModel.submit()

        val same = "Source and destination must be different wallets."
        assertEquals(
            mapOf(TransactionFields.SOURCE to same, TransactionFields.DESTINATION to same),
            viewModel.uiState.value.modal!!.fieldErrors?.english(),
        )
        assertTrue(calls.toList().none { it.method == "POST" && it.path == "/api/transactions" })
    }

    @Test
    fun `a transfer missing its legs names each one`() = runBlocking {
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.TRANSFER)
        viewModel.onAmountChange("10.00")
        viewModel.submit()

        assertEquals(
            mapOf(
                TransactionFields.SOURCE to "Choose the source wallet.",
                TransactionFields.DESTINATION to "Choose the destination wallet.",
            ),
            viewModel.uiState.value.modal!!.fieldErrors?.english(),
        )
        assertTrue(calls.toList().none { it.method == "POST" && it.path == "/api/transactions" })
    }

    @Test
    fun `switching an expense on a contact wallet to income keeps the wallet and save flags it`() = runBlocking {
        seedWallets(
            wallet(1, "Marco", WalletType.CONTACT, "0.00"),
            wallet(2, "Cash", WalletType.CASH, "100.00"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.onWalletChange(1)
        viewModel.onTypeChange(TransactionType.INCOME)

        // No silent swap: the user's pick stays until they change it.
        assertEquals(1, viewModel.uiState.value.modal?.walletId)

        viewModel.submit()
        assertEquals(
            mapOf(TransactionFields.WALLET to "Incomes can't be recorded on contact wallets."),
            viewModel.uiState.value.modal!!.fieldErrors?.english(),
        )
        assertTrue(calls.toList().none { it.method == "POST" && it.path == "/api/transactions" })

        viewModel.onWalletChange(2)
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.any { t -> t.id == 1 } }
        val create = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertEquals(TransactionType.INCOME, create.type)
        assertEquals(2, create.wallet_id)
    }

    @Test
    fun `the create draft defaults the date to today in Europe Rome and the first spendable wallet`() = runBlocking {
        seedWallets(
            wallet(1, "Marco", WalletType.CONTACT, "0.00"),
            wallet(2, "Cash", WalletType.CASH, "100.00"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()

        val modal = viewModel.uiState.value.modal
        assertEquals(Dates.toApiDay(Dates.todayInRome()), modal?.date)
        assertEquals(TransactionType.EXPENSE, modal?.type)
        // The default Wallet is the first spendable one — a Contact Wallet
        // never defaults (ADR-0017: an Expense on one is a deliberate pick).
        assertEquals(2, modal?.walletId)
    }

    @Test
    fun `update an expense sends category id null to clear it`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedCategories(category(1, "Food", CategoryType.EXPENSE))
        seedTransactions(transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1, categoryId = 1))
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onAmountChange("6.00")
        viewModel.onCategoryChange(null)
        viewModel.submit()
        awaitState { it.modal == null }

        val patch = call("PATCH", "/api/transactions/1")
        assertTrue(patch.body.contains("\"category_id\":null"))
        val update = json.decodeFromString<TransactionExpenseIncomeUpdateRequest>(patch.body)
        assertNull(update.category_id)
        assertEquals("6.00", update.amount)
    }

    @Test
    fun `update a transfer omits category id entirely`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "100.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedTransactions(
            transaction(1, TransactionType.TRANSFER, "20.00", "2026-08-01", sourceWalletId = 1, destinationWalletId = 2),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onAmountChange("30.00")
        viewModel.submit()
        awaitState { it.modal == null }

        val patch = call("PATCH", "/api/transactions/1")
        assertFalse(patch.body.contains("category_id"))
        val update = json.decodeFromString<TransactionTransferUpdateRequest>(patch.body)
        assertEquals("30.00", update.amount)
    }

    @Test
    fun `one tap deletes at once and the warning flag surfaces`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedTransactions(transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1))
        deleteWarning = true
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onDeleteTap()
        awaitState { it.modal == null && !it.transactions.any { t -> t.id == 1 } }

        assertEquals("Deleted — this made a Cash wallet negative.", viewModel.uiState.value.savedWarning?.english())
        assertEquals(1, calls.toList().count { it.method == "DELETE" && it.path == "/api/transactions/1" })
    }

    @Test
    fun `the deleted row becomes an undo entry and Undo posts exactly that row back`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        val held = transaction(
            9, TransactionType.EXPENSE, "30.00", "2026-07-15",
            walletId = 1, recurringCostId = 3, occurrenceDate = "2026-07-01", description = "Gym",
            latitude = "45.46", longitude = "9.19", placeName = "Palestra", placeId = "p-1",
        )
        seedTransactions(held, transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1))
        val scope = CoroutineScope(mainRule.dispatcher)
        lateinit var stack: UndoStack
        val pushed = mutableListOf<DeletedEntity>()
        createViewModel(undo = UndoSink { pushed += it; stack.pushDeleted(it) })
        stack = UndoStack(scope, System::currentTimeMillis, undoReplayer(transactionsRepository, walletsRepository, recurringCostsRepository, recurringIncomesRepository))
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 9 })
        viewModel.onDeleteTap()
        awaitState { it.modal == null && !it.transactions.any { t -> t.id == 9 } }

        // The row the ledger held when the user deleted it — nothing the
        // delete answered (it answers only the Cash warning).
        assertEquals(listOf<DeletedEntity>(DeletedEntity.Transaction(held)), pushed)
        val entry = stack.state.value.entries.single()
        assertEquals("Gym", entry.deleted.label)

        stack.undo(entry.key)
        withTimeout(5_000) { stack.restored.first { it != null } }
        awaitState { it.transactions.any { t -> t.id == 9 } }

        val undo = json.decodeFromString<TransactionUndoRequest>(call("POST", "/api/transactions/undo").body)
        assertEquals(
            TransactionUndoRequest(
                id = 9, type = TransactionType.EXPENSE, amount = "30.00", date = "2026-07-15",
                wallet_id = 1, recurring_cost_id = 3, occurrence_date = "2026-07-01", description = "Gym",
                latitude = "45.46", longitude = "9.19", place_name = "Palestra", place_id = "p-1",
            ),
            undo,
        )
        assertTrue(stack.state.value.entries.isEmpty())
        assertEquals("2026-07-15", viewModel.uiState.value.transactions.first { it.id == 9 }.date)
        scope.cancel()
    }

    @Test
    fun `a pin-taken undo of a Recurring Cost link shows the server's message and writes nothing else`() = runBlocking {
        assertPinTakenUndo(
            transaction(
                1, TransactionType.EXPENSE, "30.00", "2026-08-03",
                walletId = 1, recurringCostId = 3, occurrenceDate = "2026-08-01",
            ),
            expectedCostPin = 3,
            expectedIncomePin = null,
        )
    }

    @Test
    fun `a pin-taken undo of a Recurring Income link shows the server's message and writes nothing else`() = runBlocking {
        assertPinTakenUndo(
            transaction(
                1, TransactionType.INCOME, "1500.00", "2026-08-03",
                walletId = 1, recurringIncomeId = 4, occurrenceDate = "2026-08-01",
            ),
            expectedCostPin = null,
            expectedIncomePin = 4,
        )
    }

    /** Delete [held], then undo it against the server's pin-taken 422
     * (web ADR-0031, ticket #61): the entry shows the backend's message
     * verbatim, nothing is restored, the row stays deleted, and the undo
     * POST is the only write — the client never re-links elsewhere. */
    private suspend fun assertPinTakenUndo(held: TransactionDto, expectedCostPin: Int?, expectedIncomePin: Int?) {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedTransactions(held)
        undoStatus = 422
        val scope = CoroutineScope(mainRule.dispatcher)
        lateinit var stack: UndoStack
        createViewModel(undo = { stack.pushDeleted(it) })
        stack = UndoStack(scope, System::currentTimeMillis, undoReplayer(transactionsRepository, walletsRepository, recurringCostsRepository, recurringIncomesRepository))
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == held.id })
        viewModel.onDeleteTap()
        awaitState { it.modal == null && !it.transactions.any { t -> t.id == held.id } }
        val callsBeforeUndo = calls.size

        stack.undo(stack.state.value.entries.single().key)
        withTimeout(5_000) { stack.state.first { s -> s.entries.single().error != null } }

        assertEquals(PIN_TAKEN, stack.state.value.entries.single().error?.english())
        assertNull(stack.restored.value)
        assertFalse(transactionStore.any { it.id == held.id })
        assertFalse(viewModel.uiState.value.transactions.any { it.id == held.id })
        val writesAfterUndo = calls.toList().drop(callsBeforeUndo).filter { it.method != "GET" }
        assertEquals(listOf("POST /api/transactions/undo"), writesAfterUndo.map { "${it.method} ${it.path}" })
        val undo = json.decodeFromString<TransactionUndoRequest>(writesAfterUndo.single().body)
        assertEquals(expectedCostPin, undo.recurring_cost_id)
        assertEquals(expectedIncomePin, undo.recurring_income_id)
        assertEquals("2026-08-01", undo.occurrence_date)
        scope.cancel()
    }

    @Test
    fun `create warning flag surfaces as the saved banner`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "10.00"))
        createWarning = true
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("50.00")
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.any { t -> t.id == 1 } }

        assertEquals("Saved — this made a Cash wallet negative.", viewModel.uiState.value.savedWarning?.english())
    }

    /** Submit a valid Expense and return the banner the refusal leaves. */
    private suspend fun bannerAfterRefusal(refusal: String): String {
        createRefusal = refusal
        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.submit()
        awaitState { it.modal?.error != null && it.modal?.submitting == false }
        return viewModel.uiState.value.modal!!.error!!.english().also { viewModel.closeModal() }
    }

    @Test
    fun `a refusal with a known rule code is said from the catalog, not the detail`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        assertEquals(
            "The category is not of this kind of transaction.",
            bannerAfterRefusal(
                """{"detail":"A Category attaches only to Transactions of its Type",""" +
                    """"code":"transaction.category_type","params":{}}""",
            ),
        )
    }

    @Test
    fun `a rule code's params fill its sentence`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        assertEquals(
            "The shares add up to €9.00, not €10.00.",
            bannerAfterRefusal(
                """{"detail":"The Shares must sum exactly to the amount","code":"shared_expense.shares_sum",""" +
                    """"params":{"sum":"9.00","amount":"10.00"}}""",
            ),
        )
    }

    @Test
    fun `an unknown rule code falls back to the detail the server sent`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        assertEquals(
            "A rule this app does not know yet",
            bannerAfterRefusal("""{"detail":"A rule this app does not know yet","code":"future.rule","params":{}}"""),
        )
        // An unknown code whose detail the catalogue knows still says it in the Account's Locale.
        assertEquals(
            "Frozen Wallets are read-only",
            bannerAfterRefusal("""{"detail":"Frozen Wallets are read-only","code":"future.frozen","params":{}}"""),
        )
    }

    @Test
    fun `errors without a code behave as before`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        // A detail the catalogue knows names its rule.
        assertEquals("Frozen Wallets are read-only", bannerAfterRefusal("""{"detail":"Frozen Wallets are read-only"}"""))
        // An unknown detail without a code keeps the generic line.
        assertEquals("Check the fields and try again.", bannerAfterRefusal("""{"detail":"Some new rule"}"""))
        // A schema 422: a list detail and no code.
        assertEquals(
            "Check the fields and try again.",
            bannerAfterRefusal("""{"detail":[{"loc":["body","amount"],"msg":"field required","type":"missing"}]}"""),
        )
    }

    @Test
    fun `create and update failures map through the web's error contract`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        createStatus = 409
        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.submit()
        awaitState { it.modal?.error != null }
        assertEquals("A wallet or category with this name already exists.", viewModel.uiState.value.modal?.error?.english())
        // A server rejection is the banner, never a Field Error.
        assertEquals(emptyMap<String, String>(), viewModel.uiState.value.modal?.fieldErrors)

        createStatus = 422
        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.submit()
        awaitState { it.modal?.error?.english() == "Check the fields and try again." }
        viewModel.closeModal()

        updateStatus = 500
        seedTransactions(transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1))
        dataVersion.bump()
        awaitState { it.transactions.any { t -> t.id == 1 } }
        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onAmountChange("6.00")
        viewModel.submit()
        awaitState { it.modal?.error?.english() == "Could not save the transaction." }
    }

    // --- The Recurring Cost link (web issue #57, ticket #22) ---

    @Test
    fun `creating a linked expense sends the recurring cost id and lands the pin`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedRecurringCosts(recurringCost(1, "Rent", nextUnpaid = "2026-08-01"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        // The picker's definitions ride on the form: opening it fetched them.
        awaitState { it.recurringCosts.isNotEmpty() }
        viewModel.onRecurringCostChange(1)
        viewModel.onAmountChange("800.00")
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.any { t -> t.id == 1 } }

        val create = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertEquals(1, create.recurring_cost_id)
        // The fake pays the cost's oldest Unpaid Occurrence at link time and
        // stores the pin on the row (web issue #57).
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertEquals(1, saved.recurring_cost_id)
        assertEquals("2026-08-01", saved.occurrence_date)
    }

    @Test
    fun `switching a picked expense to income or transfer drops the link`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "100.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedRecurringCosts(recurringCost(1, "Rent"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        awaitState { it.recurringCosts.isNotEmpty() }
        viewModel.onRecurringCostChange(1)
        assertEquals(1, viewModel.uiState.value.modal?.recurringCostId)

        viewModel.onTypeChange(TransactionType.INCOME)
        assertNull(viewModel.uiState.value.modal?.recurringCostId)
        viewModel.onTypeChange(TransactionType.EXPENSE)
        viewModel.onRecurringCostChange(1)
        viewModel.onTypeChange(TransactionType.TRANSFER)
        assertNull(viewModel.uiState.value.modal?.recurringCostId)
    }

    @Test
    fun `an unlinked create never carries the recurring cost key`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.isNotEmpty() }

        val body = call("POST", "/api/transactions").body
        assertFalse(body.contains("recurring_cost_id"))
        val create = json.decodeFromString<TransactionCreateRequest>(body)
        assertNull(create.recurring_cost_id)
    }

    @Test
    fun `editing a linked expense without touching the picker leaves the link and the pin alone`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedRecurringCosts(recurringCost(1, "Rent"))
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "800.00", "2026-08-01", walletId = 1, recurringCostId = 1, occurrenceDate = "2026-08-01"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        // Editing a linked Expense seeds the pick with the stored link.
        assertEquals(1, viewModel.uiState.value.modal?.recurringCostId)
        viewModel.onAmountChange("850.00")
        viewModel.submit()
        awaitState { it.modal == null }

        // The link key is absent: a mere amount edit never reassigns the
        // Occurrence the link pays (web TransactionForm parity).
        val patch = call("PATCH", "/api/transactions/1")
        assertFalse(patch.body.contains("recurring_cost_id"))
        // The saved row lands through the write's own data-version refetch.
        awaitState {
            it.transactions.first { t -> t.id == 1 }.amount == "850.00"
        }
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertEquals(1, saved.recurring_cost_id)
        assertEquals("2026-08-01", saved.occurrence_date)
        assertEquals("850.00", saved.amount)
    }

    @Test
    fun `unlinking an expense sends an explicit null and frees the occurrence`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedRecurringCosts(recurringCost(1, "Rent"))
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "800.00", "2026-08-01", walletId = 1, recurringCostId = 1, occurrenceDate = "2026-08-01"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onRecurringCostChange(null)
        viewModel.submit()
        awaitState { it.modal == null }

        val patch = call("PATCH", "/api/transactions/1")
        val update = json.decodeFromString<TransactionExpenseLinkUpdateRequest>(patch.body)
        assertNull(update.recurring_cost_id)
        assertTrue(patch.body.contains("\"recurring_cost_id\":null"))
        // Unlinking frees the Occurrence: the row's pin is cleared
        // (CONTEXT.md), landing through the write's own refetch.
        awaitState { it.transactions.first { t -> t.id == 1 }.recurring_cost_id == null }
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertNull(saved.recurring_cost_id)
        assertNull(saved.occurrence_date)
    }

    @Test
    fun `relinking an expense pays the newly picked cost's oldest unpaid occurrence`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedRecurringCosts(
            recurringCost(1, "Rent", nextUnpaid = "2026-08-01"),
            recurringCost(2, "Gym", nextUnpaid = "2026-07-15"),
        )
        seedTransactions(
            transaction(1, TransactionType.EXPENSE, "800.00", "2026-08-01", walletId = 1, recurringCostId = 1, occurrenceDate = "2026-08-01"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onRecurringCostChange(2)
        viewModel.submit()
        awaitState { it.modal == null }

        val patch = call("PATCH", "/api/transactions/1")
        val update = json.decodeFromString<TransactionExpenseLinkUpdateRequest>(patch.body)
        assertEquals(2, update.recurring_cost_id)
        // The link pays the new cost's oldest Unpaid Occurrence at link
        // time; the row lands through the write's own refetch.
        awaitState { it.transactions.first { t -> t.id == 1 }.recurring_cost_id == 2 }
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertEquals(2, saved.recurring_cost_id)
        assertEquals("2026-07-15", saved.occurrence_date)
    }

    @Test
    fun `a definition created on the recurring tab reaches the open expense form`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        assertEquals(emptyList<RecurringCostDto>(), viewModel.uiState.value.recurringCosts)

        // A write elsewhere (the Recurring tab creating a definition) bumps
        // the data version; the background reload refreshes the picker too.
        seedRecurringCosts(recurringCost(1, "Rent"))
        dataVersion.bump()
        awaitState { it.recurringCosts.any { cost -> cost.name == "Rent" } }
    }

    // --- The Recurring Income link (web issue #61, ticket #23) ---

    @Test
    fun `creating a linked income sends the recurring income id and lands the pin`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedRecurringIncomes(recurringIncome(1, "Salary", nextUnpaid = "2026-08-01"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.INCOME)
        // The picker's definitions ride on the form: opening it fetched them.
        awaitState { it.recurringIncomes.isNotEmpty() }
        viewModel.onRecurringIncomeChange(1)
        viewModel.onAmountChange("2500.00")
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.any { t -> t.id == 1 } }

        val create = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertEquals(TransactionType.INCOME, create.type)
        assertEquals(1, create.recurring_income_id)
        assertNull(create.recurring_cost_id)
        // The fake pays the income's oldest Unpaid Occurrence at link time and
        // stores the pin on the row (web issue #61).
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertEquals(1, saved.recurring_income_id)
        assertEquals("2026-08-01", saved.occurrence_date)
    }

    @Test
    fun `switching a picked income to expense or transfer drops the link`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "100.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedRecurringIncomes(recurringIncome(1, "Salary"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.INCOME)
        awaitState { it.recurringIncomes.isNotEmpty() }
        viewModel.onRecurringIncomeChange(1)
        assertEquals(1, viewModel.uiState.value.modal?.recurringIncomeId)

        viewModel.onTypeChange(TransactionType.EXPENSE)
        assertNull(viewModel.uiState.value.modal?.recurringIncomeId)
        viewModel.onTypeChange(TransactionType.INCOME)
        viewModel.onRecurringIncomeChange(1)
        viewModel.onTypeChange(TransactionType.TRANSFER)
        assertNull(viewModel.uiState.value.modal?.recurringIncomeId)
    }

    @Test
    fun `an unlinked create never carries the recurring income key`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.INCOME)
        viewModel.onAmountChange("5.00")
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.isNotEmpty() }

        // An unlinked Income sends neither link key: the backend rejects the
        // cost key on an Income, and an absent income key means no link.
        val body = call("POST", "/api/transactions").body
        assertFalse(body.contains("recurring_income_id"))
        assertFalse(body.contains("recurring_cost_id"))
        val create = json.decodeFromString<TransactionCreateRequest>(body)
        assertNull(create.recurring_income_id)
        assertNull(create.recurring_cost_id)
    }

    @Test
    fun `editing a linked income without touching the picker leaves the link and the pin alone`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedRecurringIncomes(recurringIncome(1, "Salary"))
        seedTransactions(
            transaction(
                1, TransactionType.INCOME, "2500.00", "2026-08-01", walletId = 1,
                recurringIncomeId = 1, occurrenceDate = "2026-08-01",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        // Editing a linked Income seeds the pick with the stored link.
        assertEquals(1, viewModel.uiState.value.modal?.recurringIncomeId)
        viewModel.onAmountChange("2600.00")
        viewModel.submit()
        awaitState { it.modal == null }

        // The link key is absent: a mere amount edit never reassigns the
        // Occurrence the link pays (web TransactionForm parity).
        val patch = call("PATCH", "/api/transactions/1")
        assertFalse(patch.body.contains("recurring_income_id"))
        // The saved row lands through the write's own data-version refetch.
        awaitState {
            it.transactions.first { t -> t.id == 1 }.amount == "2600.00"
        }
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertEquals(1, saved.recurring_income_id)
        assertEquals("2026-08-01", saved.occurrence_date)
        assertEquals("2600.00", saved.amount)
    }

    @Test
    fun `unlinking an income sends an explicit null and frees the occurrence`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedRecurringIncomes(recurringIncome(1, "Salary"))
        seedTransactions(
            transaction(
                1, TransactionType.INCOME, "2500.00", "2026-08-01", walletId = 1,
                recurringIncomeId = 1, occurrenceDate = "2026-08-01",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onRecurringIncomeChange(null)
        viewModel.submit()
        awaitState { it.modal == null }

        val patch = call("PATCH", "/api/transactions/1")
        val update = json.decodeFromString<TransactionIncomeLinkUpdateRequest>(patch.body)
        assertNull(update.recurring_income_id)
        assertTrue(patch.body.contains("\"recurring_income_id\":null"))
        // Unlinking frees the Occurrence: the row's pin is cleared
        // (CONTEXT.md), landing through the write's own refetch.
        awaitState { it.transactions.first { t -> t.id == 1 }.recurring_income_id == null }
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertNull(saved.recurring_income_id)
        assertNull(saved.occurrence_date)
    }

    @Test
    fun `relinking an income pays the newly picked income's oldest unpaid occurrence`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedRecurringIncomes(
            recurringIncome(1, "Salary", nextUnpaid = "2026-08-01"),
            recurringIncome(2, "Freelance", nextUnpaid = "2026-07-15"),
        )
        seedTransactions(
            transaction(
                1, TransactionType.INCOME, "2500.00", "2026-08-01", walletId = 1,
                recurringIncomeId = 1, occurrenceDate = "2026-08-01",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onRecurringIncomeChange(2)
        viewModel.submit()
        awaitState { it.modal == null }

        val patch = call("PATCH", "/api/transactions/1")
        val update = json.decodeFromString<TransactionIncomeLinkUpdateRequest>(patch.body)
        assertEquals(2, update.recurring_income_id)
        // The link pays the new income's oldest Unpaid Occurrence at link
        // time; the row lands through the write's own refetch.
        awaitState { it.transactions.first { t -> t.id == 1 }.recurring_income_id == 2 }
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertEquals(2, saved.recurring_income_id)
        assertEquals("2026-07-15", saved.occurrence_date)
    }

    @Test
    fun `a definition created on the recurring tab reaches the open income form`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.INCOME)
        assertEquals(emptyList<RecurringIncomeDto>(), viewModel.uiState.value.recurringIncomes)

        // A write elsewhere (the Recurring tab creating a definition) bumps
        // the data version; the background reload refreshes the picker too.
        seedRecurringIncomes(recurringIncome(1, "Salary"))
        dataVersion.bump()
        awaitState { it.recurringIncomes.any { income -> income.name == "Salary" } }
    }

    // --- The Transfer's matching-direction recurring link (web issue #99 /
    // ADR-0027, ticket #47) ---

    @Test
    fun `creating a transfer from a contact wallet sends the recurring income link and lands the pin`() = runBlocking {
        seedWallets(
            wallet(1, "Chiara", WalletType.CONTACT, "300.00"),
            wallet(2, "Checking", WalletType.CHECKING, "100.00"),
        )
        seedRecurringIncomes(recurringIncome(1, "Chiara 300", nextUnpaid = "2026-08-01"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.TRANSFER)
        // The picker's definitions ride on the form: opening it fetched them.
        awaitState { it.recurringIncomes.isNotEmpty() }
        viewModel.onSourceWalletChange(1)
        viewModel.onDestinationWalletChange(2)
        viewModel.onRecurringIncomeChange(1)
        viewModel.onAmountChange("300.00")
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.any { t -> t.type == TransactionType.TRANSFER } }

        val create = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertEquals(TransactionType.TRANSFER, create.type)
        assertEquals(1, create.source_wallet_id)
        assertEquals(2, create.destination_wallet_id)
        // Money in from a Contact Wallet receives a Recurring Income: the
        // income key rides, the cost key and category never do (ADR-0027).
        assertEquals(1, create.recurring_income_id)
        assertNull(create.recurring_cost_id)
        assertNull(create.category_id)
        assertFalse(call("POST", "/api/transactions").body.contains("recurring_cost_id"))
        // The fake pays the income's oldest Unpaid Occurrence at link time
        // and stores the pin on the row (web issue #99).
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertEquals(1, saved.recurring_income_id)
        assertEquals("2026-08-01", saved.occurrence_date)
    }

    @Test
    fun `creating a transfer to a contact wallet sends the recurring cost link and lands the pin`() = runBlocking {
        seedWallets(
            wallet(1, "Checking", WalletType.CHECKING, "100.00"),
            wallet(2, "Marco", WalletType.CONTACT, "0.00"),
        )
        seedRecurringCosts(recurringCost(1, "Rent to Marco", nextUnpaid = "2026-08-01"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.TRANSFER)
        awaitState { it.recurringCosts.isNotEmpty() }
        viewModel.onSourceWalletChange(1)
        viewModel.onDestinationWalletChange(2)
        viewModel.onRecurringCostChange(1)
        viewModel.onAmountChange("300.00")
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.any { t -> t.type == TransactionType.TRANSFER } }

        val create = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertEquals(TransactionType.TRANSFER, create.type)
        assertEquals(1, create.source_wallet_id)
        assertEquals(2, create.destination_wallet_id)
        // Money out to a Contact Wallet pays a Recurring Cost: the cost key
        // rides, the income key never does (ADR-0027).
        assertEquals(1, create.recurring_cost_id)
        assertNull(create.recurring_income_id)
        assertFalse(call("POST", "/api/transactions").body.contains("recurring_income_id"))
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertEquals(1, saved.recurring_cost_id)
        assertEquals("2026-08-01", saved.occurrence_date)
    }

    @Test
    fun `a transfer whose pair stops qualifying never sends a stale link pick`() = runBlocking {
        seedWallets(
            wallet(1, "Chiara", WalletType.CONTACT, "300.00"),
            wallet(2, "Cash", WalletType.CASH, "100.00"),
            wallet(3, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        seedRecurringIncomes(recurringIncome(1, "Chiara 300"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.TRANSFER)
        awaitState { it.recurringIncomes.isNotEmpty() }
        // Chiara → Card qualifies (money in from a Contact): pick an income.
        viewModel.onSourceWalletChange(1)
        viewModel.onDestinationWalletChange(3)
        viewModel.onRecurringIncomeChange(1)
        viewModel.onAmountChange("300.00")
        // Swap the source to an own Wallet: Cash → Card no longer qualifies,
        // the picker hides, and the stale pick must not ride along (the
        // payload sends null for a side that does not qualify, web parity).
        viewModel.onSourceWalletChange(2)
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.any { t -> t.type == TransactionType.TRANSFER } }

        val body = call("POST", "/api/transactions").body
        assertFalse(body.contains("recurring_income_id"))
        assertFalse(body.contains("recurring_cost_id"))
        val create = json.decodeFromString<TransactionCreateRequest>(body)
        assertNull(create.recurring_income_id)
        assertNull(create.recurring_cost_id)
    }

    @Test
    fun `editing a linked transfer without touching the picker leaves the link and the pin alone`() = runBlocking {
        seedWallets(
            wallet(1, "Chiara", WalletType.CONTACT, "300.00"),
            wallet(2, "Checking", WalletType.CHECKING, "100.00"),
        )
        seedRecurringIncomes(recurringIncome(1, "Chiara 300"))
        seedTransactions(
            transaction(
                1, TransactionType.TRANSFER, "300.00", "2026-08-01",
                sourceWalletId = 1, destinationWalletId = 2,
                recurringIncomeId = 1, occurrenceDate = "2026-08-01",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        // Editing a linked Transfer seeds the pick with the stored link.
        assertEquals(1, viewModel.uiState.value.modal?.recurringIncomeId)
        viewModel.onAmountChange("310.00")
        viewModel.submit()
        awaitState { it.modal == null }

        // The link keys are absent: a mere amount edit never reassigns the
        // Occurrence the link pays (web TransactionForm parity).
        val patch = call("PATCH", "/api/transactions/1")
        assertFalse(patch.body.contains("recurring_income_id"))
        assertFalse(patch.body.contains("recurring_cost_id"))
        // The saved row lands through the write's own data-version refetch,
        // link and pin intact, legs untouched.
        awaitState { it.transactions.first { t -> t.id == 1 }.amount == "310.00" }
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertEquals(1, saved.recurring_income_id)
        assertEquals("2026-08-01", saved.occurrence_date)
        assertEquals(1, saved.source_wallet_id)
        assertEquals(2, saved.destination_wallet_id)
    }

    @Test
    fun `unlinking a transfer from a contact wallet sends an explicit null and frees the occurrence`() = runBlocking {
        seedWallets(
            wallet(1, "Chiara", WalletType.CONTACT, "300.00"),
            wallet(2, "Checking", WalletType.CHECKING, "100.00"),
        )
        seedRecurringIncomes(recurringIncome(1, "Chiara 300"))
        seedTransactions(
            transaction(
                1, TransactionType.TRANSFER, "300.00", "2026-08-01",
                sourceWalletId = 1, destinationWalletId = 2,
                recurringIncomeId = 1, occurrenceDate = "2026-08-01",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onRecurringIncomeChange(null)
        viewModel.submit()
        awaitState { it.modal == null }

        val patch = call("PATCH", "/api/transactions/1")
        val update = json.decodeFromString<TransactionTransferIncomeLinkUpdateRequest>(patch.body)
        assertNull(update.recurring_income_id)
        assertTrue(patch.body.contains("\"recurring_income_id\":null"))
        assertFalse(patch.body.contains("recurring_cost_id"))
        // Unlinking frees the Occurrence: the row's pin is cleared
        // (CONTEXT.md), landing through the write's own refetch.
        awaitState { it.transactions.first { t -> t.id == 1 }.recurring_income_id == null }
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertNull(saved.recurring_income_id)
        assertNull(saved.occurrence_date)
    }

    @Test
    fun `relinking a transfer pays the newly picked income's oldest unpaid occurrence`() = runBlocking {
        seedWallets(
            wallet(1, "Chiara", WalletType.CONTACT, "300.00"),
            wallet(2, "Checking", WalletType.CHECKING, "100.00"),
        )
        seedRecurringIncomes(
            recurringIncome(1, "Chiara 300", nextUnpaid = "2026-08-01"),
            recurringIncome(2, "Freelance", nextUnpaid = "2026-07-15"),
        )
        seedTransactions(
            transaction(
                1, TransactionType.TRANSFER, "300.00", "2026-08-01",
                sourceWalletId = 1, destinationWalletId = 2,
                recurringIncomeId = 1, occurrenceDate = "2026-08-01",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onRecurringIncomeChange(2)
        viewModel.submit()
        awaitState { it.modal == null }

        val patch = call("PATCH", "/api/transactions/1")
        val update = json.decodeFromString<TransactionTransferIncomeLinkUpdateRequest>(patch.body)
        assertEquals(2, update.recurring_income_id)
        // The link pays the newly picked income's oldest Unpaid Occurrence
        // at link time; the row lands through the write's own refetch.
        awaitState { it.transactions.first { t -> t.id == 1 }.recurring_income_id == 2 }
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertEquals(2, saved.recurring_income_id)
        assertEquals("2026-07-15", saved.occurrence_date)
    }

    @Test
    fun `unlinking and relinking a transfer to a contact wallet uses the recurring cost key`() = runBlocking {
        seedWallets(
            wallet(1, "Checking", WalletType.CHECKING, "100.00"),
            wallet(2, "Marco", WalletType.CONTACT, "0.00"),
        )
        seedRecurringCosts(
            recurringCost(1, "Rent to Marco", nextUnpaid = "2026-08-01"),
            recurringCost(2, "Support", nextUnpaid = "2026-07-15"),
        )
        seedTransactions(
            transaction(
                1, TransactionType.TRANSFER, "300.00", "2026-08-01",
                sourceWalletId = 1, destinationWalletId = 2,
                recurringCostId = 1, occurrenceDate = "2026-08-01",
            ),
        )
        createViewModel()
        awaitLoaded()

        // Unlink: the explicit null rides the cost key, freeing the pin.
        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onRecurringCostChange(null)
        viewModel.submit()
        awaitState { it.modal == null }

        var patch = call("PATCH", "/api/transactions/1")
        var update = json.decodeFromString<TransactionTransferCostLinkUpdateRequest>(patch.body)
        assertNull(update.recurring_cost_id)
        assertTrue(patch.body.contains("\"recurring_cost_id\":null"))
        assertFalse(patch.body.contains("recurring_income_id"))
        awaitState { it.transactions.first { t -> t.id == 1 }.recurring_cost_id == null }
        var saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertNull(saved.recurring_cost_id)
        assertNull(saved.occurrence_date)

        // Relink to another cost: the value rides the cost key and pays the
        // new cost's oldest Unpaid Occurrence at link time.
        viewModel.openEdit(saved)
        viewModel.onRecurringCostChange(2)
        viewModel.submit()
        awaitState { it.modal == null }

        patch = lastCall("PATCH", "/api/transactions/1")
        update = json.decodeFromString<TransactionTransferCostLinkUpdateRequest>(patch.body)
        assertEquals(2, update.recurring_cost_id)
        awaitState { it.transactions.first { t -> t.id == 1 }.recurring_cost_id == 2 }
        saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertEquals(2, saved.recurring_cost_id)
        assertEquals("2026-07-15", saved.occurrence_date)
    }

    @Test
    fun `a transfer linked to a recurring income passes the definition ledger filter`() = runBlocking {
        // The read path follows the link columns whatever the Transaction's
        // type (web issue #99): a linked Transfer flows through the
        // definition's ledger filter without special-casing.
        seedWallets(
            wallet(1, "Chiara", WalletType.CONTACT, "300.00"),
            wallet(2, "Checking", WalletType.CHECKING, "100.00"),
        )
        seedTransactions(
            transaction(
                1, TransactionType.TRANSFER, "300.00", "2026-08-01",
                sourceWalletId = 1, destinationWalletId = 2,
                recurringIncomeId = 5, occurrenceDate = "2026-08-01",
            ),
            transaction(2, TransactionType.EXPENSE, "5.00", "2026-08-02", walletId = 2),
        )
        createViewModel()
        awaitLoaded()
        assertEquals(listOf(2, 1), viewModel.uiState.value.transactions.map { it.id })

        viewModel.onFilterRecurringChange(RecurringFilter(RecurringFilterKind.INCOME, 5))
        awaitState { it.transactions.map { t -> t.id } == listOf(1) }

        val last = listCalls().last()
        assertEquals("5", last.query["recurring_income_id"])
        val row = viewModel.uiState.value.transactions.first()
        assertEquals(TransactionType.TRANSFER, row.type)
        assertEquals("2026-08-01", row.occurrence_date)
    }

    // --- Inline entity creation (ADR-0013/0014, ticket #21) ---

    @Test
    fun `a wallet created from the expense wallet field is real selects and the draft survives`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.onDescriptionChange("Lunch")
        viewModel.onWalletAdd(WalletFieldTarget.WALLET)
        val opened = viewModel.uiState.value.walletCreate
        assertNotNull(opened)
        // An Expense's Wallet field may create any type — Contact included —
        // so nothing is locked (null, like the web's unrestricted modal).
        assertNull(opened?.allowedTypes)

        viewModel.onWalletCreateNameChange("Marco")
        viewModel.onWalletCreateTypeChange(WalletType.CONTACT)
        viewModel.submitWalletCreate()
        awaitState { it.walletCreate == null && it.wallets.any { w -> w.name == "Marco" } }

        val create = json.decodeFromString<WalletCreateRequest>(call("POST", "/api/wallets").body)
        assertEquals("Marco", create.name)
        assertEquals(WalletType.CONTACT, create.type)
        assertEquals("0.00", create.opening_balance)
        // Real at once: the Wallet is selectable in the open form, whose
        // draft is untouched — nothing was sent to the ledger yet.
        val state = viewModel.uiState.value
        assertEquals(2, state.modal?.walletId)
        assertEquals("5.00", state.modal?.amount)
        assertEquals("Lunch", state.modal?.description)
        assertTrue(calls.toList().none { it.method == "POST" && it.path == "/api/transactions" })

        // The form submits immediately against the fresh Wallet.
        viewModel.submit()
        awaitState { it.modal == null && it.transactions.any { t -> t.id == 1 } }
        val saved = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertEquals(2, saved.wallet_id)
    }

    @Test
    fun `a wallet created from a transfer's From field selects into From only`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "100.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.TRANSFER)
        viewModel.onAmountChange("10.00")
        viewModel.onWalletAdd(WalletFieldTarget.SOURCE)
        assertNotNull(viewModel.uiState.value.walletCreate)
        // A Transfer's From/To may create a Contact Wallet: nothing locked.
        assertNull(viewModel.uiState.value.walletCreate?.allowedTypes)

        viewModel.onWalletCreateNameChange("Marco")
        viewModel.submitWalletCreate()
        awaitState { it.walletCreate == null && it.modal?.sourceWalletId == 3 }

        val state = viewModel.uiState.value
        // Only the From field auto-selects; To keeps its pick.
        assertEquals(3, state.modal?.sourceWalletId)
        assertEquals(2, state.modal?.destinationWalletId)
        assertEquals("10.00", state.modal?.amount)
    }

    @Test
    fun `a wallet created from a transfer's To field selects into To only`() = runBlocking {
        seedWallets(
            wallet(1, "Cash", WalletType.CASH, "100.00"),
            wallet(2, "Card", WalletType.CREDIT_CARD, "0.00"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.TRANSFER)
        viewModel.onAmountChange("10.00")
        viewModel.onWalletAdd(WalletFieldTarget.DESTINATION)
        viewModel.onWalletCreateNameChange("Marco")
        viewModel.submitWalletCreate()
        awaitState { it.walletCreate == null && it.modal?.destinationWalletId == 3 }

        // Only the To field auto-selects; From keeps its pick — and the two
        // stay distinct, so the form can submit immediately.
        val state = viewModel.uiState.value
        assertEquals(1, state.modal?.sourceWalletId)
        assertEquals(3, state.modal?.destinationWalletId)
    }

    @Test
    fun `an income's wallet sentinel locks contact out of the create form`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onWalletAdd(WalletFieldTarget.WALLET)
        assertNull(viewModel.uiState.value.walletCreate?.allowedTypes)
        viewModel.cancelWalletCreate()
        // Cancelling only the inline form: the draft's Wallet pick survives.
        assertEquals(1, viewModel.uiState.value.modal?.walletId)
        assertNull(viewModel.uiState.value.walletCreate)

        viewModel.onTypeChange(TransactionType.INCOME)
        viewModel.onWalletAdd(WalletFieldTarget.WALLET)
        assertEquals(NON_CONTACT_WALLET_TYPES, viewModel.uiState.value.walletCreate?.allowedTypes)
        assertFalse(WalletType.CONTACT in viewModel.uiState.value.walletCreate!!.allowedTypes!!)
    }

    @Test
    fun `a category created from an expense form is locked to expense and auto-selects`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.onCategoryAdd()
        val opened = viewModel.uiState.value.categoryCreate
        assertNotNull(opened)
        assertEquals(CategoryType.EXPENSE, opened?.lockedType)

        viewModel.onCategoryCreateNameChange("Groceries")
        viewModel.onCategoryCreateIconChange("🛒")
        viewModel.onCategoryCreateColorChange("#10b981")
        viewModel.submitCategoryCreate()
        awaitState { it.categoryCreate == null && it.categories.any { c -> c.name == "Groceries" } }

        val create = json.decodeFromString<CategoryCreateRequest>(call("POST", "/api/categories").body)
        assertEquals("Groceries", create.name)
        assertEquals(CategoryType.EXPENSE, create.type)
        assertEquals("🛒", create.icon)
        assertEquals("#10b981", create.color)
        // The open form now carries the fresh Category; the draft survives.
        val state = viewModel.uiState.value
        assertEquals(1, state.modal?.categoryId)
        assertEquals("5.00", state.modal?.amount)
        assertTrue(calls.toList().none { it.method == "POST" && it.path == "/api/transactions" })

        viewModel.submit()
        awaitState { it.modal == null && it.transactions.any { t -> t.id == 1 } }
        val saved = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertEquals(1, saved.category_id)
    }

    @Test
    fun `an income's category sentinel locks to income`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onTypeChange(TransactionType.INCOME)
        viewModel.onCategoryAdd()
        val create = viewModel.uiState.value.categoryCreate
        assertNotNull(create)
        assertEquals(CategoryType.INCOME, create?.lockedType)
        assertEquals(CategoryType.INCOME, create?.modal?.type)
    }

    @Test
    fun `an inline create failure stays in the create form and the draft survives`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedCategories(category(1, "Food", CategoryType.EXPENSE))
        createViewModel()
        awaitLoaded()

        walletCreateStatus = 409
        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.onWalletAdd(WalletFieldTarget.WALLET)
        viewModel.onWalletCreateNameChange("Cash")
        viewModel.submitWalletCreate()
        awaitState { it.walletCreate?.modal?.error != null }
        assertEquals("A wallet with this name already exists.", viewModel.uiState.value.walletCreate?.modal?.error?.english())
        assertFalse(viewModel.uiState.value.walletCreate!!.modal.submitting)
        // The outer Transaction draft is untouched and still open.
        assertEquals("5.00", viewModel.uiState.value.modal?.amount)
        assertEquals(1, viewModel.uiState.value.modal?.walletId)

        viewModel.cancelWalletCreate()
        categoryCreateStatus = 409
        viewModel.onCategoryAdd()
        viewModel.onCategoryCreateNameChange("Food")
        viewModel.submitCategoryCreate()
        awaitState { it.categoryCreate?.modal?.error != null }
        assertEquals("A category with this name already exists.", viewModel.uiState.value.categoryCreate?.modal?.error?.english())
        assertEquals("5.00", viewModel.uiState.value.modal?.amount)
    }

    @Test
    fun `saving the inline wallet form with a blank name and a bad opening balance reveals both and creates nothing`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.onWalletAdd(WalletFieldTarget.WALLET)
        viewModel.onWalletCreateOpeningBalanceChange("-5")
        viewModel.submitWalletCreate()

        assertTrue(calls.toList().none { it.method == "POST" && it.path == "/api/wallets" })
        val create = viewModel.uiState.value.walletCreate!!
        assertEquals(
            mapOf(
                WalletFields.NAME to "Enter a name",
                WalletFields.OPENING_BALANCE to AmountInputMessages.NOT_POSITIVE.english(),
            ),
            create.modal.fieldErrors?.english(),
        )
        assertNull(create.modal.error)
        // The Transaction draft beneath is untouched and judged separately.
        assertEquals("5.00", viewModel.uiState.value.modal?.amount)
        assertEquals(emptyMap<String, String>(), viewModel.uiState.value.modal?.fieldErrors)

        // Typing keeps the errors; the next valid Save clears them and
        // creates with the tolerant parser's canonical opening balance.
        viewModel.onWalletCreateNameChange("Savings")
        viewModel.onWalletCreateOpeningBalanceChange("17,5")
        assertEquals(2, viewModel.uiState.value.walletCreate!!.modal.fieldErrors.size)
        viewModel.submitWalletCreate()
        awaitState { it.walletCreate == null && it.modal?.walletId == 2 }
        val request = json.decodeFromString<WalletCreateRequest>(call("POST", "/api/wallets").body)
        assertEquals("17.5", request.opening_balance)
    }

    @Test
    fun `saving the inline category form with a blank name reveals Enter a name and creates nothing`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.onCategoryAdd()
        viewModel.onCategoryCreateNameChange("  ")
        viewModel.submitCategoryCreate()

        assertTrue(calls.toList().none { it.method == "POST" && it.path == "/api/categories" })
        val create = viewModel.uiState.value.categoryCreate!!
        assertEquals(mapOf(CategoryFields.NAME to "Enter a name"), create.modal.fieldErrors?.english())
        assertNull(create.modal.error)
        // The Transaction draft beneath is untouched and judged separately.
        assertEquals("5.00", viewModel.uiState.value.modal?.amount)
        assertEquals(emptyMap<String, String>(), viewModel.uiState.value.modal?.fieldErrors)

        // Typing keeps the error; the next valid Save clears it and creates.
        viewModel.onCategoryCreateNameChange("Groceries")
        assertEquals(
            mapOf(CategoryFields.NAME to "Enter a name"),
            viewModel.uiState.value.categoryCreate!!.modal.fieldErrors?.english(),
        )
        viewModel.submitCategoryCreate()
        awaitState { it.categoryCreate == null && it.modal?.categoryId == 1 }
    }

    @Test
    fun `a category can be created inline while editing an uncategorized expense`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedTransactions(transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1))
        createViewModel()
        awaitLoaded()

        // The Category field stays live while editing (web parity); the
        // Wallet fields freeze, so only a Category can be created inline.
        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onCategoryAdd()
        val create = viewModel.uiState.value.categoryCreate
        assertNotNull(create)
        assertEquals(CategoryType.EXPENSE, create?.lockedType)

        viewModel.onCategoryCreateNameChange("Groceries")
        viewModel.submitCategoryCreate()
        awaitState { it.categoryCreate == null && it.modal?.categoryId == 1 }

        // The edit draft survives: the amount and wallet are untouched, the
        // fresh Category rides on the update.
        val state = viewModel.uiState.value
        assertEquals(1, state.modal?.editing?.id)
        assertEquals("5.00", state.modal?.amount)
        assertEquals(1, state.modal?.categoryId)
        viewModel.submit()
        awaitState { it.modal == null }
        val patch = json.decodeFromString<TransactionExpenseIncomeUpdateRequest>(
            call("PATCH", "/api/transactions/1").body,
        )
        assertEquals(1, patch.category_id)
    }

    // --- Location and Place (ticket #29) ---

    @Test
    fun `editing seeds the location and its Place from the row`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedTransactions(
            transaction(
                1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1,
                latitude = "41.9028", longitude = "12.4964",
                placeName = "Esselunga", placeId = "ChIJabc",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })

        val modal = viewModel.uiState.value.modal
        assertEquals(LatLng(41.9028, 12.4964), modal?.location)
        assertEquals(Place("Esselunga", "ChIJabc"), modal?.place)
    }

    @Test
    fun `a located edit sends the four keys and a removed location clears them with explicit nulls`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedTransactions(
            transaction(
                1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1,
                latitude = "41.9028", longitude = "12.4964",
                placeName = "Esselunga", placeId = "ChIJabc",
            ),
        )
        createViewModel()
        awaitLoaded()

        // An untouched save keeps the location: the patch carries the four
        // keys as values.
        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.submit()
        awaitState { it.modal == null }
        var patch = call("PATCH", "/api/transactions/1").body
        assertTrue(patch.contains("\"latitude\":\"41.9028\""))
        assertTrue(patch.contains("\"longitude\":\"12.4964\""))
        assertTrue(patch.contains("\"place_name\":\"Esselunga\""))
        assertTrue(patch.contains("\"place_id\":\"ChIJabc\""))
        assertEquals(
            transactionStore.first { it.id == 1 }.let { t ->
                Triple(t.latitude, t.longitude, t.place_id)
            },
            Triple("41.9028", "12.4964", "ChIJabc"),
        )

        // Removing the location clears the Place with it (ADR-0005): the
        // next patch carries explicit nulls — the backend applies a present
        // key even when null.
        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onRemoveLocation()
        viewModel.submit()
        awaitState { it.modal == null }
        patch = lastCall("PATCH", "/api/transactions/1").body
        assertTrue(patch.contains("\"latitude\":null"))
        assertTrue(patch.contains("\"longitude\":null"))
        assertTrue(patch.contains("\"place_name\":null"))
        assertTrue(patch.contains("\"place_id\":null"))
        assertNull(transactionStore.first { it.id == 1 }.latitude)
        assertNull(transactionStore.first { it.id == 1 }.place_name)
    }

    @Test
    fun `a map pick carrying a Place sets it and a coordinates-only pick clears it`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedTransactions(
            transaction(
                1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1,
                latitude = "41.9028", longitude = "12.4964",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        // A search pick: name and place_id land together (ADR-0005).
        viewModel.onLocationPick(LatLng(41.9001, 12.5001), Place("Colosseo", "ChIJxyz"))
        viewModel.submit()
        awaitState { it.modal == null }
        var patch = call("PATCH", "/api/transactions/1").body
        assertTrue(patch.contains("\"latitude\":\"41.9001\""))
        assertTrue(patch.contains("\"place_name\":\"Colosseo\""))

        // A bare-map coordinates-only pick (the free picker's tap) clears
        // the stored Place: the name must always match the coordinates.
        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onLocationPick(LatLng(41.8999, 12.4999), null)
        viewModel.submit()
        awaitState { it.modal == null }
        patch = lastCall("PATCH", "/api/transactions/1").body
        assertTrue(patch.contains("\"latitude\":\"41.8999\""))
        assertTrue(patch.contains("\"place_name\":null"))
        assertTrue(patch.contains("\"place_id\":null"))
    }

    @Test
    fun `a create with a picked place carries the four keys`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.onLocationPick(LatLng(41.9028, 12.4964), Place("Esselunga", "ChIJabc"))
        viewModel.submit()
        awaitState { it.modal == null }

        val create = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertEquals("41.9028", create.latitude)
        assertEquals("12.4964", create.longitude)
        assertEquals("Esselunga", create.place_name)
        assertEquals("ChIJabc", create.place_id)
        // The write round-trips: the ledger's fresh row carries the keys.
        // The write bump's background refetch (ADR-0002) brings the row
        // into the held list with the location keys echoed.
        awaitState { it.transactions.any { t -> t.id == 1 } }
        val saved = viewModel.uiState.value.transactions.first { it.id == 1 }
        assertEquals("41.9028", saved.latitude)
        assertEquals("Esselunga", saved.place_name)
    }

    @Test
    fun `a place in the row without coordinates never reaches the wire`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        // A Place without coordinates is outside the model (CONTEXT.md); a
        // legacy row that somehow carries one is edited as locationless —
        // the form seeds the name but shows no location — and the wire
        // guard clears the place keys with the location's nulls.
        seedTransactions(
            transaction(
                1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1,
                placeName = "Ghost", placeId = "ChIJghost",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        assertNull(viewModel.uiState.value.modal?.location)
        assertEquals(Place("Ghost", "ChIJghost"), viewModel.uiState.value.modal?.place)
        viewModel.submit()
        awaitState { it.modal == null }
        val patch = call("PATCH", "/api/transactions/1").body
        assertTrue(patch.contains("\"latitude\":null"))
        assertTrue(patch.contains("\"place_name\":null"))
    }

    @Test
    fun `a locationless create never carries the location keys`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.submit()
        awaitState { it.modal == null }

        val body = call("POST", "/api/transactions").body
        assertFalse(body.contains("latitude"))
        assertFalse(body.contains("longitude"))
        assertFalse(body.contains("place_name"))
        assertFalse(body.contains("place_id"))
    }

    @Test
    fun `the gps prefill is gone - a fresh create form never prefills the location`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        location.granted = true
        location.position = LatLng(41.9028, 12.4964)
        createViewModel()
        awaitLoaded()

        // The GPS prefill was removed (web issue #25 parity): a fresh form
        // opens with no location — a location lands only through the
        // explicit Use-my-location / map / Remove actions, and the device
        // is never read without one.
        viewModel.openCreate()
        assertNull(viewModel.uiState.value.modal?.location)
        assertEquals(0, location.fetchCount)
    }

    @Test
    fun `use my location attaches the coordinates and clears a stored Place`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        location.granted = true
        location.position = LatLng(41.9028, 12.4964)
        seedTransactions(
            transaction(
                1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1,
                latitude = "41.9001", longitude = "12.5001",
                placeName = "Colosseo", placeId = "ChIJxyz",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onUseMyLocation()
        awaitState {
            it.modal?.location == LatLng(41.9028, 12.4964) && it.modal?.locating == false
        }
        // GPS is coordinates-only (ADR-0005): the stored Place clears.
        assertNull(viewModel.uiState.value.modal?.place)
        assertNull(viewModel.uiState.value.modal?.gpsError)
        // A save now carries the GPS fix and no place keys.
        viewModel.submit()
        awaitState { it.modal == null }
        val patch = call("PATCH", "/api/transactions/1").body
        assertTrue(patch.contains("\"latitude\":\"41.9028\""))
        assertTrue(patch.contains("\"place_name\":null"))
    }

    @Test
    fun `a denied or failing gps pick shows the web's message and keeps the location`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        location.granted = false
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onUseMyLocation()
        // The permission prompt goes up through the screen bridge; while it
        // is pending the button reads Locating… (locating=true).
        awaitState { it.modal?.requestingLocationPermission == true }
        assertTrue(viewModel.uiState.value.modal?.locating == true)
        viewModel.onLocationPermissionResult(false)
        awaitState { it.modal?.requestingLocationPermission == false }

        val modal = viewModel.uiState.value.modal
        assertNull(modal?.location)
        assertFalse(modal?.locating == true)
        assertEquals(TransactionsViewModel.GPS_ERROR_TEXT, modal?.gpsError)
    }

    @Test
    fun `a granted gps pick attaches the position without a second prompt`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        location.granted = false
        location.position = LatLng(41.9, 12.4)
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onUseMyLocation()
        awaitState { it.modal?.requestingLocationPermission == true }
        viewModel.onLocationPermissionResult(true)
        awaitState { it.modal?.location == LatLng(41.9, 12.4) }
        assertNull(viewModel.uiState.value.modal?.gpsError)
        assertEquals(1, location.fetchCount)
    }

    @Test
    fun `a save without a location never asks for permission and saves locationless`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        location.granted = false
        createViewModel()
        awaitLoaded()

        // The save-time permission prompt was removed: saving a transaction
        // with no location never raises the platform prompt and never reads
        // the device — the permission dialog only ever follows an explicit
        // Use-my-location tap.
        viewModel.openCreate()
        viewModel.onAmountChange("5.00")
        viewModel.submit()
        awaitState { it.modal == null }

        // The save went through without ever raising the permission flag,
        // and the device position was never read.
        assertEquals(0, location.fetchCount)
        val create = json.decodeFromString<TransactionCreateRequest>(call("POST", "/api/transactions").body)
        assertNull(create.latitude)
        assertNull(create.longitude)
    }


    @Test
    fun `an edit never prefills and never asks on save`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        location.granted = true
        location.position = LatLng(41.9028, 12.4964)
        seedTransactions(transaction(1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1))
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        assertNull(viewModel.uiState.value.modal?.location)
        viewModel.onAmountChange("6.00")
        viewModel.submit()
        awaitState { it.modal == null }
        // No GPS fetch happened at all — location keys clear explicitly.
        assertEquals(0, location.fetchCount)
        assertTrue(call("PATCH", "/api/transactions/1").body.contains("\"latitude\":null"))
    }

    @Test
    fun `removing a location on an edit only clears this row - the next form opens locationless`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        location.granted = true
        location.position = LatLng(41.9028, 12.4964)
        seedTransactions(
            transaction(
                1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1,
                latitude = "41.9001", longitude = "12.5001",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onRemoveLocation()
        viewModel.closeModal()
        // With the prefill gone there is no session state to opt out of: a
        // fresh form opens locationless, and the device is never read.
        viewModel.openCreate()
        assertNull(viewModel.uiState.value.modal?.location)
        assertEquals(0, location.fetchCount)
    }

    @Test
    fun `the picker opens and cancels without touching the location`() = runBlocking {
        seedWallets(wallet(1, "Cash", WalletType.CASH, "100.00"))
        seedTransactions(
            transaction(
                1, TransactionType.EXPENSE, "5.00", "2026-08-01", walletId = 1,
                latitude = "41.9001", longitude = "12.5001",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == 1 })
        viewModel.onOpenLocationPicker()
        assertTrue(viewModel.uiState.value.modal?.showingPicker == true)
        viewModel.onLocationPickerCancel()
        val modal = viewModel.uiState.value.modal
        assertFalse(modal?.showingPicker == true)
        assertEquals(LatLng(41.9001, 12.5001), modal?.location)
    }

    /** A stub quintuple gateway for the pure-timing debounce test: the seam
     * tests drive the real repositories; this one only counts fetches. */
    private class RecordingGateway : TransactionGateway, WalletGateway, CategoryGateway,
        RecurringCostGateway, RecurringIncomeGateway, DraftTransactionGateway {
        var transactionCalls = 0
            private set
        var lastFilters = TransactionFilters()
            private set

        override suspend fun fetchPage(
            filters: TransactionFilters,
            cursor: String?,
            limit: Int,
        ): TransactionPageDto {
            transactionCalls++
            lastFilters = filters
            return TransactionPageDto(emptyList(), null)
        }

        override suspend fun fetchWallets(): List<WalletDto> = emptyList()

        override suspend fun fetchDrafts(): List<DraftTransactionDto> = emptyList()

        override suspend fun approve(id: Int, edited: TransactionDraft?): TransactionDto =
            error("unused in the debounce test")

        override suspend fun discard(id: Int) = error("unused in the debounce test")

        override suspend fun fetchCategories(): List<CategoryDto> = emptyList()

        override suspend fun fetchRecurringCosts(includeFrozen: Boolean): List<RecurringCostDto> = emptyList()

        override suspend fun fetchRecurringIncomes(includeFrozen: Boolean): List<RecurringIncomeDto> = emptyList()

        override suspend fun createWallet(name: String, type: WalletType, openingBalance: String): WalletDto =
            error("unused in the debounce test")

        override suspend fun renameWallet(id: Int, name: String): WalletDto =
            error("unused in the debounce test")

        override suspend fun freezeWallet(id: Int) = error("unused in the debounce test")

        override suspend fun unfreezeWallet(id: Int): WalletDto = error("unused in the debounce test")
        override suspend fun deleteWallet(id: Int): WalletDto = error("unused")
        override suspend fun undoWalletDelete(row: WalletDto): WalletDto = error("unused")

        override suspend fun createCategory(name: String, type: CategoryType, icon: String, color: String): CategoryDto =
            error("unused in the debounce test")

        override suspend fun updateCategory(id: Int, name: String, icon: String, color: String): CategoryDto =
            error("unused in the debounce test")

        override suspend fun mergeCategory(id: Int, targetId: Int): CategoryDto =
            error("unused in the debounce test")

        override suspend fun deleteCategory(id: Int) = error("unused in the debounce test")

        override suspend fun createRecurringCost(draft: RecurringCostDraft): RecurringCostDto =
            error("unused in the debounce test")

        override suspend fun updateRecurringCost(id: Int, draft: RecurringCostDraft): RecurringCostDto =
            error("unused in the debounce test")

        override suspend fun freezeRecurringCost(id: Int): RecurringCostDto =
            error("unused in the debounce test")

        override suspend fun unfreezeRecurringCost(id: Int): RecurringCostDto =
            error("unused in the debounce test")
        override suspend fun deleteRecurringCost(id: Int): RecurringCostDto = error("unused")
        override suspend fun undoRecurringCostDelete(row: RecurringCostDto): RecurringCostDto = error("unused")

        override suspend fun createRecurringIncome(draft: RecurringIncomeDraft): RecurringIncomeDto =
            error("unused in the debounce test")

        override suspend fun updateRecurringIncome(id: Int, draft: RecurringIncomeDraft): RecurringIncomeDto =
            error("unused in the debounce test")

        override suspend fun freezeRecurringIncome(id: Int): RecurringIncomeDto =
            error("unused in the debounce test")

        override suspend fun unfreezeRecurringIncome(id: Int): RecurringIncomeDto =
            error("unused in the debounce test")
        override suspend fun deleteRecurringIncome(id: Int): RecurringIncomeDto = error("unused")
        override suspend fun undoRecurringIncomeDelete(row: RecurringIncomeDto): RecurringIncomeDto = error("unused")

        override suspend fun fetchOccurrences(id: Int): List<RecurringOccurrenceDto> =
            error("unused in the debounce test")

        override suspend fun setOccurrenceSkipped(
            id: Int,
            occurrenceDate: String,
            skipped: Boolean,
        ): List<RecurringOccurrenceDto> = error("unused in the debounce test")

        override suspend fun createTransaction(draft: TransactionDraft): TransactionDto =
            error("unused in the debounce test")

        override suspend fun updateTransaction(id: Int, draft: TransactionDraft): TransactionDto =
            error("unused in the debounce test")

        override suspend fun deleteTransaction(id: Int): TransactionDeleteResultDto =
            error("unused in the debounce test")

        override suspend fun undoTransaction(row: TransactionDto): TransactionDto = error("unused")

        override suspend fun export(filters: TransactionFilters): ExportFile =
            error("unused in the debounce test")
    }
}
