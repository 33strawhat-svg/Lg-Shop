package com.advancedbank.storage;

import com.advancedbank.LGBankPlugin;
import com.advancedbank.model.Account;
import com.advancedbank.model.Transaction;
import com.advancedbank.util.Money;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * YAML persistence. All disk writes happen on one dedicated IO thread (ordered, never on the
 * server thread) and use write-to-temp + atomic-move with a .bak copy to prevent corruption.
 */
public final class YamlStorage {

    public record Loaded(Map<UUID, Account> accounts, Map<UUID, List<Transaction>> history,
                         long lastNumber, boolean cashierBlocked, boolean commandBlocked) {
    }

    private final LGBankPlugin plugin;
    private final File dataDir;
    private final File dbDir;
    private final File logDir;
    private final ScheduledExecutorService executor;
    private final DateTimeFormatter logTime =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    public YamlStorage(LGBankPlugin plugin) {
        this.plugin = plugin;
        this.dataDir = plugin.getDataFolder();
        this.dbDir = new File(dataDir, "database");
        this.logDir = new File(dataDir, "logs");
        dbDir.mkdirs();
        logDir.mkdirs();
        this.executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "LGBank-IO");
            t.setDaemon(true);
            return t;
        });
    }

    public ScheduledExecutorService executor() { return executor; }
    public File accountsFile() { return new File(dbDir, "accounts.yml"); }
    public File transactionsFile() { return new File(dbDir, "transactions.yml"); }
    public File settingsFile() { return new File(dbDir, "settings.yml"); }
    public File npcsFile() { return new File(dataDir, "npcs.yml"); }

    private static File backupFile(File f) {
        return new File(f.getParentFile(), f.getName() + ".bak");
    }

    /** Runs a task on the IO thread; falls back to the calling thread once the executor is closed. */
    public void run(Runnable task) {
        try {
            executor.execute(task);
        } catch (RejectedExecutionException ex) {
            task.run();
        }
    }

    public void shutdown() {
        executor.shutdown();
        try {
            executor.awaitTermination(15, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ reading

    /** Loads a YAML file, recovering from the backup if corrupt. Throws if neither is readable. */
    public YamlConfiguration loadYaml(File file) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        if (!file.exists()) {
            return yaml;
        }
        try {
            yaml.load(file);
            return yaml;
        } catch (IOException | InvalidConfigurationException ex) {
            plugin.getLogger().severe("Could not read " + file.getName() + ": " + ex.getMessage());
            File backup = backupFile(file);
            if (backup.exists()) {
                try {
                    YamlConfiguration recovered = new YamlConfiguration();
                    recovered.load(backup);
                    File corrupt = new File(file.getParentFile(), file.getName() + ".corrupt-" + System.currentTimeMillis());
                    Files.copy(file.toPath(), corrupt.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    plugin.getLogger().warning("Recovered " + file.getName() + " from its backup. Damaged file kept as " + corrupt.getName());
                    return recovered;
                } catch (IOException | InvalidConfigurationException ex2) {
                    plugin.getLogger().severe("The backup of " + file.getName() + " is unreadable too: " + ex2.getMessage());
                }
            }
            throw new IOException("Unreadable data file " + file.getAbsolutePath()
                    + " and no valid backup exists. The file was left untouched.");
        }
    }

    public Loaded load() throws IOException {
        Map<UUID, Account> accounts = new LinkedHashMap<>();
        YamlConfiguration a = loadYaml(accountsFile());
        ConfigurationSection accSec = a.getConfigurationSection("accounts");
        if (accSec != null) {
            for (String key : accSec.getKeys(false)) {
                ConfigurationSection s = accSec.getConfigurationSection(key);
                if (s == null) {
                    continue;
                }
                try {
                    UUID id = UUID.fromString(key);
                    String number = s.getString("number");
                    if (number == null || number.isBlank()) {
                        plugin.getLogger().warning("Skipping account " + key + ": missing account number.");
                        continue;
                    }
                    Account acc = new Account(id, s.getString("username", "unknown"), number,
                            Money.fromDouble(s.getDouble("balance")),
                            s.getLong("created", System.currentTimeMillis()));
                    acc.setTotalDeposited(Money.fromDouble(s.getDouble("total-deposited")));
                    acc.setTotalWithdrawn(Money.fromDouble(s.getDouble("total-withdrawn")));
                    accounts.put(id, acc);
                } catch (IllegalArgumentException ex) {
                    plugin.getLogger().warning("Skipping invalid account entry '" + key + "'.");
                }
            }
        }

        Map<UUID, List<Transaction>> history = new LinkedHashMap<>();
        YamlConfiguration t = loadYaml(transactionsFile());
        ConfigurationSection txSec = t.getConfigurationSection("transactions");
        if (txSec != null) {
            for (String key : txSec.getKeys(false)) {
                try {
                    UUID id = UUID.fromString(key);
                    List<Transaction> list = new ArrayList<>();
                    for (Map<?, ?> m : txSec.getMapList(key)) {
                        Transaction tx = Transaction.fromMap(m);
                        if (tx != null) {
                            list.add(tx);
                        }
                    }
                    history.put(id, list);
                } catch (IllegalArgumentException ignored) {
                    // skip invalid key
                }
            }
        }

        YamlConfiguration s = loadYaml(settingsFile());
        return new Loaded(accounts, history, s.getLong("last-account-number", 0L),
                s.getBoolean("blocked.cashier", false), s.getBoolean("blocked.command", false));
    }

    // ------------------------------------------------------------------ serialising

    public String serializeAccounts(Collection<Account> accounts) {
        YamlConfiguration y = new YamlConfiguration();
        y.createSection("accounts");
        for (Account acc : accounts) {
            String p = "accounts." + acc.getUuid() + ".";
            y.set(p + "username", acc.getUsername());
            y.set(p + "number", acc.getNumber());
            y.set(p + "balance", Money.toDouble(acc.getBalance()));
            y.set(p + "total-deposited", Money.toDouble(acc.getTotalDeposited()));
            y.set(p + "total-withdrawn", Money.toDouble(acc.getTotalWithdrawn()));
            y.set(p + "created", acc.getCreatedAt());
        }
        return y.saveToString();
    }

    public String serializeTransactions(Map<UUID, ? extends Collection<Transaction>> history) {
        YamlConfiguration y = new YamlConfiguration();
        y.createSection("transactions");
        for (Map.Entry<UUID, ? extends Collection<Transaction>> e : history.entrySet()) {
            if (e.getValue().isEmpty()) {
                continue;
            }
            List<Map<String, Object>> list = new ArrayList<>();
            for (Transaction tx : e.getValue()) {
                list.add(tx.toMap());
            }
            y.set("transactions." + e.getKey(), list);
        }
        return y.saveToString();
    }

    public String serializeSettings(long lastNumber, boolean cashierBlocked, boolean commandBlocked) {
        YamlConfiguration y = new YamlConfiguration();
        y.set("last-account-number", lastNumber);
        y.set("blocked.cashier", cashierBlocked);
        y.set("blocked.command", commandBlocked);
        return y.saveToString();
    }

    // ------------------------------------------------------------------ writing

    public void writeAll(String accounts, String transactions, String settings) throws IOException {
        writeAtomic(accountsFile(), accounts);
        writeAtomic(transactionsFile(), transactions);
        writeAtomic(settingsFile(), settings);
    }

    public void writeAtomic(File target, String content) throws IOException {
        File parent = target.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        File tmp = new File(parent, target.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (target.exists() && plugin.cfg().bool("database.backups", true)) {
            Files.copy(target.toPath(), backupFile(target).toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Appends a line to logs/admin.log (and the console). */
    public void logAdmin(String line) {
        plugin.getLogger().info("[ADMIN] " + line);
        String entry = "[" + logTime.format(Instant.now()) + "] " + line + System.lineSeparator();
        run(() -> {
            try {
                Files.writeString(new File(logDir, "admin.log").toPath(), entry, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException ex) {
                plugin.getLogger().warning("Could not write admin.log: " + ex.getMessage());
            }
        });
    }
}