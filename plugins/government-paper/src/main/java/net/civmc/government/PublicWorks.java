package net.civmc.government;

import static net.civmc.government.Civic.*;
import net.civmc.government.Civic.Request;
import java.util.*;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import vg.civcraft.mc.namelayer.GroupManager;

final class PublicWorks {
    final Civic c;
    final GovernmentPlugin p;
    PublicWorks(Civic c) { this.c = c; p = c.plugin; }

    void pay(Nation n, Entry e, UUID who, int amount, String reason) {
        if (amount>0) p.treasury().accrue(n,"civic:"+e.id()+":"+who,"civic",who,amount,reason+" #"+e.id(),
            () -> p.treasury().payNowOrOwe(n,who,reason));
    }

    static int percent(int amount,int rate) {
        return (int)((long)amount*Math.min(100,Math.max(0,rate))/100);
    }

    private void transfer(Land.Plot plot,UUID owner) {
        plot.owner = owner==null ? null : owner.toString();
        plot.ownerType = owner==null ? "nation":"player";
        String type = plot.ownerType;
        p.db().exec(db -> Db.update(db,"UPDATE gov_plots SET owner_type=?,owner=? WHERE id=?",type,owner,plot.id));
    }

    private boolean inactive(Nation n,UUID owner) {
        var offline = Bukkit.getOfflinePlayer(owner);
        return !offline.isOnline() && (offline.isBanned() || (offline.getLastSeen()>0 &&
            System.currentTimeMillis()-offline.getLastSeen() >= Math.max(1,n.number("inactive_days"))*DAY));
    }

