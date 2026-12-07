package com.budjetame.android.ui.transactions

import com.budjetame.android.data.api.IntervalUnit
import com.budjetame.android.data.api.RecurringCostDto
import com.budjetame.android.data.api.RecurringIncomeDto
import com.budjetame.android.data.api.RecurringKind
import com.budjetame.android.data.api.RecurringLinkDto
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.TransactionType
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.api.WalletType
import com.budjetame.android.data.transaction.RecurringLinkInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Transaction form's Recurring link rows as pure rules (web ADR-0041,
 * issue #100): the kind a form carries, what the rows start as, what a
 * pick, a removal and "add another" do, what Save sends, and the names a
 * ledger row reads. Expected values are worked by hand from the web
 * contract, never recomputed the way the code does.
 */
class RecurringLinkRowsTest {

    private fun wallet(id: Int, type: WalletType) =
        WalletDto(id, "Wallet $id", type, "0.00", false, "2026-08-01T10:00:00Z")

    private val own = wallet(1, WalletType.CHECKING)
    private val cash = wallet(2, WalletType.CASH)
    private val chiara = wallet(5, WalletType.CONTACT)
    private val marco = wallet(6, WalletType.CONTACT)

    private fun cost(id: Int, name: String, nextUnpaid: String? = "2026-08-05", frozen: Boolean = false) =
        RecurringCostDto(
            id = id,
            name = name,
            amount = "10.00",
            interval_value = 1,
            interval_unit = IntervalUnit.MONTHS,
            start_date = "2026-08-01",
            next_due_date = "2026-09-05",
            next_unpaid_occurrence_date = nextUnpaid,
            frozen = frozen,
            created_at = "2026-08-01T10:00:00Z",
        )

    private fun income(id: Int, name: String) = RecurringIncomeDto(
        id = id,
        name = name,
        amount = "10.00",
        interval_value = 1,
        interval_unit = IntervalUnit.MONTHS,
        start_date = "2026-08-01",
        next_due_date = "2026-09-05",
        next_unpaid_occurrence_date = "2026-08-05",
        created_at = "2026-08-01T10:00:00Z",
    )

    private fun expense(vararg links: RecurringLinkDto) = TransactionDto(
        id = 1,
        type = TransactionType.EXPENSE,
        amount = "200.00",
        date = "2026-12-07",
        wallet_id = 1,
        links = links.toList(),
        created_at = "2026-12-07T10:00:00Z",
    )

    private fun costLink(id: Int, definitionId: Int, pin: String?) =
        RecurringLinkDto(id, RecurringKind.COST, definitionId, pin)

    // --- The kind a Transaction carries (ADR-0008) ---

    @Test
    fun `an expense carries recurring costs and an income recurring incomes`() {
        assertEquals(RecurringKind.COST, linkKindOf(TransactionType.EXPENSE, null, null))
        assertEquals(RecurringKind.INCOME, linkKindOf(TransactionType.INCOME, null, null))
    }

    @Test
    fun `a transfer's direction across a contact wallet picks the kind`() {
        // Money out to a tracked person pays a Recurring Cost; money in from
        // one receives a Recurring Income.
        assertEquals(RecurringKind.COST, linkKindOf(TransactionType.TRANSFER, own, chiara))
        assertEquals(RecurringKind.INCOME, linkKindOf(TransactionType.TRANSFER, chiara, own))
    }

    @Test
    fun `an own-to-own or contact-to-contact transfer carries no link`() {
        assertNull(linkKindOf(TransactionType.TRANSFER, own, cash))
        assertNull(linkKindOf(TransactionType.TRANSFER, chiara, marco))
        assertNull(linkKindOf(TransactionType.TRANSFER, own, null))
        assertNull(linkKindOf(TransactionType.TRANSFER, null, chiara))
        assertNull(linkKindOf(TransactionType.OPENING_BALANCE, null, null))
    }

    // --- What the rows start as ---

    @Test
    fun `an edit starts with one locked row per link in order`() {
        val rows = savedLinkRows(expense(costLink(31, 4, "2026-11-01"), costLink(32, 9, "2026-12-01")))

        assertEquals(listOf(31, 32), rows.map { it.linkId })
        assertEquals(listOf(4, 9), rows.map { it.definitionId })
        assertEquals(listOf("2026-11-01", "2026-12-01"), rows.map { it.occurrenceDate })
        assertTrue(rows.all { it.saved })
        assertEquals(2, rows.map { it.key }.distinct().size)
    }

    @Test
    fun `an unlinked edit and an unseeded form start with the one empty row`() {
        for (rows in listOf(savedLinkRows(expense()), seededLinkRows(emptyList()))) {
            assertEquals(1, rows.size)
            assertNull(rows.single().linkId)
            assertNull(rows.single().definitionId)
        }
    }

