package com.advancedbank.gui;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Marks an inventory as a LG-Bank menu and stores the server-side action bound to each slot. */
public final class BankHolder implements InventoryHolder {

    public enum Menu { CREATE, MAIN, DEPOSIT, WITHDRAW, TRANSFER, TRANSFER_CONFIRM, HISTORY, INFO }

    private final Menu menu;
    private final UUID viewer;
    private final Map<Integer, String> actions = new HashMap<>();
    private Inventory inventory;

    public BankHolder(Menu menu, UUID viewer) {
        this.menu = menu;
        this.viewer = viewer;
    }

    public Menu menu() { return menu; }
    public UUID viewer() { return viewer; }
    public void setInventory(Inventory inventory) { this.inventory = inventory; }
    public void setAction(int slot, String action) { actions.put(slot, action); }
    public String action(int slot) { return actions.get(slot); }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}