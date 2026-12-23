package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * The land registry and the business register. Records only: who owns a plot never changes what Citadel lets anyone
 * break. Plots are marked with the survey wand (the prison wand) and carry a zone, an owner (a player, a business or
 * the nation) and an assessed value for property tax. Owners can take tenants, who accept the rent and how often it is
 * paid; it is billed on that schedule as a debt to the owner. They can evict with notice, and tenants can leave. Businesses register with the nation's commerce department.
 */
final class Land {

    static final class Plot {
        int id;
        int nationId;
        String name;
        String world;
        int x1, z1, x2, z2;
        String zone;
        String ownerType;
        String owner;
        int value;
        String status;
        final Map<UUID, Rent.Terms> tenants = new LinkedHashMap<>();

        long area() {
            return (long) (x2 - x1 + 1) * (z2 - z1 + 1);
        }

        boolean contains(Location l) {
            return l.getWorld() != null && l.getWorld().getName().equals(world) && l.getBlockX() >= x1 && l.getBlockX() <= x2
                && l.getBlockZ() >= z1 && l.getBlockZ() <= z2;
        }

        boolean overlaps(Plot o) {
            return world.equals(o.world) && x1 <= o.x2 && o.x1 <= x2 && z1 <= o.z2 && o.z1 <= z2;
        }

        boolean isPrivate() {
            return ownerType.equals("player") || ownerType.equals("business");
        }
    }

    /**
     * Finds the plot at a place by looking only at plots near it. This is asked whenever a player steps onto another
     * block, so its cost must not grow with the number of plots on the server. The corners of a plot never change.
     */
    static final class Grid {
        private static final int BITS = 7, MOST = 4096;
        private final Map<String, Map<Long, List<Plot>>> cells = new HashMap<>();
        /** Plots so large that listing every cell would waste memory. */
        private final List<Plot> large = new ArrayList<>();

        void add(Plot p) {
            if (cells(p) > MOST) {
                large.add(p);
                return;
            }
            Map<Long, List<Plot>> world = cells.computeIfAbsent(p.world, k -> new HashMap<>());
            each(p, k -> world.computeIfAbsent(k, x -> new ArrayList<>(2)).add(p));
        }

        void remove(Plot p) {
            large.remove(p);
            Map<Long, List<Plot>> world = cells.get(p.world);
            if (world != null && cells(p) <= MOST) {
                each(p, k -> world.computeIfPresent(k, (x, here) -> here.remove(p) && here.isEmpty() ? null : here));
            }
        }

        void clear() {
            cells.clear();
            large.clear();
        }

        Plot at(String world, int x, int z) {
            Map<Long, List<Plot>> near = cells.get(world);
            Plot found = near == null ? null : in(near.get(key(x >> BITS, z >> BITS)), world, x, z);
            return found != null || large.isEmpty() ? found : in(large, world, x, z);
        }

        private static Plot in(List<Plot> some, String world, int x, int z) {
            if (some != null) {
                for (Plot p : some) {
                    if (x >= p.x1 && x <= p.x2 && z >= p.z1 && z <= p.z2 && p.status.equals("active") && p.world.equals(world)) {
                        return p;
                    }
                }
            }
            return null;
        }

        private static long cells(Plot p) {
            return ((long) (p.x2 >> BITS) - (p.x1 >> BITS) + 1) * ((long) (p.z2 >> BITS) - (p.z1 >> BITS) + 1);
        }

        private static long key(int x, int z) {
            return (long) x << 32 | z & 0xffffffffL;
        }

        private static void each(Plot p, java.util.function.LongConsumer cell) {
            for (int x = p.x1 >> BITS; x <= p.x2 >> BITS; x++) {
                for (int z = p.z1 >> BITS; z <= p.z2 >> BITS; z++) {
                    cell.accept(key(x, z));
                }
            }
        }
    }

    private final GovernmentPlugin plugin;
    private final Map<Integer, Plot> plots = new LinkedHashMap<>();
    private final Grid grid = new Grid();
    /** business id -> {owner uuid, nation id, status}. */
    private final Map<Integer, String[]> businesses = new HashMap<>();
    private final Map<Integer, List<UUID>> staff = new HashMap<>();

    Land(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void load(Connection c) throws SQLException {
        plots.clear();
        grid.clear();
        businesses.clear();
        staff.clear();
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_plots WHERE status IN ('active','pending')")) {
            Plot p = new Plot();
            p.id = Db.i(r, "id");
            p.nationId = Db.i(r, "nation_id");
            p.name = Db.s(r, "name");
            p.world = Db.s(r, "world");
            p.x1 = Db.i(r, "x1");
            p.z1 = Db.i(r, "z1");
            p.x2 = Db.i(r, "x2");
            p.z2 = Db.i(r, "z2");
            p.zone = Db.s(r, "zone");
            p.ownerType = Db.s(r, "owner_type");
            p.owner = Db.s(r, "owner");
            p.value = Db.i(r, "value");
            p.status = Db.s(r, "status");
            plots.put(p.id, p);
            grid.add(p);
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_plot_tenants")) {
            Plot p = plots.get(Db.i(r, "plot_id"));
            if (p != null) {
                p.tenants.put(Db.u(r, "tenant"), new Rent.Terms(Db.i(r, "rent"), Math.max(1, Db.i(r, "every_hours"))));
            }
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_businesses")) {
            businesses.put(Db.i(r, "id"), new String[] {Db.s(r, "owner"), String.valueOf(Db.i(r, "nation_id")), Db.s(r, "status"), Db.s(r, "name")});
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_business_members")) {
            staff.computeIfAbsent(Db.i(r, "business_id"), k -> new ArrayList<>()).add(Db.u(r, "player"));
        }
    }

    int businessCount(Nation n) {
        return (int) businesses.values().stream().filter(b -> b[1].equals(String.valueOf(n.id)) && b[2].equals("active")).count();
    }

    List<Plot> plots(Nation n) {
        return plots.values().stream().filter(p -> p.nationId == n.id && p.status.equals("active")).toList();
    }

    Plot plotAt(Location l) {
        return l.getWorld() == null ? null : grid.at(l.getWorld().getName(), l.getBlockX(), l.getBlockZ());
    }

    /** Who pays property tax on a plot. */
    UUID taxpayer(Plot p) {
        if (p.ownerType.equals("player") && p.owner != null) {
            return UUID.fromString(p.owner);
        }
        if (p.ownerType.equals("business") && p.owner != null) {
            String[] b = businesses.get(Integer.parseInt(p.owner));
            return b == null || !b[2].equals("active") ? null : UUID.fromString(b[0]);
        }
        return null;
    }

    /** Owner, tenant, or (for business plots) staff of the business. */
    void inherit(Nation n,UUID owner,UUID heir) {
        businesses.values().stream().filter(b -> b[0].equals(owner.toString()) && b[1].equals(String.valueOf(n.id)))
            .forEach(b -> b[0]=heir.toString());
        plugin.db().exec(c -> Db.update(c,"UPDATE gov_businesses SET owner=? WHERE nation_id=? AND owner=?",heir,n.id,owner));
    }

