package com.budjetame.android.ui.transactions

import androidx.lifecycle.viewModelScope
import com.budjetame.android.MainDispatcherRule
import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.CategoryApi
import com.budjetame.android.data.api.CategoryDto
import com.budjetame.android.data.api.CategoryType
import com.budjetame.android.data.api.DraftTransactionApi
import com.budjetame.android.data.api.DraftTransactionDto
import com.budjetame.android.data.api.RecurringCostApi
import com.budjetame.android.data.api.RecurringIncomeApi
import com.budjetame.android.data.api.TransactionApi
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionPageDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletApi
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.api.WalletType
import com.budjetame.android.data.category.ApiCategoryRepository
import com.budjetame.android.data.drafttransaction.ApiDraftTransactionRepository
import com.budjetame.android.data.location.DeviceLocation
import com.budjetame.android.data.recurringcost.ApiRecurringCostRepository
import com.budjetame.android.data.recurringincome.ApiRecurringIncomeRepository
import com.budjetame.android.data.transaction.ApiTransactionRepository
import com.budjetame.android.data.transaction.LatLng
import com.budjetame.android.data.wallet.ApiWalletRepository
import com.budjetame.android.ui.common.english
import java.math.BigDecimal
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * "Split with others" on a new Expense (issue #90, web #153), tested at
 * the HTTP seam like the rest of the ledger: the TransactionsViewModel runs
 * against the real repositories and a MockWebServer whose dispatcher fakes
 * the ledger resources and `POST /shared-expenses`. The fake runs the
 * server's equal split (floored to the cent, leftover cents one each, me
 * first, then the Contact Wallets in the order sent) and writes my Expense
 * plus one Share Transfer per Contact Wallet, so the ledger the form leaves
 * behind is what the server would hold.
 */
class SharedExpenseViewModelTest {

    @get:Rule
    val mainRule = MainDispatcherRule()

    private data class RecordedCall(val method: String, val path: String, val body: String)

    private lateinit var server: MockWebServer
    private lateinit var viewModel: TransactionsViewModel

    private val transactionStore = mutableListOf<TransactionDto>()
    private val walletStore = mutableListOf<WalletDto>()
    private val categoryStore = mutableListOf<CategoryDto>()
    private val draftStore = mutableListOf<DraftTransactionDto>()
    private val calls = ConcurrentLinkedQueue<RecordedCall>()

    /** A 422 body the Shared Expense create answers instead, when set. */
    private var sharedExpenseRefusal: String? = null

    /** The Cash-negative flag the Shared Expense create answers. */
    private var sharedExpenseWarning = false

    private val json = Json { ignoreUnknownKeys = true }

