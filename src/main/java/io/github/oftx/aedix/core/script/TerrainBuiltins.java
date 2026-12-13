package io.github.oftx.aedix.core.script;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Terrain-adaptive first-class building primitives:
 * {@code setOnGround}, {@code foundation}, {@code gradePad}, and {@code groundPath}.
 */
public final class TerrainBuiltins implements ScriptBuiltinModule {

    private static final int MAX_FOUNDATION_DEPTH = 32;

    @Override
    public void register(Map<String, BuiltinFn> registry) {
        registry.put("setOnGround", TerrainBuiltins::setOnGround);
        registry.put("foundation", TerrainBuiltins::foundation);
        registry.put("gradePad", TerrainBuiltins::gradePad);
        registry.put("groundPath", TerrainBuiltins::groundPath);
    }

    /**
     * setOnGround(x, dy, z, block) -> places block at groundY(x, z) + dy. Returns placed local Y or -1 if no ground.
     */
    private static Object setOnGround(ScriptContext ctx, List<Object> args) {
        ScriptContext.reqArgs("setOnGround", args, 4);
        int x = ScriptContext.asInt(args.get(0));
        int dy = ScriptContext.asInt(args.get(1));
        int z = ScriptContext.asInt(args.get(2));
        String block = ScriptContext.asStr(args.get(3));

        int gy = ctx.groundY(x, z);
        if (ctx.worldGroundY(x, z) == Integer.MIN_VALUE) {
            return -1.0;
        }
        int y = gy + dy;
        ctx.putBlock(x, y, z, block);
        return (double) y;
    }

