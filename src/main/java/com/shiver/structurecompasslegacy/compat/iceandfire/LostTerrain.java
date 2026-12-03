package com.shiver.structurecompasslegacy.compat.iceandfire;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.BiPredicate;

import com.shiver.structurecompasslegacy.simulation.VanillaBiomeSafety;
import net.minecraft.entity.EnumCreatureType;
import net.minecraft.init.Biomes;
import net.minecraft.init.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.BiomeHills;
import net.minecraft.world.biome.BiomeSavannaMutated;
import net.minecraft.world.biome.BiomeSwamp;
import net.minecraft.world.biome.BiomeTaiga;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkPrimer;
import net.minecraft.world.gen.ChunkGeneratorSettings;
import net.minecraft.world.gen.IChunkGenerator;
import net.minecraftforge.fml.relauncher.ReflectionHelper;

/**
 * Partial generator: a rejected chunk invalidates the whole candidate, including cross-chunk checks.
 */
final class LostTerrain implements IChunkGenerator {
    // Audited genTerrainBlocks overrides that never mutate shared biome or static state.
    private static final Set<String> READ_ONLY_SURFACE_OWNERS = new HashSet<>(Arrays.asList(
        "biomesoplenty.common.biome.overworld.BOPOverworldBiome",
        "biomesoplenty.common.biome.overworld.BiomeGenMangrove",
        "suike.suikecherry.world.biome.biomes.BiomeBase"));

    // Audited overrides that only swap opaque top/filler blocks and delegate to generateBiomeTerrain;
    // skipping them for Cyclops leaves fill()'s solid/water/air geometry identical without mutating shared biomes.
    private static final Set<String> OPAQUE_SWAP_SURFACE_OWNERS = new HashSet<>(Arrays.asList(
        BiomeHills.class.getName(),
        BiomeTaiga.class.getName(),
        BiomeSavannaMutated.class.getName(),
        "biomesoplenty.common.biome.overworld.BiomeGenBambooForest",
        "biomesoplenty.common.biome.overworld.BiomeGenChaparral",
        "biomesoplenty.common.biome.overworld.BiomeGenColdDesert",
        "biomesoplenty.common.biome.overworld.BiomeGenOvergrownCliffs",
        "biomesoplenty.common.biome.overworld.BiomeGenRedwoodForest",
        "biomesoplenty.common.biome.overworld.BiomeGenShield",
        "biomesoplenty.common.biome.overworld.BiomeGenXericShrubland",
        "vibrantjourneys.biomes.BiomeRedwoods",
        "lykrast.defiledlands.common.world.biome.BiomeHillsDefiled"));

    private static final ClassValue<Class<?>> SURFACE_OWNER = new ClassValue<Class<?>>() {
        final Method surface = ReflectionHelper.findMethod(Biome.class, "genTerrainBlocks", "func_180622_a",
            World.class, Random.class, ChunkPrimer.class, int.class, int.class, double.class);

        @Override
        protected Class<?> computeValue(Class<?> type) {
            try {
                return type.getMethod(surface.getName(), surface.getParameterTypes()).getDeclaringClass();
            } catch (NoSuchMethodException e) {
                return null;
            }
        }
    };

    static final class UnknownChunk extends RuntimeException {
        UnknownChunk() {
            super(null, null, false, false);
        }
    }

    private final World world;
    private final LostWilderness layout;
    private final boolean cyclops;
    private final BiPredicate<Integer, Integer> generated;
    private final ChunkGeneratorSettings settings = new ChunkGeneratorSettings.Factory().build();
    private Chunk prepared;

    LostTerrain(World world, LostWilderness layout, BiPredicate<Integer, Integer> generated,
            boolean cyclops) {
        this.world = world;
        this.layout = layout;
        this.generated = generated;
        this.cyclops = cyclops;
        world.setSeaLevel(63);
    }

    ChunkBuild beginBuild(int x, int z) {
        prepared = null;
        return new ChunkBuild(x, z);
    }

    void clearPrepared() {
        prepared = null;
    }

    @Override
    public Chunk generateChunk(int x, int z) {
        if (prepared != null && prepared.x == x && prepared.z == z) {
            Chunk ready = prepared;
            prepared = null;
            return ready;
        }
        ChunkBuild build = new ChunkBuild(x, z);
        while (!build.step()) {
            // 同步调用路径（如未预分步的回退）一次性跑完。
        }
        Chunk ready = prepared;
        prepared = null;
        return ready;
    }

