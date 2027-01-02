# Financial methodology

This document defines how Portfolio interprets canonical transactions and market data. It is a
product contract, not investment or tax advice.

## Source of truth

Transactions are canonical. Holdings, cash, contributions, performance and allocation are derived
by replaying them in `tradeDate`, `createdAt`, then `id` order. The journal is long-only: a create,
edit, delete, batch import or state import must never make an instrument quantity negative at any
point in that replay.

For valuation and performance, replay includes trade dates through the calculation date, up to
today in UTC. Scheduled entries contribute no cash, holdings, FX lookups or returns before then.
If all trades in a scope are scheduled, its history and return periods are empty. The optional
`settlementDate` records when the trade settles and has no effect on this cutoff.

On a sale, cash increases by gross proceeds less fees and tax withheld, all in the transaction
currency. For tax paid later, record a separate **Tax** transaction on the payment date. Enter
the payment as a positive gross amount and leave the additional tax field at zero. If the payment
comes from outside the portfolio and should count as a portfolio expense, record a matching
**Deposit** on the same account, date and currency. The two entries leave cash unchanged and
increase net contributions by the amount of the payment. The expense reduces the investment
result in the payment period.

For the whole portfolio, only `DEPOSIT` and `WITHDRAWAL` are external cash flows for return calculations. Buys,
sells, fees, taxes, interest and redemptions change assets or cash inside the portfolio and are not
new investor capital.

## Current valuation

- Stock and ETF quantities are valued with Stock Analyst quotes.
- EDO holdings are valued per purchase lot by EDO Calculator and then aggregated.
- Cash remains in its native currency and is converted to PLN when a suitable FX rate exists.
- The dashboard return since yesterday uses the last two consecutive UTC days in the whole-portfolio
  history. It subtracts the change in cumulative net contributions from the change in value.
  The percentage uses the earlier value when positive. On non-trading days the last available
  exchange price carries forward under the usual freshness policy. Active EDO lots require a value
  on each day. Missing price coverage, stale history, unresolved FX, unsupported corrections and
  insufficient history each withhold the result. A saved result is labelled with its date.
- The separate previous-close comparison uses the upstream previous close only when native and PLN quote
  dates agree and a history bar confirms that trading day. A newer FX observation
  can advance the PLN valuation date before the instrument's next session. In that
  case the valuation remains available, previous close is omitted, and no empty
  same-day history probe is sent. Matching dates still require the history check.
- The previous-close comparison reprices the current quantities at their previous closes with cash held constant.
  For EDO, each lot uses the day before its valuation date. The backend sums lot values before
  rounding. A missing close, stale or partial valuation, missing FX or unsupported correction
  suppresses the comparison. A complete unchanged valuation produces zero. The percentage uses
  the previous total as its denominator and is unavailable for a nonpositive total.

Upstream prices carry source, market time/date, retrieval time, currency basis, adjustment and
coverage metadata. A successful response may still be stale or partial; retrieval time alone does
not make an old market observation fresh.

Missing FX must not remove native cash or instrument quantities from the ledger. The affected PLN
cost/value fields become incomplete and the read model is marked partially valued. A partial result
must not silently replace a compatible last-known-good analytical snapshot.

Cash, external flows and acquisition costs carry separate completeness indicators. When a
transaction lacks a PLN conversion, balances retain amounts by original currency. A missing
purchase rate makes the remaining average cost and unrealized gain unavailable through partial
sales. Closing and reopening the position starts a new cost basis. EDO costs follow the
remaining FIFO lots. Available market prices and quantities remain visible. Legacy numeric
totals can contain only the converted portion, so consumers should check completeness before
displaying them.

## Currency basis

PLN is the accounting and allocation base. Historical USD views use the USD/PLN series applicable
to each valuation date rather than today's spot rate. Gold views divide the PLN value and
contributions by the matching gold reference value.

Transaction-level `fxRateToPln`, when supplied, is part of the canonical transaction. Otherwise the
historical market-data series is used. A missing historical conversion is reported as a data gap;
it is never guessed from an unrelated current rate.

Stock Analyst histories are split-adjusted but not dividend-adjusted. London and other exchange
subunit quotations are normalized by the provider before Portfolio consumes them. Portfolio does
not apply a second split or subunit adjustment.

## Daily history

Daily history replays canonical state and combines it with the price, FX, benchmark, gold and
inflation ranges needed by the requested window. Successful historical snapshots record covered
inclusive ranges separately from sparse trading-day observations. A partial overlap is not treated
as complete coverage.

Each successful fresh ranged market-data response replaces cached observations inside the requested
inclusive range. This lets an upstream correction remove a previously published bad trading-day
point instead of leaving it in the rebuilt history; partial and stale responses cannot delete prior
points. For a split-adjusted series with non-positive prices or an adjacent short-window change by a
factor of at least 50, Portfolio first reloads a bounded window around the suspect point and splices
that authoritative result into the response only when it bridges the suspect interval. If the result
remains implausible, it uses a compatible and independently revalidated last-known-good snapshot when
one exists rather than treating that move as an investment return.

