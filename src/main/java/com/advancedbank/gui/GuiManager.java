package com.advancedbank.gui;

import com.advancedbank.LGBankPlugin;
import com.advancedbank.bank.BankService;
import com.advancedbank.bank.Result;
import com.advancedbank.config.ConfigManager;
import com.advancedbank.model.Account;
import com.advancedbank.model.Transaction;
import com.advancedbank.util.Money;
import com.advancedbank.util.Text;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/** Builds every menu and handles clicks and chat prompts. Menus are server-driven: slots map to actions we generated. */
public final class GuiManager {

    private enum PromptType { DEPOSIT, WITHDRAW, TRANSFER_ACCOUNT, TRANSFER_AMOUNT }

    private static final class Prompt {
        final PromptType type;
        BukkitTask task;

        Prompt(PromptType type) {
            this.type = type;
        }

        void cancel() {
            if (task != null) {
                task.cancel();
            }
        }
    }

    private static final class TransferSession {
        String number;
        String recipient;
        long cents;
    }

    private final LGBankPlugin plugin;
    private final ConfigManager cfg;
    private final BankService bank;
    private final Map<UUID, TransferSession> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, Prompt> prompts = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastClick = new ConcurrentHashMap<>();

    public GuiManager(LGBankPlugin plugin) {
        this.plugin = plugin;
        this.cfg = plugin.cfg();
        this.bank = plugin.bank();
    }

    // ------------------------------------------------------------------ entry points

    /** Opens the account-creation menu or the main menu depending on whether the player has an account. */
    public void openBank(Player p) {
        if (bank.getAccount(p.getUniqueId()) == null) {
            openCreate(p);
        } else {
            openMain(p);
        }
    }

    public boolean hasPrompt(UUID id) {
        return prompts.containsKey(id);
    }

    public void cleanup(UUID id) {
        sessions.remove(id);
        lastClick.remove(id);
        Prompt pr = prompts.remove(id);
        if (pr != null) {
            pr.cancel();
        }
    }

    // ------------------------------------------------------------------ menu builders

    private BankHolder newHolder(BankHolder.Menu menu, Player p, String key, String... kv) {
        String base = "menus." + key;
        int size = cfg.gui().contains(base + ".size") ? cfg.gui().getInt(base + ".size") : 27;
        size = Math.max(9, Math.min(54, (size / 9) * 9));
        BankHolder holder = new BankHolder(menu, p.getUniqueId());
        String title = cfg.gui().getString(base + ".title");
        holder.setInventory(Bukkit.createInventory(holder, size, Text.c(Text.fill(title == null ? "Bank" : title, kv))));
        return holder;
    }

    private void put(Player p, BankHolder h, String menu, String id, String action, String... kv) {
        putRaw(p, h, cfg.slot(menu, id), cfg.item(menu, id, kv), action);
    }

    private void putRaw(Player p, BankHolder h, int slot, ItemStack item, String action) {
        Inventory inv = h.getInventory();
        if (slot < 0 || slot >= inv.getSize()) {
            return;
        }
        if (item.getItemMeta() instanceof SkullMeta skull) {
            skull.setOwningPlayer(p);
            item.setItemMeta(skull);
        }
        inv.setItem(slot, item);
        if (action != null) {
            h.setAction(slot, action);
        }
    }

    private void show(Player p, BankHolder h) {
        Inventory inv = h.getInventory();
        if (!cfg.gui().contains("filler.enabled") || cfg.gui().getBoolean("filler.enabled")) {
            ItemStack filler = cfg.buildItem("filler");
            for (int i = 0; i < inv.getSize(); i++) {
                if (inv.getItem(i) == null) {
                    inv.setItem(i, filler.clone());
                }
            }
        }
        p.openInventory(inv);
        cfg.sound(p, "open");
    }

