package io.github.oftx.aedix.core.preview;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.geometry.BlockStateUtil;
import io.github.oftx.aedix.core.hologram.DiffKind;
import io.github.oftx.aedix.core.hologram.HologramSnapshot;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.palette.BlockPaletteCatalog;
import io.github.oftx.aedix.core.preview.PreviewCamera.RenderMode;
import io.github.oftx.aedix.core.scene.VoxelScene;
import io.github.oftx.aedix.core.terrain.BlockClassifier;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;
import io.github.oftx.aedix.world.WorldReader;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java offscreen 3D software rasterizer for Aedix VoxelScene previews.
 * Renders perspective-projected, Z-buffered, face-culled voxel structures with directional lighting,
 * corner ambient occlusion, sub-block geometry (stairs, slabs, walls, fences, panes, doors),
 * optional terrain context, clay/diff modes, and multi-angle contact sheets without touching OpenGL.
 */
public final class OffscreenPreviewRenderer {

    public record RenderOutput(
            int width,
            int height,
            int[] argbPixels,
            byte[] pngBytes,
            int renderedVoxels,
            int terrainVoxels
    ) {}

    private record VoxelCell(int rgb, String state, boolean terrain, boolean staged, boolean translucent) {}

    // 6 face normals and quad vertices (CCW from outside)
    private static final int[][] FACE_DIRS = {
            {0, 1, 0},   // +Y top
            {0, -1, 0},  // -Y bottom
            {0, 0, -1},  // -Z north
            {0, 0, 1},   // +Z south
            {1, 0, 0},   // +X east
            {-1, 0, 0}   // -X west
    };

    private static final float[] FACE_SHADE = {
            1.00f, // top
            0.52f, // bottom
            0.84f, // north
            0.88f, // south
            0.76f, // east
            0.70f  // west
    };

    private static volatile BlockTextureProvider textureProvider;

    public static void setTextureProvider(BlockTextureProvider provider) {
        textureProvider = provider;
    }

    public static BlockTextureProvider textureProvider() {
        return textureProvider;
    }

    private OffscreenPreviewRenderer() {
    }

    public static RenderOutput render(
            VoxelScene scene,
            RegionBox region,
            TerrainSnapshot terrain,
            WorldReader worldReader,
            PreviewCamera camera,
            boolean encodePng
    ) {
        BlockCoord origin = region != null ? region.min()
                : (terrain != null ? terrain.region().min() : new BlockCoord(0, 0, 0));
        return render(scene, region, origin, terrain, worldReader, camera, encodePng);
    }

