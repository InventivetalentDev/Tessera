package org.inventivetalent.tessera.api.effect;

import org.inventivetalent.tessera.core.ChunkCoord;
import org.inventivetalent.tessera.core.FaceDir;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Set;

/**
 * One live fragment of a {@link ShatterHandle} — a single display entity in
 * the broken block's lattice. Main-thread only.
 *
 * <p><b>Posing fragments.</b> Prefer {@link #setPose}: it thinks in "fragment
 * center + orientation + size" and internally re-solves the player-head
 * model's render-offset compensation. The raw
 * {@link #setTransformation(Transformation, int, int)} escape hatch skips that
 * compensation — with it, changing the left rotation makes the cube orbit its
 * render offset instead of spinning in place (see the transformation notes on
 * {@code ChunkLayout}).
 *
 * <p>Both mutators drive the client's display interpolation: a positive
 * {@code durationTicks} makes the client lerp from the fragment's current pose
 * to the new one over that many ticks, which is how effects animate smoothly
 * without per-tick server work.
 */
public interface ShatterChunk {

    /** Grid cell of this fragment (0-indexed, pre-rotation block-local). */
    ChunkCoord coord();

    /** Fragment center in block-local [0,1]³ space, before block rotation. */
    Vector3f localCenter();

    /**
     * The block faces this fragment touches, in block-local directions
     * (empty for interior fragments). Map through
     * {@link ShatterHandle#blockRotation()} for world-space normals.
     */
    Set<FaceDir> outwardFaces();

    /** True for interior fragments (no outward face). */
    boolean interior();

    /**
     * The fragment's cube center at handoff, relative to
     * {@link ShatterHandle#origin()}, block rotation applied:
     * {@code (0.5,0.5,0.5) + blockRotation · (localCenter − (0.5,0.5,0.5))}.
     * The natural starting point for {@link #setPose} offsets.
     */
    Vector3f initialCenter();

    /**
     * The fragment's current uniform scale (from the last-set transformation).
     * In progress mode the mining wave may have shrunk a fragment below its
     * spawn scale by handoff time.
     */
    float currentScale();

    /** False once this fragment's display entity has been removed. */
    boolean isAlive();

    /**
     * Pose this fragment as: cube centered at {@code origin() + centerOffset},
     * spun by the world-space {@code tumble} on top of the block's variant
     * rotation, at uniform {@code scale}. The render-offset compensation is
     * re-solved internally so the cube stays pinned to the requested center
     * under any rotation.
     *
     * @param centerOffset  target cube center relative to {@link ShatterHandle#origin()}
     * @param tumble        world-space rotation applied on top of the variant
     *                      rotation; identity for "no spin". Keep successive
     *                      poses less than 180° apart — the client lerps
     *                      rotations along the shortest path.
     * @param scale         uniform scale ({@code 2/gridN} is full fragment size)
     * @param delayTicks    ticks before the client starts interpolating (0 = now)
     * @param durationTicks client-side interpolation length in ticks; 0 snaps
     */
    void setPose(Vector3f centerOffset, Quaternionf tumble, float scale,
                 int delayTicks, int durationTicks);

    /** The last transformation set on this fragment's display. */
    Transformation getTransformation();

    /**
     * Raw transformation write with interpolation timing. No render-offset
     * compensation is applied — prefer {@link #setPose} unless you are only
     * touching scale or reusing components read from {@link #getTransformation()}.
     */
    void setTransformation(Transformation transformation, int delayTicks, int durationTicks);

    /** Remove just this fragment's display entity. Idempotent. */
    void despawn();
}
