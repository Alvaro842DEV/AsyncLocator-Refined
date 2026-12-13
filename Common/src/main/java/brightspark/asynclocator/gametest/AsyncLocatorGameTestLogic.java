package brightspark.asynclocator.gametest;

import brightspark.asynclocator.AsyncLocator;
import brightspark.asynclocator.LocateChunkLoader;
import brightspark.asynclocator.logic.CommonLogic;
import brightspark.asynclocator.logic.EnderEyeItemLogic;
import brightspark.asynclocator.logic.EyeOfEnderData;
import brightspark.asynclocator.logic.MapPreview;
import brightspark.asynclocator.logic.MapSearch;
import brightspark.asynclocator.logic.MerchantLogic;
import brightspark.asynclocator.logic.PendingMaps;
import brightspark.asynclocator.platform.Services;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Dolphin;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.EyeOfEnder;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.EnderEyeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.SetComponentsFunction;
import net.minecraft.world.level.storage.loot.functions.SetNameFunction;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.phys.Vec3;

/**
 * Game test worlds are superflat with structure generation disabled, so
 * structure locates deterministically complete with "not found" almost instantly,
 * which is exactly what the invalidation/refund code paths need, while biome locates succeed
 * immediately (the whole world is plains).
 */
public final class AsyncLocatorGameTestLogic {
    // Structure template shared by both loaders: data/asynclocator/structure/empty.nbt
    public static final String EMPTY_STRUCTURE = "asynclocator:empty";

    public static final int MAX_TICKS = 600;
    public static final int CHUNK_LOADING_MAX_TICKS = 3000;

    private AsyncLocatorGameTestLogic() {}

    public static void statusAndReloadCommandsExecute(GameTestHelper helper, Path configFile) {
        var server = helper.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var source = server.createCommandSourceStack();

        try {
            helper.assertTrue(
                    dispatcher.execute("asynclocator status", source) == 1,
                    Component.literal("Expected /asynclocator status to succeed"));
            int originalMaxQueued = Services.CONFIG.maxQueuedLocates();
            int reloadedMaxQueued = originalMaxQueued == 127 ? 128 : 127;
            String originalConfig = Files.readString(configFile);
            String editedConfig =
                    originalConfig.replaceFirst("(?m)^(\\s*maxQueuedLocates\\s*=\\s*)\\d+", "$1" + reloadedMaxQueued);
            helper.assertFalse(
                    originalConfig.equals(editedConfig), Component.literal("Could not edit maxQueuedLocates"));

            try {
                Files.writeString(configFile, editedConfig);
                helper.assertTrue(
                        dispatcher.execute("asynclocator reload", source) == 1,
                        Component.literal("Expected /asynclocator reload to succeed"));
                helper.assertTrue(
                        Services.CONFIG.maxQueuedLocates() == reloadedMaxQueued,
                        Component.literal("Reload did not apply maxQueuedLocates"));
            } finally {
                Files.writeString(configFile, originalConfig);
                dispatcher.execute("asynclocator reload", source);
            }
            helper.assertTrue(
                    Services.CONFIG.maxQueuedLocates() == originalMaxQueued,
                    Component.literal("Reload did not restore maxQueuedLocates"));

            String invalidConfig =
                    originalConfig.replaceFirst("(?m)^(\\s*maxQueuedLocates\\s*=\\s*)\\d+", "$1" + Integer.MAX_VALUE);
            helper.assertFalse(
                    originalConfig.equals(invalidConfig), Component.literal("Could not make maxQueuedLocates invalid"));
            try {
                Files.writeString(configFile, invalidConfig);
                helper.assertTrue(
                        dispatcher.execute("asynclocator reload", source) == 0,
                        Component.literal("Expected reload to reject an out-of-range value"));
                helper.assertTrue(
                        Services.CONFIG.maxQueuedLocates() == originalMaxQueued,
                        Component.literal("Invalid reload changed the active maxQueuedLocates"));
            } finally {
                Files.writeString(configFile, originalConfig);
                dispatcher.execute("asynclocator reload", source);
            }
            helper.assertTrue(
                    Services.CONFIG.maxQueuedLocates() == originalMaxQueued,
                    Component.literal("Reload did not restore config after invalid-value test"));

            boolean originalDolphinToggle = Services.CONFIG.dolphinTreasureEnabled();
            String invalidBooleanConfig = originalConfig.replaceFirst(
                    "(?m)^(\\s*dolphinTreasureEnabled\\s*=\\s*)(true|false)", "$1\"not-a-boolean\"");
            helper.assertFalse(
                    originalConfig.equals(invalidBooleanConfig),
                    Component.literal("Could not make dolphinTreasureEnabled invalid"));
            try {
                Files.writeString(configFile, invalidBooleanConfig);
                helper.assertTrue(
                        dispatcher.execute("asynclocator reload", source) == 0,
                        Component.literal("Expected reload to reject a malformed boolean"));
                helper.assertTrue(
                        Services.CONFIG.dolphinTreasureEnabled() == originalDolphinToggle,
                        Component.literal("Invalid reload changed the active dolphinTreasureEnabled value"));
            } finally {
                Files.writeString(configFile, originalConfig);
                dispatcher.execute("asynclocator reload", source);
            }

            int originalBiomeRadius = Services.CONFIG.biomeSearchRadius();
            int preservedBiomeRadius = originalBiomeRadius == 6401 ? 6400 : 6401;
            String missingValueConfig = originalConfig
                    .replaceFirst("(?m)^[ \\t]*maxQueuedLocates[ \\t]*=[ \\t]*\\d+[ \\t]*(?:\\R|$)", "")
                    .replaceFirst("(?m)^([ \\t]*biomeSearchRadius[ \\t]*=[ \\t]*)\\d+", "$1" + preservedBiomeRadius);
            helper.assertFalse(
                    originalConfig.equals(missingValueConfig),
                    Component.literal("Could not remove a config value for upgrade testing"));
            try {
                Files.writeString(configFile, missingValueConfig);
                helper.assertTrue(
                        dispatcher.execute("asynclocator reload", source) == 1,
                        Component.literal("Expected reload to add a missing config value"));
                helper.assertTrue(
                        Services.CONFIG.biomeSearchRadius() == preservedBiomeRadius,
                        Component.literal("Config upgrade changed an existing value"));
                String upgradedConfig = Files.readString(configFile);
                helper.assertTrue(
                        upgradedConfig.matches("(?s).*\\bmaxQueuedLocates\\s*=.*"),
                        Component.literal("Config upgrade did not add maxQueuedLocates"));
                helper.assertTrue(
                        upgradedConfig.matches("(?s).*\\bbiomeSearchRadius\\s*=\\s*" + preservedBiomeRadius + "\\b.*"),
                        Component.literal("Config upgrade did not preserve biomeSearchRadius"));
            } finally {
                Files.writeString(configFile, originalConfig);
                dispatcher.execute("asynclocator reload", source);
            }
            helper.assertTrue(
                    dispatcher.execute("al status", source) == 1,
                    Component.literal("Expected the /al shortcut to execute Async Locator status"));
            helper.succeed();
        } catch (Exception exception) {
            helper.fail(Component.literal("Async Locator command failed: " + exception.getMessage()));
        }
    }

