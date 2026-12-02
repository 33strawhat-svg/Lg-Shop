package com.advancedbank.command;

import com.advancedbank.LGBankPlugin;
import com.advancedbank.bank.BankService;
import com.advancedbank.bank.Result;
import com.advancedbank.config.ConfigManager;
import com.advancedbank.model.Account;
import com.advancedbank.model.CashierNpc;
import com.advancedbank.model.Transaction;
import com.advancedbank.npc.NpcManager;
import com.advancedbank.util.Money;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;

/** /bankadmin - full administrative command set. */
public final class BankAdminCommand implements TabExecutor {

    private record PendingDelete(UUID target, long expires) {
    }

    private final LGBankPlugin plugin;
    private final Map<String, PendingDelete> pending = new HashMap<>();

    public BankAdminCommand(LGBankPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        ConfigManager cfg = plugin.cfg();
        if (!sender.hasPermission(cfg.perm("admin"))) {
            cfg.send(sender, "no-permission");
            return true;
        }
        if (args.length == 0) {
            cfg.sendList(sender, "admin-help");
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "give", "take", "set" -> balance(sender, sub, args);
            case "info" -> info(sender, args);
            case "delete" -> delete(sender, label, args);
            case "reload" -> {
                cfg.loadAll();
                plugin.npcs().refreshAll();
                plugin.storage().logAdmin(sender.getName() + " reloaded the configuration");
                cfg.send(sender, "reload-success");
            }
            case "spawn" -> spawn(sender, args);
            case "casher", "cashier" -> casher(sender, args);
            default -> cfg.sendList(sender, "admin-help");
        }
        return true;
    }

    private void balance(CommandSender sender, String sub, String[] args) {
        ConfigManager cfg = plugin.cfg();
        BankService bank = plugin.bank();
        if (args.length < 3) {
            cfg.send(sender, "admin-usage-" + sub);
            return;
        }
        Account a = bank.findByName(args[1]);
        if (a == null) {
            cfg.send(sender, "target-no-account", "player", args[1]);
            return;
        }
        OptionalLong amount = Money.parse(args[2], sub.equals("set"));
        if (amount.isEmpty()) {
            cfg.send(sender, "invalid-amount");
            return;
        }
        String who = sender.getName();
        Result r = switch (sub) {
            case "give" -> bank.adminGive(who, a, amount.getAsLong());
            case "take" -> bank.adminTake(who, a, amount.getAsLong());
            default -> bank.adminSet(who, a, amount.getAsLong());
        };
        cfg.send(sender, r.key(), r.kv());
    }

    private void info(CommandSender sender, String[] args) {
        ConfigManager cfg = plugin.cfg();
        if (args.length < 2) {
            cfg.send(sender, "admin-usage-info");
            return;
        }
        Account a = plugin.bank().findByName(args[1]);
        if (a == null) {
            cfg.send(sender, "target-no-account", "player", args[1]);
            return;
        }
        cfg.sendList(sender, "admin-info", "player", a.getUsername(), "number", a.getNumber(),
                "balance", cfg.money(a.getBalance()), "deposited", cfg.money(a.getTotalDeposited()),
                "withdrawn", cfg.money(a.getTotalWithdrawn()), "created", cfg.date(a.getCreatedAt()));
        List<Transaction> recent = plugin.bank().history(a.getUuid());
        if (recent.isEmpty()) {
            cfg.sendRaw(sender, "admin-info-no-tx");
        }
        for (int i = 0; i < Math.min(5, recent.size()); i++) {
            Transaction t = recent.get(i);
            cfg.sendRaw(sender, "admin-info-tx", "date", cfg.date(t.timestamp()), "type", cfg.typeName(t.type()),
                    "amount", cfg.money(t.amount()), "sender", t.sender(), "recipient", t.recipient());
        }
    }

    private void delete(CommandSender sender, String label, String[] args) {
        ConfigManager cfg = plugin.cfg();
        if (args.length < 2) {
            cfg.send(sender, "admin-usage-delete");
            return;
        }
        Account a = plugin.bank().findByName(args[1]);
        if (a == null) {
            cfg.send(sender, "target-no-account", "player", args[1]);
            return;
        }
        String who = sender.getName();
        if (args.length >= 3 && args[2].equalsIgnoreCase("confirm")) {
            PendingDelete pd = pending.remove(who);
            if (pd == null || !pd.target().equals(a.getUuid()) || System.currentTimeMillis() > pd.expires()) {
                cfg.send(sender, "delete-no-pending");
                return;
            }
            if (plugin.bank().deleteAccount(who, a)) {
                cfg.send(sender, "delete-success", "player", a.getUsername());
            } else {
                cfg.send(sender, "target-no-account", "player", args[1]);
            }
            return;
        }
        pending.put(who, new PendingDelete(a.getUuid(), System.currentTimeMillis() + 30_000L));
        cfg.send(sender, "delete-confirm", "player", a.getUsername(), "number", a.getNumber(),
                "balance", cfg.money(a.getBalance()));
    }

