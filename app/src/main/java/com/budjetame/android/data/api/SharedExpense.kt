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
 * not included. The typed Shares and a Contact Wallet that paid (#91, web
 * #154) add `my_share`, `contact_shares` and `paid_by_wallet_id` here.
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
)

/** What `POST /shared-expenses` wrote: my Expense first (if any), then the
 * Transfers in form order, and the Cash negative-balance indicator. */
@Serializable
data class SharedExpenseResultDto(
    val transactions: List<TransactionDto>,
    val warning: Boolean = false,
)
