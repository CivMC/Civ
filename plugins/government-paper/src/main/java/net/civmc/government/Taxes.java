package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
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
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import vg.civcraft.mc.namelayer.GroupManager;
import vg.civcraft.mc.namelayer.group.Group;

/**
 * Taxes. Each nation's tax code is a set of rules set by law (bill actions, or directly by AMEND holders):
 * <ul>
 *   <li>income.brackets: progressive brackets on wages per payday, e.g. "0:0,50:10,200:20" (from 50 up, 10%...),
 *       withheld at payday</li>
 *   <li>head.amount: a flat tax on every citizen each tax period</li>
 *   <li>property.method (flat|area|value) with property.rate.&lt;zone&gt; or property.rate: per plot, per 100 square
 *       blocks, or a percent of assessed value</li>
 *   <li>business.flat and business.revenue_percent: per registered business, and on revenue it reports</li>
 *   <li>exempt.roles: offices that pay no personal taxes</li>
 *   <li>period.hours: how often taxes are collected, if the constitution leaves that to the law</li>
 * </ul>
 * Each tax period produces tax bills. Depending on the constitution they are taken from inventories automatically
 * (immediately if online, otherwise on next join), collected in person by tax collectors (who earn a commission), or
 * both. Unpaid bills become delinquent after the grace period, which can trigger a warrant.
 */
final class Taxes implements Listener {

    static final Set<String> KEYS = Set.of("income.brackets", "head.amount", "property.method", "property.rate", "business.flat",
        "business.revenue_percent", "exempt.roles", "period.hours");
    static final Set<String> ZONES = Set.of("residential", "commercial", "industrial", "agricultural", "government", "military", "public");

    private final GovernmentPlugin plugin;
    private final Map<Integer, Map<String, String>> rules = new HashMap<>();
    /** The latest tax period of each nation: its number and the hour (since 1970) it began. */
    private final Map<Integer, long[]> latest = new HashMap<>();

