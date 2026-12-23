package net.civmc.government;

import static net.civmc.government.Msg.esc;

import com.devotedmc.ExilePearl.ExilePearlPlugin;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/**
 * Prisons, their cells, and the people held in them.
 *
 * <p>A warden creates a named prison and sets its release point, then marks cells in it with the prison wand. Each
 * prisoner is released at their own prison's release point. Detainees (held before trial) are released automatically
 * when the nation's detention limit runs out without a trial in session. Sentences count online time ("active") or
 * real time ("any"). Prisoners cannot leave the cell, build or use blocks. Pearled players are left to ExilePearl.
 */
final class Prisons implements Listener {

    private static final int MAX_CELL_VOLUME = 8_000;
    private static final int TICK_SECONDS = 20;

    static final class Prison {
        int id;
        int nationId;
        String name;
        Location release;
    }

    static final class Cell {
        int id;
        int nationId;
        int prisonId;
        String name;
        String world;
        int x1, y1, z1, x2, y2, z2;

        boolean contains(Location l) {
            return l.getWorld() != null && l.getWorld().getName().equals(world)
                && l.getBlockX() >= x1 && l.getBlockX() <= x2 && l.getBlockY() >= y1 && l.getBlockY() <= y2
                && l.getBlockZ() >= z1 && l.getBlockZ() <= z2;
        }

        Location inside() {
            World w = Bukkit.getWorld(world);
            if (w == null) {
                return null;
            }
            int cx = (x1 + x2) / 2;
            int cz = (z1 + z2) / 2;
            for (int y = y1; y < y2; y++) {
                Block feet = w.getBlockAt(cx, y, cz);
                if (feet.isPassable() && feet.getRelative(0, 1, 0).isPassable() && !feet.getRelative(0, -1, 0).isPassable()) {
                    return feet.getLocation().add(0.5, 0, 0.5);
                }
            }
            return new Location(w, cx + 0.5, y1 + 1, cz + 0.5);
        }
    }

    static final class Confinement {
        int id;
        int nationId;
        Integer caseId;
        UUID prisoner;
        int cellId;
        String kind;
        String mode;
        long required;
        long served;
        long startedMs;
    }

    private final GovernmentPlugin plugin;
    private final NamespacedKey wandKey;
    private final Map<Integer, Prison> prisons = new HashMap<>();
    private final Map<Integer, Cell> cells = new HashMap<>();
    private final Map<UUID, Confinement> confined = new ConcurrentHashMap<>();
    private final Set<UUID> pendingReleaseTeleport = new HashSet<>();
    private final Set<Integer> warned = new HashSet<>();
    private final Map<UUID, Location[]> selections = new HashMap<>();
    /** "nation:player" -> when they were last released from detention by that nation. */
    private final Map<String, Long> lastDetentionRelease = new HashMap<>();

    Prisons(GovernmentPlugin plugin) {
        this.plugin = plugin;
        this.wandKey = new NamespacedKey(plugin, "prison_wand");
    }

    Location[] selection(UUID player) {
        return selections.get(player);
    }

