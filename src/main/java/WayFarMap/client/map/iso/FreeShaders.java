package WayFarMap.client.map.iso;

import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;

import WayFarMap.WayFarMap;

/**
 * The free 3D view's two small shader programs (GLSL 1.20, any OpenGL 2 card): the terrain, which leaves out what is
 * above the cut, and the cut's lid, which finds the blocks the cut passes through in the columns' runs kept on the card
 * (so moving the cut changes one number). Without shaders the view falls back to a clip plane and no lid.
 */
final class FreeShaders {

    private FreeShaders() {}

    private static final String TERRAIN_VERTEX = "#version 120\n" //
        // A layer's hair: 16 steps of a 24-bit depth (in its -1..1), far under a block at any zoom.
        + "const float LAYER_DEPTH = 0.0000019;\n"
        + "varying vec4 vColor;\n"
        + "varying vec2 vUv;\n"
        + "varying vec2 vLight;\n"
        + "varying float vY;\n"
        + "varying vec2 vXZ;\n"
        // Where the mesh's positions are from and their step (positions kept as shorts, FreeMeshes): the cut and the
        // box are in blocks of the chunk or tile.
        + "uniform vec4 place;\n"
        + "void main() {\n"
        + "  gl_Position = ftransform();\n"
        + "  vColor = gl_Color;\n"
        + "  vUv = gl_MultiTexCoord0.xy;\n"
        // The layer of an overlay over its casing (FreeMesher.layered), in the block light from 256 up: drawn that
        // many hairs nearer, in its plane.
        + "  vec2 light = gl_MultiTexCoord1.xy;\n"
        + "  float layer = floor(light.x / 256.0);\n"
        + "  light.x -= layer * 256.0;\n"
        + "  gl_Position.z -= layer * LAYER_DEPTH * gl_Position.w;\n"
        + "  vLight = (light + 8.0) / 256.0;\n"
        + "  vec3 at = gl_Vertex.xyz * place.w + place.xyz;\n"
        + "  vY = at.y;\n"
        + "  vXZ = at.xz;\n"
        + "}\n";

    private static final String TERRAIN_FRAGMENT = "#version 120\n" //
        + "uniform sampler2D atlas;\n"
        + "uniform sampler2D lightmap;\n"
        + "uniform float cut;\n"
        + "uniform float textured;\n"
        + "uniform float alphaRef;\n"
        + "uniform vec4 box;\n"
        + "varying vec4 vColor;\n"
        + "varying vec2 vUv;\n"
        + "varying vec2 vLight;\n"
        + "varying float vY;\n"
        + "varying vec2 vXZ;\n"
        + "void main() {\n"
        + "  if (vY > cut) discard;\n"
        + "  if (vXZ.x < box.x || vXZ.y < box.y || vXZ.x > box.z || vXZ.y > box.w) discard;\n"
        + "  vec4 c = vColor;\n"
        + "  if (textured > 0.5) c *= texture2D(atlas, vUv);\n"
        + "  if (c.a < alphaRef) discard;\n"
        + "  c.rgb *= texture2D(lightmap, vLight).rgb;\n"
        + "  gl_FragColor = c;\n"
        + "}\n";

    private static final String LID_VERTEX = "#version 120\n" //
        + "varying vec2 vSlot;\n"
        + "void main() {\n"
        + "  gl_Position = ftransform();\n"
        + "  vSlot = gl_MultiTexCoord0.xy;\n"
        + "}\n";

