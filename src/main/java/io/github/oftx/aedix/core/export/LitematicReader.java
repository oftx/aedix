package io.github.oftx.aedix.core.export;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.export.NbtReader.NbtCompound;
import io.github.oftx.aedix.core.model.BlockCoord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Clean-room, zero-dependency Litematica {@code .litematic} schematic reader.
 * Supports single and multi-region schematics, signed negative region sizes,
 * canonical block-state reconstruction, and bit-packed 64-bit long array decoding.
 */
public final class LitematicReader {

    public static final int MAX_IMPORT_BLOCKS = 250_000;

    private LitematicReader() {
    }

    public record ImportData(
            Path filePath,
            String fileName,
            String name,
            String author,
            String description,
            int formatVersion,
            int regionCount,
            int sizeX,
            int sizeY,
            int sizeZ,
            int totalBlocks,
            int paletteSize,
            Map<BlockCoord, String> blocks
    ) {}

    public static ImportData readFromSchematicsDir(Path schematicsDir, String rawName, BlockCoord offset) throws IOException {
        Path resolved = resolveSchematicPath(schematicsDir, rawName);
        return readFromFile(resolved, offset);
    }

    public static ImportData readFromFile(Path filePath, BlockCoord offset) throws IOException {
        if (filePath == null || !Files.isRegularFile(filePath)) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "Schematic file not found: " + (filePath == null ? "null" : filePath.getFileName()));
        }
        byte[] raw = Files.readAllBytes(filePath);
        NbtCompound root = NbtReader.readRootCompound(raw);

        int version = root.getInt("Version", 0);
        NbtCompound metadata = root.getCompound("Metadata");
        String displayName = metadata != null ? metadata.getString("Name", stripSuffix(filePath.getFileName().toString()))
                : stripSuffix(filePath.getFileName().toString());
        String author = metadata != null ? metadata.getString("Author", "") : "";
        String description = metadata != null ? metadata.getString("Description", "") : "";

        NbtCompound regions = root.getCompound("Regions");
        if (regions == null || regions.entries().isEmpty()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "Schematic '" + filePath.getFileName() + "' contains no Regions");
        }

        Map<BlockCoord, String> rawBlocks = new LinkedHashMap<>();
        int regionCount = 0;

        for (Map.Entry<String, Object> entry : regions.entries().entrySet()) {
            if (!(entry.getValue() instanceof NbtCompound region)) {
                continue;
            }
            regionCount++;
            decodeRegion(region, rawBlocks);
        }

        if (rawBlocks.isEmpty()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "Schematic '" + filePath.getFileName() + "' contains no non-air blocks");
        }

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockCoord c : rawBlocks.keySet()) {
            minX = Math.min(minX, c.x()); maxX = Math.max(maxX, c.x());
            minY = Math.min(minY, c.y()); maxY = Math.max(maxY, c.y());
            minZ = Math.min(minZ, c.z()); maxZ = Math.max(maxZ, c.z());
        }

        int offX = offset == null ? 0 : offset.x();
        int offY = offset == null ? 0 : offset.y();
        int offZ = offset == null ? 0 : offset.z();

        Map<BlockCoord, String> normalized = new LinkedHashMap<>(rawBlocks.size());
        Map<String, Integer> uniquePalette = new LinkedHashMap<>();
        for (Map.Entry<BlockCoord, String> e : rawBlocks.entrySet()) {
            BlockCoord c = e.getKey();
            BlockCoord shifted = new BlockCoord(
                    c.x() - minX + offX,
                    c.y() - minY + offY,
                    c.z() - minZ + offZ
            );
            normalized.put(shifted, e.getValue());
            uniquePalette.putIfAbsent(e.getValue(), uniquePalette.size());
        }

        int sizeX = maxX - minX + 1;
        int sizeY = maxY - minY + 1;
        int sizeZ = maxZ - minZ + 1;

        return new ImportData(
                filePath,
                filePath.getFileName().toString(),
                displayName,
                author,
                description,
                version,
                regionCount,
                sizeX,
                sizeY,
                sizeZ,
                normalized.size(),
                uniquePalette.size(),
                Collections.unmodifiableMap(normalized)
        );
    }

    private static void decodeRegion(NbtCompound region, Map<BlockCoord, String> outBlocks) {
        NbtCompound posTag = region.getCompound("Position");
        NbtCompound sizeTag = region.getCompound("Size");
        if (sizeTag == null) {
            return;
        }
        int posX = posTag != null ? posTag.getInt("x", 0) : 0;
        int posY = posTag != null ? posTag.getInt("y", 0) : 0;
        int posZ = posTag != null ? posTag.getInt("z", 0) : 0;

        int rawSizeX = sizeTag.getInt("x", 0);
        int rawSizeY = sizeTag.getInt("y", 0);
        int rawSizeZ = sizeTag.getInt("z", 0);

        int sizeX = Math.abs(rawSizeX);
        int sizeY = Math.abs(rawSizeY);
        int sizeZ = Math.abs(rawSizeZ);
        if (sizeX == 0 || sizeY == 0 || sizeZ == 0) {
            return;
        }

        // Per Litematica spec, negative size extends in the negative direction from Position
        int baseX = rawSizeX < 0 ? posX + rawSizeX + 1 : posX;
        int baseY = rawSizeY < 0 ? posY + rawSizeY + 1 : posY;
        int baseZ = rawSizeZ < 0 ? posZ + rawSizeZ + 1 : posZ;

        List<Object> paletteList = region.getList("BlockStatePalette");
        if (paletteList.isEmpty()) {
            return;
        }
        List<String> palette = new ArrayList<>(paletteList.size());
        for (Object item : paletteList) {
            if (item instanceof NbtCompound entry) {
                palette.add(parsePaletteEntry(entry));
            } else {
                palette.add("minecraft:air");
            }
        }

        long[] packed = region.getLongArray("BlockStates");
        if (packed.length == 0) {
            return;
        }

        int bitsPerEntry = Math.max(2, Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(1, palette.size() - 1)));
        long layerSize = (long) sizeX * (long) sizeZ;
        long totalBitsNeeded = (long) sizeX * (long) sizeY * (long) sizeZ * bitsPerEntry;
        int minLongs = (int) ((totalBitsNeeded + 63L) / 64L);
        if (packed.length < minLongs) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "Truncated BlockStates array: expected at least " + minLongs + " longs, found " + packed.length);
        }

        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    long index = (y * layerSize) + (long) z * sizeX + x;
                    int paletteIdx = LitematicWriter.getPackedEntry(packed, index, bitsPerEntry);
                    if (paletteIdx < 0 || paletteIdx >= palette.size()) {
                        continue;
                    }
                    String state = palette.get(paletteIdx);
                    if (isAir(state)) {
                        continue;
                    }
                    if (outBlocks.size() >= MAX_IMPORT_BLOCKS) {
                        throw new AedixException(ErrorCode.OUT_OF_BOUNDS,
                                "Schematic exceeds safety import limit of " + MAX_IMPORT_BLOCKS + " non-air blocks");
                    }
                    outBlocks.put(new BlockCoord(baseX + x, baseY + y, baseZ + z), state);
                }
            }
        }
    }

    private static String parsePaletteEntry(NbtCompound entry) {
        String name = entry.getString("Name", "minecraft:air").trim();
        if (name.isEmpty()) {
            return "minecraft:air";
        }
        NbtCompound props = entry.getCompound("Properties");
        if (props == null || props.entries().isEmpty()) {
            return name;
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, Object> e : props.entries().entrySet()) {
            if (e.getValue() != null) {
                sorted.put(e.getKey().trim(), String.valueOf(e.getValue()).trim());
            }
        }
        if (sorted.isEmpty()) {
            return name;
        }
        StringBuilder sb = new StringBuilder(name).append('[');
        boolean first = true;
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
            first = false;
        }
        sb.append(']');
        return sb.toString();
    }

    public static Path resolveSchematicPath(Path schematicsDir, String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Schematic name cannot be empty");
        }
        String trimmed = rawName.trim();
        if (trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\")) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Invalid schematic filename: " + rawName);
        }
        String fileName = trimmed.endsWith(".litematic") ? trimmed : trimmed + ".litematic";
        Path base = schematicsDir.toAbsolutePath().normalize();
        Path target = base.resolve(fileName).normalize();
        if (!target.startsWith(base)) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Schematic path escapes schematics directory");
        }
        return target;
    }

    private static String stripSuffix(String fileName) {
        return fileName.endsWith(".litematic")
                ? fileName.substring(0, fileName.length() - ".litematic".length())
                : fileName;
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
