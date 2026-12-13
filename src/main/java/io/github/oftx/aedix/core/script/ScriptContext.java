package io.github.oftx.aedix.core.script;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;

import java.util.List;

/**
 * Execution facade exposed to pluggable {@link ScriptBuiltinModule} implementations.
 * Decouples terrain and architectural primitives from {@link AedixScriptEngine}'s core VM.
 */
public interface ScriptContext {

    RegionBox region();

    BlockCoord origin();

    void tick();

    void putBlock(int x, int y, int z, String block);

    void removeBlock(int x, int y, int z);

    String getBlock(int x, int y, int z);

    /** Local ground Y relative to scene origin, or -1 if no ground found. */
    int groundY(int lx, int lz);

    /** World ground Y, or Integer.MIN_VALUE if no ground found. */
    int worldGroundY(int lx, int lz);

    boolean isWater(int lx, int lz);

    String worldBlock(int lx, int ly, int lz);

    void log(String message);

    // ==================== Shared Coercion & Noise Helpers ====================

    static void reqArgs(String fn, List<Object> args, int expected) {
        if (args.size() != expected) {
            throw new AedixException(ErrorCode.SCRIPT_ERROR,
                    "Built-in '" + fn + "' expects " + expected + " argument(s), got " + args.size());
        }
    }

    static void reqArgRange(String fn, List<Object> args, int min, int max) {
        if (args.size() < min || args.size() > max) {
            throw new AedixException(ErrorCode.SCRIPT_ERROR,
                    "Built-in '" + fn + "' expects " + min + ".." + max + " arguments, got " + args.size());
        }
    }

    static double asNum(Object o) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        throw new AedixException(ErrorCode.SCRIPT_ERROR, "Expected number, got: " + o);
    }

    static int asInt(Object o) {
        return (int) Math.floor(asNum(o));
    }

    static String asStr(Object o) {
        if (o == null) {
            throw new AedixException(ErrorCode.SCRIPT_ERROR, "Expected string, got null");
        }
        if (o instanceof Double d && d == Math.rint(d) && !Double.isInfinite(d)) {
            return String.valueOf(d.longValue());
        }
        return String.valueOf(o);
    }

    static boolean isTruthy(Object o) {
        if (o == null) return false;
        if (o instanceof Boolean b) return b;
        if (o instanceof Number n) return n.doubleValue() != 0.0;
        if (o instanceof String s) return !s.isEmpty();
        if (o instanceof List<?> l) return !l.isEmpty();
        return true;
    }

    static double hashNoise(int x, int y, int z) {
        long h = x * 374761393L + y * 668265263L + z * 2147483647L;
        h = (h ^ (h >> 13)) * 1274126177L;
        h = h ^ (h >> 16);
        return (h & 0xFFFFL) / 65536.0;
    }

    /**
     * Smooth 3D value noise in [0, 1] for organic clumped weathering (avoids noisy per-block speckle).
     */
    static double smoothNoise3D(double x, double y, double z) {
        int x0 = (int) Math.floor(x);
        int y0 = (int) Math.floor(y);
        int z0 = (int) Math.floor(z);
        double fx = fade(x - x0);
        double fy = fade(y - y0);
        double fz = fade(z - z0);

        double c000 = hashNoise(x0, y0, z0);
        double c100 = hashNoise(x0 + 1, y0, z0);
        double c010 = hashNoise(x0, y0 + 1, z0);
        double c110 = hashNoise(x0 + 1, y0 + 1, z0);
        double c001 = hashNoise(x0, y0, z0 + 1);
        double c101 = hashNoise(x0 + 1, y0, z0 + 1);
        double c011 = hashNoise(x0, y0 + 1, z0 + 1);
        double c111 = hashNoise(x0 + 1, y0 + 1, z0 + 1);

        double x00 = lerp(c000, c100, fx);
        double x10 = lerp(c010, c110, fx);
        double x01 = lerp(c001, c101, fx);
        double x11 = lerp(c011, c111, fx);

        double y0v = lerp(x00, x10, fy);
        double y1v = lerp(x01, x11, fy);
        return lerp(y0v, y1v, fz);
    }

    private static double fade(double t) {
        return t * t * (3.0 - 2.0 * t);
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }
}
