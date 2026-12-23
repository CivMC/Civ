package net.civmc.government;

import com.destroystokyo.paper.event.server.AsyncTabCompleteEvent;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

/**
 * Tab completion that knows what a player is doing: the cases they can act on, the sections a case can be charged
 * under, bills, proposals and warrants. The lookups need the database, so they run in Paper's asynchronous completion
 * event and touch nothing but the database. Anything not handled here falls through to the plugin's plain completer.
 */
final class Suggest implements Listener {

    /** A completion and the note shown beside it. */
    record Option(String text, String hint) {
        static Option of(String text) {
            return new Option(text, null);
        }
    }

    /** Subcommands whose first argument is a nation. Everywhere else it is a number, a player or a word. */
    static final Map<String, Set<String>> NATION_FIRST = Map.ofEntries(
        Map.entry("nation", Set.of("info", "settings", "set", "ratify", "seize", "emergency", "log")),
        Map.entry("role", Set.of("list", "info", "create", "delete", "perm", "set", "appoint", "remove", "resign")),
        Map.entry("bill", Set.of("create", "list")),
        Map.entry("law", Set.of("code", "view")),
        Map.entry("leg", Set.of("propose", "list")),
        Map.entry("warrant", Set.of("issue", "search", "list")),
        Map.entry("case", Set.of("file", "list")),
        Map.entry("suit", Set.of("file")),
        Map.entry("election", Set.of("create", "list")),
        Map.entry("prison", Set.of("create", "delete", "releasepoint", "cells", "list", "release")),
        Map.entry("treaty", Set.of("create", "list")),
        Map.entry("extradite", Set.of("request", "list")),
        Map.entry("treasury", Set.of("view", "deposit", "ledger", "addvault", "removevault", "audit", "spend", "settle")),
        Map.entry("payroll", Set.of("view", "run", "bonus")),
        Map.entry("tax", Set.of("rules", "set", "owed", "run")),
        Map.entry("plot", Set.of("request", "create", "list", "limit")),
        Map.entry("business", Set.of("register", "list")),
        Map.entry("license", Set.of("list", "apply", "fine", "set")),
        Map.entry("immigration", Set.of("status", "apply", "renounce", "remove", "fine", "rules", "set")),
        Map.entry("rule", Set.of("list", "stats", "note")),
        Map.entry("dept", Set.of("list", "info", "policy", "vote", "create", "set", "assign")),
        Map.entry("war", Set.of("declare")),
        Map.entry("ticket", Set.of("issue", "list")),
        Map.entry("petition", Set.of("create", "list")),
        Map.entry("incident", Set.of("report", "list")),
        Map.entry("review", Set.of("file", "list")));

    static final String OPEN = "status NOT IN ('closed','dismissed','pardoned','reversed','remanded','decided')";
    private static final String MY_NATIONS = "nation_id IN (SELECT nation_id FROM gov_membership WHERE player=? UNION SELECT nation_id FROM gov_role_holders WHERE player=?)";
    private static final String PARTY = "(prosecutor=? OR defendant=? OR judge=? OR counsel=?)";
    private static final int LIMIT = 40;

    private final GovernmentPlugin plugin;

