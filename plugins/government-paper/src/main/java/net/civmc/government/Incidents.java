package net.civmc.government;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;

/** Only observed damage becomes evidence. An officer may rely on the opening observation once. */
final class Incidents implements Listener {
    record Report(int id, int nation, UUID subject, UUID other, UUID reporter, long occurred, String details) {
        boolean involves(UUID u) { return u.equals(subject) || u.equals(other); }
    }

    record Pair(int nation, UUID world, UUID low, UUID high) {
        static Pair of(int n, UUID world, UUID a, UUID b) {
            return a.compareTo(b)<0 ? new Pair(n,world,a,b) : new Pair(n,world,b,a);
        }
    }

    static final class Fight {
        final Report report;
        final Set<UUID> witnesses;
        long last;
        boolean used;
        Fight(Report report, Set<UUID> officers) {
            this.report = report;
            this.witnesses = Set.copyOf(officers);
            this.last = report.occurred;
        }
        boolean authorizes(int nation, UUID officer, UUID suspect, long now, int seconds) {
            return !used && report.nation==nation && report.subject.equals(suspect)
                && !report.involves(officer) && witnesses.contains(officer)
                && now>=report.occurred && now-report.occurred<=Math.clamp(seconds,1,600)*1000L;
        }
        String describe(UUID attacker) {
            return attacker.equals(report.subject) ? "follow-up hit" : "return hit (possible self-defense)";
        }
    }

    private final GovernmentPlugin plugin;
    private final Map<Pair,Fight> fights = new HashMap<>();
    private final Map<Integer,Report> reports = new LinkedHashMap<>();
    private final Map<Integer,Integer> arrests = new HashMap<>();
    private int next;
    Incidents(GovernmentPlugin plugin) { this.plugin = plugin; }

    void load(Connection db) throws SQLException {
        for (var r : Db.rows(db,"SELECT * FROM gov_incidents ORDER BY id")) {
            int id = Db.i(r,"id");
            next = Math.max(next,id);
            reports.put(id,new Report(id,Db.i(r,"nation_id"),Db.u(r,"subject"),Db.u(r,"other_player"),
                Db.u(r,"reporter"),Db.l(r,"occurred"),Db.s(r,"details")));
        }
        for (var r : Db.rows(db,"SELECT * FROM gov_arrest_incidents"))
            arrests.put(Db.i(r,"arrest_id"),Db.i(r,"incident_id"));
    }

    /** Who may arrest -> for which nations; and the nations where every citizen may. */
    private final Map<UUID, Set<Nation>> patrols = new HashMap<>();
    private final Set<Nation> everyone = new LinkedHashSet<>();
    private long looked;

    Report report(Nation n, int id, UUID suspect) {
        Report r = reports.get(id);
        return r!=null && r.nation==n.id && r.involves(suspect) ? r : null;
    }

    Report create(Nation n, UUID subject, UUID other, UUID author, String kind, long time, String details) {
        Report r = new Report(++next,n.id,subject,other,author,time,details);
        reports.put(r.id,r);
        plugin.civic().write(db -> Db.update(db,"INSERT INTO gov_incidents(id,nation_id,subject,other_player,reporter,kind,occurred,details) VALUES (?,?,?,?,?,?,?,?)",
            r.id,r.nation,subject,other,author,kind,time,details));
        return r;
    }

    private void event(Report r, long now, UUID actor, UUID target, String kind, String details) {
        plugin.civic().write(db -> Db.insert(db,"INSERT INTO gov_incident_events(incident_id,observed,actor,target,kind,detail) VALUES (?,?,?,?,?,?)",
            r.id,now,actor,target,kind,details));
    }

    void arrested(Nation n, int arrest, int incident, UUID cop, UUID suspect, String evidence) {
        Report r = report(n,incident,suspect);
        if (r==null) r = create(n,suspect,null,cop,"arrest",System.currentTimeMillis(),"Arrest #"+arrest);
        int id = r.id;
        arrests.put(arrest,id);
        plugin.civic().write(db -> Db.update(db,"REPLACE INTO gov_arrest_incidents VALUES (?,?)",arrest,id));
        event(r,System.currentTimeMillis(),cop,suspect,"arrest",evidence);
    }

    int arrestReport(int arrest) { return arrests.getOrDefault(arrest,0); }

    void cleanup() {
        long now = System.currentTimeMillis();
        fights.values().removeIf(f -> now-f.last>900000L);
    }

