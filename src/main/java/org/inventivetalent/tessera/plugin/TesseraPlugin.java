package org.inventivetalent.tessera.plugin;

import org.inventivetalent.tessera.api.TesseraApi;
import org.inventivetalent.tessera.api.event.TesseraBlockBakedEvent;
import org.inventivetalent.tessera.assemble.FakeBlockFactory;
import org.inventivetalent.tessera.assemble.HeadItemFactory;
import org.inventivetalent.tessera.assets.fetch.McAssetClient;
import org.inventivetalent.tessera.nms.BlockTintReader;
import org.inventivetalent.tessera.skin.HeadsRegistry;
import org.inventivetalent.tessera.skin.SkinDiskCache;
import org.inventivetalent.tessera.skin.SkinUploader;
import org.inventivetalent.tessera.skin.bake.BlockBaker;
import org.inventivetalent.tessera.skin.store.AddonPackLoader;
import org.inventivetalent.tessera.skin.store.HeadsStore;
import org.inventivetalent.tessera.skin.store.JsonMigrator;
import org.inventivetalent.tessera.skin.store.LayeredHeadsStore;
import org.inventivetalent.tessera.skin.store.TsraFolderStore;
import org.inventivetalent.tessera.skin.store.TsraFormat;
import org.inventivetalent.tessera.skin.store.TsraZipStore;
import org.inventivetalent.tessera.util.Hashing;
import org.inventivetalent.tessera.transport.DisplayTransport;
import org.inventivetalent.tessera.transport.bukkit.BukkitDisplayTransport;
import org.inventivetalent.tessera.transport.packet.PacketDisplayTransport;
import org.inventivetalent.tessera.util.PlatformDetector;
import org.bstats.bukkit.Metrics;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

public final class TesseraPlugin extends JavaPlugin {

    private TesseraConfig config;
    private HeadsRegistry registry;
    private LayeredHeadsStore headsStore;
    private HeadItemFactory itemFactory;
    private FakeBlockFactory blockFactory;
    private SkinUploader uploader;
    private SkinDiskCache diskCache;
    private BlockBaker baker;
    private java.util.concurrent.ExecutorService bakerExecutor;
    private BlockBreakProgressListener progressListener;
    /**
     * Platform-specific bridge that delivers progress events to
     * {@link #progressListener}. Concrete impl is loaded reflectively in
     * {@link #installProgressBridge} so platform-specific symbols (Paper
     * event types, PacketEvents API) don't link unless that platform is
     * actually present; the interface itself is Tessera-local and
     * platform-neutral. Null on Spigot installs without PacketEvents
     * (progress mode silently degrades to the post-break path).
     */
    private ProgressSource progressBridge;
    private BackendClient backendClient;
    private Path addonsDir;
    private BreakEffectProviders breakEffectProviders;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.config = TesseraConfig.from(getConfig());

        String mcVersion = PlatformDetector.minecraftVersion();
        int gridN = config.chunkGridSize();

        // Heads catalogs stack from most- to least-specific:
        //   1. plugins/Tessera/cache/heads-{gridN}/   (writable runtime store)
        //   2. plugins/Tessera/heads/*.ztsra          (admin-supplied addon packs)
        //   3. /heads-{gridN}.ztsra (jar resource)    (bundled with the plugin)
        // Reads fall through in that order so addon packs add to (or
        // override) the bundled jar while runtime bakes always win. Writes
        // go to layer 1; the jar resource and addon files are immutable.
        Path cacheRoot = getDataFolder().toPath().resolve("cache");
        Path pngDir = cacheRoot.resolve("head-pngs");
        Path assetsDir = cacheRoot.resolve("assets");
        Path skinCacheFile = cacheRoot.resolve("skins.json");
        Path runtimeStoreRoot = cacheRoot.resolve("heads-" + gridN);
        this.addonsDir = getDataFolder().toPath().resolve("heads");
        try {
            Files.createDirectories(runtimeStoreRoot);
            Files.createDirectories(addonsDir);
        } catch (java.io.IOException io) {
            getLogger().warning("Failed to create store dirs: " + io.getMessage());
        }

