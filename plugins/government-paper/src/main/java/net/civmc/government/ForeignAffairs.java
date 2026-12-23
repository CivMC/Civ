package net.civmc.government;

import static net.civmc.government.Civic.*;
import net.civmc.government.Civic.Request;
import java.util.*;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import vg.civcraft.mc.namelayer.GroupManager;

final class ForeignAffairs {
    final Civic c;
    final GovernmentPlugin p;
    ForeignAffairs(Civic c) { this.c = c; p = c.plugin; }

    boolean immune(Nation n,UUID target) {
        return n.flag("immunity") && c.rows.values().stream().anyMatch(x -> x.kind().equals("embassy") && x.live()
            && x.ref()==n.id && target.equals(x.subject()) && p.war().between(n.id,x.nation())==null);
    }

    boolean paused(int war) {
        return c.rows.values().stream().anyMatch(x -> x.kind().equals("truce") && x.live() && x.amount()==war);
    }

    void allies(Nation attacker,Nation defender) {
        p.db().query(null,db -> Db.rows(db,"""
            SELECT DISTINCT other.nation_id FROM gov_treaties t JOIN gov_treaty_parties a ON t.id=a.treaty_id
            JOIN gov_treaty_parties other ON t.id=other.treaty_id JOIN gov_treaty_clauses x ON t.id=x.treaty_id
            WHERE a.nation_id=? AND other.nation_id NOT IN (?,?) AND t.status='active' AND x.type='MUTUAL_DEFENSE'
            """,defender.id,attacker.id,defender.id),rows -> {
            if (p.war().between(attacker.id,defender.id)==null) return;
            for (var row : rows) {
                Nation ally = p.nations().get(Db.i(row,"nation_id"));
                if (ally!=null && ally.active() && ally.flag("mutual_defense"))
                    p.war().start(ally,attacker,"Mutual defence of "+defender.group,null,false);
            }
        });
    }

    boolean franchise(Nation n,UUID u) {
        Entry tier = c.find(n,"tier",u);
        return tier==null || tier.detail().equals("citizen") || n.flag(tier.detail()+"_vote");
    }

    /** Who decides about citizenship: registrars and immigration officers. */
    Set<UUID> registrars(Nation n) {
        Set<UUID> out = new java.util.LinkedHashSet<>(p.nations().holdersOf(n,Perm.REGISTRAR));
        out.addAll(p.nations().holdersOf(n,Perm.IMMIGRATION));
        return out;
    }

    /** Why someone cannot become a citizen, or null. */
    String barrier(Nation n,UUID u) {
        return p.nations().isCitizen(n,u) ? Msg.name(u)+" is already a citizen."
            : c.find(n,"exile",u)!=null || p.immigration().barred(n,u) ? Msg.name(u)+" is under an order to stay out of "+n.group+"."
            : p.nations().all().stream().anyMatch(x -> x!=n && x.active() && p.nations().isCitizen(x,u) && (!n.flag("dual_citizenship") || !x.flag("dual_citizenship"))) ? "Dual citizenship is not allowed." : null;
    }

    /** Makes someone a citizen: a member of the group, on record as accepted. Then says what went wrong, or null. */
    void admit(Nation n,UUID u,java.util.function.Consumer<String> then) {
        var g = GroupManager.getGroup(n.group);
        Runnable accepted = () -> {
            c.accept(n,u);
            p.notices().player(u,n,"You are now a citizen of "+Msg.esc(n.group)+".",true);
            then.accept(null);
        };
        if (g==null) then.accept("The group of "+n.group+" is missing.");
        else if (g.isMember(u)) accepted.run();
        else g.addMemberAsync(g.getOwner(),u,GroupManager.PlayerType.MEMBERS,result -> {
            if (result.success()) accepted.run(); else then.accept(result.message());
        });
    }

    private final Set<String> told = new java.util.HashSet<>();

    /** Someone is in the group but not accepted yet: the invitation counts as their first request. */
    void invited(Nation n,UUID u) {
        if (c.all(n,"apply").anyMatch(x -> u.equals(x.actor()) && Set.of("pending","admitting").contains(x.state())) || !told.add(n.id+":"+u)) return;
        Rules.Rule rule = p.rules().giving(n,"citizen");
        boolean open = rule==null && barrier(n,u)==null && p.immigration().daysToCitizenship(n,u)==0 && c.all(n,"apply").noneMatch(x -> u.equals(x.actor()));
        if (open) {
            Entry e = c.add(n,"apply",1,u,u,0,"Invited to the group","pending",0);
            for (UUID x : registrars(n)) if (!x.equals(u)) p.notices().player(x,n,Msg.esc(Msg.name(u))+" was invited to the group and waits to be accepted as a citizen (#"+e.id()+"). Decide at "+p.webUrl()+"/n/"+n.group+"/services?area=Society",true);
        }
        p.notices().player(u,n,"You are in the group of "+Msg.esc(n.group)+", but not its citizen yet. "+(open ? "An official will decide." : "Ask for citizenship at "+p.webUrl()+"/n/"+n.group+(rule==null ? "/services?area=Society" : "/rules")+"."),true);
    }

    void remove(Request r,UUID u,int id) {
        var group = GroupManager.getGroup(r.n.group);
        String penalty = r.word(2);
        require(Set.of("revoke","exile").contains(penalty) && group!=null && group.isMember(u) && !group.isOwner(u),"Choose exile or revoke for a non-owner member.");
        group.removeMemberAsync(group.getOwner(),u,result -> {
            if (!result.success()) { Msg.err(r.sender,result.message()); return; }
            c.add(r.n,penalty.equals("exile")?"exile":"revocation",id,r.me,u,0,penalty,"active",0);
            p.nations().syncMembership();
            r.notify(u,"Citizenship ended in case #"+id+" ("+penalty+").");
            r.ok("Removed from NameLayer.");
        });
    }

