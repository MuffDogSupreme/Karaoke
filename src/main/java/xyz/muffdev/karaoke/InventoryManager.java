package xyz.muffev.karaoke;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Manages all inventory-based GUIs for the Karaoke plugin.
 *
 * Layout rules:
 *  - Filler is always GRAY_STAINED_GLASS_PANE (no BARRIER in filler slots)
 *  - Content items are placed first; fillAir() covers every remaining null slot
 *  - All titles stored in ALL_TITLES for click-event filtering
 */
public final class InventoryManager {

    // =========================================================================
    // Title constants
    // =========================================================================

    static final Component ADMIN_TITLE       = title("Karaoke Control Panel",  NamedTextColor.GOLD);
    static final Component SETUP_TITLE       = title("Karaoke Setup",          NamedTextColor.AQUA);
    static final Component PERFORMER_TITLE   = title("Select Performer",       NamedTextColor.DARK_PURPLE);
    static final Component JUDGE_TITLE       = title("Manage Judges",          NamedTextColor.YELLOW);
    static final Component QUEUE_TITLE       = title("Singer Queue",           NamedTextColor.GREEN);
    static final Component LEADERBOARD_TITLE = title("Leaderboard",            NamedTextColor.GOLD);
    static final Component VOTE_TITLE        = title("Cast Your Vote",         NamedTextColor.AQUA);

    private static final Set<Component> ALL_TITLES = Set.of(
            ADMIN_TITLE, SETUP_TITLE, PERFORMER_TITLE, JUDGE_TITLE,
            QUEUE_TITLE, LEADERBOARD_TITLE, VOTE_TITLE
    );

    private static Component title(String text, NamedTextColor color) {
        return Component.text(text, color, TextDecoration.BOLD);
    }

    public static boolean isKaraokeGui(Component title) {
        return ALL_TITLES.contains(title);
    }

    // =========================================================================

    private final KaraokePlugin plugin;

    public InventoryManager(KaraokePlugin plugin) {
        this.plugin = plugin;
    }

    // =========================================================================
    // Admin GUI  (54 slots)
    //
    //  Row 0: [G][G][G][G][STATUS][G][G][G][G]
    //  Row 1: [G][START][STOP][COUNTDOWN][G][WINNER][G][G][G]
    //  Row 2: [G][PERFORMER][JUDGES][QUEUE][LEADERBOARD][SETUP][G][G][G]
    //  Row 3: [G][DROP][EXECUTION][ROUND_TIMER][G][G][G][G][G]
    //  Row 4: [G x9]
    //  Row 5: [G][G][G][G][CLOSE][G][G][G][G]
    // =========================================================================

