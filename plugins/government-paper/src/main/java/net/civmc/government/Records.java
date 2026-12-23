package net.civmc.government;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Looking back, for the conditions of custom rules: every earlier answer to a form, permit, licence, fine, tax bill,
 * court case, office and note of a person, oldest first. A condition picks from them the first, the latest, any, every
 * or how many, optionally only those with one outcome or from the last days.
 */
final class Records {

    static final long DAY = 86_400_000L;
    static final List<String> PICKS = List.of("first", "latest", "any", "every", "count");
    /** A form's records are kept under this and the short name of its rule. */
    static final String FORM = "form:";

    /** One thing that happened. `ended` is 0 while it has not ended or was not decided. */
    record Rec(long at, long ended, String state, Map<String, String> fields) {
    }

    /** What a kind of record is called, its outcomes and what can be asked about it: field -> {label, type}. */
    record Source(String label, Map<String, String> states, Map<String, String[]> fields) {
    }

    static final Map<String, Source> SOURCES = new LinkedHashMap<>();

    static {
        // "form" stands for the forms of every rule. Their questions are asked for as "q:<short name of the question>".
        SOURCES.put("form", new Source("form answered", names("granted", "Accepted", "refused", "Refused", "pending", "Waiting for a decision", "appealed", "Waiting for a judge", "withdrawn", "Withdrawn", "closed", "Closed undecided", "noted", "Noted by itself"),
            fields("days", "Days since it was sent", "number", "ended", "Days since the decision", "number")));
        SOURCES.put("permit", new Source("permit", names("active", "In force", "pending", "Waiting for a decision", "unpaid", "Waiting for payment", "expired", "Expired", "revoked", "Revoked", "denied", "Denied", "replaced", "Replaced"),
            fields("kind", "Kind (visitor, work or resident)", "word", "days", "Days since it began", "number", "ended", "Days since it ended", "number")));
        SOURCES.put("licence", new Source("licence", names("active", "In force", "pending", "Waiting for a decision", "unpaid", "Waiting for payment", "expired", "Expired", "revoked", "Revoked", "denied", "Denied"),
            fields("kind", "Kind of licence", "word", "days", "Days since it began", "number", "ended", "Days since it ended", "number")));
        SOURCES.put("fine", new Source("fine", names("unpaid", "Unpaid", "paid", "Paid", "other", "Cancelled"), fields("amount", "Amount", "number", "owed", "Still owed", "number", "days", "Days since", "number")));
        SOURCES.put("tax", new Source("tax bill", names("unpaid", "Unpaid", "paid", "Paid", "other", "Cancelled"), fields("amount", "Amount", "number", "owed", "Still owed", "number", "days", "Days since", "number")));
        SOURCES.put("case", new Source("criminal case", names("guilty", "Found guilty", "not_guilty", "Found not guilty", "open", "Undecided"), fields("law", "Law broken (§)", "word", "days", "Days since it began", "number", "ended", "Days since the verdict", "number")));
        SOURCES.put("office", new Source("office", names("held", "Held now", "ended", "Left"), fields("kind", "Which office", "word", "days", "Days since it began", "number", "ended", "Days since it ended", "number")));
        SOURCES.put("note", new Source("note by an official", names("followed", "Followed", "broke", "Broke"), fields("law", "Rule or law (number or §)", "word", "days", "Days since", "number")));
    }

    private Records() {
    }

