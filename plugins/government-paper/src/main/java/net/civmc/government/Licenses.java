package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.civmc.government.Civic.Entry;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Licences. Each kind has its own fee, its own fine for operating without it, its own length and, if the law says so,
 * a kind of business that needs it. People apply, an inspector approves where the law asks for that, and the licence
 * starts when the fee is paid. What someone holds is a civic record of the kind "license".
 */
final class Licenses {

    static final Set<String> FIELDS = Set.of("fee", "fine", "days", "business", "approval", "required", "about");
    private static final long DAY = 86_400_000L;

    private final GovernmentPlugin plugin;
    private final Set<Integer> paying = new HashSet<>();
    private final Set<Integer> reminded = new HashSet<>();

    Licenses(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    static String key(String name) {
        return LawRules.LICENSE + name.toLowerCase();
    }

    /** What is wrong with the terms of a licence, or null. */
    static String error(Nation n, String key, String value) {
        if (!key.substring(LawRules.LICENSE.length()).matches("[a-z][a-z0-9_]{1,23}")) {
            return "A licence is called by 2 to 24 letters and digits, with _ for spaces.";
        }
        if (value.equalsIgnoreCase("none")) {
            return null;
        }
        Map<String, String> terms = LawRules.terms(value);
        if (terms == null || terms.isEmpty() || !FIELDS.containsAll(terms.keySet())) {
            return "Write a licence's terms like fee=20 fine=50 days=30 business=bank approval=true required=false about=Words. Leave out what does not change.";
        }
        for (Map.Entry<String, String> t : terms.entrySet()) {
            String v = t.getValue();
            String error = v.equalsIgnoreCase("none") ? null : switch (t.getKey()) {
                case "fee", "fine" -> v.matches("\\d{1,6}") ? null : "The " + t.getKey() + " must be a whole number.";
                case "days" -> v.matches("\\d{1,4}") ? null : "days must be 0 to 9999 (0 = it never expires).";
                case "approval", "required" -> v.matches("(?i)true|false") ? null : t.getKey() + " must be true or false.";
                case "business" -> List.of(n.setting("business_types").toLowerCase().split(",")).contains(v.toLowerCase()) ? null : "Kinds of business: " + n.setting("business_types") + ".";
                default -> null;
            };
            if (error != null) {
                return error;
            }
        }
        return null;
    }

    /** The kinds of licence a nation's law knows. */
    static Set<String> types(Map<String, String> law) {
        Set<String> out = new java.util.TreeSet<>();
        law.keySet().stream().filter(k -> k.startsWith(LawRules.LICENSE)).forEach(k -> out.add(k.substring(LawRules.LICENSE.length())));
        return out;
    }

    private String rule(Nation n, String type, String field) {
        return LawRules.terms(plugin.taxes().rules(n).get(key(type))).get(field);
    }

    private int number(Nation n, String type, String field, int otherwise) {
        return LawRules.number(rule(n, type, field), otherwise);
    }

    /** The fine for operating without this licence: its own, or the nation's general one. */
    int fine(Nation n, String type) {
        return number(n, type, "fine", n.number("license_fine"));
    }

    Entry held(Nation n, UUID who, String type) {
        return plugin.civic().active(n, "license").filter(e -> who.equals(e.subject()) && type.equalsIgnoreCase(e.detail())).findFirst().orElse(null);
    }

    /** The licences a kind of business needs that its owner does not hold. */
    List<String> missing(Nation n, UUID owner, String business, boolean onlyRequired) {
        List<String> out = new ArrayList<>();
        for (String type : types(plugin.taxes().rules(n))) {
            if (business.equalsIgnoreCase(rule(n, type, "business")) && held(n, owner, type) == null && (!onlyRequired || "true".equalsIgnoreCase(rule(n, type, "required")))) {
                out.add(type);
            }
        }
        return out;
    }

    void command(CommandSender sender, String[] args) {
        String sub = args.length == 0 ? "help" : args[0].toLowerCase();
        Actor a = Actor.of(sender);
        if (a == null) {
            return;
        }
        switch (sub) {
            case "list", "apply", "set", "fine" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null || Nations.fenced(sender, n)) {
                    return;
                }
                switch (sub) {
                    case "list" -> list(sender, n);
                    case "apply" -> apply(sender, a, n, Msg.arg(args, 2));
                    case "set" -> {
                        if (args.length < 4) {
                            Msg.usage(sender, "/license set <nation> <Name> <fee=20 fine=50 days=30 business=bank approval=true required=false about=Words | none>");
                            return;
                        }
                        LawRules.command(plugin, sender, n, key(args[2]), Msg.rest(args, 3), "licenseset " + args[2] + " " + Msg.rest(args, 3));
                    }
                    default -> fine(sender, a, n, args);
                }
            }
            case "pay", "approve", "deny", "revoke" -> {
                Entry e = plugin.civic().rows.get(Msg.num(args, 1) == null ? -1 : Msg.num(args, 1));
                Nation n = e == null || !e.kind().equals("license") ? null : plugin.nations().get(e.nation());
                if (n == null) {
                    Msg.err(sender, "No licence with that number.");
                    return;
                }
                if (sub.equals("pay")) {
                    pay(sender, a, n, e, "Licence: " + e.detail(), () -> start(n, e));
                    return;
                }
                if (!plugin.nations().check(a, n, Perm.TRADE_INSPECTOR)) {
                    return;
                }
                String state = sub.equals("revoke") ? "active" : "pending";
                String reason = Msg.rest(args, 2);
                if (!e.state().equals(state) || a.getUniqueId().equals(e.subject()) || (sub.equals("revoke") && reason.isBlank())) {
                    Msg.err(sender, a.getUniqueId().equals(e.subject()) ? "You cannot rule on your own licence." : e.state().equals(state) ? "Give a reason: /license revoke <id> <reason>" : "This licence is " + e.state() + ".");
                    return;
                }
                if (sub.equals("approve")) {
                    approved(n, e);
                } else {
                    plugin.civic().change(e, sub.equals("deny") ? "denied" : "revoked");
                    plugin.notices().player(e.subject(), n, "Your " + esc(nice(e.detail())) + " licence was " + (sub.equals("deny") ? "denied" : "revoked") + (reason.isBlank() ? "." : ": " + esc(reason)), true);
                }
                plugin.db().exec(c -> Db.log(c, n.id, "LICENSE", a.getUniqueId(), e.subject(), nice(e.detail()) + " licence #" + e.id() + ": " + sub + (reason.isBlank() ? "" : ", " + reason)));
                Msg.ok(sender, "Done.");
            }
            default -> Msg.usage(sender, "/license list <nation>", "/license apply <nation> <Name>", "/license pay <id>", "Inspectors: /license approve|deny|revoke <id> [reason], /license fine <nation> <player> <Name> <what they did>",
                "/license set <nation> <Name> <fee=20 fine=50 days=30 ... | none>");
        }
    }

    static String nice(String type) {
        return type.replace('_', ' ');
    }

    private void list(CommandSender sender, Nation n) {
        StringBuilder out = new StringBuilder("<gold>Licences of " + esc(n.group) + "</gold>");
        for (String t : types(plugin.taxes().rules(n))) {
            int days = number(n, t, "days", 0);
            out.append("\n<yellow>").append(esc(nice(t))).append("</yellow> <gray>fee ").append(number(n, t, "fee", 0)).append(", fine without it ").append(fine(n, t)).append(days == 0 ? ", no expiry" : ", " + days + " days")
                .append(rule(n, t, "business") == null ? "" : ", needed by every " + esc(rule(n, t, "business"))).append(rule(n, t, "about") == null ? "" : "\n  " + esc(rule(n, t, "about")));
        }
        Msg.send(sender, types(plugin.taxes().rules(n)).isEmpty() ? out + "\n<gray>None. The law sets them: /bill action <bill> licenseset bank fee=20".replace("<bill>", "\\<bill>") : out.toString());
    }

    private void apply(CommandSender sender, Actor a, Nation n, String name) {
        String type = name == null ? "" : name.toLowerCase();
        UUID me = a.getUniqueId();
        if (!types(plugin.taxes().rules(n)).contains(type)) {
            Msg.err(sender, "No such licence. See /license list " + n.group);
            return;
        }
        Entry old = held(n, me, type);
        if (old != null && (old.expires() == 0 || old.expires() - System.currentTimeMillis() > 7 * DAY)) {
            Msg.err(sender, "You hold this licence" + (old.expires() == 0 ? "." : " until " + Msg.date(new java.sql.Timestamp(old.expires())) + ". You can renew it in its last week."));
            return;
        }
        if (plugin.civic().all(n, "license").anyMatch(e -> me.equals(e.subject()) && type.equalsIgnoreCase(e.detail()) && Set.of("pending", "unpaid").contains(e.state()))) {
            Msg.err(sender, "You have already applied for it.");
            return;
        }
        Entry e = plugin.civic().add(n, "license", 0, me, me, number(n, type, "fee", 0), type, "pending", 0);
        // A renewal needs no second look: an inspector can still revoke it.
        if ("true".equalsIgnoreCase(rule(n, type, "approval")) && old == null) {
            Msg.ok(sender, "Applied for a " + nice(type) + " licence (#" + e.id() + "). An inspector will decide.");
            for (UUID u : plugin.nations().holdersOf(n, Perm.TRADE_INSPECTOR)) {
                plugin.notices().player(u, n, esc(a.getName()) + " applies for a " + esc(nice(type)) + " licence: /license approve " + e.id() + " or /license deny " + e.id(), false);
            }
            return;
        }
        Msg.ok(sender, "Applied for a " + nice(type) + " licence (#" + e.id() + ").");
        approved(n, e);
    }

    private void approved(Nation n, Entry e) {
        if (e.amount() <= 0) {
            start(n, plugin.civic().change(e, "unpaid"));
            return;
        }
        plugin.civic().change(e, "unpaid");
        plugin.notices().player(e.subject(), n, "Your " + esc(nice(e.detail())) + " licence is approved. It starts when you pay the fee of " + Treasury.money(n, e.amount()) + " in game: <click:run_command:'/license pay " + e.id()
            + "'><green><u>/license pay " + e.id() + "</u></green></click>", true);
    }

    /** The licence begins. A renewal runs on from the end of the old one. */
    private void start(Nation n, Entry e) {
        Entry old = held(n, e.subject(), e.detail());
        int days = number(n, e.detail(), "days", 0);
        long now = System.currentTimeMillis();
        long from = old != null && old.expires() > now ? old.expires() : now;
        if (old != null) {
            plugin.civic().change(old, "renewed");
        }
        Entry started = new Entry(e.id(), e.nation(), e.kind(), e.ref(), e.actor(), e.subject(), e.amount(), e.detail(), "active", now, days == 0 ? 0 : from + days * DAY);
        plugin.civic().save(started);
        plugin.notices().player(e.subject(), n, "Your " + esc(nice(e.detail())) + " licence is valid" + (days == 0 ? "." : " until " + Msg.date(new java.sql.Timestamp(started.expires())) + "."), true);
    }

    /** Takes a fee from the inventory of the person an approved record is for, then goes on. Used for visas too. */
    void pay(CommandSender sender, Actor a, Nation n, Entry e, String memo, Runnable then) {
        Player p = a.ingame();
        if (p == null) {
            return;
        }
        if (!e.state().equals("unpaid") || !a.getUniqueId().equals(e.subject())) {
            Msg.err(sender, "There is nothing to pay on #" + e.id() + ".");
            return;
        }
        if (Treasury.count(p.getInventory(), Treasury.currency(n)) < e.amount()) {
            Msg.err(sender, "The fee is " + Treasury.money(n, e.amount()) + "; carry it with you.");
            return;
        }
        if (!paying.add(e.id())) {
            return;
        }
        plugin.treasury().deposit(n, p, e.amount(), "fee", memo + " from " + p.getName(), "fee:" + e.id() + ":" + System.nanoTime(), moved -> {
            paying.remove(e.id());
            Entry now = plugin.civic().rows.get(e.id());
            if (moved < e.amount() || now == null || !now.state().equals("unpaid")) {
                Msg.err(sender, "The fee could not be taken (no treasury vault, or it is full).");
                if (moved > 0) {
                    plugin.treasury().accrue(n, "feeback:" + e.id() + ":" + System.nanoTime(), "refund", p.getUniqueId(), moved, "Fee returned", () -> plugin.treasury().payNowOrOwe(n, p.getUniqueId(), "fee returned"));
                }
                return;
            }
            Msg.ok(sender, "Paid " + Treasury.money(n, moved) + ".");
            then.run();
        });
    }

    private void fine(CommandSender sender, Actor a, Nation n, String[] args) {
        UUID who = Msg.uuid(Msg.arg(args, 2));
        String type = Msg.arg(args, 3) == null ? "" : args[3].toLowerCase();
        String what = Msg.rest(args, 4);
        if (!plugin.nations().check(a, n, Perm.TRADE_INSPECTOR)) {
            return;
        }
        if (who == null || who.equals(a.getUniqueId()) || !types(plugin.taxes().rules(n)).contains(type) || what.isBlank()) {
            Msg.usage(sender, "/license fine <nation> <player> <Name> <what they did without it>");
            return;
        }
        if (held(n, who, type) != null) {
            Msg.err(sender, Msg.name(who) + " holds this licence.");
            return;
        }
        int fine = violation(n, a.getUniqueId(), who, type, what);
        if (fine < 0) {
            Msg.err(sender, Msg.name(who) + " was already recorded for this in the last day.");
            return;
        }
        plugin.notices().player(who, n, esc(a.getName()) + " recorded that you worked without a " + esc(nice(type)) + " licence: " + esc(what) + ". You can apply with /license apply " + n.group + " " + type + ".", true);
        Msg.ok(sender, "Recorded" + (fine > 0 ? ", with a fine of " + Treasury.money(n, fine) : "") + ".");
    }

    /** Records work without a licence and charges its fine. Once a day for each licence, or -1. */
    int violation(Nation n, UUID officer, UUID who, String type, String what) {
        long since = System.currentTimeMillis() - DAY;
        if (plugin.civic().all(n, "unlicensed").anyMatch(e -> who.equals(e.subject()) && e.created() > since && e.detail().startsWith(type + ":"))) {
            return -1;
        }
        int fine = fine(n, type);
        Entry e = plugin.civic().add(n, "unlicensed", 0, officer, who, fine, type + ": " + what, "violation", 0);
        if (fine > 0) {
            plugin.treasury().charge(n, null, who, fine, null, "license", "license:" + e.id());
        }
        plugin.db().exec(c -> Db.log(c, n.id, "UNLICENSED", officer, who, "Without a " + nice(type) + " licence: " + what + (fine > 0 ? " (fined " + fine + ")" : "")));
        return fine;
    }

    /** Warns people a day before a licence ends. */
    void tick() {
        long now = System.currentTimeMillis();
        for (Entry e : List.copyOf(plugin.civic().rows.values())) {
            Nation n = e.kind().equals("license") && e.live() && e.expires() > 0 && e.expires() - now < DAY && reminded.add(e.id()) ? plugin.nations().get(e.nation()) : null;
            if (n != null) {
                plugin.notices().player(e.subject(), n, "Your " + esc(nice(e.detail())) + " licence ends " + Msg.date(new java.sql.Timestamp(e.expires())) + ". Renew it with /license apply " + n.group + " " + e.detail() + ".", true);
            }
        }
    }
}
