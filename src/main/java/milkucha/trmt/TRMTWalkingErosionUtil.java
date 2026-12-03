package milkucha.trmt;

import milkucha.trmt.block.ErodedDirtBlock;
import milkucha.trmt.block.ErodedGrassBlock;
import milkucha.trmt.block.ErodedSandBlock;
import milkucha.trmt.erosion.BlockThresholds;
import milkucha.trmt.erosion.ErosionEntry;
import milkucha.trmt.erosion.ErosionMapManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

import java.util.concurrent.ThreadLocalRandom;

public class TRMTWalkingErosionUtil {

    public static void trmt$weatherGround(Level world, boolean mounted, BlockPos groundPos, Entity breaker) {
        BlockState state = world.getBlockState(groundPos);
        Block block = state.getBlock();

        // Transformation chain:
        //   grass_block ──► eroded_grass_block (s0→s4) ──► eroded_dirt (s0→s3) ──► eroded_coarse_dirt (final)
        //   dirt ────────► eroded_dirt (s1→s3) ──► eroded_coarse_dirt (final)
        // Apply player erosion multiplier; mounted players get an additional configurable boost.
        float mult = TRMTConfig.get().erosionMultipliers.player
                * (mounted ? TRMTConfig.get().erosionMultipliers.mounted : 1.0f);

        ErosionMapManager manager = ErosionMapManager.get(world);
        long gameTime = world.getGameTime();
        TRMTConfig.ErosionToggles erosion = TRMTConfig.get().erosion;

        // Check for vegetation at the player's feet level (one block above the ground).
        // Vegetation has no collision so the player passes through it — track and break it.
        BlockPos abovePos = groundPos.above();
        BlockState aboveState = world.getBlockState(abovePos);
        if (erosion.vegetationEnabled && BlockThresholds.isVegetation(aboveState.getBlock())) {
            manager.onStep(abovePos, aboveState.getBlock(), 1.0f * mult, gameTime);
            trmt$tryBreakVegetation(world, manager, abovePos, aboveState);
            manager.broadcastEntryUpdate(abovePos, aboveState.getBlock());
        }
        if (erosion.snowEnabled && aboveState.is(Blocks.SNOW)) {
            manager.onStep(abovePos, aboveState.getBlock(), 1.0f * mult, gameTime);
            trmt$tryReduceSnow(world, manager, abovePos, aboveState, breaker);
            manager.broadcastEntryUpdate(abovePos, aboveState.getBlock());
            // Snow spreads to neighbouring snow layers in the usual cross; the snow layer insulates the
            // ground block, which gets no step and no spread.
            Direction snowFacing = breaker.getDirection();
            trmt$spreadSnow(world, manager, abovePos, Blocks.SNOW, snowFacing, mult, gameTime, breaker);
            return;
        }

        boolean tracked = (erosion.grassEnabled && (state.is(Blocks.GRASS_BLOCK) || state.is(TRMTBlocks.ERODED_GRASS_BLOCK.get())))
                || (erosion.dirtEnabled && (state.is(Blocks.DIRT) || state.is(TRMTBlocks.ERODED_DIRT.get()) || state.is(TRMTBlocks.ERODED_COARSE_DIRT.get())))
                || (erosion.sandEnabled && (state.is(Blocks.SAND) || state.is(TRMTBlocks.ERODED_SAND.get())))
                || (erosion.leavesEnabled && BlockThresholds.isLeaves(block))
                || (erosion.snowEnabled && state.is(Blocks.SNOW_BLOCK));

        if (!tracked) {
            return;
        }

        // A permanent stage neither de-erodes nor erodes further: the step does nothing to it
        // (its neighbours still get their share below).
        if (!BlockThresholds.isPermanentStage(state)) {
            manager.onStep(groundPos, block, 1.0f * mult, gameTime);
            trmt$tryTransform(world, manager, groundPos);
            manager.broadcastEntryUpdate(groundPos, block);
        }

        // A snow block spreads the cross to neighbouring snow blocks only; other neighbours get nothing.
        if (state.is(Blocks.SNOW_BLOCK)) {
            trmt$spreadSnow(world, manager, groundPos, Blocks.SNOW_BLOCK, breaker.getDirection(), mult, gameTime, breaker);
            return;
        }

        // Spread erosion to adjacent blocks based on the player's facing direction.
        // Front (the direction the player faces): +0.2
        // Left and right: +0.5 each
        // Back: nothing
        Direction facing = breaker.getDirection();
        Direction left  = facing.getCounterClockWise();
        Direction right = facing.getClockWise();

        trmt$stepAdjacent(world, manager, groundPos.relative(facing), 0.2f * mult, gameTime);
        trmt$stepAdjacent(world, manager, groundPos.relative(left),   0.5f * mult, gameTime);
        trmt$stepAdjacent(world, manager, groundPos.relative(right),  0.5f * mult, gameTime);
    }