    /**
     * Heads: a 23-bit address in RGB and a 9-bit count in A and the high bit of R. Runs: top (r), bottom (g)
     * and material (b low, a high byte), the column's top first. Materials: four texels in a row for (u0, v0) and
     * (du, dv) as 16-bit fractions, average color with a = 1 for water, and tint. Eight steps find the run just
     * under the cut, including all 256 heights of a full column.
     */
    private static final String LID_FRAGMENT = "" //
        + "uniform sampler2D atlas;\n"
        + "uniform sampler2D heads;\n"
        + "uniform sampler2D runs;\n"
        + "uniform sampler2D materials;\n"
        + "uniform float headsSize;\n"
        + "uniform vec2 runsSize;\n"
        + "uniform vec2 materialsSize;\n"
        + "uniform float layer;\n"
        + "uniform float textured;\n"
        + "uniform float pass;\n"
        + "uniform float light;\n"
        + "varying vec2 vSlot;\n"
        + "float b(float v) { return floor(v * 255.0 + 0.5); }\n"
        + "float word(vec2 v) { return (b(v.x) * 256.0 + b(v.y)) / 65535.0; }\n"
        + "vec4 run(float address) {\n"
        + "  float row = floor(address / runsSize.x);\n"
        + "  return texture2D(runs, (vec2(address - row * runsSize.x, row) + 0.5) / runsSize);\n"
        + "}\n"
        + "void main() {\n"
        // The slope of the block grid on screen, for the atlas's detail level: taken before anything branches.
        + "  vec2 gx = dFdx(vSlot);\n"
        + "  vec2 gy = dFdy(vSlot);\n"
        + "  vec2 texel = floor(vSlot);\n"
        + "  vec4 h = texture2D(heads, (texel + 0.5) / headsSize);\n"
        + "  float count = b(h.a) + floor(b(h.r) / 128.0) * 256.0;\n"
        + "  float start = mod(b(h.r), 128.0) * 65536.0 + b(h.g) * 256.0 + b(h.b);\n"
        + "  float lo = 0.0;\n"
        // A 256-run column covers every layer. The last candidate is necessarily the bottom block.
        + "  float hi = min(count, 255.0);\n"
        + "  for (int i = 0; i < 8; i++) {\n"
        + "    float mid = floor((lo + hi) * 0.5);\n"
        + "    float below = b(run(start + mid).g) <= layer ? 1.0 : 0.0;\n"
        + "    float open = lo < hi ? 1.0 : 0.0;\n"
        + "    hi = mix(hi, mix(hi, mid, below), open);\n"
        + "    lo = mix(lo, mix(mid + 1.0, lo, below), open);\n"
        + "  }\n"
        + "  vec4 r = run(start + min(lo, max(count - 1.0, 0.0)));\n"
        + "  float m = b(r.b) + b(r.a) * 256.0;\n"
        + "  vec2 at = (vec2(mod(m, 256.0) * 4.0, floor(m / 256.0)) + 0.5) / materialsSize;\n"
        + "  vec2 step = vec2(1.0 / materialsSize.x, 0.0);\n"
        + "  vec4 average = texture2D(materials, at + step * 2.0);\n"
        + "  vec4 a = texture2D(materials, at);\n"
        + "  vec4 d = texture2D(materials, at + step);\n"
        + "  vec2 size = vec2(word(d.rg), word(d.ba));\n"
        + "  vec2 uv = vec2(word(a.rg), word(a.ba)) + fract(vSlot) * size;\n"
        + "  vec4 t = SAMPLE;\n"
        + "  if (count < 0.5 || lo >= count || b(r.r) < layer) discard;\n"
        + "  float water = average.a > 0.9 ? 1.0 : 0.0;\n"
        + "  if (abs(water - pass) > 0.5) discard;\n"
        + "  bool plain = textured < 0.5 || (average.a > 0.25 && average.a < 0.9);\n"
        + "  vec4 c = plain ? vec4(average.rgb, 1.0) : t;\n"
        + "  if (pass < 0.5 && c.a < 0.1) discard;\n"
        + "  c.rgb *= texture2D(materials, at + step * 3.0).rgb * light;\n"
        + "  if (pass > 0.5) c.a *= 0.8;\n"
        + "  gl_FragColor = c;\n"
        + "}\n";

