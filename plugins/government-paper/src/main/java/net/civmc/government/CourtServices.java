package net.civmc.government;

import static net.civmc.government.Civic.*;
import net.civmc.government.Civic.Request;
import java.util.*;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import vg.civcraft.mc.namelayer.GroupManager;

final class CourtServices {
    final Civic c;
    final GovernmentPlugin p;
    CourtServices(Civic c) { this.c = c; p = c.plugin; }

    void arrest(Nation n,Player cop,Player target,String how,int incident) {
        UUID u = target.getUniqueId();
        Entry old = c.find(n,"arrest",u);
        if (old != null) c.change(old,"closed");
        var l = target.getLocation();
        if (n.flag("arrest_evidence")) how += " at "+l.getWorld().getName()+" "+l.getBlockX()+" "+l.getBlockY()+" "+l.getBlockZ()
            +" nearby "+l.getNearbyPlayers(16).stream().map(Player::getName).sorted().toList();
        Entry e = c.add(n,"arrest",0,cop.getUniqueId(),u,0,how,"active",0);
        p.incidents().arrested(n,e.id(),incident,cop.getUniqueId(),u,how);
        if (n.flag("intake_alerts")) for (UUID id : p.nations().holdersOf(n,Perm.INTAKE)) {
            if (p.nations().has(n,id,Perm.INTAKE) && !id.equals(u))
                p.notices().player(id,n,Msg.esc(cop.getName()+" arrested "+target.getName()+". /civic "+n.group+" claim "+e.id()
                    +" then charge, link or decline. /civic "+n.group+" intake"),true);
        }
    }

    boolean recapture(Nation n,UUID u,UUID officer) {
        Entry old = c.find(n,"escaped",u);
        if (old==null) return false;
        String[] parts=old.detail().split(" ");
        var cell=p.prisons().byId(n,Integer.parseInt(parts[0]));
        if (cell==null) return false;
        int id=Integer.parseInt(parts[2]);
        c.change(old,"recaptured");
        closeIntake(n,u,0);
        p.prisons().confine(n,id==0?null:id,u,cell,old.amount(),parts[1],"sentence",officer);
        Entry bounty = c.find(n,"bounty",u);
        if (bounty!=null) {
            c.change(bounty,"claimed");
            c.economy.pay(n,bounty,officer,bounty.amount(),"Recapture");
        }
        return true;
    }

    void detained(Nation n, Prisons.Confinement h) {
        Entry e = c.find(n,"arrest",h.prisoner);
        if (e!=null && h.kind.equals("pow")) { closeIntake(n,h.prisoner,0); return; }
        if (e==null || e.amount()!=0 || System.currentTimeMillis()-e.created()>Math.max(1,n.number("cuff_max_minutes"))*60000L) return;
        update(e,e.ref(),h.id);
        if (e.ref()>0) p.prisons().linkDetention(n,h.prisoner,e.ref());
    }

    private void update(Entry e,int id,int conf) {
        c.save(new Entry(e.id(),e.nation(),e.kind(),id,e.actor(),e.subject(),conf,e.detail(),e.state(),e.created(),0));
    }

    void closeIntake(Nation n,UUID u,int confinement) {
        Entry e = c.find(n,"arrest",u);
        if (e==null || e.amount()!=confinement) return;
        c.change(e,"closed");
        Entry a = claim(n,e);
        if (a!=null) c.change(a,"closed");
    }

    boolean working(UUID u) {
        var h = p.prisons().confinementOf(u);
        if (h==null) return false;
        Nation n = p.nations().get(h.nationId);
        return n!=null && c.active(n,"leave").anyMatch(e -> e.ref()==h.id && !e.detail().startsWith("visit"));
    }

    private boolean current(Nation n,Entry e) {
        if (!e.live()) return false;
        if (e.amount()==0) return p.enforcement().heldBy(n,e.subject());
        var h = p.prisons().confinementOf(e.subject());
        return h!=null && h.id==e.amount() && h.nationId==n.id && h.kind.equals("detention");
    }

    private Entry claim(Nation n,Entry e) {
        return c.active(n,"claim").filter(x -> x.ref()==e.id()).findFirst().orElse(null);
    }

