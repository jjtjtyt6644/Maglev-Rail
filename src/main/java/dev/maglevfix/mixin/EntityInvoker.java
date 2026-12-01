package dev.maglevfix.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Entity.class)
public interface EntityInvoker {
    @Invoker("lerpPositionAndRotationStep")
    void maglevfix$lerpStep(int steps, double x, double y, double z, double yRot, double xRot);
}