    public static void trmt$stepAdjacent(Level world, ErosionMapManager manager,
                                          BlockPos pos, float amount, long gameTime) {
        BlockState adjState = world.getBlockState(pos);
        TRMTConfig.ErosionToggles erosion = TRMTConfig.get().erosion;
        // Snow never takes spread: snow blocks are not spread targets, and a block under a snow
        // layer is insulated (as it is when stepped on directly).
        if (erosion.snowEnabled && world.getBlockState(pos.above()).is(Blocks.SNOW)) return;
        if ((erosion.grassEnabled && (adjState.is(Blocks.GRASS_BLOCK) || adjState.is(TRMTBlocks.ERODED_GRASS_BLOCK.get())))
                || (erosion.dirtEnabled && (adjState.is(Blocks.DIRT) || adjState.is(TRMTBlocks.ERODED_DIRT.get()) || adjState.is(TRMTBlocks.ERODED_COARSE_DIRT.get())))
                || (erosion.sandEnabled && (adjState.is(Blocks.SAND) || adjState.is(TRMTBlocks.ERODED_SAND.get())))
                || (erosion.leavesEnabled && BlockThresholds.isLeaves(adjState.getBlock()))) {
            if (BlockThresholds.isPermanentStage(adjState)) return; // permanent stages do not erode further
            manager.onStep(pos, adjState.getBlock(), amount, gameTime);
            trmt$tryTransform(world, manager, pos);
            manager.broadcastEntryUpdate(pos, adjState.getBlock());
        }
    }

    /**
     * Which mobs erode: adult mobs no player rides, if leashed or if their type is in
     * {@code erosionMobWhitelist}. Each rule below is one line so it can be changed on its own.
     */
    public static boolean trmt$erodes(Mob mob, boolean leashed) {
        if (mob.isBaby()) return false; // babies never erode (leashed or not)
        // A player riding this mob already erodes through ServerPlayerEntityMixin's mounted path: don't count twice (leashed or not).
        if (mob.getPassengers().stream().anyMatch(p -> p instanceof Player)) return false;
        if (leashed) return true; // leashed: erodes once, with the leash multiplier, whitelisted or not
        return BlockThresholds.isErodingMob(mob.getType()); // free-roaming: whitelist, entity type ids only
    }

    /**
     * Cross spread for snow, same weights as the other blocks: front 0.2, left and right 0.5, back nothing.
     * Only a neighbour of the same kind at exactly {@code origin.relative(dir)} is stepped (a snow layer next to
     * a snow layer, a snow block next to a snow block); height differences are ignored.
     */
    public static void trmt$spreadSnow(Level world, ErosionMapManager manager, BlockPos origin,
                                        Block kind, Direction facing, float mult, long gameTime, Entity walker) {
        trmt$stepSnowAdjacent(world, manager, origin.relative(facing), kind, 0.2f * mult, gameTime, walker);
        trmt$stepSnowAdjacent(world, manager, origin.relative(facing.getCounterClockWise()), kind, 0.5f * mult, gameTime, walker);
        trmt$stepSnowAdjacent(world, manager, origin.relative(facing.getClockWise()), kind, 0.5f * mult, gameTime, walker);
    }

    public static void trmt$stepSnowAdjacent(Level world, ErosionMapManager manager, BlockPos pos,
                                              Block kind, float amount, long gameTime, Entity walker) {
        BlockState adjState = world.getBlockState(pos);
        if (!adjState.is(kind)) return;
        manager.onStep(pos, kind, amount, gameTime);
        if (kind == Blocks.SNOW) {
            trmt$tryReduceSnow(world, manager, pos, adjState, walker);
        } else {
            trmt$tryTransform(world, manager, pos);
        }
        manager.broadcastEntryUpdate(pos, kind);
    }

