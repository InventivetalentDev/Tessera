package org.inventivetalent.tessera.plugin;

import be.seeseemelk.mockbukkit.MockBukkit;
import org.inventivetalent.tessera.api.effect.BreakEffectProvider;
import org.inventivetalent.tessera.api.effect.ShatterContext;
import org.inventivetalent.tessera.api.effect.ShatterHandle;
import org.inventivetalent.tessera.core.BlockKey;
import org.inventivetalent.tessera.core.ChunkCoord;
import org.inventivetalent.tessera.core.ChunkRef;
import org.inventivetalent.tessera.core.FaceDir;
import org.inventivetalent.tessera.core.FakeBlock;
import org.inventivetalent.tessera.transport.DisplayHandle;
import org.inventivetalent.tessera.transport.TransportSession;
import org.bukkit.Location;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The provider slot's contract — single registration, decline/throw fallback,
 * claim bookkeeping, and the safety-despawn backstop — exercised without a
 * scheduler: the {@code DelayedRunner} seam records tasks so tests fire the
 * backstop deterministically. MockBukkit supplies the {@code Plugin} handles
 * and event plumbing only.
 */
class BreakEffectProvidersTest {

    private static Plugin ownerA;
    private static Plugin ownerB;

    @BeforeAll
    static void boot() {
        MockBukkit.mock();
        ownerA = MockBukkit.createMockPlugin("OwnerA");
        ownerB = MockBukkit.createMockPlugin("OwnerB");
    }

    @AfterAll
    static void shutdown() {
        MockBukkit.unmock();
    }

    /** Recorded instead of scheduled; {@code runAll()} = the backstop firing. */
    private static final class RecordingRunner implements BreakEffectProviders.DelayedRunner {
        final List<Runnable> tasks = new ArrayList<>();
        final List<Long> delays = new ArrayList<>();

        @Override
        public void runLater(Runnable task, long delayTicks) {
            tasks.add(task);
            delays.add(delayTicks);
        }

        void runAll() {
            tasks.forEach(Runnable::run);
        }
    }

    private static final class FakeHandle implements DisplayHandle {
        boolean alive = true;
        Transformation tx = new Transformation(
                new Vector3f(), new Quaternionf(),
                new Vector3f(0.5f, 0.5f, 0.5f),
                new Quaternionf().rotateY((float) Math.PI));

        @Override public boolean isAlive() { return alive; }
        @Override public Transformation getTransformation() { return tx; }
        @Override public void setTransformation(Transformation t, int delay, int duration) { tx = t; }
        @Override public void despawn() { alive = false; }
    }

    private RecordingRunner runner;
    private BreakEffectProviders providers;

    @BeforeEach
    void setUp() {
        runner = new RecordingRunner();
        providers = new BreakEffectProviders(Logger.getLogger("test"), () -> 10_000L, runner);
    }

    private static FakeBlock fakeBlock(FakeHandle... handles) {
        List<ChunkRef> refs = new ArrayList<>();
        int i = 0;
        for (FakeHandle h : handles) {
            refs.add(new ChunkRef(h, new ChunkCoord(i++, 0, 0),
                    new Vector3f(0.125f, 0.125f, 0.125f), EnumSet.of(FaceDir.DOWN)));
        }
        TransportSession session = new TransportSession() {
            @Override public DisplayHandle spawn(Location o, ItemStack s, Transformation t, float v) {
                throw new UnsupportedOperationException();
            }
            @Override public void close() {
                for (FakeHandle h : handles) h.alive = false;
            }
        };
        return new FakeBlock(new Location(null, 0, 64, 0), BlockKey.of("minecraft:stone"),
                4, refs, new Quaternionf(), session);
    }

    private static ShatterContext context() {
        return new ShatterContext(null, new Vector(0, 0, 1), null,
                ShatterContext.Mode.POST_BREAK);
    }

