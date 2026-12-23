package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.civmc.government.Nations.Department;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import net.civmc.government.Nations.Role;
import org.bukkit.command.CommandSender;

/**
 * The rules a department runs its own field by. They are ordinary settings of the constitution that the head of the
 * department, or an office in it with SET_POLICY, may change without an amendment. The legislature decides how: the
 * head alone, only with a vote of the department's officials, or not at all, and it can keep single policies to itself.
 *
 * Only running matters are here. What protects people or keeps the government in check (warrants, juries, detention,
 * spending limits, audits, the conduct of elections) stays with the constitution.
 */
final class Policies {

    /** Policy -> the jurisdiction it belongs to. */
    static final Map<String, String> AREA = new LinkedHashMap<>();

    static {
        area("land", "plot_free_transfers", "plot_requests", "plot_max_area", "eviction_notice_hours", "rent_change_notice_hours", "max_rent_increase_percent", "transfer_percent", "permit_required",
            "zoning_fine", "inactive_days");
        area("commerce", "business_registration_fee", "business_requires_citizenship", "business_max_per_owner", "business_types", "license_required", "license_fine", "tariff_percent", "minimum_wage",
            "price_cap", "trade_fine");
        area("revenue", "tax_collection", "tax_grace_hours", "tax_delinquency_action", "tax_collector_commission", "tax_collector_range", "income_tax_withholding");
        area("treasury", "payroll_period_hours", "fine_due_hours", "bankruptcy_percent", "welfare_floor", "welfare_hours");
        area("police", "citations_enabled", "citation_range", "cuff_leash_length", "cuffed_can_chat", "armed_entry_warning", "intake_alerts", "arrest_evidence", "combat_observation", "witness_radius");
        area("corrections", "prisoners_can_chat", "prison_visits", "work_release", "recapture_bounty");
        area("justice", "court_radius", "court_chat", "record_trials", "court_absence_minutes", "hearing_reminder_minutes", "jury_response_hours", "civil_filing_fee", "expunge_days");
        area("defense", "release_pows_on_peace");
        area("foreign", "immunity");
        area("immigration", "immigration", "review_hours", "dual_citizenship");
    }

    /** How a department's policies change. */
    static final List<String> RULES = List.of("head", "vote", "law");

    private final GovernmentPlugin plugin;

