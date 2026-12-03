package com.shiver.structurecompasslegacy.compat.iceandfire;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;

import com.shiver.structurecompasslegacy.api.SearchContext;
import com.shiver.structurecompasslegacy.compat.netherapi.NetherApiModule;

import net.minecraft.init.Biomes;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.border.WorldBorder;
import net.minecraftforge.common.BiomeDictionary;

import static net.minecraftforge.common.BiomeDictionary.Type.*;
import static com.shiver.structurecompasslegacy.compat.iceandfire.IceLandmark.*;

/**
 * Follows WorldGenEvents up to the first feature whose random consumption we cannot reproduce.
 */
final class IcePlacement {
    private static final int SKIP_GORGON = 1, SKIP_CYCLOPS = 2, SKIP_PIXIES = 4, SKIP_ROOSTS = 8;
    private final long seed, seedX, seedZ;
    private final Random random = new Random(0);
    private final int spawnX, spawnZ;
    private final Function<String, BlockPos> previous;
    private final Map<Biome, Rules> biomeRules = new IdentityHashMap<>();
    private final Set<ResourceLocation> pixieBiomes = new HashSet<>();
    private final Map<IceLandmark, List<Biome>> candidates = new EnumMap<>(IceLandmark.class);
    private final Map<IceLandmark, List<Biome>> competitors = new EnumMap<>(IceLandmark.class);
    private final boolean dragons, structures;

    // 缓存本次搜索期间不变的配置项，避免在热循环中反复做字符串哈希查找和拆箱。
    private final int worldGenDistance;
    private final double spacingSq;
    private final double dangerousLimitSq;
    private final boolean pixieWhitelist;
    private final boolean spawnGorgons;
    private final int spawnGorgonsBound;
    private final boolean generateSirenIslands;
    private final int generateSirenBound;
    private final boolean generateCyclopsCaves;
    private final int spawnCyclopsCaveBound;
    private final boolean generateWanderingCyclops;
    private final int spawnWanderingCyclopsBound;
    private final boolean spawnPixies;
    private final int spawnPixiesBound;
    private final boolean generateDragonRoosts;
    private final int generateDragonRoostChance;
    private final boolean generateDragonSkeletons;
    private final int generateDragonSkeletonBound;
    private final boolean spawnHippocampus;
    private final int hippocampusSpawnBound;
    private final boolean spawnSeaSerpents;
    private final int seaSerpentSpawnBound;
    private final boolean spawnStymphalianBirds;
    private final int stymphalianBirdSpawnBound;
    private final boolean generateDragonDens;
    private final int generateDragonDenChance;
    private final boolean generateSilverOre;
    private final boolean generateCopperOre;
    private final boolean generateSapphireOre;
    private final boolean generateAmythestOre;
    private final boolean generateMyrmexColonies;
    private final int myrmexColonyGenChance;
    private final boolean generateMausoleums;
    private final int generateMausoleumBound;

    static IcePlacement forSearch(SearchContext context, IceAndFireModule config) {
        if (!NetherApiModule.hasExistingSpawn(context.source)) {
            return null;
        }
        BlockPos spawn = context.source.provider.getSpawnPoint();
        WorldBorder border = context.source.getWorldBorder();
        // Match World.getSpawnPoint's X/Z fallback without loading terrain just to obtain Y.
        if (!border.contains(spawn)) {
            spawn = new BlockPos(border.getCenterX(), 0, border.getCenterZ());
        }
        return new IcePlacement(context, config, spawn);
    }

    private IcePlacement(SearchContext context, IceAndFireModule config, BlockPos spawn) {
        this(context.seed, spawn, config.snapshot(), config.allows(context.dimension, true),
            config.allows(context.dimension, false), config::last);
    }

