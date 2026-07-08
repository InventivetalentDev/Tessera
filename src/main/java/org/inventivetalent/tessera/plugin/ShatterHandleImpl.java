package org.inventivetalent.tessera.plugin;

import org.inventivetalent.tessera.api.effect.ShatterChunk;
import org.inventivetalent.tessera.api.effect.ShatterHandle;
import org.inventivetalent.tessera.core.BlockKey;
import org.inventivetalent.tessera.core.ChunkRef;
import org.inventivetalent.tessera.core.FakeBlock;
import org.bukkit.Location;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@link ShatterHandle} adapter over a {@link FakeBlock}. The chunk list is
 * snapshotted at construction (handoff time) from the alive refs only, so a
 * provider never sees fragments the progress wave already consumed.
 */
final class ShatterHandleImpl implements ShatterHandle {

    private final FakeBlock fakeBlock;
    private final List<ShatterChunk> chunks;

    ShatterHandleImpl(FakeBlock fakeBlock) {
        this.fakeBlock = fakeBlock;
        Quaternionf blockRotation = fakeBlock.blockRotation();
        List<ShatterChunk> alive = new ArrayList<>(fakeBlock.chunks().size());
        for (ChunkRef ref : fakeBlock.chunks()) {
            if (ref.handle().isAlive()) {
                alive.add(new ShatterChunkImpl(ref, blockRotation));
            }
        }
        this.chunks = Collections.unmodifiableList(alive);
    }

    @Override
    public Location origin() {
        return fakeBlock.origin();
    }

    @Override
    public BlockKey blockKey() {
        return fakeBlock.blockKey();
    }

    @Override
    public int gridN() {
        return fakeBlock.gridN();
    }

    @Override
    public Quaternionf blockRotation() {
        return fakeBlock.blockRotation();
    }

    @Override
    public List<ShatterChunk> chunks() {
        return chunks;
    }

    @Override
    public boolean despawned() {
        return fakeBlock.despawned();
    }

    @Override
    public void despawn() {
        fakeBlock.despawn();
    }
}
