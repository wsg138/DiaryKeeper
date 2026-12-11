package com.p2wn.diary.logic;

import com.p2wn.diary.data.DiaryAnalyticsEventType;
import com.p2wn.diary.data.DiaryAnalyticsStore;
import com.p2wn.diary.data.DeliveryReason;
import com.p2wn.diary.data.DiaryStore;
import com.p2wn.diary.data.PendingDelivery;
import com.p2wn.diary.data.DeliveryLifecycle;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.ShulkerBox;
import org.bukkit.OfflinePlayer;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class DeliveryService {

    private final Plugin plugin;
    private final DiaryStore diaryStore;
    private final MainThreadExecutor mainThread;
    private BukkitTask task;
    private DiaryService diaryService;
    private DiaryTrackerService trackerService;
    private DiaryAnalyticsStore analyticsStore;
    private PerformanceMonitor performanceMonitor;
    private final Set<UUID> inFlightDeliveries = new HashSet<>();
    private final Map<UUID, Integer> releaseAttempts = new HashMap<>();
    private long generation;

    public DeliveryService(Plugin plugin, DiaryStore diaryStore) {
        this(plugin, diaryStore, new MainThreadExecutor() {
            @Override public void execute(Runnable task) {
                Bukkit.getScheduler().runTask(plugin, task);
            }
            @Override public void executeLater(Runnable task, long delayTicks) {
                Bukkit.getScheduler().runTaskLater(plugin, task, delayTicks);
            }
        });
    }

    DeliveryService(Plugin plugin, DiaryStore diaryStore, MainThreadExecutor mainThread) {
        this.plugin = plugin;
        this.diaryStore = diaryStore;
        this.mainThread = mainThread;
    }

    public void setDiaryService(DiaryService diaryService) {
        this.diaryService = diaryService;
    }

    public void setTrackerService(DiaryTrackerService trackerService) {
        this.trackerService = trackerService;
    }

    public void setAnalyticsStore(DiaryAnalyticsStore analyticsStore) {
        this.analyticsStore = analyticsStore;
    }

    public void setPerformanceMonitor(PerformanceMonitor performanceMonitor) {
        this.performanceMonitor = performanceMonitor;
    }

    public void queue(UUID playerId, DeliveryReason reason, ItemStack item) {
        queue(playerId, reason, item, null);
    }

    public void queue(UUID playerId, DeliveryReason reason, ItemStack item, UUID token) {
        diaryStore.queueDelivery(playerId, reason, item, token);
        diaryStore.flushIfDirty();
        updateDeliveryQueueSize();
        if (analyticsStore != null) {
            OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(playerId);
            String playerName = offlinePlayer.getName() != null ? offlinePlayer.getName() : playerId.toString();
            analyticsStore.record(DiaryAnalyticsEventType.QUEUED_DELIVERY, playerId, playerName, extractDiaryId(item), reason.name());
        }
        if (trackerService != null) {
            OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(playerId);
            String playerName = offlinePlayer.getName() != null ? offlinePlayer.getName() : playerId.toString();
            trackerService.trackQueuedDelivery(playerId, playerName, item);
        }
        requestDelivery(playerId);
    }

    public CompletableFuture<DiaryStore.DurableQueueResult> queueDurably(UUID playerId, DeliveryReason reason,
                                                                            ItemStack item, UUID token) {
        return diaryStore.queueDeliveryDurably(playerId, reason, item, token);
    }

    public void completeDurableQueueOnMainThread(UUID playerId, DeliveryReason reason, ItemStack item) {
        updateDeliveryQueueSize();
        if (analyticsStore != null) {
            OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(playerId);
            String playerName = offlinePlayer.getName() != null ? offlinePlayer.getName() : playerId.toString();
            analyticsStore.record(DiaryAnalyticsEventType.QUEUED_DELIVERY, playerId, playerName, extractDiaryId(item), reason.name());
        }
        if (trackerService != null) {
            OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(playerId);
            String playerName = offlinePlayer.getName() != null ? offlinePlayer.getName() : playerId.toString();
            trackerService.trackQueuedDelivery(playerId, playerName, item);
        }
        requestDelivery(playerId);
    }

    public void requestDelivery(UUID playerId) {
        if (diaryStore.getPendingDeliveryCount(playerId) > 0) {
            ensureRunning();
        }
    }

    public void reloadSettings() {
        generation++;
        releaseInFlightClaims();
        stop();
        if (!diaryStore.getPlayersWithPendingDeliveries().isEmpty()) {
            ensureRunning();
        }
        updateDeliveryQueueSize();
    }

    public void shutdown() {
        generation++;
        releaseInFlightClaims();
        stop();
    }

    private void ensureRunning() {
        if (task != null || !plugin.isEnabled()) {
            return;
        }
        int interval = Math.max(10, plugin.getConfig().getInt("delivery.retry-interval-ticks", 20));
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, interval, interval);
    }

    private void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    void tick() {
        Set<UUID> playerIds = diaryStore.getPlayersWithPendingDeliveries();
        if (playerIds.isEmpty()) {
            stop();
            return;
        }

        int maxPlayersPerTick = Math.max(1, plugin.getConfig().getInt("delivery.max-players-per-tick", 10));
        int maxItemsPerPlayer = Math.max(1, plugin.getConfig().getInt("delivery.max-items-per-player-per-tick", 2));

        int processedPlayers = 0;
        for (UUID playerId : playerIds) {
            if (processedPlayers >= maxPlayersPerTick) {
                break;
            }

            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                continue;
            }

            List<PendingDelivery> deliveries = diaryStore.getPendingDeliveries(playerId, maxItemsPerPlayer);
            if (deliveries.isEmpty()) {
                continue;
            }

            boolean deliveryStarted = false;
            for (int index = 0; index < deliveries.size() && !deliveryStarted; index++) {
                PendingDelivery delivery = deliveries.get(index);
                if (hasDeliveredToken(player, delivery.token()) || hasReceipt(player, delivery)) {
                    if (diaryStore.holdUnprovenQueuedDelivery(playerId, delivery.token())) flushHold(delivery.token());
                    continue;
                }
                if (!diaryStore.claimDelivery(playerId, delivery.token())) {
                    continue;
                }
                persistClaimThenDeliver(playerId, delivery);
                deliveryStarted = true;
            }

            processedPlayers++;
        }

        if (diaryStore.getPlayersWithPendingDeliveries().isEmpty()) {
            stop();
        }
        updateDeliveryQueueSize();
    }

    /**
     * Called only from a genuine PlayerJoinEvent, after Paper loaded player data.
     * A marker written in the current session, a token on an old item, or saveData()
     * returning void does not by itself prove the whole inventory insertion persisted.
     */
    public void reconcileLoadedDeliveries(Player player) {
        UUID playerId = player.getUniqueId();
        for (var entry : diaryStore.getDeliveryEntries(playerId)) {
            PendingDelivery delivery = entry.delivery();
            UUID token = delivery.token();
            if (token == null || inFlightDeliveries.contains(token)) continue;
            if (!hasReceipt(player, delivery)) {
                if (delivery.lifecycle() == DeliveryLifecycle.CLAIMED) {
                    holdClaim(playerId, token, "REVIEW: no receipt in reloaded player data; do not retry blindly");
                }
                continue;
            }
            if (delivery.lifecycle() != DeliveryLifecycle.DELIVERED) {
                confirmReloadedReceipt(playerId, delivery);
            }
        }
    }

    private void persistClaimThenDeliver(UUID playerId, PendingDelivery delivery) {
        UUID token = delivery.token();
        long callbackGeneration = generation;
        inFlightDeliveries.add(token);
        diaryStore.flushDurably().whenComplete((ignored, failure) -> {
            if (!plugin.isEnabled()) return;
            mainThread.execute(() -> {
                if (!plugin.isEnabled() || callbackGeneration != generation) return;
                inFlightDeliveries.remove(token);
                if (failure != null) {
                    releaseClaimDurably(playerId, token, callbackGeneration);
                    return;
                }
                var current = diaryStore.getDeliveryEntry(token);
                if (current == null || !current.playerId().equals(playerId)
                        || current.delivery().lifecycle() != DeliveryLifecycle.CLAIMED) return;
                Player player = Bukkit.getPlayer(playerId);
                if (player == null || !player.isOnline()) {
                    releaseClaimDurably(playerId, token, callbackGeneration);
                    return;
                }
                if (hasDeliveredToken(player, token) || hasReceipt(player, delivery)) {
                    holdClaim(playerId, token, "REVIEW: existing item or receipt observed; cargo was not reissued");
                    return;
                }

                // Inventory#addItem can mutate part of a stack and return leftovers. The diary queue
                // holds single stacks; use one empty storage slot and never split or merge the cargo.
                ItemStack item = delivery.item().clone();
                if (item.getAmount() <= 0 || item.getAmount() > item.getMaxStackSize()) {
                    holdClaim(playerId, token, "REVIEW: queued cargo is not a valid single stack");
                    return;
                }
                var inventory = player.getInventory();
                int slot = inventory.firstEmpty();
                if (slot < 0) {
                    releaseClaimDurably(playerId, token, callbackGeneration);
                    return;
                }

                try {
                    stampDeliveryToken(item, token);
                    inventory.setItem(slot, item);
                    if (!Objects.equals(item, inventory.getItem(slot))) {
                        holdClaim(playerId, token, "REVIEW: whole-stack insertion could not be verified");
                        return;
                    }
                    player.getPersistentDataContainer().set(receiptKey(token), PersistentDataType.INTEGER, item.getAmount());
                    // Best effort only. Paper does not report whether player.dat replaced the old file.
                    player.saveData();
                } catch (RuntimeException error) {
                    holdClaim(playerId, token, "REVIEW: player inventory or save failed (" + error.getClass().getSimpleName() + ")");
                    return;
                }
                holdClaim(playerId, token, "Awaiting receipt from reloaded player data; cargo will not be reissued");
            });
        });
    }

    private void confirmReloadedReceipt(UUID playerId, PendingDelivery delivery) {
        UUID token = delivery.token();
        long callbackGeneration = generation;
        diaryStore.confirmReloadedDeliveryDurably(playerId, token).whenComplete((confirmed, failure) -> {
            if (failure != null) {
                plugin.getLogger().warning("Delivery receipt " + token + " could not be committed; original cargo retained for review.");
            }
            if (failure != null || !Boolean.TRUE.equals(confirmed) || !plugin.isEnabled()) return;
            mainThread.execute(() -> {
                if (!plugin.isEnabled() || callbackGeneration != generation) return;
                Player player = Bukkit.getPlayer(playerId);
                if (player == null || !player.isOnline()) return;
                removeReceipt(player, token);
                if (delivery.reason() == DeliveryReason.VOID_RETURN && diaryService != null) {
                    diaryService.onVoidReturnDelivered(player, delivery.item());
                }
                if (analyticsStore != null) {
                    analyticsStore.record(DiaryAnalyticsEventType.DELIVERED_FROM_QUEUE, playerId,
                            player.getName(), extractDiaryId(delivery.item()), delivery.reason().name());
                }
                if (trackerService != null) {
                    trackerService.trackPlayerInventory(player);
                    trackerService.refreshQueuedDeliveries(playerId, player.getName());
                }
                if (diaryService != null) diaryService.refreshOwnedDiaries(player);
            });
        });
    }

    private NamespacedKey receiptKey(UUID token) {
        return new NamespacedKey(plugin, "delivery_receipt_" + token);
    }

    private boolean hasReceipt(Player player, PendingDelivery delivery) {
        var data = player.getPersistentDataContainer();
        return delivery.token() != null && delivery.item().getAmount() > 0 && data != null
                && Objects.equals(delivery.item().getAmount(), data.get(receiptKey(delivery.token()), PersistentDataType.INTEGER));
    }

    private void removeReceipt(Player player, UUID token) {
        player.getPersistentDataContainer().remove(receiptKey(token));
    }

    private void holdClaim(UUID playerId, UUID token, String reason) {
        if (diaryStore.recordClaimedDeliveryStatus(playerId, token, reason)) flushHold(token);
    }

    private void flushHold(UUID token) {
        diaryStore.flushDurably().exceptionally(failure -> {
            plugin.getLogger().warning("Delivery " + token + " is held. Staff status detail could not be saved.");
            return null;
        });
    }

    void releaseClaimDurably(UUID playerId, UUID deliveryId, long callbackGeneration) {
        diaryStore.releaseDeliveryClaimDurably(playerId, deliveryId).whenComplete((released, failure) -> {
            if (!plugin.isEnabled()) {
                return;
            }
            mainThread.execute(() ->
                    finishReleaseOnMainThread(playerId, deliveryId, callbackGeneration, released, failure));
        });
    }

    private void finishReleaseOnMainThread(UUID playerId, UUID deliveryId, long callbackGeneration,
                                           Boolean released, Throwable failure) {
        if (!plugin.isEnabled() || callbackGeneration != generation) return;
        if (failure == null && Boolean.TRUE.equals(released)) {
            releaseAttempts.remove(deliveryId);
            requestDelivery(playerId);
            return;
        }
        int attempt = releaseAttempts.merge(deliveryId, 1, Integer::sum);
        plugin.getLogger().warning("Delivery claim release could not be persisted for " + deliveryId
                + " (attempt " + attempt + "/3).");
        if (attempt >= 3) {
            releaseAttempts.remove(deliveryId);
            return;
        }
        long delay = 20L << (attempt - 1);
        mainThread.executeLater(() -> {
            if (plugin.isEnabled() && callbackGeneration == generation) {
                retryPendingRelease(playerId, deliveryId, callbackGeneration);
            }
        }, delay);
    }

    private void retryPendingRelease(UUID playerId, UUID deliveryId, long callbackGeneration) {
        diaryStore.retryDeliveryDurably(deliveryId).whenComplete((released, failure) -> {
            if (!plugin.isEnabled()) return;
            mainThread.execute(() ->
                    finishReleaseOnMainThread(playerId, deliveryId, callbackGeneration, released, failure));
        });
    }

    private void releaseInFlightClaims() {
        for (UUID deliveryId : Set.copyOf(inFlightDeliveries)) {
            diaryStore.releaseDeliveryClaim(deliveryId);
        }
        inFlightDeliveries.clear();
        releaseAttempts.clear();
        diaryStore.flushNowBlocking("delivery claim recovery");
    }

    private String extractDiaryId(ItemStack item) {
        if (diaryService == null) {
            return null;
        }
        return diaryService.getDiaryId(item);
    }

    boolean hasDeliveredToken(Player player, UUID token) {
        if (token == null || !(plugin instanceof com.p2wn.diary.DiaryPlugin diaryPlugin)) {
            return false;
        }
        String value = token.toString();
        int maxDepth = Math.max(1, plugin.getConfig().getInt("delivery.token-search-depth", 4));
        return containsDeliveryToken(player.getInventory().getContents(), value, diaryPlugin, maxDepth)
                || containsDeliveryToken(player.getEnderChest().getContents(), value, diaryPlugin, maxDepth);
    }

    private boolean containsDeliveryToken(ItemStack[] items, String token, com.p2wn.diary.DiaryPlugin diaryPlugin,
                                          int maxDepth) {
        for (ItemStack item : items) {
            if (containsDeliveryToken(item, token, diaryPlugin, 0, maxDepth)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsDeliveryToken(ItemStack item, String token, com.p2wn.diary.DiaryPlugin diaryPlugin,
                                          int depth, int maxDepth) {
        if (item == null || item.getType() == Material.AIR || !item.hasItemMeta()) {
            return false;
        }
        var meta = item.getItemMeta();
        if (token.equals(meta.getPersistentDataContainer()
                .get(diaryPlugin.diaryKeys().deliveryToken(), PersistentDataType.STRING))) {
            return true;
        }
        if (depth >= maxDepth) {
            return false;
        }
        if (item.getType() == Material.BUNDLE && meta instanceof BundleMeta bundleMeta) {
            for (ItemStack nested : bundleMeta.getItems()) {
                if (containsDeliveryToken(nested, token, diaryPlugin, depth + 1, maxDepth)) {
                    return true;
                }
            }
        }
        if (meta instanceof BlockStateMeta blockStateMeta
                && blockStateMeta.getBlockState() instanceof ShulkerBox shulkerBox) {
            return containsDeliveryToken(shulkerBox.getInventory().getContents(), token, diaryPlugin, maxDepth - depth - 1);
        }
        return false;
    }

    private void stampDeliveryToken(ItemStack item, UUID token) {
        if (token == null || !(plugin instanceof com.p2wn.diary.DiaryPlugin diaryPlugin)) {
            return;
        }
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(
                diaryPlugin.diaryKeys().deliveryToken(), PersistentDataType.STRING, token.toString());
        item.setItemMeta(meta);
    }

    private void updateDeliveryQueueSize() {
        if (performanceMonitor != null) {
            performanceMonitor.deliveryQueueSize(diaryStore.getTotalPendingDeliveryCount());
        }
    }

    interface MainThreadExecutor {
        void execute(Runnable task);
        void executeLater(Runnable task, long delayTicks);
    }
}