    public static void trmt$tryBreakVegetation(Level world, ErosionMapManager manager,
                                                BlockPos pos, BlockState state) {
        ErosionEntry entry = manager.getChunkMap(new ChunkPos(pos)).getEntry(pos);
        if (entry == null || entry.getWalkedOnCount() < entry.getThreshold()) return;

        if (state.getBlock() instanceof DoublePlantBlock
                && state.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER) {
            BlockPos upper = pos.above();
            if (world.getBlockState(upper).is(state.getBlock())) {
                world.removeBlock(upper, false);
            }
            if (state.is(Blocks.TALL_GRASS)) {
                world.setBlock(pos, Blocks.GRASS.defaultBlockState(), Block.UPDATE_ALL);
                manager.removeEntry(pos);
                return;
            }
        }

        float dropChance = TRMTConfig.get().erosionThresholds.vegetation.dropChance;
        boolean drops = dropChance >= 1.0f || (dropChance > 0.0f && ThreadLocalRandom.current().nextFloat() < dropChance);
        world.destroyBlock(pos, drops);
        manager.removeEntry(pos);
    }

    public static void trmt$tryReduceSnow(Level world, ErosionMapManager manager,
                                           BlockPos pos, BlockState state, Entity breaker) {
        ErosionEntry entry = manager.getChunkMap(new ChunkPos(pos)).getEntry(pos);
        if (entry == null || entry.getWalkedOnCount() < entry.getThreshold()) return;

        int layers = state.getValue(SnowLayerBlock.LAYERS);
        if (layers > 1) {
            world.setBlock(pos, state.setValue(SnowLayerBlock.LAYERS, layers - 1), Block.UPDATE_ALL);
        } else {
            float dropChance = TRMTConfig.get().erosionThresholds.snow.dropChance;
            boolean drops = dropChance >= 1.0f || (dropChance > 0.0f && ThreadLocalRandom.current().nextFloat() < dropChance);
            // The vanilla snow loot table only drops when an entity breaks the block.
            world.destroyBlock(pos, drops, breaker);
        }
        manager.removeEntry(pos);
    }

    public static void trmt$tryTransform(Level world, ErosionMapManager manager, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        ErosionEntry entry = manager.getChunkMap(new ChunkPos(pos)).getEntry(pos);
        if (entry == null || entry.getWalkedOnCount() < entry.getThreshold()) return;

        if (state.is(Blocks.SNOW_BLOCK)) {
            world.setBlock(pos, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 7), Block.UPDATE_ALL);
            manager.removeEntry(pos);
            return;
        }

        if (state.is(Blocks.SAND)) {
            if (!BlockThresholds.canSandErodeFurther(world, pos)) return;
            Direction erodedFacing = trmt$rotationToFacing(BlockThresholds.posRotation(pos));
            world.setBlock(pos,
                    TRMTBlocks.ERODED_SAND.get().defaultBlockState()
                            .setValue(ErodedSandBlock.FACING, erodedFacing)
                            .setValue(ErodedSandBlock.STAGE, 0),
                    Block.UPDATE_ALL);
            manager.removeEntry(pos);
            manager.writeCooldownEntry(pos, TRMTBlocks.ERODED_SAND.get(), world.getGameTime());
            return;
        }

        if (state.is(TRMTBlocks.ERODED_SAND.get())) {
            if (!BlockThresholds.canSandErodeFurther(world, pos)) return;
            int stage = state.getValue(ErodedSandBlock.STAGE);
            if (stage < 4) {
                world.setBlock(pos, state.setValue(ErodedSandBlock.STAGE, stage + 1), Block.UPDATE_ALL);
            }
            manager.removeEntry(pos);
            manager.writeCooldownEntry(pos, TRMTBlocks.ERODED_SAND.get(), world.getGameTime());
            return;
        }

        if (BlockThresholds.isLeaves(state.getBlock())) {
            float dropChance = TRMTConfig.get().erosionThresholds.leaves.dropChance;
            boolean drops = dropChance >= 1.0f || (dropChance > 0.0f && ThreadLocalRandom.current().nextFloat() < dropChance);
            world.destroyBlock(pos, drops);
            manager.removeEntry(pos);
            return;
        }

