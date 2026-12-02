package dev.maglevfix.board;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Holds the board's rows (computed on the server every second, synced to clients). */
public class DepartureBoardBlockEntity extends BlockEntity {
    /** each row: kind \t destination \t platform \t due */
    public List<String> rows = new ArrayList<>();
    public String title = "";

    public DepartureBoardBlockEntity(BlockPos pos, BlockState state) { super(ModBlocks.BOARD_BE.get(), pos, state); }

    void serverTick() {
        if (level == null || level.getGameTime() % 20 != (worldPosition.asLong() & 15)) return;   // spread the work out
        boolean big = getBlockState().getValue(DepartureBoardBlock.BIG);
        BoardData.Result r = BoardData.compute(level.getServer(), worldPosition, big);
        if (r.title().equals(title) && r.rows().equals(rows)) return;
        title = r.title();
        rows = r.rows();
        setChanged();
        level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 2);
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider reg) {
        super.saveAdditional(tag, reg);
        tag.putString("Title", title);
        ListTag l = new ListTag();
        for (String r : rows) l.add(StringTag.valueOf(r));
        tag.put("Rows", l);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider reg) {
        super.loadAdditional(tag, reg);
        title = tag.getString("Title");
        rows = new ArrayList<>();
        for (Tag t : tag.getList("Rows", Tag.TAG_STRING)) rows.add(t.getAsString());
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider reg) { return saveWithoutMetadata(reg); }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() { return ClientboundBlockEntityDataPacket.create(this); }
}
