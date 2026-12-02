package dev.maglevfix.board;

import dev.maglevfix.MaglevData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/** Maglev Phone: right-click for the journey planner (where am I, departures, which platform/train to take). */
public class MaglevPhoneItem extends Item {
    public MaglevPhoneItem(Properties p) { super(p); }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        if (!level.isClientSide && player instanceof ServerPlayer sp) {
            MaglevData.phone(sp.createCommandSourceStack());
            level.playSound(null, player.blockPosition(), SoundEvents.UI_BUTTON_CLICK.value(), player.getSoundSource(), 0.4f, 1.6f);
        }
        return InteractionResultHolder.sidedSuccess(player.getItemInHand(hand), level.isClientSide);
    }
}
