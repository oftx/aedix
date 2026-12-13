package io.github.oftx.aedix.core.export;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;

/**
 * Minimal, zero-dependency big-endian NBT binary writer for clean-room {@code .litematic} export.
 */
public final class NbtWriter {

    public static final byte TAG_END = 0;
    public static final byte TAG_INT = 3;
    public static final byte TAG_LONG = 4;
    public static final byte TAG_STRING = 8;
    public static final byte TAG_LIST = 9;
    public static final byte TAG_COMPOUND = 10;
    public static final byte TAG_LONG_ARRAY = 12;

    private final DataOutputStream out;

    public NbtWriter(DataOutputStream out) {
        this.out = out;
    }

    public static byte[] writeGzippedRootCompound(NbtCallback body) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(4096);
        try (GZIPOutputStream gzip = new GZIPOutputStream(baos);
             DataOutputStream dos = new DataOutputStream(gzip)) {
            NbtWriter writer = new NbtWriter(dos);
            writer.beginCompound("");
            body.write(writer);
            writer.endCompound();
            dos.flush();
        }
        return baos.toByteArray();
    }

    public void beginCompound(String name) throws IOException {
        out.writeByte(TAG_COMPOUND);
        writeUtf(name);
    }

    public void endCompound() throws IOException {
        out.writeByte(TAG_END);
    }

    public void writeInt(String name, int value) throws IOException {
        out.writeByte(TAG_INT);
        writeUtf(name);
        out.writeInt(value);
    }

    public void writeLong(String name, long value) throws IOException {
        out.writeByte(TAG_LONG);
        writeUtf(name);
        out.writeLong(value);
    }

    public void writeString(String name, String value) throws IOException {
        out.writeByte(TAG_STRING);
        writeUtf(name);
        writeUtf(value == null ? "" : value);
    }

    public void writeLongArray(String name, long[] values) throws IOException {
        out.writeByte(TAG_LONG_ARRAY);
        writeUtf(name);
        out.writeInt(values.length);
        for (long v : values) {
            out.writeLong(v);
        }
    }

    public void beginList(String name, byte elementType, int length) throws IOException {
        out.writeByte(TAG_LIST);
        writeUtf(name);
        out.writeByte(elementType);
        out.writeInt(length);
    }

    public void writeEmptyList(String name) throws IOException {
        beginList(name, TAG_COMPOUND, 0);
    }

    private void writeUtf(String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.writeShort(bytes.length);
        out.write(bytes);
    }

    @FunctionalInterface
    public interface NbtCallback {
        void write(NbtWriter writer) throws IOException;
    }
}
