package com.example.tunnelcart;

/**
 * Speed of the tunnel cart along its path (pure logic, no Minecraft): the slider speed, slowed by the shape of the
 * path (corner, slopes, the end) with constant braking / acceleration, and by the lead over the building.
 * Speeds are in blocks per tick (1 block/tick = 20 blocks/s), positions in nodes of the path.
 */
public final class SpeedEngine {
    public static final double TURN_SPEED = 0.375;   // 7.5 blocks/s at the corner
    public static final double SLOPE_SPEED = 0.5;    // 10 blocks/s on slopes
    /** The cart uses at most 1/PACE_TICKS of its lead over the building per tick, so it eases off smoothly when the building stalls. */
    public static final double PACE_TICKS = 4.0;

    public static final class State {
        public double prog;      // position along the path (nodes)
        public double v;         // current speed
        public double vProfile, vPace;   // the two limits of the last step (for the pace message)
    }

    private SpeedEngine() {}

    /** Braking that fits into the slowing zone: from the slider speed down to the corner speed within `brakeLen` blocks. */
    public static double decel(double vmax, int brakeLen) {
        return Math.max(0.05, (vmax * vmax - TURN_SPEED * TURN_SPEED) / (2.0 * brakeLen));
    }

    public static double accel(double vmax) { return Math.max(0.1, vmax / 30.0); }

    /** The speed the path allows at position prog. */
    public static double profileLimit(PathPlan plan, double prog, double v, double vmax, double dec, double acc, int brakeLen) {
        double lim = vmax;
        int from = Math.max(0, (int) Math.floor(prog) - brakeLen - 2);
        int to = (int) Math.floor(prog) + brakeLen + 3;
        if (plan.hasTarget()) to = Math.min(to, plan.total());
        for (int i = from; i <= to; i++) {
            PathPlan.Node nd = plan.node(i);
            double cap;
            if (nd.corner) cap = TURN_SPEED;
            else if (nd.slope != PathPlan.Slope.FLAT) cap = SLOPE_SPEED;
            else continue;
            double d = i - prog;
            // coming up to it: one step ahead of the cart counts as already there (a tick can jump over the node)
            double dist = d >= 0 ? Math.max(0.0, d - v) : -d;
            lim = Math.min(lim, Math.sqrt(cap * cap + 2.0 * (d >= 0 ? dec : acc) * dist));
        }
        if (plan.hasTarget()) {                       // come to a stop exactly at the end
            double d = Math.max(0.0, plan.total() - prog);
            lim = Math.min(lim, Math.max(0.05, Math.sqrt(2.0 * dec * d)));
        }
        return lim;
    }

    /** One tick. built = nodes built so far, finished = the whole route is built. */
    public static void step(PathPlan plan, State s, int built, boolean finished, double cfgBps) {
        double vmax = cfgBps / 20.0;
        int brakeLen = plan.brake();
        double dec = decel(vmax, brakeLen), acc = accel(vmax);
        s.vProfile = profileLimit(plan, s.prog, s.v, vmax, dec, acc, brakeLen);
        // pace: the lead over the building (nodes) divided by PACE_TICKS. When chunks do not load and the building
        // stops, the speed falls off gradually (never a full-speed run to the end and a stop), and it picks up again by itself
        s.vPace = Math.max(0.0, (built - s.prog - (finished ? 0.0 : 1.0)) / (finished ? 1.0 : PACE_TICKS));
        double target = Math.min(s.vProfile, s.vPace);
        double v = Math.min(s.v + acc, target);
        if (v < 1e-6) v = 0.0;
        double np = Math.min(s.prog + v, (double) built);
        if (plan.hasTarget()) np = Math.min(np, plan.total());
        s.v = Math.max(0.0, np - s.prog);
        s.prog = np;
    }
}
