package io.github.oftx.aedix.core.export;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Minimal, zero-dependency big-endian NBT binary reader for clean-room {@code .litematic} import.
 * Automatically detects GZIP-compressed streams and enforces depth/allocation guards.
 */
public final class NbtReader {

    public static final byte TAG_END = 0;
    public static final byte TAG_BYTE = 1;
    public static final byte TAG_SHORT = 2;
    public static final byte TAG_INT = 3;
    public static final byte TAG_LONG = 4;
    public static final byte TAG_FLOAT = 5;
    public static final byte TAG_DOUBLE = 6;
    public static final byte TAG_BYTE_ARRAY = 7;
    public static final byte TAG_STRING = 8;
    public static final byte TAG_LIST = 9;
    public static final byte TAG_COMPOUND = 10;
    public static final byte TAG_INT_ARRAY = 11;
    public static final byte TAG_LONG_ARRAY = 12;

    private static final int MAX_DEPTH = 64;
    private static final int MAX_ARRAY_LENGTH = 16_777_216;

    private final DataInputStream in;

    private NbtReader(DataInputStream in) {
        this.in = in;
    }

    public static NbtCompound readRootCompound(byte[] rawBytes) throws IOException {
        if (rawBytes == null || rawBytes.length < 2) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "NBT payload is empty or truncated");
        }
        InputStream stream = new ByteArrayInputStream(rawBytes);
        boolean isGzip = (rawBytes[0] == (byte) 0x1f) && (rawBytes[1] == (byte) 0x8b);
        InputStream decoded = isGzip ? new GZIPInputStream(stream) : stream;
        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(decoded))) {
            NbtReader reader = new NbtReader(dis);
            byte rootType = dis.readByte();
            if (rootType != TAG_COMPOUND) {
                throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                        "Expected NBT root TAG_COMPOUND (10), found tag type " + rootType);
            }
            reader.readUtf(); // root compound name
            return reader.readCompound(0);
        }
    }

    private NbtCompound readCompound(int depth) throws IOException {
        checkDepth(depth);
        Map<String, Object> map = new LinkedHashMap<>();
        while (true) {
            byte tagType = in.readByte();
            if (tagType == TAG_END) {
                break;
            }
            String name = readUtf();
            Object value = readPayload(tagType, depth + 1);
            map.put(name, value);
        }
        return new NbtCompound(Collections.unmodifiableMap(map));
    }

    private List<Object> readList(int depth) throws IOException {
        checkDepth(depth);
        byte elementType = in.readByte();
        int length = in.readInt();
        if (length < 0 || length > MAX_ARRAY_LENGTH) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Invalid NBT list length: " + length);
        }
        if (length == 0 || elementType == TAG_END) {
            return List.of();
        }
        List<Object> list = new ArrayList<>(Math.min(length, 1024));
        for (int i = 0; i < length; i++) {
            list.add(readPayload(elementType, depth + 1));
        }
        return Collections.unmodifiableList(list);
    }

    private Object readPayload(byte tagType, int depth) throws IOException {
        return switch (tagType) {
            case TAG_BYTE -> in.readByte();
            case TAG_SHORT -> in.readShort();
            case TAG_INT -> in.readInt();
            case TAG_LONG -> in.readLong();
            case TAG_FLOAT -> in.readFloat();
            case TAG_DOUBLE -> in.readDouble();
            case TAG_BYTE_ARRAY -> {
                int len = checkArrayLen(in.readInt());
                byte[] arr = new byte[len];
                in.readFully(arr);
                yield arr;
            }
            case TAG_STRING -> readUtf();
            case TAG_LIST -> readList(depth);
            case TAG_COMPOUND -> readCompound(depth);
            case TAG_INT_ARRAY -> {
                int len = checkArrayLen(in.readInt());
                int[] arr = new int[len];
                for (int i = 0; i < len; i++) {
                    arr[i] = in.readInt();
                }
                yield arr;
            }
            case TAG_LONG_ARRAY -> {
                int len = checkArrayLen(in.readInt());
                long[] arr = new long[len];
                for (int i = 0; i < len; i++) {
                    arr[i] = in.readLong();
                }
                yield arr;
            }
            default -> throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Unsupported NBT tag type: " + tagType);
        };
    }

    private String readUtf() throws IOException {
        int len = in.readUnsignedShort();
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void checkDepth(int depth) {
        if (depth > MAX_DEPTH) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "NBT nesting exceeds safety depth " + MAX_DEPTH);
        }
    }

    private static int checkArrayLen(int len) {
        if (len < 0 || len > MAX_ARRAY_LENGTH) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Invalid NBT array length: " + len);
        }
        return len;
    }

    /**
     * Immutable typed view over an NBT compound tag.
     */
    public record NbtCompound(Map<String, Object> entries) {

        public boolean has(String key) {
            return entries.containsKey(key);
        }

        public int getInt(String key, int fallback) {
            Object v = entries.get(key);
            return v instanceof Number n ? n.intValue() : fallback;
        }

        public long getLong(String key, long fallback) {
            Object v = entries.get(key);
            return v instanceof Number n ? n.longValue() : fallback;
        }

        public String getString(String key, String fallback) {
            Object v = entries.get(key);
            return v instanceof String s ? s : fallback;
        }

        public NbtCompound getCompound(String key) {
            Object v = entries.get(key);
            return v instanceof NbtCompound c ? c : null;
        }

        public List<Object> getList(String key) {
            Object v = entries.get(key);
            if (v instanceof List<?> list) {
                @SuppressWarnings("unchecked")
                List<Object> typed = (List<Object>) list;
                return typed;
            }
            return List.of();
        }

        public long[] getLongArray(String key) {
            Object v = entries.get(key);
            return v instanceof long[] arr ? arr : new long[0];
        }
    }
}
