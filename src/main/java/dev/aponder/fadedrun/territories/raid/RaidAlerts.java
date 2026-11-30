/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.raid;

import dev.aponder.fadedrun.territories.faction.FactionLookupException;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.ui.Messages;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;

/**
 * Raid alerts: when an explosion actually breaks blocks in a faction's claim, the faction's online members are told
 * where, at most once per {@code cooldown-seconds} per faction. Runs at MONITOR, after every protection plugin has
 * trimmed the block list, so a fully blocked explosion sends nothing.
 */
public final class RaidAlerts implements Listener {

    /** Settings from the {@code raid-alerts} section of streets.yml. */
    public record Settings(boolean enabled, long cooldownSeconds) {
        public static Settings from(ConfigurationSection root) {
            ConfigurationSection c = root.getConfigurationSection("raid-alerts");
            return c == null ? new Settings(true, 60)
                    : new Settings(c.getBoolean("enabled", true), Math.max(5, c.getLong("cooldown-seconds", 60)));
        }
    }

    private final FactionProvider factions;
    private final Supplier<Settings> settings;
    private final Supplier<Messages> messages;
    private final Map<String, Long> lastAlert = new ConcurrentHashMap<>();

    public RaidAlerts(FactionProvider factions, Supplier<Settings> settings, Supplier<Messages> messages) {
        this.factions = factions;
        this.settings = settings;
        this.messages = messages;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        alert(event.getLocation(), event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        alert(event.getBlock().getLocation(), event.blockList());
    }

    private void alert(Location at, List<Block> broken) {
        Settings s = settings.get();
        if (!s.enabled() || broken.isEmpty()) return;
        FactionRef owner;
        try {
            owner = factions.factionAt(broken.get(0).getLocation());
        } catch (RuntimeException e) { // includes FactionLookupException
            return;
        }
        if (owner == null || !owner.normal()) return;
        long now = System.currentTimeMillis();
        Long last = lastAlert.get(owner.id());
        if (last != null && now - last < s.cooldownSeconds() * 1000L) return;
        lastAlert.put(owner.id(), now);
        for (Player p : factions.onlineMembers(owner)) {
            messages.get().send(p, "raid.alert", Messages.text("x", at.getBlockX()), Messages.text("z", at.getBlockZ()),
                    Messages.text("world", at.getWorld().getName()));
            p.playSound(p.getLocation(), Sound.BLOCK_BELL_USE, 1f, 0.6f);
        }
    }
}
