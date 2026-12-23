package net.civmc.government;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import org.bukkit.command.CommandSender;

/**
 * A draft bill written as one document in the website's editor. The site keeps the newest text in gov_bill_docs; the
 * plugin checks it here and, if all of it is valid, makes it the bill in one transaction. Until then the bill keeps its
 * last valid version and cannot be submitted.
 */
final class BillDoc {

    /** One section of a bill. */
    record Section(String code, String title, String heading, String body, boolean offence, int min, int max, int minFine, int maxFine,
        String jury, Integer convict, boolean bailable, boolean suspendable, String offenseClass, Integer ticket) {

        /** {field, what is wrong with it}, or null. */
        String[] error() {
            if (title.isEmpty() || title.length() > 64 || title.contains(":")) {
                return new String[] {"title", title.isEmpty() ? "Name the chapter this section belongs to." : "A chapter name has at most 64 characters and no colon."};
            }
            if (heading.isEmpty() || heading.length() > 128) {
                return new String[] {"heading", heading.isEmpty() ? "Give this section a heading." : "A heading has at most 128 characters."};
            }
            if (body.isEmpty() || body.length() > 8000) {
                return new String[] {"body", body.isEmpty() ? "Write what this section says." : "A section has at most 8000 characters. Split it in two."};
            }
            if (min > max || minFine > maxFine) {
                return new String[] {min > max ? "max" : "maxf", "The smallest " + (min > max ? "sentence" : "fine") + " is larger than the largest."};
            }
            if (ticket != null && maxFine > 0 && (ticket < minFine || ticket > maxFine)) {
                return new String[] {"ticket", "A ticket must lie within the fine, " + minFine + " to " + maxFine + "."};
            }
            return null;
        }

        void insert(Connection c, int nation, int bill, String number) throws SQLException {
            boolean ticketOnly = ticket != null && maxFine == 0;
            Db.insert(c, "INSERT INTO gov_sections (nation_id, bill_id, code, title, heading, body, min_days, max_days, min_fine, max_fine, status, jury, convict_percent, bailable, suspendable, offense_class, ticket_fine, offence)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?, ?, ?, ?, ?, ?)",
                nation, bill, number, title, heading, body, min, max, ticketOnly ? 0 : minFine, ticketOnly ? ticket : maxFine, jury, convict, bailable, suspendable, offenseClass, ticket, offence);
        }
    }

    String title = "";
    String preamble;
    Integer sunsetHours;
    final List<Section> sections = new ArrayList<>();
    /** {type, arg1, arg2} */
    final List<String[]> actions = new ArrayList<>();
    /** "s2.heading: Give this section a heading." The editor shows each beside the part it names. */
    final List<String> problems = new ArrayList<>();

    /** Reads a document. `check` validates one change and may normalise its arguments: (type, {arg1, arg2}) -> error or null. */
    static BillDoc parse(String json, BiFunction<String, String[], String> check) {
        BillDoc doc = new BillDoc();
        try {
            doc.read(JsonParser.parseString(json).getAsJsonObject(), check);
        } catch (RuntimeException e) {
            doc.problems.add("title: This text could not be read. Reload the page and try again.");
        }
        return doc;
    }

    private void read(JsonObject in, BiFunction<String, String[], String> check) {
        title = in.get("title").getAsString().trim();
        if (title.isEmpty() || title.length() > 128) {
            problems.add("title: " + (title.isEmpty() ? "Give the bill a title." : "A title has at most 128 characters."));
        }
        preamble = Constitution.text(in, "preamble");
        if (preamble != null && preamble.length() > 4000) {
            problems.add("preamble: The preamble has at most 4000 characters.");
        }
        Integer days = Constitution.whole(in, "sunset", 4, "sunset: The number of days", problems);
        sunsetHours = days == null || days == 0 ? null : days * 24;
        List<JsonObject> given = Constitution.objects(in, "sections");
        List<JsonObject> changes = Constitution.objects(in, "actions");
        if (given.size() > 200 || changes.size() > 200) {
            problems.add("title: A bill has at most 200 sections and 200 changes.");
            return;
        }
        Set<String> codes = new HashSet<>();
        for (int i = 0; i < given.size(); i++) {
            JsonObject o = given.get(i);
            String at = "s" + i + ".";
            String raw = Constitution.text(o, "code");
            String code = Legislature.code(raw);
            if (raw != null && code == null) {
                problems.add(at + "code: A section number looks like 5.1.");
            } else if (code != null && !codes.add(code)) {
                problems.add(at + "code: Two sections are numbered " + code + ".");
            }
            boolean offence = o.has("offence") && o.get("offence").getAsBoolean();
            String jury = Constitution.text(o, "jury");
            Integer convict = offence ? Constitution.whole(o, "convict", 3, at + "convict: The share of votes", problems) : null;
            String cls = offence ? Constitution.text(o, "cls") : null;
            cls = cls == null ? null : cls.toLowerCase().replace(' ', '_');
            if (cls != null && !cls.matches("[a-z_]{1,16}")) {
                problems.add(at + "cls: A class is one or two words, such as felony.");
            }
            Section s = new Section(code, words(o, "title").toUpperCase(), words(o, "heading").toUpperCase(), o.has("body") ? o.get("body").getAsString().trim() : "", offence,
                offence ? number(o, "min", at) : 0, offence ? number(o, "max", at) : 0, offence ? number(o, "minf", at) : 0, offence ? number(o, "maxf", at) : 0,
                offence && Set.of("required", "none").contains(o.has("jury") ? o.get("jury").getAsString() : "") ? o.get("jury").getAsString() : null,
                convict == null || convict == 0 ? null : Math.min(100, convict), !offence || !o.has("nobail") || !o.get("nobail").getAsBoolean(),
                !offence || !o.has("nosuspend") || !o.get("nosuspend").getAsBoolean(), cls,
                offence ? Constitution.whole(o, "ticket", 5, at + "ticket: The ticket", problems) : null);
            if (jury != null && !jury.equals("required")) {
                problems.add(at + "jury: Choose who decides the case.");
            }
            String[] error = s.error();
            if (error != null) {
                problems.add(at + error[0] + ": " + error[1]);
            }
            sections.add(s);
        }
        for (int i = 0; i < changes.size(); i++) {
            JsonObject o = changes.get(i);
            String type = String.valueOf(Constitution.text(o, "type"));
            String[] args = {value(o, "arg1"), value(o, "arg2")};
            String error = !Legislature.ACTIONS.containsKey(type) ? "This change is not known." : args[0] != null && args[0].length() > 64 || args[1] != null && args[1].length() > 255 ? "This change is too long."
                : check.apply(type, args);
            if (error != null) {
                problems.add("a" + i + ": " + error.replace('\n', ' '));
            }
            actions.add(new String[] {type, args[0], args[1]});
        }
    }

