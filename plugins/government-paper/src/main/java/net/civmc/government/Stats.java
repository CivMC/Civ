package net.civmc.government;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import net.civmc.government.Nations.Nation;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * What the plugin measures about people, by the minute, and the variables custom rules read from it. Time counts as
 * spent in a nation while someone stands on its registered land and is not idle. Counting starts when this was
 * installed; nothing is known about the time before.
 */
final class Stats {

    /** Variable -> {what it is, its unit}. The website offers the same list. */
    static final Map<String, String[]> VARIABLES = new LinkedHashMap<>();

    static {
        put("days_here", "Days active in this nation", "days");
        put("days_here_30", "Days active in this nation, of the last 30", "days");
        put("days_in_row", "Days active in this nation in a row", "days");
        put("minutes_here", "Minutes spent in this nation", "minutes");
        put("minutes_here_30", "Minutes spent in this nation in the last 30 days", "minutes");
        put("hours_online", "Hours played since tracking began", "hours");
        put("days_known", "Days since first joining the server", "days");
        put("days_citizen", "Days as a citizen here", "days");
        put("days_permit", "Days with the present permit", "days");
        put("days_since_permit", "Days since the last permit here ended", "days");
        put("days_since_left", "Days since leaving another nation", "days");
        put("other_nations", "Other nations they are a citizen of", "");
        put("plots", "Plots they own or rent here", "");
        put("unpaid", "Unpaid fines and taxes here", "money");
        put("convictions", "Convictions here", "");
        put("status", "Status here", "level");
    }

    /** "Never" for the variables that count days since something happened. */
    static final double NEVER = 99_999;
    /** The statistics that can count over a chosen time and not only since the beginning. */
    static final java.util.Set<String> TIMED = java.util.Set.of("days_here", "minutes_here", "hours_online");
    private static final long DAY = 86_400_000L;
    /** Nation 0 is anywhere on the server. */
    private static final int ANYWHERE = 0;

    private final GovernmentPlugin plugin;
    /** nation -> player -> day -> minutes */
    private final Map<Integer, Map<UUID, TreeMap<Integer, Integer>>> minutes = new HashMap<>();
    /** player -> nation -> when they stopped being its citizen */
    private final Map<UUID, Map<Integer, Long>> left = new HashMap<>();

    Stats(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    private static void put(String key, String label, String unit) {
        VARIABLES.put(key, new String[] {label, unit});
    }

    void load(Connection c) throws SQLException {
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_stats_days")) {
            days(Db.i(r, "nation_id"), Db.u(r, "player")).put(Db.i(r, "day"), Db.i(r, "minutes"));
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_left")) {
            left.computeIfAbsent(Db.u(r, "player"), k -> new HashMap<>()).put(Db.i(r, "nation_id"), Db.l(r, "at"));
        }
    }

    private TreeMap<Integer, Integer> days(int nation, UUID who) {
        return minutes.computeIfAbsent(nation, k -> new HashMap<>()).computeIfAbsent(who, k -> new TreeMap<>());
    }

    static int today() {
        return (int) (System.currentTimeMillis() / DAY);
    }

