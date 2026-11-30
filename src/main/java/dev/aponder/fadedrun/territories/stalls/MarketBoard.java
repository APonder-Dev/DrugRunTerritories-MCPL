/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.stalls;

import dev.aponder.fadedrun.territories.economy.EconomyGateway;
import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.lang.reflect.Method;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * The market board ({@code /market}): featured stalls first, then the cheapest QuickShop listings for an item
 * ({@code /market <item>} or {@code /market hand}). Stall renters can pay to feature their stall ({@code /market
 * feature}). QuickShop-Hikari is read through its public API by reflection, so it stays optional.
 */
public final class MarketBoard implements BasicCommand {

    public record Settings(boolean enabled, double featureCost, int featureHours, int maxFeatured, int results) {
        public static Settings from(ConfigurationSection root) {
            ConfigurationSection c = root.getConfigurationSection("market");
            if (c == null) return new Settings(true, 25000, 24, 5, 8);
            return new Settings(c.getBoolean("enabled", true), Math.max(0, c.getDouble("feature-cost", 25000)),
                    Math.max(1, c.getInt("feature-hours", 24)), Math.max(1, c.getInt("max-featured", 5)),
                    Math.max(1, Math.min(20, c.getInt("results", 8))));
        }
    }

    /** One listing: price per item, stock and where. */
    public record Listing(String item, double price, int stock, String owner, Location location) {
    }

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final StallService stalls;
    private final Supplier<EconomyGateway> economy;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    /** stall region -> featured until */
    private final Map<String, Long> featured = new ConcurrentHashMap<>();

