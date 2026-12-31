package WayFarMap.mixins.early;

import net.minecraft.tileentity.TileEntity;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import WayFarMap.client.TilesEverywhere;

/**
 * While the 3D map test runs ({@link TilesEverywhere}), a tile entity is as near the camera as can be when the client
 * asks: the game and Angelica draw its model however far it is. Changes nothing at any other time, nor on the server.
 */
@Mixin(value = TileEntity.class, remap = false)
public abstract class MixinTileEntity {

    @Inject(method = "getDistanceFrom", at = @At("HEAD"), cancellable = true)
    private void wayfarmap$near(double x, double y, double z, CallbackInfoReturnable<Double> cir) {
        if (TilesEverywhere.now()) {
            cir.setReturnValue(0.0);
        }
    }
}