    void filed(Nation n,UUID u,UUID filer,int id) {
        Entry e = c.find(n,"arrest",u);
        if (e==null || !current(n,e) || e.ref()!=0) return;
        Entry a = claim(n,e);
        if (a!=null && filer.equals(a.actor()) && a.detail().equals("filing")) {
            c.change(a,"filed");
            c.add(n,"claim",e.id(),filer,u,id,"claimed","active",0);
            bind(n,e,id);
        }
    }

    private void bind(Nation n,Entry e,int id) {
        update(e,id,e.amount());
        p.prisons().linkDetention(n,e.subject(),id);
        p.db().exec(db -> Db.insert(db,"INSERT INTO gov_case_filings(case_id,author,party,template,body) VALUES(?,?,'prosecution','ARREST',?)",
            id,e.actor(),"Arrest #"+e.id()+" "+java.time.Instant.ofEpochMilli(e.created())+" "+e.detail()));
    }

    void submitted(Nation n,int id) {
        c.active(n,"arrest").filter(e -> e.ref()==id).toList().forEach(e -> {
            Entry a = claim(n,e);
            if (a!=null) c.change(a,"submitted");
        });
    }

    private void intake(Request r) {
        Nation n = r.n;
        r.need(Perm.INTAKE);
        if (r.action.equals("intake")) {
            r.ok("Arrests in "+n.group);
            c.active(n,"arrest").filter(e -> current(n,e)).forEach(e -> {
                Entry a = claim(n,e);
                r.ok(e.label()+" by "+Msg.name(e.actor())+" · "+(a==null?"unclaimed":Msg.name(a.actor())));
            });
            return;
        }
        Entry e = r.get(1,"arrest");
        require(current(n,e) && !r.me.equals(e.subject()),"No matching current custody, or you are the suspect.");
        Entry a = claim(n,e);
        if (r.action.equals("claim")) {
            require(a==null && e.ref()==0,"Already claimed or linked.");
            r.record(e.id(),e.subject(),0,"claimed","active",HOUR);
            r.notify(e.actor(),"Arrest #"+e.id()+" taken by "+r.actor.getName());
            return;
        }
        require(a!=null && r.me.equals(a.actor()),"Claim the arrest first.");
        if (r.action.equals("charge")) {
            r.need(Perm.PROSECUTE);
            require(e.ref()==0 && !"filing".equals(a.detail()),"Already linked or filing.");
            c.change(a,"filing");
            c.add(n,"claim",e.id(),r.me,e.subject(),0,"filing","active",30000);
            int incident = p.incidents().arrestReport(e.id());
            p.justice().caseCommand(r.sender,incident>0 ? new String[]{"file",n.group,Msg.name(e.subject()),String.valueOf(incident)}
                : new String[]{"file",n.group,Msg.name(e.subject())});
            return;
        }
        if (r.action.equals("link")) {
            require(e.ref()==0,"This arrest already has a case.");
            r.fetch("gov_cases",r.positive(2),cs -> {
                require(c.rows.get(e.id())==e && current(n,e) && r.me.equals(Db.u(cs,"prosecutor")) && e.subject().equals(Db.u(cs,"defendant"))
                    && "trial".equals(cs.get("kind")) && Set.of("draft","filed","assigned","in_session").contains(cs.get("status")), "Choose your open criminal case for this defendant.");
                int caseId = Db.i(cs,"id");
                int incident = p.incidents().arrestReport(e.id());
                if (incident<=0 || !"draft".equals(cs.get("status")) || Objects.equals(cs.get("incident_id"),incident)) {
                    bind(n,e,caseId);
                    r.ok("Linked.");
                    return;
                }
                // A draft adopts the arrest's incident, unless one of its charges was already tried for that incident.
                p.db().query(r.sender,db -> {
                    for (var ch : Db.rows(db,"SELECT code FROM gov_case_charges WHERE case_id=?",caseId)) {
                        String barred = Justice.jeopardy(db,n,Db.s(cs,"defendant"),incident,Db.s(ch,"code"),caseId);
                        if (barred!=null) return barred;
                    }
                    Db.update(db,"UPDATE gov_cases SET incident_id=? WHERE id=? AND status='draft'",incident,caseId);
                    return null;
                },barred -> r.attempt(() -> {
                    require(barred==null,String.valueOf(barred));
                    require(c.rows.get(e.id())==e && current(n,e),"Custody changed.");
                    bind(n,e,caseId);
                    r.ok("Linked to incident #"+incident+".");
                }));
            });
            return;
        }
        r.need(Perm.DECLINE_CUSTODY);
        String reason = r.text(2);
        Runnable release = () -> {
            require(current(n,e) && c.rows.get(e.id())==e,"Custody changed.");
            c.change(e,"declined");
            c.change(a,"closed");
            if (e.amount()>0) p.prisons().release(e.amount(),reason);
            else p.enforcement().uncuff(e.subject(),reason);
            r.record(e.id(),e.subject(),0,reason,"closed",0);
            r.notify(e.actor(),"Arrest #"+e.id()+" declined: "+reason);
        };
        if (e.ref()==0) release.run();
        else p.db().query(r.sender,db -> Db.update(db,"UPDATE gov_cases SET status='dismissed' WHERE id=? AND status='draft' AND prosecutor=?",e.ref(),r.me),
            count -> r.attempt(() -> { require(count==1,"Submitted cases need judicial release."); release.run(); }));
    }

