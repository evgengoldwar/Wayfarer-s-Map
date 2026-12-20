package WayFarMap.mixins.early;

import net.minecraft.client.renderer.Tessellator;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import WayFarMap.client.map.iso.ModelCapture;

/**
 * Lets the 3D map take what a tile entity's renderer draws with the tessellator, as it is drawn, while it takes the
 * model ({@link ModelCapture}): with Angelica such a draw never reaches its feedback (Draconic Evolution's energy
 * core stabilizers were left out). Does nothing at any other time, and never stops the drawing.
 */
@Mixin(Tessellator.class)
public abstract class MixinTessellatorCapture {

    @Inject(method = "draw", at = @At("HEAD"))
    private void wayfarmap$takeDrawn(CallbackInfoReturnable<Integer> cir) {
        if (ModelCapture.active()) {
            ModelCapture.tessellator((Tessellator) (Object) this);
        }
    }
}