    void run(Request r) {
        Nation n = r.n;
        if (area.get(r.action).equals("Diplomacy")) r.need(Perm.DIPLOMAT);
        switch (r.action) {
            case "embassy","sanction" -> {
                Nation partner = p.nations().get(r.word(1));
                require(partner!=null && partner.active() && n!=partner,"Choose another nation.");
                if (r.action.equals("sanction")) {
                    require(Set.of("sanction","embargo").contains(r.word(3)),r.syntax());
                    r.record(partner.id,null,0,r.text(3),"active",r.positive(2)*DAY);
                    p.announce(partner,Msg.esc(n.group+" recorded "+r.text(3)));
                } else {
                    int plot = r.positive(2);
                    UUID envoy = r.person(3);
                    require(p.nations().isCitizen(n,envoy) && p.land().plots(partner).stream().anyMatch(x -> x.id==plot),"Use a host plot and a citizen envoy.");
                    Entry e = r.record(partner.id,envoy,plot,"Embassy in "+partner.group,"pending",7*DAY);
                    p.announce(partner,"Embassy proposal: /civic "+Msg.esc(partner.group)+" confirm "+e.id());
                }
            }
            case "truce" -> {
                int war = r.positive(1);
                var w = p.war().conflict(war);
                require(w!=null && (w.attacker==n.id || w.defender==n.id) && Set.of("ceasefire","armistice").contains(r.word(3)),r.syntax());
                Nation other = p.nations().get(w.attacker==n.id?w.defender:w.attacker);
                Entry e = r.record(other.id,null,war,r.word(3)+" "+r.positive(2),"pending",DAY);
                p.announce(other,"Truce offered: /civic "+Msg.esc(other.group)+" confirm "+e.id());
            }
            case "confirm" -> {
                Entry e = c.rows.get(r.positive(1));
                require(e!=null && e.pending() && e.ref()==n.id && !r.me.equals(e.actor()) && Set.of("embassy","truce").contains(e.kind()),"No pending diplomatic offer here.");
                boolean truce = e.kind().equals("truce");
                require(!truce || p.war().conflict(e.amount())!=null,"This war is over.");
                c.save(new Entry(e.id(),e.nation(),e.kind(),e.ref(),e.actor(),e.subject(),e.amount(),e.detail(),"active",e.created(),
                    truce ? System.currentTimeMillis()+Integer.parseInt(e.detail().split(" ")[1])*HOUR : 0));
                p.announce(n,"Accepted "+e.kind()+" #"+e.id());
                p.announce(p.nations().get(e.nation()),"Accepted "+e.kind()+" #"+e.id());
            }
            case "apply" -> {
                require(!p.nations().isCitizen(n,r.me) && c.find(n,"exile",r.me)==null &&
                    c.all(n,"apply").noneMatch(x -> r.me.equals(x.actor()) && x.pending()),"Already a citizen, exiled or awaiting a decision.");
                require(!p.immigration().barred(n,r.me),"You are under an order to leave.");
                Rules.Rule rule = p.rules().giving(n,"citizen");
                require(rule==null,rule==null?"":"Citizenship is given under the rule \""+rule.name()+"\". Ask for it there, on the website.");
                int wait = p.immigration().daysToCitizenship(n,r.me);
                require(wait==0,"You can ask for citizenship after living here with a residence permit for "+wait+" more days.");
                Entry e = r.record(0,r.me,0,r.text(1),"pending",0);
                for (UUID u : registrars(n)) if (!u.equals(r.me)) r.notify(u,"Request for citizenship #"+e.id()+" from "+r.actor.getName());
            }
            case "admit" -> {
                require(registrars(n).contains(r.me),"Requires REGISTRAR or IMMIGRATION in "+n.group);
                Entry e = r.get(1,"apply");
                UUID u = e.actor();
                String choice = r.word(2), why = Msg.rest(r.args,4);
                require(e.pending() && !u.equals(r.me) && Set.of("approve","reject").contains(choice) && why.length()<=400,r.syntax());
                if (choice.equals("reject")) {
                    require(why.length()>=5,"Write why, in 5 to 400 characters. "+Msg.name(u)+" will read it.");
                    c.change(e,"rejected"); r.notify(u,"Your request for citizenship was declined: "+why); r.ok("Declined."); return;
                }
                // Whoever was invited to the group has already been vouched for, so they can be accepted at once.
                require(e.ref()==1 || System.currentTimeMillis()-e.created()>=n.number("review_hours")*HOUR,"Review period still open.");
                String error = barrier(n,u);
                require(error==null,error);
                c.change(e,"admitting");
                admit(n,u,failed -> {
                    if (failed!=null) { c.change(e,"pending"); Msg.err(r.sender,failed); return; }
                    c.change(e,"approved");
                    r.ok("Admitted.");
                });
            }
            case "pardon","title","tier" -> {
                r.need(Perm.REGISTRAR);
                UUID u = r.person(1);
                if (r.action.equals("pardon")) {
                    Entry e = c.find(n,"exile",u);
                    require(e!=null,"No exile.");
                    c.change(e,"pardoned");
                    r.notify(u,"You may reapply for citizenship.");
                    r.ok("Pardoned.");
                    return;
                }
                require(p.nations().isCitizen(n,u),"Choose a citizen.");
                String value = r.text(2);
                require(!r.action.equals("tier") || Set.of("resident","citizen","honorary").contains(value),r.syntax());
                Entry old = c.find(n,r.action,u);
                if (old!=null) c.change(old,"superseded");
                r.record(0,u,0,value,value.equals("none")?"removed":"active",0);
                r.notify(u,r.action+" changed: "+value);
            }
        }
    }
}
