package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import net.civmc.government.Nations.Role;
import org.bukkit.command.CommandSender;

/**
 * Public defenders and case bonuses.
 *
 * <p>Public defenders are an ordinary office with PUBLIC_DEFENSE (the presets' Public_Defender), so the nation pays
 * them a salary like any other office. With public_defense=automatic every submitted criminal case without counsel
 * gets the least-loaded available defender; with request, the defendant asks with /case defender. Nobody takes more
 * than defender_caseload open cases.
 *
 * <p>Case bonuses are set by law for an office ("casepay Prosecutor 10 within 7 noappeal"): a holder of that office
 * who wins a criminal case earns the amount, optionally only if the case was decided within so many days of
 * submission, and optionally only if nobody appealed. A bonus that depends on there being no appeal waits until the
 * appeal window closes. Prosecutors win with a conviction that stands; defense counsel win with an acquittal, a
 * dismissal or a reversal. Bonuses are owed by the treasury like wages, and each case pays each side at most once.
 */
final class Counsel {

    /** A bonus rule for one office. */
    record Rule(int amount, int withinDays, boolean noAppeal, long since, String text) {

        /** "10", "10 within 7", "10 within 7 noappeal", "10 noappeal". Returns null if it does not parse. */
        static Rule parse(String text, long since) {
            if (text == null) {
                return null;
            }
            String[] w = text.trim().toLowerCase().split("\\s+");
            if (w.length == 0 || !w[0].matches("\\d{1,6}") || Integer.parseInt(w[0]) <= 0) {
                return null;
            }
            int within = 0;
            boolean noAppeal = false;
            for (int i = 1; i < w.length; i++) {
                if (w[i].equals("within") && i + 1 < w.length && w[i + 1].replace("d", "").matches("\\d{1,4}")) {
                    within = Integer.parseInt(w[++i].replace("d", ""));
                } else if (w[i].equals("noappeal") || w[i].equals("no_appeal")) {
                    noAppeal = true;
                } else {
                    return null;
                }
            }
            return new Rule(Integer.parseInt(w[0]), within, noAppeal, since, text.trim());
        }

        String describe() {
            return amount + " per won case" + (withinDays > 0 ? " decided within " + withinDays + " days" : "") + (noAppeal ? " with no appeal" : "");
        }
    }

    static final String SYNTAX = "<amount> [within <days>] [noappeal]";

    private final GovernmentPlugin plugin;
    /** nation id -> role (lower case) -> rule. */
    private final Map<Integer, Map<String, Rule>> rules = new HashMap<>();
    private boolean scanning;

    Counsel(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void load(Connection c) throws SQLException {
        rules.clear();
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_case_pay")) {
            Rule rule = Rule.parse(Db.s(r, "rule_text"), Db.l(r, "since"));
            if (rule != null) {
                rules.computeIfAbsent(Db.i(r, "nation_id"), k -> new LinkedHashMap<>()).put(Db.s(r, "role").toLowerCase(), rule);
            }
        }
    }

    Map<String, Rule> rules(Nation n) {
        return rules.getOrDefault(n.id, Map.of());
    }

    /** Sets or clears ("none") an office's case bonus. Returns an error or null. Used by bills, proposals and AMEND holders. */
    String set(Nation n, String roleName, String text) {
        Role role = n.role(roleName);
        if (role == null || role.isCitizen()) {
            return role == null ? "No role " + roleName + "." : "Case bonuses are for offices, not all citizens.";
        }
        if (text == null || text.isBlank() || text.trim().equalsIgnoreCase("none")) {
            rules.getOrDefault(n.id, new HashMap<>()).remove(role.name.toLowerCase());
            plugin.db().exec(c -> Db.update(c, "DELETE FROM gov_case_pay WHERE nation_id=? AND role=?", n.id, role.name));
            return null;
        }
        long now = System.currentTimeMillis();
        Rule rule = Rule.parse(text, now);
        if (rule == null) {
            return "Case bonus rules look like " + SYNTAX + ", e.g. 10 within 7 noappeal.";
        }
        int cap = n.number("case_bonus_cap");
        if (cap <= 0) {
            return n.group + " does not allow case bonuses (case_bonus_cap is 0).";
        }
        if (rule.amount() > cap) {
            return "No case bonus may exceed " + cap + " (case_bonus_cap).";
        }
        rules.computeIfAbsent(n.id, k -> new LinkedHashMap<>()).put(role.name.toLowerCase(), rule);
        plugin.db().exec(c -> Db.update(c, "REPLACE INTO gov_case_pay (nation_id, role, rule_text, since) VALUES (?, ?, ?, ?)", n.id, role.name, rule.text(), now));
        return null;
    }