    /**
     * foundation(x1, z1, x2, z2, topY, block[, style, spacing])
     * Fills downward from topY - 1 into real terrain groundY(x, z) to eliminate floating footprints on slopes.
     * style: "solid" (default) or "pillars" (perimeter/grid stilts with given spacing, default 4).
     */
    private static Object foundation(ScriptContext ctx, List<Object> args) {
        ScriptContext.reqArgRange("foundation", args, 6, 8);
        int minX = Math.min(ScriptContext.asInt(args.get(0)), ScriptContext.asInt(args.get(2)));
        int maxX = Math.max(ScriptContext.asInt(args.get(0)), ScriptContext.asInt(args.get(2)));
        int minZ = Math.min(ScriptContext.asInt(args.get(1)), ScriptContext.asInt(args.get(3)));
        int maxZ = Math.max(ScriptContext.asInt(args.get(1)), ScriptContext.asInt(args.get(3)));
        int topY = ScriptContext.asInt(args.get(4));
        String block = ScriptContext.asStr(args.get(5));
        String style = args.size() >= 7 ? ScriptContext.asStr(args.get(6)).trim().toLowerCase(Locale.ROOT) : "solid";
        int spacing = args.size() >= 8 ? Math.max(2, ScriptContext.asInt(args.get(7))) : 4;

        boolean pillars = "pillars".equals(style) || "stilts".equals(style);
        if (!pillars && !"solid".equals(style)) {
            throw new AedixException(ErrorCode.SCRIPT_ERROR,
                    "foundation style must be 'solid' or 'pillars', got: " + style);
        }

        int placed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                ctx.tick();
                if (pillars) {
                    boolean onEdgeX = (x == minX || x == maxX);
                    boolean onEdgeZ = (z == minZ || z == maxZ);
                    boolean gridX = ((x - minX) % spacing == 0) || onEdgeX;
                    boolean gridZ = ((z - minZ) % spacing == 0) || onEdgeZ;
                    if (!(gridX && gridZ)) {
                        continue;
                    }
                }
                int gy = ctx.worldGroundY(x, z) == Integer.MIN_VALUE ? (topY - 4) : ctx.groundY(x, z);
                int bottomY = Math.max(topY - MAX_FOUNDATION_DEPTH, gy);
                for (int y = topY - 1; y >= bottomY; y--) {
                    ctx.putBlock(x, y, z, block);
                    placed++;
                }
            }
        }
        return (double) placed;
    }

    /**
     * gradePad(x1, z1, x2, z2, targetY, blendRadius, surfaceBlock[, subBlock])
     * Builds a leveled terrace at targetY and smoothly blends sloped banks outward to real groundY(x, z).
     */
    private static Object gradePad(ScriptContext ctx, List<Object> args) {
        ScriptContext.reqArgRange("gradePad", args, 7, 8);
        int minX = Math.min(ScriptContext.asInt(args.get(0)), ScriptContext.asInt(args.get(2)));
        int maxX = Math.max(ScriptContext.asInt(args.get(0)), ScriptContext.asInt(args.get(2)));
        int minZ = Math.min(ScriptContext.asInt(args.get(1)), ScriptContext.asInt(args.get(3)));
        int maxZ = Math.max(ScriptContext.asInt(args.get(1)), ScriptContext.asInt(args.get(3)));
        int targetY = ScriptContext.asInt(args.get(4));
        int blend = Math.max(0, Math.min(24, ScriptContext.asInt(args.get(5))));
        String surfaceBlock = ScriptContext.asStr(args.get(6));
        String subBlock = args.size() >= 8 ? ScriptContext.asStr(args.get(7)) : "minecraft:dirt";

        int placed = 0;
        for (int x = minX - blend; x <= maxX + blend; x++) {
            for (int z = minZ - blend; z <= maxZ + blend; z++) {
                ctx.tick();
                int dx = x < minX ? (minX - x) : (x > maxX ? (x - maxX) : 0);
                int dz = z < minZ ? (minZ - z) : (z > maxZ ? (z - maxZ) : 0);
                double dist = Math.hypot(dx, dz);
                if (dist > blend) {
                    continue;
                }
                boolean hasGround = ctx.worldGroundY(x, z) != Integer.MIN_VALUE;
                int gy = hasGround ? ctx.groundY(x, z) : targetY;

                int desiredY;
                if (dist == 0.0 || blend == 0) {
                    desiredY = targetY;
                } else {
                    double t = dist / blend;
                    double smooth = t * t * (3.0 - 2.0 * t); // smoothstep 0..1
                    desiredY = (int) Math.round(targetY * (1.0 - smooth) + gy * smooth);
                }

                if (desiredY >= gy) {
                    int bottom = Math.max(desiredY - MAX_FOUNDATION_DEPTH, gy);
                    for (int y = bottom; y < desiredY; y++) {
                        ctx.putBlock(x, y, z, subBlock);
                        placed++;
                    }
                    ctx.putBlock(x, desiredY, z, surfaceBlock);
                    placed++;
                } else {
                    // Cut slope: place surface cap at desiredY and excavate overlying terrain to air
                    ctx.putBlock(x, desiredY, z, surfaceBlock);
                    placed++;
                    int excavateTop = Math.min(desiredY + MAX_FOUNDATION_DEPTH, gy);
                    for (int y = desiredY + 1; y <= excavateTop; y++) {
                        ctx.putBlock(x, y, z, "minecraft:air");
                        placed++;
                    }
                }
            }
        }
        return (double) placed;
    }

    /**
     * groundPath(pointsXZ, width, block[, edgeBlock])
     * Lays a terrain-hugging path following groundY(x, z), skipping water columns and logging bridge coordinates.
     * pointsXZ may be [[x0,z0],[x1,z1],...] or flat [x0,z0,x1,z1,...].
     */
    private static Object groundPath(ScriptContext ctx, List<Object> args) {
        ScriptContext.reqArgRange("groundPath", args, 3, 4);
        if (!(args.get(0) instanceof List<?> rawPts) || rawPts.isEmpty()) {
            throw new AedixException(ErrorCode.SCRIPT_ERROR, "groundPath expects a non-empty points array");
        }
        List<int[]> pts = parsePointsXZ(rawPts);
        if (pts.size() < 2) {
            throw new AedixException(ErrorCode.SCRIPT_ERROR, "groundPath requires at least 2 [x, z] waypoints");
        }

        int width = Math.max(1, Math.min(9, ScriptContext.asInt(args.get(1))));
        String block = ScriptContext.asStr(args.get(2));
        String edgeBlock = args.size() >= 4 ? ScriptContext.asStr(args.get(3)) : null;

        double halfW = (width - 1) / 2.0;
        int radius = (int) Math.ceil(halfW);
        int placed = 0;
        int waterSkipped = 0;

        for (int i = 0; i < pts.size() - 1; i++) {
            int[] a = pts.get(i);
            int[] b = pts.get(i + 1);
            int steps = Math.max(1, (int) Math.ceil(Math.hypot(b[0] - a[0], b[1] - a[1]) * 2.0));
            for (int s = 0; s <= steps; s++) {
                ctx.tick();
                double t = (double) s / steps;
                int cx = (int) Math.round(a[0] + (b[0] - a[0]) * t);
                int cz = (int) Math.round(a[1] + (b[1] - a[1]) * t);

                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        double d = Math.hypot(dx, dz);
                        if (d > halfW + 0.35) {
                            continue;
                        }
                        int px = cx + dx;
                        int pz = cz + dz;
                        if (ctx.isWater(px, pz)) {
                            waterSkipped++;
                            continue;
                        }
                        if (ctx.worldGroundY(px, pz) == Integer.MIN_VALUE) {
                            continue;
                        }
                        int gy = ctx.groundY(px, pz);
                        boolean isEdge = edgeBlock != null && d >= halfW - 0.35 && width >= 3;
                        ctx.putBlock(px, gy, pz, isEdge ? edgeBlock : block);
                        placed++;
                    }
                }
            }
        }
        if (waterSkipped > 0) {
            ctx.log("groundPath skipped " + waterSkipped + " water column(s); build a bridge across water.");
        }
        return (double) placed;
    }

    private static List<int[]> parsePointsXZ(List<?> raw) {
        List<int[]> out = new ArrayList<>();
        if (raw.get(0) instanceof List<?>) {
            for (Object item : raw) {
                if (!(item instanceof List<?> pair) || pair.size() < 2) {
                    throw new AedixException(ErrorCode.SCRIPT_ERROR, "Each waypoint must be [x, z]");
                }
                out.add(new int[]{ScriptContext.asInt(pair.get(0)), ScriptContext.asInt(pair.get(1))});
            }
        } else {
            if (raw.size() % 2 != 0) {
                throw new AedixException(ErrorCode.SCRIPT_ERROR, "Flat pointsXZ array must have even length [x0,z0,x1,z1,...]");
            }
            for (int i = 0; i < raw.size(); i += 2) {
                out.add(new int[]{ScriptContext.asInt(raw.get(i)), ScriptContext.asInt(raw.get(i + 1))});
            }
        }
        return out;
    }
}
