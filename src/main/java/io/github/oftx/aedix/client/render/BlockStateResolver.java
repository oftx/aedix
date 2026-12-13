package io.github.oftx.aedix.client.render;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cached bridge between namespaced block state strings (e.g. {@code minecraft:oak_stairs[facing=north]})
 * and Minecraft 26.3 {@link BlockState} instances.
 */
public final class BlockStateResolver {

    private static final BlockState FALLBACK = Blocks.AIR.defaultBlockState();
    private final Map<String, BlockState> parseCache = new ConcurrentHashMap<>();

    public BlockState resolve(ClientLevel level, String stateString) {
        if (stateString == null || stateString.isBlank()) {
            return FALLBACK;
        }
        BlockState cached = parseCache.get(stateString);
        if (cached != null) {
            return cached;
        }
        try {
            BlockStateParser.BlockResult parsed = BlockStateParser.parseForBlock(
                    level.holderLookup(Registries.BLOCK),
                    stateString,
                    false
            );
            BlockState state = parsed.blockState();
            parseCache.put(stateString, state);
            return state;
        } catch (CommandSyntaxException ex) {
            parseCache.put(stateString, FALLBACK);
            return FALLBACK;
        }
    }

    public String serialize(BlockState state) {
        return BlockStateParser.serialize(state);
    }

    public void clearCache() {
        parseCache.clear();
    }
}
