package com.shiver.structurecompasslegacy.compat.iceandfire;

import java.util.function.Predicate;

import net.minecraft.init.Blocks;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.Chunk;

final class IceFootprint {
    private IceFootprint() {
    }

    static BlockPos[] cyclopsProbes(BlockPos surface) {
        return new BlockPos[] {
            surface.add(-10, -3, -10),
            surface.add(-10, -3, 10),
            surface.add(10, -3, -10),
            surface.add(10, -3, 10)
        };
    }

    static boolean clearCyclops(BlockPos surface, Predicate<BlockPos> isAir) {
        // 洞穴生成器会在离中心 10 格的四个角、地表下 3 格检查是否为空气。
        for (BlockPos probe : cyclopsProbes(surface)) {
            if (isAir.test(probe)) {
                return false;
            }
        }
        return true;
    }

    static BlockPos findCyclops(Chunk chunk, BlockPos center) {
        int x = center.getX(), z = center.getZ();
        for (int y = chunk.getHeightValue(x & 15, z & 15) - 1; y >= 0; y--) {
            if (chunk.getBlockState(x, y, z).getBlock() != Blocks.MOSSY_COBBLESTONE) {
                continue;
            }
            // 四个点都在洞内、远离门道：有苔石地板、中间为空、上方是石顶。
            int corners = 0;
            for (int dx = -5; dx <= 5; dx += 10) {
                for (int dz = -5; dz <= 5; dz += 10) {
                    if (chunk.getBlockState(x + dx, y, z + dz).getBlock() == Blocks.MOSSY_COBBLESTONE
                        && chunk.getBlockState(x + dx, y + 8, z + dz).getBlock() == Blocks.AIR
                        && chunk.getBlockState(x + dx, y + 12, z + dz).getBlock() == Blocks.STONE) {
                        corners++;
                    }
                }
            }
            if (corners >= 3) {
                return center.up(y);
            }
        }
        return null;
    }

    static BlockPos[] tombProbes(BlockPos ground, EnumFacing face, BlockPos size) {
        int x = size.getX() / 2, z = size.getZ() / 2;
        BlockPos corner = ground.offset(face, z).offset(face.rotateYCCW(), x);
        return new BlockPos[] {
            corner.offset(face, z),
            corner.offset(face, -z),
            corner.offset(face.rotateY(), x),
            corner.offset(face.rotateYCCW(), x)
        };
    }

    static boolean clearTomb(BlockPos ground, EnumFacing face, BlockPos size, Predicate<BlockPos> dread) {
        for (BlockPos probe : tombProbes(ground, face, size)) {
            if (dread.test(probe)) {
                return false;
            }
        }
        return true;
    }
}
