package io.github.oftx.aedix.core.eval;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.services.ServicesKeySet;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.world.WorldReader;
import net.minecraft.CrashReport;
import net.minecraft.SharedConstants;
import net.minecraft.SystemReport;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gizmos.GizmoCollector;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.Services;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.WorldStem;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.LoggingLevelLoadListener;
import net.minecraft.server.notifications.EmptyNotificationService;
import net.minecraft.server.notifications.NotificationManager;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.players.ProfileResolver;
import net.minecraft.server.players.UserNameToIdResolver;
import net.minecraft.tags.StructureTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.debugchart.LocalSampleLogger;
import net.minecraft.util.debugchart.SampleLogger;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.storage.LevelDataAndDimensions;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.PrimaryLevelData;

import java.io.IOException;
import java.net.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Pure headless Minecraft 26.3 vanilla world generator backed by Mojang's own server worldgen classes.
 * Generates genuine 26.3 Overworld, Nether, and End terrain, biomes, rivers, oceans, caves, cliffs,
 * and vanilla structures from any seed without launching the Minecraft client or initializing OpenGL/GLFW.
 */
public final class HeadlessMinecraft26World implements WorldReader, AutoCloseable {

    private static final AtomicBoolean BOOTSTRAPPED = new AtomicBoolean(false);
    private static final FeatureFlagSet VANILLA_FEATURES = FeatureFlags.REGISTRY.allFlags()
            .subtract(FeatureFlagSet.of(FeatureFlags.REDSTONE_EXPERIMENTS, FeatureFlags.MINECART_IMPROVEMENTS));
    private static final Services NO_SERVICES = new Services(
            null,
            ServicesKeySet.EMPTY,
            null,
            new NoopUserNameToIdResolver(),
            new NoopProfileResolver()
    );

    private final long seed;
    private final Path tempRoot;
    private final LevelStorageSource.LevelStorageAccess storageAccess;
    private final HeadlessWorldServer server;
    private final DimensionView overworldView;
    private final ConcurrentHashMap<ResourceKey<Level>, DimensionView> dimensionViews = new ConcurrentHashMap<>();
    private volatile boolean closed = false;

    private HeadlessMinecraft26World(
            long seed,
            Path tempRoot,
            LevelStorageSource.LevelStorageAccess storageAccess,
            HeadlessWorldServer server,
            ServerLevel overworld
    ) {
        this.seed = seed;
        this.tempRoot = tempRoot;
        this.storageAccess = storageAccess;
        this.server = server;
        this.overworldView = new DimensionView(overworld);
        this.dimensionViews.put(Level.OVERWORLD, this.overworldView);
    }

    public static HeadlessMinecraft26World create(long seed) {
        return create(seed, true);
    }