    IcePlacement(long seed, BlockPos spawn, Map<String, Object> settings, boolean dragons, boolean structures,
            Function<String, BlockPos> previous) {
        this.seed = seed;
        this.spawnX = spawn.getX();
        this.spawnZ = spawn.getZ();
        this.dragons = dragons;
        this.structures = structures;
        this.previous = previous;
        Random initial = new Random(seed);
        // 与 Forge generateWorld 保持相同的移位优先级和 long 溢出规则。
        seedX = initial.nextLong() >> 3;
        seedZ = initial.nextLong() >> 3;
        String[] blacklist = (String[]) settings.get("pixieVillageBiomeBlacklist");
        if (blacklist != null) {
            for (String id : blacklist) {
                pixieBiomes.add(new ResourceLocation(id));
            }
        }
        worldGenDistance = readInt(settings, "worldGenDistance");
        spacingSq = (double) (worldGenDistance * worldGenDistance);
        int limit = readInt(settings, "dangerousWorldGenDistanceLimit");
        dangerousLimitSq = (double) (limit * limit);
        pixieWhitelist = readFlag(settings, "pixieVillageBiomeBlacklistIsWhitelist");
        spawnGorgons = readFlag(settings, "spawnGorgons");
        spawnGorgonsBound = readInt(settings, "spawnGorgonsChance") + 1;
        generateSirenIslands = readFlag(settings, "generateSirenIslands");
        generateSirenBound = readInt(settings, "generateSirenChance") + 1;
        generateCyclopsCaves = readFlag(settings, CYCLOPS_CAVE.setting);
        spawnCyclopsCaveBound = readInt(settings, "spawnCyclopsCaveChance") + 1;
        generateWanderingCyclops = readFlag(settings, "generateWanderingCyclops");
        spawnWanderingCyclopsBound = readInt(settings, "spawnWanderingCyclopsChance") + 1;
        spawnPixies = readFlag(settings, "spawnPixies");
        spawnPixiesBound = readInt(settings, "spawnPixiesChance") + 1;
        generateDragonRoosts = readFlag(settings, "generateDragonRoosts");
        generateDragonRoostChance = readInt(settings, "generateDragonRoostChance");
        generateDragonSkeletons = readFlag(settings, "generateDragonSkeletons");
        generateDragonSkeletonBound = readInt(settings, "generateDragonSkeletonChance") + 1;
        spawnHippocampus = readFlag(settings, "spawnHippocampus");
        hippocampusSpawnBound = readInt(settings, "hippocampusSpawnChance") + 1;
        spawnSeaSerpents = readFlag(settings, "spawnSeaSerpents");
        seaSerpentSpawnBound = readInt(settings, "seaSerpentSpawnChance") + 1;
        spawnStymphalianBirds = readFlag(settings, "spawnStymphalianBirds");
        stymphalianBirdSpawnBound = readInt(settings, "stymphalianBirdSpawnChance") + 1;
        generateDragonDens = readFlag(settings, "generateDragonDens");
        generateDragonDenChance = readInt(settings, "generateDragonDenChance");
        generateSilverOre = readFlag(settings, "generateSilverOre");
        generateCopperOre = readFlag(settings, "generateCopperOre");
        generateSapphireOre = readFlag(settings, "generateSapphireOre");
        generateAmythestOre = readFlag(settings, "generateAmythestOre");
        generateMyrmexColonies = readFlag(settings, "generateMyrmexColonies");
        myrmexColonyGenChance = readInt(settings, "myrmexColonyGenChance");
        generateMausoleums = readFlag(settings, "generateMausoleums");
        generateMausoleumBound = readInt(settings, "generateMausoleumChance") + 1;
    }

    private static boolean readFlag(Map<String, Object> settings, String key) {
        Object value = settings.get(key);
        return value instanceof Boolean && (Boolean) value;
    }

    private static int readInt(Map<String, Object> settings, String key) {
        Object value = settings.get(key);
        return value instanceof Integer ? (Integer) value : 0;
    }

    // Horizontally distant implies distant in 3D for any future terrain height. For ambiguous
    // spacing, abandon this candidate rather than guessing whether a preceding roll was consumed.
    private boolean clear(String field, int px, int pz, boolean ignoreSpacing) {
        BlockPos last = ignoreSpacing ? null : previous.apply(field);
        if (last == null) {
            return true;
        }
        long dx = (long) px - last.getX();
        long dz = (long) pz - last.getZ();
        return dx * dx + dz * dz >= spacingSq;
    }

