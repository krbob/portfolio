# Domain Model

## Canonical entities

### Account

Represents where assets are held.

- examples: brokerage account, bond register, cash account
- has institution, type, base currency, and active flag
- remains stable even as holdings change over time
- editing the name or institution preserves its ID, account type, currency and linked transactions
- the account catalog remains editable when valuations are unavailable

### Instrument

Represents something the portfolio can value or transact against.

- ETFs and stocks map to market-data symbols
- EDO stays modeled as a dedicated instrument type
- cash stays explicit rather than becoming an implicit spreadsheet column
- benchmark and gold reference series are configured separately from transactable instruments

Legacy exports and databases may still contain `BENCHMARK_GOLD` or `MANUAL` instrument values. They
remain readable and portable, but new instruments cannot select those unsupported configurations.

New EDO instruments can select an emission from EDO Calculator's verified catalog. The form fills
the series name, issue month, first-year rate and later-year margin; rates are stored as exact integer
basis points in the existing typed `edoTerms`. The selected terms become canonical instrument data
and travel with JSON exports and backups. Catalog refreshes never rewrite saved instruments.
Editing an existing EDO starts with its saved terms; replacing them from the catalog is explicit.
Manual entry remains available for emissions missing from the catalog or during provider outages.
The transaction's purchase date remains separate from the emission month.

### Transaction

Represents a canonical portfolio event.

- deposit
- withdrawal
- buy
- sell
- redeem
- fee
- tax
- interest
- correction

Transactions are the source of truth for holdings, contributions, daily history, and return calculations.

A transaction with a future `tradeDate` appears as **Scheduled** in the journal. It remains editable
and is included in JSON exports, backups and restores. The status follows the UTC calendar date.
Reaching the trade date requires no extra write, approval or background job. The tracker never
executes trades or transfers money.

The canonical journal is long-only. Replaying transactions in `tradeDate`, `createdAt`, then `id` order must never
produce a negative instrument quantity for any account and instrument pair. This invariant is checked against the
resulting journal for individual writes, batch imports, and state imports, including backdated edits and deletion of
earlier purchases. This check covers scheduled entries too, so removing a purchase that funds a
future sale can fail validation.

For a scheduled, backdated or edited EDO redemption, the editor asks the API for available
lots in FIFO order. An edit keeps its original creation time and ID on the draft trade date.
The preview includes scheduled purchases and redemptions up to the position immediately before
that entry, including earlier entries on the same day. It returns quantities only, without
forecasting market prices. Saving still validates the complete journal, including later entries.

### Portfolio target schedule

Represents the desired strategic allocation as explicit effective-dated phases.

- supported asset classes are currently `EQUITIES`, `BONDS`, and `CASH`
- every phase has a unique `effectiveFrom` date and one allocation whose weights sum to 100%
- the target for a calculation date is the latest phase whose effective date is not later than that date
- dates, intervals and direction of changes are user-defined; the 80/20 to 60/40 generator is only an editable shortcut
- future phases do not change historical allocation calculations or the policy benchmark
- schedule replacement and changes to historical phases are auditable

### App preference

Represents small persisted configuration payloads such as:

- benchmark settings, including an effective-dated global-equity symbol schedule
- rebalancing settings
- alert settings
- ordered withdrawal-planning account rules, classification labels, and manual tax buffers

These are user-owned configuration, participate in export/import, and are counted as app preferences in transfer and
backup responses.

The global-equity benchmark schedule always starts with one undated base phase. Later phases have
strictly increasing effective dates and explicit market-data symbols. It changes the investable
proxy used from that date onward without changing the identity of the built-in benchmark or
rewriting earlier comparison history.

### Transaction import profile

Represents reusable CSV parsing rules.

- delimiter
- date format
- decimal separator
- header mapping
- defaults

Profiles are canonical configuration and participate in export/import. Final names must remain unique.

## Derived models

The product derives several read models from canonical state:

- portfolio overview
- holdings view
- allocation drift
- daily history
- returns and benchmark comparison
- non-mutating withdrawal preview
- readiness and data-quality summaries

These views are rebuildable and must not become hidden source of truth.

## Operational models

Separately from canonical entities, the product persists operational state for resilience and trust:

- audit events
- read-model cache snapshots
- market-data snapshots
- active alert-dispatch state
- backup records
- durable backup change/checkpoint state

Market-data snapshots and active alert state use the typed operational-state repository, not app preferences. They are
preserved across `MERGE`, `REPLACE`, and restore, but are deliberately absent from portable JSON, preview diffs, and
backup entity counts. These models support observability and recovery, not portfolio accounting itself.

Backup change state records the current canonical revision, the revision, file and SHA-256 last
protected, the first/most recent unprotected-change timestamps, and whether startup reconciliation
is needed.
Canonical-table writes update this state in their SQLite transaction. Read-model refreshes,
market-data snapshots, audit events and backup bookkeeping do not create another canonical change.

A backup record exposes its creation trigger and one retention class: `PERIODIC`, `POST_CHANGE`,
`SAFETY` or `UNMANAGED`. Manual and scheduled backups, plus exact legacy backup names, are periodic;
pre-`REPLACE` import/restore backups are safety files. Unmanaged JSON may be inspected and downloaded
but never participates in automatic deletion. The API and `Data -> Backups` also expose whether the
current revision is protected and, when pending, its first-change and next-backup timestamps.

## Invariants

- transactions remain canonical
- instrument quantities never become negative during canonical transaction replay
- analytical snapshots must stay rebuildable
- ambiguous import lookup must fail explicitly
- every non-empty target phase must form one valid allocation and phase dates must be unique
- import preview and real import must enforce the same business rules
- JSON export/import must remain portable across environments

## Persistence shape

- UUIDs for canonical entity ids
- explicit enum-like vocabularies for controlled fields
- exact decimals preserved as canonical text
- dates and timestamps preserved as ISO-8601 text
- EDO-specific terms modeled structurally instead of generic JSON blobs
