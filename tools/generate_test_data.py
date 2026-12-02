#!/usr/bin/env python3
"""Regenerate src/main/resources/store/impl/h2/test_data.sql from real observations.

Twenty-four sensors, each carrying one metric for thirty days from its own location. Nothing in the
model relates one sensor to another, so a metric is not required to come from the same place, or the
same source, or at the same times as the others: four metrics come from a gridded reanalysis and four
from airport surface reports, and the series differ in coverage and precision because the sources do.

    python3 tools/generate_test_data.py > src/main/resources/store/impl/h2/test_data.sql

The window is the 30 whole UTC days ending ARCHIVE_LAG_DAYS before the day the script runs, because the
archives lag the present. Timestamps are emitted relative to CURRENT_TIMESTAMP in SQL, so the newest
reading is always the last whole hour before the boot: the observations are real, their calendar is
relabelled onto the boot. The span reaches a little past the widest window a query may ask for.

Sources, both free and without a key:

  ERA5 archive   https://archive-api.open-meteo.com/v1/archive
                 temperature, humidity, surface pressure and cloud cover, at the coordinates of a point
                 in open country or open sea. Complete: one value per hour.

  Airport METAR  https://mesonet.agron.iastate.edu/cgi-bin/request/asos.py  (Iowa Environmental Mesonet)
                 wind speed, wind direction, precipitation and visibility, as reported by a station at
                 an airport. Incomplete: a station that did not report, or reported a field as missing,
                 has no reading for that hour, and the fixture has none either.

Weather data by Open-Meteo.com (CC BY 4.0); METAR observations from NOAA, served by the IEM.

Units and conversions, all exact except the last:
  temperature   °C    as returned
  humidity      %     as returned
  pressure      hPa   as returned, and surface pressure: a station at altitude reads below sea level
  clouds        %     as returned
  wind speed    kph   knots x 1.852
  wind dir      deg   as reported; absent when the wind was calm and the direction undefined
  precipitation mm/hr inches x 25.4. A dry hour the station reported as 0.00 is a reading of 0, and so
                      is a trace ("T", below 0.01 in): the station watched and found no measurable
                      rain, so the answer to "how much rain" is none, not an absence. Only the United
                      States stations publish the hourly precipitation group, so the three
                      precipitation sensors are US airports: elsewhere the archive holds 0.00 for
                      every hour, which is not an observation and is not used here
  visibility    m     statute miles x 1609.344, rounded to whole metres and capped at 9999: the
                      ICAO code reports four digits of whole metres, and 9999 means "10 km or more",
                      so a taller value is the ceiling rather than a measurement

Values are never invented or interpolated: an hour either has its observation or it has no row, and a
value outside the bounds Measurement.Of records fails the generation. Regenerating later fetches a
later window, so the file changes; the checked-in copy is the fixture the tests run against.
"""

import datetime
import json
import sys
import time
import urllib.request

HOURS = 24 * 30
ARCHIVE_LAG_DAYS = 6

ARCHIVE_URL = "https://archive-api.open-meteo.com/v1/archive"
METAR_URL = "https://mesonet.agron.iastate.edu/cgi-bin/request/asos.py"

# sensor, metric, place, variable, latitude, longitude
ERA5 = [
    (1, "temperature", "Alert, Nunavut", "temperature_2m", 82.5018, -62.3481),
    (2, "temperature", "Singapore", "temperature_2m", 1.3521, 103.8198),
    (3, "temperature", "Alice Springs", "temperature_2m", -23.6980, 133.8807),
    (4, "pressure", "La Paz", "surface_pressure", -16.5000, -68.1500),
    (5, "pressure", "Reykjavik", "surface_pressure", 64.1466, -21.9426),
    (6, "pressure", "Lhasa", "surface_pressure", 29.6520, 91.1721),
    (7, "humidity", "Atacama Desert", "relative_humidity_2m", -23.4500, -69.3000),
    (8, "humidity", "Shillong", "relative_humidity_2m", 25.5788, 91.8933),
    (9, "humidity", "Death Valley", "relative_humidity_2m", 36.5323, -116.9325),
    (19, "clouds", "ITCZ, Pacific", "cloud_cover", 5.0000, -150.0000),
    (20, "clouds", "Sahara", "cloud_cover", 23.0000, 10.0000),
    (21, "clouds", "Seattle", "cloud_cover", 47.6062, -122.3321),
]

