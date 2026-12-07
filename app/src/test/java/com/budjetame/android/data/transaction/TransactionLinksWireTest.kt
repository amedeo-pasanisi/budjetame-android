package com.budjetame.android.data.transaction

import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.RecurringKind
import com.budjetame.android.data.api.RecurringLinkDto
import com.budjetame.android.data.api.TransactionApi
import com.budjetame.android.data.api.TransactionType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

/**
 * The Recurring links on the wire (web ADR-0041 "As built", web issue
 * #165), at the HTTP seam: the JSON here is the backend's own shape —
 * `links` on a Transaction response, `{"link_id"}` / `{"definition_id"}`
 * entries on a write — written out by hand, so the client is checked
 * against the contract and not against its own DTOs.
 */
class TransactionLinksWireTest {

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

    private val savedJson = """
        {"id":1,"type":"expense","amount":"200.00","date":"2026-12-07","wallet_id":1,
         "links":[],"warning":false,"created_at":"2026-12-07T10:00:00Z"}
    """.trimIndent()

    private fun enqueueSaved() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(savedJson))
    }

    private fun sentBody(): JsonObject = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject

    private fun sentLinks(): String = sentBody().getValue("links").toString()

    private fun expense(links: List<RecurringLinkInput>?) = TransactionDraft(
        type = TransactionType.EXPENSE,
        amount = "200.00",
        date = "2026-12-07",
        walletId = 1,
        links = links,
    )

    private fun transfer(links: List<RecurringLinkInput>?) = TransactionDraft(
        type = TransactionType.TRANSFER,
        amount = "200.00",
        date = "2026-12-07",
        sourceWalletId = 5,
        destinationWalletId = 1,
        links = links,
    )

    @Test
    fun `a Transaction with several links is decoded with every link in order`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {"items":[
                  {"id":7,"type":"transfer","amount":"200.00","date":"2026-12-07",
                   "wallet_id":null,"source_wallet_id":5,"destination_wallet_id":1,"category_id":null,
                   "links":[
                     {"id":31,"kind":"income","definition_id":4,"occurrence_date":"2026-11-01"},
                     {"id":32,"kind":"income","definition_id":9,"occurrence_date":"2026-12-01"},
                     {"id":33,"kind":"income","definition_id":4,"occurrence_date":null}
                   ],
                   "description":null,"latitude":null,"longitude":null,"place_name":null,"place_id":null,
                   "warning":false,"created_at":"2026-12-07T10:00:00Z"},
                  {"id":6,"type":"expense","amount":"5.00","date":"2026-12-06","wallet_id":1,
                   "links":[],"warning":false,"created_at":"2026-12-06T10:00:00Z"}
                ],"next_cursor":null}
                """.trimIndent(),
            ),
        )

        val page = repository.fetchPage(TransactionFilters())

        assertEquals(
            listOf(
                RecurringLinkDto(31, RecurringKind.INCOME, 4, "2026-11-01"),
                RecurringLinkDto(32, RecurringKind.INCOME, 9, "2026-12-01"),
                RecurringLinkDto(33, RecurringKind.INCOME, 4, null),
            ),
            page.items[0].links,
        )
        // One with none is unlinked.
        assertEquals(emptyList<RecurringLinkDto>(), page.items[1].links)
    }

    @Test
    fun `a create sends every link as a definition id in order and never the old keys`() = runBlocking {
        enqueueSaved()

        repository.createTransaction(
            expense(listOf(RecurringLinkInput.New(3), RecurringLinkInput.New(5), RecurringLinkInput.New(3))),
        )

        val body = sentBody()
        assertEquals("""[{"definition_id":3},{"definition_id":5},{"definition_id":3}]""", body.getValue("links").toString())
        assertFalse(body.containsKey("recurring_cost_id"))
        assertFalse(body.containsKey("recurring_income_id"))
    }

    @Test
    fun `an unlinked create sends no links at all`() = runBlocking {
        enqueueSaved()
        repository.createTransaction(expense(null))
        assertFalse(sentBody().containsKey("links"))

        enqueueSaved()
        repository.createTransaction(expense(emptyList()))
        assertFalse(sentBody().containsKey("links"))
    }

    @Test
    fun `an edit names kept links by link id and new ones by definition id in order`() = runBlocking {
        enqueueSaved()

        repository.updateTransaction(
            1,
            expense(listOf(RecurringLinkInput.Kept(31), RecurringLinkInput.New(5), RecurringLinkInput.Kept(33))),
        )

        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/transactions/1", request.path)
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("""[{"link_id":31},{"definition_id":5},{"link_id":33}]""", body.getValue("links").toString())
        // An Expense's edit still always says its Category.
        assertEquals("null", body.getValue("category_id").toString())
    }

    @Test
    fun `an edit that names no links leaves them off the wire and an empty list clears them`() = runBlocking {
        enqueueSaved()
        repository.updateTransaction(1, expense(null))
        assertFalse(sentBody().containsKey("links"))

        enqueueSaved()
        repository.updateTransaction(1, expense(emptyList()))
        assertEquals("[]", sentLinks())
    }

    @Test
    fun `a transfer's edit carries the same links and still no category key`() = runBlocking {
        enqueueSaved()
        repository.updateTransaction(7, transfer(listOf(RecurringLinkInput.Kept(31), RecurringLinkInput.New(9))))
        val body = sentBody()
        assertEquals("""[{"link_id":31},{"definition_id":9}]""", body.getValue("links").toString())
        assertFalse(body.containsKey("category_id"))

        enqueueSaved()
        repository.updateTransaction(7, transfer(null))
        val untouched = sentBody()
        assertFalse(untouched.containsKey("links"))
        assertFalse(untouched.containsKey("category_id"))
    }
}
