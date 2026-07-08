package org.inventivetalent.tessera.plugin;

import org.inventivetalent.tessera.api.effect.ShatterChunk;
import org.inventivetalent.tessera.assemble.BlockGeometry;
import org.inventivetalent.tessera.core.ChunkCoord;
import org.inventivetalent.tessera.core.ChunkRef;
import org.inventivetalent.tessera.core.FaceDir;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Collections;
import java.util.Set;

/**
 * {@link ShatterChunk} adapter over a {@link ChunkRef}. The canonical face
 * rotation is captured from the chunk's spawn transformation (it is the same
 * {@code Ry(180°)} for every chunk of every FakeBlock — see the invariant on
 * {@code FakeBlockFactory}) so {@link #setPose} can rebuild transformations
 * without reaching into the assemble layer's rotation tables.
 */
final class ShatterChunkImpl implements ShatterChunk {

    private final ChunkRef ref;
    private final Quaternionf blockRotation;
    private final Quaternionf canonicalRotation;
    private final Vector3f initialCenter;
    private final Set<FaceDir> outwardFaces;

    ShatterChunkImpl(ChunkRef ref, Quaternionf blockRotation) {
        this.ref = ref;
        this.blockRotation = new Quaternionf(blockRotation);
        this.canonicalRotation = new Quaternionf(
                ref.handle().getTransformation().getRightRotation());
        Vector3f blockCenter = new Vector3f(0.5f, 0.5f, 0.5f);
        this.initialCenter = new Vector3f(blockCenter)
                .add(new Quaternionf(blockRotation)
                        .transform(ref.localCenter().sub(blockCenter)));
        this.outwardFaces = Collections.unmodifiableSet(ref.outwardFaces());
    }

    @Override
    public ChunkCoord coord() {
        return ref.coord();
    }

    @Override
    public Vector3f localCenter() {
        return ref.localCenter();
    }

    @Override
    public Set<FaceDir> outwardFaces() {
        return outwardFaces;
    }

    @Override
    public boolean interior() {
        return outwardFaces.isEmpty();
    }

    @Override
    public Vector3f initialCenter() {
        return new Vector3f(initialCenter);
    }

    @Override
    public float currentScale() {
        return ref.handle().getTransformation().getScale().x();
    }

    @Override
    public boolean isAlive() {
        return ref.handle().isAlive();
    }

    @Override
    public void setPose(Vector3f centerOffset, Quaternionf tumble, float scale,
                        int delayTicks, int durationTicks) {
        Quaternionf left = new Quaternionf(tumble).mul(blockRotation);
        Vector3f translation = BlockGeometry.poseTranslation(
                centerOffset, left, canonicalRotation, scale);
        ref.handle().setTransformation(new Transformation(
                translation, left, new Vector3f(scale, scale, scale),
                new Quaternionf(canonicalRotation)), delayTicks, durationTicks);
    }

    @Override
    public Transformation getTransformation() {
        return ref.handle().getTransformation();
    }

    @Override
    public void setTransformation(Transformation transformation, int delayTicks, int durationTicks) {
        ref.handle().setTransformation(transformation, delayTicks, durationTicks);
    }

    @Override
    public void despawn() {
        ref.handle().despawn();
    }
}
