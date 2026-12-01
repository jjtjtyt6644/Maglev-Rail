package dev.maglevfix;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Server -> riding client, twice a second: what the in-train screen shows. */
public record RidePayload(String station, boolean atStation, int etaSeconds, int kmh) implements CustomPacketPayload {
    public static final Type<RidePayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("maglevfix", "ride"));
    public static final StreamCodec<ByteBuf, RidePayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, RidePayload::station,
            ByteBufCodecs.BOOL, RidePayload::atStation,
            ByteBufCodecs.VAR_INT, RidePayload::etaSeconds,
            ByteBufCodecs.VAR_INT, RidePayload::kmh,
            RidePayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
