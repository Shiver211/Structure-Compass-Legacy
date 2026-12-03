package com.shiver.structurecompasslegacy.compat.iceandfire;

import com.shiver.structurecompasslegacy.CompassConfig;
import com.shiver.structurecompasslegacy.api.SearchBudget;
import com.shiver.structurecompasslegacy.api.SearchContext;
import com.shiver.structurecompasslegacy.api.SearchStep;
import com.shiver.structurecompasslegacy.api.SearchTarget;
import com.shiver.structurecompasslegacy.compat.ModConstructor;
import com.shiver.structurecompasslegacy.compat.ModMethod;
import com.shiver.structurecompasslegacy.compat.biomesoplenty.BiomesOPlentyModule;
import com.shiver.structurecompasslegacy.search.ChunkSearchTask;
import com.shiver.structurecompasslegacy.search.SearchLimitException;
import com.shiver.structurecompasslegacy.simulation.GeneratorFactories;
import com.shiver.structurecompasslegacy.simulation.SimulationScope;
import com.shiver.structurecompasslegacy.simulation.SimulationSession;
import com.shiver.structurecompasslegacy.simulation.SimulationWorld;

import net.minecraft.block.BlockLeaves;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.BlockLog;
import net.minecraft.block.state.IBlockState;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.BiomeProvider;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.storage.WorldInfo;

final class IceSearch extends ChunkSearchTask {
    private final IceLandmark kind;
    private final IceAndFireModule config;
    private final IcePlacement placement;
    private final boolean terrain;
    private final boolean lostProvider;
    private int setupStage;
    private SimulationSession simulation;
    private LostTerrain lostTerrain;
    private BiomeProvider lostBiomes;
    private LostWilderness wilderness;
    private IceBiomes biomes;
    private PendingTerrain pendingTerrain;
    private PendingSaved pendingSaved;
    private IceStability stability;

    IceSearch(SearchContext context, IceLandmark kind, IceAndFireModule config) {
        super(context);
        this.kind = kind;
        this.config = config;
        placement = IcePlacement.forSearch(context, config);
        terrain = GeneratorFactories.supports(context.source);
        lostProvider = placement != null && !terrain
            && context.source.provider.getClass().getName().equals(LostWilderness.PROVIDER);
        setupStage = placement == null ? 2 : 0;
    }

    private boolean horizontalOnly() {
        return kind.roost() || kind == IceLandmark.ICE_CAVE || kind == IceLandmark.SIREN_ISLAND;
    }

    private boolean needsWilderness() {
        return !horizontalOnly() || kind == IceLandmark.SIREN_ISLAND;
    }

    @Override
    public SearchStep advance(SearchBudget budget) throws Exception {
        while (!budget.exhausted()) {
            if (setupStage < 2) {
                SearchStep limit = advanceSetup();
                if (limit != null) {
                    return limit;
                }
                continue;
            }
            if (pendingSaved != null) {
                SearchStep step = advancePendingSaved();
                if (step != null) {
                    return step;
                }
                continue;
            }
            if (pendingTerrain != null) {
                SearchStep step = advancePendingTerrain();
                if (step != null) {
                    return step;
                }
                continue;
            }
            if (stability == null) {
                SearchStep step = super.advance(budget);
                if (step.state != SearchStep.State.FOUND
                    || (pendingTerrain == null && pendingSaved == null && stability == null)) {
                    return step;
                }
                continue;
            }
            try (SimulationScope ignored = SimulationScope.enter()) {
                while (stability.hasNext() && !budget.exhausted()) {
                    long before = System.nanoTime();
                    boolean clear;
                    long elapsed;
                    try {
                        clear = stability.inspectNext(this::futureBiome);
                    } finally {
                        elapsed = System.nanoTime() - before;
                        recordCallNanos(elapsed);
                    }
                    if (elapsed > CompassConfig.slowCallMillis * 1_000_000L) {
                        return SearchStep.limit("slow_call");
                    }
                    if (!clear) {
                        stability = null;
                        break;
                    }
                }
                if (stability != null && !stability.hasNext()) {
                    IceStability checked = stability;
                    stability = null;
                    // 核验可能跨 tick：返回前重查真实生成状态和生成器的实时 last。
                    int x = checked.center.getX() >> 4, z = checked.center.getZ() >> 4;
                    if (context.contains(checked.target.position)
                        && !context.source.isChunkGeneratedAt(x, z)
                        && checked.prediction.equals(placement.predict(kind, checked.biome, checked.center))) {
                        return SearchStep.found(checked.target);
                    }
                }
            }
        }
        return SearchStep.running();
    }

