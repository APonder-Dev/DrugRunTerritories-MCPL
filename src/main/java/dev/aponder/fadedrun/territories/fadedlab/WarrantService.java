/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.fadedlab;

import dev.aponder.fadedlab.api.FadedLabAPI;
import dev.aponder.fadedrun.territories.economy.EconomyGateway;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;

/**
 * Lab warrants. When a faction's online members together carry at least {@code min-faction-stars} Heat stars, a Warden
 * on duty can open a warrant on it ({@code /warrant <faction>}). For {@code duration}, Wardens on duty inside that
 * faction's land can right-click its FadedLab stations to confiscate the job running in them, earning
 * {@code reward-per-item} for each item the job would have made. The faction is told at once so it can defend its
 * labs; a warrant can't be reopened on the same faction until {@code cooldown} has passed.
 */
public final class WarrantService implements Listener, BasicCommand {

    /** Settings from streets.yml {@code warrants}. */
    public record Settings(boolean enabled, int minFactionStars, long durationMs, long cooldownMs, double rewardPerItem) {
    }

    record Warrant(String factionId, String factionName, String officer, long until) {
    }

    private final FactionProvider factions;
    private final Supplier<Settings> settings;
    private final Supplier<EconomyGateway> economy;
    private final Messages messages;
    private final Map<String, Warrant> active = new ConcurrentHashMap<>();
    private final Map<String, Long> cooldownUntil = new ConcurrentHashMap<>();

    WarrantService(FactionProvider factions, Supplier<Settings> settings, Supplier<EconomyGateway> economy, Messages messages) {
        this.factions = factions;
        this.settings = settings;
        this.economy = economy;
        this.messages = messages;
    }

