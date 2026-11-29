package com.example.tunnelcart.mixin;

import com.example.tunnelcart.CartEngine;
import com.example.tunnelcart.ExtensionCartEntity;
import com.example.tunnelcart.TcCart;
import com.example.tunnelcart.TunnelCartConfig;
import com.example.tunnelcart.TunnelCartEntity;
import net.minecraft.block.BlockState;
import net.minecraft.entity.vehicle.AbstractMinecartEntity;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Ordinary minecarts: the rail step is replaced by {@link CartEngine} when the engine is switched on in the settings. */
@Mixin(AbstractMinecartEntity.class)
public abstract class AbstractMinecartEntityMixin implements TcCart {
    @Unique private double tc$speed, tc$dx, tc$dz;

    @Override public double tc$getSpeed() { return tc$speed; }
    @Override public double tc$getDirX() { return tc$dx; }
    @Override public double tc$getDirZ() { return tc$dz; }
    @Override public void tc$set(double speed, double dirX, double dirZ) { tc$speed = speed; tc$dx = dirX; tc$dz = dirZ; }

    @Inject(method = "moveOnRail", at = @At("HEAD"), cancellable = true)
    private void tunnelcart$engine(BlockPos pos, BlockState state, CallbackInfo ci) {
        AbstractMinecartEntity self = (AbstractMinecartEntity) (Object) this;
        if (!TunnelCartConfig.vanillaEngine() || self.getWorld().isClient
                || self instanceof TunnelCartEntity || self instanceof ExtensionCartEntity) return;
        if (CartEngine.move(self, this, pos, state)) ci.cancel();
    }
}