        TsraFolderStore runtimeStore = new TsraFolderStore(getLogger(), runtimeStoreRoot);
        if (runtimeStore.manifest().isEmpty()) {
            runtimeStore.writeManifest(new TsraFormat.Manifest(gridN, mcVersion,
                    "Tessera/" + getDescription().getVersion()));
        }
        // One-shot migration from any leftover heads-{gridN}.json sitting
        // next to the runtime store. Renames to .migrated on success so
        // subsequent boots short-circuit this branch.
        Path legacyJson = cacheRoot.resolve("heads-" + gridN + ".json");
        if (Files.isRegularFile(legacyJson)) {
            int migrated = JsonMigrator.migrate(getLogger(), legacyJson, runtimeStore, gridN, mcVersion);
            if (migrated > 0) {
                try {
                    Files.move(legacyJson, legacyJson.resolveSibling(legacyJson.getFileName() + ".migrated"));
                } catch (java.io.IOException io) {
                    getLogger().warning("[tsra-migrate] failed to rename " + legacyJson + ": " + io.getMessage());
                }
            }
        }

        List<HeadsStore> initialAddons = new ArrayList<>();
        for (AddonPackLoader.LoadedAddon addon : AddonPackLoader.load(getLogger(), addonsDir, gridN)) {
            initialAddons.add(addon.store());
        }
        Optional<TsraZipStore> bundled = TsraZipStore.fromClasspath(
                getLogger(), "/heads-" + gridN + TsraFormat.ZIP_EXTENSION);
        this.headsStore = new LayeredHeadsStore(
                runtimeStore, initialAddons, bundled.orElse(null), addonsDir, gridN);

        this.registry = HeadsRegistry.loadFrom(
                getLogger(), headsStore, gridN, mcVersion, config.skinCacheCapacity());

        this.itemFactory = new HeadItemFactory(getLogger());
        DisplayTransport transport = pickTransport(config);
        this.blockFactory = new FakeBlockFactory(itemFactory, registry, transport);

        // Runtime baker: kicks in when a player breaks a block we don't
        // have in the bundled heads file yet. Uses a small thread pool so
        // multiple concurrent first-time breaks don't block each other.
        //
        // Licensed mode (license.key set in config.yml): the BackendClient
        // is wired up so archive endpoints work. MineSkin traffic routes
        // through our backend by default, but if the operator sets
        // mineskin.apiKey in config.yml we honor that and upload directly
        // to MineSkin with their key instead — useful for buyers who already
        // have a MineSkin account they'd rather use.
        // See org.inventivetalent.tessera.plugin.License for key format details.
        String pluginVersion = getDescription().getVersion();
        String userAgent = "Tessera/" + pluginVersion;
        String configuredApiKey = config.mineskinApiKey();
        boolean hasCustomApiKey = configuredApiKey != null && !configuredApiKey.isBlank();
        String rawLicense = config.licenseKey();
        if (rawLicense != null && !rawLicense.isBlank() && !config.hasLicense()) {
            getLogger().warning(
                    "license.key is set but doesn't match the LemonSqueezy UUID format"
                    + " (expected 8-4-4-4-12 hex). Running in free mode — fix the key and"
                    + " restart to enable licensed features.");
        }
        if (config.hasLicense()) {
            String serverId = computeServerId();
            SkinUploader.PaidContext paid = new SkinUploader.PaidContext(
                    rawLicense,
                    License.distributorUserIdOrNull(),
                    License.distributorResourceIdOrNull(),
                    pluginVersion,
                    serverId);
            this.backendClient = new BackendClient(getLogger(), userAgent, paid);
            if (hasCustomApiKey) {
                this.uploader = new SkinUploader(getLogger(), userAgent, configuredApiKey);
                getLogger().info("Tessera in licensed mode (uploads via custom MineSkin API key)");
            } else {
                this.uploader = new SkinUploader(getLogger(), userAgent, null, paid);
                getLogger().info("Tessera in licensed mode");
            }
        } else {
            this.uploader = new SkinUploader(getLogger(), userAgent, configuredApiKey);
            this.backendClient = null;
        }
        McAssetClient assets = new McAssetClient(assetsDir);
        this.diskCache = new SkinDiskCache(getLogger(), skinCacheFile);
        this.bakerExecutor = Executors.newFixedThreadPool(2, named("Tessera-Baker"));
        this.baker = new BlockBaker(getLogger(), () -> this.config.debug(), assets, mcVersion, registry, uploader, diskCache, pngDir, bakerExecutor);