    public static HeadlessMinecraft26World create(long seed, boolean generateStructures) {
        ensureBootstrapped();
        try {
            Path tempRoot = Files.createTempDirectory("aedix-mc26-world-");
            LevelStorageSource storageSource = LevelStorageSource.createDefault(tempRoot);
            LevelStorageSource.LevelStorageAccess storageAccess = storageSource.createAccess("world");

            PackRepository packRepository = ServerPacksSource.createVanillaTrustedRepository();
            packRepository.reload();
            List<String> enabledPacks = new ArrayList<>(packRepository.getAvailableIds());
            enabledPacks.remove("vanilla");
            enabledPacks.addFirst("vanilla");

            WorldDataConfiguration dataConfig = new WorldDataConfiguration(
                    new DataPackConfig(enabledPacks, List.of()),
                    VANILLA_FEATURES
            );
            LevelSettings levelSettings = new LevelSettings(
                    "Aedix Headless 26.3 World",
                    GameType.CREATIVE,
                    LevelSettings.DifficultySettings.DEFAULT,
                    true,
                    dataConfig
            );
            WorldOptions worldOptions = new WorldOptions(seed, generateStructures, false);

            WorldLoader.PackConfig packConfig = new WorldLoader.PackConfig(packRepository, dataConfig, false, true);
            WorldLoader.InitConfig initConfig = new WorldLoader.InitConfig(
                    packConfig,
                    Commands.CommandSelection.DEDICATED,
                    LevelBasedPermissionSet.OWNER
            );

            WorldStem worldStem = Util.blockUntilDone(executor -> WorldLoader.load(
                    initConfig,
                    ctx -> {
                        Registry<LevelStem> stemRegistry = ctx.datapackDimensions().lookupOrThrow(Registries.LEVEL_STEM);
                        WorldDimensions dimensions = WorldPresets.createNormalWorldDimensions(ctx.datapackWorldRegistries());
                        WorldDimensions.Complete complete = dimensions.bake(stemRegistry);
                        PrimaryLevelData levelData = new PrimaryLevelData(
                                levelSettings,
                                complete.specialWorldProperty(),
                                Lifecycle.stable()
                        );
                        WorldGenSettings genSettings = new WorldGenSettings(worldOptions, dimensions);
                        return new WorldLoader.DataLoadOutput<>(
                                new LevelDataAndDimensions.WorldDataAndGenSettings(levelData, genSettings),
                                complete.dimensionsRegistryAccess()
                        );
                    },
                    WorldStem::new,
                    Util.backgroundExecutor(),
                    executor
            )).get();

            CountDownLatch readyLatch = new CountDownLatch(1);
            HeadlessWorldServer server = MinecraftServer.spin(thread -> new HeadlessWorldServer(
                    thread,
                    storageAccess,
                    packRepository,
                    worldStem,
                    readyLatch
            ));

            if (!readyLatch.await(120, TimeUnit.SECONDS)) {
                server.halt(false);
                throw new IllegalStateException("Timed out waiting for headless Minecraft 26.3 server to load world.");
            }
            ServerLevel overworld = server.overworld();
            if (overworld == null) {
                server.halt(false);
                throw new IllegalStateException("Headless Minecraft 26.3 server started without an Overworld.");
            }
            return new HeadlessMinecraft26World(seed, tempRoot, storageAccess, server, overworld);
        } catch (Exception e) {
            throw new RuntimeException("Failed to start headless Minecraft 26.3 world for seed " + seed, e);
        }
    }

