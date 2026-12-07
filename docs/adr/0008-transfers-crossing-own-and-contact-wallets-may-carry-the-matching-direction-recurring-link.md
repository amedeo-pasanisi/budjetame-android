# Transfers crossing an own Wallet and a Contact Wallet may carry the matching-direction recurring link — mirror of web ADR-0027

A Recurring Income's receipts are recorded by hand as linked Incomes — but when the payer is a Contact Wallet, the receipt *must* be a Transfer (Contact Wallets are never the Wallet of an Income), and until now Transfers could never carry a link (web ADR-0010/0011: "Transfer never carries a link"). The live gap: a recurring 300 €/month from Chiara (a Contact Wallet) arrives as a Transfer Chiara → Checking, so its Occurrence could never be marked Paid. Web ADR-0027 amends the rule: a Transfer whose legs are exactly one own (non-Contact) Wallet and one Contact Wallet may optionally carry one recurring link, and the **direction determines the kind** — a Transfer whose *source* is the Contact Wallet (money in) may link a **Recurring Income**; a Transfer whose *destination* is the Contact Wallet (money out) may link a **Recurring Cost**. Own↔own and Contact↔Contact Transfers never qualify. The Android app mirrors the decision by adoption, as it did for web ADR-0024/0025/0026: the shared backend (ADR-0001) owns the rule and rejects a link-set on a pair that does not qualify with a rule error — **never silently severed** — and the client mirrors the form behavior the web ships.

## The link contract is the typed links' own, unchanged

Everything the Expense/Income links already do carries over untouched: a link pays exactly the oldest Unpaid Occurrence at link time (pinned in `occurrence_date`, never reassigned by later date edits), the amount is never checked against the definition's, Skipped Occurrences are never payable, unlinking or deleting the Transfer frees the Occurrence, deleting the definition severs via `ON DELETE SET NULL`, a Paid Occurrence can never be Skipped, and Monthly Spendable is unaffected (Occurrences count by due date whether paid or not). Imports and exports still never carry links.

## The pair-and-direction rule lives in one pure predicate pair

`TransactionFormModel.kt` gains `transferCostLinkQualifies(source, destination)` and `transferIncomeLinkQualifies(source, destination)`: the first is true exactly when the destination is a Contact Wallet and the source is an own Wallet, the second when the source is a Contact Wallet and the destination is an own Wallet — the web form's `transferCostQualifies`/`transferIncomeQualifies` booleans. A missing leg never qualifies (both legs are always seeded in the form, so the corner is unreachable either way). The form renders `RecurringCostField`/`RecurringIncomeField` on a Transfer exactly when the predicate of the matching direction holds, reusing the shared helpers and composables: the stored pin while editing the very link on the row, else the picked definition's oldest Unpaid Occurrence ("Pays the occurrence of <date>."), the None option unlinks, and the field hides when there is nothing to pick or drop.

## The payload can never carry a stale link

The ViewModel's draft builder gates the wire keys by the same predicates (web parity: the form *sends null for a side that does not qualify*): the cost key rides only an Expense or a cost-qualifying Transfer, the income key only an Income or an income-qualifying Transfer. A pick made for a pair that the user then re-pointed out of qualification therefore never reaches the API — the backend never has to reject a client it could have prevented from lying.

## The edit contract: untouched = absent, null = unlink, value = (re)link

The backend's PATCH semantics need a present key to act — absent leaves the stored pin untouched (a mere amount/date edit never reassigns the Occurrence). The client's wire taxonomy already expressed that with one PATCH shape per linkable kind; a Transfer now gets the same treatment: two new shapes (`TransactionTransferCostLinkUpdateRequest`, `TransactionTransferIncomeLinkUpdateRequest`) carry exactly the touched kind's key — always present, null unlinking — selected by the same `recurringCostTouched`/`recurringIncomeTouched` flags as the Expense/Income shapes, so the untouched-kind key never exists on the wire. The legs and the type are immutable on edit (the wallet fields and the type selector freeze), so an edit can never re-point a linked Transfer out of qualification: the case the backend rejects with a rule error is unreachable from this client, and the client never has to unlink defensively.

## The read side needed nothing

The ledger's recurring-definition filter and the rows already follow the link columns whatever the Transaction's type (a Transfer's `recurring_income_id`/`recurring_cost_id` are ordinary columns), so a linked Transfer flows through the definition's filtered ledger and its ledger jump without special-casing — pinned by a seam test rather than assumed.

## Consequences

- The two pickers' docstrings drop "Transfer never renders it": they now name the qualifying pair instead.
- The seam suite's fake backend mirrors the new 422s (a link-set on a non-qualifying Transfer is rejected under the backend's messages) and accepts the qualifying creates/edits, pinning the oldest Unpaid Occurrence exactly as the real backend does.
- The glossary widens in both CONTEXT.md copies (web repo's pushed with its own ADR-0027): the Paid rule inside the Occurrence entry, the Transfer entry, and the link-contract rule bullet gain the Transfer legs; the delete-sever bullets say "linked Transactions".
- The `[Unreleased]` changelog gains the feature bullet (#47).

## Amended by web ADR-0041: a Transaction carries several Recurring links

Web ADR-0041 (web issue #163, mirrored here by issues #99 and #100) amends the "one link" part of this decision, as it does for web ADR-0010, ADR-0011 and ADR-0027; the pair-and-direction rule above stands. What changed on the phone:

- **Several links, one kind.** An Expense, an Income or a qualifying Transfer carries an ordered list of Recurring links, each paying one Occurrence — of different definitions, or several of the same one. The type and, for a Transfer, the direction still pick the kind, through the same two predicates; `linkKindOf` in `ui/transactions/RecurringLinkRows.kt` reads them once for the whole form.
- **One shape on the wire.** A Transaction response has `links`, each `{id, kind, definition_id, occurrence_date}`; `recurring_cost_id`, `recurring_income_id` and `occurrence_date` are gone. A write sends the complete ordered list the Transaction should end with — `{link_id}` for a link kept with its pin, `{definition_id}` for a new one the server resolves; a stored link left out is removed. The kind is never sent. On an edit, `links` left off the wire leaves the stored links and their pins untouched, which is what a date or amount edit sends; an empty list removes them all. The per-case PATCH shapes and the `recurringCostTouched`/`recurringIncomeTouched` flags are gone: two bodies remain, and they differ only by `category_id`, which a Transfer's edit must not carry.
- **Rows in the form.** `RecurringCostField`/`RecurringIncomeField` gave way to `RecurringLinksField`: repeatable rows with "Add another" and a remove button. A saved link's row is locked on its definition and its pin; a new row offers the active definitions of the kind and the inline "New recurring cost…" / "New recurring income…" entry. A change of type or Wallets that changes the kind clears the rows of a new Transaction, so a link of the wrong kind still never reaches the API.
- **A refused link is said under the rows.** The server names the rule by its code; the form says it from the catalog at the link rows, not in the banner (`LINK_RULES` in `ui/common/RuleMessages.kt`) — the one server refusal ADR-0009's banner does not carry.
- **The read side.** A ledger row names every definition it pays, and the definition filter lists a Transaction under each one.