    // Returns the native anchor column; underground Y is the actual native draw, not a surface estimate.
    BlockPos predict(IceLandmark kind, Biome b, BlockPos p) {
        return predict(kind, b, p, null);
    }

    static final class MausoleumRoll {
        EnumFacing facing;
    }

    BlockPos predict(IceLandmark kind, Biome b, BlockPos p, MausoleumRoll tomb) {
        return predict(kind, b, p, tomb, false, 0, null);
    }

    BlockPos predictSaved(IceLandmark kind, Biome b, BlockPos p) {
        BlockPos found = predict(kind, b, p, null, true, 0, null);
        if (found == null && structures && spawnGorgons && rules(b).beach) {
            found = predict(kind, b, p, null, true, SKIP_GORGON, null);
        }
        return found;
    }

    boolean competes(IceLandmark kind, Biome targetBiome, Biome otherBiome, BlockPos other) {
        // 邻近候选不能用当前 last 排除：探索过程中 last 会被别的区块改变。
        Rules b = rules(otherBiome);
        int options = structures && spawnGorgons && b.beach ? SKIP_GORGON : 0;
        if (kind != SIREN_ISLAND && kind != CYCLOPS_CAVE) {
            if (generateWanderingCyclops && b.plains) {
                options |= SKIP_CYCLOPS;
            }
            if (structures && spawnPixies && b.pixie) {
                options |= SKIP_PIXIES;
            }
            if (dragons && generateDragonRoosts) {
                options |= SKIP_ROOSTS;
            }
        }
        // 这些前置分支在间距不满足时连概率都不抽；枚举允许/跳过的原生路径。
        int px = other.getX(), pz = other.getZ();
        for (int skipped = 0; skipped <= options; skipped++) {
            if ((skipped & ~options) == 0
                && predictMatches(kind, otherBiome, px, pz, skipped, targetBiome)) {
                return true;
            }
        }
        return false;
    }

    boolean mayPredict(IceLandmark kind, int x, int z) {
        if (!globallyEnabled(kind)) {
            return false;
        }
        int px = x * 16 + 8, pz = z * 16 + 8;
        if (kind != MAUSOLEUM && !isFar(px, pz)) {
            return false;
        }
        List<Biome> list = candidates.computeIfAbsent(kind, this::candidateBiomes);
        for (int i = 0, n = list.size(); i < n; i++) {
            if (predictMatches(kind, list.get(i), px, pz, 0, null)) {
                return true;
            }
        }
        return false;
    }

    boolean mayCompete(IceLandmark kind, Biome targetBiome, BlockPos center) {
        List<Biome> list = competitors.computeIfAbsent(kind, this::competeProfiles);
        for (int i = 0, n = list.size(); i < n; i++) {
            if (competes(kind, targetBiome, list.get(i), center)) {
                return true;
            }
        }
        return false;
    }

    private boolean globallyEnabled(IceLandmark kind) {
        switch (kind) {
            case SIREN_ISLAND:
                return structures && generateSirenIslands;
            case CYCLOPS_CAVE:
                return structures && generateCyclopsCaves;
            case FIRE_ROOST:
            case ICE_ROOST:
            case LIGHTNING_ROOST:
                return dragons && generateDragonRoosts;
            case FIRE_CAVE:
            case ICE_CAVE:
            case LIGHTNING_CAVE:
                return dragons && generateDragonDens;
            case MAUSOLEUM:
                return structures && generateMausoleums && !generateSilverOre && !generateCopperOre;
            default:
                return true;
        }
    }

    private boolean isFar(int px, int pz) {
        long dx = (long) px - spawnX, dz = (long) pz - spawnZ;
        return dx * dx + dz * dz > dangerousLimitSq;
    }

    private List<Biome> candidateBiomes(IceLandmark kind) {
        List<Biome> result = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (Biome biome : Biome.REGISTRY) {
            if (eligible(kind, biome) && seen.add(profileKey(kind, biome, false))) {
                result.add(biome);
            }
        }
        return result;
    }

