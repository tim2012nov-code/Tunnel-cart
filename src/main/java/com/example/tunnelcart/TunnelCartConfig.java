package com.example.tunnelcart;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Mod settings (config/tunnelcart.json). Speeds are in blocks per second, as the speedometer shows them. */
public final class TunnelCartConfig {
    public static final double MIN_SPEED = 0.1, MAX_SPEED = 500.0, RECOMMENDED_MAX = 75.0;

    private static volatile double buildSpeed = 75.0;     // tunnel cart on straight stretches
    private static volatile double vanillaSpeed = 500.0;  // ordinary minecarts; 500 = no limit
    /**
     * Speed limit of an ordinary minecart with a rider (b/s). The game cannot stream the world to the rider faster than
     * about this: beyond it the client's cart ends up in chunks it has not received yet, freezes and jerks.
     * Only in config/tunnelcart.json ("ridingMinecartSpeed"), applied live.
     */
    private static volatile double riderSpeed = 120.0;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private TunnelCartConfig() {}

    public static double buildSpeed() { return buildSpeed; }
    public static double vanillaSpeed() { return vanillaSpeed; }
    public static double riderSpeed() { return riderSpeed; }

    /** Kept only so that a leftover HsrConfig.java still compiles; nothing uses it. */
    public static int hsrSpeed() { return Math.max(1, (int) Math.round(Math.max(buildSpeed, vanillaSpeed))); }

    public static void set(double build, double vanilla) {
        buildSpeed = clamp(build);
        vanillaSpeed = clamp(vanilla);
    }

    private static double clamp(double v) { return Math.max(MIN_SPEED, Math.min(MAX_SPEED, v)); }

    /**
     * Length of every slowing zone (turn, climb, descent, bypass) for a given speed.
     * The cart has to spend at least one tick on the slow blocks, so the zone grows with the distance covered
     * per tick. Fitted to the measured points 10 b/s -> 1 block and 75 b/s -> 15 blocks (straight line), which gives
     * 64 blocks at 300 b/s, 108 at 500 b/s.
     */
    public static int brakeFor(double bps) {
        double perTick = bps / 20.0;
        double slope = (15.0 - 1.0) / (75.0 / 20.0 - 10.0 / 20.0);
        double l = slope * perTick - (slope * (10.0 / 20.0) - 1.0);
        return Math.max(1, (int) Math.ceil(l - 1e-9));
    }

    public static int brake() { return brakeFor(buildSpeed); }

    static Path file() { return FabricLoader.getInstance().getConfigDir().resolve("tunnelcart.json"); }

    public static void load() {
        try {
            Path f = file();
            if (!Files.exists(f)) { save(); return; }
            JsonObject o = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), JsonObject.class);
            if (o == null) return;
            double b = o.has("tunnelCartSpeed") ? o.get("tunnelCartSpeed").getAsDouble() : buildSpeed;
            double v = o.has("vanillaMinecartSpeed") ? o.get("vanillaMinecartSpeed").getAsDouble() : vanillaSpeed;
            set(b, v);
            if (o.has("ridingMinecartSpeed")) riderSpeed = clamp(o.get("ridingMinecartSpeed").getAsDouble());
        } catch (Exception ignored) { /* keep defaults */ }
    }

    public static void save() {
        try {
            JsonObject o = new JsonObject();
            o.addProperty("tunnelCartSpeed", buildSpeed);
            o.addProperty("vanillaMinecartSpeed", vanillaSpeed);
            o.addProperty("ridingMinecartSpeed", riderSpeed);
            Files.writeString(file(), GSON.toJson(o), StandardCharsets.UTF_8);
        } catch (Exception ignored) { /* not fatal */ }
    }
}
