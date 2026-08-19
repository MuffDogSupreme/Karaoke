package xyz.muffev.karaoke;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

@SuppressWarnings("deprecation")
public final class KaraokePlugin extends JavaPlugin {

    public enum ParticipantRole { SINGER, JUDGE, LISTENER }

    private static KaraokePlugin instance;

    // ── Event state ──────────────────────────────────────────────────────────
    private boolean eventActive;
    private UUID    currentSinger;
    private boolean singerDropped;        // true while the stage-drop sequence is in progress

    // ── Round timer ──────────────────────────────────────────────────────────
    private BukkitTask roundTimerTask;
    private long       remainingRoundTicks;

    // ── Scores ───────────────────────────────────────────────────────────────
    private final Map<UUID, Double> judgeScores    = new ConcurrentHashMap<>();
    private final Map<UUID, Double> audienceScores = new ConcurrentHashMap<>();

    // ── Singer queue (main-thread only) ──────────────────────────────────────
    private final List<UUID> singerQueue = new ArrayList<>();

    // ── Vote deduplication: singer UUID → set of voter UUIDs ─────────────────
    private final Map<UUID, Set<UUID>> singerVoters = new ConcurrentHashMap<>();

    // ── Stage-drop block snapshot ─────────────────────────────────────────────
    private final Map<String, Material> savedStageBlocks = new HashMap<>();

    // ── Scheduled tasks ───────────────────────────────────────────────────────
    private BukkitTask countdownTask;
    private BukkitTask stageRestoreTask;
    private long       remainingCountdownTicks;

    // ── Persistence ───────────────────────────────────────────────────────────
    private File              dataFile;
    private FileConfiguration dataConfig;

    // ── NamespacedKeys ────────────────────────────────────────────────────────
    private NamespacedKey playerTargetKey;
    private NamespacedKey menuActionKey;
    private NamespacedKey pageDataKey;

    // ── Cached timer display ──────────────────────────────────────────────────
    private long   countdownTicks;
    private String countdownDisplay;

    // =========================================================================
    // Lifecycle
    // =========================================================================

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();
        initialiseDataConfig();
        initialiseKeys();

        // Events directory for match logs
        File eventsDir = new File(getDataFolder(), "events");
        if (!eventsDir.exists()) eventsDir.mkdirs();