    private List<Biome> competeProfiles(IceLandmark kind) {
        List<Biome> result = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (Biome biome : Biome.REGISTRY) {
            if (seen.add(profileKey(kind, biome, true))) {
                result.add(biome);
            }
        }
        return result;
    }

    /** 只打包当前结构在 predict/competes 路径上实际会读取到的群系位，减少多模组群系下的重复试算。 */
    private int profileKey(IceLandmark kind, Biome biome, boolean compete) {
        Rules b = rules(biome);
        int key = 0;
        if (structures && spawnGorgons && b.beach) {
            key |= 1;
        }
        if (generateSirenIslands && b.ocean && !b.cold) {
            key |= 1 << 1;
        }
        if (kind == SIREN_ISLAND) {
            return key;
        }
        if (generateCyclopsCaves && b.beach) {
            key |= 1 << 2;
        }
        if (generateWanderingCyclops && b.plains) {
            key |= 1 << 3;
        }
        if (kind == CYCLOPS_CAVE) {
            return key;
        }
        if (structures && spawnPixies && b.pixie) {
            key |= 1 << 4;
        }
        if (dragons && generateDragonRoosts) {
            if (b.hills || b.mountain && !b.snowy) {
                key |= 1 << 5;
            }
            if (b.fire && biome != Biomes.ICE_PLAINS) {
                key |= 1 << 6;
            }
            if (b.ice) {
                key |= 1 << 7;
            }
            if (b.lightning) {
                key |= 1 << 8;
            }
        }
        if (kind.roost()) {
            return key;
        }
        if (compete && eligibleFamily(kind, biome)) {
            key |= 1 << 9;
        }
        if (dragons && generateDragonSkeletons) {
            if (b.dry && b.sandy) {
                key |= 1 << 10;
            }
            if (b.ice) {
                key |= 1 << 11;
            }
            if (b.lightning) {
                key |= 1 << 12;
            }
        }
        if (spawnHippocampus && b.ocean) {
            key |= 1 << 13;
        }
        if (spawnSeaSerpents && b.ocean) {
            key |= 1 << 14;
        }
        if (spawnStymphalianBirds && b.swamp) {
            key |= 1 << 15;
        }
        if (dragons && generateDragonDens) {
            if (b.hills || b.mountain) {
                key |= 1 << 16;
            }
            if (b.fire && !b.beach) {
                key |= 1 << 17;
            }
            if (b.ice && !b.beach) {
                key |= 1 << 18;
            }
            if (b.lightning) {
                key |= 1 << 19;
            }
        }
        if (kind.material != null) {
            return key;
        }
        if (generateSapphireOre && b.snowy) {
            key |= 1 << 20;
        }
        if (generateAmythestOre && b.savanna) {
            key |= 1 << 21;
        }
        if (generateMyrmexColonies && (b.jungle || b.hot && b.dry && b.sandy)) {
            key |= 1 << 22;
        }
        if (dragons) {
            if (b.ice) {
                key |= 1 << 23;
            }
            if (b.hot && b.sandy) {
                key |= 1 << 24;
            }
            if (b.nether) {
                key |= 1 << 25;
            }
            if (b.lightning) {
                key |= 1 << 26;
            }
        }
        if (structures && generateMausoleums && b.ice) {
            key |= 1 << 27;
        }
        return key;
    }