    private static void ensureBootstrapped() {
        if (BOOTSTRAPPED.compareAndSet(false, true)) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
        }
    }

    public long seed() {
        return seed;
    }

    /**
     * Returns a {@link DimensionView} (implementing {@link WorldReader}) for any vanilla dimension:
     * {@code Level.OVERWORLD}, {@code Level.NETHER}, or {@code Level.END}.
     */
    public DimensionView dimension(ResourceKey<Level> dimensionKey) {
        return dimensionViews.computeIfAbsent(dimensionKey, key -> {
            ServerLevel level = server.getLevel(key);
            if (level == null) {
                throw new IllegalStateException("Dimension not loaded in headless 26.3 server: " + key);
            }
            return new DimensionView(level);
        });
    }

    public void preloadRegion(int minX, int maxX, int minZ, int maxZ) {
        overworldView.preloadRegion(minX, maxX, minZ, maxZ);
    }

    public Optional<BlockCoord> locateNearestVillage(BlockCoord origin, int radiusChunks) {
        return overworldView.locateNearestStructure(StructureTags.VILLAGE, origin, radiusChunks);
    }

    public Optional<BlockCoord> locateNearestStructure(TagKey<Structure> structureTag, BlockCoord origin, int radiusChunks) {
        return overworldView.locateNearestStructure(structureTag, origin, radiusChunks);
    }

    public Optional<BlockCoord> locateNearestBiome(ResourceKey<Biome> biomeKey, BlockCoord origin, int radiusBlocks) {
        return overworldView.locateNearestBiome(biomeKey, origin, radiusBlocks);
    }

    public Optional<BlockCoord> locateNearestBiome(Predicate<Holder<Biome>> predicate, BlockCoord origin, int radiusBlocks) {
        return overworldView.locateNearestBiome(predicate, origin, radiusBlocks);
    }

    public int getSurfaceY(int x, int z) {
        return overworldView.getSurfaceY(x, z);
    }

    public String getBiomeId(BlockCoord coord) {
        return overworldView.getBiomeId(coord);
    }

    @Override
    public boolean isWorldLoaded() {
        return overworldView.isWorldLoaded();
    }

    @Override
    public String currentDimensionId() {
        return overworldView.currentDimensionId();
    }

    @Override
    public int minBuildY() {
        return overworldView.minBuildY();
    }

    @Override
    public int maxBuildY() {
        return overworldView.maxBuildY();
    }

    @Override
    public String getBlockId(BlockCoord coord) {
        return overworldView.getBlockId(coord);
    }

    @Override
    public String getBlockStateString(BlockCoord coord) {
        return overworldView.getBlockStateString(coord);
    }

    @Override
    public boolean isKnownBlockId(String blockId) {
        return overworldView.isKnownBlockId(blockId);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        dimensionViews.values().forEach(DimensionView::clearCache);
        dimensionViews.clear();
        try {
            server.halt(true);
        } catch (Exception ignored) {
        }
        try {
            storageAccess.close();
        } catch (Exception ignored) {
        }
        deleteRecursively(tempRoot);
    }

    public final class DimensionView implements WorldReader {
        private final ServerLevel level;
        private final ConcurrentHashMap<Long, LevelChunk> chunkCache = new ConcurrentHashMap<>();

        DimensionView(ServerLevel level) {
            this.level = level;
        }

        void clearCache() {
            chunkCache.clear();
        }

        public void preloadRegion(int minX, int maxX, int minZ, int maxZ) {
            int minCx = Math.floorDiv(minX, 16);
            int maxCx = Math.floorDiv(maxX, 16);
            int minCz = Math.floorDiv(minZ, 16);
            int maxCz = Math.floorDiv(maxZ, 16);
            server.submit(() -> {
                for (int cx = minCx; cx <= maxCx; cx++) {
                    for (int cz = minCz; cz <= maxCz; cz++) {
                        final int fcx = cx;
                        final int fcz = cz;
                        long key = ChunkPos.pack(fcx, fcz);
                        chunkCache.computeIfAbsent(key, ignored -> level.getChunk(fcx, fcz));
                    }
                }
            }).join();
        }

        public Optional<BlockCoord> locateNearestStructure(TagKey<Structure> structureTag, BlockCoord origin, int radiusChunks) {
            return server.submit(() -> {
                BlockPos found = level.findNearestMapStructure(
                        structureTag,
                        new BlockPos(origin.x(), origin.y(), origin.z()),
                        radiusChunks,
                        false
                );
                if (found == null) {
                    return Optional.<BlockCoord>empty();
                }
                level.getChunk(Math.floorDiv(found.getX(), 16), Math.floorDiv(found.getZ(), 16));
                int surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE, found.getX(), found.getZ()) - 1;
                return Optional.of(new BlockCoord(found.getX(), surfaceY, found.getZ()));
            }).join();
        }

        public Optional<BlockCoord> locateNearestBiome(ResourceKey<Biome> biomeKey, BlockCoord origin, int radiusBlocks) {
            return locateNearestBiome(holder -> holder.is(biomeKey), origin, radiusBlocks);
        }

        public Optional<BlockCoord> locateNearestBiome(Predicate<Holder<Biome>> predicate, BlockCoord origin, int radiusBlocks) {
            return server.submit(() -> {
                Pair<BlockPos, Holder<Biome>> result = level.findClosestBiome3d(
                        predicate,
                        new BlockPos(origin.x(), origin.y(), origin.z()),
                        radiusBlocks,
                        32,
                        64
                );
                if (result == null) {
                    return Optional.<BlockCoord>empty();
                }
                BlockPos pos = result.getFirst();
                level.getChunk(Math.floorDiv(pos.getX(), 16), Math.floorDiv(pos.getZ(), 16));
                int surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getX(), pos.getZ()) - 1;
                return Optional.of(new BlockCoord(pos.getX(), surfaceY, pos.getZ()));
            }).join();
        }

        public int getSurfaceY(int x, int z) {
            return server.submit(() -> {
                level.getChunk(Math.floorDiv(x, 16), Math.floorDiv(z, 16));
                return level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
            }).join();
        }

        public String getBiomeId(BlockCoord coord) {
            return server.submit(() -> level.getBiome(new BlockPos(coord.x(), coord.y(), coord.z()))
                    .unwrapKey()
                    .map(key -> key.identifier().toString())
                    .orElse("unknown")).join();
        }

        private BlockState getBlockStateInternal(BlockCoord coord) {
            if (closed) {
                return net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            }
            int cx = Math.floorDiv(coord.x(), 16);
            int cz = Math.floorDiv(coord.z(), 16);
            long key = ChunkPos.pack(cx, cz);
            LevelChunk chunk = chunkCache.get(key);
            if (chunk == null) {
                chunk = server.submit(() -> level.getChunk(cx, cz)).join();
                chunkCache.put(key, chunk);
            }
            return chunk.getBlockState(new BlockPos(coord.x(), coord.y(), coord.z()));
        }

        @Override
        public boolean isWorldLoaded() {
            return !closed && level != null;
        }

        @Override
        public String currentDimensionId() {
            return level.dimension().identifier().toString();
        }

        @Override
        public int minBuildY() {
            return level.getMinY();
        }

        @Override
        public int maxBuildY() {
            return level.getMaxY();
        }

        @Override
        public String getBlockId(BlockCoord coord) {
            BlockState state = getBlockStateInternal(coord);
            return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        }

        @Override
        public String getBlockStateString(BlockCoord coord) {
            BlockState state = getBlockStateInternal(coord);
            return BlockStateParser.serialize(state);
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

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private static final class HeadlessWorldServer extends MinecraftServer {
        private final LocalSampleLogger sampleLogger = new LocalSampleLogger(4);
        private final CountDownLatch readyLatch;

        HeadlessWorldServer(
                Thread thread,
                LevelStorageSource.LevelStorageAccess storageAccess,
                PackRepository packRepository,
                WorldStem worldStem,
                CountDownLatch readyLatch
        ) {
            super(
                    thread,
                    storageAccess,
                    packRepository,
                    worldStem,
                    Optional.of(new GameRules(VANILLA_FEATURES)),
                    Proxy.NO_PROXY,
                    DataFixers.getDataFixer(),
                    NO_SERVICES,
                    LoggingLevelLoadListener.forDedicatedServer(),
                    false,
                    new NotificationManager()
            );
            this.readyLatch = readyLatch;
        }

        @Override
        protected boolean initServer() {
            setPlayerList(new PlayerList(this, registries(), playerDataStorage, new EmptyNotificationService()) {
            });
            Gizmos.withCollector(GizmoCollector.NOOP);
            loadLevel();
            readyLatch.countDown();
            return true;
        }

        @Override
        protected void tickServer(BooleanSupplier hasTimeLeft) {
            // Headless worldgen only: no mob AI or world simulation ticks needed.
        }

        @Override
        protected SampleLogger getTickTimeLogger() {
            return sampleLogger;
        }

        @Override
        public boolean isTickTimeLoggingEnabled() {
            return false;
        }

        @Override
        public SystemReport fillServerSystemReport(SystemReport report) {
            report.setDetail("Type", "Aedix Headless 26.3 Worldgen Server");
            return report;
        }

        @Override
        public void onServerCrash(CrashReport report) {
            readyLatch.countDown();
            super.onServerCrash(report);
        }

        @Override
        public boolean isHardcore() {
            return false;
        }

        @Override
        public LevelBasedPermissionSet operatorUserPermissions() {
            return LevelBasedPermissionSet.OWNER;
        }

        @Override
        public PermissionSet getFunctionCompilationPermissions() {
            return LevelBasedPermissionSet.OWNER;
        }

        @Override
        public boolean shouldRconBroadcast() {
            return false;
        }

        @Override
        public boolean isDedicatedServer() {
            return false;
        }

        @Override
        public int getRateLimitPacketsPerSecond() {
            return 0;
        }

        @Override
        public int getCommandSpamThresholdSeconds() {
            return 0;
        }

        @Override
        public int getChatSpamThresholdSeconds() {
            return 0;
        }

        @Override
        public boolean useNativeTransport() {
            return false;
        }

        @Override
        public boolean isPublished() {
            return false;
        }

        @Override
        public boolean shouldInformAdmins() {
            return false;
        }

        @Override
        public boolean isSingleplayerOwner(NameAndId nameAndId) {
            return false;
        }

        @Override
        public int getMaxPlayers() {
            return 0;
        }
    }

    private static final class NoopUserNameToIdResolver implements UserNameToIdResolver {
        @Override
        public void add(NameAndId nameAndId) {
        }

        @Override
        public Optional<NameAndId> get(String name) {
            return Optional.empty();
        }

        @Override
        public Optional<NameAndId> get(UUID uuid) {
            return Optional.empty();
        }

        @Override
        public void resolveOfflineUsers(boolean resolve) {
        }

        @Override
        public void save() {
        }
    }

    private static final class NoopProfileResolver implements ProfileResolver {
        @Override
        public Optional<GameProfile> fetchByName(String name) {
            return Optional.empty();
        }

        @Override
        public Optional<GameProfile> fetchById(UUID uuid) {
            return Optional.empty();
        }
    }
}