    private void spawn(CommandSender sender, String[] args) {
        ConfigManager cfg = plugin.cfg();
        if (!(sender instanceof Player p)) {
            cfg.send(sender, "players-only");
            return;
        }
        if (args.length < 2 || !(args[1].equalsIgnoreCase("casher") || args[1].equalsIgnoreCase("cashier"))) {
            cfg.send(sender, "admin-usage-spawn");
            return;
        }
        String id = args.length >= 3 ? args[2].toLowerCase(Locale.ROOT) : null;
        Result r = plugin.npcs().spawn(p.getLocation(), id);
        cfg.send(sender, r.key(), r.kv());
        if (r.success()) {
            plugin.storage().logAdmin(sender.getName() + " spawned cashier NPC");
        }
    }

    private void casher(CommandSender sender, String[] args) {
        ConfigManager cfg = plugin.cfg();
        NpcManager npcs = plugin.npcs();
        if (args.length < 2) {
            cfg.send(sender, "admin-usage-casher");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "list" -> {
                if (npcs.list().isEmpty()) {
                    cfg.send(sender, "npc-list-empty");
                }
                for (CashierNpc n : npcs.list()) {
                    cfg.sendRaw(sender, "npc-list-line", "id", n.id, "name", n.name, "skin", n.skin, "world", n.world,
                            "x", String.format(Locale.US, "%.1f", n.x), "y", String.format(Locale.US, "%.1f", n.y),
                            "z", String.format(Locale.US, "%.1f", n.z));
                }
            }
            case "skin" -> {
                if (args.length < 4) {
                    cfg.send(sender, "admin-usage-casher");
                    return;
                }
                Result r = npcs.setSkin(args[2].toLowerCase(Locale.ROOT), args[3]);
                cfg.send(sender, r.key(), r.kv());
                plugin.storage().logAdmin(sender.getName() + " changed skin of cashier " + args[2] + " to " + args[3]);
            }
            case "name" -> {
                if (args.length < 4) {
                    cfg.send(sender, "admin-usage-casher");
                    return;
                }
                String name = String.join(" ", Arrays.copyOfRange(args, 3, args.length));
                Result r = npcs.rename(args[2].toLowerCase(Locale.ROOT), name);
                cfg.send(sender, r.key(), r.kv());
            }
            case "remove" -> {
                if (args.length < 3) {
                    cfg.send(sender, "admin-usage-casher");
                    return;
                }
                Result r = npcs.remove(args[2].toLowerCase(Locale.ROOT));
                cfg.send(sender, r.key(), r.kv());
                if (r.success()) {
                    plugin.storage().logAdmin(sender.getName() + " removed cashier " + args[2]);
                }
            }
            default -> cfg.send(sender, "admin-usage-casher");
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> options = new ArrayList<>();
        if (!sender.hasPermission(plugin.cfg().perm("admin"))) {
            return options;
        }
        String sub = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        if (args.length == 1) {
            options.addAll(List.of("give", "take", "set", "info", "delete", "reload", "spawn", "casher"));
        } else if (args.length == 2) {
            switch (sub) {
                case "give", "take", "set", "info", "delete" ->
                        plugin.bank().allAccounts().forEach(a -> options.add(a.getUsername()));
                case "spawn" -> options.add("casher");
                case "casher", "cashier" -> options.addAll(List.of("skin", "remove", "name", "list"));
                default -> { }
            }
        } else if (args.length == 3) {
            switch (sub) {
                case "give", "take", "set" -> options.addAll(List.of("100", "1000", "10000"));
                case "delete" -> options.add("confirm");
                case "casher", "cashier" -> plugin.npcs().list().forEach(n -> options.add(n.id));
                default -> { }
            }
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        options.removeIf(o -> !o.toLowerCase(Locale.ROOT).startsWith(prefix));
        return options;
    }
}