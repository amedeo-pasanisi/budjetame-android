package com.budjetame.android.ui.transactions

import androidx.compose.ui.graphics.Color
import com.budjetame.android.R
import com.budjetame.android.data.api.DraftTransactionDto
import com.budjetame.android.data.api.MirrorSide
import com.budjetame.android.data.api.TransactionDto
import com.budjetame.android.data.api.isMirror
import com.budjetame.android.data.api.mirrorSide
import com.budjetame.android.ui.common.UiText

/*
 * What Mirroring (issue #93, web #156) says on the Transactions tab, in the
 * web's words (drafts.mirror, drafts.noDiscard, transactions.mirror.*).
 */

/** The web's indigo-700 for the mirror line on a ledger row and in the form. */
internal val MIRROR_INDIGO = Color(0xFF4338CA)

/** "{name} recorded this with you" under a mirrored Draft's row; null for a
 * Draft of the Account's own Assistant. The name is the one I know the other
 * person by, never their email. */
fun mirroredDraftAuthorLine(draft: DraftTransactionDto): UiText? =
    if (draft.isMirror) UiText.of(R.string.drafts_mirror, draft.entered_by.orEmpty()) else null

/** Why a mirrored Draft has no Discard button, and what to do instead. */
fun mirroredDraftNoDiscardLine(draft: DraftTransactionDto): UiText? =
    if (draft.isMirror) UiText.of(R.string.drafts_no_discard, draft.entered_by.orEmpty()) else null

/** The line saying the other side of a mirrored pair. */
fun mirrorSideText(side: MirrorSide): UiText = UiText.of(
    when (side) {
        MirrorSide.PENDING -> R.string.transactions_mirror_pending
        MirrorSide.APPROVED -> R.string.transactions_mirror_approved
        MirrorSide.TWIN -> R.string.transactions_mirror_twin
    },
)

/** A ledger row's mirror line; null for a Transaction outside a live pair. */
fun mirrorSideLine(transaction: TransactionDto): UiText? = transaction.mirrorSide?.let(::mirrorSideText)
