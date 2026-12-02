package dev.maglevfix.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

/** Client side: the N key opens the Maglev window (asks the server for fresh data first). */
public final class MaglevClient {
    public static final KeyMapping OPEN = new KeyMapping("key.maglevfix.menu", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_N, "key.categories.maglevfix");

    private MaglevClient() {}

    public static void init(IEventBus modBus) {
        modBus.addListener(RegisterKeyMappingsEvent.class, e -> e.register(OPEN));
        MaglevUpdater.resumePending();
        modBus.addListener(net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers.class,
                e -> e.registerBlockEntityRenderer(dev.maglevfix.board.ModBlocks.BOARD_BE.get(), DepartureBoardRenderer::new));
        modBus.addListener(net.neoforged.neoforge.client.event.RegisterGuiLayersEvent.class, e -> e.registerAboveAll(
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("maglevfix", "train_screen"), TrainScreenHud::render));
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> {
            Minecraft mc = Minecraft.getInstance();
            while (OPEN.consumeClick()) {
                if (mc.player != null && mc.screen == null) mc.player.connection.sendCommand("maglev menu");
            }
        });
    }

    /** Called when the server sends menu data: open the window, or refresh it if it's already open. */
    public static void receive(String json) {
        Minecraft mc = Minecraft.getInstance();
        if (json.contains("\"mode\":\"phone\"")) {   // the Maglev Phone app
            if (mc.screen instanceof PhoneScreen ps) ps.update(json);
            else mc.setScreen(new PhoneScreen(json));
            return;
        }
        if (mc.screen instanceof MaglevScreen s) s.update(json);
        else mc.setScreen(new MaglevScreen(json));
    }
}