    public static void structureLocateCompletes(GameTestHelper helper) {
        AtomicBoolean completed = new AtomicBoolean();
        AtomicBoolean correct = new AtomicBoolean();

        AsyncLocator.locate(
                        helper.getLevel(),
                        StructureTags.EYE_OF_ENDER_LOCATED,
                        helper.absolutePos(new BlockPos(1, 1, 1)),
                        5,
                        false)
                .handleOnServerThread((pos, throwable) -> {
                    correct.set(throwable == null
                            && pos == null
                            && helper.getLevel().getServer().isSameThread());
                    completed.set(true);
                });

        helper.succeedWhen(() -> {
            helper.assertTrue(completed.get(), Component.literal("Locate task did not complete"));
            helper.assertTrue(
                    correct.get(),
                    Component.literal("Expected a null result delivered on the server thread"
                            + " (structures are disabled in game test worlds)"));
        });
    }

    public static void coalescedLocateSurvivesSiblingCancel(GameTestHelper helper) {
        BlockPos origin = helper.absolutePos(new BlockPos(1, 1, 1));
        AtomicBoolean firstCompleted = new AtomicBoolean();
        AtomicBoolean secondSettled = new AtomicBoolean();

        var first = AsyncLocator.locate(helper.getLevel(), StructureTags.DOLPHIN_LOCATED, origin, 5, false);
        var second = AsyncLocator.locate(helper.getLevel(), StructureTags.DOLPHIN_LOCATED, origin, 5, false);

        first.handleOnServerThread((pos, throwable) -> firstCompleted.set(throwable == null));
        second.handle(
                (pos, throwable) -> secondSettled.set(throwable == null || throwable instanceof CancellationException));
        second.cancel();

        helper.succeedWhen(() -> helper.assertTrue(
                firstCompleted.get() && secondSettled.get(),
                Component.literal("Expected the first caller to complete normally"
                        + " despite its coalesced sibling being cancelled")));
    }

    public static void biomeLocateFindsPlains(GameTestHelper helper) {
        AtomicBoolean found = new AtomicBoolean();

        AsyncLocator.locateBiome(
                        helper.getLevel(),
                        holder -> holder.is(Biomes.PLAINS),
                        "plains (game test)",
                        helper.absolutePos(new BlockPos(1, 1, 1)),
                        64,
                        32,
                        64)
                .handleOnServerThread((pair, throwable) -> found.set(throwable == null && pair != null));

        helper.succeedWhen(() ->
                helper.assertTrue(found.get(), Component.literal("Expected to find a plains biome in a flat world")));
    }

