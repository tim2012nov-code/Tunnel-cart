package com.example.tunnelcart;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.PoweredRailBlock;
import net.minecraft.entity.vehicle.AbstractMinecartEntity;
import net.minecraft.server.world.ChunkTicketType;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * Own movement of ordinary minecarts on rails, replacing the vanilla rail step. The cart is carried along the
 * rails block by block for as far as it travels in a tick, so it follows curves and slopes at any speed.
 * Speed is a velocity in blocks per tick; the cart covers exactly that distance per tick (also with a rider).
 * There is no drag and an unpowered powered rail does not brake: once accelerated, the cart keeps its speed on
 * straights. Powered rails accelerate it, the rider's W / S push it ({@link CartControl}).
 * Before a curve the speed drops to the vanilla 8 blocks/s, on slopes (and just before them) to 50 blocks/s.
 * A powered rail accelerates strongly (BOOST_BASE + BOOST_REL * speed per tick).
 */
public final class CartEngine {
    private static final double CURVE_SPEED = 0.4;
    private static final double SLOPE_SPEED = 2.5;      // 50 blocks/s on slopes
    private static final double GRAVITY = 0.0078125;
    private static final double RUNWAY_TICKS = 5.0;     // the cart never goes faster than its loaded runway covers in this many ticks
    private static final double BOOST_BASE = Accel.BOOST_BASE;   // powered rail: blocks/tick gained per tick at low speed (6 b/s per tick)
    private static final double BOOST_REL = Accel.BOOST_REL;     // ... plus this share of the current speed (so it keeps pulling at 300+ b/s)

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
        // the rider's W / S push along the rail
        double[] pushed = CartControl.apply(c, axis, vx, vz);
        vx = pushed[0]; vz = pushed[1];
        if (vx * axis[0] + vz * axis[1] < 0) { axis[0] = -axis[0]; axis[1] = -axis[1]; }
        mag = Math.hypot(vx, vz);
        dx = axis[0]; dz = axis[1];

        if (unpowered && mag < 0.03) mag = 0.0;                      // a (nearly) stopped cart stays put on an unpowered rail
        double cap = TunnelCartConfig.vanillaSpeed() / 20.0;
        if (c.hasPassengers()) cap = Math.min(cap, TunnelCartConfig.riderSpeed() / 20.0);   // the rider's client must be able to follow
        mag = Math.min(mag, cap);

        double carry = 1.0;
        // a curve within reach (this tick's way and a little more): slow down to what a curve can take
        double reach = carry * mag + 1.5;
        RailWalker.Result ahead = walker.walk(pos.getX(), pos.getY(), pos.getZ(), c.getX(), c.getZ(), dx, dz, reach);
        if (ahead.curveAt < reach) mag = Math.min(mag, CURVE_SPEED);
        else if (ahead.slopeAt < reach || shape.ascending()) mag = Math.min(mag, SLOPE_SPEED);

        // never outrun the loaded world: the chunks ahead are requested, and the speed follows what is loaded
        mag = limitByLoadedChunks(w, c, dx, dz, mag);

        RailWalker.Result r = walker.walk(pos.getX(), pos.getY(), pos.getZ(), c.getX(), c.getZ(), dx, dz, carry * mag);
        c.setPosition(r.x, r.y + 0.0625, r.z);
        dx = r.dirX; dz = r.dirZ;

        if (r.derailed) mag *= 0.6;                                  // end of the rails / unloaded chunk: do not keep pushing against it
        if (c.isTouchingWater()) mag *= 0.95;                        // only water slows the cart down
        // a powered rail accelerates: the one the cart started this tick on or the one it has reached (fast carts skip many rails per tick)
        boolean boost = powered;
        if (!boost && (r.bx != pos.getX() || r.by != pos.getY() || r.bz != pos.getZ())) {
            BlockPos ep = new BlockPos(r.bx, r.by, r.bz);
            if (w.isChunkLoaded(ep)) {
                BlockState es = w.getBlockState(ep);
                boost = es.isOf(Blocks.POWERED_RAIL) && es.get(PoweredRailBlock.POWERED);
            }
        }
        if (boost && mag > 0.01) {
            double lim = (ahead.curveAt < reach) ? CURVE_SPEED : (ahead.slopeAt < reach || shape.ascending()) ? SLOPE_SPEED : cap;
            if (mag < lim) mag = Math.min(lim, mag + BOOST_BASE + BOOST_REL * mag);
        }

        st.tc$set(mag, dx, dz);
        c.setVelocity(dx * mag, 0.0, dz * mag);
        return true;
    }

    /**
     * Keeps the chunks along the way (about 14 ticks of travel) loading and returns the speed the loaded runway allows.
     * Without this a fast cart reaches chunks that are not there yet (the cart stalls, the rider's client freezes and
     * jerks back and forth) because chunks cannot be loaded and sent at hundreds of blocks per second.
     */
    private static double limitByLoadedChunks(World w, AbstractMinecartEntity c, double dx, double dz, double mag) {
        if (!(w instanceof ServerWorld sw) || mag < 0.5) return mag;
        double look = Math.max(48.0, mag * 14.0);
        double runway = look;
        boolean blocked = false;
        int prevX = Integer.MIN_VALUE, prevZ = Integer.MIN_VALUE;
        int by = c.getBlockY();
        for (double d = 0; d <= look + 8; d += 8) {
            int bx = MathHelper.floor(c.getX() + dx * d), bz = MathHelper.floor(c.getZ() + dz * d);
            int cx = bx >> 4, cz = bz >> 4;
            if (cx == prevX && cz == prevZ) continue;
            prevX = cx; prevZ = cz;
            sw.getChunkManager().addTicket(ChunkTicketType.POST_TELEPORT, new ChunkPos(cx, cz), 1, c.getId());
            if (!blocked && !w.isChunkLoaded(new BlockPos(bx, by, bz))) { blocked = true; runway = Math.min(runway, d); }
        }
        if (!blocked) return mag;
        double soft = runway / RUNWAY_TICKS;
        if (mag > soft) mag = Math.max(soft, mag * 0.9);   // brake gradually
        return Math.min(mag, Math.max(0.0, runway - 3.0));     // and never into the edge of the loaded world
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
