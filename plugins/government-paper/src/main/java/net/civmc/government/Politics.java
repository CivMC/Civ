package net.civmc.government;

import static net.civmc.government.Civic.*;
import java.util.*;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import vg.civcraft.mc.namelayer.GroupManager;
import net.civmc.government.Civic.Request;

final class Politics {
    final Civic c;
    final GovernmentPlugin p;
    Politics(Civic c) { this.c = c; p = c.plugin; }

    boolean hold(Nation n,UUID u,String key) {
        var role = n.role(n.setting(key));
        return role!=null && p.nations().holds(n,role,u);
    }

    boolean upper(Nation n,Map<String,Object> prop) {
        return !"none".equals(n.setting("upper_role")) && "bill".equals(prop.get("type"));
    }

    boolean debating(Nation n,Map<String,Object> prop) {
        return System.currentTimeMillis()<Db.t(prop,"created").getTime()+n.number("debate_hours")*HOUR ||
            c.active(n,"debate").anyMatch(e -> e.ref()==Db.i(prop,"id"));
    }

    String affiliation(Nation n,UUID u) {
        Entry e = c.find(n,"affiliate",u);
        return e==null?null:e.detail();
    }

    boolean eligible(Nation n,UUID u,Map<String,Object> e) {
        if (!p.nations().isCitizen(n,u) || !c.foreign.franchise(n,u)) return false;
        long opens = Db.t(e,"closes")==null?System.currentTimeMillis():Db.t(e,"closes").getTime()-Db.i(e,"hours")*HOUR;
        int age = n.number("citizenship_days");
        if (age>0 && c.joined.getOrDefault(n.id,Map.of()).getOrDefault(u,Long.MAX_VALUE)>opens-age*DAY) return false;
        int cutoff = n.number("registration_hours");
        Entry reg = c.find(n,"register",u);
        if (cutoff>0 && (reg==null || reg.created()>opens-cutoff*HOUR)) return false;
        int district = Db.i(e,"district");
        return district==0 || p.land().plots(n).stream().anyMatch(x -> x.id==district && p.land().belongsTo(x,u));
    }

    private final Set<String> opening = new HashSet<>();
    void vacancy(Nation n,Nations.Role role) {
        if (!n.flag("auto_elections")) return;
        String key = n.id+":"+role.name;
        if (!opening.add(key)) return;
        int hours = Math.max(24,n.number("election_min_hours"));
        var notice = new java.sql.Timestamp(System.currentTimeMillis()+Math.max(0,n.number("election_notice_hours"))*HOUR);
        p.db().query(null,db -> {
            if (Db.count(db,"SELECT COUNT(*) FROM gov_elections WHERE nation_id=? AND role=? AND status IN ('filing','voting','counted')",n.id,role.name)>0) return -1;
            return Db.insert(db,"INSERT INTO gov_elections(nation_id,role,electorate,method,seats,status,supervisor,hours,notice_until) VALUES(?,?,'Citizen','PLURALITY',?,'filing',?,?,?)",
                n.id,role.name,Math.max(1,role.seats),new UUID(0,0),hours,notice);
        },id -> {
            opening.remove(key);
            if (id>0) p.announce(n,"Filing opened automatically for "+Msg.esc(role.name)+". /election run "+id);
        });
    }

