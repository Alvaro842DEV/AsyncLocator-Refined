package brightspark.asynclocator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import brightspark.asynclocator.logic.CommonLogic;
import brightspark.asynclocator.logic.MapSearch;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class MapSearchTest {
    @BeforeAll
    static void bootstrapRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static MapSearch sample() {
        return new MapSearch(
                Level.OVERWORLD,
                new BlockPos(10, 64, -20),
                StructureTags.ON_TREASURE_MAPS,
                50,
                true,
                2,
                MapDecorationTypes.RED_X);
    }

    @Test
    void writtenSearchRoundTripsThroughItemData() {
        ItemStack stack = new ItemStack(Items.FILLED_MAP);
        MapSearch search = sample();

        search.writeTo(stack);

        assertEquals(search, MapSearch.read(stack));
    }

    @Test
    void searchWithMissingFieldReadsAsNull() {
        ItemStack stack = new ItemStack(Items.FILLED_MAP);
        sample().writeTo(stack);
        CommonLogic.updateAsyncLocatorTag(stack, tag -> {
            tag.getCompound(CommonLogic.SEARCH_SETTINGS_KEY).orElseThrow().remove("radius");
            return tag;
        });

        assertNull(MapSearch.read(stack));
    }

    @Test
    void searchWithUnknownDecorationReadsAsNull() {
        ItemStack stack = new ItemStack(Items.FILLED_MAP);
        sample().writeTo(stack);
        CommonLogic.updateAsyncLocatorTag(stack, tag -> {
            tag.getCompound(CommonLogic.SEARCH_SETTINGS_KEY)
                    .orElseThrow()
                    .putString("decoration", "minecraft:not_a_decoration");
            return tag;
        });

        assertNull(MapSearch.read(stack));
    }

    @Test
    void stackWithoutDataReadsAsNull() {
        assertNull(MapSearch.read(new ItemStack(Items.FILLED_MAP)));
        assertNull(MapSearch.read(ItemStack.EMPTY));
    }
}
