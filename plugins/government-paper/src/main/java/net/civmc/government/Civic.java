package net.civmc.government;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.stream.Stream;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerMoveEvent;
import vg.civcraft.mc.namelayer.GroupManager;

/** Main-thread register of decisions and applications. The single writer preserves transition order. */
final class Civic implements Listener {
    static final long HOUR = 3600000L, DAY = 24 * HOUR;
    static final String MENU = """
        Custody|intake
        Custody|claim arrestID
        Custody|decline arrestID reason
        Custody|charge arrestID
        Custody|link arrestID caseID
        Custody|release caseID reason
        Custody|visit prisoner
        Custody|call player message
        Custody|leave prisoner hours labour/work/visit terms
        Custody|escape prisoner reason
        Courts|summon caseID witness normal/protected
        Courts|testify summonsID statement
        Courts|plea caseID units fine
        Courts|agree pleaID
        Courts|accept pleaID
        Courts|seal caseID on/off
        Courts|restrict caseID plotID hours
        Courts|contempt caseID player amount reason
        Courts|service caseID hours duties
        Courts|probation caseID hours conditions
        Courts|suspend caseID hours conditions
        Courts|parole caseID hours conditions
        Courts|complete orderID
        Courts|revoke orderID reason
        Courts|expunge caseID
        Courts|join caseID
        Courts|theory caseID section attempt/conspiracy/completed
        Courts|recognize foreignCaseID
        Courts|sentence caseID exile/revoke
        Courts|warcrime caseID warID details
        Legislature|review billID approve/reject
        Legislature|debate proposalID hours
        Legislature|sunset billID hours
        Legislature|veto billID section reason
        Legislature|order numericRule value hours
        Legislature|proxy delegate/none
        Legislature|cast proposalID voter yes/no/abstain
        Legislature|gift amount donor-and-purpose
        Legislature|lobby official details
        Legislature|confidence role holder
        Elections|party name
        Elections|affiliate party/none
        Elections|campaign electionID amount purpose
        Elections|district electionID plotID
        Elections|register
        Elections|statement electionID text
        Elections|schedule electionID hours-from-now venue
        Elections|recall electionID role holder
        Commerce|tariff amount goods
        Commerce|license player days activity
        Commerce|contract budget description
        Commerce|bid contractID price plan
        Commerce|award bidID
        Commerce|deliver contractID evidence
        Commerce|pay contractID
        Commerce|project budget description
        Commerce|milestone projectID payee amount evidence
        Commerce|welfare reason
        Commerce|will beneficiary
        Commerce|inherit owner
        Commerce|bankruptcy personal/businessID reason
        Commerce|discharge bankruptcyID
        Commerce|subsidy businessID amount purpose
        Commerce|inspect businessID price/wage observed
        Land|domain plotID compensation reason
        Land|permit plotID days scope
        Land|zoning plotID observedZone
        Land|abandon plotID
        Land|share plotID player coowner/easement/remove
        Land|sell plotID buyer price
        Land|buy offerID
        Diplomacy|embassy partner plotID ambassador
        Diplomacy|sanction target days sanction/embargo reason
        Diplomacy|truce warID hours ceasefire/armistice
        Diplomacy|confirm proposalID
        Society|tier player resident/citizen/honorary
        Society|apply reason
        Society|admit applicationID approve/reject reason
        Society|title player title/none
        Society|pardon player
        """;
    static final Map<String,String> usage = new LinkedHashMap<>();
    static final Map<String,String> area = new LinkedHashMap<>();
    static {
        for (String line : MENU.lines().toList()) {
            String syntax = line.substring(line.indexOf('|') + 1);
            String key = syntax.split(" ")[0];
            usage.put(key, syntax);
            area.put(key, line.substring(0, line.indexOf('|')));
        }
    }

    record Entry(int id, int nation, String kind, int ref, UUID actor, UUID subject, int amount, String detail,
                 String state, long created, long expires) {
        boolean live() { return state.equals("active") && (expires == 0 || expires > System.currentTimeMillis()); }
        boolean pending() { return state.equals("pending") && (expires == 0 || expires > System.currentTimeMillis()); }
        String label() {
            return "#" + id + " " + kind + " " + state + (ref == 0 ? "" : " ref #" + ref)
                + (subject == null ? "" : " " + Msg.name(subject)) + (amount == 0 ? "" : " " + amount) + " " + detail;
        }
    }