    public void openAdminGUI(Player player) {
        Inventory inv = Bukkit.createInventory(null, 54, ADMIN_TITLE);
        boolean active = plugin.isEventActive();

        // Slot 4 — event status banner
        UUID singerId = plugin.getCurrentSinger();
        String singerName = singerId != null ? resolvePlayerName(singerId) : "None";
        int queueSize = plugin.getSingerQueue().size();
        inv.setItem(4, buildItem(
                active ? Material.LIME_CONCRETE : Material.RED_CONCRETE,
                active ? "&a&lEVENT ACTIVE" : "&c&lEVENT INACTIVE",
                List.of(
                    "&7Singer: &f" + singerName,
                    "&7Judges: &f" + plugin.getJudgeRegistry().size(),
                    "&7Queue:  &f" + queueSize + " waiting"
                ), null));

        // Row 1 — event controls
        inv.setItem(10, buildItem(Material.GREEN_DYE,    "&a&lStart Event",    List.of("&7Begin the karaoke night"), "start-event"));
        inv.setItem(11, buildItem(Material.RED_DYE,      "&c&lStop Event",     List.of("&7End event, send all to spawn"), "stop-event"));
        inv.setItem(12, buildItem(Material.CLOCK,        "&e&lSet Countdown",  List.of("&7Set a countdown timer"), "set-countdown"));
        inv.setItem(14, buildItem(Material.GOLD_INGOT,   "&6&lDeclare Winner", List.of("&7Announce the top 3 scores"), "declare-winner"));

        // Row 2 — management
        inv.setItem(19, buildItem(Material.NAME_TAG,     "&d&lSelect Performer",  List.of("&7Assign the next singer"), "open-performer-menu"));
        inv.setItem(20, buildItem(Material.GOLDEN_HELMET,"&e&lManage Judges",     List.of("&7Add or remove judges"), "open-judge-menu"));
        inv.setItem(21, buildItem(Material.PAPER,        "&a&lSinger Queue",      List.of("&7" + queueSize + " players waiting"), "open-queue"));
        inv.setItem(22, buildItem(Material.BOOK,         "&6&lLeaderboard",       List.of("&7View current scores"), "open-leaderboard"));
        inv.setItem(23, buildItem(Material.COMPASS,      "&b&lSetup Locations",   List.of("&7Configure stage positions"), "open-setup"));

        // Row 3 — actions
        inv.setItem(28, buildItem(Material.TNT,          "&c&lStage Drop",        List.of("&7Drop the floor under the singer"), "trigger-drop"));
        inv.setItem(29, buildItem(Material.IRON_PICKAXE, "&4&lExecution",         List.of("&7Send singer to execution chamber"), "trigger-execution"));

        long roundTicks = plugin.getRemainingRoundTicks();
        boolean roundRunning = roundTicks > 0;
        if (roundRunning) {
            inv.setItem(30, buildItem(Material.CLOCK, "&6&lRound Timer",
                    List.of("&7Remaining: &e" + KaraokeCommand.formatTicks(roundTicks), "&cClick to cancel"),
                    "stop-round-timer"));
        } else {
            inv.setItem(30, buildItem(Material.GRAY_DYE, "&8Round Timer", List.of("&7No active timer"), null));
        }

        // Slot 49 — close
        inv.setItem(49, buildItem(Material.BARRIER, "&c&lClose", List.of(), "close-inventory"));

        fillAir(inv);
        player.openInventory(inv);
    }

    // =========================================================================
    // Setup GUI  (54 slots)
    //
    //  Row 0: cyan header
    //  Row 1: [G][STAGE][JUDGE_BENCH][LISTENER][SPAWN][G x4]
    //  Row 2: [G x9]
    //  Row 3: [G][J-BLK1][J-BLK2][J-BLK3][J-BLK4][G x4]
    //  Row 4: [G][TRAP-POS1][TRAP-POS2][G x6]
    //  Row 5: [G][EXEC-CHAMBER][EXEC-TRIGGER][G x5][BACK]
    // =========================================================================

    public void openSetupGUI(Player player) {
        Inventory inv = Bukkit.createInventory(null, 54, SETUP_TITLE);

        // Cyan header
        for (int i = 0; i < 9; i++)
            inv.setItem(i, buildItem(Material.CYAN_STAINED_GLASS_PANE, "&b&lKaraoke Setup", List.of(), null));

        // Row 1 — teleport locations
        inv.setItem(10, setupItem(Material.EMERALD,       "&a&lStage Teleport",    "locations.stage-teleport",         "store-stage",          "&7Stand here → click to capture"));
        inv.setItem(11, setupItem(Material.GOLD_BLOCK,    "&e&lJudge Bench",       "locations.judge-bench",            "store-judge",          "&7Judges TP here on event start"));
        inv.setItem(12, setupItem(Material.SEA_LANTERN,   "&d&lListener Deck",     "locations.listener-deck",          "store-listener",       "&7Audience TP here on event start"));
        inv.setItem(13, setupItem(Material.NETHER_STAR,   "&f&lSpawn Point",       "locations.spawn",                  "store-spawn",          "&7Everyone returns here when event ends"));

        // Row 3 — judge display blocks
        inv.setItem(28, judgeBlockItem(1));
        inv.setItem(29, judgeBlockItem(2));
        inv.setItem(30, judgeBlockItem(3));
        inv.setItem(31, judgeBlockItem(4));

        // Row 4 — trapdoor region
        inv.setItem(37, setupItem(Material.ORANGE_CONCRETE, "&c&lTrap Region Pos 1", "locations.trapdoor-region.pos1", "store-trapdoor-pos1", "&7NW corner of stage floor"));
        inv.setItem(38, setupItem(Material.ORANGE_CONCRETE, "&c&lTrap Region Pos 2", "locations.trapdoor-region.pos2", "store-trapdoor-pos2", "&7SE corner of stage floor"));

        // Row 5 — execution
        inv.setItem(46, setupItem(Material.REDSTONE_BLOCK, "&4&lExecution Chamber",  "locations.execution-chamber",   "store-execution-chamber", "&7Singer teleports here"));
        inv.setItem(47, setupItem(Material.LEVER,          "&4&lExecution Trigger",  "locations.execution-trigger",   "store-execution-trigger", "&7Block toggled for redstone"));

        inv.setItem(53, backButton());
        fillAir(inv);
        player.openInventory(inv);
    }