    /** Heat stars of each faction's online members, summed, hottest first. Only factions with at least one star. */
    Map<FactionRef, Integer> factionStars() {
        Map<String, FactionRef> refs = new LinkedHashMap<>();
        Map<String, Integer> stars = new LinkedHashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            int s = FadedLabAPI.getHeatStars(p);
            if (s <= 0) continue;
            Optional<FactionRef> f = factions.factionOf(p.getUniqueId());
            if (f.isEmpty() || !f.get().normal()) continue;
            refs.put(f.get().id(), f.get());
            stars.merge(f.get().id(), s, Integer::sum);
        }
        Map<FactionRef, Integer> out = new LinkedHashMap<>();
        stars.entrySet().stream().sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .forEach(e -> out.put(refs.get(e.getKey()), e.getValue()));
        return out;
    }

    /** The warrant open on this faction right now, or null. */
    Warrant warrantOn(String factionId) {
        Warrant w = active.get(factionId);
        if (w != null && System.currentTimeMillis() >= w.until()) {
            active.remove(factionId);
            for (Player m : onlineMembers(factionId)) messages.send(m, "warrant.expired-faction");
            return null;
        }
        return w;
    }

    private List<Player> onlineMembers(String factionId) {
        Optional<FactionRef> f = factions.byId(factionId);
        return f.isEmpty() ? List.of() : factions.onlineMembers(f.get());
    }

    // ------------------------------------------------------------------ /warrant

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (!s.enabled()) {
            messages.send(sender, "warrant.disabled");
            return;
        }
        if (args.length == 0) {
            list(sender, s);
            return;
        }
        if (!(sender instanceof Player officer)) {
            messages.send(sender, "warrant.players-only");
            return;
        }
        if (!FadedLabAPI.isOnDuty(officer)) {
            messages.send(officer, "warrant.not-on-duty");
            return;
        }
        Optional<FactionRef> target = factions.byTag(args[0]);
        if (target.isEmpty() || !target.get().normal()) {
            messages.send(officer, "warrant.unknown", Messages.text("faction", args[0]));
            return;
        }
        FactionRef f = target.get();
        if (warrantOn(f.id()) != null) {
            messages.send(officer, "warrant.already", Messages.text("faction", f.name()));
            return;
        }
        long now = System.currentTimeMillis();
        Long cd = cooldownUntil.get(f.id());
        if (cd != null && cd > now) {
            messages.send(officer, "warrant.cooldown", Messages.text("faction", f.name()), Messages.text("time", minutes(cd - now)));
            return;
        }
        int stars = factionStars().getOrDefault(f, 0);
        if (stars < s.minFactionStars()) {
            messages.send(officer, "warrant.not-hot", Messages.text("faction", f.name()), Messages.text("stars", stars),
                    Messages.text("need", s.minFactionStars()));
            return;
        }
        Warrant w = new Warrant(f.id(), f.name(), officer.getName(), now + s.durationMs());
        active.put(f.id(), w);
        cooldownUntil.put(f.id(), now + s.cooldownMs());
        Bukkit.getServer().sendMessage(messages.get("warrant.issued", Messages.text("faction", f.name()),
                Messages.text("officer", officer.getName()), Messages.text("time", minutes(s.durationMs()))));
        for (Player m : factions.onlineMembers(f)) {
            messages.send(m, "warrant.issued-faction", Messages.text("time", minutes(s.durationMs())));
        }
    }

    private void list(CommandSender sender, Settings s) {
        boolean any = false;
        for (Warrant w : List.copyOf(active.values())) {
            if (warrantOn(w.factionId()) == null) continue;
            any = true;
            messages.send(sender, "warrant.active", Messages.text("faction", w.factionName()), Messages.text("officer", w.officer()),
                    Messages.text("time", minutes(w.until() - System.currentTimeMillis())));
        }
        Map<FactionRef, Integer> hot = factionStars();
        for (Map.Entry<FactionRef, Integer> e : hot.entrySet()) {
            if (e.getValue() < s.minFactionStars() || active.containsKey(e.getKey().id())) continue;
            any = true;
            messages.send(sender, "warrant.eligible", Messages.text("faction", e.getKey().name()), Messages.text("stars", e.getValue()));
        }
        if (!any) messages.send(sender, "warrant.none", Messages.text("need", s.minFactionStars()));
    }

    private static String minutes(long ms) {
        long m = Math.max(1, (ms + 59_999) / 60_000);
        return m >= 60 ? (m / 60) + "h " + (m % 60) + "m" : m + "m";
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length > 1) return List.of();
        List<String> out = new ArrayList<>();
        String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        for (FactionRef f : factionStars().keySet()) {
            if (f.name().toLowerCase(Locale.ROOT).startsWith(prefix)) out.add(f.name());
        }
        return out;
    }

    // ------------------------------------------------------------------ the raid

    /**
     * A Warden on duty right-clicks a station in land under a warrant: the running job is confiscated. Runs first
     * (LOWEST) and cancels the click, so the station menu doesn't open and claim protection doesn't get a say.
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onStation(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND) return;
        Block block = event.getClickedBlock();
        if (block == null || active.isEmpty() || !settings.get().enabled()) return;
        Player officer = event.getPlayer();
        if (FadedLabAPI.getStation(block) == null || !FadedLabAPI.isOnDuty(officer)) return;
        FactionRef land = factions.factionAt(block.getLocation());
        if (land == null || !land.normal()) return;
        Warrant w = warrantOn(land.id());
        if (w == null) return;
        event.setCancelled(true);
        int seized = FadedLabAPI.confiscateStation(block, officer);
        if (seized <= 0) {
            messages.send(officer, "warrant.station-empty");
            return;
        }
        double reward = seized * settings.get().rewardPerItem();
        EconomyGateway eco = economy.get();
        if (reward > 0 && eco != null && eco.available()) eco.deposit(officer.getUniqueId(), reward);
        String money = eco == null ? String.valueOf(reward) : eco.format(reward);
        messages.send(officer, "warrant.seized", Messages.text("items", seized), Messages.text("reward", money),
                Messages.text("faction", w.factionName()));
        String where = block.getX() + ", " + block.getY() + ", " + block.getZ();
        for (Player m : onlineMembers(w.factionId())) {
            messages.send(m, "warrant.raided-faction", Messages.text("officer", officer.getName()), Messages.text("items", seized),
                    Messages.text("where", where));
        }
    }
}