Calendar gaps such as weekends are expected. A missing requested range, missing FX conversion or
unvalued holding is a data-quality issue and can make a currency view or return metric unavailable.

Dashboard and Performance use the inclusive dates from the selected API period, including
the previous December close for YTD and February 28 when a leap-day anniversary falls in a
non-leap year. Return charts, comparisons, tables and breakdowns share one availability check.
It requires market-backed history for the selected scope, all active holdings valued and no
missing transaction conversions, skipped FX or unsupported corrections. Delayed market data
keeps its freshness indication. Unavailable benchmark or inflation references do not by
themselves invalidate nominal portfolio returns in PLN.

## Performance by asset class

Performance has a shared whole-portfolio, equities or bonds selection for history charts, return
periods, rolling TWR, drawdowns and the value bridge. Classification follows each instrument's
canonical asset class: an equity ETF belongs to equities, a bond ETF and EDO belong to bonds.
These are derived views of the existing ledger, not separate accounts or additional transactions.

An asset-class view contains the selected holdings without idle cash. Its boundary flows are:

- purchases: capital in, including the trade's fees and taxes;
- sales and redemptions: net proceeds out, after the trade's fees and taxes;
- instrument-linked interest: a distribution out;
- instrument-linked standalone fees and taxes: capital supplied to pay those expenses.

Only transactions linked to an instrument in the selected class participate. Account deposits,
withdrawals, unassigned income and unassigned costs remain in the whole-portfolio view. Selling
one class and buying another therefore transfers capital between the selected boundaries without
creating an investment gain. The scoped value chart labels its capital series as net flows rather
than account deposits. Returns for the classes are calculated independently; they must not be added
or averaged to reconstruct the whole portfolio's return.

Each scoped history starts with a zero opening close on the day before its first linked transaction.
This provides a chart baseline that includes the first purchase's costs. When the preceding value
is zero and fresh capital funds a purchase, TWR uses closing value divided by that capital; otherwise
it retains the normal end-of-day flow convention. A complete exit includes the net proceeds in that
day's factor. Subsequent empty days are flat and a later purchase continues the linked index.
USD factors use USD valuations and flows directly, so FX changes while the class is empty do not
produce returns. A zero holding value remains zero without requiring an FX conversion. An
unsupported return chain or a missing required valuation/conversion remains unavailable.
Provider success alone does not establish complete valuation: every daily point must value all
active holdings. Book-value substitutes withhold scoped returns and mark history partially valued,
so an incomplete refresh cannot replace a compatible complete snapshot.

An asset class with no transactions has no history or return periods. A shorter history clips the
requested period to that class's inception. Current instrument classification applies when history
is rebuilt; changing an instrument's asset class reclassifies its historical transactions as well.

## Return periods

YTD starts at the December 31 close of the previous year. January 1 is the first day of
performance, including that day's deposits, withdrawals and investment result. The opening
balance already includes December 31 transactions, even if the portfolio began that day.
The same boundary applies to the chart, breakdown and benchmark comparisons.

Trailing periods start on the corresponding date one, three or five years earlier. If a
requested start predates the available history, the period is clipped to inception. MAX
always requests the full history and therefore has no clipping warning.

## Money-weighted return (MWRR)

MWRR reflects both investment performance and the timing/size of capital flows across the selected boundary. The
implementation solves an irregular-date XIRR problem:

- a period that starts after inception begins with the portfolio value as a negative cash flow;
- deposits are negative investor cash flows into the portfolio;
- withdrawals and the terminal portfolio value are positive investor cash flows;
- the solved annual rate is converted to the selected period length for the displayed period MWRR.

XIRR requires nonzero cash flows on at least two distinct dates. A same-day investment and
valuation cannot establish a unique rate, so the return metric is unavailable. The same
rule applies to benchmarks. MWRR also requires both positive and negative cash flows,
the necessary valuations and a stable numerical solution.

## Time-weighted return (TWR)

TWR isolates performance from capital flows across the selected boundary. For each consecutive
valuation pair the application removes the external flow from the current value, divides by the
previous value and geometrically links the resulting factors. The selected-period TWR is the total
linked factor minus one; annualized TWR uses a 365-day exponent.

The performance and benchmark charts offer PLN and USD, defaulting to PLN. Whole-portfolio USD indices use each
historical day's USD/PLN reference rate: the PLN index factor is multiplied by start FX / end FX.
This preserves the removal of external flows, including deposits and withdrawals during the period.
Period USD returns value external flows at the same daily FX rate as portfolio valuations. A missing
starting FX rate makes the USD index unavailable; a later rate is never substituted for it. The
returns table includes USD TWR alongside USD MWRR. Chart benchmarks follow the selected currency;
the Polish CPI benchmark is only shown in PLN.

TWR requires a usable start value and complete valuation points. It is intentionally withheld when
data gaps would make the chain misleading.

## Real return and benchmarks

