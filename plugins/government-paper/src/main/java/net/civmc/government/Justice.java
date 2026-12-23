package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import vg.civcraft.mc.civchat2.CivChat2;
import vg.civcraft.mc.namelayer.group.Group;

/**
 * Warrants, criminal cases, civil suits, appeals and habeas corpus.
 *
 * <p>Criminal: a prosecutor files, charges sections of the code (double jeopardy blocks re-trying a section after a
 * verdict), writes a prayer for relief, attaches evidence and submits. A judge takes the case, picks the venue,
 * schedules the hearing, and may set bail for a detained defendant. Parties file motions from templates; the judge
 * rules. A jury (with peremptory strikes) or the judge decides; the judge sentences within the code's prison and fine
 * ranges. Civil: anyone may sue for damages; the court finds the defendant liable or not and awards damages, which
 * become a debt paid through the treasury. Losing parties can appeal; prisoners can petition staff for habeas corpus.
 */
final class Justice {

    static final Map<String, String> TEMPLATES = new LinkedHashMap<>();
    /** Filings that change the case when granted. */
    private static final Set<String> ACTS = Set.of("PLEA_GUILTY", "PLEA_NO_CONTEST", "DEFAULT_JUDGMENT", "MOTION_TO_DISMISS", "SETTLEMENT",
        "MOTION_FOR_SUMMARY_JUDGMENT", "MOTION_FOR_BENCH_TRIAL", "MOTION_FOR_JURY_TRIAL");
    private static final Set<String> JUDGE_ONLY = Set.of("ORDER", "SUMMONS", "DEFAULT_JUDGMENT");
    private static final SimpleDateFormat WHEN = new SimpleDateFormat("yyyy-MM-dd HH:mm");

    static {
        TEMPLATES.put("NOTICE_OF_APPEARANCE", "{party} hereby enters an appearance in Case No. {case}. {text}");
        TEMPLATES.put("PLEA_GUILTY", "The defendant, {defendant}, hereby enters a plea of GUILTY to all charges in Case No. {case} and knowingly waives the right to trial. {text}");
        TEMPLATES.put("PLEA_NOT_GUILTY", "The defendant, {defendant}, hereby enters a plea of NOT GUILTY to all charges in Case No. {case} and demands the State prove each element of each charge. {text}");
        TEMPLATES.put("PLEA_NO_CONTEST", "The defendant, {defendant}, hereby enters a plea of NOLO CONTENDERE in Case No. {case}, neither admitting nor denying the charges. {text}");
        TEMPLATES.put("ANSWER", "ANSWER of the defendant, {defendant}, to the complaint in Case No. {case}: {text}");
        TEMPLATES.put("COUNTERCLAIM", "COUNTERCLAIM of the defendant, {defendant}, in Case No. {case}: {text}");
        TEMPLATES.put("SETTLEMENT", "The parties to Case No. {case} have reached a SETTLEMENT on the following terms and move that the case be closed: {text}");
        TEMPLATES.put("MOTION_TO_DISMISS", "{party} respectfully moves this Honorable Court to DISMISS Case No. {case} with prejudice on the following grounds: {text}");
        TEMPLATES.put("MOTION_TO_SUPPRESS", "{party} respectfully moves this Honorable Court to SUPPRESS the following evidence as unlawfully obtained or unreliable: {text}");
        TEMPLATES.put("MOTION_FOR_CONTINUANCE", "{party} respectfully moves this Honorable Court for a CONTINUANCE of the proceedings in Case No. {case} for good cause, namely: {text}");
        TEMPLATES.put("MOTION_FOR_DISCOVERY", "{party} respectfully moves this Honorable Court to COMPEL DISCLOSURE of all evidence the opposing party intends to rely upon, including: {text}");
        TEMPLATES.put("MOTION_FOR_SUMMARY_JUDGMENT", "{party} respectfully moves for SUMMARY JUDGMENT in Case No. {case}, there being no genuine dispute as to any material fact: {text}");
        TEMPLATES.put("MOTION_FOR_BENCH_TRIAL", "The defense respectfully waives trial by jury and moves that Case No. {case} be tried by the Court alone. {text}");
        TEMPLATES.put("MOTION_FOR_JURY_TRIAL", "{party} respectfully demands TRIAL BY JURY in Case No. {case}. {text}");
        TEMPLATES.put("MOTION_FOR_BAIL", "{party} respectfully moves this Honorable Court to set reasonable BAIL in Case No. {case}. {text}");
        TEMPLATES.put("MOTION_TO_RECONSIDER", "{party} respectfully moves this Honorable Court to RECONSIDER its ruling on the following grounds: {text}");
        TEMPLATES.put("OBJECTION", "OBJECTION. {party} objects on the following grounds: {text}");
        TEMPLATES.put("OPENING_STATEMENT", "OPENING STATEMENT of {party}: {text}");
        TEMPLATES.put("WITNESS_TESTIMONY", "TESTIMONY entered by {party}: {text}");
        TEMPLATES.put("CLOSING_ARGUMENT", "CLOSING ARGUMENT of {party}: {text}");
        TEMPLATES.put("ORDER", "IT IS HEREBY ORDERED in Case No. {case}: {text}");
        TEMPLATES.put("SUMMONS", "{defendant} is hereby SUMMONED to appear before this Court in Case No. {case}. Failure to appear may result in a warrant. {text}");
        TEMPLATES.put("DEFAULT_JUDGMENT", "The defendant having failed to appear or answer, DEFAULT JUDGMENT is entered against {defendant} in Case No. {case}. {text}");
        TEMPLATES.put("NOTE", "{text}");
    }

    static final List<String> COURT_KINDS = List.of("general", "criminal", "civil", "small_claims", "appeals", "tax", "military", "constitutional", "supreme");
    /** What a court can be asked to hear. A court's subjects default from its kind; a bill can set them explicitly. */
    static final List<String> SUBJECTS = List.of("criminal", "civil", "small_claims", "tax", "appeal", "constitutional");

    static final class Court {
        String name;
        String kind;
        String judgeRole;
        String jury = "default";
        Integer maxDamages;
        /** Lower numbers are tried first when several courts can hear the same subject. */
        int priority;
        /** Where appeals from this court go. Null: the highest-priority court that hears appeals. */
        String appealsTo;
        /** Explicit subjects, or empty to use the kind's defaults. */
        final java.util.Set<String> subjects = new java.util.LinkedHashSet<>();

        java.util.Set<String> handled() {
            if (!subjects.isEmpty()) {
                return subjects;
            }
            return switch (kind) {
                case "general" -> java.util.Set.of("criminal", "civil", "small_claims", "tax");
                case "criminal", "military" -> java.util.Set.of("criminal");
                case "civil" -> java.util.Set.of("civil", "small_claims");
                case "small_claims" -> java.util.Set.of("small_claims");
                case "tax" -> java.util.Set.of("tax");
                case "appeals", "supreme" -> java.util.Set.of("appeal", "constitutional");
                case "constitutional" -> java.util.Set.of("constitutional");
                default -> java.util.Set.of();
            };
        }

        boolean handles(String subject) {
            return handled().contains(subject);
        }

        /** The court of last resort: nothing above it. */
        boolean supreme() {
            return kind.equals("supreme");
        }
    }

    private final GovernmentPlugin plugin;
    /** Active warrants: target -> (warrant id -> nation id). */
    private final Map<UUID, Map<Integer, Integer>> warrants = new HashMap<>();
    /** warrant id -> time it was issued (for re-detention checks). */
    private final Map<Integer, Long> warrantCreated = new HashMap<>();
    /** Active search warrants: plot id -> nation id. */
    private final Map<Integer, Integer> searchWarrants = new HashMap<>();
    /** nation id -> court name (lower case) -> court. */
    private final Map<Integer, Map<String, Court>> courts = new HashMap<>();

