CREATE TABLE measurement (
  id INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  recorded_at TIMESTAMP WITH TIME ZONE NOT NULL,
  -- no foreign key: a sensor is only a number, and any value >= 0 is accepted
  sensor_id INTEGER NOT NULL,
  -- one column holds every metric, so its scale is the finest any of them needs: six places is
  -- coordinate-grade (0.11 m at the equator) and finer than any of the metrics can resolve
  measurement_value DECIMAL(12,6) NOT NULL,
  of VARCHAR(15) NOT NULL,
  -- uniqueness only, not a query index: a reading is the value of one metric at one instant for one
  -- sensor, and a second one is a correction -- updates are not supported, so it is rejected
  CONSTRAINT uq_measurement UNIQUE (sensor_id, recorded_at, of)
);

-- the unique constraint leads with sensor_id, so it cannot serve the two reads that filter on time
-- alone: a range scan for an aggregate, and MAX(recorded_at) for the default window
CREATE INDEX idx_measurement_recorded_at ON measurement (recorded_at);
