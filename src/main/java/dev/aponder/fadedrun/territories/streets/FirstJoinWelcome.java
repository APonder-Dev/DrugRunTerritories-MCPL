/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.streets;

import java.util.List;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;

/**
 * A player's very first join: after {@code delay-seconds}, runs console commands (for example opening the starter
 * guide menu with {@code dm open guide %player%}). PvP protection for new players comes from PvPManager's newbie
 * protection; the first-hour reward is a milestone.
 */
public final class FirstJoinWelcome implements Listener {

    /** Settings from streets.yml {@code first-join}. */
    public record Settings(boolean enabled, int delaySeconds, List<String> commands) {
    }

    private final Plugin plugin;
    private final Supplier<Settings> settings;
    private final Logger logger;

    public FirstJoinWelcome(Plugin plugin, Supplier<Settings> settings, Logger logger) {
        this.plugin = plugin;
        this.settings = settings;
        this.logger = logger;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Settings s = settings.get();
        Player player = event.getPlayer();
        if (!s.enabled() || player.hasPlayedBefore() || s.commands().isEmpty()) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!player.isOnline()) return;
            for (String raw : s.commands()) {
                String cmd = raw.replace("%player%", player.getName());
                try {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.startsWith("/") ? cmd.substring(1) : cmd);
                } catch (RuntimeException e) {
                    logger.log(Level.WARNING, "First-join command failed: " + cmd, e);
                }
            }
        }, Math.max(1, s.delaySeconds()) * 20L);
    }
}
