package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.command.CommandSender;

/**
 * Treaties between nations, and extradition under them.
 *
 * <p>A NEGOTIATE_TREATY holder drafts a treaty, attaches clauses (extradition, defense, trade, custom text...),
 * invites other nations and sends it. Each nation's SIGN_TREATY holder signs or rejects; if that nation's constitution
 * says treaty_ratification=legislature, the signature goes to a legislative vote. Once every party has ratified, the
 * treaty is in force. Clauses like EXTRADITION_CRIMINAL and EXTRADITION_CIVIL switch on extradition requests between
 * the parties: the requesting nation names the person, the warrant or case, and its own cell; the holding nation's
 * EXTRADITE holder approves or denies. Approved, the person is transferred to the requesting nation's cell if already
 * in custody, or a warrant goes out so the holding nation's police can pick them up.
 */
final class Diplomacy {

    static final Map<String, String> CLAUSES = new LinkedHashMap<>();

    static {
        CLAUSES.put("EXTRADITION_CRIMINAL", "The parties shall surrender to one another persons wanted or charged under the other's criminal law.");
        CLAUSES.put("EXTRADITION_CIVIL", "The parties shall surrender to one another persons who fail to satisfy civil judgments of the other's courts.");
        CLAUSES.put("MUTUAL_DEFENSE", "An attack on one party shall be considered an attack on all, and each shall come to the others' defense.");
        CLAUSES.put("NON_AGGRESSION", "The parties shall not take up arms against one another.");
        CLAUSES.put("TRADE", "The parties grant one another free and fair trade.");
        CLAUSES.put("OPEN_BORDERS", "Citizens of each party may travel freely within the others' lands.");
        CLAUSES.put("RECOGNITION", "The parties recognise one another as sovereign nations and their governments as lawful.");
        CLAUSES.put("END_WAR", "The war between the parties is ended and peace is restored.");
        CLAUSES.put("REPARATIONS", "The paying party shall pay reparations to the receiving party.");
        CLAUSES.put("CESSION", "The listed lands are ceded to the receiving nation.");
        CLAUSES.put("ANNEXATION", "The absorbed nation is annexed by the surviving nation; its government is dissolved.");
        CLAUSES.put("MERGER", "The two nations are merged into the surviving nation; laws that do not conflict remain in force.");
        CLAUSES.put("CUSTOM", "");
    }

    private final GovernmentPlugin plugin;