    final GovernmentPlugin plugin;
    final Map<Integer,Entry> rows = new LinkedHashMap<>();
    final Map<Integer,Map<UUID,Long>> joined = new HashMap<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private int seq;
    final CourtServices courts;
    final PublicWorks economy;
    final Politics politics;
    final ForeignAffairs foreign;

    Civic(GovernmentPlugin plugin) {
        this.plugin = plugin;
        courts = new CourtServices(this);
        economy = new PublicWorks(this);
        politics = new Politics(this);
        foreign = new ForeignAffairs(this);
    }

    void load(Connection c) throws SQLException {
        for (var r : Db.rows(c, "SELECT * FROM gov_civic ORDER BY id")) {
            int id = Db.i(r,"id");
            seq = Math.max(seq, id);
            rows.put(id, new Entry(id, Db.i(r,"nation_id"), Db.s(r,"kind"), Db.i(r,"ref_id"), Db.u(r,"actor"),
                Db.u(r,"subject"), Db.i(r,"amount"), Db.s(r,"detail"), Db.s(r,"state"), Db.l(r,"created"), Db.l(r,"expires")));
        }
        for (Entry e : new ArrayList<>(rows.values())) {
            Nation n = plugin.nations().get(e.nation);
            if (e.kind.equals("arrest") && e.live() && e.amount==0) change(e,"closed");
            if (n != null && e.kind.equals("order") && e.live()) n.orders.put(e.detail,String.valueOf(e.amount));
        }
        for (var r : Db.rows(c, "SELECT * FROM gov_membership"))
            joined.computeIfAbsent(Db.i(r,"nation_id"), k -> new HashMap<>()).put(Db.u(r,"player"), Db.l(r,"joined"));
    }