# sensor, metric, place, station, field, factor to the published unit
METAR = [
    (10, "wind_speed", "Wellington", "NZWN", "sknt", 1.852),
    (11, "wind_speed", "Singapore", "WSSS", "sknt", 1.852),
    (12, "wind_speed", "Anchorage", "PANC", "sknt", 1.852),
    (13, "wind_direction", "Moscow", "UUEE", "drct", 1.0),
    (14, "wind_direction", "Sydney", "YSSY", "drct", 1.0),
    (15, "wind_direction", "Cape Town", "FACT", "drct", 1.0),
    (16, "precipitation", "Seattle", "KSEA", "p01i", 25.4),
    (17, "precipitation", "Miami", "KMIA", "p01i", 25.4),
    (18, "precipitation", "Denver", "KDEN", "p01i", 25.4),
    (22, "visibility", "Denver", "KDEN", "vsby", 1609.344),
    (23, "visibility", "Anchorage", "PANC", "vsby", 1609.344),
    (24, "visibility", "Los Angeles", "KLAX", "vsby", 1609.344),
]

# The bounds Measurement.Of records, in the unit published here, so a fetched value the API itself would
# refuse fails the generation instead of entering the fixture.
BOUNDS = {
    "temperature": (-89.2, 54.0),
    "humidity": (0.0, 100.0),
    "pressure": (330.0, 1083.8),
    "wind_speed": (0.0, 407.0),
    "wind_direction": (0.0, 360.0),
    "precipitation": (0.0, 1872.0),
    "clouds": (0.0, 100.0),
    "visibility": (0.0, 9999.0),
}

MISSING = ("M", "")

# Metrics the source hands back as a code rather than a measurement: whole units, and a ceiling that
# means "at least this much". 9999 is the ICAO visibility code for 10 km or more.
WHOLE = {"visibility": 9999.0}


def fetch(url, attempts=6):
    """The source throttles bursts and drops connections, so a retry beats failing the generation."""
    for attempt in range(attempts):
        try:
            with urllib.request.urlopen(url, timeout=180) as response:
                return response.read().decode()
        except urllib.error.HTTPError as error:
            if error.code != 429 or attempt == attempts - 1:
                raise
        except OSError:
            if attempt == attempts - 1:
                raise
        sys.stderr.write("the source did not answer, retrying in 20s\n")
        time.sleep(20)


def era5(place, variable, latitude, longitude, start, end):
    """One value per hour, oldest first, or a refusal: a gridded source has no gaps to explain away."""
    query = ("%s?latitude=%s&longitude=%s&start_date=%s&end_date=%s&hourly=%s&timezone=UTC"
             % (ARCHIVE_URL, latitude, longitude, start, end, variable))
    hours = json.loads(fetch(query))["hourly"]

    if len(hours["time"]) != HOURS:
        raise SystemExit("%s: expected %d hours from %s, got %d"
                         % (place, HOURS, ARCHIVE_URL, len(hours["time"])))
    if any(value is None for value in hours[variable]):
        raise SystemExit("%s: %d hours have no value in the reanalysis"
                         % (place, sum(1 for v in hours[variable] if v is None)))
    return list(enumerate(hours[variable]))


