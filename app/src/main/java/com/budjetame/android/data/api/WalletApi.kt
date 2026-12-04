package com.budjetame.android.data.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/** Wallet types (CONTEXT.md); the wire values match the backend's enum. */
@Serializable
enum class WalletType {
    @SerialName("checking") CHECKING,
    @SerialName("credit_card") CREDIT_CARD,
    @SerialName("cash") CASH,
    @SerialName("contact") CONTACT,
}

/** A Wallet as seen through the API, with its derived balance (ADR-0001). */
@Serializable
data class WalletDto(
    val id: Int,
    val name: String,
    val type: WalletType,
    val balance: String,
    val frozen: Boolean,
    val created_at: String,
    /** True while a Contact link ties this Contact Wallet to the one the
     * other person keeps for me (issue #92, web ADR-0040). */
    val linked: Boolean = false,
    /** The other person's name on a linked Wallet: the inviter sees its own
     * Contact Wallet's name, the opener the name typed on the invitation. */
    val linked_name: String? = null,
    /** The pending invitation of an unlinked Contact Wallet, if any. */
    val invitation: InvitationDto? = null,
)

/** A pending invitation: its token (the link carries it) and the name I go
 * by, typed when creating it (issue #92). */
@Serializable
data class InvitationDto(
    val token: String,
    val inviter_name: String,
)

@Serializable
data class InvitationCreateRequest(
    val name: String,
)

@Serializable
data class WalletCreateRequest(
    val name: String,
    val type: WalletType,
    val opening_balance: String,
)

@Serializable
data class WalletUpdateRequest(
    val name: String,
)

/**
 * Wallets resource (web issue #17): list/create/rename/freeze/unfreeze,
 * and the delete of a frozen, history-free Wallet with its undo (web
 * ADR-0034).
 */
interface WalletApi {

    /** `include_frozen=true` so the collapsed Frozen Wallets list can render. */
    @GET("wallets")
    suspend fun list(@Query("include_frozen") includeFrozen: Boolean): List<WalletDto>

    /** 201 with the created Wallet; 409 duplicate name; 422 invalid input. */
    @POST("wallets")
    suspend fun create(@Body body: WalletCreateRequest): WalletDto

    /** Rename (type immutable). 409 duplicate name; 422 frozen or invalid. */
    @PATCH("wallets/{id}")
    suspend fun rename(@Path("id") id: Int, @Body body: WalletUpdateRequest): WalletDto

    /**
     * Freeze a Wallet at balance exactly €0; 422 otherwise. An explicit
     * action since web v1.10.0: `DELETE wallets/{id}` is the real delete of
     * a frozen, history-free Wallet (ADR-0034).
     */
    @POST("wallets/{id}/freeze")
    suspend fun freeze(@Path("id") id: Int): WalletDto

    /** Unfreeze a Frozen Wallet, restoring it to active. */
    @POST("wallets/{id}/unfreeze")
    suspend fun unfreeze(@Path("id") id: Int): WalletDto

    /** Delete a Frozen Wallet no Transaction has ever touched, for good
     * (web ADR-0034). Answers the full row — the Undo replay payload. 422
     * with a rule `detail` on an active Wallet or one with history ("This
     * wallet has 12 transactions"). */
    @DELETE("wallets/{id}")
    suspend fun delete(@Path("id") id: Int): WalletDto

    /** Re-insert a deleted Wallet from the row [delete] answered: same id,
     * still frozen. 409 when its name was taken in the meantime. */
    @POST("wallets/undo")
    suspend fun undo(@Body body: WalletDto): WalletDto

    /** Create an invitation on a Contact Wallet, replacing a pending one
     * (issue #92). 201 with the Wallet carrying it; 422 `contact_link.*`. */
    @POST("wallets/{id}/invitation")
    suspend fun createInvitation(@Path("id") id: Int, @Body body: InvitationCreateRequest): WalletDto

    /** Revoke the pending invitation (idempotent); answers the Wallet. */
    @DELETE("wallets/{id}/invitation")
    suspend fun revokeInvitation(@Path("id") id: Int): WalletDto

    /** Cut the Contact link (idempotent): both sides keep their Wallets and
     * Transactions. Answers the Wallet, unlinked. */
    @DELETE("wallets/{id}/link")
    suspend fun cutLink(@Path("id") id: Int): WalletDto
}
