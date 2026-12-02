package com.advancedbank.config;

import com.advancedbank.LGBankPlugin;
import com.advancedbank.model.TransactionType;
import com.advancedbank.util.Money;
import com.advancedbank.util.Text;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Loads config.yml, messages.yml and gui.yml (with jar defaults as fallback) and exposes typed accessors. */
public final class ConfigManager {

    private final LGBankPlugin plugin;
    private volatile YamlConfiguration config = new YamlConfiguration();
    private volatile YamlConfiguration messages = new YamlConfiguration();
    private volatile YamlConfiguration gui = new YamlConfiguration();
    private volatile DateTimeFormatter dateFormat =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    public ConfigManager(LGBankPlugin plugin) {
        this.plugin = plugin;
    }

    public void loadAll() {
        config = load("config.yml");
        messages = load("messages.yml");
        gui = load("gui.yml");
        ZoneId zone = ZoneId.systemDefault();
        String tz = str(config, "timezone", "system");
        if (!tz.equalsIgnoreCase("system")) {
            try {
                zone = ZoneId.of(tz);
            } catch (Exception ex) {
                plugin.getLogger().warning("Invalid timezone '" + tz + "', using the system default.");
            }
        }
        try {
            dateFormat = DateTimeFormatter.ofPattern(str(config, "date-format", "yyyy-MM-dd HH:mm:ss")).withZone(zone);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("Invalid date-format, using the default.");
            dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zone);
        }
    }

    private YamlConfiguration load(String name) {
        File file = new File(plugin.getDataFolder(), name);
        if (!file.exists()) {
            plugin.saveResource(name, false);
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        try (InputStream in = plugin.getResource(name)) {
            if (in != null) {
                yaml.setDefaults(YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8)));
            }
        } catch (IOException ignored) {
            // defaults are optional
        }
        return yaml;
    }

    // ------------------------------------------------------------------ typed helpers

    private static String str(YamlConfiguration y, String path, String def) {
        String v = y.getString(path);
        return v == null ? def : v;
    }

    private static int num(YamlConfiguration y, String path, int def) {
        return y.contains(path) ? y.getInt(path) : def;
    }

    private static double dbl(YamlConfiguration y, String path, double def) {
        return y.contains(path) ? y.getDouble(path) : def;
    }

    private static boolean bool(YamlConfiguration y, String path, boolean def) {
        return y.contains(path) ? y.getBoolean(path) : def;
    }

    public YamlConfiguration config() { return config; }
    public YamlConfiguration gui() { return gui; }

    public boolean debug() { return bool(config, "debug", false); }
    public String string(String path, String def) { return str(config, path, def); }
    public boolean bool(String path, boolean def) { return bool(config, path, def); }
    public List<String> stringList(String path) { return config.getStringList(path); }

    public long creationPriceCents() { return Money.fromDouble(dbl(config, "account.creation-price", 5000)); }
    public long startingBalanceCents() { return Money.fromDouble(dbl(config, "account.starting-balance", 0)); }
    public long minTxCents() { return Math.max(1L, Money.fromDouble(dbl(config, "limits.min-transaction", 1))); }

    public long maxTxCents() {
        long v = Money.fromDouble(dbl(config, "limits.max-transaction", 1_000_000_000));
        return v <= 0 ? Money.MAX_BALANCE : v;
    }

    public long txCooldownMs() { return Math.max(0, num(config, "limits.cooldown-ms", 750)); }
    public int maxHistory() { return Math.max(1, Math.min(500, num(config, "history.max-transactions", 30))); }
    public int perPage(int slots) { return Math.max(1, Math.min(slots, num(config, "history.per-page", 10))); }
    public int maxPages() { return Math.max(1, num(config, "history.max-pages", 3)); }
    public String accountPrefix() { return str(config, "account.number.prefix", "LG-service-"); }
    public int accountDigits() { return Math.max(0, Math.min(12, num(config, "account.number.digits", 0))); }
    public int saveDelayTicks() { return Math.max(1, num(config, "database.save-delay-ticks", 40)); }
    public long clickCooldownMs() { return Math.max(0, num(config, "gui.click-cooldown-ms", 200)); }
    public int promptTimeoutSeconds() { return Math.max(5, num(config, "gui.prompt-timeout-seconds", 30)); }
    public String cancelWord() { return str(config, "gui.prompt-cancel-word", "cancel"); }
    public boolean adminBypass() { return bool(config, "permissions.admin-bypass-blocks", true); }
    public String perm(String key) { return str(config, "permissions." + key, "lgbank." + key); }
    public String label(String key) { return str(config, "labels." + key, key); }
    public String typeName(TransactionType t) { return str(config, "labels.types." + t.name(), t.name()); }

    // ------------------------------------------------------------------ formatting

    public String money(long cents) {
        int decimals = Math.max(0, Math.min(2, num(config, "currency.decimals", 2)));
        String flag = bool(config, "currency.use-grouping", true) ? "," : "";
        String number = String.format(Locale.US, "%" + flag + "." + decimals + "f", BigDecimal.valueOf(cents, 2));
        return str(config, "currency.format", "${amount}").replace("{amount}", number);
    }

    public String date(long millis) {
        return dateFormat.format(Instant.ofEpochMilli(millis));
    }

    // ------------------------------------------------------------------ messages

    public String raw(String key) {
        String v = messages.getString("messages." + key);
        return v == null ? "&cMissing message: " + key : v;
    }

    public String prefix() {
        return str(messages, "prefix", "");
    }

    public Component msg(String key, String... kv) {
        return Text.c(prefix() + Text.fill(raw(key), kv));
    }

    public void send(CommandSender to, String key, String... kv) {
        to.sendMessage(msg(key, kv));
    }

    /** Sends a message followed by a clickable [Open Bank] button that runs /bank. */
    public void sendWithButton(CommandSender to, String key, String... kv) {
        Component button = Text.c(raw("open-button"))
                .clickEvent(ClickEvent.runCommand("/bank"))
                .hoverEvent(HoverEvent.showText(Text.c(raw("open-button-hover"))));
        to.sendMessage(msg(key, kv).append(button));
    }

    public List<String> messageList(String key) {
        return messages.getStringList("messages." + key);
    }

    public void sendRaw(CommandSender to, String key, String... kv) {
        to.sendMessage(Text.c(Text.fill(raw(key), kv)));
    }

    public void sendList(CommandSender to, String key, String... kv) {
        for (String line : messages.getStringList("messages." + key)) {
            to.sendMessage(Text.c(Text.fill(line, kv)));
        }
    }

    // ------------------------------------------------------------------ sounds

    public void sound(Player p, String key) {
        if (!bool(config, "sounds.enabled", true)) {
            return;
        }
        String base = "sounds." + key;
        String sound = config.getString(base + ".sound");
        if (sound == null || sound.isBlank() || sound.equalsIgnoreCase("none")) {
            return;
        }
        p.playSound(p.getLocation(), sound.toLowerCase(Locale.ROOT),
                (float) dbl(config, base + ".volume", 1.0), (float) dbl(config, base + ".pitch", 1.0));
    }

    // ------------------------------------------------------------------ GUI items

    public int slot(String menu, String id) {
        return num(gui, "menus." + menu + ".items." + id + ".slot", -1);
    }

    public ItemStack item(String menu, String id, String... kv) {
        return buildItem("menus." + menu + ".items." + id, kv);
    }

    public ItemStack buildItem(String path, String... kv) {
        String materialName = gui.getString(path + ".material");
        Material material = materialName == null ? null : Material.matchMaterial(materialName);
        if (material == null || !material.isItem() || material.isAir()) {
            material = Material.BARRIER;
        }
        ItemStack stack = new ItemStack(material, Math.max(1, Math.min(64, num(gui, path + ".amount", 1))));
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        String name = gui.getString(path + ".name");
        if (name != null) {
            meta.displayName(Text.item(Text.fill(name, kv)));
        }
        List<String> lore = gui.getStringList(path + ".lore");
        if (!lore.isEmpty()) {
            List<Component> out = new ArrayList<>();
            for (String line : lore) {
                out.add(Text.item(Text.fill(line, kv)));
            }
            meta.lore(out);
        }
        if (bool(gui, path + ".glow", false)) {
            meta.setEnchantmentGlintOverride(true);
        }
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
        stack.setItemMeta(meta);
        return stack;
    }
}