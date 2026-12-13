package io.github.oftx.aedix.core.export;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.*;

class LitematicWriterTest {

    @Test
    void bitPackingRoundTripsAcross64BitBoundaries() {
        // Test 5-bit entries (17..31 palette entries) spanning across multiple 64-bit longs
        int sizeX = 5, sizeY = 3, sizeZ = 4; // 60 blocks -> 300 bits -> 5 longs
        Map<String, Integer> palette = new LinkedHashMap<>();
        palette.put("minecraft:air", 0);
        for (int i = 1; i <= 20; i++) {
            palette.put("minecraft:block_" + i, i);
        }

        Map<BlockCoord, String> blocks = new LinkedHashMap<>();
        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    int val = ((x + y * 3 + z * 5) % 20) + 1;
                    blocks.put(new BlockCoord(x, y, z), "minecraft:block_" + val);
                }
            }
        }

        int bits = Math.max(2, Integer.SIZE - Integer.numberOfLeadingZeros(palette.size() - 1));
        assertEquals(5, bits);

        long[] packed = LitematicWriter.packBlockStates(sizeX, sizeY, sizeZ, 0, 0, 0, blocks, palette, bits);
        assertEquals(5, packed.length);

        long layerSize = (long) sizeX * sizeZ;
        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    long idx = y * layerSize + (long) z * sizeX + x;
                    int expected = ((x + y * 3 + z * 5) % 20) + 1;
                    assertEquals(expected, LitematicWriter.getPackedEntry(packed, idx, bits));
                }
            }
        }
    }

    @Test
    void writesValidGzippedLitematicWithPropertiesAndTightBounds(@TempDir Path tempDir) throws Exception {
        RegionBox sel = RegionBox.fromCorners(new BlockCoord(0, 0, 0), new BlockCoord(9, 9, 9));
        Map<BlockCoord, String> blocks = new LinkedHashMap<>();
        blocks.put(new BlockCoord(2, 1, 3), "minecraft:stone_bricks");
        blocks.put(new BlockCoord(3, 1, 3), "minecraft:oak_stairs[facing=east,half=bottom]");
        blocks.put(new BlockCoord(3, 2, 4), "minecraft:lantern[hanging=true]");

        LitematicWriter.ExportResult res = LitematicWriter.writeToFile(
                tempDir,
                "my test cabin",
                "Tester",
                "Phase 3 export check",
                sel,
                blocks,
                true,
                4325
        );

        assertEquals("my_test_cabin.litematic", res.fileName());
        assertTrue(Files.exists(res.filePath()));
        assertEquals(2, res.sizeX()); // x=2..3
        assertEquals(2, res.sizeY()); // y=1..2
        assertEquals(2, res.sizeZ()); // z=3..4
        assertEquals(3, res.totalBlocks());
        assertEquals(4, res.paletteSize()); // air + 3 states

        byte[] rawBytes = Files.readAllBytes(res.filePath());
        // Verify GZIP magic header (0x1f 0x8b)
        assertEquals((byte) 0x1f, rawBytes[0]);
        assertEquals((byte) 0x8b, rawBytes[1]);

        byte[] uncompressed;
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(rawBytes))) {
            uncompressed = gis.readAllBytes();
        }

        // Verify root compound header and expected NBT keys + block state properties are present
        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(uncompressed));
        assertEquals(NbtWriter.TAG_COMPOUND, dis.readByte());
        assertEquals(0, dis.readShort()); // empty root name

        String latin = new String(uncompressed, StandardCharsets.ISO_8859_1);
        assertTrue(latin.contains("MinecraftDataVersion"));
        assertTrue(latin.contains("BlockStatePalette"));
        assertTrue(latin.contains("BlockStates"));
        assertTrue(latin.contains("minecraft:oak_stairs"));
        assertTrue(latin.contains("Properties"));
        assertTrue(latin.contains("facing"));
        assertTrue(latin.contains("east"));
    }
}
