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
import com.budjetame.android.data.api.TransactionCreateRequest
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionPageDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletApi
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.api.WalletType
import com.budjetame.android.data.api.mirrorOwnLeg
import com.budjetame.android.data.api.offersDiscard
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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
 * A Share arriving as a mirrored Draft Expense (issue #94, web #157), at the
 * HTTP seam: the TransactionsViewModel drives the real repositories against
 * a MockWebServer serving what a linked person's Shared Expense sends me —
 * an Expense of my Share on my Contact Wallet for them, with the date, the
 * amount and the Description, no Category and no own leg — and runs the
 * server's rules for it: Approve with no body creates an Uncategorized
 * Expense, an Approve that changes the type, amount, date or Wallet is
 * refused (`draft.fixed_by_mirror`), and the Contact Wallet's Balance moves.
 */
class ShareDraftViewModelTest {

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
    private val draftStore = mutableListOf<DraftTransactionDto>()
    private val calls = ConcurrentLinkedQueue<RecordedCall>()

    /** A codeless 422 Approve answers instead of its rules, when set. */
    private var approveRefusal: String? = null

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
        walletStore += WalletDto(1, "Intesa", WalletType.CHECKING, "1200.00", false, CREATED)
        walletStore += WalletDto(2, "Ame", WalletType.CONTACT, "0.00", false, CREATED, linked = true, linked_name = "Ame")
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
        val approvePath = Regex("/api/draft-transactions/(\\d+)/approve")
        return when {
            method == "GET" && path == "/api/wallets" -> jsonResponse(200, json.encodeToString(walletStore.toList()))
            method == "GET" && path == "/api/categories" -> jsonResponse(200, json.encodeToString(listOf(EATING_OUT)))
            method == "GET" && path == "/api/recurring-costs" -> jsonResponse(200, "[]")
            method == "GET" && path == "/api/recurring-incomes" -> jsonResponse(200, "[]")
            method == "GET" && path == "/api/transactions" -> jsonResponse(
                200,
                json.encodeToString(TransactionPageDto(transactionStore.sortedByDescending { it.id }, null)),
            )
            method == "GET" && path == "/api/draft-transactions" ->
                jsonResponse(200, json.encodeToString(draftStore.sortedBy { it.id }))
            method == "POST" && approvePath.matches(path) ->
                approve(approvePath.find(path)!!.groupValues[1].toInt(), body)
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun approve(id: Int, body: String): MockResponse {
        val draft = draftStore.find { it.id == id }
            ?: return jsonResponse(403, """{"detail":"Draft transaction not found"}""")
        approveRefusal?.let { return jsonResponse(422, it) }
        val fields = if (body.isBlank()) {
            draft
        } else {
            val create = json.decodeFromString<TransactionCreateRequest>(body)
            if (create.type != draft.type || create.amount != draft.amount ||
                create.date != draft.date || create.wallet_id != draft.wallet_id
            ) {
                return jsonResponse(422, FIXED_BY_MIRROR)
            }
            draft.copy(category_id = create.category_id, description = create.description)
        }
        val created = TransactionDto(
            id = (transactionStore.maxOfOrNull { it.id } ?: 0) + 1,
            type = fields.type!!,
            amount = fields.amount!!,
            date = fields.date!!,
            wallet_id = fields.wallet_id,
            category_id = fields.category_id,
            description = fields.description,
            created_at = "2026-12-04T10:00:00Z",
            mirror_role = "twin",
            mirror_key = "0123456789abcdef0123456789abcdef",
        )
        transactionStore.add(created)
        draftStore.removeIf { it.id == id }
        // An Expense on the Contact Wallet lowers its Balance.
        val index = walletStore.indexOfFirst { it.id == created.wallet_id }
        val wallet = walletStore[index]
        walletStore[index] = wallet.copy(
            balance = BigDecimal(wallet.balance).subtract(BigDecimal(created.amount)).toPlainString(),
        )
        return jsonResponse(201, json.encodeToString(created))
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    // --- Fixtures and waits ---

    /** My Share of the dinner Ame paid: twenty euros spent on my Contact
     * Wallet for Ame, the Category mine to choose. Nothing says who else
     * it was for or what the total was. */
    private fun share(id: Int = 40) = DraftTransactionDto(
        id = id,
        type = TransactionType.EXPENSE,
        amount = "20.00",
        date = "2026-12-03",
        wallet_id = 2,
        description = "Dinner at Gino's",
        created_at = CREATED,
        origin = "mirror",
        bundle_key = "mirror:def",
        bundle_kind = "mirror",
        entered_by = "Ame",
    )

    private suspend fun awaitState(predicate: (TransactionsViewModel.UiState) -> Boolean) {
        withTimeout(5_000) { viewModel.uiState.first(predicate) }
    }

    private fun approveCalls(id: Int): List<RecordedCall> =
        calls.toList().filter { it.method == "POST" && it.path == "/api/draft-transactions/$id/approve" }

    private suspend fun openShareForm() {
        draftStore += share()
        createViewModel()
        awaitState { !it.loading && it.drafts.isNotEmpty() && it.categories.isNotEmpty() }
        viewModel.editDraft(viewModel.uiState.value.drafts.single())
        awaitState { it.modal != null }
    }

    // --- The pinned row ---

    @Test
    fun `a share is pinned as an expense with its date, amount and description, naming who recorded it, with no discard`() =
        runBlocking {
            draftStore += share()
            createViewModel()

            awaitState { !it.loading && it.drafts.isNotEmpty() }

            val draft = viewModel.uiState.value.drafts.single()
            assertEquals("Dinner at Gino's", draftTitle(draft, categoryName = null).english())
            assertEquals("-€20.00", draftSignedAmount(draft))
            assertEquals("2026-12-03", draft.date)
            assertEquals(2, draft.wallet_id)
            assertFalse(draftIsTransfer(draft))
            assertEquals("Ame recorded this with you", mirroredDraftAuthorLine(draft)?.english())
            assertFalse(draft.offersDiscard)
            // A Share has no Wallet of mine to pick.
            assertNull(draft.mirrorOwnLeg)
            assertTrue(viewModel.uiState.value.transactions.isEmpty())
            assertTrue(calls.none { it.method != "GET" })
        }

    // --- The form ---

    @Test
    fun `its form locks type, amount, date and wallet and leaves the category mine`() = runBlocking {
        openShareForm()

        viewModel.onTypeChange(TransactionType.INCOME)
        viewModel.onAmountChange("99")
        viewModel.onDateChange("2026-12-01")
        viewModel.onWalletChange(1)
        viewModel.onCategoryChange(7)

        val modal = viewModel.uiState.value.modal!!
        assertTrue(modal.fixedByMirror)
        assertNull(modal.mirrorOwnLeg)
        assertEquals(TransactionType.EXPENSE, modal.type)
        assertEquals("20.00", modal.amount)
        assertEquals("2026-12-03", modal.date)
        assertEquals(2, modal.walletId)
        assertEquals(7, modal.categoryId)
        assertEquals("Dinner at Gino's", modal.description)
        // Edit opens with no message, as on the web.
        assertNull(modal.error)
    }

    @Test
    fun `edit says what is left to do as a hint, not an error`() = runBlocking {
        openShareForm()

        val modal = viewModel.uiState.value.modal!!
        assertEquals("Choose your category for this share, then save.", modal.hint?.english())
        assertNull(modal.error)
    }

    @Test
    fun `saving the form approves with my category and the description`() = runBlocking {
        openShareForm()

        viewModel.onCategoryChange(7)
        viewModel.submit()

        awaitState { it.modal == null && it.drafts.isEmpty() && it.transactions.size == 1 }
        val body = json.parseToJsonElement(approveCalls(40).single().body).jsonObject
        assertEquals("expense", body["type"]!!.jsonPrimitive.content)
        assertEquals("20.00", body["amount"]!!.jsonPrimitive.content)
        assertEquals("2026-12-03", body["date"]!!.jsonPrimitive.content)
        assertEquals(2, body["wallet_id"]!!.jsonPrimitive.int)
        assertEquals(7, body["category_id"]!!.jsonPrimitive.int)
        assertEquals("Dinner at Gino's", body["description"]!!.jsonPrimitive.content)
        assertEquals(7, viewModel.uiState.value.transactions.single().category_id)
    }

    @Test
    fun `saving the form with no category approves it uncategorized`() = runBlocking {
        openShareForm()

        viewModel.submit()

        awaitState { it.modal == null && it.transactions.size == 1 }
        val body = json.parseToJsonElement(approveCalls(40).single().body).jsonObject
        assertTrue(body["category_id"] == null || body["category_id"] == JsonNull)
        assertNull(viewModel.uiState.value.transactions.single().category_id)
    }

    // --- One-tap Approve ---

    @Test
    fun `one-tap approve creates an uncategorized expense and my contact wallet's balance follows`() = runBlocking {
        draftStore += share()
        createViewModel()
        awaitState { !it.loading && it.drafts.isNotEmpty() }
        val versionBefore = dataVersion.current()

        viewModel.approveDraft(viewModel.uiState.value.drafts.single())

        // The Draft as it stands: no body, no Category.
        awaitState {
            it.drafts.isEmpty() && it.transactions.size == 1 &&
                it.wallets.first { w -> w.id == 2 }.balance == "-20.00"
        }
        assertEquals("", approveCalls(40).single().body)
        assertTrue(dataVersion.current() > versionBefore)
        val saved = viewModel.uiState.value.transactions.single()
        assertEquals(TransactionType.EXPENSE, saved.type)
        assertEquals("20.00", saved.amount)
        assertEquals(2, saved.wallet_id)
        assertNull(saved.category_id)
        assertEquals("Dinner at Gino's", saved.description)
        assertNull(viewModel.uiState.value.modal)
    }

    @Test
    fun `a refused one-tap approve asks for my category, not a wallet`() = runBlocking {
        draftStore += share()
        approveRefusal = """{"detail":"Something the catalog does not know"}"""
        createViewModel()
        awaitState { !it.loading && it.drafts.isNotEmpty() }

        viewModel.approveDraft(viewModel.uiState.value.drafts.single())

        awaitState { it.modal != null }
        val modal = viewModel.uiState.value.modal!!
        assertEquals("Choose your category for this share, then save.", modal.error?.english())
        assertTrue(modal.fixedByMirror)
        assertEquals(2, modal.walletId)
        assertEquals(listOf(40), viewModel.uiState.value.drafts.map { it.id })
    }

    private companion object {
        const val CREATED = "2026-08-01T10:00:00Z"
        val EATING_OUT = CategoryDto(7, "Eating out", CategoryType.EXPENSE, color = "#ef4444", created_at = CREATED)
        const val FIXED_BY_MIRROR =
            """{"detail":"A Draft that mirrors a Transaction keeps its amount","code":"draft.fixed_by_mirror","params":{}}"""
    }
}