    private boolean predictMatches(IceLandmark kind, Biome b, int px, int pz, int skipped, Biome targetBiome) {
        if (targetBiome == null && !eligible(kind, b)) {
            return false;
        }
        Random r = random;
        r.setSeed((seedX * (px >> 4) + seedZ * (pz >> 4)) ^ seed);
        boolean far = isFar(px, pz);
        if (targetBiome == null && kind == CYCLOPS_CAVE && !far) {
            return false;
        }
        Rules rules = rules(b);
        boolean beach = rules.beach, ocean = rules.ocean, cold = rules.cold, snowy = rules.snowy;
        boolean swamp = rules.swamp, jungle = rules.jungle, savanna = rules.savanna;
        boolean lightning = rules.lightning;

        if ((skipped & SKIP_GORGON) == 0 && structures && beach && spawnGorgons
            && r.nextInt(spawnGorgonsBound) == 0) {
            return interruptedHit(kind, targetBiome, b, "lastGorgonTemple");
        }
        if (far && ocean && !cold && generateSirenIslands && r.nextInt(generateSirenBound) == 0 && structures) {
            return kind == SIREN_ISLAND || interruptedHit(kind, targetBiome, b, SIREN_ISLAND.last);
        }
        if (kind == SIREN_ISLAND) {
            return false;
        }
        if (far && beach && generateCyclopsCaves && r.nextInt(spawnCyclopsCaveBound) == 0 && structures) {
            return kind == CYCLOPS_CAVE || interruptedHit(kind, targetBiome, b, CYCLOPS_CAVE.last);
        }
        boolean wandering = far && wanderingCyclops(rules);
        if (kind == CYCLOPS_CAVE) {
            return targetBiome != null && wandering && r.nextInt(spawnWanderingCyclopsBound) == 0;
        }
        if ((skipped & SKIP_CYCLOPS) == 0 && wandering && r.nextInt(spawnWanderingCyclopsBound) == 0) {
            return interruptedHit(kind, targetBiome, b, CYCLOPS_CAVE.last);
        }
        if ((skipped & SKIP_PIXIES) == 0 && far && structures && spawnPixies && rules.pixie
            && r.nextInt(spawnPixiesBound) == 0) {
            return interruptedHit(kind, targetBiome, b, "lastPixieVillage");
        }

        boolean fire = rules.fire;
        boolean hills = rules.hills, mountain = rules.mountain;
        if ((skipped & SKIP_ROOSTS) == 0 && far && dragons && generateDragonRoosts) {
            int bound = generateDragonRoostChance * (hills || mountain && !snowy ? 1 : 2) + 1;
            if (fire && b != Biomes.ICE_PLAINS && r.nextInt(bound) == 0) {
                return kind == FIRE_ROOST || interruptedHit(kind, targetBiome, b, FIRE_ROOST.last);
            }
            if (cold && snowy && r.nextInt(bound) == 0) {
                return kind == ICE_ROOST || interruptedHit(kind, targetBiome, b, FIRE_ROOST.last);
            }
            if (lightning && r.nextInt(bound) == 0) {
                return kind == LIGHTNING_ROOST || interruptedHit(kind, targetBiome, b, FIRE_ROOST.last);
            }
        }
        if (kind.roost() || targetBiome != null && !eligibleFamily(kind, b)) {
            return false;
        }
        if (dragons && generateDragonSkeletons) {
            if (rules.dry && rules.sandy) {
                skeleton(r);
            }
            if (cold && snowy) {
                skeleton(r);
            }
            if (lightning) {
                skeleton(r);
            }
        }
        if (ocean && spawnHippocampus && r.nextInt(hippocampusSpawnBound) == 0) {
            return interruptedHit(kind, targetBiome, b, null);
        }
        if (ocean && spawnSeaSerpents && r.nextInt(seaSerpentSpawnBound) == 0) {
            return interruptedHit(kind, targetBiome, b, null);
        }
        if (far && swamp && spawnStymphalianBirds && r.nextInt(stymphalianBirdSpawnBound) == 0) {
            return interruptedHit(kind, targetBiome, b, null);
        }
        if (far && dragons && generateDragonDens) {
            int bound = generateDragonDenChance * (hills || mountain ? 1 : 2) + 1;
            if (fire && !beach && r.nextInt(bound) == 0) {
                return kind == FIRE_CAVE || targetBiome != null;
            }
            if (cold && snowy && !beach && r.nextInt(bound) == 0) {
                return kind == ICE_CAVE || targetBiome != null;
            }
            if (lightning && r.nextInt(bound) == 0) {
                return kind == LIGHTNING_CAVE || targetBiome != null;
            }
        }
        if (kind.material != null) {
            return false;
        }
        if (generateSilverOre || generateCopperOre) {
            return false;
        }
        if (snowy && generateSapphireOre) {
            consumeOre(r);
        }
        if (savanna && generateAmythestOre) {
            consumeOre(r);
        }
        if (generateMyrmexColonies && r.nextInt(myrmexColonyGenChance) == 0
            && far && structures && (jungle || rules.hot && rules.dry && rules.sandy)) {
            return false;
        }
        if (dragons) {
            if (cold && snowy) {
                r.nextInt(15);
            }
            if (rules.hot && rules.sandy) {
                r.nextInt(15);
            }
            if (rules.nether) {
                r.nextInt(15);
            }
            if (lightning) {
                r.nextInt(15);
            }
        }
        return structures && cold && snowy && generateMausoleums && r.nextInt(generateMausoleumBound) == 0;
    }