    Taxes(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void load(Connection c) throws SQLException {
        rules.clear();
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_tax_rules")) {
            rules.computeIfAbsent(Db.i(r, "nation_id"), k -> new LinkedHashMap<>()).put(Db.s(r, "k"), Db.s(r, "v"));
        }
        latest.clear();
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_runs WHERE kind='tax' ORDER BY ran")) {
            // Periods used to be numbered by dividing the time by the period's length; now the number is the hour it began.
            long period = ((Number) r.get("period")).longValue();
            latest.put(Db.i(r, "nation_id"), new long[] {period, period > 200_000 ? period : Db.t(r, "ran").getTime() / HOUR});
        }
    }

    private static final long HOUR = 3_600_000L;

    /** How often taxes are collected: by tax law where the constitution allows that, otherwise by the constitution. */
    int hours(Nation n) {
        int byLaw = n.flag("tax_period_by_law") ? num(n, "period.hours") : 0;
        return Math.max(1, byLaw > 0 ? byLaw : n.number("tax_period_hours"));
    }

    /** The number of the tax period we are in. A new length counts from the last collection, so changing it never bills twice. */
    long period(Nation n) {
        return period(latest.get(n.id), System.currentTimeMillis() / HOUR, hours(n));
    }

    static long period(long[] last, long now, int hours) {
        if (last == null) {
            return now;
        }
        long passed = now - last[1];
        return passed < hours ? last[0] : last[1] + passed / hours * hours;
    }

    Map<String, String> rules(Nation n) {
        return rules.getOrDefault(n.id, Map.of());
    }

    private int num(Nation n, String key) {
        try {
            return Integer.parseInt(rules(n).getOrDefault(key, "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** What is wrong with a tax rule (value "none" clears it), or null. */
    String error(Nation n, String key, String value) {
        String k = key.toLowerCase();
        boolean zoneRate = k.startsWith("property.rate.") && ZONES.contains(k.substring(14));
        if (!KEYS.contains(k) && !zoneRate) {
            return "Tax rules: " + String.join(", ", KEYS) + ", property.rate.<zone> (zones: " + String.join(", ", ZONES) + ").";
        }
        int cap = n.number("tax_max_percent");
        if (!value.equalsIgnoreCase("none")) {
            switch (k) {
                case "income.brackets" -> {
                    if (parseBrackets(value) == null) {
                        return "Brackets look like 0:0,50:10,200:20 (threshold:percent, ascending).";
                    }
                    if (parseBrackets(value).stream().anyMatch(b -> b[1] > cap)) {
                        return "No bracket may exceed the constitutional cap of " + cap + "% (tax_max_percent).";
                    }
                }
                case "property.method" -> {
                    if (!Set.of("flat", "area", "value").contains(value.toLowerCase())) {
                        return "property.method is flat, area or value.";
                    }
                }
                case "period.hours" -> {
                    if (!n.flag("tax_period_by_law")) {
                        return "The constitution decides how often taxes are collected (tax_period_by_law).";
                    }
                    int least = Math.max(1, n.number("tax_period_min_hours"));
                    if (!value.matches("\\d{1,4}") || Integer.parseInt(value) < least || Integer.parseInt(value) > 8760) {
                        return "Taxes can be collected every " + least + " to 8760 hours (tax_period_min_hours).";
                    }
                }
                case "exempt.roles" -> {
                    for (String r : value.split(",")) {
                        if (n.role(r.trim()) == null) {
                            return "No role " + r + ".";
                        }
                    }
                    if (value.split(",").length > n.number("max_exempt_roles")) {
                        return "A tax law may exempt at most " + n.number("max_exempt_roles") + " offices (max_exempt_roles).";
                    }
                }
                default -> {
                    if (!value.matches("\\d{1,6}")) {
                        return k + " must be a whole number.";
                    }
                    boolean percent = k.equals("business.revenue_percent") || (k.startsWith("property.rate") && rules(n).getOrDefault("property.method", "flat").equals("value"));
                    if (percent && Integer.parseInt(value) > cap) {
                        return "Rates may not exceed the constitutional cap of " + cap + "% (tax_max_percent).";
                    }
                    if (k.startsWith("property.rate")) {
                        java.util.List<Integer> rates = new ArrayList<>();
                        for (String z : ZONES) {
                            String zk = "property.rate." + z;
                            String zv = zk.equals(k) ? value : rules(n).get(zk);
                            if (zv != null && zv.matches("\\d+") && Integer.parseInt(zv) > 0) {
                                rates.add(Integer.parseInt(zv));
                            }
                        }
                        int ratio = n.number("tax_zone_max_ratio");
                        if (rates.size() > 1 && java.util.Collections.max(rates) > ratio * java.util.Collections.min(rates)) {
                            return "Zone rates may differ by at most " + ratio + "x (tax_zone_max_ratio); this would single out a zone.";
                        }
                    }
                }
            }
        }
        return null;
    }

    /** Validates and sets a tax rule (value "none" clears it). Returns an error or null. */
    String set(Nation n, String key, String value) {
        String k = key.toLowerCase();
        String error = k.startsWith("rent.") ? Rent.error(n, key, value) : LawRules.is(k) ? value.equals("none") ? null : LawRules.error(n, k, value) : error(n, key, value);
        if (error != null) {
            return error;
        }
        Map<String, String> map = rules.computeIfAbsent(n.id, x -> new LinkedHashMap<>());
        if (value.equalsIgnoreCase("none")) {
            map.remove(k);
            plugin.db().exec(c -> Db.update(c, "DELETE FROM gov_tax_rules WHERE nation_id=? AND k=?", n.id, k));
        } else {
            String v = k.equals("property.method") ? value.toLowerCase() : value;
            map.put(k, v);
            plugin.db().exec(c -> Db.update(c, "REPLACE INTO gov_tax_rules (nation_id, k, v) VALUES (?, ?, ?)", n.id, k, v));
        }
        return null;
    }

    static List<int[]> parseBrackets(String spec) {
        List<int[]> out = new ArrayList<>();
        int last = -1;
        for (String part : spec.split(",")) {
            String[] kv = part.trim().split(":");
            if (kv.length != 2 || !kv[0].matches("\\d{1,7}") || !kv[1].matches("\\d{1,3}")) {
                return null;
            }
            int threshold = Integer.parseInt(kv[0]);
            if (threshold <= last) {
                return null;
            }
            last = threshold;
            out.add(new int[] {threshold, Integer.parseInt(kv[1])});
        }
        return out.isEmpty() ? null : out;
    }

    /** Marginal tax on an amount under the brackets. */
    static int marginal(List<int[]> brackets, int amount) {
        double tax = 0;
        for (int i = 0; i < brackets.size(); i++) {
            int from = brackets.get(i)[0];
            int to = i + 1 < brackets.size() ? brackets.get(i + 1)[0] : Integer.MAX_VALUE;
            if (amount > from) {
                tax += (Math.min(amount, to) - from) * brackets.get(i)[1] / 100.0;
            }
        }
        return (int) Math.floor(tax);
    }

    boolean exempt(Nation n, UUID player) {
        String list = rules(n).get("exempt.roles");
        if (list == null) {
            return false;
        }
        for (String r : list.split(",")) {
            Role role = n.role(r.trim());
            if (role != null && plugin.nations().holds(n, role, player)) {
                return true;
            }
        }
        return false;
    }

    int incomeTax(Nation n, UUID player, int gross) {
        List<int[]> brackets = parseBrackets(rules(n).getOrDefault("income.brackets", ""));
        return brackets == null || exempt(n, player) ? 0 : marginal(brackets, gross);
    }

    int propertyTax(Nation n, Land.Plot plot) {
        String method = rules(n).getOrDefault("property.method", "flat");
        String zoneKey = "property.rate." + plot.zone;
        int rate = rules(n).containsKey(zoneKey) ? num(n, zoneKey) : num(n, "property.rate");
        return switch (method) {
            case "area" -> (int) Math.floor(plot.area() / 100.0 * rate);
            case "value" -> (int) Math.floor(plot.value * rate / 100.0);
            default -> rate;
        };
    }

    // ------------------------------------------------------------------ assessment

    /** Whether the tax code has any tax that produces bills (income tax is withheld at payday instead). */
    boolean assessable(Nation n) {
        Map<String, String> r = rules(n);
        return num(n, "head.amount") > 0 || num(n, "business.flat") > 0 || num(n, "business.revenue_percent") > 0
            || r.keySet().stream().anyMatch(k -> k.startsWith("property.rate"));
    }

    /**
     * Creates this period's tax bills. The automatic run happens once per period; a manual run by the treasury can top
     * up the same period after new taxes are passed. Bills are unique per payer, kind and period, so nobody is charged
     * twice.
     */
    void assess(Nation n, CommandSender reply) {
        long period = period(n);
        Map<String, Integer> bills = new LinkedHashMap<>(); // "uuid|kind" -> amount
        Map<String, String> details = new HashMap<>();
        int head = num(n, "head.amount");
        if (head > 0) {
            for (UUID u : plugin.nations().citizens(n)) {
                if (!exempt(n, u)) {
                    bills.merge(u + "|head", head, Integer::sum);
                    details.put(u + "|head", "head tax");
                }
            }
            plugin.immigration().taxed(n).forEach((u, percent) -> {
                int share = (int) Math.ceil(head * percent / 100.0);
                if (!exempt(n, u) && bills.putIfAbsent(u + "|head", share) == null) {
                    details.put(u + "|head", "head tax for permit holders");
                }
            });
        }
        for (Land.Plot plot : plugin.land().plots(n)) {
            UUID payer = plugin.land().taxpayer(plot);
            int tax = payer == null || exempt(n, payer) ? 0 : propertyTax(n, plot);
            if (tax > 0) {
                bills.merge(payer + "|property", tax, Integer::sum);
                details.merge(payer + "|property", "plot #" + plot.id, (a, b) -> a + ", " + b);
            }
        }
        int flat = num(n, "business.flat");
        int revenuePercent = num(n, "business.revenue_percent");
        boolean manual = reply != null;
        boolean[] firstRun = {false};
        plugin.db().query(reply, c -> {
            firstRun[0] = Db.update(c, "INSERT IGNORE INTO gov_runs (nation_id, kind, period) VALUES (?, 'tax', ?)", n.id, period) > 0;
            if (!firstRun[0] && !manual) {
                return null;
            }
            for (Map<String, Object> b : Db.rows(c, "SELECT * FROM gov_businesses WHERE nation_id=? AND status='active'", n.id)) {
                if (Db.count(c, "SELECT COUNT(*) FROM gov_tax_bills WHERE nation_id=? AND period=? AND payer=? AND kind='business'", n.id, period, Db.s(b, "owner")) > 0) {
                    continue;
                }
                int revenue = Db.count(c, "SELECT COALESCE(SUM(revenue),0) FROM gov_business_reports WHERE business_id=? AND period IS NULL", Db.i(b, "id"));
                Db.update(c, "UPDATE gov_business_reports SET period=? WHERE business_id=? AND period IS NULL", period, Db.i(b, "id"));
                int tax = flat + (int) Math.floor(revenue * revenuePercent / 100.0);
                if (tax > 0) {
                    String key = Db.s(b, "owner") + "|business";
                    bills.merge(key, tax, Integer::sum);
                    details.merge(key, Db.s(b, "name") + " (revenue " + revenue + ")", (x, y) -> x + ", " + y);
                }
            }
            Timestamp due = new Timestamp(System.currentTimeMillis() + n.number("tax_grace_hours") * 3_600_000L);
            int count = 0;
            for (Map.Entry<String, Integer> e : bills.entrySet()) {
                String[] k = e.getKey().split("\\|");
                count += Db.update(c, "INSERT IGNORE INTO gov_tax_bills (nation_id, period, payer, kind, amount, status, detail, due) VALUES (?, ?, ?, ?, ?, 'unpaid', ?, ?)",
                    n.id, period, k[0], k[1], e.getValue(), details.get(e.getKey()), due);
            }
            Db.log(c, n.id, "TAX_ASSESSED", null, null, count + " tax bills, " + bills.values().stream().mapToInt(Integer::intValue).sum() + " total");
            return count;
        }, count -> {
            if (latest.getOrDefault(n.id, new long[1])[0] != period) {
                latest.put(n.id, new long[] {period, period});
            }
            if (count == null) {
                return;
            }
            Msg.ok(reply, "Assessed " + count + " tax bills.");
            for (String key : bills.keySet()) {
                UUID payer = UUID.fromString(key.split("\\|")[0]);
                plugin.notices().player(payer, n, "Your " + key.split("\\|")[1] + " tax this period is " + Treasury.money(n, bills.get(key))
                    + (n.setting("tax_collection").equals("collectors") ? ". A tax collector will come for it, or pay with /tax pay." : "."), true);
            }
            if (!n.setting("tax_collection").equals("collectors")) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    autoCollect(p);
                }
            }
        });
    }

    /** Takes unpaid taxes from a player's inventory, for nations that collect automatically. */
    void autoCollect(Player p) {
        plugin.db().query(null, c -> Db.rows(c, "SELECT * FROM gov_tax_bills WHERE payer=? AND status IN ('unpaid','delinquent') ORDER BY id", p.getUniqueId()), rows -> {
            for (Map<String, Object> b : rows) {
                Nation n = plugin.nations().get(Db.i(b, "nation_id"));
                if (n != null && n.active() && !n.setting("tax_collection").equals("collectors")) {
                    pay(n, p, b, null, null);
                }
            }
        });
    }

    /** Moves tax from the payer's inventory into the treasury. collector (nullable) earns the commission. */
    private void pay(Nation n, Player payer, Map<String, Object> bill, Player collector, CommandSender reply) {
        int id = Db.i(bill, "id");
        int remaining = Db.i(bill, "amount") - Db.i(bill, "paid");
        if (remaining <= 0) {
            return;
        }
        plugin.treasury().collectFrom(n, payer, remaining, "tax_" + Db.s(bill, "kind"), Db.s(bill, "kind") + " tax bill #" + id + " from " + payer.getName()
            + (collector == null ? "" : ", collected by " + collector.getName()), "tax:" + id + ":" + Db.i(bill, "paid"), moved -> {
            if (moved == 0) {
                if (reply != null) {
                    Msg.err(reply, payer.getName() + " has nothing to pay with, or the treasury vaults are full.");
                }
                return;
            }
            boolean done = moved >= remaining;
            plugin.db().exec(c -> Db.update(c, "UPDATE gov_tax_bills SET paid=paid+?, status=IF(paid>=amount,'paid',status) WHERE id=?", moved, id));
            Msg.send(payer, "<gold>[" + esc(n.group) + "]</gold> " + Treasury.money(n, moved) + " was taken for your " + Db.s(bill, "kind") + " tax"
                + (done ? "." : "; " + Treasury.money(n, remaining - moved) + " is still owed."));
            if (collector != null) {
                int commission = (int) Math.floor(moved * n.number("tax_collector_commission") / 100.0);
                Msg.ok(collector, "Collected " + Treasury.money(n, moved) + " from " + payer.getName() + (commission > 0 ? "; your commission is " + Treasury.money(n, commission) : "") + ".");
                if (commission > 0) {
                    plugin.treasury().accrue(n, "commission:" + id + ":" + Db.i(bill, "paid"), "commission", collector.getUniqueId(), commission,
                        "Commission on tax bill #" + id, () -> plugin.treasury().payNowOrOwe(n, collector.getUniqueId(), "tax collection commission"));
                }
            } else if (reply != null) {
                Msg.ok(reply, "Paid " + Treasury.money(n, moved) + ".");
            }
        });
    }

    /** Every minute: assess new periods and mark delinquent bills. */
    void tick() {
        for (Nation n : plugin.nations().all()) {
            if (!n.active() || !n.ratified || !n.flag("tax_enabled") || !assessable(n)) {
                continue;
            }
            long[] last = latest.get(n.id);
            if (last == null || last[0] != period(n)) {
                assess(n, null);
            }
        }
        plugin.db().query(null, c -> {
            List<Map<String, Object>> late = Db.rows(c, "SELECT * FROM gov_tax_bills WHERE status='unpaid' AND due < CURRENT_TIMESTAMP");
            for (Map<String, Object> b : late) {
                Db.update(c, "UPDATE gov_tax_bills SET status='delinquent' WHERE id=?", Db.i(b, "id"));
            }
            return late;
        }, late -> {
            for (Map<String, Object> b : late) {
                Nation n = plugin.nations().get(Db.i(b, "nation_id"));
                if (n != null && n.active() && n.setting("tax_delinquency_action").equals("warrant")) {
                    plugin.justice().issueWarrant(n, Db.u(b, "payer"), null, "Delinquent " + Db.s(b, "kind") + " tax (bill #" + Db.i(b, "id") + ")");
                }
            }
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline()) {
                autoCollect(p);
            }
        }, 100L);
    }

    // ------------------------------------------------------------------ /tax

    void command(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor a = Actor.of(sender);
        switch (sub) {
            case "rules" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null) {
                    return;
                }
                StringBuilder out = new StringBuilder("<gold>Tax code of " + esc(n.group) + "</gold> <gray>every " + hours(n) + "h, collected "
                    + n.setting("tax_collection") + (n.flag("tax_enabled") ? "" : ", DISABLED"));
                Map<String, String> taxes = new LinkedHashMap<>(rules(n));
                taxes.keySet().removeIf(LawRules::notTax);
                if (taxes.isEmpty()) {
                    out.append("\n<gray>No taxes are levied.");
                }
                taxes.forEach((k, v) -> out.append("\n<white>").append(esc(k)).append("</white> = <yellow>").append(esc(v)).append("</yellow>"));
                Msg.send(sender, out.toString());
            }
            case "set" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null || a == null) {
                    return;
                }
                if (args.length < 4) {
                    Msg.usage(sender, "/tax set <nation> <rule> <value|none>");
                    return;
                }
                if (!plugin.nations().has(n, a.getUniqueId(), Perm.AMEND)) {
                    Msg.err(sender, "Taxes are set by law: /bill action <bill> taxset " + args[2] + " " + args[3] + "  (or by an AMEND holder)");
                    return;
                }
                String error = LawRules.notTax(args[2].toLowerCase()) ? "That is not a tax. Rent limits: /plot limit, licences: /license set, permits: /immigration set." : set(n, args[2], args[3]);
                if (error != null) {
                    Msg.err(sender, error);
                    return;
                }
                plugin.db().exec(c -> Db.log(c, n.id, "TAX_RULE", a.getUniqueId(), null, args[2] + " = " + args[3]));
                plugin.announce(n, "Tax rule changed: <white>" + esc(args[2]) + " = " + esc(args[3]) + "</white>");
            }
            case "bills" -> {
                if (a == null) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_tax_bills WHERE payer=? ORDER BY id DESC LIMIT 15", a.getUniqueId()), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Your tax bills</gold>");
                    for (Map<String, Object> b : rows) {
                        Nation n = plugin.nations().get(Db.i(b, "nation_id"));
                        out.append("\n<white>#").append(Db.i(b, "id")).append(" ").append(Db.s(b, "kind")).append("</white> <gray>").append(esc(n == null ? "?" : n.group))
                            .append(": ").append(Db.i(b, "paid")).append("/").append(Db.i(b, "amount")).append(", ").append(Db.s(b, "status"))
                            .append(Db.s(b, "detail") == null ? "" : " (" + esc(Db.s(b, "detail")) + ")");
                    }
                    Msg.send(sender, out.toString());
                });
            }
            case "owed" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null || a == null || !(plugin.nations().has(n, a.getUniqueId(), Perm.COLLECT_TAX) || plugin.nations().has(n, a.getUniqueId(), Perm.TREASURER))) {
                    if (n != null) {
                        Msg.err(sender, "Tax rolls are for collectors and the treasury.");
                    }
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT payer, SUM(amount-paid) owed, MAX(status='delinquent') late FROM gov_tax_bills WHERE nation_id=? AND status IN ('unpaid','delinquent') GROUP BY payer ORDER BY owed DESC LIMIT 25", n.id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Unpaid taxes in " + esc(n.group) + "</gold>");
                    rows.forEach(r -> out.append("\n").append(Db.i(r, "late") == 1 ? "<red>" : "<white>").append(esc(Msg.name(Db.s(r, "payer")))).append(" ")
                        .append(Treasury.money(n, Db.l(r, "owed"))).append(Db.i(r, "late") == 1 ? " (delinquent)</red>" : "</white>"));
                    Msg.send(sender, out.toString());
                });
            }
            case "pay" -> {
                Player p = a == null ? null : a.ingame();
                if (p == null) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_tax_bills WHERE payer=? AND status IN ('unpaid','delinquent') ORDER BY id", p.getUniqueId()), rows -> {
                    if (rows.isEmpty()) {
                        Msg.ok(sender, "You owe no taxes.");
                    }
                    for (Map<String, Object> b : rows) {
                        Nation n = plugin.nations().get(Db.i(b, "nation_id"));
                        if (n != null) {
                            pay(n, p, b, null, sender);
                        }
                    }
                });
            }
            case "collect" -> {
                Player collector = a == null ? null : a.ingame();
                UUID target = Msg.uuid(Msg.arg(args, 1));
                Player payer = target == null ? null : Bukkit.getPlayer(target);
                if (collector == null) {
                    return;
                }
                if (payer == null || !payer.getWorld().equals(collector.getWorld()) || payer.getLocation().distance(collector.getLocation()) > 50) {
                    Msg.err(sender, "The taxpayer must be online and near you: /tax collect <player>");
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_tax_bills WHERE payer=? AND status IN ('unpaid','delinquent') ORDER BY id", target), rows -> {
                    int handled = 0;
                    for (Map<String, Object> b : rows) {
                        Nation n = plugin.nations().get(Db.i(b, "nation_id"));
                        if (n == null || !plugin.nations().has(n, collector.getUniqueId(), Perm.COLLECT_TAX) || n.setting("tax_collection").equals("automatic")) {
                            continue;
                        }
                        if (payer.getLocation().distance(collector.getLocation()) > n.number("tax_collector_range")) {
                            Msg.err(sender, "Stand within " + n.number("tax_collector_range") + " blocks of " + payer.getName() + ".");
                            return;
                        }
                        handled++;
                        pay(n, payer, b, collector, sender);
                    }
                    if (handled == 0) {
                        Msg.err(sender, payer.getName() + " owes nothing you are authorised to collect.");
                    }
                });
            }
            case "waive" -> {
                Integer id = Msg.num(args, 1);
                if (id == null || a == null) {
                    Msg.usage(sender, "/tax waive <bill>");
                    return;
                }
                plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_tax_bills WHERE id=? AND status IN ('unpaid','delinquent')", id), b -> {
                    Nation n = b == null ? null : plugin.nations().get(Db.i(b, "nation_id"));
                    if (n == null) {
                        Msg.err(sender, "No open tax bill #" + id + ".");
                        return;
                    }
                    if (Nations.fenced(sender, n)) {
                        return;
                    }
                    if (!plugin.nations().has(n, a.getUniqueId(), Perm.PARDON) && !plugin.nations().check(a, n, Perm.TREASURER)) {
                        return;
                    }
                    if (a.getUniqueId().toString().equals(Db.s(b, "payer"))) {
                        Msg.err(sender, "You cannot waive your own taxes.");
                        return;
                    }
                    plugin.db().exec(c -> {
                        Db.update(c, "UPDATE gov_tax_bills SET status='waived' WHERE id=?", id);
                        Db.log(c, n.id, "TAX_WAIVED", a.getUniqueId(), Db.u(b, "payer"), "Bill #" + id + " waived");
                    });
                    Msg.ok(sender, "Waived.");
                });
            }
            case "run" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n != null && plugin.nations().check(a, n, Perm.TREASURER)) {
                    assess(n, sender);
                }
            }
            default -> Msg.usage(sender, "/tax rules <nation>", "/tax set <nation> <rule> <value|none>  (AMEND; otherwise by bill: taxset)",
                "/tax bills  |  /tax pay  (pay your own bills now)", "Collectors: /tax collect <player>, /tax owed <nation>",
                "Treasury: /tax run <nation> (assess now), /tax waive <bill>",
                "Rules: income.brackets 0:0,50:10,200:20 | head.amount 5 | property.method flat|area|value | property.rate[.<zone>] 3",
                "       business.flat 10 | business.revenue_percent 5 | exempt.roles Monarch,Judge");
        }
    }
}
