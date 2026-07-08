package org.inventivetalent.tessera.plugin;

import org.inventivetalent.tessera.api.effect.BreakEffectProvider;
import org.inventivetalent.tessera.api.effect.ShatterContext;
import org.inventivetalent.tessera.core.FakeBlock;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/**
 * Single-slot registry and dispatcher for {@link BreakEffectProvider}s.
 *
 * <p>Both break listeners route through {@link #dispatch} at the moment they
 * would run the built-in collapse effect; a registered provider gets first
 * refusal. Claimed FakeBlocks are tracked so they can be force-despawned when
 * the provider unregisters (or its plugin disables) mid-effect, and each claim
 * schedules a safety despawn at {@code limits.providerMaxEffectDurationMs} so
 * a provider that forgets its despawn obligation can't hold concurrency slots
 * forever — {@code FakeBlock.despawn()} is idempotent, so the backstop is a
 * no-op for well-behaved providers.
 *
 * <p>Main-thread only, like everything else in the break pipeline.
 */
public final class BreakEffectProviders implements Listener {

    /** Schedules the safety-despawn backstop; injected so tests run scheduler-free. */
    @FunctionalInterface
    interface DelayedRunner {
        void runLater(Runnable task, long delayTicks);
    }

    private record Registration(Plugin owner, BreakEffectProvider provider) {}

    private final Logger logger;
    private final LongSupplier maxEffectDurationMs;
    private final DelayedRunner scheduler;

    private Registration current;
    /** True after the current provider's first thrown exception was logged. */
    private boolean throwLogged;
    private final Set<FakeBlock> outstanding =
            Collections.newSetFromMap(new IdentityHashMap<>());

    BreakEffectProviders(Logger logger, LongSupplier maxEffectDurationMs, DelayedRunner scheduler) {
        this.logger = logger;
        this.maxEffectDurationMs = maxEffectDurationMs;
        this.scheduler = scheduler;
    }

    /** First-wins single slot; re-registering the same provider instance is a no-op success. */
    public boolean register(Plugin owner, BreakEffectProvider provider) {
        if (current != null) {
            if (current.provider() == provider) return true;
            logger.warning("Break-effect provider from " + owner.getName()
                    + " rejected: " + current.owner().getName()
                    + " already registered one. Only a single provider can drive break effects.");
            return false;
        }
        current = new Registration(owner, provider);
        throwLogged = false;
        logger.info("Break-effect provider registered by " + owner.getName());
        return true;
    }

    /** Removes {@code provider} if registered; force-despawns any breaks it still owns. */
    public boolean unregister(BreakEffectProvider provider) {
        if (current == null || current.provider() != provider) return false;
        logger.info("Break-effect provider from " + current.owner().getName() + " unregistered");
        current = null;
        despawnOutstanding();
        return true;
    }

    /**
     * True while a provider is registered. Callers with expensive handoff prep
     * (materializing pending chunks, decompressing the shell) check this first
     * so the work only happens when someone can claim it.
     */
    public boolean hasProvider() {
        return current != null;
    }

    /** True when the registered provider requests interior fill for spawned lattices. */
    public boolean wantsInteriorFill() {
        Registration reg = current;
        if (reg == null) return false;
        try {
            return reg.provider().wantsInteriorFill();
        } catch (Throwable t) {
            logThrow(reg, t);
            return false;
        }
    }

    /**
     * Offer {@code fakeBlock} to the registered provider. Returns true iff the
     * provider claimed it — the caller must then skip the built-in effect. On
     * false (no provider, decline, or provider threw) the caller runs the
     * built-in effect exactly as before.
     */
    public boolean dispatch(FakeBlock fakeBlock, ShatterContext context) {
        Registration reg = current;
        if (reg == null || fakeBlock.despawned()) return false;

        boolean claimed;
        try {
            claimed = reg.provider().onBlockShatter(new ShatterHandleImpl(fakeBlock), context);
        } catch (Throwable t) {
            logThrow(reg, t);
            return false;
        }
        if (!claimed) return false;

        outstanding.add(fakeBlock);
        fakeBlock.onDespawn(() -> outstanding.remove(fakeBlock));
        scheduler.runLater(fakeBlock::despawn, maxEffectDurationMs.getAsLong() / 50L + 5L);
        return true;
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent event) {
        if (current != null && current.owner() == event.getPlugin()) {
            unregister(current.provider());
        }
    }

    /** Plugin shutdown: drop the registration and despawn everything still owned. */
    public void shutdown() {
        current = null;
        despawnOutstanding();
    }

    private void despawnOutstanding() {
        // Despawn callbacks mutate `outstanding`; iterate a copy.
        for (FakeBlock fb : new ArrayList<>(outstanding)) {
            try {
                fb.despawn();
            } catch (RuntimeException re) {
                logger.warning("despawn of provider-owned FakeBlock failed: " + re.getMessage());
            }
        }
        outstanding.clear();
    }

    private void logThrow(Registration reg, Throwable t) {
        if (throwLogged) return;
        throwLogged = true;
        logger.warning("Break-effect provider from " + reg.owner().getName()
                + " threw " + t.getClass().getSimpleName() + " (" + t.getMessage()
                + "); treating as decline. Further exceptions from this provider"
                + " are suppressed from the log.");
    }
}
