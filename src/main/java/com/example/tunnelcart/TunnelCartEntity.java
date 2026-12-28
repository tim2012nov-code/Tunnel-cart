package com.example.tunnelcart;

import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory;
import net.minecraft.block.*;
import net.minecraft.block.enums.RailShape;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.entity.vehicle.ChestMinecartEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ChunkTicketType;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.network.packet.s2c.play.ClearTitleS2CPacket;
import net.minecraft.network.packet.s2c.play.SubtitleS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleFadeS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleS2CPacket;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class TunnelCartEntity extends ChestMinecartEntity {
    private static final TagKey<Block> C_ORES = TagKey.of(RegistryKeys.BLOCK, new Identifier("c", "ores"));
    private static final int FLAGS = Block.NOTIFY_LISTENERS;
    private static final long BUILD_NANOS = 30_000_000L; // time the building may take per tick (keeps the server at 20 TPS)

    private PathPlan plan = null;
    private int built = 0;
    private int lastProg = 0;
    private final DetourPlanner planner = new DetourPlanner();
    private boolean running = false;
    private boolean torches = false;
    private int tx, ty, tz;
    private UUID extUuid = null;
    private static final int ALERT_STAY = 100;      // an alert stays on screen for 5 seconds
    private static final int ALERT_REPEAT = 600;    // a problem that stays is announced again every 30 seconds
    private String alertKey = null;               // what is on screen now (null = nothing of ours)
    private int alertAge = 0;
    // speed engine: the cart is moved along the path by the mod itself (no vanilla rail physics, no High-Speed Rail)
    private double prog = 0.0;          // position along the path in nodes
    private boolean progInit = false;
    private double engineV = 0.0;       // speed, blocks per tick
    private int paceAlertAge = -100000;
    private final SpeedEngine.State eng = new SpeedEngine.State();
    private Vec3d enginePos = null;      // where the engine puts the cart at the end of this tick
    private double[] engineDir = {0, 1};
    private String issue = null;
    private Object[] issueArgs = new Object[0];
    private Inventory pool = this;
    private final List<ItemStack> junk = new ArrayList<>();

    public TunnelCartEntity(EntityType<? extends TunnelCartEntity> type, World world) { super(type, world); }
    public TunnelCartEntity(World world, double x, double y, double z) {
        super(TunnelCartMod.TUNNEL_CART_ENTITY, world);
        setPosition(x, y, z);
    }

    public void setup(BlockPos origin, Direction heading) {
        plan = PathPlan.straight(origin, heading);
        built = 0; lastProg = 0; planner.reset(0);
    }
    public Direction getHeading() { return plan != null ? plan.heading() : Direction.NORTH; }
    public boolean isRunning() { return running; }
    public void toggleRunning() { running = !running; }
    public void stopRunning() { running = false; }
    public boolean isTorches() { return torches; }
    public void toggleTorches() { torches = !torches; }
    public UUID getExtUuid() { return extUuid; }
    public void setExtUuid(UUID id) { extUuid = id; }

    private ExtensionCartEntity getExt() {
        if (extUuid != null && getWorld() instanceof ServerWorld sw && sw.getEntity(extUuid) instanceof ExtensionCartEntity e && e.isAlive()) return e;
        return null;
    }

    private Inventory poolNow() {
        ExtensionCartEntity e = getExt();
        return e != null ? new PairInventory(this, e) : this;
    }

    // ------------------------------------------------------------ route by coordinates
    /** Called from the "by coordinates" menu. ty == null -> keep the current level. */
    public void startCoordinates(PlayerEntity player, int x, Integer y, int z) {
        if (plan == null) return;
        String err = null;
        try {
            PathPlan.Node front = plan.node(built);
            if (plan.hasTurn() && built > plan.turnIndex() && lastProg <= plan.turnIndex()) err = "coord_busy";
            else if (front.slope != PathPlan.Slope.FLAT) err = "coord_busy";
            else {
                PathPlan np = PathPlan.toTarget(front.pos, front.out, x, y != null ? y : front.pos.getY(), z, TunnelCartConfig.brake());
                plan = np; built = 0; lastProg = 0; planner.reset(0); progInit = false;
                tx = x; ty = np.origin().getY() + np.dy(); tz = z;
                running = true;
            }
        } catch (IllegalArgumentException ex) {
            err = ex.getMessage();
        }
        if (player instanceof ServerPlayerEntity sp && getWorld() instanceof ServerWorld sw)
            alert(sw, java.util.List.of(sp), err != null ? err : "coord_ok",
                    "coord_short".equals(err) ? new Object[]{TunnelCartConfig.brake(), TunnelCartConfig.brake() + 1, TunnelCartConfig.brake() + PathPlan.AFTER_CLIMB} : new Object[0]);
    }

    // ------------------------------------------------------------ GUI
    @Override
    public ActionResult interact(PlayerEntity player, Hand hand) { return openGui(player); }

    public ActionResult openGui(PlayerEntity player) {
        if (!getWorld().isClient) {
            TunnelCartEntity self = this;
            player.openHandledScreen(new ExtendedScreenHandlerFactory() {
                @Override public Text getDisplayName() { return Text.translatable("entity.tunnelcart.tunnel_cart"); }
                @Override public ScreenHandler createMenu(int id, PlayerInventory pi, PlayerEntity p) {
                    return new TunnelScreenHandler(id, pi, self.poolNow(), self);
                }
                @Override public void writeScreenOpeningData(ServerPlayerEntity p, PacketByteBuf buf) {
                    buf.writeInt(self.poolNow().size() / 9);
                    buf.writeInt(self.getId());
                }
            });
        }
        return ActionResult.success(getWorld().isClient);
    }

    // ------------------------------------------------------------ main loop
    @Override
    public void tick() {
        Vec3d before = getPos();
        enginePos = null;
        boolean hold = false;       // stalled: stay where we are (no rolling back down a slope)
        if (!getWorld().isClient && getWorld() instanceof ServerWorld sw) {
            if (plan == null || !running) {
                setVelocity(0, getVelocity().y, 0);
                hold = plan != null;
            } else {
                issue = null;
                issueArgs = new Object[0];
                pool = poolNow();
                double cfgSpeed = TunnelCartConfig.buildSpeed();
                int brakeLen = TunnelCartConfig.brakeFor(cfgSpeed);
                if (plan.brake() != brakeLen) plan.setBrake(brakeLen);
                plan.setTorches(Accel.torchesFor(cfgSpeed));     // torches per acceleration stretch follow the speed
                double vmax = cfgSpeed / 20.0;                  // blocks per tick
                if (!progInit) { prog = initialProg(); progInit = true; }
                lastProg = Math.max(0, Math.min(built, (int) Math.floor(prog)));

                // build ahead of the cart (never longer than the time budget, so the server keeps its tick rate)
                int perTick = (int) Math.ceil(vmax);
                // the lead over the cart has to cover PACE_TICKS ticks of travel, or the pace limit would cut the speed
                int target = (int) Math.floor(prog) + Math.max(12, (int) (perTick * SpeedEngine.PACE_TICKS) + 8);
                if (plan.hasTarget()) target = Math.min(target, plan.total());
                int budget = perTick + 3;
                long t0 = System.nanoTime();
                while (built < target && budget-- > 0 && System.nanoTime() - t0 < BUILD_NANOS) {
                    int detoursBefore = plan.detours().size();
                    if (!ensureDetour(sw, built + 1)) break;
                    if (plan.detours().size() > detoursBefore) announceDetour(sw, plan.detours().get(plan.detours().size() - 1));
                    if (!buildNode(sw, built + 1)) break;
                    built++;
                }
                requestChunks(sw, perTick);
                boolean finished = plan.hasTarget() && built >= plan.total();

                // speed engine: slider speed, slowed by the path (turns, slopes, the end) and by the lead over the building
                eng.prog = prog; eng.v = engineV;
                SpeedEngine.step(plan, eng, built, finished, cfgSpeed);
                prog = eng.prog; engineV = eng.v;
                double vProfile = eng.vProfile, vPace = eng.vPace;
                lastProg = Math.max(0, Math.min(built, (int) Math.floor(prog)));
                if (finished && prog >= plan.total() - 1e-6) {
                    running = false;
                    engineV = 0;
                    alert(sw, sw.getPlayers(pl -> pl.squaredDistanceTo(this) < 2500), "done", new Object[0]);
                }
                double[] at = plan.pathAt(prog), dr = plan.dirAt(prog);
                enginePos = new Vec3d(at[0], at[1] + 0.0625, at[2]);
                engineDir = dr;
                double speed = engineV;
                hold = false;
                // the building is slower than the slider: say what the real speed is
                if (vPace < Math.min(vProfile, vmax) * 0.85 && vmax > 0.5 && !finished && age - paceAlertAge >= ALERT_REPEAT && getFirstPassenger() != null) {
                    paceAlertAge = age;
                    alert(sw, sw.getPlayers(pl -> pl.squaredDistanceTo(this) < 2500), "pace",
                            new Object[]{String.format("%.0f", engineV * 20.0), String.format("%.0f", cfgSpeed)});
                }

                if (age % 20 == 0) flushJunk(sw);
                if (issue != null && speed < 0.05) {
                    String key = issue + java.util.Arrays.toString(issueArgs);
                    if (!key.equals(alertKey) || age - alertAge >= ALERT_REPEAT) {
                        alertKey = key; alertAge = age;
                        alert(sw, sw.getPlayers(pl -> pl.squaredDistanceTo(this) < 2500), issue, issueArgs);
                    }
                } else if (issue == null && alertKey != null) {          // the problem is gone: take the text off the screen
                    alertKey = null;
                    for (var p : sw.getPlayers(pl -> pl.squaredDistanceTo(this) < 2500)) p.networkHandler.sendPacket(new ClearTitleS2CPacket(true));
                }
            }
        }
        if (enginePos != null) setVelocity(0, 0, 0);      // the vanilla rail physics must not move a cart the engine drives
        super.tick();
        if (enginePos != null && !getWorld().isClient) {
            double dx = enginePos.x - before.x, dz = enginePos.z - before.z;
            setPosition(enginePos);
            setVelocity(engineDir[0] * engineV, 0, engineDir[1] * engineV);   // what a speed display shows
            if (dx * dx + dz * dz > 1e-6) setYaw((float) (Math.atan2(-dz, -dx) * 180.0 / Math.PI));
            enginePos = null;
            ExtensionCartEntity seat = getExt();
            if (seat != null) seat.follow(this);       // the seat cart moves in the same tick, so it never lags behind
        } else if (hold && !getWorld().isClient && getWorld().getBlockState(BlockPos.ofFloored(before)).isIn(net.minecraft.registry.tag.BlockTags.RAILS)) {
            setPosition(before); setVelocity(0, 0, 0);
        }
    }

    // ------------------------------------------------------------ chunks
    /**
     * Keeps the chunks along the planned path (about 14 ticks of travel and at least 48 blocks) loading. The building
     * needs the chunks around each node; asking early means the cart waits for chunks less often, and when it does
     * wait the pace limit of the speed engine slows it down smoothly instead of a run to the end and a stop.
     */
    private void requestChunks(ServerWorld sw, int perTick) {
        int look = Math.max(48, perTick * 14);
        if (plan.hasTarget()) look = Math.min(look, Math.max(0, plan.total() - built));
        int px = Integer.MIN_VALUE, pz = Integer.MIN_VALUE;
        for (int j = 0; j <= look + 8; j += 8) {
            int n = built + Math.min(j, look);
            BlockPos p = plan.node(n).pos;
            int cx = p.getX() >> 4, cz = p.getZ() >> 4;
            if (cx == px && cz == pz) continue;
            px = cx; pz = cz;
            sw.getChunkManager().addTicket(ChunkTicketType.POST_TELEPORT, new ChunkPos(cx, cz), 2, getId());
        }
    }

    // ------------------------------------------------------------ speed engine
    /** Where the cart is on the path when the engine starts (world loaded / first tick): node + distance past its centre. */
    private double initialProg() {
        Direction h0 = plan.heading();
        BlockPos o = plan.origin();
        double along0 = (getX() - o.getX() - 0.5) * h0.getOffsetX() + (getZ() - o.getZ() - 0.5) * h0.getOffsetZ();
        if (lastProg == 0 && along0 <= 0.0) return along0;
        PathPlan.Node n = plan.node(lastProg);
        double d = (getX() - n.pos.getX() - 0.5) * n.out.getOffsetX() + (getZ() - n.pos.getZ() - 0.5) * n.out.getOffsetZ();
        return lastProg + Math.max(-0.5, Math.min(0.5, d));
    }

    // ------------------------------------------------------------ alerts
    /**
     * Big coloured text in the middle of the screen (title + subtitle) with a sound, kept for 5 seconds.
     * A title is not touched by other mods' action-bar overlays (e.g. a speed display).
     * `key` is an issue / result name: lang keys tunnelcart.alert.<key> (subtitle) and tunnelcart.alert.title.<kind>.
     */
    private static void alert(ServerWorld w, List<ServerPlayerEntity> players, String key, Object[] args) {
        Formatting color; SoundEvent sound; float pitch = 1.0f; String kind;
        switch (key) {
            case "done" -> { color = Formatting.GREEN; sound = SoundEvents.ENTITY_PLAYER_LEVELUP; kind = "done"; }
            case "coord_ok" -> { color = Formatting.GREEN; sound = SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP; kind = "ok"; }
            case "need_rail", "need_cobbled", "need_plain_rail", "need_brake" -> { color = Formatting.GOLD; sound = SoundEvents.BLOCK_BELL_USE; kind = "stop"; }
            case "pace" -> { color = Formatting.AQUA; sound = SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP; pitch = 0.8f; kind = "pace"; }
            case "chunk" -> { color = Formatting.YELLOW; sound = SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP; pitch = 0.6f; kind = "stop"; }
            case "blocked", "blocked_path" -> { color = Formatting.RED; sound = SoundEvents.ENTITY_VILLAGER_NO; pitch = 0.8f; kind = "stop"; }
            default -> { color = Formatting.RED; sound = SoundEvents.ENTITY_VILLAGER_NO; kind = "error"; }   // coord_* errors
        }
        Text title = Text.translatable("tunnelcart.alert.title." + kind).formatted(color, Formatting.BOLD);
        Text sub = Text.translatable("tunnelcart.alert." + key, args).formatted(color);
        for (ServerPlayerEntity p : players) {
            p.networkHandler.sendPacket(new TitleFadeS2CPacket(5, ALERT_STAY, 20));
            p.networkHandler.sendPacket(new SubtitleS2CPacket(sub));
            p.networkHandler.sendPacket(new TitleS2CPacket(title));
            w.playSound(null, p.getBlockPos(), sound, SoundCategory.MASTER, 1.0f, pitch);
        }
    }

    // ------------------------------------------------------------ detours around existing tracks
    /** Tells the players why the cart suddenly slows down and goes up / down: an old track is in the way. */
    private void announceDetour(ServerWorld sw, PathPlan.Detour d) {
        Text msg = Text.translatable(d.sigma > 0 ? "tunnelcart.detour_over" : "tunnelcart.detour_under", plan.brake()).formatted(Formatting.GOLD);
        for (ServerPlayerEntity p : sw.getPlayers(pl -> pl.squaredDistanceTo(this) < 2500)) p.sendMessage(msg, false);
    }

    /** false = node n must not be built now (issue is set): waiting for chunks, or no way around an old track. */
    private boolean ensureDetour(ServerWorld w, int n) {
        DetourPlanner.Result r = planner.ensure(plan, terrain(w), n);
        if (r == DetourPlanner.Result.OK) return true;
        if (r == DetourPlanner.Result.CHUNK) { issue = "chunk"; return false; }
        issue = "blocked_path";
        BlockPos fr = planner.found();
        if (fr != null) issueArgs = new Object[]{fr.getX(), fr.getY(), fr.getZ()};
        return false;
    }

    private static DetourPlanner.Terrain terrain(ServerWorld w) {
        return new DetourPlanner.Terrain() {
            @Override public boolean loaded(int x, int z) { return w.isChunkLoaded(new BlockPos(x, 0, z)); }
            @Override public boolean poweredRail(int x, int y, int z) {
                BlockPos q = new BlockPos(x, y, z);
                return !w.isOutOfHeightLimit(q) && w.getBlockState(q).isOf(Blocks.POWERED_RAIL);
            }
            @Override public int bottomY() { return w.getBottomY(); }
            @Override public int topY() { return w.getTopY(); }
        };
    }

    // ------------------------------------------------------------ one path node
    /** 5 blocks of headroom on slopes (and next to them), 3 elsewhere. Returns the highest bore layer. */
    private int topOf(int k) { return plan.top(k); }

    private List<BlockPos> boreOf(int k) {
        PathPlan.Node nd = plan.node(k);
        int top = topOf(k);
        List<BlockPos> l = new ArrayList<>();
        BlockPos c = nd.pos;
        if (nd.corner) {
            for (int pu = -1; pu <= 1; pu++) for (int pv = -1; pv <= 1; pv++) for (int h = 0; h <= 2; h++)
                l.add(c.offset(nd.in, pu).offset(nd.out, pv).up(h));
        } else {
            Direction side = nd.out.rotateYClockwise();
            for (int a = -1; a <= 1; a++) for (int h = 0; h <= top; h++) l.add(c.offset(side, a).up(h));
        }
        return l;
    }

    private static RailShape ascending(Direction d) {
        switch (d) {
            case NORTH: return RailShape.ASCENDING_NORTH;
            case SOUTH: return RailShape.ASCENDING_SOUTH;
            case EAST: return RailShape.ASCENDING_EAST;
            default: return RailShape.ASCENDING_WEST;
        }
    }

    private static RailShape curve(Direction in, Direction out) {
        Direction a = in.getOpposite();
        boolean north = a == Direction.NORTH || out == Direction.NORTH;
        boolean south = a == Direction.SOUTH || out == Direction.SOUTH;
        boolean east = a == Direction.EAST || out == Direction.EAST;
        if (north && east) return RailShape.NORTH_EAST;
        if (north) return RailShape.NORTH_WEST;
        if (south && east) return RailShape.SOUTH_EAST;
        return RailShape.SOUTH_WEST;
    }

    /** floor = true for the h = -1 layer (slowing blocks live there). */
    private boolean shellAt(ServerWorld w, BlockPos p, boolean floor) {
        if (w.isOutOfHeightLimit(p)) return true;
        BlockState s = w.getBlockState(p);
        if (s.isOf(Blocks.DEEPSLATE) || s.isOf(Blocks.COBBLED_DEEPSLATE)) return true;
        if (floor && s.isOf(Blocks.COBBLESTONE)) return true; // slowing block of an earlier node
        if (s.isOf(Blocks.POWERED_RAIL)) return true;        // a track running next to ours is left alone
        if (s.hasBlockEntity() || s.getHardness(w, p) < 0) return true;
        if (!take(Items.COBBLED_DEEPSLATE)) { issue = "need_cobbled"; return false; }
        if (isWanted(s)) mine(w, p, s);
        w.setBlockState(p, Blocks.COBBLED_DEEPSLATE.getDefaultState(), FLAGS);
        return true;
    }

    private boolean buildNode(ServerWorld w, int k) {
        PathPlan.Node nd = plan.node(k);
        BlockPos c = nd.pos;
        Direction side = nd.out.rotateYClockwise();
        for (int sx = -3; sx <= 3; sx += 6) for (int sz = -3; sz <= 3; sz += 6)
            if (!w.isChunkLoaded(c.add(sx, 0, sz))) { issue = "chunk"; return false; }

        // 0) cap fluids in the next bore
        if (!(plan.hasTarget() && k >= plan.total())) {
            PathPlan.Node nx = plan.node(k + 1);
            if (w.isChunkLoaded(nx.pos)) {
                for (BlockPos p : boreOf(k + 1)) {
                    if (w.isOutOfHeightLimit(p) || w.getBlockState(p).getFluidState().isEmpty()) continue;
                    if (!take(Items.COBBLED_DEEPSLATE)) { issue = "need_cobbled"; return false; }
                    w.setBlockState(p, Blocks.COBBLED_DEEPSLATE.getDefaultState(), FLAGS);
                }
            }
        }

        // cells that already belong to the bore of earlier nodes must never be filled by this node's shell
        java.util.Set<BlockPos> earlier = new java.util.HashSet<>();
        for (int i = Math.max(0, k - 3); i < k; i++) earlier.addAll(boreOf(i));
        int top = topOf(k);

        // 1) shell: EVERYTHING except deepslate becomes cobbled deepslate; ores go to the cart
        if (nd.corner) {
            for (int pu = -2; pu <= 2; pu++) for (int pv = -2; pv <= 2; pv++) for (int h = -1; h <= 3; h++) {
                if (Math.abs(pu) <= 1 && Math.abs(pv) <= 1 && h >= 0 && h <= 2) continue;
                if (pu == -2 && Math.abs(pv) <= 1) continue; // cross-section of the previous node
                if (pv == 2 && Math.abs(pu) <= 1) continue;  // cross-section of the next node
                BlockPos sp = c.offset(nd.in, pu).offset(nd.out, pv).up(h);
                if (earlier.contains(sp)) continue;
                if (!shellAt(w, sp, h == -1)) return false;
            }
        } else {
            for (int a = -2; a <= 2; a++) for (int h = -1; h <= top + 1; h++) {
                if (Math.abs(a) <= 1 && h >= 0 && h <= top) continue;
                BlockPos sp = c.offset(side, a).up(h);
                if (earlier.contains(sp)) continue;
                if (!shellAt(w, sp, h == -1)) return false;
            }
        }

        // 1b) where the roof height changes (flat <-> slope) the cells next to our bore, above the neighbour's
        //     roof, belong to no shell: water or a cave there would flow into the tunnel
        if (!sealNeighbours(w, k)) return false;

        // 2) bore
        for (BlockPos p : boreOf(k)) {
            if (p.equals(c)) continue;
            if (nd.corner && p.equals(c.offset(nd.in, -1))) continue; // rail of the previous node
            if (nd.corner && w.getBlockState(p).isOf(Blocks.REDSTONE_WALL_TORCH)) continue; // torch of the rail before the turn
            if (!clear(w, p)) return false;
        }

        // 3) floor under the rail: slowing block (cobblestone) or fast one (cobbled deepslate)
        BlockPos f = c.down();
        if (!w.isOutOfHeightLimit(f)) {
            BlockState fs = w.getBlockState(f);
            boolean keep = fs.hasBlockEntity() || fs.getHardness(w, f) < 0;
            if (!keep) {
                if (nd.brake) {
                    if (!fs.isOf(Blocks.COBBLESTONE)) {
                        if (!take(Items.COBBLESTONE)) { issue = "need_brake"; return false; }
                        w.setBlockState(f, Blocks.COBBLESTONE.getDefaultState(), FLAGS);
                    }
                } else if (fs.isOf(Blocks.COBBLESTONE)) {
                    if (!take(Items.COBBLED_DEEPSLATE)) { issue = "need_cobbled"; return false; }
                    w.setBlockState(f, Blocks.COBBLED_DEEPSLATE.getDefaultState(), FLAGS);
                }
            }
        }

        // 4) rail
        if (!clear(w, c)) return false;
        if (nd.corner) {
            if (!take(Items.RAIL)) { issue = "need_plain_rail"; return false; }
            w.setBlockState(c, Blocks.RAIL.getDefaultState().with(RailBlock.SHAPE, curve(nd.in, nd.out)), Block.NOTIFY_ALL);
            return true;
        }
        if (!take(Items.POWERED_RAIL)) { issue = "need_rail"; return false; }
        // power: torches at turns and on slopes always (cart accelerates again), otherwise by the button
        boolean boost = plan.boost(k);
        boolean placed = false;
        if (boost || (torches && plan.torchSpot(k))) {
            BlockPos tp = c.offset(side, 1);
            if (w.getBlockState(tp).isAir() && take(Items.REDSTONE_TORCH)) {
                w.setBlockState(tp, Blocks.REDSTONE_WALL_TORCH.getDefaultState().with(WallRedstoneTorchBlock.FACING, side.getOpposite()), Block.NOTIFY_ALL);
                placed = true;
            }
        }
        // no torches in the cart (or button off): redstone block under the rail, never in a slowing zone
        if (!placed && !torches && !nd.brake && (k % 8 == 0 || boost) && take(Items.REDSTONE_BLOCK))
            w.setBlockState(f, Blocks.REDSTONE_BLOCK.getDefaultState(), FLAGS);
        RailShape shape;
        if (nd.slope == PathPlan.Slope.UP) shape = ascending(nd.out);
        else if (nd.slope == PathPlan.Slope.DOWN) shape = ascending(nd.out.getOpposite());
        else shape = nd.out.getAxis() == Direction.Axis.X ? RailShape.EAST_WEST : RailShape.NORTH_SOUTH;
        w.setBlockState(c, Blocks.POWERED_RAIL.getDefaultState().with(PoweredRailBlock.SHAPE, shape), Block.NOTIFY_ALL);
        return true;
    }

    private boolean sealNeighbours(ServerWorld w, int k) {
        PathPlan.Node nd = plan.node(k);
        if (nd.corner) return true;
        java.util.Set<BlockPos> open = new java.util.HashSet<>();
        for (int i = Math.max(0, k - 1); i <= k + 1; i++) {
            if (plan.hasTarget() && i > plan.total()) continue;
            open.addAll(boreOf(i));
        }
        for (BlockPos p : boreOf(k)) {
            for (int sg = -1; sg <= 1; sg += 2) {
                BlockPos q = p.offset(nd.out, sg);
                if (open.contains(q) || w.isOutOfHeightLimit(q)) continue;
                BlockState qs = w.getBlockState(q);
                if (!qs.isAir() && qs.getFluidState().isEmpty()) continue;   // solid already
                if (!take(Items.COBBLED_DEEPSLATE)) { issue = "need_cobbled"; return false; }
                w.setBlockState(q, Blocks.COBBLED_DEEPSLATE.getDefaultState(), FLAGS);
            }
        }
        return true;
    }

    /** Point `dist` blocks behind the cart measured along the built path (follows turns and slopes). */
    public Vec3d pointBehind(double dist) {
        if (plan == null) return getPos();
        double[] r = PathPlan.pointBehind(plan, lastProg, getX(), getY(), getZ(), dist);
        return new Vec3d(r[0], r[1], r[2]);
    }

    private boolean clear(ServerWorld w, BlockPos p) {
        if (w.isOutOfHeightLimit(p)) return true;
        BlockState s = w.getBlockState(p);
        if (s.isAir()) return true;
        if (s.getBlock() instanceof FluidBlock) { w.setBlockState(p, Blocks.AIR.getDefaultState(), FLAGS); return true; }
        if (s.hasBlockEntity() || s.getHardness(w, p) < 0) { issue = "blocked"; return false; }
        mine(w, p, s);
        w.setBlockState(p, Blocks.AIR.getDefaultState(), FLAGS);
        return true;
    }

    private static boolean isWanted(BlockState s) {
        return s.isOf(Blocks.GRAVEL) || s.isOf(Blocks.CLAY) || s.isIn(C_ORES)
                || s.isIn(BlockTags.COAL_ORES) || s.isIn(BlockTags.IRON_ORES) || s.isIn(BlockTags.COPPER_ORES)
                || s.isIn(BlockTags.GOLD_ORES) || s.isIn(BlockTags.DIAMOND_ORES) || s.isIn(BlockTags.EMERALD_ORES)
                || s.isIn(BlockTags.LAPIS_ORES) || s.isIn(BlockTags.REDSTONE_ORES);
    }

    // ------------------------------------------------------------ loot routing
    /** Ore drops + cobbled deepslate -> cart (and shulkers); everything else -> floor. */
    private void mine(ServerWorld w, BlockPos p, BlockState s) {
        boolean resource = isWanted(s);
        for (ItemStack d : Block.getDroppedStacks(s, w, p, null, this, new ItemStack(Items.NETHERITE_PICKAXE))) {
            if (resource || d.isOf(Items.COBBLED_DEEPSLATE)) {
                ItemStack left = CartInv.insert(pool, d);
                if (!left.isEmpty()) addJunk(left);
            } else addJunk(d);
        }
    }

    private void addJunk(ItemStack s) {
        for (ItemStack e : junk) {
            if (ItemStack.canCombine(e, s)) {
                int m = Math.min(s.getCount(), e.getMaxCount() - e.getCount());
                if (m > 0) { e.increment(m); s.decrement(m); }
            }
        }
        if (!s.isEmpty()) junk.add(s.copy());
    }

    private void flushJunk(ServerWorld w) {
        for (ItemStack s : junk) {
            ItemEntity ie = new ItemEntity(w, getX(), getY() + 0.3, getZ(), s);
            ie.setVelocity(Vec3d.ZERO);
            w.spawnEntity(ie);
        }
        junk.clear();
    }

    private boolean take(Item item) { return CartInv.take(pool, item); }

    // ------------------------------------------------------------ minecart boilerplate
    public Item getItem() { return TunnelCartMod.TUNNEL_CART_ITEM; }
    @Override public int size() { return 27; }
    @Override public Type getMinecartType() { return Type.CHEST; }
    @Override public BlockState getDefaultContainedBlock() { return Blocks.BLAST_FURNACE.getDefaultState(); }
    @Override public int getDefaultBlockOffset() { return 8; }
    @Override public ScreenHandler getScreenHandler(int syncId, PlayerInventory inv) {
        return GenericContainerScreenHandler.createGeneric9x3(syncId, inv, this);
    }

    @Override
    protected void writeCustomDataToNbt(NbtCompound nbt) {
        super.writeCustomDataToNbt(nbt);
        nbt.putBoolean("Running", running);
        nbt.putBoolean("Torches", torches);
        if (extUuid != null) nbt.putUuid("Ext", extUuid);
        if (plan != null) {
            BlockPos o = plan.origin();
            nbt.putInt("OX", o.getX()); nbt.putInt("OY", o.getY()); nbt.putInt("OZ", o.getZ());
            nbt.putString("Heading", plan.heading().getName());
            nbt.putInt("Built", built);
            nbt.putInt("Prog", lastProg);
            nbt.putBoolean("HasT", plan.hasTarget());
            nbt.putInt("TX", tx); nbt.putInt("TY", ty); nbt.putInt("TZ", tz);
            int[] arr = new int[plan.detours().size() * 4];
            int i = 0;
            for (PathPlan.Detour d : plan.detours()) { arr[i++] = d.start; arr[i++] = d.m; arr[i++] = d.plat; arr[i++] = d.sigma; }
            nbt.putIntArray("Detours", arr);
        }
    }

    @Override
    protected void readCustomDataFromNbt(NbtCompound nbt) {
        super.readCustomDataFromNbt(nbt);
        running = nbt.getBoolean("Running");
        torches = nbt.getBoolean("Torches");
        if (nbt.containsUuid("Ext")) extUuid = nbt.getUuid("Ext");
        if (nbt.contains("OX")) {
            BlockPos o = new BlockPos(nbt.getInt("OX"), nbt.getInt("OY"), nbt.getInt("OZ"));
            Direction d = Direction.byName(nbt.getString("Heading"));
            if (d == null) d = Direction.NORTH;
            tx = nbt.getInt("TX"); ty = nbt.getInt("TY"); tz = nbt.getInt("TZ");
            try {
                plan = nbt.getBoolean("HasT") ? PathPlan.toTarget(o, d, tx, ty, tz, 1) : PathPlan.straight(o, d);
                plan.setBrake(TunnelCartConfig.brake());
            } catch (IllegalArgumentException ex) {
                plan = PathPlan.straight(o, d);
            }
            int[] arr = nbt.getIntArray("Detours");
            for (int i = 0; i + 3 < arr.length; i += 4) plan.addDetour(new PathPlan.Detour(arr[i], arr[i + 1], arr[i + 2], arr[i + 3]));
            built = nbt.getInt("Built");
            lastProg = nbt.getInt("Prog");
            planner.reset(built);
        }
    }
}
