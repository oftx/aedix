package io.github.oftx.aedix.core.preview;

/**
 * Optional provider of per-face RGBA block textures (e.g. vanilla/resource-pack 16x16 sprites)
 * for {@link OffscreenPreviewRenderer}. When unset (such as in headless unit tests), the renderer
 * falls back to flat palette colors.
 */
@FunctionalInterface
public interface BlockTextureProvider {

    /**
     * Face indices matching {@link OffscreenPreviewRenderer}:
     * 0 = UP (+Y), 1 = DOWN (-Y), 2 = NORTH (-Z), 3 = SOUTH (+Z), 4 = EAST (+X), 5 = WEST (-X).
     */
    FaceTexture getFaceTexture(String blockState, int faceIndex);

    record FaceTexture(int width, int height, int[] argb) {

        /**
         * Nearest-neighbor texel lookup for Minecraft's crisp pixel-art aesthetic.
         * u in [0, 1] left-to-right, v in [0, 1] top-to-bottom.
         */
        public int sample(double u, double v) {
            int tx = (int) Math.floor(u * width);
            int ty = (int) Math.floor(v * height);
            if (tx < 0) tx = 0;
            else if (tx >= width) tx = width - 1;
            if (ty < 0) ty = 0;
            else if (ty >= height) ty = height - 1;
            return argb[ty * width + tx];
        }
    }
}
