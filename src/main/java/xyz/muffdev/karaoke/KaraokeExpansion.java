package xyz.muffev.karaoke;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.util.List;
import java.util.UUID;

/**
 * PlaceholderAPI expansion for KaraokePlugin.
 *
 * Available placeholders:
 *   %karaoke_singer%           – name of the current active singer, or "None"
 *   %karaoke_event_active%     – "Yes" or "No"
 *   %karaoke_judge_count%      – number of registered judges
 *   %karaoke_queue_size%       – number of players in the singer queue
 *   %karaoke_countdown%        – remaining countdown in "Xm Ys" format, or "Not running"
 *   %karaoke_my_score%         – calling player's combined score as a singer
 *   %karaoke_my_judge_score%   – calling player's judge-contributed score
 *   %karaoke_my_audience_score%– calling player's audience-contributed score
 *   %karaoke_is_judge%         – "true" or "false" for the calling player
 */
public final class KaraokeExpansion extends PlaceholderExpansion {

    private final KaraokePlugin plugin;

    public KaraokeExpansion(KaraokePlugin plugin) {
        this.plugin = plugin;
    }

    @Override public String  getIdentifier() { return "karaoke"; }
    @Override public String  getAuthor()     { return String.join(", ", plugin.getDescription().getAuthors()); }
    @Override public String  getVersion()    { return plugin.getDescription().getVersion(); }
    @Override public boolean persist()       { return true; }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        return switch (params.toLowerCase(java.util.Locale.ROOT)) {

            case "singer" -> {
                UUID id = plugin.getCurrentSinger();
                if (id == null) yield "None";
                String name = Bukkit.getOfflinePlayer(id).getName();
                yield name != null ? name : "Unknown";
            }

            case "event_active" -> plugin.isEventActive() ? "Yes" : "No";

            case "judge_count" -> String.valueOf(plugin.getJudgeRegistry().size());

            case "queue_size" -> String.valueOf(plugin.getSingerQueue().size());

            case "countdown" -> {
                long ticks = plugin.getRemainingCountdownTicks();
                if (ticks <= 0) yield "Not running";
                long seconds = ticks / 20;
                yield String.format("%dm %ds", seconds / 60, seconds % 60);
            }

            case "my_score" -> {
                if (player == null) yield "0.0";
                UUID id = player.getUniqueId();
                double score = plugin.getJudgeScores().getOrDefault(id, 0.0)
                        + plugin.getAudienceScores().getOrDefault(id, 0.0);
                yield String.format("%.1f", score);
            }

            case "my_judge_score" -> {
                if (player == null) yield "0.0";
                yield String.format("%.1f", plugin.getJudgeScores().getOrDefault(player.getUniqueId(), 0.0));
            }

            case "my_audience_score" -> {
                if (player == null) yield "0.0";
                yield String.format("%.1f", plugin.getAudienceScores().getOrDefault(player.getUniqueId(), 0.0));
            }

            case "is_judge" -> {
                if (player == null) yield "false";
                yield plugin.isJudge(player.getUniqueId()) ? "true" : "false";
            }

            default -> null; // PAPI treats null as "placeholder not found"
        };
    }
}