    private class NoLocation : DeviceLocation {
        override fun permissionGranted(): Boolean = false
        override suspend fun currentPosition(): LatLng? = null
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = route(request)
        }
        walletStore += listOf(
            wallet(1, "Card", WalletType.CHECKING, "500.00"),
            wallet(2, "Cash", WalletType.CASH, "5.00"),
            wallet(3, "Old card", WalletType.CHECKING, "0.00", frozen = true),
            wallet(11, "Marco", WalletType.CONTACT),
            wallet(12, "Chicca", WalletType.CONTACT),
            wallet(13, "Gone", WalletType.CONTACT, frozen = true),
            wallet(14, "Luca", WalletType.CONTACT),
            wallet(15, "Anna", WalletType.CONTACT),
            wallet(16, "Bea", WalletType.CONTACT),
            wallet(17, "Carlo", WalletType.CONTACT),
        )
        categoryStore += CategoryDto(
            id = 7, name = "Food", type = CategoryType.EXPENSE, color = "#ff0000", created_at = "2026-08-01T10:00:00Z",
        )
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        server.shutdown()
    }

    private fun createViewModel() {
        val client = ApiClient(server.url("/api/").toString()) { null }
        viewModel = TransactionsViewModel(
            transactions = ApiTransactionRepository(client.create(TransactionApi::class.java)),
            wallets = ApiWalletRepository(client.create(WalletApi::class.java)),
            categories = ApiCategoryRepository(client.create(CategoryApi::class.java)),
            recurringCosts = ApiRecurringCostRepository(client.create(RecurringCostApi::class.java)),
            recurringIncomes = ApiRecurringIncomeRepository(client.create(RecurringIncomeApi::class.java)),
            drafts = ApiDraftTransactionRepository(client.create(DraftTransactionApi::class.java)),
            searchDebounceMillis = 0,
            location = NoLocation(),
        )
    }

    // --- The fake backend ---

    @Synchronized
    private fun route(request: RecordedRequest): MockResponse {
        val method = request.method ?: "GET"
        val path = request.requestUrl?.encodedPath ?: request.path.orEmpty()
        val body = request.body.readUtf8()
        calls.add(RecordedCall(method, path, body))
        return when {
            method == "GET" && path == "/api/wallets" -> jsonResponse(200, json.encodeToString(walletStore.toList()))
            method == "GET" && path == "/api/categories" -> jsonResponse(200, json.encodeToString(categoryStore.toList()))
            method == "GET" && path == "/api/recurring-costs" -> jsonResponse(200, "[]")
            method == "GET" && path == "/api/recurring-incomes" -> jsonResponse(200, "[]")
            method == "GET" && path == "/api/draft-transactions" -> jsonResponse(200, json.encodeToString(draftStore.toList()))
            method == "GET" && path == "/api/transactions" -> jsonResponse(
                200,
                json.encodeToString(TransactionPageDto(transactionStore.sortedByDescending { it.id }, null)),
            )
            method == "POST" && path == "/api/shared-expenses" -> createSharedExpense(body)
            else -> MockResponse().setResponseCode(404)
        }
    }

    /** The server's equal split (services/shared_expenses.py): me first
     * when included, then the Contact Wallets in the order sent. */
    private fun createSharedExpense(body: String): MockResponse {
        sharedExpenseRefusal?.let { return jsonResponse(422, it) }
        val fields = json.parseToJsonElement(body).jsonObject
        val amountCents = BigDecimal(fields.getValue("amount").jsonPrimitive.content).movePointRight(2).toInt()
        val contacts = fields.getValue("contact_wallet_ids").jsonArray.map { it.jsonPrimitive.int }
        val includeMe = fields["include_me"]?.jsonPrimitive?.boolean ?: true
        val walletId = fields.getValue("wallet_id").jsonPrimitive.int
        val people = contacts.size + if (includeMe) 1 else 0
        val base = amountCents / people
        val rest = amountCents % people
        val shares = List(people) { index -> base + if (index < rest) 1 else 0 }
        val date = fields.getValue("date").jsonPrimitive.content
        val description = fields["description"]?.jsonPrimitive?.contentOrNull
        val written = mutableListOf<TransactionDto>()
        var nextId = (transactionStore.maxOfOrNull { it.id } ?: 100) + 1
        var shareIndex = 0
        if (includeMe) {
            written += TransactionDto(
                id = nextId++,
                type = TransactionType.EXPENSE,
                amount = cents(shares[shareIndex++]),
                date = date,
                wallet_id = walletId,
                category_id = fields["category_id"]?.jsonPrimitive?.contentOrNull?.toInt(),
                description = description,
                warning = sharedExpenseWarning,
                created_at = "2026-12-04T10:00:00Z",
            )
        }
        contacts.forEach { contact ->
            written += TransactionDto(
                id = nextId++,
                type = TransactionType.TRANSFER,
                amount = cents(shares[shareIndex++]),
                date = date,
                source_wallet_id = walletId,
                destination_wallet_id = contact,
                description = description,
                is_share = true,
                warning = sharedExpenseWarning,
                created_at = "2026-12-04T10:00:00Z",
            )
        }
        transactionStore += written
        return jsonResponse(
            201,
            """{"transactions":${json.encodeToString(written.toList())},"warning":$sharedExpenseWarning}""",
        )
    }

    private fun cents(value: Int): String = BigDecimal(value).movePointLeft(2).toPlainString()

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    // --- Fixtures and waits ---

    private fun wallet(
        id: Int,
        name: String,
        type: WalletType,
        balance: String = "0.00",
        frozen: Boolean = false,
    ) = WalletDto(id, name, type, balance, frozen, "2026-08-01T10:00:00Z")

    private suspend fun awaitState(predicate: (TransactionsViewModel.UiState) -> Boolean) {
        withTimeout(5_000) { viewModel.uiState.first(predicate) }
    }

    private suspend fun loaded() {
        createViewModel()
        awaitState { !it.loading && it.wallets.isNotEmpty() }
    }

    private fun sharedExpenseBodies(): List<JsonObject> = calls.toList()
        .filter { it.method == "POST" && it.path == "/api/shared-expenses" }
        .map { json.parseToJsonElement(it.body).jsonObject }

    private val modal get() = viewModel.uiState.value.modal!!

    private val split get() = viewModel.uiState.value.splitView!!

    // --- The switch ---

    @Test
    fun `the switch is offered on a new Expense only, and picking another type turns it off`() = runBlocking {
        loaded()
        viewModel.openCreate()
        assertTrue(modal.splitOffered)

        viewModel.onSplitToggle()
        assertNotNull(modal.split)

        viewModel.onTypeChange(TransactionType.INCOME)
        assertNull(modal.split)
        assertFalse(modal.splitOffered)
        viewModel.onTypeChange(TransactionType.TRANSFER)
        assertFalse(modal.splitOffered)
        viewModel.onTypeChange(TransactionType.EXPENSE)
        assertTrue(modal.splitOffered)
        assertNull("picking Expense again does not turn it back on", modal.split)
    }

    @Test
    fun `the switch is never offered while editing a Transaction or completing a Draft`() = runBlocking {
        transactionStore += TransactionDto(
            id = 5, type = TransactionType.EXPENSE, amount = "9.00", date = "2026-12-01",
            wallet_id = 1, created_at = "2026-12-01T10:00:00Z",
        )
        draftStore += DraftTransactionDto(
            id = 8, type = TransactionType.EXPENSE, amount = null, date = "2026-12-01",
            wallet_id = 1, created_at = "2026-12-01T10:00:00Z",
        )
        createViewModel()
        awaitState { !it.loading && it.transactions.isNotEmpty() && it.drafts.isNotEmpty() }

        viewModel.openEdit(viewModel.uiState.value.transactions.single())
        assertFalse(modal.splitOffered)
        viewModel.onSplitToggle()
        assertNull(modal.split)

        viewModel.closeModal()
        viewModel.editDraft(viewModel.uiState.value.drafts.single())
        assertFalse(modal.splitOffered)
        viewModel.onSplitToggle()
        assertNull(modal.split)
    }

    @Test
    fun `what was typed survives toggling, and the paying Wallet is one of my own active Wallets`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.onAmountChange("12,50")
        viewModel.onDescriptionChange("Pizza")
        viewModel.onWalletChange(11) // an Expense on a Contact Wallet

        viewModel.onSplitToggle()
        assertEquals("12,50", modal.amount)
        assertEquals("Pizza", modal.description)
        assertEquals("a Contact Wallet never pays: the first own Wallet does", 1, modal.walletId)
        assertEquals(listOf(1, 2), split.payingWallets.map { it.id })

        viewModel.onWalletChange(2)
        viewModel.onSplitToggle()
        assertNull(modal.split)
        assertEquals("12,50", modal.amount)
        assertEquals(2, modal.walletId)
    }

    // --- People and the equal split ---

    @Test
    fun `suggestions are up to five, the Contact Wallets shared with lately first, then wallet order`() = runBlocking {
        // A Share Transfer to Luca, an Expense Carlo paid, and a hand-typed
        // Transfer to Marco (no sharing): Carlo is the latest.
        transactionStore += listOf(
            TransactionDto(id = 1, type = TransactionType.TRANSFER, amount = "5.00", date = "2026-11-01",
                source_wallet_id = 1, destination_wallet_id = 14, is_share = true, created_at = "x"),
            TransactionDto(id = 2, type = TransactionType.EXPENSE, amount = "8.00", date = "2026-11-20",
                wallet_id = 17, created_at = "x"),
            TransactionDto(id = 3, type = TransactionType.TRANSFER, amount = "5.00", date = "2026-11-25",
                source_wallet_id = 1, destination_wallet_id = 11, created_at = "x"),
        )
        createViewModel()
        awaitState { !it.loading && it.transactions.size == 3 }
        viewModel.openCreate()
        viewModel.onSplitToggle()

        assertEquals(
            "frozen Gone is never offered",
            listOf("Carlo", "Luca", "Marco", "Chicca", "Anna"),
            split.suggestions.map { it.name },
        )

        viewModel.onSplitAdd(17)
        assertEquals(listOf("Luca", "Marco", "Chicca", "Anna", "Bea"), split.suggestions.map { it.name })
    }

    @Test
    fun `a search by name adds the first match, clears the query and keeps chips in wallet order`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.onSplitToggle()

        viewModel.onSplitQueryChange("CA")
        assertEquals(listOf("Chicca", "Luca", "Carlo"), split.matches.map { it.name })
        viewModel.onSplitAddFirstMatch()
        assertEquals("", modal.split!!.query)

        viewModel.onSplitQueryChange("ar")
        assertEquals("Chicca is in already", listOf("Marco", "Carlo"), split.matches.map { it.name })
        viewModel.onSplitAdd(11)

        assertEquals("form order is wallet order, not add order", listOf("Marco", "Chicca"), split.people.map { it.wallet.name })

        viewModel.onSplitRemove(12)
        assertEquals(listOf("Marco"), split.people.map { it.wallet.name })

        viewModel.onSplitQueryChange("zzz")
        assertTrue(split.matches.isEmpty())
    }

    @Test
    fun `the equal split is floored to the cent with the leftover cents one each, me first`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.onSplitToggle()
        viewModel.onAmountChange("10")
        viewModel.onSplitAdd(14) // Luca
        viewModel.onSplitAdd(11) // Marco

        assertEquals(BigDecimal("3.34"), split.myShare)
        assertEquals(listOf("Marco" to BigDecimal("3.33"), "Luca" to BigDecimal("3.33")), split.people.map { it.wallet.name to it.share })

        viewModel.onAmountChange("0,05")
        assertEquals(BigDecimal("0.02"), split.myShare)
        assertEquals(listOf(BigDecimal("0.02"), BigDecimal("0.01")), split.people.map { it.share })

        viewModel.onSplitIncludeMeChange(false)
        assertNull(split.myShare)
        assertEquals(listOf(BigDecimal("0.03"), BigDecimal("0.02")), split.people.map { it.share })

        viewModel.onAmountChange("0.01")
        assertEquals("too small: no Shares shown", listOf(null, null), split.people.map { it.share })
    }

    // --- Save ---

    @Test
    fun `save posts the Shared Expense and the ledger then holds my Expense and a Transfer to each`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.onDateChange("2026-12-04")
        viewModel.onSplitToggle()
        viewModel.onAmountChange("10")
        viewModel.onDescriptionChange("  Dinner ")
        viewModel.onCategoryChange(7)
        viewModel.onSplitAdd(14)
        viewModel.onSplitAdd(11)
        viewModel.submit()

        awaitState { it.modal == null && it.transactions.size == 3 }
        assertEquals(
            json.parseToJsonElement(
                """{"date":"2026-12-04","amount":"10","description":"Dinner","wallet_id":1,"category_id":7,
                   "contact_wallet_ids":[11,14],"include_me":true}""",
            ),
            sharedExpenseBodies().single(),
        )
        val rows = viewModel.uiState.value.transactions.sortedBy { it.id }
        assertEquals(listOf(TransactionType.EXPENSE, TransactionType.TRANSFER, TransactionType.TRANSFER), rows.map { it.type })
        assertEquals(listOf("3.34", "3.33", "3.33"), rows.map { it.amount })
        assertEquals(listOf(null, 11, 14), rows.map { it.destination_wallet_id })
        assertNull(viewModel.uiState.value.savedWarning)
    }

    @Test
    fun `without me no Category is sent and only the Transfers are written`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.onSplitToggle()
        viewModel.onAmountChange("9")
        viewModel.onCategoryChange(7)
        viewModel.onSplitIncludeMeChange(false)
        viewModel.onSplitAdd(12)
        viewModel.submit()

        awaitState { it.modal == null && it.transactions.size == 1 }
        val body = sharedExpenseBodies().single()
        assertFalse(body.containsKey("category_id"))
        assertEquals(false, body.getValue("include_me").jsonPrimitive.boolean)
        assertEquals(JsonArray(listOf(Json.parseToJsonElement("12"))), body.getValue("contact_wallet_ids"))
        assertEquals(TransactionType.TRANSFER, viewModel.uiState.value.transactions.single().type)
    }

    @Test
    fun `a Shared Expense that made a Cash wallet negative says so after Save`() = runBlocking {
        sharedExpenseWarning = true
        loaded()
        viewModel.openCreate()
        viewModel.onSplitToggle()
        viewModel.onWalletChange(2)
        viewModel.onAmountChange("20")
        viewModel.onSplitAdd(11)
        viewModel.submit()

        awaitState { it.modal == null }
        assertEquals("Saved — this made a Cash wallet negative.", viewModel.uiState.value.savedWarning?.english())
    }

    // --- Field Errors and refusals ---

    @Test
    fun `no one added, an amount too small and no paying Wallet are Field Errors and nothing is sent`() = runBlocking {
        walletStore.removeAll { it.type != WalletType.CONTACT }
        loaded()
        viewModel.openCreate()
        viewModel.onSplitToggle()
        viewModel.onAmountChange("0.01")
        viewModel.submit()

        assertEquals(
            mapOf(
                TransactionFields.WALLET to "Choose a wallet.",
                TransactionFields.PEOPLE to "Add at least one contact.",
            ),
            modal.fieldErrors.english(),
        )

        viewModel.onSplitAdd(11)
        viewModel.submit()
        assertEquals(
            mapOf(
                TransactionFields.AMOUNT to "The amount is too small to give everyone a cent.",
                TransactionFields.WALLET to "Choose a wallet.",
            ),
            modal.fieldErrors.english(),
        )
        assertTrue(sharedExpenseBodies().isEmpty())
    }

    @Test
    fun `a rule the server refuses is said by its code in the form banner`() = runBlocking {
        sharedExpenseRefusal =
            """{"detail":"The paying Wallet must be one of your own, not a Contact Wallet","code":"paying_wallet.contact","params":{}}"""
        loaded()
        viewModel.openCreate()
        viewModel.onSplitToggle()
        viewModel.onAmountChange("20")
        viewModel.onSplitAdd(11)
        viewModel.submit()

        awaitState { it.modal?.submitting == false && it.modal.error != null }
        assertEquals(
            "The wallet you paid with must be one of your own, not a Contact wallet.",
            modal.error?.english(),
        )
        assertNotNull("the form stays open", modal.split)
    }
}
