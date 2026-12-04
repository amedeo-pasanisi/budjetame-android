package com.budjetame.android.data.api

import kotlinx.serialization.Serializable

/**
 * A Shared Expense (issue #90, web #153, CONTEXT.md): something paid for
 * several people, sent once to `POST /shared-expenses`, which writes
 * ordinary Transactions and stores nothing else — my Share as an Expense on
 * the paying Wallet (when I am included) and one Share Transfer from it to
 * each Contact Wallet.
 *
 * The equal split, I paid: `wallet_id`, `contact_wallet_ids` in the form's
 * order (the order the leftover cents go in, after me) and `include_me`.
 * `category_id` is the Category of my own Share, null (omitted) when I am
 * not included.
 *
 * Typed Shares, I paid (#91, web #154): `contact_shares`, one per
 * `contact_wallet_ids` entry in the same order, and `my_share` exactly when
 * I am one of the people (the server ignores `include_me` then).
 *
 * A Contact Wallet paid (#91): `paid_by_wallet_id`, `amount` is my own
 * Share, `category_id` its Category; no `wallet_id`, no people, no Shares —
 * the server writes one Expense on that Contact Wallet.
 *
 * Null fields stay off the wire (the converter skips default values).
 */
@Serializable
data class SharedExpenseCreateRequest(
    val date: String,
    val amount: String,
    val description: String? = null,
    val wallet_id: Int? = null,
    val category_id: Int? = null,
    val contact_wallet_ids: List<Int>,
    val include_me: Boolean,
    val my_share: String? = null,
    val contact_shares: List<String>? = null,
    val paid_by_wallet_id: Int? = null,
)

/** What `POST /shared-expenses` wrote: my Expense first (if any), then the
 * Transfers in form order, and the Cash negative-balance indicator. */
@Serializable
data class SharedExpenseResultDto(
    val transactions: List<TransactionDto>,
    val warning: Boolean = false,
)
