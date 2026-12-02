# Weather metrics service

A REST API that takes readings from weather sensors and answers aggregate queries over them:
min, max, sum or average of one or more metrics for one or more sensors across a range of days.

```
POST /measurements             record one reading of one metric from one sensor
GET  /measurements             the readings themselves, or min/max/sum/average of them per sensor and metric
```

Spring Boot 4.2, Java 25, H2 in memory, no UI. The database is rebuilt on every boot, so the
service always starts with data and never keeps it.

## What it does, and what it deliberately does not

- **Ingest.** One reading per request: a sensor id, a metric name, a value and the instant it was
  observed. The id is server-assigned. There is no batch form and no update path — a correction
  would be indistinguishable from a new value, so a repeated reading is refused instead.
- **Query.** Aggregates per `(sensor, metric, statistic)` over a window of whole UTC days, from one
  day to one month. With no dates given, the answer covers the latest data — the day of the newest
  reading. A `(sensor, metric, statistic)` with no readings in the window is absent, not zero.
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
30 days of hourly readings for all eight metrics at three sites — sensor 1 Dublin, 2 São Paulo,
3 Minneapolis — recorded on the whole hour, ending at the last full hour before boot. That span
reaches a little past the widest window a query may ask for, so a query can be shown to exclude what
lies outside it. It is a model of the diurnal cycle and weather spells, not real observations, and
`tools/generate_test_data.py` writes it:

```sh
python3 tools/generate_test_data.py > src/main/resources/store/impl/h2/test_data.sql
```

Running it again reproduces the committed file byte for byte: 17,280 rows, so the first id after a
boot is 17,281.

## API

### `POST /measurements`

```sh
curl -X POST http://localhost:8080/measurements \
  -H 'Content-Type: application/json' \
  -d '{"sensor":1,"type":"temperature","value":12.5,"recorded_at":"2026-11-30T10:00:00Z"}'
# 201 {"id":17281}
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
# the readings themselves
curl 'http://localhost:8080/measurements?sensor=1&type=temperature&from=2026-11-30&to=2026-11-30'

# the same days, aggregated: a representation of the same collection, chosen by one parameter
curl 'http://localhost:8080/measurements?sensor=1&type=temperature&aggregation=average'
```

| parameter | meaning |
|---|---|
| `sensor` | repeatable; omit it, or send `sensor=` with no value, for all sensors |
| `type` | repeatable metric name; omit for all |
| `aggregation` | `min`, `max`, `sum` or `average`; repeatable. Omit it to get the readings themselves |
| `from` | first UTC day, included in full; a date such as `2026-11-30`, no time of day; send it with `to` |
| `to` | last UTC day, included in full through `23:59:59.999`; a date, not a time; send it with `from` |

One collection, two representations: without `aggregation` the response carries the readings in the
window, and naming a statistic replaces them with one row per (sensor, metric, statistic). There is no
separate `/aggregate` path, because a query that asks for no aggregate is still a query of this
collection.

The bounds are dates, so a window is a whole number of days: `from` starts at `00:00:00.000` and `to`
runs to the end of its own day, both in UTC. Both ends are included, so `from=2026-11-30&to=2026-12-01`
is two days and the same date at both ends is one day. The window must be 1 to 30 days.

Both bounds or neither. One bound alone is refused with a `400` saying the window has no defined start
or end, because the brief defines only "a range" and "not specified" and says nothing about inventing
the other end. A blank bound counts as absent, so `from=&to=` asks for the default while
`from=&to=2026-11-30` is one bound alone. A blank `type` or `aggregation`, in contrast, is a `400`:
omitting them means "all metrics" and "the readings themselves", and an empty value is a client
mistake rather than that request. A parameter the query does not take is refused too, as an unknown
body attribute is.

When neither bound is given the answer is the latest data: the single day of the newest reading, or
today when nothing is stored. The response echoes the days it used, so a caller who sent no range can
still tell what was covered:

```json
{"from":"2026-11-30","to":"2026-11-30",
 "results":[{"sensor":1,"type":"temperature","value":12.5,"recorded_at":"2026-11-30T10:00:00Z"}]}
```

A row in that form speaks the same vocabulary as the POST body, so a listed reading can be posted back
unchanged. With a statistic the rows are aggregates instead:

```json
{"from":"2026-11-30","to":"2026-11-30",
 "results":[{"sensor":1,"metric":"temperature","statistic":"average","value":10.3228000000000000}]}
```

### Metric names and accepted ranges

Bounds are the observed extremes widened 10% outward, except for percentages and compass degrees,
which are physical limits. Every bound is inclusive.

| name | unit | accepted |
|---|---|---|
| `temperature` | °C | −98.12 … 59.4 |
| `pressure` | hPa | 297 … 1192.18 (station pressure, so altitude is allowed) |
| `humidity` | % | 0 … 100 |
| `wind_speed` | kph | 0 … 447.7 |
| `wind_direction` | deg | 0 … 360 |
| `precipitation` | mm/hr | 0 … 2059.2 |
| `clouds` | % | 0 … 100 |
| `visibility` | % | 0 … 100 |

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
| `error_id` | on an unexpected `500` only: matches the stack trace in the log |

`retryable` is the one thing a status code cannot say. A 4xx means the request is wrong — fix it and
send it again. `503` means the service is — wait and resend unchanged. Anything else is a defect, and
retrying will reproduce it. The codes: `invalid-value`, `invalid-parameter`, `unknown-attribute`,
`malformed-body`, `duplicate`, `unreadable-data`, `store-failure`, `unavailable`, `unexpected`.

