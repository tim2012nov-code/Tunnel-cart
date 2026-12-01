package com.example.tunnelcart.mixin;

import net.minecraft.entity.EntityType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ordinary minecarts are sent to clients every tick instead of every 3rd. At hundreds of blocks per second a cart
 * is a long way from the last position the client was told about, which showed as jerking back and forth.
 */
@Mixin(EntityType.class)
public abstract class EntityTypeMixin {
    @Inject(method = "getTrackTickInterval", at = @At("RETURN"), cancellable = true)
    private void tunnelcart$minecartEveryTick(CallbackInfoReturnable<Integer> cir) {
        if ((Object) this == EntityType.MINECART) cir.setReturnValue(1);
    }
}
