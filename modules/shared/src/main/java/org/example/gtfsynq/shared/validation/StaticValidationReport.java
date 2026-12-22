package org.example.gtfsynq.shared.validation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/// Bounded validation outcome for one static archive.
///
/// Violation details are capped per file ({@link #MAX_VIOLATIONS_PER_FILE}) so a corrupt {@code
/// stop_times.txt} cannot exhaust memory; counts beyond the cap are retained as {@link
/// FileOutcome#droppedViolations}. Files are keyed by their GTFS name and sorted, so a report reads
/// the same way twice and can be logged or diffed directly.
///
/// {@link FileOutcome#complete} is {@code false} when a check could not run to the end — a
/// truncated id index, or a stop-sequence check that hit its tracking cap. An incomplete file is not
/// evidence of a valid one.
///
/// Row-level problems — a bad cell, a dangling reference, a duplicate key — do not have to reject
/// the archive: within the caller's tolerance their rows are *skipped* instead, and {@link
/// #skippedLines()} hands the line numbers to the archive reader so the load drops exactly the rows
/// validation counted. File-level problems — a missing file or column, an unreadable CSV — and
/// decreasing stop sequences always reject the archive and never appear as skips.
///
/// Each finding carries a {@link ValidationSeverity} and a type string (see {@link ValidationTypes}
/// and the YAVI message keys). {@link ValidationSeverity#WARNING} findings are advisory: they are
/// retained as samples and counted separately, but never affect {@link #valid()}.
public record StaticValidationReport(
        boolean valid,
        Map<String, FileOutcome> files,
        long rowsChecked,
        long violations,
        long warnings,
        long skippedRows,
        Map<String, Set<Long>> skippedLines) {

    /// Maximum retained violation details per file; further violations are counted only.
    public static final int MAX_VIOLATIONS_PER_FILE = 100;

    /// Copies the files into a sorted, unmodifiable map so the report cannot be changed by either
    /// side and always reads in the same order; the skipped line sets are copied as well.
    public StaticValidationReport {
        // unmodifiableSortedMap rather than unmodifiableMap keeps the sorted contract visible to
        // callers instead of leaving a plain Map that merely happens to be ordered.
        files = Collections.unmodifiableSortedMap(new TreeMap<>(files));
        var lines = new TreeMap<String, Set<Long>>();
        skippedLines.forEach((file, set) -> lines.put(file, Set.copyOf(set)));
        skippedLines = Collections.unmodifiableSortedMap(lines);
    }

    public record Violation(
            String file, long line, String field, String message, String type, ValidationSeverity severity) {}

    public record FileOutcome(
            boolean present,
            long rows,
            long violations,
            long warnings,
            long droppedViolations,
            List<Violation> samples,
            boolean complete) {

        /// Copies the samples so a caller cannot change the outcome through its list.
        public FileOutcome {
            samples = List.copyOf(samples);
        }
    }

    static final class FileAccumulator {
        private final int maxRecordedSkips;

        boolean present;
        long rows;
        long violations;
        long warnings;
        long rowViolations;
        long skippedRows;
        boolean complete = true;
        final List<Violation> samples = new ArrayList<>();
        final Set<Long> skippedLines = new HashSet<>();

        FileAccumulator(int maxRecordedSkips) {
            this.maxRecordedSkips = maxRecordedSkips;
        }

        /// A file-level problem: always rejects the archive, whatever the skip tolerance.
        void add(GtfsStaticFile file, long line, String type, String message) {
            add(file, line, file.fileName(), type, message);
        }

        void add(GtfsStaticFile file, long line, String field, String type, String message) {
            add(file, line, field, type, message, ValidationSeverity.ERROR);
        }

        void add(
                GtfsStaticFile file,
                long line,
                String field,
                String type,
                String message,
                ValidationSeverity severity) {
            if (severity == ValidationSeverity.WARNING) {
                warnings++;
            } else {
                violations++;
            }
            if (samples.size() < MAX_VIOLATIONS_PER_FILE) {
                samples.add(new Violation(file.fileName(), line, field, message, type, severity));
            }
        }

        /// A row-level problem: counted like any violation, but its row may be skipped instead of
        /// rejecting the archive.
        void addRow(GtfsStaticFile file, long line, String field, String type, String message) {
            add(file, line, field, type, message, ValidationSeverity.ERROR);
            rowViolations++;
        }

        /// An advisory finding: retained as a sample and counted as a warning, but never rejects
        /// the archive or skips a row.
        void addWarning(GtfsStaticFile file, long line, String field, String type, String message) {
            add(file, line, field, type, message, ValidationSeverity.WARNING);
        }

        /// Marks one row as skipped. The validator's row handlers call this at most once per row
        /// and return immediately afterwards; the line is recorded while under the cap, and an
        /// accepted archive never exceeds the cap, so its line set is complete.
        void skipRow(long line) {
            skippedRows++;
            if (skippedLines.size() < maxRecordedSkips) {
                skippedLines.add(line);
            }
        }

        FileOutcome outcome() {
            return new FileOutcome(present, rows, violations, warnings, violations - samples.size(), samples, complete);
        }
    }

    ///
    /// @param maxSkippedRows how many skipped rows still accept the archive; 0 is strict
    static StaticValidationReport of(Map<String, FileAccumulator> accumulators, long rowsChecked, int maxSkippedRows) {
        var files = new TreeMap<String, FileOutcome>();
        var skippedLines = new TreeMap<String, Set<Long>>();
        var violations = 0L;
        var warnings = 0L;
        var rowViolations = 0L;
        var skippedRows = 0L;
        for (var entry : accumulators.entrySet()) {
            var accumulator = entry.getValue();
            files.put(entry.getKey(), accumulator.outcome());
            violations += accumulator.violations;
            warnings += accumulator.warnings;
            rowViolations += accumulator.rowViolations;
            skippedRows += accumulator.skippedRows;
            if (!accumulator.skippedLines.isEmpty()) {
                skippedLines.put(entry.getKey(), accumulator.skippedLines);
            }
        }
        // File-level problems always reject; row-level ones reject only beyond the tolerance.
        // Warnings never affect validity.
        var valid = violations == rowViolations && skippedRows <= maxSkippedRows;
        return new StaticValidationReport(valid, files, rowsChecked, violations, warnings, skippedRows, skippedLines);
    }
}
