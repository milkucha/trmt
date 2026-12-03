package milkucha.trmt.mixin;

import milkucha.trmt.TRMTBlocks;
import milkucha.trmt.TRMTConfig;
import milkucha.trmt.TRMTEffects;
import milkucha.trmt.block.ErodedDirtBlock;
import milkucha.trmt.block.ErodedGrassBlock;
import milkucha.trmt.block.ErodedSandBlock;
import milkucha.trmt.erosion.BlockThresholds;
import milkucha.trmt.erosion.ErosionEntry;
import milkucha.trmt.erosion.ErosionMapManager;
import milkucha.trmt.path.PathBuffHolder;
import milkucha.trmt.path.PathSpeedBuff;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.ThreadLocalRandom;

import static milkucha.trmt.TRMTWalkingErosionUtil.*;

@Mixin(ServerPlayer.class)
public class ServerPlayerEntityMixin implements PathBuffHolder {

    /** Path speed buff state of this player (see {@link PathSpeedBuff}). */
    @Unique
    private final PathSpeedBuff.State trmt$pathBuff = new PathSpeedBuff.State();

    @Override
    public PathSpeedBuff.State trmt$getPathBuff() {
        return trmt$pathBuff;
    }

    /**
     * Path speed buff: a dismount has just put the player down at their dismount spot (callers on 1.20.1:
     * {@code LivingEntity.dismountVehicle}, i.e. every {@code stopRiding}, and a ridden ender pearl landing);
     * evaluate it on foot right away.
     * {@code dismountTo} is the MojMap name of Yarn's {@code requestTeleportAndDismount}.
     */
    @Inject(method = "dismountTo", at = @At("TAIL"))
    private void trmt$onPlacedAfterDismount(double x, double y, double z, CallbackInfo ci) {
        PathSpeedBuff.onPlacedAfterDismount((ServerPlayer) (Object) this, trmt$pathBuff);
    }

    /** Last block position this player (or their vehicle) stood on; kept while airborne. */
    @Unique
    private BlockPos trmt$lastGroundPos = null;

    /** Consecutive ticks the player (or their vehicle) has been off the ground. */
    @Unique
    private int trmt$airTicks = 0;

    @Inject(method = "tick", at = @At("TAIL"))
    private void trmt$onTick(CallbackInfo ci) {
        ServerPlayer player = (ServerPlayer) (Object) this;

        // Determine whether the player is mounted and, if so, delegate ground detection to the vehicle.
        Entity vehicle = player.getVehicle();
        boolean mounted = vehicle != null;
        boolean onGround = mounted ? vehicle.onGround() : player.onGround();

        // Safety net for the path speed buff: drop it if its carrier is no longer what the player stands on/controls;
        // on the first tick after a dismount, re-gate the spot the player is at now.
        PathSpeedBuff.tickCheck(player, trmt$pathBuff);

        if (!onGround) {
            if (trmt$airTicks < Integer.MAX_VALUE) trmt$airTicks++;
            return;
        }
        boolean landedFromJump = trmt$airTicks >= ErosionMapManager.LANDING_MIN_AIR_TICKS;
        // Path speed buff: any time off the ground counts, as a landing has always re-evaluated the buff.
        boolean wasAirborne = trmt$airTicks > 0;
        trmt$airTicks = 0;

        // blockPosition() returns the block at the entity's Y coordinate (feet level).
        // The block they are *standing on* is one below.
        BlockPos groundPos = (mounted ? vehicle.blockPosition() : player.blockPosition()).below();

        // Sunken blocks (e.g. ERODED_SAND stages 1–4) have a collision height < 1, so the
        // player's feet land inside the block space and blockPosition().below() resolves one block
        // too low. Correct by checking one block up when groundPos yields nothing tracked.
        Level world = player.level();
        BlockState groundUpState = world.getBlockState(groundPos.above());
        if (groundUpState.is(TRMTBlocks.ERODED_SAND.get())) {
            groundPos = groundPos.above();
        }

        // Only process when the player (or vehicle) moves onto a new block column, or lands after a
        // real jump/fall. Staying in the same column without a real jump is not a step: this covers
        // standing still, a brief onGround flicker, and sinking when the block below gets lower
        // (a snow layer removed, a snow block turned into layers, an eroded sand stage).
        boolean sameColumn = ErosionMapManager.sameColumn(groundPos, trmt$lastGroundPos);
        boolean sameBlock = groundPos.equals(trmt$lastGroundPos);
        trmt$lastGroundPos = groundPos.immutable();

        // Path speed buff: one evaluation per new ground block (or landing after any airborne tick), on its own
        // trigger rather than the erosion step rule below. Deliberately before the step-rule, sneaking and Lightness
        // returns (the buff is about the path, not about wearing it) and independent of the erosion toggles.
        if (!sameBlock || wasAirborne) {
            PathSpeedBuff.onNewGroundBlock(player, vehicle, trmt$pathBuff);
        }

        if (sameColumn && !landedFromJump) {
            return;
        }

        if (player.isShiftKeyDown()) return;

        // Potion of Lightness suppresses erosion for the affected player or their mount.
        if (!mounted && player.hasEffect(TRMTEffects.LIGHTNESS_ENTRY)) return;
        if (vehicle instanceof LivingEntity livingVehicle
                && livingVehicle.hasEffect(TRMTEffects.LIGHTNESS_ENTRY)) return;

        trmt$weatherGround(world, mounted, groundPos, player);
    }
}