    void run(Request r) {
        Nation n = r.n;
        switch (r.action) {
            case "party" -> {
                r.citizen();
                String name = r.word(1);
                require(name.matches("[A-Za-z][A-Za-z0-9_]{1,31}") && !name.equalsIgnoreCase("none") &&
                    c.active(n,"party").noneMatch(e -> e.detail().equalsIgnoreCase(name)),"Use a unique party name.");
                r.record(0,r.me,0,name,"active",0);
            }
            case "affiliate","proxy" -> {
                r.citizen();
                boolean proxy = r.action.equals("proxy");
                if (proxy) { r.need(Perm.VOTE); require(n.flag("proxy_votes"),"Proxy votes disabled."); }
                String value = r.word(1);
                if (!value.equals("none")) {
                    if (proxy) require(!r.me.equals(r.person(1)) && p.nations().has(n,r.person(1),Perm.VOTE),"Choose another legislator.");
                    else require(c.active(n,"party").anyMatch(e -> e.detail().equals(value)),"No such registered party.");
                }
                Entry old = c.find(n,r.action,r.me);
                if (old!=null) c.change(old,"superseded");
                r.record(0,r.me,0,proxy && !value.equals("none")?r.person(1).toString():value,value.equals("none")?"revoked":"active",0);
            }
            case "register" -> {
                r.citizen();
                require(c.find(n,"register",r.me)==null,"Already registered.");
                r.record(0,r.me,0,"Registered","active",0);
            }
            case "recall" -> {
                var role = n.role(r.word(2));
                UUID holder = r.person(3);
                require(role!=null && role.appointedBy.equals("ELECTION") && role.holders.contains(holder),"Choose an elected office holder.");
                p.measures().petitionCommand(r.sender,new String[]{"create",n.group,r.word(1),"impeach",role.name,r.word(3)});
            }
            case "confidence" -> {
                r.need(Perm.PROPOSE);
                var role = n.role(r.word(1));
                require(role!=null && role.holders.contains(r.person(2)) && !Nations.judicialTenure(n,role),"Choose a non-tenured office holder.");
                p.legislature().tableSpecial(r.sender,n,r.actor,"confidence",role.name,r.person(2).toString());
            }
            case "gift" -> {
                require(!p.nations().rolesOf(n,r.me).isEmpty(),"Officials only.");
                r.record(0,r.me,r.num(1),r.text(2),"disclosed",0);
            }
            case "lobby" -> {
                require(!p.nations().rolesOf(n,r.person(1)).isEmpty(),"Name an official.");
                r.record(0,r.person(1),0,r.text(2),"disclosed",0);
            }
            case "order" -> {
                r.need(Perm.EXECUTIVE_ORDER);
                String key = r.word(1);
                int value = r.num(2), hours = r.positive(3);
                require(Nations.SETTINGS.containsKey(key) && Nations.SETTINGS.get(key)[1].equals("int") && hours<=n.number("order_hours")
                    && !key.equals("order_hours") && !n.orders.containsKey(key),"Use an available numeric rule within the order duration limit.");
                n.orders.put(key,String.valueOf(value));
                r.record(0,null,value,key,"active",hours*HOUR);
                p.legislature().tableSpecial(r.sender,n,r.actor,"amend",key,String.valueOf(value));
                p.announce(n,"Temporary order: "+key+" = "+value+" for "+hours+"h pending ratification.");
            }
            case "review","sunset","veto" -> r.fetch("gov_bills",r.positive(1),b -> bill(r,b));
            case "cast","debate" -> r.fetch("gov_proposals",r.positive(1),prop -> proposal(r,prop));
            default -> r.fetch("gov_elections",r.positive(1),e -> election(r,e));
        }
    }

    private void bill(Request r,Map<String,Object> b) {
        Nation n = r.n;
        int id = Db.i(b,"id");
        String status = Db.s(b,"status");
        if (r.action.equals("sunset")) {
            require(status.equals("draft") && r.me.equals(Db.u(b,"sponsor")),"Only the draft sponsor can set a sunset.");
            int hours = r.positive(2);
            p.db().exec(db -> Db.update(db,"UPDATE gov_bills SET sunset_hours=? WHERE id=? AND status='draft'",hours,id));
            r.ok("Code sections expire "+hours+"h after enactment.");
        } else if (r.action.equals("review")) {
            require(status.equals("committee") && hold(n,r.me,"committee_role") && Set.of("approve","reject").contains(r.word(2)),r.syntax());
            boolean yes = r.word(2).equals("approve");
            p.db().query(r.sender,db -> Db.update(db,"UPDATE gov_bills SET status=? WHERE id=? AND status='committee'",yes?"proposed":"draft",id),changed -> {
                if (changed!=1) return;
                if (yes) p.legislature().tableSpecial(r.sender,n,r.actor,"bill",String.valueOf(id),null);
                r.record(id,Db.u(b,"sponsor"),0,r.word(2),"reviewed",0);
            });
        } else {
            r.need(Perm.VETO);
            require(status.equals("awaiting_assent") && n.flag("line_veto"),"Not eligible for line veto.");
            String code = r.word(2), reason = r.text(3);
            p.db().query(r.sender,db -> Db.update(db,"UPDATE gov_sections SET vetoed=TRUE, status='vetoed' WHERE bill_id=? AND code=? AND status='pending'",id,code),
                changed -> { if (changed>0) r.record(id,null,0,code+" "+reason,"vetoed",0); else Msg.err(r.sender,"No pending section."); });
        }
    }

