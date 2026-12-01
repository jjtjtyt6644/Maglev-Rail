package dev.maglevfix;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Tells riders where they are: a big title with the station name when the train arrives, and an action-bar line
 * ("Next stop: ... | 312 km/h" / "Azure Junction - doors open") the whole time they're on a Create train.
 */
public final class Announcer {
    private static final String P = "com.simibubi.create.";
    private static final Map<UUID, String> lastStop = new HashMap<>();
    private static boolean broken;
    private static Class<?> cce, carriageCls, trainCls, gs, nav;
    private static MethodHandle getCarriage, carriageTrain, currentStation, navigation, destination, name, speed;

    private Announcer() {}

    private static boolean init() throws Throwable {
        if (cce != null) return true;
        cce = Class.forName(P + "content.trains.entity.CarriageContraptionEntity");
        carriageCls = Class.forName(P + "content.trains.entity.Carriage");
        trainCls = Class.forName(P + "content.trains.entity.Train");
        gs = Class.forName(P + "content.trains.station.GlobalStation");
        nav = Class.forName(P + "content.trains.entity.Navigation");
        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        getCarriage = pub.findVirtual(cce, "getCarriage", MethodType.methodType(carriageCls));
        carriageTrain = pub.findGetter(carriageCls, "train", trainCls);
        currentStation = pub.findVirtual(trainCls, "getCurrentStation", MethodType.methodType(gs));
        navigation = pub.findGetter(trainCls, "navigation", nav);
        destination = pub.findGetter(nav, "destination", gs);
        name = pub.findGetter(gs, "name", String.class);
        speed = pub.findGetter(trainCls, "speed", double.class);
        return true;
    }

    public static void tick(ServerTickEvent.Post e) {
        MinecraftServer s = e.getServer();
        if (broken || s.getTickCount() % 10 != 0) return;
        try {
            if (!net.neoforged.fml.ModList.get().isLoaded("create") || !init()) return;
            for (ServerPlayer p : s.getPlayerList().getPlayers()) {
                Object train = trainOf(p);
                if (train == null) { lastStop.remove(p.getUUID()); continue; }
                Object here = currentStation.invoke(train);
                Object dest = destination.invoke(navigation.invoke(train));
                double v = Math.abs((double) speed.invoke(train)) * 20;
                if (here != null) {
                    String st = (String) name.invoke(here);
                    if (!st.equals(lastStop.put(p.getUUID(), st))) arrive(p, st);
                    actionBar(p, Component.literal("■ " + st).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
                            .append(Component.literal("  ·  doors open").withStyle(ChatFormatting.GRAY)));
                } else {
                    if (v > 1) lastStop.remove(p.getUUID());
                    Component line = dest != null
                            ? Component.literal("▶ Next stop: ").withStyle(ChatFormatting.GRAY)
                                    .append(Component.literal((String) name.invoke(dest)).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
                            : Component.literal("▶ Maglev").withStyle(ChatFormatting.GRAY);
                    actionBar(p, line.copy().append(Component.literal("  ·  " + Math.round(v * 3.6) + " km/h").withStyle(ChatFormatting.WHITE)));
                }
            }
        } catch (Throwable t) {
            broken = true;   // Create changed something: stay quiet rather than spam errors
            com.mojang.logging.LogUtils.getLogger().warn("[Maglev] Stop announcements disabled: {}", t.toString());
        }
    }

    /** The train the player is sitting in, or standing on (inside a carriage's box). */
    private static Object trainOf(ServerPlayer p) throws Throwable {
        Entity root = p.getRootVehicle();
        Entity car = cce.isInstance(root) ? root : null;
        if (car == null) {
            for (Entity en : p.level().getEntities(p, p.getBoundingBox().inflate(3, 2, 3), cce::isInstance))
                if (en.getBoundingBox().inflate(0.5, 1, 0.5).contains(p.position())) { car = en; break; }
        }
        if (car == null) return null;
        Object carriage = getCarriage.invoke(car);
        return carriage == null ? null : carriageTrain.invoke(carriage);
    }

    private static void arrive(ServerPlayer p, String station) {
        p.connection.send(new ClientboundSetTitlesAnimationPacket(5, 50, 15));
        p.connection.send(new ClientboundSetTitleTextPacket(Component.literal(station).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)));
        p.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal("Doors opening").withStyle(ChatFormatting.GRAY)));
        p.playNotifySound(SoundEvents.NOTE_BLOCK_CHIME.value(), SoundSource.MASTER, 0.8f, 1.2f);
    }

    private static void actionBar(ServerPlayer p, Component c) {
        p.connection.send(new ClientboundSetActionBarTextPacket(c));
    }
}
