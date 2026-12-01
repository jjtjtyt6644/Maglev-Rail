package dev.maglevfix.mixin;

import net.minecraft.world.entity.vehicle.AbstractMinecart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(AbstractMinecart.class)
public interface AbstractMinecartAccessor {
    @Accessor("lerpSteps") int maglevfix$getLerpSteps();
    @Accessor("lerpSteps") void maglevfix$setLerpSteps(int steps);
    @Accessor("lerpX") double maglevfix$getLerpX();
    @Accessor("lerpY") double maglevfix$getLerpY();
    @Accessor("lerpZ") double maglevfix$getLerpZ();
    @Accessor("lerpYRot") double maglevfix$getLerpYRot();
    @Accessor("lerpXRot") double maglevfix$getLerpXRot();
}