    private BlockPos predict(IceLandmark kind, Biome b, BlockPos p, MausoleumRoll tomb,
            boolean ignoreSpacing, int skipped, Biome targetBiome) {
        if (targetBiome == null && !eligible(kind, b)) {
            return null;
        }
        int px = p.getX(), pz = p.getZ();
        Random r = random;
        r.setSeed((seedX * (px >> 4) + seedZ * (pz >> 4)) ^ seed);
        boolean far = isFar(px, pz);
        if (targetBiome == null && kind == CYCLOPS_CAVE && !far) {
            return null;
        }
        Rules rules = rules(b);
        boolean beach = rules.beach, ocean = rules.ocean, cold = rules.cold, snowy = rules.snowy;
        boolean swamp = rules.swamp, jungle = rules.jungle, savanna = rules.savanna;
        boolean lightning = rules.lightning;

        if ((skipped & SKIP_GORGON) == 0 && structures && beach && spawnGorgons
            && (!clear("lastGorgonTemple", px, pz, ignoreSpacing) || r.nextInt(spawnGorgonsBound) == 0)) {
            return interrupted(kind, targetBiome, b, p, "lastGorgonTemple");
        }
        if (far && ocean && !cold && generateSirenIslands && r.nextInt(generateSirenBound) == 0
            && structures) {
            if (kind == SIREN_ISLAND) {
                return clear(SIREN_ISLAND.last, px, pz, ignoreSpacing) ? p : null;
            }
            return interrupted(kind, targetBiome, b, p, SIREN_ISLAND.last);
        }
        if (kind == SIREN_ISLAND) {
            return null;
        }
        if (far && beach && generateCyclopsCaves && r.nextInt(spawnCyclopsCaveBound) == 0 && structures) {
            if (kind == CYCLOPS_CAVE) {
                return clear(kind.last, px, pz, ignoreSpacing) ? p : null;
            }
            return interrupted(kind, targetBiome, b, p, CYCLOPS_CAVE.last);
        }
        boolean wandering = far && wanderingCyclops(rules);
        if (kind == CYCLOPS_CAVE) {
            // 游荡独眼巨人只会影响间距，不是罗盘的定位目标。
            return targetBiome != null && wandering && r.nextInt(spawnWanderingCyclopsBound) == 0 ? p : null;
        }
        if ((skipped & SKIP_CYCLOPS) == 0 && wandering
            && (!clear(CYCLOPS_CAVE.last, px, pz, ignoreSpacing) || r.nextInt(spawnWanderingCyclopsBound) == 0)) {
            return interrupted(kind, targetBiome, b, p, CYCLOPS_CAVE.last);
        }
        if ((skipped & SKIP_PIXIES) == 0 && far && structures && spawnPixies) {
            if (rules.pixie && (!clear("lastPixieVillage", px, pz, ignoreSpacing) || r.nextInt(spawnPixiesBound) == 0)) {
                return interrupted(kind, targetBiome, b, p, "lastPixieVillage");
            }
        }

        boolean fire = rules.fire;
        boolean hills = rules.hills, mountain = rules.mountain;
        if ((skipped & SKIP_ROOSTS) == 0 && far && dragons && generateDragonRoosts) {
            if (!clear(FIRE_ROOST.last, px, pz, ignoreSpacing)) {
                return null;
            }
            int bound = generateDragonRoostChance * (hills || mountain && !snowy ? 1 : 2) + 1;
            if (fire && b != Biomes.ICE_PLAINS && r.nextInt(bound) == 0) {
                return kind == FIRE_ROOST ? p : interrupted(kind, targetBiome, b, p, FIRE_ROOST.last);
            }
            if (cold && snowy && r.nextInt(bound) == 0) {
                return kind == ICE_ROOST ? p : interrupted(kind, targetBiome, b, p, FIRE_ROOST.last);
            }
            if (lightning && r.nextInt(bound) == 0) {
                return kind == LIGHTNING_ROOST ? p : interrupted(kind, targetBiome, b, p, FIRE_ROOST.last);
            }
        }
        if (kind.roost() || targetBiome != null && !eligibleFamily(kind, b)) {
            return null;
        }
        if (dragons && generateDragonSkeletons) {
            if (rules.dry && rules.sandy) {
                skeleton(r);
            }
            if (cold && snowy) {
                skeleton(r);
            }
            if (lightning) {
                skeleton(r);
            }
        }
        if (ocean && spawnHippocampus && r.nextInt(hippocampusSpawnBound) == 0) {
            return interrupted(kind, targetBiome, b, p, null);
        }
        if (ocean && spawnSeaSerpents && r.nextInt(seaSerpentSpawnBound) == 0) {
            return interrupted(kind, targetBiome, b, p, null);
        }
        if (far && swamp && spawnStymphalianBirds && r.nextInt(stymphalianBirdSpawnBound) == 0) {
            return interrupted(kind, targetBiome, b, p, null);
        }
        if (far && dragons && generateDragonDens) {
            if (!clear(FIRE_CAVE.last, px, pz, ignoreSpacing)) {
                return null;
            }
            int bound = generateDragonDenChance * (hills || mountain ? 1 : 2) + 1;
            if (fire && !beach && r.nextInt(bound) == 0) {
                return kind == FIRE_CAVE || targetBiome != null ? p.up(20 + r.nextInt(20)) : null;
            }
            if (cold && snowy && !beach && r.nextInt(bound) == 0) {
                return kind == ICE_CAVE || targetBiome != null ? p.up(20 + r.nextInt(20)) : null;
            }
            if (lightning && r.nextInt(bound) == 0) {
                return kind == LIGHTNING_CAVE || targetBiome != null ? p.up(20 + r.nextInt(20)) : null;
            }
        }
        if (kind.material != null) {
            return null;
        }
        // Veins consume random inside WorldGenMinable. No guessed RNG offset for modded ore placement.
        if (generateSilverOre || generateCopperOre) {
            return null;
        }
        if (snowy && generateSapphireOre) {
            consumeOre(r);
        }
        if (savanna && generateAmythestOre) {
            consumeOre(r);
        }
        if (generateMyrmexColonies && r.nextInt(myrmexColonyGenChance) == 0
            && far && structures && (jungle || rules.hot && rules.dry && rules.sandy)) {
            return null;
        }
        if (dragons) {
            if (cold && snowy) {
                r.nextInt(15);
            }
            if (rules.hot && rules.sandy) {
                r.nextInt(15);
            }
            if (rules.nether) {
                r.nextInt(15);
            }
            if (lightning) {
                r.nextInt(15);
            }
        }
        if (structures && cold && snowy && generateMausoleums) {
            if (!clear(MAUSOLEUM.last, px, pz, ignoreSpacing)) {
                return null;
            }
            if (r.nextInt(generateMausoleumBound) == 0) {
                int direction = r.nextInt(3); // Native bound is 3, not 4.
                if (tomb != null) {
                    tomb.facing = EnumFacing.byHorizontalIndex(direction);
                }
                return p.add(r.nextInt(8) - 4, 0, r.nextInt(8) - 4);
            }
        }
        return null;
    }

