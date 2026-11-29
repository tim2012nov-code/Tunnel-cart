package com.example.tunnelcart;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.PoweredRailBlock;
import net.minecraft.entity.vehicle.AbstractMinecartEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * Own movement of ordinary minecarts on rails, replacing the vanilla rail step (and so also the limits of
 * High-Speed Rail). Same rules as vanilla (slopes, powered / unpowered rails, drag) but the cart is carried along the
 * rails block by block for as far as it travels in a tick, so it follows curves and slopes at any speed.
 * Speed is a velocity in blocks per tick (what a speed display shows); a carried cart covers 0.75 of it.
 * Before a curve the speed drops to the vanilla 8 blocks/s.
 */
public final class CartEngine {
    private static final double CURVE_SPEED = 0.4;
    private static final double GRAVITY = 0.0078125;

    private CartEngine() {}

    /** @return true when the vanilla step has to be skipped */
    public static boolean move(AbstractMinecartEntity c, TcCart st, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof AbstractRailBlock rb)) return false;
        World w = c.getWorld();
        RailWalker.Shape shape = RailWalker.Shape.valueOf(state.get(rb.getShapeProperty()).name());
        RailWalker walker = new RailWalker((x, y, z) -> {
            BlockPos p = new BlockPos(x, y, z);
            if (!w.isChunkLoaded(p)) return null;
            BlockState s = w.getBlockState(p);
            return s.getBlock() instanceof AbstractRailBlock r ? RailWalker.Shape.valueOf(s.get(r.getShapeProperty()).name()) : null;
        });
        c.fallDistance = 0;

        Vec3d vel = c.getVelocity();
        double vh = Math.hypot(vel.x, vel.z);
        double mag = st.tc$getSpeed();
        double dx = st.tc$getDirX(), dz = st.tc$getDirZ();
        if (vh < 1e-4) { mag = 0; }                                   // stopped (or blocked)
        else { if (mag < vh) mag = vh; dx = vel.x / vh; dz = vel.z / vh; }

        boolean powered = false, unpowered = false;
        if (state.isOf(Blocks.POWERED_RAIL)) { powered = state.get(PoweredRailBlock.POWERED); unpowered = !powered; }

        // slope: gravity along the rail
        double vx = dx * mag, vz = dz * mag;
        double g = c.isTouchingWater() ? GRAVITY * 0.2 : GRAVITY;
        if (shape.ascending()) {
            int[] hi = shape == RailWalker.Shape.ASCENDING_EAST ? new int[]{1, 0} : shape == RailWalker.Shape.ASCENDING_WEST ? new int[]{-1, 0}
                    : shape == RailWalker.Shape.ASCENDING_NORTH ? new int[]{0, -1} : new int[]{0, 1};
            vx -= hi[0] * g; vz -= hi[1] * g;
        }
        // along the rail: its direction in the sense of travel
        double[] axis = axis(shape);
        if (vx * axis[0] + vz * axis[1] < 0) { axis[0] = -axis[0]; axis[1] = -axis[1]; }
        mag = Math.hypot(vx, vz);
        dx = axis[0]; dz = axis[1];

        if (unpowered) mag = mag < 0.03 ? 0.0 : mag * 0.5;           // an unpowered powered rail brakes
        double cap = TunnelCartConfig.vanillaSpeed() / 20.0;
        mag = Math.min(mag, cap);

        double carry = c.hasPassengers() ? 0.75 : 1.0;
        // a curve within reach (this tick's way and a little more): slow down to what a curve can take
        double reach = carry * mag + 1.5;
        RailWalker.Result ahead = walker.walk(pos.getX(), pos.getY(), pos.getZ(), c.getX(), c.getZ(), dx, dz, reach);
        if (ahead.curveAt < reach) mag = Math.min(mag, CURVE_SPEED);

        RailWalker.Result r = walker.walk(pos.getX(), pos.getY(), pos.getZ(), c.getX(), c.getZ(), dx, dz, carry * mag);
        c.setPosition(r.x, r.y + 0.0625, r.z);
        dx = r.dirX; dz = r.dirZ;

        double drag = c.hasPassengers() ? 0.997 : 0.96;
        mag *= drag;
        if (c.isTouchingWater()) mag *= 0.95;
        if (powered && mag > 0.01) mag = Math.min(cap, mag + 0.06 + mag * (1.0 - drag));   // accelerates (and makes up for the drag)

        st.tc$set(mag, dx, dz);
        c.setVelocity(dx * mag, 0.0, dz * mag);
        return true;
    }

    /** Unit direction along the rail (from its first end to the second). */
    private static double[] axis(RailWalker.Shape s) {
        double ex = 0, ez = 0;
        switch (s) {
            case NORTH_SOUTH -> { ez = 1; }
            case EAST_WEST -> { ex = 1; }
            case ASCENDING_EAST, ASCENDING_WEST -> { ex = 1; }
            case ASCENDING_NORTH, ASCENDING_SOUTH -> { ez = 1; }
            case SOUTH_EAST -> { ex = 1; ez = -1; }
            case SOUTH_WEST -> { ex = -1; ez = -1; }
            case NORTH_WEST -> { ex = -1; ez = 1; }
            case NORTH_EAST -> { ex = 1; ez = 1; }
        }
        double l = Math.hypot(ex, ez);
        return new double[]{ex / l, ez / l};
    }
}