    /** With the detail level from the grid's slope where the card can be told it, else from the atlas's own. */
    private static String lidFragment(boolean gradients) {
        return gradients
            ? "#version 120\n#extension GL_ARB_shader_texture_lod : require\n"
                + LID_FRAGMENT.replace("SAMPLE", "texture2DGradARB(atlas, uv, gx * size, gy * size)")
            : "#version 120\n" + LID_FRAGMENT.replace("SAMPLE", "texture2D(atlas, uv)");
    }

    static int terrain = -1, lid = -1;
    static int tCut, tTextured, tAlphaRef, tAtlas, tLightmap, tBox, tPlace;
    static int lAtlas, lHeads, lRuns, lMaterials, lHeadsSize, lRunsSize, lMaterialsSize, lLayer, lTextured, lPass,
        lLight;
    private static Boolean ready;

    /** Whether the programs are there (made on first call). Render thread. */
    static boolean ready() {
        if (ready != null) {
            return ready;
        }
        ready = false;
        if (Boolean.getBoolean("wayfarmap.noShaders")) {
            return false;
        }
        try {
            ContextCapabilities caps = GLContext.getCapabilities();
            if (!caps.OpenGL20) {
                return false;
            }
            terrain = program(TERRAIN_VERTEX, TERRAIN_FRAGMENT, "terrain");
            lid = caps.GL_ARB_shader_texture_lod ? program(LID_VERTEX, lidFragment(true), "lid") : -1;
            if (lid <= 0) {
                lid = program(LID_VERTEX, lidFragment(false), "lid");
            }
            if (terrain <= 0 || lid <= 0) {
                return false;
            }
            tCut = GL20.glGetUniformLocation(terrain, "cut");
            tTextured = GL20.glGetUniformLocation(terrain, "textured");
            tAlphaRef = GL20.glGetUniformLocation(terrain, "alphaRef");
            tAtlas = GL20.glGetUniformLocation(terrain, "atlas");
            tLightmap = GL20.glGetUniformLocation(terrain, "lightmap");
            tBox = GL20.glGetUniformLocation(terrain, "box");
            tPlace = GL20.glGetUniformLocation(terrain, "place");
            lAtlas = GL20.glGetUniformLocation(lid, "atlas");
            lHeads = GL20.glGetUniformLocation(lid, "heads");
            lRuns = GL20.glGetUniformLocation(lid, "runs");
            lMaterials = GL20.glGetUniformLocation(lid, "materials");
            lHeadsSize = GL20.glGetUniformLocation(lid, "headsSize");
            lRunsSize = GL20.glGetUniformLocation(lid, "runsSize");
            lMaterialsSize = GL20.glGetUniformLocation(lid, "materialsSize");
            lLayer = GL20.glGetUniformLocation(lid, "layer");
            lTextured = GL20.glGetUniformLocation(lid, "textured");
            lPass = GL20.glGetUniformLocation(lid, "pass");
            lLight = GL20.glGetUniformLocation(lid, "light");
            ready = true;
        } catch (Throwable t) {
            WayFarMap.LOG.warn("Free 3D view: no shaders, the cut is drawn without its lid", t);
        }
        return ready;
    }

    private static int program(String vertex, String fragment, String name) {
        int vs = shader(GL20.GL_VERTEX_SHADER, vertex, name);
        int fs = shader(GL20.GL_FRAGMENT_SHADER, fragment, name);
        if (vs <= 0 || fs <= 0) {
            return -1;
        }
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, vs);
        GL20.glAttachShader(program, fs);
        GL20.glLinkProgram(program);
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            WayFarMap.LOG
                .warn("Free 3D view: the {} shader didn't link: {}", name, GL20.glGetProgramInfoLog(program, 4096));
            return -1;
        }
        return program;
    }

    private static int shader(int type, String source, String name) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            WayFarMap.LOG
                .warn("Free 3D view: the {} shader didn't compile: {}", name, GL20.glGetShaderInfoLog(shader, 4096));
            return -1;
        }
        return shader;
    }

    static void forget() {
        // Programs live as long as the game's context; nothing to free on a world change.
    }
}