    static String place(Location l) {
        return l.getWorld().getName()+" ("+l.getBlockX()+", "+l.getBlockY()+", "+l.getBlockZ()+")";
    }

    /**
     * Notes who may arrest, and where. Done once a second at most: in a battle it is asked on every hit, for everyone
     * nearby. It only narrows the search, so a power taken away this second is still refused by the real check.
     */
    private void patrols(long now) {
        if (now-looked<1000L && now>=looked) return;
        looked = now;
        patrols.clear();
        everyone.clear();
        for (Nation n : plugin.nations().all()) {
            if (!n.active() || !n.ratified) continue;
            for (Nations.Role role : n.roles.values()) {
                if (!role.perms.contains(Perm.ARREST)) continue;
                if (role.isCitizen()) everyone.add(n);
                else for (UUID u : role.holders) patrols.computeIfAbsent(u,k -> new LinkedHashSet<>()).add(n);
            }
        }
    }

    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void observe(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim) || !(e.getFinalDamage()>0)) return;
        var damager = e.getDamager();
        Player attacker = damager instanceof Player a ? a :
            damager instanceof Projectile arrow && arrow.getShooter() instanceof Player shooter ? shooter : null;
        if (attacker==null || attacker.equals(victim) || attacker.getWorld()!=victim.getWorld()) return;
        long now = System.currentTimeMillis();
        Location at = victim.getLocation();
        UUID from = attacker.getUniqueId(), to = victim.getUniqueId();
        // Query the local players once, even if several nations have overlapping patrols.
        var nearby = at.getNearbyPlayers(96, x -> !x.equals(attacker) && !x.equals(victim) && !x.isDead());
        if (nearby.isEmpty()) return;
        patrols(now);
        Map<Nation, List<Player>> present = new LinkedHashMap<>();
        for (Player x : nearby) {
            for (Nation n : patrols.getOrDefault(x.getUniqueId(),Set.of())) present.computeIfAbsent(n,k -> new ArrayList<>()).add(x);
        }
        for (Nation n : everyone) present.put(n,List.copyOf(nearby));
        for (var patrol : present.entrySet()) {
            Nation n = patrol.getKey();
            List<Player> officers = patrol.getValue();
            if (!n.active() || !n.ratified || !n.flag("combat_observation")) continue;
            int radius = Math.clamp(n.number("witness_radius"),1,96);
            Set<UUID> observers = new LinkedHashSet<>();
            for (Player officer : officers) {
                UUID u = officer.getUniqueId();
                if (officer.getLocation().distanceSquared(at)>radius*radius || !plugin.nations().has(n,u,Perm.ARREST)
                    || plugin.prisons().isConfined(u)
                    || plugin.enforcement().isCuffed(u) || !officer.hasLineOfSight(victim) || !officer.hasLineOfSight(attacker)) continue;
                observers.add(u);
            }
            if (observers.isEmpty()) continue;
            Pair pair = Pair.of(n.id,at.getWorld().getUID(),from,to);
            Fight fight = fights.get(pair);
            boolean first = fight==null || now-fight.last>Math.clamp(n.number("combat_gap_seconds"),10,900)*1000L;
            if (first) {
                Report report = create(n,from,to,null,"combat",now,"First observed hit: "+attacker.getName()+" → "+victim.getName()+" at "+place(at));
                fight = new Fight(report,observers);
                fights.put(pair,fight);
                for (UUID officer : observers) Msg.send(officer,Msg.esc("Incident #"+report.id+" "+report.details+
                    (n.flag("probable_cause") ? ". /arrest "+n.group+" "+report.id+" within "+Math.clamp(n.number("probable_cause_seconds"),1,600)+"s" : "")));
            }
            fight.last = now;
            String body = (first?"first observed hit":fight.describe(from))+" · "+attacker.getName()+" → "+victim.getName()
                +" · "+e.getCause()+" "+String.format(Locale.ROOT,"%.2f",e.getFinalDamage())+" damage · "+place(attacker.getLocation())
                +" → "+place(at)+" · officers "+observers.stream().map(u -> Msg.name(u)+" ["+u+"]").collect(Collectors.joining(", "));
            event(fight.report,now,from,to,"hit",body);
        }
    }

    /**
     * The incident that gives this officer probable cause to arrest this suspect without a warrant, or 0. The officer
     * must have witnessed the suspect's opening hit within the time limit; each observation can be used once.
     */
    int probableCause(Nation n, UUID officer, UUID suspect, int preferred) {
        if (preferred > 0) {
            return consume(n, preferred, officer, suspect) ? preferred : 0;
        }
        long now = System.currentTimeMillis();
        Fight best = null;
        for (Fight f : fights.values()) {
            if (f.authorizes(n.id, officer, suspect, now, n.number("probable_cause_seconds")) && (best == null || f.report.occurred() > best.report.occurred())) {
                best = f;
            }
        }
        return best != null && consume(n, best.report.id(), officer, suspect) ? best.report.id() : 0;
    }

    boolean consume(Nation n,int id,UUID officer,UUID suspect) {
        if (!n.flag("probable_cause") || !n.flag("combat_observation")) return false;
        for (Fight f : fights.values()) {
            if (f.report.id==id && f.authorizes(n.id,officer,suspect,System.currentTimeMillis(),n.number("probable_cause_seconds"))) {
                f.used=true;
                event(f.report,System.currentTimeMillis(),officer,suspect,"probable_cause","Warrant exception used by "+Msg.name(officer));
                return true;
            }
        }
        return false;
    }

    private boolean staff(Nation n, UUID u) {
        return plugin.nations().has(n,u,Perm.INCIDENT_REPORT) || plugin.nations().has(n,u,Perm.JUDGE)
            || plugin.nations().has(n,u,Perm.APPEALS_JUDGE) || plugin.nations().has(n,u,Perm.INTERPRET);
    }

    void command(CommandSender sender,String[] args) {
        Actor a = Actor.of(sender);
        if (a==null || args.length<2) {
            Msg.usage(sender,"/incident report <nation> <suspect> <account>","/incident list <nation>",
                "/incident view <id>","/incident note <id> <statement>");
            return;
        }
        UUID u = a.getUniqueId();
        String op = args[0].toLowerCase(Locale.ROOT);
        if (op.equals("report") || op.equals("list")) {
            Nation n = plugin.nations().require(sender,args[1]);
            if (n==null) return;
            if (op.equals("list")) {
                boolean all = staff(n,u);
                reports.values().stream().filter(r -> r.nation==n.id && (all || r.involves(u) || u.equals(r.reporter)))
                    .sorted(Comparator.comparingInt(Report::id).reversed()).limit(20)
                    .forEach(r -> Msg.ok(sender,"#"+r.id+" "+Instant.ofEpochMilli(r.occurred)+" "+Msg.name(r.subject)+" "+r.details));
                return;
            }
            if (!plugin.nations().check(a,n,Perm.INCIDENT_REPORT)) return;
            UUID subject = Msg.uuid(Msg.arg(args,2));
            String details = Msg.rest(args,3);
            if (subject==null || details.length()<5 || details.length()>700) {
                Msg.usage(sender,"/incident report <nation> <suspect> <account, 5–700 characters>"); return;
            }
            String location = a.player()==null ? " (web)" : " (filed at "+place(a.player().getLocation())+")";
            Report r = create(n,subject,null,u,"report",System.currentTimeMillis(),details+location);
            Msg.ok(sender,"Incident #"+r.id+" recorded. Use /case file "+n.group+" "+args[2]+" "+r.id);
            return;
        }
        Report r = reports.get(Msg.num(args,1));
        Nation n = r==null ? null : plugin.nations().get(r.nation);
        if (n!=null && Nations.fenced(sender,n)) return;
        if (n==null || !(staff(n,u) || r.involves(u) || u.equals(r.reporter))) {
            Msg.err(sender,"No accessible incident."); return;
        }
        if (op.equals("note")) {
            String note = Msg.rest(args,2);
            if (note.isBlank() || note.length()>800) { Msg.usage(sender,"/incident note <id> <statement up to 800 characters>"); return; }
            event(r,System.currentTimeMillis(),u,null,"statement",note);
            Msg.ok(sender,"Statement added to incident #"+r.id);
        } else if (op.equals("view")) {
            Msg.ok(sender,"Incident #"+r.id+" · "+Instant.ofEpochMilli(r.occurred)+" · "+r.details);
            timeline(sender,r.id);
        } else Msg.err(sender,"Use /incident view or /incident note.");
    }

    void timeline(CommandSender sender,int id) {
        plugin.db().query(sender,db -> Db.rows(db,"SELECT * FROM gov_incident_events WHERE incident_id=? ORDER BY id LIMIT 60",id),
            rows -> rows.forEach(row -> Msg.ok(sender,Instant.ofEpochMilli(Db.l(row,"observed"))+" "+Db.s(row,"kind")+" · "+
                Msg.name(Db.u(row,"actor"))+" · "+Db.s(row,"detail"))));
    }
}