    /** Every minute: one more minute for everyone who is playing, not standing idle. */
    void tick() {
        List<Object[]> add = new ArrayList<>();
        int today = today();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getIdleDuration().compareTo(Duration.ofMinutes(5)) > 0) {
                continue;
            }
            add.add(new Object[] {ANYWHERE, p.getUniqueId()});
            Land.Plot at = plugin.land().plotAt(p.getLocation());
            if (at != null) {
                add.add(new Object[] {at.nationId, p.getUniqueId()});
            }
        }
        for (Object[] a : add) {
            days((int) a[0], (UUID) a[1]).merge(today, 1, Integer::sum);
        }
        if (!add.isEmpty()) {
            plugin.db().exec(c -> {
                for (Object[] a : add) {
                    Db.update(c, "INSERT INTO gov_stats_days (nation_id, player, day, minutes) VALUES (?, ?, ?, 1) ON DUPLICATE KEY UPDATE minutes=minutes+1", a[0], a[1], today);
                }
            });
        }
    }

    /** Someone stopped being a citizen of a nation. */
    void left(Nation n, UUID who) {
        long now = System.currentTimeMillis();
        left.computeIfAbsent(who, k -> new HashMap<>()).put(n.id, now);
        plugin.db().exec(c -> Db.update(c, "REPLACE INTO gov_left (nation_id, player, at) VALUES (?, ?, ?)", n.id, who, now));
    }

    /** {days active, of the last 30, in a row up to today or yesterday} */
    static int[] active(TreeMap<Integer, Integer> days, int today, int least) {
        int all = 0, recent = 0, row = 0;
        for (Map.Entry<Integer, Integer> d : days.entrySet()) {
            if (d.getValue() >= least) {
                all++;
                recent += d.getKey() > today - 30 ? 1 : 0;
            }
        }
        for (int d = days.getOrDefault(today, 0) >= least ? today : today - 1; days.getOrDefault(d, 0) >= least; d--) {
            row++;
        }
        return new int[] {all, recent, row};
    }

    /** A statistic over a time: "last:14", "first:7" (from their first day here), "permit" or "citizen" (since those began). */
    double over(Nation n, UUID who, String variable, String over) {
        TreeMap<Integer, Integer> days = minutes.getOrDefault(variable.equals("hours_online") ? ANYWHERE : n.id, Map.of()).getOrDefault(who, new TreeMap<>());
        long began = over.equals("permit") ? plugin.immigration().permitTimes(n, who)[0] : over.equals("citizen") && plugin.nations().isCitizen(n, who) ? plugin.civic().joined.getOrDefault(n.id, Map.of()).getOrDefault(who, 0L) : 0;
        return over(days, variable, over, today(), (int) (began / DAY), Math.max(1, n.number("activity_minutes")));
    }

    static double over(TreeMap<Integer, Integer> days, String variable, String over, int today, int began, int least) {
        int count = over.contains(":") ? Integer.parseInt(over.substring(over.indexOf(':') + 1)) : 0;
        var part = days.isEmpty() ? days : over.startsWith("last") ? days.tailMap(today - count, false) : over.startsWith("first") ? days.headMap(days.firstKey() + count, false) : began == 0 ? new TreeMap<Integer, Integer>() : days.tailMap(began, true);
        return variable.equals("days_here") ? part.values().stream().filter(m -> m >= least).count() : Math.floor(part.values().stream().mapToInt(m -> m).sum() / (variable.equals("hours_online") ? 60.0 : 1));
    }

    /** People active in a nation in the last days: {citizens, others}. */
    int[] recent(Nation n, int within) {
        int citizens = 0, others = 0, today = today(), least = Math.max(1, n.number("activity_minutes"));
        for (Map.Entry<UUID, TreeMap<Integer, Integer>> e : minutes.getOrDefault(n.id, Map.of()).entrySet()) {
            if (e.getValue().tailMap(today - within, false).values().stream().anyMatch(m -> m >= least)) {
                if (plugin.nations().isCitizen(n, e.getKey())) {
                    citizens++;
                } else {
                    others++;
                }
            }
        }
        return new int[] {citizens, others};
    }

    /** What the variables need from the database. Runs off the main thread. */
    static Map<String, Double> stored(Connection c, int nation, UUID who) throws SQLException {
        Map<String, Double> out = new HashMap<>();
        out.put("unpaid", Db.count(c, "SELECT COALESCE(SUM(amount-paid),0) FROM gov_fines WHERE nation_id=? AND player=? AND status IN ('unpaid','overdue')", nation, who)
            + (double) Db.count(c, "SELECT COALESCE(SUM(amount-paid),0) FROM gov_tax_bills WHERE nation_id=? AND payer=? AND status IN ('unpaid','delinquent')", nation, who));
        out.put("convictions", (double) Db.count(c, "SELECT COUNT(DISTINCT c.id) FROM gov_cases c JOIN gov_case_charges h ON h.case_id=c.id WHERE c.nation_id=? AND c.defendant=? AND h.verdict='guilty'"
            + " AND c.expunged=0 AND c.sealed=0 AND c.status NOT IN ('reversed','pardoned','remanded')", nation, who));
        return out;
    }

    /** Every variable about one person in one nation. `stored` comes from {@link #stored}. */
    Map<String, Double> about(Nation n, UUID who, Map<String, Double> stored) {
        Map<String, Double> out = new LinkedHashMap<>();
        TreeMap<Integer, Integer> here = minutes.getOrDefault(n.id, Map.of()).getOrDefault(who, new TreeMap<>());
        long now = System.currentTimeMillis();
        int today = today();
        int[] active = active(here, today, Math.max(1, n.number("activity_minutes")));
        out.put("days_here", (double) active[0]);
        out.put("days_here_30", (double) active[1]);
        out.put("days_in_row", (double) active[2]);
        out.put("minutes_here", (double) here.values().stream().mapToInt(x -> x).sum());
        out.put("minutes_here_30", (double) here.tailMap(today - 30, false).values().stream().mapToInt(x -> x).sum());
        out.put("hours_online", Math.floor(minutes.getOrDefault(ANYWHERE, Map.of()).getOrDefault(who, new TreeMap<>()).values().stream().mapToInt(x -> x).sum() / 60.0));
        long first = Bukkit.getOfflinePlayer(who).getFirstPlayed();
        out.put("days_known", first <= 0 ? 0 : since(first, now));
        Long joined = plugin.nations().isCitizen(n, who) ? plugin.civic().joined.getOrDefault(n.id, Map.of()).get(who) : null;
        out.put("days_citizen", joined == null ? 0 : since(joined, now));
        long[] permit = plugin.immigration().permitTimes(n, who);
        out.put("days_permit", permit[0] == 0 ? 0 : since(permit[0], now));
        out.put("days_since_permit", permit[1] == 0 ? NEVER : since(permit[1], now));
        long last = left.getOrDefault(who, Map.of()).entrySet().stream().filter(e -> e.getKey() != n.id).mapToLong(Map.Entry::getValue).max().orElse(0);
        out.put("days_since_left", last == 0 ? NEVER : since(last, now));
        out.put("other_nations", (double) plugin.nations().all().stream().filter(x -> x != n && x.active() && plugin.nations().isCitizen(x, who)).count());
        out.put("plots", (double) plugin.land().plots(n).stream().filter(p -> plugin.land().belongsTo(p, who)).count());
        out.put("status", (double) Immigration.LEVELS.indexOf(plugin.immigration().status(n, who)));
        out.putAll(stored);
        return out;
    }

    private static double since(long then, long now) {
        return Math.floor((now - then) / (double) DAY);
    }

    /** For the website: [[variable, label, unit], ...]. */
    static String json() {
        List<String> out = new ArrayList<>();
        VARIABLES.forEach((k, v) -> out.add("[\"" + k + "\",\"" + v[0] + "\",\"" + v[1] + "\"]"));
        return "[" + String.join(",", out) + "]";
    }
}
