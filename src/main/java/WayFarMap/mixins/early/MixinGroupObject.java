package WayFarMap.mixins.early;

import net.minecraft.client.renderer.Tessellator;
import net.minecraftforge.client.model.obj.GroupObject;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import WayFarMap.client.map.iso.ModelCapture;

/**
 * Lets the 3D map take a group of a Forge OBJ model's faces as it starts to draw ({@code renderPart},
 * {@code renderOnly}, ...), while it takes a tile entity's model ({@link ModelCapture}): OpenGL's feedback gives
 * nothing of it with Angelica. Does nothing at any other time, and never stops the group from drawing.
 */
@Mixin(value = GroupObject.class, remap = false)
public abstract class MixinGroupObject {

    @Inject(method = "render(Lnet/minecraft/client/renderer/Tessellator;)V", at = @At("HEAD"))
    private void wayfarmap$takeGroup(Tessellator tessellator, CallbackInfo ci) {
        if (ModelCapture.active()) {
            ModelCapture.objGroup((GroupObject) (Object) this);
        }
    }
}
