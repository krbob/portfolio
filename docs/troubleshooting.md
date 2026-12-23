# Troubleshooting

Start with `System -> Diagnostics`, then `System -> Market data`, then the Dashboard data-quality
panel. These views distinguish upstream availability, snapshot freshness, coverage gaps and
portfolio calculation state.

## The mobile app still shows old data after returning

Scroll to the top and pull down on the page title until **Release to refresh** appears.
This checks the current screen against the API, including transactions entered on another
device. If offline, reconnect and try again. On the dashboard, open **Data freshness** to
check the calculation times and retry failed reads. A current calculation can still use
older market quotes.

If a new version is available, save any edits and choose **Reload** to load the updated
interface. Pulling down alone keeps the current page open.

## Dashboard shows a saved valuation while loading

This is expected during background refresh. The displayed calculation time belongs to the saved
overview, not to the current request. The first successful overview creates that snapshot in SQLite;
an empty cache or a change to the effective ledger still requires a live calculation before values can be shown.
Once saved, the preview also works in a new tab and after restarting the API.

If the refresh fails, the dashboard retains the last complete valuation with a failure notice and
a retry action. Check `System -> Market data` for the affected datasets. A status-bar failure count
can initially describe a previous request; diagnostics refresh once active valuation and analytics
reads finish. Saved overview values must not be interpreted as newly received exchange quotes.

## A transaction appears in the journal but the balance has not changed

