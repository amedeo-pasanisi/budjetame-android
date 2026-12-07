package com.budjetame.android.ui.transactions

import androidx.lifecycle.viewModelScope
import com.budjetame.android.MainDispatcherRule
import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.CategoryApi
import com.budjetame.android.data.api.DataVersionClock
import com.budjetame.android.data.api.DraftTransactionApi
import com.budjetame.android.data.api.IntervalUnit
import com.budjetame.android.data.api.RecurringCostApi
import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringIncomeApi
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.RecurringKind
import com.budjetame.android.data.api.RecurringLinkDto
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
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * What each link row of the Transaction form says it will pay, and the
 * notice of a kind flip (web ADR-0041, web issue #166, ticket #101), at the
 * HTTP seam: the ViewModel through the real repositories against a
 * MockWebServer. The fake answers
 * `GET /recurring-{costs,incomes}/{id}/next-unpaid-occurrences` the way the
 * backend does: the definition's Unpaid, un-Skipped Occurrences in date
 * order, the pins of the links named by `freed_link_id` payable again, cut
 * at `count`. The phone derives no Occurrence: every expected date below is
 * one the test seeded.
 */
class LinkRowOccurrencesViewModelTest {

    private val dataVersion = DataVersionClock()

    @get:Rule
    val mainRule = MainDispatcherRule()

    /** One read of the next Unpaid Occurrences, as it reached the server. */
    private data class NextUnpaidCall(
        val kind: RecurringKind,
        val definitionId: Int,
        val count: String?,
        val freedLinkIds: List<String>,
    )

    private lateinit var server: MockWebServer
    private lateinit var viewModel: TransactionsViewModel

    private val walletStore = mutableListOf<WalletDto>()
    private val costStore = mutableListOf<RecurringCostDto>()
    private val incomeStore = mutableListOf<RecurringIncomeDto>()
    private val transactionStore = mutableListOf<TransactionDto>()

    /** Each definition's Unpaid, un-Skipped Occurrences, oldest first: a
     * Skipped one is simply not in the list. */
    private val unpaid = mutableMapOf<Pair<RecurringKind, Int>, List<String>>()
    private val nextUnpaidCalls = ConcurrentLinkedQueue<NextUnpaidCall>()
    private var nextUnpaidStatus = 200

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

    @Synchronized
    private fun route(request: RecordedRequest): MockResponse {
        val method = request.method ?: "GET"
        val url = request.requestUrl!!
        val path = url.encodedPath
        val nextUnpaidPath = Regex("/api/recurring-(costs|incomes)/(\\d+)/next-unpaid-occurrences")
        return when {
            method != "GET" -> MockResponse().setResponseCode(404)
            path == "/api/wallets" -> jsonResponse(200, json.encodeToString(walletStore.toList()))
            path == "/api/categories" -> jsonResponse(200, "[]")
            path == "/api/recurring-costs" -> jsonResponse(200, json.encodeToString(costStore.toList()))
            path == "/api/recurring-incomes" -> jsonResponse(200, json.encodeToString(incomeStore.toList()))
            path == "/api/transactions" ->
                jsonResponse(200, json.encodeToString(TransactionPageDto(transactionStore.toList(), null)))
            nextUnpaidPath.matches(path) -> {
                val (side, id) = nextUnpaidPath.find(path)!!.destructured
                val kind = if (side == "costs") RecurringKind.COST else RecurringKind.INCOME
                val freed = url.queryParameterValues("freed_link_id").filterNotNull()
                nextUnpaidCalls.add(NextUnpaidCall(kind, id.toInt(), url.queryParameter("count"), freed))
                if (nextUnpaidStatus != 200) return jsonResponse(nextUnpaidStatus, """{"detail":"boom"}""")
                val freedPins = transactionStore.flatMap { it.links }
                    .filter { it.kind == kind && it.definition_id == id.toInt() && it.id.toString() in freed }
                    .mapNotNull { it.occurrence_date }
                val dates = (unpaid[kind to id.toInt()].orEmpty() + freedPins).sorted()
                    .take(url.queryParameter("count")?.toInt() ?: 1)
                jsonResponse(200, json.encodeToString(dates))
            }
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    // --- Fixtures ---

    private fun wallet(id: Int, name: String, type: WalletType) =
        WalletDto(id, name, type, "100.00", false, "2026-08-01T10:00:00Z")

    /** A Recurring Cost whose Unpaid, un-Skipped Occurrences are [dates]:
     * the list reads the first one, the server answers them in order. */
    private fun seedCost(id: Int, name: String, vararg dates: String) {
        unpaid[RecurringKind.COST to id] = dates.toList()
        costStore += RecurringCostDto(
            id = id,
            name = name,
            amount = "10.00",
            interval_value = 1,
            interval_unit = IntervalUnit.MONTHS,
            start_date = "2026-01-01",
            next_due_date = dates.firstOrNull(),
            next_unpaid_occurrence_date = dates.firstOrNull(),
            created_at = "2026-01-01T10:00:00Z",
        )
    }

    private fun seedIncome(id: Int, name: String, vararg dates: String) {
        unpaid[RecurringKind.INCOME to id] = dates.toList()
        incomeStore += RecurringIncomeDto(
            id = id,
            name = name,
            amount = "10.00",
            interval_value = 1,
            interval_unit = IntervalUnit.MONTHS,
            start_date = "2026-01-01",
            next_due_date = dates.firstOrNull(),
            next_unpaid_occurrence_date = dates.firstOrNull(),
            created_at = "2026-01-01T10:00:00Z",
        )
    }

    private fun seedExpense(id: Int, vararg links: RecurringLinkDto) {
        transactionStore += TransactionDto(
            id = id,
            type = TransactionType.EXPENSE,
            amount = "90.00",
            date = "2026-12-07",
            wallet_id = 1,
            links = links.toList(),
            created_at = "2026-12-07T10:00:00Z",
        )
    }

    private fun costLink(id: Int, definitionId: Int, pin: String) =
        RecurringLinkDto(id, RecurringKind.COST, definitionId, pin)

    // --- Driving the form ---

    private suspend fun openCreate() {
        createViewModel()
        awaitState { !it.loading }
        viewModel.openCreate()
        awaitState { it.recurringCosts.size == costStore.size && it.recurringIncomes.size == incomeStore.size }
    }

    private suspend fun openEdit(id: Int) {
        createViewModel()
        awaitState { !it.loading }
        viewModel.openEdit(viewModel.uiState.value.transactions.first { it.id == id })
        awaitState { it.recurringCosts.size == costStore.size }
    }

    private suspend fun awaitState(predicate: (TransactionsViewModel.UiState) -> Boolean) {
        withTimeout(5_000) { viewModel.uiState.first(predicate) }
    }

    private fun modal() = viewModel.uiState.value.modal!!

    private fun linkRows(): List<LinkRow> = modal().linkRows

    /** The notice under the Recurring links field, as it reads in English. */
    private fun notice(): String? = modal().linksRemovedNotice()?.english()

    /** Link [definitionId] the way the form does: in the empty row, after
     * "Add another" once every row is taken. */
    private fun link(definitionId: Int) {
        if (linkRows().none { it.definitionId == null }) viewModel.links.onAddRow()
        viewModel.links.onPick(linkRows().first { it.definitionId == null }.key, definitionId)
    }

    /** The Occurrence date each row's caption names, row by row: what the
     * form renders (`paying` of the Recurring links field). */
    private fun shown(state: TransactionsViewModel.UiState = viewModel.uiState.value): List<String?> {
        val paying = state.payingOccurrenceDates()
        return state.modal!!.linkRows.map { paying[it.key] }
    }

    private suspend fun awaitShown(vararg dates: String?) {
        try {
            awaitState { it.modal != null && shown(it) == dates.toList() }
        } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("expected the rows to name ${dates.toList()}, they name ${shown()}", error)
        }
    }

    /** Let any read the form might still issue reach the server. */
    private suspend fun settle() = delay(300)

    // --- A kind flip says what it removed ---

    @Test
    fun `a kind flip on a new transaction clears the rows and says how many links it removed`() = runBlocking {
        walletStore += wallet(1, "Cash", WalletType.CASH)
        seedCost(1, "Internet", "2026-12-01")
        seedCost(2, "Gas", "2026-12-03")
        seedIncome(1, "Salary", "2026-12-05")
        openCreate()
        link(1)
        link(2)
        // An empty row is no link: it is not counted.
        viewModel.links.onAddRow()
        assertNull(notice())

        viewModel.onTypeChange(TransactionType.INCOME)

        assertEquals(listOf<Int?>(null), linkRows().map { it.definitionId })
        assertEquals(
            "2 recurring links were removed: the type or the wallets changed what this transaction can pay.",
            notice(),
        )
    }

    @Test
    fun `the notice stays while the rows are empty and goes once a row is picked again`() = runBlocking {
        walletStore += wallet(1, "Fideuram", WalletType.CHECKING)
        walletStore += wallet(2, "Cash", WalletType.CASH)
        walletStore += wallet(5, "Chiara", WalletType.CONTACT)
        seedCost(1, "Internet", "2026-12-01")
        seedIncome(1, "Salary", "2026-12-05")
        openCreate()
        link(1)
        viewModel.onTypeChange(TransactionType.INCOME)
        val one = "1 recurring link was removed: the type or the wallets changed what this transaction can pay."
        assertEquals(one, notice())

        // Typing elsewhere, an empty row more, a flip that had nothing to
        // clear — an own-to-own Transfer carries no link at all — and the
        // notice still says what went.
        viewModel.onAmountChange("12.00")
        viewModel.links.onPick(linkRows().single().key, null)
        viewModel.onTypeChange(TransactionType.TRANSFER)
        viewModel.onSourceWalletChange(1)
        viewModel.onDestinationWalletChange(2)
        assertEquals(one, notice())

        // To a Contact Wallet it pays Recurring Costs again: a pick ends it.
        viewModel.onDestinationWalletChange(5)
        assertEquals(one, notice())
        link(1)
        assertNull(notice())
    }

    @Test
    fun `a change that keeps the kind clears nothing and shows no notice`() = runBlocking {
        walletStore += wallet(1, "Fideuram", WalletType.CHECKING)
        walletStore += wallet(2, "Cash", WalletType.CASH)
        walletStore += wallet(5, "Chiara", WalletType.CONTACT)
        seedCost(1, "Internet", "2026-12-01")
        openCreate()
        link(1)

        viewModel.onWalletChange(2)
        viewModel.onAmountChange("12.00")
        viewModel.onDateChange("2026-12-08")
        assertEquals(listOf<Int?>(1), linkRows().map { it.definitionId })
        assertNull(notice())

        // An Expense and a Transfer to a Contact Wallet both pay Recurring
        // Costs — but a Transfer with no Wallets yet carries no link, so
        // the way there is a flip.
        viewModel.onTypeChange(TransactionType.TRANSFER)
        assertEquals(listOf<Int?>(null), linkRows().map { it.definitionId })
        assertEquals(1, modal().linksRemovedByFlip)
        // Back to an Expense is a flip too, with nothing picked to remove.
        viewModel.onTypeChange(TransactionType.EXPENSE)
        assertEquals(1, modal().linksRemovedByFlip)
    }

    @Test
    fun `an existing transaction never shows the notice`() = runBlocking {
        walletStore += wallet(1, "Cash", WalletType.CASH)
        seedCost(1, "Internet", "2026-12-01")
        seedIncome(1, "Salary", "2026-12-05")
        seedExpense(7, costLink(31, 1, "2026-11-01"))
        openEdit(7)

        // Type and Wallets are fixed on a recorded Transaction; were a
        // change of type to reach the form, its links would still stay.
        viewModel.onTypeChange(TransactionType.INCOME)
        viewModel.onWalletChange(1)

        assertEquals(listOf<Int?>(31), linkRows().map { it.linkId })
        assertNull(notice())
    }

    // --- Each row names the Occurrence it will pay ---

    @Test
    fun `one new row names what the list already says and asks the server nothing`() = runBlocking {
        walletStore += wallet(1, "Cash", WalletType.CASH)
        seedCost(1, "Internet", "2026-11-01", "2026-12-01")
        seedCost(2, "Gas", "2026-12-03")
        openCreate()

        link(1)
        link(2)

        assertEquals(listOf<String?>("2026-11-01", "2026-12-03"), shown())
        settle()
        assertEquals(emptyList<NextUnpaidCall>(), nextUnpaidCalls.toList())
    }

    @Test
    fun `the same definition in several rows names its consecutive unpaid occurrences`() = runBlocking {
        walletStore += wallet(1, "Cash", WalletType.CASH)
        // January to April, March Skipped: the server steps over it.
        seedCost(1, "Internet", "2026-01-01", "2026-02-01", "2026-04-01", "2026-05-01")
        seedCost(2, "Gas", "2026-12-03")
        openCreate()

        link(1)
        link(2)
        link(1)
        awaitShown("2026-01-01", "2026-12-03", "2026-02-01")
        link(1)
        awaitShown("2026-01-01", "2026-12-03", "2026-02-01", "2026-04-01")

        // Asked once per count, by definition, with nothing freed; Gas,
        // picked once, never.
        settle()
        assertEquals(
            listOf(
                NextUnpaidCall(RecurringKind.COST, 1, "2", emptyList()),
                NextUnpaidCall(RecurringKind.COST, 1, "3", emptyList()),
            ),
            nextUnpaidCalls.toList(),
        )
    }

    @Test
    fun `an income's rows ask the recurring incomes side`() = runBlocking {
        walletStore += wallet(1, "Cash", WalletType.CASH)
        // The same id on the other side must never answer.
        seedCost(1, "Internet", "2026-01-01", "2026-02-01")
        seedIncome(1, "Salary", "2026-06-27", "2026-07-27")
        openCreate()
        viewModel.onTypeChange(TransactionType.INCOME)

        link(1)
        link(1)

        awaitShown("2026-06-27", "2026-07-27")
        assertEquals(listOf(NextUnpaidCall(RecurringKind.INCOME, 1, "2", emptyList())), nextUnpaidCalls.toList())
    }

    @Test
    fun `removing a row moves the rows after it up without a new question`() = runBlocking {
        walletStore += wallet(1, "Cash", WalletType.CASH)
        seedCost(1, "Internet", "2026-01-01", "2026-02-01", "2026-03-01")
        openCreate()
        link(1)
        link(1)
        link(1)
        awaitShown("2026-01-01", "2026-02-01", "2026-03-01")
        val asked = nextUnpaidCalls.size

        // The first row goes: the two left pay January and February.
        viewModel.links.onRemove(linkRows().first().key)
        assertEquals(listOf<String?>("2026-01-01", "2026-02-01"), shown())
        // Changing the middle one to nothing leaves the last on February.
        viewModel.links.onRemove(linkRows().first().key)
        assertEquals(listOf<String?>("2026-01-01"), shown())

        settle()
        assertEquals(asked, nextUnpaidCalls.size)
    }

    @Test
    fun `a saved link names its pin and its definition cannot be changed`() = runBlocking {
        walletStore += wallet(1, "Cash", WalletType.CASH)
        seedCost(1, "Internet", "2026-12-01", "2027-01-01")
        seedCost(2, "Gas", "2026-12-03")
        seedExpense(7, costLink(31, 1, "2026-06-01"))
        openEdit(7)

        // The pin, whatever the list says is next now.
        assertEquals(listOf<String?>("2026-06-01"), shown())
        viewModel.links.onPick(linkRows().single().key, 2)
        viewModel.links.onPick(linkRows().single().key, null)
        assertEquals(listOf<Int?>(1), linkRows().map { it.definitionId })
        assertEquals(listOf<String?>("2026-06-01"), shown())

        // A new row beside it pays the oldest Unpaid one, as the list says.
        link(1)
        assertEquals(listOf<String?>("2026-06-01", "2026-12-01"), shown())
        settle()
        assertEquals(emptyList<NextUnpaidCall>(), nextUnpaidCalls.toList())
    }

    @Test
    fun `a saved link removed in the edit frees its occurrence for the rows added`() = runBlocking {
        walletStore += wallet(1, "Cash", WalletType.CASH)
        seedCost(1, "Internet", "2026-12-01", "2027-01-01")
        seedCost(2, "Gas", "2026-12-03")
        seedExpense(7, costLink(31, 1, "2026-06-01"), costLink(32, 2, "2026-11-03"))
        openEdit(7)

        // Internet's link goes and Internet is picked again: the Save frees
        // June first, so the new row pays June, not December — and until the
        // server says so the row names no date rather than the wrong one.
        viewModel.links.onRemove(linkRows().first { it.linkId == 31 }.key)
        link(1)
        assertTrue(shown() == listOf<String?>("2026-11-03", null) || shown() == listOf<String?>("2026-11-03", "2026-06-01"))
        awaitShown("2026-11-03", "2026-06-01")
        link(1)
        awaitShown("2026-11-03", "2026-06-01", "2026-12-01")

        // Gas's saved link is still there: nothing of Gas is freed.
        link(2)
        awaitShown("2026-11-03", "2026-06-01", "2026-12-01", "2026-12-03")
        settle()
        assertEquals(
            listOf(
                NextUnpaidCall(RecurringKind.COST, 1, "1", listOf("31")),
                NextUnpaidCall(RecurringKind.COST, 1, "2", listOf("31")),
            ),
            nextUnpaidCalls.toList(),
        )
    }

    @Test
    fun `a read that fails leaves the repeated row without a date and the form usable`() = runBlocking {
        walletStore += wallet(1, "Cash", WalletType.CASH)
        seedCost(1, "Internet", "2026-01-01", "2026-02-01")
        nextUnpaidStatus = 500
        openCreate()

        link(1)
        link(1)
        withTimeout(5_000) { while (nextUnpaidCalls.isEmpty()) delay(10) }
        settle()

        // The first row still says what the list says; the Save pays the
        // right Occurrences either way.
        assertEquals(listOf<String?>("2026-01-01", null), shown())
        assertNull(modal().error)
        assertEquals(listOf<Int?>(1, 1), linkRows().map { it.definitionId })
    }
}
