package org.example.gtfsynq.shared.validation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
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
public record StaticValidationReport(boolean valid, Map<String, FileOutcome> files, long rowsChecked, long violations) {

    /// Maximum retained violation details per file; further violations are counted only.
    public static final int MAX_VIOLATIONS_PER_FILE = 100;

    /// Copies the files into a sorted, unmodifiable map so the report cannot be changed by either
    /// side and always reads in the same order.
    public StaticValidationReport {
        // unmodifiableSortedMap rather than unmodifiableMap keeps the sorted contract visible to
        // callers instead of leaving a plain Map that merely happens to be ordered.
        files = Collections.unmodifiableSortedMap(new TreeMap<>(files));
    }

    public record Violation(String file, long line, String field, String message) {}

    public record FileOutcome(
            boolean present,
            long rows,
            long violations,
            long droppedViolations,
            List<Violation> samples,
            boolean complete) {

        /// Copies the samples so a caller cannot change the outcome through its list.
        public FileOutcome {
            samples = List.copyOf(samples);
        }
    }

    static final class FileAccumulator {
        boolean present;
        long rows;
        long violations;
        boolean complete = true;
        final List<Violation> samples = new ArrayList<>();

        void add(GtfsStaticFile file, long line, String message) {
            add(file, line, file.fileName(), message);
        }

        void add(GtfsStaticFile file, long line, String field, String message) {
            violations++;
            if (samples.size() < MAX_VIOLATIONS_PER_FILE) {
                samples.add(new Violation(file.fileName(), line, field, message));
            }
        }

        FileOutcome outcome() {
            return new FileOutcome(present, rows, violations, violations - samples.size(), samples, complete);
        }
    }

    static StaticValidationReport of(Map<String, FileAccumulator> accumulators, long rowsChecked) {
        var files = new TreeMap<String, FileOutcome>();
        var violations = 0L;
        for (var entry : accumulators.entrySet()) {
            var outcome = entry.getValue().outcome();
            files.put(entry.getKey(), outcome);
            violations += outcome.violations();
        }
        return new StaticValidationReport(violations == 0, files, rowsChecked, violations);
    }
}
