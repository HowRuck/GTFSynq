package org.example.gtfsynq.api.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;
import java.util.concurrent.TimeUnit;

/// Records the wall-clock duration of every {@link Timed} method as a
/// {@code gtfs.api.query.duration} timer tagged with the declaring class and method name.
///
/// Histogram buckets are enabled through {@code quarkus.micrometer.distribution.percentile-histogram}
/// in {@code application.yaml}, so the dashboards can compute percentiles with
/// {@code histogram_quantile()}.
@Interceptor
@Timed
@Priority(Interceptor.Priority.PLATFORM_BEFORE + 100)
public class TimedInterceptor {

    private final MeterRegistry registry;

    @Inject
    public TimedInterceptor(MeterRegistry registry) {
        this.registry = registry;
    }

    @AroundInvoke
    Object time(InvocationContext context) throws Exception {
        var startNanos = System.nanoTime();
        try {
            return context.proceed();
        } finally {
            var method = context.getMethod();
            Timer.builder("gtfs.api.query.duration")
                    .description("Duration of a GtfsQueryRepository method call")
                    .tags(
                            "class", method.getDeclaringClass().getSimpleName(),
                            "method", method.getName())
                    .publishPercentileHistogram()
                    .register(registry)
                    .record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
        }
    }
}
