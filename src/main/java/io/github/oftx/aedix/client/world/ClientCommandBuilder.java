package io.github.oftx.aedix.client.world;

import io.github.oftx.aedix.client.AedixClientMod;
import io.github.oftx.aedix.core.build.FillVolumeCoalescer;
import io.github.oftx.aedix.core.build.FillVolumeCoalescer.BuildVolume;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.world.WorldBuilder;
import io.github.oftx.aedix.world.WorldReader;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure-client {@link WorldBuilder} that coalesces contiguous identical blocks into 3D cuboids
 * (using {@link FillVolumeCoalescer}) and dispatches rate-limited {@code fill} and
 * {@code setblock} commands on client ticks with:
 * <ul>
 *   <li>Server-safe default pacing (gentler command rate, tick interval, and per-tick block budget
 *       on remote multiplayer servers to avoid spam/packet-flood/timeout disconnects)</li>
 *   <li>Live pre-dispatch identical-block skipping so blocks already matching the world never
 *       waste network packets</li>
 *   <li>Chunk-loaded and 256-char vanilla command-length safety guards</li>
 * </ul>
 */
public final class ClientCommandBuilder implements WorldBuilder {

    public static final int MIN_COMMANDS_PER_TICK = 1;
    public static final int MAX_COMMANDS_PER_TICK = 64;
    public static final int MIN_TICK_INTERVAL = 1;
    public static final int MAX_TICK_INTERVAL = 20;

    private static final int LOCAL_DEFAULT_CMDS_PER_TICK = 4;
    private static final int LOCAL_DEFAULT_TICK_INTERVAL = 1;
    private static final int LOCAL_MAX_BLOCKS_PER_TICK = 4_096;
    private static final int LOCAL_MAX_FILL_VOLUME = 8_192;

    private static final int REMOTE_DEFAULT_CMDS_PER_TICK = 2;
    private static final int REMOTE_DEFAULT_TICK_INTERVAL = 2;
    private static final int REMOTE_MAX_BLOCKS_PER_TICK = 2_048;
    private static final int REMOTE_MAX_FILL_VOLUME = 4_096;

    private static final int MAX_VANILLA_COMMAND_LENGTH = 256;
    private static final int MAX_LIVE_SKIP_VOLUME_BLOCKS = 4_096;
    private static final int MAX_LIVE_SKIP_VOLUMES_PER_TICK = 256;
    private static final int MAX_LIVE_SKIP_CHECKED_BLOCKS_PER_TICK = 8_192;

    private final WorldReader worldReader;
    private final AtomicLong jobSeq = new AtomicLong(0);
    private final Deque<BuildVolume> queue = new ArrayDeque<>();

    private String currentJobId = "";
    private JobState currentState = JobState.IDLE;
    private int totalBlocks = 0;
    private int completedBlocks = 0;
    private int failedBlocks = 0;
    private int totalCommands = 0;
    private int sentFillCommands = 0;
    private int sentSetblockCommands = 0;
    private int liveSkippedCommands = 0;
    private int liveSkippedBlocks = 0;
    private boolean customSpeedConfigured = false;
    private int commandsPerTick = LOCAL_DEFAULT_CMDS_PER_TICK;
    private int tickInterval = LOCAL_DEFAULT_TICK_INTERVAL;
    private int tickCooldown = 0;
    private String statusMessage = "No build job active";

    public ClientCommandBuilder() {
        this(null);
    }

    public ClientCommandBuilder(WorldReader worldReader) {
        this.worldReader = worldReader;
    }

