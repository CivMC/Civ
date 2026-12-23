package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import net.civmc.government.Nations.Role;
import org.bukkit.command.CommandSender;

/**
 * Constitutional review. Any court the law gives the subject "constitutional" can hear a challenge to a law, a bill, a
 * judgment or an executive order, or a request for an interpretation. A challenge starts in the first such court by
 * priority, where one judge rules. The ruling becomes final when the appeal window closes, unless the losing side
 * appeals to the next court up: the court's appeals_to, or straight to the supreme court if it names none. The top of the ladder
 * is the supreme court: a court of kind supreme, or, if the nation has none, the holders of INTERPRET. There the
 * justices vote, a majority decides, and the opinion is final at once.
 *
 * <p>Striking down a law takes the section (or the whole bill) out of force; striking down a judgment reverses it; striking
 * down an executive order ends it. An upheld act stays as it is. An interpretation is recorded as the court's opinion.
 */
final class SupremeCourt {

    static final Set<String> TARGETS = Set.of("section", "bill", "case", "order", "question");

    private final GovernmentPlugin plugin;

    SupremeCourt(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ who sits where

    private Justice.Court court(Nation n, Map<String, Object> r) {
        return Db.s(r, "court") == null ? null : plugin.justice().courts(n).get(Db.s(r, "court").toLowerCase());
    }

    /** A review heard by the supreme court sits as a panel; every other court has one judge. */
    private boolean panel(Nation n, Map<String, Object> r) {
        Justice.Court ct = court(n, r);
        return ct == null || ct.supreme();
    }

    /** The judges of a court, or for the supreme bench, its justices. */
    private Set<UUID> bench(Nation n, Map<String, Object> r) {
        Justice.Court ct = court(n, r);
        Role role = ct == null ? null : n.role(ct.judgeRole);
        Set<UUID> out = new LinkedHashSet<>();
        if (role != null) {
            out.addAll(role.holders);
        } else if (ct == null) {
            out.addAll(plugin.nations().holdersOf(n, Perm.INTERPRET));
        } else {
            out.addAll(plugin.nations().holdersOf(n, Perm.JUDGE));
        }
        out.remove(Db.u(r, "author"));
        for (String recused : String.valueOf(r.get("recusals")).split(",")) {
            if (recused.length() == 36) {
                out.remove(UUID.fromString(recused));
            }
        }
        return out;
    }

    /** The supreme court: a court of kind supreme if established, else the INTERPRET bench (court null). */
    private Justice.Court supremeCourt(Nation n) {
        for (Justice.Court ct : plugin.justice().courts(n).values()) {
            if (ct.supreme()) {
                return ct;
            }
        }
        return null;
    }

    /** Where an appeal from this review goes: the court above, or the supreme bench. Null name with a true flag means the INTERPRET bench. */
    private Object[] next(Nation n, Map<String, Object> r) {
        if (panel(n, r)) {
            return null;
        }
        Justice.Court from = court(n, r);
        Justice.Court up = from == null || from.appealsTo == null ? null : plugin.justice().courts(n).get(from.appealsTo.toLowerCase());
        if (up != null) {
            return new Object[] {up.name};
        }
        Justice.Court top = supremeCourt(n);
        return new Object[] {top == null ? null : top.name};
    }

    // ------------------------------------------------------------------ effects

    private void apply(Nation n, Map<String, Object> r, String ruling, String opinion) {
        int id = Db.i(r, "id");
        String kind = Db.s(r, "kind");
        String topic = Db.s(r, "topic");
        boolean strike = ruling.equals("strike");
        plugin.db().query(null, c -> {
            if (Db.update(c, "UPDATE gov_reviews SET status='final', ruling=?, opinion=COALESCE(?, opinion), decided=COALESCE(decided, CURRENT_TIMESTAMP) WHERE id=? AND status IN ('open','decided')",
                ruling, opinion, id) != 1) {
                return -1;
            }
            // Earlier rulings on the same challenge are superseded by this one.
            for (Integer up = r.get("parent_id") == null ? null : Db.i(r, "parent_id"); up != null && up > 0; ) {
                Db.update(c, "UPDATE gov_reviews SET status='superseded' WHERE id=?", up);
                Map<String, Object> row = Db.row(c, "SELECT parent_id FROM gov_reviews WHERE id=?", up);
                up = row == null || row.get("parent_id") == null ? null : Db.i(row, "parent_id");
            }
            int caseId = 0;
            if (strike) {
                switch (kind) {
                    case "section" -> Db.update(c, "UPDATE gov_sections SET status='struck' WHERE nation_id=? AND code=? AND status='active'", n.id, topic);
                    case "bill" -> {
                        Db.update(c, "UPDATE gov_sections SET status='struck' WHERE nation_id=? AND bill_id=? AND status='active'", n.id, topic);
                        Db.update(c, "UPDATE gov_bills SET status='struck' WHERE nation_id=? AND id=?", n.id, topic);
                    }
                    case "case" -> {
                        if (Db.update(c, "UPDATE gov_cases SET status='reversed', verdict='reversed' WHERE nation_id=? AND id=?", n.id, topic) == 1) {
                            Db.update(c, "UPDATE gov_case_charges SET verdict='reversed' WHERE case_id=? AND verdict='guilty'", topic);
                            Db.update(c, "UPDATE gov_fines SET status='vacated' WHERE case_id=? AND status IN ('unpaid','overdue')", topic);
                            caseId = Integer.parseInt(topic);
                        }
                    }
                    default -> {
                    }
                }
            }
            Db.log(c, n.id, "CONSTITUTIONAL_RULING", null, null, "Review #" + id + " (" + kind + " " + topic + "): " + ruling.toUpperCase());
            return caseId;
        }, caseId -> {
            if (caseId < 0) {
                return;
            }
            if (caseId > 0) {
                plugin.prisons().releaseCase(caseId, "judgment struck down as unconstitutional (review #" + id + ")");
            }
            if (strike && kind.equals("order")) {
                Civic.Entry order = plugin.civic().rows.get(Integer.parseInt(topic));
                if (order != null && order.nation() == n.id && order.kind().equals("order")) {
                    plugin.civic().change(order, "struck");
                    n.orders.remove(order.detail());
                }
            }
            plugin.announce(n, "<light_purple>Constitutional ruling</light_purple> on review #" + id + " (" + esc(kind) + (kind.equals("question") ? "" : " " + esc(topic)) + "): <white>"
                + (kind.equals("question") ? "opinion issued" : strike ? "STRUCK DOWN" : "UPHELD") + "</white>. /review view " + id);
        });
    }

    // ------------------------------------------------------------------ timing

    /** Every minute: lower-court rulings nobody appealed in time become final. */
    void tick() {
        plugin.db().query(null, c -> Db.rows(c, "SELECT * FROM gov_reviews WHERE status='decided'"), rows -> {
            long now = System.currentTimeMillis();
            for (Map<String, Object> r : rows) {
                Nation n = plugin.nations().get(Db.i(r, "nation_id"));
                Timestamp decided = Db.t(r, "decided");
                if (n != null && decided != null && now - decided.getTime() >= n.number("appeal_window_hours") * 3_600_000L) {
                    apply(n, r, Db.s(r, "ruling"), null);
                }
            }
        });
    }

    // ------------------------------------------------------------------ /review

    private interface ReviewHandler {
        void handle(Nation n, Map<String, Object> r);
    }

    private void withReview(CommandSender sender, Integer id, ReviewHandler handler) {
        if (id == null) {
            Msg.err(sender, "Give a review number.");
            return;
        }
        plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_reviews WHERE id=?", id), r -> {
            Nation n = r == null ? null : plugin.nations().get(Db.i(r, "nation_id"));
            if (n == null) {
                Msg.err(sender, "No review #" + id + ".");
                return;
            }
            if (Nations.fenced(sender, n)) {
                return;
            }
            handler.handle(n, r);
        });
    }

    private String where(Nation n, Map<String, Object> r) {
        return Db.s(r, "court") != null ? "the " + Db.s(r, "court") : "the supreme bench (INTERPRET)";
    }

    void command(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor a = Actor.of(sender);
        Integer id = Msg.num(args, 1);
        switch (sub) {
            case "file" -> file(sender, a, args);
            case "take" -> withReview(sender, id, (n, r) -> {
                if (a == null || panel(n, r) || !"open".equals(Db.s(r, "status"))) {
                    Msg.err(sender, panel(n, r) ? "The supreme bench decides together: /review vote " + id + " uphold|strike <reasons>" : "Review #" + id + " is not open.");
                    return;
                }
                if (!bench(n, r).contains(a.getUniqueId())) {
                    Msg.err(sender, "Only a judge of " + where(n, r) + " who is not the petitioner or recused can take this review.");
                    return;
                }
                plugin.db().query(sender, c -> Db.update(c, "UPDATE gov_reviews SET judge=? WHERE id=? AND judge IS NULL AND status='open'", a.getUniqueId(), id), k -> {
                    Msg.send(sender, k == 1 ? "<green>You will decide review #" + id + ": /review rule " + id + " uphold|strike <opinion>" : "<red>Another judge has taken review #" + id + ".");
                    if (k == 1) {
                        plugin.notices().player(Db.u(r, "author"), n, "Judge " + esc(a.getName()) + " will decide your constitutional challenge #" + id + ".", false);
                    }
                });
            });
            case "rule" -> withReview(sender, id, (n, r) -> {
                String ruling = Msg.arg(args, 2) == null ? "" : args[2].toLowerCase();
                String opinion = Msg.rest(args, 3);
                if (a == null || !a.getUniqueId().equals(Db.u(r, "judge")) || !"open".equals(Db.s(r, "status")) || !Set.of("uphold", "strike").contains(ruling) || opinion.isEmpty()) {
                    Msg.err(sender, "The judge who took the review rules: /review rule <id> uphold|strike <opinion>");
                    return;
                }
                if (opinion.length() > 2000) {
                    Msg.err(sender, "Keep the opinion under 2000 characters.");
                    return;
                }
                boolean last = next(n, r) == null;
                plugin.db().query(sender, c -> Db.update(c, "UPDATE gov_reviews SET status='decided', ruling=?, opinion=?, decided=CURRENT_TIMESTAMP WHERE id=? AND status='open' AND judge=?",
                    ruling, opinion, id, a.getUniqueId()), k -> {
                    if (k != 1) {
                        Msg.err(sender, "Review #" + id + " changed; reload it.");
                        return;
                    }
                    plugin.announce(n, "<light_purple>" + esc(where(n, r)) + "</light_purple> rules on constitutional challenge #" + id + ": <white>" + ruling.toUpperCase()
                        + "</white>. It takes effect in " + n.number("appeal_window_hours") + "h unless appealed" + (last ? "." : " (/review appeal " + id + " <grounds>)."));
                });
            });
            case "appeal" -> withReview(sender, id, (n, r) -> appeal(sender, a, n, r, Msg.rest(args, 2)));
            case "vote" -> withReview(sender, id, (n, r) -> vote(sender, a, n, r, Msg.arg(args, 2), Msg.rest(args, 3)));
            case "recuse" -> withReview(sender, id, (n, r) -> {
                String reason = Msg.rest(args, 2);
                if (a == null || reason.isEmpty() || !"open".equals(Db.s(r, "status")) || !bench(n, r).contains(a.getUniqueId())) {
                    Msg.err(sender, "A judge or justice sitting on an open review can recuse: /review recuse <id> <reason>");
                    return;
                }
                plugin.db().query(sender, c -> {
                    Db.update(c, "UPDATE gov_reviews SET recusals=CONCAT_WS(',',recusals,?), judge=IF(judge=?,NULL,judge) WHERE id=?", a.getUniqueId(), a.getUniqueId(), id);
                    Db.update(c, "DELETE FROM gov_review_votes WHERE review_id=? AND justice=?", id, a.getUniqueId());
                    Db.log(c, n.id, "RECUSAL", a.getUniqueId(), null, "Review #" + id + ": " + reason);
                    return null;
                }, x -> Msg.ok(sender, "You have recused yourself from review #" + id + "."));
            });
            case "list" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_reviews WHERE nation_id=? ORDER BY id DESC LIMIT 15", n.id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Constitutional review in " + esc(n.group) + "</gold>");
                    for (Map<String, Object> r : rows) {
                        out.append("\n<white>#").append(Db.i(r, "id")).append(" ").append(esc(Db.s(r, "kind"))).append(" ").append(esc(Db.s(r, "kind").equals("question") ? "" : Db.s(r, "topic")))
                            .append("</white> <gray>").append(esc(Db.s(r, "court") == null ? "supreme bench" : Db.s(r, "court"))).append(", ").append(Db.s(r, "status"))
                            .append(Db.s(r, "ruling") == null ? "" : ", " + Db.s(r, "ruling"));
                    }
                    Msg.send(sender, out.toString());
                });
            }
            case "view" -> withReview(sender, id, (n, r) -> plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_review_votes WHERE review_id=?", id), votes -> {
                StringBuilder out = new StringBuilder("<gold>Review #" + id + "</gold> <gray>" + esc(Db.s(r, "kind")) + " " + esc(Db.s(r, "topic")) + " in " + esc(where(n, r))
                    + ", " + Db.s(r, "status") + (Db.s(r, "ruling") == null ? "" : ", " + Db.s(r, "ruling")));
                out.append("\n<gray>Petitioner: <white>").append(esc(Msg.name(Db.s(r, "author")))).append("</white>")
                    .append(r.get("parent_id") == null ? "" : "  On appeal from review #" + Db.i(r, "parent_id"))
                    .append(Db.s(r, "judge") == null ? "" : "  Judge: " + esc(Msg.name(Db.s(r, "judge"))));
                if (Db.s(r, "original") != null) {
                    out.append("\n<gray>Challenged: <white>").append(esc(Db.s(r, "original")));
                }
                out.append("\n<gray>Grounds: <white>").append(esc(Db.s(r, "grounds")));
                if (Db.s(r, "opinion") != null) {
                    out.append("\n<gray>Opinion: <white>").append(esc(Db.s(r, "opinion")));
                }
                votes.forEach(v -> out.append("\n<gray>Justice ").append(esc(Msg.name(Db.s(v, "justice")))).append(": <white>").append(esc(Db.s(v, "choice")))
                    .append("</white> ").append(esc(Db.s(v, "reason"))));
                Msg.send(sender, out.toString());
            }));
            default -> Msg.usage(sender, "/review file <nation> <section <code> | bill <id> | case <id> | order <id> | question> <grounds>",
                "Judges: /review take <id>, rule <id> uphold|strike <opinion>, recuse <id> <reason>",
                "Losing side: /review appeal <id> <grounds>   (to the next court up, within the appeal window)",
                "Supreme bench: /review vote <id> uphold|strike <reasons>   (a majority decides; final)",
                "Anyone: /review list <nation>, view <id>",
                "Courts that hear constitutional questions are set by law: courtset <court> subjects=constitutional, appeals_to=<court>, priority=<n>");
        }
    }

    private void file(CommandSender sender, Actor a, String[] args) {
        Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
        String kind = Msg.arg(args, 2) == null ? "" : args[2].toLowerCase();
        if (n == null || a == null) {
            return;
        }
        if (!n.flag("judicial_review")) {
            Msg.err(sender, n.group + "'s constitution does not provide for judicial review.");
            return;
        }
        if (!plugin.nations().isCitizen(n, a.getUniqueId())) {
            Msg.err(sender, "Only citizens of " + n.group + " can bring a constitutional challenge.");
            return;
        }
        boolean question = kind.equals("question");
        String topic = question ? "-" : Msg.arg(args, 3) == null ? null : args[3].replace("§", "").replace("#", "");
        String grounds = Msg.rest(args, question ? 3 : 4);
        if (!TARGETS.contains(kind) || topic == null || grounds.length() < 5 || grounds.length() > 600
            || (!question && !kind.equals("section") && !topic.matches("\\d+")) || (kind.equals("section") && Legislature.code(topic) == null)) {
            Msg.usage(sender, "/review file <nation> <section <code> | bill <id> | case <id> | order <id> | question> <grounds, 5-600 characters>");
            return;
        }
        Justice.Court first = plugin.justice().routeCourt(n, null, "constitutional", 0);
        if (first != null && !first.supreme() && n.role(first.judgeRole) == null) {
            first = null;
        }
        String courtName = first == null ? (supremeCourt(n) == null ? null : supremeCourt(n).name) : first.name;
        boolean panel = courtName == null || plugin.justice().courts(n).get(courtName.toLowerCase()).supreme();
        Map<String, Object> probe = new java.util.HashMap<>();
        probe.put("court", courtName);
        probe.put("author", a.getUniqueId().toString());
        int justices = bench(n, probe).size();
        if (panel && justices < Math.max(1, n.number("supreme_quorum"))) {
            Msg.err(sender, n.group + " has " + justices + " justice(s) able to sit; a binding ruling needs " + n.number("supreme_quorum")
                + " (supreme_quorum). Appoint justices, or establish a lower court for constitutional questions.");
            return;
        }
        if (kind.equals("order")) {
            Civic.Entry order = plugin.civic().rows.get(Integer.parseInt(topic));
            if (order == null || order.nation() != n.id || !order.kind().equals("order") || !order.live()) {
                Msg.err(sender, "Order #" + topic + " is not an executive order in force in " + n.group + ".");
                return;
            }
        }
        int quorum = panel ? Math.max(justices, 1) : 1;
        plugin.db().query(sender, c -> {
            String original = switch (kind) {
                case "section" -> {
                    Map<String, Object> s = Db.row(c, "SELECT * FROM gov_sections WHERE nation_id=? AND code=? AND status='active'", n.id, topic);
                    yield s == null ? null : Legislature.label(s) + ": " + Db.s(s, "body");
                }
                case "bill" -> {
                    Map<String, Object> b = Db.row(c, "SELECT * FROM gov_bills WHERE nation_id=? AND id=? AND status='enacted'", n.id, topic);
                    yield b == null ? null : "Bill #" + topic + ": " + Db.s(b, "title");
                }
                case "case" -> {
                    Map<String, Object> cs = Db.row(c, "SELECT * FROM gov_cases WHERE nation_id=? AND id=? AND verdict IS NOT NULL AND status NOT IN ('reversed','pardoned')", n.id, topic);
                    yield cs == null ? null : "Case #" + topic + " (" + Db.s(cs, "kind") + ", " + Db.s(cs, "verdict") + ")";
                }
                case "order" -> "Executive order #" + topic;
                default -> "Interpretation requested";
            };
            if (original == null) {
                return -1;
            }
            if (Db.count(c, "SELECT COUNT(*) FROM gov_reviews WHERE nation_id=? AND kind=? AND topic=? AND status IN ('open','decided')", n.id, kind, topic) > 0 && !question) {
                return -2;
            }
            int rid = Db.insert(c, "INSERT INTO gov_reviews (nation_id, kind, topic, original, author, grounds, quorum, court) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                n.id, kind, topic, original.length() > 256 ? original.substring(0, 256) : original, a.getUniqueId(), grounds, quorum, courtName);
            Db.log(c, n.id, "CONSTITUTIONAL_CHALLENGE", a.getUniqueId(), null, "Review #" + rid + " of " + kind + " " + topic + ": " + grounds);
            return rid;
        }, rid -> {
            if (rid < 0) {
                Msg.err(sender, rid == -1 ? "Nothing to review: that " + kind + " is not in force (or has no verdict) in " + n.group + "." : "That " + kind + " is already under review.");
                return;
            }
            Map<String, Object> row = new java.util.HashMap<>(probe);
            for (UUID u : bench(n, row)) {
                plugin.notices().player(u, n, "Constitutional challenge #" + rid + " (" + esc(kind) + " " + esc(topic) + ") is before "
                    + esc(courtName == null ? "the supreme bench" : courtName) + ". " + (panel ? "/review vote " + rid + " uphold|strike <reasons>" : "/review take " + rid), true);
            }
            Msg.ok(sender, "Constitutional challenge #" + rid + " filed with " + (courtName == null ? "the supreme bench" : "the " + courtName) + ".");
        });
    }

    private void appeal(CommandSender sender, Actor a, Nation n, Map<String, Object> r, String grounds) {
        int id = Db.i(r, "id");
        if (a == null || !"decided".equals(Db.s(r, "status")) || grounds.isEmpty()) {
            Msg.err(sender, "A decided lower-court ruling can be appealed: /review appeal <id> <grounds>");
            return;
        }
        Object[] up = next(n, r);
        if (up == null) {
            Msg.err(sender, "Review #" + id + " was decided by the court of last resort.");
            return;
        }
        boolean upheld = "uphold".equals(Db.s(r, "ruling"));
        boolean standing = upheld ? a.getUniqueId().equals(Db.u(r, "author"))
            : plugin.nations().has(n, a.getUniqueId(), Perm.PROPOSE) || plugin.nations().has(n, a.getUniqueId(), Perm.AMEND) || plugin.nations().has(n, a.getUniqueId(), Perm.DECREE);
        if (!standing) {
            Msg.err(sender, upheld ? "Only the petitioner can appeal a ruling that upheld the act." : "The government (PROPOSE, AMEND or DECREE) can appeal a ruling striking an act down.");
            return;
        }
        if (System.currentTimeMillis() - Db.t(r, "decided").getTime() > n.number("appeal_window_hours") * 3_600_000L) {
            Msg.err(sender, "The appeal window has closed.");
            return;
        }
        String courtName = (String) up[0];
        boolean panel = courtName == null || plugin.justice().courts(n).get(courtName.toLowerCase()).supreme();
        Map<String, Object> probe = new java.util.HashMap<>(r);
        probe.put("court", courtName);
        probe.put("recusals", null);
        int justices = bench(n, probe).size();
        if (panel && justices < Math.max(1, n.number("supreme_quorum"))) {
            Msg.err(sender, "The supreme bench has " + justices + " justice(s) able to sit; " + n.number("supreme_quorum") + " are needed (supreme_quorum).");
            return;
        }
        int quorum = panel ? Math.max(justices, 1) : 1;
        plugin.db().query(sender, c -> {
            if (Db.update(c, "UPDATE gov_reviews SET status='appealed' WHERE id=? AND status='decided'", id) != 1) {
                return -1;
            }
            int rid = Db.insert(c, "INSERT INTO gov_reviews (nation_id, kind, topic, original, author, grounds, quorum, court, parent_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                n.id, Db.s(r, "kind"), Db.s(r, "topic"), Db.s(r, "original"), Db.s(r, "author"), ("Appeal by " + a.getName() + ": " + grounds).substring(0, Math.min(600, ("Appeal by " + a.getName() + ": " + grounds).length())),
                quorum, courtName, id);
            Db.log(c, n.id, "CONSTITUTIONAL_APPEAL", a.getUniqueId(), null, "Review #" + id + " appealed as #" + rid + ": " + grounds);
            return rid;
        }, rid -> {
            if (rid < 0) {
                Msg.err(sender, "Review #" + id + " is no longer open to appeal.");
                return;
            }
            Map<String, Object> row = new java.util.HashMap<>(probe);
            for (UUID u : bench(n, row)) {
                plugin.notices().player(u, n, "Constitutional appeal #" + rid + " (from review #" + id + ") is before " + esc(courtName == null ? "the supreme bench" : courtName) + ". "
                    + (panel ? "/review vote " + rid + " uphold|strike <reasons>" : "/review take " + rid), true);
            }
            plugin.announce(n, "Constitutional ruling #" + id + " is appealed to " + esc(courtName == null ? "the supreme bench" : courtName) + " (review #" + rid + ").");
        });
    }

    private void vote(CommandSender sender, Actor a, Nation n, Map<String, Object> r, String choiceArg, String reason) {
        int id = Db.i(r, "id");
        String choice = choiceArg == null ? "" : choiceArg.toLowerCase();
        if (a == null || !panel(n, r) || !"open".equals(Db.s(r, "status")) || !Set.of("uphold", "strike").contains(choice) || reason.isEmpty()) {
            Msg.err(sender, "Justices vote on open supreme-bench reviews: /review vote <id> uphold|strike <reasons>");
            return;
        }
        Set<UUID> bench = bench(n, r);
        if (!bench.contains(a.getUniqueId())) {
            Msg.err(sender, "Only a sitting justice who is not the petitioner or recused can vote.");
            return;
        }
        int sitting = bench.size();
        int quorum = Math.max(1, n.number("supreme_quorum"));
        plugin.db().query(sender, c -> {
            Db.update(c, "REPLACE INTO gov_review_votes (review_id, justice, choice, reason) VALUES (?, ?, ?, ?)", id, a.getUniqueId(), choice, reason.length() > 600 ? reason.substring(0, 600) : reason);
            return Db.rows(c, "SELECT * FROM gov_review_votes WHERE review_id=?", id);
        }, votes -> {
            List<Map<String, Object>> counted = new ArrayList<>();
            for (Map<String, Object> v : votes) {
                if (bench.contains(Db.u(v, "justice"))) {
                    counted.add(v);
                }
            }
            long strike = counted.stream().filter(v -> "strike".equals(Db.s(v, "choice"))).count();
            long uphold = counted.size() - strike;
            int majority = sitting / 2 + 1;
            Msg.ok(sender, "Vote recorded (" + strike + " strike, " + uphold + " uphold, " + sitting + " sitting).");
            String outcome = null;
            if (counted.size() >= quorum) {
                if (strike >= majority) {
                    outcome = "strike";
                } else if (uphold >= majority || counted.size() == sitting) {
                    outcome = "uphold"; // a tie upholds: acts are presumed constitutional
                }
            }
            if (outcome == null) {
                return;
            }
            String winning = outcome;
            StringBuilder opinion = new StringBuilder();
            for (Map<String, Object> v : counted) {
                opinion.append(winning.equals(Db.s(v, "choice")) ? "" : "Dissent: ").append(Msg.name(Db.s(v, "justice"))).append(": ").append(Db.s(v, "reason")).append("\n");
            }
            apply(n, r, winning, opinion.toString().trim());
        });
    }
}
