package com.example.tunnelcart;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.Entity;
import net.minecraft.entity.vehicle.AbstractMinecartEntity;
import net.minecraft.network.packet.s2c.play.EntityPositionS2CPacket;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec3d;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Speedometer in the action bar (bottom of the screen) for everyone riding a minecart, in blocks per second.
 * The speed is measured from the real change of position, so it is not cut off at 78 b/s (3.9 blocks/tick) like the
 * velocity the game sends to clients. Also reloads config/tunnelcart.json while the game runs when the file changes.
 */
public final class Speedometer {
    private static final class State {
        Entity vehicle;
        Vec3d pos;
        int age;
    }

    private static final Map<ServerPlayerEntity, State> STATES = new WeakHashMap<>();
    private static long configStamp = Long.MIN_VALUE;
    private static int configTimer;

    private Speedometer() {}

    private static void reloadConfigIfChanged() {
        if (++configTimer < 20) return;
        configTimer = 0;
        try {
            Path f = TunnelCartConfig.file();
            if (!Files.isRegularFile(f)) return;
            long stamp = Files.getLastModifiedTime(f).toMillis();
            if (configStamp == Long.MIN_VALUE) { configStamp = stamp; return; }
            if (stamp != configStamp) { configStamp = stamp; TunnelCartConfig.load(); }
        } catch (Exception ignored) { /* try again later */ }
    }

    /**
     * A minecart is only synchronised every 8 ticks, and a client only interpolates between those snapshots: a fast cart
     * jumps tens of blocks at a time and the rider's view jerks back and forth. Fast carts get a position every tick.
     */
    private static void syncFastCarts(ServerWorld world) {
        for (Entity e : world.iterateEntities()) {
            if (!(e instanceof AbstractMinecartEntity) || e instanceof TunnelCartEntity || e instanceof ExtensionCartEntity) continue;
            if (!e.hasPassengers()) continue;
            Vec3d v = e.getVelocity();
            if (Math.hypot(v.x, v.z) < 0.5) continue;           // slower than 10 b/s: the normal synchronisation is fine
            world.getChunkManager().sendToNearbyPlayers(e, new EntityPositionS2CPacket(e));
        }
    }

    public static void tick(ServerWorld world) {
        reloadConfigIfChanged();
        syncFastCarts(world);
        for (ServerPlayerEntity p : world.getPlayers(pl -> true)) {
            Entity v = p.getVehicle();
            if (!(v instanceof AbstractMinecartEntity)) { STATES.remove(p); continue; }
            State s = STATES.get(p);
            if (s == null || s.vehicle != v) {
                s = new State();
                s.vehicle = v; s.pos = v.getPos(); s.age = v.age;
                STATES.put(p, s);
                continue;
            }
            int dt = v.age - s.age;
            if (dt < 2) continue;                                // measured over two ticks
            Vec3d now = v.getPos();
            double bps = now.distanceTo(s.pos) / dt * 20.0;
            s.pos = now; s.age = v.age;
            p.sendMessage(Text.translatable("tunnelcart.speedometer", String.format(Locale.ROOT, "%.1f", bps < 0.05 ? 0.0 : bps)), true);
        }
    }
}
