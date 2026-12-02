package com.advancedbank.hook;

import com.advancedbank.LGBankPlugin;
import com.advancedbank.model.Account;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.math.BigDecimal;
import java.util.Locale;

/**
 * PlaceholderAPI expansion (optional dependency). Values are read live, so scoreboards and TAB update.
 * %lgbank_balance% (+ _raw), %lgbank_account%, %lgbank_has_account%, %lgbank_total_deposited% (+ _raw),
 * %lgbank_total_withdrawn% (+ _raw)
 */
public final class BankPlaceholders extends PlaceholderExpansion {

    private final LGBankPlugin plugin;

    public BankPlaceholders(LGBankPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getIdentifier() {
        return "lgbank";
    }

    @Override
    public String getAuthor() {
        return "LG";
    }

    @Override
    public String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        if (player == null) {
            return "";
        }
        Account a = plugin.bank().getAccount(player.getUniqueId());
        String key = params.toLowerCase(Locale.ROOT);
        if (key.equals("has_account")) {
            return String.valueOf(a != null);
        }
        if (key.equals("account")) {
            return a == null ? plugin.cfg().string("placeholders.no-account-text", "N/A") : a.getNumber();
        }
        boolean raw = key.endsWith("_raw");
        if (raw) {
            key = key.substring(0, key.length() - 4);
        }
        long cents;
        switch (key) {
            case "balance" -> cents = a == null ? 0L : a.getBalance();
            case "total_deposited" -> cents = a == null ? 0L : a.getTotalDeposited();
            case "total_withdrawn" -> cents = a == null ? 0L : a.getTotalWithdrawn();
            default -> {
                return null;
            }
        }
        if (raw || !plugin.cfg().bool("placeholders.format-balance", true)) {
            return BigDecimal.valueOf(cents, 2).toPlainString();
        }
        return plugin.cfg().money(cents);
    }
}