    Policies(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    private static void area(String jurisdiction, String... keys) {
        for (String k : keys) {
            AREA.put(k, jurisdiction);
        }
    }

    /** The policies of a department, in order. */
    static List<String> of(Department d) {
        return AREA.keySet().stream().filter(k -> d.jurisdictions.contains(AREA.get(k))).toList();
    }

    /** Why a department cannot change a policy at all, or null. */
    static String closed(Nation n, Department d, String key) {
        String k = key.toLowerCase();
        String area = LawRules.is(k) ? LawRules.area(k) : AREA.get(k);
        if (area == null || !d.jurisdictions.contains(area)) {
            return k + " is not a policy of the " + d.name + " department. See /dept policy " + n.group + " " + d.name.replace(' ', '_') + ".";
        }
        return !n.flag("department_policies") ? "The constitution does not let departments change their policies (department_policies)."
            : d.policies.equals("law") ? "The legislature sets the policies of this department." : d.reserved.contains(k) || (LawRules.is(k) && d.reserved.contains(LawRules.group(k))) ? "The legislature has kept this policy to itself." : null;
    }

    /** Whether someone runs a department's policies: its head, or an office in it with SET_POLICY. */
    static boolean runs(Nation n, Department d, UUID player) {
        for (Role r : n.roles.values()) {
            if (!r.isCitizen() && r.holders.contains(player) && (r.name.equals(d.headRole) || (d.name.equalsIgnoreCase(r.department) && r.perms.contains(Perm.SET_POLICY)))) {
                return true;
            }
        }
        return false;
    }

    /** Everyone who works in a department. Each has one vote, however many of its offices they hold. */
    static Set<UUID> members(Nation n, Department d) {
        Set<UUID> out = new LinkedHashSet<>();
        for (Role r : n.roles.values()) {
            if (!r.isCitizen() && (d.name.equalsIgnoreCase(r.department) || r.name.equals(d.headRole))) {
                out.addAll(r.holders);
            }
        }
        return out;
    }

    /** What a vote comes to: "passed", "failed", or null while it can still go either way. */
    static String result(int yes, int no, int members, boolean over, int quorumPercent) {
        if (yes * 2 > members) {
            return "passed";
        }
        if (no * 2 >= members) {
            return "failed";
        }
        if (!over && yes + no < members) {
            return null;
        }
        return yes > no && (yes + no) * 100 >= quorumPercent * members ? "passed" : "failed";
    }

    private static String check(Nation n, String key, String value) {
        if (key.startsWith(Rules.KEY)) {
            return LawRules.rules.error(n, key, value, true);
        }
        if (LawRules.is(key)) {
            return LawRules.error(n, key, value);
        }
        String error = Nations.settingError(key, value);
        return error != null ? error : Nations.settingRoleError(n, key, value);
    }

    /** /dept policy <nation> <department> [<setting> <value>] */
    void policy(CommandSender sender, Nation n, Department d, String[] args) {
        if (args.length < 5) {
            StringBuilder out = new StringBuilder("<gold>Policies of the " + esc(d.name) + " department</gold> <gray>(" + how(d) + ")");
            for (String k : of(d)) {
                out.append("\n<white>").append(k).append("</white> = <yellow>").append(esc(n.setting(k))).append("</yellow>").append(d.reserved.contains(k) ? " <red>set by law</red>" : "")
                    .append(" <gray>").append(esc(Nations.SETTINGS.get(k)[2]));
            }
            Msg.send(sender, out + (of(d).isEmpty() ? "\n<gray>None. It has no jurisdiction with policies of its own." : "\n<gray>" + esc("/dept policy " + n.group + " " + d.name.replace(' ', '_') + " <policy> <value>")));
            return;
        }
        Actor a = Actor.of(sender);
        if (a != null) {
            change(sender, a, n, d, args[3].toLowerCase(), Msg.rest(args, 4));
        }
    }

    /** Someone who runs a department changes one of its policies, or puts the change to its vote. */
    void change(CommandSender sender, Actor a, Nation n, Department d, String key, String value) {
        String error = closed(n, d, key);
        if (error == null && !runs(n, d, a.getUniqueId())) {
            error = "Only the head of the " + d.name + " department" + (d.headRole == null ? "" : " (" + d.headRole + ")") + " or an office in it with SET_POLICY can change its policies.";
        }
        error = error == null ? check(n, key, value) : error;
        if (error != null) {
            Msg.err(sender, error);
            return;
        }
        String was = LawRules.is(key) ? LawRules.value(plugin, n, key) : n.setting(key);
        String wanted = LawRules.is(key) ? value : Nations.normalSetting(n, key, value);
        if (wanted.equals(was)) {
            Msg.err(sender, LawRules.is(key) && key.startsWith(Rules.KEY) ? "Nothing would change." : key + " is already " + wanted + ".");
            return;
        }
        if (!d.policies.equals("vote")) {
            put(n, d, key, wanted, a.getUniqueId(), "by " + a.getName());
            Msg.ok(sender, key.startsWith(Rules.KEY) ? "Done." : key + " is now " + wanted + ".");
            return;
        }
        Timestamp closes = new Timestamp(System.currentTimeMillis() + Math.max(1, n.number("department_vote_hours")) * 3_600_000L);
        plugin.db().query(sender, c -> Db.transaction(c, t -> {
            // Locks the department, so two proposals for one policy cannot both open.
            Db.row(t, "SELECT name FROM gov_departments WHERE nation_id=? AND name=? FOR UPDATE", n.id, d.name);
            if (Db.count(t, "SELECT COUNT(*) FROM gov_policy_votes WHERE nation_id=? AND department=? AND k=? AND status='open'", n.id, d.name, key) > 0) {
                return 0;
            }
            int id = Db.insert(t, "INSERT INTO gov_policy_votes (nation_id, department, k, v, was, proposer, closes) VALUES (?, ?, ?, ?, ?, ?, ?)", n.id, d.name, key, wanted, was, a.getUniqueId(), closes);
            Db.update(t, "INSERT INTO gov_policy_ballots (vote_id, player, yes) VALUES (?, ?, TRUE)", id, a.getUniqueId());
            return id;
        }), id -> {
            if (id == 0) {
                Msg.err(sender, "The department is already voting on this policy.");
                return;
            }
            Msg.ok(sender, "Put to a vote of the department (#" + id + "). It closes " + Msg.date(closes) + ".");
            String text = esc(a.getName()) + (key.startsWith(Rules.KEY) ? " proposes to " + (wanted.equalsIgnoreCase("on") ? "start " : "end ") + "<white>" + esc(LawRules.rules.label(n, key)) + "</white>" : " proposes to set <white>" + esc(key) + "</white> to <white>" + esc(wanted) + "</white>") + " in the " + esc(d.name) + " department. "
                + "<click:run_command:'/dept vote " + n.group + " " + id + " yes'><green><u>Yes</u></green></click> or <click:run_command:'/dept vote " + n.group + " " + id + " no'><red><u>no</u></red></click>";
            members(n, d).stream().filter(u -> !u.equals(a.getUniqueId())).forEach(u -> plugin.notices().player(u, n, text, true));
            count(n, id);
        });
    }

    /** /dept vote <nation> <vote> <yes|no> */
    void vote(CommandSender sender, Nation n, String[] args) {
        Actor a = Actor.of(sender);
        Integer id = Msg.num(args, 2);
        String choice = Msg.arg(args, 3) == null ? "" : args[3].toLowerCase();
        if (a == null || id == null || !Set.of("yes", "no").contains(choice)) {
            Msg.usage(sender, "/dept vote <nation> <vote number> <yes|no>");
            return;
        }
        plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_policy_votes WHERE id=? AND nation_id=? AND status='open' AND closes > CURRENT_TIMESTAMP", id, n.id), v -> {
            Department d = v == null ? null : n.department(Db.s(v, "department"));
            if (d == null || !members(n, d).contains(a.getUniqueId())) {
                Msg.err(sender, d == null ? "That vote is not open." : "Only people who work in the " + d.name + " department vote on its policies.");
                return;
            }
            plugin.db().query(sender, c -> Db.update(c, "REPLACE INTO gov_policy_ballots (vote_id, player, yes) VALUES (?, ?, ?)", id, a.getUniqueId(), choice.equals("yes")), k -> {
                Msg.ok(sender, "You voted " + choice + ".");
                count(n, id);
            });
        });
    }

    /** Closes a vote once its result is certain or its time is up. */
    private void count(Nation n, int id) {
        plugin.db().query(null, c -> List.of(Db.rows(c, "SELECT *, closes <= CURRENT_TIMESTAMP over_now FROM gov_policy_votes WHERE id=? AND status='open'", id),
            Db.rows(c, "SELECT * FROM gov_policy_ballots WHERE vote_id=?", id)), r -> {
            if (r.get(0).isEmpty()) {
                return;
            }
            Map<String, Object> v = r.get(0).get(0);
            Department d = n.department(Db.s(v, "department"));
            String key = Db.s(v, "k");
            // Only people who still work there count.
            Set<UUID> members = d == null ? Set.of() : members(n, d);
            int yes = 0;
            int no = 0;
            for (Map<String, Object> b : r.get(1)) {
                if (members.contains(Db.u(b, "player"))) {
                    if (Db.b(b, "yes")) {
                        yes++;
                    } else {
                        no++;
                    }
                }
            }
            boolean allowed = d != null && closed(n, d, key) == null && check(n, key, Db.s(v, "v")) == null;
            String result = allowed ? result(yes, no, members.size(), Db.i(v, "over_now") != 0, n.number("quorum_percent")) : "withdrawn";
            if (result == null) {
                return;
            }
            String tally = yes + " to " + no;
            plugin.db().query(null, c -> Db.update(c, "UPDATE gov_policy_votes SET status=?, tally=? WHERE id=? AND status='open'", result, tally, id), changed -> {
                if (changed != 1 || d == null) {
                    return;
                }
                if (result.equals("passed")) {
                    put(n, d, key, Db.s(v, "v"), Db.u(v, "proposer"), "by a vote of " + tally);
                } else {
                    members.forEach(u -> plugin.notices().player(u, n, "The " + esc(d.name) + " department did not change " + esc(key.startsWith(Rules.KEY) ? LawRules.rules.label(n, key) : key) + " (" + (result.equals("failed") ? tally : "withdrawn") + ").", false));
                }
            });
        });
    }

    private void put(Nation n, Department d, String key, String value, UUID by, String how) {
        String error = key.startsWith(Rules.KEY) ? LawRules.rules.set(n, key, value, true) : LawRules.is(key) ? LawRules.set(plugin, n, key, value) : plugin.nations().setSetting(n, key, value);
        if (error != null) {
            return;
        }
        boolean custom = key.startsWith(Rules.KEY);
        plugin.db().exec(c -> Db.log(c, n.id, "POLICY", by, null, d.name + ": " + (custom ? LawRules.say(n, key, value) : key + " = " + value) + ", " + how));
        plugin.announce(n, custom ? "The " + esc(d.name) + " department " + (value.equalsIgnoreCase("on") ? "started " : "ended ") + "<white>" + esc(LawRules.rules.label(n, key)) + "</white> (" + esc(how) + ")."
            : "The " + esc(d.name) + " department set <white>" + esc(key) + "</white> to <white>" + esc(value) + "</white> (" + esc(how) + ").");
    }

    void tick() {
        plugin.db().query(null, c -> Db.rows(c, "SELECT id, nation_id FROM gov_policy_votes WHERE status='open' AND closes <= CURRENT_TIMESTAMP"), due -> {
            for (Map<String, Object> v : due) {
                Nation n = plugin.nations().get(Db.i(v, "nation_id"));
                if (n != null) {
                    count(n, Db.i(v, "id"));
                }
            }
        });
    }

    static String how(Department d) {
        return switch (d.policies) {
            case "vote" -> "changed by a vote of the department";
            case "law" -> "changed only by law";
            default -> "changed by its head";
        };
    }

    /** What is wrong with the legislature's rule about a department's policies, or null. */
    static String ruleError(String field, String value) {
        return switch (field.toLowerCase()) {
            case "policies" -> RULES.contains(value.toLowerCase()) ? null : "policies must be head (the head decides), vote (the department votes) or law (only the legislature).";
            case "reserve", "release" -> AREA.containsKey(value.toLowerCase()) || Set.of("licenses", "immigration", "rules").contains(value.toLowerCase()) ? null : value + " is not a department policy. Choose from " + String.join(", ", AREA.keySet()) + ".";
            default -> null;
        };
    }

    /** For the website: [[setting, jurisdiction], ...]. */
    static String json() {
        List<String> out = new ArrayList<>();
        AREA.forEach((k, j) -> out.add("[\"" + k + "\",\"" + j + "\"]"));
        return "[" + String.join(",", out) + "]";
    }
}