    public void openCreate(Player p) {
        String price = cfg.money(cfg.creationPriceCents());
        BankHolder h = newHolder(BankHolder.Menu.CREATE, p, "create", "price", price);
        put(p, h, "create", "info", null, "price", price);
        put(p, h, "create", "confirm", "create:confirm", "price", price);
        put(p, h, "create", "cancel", "close", "price", price);
        show(p, h);
    }

    public void openMain(Player p) {
        Account a = bank.getAccount(p.getUniqueId());
        if (a == null) {
            openCreate(p);
            return;
        }
        sessions.remove(p.getUniqueId());
        String[] kv = {"player", p.getName(), "number", a.getNumber(), "balance", cfg.money(a.getBalance()),
                "deposited", cfg.money(a.getTotalDeposited()), "withdrawn", cfg.money(a.getTotalWithdrawn())};
        BankHolder h = newHolder(BankHolder.Menu.MAIN, p, "main", kv);
        put(p, h, "main", "username", null, kv);
        put(p, h, "main", "account-number", null, kv);
        put(p, h, "main", "balance", null, kv);
        put(p, h, "main", "deposited", null, kv);
        put(p, h, "main", "withdrawn", null, kv);
        put(p, h, "main", "deposit", "menu:deposit", kv);
        put(p, h, "main", "withdraw", "menu:withdraw", kv);
        put(p, h, "main", "send", "menu:transfer", kv);
        put(p, h, "main", "history", "menu:history", kv);
        put(p, h, "main", "locate", "locate", kv);
        put(p, h, "main", "info", "menu:info", kv);
        put(p, h, "main", "close", "close", kv);
        show(p, h);
    }

    private long walletCents(Player p) {
        Economy eco = plugin.economy();
        return eco == null ? 0L : Money.floorCents(eco.getBalance(p));
    }

    public void openAmount(Player p, boolean deposit) {
        Account a = bank.getAccount(p.getUniqueId());
        if (a == null) {
            openCreate(p);
            return;
        }
        String key = deposit ? "deposit" : "withdraw";
        String[] kv = {"wallet", cfg.money(walletCents(p)), "balance", cfg.money(a.getBalance()),
                "min", cfg.money(cfg.minTxCents()), "max", cfg.money(cfg.maxTxCents())};
        BankHolder h = newHolder(deposit ? BankHolder.Menu.DEPOSIT : BankHolder.Menu.WITHDRAW, p, key, kv);
        put(p, h, key, "info", null, kv);
        put(p, h, key, "custom", key + ":custom", kv);
        put(p, h, key, "all", key + ":all", kv);
        put(p, h, key, "back", "menu:main", kv);
        for (Map<?, ?> preset : cfg.gui().getMapList("menus." + key + ".presets")) {
            Object slotObj = preset.get("slot");
            Object amountObj = preset.get("amount");
            if (!(slotObj instanceof Number) || amountObj == null) {
                continue;
            }
            OptionalLong cents = Money.parse(String.valueOf(amountObj));
            if (cents.isEmpty()) {
                continue;
            }
            ItemStack item = cfg.buildItem("menus." + key + ".preset-item", "amount", cfg.money(cents.getAsLong()));
            putRaw(p, h, ((Number) slotObj).intValue(), item, key + ":" + cents.getAsLong());
        }
        show(p, h);
    }

    private TransferSession session(UUID id) {
        return sessions.computeIfAbsent(id, k -> new TransferSession());
    }

    public void openTransfer(Player p) {
        Account a = bank.getAccount(p.getUniqueId());
        if (a == null) {
            openCreate(p);
            return;
        }
        TransferSession s = session(p.getUniqueId());
        String notSet = cfg.label("not-set");
        String[] kv = {"recipient", s.recipient == null ? notSet : s.recipient,
                "number", s.number == null ? notSet : s.number,
                "amount", s.cents > 0 ? cfg.money(s.cents) : notSet,
                "balance", cfg.money(a.getBalance())};
        BankHolder h = newHolder(BankHolder.Menu.TRANSFER, p, "transfer", kv);
        put(p, h, "transfer", "info", null, kv);
        put(p, h, "transfer", "account", "transfer:account", kv);
        put(p, h, "transfer", "amount", "transfer:amount", kv);
        put(p, h, "transfer", "continue", "transfer:continue", kv);
        put(p, h, "transfer", "back", "menu:main", kv);
        show(p, h);
    }