    // ------------------------------------------------------------------ public defenders

    private static final String OPEN = "('draft','filed','assigned','in_session')";

    /** Called when a criminal case is submitted. */
    void onSubmitted(Nation n, int caseId) {
        if (!n.setting("public_defense").equals("automatic")) {
            return;
        }
        plugin.db().query(null, c -> Db.row(c, "SELECT * FROM gov_cases WHERE id=?", caseId), cs -> {
            if (cs != null && "trial".equals(cs.get("kind")) && cs.get("counsel") == null) {
                assign(n, cs, null);
            }
        });
    }

    /** /case defender: the defendant asks for a public defender. */
    void request(CommandSender sender, Actor p, Nation n, Map<String, Object> cs) {
        if (p == null || !p.getUniqueId().equals(Db.u(cs, "defendant")) || !"trial".equals(cs.get("kind"))) {
            Msg.err(sender, "The defendant in a criminal case can ask for a public defender: /case defender <id>");
            return;
        }
        if (n.setting("public_defense").equals("off")) {
            Msg.err(sender, n.group + " does not provide public defenders. Choose counsel with /case counsel.");
            return;
        }
        if (!Set.of("draft", "filed", "assigned", "in_session").contains(Db.s(cs, "status"))) {
            Msg.err(sender, "Case #" + Db.i(cs, "id") + " is no longer open.");
            return;
        }
        if (cs.get("counsel") != null) {
            Msg.err(sender, "You already have counsel (" + Msg.name(Db.s(cs, "counsel")) + "). /case counsel " + Db.i(cs, "id") + " self, then ask again.");
            return;
        }
        assign(n, cs, sender);
    }

    private void assign(Nation n, Map<String, Object> cs, CommandSender reply) {
        int caseId = Db.i(cs, "id");
        Set<UUID> pool = new java.util.LinkedHashSet<>(plugin.nations().holdersOf(n, Perm.PUBLIC_DEFENSE));
        for (String key : List.of("defendant", "prosecutor", "judge")) {
            if (cs.get(key) != null) {
                pool.remove(Db.u(cs, key));
            }
        }
        pool.removeIf(u -> plugin.prisons().isConfined(u) || plugin.land().partners(u, Db.u(cs, "prosecutor")));
        if (pool.isEmpty()) {
            Msg.err(reply, "No public defender is available in " + n.group + ".");
            notifyNone(n, cs);
            return;
        }
        int max = Math.max(1, n.number("defender_caseload"));
        plugin.db().query(reply, c -> {
            Map<String, Integer> load = new HashMap<>();
            for (Map<String, Object> r : Db.rows(c, "SELECT counsel, COUNT(*) k FROM gov_cases WHERE nation_id=? AND public_defender=TRUE AND counsel IS NOT NULL AND status IN " + OPEN
                + " GROUP BY counsel", n.id)) {
                load.put(Db.s(r, "counsel"), Db.i(r, "k"));
            }
            UUID chosen = null;
            int best = Integer.MAX_VALUE;
            List<UUID> shuffled = new ArrayList<>(pool);
            java.util.Collections.shuffle(shuffled);
            for (UUID u : shuffled) {
                int k = load.getOrDefault(u.toString(), 0);
                if (k < max && k < best) {
                    chosen = u;
                    best = k;
                }
            }
            if (chosen == null) {
                return null;
            }
            return Db.update(c, "UPDATE gov_cases SET counsel=?, public_defender=TRUE WHERE id=? AND counsel IS NULL AND status IN " + OPEN, chosen, caseId) == 1 ? chosen : null;
        }, chosen -> {
            if (chosen == null) {
                Msg.err(reply, "Every public defender in " + n.group + " already has " + max + " open cases (defender_caseload).");
                notifyNone(n, cs);
                return;
            }
            plugin.db().exec(c -> Db.log(c, n.id, "PUBLIC_DEFENDER", chosen, Db.u(cs, "defendant"), "Case #" + caseId + ": " + Msg.name(chosen) + " assigned as public defender"));
            plugin.notices().player(chosen, n, "You are assigned as public defender for " + esc(Msg.name(Db.s(cs, "defendant"))) + " in case #" + caseId + ". /case view " + caseId, true);
            plugin.notices().player(Db.u(cs, "defendant"), n, "<white>" + esc(Msg.name(chosen)) + "</white> is your public defender in case #" + caseId
                + ". You may still choose your own counsel with /case counsel " + caseId + " <lawyer>.", true);
            Msg.ok(reply, Msg.name(chosen) + " is assigned as public defender.");
        });
    }

