package io.github.oftx.aedix.core.geometry;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.model.BlockCoord;

import java.util.HashMap;
import java.util.Map;

/**
 * Pure-Java geometric transformer for committed VoxelScene layers:
 * supports Y-axis rotation (0/90/180/270), horizontal mirroring (x/z), and 3D translation,
 * preserving directional block state properties.
 */
public final class LayerTransformer {

    public record TransformResult(
            Map<BlockCoord, String> blocks,
            BlockCoord pivotUsed,
            int rotateYDegrees,
            String mirrorAxis,
            BlockCoord translation
    ) {}

    private LayerTransformer() {
    }

    public static TransformResult transform(
            Map<BlockCoord, String> sourceBlocks,
            int rotateYDegrees,
            String mirrorAxis,
            BlockCoord translation,
            BlockCoord explicitPivot
    ) {
        if (sourceBlocks == null || sourceBlocks.isEmpty()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Source layer has no blocks to transform");
        }
        int normalizedDeg = Math.floorMod(rotateYDegrees, 360);
        if (normalizedDeg != 0 && normalizedDeg != 90 && normalizedDeg != 180 && normalizedDeg != 270) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "rotate_y must be one of 0, 90, 180, 270 (got " + rotateYDegrees + ")");
        }
        String cleanMirror = mirrorAxis == null || mirrorAxis.isBlank() ? "none" : mirrorAxis.trim().toLowerCase();
        if (!cleanMirror.equals("none") && !cleanMirror.equals("x") && !cleanMirror.equals("z")) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "mirror must be one of none, x, z (got " + mirrorAxis + ")");
        }
        BlockCoord shift = translation == null ? new BlockCoord(0, 0, 0) : translation;
        BlockCoord pivot = explicitPivot != null ? explicitPivot : computeBoundsCenter(sourceBlocks);

        int stepsCw = normalizedDeg / 90;
        Map<BlockCoord, String> out = new HashMap<>(sourceBlocks.size());

        for (Map.Entry<BlockCoord, String> entry : sourceBlocks.entrySet()) {
            BlockCoord c = entry.getKey();
            int rx = c.x() - pivot.x();
            int ry = c.y() - pivot.y();
            int rz = c.z() - pivot.z();

            // 1. Mirror first
            if (cleanMirror.equals("x")) {
                rx = -rx;
            } else if (cleanMirror.equals("z")) {
                rz = -rz;
            }

            // 2. Clockwise Y rotation in Minecraft right-handed XZ (north=-Z, east=+X, south=+Z, west=-X):
            // 90 deg CW maps north (0,-1) -> east (+1,0), east (+1,0) -> south (0,+1) => (x', z') = (-z, x)
            int tx = rx;
            int tz = rz;
            for (int i = 0; i < stepsCw; i++) {
                int nx = -tz;
                int nz = tx;
                tx = nx;
                tz = nz;
            }

            BlockCoord dst = new BlockCoord(
                    pivot.x() + tx + shift.x(),
                    pivot.y() + ry + shift.y(),
                    pivot.z() + tz + shift.z()
            );

            String state = entry.getValue();
            if (!cleanMirror.equals("none")) {
                state = BlockStateUtil.mirror(state, cleanMirror);
            }
            if (stepsCw > 0) {
                state = BlockStateUtil.rotateY(state, stepsCw);
            }
            out.put(dst, state);
        }

        return new TransformResult(out, pivot, normalizedDeg, cleanMirror, shift);
    }

    private static BlockCoord computeBoundsCenter(Map<BlockCoord, String> blocks) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockCoord c : blocks.keySet()) {
            minX = Math.min(minX, c.x());
            minY = Math.min(minY, c.y());
            minZ = Math.min(minZ, c.z());
            maxX = Math.max(maxX, c.x());
            maxY = Math.max(maxY, c.y());
            maxZ = Math.max(maxZ, c.z());
        }
        return new BlockCoord((minX + maxX) / 2, minY, (minZ + maxZ) / 2);
    }
}