    private SearchStep advanceSetup() {
        long before = System.nanoTime();
        long elapsed;
        try (SimulationScope ignored = SimulationScope.enter()) {
            if (setupStage == 0) {
                if (terrain) {
                    simulation = new SimulationSession(context.source);
                    biomes = new IceBiomes(simulation.world().getBiomeProvider());
                    setupStage = 2;
                } else if (lostProvider) {
                    // The pack uses the unfiltered profile. Do not approximate a filtered/space profile.
                    Class<?> type = context.source.getBiomeProvider().getClass();
                    if (type.getName().equals("biomesoplenty.common.world.BiomeProviderBOP")) {
                        lostBiomes = BiomesOPlentyModule.createBiomes(context.source);
                    } else if (type == BiomeProvider.class) {
                        lostBiomes = new BiomeProvider(new WorldInfo(context.source.getWorldInfo()));
                    }
                    if (lostBiomes != null) {
                        biomes = new IceBiomes(lostBiomes);
                    }
                    setupStage = lostBiomes != null && needsWilderness() ? 1 : 2;
                } else {
                    setupStage = 2;
                }
            } else {
                wilderness = LostWilderness.match(context.source, kind == IceLandmark.CYCLOPS_CAVE);
                setupStage = 2;
            }
        } catch (SearchLimitException limit) {
            return SearchStep.limit(limit.getMessage());
        } finally {
            elapsed = System.nanoTime() - before;
            recordCallNanos(elapsed);
        }
        return elapsed > CompassConfig.slowCallMillis * 1_000_000L ? SearchStep.limit("slow_call") : null;
    }

    private SearchStep advancePendingSaved() {
        long before = System.nanoTime();
        long elapsed;
        BlockPos found = null;
        try (SimulationScope ignored = SimulationScope.enter()) {
            if (simulation == null) {
                ensureSimulation();
            } else {
                PendingSaved saved = pendingSaved;
                pendingSaved = null;
                Chunk decoded = IceSavedChunk.decodeBlocks(context.source, simulation.world(), saved.level);
                found = decoded == null ? null : IceFootprint.findCyclops(decoded, saved.center);
            }
        } catch (SearchLimitException limit) {
            pendingSaved = null;
            return SearchStep.limit(limit.getMessage());
        } finally {
            elapsed = System.nanoTime() - before;
            recordCallNanos(elapsed);
        }
        if (found != null && context.contains(found)) {
            return SearchStep.found(new SearchTarget(found));
        }
        return elapsed > CompassConfig.slowCallMillis * 1_000_000L ? SearchStep.limit("slow_call") : null;
    }

    private SearchStep advancePendingTerrain() {
        long before = System.nanoTime();
        long elapsed;
        SearchTarget ready = null;
        try (SimulationScope ignored = SimulationScope.enter()) {
            ready = stepPendingTerrain();
        } catch (LostTerrain.UnknownChunk ignored) {
            abortPendingTerrain();
        } catch (SearchLimitException limit) {
            abortPendingTerrain();
            return SearchStep.limit(limit.getMessage());
        } finally {
            elapsed = System.nanoTime() - before;
            recordCallNanos(elapsed);
        }
        if (ready != null && stability == null && context.contains(ready.position)) {
            return SearchStep.found(ready);
        }
        return elapsed > CompassConfig.slowCallMillis * 1_000_000L ? SearchStep.limit("slow_call") : null;
    }

