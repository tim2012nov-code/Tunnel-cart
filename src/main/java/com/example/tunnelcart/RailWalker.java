package com.example.tunnelcart;

/**
 * Walks along vanilla rails for a given distance, block after block, so a cart that covers several blocks per tick
 * still follows curves and slopes exactly (vanilla moves a cart in a straight line inside the block it started in).
 * Pure geometry: the world is reached through {@link Rails}. Distances are horizontal, in blocks.
 */
public final class RailWalker {
    /** Same names as net.minecraft.block.enums.RailShape. */
    public enum Shape {
        NORTH_SOUTH(0, 0, -1, 0, 0, 1), EAST_WEST(-1, 0, 0, 1, 0, 0),
        ASCENDING_EAST(-1, 0, 0, 1, 1, 0), ASCENDING_WEST(-1, 1, 0, 1, 0, 0),
        ASCENDING_NORTH(0, 1, -1, 0, 0, 1), ASCENDING_SOUTH(0, 0, -1, 0, 1, 1),
        SOUTH_EAST(0, 0, 1, 1, 0, 0), SOUTH_WEST(0, 0, 1, -1, 0, 0),
        NORTH_WEST(0, 0, -1, -1, 0, 0), NORTH_EAST(0, 0, -1, 1, 0, 0);

        /** The two ends of the rail: offsets (x, y, z) of the neighbouring block each end leads to (y = 1: the high end). */
        final int[] a, b;
        Shape(int ax, int ay, int az, int bx, int by, int bz) { a = new int[]{ax, ay, az}; b = new int[]{bx, by, bz}; }
        public boolean curved() { return this == SOUTH_EAST || this == SOUTH_WEST || this == NORTH_WEST || this == NORTH_EAST; }
        public boolean ascending() { return a[1] != 0 || b[1] != 0; }
    }

    public interface Rails {
        /** Shape of the rail in this block, null if there is no rail. */
        Shape shape(int x, int y, int z);
    }

    public static final class Result {
        public double x, y, z;      // end position (y = height of the rail surface line)
        public double dirX, dirZ;   // unit direction of travel at the end
        public int bx, by, bz;      // rail block at the end
        public boolean derailed;    // the rail ended (or is not connected) before the distance was covered
        public double curveAt = Double.POSITIVE_INFINITY; // path distance to the first curved rail met (0 = the start block)
        public double slopeAt = Double.POSITIVE_INFINITY; // path distance to the first sloped rail met (0 = the start block)
    }

    private final Rails rails;
    public RailWalker(Rails rails) { this.rails = rails; }

    /**
     * @param bx,by,bz rail block the cart is in
     * @param x,z      position inside it
     * @param dirX,dirZ direction of travel (any length; decides which way along the rail)
     * @param dist     distance to walk
     */
    public Result walk(int bx, int by, int bz, double x, double z, double dirX, double dirZ, double dist) {
        Result r = new Result();
        Shape s = rails.shape(bx, by, bz);
        double walked = 0;
        if (s == null) { fill(r, bx, by, bz, x, by, z, dirX, dirZ, true); return r; }
        int[] from = null;              // entry end of the current block (null: the start block, decided by direction)
        double t = 0;                   // position along the line of the current block, 0..1
        for (int guard = 0; guard < 400; guard++) {
            int[] e1, e2;
            if (from == null) {
                double ex = (s.b[0] - s.a[0]), ez = (s.b[2] - s.a[2]);
                boolean forward = dirX * ex + dirZ * ez >= 0;
                e1 = forward ? s.a : s.b; e2 = forward ? s.b : s.a;
            } else { e1 = from; e2 = (e1 == s.a) ? s.b : s.a; }
            double p1x = bx + 0.5 + e1[0] * 0.5, p1z = bz + 0.5 + e1[2] * 0.5;
            double p2x = bx + 0.5 + e2[0] * 0.5, p2z = bz + 0.5 + e2[2] * 0.5;
            double lx = p2x - p1x, lz = p2z - p1z, len = Math.hypot(lx, lz);
            if (from == null) t = ((x - p1x) * lx + (z - p1z) * lz) / (len * len);
            t = Math.max(0, Math.min(1, t));
            if (s.curved()) r.curveAt = Math.min(r.curveAt, walked);
            if (s.ascending()) r.slopeAt = Math.min(r.slopeAt, walked);
            double y1 = by + e1[1] * 0, y2 = by + e2[1];       // the high end is one block up
            if (e1[1] != 0) { y1 = by + 1; y2 = by; }
            double left = (1 - t) * len;
            if (dist - walked <= left) {
                double tt = t + (dist - walked) / len;
                fill(r, bx, by, bz, p1x + lx * tt, y1 + (y2 - y1) * tt, p1z + lz * tt, lx / len, lz / len, false);
                return r;
            }
            walked += left;
            // on to the next block through the end e2
            int nx = bx + e2[0], nz = bz + e2[2], ny = by + e2[1];
            Shape ns = rails.shape(nx, ny, nz);
            if (ns == null) { ny--; ns = rails.shape(nx, ny, nz); }
            int[] entry = null;
            if (ns != null) {
                if (ns.a[0] == -e2[0] && ns.a[2] == -e2[2]) entry = ns.a;
                else if (ns.b[0] == -e2[0] && ns.b[2] == -e2[2]) entry = ns.b;
            }
            if (entry == null) { fill(r, bx, by, bz, p2x, y2, p2z, lx / len, lz / len, true); return r; }
            bx = nx; by = ny; bz = nz; s = ns; from = entry; t = 0;
        }
        fill(r, bx, by, bz, x, by, z, dirX, dirZ, true);
        return r;
    }

    private static void fill(Result r, int bx, int by, int bz, double x, double y, double z, double dx, double dz, boolean derailed) {
        r.bx = bx; r.by = by; r.bz = bz; r.x = x; r.y = y; r.z = z; r.dirX = dx; r.dirZ = dz; r.derailed = derailed;
    }
}
