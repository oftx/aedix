package io.github.oftx.aedix.client.world;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oftx.aedix.core.build.BlockStateMatcher;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.world.WorldReader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure client-side {@link WorldReader} backed by {@link ClientLevel}.
 * Must be invoked on the Minecraft client main thread.
 */
public final class ClientWorldReader implements WorldReader {

    private static final int MAX_PARSE_CACHE = 4_096;

    private record ParsedTarget(BlockState state, Set<Property<?>> specifiedProperties, boolean isAirTarget) {}

    private final Map<String, Optional<ParsedTarget>> parseCache = new ConcurrentHashMap<>();

    @Override
    public boolean isWorldLoaded() {
        return Minecraft.getInstance().level != null;
    }

    @Override
    public String currentDimensionId() {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return "";
        }
        return level.dimension().identifier().toString();
    }

    @Override
    public int minBuildY() {
        ClientLevel level = Minecraft.getInstance().level;
        return level == null ? -64 : level.getMinY();
    }

    @Override
    public int maxBuildY() {
        ClientLevel level = Minecraft.getInstance().level;
        return level == null ? 319 : level.getMaxY();
    }

    @Override
    public boolean isChunkLoaded(BlockCoord coord) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return false;
        }
        if (coord.y() < level.getMinY() || coord.y() > level.getMaxY()) {
            return false;
        }
        return level.hasChunkAt(new BlockPos(coord.x(), coord.y(), coord.z()));
    }

    @Override
    public String getBlockId(BlockCoord coord) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return "minecraft:air";
        }
        BlockState state = level.getBlockState(new BlockPos(coord.x(), coord.y(), coord.z()));
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    @Override
    public String getBlockStateString(BlockCoord coord) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return "minecraft:air";
        }
        BlockState state = level.getBlockState(new BlockPos(coord.x(), coord.y(), coord.z()));
        return BlockStateParser.serialize(state);
    }

    @Override
    public boolean matchesBlockState(BlockCoord coord, String targetState) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || targetState == null || targetState.isBlank()) {
            return false;
        }
        BlockPos pos = new BlockPos(coord.x(), coord.y(), coord.z());
        if (coord.y() < level.getMinY() || coord.y() > level.getMaxY() || !level.hasChunkAt(pos)) {
            return false;
        }

        BlockState current = level.getBlockState(pos);
        Optional<ParsedTarget> parsedOpt = resolveTarget(level, targetState);
        if (parsedOpt.isEmpty()) {
            return BlockStateMatcher.matchesNormalized(BlockStateParser.serialize(current), targetState);
        }

        ParsedTarget parsed = parsedOpt.get();
        if (parsed.isAirTarget()) {
            return current.isAir() && !current.is(Blocks.VOID_AIR);
        }

        BlockState expected = parsed.state();
        if (current.getBlock() != expected.getBlock()) {
            return false;
        }
        if (current.equals(expected)) {
            return true;
        }

        Block block = expected.getBlock();
        Set<Property<?>> specified = parsed.specifiedProperties();
        for (Property<?> prop : expected.getProperties()) {
            if (current.getValue(prop).equals(expected.getValue(prop))) {
                continue;
            }
            if (specified.contains(prop)) {
                return false;
            }
            if (isAutoComputedNeighborProperty(block, prop)) {
                continue;
            }
            return false;
        }
        return true;
    }

    private Optional<ParsedTarget> resolveTarget(ClientLevel level, String targetState) {
        String key = targetState.trim();
        Optional<ParsedTarget> cached = parseCache.get(key);
        if (cached != null) {
            return cached;
        }
        if (parseCache.size() >= MAX_PARSE_CACHE) {
            parseCache.clear();
        }
        Optional<ParsedTarget> computed;
        try {
            BlockStateParser.BlockResult result = BlockStateParser.parseForBlock(
                    level.holderLookup(Registries.BLOCK),
                    key,
                    false
            );
            BlockState st = result.blockState();
            boolean isAir = st.is(Blocks.AIR) || st.is(Blocks.CAVE_AIR);
            computed = Optional.of(new ParsedTarget(st, Set.copyOf(result.properties().keySet()), isAir));
        } catch (CommandSyntaxException ex) {
            computed = Optional.empty();
        }
        parseCache.put(key, computed);
        return computed;
    }

    private static boolean isAutoComputedNeighborProperty(Block block, Property<?> prop) {
        if (block instanceof LeavesBlock && prop == BlockStateProperties.DISTANCE) {
            return true;
        }
        if (block instanceof StairBlock && prop == BlockStateProperties.STAIRS_SHAPE) {
            return true;
        }
        if ((block instanceof CrossCollisionBlock || block instanceof WallBlock)
                && (prop == BlockStateProperties.NORTH
                || prop == BlockStateProperties.SOUTH
                || prop == BlockStateProperties.EAST
                || prop == BlockStateProperties.WEST
                || prop == BlockStateProperties.UP)) {
            return true;
        }
        return false;
    }

    @Override
    public Optional<BlockCoord> playerPosition() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return Optional.empty();
        }
        BlockPos pos = player.blockPosition();
        return Optional.of(new BlockCoord(pos.getX(), pos.getY(), pos.getZ()));
    }

    @Override
    public String playerFacing() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return "south";
        }
        return player.getDirection().getName();
    }

    @Override
    public Optional<BlockCoord> targetBlock(double maxDistance) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null) {
            return Optional.empty();
        }
        HitResult hit = player.pick(Math.max(4.0, Math.min(128.0, maxDistance)), 0.0f, false);
        if (hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = blockHit.getBlockPos();
            return Optional.of(new BlockCoord(pos.getX(), pos.getY(), pos.getZ()));
        }
        return Optional.empty();
    }

    @Override
    public boolean isKnownBlockId(String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return false;
        }
        Identifier id = Identifier.tryParse(blockId.trim());
        return id != null && BuiltInRegistries.BLOCK.containsKey(id);
    }
}