    final class ChunkBuild {
        final int x;
        final int z;
        private int stage;
        private Biome[] biomes;
        private ChunkPrimer primer;

        ChunkBuild(int x, int z) {
            this.x = x;
            this.z = z;
        }

        boolean step() {
            if (stage == 0) {
                buildSurface();
                stage = layout.caves != null ? 1 : 2;
                return false;
            }
            if (stage == 1) {
                layout.caves.generate(world, x, z, primer);
                stage = 2;
                return false;
            }
            if (layout.ravines != null) {
                layout.ravines.generate(world, x, z, primer);
            }
            Chunk chunk = new Chunk(world, primer, x, z);
            for (int i = 0; i < 256; i++) {
                chunk.getBiomeArray()[i] = (byte) Biome.getIdForBiome(biomes[i]);
            }
            chunk.generateSkylightMap();
            prepared = chunk;
            return true;
        }

        private void buildSurface() {
            if (generated.test(x, z) || !(cyclops ? layout.cyclopsTerrain(x, z) : layout.wilderness(x, z))) {
                throw new UnknownChunk();
            }
            // BiomeInfo in 3.0.0 samples one chunk WEST of vanilla's density window.
            Biome[] coarse = world.getBiomeProvider().getBiomesForGeneration(null, (x - 1) * 4 - 2, z * 4 - 2, 10, 10);
            // Cyclops uses the natural surface as a forecast and checks the four corners separately.
            if (!cyclops && (bridgeBiome(coarse[54]) || bridgeBiome(coarse[55]) || bridgeBiome(coarse[56]))) {
                throw new UnknownChunk();
            }
            biomes = world.getBiomeProvider().getBiomes(null, x * 16, z * 16, 16, 16);
            if (cyclops) {
                for (int dx = 0; dx < 16; dx++) {
                    for (int dz = 0; dz < 16; dz++) {
                        Biome b = biomes[dz + dx * 16];
                        if (isCyclopsProbe(dx, dz) && !readOnlySurface(b) && !preservesHeightAndAir(b)) {
                            throw new UnknownChunk();
                        }
                    }
                }
            } else {
                for (Biome b : biomes) {
                    if (!readOnlySurface(b)) {
                        throw new UnknownChunk();
                    }
                }
            }
            primer = new ChunkPrimer();
            fill(primer, density(x, z, coarse));
            double[] noise = layout.surface.getRegion(null, x * 16, z * 16, 16, 16, 0.0625, 0.0625, 1);
            // generate() reseeds before explosions/debris; neither consumes a draw in admitted chunks.
            Random rand = new Random(x * 257017164707L + z * 101754694003L);
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    int i = dz + dx * 16;
                    Biome b = biomes[i];
                    if (!cyclops || readOnlySurface(b)) {
                        b.genTerrainBlocks(world, rand, primer, x * 16 + dx, z * 16 + dz, noise[i]);
                    }
                }
            }
        }
    }

    private static boolean readOnlySurface(Biome biome) {
        if (VanillaBiomeSafety.supports(biome)) {
            return true;
        }
        Class<?> type = biome.getClass();
        Class<?> owner = SURFACE_OWNER.get(type);
        if (owner == null) {
            return false;
        }
        // PVJ's willow swamp only overrides decoration and colors, not the vanilla swamp surface method.
        return owner == Biome.class
            || READ_ONLY_SURFACE_OWNERS.contains(owner.getName())
            || owner == BiomeSwamp.class && type.getName().equals("vibrantjourneys.biomes.BiomeWillowSwamp");
    }

    private static boolean preservesHeightAndAir(Biome biome) {
        Class<?> owner = SURFACE_OWNER.get(biome.getClass());
        return owner != null && OPAQUE_SWAP_SURFACE_OWNERS.contains(owner.getName());
    }

    private static boolean isCyclopsProbe(int dx, int dz) {
        return (dx == 8 && dz == 8) || (dx == 2 || dx == 14) && (dz == 2 || dz == 14);
    }

    private static boolean bridgeBiome(Biome b) {
        return b == Biomes.OCEAN || b == Biomes.DEEP_OCEAN || b == Biomes.FROZEN_OCEAN || b == Biomes.RIVER
            || b == Biomes.FROZEN_RIVER || b == Biomes.BEACH || b == Biomes.COLD_BEACH;
    }

    private double[] density(int cx, int cz, Biome[] b) {
        int x = cx * 4, z = cz * 4;
        float f = settings.coordinateScale, h = settings.heightScale;
        double[] depth =
            layout.depth.generateNoiseOctaves(null, x, z, 5, 5, settings.depthNoiseScaleX, settings.depthNoiseScaleZ,
                settings.depthNoiseScaleExponent);
        double[] mix = layout.main.generateNoiseOctaves(null, x, 0, z, 5, 33, 5, f / settings.mainNoiseScaleX,
            h / settings.mainNoiseScaleY, f / settings.mainNoiseScaleZ);
        double[] low = layout.low.generateNoiseOctaves(null, x, 0, z, 5, 33, 5, f, h, f);
        double[] high = layout.high.generateNoiseOctaves(null, x, 0, z, 5, 33, 5, f, h, f);
        for (int gx = 0; gx < 5; gx++) {
            for (int gz = 0; gz < 5; gz++) {
                int c = gx + 2 + (gz + 2) * 10, col = gx * 5 + gz;
                float scale = 0, base = 0, weights = 0;
                for (int a = -2; a <= 2; a++) {
                    for (int k = -2; k <= 2; k++) {
                        Biome n = b[c + a + k * 10];
                        float v = n.getBaseHeight();
                        float weight = (float) (10.0 / Math.sqrt(a * a + k * k + 0.2F)) / (v + 2);
                        if (v > b[c].getBaseHeight()) {
                            weight /= 2;
                        }
                        scale += Math.abs(n.getHeightVariation()) * weight;
                        base += v * weight;
                        weights += weight;
                    }
                }
                scale = scale / weights * 0.9F + 0.1F;
                base = (base / weights * 4 - 1) / 8;
                double d = depth[col] / 8000;
                d = (d < 0 ? -d * 0.3 : d) * 3 - 2;
                d = d < 0 ? Math.max(-1, d / 2) / 1.4 / 2 : Math.min(1, d) / 8;
                double mid = settings.baseSize + ((base + d * 0.2) * settings.baseSize / 8) * 4;
                for (int y = 0; y < 33; y++) {
                    int i = col * 33 + y;
                    double slope = (y - mid) * settings.stretchY * 128 / 256 / scale;
                    double value =
                        MathHelper.clampedLerp(low[i] / settings.lowerLimitScale, high[i] / settings.upperLimitScale,
                            (mix[i] / 10 + 1) / 2) - (slope < 0 ? slope * 4 : slope);
                    double fade = (y - 29) / 3F;
                    mix[i] = y > 29 ? value * (1 - fade) - 10 * fade : value;
                }
            }
        }
        return mix;
    }

    private static void fill(ChunkPrimer primer, double[] grid) {
        for (int gx = 0; gx < 4; gx++) {
            for (int gz = 0; gz < 4; gz++) {
                for (int gy = 0; gy < 32; gy++) {
                    int i = (gx * 5 + gz) * 33 + gy;
                    double a = grid[i], b = grid[i + 33], c = grid[i + 165], d = grid[i + 198];
                    double da = (grid[i + 1] - a) / 8, db = (grid[i + 34] - b) / 8, dc = (grid[i + 166] - c) / 8, dd =
                        (grid[i + 199] - d) / 8;
                    for (int dy = 0; dy < 8; dy++, a += da, b += db, c += dc, d += dd) {
                        int y = gy * 8 + dy;
                        double left = a, right = b, dl = (c - a) / 4, dr = (d - b) / 4;
                        for (int dx = 0; dx < 4; dx++, left += dl, right += dr) {
                            double step = (right - left) / 4, v = left - step;
                            for (int dz = 0; dz < 4; dz++) {
                                if ((v += step) > 0) {
                                    primer.setBlockState(gx * 4 + dx, y, gz * 4 + dz, Blocks.STONE.getDefaultState());
                                } else if (y < 63) {
                                    primer.setBlockState(gx * 4 + dx, y, gz * 4 + dz, Blocks.WATER.getDefaultState());
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Override
    public void populate(int x, int z) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean generateStructures(Chunk c, int x, int z) {
        return false;
    }

    @Override
    public void recreateStructures(Chunk c, int x, int z) {
    }

    @Override
    public BlockPos getNearestStructurePos(World w, String n, BlockPos p, boolean u) {
        return null;
    }

    @Override
    public boolean isInsideStructure(World w, String n, BlockPos p) {
        return false;
    }

    @Override
    public List<Biome.SpawnListEntry> getPossibleCreatures(EnumCreatureType t, BlockPos p) {
        return Collections.emptyList();
    }
}
