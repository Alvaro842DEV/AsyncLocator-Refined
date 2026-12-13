package brightspark.asynclocator.logic;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.saveddata.maps.MapDecorationType;
import org.jetbrains.annotations.Nullable;

/**
 * The settings a pending map needs to rerun its locate when the in-flight search was lost
 * (server restart, unloaded villager, rejected queue...). Stored in the item's custom data.
 */
public record MapSearch(
        ResourceKey<Level> dimension,
        BlockPos origin,
        TagKey<Structure> structures,
        int radius,
        boolean skipKnown,
        int zoom,
        Holder<MapDecorationType> decoration) {

    public void writeTo(ItemStack stack) {
        ResourceKey<MapDecorationType> decorationKey = decoration.unwrapKey().orElse(null);
        if (decorationKey == null) return;
        CompoundTag search = new CompoundTag();
        search.putString("dimension", dimension.location().toString());
        search.putIntArray("origin", new int[] {origin.getX(), origin.getY(), origin.getZ()});
        search.putString("structures", structures.location().toString());
        search.putInt("radius", radius);
        search.putBoolean("skip_known", skipKnown);
        search.putByte("zoom", (byte) zoom);
        search.putString("decoration", decorationKey.location().toString());
        CommonLogic.updateAsyncLocatorTag(stack, tag -> {
            tag.put(CommonLogic.SEARCH_SETTINGS_KEY, search);
            return tag;
        });
    }

    public static @Nullable MapSearch read(ItemStack stack) {
        CompoundTag tag = CommonLogic.getAsyncLocatorTag(stack);
        CompoundTag search = tag == null
                ? null
                : tag.getCompound(CommonLogic.SEARCH_SETTINGS_KEY).orElse(null);
        if (search == null) return null;
        ResourceLocation dimensionId = parseId(search.getString("dimension").orElse(null));
        int[] origin = search.getIntArray("origin").orElse(null);
        ResourceLocation structuresId = parseId(search.getString("structures").orElse(null));
        Integer radius = search.getInt("radius").orElse(null);
        Boolean skipKnown = search.getBoolean("skip_known").orElse(null);
        Byte zoom = search.getByte("zoom").orElse(null);
        ResourceLocation decorationId = parseId(search.getString("decoration").orElse(null));
        if (dimensionId == null
                || origin == null
                || origin.length != 3
                || structuresId == null
                || radius == null
                || skipKnown == null
                || zoom == null
                || decorationId == null) {
            return null;
        }
        Holder<MapDecorationType> decoration =
                BuiltInRegistries.MAP_DECORATION_TYPE.get(decorationId).orElse(null);
        if (decoration == null) return null;
        return new MapSearch(
                ResourceKey.create(Registries.DIMENSION, dimensionId),
                new BlockPos(origin[0], origin[1], origin[2]),
                TagKey.create(Registries.STRUCTURE, structuresId),
                radius,
                skipKnown,
                zoom,
                decoration);
    }

    private static @Nullable ResourceLocation parseId(@Nullable String raw) {
        return raw == null ? null : ResourceLocation.tryParse(raw);
    }
}