        if (state.is(Blocks.GRASS_BLOCK)) {
            if (world.getBlockState(pos.above()).is(Blocks.WATER)) return;
            Direction erodedFacing = trmt$rotationToFacing(BlockThresholds.posRotation(pos));
            world.setBlock(pos,
                    TRMTBlocks.ERODED_GRASS_BLOCK.get().defaultBlockState()
                            .setValue(ErodedGrassBlock.FACING, erodedFacing)
                            .setValue(ErodedGrassBlock.STAGE, 0)
                            .setValue(ErodedGrassBlock.SNOWY, ErodedGrassBlock.snowyAt(world, pos)),
                    Block.UPDATE_ALL);
            manager.removeEntry(pos);
            manager.writeCooldownEntry(pos, TRMTBlocks.ERODED_GRASS_BLOCK.get(), world.getGameTime());
            return;
        }

        if (state.is(TRMTBlocks.ERODED_GRASS_BLOCK.get())) {
            if (world.getBlockState(pos.above()).is(Blocks.WATER)) return;
            Direction facing = state.getValue(ErodedGrassBlock.FACING);
            int currentStage = state.getValue(ErodedGrassBlock.STAGE);
            if (currentStage < 4) {
                world.setBlock(pos, state.setValue(ErodedGrassBlock.STAGE, currentStage + 1), Block.UPDATE_ALL);
                manager.removeEntry(pos);
                manager.writeCooldownEntry(pos, TRMTBlocks.ERODED_GRASS_BLOCK.get(), world.getGameTime());
                return;
            }
            world.setBlock(pos,
                    TRMTBlocks.ERODED_DIRT.get().defaultBlockState().setValue(ErodedDirtBlock.FACING, facing),
                    Block.UPDATE_ALL);
            manager.removeEntry(pos);
            manager.writeCooldownEntry(pos, TRMTBlocks.ERODED_DIRT.get(), world.getGameTime());
            return;
        }

        if (state.is(TRMTBlocks.ERODED_DIRT.get())) {
            if (world.getBlockState(pos.above()).is(Blocks.WATER)) return;
            Direction facing = state.getValue(ErodedDirtBlock.FACING);
            int currentStage = state.getValue(ErodedDirtBlock.STAGE);
            if (currentStage < 3) {
                world.setBlock(pos, state.setValue(ErodedDirtBlock.STAGE, currentStage + 1), Block.UPDATE_ALL);
                manager.removeEntry(pos);
                manager.writeCooldownEntry(pos, TRMTBlocks.ERODED_DIRT.get(), world.getGameTime());
                return;
            }
            world.setBlock(pos,
                    TRMTBlocks.ERODED_COARSE_DIRT.get().defaultBlockState()
                            .setValue(ErodedDirtBlock.FACING, facing)
                            .setValue(ErodedDirtBlock.FROM_DIRT, state.getValue(ErodedDirtBlock.FROM_DIRT)),
                    Block.UPDATE_ALL);
            manager.removeEntry(pos);
            manager.writeCooldownEntry(pos, TRMTBlocks.ERODED_COARSE_DIRT.get(), world.getGameTime());
            return;
        }

        // eroded_coarse_dirt is the final stage: it returns here, its step (onStep) only refreshes the de-erosion timer.
        if (!state.is(Blocks.DIRT)) return;
        if (world.getBlockState(pos.above()).is(Blocks.WATER)) return;
        Direction erodedFacing = trmt$rotationToFacing(BlockThresholds.posRotation(pos));
        world.setBlock(pos,
                TRMTBlocks.ERODED_DIRT.get().defaultBlockState()
                        .setValue(ErodedDirtBlock.FACING, erodedFacing)
                        .setValue(ErodedDirtBlock.STAGE, 1)
                        .setValue(ErodedDirtBlock.FROM_DIRT, true),
                Block.UPDATE_ALL);
        manager.removeEntry(pos);
        manager.writeCooldownEntry(pos, TRMTBlocks.ERODED_DIRT.get(), world.getGameTime());
    }

    public static Direction trmt$rotationToFacing(int rotation) {
        return switch (rotation) {
            case 1  -> Direction.WEST;
            case 2  -> Direction.NORTH;
            case 3  -> Direction.EAST;
            default -> Direction.SOUTH;
        };
    }
}
