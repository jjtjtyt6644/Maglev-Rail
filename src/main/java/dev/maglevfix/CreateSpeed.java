package dev.maglevfix;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.slf4j.Logger;

/**
 * Writes our speed values into Create's own server config. Uses reflection so the mod
 * still loads without Create, and doesn't break if Create moves its config classes.
 */
public final class CreateSpeed {
    private static final Logger LOG = LogUtils.getLogger();

    private CreateSpeed() {}

    /** @return true if Create's config was found and updated */
    public static boolean apply(double topSpeed, double acceleration, double manualSpeed) {
        if (!ModList.get().isLoaded("create")) return false;
        try {
            Class<?> all = Class.forName("com.simibubi.create.infrastructure.config.AllConfigs");
            Object server = all.getMethod("server").invoke(null);
            Object trains = server.getClass().getField("trains").get(server);
            boolean ok = set(trains, "trainTopSpeed", topSpeed)
                    & set(trains, "trainTurningTopSpeed", Math.max(14.0, topSpeed * 0.4))
                    & set(trains, "trainAcceleration", acceleration)
                    & set(trains, "manualTrainSpeedModifier", Math.min(1.0, manualSpeed / topSpeed));
            // long trains: Create only assembles 128 blocks of train by default - an 8-car maglev is ~230
            try { if (getInt(trains, "maxAssemblyLength") < 256) set(trains, "maxAssemblyLength", 256); }
            catch (Throwable t) { LOG.warn("[Maglev] Couldn't raise Create's maxAssemblyLength (trains over 4 cars may not reverse): {}", t.toString()); }
            save(all);
            LOG.info("[Maglev] Create train speed set to {} b/s (manual {}), accel {} (all values set: {})", topSpeed, Math.min(topSpeed, manualSpeed), acceleration, ok);
            return ok;
        } catch (Throwable t) {
            LOG.warn("[Maglev] Couldn't change Create's train speed: {}", t.toString());
            return false;
        }
    }

    private static int getInt(Object trains, String name) throws ReflectiveOperationException {
        Object v = value(trains.getClass().getField(name).get(trains));
        return v instanceof Number n ? n.intValue() : Integer.MAX_VALUE;   // unknown: leave it alone
    }

    /** the current value of one of Create's config entries (Integer / Float / Double), or null */
    private static Object value(Object cfg) throws ReflectiveOperationException {
        for (Class<?> c = cfg.getClass(); c != null; c = c.getSuperclass())
            for (Method m : c.getDeclaredMethods())
                if (m.getName().equals("get") && m.getParameterCount() == 0) { m.setAccessible(true); return m.invoke(cfg); }
        return null;
    }

    /** Calls set(value) on one of Create's ConfigFloat fields, matching whatever number type it takes. */
    private static boolean set(Object trains, String name, double value) throws ReflectiveOperationException {
        Object cfg = trains.getClass().getField(name).get(trains);
        Object current = null;
        try { current = value(cfg); } catch (ReflectiveOperationException ignored) {}
        if (current == null && name.startsWith("max")) return false;   // never guess the type of a whole-number setting
        for (Class<?> c = cfg.getClass(); c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals("set") || m.getParameterCount() != 1) continue;
                Class<?> p = m.getParameterTypes()[0];
                Object arg = (p == float.class || p == Float.class) ? (Object) (float) value
                        : (p == int.class || p == Integer.class || current instanceof Integer) ? (Object) (int) Math.round(value)
                        : current instanceof Float ? (Object) (float) value : (Object) value;   // generic set(Object): match the stored type
                m.setAccessible(true);
                m.invoke(cfg, arg);
                return true;
            }
        }
        return false;
    }

    /** Persist to create-server.toml if we can find the spec; harmless if not (we re-apply on every start). */
    private static void save(Class<?> all) {
        try {
            Object base = all.getMethod("byType", ModConfig.Type.class).invoke(null, ModConfig.Type.SERVER);
            for (Class<?> c = base.getClass(); c != null; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (ModConfigSpec.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        ModConfigSpec spec = (ModConfigSpec) f.get(base);
                        if (spec != null && spec.isLoaded()) spec.save();
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
