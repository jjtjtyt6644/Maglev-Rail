package dev.maglevfix;

import net.neoforged.neoforge.common.ModConfigSpec;

/** Server config (serverconfig/maglevfix-server.toml in each world). */
public final class MaglevConfig {
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue BOOST;
    public static final ModConfigSpec.DoubleValue TOP_SPEED;
    public static final ModConfigSpec.DoubleValue ACCELERATION;
    public static final ModConfigSpec.DoubleValue MANUAL_SPEED;
    public static final ModConfigSpec.IntValue STATION_WAIT;
    public static final ModConfigSpec.ConfigValue<String> COLOUR;
    public static final ModConfigSpec.BooleanValue SOUNDS, AUTOSEAT, SCREENS, GIVE_PHONE, PROTECT, LITE, TRAIN_CHUNKS, KEEP_LOADED, NIGHT;
    public static final ModConfigSpec.IntValue MAX_KM;
    public static final java.util.List<String> SCHEMES = java.util.List.of("classic", "scarlet", "emerald", "sunset", "midnight");

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        BOOST = b.comment("Raise Create's train speed limits so maglevs can go fast (applied when the server starts).")
                .define("boostCreateTrains", true);
        TOP_SPEED = b.comment("Train top speed in blocks/second (Create default is 28). 100 b/s = 360 km/h.")
                .defineInRange("topSpeed", 100.0, 10.0, 1000.0);
        ACCELERATION = b.comment("Train acceleration in blocks/second^2 (Create default is 3).")
                .defineInRange("acceleration", 10.0, 1.0, 200.0);
        MANUAL_SPEED = b.comment("Top speed when YOU drive with the controls (blocks/second). Players standing on a train",
                        "get left behind above ~40, so keep this lower than topSpeed. Autopilot (schedules) uses topSpeed.")
                .defineInRange("manualSpeed", 40.0, 5.0, 1000.0);
        STATION_WAIT = b.comment("Autopilot: seconds the train waits (doors open) at every station before leaving.")
                .defineInRange("stationWaitSeconds", 20, 3, 600);
        COLOUR = b.comment("Colour scheme for NEW trains: classic, scarlet, emerald, sunset, midnight")
                .define("trainColour", "classic", o -> o instanceof String str && SCHEMES.contains(str));
        NIGHT = b.comment("Night break like a real metro: at 23:00 every train returns to Maglev Interchange and parks, at 06:00 autopilot starts again").define("nightService", true);
        SOUNDS = b.comment("Maglev hum, door chimes and arrival/departure sounds").define("sounds", true);
        TRAIN_CHUNKS = b.comment("Keep the chunks around every train loaded (arrivals, doors and riders always work)").define("trainChunks", true);
        KEEP_LOADED = b.comment("Keep the WHOLE line loaded all the time (track and stations always active). Heavy on big networks - off by default").define("keepLineLoaded", false);
        LITE = b.comment("Lite mode: screens, boards and the phone update less often (less CPU on big servers / slow PCs)").define("liteMode", false);
        PROTECT = b.comment("Explosions (creepers, TNT, ghasts, withers) and block-breaking mobs can't damage the maglev line").define("protectLine", true);
        AUTOSEAT = b.comment("Sit standing riders down when an autopilot train goes faster than 30 b/s").define("autoSeat", true);
        SCREENS = b.comment("Passenger-information screens (on the train and on platforms)").define("screens", true);
        GIVE_PHONE = b.comment("Give every player a Maglev Phone (journey planner) the first time they join").define("givePhone", true);
        MAX_KM = b.comment("Server limit: longest line (km) the planner allows").defineInRange("maxLineKm", 256, 1, 256);
        SPEC = b.build();
    }

    private MaglevConfig() {}
}