    public static RenderOutput render(
            VoxelScene scene,
            RegionBox region,
            BlockCoord worldOrigin,
            TerrainSnapshot terrain,
            WorldReader worldReader,
            PreviewCamera camera,
            boolean encodePng
    ) {
        BlockCoord origin = worldOrigin != null ? worldOrigin
                : (region != null ? region.min() : new BlockCoord(0, 0, 0));
        int w = camera.width();
        int h = camera.height();
        int[] pixels = new int[w * h];
        float[] zbuf = new float[w * h];
        Arrays.fill(zbuf, Float.POSITIVE_INFINITY);

        drawBackdrop(pixels, w, h, camera.mode());

        Map<BlockCoord, VoxelScene.DisplayVoxel> display = scene.collectDisplayVoxels(camera.includePendingPreviews());
        Map<BlockCoord, VoxelCell> cells = new HashMap<>();

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        int buildingCount = 0;

        for (Map.Entry<BlockCoord, VoxelScene.DisplayVoxel> e : display.entrySet()) {
            BlockCoord c = e.getKey();
            if (camera.sliceMaxLocalY() != null && c.y() > camera.sliceMaxLocalY()) {
                continue;
            }
            String state = e.getValue().blockState();
            boolean isAir = BlockStateUtil.isAir(state);

            if (isAir) {
                // Only render explicit air carving blocks in DIFF mode when real world has a solid block
                if (camera.mode() == RenderMode.DIFF && worldReader != null && worldReader.isWorldLoaded()) {
                    BlockCoord world = toWorld(origin, c);
                    String worldState = worldReader.getBlockStateString(world);
                    if (!BlockStateUtil.isAir(worldState)) {
                        cells.put(c, new VoxelCell(0xD93838, state, false, e.getValue().stagedPreview(), true));
                        minX = Math.min(minX, c.x()); maxX = Math.max(maxX, c.x());
                        minY = Math.min(minY, c.y()); maxY = Math.max(maxY, c.y());
                        minZ = Math.min(minZ, c.z()); maxZ = Math.max(maxZ, c.z());
                        buildingCount++;
                    }
                }
                continue;
            }

            int color = resolveColor(c, state, e.getValue().stagedPreview(), origin, worldReader, camera.mode());
            boolean translucent = BlockStateUtil.isGlass(state) || BlockStateUtil.isPaneOrBars(state)
                    || BlockStateUtil.pathOf(state).endsWith("_leaves");
            cells.put(c, new VoxelCell(color, state, false, e.getValue().stagedPreview(), translucent));
            minX = Math.min(minX, c.x()); maxX = Math.max(maxX, c.x());
            minY = Math.min(minY, c.y()); maxY = Math.max(maxY, c.y());
            minZ = Math.min(minZ, c.z()); maxZ = Math.max(maxZ, c.z());
            buildingCount++;
        }

        // Add subtle terrain surface shell around the building (works with or without manual selection)
        int terrainCount = 0;
        if (camera.includeTerrain() && terrain != null) {
            RegionBox tReg = terrain.region();
            int tMinLx = tReg.min().x() - origin.x();
            int tMaxLx = tReg.max().x() - origin.x();
            int tMinLz = tReg.min().z() - origin.z();
            int tMaxLz = tReg.max().z() - origin.z();

            int pad = 4;
            int lx0 = buildingCount > 0 ? Math.max(tMinLx, minX - pad) : tMinLx;
            int lx1 = buildingCount > 0 ? Math.min(tMaxLx, maxX + pad) : tMaxLx;
            int lz0 = buildingCount > 0 ? Math.max(tMinLz, minZ - pad) : tMinLz;
            int lz1 = buildingCount > 0 ? Math.min(tMaxLz, maxZ + pad) : tMaxLz;

            for (int lx = lx0; lx <= lx1; lx++) {
                int tx = lx - tMinLx;
                for (int lz = lz0; lz <= lz1; lz++) {
                    int tz = lz - tMinLz;
                    int wg = terrain.groundY(tx, tz);
                    if (wg == TerrainSnapshot.NO_GROUND) continue;
                    int ly = wg - origin.y();
                    if (region != null && (ly < 0 || ly >= region.sizeY())) continue;
                    if (camera.sliceMaxLocalY() != null && ly > camera.sliceMaxLocalY()) continue;

                    BlockCoord pos = new BlockCoord(lx, ly, lz);
                    if (cells.containsKey(pos)) continue;

                    boolean water = terrain.isWater(tx, tz);
                    String terrainState = water ? "minecraft:water" : "minecraft:grass_block";
                    if (worldReader != null && worldReader.isWorldLoaded()) {
                        String realState = worldReader.getBlockStateString(toWorld(origin, pos));
                        if (realState != null && !BlockStateUtil.isAir(realState)) {
                            terrainState = realState;
                        }
                    }

                    int tColor;
                    if (camera.mode() == RenderMode.CLAY) {
                        tColor = water ? 0x6D8AA6 : 0x8F8A82;
                    } else if (camera.mode() == RenderMode.DIFF) {
                        tColor = water ? 0x2F4B66 : 0x4E4E52;
                    } else if (camera.mode() == RenderMode.SLOPE) {
                        tColor = slopeHeatmapColor(terrain, tx, tz, water);
                    } else {
                        tColor = water ? 0x3D7EB8 : desaturate(terrainColorForSurface(terrain), 0.30f);
                    }
                    cells.put(pos, new VoxelCell(tColor, terrainState, true, false, water));
                    terrainCount++;
                    if (buildingCount == 0) {
                        minX = Math.min(minX, lx); maxX = Math.max(maxX, lx);
                        minY = Math.min(minY, ly); maxY = Math.max(maxY, ly);
                        minZ = Math.min(minZ, lz); maxZ = Math.max(maxZ, lz);
                    }
                }
            }
        }

        if (!cells.isEmpty()) {
            double cx = camera.focusLocal() != null ? camera.focusLocal().x() + 0.5 : (minX + maxX + 1) * 0.5;
            double cy = camera.focusLocal() != null ? camera.focusLocal().y() + 0.5 : (minY + maxY + 1) * 0.5;
            double cz = camera.focusLocal() != null ? camera.focusLocal().z() + 0.5 : (minZ + maxZ + 1) * 0.5;

            double spanX = Math.max(2.0, maxX - minX + 1.0);
            double spanY = Math.max(2.0, maxY - minY + 1.0);
            double spanZ = Math.max(2.0, maxZ - minZ + 1.0);
            double radius = Math.sqrt(spanX * spanX + spanY * spanY + spanZ * spanZ) * 0.55;
            if (camera.focusLocal() != null) {
                radius = Math.max(3.5, radius * 0.45);
            }

            double yawRad = Math.toRadians(camera.yawDeg());
            double pitchRad = Math.toRadians(camera.pitchDeg());
            double dist = (radius * 2.55) / camera.zoom();

            // Camera position orbiting (cx, cy, cz)
            double cosP = Math.cos(pitchRad);
            double sinP = Math.sin(pitchRad);
            double sinY = Math.sin(yawRad);
            double cosY = Math.cos(yawRad);

            double camX = cx + dist * cosP * sinY;
            double camY = cy + dist * sinP;
            double camZ = cz + dist * cosP * cosY;

            // Camera basis vectors (right, up, forward)
            double fwdX = cx - camX, fwdY = cy - camY, fwdZ = cz - camZ;
            double fwdLen = Math.sqrt(fwdX * fwdX + fwdY * fwdY + fwdZ * fwdZ);
            fwdX /= fwdLen; fwdY /= fwdLen; fwdZ /= fwdLen;

            double rightX = -fwdZ, rightY = 0.0, rightZ = fwdX;
            double rightLen = Math.sqrt(rightX * rightX + rightZ * rightZ);
            if (rightLen < 1e-6) {
                rightX = 1.0; rightZ = 0.0;
            } else {
                rightX /= rightLen; rightZ /= rightLen;
            }
            double upX = rightY * fwdZ - rightZ * fwdY;
            double upY = rightZ * fwdX - rightX * fwdZ;
            double upZ = rightX * fwdY - rightY * fwdX;

            // Apply screen pan offset
            double panScale = radius * 0.015 / camera.zoom();
            camX -= (rightX * camera.panX() - upX * camera.panY()) * panScale;
            camY -= (rightY * camera.panX() - upY * camera.panY()) * panScale;
            camZ -= (rightZ * camera.panX() - upZ * camera.panY()) * panScale;

            double focal = Math.min(w, h) * 1.12;
            CameraBasis basis = new CameraBasis(camX, camY, camZ, rightX, rightY, rightZ, upX, upY, upZ, fwdX, fwdY, fwdZ, focal, w * 0.5, h * 0.5);

            // Two-pass rasterization: opaque voxels first, then translucent/cutout voxels
            BlockTextureProvider activeTexProvider = camera.mode() == RenderMode.TEXTURED ? textureProvider : null;
            for (int pass = 0; pass < 2; pass++) {
                boolean wantTranslucent = (pass == 1);
                for (Map.Entry<BlockCoord, VoxelCell> entry : cells.entrySet()) {
                    VoxelCell cell = entry.getValue();
                    if (cell.translucent() != wantTranslucent) {
                        continue;
                    }
                    BlockCoord pos = entry.getKey();
                    List<double[]> boxes = subBoxesForState(cell.state());
                    boolean isFull = boxes.size() == 1 && isUnitBox(boxes.get(0));

                    for (double[] b : boxes) {
                        rasterizeBox(pos, b, cell, isFull, cells, basis, activeTexProvider, pixels, zbuf, w, h);
                    }
                }
            }
        }

        // Subtle label badge in top-left corner
        String badge = camera.viewLabel().toUpperCase() + " | " + camera.mode().name()
                + (camera.sliceMaxLocalY() != null ? " | Y<=" + camera.sliceMaxLocalY() : "");
        drawTextBadge(pixels, w, h, 8, 8, badge);

        byte[] png = encodePng ? encodePng(pixels, w, h) : new byte[0];
        return new RenderOutput(w, h, pixels, png, buildingCount, terrainCount);
    }

