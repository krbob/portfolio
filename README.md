# Portfolio

Portfolio is a self-hosted portfolio tracker for a single long-term investor. Transactions are the
canonical source of truth; holdings, allocation, performance and diagnostics are rebuildable read
models backed by SQLite.

<a href="docs/screenshots/dashboard.png"><img src="docs/screenshots/dashboard.png" width="720" alt="Portfolio dashboard with synthetic demo data"></a>

## What it covers

- accounts, instruments, transactions, effective-dated allocation schedules and reusable CSV import profiles
- scheduled transactions that appear in the journal immediately and affect the portfolio on their trade date (UTC)
- allocation drift, contribution simulations comparing current, target and projected weights, and effective-dated allocation policy
- read-only withdrawal previews with explicit account priority and user-supplied tax buffers
- daily history and performance in PLN, USD and gold
- MWRR and TWR for the whole portfolio, equities or bonds in PLN and USD, including YTD from the previous year-end close
- inflation-adjusted returns through each currency’s latest published CPI month, with shorter 1Y coverage flagged, and effective-dated benchmark comparisons
- ETF, stock, FX and benchmark data through Stock Analyst
- Polish EDO bond valuation and automatic emission-term selection through EDO Calculator
- explicit fresh, stale, partial and unavailable market-data states
- JSON export/import, scheduled and post-change backups, restore preview and an audit trail
- optional single-user password authentication and an installable PWA

