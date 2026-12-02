# Decisions and gaps

The brief (quoted in [`PLAN.md`](PLAN.md)) is not internally consistent, and it leaves several things
unsaid. This file records every place that happens, and what the service does instead of waiting for
a reconciliation the brief never offers. The README describes the resulting behaviour; this file
describes why the alternatives were not taken.

The rule applied throughout: where the brief offers two readings, pick the one that leaves both
readings reachable and say so; where it is silent, choose the answer that cannot silently lose data;
where no answer is possible, refuse rather than guess.

## Conflicts in the brief

### 1. "Return the average value" against "min, max, sum or average"

The brief asks for a query that returns **the average value** for the metrics, and in the same
description names **min, max, sum or average** as the statistic. Both cannot be the whole truth, and the
brief's own example settles which is the default: "give me the average temperature and humidity for
sensor 1 in the last week" names a sensor, a span and the metrics, and asks for averages.

- **Decision.** A query with a date range answers with **the average** when `aggregation` is omitted.
  Naming a statistic overrides it; naming several asks for each.
- **Why.** It is the reading the brief's example actually asks for, and it leaves every statistic
  reachable: the default is one of the four, not a fifth behaviour. The response says which statistic it
  applied (`statistic` on every row), so a caller who named none is not guessing what they got.
- **Rejected.** No default, i.e. answering with the readings themselves: that satisfies neither sentence,
  and it makes the answer to the brief's example query fail to be the average it asks for. A hard-wired
  average: it makes the other three statistics unreachable.
- **Rejected.** A separate `/measurements/aggregate` path: the brief never names an endpoint, and a
  projection of the same collection is the same collection.
- **`aggregation` without a range is refused** (`400`). The brief's interpretation note says so: "any
  aggregations cannot be applied to a single metric point". A statistic over the one latest value of a
  series has nothing to compute, and answering with that value under the name of a statistic would be a
  lie about what was computed.

### 2. "A date range between one day and a month" against "if not specified, the latest data"

Stated in one sentence as a range of one day to one month, and in the next as "the latest data" when
no range is given. A range with no range is not a range.

- **Decision.** No dates means the **latest value of each series**: for every (sensor, metric) the
  filters select, the newest reading of that series, with the instant it was taken. One row per series,
  no window in the response, because no window was used.
- **Why.** "The latest data" is a different question from "a statistic over a range", not the same
  question with a default range. One point per series is what "latest" means for a series: the day of
  the newest reading would answer with a day's history, and would make the answer's size depend on the
  reporting interval, which the brief says nothing about.
- **Rejected.** The UTC day of the newest reading (the previous behaviour): it is a window the caller did
  not ask for, and it returns many readings where "latest" asks for one. "Now minus one day": a rolling
  24 h is not a day of days. Inventing the missing end of a one-sided range.

### 3. "One day to a month"

A month is 28–31 days depending on the calendar, and the brief does not say which.

- **Decision.** The window is 1 to 30 days inclusive. `from` and `to` are whole UTC days, both ends
  included in full.
- **Why.** 30 is the largest span that is a month in every month, so no request is accepted that
  would be out of range in February.

### 4. "The metrics (e.g. temperature and humidity) … etc"

"etc" implies more metrics, of unspecified names, units, and plausible ranges.

- **Decision.** Eight metrics are enumerated in `Measurement.Of`: temperature, pressure, humidity,
  wind speed, wind direction, precipitation, clouds, visibility. Each carries its unit, its published
  name and its accepted bounds; one column stores every value at a common scale.
- **Why.** "etc" cannot be stored meaningfully without deciding unit and range, and a free-text metric
  name would accept a reading the service cannot bound or interpret. Adding a metric is adding an enum
  constant; it is not a migration, because the column holds text.
- **Rejected.** Arbitrary metric strings; a metric registry table (no requirement, and it would need
  its own lifecycle). In a time-series store, unbounded labels would lead to an explosion in cardinality, and needs to be managed.

### 5. "One or more (or all sensors)" against a brief with no sensor registry

The query can identify sensors; nothing says what a sensor is, whether one exists, or what to do when a
named id has no data.

- **Decision.** A sensor exists exactly while at least one reading is stored for it. Naming only ids
  that hold no reading is a `404`; naming a mix answers for the ids that do and ignores the rest.
  Negative ids are logged with a `WARN` and treated as ids that do not exist.
- **Why.** A `404` when nothing named can exist distinguishes "you named sensors that do not exist"
  from "the sensors exist but hold nothing" — the second is a legitimate empty result
  and the first is not. The brief itself asks for "404 if not" on a query (`PLAN.md`), so the status
  is not invented, only the definition of existence is. A mix still has an answer to give, so refusing
  it would throw away data the caller asked for. A negative id is not a fixable typo (the write path
  refuses one), so it is not a `400`; it is an id that cannot exist, and logging it is how an operator
  learns a client is sending one.