    @Test
    void slotIsFirstWins() {
        BreakEffectProvider first = (h, c) -> true;
        BreakEffectProvider second = (h, c) -> true;
        assertTrue(providers.register(ownerA, first));
        assertFalse(providers.register(ownerB, second));
        // Same instance re-registering is a harmless success, not a conflict.
        assertTrue(providers.register(ownerA, first));
        assertFalse(providers.unregister(second));
        assertTrue(providers.unregister(first));
        // Slot is free again after unregister.
        assertTrue(providers.register(ownerB, second));
    }

    @Test
    void dispatchWithoutProviderDeclines() {
        FakeBlock fb = fakeBlock(new FakeHandle());
        assertFalse(providers.dispatch(fb, context()));
        assertFalse(fb.despawned());
        assertTrue(runner.tasks.isEmpty());
    }

    @Test
    void decliningProviderFallsThrough() {
        providers.register(ownerA, (h, c) -> false);
        FakeBlock fb = fakeBlock(new FakeHandle());
        assertFalse(providers.dispatch(fb, context()));
        assertFalse(fb.despawned());
        assertTrue(runner.tasks.isEmpty());
    }

    @Test
    void throwingProviderCountsAsDecline() {
        providers.register(ownerA, (h, c) -> { throw new IllegalStateException("boom"); });
        FakeBlock fb = fakeBlock(new FakeHandle());
        assertFalse(providers.dispatch(fb, context()));
        assertFalse(fb.despawned());
        assertTrue(runner.tasks.isEmpty());
    }

    @Test
    void handleExposesAliveChunksOnly() {
        FakeHandle dead = new FakeHandle();
        dead.alive = false;
        FakeHandle live = new FakeHandle();
        List<ShatterHandle> seen = new ArrayList<>();
        providers.register(ownerA, (h, c) -> { seen.add(h); return true; });

        assertTrue(providers.dispatch(fakeBlock(dead, live), context()));
        assertEquals(1, seen.getFirst().chunks().size());
    }

    @Test
    void claimSchedulesSafetyDespawn() {
        providers.register(ownerA, (h, c) -> true);
        FakeBlock fb = fakeBlock(new FakeHandle());

        assertTrue(providers.dispatch(fb, context()));
        assertEquals(1, runner.tasks.size());
        assertEquals(10_000L / 50L + 5L, runner.delays.getFirst());

        runner.runAll();
        assertTrue(fb.despawned());
    }

    @Test
    void safetyDespawnIsNoopAfterProviderDespawns() {
        List<ShatterHandle> handles = new ArrayList<>();
        providers.register(ownerA, (h, c) -> { handles.add(h); return true; });
        FakeBlock fb = fakeBlock(new FakeHandle());

        assertTrue(providers.dispatch(fb, context()));
        handles.getFirst().despawn();
        assertTrue(fb.despawned());
        runner.runAll(); // idempotent — must not throw
        assertTrue(fb.despawned());
    }

    @Test
    void unregisterDespawnsOutstandingClaims() {
        BreakEffectProvider provider = (h, c) -> true;
        providers.register(ownerA, provider);
        FakeBlock fb = fakeBlock(new FakeHandle());
        assertTrue(providers.dispatch(fb, context()));

        assertTrue(providers.unregister(provider));
        assertTrue(fb.despawned());
    }

    @Test
    void ownerDisableDetachesProviderAndDespawns() {
        providers.register(ownerA, (h, c) -> true);
        FakeBlock fb = fakeBlock(new FakeHandle());
        assertTrue(providers.dispatch(fb, context()));

        providers.onPluginDisable(new PluginDisableEvent(ownerA));
        assertTrue(fb.despawned());
        // Slot is free again.
        assertTrue(providers.register(ownerB, (h, c) -> true));
    }

    @Test
    void interiorFillFollowsProviderPreference() {
        assertFalse(providers.wantsInteriorFill());
        BreakEffectProvider wants = new BreakEffectProvider() {
            @Override public boolean onBlockShatter(ShatterHandle h, ShatterContext c) { return true; }
            @Override public boolean wantsInteriorFill() { return true; }
        };
        providers.register(ownerA, wants);
        assertTrue(providers.wantsInteriorFill());
        providers.unregister(wants);
        assertFalse(providers.wantsInteriorFill());
    }
}
