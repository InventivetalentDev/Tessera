# Extension API

Tessera bakes every supported block into an N×N×N lattice of player-head skins
(one MineSkin texture per visible chunk). The **`tessera-api`** artifact lets
*other* plugins reuse that pre-baked data — to build things like block-placing,
miniature-block, or decoration plugins — without bundling any of the data
themselves.

The host server supplies the data: a server with a MineSkin API key or a
[paid license](/paid-mode) bakes blocks on demand, while a server with neither
still serves the blocks bundled in the jar plus any admin-installed addon packs.
Your plugin ships nothing but a `compileOnly` dependency on the interfaces and
talks to whatever the live Tessera install has available.

## Add the dependency

```kotlin
repositories {
    maven("https://repo.inventivetalent.org/repository/public/")
}

dependencies {
    // Provided at runtime by the Tessera plugin — compileOnly, never shaded.
    compileOnly("org.inventivetalent.tessera:tessera-api:<version>")
}
```

Use the `tessera-api` version that matches the Tessera build you target. Then
declare Tessera as a dependency in your `plugin.yml` so it enables first:

```yaml
softdepend: [Tessera]   # or `depend: [Tessera]` if your plugin can't run without it
```

## Get the API

Tessera registers the implementation with Bukkit's `ServicesManager`:

```java
TesseraApi tessera = Tessera.api();          // convenience accessor, may be null
// equivalently:
TesseraApi tessera = Bukkit.getServicesManager().load(TesseraApi.class);

if (tessera == null) {
    getLogger().warning("Tessera not present — block textures unavailable");
    return;
}
```

Query methods are thread-safe. `requestBake` completes off the main thread — hop
back to the main thread before touching Bukkit state in its callback.

## Query what's available

```java
BlockKey stone = BlockKey.of("minecraft:stone");

boolean ready = tessera.isAvailable(stone);
int grid      = tessera.gridN();             // e.g. 4 → 4×4×4 lattice
Set<BlockKey> all = tessera.availableBlocks();
```

## Spawn a block from layout data

`layout(block, blockData)` returns one `ChunkLayout` per visible chunk, already
oriented for the placed blockstate (log axis, stair facing, …) and positioned so
adjacent chunks meet flush. Each entry carries the `Transformation` components
and the texture payload — you spawn and own the entities:

```java
BlockKey key = BlockKey.of("minecraft:oak_log");
BlockData state = Material.OAK_LOG.createBlockData();   // or a real placed state

List<ChunkLayout> chunks = tessera.layout(key, state);
Location origin = block.getLocation();                   // block's NW-down corner

for (ChunkLayout c : chunks) {
    origin.getWorld().spawn(origin, ItemDisplay.class, d -> {
        d.setItemStack(headItem(c.skin()));
        d.setTransformation(new Transformation(
                c.translation(),
                c.leftRotation(),
                new Vector3f(c.scale(), c.scale(), c.scale()),
                c.rightRotation()));
        d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
    });
}
```

Build the head item from the payload's MineSkin texture property (Paper API):

```java
private ItemStack headItem(SkinPayload skin) {
    ItemStack head = new ItemStack(Material.PLAYER_HEAD);
    SkullMeta meta = (SkullMeta) head.getItemMeta();
    PlayerProfile profile = Bukkit.createProfile(UUID.randomUUID(), null);
    profile.setProperty(new ProfileProperty("textures",
            skin.textureValue(), skin.textureSignature()));
    meta.setPlayerProfile(profile);
    head.setItemMeta(meta);
    return head;
}
```

Prefer `layout(...)` over hand-rolling positioning: it keeps Tessera's
face-orientation handling in one place. If you only want the raw data, use
`tessera.heads(BakeKey.untinted(key))` for the `ChunkCoord → SkinPayload` map and
do your own geometry.

## Bake blocks on demand

```java
tessera.requestBake(BlockKey.of("minecraft:diamond_block")).thenAccept(outcome -> {
    switch (outcome) {
        case SUCCESS        -> { /* now available — render on the main thread */ }
        case UNBAKEABLE     -> { /* non-cube / unsupported block */ }
        case NOT_CONFIGURED -> { /* server has no MineSkin key or license */ }
        case FAILED         -> { /* transient error — safe to retry */ }
    }
});
```

