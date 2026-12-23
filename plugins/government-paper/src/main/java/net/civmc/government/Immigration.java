package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.civmc.government.Civic.Entry;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import vg.civcraft.mc.namelayer.GroupManager;

/**
 * Who may be in a nation without being its citizen, and what each status allows. People apply for a visit, for work or
 * for residence; an immigration officer decides where the law asks for that; it starts when the fee is paid and ends by
 * itself. The law ("status." rules) sets fees, lengths and which status is needed to own or rent land, run a business,
 * hold an appointed office or enter registered land.
 *
 * Nobody is put out by one official. A removal starts with a notice the person can contest, then goes before a judge
 * who is not the officer, and the ruling can be appealed to another judge.
 *
 * Records are civic entries: "home" (a plot such a person seems to live on), "visa" (detail "work|conditions"), "removal", "removal_note", "barred" and "renounced".
 */
final class Immigration {

    /** From least to most. The place in this list is the rank. */
    static final List<String> LEVELS = List.of("none", "visitor", "work", "resident", "citizen");
    static final List<String> PERMITS = List.of("visitor", "work", "resident");
    private static final Set<String> NEEDS = Set.of("own_land", "rent_land", "run_business", "enter", "hold_office");
    private static final Set<String> PERMIT_FIELDS = Set.of("fee", "days", "limit", "approval", "open", "head_tax");
    private static final Set<String> NUMBERS = Set.of("citizen_after_days", "settle_days", "contest_days", "barred_days", "overstay_fine", "home_minutes");
    private static final String HINTS = "officer_hints";
    private static final long DAY = 86_400_000L;

    private final GovernmentPlugin plugin;
    private final Set<Integer> reminded = new HashSet<>();
    private final Map<String, Long> alerted = new HashMap<>();
    private final Map<UUID, Integer> where = new HashMap<>();
    /** plot:player -> seconds spent there without the status to be there, and when they were last seen. */
    private final Map<String, long[]> stayed = new HashMap<>();