    Justice(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void load(Connection c) throws SQLException {
        warrants.clear();
        courts.clear();
        searchWarrants.clear();
        for (Map<String, Object> r : Db.rows(c, "SELECT nation_id, plot_id FROM gov_warrants WHERE status='active' AND plot_id IS NOT NULL")) {
            searchWarrants.put(Db.i(r, "plot_id"), Db.i(r, "nation_id"));
        }
        warrantCreated.clear();
        for (Map<String, Object> r : Db.rows(c, "SELECT id, nation_id, target, created FROM gov_warrants WHERE status='active' AND plot_id IS NULL")) {
            warrants.computeIfAbsent(Db.u(r, "target"), k -> new HashMap<>()).put(Db.i(r, "id"), Db.i(r, "nation_id"));
            warrantCreated.put(Db.i(r, "id"), Db.t(r, "created").getTime());
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_courts")) {
            Court ct = new Court();
            ct.name = Db.s(r, "name");
            ct.kind = Db.s(r, "kind");
            ct.judgeRole = Db.s(r, "judge_role");
            ct.jury = Db.s(r, "jury");
            ct.maxDamages = r.get("max_damages") == null ? null : Db.i(r, "max_damages");
            ct.priority = Db.i(r, "priority");
            ct.appealsTo = Db.s(r, "appeals_to");
            for (String subject : String.valueOf(r.getOrDefault("subjects", "")).split(",")) {
                if (SUBJECTS.contains(subject.trim())) {
                    ct.subjects.add(subject.trim());
                }
            }
            courts.computeIfAbsent(Db.i(r, "nation_id"), k -> new LinkedHashMap<>()).put(ct.name.toLowerCase(), ct);
        }
    }

    Map<String, Court> courts(Nation n) {
        return courts.getOrDefault(n.id, Map.of());
    }

    /** Replaces a nation's courts in memory; the caller has already stored them. */
    void setCourts(Nation n, Map<String, Court> list) {
        courts.put(n.id, new LinkedHashMap<>(list));
    }

    String createCourt(Nation n, String name, String kind, String judgeRole) {
        String clean = name.replace('_', ' ').trim();
        if (!clean.matches("[A-Za-z0-9' ]{2,48}") || courts(n).containsKey(clean.toLowerCase())) {
            return courts(n).containsKey(clean.toLowerCase()) ? "That court exists." : "Court names are 2-48 letters, digits or spaces (use _ in commands).";
        }
        if (!COURT_KINDS.contains(kind.toLowerCase()) || n.role(judgeRole) == null) {
            return !COURT_KINDS.contains(kind.toLowerCase()) ? "Court kinds: " + String.join(", ", COURT_KINDS) + "." : "No role " + judgeRole + ".";
        }
        Court ct = new Court();
        ct.name = clean;
        ct.kind = kind.toLowerCase();
        ct.judgeRole = n.role(judgeRole).name;
        courts.computeIfAbsent(n.id, k -> new LinkedHashMap<>()).put(clean.toLowerCase(), ct);
        plugin.db().exec(c -> Db.update(c, "INSERT INTO gov_courts (nation_id, name, kind, judge_role) VALUES (?, ?, ?, ?)", n.id, ct.name, ct.kind, ct.judgeRole));
        return null;
    }

    /**
     * What is wrong with a court change, as far as can be told before it happens, or null. Offices and courts it names
     * may be created by the same bill, so those are checked only when it takes effect.
     */
    static String courtFieldError(String field, String value) {
        return switch (field.toLowerCase()) {
            case "kind" -> COURT_KINDS.contains(value.toLowerCase()) ? null : "Court kinds: " + String.join(", ", COURT_KINDS) + ".";
            case "jury" -> List.of("default", "always", "never").contains(value.toLowerCase()) ? null : "jury is default, always or never.";
            case "priority" -> value.matches("\\d{1,3}") ? null : "priority is a whole number; lower numbers hear cases first.";
            case "max_damages" -> value.equalsIgnoreCase("none") || value.matches("\\d{1,9}") ? null : "max_damages is a whole number, or none.";
            case "subjects" -> value.equalsIgnoreCase("default") || java.util.Arrays.stream(value.toLowerCase().split(",")).map(String::trim).allMatch(SUBJECTS::contains) ? null
                : "Subjects: " + String.join(", ", SUBJECTS) + " (comma separated), or default.";
            case "judge", "appeals_to" -> value.isBlank() ? field + " needs a value." : null;
            case "delete" -> null;
            default -> "Court fields: kind, judge, jury, max_damages, priority, appeals_to, subjects, delete.";
        };
    }

    String setCourt(Nation n, String name, String field, String value) {
        String wrong = courtFieldError(field, value);
        if (wrong != null) {
            return wrong;
        }
        Court ct = courts(n).get(name.replace('_', ' ').toLowerCase());
        if (ct == null) {
            return "No court " + name + ".";
        }
        switch (field.toLowerCase()) {
            case "kind" -> ct.kind = value.toLowerCase();
            case "judge" -> {
                if (n.role(value) == null) {
                    return "No role " + value + ".";
                }
                ct.judgeRole = n.role(value).name;
            }
            case "jury" -> ct.jury = value.toLowerCase();
            case "max_damages" -> ct.maxDamages = value.equalsIgnoreCase("none") ? null : Integer.valueOf(value);
            case "priority" -> ct.priority = Integer.parseInt(value);
            case "appeals_to" -> {
                if (value.equalsIgnoreCase("none")) {
                    ct.appealsTo = null;
                } else {
                    Court up = courts(n).get(value.replace('_', ' ').toLowerCase());
                    if (up == null || up == ct) {
                        return up == null ? "No court " + value + "." : "A court cannot hear its own appeals.";
                    }
                    for (Court c = up; c != null; c = c.appealsTo == null ? null : courts(n).get(c.appealsTo.toLowerCase())) {
                        if (c == ct) {
                            return "That would make appeals go round in a circle.";
                        }
                    }
                    ct.appealsTo = up.name;
                }
            }
            case "subjects" -> {
                java.util.Set<String> chosen = new java.util.LinkedHashSet<>();
                if (!value.equalsIgnoreCase("default")) {
                    for (String subject : value.toLowerCase().split(",")) {
                        chosen.add(subject.trim());
                    }
                }
                ct.subjects.clear();
                ct.subjects.addAll(chosen);
            }
            case "delete" -> {
                courts(n).remove(ct.name.toLowerCase());
                plugin.db().exec(c -> Db.update(c, "DELETE FROM gov_courts WHERE nation_id=? AND name=?", n.id, ct.name));
                return null;
            }
            default -> { }
        }
        String subjects = String.join(",", ct.subjects);
        plugin.db().exec(c -> Db.update(c, "UPDATE gov_courts SET kind=?, judge_role=?, jury=?, max_damages=?, priority=?, appeals_to=?, subjects=? WHERE nation_id=? AND name=?",
            ct.kind, ct.judgeRole, ct.jury, ct.maxDamages, ct.priority, ct.appealsTo, subjects, n.id, ct.name));
        return null;
    }

    /**
     * Courts that hear a subject, lowest priority number first (ties: the order they were established). A supreme court
     * always comes last: it is reached when no lower court hears the subject, or by appeal.
     */
    List<Court> hearing(Nation n, String subject) {
        List<Court> out = new ArrayList<>();
        for (Court ct : courts(n).values()) {
            if (ct.handles(subject)) {
                out.add(ct);
            }
        }
        out.sort(java.util.Comparator.comparing((Court ct) -> ct.supreme()).thenComparingInt(ct -> ct.priority));
        return out;
    }

    /**
     * Picks the court for a new case: a named one, or the first court (by priority) that hears the subject. Civil claims
     * try small-claims courts first when the claim is within their limit.
     */
    Court routeCourt(Nation n, String requested, String caseKind, int damages) {
        if (requested != null) {
            return courts(n).get(requested.replace('_', ' ').toLowerCase());
        }
        List<String> order = switch (caseKind) {
            case "civil" -> damages > 0 ? List.of("small_claims", "civil") : List.of("civil");
            case "appeal" -> List.of("appeal");
            case "tax" -> List.of("tax", "civil");
            case "constitutional" -> List.of("constitutional");
            default -> List.of("criminal");
        };
        for (String subject : order) {
            for (Court ct : hearing(n, subject)) {
                if (!subject.equals("small_claims") || ct.maxDamages == null || damages <= ct.maxDamages) {
                    return ct;
                }
            }
        }
        return null;
    }

    /** Where an appeal from a court goes: its named appeals court, else the first court hearing appeals that is not itself. */
    Court appealCourt(Nation n, String fromCourt) {
        Court from = fromCourt == null ? null : courts(n).get(fromCourt.toLowerCase());
        if (from != null && from.appealsTo != null && courts(n).containsKey(from.appealsTo.toLowerCase())) {
            return courts(n).get(from.appealsTo.toLowerCase());
        }
        if (from != null && from.supreme()) {
            return null;
        }
        for (Court ct : hearing(n, "appeal")) {
            if (ct != from) {
                return ct;
            }
        }
        return null;
    }

    /** Whether someone may preside over a case: the court's judge office, or JUDGE/APPEALS_JUDGE when there is no court. */
    boolean canPreside(Nation n, Map<String, Object> cs, UUID player) {
        return presideProblem(n, cs, player) == null;
    }

    /** Why someone may not preside (null if they may): not a judge here, too newly appointed, a party, or conflicted. */
    String presideProblem(Nation n, Map<String, Object> cs, UUID player) {
        if (recused(cs, player)) return "You have recused yourself from this case.";
        if (party(cs, player) != null) {
            return "You are a party to this case and must recuse.";
        }
        Court ct = Db.s(cs, "court") == null ? null : courts(n).get(Db.s(cs, "court").toLowerCase());
        List<Nations.Role> judging = new ArrayList<>();
        if (ct != null && n.role(ct.judgeRole) != null) {
            if (plugin.nations().holds(n, n.role(ct.judgeRole), player)) {
                judging.add(n.role(ct.judgeRole));
            }
        } else {
            Perm need = Db.s(cs, "kind").equals("appeal") ? Perm.APPEALS_JUDGE : Perm.JUDGE;
            for (Nations.Role r : n.roles.values()) {
                if (r.perms.contains(need) && plugin.nations().holds(n, r, player)) {
                    judging.add(r);
                }
            }
            if (judging.isEmpty() && !n.ratified && player.equals(n.founder)) {
                return null;
            }
        }
        if (judging.isEmpty()) {
            return ct == null ? "You are not a judge of " + n.group + "." : "Only judges of the " + ct.name + " can hear this case.";
        }
        long cooldown = n.number("judge_appointment_cooldown_hours") * 3_600_000L;
        boolean seasoned = judging.stream().anyMatch(r -> r.isCitizen() || r.name.equalsIgnoreCase(n.setting("sovereign_role"))
            || System.currentTimeMillis() - r.since.getOrDefault(player, 0L) >= cooldown);
        if (!seasoned) {
            return "You were appointed too recently; judges must serve " + n.number("judge_appointment_cooldown_hours") + "h before hearing cases.";
        }
        if (n.flag("conflict_of_interest")) {
            for (String key : List.of("prosecutor", "defendant", "counsel")) {
                UUID other = Db.u(cs, key);
                if (other == null) {
                    continue;
                }
                for (Nations.Role mine : plugin.nations().rolesOf(n, player)) {
                    for (Nations.Role theirs : plugin.nations().rolesOf(n, other)) {
                        Nations.Department shared = mine.department != null && mine.department.equals(theirs.department) ? n.department(mine.department) : null;
                        if (shared != null && !shared.jurisdictions.contains("justice")) {
                            return "Conflict of interest: you work in the same department (" + mine.department + ") as " + Msg.name(other) + ".";
                        }
                    }
                }
                if (plugin.land().partners(player, other)) {
                    return "Conflict of interest: you are in business with " + Msg.name(other) + ".";
                }
            }
        }
        return null;
    }

    /** Random assignment: picks an eligible judge, if the constitution says so. Returns the judge or null. */
    UUID randomJudge(Nation n, Map<String, Object> cs) {
        List<UUID> pool = new ArrayList<>();
        for (Nations.Role r : n.roles.values()) {
            if (r.isCitizen()) {
                continue;
            }
            for (UUID u : r.holders) {
                if (!pool.contains(u) && presideProblem(n, cs, u) == null) {
                    pool.add(u);
                }
            }
        }
        if (pool.isEmpty()) {
            return null;
        }
        Collections.shuffle(pool);
        return pool.get(0);
    }

    static boolean recused(Map<String, Object> cs, UUID player) {
        return java.util.Arrays.asList(String.valueOf(cs.get("recusals")).split(",")).contains(player.toString());
    }

    void autoAssign(Nation n, int caseId) {
        if (!n.setting("case_assignment").equals("random")) {
            return;
        }
        plugin.db().query(null, c -> Db.row(c, "SELECT * FROM gov_cases WHERE id=?", caseId), cs -> {
            UUID judge = cs == null || !"filed".equals(cs.get("status")) ? null : randomJudge(n, cs);
            if (judge == null) {
                return;
            }
            assignJudge(n,cs,judge,null);
        });
    }

    private void assignJudge(Nation n,Map<String,Object> cs,UUID judge,CommandSender sender) {
        int id = Db.i(cs,"id");
        String name = Msg.name(judge);
        plugin.db().query(sender,db -> {
            int count = Db.update(db,"UPDATE gov_cases SET judge=?,status='assigned' WHERE id=? AND status='filed' AND judge IS NULL AND FIND_IN_SET(?,COALESCE(recusals,''))=0",judge,id,judge);
            if (count>0) Db.log(db,n.id,"CASE_ASSIGNED",judge,Db.u(cs,"defendant"),"Case #"+id+": Judge "+name);
            return count;
        },count -> {
            if (count==0) { Msg.err(sender,"Case no longer available."); return; }
            cs.put("judge",judge.toString());
            notifyParties(n,cs,"Judge <white>"+esc(name)+"</white> will preside.",true);
            if (sender!=null) guide(sender,n,id);
        });
    }

    /** How many cases this filer has brought against this person in the last week. */
    private static int recentFilings(Connection c, int nation, UUID filer, UUID target) throws SQLException {
        return Db.count(c, "SELECT COUNT(*) FROM gov_cases WHERE nation_id=? AND prosecutor=? AND defendant=? AND created > NOW() - INTERVAL 7 DAY", nation, filer, target);
    }

    boolean hasSearchWarrant(Nation n, int plotId) {
        Integer nation = searchWarrants.get(plotId);
        return nation != null && nation == n.id;
    }

    /** When this nation's newest active warrant for the person was issued (0 if none). */
    long latestWarrant(Nation n, UUID target) {
        long latest = 0;
        for (Map.Entry<Integer, Integer> e : warrants.getOrDefault(target, Map.of()).entrySet()) {
            if (e.getValue() == n.id) {
                latest = Math.max(latest, warrantCreated.getOrDefault(e.getKey(), 0L));
            }
        }
        return latest;
    }

    boolean hasWarrant(Nation n, UUID target) {
        return warrants.getOrDefault(target, Map.of()).containsValue(n.id);
    }

    void executeWarrants(Nation n, UUID target, UUID officer) {
        Map<Integer, Integer> mine = warrants.getOrDefault(target, new HashMap<>());
        List<Integer> ids = new ArrayList<>();
        mine.forEach((id, nation) -> {
            if (nation == n.id) {
                ids.add(id);
            }
        });
        ids.forEach(mine::remove);
        if (!ids.isEmpty()) {
            plugin.db().exec(c -> {
                for (int id : ids) {
                    Db.update(c, "UPDATE gov_warrants SET status='executed', closed=CURRENT_TIMESTAMP WHERE id=?", id);
                }
            });
        }
    }

    /** Issues a warrant. issuer null means the system (unpaid fines, failure to appear, extradition). */
    void issueWarrant(Nation n, UUID target, UUID issuer, String reason) {
        UUID by = issuer == null ? new UUID(0, 0) : issuer;
        plugin.db().query(null, c -> {
            if (issuer != null && Db.count(c, "SELECT COUNT(*) FROM gov_warrants WHERE nation_id=? AND issuer=? AND created > NOW() - INTERVAL 1 DAY", n.id, issuer)
                >= n.number("max_warrants_per_day")) {
                Msg.send(issuer, "<red>You have issued " + n.number("max_warrants_per_day") + " warrants in the last day, the most " + Msg.esc(n.group) + " allows.");
                return -1;
            }
            if (issuer != null && issuer.equals(target)) {
                return -1;
            }
            if (Db.count(c, "SELECT COUNT(*) FROM gov_warrants WHERE nation_id=? AND target=? AND status IN ('active','requested') AND plot_id IS NULL", n.id, target)
                >= n.number("max_warrants_per_target")) {
                if (issuer != null) {
                    Msg.send(issuer, "<red>" + Msg.esc(Msg.name(target)) + " already has " + n.number("max_warrants_per_target") + " warrants from " + Msg.esc(n.group) + ", the most allowed.");
                }
                return -1;
            }
            boolean needsJudge = issuer != null && n.flag("warrant_requires_judge") && !plugin.nations().has(n, issuer, Perm.JUDGE);
            if (needsJudge) {
                int rid = Db.insert(c, "INSERT INTO gov_warrants (nation_id, target, reason, issuer, status, requested_by) VALUES (?, ?, ?, ?, 'requested', ?)", n.id, target, reason, by, issuer);
                Db.log(c, n.id, "WARRANT_REQUESTED", issuer, target, "#" + rid + " for " + Msg.name(target) + ": " + reason);
                return -rid - 1000;
            }
            int id = Db.insert(c, "INSERT INTO gov_warrants (nation_id, target, reason, issuer, status) VALUES (?, ?, ?, ?, 'active')", n.id, target, reason, by);
            Db.log(c, n.id, "WARRANT", issuer, target, "#" + id + " for " + Msg.name(target) + ": " + reason);
            return id;
        }, id -> {
            if (id <= -1000) {
                int rid = -id - 1000;
                Msg.send(issuer, "<yellow>Warrant #" + rid + " requested. A judge must approve it (/warrant approve " + rid + ").");
                for (UUID judge : plugin.nations().holdersOf(n, Perm.JUDGE)) {
                    plugin.notices().player(judge, n, Msg.esc(Msg.name(issuer)) + " requests a warrant (#" + rid + ") for " + Msg.esc(Msg.name(target)) + ": " + Msg.esc(reason)
                        + ". /warrant approve " + rid + " or /warrant deny " + rid, false);
                }
                return;
            }
            if (id < 0) {
                return;
            }
            warrants.computeIfAbsent(target, k -> new HashMap<>()).put(id, n.id);
            warrantCreated.put(id, System.currentTimeMillis());
            plugin.announce(n, "<red>Warrant #" + id + "</red> issued for <white>" + esc(Msg.name(target)) + "</white>: " + esc(reason));
            plugin.notices().player(target, n, "<red>A warrant (#" + id + ") has been issued for you:</red> " + esc(reason), true);
        });
    }

    // ------------------------------------------------------------------ /warrant

    void warrantCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor p = Actor.of(sender);
        switch (sub) {
            case "issue" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                UUID target = Msg.uuid(Msg.arg(args, 2));
                String reason = Msg.rest(args, 3);
                if (n == null || !plugin.nations().check(p, n, Perm.ISSUE_WARRANT)) {
                    return;
                }
                if (target == null || reason.isEmpty()) {
                    Msg.usage(sender, "/warrant issue <nation> <player> <reason>");
                    return;
                }
                issueWarrant(n, target, p.getUniqueId(), reason);
            }
            case "approve", "deny" -> {
                Integer id = Msg.num(args, 1);
                if (p == null || id == null) {
                    Msg.usage(sender, "/warrant " + sub + " <id>");
                    return;
                }
                plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_warrants WHERE id=? AND status='requested'", id), w -> {
                    Nation n = w == null ? null : plugin.nations().get(Db.i(w, "nation_id"));
                    if (n == null) {
                        Msg.err(sender, "No warrant request #" + id + ".");
                        return;
                    }
                    if (Nations.fenced(sender, n)) {
                        return;
                    }
                    if (!plugin.nations().check(p, n, Perm.JUDGE)) {
                        return;
                    }
                    if (p.getUniqueId().toString().equals(Db.s(w, "requested_by")) || p.getUniqueId().toString().equals(Db.s(w, "target"))) {
                        Msg.err(sender, "You cannot rule on a warrant you requested or one against you.");
                        return;
                    }
                    boolean ok = sub.equals("approve");
                    UUID target = Db.u(w, "target");
                    plugin.db().exec(c -> {
                        Db.update(c, "UPDATE gov_warrants SET status=?, issuer=?, created=CURRENT_TIMESTAMP WHERE id=?", ok ? "active" : "denied", p.getUniqueId(), id);
                        Db.log(c, n.id, ok ? "WARRANT" : "WARRANT_DENIED", p.getUniqueId(), target, "#" + id + (ok ? " approved by Judge " : " denied by Judge ") + p.getName());
                    });
                    if (ok) {
                        warrants.computeIfAbsent(target, k -> new HashMap<>()).put(id, n.id);
                        warrantCreated.put(id, System.currentTimeMillis());
                        plugin.announce(n, "<red>Warrant #" + id + "</red> issued for <white>" + esc(Msg.name(target)) + "</white>: " + esc(Db.s(w, "reason")) + " (approved by Judge " + esc(p.getName()) + ")");
                        plugin.notices().player(target, n, "<red>A warrant (#" + id + ") has been issued for you:</red> " + esc(Db.s(w, "reason")), true);
                    }
                    plugin.notices().player(Db.u(w, "requested_by"), n, "Your warrant request #" + id + " was " + (ok ? "approved." : "denied."), false);
                    Msg.ok(sender, ok ? "Approved." : "Denied.");
                });
            }
            case "search" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                Integer plotId = Msg.num(args, 2);
                String reason = Msg.rest(args, 3);
                if (n == null || !plugin.nations().check(p, n, Perm.ISSUE_WARRANT)) {
                    return;
                }
                if (plotId == null || reason.isEmpty()) {
                    Msg.usage(sender, "/warrant search <nation> <plot id> <reason>");
                    return;
                }
                plugin.db().query(sender, c -> {
                    int id = Db.insert(c, "INSERT INTO gov_warrants (nation_id, target, reason, issuer, status, plot_id) VALUES (?, ?, ?, ?, 'active', ?)",
                        n.id, new UUID(0, 0), reason, p.getUniqueId(), plotId);
                    Db.log(c, n.id, "SEARCH_WARRANT", p.getUniqueId(), null, "#" + id + " for plot #" + plotId + ": " + reason);
                    return id;
                }, id -> {
                    searchWarrants.put(plotId, n.id);
                    plugin.announce(n, "<red>Search warrant #" + id + "</red> issued for plot #" + plotId + ": " + esc(reason));
                });
            }
            case "revoke" -> {
                Integer id = Msg.num(args, 1);
                if (p == null || id == null) {
                    Msg.usage(sender, "/warrant revoke <id>");
                    return;
                }
                plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_warrants WHERE id=? AND status='active'", id), w -> {
                    Nation n = w == null ? null : plugin.nations().get(Db.i(w, "nation_id"));
                    if (n == null) {
                        Msg.err(sender, "No active warrant #" + id + ".");
                        return;
                    }
                    if (Nations.fenced(sender, n)) {
                        return;
                    }
                    if (!plugin.nations().check(p, n, Perm.ISSUE_WARRANT)) {
                        return;
                    }
                    closeWarrant(n, id, Db.u(w, "target"), "revoked", p.getUniqueId());
                });
            }
            case "list", "check" -> {
                boolean byNation = sub.equals("list");
                Nation n = byNation ? plugin.nations().pick(sender, Msg.arg(args, 1), "/warrant list") : null;
                UUID target = byNation ? null : Msg.uuid(Msg.arg(args, 1));
                if (byNation ? n == null : target == null) {
                    if (!byNation) {
                        Msg.usage(sender, "/warrant check <player>");
                    }
                    return;
                }
                plugin.db().query(sender, c -> byNation
                    ? Db.rows(c, "SELECT * FROM gov_warrants WHERE nation_id=? AND status='active' ORDER BY id DESC", n.id)
                    : Db.rows(c, "SELECT * FROM gov_warrants WHERE target=? AND status='active' ORDER BY id DESC", target), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Active warrants" + (byNation ? " of " + esc(n.group) : " for " + esc(args[1])) + "</gold>");
                    for (Map<String, Object> w : rows) {
                        Nation wn = plugin.nations().get(Db.i(w, "nation_id"));
                        out.append("\n<red>#").append(Db.i(w, "id")).append("</red> <white>").append(esc(Msg.name(Db.s(w, "target"))))
                            .append("</white> <gray>by ").append(esc(wn == null ? "?" : wn.group)).append(", ").append(Msg.date(Db.t(w, "created")))
                            .append(":</gray> ").append(esc(Db.s(w, "reason")));
                    }
                    Msg.send(sender, out.toString());
                });
            }
            default -> Msg.usage(sender, "/warrant issue <nation> <player> <reason>", "/warrant search <nation> <plot id> <reason>", "/warrant approve|deny <id>  (judges, when warrants need approval)", "/warrant revoke <id>", "/warrant list <nation>", "/warrant check <player>");
        }
    }

    private void closeWarrant(Nation n, int id, UUID target, String status, UUID actor) {
        warrants.getOrDefault(target, new HashMap<>()).remove(id);
        plugin.db().query(null, c -> Db.row(c, "SELECT plot_id FROM gov_warrants WHERE id=?", id), r -> {
            if (r != null && r.get("plot_id") != null) {
                searchWarrants.remove(Db.i(r, "plot_id"));
            }
        });
        plugin.db().exec(c -> {
            Db.update(c, "UPDATE gov_warrants SET status=?, closed=CURRENT_TIMESTAMP WHERE id=?", status, id);
            Db.log(c, n.id, "WARRANT_" + status.toUpperCase(), actor, target, "#" + id);
        });
        plugin.announce(n, "Warrant #" + id + " was " + status + ".");
    }

    // ------------------------------------------------------------------ case helpers

    static boolean civil(Map<String, Object> cs) {
        return "civil".equals(Db.s(cs, "kind"));
    }

    /** judge, prosecution (or plaintiff), defense, defendant, or null. */
    static String party(Map<String, Object> cs, UUID player) {
        String id = player.toString();
        if (id.equals(Db.s(cs, "judge"))) {
            return "judge";
        }
        if (id.equals(Db.s(cs, "prosecutor"))) {
            return civil(cs) ? "plaintiff" : "prosecution";
        }
        if (id.equals(Db.s(cs, "counsel"))) {
            return "defense";
        }
        return id.equals(Db.s(cs, "defendant")) ? "defendant" : null;
    }

    private static boolean defenseSide(String party) {
        return "defense".equals(party) || "defendant".equals(party);
    }

    private interface CaseHandler {
        void handle(Nation n, Map<String, Object> cs);
    }

    /** Someone left out the case number: open their only case if they just want to read it, otherwise list the ones that fit. */
    private void whichCase(CommandSender sender, Actor p, String sub) {
        boolean reading = sub.equals("view") || sub.equals("thread");
        if (p == null) {
            Msg.usage(sender, "/case " + sub + " <case number>");
            return;
        }
        plugin.db().query(sender, c -> Suggest.cases(c, reading ? "evidence" : sub, p.getUniqueId(), 10), rows -> {
            if (reading && rows.size() == 1) {
                caseCommand(sender, new String[] {sub, String.valueOf(Db.i(rows.get(0), "id"))});
                return;
            }
            if (rows.isEmpty()) {
                Msg.err(sender, (reading ? "You have no open cases." : "You have no case that needs /case " + sub + " right now.") + " Any case: /case " + sub + " <number>. Dockets: /case list");
                return;
            }
            StringBuilder out = new StringBuilder("<yellow>Which case?</yellow> <gray>Click one, or add its number.");
            for (Map<String, Object> cs : rows) {
                Nation n = plugin.nations().get(Db.i(cs, "nation_id"));
                if (n == null) {
                    continue;
                }
                int id = Db.i(cs, "id");
                out.append("\n<click:").append(reading ? "run_command" : "suggest_command").append(":'/case ").append(sub).append(' ').append(id).append(reading ? "" : " ")
                    .append("'><aqua>#").append(id).append("</aqua> <white>").append(caption(n, cs)).append("</white></click> <gray>").append(Db.s(cs, "status").replace('_', ' '));
            }
            Msg.send(sender, out.toString());
        });
    }

    private void withCase(CommandSender sender, Integer id, CaseHandler handler) {
        if (id == null) {
            Msg.err(sender, "Give a case number.");
            return;
        }
        plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_cases WHERE id=?", id), cs -> {
            Nation n = cs == null ? null : plugin.nations().get(Db.i(cs, "nation_id"));
            if (n == null) {
                Msg.err(sender, "No case #" + id + ".");
                return;
            }
            if (Nations.fenced(sender, n)) {
                return;
            }
            if (Db.b(cs,"expunged")) { Msg.err(sender,"Case no longer available."); return; }
            handler.handle(n, cs);
        });
    }

    private boolean status(CommandSender sender, Map<String, Object> cs, String... allowed) {
        String st = Db.s(cs, "status");
        for (String a : allowed) {
            if (a.equals(st)) {
                return true;
            }
        }
        Msg.err(sender, "Case #" + Db.i(cs, "id") + " is " + st + "; that needs it to be " + String.join(" or ", allowed) + ".");
        return false;
    }

    private void notifyParties(Nation n, Map<String, Object> cs, String miniMessage, boolean important) {
        for (String key : List.of("judge", "prosecutor", "counsel", "defendant")) {
            String u = Db.s(cs, key);
            if (u != null) {
                plugin.notices().player(UUID.fromString(u), n, "<gold>[Case #" + Db.i(cs, "id") + "]</gold> " + miniMessage, important);
            }
        }
    }

    private void setStatus(int caseId, String status) {
        plugin.db().exec(c -> Db.update(c, "UPDATE gov_cases SET status=? WHERE id=?", status, caseId));
    }

    private void caseLog(Nation n, UUID actor, Map<String, Object> cs, String type, String details) {
        plugin.db().exec(c -> Db.log(c, n.id, type, actor, Db.u(cs, "defendant"), "Case #" + Db.i(cs, "id") + ": " + details));
    }

    private boolean jury(Map<String, Object> cs) {
        return !Db.b(cs, "bench") && !Db.s(cs, "kind").equals("appeal");
    }

    private boolean canRead(Nation n, Map<String, Object> cs, CommandSender sender) {
        if (Db.b(cs,"expunged")) { Msg.err(sender, "This case has been expunged."); return false; }
        if (Db.b(cs,"sealed")) {
            Actor viewer = Actor.of(sender);
            if (viewer != null && (party(cs,viewer.getUniqueId()) != null)) return true;
            Msg.err(sender,"This case is sealed.");
            return false;
        }
        if (n.flag("case_records_public")) {
            return true;
        }
        Actor a = Actor.of(sender);
        if (a != null && (party(cs, a.getUniqueId()) != null || plugin.nations().isCitizen(n, a.getUniqueId()))) {
            return true;
        }
        Msg.err(sender, n.group + "'s court records are only open to parties and citizens.");
        return false;
    }

    /** Ends a case: refunds bail and frees anyone held on it. */
    void conclude(int caseId, String reason) {
        plugin.treasury().refundBail(caseId);
        plugin.prisons().releaseCase(caseId, reason);
    }

    static long unitSeconds(Nation n) {
        return switch (n.setting("penalty_unit")) {
            case "hours" -> 3_600L;
            case "mc_days" -> 1_200L;
            default -> 86_400L;
        };
    }

    // ------------------------------------------------------------------ /suit (civil)

    void suitCommand(CommandSender sender, String[] args) {
        Actor p = Actor.of(sender);
        if (!"file".equalsIgnoreCase(Msg.arg(args, 0))) {
            Msg.usage(sender, "/suit file <nation> <defendant> <damages> <claim>",
                "Then the case runs like any other: /case evidence, /case motion, /case view ...  (you are the plaintiff)");
            return;
        }
        Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
        UUID defendant = Msg.uuid(Msg.arg(args, 2));
        Integer damages = Msg.num(args, 3);
        String claim = Msg.rest(args, 4);
        if (n == null || p == null) {
            return;
        }
        if (!n.flag("civil_suits")) {
            Msg.err(sender, n.group + "'s courts do not hear civil suits.");
            return;
        }
        if (!n.flag("civil_outsiders_may_sue") && !plugin.nations().isCitizen(n, p.getUniqueId())) {
            Msg.err(sender, "Only citizens may sue in " + n.group + "'s courts.");
            return;
        }
        if (defendant == null || defendant.equals(p.getUniqueId()) || damages == null || damages < 0 || claim.isEmpty()) {
            Msg.usage(sender, "/suit file <nation> <defendant> <damages> <claim>");
            return;
        }
        if (damages > n.number("civil_max_damages")) {
            Msg.err(sender, "Claims are capped at " + Treasury.money(n, n.number("civil_max_damages")) + ".");
            return;
        }
        Court court = routeCourt(n, null, "civil", damages);
        if (court != null && court.maxDamages != null && damages > court.maxDamages && court.kind.equals("civil")) {
            Msg.err(sender, court.name + " hears claims up to " + Treasury.money(n, court.maxDamages) + ".");
            return;
        }
        boolean bench = court != null && court.jury.equals("never") || (court == null || court.jury.equals("default")) && !n.flag("civil_jury");
        int fee = n.number("civil_filing_fee");
        Runnable file = () -> plugin.db().query(sender, c -> {
            if (recentFilings(c, n.id, p.getUniqueId(), defendant) >= n.number("max_cases_per_target_per_week")) {
                return -1;
            }
            int id = Db.insert(c, "INSERT INTO gov_cases (nation_id, kind, defendant, prosecutor, status, bench, relief, damages_requested, court, submitted_at, offense_at, filing_fee)"
                    + " VALUES (?, 'civil', ?, ?, 'filed', ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?)",
                n.id, defendant, p.getUniqueId(), bench, claim, damages, court == null ? null : court.name, fee > 0 ? fee : null);
            Db.log(c, n.id, "SUIT_FILED", p.getUniqueId(), defendant, "Case #" + id + " " + Msg.name(p.getUniqueId()) + " v. " + Msg.name(defendant) + " for " + damages);
            return id;
        }, id -> {
            if (id < 0) {
                Msg.err(sender, "You have filed " + n.number("max_cases_per_target_per_week") + " cases against " + Msg.name(defendant) + " this week, the most allowed.");
                if (fee > 0) {
                    plugin.treasury().accrue(n, "feeback:" + System.nanoTime(), "refund", p.getUniqueId(), fee, "Filing fee returned", () -> plugin.treasury().payNowOrOwe(n, p.getUniqueId(), "filing fee returned"));
                }
                return;
            }
            Msg.ok(sender, "Filed civil case #" + id + ". Add evidence with /case evidence " + id + " <url>.");
            plugin.notices().player(defendant, n, "<red>You are being sued</red> by " + esc(p.getName()) + " for " + Treasury.money(n, damages)
                + " (case #" + id + "). Read it with /case view " + id + " and respond with /case motion " + id + " ANSWER <text>", true);
            for (UUID judge : plugin.nations().holdersOf(n, Perm.JUDGE)) {
                plugin.notices().player(judge, n, "Civil case #" + id + " awaits a judge: /case take " + id, false);
            }
            autoAssign(n, id);
        });
        if (fee <= 0) {
            file.run();
            return;
        }
        Player inGame = p.ingame();
        if (inGame == null) {
            return;
        }
        if (Treasury.count(inGame.getInventory(), Treasury.currency(n)) < fee) {
            Msg.err(sender, "The filing fee is " + Treasury.money(n, fee) + "; carry it with you. It is refunded if you win.");
            return;
        }
        plugin.treasury().deposit(n, inGame, fee, "filing_fee", "Filing fee from " + inGame.getName(), "filefee:" + System.nanoTime(), moved -> {
            if (moved < fee) {
                Msg.err(sender, "The filing fee could not be taken (no treasury vault, or it is full).");
                return;
            }
            file.run();
        });
    }

    // ------------------------------------------------------------------ /case

    void caseCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor p = Actor.of(sender);
        Integer id = Msg.num(args, 1);
        if (id == null && !Set.of("file", "list", "templates").contains(sub) && GovernmentPlugin.isSubcommand("case", sub)) {
            whichCase(sender, p, sub);
            return;
        }
        switch (sub) {
            case "templates" -> {
                StringBuilder out = new StringBuilder("<gold>Filing templates</gold> <gray>/case motion <id> <TEMPLATE> [text]");
                TEMPLATES.forEach((k, v) -> out.append("\n<white>").append(k).append(JUDGE_ONLY.contains(k) ? " <gray>(judge)" : "").append("</white>"));
                Msg.send(sender, out.toString());
            }
            case "list" -> {
                Nation n = plugin.nations().pick(sender, Msg.arg(args, 1), "/case list");
                if (n == null) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_cases WHERE nation_id=? AND sealed=FALSE AND expunged=FALSE ORDER BY id DESC LIMIT 15", n.id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Court docket of " + esc(n.group) + "</gold>");
                    for (Map<String, Object> cs : rows) {
                        out.append("\n<click:run_command:'/case view ").append(Db.i(cs, "id")).append("'><aqua>#").append(Db.i(cs, "id")).append("</aqua> <white>").append(caption(n, cs)).append("</white></click> <gray>")
                            .append(Db.s(cs, "status")).append(Db.s(cs, "verdict") == null ? "" : ", " + Db.s(cs, "verdict"))
                            .append(Db.t(cs, "hearing_at") == null ? "" : ", hearing " + Msg.date(Db.t(cs, "hearing_at")));
                    }
                    Msg.send(sender, out.toString());
                });
            }
            case "file" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                UUID defendant = Msg.uuid(Msg.arg(args, 2));
                if (n == null || !plugin.nations().check(p, n, Perm.PROSECUTE)) {
                    return;
                }
                if (defendant == null || defendant.equals(p.getUniqueId())) {
                    Msg.usage(sender, "/case file <nation> <defendant> [incident #] [court]");
                    return;
                }
                // Optional incident number and court name, in either order.
                Integer incidentArg = null;
                String courtArg = null;
                for (int i = 3; i < Math.min(args.length, 5); i++) {
                    if (args[i].replace("#", "").matches("\\d+")) {
                        incidentArg = Integer.parseInt(args[i].replace("#", ""));
                    } else {
                        courtArg = args[i];
                    }
                }
                Court court = routeCourt(n, courtArg, "trial", 0);
                if (courtArg != null && court == null) {
                    Msg.err(sender, "No court " + courtArg + ". Courts: " + String.join(", ", courts(n).keySet()));
                    return;
                }
                Incidents.Report incident;
                if (incidentArg != null) {
                    incident = plugin.incidents().report(n, incidentArg, defendant);
                    if (incident == null) {
                        Msg.err(sender, "Incident #" + incidentArg + " is not a report of " + n.group + " involving " + Msg.name(defendant) + ". See /incident list " + n.group);
                        return;
                    }
                } else {
                    // Every case is about one incident. A case filed without one gets its own, so a later offence is a new incident.
                    incident = plugin.incidents().create(n, defendant, null, p.getUniqueId(), "case", System.currentTimeMillis(), "Case filed by " + p.getName());
                }
                Timestamp offense = new Timestamp(incident.occurred());
                int incidentId = incident.id();
                boolean bench = court != null && court.jury.equals("never") || (court == null || court.jury.equals("default")) && !n.flag("jury_trials");
                plugin.db().query(sender, c -> {
                    if (recentFilings(c, n.id, p.getUniqueId(), defendant) >= n.number("max_cases_per_target_per_week")) {
                        return -1;
                    }
                    int cid = Db.insert(c, "INSERT INTO gov_cases (nation_id, kind, defendant, prosecutor, status, bench, court, offense_at, incident_id) VALUES (?, 'trial', ?, ?, 'draft', ?, ?, ?, ?)",
                        n.id, defendant, p.getUniqueId(), bench, court == null ? null : court.name, offense, incidentId);
                    Db.log(c, n.id, "CASE_FILED", p.getUniqueId(), defendant, "Case #" + cid + " " + n.group + " v. " + Msg.name(defendant));
                    return cid;
                }, cid -> {
                    if (cid < 0) {
                        Msg.err(sender, "You have filed " + n.number("max_cases_per_target_per_week") + " cases against " + Msg.name(defendant) + " this week, the most allowed.");
                        return;
                    }
                    plugin.civic().courts.filed(n, defendant, p.getUniqueId(), cid);
                    plugin.db().exec(c -> {
                        for (Map<String, Object> e : Db.rows(c, "SELECT * FROM gov_log WHERE nation_id=? AND type='WARRANTLESS_ENTRY' AND subject=? AND at > NOW() - INTERVAL 7 DAY", n.id, defendant)) {
                            Db.insert(c, "INSERT INTO gov_case_filings (case_id, author, party, template, body) VALUES (?, ?, 'judge', 'NOTE', ?)", cid, new UUID(0, 0),
                                "COURT RECORD: " + Msg.date(Db.t(e, "at")) + " - " + Db.s(e, "details") + ". The defense may move to suppress (MOTION_TO_SUPPRESS).");
                        }
                    });
                    Msg.send(sender, "<green>Opened draft case #" + cid + " " + esc(n.group) + " v. " + esc(Msg.name(defendant)) + " (incident #" + incidentId + ").</green><gray>\n"
                        + "/case charge " + cid + " <code>   /case relief " + cid + " <text>   /case evidence " + cid + " <url> [description]\n"
                        + "/case offense " + cid + " <-2d | yyyy-MM-dd HH:mm>  (when it happened; default now)\nthen /case submit " + cid);
                });
            }
            case "charge", "uncharge" -> withCase(sender, id, (n, cs) -> charge(sender, p, n, cs, sub, Legislature.code(Msg.arg(args, 2)), args));
            case "offense" -> withCase(sender, id, (n, cs) -> {
                if (p == null || !p.getUniqueId().toString().equals(Db.s(cs, "prosecutor")) || !status(sender, cs, "draft")) {
                    Msg.err(sender, "The prosecutor sets the offence date on a draft: /case offense <id> <-2d | yyyy-MM-dd HH:mm>");
                    return;
                }
                String when = Msg.rest(args, 2);
                Timestamp at = when.startsWith("-") ? (Msg.duration(when.substring(1)) < 0 ? null : new Timestamp(System.currentTimeMillis() - Msg.duration(when.substring(1)) * 1000))
                    : parseWhen(when);
                if (at == null || at.getTime() > System.currentTimeMillis()) {
                    Msg.usage(sender, "/case offense <id> <-3h | -2d | yyyy-MM-dd HH:mm>  (in the past)");
                    return;
                }
                plugin.db().exec(c -> {
                    Db.update(c, "UPDATE gov_cases SET offense_at=? WHERE id=?", at, id);
                    Db.update(c, "DELETE FROM gov_case_charges WHERE case_id=?", id);
                });
                Msg.ok(sender, "Offence date set to " + Msg.date(at) + ". Charges were cleared; add them again so they can be checked against the law in force then.");
            });
            case "relief" -> withCase(sender, id, (n, cs) -> {
                String text = Msg.rest(args, 2);
                if (p == null || !p.getUniqueId().toString().equals(Db.s(cs, "prosecutor")) || !status(sender, cs, "draft") || text.isEmpty()) {
                    Msg.err(sender, "Only the prosecutor can set the prayer for relief on a draft: /case relief <id> <text>");
                    return;
                }
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_cases SET relief=? WHERE id=?", text, id));
                Msg.ok(sender, "Prayer for relief set.");
            });
            case "evidence" -> withCase(sender, id, (n, cs) -> {
                String url = Msg.arg(args, 2);
                String party = p == null ? null : party(cs, p.getUniqueId());
                if (party == null || url == null || !url.matches("https?://\\S{3,500}")) {
                    Msg.err(sender, "Parties can attach evidence links: /case evidence <id> <https://...> [description]");
                    return;
                }
                String desc = Msg.rest(args, 3);
                plugin.db().exec(c -> Db.insert(c, "INSERT INTO gov_case_evidence (case_id, submitter, url, description) VALUES (?, ?, ?, ?)",
                    id, p.getUniqueId(), url, desc.isEmpty() ? null : desc));
                notifyParties(n, cs, esc(p.getName()) + " (" + party + ") submitted evidence: <click:open_url:'" + esc(url) + "'><aqua><u>" + esc(url) + "</u></aqua></click>", false);
            });
            case "submit" -> withCase(sender, id, (n, cs) -> {
                if (p == null || !p.getUniqueId().toString().equals(Db.s(cs, "prosecutor"))) {
                    Msg.err(sender, "Only the prosecutor who opened the case can submit it.");
                    return;
                }
                if (!status(sender, cs, "draft")) {
                    return;
                }
                if (Db.s(cs, "relief") == null) {
                    Msg.err(sender, "Add a prayer for relief first.");
                    return;
                }
                if (n.number("limitation_days")>0 && Db.t(cs,"offense_at")!=null &&
                    System.currentTimeMillis()-Db.t(cs,"offense_at").getTime()>n.number("limitation_days")*Civic.DAY) {
                    Msg.err(sender,"Statute of limitations expired."); return;
                }
                plugin.db().query(sender, c -> {
                    int total = Db.count(c,"SELECT COUNT(*) FROM gov_case_charges WHERE case_id=?",id);
                    if (total==0) return 0;
                    return Db.transaction(c, t -> {
                        if (Db.update(t,"UPDATE gov_cases SET status='filed',submitted_at=CURRENT_TIMESTAMP WHERE id=? AND status='draft'",id)!=1) return -1;
                        Verdicts.seat(t, n, id, Db.b(Db.row(t,"SELECT bench FROM gov_cases WHERE id=?",id),"bench"));
                        return total;
                    });
                }, charges -> {
                    if (charges<0) { Msg.err(sender,"This draft is no longer open."); return; }
                    if (charges == 0) {
                        Msg.err(sender, "Add at least one charge first.");
                        return;
                    }
                    plugin.civic().courts.submitted(n,id);
                    autoAssign(n,id);
                    plugin.counsel().onSubmitted(n, id);
                    caseLog(n, p.getUniqueId(), cs, "CASE_SUBMITTED", charges + " charges");
                    for (UUID judge : plugin.nations().holdersOf(n, Perm.JUDGE)) {
                        plugin.notices().player(judge, n, "Case #" + id + " " + caption(n, cs) + " awaits a judge: /case take " + id, false);
                    }
                    plugin.notices().player(Db.u(cs, "defendant"), n, "<red>You have been charged in case #" + id + ".</red> See /case view " + id
                        + ". Retain counsel with /case counsel " + id + " <lawyer>", true);
                    Msg.ok(sender, "Case #" + id + " submitted to the court.");
                });
            });
            case "recuse" -> withCase(sender, id, (n, cs) -> {
                if (p == null || !"judge".equals(party(cs, p.getUniqueId())) || !status(sender, cs, "assigned", "in_session")) {
                    Msg.err(sender, "Only the presiding judge can recuse before verdict.");
                    return;
                }
                String reason = Msg.rest(args, 2);
                if (reason.isBlank() || reason.length() > 400) {
                    Msg.usage(sender, "/case recuse <id> <reason up to 400 characters>");
                    return;
                }
                plugin.db().query(sender, c -> {
                    int changed = Db.update(c, "UPDATE gov_cases SET recusals=CONCAT_WS(',',recusals,judge), judge=NULL, status='filed', hearing_at=NULL, reminded=FALSE WHERE id=? AND judge=? AND status IN ('assigned','in_session')", id, p.getUniqueId());
                    if (changed > 0) {
                        Verdicts.clearVotes(c, id);
                        Db.insert(c, "INSERT INTO gov_case_filings(case_id,author,party,template,body) VALUES (?,?,'judge','RECUSAL',?)", id, p.getUniqueId(), reason);
                        Db.log(c, n.id, "RECUSAL", p.getUniqueId(), null, "Judge recused in case #" + id);
                    }
                    return changed;
                }, changed -> {
                    if (changed == 0) { Msg.err(sender, "Case changed. Reload it."); return; }
                    notifyParties(n, cs, "Judge " + esc(p.getName()) + " recused. The hearing is cancelled. The verdict deadline is unchanged.", true);
                    if (n.setting("case_assignment").equals("random")) autoAssign(n, id);
                    else for (UUID u : plugin.nations().holdersOf(n, "appeal".equals(cs.get("kind")) ? Perm.APPEALS_JUDGE : Perm.JUDGE)) {
                        if (canPreside(n, cs, u)) plugin.notices().player(u, n, "Case #" + id + " needs a replacement judge.", true);
                    }
                });
            });
            case "take" -> withCase(sender, id, (n, cs) -> {
                if (p == null || !status(sender, cs, "filed")) {
                    return;
                }
                if (n.setting("case_assignment").equals("random")) {
                    Msg.err(sender, n.group + " assigns judges at random; cases cannot be picked.");
                    return;
                }
                String problem = presideProblem(n, cs, p.getUniqueId());
                if (problem != null) {
                    Msg.err(sender, problem);
                    return;
                }
                assignJudge(n,cs,p.getUniqueId(),sender);
            });
            case "venue" -> withCase(sender, id, (n, cs) -> {
                String venue = Msg.arg(args, 2) == null ? "" : args[2].toLowerCase();
                if (p == null || !"judge".equals(party(cs, p.getUniqueId())) || !Set.of("ingame", "web").contains(venue)) {
                    Msg.err(sender, "The presiding judge sets the venue: /case venue <id> ingame|web");
                    return;
                }
                plugin.db().query(sender, c -> Db.update(c, "UPDATE gov_cases SET venue=? WHERE id=?", venue, id), done -> {
                    notifyParties(n, cs, "The trial will be held <white>" + (venue.equals("web") ? "on the website" : "in game, in person") + "</white>.", true);
                    guide(sender, n, id);
                });
            });
            case "schedule" -> withCase(sender, id, (n, cs) -> {
                if (p == null || !"judge".equals(party(cs, p.getUniqueId())) || !status(sender, cs, "assigned")) {
                    Msg.err(sender, "The presiding judge schedules hearings: /case schedule <id> <+2h | yyyy-MM-dd HH:mm>");
                    return;
                }
                Timestamp when = parseWhen(Msg.rest(args, 2));
                if (when == null || when.getTime() < System.currentTimeMillis()) {
                    Msg.usage(sender, "/case schedule <id> <+90m | +2h | +1d | yyyy-MM-dd HH:mm>  (server time)");
                    return;
                }
                boolean reschedule = cs.get("hearing_at") != null;
                if (reschedule && Db.i(cs, "reschedules") >= n.number("max_reschedules")) {
                    Msg.err(sender, "This hearing has been rescheduled " + Db.i(cs, "reschedules") + " times, the most " + n.group + " allows.");
                    return;
                }
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_cases SET hearing_at=?, reminded=FALSE, reschedules=reschedules+? WHERE id=?", when, reschedule ? 1 : 0, id));
                caseLog(n, p.getUniqueId(), cs, "SCHEDULED", Msg.date(when));
                notifyParties(n, cs, "<yellow>Hearing scheduled for " + Msg.date(when) + "</yellow> ("
                    + ("web".equals(Db.s(cs, "venue")) ? "on the website" : "in person, before Judge " + esc(p.getName())) + ").", true);
            });
            case "counsel" -> withCase(sender, id, (n, cs) -> {
                String who = Msg.arg(args, 2);
                if (p == null || !p.getUniqueId().toString().equals(Db.s(cs, "defendant")) || who == null) {
                    Msg.err(sender, "The defendant chooses counsel: /case counsel <id> <player|self>");
                    return;
                }
                UUID lawyer = who.equalsIgnoreCase("self") ? null : Msg.uuid(who);
                if (lawyer == null && !who.equalsIgnoreCase("self")) {
                    Msg.err(sender, "Unknown player " + who + ".");
                    return;
                }
                if (lawyer == null && !n.flag("allow_pro_se")) {
                    Msg.err(sender, n.group + " requires defendants to have counsel.");
                    return;
                }
                if (lawyer != null && n.flag("defense_needs_bar") && !plugin.nations().has(n, lawyer, Perm.DEFEND)) {
                    Msg.err(sender, who + " is not admitted to the bar (needs DEFEND). Lawyers: " + plugin.nations().rolesWith(n, Perm.DEFEND));
                    return;
                }
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_cases SET counsel=?, public_defender=FALSE WHERE id=?", lawyer, id));
                cs.put("counsel", lawyer == null ? null : lawyer.toString());
                notifyParties(n, cs, lawyer == null ? "The defendant will represent themself." : "<white>" + esc(who) + "</white> now represents the defendant.", lawyer != null);
            });
            case "defender" -> withCase(sender, id, (n, cs) -> plugin.counsel().request(sender, p, n, cs));
            case "motion" -> withCase(sender, id, (n, cs) -> motion(sender, p, n, cs, args));
            case "rule" -> withCase(sender, id, (n, cs) -> rule(sender, p, n, cs, args));
            case "thread" -> withCase(sender, id, (n, cs) -> {
                if (!canRead(n, cs, sender)) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM (SELECT * FROM gov_case_filings WHERE case_id=? ORDER BY id DESC LIMIT 10) t ORDER BY id", id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Case #" + id + " docket thread</gold>");
                    for (Map<String, Object> f : rows) {
                        out.append("\n<gray>[").append(Db.i(f, "id")).append("] ").append(Msg.date(Db.t(f, "created"))).append(" ")
                            .append(esc(Msg.name(Db.s(f, "author")))).append(" (").append(Db.s(f, "party")).append(") <yellow>")
                            .append(Db.s(f, "template")).append("</yellow>").append(Db.s(f, "ruling") == null ? "" : " <aqua>" + Db.s(f, "ruling").toUpperCase() + "</aqua>")
                            .append("\n<white>").append(esc(Db.s(f, "body")));
                    }
                    Msg.send(sender, out.toString());
                });
            });
            case "view" -> withCase(sender, id, (n, cs) -> view(sender, n, cs));
            case "jury" -> withCase(sender, id, (n, cs) -> callJury(sender, p, n, cs));
            case "serve" -> withCase(sender, id, (n, cs) -> {
                String answer = Msg.arg(args, 2) == null ? "" : args[2].toLowerCase();
                if (p == null || !Set.of("accept", "decline").contains(answer)) {
                    Msg.usage(sender, "/case serve <id> accept|decline");
                    return;
                }
                plugin.db().query(sender, c -> Db.update(c, "UPDATE gov_case_jurors SET status=? WHERE case_id=? AND player=? AND status='invited'",
                    answer.equals("accept") ? "sworn" : "declined", id, p.getUniqueId()), changed -> {
                    if (changed == 0) {
                        Msg.err(sender, "You have no pending jury summons for case #" + id + ".");
                        return;
                    }
                    notifyParties(n, cs, esc(p.getName()) + (answer.equals("accept") ? " was sworn in as a juror." : " declined jury duty."), false);
                });
            });
            case "strike" -> withCase(sender, id, (n, cs) -> strike(sender, p, n, cs, Msg.uuid(Msg.arg(args, 2))));
            case "bail" -> withCase(sender, id, (n, cs) -> {
                Integer amount = Msg.num(args, 2);
                if (p == null || !"judge".equals(party(cs, p.getUniqueId())) || amount == null || amount < 0 || civil(cs)) {
                    Msg.err(sender, "The presiding judge sets bail in criminal cases: /case bail <id> <amount>");
                    return;
                }
                Prisons.Confinement conf = plugin.prisons().confinementOf(Db.u(cs, "defendant"));
                if (!n.flag("bail_enabled") || amount > n.number("bail_max")) {
                    Msg.err(sender, !n.flag("bail_enabled") ? n.group + " does not allow bail." : "Bail is capped at " + Treasury.money(n, n.number("bail_max")) + ".");
                    return;
                }
                if (conf == null || conf.nationId != n.id || !java.util.Objects.equals(conf.caseId,id) || !conf.kind.equals("detention")) {
                    Msg.err(sender, "The defendant is not being held pending trial.");
                    return;
                }
                plugin.db().query(sender, c -> Db.count(c, "SELECT COUNT(*) FROM gov_case_charges WHERE case_id=? AND bailable=FALSE", id), noBail -> {
                    if (noBail > 0) {
                        Msg.err(sender, "One of the charges is not bailable under the law.");
                        return;
                    }
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_cases SET bail_amount=? WHERE id=?", amount, id));
                caseLog(n, p.getUniqueId(), cs, "BAIL_SET", Treasury.money(n, amount));
                notifyParties(n, cs, "Bail is set at <white>" + Treasury.money(n, amount) + "</white>. The defendant may post it in game with /bail pay " + id, true);
                });
            });
            case "dismiss" -> withCase(sender, id, (n, cs) -> {
                if (p == null || !"judge".equals(party(cs, p.getUniqueId())) || !status(sender, cs, "filed", "assigned", "in_session")) {
                    Msg.err(sender, "The presiding judge can dismiss a case before its verdict: /case dismiss <id> [prejudice|frivolous] [reason]");
                    return;
                }
                String kind = Msg.arg(args, 2) == null ? "" : args[2].toLowerCase();
                String type = kind.equals("prejudice") || kind.equals("frivolous") ? kind : null;
                String reason = Msg.rest(args, type == null ? 2 : 3);
                plugin.db().query(sender, c -> Db.transaction(c, t -> {
                    if (Db.update(t, "UPDATE gov_cases SET dismissal=? WHERE id=? AND status IN ('filed','assigned','in_session')", type == null ? "plain" : type, id) != 1) {
                        return null;
                    }
                    return Verdicts.drop(t, id, "dismissed");
                }), outcome -> {
                if (outcome == null) {
                    Msg.err(sender, "Case #" + id + " has already ended.");
                    return;
                }
                if (outcome.equals("guilty")) {
                    caseLog(n, p.getUniqueId(), cs, "DISMISSED", "undecided charges" + (reason.isEmpty() ? "" : ": " + reason));
                    notifyParties(n, cs, "<yellow>The Court dismisses the undecided charges in case #" + id + ".</yellow> The guilty verdicts stand and await a sentence.", true);
                    return;
                }
                conclude(id, "case dismissed");
                if ("frivolous".equals(type) && civil(cs) && n.number("frivolous_costs") > 0) {
                    plugin.treasury().charge(n, id, Db.u(cs, "prosecutor"), n.number("frivolous_costs"), Db.u(cs, "defendant"), "costs", "costs:" + id);
                }
                caseLog(n, p.getUniqueId(), cs, "DISMISSED", (type == null ? "" : type + ": ") + (reason.isEmpty() ? "dismissed by the court" : reason));
                notifyParties(n, cs, "<yellow>The Court DISMISSES case #" + id + (type == null ? "" : " " + type.toUpperCase().replace("PREJUDICE", "WITH PREJUDICE").replace("FRIVOLOUS", "AS FRIVOLOUS")) + "</yellow>"
                    + (reason.isEmpty() ? "." : ": " + esc(reason)) + ("frivolous".equals(type) && civil(cs) ? " The plaintiff owes the defendant " + Treasury.money(n, n.number("frivolous_costs")) + " in costs." : ""), true);
                });
            });
            case "forfeit" -> withCase(sender, id, (n, cs) -> {
                if (p == null || !"judge".equals(party(cs, p.getUniqueId()))) {
                    Msg.err(sender, "Only the presiding judge can forfeit bail.");
                    return;
                }
                plugin.treasury().forfeitBail(id);
                issueWarrant(n, Db.u(cs, "defendant"), p.getUniqueId(), "Failure to appear in case #" + id);
                caseLog(n, p.getUniqueId(), cs, "FAILURE_TO_APPEAR", "bail forfeited, warrant issued");
            });
            case "convene", "start" -> withCase(sender, id, (n, cs) -> convene(sender, p, n, cs));
            case "adjourn", "end" -> withCase(sender, id, (n, cs) -> {
                if (p == null || !"judge".equals(party(cs, p.getUniqueId()))) {
                    Msg.err(sender, "The presiding judge ends the court day: /case end <id> [when it goes on, such as +1d]");
                    return;
                }
                if (!status(sender, cs, "in_session", "verdict") || ("verdict".equals(Db.s(cs, "status")) && plugin.courtroom().of(id) == null)) {
                    return;
                }
                String when = Msg.rest(args, 2);
                Timestamp next = parseWhen(when);
                if (!when.isBlank() && (next == null || next.getTime() < System.currentTimeMillis())) {
                    Msg.usage(sender, "/case end <id> [+90m | +2h | +1d | yyyy-MM-dd HH:mm]  (server time)");
                    return;
                }
                adjourn(n, id, next, sender, "adjourned by Judge " + p.getName());
            });
            case "floor" -> withCase(sender, id, (n, cs) -> {
                Courtroom.Sitting s = plugin.courtroom().of(id);
                UUID who = Msg.uuid(Msg.arg(args, 2));
                if (p == null || !"judge".equals(party(cs, p.getUniqueId())) || s == null || who == null || s.parties.containsKey(who)) {
                    Msg.err(sender, s == null ? "Start a court day in game first: /case start " + id : who != null && s.parties.containsKey(who) ? Msg.name(who) + " has a part in the trial and can already speak."
                        : "The presiding judge lets someone speak, or takes it back: /case floor <id> <player>");
                    return;
                }
                boolean given = s.floor.add(who) || !s.floor.remove(who);
                notifyParties(n, cs, given ? "<white>" + esc(Msg.name(who)) + "</white> has the floor." : esc(Msg.name(who)) + " no longer has the floor.", false);
                plugin.notices().player(who, n, given ? "You may speak in case #" + id + "." : "You may no longer speak in case #" + id + ".", false);
            });
            case "transcript" -> withCase(sender, id, (n, cs) -> {
                if (!canRead(n, cs, sender)) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM (SELECT * FROM gov_transcripts WHERE case_id=? ORDER BY spoken DESC, id DESC LIMIT 20) t ORDER BY spoken, id", id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Case #" + id + ": what was said last in court</gold>" + (rows.isEmpty() ? "\n<gray>Nothing has been recorded." : ""));
                    rows.forEach(l -> out.append("\n<gray>").append(esc(Db.s(l, "part"))).append(l.get("speaker") == null ? "" : " <white>" + esc(Msg.name(Db.s(l, "speaker"))) + "</white>").append(": <white>").append(esc(Db.s(l, "line"))).append("</white>"));
                    Msg.send(sender, out.toString());
                });
            });
            case "vote" -> withCase(sender, id, (n, cs) -> {
                Map<String, String> votes = Verdicts.parse(args, 2, civil(cs) ? "liable" : "guilty");
                if (p == null || !status(sender, cs, "in_session") || votes == null || votes.isEmpty() || (civil(cs) && !votes.containsKey("*"))) {
                    Msg.usage(sender, civil(cs) ? "/case vote <id> liable|not_liable   (sworn jurors, during session)"
                        : "/case vote <id> guilty|not_guilty   (every charge)", civil(cs) ? "" : "/case vote <id> <charge> guilty|not_guilty   (one charge, such as 2.1)");
                    return;
                }
                boolean[] everyone = {false};
                plugin.db().query(sender, c -> Db.transaction(c, t -> {
                    if (Db.count(t, "SELECT COUNT(*) FROM gov_case_jurors WHERE case_id=? AND player=? AND status='sworn'", id, p.getUniqueId()) == 0) {
                        return "!You are not a sworn juror on case #" + id + ".";
                    }
                    if (civil(cs)) {
                        Db.update(t, "UPDATE gov_case_jurors SET vote=? WHERE case_id=? AND player=?", votes.get("*"), id, p.getUniqueId());
                        return "Your vote is recorded.";
                    }
                    List<Map<String, Object>> before = Verdicts.open(t, id, "jury");
                    for (String code : votes.keySet()) {
                        if (!code.equals("*") && before.stream().noneMatch(ch -> code.equals(Db.s(ch, "code")))) {
                            return "!The jury does not decide §" + code + " in this case. It decides " + codes(before) + ".";
                        }
                    }
                    for (Map<String, Object> ch : before) {
                        String vote = votes.getOrDefault(Db.s(ch, "code"), votes.get("*"));
                        if (vote != null) {
                            Db.update(t, "REPLACE INTO gov_case_votes (case_id, player, code, vote) VALUES (?, ?, ?, ?)", id, p.getUniqueId(), Db.s(ch, "code"), vote);
                        }
                    }
                    Set<String> voted = new HashSet<>();
                    Db.rows(t, "SELECT code FROM gov_case_votes WHERE case_id=? AND player=?", id, p.getUniqueId()).forEach(v -> voted.add(Db.s(v, "code")));
                    List<Map<String, Object>> left = before.stream().filter(ch -> !voted.contains(Db.s(ch, "code"))).toList();
                    int due = before.size() * Db.count(t, "SELECT COUNT(*) FROM gov_case_jurors WHERE case_id=? AND status='sworn'", id);
                    int cast = Db.count(t, "SELECT COUNT(*) FROM gov_case_votes v JOIN gov_case_jurors j ON j.case_id=v.case_id AND j.player=v.player AND j.status='sworn'"
                        + " JOIN gov_case_charges ch ON ch.case_id=v.case_id AND ch.code=v.code AND ch.verdict IS NULL AND ch.decider='jury' WHERE v.case_id=?", id);
                    everyone[0] = due > 0 && cast >= due;
                    return "Your vote is recorded." + (left.isEmpty() ? "" : " You still have to vote on " + codes(left) + ".");
                }), said -> {
                    if (said.startsWith("!")) {
                        Msg.err(sender, said.substring(1));
                    } else {
                        Msg.ok(sender, said + " The judge reads the verdict once every juror has voted.");
                        if (everyone[0] && Db.u(cs, "judge") != null) {
                            plugin.notices().player(Db.u(cs, "judge"), n, "Every juror in case #" + id + " has voted. Read the verdict with " + click("/case verdict " + id, "/case verdict " + id), true);
                        }
                    }
                });
            });
            case "verdict" -> withCase(sender, id, (n, cs) -> verdict(sender, p, n, cs, args));
            case "sentence" -> withCase(sender, id, (n, cs) -> sentence(sender, p, n, cs, args));
            case "judgment" -> withCase(sender, id, (n, cs) -> {
                Integer damages = Msg.num(args, 2);
                if (p == null || !civil(cs) || !"judge".equals(party(cs, p.getUniqueId())) || !status(sender, cs, "verdict") || damages == null || damages < 0) {
                    Msg.err(sender, "After a liable verdict the judge awards damages: /case judgment <id> <amount>");
                    return;
                }
                int cap = Math.min(Db.i(cs, "damages_requested"), n.number("civil_max_damages"));
                if (damages > cap) {
                    Msg.err(sender, "Damages cannot exceed " + Treasury.money(n, cap) + " (the claim or the nation's cap).");
                    return;
                }
                plugin.db().query(sender, c -> Db.update(c, "UPDATE gov_cases SET damages=?, status='judgment' WHERE id=? AND status='verdict'", damages, id), changed -> {
                    if (changed != 1) {
                        Msg.err(sender, "Judgment has already been entered in case #" + id + ".");
                        return;
                    }
                    if (damages > 0) {
                        plugin.civic().courts.award(n, cs, damages);
                    }
                    caseLog(n, p.getUniqueId(), cs, "JUDGMENT", Treasury.money(n, damages) + " to " + Msg.name(Db.s(cs, "prosecutor")));
                    notifyParties(n, cs, "Judgment: <white>" + esc(Msg.name(Db.s(cs, "defendant"))) + "</white> must pay <white>" + Treasury.money(n, damages)
                        + "</white> to " + esc(Msg.name(Db.s(cs, "prosecutor"))) + ".", true);
                });
            });
            case "override" -> withCase(sender, id, (n, cs) -> {
                String decision = Msg.arg(args, 2) == null ? "" : args[2].toLowerCase();
                if (!plugin.nations().check(p, n, Perm.OVERRIDE)) {
                    return;
                }
                if (!Set.of("guilty", "acquit", "dismiss").contains(decision)) {
                    Msg.usage(sender, "/case override <id> guilty|acquit|dismiss");
                    return;
                }
                String yes = civil(cs) ? "liable" : "guilty";
                switch (decision) {
                    case "guilty" -> plugin.db().exec(c -> {
                        Db.update(c, "UPDATE gov_cases SET verdict=?, verdict_at=CURRENT_TIMESTAMP, status='verdict' WHERE id=?", yes, id);
                        Verdicts.decree(c, id, "guilty");
                    });
                    case "acquit" -> {
                        plugin.db().exec(c -> {
                            Db.update(c, "UPDATE gov_cases SET verdict=?, verdict_at=CURRENT_TIMESTAMP, status='closed' WHERE id=?", "not_" + yes, id);
                            Verdicts.decree(c, id, "not_guilty");
                        });
                        conclude(id, "acquitted by decree");
                    }
                    default -> {
                        setStatus(id, "dismissed");
                        plugin.db().exec(c -> Verdicts.decree(c, id, "dismissed"));
                        conclude(id, "dismissed by decree");
                    }
                }
                caseLog(n, p.getUniqueId(), cs, "DECREE", decision + " by " + p.getName());
                notifyParties(n, cs, "<light_purple>By decree of " + esc(p.getName()) + ", the case is " + decision.toUpperCase() + ".", true);
            });
            case "pardon" -> withCase(sender, id, (n, cs) -> {
                if (!plugin.nations().check(p, n, Perm.PARDON) || civil(cs) || !status(sender, cs, "verdict", "sentenced")) {
                    return;
                }
                setStatus(id, "pardoned");
                conclude(id, "pardoned by " + p.getName());
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_fines SET status='waived' WHERE case_id=? AND kind='fine' AND status IN ('unpaid','overdue')", id));
                caseLog(n, p.getUniqueId(), cs, "PARDON", "Pardoned by " + p.getName());
                plugin.announce(n, "<white>" + esc(Msg.name(Db.s(cs, "defendant"))) + "</white> was pardoned by " + esc(p.getName()) + " (case #" + id + ").");
            });
            case "withdraw" -> withCase(sender, id, (n, cs) -> {
                if (p == null || !p.getUniqueId().toString().equals(Db.s(cs, "prosecutor"))) {
                    Msg.err(sender, "Only the side that brought the case can withdraw it.");
                    return;
                }
                if (!status(sender, cs, "draft", "filed", "assigned")) {
                    return;
                }
                if (!civil(cs) && !"draft".equals(cs.get("status"))) {
                    Msg.err(sender, "After submission ask the judge for dismissal with /case motion " + id + " MOTION_TO_DISMISS <reason>.");
                    return;
                }
                setStatus(id, "dismissed");
                conclude(id, "charges withdrawn");
                caseLog(n, p.getUniqueId(), cs, "WITHDRAWN", civil(cs) ? "Suit withdrawn" : "Nolle prosequi");
                notifyParties(n, cs, civil(cs) ? "The plaintiff has withdrawn the suit." : "The prosecution has withdrawn the charges (nolle prosequi).", true);
            });
            case "appeal" -> withCase(sender, id, (n, cs) -> appeal(sender, p, n, cs, Msg.rest(args, 2)));
            case "ruling" -> withCase(sender, id, (n, cs) -> appealRuling(sender, p, n, cs, Msg.arg(args, 2)));
            default -> Msg.usage(sender,
                "Prosecutor: /case file <nation> <defendant> [incident #] [court], charge|uncharge <id> <code>, relief <id> <text>, submit <id>, withdraw <id>",
                "Civil: /suit file <nation> <defendant> <damages> <claim>",
                "Parties: /case evidence <id> <url> [desc], motion <id> <TEMPLATE> [text] (see /case templates), strike <id> <juror>",
                "Judge: /case take|recuse|venue|schedule|jury|bail|forfeit <id> ..., start <id>, floor <id> <player>, end <id> [+1d], dismiss <id> [prejudice|frivolous] [reason], rule <id> <filing> <ruling> [note], verdict <id> [verdict],",
                "       sentence <id> <time|0> <active|any> <cell|none> [fine], judgment <id> <damages>",
                "Defendant: /case counsel <id> <lawyer|self>, defender <id> (public defender), appeal <id> <grounds>   Jurors: /case serve <id> accept|decline, vote <id> <verdict>",
                "Sovereign: /case override <id> guilty|acquit|dismiss, pardon <id>   Appeals judge: /case ruling <appeal> affirm|reverse|remand",
                "Read: /case list <nation>, view <id>, thread <id>");
        }
    }

    private String caption(Nation n, Map<String, Object> cs) {
        String defendant = esc(Msg.name(Db.s(cs, "defendant")));
        return switch (Db.s(cs, "kind")) {
            case "civil" -> esc(Msg.name(Db.s(cs, "prosecutor"))) + " v. " + defendant;
            case "appeal" -> "Appeal of #" + Db.i(cs, "parent_id") + " (" + defendant + ")";
            default -> esc(n.group) + " v. " + defendant;
        };
    }

    private static Timestamp parseWhen(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        if (text.startsWith("+")) {
            long seconds = Msg.duration(text.substring(1));
            return seconds < 0 ? null : new Timestamp(System.currentTimeMillis() + seconds * 1000);
        }
        try {
            synchronized (WHEN) {
                return new Timestamp(WHEN.parse(text).getTime());
            }
        } catch (ParseException e) {
            return null;
        }
    }

    private void charge(CommandSender sender, Actor p, Nation n, Map<String, Object> cs, String sub, String code, String[] args) {
        int id = Db.i(cs, "id");
        if (p == null || civil(cs) || !p.getUniqueId().toString().equals(Db.s(cs, "prosecutor")) || !status(sender, cs, "draft") || code == null) {
            Msg.err(sender, "Only the prosecutor can change charges on a draft criminal case: /case " + sub + " <id> <code>"
                + (sub.equals("charge") ? " [prison] [fine]" : ""));
            return;
        }
        Integer days = Msg.num(args, 3);
        Integer fine = Msg.num(args, 4);
        if (sub.equals("charge") && ((args.length > 3 && days == null) || (args.length > 4 && fine == null))) {
            Msg.usage(sender, "/case charge <id> <code> [prison] [fine]", "The penalty you ask for on this charge, as numbers within what its law allows, e.g. /case charge " + id + " " + code + " 5 20");
            return;
        }
        plugin.db().query(sender, c -> {
            Map<String, Object> s = Db.row(c, "SELECT * FROM gov_sections WHERE nation_id=? AND code=? AND status='active'", n.id, code);
            if (s == null) {
                return "§" + code + " is not in force in " + n.group + ". See /law code " + n.group;
            }
            if (sub.equals("uncharge")) {
                Db.update(c, "DELETE FROM gov_case_charges WHERE case_id=? AND code=?", id, code);
                return "-" + Legislature.label(s);
            }
            if (!Db.b(s, "offence")) {
                return "§" + code + " is a rule without a penalty, not an offence, so nobody can be charged under it.";
            }
            if (n.number("limitation_days") > 0 && Db.t(cs,"offense_at") != null
                    && System.currentTimeMillis()-Db.t(cs,"offense_at").getTime() > n.number("limitation_days")*Civic.DAY)
                return "Statute of limitations expired.";
            if (n.flag("ex_post_facto_protection") && cs.get("offense_at") != null) {
                Map<String, Object> bill = Db.row(c, "SELECT decided FROM gov_bills WHERE id=?", Db.i(s, "bill_id"));
                Timestamp enacted = bill == null ? null : Db.t(bill, "decided");
                if (enacted != null && enacted.after(Db.t(cs, "offense_at"))) {
                    return "Ex post facto: §" + code + " was enacted " + Msg.date(enacted) + ", after the offence (" + Msg.date(Db.t(cs, "offense_at")) + ").";
                }
            }
            String barred = jeopardy(c, n, Db.s(cs, "defendant"), cs.get("incident_id"), code, id);
            if (barred != null) {
                return barred;
            }
            String range = askError(s, days, fine, n.setting("penalty_unit").replace("mc_days", "MC days"));
            if (range == null && fine != null && fine > 0 && !n.flag("fines_enabled")) {
                range = n.group + " does not allow fines.";
            }
            if (range != null) {
                return range;
            }
            // Charging the same offence again only changes the penalty asked for.
            Db.update(c, "INSERT INTO gov_case_charges (case_id, section_id, code, label, min_days, max_days, min_fine, max_fine, jury, convict_percent, bailable, suspendable, sought_days, sought_fine)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE sought_days=VALUES(sought_days), sought_fine=VALUES(sought_fine)",
                id, Db.i(s, "id"), code, Legislature.label(s), Db.i(s, "min_days"), Db.i(s, "max_days"), Db.i(s, "min_fine"), Db.i(s, "max_fine"),
                Db.s(s, "jury"), s.get("convict_percent"), Db.b(s, "bailable"), Db.b(s, "suspendable"), days, fine);
            return "+" + Legislature.label(s) + (days == null ? "" : ", asking for " + sought(n, asked(days, fine)));
        }, result -> {
            if (result.startsWith("+") || result.startsWith("-")) {
                Msg.ok(sender, (result.startsWith("+") ? "Charged " : "Dropped ") + result.substring(1));
            } else {
                Msg.err(sender, result);
            }
        });
    }

    /**
     * Whether charging a section would try someone twice for the same incident: a verdict on that section for that
     * incident (double jeopardy, if the constitution has it), or a dismissal with prejudice. A separate incident under
     * the same section is a separate offence. Returns the reason, or null.
     */
    static String jeopardy(Connection c, Nation n, String defendant, Object incident, String code, int caseId) throws SQLException {
        if (incident == null) {
            return null;
        }
        Map<String, Object> barred = Db.row(c, """
            SELECT cs.id FROM gov_cases cs JOIN gov_case_charges ch ON ch.case_id = cs.id
            WHERE cs.nation_id=? AND cs.defendant=? AND cs.incident_id=? AND ch.code=? AND cs.id<>? AND cs.dismissal='prejudice' LIMIT 1""",
            n.id, defendant, incident, code, caseId);
        if (barred != null) {
            return "Case #" + Db.i(barred, "id") + " on §" + code + " for incident #" + incident + " was dismissed with prejudice; it cannot be brought again.";
        }
        if (!n.flag("double_jeopardy")) {
            return null;
        }
        Map<String, Object> prior = Db.row(c, """
            SELECT cs.id, ch.verdict FROM gov_cases cs JOIN gov_case_charges ch ON ch.case_id = cs.id
            WHERE cs.nation_id=? AND cs.defendant=? AND cs.incident_id=? AND ch.code=? AND cs.id<>? AND cs.kind='trial'
              AND ch.verdict IN ('guilty','not_guilty') LIMIT 1""", n.id, defendant, incident, code, caseId);
        return prior == null ? null : "Double jeopardy: " + Msg.name(defendant) + " was already tried for §" + code + " over incident #" + incident
            + " in case #" + Db.i(prior, "id") + " (" + Db.s(prior, "verdict") + "). A separate incident needs its own report.";
    }

    private void view(CommandSender sender, Nation n, Map<String, Object> cs) {
        if (!canRead(n, cs, sender)) {
            return;
        }
        int id = Db.i(cs, "id");
        plugin.db().query(sender, c -> List.of(
            Db.rows(c, "SELECT * FROM gov_case_charges WHERE case_id=?", id),
            Db.rows(c, "SELECT * FROM gov_case_evidence WHERE case_id=? ORDER BY id", id),
            Db.rows(c, "SELECT * FROM gov_case_jurors WHERE case_id=?", id)), lists -> {
            boolean civ = civil(cs);
            StringBuilder out = new StringBuilder("<gold>Case #" + id + ": " + caption(n, cs) + "</gold> <gray>(" + Db.s(cs, "kind") + ")");
            out.append("\n<gray>Status: <white>").append(Db.s(cs, "status")).append(Db.s(cs, "verdict") == null ? "" : " (" + Db.s(cs, "verdict") + ")")
                .append("</white>  Venue: <white>").append(Db.s(cs, "venue") == null ? "undecided" : Db.s(cs, "venue"))
                .append("</white>  Trial: <white>").append(jury(cs) ? "jury" : "judge").append("</white>")
                .append(Db.t(cs, "hearing_at") == null ? "" : "  Hearing: <white>" + Msg.date(Db.t(cs, "hearing_at")) + "</white>");
            out.append("\n<gray>Judge: <white>").append(esc(Msg.name(Db.s(cs, "judge")))).append("</white>  ").append(civ ? "Plaintiff" : "Prosecutor")
                .append(": <white>").append(esc(Msg.name(Db.s(cs, "prosecutor")))).append("</white>  Counsel: <white>")
                .append(Db.s(cs, "counsel") == null ? "self" : esc(Msg.name(Db.s(cs, "counsel"))) + (Db.b(cs, "public_defender") ? " (public defender)" : "")).append("</white>")
                .append(cs.get("incident_id") == null ? "" : "  Incident: <white>#" + Db.i(cs, "incident_id") + "</white>")
                .append(Db.s(cs, "court") == null ? "" : "  Court: <white>" + esc(Db.s(cs, "court")) + "</white>");
            if (civ) {
                out.append("\n<gray>Damages claimed: <white>").append(Treasury.money(n, Db.i(cs, "damages_requested"))).append("</white>")
                    .append(cs.get("damages") == null ? "" : "  Awarded: <white>" + Treasury.money(n, Db.i(cs, "damages")) + "</white>");
            }
            if (cs.get("bail_amount") != null) {
                out.append("\n<gray>Bail: <white>").append(Treasury.money(n, Db.i(cs, "bail_amount"))).append("</white>");
            }
            lists.get(0).forEach(ch -> out.append("\n<red>").append(esc(Db.s(ch, "theory") + " " + Db.s(ch, "label"))).append("</red> <gray>").append(esc(Legislature.penalty(n, ch)))
                .append(sought(n, ch).isEmpty() ? "" : "  Asked: <white>" + sought(n, ch) + "</white>")
                .append(Db.s(ch, "verdict") != null ? "  <yellow>" + Db.s(ch, "verdict").replace('_', ' ') + "</yellow>" + (Db.s(ch, "verdict_how") == null ? "" : " (" + esc(Db.s(ch, "verdict_how")) + ")")
                    : Db.s(ch, "decider") == null ? "" : "  Decided by the " + Db.s(ch, "decider")));
            out.append("\n<gray>").append(civ ? "Claim" : "Prayer for relief").append(": <white>").append(esc(Db.s(cs, "relief") == null ? "-" : Db.s(cs, "relief")));
            lists.get(1).forEach(e -> out.append("\n<gray>Evidence: <click:open_url:'").append(esc(Db.s(e, "url"))).append("'><aqua>")
                .append(esc(Db.s(e, "url"))).append("</aqua></click> ").append(esc(Db.s(e, "description") == null ? "" : Db.s(e, "description"))));
            if (!lists.get(2).isEmpty()) {
                out.append("\n<gray>Jury: ");
                lists.get(2).forEach(j -> out.append(esc(Msg.name(Db.s(j, "player")))).append(" (").append(Db.s(j, "status")).append(") "));
            }
            Msg.send(sender, out.toString());
            guide(sender, n, id);
        });
    }

    private void motion(CommandSender sender, Actor p, Nation n, Map<String, Object> cs, String[] args) {
        String template = Msg.arg(args, 2) == null ? "" : args[2].toUpperCase();
        String party = p == null ? null : party(cs, p.getUniqueId());
        if (party == null || !TEMPLATES.containsKey(template)) {
            Msg.err(sender, party == null ? "Only parties to the case can file." : "Unknown template. See /case templates.");
            return;
        }
        if (JUDGE_ONLY.contains(template) && !party.equals("judge")) {
            Msg.err(sender, template + " can only be issued by the judge.");
            return;
        }
        if ((template.startsWith("PLEA") && (civil(cs) || !defenseSide(party))) || (Set.of("ANSWER", "COUNTERCLAIM").contains(template) && !defenseSide(party))) {
            Msg.err(sender, template.startsWith("PLEA") ? "Only the defense in a criminal case can enter a plea." : "Only the defense files that.");
            return;
        }
        String partyName = switch (party) {
            case "judge" -> "The Court";
            case "prosecution" -> "The prosecution (" + p.getName() + ")";
            case "plaintiff" -> "The plaintiff (" + p.getName() + ")";
            case "defense" -> "Counsel for the defense (" + p.getName() + ")";
            default -> "The defendant (" + p.getName() + ", pro se)";
        };
        String body = TEMPLATES.get(template).replace("{case}", String.valueOf(Db.i(cs, "id")))
            .replace("{defendant}", Msg.name(Db.s(cs, "defendant"))).replace("{party}", partyName).replace("{text}", Msg.rest(args, 3)).trim();
        int caseId = Db.i(cs, "id");
        // Once the session is open the judge decides whether to stop for a jury; before that the defence simply gets one.
        boolean autoJury = template.equals("MOTION_FOR_JURY_TRIAL") && defenseSide(party) && !n.setting("jury_right").equals("none") && !"in_session".equals(Db.s(cs, "status"));
        plugin.db().query(sender, c -> {
            if (Set.of("MOTION_FOR_BENCH_TRIAL", "MOTION_FOR_JURY_TRIAL").contains(template) && !civil(cs)) {
                boolean fixed = Db.count(c, "SELECT COUNT(*) FROM gov_case_charges WHERE case_id=?", caseId) > 0
                    && Db.count(c, "SELECT COUNT(*) FROM gov_case_charges WHERE case_id=? AND jury IS NULL AND verdict IS NULL", caseId) == 0;
                if (fixed || n.setting("jury_right").equals("mandatory")) {
                    return n.setting("jury_right").equals("mandatory") ? -2 : -1;
                }
            }
            int fid = Db.insert(c, "INSERT INTO gov_case_filings (case_id, author, party, template, body, ruling, ruling_note) VALUES (?, ?, ?, ?, ?, ?, ?)",
                caseId, p.getUniqueId(), party, template, body, autoJury ? "granted" : null, autoJury ? "Granted as of right" : null);
            if (autoJury) {
                Db.update(c, "UPDATE gov_cases SET bench=FALSE WHERE id=?", caseId);
                if (!civil(cs) && !"draft".equals(Db.s(cs, "status"))) {
                    Verdicts.seat(c, n, caseId, false);
                }
            }
            return fid;
        }, fid -> {
            if (fid < 0) {
                Msg.err(sender, fid == -2 ? "The constitution gives every defendant a jury (jury_right)." : "The law already says who decides each charge in this case.");
                return;
            }
            if (autoJury) {
                notifyParties(n, cs, "Trial by jury is <aqua>GRANTED</aqua> as of right.", true);
            }
            boolean summons = template.equals("SUMMONS");
            notifyParties(n, cs, "<yellow>" + template + "</yellow> [" + fid + "] by " + esc(p.getName()) + ": <white>" + esc(body), summons);
            if (summons) {
                plugin.notices().player(Db.u(cs, "defendant"), n, "<red><bold>You are summoned to court</bold></red> in case #" + caseId
                    + " by Judge " + esc(p.getName()) + (Db.t(cs, "hearing_at") == null ? "." : " for " + Msg.date(Db.t(cs, "hearing_at")) + "."), true);
            }
        });
    }

    private void rule(CommandSender sender, Actor p, Nation n, Map<String, Object> cs, String[] args) {
        Integer filing = Msg.num(args, 2);
        String ruling = Msg.arg(args, 3) == null ? "" : args[3].toLowerCase();
        if (p == null || !"judge".equals(party(cs, p.getUniqueId())) || filing == null
            || !Set.of("granted", "denied", "sustained", "overruled").contains(ruling)) {
            Msg.err(sender, "The judge rules on filings: /case rule <id> <filing> granted|denied|sustained|overruled [note]");
            return;
        }
        int caseId = Db.i(cs, "id");
        String note = Msg.rest(args, 4);
        boolean civ = civil(cs);
        plugin.db().query(sender, conn -> Db.transaction(conn, c -> {
            Map<String, Object> f = Db.row(c, "SELECT * FROM gov_case_filings WHERE id=? AND case_id=?", filing, caseId);
            if (f == null) {
                return null;
            }
            boolean granted = ruling.equals("granted") || ruling.equals("sustained");
            String t = Db.s(f, "template");
            String effect = null;
            String now = Db.s(Db.row(c, "SELECT status FROM gov_cases WHERE id=? FOR UPDATE", caseId), "status");
            if (granted && ACTS.contains(t) && !Set.of("filed", "assigned", "in_session").contains(now)) {
                return "!Case #" + caseId + " is already decided, so this can no longer be granted.";
            }
            boolean early = t.equals("DEFAULT_JUDGMENT") || t.equals("MOTION_FOR_SUMMARY_JUDGMENT") && Set.of("prosecution", "plaintiff").contains(Db.s(f, "party"));
            if (granted && early && !civ && Verdicts.open(c, caseId, "judge").isEmpty()) {
                return "!A jury has to decide every open charge in this case, so the judge cannot find anyone guilty without one.";
            }
            Db.update(c, "UPDATE gov_case_filings SET ruling=?, ruling_note=? WHERE id=?", ruling, note.isEmpty() ? null : note, filing);
            if (granted) {
                boolean forPlaintiff = Set.of("prosecution", "plaintiff").contains(Db.s(f, "party"));
                switch (t) {
                    case "PLEA_GUILTY", "PLEA_NO_CONTEST" -> {
                        Verdicts.markAll(c, caseId, null, "guilty", "plea");
                        effect = outcome(Verdicts.finish(c, caseId));
                    }
                    case "DEFAULT_JUDGMENT" -> {
                        if (civ) {
                            Db.update(c, "UPDATE gov_cases SET verdict='liable', verdict_at=CURRENT_TIMESTAMP, status='verdict' WHERE id=?", caseId);
                            effect = "verdict";
                        } else {
                            Verdicts.markAll(c, caseId, "judge", "guilty", "default judgment");
                            effect = outcome(Verdicts.finish(c, caseId));
                        }
                    }
                    case "MOTION_TO_DISMISS" -> effect = outcome(Verdicts.drop(c, caseId, "dismissed"));
                    case "SETTLEMENT" -> effect = outcome(Verdicts.drop(c, caseId, "settled"));
                    case "MOTION_FOR_SUMMARY_JUDGMENT" -> {
                        if (civ) {
                            Db.update(c, "UPDATE gov_cases SET verdict=?, verdict_at=CURRENT_TIMESTAMP, status=? WHERE id=?", forPlaintiff ? "liable" : "not_liable", forPlaintiff ? "verdict" : "closed", caseId);
                            effect = forPlaintiff ? "verdict" : "end";
                        } else {
                            Verdicts.markAll(c, caseId, forPlaintiff ? "judge" : null, forPlaintiff ? "guilty" : "not_guilty", "summary judgment");
                            effect = outcome(Verdicts.finish(c, caseId));
                        }
                    }
                    case "MOTION_FOR_BENCH_TRIAL", "MOTION_FOR_JURY_TRIAL" -> {
                        boolean alone = t.equals("MOTION_FOR_BENCH_TRIAL");
                        if (civ) {
                            Db.update(c, "UPDATE gov_cases SET bench=? WHERE id=?", alone, caseId);
                        } else {
                            Verdicts.seat(c, n, caseId, alone);
                        }
                        // A session cannot go on without the jury it now needs.
                        if (!alone && Db.count(c, "SELECT COUNT(*) FROM gov_case_jurors WHERE case_id=? AND status='sworn'", caseId) == 0
                                && Db.update(c, "UPDATE gov_cases SET status='assigned' WHERE id=? AND status='in_session' AND bench=FALSE", caseId) > 0) {
                            effect = "recess";
                        }
                    }
                    default -> {
                    }
                }
            }
            return t + (effect == null ? "" : ":" + effect);
        }), result -> {
            if (result == null) {
                Msg.err(sender, "No filing [" + filing + "] in case #" + caseId + ".");
                return;
            }
            if (result.startsWith("!")) {
                Msg.err(sender, result.substring(1));
                return;
            }
            String template = result.split(":")[0];
            if (result.endsWith(":end")) {
                conclude(caseId, "case ended");
            }
            caseLog(n, p.getUniqueId(), cs, "RULING", template + " [" + filing + "] " + ruling);
            notifyParties(n, cs, "The Court <aqua>" + ruling.toUpperCase() + "</aqua> " + template + " [" + filing + "]" + (note.isEmpty() ? "." : ": " + esc(note))
                + (result.endsWith(":recess") ? " The session stops until a jury is sworn." : result.endsWith(":part") ? " The remaining charges go on to trial." : ""), true);
        });
    }

    /** What a ruling did to the case: it ended, it has a verdict to act on, or charges remain. */
    private static String outcome(String overall) {
        return overall == null ? "part" : overall.equals("guilty") ? "verdict" : "end";
    }

    private static String codes(List<Map<String, Object>> charges) {
        return String.join(", ", charges.stream().map(ch -> "§" + Db.s(ch, "code")).toList());
    }

    private static Map<String, Object> asked(Integer days, Integer fine) {
        Map<String, Object> out = new HashMap<>();
        out.put("sought_days", days);
        out.put("sought_fine", fine);
        return out;
    }

    /** Why the prosecution cannot ask for this penalty under a section, or null. */
    static String askError(Map<String, Object> section, Integer days, Integer fine, String unit) {
        int min = Db.i(section, "min_days");
        int max = Db.i(section, "max_days");
        int least = Db.i(section, "min_fine");
        int most = Db.i(section, "max_fine");
        if (days != null && (days < min || days > max)) {
            return max == 0 ? "§" + Db.s(section, "code") + " carries no prison time. Ask for 0." : "§" + Db.s(section, "code") + " allows " + min + " to " + max + " " + unit + " of prison.";
        }
        if (fine != null && (fine < least || fine > most)) {
            return most == 0 ? "§" + Db.s(section, "code") + " carries no fine. Ask for 0." : "§" + Db.s(section, "code") + " allows a fine of " + least + " to " + most + ".";
        }
        return null;
    }

    /** What the prosecution asks for on one charge, or nothing. */
    static String sought(Nation n, Map<String, Object> ch) {
        List<String> out = new ArrayList<>();
        if (ch.get("sought_days") != null) {
            out.add(Db.i(ch, "sought_days") + " " + n.setting("penalty_unit").replace("mc_days", "MC days"));
        }
        if (ch.get("sought_fine") != null) {
            out.add("fine " + Db.i(ch, "sought_fine"));
        }
        return String.join(", ", out);
    }

    private void callJury(CommandSender sender, Actor judge, Nation n, Map<String, Object> cs) {
        if (judge == null || !"judge".equals(party(cs, judge.getUniqueId())) || !status(sender, cs, "assigned")) {
            return;
        }
        if (!jury(cs)) {
            Msg.err(sender, "The judge decides this case alone; no jury is needed.");
            return;
        }
        int caseId = Db.i(cs, "id");
        boolean web = "web".equals(Db.s(cs, "venue"));
        plugin.db().query(sender, c -> Db.rows(c, "SELECT player, status FROM gov_case_jurors WHERE case_id=?", caseId), existing -> {
            Set<String> already = new HashSet<>();
            int seated = 0;
            for (Map<String, Object> j : existing) {
                already.add(Db.s(j, "player"));
                if (Set.of("invited", "sworn").contains(Db.s(j, "status"))) {
                    seated++;
                }
            }
            List<UUID> pool = new ArrayList<>();
            if (web || n.setting("jury_pool").equals("all")) {
                pool.addAll(plugin.nations().holdersOf(n, Perm.JUROR));
            } else {
                for (Player online : Bukkit.getOnlinePlayers()) {
                    if (plugin.nations().has(n, online.getUniqueId(), Perm.JUROR)) {
                        pool.add(online.getUniqueId());
                    }
                }
            }
            pool.removeIf(u -> already.contains(u.toString()) || party(cs, u) != null);
            if (pool.size() + seated < n.number("jury_min_pool")) {
                Msg.err(sender, "Only " + (pool.size() + seated) + " eligible jurors exist; " + n.group + " requires a pool of at least " + n.number("jury_min_pool") + ".");
                return;
            }
            Collections.shuffle(pool);
            int needed = n.number("jury_size") - seated;
            List<UUID> chosen = new ArrayList<>(pool.subList(0, Math.max(0, Math.min(needed, pool.size()))));
            if (chosen.isEmpty()) {
                Msg.err(sender, needed <= 0 ? "The jury is already full." : "No eligible jurors available" + (web ? "." : " online."));
                return;
            }
            plugin.db().exec(c -> {
                for (UUID u : chosen) {
                    Db.update(c, "INSERT IGNORE INTO gov_case_jurors (case_id, player, status) VALUES (?, ?, 'invited')", caseId, u);
                }
            });
            for (UUID u : chosen) {
                plugin.notices().player(u, n, "You are summoned for <white>jury duty</white> in case #" + caseId + ". Reply within " + n.number("jury_response_hours")
                    + "h with /case serve " + caseId + " accept|decline", true);
            }
            Msg.ok(sender, "Summoned " + chosen.size() + " juror(s)" + (chosen.size() < needed ? "; not enough were available, call again later." : "."));
        });
    }

    private void strike(CommandSender sender, Actor p, Nation n, Map<String, Object> cs, UUID juror) {
        String party = p == null ? null : party(cs, p.getUniqueId());
        String side = party == null ? null : defenseSide(party) ? "defense" : Set.of("prosecution", "plaintiff").contains(party) ? "prosecution" : null;
        if (side == null || juror == null || !status(sender, cs, "assigned")) {
            Msg.err(sender, "Either side can strike a juror before trial: /case strike <id> <juror>");
            return;
        }
        int caseId = Db.i(cs, "id");
        plugin.db().query(sender, c -> {
            if (Db.count(c, "SELECT COUNT(*) FROM gov_case_jurors WHERE case_id=? AND struck_by=?", caseId, side) >= n.number("jury_strikes")) {
                return -1;
            }
            return Db.update(c, "UPDATE gov_case_jurors SET status='struck', struck_by=? WHERE case_id=? AND player=? AND status IN ('invited','sworn')", side, caseId, juror);
        }, k -> {
            if (k < 0) {
                Msg.err(sender, "Your side has used all " + n.number("jury_strikes") + " strikes.");
            } else if (k == 0) {
                Msg.err(sender, Msg.name(juror) + " is not on this jury.");
            } else {
                notifyParties(n, cs, "The " + side + " struck juror " + esc(Msg.name(juror)) + ". The judge may call a replacement with /case jury " + caseId + ".", false);
                plugin.notices().player(juror, n, "You were excused from the jury in case #" + caseId + ".", false);
            }
        });
    }

    private void convene(CommandSender sender, Actor judgeActor, Nation n, Map<String, Object> cs) {
        if (judgeActor == null || !"judge".equals(party(cs, judgeActor.getUniqueId())) || !status(sender, cs, "assigned")) {
            return;
        }
        String venue = Db.s(cs, "venue");
        if (venue == null) {
            Msg.err(sender, "Set the venue first: /case venue " + Db.i(cs, "id") + " ingame|web");
            return;
        }
        Player judge = null;
        if (venue.equals("ingame")) {
            judge = judgeActor.ingame();
            if (judge == null) {
                return;
            }
        }
        Player judgeHere = judge;
        int caseId = Db.i(cs, "id");
        plugin.db().query(sender, c -> List.of(Db.rows(c, "SELECT player FROM gov_case_jurors WHERE case_id=? AND status='sworn'", caseId),
            Verdicts.open(c, caseId, "jury"), Verdicts.open(c, caseId, "judge")), found -> {
            List<Map<String, Object>> jurors = found.get(0);
            if (jury(cs) && jurors.isEmpty()) {
                Msg.err(sender, "No jurors are sworn yet. /case jury " + caseId);
                return;
            }
            boolean defendantAbsent = false;
            if (venue.equals("ingame")) {
                Map<String, UUID> required = new LinkedHashMap<>();
                required.put(civil(cs) ? "plaintiff" : "prosecutor", Db.u(cs, "prosecutor"));
                if (Db.s(cs, "counsel") != null) {
                    required.put("defense counsel", Db.u(cs, "counsel"));
                }
                for (Map<String, Object> j : jurors) {
                    required.put("juror " + Msg.name(Db.s(j, "player")), Db.u(j, "player"));
                }
                UUID defendant = Db.u(cs, "defendant");
                double radius = n.number("court_radius");
                Player def = Bukkit.getPlayer(defendant);
                defendantAbsent = def == null || !def.getWorld().equals(judgeHere.getWorld()) || def.getLocation().distance(judgeHere.getLocation()) > radius;
                if (!n.flag("trial_in_absentia") || !defendantAbsent) {
                    required.put("defendant", defendant);
                }
                List<String> missing = new ArrayList<>();
                List<Player> present = new ArrayList<>(List.of(judgeHere));
                required.forEach((role, uuid) -> {
                    Player pl = Bukkit.getPlayer(uuid);
                    if (pl == null || !pl.getWorld().equals(judgeHere.getWorld()) || pl.getLocation().distance(judgeHere.getLocation()) > radius) {
                        missing.add(role + " (" + Msg.name(uuid) + ")");
                    } else {
                        present.add(pl);
                    }
                });
                if (!missing.isEmpty()) {
                    Msg.err(sender, "Cannot convene: these must be in the courtroom, within " + (int) radius + " blocks of you: " + String.join(", ", missing));
                    return;
                }
                String chatProblem = chatCheck(n, present);
                if (chatProblem != null) {
                    Msg.err(sender, "Cannot convene: " + chatProblem);
                    return;
                }
            }
            if (defendantAbsent && !civil(cs) && n.flag("bail_forfeit_on_absence")) {
                plugin.treasury().forfeitBail(caseId);
            }
            boolean absent = defendantAbsent;
            // Only the first of two quick commands may open the session.
            plugin.db().query(sender, c -> Db.update(c, "UPDATE gov_cases SET status='in_session' WHERE id=? AND status='assigned'", caseId), changed -> {
            if (changed != 1) {
                Msg.err(sender, "Case #" + caseId + " cannot be opened now.");
                return;
            }
            caseLog(n, judgeActor.getUniqueId(), cs, "CONVENED", venue + (absent ? ", in absentia" : ""));
            String verdicts = civil(cs) ? "liable|not_liable" : "guilty|not_guilty";
            String next = Db.s(cs, "kind").equals("appeal") ? "The appeals judge will rule with /case ruling."
                : !jury(cs) ? "The judge will deliver the verdict."
                : (found.get(2).isEmpty() ? "" : "The jury decides " + codes(found.get(1)) + " and the judge decides " + codes(found.get(2)) + ". ")
                    + "Jurors vote with /case vote " + caseId + " " + verdicts + (found.get(1).size() > 1 ? ", or charge by charge with /case vote " + caseId + " <charge> " + verdicts : "") + ".";
            Runnable announce = () -> {
                notifyParties(n, cs, "Court is in session" + (venue.equals("web") ? " (on the website)." : ".") + " " + next, true);
                for (Map<String, Object> j : jurors) {
                    plugin.notices().player(Db.u(j, "player"), n, "<gold>[Case #" + caseId + "]</gold> Court is in session. " + next, true);
                }
                guide(sender, n, caseId);
            };
            if (judgeHere == null) {
                announce.run();
            } else {
                plugin.courtroom().open(n, caseId, judgeHere, courtChannel(n, judgeHere), announce);
            }
            });
        });
    }

    /** Ends the court day. The case waits for the next one, keeping its jury and the votes cast so far. */
    void adjourn(Nation n, int caseId, Timestamp next, CommandSender sender, String why) {
        plugin.db().query(sender, c -> {
            Db.update(c, "UPDATE gov_cases SET status='assigned' WHERE id=? AND status='in_session'", caseId);
            Db.update(c, "UPDATE gov_cases SET hearing_at=?, reminded=FALSE WHERE id=?", next, caseId);
            return Db.row(c, "SELECT * FROM gov_cases WHERE id=?", caseId);
        }, cs -> {
            plugin.courtroom().close(caseId, why);
            caseLog(n, Db.u(cs, "judge"), cs, "ADJOURNED", why + (next == null ? "" : ", until " + Msg.date(next)));
            notifyParties(n, cs, "Court is adjourned" + (next == null ? "." : " until <white>" + Msg.date(next) + "</white>."), true);
            if (sender != null) {
                guide(sender, n, caseId);
            }
        });
    }

    /** Tells the presiding judge what the case needs next, as something to click. */
    private void guide(CommandSender sender, Nation n, int caseId) {
        Actor a = Actor.of(sender);
        plugin.db().query(sender, c -> List.of(Db.rows(c, "SELECT * FROM gov_cases WHERE id=?", caseId), Verdicts.open(c, caseId, "jury"), Verdicts.open(c, caseId, "judge"),
            Db.rows(c, "SELECT player FROM gov_case_jurors WHERE case_id=? AND status='sworn'", caseId)), r -> {
            Map<String, Object> cs = r.get(0).get(0);
            if (a == null || !a.getUniqueId().toString().equals(Db.s(cs, "judge"))) {
                return;
            }
            String step = nextStep(cs, !r.get(1).isEmpty(), !r.get(2).isEmpty(), r.get(3).size(), n.number("jury_size"));
            if (step != null) {
                Msg.send(sender, "<gold>Next:</gold> " + step);
            }
        });
    }

    private static String click(String command, String text) {
        return "<click:suggest_command:'" + command + "'><aqua><u>" + text + "</u></aqua></click>";
    }

    /** The judge's next step in a case, from taking it to the sentence. Null when nothing is left to do. */
    static String nextStep(Map<String, Object> cs, boolean juryOpen, boolean judgeOpen, int sworn, int size) {
        int id = Db.i(cs, "id");
        boolean civ = civil(cs);
        boolean appeal = "appeal".equals(Db.s(cs, "kind"));
        boolean jury = !appeal && !Db.b(cs, "bench");
        boolean web = "web".equals(Db.s(cs, "venue"));
        return switch (String.valueOf(Db.s(cs, "status"))) {
            case "assigned" -> {
                if (cs.get("venue") == null) {
                    yield "choose where to hold it: " + click("/case venue " + id + " ingame", "in game") + " or " + click("/case venue " + id + " web", "on the website");
                }
                if (jury && sworn == 0) {
                    yield click("/case jury " + id, "call the jury") + ". " + size + " jurors are summoned and each has to accept.";
                }
                yield (cs.get("hearing_at") == null ? click("/case schedule " + id + " +1d", "set a time") + ", or " : "")
                    + click("/case start " + id, "start the court day") + (web ? "." : " when you and the parties are in the courtroom.");
            }
            case "in_session" -> {
                String end = "  " + click("/case end " + id + " +1d", "End the day") + (web ? "" : " when you stop, and go on another day.");
                if (appeal) {
                    yield click("/case ruling " + id + " ", "rule on the appeal") + "." + end;
                }
                if (juryOpen || (civ && jury)) {
                    yield "when the jurors have voted, " + click("/case verdict " + id, "read their verdict") + "." + end;
                }
                yield (judgeOpen || civ ? click("/case verdict " + id + " ", "give your verdict") + "." : "") + end;
            }
            case "verdict" -> civ ? click("/case judgment " + id + " ", "award damages") + "." : click("/case sentence " + id + " ", "pass sentence") + ".";
            default -> null;
        };
    }

    /** The chat a trial uses, given that chatCheck found nothing wrong. */
    private static String courtChannel(Nation n, Player judge) {
        String rule = n.setting("court_chat");
        if (rule.equalsIgnoreCase("off") || rule.equalsIgnoreCase(Courtroom.TRIAL)) {
            return rule.toLowerCase();
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("CivChat2")) {
            return Courtroom.TRIAL;
        }
        return rule.equalsIgnoreCase("same") ? "same:" + CivChat2.getInstance().getCivChat2Manager().getGroupChatting(judge).getName() : rule;
    }

    /**
     * court_chat: trial (nothing to prepare), off, same (everyone present, defendant included, in one group chat), or the name of a court chat group.
     * With a named group, anyone present who is not a member (a foreign defendant, say) is added to it automatically.
     */
    private String chatCheck(Nation n, List<Player> present) {
        String rule = n.setting("court_chat");
        if (rule.equalsIgnoreCase("off") || rule.equalsIgnoreCase(Courtroom.TRIAL) || !Bukkit.getPluginManager().isPluginEnabled("CivChat2")) {
            return null;
        }
        if (!rule.equalsIgnoreCase("same")) {
            Group court = vg.civcraft.mc.namelayer.GroupManager.getGroup(rule);
            if (court == null) {
                return "the court chat group " + rule + " does not exist.";
            }
            for (Player pl : present) {
                if (!court.isMember(pl.getUniqueId())) {
                    court.addMemberAsync(court.getOwner(), pl.getUniqueId(), vg.civcraft.mc.namelayer.GroupManager.PlayerType.MEMBERS, r -> {
                    });
                    Msg.send(pl, "<gold>You have been added to the court chat " + esc(court.getName()) + " for this trial.</gold> Type /g " + esc(court.getName()));
                }
            }
        }
        var chat = CivChat2.getInstance().getCivChat2Manager();
        Group first = null;
        List<String> wrong = new ArrayList<>();
        for (Player pl : present) {
            Group g = chat.getGroupChatting(pl);
            boolean ok = rule.equalsIgnoreCase("same") ? g != null && (first == null || first.getName().equalsIgnoreCase(g.getName()))
                : g != null && g.getName().equalsIgnoreCase(rule);
            if (first == null && g != null) {
                first = g;
            }
            if (!ok) {
                wrong.add(pl.getName());
            }
        }
        if (wrong.isEmpty()) {
            return null;
        }
        return rule.equalsIgnoreCase("same")
            ? "everyone, the defendant included, must be talking in the same group chat (/g <group>). Not matching: " + String.join(", ", wrong)
            : "everyone must be in the court chat (/g " + rule + "). Not in it: " + String.join(", ", wrong);
    }

    private void verdict(CommandSender sender, Actor judge, Nation n, Map<String, Object> cs, String[] args) {
        if (judge == null || !"judge".equals(party(cs, judge.getUniqueId())) || !status(sender, cs, "in_session") || Db.s(cs, "kind").equals("appeal")) {
            return;
        }
        if (civil(cs)) {
            liability(sender, judge, n, cs, Msg.arg(args, 2));
            return;
        }
        int caseId = Db.i(cs, "id");
        Map<String, String> given = Verdicts.parse(args, 2, "guilty");
        List<Verdicts.Decided> decided = new ArrayList<>();
        List<String> hung = new ArrayList<>();
        List<String> left = new ArrayList<>();
        // The jury's charges are read first, so the judge's own findings cannot sway it. Then the judge decides the rest.
        plugin.db().query(sender, conn -> Db.transaction(conn, c -> {
            if (!"in_session".equals(Db.s(Db.row(c, "SELECT status FROM gov_cases WHERE id=? FOR UPDATE", caseId), "status"))) {
                return "!The court is not in session.";
            }
            List<Map<String, Object>> jury = Verdicts.open(c, caseId, "jury");
            List<Map<String, Object>> alone = Verdicts.open(c, caseId, "judge");
            if (given == null || (given.isEmpty() && jury.isEmpty())) {
                return "!Give a verdict on " + codes(alone) + ": /case verdict " + caseId + " guilty|not_guilty for all of them, or /case verdict " + caseId + " <charge> guilty|not_guilty.";
            }
            if (!given.isEmpty() && !jury.isEmpty()) {
                return "!The jury decides " + codes(jury) + ". Read its verdict first: /case verdict " + caseId;
            }
            if (given.isEmpty()) {
                int jurors = Db.count(c, "SELECT COUNT(*) FROM gov_case_jurors WHERE case_id=? AND status='sworn'", caseId);
                if (jurors == 0) {
                    return "!No jurors are sworn in this case.";
                }
                Map<String, List<Map<String, Object>>> votes = new HashMap<>();
                for (Map<String, Object> ch : jury) {
                    List<Map<String, Object>> cast = Db.rows(c, "SELECT v.vote FROM gov_case_votes v JOIN gov_case_jurors j ON j.case_id=v.case_id AND j.player=v.player AND j.status='sworn'"
                        + " WHERE v.case_id=? AND v.code=?", caseId, Db.s(ch, "code"));
                    if (cast.size() < jurors) {
                        return "!" + (jurors - cast.size()) + " juror(s) have not voted on §" + Db.s(ch, "code") + " yet.";
                    }
                    votes.put(Db.s(ch, "code"), cast);
                }
                for (Map<String, Object> ch : jury) {
                    long yes = votes.get(Db.s(ch, "code")).stream().filter(v -> "guilty".equals(Db.s(v, "vote"))).count();
                    int law = ch.get("convict_percent") == null ? 0 : Db.i(ch, "convict_percent");
                    String result = Verdicts.tally(yes, jurors, law, n.setting("jury_verdict").equals("majority"), n.setting("jury_deadlock").equals("acquit"));
                    String how = "jury " + yes + "-" + (jurors - yes) + (law > 0 ? ", " + law + "% needed" : "");
                    if (result.equals("hung")) {
                        hung.add("§" + Db.s(ch, "code") + " (" + how + ")");
                        continue;
                    }
                    Verdicts.mark(c, caseId, ch, result.equals("yes") ? "guilty" : "not_guilty", how);
                    decided.add(new Verdicts.Decided(Db.s(ch, "label"), result.equals("yes") ? "guilty" : "not_guilty", how));
                }
                if (!hung.isEmpty()) {
                    Db.update(c, "UPDATE gov_cases SET status='assigned' WHERE id=?", caseId);
                    Verdicts.dismissJury(c, caseId);
                }
            } else {
                for (String code : given.keySet()) {
                    if (!code.equals("*") && alone.stream().noneMatch(ch -> code.equals(Db.s(ch, "code")))) {
                        return "!§" + code + " is not waiting for your verdict. You decide " + codes(alone) + ".";
                    }
                }
                for (Map<String, Object> ch : alone) {
                    String choice = given.getOrDefault(Db.s(ch, "code"), given.get("*"));
                    if (choice != null) {
                        Verdicts.mark(c, caseId, ch, choice, "judge");
                        decided.add(new Verdicts.Decided(Db.s(ch, "label"), choice, "judge"));
                    }
                }
            }
            String overall = Verdicts.finish(c, caseId);
            Verdicts.open(c, caseId, "judge").forEach(ch -> left.add("§" + Db.s(ch, "code")));
            return overall == null ? "part" : overall;
        }), overall -> {
            if (overall.startsWith("!")) {
                Msg.err(sender, overall.substring(1));
                return;
            }
            if (!decided.isEmpty()) {
                String text = String.join("; ", decided.stream().map(d -> d.verdict().replace('_', ' ') + " of " + d.label() + " (" + d.how() + ")").toList());
                caseLog(n, judge.getUniqueId(), cs, "VERDICT", text);
                plugin.announce(n, "Case #" + caseId + ": <white>" + esc(Msg.name(Db.s(cs, "defendant"))) + "</white> is found " + String.join("; ", decided.stream().map(d ->
                    (d.verdict().equals("guilty") ? "<red><bold>GUILTY</bold></red>" : "<green><bold>NOT GUILTY</bold></green>") + " of " + esc(d.label()) + " (" + esc(d.how()) + ")").toList()) + ".");
                notifyParties(n, cs, "Verdict: <white>" + esc(text) + "</white>.", true);
            }
            if (!hung.isEmpty()) {
                caseLog(n, judge.getUniqueId(), cs, "MISTRIAL", "hung jury on " + String.join(", ", hung));
                notifyParties(n, cs, "<yellow>Mistrial: the jury is hung on " + esc(String.join(", ", hung)) + ".</yellow> A new jury must be called for that.", true);
            } else if (overall.equals("part")) {
                Msg.ok(sender, "You now decide " + String.join(", ", left) + ": /case verdict " + caseId + " <charge> guilty|not_guilty");
            }
            guide(sender, n, caseId);
            if (overall.equals("not_guilty")) {
                conclude(caseId, "acquitted");
            }
        });
    }

    /** A civil verdict: one claim, decided by the judge or by the jury's votes. */
    private void liability(CommandSender sender, Actor judge, Nation n, Map<String, Object> cs, String choice) {
        int caseId = Db.i(cs, "id");
        if (!jury(cs)) {
            if (!"liable".equals(choice) && !"not_liable".equals(choice)) {
                Msg.usage(sender, "/case verdict <id> liable|not_liable");
                return;
            }
            deliver(n, cs, choice, judge.getUniqueId(), "judge");
            return;
        }
        int[] law = {0};
        plugin.db().query(sender, c -> {
            law[0] = Verdicts.liablePercent(c, n, Db.s(cs, "relief"));
            return Db.rows(c, "SELECT vote FROM gov_case_jurors WHERE case_id=? AND status='sworn'", caseId);
        }, votes -> {
            long missing = votes.stream().filter(v -> Db.s(v, "vote") == null).count();
            if (missing > 0 || votes.isEmpty()) {
                Msg.err(sender, votes.isEmpty() ? "No jurors are sworn in this case." : missing + " juror(s) have not voted yet.");
                return;
            }
            long yes = votes.stream().filter(v -> "liable".equals(Db.s(v, "vote"))).count();
            String how = "jury " + yes + "-" + (votes.size() - yes) + (law[0] > 0 ? ", " + law[0] + "% needed" : "");
            String result = Verdicts.tally(yes, votes.size(), law[0], n.setting("jury_verdict").equals("majority"), n.setting("jury_deadlock").equals("acquit"));
            if (!result.equals("hung")) {
                deliver(n, cs, result.equals("yes") ? "liable" : "not_liable", judge.getUniqueId(), how);
                return;
            }
            plugin.db().exec(c -> {
                Db.update(c, "UPDATE gov_cases SET status='assigned' WHERE id=?", caseId);
                Verdicts.dismissJury(c, caseId);
            });
            caseLog(n, judge.getUniqueId(), cs, "MISTRIAL", "hung " + how);
            notifyParties(n, cs, "<yellow>Mistrial: the jury is hung (" + how + ").</yellow> A new jury must be called.", true);
        });
    }

    private void deliver(Nation n, Map<String, Object> cs, String verdict, UUID actor, String how) {
        int caseId = Db.i(cs, "id");
        boolean against = verdict.equals("guilty") || verdict.equals("liable");
        plugin.db().exec(c -> Db.update(c, "UPDATE gov_cases SET verdict=?, verdict_at=CURRENT_TIMESTAMP, status=? WHERE id=?", verdict, against ? "verdict" : "closed", caseId));
        if (!against) {
            conclude(caseId, "acquitted");
        }
        if (verdict.equals("liable") && cs.get("filing_fee") != null && Db.i(cs, "filing_fee") > 0) {
            plugin.treasury().accrue(n, "feerefund:" + caseId, "refund", Db.u(cs, "prosecutor"), Db.i(cs, "filing_fee"), "Filing fee refunded, case #" + caseId,
                () -> plugin.treasury().payNowOrOwe(n, Db.u(cs, "prosecutor"), "filing fee refund"));
        }
        caseLog(n, actor, cs, "VERDICT", verdict + " (" + how + ")");
        plugin.announce(n, "Case #" + caseId + ": <white>" + esc(Msg.name(Db.s(cs, "defendant"))) + "</white> is found <bold>"
            + (against ? "<red>" + verdict.toUpperCase() + "</red>" : "<green>" + verdict.replace('_', ' ').toUpperCase() + "</green>") + "</bold> (" + esc(how) + ").");
        notifyParties(n, cs, "Verdict: <white>" + verdict.replace('_', ' ') + "</white>.", true);
    }

    private void sentence(CommandSender sender, Actor p, Nation n, Map<String, Object> cs, String[] words) {
        // "... suspended 14d <conditions>" at the end holds the prison time back while the conditions are kept.
        int split = 2;
        while (split < words.length && !words[split].equalsIgnoreCase("suspended")) {
            split++;
        }
        boolean suspended = split < words.length;
        String[] args = java.util.Arrays.copyOf(words, split);
        String period = Msg.arg(words, split + 1);
        long probation = !suspended ? 0 : period != null && period.matches("\\d{1,5}") ? Long.parseLong(period) * unitSeconds(n) : Msg.duration(period);
        String terms = Msg.rest(words, split + 2).isBlank() ? "Commit no further offence" : Msg.rest(words, split + 2);
        boolean judge = p != null && "judge".equals(party(cs, p.getUniqueId()));
        boolean sovereign = p != null && plugin.nations().has(n, p.getUniqueId(), Perm.OVERRIDE);
        if (civil(cs) || !(judge || sovereign) || !status(sender, cs, "verdict")) {
            Msg.err(sender, "The presiding judge sentences after a guilty verdict in a criminal case.");
            return;
        }
        String timeArg = Msg.arg(args, 2);
        long unit = unitSeconds(n);
        long seconds = "0".equals(timeArg) ? 0 : timeArg != null && timeArg.matches("\\d+") ? Long.parseLong(timeArg) * unit : Msg.duration(timeArg);
        String mode = Msg.arg(args, 3) == null ? "" : args[3].toLowerCase();
        String cellName = Msg.arg(args, 4);
        Prisons.Cell cell = plugin.prisons().cell(n, cellName);
        int fine = "fine".equalsIgnoreCase(Msg.arg(args, 5)) && Msg.num(args, 6) != null ? Msg.num(args, 6) : Msg.num(args, 5) == null ? 0 : Msg.num(args, 5);
        if (seconds < 0 || !Set.of("active", "any").contains(mode) || (seconds > 0 && cell == null) || fine < 0) {
            Msg.usage(sender, "/case sentence <id> <time> <active|any> <cell|none> [fine] [suspended <how long> [conditions]]",
                "time: a number of " + n.setting("penalty_unit") + ", or 3d / 12h / 90m, or 0 for a fine only",
                "active = only time spent online counts, any = real time counts", "Cells: /prison cells " + n.group);
            return;
        }
        if (fine > 0 && !n.flag("fines_enabled")) {
            Msg.err(sender, n.group + " does not allow fines.");
            return;
        }
        int caseId = Db.i(cs, "id");
        if (suspended) {
            String refused = probation <= 0 || seconds == 0 ? "Say how much prison time you suspend and for how long, e.g. /case sentence " + caseId + " 5 any <cell> 0 suspended 14d Stay out of the market."
                : suspendError(n, seconds);
            if (refused != null) {
                Msg.err(sender, refused);
                return;
            }
        }
        plugin.db().query(sender, c -> new int[] {
            Db.count(c, "SELECT COALESCE(MAX(min_days), 0) FROM gov_case_charges WHERE case_id=? AND verdict='guilty'", caseId),
            Db.count(c, "SELECT COALESCE(FLOOR(SUM(max_days * CASE theory WHEN 'attempt' THEN ? WHEN 'conspiracy' THEN ? ELSE 100 END)/100),0) FROM gov_case_charges WHERE case_id=? AND verdict='guilty'", n.number("attempt_percent"),n.number("conspiracy_percent"),caseId),
            Db.count(c, "SELECT COALESCE(MAX(min_fine), 0) FROM gov_case_charges WHERE case_id=? AND verdict='guilty'", caseId),
            Db.count(c, "SELECT COALESCE(SUM(max_fine), 0) FROM gov_case_charges WHERE case_id=? AND verdict='guilty'", caseId),
            Db.count(c,"SELECT COUNT(*) FROM gov_cases WHERE nation_id=? AND defendant=? AND verdict='guilty' AND id<>? AND expunged=FALSE",n.id,Db.s(cs,"defendant"),caseId),
            Db.count(c, "SELECT COALESCE(SUM(COALESCE(sought_days, max_days)), 0) FROM gov_case_charges WHERE case_id=? AND verdict='guilty'", caseId),
            Db.count(c, "SELECT COALESCE(SUM(COALESCE(sought_fine, max_fine)), 0) FROM gov_case_charges WHERE case_id=? AND verdict='guilty'", caseId),
            Db.count(c, "SELECT COUNT(*) FROM gov_case_charges WHERE case_id=? AND verdict='guilty' AND suspendable=FALSE", caseId)}, r -> {
            r[1] = (int)Math.min(Integer.MAX_VALUE,r[1]*(1+r[4]*n.number("repeat_percent")/100.0));
            if (n.setting("sentence_limit").equals("requested")) {
                // The court may not go beyond what the prosecution asked for on the charges it proved.
                r[1] = Math.min(r[1], r[5]);
                r[3] = Math.min(r[3], r[6]);
            }
            if (suspended && r[7] > 0) {
                Msg.err(sender, "The law does not let a sentence for one of these charges be suspended.");
                return;
            }
            r[0] = Math.min(r[0],r[1]);
            long maxUnits = Math.min(r[1], n.number("max_sentence"));
            var deal = plugin.civic().all(n,"plea").filter(e -> e.ref()==caseId && e.state().equals("approved")).findFirst().orElse(null);
            if (deal != null && (seconds != deal.amount()*unit || fine != Integer.parseInt(deal.detail()))) {
                Msg.err(sender,"The sentence must match the approved plea."); return;
            }
            if (deal != null && suspended) {
                Msg.err(sender, "The approved plea does not include a suspended sentence.");
                return;
            }
            if (deal == null && (seconds < r[0] * unit || seconds > maxUnits * unit)) {
                Msg.err(sender, "The charges allow " + r[0] + " to " + maxUnits + " " + n.setting("penalty_unit") + " of prison.");
                return;
            }
            if (deal == null && (fine < (r[3] > 0 ? r[2] : 0) || fine > r[3])) {
                Msg.err(sender, r[3] == 0 ? "None of the charges carry a fine." : "The charges allow a fine of " + r[2] + " to " + r[3] + ".");
                return;
            }
            if (deal == null && seconds == 0 && fine == 0 && r[0] > 0) {
                Msg.err(sender, "The charges require at least " + r[0] + " " + n.setting("penalty_unit") + ".");
                return;
            }
            UUID defendant = Db.u(cs, "defendant");
            // Only the first of two quick sentencing commands may act: the status moves from verdict exactly once.
            plugin.db().query(sender, c -> Db.update(c, "UPDATE gov_cases SET status='sentenced' WHERE id=? AND status='verdict'", caseId), changed -> {
                if (changed != 1) {
                    Msg.err(sender, "Case #" + caseId + " has already been sentenced.");
                    return;
                }
                plugin.treasury().refundBail(caseId);
                if (suspended) {
                    plugin.prisons().releaseCase(caseId, "sentence suspended");
                    // The same record a judge makes by suspending a sentence later: /civic <nation> revoke puts the prisoner in the cell.
                    plugin.civic().add(n, "suspend", caseId, p.getUniqueId(), defendant, (int) Math.min(Integer.MAX_VALUE, seconds), cell.id + " " + mode + " " + terms, "active", probation * 1000);
                } else if (seconds > 0) {
                    plugin.prisons().confine(n, caseId, defendant, cell, seconds, mode, "sentence", p.getUniqueId());
                } else {
                    plugin.prisons().releaseCase(caseId, "sentenced to a fine only");
                }
                if (fine > 0) {
                    plugin.treasury().charge(n, caseId, defendant, fine, null, "fine", "sentence:" + caseId);
                }
                List<String> stripped = plugin.nations().removeConvicted(n, defendant);
                String what = (seconds > 0 ? Msg.dur(seconds) + " (" + mode + " time) in " + cell.name + (suspended ? " (suspended for " + Msg.dur(probation) + "; condition: " + terms + ")" : "") : "") + (seconds > 0 && fine > 0 ? " and " : "")
                    + (fine > 0 ? "a fine of " + Treasury.money(n, fine) : "");
                caseLog(n, p.getUniqueId(), cs, "SENTENCE", what);
                plugin.announce(n, "<white>" + esc(Msg.name(defendant)) + "</white> is sentenced to <red>" + esc(what) + "</red>"
                    + (stripped.isEmpty() ? "" : ", and removed from " + esc(String.join(", ", stripped))) + ".");
                plugin.notices().player(defendant, n, "<red>You were sentenced in case #" + caseId + ": " + esc(what) + ".</red>", true);
            });
        });
    }

    /** Why this nation's judges cannot suspend a prison sentence of this length, or null. */
    static String suspendError(Nation n, long seconds) {
        if (!n.flag("suspended_sentences")) {
            return n.group + " does not allow suspended sentences (suspended_sentences).";
        }
        int most = n.number("suspended_max");
        return most > 0 && seconds > most * unitSeconds(n) ? "Judges may only suspend sentences of up to " + most + " " + n.setting("penalty_unit") + " (suspended_max)." : null;
    }

    private void appeal(CommandSender sender, Actor p, Nation n, Map<String, Object> cs, String grounds) {
        String party = p == null ? null : party(cs, p.getUniqueId());
        boolean further = "appeal".equals(Db.s(cs, "kind"));
        if (!n.flag("appeals_enabled")) {
            Msg.err(sender, n.group + " has no appeals court.");
            return;
        }
        if (further) {
            // The appellant lost in an appeals court and asks the next court up.
            if (!defenseSide(party) || grounds.isEmpty() || !"decided".equals(Db.s(cs, "status")) || !"affirm".equals(Db.s(cs, "verdict"))) {
                Msg.err(sender, "An appellant whose appeal was dismissed (affirmed) can go one court higher: /case appeal <appeal> <grounds>");
                return;
            }
        } else {
            boolean allowedParty = civil(cs) ? party != null && !party.equals("judge") : defenseSide(party);
            if (!allowedParty || grounds.isEmpty() || !status(sender, cs, "verdict", "sentenced", "judgment", "closed")) {
                Msg.err(sender, civil(cs) ? "Either party can appeal a civil judgment: /case appeal <id> <grounds>"
                    : "The defendant or their counsel can appeal a conviction: /case appeal <id> <grounds>");
                return;
            }
            if (!civil(cs) && !"guilty".equals(Db.s(cs, "verdict"))) {
                Msg.err(sender, "Only convictions can be appealed.");
                return;
            }
        }
        Timestamp at = Db.t(cs, "verdict_at");
        if (at != null && System.currentTimeMillis() - at.getTime() > n.number("appeal_window_hours") * 3_600_000L) {
            Msg.err(sender, "The " + n.number("appeal_window_hours") + "-hour appeal window has closed.");
            return;
        }
        Court target = appealCourt(n, Db.s(cs, "court"));
        Court from = Db.s(cs, "court") == null ? null : courts(n).get(Db.s(cs, "court").toLowerCase());
        if (further && (target == null || from == null)) {
            Msg.err(sender, "There is no higher court to appeal to" + (from != null && from.supreme() ? ": " + from.name + " is the court of last resort." : "."));
            return;
        }
        int id = Db.i(cs, "id");
        UUID appellee = further ? Db.u(cs, "prosecutor") : civil(cs) && "plaintiff".equals(party) ? Db.u(cs, "defendant") : Db.u(cs, "prosecutor");
        String courtName = target == null ? null : target.name;
        plugin.db().query(sender, c -> {
            if (Db.count(c, "SELECT COUNT(*) FROM gov_cases WHERE parent_id=? AND status NOT IN ('decided','dismissed')", id) > 0) {
                return -1;
            }
            int depth = 1;
            for (Map<String, Object> up = cs; up != null && "appeal".equals(Db.s(up, "kind")); up = Db.row(c, "SELECT id, kind, parent_id FROM gov_cases WHERE id=?", Db.i(up, "parent_id"))) {
                depth++;
            }
            if (depth > n.number("max_appeals") || Db.count(c, "SELECT COUNT(*) FROM gov_cases WHERE parent_id=?", id) >= n.number("max_appeals")) {
                return -2;
            }
            int aid = Db.insert(c, "INSERT INTO gov_cases (nation_id, kind, parent_id, defendant, prosecutor, counsel, status, relief, bench, submitted_at, sealed, court) VALUES (?, 'appeal', ?, ?, ?, ?, 'filed', ?, TRUE, CURRENT_TIMESTAMP, ?, ?)",
                n.id, id, p.getUniqueId(), appellee, "defense".equals(party) ? p.getUniqueId() : null, grounds, Db.b(cs, "sealed"), courtName);
            Db.log(c, n.id, "APPEAL", p.getUniqueId(), Db.u(cs, "defendant"), "Appeal #" + aid + " of case #" + id + (courtName == null ? "" : " to the " + courtName) + ": " + grounds);
            return aid;
        }, aid -> {
            if (aid < 0) {
                Msg.err(sender, aid == -1 ? "An appeal of case #" + id + " is already pending."
                    : "No more appeals are allowed (" + n.group + " allows " + n.number("max_appeals") + " in all; amend max_appeals for more levels).");
                return;
            }
            Set<UUID> judges = target != null && n.role(target.judgeRole) != null ? new java.util.LinkedHashSet<>(n.role(target.judgeRole).holders)
                : plugin.nations().holdersOf(n, Perm.APPEALS_JUDGE);
            for (UUID judge : judges) {
                plugin.notices().player(judge, n, "Appeal #" + aid + " of case #" + id + (courtName == null ? "" : " is before the " + esc(courtName) + ".") + " /case take " + aid, false);
            }
            plugin.notices().player(appellee, n, "Case #" + id + " has been appealed (appeal #" + aid + (courtName == null ? "" : ", " + esc(courtName)) + ").", true);
            autoAssign(n, aid);
            Msg.ok(sender, "Appeal #" + aid + " filed" + (courtName == null ? "." : " with the " + courtName + "."));
        });
    }

    private void appealRuling(CommandSender sender, Actor p, Nation n, Map<String, Object> cs, String rulingArg) {
        String ruling = rulingArg == null ? "" : rulingArg.toLowerCase();
        if (p == null || !Db.s(cs, "kind").equals("appeal") || !"judge".equals(party(cs, p.getUniqueId()))
            || !status(sender, cs, "assigned", "in_session") || !Set.of("affirm", "reverse", "remand").contains(ruling)) {
            Msg.err(sender, "The appeals judge rules on an appeal: /case ruling <appeal> affirm|reverse|remand");
            return;
        }
        int id = Db.i(cs, "id");
        int parent = Db.i(cs, "parent_id");
        plugin.db().query(sender, c -> {
            if (Db.update(c, "UPDATE gov_cases SET status='decided', verdict=?, verdict_at=CURRENT_TIMESTAMP WHERE id=? AND status IN ('assigned','in_session')", ruling, id) != 1) {
                return -1;
            }
            // A higher court's ruling acts on the original trial, wherever the chain of appeals started.
            int root = parent;
            Map<String, Object> up = Db.row(c, "SELECT id, kind, parent_id FROM gov_cases WHERE id=?", parent);
            while (up != null && "appeal".equals(Db.s(up, "kind"))) {
                if (!ruling.equals("affirm")) {
                    Db.update(c, "UPDATE gov_cases SET status='reversed' WHERE id=?", Db.i(up, "id"));
                }
                root = Db.i(up, "parent_id");
                up = Db.row(c, "SELECT id, kind, parent_id FROM gov_cases WHERE id=?", root);
            }
            if (ruling.equals("reverse")) {
                Db.update(c, "UPDATE gov_cases SET status='reversed', verdict='reversed' WHERE id=?", root);
                Db.update(c, "UPDATE gov_case_charges SET verdict='reversed' WHERE case_id=? AND verdict='guilty'", root);
                Db.update(c, "UPDATE gov_fines SET status='vacated' WHERE case_id=? AND status IN ('unpaid','overdue')", root);
            } else if (ruling.equals("remand")) {
                Db.update(c, "UPDATE gov_cases SET status='assigned', submitted_at=CURRENT_TIMESTAMP, verdict=NULL, verdict_at=NULL WHERE id=?", root);
                Db.update(c, "UPDATE gov_fines SET status='vacated' WHERE case_id=? AND status IN ('unpaid','overdue')", root);
                // Only the convictions are tried again; an acquittal stands.
                Db.update(c, "UPDATE gov_case_charges SET verdict=NULL, verdict_how=NULL WHERE case_id=? AND verdict='guilty'", root);
                Verdicts.dismissJury(c, root);
                if (Db.count(c, "SELECT COUNT(*) FROM gov_case_charges WHERE case_id=?", root) > 0) {
                    Verdicts.refresh(c, root);
                }
            }
            return root;
        }, root -> {
            if (root < 0) {
                Msg.err(sender, "This appeal has already been decided.");
                return;
            }
            if (!ruling.equals("affirm")) {
                plugin.prisons().releaseCase(root, "judgment " + (ruling.equals("reverse") ? "reversed" : "remanded") + " on appeal");
            }
            caseLog(n, p.getUniqueId(), cs, "APPEAL_RULING", ruling + " case #" + root);
            notifyParties(n, cs, "The appeals court <white>" + ruling.toUpperCase() + "S</white> the judgment in case #" + root + "."
                + (ruling.equals("affirm") && appealCourt(n, Db.s(cs, "court")) != null && Db.s(cs, "court") != null
                ? " The appellant may go one court higher within " + n.number("appeal_window_hours") + "h: /case appeal " + id + " <grounds>" : ""), true);
        });
    }

    /** Every minute: speedy-trial deadlines and lapsed jury summonses. */
    private void deadlines() {
        plugin.db().query(null, c -> List.of(
            Db.rows(c, "SELECT * FROM gov_cases WHERE status IN ('filed','assigned','in_session') AND submitted_at IS NOT NULL"),
            Db.rows(c, "SELECT j.*, cs.nation_id FROM gov_case_jurors j JOIN gov_cases cs ON cs.id=j.case_id WHERE j.status='invited'")), lists -> {
            long now = System.currentTimeMillis();
            for (Map<String, Object> cs : lists.get(0)) {
                Nation n = plugin.nations().get(Db.i(cs, "nation_id"));
                if (n != null && "filed".equals(cs.get("status")) && n.setting("case_assignment").equals("random")
                    && now - Db.t(cs, "submitted_at").getTime() < n.number("case_deadline_days") * 86_400_000L) autoAssign(n, Db.i(cs, "id"));
                if (n == null || now - Db.t(cs, "submitted_at").getTime() < n.number("case_deadline_days") * 86_400_000L) {
                    continue;
                }
                int id = Db.i(cs, "id");
                boolean dismiss = n.setting("speedy_trial_action").equals("dismiss");
                // A verdict, recusal or other court action can land after the deadline scan.
                plugin.db().query(null,db -> {
                    String decision = dismiss ? "status='dismissed',dismissal='speedy_trial'"
                        : "recusals=CONCAT_WS(',',recusals,judge),judge=NULL,status='filed',hearing_at=NULL,reminded=FALSE,submitted_at=CURRENT_TIMESTAMP";
                    int changed = Db.update(db,"UPDATE gov_cases SET "+decision+
                        " WHERE id=? AND status=? AND judge <=> ? AND submitted_at=? AND verdict IS NULL",
                        id,Db.s(cs,"status"),Db.s(cs,"judge"),Db.t(cs,"submitted_at"));
                    if (!dismiss && changed==1) Verdicts.clearVotes(db,id);
                    // Verdicts already given on some charges stand; only the undecided ones are lost to the deadline.
                    return dismiss && changed==1 && "guilty".equals(Verdicts.drop(db,id,"dismissed")) ? 2 : changed;
                },changed -> {
                    if (changed<1) return;
                    if (changed==2) {
                        caseLog(n,null,cs,"DISMISSED","speedy-trial deadline missed on the undecided charges");
                        notifyParties(n,cs,"The verdict deadline passed. The undecided charges in case #"+id+" are dismissed; the sentence for the others is still to come.",true);
                    } else if (dismiss) {
                        if (!"appeal".equals(cs.get("kind"))) conclude(id,"speedy-trial deadline missed");
                        caseLog(n,null,cs,"DISMISSED","speedy-trial deadline missed");
                        notifyParties(n,cs,"Case #"+id+" dismissed because the verdict deadline passed.",true);
                    } else {
                        caseLog(n,null,cs,"ESCALATED","Verdict deadline missed. Reassigned from "+Msg.name(Db.s(cs,"judge")));
                        notifyParties(n,cs,"Case #"+id+" missed its verdict deadline. A new judge must convene it.",true);
                        if (n.setting("case_assignment").equals("random")) autoAssign(n,id);
                        else for (UUID judge : plugin.nations().holdersOf(n,"appeal".equals(cs.get("kind"))?Perm.APPEALS_JUDGE:Perm.JUDGE))
                            if (canPreside(n,cs,judge)) plugin.notices().player(judge,n,"Case #"+id+" needs a replacement judge. /case take "+id,true);
                    }
                });
            }
            for (Map<String, Object> j : lists.get(1)) {
                Nation n = plugin.nations().get(Db.i(j, "nation_id"));
                if (n != null && now - Db.t(j, "invited_at").getTime() > n.number("jury_response_hours") * 3_600_000L) {
                    plugin.db().exec(c -> Db.update(c, "UPDATE gov_case_jurors SET status='lapsed' WHERE case_id=? AND player=?", Db.i(j, "case_id"), Db.s(j, "player")));
                }
            }
        });
    }

    /** Every minute: expire warrants, send hearing reminders. */
    void tick() {
        deadlines();
        plugin.db().query(null, c -> List.of(
            Db.rows(c, "SELECT * FROM gov_warrants WHERE status='active'"),
            Db.rows(c, "SELECT * FROM gov_cases WHERE hearing_at IS NOT NULL AND reminded=FALSE AND status='assigned'")), lists -> {
            long now = System.currentTimeMillis();
            for (Map<String, Object> w : lists.get(0)) {
                Nation n = plugin.nations().get(Db.i(w, "nation_id"));
                int hours = n == null ? 0 : n.number("warrant_expiry_hours");
                if (n != null && hours > 0 && now - Db.t(w, "created").getTime() > hours * 3_600_000L) {
                    closeWarrant(n, Db.i(w, "id"), Db.u(w, "target"), "expired", null);
                }
            }
            for (Map<String, Object> cs : lists.get(1)) {
                Nation n = plugin.nations().get(Db.i(cs, "nation_id"));
                if (n != null && Db.t(cs, "hearing_at").getTime() - now <= n.number("hearing_reminder_minutes") * 60_000L) {
                    plugin.db().exec(c -> Db.update(c, "UPDATE gov_cases SET reminded=TRUE WHERE id=?", Db.i(cs, "id")));
                    notifyParties(n, cs, "<yellow>Reminder: your hearing starts at " + Msg.date(Db.t(cs, "hearing_at")) + ".</yellow>", true);
                }
            }
        });
    }

    // ------------------------------------------------------------------ /habeas

    void habeasCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor p = Actor.of(sender);
        switch (sub) {
            case "file" -> {
                Prisons.Confinement conf = p == null ? null : plugin.prisons().confinementOf(p.getUniqueId());
                String reason = Msg.rest(args, 1);
                if (conf == null || reason.isEmpty()) {
                    Msg.err(sender, conf == null ? "You are not in custody." : "Usage: /habeas file <why your detention is unlawful>");
                    return;
                }
                Nation n = plugin.nations().get(conf.nationId);
                if (n != null && !n.flag("habeas_corpus")) {
                    Msg.err(sender, n.group + "'s constitution does not recognise habeas corpus.");
                    return;
                }
                plugin.db().query(sender, c -> Db.insert(c, "INSERT INTO gov_habeas (prisoner, confinement_id, reason, status) VALUES (?, ?, ?, 'open')",
                    p.getUniqueId(), conf.id, reason), hid -> {
                    for (Player staff : Bukkit.getOnlinePlayers()) {
                        if (staff.hasPermission("government.admin")) {
                            Msg.send(staff, "<light_purple>[Habeas]</light_purple> Petition #" + hid + " from " + esc(p.getName()) + ": " + esc(reason) + " /habeas review " + hid + " grant|deny");
                        }
                    }
                    Msg.ok(sender, "Petition #" + hid + " sent to server staff.");
                });
            }
            case "list" -> {
                if (!sender.hasPermission("government.admin")) {
                    Msg.err(sender, "Staff only.");
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_habeas WHERE status='open' ORDER BY id"), rows -> {
                    StringBuilder out = new StringBuilder("<light_purple>Open habeas petitions</light_purple>");
                    rows.forEach(r -> out.append("\n<white>#").append(Db.i(r, "id")).append(" ").append(esc(Msg.name(Db.s(r, "prisoner"))))
                        .append("</white> <gray>").append(esc(Db.s(r, "reason"))));
                    Msg.send(sender, out.toString());
                });
            }
            case "review" -> {
                Integer hid = Msg.num(args, 1);
                String decision = Msg.arg(args, 2) == null ? "" : args[2].toLowerCase();
                if (!sender.hasPermission("government.admin") || hid == null || !Set.of("grant", "deny").contains(decision)) {
                    Msg.err(sender, "Staff only: /habeas review <id> grant|deny [note]");
                    return;
                }
                String note = Msg.rest(args, 3);
                UUID reviewer = p == null ? null : p.getUniqueId();
                plugin.db().query(sender, c -> {
                    Map<String, Object> h = Db.row(c, "SELECT * FROM gov_habeas WHERE id=? AND status='open'", hid);
                    if (h != null) {
                        Db.update(c, "UPDATE gov_habeas SET status=?, reviewer=?, note=?, decided=CURRENT_TIMESTAMP WHERE id=?",
                            decision.equals("grant") ? "granted" : "denied", reviewer, note.isEmpty() ? null : note, hid);
                    }
                    return h;
                }, h -> {
                    if (h == null) {
                        Msg.err(sender, "No open petition #" + hid + ".");
                        return;
                    }
                    if (decision.equals("grant")) {
                        plugin.prisons().release(Db.i(h, "confinement_id"), "habeas corpus granted by server staff");
                    }
                    String word = decision.equals("grant") ? "granted" : "denied";
                    plugin.notices().player(Db.u(h, "prisoner"), null, "<light_purple>[Habeas]</light_purple> Your petition #" + hid + " was " + word
                        + (note.isEmpty() ? "." : ": " + esc(note)), true);
                    Msg.ok(sender, "Petition #" + hid + " " + word + ".");
                });
            }
            default -> Msg.usage(sender, "/habeas file <reason>", "Staff: /habeas list, /habeas review <id> grant|deny [note]");
        }
    }
}
