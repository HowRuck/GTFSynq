package org.example.gtfsynq.api.dto;

/// One retained validation sample of a static ingestion run's validation, as capped by the
/// validator: the file, CSV line, field, message, rule type and severity of a finding.
public record ValidationSampleDto(String file, long line, String field, String message, String type, String severity) {}
