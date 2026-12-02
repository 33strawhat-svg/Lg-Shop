package com.advancedbank.bank;

import com.advancedbank.LGBankPlugin;
import com.advancedbank.config.ConfigManager;
import com.advancedbank.gui.BankHolder;
import com.advancedbank.model.Account;
import com.advancedbank.model.Transaction;
import com.advancedbank.model.TransactionType;
import com.advancedbank.storage.YamlStorage;
import com.advancedbank.util.Money;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * All banking logic. Every state change happens inside {@code synchronized (lock)}; balances are
 * validated first and applied together so transfers are atomic. Vault calls are rolled back if the
 * bank side fails (and vice versa).
 */
public final class BankService {

    private static final Pattern NUMBER_SUFFIX = Pattern.compile("(\\d+)$");

    private final LGBankPlugin plugin;
    private final YamlStorage storage;
    private final Object lock = new Object();
    private final Map<UUID, Account> accounts = new ConcurrentHashMap<>();
    private final Map<String, UUID> numbers = new ConcurrentHashMap<>();
    private final Map<UUID, ArrayDeque<Transaction>> history = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastOperation = new ConcurrentHashMap<>();
    private final AtomicBoolean dirty = new AtomicBoolean(false);
    private long lastNumber;
    private volatile boolean cashierBlocked;
    private volatile boolean commandBlocked;
    private volatile boolean loaded;

    public BankService(LGBankPlugin plugin, YamlStorage storage) {
        this.plugin = plugin;
        this.storage = storage;
    }

    private ConfigManager cfg() {
        return plugin.cfg();
    }

    private String fmt(long cents) {
        return cfg().money(cents);
    }

    // ------------------------------------------------------------------ lifecycle

    public void load() throws IOException {
        synchronized (lock) {
            YamlStorage.Loaded data = storage.load();
            long max = data.lastNumber();
            for (Account a : data.accounts().values()) {
                accounts.put(a.getUuid(), a);
                String key = a.getNumber().toLowerCase(Locale.ROOT);
                if (numbers.putIfAbsent(key, a.getUuid()) != null) {
                    plugin.getLogger().severe("Duplicate account number " + a.getNumber() + " found in accounts.yml!");
                }
                Matcher m = NUMBER_SUFFIX.matcher(a.getNumber());
                if (m.find() && m.group(1).length() <= 18) {
                    max = Math.max(max, Long.parseLong(m.group(1)));
                }
            }
            for (Map.Entry<UUID, List<Transaction>> e : data.history().entrySet()) {
                history.put(e.getKey(), new ArrayDeque<>(e.getValue()));
            }
            lastNumber = max;
            cashierBlocked = data.cashierBlocked();
            commandBlocked = data.commandBlocked();
            loaded = true;
        }
        plugin.getLogger().info("Loaded " + accounts.size() + " bank account(s).");
    }

    /** Final synchronous save on shutdown. */
    public void shutdown() {
        if (!loaded) {
            return;
        }
        Callable<Boolean> task = this::flush;
        try {
            storage.executor().submit(task).get(20, TimeUnit.SECONDS);
        } catch (RejectedExecutionException ex) {
            flush();
        } catch (Exception ex) {
            plugin.getLogger().log(Level.SEVERE, "Final save failed", ex);
        }
    }

