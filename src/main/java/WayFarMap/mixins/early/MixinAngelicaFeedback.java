package WayFarMap.mixins.early;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import WayFarMap.client.map.iso.AngelicaFeedback;
import WayFarMap.client.map.iso.ModelCapture;

/**
 * Angelica's stand-in for OpenGL's feedback mode gives every vertex its place but no texture coordinates and a white
 * color. While the 3D map takes a tile entity's model ({@link ModelCapture}), each vertex it has just given gets the
 * texture coordinates and color the draw holds for it ({@link AngelicaFeedback}): what is drawn from display lists,
 * the tessellator or {@code glBegin} (SGCraft's stargate) then has its texture on the map. Applied only with Angelica
 * ({@code EarlyMixins}); does nothing at any other time.
 */
@Mixin(targets = "com.gtnewhorizons.angelica.glsm.FeedbackManager", remap = false)
public abstract class MixinAngelicaFeedback {

    @Shadow
    private static FloatBuffer feedbackBuffer;
    @Shadow
    private static int feedbackBufferSize;
    @Shadow
    private static int feedbackMask;
    @Shadow
    private static int feedbackCount;
    @Shadow
    private static ByteBuffer readbackBuf;

    @Inject(method = "emitVertex(II)V", at = @At("RETURN"))
    private static void wayfarmap$vertexLooks(int index, int stride, CallbackInfo ci) {
        if (ModelCapture.active()) {
            AngelicaFeedback
                .vertex(readbackBuf, index, stride, feedbackBuffer, feedbackCount, feedbackBufferSize, feedbackMask);
        }
    }
}
