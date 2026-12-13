package brightspark.asynclocator.logic;

import brightspark.asynclocator.ALConstants;
import brightspark.asynclocator.AsyncLocator;
import brightspark.asynclocator.mixins.MerchantMenuAccess;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.MerchantResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.maps.MapDecorationType;
import net.minecraft.world.level.saveddata.maps.MapId;
import org.jetbrains.annotations.Nullable;

/**
 * Records the outcome of every pending map search by the tracking UUID
 * its copies carry in custom data. All methods run on the server thread.
 */
public final class PendingMaps {
    private static final long SEARCH_TIMEOUT_MINUTES = 10L;
    private static final long BUSY_RETRY_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final Failed FAILED = new Failed();

    public sealed interface Outcome permits Found, Failed, Busy {}

    public record Found(
            ResourceKey<Level> dimension,
            BlockPos pos,
            int scale,
            Holder<MapDecorationType> decoration,
            @Nullable MapPreview preview,
            @Nullable MapId mapId)
            implements Outcome {}

    public record Failed() implements Outcome {}

    // Queue full or shut down: retry after retryAtNanos
    public record Busy(long retryAtNanos) implements Outcome {}

    public enum Resolution {
        WAITING,
        FINISHED,
        FAILED
    }

    private static final Cache<UUID, Outcome> RESULTS = CacheBuilder.newBuilder()
            .expireAfterWrite(Duration.ofHours(1))
            .maximumSize(10_000)
            .build();
    private static final Set<UUID> LIVE = ConcurrentHashMap.newKeySet();

    private PendingMaps() {}

    /**
     * The outcome is recorded before LIVE removal and before onResult so an observation
     * can never see the search dissapear without a result.
     */
    public static void track(
            ServerLevel level,
            UUID id,
            int scale,
            Holder<MapDecorationType> decoration,
            AsyncLocator.LocateTask<BlockPos> task,
            Consumer<@Nullable LocatedMap> onResult) {
        LIVE.add(id);
        task.withTimeout(SEARCH_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                .thenApplyOffThread(pos -> LocatedMap.prepare(level, pos, scale))
                .handleOnServerThread((located, throwable) -> {
                    if (throwable != null && isRetryableRejection(throwable)) {
                        ALConstants.logWarn("Pending map locate was rejected - will retry on next observation");
                        RESULTS.put(id, new Busy(System.nanoTime() + BUSY_RETRY_NANOS));
                        LIVE.remove(id);
                        return;
                    }
                    if (throwable != null) {
                        ALConstants.logError(throwable, "Pending map locate failed");
                    }
                    RESULTS.put(
                            id,
                            throwable == null && located != null
                                    ? new Found(
                                            level.dimension(),
                                            located.pos(),
                                            scale,
                                            decoration,
                                            located.preview(),
                                            null)
                                    : FAILED);
                    LIVE.remove(id);
                    onResult.accept(throwable == null ? located : null);
                });
    }

    public static void recordFound(
            UUID id,
            ServerLevel level,
            BlockPos pos,
            int scale,
            Holder<MapDecorationType> decoration,
            @Nullable MapPreview preview) {
        RESULTS.put(id, new Found(level.dimension(), pos, scale, decoration, preview, null));
        LIVE.remove(id);
    }

    public static void recordFailed(UUID id) {
        RESULTS.put(id, FAILED);
        LIVE.remove(id);
    }

    public static void reset() {
        RESULTS.invalidateAll();
        LIVE.clear();
    }

    static @Nullable MapId finishedMapId(UUID id, ServerLevel level) {
        if (RESULTS.getIfPresent(id) instanceof Found found
                && found.mapId() != null
                && level.getMapData(found.mapId()) != null) {
            return found.mapId();
        }
        return null;
    }

    // Drops the 16 KB preview once a copy has consumed it
    static void recordMapId(UUID id, MapId mapId) {
        if (RESULTS.getIfPresent(id) instanceof Found found) {
            RESULTS.put(id, new Found(found.dimension(), found.pos(), found.scale(), found.decoration(), null, mapId));
        }
    }

    public static Resolution resolve(ItemStack stack, MinecraftServer server) {
        UUID id = CommonLogic.getTrackingUUID(stack);
        // Legacy pending maps carry no tracking id
        if (id == null) return Resolution.FAILED;
        Outcome outcome = RESULTS.getIfPresent(id);
        if (outcome instanceof Found found) {
            ServerLevel level = server.getLevel(found.dimension());
            if (level == null) return Resolution.FAILED;
            CommonLogic.finalizeMap(
                    stack, level, found.pos(), found.scale(), found.decoration(), null, found.preview());
            return Resolution.FINISHED;
        }
        if (outcome instanceof Failed) return Resolution.FAILED;
        if (LIVE.contains(id)) return Resolution.WAITING;
        if (outcome instanceof Busy busy && System.nanoTime() < busy.retryAtNanos()) return Resolution.WAITING;
        // If the search is gone, rerun it from the settings stored on the item
        MapSearch search = MapSearch.read(stack);
        ServerLevel level = search == null ? null : server.getLevel(search.dimension());
        if (level == null) {
            ALConstants.logInfo("Pending map {} has no usable search settings - giving up", id);
            return Resolution.FAILED;
        }
        ALConstants.logInfo("Relaunching search for orphaned pending map {}", id);
        track(
                level,
                id,
                search.zoom(),
                search.decoration(),
                AsyncLocator.locate(level, search.structures(), search.origin(), search.radius(), search.skipKnown()),
                located -> {});
        return Resolution.WAITING;
    }

    private static boolean isRetryableRejection(Throwable throwable) {
        while (throwable instanceof CompletionException || throwable instanceof ExecutionException) {
            if (throwable.getCause() == null) return false;
            throwable = throwable.getCause();
        }
        return throwable instanceof RejectedExecutionException || throwable instanceof CancellationException;
    }

    /**
     * Resolves every pending map the player can see at the moment (open menu slots)
     * and the offers of a villager being traded with.
     */
    public static void observe(ServerPlayer player) {
        AbstractContainerMenu menu = player.containerMenu;
        MinecraftServer server = player.level().getServer();
        for (Slot slot : menu.slots) {
            if (slot instanceof MerchantResultSlot) continue;
            ItemStack stack = slot.getItem();
            if (!stack.is(Items.FILLED_MAP) || !CommonLogic.isEmptyPendingMap(stack)) continue;
            switch (resolve(stack, server)) {
                case FINISHED -> slot.setChanged();
                case FAILED -> slot.set(new ItemStack(Items.MAP, stack.getCount()));
                case WAITING -> {}
            }
        }

        if (!(menu instanceof MerchantMenu merchantMenu)
                || !(((MerchantMenuAccess) merchantMenu).asyncLocator$getTrader()
                        instanceof AbstractVillager villager)) {
            return;
        }
        boolean changed = false;
        for (MerchantOffer offer : new ArrayList<>(villager.getOffers())) {
            ItemStack result = offer.getResult();
            if (!CommonLogic.isEmptyPendingMap(result)) continue;
            switch (resolve(result, server)) {
                case FINISHED -> changed = true;
                case FAILED -> {
                    MerchantLogic.invalidateMap(villager, result);
                    changed = true;
                }
                case WAITING -> {}
            }
        }
        if (changed) {
            ((MerchantMenuAccess) merchantMenu).asyncLocator$getTradeContainer().updateSellItem();
            MerchantLogic.sendOffersToTradingPlayer(villager);
        }
    }
}