    private ItemStack setupItem(Material mat, String name, String locationPath, String action, String hint) {
        boolean captured = plugin.resolveLocation(locationPath).isPresent();
        return buildItem(mat,
                name + (captured ? " &a[SET]" : " &c[NOT SET]"),
                List.of(hint, captured ? "&aCapture is saved" : "&cNot configured yet",
                        "", "&eClick to capture your position"),
                action);
    }

    private ItemStack judgeBlockItem(int ordinal) {
        boolean set = plugin.isJudgeDisplayBlockSet(ordinal);
        return buildItem(
                set ? Material.LIME_CONCRETE : Material.YELLOW_CONCRETE,
                "&e&lJudge Display Block " + ordinal + (set ? " &a[SET]" : " &c[NOT SET]"),
                List.of("&7Look at the display block,", "&7then click to capture it."),
                "store-judge-block-" + ordinal);
    }

    // =========================================================================
    // Performer GUI  (54 slots, paginated)
    // =========================================================================

    public void openPerformerGUI(Player player, int page) {
        Inventory inv = Bukkit.createInventory(null, 54, PERFORMER_TITLE);

        for (int i = 0; i < 9; i++)
            inv.setItem(i, buildItem(Material.PURPLE_STAINED_GLASS_PANE, "&d&lSelect Performer", List.of(), null));

        List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
        players.remove(player);

        int perPage    = 36;
        int totalPages = Math.max(1, (int) Math.ceil(players.size() / (double) perPage));
        page = Math.max(0, Math.min(page, totalPages - 1));
        int from = page * perPage;
        int to   = Math.min(from + perPage, players.size());

        for (int i = from; i < to; i++) {
            Player target    = players.get(i);
            boolean isSinger = target.getUniqueId().equals(plugin.getCurrentSinger());
            ItemStack item;
            if (isSinger) {
                item = buildItem(Material.LIME_STAINED_GLASS_PANE,
                        "&a&l" + target.getName(),
                        List.of("&aCurrently on stage"),
                        "assign-performer");
            } else {
                item = playerHead(target,
                        "&f&l" + target.getName(),
                        List.of("&7Click to assign as singer"),
                        "assign-performer");
            }
            var meta = item.getItemMeta();
            if (meta != null) {
                meta.getPersistentDataContainer().set(plugin.getPlayerTargetKey(),
                        PersistentDataType.STRING, target.getUniqueId().toString());
                item.setItemMeta(meta);
            }
            inv.setItem(9 + (i - from), item);
        }

        if (page > 0)              inv.setItem(45, pageItem("&7<< Prev", "performer-page-prev", page - 1));
        if (page < totalPages - 1) inv.setItem(53, pageItem("&7Next >>", "performer-page-next", page + 1));
        inv.setItem(49, backButton());
        fillAir(inv);
        player.openInventory(inv);
    }