| status | when |
|---|---|
| `400` | unreadable body, unknown attribute, value of the wrong JSON type, unknown query parameter, a value the field cannot hold, a rule broken (range, value precision, future `recorded_at`, epoch bound, window length, one bound without the other) |
| `404` | no such path |
| `405` | the path exists, the method does not |
| `409` | the reading already exists — send a different `recorded_at`; retrying cannot help |
| `415` | the body is not `application/json` |
| `500` | stored data this build cannot read (`unreadable-data`), a failure inside the store (`store-failure`), or a defect (`unexpected`, which carries an `error_id`) |
| `503` | the store is momentarily unreachable; `retryable` is `true` |

The same shape covers failures raised before the controller runs, because the advice extends
`ResponseEntityExceptionHandler`: a `405` is still a `405` and still classified, rather than becoming
the unlabelled `500` a catch-all alone would produce. Nothing about an outage is guessed: there is no
`Retry-After`, because the length of a failure we do not control cannot be known here.

## Design

### Layers

```
measurement ──> controller ──> Store interface ──> H2Store ──> JDBC
                (HTTP, JSON,      (readings in,     (SQL,
                 validation)       aggregates out)   classification)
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
```

### Notes

- **One store interface, one implementation.** `Store` owns add/latest/aggregate/find, `H2Store` is chosen
  by `store.type`. The SQL is ANSI enough to move to Postgres or a time-series database without
  touching the controller.
- **A store failure says what it is.** Three exceptions leave the interface: `TransientException`
  (retry may work, 503), `CorruptDataException` (a stored value will not read back as what it claims,
  500 `unreadable-data`), and `FailureException` (the store could not do the work for a reason no
  retry fixes — a rejected statement, a schema mismatch — 500 `store-failure`). A broken query is not
  reported as damaged rows.
- **Every read is indexed.** The unique constraint leads with `sensor_id`, so it cannot serve the two
  reads that filter on time alone: a range scan for an aggregate, and `MAX(recorded_at)` for the
  default window. The schema adds an index on `recorded_at` for both.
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
| `MeasurementControllerTests` | the days a query gets: each default, one and thirty days, and the inclusive ends | none |
| `MeasurementTests` | the bounds of every metric, inclusive and one step past, and the numbers themselves | none |
| `H2StoreTests` | the store on its own database: ids, duplicates, filters, the empty table, the script guards, the readings as stored, and the classification of every driver failure | H2 only |
| `OpenApiConfigurationTests` | the document customizers against hand-built documents | none |
| `StrictJsonConfigurationTests` | the mapper rules without a context: a quoted number and an epoch `recorded_at` are refused, the declared types read | none |
| `ErrorContractTests` | the error contract itself: `type`, `retryable`, `error_id`, `store-failure` against `unreadable-data`, the wording of a refused field | none |
| `MeasurementApiTests` | the HTTP plumbing: body binding, ProblemDetail shape, 409, parameter conversion, a quoted or fractional integer, a number too large for its field, an epoch where an instant belongs, an unknown query parameter | Boot |
| `AggregationApiTests` | the query's success path: filters, statistics, the readings themselves when no statistic is asked for, the echoed days, a refused time of day | Boot |
| `EmptyStoreApiTests` | a fresh deployment with no readings, where "the latest data" is today | Boot |
| `ChallengeApplicationTests` | the context boots and runs on the wall clock | Boot |
| `OpenApiDocumentTests` | boots the app, asserts the published allowed values, writes `openapi.json` | Boot |

Everything above runs in the test JVM: a web context, but no socket — `MockMvc` calls the dispatcher
directly. The classes below start the application on a random port and speak HTTP to it over a real
connection, which is the only way to reach the servlet container, the wire format, and two clients
racing one row.

| integration class | what it pins | context |
|---|---|---|
| `MeasurementHttpIntegrationTests` | recording and refusing readings over HTTP, and two concurrent writes of one reading resolving to a single winner | Boot + port |
| `AggregationHttpIntegrationTests` | the seeded fixture as a client receives it: 24 pairs, the chosen day, four statistics, the readings themselves, the last millisecond of a day | Boot + port |
| `ServletContainerIntegrationTests` | what the container rejects before the app sees it, and `application/problem+json` on every error | Boot + port |
| `OpenApiHttpIntegrationTests` | the document and the UI redirect as served over HTTP | Boot + port |

A rule sits with the code that owns it — the field rules on the request record, the window as a pure
function — so the tests that can run without a web context do, a web context is only paid for where
the web layer is what is under test, and a real port only where the container or the socket is.

Coverage is measured, not asserted: line 454 of 457 (99.3%), the three uncovered lines being `main()`
and one `return null` in the error advice that no input reaches; branch 219 of 247 (88.7%), where the
uncovered half of each pair is the side a request never takes. Mutation testing (`pitest`) rewrites
the bytecode and checks the suite notices: **222 mutants, 222 killed**, with none surviving or left
uncovered. `.github/workflows/build.yml` runs the build on JDK 25 and fails if the regenerated
`openapi.json` differs from the committed one.

## Requirements

The brief asks for four things of a query, and each is answered as stated:

| requirement | implementation |
|---|---|
| "One or more (or all sensors) to include in results" | repeatable `sensor`; omitted or empty means all |
| "The metrics … the average value for these metrics" | repeatable `type`; `aggregation=average` for the mean the brief asks for — omitting `aggregation` returns the readings themselves |
| "The statistic for the metric: min, max, sum or average" | repeatable `aggregation`, one row per statistic |
| "A date range (between one day and a month, if not specified, the latest data)" | `from` and `to` as UTC days, 1–30 inclusive; neither means the day of the newest reading |

Ingest is one reading per request with a server-assigned id. Three choices the brief leaves open are
decided here and documented above: both bounds or neither, a blank `type`/`aggregation` is a `400`,
and days are UTC.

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

