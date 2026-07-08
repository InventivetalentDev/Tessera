package org.inventivetalent.tessera.api.effect;

import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.Nullable;

/**
 * Break metadata passed to {@link BreakEffectProvider#onBlockShatter}.
 *
 * @param breaker       the player who broke the block; the fragments are only
 *                      visible to them. May be null if they logged off in the
 *                      same tick.
 * @param breakerEyeDir the breaker's normalized view direction at break time —
 *                      the natural axis for directional effects (defensive
 *                      copy, already normalized)
 * @param blockData     the broken block's full state (for sounds, particles,
 *                      material checks)
 * @param mode          which of Tessera's two break paths handed the lattice
 *                      over
 */
public record ShatterContext(
        @Nullable Player breaker,
        Vector breakerEyeDir,
        BlockData blockData,
        Mode mode) {

    /** How the break reached the provider. */
    public enum Mode {
        /**
         * The block broke without a progress-driven wave (post-break
         * animation mode, or an effectively instant break). The lattice is
         * complete and at full scale.
         */
        POST_BREAK,
        /**
         * The progress-driven mining wave ran first (default mode). Fragments
         * the wave consumed are gone; the handle carries the remainder.
         */
        PROGRESS
    }

    public ShatterContext {
        breakerEyeDir = breakerEyeDir.clone();
        if (breakerEyeDir.lengthSquared() > 0) breakerEyeDir.normalize();
    }

    @Override
    public Vector breakerEyeDir() {
        return breakerEyeDir.clone();
    }
}