    private void notifyNone(Nation n, Map<String, Object> cs) {
        plugin.notices().player(Db.u(cs, "defendant"), n, "No public defender could be assigned in case #" + Db.i(cs, "id")
            + " yet. Ask again later with /case defender " + Db.i(cs, "id") + ", or choose counsel with /case counsel.", false);
    }

    // ------------------------------------------------------------------ bonuses

    /** The best bonus a player earns through an office they hold, if any. */
    private Map.Entry<String, Rule> ruleFor(Nation n, UUID player, long decidedAt) {
        Map.Entry<String, Rule> best = null;
        for (Map.Entry<String, Rule> e : rules(n).entrySet()) {
            Role role = n.role(e.getKey());
            if (role != null && role.holders.contains(player) && e.getValue().since() <= decidedAt
                && (best == null || e.getValue().amount() > best.getValue().amount())) {
                best = e;
            }
        }
        return best;
    }

    /** Every minute: record bonuses for newly decided cases, then pay the ones whose conditions are met. */
    void tick() {
        if (scanning || rules.values().stream().allMatch(Map::isEmpty)) {
            return;
        }
        scanning = true;
        plugin.db().query(null, c -> Db.rows(c, "SELECT * FROM gov_cases WHERE kind='trial' AND award_round=0 AND submitted_at IS NOT NULL"
            + " AND status IN ('verdict','sentenced','closed','dismissed','reversed','pardoned') LIMIT 200"), cases -> {
            scanning = false;
            List<Object[]> earnings = new ArrayList<>();
            List<Integer> seen = new ArrayList<>();
            for (Map<String, Object> cs : cases) {
                seen.add(Db.i(cs, "id"));
                Nation n = plugin.nations().get(Db.i(cs, "nation_id"));
                if (n == null || rules(n).isEmpty() || n.number("case_bonus_cap") <= 0) {
                    continue;
                }
                String status = Db.s(cs, "status");
                String verdict = Db.s(cs, "verdict");
                boolean convicted = "guilty".equals(verdict) && !Set.of("reversed", "pardoned").contains(status);
                boolean acquitted = "not_guilty".equals(verdict) || Set.of("dismissed", "reversed").contains(status);
                long decided = Db.t(cs, "verdict_at") != null ? Db.t(cs, "verdict_at").getTime() : Db.t(cs, "updated").getTime();
                long took = decided - Db.t(cs, "submitted_at").getTime();
                for (String side : List.of("prosecution", "defense")) {
                    boolean won = side.equals("prosecution") ? convicted : acquitted;
                    UUID who = Db.u(cs, side.equals("prosecution") ? "prosecutor" : "counsel");
                    Map.Entry<String, Rule> rule = won && who != null ? ruleFor(n, who, decided) : null;
                    if (rule == null || (rule.getValue().withinDays() > 0 && took > rule.getValue().withinDays() * 86_400_000L)) {
                        continue;
                    }
                    long eligible = rule.getValue().noAppeal() ? decided + n.number("appeal_window_hours") * 3_600_000L : 0;
                    int amount = Math.min(rule.getValue().amount(), n.number("case_bonus_cap"));
                    earnings.add(new Object[] {Db.i(cs, "id"), side, who, n.role(rule.getKey()).name, rule.getValue().text(), amount, eligible});
                }
            }
            if (seen.isEmpty()) {
                return;
            }
            plugin.db().exec(c -> Db.transaction(c, db -> {
                for (int id : seen) {
                    Db.update(db, "UPDATE gov_cases SET award_round=1 WHERE id=? AND award_round=0", id);
                }
                for (Object[] e : earnings) {
                    Db.update(db, "INSERT IGNORE INTO gov_case_earnings (case_id, side, player, role, rule_text, amount, eligible_at, state) VALUES (?, ?, ?, ?, ?, ?, ?, 'pending')", e);
                }
                return null;
            }));
        });
        pay();
    }

