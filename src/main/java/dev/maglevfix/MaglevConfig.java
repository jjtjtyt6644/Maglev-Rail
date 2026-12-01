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
        SPEC = b.build();
    }

    private MaglevConfig() {}
}
