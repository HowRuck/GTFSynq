-- Make the materialized latest-stop row time-aware.
--
-- The row was derived against now() only when a trip update was written. Deduplication drops
-- unchanged updates before they reach the database, so a trip whose feed keeps publishing a
-- stable prediction never had its row rebuilt and its marker stayed frozen on the stop reached at
-- the last write - or never appeared at all while its first stop was still in the future.
--
-- stop_sequence becomes nullable so a trip whose first stop has not been reached yet can still
-- carry a cursor row. next_stop_time is the event time of the next stop that can change what the
-- reached stop is, or infinity when no later stop remains. The store-app advancer selects rows
-- whose next_stop_time has passed and rebuilds them, advancing the marker without waiting for a
-- feed write.
--
-- The next_stop_time default is infinity for rows that existed before the cursor was introduced;
-- the following backfill migration recomputes them and adds rows for hot trips that had not
-- reached a stop yet.
--
-- Lock level: dropping NOT NULL and adding a column with a constant default are metadata-only
-- changes in PostgreSQL (no table rewrite), so this is safe inside Flyway's transaction.
-- Rollback: delete rows with stop_sequence IS NULL, then ALTER TABLE ... DROP COLUMN
-- next_stop_time and SET NOT NULL on stop_sequence.
ALTER TABLE rt_trip_latest_stop
    ALTER COLUMN stop_sequence DROP NOT NULL,
    ADD COLUMN IF NOT EXISTS next_stop_time TIMESTAMPTZ NOT NULL DEFAULT 'infinity'::timestamptz;
