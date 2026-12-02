package com.advancedbank.command;

import com.advancedbank.LGBankPlugin;
import com.advancedbank.config.ConfigManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;

/** /bank - opens the account creation menu or the main bank menu. */
public final class BankCommand implements TabExecutor {

    private final LGBankPlugin plugin;

    public BankCommand(LGBankPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        ConfigManager cfg = plugin.cfg();
        if (!(sender instanceof Player p)) {
            cfg.send(sender, "players-only");
            return true;
        }
        boolean admin = p.hasPermission(cfg.perm("admin"));
        if (!p.hasPermission(cfg.perm("use")) && !admin) {
            cfg.send(p, "no-permission");
            return true;
        }
        if (args.length >= 1 && (args[0].equalsIgnoreCase("cashier") || args[0].equalsIgnoreCase("casher")
                || args[0].equalsIgnoreCase("nearest"))) {
            // Works even while the /bank command is blocked, because that is exactly when players need a cashier.
            plugin.npcs().tellNearest(p);
            return true;
        }
        if (plugin.bank().isCommandBlocked() && !(admin && cfg.adminBypass())) {
            cfg.send(p, "command-disabled");
            return true;
        }
        plugin.gui().openBank(p);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1 && "cashier".startsWith(args[0].toLowerCase())) {
            return List.of("cashier");
        }
        return List.of();
    }
}