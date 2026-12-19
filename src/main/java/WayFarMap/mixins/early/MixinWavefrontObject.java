package WayFarMap.mixins.early;

import net.minecraftforge.client.model.obj.WavefrontObject;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import WayFarMap.client.map.iso.ModelCapture;

/**
 * Lets the 3D map take a whole Forge OBJ model's faces as it starts {@code renderAll}, while it takes a tile entity's
 * model ({@link ModelCapture}): with Angelica that draws from a vertex buffer, past the groups. Does nothing at any
 * other time, and never stops the model from drawing.
 */
@Mixin(value = WavefrontObject.class, remap = false)
public abstract class MixinWavefrontObject {

    @Inject(method = "renderAll", at = @At("HEAD"))
    private void wayfarmap$takeAll(CallbackInfo ci) {
        if (ModelCapture.active()) {
            ModelCapture.objAll((WavefrontObject) (Object) this);
        }
    }

    @Inject(method = "renderAll", at = @At("RETURN"))
    private void wayfarmap$tookAll(CallbackInfo ci) {
        ModelCapture.objAllDone();
    }
}
