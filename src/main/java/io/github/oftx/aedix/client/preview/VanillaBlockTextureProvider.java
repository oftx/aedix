package io.github.oftx.aedix.client.preview;

import io.github.oftx.aedix.client.render.BlockStateResolver;
import io.github.oftx.aedix.core.geometry.BlockStateUtil;
import io.github.oftx.aedix.core.preview.BlockTextureProvider;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Extracts real per-face vanilla (and active resource-pack) block textures from Minecraft 26.3's
 * baked block models, ResourceManager PNGs, and BlockColors tint sources, caching them as
 * lightweight ARGB arrays for fast offscreen and preview-stage rasterization.
 */
public final class VanillaBlockTextureProvider implements BlockTextureProvider {

    private static final Direction[] DIRECTIONS = {
            Direction.UP,
            Direction.DOWN,
            Direction.NORTH,
            Direction.SOUTH,
            Direction.EAST,
            Direction.WEST
    };

    private static final FaceTexture MISSING_SENTINEL = new FaceTexture(0, 0, new int[0]);

    private final BlockStateResolver stateResolver = new BlockStateResolver();
    private final Map<String, FaceTexture> faceCache = new ConcurrentHashMap<>();
    private final Map<Identifier, FaceTexture> spriteImageCache = new ConcurrentHashMap<>();

    @Override
    public FaceTexture getFaceTexture(String blockStateString, int faceIndex) {
        if (blockStateString == null || faceIndex < 0 || faceIndex >= DIRECTIONS.length) {
            return null;
        }
        String key = blockStateString + "#" + faceIndex;
        FaceTexture cached = faceCache.get(key);
        if (cached != null) {
            return cached == MISSING_SENTINEL ? null : cached;
        }
        FaceTexture resolved = resolveFaceTexture(blockStateString, DIRECTIONS[faceIndex]);
        faceCache.put(key, resolved != null ? resolved : MISSING_SENTINEL);
        return resolved;
    }

    public void clearCache() {
        faceCache.clear();
        spriteImageCache.clear();
    }