    boolean onLeave(Prisons.Confinement h) {
        Nation n = p.nations().get(h.nationId);
        return n!=null && c.active(n,"leave").anyMatch(e -> e.ref()==h.id && e.subject().equals(h.prisoner));
    }

    void returnToCell(UUID u) {
        var h = p.prisons().confinementOf(u);
        Player player = Bukkit.getPlayer(u);
        if (player!=null && h!=null) p.prisons().putInCell(player,h);
    }

    private void custody(Request r) {
        Nation n = r.n;
        UUID target = r.person(1);
        var h = p.prisons().confinementOf(target);
        if (r.action.equals("call")) {
            require(n.flag("prison_visits") && c.active(n,"visit").anyMatch(e ->
                (r.me.equals(e.actor()) && target.equals(e.subject()) || target.equals(e.actor()) && r.me.equals(e.subject()))
                && p.prisons().confinementOf(e.subject())!=null && p.prisons().confinementOf(e.subject()).id==e.ref()),"Visit the prisoner first.");
            r.notify(target,"Prison call from "+r.actor.getName()+": "+r.text(2));
            r.ok("Sent.");
            return;
        }
        require(h!=null && h.nationId==n.id,"No matching confinement.");
        if (r.action.equals("visit")) {
            Player v = r.player(), t = Bukkit.getPlayer(target);
            require(n.flag("prison_visits") && !r.me.equals(target) && t!=null && v.getWorld()==t.getWorld()
                && v.getLocation().distance(t.getLocation())<=8,"Stand within 8 blocks of the prisoner.");
            r.record(h.id,target,0,"visit","active",HOUR/2);
            r.notify(target,"Visitor "+r.actor.getName()+" may call for 30 minutes. /civic "+n.group+" call "+r.actor.getName()+" message");
            return;
        }
        r.need(Perm.PRISON_LEAVE);
        require(!r.me.equals(target),"You cannot manage your own leave.");
        if (r.action.equals("leave")) {
            require(n.flag("work_release") && !onLeave(h) && h.kind.equals("sentence"),"Needs a sentenced prisoner without leave.");
            require(Set.of("work","labour","visit").contains(r.word(3)) && r.positive(2)<=24,r.syntax());
            Player prisoner = Bukkit.getPlayer(target);
            require(prisoner!=null,"The prisoner must be online.");
            r.record(h.id,target,0,r.text(3),"active",HOUR*r.positive(2));
            p.prisons().sendOnLeave(prisoner,h);
            r.notify(target,"Leave granted for "+r.num(2)+"h: "+r.text(3));
        } else {
            require(onLeave(h),"Only a breach of authorised leave can be reported here.");
            String reason = r.text(2);
            c.change(c.find(n,"leave",target),"breached");
            r.record(h.id,target,0,reason,"reported",0);
            c.add(n,"escaped",h.id,r.me,target,(int)Math.min(Integer.MAX_VALUE,Math.max(1,h.required-h.served)),h.cellId+" "+h.mode+" "+(h.caseId==null?0:h.caseId),"active",0);
            p.prisons().release(h.id,"escape reported");
            p.justice().issueWarrant(n,target,r.me,"Escape from confinement #"+h.id+": "+reason);
            int reward = n.number("recapture_bounty");
            if (reward>0) c.add(n,"bounty",h.id,r.me,target,reward,reason,"active",0);
            for (UUID u : p.nations().holdersOf(n,Perm.PROSECUTE))
                r.notify(u,"Escape reported: "+Msg.name(target)+" — "+reason+". Charge section "+n.setting("escape_section")+" if applicable.");
        }
    }