    Immigration(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::watch, 60L, 40L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::outline, 70L, 15L);
    }

    // ------------------------------------------------------------------ the law

    /** What is wrong with a rule ("status.own_land" = "resident", "status.work" = "fee=5 days=30"), or null. */
    static String error(String key, String value) {
        String k = key.substring(LawRules.STATUS.length());
        if (k.equals(HINTS)) {
            return value.matches("(?i)off|alert|outline|none") ? null : HINTS + " must be off, alert or outline.";
        }
        boolean permit = PERMITS.contains(k);
        if (!permit && !NEEDS.contains(k) && !NUMBERS.contains(k)) {
            return "Immigration rules: " + String.join(", ", PERMITS) + " (with " + String.join("=, ", PERMIT_FIELDS) + "=), " + String.join(", ", NEEDS) + ", " + String.join(", ", NUMBERS) + ", " + HINTS + ".";
        }
        if (value.equalsIgnoreCase("none") && !NEEDS.contains(k)) {
            return null;
        }
        if (NEEDS.contains(k)) {
            return k.equals("hold_office") && !Set.of("work", "resident", "citizen").contains(value.toLowerCase()) ? "Offices can be opened to work, resident or citizen."
                : LEVELS.contains(value.toLowerCase()) ? null : k + " must be one of " + String.join(", ", LEVELS) + ".";
        }
        if (!permit) {
            return !value.matches("\\d{1,6}") ? k + " must be a whole number." : k.equals("contest_days") && Integer.parseInt(value) < 1 ? "People must have at least 1 day to contest a removal."
                : k.endsWith("days") && Integer.parseInt(value) > 9999 ? k + " can be at most 9999." : null;
        }
        Map<String, String> terms = LawRules.terms(value);
        if (terms == null || terms.isEmpty() || !PERMIT_FIELDS.containsAll(terms.keySet())) {
            return "Write a permit's terms like fee=5 days=30 limit=20 approval=true open=true head_tax=50. Leave out what does not change.";
        }
        for (Map.Entry<String, String> t : terms.entrySet()) {
            boolean flag = Set.of("approval", "open").contains(t.getKey());
            if (!t.getValue().equalsIgnoreCase("none") && !t.getValue().matches(flag ? "(?i)true|false" : t.getKey().equals("head_tax") ? "\\d{1,2}|100" : t.getKey().equals("days") ? "\\d{1,4}" : "\\d{1,6}")) {
                return t.getKey() + (flag ? " must be true or false." : t.getKey().equals("head_tax") ? " is a percent of what citizens pay, 0 to 100." : " must be a whole number.");
            }
        }
        return null;
    }

    /** A rule by name, or a term of a permit written "work.days". */
    private String rule(Nation n, String key, String otherwise) {
        String[] k = key.split("\\.");
        String v = plugin.taxes().rules(n).get(LawRules.STATUS + k[0]);
        v = k.length > 1 ? LawRules.terms(v).get(k[1]) : v;
        return v == null ? otherwise : v;
    }

    private int number(Nation n, String key, int otherwise) {
        return LawRules.number(rule(n, key, null), otherwise);
    }

    // ------------------------------------------------------------------ who someone is

    private static String kind(Entry visa) {
        return visa.detail().split("\\|", 2)[0];
    }

    private static String note(Entry visa) {
        String[] d = visa.detail().split("\\|", 2);
        return d.length < 2 ? "" : d[1];
    }

    private Entry visa(Nation n, UUID who) {
        return plugin.civic().active(n, "visa").filter(e -> who.equals(e.subject())).max(java.util.Comparator.comparingInt(e -> LEVELS.indexOf(kind(e)))).orElse(null);
    }

    boolean barred(Nation n, UUID who) {
        return plugin.civic().find(n, "barred", who) != null;
    }

    /** none, visitor, work, resident or citizen. */
    String status(Nation n, UUID who) {
        if (plugin.nations().isCitizen(n, who)) {
            return "citizen";
        }
        Entry e = plugin.civic().find(n, "exile", who) != null ? null : visa(n, who);
        return e == null ? "none" : kind(e);
    }

    /** Why someone may not own land, rent it or run a business here, or null. */
    String refused(Nation n, UUID who, String need) {
        String least = rule(n, need, "none");
        if (LEVELS.indexOf(status(n, who)) >= LEVELS.indexOf(least)) {
            return null;
        }
        return Msg.name(who) + " needs " + words(least) + " in " + n.group + " to " + switch (need) {
            case "own_land" -> "own land";
            case "rent_land" -> "rent land";
            default -> "run a business";
        } + (least.equals("citizen") ? "." : ". Apply with /immigration apply " + n.group + " " + least + ".");
    }

    /** Whether the law leaves the question of who may run a business to the constitution. */
    boolean businessByLaw(Nation n) {
        return plugin.taxes().rules(n).containsKey(LawRules.STATUS + "run_business");
    }

    /** Whether someone who is not a citizen may hold an office: only appointed ones, and only where the law opens them. */
    boolean mayHold(Nation n, Nations.Role role, UUID who) {
        String least = rule(n, "hold_office", "citizen");
        return !least.equals("citizen") && !role.appointedBy.equals("ELECTION") && !role.name.equalsIgnoreCase(n.setting("sovereign_role"))
            && !role.perms.contains(Perm.VOTE) && !role.perms.contains(Perm.AMEND) && !role.perms.contains(Perm.DECREE) && LEVELS.indexOf(status(n, who)) >= LEVELS.indexOf(least);
    }

    /** Head tax for people here on a permit: player -> percent of what citizens pay. */
    Map<UUID, Integer> taxed(Nation n) {
        Map<UUID, Integer> out = new HashMap<>();
        plugin.civic().active(n, "visa").forEach(e -> {
            int percent = number(n, kind(e) + ".head_tax", 0);
            if (percent > 0 && !plugin.nations().isCitizen(n, e.subject())) {
                out.merge(e.subject(), Math.min(100, percent), Math::max);
            }
        });
        return out;
    }

    /** How long someone must still be a resident before asking for citizenship, in days. */
    int daysToCitizenship(Nation n, UUID who) {
        int needed = number(n, "citizen_after_days", 0);
        Entry e = visa(n, who);
        long lived = e == null || !kind(e).equals("resident") ? 0 : (System.currentTimeMillis() - e.created()) / DAY;
        return (int) Math.max(0, needed - lived);
    }

    static String words(String level) {
        return switch (level) {
            case "none" -> "no permit";
            case "visitor" -> "a visitor's permit";
            case "work" -> "a work permit";
            case "resident" -> "a residence permit";
            default -> "citizenship";
        };
    }

    private boolean officer(Nation n, UUID who) {
        return plugin.nations().has(n, who, Perm.IMMIGRATION) || plugin.nations().has(n, who, Perm.REGISTRAR);
    }

    private Set<UUID> officers(Nation n) {
        Set<UUID> out = new HashSet<>(plugin.nations().holdersOf(n, Perm.IMMIGRATION));
        out.addAll(plugin.nations().holdersOf(n, Perm.REGISTRAR));
        return out;
    }

    // ------------------------------------------------------------------ /immigration

    void command(CommandSender sender, String[] args) {
        String sub = args.length == 0 ? "help" : args[0].toLowerCase();
        Actor a = Actor.of(sender);
        if (a == null) {
            return;
        }
        UUID me = a.getUniqueId();
        switch (sub) {
            case "status", "apply", "set", "remove", "fine", "renounce", "rules" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null || Nations.fenced(sender, n)) {
                    return;
                }
                switch (sub) {
                    case "status" -> {
                        UUID who = args.length > 2 ? Msg.uuid(args[2]) : me;
                        if (who == null || (!who.equals(me) && !officer(n, me) && !plugin.nations().has(n, me, Perm.ARREST))) {
                            Msg.err(sender, "Only officers can look up someone else.");
                            return;
                        }
                        Entry e = visa(n, who);
                        Msg.ok(sender, Msg.name(who) + " has " + words(status(n, who)) + " in " + n.group + (e == null || e.expires() == 0 ? "." : " until " + Msg.date(new java.sql.Timestamp(e.expires())) + ".")
                            + (e == null || note(e).isBlank() ? "" : " Conditions: " + note(e)) + (barred(n, who) ? " Under an order to leave." : ""));
                    }
                    case "rules" -> {
                        StringBuilder out = new StringBuilder("<gold>Immigration law of " + esc(n.group) + "</gold>");
                        plugin.taxes().rules(n).forEach((k, v) -> {
                            if (k.startsWith(LawRules.STATUS)) {
                                out.append("\n<white>").append(esc(k.substring(7))).append("</white> = <yellow>").append(esc(v)).append("</yellow>");
                            }
                        });
                        Msg.send(sender, out.toString());
                    }
                    case "apply" -> apply(sender, a, n, Msg.arg(args, 2) == null ? "" : args[2].toLowerCase(), Msg.rest(args, 3));
                    case "set" -> {
                        if (args.length < 4) {
                            Msg.usage(sender, "/immigration set <nation> <rule> <value|none>");
                            return;
                        }
                        LawRules.command(plugin, sender, n, LawRules.STATUS + args[2], Msg.rest(args, 3), "immigrationset " + args[2] + " " + Msg.rest(args, 3));
                    }
                    case "remove" -> remove(sender, a, n, Msg.uuid(Msg.arg(args, 2)), Msg.rest(args, 3));
                    case "fine" -> fine(sender, a, n, Msg.uuid(Msg.arg(args, 2)));
                    default -> renounce(sender, a, n, "confirm".equalsIgnoreCase(Msg.arg(args, 2)));
                }
            }
            case "pay", "approve", "deny", "revoke", "contest", "rule", "appeal" -> {
                Entry e = plugin.civic().rows.get(Msg.num(args, 1) == null ? -1 : Msg.num(args, 1));
                boolean removal = Set.of("contest", "rule", "appeal").contains(sub);
                Nation n = e == null || !e.kind().equals(removal ? "removal" : "visa") ? null : plugin.nations().get(e.nation());
                if (n == null) {
                    Msg.err(sender, removal ? "No removal with that number." : "No application or permit with that number.");
                    return;
                }
                switch (sub) {
                    case "pay" -> plugin.licenses().pay(sender, a, n, e, "Permit: " + kind(e), () -> begin(n, e));
                    case "approve", "deny", "revoke" -> decide(sender, a, n, e, sub, args);
                    case "contest", "appeal" -> answer(sender, a, n, e, sub, Msg.rest(args, 2));
                    default -> judge(sender, a, n, e, Msg.arg(args, 2) == null ? "" : args[2].toLowerCase(), Msg.rest(args, 3));
                }
            }
            default -> Msg.usage(sender, "/immigration status <nation> [player]", "/immigration apply <nation> <visitor|work|resident> <why>", "/immigration pay <id>", "/immigration renounce <nation>",
                "Officers: /immigration approve <id> [days] [conditions], deny|revoke <id> <reason>, remove <nation> <player> <reason>, fine <nation> <player>",
                "Removal: /immigration contest|appeal <id> <statement>, judges: /immigration rule <id> <uphold|cancel> <reason>", "/immigration rules <nation>, /immigration set <nation> <rule> <value|none>");
        }
    }

    private void apply(CommandSender sender, Actor a, Nation n, String kind, String why) {
        UUID me = a.getUniqueId();
        String error = !PERMITS.contains(kind) || why.isBlank() ? "Usage: /immigration apply " + n.group + " <visitor|work|resident> <why>"
            : plugin.nations().isCitizen(n, me) ? "You are a citizen of " + n.group + "."
            : plugin.civic().find(n, "exile", me) != null || barred(n, me) ? "You are under an order to stay out of " + n.group + "."
            : plugin.rules().giving(n, kind) != null ? "This permit is given under the rule \"" + plugin.rules().giving(n, kind).name() + "\". Ask for it there, on the website."
            : !n.flag("immigration") || !Boolean.parseBoolean(rule(n, kind + ".open", "true")) ? n.group + " does not give out this permit now."
            : plugin.civic().all(n, "visa").anyMatch(e -> me.equals(e.subject()) && Set.of("pending", "unpaid").contains(e.state())) ? "You already have an application open." : null;
        Entry old = visa(n, me);
        if (error == null && old != null && kind(old).equals(kind) && (old.expires() == 0 || old.expires() - System.currentTimeMillis() > 7 * DAY)) {
            error = "You already have this permit. You can renew it in its last week.";
        }
        if (error != null) {
            Msg.err(sender, error);
            return;
        }
        Entry e = plugin.civic().add(n, "visa", 0, me, me, number(n, kind + ".fee", 0), kind + "|" + why, "pending", 0);
        if (Boolean.parseBoolean(rule(n, kind + ".approval", kind.equals("visitor") ? "false" : "true"))) {
            Msg.ok(sender, "Applied for " + words(kind) + " (#" + e.id() + "). An immigration officer will decide.");
            officers(n).forEach(u -> plugin.notices().player(u, n, esc(a.getName()) + " applies for " + words(kind) + ": " + esc(why) + ". /immigration approve " + e.id() + " or deny " + e.id(), false));
            return;
        }
        String full = full(n, e);
        if (full != null) {
            plugin.civic().change(e, "denied");
            Msg.err(sender, full);
            return;
        }
        Msg.ok(sender, "Applied for " + words(kind) + " (#" + e.id() + ").");
        approved(n, save(e, kind + "|", "unpaid", 0));
    }

    /** Why a custom rule cannot give someone a permit, or null. */
    String barrier(Nation n, UUID who, String kind) {
        Entry old = visa(n, who);
        return plugin.nations().isCitizen(n, who) ? Msg.name(who) + " is a citizen of " + n.group + "." : !n.flag("immigration") ? n.group + " does not give out permits now."
            : plugin.civic().all(n, "visa").anyMatch(e -> who.equals(e.subject()) && Set.of("pending", "unpaid").contains(e.state())) ? Msg.name(who) + " has another application open, or a fee to pay first."
            : old != null && kind(old).equals(kind) && (old.expires() == 0 || old.expires() - System.currentTimeMillis() > 7 * DAY) ? Msg.name(who) + " already has this permit. It can be renewed in its last week."
            : old != null && LEVELS.indexOf(kind(old)) > LEVELS.indexOf(kind) ? Msg.name(who) + " has " + words(kind(old)) + ", which allows more."
            : full(n, kind, who);
    }

    /** Gives a permit under a custom rule. It starts at once, or when its fee is paid. */
    void give(Nation n, UUID who, String kind, int days, int fee, String note) {
        approved(n, plugin.civic().add(n, "visa", days, who, who, fee, kind + "|" + note, "unpaid", 0));
    }

    /** When the present permit began and when the last one ended, or 0. */
    long[] permitTimes(Nation n, UUID who) {
        Entry now = visa(n, who);
        long ended = plugin.civic().all(n, "visa").filter(e -> who.equals(e.subject()) && Set.of("expired", "revoked").contains(e.state())).mapToLong(Entry::expires).max().orElse(0);
        return new long[] {now == null ? 0 : now.created(), ended};
    }

    private String full(Nation n, Entry e) {
        return full(n, kind(e), e.subject());
    }

    private String full(Nation n, String kind, UUID who) {
        int limit = number(n, kind + ".limit", 0);
        long now = plugin.civic().active(n, "visa").filter(x -> kind(x).equals(kind) && !x.subject().equals(who)).count();
        return limit > 0 && now >= limit ? "All " + limit + " permits of this kind are taken." : null;
    }

    private Entry save(Entry e, String detail, String state, int days) {
        // While a permit waits to be paid, "ref" keeps the days an officer gave it.
        return plugin.civic().save(new Entry(e.id(), e.nation(), e.kind(), days, e.actor(), e.subject(), e.amount(), detail, state, e.created(), 0));
    }

    private void approved(Nation n, Entry e) {
        if (e.amount() <= 0) {
            begin(n, e);
            return;
        }
        plugin.notices().player(e.subject(), n, "Your application is approved. " + Character.toUpperCase(words(kind(e)).charAt(0)) + words(kind(e)).substring(1) + " starts when you pay the fee of " + Treasury.money(n, e.amount())
            + " in game: <click:run_command:'/immigration pay " + e.id() + "'><green><u>/immigration pay " + e.id() + "</u></green></click>", true);
    }

    private void begin(Nation n, Entry e) {
        Entry old = visa(n, e.subject());
        boolean renewal = old != null && kind(old).equals(kind(e));
        int days = e.ref() > 0 ? e.ref() : number(n, kind(e) + ".days", kind(e).equals("visitor") ? 7 : kind(e).equals("work") ? 30 : 0);
        long now = System.currentTimeMillis();
        long from = renewal && old.expires() > now ? old.expires() : now;
        if (old != null) {
            plugin.civic().change(old, "replaced");
        }
        // A renewed residence counts from its first day, for the wait before citizenship.
        Entry started = plugin.civic().save(new Entry(e.id(), e.nation(), e.kind(), 0, e.actor(), e.subject(), e.amount(), e.detail(), "active", renewal ? old.created() : now, days == 0 ? 0 : from + days * DAY));
        plugin.civic().all(n, "renounced").filter(x -> x.live() && e.subject().equals(x.subject())).toList().forEach(x -> plugin.civic().change(x, "settled"));
        plugin.civic().active(n, "home").filter(x -> e.subject().equals(x.subject())).toList().forEach(x -> plugin.civic().change(x, "settled"));
        plugin.notices().player(e.subject(), n, "You have " + words(kind(e)) + " in " + esc(n.group) + (days == 0 ? "." : " until " + Msg.date(new java.sql.Timestamp(started.expires())) + ".") + (note(e).isBlank() ? "" : " Conditions: " + esc(note(e))), true);
        plugin.db().exec(c -> Db.log(c, n.id, "PERMIT", e.subject(), null, Msg.name(e.subject()) + " has " + words(kind(e))));
    }

    private void decide(CommandSender sender, Actor a, Nation n, Entry e, String sub, String[] args) {
        UUID me = a.getUniqueId();
        String reason = Msg.rest(args, 2);
        String error = !officer(n, me) ? "You need IMMIGRATION in " + n.group + "." : me.equals(e.subject()) ? "You cannot decide about yourself."
            : !e.state().equals(sub.equals("revoke") ? "active" : "pending") ? "This one is " + e.state() + "."
            : sub.equals("approve") ? full(n, e) : reason.isBlank() ? "Give a reason: /immigration " + sub + " " + e.id() + " <reason>"
            // Residents have built a life here, so they get the full procedure.
            : sub.equals("revoke") && kind(e).equals("resident") ? "A resident can only be put out by a removal a judge can review: /immigration remove " + n.group + " " + Msg.name(e.subject()) + " <reason>" : null;
        if (error != null) {
            Msg.err(sender, error);
            return;
        }
        if (sub.equals("approve")) {
            Integer days = Msg.num(args, 2);
            int most = number(n, kind(e) + ".days", kind(e).equals("visitor") ? 7 : kind(e).equals("work") ? 30 : 0);
            if (days != null && (days < 1 || days > (most == 0 ? 9999 : most))) {
                Msg.err(sender, "The law allows 1 to " + (most == 0 ? 9999 : most) + " days.");
                return;
            }
            approved(n, save(e, kind(e) + "|" + Msg.rest(args, days == null ? 2 : 3), "unpaid", days == null ? 0 : days));
        } else {
            plugin.civic().change(e, sub.equals("deny") ? "denied" : "revoked");
            plugin.notices().player(e.subject(), n, (sub.equals("deny") ? "Your application was denied: " : "Your permit was revoked: ") + esc(reason), true);
        }
        plugin.db().exec(c -> Db.log(c, n.id, "PERMIT", me, e.subject(), "Permit #" + e.id() + " (" + kind(e) + "): " + sub + (sub.equals("approve") ? "" : ", " + reason)));
        Msg.ok(sender, "Done.");
    }

    // ------------------------------------------------------------------ removal

    private void remove(CommandSender sender, Actor a, Nation n, UUID who, String reason) {
        UUID me = a.getUniqueId();
        String error = !officer(n, me) ? "You need IMMIGRATION in " + n.group + "." : who == null || reason.isBlank() || who.equals(me) ? "Usage: /immigration remove " + n.group + " <player> <reason>"
            : plugin.nations().isCitizen(n, who) ? "Citizens cannot be removed. Only a court can end a citizenship."
            : barred(n, who) || plugin.civic().all(n, "removal").anyMatch(e -> who.equals(e.subject()) && Set.of("notice", "contested", "appealed").contains(e.state())) ? "There is already a removal against " + Msg.name(who) + "." : null;
        if (error != null) {
            Msg.err(sender, error);
            return;
        }
        int days = number(n, "contest_days", 3);
        Entry e = plugin.civic().add(n, "removal", 0, me, who, 0, reason, "notice", days * DAY);
        plugin.notices().player(who, n, "<yellow>" + esc(n.group) + " wants you to leave: " + esc(reason) + "</yellow> A judge decides if you contest it within " + days + " days: /immigration contest " + e.id() + " <your answer>".replace("<", "\\<"), true);
        plugin.db().exec(c -> Db.log(c, n.id, "REMOVAL", me, who, "Notice #" + e.id() + ": " + reason));
        Msg.ok(sender, "Notice #" + e.id() + " given. It becomes an order in " + days + " days unless " + Msg.name(who) + " contests it.");
    }

    private void answer(CommandSender sender, Actor a, Nation n, Entry e, String sub, String text) {
        boolean contest = sub.equals("contest");
        long window = Math.max(24, n.number("appeal_window_hours")) * 3_600_000L;
        Entry order = plugin.civic().active(n, "barred").filter(x -> x.ref() == e.id()).findFirst().orElse(null);
        String error = !a.getUniqueId().equals(e.subject()) ? "Only the person concerned can answer." : text.isBlank() ? "Say why: /immigration " + sub + " " + e.id() + " <statement>"
            : contest ? e.state().equals("notice") ? null : "It is too late to contest this. You may be able to appeal: /immigration appeal " + e.id() + " <statement>"
            : !e.state().equals("ordered") || order == null || System.currentTimeMillis() - order.created() > window || notes(n, e).anyMatch(x -> x.state().equals("appeal")) ? "This order can no longer be appealed." : null;
        if (error != null) {
            Msg.err(sender, error);
            return;
        }
        plugin.civic().add(n, "removal_note", e.id(), a.getUniqueId(), e.subject(), 0, text, sub, 0);
        // A contested notice waits for its judge, however long that takes.
        plugin.civic().save(new Entry(e.id(), e.nation(), e.kind(), e.ref(), e.actor(), e.subject(), 0, e.detail(), contest ? "contested" : "appealed", e.created(), 0));
        if (order != null) {
            plugin.civic().change(order, "appealed");
        }
        for (UUID u : judges(n)) {
            plugin.notices().player(u, n, esc(a.getName()) + (contest ? " contests" : " appeals") + " removal #" + e.id() + ". /immigration rule " + e.id() + " uphold|cancel " + "\\<reason>", false);
        }
        Msg.ok(sender, contest ? "Contested. A judge will decide, and you may stay until then." : "Appealed. Another judge will decide, and the order does not apply until then.");
    }

    private java.util.stream.Stream<Entry> notes(Nation n, Entry removal) {
        return plugin.civic().all(n, "removal_note").filter(x -> x.ref() == removal.id());
    }

    private Set<UUID> judges(Nation n) {
        Set<UUID> out = new HashSet<>(plugin.nations().holdersOf(n, Perm.JUDGE));
        out.addAll(plugin.nations().holdersOf(n, Perm.APPEALS_JUDGE));
        return out;
    }

    private void judge(CommandSender sender, Actor a, Nation n, Entry e, String choice, String reason) {
        UUID me = a.getUniqueId();
        boolean appeal = e.state().equals("appealed");
        boolean first = notes(n, e).anyMatch(x -> x.state().startsWith("ruled") && me.equals(x.actor()));
        String error = !judges(n).contains(me) ? "Only a judge can rule on a removal." : !appeal && !e.state().equals("contested") ? "Nothing is waiting for a ruling here."
            : me.equals(e.actor()) || me.equals(e.subject()) ? "You are part of this matter, so another judge has to rule." : first ? "You ruled on this before, so the appeal goes to another judge."
            : !Set.of("uphold", "cancel").contains(choice) || reason.isBlank() ? "Usage: /immigration rule " + e.id() + " <uphold|cancel> <reason>" : null;
        if (error != null) {
            Msg.err(sender, error);
            return;
        }
        plugin.civic().add(n, "removal_note", e.id(), me, e.subject(), 0, reason, "ruled_" + choice, 0);
        if (choice.equals("uphold")) {
            order(n, e, reason + (appeal ? " This is final." : " You can appeal: /immigration appeal " + e.id()));
        } else {
            plugin.civic().change(e, "cancelled");
            plugin.notices().player(e.subject(), n, "The removal against you is cancelled: " + esc(reason), true);
        }
        plugin.db().exec(c -> Db.log(c, n.id, "REMOVAL", me, e.subject(), "Removal #" + e.id() + " " + (choice.equals("uphold") ? "upheld" : "cancelled") + ": " + reason));
        Msg.ok(sender, "Ruled.");
    }

    /** The person has to leave: permits end, and new ones are refused for a while. */
    private void order(Nation n, Entry e, String why) {
        plugin.civic().change(e, "ordered");
        plugin.civic().all(n, "visa").filter(x -> e.subject().equals(x.subject()) && Set.of("active", "pending", "unpaid").contains(x.state())).toList().forEach(x -> plugin.civic().change(x, "revoked"));
        plugin.civic().add(n, "barred", e.id(), e.actor(), e.subject(), 0, e.detail(), "active", Math.max(1, number(n, "barred_days", 30)) * DAY);
        plugin.notices().player(e.subject(), n, "<red>You have been ordered to leave " + esc(n.group) + ".</red> " + esc(why), true);
        land(n, e.subject());
    }

    private void fine(CommandSender sender, Actor a, Nation n, UUID who) {
        int fine = number(n, "overstay_fine", 0);
        long now = System.currentTimeMillis();
        boolean over = who != null && status(n, who).equals("none") && (barred(n, who) || plugin.civic().all(n, "visa").anyMatch(e -> who.equals(e.subject()) && Set.of("expired", "revoked").contains(e.state())));
        Land.Plot at = who == null || Bukkit.getPlayer(who) == null ? null : plugin.land().plotAt(Bukkit.getPlayer(who).getLocation());
        String error = !officer(n, a.getUniqueId()) ? "You need IMMIGRATION in " + n.group + "." : who == null || who.equals(a.getUniqueId()) ? "Usage: /immigration fine " + n.group + " <player>"
            : fine == 0 ? "The law sets no fine for overstaying (overstay_fine)." : !over ? Msg.name(who) + " has not overstayed."
            : at == null || at.nationId != n.id ? Msg.name(who) + " must be on " + n.group + "'s land when you fine them."
            : plugin.civic().all(n, "overstay").anyMatch(e -> who.equals(e.subject()) && now - e.created() < 7 * DAY) ? Msg.name(who) + " was fined in the last week." : null;
        if (error != null) {
            Msg.err(sender, error);
            return;
        }
        Entry e = plugin.civic().add(n, "overstay", 0, a.getUniqueId(), who, fine, "Overstayed", "violation", 0);
        plugin.treasury().charge(n, null, who, fine, null, "overstay", "overstay:" + e.id());
        Msg.ok(sender, "Fined " + Msg.name(who) + " " + Treasury.money(n, fine) + ".");
    }

    // ------------------------------------------------------------------ giving up citizenship

    private void renounce(CommandSender sender, Actor a, Nation n, boolean sure) {
        UUID me = a.getUniqueId();
        var group = GroupManager.getGroup(n.group);
        if (group == null || !plugin.nations().isCitizen(n, me) || group.isOwner(me)) {
            Msg.err(sender, group != null && group.isOwner(me) ? "You own the nation's group. Hand it over first." : "You are not a citizen of " + n.group + ".");
            return;
        }
        int days = number(n, "settle_days", 14);
        if (!sure) {
            Msg.send(sender, "<yellow>You would give up your citizenship of " + esc(n.group) + " and every office you hold.</yellow> <gray>Debts, fines and open cases stay. You get " + days
                + " days to sell your land or get a permit. To go on: /immigration renounce " + esc(n.group) + " confirm");
            return;
        }
        group.removeMemberAsync(group.getOwner(), me, result -> {
            if (!result.success()) {
                Msg.err(sender, result.message());
                return;
            }
            plugin.civic().add(n, "renounced", 0, me, me, 0, "Gave up citizenship", "active", Math.max(1, days) * DAY);
            plugin.nations().syncMembership();
            plugin.db().exec(c -> Db.log(c, n.id, "RENOUNCED", me, null, Msg.name(me) + " gave up their citizenship"));
            Msg.ok(sender, "You are no longer a citizen of " + n.group + ". What you owe stays owed. You have " + days + " days to sell your land or apply for a permit: /immigration apply " + n.group + " resident <why>");
        });
    }

    /** Tells the land registrars about land whose owner may no longer own it. They decide; nothing is taken automatically. */
    private void land(Nation n, UUID who) {
        List<String> plots = refused(n, who, "own_land") == null ? List.of() : plugin.land().plots(n).stream().filter(p -> who.equals(plugin.land().taxpayer(p))).map(p -> "#" + p.id).toList();
        if (!plots.isEmpty()) {
            plugin.nations().holdersOf(n, Perm.MANAGE_PLOTS).forEach(u -> plugin.notices().player(u, n, esc(Msg.name(who)) + " no longer has the status to own land here but still owns " + String.join(", ", plots) + ".", true));
        }
    }

    // ------------------------------------------------------------------ time and place

    /** Every minute, before the general records expire. */
    void tick() {
        long now = System.currentTimeMillis();
        for (Entry e : List.copyOf(plugin.civic().rows.values())) {
            if (e.expires() == 0 || !Set.of("visa", "removal", "renounced").contains(e.kind()) || !Set.of("active", "notice").contains(e.state())) {
                continue;
            }
            Nation n = plugin.nations().get(e.nation());
            if (n == null || !n.active()) {
                continue;
            }
            boolean over = now >= e.expires();
            if (e.kind().equals("removal")) {
                if (over) {
                    order(n, e, "You did not contest the notice in time. You can still appeal: /immigration appeal " + e.id());
                }
            } else if (over) {
                plugin.civic().change(e, "expired");
                if (LEVELS.indexOf(status(n, e.subject())) < LEVELS.indexOf(e.kind().equals("visa") ? kind(e) : "visitor")) {
                    plugin.notices().player(e.subject(), n, e.kind().equals("visa") ? "Your permit has ended. Renew it or leave: /immigration apply " + n.group + " " + kind(e) + " \\<why>" : "Your time to settle your affairs in " + esc(n.group) + " is over.", true);
                    land(n, e.subject());
                }
            } else if (e.expires() - now < DAY && reminded.add(e.id())) {
                plugin.notices().player(e.subject(), n, (e.kind().equals("visa") ? "Your permit ends " : "Your time to sell your land or get a permit ends ") + Msg.date(new java.sql.Timestamp(e.expires())) + ".", true);
            }
        }
    }

    /** Whether someone may not be on this nation's registered land. People settling up after giving up citizenship may. */
    private boolean unlawful(Nation n, UUID who) {
        return barred(n, who) || (LEVELS.indexOf(status(n, who)) < LEVELS.indexOf(rule(n, "enter", "none")) && plugin.civic().find(n, "renounced", who) == null);
    }

    /** Tells officers when someone enters registered land without the status the law asks for, and notes where such people stay. */
    private void watch() {
        long now = System.currentTimeMillis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            Land.Plot at = plugin.land().plotAt(p.getLocation());
            UUID who = p.getUniqueId();
            Integer before = where.put(who, at == null ? 0 : at.id);
            Nation n = at == null ? null : plugin.nations().get(at.nationId);
            if (n == null || !n.active() || !unlawful(n, who)) {
                continue;
            }
            boolean hints = !rule(n, HINTS, "outline").equals("off");
            if (hints) {
                stay(n, at, who, now);
            }
            if ((before != null && before == at.id) || now - alerted.getOrDefault(n.id + ":" + who, 0L) < 30 * 60_000L) {
                continue;
            }
            alerted.put(n.id + ":" + who, now);
            String least = rule(n, "enter", "none");
            boolean out = barred(n, who);
            Msg.send(p, "<yellow>This is " + esc(n.group) + "'s land. " + (out ? "You have been ordered to leave it." : "You need " + words(least) + " to be here"
                + (least.equals("citizen") ? "." : ": /immigration apply " + esc(n.group) + " " + least + " \\<why>")));
            if (!hints) {
                continue;
            }
            Set<UUID> told = officers(n);
            told.addAll(plugin.nations().holdersOf(n, Perm.ARREST));
            tell(n, told, who, "<white>" + esc(p.getName()) + "</white> entered plot #" + at.id + " (" + esc(at.name) + ") " + (out ? "against an order to leave." : "without " + words(least) + "."));
        }
        where.keySet().removeIf(u -> Bukkit.getPlayer(u) == null);
        stayed.values().removeIf(x -> now - x[1] > DAY);
    }

    private static void tell(Nation n, Set<UUID> officers, UUID about, String text) {
        for (UUID u : officers) {
            Player officer = Bukkit.getPlayer(u);
            if (officer != null && !u.equals(about)) {
                Msg.send(officer, "<gold>[" + esc(n.group) + "]</gold> " + text);
            }
        }
    }

    /**
     * Someone who spends longer on a plot than a passer-by would may be living there. The plot is noted for a day after
     * they were last seen, so logging out inside does not hide it.
     */
    private void stay(Nation n, Land.Plot at, UUID who, long now) {
        long[] time = stayed.computeIfAbsent(at.id + ":" + who, k -> new long[2]);
        time[0] += 2;
        time[1] = now;
        if (time[0] < number(n, "home_minutes", 10) * 60L) {
            return;
        }
        Entry home = plugin.civic().active(n, "home").filter(e -> e.ref() == at.id && who.equals(e.subject())).findFirst().orElse(null);
        if (home == null) {
            plugin.civic().add(n, "home", at.id, null, who, 0, at.name, "active", DAY);
            tell(n, officers(n), who, "Someone without the right permit may be living on plot #" + at.id + " (" + esc(at.name) + "). This is a hint, not a reason to enter without the warrant the law asks for.");
        } else if (home.expires() - now < DAY - 10 * 60_000L) {
            plugin.civic().save(new Entry(home.id(), home.nation(), home.kind(), home.ref(), home.actor(), home.subject(), home.amount(), home.detail(), home.state(), home.created(), now + DAY));
        }
    }

    /**
     * Draws the edge of those plots for immigration officers nearby. It shows the plot and never the person, or it would
     * let officers see through walls.
     */
    private void outline() {
        for (Nation n : plugin.nations().all()) {
            if (!n.active() || !rule(n, HINTS, "outline").equals("outline")) {
                continue;
            }
            List<Entry> homes = plugin.civic().active(n, "home").toList();
            if (homes.isEmpty()) {
                continue;
            }
            Map<Integer, Land.Plot> plots = new HashMap<>();
            homes.stream().filter(e -> unlawful(n, e.subject())).forEach(e -> plugin.land().plots(n).stream().filter(x -> x.id == e.ref()).forEach(x -> plots.put(x.id, x)));
            for (UUID u : plots.isEmpty() ? Set.<UUID>of() : officers(n)) {
                Player officer = Bukkit.getPlayer(u);
                if (officer != null) {
                    plots.values().forEach(x -> edge(officer, x));
                }
            }
        }
    }

    private static void edge(Player officer, Land.Plot plot) {
        var at = officer.getLocation();
        if (!at.getWorld().getName().equals(plot.world)) {
            return;
        }
        var dust = new org.bukkit.Particle.DustOptions(org.bukkit.Color.ORANGE, 1.2f);
        // Only the part within sight is drawn, so a huge plot costs no more than a small one.
        int west = Math.max(plot.x1, at.getBlockX() - SIGHT), east = Math.min(plot.x2 + 1, at.getBlockX() + SIGHT);
        int north = Math.max(plot.z1, at.getBlockZ() - SIGHT), south = Math.min(plot.z2 + 1, at.getBlockZ() + SIGHT);
        if (west > east || north > south) {
            return;
        }
        double y = at.getY() + 1;
        for (int z : new int[] {plot.z1, plot.z2 + 1}) {
            for (int x = west; z >= north && z <= south && x <= east; x++) {
                officer.spawnParticle(org.bukkit.Particle.DUST, x, y, z, 1, 0, 0, 0, 0, dust);
            }
        }
        for (int x : new int[] {plot.x1, plot.x2 + 1}) {
            for (int z = north; x >= west && x <= east && z <= south; z++) {
                officer.spawnParticle(org.bukkit.Particle.DUST, x, y, z, 1, 0, 0, 0, 0, dust);
            }
        }
    }

    private static final int SIGHT = 40;
}
