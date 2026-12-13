package brightspark.asynclocator.mixins;

import net.minecraft.world.inventory.MerchantContainer;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.trading.Merchant;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MerchantMenu.class)
public interface MerchantMenuAccess {
    @Accessor("trader")
    Merchant asyncLocator$getTrader();

    @Accessor("tradeContainer")
    MerchantContainer asyncLocator$getTradeContainer();
}