- **Rejected.** An empty `200` for an unknown id (indistinguishable from "no reading in the window");
  a `400` (the id is well-formed; its existence is a property of the data); a sensor table (a registry
  the brief does not ask for, with a lifecycle nothing would maintain).

### 6. A duplicate reading

The brief says a service receives readings; it does not say what a repeated `(sensor, metric,
instant)` is.

- **Decision.** The unique constraint is the check. A duplicate is a `409` whose detail names the
  sensor, the metric and the instant. The value is never overwritten.
- **Why.** An update path would make a correction indistinguishable from a new value, and the brief
  asks for ingest, not editing. Naming all three keys is possible because a POST carries exactly one
  sensor; the "one or more of the supplied ids" ambiguity cannot arise on this endpoint, which is why
  the message is specific instead of hedged. If an update path was required, it would be in a PATCH or PUT, not a POST, and would require the measurement ID.

### 7. "Handle errors appropriately"

The brief requires no error shape and says nothing about how a failure is classified.

- **Decision.** Every failure is RFC 9457 `application/problem+json` with a stable `type`, a
  `retryable` flag, the field or parameter at fault where there is one, and an `error_id` on an
  unexpected `500`. Predictable input never produces a `500`.
- **The id is a correlation key, not a code.** It is a random UUID per occurrence, emitted in the
  response and in the same log event as the stack trace (`unhandled failure, error_id=<uuid>`), so a
  caller who quotes it lets an operator grep for the trace of that exact `500`. It carries no
  classification — `type` does that — and only the catch-all handler issues one, because a failure
  this service has classified and explained has nothing left for an id to identify.
- **Why.** "Appropriately" is unactionable for a client; a class plus a retryable flag is what a
  caller needs to choose between fixing the request and retrying it.

## Holes, and how they are filled

| hole in the brief | filled by | where |
|---|---|---|
| What a "month" is | 30 days, the largest span valid in every month | README, `LONGEST_DAYS` |
| Which time zone a day is in | UTC; both ends whole days, half-open internally | README, `Window` |
| What happens when one bound is given | `400`: the other end is undefined, not inferred | README, `requireBothOrNeither` |
| What happens when a bound is sent twice | `400`: one date cannot name an end, and Spring would silently keep the first | README, `requireSingleValues` |
| A date of the right shape that no calendar has (`2026-02-31`) | `400` naming the date and the length of its month | README, `wrongParameter`, `monthLength` |
| A metric name the store holds but this build cannot name | `500 unreadable-data`, not a silent skip | `named`, `CorruptDataException` |
| Whether statistics are over readings or time | over readings; the reporting interval is unknown and must not be inferred | README, `Aggregation` |
| A `sum` over a rate such as precipitation | arithmetically valid, but not an accumulation over the range; stated in the operation description | `MeasurementController`, README |
| Value precision | `DECIMAL(12,6)`; a finer reading is refused, not rounded; the response shows the stored scale | README, `InputMeasurement` |
| The unit of visibility | the ICAO code: whole metres, four digits, `9999` meaning 10 km or more; not a percentage of a clear-sky maximum, which is a US convention no other country reports | README, `Measurement.Of` |
| A `recorded_at` in the future | up to one minute of lead is accepted (sensor clock skew), more is a `400` | README, `InputMeasurement` |
| A `recorded_at` before the epoch | `400`, because it cannot be stored without a driver-level failure | README, `InputMeasurement` |
| A body attribute or query parameter the API does not declare | `400`, never dropped | README, `RequestErrorHandler`, `requireKnownParameters` |
| What a second representation would be | JSON by default, YAML on `Accept: application/yaml`; errors stay `problem+json` | README |
| Batch ingest | none: one reading per request, as the brief describes | README |

## Known gaps

These are not decisions made in place of a conflict; they are things the service does not do, and
they are gaps rather than scope the brief excludes.

| gap | effect | what a deployment would add |
|---|---|---|
| No paging or cap on the answer | a query answers with one row per (sensor, metric) — the latest values — or per (sensor, metric, statistic) — a range — so 24 series answer in one response whatever they hold; rows grow with the number of series, not with the readings in the window | `limit`/`after` with a documented default and a maximum row count, if the fleet ever grows past one response |
| No sensor registry | "exists" is inferred from readings, so a sensor that stops reporting looks like one that never existed, and a known sensor with no readings yet is a `404` | a sensor table, if the domain ever has one |
| No retention or deletion | the database is in memory and rebuilt on boot; a deployment would keep readings forever | a retention policy and a delete path |
| No authentication or rate limiting | every caller may read and write | the brief's scope excludes it |