    private void proposal(Request r,Map<String,Object> row) {
        Nation n = r.n;
        r.need(Perm.VOTE);
        int id = Db.i(row,"id");
        require("open".equals(row.get("status")) && "legislature".equals(row.get("electorate")) && Db.t(row,"closes").getTime()>System.currentTimeMillis(),"No open floor vote.");
        if (r.action.equals("debate")) {
            int hours = r.positive(2);
            require(hours<=n.number("filibuster_hours") && c.all(n,"debate").noneMatch(e -> e.ref()==id),"Extension exceeds limit or already used.");
            r.record(id,null,hours,"Extended debate","active",hours*HOUR);
            p.db().exec(db -> Db.update(db,"UPDATE gov_proposals SET closes=DATE_ADD(closes,INTERVAL ? HOUR) WHERE id=?",hours,id));
        } else {
            UUID voter = r.person(2);
            Entry delegation = c.find(n,"proxy",voter);
            String choice = r.word(3);
            require(n.flag("proxy_votes") && delegation!=null && delegation.detail().equals(r.me.toString()) && p.nations().has(n,voter,Perm.VOTE)
                && !debating(n,row) && Set.of("yes","no","abstain").contains(choice),"No valid delegation or the floor is closed.");
            p.db().query(r.sender,db -> Db.update(db,"INSERT IGNORE INTO gov_proposal_votes(proposal_id,voter,vote,proxy) VALUES(?,?,?,?)",id,voter,choice,r.me),
                k -> r.ok(k>0?"Proxy vote cast.":"Already voted."));
        }
    }

    private void election(Request r,Map<String,Object> e) {
        Nation n = r.n;
        int id = Db.i(e,"id");
        require("filing".equals(e.get("status")),"Filing is closed.");
        switch (r.action) {
            case "district" -> {
                r.need(Perm.SUPERVISE_ELECTION);
                int plot = r.positive(2);
                require(p.land().plots(n).stream().anyMatch(x -> x.id==plot),"District must be a local plot.");
                // Who may vote is settled before voting starts, and not by a candidate.
                p.db().query(r.sender,db -> {
                    if (Db.count(db,"SELECT COUNT(*) FROM gov_candidates WHERE election_id=? AND player=?",id,r.me)>0) return "You are a candidate in this election.";
                    if (Db.update(db,"UPDATE gov_elections SET district=? WHERE id=? AND nation_id=? AND status='filing'",plot,id,n.id)==0) return "The district can only be set before voting opens.";
                    Elections.ran(db,id,r.me);
                    return "";
                },error -> {
                    if (error.isEmpty()) r.ok("Voters restricted to plot #"+plot);
                    else Msg.err(r.sender,error);
                });
            }
            case "schedule" -> {
                r.need(Perm.SUPERVISE_ELECTION);
                int hours = r.positive(2);
                String detail = "Debate "+java.time.Instant.now().plusSeconds(hours*3600L)+" at "+r.text(3);
                r.record(id,null,0,detail,"scheduled",0);
                p.announce(n,Msg.esc(detail));
            }
            case "statement","campaign" -> p.db().query(r.sender,db -> Db.count(db,"SELECT COUNT(*) FROM gov_candidates WHERE election_id=? AND player=?",id,r.me),
                found -> r.attempt(() -> {
                    require(found>0,"Candidates only.");
                    if (r.action.equals("statement")) {
                        String s = r.text(2);
                        p.db().exec(db -> Db.update(db,"UPDATE gov_candidates SET statement=? WHERE election_id=? AND player=?",s,id,r.me));
                        r.ok("Statement published.");
                    } else {
                        long total = c.all(n,"campaign").filter(x -> x.ref()==id && r.me.equals(x.actor())).mapToLong(Entry::amount).sum();
                        require(n.number("campaign_cap")==0 || total+r.positive(2)<=n.number("campaign_cap"),"Campaign limit exceeded.");
                        r.record(id,r.me,r.positive(2),r.text(3),"declared",0);
                    }
                }));
            default -> throw new IllegalArgumentException(r.syntax());
        }
    }
}