    private void skeleton(Random r) {
        if (r.nextInt(generateDragonSkeletonBound) == 0) {
            r.nextInt(100);
            r.nextBoolean();
            r.nextInt(360);
        }
    }

    private static void consumeOre(Random r) {
        int count = 3 + r.nextInt(6);
        for (int i = 0; i < count; i++) {
            r.nextInt(28);
            r.nextInt(16);
            r.nextInt(16);
        }
    }

    int spacing() {
        return worldGenDistance;
    }

    private BlockPos interrupted(IceLandmark kind, Biome targetBiome, Biome otherBiome, BlockPos p, String field) {
        return interruptedHit(kind, targetBiome, otherBiome, field) ? p : null;
    }

    private boolean interruptedHit(IceLandmark kind, Biome targetBiome, Biome otherBiome, String field) {
        if (targetBiome == null) {
            return false;
        }
        // 前置结构消耗未知随机数时，不能排除其后的同类生成或共享间距分支。
        return eligibleFamily(kind, otherBiome) || affectsPrefix(kind, targetBiome, field);
    }

    private boolean affectsPrefix(IceLandmark kind, Biome biome, String field) {
        Rules b = rules(biome);
        if ("lastGorgonTemple".equals(field)) {
            return structures && spawnGorgons && b.beach;
        }
        if (kind == SIREN_ISLAND) {
            return false;
        }
        if (SIREN_ISLAND.last.equals(field)) {
            return structures && generateSirenIslands && b.ocean && !b.cold;
        }
        if (CYCLOPS_CAVE.last.equals(field)) {
            return structures && generateCyclopsCaves && b.beach || wanderingCyclops(b);
        }
        if ("lastPixieVillage".equals(field)) {
            return structures && spawnPixies && b.pixie;
        }
        return FIRE_ROOST.last.equals(field) && dragons && generateDragonRoosts
            && (b.fire && biome != Biomes.ICE_PLAINS || b.ice || b.lightning);
    }

