package dev.grach.lumafind.mixin;

import dev.grach.lumafind.WorldProjection;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(GameRenderer.class)
abstract class GameRendererProjectionMixin implements WorldProjection {
    @Unique
    private final Matrix4f lumafind$projection = new Matrix4f();

    @ModifyArg(method = "renderLevel", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private Matrix4f lumafind$captureProjection(Matrix4f projection) {
        lumafind$projection.set(projection);
        return projection;
    }

    @Override
    public Matrix4fc lumafind$projection() {
        return lumafind$projection;
    }
}