    Suggest(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    static boolean takesNation(String command, String sub) {
        return NATION_FIRST.getOrDefault(command, Set.of()).contains(sub.toLowerCase(Locale.ROOT));
    }

    /**
     * The cases a player could use a /case subcommand on, as a WHERE clause over gov_cases. Every placeholder is the
     * player. Sealed cases only ever match their own parties.
     */
    static String caseFilter(String sub) {
        String where = switch (sub) {
            case "charge", "uncharge", "offense" -> "prosecutor=? AND status='draft' AND kind='trial'";
            case "relief", "submit" -> "prosecutor=? AND status='draft'";
            case "withdraw" -> "prosecutor=? AND (status='draft' OR (kind='civil' AND status IN ('filed','assigned')))";
            case "take" -> "judge IS NULL AND status='filed' AND sealed=FALSE AND " + MY_NATIONS;
            case "jury", "convene", "start", "schedule" -> "judge=? AND status='assigned'";
            case "adjourn", "end", "floor" -> "judge=? AND status IN ('in_session','verdict')";
            case "venue", "bail", "dismiss", "recuse" -> "judge=? AND status IN ('filed','assigned','in_session')";
            case "verdict" -> "judge=? AND status='in_session' AND kind<>'appeal'";
            case "sentence" -> "judge=? AND status='verdict' AND kind<>'civil'";
            case "judgment" -> "judge=? AND status='verdict' AND kind='civil'";
            case "ruling" -> "judge=? AND kind='appeal' AND status IN ('assigned','in_session')";
            case "rule", "forfeit" -> "judge=? AND " + OPEN;
            case "counsel", "defender" -> "defendant=? AND " + OPEN;
            case "serve" -> "id IN (SELECT case_id FROM gov_case_jurors WHERE player=? AND status='invited')";
            case "vote" -> "status='in_session' AND id IN (SELECT case_id FROM gov_case_jurors WHERE player=? AND status='sworn')";
            case "evidence", "motion", "strike" -> PARTY + " AND " + OPEN;
            case "appeal" -> "(prosecutor=? OR defendant=? OR counsel=?) AND status IN ('verdict','sentenced','judgment','closed','decided')";
            case "pardon", "override" -> "sealed=FALSE AND " + MY_NATIONS + (sub.equals("pardon") ? " AND status IN ('verdict','sentenced')" : " AND " + OPEN);
            default -> "(" + PARTY + " OR (sealed=FALSE AND " + MY_NATIONS + "))";
        };
        return "expunged=FALSE AND (" + where + ")";
    }

    static List<Map<String, Object>> cases(Connection c, String sub, UUID me, int limit) throws SQLException {
        String where = caseFilter(sub);
        Object[] params = new Object[(int) where.chars().filter(ch -> ch == '?').count()];
        Arrays.fill(params, me);
        return Db.rows(c, "SELECT * FROM gov_cases WHERE " + where + " ORDER BY id DESC LIMIT " + limit, params);
    }

    /** A section as it appears in completions: "41.41.5_GRAND_THEFT". Legislature.code() reads it back. */
    static String sectionToken(String code, String heading) {
        String name = heading == null ? "" : heading.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_").replaceAll("^_|_$", "");
        if (name.length() > 32) {
            name = name.substring(0, 32).replaceAll("_$", "");
        }
        return name.isEmpty() ? code : code + "_" + name;
    }

    /** Whether an option fits what has been typed: by its start, or by any part of its text or note. */
    static boolean fits(Option o, String typed) {
        String t = typed.toLowerCase(Locale.ROOT).replace("§", "").replace("#", "").replace('_', ' ');
        if (t.isEmpty() || o.text.toLowerCase(Locale.ROOT).replace('_', ' ').startsWith(t)) {
            return true;
        }
        // Numbers only match from the start, so typing "1" does not offer case 21.
        return !t.matches("[\\d.]+") && (o.text + " " + (o.hint == null ? "" : o.hint)).toLowerCase(Locale.ROOT).replace('_', ' ').contains(t);
    }

    @EventHandler
    public void onTab(AsyncTabCompleteEvent e) {
        if (!e.isCommand() || !e.isAsynchronous() || !(e.getSender() instanceof Player p)) {
            return;
        }
        String[] words = e.getBuffer().replaceFirst("^/", "").split(" ", -1);
        String command = words[0].toLowerCase(Locale.ROOT);
        command = command.substring(command.indexOf(':') + 1);
        if (words.length < 3 || !Set.of("nation", "case", "bill", "law", "leg", "warrant", "ticket", "suit").contains(command)) {
            return;
        }
        String[] args = Arrays.copyOfRange(words, 1, words.length);
        String who = command;
        List<Option> found;
        try {
            found = plugin.db().now(c -> options(c, p.getUniqueId(), who, args));
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Could not complete /" + command, ex);
            return;
        }
        if (found == null) {
            return;
        }
        String typed = args[args.length - 1];
        e.completions(found.stream().filter(o -> fits(o, typed)).limit(LIMIT)
            .map(o -> AsyncTabCompleteEvent.Completion.completion(o.text, o.hint == null ? null : Component.text(o.hint))).toList());
        e.setHandled(true);
    }

    /** The options for the last argument, or null to leave it to the plain completer (nations and subcommands). */
    static List<Option> options(Connection c, UUID me, String command, String[] args) throws SQLException {
        String sub = args[0].toLowerCase(Locale.ROOT);
        int at = args.length - 1;
        if (command.equals("nation") && sub.equals("ratify")) {
            return at != 1 ? List.of() : Db.rows(c, "SELECT name, MAX(hint) hint FROM (SELECT name, 'written on the website' hint FROM gov_constitutions WHERE author=? AND status='draft'"
                + " UNION ALL SELECT grp, 'draft nation' FROM gov_nations WHERE founder=? AND ratified=0 AND status='active') x GROUP BY name ORDER BY name", me, me)
                .stream().map(r -> new Option(Db.s(r, "name"), Db.s(r, "hint"))).toList();
        }
        if (at == 1 && takesNation(command, sub)) {
            return null;
        }
        return switch (command) {
            case "case" -> caseOptions(c, me, sub, at, args);
            case "suit" -> at == 2 ? players() : List.of();
            case "ticket" -> !sub.equals("issue") ? List.of() : at == 2 ? players() : at == 3
                ? sections(c, "SELECT s.* FROM gov_sections s JOIN gov_nations n ON n.id=s.nation_id WHERE n.grp=? AND s.status='active' AND s.ticket_fine IS NOT NULL ORDER BY s.code", args[1]) : List.of();
            case "law" -> sub.equals("view") && at == 2
                ? sections(c, "SELECT s.* FROM gov_sections s JOIN gov_nations n ON n.id=s.nation_id WHERE n.grp=? AND s.status='active' ORDER BY s.code", args[1]) : List.of();
            case "bill" -> billOptions(c, me, sub, at, args);
            case "leg" -> legOptions(c, me, sub, at);
            case "warrant" -> warrantOptions(c, me, sub, at);
            default -> null;
        };
    }

    private static List<Option> caseOptions(Connection c, UUID me, String sub, int at, String[] args) throws SQLException {
        if (sub.equals("templates")) {
            return List.of();
        }
        if (sub.equals("file")) {
            if (at == 2) {
                return players();
            }
            List<Option> out = new ArrayList<>();
            UUID defendant = Msg.uuid(args[2]);
            if (at == 3 && defendant != null && Db.count(c, """
                SELECT COUNT(*) FROM gov_role_holders h JOIN gov_role_perms rp ON rp.nation_id=h.nation_id AND rp.role=h.role JOIN gov_nations n ON n.id=h.nation_id
                WHERE n.grp=? AND h.player=? AND rp.perm IN ('PROSECUTE','INCIDENT_REPORT','JUDGE')""", args[1], me) > 0) {
                for (Map<String, Object> r : Db.rows(c, "SELECT i.* FROM gov_incidents i JOIN gov_nations n ON n.id=i.nation_id WHERE n.grp=? AND ? IN (i.subject,i.other_player) AND i.kind<>'legacy' ORDER BY i.id DESC LIMIT 20", args[1], defendant)) {
                    out.add(new Option(String.valueOf(Db.i(r, "id")), "Incident: " + shorten(Db.s(r, "details"))));
                }
            }
            return out;
        }
        if (at == 1) {
            List<Option> out = new ArrayList<>();
            for (Map<String, Object> cs : cases(c, sub, me, LIMIT)) {
                out.add(new Option(String.valueOf(Db.i(cs, "id")), title(c, cs) + " (" + Db.s(cs, "status").replace('_', ' ') + ")"));
            }
            return out;
        }
        Integer id = Msg.num(args, 1);
        if (id == null) {
            return List.of();
        }
        if (at == 2) {
            switch (sub) {
                case "charge" -> {
                    // Offences in force in the case's nation, less the ones already charged. Only for the case's own prosecutor.
                    return sections(c, "SELECT s.* FROM gov_sections s JOIN gov_cases cs ON cs.nation_id=s.nation_id WHERE cs.id=? AND cs.prosecutor=? AND s.status='active' AND s.offence=TRUE"
                        + " AND s.code NOT IN (SELECT code FROM gov_case_charges WHERE case_id=cs.id) ORDER BY s.code", id, me);
                }
                case "uncharge" -> {
                    return sections(c, "SELECT s.* FROM gov_sections s JOIN gov_case_charges ch ON ch.section_id=s.id JOIN gov_cases cs ON cs.id=ch.case_id WHERE cs.id=? AND cs.prosecutor=? ORDER BY s.code", id, me);
                }
                case "counsel" -> {
                    List<Option> out = new ArrayList<>(players());
                    out.add(0, new Option("self", "Represent yourself"));
                    return out;
                }
                case "verdict", "vote" -> {
                    String yes = Db.count(c, "SELECT COUNT(*) FROM gov_cases WHERE id=? AND kind='civil'", id) > 0 ? "liable" : "guilty";
                    List<Option> out = new ArrayList<>(List.of(Option.of(yes), Option.of("not_" + yes)));
                    if (yes.equals("guilty")) {
                        // One charge at a time, for whoever decides it.
                        out.addAll(sections(c, "SELECT s.* FROM gov_sections s JOIN gov_case_charges ch ON ch.section_id=s.id WHERE ch.case_id=? AND ch.verdict IS NULL AND ch.decider=? ORDER BY s.code", id,
                            sub.equals("vote") ? "jury" : "judge"));
                    }
                    return out;
                }
                case "strike" -> {
                    List<Option> out = new ArrayList<>();
                    for (Map<String, Object> j : Db.rows(c, "SELECT j.player, j.status FROM gov_case_jurors j JOIN gov_cases cs ON cs.id=j.case_id WHERE cs.id=? AND j.status IN ('invited','sworn') AND ? IN (cs.prosecutor,cs.defendant,cs.counsel)", id, me)) {
                        out.add(new Option(Msg.name(Db.s(j, "player")), Db.s(j, "status")));
                    }
                    return out;
                }
                case "rule" -> {
                    List<Option> out = new ArrayList<>();
                    for (Map<String, Object> f : Db.rows(c, "SELECT f.* FROM gov_case_filings f JOIN gov_cases cs ON cs.id=f.case_id WHERE cs.id=? AND cs.judge=? AND f.ruling IS NULL AND f.party<>'judge' ORDER BY f.id DESC LIMIT 20", id, me)) {
                        out.add(new Option(String.valueOf(Db.i(f, "id")), Db.s(f, "template").replace('_', ' ') + ": " + shorten(Db.s(f, "body"))));
                    }
                    return out;
                }
                case "motion" -> {
                    return Justice.TEMPLATES.keySet().stream().map(Option::of).toList();
                }
                default -> {
                    return switch (sub) {
                        case "venue" -> words("ingame", "web");
                        case "serve" -> words("accept", "decline");
                        case "override" -> words("guilty", "acquit", "dismiss");
                        case "ruling" -> words("affirm", "reverse", "remand");
                        case "dismiss" -> words("prejudice", "frivolous");
                        case "schedule", "adjourn", "end" -> words("+30m", "+2h", "+1d");
                        case "floor" -> players();
                        case "offense" -> words("-1h", "-1d", "-3d");
                        default -> List.of();
                    };
                }
            }
        }
        if (sub.equals("rule") && at == 3) {
            boolean objection = Db.count(c, "SELECT COUNT(*) FROM gov_case_filings WHERE id=? AND case_id=? AND template='OBJECTION'", Msg.num(args, 2), id) > 0;
            return objection ? words("sustained", "overruled") : words("granted", "denied");
        }
        if (Set.of("vote", "verdict").contains(sub) && at % 2 == 1 && Legislature.code(args[at - 1]) != null) {
            return words("guilty", "not_guilty");
        }
        if (sub.equals("charge") && at <= 4) {
            // The penalty to ask for, within what the law allows.
            Map<String, Object> s = Db.row(c, "SELECT s.* FROM gov_sections s JOIN gov_cases cs ON cs.nation_id=s.nation_id WHERE cs.id=? AND cs.prosecutor=? AND s.status='active' AND s.code=?", id, me, String.valueOf(Legislature.code(args[2])));
            return s == null ? List.of() : at == 3 ? steps(Db.i(s, "min_days"), Db.i(s, "max_days"), "prison to ask for") : steps(Db.i(s, "min_fine"), Db.i(s, "max_fine"), "fine to ask for");
        }
        if (sub.equals("sentence") && (at == 2 || at == 5)) {
            String what = at == 2 ? "days" : "fine";
            Map<String, Object> sum = Db.row(c, "SELECT SUM(ch.sought_" + what + ") asked, SUM(ch.max_" + what + ") most FROM gov_case_charges ch JOIN gov_cases cs ON cs.id=ch.case_id WHERE cs.id=? AND cs.judge=? AND ch.verdict='guilty'", id, me);
            List<Option> out = new ArrayList<>();
            if (sum.get("asked") != null) {
                out.add(new Option(String.valueOf(Db.i(sum, "asked")), "What the prosecution asks for"));
            }
            if (sum.get("most") != null) {
                out.add(new Option(String.valueOf(Db.i(sum, "most")), "The most the law allows"));
            }
            out.add(new Option("0", at == 2 ? "No prison" : "No fine"));
            return out;
        }
        if (sub.equals("sentence") && at == 6) {
            return List.of(new Option("suspended", "Served only if the conditions are broken"));
        }
        if (sub.equals("sentence") && at == 7) {
            return words("7d", "14d", "30d");
        }
        if (sub.equals("sentence") && at == 3) {
            return List.of(new Option("active", "Counts online time only"), new Option("any", "Counts real time"));
        }
        if (sub.equals("sentence") && at == 4) {
            List<Option> out = new ArrayList<>();
            out.add(new Option("none", "No prison"));
            for (Map<String, Object> cell : Db.rows(c, "SELECT cl.name FROM gov_cells cl JOIN gov_cases cs ON cs.nation_id=cl.nation_id WHERE cs.id=? AND cs.judge=? ORDER BY cl.name", id, me)) {
                out.add(Option.of(Db.s(cell, "name")));
            }
            return out;
        }
        return List.of();
    }

    /** The ends and the middle of a range. */
    static List<Option> steps(int from, int to, String what) {
        return java.util.stream.IntStream.of(from, (from + to) / 2, to).distinct().mapToObj(v -> new Option(String.valueOf(v), what + ", " + from + " to " + to)).toList();
    }

    private static List<Option> billOptions(Connection c, UUID me, String sub, int at, String[] args) throws SQLException {
        if (at == 1) {
            String where = switch (sub) {
                case "view" -> MY_NATIONS;
                case "assent", "veto" -> "status='awaiting_assent' AND " + MY_NATIONS;
                default -> "status='draft' AND sponsor=?";
            };
            Object[] params = new Object[(int) where.chars().filter(ch -> ch == '?').count()];
            Arrays.fill(params, me);
            List<Option> out = new ArrayList<>();
            for (Map<String, Object> b : Db.rows(c, "SELECT * FROM gov_bills WHERE " + where + " ORDER BY id DESC LIMIT " + LIMIT, params)) {
                out.add(new Option(String.valueOf(Db.i(b, "id")), Db.s(b, "title") + " (" + Db.s(b, "status").replace('_', ' ') + ")"));
            }
            return out;
        }
        Integer id = Msg.num(args, 1);
        if (id == null) {
            return List.of();
        }
        if (at == 2 && Set.of("unsection", "replace").contains(sub)) {
            return sections(c, "SELECT s.* FROM gov_sections s JOIN gov_bills b ON b.id=s.bill_id WHERE b.id=? AND b.sponsor=? ORDER BY s.code", id, me);
        }
        if (at == 2 && sub.equals("section")) {
            return List.of(new Option("auto", "Number the section for you"));
        }
        if (!sub.equals("action")) {
            return List.of();
        }
        if (at == 2) {
            return Legislature.ACTIONS.keySet().stream().sorted().map(Option::of).toList();
        }
        String type = args[2].toLowerCase(Locale.ROOT);
        if (at == 3) {
            if (Set.of("grant", "revoke", "appoint", "remove", "impeach", "deleterole", "roleset", "salary", "casepay", "roledept").contains(type)) {
                List<Option> out = new ArrayList<>();
                for (Map<String, Object> r : Db.rows(c, "SELECT r.name FROM gov_roles r JOIN gov_bills b ON b.nation_id=r.nation_id WHERE b.id=? ORDER BY r.name", id)) {
                    out.add(Option.of(Db.s(r, "name")));
                }
                return out;
            }
            if (type.equals("repeal")) {
                return sections(c, "SELECT s.* FROM gov_sections s JOIN gov_bills b ON b.nation_id=s.nation_id WHERE b.id=? AND s.status='active' ORDER BY s.code", id);
            }
            if (type.equals("amend")) {
                return Nations.SETTINGS.entrySet().stream().map(e -> new Option(e.getKey(), e.getValue()[2])).toList();
            }
        }
        if (at == 4 && Set.of("grant", "revoke").contains(type)) {
            return Arrays.stream(Nations.Perm.values()).map(x -> new Option(x.name(), x.description)).toList();
        }
        return at == 4 && Set.of("appoint", "remove", "impeach").contains(type) ? players() : List.of();
    }

    private static List<Option> legOptions(Connection c, UUID me, String sub, int at) throws SQLException {
        if (sub.equals("propose") && at == 2) {
            return Legislature.ACTIONS.keySet().stream().sorted().map(Option::of).toList();
        }
        if (at == 1 && Set.of("vote", "view", "close", "decree").contains(sub)) {
            List<Option> out = new ArrayList<>();
            for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_proposals WHERE " + MY_NATIONS + (sub.equals("view") ? "" : " AND status='open'") + " ORDER BY id DESC LIMIT " + LIMIT, me, me)) {
                out.add(new Option(String.valueOf(Db.i(r, "id")), Notify.plain(Legislature.describe(r)) + " (" + Db.s(r, "status") + ")"));
            }
            return out;
        }
        return at == 2 && sub.equals("vote") ? words("yes", "no", "abstain") : List.of();
    }