    private SearchTarget stepPendingTerrain() {
        PendingTerrain p = pendingTerrain;
        if (simulation == null) {
            ensureSimulation();
            return null;
        }
        if (wilderness != null && !wilderness.carversReady()) {
            wilderness.stepPrepareCarvers(simulation.world());
            return null;
        }
        SimulationWorld world = simulation.world();
        if (!p.begun) {
            simulation.beginCandidate();
            if (lostTerrain != null) {
                lostTerrain.clearPrepared();
            }
            p.begun = true;
        }
        if (!p.centerReady) {
            if (!stepEnsureChunk(world, p, p.cx, p.cz)) {
                return null;
            }
            p.centerReady = true;
            return evaluateCenter(world, p);
        }
        return stepProbes(world, p);
    }

    private boolean stepEnsureChunk(SimulationWorld world, PendingTerrain p, int tx, int tz) {
        if (world.getChunkProvider().getLoadedChunk(tx, tz) != null) {
            return true;
        }
        if (lostTerrain != null) {
            if (p.chunkBuild == null) {
                if (simulation.generatedChunks() >= CompassConfig.generatedChunks) {
                    throw new SearchLimitException("generated_chunks");
                }
                p.chunkBuild = lostTerrain.beginBuild(tx, tz);
            }
            if (!p.chunkBuild.step()) {
                return false;
            }
            p.chunkBuild = null;
            world.getChunk(tx, tz);
            return true;
        }
        world.getChunk(tx, tz);
        return true;
    }

    private SearchTarget evaluateCenter(SimulationWorld world, PendingTerrain p) {
        if (kind.material != null && !kind.roost()) {
            pendingTerrain = null;
            if (kind != IceLandmark.ICE_CAVE && world.canBlockSeeSky(p.candidate)) {
                return null;
            }
            return predicted(p.biome, p.center, p.candidate, p.candidate);
        }
        BlockPos surface = world.getHeight(p.candidate);
        if (kind == IceLandmark.CYCLOPS_CAVE) {
            if ((wilderness != null && !wilderness.cyclopsSurface(surface))
                || !world.getBlockState(surface.down()).isOpaqueCube()) {
                pendingTerrain = null;
                return null;
            }
            BlockPos[] probes = IceFootprint.cyclopsProbes(surface);
            if (wilderness != null) {
                for (BlockPos probe : probes) {
                    if (!wilderness.cyclopsCorner(probe)) {
                        pendingTerrain = null;
                        return null;
                    }
                }
            }
            p.surface = surface;
            p.probes = probes;
            return null;
        }
        if (kind.roost() || kind == IceLandmark.MAUSOLEUM) {
            while (surface.getY() > 1) {
                IBlockState state = world.getBlockState(surface);
                if (state.isOpaqueCube() && !(state.getBlock() instanceof BlockLog)
                    && !(state.getBlock() instanceof BlockLiquid)
                    && (kind != IceLandmark.MAUSOLEUM || !(state.getBlock() instanceof BlockLeaves))) {
                    break;
                }
                surface = surface.down();
            }
        }
        if (p.tomb != null) {
            // A guaranteed snow village takes precedence at the unshifted surface.
            if (config.flag("generateSnowVillages") && config.integer("generateSnowVillageChance") == 0) {
                BlockPos last = config.last("lastSnowVillage");
                int spacing = config.integer("worldGenDistance");
                if (last == null || last.distanceSq(world.getHeight(p.center)) >= (double) (spacing * spacing)) {
                    pendingTerrain = null;
                    return null;
                }
            }
            p.surface = surface;
            p.probes = TombFootprint.probes(world, surface, p.tomb.facing);
            return null;
        }
        pendingTerrain = null;
        if (!stillValid(p)) {
            return null;
        }
        return predicted(p.biome, p.center, p.candidate, surface);
    }

