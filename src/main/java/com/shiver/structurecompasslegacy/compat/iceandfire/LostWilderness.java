package com.shiver.structurecompasslegacy.compat.iceandfire;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.gen.MapGenBase;
import net.minecraft.world.gen.MapGenCaves;
import net.minecraft.world.gen.MapGenRavine;
import net.minecraft.world.gen.NoiseGeneratorOctaves;
import net.minecraft.world.gen.NoiseGeneratorPerlin;
import net.minecraftforge.event.terraingen.InitMapGenEvent;
import net.minecraftforge.fml.relauncher.ReflectionHelper;

/**
 * Read-only input from Lost Cities 3.0.0. Never call its generator or its static layout caches.
 */
final class LostWilderness {
    static final String ROOT = "mcjty.lostcities.dimensions.world.";
    static final String PROVIDER = ROOT + "LostWorldProvider";
    private static final String BETTER = "com.yungnickyoung.minecraft.bettercaves.world.";
    private static final String BETTER_ROOT = "com.yungnickyoung.minecraft.bettercaves.";
    private static final Field MAP_GEN_WORLD = ReflectionHelper.findField(MapGenBase.class, "world", "field_75039_c");
    final long seed;
    final NoiseGeneratorOctaves low, high, main, depth;
    final NoiseGeneratorPerlin surface;
    final MapGenBase caves, ravines;
    private final Object liveCaves, liveRavines;
    private final boolean betterCaves, betterRavines;
    private boolean carversPrepared;
    private Object sharedBetterConfig;
    private Object sharedWaterRegion;
    final int mask, minRadius, maxRadius;
    final float cityChance;
    private final int groundLevel, railDungeonCeiling;
    private final float cityThreshold, maxCityBiomeFactor;
    private final float highwayMainScale, highwaySecondaryScale, highwayFactor;
    private final NoiseGeneratorPerlin highwayX, highwayZ;

    static LostWilderness match(WorldServer source, boolean cyclops) {
        Object gen = source.getChunkProvider().chunkGenerator;
        if (!gen.getClass().getName().equals(ROOT + "LostCityChunkGenerator")) {
            return null;
        }
        try {
            return new LostWilderness(source, gen, cyclops);
        } catch (ReflectiveOperationException | UnsupportedOperationException ignored) {
            return null; // Unrecognized generator/profile: loaded evidence remains available.
        }
    }

