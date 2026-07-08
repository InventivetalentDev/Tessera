package org.inventivetalent.tessera.core;

import org.inventivetalent.tessera.transport.TransportSession;
import org.bukkit.Location;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.List;

/**
 * Runtime handle to a sub-block effect: the original block at {@link #origin}
 * has been visually replaced by {@link #chunks} small player-head display
 * entities arranged in a chunkGridSize³ grid. Effects read this and apply
 * transforms, scheduling, etc.
 */
public final class FakeBlock {

    private final Location origin;
    private final BlockKey blockKey;
    private final int gridN;
    private final List<ChunkRef> chunks;
    private final Quaternionf blockRotation;
    private final TransportSession session;
    private final List<Runnable> despawnCallbacks = new ArrayList<>(2);
    private boolean despawned = false;

    public FakeBlock(Location origin, BlockKey blockKey, int gridN, List<ChunkRef> chunks,
                     Quaternionf blockRotation, TransportSession session) {
        this.origin = origin.clone();
        this.blockKey = blockKey;
        this.gridN = gridN;
        this.chunks = new ArrayList<>(chunks);
        this.blockRotation = new Quaternionf(blockRotation);
        this.session = session;
    }

    public Location origin() { return origin.clone(); }
    public BlockKey blockKey() { return blockKey; }
    public int gridN() { return gridN; }
    /**
     * Returns the live chunk list. Mutable — the progress listener appends to
     * it as the wave front lazily spawns additional chunks. Main thread only.
     */
    public List<ChunkRef> chunks() { return chunks; }
    public boolean despawned() { return despawned; }
    public TransportSession session() { return session; }

    /**
     * The blockstate-variant rotation applied to the cube as a whole (the
     * {@code L} matrix in {@code BlockGeometry}). Identity for blocks that
     * use only the canonical variant. Effects that reason about chunk
     * positions in world space must pre-multiply per-chunk local centers
     * by this to recover the post-rotation arrangement.
     */
    public Quaternionf blockRotation() { return new Quaternionf(blockRotation); }

    /**
     * Runs {@code callback} when {@link #despawn()} executes — the hook for
     * anything whose lifetime is tied to this FakeBlock (concurrency-slot
     * release, bookkeeping). Runs immediately if already despawned. Callbacks
     * fire exactly once, after the session closes, each guarded so one
     * failure can't starve the rest. Main thread only.
     */
    public void onDespawn(Runnable callback) {
        if (despawned) {
            callback.run();
            return;
        }
        despawnCallbacks.add(callback);
    }

    /** Removes every spawned display handle. Idempotent. Must be called on the main thread. */
    public void despawn() {
        if (despawned) return;
        despawned = true;
        try {
            session.close();
        } finally {
            // Callbacks run even when the transport teardown throws —
            // whatever is keyed to this FakeBlock's lifetime (concurrency
            // slot, registries) must not leak on a failed close.
            for (Runnable r : despawnCallbacks) {
                try {
                    r.run();
                } catch (RuntimeException ignored) {
                    // A misbehaving callback must not block the others.
                }
            }
            despawnCallbacks.clear();
        }
    }
}
