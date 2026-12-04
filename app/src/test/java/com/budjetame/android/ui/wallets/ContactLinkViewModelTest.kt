package com.budjetame.android.ui.wallets

import com.budjetame.android.MainDispatcherRule
import com.budjetame.android.data.api.ApiClient
import com.budjetame.android.data.api.InvitationDto
import com.budjetame.android.data.api.WalletApi
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.api.WalletType
import com.budjetame.android.data.wallet.ApiWalletRepository
import com.budjetame.android.ui.common.english
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
 * The Contact link section of a Contact Wallet's modal (issue #92, web
 * #155), driven through the real repository and Retrofit against a
 * MockWebServer that fakes `/wallets` and its three Contact link routes:
 * create (or replace) and revoke an invitation, and cut a link. Each route
 * answers the Wallet with its new state, as the backend does.
 */
class ContactLinkViewModelTest {

    @get:Rule
    val mainRule = MainDispatcherRule()

    private data class RecordedCall(val method: String, val path: String, val body: String)

    private lateinit var server: MockWebServer
    private lateinit var viewModel: WalletsViewModel

    private val store = mutableListOf<WalletDto>()
    private val calls = ConcurrentLinkedQueue<RecordedCall>()
    private var nextToken = 1

    /** A rule refusal the next Contact link write answers with (422), or
     * a bare status when [refusalCode] is null. */
    private var refusalStatus: Int? = null
    private var refusalCode: String? = null