    private LostWilderness(WorldServer source, Object gen, boolean cyclops) throws ReflectiveOperationException {
        Object p = field(gen, "profile");
        groundLevel = (int) field(p, "GROUNDLEVEL");
        seed = (long) field(gen, "seed");
        cityThreshold = (float) field(p, "CITY_THRESSHOLD");
        require(seed == ((source.getSeed() >> 3) ^ 0x7FE293405L) && field(gen, "otherGenerator") == null
            && "chisel_optimized".equals(field(p, "name")) &&
            ((Enum<?>) field(p, "LANDSCAPE_TYPE")).name().equals("DEFAULT")
            && "".equals(field(p, "GENERATOR_OPTIONS")) && "minecraft:stone".equals(field(p, "BASE_BLOCK"))
            && "minecraft:water".equals(field(p, "LIQUID_BLOCK")) && source.getSeaLevel() == 63
            && groundLevel - (int) field(p, "WATERLEVEL_OFFSET") == 63
            && (float) field(p, "EXPLOSION_CHANCE") == 0 && (float) field(p, "MINI_EXPLOSION_CHANCE") == 0
            && cityThreshold > 0 && (int) field(p, "MAX_CAVE_HEIGHT") == 128);
        Class<?> assets = Class.forName(ROOT + "lost.cityassets.AssetRegistries");
        for (String key : new String[]{"PREDEFINED_CITIES", "PREDEFINED_HIGHWAYS"}) {
            Object registry = assets.getField(key).get(null);
            for (Object asset : (Iterable<?>) registry.getClass().getMethod("getIterable").invoke(registry)) {
                require(
                    (int) asset.getClass().getMethod("getDimension").invoke(asset) != source.provider.getDimension());
            }
        }
        maxCityBiomeFactor = cyclops ? maxCityBiomeFactor(p) : 0;
        railDungeonCeiling = cyclops ? railDungeonCeiling(assets, p) : 0;
        cityChance = (float) field(p, "CITY_CHANCE");
        mask = (int) field(p, "HIGHWAY_DISTANCE_MASK");
        highwayMainScale = (float) field(p, "HIGHWAY_MAINPERLIN_SCALE");
        highwaySecondaryScale = (float) field(p, "HIGHWAY_SECONDARYPERLIN_SCALE");
        highwayFactor = (float) field(p, "HIGHWAY_PERLIN_FACTOR");
        highwayX = mask > 0 ? new NoiseGeneratorPerlin(new Random(seed), 4) : null;
        highwayZ = mask > 0 ? new NoiseGeneratorPerlin(new Random(seed ^ 0x346762DBL), 4) : null;
        minRadius = (int) field(p, "CITY_MINRADIUS");
        maxRadius = (int) field(p, "CITY_MAXRADIUS");
        require(minRadius > 0 && minRadius < maxRadius && maxRadius <= 256);
        // These exact vanilla noise classes only read their permutation tables and fill caller-owned buffers.
        Object t = field(gen, "terrainGenerator");
        high = noise(t, "maxLimitPerlinNoise", NoiseGeneratorOctaves.class);
        low = noise(t, "minLimitPerlinNoise", NoiseGeneratorOctaves.class);
        main = noise(t, "mainPerlinNoise", NoiseGeneratorOctaves.class);
        depth = noise(t, "depthNoise", NoiseGeneratorOctaves.class);
        surface = noise(t, "surfaceNoise", NoiseGeneratorPerlin.class);
        liveCaves = (boolean) field(p, "GENERATE_CAVES") ? field(gen, "caveGenerator") : null;
        liveRavines = (boolean) field(p, "GENERATE_RAVINES") ? field(gen, "ravineGenerator") : null;
        caves = liveCaves != null ? carver(liveCaves, true) : null;
        ravines = liveRavines != null ? carver(liveRavines, false) : null;
        betterCaves = caves != null && caves.getClass().getName().equals(BETTER + "MapGenBetterCaves");
        betterRavines = ravines != null && ravines.getClass().getName().equals(BETTER + "ravine.MapGenBetterRavine");
        carversPrepared = !betterCaves && !betterRavines;
    }

    boolean carversReady() {
        return carversPrepared;
    }

    /**
     * 复用真实世界只读的 BetterCaves 配置与水体区控制器，避免每次搜索重复初始化并刷屏日志。
     * 若真实世界尚未生成区块导致字段为空，则分步加载并在洞穴与峡谷间共享。
     */
    boolean stepPrepareCarvers(World simWorld) {
        if (carversPrepared) {
            return true;
        }
        try {
            Class<?> utils = Class.forName(BETTER_ROOT + "util.BetterCavesUtils");
            Method whitelisted = utils.getMethod("isDimensionWhitelisted", int.class);
            int dim = simWorld.provider.getDimension();
            if (!(boolean) whitelisted.invoke(null, dim)) {
                carversPrepared = true;
                return true;
            }
            if (sharedBetterConfig == null || sharedWaterRegion == null) {
                if (sharedBetterConfig == null) {
                    sharedBetterConfig = readIfPresent(liveCaves, "config");
                    if (sharedBetterConfig == null) {
                        sharedBetterConfig = readIfPresent(liveRavines, "config");
                    }
                }
                if (sharedWaterRegion == null) {
                    sharedWaterRegion = readIfPresent(liveCaves, "waterRegionController");
                    if (sharedWaterRegion == null) {
                        sharedWaterRegion = readIfPresent(liveRavines, "waterRegionController");
                    }
                }
            }
            if (sharedBetterConfig == null) {
                Class<?> loader = Class.forName(BETTER_ROOT + "config.io.ConfigLoader");
                sharedBetterConfig = loader.getMethod("loadConfigFromFileForDimension", int.class).invoke(null, dim);
                return false;
            }
            Class<?> configType = Class.forName(BETTER_ROOT + "config.util.ConfigHolder");
            if (sharedWaterRegion == null) {
                Class<?> waterType = Class.forName(BETTER + "WaterRegionController");
                sharedWaterRegion = waterType.getConstructor(World.class, configType)
                    .newInstance(simWorld, sharedBetterConfig);
                return false;
            }
            if (betterCaves) {
                Class<?> caveCtrl = Class.forName(BETTER + "CaveCarverController");
                Class<?> cavernCtrl = Class.forName(BETTER + "CavernCarverController");
                Object cc = caveCtrl.getConstructor(World.class, configType).newInstance(simWorld, sharedBetterConfig);
                Object cnc = cavernCtrl.getConstructor(World.class, configType)
                    .newInstance(simWorld, sharedBetterConfig);
                MAP_GEN_WORLD.set(caves, simWorld);
                writeField(caves, "config", sharedBetterConfig);
                writeField(caves, "waterRegionController", sharedWaterRegion);
                writeField(caves, "caveCarverController", cc);
                writeField(caves, "cavernCarverController", cnc);
            }
            if (betterRavines) {
                MAP_GEN_WORLD.set(ravines, simWorld);
                writeField(ravines, "config", sharedBetterConfig);
                writeField(ravines, "waterRegionController", sharedWaterRegion);
            }
        } catch (ReflectiveOperationException ignored) {
            // 字段不匹配时退回原生 initialize()，不中断搜索。
        }
        carversPrepared = true;
        return true;
    }

