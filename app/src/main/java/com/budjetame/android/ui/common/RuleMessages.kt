package com.budjetame.android.ui.common

import androidx.annotation.StringRes
import com.budjetame.android.R
import com.budjetame.android.data.api.ApiException

/*
 * Rule messages (issue #89, web #152): a refused ledger rule answers its 422
 * as `{"detail", "code", "params"}`, and the phone says it from its string
 * catalog by the code, in the Account's Locale, with the params filled in —
 * the web's `rule.<code>` entries (frontend/src/i18n/catalogs.ts), word for
 * word, as `rule_<code with dots as underscores>` in strings_rules.xml.
 *
 * To say a new code: add its English to values/strings_rules.xml and its
 * Italian to values-it/strings_rules.xml, then register it in [RULES] with
 * the names of its params in the order of the resource's %1$s, %2$s, ….
 * Every screen that reads a server error through [serverMessageOr],
 * [apiErrorMessage] or [ruleMessageOr] then says it.
 */

/** The catalog sentence for the rule [code] with its [params], or null when
 * the catalog does not know the code or a param its sentence needs is
 * missing. */
fun ruleMessage(code: String, params: Map<String, String>): UiText? {
    val rule = RULES[code] ?: return null
    val values = rule.params.map { name -> params[name] ?: return null }
    return UiText.Res(rule.id, values)
}

/**
 * What this failure says when the server named its rule: the catalog
 * sentence for its `code`, or — for a code the catalog does not know yet —
 * its `detail` through the error catalogue ([serverMessage]), shown as the
 * server wrote it when that does not know it either. Null for an error that
 * carries no code, which callers handle as before.
 */
fun ApiException.ruleMessage(): UiText? {
    val code = code ?: return null
    return ruleMessage(code, params) ?: detail?.let(::serverMessage)
}

/**
 * The rules a Recurring link can be refused for (web ADR-0041), by code —
 * the web's `LINK_RULES` (frontend/src/ruleErrors.ts): the Transaction form
 * says them under its link rows rather than in the banner. Listed one by
 * one, so a code is never routed by the look of its name: a new link rule
 * the server names is added here and to [RULES]. Most carry the
 * definition's `name`, and the Occurrence's `date` where one is at stake.
 */
val LINK_RULES: Set<String> = setOf(
    "transaction.recurring_cost_not_found",
    "transaction.recurring_income_not_found",
    "transaction.frozen_recurring_cost",
    "transaction.frozen_recurring_income",
    "transaction.cost_link_expense_only",
    "transaction.income_link_income_only",
    "transaction.cost_link_destination",
    "transaction.income_link_source",
    "transaction.contact_to_contact_link",
    "transaction.link_transfer_pair",
    "transaction.link_not_on_transaction",
    "transaction.link_listed_twice",
    "transaction.link_occurrence_twice",
    "transaction.occurrence_paid",
)

/**
 * What this failure says under the Transaction form's link rows, when it
 * is one of [LINK_RULES]: the catalog sentence for its code — never the
 * server's English `detail` — or, when a param its sentence needs is
 * missing, the plain "could not be saved" line. Null for any other
 * failure, which the form says in its banner.
 */
fun ApiException.linkRuleMessage(): UiText? {
    val code = code?.takeIf { it in LINK_RULES } ?: return null
    return ruleMessage(code, params) ?: UiText.of(R.string.transaction_form_links_refused)
}

/** This failure's rule sentence ([ApiException.ruleMessage]) when it named
 * one, else [fallback]: for refusals whose screen shows one fixed line
 * otherwise (a Draft's Discard). */
fun Throwable.ruleMessageOr(fallback: UiText): UiText = (this as? ApiException)?.ruleMessage() ?: fallback

/** A registered rule: its sentence and the param names it is filled with. */
private class Rule(@StringRes val id: Int, val params: List<String>)

private fun rule(@StringRes id: Int, vararg params: String) = Rule(id, params.toList())