    private SearchTarget stepProbes(SimulationWorld world, PendingTerrain p) {
        while (p.probeIndex < p.probes.length) {
            BlockPos probe = p.probes[p.probeIndex];
            int tx = probe.getX() >> 4, tz = probe.getZ() >> 4;
            if (world.getChunkProvider().getLoadedChunk(tx, tz) == null) {
                if (!stepEnsureChunk(world, p, tx, tz)) {
                    return null;
                }
                if (!probeClear(world, probe)) {
                    pendingTerrain = null;
                    return null;
                }
                p.probeIndex++;
                if (p.probeIndex < p.probes.length) {
                    return null;
                }
                break;
            }
            if (!probeClear(world, probe)) {
                pendingTerrain = null;
                return null;
            }
            p.probeIndex++;
        }
        pendingTerrain = null;
        if (kind == IceLandmark.CYCLOPS_CAVE) {
            return predicted(p.biome, p.center, p.candidate, p.surface);
        }
        return stillValid(p) ? predicted(p.biome, p.center, p.candidate, p.surface) : null;
    }

    private boolean probeClear(SimulationWorld world, BlockPos probe) {
        if (kind == IceLandmark.CYCLOPS_CAVE) {
            return !world.isAirBlock(probe);
        }
        return !TombFootprint.isDread(world, probe);
    }

    private boolean stillValid(PendingTerrain p) {
        return !context.source.isChunkGeneratedAt(p.cx, p.cz)
            && p.candidate.equals(placement.predict(kind, p.biome, p.center));
    }

    private void abortPendingTerrain() {
        pendingTerrain = null;
        if (lostTerrain != null) {
            lostTerrain.clearPrepared();
        }
    }

    private Biome futureBiome(int x, int z) {
        Chunk loaded = context.source.getChunkProvider().getLoadedChunk(x, z);
        if (loaded != null) {
            return loaded.isTerrainPopulated() ? null
                : loaded.getBiome(new BlockPos(x * 16 + 8, 0, z * 16 + 8), context.source.getBiomeProvider());
        }
        return biomes.at(x, z);
    }

    private SearchTarget predicted(Biome biome, BlockPos center, BlockPos candidate, BlockPos position) {
        SearchTarget target = new SearchTarget(position);
        if (kind == IceLandmark.SIREN_ISLAND || kind == IceLandmark.CYCLOPS_CAVE
            || kind.material != null && !kind.roost()) {
            stability = new IceStability(placement, kind, biome, center, candidate, target);
        }
        return target;
    }

    @Override
    protected SearchTarget inspect(int cx, int cz) {
        BlockPos center = new BlockPos(cx * 16 + 8, 0, cz * 16 + 8);
        Chunk loaded = context.source.getChunkProvider().getLoadedChunk(cx, cz);
        if (loaded != null && loaded.isTerrainPopulated()) {
            BlockPos candidate = null;
            if (placement != null && (kind == IceLandmark.SIREN_ISLAND || kind.material != null && !kind.roost())) {
                candidate = placement.predict(kind, loaded.getBiome(center, context.source.getBiomeProvider()), center);
            }
            BlockPos found = IceEvidence.find(context.source, loaded, kind, config.last(kind.last), candidate);
            return found == null ? null : new SearchTarget(found);
        }
        if (placement == null || loaded != null || !context.contains(center)
            || !terrain && (lostBiomes == null || needsWilderness() && wilderness == null)
            || context.source.getWorldType() == WorldType.FLAT && !config.flag("spawnStructuresOnSuperflat")) {
            return null;
        }
        if (!placement.mayPredict(kind, cx, cz)) {
            return null;
        }
        Biome biome;
        try (SimulationScope ignored = SimulationScope.enter()) {
            biome = biomes.at(cx, cz);
        }
        IcePlacement.MausoleumRoll tomb = kind == IceLandmark.MAUSOLEUM ? new IcePlacement.MausoleumRoll() : null;
        BlockPos candidate = placement.predict(kind, biome, center, tomb);
        if (candidate == null) {
            if (kind != IceLandmark.CYCLOPS_CAVE || placement.predictSaved(kind, biome, center) == null) {
                return null;
            }
            return context.source.isChunkGeneratedAt(cx, cz) ? inspectSavedCyclops(cx, cz, center) : null;
        }
        if (context.source.isChunkGeneratedAt(cx, cz)) {
            return kind == IceLandmark.CYCLOPS_CAVE ? inspectSavedCyclops(cx, cz, center) : null;
        }
        if (wilderness != null && kind != IceLandmark.CYCLOPS_CAVE && !wilderness.wilderness(cx, cz)) {
            // 城市、桥路和铁路可能抬高海洋表面，不能沿用塞壬岛的海平面导航高度。
            return null;
        }
        if (!terrain && horizontalOnly()) {
            // The three roosts and siren island need surface Y only for display; the ice den
            // does not have the sky test used by the other two underground variants.
            return predicted(biome, center, candidate,
                kind == IceLandmark.ICE_CAVE ? candidate : candidate.up(context.source.getSeaLevel()));
        }
        pendingTerrain = new PendingTerrain(cx, cz, biome, center, candidate, tomb);
        return new SearchTarget(center);
    }

