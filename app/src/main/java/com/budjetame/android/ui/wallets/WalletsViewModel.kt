package com.budjetame.android.ui.wallets

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.budjetame.android.R
import com.budjetame.android.data.api.ApiException
import com.budjetame.android.data.api.DataVersion
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.data.api.WalletType
import com.budjetame.android.data.wallet.WalletGateway
import com.budjetame.android.ui.common.FieldErrors
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.ui.common.amountFieldError
import com.budjetame.android.ui.common.apiErrorMessage
import com.budjetame.android.ui.common.parseAmountInput
import com.budjetame.android.ui.common.ruleMessageOr
import com.budjetame.android.ui.undo.DeletedEntity
import com.budjetame.android.ui.undo.UndoSink
import java.math.BigDecimal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The create/edit/freeze/delete Wallet modal's draft (null = modal closed). Shared
 * by every host of the modal: the Wallets screen (ticket #15) and the
 * Transaction form's inline "New wallet…" creation (ADR-0013, ticket #21) —
 * one draft type, so the create form cannot drift between its hosts.
 */
data class WalletModalState(
    val wallet: WalletDto? = null,
    val name: String = "",
    val type: WalletType = WalletType.CHECKING,
    val openingBalance: String = "",
    /** The server's rejection — the form-level banner, never mixed with
     * [fieldErrors]. */
    val error: UiText? = null,
    /** The last Save attempt's Field Errors (ADR-0009), keyed by
     * [WalletFields]: set only by a host's submit, never cleared by typing. */
    val fieldErrors: FieldErrors = emptyMap(),
    val submitting: Boolean = false,
    val confirmingFreeze: Boolean = false,
    val freezing: Boolean = false,
    val freezeError: UiText? = null,
    /** True while a Frozen Wallet's delete is in flight (web ADR-0034). */
    val deleting: Boolean = false,
    /** Why the last delete failed — the backend's rule ("This wallet has 12
     * transactions") through the error catalogue, or the generic line. */
    val deleteError: UiText? = null,
    /** The Contact link section's own state (issue #92). */
    val contactLink: ContactLinkState = ContactLinkState(),
) {
    val editing: Boolean get() = wallet != null

    /** Submit-and-validate (ADR-0009): Save is disabled by in-flight work
     * only — a save, a freeze, a delete or a Contact link write — never by
     * validation. */
    val busy: Boolean get() = submitting || freezing || deleting || contactLink.busy

    /** The Contact link section shows on a Contact Wallet's edit modal only
     * (web #155); a Frozen Wallet is read-only, so it shows there only to
     * cut a link the Wallet still carries — never to invite. */
    val showsContactLink: Boolean
        get() = wallet != null && wallet.type == WalletType.CONTACT && (!wallet.frozen || wallet.linked)

    /** A linked Frozen Contact Wallet's Delete cuts the Contact link (issue
     * #97, web #160): the modal says so beforehand, naming the other
     * person; null for any other Wallet. */
    val deleteLinkWarning: UiText?
        get() = wallet?.takeIf { it.frozen }?.let(::linkedNameOf)
            ?.let { UiText.of(R.string.wallet_form_delete_cuts_link, it) }

    /** Freeze only when the balance is exactly €0 (ADR-0002). */
    val canFreeze: Boolean
        get() = editing && wallet?.let { BigDecimal(it.balance).compareTo(BigDecimal.ZERO) == 0 } == true
}

/**
 * The Contact link section of a Contact Wallet's modal (issue #92, web
 * #155): the name I go by while inviting, its Field Error, the write in
 * flight, the tap-again confirmation shared by Revoke and Cut, and the last
 * refusal. What the section shows — invite, a pending invitation, linked —
 * is read from the Wallet itself.
 */
data class ContactLinkState(
    val name: String = "",
    /** True while a pending invitation is being replaced by a new link: the
     * section asks for the name again under the link it shows. */
    val replacing: Boolean = false,
    val fieldErrors: FieldErrors = emptyMap(),
    val busy: Boolean = false,
    val confirming: Boolean = false,
    val error: UiText? = null,
)

/** The other person's name on a linked Contact Wallet ("Linked with …"),
 * the Wallet's own name when the server has none; null when not linked. */
fun linkedNameOf(wallet: WalletDto): String? =
    if (wallet.linked) wallet.linked_name ?: wallet.name else null

/** The Wallet form's Field Error keys (ADR-0009): one per field a message
 * can render under. */
object WalletFields {
    const val NAME = "name"
    const val OPENING_BALANCE = "openingBalance"
    /** The Contact link section's "Your name" (issue #92). */
    const val INVITE_NAME = "inviteName"
}

/**
 * Submit-and-validate (ADR-0009, mirror of the web WalletForm's
 * `validate()`): one Field Error per wrong field of [form], empty when it
 * may save. Name is required in create and edit. The Opening balance
 * (create only) is an optional tolerant Amount Input: blank stays valid —
 * the Wallet starts at €0 — while a typed value must be a positive amount,
 * so an explicit "0" is rejected like the web's (leave it blank instead);
 * a Contact Wallet's disabled field is never judged. Shared by every host of the Wallet modal, so the rule cannot
 * drift between the Wallets screen and the inline creates (ADR-0013).
 */
fun validateWalletForm(form: WalletModalState): FieldErrors = buildMap {
    if (form.name.isBlank()) put(WalletFields.NAME, UiText.of(R.string.field_error_name_empty))
    if (!form.editing && form.type != WalletType.CONTACT && form.openingBalance.isNotBlank()) {
        amountFieldError(form.openingBalance)?.let { put(WalletFields.OPENING_BALANCE, it) }
    }
}

/**
 * The opening balance to send for a create draft that passed
 * [validateWalletForm]: "0.00" for a Contact Wallet or a blank field (no
 * Opening Balance Transaction), otherwise the tolerant parser's canonical
 * value — never the typed text.
 */
fun walletOpeningBalanceToSend(form: WalletModalState): String =
    if (form.type == WalletType.CONTACT || form.openingBalance.isBlank()) {
        "0.00"
    } else {
        parseAmountInput(form.openingBalance)!!.toPlainString()
    }

/**
 * The Wallets screen's state machine (ticket #15), ported from the web app's
 * WalletsScreen + WalletForm: load with sections, create/rename/freeze,
 * one-tap unfreeze, and the one-tap delete of a Frozen Wallet whose Undo
 * entry goes to the shell's [undoSink] (web ADR-0034) — with the web's
 * exact error strings. Data is refetched in
 * the background when the global data version bumps (ADR-0002).
 */
class WalletsViewModel(
    private val wallets: WalletGateway,
    private val undoSink: UndoSink = UndoSink.None,
) : ViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val loadError: UiText? = null,
        val wallets: List<WalletDto> = emptyList(),
        val frozenExpanded: Boolean = false,
        val unfreezeError: UiText? = null,
        val modal: WalletModalState? = null,
    ) {
        val sections: List<WalletSection> get() = walletSections(wallets)
        val frozenWallets: List<WalletDto> get() = frozenWalletsOf(wallets)
    }

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    init {
        // ADR-0002: the transport bumps the data version after every write, and
        // this screen refetches in the background. The first emission (the
        // current version) is the initial load.
        viewModelScope.launch {
            DataVersion.version.collect { reload() }
        }
    }

    fun openCreate() {
        _uiState.update { it.copy(modal = WalletModalState(), unfreezeError = null) }
    }

    fun openEdit(wallet: WalletDto) {
        _uiState.update {
            it.copy(modal = WalletModalState(wallet = wallet, name = wallet.name), unfreezeError = null)
        }
    }

    fun closeModal() {
        _uiState.update { it.copy(modal = null) }
    }

    fun unfreezeFromModal() {
        val modal = _uiState.value.modal ?: return
        if (modal.busy) return
        val wallet = modal.wallet ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(unfreezeError = null) }
            try {
                val unfrozen = wallets.unfreezeWallet(wallet.id)
                _uiState.update { state ->
                    state.copy(
                        wallets = state.wallets.map { existing ->
                            if (existing.id == unfrozen.id) unfrozen else existing
                        },
                        modal = null,
                    )
                }
            } catch (_: Exception) {
                _uiState.update { state ->
                    state.copy(unfreezeError = UiText.of(R.string.errors_wallets_unfreeze))
                }
            }
        }
    }

    fun onNameChange(value: String) = updateModal { it.copy(name = value, error = null) }

    fun onTypeChange(value: WalletType) = updateModal {
        if (value == WalletType.CONTACT) {
            // A Contact wallet starts at €0: drop any drafted amount.
            it.copy(type = value, openingBalance = "", error = null)
        } else {
            it.copy(type = value, error = null)
        }
    }

    fun onOpeningBalanceChange(value: String) =
        updateModal { it.copy(openingBalance = value, error = null) }

    /**
     * Submit-and-validate (ADR-0009): validate first — any Field Error is
     * stored on the modal and nothing is written; a valid form clears them
     * and saves exactly as before. Only the next Save refreshes the errors.
     */
    fun submit() {
        val modal = _uiState.value.modal ?: return
        if (modal.busy) return
        val fieldErrors = validateWalletForm(modal)
        updateModal { it.copy(fieldErrors = fieldErrors) }
        if (fieldErrors.isNotEmpty()) return
        if (modal.editing) rename(modal) else create(modal)
    }

    fun onFreezeTap() {
        val modal = _uiState.value.modal ?: return
        if (!modal.canFreeze) return
        if (!modal.confirmingFreeze) {
            updateModal { it.copy(confirmingFreeze = true, freezeError = null) }
            return
        }
        val wallet = modal.wallet ?: return
        viewModelScope.launch {
            updateModal { it.copy(freezing = true, freezeError = null) }
            try {
                wallets.freezeWallet(wallet.id)
                _uiState.update { state ->
                    state.copy(
                        wallets = state.wallets.map { existing ->
                            if (existing.id == wallet.id) existing.copy(frozen = true) else existing
                        },
                        modal = null,
                    )
                }
            } catch (error: ApiException) {
                updateModal {
                    it.copy(
                        confirmingFreeze = false,
                        freezing = false,
                        freezeError = if (error.status == 422) {
                            UiText.of(R.string.errors_wallets_freeze_balance)
                        } else {
                            UiText.of(R.string.errors_wallets_freeze)
                        },
                    )
                }
            } catch (_: Exception) {
                updateModal {
                    it.copy(confirmingFreeze = false, freezing = false, freezeError = UiText.of(R.string.errors_wallets_freeze))
                }
            }
        }
    }

    /**
     * Delete the modal's Frozen Wallet (web ADR-0034): one tap, no confirm
     * step — the Undo entry is the confirmation. The button is always
     * tappable; the backend refuses a Wallet with history and the modal
     * shows its reason inline. A success drops the Wallet from the list,
     * closes the modal and hands the deleted row to the Undo stack.
     */
    fun onDeleteTap() {
        val modal = _uiState.value.modal ?: return
        val wallet = modal.wallet ?: return
        if (modal.busy || !wallet.frozen) return
        viewModelScope.launch {
            updateModal { it.copy(deleting = true, deleteError = null) }
            try {
                val deleted = wallets.deleteWallet(wallet.id)
                undoSink.pushDeleted(DeletedEntity.Wallet(deleted))
                _uiState.update { state ->
                    state.copy(
                        wallets = state.wallets.filterNot { it.id == wallet.id },
                        // Only this Wallet's modal closes: one opened on
                        // another row meanwhile stays.
                        modal = state.modal?.takeUnless { it.wallet?.id == wallet.id },
                    )
                }
            } catch (error: ApiException) {
                updateModal {
                    it.copy(
                        deleting = false,
                        // A delete has no name to conflict on: any status
                        // but a cataloged 422 rule is the generic line.
                        deleteError = apiErrorMessage(
                            error,
                            UiText.of(R.string.errors_wallets_delete),
                            UiText.of(R.string.errors_wallets_delete),
                        ),
                    )
                }
            } catch (_: Exception) {
                updateModal { it.copy(deleting = false, deleteError = UiText.of(R.string.errors_wallets_delete)) }
            }
        }
    }

    fun onInviteNameChange(value: String) =
        updateModal { it.copy(contactLink = it.contactLink.copy(name = value)) }

    /**
     * Create an invitation link on the modal's Contact Wallet under the name
     * I go by (issue #92); a pending one is replaced. An empty name is a
     * Field Error and sends nothing. A Frozen or linked Wallet offers no
     * invitation.
     */
    fun onCreateInvitation() {
        val modal = _uiState.value.modal ?: return
        val wallet = modal.wallet ?: return
        if (modal.busy || wallet.type != WalletType.CONTACT || wallet.frozen || wallet.linked) return
        val name = modal.contactLink.name.trim()
        val fieldErrors: FieldErrors = if (name.isEmpty()) {
            mapOf(WalletFields.INVITE_NAME to UiText.of(R.string.field_error_name_empty))
        } else {
            emptyMap()
        }
        updateModal { it.copy(contactLink = it.contactLink.copy(fieldErrors = fieldErrors)) }
        if (fieldErrors.isNotEmpty()) return
        runContactLinkWrite(wallet.id, R.string.contact_link_invite_error) { wallets.createInvitation(wallet.id, name) }
    }

    /** "Create a new link" under a pending invitation (issue #92): the name
     * prompt opens, starting from the name I went by; creating replaces the
     * pending invitation, whose link stops working. */
    fun onNewInvitationTap() {
        val modal = _uiState.value.modal ?: return
        val invitation = modal.wallet?.invitation ?: return
        if (modal.busy) return
        updateModal {
            it.copy(contactLink = ContactLinkState(name = invitation.inviter_name, replacing = true))
        }
    }

    /** Revoke the pending invitation: the first tap arms the confirmation,
     * the second revokes — the link already sent stops working. */
    fun onRevokeInvitationTap() {
        val wallet = _uiState.value.modal?.wallet ?: return
        if (wallet.invitation == null) return
        confirmThen(wallet.id, R.string.contact_link_revoke_error) { wallets.revokeInvitation(wallet.id) }
    }

    /** Cut the Contact link, with the same tap-again confirmation; both
     * sides keep their Wallets and Transactions. */
    fun onCutLinkTap() {
        val wallet = _uiState.value.modal?.wallet ?: return
        if (!wallet.linked) return
        confirmThen(wallet.id, R.string.contact_link_cut_error) { wallets.cutContactLink(wallet.id) }
    }

    private fun confirmThen(walletId: Int, @StringRes fallback: Int, write: suspend () -> WalletDto) {
        val modal = _uiState.value.modal ?: return
        if (modal.busy) return
        if (!modal.contactLink.confirming) {
            updateModal { it.copy(contactLink = it.contactLink.copy(confirming = true, error = null)) }
            return
        }
        runContactLinkWrite(walletId, fallback, write)
    }

    /** One Contact link write: the Wallet it answers replaces the held one
     * in the list and in the modal, which stays open; a refusal is said by
     * its rule code (#89), else by [fallback]. The transport bumps
     * DataVersion on success (ADR-0002). */
    private fun runContactLinkWrite(walletId: Int, @StringRes fallback: Int, write: suspend () -> WalletDto) {
        viewModelScope.launch {
            updateModal { it.copy(contactLink = it.contactLink.copy(busy = true, error = null)) }
            try {
                val updated = write()
                _uiState.update { state ->
                    state.copy(
                        wallets = state.wallets.map { if (it.id == updated.id) updated else it },
                        modal = state.modal?.let { modal ->
                            if (modal.wallet?.id == walletId) {
                                modal.copy(wallet = updated, contactLink = ContactLinkState())
                            } else {
                                modal
                            }
                        },
                    )
                }
            } catch (error: Exception) {
                updateModal {
                    it.copy(
                        contactLink = it.contactLink.copy(
                            busy = false,
                            confirming = false,
                            error = error.ruleMessageOr(UiText.of(fallback)),
                        ),
                    )
                }
            }
        }
    }

    fun toggleFrozenExpanded() {
        _uiState.update { it.copy(frozenExpanded = !it.frozenExpanded, unfreezeError = null) }
    }

    fun unfreeze(wallet: WalletDto) {
        viewModelScope.launch {
            _uiState.update { it.copy(unfreezeError = null) }
            try {
                val unfrozen = wallets.unfreezeWallet(wallet.id)
                _uiState.update { state ->
                    state.copy(
                        wallets = state.wallets.map { existing ->
                            if (existing.id == unfrozen.id) unfrozen else existing
                        },
                    )
                }
            } catch (_: Exception) {
                _uiState.update { it.copy(unfreezeError = UiText.of(R.string.errors_wallets_unfreeze)) }
            }
        }
    }

    fun retry() {
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true, loadError = null) }
            reload()
        }
    }

    private fun create(modal: WalletModalState) {
        val openingBalance = walletOpeningBalanceToSend(modal)
        viewModelScope.launch {
            updateModal { it.copy(submitting = true, error = null) }
            try {
                val created = wallets.createWallet(modal.name.trim(), modal.type, openingBalance)
                _uiState.update { state ->
                    state.copy(wallets = state.wallets + created, modal = null)
                }
            } catch (error: ApiException) {
                updateModal {
                    it.copy(
                        submitting = false,
                        error = apiErrorMessage(
                            error,
                            UiText.of(R.string.errors_wallets_conflict),
                            UiText.of(R.string.errors_wallets_create),
                        ),
                    )
                }
            } catch (_: Exception) {
                updateModal { it.copy(submitting = false, error = UiText.of(R.string.errors_wallets_create)) }
            }
        }
    }

    private fun rename(modal: WalletModalState) {
        val wallet = modal.wallet ?: return
        viewModelScope.launch {
            updateModal { it.copy(submitting = true, error = null) }
            try {
                val renamed = wallets.renameWallet(wallet.id, modal.name.trim())
                _uiState.update { state ->
                    state.copy(
                        wallets = state.wallets.map { existing ->
                            if (existing.id == renamed.id) renamed else existing
                        },
                        modal = null,
                    )
                }
            } catch (error: ApiException) {
                updateModal {
                    it.copy(
                        submitting = false,
                        error = apiErrorMessage(
                            error,
                            UiText.of(R.string.errors_wallets_conflict),
                            UiText.of(R.string.errors_wallets_rename),
                        ),
                    )
                }
            } catch (_: Exception) {
                updateModal { it.copy(submitting = false, error = UiText.of(R.string.errors_wallets_rename)) }
            }
        }
    }

    /**
     * Fetch the list. A failed background refetch keeps the held data on
     * screen (ADR-0002); a failure with nothing to show surfaces the error.
     */
    private suspend fun reload() {
        try {
            val loaded = wallets.fetchWallets()
            _uiState.update { it.copy(wallets = loaded, loadError = null, loading = false) }
        } catch (_: Exception) {
            _uiState.update { state ->
                if (state.wallets.isEmpty()) {
                    state.copy(loadError = UiText.of(R.string.errors_wallets_load), loading = false)
                } else {
                    state.copy(loading = false)
                }
            }
        }
    }

    private fun updateModal(transform: (WalletModalState) -> WalletModalState) {
        _uiState.update { state ->
            state.modal?.let { state.copy(modal = transform(it)) } ?: state
        }
    }
}