    private val json = Json { ignoreUnknownKeys = true }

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
        server.shutdown()
    }

    private fun createViewModel() {
        val client = ApiClient(server.url("/api/").toString()) { null }
        viewModel = WalletsViewModel(ApiWalletRepository(client.create(WalletApi::class.java)))
    }

    private val linkRoute = Regex("/api/wallets/(\\d+)/(invitation|link)")

    private fun route(request: RecordedRequest): MockResponse {
        val method = request.method ?: "GET"
        val path = request.requestUrl?.encodedPath ?: request.path.orEmpty()
        val body = request.body.readUtf8()
        calls.add(RecordedCall(method, path, body))

        if (method == "GET" && path == "/api/wallets") return jsonResponse(200, json.encodeToString(store))
        val match = linkRoute.matchEntire(path) ?: return MockResponse().setResponseCode(404)
        refusalStatus?.let { status ->
            val code = refusalCode
            return jsonResponse(
                status,
                if (code != null) """{"detail":"refused","code":"$code","params":{}}""" else """{"detail":"boom"}""",
            )
        }
        val id = match.groupValues[1].toInt()
        val index = store.indexOfFirst { it.id == id }
        val updated = when {
            method == "POST" && match.groupValues[2] == "invitation" -> {
                val name = json.parseToJsonElement(body).jsonObject["name"]!!.jsonPrimitive.content
                store[index].copy(invitation = InvitationDto(token = "tok/${nextToken++}", inviter_name = name))
            }
            method == "DELETE" && match.groupValues[2] == "invitation" -> store[index].copy(invitation = null)
            method == "DELETE" && match.groupValues[2] == "link" -> store[index].copy(linked = false, linked_name = null)
            else -> return MockResponse().setResponseCode(405)
        }
        store[index] = updated
        return jsonResponse(if (method == "POST") 201 else 200, json.encodeToString(updated))
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun contact(id: Int, name: String, frozen: Boolean = false) =
        WalletDto(id, name, WalletType.CONTACT, "0.00", frozen, "2026-08-01T10:00:00Z")

    private suspend fun awaitState(predicate: (WalletsViewModel.UiState) -> Boolean) {
        withTimeout(5_000) { viewModel.uiState.first(predicate) }
    }

    private fun listCalls(): Int = calls.count { it.method == "GET" && it.path == "/api/wallets" }

    /** The DataVersion refetch (ADR-0002) may leave the state unchanged, so
     * wait on the recorded calls, not on a state emission. */
    private suspend fun awaitRefetchAfter(before: Int) {
        withTimeout(5_000) { while (listCalls() <= before) delay(10) }
    }

    private fun writes(): List<RecordedCall> = calls.filter { it.method != "GET" }

    private suspend fun openEditOf(id: Int) {
        awaitState { !it.loading }
        viewModel.openEdit(viewModel.uiState.value.wallets.first { it.id == id })
    }

    // --- Create an invitation ---

    @Test
    fun `create invitation sends my name and the modal stays open on the link`() = runBlocking {
        store.add(contact(1, "Chicca"))
        createViewModel()
        openEditOf(1)
        val listsBefore = listCalls()

        viewModel.onInviteNameChange("  Ame  ")
        viewModel.onCreateInvitation()
        awaitState { it.modal?.wallet?.invitation != null }

        val post = writes().single()
        assertEquals("POST", post.method)
        assertEquals("/api/wallets/1/invitation", post.path)
        assertEquals("Ame", json.parseToJsonElement(post.body).jsonObject["name"]!!.jsonPrimitive.content)
        val modal = viewModel.uiState.value.modal!!
        assertEquals(InvitationDto("tok/1", "Ame"), modal.wallet?.invitation)
        assertEquals(InvitationDto("tok/1", "Ame"), viewModel.uiState.value.wallets.single().invitation)
        // The write bumps DataVersion (ADR-0002): the list is fetched again.
        awaitRefetchAfter(listsBefore)
    }

    @Test
    fun `an empty name is a field error and sends nothing`() = runBlocking {
        store.add(contact(1, "Chicca"))
        createViewModel()
        openEditOf(1)

        viewModel.onInviteNameChange("   ")
        viewModel.onCreateInvitation()

        assertEquals(
            mapOf(WalletFields.INVITE_NAME to "Enter a name"),
            viewModel.uiState.value.modal?.contactLink?.fieldErrors?.english(),
        )
        assertTrue(writes().isEmpty())
    }

    @Test
    fun `creating another invitation replaces the pending one`() = runBlocking {
        store.add(contact(1, "Chicca").copy(invitation = InvitationDto("old", "Ame")))
        createViewModel()
        openEditOf(1)

        viewModel.onInviteNameChange("Amedeo")
        viewModel.onCreateInvitation()
        awaitState { it.modal?.wallet?.invitation?.token == "tok/1" }

        assertEquals("Amedeo", viewModel.uiState.value.modal?.wallet?.invitation?.inviter_name)
    }

    @Test
    fun `while an invitation is pending, a new link asks for the name again, starting from the one I went by`() =
        runBlocking {
            store.add(contact(1, "Chicca").copy(invitation = InvitationDto("old", "Ame")))
            createViewModel()
            openEditOf(1)
            assertFalse(viewModel.uiState.value.modal!!.contactLink.replacing)

            viewModel.onNewInvitationTap()

            val prompt = viewModel.uiState.value.modal!!.contactLink
            assertTrue(prompt.replacing)
            assertEquals("Ame", prompt.name)
            assertTrue(writes().isEmpty())

            viewModel.onInviteNameChange("Amedeo")
            viewModel.onCreateInvitation()
            awaitState { it.modal?.wallet?.invitation?.token == "tok/1" }

            assertEquals("Amedeo", viewModel.uiState.value.modal?.wallet?.invitation?.inviter_name)
            assertFalse("the new link shows, the prompt closes", viewModel.uiState.value.modal!!.contactLink.replacing)
        }

    @Test
    fun `a refused create says the server's rule through the catalog`() = runBlocking {
        store.add(contact(1, "Chicca"))
        refusalStatus = 422
        refusalCode = "contact_link.wallet_linked"
        createViewModel()
        openEditOf(1)

        viewModel.onInviteNameChange("Ame")
        viewModel.onCreateInvitation()
        awaitState { it.modal?.contactLink?.error != null }

        val link = viewModel.uiState.value.modal!!.contactLink
        assertEquals("This Contact wallet is already linked to someone.", link.error?.english())
        assertFalse(link.busy)
    }

    @Test
    fun `a create failing without a rule shows the fallback line`() = runBlocking {
        store.add(contact(1, "Chicca"))
        refusalStatus = 500
        createViewModel()
        openEditOf(1)

        viewModel.onInviteNameChange("Ame")
        viewModel.onCreateInvitation()
        awaitState { it.modal?.contactLink?.error != null }

        assertEquals("Could not create the invitation.", viewModel.uiState.value.modal?.contactLink?.error?.english())
    }

    // --- Revoke a pending invitation ---

    @Test
    fun `revoke asks for a second tap then drops the invitation`() = runBlocking {
        store.add(contact(1, "Chicca").copy(invitation = InvitationDto("tok", "Ame")))
        createViewModel()
        openEditOf(1)

        viewModel.onRevokeInvitationTap()
        assertTrue(viewModel.uiState.value.modal!!.contactLink.confirming)
        assertTrue(writes().isEmpty())

        viewModel.onRevokeInvitationTap()
        awaitState { it.modal?.wallet?.invitation == null }

        assertEquals(RecordedCall("DELETE", "/api/wallets/1/invitation", ""), writes().single())
        assertFalse(viewModel.uiState.value.modal!!.contactLink.confirming)
        assertNull(viewModel.uiState.value.wallets.single().invitation)
    }

    @Test
    fun `a refused revoke shows the fallback line and resets the confirmation`() = runBlocking {
        store.add(contact(1, "Chicca").copy(invitation = InvitationDto("tok", "Ame")))
        refusalStatus = 500
        createViewModel()
        openEditOf(1)

        viewModel.onRevokeInvitationTap()
        viewModel.onRevokeInvitationTap()
        awaitState { it.modal?.contactLink?.error != null }

        val link = viewModel.uiState.value.modal!!.contactLink
        assertEquals("Could not revoke the link.", link.error?.english())
        assertFalse(link.confirming)
    }

    // --- Linked: the name, and cutting ---

    @Test
    fun `a linked wallet names the other person, falling back to the wallet's name`() {
        assertEquals("Ame", linkedNameOf(contact(1, "Chicca").copy(linked = true, linked_name = "Ame")))
        assertEquals("Chicca", linkedNameOf(contact(1, "Chicca").copy(linked = true)))
        assertNull(linkedNameOf(contact(1, "Chicca")))
    }

    @Test
    fun `cut asks for a second tap then the wallet stays, unlinked`() = runBlocking {
        store.add(contact(1, "Chicca").copy(linked = true, linked_name = "Ame"))
        createViewModel()
        openEditOf(1)
        val listsBefore = listCalls()

        viewModel.onCutLinkTap()
        assertTrue(writes().isEmpty())
        viewModel.onCutLinkTap()
        awaitState { it.modal?.wallet?.linked == false }

        assertEquals(RecordedCall("DELETE", "/api/wallets/1/link", ""), writes().single())
        val state = viewModel.uiState.value
        assertEquals(listOf("Chicca"), state.wallets.map { it.name })
        assertFalse(state.wallets.single().linked)
        awaitRefetchAfter(listsBefore)
    }

    @Test
    fun `a refused cut says the server's rule`() = runBlocking {
        store.add(contact(1, "Chicca").copy(linked = true, linked_name = "Ame"))
        refusalStatus = 422
        refusalCode = "contact_link.not_contact"
        createViewModel()
        openEditOf(1)

        viewModel.onCutLinkTap()
        viewModel.onCutLinkTap()
        awaitState { it.modal?.contactLink?.error != null }

        assertEquals("Only a Contact wallet can be linked.", viewModel.uiState.value.modal?.contactLink?.error?.english())
    }

    @Test
    fun `a cut failing without a rule shows the fallback line`() = runBlocking {
        store.add(contact(1, "Chicca").copy(linked = true, linked_name = "Ame"))
        refusalStatus = 500
        createViewModel()
        openEditOf(1)

        viewModel.onCutLinkTap()
        viewModel.onCutLinkTap()
        awaitState { it.modal?.contactLink?.error != null }

        assertEquals("Could not cut the link.", viewModel.uiState.value.modal?.contactLink?.error?.english())
    }

    // --- Who gets the section ---

    @Test
    fun `only a Contact wallet's edit modal offers the section, and a frozen one only to cut a link`() {
        val active = contact(1, "Chicca")
        val frozen = contact(2, "Old", frozen = true)
        val cash = WalletDto(3, "Pocket", WalletType.CASH, "0.00", false, "2026-08-01T10:00:00Z")

        assertTrue(WalletModalState(wallet = active).showsContactLink)
        assertFalse(WalletModalState().showsContactLink)
        assertFalse(WalletModalState(wallet = cash).showsContactLink)
        assertFalse(WalletModalState(wallet = frozen).showsContactLink)
        assertFalse(WalletModalState(wallet = frozen.copy(invitation = InvitationDto("t", "Ame"))).showsContactLink)
        assertTrue(WalletModalState(wallet = frozen.copy(linked = true)).showsContactLink)
    }

    @Test
    fun `a frozen Contact wallet offers no invitation`() = runBlocking {
        store.add(contact(1, "Old", frozen = true))
        createViewModel()
        openEditOf(1)

        viewModel.onInviteNameChange("Ame")
        viewModel.onCreateInvitation()

        assertTrue(writes().isEmpty())
    }

    // --- The link ---

    @Test
    fun `the invitation link is the web origin's join path with the token encoded`() {
        assertEquals("https://budjetame.de/join?invite=a%2Fb%2Bc", invitationLink("https://budjetame.de", "a/b+c"))
        assertEquals("https://dev.budjetame.de", webOriginOf("https://dev.budjetame.de/api/"))
        assertEquals("https://budjetame.de", webOriginOf("https://budjetame.de/api"))
    }
}
