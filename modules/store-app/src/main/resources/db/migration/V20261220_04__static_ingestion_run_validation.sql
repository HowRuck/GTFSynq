-- Validation detail of a static ingestion run: how many violations and skipped rows the
-- validator counted, and the retained per-file samples (capped by the validator), so the
-- console can show why a run was accepted with skips or rejected.
ALTER TABLE static_ingestion_runs
    ADD COLUMN violations BIGINT,
    ADD COLUMN skipped_rows BIGINT;

CREATE TABLE static_ingestion_violations (
    violation_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id  BIGINT NOT NULL REFERENCES static_ingestion_runs (run_id) ON DELETE CASCADE,
    file    TEXT   NOT NULL,
    line    BIGINT NOT NULL,
    field   TEXT   NOT NULL,
    message TEXT   NOT NULL
);

CREATE INDEX static_ingestion_violations_run
    ON static_ingestion_violations (run_id);
