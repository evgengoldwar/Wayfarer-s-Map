package WayFarMap.mixins.late.gregtech;

import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import WayFarMap.client.map.iso.LiveWorld;
import gregtech.api.interfaces.ITexture;

/**
 * GregTech keeps the overlays it puts on casings (the big rotor of a large turbine or of the industrial centrifuge,
 * over the eight casings round its controller) by world, and finds the world from the block access a casing is drawn
 * with. The 3D map draws with its own: given the game's world it stands for, so the rotor is drawn whole on the map,
 * not only on the controller. GregTech also puts the rotor on after the casings may have been drawn, and changes it
 * as the turbine turns, without anything of the casings changing: the map is told, and draws them again; taking the
 * overlays of a chunk let go is not a change.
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

    /** Every overlay put on goes through here (the turbine's nine, the centrifuge's): the client world's. */
    @Inject(
        method = "set(IIIIIILnet/minecraftforge/common/util/ForgeDirection;Lgregtech/api/interfaces/ITexture;I)"
            + "Lgregtech/api/render/RenderOverlay$OverlayTicket;",
        at = @At("RETURN"),
        require = 0)
    private void wayfarmap$overlaySet(int xOwner, int yOwner, int zOwner, int x, int y, int z, ForgeDirection dir,
        ITexture texture, int zlevel, CallbackInfoReturnable<?> cir) {
        LiveWorld.overlayChanged(x, y, z);
    }

    @Inject(method = "onChunkUnload", at = @At("HEAD"), require = 0)
    private static void wayfarmap$unloadStarts(World world, ChunkCoordIntPair chunk, CallbackInfo ci) {
        LiveWorld.unloadingOverlays(true);
    }

    @Inject(method = "onChunkUnload", at = @At("RETURN"), require = 0)
    private static void wayfarmap$unloadEnds(World world, ChunkCoordIntPair chunk, CallbackInfo ci) {
        LiveWorld.unloadingOverlays(false);
    }
}
