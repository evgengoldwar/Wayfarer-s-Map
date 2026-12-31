package WayFarMap.mixinplugin;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import net.minecraft.launchwrapper.Launch;

import org.spongepowered.asm.lib.ClassReader;
import org.spongepowered.asm.lib.Opcodes;
import org.spongepowered.asm.lib.tree.ClassNode;
import org.spongepowered.asm.lib.tree.FieldNode;
import org.spongepowered.asm.lib.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import cpw.mods.fml.relauncher.FMLLaunchHandler;

/** The early mixins' gate: those into a coremod (Angelica) only when it is there. */
public class EarlyMixins implements IMixinConfigPlugin {

    @Override
    public void onLoad(String mixinPackage) {}

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (mixinClassName.endsWith("MixinAngelicaFeedback") || mixinClassName.endsWith("MixinCTMUtils")) {
            return compatible(targetClassName, mixinClassName.endsWith("MixinAngelicaFeedback"));
        }
        return true;
    }

    /** Check optional targets without loading them. A renamed private field must not break startup. */
    private static boolean compatible(String name, boolean feedback) {
        try {
            byte[] bytes = Launch.classLoader.getClassBytes(name);
            if (bytes == null) {
                return false;
            }
            ClassNode target = new ClassNode();
            new ClassReader(bytes)
                .accept(target, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            String methodName = feedback ? "emitVertex" : "getBlockIcon";
            String descriptor = feedback ? "(II)V"
                : "(Lnet/minecraft/util/IIcon;Lnet/minecraft/block/Block;Lnet/minecraft/world/IBlockAccess;IIII)Lnet/minecraft/util/IIcon;";
            for (MethodNode method : target.methods) {
                if (methodName.equals(method.name) && descriptor.equals(method.desc)
                    && (method.access & Opcodes.ACC_STATIC) != 0) {
                    if (!feedback || (field(target, "feedbackBuffer", "Ljava/nio/FloatBuffer;")
                        && field(target, "feedbackBufferSize", "I")
                        && field(target, "feedbackMask", "I")
                        && field(target, "feedbackCount", "I")
                        && field(target, "readbackBuf", "Ljava/nio/ByteBuffer;"))) {
                        return true;
                    }
                }
            }
            org.apache.logging.log4j.LogManager.getLogger("WayFarMap")
                .warn("Skipping incompatible Angelica hook for {}", name);
        } catch (Throwable t) {
            org.apache.logging.log4j.LogManager.getLogger("WayFarMap")
                .warn("Could not inspect " + name, t);
        }
        return false;
    }

    private static boolean field(ClassNode target, String name, String descriptor) {
        for (FieldNode field : target.fields) {
            if (name.equals(field.name) && descriptor.equals(field.desc) && (field.access & Opcodes.ACC_STATIC) != 0) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    private static boolean present(String className) {
        try {
            return Launch.classLoader.getClassBytes(className) != null;
        } catch (IOException e) {
            org.apache.logging.log4j.LogManager.getLogger("WayFarMap")
                .warn("Cannot locate " + className, e);
            return false;
        }
    }

    @Override
    public List<String> getMixins() {
        String mode = System.getProperty("wayfarmap.3dMapTest");
        if ((Boolean.parseBoolean(mode) || "file".equalsIgnoreCase(mode)) && FMLLaunchHandler.side()
            .isClient() && present("WayFarMap.mixins.early.MixinTileEntity")) {
            return Collections.singletonList("MixinTileEntity");
        }
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
