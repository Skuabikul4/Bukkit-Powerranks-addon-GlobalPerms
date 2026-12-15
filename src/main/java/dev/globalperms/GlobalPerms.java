package dev.globalperms;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * GlobalPerms: addon para PowerRanks que concede/niega permisos a TODOS los jugadores,
 * sin depender de los rangos. Usa PermissionAttachment de Bukkit, por lo que convive con PowerRanks.
 */
public class GlobalPerms extends JavaPlugin implements Listener, TabExecutor {

    private final Map<UUID, PermissionAttachment> attachments = new HashMap<>();
    private BukkitTask syncTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Bukkit.getPluginManager().registerEvents(this, this);
        if (getCommand("globalperms") != null) {
            getCommand("globalperms").setExecutor(this);
            getCommand("globalperms").setTabCompleter(this);
        }
        startSyncTask();
        // Jugadores ya conectados (por /reload)
        Bukkit.getScheduler().runTask(this, this::applyAll);
        getLogger().info("GlobalPerms activado" + (Bukkit.getPluginManager().isPluginEnabled("PowerRanks")
                ? " (PowerRanks detectado)." : " (PowerRanks no detectado; funciona igualmente)."));
    }

    @Override
    public void onDisable() {
        if (syncTask != null) syncTask.cancel();
        for (Player p : Bukkit.getOnlinePlayers()) removeAttachment(p);
        attachments.clear();
    }

    // ---------------------------------------------------------------- aplicación de permisos

    private void startSyncTask() {
        if (syncTask != null) syncTask.cancel();
        int secs = getConfig().getInt("sync-interval-seconds", 30);
        if (secs > 0) {
            long ticks = secs * 20L;
            syncTask = Bukkit.getScheduler().runTaskTimer(this, this::applyAll, ticks, ticks);
        }
    }

    private void applyAll() {
        for (Player p : Bukkit.getOnlinePlayers()) apply(p);
    }

    private void removeAttachment(Player p) {
        PermissionAttachment old = attachments.remove(p.getUniqueId());
        if (old != null) {
            try {
                p.removeAttachment(old);
            } catch (IllegalArgumentException ignored) {
                // ya no estaba asociado
            }
        }
    }

    private void apply(Player p) {
        removeAttachment(p); // recalcula sin nuestros permisos para poder detectar los del rango

        boolean override = getConfig().getBoolean("override-ranks", false);
        PermissionAttachment att = p.addAttachment(this);
        attachments.put(p.getUniqueId(), att);

        Map<String, Boolean> toSet = new HashMap<>();
        collect(getConfig().getStringList("global-permissions"), toSet);

        // Permisos específicos del mundo (tienen prioridad sobre los globales)
        collect(getConfig().getStringList("worlds." + p.getWorld().getName()), toSet);

        for (Map.Entry<String, Boolean> e : toSet.entrySet()) {
            String node = e.getKey();
            if (!override && p.isPermissionSet(node)) continue; // el rango manda
            att.setPermission(node, e.getValue());
        }
        p.recalculatePermissions();
    }

    /** Convierte la lista de la config en nodo -> true/false (con "-" = negado y expansión de comodines). */
    private void collect(List<String> list, Map<String, Boolean> out) {
        for (String raw : list) {
            if (raw == null) continue;
            String s = raw.trim();
            if (s.isEmpty()) continue;
            boolean value = true;
            if (s.startsWith("-")) {
                value = false;
                s = s.substring(1).trim();
            }
            s = s.toLowerCase(Locale.ROOT);
            if (s.isEmpty()) continue;

            if (s.equals("*") || s.endsWith(".*")) {
                String prefix = s.equals("*") ? "" : s.substring(0, s.length() - 1); // conserva el "."
                for (Permission perm : Bukkit.getPluginManager().getPermissions()) {
                    String name = perm.getName().toLowerCase(Locale.ROOT);
                    if (name.startsWith(prefix)) out.put(name, value);
                }
            }
            out.put(s, value);
        }
    }

    // ---------------------------------------------------------------- eventos

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        apply(p);
        // PowerRanks carga sus permisos al entrar: reaplicamos un poco después
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (p.isOnline()) apply(p);
        }, 40L);
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent e) {
        apply(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        attachments.remove(e.getPlayer().getUniqueId());
    }

    // ---------------------------------------------------------------- comandos

    private String color(String s) {
        return s.replace('&', '§');
    }

    private String msg(String key) {
        return color(getConfig().getString("messages.prefix", "&8[&bGlobalPerms&8] &7")
                + getConfig().getString("messages." + key, key));
    }

    private String scope(String world) {
        return world == null ? "(global)" : "(mundo " + world + ")";
    }

    private List<String> listFor(String world) {
        return world == null
                ? getConfig().getStringList("global-permissions")
                : getConfig().getStringList("worlds." + world);
    }

    private void saveList(String world, List<String> list) {
        getConfig().set(world == null ? "global-permissions" : "worlds." + world, list);
        saveConfig();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!sender.hasPermission("globalperms.admin")) {
            sender.sendMessage(msg("no-permission"));
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage(msg("usage"));
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "add" -> {
                if (args.length < 2) { sender.sendMessage(msg("usage")); return true; }
                String perm = args[1].toLowerCase(Locale.ROOT);
                String world = args.length >= 3 ? args[2] : null;
                List<String> list = new ArrayList<>(listFor(world));
                if (list.contains(perm)) {
                    sender.sendMessage(msg("already").replace("%scope%", scope(world)));
                    return true;
                }
                list.add(perm);
                saveList(world, list);
                applyAll();
                sender.sendMessage(msg("added").replace("%perm%", perm).replace("%scope%", scope(world)));
            }
            case "remove" -> {
                if (args.length < 2) { sender.sendMessage(msg("usage")); return true; }
                String perm = args[1].toLowerCase(Locale.ROOT);
                String world = args.length >= 3 ? args[2] : null;
                List<String> list = new ArrayList<>(listFor(world));
                if (!list.remove(perm)) {
                    sender.sendMessage(msg("not-found").replace("%scope%", scope(world)));
                    return true;
                }
                saveList(world, list);
                applyAll();
                sender.sendMessage(msg("removed").replace("%perm%", perm).replace("%scope%", scope(world)));
            }
            case "list" -> {
                String world = args.length >= 2 ? args[1] : null;
                List<String> list = listFor(world);
                sender.sendMessage(color("&8[&bGlobalPerms&8] &7Permisos " + scope(world) + ":"));
                if (list.isEmpty()) {
                    sender.sendMessage(color(getConfig().getString("messages.empty", "&7(vacío)")));
                } else {
                    for (String s : list) {
                        sender.sendMessage(color((s.startsWith("-") ? " &c- &f" : " &a+ &f") + s.replaceFirst("^-", "")));
                    }
                }
            }
            case "reload" -> {
                reloadConfig();
                startSyncTask();
                applyAll();
                sender.sendMessage(msg("reloaded"));
            }
            default -> sender.sendMessage(msg("usage"));
        }
        return true;
    }

    /**
     * Todos los permisos conocidos del servidor (registrados por plugins y los de sus comandos),
     * más comodines por nivel (a.*, a.b.*) y "*". Se usa para el autocompletado de /gp add.
     */
    private java.util.SortedSet<String> knownPermissions() {
        java.util.SortedSet<String> out = new java.util.TreeSet<>();
        for (Permission perm : Bukkit.getPluginManager().getPermissions()) {
            out.add(perm.getName().toLowerCase(Locale.ROOT));
        }
        try {
            for (Command c : Bukkit.getCommandMap().getKnownCommands().values()) {
                String p = c.getPermission();
                if (p == null || p.isBlank()) continue;
                for (String part : p.split(";")) {
                    if (!part.isBlank()) out.add(part.trim().toLowerCase(Locale.ROOT));
                }
            }
        } catch (Throwable ignored) {
            // si el mapa de comandos no está disponible, nos quedamos con los permisos registrados
        }
        java.util.Set<String> wildcards = new java.util.HashSet<>();
        for (String node : out) {
            int idx = node.indexOf('.');
            while (idx > 0) {
                wildcards.add(node.substring(0, idx + 1) + "*");
                idx = node.indexOf('.', idx + 1);
            }
        }
        out.addAll(wildcards);
        out.add("*");
        return out;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (!sender.hasPermission("globalperms.admin")) return List.of();
        if (args.length == 1) {
            return List.of("add", "remove", "list", "reload").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toList());
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2 && sub.equals("add")) {
            String typed = args[1].toLowerCase(Locale.ROOT);
            boolean negated = typed.startsWith("-");
            String prefix = negated ? typed.substring(1) : typed;
            return knownPermissions().stream()
                    .filter(s -> s.startsWith(prefix))
                    .limit(500)
                    .map(s -> negated ? "-" + s : s)
                    .collect(Collectors.toList());
        }
        if (args.length == 2 && sub.equals("remove")) {
            return getConfig().getStringList("global-permissions").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toList());
        }
        boolean worldArg = (args.length == 3 && (sub.equals("add") || sub.equals("remove")))
                || (args.length == 2 && sub.equals("list"));
        if (worldArg) {
            return Bukkit.getWorlds().stream().map(w -> w.getName())
                    .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(args[args.length - 1].toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toList());
        }
        return List.of();
    }
}
