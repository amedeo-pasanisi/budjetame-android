# Changelog

All notable changes to the Budjetame Android app. Format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versioning is
[SemVer](https://semver.org/). Each release is a `vX.Y.Z` tag, recorded here
and on GitHub Releases. The first release is the M1 milestone (spec #13):
when it lands, `[Unreleased]` becomes `[v1.0.0]`.

<!-- Agents: every ticket whose work lands adds one bullet to [Unreleased].
     See docs/agents/changelog.md before editing. -->

## [Unreleased]

## [v1.17.0] — 2026-12-23

### Changed

- **Transactions** — "Use my location" asks for approximate location only, no longer precise location: the Android permission dialog offers one choice, the spot comes from the network fix (Wi-Fi and cell, a few hundred metres), and the app declares no precise-location permission at all, as Google Play's Minimum Scope Location policy asks of an app that does not need it. Whoever had already granted precise location keeps attaching spots as before; the fix is just less exact. The web app has asked for low accuracy all along (#104).

## [v1.16.0] — 2026-12-07

### Added

- **Transactions** — each Recurring link row of the form says the Occurrence it will pay before you save, as on the web app: the same Recurring Cost or Recurring Income picked in several rows shows its consecutive unpaid Occurrences, skipped ones stepped over, and removing a row — or a saved link, whose Occurrence is then free again — updates the rows after it. On a new Transaction, changing the type or the Transfer Wallets so that it pays the other kind of Recurring (or none) clears the rows and says under the field how many links were removed ("2 recurring links were removed: the type or the wallets changed what this transaction can pay."), until a row is picked again; nothing is asked. In English and Italian (#101, web #166).
- **Drafts** — a Draft Transaction can list several Recurring definitions, as on the web app. Tell the Assistant "Chiara paid me 200 for internet and gas" (typed, by Dictation or Quick Dictation) and you get one Draft Transaction, a Transfer from Chiara's Contact Wallet, for both Recurring Incomes. Its row above the ledger names them ("Recurring: Internet, Gas"); Edit opens the form with one link row each, to add to or remove like any other, and Approve — one tap or the form's Save — links them all, each paying its oldest unpaid Occurrence at that moment, in order, or refuses the whole and keeps the Draft Transaction. A refused one-tap Approve opens the form on the same rows and says which link could not be made, by the name of its definition; refused from the form, it is said under the rows. A Draft Transaction that arrives from a linked person lists none: the links are yours to add (#102, web #167, #168).

### Changed

- **Transactions** — one Transaction can pay several recurring Occurrences, as on the web app. The form's Recurring select is now a list of link rows, with "＋ Add another recurring cost" (or income) and a ✕ on each row: an Expense, an Income, or a Transfer between one of your Wallets and a Contact Wallet can pay several Recurring Costs or Recurring Incomes at once, or the same one several times — each row pays one more Occurrence, the oldest unpaid first. A link already saved is fixed on its Occurrence: remove it and add another to change it; a frozen definition takes no new link, and a link already on it stays. Each row also has "New recurring cost…" / "New recurring income…", which creates the definition without leaving the form and picks it in that row. A save is all or nothing, and a link that cannot be made is said under the rows, by the name of its definition — frozen, of the other kind, or no longer there. A ledger row names every Recurring definition it pays ("Recurring: Internet, Gas"), and the ledger opened from a Recurring card lists the Transaction under each one. Needs the server of web v1.16.0: its Transaction API carries a list of links and no longer the single-link fields, so v1.15.0 can neither read nor set links against it (#100).
- **Undo** — undoing the delete of a Transaction that paid several Occurrences brings it back with every Recurring link on the Occurrence it paid, in the same order, as on the web app. If one of them was paid by another Transaction in the meantime, the undo fails as a whole and its entry says which one ("The occurrence of 2026-07-15 of “Gas” was already paid by another transaction."), in English or Italian, instead of the server's English message; nothing is restored (#103, web #170).

## [v1.15.0] — 2026-12-04

### Added

- **Drafts** — what the other person of a Contact link records on their linked Contact Wallet reaches you as a mirrored draft, pinned above the ledger with the Assistant's, as on the web app. It says who recorded it ("Chicca recorded this with you") and has Approve and Edit but no Discard ("No Discard. Wrong? Talk to Chicca: only they can correct or delete it."), so the Discard the server refused is gone. Its form keeps the type, amount, date and your Contact Wallet for them locked and asks only for the Wallet of your own, its Edit hinting "Choose which of your wallets this moves, then save."; a refused one-tap Approve opens that form with the rule in words, or "Choose which of your wallets this moves, then save.". Your own Transactions on a linked Contact Wallet say "Their side: pending" or "Their side: approved", in the ledger row and in the form, and your Approved half reads "Mirror of their transaction". A mirrored draft counts toward no Balance, Budget or dashboard figure and is in no Export. Mirrored drafts arrive even when the link was made on the web (#93, web #156).
- **Drafts** — when a linked person saves a Shared Expense they paid, your Share reaches you as a mirrored draft Expense on your Contact Wallet for them, with the date, the amount and the Description, as on the web app; nothing says who else it was for or what the total was. It names who recorded it and has Approve and no Discard. One tap on Approve records it as an Uncategorized Expense, and your Contact Wallet's Balance follows; Edit opens the form with the type, amount, date and Wallet locked and only the Category (with the Recurring link and the Description) yours to set and "Choose your category for this share, then save." as its hint, and a refused Approve asks "Choose your category for this share, then save." (#94, web #157).
- **Drafts** — when the other person corrects or deletes a Transaction you share through a Contact link, it reaches you as a draft pinned above the ledger that says what it changes ("Chicca corrected this transaction: Approve gives yours what they changed, and keeps the rest.") or removes ("Chicca deleted this transaction: Approve removes yours."), with Approve only — no Edit, no Discard. Approve changes your own Transaction in place, or removes it, instead of the refusal the server gave before; until then yours is untouched. When you edit or delete a shared Transaction, through the ordinary form and delete, it reads "Your change: pending on their side", in the ledger row and in its form, until they Approve. Undo of a deleted shared Transaction now brings back the pair, or the draft pending on their side, instead of an unpaired copy (#95, web #158).
- **Wallets** — Contact links, as on the web app. A Contact Wallet's modal has a Contact link section: "Create invitation link" asks for the name you go by (they see this name, never your email) and shows the link, to copy or hand to the Android share sheet; a pending invitation can be revoked with a second tap, and "Create a new link" asks for the name again and replaces it. The link opens in the browser, where the other person accepts it on the web app. A linked Contact Wallet reads "Linked with …" on the Wallets tab and in its modal, and either side can cut the link with a second tap — both keep their Wallets and Transactions. A frozen Contact Wallet offers no invitation, only cutting a link it still carries. A refused invitation or cut says the server's rule (#92, web #155).
- **Live updates** — what another Account does now shows up in the open app without a manual refresh, as on the web app: a mirrored Draft Transaction that arrives, changes or goes, a Contact link made or cut, a side turning Approved. While you are signed in and the app is in the foreground it keeps one quiet connection to the server, which only says "something changed"; every open screen then re-reads its own data, the same way it does after one of your own writes. A dropped connection comes back on its own (retrying after 1 s, then up to every 30 s) and re-reads once; going to the background closes it, and coming back reopens it and re-reads once. There are no notifications and nothing runs in the background. Your own other devices are not signalled (#96, web #159).
- **Transactions** — a new Expense has a "Split with others" switch ("Dividi con altri"), as on the web app, for something paid for several people. Tapping the row turns it on; the form then asks for the date, the amount, the Description, the Wallet you paid with (frozen and Contact Wallets are not offered), the Category of your share, and who it was for: a "Me" box, ticked by default, and the Contact Wallets you add one by one — from up to five one-tap suggestions, the people you shared with lately first, or a search by name. Each person shows as a chip with their Share and a ✕; the equal split is shown before Save, floored to the cent with the leftover cents one each, you first. Save writes ordinary Transactions — an Expense for your Share (none when you are not included) and a Transfer to each Contact Wallet for theirs — which are edited, deleted and undone like any others, and Balances follow at once. No one added, an amount too small to give everyone a cent or no paying Wallet are shown under their fields; the Cash-negative preview and banner are the Transaction form's. The switch never shows while editing a Transaction or completing a Draft (#90, web #153).
- **Transactions** — the "Split with others" form has two more shapes, as on the web app. "Split: By amount" ("Per importo") lets you type each person's Share, and yours if it was also for you, and shows "Left to assign" as you go; you are one of the people exactly when your Share is filled in, and switching back to "Equally" keeps what you typed. Save is refused under the people unless every Share is an amount above zero and they add up to the amount ("The shares add up to €55.00, not €60.00."). "Paid by" ("Pagata da") lists you and your active Contact Wallets: with a Contact Wallet as payer the form asks only for your own Share and its Category, and Save writes one Expense of your Share on that Contact Wallet; switching "Paid by" back to you finds the rest of the form as you left it. A refused Share or payer rule is said in words. In English and Italian (#91, web #154).

### Changed

- **Wallets and Settings** — the ends of a Contact link say what will happen before you do it. A linked frozen Contact Wallet offers Delete like any other frozen Wallet without transactions, and its modal now says the delete also cuts the Contact link with that person — their own Contact wallet stays — and that an Undo brings it back unlinked. The Restore confirmation says, as on the web app, that a backup carries no Contact link, so every link of yours is cut and linking again takes a new invitation; the delete-Account confirmation says every Contact link of yours is cut while the other people keep their wallets and transactions. Pending mirrored Drafts go with the link on both sides, and the Wallets tab and the Drafts refresh at once. In English and Italian (#97, web #160).

### Fixed

- **Location** — searching a place on the Google map works again: the search screen said "Impossibile caricare i risultati di ricerca" for every query, because it asked Google's retired Places service, which the app's key no longer reaches. It now uses Places API (New), as the key allows, and a search that still fails says Google's reason under the search button.
- **Transactions and Drafts** — every ledger rule the server refuses is now said in words, in English and Italian, with the web app's wording, instead of a generic "Check the fields and try again.". The server names each refused rule by a code (a Category of the wrong type, a frozen Wallet, a draft that came from another person and cannot be discarded, a draft that is part of a shared expense, shares that do not add up to the amount, an invitation or a Contact link that cannot be made, …), and the form banner, the Drafts message and the Undo snackbar say that rule, with its amounts filled in. A rule this version of the app does not know yet shows the server's own message. Refusing to discard a draft now says why instead of "Could not discard the draft." (#89, web #152).
- **Drafts** — a Shared Expense the Assistant writes ("I paid 60 for dinner with Chicca and Marco", typed, by Dictation or Quick Dictation) now shows as one "Shared expense" card ("Spesa condivisa") in the pinned Drafts, as on the web app, instead of separate rows whose Approve and Discard the server refused. The card lists its lines — "Transfer → Chicca" (or "Person to choose"), "Expense · your share", or "Paid by Chicca" when a contact paid — asks once for the Wallet you paid with and the Category of your share, and has one Approve and one Discard for the whole: Approve writes every Transaction or none, Discard drops them all at once with no Undo. A card that cannot be saved as it stands (a person still to choose, a frozen Wallet) opens the Shared Expense form pre-filled from its lines with the reason in the banner, and its Save completes the same bundle. A bundle counts toward no Balance, Budget or dashboard figure until Approved. In English and Italian (#98, web #161).

## [v1.14.0] — 2026-12-03

### Added

- **Transactions** — the Filters panel has a Type filter and an Uncategorized entry, as on the web app. Type is All types / Expense / Income / Transfer / Opening Balance; the Category filter is now All categories / Uncategorized ("Senza categoria") / each Category, where Uncategorized shows the Expenses and Incomes that have no Category — never a Transfer or an Opening Balance. Each shows its own chip on the filtered line, with an ✕, and both "Clear all filters" and "Clear all" clear them. The two never contradict each other: a chosen Type greys out the Categories of the other type, Transfer and Opening Balance disable the Category filter, a chosen Category greys out every Type but its own, and Uncategorized leaves Expense and Income; to get out of a constrained choice, clear the other filter first. Export to Excel honours both (Opening Balances are never exported, so that Type exports no rows), and a jump from a Wallet, Category or Recurring row resets the Type along with the other filters (#73, web #136).
- **Dashboard** — the rows under the category pie open the ledger, as on the web app. Tapping a row, on the Expenses or the Incomes side, opens the Transactions tab filtered to that row's Category and to the month the pie is showing, from its first day to its last, so the listed Transactions are the ones behind the row's figure. The Uncategorized row jumps to that month's Uncategorized Expenses or Incomes, whichever side was showing. The month arrives as the ordinary From/To filter and its "from – to" chip, next to the Category chip (and the Type chip for Uncategorized), each with its own ✕. Like every jump it replaces the previous filters, Type and search and closes the Filters panel. The month is copied once: the pie's month and the ledger's dates change independently afterwards, and a jump from the Categories screen still carries no dates. Each row is one button for TalkBack; the slices are not tappable. The Uncategorized row now reads "Senza categoria" in Italian, the same word as the ledger's filter (#74, web #137).

## [v1.13.0] — 2026-12-02

### Added

- **Dashboard** — the trend card has a Savings view, as on the web app: the toggle is now Expenses | Incomes | Savings ("Risparmi"). Savings shows each month's Monthly Savings — the Monthly Spendable minus that month's Discretionary Expenses — as one bar per month over the card's From/To range: green above a zero line for a month that stayed under its Budget, red below it for a month that exceeded it, the zero line sitting where the data puts it. Pressing a bar shows the signed amount ("+€150.00", "-€100.00"). It is a Budget figure, not cash: a one-off Income never raises it and a Recurring Cost due in the month counts whether paid or not. The running month shows the figure so far and a future month the Budget it will have. The category pie keeps its two sides (web #135).

## [v1.12.0] — 2026-12-02

### Changed

- **Recurring** — both sides of the Recurring screen (Costs and Incomes) are now grouped into one section per Due Month, as on the web app: each active definition sits under a month header ("December 2026" / "Dicembre 2026") styled like the Wallets sections. A definition's Due Month is the month of its oldest unpaid, un-skipped Occurrence — past, current or future — so one that is months late appears once, under its oldest unpaid month, with its "N unpaid" badge, and one paid ahead sits under the first month still owed. Sections run oldest first; rows inside by that date, then by name. The card now shows that same date, as "due {date}" instead of "next due {date}", so header and card always agree. Frozen Recurring Incomes now sit in a collapsed "Frozen recurring incomes" block below the sections, like frozen Recurring Costs, and a frozen row reads "Every month · Frozen" (web #134).

## [v1.11.0] — 2026-11-26

### Added

- **Wallets and Recurring** — a frozen Wallet, Recurring Cost or Recurring Income that has no history can now be deleted, as on the web app: its modal shows **Delete** below Unfreeze. One tap deletes it and an Undo entry ("Wallet deleted · Old card") appears for 10 seconds; Undo brings it back, still frozen. A Wallet any Transaction has touched, or a definition with linked Transactions, is refused with the reason ("This wallet has 12 transactions") and stays frozen (#72).

### Fixed

- **Transactions** — the Place picker on the Transaction form is Google Maps again (place search, taps on points of interest, Place names): v1.10.0 was built without the Google Maps configuration and fell back to the plain OpenStreetMap picker.

## [v1.10.0] — 2026-11-19

### Added

- **Settings** — a new **Export all** section downloads a complete Backup of the Account as one multi-sheet Excel workbook (Transactions including Opening Balances, Wallets, Categories, Recurring Costs and Incomes, and skips), which you can save to the device or share. Unlike the ledger Export, it carries everything (#57).

- **Settings** — **Restore from backup**: pick a Backup workbook, confirm twice (the first step offers a fresh Export all of the current state), and all the Account's data is replaced atomically with the file's contents — a malformed file changes nothing. A Backup that came from another Account is restored and then flagged with a notice; pending Undo entries are cleared. A Restore cannot be undone (#60).

- **Settings** — a **Language** choice (English / Italiano), stored on the Account so the web app and the phone agree; on an Italian device it is set to Italian automatically once. Under Italiano, amounts read `1.000,42 €` and month labels, trend labels and dates are in Italian; Dictation and Quick Dictation listen in the chosen language. Stored amounts, Export and Backup files are unchanged (#59).

- **Language** — the app speaks Italian: with the Account's Language set to Italiano, the dashboard, transactions (including the Transaction form and Draft Transactions), wallets and Settings appear in Italian whatever the phone's language, using the same wording as the web app; switching in Settings takes effect at once. Recurring Costs and Incomes, Categories, Import, sign-in and the map picker follow it too; the sign-in screen opens in the last language used on the device, or the phone's own. The Assistant, Dictation and Quick Dictation, every form error, Undo and Restore notice, and the server's known error messages are translated too; the Record Budjetame tile and shortcut follow the phone's language (#62, #63, #71).

### Changed

- **Forms** — Save is always clickable: pressing it on an invalid form saves nothing and shows what is wrong in red under each field ("Enter an amount", "Choose a wallet.", …), and the errors refresh on the next Save. Amounts accept both `17.5` and `17,5` (and `1.000,45` or `1,000.45`). Switching an Expense on a contact wallet to Income no longer silently swaps the wallet: it stays selected and the form says incomes can't be recorded there. A Draft that the rules rejected opens with its missing fields already marked. This applies to every entity form — Transaction, Recurring Cost, Recurring Income, Category, Wallet and the Import row editor — including Categories and Wallets created inline; a new Wallet's Opening balance accepts both separators too (blank still means €0) (#49, #50, #51, #52, #53, #54, #55, #56).
- **Transactions** — deleting a Transaction is now a single tap: the "Tap again to confirm" step is gone, and an Undo entry ("Transaction deleted · …") with a 10-second countdown appears at the bottom of the screen, on every tab. Up to three stack, newest first; tapping Undo brings back the very same Transaction, with its original date and Recurring link. If the undo fails — for example because another Transaction already paid that Recurring Occurrence — the entry says why and nothing is restored (#58, #61).

### Fixed

- **Wallets** — freezing a Wallet works again: since the shared backend's latest update the Freeze button failed with "Only a frozen wallet can be deleted"; the app now uses the backend's dedicated freeze action, and Freeze behaves exactly as before (#70).

## [v1.9.0] — 2026-11-19

### Added

- **Dashboard** — the Budget card now supports a **month selector** (just like the Pie card's): tap the month field to pick any month, not just the current one. For past/future months, Spendable Today and Remaining Monthly Spendable are computed against the month's last day, so you see the final state. The frame line also breaks the Monthly Spendable into its components: "€500.00 this month (€2100.00 income − €850.00 costs) · €16.60 per day" — you can see at a glance what's coming in, what's going out, and what's left of the frame.
- **Settings** — an **Assistant Settings** block: pick the provider (Anthropic, OpenRouter, Google Gemini), enter the Assistant Key and choose a model from the provider's list or type its id; once saved the block shows only the provider, the model and the key's last characters, with Replace and Remove. The key is never shown again (#66).
- **Assistant** — an Assistant button on every tab (shown once the Account has Assistant Settings) opens the Assistant: type a sentence such as "ho speso 30 euro all'Esselunga con la carta" and it writes Draft Transactions you approve on the Transactions tab; "no, erano 35" corrects and "lascia stare" discards them. The conversation lives only while the Assistant is open (#68).
- **Assistant** — **Dictation**: the Assistant starts listening as soon as it opens, in the Account's language, with a short tone when it is really listening and another when it stops; what you say is sent as soon as you fall silent or tap the microphone again. Typing while it listens cancels it, closing drops it, and refusing the microphone simply leaves the text box (#69).
- **Quick Dictation** — dictate a money movement without opening the app: the **Record Budjetame** Quick Settings tile, the long-press shortcut on the app icon, or "Ok Google, apri Record Budjetame" opens a small card over whatever is on screen that listens at once, writes the Draft Transaction and closes by itself; it stays open to hear your answer when the Assistant asks which Wallet or Category you meant. It asks to unlock first, and when it cannot run (signed out, no Assistant Settings, offline) it says so with a way into the app (#65).
- **Transactions** — Draft Transactions written by the Assistant (on the web or on another device) now sit pinned above the ledger, each with the same columns as a Transaction row and its missing fields marked in amber. **Approve** turns a complete Draft into a Transaction in one tap; a Draft the rules reject opens the Transaction form pre-filled, with the reason in its banner, and its Save completes the approval. **Edit** opens that form directly, and **Discard** removes the Draft at once, with no Undo. Drafts count toward nothing — no Balance, Budget, dashboard figure or Export (#67).

## [v1.7.1] — 2026-09-13

### Fixed

- **Location permission no longer requested on save** — the device-location permission prompt was appearing when saving a new Transaction without a location; it now only triggers when the user taps "Use my location".
- **GPS prefill removed** — the current position no longer auto-appears under a new Transaction form; Location is added only through an explicit action.

## [v1.7.0] — 2026-09-11

### Added

- **Dashboard** — the Budget card's frame line now reads "€500.00 this month (€16.60 per day)" (Monthly Spendable, then Daily Allowance) and gains the month's bottom line below it: a muted "€333.40 left this month" (the Remaining Monthly Spendable: the Monthly Spendable minus the Discretionary Expenses dated from the 1st through today, so a future-dated Expense reduces it only once its date arrives). A negative bucket keeps its red "€12.34 over today's budget" note; when the whole frame is spent, that note gives way to the month's bottom line — a red "€100.00 over this month's budget", never two over-notes at once. The card also hides entirely when your account has no Recurring definitions at all — and a failed definitions check never hides it (#48).

## [v1.6.0] — 2026-09-05

### Changed

- **App icon** — the launcher icon is now the 💸 money-with-wings emoji over the app's indigo background, replacing the placeholder green bar chart.

## [v1.5.0] — 2026-09-04

### Added

- **Transactions** — a Transfer between one of your Wallets and a Contact Wallet can now carry the matching recurring link: money in from a Contact Wallet (say Chiara's monthly €300 arriving into Checking) can mark a Recurring Income Occurrence as received, and money out to a Contact Wallet can mark a Recurring Cost Occurrence as paid — with the same "pays the oldest unpaid Occurrence" pinning, the None option to unlink, and the "Pays the occurrence of …" helper the Expense and Income links already have; Transfers between two of your own Wallets or two Contact Wallets stay unlinkable (#47).

## [v1.4.0] — 2026-09-04

### Changed

- **Recurring definitions & Transactions** — a recurring card's whole surface now jumps to the Transactions ledger pre-filtered to that definition's linked Transactions, the edit moved to a trailing ✎ button, and the card Skip/Un-skip button is gone: skipping lives in the edit modal's new Occurrences section, where every non-Paid Occurrence has its own Skip/Un-skip — skip the top row and the next incoming one surfaces above it, so a whole month can be excused in one sitting — and skipped rows stay greyed with Un-skip, always reachable (#46).
- **Transactions** — a ledger card whose Transaction carries a Place now reads `date · wallet · 📍 place name` next to the pin; a located card without a Place keeps the bare pin, and one without a location shows neither (#46).

## [v1.3.0] — 2026-09-04

### Changed

- **Recurring definitions & Transactions** — a definition with unpaid dues now shows exactly one red "N unpaid" badge on the Recurring screens: the per-row "Overdue" mark and the "X costs overdue · N unpaid occurrences" summary pill are gone, and the badge is read from the Backlog alone. On Transactions, the filtered chips line never wraps: overflow hides behind edge fades and scrolls sideways on one line, Clear all stays pinned beside the strip, and Export to Excel left the chips line — the filter panel's footer is its one home (#45).

## [v1.2.1] — 2026-09-03

### Fixed

- **Transactions** — the header spreads like the web's: the title on the left, Import and New transaction pushed to the right; the open Filters panel is outlined like the Filters toggle instead of floating on a shadow; and the record cards on every tab are now inset a few pixels toward the center, so their shadows no longer peek around the pinned search bar and filter panel while the list scrolls under them (#44).

## [v1.2.0] — 2026-09-03

### Changed

- **Recurring definitions carry one date** — the optional Due day / Due date override is gone (ADR-0024 in the web repo): an Occurrence's due date is its own date, and the start date is the definition's only date. Left empty at creation it becomes the creation day; afterwards it can be changed, never unset — a definition can no longer silently snap back to its creation day.
- **Recurring forms speak plainly** — the interval row reads "Repeats every N months" (the unit turns singular when N is 1), the start date is explained as "The first occurrence. Leave empty to start today." when creating, and editing requires the date.

## [v1.1.0] — 2026-09-03

### Added

- **Wallets & Categories** — a row's whole surface now opens the Transactions ledger already filtered to that Wallet or Category (the web's ledger jump), with the previous filters, search, and open Filters panel reset by the tap and a frozen Wallet landing on its read-only banner; editing moved to a trailing ✎ button on the card, and frozen rows gained one-tap Unfreeze beside it — the row tap itself never edits anymore (#44).
- **Transactions** — the search bar and Filters toggle are now fixed under the header while only the records scroll; the filtered chips line, the open Filters panel, and the frozen-wallet banner stay put above the list the same way, like the Categories tab's pinned search bar (#44).
- **Visual parity** — row text across the tabs now matches the web's scale (14sp titles, 12sp gray subtitles, 14sp semibold amounts, 18sp tab headers), buttons and text fields carry the web's rounded corners, white cards everywhere swapped their gray outlines for soft shadows, the "Import" link sits tight against New transaction, and every tab shares the same gaps between its header, search bar, and lists (#44).

## [v1.0.1] — 2026-09-03

### Changed

- **Dashboard** — pressing and holding a bar of the monthly trend chart now
  floats that month's exact amount in a small chip just above the bar, and
  lifting the finger hides it again (a full-height bar's chip stays inside
  the chart); the tap-to-toggle readout line is gone (#42).
- **App shell** — the five tabs now sit in one finger-following swipeable
  pager: dragging the content moves it with the finger and a release snaps
  to the nearest tab (a fling crosses exactly one), the bottom bar's
  selection follows the pages live, and tab taps glide to their page —
  while the header and bottom bar stay fixed. Returning to a tab still
  shows its held data and scroll position instantly, and the back button
  now exits the app from any tab instead of stepping back through the
  visited tabs; signing out or deleting the account clears every tab's
  state, so the next account starts clean (#41).
- **Dashboard** — the category-pie card now owns its month selector like
  the web app: the standalone month-totals card (its ◀/▶ arrows and the
  Expenses/Incomes totals pair) is gone, and the donut card carries a
  "Month" field that opens the month picker — picking a month refetches
  that month's summary and drives the title, donut, and legend together,
  with the toggle and the picker staying usable while the month loads
  (#39).
- **Transactions** — the ledger chrome now mirrors the web app's v1.2.0
  screen: the header row keeps just the title with Import (a plain text
  link) and New transaction, Export leaves it for the two web entry
  points labelled "Export to Excel" (the filtered line and the Filters
  panel's footer, the old header Export is gone); the search field row is
  the toolbar with the Filters toggle at its right, hidden together on a
  truly empty ledger; and set panel filters show as chips under the
  toolbar, each removable with its own ✕, beside Clear all (filters and
  search together) and Export to Excel, while the panel footer gained
  Clear all filters (#35).

### Fixed

- **Auth** — a failed 'Sign in with Google' now tells the two failure legs
  apart instead of one generic line: a problem with the Google credential
  sheet (client-side, e.g. a missing Android OAuth client registration)
  keeps the standard message, while the backend rejecting the Google token
  now shows 'Google could not verify the sign-in. Please try again.' — and
  both legs log their underlying error under one 'Google sign-in failed'
  marker for diagnosis (#43).
- **Dashboard** — the trend chart now always fills its card's inner
  width: a short From/To range spreads its bars evenly across the plot
  (bar widths unchanged, the gaps grown symmetrically, the gridlines
  spanning the full width) instead of clustering at the card's left,
  while wide ranges keep their fixed geometry and horizontal scroll —
  month labels and tap targets move with the bars (#40).
- **Auth** — the login screen's mode-switch link rows ("Don't have an
  Account? Sign up", "Forgot your password? Reset it", and the
  sign-up-mode "Already have an Account? Sign in") now sit their action
  text on the same visual line as the label at any font scale, instead
  of hanging it lower inside the button's taller touch target (#38).
- **Transactions** — the Location section's "Add location" / "Change
  location" and "Use my location" buttons now keep their natural width
  in a wrapping row instead of splitting the dialog's line in half: the
  two share one line at dialog widths, and when they no longer fit at a
  large font scale whole buttons wrap onto further lines, never a label
  mid-word — a label squeezed to two lines at an extreme scale stays
  centered inside its button (#37).
- **Transactions** — the Expense/Income/Transfer type buttons in the
  transaction form (and the import row editor's picker, which shares
  them) keep their natural width and wrap as whole buttons onto further
  lines when the dialog is narrow, so a label can never break mid-word
  at large font scales (#36).
- **App header** — the header's title, email, and Sign out now clear the
  status-bar clock/camera cutout on edge-to-edge devices: the surface still
  reaches the very top of the screen, while the row's content sits inside
  the status-bar inset with its padding intact, and nothing below the
  header shifts twice (#34).
- **Theme** — every Material 3 color role now maps to the web app's
  slate/indigo/white palette, so the Material baseline's pinkish tones no
  longer appear on any surface: the selected tab is a solid indigo pill with
  white content above a slate-200 divider (the web shell's bottom nav), and
  modal, date-picker, dropdown, divider and border colors all match the web
  app's whites, slates and indigo accent.

## [v1.0.0] — 2026-09-02

First release: the full spec #13 feature set — auth, the 5-tab shell,
wallets, categories, the dashboard, the transactions ledger with forms,
recurring definitions, and import/export with the map picker — verified by
the JVM suite (298 tests), the Compose UI tests, and a signed release
build. Release builds talk to the production backend at budjetame.de.

### Added

- **Auth & shell** — email+password login, registration, Google sign-in via
  Credential Manager, and forgot-password requests; the 90-day session JWT
  persists encrypted (Keystore AES-GCM) across restarts, a rejected token
  returns to the login screen, and a startup network failure offers Retry.
  Account deletion lives behind a Settings modal with the web app's exact
  confirm copy. The 5-tab shell (Dashboard, Wallets, Transactions,
  Categories, Recurring) keeps each tab's loaded data and revalidates in the
  background after writes (ADR-0002) (#14).
- **Wallets** — fixed sections (Contacts, Checking Accounts, Credit Cards,
  Cash) sorted A→Z with signed balances; create with name, type, and an
  optional opening balance ≥ €0; rename (type immutable); freeze at exactly
  €0 behind a tap-again confirm; collapsed "Frozen wallets (N)" footer with
  one-tap unfreeze (#15).
- **Categories** — expense/income sections with live search; create, edit,
  and delete with name, emoji icon, and color; a colliding rename offers a
  merge showing the transaction count; deleting a Category leaves its
  transactions uncategorized, never deletes them (#16).
- **Dashboard part 1** — Net Worth (the sum of every wallet balance,
  contact wallets included) front and center, the reference month's
  income/expense totals with previous/next navigation, and the category pie
  with an Expenses/Incomes toggle and a neutral "Uncategorized" slice (#17).
- **Dashboard part 2** — the monthly trend chart with an Expenses/Incomes
  toggle over a user-picked From/To month range (swapping like the web app,
  never reversed), Europe/Rome month bars oldest-first with zero-filled
  empties, tap-to-read exact totals; and the Budget card — Spendable Today
  big, the daily-allowance/this-month line, and a "You're €X over" note
  when the bucket is negative (shown as €0.00 until accruals repay it,
  ADR-0012) (#18).
- **Transactions ledger** — the read path: newest-first cursor paging (50 per
  page) with infinite scroll, a collapsible filter bar (wallet, frozen ones
  included and marked "Frozen", date range, category) with the debounced
  description search composed in, "Uncategorized" on category-less Expenses,
  and rows on frozen wallets rendered read-only (#19).
- **Transaction forms** — create, edit, and delete Expenses, Incomes, and
  Transfers from the ledger: the type-specific rules (a Transfer's distinct
  From/To wallets and no category, Contact wallets selectable on an Expense
  only), the Europe/Rome-defaulted date, a live balance preview with the Cash
  negative-balance warning, and the API's post-write warning banner; delete
  sits behind a tap-again confirmation, rows on frozen wallets stay
  read-only, and the ledger refreshes through the data-version bump (#20).
- **Transaction forms, inline creation** — the Wallet and Category selects
  create a missing entity without leaving the form (ADR-0013/0014): a
  trailing "New wallet…" / "New category…" option stacks the entity's
  create form on the transaction form, confirming creates it for real —
  visible on its screen and usable immediately — and auto-selects it into
  the originating field, the draft intact and ready to submit. An Income's
  Wallet pick never creates a Contact Wallet, and a new Category is locked
  to the form's type (#21).
- **Recurring Costs** — the Recurring tab's costs side: every definition
  sorted by next due date, each row showing the amount, the interval, the
  next due date, the next unpaid occurrence date, an "N unpaid" backlog
  badge, and an Overdue mark, with a "costs overdue · unpaid occurrences"
  summary line. Create, edit, and delete in one modal: name, amount, every
  N days/weeks/months/years, an optional start date (unset = today), and
  the due-date override that follows the unit (a day-of-month for months, a
  month+day for years); names are unique case-insensitively, and deleting a
  definition leaves its linked expenses as ordinary ones (#22).
- **Expense recurring link** — the transaction form's Recurring Cost
  picker on Expenses (never Incomes or Transfers): it lists the definitions
  and names the occurrence the link would pay, linking an Expense signs the
  definition's oldest unpaid occurrence as paid, unlinking frees it, and a
  mere amount or date edit never reassigns a link's occurrence (#22).

- **Recurring Incomes + income link** — the Recurring tab's incomes side
  (a Costs | Incomes toggle above the two sides, remembering the last side
  for the session): every definition sorted by next due date, each row
  showing the amount, the interval, the next due date, the next unpaid
  occurrence date, an "N unpaid" backlog badge, and an Overdue mark, with
  an "incomes overdue · unpaid occurrences" summary line. Create, edit,
  and delete in one modal mirroring the costs side (name unique
  case-insensitively, deleting leaves linked incomes as ordinary ones).
  The transaction form's Income branch carries the Recurring Income
  picker (never Expenses or Transfers): it lists the definitions and names
  the occurrence the link would pay, linking an Income signs the
  definition's oldest unpaid occurrence as paid, unlinking frees it, and a
  mere amount or date edit never reassigns a link's occurrence (#23).
- **Skip occurrences** — every Recurring Cost and Recurring Income row
  carries a Skip/Un-skip button (ADR-0016): a press excuses the oldest
  unpaid occurrence, which never enters the backlog, never counts toward
  Monthly Spendable, and can never be linked; once the whole backlog is
  excused the button reads Un-skip, and pressing it restores the oldest
  skipped occurrence. Pressing repeatedly clears a backlog oldest-first —
  the badge ticks down and the Overdue mark clears — and the response's
  refreshed definition re-renders the row in place (#24).
- **Ledger recurring filter** — the Transactions filter bar gains a
  Recurring select listing every Recurring Cost and Recurring Income
  (grouped by kind), narrowing the ledger to the transactions linked to
  that one definition and composing with the wallet, date, and category
  filters and the search (#25).
- **Import: preview, verify, confirm** — the Transactions header's Import
  button starts a bulk import from a .csv/.xlsx file picked through the
  system file picker: the Preview classifies every row Ready, Duplicate,
  or Problem (with the backend's message) and counts them in a sticky
  bar; every Ready row is preselected, duplicates and problems never are.
  Tapping any row opens the row editor — type, amount, date, wallet(s),
  category, description, location — and saving re-validates the row
  (duplicates detectable by a changed description alone, a blank one
  matching a missing one) and flips it in place, auto-selecting it when
  it turns Ready. Import sends exactly the kept rows; the backend inserts
  them transactionally, and any invalid row rejects the batch with its
  message. Nothing is written before that confirmation, and the draft
  survives tab switches — discarded only by Cancel, picking another file,
  or a successful import, which then reports what was imported and
  refreshes the ledger (#26).
- **Import: revalidation + inline creation** — returning to a live Preview
  re-checks every problem row in one batch against the account's current
  wallets and categories, flipping the rows that now pass to Ready (and
  marking one that now duplicates); and the row editor's Wallet and
  Category selects carry the same inline "New wallet…" / "New category…"
  creation as the transaction forms — the create form stacks on the row
  editor, prefilled with the missing name from the file, an Expense or
  Income row's Wallet pick never creates a Contact wallet, a new Category
  is locked to the row's type, and confirming creates the entity for real,
  selects it into the exact originating field, and re-validates every
  problem row that was waiting on its name in one batch (#27).
- **Export** — the Transactions header's Export button (beside Import,
  hidden while an Import Draft is open) downloads the whole filtered
  ledger — the current wallet, date, category, and recurring filters with
  the search applied, not just the visible page — as the import template's
  .xlsx under the backend's dated name, and opens it in the system share
  sheet, ready to share or save through SAF-backed targets (#28).
- **Map provider seam** — the Transaction form's Location section: a
  picked or GPS-attached position shows as a chip with the Place's name
  when the row carries one, an "Open in Google Maps" link built
  client-side (place_id → name → coordinates, never stored as text), and a
  Remove that clears the coordinates and the Place together. "Use my
  location" populates the current coordinates (permission asked on the
  first save of a new transaction, never overriding an opted-out user); a
  create form prefills the GPS position when permission is already
  granted. The map picker sits behind a provider seam (ADR-0004): the free
  OpenStreetMap (osmdroid) tap-to-pick map by default, a Google Maps
  picker with place search and POI taps when a MAP_PROVIDER=google build
  carries a key — only Google picks produce a Place; a coordinates-only
  pick clears it (#29).

### Fixed

- **Auth** — sign-in and sign-up failed with "please try again" on devices
  whose Keystore forbids caller-chosen GCM IVs; the session token is now
  encrypted with a Keystore-generated IV (#14).

[v1.12.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.12.0
[v1.11.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.11.0
[v1.10.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.10.0
[v1.9.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.9.0
[v1.7.1]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.7.1
[v1.7.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.7.0
[v1.6.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.6.0
[v1.4.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.4.0
[v1.5.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.5.0
[v1.3.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.3.0
[v1.2.1]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.2.1
[v1.2.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.2.0
[v1.1.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.1.0
[v1.0.1]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.0.1
[v1.0.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.0.0
[v1.13.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.13.0
[v1.14.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.14.0
[v1.15.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.15.0
[v1.16.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.16.0
[v1.17.0]: https://github.com/amedeo-pasanisi/budjetame-android/releases/tag/v1.17.0
