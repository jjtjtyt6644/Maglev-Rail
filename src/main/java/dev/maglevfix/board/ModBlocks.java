package dev.maglevfix.board;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModBlocks {
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("maglevfix");
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("maglevfix");
    public static final net.neoforged.neoforge.registries.DeferredItem<MaglevPhoneItem> PHONE =
            ITEMS.register("maglev_phone", () -> new MaglevPhoneItem(new net.minecraft.world.item.Item.Properties().stacksTo(1)));
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, "maglevfix");

    public static final DeferredBlock<DepartureBoardBlock> BOARD = BLOCKS.register("departure_board",
            () -> new DepartureBoardBlock(BlockBehaviour.Properties.of().mapColor(MapColor.COLOR_BLACK).strength(1.0f)
                    .noCollission().noOcclusion().lightLevel(s -> 10)));

    @SuppressWarnings("DataFlowIssue")
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<DepartureBoardBlockEntity>> BOARD_BE =
            BLOCK_ENTITIES.register("departure_board", () -> BlockEntityType.Builder.of(DepartureBoardBlockEntity::new, BOARD.get()).build(null));

    private ModBlocks() {}

    public static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        modBus.addListener(net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent.class, e -> {
            if (e.getTabKey() == net.minecraft.world.item.CreativeModeTabs.TOOLS_AND_UTILITIES) e.accept(PHONE.get());
        });
        BLOCK_ENTITIES.register(modBus);
    }
}
