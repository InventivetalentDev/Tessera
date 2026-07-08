package org.inventivetalent.tessera.assemble;

import org.inventivetalent.tessera.core.ChunkCoord;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BlockGeometryTest {

    private static final float EPS = 1e-6f;

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 4, 8, 16})
    void chunkScaleIs2OverGridN(int gridN) {
        // Player-head ItemDisplay renders an 8-model-unit cube (= 0.5 blocks
        // at scale 1.0); a chunk needs 1/N blocks per axis, so the per-chunk
        // scale must be 2/N. If this diverges from the geometry math elsewhere,
        // adjacent chunks visibly stop tiling.
        assertEquals(2f / gridN, BlockGeometry.axisAligned(gridN).chunkScale(), EPS);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 4, 8, 16})
    void chunkCentersTileTheUnitCube(int gridN) {
        BlockGeometry geom = BlockGeometry.axisAligned(gridN);
        Vector3f first = geom.chunkLocalCenter(new ChunkCoord(0, 0, 0));
        Vector3f last = geom.chunkLocalCenter(new ChunkCoord(gridN - 1, gridN - 1, gridN - 1));
        // First-cell center sits 1/(2N) inside the origin face; last-cell
        // center sits 1/(2N) inside the far face. Together they bracket the
        // unit cube exactly so the lattice neither overhangs nor leaves gaps.
        assertEquals(0.5f / gridN, first.x, EPS);
        assertEquals(0.5f / gridN, first.y, EPS);
        assertEquals(0.5f / gridN, first.z, EPS);
        assertEquals(1f - 0.5f / gridN, last.x, EPS);
        assertEquals(1f - 0.5f / gridN, last.y, EPS);
        assertEquals(1f - 0.5f / gridN, last.z, EPS);
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 4, 8, 16})
    void adjacentChunkCentersAreOneOverGridNApart(int gridN) {
        BlockGeometry geom = BlockGeometry.axisAligned(gridN);
        Vector3f a = geom.chunkLocalCenter(new ChunkCoord(0, 0, 0));
        Vector3f b = geom.chunkLocalCenter(new ChunkCoord(1, 0, 0));
        assertEquals(1f / gridN, b.x - a.x, EPS);
    }

    @Test
    void rejectsZeroOrNegativeGridN() {
        assertThrows(IllegalArgumentException.class, () -> new BlockGeometry(0, new Quaternionf()));
        assertThrows(IllegalArgumentException.class, () -> new BlockGeometry(-1, new Quaternionf()));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 4, 8})
    void poseTranslationReproducesSpawnTranslation(int gridN) {
        // translationFor derives the cube center from the grid cell and
        // assumes L = blockRotation; poseTranslation takes the center and L
        // explicitly. Feeding it the spawn pose must give bit-for-bit the
        // same T, otherwise a chunk re-posed at its spawn position would
        // visibly jump.
        Quaternionf blockRot = new Quaternionf().rotateY((float) Math.toRadians(90));
        Quaternionf faceRot = new Quaternionf().rotateY((float) Math.PI);
        BlockGeometry geom = new BlockGeometry(gridN, blockRot);
        float scale = geom.chunkScale();
        Vector3f blockCenter = new Vector3f(0.5f, 0.5f, 0.5f);
        for (int x = 0; x < gridN; x++)
            for (int y = 0; y < gridN; y++)
                for (int z = 0; z < gridN; z++) {
                    ChunkCoord c = new ChunkCoord(x, y, z);
                    Vector3f cell = geom.chunkLocalCenter(c).sub(blockCenter);
                    Vector3f center = new Vector3f(blockCenter)
                            .add(new Quaternionf(blockRot).transform(cell));
                    Vector3f expected = geom.translationFor(c, faceRot, scale);
                    Vector3f actual = BlockGeometry.poseTranslation(center, blockRot, faceRot, scale);
                    assertEquals(expected.x, actual.x, EPS);
                    assertEquals(expected.y, actual.y, EPS);
                    assertEquals(expected.z, actual.z, EPS);
                }
    }

    @Test
    void poseTranslationPinsCenterUnderArbitraryRotation() {
        // The whole point of the compensation: for any left rotation the
        // rendered cube center (T + L*S*R*CUBE_CENTER_PRE) must land exactly
        // on the requested center — a spinning chunk rotates in place rather
        // than orbiting.
        java.util.Random rng = new java.util.Random(424242);
        Quaternionf faceRot = new Quaternionf().rotateY((float) Math.PI);
        for (int i = 0; i < 200; i++) {
            Quaternionf left = new Quaternionf().rotateXYZ(
                    (float) (rng.nextDouble() * Math.PI * 2),
                    (float) (rng.nextDouble() * Math.PI * 2),
                    (float) (rng.nextDouble() * Math.PI * 2));
            float scale = 0.05f + rng.nextFloat() * 2f;
            Vector3f center = new Vector3f(
                    rng.nextFloat() * 8f - 4f,
                    rng.nextFloat() * 8f - 4f,
                    rng.nextFloat() * 8f - 4f);
            Vector3f t = BlockGeometry.poseTranslation(center, left, faceRot, scale);
            Vector3f rendered = new Quaternionf(faceRot).transform(BlockGeometry.cubeCenterPre());
            rendered.mul(scale);
            new Quaternionf(left).transform(rendered);
            rendered.add(t);
            assertEquals(center.x, rendered.x, 1e-4f);
            assertEquals(center.y, rendered.y, 1e-4f);
            assertEquals(center.z, rendered.z, 1e-4f);
        }
    }
}