    // =========================================================================
    // Judge GUI  (54 slots, paginated)
    // =========================================================================

    public void openJudgeGUI(Player player, int page) {
        Inventory inv = Bukkit.createInventory(null, 54, JUDGE_TITLE);

        for (int i = 0; i < 9; i++)
            inv.setItem(i, buildItem(Material.YELLOW_STAINED_GLASS_PANE, "&e&lManage Judges", List.of(), null));

        List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
        int perPage    = 36;
        int totalPages = Math.max(1, (int) Math.ceil(players.size() / (double) perPage));
        page = Math.max(0, Math.min(page, totalPages - 1));
        int from = page * perPage;
        int to   = Math.min(from + perPage, players.size());

        for (int i = from; i < to; i++) {
            Player target   = players.get(i);
            boolean isJudge = plugin.isJudge(target.getUniqueId());
            ItemStack item;
            if (isJudge) {
                item = buildItem(Material.LIME_STAINED_GLASS_PANE,
                        "&a&l" + target.getName(),
                        List.of("&aCurrently a judge", "&7Click to remove"),
                        "toggle-judge");
            } else {
                item = playerHead(target,
                        "&f" + target.getName(),
                        List.of("&7Click to make a judge"),
                        "toggle-judge");
            }
            var meta = item.getItemMeta();
            if (meta != null) {
                meta.getPersistentDataContainer().set(plugin.getPlayerTargetKey(),
                        PersistentDataType.STRING, target.getUniqueId().toString());
                item.setItemMeta(meta);
            }
            inv.setItem(9 + (i - from), item);
        }

        if (page > 0)              inv.setItem(45, pageItem("&7<< Prev", "judge-page-prev",  page - 1));
        if (page < totalPages - 1) inv.setItem(53, pageItem("&7Next >>", "judge-page-next",  page + 1));
        inv.setItem(49, backButton());
        fillAir(inv);
        player.openInventory(inv);
    }

    // =========================================================================
    // Queue GUI  (54 slots)
    //
    //  Slots 0-8:  green header (slot 4 = active singer)
    //  Slots 9-44: queue entries, sequential — no side borders, 36 max
    //  Slot 45: Next Singer
    //  Slot 47: Clear Queue
    //  Slot 49: Back
    // =========================================================================

    public void openQueueGUI(Player player) {
        Inventory inv = Bukkit.createInventory(null, 54, QUEUE_TITLE);

        for (int i = 0; i < 9; i++)
            inv.setItem(i, buildItem(Material.GREEN_STAINED_GLASS_PANE, "&a&lSinger Queue", List.of(), null));

        UUID singerId = plugin.getCurrentSinger();
        inv.setItem(4, singerId != null
                ? buildItem(Material.LIME_CONCRETE, "&a&l" + resolvePlayerName(singerId),
                        List.of("&7Currently on stage"), null)
                : buildItem(Material.GRAY_CONCRETE, "&7No Active Singer",
                        List.of("&7Use Select Performer to assign"), null));

        List<UUID> queue = plugin.getSingerQueue();
        int displayCount = Math.min(queue.size(), 36);
        for (int i = 0; i < displayCount; i++) {
            UUID uuid   = queue.get(i);
            String name = resolvePlayerName(uuid);
            ItemStack item = playerHead(Bukkit.getOfflinePlayer(uuid),
                    "&f#" + (i + 1) + " &e" + name,
                    List.of("&7Click to remove from queue"),
                    "queue-remove");
            var meta = item.getItemMeta();
            if (meta != null) {
                meta.getPersistentDataContainer().set(plugin.getPlayerTargetKey(),
                        PersistentDataType.STRING, uuid.toString());
                item.setItemMeta(meta);
            }
            inv.setItem(9 + i, item);
        }

        if (queue.size() > 36)
            inv.setItem(44, buildItem(Material.PAPER,
                    "&7+" + (queue.size() - 36) + " more in queue...", List.of(), null));

        inv.setItem(45, buildItem(Material.LIME_DYE,  "&a&lNext Singer",
                List.of("&7Pop from queue and assign"), "queue-advance"));
        inv.setItem(47, buildItem(Material.RED_DYE,   "&c&lClear Queue",
                List.of("&7Remove all from queue"), "queue-clear"));
        inv.setItem(49, backButton());
        fillAir(inv);
        player.openInventory(inv);
    }

