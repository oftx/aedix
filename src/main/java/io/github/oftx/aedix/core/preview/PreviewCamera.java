package io.github.oftx.aedix.core.preview;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.model.BlockCoord;

/**
 * Immutable camera and viewport configuration for offscreen 3D preview rendering.
 */
public record PreviewCamera(
        String viewLabel,
        double yawDeg,
        double pitchDeg,
        double zoom,
        double panX,
        double panY,
        BlockCoord focusLocal,
        RenderMode mode,
        boolean includeTerrain,
        boolean includePendingPreviews,
        Integer sliceMaxLocalY,
        int width,
        int height
) {

    public enum RenderMode {
        TEXTURED,
        CLAY,
        DIFF,
        SLOPE;

        public static RenderMode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return TEXTURED;
            }
            return switch (raw.trim().toLowerCase()) {
                case "textured", "color", "painted" -> TEXTURED;
                case "clay", "white", "massing" -> CLAY;
                case "diff", "delta" -> DIFF;
                case "slope", "heatmap", "terrain_slope" -> SLOPE;
                default -> throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                        "Unknown preview mode: " + raw + " (expected textured, clay, diff, or slope)");
            };
        }
    }

    public static final int DEFAULT_WIDTH = 640;
    public static final int DEFAULT_HEIGHT = 480;
    public static final int MAX_WIDTH = 1024;
    public static final int MAX_HEIGHT = 768;

    public static PreviewCamera fromPreset(
            String presetName,
            Double yawOverride,
            Double pitchOverride,
            Double zoomOverride,
            BlockCoord focusLocal,
            RenderMode mode,
            boolean includeTerrain,
            boolean includePendingPreviews,
            Integer sliceMaxLocalY,
            int width,
            int height
    ) {
        String key = (presetName == null || presetName.isBlank()) ? "iso_ne" : presetName.trim().toLowerCase();
        double[] angles = switch (key) {
            case "iso_ne", "iso" -> new double[]{45.0, 32.0};
            case "iso_nw" -> new double[]{135.0, 32.0};
            case "iso_se" -> new double[]{-45.0, 32.0};
            case "iso_sw" -> new double[]{-135.0, 32.0};
            case "front", "south" -> new double[]{0.0, 14.0};
            case "back", "north" -> new double[]{180.0, 14.0};
            case "left", "west" -> new double[]{90.0, 14.0};
            case "right", "east" -> new double[]{-90.0, 14.0};
            case "top", "plan" -> new double[]{0.0, 86.0};
            case "eye", "first_person" -> new double[]{22.0, 6.0};
            default -> throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "Unknown preview view preset: " + presetName
                            + " (expected iso_ne, iso_nw, iso_se, iso_sw, front, back, left, right, top, eye)");
        };

        double defaultZoom = ("eye".equals(key) || "first_person".equals(key)) ? 1.35 : 1.0;
        double yaw = yawOverride != null ? yawOverride : angles[0];
        double pitch = Math.max(-85.0, Math.min(89.0, pitchOverride != null ? pitchOverride : angles[1]));
        double zoom = Math.max(0.25, Math.min(6.0, zoomOverride != null ? zoomOverride : defaultZoom));
        int w = Math.max(160, Math.min(MAX_WIDTH, width));
        int h = Math.max(120, Math.min(MAX_HEIGHT, height));

        return new PreviewCamera(
                key,
                yaw,
                pitch,
                zoom,
                0.0,
                0.0,
                focusLocal,
                mode == null ? RenderMode.TEXTURED : mode,
                includeTerrain,
                includePendingPreviews,
                sliceMaxLocalY,
                w,
                h
        );
    }

    public PreviewCamera withOrbit(double newYaw, double newPitch, double newZoom, double newPanX, double newPanY) {
        return new PreviewCamera(
                "custom",
                newYaw,
                Math.max(-85.0, Math.min(89.0, newPitch)),
                Math.max(0.25, Math.min(6.0, newZoom)),
                newPanX,
                newPanY,
                focusLocal,
                mode,
                includeTerrain,
                includePendingPreviews,
                sliceMaxLocalY,
                width,
                height
        );
    }
}
