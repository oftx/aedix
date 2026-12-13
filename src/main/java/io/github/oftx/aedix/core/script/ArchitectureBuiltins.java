package io.github.oftx.aedix.core.script;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Higher-level architectural and organic building primitives:
 * {@code ellipsoid}, {@code roof}, {@code replaceBox}, and patchy low-frequency {@code weather}.
 */
public final class ArchitectureBuiltins implements ScriptBuiltinModule {

    @Override
    public void register(Map<String, BuiltinFn> registry) {
        registry.put("ellipsoid", ArchitectureBuiltins::ellipsoid);
        registry.put("roof", ArchitectureBuiltins::roof);
        registry.put("replaceBox", ArchitectureBuiltins::replaceBox);
        registry.put("weather", ArchitectureBuiltins::weather);
    }

    /**
     * ellipsoid(cx, cy, cz, rx, ry, rz, block[, hollow])
     */
    private static Object ellipsoid(ScriptContext ctx, List<Object> args) {
        ScriptContext.reqArgRange("ellipsoid", args, 7, 8);
        int cx = ScriptContext.asInt(args.get(0));
        int cy = ScriptContext.asInt(args.get(1));
        int cz = ScriptContext.asInt(args.get(2));
        double rx = Math.max(0.5, ScriptContext.asNum(args.get(3)));
        double ry = Math.max(0.5, ScriptContext.asNum(args.get(4)));
        double rz = Math.max(0.5, ScriptContext.asNum(args.get(5)));
        String block = ScriptContext.asStr(args.get(6));
        boolean hollow = args.size() >= 8 && ScriptContext.isTruthy(args.get(7));

        int irx = (int) Math.ceil(rx);
        int iry = (int) Math.ceil(ry);
        int irz = (int) Math.ceil(rz);
        double inRx = Math.max(0.01, rx - 1.0);
        double inRy = Math.max(0.01, ry - 1.0);
        double inRz = Math.max(0.01, rz - 1.0);

        int placed = 0;
        int tickMod = 0;
        for (int dy = -iry; dy <= iry; dy++) {
            double ny = (dy / ry) * (dy / ry);
            double iny = (dy / inRy) * (dy / inRy);
            for (int dz = -irz; dz <= irz; dz++) {
                double nz = (dz / rz) * (dz / rz);
                double inz = (dz / inRz) * (dz / inRz);
                for (int dx = -irx; dx <= irx; dx++) {
                    if ((++tickMod & 15) == 0) {
                        ctx.tick();
                    }
                    double d = (dx / rx) * (dx / rx) + ny + nz;
                    if (d > 1.0) {
                        continue;
                    }
                    if (hollow && rx > 1.0 && ry > 1.0 && rz > 1.0) {
                        double inner = (dx / inRx) * (dx / inRx) + iny + inz;
                        if (inner < 1.0) {
                            continue;
                        }
                    }
                    ctx.putBlock(cx + dx, cy + dy, cz + dz, block);
                    placed++;
                }
            }
        }
        return (double) placed;
    }

    /**
     * roof(x1, y, z1, x2, z2, style, stairBlock, solidBlock[, overhang, ridgeAxis])
     * Supports style: "gable", "hip", "shed", "cone".
     * Automatically configures stair facing, 1-block overhang (default 1), ridge cap, and gable-end infill.
     */
    private static Object roof(ScriptContext ctx, List<Object> args) {
        ScriptContext.reqArgRange("roof", args, 8, 10);
        int x1 = Math.min(ScriptContext.asInt(args.get(0)), ScriptContext.asInt(args.get(3)));
        int x2 = Math.max(ScriptContext.asInt(args.get(0)), ScriptContext.asInt(args.get(3)));
        int baseY = ScriptContext.asInt(args.get(1));
        int z1 = Math.min(ScriptContext.asInt(args.get(2)), ScriptContext.asInt(args.get(4)));
        int z2 = Math.max(ScriptContext.asInt(args.get(2)), ScriptContext.asInt(args.get(4)));
        String style = ScriptContext.asStr(args.get(5)).trim().toLowerCase(Locale.ROOT);
        String stairBase = stripProps(ScriptContext.asStr(args.get(6)));
        String solidBlock = ScriptContext.asStr(args.get(7));
        int overhang = args.size() >= 9 ? Math.max(0, Math.min(2, ScriptContext.asInt(args.get(8)))) : 1;
        String ridgeAxis = args.size() >= 10 ? ScriptContext.asStr(args.get(9)).trim().toLowerCase(Locale.ROOT) : "auto";

        int rx1 = x1 - overhang;
        int rx2 = x2 + overhang;
        int rz1 = z1 - overhang;
        int rz2 = z2 + overhang;

        int placed = switch (style) {
            case "gable" -> buildGableRoof(ctx, x1, x2, z1, z2, rx1, rx2, rz1, rz2, baseY, stairBase, solidBlock, ridgeAxis);
            case "hip" -> buildHipRoof(ctx, rx1, rx2, rz1, rz2, baseY, stairBase, solidBlock);
            case "shed" -> buildShedRoof(ctx, rx1, rx2, rz1, rz2, baseY, stairBase, solidBlock, ridgeAxis);
            case "cone" -> buildConeRoof(ctx, rx1, rx2, rz1, rz2, baseY, solidBlock);
            default -> throw new AedixException(ErrorCode.SCRIPT_ERROR,
                    "Unsupported roof style '" + style + "' (use gable, hip, shed, or cone)");
        };
        return (double) placed;
    }

