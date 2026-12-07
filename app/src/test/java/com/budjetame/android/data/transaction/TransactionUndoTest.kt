package com.budjetame.android.data.transaction

import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.ApiException
import com.budjetame.android.data.api.DataVersion
import com.budjetame.android.data.api.RecurringKind
import com.budjetame.android.data.api.RecurringLinkDto
import com.budjetame.android.data.api.TransactionApi
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * The Transaction undo at the HTTP seam (web ADR-0031, ticket #58): the
 * held row travels to `POST /transactions/undo` field for field — exactly
 * the backend's TransactionUndoRequest keys, which forbids any other — and
 * a 4xx surfaces the server's `detail`, with the rule's code and params
 * when it named one. A linked Transaction's `links` — every one, in order,
 * each with its kind, definition and the Occurrence it paid (web ADR-0041,
 * ticket #103) — ride the body so the server restores those same
 * Occurrences (ticket #61); a
 * success bumps the data version — every screen, the Recurring ones
 * included, revalidates on it (ADR-0002) — and the pin-taken 422 bumps
 * nothing. A half of a mirrored pair sends back its `mirror_key`, so the
 * pair (or the pending Draft) comes back (issue #95, web #158) — and never
 * its `mirror_role` / `mirror_state`, which the request forbids.
 */
class TransactionUndoTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: ApiTransactionRepository

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val client = ApiClient(server.url("/api/").toString()) { null }
        repository = ApiTransactionRepository(client.create(TransactionApi::class.java))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private val linkedRow = TransactionDto(
        id = 42,
        type = TransactionType.EXPENSE,
        amount = "12.50",
        date = "2026-08-03",
        wallet_id = 1,
        category_id = 4,
        links = listOf(RecurringLinkDto(31, RecurringKind.COST, 9, "2026-08-01")),
        description = "Gym",
        latitude = "45.4642",
        longitude = "9.19",
        place_name = "Palestra",
        place_id = "ChIJ123",
        warning = true,
        created_at = "2026-08-03T10:00:00Z",
        mirror_role = "origin",
        mirror_state = "change_pending",
        mirror_key = "0f3c9a7e5b1d4c2a8e6f0b9d7c5a3e1f",
    )

    private val rowJson = """
        {"id":42,"type":"expense","amount":"12.50","date":"2026-08-03","wallet_id":1,
         "category_id":4,"links":[{"id":31,"kind":"cost","definition_id":9,"occurrence_date":"2026-08-01"}],
         "description":"Gym","latitude":"45.4642","longitude":"9.19",
         "place_name":"Palestra","place_id":"ChIJ123","warning":false,
         "created_at":"2026-08-19T08:00:00Z"}
    """.trimIndent()

    @Test
    fun `the undo body is the held row field for field and nothing else`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody(rowJson))

        val restored = repository.undoTransaction(linkedRow)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/transactions/undo", request.path)
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        val expected = JsonObject(
            mapOf(
                "id" to JsonPrimitive(42),
                "type" to JsonPrimitive("expense"),
                "amount" to JsonPrimitive("12.50"),
                "date" to JsonPrimitive("2026-08-03"),
                "wallet_id" to JsonPrimitive(1),
                "category_id" to JsonPrimitive(4),
                "links" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "id" to JsonPrimitive(31),
                                "kind" to JsonPrimitive("cost"),
                                "definition_id" to JsonPrimitive(9),
                                "occurrence_date" to JsonPrimitive("2026-08-01"),
                            ),
                        ),
                    ),
                ),
                "description" to JsonPrimitive("Gym"),
                "latitude" to JsonPrimitive("45.4642"),
                "longitude" to JsonPrimitive("9.19"),
                "place_name" to JsonPrimitive("Palestra"),
                "place_id" to JsonPrimitive("ChIJ123"),
                "mirror_key" to JsonPrimitive("0f3c9a7e5b1d4c2a8e6f0b9d7c5a3e1f"),
            ),
        )
        assertEquals(expected, body)
        assertEquals(42, restored.id)
        assertEquals("2026-08-03", restored.date)
    }

    @Test
    fun `a Share's Transfer comes back a Share`() = runBlocking {
        // A Shared Expense (issue #90) writes its Transfers with is_share;
        // undoing a deleted one sends it back so the Share stays a Share.
        server.enqueue(MockResponse().setResponseCode(201).setBody(rowJson))
        val share = TransactionDto(
            id = 8,
            type = TransactionType.TRANSFER,
            amount = "3.33",
            date = "2026-12-04",
            source_wallet_id = 1,
            destination_wallet_id = 11,
            description = "Dinner",
            is_share = true,
            created_at = "2026-12-04T10:00:00Z",
        )

        repository.undoTransaction(share)

        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(JsonPrimitive(true), body["is_share"])
        assertEquals(
            setOf("id", "type", "amount", "date", "source_wallet_id", "destination_wallet_id", "description", "is_share"),
            body.keys,
        )
    }

    @Test
    fun `a transfer's undo carries both legs and its income pin`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody(rowJson))
        val transfer = TransactionDto(
            id = 7,
            type = TransactionType.TRANSFER,
            amount = "40.00",
            date = "2026-08-02",
            source_wallet_id = 3,
            destination_wallet_id = 1,
            links = listOf(RecurringLinkDto(40, RecurringKind.INCOME, 5, "2026-08-01")),
            created_at = "2026-08-02T10:00:00Z",
        )

        repository.undoTransaction(transfer)

        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(
            setOf("id", "type", "amount", "date", "source_wallet_id", "destination_wallet_id", "links"),
            body.keys,
        )
        assertEquals(JsonPrimitive("transfer"), body["type"])
        assertEquals(
            """[{"id":40,"kind":"income","definition_id":5,"occurrence_date":"2026-08-01"}]""",
            body["links"].toString(),
        )
    }

    @Test
    fun `an income's undo carries its Recurring Income pin`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody(rowJson))

        repository.undoTransaction(linkedIncome)

        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(
            setOf("id", "type", "amount", "date", "wallet_id", "links"),
            body.keys,
        )
        assertEquals(JsonPrimitive("income"), body["type"])
        assertEquals(
            """[{"id":41,"kind":"income","definition_id":5,"occurrence_date":"2026-08-01"}]""",
            body["links"].toString(),
        )
    }

    @Test
    fun `an undo carries every link in order, the same definition twice included`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody(rowJson))
        val paid = linkedRow.copy(
            links = listOf(
                RecurringLinkDto(31, RecurringKind.COST, 4, "2026-07-01"),
                RecurringLinkDto(32, RecurringKind.COST, 9, "2026-07-15"),
                RecurringLinkDto(33, RecurringKind.COST, 4, "2026-08-01"),
            ),
        )

        repository.undoTransaction(paid)

        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(
            """[{"id":31,"kind":"cost","definition_id":4,"occurrence_date":"2026-07-01"},""" +
                """{"id":32,"kind":"cost","definition_id":9,"occurrence_date":"2026-07-15"},""" +
                """{"id":33,"kind":"cost","definition_id":4,"occurrence_date":"2026-08-01"}]""",
            body["links"].toString(),
        )
    }

    @Test
    fun `an unlinked row's undo carries no links key`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody(rowJson))

        repository.undoTransaction(linkedIncome.copy(links = emptyList()))

        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(setOf("id", "type", "amount", "date", "wallet_id"), body.keys)
    }

    @Test
    fun `a successful undo bumps the data version so every screen revalidates`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody(rowJson))
        val before = DataVersion.current()

        repository.undoTransaction(linkedRow)

        assertEquals(before + 1, DataVersion.current())
    }

    @Test
    fun `a Recurring Cost pin-taken 422 surfaces its detail and bumps nothing`() = runBlocking {
        assertPinTaken(linkedRow)
    }

    @Test
    fun `a Recurring Income pin-taken 422 surfaces its detail and bumps nothing`() = runBlocking {
        assertPinTaken(linkedIncome)
    }

    private suspend fun assertPinTaken(row: TransactionDto) {
        server.enqueue(
            MockResponse().setResponseCode(422).setBody(
                """{"detail":"$PIN_TAKEN","code":"transaction.occurrence_paid",""" +
                    """"params":{"name":"Gym","date":"2026-08-01"}}""",
            ),
        )
        val before = DataVersion.current()

        try {
            repository.undoTransaction(row)
            fail("expected an ApiException")
        } catch (error: ApiException) {
            assertEquals(422, error.status)
            assertEquals(PIN_TAKEN, error.detail)
            assertEquals("transaction.occurrence_paid", error.code)
            assertEquals(mapOf("name" to "Gym", "date" to "2026-08-01"), error.params)
        }
        assertEquals(before, DataVersion.current())
    }

    private val linkedIncome = TransactionDto(
        id = 8,
        type = TransactionType.INCOME,
        amount = "1500.00",
        date = "2026-08-02",
        wallet_id = 1,
        links = listOf(RecurringLinkDto(41, RecurringKind.INCOME, 5, "2026-08-01")),
        created_at = "2026-08-02T10:00:00Z",
    )

    private companion object {
        /** The backend's pin-taken detail (services/transactions.py,
         * `_check_pin_free`); the phone says the rule by its code. */
        const val PIN_TAKEN = "The Occurrence of 2026-08-01 of the recurring cost 'Gym' was already paid by another Transaction"
    }
}
