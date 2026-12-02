package com.advancedbank.npc;

import com.advancedbank.LGBankPlugin;
import com.advancedbank.config.ConfigManager;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Opens the bank GUI when a cashier is clicked and keeps cashiers invulnerable. */
public final class NpcListener implements Listener {

    private final LGBankPlugin plugin;
    private final Map<UUID, Long> lastUse = new ConcurrentHashMap<>();

    public NpcListener(LGBankPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEntityEvent e) {
        Entity clicked = e.getRightClicked();
        if (plugin.npcs().npcId(clicked) == null) {
            return;
        }
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player p = e.getPlayer();
        long now = System.currentTimeMillis();
        Long last = lastUse.put(p.getUniqueId(), now);
        if (last != null && now - last < 400) {
            return;
        }
        ConfigManager cfg = plugin.cfg();
        boolean admin = p.hasPermission(cfg.perm("admin"));
        if (plugin.bank().isCashierBlocked() && !(admin && cfg.adminBypass())) {
            cfg.send(p, "cashier-disabled");
            return;
        }
        if (!p.hasPermission(cfg.perm("cashier")) && !admin) {
            cfg.send(p, "no-permission");
            return;
        }
        plugin.gui().openBank(p);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDamage(EntityDamageEvent e) {
        if (plugin.npcs().npcId(e.getEntity()) != null) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent e) {
        plugin.npcs().handleEntitiesLoad(e.getEntities());
    }
}