    void award(Nation n,Map<String,Object> cs,int damages) {
        int id = Db.i(cs,"id");
        var people = new LinkedHashSet<UUID>();
        people.add(Db.u(cs,"prosecutor"));
        c.active(n,"join").filter(e -> e.ref()==id).forEach(e -> people.add(e.actor()));
        int extra = damages % people.size();
        for (UUID u : people) {
            int amount = damages / people.size() + (extra-- > 0 ? 1 : 0);
            if (amount>0) p.treasury().charge(n,id,Db.u(cs,"defendant"),amount,u,"judgment","judgment:"+id+":"+u);
        }
    }

    void run(Request r) {
        switch (r.action) {
            case "intake","claim","charge","decline","link" -> intake(r);
            case "visit","call","leave","escape" -> custody(r);
            case "recognize" -> {
                r.need(Perm.COURT_ORDERS);
                int id = r.positive(1);
                p.db().query(r.sender,db -> Db.row(db,"SELECT nation_id,verdict FROM gov_cases WHERE id=? AND sealed=0 AND expunged=0 AND verdict IS NOT NULL",id),
                    cs -> r.attempt(() -> {
                        require(cs!=null && Db.i(cs,"nation_id")!=r.n.id,"No public foreign verdict.");
                        Nation other = p.nations().get(Db.i(cs,"nation_id"));
                        r.record(id,null,other.id,other.group+" "+Db.s(cs,"verdict"),"active",0);
                        p.announce(r.n,"Foreign verdict recognized: #"+id);
                    }));
            }
            case "testify" -> {
                Entry e = r.get(1,"summon");
                require(r.me.equals(e.subject()),"Only the summoned witness can testify.");
                String body = r.text(2);
                p.db().exec(db -> Db.insert(db,"INSERT INTO gov_case_filings (case_id,author,party,template,body) VALUES(?,?,'witness','WITNESS_TESTIMONY',?)",
                    e.ref(),e.detail().equals("protected")?new UUID(0,0):r.me,body));
                c.change(e,"testified");
                r.notify(e.actor(),"Witness responded in case #"+e.ref());
                r.ok("Testimony filed.");
            }
            default -> {
                Entry e = switch (r.action) {
                    case "agree","accept" -> r.get(1,"plea");
                    case "complete","revoke" -> r.get(1,"probation","parole","suspend","service","restrict");
                    default -> null;
                };
                r.fetch("gov_cases",e==null?r.positive(1):e.ref(),cs -> decide(r,cs,e));
            }
        }
    }

