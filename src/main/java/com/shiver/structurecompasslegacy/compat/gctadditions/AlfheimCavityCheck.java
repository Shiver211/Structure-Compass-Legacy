package com.shiver.structurecompasslegacy.compat.gctadditions;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.block.material.Material;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.structure.StructureBoundingBox;

/**
 * 与 WorldAlfheim 的 AlfheimShoreline(SEALEVEL, sampleSubmergedCavities) 语义一致的
 * 增量 3D 连通性检查：仅从结构占用范围内海平面以下的空气格出发，每步最多触发一次邻接区块地形采样。
 */
final class AlfheimCavityCheck {

    enum Result {
        RUNNING,
        DRY,
        FLOODED
    }

    private static final int WORLD_LIMIT = 30000000;
    private static final int MAX_SEARCH_CHUNK_RADIUS = 4;
    private static final int MAX_VISITED_CELLS = 65536;
    private static final byte VISITING = 5;
    private static final int MAX_POPS_PER_STEP = 4096;

    private static final int VISIT_OK = 0;
    private static final int VISIT_FLOODED = 1;
    private static final int VISIT_PAUSE = 2;

    private final AlfheimTerrainGenerator terrain;
    private final int originChunkX;
    private final int originChunkZ;
    private final Long2ObjectOpenHashMap<byte[]> sampled = new Long2ObjectOpenHashMap<>();
    private final LongArrayList queue;
    private int head;
    private int remaining = MAX_VISITED_CELLS;
    private boolean sampledInStep;

    private AlfheimCavityCheck(
            AlfheimTerrainGenerator terrain,
            Chunk originChunk,
            LongArrayList seeds) {
        this.terrain = terrain;
        this.originChunkX = originChunk.x;
        this.originChunkZ = originChunk.z;
        byte[] originCells = terrain.cavityCellsFromChunk(originChunk).clone();
        sampled.put(ChunkPos.asLong(originChunkX, originChunkZ), originCells);
        this.queue = new LongArrayList(seeds.size());
        for (int i = 0; i < seeds.size() && remaining > 0; i++) {
            long cell = seeds.getLong(i);
            int x = unpackX(cell);
            int y = unpackY(cell);
            int z = unpackZ(cell);
            int index = AlfheimTerrainGenerator.cellIndex(x, y, z);
            if (originCells[index] == AlfheimTerrainGenerator.LOW_GROUND) {
                originCells[index] = VISITING;
                remaining--;
                queue.add(cell);
            }
        }
    }

    static AlfheimCavityCheck create(
            AlfheimTerrainGenerator terrain,
            Chunk chunk,
            StructureBoundingBox bounds,
            int maxWaterY) {
        int maxCavityY = Math.min(maxWaterY, AlfheimTerrainGenerator.SEA_LEVEL - 1);
        if (bounds.minY > maxCavityY) {
            return null;
        }
        int chunkMinX = chunk.x << 4;
        int chunkMinZ = chunk.z << 4;
        int startX = Math.max(bounds.minX, chunkMinX);
        int endX = Math.min(bounds.maxX, chunkMinX + 15);
        int startZ = Math.max(bounds.minZ, chunkMinZ);
        int endZ = Math.min(bounds.maxZ, chunkMinZ + 15);

        LongArrayList seeds = null;
        for (int x = startX; x <= endX; x++) {
            int localX = x & 15;
            for (int z = startZ; z <= endZ; z++) {
                int localZ = z & 15;
                for (int y = bounds.minY; y <= maxCavityY; y++) {
                    if (chunk.getBlockState(localX, y, localZ).getMaterial() == Material.AIR) {
                        if (seeds == null) {
                            seeds = new LongArrayList();
                        }
                        seeds.add(pack(x, y, z));
                    }
                }
            }
        }
        return seeds == null ? null : new AlfheimCavityCheck(terrain, chunk, seeds);
    }

    Result step() {
        sampledInStep = false;
        int pops = 0;
        while (head < queue.size() && pops < MAX_POPS_PER_STEP) {
            long cell = queue.getLong(head);
            int x = unpackX(cell);
            int y = unpackY(cell);
            int z = unpackZ(cell);

            int status = visit(x - 1, y, z);
            if (status != VISIT_OK) {
                return status == VISIT_FLOODED ? Result.FLOODED : Result.RUNNING;
            }
            status = visit(x + 1, y, z);
            if (status != VISIT_OK) {
                return status == VISIT_FLOODED ? Result.FLOODED : Result.RUNNING;
            }
            status = visit(x, y, z - 1);
            if (status != VISIT_OK) {
                return status == VISIT_FLOODED ? Result.FLOODED : Result.RUNNING;
            }
            status = visit(x, y, z + 1);
            if (status != VISIT_OK) {
                return status == VISIT_FLOODED ? Result.FLOODED : Result.RUNNING;
            }
            if (y > 0) {
                status = visit(x, y - 1, z);
                if (status != VISIT_OK) {
                    return status == VISIT_FLOODED ? Result.FLOODED : Result.RUNNING;
                }
            }
            if (y + 1 < AlfheimTerrainGenerator.SEA_LEVEL) {
                status = visit(x, y + 1, z);
                if (status != VISIT_OK) {
                    return status == VISIT_FLOODED ? Result.FLOODED : Result.RUNNING;
                }
            }
            head++;
            pops++;
        }
        return head < queue.size() ? Result.RUNNING : Result.DRY;
    }

    private int visit(int x, int y, int z) {
        if (x < -WORLD_LIMIT || x >= WORLD_LIMIT || z < -WORLD_LIMIT || z >= WORLD_LIMIT) {
            return VISIT_OK;
        }
        int chunkX = x >> 4;
        int chunkZ = z >> 4;
        if (Math.abs(chunkX - originChunkX) > MAX_SEARCH_CHUNK_RADIUS
                || Math.abs(chunkZ - originChunkZ) > MAX_SEARCH_CHUNK_RADIUS) {
            return VISIT_OK;
        }
        long key = ChunkPos.asLong(chunkX, chunkZ);
        byte[] cells = sampled.get(key);
        if (cells == null) {
            if (remaining == 0) {
                return VISIT_OK;
            }
            boolean cached = terrain.hasCachedCavityCells(chunkX, chunkZ);
            if (!cached && sampledInStep) {
                return VISIT_PAUSE;
            }
            cells = terrain.sampleCavityCells(chunkX, chunkZ).clone();
            sampled.put(key, cells);
            if (!cached) {
                sampledInStep = true;
            }
        }
        int index = AlfheimTerrainGenerator.cellIndex(x, y, z);
        byte state = cells[index];
        if (state == AlfheimTerrainGenerator.WATER) {
            return VISIT_FLOODED;
        }
        if (state == AlfheimTerrainGenerator.LOW_GROUND && remaining > 0) {
            remaining--;
            cells[index] = VISITING;
            queue.add(pack(x, y, z));
        }
        return VISIT_OK;
    }

    private static long pack(int x, int y, int z) {
        return (long) x << 38 | (z & 0x3ffffffL) << 12 | y;
    }

    private static int unpackX(long cell) {
        return (int) (cell >> 38);
    }

    private static int unpackY(long cell) {
        return (int) (cell & 4095);
    }

    private static int unpackZ(long cell) {
        return (int) (cell << 26 >> 38);
    }
}