    private void openTransferConfirm(Player p, TransferSession s, Account from, Account to) {
        String[] kv = {"recipient", to.getUsername(), "number", to.getNumber(), "amount", cfg.money(s.cents),
                "balance", cfg.money(from.getBalance()), "after", cfg.money(Math.max(0, from.getBalance() - s.cents))};
        BankHolder h = newHolder(BankHolder.Menu.TRANSFER_CONFIRM, p, "transfer-confirm", kv);
        put(p, h, "transfer-confirm", "summary", null, kv);
        put(p, h, "transfer-confirm", "confirm", "transfer:confirm", kv);
        put(p, h, "transfer-confirm", "cancel", "transfer:cancel", kv);
        show(p, h);
    }

    public void openHistory(Player p, int page) {
        Account a = bank.getAccount(p.getUniqueId());
        if (a == null) {
            openCreate(p);
            return;
        }
        List<Integer> slots = cfg.gui().getIntegerList("menus.history.transaction-slots");
        if (slots.isEmpty()) {
            slots = List.of(11, 12, 13, 14, 15, 20, 21, 22, 23, 24);
        }
        List<Transaction> all = bank.history(p.getUniqueId());
        int perPage = cfg.perPage(slots.size());
        int shown = Math.min(all.size(), Math.min(cfg.maxHistory(), perPage * cfg.maxPages()));
        int pages = Math.max(1, (int) Math.ceil(shown / (double) perPage));
        page = Math.max(0, Math.min(page, pages - 1));

        String[] kv = {"page", String.valueOf(page + 1), "pages", String.valueOf(pages)};
        BankHolder h = newHolder(BankHolder.Menu.HISTORY, p, "history", kv);
        put(p, h, "history", "page", null, kv);
        put(p, h, "history", "back", "menu:main", kv);
        if (page > 0) {
            put(p, h, "history", "prev", "page:" + (page - 1), kv);
        } else {
            put(p, h, "history", "prev-disabled", null, kv);
        }
        if (page < pages - 1) {
            put(p, h, "history", "next", "page:" + (page + 1), kv);
        } else {
            put(p, h, "history", "next-disabled", null, kv);
        }
        int start = page * perPage;
        for (int i = start; i < Math.min(shown, start + perPage); i++) {
            Transaction t = all.get(i);
            String shortId = t.id().length() > 8 ? t.id().substring(0, 8) : t.id();
            ItemStack item = cfg.buildItem("menus.history.tx-items." + t.type().name(),
                    "type", cfg.typeName(t.type()), "amount", cfg.money(t.amount()), "date", cfg.date(t.timestamp()),
                    "sender", t.sender(), "recipient", t.recipient(), "balance", cfg.money(t.balanceAfter()), "id", shortId);
            putRaw(p, h, slots.get(i - start), item, null);
        }
        show(p, h);
    }

    public void openInfo(Player p) {
        Account a = bank.getAccount(p.getUniqueId());
        if (a == null) {
            openCreate(p);
            return;
        }
        String[] kv = {"player", a.getUsername(), "number", a.getNumber(), "balance", cfg.money(a.getBalance()),
                "deposited", cfg.money(a.getTotalDeposited()), "withdrawn", cfg.money(a.getTotalWithdrawn()),
                "created", cfg.date(a.getCreatedAt()), "count", String.valueOf(bank.history(a.getUuid()).size())};
        BankHolder h = newHolder(BankHolder.Menu.INFO, p, "info", kv);
        put(p, h, "info", "info", null, kv);
        put(p, h, "info", "back", "menu:main", kv);
        show(p, h);
    }

    // ------------------------------------------------------------------ click handling

