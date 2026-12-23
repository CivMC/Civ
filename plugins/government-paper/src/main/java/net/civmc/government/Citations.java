package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Tickets (citations) for minor offences. Only code sections the law marks as ticketable (bill option
 * "ticket &lt;amount&gt;") can be ticketed, for exactly the amount the law sets. An officer with ISSUE_CITATION writes
 * the ticket (in person, if the constitution requires it). The person can pay it, or contest it, which opens an
 * ordinary criminal case for that section with the officer as complainant; the court decides. A ticket neither paid
 * nor contested by the deadline becomes a fine. Every ticket names its officer on the public record.
 */
final class Citations {

    private final GovernmentPlugin plugin;

    Citations(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void command(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor a = Actor.of(sender);
        Integer id = Msg.num(args, 1);
        switch (sub) {
            case "issue" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                UUID target = Msg.uuid(Msg.arg(args, 2));
                String code = Legislature.code(Msg.arg(args, 3));
                String note = Msg.rest(args, 4);
                if (n == null || !plugin.nations().check(a, n, Perm.ISSUE_CITATION)) {
                    return;
                }
                if (!n.flag("citations_enabled")) {
                    Msg.err(sender, n.group + " does not use tickets.");
                    return;
                }
                if (target == null || code == null || target.equals(a.getUniqueId())) {
                    Msg.usage(sender, "/ticket issue <nation> <player> <code> [note]");
                    return;
                }
                if (n.flag("citation_requires_presence")) {
                    Player officer = a.ingame();
                    Player person = Bukkit.getPlayer(target);
                    if (officer == null) {
                        return;
                    }
                    if (person == null || !person.getWorld().equals(officer.getWorld()) || person.getLocation().distance(officer.getLocation()) > n.number("citation_range")) {
                        Msg.err(sender, "You must be within " + n.number("citation_range") + " blocks of " + Msg.name(target) + " to write a ticket.");
                        return;
                    }
                    if (n.setting("arrest_jurisdiction").equals("own_land") && !plugin.land().onNationLand(n, person.getLocation())) {
                        Msg.err(sender, Msg.name(target) + " is not on " + n.group + "'s registered land.");
                        return;
                    }
                }
                Timestamp contestBy = new Timestamp(System.currentTimeMillis() + n.number("citation_contest_hours") * 3_600_000L);
                plugin.db().query(sender, c -> {
                    if (Db.count(c, "SELECT COUNT(*) FROM gov_citations WHERE nation_id=? AND officer=? AND created > NOW() - INTERVAL 1 DAY", n.id, a.getUniqueId())
                        >= n.number("max_citations_per_day")) {
                        return "!You have written " + n.number("max_citations_per_day") + " tickets today, the most " + n.group + " allows.";
                    }
                    Map<String, Object> s = Db.row(c, "SELECT * FROM gov_sections WHERE nation_id=? AND code=? AND status='active'", n.id, code);
                    if (s == null || s.get("ticket_fine") == null) {
                        return "!" + (s == null ? "No section " + code + " is in force." : !Db.b(s, "offence") ? "Section " + code + " is a rule, not an offence." : "Section " + code + " is not ticketable under the law; it needs a full case.");
                    }
                    int cid = Db.insert(c, "INSERT INTO gov_citations (nation_id, section_id, code, label, player, officer, amount, note, status, contest_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'issued', ?)",
                        n.id, Db.i(s, "id"), code, Legislature.label(s), target, a.getUniqueId(), Db.i(s, "ticket_fine"), note.isEmpty() ? null : note, contestBy);
                    Db.log(c, n.id, "TICKET", a.getUniqueId(), target, "Ticket #" + cid + " to " + Msg.name(target) + " for " + Legislature.label(s) + " (" + Db.i(s, "ticket_fine") + ")");
                    return cid + "|" + Legislature.label(s) + "|" + Db.i(s, "ticket_fine");
                }, result -> {
                    if (result.startsWith("!")) {
                        Msg.err(sender, result.substring(1));
                        return;
                    }
                    String[] r = result.split("\\|");
                    Msg.ok(sender, "Ticket #" + r[0] + " written to " + Msg.name(target) + ".");
                    plugin.notices().player(target, n, "<red>You were ticketed</red> by " + esc(a.getName()) + " for <white>" + esc(r[1]) + "</white>: "
                        + Treasury.money(n, Integer.parseInt(r[2])) + (note.isEmpty() ? "" : " (" + esc(note) + ")") + ". Pay with /ticket pay " + r[0]
                        + " or contest it in court with /ticket contest " + r[0] + " before " + Msg.date(contestBy) + "; otherwise it becomes a fine.", true);
                });
            }
            case "pay" -> withTicket(sender, id, (n, t) -> {
                Player p = a == null ? null : a.ingame();
                if (p == null || !p.getUniqueId().toString().equals(Db.s(t, "player")) || !"issued".equals(Db.s(t, "status"))) {
                    Msg.err(sender, "You can pay your own open tickets in game: /ticket pay <id>");
                    return;
                }
                int remaining = Db.i(t, "amount") - Db.i(t, "paid");
                plugin.treasury().deposit(n, p, remaining, "ticket", "Ticket #" + id + " paid by " + p.getName(), "ticket:" + id + ":" + Db.i(t, "paid"), moved -> {
                    if (moved == 0) {
                        Msg.err(sender, "You have nothing to pay with, or " + n.group + "'s treasury vaults are missing or full.");
                        return;
                    }
                    boolean done = moved >= remaining;
                    plugin.db().exec(c -> Db.update(c, "UPDATE gov_citations SET paid=paid+?, status=IF(paid>=amount,'paid',status) WHERE id=?", moved, id));
                    Msg.ok(sender, "Paid " + Treasury.money(n, moved) + (done ? ". Ticket closed." : "; " + Treasury.money(n, remaining - moved) + " left."));
                });
            });
            case "contest" -> withTicket(sender, id, (n, t) -> {
                if (a == null || !a.getUniqueId().toString().equals(Db.s(t, "player")) || !"issued".equals(Db.s(t, "status")) || Db.i(t, "paid") > 0) {
                    Msg.err(sender, "You can contest your own unpaid open ticket: /ticket contest <id>");
                    return;
                }
                if (Db.t(t, "contest_by").getTime() < System.currentTimeMillis()) {
                    Msg.err(sender, "The deadline to contest this ticket has passed.");
                    return;
                }
                // The ticketed conduct is one incident; contesting it can open one case only.
                Incidents.Report incident = plugin.incidents().create(n, Db.u(t, "player"), null, Db.u(t, "officer"), "ticket",
                    Db.t(t, "created").getTime(), "Ticket #" + id + ": " + Db.s(t, "label"));
                Justice.Court court = plugin.justice().routeCourt(n, null, "trial", 0);
                plugin.db().query(sender, c -> {
                    if (Db.update(c, "UPDATE gov_citations SET status='contested' WHERE id=? AND status='issued' AND paid=0", id) != 1) {
                        return -1;
                    }
                    int caseId = Db.insert(c, "INSERT INTO gov_cases (nation_id, kind, defendant, prosecutor, status, bench, relief, court, submitted_at, offense_at, incident_id) VALUES (?, 'trial', ?, ?, 'filed', TRUE, ?, ?, CURRENT_TIMESTAMP, ?, ?)",
                        n.id, Db.s(t, "player"), Db.s(t, "officer"), "The fine set by law for this ticket (" + Db.i(t, "amount") + "), per ticket #" + id + ".",
                        court == null ? null : court.name, Db.t(t, "created"), incident.id());
                    Map<String, Object> s = Db.row(c, "SELECT * FROM gov_sections WHERE id=?", Db.i(t, "section_id"));
                    Db.update(c, "INSERT INTO gov_case_charges (case_id, section_id, code, label, min_days, max_days, min_fine, max_fine, jury, convict_percent, bailable) VALUES (?, ?, ?, ?, 0, 0, ?, ?, ?, ?, ?)",
                        caseId, Db.i(t, "section_id"), Db.s(t, "code"), Db.s(t, "label"), Db.i(t, "amount"), Db.i(t, "amount"),
                        s == null ? null : Db.s(s, "jury"), s == null ? null : s.get("convict_percent"), true);
                    Verdicts.seat(c, n, caseId, true);
                    Db.update(c, "UPDATE gov_citations SET case_id=? WHERE id=?", caseId, id);
                    Db.log(c, n.id, "TICKET_CONTESTED", a.getUniqueId(), Db.u(t, "officer"), "Ticket #" + id + " contested: case #" + caseId);
                    return caseId;
                }, caseId -> {
                    if (caseId < 0) {
                        Msg.err(sender, "Ticket #" + id + " is no longer open to contest.");
                        return;
                    }
                    plugin.justice().autoAssign(n, caseId);
                    Msg.ok(sender, "Contested. Case #" + caseId + " is filed; the officer must prove the offence. A judge will take it.");
                    plugin.notices().player(Db.u(t, "officer"), n, "Ticket #" + id + " was contested; you are the complainant in case #" + caseId + ".", true);
                    for (UUID judge : plugin.nations().holdersOf(n, Perm.JUDGE)) {
                        plugin.notices().player(judge, n, "Contested ticket: case #" + caseId + " awaits a judge (/case take " + caseId + ").", false);
                    }
                });
            });
            case "void" -> withTicket(sender, id, (n, t) -> {
                boolean issuer = a != null && a.getUniqueId().toString().equals(Db.s(t, "officer"));
                if (!"issued".equals(Db.s(t, "status")) || !(issuer || plugin.nations().has(n, a.getUniqueId(), Perm.JUDGE) || plugin.nations().has(n, a.getUniqueId(), Perm.PARDON))) {
                    Msg.err(sender, "The issuing officer, a judge or a pardoner can void an open ticket.");
                    return;
                }
                String reason = Msg.rest(args, 2);
                plugin.db().exec(c -> {
                    Db.update(c, "UPDATE gov_citations SET status='voided' WHERE id=?", id);
                    Db.log(c, n.id, "TICKET_VOIDED", a.getUniqueId(), Db.u(t, "player"), "Ticket #" + id + (reason.isEmpty() ? "" : ": " + reason));
                });
                if (Db.i(t, "paid") > 0) {
                    plugin.treasury().accrue(n, "ticketrefund:" + id, "refund", Db.u(t, "player"), Db.i(t, "paid"), "Refund of voided ticket #" + id,
                        () -> plugin.treasury().payNowOrOwe(n, Db.u(t, "player"), "ticket refund"));
                }
                plugin.notices().player(Db.u(t, "player"), n, "Your ticket #" + id + " was voided.", true);
                Msg.ok(sender, "Voided.");
            });
            case "list" -> {
                Nation n = args.length > 1 ? plugin.nations().require(sender, args[1]) : null;
                if (a == null || (args.length > 1 && n == null)) {
                    return;
                }
                boolean all = n != null && (plugin.nations().has(n, a.getUniqueId(), Perm.ISSUE_CITATION) || plugin.nations().has(n, a.getUniqueId(), Perm.JUDGE));
                plugin.db().query(sender, c -> all ? Db.rows(c, "SELECT * FROM gov_citations WHERE nation_id=? ORDER BY id DESC LIMIT 20", n.id)
                    : Db.rows(c, "SELECT * FROM gov_citations WHERE player=? ORDER BY id DESC LIMIT 20", a.getUniqueId()), rows -> {
                    StringBuilder out = new StringBuilder("<gold>" + (all ? "Tickets of " + esc(n.group) : "Your tickets") + "</gold>");
                    for (Map<String, Object> t : rows) {
                        out.append("\n<white>#").append(Db.i(t, "id")).append(" ").append(esc(Msg.name(Db.s(t, "player")))).append("</white> <gray>").append(esc(Db.s(t, "label")))
                            .append(", ").append(Db.i(t, "paid")).append("/").append(Db.i(t, "amount")).append(", ").append(Db.s(t, "status"))
                            .append(", by ").append(esc(Msg.name(Db.s(t, "officer")))).append(Db.s(t, "status").equals("issued") ? ", contest by " + Msg.date(Db.t(t, "contest_by")) : "");
                    }
                    Msg.send(sender, out.toString());
                });
            }
            default -> Msg.usage(sender, "Officers: /ticket issue <nation> <player> <code> [note]  (only for sections the law marks ticketable)",
                "You: /ticket pay <id>  |  /ticket contest <id>  (goes to court)  |  /ticket list", "Officer, judge or pardoner: /ticket void <id> [reason]",
                "Unpaid and uncontested tickets become fines after the deadline.");
        }
    }

