package com.example.tunnelcart;

import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.vehicle.AbstractMinecartEntity;
import net.minecraft.util.math.Vec3d;

/**
 * Control of an ordinary minecart by its rider. W pushes the cart along the rail towards where the rider looks,
 * S pushes it the other way (so it brakes first and then drives backwards). If the rider looks across the rail,
 * the cart is pushed in its direction of travel (W) or against it (S).
 */
public final class CartControl {
    private static final double BASE_PUSH = 0.06;   // blocks / tick per tick, like a powered rail
    private static final double REL_PUSH = 0.02;    // grows with the speed, so braking from 300 b/s takes seconds, not minutes

    private CartControl() {}

    /** @param axis unit direction of the rail; @return the horizontal velocity {x, z} after the push */
    public static double[] apply(AbstractMinecartEntity cart, double[] axis, double vx, double vz) {
        Entity rider = cart.getFirstPassenger();
        if (!(rider instanceof LivingEntity living)) return new double[]{vx, vz};
        float input = living.forwardSpeed;                       // W > 0, S < 0 (sent by the client while riding)
        if (Math.abs(input) < 0.05f) return new double[]{vx, vz};

        Vec3d look = rider.getRotationVector();
        double ll = Math.hypot(look.x, look.z);
        double dot = ll > 1.0E-3 ? (look.x * axis[0] + look.z * axis[1]) / ll : 0.0;
        double sense;                                            // which way along the axis "forward" is
        if (Math.abs(dot) > 0.25) sense = dot > 0 ? 1.0 : -1.0;
        else sense = vx * axis[0] + vz * axis[1] >= 0 ? 1.0 : -1.0;
        double dir = sense * (input > 0 ? 1.0 : -1.0);
        double push = BASE_PUSH + REL_PUSH * Math.hypot(vx, vz);
        return new double[]{vx + axis[0] * dir * push, vz + axis[1] * dir * push};
    }
}