    private void decide(Request r, Map<String,Object> cs, Entry e) {
        int id = Db.i(cs,"id");
        Nation n = r.n;
        UUID defendant = Db.u(cs,"defendant");
        String state = Db.s(cs,"status");
        boolean open = Set.of("filed","assigned","in_session").contains(state);
        boolean prosecutor = r.me.equals(Db.u(cs,"prosecutor"));
        boolean judge = r.me.equals(Db.u(cs,"judge"));
        boolean criminal = "trial".equals(cs.get("kind"));
        require(!Db.b(cs,"expunged") && (e == null || c.rows.get(e.id())==e),"Record changed.");
        switch (r.action) {
            case "join" -> {
                require(n.flag("class_actions") && Justice.civil(cs) && open && Justice.party(cs,r.me)==null && !Db.b(cs,"sealed"),"Only open public civil suits accept additional claimants.");
                require(c.active(n,"join").noneMatch(x -> x.ref()==id && r.me.equals(x.actor())),"Already joined.");
                r.record(id,r.me,0,"Class claimant","active",0);
                r.notify(Db.u(cs,"prosecutor"),r.actor.getName()+" joined the class in #"+id+". Damages split equally.");
                return;
            }
            case "theory","warcrime" -> {
                require(prosecutor && criminal && state.equals("draft"),"Use your draft criminal case.");
                if (r.action.equals("warcrime")) {
                    int war = r.positive(2);
                    String details = r.text(3);
                    p.db().query(r.sender,db -> Db.update(db,"INSERT INTO gov_case_filings(case_id,author,party,template,body) SELECT ?,?,'prosecution','WAR_CRIME',? FROM gov_wars WHERE id=? AND (attacker=? OR defender=?)",
                        id,r.me,"War #"+war+": "+details,war,n.id,n.id), k -> r.ok(k>0?"War crime filed. Attach the relevant code charge.":"No matching war."));
                } else {
                    String code = r.word(2), theory = r.word(3);
                    require(Set.of("attempt","conspiracy","completed").contains(theory),r.syntax());
                    p.db().query(r.sender,db -> Db.update(db,"UPDATE gov_case_charges SET theory=? WHERE case_id=? AND code=?",theory,id,code),
                        k -> r.ok(k>0?"Charge updated.":"No matching charge."));
                }
                return;
            }
            case "plea" -> {
                require(criminal && open && prosecutor,"Requires the prosecutor of an open criminal case.");
                int units = r.num(2), fine = r.num(3);
                require(units <= n.number("max_sentence") && (fine==0 || n.flag("fines_enabled")),"Outside sentencing limits.");
                Entry deal = r.record(id,defendant,units,String.valueOf(fine),"pending",72*HOUR);
                r.notify(defendant,"Plea offer #"+deal.id()+" in case #"+id+": guilty, "+units+" "+n.setting("penalty_unit")+", fine "+fine+". /civic "+n.group+" agree "+deal.id());
                return;
            }
            case "agree" -> {
                require(open && e.pending() && defendant.equals(r.me),"Only this defendant can agree.");
                c.change(e,"active");
                r.notify(e.actor(),"Plea #"+e.id()+" accepted by defendant.");
                if (cs.get("judge")!=null) r.notify(Db.u(cs,"judge"),"Plea #"+e.id()+" awaits review. /civic "+n.group+" accept "+e.id());
                r.ok("Agreed. Awaiting the judge.");
                return;
            }
            case "expunge" -> {
                r.need(Perm.COURT_ORDERS);
                require(!defendant.equals(r.me) && criminal && Set.of("sentenced","pardoned","reversed","closed").contains(state)
                    && Db.t(cs,"verdict_at")!=null && System.currentTimeMillis()-Db.t(cs,"verdict_at").getTime()>=n.number("expunge_days")*DAY
                    && !p.prisons().isConfined(defendant),"The case does not qualify for expungement.");
                p.db().exec(db -> Db.update(db,"UPDATE gov_cases SET sealed=TRUE,expunged=TRUE WHERE id=?",id));
                r.ok("Court record expunged from the docket.");
                return;
            }
        }
        require(judge && !Set.of("reversed","dismissed","pardoned","settled").contains(state),"Requires the presiding judge and an operative case.");
        if (r.action.equals("release")) {
            r.need(Perm.PRETRIAL_RELEASE);
            String reason = r.text(2);
            var held = p.prisons().confinementOf(defendant);
            require(open && criminal && held!=null && held.nationId==n.id && held.kind.equals("detention") && Objects.equals(held.caseId,id),"No detention linked to this open case.");
            p.prisons().release(held.id,reason);
            r.record(id,defendant,0,reason,"released",0);
            return;
        }
        r.need(Perm.COURT_ORDERS);
        switch (r.action) {
            case "accept" -> {
                require(e.live() && open && criminal && defendant.equals(e.subject()),"Requires an agreed plea before verdict.");
                int fine = Integer.parseInt(e.detail());
                p.db().query(r.sender,conn -> Db.transaction(conn,db -> { int entered = Db.update(db,"UPDATE gov_cases SET status='verdict',verdict='guilty',verdict_at=NOW() WHERE id=? AND judge=? AND status IN ('assigned','in_session') AND ? <= (SELECT COALESCE(SUM(max_days),0) FROM gov_case_charges WHERE case_id=?) AND ? <= (SELECT COALESCE(SUM(max_fine),0) FROM gov_case_charges WHERE case_id=?)",
                    id,r.me,e.amount(),id,fine,id); if (entered>0) Verdicts.markAll(db,id,null,"guilty","plea deal"); return entered; }),changed -> {
                        if (changed==0) { Msg.err(r.sender,"Case changed or deal exceeds charged penalties."); return; }
                        c.change(e,"approved");
                        r.notify(defendant,"Plea approved in case #"+id);
                        r.ok("Guilty plea entered. Sentence with /case sentence "+id+" "+e.amount()+" any <cell or none> "+fine);
                    });
            }
            case "seal" -> {
                require(Set.of("on","off").contains(r.word(2)),r.syntax());
                p.db().exec(db -> Db.update(db,"UPDATE gov_cases SET sealed=? WHERE id=?",r.word(2).equals("on"),id));
                r.ok("Seal updated.");
            }
            case "summon" -> {
                require(open && Set.of("protected","normal").contains(r.word(3)),r.syntax());
                UUID witness = r.person(2);
                Entry s = r.record(id,witness,0,r.word(3),"active",7*DAY);
                r.notify(witness,"Subpoena in case #"+id+". /civic "+n.group+" testify "+s.id()+" <testimony>");
            }
            case "contempt" -> {
                UUID u = r.person(2);
                int fine = r.positive(3);
                require(open && !r.me.equals(u) && fine<=n.number("contempt_max"),"Check contempt cap and case status.");
                Entry order = r.record(id,u,fine,r.text(4),"ordered",0);
                p.treasury().charge(n,id,u,fine,null,"contempt","contempt:"+order.id());
            }
            case "restrict" -> {
                int plot = r.positive(2);
                require((open || Set.of("verdict","judgment","sentenced").contains(state)) && p.land().plots(n).stream().anyMatch(x -> x.id==plot), "Check case and local plot.");
                r.record(id,defendant,plot,"Plot #"+plot,"active",r.positive(3)*HOUR);
                r.notify(defendant,"You are barred from plot #"+plot+" for "+r.num(3)+" hours.");
            }
            case "sentence" -> {
                require(n.flag("exile_sentences") && criminal && "guilty".equals(cs.get("verdict")) && Set.of("sentenced","verdict").contains(state),"Requires an enabled exile sentence after conviction.");
                c.foreign.remove(r,defendant,id);
            }
            case "service","probation","parole","suspend" -> {
                boolean suspend = r.action.equals("suspend");
                require(criminal && (suspend || n.flag("conditional_release")) && "guilty".equals(cs.get("verdict")),"Requires a conviction and conditional release.");
                int hours = r.positive(2);
                String terms = r.text(3);
                var h = p.prisons().confinementOf(defendant);
                boolean custodial = Set.of("parole","suspend").contains(r.action);
                require(custodial ? h!=null && Objects.equals(h.caseId,id) && h.kind.equals("sentence") : state.equals("verdict"),
                    "Parole and suspension follow prison sentencing. Service and probation replace sentencing.");
                if (suspend) {
                    String refused = Justice.suspendError(n,h.required);
                    require(refused==null,refused);
                }
                // The law under a charge can rule a suspended sentence out.
                p.db().query(r.sender,db -> suspend ? Db.count(db,"SELECT COUNT(*) FROM gov_case_charges WHERE case_id=? AND verdict='guilty' AND suspendable=FALSE",id) : 0,barred -> r.attempt(() -> {
                require(barred==0,"The law does not let a sentence for one of these charges be suspended.");
                require(!custodial || p.prisons().confinementOf(defendant)==h,"Custody changed.");
                int remaining = custodial ? (int)Math.min(Integer.MAX_VALUE,Math.max(1,h.required-h.served)) : 0;
                Entry order = r.record(id,defendant,remaining,(custodial?h.cellId+" "+h.mode+" ":"")+terms,"active",hours*HOUR);
                p.db().exec(db -> Db.update(db,"UPDATE gov_cases SET status='sentenced' WHERE id=?",id));
                p.justice().conclude(id,r.action);
                p.nations().removeConvicted(n,defendant);
                r.notify(defendant,r.action+" #"+order.id()+" for "+hours+"h: "+terms);
                }));
            }
            case "complete","revoke" -> {
                boolean revoke = r.action.equals("revoke");
                require(e.live() && !"reversed".equals(state) && !"pardoned".equals(state),"This order is closed.");
                String reason = revoke ? r.text(2) : "completed";
                if (revoke && !e.kind().equals("restrict")) {
                    if (e.amount()>0) {
                        String[] parts = e.detail().split(" ",3);
                        var cell = p.prisons().byId(n,Integer.parseInt(parts[0]));
                        require(cell!=null && !p.prisons().isConfined(defendant),"Original cell unavailable or defendant in custody.");
                        p.prisons().confine(n,id,defendant,cell,e.amount(),parts[1],"sentence",r.me);
                    } else p.db().exec(db -> Db.update(db,"UPDATE gov_cases SET status='verdict' WHERE id=?",id));
                }
                c.change(e,revoke?"revoked":"completed");
                r.notify(defendant,"Order #"+e.id()+": "+reason);
                r.ok("Order closed.");
            }
            default -> throw new IllegalArgumentException(r.syntax());
        }
    }
}
