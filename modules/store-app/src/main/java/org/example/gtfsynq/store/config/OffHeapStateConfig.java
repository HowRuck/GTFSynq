package org.example.gtfsynq.store.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.inject.Disposes;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.shared.persistence.OffHeapFileScribe;
import org.example.gtfsynq.shared.protocol.offheap.OffHeapHashStore;
import org.example.gtfsynq.shared.protocol.offheap.OffHeapLongTable;

/// Wires the off-heap dedup state store for the store app. Declared here rather
/// than in the shared module so that only apps that actually use the store pay
/// for it, and so the shared module stays free of framework auto-configuration.
@Singleton
public class OffHeapStateConfig {

    private final OffHeapFileScribe offHeapFileScribe;
    private final OffHeapLongTable offHeapLongTable;
    private final OffHeapHashStore offHeapHashStore;

    @Inject
    public OffHeapStateConfig(
            @ConfigProperty(name = "gtfsynq.state.save-path", defaultValue = "state_dump.bin") String path,
            Instance<MeterRegistry> registry) {
        this.offHeapFileScribe = new OffHeapFileScribe(path);
        this.offHeapLongTable = new OffHeapLongTable(offHeapFileScribe);
        this.offHeapHashStore = new OffHeapHashStore(offHeapLongTable);

        if (registry.isResolvable()) {
            offHeapHashStore.bindMetrics(registry.get());
        }
        offHeapHashStore.init();
    }

    @Produces
    @Singleton
    public OffHeapFileScribe offHeapFileScribe() {
        return offHeapFileScribe;
    }

    @Produces
    @Singleton
    public OffHeapLongTable offHeapLongTable() {
        return offHeapLongTable;
    }

    @Produces
    @Singleton
    public OffHeapHashStore offHeapHashStore() {
        return offHeapHashStore;
    }

    public void disposeOffHeapHashStore(@Disposes OffHeapHashStore store) {
        store.close();
    }

    public void disposeOffHeapLongTable(@Disposes OffHeapLongTable table) {
        table.close();
    }

    /// Minute maintenance of the off-heap dedup store: refresh the cached minute, auto-tune the
    /// table, purge retired arenas and write the state dump. The load ratio is already exported
    /// as the {@code offheap.store.load.ratio} gauge, so nothing is printed here.
    @Scheduled(every = "60s")
    void minuteMaintenance() {
        offHeapHashStore.tickMinute();
        offHeapHashStore.autoTune();
        offHeapLongTable.purgeRetiredArenas();
        offHeapLongTable.backup();
    }
}
