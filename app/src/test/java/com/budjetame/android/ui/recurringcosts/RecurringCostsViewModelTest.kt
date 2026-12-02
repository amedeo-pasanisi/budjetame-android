package com.budjetame.android.ui.recurringcosts

import com.budjetame.android.ui.common.english
import com.budjetame.android.MainDispatcherRule
import com.budjetame.android.data.api.TransactionApi
import com.budjetame.android.data.api.WalletApi
import com.budjetame.android.data.api.RecurringIncomeApi
import com.budjetame.android.data.recurringincome.ApiRecurringIncomeRepository
import com.budjetame.android.data.transaction.ApiTransactionRepository
import com.budjetame.android.data.wallet.ApiWalletRepository
import com.budjetame.android.ui.undo.DeletedEntity
import com.budjetame.android.ui.undo.UndoSink
import com.budjetame.android.ui.undo.UndoStack
import com.budjetame.android.ui.undo.undoReplayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.DataVersion
import com.budjetame.android.data.api.IntervalUnit
import com.budjetame.android.data.api.RecurringCostApi
import com.budjetame.android.data.api.RecurringCostCreateRequest
import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringCostUpdateRequest
import com.budjetame.android.data.api.RecurringOccurrenceDto
import com.budjetame.android.data.api.RecurringOccurrenceUpdateRequest
import com.budjetame.android.data.recurringcost.ApiRecurringCostRepository
import com.budjetame.android.ui.common.AmountInputMessages
import com.budjetame.android.ui.common.english
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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

/** The fixture creation day — the date the fake's create materializes for
 * an empty start date (ADR-0024). */
private const val CREATION_DAY = "2026-08-01"

/**
 * The Recurring Costs flow tested at the single seam (the HTTP API): the
 * ViewModel is driven through the real repository, Retrofit, OkHttp, and a
 * MockWebServer whose dispatcher is a small stateful fake of the
 * /recurring-costs resource — the list with the derived dates, the
 * create/PATCH/freeze writes with the backend's duplicate-name rule (names
 * unique per Account, case-insensitively) and the web's exact 409 message,
 * and the Occurrences read with its per-Occurrence skip write (web
 * ADR-0026): the read answers the section's rows from a per-definition
 * store, and a PUT flips the row's skipped state in that store — the
 * write's own data-version bump then refetches the list, so a test can
 * re-derive the definition's state behind the modal exactly like the
 * backend would. Request bodies are captured for assertions.
 */
class RecurringCostsViewModelTest {

    @get:Rule
    val mainRule = MainDispatcherRule()

    private data class RecordedCall(val method: String, val path: String, val body: String)

    private lateinit var server: MockWebServer
    private lateinit var viewModel: RecurringCostsViewModel

    private val store = mutableListOf<RecurringCostDto>()
    private val calls = ConcurrentLinkedQueue<RecordedCall>()
    private var nextId = 1
    private var listStatus = 200
    private var createStatus = 201
    private var updateStatus = 200
    private var freezeStatus = 200
    private var deleteStatus = 200
    private var deleteDetail = ""

    /** A raw list body served verbatim (when non-null): lets a test send a
     * definition JSON that the fixtures cannot produce — e.g. one still
     * carrying the backend's derived `overdue` field (web ADR-0025) or the
     * gone `next_skip_action` (web ADR-0026). */
    private var rawListBody: String? = null

    /** The Occurrences section's rows per definition (web ADR-0026): the
     * read answers the store verbatim — the server's order is
     * authoritative — and a skip write flips the row's own state in it,
     * exactly the backend's idempotent per-date write. */
    private val occurrenceStore = mutableMapOf<Int, MutableList<RecurringOccurrenceDto>>()
    private var occurrencesStatus = 200
    private var occurrencePutStatus = 200

    /** A test hook run by the fake after a successful per-Occurrence skip
     * write: lets a test re-derive the definition's state in the store
     * (badge, next due) the way the real backend recomputes it from the
     * stored skips — the write's data-version bump then refetches it. */
    private var onOccurrencePut: ((id: Int, date: String, skipped: Boolean) -> Unit)? = null

    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        store.clear()
        calls.clear()
        nextId = 1
        listStatus = 200
        createStatus = 201
        updateStatus = 200
        freezeStatus = 200
        deleteStatus = 200
        deleteDetail = ""
        rawListBody = null
        occurrenceStore.clear()
        occurrencesStatus = 200
        occurrencePutStatus = 200
        onOccurrencePut = null
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = route(request)
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private lateinit var client: ApiClient
    private lateinit var repository: ApiRecurringCostRepository

    private fun createViewModel(undo: UndoSink = UndoSink.None) {
        client = ApiClient(server.url("/api/").toString()) { null }
        repository = ApiRecurringCostRepository(client.create(RecurringCostApi::class.java))
        viewModel = RecurringCostsViewModel(repository, undo)
    }

