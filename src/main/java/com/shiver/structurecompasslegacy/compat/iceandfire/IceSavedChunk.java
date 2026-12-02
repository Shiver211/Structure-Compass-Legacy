package com.shiver.structurecompasslegacy.compat.iceandfire;

import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.chunk.storage.IChunkLoader;
import net.minecraft.world.chunk.storage.RegionFile;
import net.minecraft.world.chunk.storage.RegionFileCache;
import net.minecraftforge.fml.relauncher.ReflectionHelper;

/**
 * Read-only inspection of already generated, currently unloaded chunks.
 * Never loads chunks into the real world, creates region files, or runs mod capability/entity loaders.
 */
final class IceSavedChunk {
    private static final Field CHUNKS_TO_SAVE =
        ReflectionHelper.findField(AnvilChunkLoader.class, "chunksToSave", "field_75828_a");
    private static final Method READ_CHUNK =
        ReflectionHelper.findMethod(AnvilChunkLoader.class, "readChunkFromNBT", "func_75823_a",
            World.class, NBTTagCompound.class);

    private IceSavedChunk() {
    }

    @SuppressWarnings("unchecked")
    static NBTTagCompound readLevel(WorldServer world, int cx, int cz) {
        IChunkLoader raw = world.getChunkProvider().chunkLoader;
        if (!(raw instanceof AnvilChunkLoader)) {
            return null;
        }
        AnvilChunkLoader loader = (AnvilChunkLoader) raw;
        NBTTagCompound root = null;
        try {
            Map<ChunkPos, NBTTagCompound> pending = (Map<ChunkPos, NBTTagCompound>) CHUNKS_TO_SAVE.get(loader);
            if (pending != null) {
                root = pending.get(new ChunkPos(cx, cz));
            }
            if (root == null) {
                RegionFile region = RegionFileCache.getRegionFileIfExists(loader.chunkSaveLocation, cx, cz);
                if (region == null) {
                    return null;
                }
                try (DataInputStream in = region.getChunkDataInputStream(cx & 31, cz & 31)) {
                    if (in == null) {
                        return null;
                    }
                    root = CompressedStreamTools.read(in);
                }
            }
        } catch (ReflectiveOperationException | IOException ignored) {
            return null;
        }
        return root != null && root.hasKey("Level", 10) ? root.getCompoundTag("Level") : null;
    }

    static BlockPos findCyclopsChest(NBTTagCompound level) {
        if (!level.hasKey("TileEntities", 9)) {
            return null;
        }
        NBTTagList tiles = level.getTagList("TileEntities", 10);
        for (int i = 0; i < tiles.tagCount(); i++) {
            NBTTagCompound tile = tiles.getCompoundTagAt(i);
            if ("iceandfire:cyclops_cave".equals(tile.getString("LootTable"))) {
                return new BlockPos(tile.getInteger("x"), tile.getInteger("y"), tile.getInteger("z"));
            }
        }
        return null;
    }

    static Chunk decodeBlocks(WorldServer source, World isolatedWorld, NBTTagCompound level) {
        IChunkLoader raw = source.getChunkProvider().chunkLoader;
        if (!(raw instanceof AnvilChunkLoader) || !level.hasKey("Sections", 9)) {
            return null;
        }
        // Shallow-copy without capabilities, entities, or tile entities so decoding only reads block/biome arrays.
        NBTTagCompound stripped = new NBTTagCompound();
        for (String key : level.getKeySet()) {
            if (!"ForgeCaps".equals(key) && !"Entities".equals(key)
                && !"TileEntities".equals(key) && !"TileTicks".equals(key)) {
                stripped.setTag(key, level.getTag(key));
            }
        }
        try {
            return (Chunk) READ_CHUNK.invoke(raw, isolatedWorld, stripped);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }
}
