package org.inventivetalent.tessera.api.effect;

import org.inventivetalent.tessera.api.TesseraApi;
import org.bukkit.plugin.Plugin;

/**
 * Extension point for replacing Tessera's built-in break animation with a
 * custom effect. Register via
 * {@link TesseraApi#registerBreakEffectProvider(Plugin, BreakEffectProvider)}.
 *
 * <p>Tessera keeps full ownership of everything up to the moment the collapse
 * animation would play: gating (material/world lists, concurrency cap, break
 * timing), blockstate variant rotation, lattice spawning, the progress-driven
 * mining wave, and transport. When the block actually breaks, the registered
 * provider is offered the surviving fragments instead of the built-in effect.
 *
 * <p>In progress mode (the default) the shrink wave has usually consumed part
 * of the lattice by the time the block breaks — the provider receives only the
 * remaining fragments, already positioned and scaled mid-wave.
 *
 * <p>All calls happen on the main server thread.
 */
public interface BreakEffectProvider {

    /**
     * Offered a freshly broken block's fragment lattice.
     *
     * <p>Return {@code true} to claim the break: the provider now owns the
     * animation and <b>must eventually call {@link ShatterHandle#despawn()}</b>
     * — that releases the fragments and Tessera's concurrency slot. Tessera
     * schedules a safety despawn after {@code limits.providerMaxEffectDurationMs}
     * (config, default 10s) as a backstop; {@code despawn()} is idempotent, so
     * a well-behaved provider is unaffected by it.
     *
     * <p>Return {@code false} to decline — Tessera's built-in collapse effect
     * runs as if no provider were registered. A thrown exception is treated as
     * a decline (and logged once per provider).
     *
     * @param handle  the live fragment lattice; alive fragments only
     * @param context who broke what, and how the handoff happened
     * @return true if the provider claims the break and owns despawn
     */
    boolean onBlockShatter(ShatterHandle handle, ShatterContext context);

    /**
     * Consulted <em>before</em> the lattice spawns (both animation modes).
     * When {@code true}, Tessera populates interior grid cells (its donor-skin
     * interior fill) even if the server's {@code animation.fillInterior}
     * config is off, so a claimed break can work with a solid block rather
     * than a hollow shell. Only effective for {@code chunkGridSize >= 3};
     * interior cell count grows cubically with the grid size.
     */
    default boolean wantsInteriorFill() {
        return false;
    }
}
