package com.p2wn.diary.data;

import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.Level;
import java.util.function.ToLongFunction;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class DiarySnapshotPhaseTest {
    @TempDir Path directory;

    @Test
    void timesColdWarmAndSingleEditCapturesAtLargeCardinality() {
        SnapshotItemCache cache = new SnapshotItemCache(stack -> Integer.toString(stack.getAmount()));
        Logger logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        DiaryStore store = new DiaryStore(plugin(logger, false), yaml -> { }, cache);
        ItemStack original = item(1);
        ItemStack changed = item(2);
        List<UUID> owners = fixtureIds(0L, 2_325);
        UUID firstOwner = owners.getFirst();
        for (int i = 1; i <= owners.size(); i++) {
            UUID owner = owners.get(i - 1);
            store.markIssued(owner);
            store.recordDiaryEdit(owner);
            store.updateTrackedSnapshot(store.getOrCreateDiaryId(owner), owner, "owner-" + i, original);
        }
        for (int i = 0; i < 19; i++) {
            store.updateTrackedSnapshot("historical-" + i, firstOwner, "first-owner", original);
        }
        for (UUID token : fixtureIds(1L, 7)) {
            store.queueDelivery(firstOwner, DeliveryReason.VOID_RETURN, original, token);
        }

        store.flushIfDirty();
        DiaryStore.SnapshotMetrics cold = assertCounts(store, 2_351);
        List<DiaryStore.SnapshotMetrics> cached = new ArrayList<>();
        List<DiaryStore.SnapshotMetrics> edited = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            store.recordDiaryEdit(firstOwner);
            store.flushIfDirty();
            cached.add(assertCounts(store, 0));

            store.updateTrackedSnapshot("historical-0", firstOwner, "first-owner", i % 2 == 0 ? changed : original);
            store.flushIfDirty();
            edited.add(assertCounts(store, 1));
        }

        assertEquals(2_351L + 30, cache.misses(), "Only the cold capture and one item per edit should miss");
        System.out.println("DiaryKeeper large-state synthetic phase fixture (no disk, stub item codec; "
                + "p50/p95 in microseconds for 30 samples per warm mode):");
        System.out.println("one new cold capture: " + cold);
        report("cached", cached);
        report("one diary image changed", edited);
    }

    @Test
    void timedSavesReloadChangedAndUnchangedDiariesAndPendingDeliveries() {
        List<String> phases = new ArrayList<>();
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) {
                if (record.getMessage().startsWith("Diary snapshot phases:")) phases.add(record.getMessage());
            }
            @Override public void flush() { }
            @Override public void close() { }
        });
        Plugin plugin = plugin(logger, true);
        DiaryStore first = new DiaryStore(plugin);
        UUID owner = new UUID(0L, 1L);
        UUID token = new UUID(1L, 0L);
        ItemStack original = item(1);
        first.updateTrackedSnapshot("updated-diary", owner, "owner", original);
        first.updateTrackedSnapshot("unchanged-diary", owner, "owner", original);
        first.queueDelivery(owner, DeliveryReason.VOID_RETURN, original, token);
        first.flushNowBlocking("fixture startup");
        first.updateTrackedSnapshot("updated-diary", owner, "owner", item(2));
        first.flushDurably().join();

        DiaryStore restarted = new DiaryStore(plugin);
        restarted.load();
        assertEquals(2, restarted.getTrackedDiary("updated-diary").snapshot().getAmount());
        assertEquals(1, restarted.getTrackedDiary("unchanged-diary").snapshot().getAmount());
        assertEquals(1, restarted.getDeliveryEntries().size());
        assertEquals(DeliveryLifecycle.QUEUED, restarted.getDeliveryEntry(token).delivery().lifecycle());
        assertEquals(1, restarted.getDeliveryEntry(token).delivery().item().getAmount());

        assertEquals(2, phases.size());
        assertTrue(phases.getFirst().contains("encodings=3"));
        assertTrue(phases.getFirst().endsWith("blocking=true success=true"));
        assertTrue(phases.getLast().contains("encodings=1"));
        assertTrue(phases.getLast().matches(".*snapshotCopyUs=[0-9]+.*writeUs=[0-9]+ blocking=false success=true"));
    }

    private static List<UUID> fixtureIds(long namespace, int count) {
        return LongStream.rangeClosed(1, count).mapToObj(i -> new UUID(namespace, i)).toList();
    }

    private Plugin plugin(Logger logger, boolean reportPhases) {
        Plugin plugin = mock(Plugin.class);
        Server server = mock(Server.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        YamlConfiguration config = new YamlConfiguration();
        config.set("storage.log-snapshot-phases", reportPhases);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getServer()).thenReturn(server);
        when(server.getScheduler()).thenReturn(scheduler);
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        when(plugin.getLogger()).thenReturn(logger);
        when(scheduler.runTaskAsynchronously(eq(plugin), any(Runnable.class))).thenAnswer(call -> {
            call.<Runnable>getArgument(1).run();
            return null;
        });
        return plugin;
    }

    private static ItemStack item(int amount) {
        ItemStack item = mock(ItemStack.class, withSettings().serializable());
        when(item.getType()).thenReturn(Material.WRITABLE_BOOK);
        when(item.getAmount()).thenReturn(amount);
        when(item.clone()).thenReturn(item);
        return item;
    }

    private static DiaryStore.SnapshotMetrics assertCounts(DiaryStore store, long encodings) {
        DiaryStore.SnapshotMetrics metrics = store.lastSnapshotMetrics();
        assertEquals(2_325, metrics.playerRecords());
        assertEquals(2_344, metrics.trackedRecords());
        assertEquals(7, metrics.deliveryRecords());
        assertEquals(0, metrics.purgeRecords());
        assertEquals(encodings, metrics.encodings());
        assertEquals(2_351 - encodings, metrics.cacheHits());
        assertTrue(metrics.elapsedNanos() >= metrics.recordWalkNanos() + metrics.snapshotCopyNanos()
                + metrics.encodingNanos() + metrics.cacheMaintenanceNanos());
        assertTrue(metrics.recordWalkNanos() >= 0 && metrics.snapshotCopyNanos() >= 0);
        return metrics;
    }

    private static void report(String label, List<DiaryStore.SnapshotMetrics> samples) {
        System.out.println(label + " total=" + percentiles(samples, DiaryStore.SnapshotMetrics::elapsedNanos)
                + " walk=" + percentiles(samples, DiaryStore.SnapshotMetrics::recordWalkNanos)
                + " copy=" + percentiles(samples, DiaryStore.SnapshotMetrics::snapshotCopyNanos)
                + " encode=" + percentiles(samples, DiaryStore.SnapshotMetrics::encodingNanos)
                + " cache maintenance=" + percentiles(samples, DiaryStore.SnapshotMetrics::cacheMaintenanceNanos));
    }

    private static String percentiles(List<DiaryStore.SnapshotMetrics> samples,
                                      ToLongFunction<DiaryStore.SnapshotMetrics> metric) {
        long[] ordered = samples.stream().mapToLong(metric).toArray();
        Arrays.sort(ordered);
        return ordered[14] / 1_000 + "/" + ordered[28] / 1_000;
    }
}
