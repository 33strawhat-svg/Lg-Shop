package com.advancedbank.command;

import com.advancedbank.LGBankPlugin;
import com.advancedbank.config.ConfigManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** /bankcommand block|enable|status casher|command - the two systems are toggled independently. */
public final class BankToggleCommand implements TabExecutor {

    private final LGBankPlugin plugin;

    public BankToggleCommand(LGBankPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        ConfigManager cfg = plugin.cfg();
        if (!sender.hasPermission(cfg.perm("admin"))) {
            cfg.send(sender, "no-permission");
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            cfg.send(sender, "toggle-status",
                    "cashier", plugin.bank().isCashierBlocked() ? "&cBLOCKED" : "&aENABLED",
                    "command", plugin.bank().isCommandBlocked() ? "&cBLOCKED" : "&aENABLED");
            return true;
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        boolean block;
        switch (action) {
            case "block", "disable" -> block = true;
            case "enable", "unblock", "allow" -> block = false;
            default -> {
                cfg.send(sender, "toggle-usage");
                return true;
            }
        }
        if (args.length < 2) {
            cfg.send(sender, "toggle-usage");
            return true;
        }
        String who = sender.getName();
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "casher", "cashier", "npc" -> {
                plugin.bank().setCashierBlocked(block, who);
                cfg.send(sender, block ? "toggle-casher-blocked" : "toggle-casher-enabled");
            }
            case "command", "bank" -> {
                plugin.bank().setCommandBlocked(block, who);
                cfg.send(sender, block ? "toggle-command-blocked" : "toggle-command-enabled");
            }
            default -> cfg.send(sender, "toggle-usage");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (!sender.hasPermission(plugin.cfg().perm("admin"))) {
            return out;
        }
        List<String> options = args.length == 1 ? List.of("block", "enable", "status") : args.length == 2 ? List.of("casher", "command") : List.of();
        for (String o : options) {
            if (o.startsWith(args[args.length - 1].toLowerCase(Locale.ROOT))) {
                out.add(o);
            }
        }
        return out;
    }
}