    void load(Connection c) throws SQLException {
        prisons.clear();
        cells.clear();
        confined.clear();
        pendingReleaseTeleport.clear();
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_prisons")) {
            Prison p = new Prison();
            p.id = Db.i(r, "id");
            p.nationId = Db.i(r, "nation_id");
            p.name = Db.s(r, "name");
            World w = Db.s(r, "world") == null ? null : Bukkit.getWorld(Db.s(r, "world"));
            if (w != null) {
                p.release = new Location(w, ((Number) r.get("x")).doubleValue(), ((Number) r.get("y")).doubleValue(), ((Number) r.get("z")).doubleValue());
            }
            prisons.put(p.id, p);
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_cells")) {
            Cell cell = new Cell();
            cell.id = Db.i(r, "id");
            cell.nationId = Db.i(r, "nation_id");
            cell.prisonId = Db.i(r, "prison_id");
            cell.name = Db.s(r, "name");
            cell.world = Db.s(r, "world");
            cell.x1 = Db.i(r, "x1");
            cell.y1 = Db.i(r, "y1");
            cell.z1 = Db.i(r, "z1");
            cell.x2 = Db.i(r, "x2");
            cell.y2 = Db.i(r, "y2");
            cell.z2 = Db.i(r, "z2");
            cells.put(cell.id, cell);
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_confinements WHERE status='active'")) {
            confined.put(Db.u(r, "prisoner"), fromRow(r));
        }
        lastDetentionRelease.clear();
        for (Map<String, Object> r : Db.rows(c, "SELECT nation_id, prisoner, MAX(released) released FROM gov_confinements WHERE kind IN ('detention','pow') AND released > NOW() - INTERVAL 7 DAY GROUP BY nation_id, prisoner")) {
            lastDetentionRelease.put(Db.i(r, "nation_id") + ":" + Db.s(r, "prisoner"), Db.t(r, "released").getTime());
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT prisoner FROM gov_confinements WHERE needs_release_tp=TRUE")) {
            pendingReleaseTeleport.add(Db.u(r, "prisoner"));
        }
    }

    private static Confinement fromRow(Map<String, Object> r) {
        Confinement conf = new Confinement();
        conf.id = Db.i(r, "id");
        conf.nationId = Db.i(r, "nation_id");
        conf.caseId = r.get("case_id") == null ? null : Db.i(r, "case_id");
        conf.prisoner = Db.u(r, "prisoner");
        conf.cellId = Db.i(r, "cell_id");
        conf.kind = Db.s(r, "kind");
        conf.mode = Db.s(r, "mode");
        conf.required = Db.l(r, "seconds_required");
        conf.served = Db.l(r, "seconds_served");
        conf.startedMs = Db.t(r, "started").getTime();
        return conf;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, TICK_SECONDS * 20L, TICK_SECONDS * 20L);
    }

    // ------------------------------------------------------------------ API

    Cell byId(Nation n, int id) {
        Cell cell = cells.get(id);
        return cell != null && cell.nationId == n.id ? cell : null;
    }

    Cell cell(Nation n, String name) {
        if (name == null) {
            return null;
        }
        for (Cell cell : cells.values()) {
            if (cell.nationId == n.id && cell.name.equalsIgnoreCase(name)) {
                return cell;
            }
        }
        return null;
    }

    Cell cellAt(Nation n, Location l) {
        for (Cell cell : cells.values()) {
            if (cell.nationId == n.id && cell.contains(l)) {
                return cell;
            }
        }
        return null;
    }

    private Prison prison(Nation n, String name) {
        for (Prison p : prisons.values()) {
            if (p.nationId == n.id && p.name.equalsIgnoreCase(name)) {
                return p;
            }
        }
        return null;
    }

    int count(Nation n) {
        return (int) confined.values().stream().filter(c -> c.nationId == n.id).count();
    }

    Confinement confinementOf(UUID player) {
        return player == null ? null : confined.get(player);
    }

    boolean isConfined(UUID player) {
        return confined.containsKey(player);
    }

    /** Puts someone in a cell. kind = sentence (timed) or detention (held for trial). */
    void confine(Nation n, Integer caseId, UUID prisoner, Cell cell, long seconds, String mode, String requestedKind, UUID actor) {
        Confinement held = confined.get(prisoner);
        if (held != null && held.nationId != n.id) {
            // Another nation has them. Taking a prisoner out of someone else's custody needs extradition.
            Nation holder = plugin.nations().get(held.nationId);
            String who = holder == null ? "another nation" : holder.group;
            if (actor != null) {
                plugin.notices().player(actor, n, "<red>" + esc(Msg.name(prisoner)) + " is in the custody of " + esc(who)
                    + ".</red> Request their extradition; " + esc(n.group) + " cannot take them from another nation's cell.", true);
            }
            plugin.db().exec(c -> Db.log(c, n.id, "CUSTODY_CONFLICT", actor, prisoner, Msg.name(prisoner) + " could not be confined: held by " + who));
            return;
        }
        War.Conflict war = requestedKind.equals("detention") ? plugin.war().enemyOf(n, prisoner) : null;
        String kind = war != null ? "pow" : requestedKind;
        String cycling = kind.equals("detention") && held == null ? redetentionProblem(n, prisoner) : null;
        if (cycling != null) {
            if (actor != null) {
                plugin.notices().player(actor, n, "<red>" + esc(cycling), true);
            }
            plugin.db().exec(c -> Db.log(c, n.id, "DETENTION_REFUSED", actor, prisoner, cycling));
            return;
        }
        if (held==null && requestedKind.equals("detention") && plugin.civic().courts.recapture(n,prisoner,actor)) return;
        if (held!=null) plugin.civic().courts.closeIntake(n,prisoner,held.id);
        Confinement previous = confined.remove(prisoner);
        Integer linkedCase = caseId == null && previous != null ? previous.caseId : caseId;
        if (previous != null) {
            closeRow(previous, "superseded", false);
        }
        plugin.db().query(null, c -> {
            int id = Db.insert(c, "INSERT INTO gov_confinements (nation_id, case_id, prisoner, cell_id, kind, mode, seconds_required, status) VALUES (?, ?, ?, ?, ?, ?, ?, 'active')",
                n.id, linkedCase, prisoner, cell.id, kind, mode, seconds);
            Db.log(c, n.id, kind.equals("sentence") ? "IMPRISONED" : kind.equals("pow") ? "PRISONER_OF_WAR" : "DETAINED", actor, prisoner,
                Msg.name(prisoner) + " placed in " + cell.name + (kind.equals("sentence") ? " for " + Msg.dur(seconds) + " (" + mode + ")" : " pending trial"));
            return Db.row(c, "SELECT * FROM gov_confinements WHERE id=?", id);
        }, row -> {
            Confinement conf = fromRow(row);
            confined.put(prisoner, conf);
            pendingReleaseTeleport.remove(prisoner);
            Player p = Bukkit.getPlayer(prisoner);
            if (p != null) {
                putInCell(p, conf);
            }
            plugin.notices().player(prisoner, n, "<red>You are " + (kind.equals("pow") ? "a prisoner of war (war #" + war.id + ")" : kind.equals("sentence") ? "imprisoned for " + Msg.dur(seconds)
                + (mode.equals("active") ? " of online time" : "") : "detained pending trial (at most " + n.number("detention_max_hours") + "h without trial)")
                + " in " + esc(cell.name) + ".</red> <gray>/prison status shows your time. /habeas file <reason> petitions staff.", true);
            if (!kind.equals("sentence")) plugin.civic().courts.detained(n,conf);
            plugin.diplomacy().onDetained(n, prisoner);
        });
    }

    /** When a case is filed against someone already detained by that nation, the detention belongs to the case. */
    void linkDetention(Nation n, UUID defendant, int caseId) {
        Confinement conf = confined.get(defendant);
        if (conf != null && conf.nationId == n.id && conf.kind.equals("detention") && conf.caseId == null) {
            conf.caseId = caseId;
            plugin.db().exec(c -> Db.update(c, "UPDATE gov_confinements SET case_id=? WHERE id=?", caseId, conf.id));
        }
    }

    void release(int confinementId, String reason) {
        for (Confinement conf : new ArrayList<>(confined.values())) {
            if (conf.id == confinementId) {
                free(conf, reason);
                return;
            }
        }
    }

    void releaseCase(int caseId, String reason) {
        for (Confinement conf : new ArrayList<>(confined.values())) {
            if (conf.caseId != null && conf.caseId == caseId) {
                free(conf, reason);
            }
        }
    }

    /** Peace: prisoners of war held by either side go free, where the captor's constitution says so. */
    void releasePows(Nation a, Nation b) {
        for (Confinement conf : new ArrayList<>(confined.values())) {
            if (!conf.kind.equals("pow")) {
                continue;
            }
            Nation captor = plugin.nations().get(conf.nationId);
            Nation other = captor == null ? null : captor.id == a.id ? b : captor.id == b.id ? a : null;
            if (other != null && captor.flag("release_pows_on_peace") && plugin.nations().isCitizen(other, conf.prisoner)) {
                free(conf, "the war is over");
            }
        }
    }

    void releaseDetention(UUID prisoner, String reason) {
        Confinement conf = confined.get(prisoner);
        if (conf != null && conf.kind.equals("detention")) {
            free(conf, reason);
        }
    }

    /** Staff: free someone from any custody. */
    boolean staffRelease(UUID prisoner, String reason) {
        Confinement conf = confined.get(prisoner);
        if (conf == null) {
            return false;
        }
        free(conf, reason);
        return true;
    }

    /** Hands a prisoner over to another nation's cell (extradition). */
    void transfer(UUID prisoner, Nation to, Cell cell, String reason, UUID actor) {
        Confinement conf = confined.get(prisoner);
        if (conf != null) {
            Nation previous = plugin.nations().get(conf.nationId);
            if (previous!=null) plugin.civic().courts.closeIntake(previous,prisoner,conf.id);
            confined.remove(prisoner);
            closeRow(conf, "transferred", false);
        }
        confine(to, null, prisoner, cell, 0, "any", "detention", actor);
        plugin.db().exec(c -> Db.log(c, to.id, "EXTRADITED", actor, prisoner, Msg.name(prisoner) + " received: " + reason));
    }

    private Location releasePoint(Confinement conf) {
        Cell cell = cells.get(conf.cellId);
        Prison prison = cell == null ? null : prisons.get(cell.prisonId);
        return prison == null ? null : prison.release;
    }

    /**
     * Why this nation may not detain the person right now (null if it may): they were released from its detention
     * within the cooldown, and no new warrant has been issued since.
     */
    String redetentionProblem(Nation n, UUID person) {
        Long released = lastDetentionRelease.get(n.id + ":" + person);
        long cooldown = n.number("redetention_cooldown_hours") * 3_600_000L;
        if (released == null || System.currentTimeMillis() - released >= cooldown || plugin.justice().latestWarrant(n, person) > released) {
            return null;
        }
        return Msg.name(person) + " was released from detention " + Msg.dur((System.currentTimeMillis() - released) / 1000) + " ago. Detaining them again within "
            + n.number("redetention_cooldown_hours") + "h needs a new warrant.";
    }

    void sendOnLeave(Player player, Confinement conf) { teleportOut(player,releasePoint(conf)); }

    private void free(Confinement conf, String reason) {
        Nation captor = plugin.nations().get(conf.nationId);
        if (captor!=null) plugin.civic().courts.closeIntake(captor,conf.prisoner,conf.id);
        confined.remove(conf.prisoner);
        if (!conf.kind.equals("sentence")) {
            lastDetentionRelease.put(conf.nationId + ":" + conf.prisoner, System.currentTimeMillis());
        }
        warned.remove(conf.id);
        Player p = Bukkit.getPlayer(conf.prisoner);
        closeRow(conf, "released", p == null);
        Nation n = plugin.nations().get(conf.nationId);
        plugin.db().exec(c -> Db.log(c, conf.nationId, "RELEASED", null, conf.prisoner, Msg.name(conf.prisoner) + " released: " + reason));
        if (p != null) {
            teleportOut(p, releasePoint(conf));
        } else {
            pendingReleaseTeleport.add(conf.prisoner);
        }
        plugin.notices().player(conf.prisoner, n, "<green>You have been released: " + esc(reason) + ".", true);
        if (n != null) {
            plugin.announce(n, "<white>" + esc(Msg.name(conf.prisoner)) + "</white> was released (" + esc(reason) + ").");
        }
    }

    private void closeRow(Confinement conf, String status, boolean needsTeleport) {
        long served = conf.served;
        plugin.db().exec(c -> Db.update(c, "UPDATE gov_confinements SET status=?, seconds_served=?, released=CURRENT_TIMESTAMP, needs_release_tp=? WHERE id=?",
            status, served, needsTeleport, conf.id));
    }

    private void teleportOut(Player p, Location to) {
        p.teleport(to != null ? to : p.getWorld().getSpawnLocation(), PlayerTeleportEvent.TeleportCause.PLUGIN);
    }

    private boolean pearled(Player p) {
        return ExilePearlPlugin.getApi().isPlayerExiled(p.getUniqueId());
    }

    void putInCell(Player p, Confinement conf) {
        Cell cell = cells.get(conf.cellId);
        Location spot = cell == null ? null : cell.inside();
        if (spot != null && !plugin.civic().courts.onLeave(conf) && !pearled(p)) {
            plugin.enforcement().uncuff(p.getUniqueId(), "locked in " + cell.name);
            if (!cell.contains(p.getLocation())) {
                p.teleport(spot, PlayerTeleportEvent.TeleportCause.PLUGIN);
            }
        }
    }

    private void tick() {
        long now = System.currentTimeMillis();
        List<Confinement> done = new ArrayList<>();
        List<Confinement> overHeld = new ArrayList<>();
        for (Confinement conf : confined.values()) {
            boolean onLeave = plugin.civic().courts.onLeave(conf);
            // Escape check: whatever moved them (death and respawn, another plugin's teleport), prisoners go back in.
            Player online = Bukkit.getPlayer(conf.prisoner);
            Cell heldIn = cells.get(conf.cellId);
            if (!onLeave && online != null && heldIn != null && !online.isDead() && !heldIn.contains(online.getLocation()) && !pearled(online)) {
                putInCell(online, conf);
                Msg.send(online, "<red>You were returned to your cell.");
            }
            Nation n = plugin.nations().get(conf.nationId);
            if (conf.kind.equals("pow") && n != null && n.flag("pow_no_time_limit")) {
                continue;
            }
            if (conf.kind.equals("detention") || conf.kind.equals("pow")) {
                long limit = (n == null ? 48 : n.number("detention_max_hours")) * 3_600_000L;
                long held = now - conf.startedMs;
                if (held >= limit) {
                    overHeld.add(conf);
                } else if (n != null && held >= limit * 3 / 4 && warned.add(conf.id)) {
                    for (UUID u : plugin.nations().holdersOf(n, Perm.JUDGE)) {
                        plugin.notices().player(u, n, "<yellow>" + esc(Msg.name(conf.prisoner)) + " must be tried within " + Msg.dur((limit - held) / 1000)
                            + " or will be released.</yellow>", true);
                    }
                }
                continue;
            }
            if (conf.mode.equals("any")) {
                conf.served = (now - conf.startedMs) / 1000;
            } else if (Bukkit.getPlayer(conf.prisoner) != null) {
                conf.served += TICK_SECONDS;
            }
            if (conf.served >= conf.required) {
                done.add(conf);
            }
        }
        List<long[]> progress = new ArrayList<>();
        confined.values().forEach(conf -> progress.add(new long[] {conf.id, conf.served}));
        plugin.db().exec(c -> {
            for (long[] row : progress) {
                Db.update(c, "UPDATE gov_confinements SET seconds_served=? WHERE id=?", row[1], row[0]);
            }
        });
        done.forEach(conf -> free(conf, "sentence served"));
        if (!overHeld.isEmpty()) {
            plugin.db().query(null, c -> {
                Set<Integer> inTrial = new HashSet<>();
                for (Confinement conf : overHeld) {
                    if (conf.caseId != null && Db.count(c, "SELECT COUNT(*) FROM gov_cases WHERE id=? AND status IN ('in_session','verdict')", conf.caseId) > 0) {
                        inTrial.add(conf.id);
                    }
                }
                return inTrial;
            }, inTrial -> {
                for (Confinement conf : overHeld) {
                    if (!inTrial.contains(conf.id) && confined.get(conf.prisoner) == conf) {
                        Nation n = plugin.nations().get(conf.nationId);
                        free(conf, "held " + (n == null ? 48 : n.number("detention_max_hours")) + "h without trial");
                    }
                }
            });
        }
    }

    // ------------------------------------------------------------------ /prison

    void prisonCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor a = Actor.of(sender);
        switch (sub) {
            case "status" -> {
                Confinement conf = a == null ? null : confined.get(a.getUniqueId());
                if (conf == null) {
                    Msg.ok(sender, "You are free.");
                    return;
                }
                Cell cell = cells.get(conf.cellId);
                Nation n = plugin.nations().get(conf.nationId);
                Msg.send(sender, conf.kind.equals("sentence")
                    ? "<red>Imprisoned in " + esc(cell == null ? "?" : cell.name) + ".</red> <gray>Served " + Msg.dur(conf.served) + " of "
                    + Msg.dur(conf.required) + (conf.mode.equals("active") ? " (only online time counts)" : "") + "."
                    : "<red>Detained pending trial in " + esc(cell == null ? "?" : cell.name) + ".</red> <gray>Automatic release in "
                    + Msg.dur(((n == null ? 48 : n.number("detention_max_hours")) * 3_600_000L - (System.currentTimeMillis() - conf.startedMs)) / 1000) + " without a trial.");
            }
            case "wand" -> {
                Player p = a == null ? null : a.ingame();
                if (p == null) {
                    return;
                }
                ItemStack wand = new ItemStack(Material.BLAZE_ROD);
                wand.editMeta(meta -> {
                    meta.displayName(Msg.mm("<gold>Prison Wand"));
                    meta.lore(List.of(Msg.mm("<gray>Left click: corner 1"), Msg.mm("<gray>Right click: corner 2"),
                        Msg.mm("<gray>Then /prison cell create <nation> <prison> <cell>")));
                    meta.getPersistentDataContainer().set(wandKey, PersistentDataType.BYTE, (byte) 1);
                });
                p.getInventory().addItem(wand);
                Msg.ok(sender, "Mark the two corners of the cell, then name it.");
            }
            case "create", "delete" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                String name = Msg.arg(args, 2);
                if (n == null || !plugin.nations().check(a, n, Perm.WARDEN)) {
                    return;
                }
                if (name == null || !name.matches("[A-Za-z0-9_-]{1,32}")) {
                    Msg.usage(sender, "/prison " + sub + " <nation> <prison name>");
                    return;
                }
                if (sub.equals("delete")) {
                    Prison pr = prison(n, name);
                    if (pr == null || cells.values().stream().anyMatch(cl -> cl.prisonId == pr.id)) {
                        Msg.err(sender, pr == null ? "No such prison." : "Delete its cells first.");
                        return;
                    }
                    prisons.remove(pr.id);
                    plugin.db().exec(c -> Db.update(c, "DELETE FROM gov_prisons WHERE id=?", pr.id));
                    Msg.ok(sender, "Prison deleted.");
                    return;
                }
                if (prison(n, name) != null) {
                    Msg.err(sender, "That prison exists.");
                    return;
                }
                plugin.db().query(sender, c -> Db.insert(c, "INSERT INTO gov_prisons (nation_id, name) VALUES (?, ?)", n.id, name), id -> {
                    Prison pr = new Prison();
                    pr.id = id;
                    pr.nationId = n.id;
                    pr.name = name;
                    prisons.put(id, pr);
                    Msg.ok(sender, "Prison " + name + " created. Stand where released prisoners should appear: /prison releasepoint " + n.group + " " + name);
                });
            }
            case "releasepoint" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                Player p = a == null ? null : a.ingame();
                if (n == null || p == null || !plugin.nations().check(a, n, Perm.WARDEN)) {
                    return;
                }
                Prison pr = prison(n, Msg.arg(args, 2));
                if (pr == null) {
                    Msg.usage(sender, "/prison releasepoint <nation> <prison>");
                    return;
                }
                Location l = p.getLocation().getBlock().getLocation().add(0.5, 0, 0.5);
                pr.release = l;
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_prisons SET world=?, x=?, y=?, z=? WHERE id=?", l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), pr.id));
                Msg.ok(sender, "Prisoners released from " + pr.name + " will appear where you stand.");
            }
            case "cell" -> cellCommand(sender, a, args);
            case "cells", "prisons" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null) {
                    return;
                }
                StringBuilder out = new StringBuilder("<gold>Prisons of " + esc(n.group) + "</gold>");
                for (Prison pr : prisons.values()) {
                    if (pr.nationId != n.id) {
                        continue;
                    }
                    out.append("\n<yellow>").append(esc(pr.name)).append("</yellow> <gray>release point: ")
                        .append(pr.release == null ? "<red>not set</red>" : pr.release.getBlockX() + "," + pr.release.getBlockY() + "," + pr.release.getBlockZ());
                    for (Cell cell : cells.values()) {
                        if (cell.prisonId == pr.id) {
                            long held = confined.values().stream().filter(cf -> cf.cellId == cell.id).count();
                            out.append("\n  <white>").append(esc(cell.name)).append("</white> <gray>").append(cell.world).append(" ").append(cell.x1).append(",")
                                .append(cell.y1).append(",").append(cell.z1).append(" to ").append(cell.x2).append(",").append(cell.y2).append(",").append(cell.z2)
                                .append(", ").append(held).append(" held");
                        }
                    }
                }
                Msg.send(sender, out.toString());
            }
            case "list" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null) {
                    return;
                }
                StringBuilder out = new StringBuilder("<gold>Prisoners of " + esc(n.group) + "</gold>");
                for (Confinement conf : confined.values()) {
                    if (conf.nationId == n.id) {
                        Cell cell = cells.get(conf.cellId);
                        out.append("\n<white>").append(esc(Msg.name(conf.prisoner))).append("</white> <gray>").append(esc(cell == null ? "?" : cell.name)).append(", ")
                            .append(conf.kind.equals("sentence") ? Msg.dur(conf.required - conf.served) + " left (" + conf.mode + ")"
                                : "detained " + Msg.dur((System.currentTimeMillis() - conf.startedMs) / 1000) + (conf.caseId == null ? ", no case filed" : ", case #" + conf.caseId));
                    }
                }
                Msg.send(sender, out.toString());
            }
            case "release" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                UUID target = Msg.uuid(Msg.arg(args, 2));
                if (n == null || !plugin.nations().check(a, n, Perm.WARDEN)) {
                    return;
                }
                Confinement conf = target == null ? null : confined.get(target);
                if (conf == null || conf.nationId != n.id || !(conf.kind.equals("detention") || conf.kind.equals("pow"))) {
                    Msg.err(sender, "Wardens can release detainees and prisoners of war held by " + n.group + ". Sentenced prisoners need a pardon, appeal or habeas corpus.");
                    return;
                }
                free(conf, "released by warden " + a.getName());
            }
            default -> Msg.usage(sender, "/prison status", "Warden: /prison create|delete <nation> <prison>, /prison releasepoint <nation> <prison>",
                "        /prison wand, /prison cell create <nation> <prison> <cell>, /prison cell delete <nation> <cell>, /prison release <nation> <detainee>",
                "/prison cells <nation>, /prison list <nation>");
        }
    }

    private void cellCommand(CommandSender sender, Actor a, String[] args) {
        String action = Msg.arg(args, 1) == null ? "" : args[1].toLowerCase();
        Nation n = plugin.nations().require(sender, Msg.arg(args, 2));
        if (n == null || !plugin.nations().check(a, n, Perm.WARDEN)) {
            return;
        }
        if (action.equals("delete")) {
            Cell cell = cell(n, Msg.arg(args, 3));
            if (cell == null || confined.values().stream().anyMatch(cf -> cf.cellId == cell.id)) {
                Msg.err(sender, cell == null ? "No such cell." : "Someone is held in that cell.");
                return;
            }
            cells.remove(cell.id);
            plugin.db().exec(c -> Db.update(c, "DELETE FROM gov_cells WHERE id=?", cell.id));
            Msg.ok(sender, "Cell deleted.");
            return;
        }
        Player p = a.ingame();
        Prison pr = prison(n, Msg.arg(args, 3));
        String name = Msg.arg(args, 4);
        if (p == null) {
            return;
        }
        if (!action.equals("create") || pr == null || name == null || !name.matches("[A-Za-z0-9_-]{1,32}")) {
            Msg.usage(sender, "/prison cell create <nation> <prison> <cell name>", "/prison cell delete <nation> <cell>");
            return;
        }
        Location[] sel = selections.get(p.getUniqueId());
        if (sel == null || sel[0] == null || sel[1] == null) {
            Msg.err(sender, "Mark both corners with /prison wand first.");
            return;
        }
        if (!sel[0].getWorld().equals(sel[1].getWorld()) || cell(n, name) != null) {
            Msg.err(sender, cell(n, name) != null ? "A cell with that name exists." : "Both corners must be in the same world.");
            return;
        }
        Cell cell = new Cell();
        cell.nationId = n.id;
        cell.prisonId = pr.id;
        cell.name = name;
        cell.world = sel[0].getWorld().getName();
        cell.x1 = Math.min(sel[0].getBlockX(), sel[1].getBlockX());
        cell.y1 = Math.min(sel[0].getBlockY(), sel[1].getBlockY());
        cell.z1 = Math.min(sel[0].getBlockZ(), sel[1].getBlockZ());
        cell.x2 = Math.max(sel[0].getBlockX(), sel[1].getBlockX());
        cell.y2 = Math.max(sel[0].getBlockY(), sel[1].getBlockY());
        cell.z2 = Math.max(sel[0].getBlockZ(), sel[1].getBlockZ());
        long volume = (long) (cell.x2 - cell.x1 + 1) * (cell.y2 - cell.y1 + 1) * (cell.z2 - cell.z1 + 1);
        if (volume > MAX_CELL_VOLUME || cell.y2 - cell.y1 < 2) {
            Msg.err(sender, volume > MAX_CELL_VOLUME ? "Cells can be at most " + MAX_CELL_VOLUME + " blocks." : "Cells must be at least 3 blocks tall (floor to ceiling).");
            return;
        }
        plugin.db().query(sender, c -> Db.insert(c, "INSERT INTO gov_cells (nation_id, prison_id, name, world, x1, y1, z1, x2, y2, z2) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            n.id, pr.id, cell.name, cell.world, cell.x1, cell.y1, cell.z1, cell.x2, cell.y2, cell.z2), id -> {
            cell.id = id;
            cells.put(id, cell);
            selections.remove(p.getUniqueId());
            Msg.ok(sender, "Cell " + name + " created in " + pr.name + " (" + volume + " blocks)." + (pr.release == null ? " Set the prison's release point too." : ""));
        });
    }

    // ------------------------------------------------------------------ events

    @EventHandler(priority = EventPriority.HIGH)
    public void onWand(PlayerInteractEvent event) {
        ItemStack item = event.getItem();
        if (event.getHand() != EquipmentSlot.HAND || item == null || event.getClickedBlock() == null || !item.hasItemMeta()
            || !item.getItemMeta().getPersistentDataContainer().has(wandKey)) {
            return;
        }
        int corner = event.getAction() == Action.LEFT_CLICK_BLOCK ? 0 : event.getAction() == Action.RIGHT_CLICK_BLOCK ? 1 : -1;
        if (corner < 0) {
            return;
        }
        event.setCancelled(true);
        Location l = event.getClickedBlock().getLocation();
        selections.computeIfAbsent(event.getPlayer().getUniqueId(), k -> new Location[2])[corner] = l;
        Msg.send(event.getPlayer(), "<gold>Corner " + (corner + 1) + "</gold> <gray>set to " + l.getBlockX() + ", " + l.getBlockY() + ", " + l.getBlockZ());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!p.isOnline()) {
                return;
            }
            Confinement conf = confined.get(p.getUniqueId());
            if (conf != null) {
                putInCell(p, conf);
            } else if (pendingReleaseTeleport.remove(p.getUniqueId())) {
                plugin.db().query(null, c -> Db.row(c, "SELECT cell_id FROM gov_confinements WHERE prisoner=? AND needs_release_tp=TRUE ORDER BY id DESC LIMIT 1", p.getUniqueId()), row -> {
                    if (row != null) {
                        Confinement ghost = new Confinement();
                        ghost.cellId = Db.i(row, "cell_id");
                        teleportOut(p, releasePoint(ghost));
                    }
                    plugin.db().exec(c -> Db.update(c, "UPDATE gov_confinements SET needs_release_tp=FALSE WHERE prisoner=?", p.getUniqueId()));
                });
            }
        }, 20L);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onRespawn(org.bukkit.event.player.PlayerRespawnEvent event) {
        Confinement conf = confined.get(event.getPlayer().getUniqueId());
        Cell cell = conf == null ? null : cells.get(conf.cellId);
        Location spot = cell == null ? null : cell.inside();
        if (spot != null && !pearled(event.getPlayer())) {
            event.setRespawnLocation(spot);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getFrom().getBlockX() == event.getTo().getBlockX() && event.getFrom().getBlockY() == event.getTo().getBlockY()
            && event.getFrom().getBlockZ() == event.getTo().getBlockZ()) {
            return;
        }
        Confinement conf = confined.get(event.getPlayer().getUniqueId());
        Cell cell = conf == null ? null : cells.get(conf.cellId);
        if (cell != null && !plugin.civic().courts.onLeave(conf) && !cell.contains(event.getTo()) && !pearled(event.getPlayer())) {
            Location spot = cell.inside();
            if (spot != null) {
                event.setTo(spot.setDirection(event.getTo().getDirection()));
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Confinement conf = confined.get(event.getPlayer().getUniqueId());
        Nation n = conf == null ? null : plugin.nations().get(conf.nationId);
        if (n != null && !n.flag("prisoners_can_chat")) {
            event.setCancelled(true);
            Msg.err(event.getPlayer(), "Prisoners of " + n.group + " may not speak.");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (confined.containsKey(event.getPlayer().getUniqueId()) && !plugin.civic().courts.working(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (confined.containsKey(event.getPlayer().getUniqueId()) && !plugin.civic().courts.working(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getClickedBlock() != null && confined.containsKey(event.getPlayer().getUniqueId()) && !plugin.civic().courts.working(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (confined.containsKey(event.getPlayer().getUniqueId()) && !plugin.civic().courts.working(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBucket(PlayerBucketEmptyEvent event) {
        if (confined.containsKey(event.getPlayer().getUniqueId()) && !plugin.civic().courts.working(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        PlayerTeleportEvent.TeleportCause cause = event.getCause();
        if ((cause == PlayerTeleportEvent.TeleportCause.ENDER_PEARL || cause == PlayerTeleportEvent.TeleportCause.CONSUMABLE_EFFECT)
            && confined.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }
}