    private static Map<String, String> names(String... s) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < s.length; i += 2) {
            out.put(s[i], s[i + 1]);
        }
        return out;
    }

    private static Map<String, String[]> fields(String... s) {
        Map<String, String[]> out = new LinkedHashMap<>();
        for (int i = 0; i < s.length; i += 3) {
            out.put(s[i], new String[] {s[i + 1], s[i + 2]});
        }
        return out;
    }

    static Source source(String src) {
        return SOURCES.get(src.startsWith(FORM) ? "form" : src);
    }

    /** For the website. */
    static String json() {
        return new Gson().toJson(SOURCES);
    }

    private static long time(Object t) {
        return t instanceof Timestamp ts ? ts.getTime() : 0;
    }

    /** What is recorded about one person, for the kinds of record that are asked about. Runs off the main thread. */
    static Map<String, List<Rec>> load(Connection c, int nation, UUID who, Set<String> wanted) throws SQLException {
        Map<String, List<Rec>> out = new HashMap<>();
        if (wanted.stream().anyMatch(w -> w.startsWith(FORM))) {
            for (Map<String, Object> r : Db.rows(c, "SELECT x.answers, x.state, x.created, x.decided, r.name, r.body FROM gov_rule_cases x JOIN gov_rules r ON r.id=x.rule_id WHERE x.nation_id=? AND x.player=? ORDER BY x.id", nation, who)) {
                Map<String, String> fields = new HashMap<>();
                JsonArray answers = JsonParser.parseString(Db.s(r, "answers")).getAsJsonArray();
                var form = Rules.objects(JsonParser.parseString(Db.s(r, "body")).getAsJsonObject(), "form");
                // By the wording of the question, so a changed copy of a form still finds the answers it shares.
                for (int i = 0; i < form.size() && i < answers.size(); i++) {
                    fields.put("q:" + Rules.slug(form.get(i).get("q").getAsString()), answers.get(i).getAsString());
                }
                String state = Db.s(r, "state");
                add(out, FORM + Rules.slug(Db.s(r, "name")), new Rec(Db.l(r, "created"), r.get("decided") == null ? 0 : Db.l(r, "decided"), state.equals("final") ? "refused" : state, fields));
            }
        }
        for (String kind : List.of("permit", "licence")) {
            if (wanted.contains(kind)) {
                for (Map<String, Object> r : Db.rows(c, "SELECT detail, state, created, expires FROM gov_civic WHERE nation_id=? AND subject=? AND kind=? ORDER BY id", nation, who, kind.equals("permit") ? "visa" : "license")) {
                    boolean over = Set.of("expired", "revoked", "replaced").contains(Db.s(r, "state"));
                    add(out, kind, new Rec(Db.l(r, "created"), over ? Db.l(r, "expires") : 0, Db.s(r, "state"), Map.of("kind", Db.s(r, "detail").split("\\|", 2)[0])));
                }
            }
        }
        for (String kind : List.of("fine", "tax")) {
            if (wanted.contains(kind)) {
                for (Map<String, Object> r : Db.rows(c, kind.equals("fine") ? "SELECT amount, paid, status, created FROM gov_fines WHERE nation_id=? AND player=? ORDER BY id" : "SELECT amount, paid, status, created FROM gov_tax_bills WHERE nation_id=? AND payer=? ORDER BY id", nation, who)) {
                    String s = Db.s(r, "status");
                    boolean owed = Set.of("unpaid", "overdue", "delinquent").contains(s);
                    add(out, kind, new Rec(time(r.get("created")), 0, owed ? "unpaid" : s.equals("paid") ? "paid" : "other", Map.of("amount", String.valueOf(Db.i(r, "amount")), "owed", String.valueOf(owed ? Db.i(r, "amount") - Db.i(r, "paid") : 0))));
                }
            }
        }
        if (wanted.contains("case")) {
            for (Map<String, Object> r : Db.rows(c, "SELECT h.code, h.verdict, c.created, c.verdict_at FROM gov_cases c JOIN gov_case_charges h ON h.case_id=c.id WHERE c.nation_id=? AND c.defendant=? AND c.expunged=0 AND c.sealed=0"
                + " AND c.status NOT IN ('draft','reversed','pardoned','remanded','dismissed','withdrawn') ORDER BY c.id", nation, who)) {
                String v = Db.s(r, "verdict");
                add(out, "case", new Rec(time(r.get("created")), v == null ? 0 : time(r.get("verdict_at")), "guilty".equals(v) || "not_guilty".equals(v) ? v : "open", Map.of("law", Db.s(r, "code"))));
            }
        }
        if (wanted.contains("office")) {
            for (Map<String, Object> r : Db.rows(c, "SELECT role, started, ended FROM gov_role_terms WHERE nation_id=? AND player=? ORDER BY id", nation, who)) {
                add(out, "office", new Rec(time(r.get("started")), time(r.get("ended")), r.get("ended") == null ? "held" : "ended", Map.of("kind", Db.s(r, "role").replace('_', ' '))));
            }
        }
        if (wanted.contains("note")) {
            for (Map<String, Object> r : Db.rows(c, "SELECT target, broke, at FROM gov_rule_notes WHERE nation_id=? AND player=? ORDER BY id", nation, who)) {
                add(out, "note", new Rec(Db.l(r, "at"), 0, Db.b(r, "broke") ? "broke" : "followed", Map.of("law", Db.s(r, "target"))));
            }
        }
        // Ids are not always in the order things happened: imported history has its own dates.
        out.values().forEach(l -> l.sort(Comparator.comparingLong(Rec::at)));
        return out;
    }

    private static void add(Map<String, List<Rec>> out, String key, Rec r) {
        out.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
    }

    /** The records a condition looks at: with one outcome if it names one, and of the last days if it says so. */
    static List<Rec> choose(List<Rec> all, String pick, String state, int within, long now) {
        List<Rec> fit = all.stream().filter(r -> (state.isEmpty() || r.state.equals(state)) && (within <= 0 || r.at > now - within * DAY)).toList();
        return fit.isEmpty() ? fit : switch (pick) {
            case "first" -> List.of(fit.getFirst());
            case "latest" -> List.of(fit.getLast());
            default -> fit;
        };
    }

    /** One detail of a record, or null if it has none: a form without that question, or the end of something that goes on. */
    static String field(Rec r, String f, long now) {
        return switch (f) {
            case "state" -> r.state;
            case "days" -> String.valueOf((now - r.at) / DAY);
            case "ended" -> r.ended <= 0 ? null : String.valueOf(Math.max(0, now - r.ended) / DAY);
            default -> r.fields.get(f);
        };
    }
}