    private static String words(JsonObject o, String key) {
        String v = o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
        return v.replaceAll("\\s+", " ").trim();
    }

    /** An argument as given: unlike elsewhere, "none" is a value here. */
    private static String value(JsonObject o, String key) {
        String v = words(o, key);
        return v.isEmpty() ? null : v;
    }

    private int number(JsonObject o, String key, String at) {
        return Constitution.or0(Constitution.whole(o, key, 5, at + key + ": This", problems));
    }

    /** /bill load: the website asks this after saving a draft's text. Replies with what to fix, or the numbers given to new sections. */
    static void load(GovernmentPlugin plugin, CommandSender sender, Nations.Nation n, int bill) {
        plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_bill_docs WHERE bill_id=?", bill), row -> {
            if (row == null) {
                Msg.err(sender, "There is nothing new to save.");
                return;
            }
            Set<String> planned = new HashSet<>();
            BillDoc doc = parse(Db.s(row, "doc"), (type, a) -> plugin.legislature().validate(n, type, a, planned));
            if (!doc.problems.isEmpty()) {
                Msg.err(sender, "Not ready.\nFix " + String.join("\nFix ", doc.problems));
                return;
            }
            plugin.db().query(sender, c -> Db.transaction(c, t -> doc.store(t, n.id, bill, ((Number) row.get("rev")).longValue())), codes -> {
                if (codes == null) {
                    Msg.err(sender, "The bill changed while it was being saved. Save again.");
                    return;
                }
                StringBuilder out = new StringBuilder("Saved.");
                for (int i = 0; i < codes.size(); i++) {
                    out.append("\nNumber ").append(i).append(" ").append(codes.get(i));
                }
                Msg.ok(sender, out.toString());
            });
        });
    }

    /** Makes this the bill. Returns each section's number, or null if a newer text arrived or the bill is no longer a draft. */
    private List<String> store(Connection c, int nation, int bill, long rev) throws SQLException {
        if (Db.row(c, "SELECT id FROM gov_bills WHERE id=? AND status='draft' FOR UPDATE", bill) == null
            || Db.update(c, "DELETE FROM gov_bill_docs WHERE bill_id=? AND rev=?", bill, rev) == 0) {
            return null;
        }
        Db.update(c, "UPDATE gov_bills SET title=?, preamble=?, sunset_hours=? WHERE id=?", title, preamble, sunsetHours, bill);
        Db.update(c, "DELETE FROM gov_sections WHERE bill_id=?", bill);
        Db.update(c, "DELETE FROM gov_bill_actions WHERE bill_id=?", bill);
        String[] codes = new String[sections.size()];
        // Sections with a number go first, so the automatic numbers avoid them.
        for (boolean auto : new boolean[] {false, true}) {
            for (int i = 0; i < codes.length; i++) {
                Section s = sections.get(i);
                if ((s.code == null) == auto) {
                    codes[i] = auto ? Legislature.nextCode(c, nation, bill, s.title) : s.code;
                    s.insert(c, nation, bill, codes[i]);
                }
            }
        }
        for (String[] a : actions) {
            Db.insert(c, "INSERT INTO gov_bill_actions (bill_id, type, arg1, arg2) VALUES (?, ?, ?, ?)", bill, a[0], a[1], a[2]);
        }
        return List.of(codes);
    }
}
