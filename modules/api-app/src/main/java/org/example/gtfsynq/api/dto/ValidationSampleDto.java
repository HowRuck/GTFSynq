package org.example.gtfsynq.api.dto;

/// One retained violation sample of a static ingestion run's validation, as capped by the
/// validator: the file, CSV line, field and message of a row that failed a check.
public record ValidationSampleDto(String file, long line, String field, String message) {}
