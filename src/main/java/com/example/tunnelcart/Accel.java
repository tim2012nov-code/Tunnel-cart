package com.example.tunnelcart;

/**
 * How much power a track needs so that an ordinary minecart can get back up to the tunnel cart's speed after a
 * turn (7.5 b/s) or a slope (50 b/s). Pure logic, no Minecraft.
 *
 * A redstone torch powers its rail and, through the chain of powered rails, 8 more rails on EACH side, so one torch
 * covers {@link #SPAN} = 17 rails. The torch is put 8 rails into its stretch, so neighbouring torches (17 apart)
 * leave no gap. The faster the tunnel cart is set, the longer the cart needs to accelerate, the more torches there are.
 */
public final class Accel {
    public static final int SPAN = 17;              // rails powered by one torch: itself + 8 on each side
    public static final int FIRST = 8;              // the first torch of a stretch sits this many rails in
    public static final double BOOST_BASE = 0.3;    // powered rail: blocks/tick gained per tick at low speed
    public static final double BOOST_REL = 0.05;    // ... plus this share of the speed (see CartEngine)
    public static final int MAX_TORCHES = 40;

    private Accel() {}

    /** Distance in blocks a cart needs on powered rails to go from v0 to vmax (both blocks/tick). */
    public static double distance(double v0, double vmax) {
        double v = Math.min(v0, vmax), d = 0.0;
        for (int t = 0; t < 5000 && v < vmax * 0.98; t++) {
            d += v;                                   // the cart moves, then the rail boosts it (as in CartEngine)
            v = Math.min(vmax, v + BOOST_BASE + BOOST_REL * v);
        }
        return d;
    }

    /** Torches per acceleration stretch for a tunnel cart speed (blocks/s): enough rails for the slowest start (a turn). */
    public static int torchesFor(double bps) {
        double vmax = bps / 20.0;
        double d = Math.max(distance(SpeedEngine.TURN_SPEED, vmax), distance(SpeedEngine.SLOPE_SPEED, vmax));
        return Math.max(1, Math.min(MAX_TORCHES, (int) Math.ceil(d * 1.1 / SPAN)));
    }
}
