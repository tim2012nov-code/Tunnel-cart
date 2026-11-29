package com.example.tunnelcart;

import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.vehicle.AbstractMinecartEntity;
import net.minecraft.util.math.Vec3d;

/**
 * Control of an ordinary minecart by its rider. W pushes the cart along the rail towards where the rider looks,
 * S pushes it the other way. If the rider looks across the rail, W pushes in the direction of travel, S against it.
 * It is a gentle push that only works up to {@link #MAX_SPEED} (10 blocks/s): a cart that is faster than that is
 * left alone, so W / S never brake a cart that was accelerated by powered rails.
 */
public final class CartControl {
    private static final double MAX_SPEED = 0.5;    // 10 blocks/s
    private static final double PUSH = 0.02;        // blocks / tick per tick (0.4 b/s per tick, 10 b/s in 1.25 s)

    private CartControl() {}

    /** @param axis unit direction of the rail; @return the horizontal velocity {x, z} after the push */
    public static double[] apply(AbstractMinecartEntity cart, double[] axis, double vx, double vz) {
        Entity rider = cart.getFirstPassenger();
        if (!(rider instanceof LivingEntity living)) return new double[]{vx, vz};
        if (Math.hypot(vx, vz) >= MAX_SPEED) return new double[]{vx, vz};   // fast: no push, no braking
        float input = living.forwardSpeed;                       // W > 0, S < 0 (sent by the client while riding)
        if (Math.abs(input) < 0.05f) return new double[]{vx, vz};

        Vec3d look = rider.getRotationVector();
        double ll = Math.hypot(look.x, look.z);
        double dot = ll > 1.0E-3 ? (look.x * axis[0] + look.z * axis[1]) / ll : 0.0;
        double sense;                                            // which way along the axis "forward" is
        if (Math.abs(dot) > 0.25) sense = dot > 0 ? 1.0 : -1.0;
        else sense = vx * axis[0] + vz * axis[1] >= 0 ? 1.0 : -1.0;
        double dir = sense * (input > 0 ? 1.0 : -1.0);
        double nx = vx + axis[0] * dir * PUSH, nz = vz + axis[1] * dir * PUSH;
        double n = Math.hypot(nx, nz);
        if (n > MAX_SPEED) { nx *= MAX_SPEED / n; nz *= MAX_SPEED / n; }
        return new double[]{nx, nz};
    }
}