    public static void interruptedBiomeLocateStopsBeforeSampling(GameTestHelper helper) {
        var level = helper.getLevel().getServer().getLevel(Level.NETHER);
        helper.assertTrue(
                level != null
                        && level.getChunkSource().getGenerator().getBiomeSource() instanceof MultiNoiseBiomeSource,
                Component.literal("Expected the Nether to exercise the vanilla spiral biome search"));
        AtomicBoolean cancelled = new AtomicBoolean();
        AsyncLocator.locateBiome(
                        level,
                        holder -> {
                            Thread.currentThread().interrupt();
                            return true;
                        },
                        "interrupted biome (game test)",
                        new BlockPos(0, 64, 0),
                        64,
                        32,
                        64)
                .handleOnServerThread(
                        (pair, throwable) -> cancelled.set(pair == null && throwable instanceof CancellationException));
        helper.succeedWhen(() -> helper.assertTrue(
                cancelled.get(), Component.literal("Interrupted biome search did not stop at its checkpoint")));
    }

    public static void interruptedStructureCheckStopsBeforeStorage(GameTestHelper helper) {
        var level = helper.getLevel();
        var structure = level.registryAccess()
                .lookupOrThrow(Registries.STRUCTURE)
                .getOrThrow(BuiltinStructures.STRONGHOLD)
                .value();
        var placement = new RandomSpreadStructurePlacement(32, 8, RandomSpreadType.LINEAR, 0);
        var chunkPos = new ChunkPos(helper.absolutePos(new BlockPos(1, 1, 1)));
        AtomicBoolean checkpointReached = new AtomicBoolean();
        AtomicBoolean cancelled = new AtomicBoolean();
        AsyncLocator.locateBiome(
                        level,
                        holder -> {
                            Thread.currentThread().interrupt();
                            try {
                                level.structureManager().checkStructurePresence(chunkPos, structure, placement, true);
                            } catch (CancellationException exception) {
                                checkpointReached.set(true);
                                throw exception;
                            } finally {
                                Thread.interrupted();
                            }
                            return true;
                        },
                        "interrupted structure check (game test)",
                        helper.absolutePos(new BlockPos(1, 1, 1)),
                        64,
                        32,
                        64)
                .handleOnServerThread((pair, throwable) -> cancelled.set(
                        checkpointReached.get() && pair == null && throwable instanceof CancellationException));
        helper.succeedWhen(() -> helper.assertTrue(
                cancelled.get(), Component.literal("Interrupted structure check did not stop before storage access")));
    }

    public static void locateWorkerLoadsStructureChunkItself(GameTestHelper helper) {
        var level = helper.getLevel();
        ChunkPos target = new ChunkPos(new ChunkPos(helper.absolutePos(BlockPos.ZERO)).x + 1_000, 0);
        helper.assertTrue(
                LocateChunkLoader.tryLoad(level, target.x, target.z, ChunkStatus.STRUCTURE_STARTS) == null,
                Component.literal("Calls outside a locate search must keep the vanilla getChunk path"));

        AtomicBoolean requested = new AtomicBoolean();
        AtomicReference<ChunkAccess> loaded = new AtomicReference<>();
        AtomicBoolean offServerThread = new AtomicBoolean();
        AsyncLocator.locateBiome(
                        level,
                        holder -> {
                            if (requested.compareAndSet(false, true)) {
                                offServerThread.set(!level.getServer().isSameThread());
                                loaded.set(LocateChunkLoader.tryLoad(
                                        level, target.x, target.z, ChunkStatus.STRUCTURE_STARTS));
                            }
                            return true;
                        },
                        "structure chunk load (game test)",
                        helper.absolutePos(new BlockPos(1, 1, 1)),
                        64,
                        32,
                        64)
                .handleOnServerThread((pair, throwable) -> helper.assertTrue(
                        throwable == null, Component.literal("Locate search failed while loading a chunk")));

        helper.succeedWhen(() -> {
            ChunkAccess chunk = loaded.get();
            helper.assertTrue(chunk != null, Component.literal("Locate worker did not receive the chunk"));
            helper.assertTrue(offServerThread.get(), Component.literal("Chunk was requested from the server thread"));
            helper.assertTrue(
                    chunk.getPos().equals(target) && chunk.getPersistedStatus().isOrAfter(ChunkStatus.STRUCTURE_STARTS),
                    Component.literal("Expected the requested chunk with structure starts"));
        });
    }

    public static void mapPreviewColorsMatchVanilla(GameTestHelper helper) {
        var level = helper.getLevel();
        // Far from the test area, so the changed biomes cannot affect other tests
        BlockPos target = helper.absolutePos(new BlockPos(1, 1, 1)).offset(4096, 0, 0);
        int scale = 0;
        int[] center = MapPreview.mapCenter(target, scale);
        var biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
        Holder<Biome> river = biomes.getOrThrow(Biomes.RIVER);
        Holder<Biome> plains = biomes.getOrThrow(Biomes.PLAINS);

        int minChunkX = SectionPos.blockToSectionCoord(center[0] - 64);
        int minChunkZ = SectionPos.blockToSectionCoord(center[1] - 64);
        for (int chunkX = minChunkX; chunkX < minChunkX + 8; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ < minChunkZ + 8; chunkZ++) {
                level.getChunk(chunkX, chunkZ, ChunkStatus.BIOMES)
                        .fillBiomesFromNoise(
                                (x, y, z, sampler) -> Math.floorMod(x * 3 + z, 11) < 4 ? river : plains,
                                level.getChunkSource().randomState().sampler());
            }
        }