        // Break-effect provider slot (extension API v2): a third-party plugin
        // may register a provider that replaces the built-in collapse effect;
        // both break listeners consult this before running it. Registered as
        // a Listener for PluginDisableEvent so a dying provider plugin is
        // detached (and its claimed breaks despawned) automatically.
        this.breakEffectProviders = new BreakEffectProviders(getLogger(),
                () -> this.config.providerMaxEffectDurationMs(),
                (task, delayTicks) -> getServer().getScheduler().runTaskLater(this, task, delayTicks));
        getServer().getPluginManager().registerEvents(breakEffectProviders, this);

        // Public extension API: let third-party plugins read pre-baked block
        // data and request bakes (see org.inventivetalent.tessera.api). Exposed
        // via Bukkit's ServicesManager — consumers load TesseraApi.class. The
        // bake hook fires TesseraBlockBakedEvent on the main thread so dependent
        // plugins can react to newly-available blocks without polling.
        TesseraApiImpl api = new TesseraApiImpl(this, registry, baker, blockFactory);
        getServer().getServicesManager().register(TesseraApi.class, api, this, ServicePriority.Normal);
        baker.onBaked(key -> getServer().getScheduler().runTask(this,
                () -> getServer().getPluginManager().callEvent(
                        new TesseraBlockBakedEvent(key.block(), config.chunkGridSize()))));

        // Inject the vanilla grass/foliage colormaps into NMS so server-side
        // Biome.getGrassColor() / getFoliageColor() return real per-biome
        // values. Without this, tinted-block bakes get tint=0 and skip
        // (server has the colormap-PNG-loading code under client-only paths).
        if (config.enableTintedBlocks()) {
            BlockTintReader.prepareColormaps(assets, mcVersion, getLogger());
        }

        AtomicInteger active = new AtomicInteger();
        ProgressTracker tracker = new ProgressTracker();
        this.progressListener = new BlockBreakProgressListener(this, blockFactory, registry, active, tracker);
        getServer().getPluginManager().registerEvents(progressListener, this);
        getServer().getPluginManager().registerEvents(
                new BlockBreakListener(this, blockFactory, registry, baker, active, progressListener), this);
        progressListener.start();
        this.progressBridge = installProgressBridge(progressListener);

        PluginCommand cmd = getCommand("tessera");
        if (cmd != null) {
            TesseraCommand tc = new TesseraCommand(this, blockFactory, registry, baker);
            cmd.setExecutor(tc);
            cmd.setTabCompleter(tc);
        }

        // Pre-existing addon packs were loaded into the layered store before
        // the registry was built, but a runtime download via /tessera
        // archives lands files later — the registry's reindex() call walks
        // listBlocks() again to pick them up.

        getLogger().info("Tessera enabled: gridN=" + config.chunkGridSize()
                + ", mcVersion=" + mcVersion
                + ", mineskin=" + (config.mineskinApiKey().isBlank() ? "off" : "configured"));

