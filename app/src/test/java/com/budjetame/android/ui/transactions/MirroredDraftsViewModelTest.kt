package com.budjetame.android.ui.transactions

import androidx.lifecycle.viewModelScope
import com.budjetame.android.MainDispatcherRule
import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.CategoryApi
import com.budjetame.android.data.api.DataVersionClock
import com.budjetame.android.data.api.DraftTransactionApi
import com.budjetame.android.data.api.DraftTransactionDto
import com.budjetame.android.data.api.MirrorOwnLeg
import com.budjetame.android.data.api.MirrorSide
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
import com.budjetame.android.data.api.isMirror
import com.budjetame.android.data.api.mirrorOwnLeg
import com.budjetame.android.data.api.mirrorSide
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
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
 * Mirrored Draft Transactions on the Transactions tab (issue #93, web #156),
 * at the HTTP seam: the TransactionsViewModel drives the real repositories
 * against a MockWebServer that serves the server's Draft rows as they arrive
 * from the other side of a Contact link — `origin: "mirror"`, `entered_by`,
 * `own_wallet_field` — and runs just enough of the server's mirror rules:
 * Approve keeps type, amount, date and the Contact Wallet fixed
 * (`draft.fixed_by_mirror`), a missing own Wallet is refused by the ledger's
 * rule, and Discard of a mirrored Draft is refused (`draft.no_discard`).
 */
class MirroredDraftsViewModelTest {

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
        walletStore += WalletDto(1, "Card", WalletType.CHECKING, "100.00", false, "2026-08-01T10:00:00Z")
        walletStore += WalletDto(2, "Cash", WalletType.CASH, "20.00", false, "2026-08-01T10:00:00Z")
        walletStore += WalletDto(5, "Chicca", WalletType.CONTACT, "0.00", false, "2026-08-01T10:00:00Z")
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
        val draftPath = Regex("/api/draft-transactions/(\\d+)")
        val approvePath = Regex("/api/draft-transactions/(\\d+)/approve")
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
            method == "POST" && approvePath.matches(path) ->
                approve(approvePath.find(path)!!.groupValues[1].toInt(), body)
            method == "DELETE" && draftPath.matches(path) -> {
                val id = draftPath.find(path)!!.groupValues[1].toInt()
                val draft = draftStore.find { it.id == id }
                when {
                    draft == null -> jsonResponse(403, """{"detail":"Draft transaction not found"}""")
                    draft.isMirror -> jsonResponse(422, NO_DISCARD)
                    else -> {
                        draftStore.remove(draft)
                        MockResponse().setResponseCode(204)
                    }
                }
            }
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
            // The mirror keeps its type, amount, date and Contact Wallet; a
            // value equal to the Draft's is fine — the form sends them all.
            val contactSlotChanged = when (draft.mirrorOwnLeg) {
                MirrorOwnLeg.SOURCE -> create.destination_wallet_id != draft.destination_wallet_id
                MirrorOwnLeg.DESTINATION -> create.source_wallet_id != draft.source_wallet_id
                null -> create.wallet_id != draft.wallet_id
            }
            if (draft.isMirror &&
                (create.type != draft.type || create.amount != draft.amount || create.date != draft.date || contactSlotChanged)
            ) {
                return jsonResponse(422, FIXED_BY_MIRROR)
            }
            draft.copy(
                source_wallet_id = create.source_wallet_id,
                destination_wallet_id = create.destination_wallet_id,
                wallet_id = create.wallet_id,
                category_id = create.category_id,
                description = create.description,
            )
        }
        if (fields.type == TransactionType.TRANSFER &&
            (fields.source_wallet_id == null || fields.destination_wallet_id == null)
        ) {
            return jsonResponse(422, TRANSFER_WALLETS)
        }
        val created = TransactionDto(
            id = (transactionStore.maxOfOrNull { it.id } ?: 0) + 1,
            type = fields.type!!,
            amount = fields.amount!!,
            date = fields.date!!,
            wallet_id = fields.wallet_id,
            source_wallet_id = fields.source_wallet_id,
            destination_wallet_id = fields.destination_wallet_id,
            category_id = fields.category_id,
            description = fields.description,
            created_at = "2026-12-04T10:00:00Z",
            mirror_role = "twin",
            mirror_key = "0123456789abcdef0123456789abcdef",
        )
        transactionStore.add(created)
        draftStore.removeIf { it.id == id }
        return jsonResponse(201, json.encodeToString(created))
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    // --- Fixtures and waits ---

    /** What Chicca's Expense on her Contact Wallet for me arrives as: a
     * Transfer from a Wallet of mine (to choose) to my Contact Wallet for
     * her, with her Description. */
    private fun mirroredTransfer(id: Int = 9) = DraftTransactionDto(
        id = id,
        type = TransactionType.TRANSFER,
        amount = "18.00",
        date = "2026-12-03",
        destination_wallet_id = 5,
        description = "Cinema",
        created_at = "2026-12-04T09:00:00Z",
        origin = "mirror",
        bundle_key = "mirror:abc",
        bundle_kind = "mirror",
        entered_by = "Chicca",
        own_wallet_field = "source_wallet_id",
    )

    /** A mirrored Draft with no own leg: an Expense on my Contact Wallet. */
    private fun mirroredExpense(id: Int = 10) = DraftTransactionDto(
        id = id,
        type = TransactionType.EXPENSE,
        amount = "12.00",
        date = "2026-12-03",
        wallet_id = 5,
        created_at = "2026-12-04T09:00:00Z",
        origin = "mirror",
        entered_by = "Chicca",
    )

    private fun assistantDraft(id: Int = 3) = DraftTransactionDto(
        id = id,
        type = TransactionType.EXPENSE,
        amount = "30.00",
        date = "2026-12-02",
        wallet_id = 1,
        created_at = "2026-12-04T09:00:00Z",
    )

    private suspend fun awaitState(predicate: (TransactionsViewModel.UiState) -> Boolean) {
        withTimeout(5_000) { viewModel.uiState.first(predicate) }
    }

    private fun callsTo(method: String, path: String): List<RecordedCall> =
        calls.toList().filter { it.method == method && it.path == path }

    // --- The pinned row ---

    @Test
    fun `a mirrored draft is pinned with its author and no discard, beside the assistant's`() = runBlocking {
        draftStore += assistantDraft()
        draftStore += mirroredTransfer()
        createViewModel()

        awaitState { !it.loading && it.drafts.size == 2 }

        val (assistant, mirror) = viewModel.uiState.value.drafts
        assertTrue(mirror.isMirror)
        assertEquals("Chicca", mirror.entered_by)
        assertFalse(mirror.offersDiscard)
        assertEquals(MirrorOwnLeg.SOURCE, mirror.mirrorOwnLeg)
        assertEquals("Chicca recorded this with you", mirroredDraftAuthorLine(mirror)?.english())
        assertEquals(
            "No Discard. Wrong? Talk to Chicca: only they can correct or delete it.",
            mirroredDraftNoDiscardLine(mirror)?.english(),
        )
        // The Assistant's Drafts keep Discard and say nothing of an author.
        assertTrue(assistant.offersDiscard)
        assertNull(mirroredDraftAuthorLine(assistant))
        // A Draft is no Transaction: nothing in the ledger, nothing written.
        assertTrue(viewModel.uiState.value.transactions.isEmpty())
        assertTrue(calls.none { it.method != "GET" })
    }

    @Test
    fun `discard never reaches the server for a mirrored draft`() = runBlocking {
        draftStore += mirroredTransfer()
        createViewModel()
        awaitState { it.drafts.isNotEmpty() }

        viewModel.discardDraft(viewModel.uiState.value.drafts.single())

        assertEquals(listOf(9), viewModel.uiState.value.drafts.map { it.id })
        assertTrue(calls.none { it.method == "DELETE" })
    }

    // --- Approve ---

    @Test
    fun `a refused one-tap approve opens the form with everything but my own wallet locked`() = runBlocking {
        draftStore += mirroredTransfer()
        createViewModel()
        awaitState { it.drafts.isNotEmpty() }

        viewModel.approveDraft(viewModel.uiState.value.drafts.single())

        awaitState { it.modal != null }
        val modal = viewModel.uiState.value.modal!!
        assertEquals(9, modal.approving?.id)
        assertTrue(modal.fixedByMirror)
        assertEquals(MirrorOwnLeg.SOURCE, modal.mirrorOwnLeg)
        assertEquals(TransactionType.TRANSFER, modal.type)
        assertEquals("18.00", modal.amount)
        assertEquals("2026-12-03", modal.date)
        // The Contact Wallet is the Draft's; my own leg starts on a Wallet of
        // mine, never on a Contact Wallet.
        assertEquals(5, modal.destinationWalletId)
        assertEquals(1, modal.sourceWalletId)
        assertEquals("Cinema", modal.description)
        // The server's rule, said from the catalog by its code (#89).
        assertEquals("A transfer needs a wallet it leaves and a wallet it reaches.", modal.error?.english())
        assertEquals(listOf(9), viewModel.uiState.value.drafts.map { it.id })
    }

    @Test
    fun `a codeless refusal asks me to pick my wallet, or my category when there is no own leg`() = runBlocking {
        draftStore += mirroredTransfer()
        draftStore += mirroredExpense()
        approveRefusal = """{"detail":"Something the catalog does not know"}"""
        createViewModel()
        awaitState { it.drafts.size == 2 }

        viewModel.approveDraft(viewModel.uiState.value.drafts.first { it.id == 9 })
        awaitState { it.modal?.approving?.id == 9 }
        assertEquals(
            "Choose which of your wallets this moves, then save.",
            viewModel.uiState.value.modal?.error?.english(),
        )
        viewModel.closeModal()

        viewModel.approveDraft(viewModel.uiState.value.drafts.first { it.id == 10 })
        awaitState { it.modal?.approving?.id == 10 }
        val modal = viewModel.uiState.value.modal!!
        assertEquals("Choose your category for this share, then save.", modal.error?.english())
        assertNull(modal.mirrorOwnLeg)
        assertEquals(5, modal.walletId)
    }

    @Test
    fun `edit of a mirrored draft with my own leg hints to pick my wallet, an assistant draft hints nothing`() =
        runBlocking {
            draftStore += mirroredTransfer()
            draftStore += assistantDraft()
            createViewModel()
            awaitState { it.drafts.size == 2 }

            viewModel.editDraft(viewModel.uiState.value.drafts.first { it.id == 9 })
            val mirror = viewModel.uiState.value.modal!!
            assertEquals("Choose which of your wallets this moves, then save.", mirror.hint?.english())
            assertNull(mirror.error)
            viewModel.closeModal()

            viewModel.editDraft(viewModel.uiState.value.drafts.first { it.id == 3 })
            assertNull(viewModel.uiState.value.modal!!.hint)
        }

    @Test
    fun `the locked fields ignore edits, my own leg does not`() = runBlocking {
        draftStore += mirroredTransfer()
        createViewModel()
        awaitState { it.drafts.isNotEmpty() }
        viewModel.editDraft(viewModel.uiState.value.drafts.single())
        awaitState { it.modal != null }

        viewModel.onTypeChange(TransactionType.EXPENSE)
        viewModel.onAmountChange("99")
        viewModel.onDateChange("2026-12-01")
        viewModel.onDestinationWalletChange(1)
        viewModel.onSourceWalletChange(2)

        val modal = viewModel.uiState.value.modal!!
        assertEquals(TransactionType.TRANSFER, modal.type)
        assertEquals("18.00", modal.amount)
        assertEquals("2026-12-03", modal.date)
        assertEquals(5, modal.destinationWalletId)
        assertEquals(2, modal.sourceWalletId)
    }

    @Test
    fun `saving the form approves with my wallet and removes the draft`() = runBlocking {
        draftStore += mirroredTransfer()
        createViewModel()
        awaitState { it.drafts.isNotEmpty() }
        viewModel.approveDraft(viewModel.uiState.value.drafts.single())
        awaitState { it.modal != null }

        viewModel.onSourceWalletChange(2)
        viewModel.submit()

        // The write bumps the data version: the ledger reloads with my half.
        awaitState { it.modal == null && it.drafts.isEmpty() && it.transactions.size == 1 }
        val body = json.parseToJsonElement(
            callsTo("POST", "/api/draft-transactions/9/approve").last().body,
        ).jsonObject
        assertEquals(2, body["source_wallet_id"]!!.jsonPrimitive.int)
        assertEquals(5, body["destination_wallet_id"]!!.jsonPrimitive.int)
        val saved = viewModel.uiState.value.transactions.single()
        assertEquals(MirrorSide.TWIN, saved.mirrorSide)
        assertEquals("Mirror of their transaction", mirrorSideLine(saved)?.english())
    }

    @Test
    fun `a fixed_by_mirror refusal is said from the catalog in the form`() = runBlocking {
        draftStore += mirroredTransfer()
        approveRefusal = FIXED_BY_MIRROR
        createViewModel()
        awaitState { it.drafts.isNotEmpty() }
        viewModel.editDraft(viewModel.uiState.value.drafts.single())
        awaitState { it.modal != null }

        viewModel.submit()

        awaitState { it.modal?.error != null }
        assertEquals(
            "This draft keeps its amount, date and Contact wallet: only your own wallet can be chosen.",
            viewModel.uiState.value.modal?.error?.english(),
        )
        assertEquals(listOf(9), viewModel.uiState.value.drafts.map { it.id })
    }

    // --- The other side's state on my Transactions ---

    @Test
    fun `my transactions on a linked contact wallet show the other side, the rest nothing`() = runBlocking {
        fun tx(id: Int, role: String?, state: String?) = TransactionDto(
            id = id,
            type = TransactionType.TRANSFER,
            amount = "10.00",
            date = "2026-12-01",
            source_wallet_id = 1,
            destination_wallet_id = 5,
            created_at = "2026-12-01T10:00:00Z",
            mirror_role = role,
            mirror_state = state,
        )
        transactionStore += tx(1, "origin", "pending")
        transactionStore += tx(2, "origin", "approved")
        transactionStore += tx(3, null, null)
        createViewModel()
        awaitState { it.transactions.size == 3 }

        val byId = viewModel.uiState.value.transactions.associateBy { it.id }
        assertEquals("Their side: pending", mirrorSideLine(byId.getValue(1))?.english())
        assertEquals("Their side: approved", mirrorSideLine(byId.getValue(2))?.english())
        assertNull(mirrorSideLine(byId.getValue(3)))

        // The edit form says the same.
        viewModel.openEdit(byId.getValue(1))
        awaitState { it.modal != null }
        assertEquals("Their side: pending", viewModel.uiState.value.modal?.mirrorSide?.let(::mirrorSideText)?.english())
    }

    private companion object {
        const val NO_DISCARD =
            """{"detail":"A Draft that came from another person cannot be discarded","code":"draft.no_discard","params":{}}"""
        const val FIXED_BY_MIRROR =
            """{"detail":"A Draft that mirrors a Transaction keeps its amount","code":"draft.fixed_by_mirror","params":{}}"""
        const val TRANSFER_WALLETS =
            """{"detail":"Transfers need source and destination Wallets","code":"transaction.transfer_wallets","params":{}}"""
    }
}