    private fun route(request: RecordedRequest): MockResponse {
        val method = request.method ?: "GET"
        val path = request.requestUrl?.encodedPath ?: request.path.orEmpty()
        val body = request.body.readUtf8()
        calls.add(RecordedCall(method, path, body))

        return when {
            method == "GET" && path == "/api/recurring-costs" -> when {
                rawListBody != null -> jsonResponse(200, rawListBody!!)
                listStatus != 200 -> jsonResponse(listStatus, """{"detail":"boom"}""")
                else -> jsonResponse(200, json.encodeToString(store))
            }

            method == "POST" && path == "/api/recurring-costs" -> when {
                createStatus != 201 -> jsonResponse(
                    createStatus,
                    // A 409 is the duplicate name; a 422 a rule the catalogue does not know.
                    if (createStatus == 409) """{"detail":"A Recurring Cost with this name already exists"}""" else """{"detail":"Some rule"}""",
                )
                else -> {
                    val create = json.decodeFromString<RecurringCostCreateRequest>(body)
                    if (store.any { it.name.equals(create.name, ignoreCase = true) }) {
                        return jsonResponse(
                            409,
                            """{"detail":"A Recurring Cost with this name already exists"}""",
                        )
                    }
                    val cost = costDto(
                        id = nextId++,
                        name = create.name,
                        amount = create.amount,
                        intervalValue = create.interval_value,
                        intervalUnit = create.interval_unit,
                        // The backend's creation-time convenience (ADR-0024):
                        // an empty start date is set to the creation day.
                        startDate = create.start_date ?: CREATION_DAY,
                    )
                    store.add(cost)
                    jsonResponse(201, json.encodeToString(cost))
                }
            }

            method == "PATCH" && path.matches(Regex("/api/recurring-costs/\\d+")) -> {
                val id = path.removePrefix("/api/recurring-costs/").toInt()
                when {
                    updateStatus != 200 -> jsonResponse(
                        updateStatus,
                        """{"detail":"A Recurring Cost with this name already exists"}""",
                    )
                    else -> {
                        val update = json.decodeFromString<RecurringCostUpdateRequest>(body)
                        val index = store.indexOfFirst { it.id == id }
                        if (index < 0) return jsonResponse(403, """{"detail":"Recurring Cost not found"}""")
                        val existing = store[index]
                        if (store.any {
                                it.id != id && it.name.equals(update.name, ignoreCase = true)
                            }
                        ) {
                            return jsonResponse(
                                409,
                                """{"detail":"A Recurring Cost with this name already exists"}""",
                            )
                        }
                        val updated = existing.copy(
                            name = update.name,
                            amount = update.amount,
                            interval_value = update.interval_value,
                            interval_unit = update.interval_unit,
                            // An update always carries the start date: it can
                            // be changed, never unset (ADR-0024).
                            start_date = update.start_date,
                        )
                        store[index] = updated
                        jsonResponse(200, json.encodeToString(updated))
                    }
                }
            }

            method == "POST" && path.matches(Regex("/api/recurring-costs/\\d+/freeze")) -> {
                val id = path.removePrefix("/api/recurring-costs/").removeSuffix("/freeze").toInt()
                val index = store.indexOfFirst { it.id == id }
                when {
                    freezeStatus != 200 -> jsonResponse(freezeStatus, """{"detail":"boom"}""")
                    index < 0 -> MockResponse().setResponseCode(404)
                    else -> {
                        // The backend's freeze (ADR-0028): the definition
                        // becomes read-only and its derived state is gone.
                        val frozen = store[index].copy(
                            frozen = true,
                            next_due_date = null,
                            next_unpaid_occurrence_date = null,
                        )
                        store[index] = frozen
                        jsonResponse(200, json.encodeToString(frozen))
                    }
                }
            }

            method == "POST" && path.matches(Regex("/api/recurring-costs/\\d+/unfreeze")) -> {
                val id = path.removePrefix("/api/recurring-costs/").removeSuffix("/unfreeze").toInt()
                val index = store.indexOfFirst { it.id == id }
                when {
                    freezeStatus != 200 -> jsonResponse(freezeStatus, """{"detail":"boom"}""")
                    index < 0 -> MockResponse().setResponseCode(404)
                    else -> {
                        val unfrozen = store[index].copy(frozen = false)
                        store[index] = unfrozen
                        jsonResponse(200, json.encodeToString(unfrozen))
                    }
                }
            }

            method == "DELETE" && path.matches(Regex("/api/recurring-costs/\\d+")) -> when {
                deleteStatus != 200 -> jsonResponse(deleteStatus, """{"detail":"$deleteDetail"}""")
                else -> {
                    val id = path.removePrefix("/api/recurring-costs/").toInt()
                    val deleted = store.first { it.id == id }
                    store.remove(deleted)
                    jsonResponse(200, json.encodeToString(deleted))
                }
            }

            method == "POST" && path == "/api/recurring-costs/undo" -> {
                val back = json.decodeFromString<RecurringCostDto>(body)
                store.add(back)
                jsonResponse(201, json.encodeToString(back))
            }

            method == "GET" &&
                path.matches(Regex("/api/recurring-costs/\\d+/occurrences")) -> {
                val id = path.removePrefix("/api/recurring-costs/").substringBefore("/").toInt()
                when {
                    occurrencesStatus != 200 -> jsonResponse(
                        occurrencesStatus,
                        """{"detail":"boom"}""",
                    )
                    else -> jsonResponse(
                        200,
                        json.encodeToString(occurrenceStore[id].orEmpty()),
                    )
                }
            }

            method == "PUT" &&
                path.matches(Regex("/api/recurring-costs/\\d+/occurrences/[^/]+")) -> {
                val remainder = path.removePrefix("/api/recurring-costs/")
                val id = remainder.substringBefore("/").toInt()
                val date = remainder.removePrefix("$id/occurrences/")
                when {
                    occurrencePutStatus != 200 -> jsonResponse(
                        occurrencePutStatus,
                        """{"detail":"Could not skip a paid occurrence"}""",
                    )
                    else -> {
                        val update = json.decodeFromString<RecurringOccurrenceUpdateRequest>(body)
                        val rows = occurrenceStore.getOrPut(id) { mutableListOf() }
                        val index = rows.indexOfFirst { it.date == date }
                        if (index >= 0) {
                            rows[index] = rows[index].copy(skipped = update.skipped)
                        }
                        onOccurrencePut?.invoke(id, date, update.skipped)
                        jsonResponse(200, json.encodeToString(rows))
                    }
                }
            }

            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse()
            .setResponseCode(code)
            .setHeader("Content-Type", "application/json")
            .setBody(body)

    private fun seed(vararg costs: RecurringCostDto) {
        store.addAll(costs)
        costs.forEach { nextId = maxOf(nextId, it.id + 1) }
    }

    /** Every seeded definition carries the fixture creation day as its
     * start date (ADR-0024): a definition's start date is always present. */
    private fun costDto(
        id: Int,
        name: String,
        amount: String = "10.00",
        intervalValue: Int = 1,
        intervalUnit: IntervalUnit = IntervalUnit.MONTHS,
        startDate: String = CREATION_DAY,
        nextDue: String = "2026-09-05",
        nextUnpaid: String = "2026-09-05",
        backlog: Int = 0,
        frozen: Boolean = false,
    ) = RecurringCostDto(
        id = id,
        name = name,
        amount = amount,
        interval_value = intervalValue,
        interval_unit = intervalUnit,
        start_date = startDate,
        next_due_date = nextDue,
        next_unpaid_occurrence_date = nextUnpaid,
        backlog_count = backlog,
        frozen = frozen,
        created_at = "2026-08-01T10:00:00Z",
    )

    /** One Occurrences section row (web ADR-0026): the Occurrence's own
     * date and whether the user excused it. */
    private fun occurrence(date: String, skipped: Boolean = false) =
        RecurringOccurrenceDto(date = date, skipped = skipped)

    /** Seed a definition's Occurrences read; the section renders the rows
     * verbatim in this order (the server's order is authoritative). */
    private fun seedOccurrences(id: Int, vararg rows: RecurringOccurrenceDto) {
        occurrenceStore[id] = rows.toMutableList()
    }

    private suspend fun awaitLoaded() {
        withTimeout(5_000) { viewModel.uiState.first { !it.loading } }
    }

    private suspend fun awaitState(predicate: (RecurringCostsViewModel.UiState) -> Boolean) {
        withTimeout(5_000) { viewModel.uiState.first(predicate) }
    }

    private fun call(method: String, path: String): RecordedCall =
        calls.toList().first { it.method == method && it.path == path }

    private fun occurrenceCalls(): List<RecordedCall> =
        calls.toList().filter { it.path.contains("/occurrences") }

    // --- Load: the due-date order with the derived state intact ---

    @Test
    fun `the list loads ordered by the oldest unpaid occurrence with the backlog state`() = runBlocking {
        seed(
            // The server's next-due order. The screen's one order reads the
            // oldest Unpaid Occurrence instead (web issue #134): Rent is
            // paid ahead, Netflix is late, so Netflix comes first.
            costDto(1, "Rent", amount = "800.00", nextDue = "2026-09-01", nextUnpaid = "2026-10-01"),
            costDto(2, "Netflix", amount = "9.99", nextDue = "2026-09-15", nextUnpaid = "2026-08-15", backlog = 1),
        )
        createViewModel()
        awaitLoaded()

        val costs = viewModel.uiState.value.costs
        assertEquals(listOf(2, 1), costs.map { it.id })
        val netflix = costs.first { it.id == 2 }
        assertEquals(1, netflix.backlog_count)
        // The row's data is the API's derived state, never computed locally.
        assertEquals("2026-09-15", netflix.next_due_date)
        assertEquals("2026-08-15", netflix.next_unpaid_occurrence_date)
        assertFalse(viewModel.uiState.value.loading)
    }

    @Test
    fun `a definition JSON still carrying the backend's dropped derived fields parses like one without them`() = runBlocking {
        // The DTO dropped the derived `overdue` field (web ADR-0025 /
        // ticket #45) and the card's `next_skip_action` (web ADR-0026 /
        // ticket #46); a backend that still sends them (either deploy
        // order) must parse cleanly — the JSON config ignores unknown
        // keys — and the badge state reads from backlog_count alone.
        rawListBody = """
            [
              {
                "id": 1, "name": "Rent", "amount": "800.00",
                "interval_value": 1, "interval_unit": "months",
                "start_date": "2026-08-01", "next_due_date": "2026-09-01",
                "next_unpaid_occurrence_date": "2026-08-01",
                "backlog_count": 2, "overdue": true,
                "next_skip_action": "skip",
                "created_at": "2026-08-01T10:00:00Z"
              },
              {
                "id": 2, "name": "Netflix", "amount": "9.99",
                "interval_value": 1, "interval_unit": "months",
                "start_date": "2026-08-01", "next_due_date": "2026-09-05",
                "next_unpaid_occurrence_date": "2026-09-05",
                "backlog_count": 0,
                "next_skip_action": "skip",
                "created_at": "2026-08-01T10:00:00Z"
              }
            ]
        """.trimIndent()
        createViewModel()
        awaitLoaded()

        val costs = viewModel.uiState.value.costs
        assertEquals(listOf(1, 2), costs.map { it.id })
        assertEquals(2, costs.first { it.id == 1 }.backlog_count)
        assertEquals(0, costs.first { it.id == 2 }.backlog_count)
    }

    @Test
    fun `a write elsewhere refetches the list in the background`() = runBlocking {
        seed(costDto(1, "Rent", nextDue = "2026-09-01", backlog = 1))
        createViewModel()
        awaitLoaded()
        assertEquals(1, viewModel.uiState.value.costs.size)

        // A link paid on the Transactions tab bumps the version; the list's
        // derived state re-renders from the fresh API response (ADR-0002).
        store[0] = store[0].copy(
            backlog_count = 0,
            next_unpaid_occurrence_date = "2026-10-01",
        )
        DataVersion.bump()
        awaitState { it.costs.first().next_unpaid_occurrence_date == "2026-10-01" }
        val refreshed = viewModel.uiState.value.costs.first()
        assertEquals(0, refreshed.backlog_count)
    }

    // --- Create ---

    @Test
    fun `a created definition lands by its oldest unpaid occurrence, not by its next due date`() = runBlocking {
        // Netflix is due again in August but paid ahead: nothing owed
        // before October. The new Rent owes September (the fake's answer).
        seed(costDto(1, "Netflix", nextDue = "2026-08-20", nextUnpaid = "2026-10-01"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onNameChange("Rent")
        viewModel.onAmountChange("800.00")
        viewModel.submit()
        awaitState { it.modal == null && it.costs.size == 2 }

        assertEquals(listOf("Rent", "Netflix"), viewModel.uiState.value.costs.map { it.name })
        assertEquals("2026-09-05", viewModel.uiState.value.costs.first().next_unpaid_occurrence_date)
    }

    @Test
    fun `create defaults the draft to a monthly definition and sends it whole`() = runBlocking {
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        val modal = viewModel.uiState.value.modal!!
        // The web form's defaults: monthly, every 1, no start date (empty =
        // today at creation, ADR-0024), and no due-date override — the
        // override is gone from the model entirely.
        assertEquals(IntervalUnit.MONTHS, modal.intervalUnit)
        assertEquals("1", modal.intervalValue)
        assertEquals("", modal.startDate)
        assertFalse(modal.editing)

        viewModel.onNameChange("Rent")
        viewModel.onAmountChange("800.00")
        viewModel.onStartDateChange("2026-08-01")
        viewModel.submit()
        awaitState { it.modal == null && it.costs.any { c -> c.name == "Rent" } }

        val create = json.decodeFromString<RecurringCostCreateRequest>(call("POST", "/api/recurring-costs").body)
        assertEquals("Rent", create.name)
        assertEquals("800.00", create.amount)
        assertEquals(1, create.interval_value)
        assertEquals(IntervalUnit.MONTHS, create.interval_unit)
        assertEquals("2026-08-01", create.start_date)
        // The due-date override never reaches the wire (ADR-0024).
        assertFalse(call("POST", "/api/recurring-costs").body.contains("due_"))
        assertEquals(listOf("Rent"), viewModel.uiState.value.costs.map { it.name })
    }

    @Test
    fun `an unset start date stays off the create wire and the response carries the creation day`() = runBlocking {
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onNameChange("Rent")
        viewModel.onAmountChange("800.00")
        viewModel.submit()
        awaitState { it.modal == null }

        // "Start today" needs no typing: the request omits the empty start
        // date, and the fake backend materializes the creation day in the
        // stored definition it returns (ADR-0024).
        val body = call("POST", "/api/recurring-costs").body
        assertFalse(body.contains("start_date"))
        assertFalse(body.contains("due_"))
        val create = json.decodeFromString<RecurringCostCreateRequest>(body)
        assertNull(create.start_date)
        assertEquals(CREATION_DAY, viewModel.uiState.value.costs.single().start_date)
    }

    @Test
    fun `every interval unit carries only the start date — the override fields are gone from the wire`() = runBlocking {
        createViewModel()
        awaitLoaded()

        // A yearly definition with a start date — the old override pair's
        // (month+day) shape now lives in the start date alone (ADR-0024).
        viewModel.openCreate()
        viewModel.onNameChange("Car tax")
        viewModel.onAmountChange("200.00")
        viewModel.onIntervalUnitChange(IntervalUnit.YEARS)
        viewModel.onStartDateChange("2026-06-30")
        viewModel.submit()
        awaitState { it.modal == null }

        val create = json.decodeFromString<RecurringCostCreateRequest>(call("POST", "/api/recurring-costs").body)
        assertEquals(IntervalUnit.YEARS, create.interval_unit)
        assertEquals("2026-06-30", create.start_date)
        assertEquals("2026-06-30", viewModel.uiState.value.costs.single().start_date)
    }

    // --- Submit-and-validate (ADR-0009): Field Errors, never a dead Save ---

    @Test
    fun `an invalid create's Save reveals a Field Error under every wrong field and writes nothing`() = runBlocking {
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onAmountChange("abc")
        viewModel.onIntervalValueChange("0")
        // Validation never disables Save: only in-flight work does.
        assertTrue(viewModel.uiState.value.modal!!.canSave)
        viewModel.submit()

        val modal = viewModel.uiState.value.modal!!
        assertEquals(
            mapOf(
                RecurringCostFields.NAME to "Enter a name",
                RecurringCostFields.AMOUNT to AmountInputMessages.INVALID.english(),
                RecurringCostFields.INTERVAL to "The interval must be at least 1",
            ),
            modal.fieldErrors?.english(),
        )
        // Field Errors never mix with the server banner.
        assertNull(modal.error)
        assertTrue(calls.toList().none { it.method == "POST" })
    }

    @Test
    fun `the amount Field Error names what is wrong with the typed amount`() = runBlocking {
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onNameChange("Rent")
        listOf(
            "" to AmountInputMessages.EMPTY,
            "0" to AmountInputMessages.NOT_POSITIVE,
            "-5" to AmountInputMessages.NOT_POSITIVE,
            "1.2.3" to AmountInputMessages.INVALID,
        ).forEach { (typed, message) ->
            viewModel.onAmountChange(typed)
            viewModel.submit()
            assertEquals(
                "'$typed'",
                mapOf(RecurringCostFields.AMOUNT to message),
                viewModel.uiState.value.modal!!.fieldErrors,
            )
        }
        assertTrue(calls.toList().none { it.method == "POST" })
    }

    @Test
    fun `an empty, fractional, signed or non-numeric interval is below 1`() = runBlocking {
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onNameChange("Rent")
        viewModel.onAmountChange("5.00")
        listOf("", " ", "2.5", "-1", "+2", "abc").forEach { typed ->
            viewModel.onIntervalValueChange(typed)
            viewModel.submit()
            assertEquals(
                "'$typed'",
                mapOf(RecurringCostFields.INTERVAL to "The interval must be at least 1"),
                viewModel.uiState.value.modal!!.fieldErrors?.english(),
            )
        }
        assertTrue(calls.toList().none { it.method == "POST" })
    }

    @Test
    fun `Field Errors stay while typing and the next valid Save clears them and creates`() = runBlocking {
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.submit()
        val revealed = viewModel.uiState.value.modal!!.fieldErrors
        assertEquals(setOf(RecurringCostFields.NAME, RecurringCostFields.AMOUNT), revealed.keys)

        // Typing the fix never clears or recomputes them — only Save does.
        viewModel.onNameChange("Rent")
        viewModel.onAmountChange("800")
        assertEquals(revealed, viewModel.uiState.value.modal!!.fieldErrors)

        viewModel.submit()
        assertTrue(viewModel.uiState.value.modal?.fieldErrors.orEmpty().isEmpty())
        awaitState { it.modal == null }
        val create = json.decodeFromString<RecurringCostCreateRequest>(call("POST", "/api/recurring-costs").body)
        assertEquals("Rent", create.name)
    }

    @Test
    fun `a comma-decimal amount is a valid Amount Input and goes on the wire US-canonical`() = runBlocking {
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onNameChange("Gym")
        viewModel.onAmountChange("1.000,5")
        viewModel.submit()
        awaitState { it.modal == null }

        val create = json.decodeFromString<RecurringCostCreateRequest>(call("POST", "/api/recurring-costs").body)
        assertEquals("1000.5", create.amount)
    }

    @Test
    fun `a 422 shows the check-your-fields banner and never becomes a Field Error`() = runBlocking {
        createViewModel()
        awaitLoaded()

        createStatus = 422
        viewModel.openCreate()
        viewModel.onNameChange("Rent")
        viewModel.onAmountChange("800.00")
        viewModel.submit()
        awaitState { it.modal?.error != null }

        val modal = viewModel.uiState.value.modal!!
        assertEquals("Check the fields and try again.", modal.error?.english())
        assertTrue(modal.fieldErrors.isEmpty())
    }

    @Test
    fun `a duplicate name shows the web's exact message`() = runBlocking {
        seed(costDto(1, "Rent"))
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        viewModel.onNameChange("rent")
        viewModel.onAmountChange("800.00")
        viewModel.submit()
        awaitState { it.modal?.error != null }

        assertEquals(
            "A recurring cost with this name already exists.",
            viewModel.uiState.value.modal?.error?.english(),
        )
        assertEquals(1, viewModel.uiState.value.costs.size)
    }

    // --- Edit ---

    @Test
    fun `edit prefills the definition with its start date and the patch always carries the date`() = runBlocking {
        seed(
            costDto(
                1, "Rent", amount = "800.00", startDate = "2026-01-01",
                nextDue = "2026-09-15", nextUnpaid = "2026-09-15",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        val modal = viewModel.uiState.value.modal!!
        assertTrue(modal.editing)
        assertEquals("Rent", modal.name)
        assertEquals("800.00", modal.amount)
        assertEquals("1", modal.intervalValue)
        assertEquals(IntervalUnit.MONTHS, modal.intervalUnit)
        // The definition's one date, always present (ADR-0024).
        assertEquals("2026-01-01", modal.startDate)

        // The date can be changed — a whole-form PATCH carries the new one,
        // never a null (the old explicit-null clear is gone with the
        // override; the backend rejects it).
        viewModel.onStartDateChange("2026-02-01")
        viewModel.onNameChange("Rent (home)")
        viewModel.submit()
        awaitState { it.modal == null }

        val patch = call("PATCH", "/api/recurring-costs/1")
        assertFalse(patch.body.contains("null"))
        assertFalse(patch.body.contains("due_"))
        val update = json.decodeFromString<RecurringCostUpdateRequest>(patch.body)
        assertEquals("Rent (home)", update.name)
        assertEquals("800.00", update.amount)
        assertEquals("2026-02-01", update.start_date)
        // The row landed, re-sorted in place.
        assertEquals("Rent (home)", viewModel.uiState.value.costs.first().name)
        assertEquals("2026-02-01", viewModel.uiState.value.costs.first().start_date)
    }

    @Test
    fun `an edit's Save with an empty start date reveals its Field Error and patches only once re-picked`() = runBlocking {
        seed(
            costDto(
                1, "Rent", amount = "800.00", startDate = "2026-01-01",
                nextDue = "2026-09-15", nextUnpaid = "2026-09-15",
            ),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        // The start date can be changed, never unset (ADR-0024): an edit
        // with an empty date says so under the field instead of saving.
        viewModel.onStartDateChange("")
        viewModel.onNameChange("")
        viewModel.submit()

        assertEquals(
            mapOf(
                RecurringCostFields.NAME to "Enter a name",
                RecurringCostFields.START_DATE to "Choose a start date",
            ),
            viewModel.uiState.value.modal!!.fieldErrors?.english(),
        )
        assertTrue(calls.toList().none { it.method == "PATCH" })

        // Re-picking a date and naming it saves.
        viewModel.onStartDateChange("2026-01-01")
        viewModel.onNameChange("Rent")
        viewModel.submit()
        awaitState { it.modal == null }
        val update = json.decodeFromString<RecurringCostUpdateRequest>(call("PATCH", "/api/recurring-costs/1").body)
        assertEquals("2026-01-01", update.start_date)
    }

    @Test
    fun `an edit renaming onto another cost shows the web's exact message`() = runBlocking {
        seed(costDto(1, "Rent"), costDto(2, "Netflix"))
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 2 })
        viewModel.onNameChange("RENT")
        viewModel.submit()
        awaitState { it.modal?.error != null }

        assertEquals(
            "A recurring cost with this name already exists.",
            viewModel.uiState.value.modal?.error?.english(),
        )
        assertEquals("Netflix", viewModel.uiState.value.costs.first { it.id == 2 }.name)
    }

    // --- Freeze / unfreeze (ADR-0028) ---

    @Test
    fun `freeze is tap-again confirmed and moves the definition into the frozen state`() = runBlocking {
        seed(costDto(1, "Rent"), costDto(2, "Netflix"))
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        assertFalse(viewModel.uiState.value.modal!!.confirmingFreeze)
        viewModel.onFreezeTap()
        assertTrue(viewModel.uiState.value.modal!!.confirmingFreeze)
        viewModel.onFreezeTap()
        awaitState { it.modal == null }

        val call = calls.toList().first { it.path == "/api/recurring-costs/1/freeze" }
        assertEquals("POST", call.method)
        val frozen = viewModel.uiState.value.costs.first { it.id == 1 }
        assertTrue(frozen.frozen)
        // A frozen definition's derived state is gone (ADR-0028).
        assertNull(frozen.next_due_date)
        assertNull(frozen.next_unpaid_occurrence_date)
        // Both definitions stay listed.
        assertEquals(listOf(1, 2), viewModel.uiState.value.costs.map { it.id })
    }

    @Test
    fun `a failed freeze keeps the modal with the error`() = runBlocking {
        seed(costDto(1, "Rent"))
        createViewModel()
        awaitLoaded()

        freezeStatus = 500
        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        viewModel.onFreezeTap()
        viewModel.onFreezeTap()
        awaitState { it.modal?.error != null }

        assertEquals("Could not freeze the recurring cost.", viewModel.uiState.value.modal?.error?.english())
        assertEquals(1, viewModel.uiState.value.costs.size)
        assertFalse(viewModel.uiState.value.costs.first { it.id == 1 }.frozen)
    }

    @Test
    fun `a frozen definition cannot be frozen again and unfreezes with one tap`() = runBlocking {
        val frozen = costDto(1, "Rent", nextDue = "", nextUnpaid = "").copy(
            frozen = true,
            next_due_date = null,
            next_unpaid_occurrence_date = null,
        )
        seed(frozen)
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        // The modal's freeze control is gone for a frozen definition: the
        // freeze press is a no-op.
        viewModel.onFreezeTap()
        assertFalse(viewModel.uiState.value.modal!!.confirmingFreeze)
        assertFalse(calls.toList().any { it.path.endsWith("/freeze") })

        // Unfreeze restores editability in one tap (no confirm).
        viewModel.onUnfreezeTap()
        awaitState { it.modal == null }

        assertTrue(calls.toList().any { it.method == "POST" && it.path == "/api/recurring-costs/1/unfreeze" })
        assertFalse(viewModel.uiState.value.costs.first { it.id == 1 }.frozen)
    }

    // --- Delete (web ADR-0034) ---

    private fun frozenTrial() = costDto(1, "Trial", frozen = true).copy(
        next_due_date = null,
        next_unpaid_occurrence_date = null,
        freeze_date = "2026-08-10",
    )

    @Test
    fun `deleting a frozen recurring cost removes it and hands the deleted row to the undo stack`() = runBlocking {
        val trial = frozenTrial()
        seed(trial, costDto(2, "Rent"))
        val pushed = mutableListOf<DeletedEntity>()
        createViewModel(undo = UndoSink { pushed += it })
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.frozenCosts.single())
        viewModel.onDeleteTap()
        awaitState { it.modal == null && it.costs.none { definition -> definition.id == 1 } }

        assertTrue(calls.toList().any { it.method == "DELETE" && it.path == "/api/recurring-costs/1" })
        assertEquals(listOf<DeletedEntity>(DeletedEntity.RecurringCost(trial)), pushed)
        assertEquals("Recurring cost deleted", pushed.single().headline.english())
        assertEquals("Trial", pushed.single().label)
    }

    @Test
    fun `a recurring cost with linked transactions is refused inline`() = runBlocking {
        seed(frozenTrial())
        deleteStatus = 422
        deleteDetail = "3 transactions are linked to this recurring cost — unlink them first"
        val pushed = mutableListOf<DeletedEntity>()
        createViewModel(undo = UndoSink { pushed += it })
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.frozenCosts.single())
        viewModel.onDeleteTap()
        awaitState { it.modal?.deleteError != null }

        assertEquals(
            "3 transactions are linked to this recurring cost — unlink them first",
            viewModel.uiState.value.modal!!.deleteError?.english(),
        )
        assertFalse(viewModel.uiState.value.modal!!.deleting)
        assertEquals(listOf(1), viewModel.uiState.value.costs.map { it.id })
        assertTrue(pushed.isEmpty())
    }

    @Test
    fun `undo posts the deleted recurring cost back with its freeze date`() = runBlocking {
        val trial = frozenTrial()
        seed(trial)
        val scope = CoroutineScope(mainRule.dispatcher)
        lateinit var stack: UndoStack
        createViewModel(undo = { stack.pushDeleted(it) })
        stack = UndoStack(
            scope,
            System::currentTimeMillis,
            undoReplayer(
                ApiTransactionRepository(client.create(TransactionApi::class.java)),
                ApiWalletRepository(client.create(WalletApi::class.java)),
                repository,
                ApiRecurringIncomeRepository(client.create(RecurringIncomeApi::class.java)),
            ),
        )
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.frozenCosts.single())
        viewModel.onDeleteTap()
        // The Undo entry, not the list: the delete's data-version refetch
        // can empty the list before the push lands.
        val entry = withTimeout(5_000) { stack.state.first { it.entries.isNotEmpty() } }.entries.single()

        stack.undo(entry.key)
        withTimeout(5_000) { stack.restored.first { it != null } }
        awaitState { it.frozenCosts.any { definition -> definition.id == 1 } }

        val undo = calls.toList().first { it.method == "POST" && it.path == "/api/recurring-costs/undo" }
        assertEquals(trial, json.decodeFromString<RecurringCostDto>(undo.body))
        assertTrue(undo.body.contains(""""freeze_date":"2026-08-10""""))
        scope.cancel()
    }

    // --- Load error + retry ---

    @Test
    fun `a load failure shows the error and retry refetches`() = runBlocking {
        listStatus = 500
        createViewModel()
        awaitLoaded()
        assertEquals("Could not load your recurring costs.", viewModel.uiState.value.loadError?.english())

        listStatus = 200
        seed(costDto(1, "Rent"))
        viewModel.retry()
        awaitState { !it.loading && it.costs.isNotEmpty() }

        assertNull(viewModel.uiState.value.loadError)
        assertEquals("Rent", viewModel.uiState.value.costs.first().name)
    }

    // --- The Occurrences section (web ADR-0026) ---

    @Test
    fun `an edit open fetches the occurrences read and renders its rows verbatim`() = runBlocking {
        seed(costDto(1, "Rent", backlog = 2))
        // The server's order is authoritative: the next incoming Unpaid row
        // on top, then newest-first down to the oldest. The section must
        // render it verbatim — a client never re-sorts.
        seedOccurrences(
            1,
            occurrence("2026-09-05"),
            occurrence("2026-09-01"),
            occurrence("2026-08-25", skipped = true),
            occurrence("2026-08-01"),
        )
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        awaitState { it.modal?.occurrences != null }

        val modal = viewModel.uiState.value.modal!!
        assertEquals(
            listOf("2026-09-05", "2026-09-01", "2026-08-25", "2026-08-01"),
            modal.occurrences!!.map { it.date },
        )
        assertEquals(listOf(false, false, true, false), modal.occurrences!!.map { it.skipped })
        assertNull(modal.occurrencesError)
        assertNull(modal.togglingDate)
        // The read happened exactly once, on the definition's own id.
        assertEquals(1, occurrenceCalls().count { it.method == "GET" })
        assertEquals("/api/recurring-costs/1/occurrences", occurrenceCalls().single { it.method == "GET" }.path)
    }

    @Test
    fun `a create never fetches the occurrences read`() = runBlocking {
        createViewModel()
        awaitLoaded()

        viewModel.openCreate()
        val modal = viewModel.uiState.value.modal!!
        // A definition under creation has no id yet — its first Occurrence
        // is only decided at creation, so the section stays absent.
        assertNull(modal.occurrences)
        assertNull(modal.occurrencesError)
        assertTrue(occurrenceCalls().none { it.method == "GET" })
    }

    @Test
    fun `a failed occurrences read shows the section error and keeps the modal usable`() = runBlocking {
        seed(costDto(1, "Rent"))
        createViewModel()
        awaitLoaded()

        occurrencesStatus = 500
        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        awaitState { it.modal?.occurrencesError != null }

        val modal = viewModel.uiState.value.modal!!
        assertEquals("Could not load the occurrences.", modal.occurrencesError?.english())
        assertNull(modal.occurrences)
        // The modal itself stays usable: the fields are still editable.
        assertTrue(modal.canSave)
        viewModel.onNameChange("Rent (home)")
        assertTrue(viewModel.uiState.value.modal!!.canSave)
    }

    @Test
    fun `a skip press PUTs skipped true and swaps in the refreshed read`() = runBlocking {
        seed(costDto(1, "Rent", backlog = 1))
        seedOccurrences(1, occurrence("2026-09-05"), occurrence("2026-09-01"))
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        awaitState { it.modal?.occurrences != null }

        // Skip the live top row: the fake flips its state in the store and
        // answers the refreshed read, which replaces the section's rows.
        viewModel.toggleOccurrence(viewModel.uiState.value.modal!!.occurrences!!.first())
        awaitState {
            it.modal?.occurrences?.first { row -> row.date == "2026-09-05" }?.skipped == true
        }

        val put = occurrenceCalls().single { it.method == "PUT" }
        assertEquals("/api/recurring-costs/1/occurrences/2026-09-05", put.path)
        val update = json.decodeFromString<RecurringOccurrenceUpdateRequest>(put.body)
        assertTrue(update.skipped)
        val modal = viewModel.uiState.value.modal!!
        assertNull(modal.occurrencesError)
        assertNull(modal.togglingDate)
        // The refreshed read keeps the server's order: the row the press
        // excused greys in place, the following row stays live under it.
        assertEquals(listOf(true, false), modal.occurrences!!.map { it.skipped })
    }

    @Test
    fun `an un-skip press PUTs skipped false and restores the row`() = runBlocking {
        seed(costDto(1, "Rent"))
        seedOccurrences(1, occurrence("2026-09-05"), occurrence("2026-08-25", skipped = true))
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        awaitState { it.modal?.occurrences != null }

        val excused = viewModel.uiState.value.modal!!.occurrences!!.first { it.skipped }
        viewModel.toggleOccurrence(excused)
        awaitState {
            it.modal?.occurrences?.first { row -> row.date == "2026-08-25" }?.skipped == false
        }

        val put = occurrenceCalls().single { it.method == "PUT" }
        assertEquals("/api/recurring-costs/1/occurrences/2026-08-25", put.path)
        val update = json.decodeFromString<RecurringOccurrenceUpdateRequest>(put.body)
        assertFalse(update.skipped)
        assertNull(viewModel.uiState.value.modal!!.occurrencesError)
    }

    @Test
    fun `a double tap on the same row fires one write`() = runBlocking {
        seed(costDto(1, "Rent", backlog = 1))
        seedOccurrences(1, occurrence("2026-09-05"), occurrence("2026-09-01"))
        // The first press's response is held until both taps have been
        // delivered, so the second tap deterministically lands while the
        // first write is still in flight.
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "PUT" && request.path?.contains("/occurrences/") == true) {
                    release.await(5, TimeUnit.SECONDS)
                }
                return route(request)
            }
        }
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        awaitState { it.modal?.occurrences != null }

        val live = viewModel.uiState.value.modal!!.occurrences!!.first { !it.skipped }
        viewModel.toggleOccurrence(live)
        viewModel.toggleOccurrence(live)
        // A toggle in flight is in-flight work: Save waits for it (the web
        // form's `togglingDate !== null`).
        awaitState { it.modal?.togglingDate != null }
        assertFalse(viewModel.uiState.value.modal!!.canSave)
        release.countDown()
        awaitState {
            it.modal?.occurrences?.first { row -> row.date == "2026-09-05" }?.skipped == true
        }

        // One press, one write: the second tap could not flip the state
        // twice (skip then un-skip).
        assertEquals(1, occurrenceCalls().count { it.method == "PUT" })
        assertNull(viewModel.uiState.value.modal!!.togglingDate)
        assertTrue(viewModel.uiState.value.modal!!.canSave)
    }

    @Test
    fun `a failed toggle keeps the rows and shows the web message`() = runBlocking {
        seed(costDto(1, "Rent", backlog = 1))
        seedOccurrences(1, occurrence("2026-09-05"), occurrence("2026-09-01"))
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        awaitState { it.modal?.occurrences != null }

        occurrencePutStatus = 500
        viewModel.toggleOccurrence(viewModel.uiState.value.modal!!.occurrences!!.first())
        awaitState { it.modal?.occurrencesError != null }

        val modal = viewModel.uiState.value.modal!!
        assertEquals("Could not update the occurrence.", modal.occurrencesError?.english())
        assertNull(modal.togglingDate)
        // The held rows stay on screen — only the action failed.
        assertEquals(2, modal.occurrences!!.size)

        // The next press clears the error and works.
        occurrencePutStatus = 200
        viewModel.toggleOccurrence(modal.occurrences!!.first())
        awaitState {
            it.modal?.occurrences?.first { row -> row.date == "2026-09-05" }?.skipped == true
        }
        assertNull(viewModel.uiState.value.modal!!.occurrencesError)
        // Both presses hit the wire: the failed one and the successful one.
        assertEquals(2, occurrenceCalls().count { it.method == "PUT" })
    }

    @Test
    fun `a skip write's data-version bump refetches the list and re-derives the badge`() = runBlocking {
        // The write refreshes the definition's derived state on the cards
        // behind the modal (ADR-0002): the badge and the next-due walk
        // over the excused Occurrence, exactly as the backend re-derives
        // them from the stored skips.
        seed(costDto(1, "Rent", nextDue = "2026-09-01", nextUnpaid = "2026-08-25", backlog = 1))
        seedOccurrences(1, occurrence("2026-09-05"), occurrence("2026-09-01"))
        onOccurrencePut = { id, _, _ ->
            val index = store.indexOfFirst { it.id == id }
            if (index >= 0) {
                store[index] = store[index].copy(
                    backlog_count = 0,
                    next_unpaid_occurrence_date = "2026-09-01",
                )
            }
        }
        createViewModel()
        awaitLoaded()
        assertEquals(1, calls.toList().count { it.method == "GET" && it.path == "/api/recurring-costs" })

        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        awaitState { it.modal?.occurrences != null }
        viewModel.toggleOccurrence(viewModel.uiState.value.modal!!.occurrences!!.first())
        awaitState {
            it.costs.first { c -> c.id == 1 }.backlog_count == 0 &&
                it.costs.first { c -> c.id == 1 }.next_unpaid_occurrence_date == "2026-09-01"
        }

        // The list refetched exactly once more — the write's own bump.
        assertEquals(
            2,
            calls.toList().count { it.method == "GET" && it.path == "/api/recurring-costs" },
        )
        val cost = viewModel.uiState.value.costs.first { it.id == 1 }
        assertEquals(0, cost.backlog_count)
        assertEquals("2026-09-01", cost.next_unpaid_occurrence_date)
        // The modal is untouched by the refetch.
        assertEquals("Rent", viewModel.uiState.value.modal!!.name)
    }

    @Test
    fun `a toggle response never lands in another definition's modal`() = runBlocking {
        // The section's rows belong to the definition the modal edits: a
        // write that completes after the modal closed and reopened on
        // another cost must not swap its rows in (the read has the same
        // guard). The latch holds the first PUT's response until the
        // modal has moved on.
        seed(costDto(1, "Rent"), costDto(2, "Netflix"))
        seedOccurrences(1, occurrence("2026-09-05"), occurrence("2026-09-01"))
        seedOccurrences(2, occurrence("2026-10-05"), occurrence("2026-10-01"))
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "PUT" && request.path?.contains("/occurrences/") == true) {
                    release.await(5, TimeUnit.SECONDS)
                }
                return route(request)
            }
        }
        createViewModel()
        awaitLoaded()

        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 1 })
        awaitState { it.modal?.occurrences != null }
        viewModel.toggleOccurrence(viewModel.uiState.value.modal!!.occurrences!!.first())
        // The write is in flight; the user closes the modal and opens
        // another definition's.
        viewModel.closeModal()
        viewModel.openEdit(viewModel.uiState.value.costs.first { it.id == 2 })
        awaitState { it.modal?.occurrences?.first()?.date == "2026-10-05" }

        release.countDown()
        // Give the stale response every chance to (wrongly) land: a
        // corruption would replace definition 2's rows with definition 1's.
        val corrupted = withTimeoutOrNull(1_000) {
            viewModel.uiState.first { state ->
                state.modal?.occurrences?.firstOrNull()?.date == "2026-09-05"
            }
        }
        assertNull("a stale toggle response must not land in another definition's modal", corrupted)
        val modal = viewModel.uiState.value.modal!!
        assertEquals(listOf("2026-10-05", "2026-10-01"), modal.occurrences!!.map { it.date })
        assertNull(modal.occurrencesError)
    }
}
