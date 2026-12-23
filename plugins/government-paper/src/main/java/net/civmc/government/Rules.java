package net.civmc.government;

import static net.civmc.government.Msg.esc;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.civmc.government.Nations.Department;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import net.civmc.government.Nations.Role;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Rules a nation writes itself, on the website, from questions, conditions and results instead of code. A rule is asked
 * for with its form ("request"), checked by itself for people who are around ("watch"), or only written down
 * ("record"), for what the game cannot check.
 *
 * A draft belongs to its author. Once finished its text never changes: what a legislature or a department starts is what
 * it read. A rule starts and ends like a licence or a permit rule does (key "rule.<area>.<id>"), so a bill, a
 * department's head, its vote and "only by law" all work for it.
 *
 * What a rule can do is limited here and not by what its author writes. It never gives an office with powers, never
 * fines or removes anyone who did not ask for something, and makes citizens only by law and after someone looked at it.
 */
final class Rules {

    static final String KEY = "rule.";
    private static final Set<String> STARTS = Set.of("request", "watch", "record"), TYPES = Set.of("yesno", "choice", "number", "text"), OPS = Set.of(">=", "<=", "=", "!=");
    private static final Set<String> RESULTS = Set.of("status", "citizen", "office", "fee", "notify", "tell", "record");
    private static final long DAY = 86_400_000L;

    /** A finished rule. */
    record Rule(int id, int nation, UUID author, String name, String area, JsonObject body, String status, Integer replaces, String origin) {
        boolean active() {
            return status.equals("active");
        }

        String text(String key, String otherwise) {
            return body.has(key) && !body.get(key).isJsonNull() ? body.get(key).getAsString() : otherwise;
        }

        int number(String key, int otherwise) {
            return LawRules.number(text(key, null), otherwise);
        }

        List<JsonObject> list(String key) {
            return objects(body, key);
        }
    }

    private final GovernmentPlugin plugin;
    private final Map<Integer, Rule> rules = new java.util.LinkedHashMap<>();
    private int minutes;

    Rules(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void load(Connection c) throws SQLException {
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_rules WHERE status<>'draft' ORDER BY id")) {
            rules.put(Db.i(r, "id"), read(r));
        }
    }

    private static Rule read(Map<String, Object> r) {
        return new Rule(Db.i(r, "id"), Db.i(r, "nation_id"), Db.u(r, "author"), Db.s(r, "name"), Db.s(r, "area"), JsonParser.parseString(Db.s(r, "body")).getAsJsonObject(), Db.s(r, "status"),
            r.get("replaces") == null ? null : Db.i(r, "replaces"), Db.s(r, "origin"));
    }

    // ------------------------------------------------------------------ what a rule may say