        if (config.metrics()) new Metrics(this, 31093);
    }

    @Override
    public void onDisable() {
        if (progressBridge != null) progressBridge.shutdown();
        progressBridge = null;
        if (breakEffectProviders != null) breakEffectProviders.shutdown();
        if (progressListener != null) progressListener.shutdown();
        if (itemFactory != null) itemFactory.clear();
        if (uploader != null) uploader.cancelAll();
        if (bakerExecutor != null) bakerExecutor.shutdownNow();
        if (headsStore != null) headsStore.close();
        getLogger().info("Tessera disabled");
    }

    /**
     * Picks and registers the progress-event bridge for this platform:
     * <ul>
     *   <li>Paper: {@code PaperProgressEventBridge} subscribes to
     *       {@code BlockBreakProgressUpdateEvent}.</li>
     *   <li>Non-Paper + PacketEvents installed:
     *       {@code PacketEventsProgressSource} ticks per-player progress
     *       from digging packets.</li>
     *   <li>Otherwise: null, with a warning. Progress mode silently
     *       degrades — {@code BlockBreakListener}'s post-break path still
     *       handles real-break cleanup.</li>
     * </ul>
     * Concrete classes are loaded via {@link Class#forName} so this class
     * never links Paper-only or PacketEvents-only symbols on installs
     * missing them, but once loaded we hold the bridge through the
     * platform-neutral {@link ProgressSource} interface and call its
     * methods directly.
     */
    private ProgressSource installProgressBridge(BlockBreakProgressListener listener) {
        if (PlatformDetector.PAPER) {
            ProgressSource s = tryLoadProgressSource(
                    "org.inventivetalent.tessera.plugin.PaperProgressEventBridge", listener);
            if (s != null) { s.register(); return s; }
        }
        if (PlatformDetector.PACKET_EVENTS) {
            ProgressSource s = tryLoadProgressSource(
                    "org.inventivetalent.tessera.plugin.PacketEventsProgressSource", listener);
            if (s != null) { s.register(); return s; }
        }
        getLogger().warning("Progress mode unavailable: no Paper BlockBreakProgressUpdateEvent"
                + " and PacketEvents plugin is not installed. Install PacketEvents on Spigot"
                + " to get the chunked-shrink-during-mining animation; without it, only the"
                + " post-break shatter effect runs.");
        return null;
    }

    private ProgressSource tryLoadProgressSource(String className, BlockBreakProgressListener listener) {
        try {
            Class<?> cls = Class.forName(className);
            return (ProgressSource) cls
                    .getConstructor(TesseraPlugin.class, BlockBreakProgressListener.class)
                    .newInstance(this, listener);
        } catch (Throwable t) {
            getLogger().warning("[progress] " + className + " failed to load: "
                    + t.getClass().getSimpleName() + " — " + t.getMessage());
            return null;
        }
    }

    private static ThreadFactory named(String name) {
        AtomicInteger seq = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, name + "-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    public TesseraConfig tesseraConfig() {
        return config;
    }

    public void reloadTesseraConfig() {
        reloadConfig();
        this.config = TesseraConfig.from(getConfig());
    }

    /** Layered store accessor used by {@code /tessera archives} to reload addons after a download. */
    public LayeredHeadsStore headsStore() { return headsStore; }

    /** {@code null} in free mode. */
    public BackendClient backendClient() { return backendClient; }

    /** Addons directory where {@code .ztsra} packs land (both at startup and runtime downloads). */
    public Path addonsDir() { return addonsDir; }

    public HeadsRegistry registry() { return registry; }

    /** Break-effect provider slot; both break listeners consult it before the built-in effect. */
    public BreakEffectProviders breakEffectProviders() { return breakEffectProviders; }

    /**
     * Stable per-install identifier sent as {@code X-Tessera-Server-Id} so
     * the backend can flag a single license seen across many distinct
     * servers (jar copy). Derived from the absolute path of the server's
     * working directory plus the {@code server-id} line from
     * {@code server.properties}. Both inputs are stable across restarts and
     * distinct per real install; neither contains anything sensitive enough
     * to warrant transmitting in clear. We send the SHA-256 hex truncated
     * to 16 chars (64 bits — plenty to disambiguate).
     */
    private String computeServerId() {
        String workingDir = java.nio.file.Paths.get(".").toAbsolutePath().normalize().toString();
        String serverId = "";
        try {
            Path props = java.nio.file.Paths.get("server.properties");
            if (Files.isRegularFile(props)) {
                for (String line : Files.readAllLines(props)) {
                    if (line.startsWith("server-id=")) {
                        serverId = line.substring("server-id=".length()).trim();
                        break;
                    }
                }
            }
        } catch (java.io.IOException io) {
            getLogger().fine("[server-id] could not read server.properties: " + io.getMessage());
        }
        return Hashing.sha256OfStrings(List.of(workingDir, serverId)).substring(0, 16);
    }

    private DisplayTransport pickTransport(TesseraConfig cfg) {
        if (cfg.transport() == TesseraConfig.Transport.BUKKIT) {
            getLogger().info("Transport: bukkit (Paper API)");
            return new BukkitDisplayTransport(this);
        }
        PacketDisplayTransport packet = new PacketDisplayTransport();
        if (packet.isAvailable()) {
            getLogger().info("Transport: packet (NMS direct)");
            return packet;
        }
        getLogger().warning("Packet transport unavailable (reflection init failed — MC update may have"
                + " renamed Display fields). Falling back to Bukkit transport.");
        return new BukkitDisplayTransport(this);
    }
}
