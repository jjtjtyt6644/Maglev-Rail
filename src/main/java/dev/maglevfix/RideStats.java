package dev.maglevfix;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.saveddata.SavedData;

/** Per-player ride stats + achievements, saved with the world. */
public final class RideStats extends SavedData {
    public static final class Player {
        public double distance;   // blocks
        public double topSpeed;   // blocks/s
        public int rides;
        public final Set<String> visited = new HashSet<>();
        public final Set<String> achievements = new HashSet<>();
    }

    /** id, title, description */
    public static final String[][] ACHIEVEMENTS = {
        {"first_ride", "All aboard!", "Ride a maglev for the first time"},
        {"speed_360", "360 km/h club", "Ride at full maglev speed"},
        {"km_10", "Commuter", "Travel 10 km by maglev"},
        {"km_100", "Frequent flyer", "Travel 100 km by maglev"},
        {"stations_3", "Sightseer", "Stop at 3 different stations"},
        {"all_stations", "Line explorer", "Stop at every station on the line"},
        {"rides_25", "Regular", "Take 25 rides"},
    };

    private final Map<UUID, Player> players = new HashMap<>();

    public static RideStats get(MinecraftServer s) {
        return s.overworld().getDataStorage().computeIfAbsent(new SavedData.Factory<>(RideStats::new, RideStats::load, null), "maglev_stats");
    }

    public Player of(UUID id) { return players.computeIfAbsent(id, k -> new Player()); }
    public java.util.Collection<Player> all() { return players.values(); }

    /** Called while riding: dt seconds at speed v (blocks/s), optionally standing at 'station'. */
    public void ride(MinecraftServer s, ServerPlayer p, double v, double dt, String station, boolean boarded) {
        Player st = of(p.getUUID());
        st.distance += v * dt;
        st.topSpeed = Math.max(st.topSpeed, v);
        if (boarded) st.rides++;
        if (station != null) st.visited.add(station);
        setDirty();
        unlock(p, st, "first_ride", true);
        unlock(p, st, "speed_360", st.topSpeed >= 99);
        unlock(p, st, "km_10", st.distance >= 10_000);
        unlock(p, st, "km_100", st.distance >= 100_000);
        unlock(p, st, "stations_3", st.visited.size() >= 3);
        unlock(p, st, "rides_25", st.rides >= 25);
        List<String> all = BuilderJob.of(s).mains(0).stream().map(x -> x.name).toList();
        unlock(p, st, "all_stations", all.size() >= 2 && st.visited.containsAll(all));
    }

    private void unlock(ServerPlayer p, Player st, String id, boolean condition) {
        if (!condition || !st.achievements.add(id)) return;
        for (String[] a : ACHIEVEMENTS) {
            if (!a[0].equals(id)) continue;
            p.sendSystemMessage(Component.literal("★ Achievement: ").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
                    .append(Component.literal(a[1]).withStyle(ChatFormatting.YELLOW))
                    .append(Component.literal("  - " + a[2]).withStyle(ChatFormatting.GRAY)));
            p.playNotifySound(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundSource.MASTER, 0.6f, 1f);
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        CompoundTag all = new CompoundTag();
        players.forEach((id, st) -> {
            CompoundTag t = new CompoundTag();
            t.putDouble("Dist", st.distance); t.putDouble("Top", st.topSpeed); t.putInt("Rides", st.rides);
            ListTag v = new ListTag(); st.visited.forEach(x -> v.add(StringTag.valueOf(x))); t.put("Visited", v);
            ListTag a = new ListTag(); st.achievements.forEach(x -> a.add(StringTag.valueOf(x))); t.put("Ach", a);
            all.put(id.toString(), t);
        });
        tag.put("Players", all);
        return tag;
    }

    private static RideStats load(CompoundTag tag, HolderLookup.Provider registries) {
        RideStats r = new RideStats();
        CompoundTag all = tag.getCompound("Players");
        for (String k : all.getAllKeys()) {
            CompoundTag t = all.getCompound(k);
            Player st = r.of(UUID.fromString(k));
            st.distance = t.getDouble("Dist"); st.topSpeed = t.getDouble("Top"); st.rides = t.getInt("Rides");
            for (Tag x : t.getList("Visited", Tag.TAG_STRING)) st.visited.add(x.getAsString());
            for (Tag x : t.getList("Ach", Tag.TAG_STRING)) st.achievements.add(x.getAsString());
        }
        return r;
    }
}
