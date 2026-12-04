package com.budjetame.android.ui.transactions

import androidx.lifecycle.viewModelScope
import com.budjetame.android.MainDispatcherRule
import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.CategoryApi
import com.budjetame.android.data.api.CategoryDto
import com.budjetame.android.data.api.CategoryType
import com.budjetame.android.data.api.DataVersionClock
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
import com.budjetame.android.data.transaction.SharedExpenseDraft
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

    /** This test's own data version (ADR-0002): a late write of another
     * test bumps the app's one, never this. */
    private val dataVersion = DataVersionClock()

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
        val client = ApiClient(server.url("/api/").toString(), dataVersion) { null }
        viewModel = TransactionsViewModel(
            dataVersion = dataVersion,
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
        val date = fields.getValue("date").jsonPrimitive.content
        val description = fields["description"]?.jsonPrimitive?.contentOrNull
        val written = mutableListOf<TransactionDto>()
        var nextId = (transactionStore.maxOfOrNull { it.id } ?: 100) + 1
        // A Contact Wallet paid (#91): one Expense of my Share on it.
        fields["paid_by_wallet_id"]?.jsonPrimitive?.int?.let { payer ->
            written += TransactionDto(
                id = nextId,
                type = TransactionType.EXPENSE,
                amount = cents(amountCents),
                date = date,
                wallet_id = payer,
                category_id = fields["category_id"]?.jsonPrimitive?.contentOrNull?.toInt(),
                description = description,
                created_at = "2026-12-04T10:00:00Z",
            )
            transactionStore += written
            return jsonResponse(201, """{"transactions":${json.encodeToString(written.toList())},"warning":false}""")
        }
        val contacts = fields.getValue("contact_wallet_ids").jsonArray.map { it.jsonPrimitive.int }
        val walletId = fields.getValue("wallet_id").jsonPrimitive.int
        // Typed Shares (#91): taken as typed, I am in exactly when my_share is sent.
        val typed = fields["contact_shares"]?.jsonArray?.map {
            BigDecimal(it.jsonPrimitive.content).movePointRight(2).toInt()
        }
        val mine = fields["my_share"]?.jsonPrimitive?.contentOrNull?.let { BigDecimal(it).movePointRight(2).toInt() }
        val includeMe = if (typed != null) mine != null else fields["include_me"]?.jsonPrimitive?.boolean ?: true
        val people = contacts.size + if (includeMe) 1 else 0
        val shares = if (typed != null) {
            listOfNotNull(mine) + typed
        } else {
            val base = amountCents / people
            val rest = amountCents % people
            List(people) { index -> base + if (index < rest) 1 else 0 }
        }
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

    private val sharedExpense get() = viewModel.uiState.value.sharedExpenseView!!

    // --- The switch ---

    @Test
    fun `the switch is offered on a new Expense only, and picking another type turns it off`() = runBlocking {
        loaded()
        viewModel.openCreate()
        assertTrue(modal.sharedExpenseOffered)

        viewModel.sharedExpense.onToggle()
        assertNotNull(modal.sharedExpense)

        viewModel.onTypeChange(TransactionType.INCOME)
        assertNull(modal.sharedExpense)
        assertFalse(modal.sharedExpenseOffered)
        viewModel.onTypeChange(TransactionType.TRANSFER)
        assertFalse(modal.sharedExpenseOffered)
        viewModel.onTypeChange(TransactionType.EXPENSE)
        assertTrue(modal.sharedExpenseOffered)
        assertNull("picking Expense again does not turn it back on", modal.sharedExpense)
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
        assertFalse(modal.sharedExpenseOffered)
        viewModel.sharedExpense.onToggle()
        assertNull(modal.sharedExpense)

        viewModel.closeModal()
        viewModel.editDraft(viewModel.uiState.value.drafts.single())
        assertFalse(modal.sharedExpenseOffered)
        viewModel.sharedExpense.onToggle()
        assertNull(modal.sharedExpense)
    }

    @Test
    fun `what was typed survives toggling, and the paying Wallet is one of my own active Wallets`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.onAmountChange("12,50")
        viewModel.onDescriptionChange("Pizza")
        viewModel.onWalletChange(11) // an Expense on a Contact Wallet

        viewModel.sharedExpense.onToggle()
        assertEquals("12,50", modal.amount)
        assertEquals("Pizza", modal.description)
        assertEquals("a Contact Wallet never pays: the first own Wallet does", 1, modal.walletId)
        assertEquals(listOf(1, 2), sharedExpense.payingWallets.map { it.id })

        viewModel.onWalletChange(2)
        viewModel.sharedExpense.onToggle()
        assertNull(modal.sharedExpense)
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
        viewModel.sharedExpense.onToggle()

        assertEquals(
            "frozen Gone is never offered",
            listOf("Carlo", "Luca", "Marco", "Chicca", "Anna"),
            sharedExpense.suggestions.map { it.name },
        )

        viewModel.sharedExpense.onAdd(17)
        assertEquals(listOf("Luca", "Marco", "Chicca", "Anna", "Bea"), sharedExpense.suggestions.map { it.name })
    }

    @Test
    fun `a search by name adds the first match, clears the query and keeps chips in wallet order`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.sharedExpense.onToggle()

        viewModel.sharedExpense.onQueryChange("CA")
        assertEquals(listOf("Chicca", "Luca", "Carlo"), sharedExpense.matches.map { it.name })
        viewModel.sharedExpense.onAddFirstMatch()
        assertEquals("", modal.sharedExpense!!.query)

        viewModel.sharedExpense.onQueryChange("ar")
        assertEquals("Chicca is in already", listOf("Marco", "Carlo"), sharedExpense.matches.map { it.name })
        viewModel.sharedExpense.onAdd(11)

        assertEquals("form order is wallet order, not add order", listOf("Marco", "Chicca"), sharedExpense.people.map { it.wallet.name })

        viewModel.sharedExpense.onRemove(12)
        assertEquals(listOf("Marco"), sharedExpense.people.map { it.wallet.name })

        viewModel.sharedExpense.onQueryChange("zzz")
        assertTrue(sharedExpense.matches.isEmpty())
    }

    @Test
    fun `the equal split is floored to the cent with the leftover cents one each, me first`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.sharedExpense.onToggle()
        viewModel.onAmountChange("10")
        viewModel.sharedExpense.onAdd(14) // Luca
        viewModel.sharedExpense.onAdd(11) // Marco

        assertEquals(BigDecimal("3.34"), sharedExpense.myShare)
        assertEquals(listOf("Marco" to BigDecimal("3.33"), "Luca" to BigDecimal("3.33")), sharedExpense.people.map { it.wallet.name to it.share })

        viewModel.onAmountChange("0,05")
        assertEquals(BigDecimal("0.02"), sharedExpense.myShare)
        assertEquals(listOf(BigDecimal("0.02"), BigDecimal("0.01")), sharedExpense.people.map { it.share })

        viewModel.sharedExpense.onIncludeMeChange(false)
        assertNull(sharedExpense.myShare)
        assertEquals(listOf(BigDecimal("0.03"), BigDecimal("0.02")), sharedExpense.people.map { it.share })

        viewModel.onAmountChange("0.01")
        assertEquals("too small: no Shares shown", listOf(null, null), sharedExpense.people.map { it.share })
    }

    // --- Save ---

    @Test
    fun `save posts the Shared Expense and the ledger then holds my Expense and a Transfer to each`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.onDateChange("2026-12-04")
        viewModel.sharedExpense.onToggle()
        viewModel.onAmountChange("10")
        viewModel.onDescriptionChange("  Dinner ")
        viewModel.onCategoryChange(7)
        viewModel.sharedExpense.onAdd(14)
        viewModel.sharedExpense.onAdd(11)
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
        viewModel.sharedExpense.onToggle()
        viewModel.onAmountChange("9")
        viewModel.onCategoryChange(7)
        viewModel.sharedExpense.onIncludeMeChange(false)
        viewModel.sharedExpense.onAdd(12)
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
        viewModel.sharedExpense.onToggle()
        viewModel.onWalletChange(2)
        viewModel.onAmountChange("20")
        viewModel.sharedExpense.onAdd(11)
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
        viewModel.sharedExpense.onToggle()
        viewModel.onAmountChange("0.01")
        viewModel.submit()

        assertEquals(
            mapOf(
                TransactionFields.WALLET to "Choose a wallet.",
                TransactionFields.PEOPLE to "Add at least one contact.",
            ),
            modal.fieldErrors.english(),
        )

        viewModel.sharedExpense.onAdd(11)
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
        viewModel.sharedExpense.onToggle()
        viewModel.onAmountChange("20")
        viewModel.sharedExpense.onAdd(11)
        viewModel.submit()

        awaitState { it.modal?.submitting == false && it.modal.error != null }
        assertEquals(
            "The wallet you paid with must be one of your own, not a Contact wallet.",
            modal.error?.english(),
        )
        assertNotNull("the form stays open", modal.sharedExpense)
    }

    // --- By amount: typed Shares (issue #91, web #154) ---

    @Test
    fun `by amount shows what is left to assign, and I am in exactly when my Share is filled in`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.sharedExpense.onToggle()
        viewModel.onAmountChange("60")
        viewModel.sharedExpense.onAdd(12) // Chicca
        viewModel.sharedExpense.onAdd(11) // Marco
        viewModel.sharedExpense.onTypedChange(true)

        assertTrue(sharedExpense.typed)
        assertFalse("no Share of mine typed: I am not in", sharedExpense.includeMe)
        assertNull("no Share is typed yet", sharedExpense.leftToAssign)

        viewModel.sharedExpense.onShareChange(11, "20")
        viewModel.sharedExpense.onShareChange(12, "10,50")
        assertEquals(BigDecimal("29.50"), sharedExpense.leftToAssign)

        viewModel.sharedExpense.onShareChange(null, "30")
        assertTrue(sharedExpense.includeMe)
        assertEquals("30", sharedExpense.myTypedShare)
        assertEquals(listOf("20", "10,50"), sharedExpense.people.map { it.typedShare })
        assertEquals("it can go below zero", BigDecimal("-0.50"), sharedExpense.leftToAssign)

        viewModel.sharedExpense.onShareChange(12, "x")
        assertNull("an invalid Share leaves nothing to count", sharedExpense.leftToAssign)

        viewModel.sharedExpense.onTypedChange(false)
        assertTrue("equally: the Me box again", sharedExpense.includeMe)
        assertEquals(listOf(BigDecimal("20.00"), BigDecimal("20.00")), sharedExpense.people.map { it.share })
        viewModel.sharedExpense.onTypedChange(true)
        assertEquals("the typed Shares are kept", listOf("20", "x"), sharedExpense.people.map { it.typedShare })
    }

    @Test
    fun `typed Shares save posts my Share and each person's in wallet order`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.onDateChange("2026-12-04")
        viewModel.sharedExpense.onToggle()
        viewModel.onAmountChange("60")
        viewModel.onCategoryChange(7)
        viewModel.sharedExpense.onTypedChange(true)
        viewModel.sharedExpense.onAdd(12)
        viewModel.sharedExpense.onAdd(11)
        viewModel.sharedExpense.onShareChange(12, "10")
        viewModel.sharedExpense.onShareChange(11, "20,00")
        viewModel.sharedExpense.onShareChange(null, "30")
        viewModel.submit()

        awaitState { it.modal == null && it.transactions.size == 3 }
        assertEquals(
            json.parseToJsonElement(
                """{"date":"2026-12-04","amount":"60","wallet_id":1,"category_id":7,
                   "contact_wallet_ids":[11,12],"include_me":true,"my_share":"30","contact_shares":["20.00","10"]}""",
            ),
            sharedExpenseBodies().single(),
        )
        val rows = viewModel.uiState.value.transactions.sortedBy { it.id }
        assertEquals(listOf("30.00", "20.00", "10.00"), rows.map { it.amount })
    }

    @Test
    fun `typed Shares without mine send no Share of mine and no Category`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.sharedExpense.onToggle()
        viewModel.onAmountChange("15")
        viewModel.onCategoryChange(7)
        viewModel.sharedExpense.onTypedChange(true)
        viewModel.sharedExpense.onAdd(11)
        viewModel.sharedExpense.onShareChange(11, "15")
        viewModel.submit()

        awaitState { it.modal == null && it.transactions.size == 1 }
        val body = sharedExpenseBodies().single()
        assertFalse(body.containsKey("my_share"))
        assertFalse(body.containsKey("category_id"))
        assertEquals(false, body.getValue("include_me").jsonPrimitive.boolean)
        assertEquals(json.parseToJsonElement("""["15"]"""), body.getValue("contact_shares"))
    }

    @Test
    fun `someone added with no Share typed, and Shares that miss the amount, are Field Errors`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.sharedExpense.onToggle()
        viewModel.onAmountChange("60")
        viewModel.sharedExpense.onTypedChange(true)
        viewModel.sharedExpense.onAdd(11)
        viewModel.sharedExpense.onAdd(12)
        viewModel.sharedExpense.onShareChange(11, "20")
        viewModel.submit()
        assertEquals(
            mapOf(TransactionFields.PEOPLE to "Each share must be an amount above zero."),
            modal.fieldErrors.english(),
        )

        viewModel.sharedExpense.onShareChange(12, "0")
        viewModel.submit()
        assertEquals("Each share must be an amount above zero.", modal.fieldErrors[TransactionFields.PEOPLE]?.english())

        viewModel.sharedExpense.onShareChange(12, "35")
        viewModel.submit()
        assertEquals(
            mapOf(TransactionFields.PEOPLE to "The shares add up to €55.00, not €60.00."),
            modal.fieldErrors.english(),
        )

        viewModel.onAmountChange("0.01")
        viewModel.sharedExpense.onShareChange(11, "0.01")
        viewModel.sharedExpense.onRemove(12)
        viewModel.submit()
        assertTrue("typed: no amount-too-small", modal.fieldErrors.isEmpty())
        awaitState { it.modal == null }
        assertEquals(1, sharedExpenseBodies().size)
    }

    // --- Paid by a Contact Wallet (issue #91, web #154) ---

    @Test
    fun `paid by lists me and my active Contact Wallets`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.sharedExpense.onToggle()

        assertNull("I paid", sharedExpense.payer)
        assertEquals(
            listOf("Marco", "Chicca", "Luca", "Anna", "Bea", "Carlo"),
            sharedExpense.payers.map { it.name },
        )
    }

    @Test
    fun `a Contact Wallet that paid asks only my Share and its Category, and Save writes one Expense on it`() =
        runBlocking {
            loaded()
            viewModel.openCreate()
            viewModel.onDateChange("2026-12-04")
            viewModel.sharedExpense.onToggle()
            viewModel.onAmountChange("60")
            viewModel.onDescriptionChange("Cinema")
            viewModel.sharedExpense.onAdd(11)
            viewModel.sharedExpense.onPayerChange(12)

            assertEquals(12, sharedExpense.payer?.id)
            assertEquals("the total stays as typed", "60", modal.amount)
            assertEquals("", sharedExpense.ownShare)

            viewModel.submit()
            assertEquals(
                "nobody added and no paying Wallet are no errors here",
                mapOf(TransactionFields.AMOUNT to "Enter an amount"),
                modal.fieldErrors.english(),
            )

            viewModel.sharedExpense.onOwnShareChange("20")
            viewModel.onCategoryChange(7)
            viewModel.submit()

            awaitState { it.modal == null && it.transactions.size == 1 }
            assertEquals(
                json.parseToJsonElement(
                    """{"date":"2026-12-04","amount":"20","description":"Cinema","category_id":7,
                       "contact_wallet_ids":[],"include_me":true,"paid_by_wallet_id":12}""",
                ),
                sharedExpenseBodies().single(),
            )
            val row = viewModel.uiState.value.transactions.single()
            assertEquals(TransactionType.EXPENSE, row.type)
            assertEquals(12, row.wallet_id)
        }

    @Test
    fun `switching Paid by back to me restores the full form as I left it`() = runBlocking {
        loaded()
        viewModel.openCreate()
        viewModel.sharedExpense.onToggle()
        viewModel.onAmountChange("60")
        viewModel.onWalletChange(2)
        viewModel.sharedExpense.onTypedChange(true)
        viewModel.sharedExpense.onAdd(11)
        viewModel.sharedExpense.onShareChange(11, "60")

        viewModel.sharedExpense.onPayerChange(14)
        viewModel.sharedExpense.onOwnShareChange("12")
        viewModel.sharedExpense.onPayerChange(null)

        assertNull(sharedExpense.payer)
        assertEquals("60", modal.amount)
        assertEquals(2, modal.walletId)
        assertTrue(sharedExpense.typed)
        assertEquals(listOf(11 to "60"), sharedExpense.people.map { it.wallet.id to it.typedShare })

        viewModel.sharedExpense.onPayerChange(14)
        assertEquals("my Share as I typed it", "12", sharedExpense.ownShare)
    }

    @Test
    fun `the Shares and payer rules the server refuses are said by their codes`() = runBlocking {
        sharedExpenseRefusal =
            """{"detail":"The Shares must sum exactly to the amount","code":"shared_expense.shares_sum",""" +
            """"params":{"sum":"55.00","amount":"60.00"}}"""
        loaded()
        viewModel.openCreate()
        viewModel.sharedExpense.onToggle()
        viewModel.onAmountChange("60")
        viewModel.sharedExpense.onTypedChange(true)
        viewModel.sharedExpense.onAdd(11)
        viewModel.sharedExpense.onShareChange(11, "60")
        viewModel.submit()
        awaitState { it.modal?.submitting == false && it.modal.error != null }
        assertEquals("The shares add up to €55.00, not €60.00.", modal.error?.english())

        sharedExpenseRefusal =
            """{"detail":"Someone else who paid is one of your Contact Wallets","code":"shared_expense.payer_not_contact","params":{}}"""
        viewModel.sharedExpense.onPayerChange(11)
        viewModel.sharedExpense.onOwnShareChange("5")
        viewModel.submit()
        awaitState { it.modal?.submitting == false && it.modal.error?.english()?.startsWith("Someone") == true }
        assertEquals("Someone else who paid must be one of your Contact wallets.", modal.error?.english())
    }

    // --- Pre-filled from data (for the Assistant's bundle, #98) ---

    @Test
    fun `the form opens pre-filled with typed Shares, or with a Contact Wallet as payer`() = runBlocking {
        loaded()
        viewModel.openSharedExpense(
            SharedExpenseDraft(
                date = "2026-12-03", amount = "60.00", description = "Dinner", walletId = 2, categoryId = 7,
                contactWalletIds = listOf(11, 12), includeMe = true,
                myShare = "30.00", contactShares = listOf("20.00", "10.00"),
            ),
        )
        assertEquals("60.00", modal.amount)
        assertEquals("2026-12-03", modal.date)
        assertEquals("Dinner", modal.description)
        assertEquals(2, modal.walletId)
        assertEquals(7, modal.categoryId)
        assertTrue(sharedExpense.typed)
        assertEquals("30.00", sharedExpense.myTypedShare)
        assertEquals(listOf(11 to "20.00", 12 to "10.00"), sharedExpense.people.map { it.wallet.id to it.typedShare })
        assertEquals(BigDecimal("0.00"), sharedExpense.leftToAssign)

        viewModel.closeModal()
        viewModel.openSharedExpense(
            SharedExpenseDraft(
                date = "2026-12-03", amount = "20.00", description = null, walletId = null, categoryId = null,
                contactWalletIds = emptyList(), includeMe = true, paidByWalletId = 14,
            ),
        )
        assertEquals(14, sharedExpense.payer?.id)
        assertEquals("20.00", sharedExpense.ownShare)
        assertEquals("", modal.amount)
        assertFalse(sharedExpense.typed)
        assertEquals("my first own Wallet waits for switching back to me", 1, modal.walletId)
    }
}