    public MarketBoard(DataStore store, Supplier<Settings> settings, StallService stalls, Supplier<EconomyGateway> economy,
                       Messages messages, Executor mainThread, Logger logger) {
        this.store = store;
        this.settings = settings;
        this.stalls = stalls;
        this.economy = economy;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    public void load() {
        String t = store.table("stall_features");
        long now = System.currentTimeMillis();
        store.query(c -> {
            Map<String, Long> rows = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT region, until FROM " + t + " WHERE until > ?")) {
                ps.setLong(1, now);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) rows.put(rs.getString(1), rs.getLong(2));
                }
            }
            return rows;
        }).thenAccept(rows -> mainThread.execute(() -> featured.putAll(rows))).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not load featured stalls", e);
            return null;
        });
    }

    /** Featured stalls that are still rented, soonest-expiring last. */
    public List<String> featuredStalls() {
        long now = System.currentTimeMillis();
        List<String> out = new ArrayList<>();
        featured.entrySet().stream().filter(e -> e.getValue() > now && stalls.renterOf(e.getKey()).isPresent())
                .sorted((a, b) -> Long.compare(b.getValue(), a.getValue())).forEach(e -> out.add(e.getKey()));
        return out;
    }

    // ------------------------------------------------------------------ QuickShop (reflection)

    /** Every QuickShop shop that sells and has stock, for this material (all when null). */
    List<Listing> listings(Material material) {
        List<Listing> out = new ArrayList<>();
        if (!Bukkit.getPluginManager().isPluginEnabled("QuickShop-Hikari")) return out;
        try {
            // Only QuickShop's public API interfaces are used, so the optional dependency needs no compile-time jar.
            ClassLoader loader = Bukkit.getPluginManager().getPlugin("QuickShop-Hikari").getClass().getClassLoader();
            Class<?> api = Class.forName("com.ghostchu.quickshop.api.QuickShopAPI", true, loader);
            Class<?> managerType = Class.forName("com.ghostchu.quickshop.api.shop.ShopManager", true, loader);
            Class<?> shopType = Class.forName("com.ghostchu.quickshop.api.shop.Shop", true, loader);
            Class<?> userType = Class.forName("com.ghostchu.quickshop.api.obj.QUser", true, loader);
            Object instance = api.getMethod("getInstance").invoke(null);
            Object manager = api.getMethod("getShopManager").invoke(instance);
            Collection<?> shops = (Collection<?>) managerType.getMethod("getAllShops").invoke(manager);
            Method selling = shopType.getMethod("isSelling");
            Method getItem = shopType.getMethod("getItem");
            Method unlimited = shopType.getMethod("isUnlimited");
            Method loaded = shopType.getMethod("isLoaded");
            Method stockOf = shopType.getMethod("getRemainingStock");
            Method priceOf = shopType.getMethod("getPrice");
            Method locationOf = shopType.getMethod("getLocation");
            Method ownerOf = shopType.getMethod("getOwner");
            Method display = userType.getMethod("getDisplay");
            for (Object shop : shops) {
                if (!(boolean) selling.invoke(shop)) continue;
                ItemStack item = (ItemStack) getItem.invoke(shop);
                if (item == null || (material != null && item.getType() != material)) continue;
                // Stock is only read for shops in loaded chunks (reading it may load the container); -1 = unknown.
                int stock = (boolean) unlimited.invoke(shop) ? Integer.MAX_VALUE
                        : (boolean) loaded.invoke(shop) ? (int) stockOf.invoke(shop) : -1;
                if (stock == 0) continue;
                Object owner = ownerOf.invoke(shop);
                Object where = locationOf.invoke(shop);
                out.add(new Listing(niceName(item), (double) priceOf.invoke(shop), stock,
                        owner == null ? "?" : String.valueOf(display.invoke(owner)), where instanceof Location l ? l : null));
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.log(Level.FINE, "QuickShop lookup failed", e);
        }
        out.sort((a, b) -> Double.compare(a.price(), b.price()));
        return out;
    }

    private static String niceName(ItemStack item) {
        var meta = item.getItemMeta();
        if (meta != null && meta.hasDisplayName()) {
            return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(meta.displayName());
        }
        String n = item.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    // ------------------------------------------------------------------ /market

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (!s.enabled()) {
            messages.send(sender, "market.disabled");
            return;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("feature")) {
            feature(sender, s);
            return;
        }
        if (sub.isEmpty()) {
            List<String> f = featuredStalls();
            messages.send(sender, "market.featured-header");
            if (f.isEmpty()) messages.send(sender, "market.featured-none", Messages.text("price", economy.get().format(s.featureCost())));
            for (String id : f) {
                messages.send(sender, "market.featured-line", Messages.text("stall", id),
                        Messages.text("owner", stalls.renterOf(id).map(MarketBoard::name).orElse("?")));
            }
            messages.send(sender, "market.hint");
            return;
        }
        Material material;
        if (sub.equals("hand") && sender instanceof Player p) {
            material = p.getInventory().getItemInMainHand().getType();
        } else {
            material = Material.matchMaterial(args[0]);
        }
        if (material == null || material.isAir()) {
            messages.send(sender, "market.unknown-item", Messages.text("item", args[0]));
            return;
        }
        List<Listing> list = listings(material);
        if (list.isEmpty()) {
            messages.send(sender, "market.no-listings", Messages.text("item", material.name().toLowerCase(Locale.ROOT)));
            return;
        }
        messages.send(sender, "market.listings-header", Messages.text("item", material.name().toLowerCase(Locale.ROOT)));
        EconomyGateway eco = economy.get();
        for (Listing l : list.subList(0, Math.min(s.results(), list.size()))) {
            Location loc = l.location();
            messages.send(sender, "market.listing", Messages.text("item", l.item()), Messages.text("price", eco.format(l.price())),
                    Messages.text("stock", l.stock() == Integer.MAX_VALUE ? "∞" : l.stock() < 0 ? "?" : String.valueOf(l.stock())),
                    Messages.text("owner", l.owner()),
                    Messages.text("where", loc == null ? "?" : loc.getWorld().getName() + " " + loc.getBlockX() + ", " + loc.getBlockY() + ", " + loc.getBlockZ()));
        }
    }

    private void feature(CommandSender sender, Settings s) {
        if (!(sender instanceof Player p)) {
            messages.send(sender, "stall.players-only");
            return;
        }
        Optional<String> stall = stalls.rentedBy(p.getUniqueId());
        if (stall.isEmpty()) {
            messages.send(p, "stall.none-rented");
            return;
        }
        if (featuredStalls().size() >= s.maxFeatured() && !featuredStalls().contains(stall.get())) {
            messages.send(p, "market.feature-full", Messages.text("max", s.maxFeatured()));
            return;
        }
        EconomyGateway eco = economy.get();
        if (!eco.has(p.getUniqueId(), s.featureCost()) || !eco.withdraw(p.getUniqueId(), s.featureCost())) {
            messages.send(p, "stall.no-money", Messages.text("price", eco.format(s.featureCost())));
            return;
        }
        long now = System.currentTimeMillis();
        long until = Math.max(now, featured.getOrDefault(stall.get(), 0L)) + s.featureHours() * 3_600_000L;
        featured.put(stall.get(), until);
        String t = store.table("stall_features");
        String region = stall.get();
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + t + " WHERE region = ?")) {
                del.setString(1, region);
                del.executeUpdate();
            }
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + t + " (region, until) VALUES (?, ?)")) {
                ins.setString(1, region);
                ins.setLong(2, until);
                ins.executeUpdate();
            }
            return null;
        }).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not save a featured stall", e);
            return null;
        });
        messages.send(p, "market.featured", Messages.text("stall", region), Messages.text("hours", (until - now) / 3_600_000L));
        Bukkit.getServer().sendMessage(messages.get("market.featured-broadcast", Messages.text("player", p.getName()),
                Messages.text("stall", region)));
    }

    private static String name(UUID id) {
        String n = Bukkit.getOfflinePlayer(id).getName();
        return n == null ? id.toString().substring(0, 8) : n;
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>(List.of("feature", "hand"));
            if (prefix.length() >= 2) {
                for (Material m : Material.values()) {
                    if (m.isItem() && !m.isLegacy() && m.name().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                        out.add(m.name().toLowerCase(Locale.ROOT));
                        if (out.size() > 40) break;
                    }
                }
            }
            return out.stream().filter(x -> x.startsWith(prefix)).toList();
        }
        return List.of();
    }
}