Real PLN and USD returns divide the corresponding nominal total-return factor by the compounded inflation multiplier for
the latest complete supported month window. Both MWRR and TWR variants are adjusted consistently.
PLN uses Polish CPI from EDO Calculator. USD uses BLS CPI-U all items, US city average, not seasonally
adjusted (`CUUR0000SA0`). Its multiplier is the last published index in the supported window divided
by the index for the month immediately before the window starts. An unreported month inside that
window (such as October 2025) does not invalidate this endpoint ratio; no monthly rate is invented.
A missing starting index makes real USD unavailable; the API identifies the missing CPI month and the
returns table explains it next to the affected USD result. A provider outage without cached evidence
of a missing month uses a general unavailable message. Deflation is retained. The API and returns table
carry separate CPI ranges for PLN and USD because publication coverage can differ. Dates shown below
the results include the last covered month, while API `until` month boundaries are exclusive. Cached
US CPI following a provider failure is explicitly marked. Real USD measures US consumer purchasing
power; real PLN retains the Polish purchasing-power perspective.
The upper boundary follows the CPI actually published by the provider, which can lag the last
completed calendar month. Awaiting that publication does not mark the available CPI as stale;
real returns stop at the published boundary. No release day is assumed in the calculation.
YTD inflation starts in January when the previous December close is available. The return
is recalculated through the end of the last covered month before applying inflation.
For example, on January 1, a real 1Y result with CPI through November covers January
through November of the previous year. The table flags the 11 months of coverage for
each affected currency. Real YTD remains unavailable until a month of the new year is covered.
If the inflation range is unavailable or invalid, real return is unavailable rather than silently
falling back to nominal return.

Benchmark comparisons use the same selected period. Built-in and user-configured reference series
are normalized to the period start. The synthetic target-mix benchmark uses the allocation phase
effective on each valuation date. Returns are chain-linked across phase changes, so a newly effective
mix does not reset the index or rewrite earlier returns. Between phase changes the benchmark is a
daily constant-mix blend of the configured equity and bond reference series; cash contributes a zero
return. It remains a policy comparator, not a record of trades that actually occurred.

The global-equity reference may itself use an effective-dated symbol schedule. The phase active on
the current valuation date supplies that day's return, and the replacement series must overlap the
preceding valuation date and publish an actual observation on or after the switch so the index can
be chain-linked without a level jump. A weekend switch may use the first later trading session. A
switch therefore preserves the earlier proxy and uses the new investable benchmark only from its explicit effective
date; it never waits for an arbitrary history length or rewrites old periods automatically. The same
scheduled equity reference feeds both the global-equity comparison and the equity leg of the target
mix. Saving a newly added or changed phase verifies this historical overlap, while unchanged old
phases are not re-probed. Runtime requests are bounded to each phase, so a later observation cannot
invalidate a proxy after that proxy has stopped contributing to the chain.

An accumulating ETF is preferred here over a price-only index when the intended comparison includes
reinvested distributions: those distributions are reflected in the ETF's adjusted price history.
This is why switching the investable proxy is modeled explicitly instead of silently substituting a
longer but economically different index series.

## Withdrawal preview

The withdrawal planner is a point-in-time, non-mutating scenario. It accepts either a PLN amount or
a percentage of the current portfolio value. A value such as 4% means 4% of today's displayed
portfolio; it is not a multi-year safe-withdrawal-rate simulation and does not model future inflation,
returns, or longevity.

Enabled, active accounts are considered in the user-defined order; an inactive account is always
excluded even if an older saved preference enabled it. Within each account, positive cash is used
first. Any remaining amount is funded by suggested equity or bond sales: classes above the active
target are reduced first and the remaining need is split proportionally across available holdings.
If an account has negative cash, net sale proceeds cover that balance before they can fund the
withdrawal. The planner never proposes a negative holding and reports a shortfall when enabled
assets are insufficient. Negative projected buckets remain visible; percentage allocation and drift
are unavailable when those values would be misleading.

Account classifications such as `OKI`, `IKE`, and `IKZE` are labels only. The application does not
encode eligibility, withdrawal ages, tax bases, allowances, or current tax law. A manual percentage
buffer, when configured, is applied to the gross suggested sale for that account. It is an explicit
user estimate, not a calculation of tax due. The projected portfolio value subtracts both the funded
withdrawal and that estimated buffer.

The preview uses the same current valuation model as the portfolio screens. Missing market values
may fall back to book value and always produce a warning; stale or incomplete valuation is also
reported. Calculating a preview creates no transaction, audit event, or transaction draft.

## Rounding and presentation

Canonical decimal values are stored and transported as decimal text. Domain calculations retain
more precision than the UI displays. Currency, percentages and units are rounded only for their
presentation context; displayed rounded values should not be replayed as canonical inputs.

## Data-quality interpretation

- `FRESH`: the required observation and coverage are current for their cadence.
- `STALE`: a compatible last-known-good observation is usable but old.
- `PARTIAL`: some values or ranges are available, but the requested model is incomplete.
- `UNAVAILABLE`/error: the calculation cannot be supported by current or compatible fallback data.

The global header describes live valuation datasets. Bounded historical FX used for old
transactions remains visible in diagnostics but does not by itself make the live headline stale.
