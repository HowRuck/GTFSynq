package org.example.gtfsynq.shared.validation;

/// Severity of a validation finding.
///
/// An {@link #ERROR} is a rule the feed violates: the row is skipped or the archive rejected.
/// A {@link #WARNING} is advisory — the operator is informed but nothing is dropped.
public enum ValidationSeverity {
    ERROR,
    WARNING
}
