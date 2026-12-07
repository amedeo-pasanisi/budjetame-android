package com.budjetame.android.ui.transactions

import androidx.lifecycle.viewModelScope
import com.budjetame.android.MainDispatcherRule
import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.CategoryApi
import com.budjetame.android.data.api.DataVersionClock
import com.budjetame.android.data.api.DraftTransactionApi
import com.budjetame.android.data.api.DraftTransactionDto
import com.budjetame.android.data.api.IntervalUnit
import com.budjetame.android.data.api.RecurringCostApi
import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringIncomeApi
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.RecurringKind
import com.budjetame.android.data.api.RecurringLinkDto
import com.budjetame.android.data.api.TransactionApi
import com.budjetame.android.data.api.TransactionCreateRequest
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionPageDto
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
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * A Draft Transaction that lists several Recurring definitions (issue #102,
 * web #167 and #168; web ADR-0041), at the HTTP seam: the
 * TransactionsViewModel through the real repositories, Retrofit, OkHttp and
 * a MockWebServer serving what the Assistant writes for "Chiara paid me 200
 * for internet and gas" — one Draft, a Transfer from Chiara's Contact
 * Wallet, listing `{kind, definition_id}` entries with no Occurrence. The
 * fake Approve makes a link of each entry, in order, or answers the refusal
 * a test sets and leaves the Draft.
 */
class DraftLinksViewModelTest {

    private val dataVersion = DataVersionClock()

    @get:Rule
    val mainRule = MainDispatcherRule()

    private data class RecordedCall(val method: String, val path: String, val body: String)

    private lateinit var server: MockWebServer
    private lateinit var viewModel: TransactionsViewModel

    private val transactionStore = mutableListOf<TransactionDto>()

    /** The Drafts listing as the backend writes it; null once Approved. */
    private var draftsJson: String? = null
    private val calls = ConcurrentLinkedQueue<RecordedCall>()

    /** Approve's refusal — status and body — instead of the write. */
    private var approveRefusal: Pair<Int, String>? = null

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

    private val wallets = listOf(
        WalletDto(1, "Card", WalletType.CHECKING, "100.00", false, CREATED),
        WalletDto(2, "Chiara", WalletType.CONTACT, "0.00", false, CREATED),
    )
    private val costs = listOf(
        RecurringCostDto(3, "Rent", "700.00", 1, IntervalUnit.MONTHS, "2026-01-01", "2026-12-01", "2026-12-01", created_at = CREATED),
    )
    private val incomes = listOf(
        RecurringIncomeDto(8, "Internet", "30.00", 1, IntervalUnit.MONTHS, "2026-01-01", "2026-12-01", "2026-11-01", created_at = CREATED),
        RecurringIncomeDto(9, "Gas", "50.00", 1, IntervalUnit.MONTHS, "2026-01-01", "2026-12-01", "2026-12-01", created_at = CREATED),
    )

    @Synchronized
    private fun route(request: RecordedRequest): MockResponse {
        val method = request.method ?: "GET"
        val path = request.requestUrl?.encodedPath ?: request.path.orEmpty()
        val body = request.body.readUtf8()
        calls.add(RecordedCall(method, path, body))
        val approvePath = Regex("/api/draft-transactions/(\\d+)/approve")
        return when {
            method == "GET" && path == "/api/wallets" -> jsonResponse(200, json.encodeToString(wallets))
            method == "GET" && path == "/api/categories" -> jsonResponse(200, "[]")
            method == "GET" && path == "/api/recurring-costs" -> jsonResponse(200, json.encodeToString(costs))
            method == "GET" && path == "/api/recurring-incomes" -> jsonResponse(200, json.encodeToString(incomes))
            method == "GET" && path == "/api/transactions" -> jsonResponse(
                200,
                json.encodeToString(TransactionPageDto(transactionStore.sortedByDescending { it.id }, null)),
            )
            method == "GET" && path == "/api/draft-transactions" -> jsonResponse(200, draftsJson ?: "[]")
            method == "POST" && approvePath.matches(path) -> approve(body)
            else -> MockResponse().setResponseCode(404)
        }
    }

    /** The fake Approve: the body's fields, when present, in place of the
     * Draft's; each listed definition becomes a link, in order. */
    private fun approve(body: String): MockResponse {
        approveRefusal?.let { (status, refusal) -> return jsonResponse(status, refusal) }
        val draft = json.decodeFromString<List<DraftTransactionDto>>(draftsJson!!).single()
        val create = body.takeIf { it.isNotBlank() }?.let { json.decodeFromString<TransactionCreateRequest>(it) }
        val definitions = create?.links?.map { it.definition_id!! } ?: draft.links.map { it.definition_id }
        val created = TransactionDto(
            id = 41,
            type = create?.type ?: draft.type!!,
            amount = create?.amount ?: draft.amount!!,
            date = create?.date ?: draft.date!!,
            source_wallet_id = create?.source_wallet_id ?: draft.source_wallet_id,
            destination_wallet_id = create?.destination_wallet_id ?: draft.destination_wallet_id,
            links = definitions.mapIndexed { index, id ->
                RecurringLinkDto(id = 500 + index, kind = RecurringKind.INCOME, definition_id = id, occurrence_date = "2026-11-01")
            },
            created_at = CREATED,
        )
        transactionStore.add(created)
        draftsJson = null
        return jsonResponse(201, json.encodeToString(created))
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    // --- Fixtures and waits ---

    /** "Chiara paid me 200 for internet and gas" — and one more month of
     * internet: one Transfer from her Contact Wallet, three definitions.
     * A Recurring Cost of the same id as nothing here rides along to show
     * the kinds number apart. */
    private fun serveCombinedDraft(links: String = COMBINED_LINKS) {
        draftsJson = """
            [{"id":13,"type":"transfer","amount":"200.00","date":"2026-12-05","wallet_id":null,
              "source_wallet_id":2,"destination_wallet_id":1,"category_id":null,
              "links":$links,
              "description":"Internet and gas","created_at":"2026-12-06T09:00:00Z",
              "origin":"assistant","purpose":"new"}]
        """.trimIndent()
    }

    private suspend fun openWithDraft(): DraftTransactionDto {
        createViewModel()
        awaitState { it.drafts.isNotEmpty() && it.recurringIncomes.size == 2 && it.recurringCosts.size == 1 }
        return viewModel.uiState.value.drafts.single()
    }

    private suspend fun awaitState(predicate: (TransactionsViewModel.UiState) -> Boolean) {
        withTimeout(5_000) { viewModel.uiState.first(predicate) }
    }

    private fun callsTo(method: String, path: String): List<RecordedCall> =
        calls.toList().filter { it.method == method && it.path == path }

    private fun approveBody() =
        json.parseToJsonElement(callsTo("POST", "/api/draft-transactions/13/approve").single().body).jsonObject

    // --- What a Draft lists ---

    @Test
    fun `a draft with several definitions is read with all of them in order, and its row names each`() = runBlocking {
        serveCombinedDraft()

        val draft = openWithDraft()

        assertEquals(
            listOf(RecurringKind.INCOME to 8, RecurringKind.INCOME to 9, RecurringKind.INCOME to 8),
            draft.links.map { it.kind to it.definition_id },
        )
        // The same definition twice is named twice: two Occurrences.
        val state = viewModel.uiState.value
        assertEquals(
            listOf("Internet", "Gas", "Internet"),
            draftLinkedDefinitionNames(draft, state.recurringCosts, state.recurringIncomes),
        )
    }

    @Test
    fun `a definition the lists do not hold is left out of the row's names`() = runBlocking {
        // Cost 8 is no definition here: the kinds number their ids apart,
        // so it is never read as the Recurring Income 8.
        serveCombinedDraft("""[{"kind":"cost","definition_id":8},{"kind":"income","definition_id":9}]""")

        val draft = openWithDraft()

        val state = viewModel.uiState.value
        assertEquals(listOf("Gas"), draftLinkedDefinitionNames(draft, state.recurringCosts, state.recurringIncomes))
    }

    // --- The form ---

    @Test
    fun `edit seeds one link row per definition and the form's approve sends them all in row order`() = runBlocking {
        serveCombinedDraft()
        val draft = openWithDraft()

        viewModel.editDraft(draft)

        val modal = viewModel.uiState.value.modal!!
        assertEquals(RecurringKind.INCOME, modal.linkKind(viewModel.uiState.value.wallets))
        assertEquals(listOf<Int?>(8, 9, 8), modal.linkRows.map { it.definitionId })
        // New rows, none pinned: Approve pays what is oldest then.
        assertTrue(modal.linkRows.none { it.saved })

        viewModel.submit()
        awaitState { it.modal == null && it.drafts.isEmpty() }

        assertEquals(
            """[{"definition_id":8},{"definition_id":9},{"definition_id":8}]""",
            approveBody()["links"].toString(),
        )
    }

    @Test
    fun `the seeded rows are edited like any other before the approve`() = runBlocking {
        serveCombinedDraft()
        val draft = openWithDraft()
        viewModel.editDraft(draft)

        // Internet's first row goes; one more for Gas is added at the end.
        val first = viewModel.uiState.value.modal!!.linkRows.first().key
        viewModel.links.onRemove(first)
        viewModel.links.onAddRow()
        viewModel.links.onPick(viewModel.uiState.value.modal!!.linkRows.last().key, 9)
        viewModel.submit()
        awaitState { it.modal == null }

        assertEquals(
            """[{"definition_id":9},{"definition_id":8},{"definition_id":9}]""",
            approveBody()["links"].toString(),
        )
    }

    // --- The one tap ---

    @Test
    fun `the one-tap approve creates the Transaction with every link and bumps the data version`() = runBlocking {
        serveCombinedDraft()
        val draft = openWithDraft()
        val versionBefore = dataVersion.current()

        viewModel.approveDraft(draft)

        // The ledger reloads on the write's bump and shows the Transaction.
        awaitState { it.drafts.isEmpty() && it.transactions.size == 1 }
        // No body: the server turns the Draft's list into links itself.
        assertEquals("", callsTo("POST", "/api/draft-transactions/13/approve").single().body)
        assertTrue(dataVersion.current() > versionBefore)
        val created = viewModel.uiState.value.transactions.single()
        assertEquals(listOf(8, 9, 8), created.links.map { it.definition_id })
        val state = viewModel.uiState.value
        assertEquals(
            listOf("Internet", "Gas", "Internet"),
            linkedDefinitionNames(created, state.recurringCosts, state.recurringIncomes),
        )
        assertNull(state.modal)
        assertNull(state.draftError)
    }

    // --- A refused Approve ---

    @Test
    fun `a refused one-tap approve opens the form on the same rows and says which link, from the catalog`() =
        runBlocking {
            serveCombinedDraft()
            approveRefusal = 422 to """
                {"detail":"The recurring income \"Gas\" is frozen",
                 "code":"transaction.frozen_recurring_income","params":{"name":"Gas"}}
            """.trimIndent()
            val draft = openWithDraft()

            viewModel.approveDraft(draft)

            awaitState { it.modal != null }
            val state = viewModel.uiState.value
            assertEquals(13, state.modal!!.approving?.id)
            assertEquals(listOf<Int?>(8, 9, 8), state.modal!!.linkRows.map { it.definitionId })
            assertEquals(
                "“Gas” is frozen: a frozen recurring income cannot be received by a new transaction.",
                state.modal!!.error?.english(),
            )
            // Refused whole: the Draft stays, nothing was written.
            assertEquals(listOf(13), state.drafts.map { it.id })
            assertTrue(state.transactions.isEmpty())
        }

    @Test
    fun `a one-tap approve refused for a definition that is gone opens the form too`() = runBlocking {
        // Another Account's or a missing definition answers 403 (ADR-0003)
        // and still names its rule (web ADR-0041, As built).
        serveCombinedDraft()
        approveRefusal = 403 to """
            {"detail":"Recurring Income not found","code":"transaction.recurring_income_not_found","params":{}}
        """.trimIndent()
        val draft = openWithDraft()

        viewModel.approveDraft(draft)

        awaitState { it.modal != null }
        val state = viewModel.uiState.value
        assertEquals(listOf<Int?>(8, 9, 8), state.modal!!.linkRows.map { it.definitionId })
        assertEquals(
            "One of these recurring incomes no longer exists: remove its row and pick another.",
            state.modal!!.error?.english(),
        )
        assertNull(state.draftError)
        assertEquals(listOf(13), state.drafts.map { it.id })
    }

    @Test
    fun `a refused approve from the form keeps the form and the draft, the rule said under the link rows`() =
        runBlocking {
            serveCombinedDraft()
            val draft = openWithDraft()
            viewModel.editDraft(draft)
            approveRefusal = 422 to """
                {"detail":"Occurrence already paid","code":"transaction.occurrence_paid",
                 "params":{"date":"1 Nov 2026","name":"Internet"}}
            """.trimIndent()

            viewModel.submit()

            awaitState { it.modal?.fieldErrors?.isNotEmpty() == true }
            val state = viewModel.uiState.value
            assertEquals(
                mapOf(
                    TransactionFields.LINKS to
                        "The occurrence of 1 Nov 2026 of “Internet” was already paid by another transaction.",
                ),
                state.modal!!.fieldErrors.english(),
            )
            assertFalse(state.modal!!.submitting)
            assertEquals(listOf<Int?>(8, 9, 8), state.modal!!.linkRows.map { it.definitionId })
            assertEquals(listOf(13), state.drafts.map { it.id })
            assertTrue(state.transactions.isEmpty())
        }

    // --- A mirrored Draft ---

    @Test
    fun `a mirrored draft opens with no link row fixed by the sender - I add and remove them`() = runBlocking {
        // What Chiara's Transfer to her Contact Wallet for me arrives as: a
        // Transfer from my Contact Wallet for her into a Wallet of mine to
        // choose. It lists no definition: the links are mine.
        draftsJson = """
            [{"id":13,"type":"transfer","amount":"200.00","date":"2026-12-05","wallet_id":null,
              "source_wallet_id":2,"destination_wallet_id":null,"category_id":null,
              "links":[],"description":null,"created_at":"2026-12-06T09:00:00Z",
              "origin":"mirror","purpose":"new","bundle_key":"mirror:abc","bundle_kind":"mirror",
              "entered_by":"Chiara","own_wallet_field":"destination_wallet_id"}]
        """.trimIndent()
        val draft = openWithDraft()

        viewModel.editDraft(draft)

        val opened = viewModel.uiState.value.modal!!
        assertTrue(opened.fixedByMirror)
        assertEquals(listOf<Int?>(null), opened.linkRows.map { it.definitionId })

        // The fixed fields ignore edits; the link rows do not.
        viewModel.onAmountChange("1.00")
        viewModel.links.onPick(opened.linkRows.single().key, 8)
        viewModel.links.onAddRow()
        viewModel.links.onPick(viewModel.uiState.value.modal!!.linkRows.last().key, 9)
        assertEquals(listOf<Int?>(8, 9), viewModel.uiState.value.modal!!.linkRows.map { it.definitionId })
        viewModel.links.onRemove(opened.linkRows.single().key)
        assertEquals(listOf<Int?>(9), viewModel.uiState.value.modal!!.linkRows.map { it.definitionId })

        viewModel.submit()
        awaitState { it.modal == null && it.drafts.isEmpty() }

        val body = approveBody()
        assertEquals("\"200.00\"", body["amount"].toString())
        assertEquals("""[{"definition_id":9}]""", body["links"].toString())
    }

    private companion object {
        const val CREATED = "2026-08-01T10:00:00Z"
        const val COMBINED_LINKS =
            """[{"kind":"income","definition_id":8},{"kind":"income","definition_id":9},{"kind":"income","definition_id":8}]"""
    }
}
