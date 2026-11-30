/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.progression;

import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.territory.CaptureEvent;
import dev.aponder.fadedrun.territories.territory.CaptureListener;
import dev.aponder.fadedrun.territories.territory.TerritoryDefinition;
import dev.aponder.fadedrun.territories.territory.TerritoryState;
import dev.aponder.fadedrun.territories.territory.TerritoryType;
import dev.aponder.fadedrun.territories.ui.Messages;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

/**
 * Runs a territory's {@code rewards.commands} when a faction completes a capture.
 *
 * <ul>
 *   <li>Normal territories (timed clashes): once per online member of the capturing faction.</li>
 *   <li>{@link TerritoryType#VAULT} with {@code rewards.escape-seconds}: the members standing in the capture zone at
 *       completion must survive and leave the vault region before the timer ends. Dying or logging out forfeits.</li>
 * </ul>
 *
 * Commands run as console on the main thread. Placeholders: {@code %player%}, {@code %faction%}, {@code %territory%}
 * and {@code %random_MIN_MAX%} (a whole number between MIN and MAX, drawn per player).
 */
public final class RewardCommandListener implements CaptureListener, Listener {

    private static final Pattern RANDOM = Pattern.compile("%random_(\\d+)_(\\d+)%");

    private final Plugin plugin;
    private final FactionProvider factions;
    private final Supplier<Messages> messages;
    private final Logger logger;
    /** Vault raiders still running for the exit, by player. */
    private final Map<UUID, String> escaping = new HashMap<>();

    public RewardCommandListener(Plugin plugin, FactionProvider factions, Supplier<Messages> messages, Logger logger) {
        this.plugin = plugin;
        this.factions = factions;
        this.messages = messages;
        this.logger = logger;
    }

    @Override
    public void onCaptureEvent(TerritoryDefinition territory, CaptureEvent event, TerritoryState state) {
        if (!(event instanceof CaptureEvent.Completed completed) || territory.rewards().commands().isEmpty()) {
            return;
        }
        Optional<FactionRef> faction;
        List<Player> members;
        try {
            faction = factions.byId(completed.factionId());
            members = faction.map(factions::onlineMembers).orElse(List.of());
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "Could not read faction " + completed.factionId() + " for " + territory.id() + " rewards", e);
            return;
        }
        String factionName = faction.map(FactionRef::name).orElse(completed.factionId());
        if (territory.type() == TerritoryType.VAULT && territory.rewards().escapeSeconds() > 0) {
            startEscape(territory, factionName, members);
        } else {
            members.forEach(p -> reward(territory, factionName, p));
        }
    }

    private void startEscape(TerritoryDefinition vault, String factionName, List<Player> members) {
        List<UUID> crew = new ArrayList<>();
        for (Player p : members) {
            Location l = p.getLocation();
            if (l.getWorld() != null && l.getWorld().getName().equals(vault.world())
                    && vault.captureZone().contains(l.getX(), l.getY(), l.getZ())) {
                crew.add(p.getUniqueId());
                escaping.put(p.getUniqueId(), vault.id());
                messages.get().send(p, "vault.escape-start", Messages.text("seconds", vault.rewards().escapeSeconds()),
                        Messages.mini("territory", vault.displayName()));
            }
        }
        if (crew.isEmpty()) {
            return;
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> finishEscape(vault, factionName, crew), vault.rewards().escapeSeconds() * 20L);
    }

    private void finishEscape(TerritoryDefinition vault, String factionName, List<UUID> crew) {
        for (UUID id : crew) {
            if (!vault.id().equals(escaping.remove(id))) {
                continue; // died or left during the escape
            }
            Player p = Bukkit.getPlayer(id);
            if (p == null) {
                continue;
            }
            Location l = p.getLocation();
            boolean out = l.getWorld() == null || !vault.region().contains(l.getWorld().getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ());
            if (out) {
                messages.get().send(p, "vault.escaped", Messages.mini("territory", vault.displayName()));
                reward(vault, factionName, p);
            } else {
                messages.get().send(p, "vault.caught", Messages.mini("territory", vault.displayName()));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        if (escaping.remove(event.getEntity().getUniqueId()) != null) {
            messages.get().send(event.getEntity(), "vault.dropped");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        escaping.remove(event.getPlayer().getUniqueId());
    }

    private void reward(TerritoryDefinition territory, String factionName, Player player) {
        for (String raw : territory.rewards().commands()) {
            String cmd = expand(raw, player.getName(), factionName, territory.id());
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.startsWith("/") ? cmd.substring(1) : cmd);
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "Reward command failed for " + territory.id() + ": " + cmd, e);
            }
        }
    }

    /** Replaces the reward placeholders. Package-private for tests. */
    static String expand(String raw, String player, String faction, String territory) {
        String s = raw.replace("%player%", player).replace("%faction%", faction).replace("%territory%", territory);
        Matcher m = RANDOM.matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            long a = Long.parseLong(m.group(1));
            long b = Long.parseLong(m.group(2));
            long value = ThreadLocalRandom.current().nextLong(Math.min(a, b), Math.max(a, b) + 1);
            m.appendReplacement(out, Long.toString(value));
        }
        m.appendTail(out);
        return out.toString();
    }
}
