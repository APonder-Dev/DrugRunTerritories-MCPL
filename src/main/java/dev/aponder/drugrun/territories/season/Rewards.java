/*
 * DrugRunTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.drugrun.territories.season;

import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;

/** Runs configured console reward commands. Call on the main thread. */
public final class Rewards {

    private Rewards() {
    }

    /**
     * Runs each command as console with {@code %player%} and any extra {@code %key%} replacements. A failing command is
     * logged and skipped.
     */
    public static void run(List<String> commands, String player, Map<String, String> extra, Logger logger) {
        for (String raw : commands) {
            String cmd = raw.replace("%player%", player == null ? "" : player);
            for (Map.Entry<String, String> e : extra.entrySet()) {
                cmd = cmd.replace("%" + e.getKey() + "%", e.getValue());
            }
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.startsWith("/") ? cmd.substring(1) : cmd);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "Reward command failed: " + cmd, ex);
            }
        }
    }

    public static void run(List<String> commands, String player, Logger logger) {
        run(commands, player, Map.of(), logger);
    }
}
