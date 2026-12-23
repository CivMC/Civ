package net.civmc.government;

import java.util.Map;
import java.util.Set;
import net.civmc.government.Nations.Nation;

/**
 * The law on rent. A landlord and a tenant agree on an amount and how often it is paid; the legislature can limit both.
 * The rules are kept with the tax rules, under keys that start with "rent.":
 * <ul>
 *   <li>rent.max, rent.max.&lt;zone&gt;: the most rent per week</li>
 *   <li>rent.value_percent: the most rent per week as a percent of the plot's assessed value</li>
 *   <li>rent.min_hours: the least time between two payments</li>
 *   <li>rent.increase_percent, rent.notice_hours: the largest increase at once, and the notice before it applies</li>
 * </ul>
 * A new limit binds tenancies that already exist, for as long as it is law. The constitution's own limits always apply too.
 */
final class Rent {

    static final int WEEK = 168;
    static final Set<String> KEYS = Set.of("rent.max", "rent.value_percent", "rent.min_hours", "rent.increase_percent", "rent.notice_hours");

    private Rent() {
    }

    /** An amount and the hours between payments. */
    record Terms(int rent, int every) {
        double weekly() {
            return rent * (double) WEEK / every;
        }
    }

    /** What is wrong with a limit (value "none" lifts it), or null. */
    static String error(Nation n, String key, String value) {
        String k = key.toLowerCase();
        if (!KEYS.contains(k) && !(k.startsWith("rent.max.") && Taxes.ZONES.contains(k.substring(9)))) {
            return "Rent limits: " + String.join(", ", KEYS) + ", rent.max.<zone> (zones: " + String.join(", ", Taxes.ZONES) + ").";
        }
        if (!n.flag("rent_by_law")) {
            return "The constitution does not let the legislature limit rent (rent_by_law).";
        }
        if (value.equalsIgnoreCase("none")) {
            return null;
        }
        if (!value.matches("\\d{1,6}")) {
            return k + " must be a whole number, or none.";
        }
        int v = Integer.parseInt(value);
        return k.equals("rent.min_hours") && (v < 1 || v > 8760) ? "The time between payments must be 1 to 8760 hours."
            : k.equals("rent.notice_hours") && v > 8760 ? "Notice can be at most 8760 hours." : null;
    }

    private static int law(Nation n, Map<String, String> law, String key) {
        String v = n.flag("rent_by_law") ? law.get(key) : null;
        return v == null || !v.matches("\\d{1,6}") ? -1 : Integer.parseInt(v);
    }

    /** The most a week's rent may be for a plot, or -1 if nothing limits it. */
    static int weeklyCap(Nation n, Map<String, String> law, String zone, int value) {
        int zoned = law(n, law, "rent.max." + zone);
        int cap = zoned >= 0 ? zoned : law(n, law, "rent.max");
        int percent = law(n, law, "rent.value_percent");
        if (percent >= 0 && value > 0) {
            int byValue = (int) Math.min(Integer.MAX_VALUE, (long) value * percent / 100);
            cap = cap < 0 ? byValue : Math.min(cap, byValue);
        }
        return cap;
    }

    static int leastHours(Nation n, Map<String, String> law) {
        return Math.max(1, law(n, law, "rent.min_hours"));
    }

    static int noticeHours(Nation n, Map<String, String> law) {
        return Math.max(n.number("rent_change_notice_hours"), law(n, law, "rent.notice_hours"));
    }

    static int increasePercent(Nation n, Map<String, String> law) {
        int by = law(n, law, "rent.increase_percent");
        return by < 0 ? n.number("max_rent_increase_percent") : Math.min(by, n.number("max_rent_increase_percent"));
    }

    /** The most rent one payment may ask when paid this often, or -1. */
    static int most(int weeklyCap, int every) {
        return weeklyCap < 0 ? -1 : (int) Math.min(Integer.MAX_VALUE, (long) weeklyCap * every / WEEK);
    }

    /** What a tenant really owes: the agreed terms, brought within the law. */
    static Terms lawful(Terms agreed, int weeklyCap, int leastHours) {
        int every = Math.max(agreed.every, leastHours);
        int most = most(weeklyCap, every);
        return new Terms(most < 0 ? agreed.rent : Math.min(agreed.rent, most), every);
    }

    /** Reads "7d", "12h" or a plain number of days. 0 if it makes no sense. */
    static int hours(String text) {
        long seconds = text != null && text.matches("\\d{1,3}") ? Long.parseLong(text) * 86_400 : Msg.duration(text);
        return seconds < 3600 || seconds > 8760L * 3600 ? 0 : (int) (seconds / 3600);
    }

    static String every(int hours) {
        int n = hours % WEEK == 0 ? hours / WEEK : hours % 24 == 0 ? hours / 24 : hours;
        String unit = hours % WEEK == 0 ? "week" : hours % 24 == 0 ? "day" : "hour";
        return n == 1 ? "every " + unit : "every " + n + " " + unit + "s";
    }
}