    private static Object readIfPresent(Object owner, String name) {
        if (owner == null) {
            return null;
        }
        try {
            return field(owner, name);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static void writeField(Object owner, String name, Object value) throws ReflectiveOperationException {
        for (Class<?> c = owner.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.set(owner, value);
                return;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static float maxCityBiomeFactor(Object profile) throws ReflectiveOperationException {
        float max = (float) field(profile, "CITY_DEFAULT_BIOME_FACTOR");
        for (String entry : (String[]) field(profile, "CITY_BIOME_FACTORS")) {
            String[] pair = StringUtils.split(entry, '=');
            if (pair.length >= 2) {
                try {
                    max = Math.max(max, Float.parseFloat(pair[1]));
                } catch (NumberFormatException ignored) {
                    // Lost Cities also skips malformed factors.
                }
            }
        }
        require(Float.isFinite(max));
        return Math.max(max, 0);
    }

    // Rail dungeons are placed at GROUNDLEVEL - 18. Read actual registered part heights, including custom assets.
    private int railDungeonCeiling(Class<?> assets, Object profile) throws ReflectiveOperationException {
        int base = groundLevel - 18;
        if (!(boolean) field(profile, "RAILWAYS_ENABLED") || (float) field(profile, "RAILWAY_DUNGEON_CHANCE") <= 0) {
            return base;
        }
        Object styles = assets.getField("CITYSTYLES").get(null);
        Object parts = assets.getField("PARTS").get(null);
        Set<Object> dungeons = new HashSet<>();
        for (Object style : (Iterable<?>) styles.getClass().getMethod("getIterable").invoke(styles)) {
            for (Object item : (Iterable<?>) field(style, "railDungeonSelector")) {
                dungeons.add(((Pair<?, ?>) item).getRight());
            }
        }
        int height = 0;
        for (Object part : (Iterable<?>) parts.getClass().getMethod("getIterable").invoke(parts)) {
            if (dungeons.contains(part.getClass().getMethod("getName").invoke(part))) {
                height = Math.max(height, (int) part.getClass().getMethod("getSliceCount").invoke(part));
            }
        }
        return base + height;
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        for (Class<?> c = owner.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(owner);
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static <T> T noise(Object owner, String name, Class<T> type) throws ReflectiveOperationException {
        Object value = field(owner, name);
        require(value != null && value.getClass() == type);
        return type.cast(value);
    }

    private static MapGenBase carver(Object live, boolean cave) throws ReflectiveOperationException {
        // At MAX_CAVE_HEIGHT=128 LostGenCaves uses vanilla's nextInt(120) + 8.
        MapGenBase local = cave ? new MapGenCaves() : new MapGenRavine();
        String nativeType = cave ? ROOT + "LostGenCaves" : MapGenRavine.class.getName();
        if (live.getClass().getName().equals(nativeType)) {
            return local;
        }
        require(live.getClass().getName().equals(BETTER + (cave ? "MapGenBetterCaves" : "ravine.MapGenBetterRavine")));
        require(field(live, cave ? "defaultCaveGen" : "defaultRavineGen").getClass().getName().equals(nativeType));
        Constructor<InitMapGenEvent> ctor =
            InitMapGenEvent.class.getDeclaredConstructor(InitMapGenEvent.EventType.class, MapGenBase.class);
        ctor.setAccessible(true);
        InitMapGenEvent event =
            ctor.newInstance(cave ? InitMapGenEvent.EventType.CAVE : InitMapGenEvent.EventType.RAVINE, local);
        return (MapGenBase) live.getClass().getConstructor(InitMapGenEvent.class).newInstance(event);
    }

    private static void require(boolean supported) {
        if (!supported) {
            throw new UnsupportedOperationException();
        }
    }

    boolean wilderness(int x, int z) {
        return !railway(x, z) && !besideRailway(z) && outsideHighway(x, z)
            && outsideCity(seed, minRadius, maxRadius, cityChance, x, z, 0, 1);
    }

    static boolean wilderness(long seed, int mask, int min, int max, float chance, int x, int z) {
        return !railway(x, z) && !besideRailway(z) && outsideHighwayGrid(mask, x, z)
            && outsideCity(seed, min, max, chance, x, z, 0, 1);
    }

    boolean cyclopsTerrain(int x, int z) {
        return !railway(x, z) && outsideHighway(x, z)
            && outsideCity(seed, minRadius, maxRadius, cityChance, x, z, cityThreshold, maxCityBiomeFactor);
    }

    boolean cyclopsSurface(BlockPos surface) {
        return aboveRailDungeon(surface.down(), railDungeonCeiling);
    }

    boolean cyclopsCorner(BlockPos corner) {
        // The (±10, ±10) probes land at local coordinates 2 or 14. Bridge supports occupy
        // the center or ends, and the deck starts at groundLevel + 1.
        return corner.getY() <= groundLevel && aboveRailDungeon(corner, railDungeonCeiling);
    }

    private static boolean aboveRailDungeon(BlockPos point, int ceiling) {
        return !besideRailway(point.getZ() >> 4) || point.getY() >= ceiling;
    }

    private static boolean railway(int x, int z) {
        return Math.floorMod(x + 1, 10) == 5 || Math.floorMod(z + 1, 10) == 0;
    }

    private static boolean besideRailway(int z) {
        int row = Math.floorMod(z + 1, 10);
        return row == 1 || row == 9;
    }

    private boolean outsideHighway(int x, int z) {
        if (mask <= 0) {
            return true;
        }
        if (highwayX == null || highwayZ == null) {
            return outsideHighwayGrid(mask, x, z);
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int cx = x + dx, cz = z + dz;
                if ((cz & mask) == 0
                        && highwayX.getValue(cx / highwayMainScale, cz / highwaySecondaryScale) > highwayFactor
                    || (cx & mask) == 0
                        && highwayZ.getValue(cx / highwaySecondaryScale, cz / highwayMainScale) > highwayFactor) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean outsideHighwayGrid(int mask, int x, int z) {
        for (int i = -1; mask > 0 && i <= 1; i++) {
            if (((x + i) & mask) == 0 || ((z + i) & mask) == 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean outsideCity(long seed, int min, int max, float chance, int x, int z,
            float threshold, float maxBiomeFactor) {
        // The generator can flatten terrain next to a city. Bound the summed city influence
        // on each of the 3x3 chunks without asking Lost Cities to fill its layout caches.
        float[] factors = threshold > 0 ? new float[9] : null;
        int reach = (max + 15) / 16 + 1;
        Random r = new Random(0);
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                long cx = x + dx, cz = z + dz;
                r.setSeed(seed + cz * 797003437L + cx * 295075153L);
                r.nextFloat();
                r.nextFloat();
                if (r.nextFloat() >= chance) {
                    continue;
                }
                r.setSeed(seed + cz * 100001653L + cx * 295075153L);
                r.nextFloat();
                r.nextFloat();
                int radius = min + r.nextInt(max - min);
                int ax = Math.max(0, Math.abs(dx) - 1) * 16, az = Math.max(0, Math.abs(dz) - 1) * 16;
                int radiusSq = radius * radius;
                if (ax * ax + az * az >= radiusSq) {
                    continue;
                }
                if (factors == null) {
                    return false;
                }
                for (int nx = -1; nx <= 1; nx++) {
                    for (int nz = -1; nz <= 1; nz++) {
                        int px = (dx - nx) * 16, pz = (dz - nz) * 16;
                        int distSq = px * px + pz * pz;
                        if (distSq < radiusSq) {
                            int i = (nx + 1) * 3 + nz + 1;
                            factors[i] += (radius - (float) Math.sqrt(distSq)) / radius;
                            if (factors[i] * maxBiomeFactor > threshold) {
                                return false;
                            }
                        }
                    }
                }
            }
        }
        return true;
    }
}
