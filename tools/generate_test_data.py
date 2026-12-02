#!/usr/bin/env python3
"""Regenerate src/main/resources/store/impl/h2/test_data.sql from real observations.

Thirty days of hourly readings for eight metrics at three sites, fetched from Open-Meteo once, here, at
generation time; the committed file is the fixture and the build reads it, never the network.

    python3 tools/generate_test_data.py > src/main/resources/store/impl/h2/test_data.sql

The window is the 30 whole UTC days ending ARCHIVE_LAG_DAYS before the day the script runs, because the
archive lags the present. Timestamps are emitted relative to CURRENT_TIMESTAMP in SQL, so the newest
reading is always the last whole hour before the boot: the observations are real, their calendar is
relabelled onto the boot. The span reaches a little past the widest window a query may ask for, so a
query can be shown to exclude what lies outside it.

Sources, both free and without a key:
  ERA5 archive   https://archive-api.open-meteo.com/v1/archive   temperature, humidity, pressure, wind
                                                                 speed and direction, precipitation,
                                                                 cloud cover
  forecast model https://historical-forecast-api.open-meteo.com/v1/forecast   visibility, which the
                                                                 ERA5 archive has no field for

Weather data by Open-Meteo.com (CC BY 4.0). Every metric is used in the unit the API returns, except
visibility: it arrives in metres and is published as a percentage of a 20 km sky
(VISIBILITY_CEILING_M), clamped at 100.

Values are never invented: a metric the source cannot answer for is a failed generation, not a gap
filled with a model. Regenerating later fetches a later window, so the file changes; the checked-in copy
is the fixture the tests run against.
"""

import datetime
import json
import urllib.request

HOURS = 24 * 30
ARCHIVE_LAG_DAYS = 6

SITES = [(1, "Dublin", 53.3498, -6.2603),
         (2, "Sao Paulo", -23.5505, -46.6333),
         (3, "Minneapolis", 44.9778, -93.2650)]

ARCHIVE_URL = "https://archive-api.open-meteo.com/v1/archive"
FORECAST_URL = "https://historical-forecast-api.open-meteo.com/v1/forecast"

# published metric -> the Open-Meteo hourly variable it is, and the host that serves it
VARIABLES = {
    "temperature": ("temperature_2m", ARCHIVE_URL),
    "humidity": ("relative_humidity_2m", ARCHIVE_URL),
    "pressure": ("surface_pressure", ARCHIVE_URL),
    "wind_speed": ("wind_speed_10m", ARCHIVE_URL),
    "wind_direction": ("wind_direction_10m", ARCHIVE_URL),
    "precipitation": ("precipitation", ARCHIVE_URL),
    "clouds": ("cloud_cover", ARCHIVE_URL),
    "visibility": ("visibility", FORECAST_URL),
}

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
    "visibility": (0.0, 100.0),
}

VISIBILITY_CEILING_M = 20000.0


def fetch(url, lat, lon, start, end, variable):
    query = ("%s?latitude=%s&longitude=%s&start_date=%s&end_date=%s&hourly=%s"
             "&wind_speed_unit=kmh&timezone=UTC" % (url, lat, lon, start, end, variable))
    with urllib.request.urlopen(query, timeout=120) as response:
        return json.load(response)["hourly"]


def series(name, lat, lon, start, end, metric):
    """One value per hour, oldest first, for one site and one metric, checked against the bounds."""
    variable, url = VARIABLES[metric]
    hours = fetch(url, lat, lon, start, end, variable)
    if len(hours["time"]) != HOURS:
        raise SystemExit("%s %s: expected %d hours from %s, got %d"
                         % (name, metric, HOURS, url, len(hours["time"])))

    values = hours[variable]
    missing = sum(1 for value in values if value is None)
    if missing:
        raise SystemExit("%s %s: %d hours have no observation; regenerate for a window the source "
                         "covers in full" % (name, metric, missing))

    if metric == "visibility":  # metres to a percentage of a clear sky, as Measurement.Of publishes it
        values = [min(100.0, metres / VISIBILITY_CEILING_M * 100.0) for metres in values]

    low, high = BOUNDS[metric]
    for hour, value in enumerate(values):
        if not low <= value <= high:
            raise SystemExit("%s %s at %s: %r is outside the bounds %r this metric allows"
                             % (name, metric, hours["time"][hour], value, (low, high)))
    return [round(value, 6) for value in values]


def main():
    end = datetime.date.today() - datetime.timedelta(days=ARCHIVE_LAG_DAYS)
    start = end - datetime.timedelta(days=HOURS // 24 - 1)

    print("-- %d days, hourly, one row per (city, hour, metric): Dublin sensor 1, Sao Paulo 2,"
          % (HOURS // 24))
    print("-- Minneapolis 3. Observations from Open-Meteo.com (CC BY 4.0): the ERA5 archive for seven")
    print("-- metrics and the historical forecast for visibility, fetched by tools/generate_test_data.py")
    print("-- for %s to %s. recorded_at is relative to CURRENT_TIMESTAMP, so the newest" % (start, end))
    print("-- reading is the last whole hour before the boot, and the span reaches a little past the")
    print("-- widest window a query may ask for. visibility is metres scaled at 20 km = 100 %, clamped.")
    for metric in VARIABLES:
        for sensor, name, lat, lon in SITES:
            values = series(name, lat, lon, start, end, metric)
            print("INSERT INTO measurement (recorded_at, sensor_id, measurement_value, of) VALUES")
            rows = [
                "  (DATE_TRUNC('HOUR', DATEADD('HOUR', %d, CURRENT_TIMESTAMP)), %d, %.6f, '%s')"
                % (hour - HOURS, sensor, value, metric)
                for hour, value in enumerate(values)
            ]
            print(",\n".join(rows) + ";")


if __name__ == "__main__":
    main()
