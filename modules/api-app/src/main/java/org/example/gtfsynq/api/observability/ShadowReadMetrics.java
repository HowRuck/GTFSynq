package org.example.gtfsynq.api.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.example.gtfsynq.api.backend.Backend;

/// Metrics for the A/B shadow reads (docs/clickhouse-evaluation.md): every API query runs on
/// both backends, the selected one is returned and the other is tracked here.
///
/// Meter names keep the repo's dot style and flow into VictoriaMetrics through the OTLP
/// pipeline like every other meter. Histogram buckets are enabled so dashboards can compute
/// percentiles with histogram_quantile().
///
/// - {@code gtfs.api.shadow.duration} timer, tags {@code backend}, {@code method},
///   {@code outcome} (success|error): the shadow query's own wall-clock duration, so both
///   backends can be compared under the identical request load.
/// - {@code gtfs.api.shadow.mismatch} counter, tag {@code method}: the two backends returned
///   different results for the same request (result comparison is config-gated).
/// - {@code gtfs.api.shadow.errors} counter, tags {@code backend}, {@code method}: the shadow
///   query failed; the primary answer was still returned.
@ApplicationScoped
public class ShadowReadMetrics {

    private final MeterRegistry registry;

    @Inject
    public ShadowReadMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordDuration(Backend backend, String method, long nanos, String outcome) {
        Timer.builder("gtfs.api.shadow.duration")
                .description("Duration of the non-returned (shadow) backend query of an A/B request")
                .tags(
                        "backend", backend.name().toLowerCase(Locale.ROOT),
                        "method", method,
                        "outcome", outcome)
                .publishPercentileHistogram()
                .register(registry)
                .record(nanos, TimeUnit.NANOSECONDS);
    }

    public void recordMismatch(String method) {
        Counter.builder("gtfs.api.shadow.mismatch")
                .description("A/B shadow read returned a different result than the primary backend")
                .tag("method", method)
                .register(registry)
                .increment();
    }

    public void recordError(Backend backend, String method) {
        Counter.builder("gtfs.api.shadow.errors")
                .description("A/B shadow query failed; the primary backend answer was returned")
                .tags("backend", backend.name().toLowerCase(Locale.ROOT), "method", method)
                .register(registry)
                .increment();
    }
}