    // =========================================================================
    // Leaderboard GUI  (54 slots)
    // =========================================================================

    public void openLeaderboardGUI(Player player) {
        Inventory inv = Bukkit.createInventory(null, 54, LEADERBOARD_TITLE);

        for (int i = 0; i < 9; i++)
            inv.setItem(i, buildItem(Material.GOLD_BLOCK, "&6&lLeaderboard", List.of(), null));

        Set<UUID> all = new HashSet<>(plugin.getJudgeScores().keySet());
        all.addAll(plugin.getAudienceScores().keySet());
        List<UUID> sorted = all.stream()
                .sorted(Comparator.<UUID, Double>comparing(u ->
                        plugin.getJudgeScores().getOrDefault(u, 0.0)
                        + plugin.getAudienceScores().getOrDefault(u, 0.0)).reversed())
                .collect(Collectors.toList());

        Material[] metals = {Material.GOLD_INGOT, Material.IRON_INGOT, Material.BRICK};
        String[]   colors = {"&6", "&7", "&c"};

        int maxEntries = Math.min(sorted.size(), 36);
        for (int i = 0; i < maxEntries; i++) {
            UUID uuid  = sorted.get(i);
            double j   = plugin.getJudgeScores().getOrDefault(uuid, 0.0);
            double a   = plugin.getAudienceScores().getOrDefault(uuid, 0.0);
            String name = resolvePlayerName(uuid);
            Material mat = i < metals.length ? metals[i] : Material.PAPER;
            String col   = i < colors.length ? colors[i] : "&f";
            inv.setItem(9 + i, buildItem(mat,
                    col + "#" + (i + 1) + " " + name,
                    List.of("&7Total: &e" + String.format("%.2f", j + a) + " pts",
                            "&7Judges:   &a" + String.format("%.2f", j),
                            "&7Audience: &b" + String.format("%.2f", a)),
                    null));
        }

        if (sorted.isEmpty())
            inv.setItem(22, buildItem(Material.PAPER, "&7No scores yet", List.of("&8Scores appear after votes"), null));

        inv.setItem(49, backButton());
        fillAir(inv);
        player.openInventory(inv);
    }

    // =========================================================================
    // Vote GUI  (27 slots)
    // =========================================================================

    public void openVoteGUI(Player player) {
        Inventory inv = Bukkit.createInventory(null, 27, VOTE_TITLE);
        UUID singerId = plugin.getCurrentSinger();

        if (!plugin.isEventActive() || singerId == null) {
            inv.setItem(13, buildItem(Material.BARRIER, "&cNo singer on stage", List.of("&7Wait for a performer"), null));
            fillAir(inv);
            player.openInventory(inv);
            return;
        }

        if (plugin.hasVoted(player.getUniqueId(), singerId)) {
            inv.setItem(13, buildItem(Material.LIME_DYE, "&aVote Recorded!",
                    List.of("&7You've already voted for", "&f" + resolvePlayerName(singerId)), null));
            fillAir(inv);
            player.openInventory(inv);
            return;
        }

        if (player.getUniqueId().equals(singerId)) {
            inv.setItem(13, buildItem(Material.BARRIER, "&cYou can't vote for yourself", List.of(), null));
            fillAir(inv);
            player.openInventory(inv);
            return;
        }

        String singerName = resolvePlayerName(singerId);
        boolean isJudge   = plugin.isJudge(player.getUniqueId());

        inv.setItem(4, buildItem(Material.NOTE_BLOCK, "&e&lNow Performing",
                List.of("&f" + singerName,
                        "",
                        isJudge ? "&6You are a judge (high weight)" : "&7Audience vote"),
                null));

        inv.setItem(11, buildItem(Material.LIME_CONCRETE, "&a&l  YES  ",
                List.of("&7Vote YES for &f" + singerName,
                        isJudge ? "&6+1.0 judge point" : "&7+0.1 audience point"),
                "vote-yes"));

        inv.setItem(15, buildItem(Material.RED_CONCRETE, "&c&l  NO  ",
                List.of("&7Vote NO for &f" + singerName,
                        isJudge ? "&60 judge points" : "&7-0.1 audience points"),
                "vote-no"));

        fillAir(inv);
        player.openInventory(inv);
    }