    void run(Request r) {
        Nation n = r.n;
        if ("Land".equals(Civic.area.get(r.action))) { land(r); return; }
        switch (r.action) {
            case "tariff" -> {
                int value = r.positive(1);
                String goods = r.text(2);
                int duty = percent(value,n.number("tariff_percent"));
                Entry declared = r.record(0,r.me,duty,goods+" (declared value "+value+")","declared",0);
                if (duty>0) p.treasury().charge(n,null,r.me,duty,null,"tariff","tariff:"+declared.id());
            }
            case "license" -> {
                r.need(Perm.TRADE_INSPECTOR);
                UUID u = r.person(1);
                String activity = r.text(3);
                String type = activity.toLowerCase().replace(' ','_');
                require(!u.equals(r.me),"Another inspector has to license you.");
                require(!Licenses.types(p.taxes().rules(n)).contains(type),"The law sets the fee and length of this licence, so they apply for it: /license apply "+n.group+" "+type);
                r.record(0,u,0,activity,"active",DAY*r.positive(2));
                r.notify(u,"Licence issued: "+activity);
            }
            case "contract","project" -> {
                r.need(Perm.PROCUREMENT);
                r.record(0,null,r.positive(1),r.text(2),"active",0);
            }
            case "bid" -> {
                r.citizen();
                Entry job = r.get(1,"contract");
                require(!job.actor().equals(r.me) && job.subject()==null && r.positive(2)<=job.amount(),"Closed, over budget or conflict of interest.");
                r.record(job.id(),job.actor(),r.num(2),r.text(3),"pending",0);
            }
            case "award" -> {
                r.need(Perm.PROCUREMENT);
                Entry bid = r.get(1,"bid"), job = c.rows.get(bid.ref());
                require(job.live() && job.subject()==null && !bid.actor().equals(r.me),"Already awarded or self-dealing.");
                c.save(new Entry(job.id(),n.id,job.kind(),bid.id(),job.actor(),bid.actor(),bid.amount(),job.detail(),"active",job.created(),0));
                c.all(n,"bid").filter(x -> x.ref()==job.id()).toList().forEach(x -> c.change(x,x==bid?"won":"lost"));
                r.notify(bid.actor(),"Contract #"+job.id()+" awarded. File completion evidence with /civic "+n.group+" deliver "+job.id()+" <evidence>.");
                r.ok("Awarded.");
            }
            case "deliver" -> {
                Entry job = r.get(1,"contract");
                require(r.me.equals(job.subject()) && job.live(),"Only the awarded contractor can deliver.");
                r.record(job.id(),job.actor(),job.amount(),r.text(2),"delivered",0);
                c.change(job,"pending");
                r.notify(job.actor(),"Contract #"+job.id()+" awaits acceptance and payment.");
            }
            case "pay","milestone","subsidy" -> {
                r.need(Perm.PROCUREMENT);
                if (r.action.equals("subsidy")) {
                    int amount = r.positive(2);
                    String reason = r.text(3);
                    r.fetch("gov_businesses",r.positive(1),b -> {
                        UUID owner = Db.u(b,"owner");
                        require("active".equals(b.get("status")) && !r.me.equals(owner),"Needs an independent active business.");
                        pay(n,r.record(Db.i(b,"id"),owner,amount,reason,"awarded",0),owner,amount,reason);
                    });
                } else if (r.action.equals("pay")) {
                    Entry job = r.get(1,"contract");
                    require(job.pending() && !r.me.equals(job.subject()),"Needs delivery and independent approval.");
                    pay(n,c.change(job,"accepted"),job.subject(),job.amount(),job.detail());
                    r.ok("Payment authorized.");
                } else {
                    Entry job = r.get(1,"project");
                    UUID u = r.person(2);
                    int amount = r.positive(3);
                    long used = c.all(n,"milestone").filter(x -> x.ref()==job.id()).mapToLong(Entry::amount).sum();
                    require(!r.me.equals(u) && used+amount<=job.amount(),"Conflict or project budget exceeded.");
                    pay(n,r.record(job.id(),u,amount,r.text(4),"approved",0),u,amount,job.detail());
                    if (used+amount==job.amount()) c.change(job,"completed");
                }
            }
            case "inspect" -> {
                r.need(Perm.TRADE_INSPECTOR);
                r.fetch("gov_businesses",r.positive(1),b -> {
                    UUID u = Db.u(b,"owner");
                    String field = r.word(2);
                    require("active".equals(b.get("status")) && !u.equals(r.me) && Set.of("price","wage").contains(field),r.syntax());
                    int amount = r.num(3);
                    boolean issue = field.equals("price") ? n.number("price_cap")>0 && amount>n.number("price_cap") : amount<n.number("minimum_wage");
                    String required = n.setting("license_required");
                    boolean missing = !"none".equals(required) && required.equalsIgnoreCase(Db.s(b,"type")) &&
                        c.active(n,"license").noneMatch(x -> u.equals(x.subject()) && required.equalsIgnoreCase(x.detail()));
                    List<String> lacking = new ArrayList<>(p.licenses().missing(n,u,Db.s(b,"type"),false));
                    if (missing && !Licenses.types(p.taxes().rules(n)).contains(required.toLowerCase())) lacking.add(required);
                    missing = !lacking.isEmpty();
                    int fine = issue?n.number("trade_fine"):0;
                    lacking.forEach(x -> p.licenses().violation(n,r.me,u,x.toLowerCase(),"found at an inspection of "+Db.s(b,"name")));
                    Entry report = r.record(Db.i(b,"id"),u,fine,field+" "+amount+(missing?" missing licence: "+String.join(", ",lacking):""),issue||missing?"violation":"clear",0);
                    if (fine>0) p.treasury().charge(n,null,u,fine,null,"trade","inspect:"+report.id());
                });
            }
            case "welfare" -> {
                r.citizen();
                int need = n.number("welfare_floor") - Treasury.count(r.player().getInventory(),Treasury.currency(n));
                require(need>0 && c.find(n,"welfare",r.me)==null,"Above the asset floor, disabled or already paid this period.");
                pay(n,r.record(0,r.me,need,r.text(1),"active",Math.max(1,n.number("welfare_hours"))*HOUR),r.me,need,"Welfare");
            }
            case "will" -> {
                r.citizen();
                UUID beneficiary = r.person(1);
                require(!r.me.equals(beneficiary) && p.nations().isCitizen(n,beneficiary),"Choose another citizen.");
                c.active(n,"will").filter(x -> r.me.equals(x.actor())).toList().forEach(x -> c.change(x,"superseded"));
                r.record(0,beneficiary,0,"Estate including debts","active",0);
            }
            case "inherit" -> {
                UUID u = r.person(1);
                Entry will = c.active(n,"will").filter(x -> u.equals(x.actor()) && r.me.equals(x.subject())).findFirst().orElse(null);
                require(will!=null && inactive(n,u),"Only the designated heir of an inactive or banned player can accept.");
                c.change(will,"accepted");
                p.land().plots(n).stream().filter(x -> u.toString().equals(x.owner)).forEach(x -> transfer(x,r.me));
                p.land().inherit(n,u,r.me);
                p.db().exec(db -> Db.update(db,"UPDATE gov_fines SET player=? WHERE nation_id=? AND player=? AND status IN ('unpaid','overdue')",r.me,n.id,u));
                r.ok("Estate accepted including open debts.");
            }
            case "bankruptcy" -> {
                if (r.word(1).equals("personal")) r.record(0,r.me,0,r.text(2),"pending",0);
                else r.fetch("gov_businesses",r.positive(1),b -> {
                    require(r.me.equals(Db.u(b,"owner")),"Only the owner may petition.");
                    r.record(Db.i(b,"id"),r.me,0,r.text(2),"pending",0);
                });
            }
            case "discharge" -> {
                r.need(Perm.JUDGE);
                Entry petition = r.get(1,"bankruptcy");
                require(!r.me.equals(petition.actor()),"Independent review required.");
                int rate = percent(100,n.number("bankruptcy_percent"));
                c.change(petition,"granted");
                p.db().exec(db -> {
                    if (petition.ref()==0) Db.update(db,"UPDATE gov_fines SET amount=amount-FLOOR((amount-paid)*?/100),status=IF(amount<=paid,'waived',status) WHERE nation_id=? AND player=? AND kind IN ('rent','judgment','costs') AND status IN ('unpaid','overdue')",rate,n.id,petition.actor());
                    else Db.update(db,"UPDATE gov_tax_bills SET amount=amount-FLOOR((amount-paid)*?/100),status=IF(amount<=paid,'waived',status) WHERE nation_id=? AND payer=? AND kind='business' AND status IN ('unpaid','delinquent')",rate,n.id,petition.actor());
                });
                r.notify(petition.actor(),"Bankruptcy granted. "+rate+"% of eligible debts discharged.");
                r.ok("Granted.");
            }
            default -> throw new IllegalArgumentException(r.syntax());
        }
    }

