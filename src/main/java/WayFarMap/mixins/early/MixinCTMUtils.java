package WayFarMap.mixins.early;

import net.minecraft.block.Block;
import net.minecraft.util.IIcon;
import net.minecraft.world.IBlockAccess;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import WayFarMap.client.map.iso.ModelCapture;

/**
 * Leaves Angelica's connected textures out of the block models the 3D map makes ({@link ModelCapture#making}): the
 * block's own icon, which the map joins itself as it draws. Applied only with Angelica ({@code EarlyMixins}); the
 * game's own drawing is as before.
 */
@Mixin(targets = "com.prupe.mcpatcher.ctm.CTMUtils", remap = false)
public abstract class MixinCTMUtils {

    @Inject(
        method = "getBlockIcon(Lnet/minecraft/util/IIcon;Lnet/minecraft/block/Block;Lnet/minecraft/world/IBlockAccess;IIII)Lnet/minecraft/util/IIcon;",
        at = @At("HEAD"),
        cancellable = true)
    private static void wayfarmap$plainForMap(IIcon icon, Block block, IBlockAccess access, int x, int y, int z,
        int side, CallbackInfoReturnable<IIcon> cir) {
        if (ModelCapture.making()) {
            cir.setReturnValue(icon);
        }
    }
}