The calculation rules and data-quality boundaries are documented in
[Financial methodology](docs/financial-methodology.md).
The dashboard shows the last complete saved valuation with its calculation time while refreshing
market data in the background. Returning to the app refreshes expired data on the current screen.
On mobile, pull down at the top of the screen to check again immediately. When a new web version
is available, save any edits before choosing **Reload**. Browser and API data reuse are described in the
[cache policy](docs/configuration.md#browser-data-cache).

## Using the workspace

The dashboard opens on the last 12 months. The return since yesterday compares the last two daily
chart points excluding external flows, independently of the selected period. Expand it for the
previous-close comparison, or select the freshness indicator for timestamps, coverage and retry actions. Missing
prices, book valuations and incomplete comparisons have explicit labels.

- Inspect the value chart with a pointer, touch or the arrow keys. **Show chart data** includes
  every observation, split into pages. Open [Performance](docs/screenshots/performance.png) to
  keep the selected period and compare [returns](docs/screenshots/performance-returns.png).
- Select a [holding](docs/screenshots/portfolio-holdings.png) or a [journal entry](docs/screenshots/transactions.png)
  for details. Use the sidebar or the **+** button on a phone to record a transaction.
  **More** on phones contains Strategy, Data, System and session controls.
- Start a contribution or withdrawal simulation in **Strategy**. Neither planner records a trade.
  Enter non-negative contribution amounts with up to two decimal places. A comma or dot is
  accepted. Leave a bucket empty to allocate zero to it.
- Use **Data** to preview a transaction import, transfer the portfolio as JSON or inspect a
  specific backup before restoring it. See the [runbook](docs/runbook.md) for recovery steps.

## Repository layout

```text
portfolio/
├── apps/api/                  Kotlin/Ktor API and portfolio-domain module
├── apps/web/                  React/TypeScript SPA
├── deployment/compatibility/ Reviewed cross-repository release manifests
├── docs/                      Architecture, operations and product contracts
├── scripts/                   Validation, smoke and rollout tooling
└── docker-compose*.yml        Local, integration and published-image stacks
```

## Quick start

### Complete disposable ecosystem

The [full-stack Compose example](docker-compose.full-stack.example.yml) starts Portfolio, Stock Analyst and EDO
Calculator as six connected services:

```bash
docker compose -f docker-compose.full-stack.example.yml \
  up --detach --pull always --wait
sh scripts/seed-demo-portfolio-docker.sh
```

Open Portfolio at <http://127.0.0.1:4174> or Stock Analyst at <http://127.0.0.1:18083>. The seed contains only
synthetic demo data and performs a destructive `REPLACE` import, so use it only with this disposable stack.

The example intentionally uses moving image tags for evaluation, not production. Remove its containers and named
volumes when finished:

```bash
docker compose -f docker-compose.full-stack.example.yml down --volumes
```

### Local application

For Apple silicon, the [Apple container quick start](docs/runbook.md#apple-container-on-macos) builds and runs the API and web UI locally.

```bash
docker compose --profile app up -d --build
curl -fsS http://127.0.0.1:18082/v1/health
curl -fsS http://127.0.0.1:4174/healthz
```

The UI is available at `http://127.0.0.1:4174` and the API at
`http://127.0.0.1:18082`. Live market data, OpenAPI UI and authentication are disabled in this
mode. SQLite data and JSON backups use separate named volumes. Compose bounds container logs with
five rotated 10 MiB files; Portfolio API emits UTC console logs while omitting request bodies, query
strings and routine health/metrics probes. Prometheus metrics include upstream attempts, bounded
capacity retries, queue and request latency histograms, slow successful responses, dataset failures,
cached fallback use and read-model refresh outcomes; see
[configuration](docs/configuration.md#prometheus-metrics).
History, returns and alerts display saved compatible results with their generation time while the
browser refreshes them in the background. See [cache policy](docs/configuration.md#browser-data-cache).
Portfolio Web omits successful (2xx) `/healthz` and `/api/metrics` requests from its
Nginx access log; other statuses and application requests remain visible.

With the Compose defaults, canonical changes are coalesced into a JSON backup after two quiet
minutes, with a ten-minute due threshold from the first still-unprotected change. The worker checks
due work at least every 30 seconds, so under normal operation publication may follow that threshold
by one polling interval plus file-write time. The protection checkpoint and its timing are stored
in SQLite, so an API restart does not forget pending work.
Current protection state, the next due threshold and each file's trigger/retention class are shown
under `Data -> Backups` and returned by `GET /v1/portfolio/backups`.

The API image runs as UID/GID `10001:10001`. Deployments created with an older root-running image
may need a one-time ownership repair before the updated API starts:

```bash
sh scripts/fix-volume-ownership.sh
```

The API image includes a lightweight HTTP healthcheck with a build-verified curl dependency. It checks the local
`/v1/health` every ten seconds without launching another JVM; Compose should inherit the image's command.

### Remote market-data services

Set the public or private upstream base URLs; do not append an operation path:

```dotenv
PORTFOLIO_STOCK_ANALYST_API_URL=https://stock.example/api
PORTFOLIO_STOCK_ANALYST_UI_URL=https://stock.example
PORTFOLIO_EDO_CALCULATOR_API_URL=https://edo.example
```

```bash
docker compose \
  -f docker-compose.yml \
  -f docker-compose.market-data.remote.yml \
  --profile app up -d --build
```

### Published-image deployment

Production images must be supplied as six immutable OCI digests from one released compatibility
manifest. Select that file, export the six values recorded in it and use the staged rollout script:

```bash
export PORTFOLIO_COMPATIBILITY_MANIFEST=deployment/compatibility/<version>.json
python3 scripts/validate-compatibility-manifest.py --require-released
scripts/rollout-full-stack.sh
```

Do not replace this command with a single `docker compose up -d` during an update. Provider
readiness and the Stock Analyst `/v1` contract gate must pass before Portfolio API is replaced.
The rollout script repeats the released-manifest check before its first Compose command and requires
all six exported digest variables to match the selected manifest exactly.
The repository manifest `1.0.0` is a reviewed candidate with unpublished digest placeholders, not
a released set of images.

The supplied script targets the repository's single full-stack Compose project. Installations split
across independent Compose projects must apply the same stages manually; see the
[operations runbook](docs/runbook.md).

## Runtime model

- SQLite is the only supported database.
- One API process owns one database file.
- Exact financial values are persisted as canonical decimal text.
- Transactions remain canonical; analytical snapshots can be discarded and rebuilt.
- Market-data and alert-dispatch snapshots are operational state, not portable portfolio state.
- Degraded data is surfaced explicitly and must not silently replace a last-known-good analytical
  snapshot.

See [Architecture](docs/architecture.md), [Domain model](docs/domain-model.md) and
[Configuration](docs/configuration.md) for the detailed boundaries.

## State transfer and recovery

Portfolio supports `MERGE` and destructive `REPLACE` imports:

- `MERGE` upserts canonical entities and preserves omitted `targetSchedule`, legacy `targets` and `importProfiles`;
- a present `targetSchedule` replaces the complete effective-dated strategy; a non-empty legacy
  `targets` section updates the allocation effective on the import date, while an explicitly empty
  legacy section clears the schedule for schema-version 4 compatibility;
- `REPLACE` requires explicit confirmation and creates a safety backup first;
- canonical writes advance a durable SQLite backup revision; the post-change worker checkpoints it
  only after a readable JSON file has been atomically published;
- periodic, post-change and pre-`REPLACE` safety backups have separate retention policies;
- backups created with the legacy file name remain compatible, while unrelated JSON files in the
  backup directory are never removed by managed retention;
- preview and real import use the same business validation path;
- market-data snapshots and active alert-dispatch state are excluded from portable JSON and survive
  both modes.

Operational procedures and recovery checks live in the [runbook](docs/runbook.md). Treat `REPLACE`,
restore and volume deletion as maintenance operations.

## Local verification

```bash
python3 scripts/validate-supply-chain.py
python3 scripts/validate-compatibility-manifest.py
python3 scripts/test-compatibility-release-gate.py
python3 scripts/validate-documentation.py

cd apps/api
./gradlew test detekt checkUpstreamContracts

cd ../web
npm run lint
npm test
npm run build
```

Required CI runs deterministic source, API, web, generated OpenAPI and supply-chain checks, including
no-push builds of both production images. Full-stack Docker smoke tests, SBOM generation and vulnerability
scans remain available as explicit maintenance commands, but do not block dependency updates.

### Responsive and offline tests

After `npm run build` in `apps/web`, run `npm run test:e2e:responsive`. Playwright starts and
stops Vite preview on `127.0.0.1:24674` with local API fixtures. The offline test uses the
production service worker and disconnects the browser before opening a deep link.

Local runs use Chrome and Playwright WebKit. Install WebKit once with
`npx playwright install webkit`. CI installs and runs Playwright Chromium and WebKit.
To use an installed Playwright Chromium locally, set `PORTFOLIO_E2E_BUNDLED=1`.
Append `-- --project=chromium` or `-- --project=webkit` to run a single engine.

## Screenshot maintenance

The responsive suite checks synthetic data at ten viewport sizes. On Linux the Chromium
project also compares the five main views at 390, 834 and 1440 pixels against the committed
Polish screenshots. CI saves the image differences for five days after a failed comparison.
For intentional changes, review the differences and regenerate the baselines on the same
Ubuntu image as CI with the Playwright browser installed from the lockfile.

```bash
cd apps/web
npm run build
PORTFOLIO_E2E_BUNDLED=1 npm run test:e2e:responsive -- --project=chromium --grep 'responsive portfolio' --update-snapshots
```

Generate the English documentation screenshots separately from `apps/web` after building.

```bash
PORTFOLIO_DOC_SCREENSHOTS=1 npm run test:e2e:responsive -- --project=chromium --grep 'responsive portfolio'
```

The separate integration screenshot suite temporarily replaces all canonical portfolio data. Run it only against a
disposable loopback instance created for documentation; never point it at a personal or production
database. The test refuses non-loopback targets and requires an explicit destructive opt-in:

```bash
cd apps/web
PORTFOLIO_SCREENSHOTS_ALLOW_STATE_REPLACE=true \
PORTFOLIO_E2E_BASE_URL=http://127.0.0.1:4174 \
npx playwright test e2e/screenshots.spec.ts
```

The suite exports the initial state and restores it from teardown, but a disposable database is
still required because no test can recover data after process termination or host failure.

## Documentation

- [Architecture](docs/architecture.md) — system shape and runtime boundaries
- [Domain model](docs/domain-model.md) — canonical entities and invariants
- [Financial methodology](docs/financial-methodology.md) — valuation, FX and return calculations
- [Configuration](docs/configuration.md) — environment variables and defaults
- [Operations runbook](docs/runbook.md) — rollout, backup, restore and verification
- [Troubleshooting](docs/troubleshooting.md) — stale/partial data and startup failures
- [Deployment compatibility](docs/deployment-compatibility.md) — digest hand-off and rollout gates
- [Supply-chain controls](docs/supply-chain.md) — pinned inputs, SBOMs and attestations
- [Roadmap](docs/roadmap.md) — short active priorities
