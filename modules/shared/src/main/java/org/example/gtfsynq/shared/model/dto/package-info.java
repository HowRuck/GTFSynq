/// Feed-scoped DTOs passed between the ingest, store and query layers. Fields a feed may omit are
/// annotated `@Nullable`; list components are non-null and defensively copied.
@NullMarked
package org.example.gtfsynq.shared.model.dto;

import org.jspecify.annotations.NullMarked;