    public void handleClick(Player p, BankHolder holder, int slot) {
        UUID id = p.getUniqueId();
        if (!holder.viewer().equals(id)) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastClick.get(id);
        if (last != null && now - last < cfg.clickCooldownMs()) {
            return;
        }
        lastClick.put(id, now);
        String action = holder.action(slot);
        if (action == null) {
            return;
        }
        cfg.sound(p, "click");
        try {
            dispatch(p, action);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "GUI action failed: " + action, ex);
            p.closeInventory();
            cfg.send(p, "internal-error");
        }
    }

    private void dispatch(Player p, String action) {
        int idx = action.indexOf(':');
        String head = idx < 0 ? action : action.substring(0, idx);
        String arg = idx < 0 ? "" : action.substring(idx + 1);
        switch (head) {
            case "close" -> p.closeInventory();
            case "locate" -> {
                p.closeInventory();
                plugin.npcs().tellNearest(p);
            }
            case "menu" -> {
                switch (arg) {
                    case "main" -> openMain(p);
                    case "deposit" -> openAmount(p, true);
                    case "withdraw" -> openAmount(p, false);
                    case "transfer" -> {
                        sessions.remove(p.getUniqueId());
                        openTransfer(p);
                    }
                    case "history" -> openHistory(p, 0);
                    case "info" -> openInfo(p);
                    default -> { }
                }
            }
            case "create" -> {
                Result r = bank.createAccount(p);
                feedback(p, r);
                if (r.success()) {
                    openMain(p);
                } else {
                    p.closeInventory();
                }
            }
            case "deposit" -> amountAction(p, true, arg);
            case "withdraw" -> amountAction(p, false, arg);
            case "transfer" -> transferAction(p, arg);
            case "page" -> {
                try {
                    openHistory(p, Integer.parseInt(arg));
                } catch (NumberFormatException ignored) {
                    // ignore malformed action
                }
            }
            default -> { }
        }
    }

    private void feedback(Player p, Result r) {
        cfg.send(p, r.key(), r.kv());
        cfg.sound(p, r.success() ? "success" : "error");
    }

    private void amountAction(Player p, boolean deposit, String arg) {
        if (arg.equals("custom")) {
            startPrompt(p, deposit ? PromptType.DEPOSIT : PromptType.WITHDRAW);
            return;
        }
        long cents;
        if (arg.equals("all")) {
            if (deposit) {
                cents = walletCents(p);
            } else {
                Account a = bank.getAccount(p.getUniqueId());
                cents = a == null ? 0L : a.getBalance();
            }
            cents = Math.min(cents, cfg.maxTxCents());
        } else {
            try {
                cents = Long.parseLong(arg);
            } catch (NumberFormatException ex) {
                return;
            }
        }
        feedback(p, deposit ? bank.deposit(p, cents) : bank.withdraw(p, cents));
        openAmount(p, deposit);
    }

    private void transferAction(Player p, String arg) {
        UUID id = p.getUniqueId();
        switch (arg) {
            case "account" -> startPrompt(p, PromptType.TRANSFER_ACCOUNT);
            case "amount" -> startPrompt(p, PromptType.TRANSFER_AMOUNT);
            case "continue" -> {
                TransferSession s = sessions.get(id);
                if (s == null || s.number == null) {
                    feedback(p, Result.fail("transfer-need-account"));
                    return;
                }
                if (s.cents <= 0) {
                    feedback(p, Result.fail("transfer-need-amount"));
                    return;
                }
                Account from = bank.getAccount(id);
                Account to = bank.findByNumber(s.number);
                if (from == null) {
                    feedback(p, Result.fail("no-account"));
                    return;
                }
                if (to == null) {
                    feedback(p, Result.fail("transfer-no-recipient"));
                    return;
                }
                if (to.getUuid().equals(id)) {
                    feedback(p, Result.fail("transfer-self"));
                    return;
                }
                Result bad = bank.checkAmount(s.cents);
                if (bad != null) {
                    feedback(p, bad);
                    return;
                }
                openTransferConfirm(p, s, from, to);
            }
            case "confirm" -> {
                TransferSession s = sessions.remove(id);
                if (s == null || s.number == null || s.cents <= 0) {
                    p.closeInventory();
                    return;
                }
                Result r = bank.transfer(p, s.number, s.cents);
                feedback(p, r);
                if (r.success()) {
                    openMain(p);
                } else {
                    p.closeInventory();
                }
            }
            case "cancel" -> {
                sessions.remove(id);
                cfg.send(p, "transfer-cancelled");
                openMain(p);
            }
            default -> { }
        }
    }

    // ------------------------------------------------------------------ chat prompts

    private void startPrompt(Player p, PromptType type) {
        UUID id = p.getUniqueId();
        Prompt old = prompts.remove(id);
        if (old != null) {
            old.cancel();
        }
        Prompt pr = new Prompt(type);
        prompts.put(id, pr);
        pr.task = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (prompts.remove(id, pr)) {
                Player online = Bukkit.getPlayer(id);
                if (online != null) {
                    cfg.send(online, "prompt-timeout");
                }
            }
        }, cfg.promptTimeoutSeconds() * 20L);
        p.closeInventory();
        String key = switch (type) {
            case DEPOSIT -> "prompt-deposit";
            case WITHDRAW -> "prompt-withdraw";
            case TRANSFER_ACCOUNT -> "prompt-account";
            case TRANSFER_AMOUNT -> "prompt-amount";
        };
        cfg.send(p, key, "cancel", cfg.cancelWord());
    }

    /** Called on the main thread with the text a player typed while a prompt was active. */
    public void handlePromptInput(Player p, String input) {
        UUID id = p.getUniqueId();
        Prompt pr = prompts.remove(id);
        if (pr == null) {
            return;
        }
        pr.cancel();
        String text = input == null ? "" : input.trim();
        if (text.equalsIgnoreCase(cfg.cancelWord())) {
            cfg.send(p, "prompt-cancelled");
            reopen(p, pr.type);
            return;
        }
        switch (pr.type) {
            case DEPOSIT, WITHDRAW -> {
                OptionalLong cents = Money.parse(text);
                if (cents.isEmpty()) {
                    feedback(p, Result.fail("invalid-amount"));
                } else if (pr.type == PromptType.DEPOSIT) {
                    feedback(p, bank.deposit(p, cents.getAsLong()));
                } else {
                    feedback(p, bank.withdraw(p, cents.getAsLong()));
                }
            }
            case TRANSFER_ACCOUNT -> {
                Account to = bank.findByNumber(text);
                if (to == null) {
                    feedback(p, Result.fail("transfer-no-recipient"));
                } else if (to.getUuid().equals(id)) {
                    feedback(p, Result.fail("transfer-self"));
                } else {
                    TransferSession s = session(id);
                    s.number = to.getNumber();
                    s.recipient = to.getUsername();
                    feedback(p, Result.ok("transfer-recipient-set", "recipient", to.getUsername(), "number", to.getNumber()));
                }
            }
            case TRANSFER_AMOUNT -> {
                OptionalLong cents = Money.parse(text);
                if (cents.isEmpty()) {
                    feedback(p, Result.fail("invalid-amount"));
                } else {
                    Result bad = bank.checkAmount(cents.getAsLong());
                    if (bad != null) {
                        feedback(p, bad);
                    } else {
                        session(id).cents = cents.getAsLong();
                        feedback(p, Result.ok("transfer-amount-set", "amount", cfg.money(cents.getAsLong())));
                    }
                }
            }
        }
        reopen(p, pr.type);
    }

    private void reopen(Player p, PromptType type) {
        switch (type) {
            case DEPOSIT -> openAmount(p, true);
            case WITHDRAW -> openAmount(p, false);
            case TRANSFER_ACCOUNT, TRANSFER_AMOUNT -> openTransfer(p);
        }
    }
}