package WayFarMap.client.map.iso;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Arrays;

import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;
import org.lwjgl.opengl.Pbuffer;
import org.lwjgl.opengl.PixelFormat;

/** Compares the caller's actual GL state around creation, release, readback, resize and a throwing draw. */
public final class FramebufferProbe {

    private static boolean core;
    private static int read, draw, depth, texture;
    private static int[] initial;
    private static int failures;

    private static int[] state() {
        int fbo = GL11.glGetInteger(OwnFramebuffer.BINDING);
        return new int[] { core ? GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING) : fbo, fbo,
            GL11.glGetInteger(EXTFramebufferObject.GL_RENDERBUFFER_BINDING_EXT),
            GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT), GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH),
            GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS), GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS),
            GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D), GL11.glGetInteger(GL11.GL_MATRIX_MODE) };
    }

    private static void setUp() {
        if (core) {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, draw);
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, depth);
        } else {
            EXTFramebufferObject.glBindFramebufferEXT(EXTFramebufferObject.GL_FRAMEBUFFER_EXT, draw);
            EXTFramebufferObject.glBindRenderbufferEXT(EXTFramebufferObject.GL_RENDERBUFFER_EXT, depth);
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glMatrixMode(GL11.GL_TEXTURE);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 8);
        // A short row makes broken code overlap rows without exceeding the destination buffer.
        GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 2);
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 1);
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 1);
        initial = state();
    }

    private static void check(String stage) {
        int[] actual = state();
        int error = GL11.glGetError();
        boolean ok = Arrays.equals(initial, actual) && error == GL11.GL_NO_ERROR;
        if (!ok) failures++;
        System.out.println((ok ? "OK " : "FAIL ") + stage + " " + Arrays.toString(actual) + " GL error " + error);
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    /** Exercise both generations of the Look constructor and private Block class without an in-game profile. */
    private static void step(int tileSize, boolean fail) throws Exception {
        setUp();
        FreeView.fail = fail;
        Object shots = field(FreeShots.class, "INSTANCE").get(null);
        Constructor<?> lookCtor = FreeShots.Look.class.getDeclaredConstructors()[0];
        lookCtor.setAccessible(true);
        boolean legacy = lookCtor.getParameterCount() == 5;
        Object look = legacy ? lookCtor.newInstance(0, IsoProjection.of(0), 1.0, tileSize, false)
            : lookCtor.newInstance(new Object(), 0, IsoProjection.of(0), 1.0, tileSize, false);
        Class<?> blockType = Class.forName(FreeShots.class.getName() + "$Block");
        Constructor<?> blockCtor = blockType.getDeclaredConstructor(FreeShots.Look.class, int.class, int.class);
        blockCtor.setAccessible(true);
        Object block = blockCtor.newInstance(look, 0, 0);
        field(blockType, "started").setLong(block, legacy ? System.currentTimeMillis() : System.nanoTime());
        field(blockType, "settledFrames").setInt(block, 2);
        Method step = FreeShots.class.getDeclaredMethod("step", blockType);
        step.setAccessible(true);
        try {
            step.invoke(shots, block);
            if (fail) throw new AssertionError("Draw failure was not observed");
            ByteBuffer rgba = (ByteBuffer) field(FreeShots.class, "read").get(shots);
            int side = tileSize * 4;
            int wrong = 0;
            for (int i = 0; i < side * side * 4; i += 4) {
                if (rgba.get(i) != -1 || rgba.get(i + 1) != 0 || rgba.get(i + 2) != 0 || rgba.get(i + 3) != -1) {
                    wrong++;
                }
            }
            if (wrong > 0) failures++;
            System.out.println("RGBA mismatches " + wrong + "/" + side * side);
        } catch (InvocationTargetException e) {
            if (!fail || !"Injected draw failure".equals(e.getCause().getMessage())) throw e;
        }
        check(fail ? "failed draw" : "readback " + tileSize);
    }

    public static void main(String[] args) throws Exception {
        Pbuffer pbuffer = new Pbuffer(16, 16, new PixelFormat(), null, null);
        try {
            pbuffer.makeCurrent();
            if (!OwnFramebuffer.supported()) throw new IllegalStateException("No framebuffer support");
            core = !"ext".equals(args[0]);
            if (core ? !GLContext.getCapabilities().OpenGL30 : !GLContext.getCapabilities().GL_EXT_framebuffer_object) {
                System.out.println("Unsupported GL path " + args[0]);
                return;
            }
            field(OwnFramebuffer.class, "core").setBoolean(null, core);
            System.out.println(GL11.glGetString(GL11.GL_VERSION) + " " + GL11.glGetString(GL11.GL_RENDERER)
                + " " + OwnFramebuffer.kind());
            if (core) {
                read = GL30.glGenFramebuffers();
                draw = GL30.glGenFramebuffers();
                depth = GL30.glGenRenderbuffers();
            } else {
                draw = EXTFramebufferObject.glGenFramebuffersEXT();
                depth = EXTFramebufferObject.glGenRenderbuffersEXT();
            }
            texture = GL11.glGenTextures();
            setUp();
            System.out.println("Initial " + Arrays.toString(initial));
            OwnFramebuffer fb = new OwnFramebuffer(16, 16, true);
            check("constructor");
            setUp();
            fb.release();
            check("release");
            step(4, false);
            step(8, false);
            step(8, true);
            if (failures != 0) throw new AssertionError(failures + " checks failed");
        } finally {
            pbuffer.destroy();
        }
    }
}