    private static int buildGableRoof(
            ScriptContext ctx,
            int wallX1, int wallX2, int wallZ1, int wallZ2,
            int rx1, int rx2, int rz1, int rz2,
            int baseY, String stairBase, String solidBlock, String ridgeAxis
    ) {
        boolean ridgeAlongX = "x".equals(ridgeAxis)
                || (!"z".equals(ridgeAxis) && (rx2 - rx1) >= (rz2 - rz1));
        int placed = 0;

        if (ridgeAlongX) {
            int span = rz2 - rz1;
            int half = span / 2;
            for (int step = 0; step <= half; step++) {
                ctx.tick();
                int y = baseY + step;
                int zLow = rz1 + step;
                int zHigh = rz2 - step;
                // Fill triangular gable walls on the original wall X ends (strictly inside roof)
                if (step > 0 && zLow + 1 <= zHigh - 1) {
                    for (int z = zLow + 1; z <= zHigh - 1; z++) {
                        ctx.putBlock(wallX1, y, z, solidBlock);
                        ctx.putBlock(wallX2, y, z, solidBlock);
                        placed += 2;
                    }
                }
                for (int x = rx1; x <= rx2; x++) {
                    if (zLow == zHigh) {
                        if (step > 0) {
                            ctx.putBlock(x, y - 1, zLow, solidBlock);
                            placed++;
                        }
                        ctx.putBlock(x, y, zLow, solidBlock);
                        placed++;
                    } else {
                        if (step > 0) {
                            ctx.putBlock(x, y - 1, zLow, solidBlock);
                            ctx.putBlock(x, y - 1, zHigh, solidBlock);
                            placed += 2;
                        }
                        ctx.putBlock(x, y, zLow, stairBase + "[facing=south]");
                        ctx.putBlock(x, y, zHigh, stairBase + "[facing=north]");
                        placed += 2;
                    }
                }
            }
        } else {
            int span = rx2 - rx1;
            int half = span / 2;
            for (int step = 0; step <= half; step++) {
                ctx.tick();
                int y = baseY + step;
                int xLow = rx1 + step;
                int xHigh = rx2 - step;
                if (step > 0 && xLow + 1 <= xHigh - 1) {
                    for (int x = xLow + 1; x <= xHigh - 1; x++) {
                        ctx.putBlock(x, y, wallZ1, solidBlock);
                        ctx.putBlock(x, y, wallZ2, solidBlock);
                        placed += 2;
                    }
                }
                for (int z = rz1; z <= rz2; z++) {
                    if (xLow == xHigh) {
                        if (step > 0) {
                            ctx.putBlock(xLow, y - 1, z, solidBlock);
                            placed++;
                        }
                        ctx.putBlock(xLow, y, z, solidBlock);
                        placed++;
                    } else {
                        if (step > 0) {
                            ctx.putBlock(xLow, y - 1, z, solidBlock);
                            ctx.putBlock(xHigh, y - 1, z, solidBlock);
                            placed += 2;
                        }
                        ctx.putBlock(xLow, y, z, stairBase + "[facing=east]");
                        ctx.putBlock(xHigh, y, z, stairBase + "[facing=west]");
                        placed += 2;
                    }
                }
            }
        }
        return placed;
    }

