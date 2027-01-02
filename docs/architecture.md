# Architecture

## System outline

```text
React SPA
  -> Portfolio API
       -> auth/session guard (optional)
       -> write-model services
       -> read-model services
       -> audit + backup services
       -> SQLite
       -> stock-analyst
       -> edo-calculator
       -> gold-api (optional)
```

## Web workspace

The React Router shell owns the page heading, keyboard skip link and section navigation. The
sidebar narrows below 1200 CSS pixels and gives way to bottom navigation below 768. Container
queries adapt lists, chart panels and forms to the remaining space. Resizing keeps the active
selection and draft in the same React state. The transaction editor guards unsaved changes on
close, route changes and browser unload.

The dashboard and Performance share the default trailing year. For example,
`/performance?period=1Y&scope=BONDS&tab=returns&unit=USD` opens bond returns in USD.
The optional parameters are `period` (YTD, 1Y, 3Y, 5Y, MAX), `scope` (ALL, EQUITIES, BONDS),
`tab` (value, returns, benchmarks, allocation) and `unit` (PLN, USD, AU). Gold is available
for value charts and allocation is available for the whole portfolio. Invalid options fall
back to supported defaults. Benchmark gaps always compare nominal PLN TWR in percentage points.
The history response includes the calendar-day result. Overview provides a separate previous-close
comparison, and returns supplies the selected period breakdown.

## Core split

Portfolio is intentionally split into:

- canonical write model:
  - accounts
  - instruments
  - transactions
  - effective-dated target allocation schedule
  - user preferences (benchmark, rebalancing, alert, and withdrawal-planning settings)
  - transaction import profiles
- analytical read models:
  - overview
  - holdings
  - daily history
  - returns
  - allocation and rebalance guidance
  - diagnostics and readiness views

Transactions remain canonical. Everything analytical must be rebuildable from canonical state plus historical market data.

Runtime-only JSON state has a separate typed repository and SQLite table. Market-data payloads and metadata, plus the
active alert-dispatch set, live there rather than in user preferences. Migration V11 moves historical runtime keys out
of `app_preferences`; read-through migration remains as a compatibility path and never overwrites a newer operational
entry. Late legacy writers are reconciled by `updatedAt`, and the observed legacy row is removed only with a
compare-and-delete so a concurrent replacement remains available for the next reconciliation.

Analytics computations use a key made from the model identity and version, canonical source revision, input range, and
normalized parameters. Concurrent callers for the same key share one supervised computation. Daily history and returns
reuse a successful snapshot for that revision through a small bounded LRU; current valuation only coalesces active work,
and allocation reuses that valuation so market prices are never retained by this layer. A cancelled caller does not
cancel shared work, and failed computations are removed before a later retry. The revision
includes writes to the entire journal so postponing a transaction invalidates memoized results
even after the transaction leaves the effective date range.