    private boolean eligibleFamily(IceLandmark kind, Biome biome) {
        if (kind == CYCLOPS_CAVE) {
            return eligible(kind, biome) || wanderingCyclops(rules(biome));
        }
        if (kind.material == null) {
            return eligible(kind, biome);
        }
        return eligible(FIRE_CAVE, biome) || eligible(ICE_CAVE, biome) || eligible(LIGHTNING_CAVE, biome);
    }

    private boolean eligible(IceLandmark kind, Biome biome) {
        Rules b = rules(biome);
        switch (kind) {
            case FIRE_ROOST:
                return b.fire && biome != Biomes.ICE_PLAINS;
            case ICE_ROOST:
                return b.ice;
            case LIGHTNING_ROOST:
                return b.lightning;
            case FIRE_CAVE:
                return b.fire && !b.beach;
            case ICE_CAVE:
                return b.ice && !b.beach;
            case LIGHTNING_CAVE:
                return b.lightning;
            case SIREN_ISLAND:
                return b.ocean && !b.cold;
            case CYCLOPS_CAVE:
                return b.beach;
            case MAUSOLEUM:
                return b.ice;
            default:
                throw new IllegalArgumentException(kind.name());
        }
    }

    private Rules rules(Biome biome) {
        return biomeRules.computeIfAbsent(biome, Rules::new);
    }

    private boolean wanderingCyclops(Rules rules) {
        return rules.plains && generateWanderingCyclops;
    }

    private final class Rules {
        final boolean beach, ocean, cold, snowy, swamp, jungle, savanna, lightning, ice, fire;
        final boolean hills, mountain, plains, dry, sandy, hot, nether, pixie;

        Rules(Biome b) {
            beach = has(b, BEACH);
            ocean = has(b, OCEAN);
            cold = has(b, COLD);
            snowy = has(b, SNOWY);
            swamp = has(b, SWAMP);
            jungle = has(b, JUNGLE);
            savanna = has(b, SAVANNA);
            lightning = jungle || has(b, MESA) || savanna;
            ice = cold && snowy;
            fire = !b.getEnableSnow() && b.getDefaultTemperature() > 0 && !cold && !snowy
                && !has(b, WET) && !ocean && !has(b, RIVER);
            hills = has(b, HILLS);
            mountain = has(b, MOUNTAIN);
            plains = has(b, PLAINS);
            dry = has(b, DRY);
            sandy = has(b, SANDY);
            hot = has(b, HOT);
            nether = has(b, NETHER);
            pixie = pixieBiomes.contains(b.getRegistryName()) == pixieWhitelist;
        }
    }

    private static boolean has(Biome biome, BiomeDictionary.Type type) {
        return BiomeDictionary.hasType(biome, type);
    }
}