    private void land(Request r) {
        Nation n = r.n;
        Entry sale = r.action.equals("buy") ? r.get(1,"sell") : null;
        int id = sale==null?r.positive(1):sale.ref();
        var plot = p.land().plots(n).stream().filter(x -> x.id==id).findFirst().orElse(null);
        require(plot!=null,"No active plot.");
        UUID owner = p.land().taxpayer(plot);
        if (!Set.of("share","buy","sell").contains(r.action)) r.need(Perm.LAND_OFFICER);
        switch (r.action) {
            case "share" -> {
                require(r.me.equals(owner),"Only the title holder may grant access.");
                UUID u = r.person(2);
                String kind = r.word(3);
                require(Set.of("coowner","easement","remove").contains(kind),r.syntax());
                c.active(n,"share").filter(x -> x.ref()==id && u.equals(x.subject())).toList().forEach(x -> c.change(x,"revoked"));
                r.record(id,u,0,kind,kind.equals("remove")?"revoked":"active",0);
            }
            case "sell" -> {
                require(r.me.equals(owner) && "player".equals(plot.ownerType),"Requires personal ownership.");
                UUID buyer = r.person(2);
                require(!buyer.equals(owner),"Choose another player.");
                String barred = p.immigration().refused(n,buyer,"own_land");
                require(barred==null,barred);
                if (!p.land().freeTransfer(n,plot,r.me)) {
                    r.record(id,buyer,r.positive(3),plot.name,"review",7*DAY);
                    p.land().askTransfer(n,plot,r.me,Msg.name(buyer));
                    return;
                }
                Entry offer = r.record(id,buyer,r.positive(3),plot.name,"pending",DAY);
                r.notify(buyer,"Plot #"+id+" offered for "+offer.amount()+". /civic "+n.group+" buy "+offer.id());
            }
            case "buy" -> {
                Player buyer = r.player();
                require(sale.pending() && r.me.equals(sale.subject()) && sale.actor().equals(owner),"Offer expired or not yours.");
                require(Treasury.count(buyer.getInventory(),Treasury.currency(n))>=sale.amount(),"Carry the full price.");
                c.change(sale,"processing");
                p.treasury().deposit(n,buyer,sale.amount(),"land_sale",plot.name,"sale:"+sale.id(),moved -> {
                    if (moved!=sale.amount() || !owner.equals(p.land().taxpayer(plot)) || !plot.status.equals("active")) {
                        pay(n,sale,r.me,moved,"Sale refund");
                        c.change(sale,"cancelled");
                        r.ok("Sale cancelled. Any partial payment is refundable via /salary collect.");
                        return;
                    }
                    transfer(plot,r.me);
                    c.change(sale,"sold");
                    pay(n,sale,owner,moved-percent(moved,n.number("transfer_percent")),"Land sale");
                    r.ok("Transferred.");
                });
            }
            case "domain" -> {
                require(owner!=null && !owner.equals(r.me) && r.positive(2)>=plot.value,"Pay at least the assessment and avoid self-payment.");
                Entry decision = r.record(id,owner,r.num(2),r.text(3),"ordered",0);
                pay(n,decision,owner,decision.amount(),"Eminent domain compensation");
                transfer(plot,null);
                r.notify(owner,"Plot #"+id+" acquired by the nation. Compensation "+decision.amount()+".");
            }
            case "permit" -> r.record(id,owner,0,r.text(3),"active",DAY*r.positive(2));
            case "zoning" -> {
                String use = r.word(2);
                require(owner!=null && Taxes.ZONES.contains(use) && !owner.equals(r.me),r.syntax());
                boolean violation = !use.equals(plot.zone) || (n.flag("permit_required") && c.active(n,"permit").noneMatch(x -> x.ref()==id));
                int fine = violation?n.number("zoning_fine"):0;
                Entry report = r.record(id,owner,fine,use,violation?"violation":"clear",0);
                if (fine>0) p.treasury().charge(n,null,owner,fine,null,"zoning","zoning:"+report.id());
            }
            case "abandon" -> {
                require(owner!=null && inactive(n,owner) && c.active(n,"will").noneMatch(x -> owner.equals(x.actor())),"Owner active or estate has an heir.");
                transfer(plot,null);
                r.record(id,owner,0,plot.name,"reverted",0);
            }
        }
    }
}
