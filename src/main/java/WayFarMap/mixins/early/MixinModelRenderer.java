package WayFarMap.mixins.early;

import net.minecraft.client.model.ModelRenderer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import WayFarMap.client.map.iso.ModelCapture;

/**
 * Lets the 3D map take a model part's boxes as the part starts to draw, while it takes a tile entity's model
 * ({@link ModelCapture}). Does nothing at any other time, and never stops the part from drawing.
 */
@Mixin(ModelRenderer.class)
public abstract class MixinModelRenderer {

    @Inject(method = "render", at = @At("HEAD"))
    private void wayfarmap$takePart(float scale, CallbackInfo ci) {
        if (ModelCapture.active()) {
            ModelCapture.part((ModelRenderer) (Object) this, scale, false);
        }
    }

    @Inject(method = "renderWithRotation", at = @At("HEAD"))
    private void wayfarmap$takeTurnedPart(float scale, CallbackInfo ci) {
        if (ModelCapture.active()) {
            ModelCapture.part((ModelRenderer) (Object) this, scale, true);
        }
    }
}
