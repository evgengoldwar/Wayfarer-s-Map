package WayFarMap.mixins.late.gregtech;

import net.minecraft.world.IBlockAccess;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import WayFarMap.client.map.iso.LiveWorld;

/**
 * GregTech keeps the overlays it puts on casings (the big rotor of a large turbine or of the industrial centrifuge,
 * over the eight casings round its controller) by world, and finds the world from the block access a casing is drawn
 * with. The 3D map draws with its own: given the game's world it stands for, so the rotor is drawn whole on the map,
 * not only on the controller.
 */
@Mixin(targets = "gregtech.api.render.RenderOverlay", remap = false)
public abstract class MixinRenderOverlay {

    @ModifyVariable(
        method = "get(Lnet/minecraft/world/IBlockAccess;III)[Lgregtech/api/interfaces/ITexture;",
        at = @At("HEAD"),
        argsOnly = true)
    private static IBlockAccess wayfarmap$mapWorld(IBlockAccess access) {
        return LiveWorld.of(access);
    }
}
