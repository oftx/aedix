package io.github.oftx.aedix.core.export;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Clean-room, zero-dependency Litematica v6 {@code .litematic} schematic exporter.
 * Encodes block states, properties, metadata, and tightly bit-packed 64-bit long arrays.
 */
public final class LitematicWriter {

    public static final int FORMAT_VERSION = 6;
    public static final int FORMAT_SUB_VERSION = 1;
    public static final int DEFAULT_DATA_VERSION = 4325;

    private LitematicWriter() {
    }

    public record ExportResult(
            Path filePath,
            String fileName,
            long sizeBytes,
            int sizeX,
            int sizeY,
            int sizeZ,
            int totalBlocks,
            int paletteSize
    ) {}

    public static ExportResult writeToFile(
            Path schematicsDir,
            String rawName,
            String author,
            String description,
            RegionBox selectionRegion,
            Map<BlockCoord, String> localBlocks,
            boolean tightBounds,
            int minecraftDataVersion
    ) throws IOException {
        if (localBlocks == null || localBlocks.isEmpty()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "VoxelScene has no committed blocks to export");
        }

        String safeBase = sanitizeFileName(rawName);
        String fileName = safeBase.endsWith(".litematic") ? safeBase : safeBase + ".litematic";
        String displayName = safeBase.endsWith(".litematic")
                ? safeBase.substring(0, safeBase.length() - ".litematic".length())
                : safeBase;

        int minX, minY, minZ, sizeX, sizeY, sizeZ;
        if (tightBounds) {
            minX = Integer.MAX_VALUE;
            minY = Integer.MAX_VALUE;
            minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int maxY = Integer.MIN_VALUE;
            int maxZ = Integer.MIN_VALUE;
            for (BlockCoord c : localBlocks.keySet()) {
                minX = Math.min(minX, c.x());
                minY = Math.min(minY, c.y());
                minZ = Math.min(minZ, c.z());
                maxX = Math.max(maxX, c.x());
                maxY = Math.max(maxY, c.y());
                maxZ = Math.max(maxZ, c.z());
            }
            sizeX = maxX - minX + 1;
            sizeY = maxY - minY + 1;
            sizeZ = maxZ - minZ + 1;
        } else {
            minX = 0;
            minY = 0;
            minZ = 0;
            sizeX = selectionRegion.sizeX();
            sizeY = selectionRegion.sizeY();
            sizeZ = selectionRegion.sizeZ();
        }

        // Build palette with index 0 always reserved for minecraft:air
        List<String> palette = new ArrayList<>();
        Map<String, Integer> paletteIndex = new LinkedHashMap<>();
        palette.add("minecraft:air");
        paletteIndex.put("minecraft:air", 0);

        int nonAirCount = 0;
        for (String state : localBlocks.values()) {
            if (!isAir(state)) {
                nonAirCount++;
            }
            paletteIndex.computeIfAbsent(state, s -> {
                int idx = palette.size();
                palette.add(s);
                return idx;
            });
        }

        long volume = (long) sizeX * (long) sizeY * (long) sizeZ;
        int bitsPerEntry = Math.max(2, Integer.SIZE - Integer.numberOfLeadingZeros(palette.size() - 1));
        long[] packed = packBlockStates(sizeX, sizeY, sizeZ, minX, minY, minZ, localBlocks, paletteIndex, bitsPerEntry);

        long now = System.currentTimeMillis();
        String safeAuthor = (author == null || author.isBlank()) ? "Aedix" : author.trim();
        String safeDesc = description == null ? "" : description.trim();
        int dataVer = minecraftDataVersion > 0 ? minecraftDataVersion : DEFAULT_DATA_VERSION;
        int finalTotalBlocks = nonAirCount;

        byte[] gzipped = NbtWriter.writeGzippedRootCompound(w -> {
            w.writeInt("Version", FORMAT_VERSION);
            w.writeInt("SubVersion", FORMAT_SUB_VERSION);
            w.writeInt("MinecraftDataVersion", dataVer);

            w.beginCompound("Metadata");
            w.writeString("Name", displayName);
            w.writeString("Author", safeAuthor);
            w.writeString("Description", safeDesc);
            w.writeLong("TimeCreated", now);
            w.writeLong("TimeModified", now);
            w.writeInt("RegionCount", 1);
            w.writeInt("TotalBlocks", finalTotalBlocks);
            w.writeInt("TotalVolume", (int) Math.min(Integer.MAX_VALUE, volume));
            w.beginCompound("EnclosingSize");
            w.writeInt("x", sizeX);
            w.writeInt("y", sizeY);
            w.writeInt("z", sizeZ);
            w.endCompound();
            w.endCompound();

            w.beginCompound("Regions");
            w.beginCompound("Main");

            w.beginCompound("Position");
            w.writeInt("x", 0);
            w.writeInt("y", 0);
            w.writeInt("z", 0);
            w.endCompound();

            w.beginCompound("Size");
            w.writeInt("x", sizeX);
            w.writeInt("y", sizeY);
            w.writeInt("z", sizeZ);
            w.endCompound();

            w.beginList("BlockStatePalette", NbtWriter.TAG_COMPOUND, palette.size());
            for (String stateStr : palette) {
                writePaletteEntry(w, stateStr);
            }

            w.writeLongArray("BlockStates", packed);
            w.writeEmptyList("Entities");
            w.writeEmptyList("TileEntities");
            w.writeEmptyList("PendingBlockTicks");
            w.writeEmptyList("PendingFluidTicks");

            w.endCompound(); // Main
            w.endCompound(); // Regions
        });

