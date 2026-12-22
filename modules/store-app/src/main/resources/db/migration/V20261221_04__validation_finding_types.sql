-- Finding type and severity for each retained validation sample, so the console can
-- filter the validation detail grid by rule category and by error vs warning.
-- Also tracks the advisory warning count on the run row, alongside violations.
--
-- severity uses a PostgreSQL enum (two stable values, matching the static_ingestion_stage
-- pattern). type stays TEXT: its values come from YAVI message keys and ValidationTypes
-- constants, and new validators would each need an enum migration.
ALTER TABLE static_ingestion_runs
    ADD COLUMN warnings BIGINT;

CREATE TYPE validation_severity AS ENUM ('ERROR', 'WARNING');

ALTER TABLE static_ingestion_violations
    ADD COLUMN type     TEXT NOT NULL DEFAULT '',
    ADD COLUMN severity validation_severity NOT NULL DEFAULT 'ERROR';