    private FaceTexture resolveFaceTexture(String blockStateString, Direction dir) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getResourceManager() == null || mc.getModelManager() == null) {
            return null;
        }

        // Fluids don't have standard block model quads; load still water/lava sprite directly
        String basePath = BlockStateUtil.pathOf(blockStateString);
        if ("water".equals(basePath)) {
            FaceTexture raw = loadSpriteImage(mc.getResourceManager(), Identifier.fromNamespaceAndPath("minecraft", "block/water_still"));
            return raw != null ? applyTint(raw, 0x3F76E4) : null;
        }
        if ("lava".equals(basePath)) {
            return loadSpriteImage(mc.getResourceManager(), Identifier.fromNamespaceAndPath("minecraft", "block/lava_still"));
        }

        if (mc.level == null) {
            return null;
        }
        BlockState state = stateResolver.resolve(mc.level, blockStateString);
        if (state == null || state.isAir()) {
            return null;
        }

        BlockStateModel model = mc.getModelManager().getBlockStateModelSet().get(state);
        if (model == null) {
            return null;
        }

        List<BlockStateModelPart> parts = new ArrayList<>();
        try {
            model.collectParts(RandomSource.create(42L), parts);
        } catch (Exception ignored) {
            return null;
        }

        List<BakedQuad> matchingQuads = new ArrayList<>();
        for (BlockStateModelPart part : parts) {
            List<BakedQuad> culled = part.getQuads(dir);
            if (culled != null && !culled.isEmpty()) {
                matchingQuads.addAll(culled);
            }
        }
        if (matchingQuads.isEmpty()) {
            for (BlockStateModelPart part : parts) {
                List<BakedQuad> unculled = part.getQuads(null);
                if (unculled != null) {
                    for (BakedQuad q : unculled) {
                        if (q.direction() == dir) {
                            matchingQuads.add(q);
                        }
                    }
                }
            }
        }
        // Fallback for non-full shapes (panes/bars/doors/lanterns) where quads may face another axis
        if (matchingQuads.isEmpty()) {
            for (BlockStateModelPart part : parts) {
                List<BakedQuad> unculled = part.getQuads(null);
                if (unculled != null && !unculled.isEmpty()) {
                    matchingQuads.add(unculled.get(0));
                    break;
                }
            }
        }

        if (!matchingQuads.isEmpty()) {
            FaceTexture composited = null;
            int maxLayers = Math.min(2, matchingQuads.size());
            for (int i = 0; i < maxLayers; i++) {
                BakedQuad quad = matchingQuads.get(i);
                BakedQuad.MaterialInfo mat = quad.materialInfo();
                if (mat == null || mat.sprite() == null) continue;
                FaceTexture layer = loadSpriteImage(mc.getResourceManager(), mat.sprite().contents().name());
                if (layer == null) continue;
                if (mat.isTinted()) {
                    int tint = resolveTintColor(mc, state, mat.tintIndex());
                    layer = applyTint(layer, tint);
                }
                composited = composited == null ? layer : composite(composited, layer);
            }
            if (composited != null) {
                return composited;
            }
        }

        // Last resort: particle texture of the block state
        var particleMat = model.particleMaterial();
        if (particleMat != null && particleMat.sprite() != null) {
            TextureAtlasSprite sprite = particleMat.sprite();
            return loadSpriteImage(mc.getResourceManager(), sprite.contents().name());
        }
        return null;
    }

    private int resolveTintColor(Minecraft mc, BlockState state, int tintIndex) {
        BlockColors colors = mc.getBlockColors();
        if (colors != null) {
            try {
                BlockTintSource source = colors.getTintSource(state, tintIndex);
                if (source != null) {
                    int c;
                    if (mc.level != null && mc.player != null) {
                        BlockPos pos = mc.player.blockPosition();
                        c = source.colorInWorld(state, mc.level, pos);
                    } else {
                        c = source.color(state);
                    }
                    if ((c & 0x00FFFFFF) != 0) {
                        return c & 0x00FFFFFF;
                    }
                }
            } catch (Exception ignored) {
                // Fall back to pleasant default tint below
            }
        }
        String path = BlockStateUtil.pathOf(state.getBlock().builtInRegistryHolder().key().identifier().toString());
        if (path.contains("water")) return 0x3F76E4;
        if (path.contains("spruce")) return 0x619961;
        if (path.contains("birch")) return 0x80A755;
        return 0x7CBD6B;
    }

    private FaceTexture loadSpriteImage(ResourceManager resourceManager, Identifier spriteId) {
        if (spriteId == null) return null;
        FaceTexture cached = spriteImageCache.get(spriteId);
        if (cached != null) {
            return cached == MISSING_SENTINEL ? null : cached;
        }

        Identifier pngId = Identifier.fromNamespaceAndPath(
                spriteId.getNamespace(),
                "textures/" + spriteId.getPath() + ".png"
        );
        Optional<Resource> res = resourceManager.getResource(pngId);
        if (res.isEmpty()) {
            spriteImageCache.put(spriteId, MISSING_SENTINEL);
            return null;
        }

        try (InputStream in = res.get().open()) {
            BufferedImage img = ImageIO.read(in);
            if (img == null || img.getWidth() <= 0 || img.getHeight() <= 0) {
                spriteImageCache.put(spriteId, MISSING_SENTINEL);
                return null;
            }
            int w = img.getWidth();
            // Animated textures are vertical filmstrips (e.g. 16x512); take the first square frame
            int h = img.getHeight() >= w * 2 ? w : img.getHeight();
            int[] pixels = new int[w * h];
            img.getRGB(0, 0, w, h, pixels, 0, w);
            FaceTexture tex = new FaceTexture(w, h, pixels);
            spriteImageCache.put(spriteId, tex);
            return tex;
        } catch (Exception ex) {
            spriteImageCache.put(spriteId, MISSING_SENTINEL);
            return null;
        }
    }

    private static FaceTexture applyTint(FaceTexture src, int tintRgb) {
        int tr = (tintRgb >> 16) & 0xFF;
        int tg = (tintRgb >> 8) & 0xFF;
        int tb = tintRgb & 0xFF;
        int[] out = new int[src.argb().length];
        for (int i = 0; i < out.length; i++) {
            int p = src.argb()[i];
            int a = (p >>> 24) & 0xFF;
            int r = (((p >> 16) & 0xFF) * tr) / 255;
            int g = (((p >> 8) & 0xFF) * tg) / 255;
            int b = ((p & 0xFF) * tb) / 255;
            out[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        return new FaceTexture(src.width(), src.height(), out);
    }

    private static FaceTexture composite(FaceTexture base, FaceTexture overlay) {
        if (base.width() != overlay.width() || base.height() != overlay.height()) {
            return base;
        }
        int[] out = new int[base.argb().length];
        for (int i = 0; i < out.length; i++) {
            int dst = base.argb()[i];
            int src = overlay.argb()[i];
            int sa = (src >>> 24) & 0xFF;
            if (sa == 0) {
                out[i] = dst;
            } else if (sa == 255) {
                out[i] = src;
            } else {
                int inv = 255 - sa;
                int da = (dst >>> 24) & 0xFF;
                int oa = Math.min(255, sa + (da * inv) / 255);
                int r = (((src >> 16) & 0xFF) * sa + ((dst >> 16) & 0xFF) * inv) / 255;
                int g = (((src >> 8) & 0xFF) * sa + ((dst >> 8) & 0xFF) * inv) / 255;
                int b = ((src & 0xFF) * sa + (dst & 0xFF) * inv) / 255;
                out[i] = (oa << 24) | (r << 16) | (g << 8) | b;
            }
        }
        return new FaceTexture(base.width(), base.height(), out);
    }
}