    public void registerTickHandler() {
        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);
    }

    @Override
    public String backendId() {
        return "client-fill-command-queue";
    }

    @Override
    public boolean isAvailable() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null && mc.player != null && mc.getConnection() != null;
    }

    @Override
    public synchronized void setSpeed(int commandsPerTick, int tickInterval) {
        this.customSpeedConfigured = true;
        this.commandsPerTick = Math.max(MIN_COMMANDS_PER_TICK, Math.min(MAX_COMMANDS_PER_TICK, commandsPerTick));
        this.tickInterval = Math.max(MIN_TICK_INTERVAL, Math.min(MAX_TICK_INTERVAL, tickInterval));
        this.tickCooldown = Math.min(this.tickCooldown, this.tickInterval - 1);
    }

    @Override
    public synchronized int commandsPerTick() {
        return commandsPerTick;
    }

    @Override
    public synchronized int tickInterval() {
        return tickInterval;
    }

    @Override
    public synchronized BuildJobStatus submitBuild(List<BlockPlacement> placements, int ratePerTick) {
        if (!isAvailable()) {
            return new BuildJobStatus("", JobState.FAILED, 0, 0, 0, "No Minecraft world connection available");
        }
        int maxFillVol = isRemoteServer() ? REMOTE_MAX_FILL_VOLUME : LOCAL_MAX_FILL_VOLUME;
        List<BuildVolume> volumes = FillVolumeCoalescer.coalesce(placements, maxFillVol);
        return submitVolumes(volumes, placements == null ? 0 : placements.size(), ratePerTick);
    }

    @Override
    public synchronized BuildJobStatus submitVolumes(List<BuildVolume> volumes, int logicalBlockCount, int ratePerTick) {
        if (!isAvailable()) {
            return new BuildJobStatus("", JobState.FAILED, 0, 0, 0, "No Minecraft world connection available");
        }
        queue.clear();
        if (volumes != null && !volumes.isEmpty()) {
            queue.addAll(volumes);
        }

        boolean remote = isRemoteServer();
        if (ratePerTick > 0) {
            this.commandsPerTick = Math.max(MIN_COMMANDS_PER_TICK, Math.min(MAX_COMMANDS_PER_TICK, ratePerTick));
            if (!customSpeedConfigured) {
                this.tickInterval = remote ? REMOTE_DEFAULT_TICK_INTERVAL : LOCAL_DEFAULT_TICK_INTERVAL;
            }
        } else if (!customSpeedConfigured) {
            this.commandsPerTick = remote ? REMOTE_DEFAULT_CMDS_PER_TICK : LOCAL_DEFAULT_CMDS_PER_TICK;
            this.tickInterval = remote ? REMOTE_DEFAULT_TICK_INTERVAL : LOCAL_DEFAULT_TICK_INTERVAL;
        }

        int volumeBlocks = 0;
        for (BuildVolume v : queue) {
            volumeBlocks += v.blockCount();
        }
        this.currentJobId = "job-" + jobSeq.incrementAndGet();
        this.totalBlocks = Math.max(logicalBlockCount, volumeBlocks);
        this.completedBlocks = 0;
        this.failedBlocks = 0;
        this.totalCommands = queue.size();
        this.sentFillCommands = 0;
        this.sentSetblockCommands = 0;
        this.liveSkippedCommands = 0;
        this.liveSkippedBlocks = 0;
        this.tickCooldown = 0;

        if (queue.isEmpty()) {
            this.currentState = JobState.COMPLETED;
            this.statusMessage = "World already matches target blocks (0 commands needed)";
            return snapshotLocked();
        }

        long fillCount = queue.stream().filter(v -> !v.isSingleBlock()).count();
        long setCount = queue.size() - fillCount;
        this.currentState = JobState.RUNNING;
        this.statusMessage = "Queued " + totalBlocks + " blocks (" + fillCount + " fill + " + setCount
                + " setblock cmds) at " + commandsPerTick + " cmd / " + tickInterval + " tick"
                + (remote ? " [multiplayer-safe]" : "");
        return snapshotLocked();
    }

    @Override
    public synchronized BuildJobStatus cancelBuild() {
        if (currentState != JobState.RUNNING) {
            return snapshotLocked();
        }
        int remainingCmds = queue.size();
        queue.clear();
        currentState = JobState.CANCELLED;
        statusMessage = "Cancelled with " + remainingCmds + " commands remaining (" + completedBlocks + "/" + totalBlocks + " blocks sent)";
        return snapshotLocked();
    }

    @Override
    public synchronized BuildJobStatus status() {
        return snapshotLocked();
    }

    private boolean isRemoteServer() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && !mc.isLocalServer();
    }

    private void onClientTick(Minecraft mc) {
        String completedJobNotice = null;
        String errorNotice = null;

        synchronized (this) {
            if (currentState != JobState.RUNNING) {
                return;
            }
            if (mc.level == null || mc.player == null || mc.getConnection() == null) {
                queue.clear();
                currentState = JobState.FAILED;
                statusMessage = "World disconnected during build (" + completedBlocks + "/" + totalBlocks + " blocks sent)";
                return;
            }

            if (tickCooldown > 0) {
                tickCooldown--;
                return;
            }
            tickCooldown = Math.max(0, tickInterval - 1);

            ClientPacketListener connection = mc.getConnection();
            int maxBlocksBudget = isRemoteServer() ? REMOTE_MAX_BLOCKS_PER_TICK : LOCAL_MAX_BLOCKS_PER_TICK;
            int sentThisTick = 0;
            int blocksSentThisTick = 0;
            int liveSkipsThisTick = 0;
            int checkedBlocksThisTick = 0;

            while (!queue.isEmpty() && sentThisTick < commandsPerTick) {
                BuildVolume next = queue.peek();
                if (next == null) {
                    break;
                }
                int blocksInVol = next.blockCount();

                // Enforce per-tick block-volume budget after sending at least 1 command
                if (sentThisTick > 0 && blocksSentThisTick + blocksInVol > maxBlocksBudget) {
                    break;
                }

                // Live pre-dispatch check: skip volumes in unloaded chunks or already matching the world
                if (worldReader != null) {
                    if (!isVolumeChunkLoaded(next)) {
                        queue.poll();
                        failedBlocks += blocksInVol;
                        AedixClientMod.LOGGER.warn("Skipped build volume {}..{} in unloaded chunk", next.min(), next.max());
                        continue;
                    }
                    if (blocksInVol <= MAX_LIVE_SKIP_VOLUME_BLOCKS
                            && liveSkipsThisTick < MAX_LIVE_SKIP_VOLUMES_PER_TICK
                            && checkedBlocksThisTick + blocksInVol <= MAX_LIVE_SKIP_CHECKED_BLOCKS_PER_TICK) {
                        checkedBlocksThisTick += blocksInVol;
                        if (isVolumeAlreadyMatching(next)) {
                            queue.poll();
                            completedBlocks += blocksInVol;
                            liveSkippedCommands++;
                            liveSkippedBlocks += blocksInVol;
                            liveSkipsThisTick++;
                            continue;
                        }
                    }
                }

                BuildVolume vol = queue.poll();
                if (vol == null) {
                    break;
                }
                String cmd = vol.toVanillaCommand();
                if (cmd.length() > MAX_VANILLA_COMMAND_LENGTH) {
                    failedBlocks += blocksInVol;
                    AedixClientMod.LOGGER.warn("Skipped overlong build command ({} chars > {}): {}",
                            cmd.length(), MAX_VANILLA_COMMAND_LENGTH, cmd);
                    continue;
                }
                try {
                    connection.sendCommand(cmd);
                    completedBlocks += blocksInVol;
                    sentThisTick++;
                    blocksSentThisTick += blocksInVol;
                    if (vol.isSingleBlock()) {
                        sentSetblockCommands++;
                    } else {
                        sentFillCommands++;
                    }
                } catch (RuntimeException ex) {
                    failedBlocks += blocksInVol;
                    AedixClientMod.LOGGER.warn("Failed to dispatch build command '{}': {}", cmd, ex.getMessage());
                }
            }

            if (queue.isEmpty()) {
                currentState = failedBlocks == totalBlocks && totalBlocks > 0 ? JobState.FAILED : JobState.COMPLETED;
                String skipNote = liveSkippedCommands > 0
                        ? ", " + liveSkippedCommands + " skipped (" + liveSkippedBlocks + " identical blocks)"
                        : "";
                statusMessage = "Completed " + completedBlocks + "/" + totalBlocks + " blocks ("
                        + sentFillCommands + " fill + " + sentSetblockCommands + " setblock cmds"
                        + skipNote
                        + (failedBlocks > 0 ? ", " + failedBlocks + " failed)" : ")");
                if (currentState == JobState.COMPLETED) {
                    completedJobNotice = "[Aedix Build] Finished " + currentJobId + ": "
                            + completedBlocks + " blocks (" + sentFillCommands + " fill + "
                            + sentSetblockCommands + " setblock cmds" + skipNote + ").";
                } else {
                    errorNotice = "[Aedix Build] Job " + currentJobId + " failed (" + failedBlocks + " block errors).";
                }
            } else {
                statusMessage = "Running " + completedBlocks + "/" + totalBlocks + " blocks ("
                        + (sentFillCommands + sentSetblockCommands + liveSkippedCommands) + "/" + totalCommands + " cmds, "
                        + commandsPerTick + " cmd/" + tickInterval + "t"
                        + (liveSkippedCommands > 0 ? ", " + liveSkippedCommands + " live-skipped" : "") + ")";
            }
        }

        if (mc.player != null) {
            if (completedJobNotice != null) {
                mc.player.sendSystemMessage(
                        Component.literal(completedJobNotice).withStyle(ChatFormatting.GREEN));
            } else if (errorNotice != null) {
                mc.player.sendSystemMessage(
                        Component.literal(errorNotice).withStyle(ChatFormatting.RED));
            }
        }
    }

    private boolean isVolumeChunkLoaded(BuildVolume vol) {
        int minCx = vol.min().x() >> 4;
        int maxCx = vol.max().x() >> 4;
        int minCz = vol.min().z() >> 4;
        int maxCz = vol.max().z() >> 4;
        int sampleY = vol.min().y();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!worldReader.isChunkLoaded(new BlockCoord(cx << 4, sampleY, cz << 4))) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean isVolumeAlreadyMatching(BuildVolume vol) {
        String target = vol.blockState();
        for (int y = vol.min().y(); y <= vol.max().y(); y++) {
            for (int z = vol.min().z(); z <= vol.max().z(); z++) {
                for (int x = vol.min().x(); x <= vol.max().x(); x++) {
                    if (!worldReader.matchesBlockState(new BlockCoord(x, y, z), target)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private BuildJobStatus snapshotLocked() {
        return new BuildJobStatus(currentJobId, currentState, totalBlocks, completedBlocks, failedBlocks, statusMessage);
    }
}