The API overview has a separate persistent preview in `read_model_cache`. A cache-preferred read
returns the last complete valuation for the same canonical ledger with its calculation timestamp;
the browser then performs a live read in the background when the preview requires refreshing.
Concurrent live overview requests share the existing supervised computation coordinator. The saved
envelope fingerprints accounts, instruments and transactions through the UTC valuation date.
When a scheduled entry takes effect, the fingerprint changes even without a write. Deletes and
restores with unchanged timestamps cannot reuse another effective ledger's valuation. Canonical inputs are
checked again before publishing. Incomplete or failed refreshes retain the compatible complete
snapshot. This preview survives restarts; it does not change the live valuation path used by holdings,
allocation or contribution planning. History, returns and alerts also have persistent complete
previews, with canonical contents, effective targets and benchmark settings in the fingerprint.
The performance scope isolates both history/returns computations and their persistent previews.
The backend replays only the selected class's instrument-linked transactions and calculates the
boundary flows, indices and returns; the SPA selects the scope without portfolio calculations.
Alert settings and locale isolate alert previews. Their body contracts stay stable while response
headers carry generation and refresh metadata. A failed background browser read keeps the displayed
result. These small, fixed sets of rows are separate from scheduled/manual analytics caches and
never accumulate one row per ledger revision. See the [cache policy](configuration.md#browser-data-cache).

## Transfer and recoverability model

Canonical state transfer is part of the product, while runtime operational state remains local to the installation.

- canonical export reads the full write model in one database snapshot and returns it as JSON
- export, preview diff, backup, and `appPreferenceCount` include user preferences only
- preview import validates the same rules as real import
- `MERGE` preserves omitted sections where that is the explicit contract
- `REPLACE` is destructive and must be guarded by confirmation plus safety backup
- neither import mode imports, clears, or counts market-data snapshots or active alert-dispatch state
- backup and restore remain JSON-first workflows; backup files are staged, forced, and atomically published
- every canonical write advances a backup revision and pending timestamps transactionally in SQLite;
  a readable, published JSON backup checkpoints the captured revision
- the post-change worker coalesces a write burst with a quiet-period debounce and a maximum-delay
  due threshold, observed by a polling loop at least every 30 seconds;
  persisted revision/checkpoint state keeps pending work visible across process restarts
- periodic, post-change and pre-`REPLACE` safety files have independent retention lanes; exact legacy
  names remain periodic, while unrelated JSON files are unmanaged and never pruned
- audit events record state-changing operations

On first start after the backup-checkpoint migration, the API compares canonical state with the
latest readable JSON backup in the configured directory. It checkpoints a match; otherwise it
preserves the state as unprotected and schedules a post-change backup. Later starts also mark state
unprotected if the file recorded by the checkpoint has disappeared, is unreadable or no longer
matches the SHA-256 stored with the checkpoint. This makes the SQLite checkpoint a durable progress
marker without pretending that a missing or replaced JSON artifact still protects data.

Three semantics matter especially:

- `targetSchedule` in schema-version 5 `MERGE`: missing section means preserve the schedule; a present section replaces it completely, including when it is empty
- legacy `targets` in schema-version 4 `MERGE`: missing section means preserve the schedule; a
  non-empty section updates the allocation effective on the import date without discarding other
  dated phases; an explicitly empty section clears the schedule for compatibility with the old
  single-target-set contract
- `importProfiles` in `MERGE`: missing section means preserve current profiles; present section merges by id, but final names must be unique

## Market-data resilience model

Market data is external and imperfect, so the runtime keeps two distinct layers:

- canonical write model in SQLite
- last-known-good market-data snapshots for quotes, history, benchmark series, and inflation

The snapshots are stored in `operational_state`, outside portable portfolio JSON. Upgrade migration preserves existing
cache payloads and metadata, while restore/import leaves the current runtime state untouched.

Those snapshots are not treated as fresh truth. They exist so the product can degrade explicitly:

- `VALUED` when live data is current
- `STALE` when fallback data is usable but old
- partial or missing coverage statuses when full valuation is impossible

Historical snapshots persist successful inclusive query ranges separately from their sparse price points. A cached
fallback is usable only when the union of those ranges fully covers the request; partial overlap is never promoted to
success. This preserves valid trading-calendar gaps while making pre-instrument history and old point-only snapshots
explicit and safe.

A successful fresh ranged refresh is authoritative inside its inclusive request window: cached observations in that
window are replaced, including removal of a point no longer returned by the provider. Observations outside the
refreshed window remain intact. A partial or stale response may add or update points but cannot delete last-known-good
ones, and it records only the coverage declared by the provider. Before a split-adjusted Stock Analyst series reaches
either a read model or this cache, Portfolio detects non-positive prices and adjacent short-window jumps of 50x or
more. It first retries a bounded window around the suspect observation and accepts that repair only when fresh,
compatible data bridge both sides of the suspect interval. If the repaired series is still implausible, Portfolio
rejects it as a retryable upstream-quality failure. Cached fallback series pass the same plausibility check, so a
snapshot written by an older release cannot reintroduce the rejected discontinuity. Rejections remain visible in
logs, audit and snapshot failure metadata.

Optional quote analytics such as a five-year gain remain visible in `System -> Market data`, but do not degrade the
global market-data headline when the current price itself is fresh. The headline is reserved for data quality that can
change a Portfolio valuation or another active read model.

This is why readiness, data-quality panels, and market-data snapshot views are part of the operational UI surface under `System` and the dashboard.

## Runtime modes

The repository supports a small set of explicit runtime modes:

- local app stack with SQLite and backups only
- local app stack with remote market-data upstreams
- local app stack with self-hosted market-data services
- full published-image stack for real self-hosted deployment

The default application config is conservative. Compose overrides opt in to market-data and deployment-specific behavior.

## Persistence rules

- SQLite is the only supported runtime database
- one API process owns one database file
- IDs are stored as `TEXT`
- exact financial values are stored as canonical decimal text
- dates and timestamps are stored as ISO-8601 text
- JSON payloads are stored as `TEXT`
- startup validates durability-related configuration

## Verification model

The quality model is layered:

- backend tests cover domain rules, routes, import/export semantics, and SQLite behavior
- web tests cover user workflows, formatting helpers, labels, and presentation helpers
- OpenAPI sync keeps the web contract aligned with the API surface
- Docker and browser smoke cover the self-hosted runtime path

The goal is not to prove every implementation detail. The goal is to make sure the trusted user workflows fail loudly, deterministically, and close to the actual product surface.
