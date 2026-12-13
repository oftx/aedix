package io.github.oftx.aedix.core.palette;

/**
 * Björn Ottosson's OKLab perceptual color space for smooth Minecraft block material gradients.
 */
public record OkLabColor(double l, double a, double b) {

    public static OkLabColor fromRgbHex(int rgb) {
        double r = srgbToLinear(((rgb >> 16) & 0xFF) / 255.0);
        double g = srgbToLinear(((rgb >> 8) & 0xFF) / 255.0);
        double bl = srgbToLinear((rgb & 0xFF) / 255.0);

        double lCone = 0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * bl;
        double mCone = 0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * bl;
        double sCone = 0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * bl;

        double l_ = Math.cbrt(lCone);
        double m_ = Math.cbrt(mCone);
        double s_ = Math.cbrt(sCone);

        double L = 0.2104542553 * l_ + 0.7936177850 * m_ - 0.0040720468 * s_;
        double A = 1.9779984951 * l_ - 2.4285922050 * m_ + 0.4505937099 * s_;
        double B = 0.0259040371 * l_ + 0.7827717662 * m_ - 0.8086757660 * s_;
        return new OkLabColor(L, A, B);
    }

    public OkLabColor lerp(OkLabColor other, double t) {
        double clamped = Math.max(0.0, Math.min(1.0, t));
        return new OkLabColor(
                l + (other.l - l) * clamped,
                a + (other.a - a) * clamped,
                b + (other.b - b) * clamped
        );
    }

    public double distanceTo(OkLabColor other) {
        double dl = l - other.l;
        double da = a - other.a;
        double db = b - other.b;
        return Math.sqrt(dl * dl + da * da + db * db);
    }

    private static double srgbToLinear(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
