Metrics Service


## Requirements

### Application Requirements: 

"Imagine that we are building a service that receives weather data from various sensors that report metrics such as temperature, humidity, wind speed, etc."

**Interpretation**:

A service with an endpoint for accepting single metrics for currently reported weather conditions from sensors. The 'etc' implies potential additional, unspecified metrics, but this implementation will include those specified and a few extra to demonstrate where this is adaptable.

---

**Requirement**:

"The application can receive new metric values as the weather changes around the sensor via an API call."

**Interpretation**:

Recept of events is passive, in that the service does not actively schedule or poll for events. Events are input via API. Events are centered on a specific sensor.

---
*Requirement**:


"The application must allow querying sensor data. A query should define:"

Req:

"One or more (or all sensors) to include in results."

Intp:

A query must either identify the sensors to return data for, or, if absent, return data for all sensors

Req:

"The metrics (e.g. temperature and humidity); the application should return the average value for these metrics."

Intp:

An average for each metric type, by sensor, should be returned. This requires a date/time range and a likely default.

Req:

"The statistic for the metric: min, max, sum or average."

Intp:

This confuses the previous requirement, and may need a separate interpretations, as in provide options for aggregations only for a specific sensor or a time range or both.

Req:

"A date range
(between one day and a month, if not specified, the latest data should be
queried)."

Intp:

Date, bounded by one day (24 hours) and one month (30 days), or the latest data. Again, ambiguity in that any aggregations cannot be applied to a single metric point

Req:

"Example query: Give me the average temperature and humidity for sensor 1 in
the last week."

Intp:

sensor is identified by numeric ID

query = AVG([TEMP, HUMID] for SENSOR [1] FROM TODAY -7 TO NOW)

---

### Technical Requirements

**Requiremet**:

"This application should be a REST API (no UI needed)."

**Interpretation**:

REST, meaning GET for queries, POST for  data input, no DELETE, PATCH, PUT etc needed.

**Requirement**:

"The programming language should preferably be Java, JavaScript/TypeScript or Python. There are no other restrictions on libraries or technologies."

**Interpretation**:

We are going to go with Java in this case, use H2 as the backing DB for lack of a solid embeddable time series db, but use an abstraction layer to simplify swapping out a different persistence layer later. Some SpringBoot will also be employed, along with SLF4J, some metrics gathering

**Requirement**:

The source code must be shared in a public repository: GitHub, Bitbucket, etc. (Please make the repository name a random string and avoid references to Genesys to prevent others copying your code in the future.)

**Interpretation**:

To be available on a branch in my github under cyrusjk/spruce-harbor-catches-twelve-lanterns

**Requirement**:

"The application data must be persisted in some kind of database/storage."

**Interpretation**:

As stated above, data will be stored in a H2 in-memory DB, loaded with test data on startup to avoid corruption of a disk-persistent store.

**Requirement**:

"Include input validation and exception handling, as and where you find necessary."

**Interpretation**:

Don't crash on faulty, bad, or malicious input, log errors and warnings appropriately, return HTTP codes as appropriate. 

---

### Other Notes

**Requirement**:

Naturally, StackOverflow and coding assistants like ChatGPT exist. While we cannot
prevent you from using these, we expect that you fully own any code you submit and
can talk to it comprehensively in a follow-up interview. In your day-today work, knowing
your dependencies and the rationale of design decisions is crucial, and we expect the
same of you in your coding challenge. If using any AI coding assistants please ask it to
provide a summary of your prompts and add the file to the repo.

**Interpretation**:

AI will be used here for advisory and summary work, but the code will be owned by me. 

**Requirement**:

"We do not expect you to spend more than a few hours on this challenge. Consider this a
proof of concept. Not everything has to be perfect. If you don&#39;t have time to finish
everything, please explain which parts are incomplete."

**Interpretation**:

I have the time and I'd like to be thorough enough to cover the important points.

**Requirement**:

"Documentation is nice to have but not required."

**Interpretation**:

Tough, doing it anyway

**Requirement**:

"Implement unit/integration testing as you find necessary while building the application.
We don&#39;t expect complete test coverage."

**Interpretation**:

Create a full test suite using JUnit and mutation tests, as well as integration tests against the API. Use AI to work through integration test scenarios and edge cases

**Requirement**:

Include instructions on how to run, or anything that we should note on your approach in
a README file.

**Interpretation**:

Full README plus scripting to start the app and load the DB with the test data, preferrable in a platform-agnostic way like a gradle command


# Plan

* Spring Boot app leveraging Spring supports where practical (config, IoT, REST via MVC, H2 JDBC)
* Lombok to simplify logging
* Interface for persistence allowing multiple potential impls, as in a larger, centralized TSDB
* API ONLY supports what is in the requirements; control of sensors, metric types are within the implementation and test data. There is no API for managing these.
* Use HTTP verbs of POST to submit data in JSON. GET using query URIs. No other requirements have been specified.
* HTTP response codes as appropriate(200 on GET if found, 404 if not, 4xx if badly formed, missing data, invalid data, etc. 5xx as a catch-all, but should strive to never return that under reasonable circumstances)
* INFO, WARN, ERROR Logs for startup, shutdown, and any anomalous behavior. DEBUG for basic debugging. No TRACE level logs at this point.
* JUnit and Mutation testing, push to 100% coverage. Integration tests for the API
* model the business objects and annotate for persistence and REST
* There is NO authentication or authorization. No users, so no attribution or access contol
* Sensor measurements will be in SI as much as possible, and there are no means to map or convert from one scale to another for a given measurement
