package net.civmc.government;

import static net.civmc.government.Msg.esc;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.civmc.government.Justice.Court;
import net.civmc.government.Nations.Department;
import net.civmc.government.Nations.GovType;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import net.civmc.government.Nations.Role;
import org.bukkit.command.CommandSender;
import vg.civcraft.mc.namelayer.GroupManager;
import vg.civcraft.mc.namelayer.group.Group;

/**
 * Constitutions written on the website. The site saves them as JSON in gov_constitutions, where they have no effect.
 * The author puts one into force in game with /nation ratify &lt;name&gt;: that founds the nation if it does not exist yet,
 * seats the first officials and ratifies, all from the exact version the author was shown.
 *
 * <p>The founder's special powers end at ratification, so a constitution must name first officials (or let citizens vote).
 */
final class Constitution {

    /** The most offices, departments or courts one constitution may have. */
    private static final int MOST = 120;

    private final GovernmentPlugin plugin;

    Constitution(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    /** A constitution read from JSON: a nation that is not registered anywhere, its courts, and its first officials by office. */
    static final class Doc {
        final Nation nation = new Nation();
        final Map<String, Court> courts = new LinkedHashMap<>();
        final Map<Role, List<String>> officials = new LinkedHashMap<>();
        /** What must be fixed before this can be ratified. */
        final List<String> problems = new ArrayList<>();
    }

    // ------------------------------------------------------------------ JSON

    /** The presets, in the website's format. */
    static String presets() {
        JsonObject out = new JsonObject();
        for (GovType type : GovType.values()) {
            Nation n = new Nation();
            n.type = type;
            Nations.applyPreset(n);
            out.add(type.name(), write(n, List.of()));
        }
        return out.toString();
    }

    static JsonObject write(Nation n, Collection<Court> courts) {
        JsonObject out = new JsonObject();
        out.addProperty("type", n.type.name());
        JsonObject settings = new JsonObject();
        n.settings.forEach((k, v) -> {
            if (!k.equals("discord_webhook") && Nations.SETTINGS.containsKey(k) && !Nations.SETTINGS.get(k)[0].equals(v)) {
                settings.addProperty(k, v);
            }
        });
        out.add("settings", settings);
        JsonArray offices = new JsonArray();
        for (Role r : n.roles.values()) {
            JsonObject o = new JsonObject();
            o.addProperty("name", r.name);
            o.addProperty("appointed_by", r.appointedBy);
            o.addProperty("eligible", r.eligibleRole);
            o.addProperty("seats", r.seats);
            o.addProperty("term_days", r.termDays);
            o.addProperty("max_terms", r.maxTerms);
            o.addProperty("term_limit_mode", r.termMode);
            o.addProperty("remove_on_conviction", r.removeOnConviction);
            o.addProperty("department", r.department);
            o.add("perms", array(r.perms.stream().map(Enum::name).toList()));
            o.add("officials", new JsonArray());
            offices.add(o);
        }
        out.add("offices", offices);
        JsonArray departments = new JsonArray();
        for (Department d : n.departments.values()) {
            JsonObject o = new JsonObject();
            o.addProperty("name", d.name);
            o.add("jurisdictions", array(d.jurisdictions));
            o.addProperty("head", d.headRole);
            o.addProperty("budget", d.budget);
            o.addProperty("policies", d.policies);
            departments.add(o);
        }
        out.add("departments", departments);
        JsonArray list = new JsonArray();
        for (Court ct : courts) {
            JsonObject o = new JsonObject();
            o.addProperty("name", ct.name);
            o.addProperty("kind", ct.kind);
            o.addProperty("judge", ct.judgeRole);
            o.addProperty("jury", ct.jury);
            o.addProperty("max_damages", ct.maxDamages);
            o.addProperty("priority", ct.priority);
            o.addProperty("appeals_to", ct.appealsTo);
            o.add("subjects", array(ct.subjects));
            list.add(o);
        }
        out.add("courts", list);
        return out;
    }

    private static JsonArray array(Collection<String> values) {
        JsonArray out = new JsonArray();
        values.forEach(out::add);
        return out;
    }

    /** Reads and checks a constitution. Anything wrong with it is listed in the result's problems, never thrown. */
    static Doc parse(String json, String group) {
        Doc doc = new Doc();
        doc.nation.group = group;
        try {
            read(doc, JsonParser.parseString(json).getAsJsonObject());
        } catch (RuntimeException e) {
            doc.problems.add("This constitution cannot be read. Open it on the website and save it again.");
        }
        return doc;
    }

    private static void read(Doc doc, JsonObject in) {
        Nation n = doc.nation;
        List<String> bad = doc.problems;
        n.type = GovType.valueOf(text(in, "type"));

        List<JsonObject> offices = objects(in, "offices");
        List<JsonObject> departments = objects(in, "departments");
        List<JsonObject> courts = objects(in, "courts");
        if (offices.size() > MOST || departments.size() > MOST || courts.size() > MOST) {
            bad.add("A constitution can have at most " + MOST + " offices, departments or courts.");
            return;
        }
        for (JsonObject o : departments) {
            String name = plain(o);
            if (!name.matches("[A-Za-z0-9' ]{2,48}") || n.department(name) != null) {
                bad.add(n.department(name) != null ? "Two departments are called " + name + "." : "The department name \"" + name + "\" is not valid: use 2-48 letters, digits and spaces.");
                continue;
            }
            Department d = n.addDepartment(name, "", null);
            for (String j : strings(o, "jurisdictions")) {
                if (Nations.JURISDICTIONS.contains(j)) {
                    d.jurisdictions.add(j);
                } else {
                    bad.add(name + ": there is no jurisdiction " + j + ".");
                }
            }
            String policies = text(o, "policies");
            if (policies != null && !Policies.RULES.contains(policies)) {
                bad.add(name + ": its policies are changed by head, vote or law.");
            } else if (policies != null) {
                d.policies = policies;
            }
            d.budget = whole(o, "budget", 9, name + ": the budget", bad);
        }
        // Every office must exist before anything can refer to one.
        Map<Role, JsonObject> given = new LinkedHashMap<>();
        for (JsonObject o : offices) {
            String name = plain(o).replace(' ', '_');
            if (!name.matches("[A-Za-z][A-Za-z0-9_]{1,31}") || n.role(name) != null) {
                bad.add(n.role(name) != null ? "Two offices are called " + nice(name) + "." : "The office name \"" + nice(name) + "\" is not valid: use 2-32 letters and digits, starting with a letter.");
                continue;
            }
            given.put(n.addRole(name, "SOVEREIGN"), o);
        }
        if (n.role(Nations.CITIZEN) == null) {
            n.addRole(Nations.CITIZEN, "ELECTION");
        }
        given.forEach((r, o) -> office(doc, r, o));
        for (JsonObject o : departments) {
            Department d = n.department(plain(o));
            String head = text(o, "head");
            if (d != null && head != null) {
                d.headRole = n.role(head) == null ? null : n.role(head).name;
                if (d.headRole == null) {
                    bad.add(d.name + ": there is no office " + nice(head) + " to head it.");
                }
            }
        }
        settings(n, in.has("settings") ? in.getAsJsonObject("settings") : new JsonObject(), bad);
        courts(doc, courts);
    }

    private static void office(Doc doc, Role r, JsonObject o) {
        Nation n = doc.nation;
        List<String> bad = doc.problems;
        String name = nice(r.name);
        for (String p : strings(o, "perms")) {
            Perm perm = Nations.perm(p);
            if (perm == null) {
                bad.add(name + ": there is no power " + p + ".");
            } else {
                r.perms.add(perm);
            }
        }
        if (r.isCitizen()) {
            r.appointedBy = "ELECTION";
            return;
        }
        String by = text(o, "appointed_by");
        if (by != null && by.toUpperCase().startsWith("ROLE:") && n.role(by.substring(5)) != null) {
            r.appointedBy = "ROLE:" + n.role(by.substring(5)).name;
        } else if (Set.of("SOVEREIGN", "LEGISLATURE", "ELECTION").contains(String.valueOf(by).toUpperCase())) {
            r.appointedBy = by.toUpperCase();
        } else {
            bad.add(name + ": choose who fills this office.");
        }
        String eligible = text(o, "eligible");
        if (eligible != null) {
            r.eligibleRole = n.role(eligible) == null ? null : n.role(eligible).name;
            if (r.eligibleRole == null || r.eligibleRole.equals(r.name)) {
                bad.add(name + ": the office its holders must come from does not exist.");
            }
        }
        String department = text(o, "department");
        if (department != null) {
            r.department = n.department(department) == null ? null : n.department(department).name;
            if (r.department == null) {
                bad.add(name + ": there is no department " + department + ".");
            }
        }
        r.seats = or0(whole(o, "seats", 4, name + ": the number of seats", bad));
        r.termDays = or0(whole(o, "term_days", 4, name + ": the length of a term", bad));
        r.maxTerms = or0(whole(o, "max_terms", 4, name + ": the term limit", bad));
        r.termMode = "lifetime".equals(text(o, "term_limit_mode")) ? "lifetime" : "consecutive";
        r.removeOnConviction = !o.has("remove_on_conviction") || o.get("remove_on_conviction").getAsBoolean();
        List<String> officials = new ArrayList<>(new LinkedHashSet<>(strings(o, "officials")));
        for (String player : officials) {
            if (!player.matches("\\w{1,16}")) {
                bad.add(name + ": \"" + player + "\" is not a player name.");
            }
        }
        if (r.seats > 0 && officials.size() > r.seats) {
            bad.add(name + " has " + r.seats + (r.seats == 1 ? " seat" : " seats") + " but " + officials.size() + " first officials.");
        }
        if (!officials.isEmpty()) {
            doc.officials.put(r, officials);
        }
    }

    private static void settings(Nation n, JsonObject in, List<String> bad) {
        for (Map.Entry<String, JsonElement> e : in.entrySet()) {
            String key = e.getKey().toLowerCase();
            String value = e.getValue().getAsString().trim();
            if (key.equals("discord_webhook") || !Nations.SETTINGS.containsKey(key)) {
                bad.add("There is no rule " + nice(key) + (key.equals("discord_webhook") ? " here: set it in game, it is private." : "."));
                continue;
            }
            String error = value.isEmpty() ? key + " needs a value." : Nations.settingError(key, value);
            if (error == null) {
                error = Nations.settingRoleError(n, key, value);
            }
            if (error != null) {
                bad.add("Rule: " + nice(error));
            } else {
                n.settings.put(key, Nations.normalSetting(n, key, value));
            }
        }
    }

    private static void courts(Doc doc, List<JsonObject> in) {
        List<String> bad = doc.problems;
        Map<Court, String> appeals = new LinkedHashMap<>();
        for (JsonObject o : in) {
            Court ct = new Court();
            ct.name = plain(o);
            if (!ct.name.matches("[A-Za-z0-9' ]{2,48}") || doc.courts.containsKey(ct.name.toLowerCase())) {
                bad.add(doc.courts.containsKey(ct.name.toLowerCase()) ? "Two courts are called " + ct.name + "." : "The court name \"" + ct.name + "\" is not valid: use 2-48 letters, digits and spaces.");
                continue;
            }
            doc.courts.put(ct.name.toLowerCase(), ct);
            ct.kind = String.valueOf(text(o, "kind"));
            ct.jury = text(o, "jury") == null ? "default" : text(o, "jury");
            ct.subjects.addAll(strings(o, "subjects"));
            for (String error : new String[] {Justice.courtFieldError("kind", ct.kind), Justice.courtFieldError("jury", ct.jury),
                ct.subjects.isEmpty() ? null : Justice.courtFieldError("subjects", String.join(",", ct.subjects))}) {
                if (error != null) {
                    bad.add(ct.name + ": " + error);
                }
            }
            ct.priority = or0(whole(o, "priority", 3, ct.name + ": the order", bad));
            ct.maxDamages = whole(o, "max_damages", 9, ct.name + ": the most damages", bad);
            Role judge = doc.nation.role(text(o, "judge"));
            if (judge == null) {
                bad.add(ct.name + ": choose which office its judges come from.");
            } else {
                ct.judgeRole = judge.name;
            }
            if (text(o, "appeals_to") != null) {
                appeals.put(ct, text(o, "appeals_to"));
            }
        }
        appeals.forEach((ct, to) -> {
            Court up = doc.courts.get(to.toLowerCase());
            if (up == null || up == ct) {
                bad.add(ct.name + ": appeals must go to another court.");
                return;
            }
            ct.appealsTo = up.name;
        });
        for (Court ct : doc.courts.values()) {
            Set<Court> seen = new HashSet<>();
            for (Court c = ct; c != null; c = c.appealsTo == null ? null : doc.courts.get(c.appealsTo.toLowerCase())) {
                if (!seen.add(c)) {
                    bad.add(ct.name + ": its appeals go round in a circle.");
                    break;
                }
            }
        }
    }

    static String text(JsonObject o, String key) {
        String v = o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString().trim() : "";
        return v.isEmpty() || v.equalsIgnoreCase("none") ? null : v;
    }

    private static String plain(JsonObject o) {
        String v = text(o, "name");
        return v == null ? "" : v.length() > 64 ? v.substring(0, 64) : v;
    }

    static List<String> strings(JsonObject o, String key) {
        List<String> out = new ArrayList<>();
        if (o.has(key) && o.get(key).isJsonArray()) {
            o.getAsJsonArray(key).forEach(x -> out.add(x.getAsString().trim()));
        }
        return out;
    }

    static List<JsonObject> objects(JsonObject o, String key) {
        List<JsonObject> out = new ArrayList<>();
        if (o.has(key) && o.get(key).isJsonArray()) {
            o.getAsJsonArray(key).forEach(x -> out.add(x.getAsJsonObject()));
        }
        return out;
    }

    static Integer whole(JsonObject o, String key, int digits, String what, List<String> bad) {
        String v = text(o, key);
        if (v != null && !v.matches("\\d{1," + digits + "}")) {
            bad.add(what + " must be a whole number.");
            return null;
        }
        return v == null ? null : Integer.valueOf(v);
    }

    static int or0(Integer value) {
        return value == null ? 0 : value;
    }

    static String nice(String s) {
        return s.replace('_', ' ');
    }

    // ------------------------------------------------------------------ can this government start?

    /**
     * The offices nobody could ever come to hold, given who holds one at the start: an elected senate needs someone who
     * may run elections, an office the senate fills needs a senate, and so on.
     */
    static List<Role> stuck(Nation n, Set<Role> filled) {
        Set<Role> on = new HashSet<>(filled);
        n.roles.values().stream().filter(Role::isCitizen).forEach(on::add);
        boolean grew = true;
        while (grew) {
            grew = false;
            for (Role r : n.roles.values()) {
                if (!on.contains(r) && fillable(n, r, on)) {
                    grew = on.add(r);
                }
            }
        }
        return n.roles.values().stream().filter(r -> !on.contains(r)).toList();
    }

    private static boolean fillable(Nation n, Role r, Set<Role> on) {
        if (r.eligibleRole != null && !on.contains(n.role(r.eligibleRole))) {
            return false;
        }
        if (able(on, Perm.MANAGE_ROLES)) {
            return true;
        }
        if (r.appointedBy.startsWith("ROLE:")) {
            return on.contains(n.role(r.appointedBy.substring(5)));
        }
        return switch (r.appointedBy) {
            case "SOVEREIGN" -> on.contains(n.role(n.setting("sovereign_role")));
            case "LEGISLATURE" -> able(on, Perm.PROPOSE) && (able(on, Perm.VOTE) || able(on, Perm.DECREE));
            default -> able(on, Perm.SUPERVISE_ELECTION) && (!n.flag("poll_checker_required") || able(on, Perm.CHECK_POLLS));
        };
    }

    private static boolean able(Set<Role> on, Perm perm) {
        return on.stream().anyMatch(r -> r.perms.contains(perm));
    }

    /** Things worth knowing that do not stop ratification. */
    static List<String> advice(Doc doc) {
        List<String> out = new ArrayList<>();
        Nation n = doc.nation;
        List<Role> stuck = stuck(n, doc.officials.keySet());
        if (!stuck.isEmpty()) {
            out.add("Nobody could ever fill: " + stuck.stream().map(r -> nice(r.name)).limit(8).collect(Collectors.joining(", "))
                + (stuck.size() > 8 ? " and " + (stuck.size() - 8) + " more" : "") + ". Name a first official for these, or for whoever fills them.");
            Set<Role> on = new HashSet<>(n.roles.values());
            stuck.forEach(on::remove);
            if (stuck.stream().anyMatch(r -> r.appointedBy.equals("ELECTION"))) {
                hint(out, n, on, Perm.SUPERVISE_ELECTION, "Elections need someone to run them");
                if (n.flag("poll_checker_required")) {
                    hint(out, n, on, Perm.CHECK_POLLS, "Elections need someone to certify them");
                }
            }
        }
        if (n.role(n.setting("sovereign_role")) == null && n.roles.values().stream().anyMatch(r -> r.appointedBy.equals("SOVEREIGN"))) {
            out.add("Some offices are filled by the head of state, but no office is head of state.");
        }
        return out;
    }

    private static void hint(List<String> out, Nation n, Set<Role> on, Perm perm, String why) {
        if (!able(on, perm)) {
            List<String> who = n.roles.values().stream().filter(r -> r.perms.contains(perm)).map(r -> nice(r.name)).toList();
            out.add(why + ": " + (who.isEmpty() ? "no office has that power." : "name a first " + String.join(" or ", who) + "."));
        }
    }

    /**
     * Matches first officials to players. Problems here depend on the server (who has joined, who is in the group), so
     * they are kept apart from the document's own.
     */
    private Map<Role, List<UUID>> seat(Doc doc, List<String> bad) {
        Map<Role, List<UUID>> out = new LinkedHashMap<>();
        Group group = GroupManager.getGroup(doc.nation.group);
        doc.officials.forEach((r, names) -> {
            List<UUID> players = new ArrayList<>();
            for (String name : names) {
                UUID player = Msg.uuid(name);
                if (player == null) {
                    bad.add(nice(r.name) + ": no player called " + name + " has joined this server.");
                } else if (group != null && !group.isMember(player)) {
                    bad.add(nice(r.name) + ": " + name + " is not a member of the group " + group.getName() + ".");
                } else if (!players.contains(player)) {
                    players.add(player);
                }
            }
            out.put(r, players);
        });
        out.forEach((r, players) -> {
            Role from = doc.nation.role(r.eligibleRole);
            if (from == null || from.isCitizen()) {
                return;
            }
            for (UUID player : players) {
                if (!out.getOrDefault(from, List.of()).contains(player)) {
                    bad.add(nice(r.name) + ": " + Msg.name(player) + " must also be a first " + nice(from.name) + ".");
                }
            }
        });
        if (doc.officials.isEmpty() && !doc.nation.role(Nations.CITIZEN).perms.contains(Perm.VOTE)) {
            bad.add("Name at least one first official. Your founder powers end when you ratify, so nobody could govern.");
        }
        return out;
    }

    // ------------------------------------------------------------------ commands

    /** /nation check &lt;number&gt;: the website asks this after every save. The first line is the result; the rest is a list. */
    void check(CommandSender sender, Integer id) {
        Actor me = Actor.of(sender);
        if (me == null || id == null) {
            return;
        }
        plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_constitutions WHERE id=? AND author=?", id, me.getUniqueId()), row -> {
            if (row == null) {
                Msg.err(sender, "You have no such constitution.");
                return;
            }
            Doc doc = parse(Db.s(row, "doc"), Db.s(row, "name"));
            List<String> bad = new ArrayList<>(doc.problems);
            if (bad.isEmpty()) {
                seat(doc, bad);
            }
            List<String> notes = bad.isEmpty() || doc.problems.isEmpty() ? advice(doc) : new ArrayList<>();
            Nation now = plugin.nations().get(doc.nation.group);
            Group group = GroupManager.getGroup(doc.nation.group);
            if (now != null && (now.ratified || !now.founder.equals(me.getUniqueId()))) {
                bad.add(now.group + " is already a nation. Choose another name.");
            } else if (now == null && group != null && !group.isOwner(me.getUniqueId())) {
                bad.add("Someone else owns the group " + group.getName() + ". Choose another name.");
            } else if (group == null) {
                notes.add("There is no group called " + doc.nation.group + " yet. Create it in game and invite your first officials before you ratify.");
            }
            StringBuilder out = new StringBuilder(bad.isEmpty() ? "<green>Ready to ratify.</green>" : "<red>Not ready to ratify yet.</red>");
            bad.forEach(x -> out.append("\n<gray>Fix: ").append(esc(x)));
            notes.forEach(x -> out.append("\n<gray>Note: ").append(esc(x)));
            Msg.send(sender, out.toString());
        });
    }

    /**
     * /nation ratify [name]. With a constitution saved on the website this first shows what it says; the confirming click
     * carries the version shown, so a later save cannot slip in. Without one, the draft nation is ratified as it stands.
     */
    void ratify(CommandSender sender, String name, String choice) {
        Actor me = Actor.of(sender);
        if (me == null) {
            Msg.err(sender, "Only a player can ratify a constitution.");
            return;
        }
        plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_constitutions WHERE author=? AND status='draft'" + (name == null ? "" : " AND name=?") + " ORDER BY updated DESC",
            name == null ? new Object[] {me.getUniqueId()} : new Object[] {me.getUniqueId(), name}), rows -> {
            if (name == null && rows.size() != 1) {
                StringBuilder out = new StringBuilder(rows.isEmpty() ? "<gray>Which nation? /nation ratify <white>\\<name></white>\nWrite a constitution at " + esc(plugin.webUrl()) + "/constitution"
                    : "<gold>Your saved constitutions</gold>");
                rows.forEach(r -> out.append("\n<click:run_command:'/nation ratify ").append(Db.s(r, "name")).append("'><aqua>").append(esc(Db.s(r, "name"))).append("</aqua></click> <gray>saved ").append(Msg.date(Db.t(r, "updated"))));
                Msg.send(sender, out.toString());
                return;
            }
            String group = name == null ? Db.s(rows.get(0), "name") : name;
            Nation now = plugin.nations().get(group);
            if (rows.isEmpty() || "ingame".equals(choice)) {
                if (now == null) {
                    Msg.err(sender, "There is no nation or saved constitution of yours called " + group + ". Write one at " + plugin.webUrl() + "/constitution");
                } else {
                    plugin.nations().ratifyDraft(sender, me, now);
                }
                return;
            }
            if (!(sender instanceof org.bukkit.entity.Player)) {
                Msg.err(sender, "A constitution written on the website is ratified in game.");
                return;
            }
            Map<String, Object> row = rows.get(0);
            int rev = Db.i(row, "rev");
            Doc doc = parse(Db.s(row, "doc"), group);
            Group held = GroupManager.getGroup(group);
            List<String> bad = new ArrayList<>(doc.problems);
            if (now != null && (now.ratified || !now.founder.equals(me.getUniqueId()))) {
                bad.add(now.group + " is already a nation.");
            } else if (held == null) {
                bad.add("There is no NameLayer group called " + group + " yet. Create it with /nlcg " + group + " and invite your first officials.");
            } else if (now == null && !held.isOwner(me.getUniqueId())) {
                bad.add("Only the owner of " + held.getName() + " can found a nation on it.");
            }
            Map<Role, List<UUID>> seats = doc.problems.isEmpty() ? seat(doc, bad) : Map.of();
            if (!bad.isEmpty()) {
                Msg.err(sender, "This constitution cannot be ratified yet:\n- " + String.join("\n- ", bad) + "\nChange it at " + plugin.webUrl() + "/constitution/" + Db.i(row, "id"));
                return;
            }
            doc.nation.group = held.getName();
            if (!("web-" + rev).equals(choice)) {
                preview(sender, doc, seats, now, rev, choice != null);
                return;
            }
            adopt(sender, me, doc, seats, now, Db.i(row, "id"), rev);
        });
    }

    private void preview(CommandSender sender, Doc doc, Map<Role, List<UUID>> seats, Nation now, int rev, boolean changed) {
        Nation n = doc.nation;
        StringBuilder out = new StringBuilder(changed ? "<yellow>The constitution was saved again since you looked. Here is the newest version.</yellow>\n" : "");
        out.append("<gold>Constitution of ").append(esc(n.group)).append("</gold> <gray>(").append(nice(n.type.name().toLowerCase())).append(")")
            .append("\n<white>").append(n.roles.size() - 1).append("</white> offices, <white>").append(n.departments.size()).append("</white> departments, <white>")
            .append(doc.courts.size()).append("</white> courts, <white>").append(n.settings.size()).append("</white> rules of its own");
        seats.forEach((r, players) -> out.append("\n<yellow>First ").append(esc(nice(r.name))).append("</yellow> <white>").append(esc(players.stream().map(Msg::name).collect(Collectors.joining(", ")))).append("</white>"));
        advice(doc).forEach(x -> out.append("\n<red>Warning:</red> <gray>").append(esc(x)));
        boolean vote = n.setting("ratification").equals("referendum");
        out.append("\n<gray>").append(vote ? "Citizens will vote on it. Your founder powers end if they approve." : "Your founder powers end when you ratify. After that it changes only by its own rules.");
        out.append("\n<click:run_command:'/nation ratify ").append(n.group).append(" web-").append(rev).append("'><green><bold>[").append(vote ? "Put it to the vote" : "Ratify it").append("]</bold></green></click>");
        if (now != null) {
            out.append(" <click:run_command:'/nation ratify ").append(n.group).append(" ingame'><gray>[Ignore it and ratify the draft made in game]</gray></click>");
        }
        Msg.send(sender, out.toString());
    }

    /** Puts the document into force in one transaction, then in memory, then ratifies. */
    private void adopt(CommandSender sender, Actor me, Doc doc, Map<Role, List<UUID>> seats, Nation now, int id, int rev) {
        Nation n = doc.nation;
        n.founder = me.getUniqueId();
        long time = System.currentTimeMillis();
        if (now != null && now.settings.containsKey("discord_webhook")) {
            n.settings.put("discord_webhook", now.settings.get("discord_webhook"));
        }
        seats.forEach((r, players) -> {
            Role old = now == null ? null : now.role(r.name);
            for (UUID player : players) {
                r.holders.add(player);
                r.since.put(player, old != null && old.holders.contains(player) ? old.since.getOrDefault(player, time) : time);
            }
        });
        plugin.db().query(sender, c -> Db.transaction(c, db -> {
            // Claims the version shown, so a double click cannot found the nation twice.
            if (Db.update(db, "UPDATE gov_constitutions SET status='adopted' WHERE id=? AND rev=? AND status='draft'", id, rev) == 0) {
                return 0;
            }
            if (now != null && Db.count(db, "SELECT COUNT(*) FROM gov_proposals WHERE nation_id=? AND type='ratify' AND status='open'", now.id) > 0) {
                Db.update(db, "UPDATE gov_constitutions SET status='draft' WHERE id=?", id);
                return -1;
            }
            int nation = store(db, n, doc.courts.values(), now, me.getUniqueId());
            Db.update(db, "UPDATE gov_constitutions SET nation_id=? WHERE id=?", nation, id);
            return nation;
        }), nation -> {
            if (nation <= 0) {
                Msg.err(sender, nation == 0 ? "The constitution was changed or already used. Type /nation ratify " + n.group + " to look again."
                    : "Citizens are already voting on this constitution. Wait for the result.");
                return;
            }
            Nation live = plugin.nations().adopt(n, now, nation);
            plugin.justice().setCourts(live, doc.courts);
            if (now == null) {
                plugin.announce(live, "<gold>" + esc(live.group) + " is founded</gold> by " + esc(me.getName()) + ".");
            }
            seats.forEach((r, players) -> plugin.announce(live, "First " + esc(nice(r.name)) + ": <white>" + esc(players.stream().map(Msg::name).collect(Collectors.joining(", "))) + "</white>"));
            plugin.nations().ratifyDraft(sender, me, live);
        });
    }

    /** Writes a constitution to the database, replacing the draft nation `now` if there is one. Returns the nation's number. */
    private static int store(Connection c, Nation n, Collection<Court> courts, Nation now, UUID actor) throws SQLException {
        int id;
        if (now == null) {
            id = Db.insert(c, "INSERT INTO gov_nations (grp, gov_type, founder) VALUES (?, ?, ?)", n.group, n.type, n.founder);
            Db.log(c, id, "FOUNDED", n.founder, null, n.group + " founded as " + n.type);
        } else {
            id = now.id;
            Db.update(c, "UPDATE gov_nations SET gov_type=? WHERE id=?", n.type, id);
            for (String table : List.of("gov_settings", "gov_roles", "gov_role_perms", "gov_role_holders", "gov_departments", "gov_courts")) {
                Db.update(c, "DELETE FROM " + table + " WHERE nation_id=?", id);
            }
            Db.update(c, "UPDATE gov_role_terms SET ended=CURRENT_TIMESTAMP WHERE nation_id=? AND ended IS NULL", id);
            Db.log(c, id, "AMENDED", actor, null, "The constitution was replaced by the version written on the website");
        }
        Nations.insertConstitution(c, id, n);
        for (Role r : n.roles.values()) {
            for (UUID player : r.holders) {
                Db.update(c, "INSERT INTO gov_role_holders (nation_id, role, player, since) VALUES (?, ?, ?, ?)", id, r.name, player, new java.sql.Timestamp(r.since.get(player)));
                Db.update(c, "INSERT INTO gov_role_terms (nation_id, role, player, started) VALUES (?, ?, ?, ?)", id, r.name, player, new java.sql.Timestamp(r.since.get(player)));
                Db.log(c, id, "APPOINTED", actor, player, Msg.name(player) + " became " + r.name + " (named in the constitution)");
            }
        }
        for (Court ct : courts) {
            Db.update(c, "INSERT INTO gov_courts (nation_id, name, kind, judge_role, jury, max_damages, priority, appeals_to, subjects) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, ct.name, ct.kind, ct.judgeRole, ct.jury, ct.maxDamages, ct.priority, ct.appealsTo, String.join(",", ct.subjects));
        }
        return id;
    }
}