    @Test
    fun `seeded definitions become one new row each in order the same one twice included`() {
        val rows = seededLinkRows(listOf(4, 9, 4))

        assertEquals(listOf(4, 9, 4), rows.map { it.definitionId })
        assertTrue(rows.none { it.saved })
        assertEquals(3, rows.map { it.key }.distinct().size)
    }

    // --- Pick, remove, add ---

    @Test
    fun `a pick lands in its row only and the same definition may sit in several rows`() {
        val rows = addLinkRow(pickLink(EMPTY_LINK_ROWS, EMPTY_LINK_ROWS[0].key, 4))
        val picked = pickLink(rows, rows[1].key, 4)

        assertEquals(listOf<Int?>(4, 4), picked.map { it.definitionId })
        assertEquals(listOf<Int?>(null, 4), pickLink(picked, picked[0].key, null).map { it.definitionId })
    }

    @Test
    fun `a saved row is locked on its definition`() {
        val rows = savedLinkRows(expense(costLink(31, 4, "2026-11-01")))

        assertEquals(rows, pickLink(rows, rows[0].key, 9))
        assertEquals(rows, pickLink(rows, rows[0].key, null))
    }

    @Test
    fun `add another appends one empty row only once every row is picked`() {
        assertFalse(canAddLinkRow(EMPTY_LINK_ROWS))
        assertEquals(EMPTY_LINK_ROWS, addLinkRow(EMPTY_LINK_ROWS))

        val picked = pickLink(EMPTY_LINK_ROWS, EMPTY_LINK_ROWS[0].key, 4)
        assertTrue(canAddLinkRow(picked))
        val grown = addLinkRow(picked)
        assertEquals(listOf<Int?>(4, null), grown.map { it.definitionId })
        assertEquals(2, grown.map { it.key }.distinct().size)
    }

    @Test
    fun `removing a row takes it alone and the last one leaves the field at rest`() {
        val rows = savedLinkRows(expense(costLink(31, 4, "2026-11-01"), costLink(32, 9, "2026-12-01")))

        val left = removeLinkRow(rows, rows[0].key)
        assertEquals(listOf<Int?>(32), left.map { it.linkId })

        val rest = removeLinkRow(left, left[0].key)
        assertEquals(1, rest.size)
        assertNull(rest.single().linkId)
        assertNull(rest.single().definitionId)
    }

    @Test
    fun `a created definition lands in the row that asked for it`() {
        val rows = addLinkRow(pickLink(EMPTY_LINK_ROWS, 0, 4))
        val asked = rows[1].key

        assertEquals(listOf<Int?>(4, 12), landCreatedDefinition(rows, asked, 12).map { it.definitionId })
    }

    @Test
    fun `a created definition whose row is gone lands in the first empty row else in a new one`() {
        val withEmpty = addLinkRow(pickLink(EMPTY_LINK_ROWS, 0, 4))
        assertEquals(listOf<Int?>(4, 12), landCreatedDefinition(withEmpty, key = 99, definitionId = 12).map { it.definitionId })

        val full = pickLink(EMPTY_LINK_ROWS, 0, 4)
        assertEquals(listOf<Int?>(4, 12), landCreatedDefinition(full, key = 99, definitionId = 12).map { it.definitionId })

        // Never into a saved link's row, even when that row asked.
        val saved = savedLinkRows(expense(costLink(31, 4, "2026-11-01")))
        val landed = landCreatedDefinition(saved, saved[0].key, 12)
        assertEquals(listOf<Int?>(31, null), landed.map { it.linkId })
        assertEquals(listOf<Int?>(4, 12), landed.map { it.definitionId })
    }

    // --- What a new row offers ---

    @Test
    fun `a new row offers only the active definitions`() {
        val definitions = listOf(cost(1, "Rent"), cost(2, "Old gym", frozen = true), cost(3, "Internet"))

        assertEquals(listOf("Rent", "Internet"), linkOptions(definitions).map { it.name })
    }

    @Test
    fun `each kind reads its own list`() {
        val costs = listOf(cost(1, "Rent"))
        val incomes = listOf(income(1, "Salary"))

        assertEquals(listOf("Rent"), linkDefinitions(RecurringKind.COST, costs, incomes).map { it.name })
        assertEquals(listOf("Salary"), linkDefinitions(RecurringKind.INCOME, costs, incomes).map { it.name })
    }

    // --- What Save sends ---

    @Test
    fun `a create sends every picked row as a new link in row order and skips empty rows`() {
        val rows = listOf(
            LinkRow(key = 0, definitionId = 4),
            LinkRow(key = 1),
            LinkRow(key = 2, definitionId = 9),
            LinkRow(key = 3, definitionId = 4),
        )

        assertEquals(
            listOf(RecurringLinkInput.New(4), RecurringLinkInput.New(9), RecurringLinkInput.New(4)),
            linksToSend(rows, RecurringKind.COST, editing = null),
        )
        assertEquals(emptyList<RecurringLinkInput>(), linksToSend(EMPTY_LINK_ROWS, RecurringKind.COST, editing = null))
    }

