package id.westoria;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class Westoria extends JavaPlugin implements Listener {

    private final Map<UUID, Integer> usage = new HashMap<>();
    private File dataFile;
    private long lastReset = 0L;
    private boolean dirty = false;

    private int maxStack;
    private int maxUses;
    private int resetHour;
    private ZoneId zone;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadSettings();
        dataFile = new File(getDataFolder(), "data.yml");
        loadData();

        getServer().getPluginManager().registerEvents(this, this);

        // Cek reset harian tiap 30 detik (juga menangani server yang mati saat jam reset)
        getServer().getScheduler().runTaskTimer(this, this::checkReset, 0L, 600L);
        // Pastikan semua Totem di inventory pemain punya max stack 8
        getServer().getScheduler().runTaskTimer(this, this::scanPlayers, 20L, 10L);
        // Simpan data berkala
        getServer().getScheduler().runTaskTimer(this, () -> {
            if (dirty) saveData();
        }, 6000L, 6000L);
    }

    @Override
    public void onDisable() {
        saveData();
    }

    // ------------------------------------------------------------------
    // Settings & data
    // ------------------------------------------------------------------

    private void loadSettings() {
        maxStack = Math.max(1, Math.min(99, getConfig().getInt("max-stack-size", 8)));
        maxUses = Math.max(1, getConfig().getInt("max-uses", 8));
        resetHour = Math.max(0, Math.min(23, getConfig().getInt("reset-hour", 7)));
        try {
            zone = ZoneId.of(getConfig().getString("timezone", "Asia/Jakarta"));
        } catch (Exception ex) {
            zone = ZoneId.of("Asia/Jakarta");
        }
    }

    private void loadData() {
        usage.clear();
        if (!dataFile.exists()) return;
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(dataFile);
        lastReset = yml.getLong("last-reset", 0L);
        if (yml.isConfigurationSection("usage")) {
            for (String key : yml.getConfigurationSection("usage").getKeys(false)) {
                try {
                    usage.put(UUID.fromString(key), yml.getInt("usage." + key));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
    }

    private void saveData() {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("last-reset", lastReset);
        for (Map.Entry<UUID, Integer> e : usage.entrySet()) {
            yml.set("usage." + e.getKey(), e.getValue());
        }
        try {
            getDataFolder().mkdirs();
            yml.save(dataFile);
            dirty = false;
        } catch (IOException ex) {
            getLogger().warning("Gagal menyimpan data.yml: " + ex.getMessage());
        }
    }

    private String msg(String key) {
        return ChatColor.translateAlternateColorCodes('&',
                getConfig().getString("messages." + key, key));
    }

    private int getUses(UUID id) {
        return usage.getOrDefault(id, 0);
    }

    // ------------------------------------------------------------------
    // Reset harian jam 07:00 WIB
    // ------------------------------------------------------------------

    private void checkReset() {
        ZonedDateTime now = ZonedDateTime.now(zone);
        ZonedDateTime boundary = now.toLocalDate().atTime(resetHour, 0).atZone(zone);
        if (now.isBefore(boundary)) boundary = boundary.minusDays(1);
        long boundaryMs = boundary.toInstant().toEpochMilli();

        if (lastReset < boundaryMs) {
            boolean firstRun = lastReset == 0L;
            usage.clear();
            lastReset = boundaryMs;
            saveData();
            if (!firstRun && !Bukkit.getOnlinePlayers().isEmpty()) {
                Bukkit.broadcastMessage(msg("reset-broadcast"));
            }
        }
    }

    // ------------------------------------------------------------------
    // Limit pemakaian Totem
    // ------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH)
    public void onResurrectBlock(EntityResurrectEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        if (e.isCancelled()) return; // tidak ada Totem
        if (getUses(p.getUniqueId()) >= maxUses) {
            e.setCancelled(true);
            p.sendMessage(msg("limit-reached").replace("%max%", String.valueOf(maxUses)));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onResurrectCount(EntityResurrectEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        int used = usage.merge(p.getUniqueId(), 1, Integer::sum);
        dirty = true;
        p.sendMessage(msg("used")
                .replace("%used%", String.valueOf(used))
                .replace("%max%", String.valueOf(maxUses)));
    }

    // ------------------------------------------------------------------
    // Totem stack 8
    // ------------------------------------------------------------------

    /** @return true jika item diubah */
    private boolean normalize(ItemStack item) {
        if (item == null || item.getType() != Material.TOTEM_OF_UNDYING) return false;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return false;
        if (meta.hasMaxStackSize() && meta.getMaxStackSize() == maxStack) return false;
        meta.setMaxStackSize(maxStack);
        item.setItemMeta(meta);
        return true;
    }

    private void normalizeInventory(Inventory inv) {
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack it = inv.getItem(i);
            if (normalize(it)) inv.setItem(i, it);
        }
    }

    private void scanPlayers() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            normalizeInventory(p.getInventory());
            ItemStack cursor = p.getItemOnCursor();
            if (normalize(cursor)) p.setItemOnCursor(cursor);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        normalizeInventory(e.getPlayer().getInventory());
    }

    @EventHandler
    public void onInventoryOpen(InventoryOpenEvent e) {
        normalizeInventory(e.getInventory());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onItemSpawn(ItemSpawnEvent e) {
        Item entity = e.getEntity();
        ItemStack stack = entity.getItemStack();
        if (normalize(stack)) entity.setItemStack(stack);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPickup(EntityPickupItemEvent e) {
        Item entity = e.getItem();
        ItemStack stack = entity.getItemStack();
        if (normalize(stack)) entity.setItemStack(stack);
    }

    // ------------------------------------------------------------------
    // Command
    // ------------------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(msg("usage"));
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "reset" -> {
                if (!sender.hasPermission("westoria.admin")) {
                    sender.sendMessage(msg("no-permission"));
                    return true;
                }
                if (args.length < 2) {
                    sender.sendMessage(msg("usage"));
                    return true;
                }
                if (args[1].equalsIgnoreCase("all")) {
                    usage.clear();
                    saveData();
                    sender.sendMessage(msg("reset-all"));
                    for (Player p : Bukkit.getOnlinePlayers()) p.sendMessage(msg("reset-notify"));
                } else {
                    OfflinePlayer target = findPlayer(args[1]);
                    if (target == null) {
                        sender.sendMessage(msg("player-not-found"));
                        return true;
                    }
                    usage.remove(target.getUniqueId());
                    saveData();
                    sender.sendMessage(msg("reset-player").replace("%player%",
                            target.getName() != null ? target.getName() : args[1]));
                    if (target.isOnline()) target.getPlayer().sendMessage(msg("reset-notify"));
                }
            }
            case "check" -> {
                OfflinePlayer target;
                if (args.length >= 2) {
                    if (!sender.hasPermission("westoria.admin")) {
                        sender.sendMessage(msg("no-permission"));
                        return true;
                    }
                    target = findPlayer(args[1]);
                    if (target == null) {
                        sender.sendMessage(msg("player-not-found"));
                        return true;
                    }
                } else {
                    if (!(sender instanceof Player self)) {
                        sender.sendMessage(msg("usage"));
                        return true;
                    }
                    if (!sender.hasPermission("westoria.check")) {
                        sender.sendMessage(msg("no-permission"));
                        return true;
                    }
                    target = self;
                }
                sender.sendMessage(msg("check")
                        .replace("%player%", target.getName() != null ? target.getName() : "?")
                        .replace("%used%", String.valueOf(getUses(target.getUniqueId())))
                        .replace("%max%", String.valueOf(maxUses)));
            }
            case "reload" -> {
                if (!sender.hasPermission("westoria.admin")) {
                    sender.sendMessage(msg("no-permission"));
                    return true;
                }
                reloadConfig();
                loadSettings();
                sender.sendMessage(msg("reloaded"));
            }
            default -> sender.sendMessage(msg("usage"));
        }
        return true;
    }

    private OfflinePlayer findPlayer(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return online;
        OfflinePlayer off = Bukkit.getOfflinePlayer(name);
        return off.hasPlayedBefore() ? off : null;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            out.add("check");
            if (sender.hasPermission("westoria.admin")) {
                out.add("reset");
                out.add("reload");
            }
        } else if (args.length == 2 && sender.hasPermission("westoria.admin")
                && (args[0].equalsIgnoreCase("reset") || args[0].equalsIgnoreCase("check"))) {
            if (args[0].equalsIgnoreCase("reset")) out.add("all");
            for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
        }
        String last = args[args.length - 1].toLowerCase();
        out.removeIf(s -> !s.toLowerCase().startsWith(last));
        return out;
    }
}
