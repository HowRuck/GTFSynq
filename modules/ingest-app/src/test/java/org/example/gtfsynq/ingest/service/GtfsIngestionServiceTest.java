package org.example.gtfsynq.ingest.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.scheduler.ScheduledExecution;
import io.quarkus.scheduler.Scheduler;
import io.quarkus.scheduler.Scheduler.JobDefinition;
import io.smallrye.config.SmallRyeConfigBuilder;
import jakarta.enterprise.inject.Vetoed;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.example.gtfsynq.ingest.config.FeedAuth;
import org.example.gtfsynq.ingest.config.GtfsProperties;
import org.junit.jupiter.api.Test;

class GtfsIngestionServiceTest {

    /// One recorded programmatic job: identity, interval, task and whether schedule() ran.
    private static final class JobRecord {
        String identity;
        String interval;
        Consumer<ScheduledExecution> task;
        boolean scheduled;
    }

    /// Records the feeds submitted for async processing; the returned future never completes,
    /// so a feed stays in flight until the test ends. @Vetoed: the parent class is @Singleton,
    /// which is @Inherited — without this, Arc would discover the fake as a second bean and
    /// the GtfsIngestionService constructor injection would become ambiguous.
    @Vetoed
    private static final class RecordingAsyncService extends GtfsIngestionAsyncService {

        private final List<String> calls = new ArrayList<>();

        private RecordingAsyncService() {
            super(null, null);
        }

        @Override
        public CompletableFuture<Void> processFeedUrlAsync(String feedId, String feedUrl, FeedAuth auth) {
            calls.add(feedId + " " + feedUrl + " " + auth);
            return new CompletableFuture<>();
        }
    }

    /// A Scheduler fake built on proxies: records newJob identities and per-job interval, task
    /// and schedule() calls. Only isStarted() and newJob() are exercised by the service.
    private static final class FakeScheduler implements InvocationHandler {

        private final boolean started;
        private final List<JobRecord> jobs = new ArrayList<>();

        private FakeScheduler(boolean started) {
            this.started = started;
        }

        private Scheduler proxy() {
            return (Scheduler)
                    Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Scheduler.class}, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "isStarted" -> started;
                case "newJob" -> newJobDefinition((String) args[0]);
                default -> null;
            };
        }

        private JobDefinition<?> newJobDefinition(String identity) {
            var job = new JobRecord();
            job.identity = identity;
            jobs.add(job);

            InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
                case "setInterval" -> {
                    job.interval = (String) args[0];
                    yield proxy;
                }
                case "setTask" -> {
                    if (args[0] instanceof Consumer<?> consumer) {
                        job.task = asTask(consumer);
                    }
                    yield proxy;
                }
                case "schedule" -> {
                    job.scheduled = true;
                    yield null;
                }
                default -> method.getReturnType().isInstance(proxy) ? proxy : null;
            };
            return (JobDefinition<?>)
                    Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {JobDefinition.class}, handler);
        }

        @SuppressWarnings("unchecked")
        private static Consumer<ScheduledExecution> asTask(Consumer<?> consumer) {
            return (Consumer<ScheduledExecution>) consumer;
        }
    }

    @Test
    void registersOneJobPerFeedUrlOnTheSourceInterval() {
        var scheduler = new FakeScheduler(true);
        var service = new GtfsIngestionService(properties(), new RecordingAsyncService(), scheduler.proxy());

        service.registerJobs(null);

        assertEquals(
                List.of("gtfs-realtime-alpha-0", "gtfs-realtime-alpha-1", "gtfs-realtime-beta-0"),
                scheduler.jobs.stream().map(job -> job.identity).toList());
        assertEquals(
                List.of("60s", "60s", "120s"),
                scheduler.jobs.stream().map(job -> job.interval).toList());
        assertTrue(scheduler.jobs.stream().allMatch(job -> job.scheduled), "every job must be scheduled");
        assertTrue(scheduler.jobs.stream().allMatch(job -> job.task != null), "every job needs a task");
    }

    @Test
    void skipsRegistrationWhenTheSchedulerIsNotStarted() {
        var scheduler = new FakeScheduler(false);
        var service = new GtfsIngestionService(properties(), new RecordingAsyncService(), scheduler.proxy());

        service.registerJobs(null);

        assertTrue(scheduler.jobs.isEmpty(), "a disabled scheduler (the %test profile) must not get jobs");
    }

    @Test
    void jobTaskSubmitsTheFeedAndSkipsWhileInFlight() {
        var scheduler = new FakeScheduler(true);
        var async = new RecordingAsyncService();
        var service = new GtfsIngestionService(properties(), async, scheduler.proxy());
        service.registerJobs(null);

        var betaJob = scheduler.jobs.get(2);
        assertNotNull(betaJob.task);

        // The poll never completes, so the second fire must be skipped by the in-flight guard.
        betaJob.task.accept(null);
        betaJob.task.accept(null);

        assertEquals(
                List.of("beta https://b.example/1 "
                        + new FeedAuth(Optional.empty(), Optional.empty(), Optional.of("key"), Optional.of("secret"))),
                async.calls);
    }

    private static GtfsProperties properties() {
        var builder = new SmallRyeConfigBuilder().withMapping(GtfsProperties.class);
        var values = List.of(
                "gtfs.sources.alpha.realtime-config.urls", "https://a.example/1,https://a.example/2",
                "gtfs.sources.alpha.realtime-config.poll-interval-seconds", "60",
                "gtfs.sources.beta.realtime-config.urls", "https://b.example/1",
                "gtfs.sources.beta.realtime-config.poll-interval-seconds", "120",
                "gtfs.sources.beta.realtime-config.auth-query-param-name", "key",
                "gtfs.sources.beta.realtime-config.api-key", "secret");
        for (var i = 0; i < values.size(); i += 2) {
            builder.withDefaultValue(values.get(i), values.get(i + 1));
        }
        return builder.build().getConfigMapping(GtfsProperties.class);
    }
}
