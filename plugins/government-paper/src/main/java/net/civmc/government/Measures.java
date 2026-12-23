package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.civmc.government.Nations.Nation;
import org.bukkit.command.CommandSender;

/**
 * Ballot measures: questions put to the voters on an election ballot. A measure can be a constitutional amendment
 * ("amend jury_size 7"), a bill ("bill 12"), any legislative action ("grant Speaker AMEND", "salary Judge 10"...), or an
 * advisory question. Measures reach the ballot by a legislative vote (/leg propose ... measure) or by a citizens'
 * petition that gathers enough signatures. When the election is certified, measures that won are carried out.
 */
final class Measures {

    private final GovernmentPlugin plugin;

    Measures(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    /** Checks an election can take a measure and the measure itself is valid. Returns an error or null. */
    String validate(Nation n, int electionId, String spec) {
        String[] parts = spec.trim().split("\\s+", 2);
        String type = parts[0].toLowerCase();
        String rest = parts.length > 1 ? parts[1] : "";
        if (type.equals("question")) {
            return rest.length() < 5 || rest.length() > 400 ? "Questions are 5-400 characters." : null;
        }
        if (type.equals("bill")) {
            return rest.matches("\\d+") ? null : "bill <bill number>";
        }
        if (!Legislature.ACTIONS.containsKey(type)) {
            return "Measure types: question, bill, " + String.join(", ", Legislature.ACTIONS.keySet()) + ".";
        }
        String[] a = rest.split("\\s+", 2);
        String[] args = {a.length > 0 && !a[0].isEmpty() ? a[0] : null, a.length > 1 ? a[1] : null};
        return plugin.legislature().validate(n, type, args);
    }

    /** Puts a measure on an election's ballot. Returns an error or null. */
    String attach(Nation n, int electionId, String spec, String origin, UUID actor) {
        String error = validate(n, electionId, spec);
        if (error != null) {
            return error;
        }
        String[] parts = spec.trim().split("\\s+", 2);
        String type = parts[0].toLowerCase();
        String rest = parts.length > 1 ? parts[1] : "";
        String a1;
        String a2;
        String question;
        if (type.equals("question")) {
            a1 = null;
            a2 = null;
            question = rest;
        } else if (type.equals("bill")) {
            a1 = rest;
            a2 = null;
            question = "Shall bill #" + rest + " become law?";
        } else {
            String[] a = rest.split("\\s+", 2);
            String[] args = {a[0], a.length > 1 ? a[1] : null};
            plugin.legislature().validate(n, type, args);
            a1 = args[0];
            a2 = args[1];
            question = "Shall the nation " + Notify.plain(Legislature.describe(type, a1, a2)) + "?";
        }
        plugin.db().query(null, c -> {
            Map<String, Object> e = Db.row(c, "SELECT * FROM gov_elections WHERE id=? AND nation_id=?", electionId, n.id);
            if (e == null || !Db.s(e, "status").equals("filing") || (type.equals("bill") && Db.count(c,"SELECT COUNT(*) FROM gov_bills WHERE id=? AND nation_id=? AND status IN ('draft','proposed')",a1,n.id)!=1)) {
                return -1;
            }
            int id = Db.insert(c, "INSERT INTO gov_measures (election_id, nation_id, type, arg1, arg2, question, origin, status) VALUES (?, ?, ?, ?, ?, ?, ?, 'ballot')",
                electionId, n.id, type, a1, a2, question, origin);
            Db.log(c, n.id, "BALLOT_MEASURE", actor, null, "Measure #" + id + " on election #" + electionId + " (" + origin + "): " + question);
            return id;
        }, id -> {
            if (id < 0) {
                plugin.announce(n, "<red>A ballot measure could not be added: election #" + electionId + " is no longer taking measures.</red>");
            } else {
                plugin.announce(n, "<light_purple>Ballot measure #" + id + "</light_purple> on election #" + electionId + ": <white>" + esc(question) + "</white>");
            }
        });
        return null;
    }

    /** Counts the votes on an election's measures (called when the election is tallied). */
    void tally(java.sql.Connection c, int electionId) throws java.sql.SQLException {
        for (Map<String, Object> m : Db.rows(c, "SELECT id FROM gov_measures WHERE election_id=?", electionId)) {
            int id = Db.i(m, "id");
            Db.update(c, "UPDATE gov_measures SET yes=(SELECT COUNT(*) FROM gov_measure_votes WHERE measure_id=? AND choice='yes'),"
                + " no=(SELECT COUNT(*) FROM gov_measure_votes WHERE measure_id=? AND choice='no') WHERE id=?", id, id, id);
        }
    }

    /** Carries out the measures that won, once the election is certified. */
    void applyPassed(Nation n, int electionId, UUID actor) {
        plugin.db().query(null, c -> Db.rows(c, "SELECT * FROM gov_measures WHERE election_id=? AND status='ballot'", electionId), rows -> {
            for (Map<String, Object> m : rows) {
                int yes = Db.i(m, "yes");
                int no = Db.i(m, "no");
                String type = Db.s(m, "type");
                int pct = type.equals("amend") ? n.number("amend_percent") : n.number("measure_pass_percent");
                boolean passed = yes * 100 > pct * (yes + no);
                int id = Db.i(m, "id");
                String error = null;
                if (passed) {
                    error = switch (type) {
                        case "question" -> null;
                        case "bill" -> {
                            plugin.legislature().enact(n, Integer.parseInt(Db.s(m, "arg1")), actor, "ballot measure #" + id);
                            yield null;
                        }
                        case "amend" -> plugin.legislature().amendNow(n, Db.s(m, "arg1"), Db.s(m, "arg2"), actor);
                        default -> plugin.legislature().apply(n, type, Db.s(m, "arg1"), Db.s(m, "arg2"), actor, "by ballot measure #" + id);
                    };
                }
                String outcome = passed ? (error == null ? "passed" : "passed_failed") : "rejected";
                plugin.db().exec(c -> {
                    Db.update(c, "UPDATE gov_measures SET status=? WHERE id=?", outcome, id);
                    Db.log(c, n.id, passed ? "MEASURE_PASSED" : "MEASURE_REJECTED", actor, null, "Measure #" + id + " " + yes + "-" + no + ": " + Db.s(m, "question"));
                });
                plugin.announce(n, "Ballot measure #" + id + " <white>" + esc(Db.s(m, "question")) + "</white> " + (passed ? "<green>PASSED</green>" : "<red>FAILED</red>")
                    + " " + yes + "-" + no + (error == null ? "" : " <red>(could not take effect: " + esc(error) + ")</red>"));
            }
        });
    }

    // ------------------------------------------------------------------ /petition

    void petitionCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor a = Actor.of(sender);
        switch (sub) {
            case "create" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                Integer election = Msg.num(args, 2);
                String spec = Msg.rest(args, 3);
                if (n == null || a == null) {
                    return;
                }
                if (!n.flag("ballot_measures") || n.setting("measures_by").equals("legislature")) {
                    Msg.err(sender, n.group + "'s constitution does not allow citizens' initiatives.");
                    return;
                }
                if (!plugin.nations().isCitizen(n, a.getUniqueId())) {
                    Msg.err(sender, "Only citizens can start petitions.");
                    return;
                }
                if (election == null || spec.isEmpty()) {
                    Msg.usage(sender, "/petition create <nation> <election id> <question <text> | bill <id> | amend <setting> <value> | any action>");
                    return;
                }
                String error = validate(n, election, spec);
                if (error != null) {
                    Msg.err(sender, error);
                    return;
                }
                String[] parts = spec.trim().split("\\s+", 2);
                plugin.db().query(sender, c -> {
                    int id = Db.insert(c, "INSERT INTO gov_petitions (nation_id, election_id, type, arg2, question, author, status) VALUES (?, ?, ?, ?, ?, ?, 'open')",
                        n.id, election, parts[0].toLowerCase(), spec, spec, a.getUniqueId());
                    Db.update(c, "INSERT INTO gov_petition_signatures (petition_id, signer) VALUES (?, ?)", id, a.getUniqueId());
                    return id;
                }, id -> {
                    if (needed(n)==1) qualify(n,id,election,spec,a.getUniqueId());
                    plugin.announce(n, "<light_purple>Petition #" + id + "</light_purple> by " + esc(a.getName()) + " to put on the ballot of election #" + election + ": <white>"
                        + esc(spec) + "</white>. Citizens sign with /petition sign " + id + " (" + needed(n) + " signatures needed).");
                });
            }
            case "sign" -> {
                Integer id = Msg.num(args, 1);
                if (id == null || a == null) {
                    Msg.usage(sender, "/petition sign <id>");
                    return;
                }
                plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_petitions WHERE id=? AND status='open'", id), pet -> {
                    Nation n = pet == null ? null : plugin.nations().get(Db.i(pet, "nation_id"));
                    if (n == null) {
                        Msg.err(sender, "No open petition #" + id + ".");
                        return;
                    }
                    if (Nations.fenced(sender, n)) {
                        return;
                    }
                    if (!plugin.nations().isCitizen(n, a.getUniqueId())) {
                        Msg.err(sender, "Only citizens of " + n.group + " can sign.");
                        return;
                    }
                    plugin.db().query(sender, c -> {
                        Db.update(c, "INSERT IGNORE INTO gov_petition_signatures (petition_id, signer) VALUES (?, ?)", id, a.getUniqueId());
                        return Db.count(c, "SELECT COUNT(*) FROM gov_petition_signatures WHERE petition_id=?", id);
                    }, count -> {
                        int need = needed(n);
                        Msg.ok(sender, "Signed (" + count + "/" + need + ").");
                        if (count >= need) {
                            qualify(n,id,Db.i(pet,"election_id"),Db.s(pet,"arg2"),Db.u(pet,"author"));
                        }
                    });
                });
            }
            case "list" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT p.*, (SELECT COUNT(*) FROM gov_petition_signatures s WHERE s.petition_id=p.id) sigs FROM gov_petitions p WHERE nation_id=? ORDER BY id DESC LIMIT 15", n.id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Petitions in " + esc(n.group) + "</gold> <gray>(" + needed(n) + " signatures to qualify)");
                    rows.forEach(r -> out.append("\n<white>#").append(Db.i(r, "id")).append("</white> <gray>election #").append(Db.i(r, "election_id")).append(", ")
                        .append(Db.i(r, "sigs")).append(" signed, ").append(Db.s(r, "status")).append(":</gray> ").append(esc(Db.s(r, "question"))));
                    Msg.send(sender, out.toString());
                });
            }
            default -> Msg.usage(sender, "/petition create <nation> <election id> <measure>", "/petition sign <id>", "/petition list <nation>",
                "Measures: question <text> | bill <id> | amend <setting> <value> | grant <role> <PERM> | salary <role> <n> | ...");
        }
    }

    private void qualify(Nation n,int id,int election,String spec,UUID author) {
        plugin.db().query(null,db -> Db.update(db,"UPDATE gov_petitions SET status='qualified' WHERE id=? AND status='open'",id),changed -> {
            if (changed!=1) return;
            String error = attach(n,election,spec,"initiative",author);
            if (error!=null) plugin.announce(n,"Petition #"+id+" could not be added: "+esc(error));
        });
    }

    private int needed(Nation n) {
        int citizens = plugin.nations().citizens(n).size();
        return Math.max(1, (int) Math.ceil(citizens * n.number("initiative_signatures_percent") / 100.0));
    }

    List<Map<String, Object>> measuresFor(java.sql.Connection c, int electionId) throws java.sql.SQLException {
        return Db.rows(c, "SELECT * FROM gov_measures WHERE election_id=? ORDER BY id", electionId);
    }
}
