# Weather metrics service

A REST API that takes readings from weather sensors and answers queries over them: the latest value
of each (sensor, metric), or min, max, sum or average of one or more metrics for one or more sensors
across a range of days.

```
POST /measurements             record one reading of one metric from one sensor
GET  /measurements             the latest value of each series, or min/max/sum/average over a range of days
```

Spring Boot 4.2, Java 25, H2 in memory, no UI. The database is rebuilt on every boot, so the
service always starts with data and never keeps it.

## What it does, and what it deliberately does not

- **Ingest.** One reading per request: a sensor id, a metric name, a value and the instant it was
  observed. The id is server-assigned. There is no batch form and no update path — a correction
  would be indistinguishable from a new value, so a repeated reading is refused instead.
- **Query.** With no dates, the latest value of every `(sensor, metric)` the filters select: the newest
  reading of that series, one point per series. With a window of whole UTC days, one row per
  `(sensor, metric, statistic)` — from one day to one month, the average unless `aggregation` names
  another. A `(sensor, metric)` with no readings in the window is absent, not zero.
- **Out of scope by the brief:** authentication, a sensor registry, deletion, and any notion of a
  reporting interval. Statistics are therefore over readings, not over time: `average` is the mean
  of the stored values, and `sum` adds readings rather than elapsed time.

## Running it

```sh
./gradlew build      # compiles, runs the tests, regenerates openapi.json
./gradlew bootRun    # starts on http://localhost:8080
```

Requires a JDK 25 toolchain; Gradle downloads one when the machine has none. Interactive API docs
are at <http://localhost:8080/swagger-ui.html>; the raw document is served at `/v3/api-docs` and is
also committed as [`openapi.json`](openapi.json), which the build rewrites only when the controllers
change.

### The fixture

The schema and a fixture are loaded on every boot (`store.*` in `application.yaml`). The fixture is
thirty days of readings for **24 sensors, each carrying one metric from its own place**, and every value
is a real observation. Nothing in the model relates one sensor to another, so the metric decides where
it is measured and which archive it comes from:

| metric | sensors | places | source | readings |
|---|---|---|---|---|
| temperature | 1–3 | Alert (Nunavut), Singapore, Alice Springs | ERA5 | 720 each |
| pressure | 4–6 | La Paz, Reykjavik, Lhasa | ERA5 | 720 each |
| humidity | 7–9 | Atacama Desert, Shillong, Death Valley | ERA5 | 720 each |
| wind speed | 10–12 | Wellington, Singapore, Anchorage | METAR | 720, 720, 717 |
| wind direction | 13–15 | Moscow, Sydney, Cape Town | METAR | 716, 720, 688 |
| precipitation | 16–18 | Seattle, Miami, Denver | METAR | 720, 720, 719 |
| clouds | 19–21 | ITCZ (Pacific), Sahara, Seattle | ERA5 | 720 each |
| visibility | 22–24 | Denver, Anchorage, Los Angeles | METAR | 719, 717, 720 |

Two sources, both free and without a key:

