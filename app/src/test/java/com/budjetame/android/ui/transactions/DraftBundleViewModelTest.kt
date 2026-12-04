package com.budjetame.android.ui.transactions

import androidx.lifecycle.viewModelScope
import com.budjetame.android.MainDispatcherRule
import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.CategoryApi
import com.budjetame.android.data.api.CategoryDto
import com.budjetame.android.data.api.CategoryType
import com.budjetame.android.data.api.DataVersionClock
import com.budjetame.android.data.api.DraftBundleKind
import com.budjetame.android.data.api.DraftOrigin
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
import java.net.URLDecoder
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
 * A Shared Expense the Assistant wrote as one bundle card (issue #98, web
 * #161), tested at the HTTP seam: the TransactionsViewModel drives the real
 * repositories against a MockWebServer that fakes `/draft-transactions`
 * with its bundle routes (`POST …/bundles/{key}/approve`, `DELETE
 * …/bundles/{key}`) and refuses a bundle line's single Approve and Discard
 * (`draft.in_bundle`), as the backend does.
 */
class DraftBundleViewModelTest {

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

    /** A status the bundle routes answer with instead of their rules. */
    private var bundleApproveStatus: Int? = null
    private var bundleDiscardStatus: Int? = null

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
            wallet(1, "Card"),
            wallet(2, "Old card", frozen = true),
            wallet(11, "Chicca", WalletType.CONTACT),
            wallet(12, "Marco", WalletType.CONTACT),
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
        val path = URLDecoder.decode(request.requestUrl?.encodedPath ?: request.path.orEmpty(), "UTF-8")
        val body = request.body.readUtf8()
        calls.add(RecordedCall(method, path, body))
        val bundleApprove = Regex("/api/draft-transactions/bundles/(.+)/approve")
        val bundle = Regex("/api/draft-transactions/bundles/(.+)")
        val single = Regex("/api/draft-transactions/(\\d+)(/approve)?")
        return when {
            method == "GET" && path == "/api/wallets" -> jsonResponse(200, json.encodeToString(walletStore.toList()))
            method == "GET" && path == "/api/categories" -> jsonResponse(200, json.encodeToString(listOf(food)))
            method == "GET" && path == "/api/recurring-costs" -> jsonResponse(200, "[]")
            method == "GET" && path == "/api/recurring-incomes" -> jsonResponse(200, "[]")
            method == "GET" && path == "/api/transactions" -> jsonResponse(
                200,
                json.encodeToString(TransactionPageDto(transactionStore.sortedByDescending { it.id }, null)),
            )
            method == "GET" && path == "/api/draft-transactions" ->
                jsonResponse(200, json.encodeToString(draftStore.sortedBy { it.id }))
            method == "POST" && bundleApprove.matches(path) ->
                approveBundle(bundleApprove.find(path)!!.groupValues[1], body)
            method == "DELETE" && bundle.matches(path) -> {
                bundleDiscardStatus?.let { return jsonResponse(it, """{"detail":"boom"}""") }
                val key = bundle.find(path)!!.groupValues[1]
                if (draftStore.removeIf { it.bundle_key == key }) {
                    MockResponse().setResponseCode(204)
                } else {
                    jsonResponse(403, """{"detail":"Shared Expense, Wallet or Category not found"}""")
                }
            }
            single.matches(path) -> jsonResponse(
                422,
                """{"detail":"This Draft is part of a Shared Expense: Approve or Discard it whole","code":"draft.in_bundle","params":{}}""",
            )
            else -> MockResponse().setResponseCode(404)
        }
    }

    /** The fake bundle Approve: the card's choices over the lines, or the
     * form's whole Shared Expense in their place; every Transaction or none,
     * and the Drafts go in the same step. */
    private fun approveBundle(key: String, body: String): MockResponse {
        bundleApproveStatus?.let { return jsonResponse(it, """{"detail":"boom"}""") }
        val lines = draftStore.filter { it.bundle_key == key }.sortedBy { it.id }
        if (lines.isEmpty()) return jsonResponse(403, """{"detail":"Shared Expense, Wallet or Category not found"}""")
        val request = json.parseToJsonElement(body).jsonObject
        val written = if ("shared_expense" in request) {
            val form = request["shared_expense"]!!.jsonObject
            listOf(transaction(TransactionType.EXPENSE, form["amount"]!!.jsonPrimitive.content, form["wallet_id"]?.jsonPrimitive?.int))
        } else {
            val walletId = request["wallet_id"]?.jsonPrimitive?.int
            val incomplete = lines.any { it.amount == null || it.date == null } ||
                lines.any { it.type == TransactionType.TRANSFER && it.destination_wallet_id == null }
            if (incomplete) {
                return rule("draft.bundle_incomplete", "This Shared Expense is missing an amount, a date or a Contact Wallet")
            }
            if (walletStore.any { it.id == walletId && it.frozen }) return rule("wallet.frozen", "Frozen Wallets are read-only")
            lines.map { line ->
                transaction(line.type!!, line.amount!!, if (line.type == TransactionType.EXPENSE) walletId ?: line.wallet_id else null)
            }
        }
        transactionStore += written
        draftStore.removeIf { it.bundle_key == key }
        return jsonResponse(201, json.encodeToString(mapOf("transactions" to written)))
    }

    private fun transaction(type: TransactionType, amount: String, walletId: Int?) = TransactionDto(
        id = transactionStore.size + 100,
        type = type,
        amount = amount,
        date = "2026-12-04",
        wallet_id = walletId,
        created_at = "2026-12-04T10:00:00Z",
    )

    private fun rule(code: String, detail: String) =
        jsonResponse(422, """{"detail":"$detail","code":"$code","params":{}}""")

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    // --- Fixtures and waits ---

    private val food = CategoryDto(7, "Food", CategoryType.EXPENSE, null, "#000000", "2026-08-01T10:00:00Z")

    private fun wallet(id: Int, name: String, type: WalletType = WalletType.CHECKING, frozen: Boolean = false) =
        WalletDto(id, name, type, "100.00", frozen, "2026-08-01T10:00:00Z")

    private fun line(
        id: Int,
        type: TransactionType,
        amount: String? = "20.00",
        walletId: Int? = null,
        source: Int? = null,
        destination: Int? = null,
        categoryId: Int? = null,
        key: String = KEY,
        kind: String = DraftBundleKind.SHARED_EXPENSE,
    ) = DraftTransactionDto(
        id = id,
        type = type,
        amount = amount,
        date = "2026-12-04",
        wallet_id = walletId,
        source_wallet_id = source,
        destination_wallet_id = destination,
        category_id = categoryId,
        description = "Dinner",
        created_at = "2026-12-04T09:00:00Z",
        bundle_key = key,
        bundle_kind = kind,
    )

    /** "I paid 60 for dinner with Chicca and Marco", as the Assistant writes it. */
    private fun dinner(destination12: Int? = 12, sourceWallet: Int? = 1) = listOf(
        line(21, TransactionType.EXPENSE, walletId = sourceWallet, categoryId = 7),
        line(22, TransactionType.TRANSFER, source = sourceWallet, destination = 11),
        line(23, TransactionType.TRANSFER, source = sourceWallet, destination = destination12),
    )

    private fun plain(id: Int) = DraftTransactionDto(
        id = id, type = TransactionType.EXPENSE, amount = "9.00", date = "2026-12-03", wallet_id = 1,
        description = "Esselunga", created_at = "2026-12-03T09:00:00Z",
    )

    private suspend fun awaitState(predicate: (TransactionsViewModel.UiState) -> Boolean) {
        withTimeout(5_000) { viewModel.uiState.first(predicate) }
    }

    private suspend fun loadedWithCard() {
        createViewModel()
        awaitState { s -> !s.loading && s.wallets.isNotEmpty() && s.draftItems.any { it is DraftItem.Bundle } }
    }

    private val card: DraftBundleCard
        get() = viewModel.uiState.value.draftItems.filterIsInstance<DraftItem.Bundle>().single().card

    private fun callsTo(method: String, path: String) = calls.toList().filter { it.method == method && it.path == path }

    // --- One card ---

    @Test
    fun `the lines of one Shared Expense show as one card where its first line was, never as rows`() = runBlocking {
        draftStore += plain(5)
        draftStore += dinner()
        draftStore += plain(30)
        loadedWithCard()

        val items = viewModel.uiState.value.draftItems
        assertEquals(3, items.size)
        assertEquals(5, (items[0] as DraftItem.Row).draft.id)
        assertEquals(listOf(21, 22, 23), (items[1] as DraftItem.Bundle).card.lines.map { it.id })
        assertEquals(30, (items[2] as DraftItem.Row).draft.id)
        // Loading the tab wrote nothing: a bundle counts for nothing until
        // Approved.
        assertTrue(calls.none { it.method != "GET" })
        assertTrue(viewModel.uiState.value.transactions.isEmpty())
    }

    @Test
    fun `a mirrored pair's bundle key never makes a card`() = runBlocking {
        draftStore += line(4, TransactionType.TRANSFER, source = null, destination = 11, key = "mirror:k", kind = DraftBundleKind.MIRROR)
            .copy(origin = DraftOrigin.MIRROR)
        draftStore += dinner()
        loadedWithCard()

        val items = viewModel.uiState.value.draftItems
        assertEquals(4, (items[0] as DraftItem.Row).draft.id)
        assertEquals(2, items.size)
    }

    @Test
    fun `the card asks once for the paying Wallet and my Category, started from the lines`() = runBlocking {
        draftStore += dinner()
        loadedWithCard()

        assertNull(card.payer)
        assertTrue(card.asksWallet)
        assertTrue(card.asksCategory)
        assertEquals(1, card.walletId)
        assertEquals(7, card.categoryId)
        // Only my own active Wallets are offered.
        assertEquals(listOf(1), card.payingWallets.map { it.id })
    }

    @Test
    fun `a bundle with one Expense on a Contact Wallet was paid by that contact and asks no Wallet`() = runBlocking {
        draftStore += line(21, TransactionType.EXPENSE, walletId = 11)
        loadedWithCard()

        assertEquals(11, card.payer?.id)
        assertFalse(card.asksWallet)
        assertTrue(card.asksCategory)
    }

    // --- Approve ---

    @Test
    fun `Approve sends the card's Wallet and Category with the bundle Approve, and every line goes`() = runBlocking {
        walletStore += wallet(3, "Cash", WalletType.CASH)
        draftStore += dinner(sourceWallet = null)
        loadedWithCard()
        assertNull(card.walletId)

        viewModel.bundles.onWalletChange(KEY, 3)
        viewModel.bundles.onCategoryChange(KEY, null)
        viewModel.bundles.onCategoryChange(KEY, 7)
        viewModel.bundles.approve(KEY)

        awaitState { s -> s.draftItems.isEmpty() && s.transactions.size == 3 }
        val approve = callsTo("POST", "/api/draft-transactions/bundles/$KEY/approve").single()
        val body = json.parseToJsonElement(approve.body).jsonObject
        assertEquals(3, body["wallet_id"]!!.jsonPrimitive.int)
        assertEquals(7, body["category_id"]!!.jsonPrimitive.int)
        // No single Approve, no plain Shared Expense.
        assertTrue(calls.none { it.path.matches(Regex("/api/draft-transactions/\\d+.*")) })
        assertTrue(callsTo("POST", "/api/shared-expenses").isEmpty())
    }

    @Test
    fun `Approve with no paying Wallet chosen is a Field Error on the card and sends nothing`() = runBlocking {
        walletStore += wallet(3, "Cash", WalletType.CASH)
        draftStore += dinner(sourceWallet = null)
        loadedWithCard()

        viewModel.bundles.approve(KEY)

        assertEquals("Choose a wallet.", card.walletError?.english())
        assertTrue(calls.none { it.method == "POST" })
    }

    @Test
    fun `a card a contact paid for sends no Wallet`() = runBlocking {
        draftStore += line(21, TransactionType.EXPENSE, walletId = 11)
        loadedWithCard()

        viewModel.bundles.approve(KEY)

        awaitState { s -> s.draftItems.isEmpty() }
        val body = json.parseToJsonElement(callsTo("POST", "/api/draft-transactions/bundles/$KEY/approve").single().body).jsonObject
        assertNull(body["wallet_id"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `any other refusal stays on the card and the bundle stays`() = runBlocking {
        draftStore += dinner()
        loadedWithCard()
        bundleApproveStatus = 500

        viewModel.bundles.approve(KEY)

        awaitState { card.error != null && !card.approving }
        assertEquals("Could not approve the draft.", card.error?.english())
        assertEquals(3, card.lines.size)
        assertNull(viewModel.uiState.value.modal)
    }

    // --- The Shared Expense form as fallback ---

    @Test
    fun `a card with a person still to choose opens the Shared Expense form pre-filled, whose Save completes the bundle`() = runBlocking {
        draftStore += dinner(destination12 = null)
        loadedWithCard()

        viewModel.bundles.approve(KEY)

        awaitState { it.modal?.error != null }
        val modal = viewModel.uiState.value.modal!!
        assertEquals(KEY, modal.bundleKey)
        assertEquals(
            "This shared expense is missing an amount, a date or a person: complete it in the form.",
            modal.error?.english(),
        )
        assertEquals("60.00", modal.amount)
        assertEquals("2026-12-04", modal.date)
        assertEquals("Dinner", modal.description)
        assertEquals(1, modal.walletId)
        assertEquals(7, modal.categoryId)
        val sharedExpense = viewModel.uiState.value.sharedExpenseView!!
        // The person still to choose is left out, for me to add; the Shares
        // (20 each, with one missing) are no equal split of 60 — typed.
        assertEquals(listOf(11), sharedExpense.people.map { it.wallet.id })
        assertTrue(sharedExpense.typed)
        assertEquals("20.00", sharedExpense.myTypedShare)
        // The bundle's form keeps the switch on: it cannot become a plain
        // Expense, and Save cannot leave the Drafts behind.
        viewModel.sharedExpense.onToggle()
        assertNotNull(viewModel.uiState.value.modal!!.sharedExpense)
        assertFalse(viewModel.uiState.value.modal!!.sharedExpenseOffered)

        viewModel.sharedExpense.onAdd(12)
        viewModel.sharedExpense.onShareChange(12, "20.00")
        viewModel.submit()

        awaitState { s -> s.modal == null && s.draftItems.isEmpty() }
        val approve = callsTo("POST", "/api/draft-transactions/bundles/$KEY/approve")
        assertEquals(2, approve.size)
        val form = json.parseToJsonElement(approve.last().body).jsonObject["shared_expense"]!!.jsonObject
        assertEquals("60.00", form["amount"]!!.jsonPrimitive.content)
        assertEquals(1, form["wallet_id"]!!.jsonPrimitive.int)
        assertEquals(listOf(11, 12), form["contact_wallet_ids"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals(listOf("20.00", "20.00"), form["contact_shares"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("20.00", form["my_share"]!!.jsonPrimitive.content)
        assertEquals(1, (json.parseToJsonElement(approve.last().body) as JsonObject).size)
        assertTrue(callsTo("POST", "/api/shared-expenses").isEmpty())
    }

    @Test
    fun `a frozen paying Wallet opens the form with the rule, an equal split kept equal`() = runBlocking {
        draftStore += dinner(sourceWallet = 2)
        draftStore.replaceAll { it.copy(amount = "20.00") }
        walletStore.replaceAll { if (it.id == 2) it.copy(frozen = false) else it }
        createViewModel()
        awaitState { s -> s.draftItems.isNotEmpty() && s.wallets.isNotEmpty() }
        assertEquals(2, card.walletId)
        walletStore.replaceAll { if (it.id == 2) it.copy(frozen = true) else it }

        viewModel.bundles.approve(KEY)

        awaitState { it.modal?.error != null }
        val modal = viewModel.uiState.value.modal!!
        assertEquals("One of the wallets involved is frozen: frozen wallets are read-only.", modal.error?.english())
        val sharedExpense = viewModel.uiState.value.sharedExpenseView!!
        assertFalse(sharedExpense.typed)
        assertTrue(sharedExpense.includeMe)
        assertEquals(listOf(11, 12), sharedExpense.people.map { it.wallet.id })
    }

    // --- Discard ---

    @Test
    fun `Discard drops the whole bundle at once with one request`() = runBlocking {
        draftStore += plain(5)
        draftStore += dinner()
        loadedWithCard()

        viewModel.bundles.discard(KEY)

        assertEquals(listOf(5), viewModel.uiState.value.draftItems.map { (it as DraftItem.Row).draft.id })
        withTimeout(5_000) { while (callsTo("DELETE", "/api/draft-transactions/bundles/$KEY").isEmpty()) kotlinx.coroutines.delay(10) }
        assertEquals(1, callsTo("DELETE", "/api/draft-transactions/bundles/$KEY").size)
        assertTrue(calls.none { it.method == "DELETE" && it.path != "/api/draft-transactions/bundles/$KEY" })
    }

    @Test
    fun `a failed Discard puts the card back with a message`() = runBlocking {
        draftStore += dinner()
        loadedWithCard()
        bundleDiscardStatus = 500

        viewModel.bundles.discard(KEY)

        awaitState { s -> s.draftError != null && s.draftItems.isNotEmpty() }
        assertEquals("Could not discard the draft.", viewModel.uiState.value.draftError?.english())
        assertEquals(listOf(21, 22, 23), card.lines.map { it.id })
    }

    private companion object {
        const val KEY = "shared-expense:abc123"
    }
}
