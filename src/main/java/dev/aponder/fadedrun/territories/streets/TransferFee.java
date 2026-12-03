/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.streets;

import dev.aponder.fadedrun.territories.economy.EconomyGateway;
import dev.aponder.fadedrun.territories.ui.Messages;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.plugin.Plugin;

/**
 * A money sink on large player-to-player payments: {@code /pay <player> <amount>} of at least {@code min-amount} costs
 * the sender {@code percent} of the amount on top. The fee is simply removed from the economy. If the payment then
 * doesn't go through (the economy plugin refused it), the fee is given back a tick later.
 */
public final class TransferFee implements Listener {

    /** Settings from streets.yml {@code transfer-fee}. */
    public record Settings(boolean enabled, List<String> commands, double minAmount, double percent) {
    }

    private final Plugin plugin;
    private final Supplier<Settings> settings;
    private final Supplier<EconomyGateway> economy;
    private final Messages messages;

    public TransferFee(Plugin plugin, Supplier<Settings> settings, Supplier<EconomyGateway> economy, Messages messages) {
        this.plugin = plugin;
        this.settings = settings;
        this.economy = economy;
        this.messages = messages;
    }

    /** Parses 2500, 2,500, 2.5k, 1m. Returns -1 when it isn't an amount. */
    static double parseAmount(String raw) {
        if (raw == null || raw.isEmpty()) return -1;
        String s = raw.replace(",", "").replace("$", "").toLowerCase(Locale.ROOT);
        double mult = 1;
        char last = s.charAt(s.length() - 1);
        if (last == 'k') mult = 1_000;
        else if (last == 'm') mult = 1_000_000;
        else if (last == 'b') mult = 1_000_000_000;
        if (mult != 1) s = s.substring(0, s.length() - 1);
        try {
            double v = Double.parseDouble(s) * mult;
            return Double.isFinite(v) && v > 0 ? v : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** The fee for a payment, or 0 under the minimum. */
    static double feeFor(double amount, double minAmount, double percent) {
        if (amount < minAmount || percent <= 0) return 0;
        return Math.floor(amount * percent * 100) / 100;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPay(PlayerCommandPreprocessEvent event) {
        Settings s = settings.get();
        if (!s.enabled()) return;
        String[] parts = event.getMessage().substring(1).trim().split("\\s+");
        if (parts.length < 3) return;
        String label = parts[0].toLowerCase(Locale.ROOT);
        if (!s.commands().contains(label)) return;
        Player sender = event.getPlayer();
        if (sender.hasPermission("fadedrun.transferfee.bypass") || parts[1].equals("*") || parts[1].equals("**")) return;
        double amount = parseAmount(parts[2]);
        double fee = feeFor(amount, s.minAmount(), s.percent());
        if (fee <= 0) return;
        @SuppressWarnings("deprecation")
        OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(parts[1]);
        if (target == null || target.getUniqueId().equals(sender.getUniqueId())) return; // the pay command will refuse it
        EconomyGateway eco = economy.get();
        if (eco == null || !eco.available()) return;
        UUID id = sender.getUniqueId();
        if (!eco.has(id, amount + fee)) {
            event.setCancelled(true);
            messages.send(sender, "transfer-fee.cannot-afford", Messages.text("amount", eco.format(amount)),
                    Messages.text("fee", eco.format(fee)));
            return;
        }
        if (!eco.withdraw(id, fee)) return;
        final double afterFee = eco.balance(id);
        messages.send(sender, "transfer-fee.charged", Messages.text("fee", eco.format(fee)),
                Messages.text("percent", String.format(Locale.ROOT, "%.1f", s.percent() * 100)));
        // the pay command runs right after this event; if the balance didn't drop by the amount, it was refused
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (eco.balance(id) > afterFee - amount + 0.01) {
                eco.deposit(id, fee);
                Player p = Bukkit.getPlayer(id);
                if (p != null) messages.send(p, "transfer-fee.refunded", Messages.text("fee", eco.format(fee)));
            }
        }, 2L);
    }
}