    /** Snapshots all state and writes it. Runs on the IO thread. */
    private boolean flush() {
        String a;
        String t;
        String s;
        synchronized (lock) {
            a = storage.serializeAccounts(accounts.values());
            t = storage.serializeTransactions(history);
            s = storage.serializeSettings(lastNumber, cashierBlocked, commandBlocked);
        }
        try {
            storage.writeAll(a, t, s);
            return true;
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "Failed to save bank data", ex);
            return false;
        }
    }

    private boolean flushSync() {
        Callable<Boolean> task = this::flush;
        try {
            return storage.executor().submit(task).get(15, TimeUnit.SECONDS);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.SEVERE, "Synchronous save failed", ex);
            return false;
        }
    }

    /** Schedules a debounced asynchronous save. */
    public void markDirty() {
        if (!loaded || !dirty.compareAndSet(false, true)) {
            return;
        }
        schedule(cfg().saveDelayTicks() * 50L);
    }

    private void schedule(long delayMs) {
        try {
            storage.executor().schedule(this::flushScheduled, delayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ex) {
            dirty.set(false);
        }
    }

    private void flushScheduled() {
        dirty.set(false);
        if (!flush()) {
            dirty.set(true);
            schedule(5000L);
        }
    }

    // ------------------------------------------------------------------ lookups

    public Account getAccount(UUID id) {
        return accounts.get(id);
    }

    public Collection<Account> allAccounts() {
        return Collections.unmodifiableCollection(accounts.values());
    }

    public int accountCount() {
        return accounts.size();
    }

    public Account findByNumber(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 64) {
            return null;
        }
        if (s.length() <= 18 && s.chars().allMatch(Character::isDigit)) {
            // Players may type just the number (e.g. "2"): match it against each account's numeric suffix.
            long wanted = Long.parseLong(s);
            for (Account a : accounts.values()) {
                Matcher m = NUMBER_SUFFIX.matcher(a.getNumber());
                if (m.find() && m.group(1).length() <= 18 && Long.parseLong(m.group(1)) == wanted) {
                    return a;
                }
            }
            return null;
        }
        UUID id = numbers.get(s.toLowerCase(Locale.ROOT));
        return id == null ? null : accounts.get(id);
    }

    public Account findByName(String name) {
        if (name == null) {
            return null;
        }
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            Account a = accounts.get(online.getUniqueId());
            if (a != null) {
                return a;
            }
        }
        for (Account a : accounts.values()) {
            if (a.getUsername().equalsIgnoreCase(name)) {
                return a;
            }
        }
        return null;
    }

    public List<Transaction> history(UUID id) {
        synchronized (lock) {
            ArrayDeque<Transaction> d = history.get(id);
            return d == null ? List.of() : new ArrayList<>(d);
        }
    }

    public void refreshName(Player p) {
        Account a = accounts.get(p.getUniqueId());
        if (a != null && !a.getUsername().equals(p.getName())) {
            a.setUsername(p.getName());
            markDirty();
        }
    }

    private String formatNumber(long n) {
        int digits = cfg().accountDigits();
        return cfg().accountPrefix() + (digits == 0 ? String.valueOf(n) : String.format("%0" + digits + "d", n));
    }

    // ------------------------------------------------------------------ toggles

    public boolean isCashierBlocked() { return cashierBlocked; }
    public boolean isCommandBlocked() { return commandBlocked; }

    public void setCashierBlocked(boolean value, String admin) {
        cashierBlocked = value;
        markDirty();
        storage.logAdmin(admin + " set cashier blocked = " + value);
    }

    public void setCommandBlocked(boolean value, String admin) {
        commandBlocked = value;
        markDirty();
        storage.logAdmin(admin + " set /bank command blocked = " + value);
    }

    // ------------------------------------------------------------------ helpers

    private boolean onCooldown(UUID id) {
        Long last = lastOperation.get(id);
        return last != null && System.currentTimeMillis() - last < cfg().txCooldownMs();
    }

    private void touch(UUID id) {
        lastOperation.put(id, System.currentTimeMillis());
    }

    /** Returns a failure Result if the amount is outside configured limits, otherwise null. */
    public Result checkAmount(long cents) {
        if (cents <= 0) {
            return Result.fail("invalid-amount");
        }
        if (cents < cfg().minTxCents()) {
            return Result.fail("below-minimum", "min", fmt(cfg().minTxCents()));
        }
        if (cents > cfg().maxTxCents()) {
            return Result.fail("above-maximum", "max", fmt(cfg().maxTxCents()));
        }
        return null;
    }

    private Transaction tx(TransactionType type, long amount, String sender, String recipient, long balanceAfter) {
        return new Transaction(UUID.randomUUID().toString(), type, amount, System.currentTimeMillis(),
                sender, recipient, balanceAfter);
    }

    /** Must be called while holding the lock. */
    private void record(UUID owner, Transaction t) {
        ArrayDeque<Transaction> d = history.computeIfAbsent(owner, k -> new ArrayDeque<>());
        d.addFirst(t);
        int max = cfg().maxHistory();
        while (d.size() > max) {
            d.removeLast();
        }
    }

    private void unrecord(UUID owner, Transaction t) {
        ArrayDeque<Transaction> d = history.get(owner);
        if (d != null) {
            d.remove(t);
        }
    }

    // ------------------------------------------------------------------ account creation

    public Result createAccount(Player p) {
        UUID id = p.getUniqueId();
        if (onCooldown(id)) {
            return Result.fail("cooldown");
        }
        Economy eco = plugin.economy();
        if (eco == null) {
            return Result.fail("economy-unavailable");
        }
        long price = cfg().creationPriceCents();
        double priceD = Money.toDouble(price);
        Account created;
        synchronized (lock) {
            if (accounts.containsKey(id)) {
                return Result.fail("already-has-account");
            }
            if (price > 0) {
                if (!eco.has(p, priceD)) {
                    return Result.fail("not-enough-money", "price", fmt(price));
                }
                EconomyResponse r = eco.withdrawPlayer(p, priceD);
                if (!r.transactionSuccess()) {
                    return Result.fail("economy-error");
                }
            }
            String number;
            long next = lastNumber;
            do {
                next++;
                number = formatNumber(next);
            } while (numbers.containsKey(number.toLowerCase(Locale.ROOT)));
            lastNumber = next;
            created = new Account(id, p.getName(), number, cfg().startingBalanceCents(), System.currentTimeMillis());
            accounts.put(id, created);
            numbers.put(number.toLowerCase(Locale.ROOT), id);
            history.put(id, new ArrayDeque<>());
        }
        // The new counter and account must hit the disk before we confirm (numbers are never reused).
        if (!flushSync()) {
            synchronized (lock) {
                accounts.remove(id);
                numbers.remove(created.getNumber().toLowerCase(Locale.ROOT));
                history.remove(id);
            }
            if (price > 0) {
                eco.depositPlayer(p, priceD);
            }
            return Result.fail("internal-error");
        }
        touch(id);
        return Result.ok("account-created", "number", created.getNumber(), "price", fmt(price));
    }

    // ------------------------------------------------------------------ deposit / withdraw

    public Result deposit(Player p, long cents) {
        UUID id = p.getUniqueId();
        Result bad = checkAmount(cents);
        if (bad != null) {
            return bad;
        }
        if (onCooldown(id)) {
            return Result.fail("cooldown");
        }
        Economy eco = plugin.economy();
        if (eco == null) {
            return Result.fail("economy-unavailable");
        }
        double amount = Money.toDouble(cents);
        synchronized (lock) {
            Account a = accounts.get(id);
            if (a == null) {
                return Result.fail("no-account");
            }
            if (a.getBalance() + cents > Money.MAX_BALANCE) {
                return Result.fail("balance-limit");
            }
            if (!eco.has(p, amount)) {
                return Result.fail("not-enough-wallet", "amount", fmt(cents));
            }
            EconomyResponse r;
            try {
                r = eco.withdrawPlayer(p, amount);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Vault withdraw failed", ex);
                return Result.fail("economy-error");
            }
            if (!r.transactionSuccess()) {
                return Result.fail("economy-error");
            }
            long oldBalance = a.getBalance();
            long oldDeposited = a.getTotalDeposited();
            try {
                a.setBalance(oldBalance + cents);
                a.setTotalDeposited(oldDeposited + cents);
                record(id, tx(TransactionType.DEPOSIT, cents, a.getUsername(), cfg().label("system"), a.getBalance()));
            } catch (RuntimeException ex) {
                a.setBalance(oldBalance);
                a.setTotalDeposited(oldDeposited);
                eco.depositPlayer(p, amount);
                plugin.getLogger().log(Level.SEVERE, "Deposit failed after Vault withdraw; refunded.", ex);
                return Result.fail("internal-error");
            }
            touch(id);
            markDirty();
            return Result.ok("deposit-success", "amount", fmt(cents), "balance", fmt(a.getBalance()));
        }
    }

    public Result withdraw(Player p, long cents) {
        UUID id = p.getUniqueId();
        Result bad = checkAmount(cents);
        if (bad != null) {
            return bad;
        }
        if (onCooldown(id)) {
            return Result.fail("cooldown");
        }
        Economy eco = plugin.economy();
        if (eco == null) {
            return Result.fail("economy-unavailable");
        }
        double amount = Money.toDouble(cents);
        synchronized (lock) {
            Account a = accounts.get(id);
            if (a == null) {
                return Result.fail("no-account");
            }
            if (a.getBalance() < cents) {
                return Result.fail("not-enough-bank", "balance", fmt(a.getBalance()));
            }
            long oldBalance = a.getBalance();
            long oldWithdrawn = a.getTotalWithdrawn();
            a.setBalance(oldBalance - cents);
            a.setTotalWithdrawn(oldWithdrawn + cents);
            boolean ok = false;
            try {
                ok = eco.depositPlayer(p, amount).transactionSuccess();
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Vault deposit failed", ex);
            }
            if (!ok) {
                a.setBalance(oldBalance);
                a.setTotalWithdrawn(oldWithdrawn);
                return Result.fail("economy-error");
            }
            record(id, tx(TransactionType.WITHDRAW, cents, cfg().label("system"), a.getUsername(), a.getBalance()));
            touch(id);
            markDirty();
            return Result.ok("withdraw-success", "amount", fmt(cents), "balance", fmt(a.getBalance()));
        }
    }

    // ------------------------------------------------------------------ transfers

    public Result transfer(Player p, String toNumber, long cents) {
        UUID id = p.getUniqueId();
        Result bad = checkAmount(cents);
        if (bad != null) {
            return bad;
        }
        if (onCooldown(id)) {
            return Result.fail("cooldown");
        }
        Account to;
        Account from;
        String recipientName;
        String recipientNumber;
        long newBalance;
        synchronized (lock) {
            from = accounts.get(id);
            if (from == null) {
                return Result.fail("no-account");
            }
            to = findByNumber(toNumber);
            if (to == null) {
                return Result.fail("transfer-no-recipient");
            }
            if (to.getUuid().equals(id)) {
                return Result.fail("transfer-self");
            }
            if (from.getBalance() < cents) {
                return Result.fail("not-enough-bank", "balance", fmt(from.getBalance()));
            }
            if (to.getBalance() + cents > Money.MAX_BALANCE) {
                return Result.fail("transfer-recipient-limit");
            }
            long fromOld = from.getBalance();
            long toOld = to.getBalance();
            Transaction out = null;
            Transaction in = null;
            try {
                from.setBalance(fromOld - cents);
                to.setBalance(toOld + cents);
                out = tx(TransactionType.TRANSFER_OUT, cents, from.getUsername(), to.getUsername(), from.getBalance());
                in = tx(TransactionType.TRANSFER_IN, cents, from.getUsername(), to.getUsername(), to.getBalance());
                record(from.getUuid(), out);
                record(to.getUuid(), in);
            } catch (RuntimeException ex) {
                from.setBalance(fromOld);
                to.setBalance(toOld);
                if (out != null) {
                    unrecord(from.getUuid(), out);
                }
                if (in != null) {
                    unrecord(to.getUuid(), in);
                }
                plugin.getLogger().log(Level.SEVERE, "Transfer failed and was rolled back.", ex);
                return Result.fail("internal-error");
            }
            touch(id);
            markDirty();
            recipientName = to.getUsername();
            recipientNumber = to.getNumber();
            newBalance = from.getBalance();
        }
        Player target = Bukkit.getPlayer(to.getUuid());
        if (target != null) {
            cfg().sendWithButton(target, "transfer-received", "amount", fmt(cents), "sender", from.getUsername(),
                    "balance", fmt(to.getBalance()));
        }
        return Result.ok("transfer-success", "amount", fmt(cents), "recipient", recipientName,
                "number", recipientNumber, "balance", fmt(newBalance));
    }

    // ------------------------------------------------------------------ admin

    public Result adminGive(String admin, Account a, long cents) {
        if (cents <= 0 || cents > Money.MAX_BALANCE) {
            return Result.fail("invalid-amount");
        }
        synchronized (lock) {
            if (!accounts.containsKey(a.getUuid())) {
                return Result.fail("target-no-account", "player", a.getUsername());
            }
            if (a.getBalance() + cents > Money.MAX_BALANCE) {
                return Result.fail("balance-limit");
            }
            a.setBalance(a.getBalance() + cents);
            record(a.getUuid(), tx(TransactionType.ADMIN_GIVE, cents, cfg().label("admin"), a.getUsername(), a.getBalance()));
        }
        markDirty();
        storage.logAdmin(admin + " gave " + fmt(cents) + " to " + a.getUsername() + " (" + a.getNumber() + ")");
        return Result.ok("admin-give-success", "player", a.getUsername(), "amount", fmt(cents), "balance", fmt(a.getBalance()));
    }

    public Result adminTake(String admin, Account a, long cents) {
        if (cents <= 0 || cents > Money.MAX_BALANCE) {
            return Result.fail("invalid-amount");
        }
        synchronized (lock) {
            if (!accounts.containsKey(a.getUuid())) {
                return Result.fail("target-no-account", "player", a.getUsername());
            }
            if (a.getBalance() < cents) {
                return Result.fail("admin-insufficient");
            }
            a.setBalance(a.getBalance() - cents);
            record(a.getUuid(), tx(TransactionType.ADMIN_TAKE, cents, a.getUsername(), cfg().label("admin"), a.getBalance()));
        }
        markDirty();
        storage.logAdmin(admin + " took " + fmt(cents) + " from " + a.getUsername() + " (" + a.getNumber() + ")");
        return Result.ok("admin-take-success", "player", a.getUsername(), "amount", fmt(cents), "balance", fmt(a.getBalance()));
    }

    public Result adminSet(String admin, Account a, long cents) {
        if (cents < 0 || cents > Money.MAX_BALANCE) {
            return Result.fail("invalid-amount");
        }
        long old;
        synchronized (lock) {
            if (!accounts.containsKey(a.getUuid())) {
                return Result.fail("target-no-account", "player", a.getUsername());
            }
            old = a.getBalance();
            a.setBalance(cents);
            record(a.getUuid(), tx(TransactionType.ADMIN_SET, cents, cfg().label("admin"), a.getUsername(), cents));
        }
        markDirty();
        storage.logAdmin(admin + " set balance of " + a.getUsername() + " (" + a.getNumber() + ") from "
                + fmt(old) + " to " + fmt(cents));
        return Result.ok("admin-set-success", "player", a.getUsername(), "balance", fmt(cents));
    }

    /** Deletes an account WITHOUT refunding it. The number counter is untouched so numbers are never reused. */
    public boolean deleteAccount(String admin, Account a) {
        long balance;
        synchronized (lock) {
            Account removed = accounts.remove(a.getUuid());
            if (removed == null) {
                return false;
            }
            numbers.remove(removed.getNumber().toLowerCase(Locale.ROOT));
            history.remove(a.getUuid());
            balance = removed.getBalance();
        }
        markDirty();
        storage.logAdmin(admin + " deleted account " + a.getNumber() + " of " + a.getUsername()
                + " (forfeited balance " + fmt(balance) + ")");
        Player p = Bukkit.getPlayer(a.getUuid());
        if (p != null && p.getOpenInventory().getTopInventory().getHolder() instanceof BankHolder) {
            p.closeInventory();
        }
        return true;
    }
}