package com.advancedbank;

import com.advancedbank.bank.BankService;
import com.advancedbank.command.BankAdminCommand;
import com.advancedbank.command.BankCommand;
import com.advancedbank.command.BankToggleCommand;
import com.advancedbank.config.ConfigManager;
import com.advancedbank.gui.BankListener;
import com.advancedbank.gui.GuiManager;
import com.advancedbank.npc.NpcListener;
import com.advancedbank.npc.NpcManager;
import com.advancedbank.storage.YamlStorage;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.logging.Level;

/** LG-Bank entry point: wires configuration, storage, services, GUIs, NPCs and commands together. */
public final class LGBankPlugin extends JavaPlugin {

    private ConfigManager configManager;
    private YamlStorage storage;
    private BankService bank;
    private GuiManager gui;
    private NpcManager npcs;

    @Override
    public void onEnable() {
        configManager = new ConfigManager(this);
        configManager.loadAll();
        try {
            storage = new YamlStorage(this);
            bank = new BankService(this, storage);
            bank.load();
            npcs = new NpcManager(this);
            npcs.load();
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "Could not load LG-Bank data. Disabling to protect your data.", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        gui = new GuiManager(this);

        getServer().getPluginManager().registerEvents(new BankListener(this), this);
        getServer().getPluginManager().registerEvents(new NpcListener(this), this);
        bind("bank", new BankCommand(this));
        bind("bankadmin", new BankAdminCommand(this));
        bind("bankcommand", new BankToggleCommand(this));

        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                new com.advancedbank.hook.BankPlaceholders(this).register();
                getLogger().info("PlaceholderAPI hook registered (%lgbank_...%).");
            } catch (Throwable t) {
                getLogger().log(Level.WARNING, "Could not register PlaceholderAPI expansion.", t);
            }
        }

        getServer().getScheduler().runTask(this, () -> {
            if (economy() == null) {
                getLogger().warning("No Vault economy provider found. Install an economy plugin (e.g. EssentialsX).");
            }
        });
        getServer().getScheduler().runTaskLater(this, () -> npcs.spawnAll(), 20L);
        getLogger().info("LG-Bank enabled.");
    }

    @Override
    public void onDisable() {
        if (npcs != null) {
            npcs.save();
        }
        if (bank != null) {
            bank.shutdown();
        }
        if (storage != null) {
            storage.shutdown();
        }
    }

    private void bind(String name, TabExecutor executor) {
        PluginCommand cmd = getCommand(name);
        if (cmd != null) {
            cmd.setExecutor(executor);
            cmd.setTabCompleter(executor);
        }
    }

    /** Looks the Vault economy up on demand so late-loading economy plugins still work. */
    public Economy economy() {
        RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
        return rsp == null ? null : rsp.getProvider();
    }

    public void debug(String message) {
        if (configManager != null && configManager.debug()) {
            getLogger().info("[DEBUG] " + message);
        }
    }

    public ConfigManager cfg() { return configManager; }
    public YamlStorage storage() { return storage; }
    public BankService bank() { return bank; }
    public GuiManager gui() { return gui; }
    public NpcManager npcs() { return npcs; }
}