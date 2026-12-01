package dev.maglevfix;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Server -> client: everything the Maglev window shows, as JSON (built by MaglevData). Opens/refreshes the window. */
public record MenuPayload(String json) implements CustomPacketPayload {
    public static final Type<MenuPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("maglevfix", "menu"));
    public static final StreamCodec<ByteBuf, MenuPayload> CODEC = ByteBufCodecs.STRING_UTF8.map(MenuPayload::new, MenuPayload::json);

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