- **[ERA5](https://open-meteo.com), via Open-Meteo** — temperature, humidity, surface pressure and cloud
  cover, interpolated at the coordinates of a point in open country or open sea. Complete: one value per
  hour. A station at altitude reads what it should: La Paz and Lhasa sit near 650 hPa.
- **Airport surface reports (METAR), via the [Iowa Environmental Mesonet](https://mesonet.agron.iastate.edu)** —
  wind, precipitation and visibility, as an instrument at an airport reported them. Incomplete by
  nature, and that is the point: an hour a station did not report has no row.

Weather data by Open-Meteo.com (CC BY 4.0); METAR observations from NOAA, served by the IEM.

Units are the source's own except where the model's unit is not (`Measurement.Of`): temperature `°C`,
humidity `%`, pressure `hPa` (surface, not sea level), clouds `%`, wind speed knots × 1.852 → `kph`,
wind direction `deg` as reported, precipitation inches × 25.4 → `mm/hr`, and visibility statute miles ×
1609.344 → `m`, rounded to whole metres and capped at 9999 — the ICAO code, four digits, whose maximum
means "10 km or more". Two consequences of taking the observations as they are, rather than reshaping
them:

- **Wind direction is absent when the wind was calm** — a direction with no wind means nothing. Rain is
  never absent: an hour the station reported as `0.00` is a reading of 0, and so is a trace (`T`, below
  0.01 in, below the instrument's resolution but still a watched hour with no measurable rain), so a
  query for rain always has a number to answer with. Only a station that filed no report at all has no
  reading — 1 of the 2,160 rain hours here.
- **Only the United States stations publish the hourly precipitation group.** Everywhere else the
  archive holds `0.00` for every hour of the month, which is not an observation, so the three
  precipitation sensors are US airports — and they differ as much as the places do: 100 wet hours in
  Seattle, 92 in Miami, 5 in Denver.

Two things are ours, not the sources':

- **The calendar.** Timestamps are relative to the boot, not fixed dates: every reading sits on a whole
  UTC hour, the newest is the last whole hour before boot, and the oldest is 720 hours before it. The
  span reaches a little past the widest window a query may ask for and never goes stale. The
  observations are real; their dates are relabelled onto the boot.
- **The window fetched.** The archives lag the present, so `tools/generate_test_data.py` fetches the 30
  whole UTC days ending six days before it runs — 2026-10-28 to 2026-11-26 for the committed copy.

The script checks every value against the bounds `Measurement.Of` records and refuses to emit the file if
a reanalysis hour is missing, a series is empty, or a value falls outside them. It never interpolates: a
gap in a station report stays a gap.

```sh
python3 tools/generate_test_data.py > src/main/resources/store/impl/h2/test_data.sql
```

It needs network access and no key, and it is run by hand, not by the build: the committed SQL is the
fixture, so a build never fetches anything. Regenerating later fetches a later window, so the file
changes — the run is not byte-for-byte reproducible, and the checked-in copy is the one the tests run
against. 17,236 readings means the first id after a boot is 17,237. A refused insert still consumes an
identity value, so ids can skip — the sequence is the store's, not a count of stored readings.

## API

### `POST /measurements`

```sh
curl -X POST http://localhost:8080/measurements \
  -H 'Content-Type: application/json' \
  -d '{"sensor":1,"type":"temperature","value":12.5,"recorded_at":"2026-11-30T10:30:00Z"}'
# 201 {"id":17237}
```

| field | meaning |
|---|---|
| `sensor` | integer, zero or greater, written as a JSON integer: `"8"`, `7.0` and `7.9` are all refused — a float is not a whole number because it happens to have no fraction |
| `type` | one of the metric names below, as text |
| `value` | number in the metric's own unit, at most six decimal places, written as a JSON number |
| `recorded_at` | ISO-8601 text; fractions finer than a millisecond are truncated; may lead the server clock by at most one minute |

A value has to arrive as the JSON type its field declares: no scalar becomes another type, so `"8"`
is not a sensor id, `"1.5"` is not a value, and `1700000000` is not a `recorded_at` — Jackson would
read that as 1970-01-20, so a number there is refused rather than stored. `id` is server-assigned and
rejected in the body, as is any field the record does not declare.

A reading that already exists for the same sensor, type and instant is refused with `409`. Truncation
happens before that check, so two readings less than a millisecond apart are the same instant and the
second is refused as a duplicate. Sub-millisecond weather data is not a case this service carries.

### `GET /measurements`

```sh
# the latest value of every series
curl 'http://localhost:8080/measurements?sensor=1&type=temperature'

# a range of days: the average when no statistic is named
curl 'http://localhost:8080/measurements?sensor=1&type=temperature&from=2026-11-30&to=2026-11-30'

# the same range, overridden to another statistic
curl 'http://localhost:8080/measurements?sensor=1&type=temperature&from=2026-11-30&to=2026-11-30&aggregation=max'
```

| parameter | meaning |
|---|---|
| `sensor` | repeatable, one `sensor` per id; omit the parameter for all sensors, and send a value each time it appears |
| `type` | repeatable metric name; omit for all |
| `aggregation` | `min`, `max`, `sum` or `average`; repeatable. Omit it for the average. Needs `from` and `to` |
| `from` | first UTC day, included in full; a date such as `2026-11-30`, no time of day; send it with `to`, once |
| `to` | last UTC day, included in full through `23:59:59.999`; a date, not a time; send it with `from`, once |

Two answers from one collection, chosen by the dates. With no `from`/`to`: the latest value of every
(sensor, metric) the filters select — the newest reading of that series, whatever day it was taken on.
One point per series, so a sensor reporting every minute and one reporting daily are both one row, and
each row's `recorded_at` is the instant of the reading that answered. No window is involved and none is
reported. `aggregation` with no range is a `400`: a statistic over a single point has nothing to compute.

With `from` and `to`: one row per (sensor, metric, statistic) over the range, and the range is echoed
back as `from`/`to`. With no statistic named the answer is the **average** — the brief's "the
application should return the average value for these metrics", and its example query names a sensor, a
span and the metrics while asking for averages. `aggregation` overrides that with `min`, `max`, `sum` or
`average` itself, and repeating it asks for several in one call.

The two shapes are told apart by their rows — `type`/`value`/`recorded_at` for a latest value,
`metric`/`statistic`/`value` for a statistic — not by a discriminator field. There is no separate
`/aggregate` path: the brief never names an endpoint, and a projection of the same collection is the
same collection. OpenAPI carries one operation per path and method, so the document publishes a single
`GET /measurements` whose `200` body is a `oneOf` of the two shapes.

The bounds are dates, so a window is a whole number of days: `from` starts at `00:00:00.000` and `to`
runs to the end of its own day, both in UTC. Both ends are included, so `from=2026-11-30&to=2026-12-01`
is two days and the same date at both ends is one day. The window must be 1 to 30 days.

Both bounds or neither. One bound alone is refused with a `400` saying the window has no defined start
or end, because the brief defines only "a range" and "not specified" and says nothing about inventing
the other end. A bound sent twice is refused as well: one date cannot say which end it is, and taking
the first would silently drop the second. A blank bound counts as absent, so `from=&to=` asks for the
latest values while `from=&to=2026-11-30` is one bound alone. A blank `sensor`, `type` or
`aggregation`, in contrast, is a `400`: omitting them means "all sensors", "all metrics" and "the
average over the range", and an empty value is a client mistake rather than that request. A parameter
the query does not take is refused too, as an unknown body attribute is.

A `sensor` id names a sensor, and existence is defined by the data: there is no sensor registry, so a
sensor exists while at least one reading is stored for it. Naming only ids that hold no reading is a
`404`; naming a mix answers for the ids that do exist and ignores the rest, because an id that was
never recorded has nothing to report. A negative id can never exist — no reading can carry one — so it
is treated as an id that does not exist, and the query is logged with a `WARN` listing the negative ids
it was sent. The brief does not say what should happen when a named sensor has no data; this is the
choice this service makes, and it is recorded in [DECISIONS.md](DECISIONS.md).

With no bound the answer is the latest value of each series, one point each, and there is no window to
echo:

```json
{"results":[{"sensor":1,"type":"temperature","value":12.500000,"recorded_at":"2026-11-30T10:00:00Z"}]}
```

A row in that form speaks the vocabulary of the POST body, so a latest value can be sent back as a POST
body without reshaping it. `value` is the stored column, whose scale is six decimal places, so a
reading recorded as `12.5` is listed as `12.500000`; sending that back unchanged is accepted, and is a
`409` if it is the same instant. With a range the rows are statistics instead, and the range is echoed:

```json
{"from":"2026-11-30","to":"2026-11-30",
 "results":[{"sensor":1,"metric":"temperature","statistic":"average","value":10.3228000000000000}]}
```

### JSON and YAML

Both representations carry the same document. JSON is the default; `Accept: application/yaml` asks for
YAML instead. That exact media type is the only one accepted — `text/yaml` and `application/x-yaml` get
a `406` — and the POST response is a YAML mapping too (`---` then `id: 17237`).

What is valid YAML here is only what the document says: a top-level mapping of `from`, `to` and
`results` — or of `results` alone when the answer is the latest values — a list of mappings with the
same keys the JSON has, and the same value shapes — numbers
unquoted, dates and instants quoted so they arrive as text and not as YAML timestamps. The YAML is
generated by Jackson from the same records, so a key that appears in one representation appears in the
other, and the decimal scale is preserved (`12.500000`, `10.3228000000000000`). Key order and quoting
are the generator's, not part of the contract; parse by key.

Failures are the one exception: every error is `application/problem+json`, even when YAML was
requested, because RFC 9457 defines a JSON media type and a client that asked for YAML still needs a
body it can read.

The API document follows the same split: `/v3/api-docs` serves JSON (a YAML `Accept` there is a `406`)
and `/v3/api-docs.yaml` serves the same document as YAML.

### Metric names and accepted ranges

Bounds are the observed extremes widened 10% outward, except for percentages and compass degrees,
which are physical limits, and visibility, which is the ICAO code: four digits of whole metres, so its
ceiling is the code's own maximum rather than a sighting. Every bound is inclusive.

| name | unit | accepted |
|---|---|---|
| `temperature` | °C | −98.12 … 59.4 |
| `pressure` | hPa | 297 … 1192.18 (station pressure, so altitude is allowed) |
| `humidity` | % | 0 … 100 |
| `wind_speed` | kph | 0 … 447.7 |
| `wind_direction` | deg | 0 … 360 |
| `precipitation` | mm/hr | 0 … 2059.2 |
| `clouds` | % | 0 … 100 |
| `visibility` | m | 0 … 9999, whole metres (`9999` means 10 km or more, the code's maximum) |

### Errors

Every failure is a [ProblemDetail](https://www.rfc-editor.org/rfc/rfc9457) that says what went wrong,
which field, what class of failure it is, and whether sending the same request again could work:

```json
{"detail":"recorded_at: 'yesterday' is not an instant; use ISO-8601 with an offset, such as 2026-11-30T10:00:00Z",
 "status":400,"title":"Bad Request","type":"urn:problem-type:invalid-value",
 "retryable":false,"field":"recorded_at"}
```

| property | meaning |
|---|---|
| `detail` | what was wrong, naming the value where there is one |
| `type` | the class of failure, `urn:problem-type:<code>` |
| `retryable` | `true` only when the same request could succeed later |
| `field` / `parameter` | the body field or query parameter to fix, when the failure is one of those |
| `error_id` | on an unexpected `500` only: the value to quote when reporting the failure; it appears in the log next to the stack trace |

`error_id` is a correlation key, not a classification: it is a random UUID for one occurrence of one
failure, generated when the response is built (`RequestErrorHandler.unexpected`) and written to the
same log event as the stack trace, as `unhandled failure, error_id=<uuid>`. So `grep 'error_id=<uuid>'`
finds the trace that produced the `500` the caller saw — that is the whole contract, and the `detail`
asks the caller to quote it. It is unique per response, meaningless on its own, stable for no request,
not accepted on input, and not persisted anywhere but the log. No other error carries one: every other
failure is classified by `type` and its `detail` says what to fix, so there is nothing an id would add.

`retryable` is the one thing a status code cannot say. A 4xx means the request is wrong — fix it and
send it again. `503` means the service is — wait and resend unchanged. Anything else is a defect, and
retrying will reproduce it. The codes: `invalid-value`, `invalid-parameter`, `unknown-attribute`,
`malformed-body`, `duplicate`, `unreadable-data`, `store-failure`, `unavailable`, `unexpected`.

| status | when |
|---|---|
| `400` | unreadable body, unknown attribute, value of the wrong JSON type, unknown query parameter, a blank `sensor`/`type`/`aggregation`, a value the field cannot hold, a rule broken (range, value precision, future `recorded_at`, epoch bound, window length, one bound without the other, a bound sent twice, `aggregation` without a date range), or a date that is the right shape but not a day the calendar has (`2026-02-31` says so, and how long the month is) |
| `404` | no such path, or none of the named sensors has any reading |
| `405` | the path exists, the method does not |
| `409` | the reading already exists — the detail names the sensor, metric and instant; send a different `recorded_at`, since retrying cannot help |
| `415` | the body is not `application/json` |
| `500` | stored data this build cannot read (`unreadable-data`), a failure inside the store (`store-failure`), or a defect (`unexpected`, which carries an `error_id`) |
| `503` | the store is momentarily unreachable; `retryable` is `true` |

The same shape covers failures raised before the controller runs, because the advice extends
`ResponseEntityExceptionHandler`: a `405` is still a `405` and still classified, rather than becoming
the unlabelled `500` a catch-all alone would produce. Nothing about an outage is guessed: there is no
`Retry-After`, because the length of a failure we do not control cannot be known here.

### Known gaps

- **Every answer is bounded.** The latest values are one row per (sensor, metric); a range is one row
  per (sensor, metric, statistic), at most four times as many. Nothing here grows with the number of
  readings in the window, so the brief's silence on paging needs no invention.
- **No sensor registry.** Existence is inferred from readings (above), so a sensor that stops
  reporting is indistinguishable from one that never did, and an id that has no readings yet is a
  `404` even when the fleet has such a sensor.
- **No authentication, retention, update or delete**, by the brief's own scope.

## Design

### Layers

```
measurement ──> controller ──> Store interface ──> H2Store ──> JDBC
                (HTTP, JSON,      (readings in,     (SQL,
                 validation)       values out)       classification)
```

- **`api`** — the two endpoints, the request record with its field rules, the response records, the
  error advice and the JSON strictness. It knows nothing about JDBC.
- **`store`** — the `Store` interface, the `Aggregation` statistics and their published names, the
  aggregate record, the store configuration properties. No Spring or vendor type appears in a
  signature.
- **`store.impl.h2`** — `H2Store`: the schema, the scripts, the SQL, and the translation of every
  driver failure. A second implementation replaces it without touching the controller.
- **`model`** — `Measurement` and its `Of` metrics, which carry each metric's unit, published name
  and accepted bounds.

```
src/main/java/com/genesys/challenge/
  ChallengeApplication.java        entry point; declares the Clock bean
  StrictJsonConfiguration.java     the JSON coercions this service refuses
  api/                             controller, request/response records, error advice
  model/                           Measurement, Measurement.Of
  store/                           Store, Aggregation, MetricAggregate, StoreProperties
  store/impl/h2/                   H2Store
src/main/resources/
  application.yaml                 datasource, store.*, JSON rules
  store/impl/h2/schema.sql         DDL and the index the time queries need
  store/impl/h2/test_data.sql      the fixture
src/test/java/                     unit, API (MockMvc) and HTTP integration tests
tools/generate_test_data.py        writes the fixture
DECISIONS.md                       the brief's conflicts and the choices made where it is silent
```

### Notes

- **One store interface, one implementation.** `Store` owns add/latest/existence/aggregate, `H2Store` is
  chosen by `store.type`. The SQL is ANSI enough to move to Postgres or a time-series database without
  touching the controller.
- **A store failure says what it is.** Three exceptions leave the interface: `TransientException`
  (retry may work, 503), `CorruptDataException` (a stored value will not read back as what it claims,
  500 `unreadable-data`), and `FailureException` (the store could not do the work for a reason no
  retry fixes — a rejected statement, a schema mismatch — 500 `store-failure`). A broken query is not
  reported as damaged rows.
- **Every read is indexed.** The unique constraint leads with `sensor_id`, so it serves a lookup by
  sensor but not the reads that filter on time alone: a range scan for an aggregate, and the anti-join
  that finds each series' newest reading. The schema adds an index on `recorded_at` for both.
- **Validation is explicit at the boundary.** Ranges live on `Measurement.Of`, so a metric carries its
  own unit, published name and bounds; the controller applies them and the API document quotes them.
- **Precision is stated, not silently applied.** One column carries every metric, so its scale is set
  by the most demanding of them: six decimal places, which is 0.11 m on a coordinate and finer than
  any weather metric can be measured. A finer reading is refused rather than rounded behind the
  caller's back.
- **Time is injected.** Every `Instant.now()` reads the `Clock` bean `ChallengeApplication` declares —
  Boot autoconfigures none — so the future bound on `recorded_at` and the default aggregate window
  move together, and a test passes `Clock.fixed` instead of racing the wall clock.
- **Duplicates are detected by the constraint**, not by a pre-read: the insert is the check, and two
  concurrent requests cannot both slip through.

### Configuration

| key | default | meaning |
|---|---|---|
| `server.port` | `8080` | HTTP port |
| `store.type` | `h2` | which `Store` implementation is wired |
| `store.init_db` / `store.init_file` | `true` / `schema.sql` | run the DDL on boot |
| `store.load_test_data` / `store.test_data_file` | `true` / `test_data.sql` | load the fixture on boot |
| `spring.jackson.deserialization.fail-on-unknown-properties` | `true` | an undeclared body attribute is a `400` |
| `spring.jackson.deserialization.accept-float-as-int` | `false` | `7.9` is not sensor 7 |

## Tests

```sh
./gradlew test              # the suite
./gradlew jacocoTestReport  # build/reports/jacoco/test/html/index.html
./gradlew pitest            # mutation testing, build/reports/pitest/index.html
```

| class | what it pins | context |
|---|---|---|
| `InputMeasurementTests` | every field rule of the request body, with a pinned clock | none |
| `MeasurementControllerTests` | the days a query gets: one and thirty days, the inclusive ends, and the refusals | none |
| `MeasurementTests` | the bounds of every metric, inclusive and one step past, and the numbers themselves | none |
| `H2StoreTests` | the store on its own database: ids, duplicates, filters, the empty table, the sensors that have readings, the script guards, the newest reading of each series, and the classification of every driver failure | H2 only |
| `OpenApiConfigurationTests` | the document customizers against hand-built documents | none |
| `StrictJsonConfigurationTests` | the mapper rules without a context: a quoted number and an epoch `recorded_at` are refused, the declared types read | none |
| `ErrorContractTests` | the error contract itself: `type`, `retryable`, `error_id`, `store-failure` against `unreadable-data`, the wording of a refused field | none |
| `MeasurementApiTests` | the HTTP plumbing: body binding, ProblemDetail shape, 409 naming the sensor, parameter conversion, a repeated bound, a day the calendar does not have, a sensor that has no readings, a quoted or fractional integer, a number too large for its field, an epoch where an instant belongs, an unknown query parameter | Boot |
| `AggregationApiTests` | the query's success path: filters, statistics, the average a range answers with by default, the latest value of each series, a refused statistic without a range, the echoed days, a refused time of day, a 404 for a sensor with no readings | Boot |
| `EmptyStoreApiTests` | a fresh deployment with no readings: an empty set of series, and a named sensor answering `404` | Boot |
| `ChallengeApplicationTests` | the context boots and runs on the wall clock | Boot |
| `OpenApiDocumentTests` | boots the app, asserts the published allowed values, writes `openapi.json` | Boot |

Everything above runs in the test JVM: a web context, but no socket — `MockMvc` calls the dispatcher
directly. The classes below start the application on a random port and speak HTTP to it over a real
connection, which is the only way to reach the servlet container, the wire format, and two clients
racing one row.

| integration class | what it pins | context |
|---|---|---|
| `MeasurementHttpIntegrationTests` | recording and refusing readings over HTTP, two concurrent writes of one reading resolving to a single winner, and the `WARN` a negative sensor id is logged with | Boot + port |
| `AggregationHttpIntegrationTests` | the seeded fixture as a client receives it: 24 series at their latest value, the average a range answers with, four statistics, a refused statistic without a range, the last millisecond of a day | Boot + port |
| `ServletContainerIntegrationTests` | what the container rejects before the app sees it, and `application/problem+json` on every error | Boot + port |
| `OpenApiHttpIntegrationTests` | the document and the UI redirect as served over HTTP | Boot + port |

A rule sits with the code that owns it — the field rules on the request record, the window as a pure
function — so the tests that can run without a web context do, a web context is only paid for where
the web layer is what is under test, and a real port only where the container or the socket is.

Coverage is measured, not asserted: line 479 of 482 (99.4%), the three uncovered lines being `main()`
and one `return null` in the error advice that no input reaches; branch 231 of 255 (90.6%), where the
uncovered half of each pair is the side a request never takes. Mutation testing (`pitest`) rewrites
the bytecode and checks the suite notices: **234 mutants, 234 killed**, with none surviving or left
uncovered. `.github/workflows/build.yml` runs the build on JDK 25 and fails if the regenerated
`openapi.json` differs from the committed one, and attaches the JaCoCo report as the `jacoco`
artifact. Mutation testing is too slow for a push, so `.github/workflows/pitest.yml` runs it nightly
and on demand, attaching `build/reports/pitest` the same way. Dependabot proposes weekly updates to
the Gradle dependencies and the actions.

## Requirements

The brief is not fully self-consistent, and it leaves several things unsaid. Each conflict, and the
decision taken instead of reconciling it, is recorded in [DECISIONS.md](DECISIONS.md) — including the
one that shapes this API most: the brief asks for "the average value" while also naming `min`, `max`
and `sum`, so the statistic is a query parameter with no default rather than a hard-wired average.

The brief asks for four things of a query, and each is answered as stated:

| requirement | implementation |
|---|---|
| "One or more (or all sensors) to include in results" | repeatable `sensor`, one id per occurrence; omit the parameter for all; ids that hold no reading are a `404`, or ignored when others hold one |
| "The metrics … the average value for these metrics" | repeatable `type`; a date range answers with the average when `aggregation` is omitted, which is what the brief's own example asks for |
| "The statistic for the metric: min, max, sum or average" | `aggregation` overrides the default and is repeatable, one row per statistic; refused without a range, where there is nothing to compute |
| "A date range (between one day and a month, if not specified, the latest data)" | `from` and `to` as UTC days, 1–30 inclusive; neither means the latest value of each (sensor, metric), one point per series |

Ingest is one reading per request with a server-assigned id. Four choices the brief leaves open are
decided here and documented above: both bounds or neither, a blank `sensor`/`type`/`aggregation` is a
`400`,
days are UTC, and a sensor exists while readings are held for it.

## How prompting was used

The brief was turned into an explicit interpretation first (`PLAN.md`), and the work was then driven
in small, reviewable steps rather than one large "build it" request:

- **Spec first.** Each requirement was interpreted and the choices the brief leaves open — window
  bounds, error contract, layering, the query's REST shape — were settled before code.
- **One concern per change.** Prompts asked for a single layer or behaviour at a time: the store
  interface, its H2 implementation, the HTTP contract, the tests, the documentation. Each answer
  came back as a diff that was built and tested.
- **Adversarial review.** Further prompts asked for the work to be reviewed against the brief and
  the code — duplicated data, leaked internals, coverage, documentation drift — and for the findings
  to be fixed, not summarised.
- **Evidence with every change.** A passing build, an unchanged-or-better coverage comparison, and a
  regenerated `openapi.json` and README were expected each time.

The code is owned here: every design choice in this README is one that can be defended in review,
and the AI was used for drafting and review, not for deciding the contract.