    void close() {
        writer.shutdown();
        try { writer.awaitTermination(10, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    void write(Db.SqlTask job) {
        writer.execute(() -> {
            try { plugin.db().now(c -> { job.run(c); return null; }); }
            catch (SQLException e) { plugin.getLogger().log(java.util.logging.Level.SEVERE, "Civic record write failed", e); }
        });
    }

    Entry save(Entry e) {
        rows.put(e.id, e);
        write(c -> Db.update(c, "REPLACE INTO gov_civic(id,nation_id,kind,ref_id,actor,subject,amount,detail,state,created,expires) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            e.id,e.nation,e.kind,e.ref,e.actor,e.subject,e.amount,e.detail,e.state,e.created,e.expires));
        return e;
    }

    Entry add(Nation n, String kind, int ref, UUID actor, UUID subject, int amount, String text, String state, long ttl) {
        long now = System.currentTimeMillis();
        return save(new Entry(++seq,n.id,kind,ref,actor,subject,amount,text.substring(0, Math.min(1000, text.length())),state,now,ttl == 0 ? 0 : now + ttl));
    }

    /** Adds a record with its own creation time (used to import history). */
    Entry addAt(Nation n, String kind, int ref, UUID actor, UUID subject, int amount, String text, String state, long created, long expires) {
        return save(new Entry(++seq, n.id, kind, ref, actor, subject, amount, text.substring(0, Math.min(1000, text.length())), state, created, expires));
    }

    Entry change(Entry e, String state) {
        // When a permit or licence was ended early, conditions of custom rules can ask how long ago.
        long expires = Set.of("visa","license").contains(e.kind) && Set.of("revoked","replaced").contains(state) ? System.currentTimeMillis() : e.expires;
        return save(new Entry(e.id,e.nation,e.kind,e.ref,e.actor,e.subject,e.amount,e.detail,state,e.created,expires));
    }

    Stream<Entry> all(Nation n, String kind) {
        return rows.values().stream().filter(e -> e.nation == n.id && e.kind.equals(kind));
    }

    Stream<Entry> active(Nation n, String kind) { return all(n, kind).filter(Entry::live); }

    Entry find(Nation n, String kind, UUID subject) {
        return active(n,kind).filter(e -> Objects.equals(e.subject, subject)).findFirst().orElse(null);
    }

    static void require(boolean ok, String why) {
        if (!ok) throw new IllegalArgumentException(why);
    }

    final class Request {
        final Nation n;
        final Actor actor;
        final UUID me;
        final CommandSender sender;
        final String action;
        final String[] args;
        Request(Nation n, Actor actor, String[] args) {
            this.n = n;
            this.actor = actor;
            this.me = actor.getUniqueId();
            this.sender = actor.sender();
            this.args = args;
            action = args[1].toLowerCase(Locale.ROOT);
        }
        String syntax() { return "/civic " + n.group + " " + usage.get(action); }
        String word(int i) { require(args.length > i+1, syntax()); return args[i+1]; }
        String text(int i) {
            String s = Msg.rest(args,i+1);
            require(!s.isBlank() && s.length() <= 400, syntax() + " (1-400 characters)");
            return s;
        }
        int num(int i) {
            Integer v = Msg.num(args,i+1);
            require(v != null && v >= 0 && v <= 10000000, syntax());
            return v;
        }
        int positive(int i) { int v = num(i); require(v > 0, syntax()); return v; }
        UUID person(int i) { UUID u = Msg.uuid(word(i)); require(u != null, "Unknown player."); return u; }
        Player player() { Player p = actor.player(); require(p != null, "Do this in game."); return p; }
        void need(Perm perm) { require(plugin.nations().has(n,me,perm), "Requires " + perm + " in " + n.group); }
        void citizen() { require(plugin.nations().isCitizen(n,me), "Citizens only."); }
        void ok(String message) { Msg.ok(sender, message); }
        void notify(UUID u, String message) { plugin.notices().player(u,n,Msg.esc(message),true); }
        void attempt(Runnable op) {
            try { op.run(); } catch (IllegalArgumentException e) { Msg.err(sender,e.getMessage()); }
        }
        Entry get(int index, String... kinds) {
            Entry e = rows.get(positive(index));
            require(e != null && e.nation == n.id && List.of(kinds).contains(e.kind) && (e.live() || e.pending()), "No matching open record here.");
            return e;
        }
        Entry record(int ref, UUID target, int amount, String detail, String state, long ttl) {
            Entry e = add(n,action,ref,me,target,amount,detail,state,ttl);
            ok("Recorded " + action + " #" + e.id + " (" + state + ").");
            return e;
        }
        void fetch(String table, int id, Consumer<Map<String,Object>> fn) {
            plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM " + table + " WHERE id=? AND nation_id=?", id,n.id),
                row -> attempt(() -> { require(row != null, "No such record in " + n.group); fn.accept(row); }));
        }
    }

    void command(CommandSender sender, String[] args) {
        Actor actor = Actor.of(sender);
        if (args.length == 0 || actor == null) { Msg.usage(sender,"/civic <nation> [area or action]"); return; }
        Nation n = plugin.nations().require(sender,args[0]);
        if (n == null) return;
        String key = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        if (key.equals("list")) {
            String filter = Msg.arg(args,2);
            List<Entry> list = rows.values().stream().filter(e -> e.nation == n.id && visible(e, actor.getUniqueId(), n)
                && (filter == null || e.kind.equalsIgnoreCase(filter))).toList();
            Msg.ok(sender, "Records of " + n.group + " (" + list.size() + ")");
            list.stream().skip(Math.max(0,list.size()-20)).forEach(e -> Msg.ok(sender,e.label()));
            return;
        }
        if (!usage.containsKey(key)) {
            Msg.ok(sender, "/civic " + n.group + " <action> or list [kind]. Areas: " + String.join(", ",new LinkedHashSet<>(area.values())));
            usage.forEach((k,v) -> { if (area.get(k).equalsIgnoreCase(key)) Msg.ok(sender,v); });
            return;
        }
        Request r = new Request(n,actor,args);
        r.attempt(() -> {
            String access = n.setting("access_" + key);
            require(!"off".equals(access), "This service is disabled by the constitution.");
            if (!"any".equals(access)) require(n.role(access) != null && plugin.nations().holds(n,n.role(access),r.me), "Restricted to " + access);
            switch (area.get(key)) {
                case "Courts","Custody" -> courts.run(r);
                case "Elections","Legislature" -> politics.run(r);
                case "Land","Commerce" -> economy.run(r);
                default -> foreign.run(r);
            }
        });
    }

    boolean visible(Entry e, UUID u, Nation n) {
        if ("summon".equals(e.kind) && "protected".equals(e.detail)) return u.equals(e.subject);
        // Officers only: the person it is about would otherwise be warned.
        if ("home".equals(e.kind)) return plugin.nations().has(n,u,Perm.IMMIGRATION) || plugin.nations().has(n,u,Perm.REGISTRAR);
        if (u.equals(e.actor) || u.equals(e.subject)) return true;
        if ("apply".equals(e.kind)) return plugin.nations().has(n,u,Perm.REGISTRAR) || plugin.nations().has(n,u,Perm.IMMIGRATION);
        if ("bankruptcy".equals(e.kind)) return plugin.nations().has(n,u,Perm.JUDGE);
        if ("bid".equals(e.kind)) return plugin.nations().has(n,u,Perm.PROCUREMENT);
        if (Set.of("arrest","claim","link","decline","release").contains(e.kind))
            return plugin.nations().has(n,u,Perm.INTAKE) || plugin.nations().has(n,u,Perm.JUDGE);
        return area.containsKey(e.kind) && !"Courts".equals(area.get(e.kind)) && !"Custody".equals(area.get(e.kind))
            && !Set.of("will","welfare","apply","bid","register","bankruptcy","leave","bounty").contains(e.kind);
    }

    /** From now on this member of the group is a citizen. */
    void accept(Nation n, UUID u) {
        long now = System.currentTimeMillis();
        if (joined.computeIfAbsent(n.id, k -> new HashMap<>()).putIfAbsent(u,now) == null)
            write(c -> Db.update(c,"INSERT IGNORE INTO gov_membership VALUES(?,?,?)",n.id,u,now));
    }

    void recordMembers(Nation n) {
        var group = GroupManager.getGroup(n.group);
        if (group != null) group.getAllMembers().forEach(u -> accept(n,u));
    }

    void tick() {
        long now = System.currentTimeMillis();
        for (Nation n : plugin.nations().all()) {
            if (!n.active()) continue;
            var group = GroupManager.getGroup(n.group);
            if (group != null) {
                var map = joined.computeIfAbsent(n.id, k -> new HashMap<>());
                Set<UUID> current = new HashSet<>(group.getAllMembers());
                boolean approval = Nations.byApproval(n);
                for (UUID u : current) if (!map.containsKey(u)) {
                    if (!approval || group.isOwner(u)) accept(n,u);
                    else foreign.invited(n,u);
                }
                for (UUID u : new HashSet<>(map.keySet())) if (!current.contains(u)) {
                    map.remove(u);
                    plugin.stats().left(n,u);
                    write(c -> Db.update(c,"DELETE FROM gov_membership WHERE nation_id=? AND player=?",n.id,u));
                }
            }
        }
        for (Entry e : new ArrayList<>(rows.values())) {
            if (e.expires == 0 || now < e.expires || !Set.of("pending","active").contains(e.state)) continue;
            change(e,"expired");
            Nation n = plugin.nations().get(e.nation);
            if (n != null && n.active()) {
                if (e.kind.equals("leave")) courts.returnToCell(e.subject);
                if (e.kind.equals("order")) n.orders.remove(e.detail);
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (!e.hasChangedBlock()) return;
        var plot = plugin.land().plotAt(e.getTo());
        if (plot == null || plot.contains(e.getFrom())) return;
        Nation n = plugin.nations().get(plot.nationId);
        if (n != null && active(n,"restrict").anyMatch(x -> x.amount == plot.id && e.getPlayer().getUniqueId().equals(x.subject)))
            e.setCancelled(true);
    }
}