    // =========================================================================
    // Item builders
    // =========================================================================

    ItemStack buildItem(Material material, String displayName, List<String> lore, String action) {
        ItemStack item = new ItemStack(material);
        ItemMeta  meta = item.getItemMeta();
        if (meta == null) return item;

        meta.displayName(Component.text(
                org.bukkit.ChatColor.translateAlternateColorCodes('&', displayName))
                .decoration(TextDecoration.ITALIC, false));

        if (!lore.isEmpty()) {
            meta.lore(lore.stream()
                    .map(line -> Component.text(org.bukkit.ChatColor.translateAlternateColorCodes('&', line))
                            .decoration(TextDecoration.ITALIC, false))
                    .collect(Collectors.toList()));
        }

        if (action != null) {
            meta.getPersistentDataContainer().set(plugin.getMenuActionKey(),
                    PersistentDataType.STRING, action);
        }

        item.setItemMeta(meta);
        return item;
    }

    /**
     * Creates a player-skull ItemStack with the given player's skin applied.
     * Falls back to a plain PLAYER_HEAD if meta is unavailable.
     */
    private ItemStack playerHead(org.bukkit.OfflinePlayer owner, String displayName,
                                  List<String> lore, String action) {
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) item.getItemMeta();
        if (meta == null) return buildItem(Material.PLAYER_HEAD, displayName, lore, action);

        meta.setOwningPlayer(owner);
        meta.displayName(Component.text(
                org.bukkit.ChatColor.translateAlternateColorCodes('&', displayName))
                .decoration(TextDecoration.ITALIC, false));
        if (!lore.isEmpty()) {
            meta.lore(lore.stream()
                    .map(line -> Component.text(org.bukkit.ChatColor.translateAlternateColorCodes('&', line))
                            .decoration(TextDecoration.ITALIC, false))
                    .collect(Collectors.toList()));
        }
        if (action != null) {
            meta.getPersistentDataContainer().set(plugin.getMenuActionKey(),
                    PersistentDataType.STRING, action);
        }
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack backButton() {
        return buildItem(Material.ARROW, "&7Back", List.of("&8Return to the main panel"), "open-admin");
    }

    private ItemStack pageItem(String label, String action, int targetPage) {
        ItemStack item = buildItem(Material.ARROW, label, List.of(), action);
        var meta = item.getItemMeta();
        if (meta != null) {
            meta.getPersistentDataContainer().set(plugin.getPageDataKey(),
                    PersistentDataType.INTEGER, targetPage);
            item.setItemMeta(meta);
        }
        return item;
    }

    /**
     * Fills every null/AIR slot with a silent gray stained glass pane.
     * Called last so no content item is overwritten.
     */
    private void fillAir(Inventory inv) {
        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta  meta   = filler.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
            filler.setItemMeta(meta);
        }
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack slot = inv.getItem(i);
            if (slot == null || slot.getType() == Material.AIR) {
                inv.setItem(i, filler);
            }
        }
    }

    // =========================================================================
    // Utility
    // =========================================================================

    private String resolvePlayerName(UUID uuid) {
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) return online.getName();
        String name = Bukkit.getOfflinePlayer(uuid).getName();
        return name != null ? name : uuid.toString().substring(0, 8) + "...";
    }
}