    @Test
    fun `an edit sends kept links by their id and added ones by definition in row order`() {
        val editing = expense(costLink(31, 4, "2026-11-01"), costLink(32, 9, "2026-12-01"))
        val rows = addLinkRow(savedLinkRows(editing)).let { pickLink(it, it.last().key, 4) }

        assertEquals(
            listOf(RecurringLinkInput.Kept(31), RecurringLinkInput.Kept(32), RecurringLinkInput.New(4)),
            linksToSend(rows, RecurringKind.COST, editing),
        )
    }

    @Test
    fun `an edit leaves a removed row out and removing them all sends the empty list`() {
        val editing = expense(costLink(31, 4, "2026-11-01"), costLink(32, 9, "2026-12-01"))
        val rows = savedLinkRows(editing)

        val one = removeLinkRow(rows, rows[0].key)
        assertEquals(listOf(RecurringLinkInput.Kept(32)), linksToSend(one, RecurringKind.COST, editing))
        assertEquals(
            emptyList<RecurringLinkInput>(),
            linksToSend(removeLinkRow(one, one[0].key), RecurringKind.COST, editing),
        )
    }

    @Test
    fun `an edit that touches no link sends none so no pin can move`() {
        val editing = expense(costLink(31, 4, "2026-11-01"), costLink(32, 9, "2026-12-01"))

        assertNull(linksToSend(savedLinkRows(editing), RecurringKind.COST, editing))
        // An empty row added and left empty is not a touch.
        assertNull(linksToSend(savedLinkRows(editing) + LinkRow(key = 7), RecurringKind.COST, editing))
        assertNull(linksToSend(savedLinkRows(expense()), RecurringKind.COST, expense()))
    }

    @Test
    fun `removing a link and adding the same definition back is a touch`() {
        val editing = expense(costLink(31, 4, "2026-11-01"))
        val rows = removeLinkRow(savedLinkRows(editing), 0).let { pickLink(it, it[0].key, 4) }

        assertEquals(listOf(RecurringLinkInput.New(4)), linksToSend(rows, RecurringKind.COST, editing))
    }

    @Test
    fun `a form that carries no link sends none`() {
        assertNull(linksToSend(listOf(LinkRow(key = 0, definitionId = 4)), kind = null, editing = null))
    }

    // --- The Occurrence a row names ---

    @Test
    fun `a saved row names its stored pin whatever the list says now`() {
        val rows = savedLinkRows(expense(costLink(31, 4, "2026-06-01")))

        assertEquals(
            mapOf(rows[0].key to "2026-06-01"),
            payingOccurrenceDates(rows, RecurringKind.COST, listOf(cost(4, "Rent", "2026-08-01"))),
        )
    }

    @Test
    fun `until the server answers only the first new row of a definition names its oldest unpaid occurrence`() {
        val rows = listOf(
            LinkRow(key = 0, definitionId = 4),
            LinkRow(key = 1, definitionId = 9),
            LinkRow(key = 2, definitionId = 4),
            LinkRow(key = 3),
            LinkRow(key = 4, definitionId = 77),
        )
        val definitions = listOf(cost(4, "Rent", "2026-08-01"), cost(9, "Gym", "2026-07-15"))

        assertEquals(mapOf(0 to "2026-08-01", 1 to "2026-07-15"), payingOccurrenceDates(rows, RecurringKind.COST, definitions))
    }

    // --- The names a ledger row reads ---

    @Test
    fun `a ledger row names every linked definition in link order the same one twice`() {
        val costs = listOf(cost(4, "Internet"), cost(9, "Gas"))
        val incomes = listOf(income(4, "Salary"))
        val transaction = expense(costLink(31, 4, "2026-11-01"), costLink(32, 9, "2026-12-01"), costLink(33, 4, "2026-12-01"))

        assertEquals(listOf("Internet", "Gas", "Internet"), linkedDefinitionNames(transaction, costs, incomes))
    }

    @Test
    fun `a link is named from its own kind's list and an unknown definition is left out`() {
        val costs = listOf(cost(4, "Internet"))
        val incomes = listOf(income(4, "Salary"))
        val transfer = TransactionDto(
            id = 2,
            type = TransactionType.TRANSFER,
            amount = "200.00",
            date = "2026-12-07",
            source_wallet_id = 5,
            destination_wallet_id = 1,
            links = listOf(
                RecurringLinkDto(40, RecurringKind.INCOME, 4, "2026-12-01"),
                RecurringLinkDto(41, RecurringKind.INCOME, 99, "2026-12-01"),
            ),
            created_at = "2026-12-07T10:00:00Z",
        )

        assertEquals(listOf("Salary"), linkedDefinitionNames(transfer, costs, incomes))
        assertEquals(emptyList<String>(), linkedDefinitionNames(expense(), costs, incomes))
    }
}
