package com.budjetame.android.ui.transactions

import androidx.lifecycle.viewModelScope
import com.budjetame.android.MainDispatcherRule
import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.CategoryApi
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
import com.budjetame.android.data.api.isChange
import com.budjetame.android.data.api.offersDiscard
import com.budjetame.android.data.api.offersEdit
import com.budjetame.android.data.category.ApiCategoryRepository
import com.budjetame.android.data.drafttransaction.ApiDraftTransactionRepository
import com.budjetame.android.data.location.DeviceLocation
import com.budjetame.android.data.recurringcost.ApiRecurringCostRepository
import com.budjetame.android.data.recurringincome.ApiRecurringIncomeRepository
import com.budjetame.android.data.transaction.ApiTransactionRepository
import com.budjetame.android.data.transaction.LatLng
import com.budjetame.android.data.wallet.ApiWalletRepository
import com.budjetame.android.ui.common.english
import com.budjetame.android.ui.undo.DeletedEntity
import com.budjetame.android.ui.undo.UndoSink
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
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
 * Mirror edits, deletions and Undo on the Transactions tab (issue #95, web
 * #158), at the HTTP seam: the TransactionsViewModel drives the real
 * repositories against a MockWebServer that serves a replacement or a
 * removal Draft — what the other person's edit or delete of a mirrored pair
 * arrives as — and runs the server's `approve-change`: a replacement
 * changes my Transaction in place, a removal removes it, a refusal names
 * its rule. My own pending correction reads "Your change: pending on their
 * side"; editing or deleting a mirrored Transaction is the ordinary PATCH
 * and DELETE, and its Undo sends back the pair's `mirror_key`.
 */
class MirrorChangesViewModelTest {

    /** This test's own data version (ADR-0002): a late write of another
     * test bumps the app's one, never this. */
    private val dataVersion = DataVersionClock()

    @get:Rule
    val mainRule = MainDispatcherRule()

    private data class RecordedCall(val method: String, val path: String, val body: String)

    private lateinit var server: MockWebServer
    private lateinit var viewModel: TransactionsViewModel
    private lateinit var transactionRepository: ApiTransactionRepository

    private val transactionStore = mutableListOf<TransactionDto>()
    private val walletStore = mutableListOf<WalletDto>()
    private val draftStore = mutableListOf<DraftTransactionDto>()
    private val calls = ConcurrentLinkedQueue<RecordedCall>()
    private val deleted = ConcurrentLinkedQueue<DeletedEntity>()

    /** A 422 `approve-change` answers instead of applying, when set. */
    private var changeRefusal: String? = null

    /** The changed Transaction carries the Cash warning, when set. */
    private var changeWarning = false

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
        walletStore += WalletDto(1, "Card", WalletType.CHECKING, "100.00", false, "2026-08-01T10:00:00Z")
        walletStore += WalletDto(5, "Chicca", WalletType.CONTACT, "0.00", false, "2026-08-01T10:00:00Z")
        transactionStore += myHalf
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        server.shutdown()
    }

    private fun createViewModel() {
        val client = ApiClient(server.url("/api/").toString(), dataVersion) { null }
        transactionRepository = ApiTransactionRepository(client.create(TransactionApi::class.java))
        viewModel = TransactionsViewModel(
            dataVersion = dataVersion,
            transactions = transactionRepository,
            wallets = ApiWalletRepository(client.create(WalletApi::class.java)),
            categories = ApiCategoryRepository(client.create(CategoryApi::class.java)),
            recurringCosts = ApiRecurringCostRepository(client.create(RecurringCostApi::class.java)),
            recurringIncomes = ApiRecurringIncomeRepository(client.create(RecurringIncomeApi::class.java)),
            drafts = ApiDraftTransactionRepository(client.create(DraftTransactionApi::class.java)),
            searchDebounceMillis = 0,
            location = NoLocation(),
            undoSink = UndoSink { deleted.add(it) },
        )
    }

    // --- The fake backend ---

    @Synchronized
    private fun route(request: RecordedRequest): MockResponse {
        val method = request.method ?: "GET"
        val path = request.requestUrl?.encodedPath ?: request.path.orEmpty()
        val body = request.body.readUtf8()
        calls.add(RecordedCall(method, path, body))
        val changePath = Regex("/api/draft-transactions/(\\d+)/approve-change")
        val transactionPath = Regex("/api/transactions/(\\d+)")
        return when {
            method == "GET" && path == "/api/wallets" -> jsonResponse(200, json.encodeToString(walletStore.toList()))
            method == "GET" && path == "/api/categories" -> jsonResponse(200, "[]")
            method == "GET" && path == "/api/recurring-costs" -> jsonResponse(200, "[]")
            method == "GET" && path == "/api/recurring-incomes" -> jsonResponse(200, "[]")
            method == "GET" && path == "/api/transactions" -> jsonResponse(
                200,
                json.encodeToString(TransactionPageDto(transactionStore.sortedByDescending { it.id }, null)),
            )
            method == "GET" && path == "/api/draft-transactions" ->
                jsonResponse(200, json.encodeToString(draftStore.sortedBy { it.id }))
            method == "POST" && changePath.matches(path) ->
                approveChange(changePath.find(path)!!.groupValues[1].toInt())
            method == "POST" && path.endsWith("/approve") ->
                jsonResponse(422, IS_CHANGE)
            method == "DELETE" && transactionPath.matches(path) -> {
                val id = transactionPath.find(path)!!.groupValues[1].toInt()
                // Mine goes; the server proposes the removal to the other side.
                transactionStore.removeIf { it.id == id }
                jsonResponse(200, """{"warning":false}""")
            }
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun approveChange(id: Int): MockResponse {
        val draft = draftStore.find { it.id == id }
            ?: return jsonResponse(403, """{"detail":"Draft transaction not found"}""")
        changeRefusal?.let { return jsonResponse(422, it) }
        draftStore.remove(draft)
        return if (draft.purpose == "removal") {
            transactionStore.removeIf { it.id == myHalf.id }
            jsonResponse(200, "[]")
        } else {
            // What they changed (the amount) lands on mine; the rest stays.
            val changed = myHalf.copy(amount = draft.amount!!, warning = changeWarning)
            transactionStore.replaceAll { if (it.id == myHalf.id) changed else it }
            jsonResponse(200, json.encodeToString(listOf(changed)))
        }
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    // --- Fixtures and waits ---

    /** My Approved half of what Chicca recorded: a Transfer to my Contact
     * Wallet for her, with my own Category-free Description kept. */
    private val myHalf = TransactionDto(
        id = 21,
        type = TransactionType.TRANSFER,
        amount = "18.00",
        date = "2026-12-03",
        source_wallet_id = 1,
        destination_wallet_id = 5,
        description = "Cinema",
        created_at = "2026-12-03T10:00:00Z",
        mirror_role = "twin",
        mirror_key = PAIR_KEY,
    )

    /** Chicca corrected the amount: my half as it would become. */
    private fun replacement(id: Int = 30) = DraftTransactionDto(
        id = id,
        type = TransactionType.TRANSFER,
        amount = "20.00",
        date = "2026-12-03",
        source_wallet_id = 1,
        destination_wallet_id = 5,
        description = "Cinema",
        created_at = "2026-12-04T09:00:00Z",
        origin = "mirror",
        purpose = "replacement",
        bundle_key = "mirror:$PAIR_KEY",
        bundle_kind = "mirror",
        entered_by = "Chicca",
    )

    /** Chicca deleted hers: my half as it is. */
    private fun removal(id: Int = 31) = replacement(id).copy(amount = "18.00", purpose = "removal")

    private suspend fun awaitState(predicate: (TransactionsViewModel.UiState) -> Boolean) {
        withTimeout(5_000) { viewModel.uiState.first(predicate) }
    }

    private fun callsTo(method: String, path: String): List<RecordedCall> =
        calls.toList().filter { it.method == method && it.path == path }

    // --- The pinned row ---

    @Test
    fun `a replacement is pinned saying what it changes, with approve only, and mine is untouched`() = runBlocking {
        draftStore += replacement()
        createViewModel()

        awaitState { !it.loading && it.drafts.isNotEmpty() && it.transactions.isNotEmpty() }

        val draft = viewModel.uiState.value.drafts.single()
        assertTrue(draft.isChange)
        assertFalse(draft.offersEdit)
        assertFalse(draft.offersDiscard)
        assertEquals(
            "Chicca corrected this transaction: Approve gives yours what they changed, and keeps the rest.",
            mirroredDraftAuthorLine(draft)?.english(),
        )
        assertEquals(
            "No Discard. Wrong? Talk to Chicca: only they can correct or delete it.",
            mirroredDraftNoDiscardLine(draft)?.english(),
        )
        assertEquals("18.00", viewModel.uiState.value.transactions.single().amount)
        assertTrue(calls.none { it.method != "GET" })
    }

    @Test
    fun `a removal is pinned saying what it removes`() = runBlocking {
        draftStore += removal()
        createViewModel()

        awaitState { it.drafts.isNotEmpty() }

        val draft = viewModel.uiState.value.drafts.single()
        assertTrue(draft.isChange)
        assertFalse(draft.offersEdit)
        assertEquals("Chicca deleted this transaction: Approve removes yours.", mirroredDraftAuthorLine(draft)?.english())
    }

    @Test
    fun `edit opens no form for a change draft`() = runBlocking {
        draftStore += replacement()
        createViewModel()
        awaitState { it.drafts.isNotEmpty() }

        viewModel.editDraft(viewModel.uiState.value.drafts.single())

        assertNull(viewModel.uiState.value.modal)
    }

    // --- Approve ---

    @Test
    fun `approving a replacement goes through approve-change with no body and changes mine in place`() = runBlocking {
        draftStore += replacement()
        createViewModel()
        awaitState { it.drafts.isNotEmpty() && it.transactions.isNotEmpty() }

        viewModel.approveDraft(viewModel.uiState.value.drafts.single())

        awaitState { it.drafts.isEmpty() && it.transactions.singleOrNull()?.amount == "20.00" }
        val call = callsTo("POST", "/api/draft-transactions/30/approve-change").single()
        assertEquals("", call.body)
        assertTrue(callsTo("POST", "/api/draft-transactions/30/approve").isEmpty())
        // The same Transaction, changed in place — no form opened.
        assertEquals(21, viewModel.uiState.value.transactions.single().id)
        assertNull(viewModel.uiState.value.modal)
        assertNull(viewModel.uiState.value.draftError)
        assertNull(viewModel.uiState.value.savedWarning)
    }

    @Test
    fun `approving a removal removes mine`() = runBlocking {
        draftStore += removal()
        createViewModel()
        awaitState { it.drafts.isNotEmpty() && it.transactions.isNotEmpty() }

        viewModel.approveDraft(viewModel.uiState.value.drafts.single())

        awaitState { it.drafts.isEmpty() && it.transactions.isEmpty() }
        assertEquals(1, callsTo("POST", "/api/draft-transactions/31/approve-change").size)
        assertNull(viewModel.uiState.value.modal)
    }

    @Test
    fun `a change that made a Cash wallet negative says so`() = runBlocking {
        changeWarning = true
        draftStore += replacement()
        createViewModel()
        awaitState { it.drafts.isNotEmpty() }

        viewModel.approveDraft(viewModel.uiState.value.drafts.single())

        awaitState { it.savedWarning != null }
        assertEquals("Saved — this made a Cash wallet negative.", viewModel.uiState.value.savedWarning?.english())
    }

    @Test
    fun `a refused change is said by its rule under the block, keeps mine, and opens no form`() = runBlocking {
        changeRefusal = WALLET_FROZEN
        draftStore += replacement()
        createViewModel()
        awaitState { it.drafts.isNotEmpty() && it.transactions.isNotEmpty() }

        viewModel.approveDraft(viewModel.uiState.value.drafts.single())

        awaitState { it.draftError != null }
        assertEquals(
            "One of the wallets involved is frozen: frozen wallets are read-only.",
            viewModel.uiState.value.draftError?.english(),
        )
        assertNull(viewModel.uiState.value.modal)
        awaitState { it.drafts.size == 1 }
        assertEquals("18.00", viewModel.uiState.value.transactions.single().amount)
    }

    @Test
    fun `a codeless refusal falls back to could not approve`() = runBlocking {
        changeRefusal = """{"detail":"Something else"}"""
        draftStore += replacement()
        createViewModel()
        awaitState { it.drafts.isNotEmpty() }

        viewModel.approveDraft(viewModel.uiState.value.drafts.single())

        awaitState { it.draftError != null }
        assertEquals("Could not approve the draft.", viewModel.uiState.value.draftError?.english())
        assertNull(viewModel.uiState.value.modal)
    }

    // --- My pending change ---

    @Test
    fun `my transaction with a change pending says so, on either half`() = runBlocking {
        transactionStore.clear()
        transactionStore += myHalf.copy(mirror_state = "change_pending")
        transactionStore += myHalf.copy(id = 22, mirror_role = "origin", mirror_state = "change_pending")
        transactionStore += myHalf.copy(id = 23, mirror_role = "origin", mirror_state = "approved")
        createViewModel()

        awaitState { it.transactions.size == 3 }

        val byId = viewModel.uiState.value.transactions.associateBy { it.id }
        assertEquals("Your change: pending on their side", mirrorChangePendingLine(byId.getValue(21))?.english())
        assertEquals("Your change: pending on their side", mirrorChangePendingLine(byId.getValue(22))?.english())
        assertNull(mirrorChangePendingLine(byId.getValue(23)))
        // The twin still says it is a mirror; the origin's side line gives
        // way to the pending change.
        assertEquals("Mirror of their transaction", mirrorSideLine(byId.getValue(21))?.english())
        assertNull(mirrorSideLine(byId.getValue(22)))
    }

    @Test
    fun `the edit form of a transaction with my change pending says so too`() = runBlocking {
        transactionStore.clear()
        transactionStore += myHalf.copy(id = 22, mirror_role = "origin", mirror_state = "change_pending")
        transactionStore += myHalf.copy(id = 23, mirror_role = "origin", mirror_state = "approved")
        createViewModel()
        awaitState { it.transactions.size == 2 }
        val byId = viewModel.uiState.value.transactions.associateBy { it.id }

        viewModel.openEdit(byId.getValue(22))
        assertEquals("Your change: pending on their side", viewModel.uiState.value.modal?.mirrorChange?.english())
        viewModel.closeModal()

        viewModel.openEdit(byId.getValue(23))
        assertNull(viewModel.uiState.value.modal?.mirrorChange)
    }

    // --- Delete and Undo ---

    @Test
    fun `deleting a mirrored transaction is the ordinary delete, and its undo sends the pair key back`() = runBlocking {
        createViewModel()
        awaitState { it.transactions.isNotEmpty() }

        viewModel.openEdit(viewModel.uiState.value.transactions.single())
        viewModel.onDeleteTap()

        awaitState { it.modal == null }
        val delete = callsTo("DELETE", "/api/transactions/21").single()
        assertEquals("", delete.body)
        val held = (deleted.single() as DeletedEntity.Transaction).row
        assertEquals(PAIR_KEY, held.mirror_key)

        // The Undo stack replays the held row through the repository.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls.add(RecordedCall(request.method!!, request.path!!, request.body.readUtf8()))
                return jsonResponse(201, json.encodeToString(myHalf))
            }
        }
        transactionRepository.undoTransaction(held)

        val undo = callsTo("POST", "/api/transactions/undo").single()
        val body = Json.parseToJsonElement(undo.body).jsonObject
        assertEquals(JsonPrimitive(PAIR_KEY), body["mirror_key"])
        assertFalse(body.containsKey("mirror_role"))
        assertFalse(body.containsKey("mirror_state"))
    }

    private companion object {
        const val PAIR_KEY = "0f3c9a7e5b1d4c2a8e6f0b9d7c5a3e1f"
        const val IS_CHANGE =
            """{"detail":"A correction is approved as a change","code":"draft.is_change","params":{}}"""
        const val WALLET_FROZEN =
            """{"detail":"Wallet is frozen","code":"wallet.frozen","params":{}}"""
    }
}