    private void pay() {
        long now = System.currentTimeMillis();
        plugin.db().query(null, c -> {
            List<Map<String, Object>> due = Db.rows(c, """
                SELECT e.*, cs.nation_id, cs.status, cs.verdict, (SELECT COUNT(*) FROM gov_cases a WHERE a.parent_id=e.case_id) appeals
                FROM gov_case_earnings e JOIN gov_cases cs ON cs.id=e.case_id WHERE e.state='pending' AND e.eligible_at<=? LIMIT 100""", now);
            List<Map<String, Object>> payable = new ArrayList<>();
            for (Map<String, Object> e : due) {
                Rule rule = Rule.parse(Db.s(e, "rule_text"), 0);
                boolean reversed = "prosecution".equals(Db.s(e, "side")) && Set.of("reversed", "pardoned").contains(Db.s(e, "status"));
                boolean appealed = rule != null && rule.noAppeal() && Db.i(e, "appeals") > 0;
                String next = rule == null || reversed || appealed ? "void" : "paid";
                // Claim the row first, so a slow tick or a restart can never pay it twice.
                if (Db.update(c, "UPDATE gov_case_earnings SET state=? WHERE case_id=? AND side=? AND state='pending'", next, Db.i(e, "case_id"), Db.s(e, "side")) == 1
                    && next.equals("paid")) {
                    payable.add(e);
                }
            }
            return payable;
        }, payable -> {
            for (Map<String, Object> e : payable) {
                Nation n = plugin.nations().get(Db.i(e, "nation_id"));
                UUID who = Db.u(e, "player");
                if (n == null) {
                    continue;
                }
                plugin.treasury().accrue(n, "casebonus:" + Db.i(e, "case_id") + ":" + Db.s(e, "side"), "case_bonus", who, Db.i(e, "amount"),
                    Db.s(e, "role") + " bonus for case #" + Db.i(e, "case_id"), () -> plugin.treasury().payNowOrOwe(n, who, "case bonus for case #" + Db.i(e, "case_id")));
            }
        });
    }

    // ------------------------------------------------------------------ /payroll bonus

    void bonusCommand(CommandSender sender, Actor a, Nation n, String[] args) {
        if (args.length < 3) {
            StringBuilder out = new StringBuilder("<gold>Case bonuses in " + esc(n.group) + "</gold> <gray>(cap " + n.number("case_bonus_cap") + ")");
            if (rules(n).isEmpty()) {
                out.append("\n<gray>None. Set by law: /bill action <bill> casepay <role> ").append(esc(SYNTAX));
            }
            rules(n).forEach((role, rule) -> out.append("\n<white>").append(esc(n.role(role) == null ? role : n.role(role).name)).append("</white> <gray>").append(esc(rule.describe())));
            Msg.send(sender, out.toString());
            return;
        }
        if (a == null || !plugin.nations().has(n, a.getUniqueId(), Perm.AMEND)) {
            Msg.err(sender, "Case bonuses are set by law: /bill action <bill> casepay " + args[2] + " " + SYNTAX + "  (or by an AMEND holder)");
            return;
        }
        String error = set(n, args[2], Msg.rest(args, 3));
        if (error != null) {
            Msg.err(sender, error);
            return;
        }
        plugin.db().exec(c -> Db.log(c, n.id, "CASE_BONUS", a.getUniqueId(), null, args[2] + ": " + (Msg.rest(args, 3).isEmpty() ? "none" : Msg.rest(args, 3))));
        Msg.ok(sender, "Case bonus for " + args[2] + " updated.");
    }
}
