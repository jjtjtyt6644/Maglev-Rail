package dev.maglevfix;

import dev.maglevfix.mixin.AbstractMinecartAccessor;
import dev.maglevfix.mixin.EntityInvoker;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

/**
 * Alex's Caves cancels the whole AbstractMinecart#tick while a cart is over a
 * magnetic levitation rail - on the client too. That skips the client's
 * "move towards the position the server sent" step, so the cart (and you in it)
 * freezes on screen while the server keeps moving it. Getting off then snaps you
 * to the real spot ("launched") and the frozen cart stays behind.
 *
 * Fix: on the client, if the cart's tick ran but its pending server move was not
 * applied (the tick was cancelled), apply that step here.
 */
@Mod("maglevfix")
public class MaglevFix {
    private static Entity pending;
    private static int pendingSteps;

    public MaglevFix(IEventBus modBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.SERVER, MaglevConfig.SPEC);
        dev.maglevfix.board.ModBlocks.register(modBus);
        modBus.addListener(net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent.class, e ->
                e.registrar("2").optional()
                        .playToClient(MenuPayload.TYPE, MenuPayload.CODEC,
                                (payload, ctx) -> ctx.enqueueWork(() -> dev.maglevfix.client.MaglevClient.receive(payload.json())))
                        .playToClient(ScreenPayload.TYPE, ScreenPayload.CODEC,
                                (payload, ctx) -> dev.maglevfix.client.TrainScreenHud.receive(payload)));
        if (net.neoforged.fml.loading.FMLEnvironment.dist == net.neoforged.api.distmarker.Dist.CLIENT)
            dev.maglevfix.client.MaglevClient.init(modBus);
        NeoForge.EVENT_BUS.addListener(EntityTickEvent.Pre.class, MaglevFix::pre);
        NeoForge.EVENT_BUS.addListener(EntityTickEvent.Post.class, MaglevFix::post);
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.tick.ServerTickEvent.Post.class, LineChecker::tick);
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.tick.ServerTickEvent.Post.class, BuilderJob::tick);
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.tick.ServerTickEvent.Post.class, Announcer::tick);
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.tick.ServerTickEvent.Post.class, Planner::tick);
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent.class, e -> {
            // everyone gets the journey planner once
            if (!(e.getEntity() instanceof net.minecraft.server.level.ServerPlayer p) || !MaglevConfig.GIVE_PHONE.get()) return;
            net.minecraft.nbt.CompoundTag data = p.getPersistentData();
            if (data.getBoolean("maglev_phone_given")) return;
            data.putBoolean("maglev_phone_given", true);
            if (!p.getInventory().add(new net.minecraft.world.item.ItemStack(dev.maglevfix.board.ModBlocks.PHONE.get())))
                p.drop(new net.minecraft.world.item.ItemStack(dev.maglevfix.board.ModBlocks.PHONE.get()), false);
            p.sendSystemMessage(net.minecraft.network.chat.Component.literal("☎ You got a Maglev Phone - right-click it to see trains, platforms and departures.")
                    .withStyle(net.minecraft.ChatFormatting.AQUA));
        });
        // creepers, TNT, ghasts, withers: the maglev line is explosion-proof
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.level.ExplosionEvent.Detonate.class, e -> {
            if (e.getLevel() instanceof net.minecraft.server.level.ServerLevel lvl && MaglevConfig.PROTECT.get())
                e.getAffectedBlocks().removeIf(p -> BuilderJob.protects(lvl, p));
        });
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.entity.living.LivingDestroyBlockEvent.class, e -> {   // withers, ravagers
            if (e.getEntity().level() instanceof net.minecraft.server.level.ServerLevel lvl && MaglevConfig.PROTECT.get() && BuilderJob.protects(lvl, e.getPos()))
                e.setCanceled(true);
        });
        NeoForge.EVENT_BUS.addListener(RegisterCommandsEvent.class, e -> MaglevCommands.register(e.getDispatcher()));
        NeoForge.EVENT_BUS.addListener(ServerStartedEvent.class, e -> {
            if (MaglevConfig.BOOST.get()) CreateSpeed.apply(MaglevConfig.TOP_SPEED.get(), MaglevConfig.ACCELERATION.get(), MaglevConfig.MANUAL_SPEED.get());
        });
    }

    private static void pre(EntityTickEvent.Pre event) {
        Entity e = event.getEntity();
        if (e instanceof AbstractMinecart && e.level().isClientSide) {
            pending = e;
            pendingSteps = ((AbstractMinecartAccessor) e).maglevfix$getLerpSteps();
        }
    }

    private static void post(EntityTickEvent.Post event) {
        Entity e = event.getEntity();
        if (e != pending) return;
        pending = null;
        AbstractMinecartAccessor cart = (AbstractMinecartAccessor) e;
        int steps = cart.maglevfix$getLerpSteps();
        // vanilla would have counted this down by one; unchanged means the tick was cancelled
        if (pendingSteps > 0 && steps == pendingSteps) {
            ((EntityInvoker) e).maglevfix$lerpStep(steps, cart.maglevfix$getLerpX(), cart.maglevfix$getLerpY(),
                    cart.maglevfix$getLerpZ(), cart.maglevfix$getLerpYRot(), cart.maglevfix$getLerpXRot());
            cart.maglevfix$setLerpSteps(steps - 1);
        }
    }
}
