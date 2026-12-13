package brightspark.asynclocator.mixins;

import brightspark.asynclocator.logic.CommonLogic;
import brightspark.asynclocator.platform.Services;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Optional;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.functions.SetComponentsFunction;
import net.minecraft.world.level.storage.loot.functions.SetNameFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SetComponentsFunction.class)
public abstract class SetComponentsFunctionMixin {
    @WrapOperation(
            method =
                    "run(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/storage/loot/LootContext;)Lnet/minecraft/world/item/ItemStack;",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/world/item/ItemStack;applyComponentsAndValidate(Lnet/minecraft/core/component/DataComponentPatch;)V"))
    private void asyncLocator$keepPendingStateThroughSetComponents(
            ItemStack stack,
            DataComponentPatch patch,
            Operation<Void> original,
            ItemStack runStack,
            LootContext context) {
        if (!Services.CONFIG.explorationMapEnabled() || !CommonLogic.isEmptyPendingMap(stack)) {
            original.call(stack, patch);
            return;
        }

        // The patch may replace or remove custom_data, which would orphan the map forever
        CompoundTag savedKeys = CommonLogic.copyAsyncLocatorKeys(stack);
        original.call(stack, patch);
        if (savedKeys != null) {
            CommonLogic.restoreAsyncLocatorKeys(stack, savedKeys);
        }

        // Names written by the patch are deferred, and the placeholder stays in the meantime
        boolean namesTouched = false;
        Optional<? extends Component> itemName = patch.get(DataComponents.ITEM_NAME);
        if (itemName != null) {
            namesTouched = true;
            itemName.ifPresent(name -> CommonLogic.storePendingName(
                    stack,
                    SetNameFunction.Target.ITEM_NAME,
                    name,
                    context.getLevel().registryAccess()));
        }
        Optional<? extends Component> customName = patch.get(DataComponents.CUSTOM_NAME);
        if (customName != null) {
            namesTouched = true;
            customName.ifPresent(name -> CommonLogic.storePendingName(
                    stack,
                    SetNameFunction.Target.CUSTOM_NAME,
                    name,
                    context.getLevel().registryAccess()));
        }
        if (namesTouched) {
            CommonLogic.restorePlaceholderName(stack);
        }
    }
}