def metar(place, station, field, factor, start, end, metric):
    """The hours this station actually reported, oldest first, as (hour offset, value)."""
    exclusive = end + datetime.timedelta(days=1)  # the archive's day2 is exclusive
    query = ("%s?station=%s&data=%s&year1=%d&month1=%d&day1=%d&year2=%d&month2=%d&day2=%d"
             "&tz=Etc/UTC&format=onlycomma&latlon=no&elev=no&missing=M&trace=T&direct=no"
             "&report_type=3" % (METAR_URL, station, field,
                                 start.year, start.month, start.day,
                                 exclusive.year, exclusive.month, exclusive.day))
    time.sleep(3)  # the METAR archive throttles bursts of requests
    text = fetch(query)

    lines = text.strip().splitlines()
    if not lines:
        raise SystemExit("%s (%s): no response from %s" % (place, station, METAR_URL))
    header = lines[0].split(",")
    midnight = datetime.datetime.combine(start, datetime.time())
    rows = []
    for line in lines[1:]:
        values = dict(zip(header, line.split(",")))
        if values[field] in MISSING or values["valid"] in MISSING:
            continue  # the station did not report: no reading at all, which is not a reading of zero
        try:
            reported = float(values[field])
        except ValueError:
            if values[field] != "T":
                continue  # an unrecognised flag carries no amount
            # "T" is a trace: the station looked and found no measurable rain, so the amount is 0.
            # A caller asking how much rain fell gets a number; a gap would say "unknown"
            reported = 0.0
        offset = int((datetime.datetime.strptime(values["valid"], "%Y-%m-%d %H:%M") - midnight)
                     .total_seconds() // 3600)
        if 0 <= offset < HOURS:
            value = reported * factor
            if metric in WHOLE:
                value = min(WHOLE[metric], float(round(value)))
            rows.append((offset, value))
    if not rows:
        raise SystemExit("%s (%s): %s has no readings in %s to %s" % (place, station, field, start, end))
    return rows


def emit(sensor, metric, place, source, hours):
    """One INSERT per series, oldest first, with the reading's own hour offset from the boot."""
    low, high = BOUNDS[metric]
    for offset, value in hours:
        if not low <= value <= high:
            raise SystemExit("sensor %d %s (%s) at hour %d: %r is outside the bounds %r this metric "
                             "allows" % (sensor, metric, place, offset, value, (low, high)))

    print("-- sensor %d: %s at %s, from %s, %d readings" % (sensor, metric, place, source, len(hours)))
    print("INSERT INTO measurement (recorded_at, sensor_id, measurement_value, of) VALUES")
    print(",\n".join(
        "  (DATE_TRUNC('HOUR', DATEADD('HOUR', %d, CURRENT_TIMESTAMP)), %d, %.6f, '%s')"
        % (offset - HOURS, sensor, round(value, 6), metric) for offset, value in hours) + ";")
    return len(hours)


def main():
    end = datetime.date.today() - datetime.timedelta(days=ARCHIVE_LAG_DAYS)
    start = end - datetime.timedelta(days=HOURS // 24 - 1)

    print("-- %d sensors, one metric each, for the %d whole UTC days to the newest reading before the"
          % (len(ERA5) + len(METAR), HOURS // 24))
    print("-- boot: %s to %s. Fetched by tools/generate_test_data.py from Open-Meteo's ERA5 archive"
          % (start, end))
    print("-- (temperature, humidity, pressure, clouds) and from NOAA surface reports served by the Iowa")
    print("-- Environmental Mesonet (wind, precipitation, visibility). Each sensor is one place and none")
    print("-- is related to another; recorded_at is relative to CURRENT_TIMESTAMP, so the newest reading")
    print("-- is the last whole hour before the boot. visibility is whole metres, 9999 = 10 km or more.")
    print("-- An hour a station did not report has no row: the gaps are real, not filled.")

    total = 0
    for sensor, metric, place, variable, latitude, longitude in ERA5:
        total += emit(sensor, metric, place, "ERA5",
                      era5(place, variable, latitude, longitude, start, end))
        sys.stderr.write("sensor %d %s ok\n" % (sensor, metric))
    for sensor, metric, place, station, field, factor in METAR:
        total += emit(sensor, metric, place, "METAR",
                      metar(place, station, field, factor, start, end, metric))
        sys.stderr.write("sensor %d %s ok\n" % (sensor, metric))

    print("-- %d readings over %d series." % (total, len(ERA5) + len(METAR)))


if __name__ == "__main__":
    main()
