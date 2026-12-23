package net.civmc.government;

import java.util.Map;
import net.civmc.government.Nations.Department;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.command.CommandSender;

/**
 * Rules set by ordinary law that are not taxes: licences ("license.bank" = "fee=20 fine=50 days=30") and immigration
 * ("status.work" = "fee=5 days=30", "status.own_land" = "resident"). Terms that are not given keep their value.
 * They are kept with the tax rules. A bill sets them, and so may the department they belong to, in the way the
 * legislature lets that department run its policies.
 */
final class LawRules {

    static final String LICENSE = "license.";
    static final String STATUS = "status.";

    /** The custom rules, whose keys ("rule.immigration.12", "on" or "off") are changed the same way but kept apart. */
    static Rules rules;

    private LawRules() {
    }

    /** Whether a key kept with the tax rules is something else than a tax. */
    static boolean notTax(String key) {
        return key.startsWith("rent.") || is(key);
    }

    static boolean is(String key) {
        return key.startsWith(LICENSE) || key.startsWith(STATUS) || key.startsWith(Rules.KEY);
    }

    /** The jurisdiction a rule belongs to. */
    static String area(String key) {
        return key.startsWith(Rules.KEY) ? key.split("\\.")[1] : key.startsWith(LICENSE) ? "commerce" : "immigration";
    }

    /** The name the legislature reserves a whole group of rules under. */
    static String group(String key) {
        return key.startsWith(Rules.KEY) ? "rules" : key.startsWith(LICENSE) ? "licenses" : "immigration";
    }

    static String error(Nation n, String key, String value) {
        return key.startsWith(Rules.KEY) ? rules.error(n, key, value, false) : key.startsWith(LICENSE) ? Licenses.error(n, key, value) : Immigration.error(key, value);
    }

    static String value(GovernmentPlugin plugin, Nation n, String key) {
        Rules.Rule rule = key.startsWith(Rules.KEY) ? rules.byKey(n, key) : null;
        return rule != null ? rule.active() ? "on" : "off" : plugin.taxes().rules(n).getOrDefault(key, "none");
    }

    /** How a change is announced. */
    static String say(Nation n, String key, String value) {
        return key.startsWith(Rules.KEY) ? rules.label(n, key) + (value.equalsIgnoreCase("on") ? " started" : " ended") : key + " = " + value;
    }

    static String set(GovernmentPlugin plugin, Nation n, String key, String value) {
        String k = key.toLowerCase();
        if (k.startsWith(Rules.KEY)) {
            return rules.set(n, k, value, false);
        }
        String error = error(n, k, value);
        if (error != null) {
            return error;
        }
        if (value.equalsIgnoreCase("none")) {
            // For "who may own land", no rule and "none" mean the same: anyone.
            return plugin.taxes().set(n, k, "none");
        }
        if (!hasTerms(k)) {
            return plugin.taxes().set(n, k, value.toLowerCase());
        }
        Map<String, String> terms = terms(plugin.taxes().rules(n).get(k));
        terms(value).forEach((field, v) -> {
            if (v.equalsIgnoreCase("none")) {
                terms.remove(field);
            } else {
                terms.put(field, field.equals("about") ? v : v.toLowerCase());
            }
        });
        // The description runs to the end of the line, so it goes last.
        String about = terms.remove("about");
        if (about != null) {
            terms.put("about", about);
        }
        String text = String.join(" ", terms.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList());
        return text.length() > 250 ? "That is too long. Shorten the description." : text.isEmpty() ? "Say what it costs or how long it lasts, such as fee=20 days=30." : plugin.taxes().set(n, k, text);
    }

    /** Whether a rule is a set of terms ("fee=20 days=30") and not a single value. */
    static boolean hasTerms(String key) {
        return key.startsWith(LICENSE) || Immigration.PERMITS.contains(key.substring(STATUS.length()));
    }

    /** Reads "fee=20 days=30 about=Any words". Null if it is not written like that. */
    static Map<String, String> terms(String text) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        String rest = text == null ? "" : text.trim();
        while (!rest.isEmpty()) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(about)=(.+)$|^([a-z_]+)=(\\S+)\\s*").matcher(rest);
            if (!m.find()) {
                return null;
            }
            out.put(m.group(1) != null ? m.group(1) : m.group(3), m.group(1) != null ? m.group(2).trim() : m.group(4));
            rest = rest.substring(m.end());
        }
        return out;
    }

    static int number(String v, int otherwise) {
        return v == null || !v.matches("\\d{1,6}") ? otherwise : Integer.parseInt(v);
    }

    /** Someone changes a rule by command: through their department, or directly with AMEND. */
    static void command(GovernmentPlugin plugin, CommandSender sender, Nation n, String key, String value, String bill) {
        Actor a = Actor.of(sender);
        if (a == null) {
            return;
        }
        String k = key.toLowerCase();
        for (Department d : n.departments.values()) {
            // Some custom rules only a law may start; someone who can also change the law does that instead.
            boolean lawOnly = k.startsWith(Rules.KEY) && plugin.nations().has(n, a.getUniqueId(), Perm.AMEND) && rules.error(n, k, value, true) != null && rules.error(n, k, value, false) == null;
            if (!lawOnly && d.jurisdictions.contains(area(k)) && Policies.runs(n, d, a.getUniqueId()) && Policies.closed(n, d, k) == null) {
                plugin.policies().change(sender, a, n, d, k, value);
                return;
            }
        }
        if (!plugin.nations().has(n, a.getUniqueId(), Perm.AMEND)) {
            Msg.err(sender, "This is set by law: /bill action <bill> " + bill);
            return;
        }
        String error = set(plugin, n, k, value);
        if (error != null) {
            Msg.err(sender, error);
            return;
        }
        String said = say(n, k, value);
        plugin.db().exec(c -> Db.log(c, n.id, "LAW_RULE", a.getUniqueId(), null, said));
        plugin.announce(n, "Rule changed: <white>" + Msg.esc(said) + "</white>");
        Msg.ok(sender, k.startsWith(Rules.KEY) ? "Done." : k + " is now " + value + ".");
    }
}
