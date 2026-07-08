package org.inventivetalent.tessera.api.effect;

import org.inventivetalent.tessera.core.BlockKey;
import org.bukkit.Location;
import org.joml.Quaternionf;

import java.util.List;

/**
 * A broken block's live fragment lattice, handed to a
 * {@link BreakEffectProvider} when it claims a break. Wraps Tessera's internal
 * runtime handle; all methods are main-thread only.
 *
 * <p>Every fragment display entity shares one entity location —
 * {@link #origin()}, the block's integer-floored lower north-west-down corner.
 * Fragments are positioned purely through their transformation, which is what
 * {@link ShatterChunk#setPose} manipulates.
 */
public interface ShatterHandle {

    /** The shared entity location: the block's floored NW-down corner. Cloned. */
    Location origin();

    /** The broken block's type. */
    BlockKey blockKey();

    /** Lattice density N (the block was split into an N×N×N grid). */
    int gridN();

    /**
     * The blockstate-variant rotation applied to the block as a whole
     * (identity for blocks rendered in their canonical orientation). Already
     * baked into every fragment's pose; exposed so providers can map
     * block-local directions (e.g. {@link ShatterChunk#outwardFaces()}) into
     * world space. Fresh copy.
     */
    Quaternionf blockRotation();

    /**
     * The fragments that were alive at handoff, immutable. In progress mode,
     * fragments consumed by the mining wave are not included. Individual
     * fragments may still die during the effect ({@link ShatterChunk#isAlive}).
     */
    List<ShatterChunk> chunks();

    /** True once {@link #despawn()} has run. */
    boolean despawned();

    /**
     * Remove every remaining fragment display and release the break's
     * concurrency slot. The claiming provider must call this when its effect
     * finishes. Idempotent; main thread only.
     */
    void despawn();
}