        Files.createDirectories(schematicsDir);
        Path target = schematicsDir.resolve(fileName);
        Files.write(target, gzipped);

        return new ExportResult(target, fileName, gzipped.length, sizeX, sizeY, sizeZ, finalTotalBlocks, palette.size());
    }

    /**
     * Packs palette indices into Litematica's tightly bit-packed 64-bit long array
     * using {@code index = (y * sizeZ + z) * sizeX + x} order.
     */
    public static long[] packBlockStates(
            int sizeX,
            int sizeY,
            int sizeZ,
            int offsetX,
            int offsetY,
            int offsetZ,
            Map<BlockCoord, String> localBlocks,
            Map<String, Integer> paletteIndex,
            int bitsPerEntry
    ) {
        long volume = (long) sizeX * (long) sizeY * (long) sizeZ;
        long totalBits = volume * bitsPerEntry;
        int longCount = (int) ((totalBits + 63L) / 64L);
        long[] array = new long[Math.max(1, longCount)];
        long mask = (1L << bitsPerEntry) - 1L;
        long layerSize = (long) sizeX * (long) sizeZ;

        for (Map.Entry<BlockCoord, String> entry : localBlocks.entrySet()) {
            BlockCoord c = entry.getKey();
            int x = c.x() - offsetX;
            int y = c.y() - offsetY;
            int z = c.z() - offsetZ;
            if (x < 0 || x >= sizeX || y < 0 || y >= sizeY || z < 0 || z >= sizeZ) {
                continue;
            }
            int value = paletteIndex.getOrDefault(entry.getValue(), 0);
            if (value == 0) {
                continue;
            }
            long index = (y * layerSize) + (long) z * sizeX + x;
            setPackedEntry(array, index, bitsPerEntry, mask, value);
        }
        return array;
    }

    public static void setPackedEntry(long[] array, long index, int bitsPerEntry, long mask, int value) {
        long bitOffset = index * bitsPerEntry;
        int startLong = (int) (bitOffset >>> 6);
        int endLong = (int) (((index + 1L) * bitsPerEntry - 1L) >>> 6);
        int bitInLong = (int) (bitOffset & 63L);
        long masked = value & mask;

        array[startLong] = (array[startLong] & ~(mask << bitInLong)) | (masked << bitInLong);
        if (startLong != endLong) {
            int bitsWritten = 64 - bitInLong;
            int remaining = bitsPerEntry - bitsWritten;
            array[endLong] = ((array[endLong] >>> remaining) << remaining) | (masked >>> bitsWritten);
        }
    }

    public static int getPackedEntry(long[] array, long index, int bitsPerEntry) {
        long mask = (1L << bitsPerEntry) - 1L;
        long bitOffset = index * bitsPerEntry;
        int startLong = (int) (bitOffset >>> 6);
        int endLong = (int) (((index + 1L) * bitsPerEntry - 1L) >>> 6);
        int bitInLong = (int) (bitOffset & 63L);

        if (startLong == endLong) {
            return (int) ((array[startLong] >>> bitInLong) & mask);
        }
        int bitsInStart = 64 - bitInLong;
        return (int) (((array[startLong] >>> bitInLong) | (array[endLong] << bitsInStart)) & mask);
    }

    private static void writePaletteEntry(NbtWriter w, String stateStr) throws IOException {
        int bracket = stateStr.indexOf('[');
        if (bracket < 0) {
            w.writeString("Name", stateStr);
            w.endCompound();
            return;
        }
        String name = stateStr.substring(0, bracket);
        String propsPart = stateStr.substring(bracket + 1, stateStr.length() - 1);
        w.writeString("Name", name);
        if (!propsPart.isBlank()) {
            w.beginCompound("Properties");
            for (String pair : propsPart.split(",")) {
                int eq = pair.indexOf('=');
                if (eq > 0 && eq < pair.length() - 1) {
                    w.writeString(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                }
            }
            w.endCompound();
        }
        w.endCompound();
    }

    public static String sanitizeFileName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Schematic name cannot be empty");
        }
        String clean = rawName.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
        while (clean.startsWith(".")) {
            clean = clean.substring(1);
        }
        if (clean.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Invalid schematic name: " + rawName);
        }
        return clean;
    }

    private static boolean isAir(String state) {
        if (state == null || state.isBlank()) {
            return true;
        }
        int bracket = state.indexOf('[');
        String base = bracket >= 0 ? state.substring(0, bracket) : state;
        return "minecraft:air".equals(base)
                || "minecraft:cave_air".equals(base)
                || "minecraft:void_air".equals(base);
    }
}