        ItemStack vanillaMap = MapItem.create(level, target.getX(), target.getZ(), (byte) scale, true, true);
        MapItem.renderBiomePreviewMap(level, vanillaMap);
        MapItemSavedData vanillaData = MapItem.getSavedData(vanillaMap, level);
        byte[] colors = MapPreview.colorize(MapPreview.sample(
                level.getBiomeManager(),
                center[0],
                center[1],
                scale,
                biome -> biome.is(BiomeTags.WATER_ON_MAP_OUTLINES)));

        helper.assertTrue(
                vanillaData != null && vanillaData.centerX == center[0] && vanillaData.centerZ == center[1],
                Component.literal("Expected the preview to use the vanilla map center"));
        int colored = 0;
        for (byte color : vanillaData.colors) {
            if (color != 0) colored++;
        }
        helper.assertTrue(colored > 1000, Component.literal("Expected the river pattern to color the vanilla map"));
        helper.assertTrue(
                Arrays.equals(vanillaData.colors, colors),
                Component.literal("Preview colors differ from vanilla renderBiomePreviewMap"));
        helper.succeed();
    }

    public static void mapPreviewSamplesVanillaBiomesOffThread(GameTestHelper helper) {
        var level = helper.getLevel().getServer().getLevel(Level.NETHER);
        helper.assertTrue(level != null, Component.literal("Expected a Nether with noise biomes"));
        // Unloaded area: vanilla falls back to the biome source there too
        int scale = 4;
        int[] center = MapPreview.mapCenter(new BlockPos(40_000, 0, -40_000), scale);
        Predicate<Holder<Biome>> wastes = biome -> biome.is(Biomes.NETHER_WASTES);
        boolean[] vanilla = MapPreview.sample(level.getBiomeManager(), center[0], center[1], scale, wastes);

        AtomicBoolean requested = new AtomicBoolean();
        AtomicReference<boolean[]> offThread = new AtomicReference<>();
        AtomicBoolean ranOffServerThread = new AtomicBoolean();
        AsyncLocator.locateBiome(
                        level,
                        holder -> {
                            if (requested.compareAndSet(false, true)) {
                                ranOffServerThread.set(!level.getServer().isSameThread());
                                offThread.set(MapPreview.sample(
                                        MapPreview.offThreadBiomes(level), center[0], center[1], scale, wastes));
                            }
                            return true;
                        },
                        "map preview sampling (game test)",
                        new BlockPos(0, 64, 0),
                        64,
                        32,
                        64)
                .handleOnServerThread((pair, throwable) ->
                        helper.assertTrue(throwable == null, Component.literal("Off-thread preview sampling failed")));

        helper.succeedWhen(() -> {
            boolean[] sampled = offThread.get();
            helper.assertTrue(sampled != null, Component.literal("Off-thread sampling did not run"));
            helper.assertTrue(ranOffServerThread.get(), Component.literal("Sampling ran on the server thread"));
            boolean anyMatch = false;
            boolean anyMiss = false;
            for (boolean match : vanilla) {
                anyMatch |= match;
                anyMiss |= !match;
            }
            helper.assertTrue(anyMatch && anyMiss, Component.literal("Expected mixed Nether biomes in the map area"));
            helper.assertTrue(
                    Arrays.equals(vanilla, sampled),
                    Component.literal("Off-thread biomes differ from vanilla level.getBiome"));
        });
    }

    public static void finishedMapUsesPreparedPreview(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos target = helper.absolutePos(new BlockPos(1, 1, 1));
        int scale = 2;
        int[] center = MapPreview.mapCenter(target, scale);
        int pixel = 64 * 128 + 64;
        byte color = MapColor.COLOR_ORANGE.getPackedId(MapColor.Brightness.HIGH);
        byte[] colors = new byte[128 * 128];
        colors[pixel] = color;

        ItemStack prepared = CommonLogic.createManagedMap();
        CommonLogic.finalizeMap(
                prepared,
                level,
                target,
                scale,
                MapDecorationTypes.RED_X,
                null,
                new MapPreview(level.dimension(), center[0], center[1], scale, colors));
        MapItemSavedData preparedData = MapItem.getSavedData(prepared, level);
        helper.assertTrue(
                preparedData != null && preparedData.colors[pixel] == color,
                Component.literal("Expected the prepared preview colors on the finished map"));

        ItemStack mismatched = CommonLogic.createManagedMap();
        CommonLogic.finalizeMap(
                mismatched,
                level,
                target,
                scale,
                MapDecorationTypes.RED_X,
                null,
                new MapPreview(level.dimension(), center[0] + 1, center[1], scale, colors));
        MapItemSavedData mismatchedData = MapItem.getSavedData(mismatched, level);
        helper.assertTrue(
                mismatchedData != null && mismatchedData.colors[pixel] == 0,
                Component.literal("Expected a mismatched preview to fall back to vanilla rendering"));
        helper.succeed();
    }

    public static void locateResultIsPreparedOffServerThread(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        AtomicBoolean ranOffServerThread = new AtomicBoolean();
        AtomicBoolean delivered = new AtomicBoolean();

        new AsyncLocator.LocateTask<>(
                        server, CompletableFuture.completedFuture(1), CompletableFuture.completedFuture(null))
                .thenApplyOffThread(value -> {
                    ranOffServerThread.set(!server.isSameThread());
                    return value + 1;
                })
                .handleOnServerThread(
                        (value, throwable) -> delivered.set(throwable == null && value == 2 && server.isSameThread()));

        helper.succeedWhen(() -> {
            helper.assertTrue(
                    delivered.get(), Component.literal("Prepared result was not delivered to the server thread"));
            helper.assertTrue(ranOffServerThread.get(), Component.literal("Result was prepared on the server thread"));
        });
    }

    public static void explorationMapInvalidatesWhenNothingFound(GameTestHelper helper) {
        BlockPos chestPos = new BlockPos(1, 2, 1);
        helper.setBlock(new BlockPos(1, 1, 1), Blocks.STONE);
        helper.setBlock(chestPos, Blocks.CHEST);

        ChestBlockEntity chest = helper.getBlockEntity(chestPos, ChestBlockEntity.class);
        chest.setLootTable(BuiltInLootTables.SHIPWRECK_MAP, 42L);
        chest.unpackLootTable(null);

        helper.assertTrue(
                containsPendingMap(chest), Component.literal("Expected a pending map right after loot generation"));
        helper.assertFalse(
                containsPendingMapWithId(chest),
                Component.literal("Pending exploration map unexpectedly allocated persistent map data"));

        helper.succeedWhen(() -> helper.assertTrue(
                containsItem(chest, Items.MAP) && !containsPendingMap(chest),
                Component.literal("Expected the pending map to be invalidated into a plain map")));
    }

    public static void merchantMapInvalidatesWhenNothingFound(GameTestHelper helper) {
        helper.setBlock(new BlockPos(1, 1, 1), Blocks.STONE);
        Villager villager = helper.spawn(EntityType.VILLAGER, new BlockPos(1, 2, 1));

        MerchantOffer offer = MerchantLogic.updateMapAsync(
                villager,
                13,
                "filled_map.buried_treasure",
                MapDecorationTypes.RED_X,
                12,
                5,
                StructureTags.ON_TREASURE_MAPS);
        helper.assertTrue(offer != null, Component.literal("Expected updateMapAsync to create an offer"));
        helper.assertTrue(
                CommonLogic.isEmptyPendingMap(offer.getResult()),
                Component.literal("Expected the offer result to start as a pending map"));
        helper.assertTrue(
                offer.getResult().get(DataComponents.MAP_ID) == null,
                Component.literal("Pending merchant map unexpectedly allocated persistent map data"));
        villager.getOffers().add(offer);

        helper.succeedWhen(() -> helper.assertTrue(
                !CommonLogic.isEmptyPendingMap(offer.getResult()) && offer.isOutOfStock(),
                Component.literal("Expected the pending map offer to be invalidated and out of stock")));
    }

    public static void copiedPendingMapsShareTheFinishedMapId(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        ItemStack original = CommonLogic.createManagedMap();
        ItemStack copyA = original.copy();
        ItemStack copyB = original.copy();
        player.getInventory().setItem(0, copyA);
        player.getInventory().setItem(1, copyB);
        UUID id = CommonLogic.getTrackingUUID(original);
        PendingMaps.recordFound(
                id, helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)), 2, MapDecorationTypes.RED_X, null);

        PendingMaps.observe(player);

        helper.assertFalse(
                CommonLogic.isEmptyPendingMap(copyA) || CommonLogic.isEmptyPendingMap(copyB),
                Component.literal("Expected both copies to be finished"));
        MapId mapIdA = copyA.get(DataComponents.MAP_ID);
        MapId mapIdB = copyB.get(DataComponents.MAP_ID);
        helper.assertTrue(
                mapIdA != null && mapIdA.equals(mapIdB),
                Component.literal("Expected both copies to share the finished map id"));
        helper.succeed();
    }

    public static void copiedPendingMapBecomesPlainMapWhenSearchFailed(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        ItemStack original = CommonLogic.createManagedMap();
        ItemStack copy = original.copy();
        player.getInventory().setItem(0, copy);
        UUID id = CommonLogic.getTrackingUUID(original);
        PendingMaps.recordFailed(id);

        PendingMaps.observe(player);

        ItemStack slotStack = player.getInventory().getItem(0);
        helper.assertTrue(
                slotStack.is(Items.MAP) && !CommonLogic.isEmptyPendingMap(slotStack),
                Component.literal("Expected the failed pending map copy to become a plain map"));
        helper.succeed();
    }

    public static void pendingMerchantOfferIsFinishedWhileTrading(GameTestHelper helper) {
        helper.setBlock(new BlockPos(1, 1, 1), Blocks.STONE);
        Villager villager = helper.spawn(EntityType.VILLAGER, new BlockPos(1, 2, 1));
        ItemStack mapStack = CommonLogic.createMerchantMap();
        UUID id = CommonLogic.getTrackingUUID(mapStack);
        MerchantOffer offer = new MerchantOffer(
                new ItemCost(Items.EMERALD, 13), Optional.of(new ItemCost(Items.COMPASS)), mapStack, 12, 5, 0.2F);
        villager.getOffers().add(offer);
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        villager.setTradingPlayer(player);
        villager.openTradingScreen(player, Component.literal("t"), 1);
        PendingMaps.recordFound(
                id, helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)), 2, MapDecorationTypes.RED_X, null);

        PendingMaps.observe(player);

        helper.assertFalse(
                CommonLogic.isEmptyPendingMap(offer.getResult()),
                Component.literal("Expected the pending offer result to be finished while trading"));
        helper.assertTrue(
                offer.getResult().get(DataComponents.MAP_ID) != null,
                Component.literal("Expected the finished offer result to have a map id"));
        helper.succeed();
    }

    public static void orphanedPendingMapRelaunchesSearch(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        ItemStack pendingMap = CommonLogic.createManagedMap();
        new MapSearch(
                        helper.getLevel().dimension(),
                        helper.absolutePos(new BlockPos(1, 1, 1)),
                        StructureTags.ON_TREASURE_MAPS,
                        50,
                        false,
                        2,
                        MapDecorationTypes.RED_X)
                .writeTo(pendingMap);
        player.getInventory().setItem(0, pendingMap);

        PendingMaps.observe(player);
        helper.assertTrue(
                CommonLogic.isEmptyPendingMap(player.getInventory().getItem(0)),
                Component.literal("Expected the orphaned map to wait for a relaunched search"));

        helper.succeedWhen(() -> {
            PendingMaps.observe(player);
            ItemStack slotStack = player.getInventory().getItem(0);
            helper.assertTrue(
                    slotStack.is(Items.MAP) && !CommonLogic.isEmptyPendingMap(slotStack),
                    Component.literal("Expected the relaunched search to invalidate into a plain map"));
        });
    }

    public static void pendingMapWithoutSearchSettingsBecomesPlainMap(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        player.getInventory().setItem(0, CommonLogic.createManagedMap());
        player.getInventory().setItem(1, CommonLogic.createEmptyMap());

        PendingMaps.observe(player);

        helper.assertTrue(
                player.getInventory().getItem(0).is(Items.MAP),
                Component.literal("Expected an untracked pending map to become a plain map"));
        helper.assertTrue(
                player.getInventory().getItem(1).is(Items.MAP),
                Component.literal("Expected a legacy pending map to become a plain map"));
        helper.succeed();
    }

    public static void orphanedMerchantMapIsResolved(GameTestHelper helper) {
        helper.setBlock(new BlockPos(1, 1, 1), Blocks.STONE);
        Villager villager = helper.spawn(EntityType.VILLAGER, new BlockPos(1, 2, 1));
        ItemStack mapStack = CommonLogic.createMerchantMap();
        new MapSearch(
                        helper.getLevel().dimension(),
                        villager.blockPosition(),
                        StructureTags.ON_TREASURE_MAPS,
                        100,
                        true,
                        2,
                        MapDecorationTypes.RED_X)
                .writeTo(mapStack);
        MerchantOffer offer = new MerchantOffer(
                new ItemCost(Items.EMERALD, 13), Optional.of(new ItemCost(Items.COMPASS)), mapStack, 12, 5, 0.2F);
        villager.getOffers().add(offer);
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        villager.setTradingPlayer(player);
        villager.openTradingScreen(player, Component.literal("t"), 1);

        // Results are delivered on a later tick, so a relaunched search must still be pending here
        PendingMaps.observe(player);
        helper.assertTrue(
                CommonLogic.isEmptyPendingMap(offer.getResult()) && !offer.isOutOfStock(),
                Component.literal("Expected the orphaned offer to wait for a relaunched search"));

        helper.succeedWhen(() -> {
            PendingMaps.observe(player);
            helper.assertTrue(
                    !CommonLogic.isEmptyPendingMap(offer.getResult()) && offer.isOutOfStock(),
                    Component.literal("Expected the orphaned offer to be invalidated and out of stock"));
        });
    }

    public static void eyeOfEnderRefundsWhenNothingFound(GameTestHelper helper) {
        for (int x = 0; x <= 2; x++) {
            for (int z = 0; z <= 2; z++) {
                helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
            }
        }

        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        BlockPos playerPos = helper.absolutePos(new BlockPos(1, 3, 1));
        player.setPos(playerPos.getX() + 0.5, playerPos.getY(), playerPos.getZ() + 0.5);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.ENDER_EYE));
        Items.ENDER_EYE.use(helper.getLevel(), player, InteractionHand.MAIN_HAND);

        helper.succeedWhen(() -> {
            helper.assertEntityNotPresent(EntityType.EYE_OF_ENDER);
            helper.assertItemEntityPresent(Items.ENDER_EYE);
        });
    }

    public static void pendingMapNameWriteIsDeferred(GameTestHelper helper) {
        ItemStack pendingMap = CommonLogic.createManagedMap();
        Component itemName = Component.literal("Resolved Async Locator Map");
        Component customName = Component.literal("Resolved Async Locator Tooltip");
        LootContext context = new LootContext.Builder(
                        new LootParams.Builder(helper.getLevel()).create(LootContextParamSets.EMPTY))
                .create(Optional.empty());
        LootItemFunction setItemName = SetNameFunction.setName(itemName, SetNameFunction.Target.ITEM_NAME)
                .build();
        LootItemFunction setCustomName = SetNameFunction.setName(customName, SetNameFunction.Target.CUSTOM_NAME)
                .build();

        setItemName.apply(pendingMap, context);
        setCustomName.apply(pendingMap, context);

        helper.assertFalse(
                itemName.equals(pendingMap.get(DataComponents.ITEM_NAME)),
                Component.literal("Pending map name was written before locate completion"));
        helper.assertTrue(
                CommonLogic.isEmptyPendingMap(pendingMap),
                Component.literal("Expected the map to still be pending after set_name"));
        helper.assertTrue(
                pendingMap.get(DataComponents.CUSTOM_NAME) == null,
                Component.literal("Pending map custom name was written before locate completion"));

        CommonLogic.finalizeMap(
                pendingMap,
                helper.getLevel(),
                helper.absolutePos(new BlockPos(1, 1, 1)),
                2,
                MapDecorationTypes.RED_X,
                null);

        helper.assertTrue(
                itemName.equals(pendingMap.get(DataComponents.ITEM_NAME)),
                Component.literal("Stored item name was not applied by finalization"));
        helper.assertTrue(
                customName.equals(pendingMap.get(DataComponents.CUSTOM_NAME)),
                Component.literal("Stored custom name was not applied by finalization"));
        helper.succeed();
    }

    public static void pendingMapNamedBySetComponentsShowsWorking(GameTestHelper helper) {
        ItemStack pendingMap = CommonLogic.createManagedMap();
        UUID id = CommonLogic.getTrackingUUID(pendingMap);
        LootContext context = new LootContext.Builder(
                        new LootParams.Builder(helper.getLevel()).create(LootContextParamSets.EMPTY))
                .create(Optional.empty());

        SetComponentsFunction.setComponent(DataComponents.ITEM_NAME, Component.literal("Datapack Map"))
                .build()
                .apply(pendingMap, context);
        CompoundTag custom = new CompoundTag();
        custom.putInt("foo", 1);
        SetComponentsFunction.setComponent(DataComponents.CUSTOM_DATA, CustomData.of(custom))
                .build()
                .apply(pendingMap, context);

        helper.assertTrue(
                Component.translatable("menu.working").equals(pendingMap.get(DataComponents.ITEM_NAME)),
                Component.literal("set_components overwrote the Working... placeholder"));
        helper.assertTrue(
                CommonLogic.isEmptyPendingMap(pendingMap),
                Component.literal("set_components dropped the pending map state"));
        CompoundTag stored = pendingMap.get(DataComponents.CUSTOM_DATA).copyTag();
        helper.assertTrue(
                stored.getInt("foo").orElse(0) == 1, Component.literal("set_components custom data was not applied"));

        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        player.getInventory().setItem(0, pendingMap);
        PendingMaps.recordFound(
                id, helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)), 2, MapDecorationTypes.RED_X, null);

        PendingMaps.observe(player);

        helper.assertTrue(
                Component.literal("Datapack Map").equals(pendingMap.get(DataComponents.ITEM_NAME)),
                Component.literal("Stored set_components name was not applied by finalization"));
        helper.assertFalse(
                CommonLogic.isEmptyPendingMap(pendingMap), Component.literal("Expected the map to be finished"));
        helper.succeed();
    }

    public static void pendingMapCannotBePickedUp(GameTestHelper helper) {
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        SimpleContainer container = new SimpleContainer(CommonLogic.createManagedMap());
        Slot slot = new Slot(container, 0, 0, 0);

        helper.assertFalse(slot.mayPickup(player), Component.literal("Pending map slot allowed pickup"));

        container.setItem(0, new ItemStack(Items.FILLED_MAP));
        helper.assertTrue(slot.mayPickup(player), Component.literal("Ordinary filled map slot blocked pickup"));
        helper.succeed();
    }

    public static void eyeOfEnderSuccessfulResultSignalsToBlockPosition(GameTestHelper helper) {
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        EyeOfEnder eye = helper.spawn(EntityType.EYE_OF_ENDER, new BlockPos(1, 3, 1));
        BlockPos target = eye.blockPosition().offset(4, 2, 3);

        EnderEyeItemLogic.completeSuccessfulLocate(player, eye, (EnderEyeItem) Items.ENDER_EYE, target);

        helper.assertTrue(
                Vec3.atLowerCornerOf(target).equals(((EyeOfEnderData) eye).getSignalTarget()),
                Component.literal("Expected the eye target to be the lower-corner Vec3 of the located BlockPos"));
        helper.succeed();
    }

    public static void locateCommandsCompleteAsynchronously(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        AtomicReference<Component> structureResponse = new AtomicReference<>();
        AtomicReference<Component> biomeResponse = new AtomicReference<>();

        try {
            int structureResult = dispatcher.execute(
                    "locate structure #minecraft:eye_of_ender_located",
                    server.createCommandSourceStack()
                            .withLevel(helper.getLevel())
                            .withPosition(Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 1, 1))))
                            .withSource(messageCollector(structureResponse)));
            int biomeResult = dispatcher.execute(
                    "locate biome minecraft:plains",
                    server.createCommandSourceStack()
                            .withLevel(helper.getLevel())
                            .withPosition(Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 1, 1))))
                            .withSource(messageCollector(biomeResponse)));
            helper.assertTrue(structureResult == 1, Component.literal("Structure command was not accepted"));
            helper.assertTrue(biomeResult == 1, Component.literal("Biome command was not accepted"));
        } catch (Exception exception) {
            helper.fail(Component.literal("Locate command failed to start: " + exception.getMessage()));
            return;
        }

        helper.succeedWhen(() -> {
            Component structureMessage = structureResponse.get();
            Component biomeMessage = biomeResponse.get();
            helper.assertTrue(structureMessage != null, Component.literal("Structure locate sent no completion"));
            helper.assertTrue(biomeMessage != null, Component.literal("Biome locate sent no completion"));
            helper.assertTrue(
                    TextColor.fromLegacyFormat(ChatFormatting.RED)
                            .equals(structureMessage.getStyle().getColor()),
                    Component.literal("Expected the unavailable structure to report failure"));
            helper.assertFalse(
                    TextColor.fromLegacyFormat(ChatFormatting.RED)
                            .equals(biomeMessage.getStyle().getColor()),
                    Component.literal("Expected plains biome locate to report success"));
        });
    }

    private static CommandSource messageCollector(AtomicReference<Component> response) {
        return new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                response.set(message);
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };
    }

    public static void finalizeMapProducesUsableMap(GameTestHelper helper) {
        ItemStack stack = CommonLogic.createManagedMap();
        helper.assertTrue(
                CommonLogic.isEmptyPendingMap(stack), Component.literal("Expected a fresh managed map to be pending"));
        helper.assertTrue(
                stack.get(DataComponents.MAP_ID) == null,
                Component.literal("Pending managed map unexpectedly allocated persistent map data"));

        CommonLogic.finalizeMap(
                stack,
                helper.getLevel(),
                helper.absolutePos(new BlockPos(1, 1, 1)),
                2,
                MapDecorationTypes.RED_X,
                Component.literal("Async Locator Test Map"));

        helper.assertTrue(
                !CommonLogic.isEmptyPendingMap(stack),
                Component.literal("Expected the pending state to be cleared after finalizing"));
        helper.assertTrue(
                stack.get(DataComponents.MAP_ID) != null,
                Component.literal("Expected the finalized map to have a map id"));
        helper.assertTrue(
                helper.getLevel().getMapData(stack.get(DataComponents.MAP_ID)) != null,
                Component.literal("Expected the finalized map id to resolve to saved map data"));
        helper.succeed();
    }

    public static void dolphinSurvivesTicking(GameTestHelper helper) {
        for (int x = 0; x <= 2; x++) {
            for (int z = 0; z <= 2; z++) {
                helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
            }
        }
        Dolphin dolphin = helper.spawn(EntityType.DOLPHIN, new BlockPos(1, 2, 1));
        dolphin.setGotFish(true);
        helper.runAfterDelay(20, () -> {
            helper.assertTrue(dolphin.isAlive(), Component.literal("Expected the dolphin to still be alive"));
            helper.succeed();
        });
    }

    private static boolean containsPendingMap(ChestBlockEntity chest) {
        for (int i = 0; i < chest.getContainerSize(); i++) {
            if (CommonLogic.isEmptyPendingMap(chest.getItem(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsPendingMapWithId(ChestBlockEntity chest) {
        for (int i = 0; i < chest.getContainerSize(); i++) {
            ItemStack stack = chest.getItem(i);
            if (CommonLogic.isEmptyPendingMap(stack) && stack.get(DataComponents.MAP_ID) != null) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsItem(ChestBlockEntity chest, net.minecraft.world.item.Item item) {
        for (int i = 0; i < chest.getContainerSize(); i++) {
            if (chest.getItem(i).is(item)) {
                return true;
            }
        }
        return false;
    }
}