    private static List<Option> warrantOptions(Connection c, UUID me, String sub, int at) throws SQLException {
        if (at == 1 && Set.of("approve", "deny", "revoke").contains(sub)) {
            List<Option> out = new ArrayList<>();
            for (Map<String, Object> w : Db.rows(c, "SELECT * FROM gov_warrants WHERE status=? AND " + MY_NATIONS + " ORDER BY id DESC LIMIT " + LIMIT, sub.equals("revoke") ? "active" : "requested", me, me)) {
                out.add(new Option(String.valueOf(Db.i(w, "id")), Msg.name(Db.s(w, "target")) + ": " + shorten(Db.s(w, "reason"))));
            }
            return out;
        }
        return at == 1 && sub.equals("check") || at == 2 && sub.equals("issue") ? players() : List.of();
    }

    private static List<Option> sections(Connection c, String sql, Object... params) throws SQLException {
        List<Option> out = new ArrayList<>();
        for (Map<String, Object> s : Db.rows(c, sql, params)) {
            out.add(new Option(sectionToken(Db.s(s, "code"), Db.s(s, "heading")), Db.s(s, "title") + (Db.b(s, "offence") ? " (" + range("prison", s, "min_days", "max_days") + range(", fine", s, "min_fine", "max_fine") + ")" : "") + ": " + shorten(Db.s(s, "body"))));
        }
        return out;
    }

    private static String range(String what, Map<String, Object> s, String min, String max) {
        return Db.i(s, max) == 0 ? what.startsWith(",") ? "" : "no " + what : what + " " + Db.i(s, min) + "-" + Db.i(s, max);
    }

    private static String title(Connection c, Map<String, Object> cs) throws SQLException {
        if ("civil".equals(Db.s(cs, "kind"))) {
            return Msg.name(Db.s(cs, "prosecutor")) + " v. " + Msg.name(Db.s(cs, "defendant"));
        }
        Map<String, Object> n = Db.row(c, "SELECT grp FROM gov_nations WHERE id=?", Db.i(cs, "nation_id"));
        return (n == null ? "?" : Db.s(n, "grp")) + " v. " + Msg.name(Db.s(cs, "defendant"));
    }

    private static List<Option> players() {
        return Bukkit.getOnlinePlayers().stream().map(p -> Option.of(p.getName())).sorted(java.util.Comparator.comparing(Option::text)).toList();
    }

    private static List<Option> words(String... words) {
        return Arrays.stream(words).map(Option::of).toList();
    }

    private static String shorten(String s) {
        return s == null ? "" : s.length() > 80 ? s.substring(0, 77) + "..." : s;
    }
}
