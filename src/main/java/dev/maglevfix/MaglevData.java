package dev.maglevfix;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/** Builds the Maglev window's data and sends it (or falls back to the chat menu for players without the mod). */
public final class MaglevData {
    private MaglevData() {}

    public static int open(net.minecraft.commands.CommandSourceStack src) {
        if (src.getEntity() instanceof ServerPlayer p && p.connection.hasChannel(MenuPayload.TYPE)) {
            PacketDistributor.sendToPlayer(p, new MenuPayload(json(src.getServer()).toString()));
            return 1;
        }
        return MaglevMenu.show(src);
    }

    static JsonObject json(MinecraftServer s) {
        BuilderJob j = BuilderJob.of(s);
        JsonObject o = new JsonObject();
        JsonObject line = new JsonObject();
        line.addProperty("has", j.hasLine());
        line.addProperty("built", j.built() + (j.hasLine() ? BuilderJob.SECTION : 0));
        line.addProperty("left", j.left());
        line.addProperty("preparing", j.isPreparing());
        o.add("line", line);
        JsonObject set = new JsonObject();
        set.addProperty("top", MaglevConfig.TOP_SPEED.get());
        set.addProperty("manual", MaglevConfig.MANUAL_SPEED.get());
        set.addProperty("accel", MaglevConfig.ACCELERATION.get());
        set.addProperty("wait", MaglevConfig.STATION_WAIT.get());
        set.addProperty("boost", MaglevConfig.BOOST.get());
        o.add("settings", set);
        JsonArray st = new JsonArray();
        int i = 1;
        for (BuilderJob.Station s0 : j.stations) {
            if (s0.twin) continue;
            JsonObject e = new JsonObject();
            e.addProperty("i", i++);
            e.addProperty("name", s0.name);
            e.addProperty("x", s0.x); e.addProperty("y", s0.y); e.addProperty("z", s0.z);
            e.addProperty("named", s0.named);
            String eta = "-";
            try {
                Announcer.Next nx = Announcer.nextTrain(s, s0.name);
                if (nx != null) eta = nx.present() ? "train here" : "next " + (int) Math.round(nx.eta()) / 60 + ":" + String.format("%02d", (int) Math.round(nx.eta()) % 60);
            } catch (Throwable ignored) { }
            e.addProperty("eta", eta);
            st.add(e);
        }
        o.add("stations", st);
        JsonArray trains = new JsonArray();
        for (String l : MaglevStart.statusLines(s)) trains.add(l);
        o.add("trains", trains);
        return o;
    }
}
