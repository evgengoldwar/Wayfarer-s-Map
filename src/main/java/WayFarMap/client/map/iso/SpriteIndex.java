package WayFarMap.client.map.iso;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;

/** Finds the sprite of the block atlas a texture coordinate is in. Render thread. */
final class SpriteIndex {

    static TextureMap atlas() {
        try {
            return (TextureMap) Minecraft.getMinecraft()
                .getTextureManager()
                .getTexture(TextureMap.locationBlocksTexture);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static final int GRID = 512;
    private static SpriteIndex current;
    private static Field uploaded;

    private final Object map;
    private final int signature;
    private final TextureAtlasSprite[][] grid = new TextureAtlasSprite[GRID * GRID][];

    private SpriteIndex(Object map, int signature, Iterable<TextureAtlasSprite> sprites) {
        this.map = map;
        this.signature = signature;
        List<List<TextureAtlasSprite>> lists = new ArrayList<>(GRID * GRID);
        for (int i = 0; i < GRID * GRID; i++) {
            lists.add(null);
        }
        for (TextureAtlasSprite sprite : sprites) {
            int x0 = cell(sprite.getMinU()), x1 = cell(sprite.getMaxU());
            int y0 = cell(sprite.getMinV()), y1 = cell(sprite.getMaxV());
            for (int gy = y0; gy <= y1; gy++) {
                for (int gx = x0; gx <= x1; gx++) {
                    List<TextureAtlasSprite> list = lists.get(gy * GRID + gx);
                    if (list == null) {
                        lists.set(gy * GRID + gx, list = new ArrayList<>(2));
                    }
                    list.add(sprite);
                }
            }
        }
        for (int i = 0; i < grid.length; i++) {
            List<TextureAtlasSprite> list = lists.get(i);
            if (list != null) {
                grid[i] = list.toArray(new TextureAtlasSprite[0]);
            }
        }
    }

    private static int cell(float f) {
        return Math.max(0, Math.min(GRID - 1, (int) Math.floor(f * GRID)));
    }

    TextureAtlasSprite find(float u, float v) {
        TextureAtlasSprite[] list = grid[cell(v) * GRID + cell(u)];
        if (list == null) {
            return null;
        }
        for (TextureAtlasSprite sprite : list) {
            if (u >= sprite.getMinU() && u <= sprite.getMaxU() && v >= sprite.getMinV() && v <= sprite.getMaxV()) {
                return sprite;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    static SpriteIndex get() {
        TextureMap atlas = atlas();
        if (atlas == null) {
            return null;
        }
        try {
            if (uploaded == null) {
                for (String name : new String[] { "mapUploadedSprites", "field_94252_e" }) {
                    try {
                        uploaded = TextureMap.class.getDeclaredField(name);
                        uploaded.setAccessible(true);
                        break;
                    } catch (NoSuchFieldException ignored) {}
                }
                if (uploaded == null) {
                    return null;
                }
            }
            Map<String, TextureAtlasSprite> map = (Map<String, TextureAtlasSprite>) uploaded.get(atlas);
            if (map == null || map.isEmpty()) {
                return null;
            }
            // Laid out anew when the resources are reloaded: worked out again then.
            int signature = map.size();
            TextureAtlasSprite any = map.values()
                .iterator()
                .next();
            signature = signature * 31 + any.getOriginX() * 7
                + any.getOriginY()
                + Float.floatToIntBits(any.getMinU());
            SpriteIndex index = current;
            if (index == null || index.map != map || index.signature != signature) {
                current = index = new SpriteIndex(map, signature, map.values());
            }
            return index;
        } catch (Throwable t) {
            return null;
        }
    }
}