    private interface TicketHandler {
        void handle(Nation n, Map<String, Object> t);
    }

    private void withTicket(CommandSender sender, Integer id, TicketHandler handler) {
        if (id == null) {
            Msg.err(sender, "Give a ticket number.");
            return;
        }
        plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_citations WHERE id=?", id), t -> {
            Nation n = t == null ? null : plugin.nations().get(Db.i(t, "nation_id"));
            if (n == null) {
                Msg.err(sender, "No ticket #" + id + ".");
                return;
            }
            if (Nations.fenced(sender, n)) {
                return;
            }
            handler.handle(n, t);
        });
    }

    /** Every minute: tickets neither paid nor contested by their deadline become fines. */
    void tick() {
        plugin.db().query(null, c -> {
            List<Map<String, Object>> due = Db.rows(c, "SELECT * FROM gov_citations WHERE status='issued' AND contest_by < CURRENT_TIMESTAMP");
            for (Map<String, Object> t : due) {
                Db.update(c, "UPDATE gov_citations SET status='converted' WHERE id=?", Db.i(t, "id"));
            }
            return due;
        }, due -> {
            for (Map<String, Object> t : due) {
                Nation n = plugin.nations().get(Db.i(t, "nation_id"));
                int left = Db.i(t, "amount") - Db.i(t, "paid");
                if (n != null && left > 0) {
                    plugin.treasury().charge(n, null, Db.u(t, "player"), left, null, "fine", "ticket:" + Db.i(t, "id"));
                }
            }
        });
    }
}