Baking is the baseline for any configured server, and the licensing path (a
server-set MineSkin key versus a license that proxies uploads — see
[Paid Build](/paid-mode)) is invisible to your plugin. Only `NOT_CONFIGURED`
signals a server that has neither and can therefore serve just its pre-bundled
blocks. `canBakeNewBlocks()` tells you that up front, so you can choose to offer
the full block palette or only `availableBlocks()`.

## React to new bakes

`TesseraBlockBakedEvent` fires on the main thread whenever a runtime bake makes a
new block available (a player break or a `requestBake`). Use it to refresh a
palette instead of polling:

```java
@EventHandler
public void onBaked(TesseraBlockBakedEvent event) {
    getLogger().info("Tessera baked " + event.block() + " at gridN=" + event.gridN());
}
```

## Replace the break animation (API v2)

A plugin can take over the animation Tessera plays when a block breaks by
registering a **break-effect provider**. Tessera still does everything up to
that moment — gating, variant rotation, lattice spawning, the progress-driven
mining wave, per-viewer transport — and then offers the surviving fragments to
your provider instead of running its built-in collapse:

```java
TesseraApi tessera = Tessera.api();
if (tessera == null || tessera.apiVersion() < 2) {
    getLogger().severe("Tessera with API v2 required");
    return;
}
tessera.registerBreakEffectProvider(this, new BreakEffectProvider() {
    @Override
    public boolean onBlockShatter(ShatterHandle handle, ShatterContext ctx) {
        for (ShatterChunk chunk : handle.chunks()) {
            // animate: chunk.setPose(centerOffset, tumble, scale, delay, interp)
        }
        // you now own the fragments — despawn when the effect is done:
        Bukkit.getScheduler().runTaskLater(plugin, handle::despawn, 40L);
        return true;   // claimed; false = let the built-in effect run
    }

    @Override
    public boolean wantsInteriorFill() {
        return true;   // solid lattice even if animation.fillInterior is off
    }
});
```

The contract, briefly:

- **One slot, first-wins.** A second plugin's registration fails with a log
  line; two providers fighting over the same break can't be reconciled. The
  provider is detached automatically when its plugin disables.
- **Claim = own the despawn.** Return `true` and you must eventually call
  `handle.despawn()` — that removes the fragments and frees Tessera's
  concurrency slot. As a backstop, Tessera force-despawns a claimed break
  after `limits.providerMaxEffectDurationMs` (config, default 10s);
  `despawn()` is idempotent so a well-behaved provider never notices.
- **Decline = built-in effect.** Return `false` (or throw — logged once) and
  Tessera animates the break exactly as if no provider were registered.
- **Progress mode hands over the remainder.** With the default
  `animation.mode: progress`, the mining wave consumes fragments while the
  player digs; on the real break your provider receives only what survived,
  positioned and scaled mid-wave. `ShatterContext.mode()` tells you which
  path you're on.
- **Pose, don't recompute.** `ShatterChunk.setPose(centerOffset, tumble,
  scale, delayTicks, durationTicks)` places a fragment's cube center relative
  to `handle.origin()` with a world-space rotation on top of the blockstate
  orientation. The player-head model's render-offset compensation is
  re-solved internally — with the raw `setTransformation` escape hatch,
  rotating the left rotation makes fragments orbit off-center. A positive
  `durationTicks` rides the client's display interpolation, so a handful of
  poses per second animates smoothly with no per-tick server work.
- **Main thread only**, like the rest of the break pipeline. Fragments are
  visible only to the breaker (`ShatterContext.breaker()`).

In-game check: `/tessera test stone` routes through the registered provider;
`/tessera test stone builtin` forces the built-in effect for comparison.

## Versioning

`TesseraApi.VERSION` (and `apiVersion()`) is bumped on incompatible changes. The
`tessera-api` artifact tracks the plugin version; depend on the one matching the
Tessera build you target.