    static List<JsonObject> objects(JsonObject o, String key) {
        List<JsonObject> out = new ArrayList<>();
        if (o.has(key) && o.get(key).isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray(key)) {
                if (e.isJsonObject()) {
                    out.add(e.getAsJsonObject());
                }
            }
        }
        return out;
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString().trim() : "";
    }

    /** "Work permit form" as "work_permit_form": how another rule refers to this one. */
    static String slug(String name) {
        return name.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "_").replaceAll("^_|_$", "");
    }

    /**
     * What is wrong with a rule, a line for each. `roles` maps the offices of the nation, in lower case, to whether they
     * hold any power; `others` maps the short names of its finished rules to them, for conditions about earlier forms.
     */
    static List<String> problems(JsonObject o, Map<String, Boolean> roles, Map<String, JsonObject> others) {
        List<String> out = new ArrayList<>();
        Map<String, JsonObject> known = new HashMap<>(others);
        known.put(slug(str(o, "name")), o);
        String name = str(o, "name"), start = str(o, "start");
        if (!name.matches("[A-Za-z0-9][A-Za-z0-9 ',-]{2,47}")) {
            out.add("Give the rule a name of 3 to 48 letters.");
        }
        if (!Nations.JURISDICTIONS.contains(str(o, "area"))) {
            out.add("Choose which part of government the rule belongs to.");
        }
        if (!STARTS.contains(start)) {
            out.add("Choose how the rule works.");
            return out;
        }
        if (str(o, "about").length() > 2000 || (start.equals("record") && str(o, "about").length() < 10)) {
            out.add(start.equals("record") ? "Write what the rule says, in 10 to 2,000 characters." : "The explanation has at most 2,000 characters.");
        }
        if (start.equals("record")) {
            return out;
        }
        List<JsonObject> form = objects(o, "form"), results = objects(o, "result");
        if (form.size() > 12) {
            out.add("A form has at most 12 questions.");
        }
        if (start.equals("watch") && !form.isEmpty()) {
            out.add("A rule that is checked by itself has no form, as nobody fills one in.");
        }
        for (int i = 0; i < form.size(); i++) {
            JsonObject q = form.get(i);
            List<String> options = options(q);
            if (str(q, "q").length() < 3 || str(q, "q").length() > 200 || !TYPES.contains(str(q, "type"))) {
                out.add("Question " + (i + 1) + ": write a question of 3 to 200 characters and choose how it is answered.");
            } else if (str(q, "type").equals("choice") && (options.size() < 2 || options.size() > 12 || options.stream().anyMatch(x -> x.isBlank() || x.length() > 60) || Set.copyOf(options).size() != options.size())) {
                out.add("Question " + (i + 1) + ": give 2 to 12 different answers to choose from.");
            }
        }
        if (form.stream().map(q -> slug(str(q, "q"))).distinct().count() < form.size()) {
            out.add("Two questions are the same. Word them differently.");
        }
        conditions(o, form, roles, known, 0, out);
        if (start.equals("watch") && objects(o, "when").isEmpty()) {
            out.add("Add a condition. Without one the rule would apply to everybody.");
        }
        if (results.isEmpty() || results.size() > 6) {
            out.add("Choose 1 to 6 things that happen.");
        }
        int standing = 0;
        for (JsonObject r : results) {
            String what = str(r, "do");
            standing += Set.of("status", "citizen").contains(what) ? 1 : 0;
            String error = !RESULTS.contains(what) ? "Choose what happens." : start.equals("watch") && !Set.of("notify", "tell", "record").contains(what)
                ? "A rule that is checked by itself can send notices and keep a record. To give, charge or take something, let people ask with a form or let an official decide."
                : switch (what) {
                    case "status" -> !Immigration.PERMITS.contains(str(r, "level")) ? "Choose which permit is given." : !str(r, "days").matches("\\d{0,4}") ? "A permit lasts a whole number of days, up to 9,999."
                        : str(r, "fee").isEmpty() ? null : formula(str(r, "fee"), form);
                    case "office" -> !roles.containsKey(str(r, "role").toLowerCase()) ? "Choose which title is given." : roles.get(str(r, "role").toLowerCase())
                        ? str(r, "role").replace('_', ' ') + " has powers, so a rule cannot give it. It has to be filled the way the constitution says." : null;
                    case "fee" -> str(r, "amount").isEmpty() ? "Write how much is charged." : formula(str(r, "amount"), form);
                    case "notify", "tell" -> str(r, "text").length() < 3 || str(r, "text").length() > 300 ? "Write a notice of 3 to 300 characters." : null;
                    default -> null;
                };
            if (error != null && !out.contains(error)) {
                out.add(error);
            }
        }
        if (standing > 1) {
            out.add("A rule gives one status: a permit or citizenship, not several.");
        }
        if (start.equals("request")) {
            if (!Set.of("auto", "official").contains(str(o, "decide"))) {
                out.add("Choose who decides.");
            }
            if (!str(o, "by").isEmpty() && !roles.containsKey(str(o, "by").toLowerCase())) {
                out.add("The office that decides does not exist.");
            }
            for (String k : List.of("within", "appeal", "again")) {
                if (!str(o, k).matches("\\d{0,3}")) {
                    out.add("Deadlines are whole numbers of days, up to 999.");
                    break;
                }
            }
            if (!Set.of("", "wait", "approve", "refuse").contains(str(o, "missed"))) {
                out.add("Choose what happens when nobody decides in time.");
            }
        }
        return out;
    }

    private static List<String> options(JsonObject q) {
        List<String> out = new ArrayList<>();
        if (q.has("options") && q.get("options").isJsonArray()) {
            q.getAsJsonArray("options").forEach(e -> out.add(e.getAsString().trim()));
        }
        return out;
    }

    private static void conditions(JsonObject group, List<JsonObject> form, Map<String, Boolean> roles, Map<String, JsonObject> known, int depth, List<String> out) {
        List<JsonObject> all = objects(group, "when");
        if (all.size() > 12) {
            out.add("Use at most 12 conditions in one group.");
        }
        for (JsonObject c : all) {
            if (c.has("when")) {
                if (depth > 0 || objects(c, "when").isEmpty()) {
                    out.add(depth > 0 ? "Groups of conditions cannot hold more groups." : "Fill in or remove the empty group of conditions.");
                } else {
                    conditions(c, form, roles, known, 1, out);
                }
                continue;
            }
            String v = str(c, "v"), x = str(c, "x"), src = str(c, "src"), type = kind(c, form, known);
            String error = v.equals("from") && src.startsWith(Records.FORM) && !known.containsKey(src.substring(5)) ? "There is no finished rule called \"" + src.substring(5).replace('_', ' ') + "\" to look back at."
                : v.equals("from") && !looksBack(c) ? "Choose what each condition looks back at, which one, and from when." : !v.equals("from") && !over(str(c, "over"), v) ? "Choose from when a statistic counts."
                : type == null ? "Choose what each condition looks at." : v.startsWith("office.") && !roles.containsKey(v.substring(7).toLowerCase()) ? "There is no office called " + v.substring(7).replace('_', ' ') + "."
                : !OPS.contains(str(c, "op")) || (!Set.of("number", "level").contains(type) && !Set.of("=", "!=").contains(str(c, "op"))) ? "Choose how each condition compares."
                : switch (type) {
                    case "yesno", "flag" -> Set.of("yes", "no").contains(x) ? null : "Choose yes or no in each condition.";
                    case "choice" -> options(question(c, form, known)).contains(x) ? null : "A condition expects an answer that its question does not offer.";
                    case "level" -> Immigration.LEVELS.contains(x) ? null : "Choose a status in each condition.";
                    case "state" -> Records.source(src).states().containsKey(x) ? null : "Choose an outcome in each condition.";
                    case "word" -> !x.isEmpty() && x.length() <= 60 ? null : "Write what each condition compares with.";
                    case "text" -> "An answer in someone's own words cannot be checked by the game. Let an official decide about it.";
                    default -> x.isEmpty() ? "Write a number in each condition." : formula(x, form);
                };
            if (error != null && !out.contains(error)) {
                out.add(error);
            }
        }
    }

    /** Whether a condition about earlier records says clearly which of them it means. */
    private static boolean looksBack(JsonObject c) {
        Records.Source source = Records.source(str(c, "src"));
        return source != null && !str(c, "src").equals("form") && Records.PICKS.contains(str(c, "pick")) && (str(c, "state").isEmpty() || source.states().containsKey(str(c, "state"))) && str(c, "within").matches("\\d{0,4}")
            && Set.of("", "yes", "no").contains(str(c, "none"));
    }

    private static boolean over(String over, String v) {
        return over.isEmpty() || Stats.TIMED.contains(v) && (Set.of("permit", "citizen").contains(over) || over.matches("(last|first):[1-9]\\d{0,3}"));
    }

    /** The question a condition is about: of this form, or of an earlier one. Null if it is about something else. */
    private static JsonObject question(JsonObject c, List<JsonObject> form, Map<String, JsonObject> known) {
        String v = str(c, "v"), f = str(c, "f"), src = str(c, "src");
        if (v.matches("answer\\.\\d{1,2}")) {
            int i = Integer.parseInt(v.substring(7));
            return i < form.size() ? form.get(i) : null;
        }
        JsonObject other = v.equals("from") && src.startsWith(Records.FORM) && f.startsWith("q:") ? known.get(src.substring(5)) : null;
        return other == null ? null : objects(other, "form").stream().filter(q -> slug(str(q, "q")).equals(f.substring(2))).findFirst().orElse(null);
    }

    /** How a condition's subject compares: number, level, yesno, choice, text, flag, state or word. Null if there is no such thing. */
    private static String kind(JsonObject c, List<JsonObject> form, Map<String, JsonObject> known) {
        String v = str(c, "v"), f = str(c, "f");
        JsonObject q = question(c, form, known);
        if (q != null) {
            return str(c, "pick").equals("count") ? "number" : str(q, "type");
        }
        if (v.equals("from")) {
            Records.Source source = Records.source(str(c, "src"));
            return source == null ? null : str(c, "pick").equals("count") ? "number" : f.equals("state") ? "state" : source.fields().containsKey(f) ? source.fields().get(f)[1] : null;
        }
        return v.matches("(accepted|office)\\.\\w{1,48}") ? "flag" : !Stats.VARIABLES.containsKey(v) ? null : v.equals("status") ? "level" : "number";
    }

    /** What is wrong with a number that may be worked out from the variables ("10", "days_here * 2"), or null. */
    private static String formula(String text, List<JsonObject> form) {
        Map<String, Double> ones = new HashMap<>();
        Stats.VARIABLES.keySet().forEach(k -> ones.put(k, 1.0));
        for (int i = 0; i < form.size(); i++) {
            if (str(form.get(i), "type").equals("number")) {
                ones.put("answer_" + (i + 1), 1.0);
            }
        }
        if (text.length() > 120) {
            return "An amount has at most 120 characters.";
        }
        try {
            Expr.eval(text, ones);
            return null;
        } catch (IllegalArgumentException | ArithmeticException e) {
            return "\"" + text + "\" is not an amount: " + e.getMessage() + ". Use numbers, + - * /, min(), max() and the listed statistics.";
        }
    }

    // ------------------------------------------------------------------ whether it applies

    /** All that conditions can look at for one person: the statistics, earlier records and the rules those belong to. */
    record Facts(Map<String, Double> values, Map<String, List<Records.Rec>> past, Map<String, JsonObject> known) {
        static Facts of(Map<String, Double> values) {
            return new Facts(values, Map.of(), Map.of());
        }
    }

    /** What of a group's conditions is not met, in words. Empty if they are met. Never throws on odd data: that counts as not met. */
    static List<String> unmet(JsonObject group, List<JsonObject> form, Facts facts, List<String> answers) {
        List<String> missing = new ArrayList<>();
        List<JsonObject> all = objects(group, "when");
        for (JsonObject c : all) {
            if (c.has("when")) {
                missing.addAll(unmet(c, form, facts, answers));
            } else if (!holds(c, form, facts, answers)) {
                missing.add(say(c, form, facts));
            }
        }
        if (!str(group, "match").equals("any") || all.isEmpty()) {
            return missing;
        }
        boolean one = all.stream().anyMatch(c -> c.has("when") ? unmet(c, form, facts, answers).isEmpty() : holds(c, form, facts, answers));
        return one ? List.of() : List.of("one of these: " + String.join("; ", missing));
    }

    private static boolean holds(JsonObject c, List<JsonObject> form, Facts facts, List<String> answers) {
        String v = str(c, "v"), op = str(c, "op"), type = kind(c, form, facts.known);
        if (type == null) {
            return false;
        }
        try {
            if (v.startsWith("answer.")) {
                int i = Integer.parseInt(v.substring(7));
                return i < answers.size() && compares(answers.get(i), c, type, form, facts, answers);
            }
            if (v.equals("from")) {
                long now = System.currentTimeMillis();
                List<Records.Rec> fit = Records.choose(facts.past.getOrDefault(str(c, "src"), List.of()), str(c, "pick"), str(c, "state"), LawRules.number(str(c, "within"), 0), now);
                if (str(c, "pick").equals("count")) {
                    return compares(String.valueOf(fit.size()), c, type, form, facts, answers);
                }
                if (fit.isEmpty()) {
                    return str(c, "none").equals("yes");
                }
                java.util.function.Predicate<Records.Rec> test = r -> {
                    String is = Records.field(r, str(c, "f"), now);
                    return is != null && compares(is, c, type, form, facts, answers);
                };
                return str(c, "pick").equals("any") ? fit.stream().anyMatch(test) : fit.stream().allMatch(test);
            }
            Double known = facts.values.get(key(c));
            if (type.equals("flag")) {
                return (known != null && known == 1) == str(c, "x").equals("yes") == op.equals("=");
            }
            return known != null && compares(String.valueOf(known), c, type, form, facts, answers);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** A statistic and the time it counts over, as one name: "days_here@last:14". */
    private static String key(JsonObject c) {
        return str(c, "v").toLowerCase() + (str(c, "over").isEmpty() ? "" : "@" + str(c, "over"));
    }

    private static boolean compares(String is, JsonObject c, String type, List<JsonObject> form, Facts facts, List<String> answers) {
        String x = str(c, "x"), op = str(c, "op");
        if (!Set.of("number", "level").contains(type)) {
            return is.equalsIgnoreCase(type.equals("word") ? x.replace('_', ' ').replaceFirst("^§", "") : x) == op.equals("=");
        }
        double left = Double.parseDouble(is), right = type.equals("level") ? Immigration.LEVELS.indexOf(x) : Expr.eval(x, amounts(form, facts.values, answers));
        return switch (op) {
            case ">=" -> left >= right;
            case "<=" -> left <= right;
            case "=" -> left == right;
            default -> left != right;
        };
    }

    /** The variables an amount can use: the statistics, and the form's numbers as answer_1, answer_2... */
    static Map<String, Double> amounts(List<JsonObject> form, Map<String, Double> values, List<String> answers) {
        Map<String, Double> out = new HashMap<>(values);
        for (int i = 0; i < form.size() && i < answers.size(); i++) {
            if (str(form.get(i), "type").equals("number") && answers.get(i).matches("\\d{1,9}")) {
                out.put("answer_" + (i + 1), Double.parseDouble(answers.get(i)));
            }
        }
        return out;
    }

    private static String say(JsonObject c, List<JsonObject> form, Facts facts) {
        String v = str(c, "v"), x = str(c, "x"), op = str(c, "op"), type = kind(c, form, facts.known);
        String must = switch (op) {
            case ">=" -> "at least ";
            case "<=" -> "at most ";
            case "=" -> "";
            default -> "not ";
        };
        if (type == null) {
            return "a condition that no longer exists";
        }
        JsonObject q = question(c, form, facts.known);
        if (v.startsWith("answer.")) {
            return "\"" + str(q, "q") + "\" must be " + must + x;
        }
        if (v.equals("from")) {
            Records.Source source = Records.source(str(c, "src"));
            String pick = str(c, "pick"), state = str(c, "state"), within = str(c, "within");
            String what = source.label() + (str(c, "src").startsWith(Records.FORM) ? " for \"" + str(facts.known.get(str(c, "src").substring(5)), "name") + "\"" : "") + (state.isEmpty() ? "" : " (" + source.states().get(state).toLowerCase() + ")")
                + (within.isEmpty() || within.equals("0") ? "" : " in the last " + within + " days");
            return pick.equals("count") ? "how many times, " + what + ": " + must + x
                : (pick.equals("any") || pick.equals("every") ? pick : "the " + pick) + " " + what + ", " + (q != null ? "\"" + str(q, "q") + "\"" : str(c, "f").equals("state") ? "outcome" : source.fields().get(str(c, "f"))[0].toLowerCase()) + ": "
                + must + (type.equals("state") ? source.states().get(x).toLowerCase() : x);
        }
        if (type.equals("flag")) {
            boolean yes = x.equals("yes") == op.equals("=");
            String what = v.substring(v.indexOf('.') + 1).replace('_', ' ');
            return v.startsWith("office.") ? (yes ? "holding" : "not holding") + " the office of " + what : (yes ? "having been accepted" : "not having been accepted") + " under \"" + what + "\"";
        }
        String label = Stats.VARIABLES.get(v)[0], over = str(c, "over");
        double now = facts.values.getOrDefault(key(c), 0.0);
        String is = type.equals("level") ? Immigration.words(Immigration.LEVELS.get((int) Math.max(0, now))) : now >= Stats.NEVER ? "never" : String.valueOf((long) now);
        return Character.toLowerCase(label.charAt(0)) + label.substring(1) + (over.isEmpty() ? "" : ", " + (over.equals("permit") ? "since the present permit began" : over.equals("citizen") ? "since becoming a citizen"
            : over.startsWith("last") ? "in the last " + over.substring(5) + " days" : "in their first " + over.substring(6) + " days here")) + ": " + must + (type.equals("level") ? Immigration.words(x) : x) + " (now " + is + ")";
    }

    /** Runs something for every single condition of a rule, inside groups too. */
    private static void each(JsonObject group, java.util.function.Consumer<JsonObject> then) {
        for (JsonObject c : objects(group, "when")) {
            if (c.has("when")) {
                each(c, then);
            } else {
                then.accept(c);
            }
        }
    }

    /** The conditions that do not depend on what someone is about to answer. */
    private static JsonObject withoutAnswers(JsonObject group) {
        JsonObject out = new JsonObject();
        out.addProperty("match", str(group, "match"));
        JsonArray kept = new JsonArray();
        List<JsonObject> all = objects(group, "when");
        boolean asks = all.stream().anyMatch(c -> str(c, "v").startsWith("answer."));
        // Where one of several is enough, an answer may be the one.
        if (!asks || !str(group, "match").equals("any")) {
            all.stream().filter(c -> !str(c, "v").startsWith("answer.")).map(c -> c.has("when") ? withoutAnswers(c) : c).filter(c -> !c.has("when") || !c.getAsJsonArray("when").isEmpty()).forEach(kept::add);
        }
        out.add("when", kept);
        return out;
    }

    private static Set<String> sources(List<JsonObject> bodies) {
        Set<String> out = new LinkedHashSet<>();
        bodies.forEach(b -> each(b, c -> {
            if (str(c, "v").equals("from")) {
                out.add(str(c, "src"));
            }
        }));
        return out;
    }

    /** Reads someone's answers. Returns what is wrong with them, or null; the clean answers go in `out`. */
    static String answers(List<JsonObject> form, String json, List<String> out) {
        List<String> given = new ArrayList<>();
        try {
            JsonArray a = json == null || json.isBlank() ? new JsonArray() : JsonParser.parseString(json).getAsJsonArray();
            a.forEach(e -> given.add(e.isJsonNull() ? "" : e.getAsString().trim()));
        } catch (RuntimeException e) {
            return "Fill in the form on the website.";
        }
        for (int i = 0; i < form.size(); i++) {
            JsonObject q = form.get(i);
            String v = i < given.size() ? given.get(i) : "";
            boolean ok = switch (str(q, "type")) {
                case "yesno" -> Set.of("yes", "no").contains(v);
                case "choice" -> options(q).contains(v);
                case "number" -> v.matches("\\d{1,9}");
                default -> !v.isEmpty() && v.length() <= 600;
            };
            if (!ok) {
                return "Answer this question: " + str(q, "q");
            }
            out.add(v);
        }
        return null;
    }

    // ------------------------------------------------------------------ starting and ending, through LawRules

    Rule get(int id) {
        return rules.get(id);
    }

    /** The finished rule behind a key such as "rule.immigration.12", or null. */
    Rule byKey(Nation n, String key) {
        String[] k = key.toLowerCase().split("\\.");
        Rule r = k.length == 3 && k[2].matches("\\d{1,9}") ? rules.get(Integer.parseInt(k[2])) : null;
        return r != null && r.nation == n.id && r.area.equals(k[1]) ? r : null;
    }

    /** What is wrong with starting or ending a rule, or null. A department may do less than the law. */
    String error(Nation n, String key, String value, boolean department) {
        Rule r = byKey(n, key);
        if (r == null || r.status.equals("ended") || !value.matches("(?i)on|off")) {
            return r == null ? "There is no finished rule with that number here." : r.status.equals("ended") ? "\"" + r.name + "\" has ended. Make a changed copy of it." : "Write on to start the rule or off to end it.";
        }
        if (value.equalsIgnoreCase("off")) {
            return !r.active() ? "\"" + r.name + "\" has not started." : department && "law".equals(r.origin) ? "A law started \"" + r.name + "\", so only a law can end it. Put it in a bill." : null;
        }
        if (r.active()) {
            return "\"" + r.name + "\" is already in force.";
        }
        if (!n.flag("custom_rules")) {
            return "The constitution does not allow custom rules (custom_rules).";
        }
        List<String> wrong = problems(r.body, powers(n), known(n));
        if (!wrong.isEmpty()) {
            return wrong.get(0);
        }
        if (r.text("missed", "").equals("approve") && gives(r, "citizen") && !n.flag("rule_auto_citizenship") || r.text("decide", "").equals("auto") && gives(r, "citizen") && !n.flag("rule_auto_citizenship")) {
            return "The constitution wants an official to decide about every new citizen (rule_auto_citizenship).";
        }
        Rule same = rules.values().stream().filter(x -> x.nation == n.id && x.active() && !Integer.valueOf(x.id).equals(r.replaces) && slug(x.name).equals(slug(r.name))).findFirst().orElse(null);
        if (same != null) {
            return "There is already a rule called \"" + same.name + "\". End it first, or make a changed copy of it.";
        }
        if (department) {
            for (JsonObject x : r.list("result")) {
                if (Set.of("citizen", "office").contains(str(x, "do"))) {
                    return "Only a law can start a rule that gives citizenship or a title. Put it in a bill.";
                }
            }
            Rule old = r.replaces == null ? null : rules.get(r.replaces);
            if (old != null && old.active() && (!old.area.equals(r.area) || "law".equals(old.origin))) {
                return "This rule replaces one that " + (old.area.equals(r.area) ? "a law started" : "belongs to another department") + ". Put it in a bill.";
            }
        }
        return null;
    }

    static boolean gives(Rule r, String what) {
        return r.list("result").stream().anyMatch(x -> str(x, "do").equals(what) || (str(x, "do").equals("status") && str(x, "level").equals(what)));
    }

    /** The rule in force that gives a permit or citizenship. While there is one, nobody can ask for it another way. */
    Rule giving(Nation n, String what) {
        return !n.flag("custom_rules") ? null : rules.values().stream().filter(r -> r.nation == n.id && r.active() && r.text("start", "").equals("request") && gives(r, what)).findFirst().orElse(null);
    }

    private static Map<String, Boolean> powers(Nation n) {
        Map<String, Boolean> out = new HashMap<>();
        n.roles.values().stream().filter(r -> !r.isCitizen()).forEach(r -> out.put(r.name.toLowerCase(), !r.perms.isEmpty() || r.appointedBy.equals("ELECTION") || r.name.equalsIgnoreCase(n.setting("sovereign_role"))));
        return out;
    }

    /** Starts or ends a rule whose key and value were checked. */
    String set(Nation n, String key, String value, boolean department) {
        String error = error(n, key, value, department);
        if (error != null) {
            return error;
        }
        Rule r = byKey(n, key);
        boolean on = value.equalsIgnoreCase("on");
        if (on && r.replaces != null && rules.get(r.replaces) != null && rules.get(r.replaces).active()) {
            state(n, rules.get(r.replaces), "ended", null);
        }
        state(n, r, on ? "active" : "ended", department ? "department" : "law");
        return null;
    }

    private void state(Nation n, Rule r, String status, String origin) {
        rules.put(r.id, new Rule(r.id, r.nation, r.author, r.name, r.area, r.body, status, r.replaces, origin == null ? r.origin : origin));
        long now = System.currentTimeMillis();
        plugin.db().query(null, c -> {
            Db.update(c, "UPDATE gov_rules SET status=?, origin=COALESCE(?, origin), started=IF(?='active', ?, started), ended=IF(?='ended', ?, ended) WHERE id=?", status, origin, status, now, status, now, r.id);
            Db.log(c, n.id, "RULE", null, null, "\"" + r.name + "\" " + (status.equals("active") ? "started" : "ended"));
            List<Map<String, Object>> open = status.equals("ended") ? Db.rows(c, "SELECT * FROM gov_rule_cases WHERE rule_id=? AND state IN ('pending','appealed')", r.id) : List.of();
            Db.update(c, "UPDATE gov_rule_cases SET state='closed' WHERE rule_id=? AND state IN ('pending','appealed') AND ?='ended'", r.id, status);
            return open;
        }, open -> open.forEach(x -> plugin.notices().player(Db.u(x, "player"), n, "\"" + esc(r.name) + "\" has ended, so your request is closed.", true)));
    }

    /** A rule in the words of a notice: the rule "Residency". */
    String label(Nation n, String key) {
        return label(key);
    }

    /** By "rule.immigration.12" or "immigration.12". Its text and name never change, so the number is enough. */
    String label(String key) {
        String no = key.substring(key.lastIndexOf('.') + 1);
        Rule r = no.matches("\\d{1,9}") ? rules.get(Integer.parseInt(no)) : null;
        return r == null ? "a custom rule" : "the rule \"" + r.name + "\"";
    }

    // ------------------------------------------------------------------ /rule

    void command(CommandSender sender, String[] args) {
        String sub = args.length == 0 ? "help" : args[0].toLowerCase();
        Actor a = Actor.of(sender);
        Integer id = Msg.num(args, 1);
        if (a == null) {
            return;
        }
        switch (sub) {
            case "list" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n != null) {
                    StringBuilder out = new StringBuilder("<gold>Rules of " + esc(n.group) + "</gold>");
                    rules.values().stream().filter(r -> r.nation == n.id && r.active()).forEach(r -> out.append("\n<reset><white>").append(r.id).append("</white> <gray>").append(esc(r.name)).append(" (").append(esc(works(r))).append(")"));
                    Msg.send(sender, out + "\n<reset><gray>Read and use them at " + plugin.webUrl() + "/n/" + n.group + "/rules");
                }
            }
            case "stats" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                UUID who = args.length > 2 ? Msg.uuid(args[2]) : a.getUniqueId();
                if (n == null || Nations.fenced(sender, n)) {
                    return;
                }
                if (who == null || !seesStats(n, a.getUniqueId(), who)) {
                    Msg.err(sender, who == null ? "Unknown player." : "Only officials can look up someone else.");
                    return;
                }
                about(sender, n, who, v -> {
                    StringBuilder out = new StringBuilder("<gold>" + esc(Msg.name(who)) + " in " + esc(n.group) + "</gold>");
                    Stats.VARIABLES.forEach((k, d) -> out.append("\n<reset><gray>").append(esc(d[0])).append(": <white>").append(k.equals("status") ? Immigration.LEVELS.get(Math.max(0, v.get(k).intValue()))
                        : v.get(k) >= Stats.NEVER ? "never" : String.valueOf(v.get(k).longValue())).append("</white>"));
                    Msg.send(sender, out.toString());
                });
            }
            case "ready" -> ready(sender, a, id);
            case "start", "stop" -> {
                Rule r = id == null ? null : rules.get(id);
                Nation n = r == null ? null : plugin.nations().get(r.nation);
                if (n == null) {
                    Msg.err(sender, "There is no finished rule with that number.");
                } else if (!Nations.fenced(sender, n)) {
                    LawRules.command(plugin, sender, n, KEY + r.area + "." + r.id, sub.equals("start") ? "on" : "off", "ruleset " + r.area + "." + r.id + (sub.equals("start") ? " on" : " off"));
                }
            }
            case "drop" -> drop(sender, a, id);
            case "apply", "check" -> apply(sender, a, id, Msg.rest(args, 2), sub.equals("check"));
            case "approve", "refuse", "withdraw", "appeal", "decide" -> request(sender, a, sub, id, args);
            case "note" -> note(sender, a, args);
            case "reply" -> {
                String text = Msg.rest(args, 2);
                if (id == null || text.isBlank() || text.length() > 500) {
                    Msg.err(sender, "Write an answer of up to 500 characters.");
                    return;
                }
                plugin.db().query(sender, c -> Db.update(c, "UPDATE gov_rule_notes SET reply=? WHERE id=? AND player=? AND reply IS NULL", text, id, a.getUniqueId()),
                    k -> {
                        if (k == 1) {
                            Msg.ok(sender, "Your answer is on the record.");
                        } else {
                            Msg.err(sender, "You can answer a note about yourself once.");
                        }
                    });
            }
            default -> Msg.usage(sender, "/rule list <nation>, /rule stats <nation> [player]", "/rule apply <rule>, withdraw <request>, appeal <request> <why>",
                "Officials: /rule approve <request> [note], refuse <request> <reason>, note <nation> <rule or section> <player> <followed|broke> <what happened>",
                "Judges: /rule decide <request> <grant|uphold> <reason>", "Write rules at " + plugin.webUrl());
        }
    }

    private static String works(Rule r) {
        return switch (r.text("start", "")) {
            case "record" -> "on record only";
            case "watch" -> "automatic";
            default -> r.text("decide", "").equals("auto") ? "automatic" : "decided by an official";
        };
    }

    private boolean seesStats(Nation n, UUID me, UUID who) {
        return me.equals(who) || n.flag("statistics_public") || n.departments.values().stream().anyMatch(d -> Policies.members(n, d).contains(me)) || plugin.nations().has(n, me, Perm.REGISTRAR);
    }

    /** Who may write rules for a nation: those who propose laws, change them, or run a department. */
    boolean writer(Nation n, UUID who) {
        return plugin.nations().has(n, who, Perm.PROPOSE) || plugin.nations().has(n, who, Perm.AMEND) || n.departments.values().stream().anyMatch(d -> Policies.runs(n, d, who));
    }

    /** Finishes a draft written on the website: from here its text is fixed. */
    private void ready(CommandSender sender, Actor a, Integer id) {
        plugin.db().query(sender, c -> id == null ? null : Db.row(c, "SELECT * FROM gov_rules WHERE id=? AND author=? AND status='draft'", id, a.getUniqueId()), row -> {
            Nation n = row == null ? null : plugin.nations().get(Db.i(row, "nation_id"));
            if (n == null || Nations.fenced(sender, n)) {
                Msg.err(sender, "That is not a draft of yours.");
                return;
            }
            if (!writer(n, a.getUniqueId())) {
                Msg.err(sender, "Only people who can propose laws or who run a department write rules.");
                return;
            }
            JsonObject body;
            try {
                body = JsonParser.parseString(Db.s(row, "draft")).getAsJsonObject();
            } catch (RuntimeException e) {
                Msg.err(sender, "This draft could not be read.");
                return;
            }
            List<String> wrong = problems(body, powers(n), known(n));
            if (!wrong.isEmpty()) {
                Msg.err(sender, String.join("\n", wrong));
                return;
            }
            String name = str(body, "name"), area = str(body, "area"), text = body.toString();
            plugin.db().query(sender, c -> {
                // The version that was checked, not one saved a moment later.
                return Db.update(c, "UPDATE gov_rules SET status='ready', name=?, area=?, body=draft WHERE id=? AND status='draft' AND rev=?", name, area, id, Db.i(row, "rev"));
            }, k -> {
                if (k != 1) {
                    Msg.err(sender, "The draft changed while it was checked. Try again.");
                    return;
                }
                rules.put(id, new Rule(id, n.id, a.getUniqueId(), name, area, JsonParser.parseString(text).getAsJsonObject(), "ready", row.get("replaces") == null ? null : Db.i(row, "replaces"), null));
                Msg.ok(sender, "\"" + name + "\" is finished. It starts when a law or its department starts it.");
            });
        });
    }

    /** The author sets aside a finished rule that never started. Not while a bill or a vote names it: what is voted on stays. */
    private void drop(CommandSender sender, Actor a, Integer id) {
        Rule r = id == null ? null : rules.get(id);
        Nation n = r == null ? null : plugin.nations().get(r.nation);
        if (n == null || Nations.fenced(sender, n) || !r.status.equals("ready") || !r.author.equals(a.getUniqueId())) {
            Msg.err(sender, "Only its author can set aside a finished rule, before it starts.");
            return;
        }
        String key = r.area + "." + r.id;
        plugin.db().query(sender, c -> Db.count(c, "SELECT COUNT(*) FROM gov_bill_actions x JOIN gov_bills b ON b.id=x.bill_id WHERE x.type='ruleset' AND x.arg1=? AND b.status NOT IN ('enacted','rejected','vetoed','expired')", key)
            + Db.count(c, "SELECT COUNT(*) FROM gov_proposals WHERE type='ruleset' AND arg1=? AND status='open'", key) + Db.count(c, "SELECT COUNT(*) FROM gov_policy_votes WHERE k=? AND status='open'", KEY + key), used -> {
            if (used > 0) {
                Msg.err(sender, "A bill or a vote is about this rule, so it stays as it is.");
            } else if (rules.get(id).status.equals("ready")) {
                state(n, rules.get(id), "ended", null);
                Msg.ok(sender, "Set aside.");
            }
        });
    }

    // ------------------------------------------------------------------ requests

    /** The latest finished version of every rule of a nation, by short name. */
    private Map<String, JsonObject> known(Nation n) {
        Map<String, JsonObject> out = new HashMap<>();
        rules.values().stream().filter(r -> r.nation == n.id && (r.active() || !out.containsKey(slug(r.name)))).forEach(r -> out.put(slug(r.name), r.body));
        return out;
    }

    /** Gathers every value a rule can look at for one person. */
    private void about(CommandSender sender, Nation n, UUID who, java.util.function.Consumer<Map<String, Double>> then) {
        plugin.db().query(sender, c -> stored(c, n, who), s -> then.accept(values(n, who, s)));
    }

    /** As above, with the statistics over the times and the earlier records these rules ask about. */
    private Facts facts(Nation n, UUID who, Map<String, Double> values, Map<String, List<Records.Rec>> past, List<JsonObject> bodies) {
        bodies.forEach(b -> each(b, c -> {
            if (!str(c, "over").isEmpty()) {
                values.put(key(c), plugin.stats().over(n, who, str(c, "v"), str(c, "over")));
            }
        }));
        return new Facts(values, past, known(n));
    }

    private Map<String, Double> stored(Connection c, Nation n, UUID who) throws SQLException {
        Map<String, Double> out = Stats.stored(c, n.id, who);
        for (Map<String, Object> r : Db.rows(c, "SELECT DISTINCT r.name FROM gov_rule_cases x JOIN gov_rules r ON r.id=x.rule_id WHERE x.nation_id=? AND x.player=? AND x.state='granted'", n.id, who)) {
            out.put("accepted." + slug(Db.s(r, "name")), 1.0);
        }
        return out;
    }

    private Map<String, Double> values(Nation n, UUID who, Map<String, Double> stored) {
        Map<String, Double> out = plugin.stats().about(n, who, stored);
        n.roles.values().stream().filter(r -> !r.isCitizen() && r.holders.contains(who)).forEach(r -> out.put("office." + r.name.toLowerCase(), 1.0));
        return out;
    }

    /** Who decides about a rule's requests: the office it names, else its department, else the head of state. */
    Set<UUID> officials(Nation n, Rule r) {
        Set<UUID> out = new LinkedHashSet<>();
        Role by = n.role(r.text("by", ""));
        if (by != null) {
            out.addAll(by.holders);
        } else {
            n.departments.values().stream().filter(d -> d.jurisdictions.contains(r.area)).forEach(d -> out.addAll(Policies.members(n, d)));
            if (r.area.equals("immigration")) {
                out.addAll(plugin.nations().holdersOf(n, Perm.IMMIGRATION));
                out.addAll(plugin.nations().holdersOf(n, Perm.REGISTRAR));
            }
        }
        Role head = n.role(n.setting("sovereign_role"));
        if (out.isEmpty() && head != null) {
            out.addAll(head.holders);
        }
        return out;
    }

    /** Why this person cannot be given what the rule gives, or null. */
    private String barrier(Nation n, Rule r, UUID who) {
        if (plugin.civic().find(n, "exile", who) != null || plugin.immigration().barred(n, who)) {
            return Msg.name(who) + " is under an order to stay out of " + n.group + ".";
        }
        for (JsonObject x : r.list("result")) {
            String error = switch (str(x, "do")) {
                case "citizen" -> plugin.civic().foreign.barrier(n, who);
                case "status" -> plugin.immigration().barrier(n, who, str(x, "level"));
                case "office" -> {
                    Role role = n.role(str(x, "role"));
                    yield role == null || powers(n).getOrDefault(role.name.toLowerCase(), true) ? "The title this rule gives has changed, so it cannot be given now." : role.holders.contains(who) ? Msg.name(who) + " already has this title."
                        : !plugin.nations().isCitizen(n, who) ? "Only citizens can hold this title." : role.seats > 0 && role.holders.size() >= role.seats ? "Every place is taken." : null;
                }
                default -> null;
            };
            if (error != null) {
                return error;
            }
        }
        return null;
    }

    private void apply(CommandSender sender, Actor a, Integer id, String json, boolean check) {
        Rule r = id == null ? null : rules.get(id);
        Nation n = r == null ? null : plugin.nations().get(r.nation);
        UUID me = a.getUniqueId();
        List<JsonObject> form = r == null ? List.of() : r.list("form");
        List<String> answers = new ArrayList<>();
        if (n != null && Nations.fenced(sender, n)) {
            return;
        }
        String error = n == null || !n.active() || !r.active() || !r.text("start", "").equals("request") || !n.flag("custom_rules") ? "There is nothing to ask for under that number now." : answers(form, json, answers);
        // Checking comes before filling in: only what is not about the answers counts then.
        error = check && n != null && error != null && error.startsWith("Answer") ? null : error == null && !check ? barrier(n, r, me) : error;
        if (error != null) {
            Msg.err(sender, error);
            return;
        }
        long now = System.currentTimeMillis(), again = r.number("again", 0) * DAY;
        plugin.db().query(sender, c -> {
            Map<String, Double> s = stored(c, n, me);
            // Found by name, so a changed copy of the rule does not start the wait over.
            s.put("_open", (double) Db.count(c, "SELECT COUNT(*) FROM gov_rule_cases WHERE rule_id=? AND player=? AND state IN ('pending','appealed')", id, me));
            s.put("_refused", (double) Db.count(c, "SELECT COUNT(*) FROM gov_rule_cases x JOIN gov_rules g ON g.id=x.rule_id WHERE x.nation_id=? AND x.player=? AND g.name=? AND x.state IN ('refused','final') AND x.decided>?", n.id, me, r.name, now - again));
            s.put("_today", (double) Db.count(c, "SELECT COUNT(*) FROM gov_rule_cases WHERE rule_id=? AND state='granted' AND decided_by IS NULL AND decided>?", id, now - DAY));
            return Map.entry(s, Records.load(c, n.id, me, sources(List.of(r.body))));
        }, got -> {
            Map<String, Double> s = got.getKey();
            Facts facts = facts(n, me, values(n, me, s), got.getValue(), List.of(r.body));
            if (check) {
                List<String> missing = unmet(withoutAnswers(r.body), form, facts, answers);
                Msg.ok(sender, missing.isEmpty() ? "You meet every condition of \"" + r.name + "\"." : "Not yet. Missing:\n- " + String.join("\n- ", missing));
                return;
            }
            if (s.get("_open") > 0) {
                Msg.err(sender, "You already asked for this and are waiting for a decision.");
                return;
            }
            if (again > 0 && s.get("_refused") > 0) {
                Msg.err(sender, "You were refused recently. You can ask again " + r.number("again", 0) + " days after the decision.");
                return;
            }
            Map<String, Double> values = facts.values;
            List<String> missing = unmet(r.body, form, facts, answers);
            if (!missing.isEmpty()) {
                Msg.err(sender, "You do not meet the conditions yet. Missing: " + String.join("; ", missing) + ".");
                return;
            }
            boolean auto = r.text("decide", "").equals("auto") && s.get("_today") < Math.max(1, n.number("rule_daily_limit"));
            int within = r.number("within", 0);
            JsonArray saved = new JsonArray();
            answers.forEach(saved::add);
            plugin.db().query(sender, c -> Db.insert(c, "INSERT INTO gov_rule_cases (rule_id, nation_id, player, answers, state, created, due) SELECT ?, ?, ?, ?, 'pending', ?, ? FROM DUAL"
                + " WHERE NOT EXISTS (SELECT 1 FROM gov_rule_cases WHERE rule_id=? AND player=? AND state IN ('pending','appealed'))", id, n.id, me, saved.toString(), now, auto || within == 0 ? 0 : now + within * DAY, id, me), no -> {
                if (no <= 0) {
                    Msg.err(sender, "You already asked for this.");
                } else if (auto) {
                    grant(sender, n, r, no, me, null, "", answers, values, "pending");
                } else {
                    Msg.ok(sender, "Asked for \"" + r.name + "\" (#" + no + "). An official will decide" + (within > 0 ? " within " + within + " days." : "."));
                    ask(n, r, no, me, " asks for ");
                }
            });
        });
    }

    private void ask(Nation n, Rule r, int no, UUID who, String verb) {
        officials(n, r).stream().filter(u -> !u.equals(who)).forEach(u -> plugin.notices().player(u, n, esc(Msg.name(who)) + verb + "\"" + esc(r.name) + "\" (#" + no + "). Read it at " + plugin.webUrl() + "/rule/" + r.id, true));
    }

    /** An amount a rule charges, never below nothing or above what the nation allows the one who made the rule. */
    private int amount(Nation n, String text, List<JsonObject> form, Map<String, Double> values, List<String> answers, boolean department) {
        if (text.isEmpty()) {
            return 0;
        }
        try {
            int most = department ? n.number("rule_fee_limit") : 100_000;
            return (int) Math.max(0, Math.min(most, Math.floor(Expr.eval(text, amounts(form, values, answers)))));
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** Accepts a request and does what the rule says. `from` is the state it must be in. */
    private void grant(CommandSender sender, Nation n, Rule r, int no, UUID who, UUID by, String note, List<String> answers, Map<String, Double> values, String from) {
        String error = barrier(n, r, who);
        if (error != null) {
            if (by == null) {
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_rule_cases SET state='closed', reason=? WHERE id=? AND state=?", error, no, from));
            }
            Msg.err(sender, error);
            return;
        }
        long now = System.currentTimeMillis();
        plugin.db().query(sender, c -> {
            int k = Db.update(c, "UPDATE gov_rule_cases SET state='granted', decided=IF(?='appealed', decided, ?), decided_by=IF(?='appealed', decided_by, ?), judge=IF(?='appealed', ?, judge), reason=IF(?='appealed', reason, ?),"
                + " ruling=IF(?='appealed', ?, ruling) WHERE id=? AND state=?", from, now, from, by, from, by, from, note, from, note, no, from);
            if (k == 1) {
                Db.log(c, n.id, "RULE", by, who, Msg.name(who) + " was accepted under \"" + r.name + "\"" + (by == null ? " by itself" : ""));
            }
            return k;
        }, done -> {
            if (done != 1) {
                Msg.err(sender, "This request has already been decided.");
                return;
            }
            boolean department = "department".equals(r.origin);
            List<JsonObject> form = r.list("form");
            plugin.notices().player(who, n, "You are accepted under \"" + esc(r.name) + "\"." + (note.isBlank() ? "" : " " + esc(note)), true);
            for (JsonObject x : r.list("result")) {
                switch (str(x, "do")) {
                    case "status" -> plugin.immigration().give(n, who, str(x, "level"), LawRules.number(str(x, "days"), 0), amount(n, str(x, "fee"), form, values, answers, department), note);
                    case "citizen" -> plugin.civic().foreign.admit(n, who, e -> (e == null ? Set.<UUID>of() : officials(n, r)).forEach(u -> plugin.notices().player(u, n, esc(Msg.name(who)) + " could not be made a citizen: " + esc(e), true)));
                    case "office" -> plugin.nations().assign(n, str(x, "role"), who, by, "the rule \"" + r.name + "\"");
                    case "fee" -> {
                        int owed = amount(n, str(x, "amount"), form, values, answers, department);
                        if (owed > 0) {
                            plugin.treasury().charge(n, null, who, owed, null, "rule", "rule:" + no);
                        }
                    }
                    case "notify" -> plugin.notices().player(who, n, esc(str(x, "text")), true);
                    case "tell" -> officials(n, r).forEach(u -> plugin.notices().player(u, n, esc(Msg.name(who)) + ": " + esc(str(x, "text")), true));
                    default -> { }
                }
            }
            Msg.ok(sender, by == null ? "Accepted: you meet every condition of \"" + r.name + "\"." : "Accepted.");
        });
    }

    private void request(CommandSender sender, Actor a, String sub, Integer id, String[] args) {
        UUID me = a.getUniqueId();
        plugin.db().query(sender, c -> id == null ? null : Db.row(c, "SELECT * FROM gov_rule_cases WHERE id=?", id), row -> {
            Rule r = row == null ? null : rules.get(Db.i(row, "rule_id"));
            Nation n = r == null ? null : plugin.nations().get(r.nation);
            if (n == null || Nations.fenced(sender, n)) {
                Msg.err(sender, "There is no request with that number.");
                return;
            }
            UUID who = Db.u(row, "player");
            String state = Db.s(row, "state"), text = Msg.rest(args, 2);
            long now = System.currentTimeMillis();
            switch (sub) {
                case "withdraw" -> plugin.db().query(sender, c -> Db.update(c, "UPDATE gov_rule_cases SET state='withdrawn' WHERE id=? AND player=? AND state='pending'", id, me), k -> {
                    if (k == 1) {
                        Msg.ok(sender, "Request withdrawn.");
                    } else {
                        Msg.err(sender, "You can only withdraw your own request while it waits.");
                    }
                });
                case "approve", "refuse" -> {
                    String error = !officials(n, r).contains(me) ? "Only the officials in charge of \"" + r.name + "\" decide about it." : me.equals(who) ? "You cannot decide about yourself." : !state.equals("pending") ? "This request has already been decided."
                        : sub.equals("refuse") && (text.length() < 5 || text.length() > 500) ? "Write why, in 5 to 500 characters. " + Msg.name(who) + " will read it." : text.length() > 500 ? "A note has at most 500 characters." : null;
                    if (error != null) {
                        Msg.err(sender, error);
                    } else if (sub.equals("refuse")) {
                        refuse(sender, n, r, id, who, me, text);
                    } else {
                        about(sender, n, who, v -> grant(sender, n, r, id, who, me, text, given(row), v, "pending"));
                    }
                }
                case "appeal" -> {
                    int days = r.number("appeal", 0);
                    String error = !me.equals(who) ? "Only the person who asked can appeal." : !state.equals("refused") ? "Only a refusal can be appealed, and only once." : days == 0 ? "The rule gives no appeal."
                        : now > Db.l(row, "decided") + days * DAY ? "The " + days + " days to appeal are over." : text.length() < 5 || text.length() > 900 ? "Say why the refusal is wrong, in 5 to 900 characters." : null;
                    if (error != null) {
                        Msg.err(sender, error);
                        return;
                    }
                    plugin.db().query(sender, c -> Db.update(c, "UPDATE gov_rule_cases SET state='appealed', appeal=?, appealed=?, due=? WHERE id=? AND state='refused'", text, now, now + Math.max(1, days) * DAY, id), k -> {
                        if (k == 1) {
                            Msg.ok(sender, "Appealed. A judge will decide.");
                            judges(n).stream().filter(u -> !u.equals(who)).forEach(u -> plugin.notices().player(u, n, esc(Msg.name(who)) + " appeals a refusal under \"" + esc(r.name) + "\" (#" + id + "). Read it at " + plugin.webUrl() + "/rule/" + r.id, true));
                        }
                    });
                }
                default -> {
                    String choice = Msg.arg(args, 2) == null ? "" : args[2].toLowerCase(), why = Msg.rest(args, 3);
                    String error = !judges(n).contains(me) ? "Only a judge decides an appeal." : me.equals(who) || me.equals(Db.u(row, "decided_by")) ? "You are part of this matter, so another judge has to decide." : !state.equals("appealed") ? "Nothing is waiting for a judge here."
                        : !Set.of("grant", "uphold").contains(choice) || why.length() < 5 || why.length() > 500 ? "Choose, and write why in 5 to 500 characters." : null;
                    if (error != null) {
                        Msg.err(sender, error);
                    } else if (choice.equals("grant")) {
                        about(sender, n, who, v -> grant(sender, n, r, id, who, me, why, given(row), v, "appealed"));
                    } else {
                        plugin.db().query(sender, c -> Db.update(c, "UPDATE gov_rule_cases SET state='final', judge=?, ruling=? WHERE id=? AND state='appealed'", me, why, id), k -> {
                            if (k == 1) {
                                Msg.ok(sender, "Decided.");
                                plugin.notices().player(who, n, "Your appeal under \"" + esc(r.name) + "\" failed: " + esc(why), true);
                            }
                        });
                    }
                }
            }
        });
    }

    private static List<String> given(Map<String, Object> row) {
        List<String> out = new ArrayList<>();
        JsonParser.parseString(Db.s(row, "answers")).getAsJsonArray().forEach(e -> out.add(e.getAsString()));
        return out;
    }

    private Set<UUID> judges(Nation n) {
        Set<UUID> out = new LinkedHashSet<>(plugin.nations().holdersOf(n, Perm.JUDGE));
        out.addAll(plugin.nations().holdersOf(n, Perm.APPEALS_JUDGE));
        return out;
    }

    private void refuse(CommandSender sender, Nation n, Rule r, int no, UUID who, UUID by, String why) {
        long now = System.currentTimeMillis();
        plugin.db().query(sender, c -> {
            int k = Db.update(c, "UPDATE gov_rule_cases SET state='refused', decided=?, decided_by=?, reason=? WHERE id=? AND state='pending'", now, by, why, no);
            if (k == 1) {
                Db.log(c, n.id, "RULE", by, who, "A request under \"" + r.name + "\" was refused");
            }
            return k;
        }, k -> {
            if (k != 1) {
                Msg.err(sender, "This request has already been decided.");
                return;
            }
            Msg.ok(sender, "Refused.");
            int days = r.number("appeal", 0);
            plugin.notices().player(who, n, "Your request under \"" + esc(r.name) + "\" was refused: " + esc(why) + (days > 0 ? " You can appeal to a judge within " + days + " days, at " + plugin.webUrl() + "/rule/" + r.id : ""), true);
        });
    }

    // ------------------------------------------------------------------ the record

    /** An official writes down that someone followed or broke a rule. It has no effect by itself; the person can answer it. */
    private void note(CommandSender sender, Actor a, String[] args) {
        Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
        UUID me = a.getUniqueId(), who = Msg.uuid(Msg.arg(args, 3));
        String target = Msg.arg(args, 2), how = Msg.arg(args, 4) == null ? "" : args[4].toLowerCase(), text = Msg.rest(args, 5);
        if (n == null || Nations.fenced(sender, n)) {
            return;
        }
        Rule r = target != null && target.matches("\\d{1,9}") ? rules.get(Integer.parseInt(target)) : null;
        String code = r == null && target != null && target.contains(".") ? Legislature.code(target) : null;
        boolean official = r != null ? officials(n, r).contains(me) : n.departments.values().stream().anyMatch(d -> Policies.members(n, d).contains(me));
        String error = r == null && code == null || r != null && (r.nation != n.id || !r.active()) ? "Name a rule or a law that is in force." : !official ? "Only officials keep this record." : who == null || who.equals(me) ? "Name the player it is about. You cannot write about yourself."
            : !Set.of("followed", "broke").contains(how) || text.length() < 5 || text.length() > 500 ? "Choose followed or broke, and write what happened in 5 to 500 characters." : null;
        if (error != null) {
            Msg.err(sender, error);
            return;
        }
        String key = r != null ? String.valueOf(r.id) : code, label = r != null ? "\"" + r.name + "\"" : "Sec. " + code;
        plugin.db().query(sender, c -> code != null && Db.count(c, "SELECT COUNT(*) FROM gov_sections WHERE nation_id=? AND code=? AND status='active'", n.id, code) == 0 ? 0
            : Db.insert(c, "INSERT INTO gov_rule_notes (nation_id, target, player, author, broke, body, at) VALUES (?, ?, ?, ?, ?, ?, ?)", n.id, key, who, me, how.equals("broke"), text, System.currentTimeMillis()), no -> {
            if (no == 0) {
                Msg.err(sender, "There is no law in force with that number.");
                return;
            }
            Msg.ok(sender, "Written down (#" + no + ").");
            plugin.notices().player(who, n, esc(a.getName()) + " noted that you " + how + " " + esc(label) + ": " + esc(text) + " You can answer once at " + plugin.webUrl() + "/n/" + n.group + "/rules", true);
        });
    }

    // ------------------------------------------------------------------ the clock

    /** Every minute: deadlines. Every ten: rules that are checked by themselves, for the people who are around. */
    void tick() {
        long now = System.currentTimeMillis();
        plugin.db().query(null, c -> Db.rows(c, "SELECT * FROM gov_rule_cases WHERE state IN ('pending','appealed') AND due>0 AND due<=?", now), due -> {
            for (Map<String, Object> row : due) {
                late(row);
            }
        });
        // Half a minute before every tenth minute the watching rules begin, so that everyone has had a turn by then.
        if (++minutes % 10 == 9) {
            Bukkit.getScheduler().runTaskLater(plugin, this::rounds, 30 * 20L);
        }
    }

    private static final int BATCHES = 10, APART = 3 * 20;

    /** The tick on which someone has their turn: ten batches, three seconds apart, and within a batch one person after another. */
    static int turn(int place, int people) {
        int batch = Math.max(1, (people + BATCHES - 1) / BATCHES), within = place % batch;
        return place / batch * APART + (batch <= APART ? within : within * APART / batch);
    }

    /** Gives everyone online their turn to be looked at by the rules that watch by themselves. */
    private void rounds() {
        List<UUID> people = Bukkit.getOnlinePlayers().stream().map(Player::getUniqueId).toList();
        if (rules.values().stream().noneMatch(Rules::watches)) {
            return;
        }
        for (int i = 0; i < people.size(); i++) {
            UUID who = people.get(i);
            Bukkit.getScheduler().runTaskLater(plugin, () -> look(who), 1L + turn(i, people.size()));
        }
    }

    private static boolean watches(Rule r) {
        return r.active() && r.text("start", "").equals("watch");
    }

    private void look(UUID who) {
        Player p = Bukkit.getPlayer(who);
        if (p == null) {
            return;
        }
        Land.Plot at = plugin.land().plotAt(p.getLocation());
        Map<Integer, List<Rule>> watch = new HashMap<>();
        rules.values().stream().filter(Rules::watches).forEach(r -> watch.computeIfAbsent(r.nation, k -> new ArrayList<>()).add(r));
        watch.forEach((id, here) -> {
            Nation n = plugin.nations().get(id);
            if (n != null && n.active() && n.ratified && n.flag("custom_rules") && ((at != null && at.nationId == n.id) || !plugin.immigration().status(n, who).equals("none"))) {
                watch(n, here, who);
            }
        });
    }

    private void late(Map<String, Object> row) {
        int no = Db.i(row, "id");
        Rule r = rules.get(Db.i(row, "rule_id"));
        Nation n = r == null ? null : plugin.nations().get(r.nation);
        if (n == null || !n.active()) {
            return;
        }
        UUID who = Db.u(row, "player");
        boolean appeal = Db.s(row, "state").equals("appealed");
        String missed = appeal ? "wait" : r.text("missed", "wait");
        // The constitution may have changed since the rule started.
        if (missed.equals("approve") && gives(r, "citizen") && !n.flag("rule_auto_citizenship")) {
            missed = "wait";
        }
        if (missed.equals("approve")) {
            about(null, n, who, v -> grant(null, n, r, no, who, null, "Nobody decided in time.", given(row), v, "pending"));
        } else if (missed.equals("refuse")) {
            refuse(null, n, r, no, who, null, "Nobody decided in time.");
        } else {
            // Reminds them once a day, and the head of state too.
            plugin.db().exec(c -> Db.update(c, "UPDATE gov_rule_cases SET due=? WHERE id=?", System.currentTimeMillis() + DAY, no));
            Set<UUID> told = new LinkedHashSet<>(appeal ? judges(n) : officials(n, r));
            Role head = n.role(n.setting("sovereign_role"));
            if (head != null) {
                told.addAll(head.holders);
            }
            told.remove(who);
            told.forEach(u -> plugin.notices().player(u, n, "Overdue: " + (appeal ? "the appeal" : "the request") + " of " + esc(Msg.name(who)) + " under \"" + esc(r.name) + "\" (#" + no + "). Decide at " + plugin.webUrl() + "/rule/" + r.id, true));
        }
    }

    private void watch(Nation n, List<Rule> watch, UUID who) {
        List<JsonObject> bodies = watch.stream().map(Rule::body).toList();
        long now = System.currentTimeMillis();
        plugin.db().query(null, c -> {
            Map<String, Double> s = stored(c, n, who);
            for (Rule r : watch) {
                s.put("_since" + r.id, (double) Db.count(c, "SELECT COUNT(*) FROM gov_rule_cases WHERE rule_id=? AND player=? AND created>?", r.id, who, now - Math.max(1, r.number("again", 7)) * DAY));
            }
            return Map.entry(s, Records.load(c, n.id, who, sources(bodies)));
        }, got -> {
            Map<String, Double> s = got.getKey();
            Facts facts = facts(n, who, values(n, who, s), got.getValue(), bodies);
            for (Rule r : watch) {
                if (s.get("_since" + r.id) > 0 || !unmet(r.body, List.of(), facts, List.of()).isEmpty()) {
                    continue;
                }
                plugin.db().query(null, c -> Db.insert(c, "INSERT INTO gov_rule_cases (rule_id, nation_id, player, answers, state, created, due) VALUES (?, ?, ?, '[]', 'noted', ?, 0)", r.id, n.id, who, now), no -> {
                    for (JsonObject x : r.list("result")) {
                        if (str(x, "do").equals("notify")) {
                            plugin.notices().player(who, n, esc(str(x, "text")), true);
                        } else if (str(x, "do").equals("tell")) {
                            officials(n, r).stream().filter(u -> !u.equals(who)).forEach(u -> plugin.notices().player(u, n, esc(Msg.name(who)) + ": " + esc(str(x, "text")) + " (\"" + esc(r.name) + "\")", true));
                        }
                    }
                });
            }
        });
    }
}
