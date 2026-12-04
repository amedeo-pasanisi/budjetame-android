package com.budjetame.android.data.api

/*
 * Mirroring (CONTEXT.md; web #156, ADR-0039 in the web repo): what a Contact
 * link does — a Transaction the other Account records on its linked Contact
 * Wallet reaches this Account as a Draft Transaction it can only Approve.
 *
 * The wire values the server sends on Drafts (`origin`, `purpose`,
 * `bundle_kind`, `own_wallet_field`) and on Transactions (`mirror_role`,
 * `mirror_state`) travel as plain strings on the DTOs, so a value this
 * version of the app does not know yet never fails a whole list; this file
 * is the one place that names them and reads them. `bundle_key` and
 * `mirror_key` are opaque: grouped by or sent back verbatim, never parsed.
 */

/** Where a Draft came from: the Account's own Assistant, or the other side
 * of a Contact link. */
object DraftOrigin {
    const val ASSISTANT = "assistant"
    const val MIRROR = "mirror"
}

/** What a Draft proposes: a new Transaction, or — on a mirrored pair the
 * other person edited or deleted (web #158) — a change to one I have. */
object DraftPurpose {
    const val NEW = "new"
    const val REPLACEMENT = "replacement"
    const val REMOVAL = "removal"
}

/** Which kind of bundle a Draft belongs to, when it carries a `bundle_key`. */
object DraftBundleKind {
    const val SHARED_EXPENSE = "shared_expense"
    const val MIRROR = "mirror"
}

/** The Transfer leg of a mirrored Draft left for me to fill with a Wallet
 * of my own, as `own_wallet_field` names it. */
enum class MirrorOwnLeg { SOURCE, DESTINATION }

/** True when the Draft mirrors what the other person of a Contact link
 * recorded: it has no Discard, and keeps its type, amount, date and my
 * Contact Wallet for them. */
val DraftTransactionDto.isMirror: Boolean get() = origin == DraftOrigin.MIRROR

/** True when the Draft proposes a correction or a removal of a Transaction I
 * already have (web #158): Approved as it stands, never through the form. */
val DraftTransactionDto.isChange: Boolean
    get() = isMirror && (purpose == DraftPurpose.REPLACEMENT || purpose == DraftPurpose.REMOVAL)

/** A change Draft is Approved as it stands (issue #95, web #158): it has no
 * Edit, so no form opens for it. */
val DraftTransactionDto.offersEdit: Boolean get() = !isChange

/** Only what the Account's own Assistant wrote can be Discarded. */
val DraftTransactionDto.offersDiscard: Boolean get() = !isMirror

/** The Transfer leg of a mirrored Draft that is mine to choose; null for any
 * other Draft, and for a mirrored one with no own leg (a Share, web #157). */
val DraftTransactionDto.mirrorOwnLeg: MirrorOwnLeg?
    get() = when {
        !isMirror -> null
        own_wallet_field == "source_wallet_id" -> MirrorOwnLeg.SOURCE
        own_wallet_field == "destination_wallet_id" -> MirrorOwnLeg.DESTINATION
        else -> null
    }

/** Which half of a live mirrored pair a Transaction is. */
object MirrorRole {
    const val ORIGIN = "origin"
    const val TWIN = "twin"
}

/** The other side's state of a mirrored Transaction. */
object MirrorState {
    const val PENDING = "pending"
    const val APPROVED = "approved"
    const val CHANGE_PENDING = "change_pending"
}

/** True while a correction or a removal I made to a mirrored pair waits for
 * the other person's Approve (issue #95, web #158), on either half. */
val TransactionDto.isChangePending: Boolean get() = mirror_state == MirrorState.CHANGE_PENDING

/** The one thing of the other Account's ledger I may see on a Transaction of
 * mine (web #156): whether their side of what I recorded is still a Draft or
 * was Approved, or that this Transaction is my Approved mirror of theirs. */
enum class MirrorSide { PENDING, APPROVED, TWIN }

/** This Transaction's [MirrorSide], null for any Transaction not part of a
 * live mirrored pair (and for states that belong to later tickets). */
val TransactionDto.mirrorSide: MirrorSide?
    get() = when {
        mirror_role == MirrorRole.ORIGIN && mirror_state == MirrorState.PENDING -> MirrorSide.PENDING
        mirror_role == MirrorRole.ORIGIN && mirror_state == MirrorState.APPROVED -> MirrorSide.APPROVED
        mirror_role == MirrorRole.TWIN -> MirrorSide.TWIN
        else -> null
    }
