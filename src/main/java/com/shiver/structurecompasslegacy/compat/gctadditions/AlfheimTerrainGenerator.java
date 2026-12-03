package com.shiver.structurecompasslegacy.compat.gctadditions;

import java.util.List;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.shiver.structurecompasslegacy.compat.ModMethod;

import net.minecraft.block.material.Material;
import net.minecraft.entity.EnumCreatureType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkPrimer;
import net.minecraft.world.gen.IChunkGenerator;

/**
 * 跳过 WorldAlfheim 构造区块时同步执行的 3D 水下空洞全图泛洪，
 * 由需要的结构按需分步采样，避免单次区块生成触发慢调用上限。
 */
final class AlfheimTerrainGenerator implements IChunkGenerator {

    static final int SEA_LEVEL = 63;
    static final byte LOW_GROUND = 0;
    static final byte HIGH_GROUND = 1;
    static final byte WATER = 2;

    private final World world;
    private final IChunkGenerator delegate;
    private final ModMethod generateTerrain;
    private final ModMethod replaceReversedForestStone;
    private final Cache<Long, byte[]> cavitySamples = CacheBuilder.newBuilder().maximumSize(128).build();

    AlfheimTerrainGenerator(
            World world,
            IChunkGenerator delegate,
            ModMethod generateTerrain,
            ModMethod replaceReversedForestStone) {
        this.world = world;
        this.delegate = delegate;
        this.generateTerrain = generateTerrain;
        this.replaceReversedForestStone = replaceReversedForestStone;
    }

    @Override
    public Chunk generateChunk(int x, int z) {
        Biome[] biomes = world.getBiomeProvider().getBiomes(null, x * 16, z * 16, 16, 16);
        ChunkPrimer primer = (ChunkPrimer) generateTerrain.call(delegate, x, z, biomes);
        replaceReversedForestStone.call(delegate, primer, biomes);
        Chunk chunk = new Chunk(world, primer, x, z);
        byte[] biomeIds = chunk.getBiomeArray();
        for (int i = 0; i < biomeIds.length; i++) {
            biomeIds[i] = (byte) Biome.getIdForBiome(biomes[i]);
        }
        chunk.generateSkylightMap();
        return chunk;
    }

    byte[] cavityCellsFromChunk(Chunk chunk) {
        long key = ChunkPos.asLong(chunk.x, chunk.z);
        byte[] cached = cavitySamples.getIfPresent(key);
        if (cached != null) {
            return cached;
        }
        byte[] cells = new byte[SEA_LEVEL * 256];
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = 0; y < SEA_LEVEL; y++) {
                    Material material = chunk.getBlockState(x, y, z).getMaterial();
                    cells[cellIndex(x, y, z)] = encodeMaterial(material);
                }
            }
        }
        cavitySamples.put(key, cells);
        return cells;
    }

    boolean hasCachedCavityCells(int chunkX, int chunkZ) {
        return cavitySamples.getIfPresent(ChunkPos.asLong(chunkX, chunkZ)) != null;
    }

    byte[] sampleCavityCells(int chunkX, int chunkZ) {
        long key = ChunkPos.asLong(chunkX, chunkZ);
        byte[] cached = cavitySamples.getIfPresent(key);
        if (cached != null) {
            return cached;
        }
        Biome[] biomes = world.getBiomeProvider().getBiomes(null, chunkX * 16, chunkZ * 16, 16, 16, false);
        ChunkPrimer primer = (ChunkPrimer) generateTerrain.call(delegate, chunkX, chunkZ, biomes);
        byte[] cells = new byte[SEA_LEVEL * 256];
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = 0; y < SEA_LEVEL; y++) {
                    Material material = primer.getBlockState(x, y, z).getMaterial();
                    cells[cellIndex(x, y, z)] = encodeMaterial(material);
                }
            }
        }
        cavitySamples.put(key, cells);
        return cells;
    }

    static int cellIndex(int x, int y, int z) {
        return (x & 15) + (z & 15) * 16 + y * 256;
    }

    private static byte encodeMaterial(Material material) {
        return material == Material.AIR ? LOW_GROUND
                : material == Material.WATER ? WATER : HIGH_GROUND;
    }

    @Override
    public void populate(int x, int z) {
        delegate.populate(x, z);
    }

    @Override
    public boolean generateStructures(Chunk chunkIn, int x, int z) {
        return delegate.generateStructures(chunkIn, x, z);
    }

    @Override
    public List<Biome.SpawnListEntry> getPossibleCreatures(EnumCreatureType creatureType, BlockPos pos) {
        return delegate.getPossibleCreatures(creatureType, pos);
    }

    @Override
    public BlockPos getNearestStructurePos(World worldIn, String structureName, BlockPos position, boolean findUnexplored) {
        return delegate.getNearestStructurePos(worldIn, structureName, position, findUnexplored);
    }

    @Override
    public void recreateStructures(Chunk chunkIn, int x, int z) {
        delegate.recreateStructures(chunkIn, x, z);
    }

    @Override
    public boolean isInsideStructure(World worldIn, String structureName, BlockPos pos) {
        return delegate.isInsideStructure(worldIn, structureName, pos);
    }
}