    /**
     * Renders a labeled multi-angle contact sheet (2x2 or 1xN grid) in a single PNG image.
     */
    public static RenderOutput renderContactSheet(
            VoxelScene scene,
            RegionBox region,
            TerrainSnapshot terrain,
            WorldReader worldReader,
            List<String> viewNames,
            RenderMode mode,
            boolean includeTerrain,
            boolean includePendingPreviews,
            Integer sliceMaxLocalY,
            int totalWidth,
            int totalHeight
    ) {
        BlockCoord origin = region != null ? region.min()
                : (terrain != null ? terrain.region().min() : new BlockCoord(0, 0, 0));
        return renderContactSheet(scene, region, origin, terrain, worldReader, viewNames,
                mode, includeTerrain, includePendingPreviews, sliceMaxLocalY, totalWidth, totalHeight);
    }

    public static RenderOutput renderContactSheet(
            VoxelScene scene,
            RegionBox region,
            BlockCoord worldOrigin,
            TerrainSnapshot terrain,
            WorldReader worldReader,
            List<String> viewNames,
            RenderMode mode,
            boolean includeTerrain,
            boolean includePendingPreviews,
            Integer sliceMaxLocalY,
            int totalWidth,
            int totalHeight
    ) {
        if (viewNames == null || viewNames.isEmpty()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "views must contain at least one preset name");
        }
        int count = Math.min(4, viewNames.size());
        int cols = count <= 2 ? count : 2;
        int rows = (count + cols - 1) / cols;

        int w = Math.max(320, Math.min(PreviewCamera.MAX_WIDTH, totalWidth));
        int h = Math.max(240, Math.min(PreviewCamera.MAX_HEIGHT, totalHeight));
        int cellW = w / cols;
        int cellH = h / rows;

        int[] composite = new int[w * h];
        Arrays.fill(composite, 0xFF1A1D24);

        int renderedVoxels = 0;
        int terrainVoxels = 0;

        for (int i = 0; i < count; i++) {
            PreviewCamera cam = PreviewCamera.fromPreset(
                    viewNames.get(i), null, null, null, null,
                    mode, includeTerrain, includePendingPreviews, sliceMaxLocalY,
                    cellW, cellH
            );
            RenderOutput sub = render(scene, region, worldOrigin, terrain, worldReader, cam, false);
            renderedVoxels = Math.max(renderedVoxels, sub.renderedVoxels());
            terrainVoxels = Math.max(terrainVoxels, sub.terrainVoxels());

            int ox = (i % cols) * cellW;
            int oy = (i / cols) * cellH;
            for (int y = 0; y < cellH; y++) {
                System.arraycopy(sub.argbPixels(), y * cellW, composite, (oy + y) * w + ox, cellW);
            }
            // Crisp 1px divider border around tile
            for (int x = ox; x < ox + cellW; x++) {
                composite[oy * w + x] = 0xFF3A4252;
                composite[(oy + cellH - 1) * w + x] = 0xFF3A4252;
            }
            for (int y = oy; y < oy + cellH; y++) {
                composite[y * w + ox] = 0xFF3A4252;
                composite[y * w + (ox + cellW - 1)] = 0xFF3A4252;
            }
        }

