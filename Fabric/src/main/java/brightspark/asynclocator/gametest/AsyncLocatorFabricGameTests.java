package brightspark.asynclocator.gametest;

import static brightspark.asynclocator.gametest.AsyncLocatorGameTestLogic.CHUNK_LOADING_MAX_TICKS;
import static brightspark.asynclocator.gametest.AsyncLocatorGameTestLogic.EMPTY_STRUCTURE;
import static brightspark.asynclocator.gametest.AsyncLocatorGameTestLogic.MAX_TICKS;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.gametest.framework.GameTestHelper;

public final class AsyncLocatorFabricGameTests {
    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void statusAndReloadCommandsExecute(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.statusAndReloadCommandsExecute(
                helper, FabricLoader.getInstance().getConfigDir().resolve("asynclocator.properties"));
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void structureLocateCompletes(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.structureLocateCompletes(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void coalescedLocateSurvivesSiblingCancel(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.coalescedLocateSurvivesSiblingCancel(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void biomeLocateFindsPlains(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.biomeLocateFindsPlains(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void interruptedBiomeLocateStopsBeforeSampling(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.interruptedBiomeLocateStopsBeforeSampling(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void interruptedStructureCheckStopsBeforeStorage(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.interruptedStructureCheckStopsBeforeStorage(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void locateWorkerLoadsStructureChunkItself(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.locateWorkerLoadsStructureChunkItself(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void mapPreviewColorsMatchVanilla(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.mapPreviewColorsMatchVanilla(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void mapPreviewSamplesVanillaBiomesOffThread(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.mapPreviewSamplesVanillaBiomesOffThread(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void finishedMapUsesPreparedPreview(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.finishedMapUsesPreparedPreview(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void locateResultIsPreparedOffServerThread(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.locateResultIsPreparedOffServerThread(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void explorationMapInvalidatesWhenNothingFound(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.explorationMapInvalidatesWhenNothingFound(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void merchantMapInvalidatesWhenNothingFound(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.merchantMapInvalidatesWhenNothingFound(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void copiedPendingMapsShareTheFinishedMapId(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.copiedPendingMapsShareTheFinishedMapId(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void copiedPendingMapBecomesPlainMapWhenSearchFailed(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.copiedPendingMapBecomesPlainMapWhenSearchFailed(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void pendingMerchantOfferIsFinishedWhileTrading(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.pendingMerchantOfferIsFinishedWhileTrading(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void orphanedPendingMapRelaunchesSearch(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.orphanedPendingMapRelaunchesSearch(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void pendingMapWithoutSearchSettingsBecomesPlainMap(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.pendingMapWithoutSearchSettingsBecomesPlainMap(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void orphanedMerchantMapIsResolved(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.orphanedMerchantMapIsResolved(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void eyeOfEnderRefundsWhenNothingFound(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.eyeOfEnderRefundsWhenNothingFound(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void eyeOfEnderSuccessfulResultSignalsToBlockPosition(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.eyeOfEnderSuccessfulResultSignalsToBlockPosition(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void pendingMapNamedBySetComponentsShowsWorking(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.pendingMapNamedBySetComponentsShowsWorking(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void pendingMapNameWriteIsDeferred(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.pendingMapNameWriteIsDeferred(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void pendingMapCannotBePickedUp(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.pendingMapCannotBePickedUp(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = CHUNK_LOADING_MAX_TICKS)
    public void locateCommandsCompleteAsynchronously(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.locateCommandsCompleteAsynchronously(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void finalizeMapProducesUsableMap(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.finalizeMapProducesUsableMap(helper);
    }

    @GameTest(structure = EMPTY_STRUCTURE, maxTicks = MAX_TICKS)
    public void dolphinSurvivesTicking(GameTestHelper helper) {
        AsyncLocatorGameTestLogic.dolphinSurvivesTicking(helper);
    }
}