        // Register PlaceholderAPI if available
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            new KaraokeExpansion(this).register();
            getLogger().info("PlaceholderAPI expansion registered.");
        }

        loadScoresFromData();

        // Register commands and events
        KaraokeCommand engine = new KaraokeCommand(this);
        Objects.requireNonNull(getCommand("karaoke")).setExecutor(engine);
        Objects.requireNonNull(getCommand("karaoke")).setTabCompleter(engine);
        Objects.requireNonNull(getCommand("vote")).setExecutor(engine);
        Bukkit.getPluginManager().registerEvents(engine, this);

        getLogger().info("KaraokePlugin enabled successfully.");
    }

    @Override
    public void onDisable() {
        cancelCountdownTask();
        cancelStageRestoreTask();
        cancelRoundTimer();
        if (eventActive) {
            saveScoresToData();
            // Clean up listener role from default group
            clearListenerRoleGlobal();
            getLogger().warning("Shutdown mid-event — scores saved. Listener role removed from default group.");
        }
        saveDataConfig();
    }

    // =========================================================================
    // Data-config lifecycle
    // =========================================================================

    private void initialiseDataConfig() {
        if (!getDataFolder().exists()) getDataFolder().mkdirs();
        dataFile = new File(getDataFolder(), "data.yml");
        if (!dataFile.exists()) {
            try {
                dataFile.createNewFile();
                dataConfig = YamlConfiguration.loadConfiguration(dataFile);
                dataConfig.set("staff-registry.judges", new ArrayList<>());
                dataConfig.set("timers.countdown-ticks",   0L);
                dataConfig.set("timers.countdown-display", "");
                dataConfig.createSection("locations");
                dataConfig.createSection("visual-displays");
                saveDataConfig();
            } catch (IOException e) {
                getLogger().log(Level.SEVERE, "Unable to create data.yml!", e);
            }
        }
        reloadDataConfig();
        ensureDataDefaults();
        countdownTicks   = dataConfig.getLong("timers.countdown-ticks", 0L);
        countdownDisplay = dataConfig.getString("timers.countdown-display", "");
    }

    private void initialiseKeys() {
        playerTargetKey = new NamespacedKey(this, "player-target");
        menuActionKey   = new NamespacedKey(this, "menu-action");
        pageDataKey     = new NamespacedKey(this, "page-data");
    }

    public void reloadPluginConfig() {
        reloadConfig();
        reloadDataConfig();
        ensureDataDefaults();
        countdownTicks   = dataConfig.getLong("timers.countdown-ticks", 0L);
        countdownDisplay = dataConfig.getString("timers.countdown-display", "");
        getLogger().info("Karaoke configuration reloaded.");
    }

    public void reloadDataConfig() {
        dataConfig = YamlConfiguration.loadConfiguration(dataFile);
    }

    private void ensureDataDefaults() {
        boolean changed = false;
        if (!dataConfig.isList("staff-registry.judges"))     { dataConfig.set("staff-registry.judges", new ArrayList<>()); changed = true; }
        if (!dataConfig.isSet("timers.countdown-ticks"))     { dataConfig.set("timers.countdown-ticks", 0L);               changed = true; }
        if (!dataConfig.isSet("timers.countdown-display"))   { dataConfig.set("timers.countdown-display", "");             changed = true; }
        if (!dataConfig.isConfigurationSection("locations"))      { dataConfig.createSection("locations");       changed = true; }
        if (!dataConfig.isConfigurationSection("visual-displays")){ dataConfig.createSection("visual-displays"); changed = true; }
        if (changed) saveDataConfig();
    }

    public FileConfiguration getDataConfig() {
        if (dataConfig == null) reloadDataConfig();
        return dataConfig;
    }

    public void saveDataConfig() {
        if (dataConfig == null || dataFile == null) return;
        try { dataConfig.save(dataFile); }
        catch (IOException ex) { getLogger().log(Level.SEVERE, "Critical I/O error writing data.yml.", ex); }
    }

    // =========================================================================
    // Score persistence
    // =========================================================================

    public void saveScoresToData() {
        FileConfiguration data = getDataConfig();
        data.set("active-session", null);
        if (!judgeScores.isEmpty() || !audienceScores.isEmpty()) {
            data.set("active-session.event-active", eventActive);
            if (currentSinger != null) data.set("active-session.current-singer", currentSinger.toString());
            judgeScores.forEach((uuid, score)    -> data.set("active-session.judge-scores."    + uuid, score));
            audienceScores.forEach((uuid, score) -> data.set("active-session.audience-scores." + uuid, score));
        }
        saveDataConfig();
    }

    public void loadScoresFromData() {
        FileConfiguration data = getDataConfig();
        ConfigurationSection session = data.getConfigurationSection("active-session");
        if (session == null) return;

        ConfigurationSection jSec = session.getConfigurationSection("judge-scores");
        if (jSec != null) jSec.getKeys(false).forEach(k -> {
            try { judgeScores.put(UUID.fromString(k), jSec.getDouble(k)); } catch (IllegalArgumentException ignored) {}
        });

        ConfigurationSection aSec = session.getConfigurationSection("audience-scores");
        if (aSec != null) aSec.getKeys(false).forEach(k -> {
            try { audienceScores.put(UUID.fromString(k), aSec.getDouble(k)); } catch (IllegalArgumentException ignored) {}
        });

        String singerStr = session.getString("current-singer");
        if (singerStr != null) {
            try { currentSinger = UUID.fromString(singerStr); } catch (IllegalArgumentException ignored) {}
        }
        if (!judgeScores.isEmpty()) getLogger().info("Restored " + judgeScores.size() + " score entries from previous session.");
    }

    public void clearSessionData() {
        getDataConfig().set("active-session", null);
        saveDataConfig();
    }

    // =========================================================================
    // LuckPerms — console command integration
    // =========================================================================

    /** Dispatches an LP command on the main thread via the server console. */
    private void dispatchLP(String command) {
        ConsoleCommandSender console = Bukkit.getConsoleSender();
        if (Bukkit.isPrimaryThread()) {
            Bukkit.dispatchCommand(console, command);
        } else {
            Bukkit.getScheduler().runTask(this, () -> Bukkit.dispatchCommand(console, command));
        }
    }

    private String lpSingerGroup()   { return getConfig().getString("roles.luckperms-singer-group",   "singer");   }
    private String lpJudgeGroup()    { return getConfig().getString("roles.luckperms-judge-group",    "judge");    }
    private String lpListenerGroup() { return getConfig().getString("roles.luckperms-listener-group", "listener"); }

    /**
     * Reads a command template from luckperms-commands.<key> in config.yml,
     * then substitutes {player}, {group}, and {ordinal} placeholders.
     * If the config key is missing the command is skipped silently.
     */
    private void runLPCmd(String key, String player, String group, int ordinal) {
        String template = getConfig().getString("luckperms-commands." + key, "");
        if (template.isBlank()) return;
        String cmd = template
                .replace("{player}",  player  != null ? player  : "")
                .replace("{group}",   group   != null ? group   : "")
                .replace("{ordinal}", String.valueOf(ordinal));
        dispatchLP(cmd);
    }

    /** Grants singer role to a player by name. */
    public void applySingerRole(String playerName) {
        runLPCmd("singer-add", playerName, lpSingerGroup(), 0);
    }

    /** Removes singer role from a player by name. */
    public void removeSingerRole(String playerName) {
        runLPCmd("singer-remove", playerName, lpSingerGroup(), 0);
    }

    /** Grants judge role to a player by name. */
    public void applyJudgeRole(String playerName) {
        runLPCmd("judge-add", playerName, lpJudgeGroup(), 0);
    }

    /** Removes judge role from a player by name. */
    public void removeJudgeRole(String playerName) {
        runLPCmd("judge-remove", playerName, lpJudgeGroup(), 0);
    }

    /**
     * Adds the listener group as a parent of the 'default' group.
     * This gives ALL players the listener permission set without iterating over them.
     */
    public void applyListenerRoleGlobal() {
        runLPCmd("listener-add", null, lpListenerGroup(), 0);
    }

    /** Removes the listener group from the 'default' group parent list. */
    public void clearListenerRoleGlobal() {
        runLPCmd("listener-remove", null, lpListenerGroup(), 0);
    }

    /**
     * Sets a judge suffix via the command in luckperms-commands.judge-suffix-set.
     * {ordinal} is replaced with the judge's position number (1, 2, 3…).
     */
    public void applyJudgeSuffix(String playerName, int ordinal) {
        runLPCmd("judge-suffix-set", playerName, null, ordinal);
    }

    /** Clears the suffix meta entry applied by this plugin. */
    public void clearJudgeSuffix(String playerName) {
        runLPCmd("judge-suffix-clear", playerName, null, 0);
    }

    // =========================================================================
    // Location helpers
    // =========================================================================

    public Optional<Location> resolveLocation(String path) {
        ConfigurationSection section = getDataConfig().getConfigurationSection(path);
        if (section == null || section.getKeys(false).isEmpty())
            section = getConfig().getConfigurationSection(path);
        if (section == null) return Optional.empty();
        return buildLocation(section);
    }

    public void storeLocation(String path, Location location) {
        if (location.getWorld() == null) return;
        FileConfiguration data = getDataConfig();
        data.set(path + ".world", location.getWorld().getName());
        data.set(path + ".x",     location.getX());
        data.set(path + ".y",     location.getY());
        data.set(path + ".z",     location.getZ());
        data.set(path + ".yaw",   (double) location.getYaw());
        data.set(path + ".pitch", (double) location.getPitch());
        saveDataConfig();
    }

    public Optional<Location> resolveJudgeDisplayBlock(int index) {
        String path = "visual-displays.judge-" + index + "-block";
        ConfigurationSection section = getDataConfig().getConfigurationSection(path);
        if (section == null || section.getKeys(false).isEmpty())
            section = getConfig().getConfigurationSection("visual-displays.judge-" + index + "-block");
        if (section == null) return Optional.empty();
        return buildLocation(section);
    }

    public void storeJudgeDisplayBlock(int index, Location location) {
        if (location.getWorld() == null) return;
        String path = "visual-displays.judge-" + index + "-block";
        FileConfiguration data = getDataConfig();
        data.set(path + ".world", location.getWorld().getName());
        data.set(path + ".x",     location.getBlockX());
        data.set(path + ".y",     location.getBlockY());
        data.set(path + ".z",     location.getBlockZ());
        saveDataConfig();
    }

    public boolean isDataLocationSet(String path) {
        return getDataConfig().isSet(path + ".world");
    }

    public boolean isJudgeDisplayBlockSet(int index) {
        return getDataConfig().isSet("visual-displays.judge-" + index + "-block.world");
    }

    public void resetJudgeDisplayBlocks() {
        for (int i = 1; i <= 4; i++) {
            final int fi = i;
            resolveJudgeDisplayBlock(fi).ifPresent(loc -> {
                if (loc.getWorld() != null) loc.getBlock().setType(Material.BLACK_CONCRETE);
            });
        }
    }

    public void setJudgeDisplayBlock(int index, Material material) {
        resolveJudgeDisplayBlock(index).ifPresent(loc -> {
            if (loc.getWorld() != null) loc.getBlock().setType(material);
        });
    }

    private Optional<Location> buildLocation(ConfigurationSection section) {
        String worldName = section.getString("world");
        if (worldName == null || worldName.isBlank()) return Optional.empty();
        World world = Bukkit.getWorld(worldName);
        if (world == null) return Optional.empty();
        return Optional.of(new Location(world,
                section.getDouble("x"), section.getDouble("y"), section.getDouble("z"),
                (float) section.getDouble("yaw", 0.0), (float) section.getDouble("pitch", 0.0)));
    }

    // =========================================================================
    // Stage-block snapshot
    // =========================================================================

    private static String blockKey(Location loc) {
        return loc.getWorld().getName() + ":" + loc.getBlockX() + ":" + loc.getBlockY() + ":" + loc.getBlockZ();
    }

    public void saveStageBlock(Location loc, Material mat) { savedStageBlocks.put(blockKey(loc), mat); }
    public Map<String, Material> getSavedStageBlocks()     { return Collections.unmodifiableMap(savedStageBlocks); }
    public boolean hasSavedStageBlocks()                   { return !savedStageBlocks.isEmpty(); }
    public void clearSavedStageBlocks()                    { savedStageBlocks.clear(); }

    // =========================================================================
    // Task management
    // =========================================================================

    public void setCountdownTask(BukkitTask t)       { this.countdownTask = t; }
    public void cancelCountdownTask() {
        if (countdownTask != null && !countdownTask.isCancelled()) countdownTask.cancel();
        countdownTask = null;
        remainingCountdownTicks = 0;
    }
    public boolean isCountdownRunning() { return countdownTask != null && !countdownTask.isCancelled(); }
    public long  getRemainingCountdownTicks()         { return remainingCountdownTicks; }
    public void  setRemainingCountdownTicks(long t)   { this.remainingCountdownTicks = Math.max(0, t); }

    public void setStageRestoreTask(BukkitTask t)    { this.stageRestoreTask = t; }
    public void cancelStageRestoreTask() {
        if (stageRestoreTask != null && !stageRestoreTask.isCancelled()) stageRestoreTask.cancel();
        stageRestoreTask = null;
    }

    // ── Round timer ──────────────────────────────────────────────────────────
    public void setRoundTimerTask(BukkitTask t)       { this.roundTimerTask = t; }
    public void cancelRoundTimer() {
        if (roundTimerTask != null && !roundTimerTask.isCancelled()) roundTimerTask.cancel();
        roundTimerTask = null;
        remainingRoundTicks = 0;
    }
    public boolean isRoundTimerRunning()              { return roundTimerTask != null && !roundTimerTask.isCancelled(); }
    public long  getRemainingRoundTicks()             { return remainingRoundTicks; }
    public void  setRemainingRoundTicks(long t)       { this.remainingRoundTicks = Math.max(0, t); }

    // =========================================================================
    // Judge registry
    // =========================================================================

    public List<String> getJudgeRegistry() {
        return new ArrayList<>(getDataConfig().getStringList("staff-registry.judges"));
    }

    public boolean isJudge(UUID uuid) {
        return getDataConfig().getStringList("staff-registry.judges").contains(uuid.toString());
    }

    public boolean addJudge(UUID uuid) {
        List<String> judges = getDataConfig().getStringList("staff-registry.judges");
        if (judges.contains(uuid.toString())) return false;
        judges.add(uuid.toString());
        getDataConfig().set("staff-registry.judges", judges);
        saveDataConfig();
        return true;
    }

    public boolean removeJudge(UUID uuid) {
        List<String> judges = getDataConfig().getStringList("staff-registry.judges");
        if (!judges.remove(uuid.toString())) return false;
        getDataConfig().set("staff-registry.judges", judges);
        saveDataConfig();
        return true;
    }

    // =========================================================================
    // Singer queue
    // =========================================================================

    public List<UUID> getSingerQueue() { return singerQueue; }

    /** Adds to queue if not already present. Returns 1-based position. */
    public int addToQueue(UUID uuid) {
        if (!singerQueue.contains(uuid)) singerQueue.add(uuid);
        return singerQueue.indexOf(uuid) + 1;
    }

    public boolean removeFromQueue(UUID uuid) { return singerQueue.remove(uuid); }

    public Optional<UUID> pollQueue() {
        if (singerQueue.isEmpty()) return Optional.empty();
        return Optional.of(singerQueue.remove(0));
    }

    public Optional<UUID> peekQueue() {
        if (singerQueue.isEmpty()) return Optional.empty();
        return Optional.of(singerQueue.get(0));
    }

    // =========================================================================
    // Vote deduplication
    // =========================================================================

    public boolean hasVoted(UUID voter, UUID singer) {
        Set<UUID> s = singerVoters.get(singer);
        return s != null && s.contains(voter);
    }

    public void recordVote(UUID voter, UUID singer) {
        singerVoters.computeIfAbsent(singer, k -> ConcurrentHashMap.newKeySet()).add(voter);
    }

    public void clearVotersForSinger(UUID singer) { singerVoters.remove(singer); }
    public void clearAllVoters()                  { singerVoters.clear(); }

    // =========================================================================
    // Messaging
    // =========================================================================

    public void broadcastMessages(String key) {
        String base = "messages." + key;
        List<String> list = getConfig().getStringList(base);
        if (!list.isEmpty()) {
            list.forEach(line -> Bukkit.broadcastMessage(applyColor(line)));
            return;
        }
        String single = getConfig().getString(base);
        if (single != null && !single.isBlank()) Bukkit.broadcastMessage(applyColor(single));
    }

    public String colorize(String path) {
        return applyColor(getConfig().getString("messages." + path, ""));
    }

    private String applyColor(String message) {
        if (message == null) return "";
        String prefix = getConfig().getString("messages.prefix", "");
        return ChatColor.translateAlternateColorCodes('&', prefix + message);
    }

    // =========================================================================
    // Event log export
    // =========================================================================

    public void exportEventLog(String duration, List<String> judges, String winner, double score) {
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try {
                ZonedDateTime now = ZonedDateTime.now(ZoneId.of(getConfig().getString("timezone", "Australia/Sydney")));
                String fileName = now.format(DateTimeFormatter.ofPattern("dd-MM-yyyy_HH-mm-ss")).replace(" ", "_") + ".yml";
                File file = new File(new File(getDataFolder(), "events"), fileName);

                FileConfiguration log = new YamlConfiguration();
                log.set("meta.event-date-timestamp", now.toString());
                log.set("meta.calculated-duration",  duration);
                log.set("meta.assigned-panel-judges", judges);
                log.set("meta.declared-winner",       winner);
                log.set("meta.winning-score-total",   score);
                judgeScores.forEach((uuid, s)    -> log.set("scores.judge."    + uuid, s));
                audienceScores.forEach((uuid, s) -> log.set("scores.audience." + uuid, s));
                log.save(file);
            } catch (IOException e) {
                getLogger().severe("I/O error writing event log: " + e.getMessage());
            }
        });
    }

    // =========================================================================
    // Countdown timer persistence
    // =========================================================================

    public long   getCountdownTicks()   { return countdownTicks; }
    public String getCountdownDisplay() { return countdownDisplay; }

    public void updateCountdown(long ticks, String display) {
        countdownTicks   = Math.max(ticks, 0L);
        countdownDisplay = display != null ? display : "";
        FileConfiguration data = getDataConfig();
        data.set("timers.countdown-ticks",   countdownTicks);
        data.set("timers.countdown-display", countdownDisplay);
        saveDataConfig();
    }

    // =========================================================================
    // Accessors
    // =========================================================================

    public NamespacedKey getPlayerTargetKey() { return playerTargetKey; }
    public NamespacedKey getMenuActionKey()   { return menuActionKey; }
    public NamespacedKey getPageDataKey()     { return pageDataKey; }

    public static KaraokePlugin getInstance() { return instance; }

    public boolean isEventActive()           { return eventActive; }
    public void    setEventActive(boolean b) { this.eventActive = b; }

    public UUID getCurrentSinger()          { return currentSinger; }
    public void setCurrentSinger(UUID uuid) { this.currentSinger = uuid; }

    public boolean isSingerDropped()          { return singerDropped; }
    public void    setSingerDropped(boolean b){ this.singerDropped = b; }

    public Map<UUID, Double> getJudgeScores()    { return judgeScores; }
    public Map<UUID, Double> getAudienceScores() { return audienceScores; }
}
