# The dashboard pie's rows jump to the ledger, carrying the pie's month — mirror of web issue #137

The rows under the dashboard's category pie become a Ledger jump (ADR-0004), mirroring the web app (web issue #137, ticket #74): tapping a row opens the Transactions tab filtered to that row's Category and to the month the pie is showing, so the user sees at once which Transactions make up the figure. The Uncategorized row jumps to that month's Uncategorized Expenses or Incomes, whichever side of the toggle was showing. Only the rows jump — the whole row is the tap target, with no Edit button beside it — and the pie's slices stay untappable. The Android app adopts the web's decisions unchanged, as it did for the Recurring kinds (ADR-0007).

## What the jump carries now

Until this ticket a jump named one entity and nothing else, and ADR-0004 described it that way. This is the first jump that comes from outside the Wallets, Categories and Recurring screens, and the first to carry more than an entity:

- **A date range.** `LedgerJump.Category` gains an optional `LedgerDateRange`: the Categories screen sends none (all time), a pie row sends the pie's month as its first and last day. The range is one value, both days or neither, so half a range cannot be expressed. No month filter was added to the ledger: the month arrives through the ordinary From/To filter and its "from – to" chip. The pie buckets months in Europe/Rome and the ledger's from/to are inclusive Rome days, so the listed Transactions add up to the row's figure.
- **A new kind, `LedgerJump.Uncategorized`.** The Uncategorized row has no Category id to send, so it is its own kind, mapped onto the ledger's Uncategorized filter (ticket #73). It always carries a range, and it names the side that was showing as a `CategoryType`: a Category row implies its type and sends none, but here no Category is there to imply it. A Category type rather than a Transaction type because only an Expense or an Income can be Uncategorized (CONTEXT.md) — a Transfer or an Opening Balance jump of this kind cannot be built.

A jump still replaces the ledger's whole filter state. `TransactionsViewModel` maps a jump to that state in one function, used by both the seed of a first visit and `applyLedgerJump` on an alive ledger, and each filter is either what the jump names or empty. That is also the rule that keeps the older jumps right: a jump without dates clears the dates a pie jump left, and a jump without a type clears the Type. The "state already matches, do not refetch" check compares against that same mapping instead of listing the filters by hand, so a filter added later cannot be forgotten in one of the two places.

## The month is copied, not shared

The jump takes the month at the tap and keeps no link to the dashboard: afterwards the pie's month and the ledger's dates change independently. The alternative — the ledger following the pie's month — would make a filter the user cleared come back, and would tie two screens that the pager disposes independently (ADR-0003). The pie's legend only renders once the held summary is the requested month's, so the month a jump carries is always the one the row's figure belongs to.

## Consequences

- The legend row is one button to TalkBack, named "Food, €420.00 · 35%: show the transactions of December 2026" (`dashboard_pie_row_label`, both locales); its texts are folded into that name so the row is read once.
- The Uncategorized row takes its name from the ledger filter's string instead of the backend's English word, so the row and the chip it jumps to read alike ("Senza categoria" in Italian).
- `pieRowLedgerJump` is a pure function with its own JVM tests; the ledger side is covered at the ViewModel's HTTP seam, and the tap through the real shell in `TabPagerTest`.
- The glossary's "Ledger jump" entry widens to the dashboard variety in both CONTEXT.md copies (ADR-0001 keeps them in sync).