    private void ensureSimulation() {
        if (simulation != null) {
            return;
        }
        if (terrain) {
            simulation = new SimulationSession(context.source);
        } else {
            simulation = new SimulationSession(context.source, w -> {
                lostTerrain = new LostTerrain(
                    w, wilderness, context.source::isChunkGeneratedAt, kind == IceLandmark.CYCLOPS_CAVE);
                return lostTerrain;
            });
        }
    }

    private SearchTarget inspectSavedCyclops(int cx, int cz, BlockPos center) {
        NBTTagCompound level = IceSavedChunk.readLevel(context.source, cx, cz);
        if (level == null || !level.getBoolean("TerrainPopulated")) {
            return null;
        }
        BlockPos chest = IceSavedChunk.findCyclopsChest(level);
        if (chest != null) {
            return new SearchTarget(chest);
        }
        pendingSaved = new PendingSaved(level, center);
        return new SearchTarget(center);
    }

    private static final class PendingTerrain {
        final int cx;
        final int cz;
        final Biome biome;
        final BlockPos center;
        final BlockPos candidate;
        final IcePlacement.MausoleumRoll tomb;
        boolean begun;
        boolean centerReady;
        LostTerrain.ChunkBuild chunkBuild;
        BlockPos surface;
        BlockPos[] probes;
        int probeIndex;

        PendingTerrain(int cx, int cz, Biome biome, BlockPos center, BlockPos candidate,
                IcePlacement.MausoleumRoll tomb) {
            this.cx = cx;
            this.cz = cz;
            this.biome = biome;
            this.center = center;
            this.candidate = candidate;
            this.tomb = tomb;
        }
    }

    private static final class PendingSaved {
        final NBTTagCompound level;
        final BlockPos center;

        PendingSaved(NBTTagCompound level, BlockPos center) {
            this.level = level;
            this.center = center;
        }
    }

    private static final class TombFootprint {
        private static final ResourceLocation TEMPLATE = new ResourceLocation("iceandfire", "dread_mausoleum_forge");
        private static final ModMethod DREAD = ModMethod.bind(ModConstructor.type(
            "com.github.alexthe666.iceandfire.world.gen.WorldGenMausoleum"), "isPartOfRuin", IBlockState.class);

        static BlockPos[] probes(SimulationWorld world, BlockPos ground, EnumFacing face) {
            BlockPos size =
                world.getSaveHandler().getStructureTemplateManager().getTemplate(world.getMinecraftServer(), TEMPLATE)
                    .getSize();
            return IceFootprint.tombProbes(ground, face, size);
        }

        static boolean isDread(SimulationWorld world, BlockPos pos) {
            return (boolean) DREAD.call(null, world.getBlockState(pos));
        }
    }

    @Override
    public int generatedChunks() {
        return simulation == null ? 0 : simulation.generatedChunks();
    }

    @Override
    public int peakCachedChunks() {
        return simulation == null ? 0 : simulation.peakCachedChunks();
    }

    @Override
    public void close() {
        pendingTerrain = null;
        pendingSaved = null;
        stability = null;
        lostTerrain = null;
        if (biomes != null) {
            biomes.clear();
        }
        if (simulation != null) {
            simulation.close();
        }
    }
}