    private static int buildHipRoof(
            ScriptContext ctx,
            int rx1, int rx2, int rz1, int rz2,
            int baseY, String stairBase, String solidBlock
    ) {
        int placed = 0;
        int step = 0;
        while (rx1 + step <= rx2 - step && rz1 + step <= rz2 - step) {
            ctx.tick();
            int y = baseY + step;
            int xL = rx1 + step, xR = rx2 - step;
            int zL = rz1 + step, zR = rz2 - step;
            if (xL == xR || zL == zR) {
                for (int x = xL; x <= xR; x++) {
                    for (int z = zL; z <= zR; z++) {
                        if (step > 0) {
                            ctx.putBlock(x, y - 1, z, solidBlock);
                            placed++;
                        }
                        ctx.putBlock(x, y, z, solidBlock);
                        placed++;
                    }
                }
                break;
            }
            for (int x = xL; x <= xR; x++) {
                if (step > 0) {
                    ctx.putBlock(x, y - 1, zL, solidBlock);
                    ctx.putBlock(x, y - 1, zR, solidBlock);
                    placed += 2;
                }
                ctx.putBlock(x, y, zL, stairBase + "[facing=south]");
                ctx.putBlock(x, y, zR, stairBase + "[facing=north]");
                placed += 2;
            }
            for (int z = zL + 1; z <= zR - 1; z++) {
                if (step > 0) {
                    ctx.putBlock(xL, y - 1, z, solidBlock);
                    ctx.putBlock(xR, y - 1, z, solidBlock);
                    placed += 2;
                }
                ctx.putBlock(xL, y, z, stairBase + "[facing=east]");
                ctx.putBlock(xR, y, z, stairBase + "[facing=west]");
                placed += 2;
            }
            step++;
        }
        return placed;
    }

    private static int buildShedRoof(
            ScriptContext ctx,
            int rx1, int rx2, int rz1, int rz2,
            int baseY, String stairBase, String solidBlock, String ridgeAxis
    ) {
        boolean climbAlongZ = !"x".equals(ridgeAxis);
        int placed = 0;
        if (climbAlongZ) {
            int span = rz2 - rz1;
            for (int dz = 0; dz <= span; dz++) {
                ctx.tick();
                int y = baseY + (dz / 2);
                String block = (dz % 2 == 0) ? stairBase + "[facing=south]" : solidBlock;
                boolean needsBacking = dz > 0 && (dz % 2 == 0);
                for (int x = rx1; x <= rx2; x++) {
                    if (needsBacking) {
                        ctx.putBlock(x, y - 1, rz1 + dz, solidBlock);
                        placed++;
                    }
                    ctx.putBlock(x, y, rz1 + dz, block);
                    placed++;
                }
            }
        } else {
            int span = rx2 - rx1;
            for (int dx = 0; dx <= span; dx++) {
                ctx.tick();
                int y = baseY + (dx / 2);
                String block = (dx % 2 == 0) ? stairBase + "[facing=east]" : solidBlock;
                boolean needsBacking = dx > 0 && (dx % 2 == 0);
                for (int z = rz1; z <= rz2; z++) {
                    if (needsBacking) {
                        ctx.putBlock(rx1 + dx, y - 1, z, solidBlock);
                        placed++;
                    }
                    ctx.putBlock(rx1 + dx, y, z, block);
                    placed++;
                }
            }
        }
        return placed;
    }