    boolean shared(Plot plot, UUID player, boolean management) {
        Nation n = plugin.nations().get(plot.nationId);
        return n!=null && plugin.civic().active(n,"share").anyMatch(e -> e.ref()==plot.id && player.equals(e.subject())
            && (!management || e.detail().equals("coowner")));
    }

    boolean belongsTo(Plot p, UUID player) {
        if (shared(p,player,false)) return true;
        if (p.tenants.containsKey(player)) {
            return true;
        }
        if (p.ownerType.equals("player")) {
            return player.toString().equals(p.owner);
        }
        if (p.ownerType.equals("business")) {
            int bid = Integer.parseInt(p.owner);
            String[] b = businesses.get(bid);
            return b != null && (b[0].equals(player.toString()) || staff.getOrDefault(bid, List.of()).contains(player));
        }
        return false;
    }

    /** Whether two people are owner or staff of the same active business. */
    boolean partners(UUID a, UUID b) {
        for (Map.Entry<Integer, String[]> e : businesses.entrySet()) {
            if (!e.getValue()[2].equals("active")) {
                continue;
            }
            List<UUID> people = new ArrayList<>(staff.getOrDefault(e.getKey(), List.of()));
            people.add(UUID.fromString(e.getValue()[0]));
            if (people.contains(a) && people.contains(b)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a location is on this nation's registered land. */
    boolean onNationLand(Nation n, Location l) {
        Plot p = plotAt(l);
        return p != null && p.nationId == n.id;
    }

    /**
     * Whether someone may hand a plot over without a land registrar's approval. A registrar cannot approve the transfer
     * of their own land while there is another registrar to ask.
     */
    boolean freeTransfer(Nation n, Plot p, UUID who) {
        if (n.flag("plot_free_transfers")) {
            return true;
        }
        Set<UUID> registrars = plugin.nations().holdersOf(n, Perm.MANAGE_PLOTS);
        return registrars.contains(who) && (!who.equals(taxpayer(p)) || registrars.size() == 1);
    }

    /** Tells the registrars that a transfer waits for them. */
    void askTransfer(Nation n, Plot p, UUID who, String to) {
        for (UUID u : plugin.nations().holdersOf(n, Perm.MANAGE_PLOTS)) {
            if (!u.equals(who)) {
                plugin.notices().player(u, n, esc(Msg.name(who)) + " wants to transfer plot #" + p.id + " (" + esc(p.name) + ") to " + esc(to) + ": /plot approve " + p.id + " or /plot deny " + p.id, true);
            }
        }
    }

    private void transfer(Nation n, Plot plot, String type, String owner, UUID by, String note) {
        String before = ownerName(plot);
        plot.ownerType = type;
        plot.owner = owner;
        plugin.db().exec(c -> {
            Db.update(c, "UPDATE gov_plots SET owner_type=?, owner=? WHERE id=?", type, owner, plot.id);
            Db.update(c, "DELETE FROM gov_plot_transfers WHERE plot_id=?", plot.id);
            Db.log(c, n.id, "PLOT_TRANSFER", by, null, "Plot #" + plot.id + " from " + before + " to " + ownerName(plot) + note);
        });
    }

    /** A registrar rules on a transfer or sale that needs approval. */
    private void ruleTransfer(CommandSender sender, Actor a, Nation n, Plot plot, boolean ok) {
        Civic.Entry sale = plugin.civic().all(n, "sell").filter(e -> e.ref() == plot.id && e.state().equals("review") && e.expires() > System.currentTimeMillis()).findFirst().orElse(null);
        plugin.db().query(sender, c -> {
            Map<String, Object> asked = Db.row(c, "SELECT * FROM gov_plot_transfers WHERE plot_id=?", plot.id);
            return asked == null ? Map.<String, Object>of() : asked;
        }, asked -> {
            UUID by = !asked.isEmpty() ? Db.u(asked, "asked_by") : sale != null ? sale.actor() : null;
            if (by == null) {
                Msg.err(sender, "Nothing is waiting for approval on plot #" + plot.id + ".");
                return;
            }
            if (by.equals(a.getUniqueId()) && !freeTransfer(n, plot, by)) {
                Msg.err(sender, "Another registrar has to approve a transfer you asked for.");
                return;
            }
            UUID now = taxpayer(plot);
            if (asked.isEmpty()) {
                plugin.civic().change(sale, ok && by.equals(now) ? "pending" : "cancelled");
                if (ok && by.equals(now)) {
                    plugin.notices().player(sale.subject(), n, "Plot #" + plot.id + " offered for " + sale.amount() + ". /civic " + n.group + " buy " + sale.id(), true);
                }
            } else {
                plugin.db().exec(c -> Db.update(c, "DELETE FROM gov_plot_transfers WHERE plot_id=?", plot.id));
                // The approval was for the owner who asked, not for whoever owns it now.
                if (ok && !java.util.Objects.equals(Db.s(asked, "seller"), plot.owner)) {
                    Msg.err(sender, "The plot has changed hands since, so the request no longer stands.");
                    return;
                }
                if (ok) {
                    transfer(n, plot, Db.s(asked, "owner_type"), Db.s(asked, "owner"), by, ", approved by " + a.getName());
                }
            }
            plugin.notices().player(by, n, "Your transfer of plot #" + plot.id + " was " + (ok ? "approved" : "denied") + " by " + esc(a.getName()) + ".", true);
            Msg.ok(sender, ok ? "Approved." : "Denied.");
        });
    }

    private boolean canManage(Nation n, Plot p, UUID player) {
        UUID payer = taxpayer(p);
        return player.equals(payer) || plugin.nations().has(n, player, Perm.MANAGE_PLOTS);
    }

    String ownerName(Plot p) {
        return switch (p.ownerType) {
            case "player" -> Msg.name(p.owner);
            case "business" -> {
                String[] b = businesses.get(Integer.parseInt(p.owner));
                yield b == null ? "business #" + p.owner : b[3] + " (business #" + p.owner + ")";
            }
            default -> "the nation";
        };
    }

    /** What a tenant owes and how often, within the law of the moment. */
    Rent.Terms lawful(Nation n, Plot p, Rent.Terms agreed) {
        Map<String, String> law = plugin.taxes().rules(n);
        return Rent.lawful(agreed, Rent.weeklyCap(n, law, p.zone, p.value), Rent.leastHours(n, law));
    }

    /** Bills each tenant whose rent has come due, as a debt payable straight to the plot's owner. Taxes play no part in it. */
    private void billRent() {
        plugin.db().query(null, c -> Db.rows(c, "SELECT * FROM gov_plot_tenants WHERE rent>0 AND next_rent <= CURRENT_TIMESTAMP"), due -> {
            for (Map<String, Object> t : due) {
                Plot p = plots.get(Db.i(t, "plot_id"));
                UUID tenant = Db.u(t, "tenant");
                Nation n = p == null ? null : plugin.nations().get(p.nationId);
                UUID landlord = p == null ? null : taxpayer(p);
                if (n == null || !n.active() || !n.ratified || !p.status.equals("active") || landlord == null || !p.tenants.containsKey(tenant)) {
                    continue;
                }
                Rent.Terms now = lawful(n, p, p.tenants.get(tenant));
                Timestamp was = Db.t(t, "next_rent");
                // Named after the moment it fell due, so billing the same payment twice adds nothing.
                if (now.rent() > 0) {
                    plugin.treasury().charge(n, null, tenant, now.rent(), landlord, "rent", "rent:" + p.id + ":" + tenant + ":" + was.getTime() / 1000);
                }
                // After a long outage only one payment is billed, not every one that was missed.
                long next = Math.max(was.getTime(), System.currentTimeMillis() - now.every() * 3_600_000L) + now.every() * 3_600_000L;
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_plot_tenants SET next_rent=? WHERE plot_id=? AND tenant=? AND next_rent=?", new Timestamp(next), p.id, tenant, was));
            }
        });
    }

    /** Sets or lifts a rent limit, and tells the tenants and landlords it changes something for. Returns an error or null. */
    String setLimit(Nation n, String key, String value) {
        Map<String, Rent.Terms> before = new HashMap<>();
        plots(n).forEach(p -> p.tenants.forEach((t, terms) -> before.put(p.id + ":" + t, lawful(n, p, terms))));
        String error = Rent.error(n, key, value) != null ? Rent.error(n, key, value) : plugin.taxes().set(n, key, value);
        if (error != null) {
            return error;
        }
        plots(n).forEach(p -> p.tenants.forEach((t, terms) -> {
            Rent.Terms now = lawful(n, p, terms);
            if (terms.rent() > 0 && !now.equals(before.get(p.id + ":" + t))) {
                String text = "A new rent law applies to plot #" + p.id + " (" + esc(p.name) + "): the rent is now " + Treasury.money(n, now.rent()) + " " + Rent.every(now.every()) + ".";
                plugin.notices().player(t, n, text, true);
                if (taxpayer(p) != null) {
                    plugin.notices().player(taxpayer(p), n, text, true);
                }
            }
        }));
        return null;
    }

    /** Every minute: carry out evictions whose notice has run out, and rent increases whose notice has run out. */
    void tick() {
        billRent();
        plugin.db().exec(c -> Db.update(c, "DELETE FROM gov_rent_offers WHERE offered < NOW() - INTERVAL 7 DAY"));
        plugin.db().query(null, c -> {
            List<Map<String, Object>> due = Db.rows(c, "SELECT * FROM gov_plot_tenants WHERE rent_effective_at IS NOT NULL AND rent_effective_at <= CURRENT_TIMESTAMP");
            for (Map<String, Object> t : due) {
                Db.update(c, "UPDATE gov_plot_tenants SET rent=pending_rent, every_hours=COALESCE(pending_every, every_hours), pending_rent=NULL, pending_every=NULL, rent_effective_at=NULL WHERE plot_id=? AND tenant=?", Db.i(t, "plot_id"), Db.s(t, "tenant"));
            }
            return due;
        }, due -> {
            for (Map<String, Object> t : due) {
                Plot p = plots.get(Db.i(t, "plot_id"));
                if (p != null && p.tenants.containsKey(Db.u(t, "tenant"))) {
                    p.tenants.put(Db.u(t, "tenant"), new Rent.Terms(Db.i(t, "pending_rent"), Math.max(1, Db.i(t, t.get("pending_every") == null ? "every_hours" : "pending_every"))));
                }
            }
        });
        plugin.db().query(null, c -> {
            List<Map<String, Object>> due = Db.rows(c, "SELECT * FROM gov_plot_tenants WHERE evict_at IS NOT NULL AND evict_at <= CURRENT_TIMESTAMP");
            for (Map<String, Object> t : due) {
                Db.update(c, "DELETE FROM gov_plot_tenants WHERE plot_id=? AND tenant=?", Db.i(t, "plot_id"), Db.s(t, "tenant"));
            }
            return due;
        }, due -> {
            for (Map<String, Object> t : due) {
                Plot p = plots.get(Db.i(t, "plot_id"));
                if (p != null) {
                    p.tenants.remove(Db.u(t, "tenant"));
                    plugin.notices().player(Db.u(t, "tenant"), plugin.nations().get(p.nationId), "Your tenancy of plot #" + p.id + " (" + esc(p.name) + ") has ended: evicted.", true);
                }
            }
        });
    }

    void cede(List<Integer> ids, Nation to) {
        for (int id : ids) {
            Plot p = plots.get(id);
            if (p != null) {
                p.nationId = to.id;
            }
        }
        plugin.db().exec(c -> {
            for (int id : ids) {
                Db.update(c, "UPDATE gov_plots SET nation_id=? WHERE id=?", to.id, id);
            }
        });
    }

    void absorb(Nation from, Nation into) {
        plots.values().stream().filter(p -> p.nationId == from.id).forEach(p -> p.nationId = into.id);
        businesses.values().stream().filter(b -> b[1].equals(String.valueOf(from.id))).forEach(b -> b[1] = String.valueOf(into.id));
        plugin.db().exec(c -> {
            Db.update(c, "UPDATE gov_plots SET nation_id=? WHERE nation_id=?", into.id, from.id);
            Db.update(c, "UPDATE IGNORE gov_businesses SET nation_id=? WHERE nation_id=?", into.id, from.id);
        });
    }

    // ------------------------------------------------------------------ /plot

    private Plot fromSelection(CommandSender sender, Player p, Nation n, String name, String zone) {
        Location[] sel = plugin.prisons().selection(p.getUniqueId());
        if (sel == null || sel[0] == null || sel[1] == null || !sel[0].getWorld().equals(sel[1].getWorld())) {
            Msg.err(sender, "Mark two opposite corners with the survey wand (/prison wand): left click and right click.");
            return null;
        }
        if (name == null || !name.matches("[A-Za-z0-9_'-]{1,48}") || zone == null || !Taxes.ZONES.contains(zone.toLowerCase())) {
            Msg.err(sender, "Give a name (no spaces) and a zone: " + String.join(", ", Taxes.ZONES) + ".");
            return null;
        }
        Plot plot = new Plot();
        plot.nationId = n.id;
        plot.name = name;
        plot.world = sel[0].getWorld().getName();
        plot.x1 = Math.min(sel[0].getBlockX(), sel[1].getBlockX());
        plot.z1 = Math.min(sel[0].getBlockZ(), sel[1].getBlockZ());
        plot.x2 = Math.max(sel[0].getBlockX(), sel[1].getBlockX());
        plot.z2 = Math.max(sel[0].getBlockZ(), sel[1].getBlockZ());
        plot.zone = zone.toLowerCase();
        if (plot.area() > n.number("plot_max_area")) {
            Msg.err(sender, "Plots can be at most " + n.number("plot_max_area") + " square blocks; this is " + plot.area() + ".");
            return null;
        }
        for (Plot other : plots.values()) {
            if (other.nationId == n.id && other.overlaps(plot)) {
                Msg.err(sender, "That overlaps plot #" + other.id + " (" + other.name + ").");
                return null;
            }
        }
        return plot;
    }

    private void insert(CommandSender sender, Plot plot, UUID requester, Runnable after) {
        plugin.db().query(sender, c -> Db.insert(c, "INSERT INTO gov_plots (nation_id, name, world, x1, z1, x2, z2, zone, owner_type, owner, value, status, requested_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            plot.nationId, plot.name, plot.world, plot.x1, plot.z1, plot.x2, plot.z2, plot.zone, plot.ownerType, plot.owner, plot.value, plot.status, requester), id -> {
            plot.id = id;
            plots.put(id, plot);
            grid.add(plot);
            after.run();
        });
    }

    private String[] parseOwner(Nation n, String spec) {
        if (spec == null || spec.equalsIgnoreCase("nation")) {
            return new String[] {"nation", null};
        }
        if (spec.toLowerCase().startsWith("business:")) {
            Integer bid = Msg.num(new String[] {spec.substring(9)}, 0);
            String[] b = bid == null ? null : businesses.get(bid);
            return b == null || !b[1].equals(String.valueOf(n.id)) ? null : new String[] {"business", String.valueOf(bid)};
        }
        UUID u = Msg.uuid(spec);
        return u == null ? null : new String[] {"player", u.toString()};
    }

    void plotCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor a = Actor.of(sender);
        switch (sub) {
            case "request", "create" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                Player p = a == null ? null : a.ingame();
                if (n == null || p == null) {
                    return;
                }
                boolean direct = sub.equals("create");
                if (direct && !plugin.nations().check(a, n, Perm.MANAGE_PLOTS)) {
                    return;
                }
                if (!direct && (!n.flag("plot_requests") || !plugin.nations().isCitizen(n, p.getUniqueId()))) {
                    Msg.err(sender, !n.flag("plot_requests") ? n.group + " does not take plot requests; ask a land registrar." : "Only citizens can request plots.");
                    return;
                }
                Plot plot = fromSelection(sender, p, n, Msg.arg(args, 2), Msg.arg(args, 3));
                if (plot == null) {
                    return;
                }
                String[] owner = direct ? parseOwner(n, Msg.arg(args, 4)) : new String[] {"player", p.getUniqueId().toString()};
                if (owner == null) {
                    Msg.err(sender, "Owner must be a player, business:<id> or nation.");
                    return;
                }
                plot.ownerType = owner[0];
                plot.owner = owner[1];
                plot.status = direct ? "active" : "pending";
                insert(sender, plot, p.getUniqueId(), () -> {
                    plugin.db().exec(c -> Db.log(c, n.id, direct ? "PLOT_REGISTERED" : "PLOT_REQUESTED", p.getUniqueId(), null,
                        "Plot #" + plot.id + " " + plot.name + " (" + plot.zone + ", " + plot.area() + " blocks) for " + ownerName(plot)));
                    if (direct) {
                        Msg.ok(sender, "Registered plot #" + plot.id + " " + plot.name + " (" + plot.area() + " blocks) to " + ownerName(plot) + ".");
                    } else {
                        Msg.ok(sender, "Requested plot #" + plot.id + ". A land registrar will approve it.");
                        for (UUID u : plugin.nations().holdersOf(n, Perm.MANAGE_PLOTS)) {
                            plugin.notices().player(u, n, esc(p.getName()) + " requests plot #" + plot.id + " (" + esc(plot.name) + ", " + plot.zone + "): /plot approve " + plot.id, false);
                        }
                    }
                });
            }
            case "approve", "deny" -> {
                Plot plot = plots.get(Msg.num(args, 1) == null ? -1 : Msg.num(args, 1));
                Nation n = plot == null ? null : plugin.nations().get(plot.nationId);
                if (n != null && Nations.fenced(sender, n)) {
                    return;
                }
                if (n != null && a != null && plot.status.equals("active")) {
                    if (plugin.nations().check(a, n, Perm.MANAGE_PLOTS)) {
                        ruleTransfer(sender, a, n, plot, sub.equals("approve"));
                    }
                    return;
                }
                if (n == null || !plot.status.equals("pending") || !plugin.nations().check(a, n, Perm.MANAGE_PLOTS)) {
                    if (plot == null || !plot.status.equals("pending")) {
                        Msg.err(sender, "No pending plot with that number.");
                    }
                    return;
                }
                boolean ok = sub.equals("approve");
                if (ok) {
                    plot.status = "active";
                } else {
                    plots.remove(plot.id);
                    grid.remove(plot);
                        plot.status = "deleted";
                }
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_plots SET status=? WHERE id=?", ok ? "active" : "denied", plot.id));
                plugin.notices().player(UUID.fromString(plot.owner), n, "Your plot request #" + plot.id + " was " + (ok ? "approved" : "denied") + " by " + esc(a.getName()) + ".", true);
                Msg.ok(sender, ok ? "Approved." : "Denied.");
            }
            case "info", "tenants" -> {
                Integer id = Msg.num(args, 1);
                Player p = a == null ? null : a.player();
                Plot plot = id != null ? plots.get(id) : p != null ? plotAt(p.getLocation()) : null;
                if (plot == null) {
                    Msg.err(sender, id == null ? "You are not standing on a registered plot." : "No plot #" + id + ".");
                    return;
                }
                Nation n = plugin.nations().get(plot.nationId);
                StringBuilder out = new StringBuilder("<gold>Plot #" + plot.id + ": " + esc(plot.name) + "</gold> <gray>(" + esc(n == null ? "?" : n.group) + ", " + plot.zone
                    + ", " + plot.status + ")\n<gray>Owner: <white>" + esc(ownerName(plot)) + "</white>  Area: <white>" + plot.area() + "</white>  Assessed: <white>"
                    + plot.value + "</white>" + (n == null ? "" : "  Property tax: <white>" + Treasury.money(n, plugin.taxes().propertyTax(n, plot)) + "</white>")
                    + "\n<gray>" + plot.world + " " + plot.x1 + "," + plot.z1 + " to " + plot.x2 + "," + plot.z2);
                plot.tenants.forEach((t, rent) -> out.append("\n<gray>Tenant: <white>").append(esc(Msg.name(t))).append("</white>").append(terms(n, plot, rent)));
                Msg.send(sender, out.toString());
            }
            case "list" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null) {
                    return;
                }
                StringBuilder out = new StringBuilder("<gold>Land registry of " + esc(n.group) + "</gold>");
                for (Plot plot : plots.values()) {
                    if (plot.nationId == n.id) {
                        out.append("\n<white>#").append(plot.id).append(" ").append(esc(plot.name)).append("</white> <gray>").append(plot.zone).append(", ")
                            .append(esc(ownerName(plot))).append(", ").append(plot.area()).append(" blocks").append(plot.status.equals("pending") ? ", PENDING" : "");
                    }
                }
                Msg.send(sender, out.toString());
            }
            case "limit" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null || a == null) {
                    return;
                }
                if (args.length < 4) {
                    StringBuilder out = new StringBuilder("<gold>Rent limits of " + esc(n.group) + "</gold>");
                    plugin.taxes().rules(n).forEach((k, v) -> {
                        if (k.startsWith("rent.")) {
                            out.append("\n<white>").append(esc(k)).append("</white> = <yellow>").append(esc(v)).append("</yellow>");
                        }
                    });
                    Msg.send(sender, out + "\n<gray>Change one by bill (rentset), or as an AMEND holder: " + esc("/plot limit " + n.group + " <limit> <value|none>"));
                    return;
                }
                if (!plugin.nations().has(n, a.getUniqueId(), Perm.AMEND)) {
                    Msg.err(sender, "Rent is limited by law: /bill action <bill> rentset " + args[2] + " " + args[3] + "  (or by an AMEND holder)");
                    return;
                }
                String error = setLimit(n, args[2], args[3]);
                if (error != null) {
                    Msg.err(sender, error);
                    return;
                }
                plugin.db().exec(c -> Db.log(c, n.id, "RENT_LIMIT", a.getUniqueId(), null, args[2] + " = " + args[3]));
                plugin.announce(n, "Rent limit changed: <white>" + esc(args[2]) + " = " + esc(args[3]) + "</white>");
            }
            case "accept", "decline", "leave" -> {
                Plot plot = plots.get(Msg.num(args, 1) == null ? -1 : Msg.num(args, 1));
                Nation n = plot == null ? null : plugin.nations().get(plot.nationId);
                if (n == null || a == null) {
                    Msg.err(sender, "No plot with that number.");
                    return;
                }
                if (Nations.fenced(sender, n)) {
                    return;
                }
                if (sub.equals("leave")) {
                    leave(sender, a, n, plot);
                } else {
                    answer(sender, a, n, plot, sub.equals("accept"));
                }
            }
            case "transfer", "assess", "zone", "delete", "rent", "evict" -> {
                Plot plot = plots.get(Msg.num(args, 1) == null ? -1 : Msg.num(args, 1));
                Nation n = plot == null ? null : plugin.nations().get(plot.nationId);
                if (n == null || a == null) {
                    Msg.err(sender, "No plot with that number.");
                    return;
                }
                if (Nations.fenced(sender, n)) {
                    return;
                }
                switch (sub) {
                    case "transfer" -> {
                        if (!canManage(n, plot, a.getUniqueId())) {
                            Msg.err(sender, "Only the owner or a land registrar can transfer a plot.");
                            return;
                        }
                        String[] owner = parseOwner(n, Msg.arg(args, 2));
                        if (owner == null) {
                            Msg.usage(sender, "/plot transfer <id> <player|business:<id>|nation>");
                            return;
                        }
                        String barred = owner[0].equals("player") ? plugin.immigration().refused(n, UUID.fromString(owner[1]), "own_land") : null;
                        if (barred != null) {
                            Msg.err(sender, barred);
                            return;
                        }
                        if (!freeTransfer(n, plot, a.getUniqueId())) {
                            String to = owner[0].equals("nation") ? "the nation" : owner[0].equals("player") ? Msg.name(owner[1]) : "business #" + owner[1];
                            plugin.db().query(sender, c -> Db.update(c, "REPLACE INTO gov_plot_transfers (plot_id, owner_type, owner, seller, asked_by) VALUES (?, ?, ?, ?, ?)", plot.id, owner[0], owner[1], plot.owner, a.getUniqueId()), k -> {
                                askTransfer(n, plot, a.getUniqueId(), to);
                                Msg.ok(sender, "Transfers need approval here. A land registrar has been asked to approve yours.");
                            });
                            return;
                        }
                        transfer(n, plot, owner[0], owner[1], a.getUniqueId(), "");
                        Msg.ok(sender, "Plot #" + plot.id + " now belongs to " + ownerName(plot) + ".");
                    }
                    case "assess" -> {
                        Integer value = Msg.num(args, 2);
                        if (!plugin.nations().check(a, n, Perm.ASSESS) || value == null || value < 0) {
                            return;
                        }
                        if (a.getUniqueId().equals(taxpayer(plot))) {
                            Msg.err(sender, "You cannot assess your own property.");
                            return;
                        }
                        plot.value = value;
                        plugin.db().exec(c -> {
                            Db.update(c, "UPDATE gov_plots SET value=? WHERE id=?", value, plot.id);
                            Db.log(c, n.id, "PLOT_ASSESSED", a.getUniqueId(), null, "Plot #" + plot.id + " assessed at " + value);
                        });
                        Msg.ok(sender, "Assessed at " + value + ".");
                    }
                    case "zone" -> {
                        String zone = Msg.arg(args, 2);
                        if (!plugin.nations().check(a, n, Perm.MANAGE_PLOTS) || zone == null || !Taxes.ZONES.contains(zone.toLowerCase())) {
                            return;
                        }
                        plot.zone = zone.toLowerCase();
                        plugin.db().exec(c -> Db.update(c, "UPDATE gov_plots SET zone=? WHERE id=?", plot.zone, plot.id));
                        Msg.ok(sender, "Rezoned " + plot.zone + ".");
                    }
                    case "delete" -> {
                        if (!plugin.nations().check(a, n, Perm.MANAGE_PLOTS)) {
                            return;
                        }
                        plots.remove(plot.id);
                    grid.remove(plot);
                        plot.status = "deleted";
                        plugin.db().exec(c -> {
                            Db.update(c, "UPDATE gov_plots SET status='deleted' WHERE id=?", plot.id);
                            Db.update(c, "DELETE FROM gov_plot_tenants WHERE plot_id=?", plot.id);
                            Db.update(c, "DELETE FROM gov_rent_offers WHERE plot_id=?", plot.id);
                            Db.log(c, n.id, "PLOT_DELETED", a.getUniqueId(), null, "Plot #" + plot.id + " " + plot.name);
                        });
                        Msg.ok(sender, "Plot removed from the registry.");
                    }
                    case "rent" -> {
                        UUID tenant = Msg.uuid(Msg.arg(args, 2));
                        Integer rent = args.length > 3 ? Msg.num(args, 3) : Integer.valueOf(0);
                        if (!a.getUniqueId().equals(taxpayer(plot)) && !shared(plot,a.getUniqueId(),true)) {
                            Msg.err(sender, "Only the plot's owner can take tenants.");
                            return;
                        }
                        Rent.Terms current = tenant == null ? null : plot.tenants.get(tenant);
                        int every = args.length > 4 ? Rent.hours(args[4]) : current == null ? Rent.WEEK : current.every();
                        if (tenant == null || rent == null || rent < 0 || rent > 1_000_000 || every == 0 || tenant.equals(a.getUniqueId())) {
                            Msg.usage(sender, "/plot rent <id> <player> [rent] [how often, such as 7d or 12h]", "e.g. /plot rent " + plot.id + " Steve 10 7d   (10 every week; 7d if you leave it out)");
                            return;
                        }
                        rent(sender, a, n, plot, tenant, current, new Rent.Terms(rent, every));
                    }
                    default -> {
                        UUID tenant = Msg.uuid(Msg.arg(args, 2));
                        String reason = Msg.rest(args, 3);
                        if ((!canManage(n, plot, a.getUniqueId()) && !shared(plot,a.getUniqueId(),true)) || tenant == null || !plot.tenants.containsKey(tenant)) {
                            Msg.err(sender, "Only the owner (or a registrar) can evict an existing tenant: /plot evict <id> <tenant> [reason]");
                            return;
                        }
                        int notice = n.number("eviction_notice_hours");
                        if (notice == 0) {
                            plot.tenants.remove(tenant);
                        }
                        Timestamp at = new Timestamp(System.currentTimeMillis() + notice * 3_600_000L);
                        plugin.db().exec(c -> {
                            if (notice == 0) {
                                Db.update(c, "DELETE FROM gov_plot_tenants WHERE plot_id=? AND tenant=?", plot.id, tenant);
                            } else {
                                Db.update(c, "UPDATE gov_plot_tenants SET evict_at=? WHERE plot_id=? AND tenant=?", at, plot.id, tenant);
                            }
                            Db.log(c, n.id, "EVICTION", a.getUniqueId(), tenant, "Plot #" + plot.id + (reason.isEmpty() ? "" : ": " + reason));
                        });
                        plugin.notices().player(tenant, n, "<red>Eviction notice</red> for plot #" + plot.id + " (" + esc(plot.name) + ")"
                            + (notice == 0 ? ", effective now" : ", effective " + Msg.date(at)) + (reason.isEmpty() ? "." : ": " + esc(reason)), true);
                        Msg.ok(sender, notice == 0 ? "Evicted." : "Eviction notice served; effective " + Msg.date(at) + ".");
                    }
                }
            }
            default -> Msg.usage(sender, "Survey with /prison wand (left/right click two corners), then:",
                "/plot request <nation> <name> <zone>   (citizens; a registrar approves)", "/plot create <nation> <name> <zone> [owner|business:<id>|nation]  (MANAGE_PLOTS)",
                "/plot approve|deny <id>, /plot transfer <id> <owner>, /plot assess <id> <value>, /plot zone <id> <zone>, /plot delete <id>",
                "Owners: /plot rent <id> <player> [rent] [7d], /plot evict <id> <player> [reason]", "Tenants: /plot accept|decline|leave <id>", "/plot limit <nation> [limit] [value]", "/plot info [id], /plot list <nation>",
                "Zones: " + String.join(", ", Taxes.ZONES));
        }
    }

    /** The terms of a tenancy as a landlord or tenant reads them. */
    private String terms(Nation n, Plot plot, Rent.Terms agreed) {
        if (agreed.rent() == 0 || n == null) {
            return " (no rent)";
        }
        Rent.Terms now = lawful(n, plot, agreed);
        return " rent " + now.rent() + " " + Rent.every(now.every()) + (now.equals(agreed) ? "" : " (limited by law; agreed " + agreed.rent() + " " + Rent.every(agreed.every()) + ")");
    }

    /** Why the law forbids these terms for a plot, or null. */
    private String unlawful(Nation n, Plot plot, Rent.Terms terms) {
        Rent.Terms most = lawful(n, plot, terms);
        return most.every() != terms.every() ? "The law allows rent at most " + Rent.every(most.every()) + "."
            : most.rent() != terms.rent() ? "The law allows at most " + Treasury.money(n, most.rent()) + " " + Rent.every(terms.every()) + " for this plot." : null;
    }

    /** The landlord offers a tenancy, or changes the terms of one. */
    private void rent(CommandSender sender, Actor a, Nation n, Plot plot, UUID tenant, Rent.Terms current, Rent.Terms wanted) {
        String unlawful = wanted.rent() == 0 ? null : unlawful(n, plot, wanted);
        if (unlawful != null) {
            Msg.err(sender, unlawful);
            return;
        }
        String said = Treasury.money(n, wanted.rent()) + " " + Rent.every(wanted.every());
        if (current == null) {
            // Rent is a debt people can be pursued for, so nobody becomes a tenant without agreeing to it.
            plugin.db().query(sender, c -> Db.update(c, "REPLACE INTO gov_rent_offers (plot_id, tenant, landlord, rent, every_hours) VALUES (?, ?, ?, ?, ?)", plot.id, tenant, taxpayer(plot), wanted.rent(), wanted.every()), k -> {
                plugin.notices().player(tenant, n, esc(a.getName()) + " offers you plot #" + plot.id + " (" + esc(plot.name) + ") for <white>" + (wanted.rent() == 0 ? "no rent" : said) + "</white>. "
                    + (wanted.rent() == 0 ? "" : "The first payment is due when you accept. ") + "<click:run_command:'/plot accept " + plot.id + "'><green><u>Accept</u></green></click> or <click:run_command:'/plot decline "
                    + plot.id + "'><red><u>decline</u></red></click>  (/plot accept|decline " + plot.id + ", within 7 days)", true);
                Msg.ok(sender, "Offered to " + Msg.name(tenant) + ". They become your tenant when they accept.");
            });
            return;
        }
        Map<String, String> law = plugin.taxes().rules(n);
        boolean dearer = wanted.rent() > current.rent() || wanted.weekly() > current.weekly() + 1e-9;
        if (dearer) {
            int percent = Rent.increasePercent(n, law);
            if (current.rent() > 0 && wanted.weekly() > current.weekly() * (1 + percent / 100.0) + 1e-9) {
                Msg.err(sender, "Rent may rise by at most " + percent + "% at once (to " + (int) Math.floor(current.weekly() * (1 + percent / 100.0) * wanted.every() / Rent.WEEK) + " " + Rent.every(wanted.every()) + ").");
                return;
            }
            Timestamp effective = new Timestamp(System.currentTimeMillis() + Rent.noticeHours(n, law) * 3_600_000L);
            plugin.db().exec(c -> Db.update(c, "UPDATE gov_plot_tenants SET pending_rent=?, pending_every=?, rent_effective_at=? WHERE plot_id=? AND tenant=?", wanted.rent(), wanted.every(), effective, plot.id, tenant));
            plugin.notices().player(tenant, n, "Notice: your rent for plot #" + plot.id + " changes from " + current.rent() + " " + Rent.every(current.every()) + " to " + said + " on " + Msg.date(effective)
                + ". If you do not want that, leave with /plot leave " + plot.id + ".", true);
            Msg.ok(sender, "Rent increase notified; it takes effect " + Msg.date(effective) + ".");
            return;
        }
        plot.tenants.put(tenant, wanted);
        plugin.db().exec(c -> {
            Db.update(c, "UPDATE gov_plot_tenants SET rent=?, every_hours=?, pending_rent=NULL, pending_every=NULL, rent_effective_at=NULL,"
                + " next_rent=LEAST(COALESCE(next_rent, NOW() + INTERVAL ? HOUR), NOW() + INTERVAL ? HOUR) WHERE plot_id=? AND tenant=?", wanted.rent(), wanted.every(), wanted.every(), wanted.every(), plot.id, tenant);
            Db.log(c, n.id, "TENANCY", a.getUniqueId(), tenant, Msg.name(tenant) + " rents plot #" + plot.id + " for " + wanted.rent() + " " + Rent.every(wanted.every()));
        });
        plugin.notices().player(tenant, n, "Your rent for plot #" + plot.id + " is now " + (wanted.rent() == 0 ? "nothing" : said) + ".", true);
        Msg.ok(sender, "Rent changed.");
    }

    private void answer(CommandSender sender, Actor a, Nation n, Plot plot, boolean accept) {
        UUID me = a.getUniqueId();
        plugin.db().query(sender, c -> {
            Map<String, Object> offer = Db.row(c, "SELECT * FROM gov_rent_offers WHERE plot_id=? AND tenant=?", plot.id, me);
            return offer != null && Db.update(c, "DELETE FROM gov_rent_offers WHERE plot_id=? AND tenant=?", plot.id, me) == 1 ? offer : null;
        }, offer -> {
            if (offer == null) {
                Msg.err(sender, "Nobody has offered you plot #" + plot.id + ".");
                return;
            }
            UUID landlord = Db.u(offer, "landlord");
            if (!accept) {
                plugin.notices().player(landlord, n, esc(a.getName()) + " declined plot #" + plot.id + ".", true);
                Msg.ok(sender, "Declined.");
                return;
            }
            Rent.Terms terms = new Rent.Terms(Db.i(offer, "rent"), Db.i(offer, "every_hours"));
            String barred = plugin.immigration().refused(n, me, "rent_land");
            if (barred != null) {
                Msg.err(sender, barred);
                return;
            }
            if (!plot.status.equals("active") || !landlord.equals(taxpayer(plot)) || plot.tenants.containsKey(me)) {
                Msg.err(sender, plot.tenants.containsKey(me) ? "You already rent this plot." : "The plot has changed hands, so this offer no longer stands.");
                return;
            }
            plot.tenants.put(me, terms);
            plugin.db().exec(c -> {
                Db.update(c, "INSERT IGNORE INTO gov_plot_tenants (plot_id, tenant, rent, every_hours, next_rent) VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)", plot.id, me, terms.rent(), terms.every());
                Db.log(c, n.id, "TENANCY", me, landlord, a.getName() + " rents plot #" + plot.id + " for " + terms.rent() + " " + Rent.every(terms.every()));
            });
            plugin.notices().player(landlord, n, esc(a.getName()) + " accepted and is now your tenant on plot #" + plot.id + ".", true);
            Msg.ok(sender, "Plot #" + plot.id + " is yours to use" + (terms.rent() == 0 ? "." : ", for " + Treasury.money(n, terms.rent()) + " " + Rent.every(terms.every()) + "."));
        });
    }

    private void leave(CommandSender sender, Actor a, Nation n, Plot plot) {
        if (plot.tenants.remove(a.getUniqueId()) == null) {
            Msg.err(sender, "You do not rent plot #" + plot.id + ".");
            return;
        }
        plugin.db().exec(c -> {
            Db.update(c, "DELETE FROM gov_plot_tenants WHERE plot_id=? AND tenant=?", plot.id, a.getUniqueId());
            Db.log(c, n.id, "TENANT_LEFT", a.getUniqueId(), taxpayer(plot), "Plot #" + plot.id);
        });
        if (taxpayer(plot) != null) {
            plugin.notices().player(taxpayer(plot), n, esc(a.getName()) + " has left plot #" + plot.id + ".", true);
        }
        Msg.ok(sender, "You have left plot #" + plot.id + ". Rent already billed is still owed.");
    }

    // ------------------------------------------------------------------ /business

    void businessCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor a = Actor.of(sender);
        Integer id = Msg.num(args, 1);
        switch (sub) {
            case "register" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                Player p = a == null ? null : a.ingame();
                String name = Msg.arg(args, 2);
                String type = Msg.arg(args, 3) == null ? "" : args[3].toLowerCase();
                if (n == null || p == null) {
                    return;
                }
                List<String> types = List.of(n.setting("business_types").toLowerCase().split(","));
                if (name == null || !name.matches("[A-Za-z0-9_'&-]{2,48}") || !types.contains(type)) {
                    Msg.usage(sender, "/business register <nation> <Name_No_Spaces> <type>", "Types: " + String.join(", ", types));
                    return;
                }
                // The law on immigration may open businesses to more people than the constitution's default.
                boolean byLaw = plugin.immigration().businessByLaw(n);
                String barred = byLaw ? plugin.immigration().refused(n, p.getUniqueId(), "run_business") : null;
                if (barred != null || (!byLaw && n.flag("business_requires_citizenship") && !plugin.nations().isCitizen(n, p.getUniqueId()))) {
                    Msg.err(sender, barred != null ? barred : "Only citizens of " + n.group + " may register businesses.");
                    return;
                }
                List<String> missing = plugin.licenses().missing(n, p.getUniqueId(), type, true);
                if (!missing.isEmpty()) {
                    Msg.err(sender, "The law asks for a licence before you open a " + type + ": /license apply " + n.group + " " + missing.get(0));
                    return;
                }
                long owned = businesses.values().stream().filter(b -> b[0].equals(p.getUniqueId().toString()) && b[1].equals(String.valueOf(n.id))
                    && !b[2].equals("dissolved") && !b[2].equals("denied")).count();
                if (owned >= n.number("business_max_per_owner")) {
                    Msg.err(sender, "You already own " + owned + " businesses here (the limit is " + n.number("business_max_per_owner") + ").");
                    return;
                }
                int fee = n.number("business_registration_fee");
                Runnable file = () -> plugin.db().query(sender, c -> Db.insert(c, "INSERT INTO gov_businesses (nation_id, name, type, owner, status, fee_paid) VALUES (?, ?, ?, ?, 'pending', ?)",
                    n.id, name, type, p.getUniqueId(), fee), bid -> {
                    businesses.put(bid, new String[] {p.getUniqueId().toString(), String.valueOf(n.id), "pending", name});
                    Msg.ok(sender, "Application #" + bid + " filed with " + n.group + "'s commerce department" + (fee > 0 ? " (fee " + Treasury.money(n, fee) + " paid)" : "") + ".");
                    for (UUID u : plugin.nations().holdersOf(n, Perm.REGISTER_BUSINESS)) {
                        plugin.notices().player(u, n, esc(p.getName()) + " applied to register " + esc(name) + " (" + type + "): /business approve " + bid + " or /business deny " + bid, false);
                    }
                });
                if (fee <= 0) {
                    file.run();
                    return;
                }
                if (Treasury.count(p.getInventory(), Treasury.currency(n)) < fee) {
                    Msg.err(sender, "The registration fee is " + Treasury.money(n, fee) + "; carry it with you.");
                    return;
                }
                plugin.treasury().deposit(n, p, fee, "business_fee", "Registration fee for " + name + " from " + p.getName(), "bizfee:" + n.id + ":" + name.toLowerCase(), moved -> {
                    if (moved < fee) {
                        Msg.err(sender, "The fee could not be taken (no treasury vault, or it is full).");
                        if (moved > 0) {
                            plugin.treasury().accrue(n, "bizfeeback:" + System.nanoTime(), "refund", p.getUniqueId(), moved, "Fee returned", () -> plugin.treasury().payNowOrOwe(n, p.getUniqueId(), "fee returned"));
                        }
                        return;
                    }
                    file.run();
                });
            }
            case "approve", "deny", "suspend", "reinstate" -> withBusiness(sender, id, (n, b) -> {
                if (!plugin.nations().check(a, n, Perm.REGISTER_BUSINESS)) {
                    return;
                }
                if (a.getUniqueId().toString().equals(Db.s(b, "owner"))) {
                    Msg.err(sender, "You cannot rule on your own business.");
                    return;
                }
                String from = Db.s(b, "status");
                String to = switch (sub) {
                    case "approve" -> from.equals("pending") ? "active" : null;
                    case "deny" -> from.equals("pending") ? "denied" : null;
                    case "suspend" -> from.equals("active") ? "suspended" : null;
                    default -> from.equals("suspended") ? "active" : null;
                };
                if (to == null) {
                    Msg.err(sender, "Business #" + id + " is " + from + ".");
                    return;
                }
                String reason = Msg.rest(args, 2);
                businesses.get(id)[2] = to;
                plugin.db().exec(c -> {
                    Db.update(c, "UPDATE gov_businesses SET status=?, note=? WHERE id=?", to, reason.isEmpty() ? null : reason, id);
                    Db.log(c, n.id, "BUSINESS_" + to.toUpperCase(), a.getUniqueId(), Db.u(b, "owner"), Db.s(b, "name") + (reason.isEmpty() ? "" : ": " + reason));
                });
                if (to.equals("denied") && Db.i(b, "fee_paid") > 0) {
                    plugin.treasury().accrue(n, "bizrefund:" + id, "refund", Db.u(b, "owner"), Db.i(b, "fee_paid"), "Refund of the fee for " + Db.s(b, "name"),
                        () -> plugin.treasury().payNowOrOwe(n, Db.u(b, "owner"), "business fee refund"));
                }
                if (to.equals("active") && from.equals("pending")) {
                    plugin.db().exec(c -> Db.update(c, "INSERT IGNORE INTO gov_business_members (business_id, player, title) VALUES (?, ?, 'Owner')", id, Db.s(b, "owner")));
                }
                plugin.notices().player(Db.u(b, "owner"), n, "Your business " + esc(Db.s(b, "name")) + " is now <white>" + to + "</white>" + (reason.isEmpty() ? "." : ": " + esc(reason)), true);
                Msg.ok(sender, Db.s(b, "name") + " is " + to + ".");
            });
            case "dissolve" -> withBusiness(sender, id, (n, b) -> {
                boolean owner = a != null && a.getUniqueId().toString().equals(Db.s(b, "owner"));
                if (!owner && !plugin.nations().check(a, n, Perm.REGISTER_BUSINESS)) {
                    return;
                }
                businesses.get(id)[2] = "dissolved";
                plugin.db().exec(c -> {
                    Db.update(c, "UPDATE gov_businesses SET status='dissolved' WHERE id=?", id);
                    Db.log(c, n.id, "BUSINESS_DISSOLVED", a.getUniqueId(), Db.u(b, "owner"), Db.s(b, "name"));
                });
                Msg.ok(sender, Db.s(b, "name") + " is dissolved.");
            });
            case "hire", "fire" -> withBusiness(sender, id, (n, b) -> {
                UUID who = Msg.uuid(Msg.arg(args, 2));
                if (a == null || !a.getUniqueId().toString().equals(Db.s(b, "owner")) || who == null) {
                    Msg.err(sender, "The owner hires and fires: /business " + sub + " <id> <player> [title]");
                    return;
                }
                String title = Msg.rest(args, 3).isEmpty() ? "Employee" : Msg.rest(args, 3);
                if (sub.equals("hire")) {
                    staff.computeIfAbsent(id, k -> new ArrayList<>()).add(who);
                } else {
                    staff.getOrDefault(id, new ArrayList<>()).remove(who);
                }
                plugin.db().exec(c -> Db.update(c, sub.equals("hire") ? "REPLACE INTO gov_business_members (business_id, player, title) VALUES (?, ?, ?)"
                    : "DELETE FROM gov_business_members WHERE business_id=? AND player=? AND ? IS NOT NULL", id, who, title));
                plugin.notices().player(who, n, sub.equals("hire") ? "You were hired by " + esc(Db.s(b, "name")) + " as " + esc(title) + "." : "You no longer work for " + esc(Db.s(b, "name")) + ".", false);
                Msg.ok(sender, "Done.");
            });
            case "report" -> withBusiness(sender, id, (n, b) -> {
                Integer revenue = Msg.num(args, 2);
                if (a == null || !a.getUniqueId().toString().equals(Db.s(b, "owner")) || revenue == null || revenue < 0 || !"active".equals(Db.s(b, "status"))) {
                    Msg.err(sender, "The owner of an active business reports revenue: /business report <id> <amount>");
                    return;
                }
                plugin.db().exec(c -> Db.insert(c, "INSERT INTO gov_business_reports (business_id, revenue) VALUES (?, ?)", id, revenue));
                Msg.ok(sender, "Reported " + revenue + " revenue. It is taxed at the next assessment.");
            });
            case "transfer" -> withBusiness(sender, id, (n, b) -> {
                UUID to = Msg.uuid(Msg.arg(args, 2));
                if (a == null || !a.getUniqueId().toString().equals(Db.s(b, "owner")) || to == null) {
                    Msg.err(sender, "The owner can transfer: /business transfer <id> <player>");
                    return;
                }
                businesses.get(id)[0] = to.toString();
                plugin.db().exec(c -> {
                    Db.update(c, "UPDATE gov_businesses SET owner=? WHERE id=?", to, id);
                    Db.log(c, n.id, "BUSINESS_TRANSFER", a.getUniqueId(), to, Db.s(b, "name") + " to " + Msg.name(to));
                });
                Msg.ok(sender, "Transferred to " + Msg.name(to) + ".");
            });
            case "info" -> withBusiness(sender, id, (n, b) -> plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_business_members WHERE business_id=?", id), members -> {
                StringBuilder out = new StringBuilder("<gold>" + esc(Db.s(b, "name")) + "</gold> <gray>(business #" + id + ", " + Db.s(b, "type") + ", " + Db.s(b, "status")
                    + ", " + esc(n.group) + ")\n<gray>Owner: <white>" + esc(Msg.name(Db.s(b, "owner"))) + "</white>");
                members.forEach(m -> out.append("\n<gray>").append(esc(Db.s(m, "title"))).append(": <white>").append(esc(Msg.name(Db.s(m, "player")))));
                plots.values().stream().filter(p -> p.ownerType.equals("business") && String.valueOf(id).equals(p.owner))
                    .forEach(p -> out.append("\n<gray>Plot #").append(p.id).append(" ").append(esc(p.name)));
                Msg.send(sender, out.toString());
            }));
            case "list" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_businesses WHERE nation_id=? ORDER BY id", n.id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Business register of " + esc(n.group) + "</gold>");
                    rows.forEach(b -> out.append("\n<white>#").append(Db.i(b, "id")).append(" ").append(esc(Db.s(b, "name"))).append("</white> <gray>")
                        .append(Db.s(b, "type")).append(", ").append(esc(Msg.name(Db.s(b, "owner")))).append(", ").append(Db.s(b, "status")));
                    Msg.send(sender, out.toString());
                });
            }
            default -> Msg.usage(sender, "/business register <nation> <Name> <type>  (fee refunded if denied)", "/business info <id> | list <nation>",
                "Owner: /business hire|fire <id> <player> [title], report <id> <revenue>, transfer <id> <player>, dissolve <id>",
                "Commerce department: /business approve|deny|suspend|reinstate <id> [reason]");
        }
    }

    private interface BusinessHandler {
        void handle(Nation n, Map<String, Object> b);
    }

    private void withBusiness(CommandSender sender, Integer id, BusinessHandler handler) {
        if (id == null) {
            Msg.err(sender, "Give a business number.");
            return;
        }
        plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_businesses WHERE id=?", id), b -> {
            Nation n = b == null ? null : plugin.nations().get(Db.i(b, "nation_id"));
            if (n == null) {
                Msg.err(sender, "No business #" + id + ".");
                return;
            }
            if (Nations.fenced(sender, n)) {
                return;
            }
            handler.handle(n, b);
        });
    }
}