Check the trade date. **Scheduled** entries take effect at 00:00 UTC on that date, even if the
settlement date is later. To postpone an entry, edit its trade date. For a tax paid separately
from a sale, use the [separate payment workflow](financial-methodology.md#source-of-truth).

## Portfolio value dropped unexpectedly

Do not assume a large change is a market move until coverage is checked.

1. Confirm the canonical transaction and holding counts.
2. Check whether the main holding quantities are still present.
3. Inspect missing transaction FX, unvalued holdings and instrument-history gaps.
4. Compare the current read-model revision with the latest successful snapshot.
5. Check Stock Analyst readiness and the required `/v1/quote/{stock}` and
   `/v1/history/{stock}` paths.
6. Compare the final historical close with the live quote. A roughly 50x/100x discontinuity in a
   split-adjusted series is rejected by current versions; inspect older snapshot metadata and rebuild
   the read models once the provider returns a corrected range.

A missing FX conversion must preserve native quantities, but can make PLN cost/value fields partial.
The UI should say `PARTIALLY_VALUED`; it must not present the remaining valued subset as a complete
portfolio.

An omitted observation in a successful refreshed range is treated as an upstream correction and is
removed from the market-data cache when the provider marks the response fresh. Partial or stale
responses cannot delete last-known-good points. If an older deployment keeps resurrecting that
observation, upgrade before rebuilding; repeatedly refreshing the old union-only cache cannot remove
it. Current releases also refuse a cached fallback that contains the same implausible discontinuity.

## Header says stale while quotes look current

The header is scoped to live valuation datasets. Historical series ending at an explicitly
requested past date are assessed against that date and remain in diagnostics. If the header is
stale:

- inspect the dataset named in the status details;
- compare `marketTimestamp`/`marketDate` with `retrievedAt`;
- verify whether the app is serving a last-known-good fallback;
- check the refresh and market-data recheck scheduler status.

Repeated stale status without an explained market closure or upstream incident requires action.

The global status bar loads diagnostics initially, then reloads them once after all concurrent
valuation and analytics requests settle, including failures. A slow history or returns request may
finish after the overview; the final diagnostics wait for that request and appear in the same tab
without another browser reload. An older diagnostics request is cancelled before the final read.

The headline combines the latest Portfolio refresh result with saved Stock Analyst provenance.
A failed refresh with a previous successful response is stale fallback even when that saved
response says its price was fresh. A first fetch failure without saved data is an error. Limited
optional quote analytics alone do not degrade a fresh current price. The bar also follows any
overview already loaded by the page: it cannot show fresh while that valuation remains stale or
partially valued. Following the overview does not start additional valuation requests.

Valuation coverage counts holdings with a usable value, including fallback values. Full coverage
can therefore coexist with valuation issues; those issues are not necessarily missing valuations.

The delayed-market-data push alert is triggered by a `STALE` portfolio valuation, not by a missing
valuation count. It can correctly report 9 of 9 valued positions when at least one uses stale data.
Its message explicitly distinguishes available valuations from data freshness. Open the alert's
Market data destination and inspect the affected holdings to identify the stale dataset; the push
message alone does not identify which provider or position was delayed.

The stale alert's successful-check timestamp uses `lastSuccessfulCheckAt`, not the time of a failed
attempt. It describes the latest success across stored datasets, not the age of every fallback.

After restarting an upstream, check the running image revision as well as container health. A
restart retains the existing image; deploying a published fix requires fetching that image and
recreating the container. Cold upstream caches can expose request timeouts that warm caches hide.

Sidebar runtime health also
includes database, backups, authentication, EDO and the optional Gold API. Fresh Stock Analyst data
can coexist with a Gold API rate-limit warning. Sidebar notices currently count both `WARN` and
informational `INFO` checks, including optional password authentication being disabled.

If Gold API returns `429`, inspect its readiness details for the last probe and earliest next check.
Detailed readiness reuses that result for 15 minutes or a longer provider `Retry-After`, so repeated
browser reloads do not spend more quota on the same diagnostic probe. Normal gold valuation reads
have their own snapshot policy and still consume provider quota when a live fetch is needed.

## CPI for the previous month is not published yet

For Polish CPI, a completed calendar month does not mean its CPI has been published. Portfolio asks EDO Calculator
for the latest available inflation window, then requests monthly points only through that boundary.
It uses the actual publication coverage instead of assuming a fixed release day. For example,
early September can legitimately show CPI through July; real returns use that same supported window.
This is not a refresh failure. A portfolio with no published CPI month yet has no real return to show.

Publication coverage is checked at most hourly during analytics reads, with concurrent requests
sharing the result. Transport/provider failures remain failures: cached CPI is served as stale,
and automatic attempts from reads wait five minutes before trying again. Coverage more than one
completed month behind the current month remains an actionable coverage problem.

US CPI comes directly from BLS and is checked at most daily during analytics reads. Its coverage
can differ from Polish CPI. Inspect the `CPI_INDEX` snapshot for the last successful check and failure
reason; repeated refreshes do not bypass the daily cache or six-hour failure cooldown. Allow outbound
access to the configured BLS API. A missing CPI month at the start boundary makes that real USD
period unavailable; a missing interior month does not prevent a ratio between known endpoint indices.
Nominal USD returns remain available when US CPI is unavailable. The UI shows the actual covered
months and marks stale US CPI after a provider failure.

## USD, gold or TWR is unavailable

These views need more than a current PLN quote:

- USD requires historical USD/PLN coverage;
- gold requires the gold reference range;
- TWR requires a usable start valuation and an uninterrupted chain after external-flow adjustment;
- real return also requires the supported complete inflation window.

Open `System -> Market data` and locate the missing range. Refreshing the browser cannot repair an
upstream coverage gap; run or wait for a read-model refresh/recheck after the provider recovers.

## `Failed to fetch` during startup

This normally means the web shell was reachable before Portfolio API, DNS or the reverse proxy was
ready. The bootstrap calls use bounded retry, after which the UI offers a manual retry.

Check in order:

```bash
curl -fsS http://127.0.0.1:18082/v1/health
curl -fsS http://127.0.0.1:18082/v1/readiness
curl -fsS http://127.0.0.1:4174/api/v1/meta
```

For a remote deployment, use the corresponding protected public URLs. A rolling update must not
start Portfolio until both providers and the Stock Analyst versioned route gate pass.

If Docker reports a missing healthcheck executable for `portfolio-api`, inspect both the deployed image and any
Compose `healthcheck` override. Current images own `/app/bin/healthcheck` and verify `/usr/bin/curl` during the build.
Remove obsolete API overrides and recreate the container from a verified image so it inherits the packaged probe.

Older images started a separate JVM every ten seconds for the healthcheck. That startup work can account for
several percent of one CPU core even while the API is idle. Current images use a lightweight HTTP probe. Check
`docker inspect --format '{{json .Config.Healthcheck}}' portfolio-api` to identify the active command; the main
application process and healthcheck processes are both included in container CPU metrics.

## Successful Portfolio responses are slow

Check `durationMs` even for HTTP 200. Compare the API latency histogram and counters for responses
over 5/20 seconds with upstream queue and request histograms. Stock Analyst permits two simultaneous
client operations; queue waiting happens before the transport timeout. A total response over
20 seconds is therefore not proof of an HTTP timeout. Upstream request duration includes retries.

History, returns and alerts show the last compatible result while a browser refresh runs. The
displayed generation time belongs to that result, not to the request. A cold cache or a canonical
edit requires an initial computation. Failed refreshes show a retry action and preserve compatible
data. Alert GET requests never dispatch notifications.

## Portfolio API logs are empty or too noisy

Use the same Compose file set as the running deployment, then inspect recent output:

```bash
docker compose logs --tail=100 portfolio-api
curl -fsS http://127.0.0.1:18082/v1/meta >/dev/null
docker compose logs --since=1m portfolio-api
```

The metadata request should produce an `event=http_request` line with `method`, `path`, `status`,
`durationMs` and a correlated `requestId`. The request body and query string must not appear. Routine
`/v1/health` and `/metrics` probes are intentionally absent, so an otherwise idle healthy API can be
quiet after its startup messages.

If the metadata request still produces no line, verify that the inspected container belongs to the
active Compose project and that its configured log driver supports `docker compose logs`. Recreate
the API from the reviewed image after checking the rendered configuration; do not add a log file
inside the container. Supplied Compose stacks use bounded `local`-driver rotation (five 10 MiB files
per container), so persistent high volume should be investigated at its originating logger rather
than handled by increasing retention.

## Unexpected interface language

Without a current navigation hint, Portfolio resolves language from `navigator.languages` and
`navigator.language`. `uiLocale` received from Stock Analyst is a one-navigation hint, not a durable
preference. Theme remains persistent.

If an old browser profile behaves differently, verify its preferred-language order and perform one
normal reload. Current versions remove the legacy `portfolio:ui-locale` storage entry rather than
letting it override the browser indefinitely.

## Import or restore is blocked

- Always run preview first and read blocking issues as well as warnings.
- `REPLACE` requires the literal confirmation and an automatically created safety backup.
- In schema-version 5 `MERGE`, omitted `targetSchedule` and `importProfiles` are preserved; a present
  schedule section replaces the complete effective-dated strategy. Legacy schema-version 4
  `targets` remain supported: a non-empty section updates the allocation effective on the import
  date, while an explicitly empty section clears the schedule.
- A long-only replay violation identifies a transaction sequence that would create a negative
  quantity; fix the source data instead of bypassing it.

Operational market-data and alert-dispatch snapshots are deliberately not rolled backward by state
import or restore.

## Read-model refresh keeps failing

1. Confirm both upstream readiness endpoints.
2. Check for `429`, retryable `503`, timeout and circuit-open metadata.
3. Compare upstream attempt errors with final dataset failures and fallback counters. Portfolio
   retains its two request slots during bounded 503 backoff; other consumers can still exhaust
   the shared Stock Analyst loader budget.
4. Inspect whether a compatible last-known-good snapshot remains available.
5. After the upstream recovers, trigger one refresh and verify that data quality returns to healthy.

Do not repeatedly restart all services: it removes useful in-memory protection and can amplify a
rate-limited upstream.

## Backup or SQLite startup failure

- verify that both mounted directories are writable by UID/GID `10001:10001`;
- use `scripts/fix-volume-ownership.sh` only for the documented legacy-volume migration;
- keep one API process per database file;
- do not copy a live SQLite database file as the primary backup workflow—use canonical JSON backup
  or an SQLite-aware snapshot.

If `Data -> Backups` or `GET /v1/portfolio/backups` reports unprotected changes:

1. Compare `pendingSince` and `nextPostChangeBackupAt` with the current time. The default policy
   intentionally waits for 120 quiet seconds and marks a continuing burst due after 600 seconds.
   The worker checks at least every 30 seconds, so allow one polling interval plus file-write time
   after the reported due timestamp before treating the delay itself as a failure.
2. Confirm both `schedulerEnabled` and `postChangeEnabled`; disabling either leaves automatic
   post-change protection off, although an on-demand backup is still available.
3. Check `lastFailureAt`/`lastFailureMessage`, API logs and `BACKUP_CREATE_FAILED` audit events, then
   verify free space and write permissions on the backup volume.
4. Do not rely on restarting the API to clear the warning. The canonical revision, checkpoint and
   pending timestamps are durable SQLite state and the worker resumes/reconciles them after restart.
5. If the checkpointed JSON was moved, deleted, became unreadable or no longer matches its stored
   SHA-256, restore the exact file or create a new on-demand backup; Portfolio deliberately marks
   that revision unprotected.

Old `portfolio-backup-<timestamp>.json` files remain in the periodic retention lane. JSON with any
other unrecognized name is shown as unmanaged and is never deleted automatically.

Never run `docker compose down --volumes` while investigating unless permanent deletion of the
database and server-backup volumes is intentional and a separate recovery copy has been verified.