        byte[] png = encodePng(composite, w, h);
        return new RenderOutput(w, h, composite, png, renderedVoxels, terrainVoxels);
    }

    // ==================== Rasterizer ====================

    private record CameraBasis(
            double camX, double camY, double camZ,
            double rX, double rY, double rZ,
            double uX, double uY, double uZ,
            double fX, double fY, double fZ,
            double focal, double halfW, double halfH
    ) {}

    private static void rasterizeBox(
            BlockCoord pos,
            double[] b,
            VoxelCell cell,
            boolean isFull,
            Map<BlockCoord, VoxelCell> cells,
            CameraBasis cam,
            BlockTextureProvider texProvider,
            int[] pixels,
            float[] zbuf,
            int w,
            int h
    ) {
        double x0 = pos.x() + b[0], y0 = pos.y() + b[1], z0 = pos.z() + b[2];
        double x1 = pos.x() + b[3], y1 = pos.y() + b[4], z1 = pos.z() + b[5];

        double[][] faceQuads = {
                {x0, y1, z0,  x0, y1, z1,  x1, y1, z1,  x1, y1, z0}, // +Y top
                {x0, y0, z1,  x0, y0, z0,  x1, y0, z0,  x1, y0, z1}, // -Y bottom
                {x1, y0, z0,  x0, y0, z0,  x0, y1, z0,  x1, y1, z0}, // -Z north
                {x0, y0, z1,  x1, y0, z1,  x1, y1, z1,  x0, y1, z1}, // +Z south
                {x1, y0, z1,  x1, y0, z0,  x1, y1, z0,  x1, y1, z1}, // +X east
                {x0, y0, z0,  x0, y0, z1,  x0, y1, z1,  x0, y1, z0}  // -X west
        };

        // Per-face UVs (u left->right, v top->bottom) matching Minecraft's right-side-up textures
        double uMinX = b[0], uMaxX = b[3];
        double uMinZ = b[2], uMaxZ = b[5];
        double vTop = 1.0 - b[4], vBot = 1.0 - b[1];
        double[][] faceUvs = {
                {uMinX, uMinZ,  uMinX, uMaxZ,  uMaxX, uMaxZ,  uMaxX, uMinZ}, // +Y top
                {uMinX, 1.0 - uMaxZ,  uMinX, 1.0 - uMinZ,  uMaxX, 1.0 - uMinZ,  uMaxX, 1.0 - uMaxZ}, // -Y bottom
                {1.0 - uMaxX, vBot,  1.0 - uMinX, vBot,  1.0 - uMinX, vTop,  1.0 - uMaxX, vTop}, // -Z north
                {uMinX, vBot,  uMaxX, vBot,  uMaxX, vTop,  uMinX, vTop}, // +Z south
                {1.0 - uMaxZ, vBot,  1.0 - uMinZ, vBot,  1.0 - uMinZ, vTop,  1.0 - uMaxZ, vTop}, // +X east
                {uMinZ, vBot,  uMaxZ, vBot,  uMaxZ, vTop,  uMinZ, vTop}  // -X west
        };

        boolean isWater = "water".equals(BlockStateUtil.pathOf(cell.state()));

        for (int f = 0; f < 6; f++) {
            int[] d = FACE_DIRS[f];
            // Neighbor culling for opaque full cubes
            if (isFull && !cell.translucent()) {
                VoxelCell nb = cells.get(new BlockCoord(pos.x() + d[0], pos.y() + d[1], pos.z() + d[2]));
                if (nb != null && !nb.translucent() && isUnitBoxState(nb.state())) {
                    continue;
                }
            }

            // Back-face culling against camera view ray
            double fcx = (x0 + x1) * 0.5 + d[0] * (x1 - x0) * 0.5;
            double fcy = (y0 + y1) * 0.5 + d[1] * (y1 - y0) * 0.5;
            double fcz = (z0 + z1) * 0.5 + d[2] * (z1 - z0) * 0.5;
            double vx = cam.camX - fcx, vy = cam.camY - fcy, vz = cam.camZ - fcz;
            if (vx * d[0] + vy * d[1] + vz * d[2] <= 0.0) {
                continue;
            }

            double[] q = faceQuads[f];
            double[] uv = faceUvs[f];
            double[] sx = new double[4];
            double[] sy = new double[4];
            double[] sz = new double[4];
            boolean clipped = false;
            for (int i = 0; i < 4; i++) {
                double dx = q[i * 3] - cam.camX;
                double dy = q[i * 3 + 1] - cam.camY;
                double dz = q[i * 3 + 2] - cam.camZ;
                double cz = dx * cam.fX + dy * cam.fY + dz * cam.fZ;
                if (cz <= 0.25) {
                    clipped = true;
                    break;
                }
                double cx = dx * cam.rX + dy * cam.rY + dz * cam.rZ;
                double cy = dx * cam.uX + dy * cam.uY + dz * cam.uZ;
                sx[i] = cam.halfW + (cx / cz) * cam.focal;
                sy[i] = cam.halfH - (cy / cz) * cam.focal;
                sz[i] = cz;
            }
            if (clipped) continue;

            // Simple ambient occlusion based on nearby solid neighbors
            float ao = computeFaceAo(pos, f, cells);
            float shade = FACE_SHADE[f] * ao;
            BlockTextureProvider.FaceTexture tex = texProvider != null ? texProvider.getFaceTexture(cell.state(), f) : null;

            int solidArgb = shadeColor(cell.rgb(), shade, cell.translucent() ? 165 : 255);
            int edgeArgb = shadeColor(cell.rgb(), shade * 0.84f, cell.translucent() ? 200 : 255);

            rasterizeTriangle(
                    sx[0], sy[0], sz[0], uv[0], uv[1],
                    sx[1], sy[1], sz[1], uv[2], uv[3],
                    sx[2], sy[2], sz[2], uv[4], uv[5],
                    tex, shade, cell.terrain(), isWater, solidArgb, edgeArgb, cell.translucent(), pixels, zbuf, w, h
            );
            rasterizeTriangle(
                    sx[0], sy[0], sz[0], uv[0], uv[1],
                    sx[2], sy[2], sz[2], uv[4], uv[5],
                    sx[3], sy[3], sz[3], uv[6], uv[7],
                    tex, shade, cell.terrain(), isWater, solidArgb, edgeArgb, cell.translucent(), pixels, zbuf, w, h
            );
        }
    }

    private static void rasterizeTriangle(
            double x0, double y0, double z0, double u0, double v0,
            double x1, double y1, double z1, double u1, double v1,
            double x2, double y2, double z2, double u2, double v2,
            BlockTextureProvider.FaceTexture tex,
            float shade,
            boolean terrainDesaturate,
            boolean isWater,
            int solidArgb, int edgeArgb, boolean translucent,
            int[] pixels, float[] zbuf, int w, int h
    ) {
        int minX = Math.max(0, (int) Math.floor(Math.min(x0, Math.min(x1, x2))));
        int maxX = Math.min(w - 1, (int) Math.ceil(Math.max(x0, Math.max(x1, x2))));
        int minY = Math.max(0, (int) Math.floor(Math.min(y0, Math.min(y1, y2))));
        int maxY = Math.min(h - 1, (int) Math.ceil(Math.max(y0, Math.max(y1, y2))));
        if (minX > maxX || minY > maxY) return;

        double area = edge(x0, y0, x1, y1, x2, y2);
        if (Math.abs(area) < 1e-4) return;
        double invArea = 1.0 / area;

        double invZ0 = 1.0 / z0, invZ1 = 1.0 / z1, invZ2 = 1.0 / z2;
        double u0z = u0 * invZ0, u1z = u1 * invZ1, u2z = u2 * invZ2;
        double v0z = v0 * invZ0, v1z = v1 * invZ1, v2z = v2 * invZ2;

        for (int py = minY; py <= maxY; py++) {
            double y = py + 0.5;
            int row = py * w;
            for (int px = minX; px <= maxX; px++) {
                double x = px + 0.5;
                double w0 = edge(x1, y1, x2, y2, x, y) * invArea;
                double w1 = edge(x2, y2, x0, y0, x, y) * invArea;
                double w2 = edge(x0, y0, x1, y1, x, y) * invArea;
                if (w0 < 0 || w1 < 0 || w2 < 0) continue;

                double invZ = w0 * invZ0 + w1 * invZ1 + w2 * invZ2;
                float depth = (float) (1.0 / invZ);
                int idx = row + px;
                if (depth < zbuf[idx]) {
                    double u = (w0 * u0z + w1 * u1z + w2 * u2z) * depth;
                    double v = (w0 * v0z + w1 * v1z + w2 * v2z) * depth;

                    if (tex != null) {
                        int texel = tex.sample(u, v);
                        int alpha = (texel >>> 24) & 0xFF;
                        if (alpha < 24) {
                            continue;
                        }
                        int rgb = texel & 0x00FFFFFF;
                        if (terrainDesaturate) {
                            rgb = desaturate(rgb, 0.22f);
                        }
                        int outAlpha = isWater ? Math.min(alpha, 185) : alpha;
                        int src = shadeColor(rgb, shade, outAlpha);
                        if (outAlpha >= 250) {
                            zbuf[idx] = depth;
                            pixels[idx] = src;
                        } else {
                            pixels[idx] = alphaBlend(pixels[idx], src);
                        }
                    } else {
                        boolean nearQuadEdge = (u < 0.032 || u > 0.968 || v < 0.032 || v > 0.968);
                        int src = nearQuadEdge ? edgeArgb : solidArgb;
                        if (!translucent) {
                            zbuf[idx] = depth;
                            pixels[idx] = src;
                        } else {
                            pixels[idx] = alphaBlend(pixels[idx], src);
                        }
                    }
                }
            }
        }
    }

    private static double edge(double ax, double ay, double bx, double by, double px, double py) {
        return (px - ax) * (by - ay) - (py - ay) * (bx - ax);
    }

    private static float computeFaceAo(BlockCoord pos, int faceIdx, Map<BlockCoord, VoxelCell> cells) {
        if (faceIdx != 0) {
            return 1.0f;
        }
        // Darken top faces slightly when surrounded by higher walls for crisp architectural depth
        int occluders = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                VoxelCell nb = cells.get(new BlockCoord(pos.x() + dx, pos.y() + 1, pos.z() + dz));
                if (nb != null && !nb.translucent()) {
                    occluders++;
                }
            }
        }
        return Math.max(0.76f, 1.0f - occluders * 0.032f);
    }

    // ==================== Sub-Block Geometry & Colors ====================

    private static List<double[]> subBoxesForState(String state) {
        if (BlockStateUtil.isSlab(state)) {
            String type = BlockStateUtil.parse(state).prop("type", "bottom");
            if ("top".equals(type)) return List.of(new double[]{0, 0.5, 0, 1, 1, 1});
            if ("double".equals(type)) return List.of(new double[]{0, 0, 0, 1, 1, 1});
            return List.of(new double[]{0, 0, 0, 1, 0.5, 1});
        }
        if (BlockStateUtil.isStairs(state)) {
            var p = BlockStateUtil.parse(state);
            String facing = p.prop("facing", "north");
            boolean top = "top".equals(p.prop("half", "bottom"));
            double[] base = top ? new double[]{0, 0.5, 0, 1, 1, 1} : new double[]{0, 0, 0, 1, 0.5, 1};
            double y0 = top ? 0.0 : 0.5;
            double y1 = top ? 0.5 : 1.0;
            double[] step = switch (facing) {
                case "north" -> new double[]{0, y0, 0, 1, y1, 0.5};
                case "south" -> new double[]{0, y0, 0.5, 1, y1, 1};
                case "east" -> new double[]{0.5, y0, 0, 1, y1, 1};
                default -> new double[]{0, y0, 0, 0.5, y1, 1};
            };
            return List.of(base, step);
        }
        if (BlockStateUtil.isWall(state)) {
            return List.of(new double[]{0.25, 0, 0.25, 0.75, 1.0, 0.75});
        }
        if (BlockStateUtil.isFence(state)) {
            return List.of(new double[]{0.35, 0, 0.35, 0.65, 1.0, 0.65});
        }
        if (BlockStateUtil.isPaneOrBars(state)) {
            return List.of(new double[]{0.42, 0, 0.42, 0.58, 1.0, 0.58});
        }
        if (BlockStateUtil.isDoor(state)) {
            String facing = BlockStateUtil.parse(state).prop("facing", "north");
            return List.of(switch (facing) {
                case "south" -> new double[]{0, 0, 0, 1, 1, 0.19};
                case "north" -> new double[]{0, 0, 0.81, 1, 1, 1};
                case "east" -> new double[]{0, 0, 0, 0.19, 1, 1};
                default -> new double[]{0.81, 0, 0, 1, 1, 1};
            });
        }
        String path = BlockStateUtil.pathOf(state);
        if (path.equals("lantern") || path.equals("soul_lantern")) {
            return List.of(new double[]{0.31, 0.15, 0.31, 0.69, 0.72, 0.69});
        }
        return List.of(new double[]{0, 0, 0, 1, 1, 1});
    }

    private static boolean isUnitBox(double[] b) {
        return b[0] == 0 && b[1] == 0 && b[2] == 0 && b[3] == 1 && b[4] == 1 && b[5] == 1;
    }

    private static boolean isUnitBoxState(String state) {
        return !BlockStateUtil.isSlab(state)
                && !BlockStateUtil.isStairs(state)
                && !BlockStateUtil.isWall(state)
                && !BlockStateUtil.isFence(state)
                && !BlockStateUtil.isPaneOrBars(state)
                && !BlockStateUtil.isDoor(state);
    }

    private static int resolveColor(
            BlockCoord local,
            String state,
            boolean staged,
            BlockCoord origin,
            WorldReader reader,
            RenderMode mode
    ) {
        if (mode == RenderMode.CLAY) {
            return staged ? 0x99E0D8 : 0xD8D4CC;
        }
        if (mode == RenderMode.SLOPE) {
            return staged ? 0x62F0E8 : 0xE6F7FF;
        }
        if (mode == RenderMode.DIFF) {
            if (origin != null && reader != null && reader.isWorldLoaded()) {
                String worldState = reader.getBlockStateString(toWorld(origin, local));
                DiffKind kind = HologramSnapshot.classifyDiff(state, worldState);
                return switch (kind) {
                    case MISSING -> 0x35C9A8;
                    case WRONG_BLOCK -> 0xF08B33;
                    case WRONG_STATE -> 0xE8C840;
                    case EXTRA -> 0xD93838;
                    case MATCH -> 0x7A828C;
                };
            }
            return staged ? 0x38D9C0 : 0x35C9A8;
        }
        // TEXTURED mode: lookup catalog hex or family full block hex
        String baseId = BlockStateUtil.baseId(state);
        var entry = BlockPaletteCatalog.findBlock(baseId);
        if (entry.isPresent()) {
            return parseHex(entry.get().hexColor());
        }
        var fam = BlockPaletteCatalog.findFamilyForBlockOrName(baseId);
        if (fam.isPresent()) {
            String full = fam.get().variants().get("full");
            var fullEntry = BlockPaletteCatalog.findBlock(full);
            if (fullEntry.isPresent()) {
                return parseHex(fullEntry.get().hexColor());
            }
        }
        // Deterministic pleasant fallback color for unknown modded blocks
        String path = BlockStateUtil.pathOf(baseId);
        if (path.contains("glass")) return 0xB8DCE8;
        if (path.contains("sand")) return 0xD8C99A;
        if (path.contains("stone") || path.contains("brick")) return 0x8A8A8D;
        if (path.contains("wood") || path.contains("oak") || path.contains("log") || path.contains("plank")) return 0x9E7B4E;
        int h = baseId.hashCode();
        int r = 90 + ((h & 0xFF) % 120);
        int g = 90 + (((h >> 8) & 0xFF) % 120);
        int b = 90 + (((h >> 16) & 0xFF) % 120);
        return (r << 16) | (g << 8) | b;
    }

    private static int slopeHeatmapColor(TerrainSnapshot terrain, int tx, int tz, boolean water) {
        if (water) {
            return 0x3D7EB8;
        }
        String surface = terrain.surfaceBlock(tx, tz);
        if (surface != null && BlockClassifier.isManMade(surface)) {
            return 0x8E6BBF;
        }
        int centerY = terrain.groundY(tx, tz);
        int maxDelta = 0;
        int sizeX = terrain.region().sizeX();
        int sizeZ = terrain.region().sizeZ();
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] d : dirs) {
            int nx = tx + d[0];
            int nz = tz + d[1];
            if (nx >= 0 && nx < sizeX && nz >= 0 && nz < sizeZ) {
                int ny = terrain.groundY(nx, nz);
                if (ny != TerrainSnapshot.NO_GROUND) {
                    maxDelta = Math.max(maxDelta, Math.abs(centerY - ny));
                }
            }
        }
        if (maxDelta == 0) return 0x5E8C61; // flat
        if (maxDelta == 1) return 0xC7C246; // gentle slope
        if (maxDelta == 2) return 0xF08B33; // steep slope
        return 0xD93838;                    // cliff (>=3)
    }

    private static int terrainColorForSurface(TerrainSnapshot terrain) {
        if (terrain.surfaceBlockCounts().isEmpty()) {
            return 0x6F8C58;
        }
        String topBlock = terrain.surfaceBlockCounts().keySet().iterator().next();
        if (topBlock.contains("red_sand") || topBlock.contains("terracotta")) return 0xB86B43;
        if (topBlock.contains("sand")) return 0xC8BC8E;
        if (topBlock.contains("snow")) return 0xDFE8EC;
        if (topBlock.contains("stone") || topBlock.contains("deepslate")) return 0x7A7C80;
        return 0x6B8E4E;
    }

    private static int parseHex(String hex) {
        return Integer.parseInt(hex.startsWith("#") ? hex.substring(1) : hex, 16);
    }

    private static int desaturate(int rgb, float amount) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        int gray = (int) (r * 0.299 + g * 0.587 + b * 0.114);
        int nr = (int) (r + (gray - r) * amount);
        int ng = (int) (g + (gray - g) * amount);
        int nb = (int) (b + (gray - b) * amount);
        return (nr << 16) | (ng << 8) | nb;
    }

    private static int shadeColor(int rgb, float factor, int alpha) {
        int r = Math.min(255, Math.max(0, (int) (((rgb >> 16) & 0xFF) * factor)));
        int g = Math.min(255, Math.max(0, (int) (((rgb >> 8) & 0xFF) * factor)));
        int b = Math.min(255, Math.max(0, (int) ((rgb & 0xFF) * factor)));
        return ((alpha & 0xFF) << 24) | (r << 16) | (g << 8) | b;
    }

    private static int alphaBlend(int dst, int src) {
        int a = (src >>> 24) & 0xFF;
        int inv = 255 - a;
        int r = (((src >> 16) & 0xFF) * a + ((dst >> 16) & 0xFF) * inv) / 255;
        int g = (((src >> 8) & 0xFF) * a + ((dst >> 8) & 0xFF) * inv) / 255;
        int b = ((src & 0xFF) * a + (dst & 0xFF) * inv) / 255;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static void drawBackdrop(int[] pixels, int w, int h, RenderMode mode) {
        int topRgb = switch (mode) {
            case CLAY -> 0x262A32;
            case DIFF -> 0x181B22;
            case SLOPE -> 0x1A1F28;
            case TEXTURED -> 0x233349;
        };
        int botRgb = switch (mode) {
            case CLAY -> 0x3D434E;
            case DIFF -> 0x252A35;
            case SLOPE -> 0x28303D;
            case TEXTURED -> 0x4E6882;
        };
        int tr = (topRgb >> 16) & 0xFF, tg = (topRgb >> 8) & 0xFF, tb = topRgb & 0xFF;
        int br = (botRgb >> 16) & 0xFF, bg = (botRgb >> 8) & 0xFF, bb = botRgb & 0xFF;
        for (int y = 0; y < h; y++) {
            float t = (float) y / Math.max(1, h - 1);
            int r = (int) (tr + (br - tr) * t);
            int g = (int) (tg + (bg - tg) * t);
            int b = (int) (tb + (bb - tb) * t);
            int col = 0xFF000000 | (r << 16) | (g << 8) | b;
            Arrays.fill(pixels, y * w, (y + 1) * w, col);
        }
    }

    private static void drawTextBadge(int[] pixels, int w, int h, int x, int y, String text) {
        int bw = Math.min(w - x - 4, text.length() * 6 + 8);
        int bh = 13;
        if (bw <= 8 || y + bh >= h) return;
        for (int py = y; py < y + bh; py++) {
            for (int px = x; px < x + bw; px++) {
                pixels[py * w + px] = alphaBlend(pixels[py * w + px], 0xAA10141C);
            }
        }
        int cx = x + 4;
        for (int i = 0; i < text.length() && cx + 5 < x + bw; i++) {
            drawGlyph5x7(pixels, w, h, cx, y + 3, text.charAt(i), 0xFFF2F5FA);
            cx += 6;
        }
    }

    private static void drawGlyph5x7(int[] pixels, int w, int h, int x, int y, char ch, int col) {
        byte[] rows = glyphRows(Character.toUpperCase(ch));
        for (int ry = 0; ry < 7; ry++) {
            int bits = rows[ry] & 0xFF;
            for (int rx = 0; rx < 5; rx++) {
                if ((bits & (1 << (4 - rx))) != 0) {
                    int px = x + rx;
                    int py = y + ry;
                    if (px >= 0 && px < w && py >= 0 && py < h) {
                        pixels[py * w + px] = col;
                    }
                }
            }
        }
    }

    private static byte[] glyphRows(char c) {
        return switch (c) {
            case 'A' -> new byte[]{0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11};
            case 'B' -> new byte[]{0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E};
            case 'C' -> new byte[]{0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E};
            case 'D' -> new byte[]{0x1C, 0x12, 0x11, 0x11, 0x11, 0x12, 0x1C};
            case 'E' -> new byte[]{0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F};
            case 'F' -> new byte[]{0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10};
            case 'G' -> new byte[]{0x0E, 0x11, 0x10, 0x17, 0x11, 0x11, 0x0F};
            case 'H' -> new byte[]{0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11};
            case 'I' -> new byte[]{0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E};
            case 'K' -> new byte[]{0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11};
            case 'L' -> new byte[]{0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F};
            case 'M' -> new byte[]{0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11};
            case 'N' -> new byte[]{0x11, 0x19, 0x15, 0x13, 0x11, 0x11, 0x11};
            case 'O' -> new byte[]{0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E};
            case 'P' -> new byte[]{0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10};
            case 'R' -> new byte[]{0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11};
            case 'S' -> new byte[]{0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E};
            case 'T' -> new byte[]{0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04};
            case 'U' -> new byte[]{0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E};
            case 'V' -> new byte[]{0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04};
            case 'W' -> new byte[]{0x11, 0x11, 0x11, 0x15, 0x15, 0x1B, 0x11};
            case 'X' -> new byte[]{0x11, 0x11, 0x0A, 0x04, 0x0A, 0x11, 0x11};
            case 'Y' -> new byte[]{0x11, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x04};
            case '0' -> new byte[]{0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E};
            case '1' -> new byte[]{0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E};
            case '2' -> new byte[]{0x0E, 0x11, 0x01, 0x06, 0x08, 0x10, 0x1F};
            case '3' -> new byte[]{0x1E, 0x01, 0x01, 0x0E, 0x01, 0x01, 0x1E};
            case '4' -> new byte[]{0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02};
            case '5' -> new byte[]{0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E};
            case '6' -> new byte[]{0x0E, 0x10, 0x1E, 0x11, 0x11, 0x11, 0x0E};
            case '7' -> new byte[]{0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08};
            case '8' -> new byte[]{0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E};
            case '9' -> new byte[]{0x0E, 0x11, 0x11, 0x0F, 0x01, 0x01, 0x0E};
            case '|' -> new byte[]{0x04, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04};
            case '_' -> new byte[]{0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x1F};
            case '-' -> new byte[]{0x00, 0x00, 0x00, 0x1F, 0x00, 0x00, 0x00};
            case '=' -> new byte[]{0x00, 0x00, 0x1F, 0x00, 0x1F, 0x00, 0x00};
            case '<' -> new byte[]{0x02, 0x04, 0x08, 0x10, 0x08, 0x04, 0x02};
            default -> new byte[]{0, 0, 0, 0, 0, 0, 0};
        };
    }

    private static byte[] encodePng(int[] pixels, int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, w, h, pixels, 0, w);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(w * h / 4);
        try {
            ImageIO.write(img, "png", baos);
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new AedixException(ErrorCode.INTERNAL_ERROR, "Failed to encode preview PNG: " + ex.getMessage());
        }
    }

    private static BlockCoord toWorld(BlockCoord origin, BlockCoord local) {
        return new BlockCoord(origin.x() + local.x(), origin.y() + local.y(), origin.z() + local.z());
    }
}