    private static int buildConeRoof(
            ScriptContext ctx,
            int rx1, int rx2, int rz1, int rz2,
            int baseY, String solidBlock
    ) {
        double cx = (rx1 + rx2) / 2.0;
        double cz = (rz1 + rz2) / 2.0;
        double maxR = Math.max(1.0, Math.min(rx2 - rx1, rz2 - rz1) / 2.0);
        int height = (int) Math.ceil(maxR) + 1;
        int placed = 0;

        for (int dy = 0; dy <= height; dy++) {
            ctx.tick();
            double r = maxR * (1.0 - (double) dy / height);
            double innerR = Math.max(0.0, r - 1.55);
            int minX = (int) Math.floor(cx - r - 1);
            int maxX = (int) Math.ceil(cx + r + 1);
            int minZ = (int) Math.floor(cz - r - 1);
            int maxZ = (int) Math.ceil(cz + r + 1);
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    double d = Math.hypot(x - cx, z - cz);
                    if (d <= r + 0.35 && (dy == height || d >= innerR)) {
                        ctx.putBlock(x, baseY + dy, z, solidBlock);
                        placed++;
                    }
                }
            }
        }
        return placed;
    }

    /**
     * replaceBox(x1, y1, z1, x2, y2, z2, fromMask, toBlock[, chance])
     * fromMask: "air" | "solid" | "any" | exact block ID.
     */
    private static Object replaceBox(ScriptContext ctx, List<Object> args) {
        ScriptContext.reqArgRange("replaceBox", args, 8, 9);
        int minX = Math.min(ScriptContext.asInt(args.get(0)), ScriptContext.asInt(args.get(3)));
        int maxX = Math.max(ScriptContext.asInt(args.get(0)), ScriptContext.asInt(args.get(3)));
        int minY = Math.min(ScriptContext.asInt(args.get(1)), ScriptContext.asInt(args.get(4)));
        int maxY = Math.max(ScriptContext.asInt(args.get(1)), ScriptContext.asInt(args.get(4)));
        int minZ = Math.min(ScriptContext.asInt(args.get(2)), ScriptContext.asInt(args.get(5)));
        int maxZ = Math.max(ScriptContext.asInt(args.get(2)), ScriptContext.asInt(args.get(5)));
        String mask = ScriptContext.asStr(args.get(6));
        String toBlock = ScriptContext.asStr(args.get(7));
        double chance = args.size() >= 9 ? Math.max(0.0, Math.min(1.0, ScriptContext.asNum(args.get(8)))) : 1.0;

        int replaced = 0;
        int tickMod = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if ((++tickMod & 15) == 0) {
                        ctx.tick();
                    }
                    String cur = ctx.getBlock(x, y, z);
                    boolean match = switch (mask) {
                        case "any" -> true;
                        case "air" -> cur.isEmpty() || cur.equals("minecraft:air");
                        case "solid" -> !cur.isEmpty() && !cur.equals("minecraft:air");
                        default -> cur.equals(mask);
                    };
                    if (!match) {
                        continue;
                    }
                    if (chance < 1.0 && ScriptContext.hashNoise(x, y, z) > chance) {
                        continue;
                    }
                    ctx.putBlock(x, y, z, toBlock);
                    replaced++;
                }
            }
        }
        return (double) replaced;
    }

    /**
     * weather(x1, y1, z1, x2, y2, z2, baseBlock, variantsArray[, scale, threshold])
     * Replaces baseBlock in clumped organic patches using low-frequency smooth 3D value noise.
     */
    private static Object weather(ScriptContext ctx, List<Object> args) {
        ScriptContext.reqArgRange("weather", args, 8, 10);
        int minX = Math.min(ScriptContext.asInt(args.get(0)), ScriptContext.asInt(args.get(3)));
        int maxX = Math.max(ScriptContext.asInt(args.get(0)), ScriptContext.asInt(args.get(3)));
        int minY = Math.min(ScriptContext.asInt(args.get(1)), ScriptContext.asInt(args.get(4)));
        int maxY = Math.max(ScriptContext.asInt(args.get(1)), ScriptContext.asInt(args.get(4)));
        int minZ = Math.min(ScriptContext.asInt(args.get(2)), ScriptContext.asInt(args.get(5)));
        int maxZ = Math.max(ScriptContext.asInt(args.get(2)), ScriptContext.asInt(args.get(5)));
        String baseBlock = ScriptContext.asStr(args.get(6));
        if (!(args.get(7) instanceof List<?> variants) || variants.isEmpty()) {
            throw new AedixException(ErrorCode.SCRIPT_ERROR, "weather expects a non-empty variants array");
        }
        double scale = args.size() >= 9 ? Math.max(1.0, ScriptContext.asNum(args.get(8))) : 3.5;
        double threshold = args.size() >= 10 ? Math.max(0.05, Math.min(0.95, ScriptContext.asNum(args.get(9)))) : 0.56;

        int weathered = 0;
        int tickMod = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if ((++tickMod & 15) == 0) {
                        ctx.tick();
                    }
                    if (!baseBlock.equals(ctx.getBlock(x, y, z))) {
                        continue;
                    }
                    double n = ScriptContext.smoothNoise3D(x / scale, y / scale, z / scale);
                    if (n < threshold) {
                        continue;
                    }
                    double norm = (n - threshold) / (1.0 - threshold);
                    int idx = Math.min(variants.size() - 1, (int) (norm * variants.size()));
                    ctx.putBlock(x, y, z, ScriptContext.asStr(variants.get(idx)));
                    weathered++;
                }
            }
        }
        return (double) weathered;
    }

    private static String stripProps(String blockState) {
        int bracket = blockState.indexOf('[');
        return bracket >= 0 ? blockState.substring(0, bracket) : blockState;
    }
}
