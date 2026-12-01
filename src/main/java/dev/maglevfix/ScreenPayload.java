package dev.maglevfix;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server -> client, several times a second: what the passenger-information screen at the top shows.
 * kind: 0 riding (moving), 1 riding (at a station), 2 platform (waiting), 3 platform (train arriving), 4 platform (train in).
 */
public record ScreenPayload(String header, String big, String sub, String warn, int kind) implements CustomPacketPayload {
    public static final Type<ScreenPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("maglevfix", "screen"));
    public static final StreamCodec<ByteBuf, ScreenPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, ScreenPayload::header,
            ByteBufCodecs.STRING_UTF8, ScreenPayload::big,
            ByteBufCodecs.STRING_UTF8, ScreenPayload::sub,
            ByteBufCodecs.STRING_UTF8, ScreenPayload::warn,
            ByteBufCodecs.VAR_INT, ScreenPayload::kind,
            ScreenPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