    Diplomacy(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ /treaty

    void treatyCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor p = Actor.of(sender);
        Integer id = Msg.num(args, 1);
        switch (sub) {
            case "clauses" -> {
                StringBuilder out = new StringBuilder("<gold>Treaty clauses</gold>");
                CLAUSES.forEach((k, v) -> out.append("\n<white>").append(k).append("</white> <gray>").append(esc(v.isEmpty() ? "(your own text)" : v)));
                Msg.send(sender, out.toString());
            }
            case "create" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                String title = Msg.rest(args, 2);
                if (n == null || !plugin.nations().check(p, n, Perm.NEGOTIATE_TREATY)) {
                    return;
                }
                if (title.isEmpty() || title.length() > 128) {
                    Msg.usage(sender, "/treaty create <nation> <title>");
                    return;
                }
                plugin.db().query(sender, c -> {
                    int tid = Db.insert(c, "INSERT INTO gov_treaties (author_nation, title, author, status) VALUES (?, ?, ?, 'draft')", n.id, title, p.getUniqueId());
                    Db.update(c, "INSERT INTO gov_treaty_parties (treaty_id, nation_id, status) VALUES (?, ?, 'invited')", tid, n.id);
                    return tid;
                }, tid -> Msg.send(sender, "<green>Drafted treaty #" + tid + ".</green> <gray>Next:\n/treaty preamble " + tid + " <text>\n/treaty clause "
                    + tid + " EXTRADITION_CRIMINAL   (see /treaty clauses)\n/treaty invite " + tid + " <nation>\n/treaty send " + tid));
            }
            case "preamble", "clause", "unclause", "invite", "uninvite", "send" -> withDraft(sender, p, id, (author, t) -> {
                switch (sub) {
                    case "preamble" -> {
                        String text = Msg.rest(args, 2);
                        plugin.db().exec(c -> Db.update(c, "UPDATE gov_treaties SET preamble=? WHERE id=?", text.isEmpty() ? null : text, id));
                        Msg.ok(sender, "Preamble set.");
                    }
                    case "clause" -> {
                        String type = Msg.arg(args, 2) == null ? "" : args[2].toUpperCase();
                        String text = Msg.rest(args, 3);
                        if (!CLAUSES.containsKey(type) || (type.equals("CUSTOM") && text.isEmpty())) {
                            Msg.usage(sender, "/treaty clause <treaty> <TYPE> [text or arguments]   (see /treaty clauses; CUSTOM needs text)",
                                "Effect clauses: END_WAR <war id> | REPARATIONS <payer> <payee> <amount> | CESSION <plot,ids> <to nation> | ANNEXATION|MERGER <absorbed> <survivor>");
                            return;
                        }
                        boolean effect = List.of("END_WAR", "REPARATIONS", "CESSION", "ANNEXATION", "MERGER").contains(type);
                        String error = effect ? plugin.war().validateClause(type, text, null) : null;
                        if (error != null) {
                            Msg.err(sender, "Usage: " + error);
                            return;
                        }
                        String body = effect ? CLAUSES.get(type) + " (" + text + ")" : text.isEmpty() ? CLAUSES.get(type) : text;
                        String argsText = effect ? text.trim() : null;
                        plugin.db().query(sender, c -> Db.insert(c, "INSERT INTO gov_treaty_clauses (treaty_id, type, text, args) VALUES (?, ?, ?, ?)", id, type, body, argsText),
                            cid -> Msg.ok(sender, "Added clause [" + cid + "] " + type + "."));
                    }
                    case "unclause" -> {
                        Integer cid = Msg.num(args, 2);
                        plugin.db().query(sender, c -> Db.update(c, "DELETE FROM gov_treaty_clauses WHERE id=? AND treaty_id=?", cid, id),
                            k -> Msg.send(sender, k > 0 ? "<green>Removed." : "<red>No such clause."));
                    }
                    case "invite", "uninvite" -> {
                        Nation other = plugin.nations().require(sender, Msg.arg(args, 2));
                        if (other == null || other.id == author.id) {
                            return;
                        }
                        plugin.db().exec(c -> Db.update(c, sub.equals("invite")
                            ? "INSERT IGNORE INTO gov_treaty_parties (treaty_id, nation_id, status) VALUES (?, ?, 'invited')"
                            : "DELETE FROM gov_treaty_parties WHERE treaty_id=? AND nation_id=?", id, other.id));
                        Msg.ok(sender, other.group + (sub.equals("invite") ? " added as a party." : " removed."));
                    }
                    default -> plugin.db().query(sender, c -> List.of(
                        Db.rows(c, "SELECT nation_id FROM gov_treaty_parties WHERE treaty_id=?", id),
                        Db.rows(c, "SELECT id FROM gov_treaty_clauses WHERE treaty_id=?", id)), lists -> {
                        if (lists.get(0).size() < 2 || lists.get(1).isEmpty()) {
                            Msg.err(sender, "A treaty needs at least one other nation and one clause.");
                            return;
                        }
                        plugin.db().exec(c -> Db.update(c, "UPDATE gov_treaties SET status='sent' WHERE id=?", id));
                        for (Map<String, Object> party : lists.get(0)) {
                            Nation n = plugin.nations().get(Db.i(party, "nation_id"));
                            if (n == null) {
                                continue;
                            }
                            for (UUID signer : plugin.nations().holdersOf(n, Perm.SIGN_TREATY)) {
                                plugin.notices().player(signer, n, "Treaty #" + id + " \"" + esc(Db.s(t, "title")) + "\" from " + esc(author.group)
                                    + " awaits your signature: /treaty view " + id + ", then /treaty sign " + id + " " + esc(n.group) + " or /treaty reject " + id + " " + esc(n.group), true);
                            }
                            plugin.announce(n, "Treaty #" + id + " \"" + esc(Db.s(t, "title")) + "\" has been sent for signature.");
                        }
                    });
                }
            });
            case "sign", "reject", "withdraw" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 2));
                if (id == null || n == null || !plugin.nations().check(p, n, Perm.SIGN_TREATY)) {
                    if (id == null || n == null) {
                        Msg.usage(sender, "/treaty " + sub + " <treaty> <your nation>");
                    }
                    return;
                }
                plugin.db().query(sender, c -> {
                    Map<String, Object> t = Db.row(c, "SELECT * FROM gov_treaties WHERE id=?", id);
                    Map<String, Object> party = Db.row(c, "SELECT * FROM gov_treaty_parties WHERE treaty_id=? AND nation_id=?", id, n.id);
                    return t == null || party == null ? null : List.of(t, party);
                }, rows -> {
                    if (rows == null) {
                        Msg.err(sender, n.group + " is not a party to treaty #" + id + ".");
                        return;
                    }
                    String status = Db.s(rows.get(0), "status");
                    String partyStatus = Db.s(rows.get(1), "status");
                    if (sub.equals("withdraw")) {
                        if (!status.equals("active")) {
                            Msg.err(sender, "Treaty #" + id + " is not in force.");
                            return;
                        }
                        plugin.db().exec(c -> {
                            Db.update(c, "UPDATE gov_treaty_parties SET status='withdrawn' WHERE treaty_id=? AND nation_id=?", id, n.id);
                            Db.update(c, "UPDATE gov_treaties SET status='terminated' WHERE id=?", id);
                            Db.log(c, n.id, "TREATY_WITHDRAWN", p.getUniqueId(), null, "Treaty #" + id);
                        });
                        announceAll(id, "<red>Treaty #" + id + " is terminated:</red> " + esc(n.group) + " withdrew.");
                        return;
                    }
                    if (!status.equals("sent") || !partyStatus.equals("invited")) {
                        Msg.err(sender, "Treaty #" + id + " is not awaiting " + n.group + "'s signature.");
                        return;
                    }
                    if (sub.equals("reject")) {
                        ratified(n, id, false, p.getUniqueId());
                        return;
                    }
                    if (n.setting("treaty_ratification").equals("legislature")) {
                        plugin.db().exec(c -> Db.update(c, "UPDATE gov_treaty_parties SET status='signed', signed_by=?, signed_at=CURRENT_TIMESTAMP WHERE treaty_id=? AND nation_id=?",
                            p.getUniqueId(), id, n.id));
                        plugin.legislature().treatyVote(n, id, p.getUniqueId());
                        Msg.ok(sender, "Signed. " + n.group + "'s legislature must now ratify it.");
                    } else {
                        plugin.db().exec(c -> Db.update(c, "UPDATE gov_treaty_parties SET signed_by=?, signed_at=CURRENT_TIMESTAMP WHERE treaty_id=? AND nation_id=?",
                            p.getUniqueId(), id, n.id));
                        ratified(n, id, true, p.getUniqueId());
                    }
                });
            }
            case "view" -> {
                if (id == null) {
                    Msg.usage(sender, "/treaty view <treaty>");
                    return;
                }
                plugin.db().query(sender, c -> {
                    Map<String, Object> t = Db.row(c, "SELECT * FROM gov_treaties WHERE id=?", id);
                    return t == null ? null : List.of(List.of(t), Db.rows(c, "SELECT * FROM gov_treaty_parties WHERE treaty_id=?", id),
                        Db.rows(c, "SELECT * FROM gov_treaty_clauses WHERE treaty_id=? ORDER BY id", id));
                }, r -> {
                    if (r == null) {
                        Msg.err(sender, "No treaty #" + id + ".");
                        return;
                    }
                    Map<String, Object> t = r.get(0).get(0);
                    StringBuilder out = new StringBuilder("<gold>Treaty #" + id + ": " + esc(Db.s(t, "title")) + "</gold> <gray>(" + Db.s(t, "status") + ")");
                    if (Db.s(t, "preamble") != null) {
                        out.append("\n<italic><gray>").append(esc(Db.s(t, "preamble"))).append("</gray></italic>");
                    }
                    int article = 1;
                    for (Map<String, Object> cl : r.get(2)) {
                        out.append("\n<yellow>Article ").append(article++).append(" [").append(Db.i(cl, "id")).append("] ").append(Db.s(cl, "type"))
                            .append("</yellow>\n<white>").append(esc(Db.s(cl, "text")));
                    }
                    out.append("\n<gray>Parties:");
                    for (Map<String, Object> party : r.get(1)) {
                        Nation pn = plugin.nations().get(Db.i(party, "nation_id"));
                        out.append(" <white>").append(esc(pn == null ? "?" : pn.group)).append("</white> (").append(Db.s(party, "status"))
                            .append(Db.s(party, "signed_by") == null ? "" : ", signed by " + esc(Msg.name(Db.s(party, "signed_by")))).append(")");
                    }
                    Msg.send(sender, out.toString());
                });
            }
            case "list" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, """
                    SELECT t.* FROM gov_treaties t JOIN gov_treaty_parties p ON p.treaty_id=t.id WHERE p.nation_id=? ORDER BY t.id DESC LIMIT 15""", n.id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Treaties of " + esc(n.group) + "</gold>");
                    rows.forEach(t -> out.append("\n<white>#").append(Db.i(t, "id")).append(" ").append(esc(Db.s(t, "title"))).append("</white> <gray>").append(Db.s(t, "status")));
                    Msg.send(sender, out.toString());
                });
            }
            default -> Msg.usage(sender, "/treaty create <nation> <title>   (NEGOTIATE_TREATY)", "/treaty preamble <id> <text> | clause <id> <TYPE> [text] | unclause <id> <clause>",
                "/treaty invite|uninvite <id> <nation> | send <id>", "/treaty sign|reject <id> <your nation>  (SIGN_TREATY) | withdraw <id> <your nation>",
                "/treaty view <id> | list <nation> | clauses");
        }
    }

    private interface DraftHandler {
        void handle(Nation author, Map<String, Object> treaty);
    }

    private void withDraft(CommandSender sender, Actor p, Integer id, DraftHandler handler) {
        if (p == null || id == null) {
            Msg.err(sender, "Give a treaty number.");
            return;
        }
        plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_treaties WHERE id=? AND status='draft'", id), t -> {
            Nation author = t == null ? null : plugin.nations().get(Db.i(t, "author_nation"));
            if (author == null) {
                Msg.err(sender, "Treaty #" + id + " is not a draft.");
                return;
            }
            if (Nations.fenced(sender, author)) {
                return;
            }
            if (plugin.nations().check(p, author, Perm.NEGOTIATE_TREATY)) {
                handler.handle(author, t);
            }
        });
    }

    /** A party ratified (or rejected) a treaty. When every party has ratified, it comes into force. */
    void ratified(Nation n, int treatyId, boolean yes, UUID actor) {
        plugin.db().query(null, c -> {
            Db.update(c, "UPDATE gov_treaty_parties SET status=? WHERE treaty_id=? AND nation_id=?", yes ? "ratified" : "rejected", treatyId, n.id);
            Db.log(c, n.id, yes ? "TREATY_RATIFIED" : "TREATY_REJECTED", actor, null, "Treaty #" + treatyId);
            if (!yes) {
                Db.update(c, "UPDATE gov_treaties SET status='rejected' WHERE id=?", treatyId);
                return "rejected";
            }
            if (Db.count(c, "SELECT COUNT(*) FROM gov_treaty_parties WHERE treaty_id=? AND status<>'ratified'", treatyId) == 0) {
                Db.update(c, "UPDATE gov_treaties SET status='active', effective=CURRENT_TIMESTAMP WHERE id=?", treatyId);
                return "active";
            }
            return "pending";
        }, result -> {
            switch (result) {
                case "rejected" -> announceAll(treatyId, "<red>Treaty #" + treatyId + " was rejected by " + esc(n.group) + ".</red>");
                case "active" -> {
                    announceAll(treatyId, "<green>Treaty #" + treatyId + " is now in force.</green> See /treaty view " + treatyId);
                    plugin.war().applyTreaty(treatyId);
                }
                default -> announceAll(treatyId, esc(n.group) + " ratified treaty #" + treatyId + ". Waiting on the other parties.");
            }
        });
    }

    private void announceAll(int treatyId, String miniMessage) {
        plugin.db().query(null, c -> Db.rows(c, "SELECT nation_id FROM gov_treaty_parties WHERE treaty_id=?", treatyId), rows -> {
            for (Map<String, Object> r : rows) {
                Nation n = plugin.nations().get(Db.i(r, "nation_id"));
                if (n != null) {
                    plugin.announce(n, miniMessage);
                }
            }
        });
    }

    /** The id of an active treaty between two nations containing a clause, or -1. */
    private static int treatyWith(java.sql.Connection c, int a, int b, String clause) throws java.sql.SQLException {
        Map<String, Object> row = Db.row(c, """
            SELECT t.id FROM gov_treaties t
            JOIN gov_treaty_parties pa ON pa.treaty_id=t.id AND pa.nation_id=?
            JOIN gov_treaty_parties pb ON pb.treaty_id=t.id AND pb.nation_id=?
            JOIN gov_treaty_clauses cl ON cl.treaty_id=t.id AND cl.type=?
            WHERE t.status='active' LIMIT 1""", a, b, clause);
        return row == null ? -1 : Db.i(row, "id");
    }

    // ------------------------------------------------------------------ /extradite

    void extraditeCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor p = Actor.of(sender);
        switch (sub) {
            case "request" -> {
                Nation from = plugin.nations().require(sender, Msg.arg(args, 1));
                Nation to = from == null ? null : plugin.nations().require(sender, Msg.arg(args, 2));
                UUID person = Msg.uuid(Msg.arg(args, 3));
                String basisType = Msg.arg(args, 4) == null ? "" : args[4].toLowerCase();
                Integer basisId = Msg.num(args, 5);
                if (from == null || to == null || !plugin.nations().check(p, from, Perm.EXTRADITE)) {
                    return;
                }
                Prisons.Cell cell = plugin.prisons().cell(from, Msg.arg(args, 6));
                if (person == null || !List.of("warrant", "case").contains(basisType) || basisId == null || cell == null || from.id == to.id) {
                    Msg.usage(sender, "/extradite request <your nation> <holding nation> <player> <warrant|case> <id> <your cell>");
                    return;
                }
                plugin.db().query(sender, c -> {
                    String kind;
                    if (basisType.equals("warrant")) {
                        if (Db.count(c, "SELECT COUNT(*) FROM gov_warrants WHERE id=? AND nation_id=? AND target=? AND status='active'", basisId, from.id, person) == 0) {
                            return "Warrant #" + basisId + " is not an active warrant of " + from.group + " for that player.";
                        }
                        kind = "criminal";
                    } else {
                        Map<String, Object> cs = Db.row(c, "SELECT * FROM gov_cases WHERE id=? AND nation_id=? AND defendant=?", basisId, from.id, person);
                        if (cs == null) {
                            return "Case #" + basisId + " is not a case of " + from.group + " against that player.";
                        }
                        kind = Db.s(cs, "kind").equals("civil") ? "civil" : "criminal";
                        if (kind.equals("civil") && !"judgment".equals(Db.s(cs, "status"))) {
                            return "Civil extradition needs a judgment in the case.";
                        }
                    }
                    if (plugin.war().between(from.id, to.id) != null) {
                        return from.group + " and " + to.group + " are at war; extradition is suspended.";
                    }
                    int treaty = treatyWith(c, from.id, to.id, kind.equals("civil") ? "EXTRADITION_CIVIL" : "EXTRADITION_CRIMINAL");
                    if (treaty < 0) {
                        return from.group + " and " + to.group + " have no treaty in force with a " + kind + " extradition clause.";
                    }
                    int eid = Db.insert(c, "INSERT INTO gov_extraditions (from_nation, to_nation, player, kind, basis, target_cell, treaty_id, status, requested_by) VALUES (?, ?, ?, ?, ?, ?, ?, 'pending', ?)",
                        from.id, to.id, person, kind, basisType + ":" + basisId, cell.name, treaty, p.getUniqueId());
                    Db.log(c, from.id, "EXTRADITION_REQUESTED", p.getUniqueId(), person, "#" + eid + " from " + to.group + " (" + kind + ", treaty #" + treaty + ")");
                    return "#" + eid;
                }, result -> {
                    if (!result.startsWith("#")) {
                        Msg.err(sender, result);
                        return;
                    }
                    Msg.ok(sender, "Extradition request " + result + " sent to " + to.group + ".");
                    for (UUID u : plugin.nations().holdersOf(to, Perm.EXTRADITE)) {
                        plugin.notices().player(u, to, from.group + " requests the extradition of <white>" + esc(Msg.name(person)) + "</white> (request " + result
                            + "): /extradite approve " + result.substring(1) + " or /extradite deny " + result.substring(1) + " [reason]", true);
                    }
                });
            }
            case "approve", "deny" -> {
                Integer eid = Msg.num(args, 1);
                if (eid == null || p == null) {
                    Msg.usage(sender, "/extradite " + sub + " <request>" + (sub.equals("deny") ? " [reason]" : ""));
                    return;
                }
                plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_extraditions WHERE id=? AND status='pending'", eid), x -> {
                    Nation to = x == null ? null : plugin.nations().get(Db.i(x, "to_nation"));
                    Nation from = x == null ? null : plugin.nations().get(Db.i(x, "from_nation"));
                    if (to == null || from == null) {
                        Msg.err(sender, "No pending extradition request #" + eid + ".");
                        return;
                    }
                    if (Nations.fenced(sender, to)) {
                        return;
                    }
                    if (!plugin.nations().check(p, to, Perm.EXTRADITE)) {
                        return;
                    }
                    UUID person = Db.u(x, "player");
                    if (sub.equals("deny")) {
                        String reason = Msg.rest(args, 2);
                        plugin.db().exec(c -> {
                            Db.update(c, "UPDATE gov_extraditions SET status='denied', decided_by=? WHERE id=?", p.getUniqueId(), eid);
                            Db.log(c, to.id, "EXTRADITION_DENIED", p.getUniqueId(), person, "#" + eid + (reason.isEmpty() ? "" : ": " + reason));
                        });
                        plugin.announce(from, "<red>" + esc(to.group) + " denied extradition #" + eid + "</red>" + (reason.isEmpty() ? "." : ": " + esc(reason)));
                        Msg.ok(sender, "Denied.");
                        return;
                    }
                    plugin.db().exec(c -> {
                        Db.update(c, "UPDATE gov_extraditions SET status='approved', decided_by=? WHERE id=?", p.getUniqueId(), eid);
                        Db.log(c, to.id, "EXTRADITION_APPROVED", p.getUniqueId(), person, "#" + eid + " to " + from.group);
                    });
                    Prisons.Confinement conf = plugin.prisons().confinementOf(person);
                    if (conf != null && conf.nationId == to.id) {
                        complete(eid, from, to, person, Db.s(x, "target_cell"), p.getUniqueId());
                    } else {
                        plugin.justice().issueWarrant(to, person, p.getUniqueId(), "Extradition #" + eid + " to " + from.group);
                        plugin.announce(from, esc(to.group) + " approved extradition #" + eid + " and issued a warrant for " + esc(Msg.name(person)) + ".");
                    }
                    Msg.ok(sender, "Approved.");
                });
            }
            case "list" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_extraditions WHERE from_nation=? OR to_nation=? ORDER BY id DESC LIMIT 15", n.id, n.id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Extraditions involving " + esc(n.group) + "</gold>");
                    for (Map<String, Object> x : rows) {
                        Nation f = plugin.nations().get(Db.i(x, "from_nation"));
                        Nation t = plugin.nations().get(Db.i(x, "to_nation"));
                        out.append("\n<white>#").append(Db.i(x, "id")).append(" ").append(esc(Msg.name(Db.s(x, "player")))).append("</white> <gray>")
                            .append(esc(t == null ? "?" : t.group)).append(" to ").append(esc(f == null ? "?" : f.group)).append(", ")
                            .append(Db.s(x, "kind")).append(", ").append(Db.s(x, "basis")).append(", ").append(Db.s(x, "status"));
                    }
                    Msg.send(sender, out.toString());
                });
            }
            default -> Msg.usage(sender, "/extradite request <your nation> <holding nation> <player> <warrant|case> <id> <your cell>",
                "/extradite approve|deny <request> [reason]  (EXTRADITE in the holding nation)", "/extradite list <nation>",
                "Requires a treaty in force with an EXTRADITION_CRIMINAL or EXTRADITION_CIVIL clause.");
        }
    }

    private void complete(int eid, Nation from, Nation to, UUID person, String cellName, UUID actor) {
        Prisons.Cell cell = plugin.prisons().cell(from, cellName);
        if (cell == null) {
            plugin.announce(from, "<red>Extradition #" + eid + " is approved but cell " + esc(cellName) + " no longer exists.</red>");
            return;
        }
        plugin.prisons().transfer(person, from, cell, "extradition #" + eid + " from " + to.group, actor);
        plugin.db().exec(c -> Db.update(c, "UPDATE gov_extraditions SET status='completed' WHERE id=?", eid));
        plugin.announce(from, "<white>" + esc(Msg.name(person)) + "</white> was extradited from " + esc(to.group) + " (#" + eid + ") and is held in " + esc(cell.name) + ".");
        plugin.announce(to, "<white>" + esc(Msg.name(person)) + "</white> was handed over to " + esc(from.group) + " (extradition #" + eid + ").");
    }

    /** When a nation takes someone into custody, hand them over if it has approved an extradition for them. */
    void onDetained(Nation holder, UUID person) {
        plugin.db().query(null, c -> Db.row(c, "SELECT * FROM gov_extraditions WHERE to_nation=? AND player=? AND status='approved' ORDER BY id LIMIT 1", holder.id, person), x -> {
            Nation from = x == null ? null : plugin.nations().get(Db.i(x, "from_nation"));
            if (from != null) {
                complete(Db.i(x, "id"), from, holder, person, Db.s(x, "target_cell"), Db.u(x, "decided_by"));
            }
        });
    }
}
