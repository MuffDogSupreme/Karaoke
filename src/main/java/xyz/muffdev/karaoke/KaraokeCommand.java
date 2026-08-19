package xyz.muffev.karaoke;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.conversations.ConversationContext;
import org.bukkit.conversations.ConversationFactory;
import org.bukkit.conversations.Prompt;
import org.bukkit.conversations.StringPrompt;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;

@SuppressWarnings("deprecation")
public final class KaraokeCommand implements CommandExecutor, TabCompleter, Listener {

    private final KaraokePlugin      plugin;
    private final InventoryManager   inventoryManager;
    private final ConversationFactory countdownFactory;

    /** Set to true by onPlayerDeath when the current singer dies during a stage drop. */
    private boolean pendingSingerRespawn = false;

    public KaraokeCommand(KaraokePlugin plugin) {
        this.plugin           = plugin;
        this.inventoryManager = new InventoryManager(plugin);
        this.countdownFactory = new ConversationFactory(plugin)
                .withModality(false)
                .withLocalEcho(false)
                .withTimeout(60)
                .withEscapeSequence("cancel")
                .withFirstPrompt(new TimePrompt(plugin, this));
    }

    // =========================================================================
    // Command dispatch
    // =========================================================================

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can run Karaoke commands.");
            return true;
        }

        if (command.getName().equalsIgnoreCase("vote")) {
            if (!player.hasPermission("karaoke.vote")) {
                player.sendMessage(plugin.colorize("no-permission"));
                return true;
            }
            inventoryManager.openVoteGUI(player);
            return true;
        }

        if (args.length == 0) {
            if (player.hasPermission("karaoke.host") || player.hasPermission("karaoke.judge")) {
                inventoryManager.openAdminGUI(player);
            } else {
                player.sendMessage(plugin.colorize("no-permission"));
            }
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        try {
            switch (sub) {
                case "setup"      -> { requireAny(player, "karaoke.host"); inventoryManager.openSetupGUI(player); }
                case "reload"     -> { requireAny(player, "karaoke.host"); plugin.reloadPluginConfig();
                    player.sendMessage(cp("&aConfiguration reloaded.")); }
                case "start"      -> { requireAny(player, "karaoke.host"); startEvent(player); }
                case "stop"       -> { requireAny(player, "karaoke.host"); stopEvent(player); }
                case "winner"     -> { requireAny(player, "karaoke.host"); declareWinner(player); }
                case "time"       -> { requireAny(player, "karaoke.host"); handleTimeCommand(player, args); }
                case "drop"       -> { requireAny(player, "karaoke.host", "karaoke.execute"); triggerStageDrop(player); }
                case "execute"    -> { requireAny(player, "karaoke.host", "karaoke.execute"); triggerExecution(player); }
                case "queue"      -> { requireAny(player, "karaoke.host"); handleQueueCommand(player, args); }
                case "status"     -> { requireAny(player, "karaoke.host", "karaoke.judge"); handleStatusCommand(player); }
                case "leaderboard"-> { requireAny(player, "karaoke.host", "karaoke.judge"); inventoryManager.openLeaderboardGUI(player); }
                case "singer"     -> { requireAny(player, "karaoke.host"); handleSingerSubcommand(player, args); }
                case "add", "remove" -> { requireAny(player, "karaoke.host", "karaoke.judge");
                    handleAddOrRemove(player, args, sub.equals("add")); }
                default -> player.sendMessage(cp("&cUnknown sub-command."));
            }
        } catch (PermissionGate ignored) {
            player.sendMessage(plugin.colorize("no-permission"));
        }
        return true;
    }

    private void requireAny(Player player, String... permissions) {
        for (String p : permissions) if (player.hasPermission(p)) return;
        throw new PermissionGate();
    }

    // =========================================================================
    // Tab completion
    // =========================================================================

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1)
            return filterStart(args[0], "setup","reload","start","stop","winner","add","remove",
                    "time","drop","execute","queue","status","leaderboard","singer");
        if (args.length == 2) return switch (args[0].toLowerCase(Locale.ROOT)) {
            case "add","remove" -> filterStart(args[1], "singer","judge");
            case "queue"        -> filterStart(args[1], "add","remove","next","clear","list");
            case "singer"       -> filterStart(args[1], "clear");
            default             -> List.of();
        };
        if (args.length == 3) {
            boolean playerArg =
                    (List.of("add","remove").contains(args[0].toLowerCase()) && List.of("singer","judge").contains(args[1].toLowerCase()))
                    || (args[0].equalsIgnoreCase("queue") && List.of("add","remove").contains(args[1].toLowerCase()));
            if (playerArg)
                return filterStart(args[2], Bukkit.getOnlinePlayers().stream().map(Player::getName).toArray(String[]::new));
        }
        return List.of();
    }

    private List<String> filterStart(String prefix, String... options) {
        return Arrays.stream(options)
                .filter(o -> o.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT)))
                .collect(Collectors.toList());
    }

    // =========================================================================
    // Bukkit event listeners
    // =========================================================================

    @EventHandler(priority = EventPriority.NORMAL)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!InventoryManager.isKaraokeGui(event.getView().title())) return;

        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getView().getTopInventory())) return;

        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType() == Material.AIR) return;
        var meta = clicked.getItemMeta();
        if (meta == null) return;

        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        String action = pdc.get(plugin.getMenuActionKey(), PersistentDataType.STRING);
        if (action == null) return;

        handleGuiAction(player, action, pdc);
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!plugin.isEventActive()) return;

        List<String> judges = plugin.getJudgeRegistry();
        UUID id = player.getUniqueId();

        if (judges.contains(id.toString())) {
            int ordinal = judges.indexOf(id.toString()) + 1;
            plugin.applyJudgeRole(player.getName());
            plugin.applyJudgeSuffix(player.getName(), ordinal);
            Bukkit.getScheduler().runTaskLater(plugin, () -> teleportTo(player, "locations.judge-bench"), 2L);
            player.sendMessage(cp("&e[Karaoke] &fYou've been restored to the judge bench."));
        } else if (plugin.getCurrentSinger() != null && plugin.getCurrentSinger().equals(id)) {
            plugin.applySingerRole(player.getName());
            Bukkit.getScheduler().runTaskLater(plugin, () -> teleportTo(player, "locations.stage-teleport"), 2L);
        } else {
            Bukkit.getScheduler().runTaskLater(plugin, () -> teleportTo(player, "locations.listener-deck"), 2L);
            player.sendMessage(cp("&e[Karaoke] &fA karaoke event is live — you've been placed with the audience."));
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID singerId = plugin.getCurrentSinger();
        if (singerId != null && singerId.equals(player.getUniqueId())) {
            plugin.setCurrentSinger(null);
            plugin.setSingerDropped(false);
            pendingSingerRespawn = false;
            plugin.cancelStageRestoreTask();
            plugin.cancelRoundTimer();
            Bukkit.getScheduler().runTask(plugin, () -> {
                restoreStageBlocks(null);
                plugin.resetJudgeDisplayBlocks();
            });
            String msg = plugin.getConfig().getString("messages.singer-disconnected", "%player% disconnected.")
                    .replace("%player%", player.getName());
            Bukkit.broadcastMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                    plugin.getConfig().getString("messages.prefix", "") + msg));
        }
    }

    /**
     * When the active singer dies during a stage drop, mark them for respawn handling
     * and cancel the timed restore — we'll restore after they respawn instead.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (!plugin.isSingerDropped()) return;
        UUID singerId = plugin.getCurrentSinger();
        if (singerId == null || !singerId.equals(event.getPlayer().getUniqueId())) return;

        pendingSingerRespawn = true;
        plugin.cancelStageRestoreTask(); // will restore after respawn instead
    }

    /**
     * Override respawn location to stage and restore blocks once the singer respawns.
     * A backup teleport runs 10 ticks later in case another plugin overrides setRespawnLocation.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        if (!pendingSingerRespawn) return;
        UUID singerId = plugin.getCurrentSinger();
        if (singerId == null || !singerId.equals(event.getPlayer().getUniqueId())) return;

        pendingSingerRespawn = false;
        plugin.setSingerDropped(false);

        Optional<Location> stageLoc = plugin.resolveLocation("locations.stage-teleport");
        stageLoc.ifPresent(event::setRespawnLocation);

        Player respawning = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            restoreStageBlocks(null);
            stageLoc.ifPresent(respawning::teleport); // backup in case another plugin overrode respawn loc
            respawning.sendMessage(cp("&aYou've been returned to the stage!"));
        }, 10L);
    }

    // =========================================================================
    // GUI action router
    // =========================================================================

    private void handleGuiAction(Player player, String action, PersistentDataContainer pdc) {
        switch (action) {

            // ── Navigation ────────────────────────────────────────────────────
            case "open-admin"          -> inventoryManager.openAdminGUI(player);
            case "open-performer-menu" -> inventoryManager.openPerformerGUI(player, 0);
            case "open-judge-menu"     -> inventoryManager.openJudgeGUI(player, 0);
            case "open-leaderboard"    -> inventoryManager.openLeaderboardGUI(player);
            case "open-queue"          -> inventoryManager.openQueueGUI(player);
            case "open-setup"          -> inventoryManager.openSetupGUI(player);
            case "close-inventory"     -> player.closeInventory();

            // ── Admin controls ────────────────────────────────────────────────
            case "start-event"    -> { player.closeInventory(); startEvent(player); }
            case "stop-event"     -> { player.closeInventory(); stopEvent(player); }
            case "set-countdown"  -> { player.closeInventory(); player.beginConversation(countdownFactory.buildConversation(player)); }
            case "declare-winner" -> { player.closeInventory(); declareWinner(player); }
            case "trigger-drop"   -> { player.closeInventory(); triggerStageDrop(player); }
            case "trigger-execution" -> { player.closeInventory(); triggerExecution(player); }
            case "stop-round-timer"  -> { plugin.cancelRoundTimer(); player.sendMessage(cp("&eRound timer cancelled.")); inventoryManager.openAdminGUI(player); }

            // ── Setup captures ────────────────────────────────────────────────
            case "store-stage"    -> { plugin.storeLocation("locations.stage-teleport", player.getLocation());
                player.sendMessage(cp("&a[Setup] Stage teleport captured.")); inventoryManager.openSetupGUI(player); }
            case "store-judge"    -> { plugin.storeLocation("locations.judge-bench", player.getLocation());
                player.sendMessage(cp("&b[Setup] Judge bench captured.")); inventoryManager.openSetupGUI(player); }
            case "store-listener" -> { plugin.storeLocation("locations.listener-deck", player.getLocation());
                player.sendMessage(cp("&d[Setup] Listener deck captured.")); inventoryManager.openSetupGUI(player); }
            case "store-spawn"    -> { plugin.storeLocation("locations.spawn", player.getLocation());
                player.sendMessage(cp("&a[Setup] Spawn point captured.")); inventoryManager.openSetupGUI(player); }
            case "store-judge-block-1" -> { plugin.storeJudgeDisplayBlock(1, player.getTargetBlock(null, 5).getLocation());
                player.sendMessage(cp("&e[Setup] Judge block 1 captured.")); inventoryManager.openSetupGUI(player); }
            case "store-judge-block-2" -> { plugin.storeJudgeDisplayBlock(2, player.getTargetBlock(null, 5).getLocation());
                player.sendMessage(cp("&e[Setup] Judge block 2 captured.")); inventoryManager.openSetupGUI(player); }
            case "store-judge-block-3" -> { plugin.storeJudgeDisplayBlock(3, player.getTargetBlock(null, 5).getLocation());
                player.sendMessage(cp("&e[Setup] Judge block 3 captured.")); inventoryManager.openSetupGUI(player); }
            case "store-judge-block-4" -> { plugin.storeJudgeDisplayBlock(4, player.getTargetBlock(null, 5).getLocation());
                player.sendMessage(cp("&e[Setup] Judge block 4 captured.")); inventoryManager.openSetupGUI(player); }
            case "store-trapdoor-pos1" -> { plugin.storeLocation("locations.trapdoor-region.pos1", player.getLocation());
                player.sendMessage(cp("&c[Setup] Trapdoor Pos 1 captured.")); inventoryManager.openSetupGUI(player); }
            case "store-trapdoor-pos2" -> { plugin.storeLocation("locations.trapdoor-region.pos2", player.getLocation());
                player.sendMessage(cp("&c[Setup] Trapdoor Pos 2 captured.")); inventoryManager.openSetupGUI(player); }
            case "store-execution-chamber" -> { plugin.storeLocation("locations.execution-chamber", player.getLocation());
                player.sendMessage(cp("&4[Setup] Execution chamber captured.")); inventoryManager.openSetupGUI(player); }
            case "store-execution-trigger" -> { plugin.storeLocation("locations.execution-trigger", player.getLocation());
                player.sendMessage(cp("&4[Setup] Execution trigger captured.")); inventoryManager.openSetupGUI(player); }

            // ── Performer selection ───────────────────────────────────────────
            case "assign-performer" -> {
                String uuidStr = pdc.get(plugin.getPlayerTargetKey(), PersistentDataType.STRING);
                if (uuidStr == null) break;
                try {
                    Player target = Bukkit.getPlayer(UUID.fromString(uuidStr));
                    if (target != null) { player.closeInventory(); assignPerformer(player, target); }
                    else player.sendMessage(cp("&cThat player is no longer online."));
                } catch (IllegalArgumentException ignored) {}
            }

            // ── Judge toggle ──────────────────────────────────────────────────
            case "toggle-judge" -> {
                String uuidStr = pdc.get(plugin.getPlayerTargetKey(), PersistentDataType.STRING);
                if (uuidStr == null) break;
                try {
                    UUID targetId = UUID.fromString(uuidStr);
                    Player target = Bukkit.getPlayer(targetId);
                    if (target == null || !target.isOnline()) {
                        player.sendMessage(cp("&cThat player is no longer online.")); break;
                    }
                    if (plugin.isJudge(targetId)) {
                        removeJudgeFromRegistry(target);
                        player.sendMessage(cp("&a" + target.getName() + " removed from judges."));
                    } else {
                        addJudgeToRegistry(target);
                        player.sendMessage(cp("&a" + target.getName() + " added to judges."));
                    }
                    inventoryManager.openJudgeGUI(player, 0);
                } catch (IllegalArgumentException ignored) {}
            }

            // ── Votes ─────────────────────────────────────────────────────────
            case "vote-yes" -> { player.closeInventory(); processVote(player, true); }
            case "vote-no"  -> { player.closeInventory(); processVote(player, false); }

            // ── Pagination ────────────────────────────────────────────────────
            case "performer-page-next", "performer-page-prev" -> {
                Integer page = pdc.get(plugin.getPageDataKey(), PersistentDataType.INTEGER);
                if (page != null) inventoryManager.openPerformerGUI(player, page);
            }
            case "judge-page-next", "judge-page-prev" -> {
                Integer page = pdc.get(plugin.getPageDataKey(), PersistentDataType.INTEGER);
                if (page != null) inventoryManager.openJudgeGUI(player, page);
            }

            // ── Queue GUI actions ─────────────────────────────────────────────
            case "queue-advance" -> { player.closeInventory(); advanceToNextInQueue(player); }
            case "queue-clear"   -> { plugin.getSingerQueue().clear();
                player.sendMessage(cp("&aQueue cleared.")); inventoryManager.openQueueGUI(player); }
            case "queue-remove"  -> {
                String uuidStr = pdc.get(plugin.getPlayerTargetKey(), PersistentDataType.STRING);
                if (uuidStr == null) break;
                try {
                    UUID targetId = UUID.fromString(uuidStr);
                    boolean removed = plugin.removeFromQueue(targetId);
                    String name = Bukkit.getOfflinePlayer(targetId).getName();
                    player.sendMessage(removed
                            ? cp("&a" + (name != null ? name : "Player") + " removed from queue.")
                            : cp("&cPlayer not found in queue."));
                    inventoryManager.openQueueGUI(player);
                } catch (IllegalArgumentException ignored) {}
            }

            default -> { /* no-op */ }
        }
    }

    // =========================================================================
    // Event flow
    // =========================================================================

    private void startEvent(Player host) {
        if (plugin.isEventActive()) { host.sendMessage(cp("&cThe event is already active!")); return; }
        plugin.cancelCountdownTask();
        doStartEvent();
        host.sendMessage(cp("&aEvent started!"));
    }

    /** Shared start logic — called by manual start AND countdown auto-start. */
    void doStartEvent() {
        plugin.setEventActive(true);
        plugin.getJudgeScores().clear();
        plugin.getAudienceScores().clear();
        plugin.clearAllVoters();
        plugin.clearSessionData();

        // Listener role applied to 'default' group — affects all online players
        plugin.applyListenerRoleGlobal();

        List<String> judges = plugin.getJudgeRegistry();
        for (int i = 0; i < judges.size(); i++) {
            try {
                UUID id = UUID.fromString(judges.get(i));
                Player online = Bukkit.getPlayer(id);
                if (online != null && online.isOnline()) {
                    plugin.applyJudgeRole(online.getName());
                    plugin.applyJudgeSuffix(online.getName(), i + 1);
                    teleportTo(online, "locations.judge-bench");
                }
            } catch (IllegalArgumentException ignored) {}
        }

        // Teleport all non-judge, non-singer players to the listener deck
        UUID activeSinger = plugin.getCurrentSinger();
        for (Player online : Bukkit.getOnlinePlayers()) {
            String idStr = online.getUniqueId().toString();
            if (judges.contains(idStr)) continue;
            if (activeSinger != null && activeSinger.equals(online.getUniqueId())) continue;
            teleportTo(online, "locations.listener-deck");
        }

        plugin.broadcastMessages("event-started");
        broadcastTitle(
                Component.text("Karaoke Night", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("The event has begun!", NamedTextColor.GREEN));
        broadcastSound(Sound.BLOCK_BEACON_ACTIVATE, 1.0f, 1.0f);
        runEventCommands("on-start");
    }

    private void stopEvent(Player host) {
        if (!plugin.isEventActive()) { host.sendMessage(cp("&cNo active event to stop!")); return; }
        plugin.setEventActive(false);
        plugin.cancelCountdownTask();
        plugin.cancelRoundTimer();
        plugin.setSingerDropped(false);
        pendingSingerRespawn = false;

        // Clear individual roles
        clearCurrentSingerRole();
        clearAllJudgeRoles();
        plugin.clearListenerRoleGlobal(); // removes listener from default group

        plugin.setCurrentSinger(null);
        plugin.clearAllVoters();
        plugin.resetJudgeDisplayBlocks();

        String winner = resolveTopSingerName();
        double topScore = resolveTopScore();
        plugin.exportEventLog("Event stopped manually", plugin.getJudgeRegistry(), winner, topScore);
        plugin.clearSessionData();

        plugin.broadcastMessages("event-stopped");
        broadcastTitle(
                Component.text("Karaoke Night Over", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("Thanks for joining us!", NamedTextColor.YELLOW));

        // Send everyone to spawn, then run any configured on-stop commands
        for (Player online : Bukkit.getOnlinePlayers()) {
            teleportToSpawn(online);
        }
        runEventCommands("on-stop");
    }

    private void declareWinner(Player host) {
        // Build sorted score list
        Set<UUID> all = new HashSet<>(plugin.getJudgeScores().keySet());
        all.addAll(plugin.getAudienceScores().keySet());
        if (all.isEmpty()) { host.sendMessage(cp("&cNo scores recorded yet.")); return; }

        List<Map.Entry<UUID, Double>> sorted = all.stream()
                .map(uuid -> Map.entry(uuid,
                        plugin.getJudgeScores().getOrDefault(uuid, 0.0)
                        + plugin.getAudienceScores().getOrDefault(uuid, 0.0)))
                .sorted(Map.Entry.<UUID, Double>comparingByValue().reversed())
                .collect(Collectors.toList());

        // Broadcast top-3 results
        Bukkit.broadcastMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                "&8&m━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"));
        Bukkit.broadcastMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                "        &6&l♪ Karaoke Night — Results ♪"));
        Bukkit.broadcastMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                "&8&m━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"));

        String[] medals = {"&6&l  1st  &r", "&7&l  2nd  &r", "&c&l  3rd  &r"};
        String[] icons  = {"&6[1st]", "&7[2nd]", "&c[3rd]"};
        for (int i = 0; i < Math.min(3, sorted.size()); i++) {
            UUID   uuid  = sorted.get(i).getKey();
            double score = sorted.get(i).getValue();
            String name  = resolvePlayerName(uuid);
            double j = plugin.getJudgeScores().getOrDefault(uuid, 0.0);
            double a = plugin.getAudienceScores().getOrDefault(uuid, 0.0);
            Bukkit.broadcastMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                    "  " + medals[i] + " &f" + name + " &8— &e" + String.format("%.1f", score) +
                    " pts &8(&aJ:" + String.format("%.1f", j) + " &bA:" + String.format("%.1f", a) + "&8)"));
        }
        Bukkit.broadcastMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                "&8&m━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"));

        // Winner title + sound
        String topName  = resolvePlayerName(sorted.get(0).getKey());
        double topScore = sorted.get(0).getValue();
        broadcastTitle(
                Component.text("Karaoke Winner!", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text(topName + " — " + String.format("%.1f", topScore) + " pts", NamedTextColor.YELLOW));
        broadcastSound(Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 0.9f);
        plugin.exportEventLog("Winner declared", plugin.getJudgeRegistry(), topName, topScore);
    }

    // =========================================================================
    // Add / Remove
    // =========================================================================

    private void handleAddOrRemove(Player executor, String[] args, boolean adding) {
        if (args.length < 3) {
            executor.sendMessage(cp("&cUsage: /karaoke " + (adding ? "add" : "remove") + " <singer|judge> <player>"));
            return;
        }
        Player target = Bukkit.getPlayer(args[2]);
        if (target == null || !target.isOnline()) { executor.sendMessage(cp("&cThat player is not online!")); return; }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "singer" -> handleSingerAssignment(executor, target, adding);
            case "judge"  -> handleJudgeAssignment(executor, target, adding);
            default       -> executor.sendMessage(cp("&cUse &esinger&c or &ejudge&c."));
        }
    }

    private void handleSingerAssignment(Player executor, Player target, boolean adding) {
        if (adding) { assignPerformer(executor, target); return; }
        if (plugin.getCurrentSinger() != null && plugin.getCurrentSinger().equals(target.getUniqueId())) {
            clearCurrentSingerAndRestage(target);
            executor.sendMessage(cp("&a" + target.getName() + "'s performance has ended."));
            target.sendMessage(cp("&eYour round is complete — returning you to the audience."));
        } else {
            executor.sendMessage(cp("&cThat player is not the active singer!"));
        }
    }

    private void handleJudgeAssignment(Player executor, Player target, boolean adding) {
        if (adding) {
            if (!addJudgeToRegistry(target)) executor.sendMessage(cp("&c" + target.getName() + " is already a judge!"));
            else executor.sendMessage(cp("&a" + target.getName() + " added to the judging panel."));
        } else {
            if (!removeJudgeFromRegistry(target)) executor.sendMessage(cp("&c" + target.getName() + " is not a judge!"));
            else executor.sendMessage(cp("&a" + target.getName() + " removed from the judging panel."));
        }
    }

    private void handleSingerSubcommand(Player executor, String[] args) {
        if (args.length < 2 || !args[1].equalsIgnoreCase("clear")) {
            executor.sendMessage(cp("&cUsage: /karaoke singer clear")); return;
        }
        UUID singerId = plugin.getCurrentSinger();
        if (singerId == null) { executor.sendMessage(cp("&cNo active singer.")); return; }
        Player singer = Bukkit.getPlayer(singerId);
        if (singer != null) clearCurrentSingerAndRestage(singer);
        else {
            plugin.setCurrentSinger(null);
            plugin.cancelRoundTimer();
            plugin.resetJudgeDisplayBlocks();
        }
        executor.sendMessage(cp("&aSinger cleared from stage."));
    }

    // =========================================================================
    // Judge registry helpers
    // =========================================================================

    private boolean addJudgeToRegistry(Player target) {
        if (!plugin.addJudge(target.getUniqueId())) return false;
        if (plugin.isEventActive()) {
            int ordinal = plugin.getJudgeRegistry().indexOf(target.getUniqueId().toString()) + 1;
            plugin.applyJudgeRole(target.getName());
            plugin.applyJudgeSuffix(target.getName(), ordinal);
            teleportTo(target, "locations.judge-bench");
        }
        target.sendMessage(plugin.colorize("judge-assigned"));
        return true;
    }

    private boolean removeJudgeFromRegistry(Player target) {
        if (!plugin.removeJudge(target.getUniqueId())) return false;
        plugin.clearJudgeSuffix(target.getName());
        plugin.removeJudgeRole(target.getName());
        if (plugin.isEventActive()) teleportTo(target, "locations.listener-deck");
        return true;
    }

    private void clearAllJudgeRoles() {
        for (String uuidStr : plugin.getJudgeRegistry()) {
            try {
                UUID id = UUID.fromString(uuidStr);
                Player online = Bukkit.getPlayer(id);
                String name = online != null ? online.getName() : Bukkit.getOfflinePlayer(id).getName();
                if (name != null) {
                    plugin.clearJudgeSuffix(name);
                    plugin.removeJudgeRole(name);
                }
            } catch (IllegalArgumentException ignored) {}
        }
    }

    // =========================================================================
    // Queue
    // =========================================================================

    private void handleQueueCommand(Player executor, String[] args) {
        if (args.length < 2) { inventoryManager.openQueueGUI(executor); return; }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "add" -> {
                if (args.length < 3) { executor.sendMessage(cp("&cUsage: /karaoke queue add <player>")); return; }
                Player target = Bukkit.getPlayer(args[2]);
                if (target == null) { executor.sendMessage(cp("&cPlayer not online!")); return; }
                int pos = plugin.addToQueue(target.getUniqueId());
                String msg = plugin.getConfig().getString("messages.queue-added", "")
                        .replace("%player%", target.getName()).replace("%pos%", String.valueOf(pos));
                executor.sendMessage(cp(msg.isBlank() ? "&a" + target.getName() + " added to queue at #" + pos : msg));
                target.sendMessage(cp("&e[Queue] &fYou've been added to the singer queue at position &e#" + pos + "&f."));
            }
            case "remove" -> {
                if (args.length < 3) { executor.sendMessage(cp("&cUsage: /karaoke queue remove <player>")); return; }
                Player target = Bukkit.getPlayer(args[2]);
                if (target == null) { executor.sendMessage(cp("&cPlayer not online!")); return; }
                boolean removed = plugin.removeFromQueue(target.getUniqueId());
                executor.sendMessage(removed
                        ? cp("&a" + target.getName() + " removed from queue.")
                        : cp("&c" + target.getName() + " is not in the queue."));
                if (removed) target.sendMessage(cp("&e[Queue] &fYou have been removed from the singer queue."));
            }
            case "next"  -> advanceToNextInQueue(executor);
            case "clear" -> { plugin.getSingerQueue().clear(); executor.sendMessage(cp("&aSinger queue cleared.")); }
            case "list"  -> {
                List<UUID> queue = plugin.getSingerQueue();
                if (queue.isEmpty()) { executor.sendMessage(cp("&cThe singer queue is empty.")); return; }
                executor.sendMessage(cp("&6&lSinger Queue:"));
                for (int i = 0; i < queue.size(); i++) {
                    String name = Bukkit.getOfflinePlayer(queue.get(i)).getName();
                    executor.sendMessage(cp("  &e#" + (i + 1) + " &f" + (name != null ? name : "Unknown")));
                }
            }
            default -> executor.sendMessage(cp("&cUsage: /karaoke queue [add|remove|next|clear|list]"));
        }
    }

    /** Pops the next online player from the queue and assigns them as performer. Skips offline. */
    private void advanceToNextInQueue(Player executor) {
        List<UUID> queue = plugin.getSingerQueue();
        while (!queue.isEmpty()) {
            Optional<UUID> nextOpt = plugin.pollQueue();
            if (nextOpt.isEmpty()) break;
            Player target = Bukkit.getPlayer(nextOpt.get());
            if (target == null || !target.isOnline()) {
                String name = Bukkit.getOfflinePlayer(nextOpt.get()).getName();
                executor.sendMessage(cp("&e(Skipped: " + (name != null ? name : "Unknown") + " is offline)"));
                continue;
            }
            assignPerformer(executor, target);
            String msg = plugin.getConfig().getString("messages.queue-next", "Next up: %player% is taking the stage!")
                    .replace("%player%", target.getName());
            Bukkit.broadcastMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                    plugin.getConfig().getString("messages.prefix", "") + msg));
            broadcastSound(Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.2f);
            return;
        }
        executor.sendMessage(cp("&cNo available players in the queue."));
    }

    // =========================================================================
    // Status
    // =========================================================================

    private void handleStatusCommand(Player player) {
        player.sendMessage(cp("&8&m━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"));
        player.sendMessage(cp("       &6&lKaraoke Status"));
        player.sendMessage(cp("&8&m━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"));
        player.sendMessage(cp("  &7Event:     " + (plugin.isEventActive() ? "&aACTIVE" : "&cINACTIVE")));
        UUID singerId = plugin.getCurrentSinger();
        player.sendMessage(cp("  &7Singer:    &f" + (singerId != null ? resolvePlayerName(singerId) : "None")));
        List<String> judgeUuids = plugin.getJudgeRegistry();
        String judgesStr = judgeUuids.isEmpty() ? "None"
                : judgeUuids.stream().map(s -> { try { return resolvePlayerName(UUID.fromString(s)); } catch (Exception e) { return "?"; } })
                .collect(Collectors.joining(", "));
        player.sendMessage(cp("  &7Judges (&e" + judgeUuids.size() + "&7): &f" + judgesStr));
        player.sendMessage(cp("  &7Queue:     &f" + plugin.getSingerQueue().size() + " waiting"));
        long cd = plugin.getRemainingCountdownTicks();
        player.sendMessage(cp("  &7Countdown: &f" + (cd > 0 ? formatTicks(cd) : "Not running")));
        long rt = plugin.getRemainingRoundTicks();
        player.sendMessage(cp("  &7Round:     &f" + (rt > 0 ? formatTicks(rt) + " left" : "Not running")));
        if (!plugin.getJudgeScores().isEmpty() || !plugin.getAudienceScores().isEmpty()) {
            player.sendMessage(cp("  &7Top Score: &6" + resolveTopSingerName() + " &8(" + String.format("%.1f", resolveTopScore()) + " pts)"));
        }
        player.sendMessage(cp("&8&m━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"));
    }

    // =========================================================================
    // Performer assignment
    // =========================================================================

    private void assignPerformer(Player source, Player target) {
        // Demote current singer to listener
        clearCurrentSingerRole();

        plugin.resetJudgeDisplayBlocks();
        plugin.clearVotersForSinger(target.getUniqueId());
        plugin.cancelRoundTimer();

        plugin.setCurrentSinger(target.getUniqueId());
        plugin.removeFromQueue(target.getUniqueId());

        if (plugin.isEventActive()) {
            plugin.applySingerRole(target.getName());
            teleportTo(target, "locations.stage-teleport");
            target.playSound(target.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);
            broadcastSound(Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.2f);
        }

        target.sendMessage(plugin.colorize("singer-live"));
        if (source != null && !source.equals(target))
            source.sendMessage(cp("&a" + target.getName() + " is now the active singer."));

        plugin.saveScoresToData();

        // Start per-round timer if configured
        int roundSecs = plugin.getConfig().getInt("round-duration-seconds", 0);
        if (roundSecs > 0) startRoundTimer(roundSecs * 20L, target);
    }

    private void clearCurrentSingerRole() {
        UUID current = plugin.getCurrentSinger();
        if (current == null) return;
        Player prev = Bukkit.getPlayer(current);
        if (prev != null && prev.isOnline()) {
            plugin.removeSingerRole(prev.getName());
            if (plugin.isEventActive()) teleportTo(prev, "locations.listener-deck");
        } else {
            String name = Bukkit.getOfflinePlayer(current).getName();
            if (name != null) plugin.removeSingerRole(name);
        }
    }

    private void clearCurrentSingerAndRestage(Player singer) {
        plugin.removeSingerRole(singer.getName());
        plugin.setCurrentSinger(null);
        plugin.cancelRoundTimer();
        plugin.resetJudgeDisplayBlocks();
        if (plugin.isEventActive()) teleportTo(singer, "locations.listener-deck");
    }

    // =========================================================================
    // Round timer
    // =========================================================================

    private void startRoundTimer(long ticks, Player singer) {
        plugin.setRemainingRoundTicks(ticks);
        boolean autoAdvance = plugin.getConfig().getBoolean("round-auto-advance-queue", false);

        plugin.setRoundTimerTask(new BukkitRunnable() {
            long remaining = ticks;

            @Override
            public void run() {
                remaining -= 20;
                plugin.setRemainingRoundTicks(remaining);

                if (remaining <= 0) {
                    cancel();
                    plugin.setRoundTimerTask(null);
                    broadcastTitle(
                            Component.text("Time's Up!", NamedTextColor.RED, TextDecoration.BOLD),
                            Component.text(singer.getName() + "'s round has ended.", NamedTextColor.YELLOW));
                    broadcastSound(Sound.BLOCK_NOTE_BLOCK_BASS, 1.0f, 0.5f);
                    if (autoAdvance && !plugin.getSingerQueue().isEmpty()) {
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            clearCurrentSingerAndRestage(singer);
                            advanceToNextInQueue(singer);
                        });
                    } else {
                        clearCurrentSingerAndRestage(singer);
                    }
                    return;
                }

                long secs = remaining / 20;
                if (secs == 60 || secs == 30 || secs == 10 || secs == 5 || secs == 3 || secs == 2 || secs == 1) {
                    singer.showTitle(Title.title(
                            Component.text(secs <= 5 ? secs + "s" : formatTicks(remaining),
                                    secs <= 5 ? NamedTextColor.RED : NamedTextColor.YELLOW, TextDecoration.BOLD),
                            Component.text("remaining in your round", NamedTextColor.GRAY),
                            Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(2), Duration.ofMillis(500))));
                    singer.playSound(singer.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1.0f, secs <= 5 ? 1.5f : 1.0f);
                }
            }
        }.runTaskTimer(plugin, 20L, 20L));
    }

    // =========================================================================
    // Punishment triggers
    // =========================================================================

    private void triggerStageDrop(Player host) {
        UUID singerId = plugin.getCurrentSinger();
        if (singerId == null) { host.sendMessage(cp("&cNo active singer to drop!")); return; }

        Optional<Location> pos1Opt = plugin.resolveLocation("locations.trapdoor-region.pos1");
        Optional<Location> pos2Opt = plugin.resolveLocation("locations.trapdoor-region.pos2");
        if (pos1Opt.isEmpty() || pos2Opt.isEmpty()) {
            host.sendMessage(cp("&cTrapdoor region not configured. Use /karaoke setup.")); return;
        }

        Location pos1 = pos1Opt.get(), pos2 = pos2Opt.get();
        World world = pos1.getWorld();
        if (world == null) { host.sendMessage(cp("&cTrapdoor world not found.")); return; }

        int minX = Math.min(pos1.getBlockX(), pos2.getBlockX()), maxX = Math.max(pos1.getBlockX(), pos2.getBlockX());
        int minY = Math.min(pos1.getBlockY(), pos2.getBlockY()), maxY = Math.max(pos1.getBlockY(), pos2.getBlockY());
        int minZ = Math.min(pos1.getBlockZ(), pos2.getBlockZ()), maxZ = Math.max(pos1.getBlockZ(), pos2.getBlockZ());

        plugin.cancelStageRestoreTask();
        plugin.clearSavedStageBlocks();
        plugin.setSingerDropped(true);

        // Snapshot and clear
        for (int x = minX; x <= maxX; x++)
            for (int y = minY; y <= maxY; y++)
                for (int z = minZ; z <= maxZ; z++) {
                    Location loc = new Location(world, x, y, z);
                    plugin.saveStageBlock(loc, world.getBlockAt(x, y, z).getType());
                    world.getBlockAt(x, y, z).setType(Material.AIR);
                }

        host.sendMessage(cp("&cStage floor dropped!"));
        broadcastTitle(
                Component.text("STAGE DROP", NamedTextColor.RED, TextDecoration.BOLD),
                Component.text("The floor has fallen away!", NamedTextColor.YELLOW));
        broadcastSound(Sound.ENTITY_TNT_PRIMED, 1.0f, 0.8f);

        // Timed fallback restore (for alive survivors)
        int restoreDelaySecs = plugin.getConfig().getInt("stage-drop-restore-delay-seconds", 10);
        plugin.setStageRestoreTask(Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (plugin.isSingerDropped()) {
                // Singer is still alive — TP them back and restore
                Player singer = Bukkit.getPlayer(singerId);
                if (singer != null && singer.isOnline() && !singer.isDead()) {
                    restoreStageBlocks(null);
                    plugin.resolveLocation("locations.stage-teleport").ifPresent(singer::teleport);
                    singer.sendMessage(cp("&aYou've been returned to the stage!"));
                } else {
                    restoreStageBlocks(null);
                }
                plugin.setSingerDropped(false);
            }
            plugin.setStageRestoreTask(null);
        }, restoreDelaySecs * 20L));
    }

    private void triggerExecution(Player host) {
        UUID singerId = plugin.getCurrentSinger();
        if (singerId == null) { host.sendMessage(cp("&cNo active singer to execute!")); return; }
        Player victim = Bukkit.getPlayer(singerId);
        if (victim == null || !victim.isOnline()) { host.sendMessage(cp("&cActive singer is not online.")); return; }

        Optional<Location> chamberOpt = plugin.resolveLocation("locations.execution-chamber");
        if (chamberOpt.isEmpty()) {
            host.sendMessage(cp("&cExecution chamber not configured. Use /karaoke setup.")); return;
        }
        Optional<Location> triggerOpt = plugin.resolveLocation("locations.execution-trigger");

        host.sendMessage(cp("&4Execution initiated!"));
        victim.teleport(chamberOpt.get());
        broadcastTitle(
                Component.text("EXECUTION", NamedTextColor.DARK_RED, TextDecoration.BOLD),
                Component.text(victim.getName() + " faces their fate!", NamedTextColor.RED));
        broadcastSound(Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 1.0f, 0.7f);

        triggerOpt.ifPresent(loc -> { if (loc.getWorld() != null) loc.getBlock().setType(Material.REDSTONE_BLOCK); });

        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            triggerOpt.ifPresent(loc -> { if (loc.getWorld() != null) loc.getBlock().setType(Material.AIR); });
            plugin.resolveLocation("locations.stage-teleport").ifPresent(victim::teleport);
            host.sendMessage(cp("&aSinger returned to stage."));
        }, 100L);
    }

    // =========================================================================
    // Stage-block restoration
    // =========================================================================

    private void restoreStageBlocks(Player notifyHost) {
        if (plugin.hasSavedStageBlocks()) {
            plugin.getSavedStageBlocks().forEach((key, material) -> {
                String[] parts = key.split(":");
                World world = Bukkit.getWorld(parts[0]);
                if (world == null) return;
                world.getBlockAt(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]))
                        .setType(material);
            });
            plugin.clearSavedStageBlocks();
        } else {
            // Fallback: fill top layer with QUARTZ_SLAB
            Optional<Location> p1o = plugin.resolveLocation("locations.trapdoor-region.pos1");
            Optional<Location> p2o = plugin.resolveLocation("locations.trapdoor-region.pos2");
            if (p1o.isEmpty() || p2o.isEmpty()) return;
            Location p1 = p1o.get(), p2 = p2o.get();
            World world = p1.getWorld(); if (world == null) return;
            int minX = Math.min(p1.getBlockX(), p2.getBlockX()), maxX = Math.max(p1.getBlockX(), p2.getBlockX());
            int maxY = Math.max(p1.getBlockY(), p2.getBlockY());
            int minZ = Math.min(p1.getBlockZ(), p2.getBlockZ()), maxZ = Math.max(p1.getBlockZ(), p2.getBlockZ());
            for (int x = minX; x <= maxX; x++)
                for (int z = minZ; z <= maxZ; z++)
                    world.getBlockAt(x, maxY, z).setType(Material.QUARTZ_SLAB);
        }
        if (notifyHost != null) notifyHost.sendMessage(cp("&aStage floor restored."));
    }

    // =========================================================================
    // Vote processing
    // =========================================================================

    private void processVote(Player voter, boolean positive) {
        UUID singer = plugin.getCurrentSinger();
        if (singer == null) { voter.sendMessage(cp("&cNo active singer to vote for.")); return; }
        if (voter.getUniqueId().equals(singer)) { voter.sendMessage(plugin.colorize("vote-self-error")); return; }
        if (plugin.hasVoted(voter.getUniqueId(), singer)) { voter.sendMessage(plugin.colorize("voted-already")); return; }

        plugin.recordVote(voter.getUniqueId(), singer);
        boolean isJudge = plugin.isJudge(voter.getUniqueId());

        if (isJudge) {
            double mod = positive
                    ? plugin.getConfig().getDouble("scoring.judge-yes-modifier", 1.0)
                    : plugin.getConfig().getDouble("scoring.judge-no-modifier",  0.0);
            plugin.getJudgeScores().merge(singer, mod, Double::sum);

            int ordinal = plugin.getJudgeRegistry().indexOf(voter.getUniqueId().toString()) + 1;
            if (ordinal > 0) {
                final Material blockMat = positive ? Material.LIME_CONCRETE : Material.RED_CONCRETE;
                Bukkit.getScheduler().runTask(plugin, () -> plugin.setJudgeDisplayBlock(ordinal, blockMat));
            }

            Player singerPlayer = Bukkit.getPlayer(singer);
            if (singerPlayer != null && singerPlayer.isOnline()) {
                Firework fw = singerPlayer.getWorld().spawn(singerPlayer.getLocation(), Firework.class);
                FireworkMeta fwm = fw.getFireworkMeta();
                fwm.addEffect(FireworkEffect.builder()
                        .withColor(positive ? Color.LIME : Color.RED).withFade(Color.WHITE)
                        .with(FireworkEffect.Type.BALL_LARGE).trail(true).build());
                fwm.setPower(1);
                fw.setFireworkMeta(fwm);
            }

            voter.sendMessage(plugin.colorize(positive ? "vote-cast-judge-yes" : "vote-cast-judge-no")
                    .replace("%singer%", resolvePlayerName(singer)));
            voter.playSound(voter.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.2f);
        } else {
            double mod = positive
                    ? plugin.getConfig().getDouble("scoring.audience-yes-modifier",  0.1)
                    : plugin.getConfig().getDouble("scoring.audience-no-modifier",  -0.1);
            plugin.getAudienceScores().merge(singer, mod, Double::sum);
            voter.sendMessage(plugin.colorize("vote-cast-audience"));
        }
        plugin.saveScoresToData();
    }

    // =========================================================================
    // Countdown
    // =========================================================================

    private void handleTimeCommand(Player player, String[] args) {
        if (args.length < 2) { player.sendMessage(cp("&cUsage: /karaoke time <duration> (e.g. 5m 30s)")); return; }
        String raw = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        long ticks = TimeParser.parseToTicks(raw);
        if (ticks <= 0) { player.sendMessage(cp("&cInvalid duration. Try: 5m, 2m 30s, 90s")); return; }
        plugin.updateCountdown(ticks, raw);
        announceAndStartCountdown(raw, ticks);
        player.sendMessage(cp("&aCountdown set to &e" + raw + "&a and started."));
    }

    void announceAndStartCountdown(String raw, long ticks) {
        String msg = plugin.getConfig().getString("messages.time-announcement", "").replace("%time%", raw);
        String prefix = plugin.getConfig().getString("messages.prefix", "");
        Bukkit.broadcastMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', prefix + msg));
        broadcastTitle(
                Component.text("Karaoke Night", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("Starting in " + raw.toUpperCase(Locale.ROOT), NamedTextColor.GREEN));
        startCountdown(ticks);
    }

    private void startCountdown(long initialTicks) {
        plugin.cancelCountdownTask();
        plugin.setRemainingCountdownTicks(initialTicks);
        boolean autoStart = plugin.getConfig().getBoolean("countdown-auto-start", true);

        plugin.setCountdownTask(new BukkitRunnable() {
            long remaining = initialTicks;

            @Override
            public void run() {
                remaining -= 20;
                plugin.setRemainingCountdownTicks(remaining);

                if (remaining <= 0) {
                    cancel();
                    plugin.setCountdownTask(null);
                    if (autoStart && !plugin.isEventActive()) {
                        plugin.broadcastMessages("event-auto-start");
                        broadcastTitle(
                                Component.text("Karaoke Night", NamedTextColor.GOLD, TextDecoration.BOLD),
                                Component.text("Starting NOW!", NamedTextColor.GREEN));
                        broadcastSound(Sound.BLOCK_BEACON_ACTIVATE, 1.0f, 1.0f);
                        doStartEvent();
                    }
                    return;
                }

                long secs = remaining / 20;
                if (secs == 60 || secs == 30) {
                    broadcastTitle(
                            Component.text("Karaoke Night", NamedTextColor.GOLD, TextDecoration.BOLD),
                            Component.text(formatTicks(remaining) + " remaining", NamedTextColor.YELLOW));
                    broadcastSound(Sound.BLOCK_NOTE_BLOCK_HARP, 1.0f, 0.8f);
                } else if (secs == 10 || secs == 5) {
                    broadcastTitle(
                            Component.text("Karaoke Night", NamedTextColor.GOLD, TextDecoration.BOLD),
                            Component.text(formatTicks(remaining) + " remaining!", NamedTextColor.RED));
                    broadcastSound(Sound.BLOCK_NOTE_BLOCK_PLING, 1.0f, 1.0f);
                } else if (secs >= 1 && secs <= 3) {
                    broadcastTitle(
                            Component.text(String.valueOf(secs), NamedTextColor.RED, TextDecoration.BOLD),
                            Component.text("Get ready for Karaoke!", NamedTextColor.YELLOW));
                    broadcastSound(Sound.BLOCK_NOTE_BLOCK_BASS, 1.0f, (float) (0.5 + (3 - secs) * 0.25));
                }
            }
        }.runTaskTimer(plugin, 20L, 20L));
    }

    // =========================================================================
    // Utility
    // =========================================================================

    private void teleportTo(Player player, String path) {
        plugin.resolveLocation(path).ifPresent(player::teleport);
    }

    /**
     * Runs every command listed under event-commands.<configKey> for each online player.
     * Each player is granted a temporary * permission attachment so that warp/kit/etc.
     * commands work regardless of their normal permission level.
     */
    private void runEventCommands(String configKey) {
        List<String> commands = plugin.getConfig().getStringList("event-commands." + configKey);
        if (commands.isEmpty()) return;
        for (Player online : Bukkit.getOnlinePlayers()) {
            PermissionAttachment att = online.addAttachment(plugin, "*", true);
            try {
                for (String template : commands) {
                    String cmd = template.replace("{player}", online.getName());
                    online.performCommand(cmd);
                }
            } finally {
                online.removeAttachment(att);
            }
        }
    }

    private void teleportToSpawn(Player player) {
        Optional<Location> spawn = plugin.resolveLocation("locations.spawn");
        if (spawn.isPresent()) {
            player.teleport(spawn.get());
        } else {
            // Fall back to the main world's defined spawn point
            player.teleport(Bukkit.getWorlds().get(0).getSpawnLocation());
        }
    }

    private void broadcastTitle(Component title, Component subtitle) {
        Title.Times times = Title.Times.times(Duration.ofMillis(300), Duration.ofSeconds(3), Duration.ofMillis(800));
        Title t = Title.title(title, subtitle, times);
        Bukkit.getOnlinePlayers().forEach(p -> p.showTitle(t));
    }

    private void broadcastSound(Sound sound, float volume, float pitch) {
        Bukkit.getOnlinePlayers().forEach(p -> p.playSound(p.getLocation(), sound, volume, pitch));
    }

    private String resolvePlayerName(UUID uuid) {
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) return online.getName();
        String name = Bukkit.getOfflinePlayer(uuid).getName();
        return name != null ? name : uuid.toString().substring(0, 8) + "…";
    }

    private String resolveTopSingerName() {
        UUID top = null; double high = Double.NEGATIVE_INFINITY;
        Set<UUID> all = new HashSet<>(plugin.getJudgeScores().keySet());
        all.addAll(plugin.getAudienceScores().keySet());
        for (UUID u : all) {
            double s = plugin.getJudgeScores().getOrDefault(u, 0.0) + plugin.getAudienceScores().getOrDefault(u, 0.0);
            if (s > high) { high = s; top = u; }
        }
        return top != null ? resolvePlayerName(top) : "Unknown";
    }

    private double resolveTopScore() {
        Set<UUID> all = new HashSet<>(plugin.getJudgeScores().keySet());
        all.addAll(plugin.getAudienceScores().keySet());
        return all.stream()
                .mapToDouble(u -> plugin.getJudgeScores().getOrDefault(u, 0.0) + plugin.getAudienceScores().getOrDefault(u, 0.0))
                .max().orElse(0);
    }

    static String formatTicks(long ticks) {
        long secs = ticks / 20;
        return secs >= 60 ? (secs / 60) + "m " + (secs % 60) + "s" : secs + "s";
    }

    private Component cp(String msg) {
        return Component.text(org.bukkit.ChatColor.translateAlternateColorCodes('&', msg));
    }

    // =========================================================================
    // Inner classes
    // =========================================================================

    private static final class PermissionGate extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    static final class TimePrompt extends StringPrompt {
        private final KaraokePlugin  plugin;
        private final KaraokeCommand command;

        TimePrompt(KaraokePlugin plugin, KaraokeCommand command) {
            this.plugin  = plugin;
            this.command = command;
        }

        @Override
        public String getPromptText(ConversationContext ctx) {
            return "§e[Karaoke] §fEnter countdown duration (e.g. §65m 30s§f) or type §ccancel§f.";
        }

        @Override
        public Prompt acceptInput(ConversationContext ctx, String input) {
            if (!(ctx.getForWhom() instanceof Player player)) return END_OF_CONVERSATION;
            long ticks = TimeParser.parseToTicks(input);
            if (ticks <= 0) {
                player.sendMessage("§c[!] Invalid format. Try 5m, 2m 30s, 90s — or type 'cancel'.");
                return this;
            }
            plugin.updateCountdown(ticks, input);
            command.announceAndStartCountdown(input, ticks);
            player.sendMessage("§aCountdown set to §e" + input + "§a and started.");
            return END_OF_CONVERSATION;
        }
    }
}