private val RULES: Map<String, Rule> = mapOf(
    // Drafts (services/draft_transactions.py, draft_bundles.py)
    "draft.no_discard" to rule(R.string.rule_draft_no_discard),
    "draft.fixed_by_mirror" to rule(R.string.rule_draft_fixed_by_mirror),
    "draft.is_change" to rule(R.string.rule_draft_is_change),
    "draft.not_a_change" to rule(R.string.rule_draft_not_a_change),
    "draft.bundle_incomplete" to rule(R.string.rule_draft_bundle_incomplete),
    "draft.in_bundle" to rule(R.string.rule_draft_in_bundle),
    "draft.type_required" to rule(R.string.rule_draft_type_required),
    "draft.amount_required" to rule(R.string.rule_draft_amount_required),
    "draft.date_required" to rule(R.string.rule_draft_date_required),
    // Shared Expenses (services/shared_expenses.py)
    "paying_wallet.missing" to rule(R.string.rule_paying_wallet_missing),
    "paying_wallet.contact" to rule(R.string.rule_paying_wallet_contact),
    "shared_expense.no_contacts" to rule(R.string.rule_shared_expense_no_contacts),
    "shared_expense.not_a_contact" to rule(R.string.rule_shared_expense_not_a_contact),
    "shared_expense.amount_too_small" to rule(R.string.rule_shared_expense_amount_too_small),
    "shared_expense.shares_sum" to rule(R.string.rule_shared_expense_shares_sum, "sum", "amount"),
    "shared_expense.payer_not_contact" to rule(R.string.rule_shared_expense_payer_not_contact),
    // Transactions (services/transactions.py)
    "wallet.frozen" to rule(R.string.rule_wallet_frozen),
    "transaction.category_type" to rule(R.string.rule_transaction_category_type),
    "transaction.type" to rule(R.string.rule_transaction_type),
    "transaction.transfer_wallets" to rule(R.string.rule_transaction_transfer_wallets),
    "transaction.same_wallets" to rule(R.string.rule_transaction_same_wallets),
    "transaction.transfer_fields" to rule(R.string.rule_transaction_transfer_fields),
    "transaction.transfer_category" to rule(R.string.rule_transaction_transfer_category),
    "transaction.wallet_required" to rule(R.string.rule_transaction_wallet_required),
    "transaction.wallets_transfer_only" to rule(R.string.rule_transaction_wallets_transfer_only),
    "transaction.income_on_contact" to rule(R.string.rule_transaction_income_on_contact),
    // Recurring links (web ADR-0041): a refusal names its definition, and
    // the Occurrence where one is at stake.
    "transaction.cost_link_expense_only" to rule(R.string.rule_transaction_cost_link_expense_only, "name"),
    "transaction.income_link_income_only" to rule(R.string.rule_transaction_income_link_income_only, "name"),
    "transaction.cost_link_destination" to rule(R.string.rule_transaction_cost_link_destination, "name"),
    "transaction.income_link_source" to rule(R.string.rule_transaction_income_link_source, "name"),
    "transaction.contact_to_contact_link" to rule(R.string.rule_transaction_contact_to_contact_link),
    "transaction.frozen_recurring_cost" to rule(R.string.rule_transaction_frozen_recurring_cost, "name"),
    "transaction.frozen_recurring_income" to rule(R.string.rule_transaction_frozen_recurring_income, "name"),
    "transaction.occurrence_paid" to rule(R.string.rule_transaction_occurrence_paid, "date", "name"),
    "transaction.link_occurrence_twice" to rule(R.string.rule_transaction_link_occurrence_twice, "name", "date"),
    "transaction.link_transfer_pair" to rule(R.string.rule_transaction_link_transfer_pair),
    "transaction.link_not_on_transaction" to rule(R.string.rule_transaction_link_not_on_transaction),
    "transaction.link_listed_twice" to rule(R.string.rule_transaction_link_listed_twice, "name"),
    "transaction.recurring_cost_not_found" to rule(R.string.rule_transaction_recurring_cost_not_found),
    "transaction.recurring_income_not_found" to rule(R.string.rule_transaction_recurring_income_not_found),
    "transaction.opening_balance" to rule(R.string.rule_transaction_opening_balance),
    "transaction.coordinates" to rule(R.string.rule_transaction_coordinates),
    "transaction.share_transfer_only" to rule(R.string.rule_transaction_share_transfer_only),
    "transaction.id_taken" to rule(R.string.rule_transaction_id_taken),
    // Invitations and Contact links (services/contact_links.py)
    "invitation.own" to rule(R.string.rule_invitation_own),
    "invitation.already_linked" to rule(R.string.rule_invitation_already_linked),
    "contact_link.not_contact" to rule(R.string.rule_contact_link_not_contact),
    "contact_link.wallet_frozen" to rule(R.string.rule_contact_link_wallet_frozen),
    "contact_link.wallet_linked" to rule(R.string.rule_contact_link_wallet_linked),
)
