package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.nio.charset.StandardCharsets;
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
import java.util.concurrent.atomic.AtomicInteger;
import net.civmc.government.Nations.GovType;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import net.civmc.government.Nations.Role;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import vg.civcraft.mc.namelayer.GroupManager;
import vg.civcraft.mc.namelayer.NameLayerAPI;
import vg.civcraft.mc.namelayer.group.Group;

/**
 * A demonstration nation for testing: staff run /gov demo &lt;group&gt; and get a ratified presidential republic with about
 * fifty named citizens (fake accounts that are real NameLayer members) and two months of history: a criminal code,
 * passed, vetoed and failed bills, roll-call votes, certified elections, cases at every stage, a court hierarchy,
 * constitutional rulings, incidents, warrants, a treasury, taxes, land and parties.
 *
 * <p>The staff member who created it is its operator. On the website the operator can act as any of its citizens
 * (personas). The plugin runs those actions as the persona, under every normal rule, but only inside the demo nation:
 * a persona cannot touch any other nation.
 */
final class Demo {

    /** name, offices (comma separated, may be empty). */
    private static final String[][] PEOPLE = {
        {"Aurelia_Vance", "President"}, {"Marcus_Hale", "Vice_President"}, {"Ines_Calder", "Chief_of_Staff"},
        {"Theo_Brandt", "Senate"}, {"Lena_Okafor", "Senate"}, {"Rufus_Pike", "Senate"}, {"Mira_Solberg", "Senate"},
        {"Cyrus_Dane", "Senate"}, {"Petra_Kowal", "Senate"}, {"Elias_Moreau", "Senate"},
        {"Helena_Cross", "Chief_Justice"}, {"Octavia_Reyes", "Supreme_Justice"}, {"Bennett_Shaw", "Supreme_Justice"},
        {"Yara_Lindqvist", "Supreme_Justice"}, {"Gideon_Marsh", "Appeals_Judge"}, {"Sofia_Albrecht", "Appeals_Judge"},
        {"Julian_Frost", "Judge"}, {"Nadia_Petrov", "Judge"}, {"Owen_Tate", "Magistrate"},
        {"Victor_Lang", "Prosecutor"}, {"Clara_Diaz", "Prosecutor"}, {"Samuel_Ortiz", "Public_Defender"},
        {"Rhea_Quinn", "Public_Defender"}, {"Felix_Grant", "Lawyer"},
        {"Dominic_Ward", "Police_Chief"}, {"Ava_Brooks", "Police_Officer"}, {"Kai_Nakamura", "Police_Officer"},
        {"Hugo_Stern", "Detective"}, {"Martha_Kane", "Corrections_Director"}, {"Leo_Fischer", "Prison_Guard"},
        {"Iris_Novak", "Treasury_Secretary"}, {"Ben_Carter", "Tax_Collector"}, {"Zoe_Laurent", "Commerce_Secretary"},
        {"Arthur_Reed", "Land_Commissioner"}, {"Elena_Rossi", "Secretary_of_State"},
        {"Grace_Holm", "Election_Supervisor"}, {"Noah_Weiss", "Poll_Checker"},
        {"Silas_Crane", ""}, {"Tobias_Vale", ""}, {"Wren_Ashby", ""}, {"Jasper_Kidd", ""}, {"Lyra_Moon", ""},
        {"Dexter_Finch", ""}, {"Ivy_Hollow", ""}, {"Rowan_Black", ""}, {"Mabel_Frye", ""}, {"Quentin_Ames", ""}, {"Hazel_Pryce", ""}};

    static UUID uuidOf(String name) {
        return UUID.nameUUIDFromBytes(("CivGovDemo:" + name).getBytes(StandardCharsets.UTF_8));
    }

    private final GovernmentPlugin plugin;
    /** demo nation id -> operator. */
    private final Map<Integer, UUID> operators = new HashMap<>();
    /** persona -> demo nation id. */
    private final Map<UUID, Integer> personas = new HashMap<>();
    private final Map<UUID, String> names = new HashMap<>();

    String name(UUID persona) {
        return names.getOrDefault(persona, Msg.name(persona));
    }

    Demo(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void load(Connection c) throws SQLException {
        operators.clear();
        personas.clear();
        names.clear();
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_demo")) {
            operators.put(Db.i(r, "nation_id"), Db.u(r, "operator"));
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_demo_personas")) {
            personas.put(Db.u(r, "player"), Db.i(r, "nation_id"));
            names.put(Db.u(r, "player"), Db.s(r, "name"));
        }
    }

    /** The demo nation an operator may act in as this persona, or 0. */
    int personaNation(UUID operator, UUID persona) {
        Integer nation = personas.get(persona);
        return nation != null && operator.equals(operators.get(nation)) ? nation : 0;
    }

    boolean isDemo(Nation n) {
        return operators.containsKey(n.id);
    }

    // ------------------------------------------------------------------ /gov demo

    void command(CommandSender sender, String[] args) {
        if (!sender.hasPermission("government.admin") || !(sender instanceof Player p)) {
            Msg.err(sender, "Server staff only, in game: /gov demo <new group name>");
            return;
        }
        String name = Msg.arg(args, 1);
        if (name == null || !name.matches("[A-Za-z0-9_]{3,20}")) {
            Msg.usage(sender, "/gov demo <new group name>   (creates a demo nation full of citizens and history; you can act as any of them on the website)");
            return;
        }
        if (plugin.nations().get(name) != null) {
            Msg.err(sender, name + " is already a nation.");
            return;
        }
        Group existing = GroupManager.getGroup(name);
        if (existing != null && !existing.isOwner(p.getUniqueId())) {
            Msg.err(sender, "The group " + name + " exists and is not yours.");
            return;
        }
        Msg.send(sender, "<gold>Building the demo nation " + esc(name) + "…</gold> <gray>This takes about half a minute.");
        if (existing != null) {
            addPeople(p, existing);
            return;
        }
        NameLayerAPI.getGroupManager().createGroupAsync(p.getUniqueId(), name, null, Integer.MAX_VALUE, true, result -> {
            if (!result.success() || result.group() == null) {
                Msg.err(sender, "Could not create the group: " + result.message());
                return;
            }
            addPeople(p, result.group());
        });
    }

    private void addPeople(Player op, Group group) {
        // Names first, so NameLayer and the website show them.
        plugin.db().query(op, c -> {
            for (String[] person : PEOPLE) {
                Db.update(c, "INSERT IGNORE INTO civproxy.Name_player (uuid, player) VALUES (?, ?)", uuidOf(person[0]), person[0]);
                Db.update(c, "REPLACE INTO gov_names (uuid, name) VALUES (?, ?)", uuidOf(person[0]), person[0]);
            }
            return null;
        }, x -> {
            AtomicInteger pending = new AtomicInteger(PEOPLE.length);
            List<String> failed = new ArrayList<>();
            for (String[] person : PEOPLE) {
                UUID u = uuidOf(person[0]);
                if (group.isMember(u)) {
                    if (pending.decrementAndGet() == 0) {
                        waitForMembers(op, group, failed, 0);
                    }
                    continue;
                }
                group.addMemberAsync(op.getUniqueId(), u, GroupManager.PlayerType.MEMBERS, result -> {
                    if (!result.success()) {
                        failed.add(person[0] + ": " + result.message());
                    }
                    if (pending.decrementAndGet() == 0) {
                        waitForMembers(op, group, failed, 0);
                    }
                });
            }
        });
    }

    /** NameLayer applies membership through its cache; wait until it shows everyone before appointing anyone. */
    private void waitForMembers(Player op, Group group, List<String> failed, int tries) {
        if (!failed.isEmpty()) {
            Msg.err(op, "Some citizens could not be added: " + String.join("; ", failed));
            return;
        }
        Group fresh = GroupManager.getGroup(group.getName());
        long missing = java.util.Arrays.stream(PEOPLE).filter(person -> fresh == null || !fresh.isMember(uuidOf(person[0]))).count();
        if (missing > 0) {
            if (tries >= 30) {
                Msg.err(op, missing + " citizens still do not show as group members. Try /gov demo " + group.getName() + " again in a minute.");
                return;
            }
            Bukkit.getScheduler().runTaskLater(plugin, () -> waitForMembers(op, group, failed, tries + 1), 20L);
            return;
        }
        try {
            Nation n = plugin.db().now(c -> Db.transaction(c, db -> seed(db, op.getUniqueId(), fresh.getName())));
            plugin.reloadCaches();
            plugin.demo().loadQuietly();
            var joined = plugin.civic().joined.computeIfAbsent(n.id, k -> new java.util.HashMap<>());
            for (String[] person : PEOPLE) {
                joined.put(uuidOf(person[0]), System.currentTimeMillis() - 61 * 86_400_000L);
            }
            afterSeed(n, op);
            Msg.send(op, "<green>The demo nation " + esc(n.group) + " is ready.</green> <gray>Open the website (/gov web), sign in, and choose who to act as from the menu at the top.");
        } catch (SQLException e) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "Demo seed failed", e);
            Msg.err(op, "The demo seed failed and was rolled back: " + e.getMessage());
        }
    }

    void loadQuietly() {
        try {
            plugin.db().now(c -> {
                load(c);
                return null;
            });
        } catch (SQLException e) {
            plugin.getLogger().warning("Could not reload demo personas: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ the seed

    private Connection c;
    private int nid;
    private Nation nation;
    /** Civic register entries, added through the register after the transaction: {kind, ref, actor, subject, amount, detail, state, created, expires}. */
    private final List<Object[]> civicRows = new ArrayList<>();
    private final Map<String, UUID> who = new LinkedHashMap<>();
    private final Map<String, Integer> sections = new HashMap<>();

    private static Timestamp ago(double days) {
        return new Timestamp(System.currentTimeMillis() - (long) (days * 86_400_000L));
    }

    private UUID p(String name) {
        return who.get(name);
    }

    private int ins(String sql, Object... args) throws SQLException {
        return Db.insert(c, sql, args);
    }

    private void up(String sql, Object... args) throws SQLException {
        Db.update(c, sql, args);
    }

    private void log(double daysAgo, String type, String actor, String subject, String details) throws SQLException {
        up("INSERT INTO gov_log (nation_id, type, actor, subject, details, at) VALUES (?, ?, ?, ?, ?, ?)", nid, type,
            actor == null ? null : p(actor), subject == null ? null : p(subject), details, ago(daysAgo));
    }

    private Nation seed(Connection db, UUID operator, String group) throws SQLException {
        c = db;
        who.clear();
        sections.clear();
        civicRows.clear();
        for (String[] person : PEOPLE) {
            who.put(person[0], uuidOf(person[0]));
        }
        Nation n = new Nation();
        n.group = group;
        n.type = GovType.PRESIDENTIAL_REPUBLIC;
        n.founder = operator;
        n.created = ago(62).getTime();
        Nations.applyPreset(n);
        Map<String, String> settings = Map.ofEntries(Map.entry("tax_collection", "collectors"), Map.entry("web_voting", "true"),
            Map.entry("max_appeals", "2"), Map.entry("jury_size", "7"), Map.entry("jury_min_pool", "6"), Map.entry("supreme_quorum", "2"),
            Map.entry("judge_appointment_cooldown_hours", "0"), Map.entry("case_bonus_cap", "64"), Map.entry("max_cases_per_target_per_week", "10"),
            Map.entry("election_notice_hours", "1"), Map.entry("election_min_hours", "1"));
        n.settings.putAll(settings);
        nid = ins("INSERT INTO gov_nations (grp, gov_type, founder, ratified, created) VALUES (?, ?, ?, TRUE, ?)", n.group, n.type, operator, ago(62));
        n.id = nid;
        n.ratified = true;
        nation = n;
        for (Role r : n.roles.values()) {
            up("INSERT INTO gov_roles (nation_id, name, appointed_by, eligible_role, remove_on_conviction, seats, department, term_days, max_terms, term_limit_mode) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                nid, r.name, r.appointedBy, r.eligibleRole, r.removeOnConviction, r.seats, r.department, r.termDays, r.maxTerms, r.termMode);
            for (Perm perm : r.perms) {
                up("INSERT INTO gov_role_perms (nation_id, role, perm) VALUES (?, ?, ?)", nid, r.name, perm);
            }
        }
        for (Map.Entry<String, String> e : n.settings.entrySet()) {
            up("INSERT INTO gov_settings (nation_id, k, v) VALUES (?, ?, ?)", nid, e.getKey(), e.getValue());
        }
        for (Nations.Department d : n.departments.values()) {
            up("INSERT INTO gov_departments (nation_id, name, jurisdictions, head_role, policies) VALUES (?, ?, ?, ?, 'head')", nid, d.name, String.join(",", d.jurisdictions), d.headRole);
        }
        up("INSERT INTO gov_demo (nation_id, operator) VALUES (?, ?)", nid, operator);
        for (String[] person : PEOPLE) {
            up("INSERT INTO gov_demo_personas (nation_id, player, name) VALUES (?, ?, ?)", nid, p(person[0]), person[0]);
            up("INSERT IGNORE INTO gov_membership (nation_id, player, joined) VALUES (?, ?, ?)", nid, p(person[0]), ago(61).getTime());
        }
        // Offices. Elected officials began their terms at the last election; appointees earlier.
        for (String[] person : PEOPLE) {
            for (String roleName : person[1].isEmpty() ? new String[0] : person[1].split(",")) {
                Role role = n.role(roleName);
                if (role == null) {
                    continue;
                }
                double since = role.appointedBy.equals("ELECTION") ? 19 : 45;
                UUID u = p(person[0]);
                role.holders.add(u);
                role.since.put(u, ago(since).getTime());
                role.terms.computeIfAbsent(u, k -> new ArrayList<>()).add(new long[] {ago(since).getTime(), 0});
                up("INSERT INTO gov_role_holders (nation_id, role, player, since) VALUES (?, ?, ?, ?)", nid, role.name, u, ago(since));
                up("INSERT INTO gov_role_terms (nation_id, role, player, started) VALUES (?, ?, ?, ?)", nid, role.name, u, ago(since));
                log(since, "APPOINTED", role.appointedBy.equals("ELECTION") ? null : "Aurelia_Vance", person[0],
                    person[0] + " became " + role.name + (role.appointedBy.equals("ELECTION") ? " (won election)" : " (appointed by the President)"));
            }
        }
        // A previous Speaker resigned two days ago; a by-election is open.
        up("INSERT INTO gov_role_terms (nation_id, role, player, started, ended) VALUES (?, 'Speaker', ?, ?, ?)", nid, p("Theo_Brandt"), ago(19), ago(2));
        n.role("Speaker").terms.computeIfAbsent(p("Theo_Brandt"), k -> new ArrayList<>()).add(new long[] {ago(19).getTime(), ago(2).getTime()});
        log(62, "FOUNDED", null, null, group + " founded as PRESIDENTIAL_REPUBLIC");
        log(60, "RATIFIED", null, null, "Constitution ratified as PRESIDENTIAL_REPUBLIC (by the founder)");
        log(2, "REMOVED", "Theo_Brandt", "Theo_Brandt", "Theo_Brandt left Speaker (resigned)");

        laws();
        legislature();
        elections();
        courts();
        cases();
        for (String fill : Verdicts.BACKFILL) {
            up(fill);
        }
        reviews();
        treasury();
        land();
        return n;
    }

    // ------------------------------------------------------------------ laws and bills

    private int bill(String title, String preamble, String sponsor, String status, double created, Double decided) throws SQLException {
        return ins("INSERT INTO gov_bills (nation_id, title, preamble, sponsor, status, created, decided) VALUES (?, ?, ?, ?, ?, ?, ?)",
            nid, title, preamble, p(sponsor), status, ago(created), decided == null ? null : ago(decided));
    }

    private void section(int bill, String code, String title, String heading, String body, int min, int max, int minFine, int maxFine,
                         String jury, Integer convict, boolean bail, String cls, Integer ticket, String status) throws SQLException {
        int id = ins("INSERT INTO gov_sections (nation_id, bill_id, code, title, heading, body, min_days, max_days, min_fine, max_fine, status, jury, convict_percent, bailable, offense_class, ticket_fine)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", nid, bill, code, title, heading, body, min, max, minFine, maxFine, status, jury, convict, bail, cls, ticket);
        sections.put(code, id);
    }

    private void laws() throws SQLException {
        int code = bill("Criminal Code of Veridia", "Whereas a free people need clear laws, fairly enforced, the Senate enacts this Code.", "Lena_Okafor", "enacted", 58, 55.0);
        section(code, "1.1", "PERSON", "ASSAULT", "Striking or injuring another person without lawful excuse. Self-defence is a lawful excuse.", 0, 3, 0, 20, null, null, true, "misdemeanor", null, "active");
        section(code, "1.2", "PERSON", "MURDER", "Unlawfully killing another person with intent.", 3, 14, 0, 64, "required", 100, false, "felony", null, "active");
        section(code, "1.3", "PERSON", "KIDNAPPING", "Confining a person against their will, including by pearl, without lawful authority.", 2, 10, 0, 32, "required", 75, false, "felony", null, "active");
        section(code, "2.1", "PROPERTY", "THEFT", "Taking property belonging to another worth less than 64 diamonds.", 0, 5, 0, 32, null, null, true, "misdemeanor", null, "active");
        section(code, "2.2", "PROPERTY", "GRAND THEFT", "Taking property belonging to another worth 64 diamonds or more.", 2, 10, 0, 64, "required", null, true, "felony", null, "active");
        section(code, "2.3", "PROPERTY", "GRIEFING", "Destroying or defacing structures belonging to another.", 1, 7, 0, 48, null, null, true, "misdemeanor", null, "active");
        section(code, "2.4", "PROPERTY", "TRESPASS", "Entering a registered private plot without the owner's leave.", 0, 1, 0, 8, "none", null, true, "infraction", 4, "active");
        section(code, "3.1", "PUBLIC", "LITTERING", "Dropping rubbish on public land.", 0, 0, 0, 5, "none", null, true, "infraction", 2, "active");
        section(code, "3.2", "PUBLIC", "DISORDERLY CONDUCT", "Disturbing the public peace by fighting, threats or abusive language in public.", 0, 1, 0, 10, null, null, true, "misdemeanor", null, "active");
        section(code, "4.1", "TRADE", "FRAUD", "Obtaining property by deception, including false shop listings.", 1, 7, 0, 64, null, null, true, "felony", null, "active");
        section(code, "4.2", "TRADE", "SMUGGLING", "Bringing contraband into Veridia or evading a lawful tariff.", 0, 5, 0, 48, null, null, true, "misdemeanor", null, "active");
        section(code, "5.1", "JUSTICE", "PERJURY", "Knowingly lying in testimony or a filing before a court of Veridia.", 1, 5, 0, 32, null, null, true, "felony", null, "active");
        section(code, "5.2", "JUSTICE", "ESCAPE", "Leaving lawful custody without release.", 1, 7, 0, 0, null, null, false, "felony", null, "active");
        int order = bill("Public Order (Amendment) Act", "To keep the approaches to the Senate clear.", "Rufus_Pike", "enacted", 24, 21.0);
        section(order, "3.3", "PUBLIC", "LOITERING NEAR THE SENATE", "Remaining within 20 blocks of the Senate without business there.", 0, 1, 0, 8, null, null, true, "infraction", null, "struck");
        int judiciary = bill("Judiciary Act", "To establish the courts of Veridia and the order of appeal.", "Mira_Solberg", "enacted", 52, 50.0);
        for (String[] a : new String[][] {{"courtcreate", "District_Court", "general Judge"}, {"courtcreate", "Small_Claims_Court", "small_claims Magistrate"},
            {"courtcreate", "Court_of_Appeals", "appeals Appeals_Judge"}, {"courtcreate", "Supreme_Court", "supreme Supreme_Justice"},
            {"courtset", "District_Court", "subjects=criminal,civil,constitutional"}, {"courtset", "District_Court", "appeals_to=Court_of_Appeals"},
            {"courtset", "Small_Claims_Court", "appeals_to=Court_of_Appeals"}, {"courtset", "Court_of_Appeals", "appeals_to=Supreme_Court"},
            {"casepay", "Prosecutor", "8 within 14 noappeal"}}) {
            up("INSERT INTO gov_bill_actions (bill_id, type, arg1, arg2) VALUES (?, ?, ?, ?)", judiciary, a[0], a[1], a[2]);
        }
        int budget = bill("Budget Act", "To pay the officers of the Republic and raise the revenue to do so.", "Iris_Novak", "enacted", 47, 45.0);
        for (String[] a : new String[][] {{"salary", "President", "20"}, {"salary", "Senate", "8"}, {"salary", "Chief_Justice", "12"}, {"salary", "Judge", "10"},
            {"salary", "Prosecutor", "8"}, {"salary", "Public_Defender", "8"}, {"salary", "Police_Officer", "6"},
            {"taxset", "income.brackets", "0:0,10:10,30:20"}, {"taxset", "head.amount", "2"}, {"taxset", "property.method", "area"}, {"taxset", "property.rate", "1"}}) {
            up("INSERT INTO gov_bill_actions (bill_id, type, arg1, arg2) VALUES (?, ?, ?, ?)", budget, a[0], a[1], a[2]);
        }
        int curfew = bill("Curfew Act", "To keep the streets quiet after dark.", "Petra_Kowal", "vetoed", 18, 15.0);
        section(curfew, "3.4", "PUBLIC", "CURFEW", "Being outdoors in the capital between midnight and dawn.", 0, 1, 0, 5, null, null, true, "infraction", null, "pending");
        bill("Mining Licence Act", "To require a licence to mine within the capital.", "Elias_Moreau", "rejected", 13, 10.0);
        bill("Harbour Improvement Act", "To fund a new seawall and lighthouse.", "Theo_Brandt", "proposed", 2, null);
        bill("Animal Welfare Act", "To protect pets and livestock from cruelty.", "Lena_Okafor", "draft", 1, null);
        int fireworks = ins("INSERT INTO gov_bills (nation_id, title, preamble, sponsor, status, created, assent_deadline) VALUES (?, ?, ?, ?, 'awaiting_assent', ?, ?)",
            nid, "Fireworks Act", "To allow fireworks on national holidays.", p("Cyrus_Dane"), ago(3), new Timestamp(System.currentTimeMillis() + 10 * 3_600_000L));
        section(fireworks, "3.5", "PUBLIC", "UNSAFE FIREWORKS", "Setting off fireworks within 10 blocks of another player's build, except on national holidays.", 0, 0, 0, 6, "none", null, true, "infraction", 3, "pending");
        log(55, "LAW_ENACTED", "Aurelia_Vance", null, "Bill #" + code + " enacted by assent of Aurelia_Vance (13 sections)");
        log(50, "LAW_ENACTED", "Aurelia_Vance", null, "Bill #" + judiciary + " enacted by assent of Aurelia_Vance (0 sections, 9 actions)");
        log(45, "LAW_ENACTED", "Aurelia_Vance", null, "Bill #" + budget + " enacted by assent of Aurelia_Vance (0 sections, 11 actions)");
        log(21, "LAW_ENACTED", "Aurelia_Vance", null, "Bill #" + order + " enacted by assent of Aurelia_Vance (1 section)");
        log(15, "VETO", "Aurelia_Vance", null, "Bill #" + curfew + " vetoed: The curfew would punish night-shift miners.");
        for (String[] s : new String[][] {{"President", "20"}, {"Senate", "8"}, {"Chief_Justice", "12"}, {"Judge", "10"}, {"Prosecutor", "8"}, {"Public_Defender", "8"}, {"Police_Officer", "6"}}) {
            up("INSERT INTO gov_salaries (nation_id, role, amount) VALUES (?, ?, ?)", nid, s[0], Integer.parseInt(s[1]));
        }
        for (String[] t : new String[][] {{"income.brackets", "0:0,10:10,30:20"}, {"head.amount", "2"}, {"property.method", "area"}, {"property.rate", "1"}}) {
            up("INSERT INTO gov_tax_rules (nation_id, k, v) VALUES (?, ?, ?)", nid, t[0], t[1]);
        }
        up("INSERT INTO gov_case_pay (nation_id, role, rule_text, since) VALUES (?, 'Prosecutor', '8 within 14 noappeal', ?)", nid, ago(50).getTime());
    }

    private static final String[] SENATE = {"Theo_Brandt", "Lena_Okafor", "Rufus_Pike", "Mira_Solberg", "Cyrus_Dane", "Petra_Kowal", "Elias_Moreau"};

    private int proposal(String type, String a1, String a2, String proposer, String electorate, String status, double created, double closes, String... votes) throws SQLException {
        int id = ins("INSERT INTO gov_proposals (nation_id, type, arg1, arg2, proposer, electorate, status, created, closes, decided) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            nid, type, a1, a2, p(proposer), electorate, status, ago(created), ago(closes), status.equals("open") ? null : ago(closes));
        for (int i = 0; i < votes.length && i < SENATE.length; i++) {
            if (!votes[i].equals("-")) {
                up("INSERT INTO gov_proposal_votes (proposal_id, voter, vote) VALUES (?, ?, ?)", id, p(SENATE[i]), votes[i]);
            }
        }
        if (!status.equals("open")) {
            log(closes, status.equals("passed") ? "PASSED" : "FAILED", proposer, null, "#" + id + " " + type + " " + (a1 == null ? "" : a1) + (a2 == null ? "" : " " + a2));
        }
        return id;
    }

    private void legislature() throws SQLException {
        List<Map<String, Object>> bills = Db.rows(c, "SELECT id, title, status FROM gov_bills WHERE nation_id=? ORDER BY id", nid);
        Map<String, Integer> id = new HashMap<>();
        bills.forEach(b -> id.put(Db.s(b, "title"), Db.i(b, "id")));
        proposal("bill", String.valueOf(id.get("Criminal Code of Veridia")), null, "Lena_Okafor", "legislature", "passed", 57, 55.5, "yes", "yes", "yes", "yes", "no", "yes", "yes");
        proposal("bill", String.valueOf(id.get("Judiciary Act")), null, "Mira_Solberg", "legislature", "passed", 51.5, 50.2, "yes", "yes", "abstain", "yes", "yes", "yes", "no");
        proposal("bill", String.valueOf(id.get("Budget Act")), null, "Iris_Novak", "legislature", "passed", 46.5, 45.2, "yes", "yes", "yes", "no", "no", "yes", "yes");
        proposal("bill", String.valueOf(id.get("Public Order (Amendment) Act")), null, "Rufus_Pike", "legislature", "passed", 23, 21.2, "yes", "no", "yes", "no", "yes", "yes", "abstain");
        proposal("bill", String.valueOf(id.get("Curfew Act")), null, "Petra_Kowal", "legislature", "passed", 17, 15.5, "no", "yes", "yes", "no", "yes", "yes", "yes");
        proposal("override", String.valueOf(id.get("Curfew Act")), null, "Petra_Kowal", "legislature", "failed", 14, 12, "no", "no", "yes", "no", "yes", "yes", "no");
        proposal("bill", String.valueOf(id.get("Mining Licence Act")), null, "Elias_Moreau", "legislature", "failed", 12, 10, "no", "no", "no", "yes", "no", "no", "yes");
        proposal("bill", String.valueOf(id.get("Fireworks Act")), null, "Cyrus_Dane", "legislature", "passed", 3, 2.6, "yes", "yes", "no", "yes", "yes", "abstain", "yes");
        proposal("amend", "vote_hours", "36", "Theo_Brandt", "legislature", "passed", 30, 28, "yes", "yes", "yes", "yes", "abstain", "yes", "no");
        proposal("impeach", "Judge", p("Nadia_Petrov").toString(), "Rufus_Pike", "legislature", "failed", 9, 7, "no", "no", "yes", "no", "no", "abstain", "no");
        proposal("salary", "Supreme_Justice", "10", "Iris_Novak", "legislature", "failed", 6, 4, "yes", "no", "no", "yes", "no", "no", "no");
        // Open business on the floor.
        int open = ins("INSERT INTO gov_proposals (nation_id, type, arg1, proposer, electorate, status, created, closes) VALUES (?, 'bill', ?, ?, 'legislature', 'open', ?, ?)",
            nid, String.valueOf(id.get("Harbour Improvement Act")), p("Theo_Brandt"), ago(1.5), new Timestamp(System.currentTimeMillis() + 30 * 3_600_000L));
        for (String[] v : new String[][] {{"Theo_Brandt", "yes"}, {"Lena_Okafor", "yes"}, {"Rufus_Pike", "no"}, {"Mira_Solberg", "yes"}}) {
            up("INSERT INTO gov_proposal_votes (proposal_id, voter, vote) VALUES (?, ?, ?)", open, p(v[0]), v[1]);
        }
        ins("INSERT INTO gov_proposals (nation_id, type, arg1, arg2, proposer, electorate, status, created, closes) VALUES (?, 'amend', 'jury_size', '9', ?, 'legislature', 'open', ?, ?)",
            nid, p("Cyrus_Dane"), ago(0.5), new Timestamp(System.currentTimeMillis() + 40 * 3_600_000L));
        up("UPDATE gov_bills SET status='rejected' WHERE id=?", id.get("Mining Licence Act"));
    }

    // ------------------------------------------------------------------ elections

    private void elections() throws SQLException {
        // Presidential election 20 days ago.
        int pres = ins("INSERT INTO gov_elections (nation_id, role, electorate, method, seats, status, supervisor, hours, created, closes) VALUES (?, 'President', 'Citizen', 'PLURALITY', 1, 'certified', ?, 48, ?, ?)",
            nid, p("Grace_Holm"), ago(25), ago(20));
        String[][] presCands = {{"Aurelia_Vance", "Unity", "Steady hands, open courts and a balanced budget."}, {"Cyrus_Dane", "Reform", "Lower taxes, fewer laws, more freedom."},
            {"Wren_Ashby", null, "An independent voice for the farmers of the north."}};
        for (String[] cand : presCands) {
            up("INSERT INTO gov_candidates (election_id, player, party, statement, filed) VALUES (?, ?, ?, ?, ?)", pres, p(cand[0]), cand[1], cand[2], ago(24));
        }
        int[] presVotes = {17, 11, 5};
        ballots(pres, presCands, presVotes);
        up("INSERT INTO gov_election_results (election_id, player, votes) VALUES (?, ?, 17)", pres, p("Aurelia_Vance"));
        up("INSERT INTO gov_certifications (election_id, checker) VALUES (?, ?)", pres, p("Noah_Weiss"));
        log(20, "CERTIFIED", "Noah_Weiss", null, "#" + pres + " President: Aurelia_Vance (17) elected");
        // Senate election, approval voting, 7 seats.
        int senate = ins("INSERT INTO gov_elections (nation_id, role, electorate, method, seats, status, supervisor, hours, created, closes) VALUES (?, 'Senate', 'Citizen', 'APPROVAL', 7, 'certified', ?, 48, ?, ?)",
            nid, p("Grace_Holm"), ago(25), ago(20));
        String[] senCands = {"Theo_Brandt", "Lena_Okafor", "Rufus_Pike", "Mira_Solberg", "Cyrus_Dane", "Petra_Kowal", "Elias_Moreau", "Mabel_Frye", "Quentin_Ames", "Hazel_Pryce"};
        int[] senVotes = {24, 22, 19, 18, 17, 15, 14, 12, 9, 6};
        for (int i = 0; i < senCands.length; i++) {
            up("INSERT INTO gov_candidates (election_id, player, party, statement, filed) VALUES (?, ?, ?, ?, ?)", senate, p(senCands[i]), i % 2 == 0 ? "Unity" : "Reform",
                "Serving the people of Veridia.", ago(24));
            if (i < 7) {
                up("INSERT INTO gov_election_results (election_id, player, votes) VALUES (?, ?, ?)", senate, p(senCands[i]), senVotes[i]);
            }
        }
        for (int v = 0; v < 30; v++) {
            List<String> picks = new ArrayList<>();
            for (int i = 0; i < senCands.length; i++) {
                if ((v * 7 + i * 3) % 30 < senVotes[i]) {
                    picks.add(p(senCands[i]).toString());
                }
            }
            up("INSERT INTO gov_ballots (election_id, choices) VALUES (?, ?)", senate, String.join(",", picks));
            up("INSERT INTO gov_voters (election_id, voter) VALUES (?, ?)", senate, p(PEOPLE[v][0]));
        }
        up("INSERT INTO gov_certifications (election_id, checker) VALUES (?, ?)", senate, p("Noah_Weiss"));
        log(20, "CERTIFIED", "Noah_Weiss", null, "#" + senate + " Senate: 7 elected");
        // Referendum on jury size, 26 days ago.
        int ref = ins("INSERT INTO gov_elections (nation_id, role, electorate, method, seats, status, supervisor, hours, created, closes) VALUES (?, 'REFERENDUM', 'Citizen', 'PLURALITY', 1, 'certified', ?, 48, ?, ?)",
            nid, p("Grace_Holm"), ago(30), ago(26));
        up("INSERT INTO gov_measures (election_id, nation_id, type, arg1, arg2, question, origin, status, yes, no) VALUES (?, ?, 'amend', 'jury_size', '7', 'Shall the nation amend jury_size to 7?', 'initiative', 'passed', 22, 9)", ref, nid);
        int pet = ins("INSERT INTO gov_petitions (nation_id, election_id, type, arg2, question, author, status, created) VALUES (?, ?, 'amend', 'amend jury_size 7', 'amend jury_size 7', ?, 'qualified', ?)",
            nid, ref, p("Mabel_Frye"), ago(29));
        for (int i = 37; i < 45; i++) {
            up("INSERT INTO gov_petition_signatures (petition_id, signer) VALUES (?, ?)", pet, p(PEOPLE[i][0]));
        }
        for (int v = 0; v < 31; v++) {
            up("INSERT INTO gov_voters (election_id, voter) VALUES (?, ?)", ref, p(PEOPLE[v][0]));
            up("INSERT INTO gov_ballots (election_id, choices) VALUES (?, '')", ref);
        }
        log(26, "MEASURE_PASSED", "Noah_Weiss", null, "Measure jury_size 7 passed 22-9");
        // Open by-election for Speaker, with a petition gathering signatures.
        int speaker = ins("INSERT INTO gov_elections (nation_id, role, electorate, method, seats, status, supervisor, hours, created, notice_until) VALUES (?, 'Speaker', 'Citizen', 'RCV', 1, 'filing', ?, 24, ?, ?)",
            nid, p("Grace_Holm"), ago(1.5), ago(0.5));
        up("INSERT INTO gov_candidates (election_id, player, party, statement, filed) VALUES (?, ?, 'Unity', 'Order on the floor, fairness to all.', ?)", speaker, p("Mira_Solberg"), ago(1.2));
        up("INSERT INTO gov_candidates (election_id, player, party, statement, filed) VALUES (?, ?, 'Reform', 'Shorter debates, faster laws.', ?)", speaker, p("Petra_Kowal"), ago(1.0));
        int lib = ins("INSERT INTO gov_petitions (nation_id, election_id, type, arg2, question, author, status, created) VALUES (?, ?, 'question', 'question Should Veridia build a public library?', 'question Should Veridia build a public library?', ?, 'open', ?)",
            nid, speaker, p("Hazel_Pryce"), ago(1));
        for (String s : new String[] {"Hazel_Pryce", "Ivy_Hollow", "Quentin_Ames"}) {
            up("INSERT INTO gov_petition_signatures (petition_id, signer) VALUES (?, ?)", lib, p(s));
        }
    }

    private void ballots(int election, String[][] cands, int[] votes) throws SQLException {
        int voter = 0;
        for (int i = 0; i < cands.length; i++) {
            for (int k = 0; k < votes[i]; k++) {
                up("INSERT INTO gov_ballots (election_id, choices) VALUES (?, ?)", election, p(cands[i][0]).toString());
                up("INSERT INTO gov_voters (election_id, voter) VALUES (?, ?)", election, p(PEOPLE[voter++ % PEOPLE.length][0]));
            }
        }
    }

    // ------------------------------------------------------------------ courts and cases

    private void courts() throws SQLException {
        up("INSERT INTO gov_courts (nation_id, name, kind, judge_role, jury, max_damages, priority, appeals_to, subjects) VALUES (?, 'District Court', 'general', 'Judge', 'default', NULL, 1, 'Court of Appeals', 'criminal,civil,constitutional')", nid);
        up("INSERT INTO gov_courts (nation_id, name, kind, judge_role, jury, max_damages, priority, appeals_to, subjects) VALUES (?, 'Small Claims Court', 'small_claims', 'Magistrate', 'never', 50, 0, 'Court of Appeals', '')", nid);
        up("INSERT INTO gov_courts (nation_id, name, kind, judge_role, jury, max_damages, priority, appeals_to, subjects) VALUES (?, 'Court of Appeals', 'appeals', 'Appeals_Judge', 'never', NULL, 2, 'Supreme Court', '')", nid);
        up("INSERT INTO gov_courts (nation_id, name, kind, judge_role, jury, max_damages, priority, appeals_to, subjects) VALUES (?, 'Supreme Court', 'supreme', 'Supreme_Justice', 'never', NULL, 3, NULL, '')", nid);
        int prison = ins("INSERT INTO gov_prisons (nation_id, name) VALUES (?, 'Veridia Gaol')", nid);
        up("INSERT INTO gov_cells (nation_id, prison_id, name, world, x1, y1, z1, x2, y2, z2) VALUES (?, ?, 'Cell_A', 'world', 29000, 200, 29000, 29004, 204, 29004)", nid, prison);
    }

    private final Map<String, Integer> incidents = new HashMap<>();

    private int incident(String key, String subject, String other, String reporter, String kind, double daysAgo, String details) throws SQLException {
        int id = plugin.incidents().create(nation, p(subject), other == null ? null : p(other), reporter == null ? null : p(reporter), kind, ago(daysAgo).getTime(), details).id();
        incidents.put(key, id);
        return id;
    }

    private void event(int incident, double daysAgo, String actor, String target, String kind, String detail) throws SQLException {
        up("INSERT INTO gov_incident_events (incident_id, observed, actor, target, kind, detail) VALUES (?, ?, ?, ?, ?, ?)",
            incident, ago(daysAgo).getTime(), p(actor), target == null ? null : p(target), kind, detail);
    }

    private int trial(String defendant, String prosecutor, String judge, String counsel, boolean pd, String status, String court, String verdict, Double verdictAt,
                      double created, String relief, int incident, boolean bench, String venue) throws SQLException {
        return ins("INSERT INTO gov_cases (nation_id, kind, defendant, prosecutor, judge, counsel, status, venue, bench, relief, verdict, verdict_at, created, court, offense_at, submitted_at, incident_id, public_defender, award_round)"
                + " VALUES (?, 'trial', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)",
            nid, p(defendant), p(prosecutor), judge == null ? null : p(judge), counsel == null ? null : p(counsel), status, venue, bench, relief, verdict,
            verdictAt == null ? null : ago(verdictAt), ago(created), court, ago(created + 0.5), status.equals("draft") ? null : ago(created - 0.2), incident, pd);
    }

    private void charge(int caseId, String code, String theory) throws SQLException {
        Map<String, Object> s = Db.row(c, "SELECT * FROM gov_sections WHERE id=?", sections.get(code));
        up("INSERT INTO gov_case_charges (case_id, section_id, code, label, min_days, max_days, min_fine, max_fine, jury, convict_percent, bailable, theory, suspendable) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            caseId, Db.i(s, "id"), code, Legislature.label(s), Db.i(s, "min_days"), Db.i(s, "max_days"), Db.i(s, "min_fine"), Db.i(s, "max_fine"), Db.s(s, "jury"),
            s.get("convict_percent"), Db.b(s, "bailable"), theory, Db.b(s, "suspendable"));
    }

    private void filing(int caseId, String author, String party, String template, String body, String ruling, double daysAgo) throws SQLException {
        up("INSERT INTO gov_case_filings (case_id, author, party, template, body, ruling, created) VALUES (?, ?, ?, ?, ?, ?, ?)",
            caseId, author == null ? new UUID(0, 0) : p(author), party, template, body, ruling, ago(daysAgo));
    }

    private void jury(int caseId, String vote, String... jurors) throws SQLException {
        for (String j : jurors) {
            up("INSERT INTO gov_case_jurors (case_id, player, status, vote) VALUES (?, ?, 'sworn', ?)", caseId, p(j), vote);
        }
    }

    private void cases() throws SQLException {
        // 1. Grand theft: jury conviction, prison and a paid fine, appeal dismissed.
        int i1 = incident("crane", "Silas_Crane", null, "Ava_Brooks", "report", 37, "Silas_Crane seen leaving the Vance Shipping warehouse with three shulker boxes of diamonds. Snitch log attached to case.");
        event(i1, 37, "Ava_Brooks", null, "statement", "I watched him load the boxes onto a horse at 21:40.");
        event(i1, 36.5, "Hugo_Stern", null, "statement", "Snitch logs place Silas_Crane at the warehouse door four times that night.");
        int c1 = trial("Silas_Crane", "Victor_Lang", "Julian_Frost", "Samuel_Ortiz", true, "sentenced", "District Court", "guilty", 33.0, 36, "Six days in the Gaol and a fine of 30 diamonds.", i1, false, "web");
        charge(c1, "2.2", "completed");
        up("INSERT INTO gov_case_evidence (case_id, submitter, url, description, created) VALUES (?, ?, 'https://example.com/veridia/snitch-crane.png', 'Snitch log, warehouse door', ?)", c1, p("Victor_Lang"), ago(35));
        filing(c1, "Samuel_Ortiz", "defense", "NOTICE_OF_APPEARANCE", "Counsel for the defense (Samuel_Ortiz) hereby enters an appearance in Case No. " + c1 + ".", null, 35.5);
        filing(c1, "Samuel_Ortiz", "defense", "PLEA_NOT_GUILTY", "The defendant, Silas_Crane, hereby enters a plea of NOT GUILTY to all charges in Case No. " + c1 + ".", null, 35.4);
        filing(c1, "Samuel_Ortiz", "defense", "MOTION_TO_SUPPRESS", "The defense moves to SUPPRESS the snitch log as unauthenticated.", "denied", 35);
        filing(c1, "Victor_Lang", "prosecution", "OPENING_STATEMENT", "OPENING STATEMENT of the prosecution: the evidence will show the defendant emptied the warehouse.", null, 33.4);
        filing(c1, "Ava_Brooks", "witness", "WITNESS_TESTIMONY", "I saw the defendant load three shulker boxes onto a horse.", null, 33.3);
        filing(c1, "Samuel_Ortiz", "defense", "CLOSING_ARGUMENT", "CLOSING ARGUMENT of the defense: nobody saw what was in the boxes.", null, 33.1);
        jury(c1, "guilty", "Mabel_Frye", "Quentin_Ames", "Hazel_Pryce", "Wren_Ashby", "Lyra_Moon", "Ivy_Hollow", "Dexter_Finch");
        int cell = Db.i(Db.row(c, "SELECT id FROM gov_cells WHERE nation_id=?", nid), "id");
        up("INSERT INTO gov_confinements (nation_id, case_id, prisoner, cell_id, kind, mode, seconds_required, seconds_served, started, status, released) VALUES (?, ?, ?, ?, 'sentence', 'any', 518400, 518400, ?, 'released', ?)",
            nid, c1, p("Silas_Crane"), cell, ago(33), ago(27));
        up("INSERT INTO gov_fines (nation_id, case_id, player, kind, amount, paid, status, due, source_key) VALUES (?, ?, ?, 'fine', 30, 30, 'paid', ?, ?)", nid, c1, p("Silas_Crane"), ago(30), nid + ":sentence:" + c1);
        up("INSERT INTO gov_warrants (nation_id, target, reason, issuer, status, created, closed) VALUES (?, ?, 'Grand theft from Vance Shipping', ?, 'executed', ?, ?)", nid, p("Silas_Crane"), p("Julian_Frost"), ago(36.6), ago(36.2));
        int a1 = ins("INSERT INTO gov_cases (nation_id, kind, parent_id, defendant, prosecutor, judge, counsel, status, bench, relief, verdict, verdict_at, created, court, submitted_at) VALUES (?, 'appeal', ?, ?, ?, ?, ?, 'decided', TRUE, ?, 'affirm', ?, ?, 'Court of Appeals', ?)",
            nid, c1, p("Silas_Crane"), p("Victor_Lang"), p("Gideon_Marsh"), p("Samuel_Ortiz"), "The trial court should have suppressed the snitch log.", ago(28), ago(31), ago(31));
        filing(a1, "Gideon_Marsh", "judge", "ORDER", "IT IS HEREBY ORDERED in Case No. " + a1 + ": the snitch log was properly admitted; the conviction is AFFIRMED.", null, 28);
        up("INSERT INTO gov_case_earnings (case_id, side, player, role, rule_text, amount, eligible_at, state) VALUES (?, 'prosecution', ?, 'Prosecutor', '8 within 14 noappeal', 8, ?, 'void')", c1, p("Victor_Lang"), ago(30).getTime());
        log(33, "VERDICT", "Julian_Frost", "Silas_Crane", "Case #" + c1 + ": guilty (jury 7-0)");
        log(33, "SENTENCE", "Julian_Frost", "Silas_Crane", "Case #" + c1 + ": 6d (any time) in Cell_A and a fine of 30 diamonds");

        // 2. Assault: officer-witnessed fight, the defendant claimed self-defence, jury acquitted.
        int i2 = incident("vale", "Tobias_Vale", "Jasper_Kidd", null, "combat", 30, "First observed hit: Tobias_Vale → Jasper_Kidd at world (1210, 70, -340)");
        event(i2, 30, "Tobias_Vale", "Jasper_Kidd", "hit", "first observed hit · Tobias_Vale → Jasper_Kidd · ENTITY_ATTACK 3.50 damage · officers Kai_Nakamura");
        event(i2, 30, "Jasper_Kidd", "Tobias_Vale", "hit", "return hit (possible self-defense) · Jasper_Kidd → Tobias_Vale · ENTITY_ATTACK 6.00 damage · officers Kai_Nakamura");
        event(i2, 30, "Tobias_Vale", "Jasper_Kidd", "hit", "follow-up hit · Tobias_Vale → Jasper_Kidd · ENTITY_ATTACK 3.50 damage · officers Kai_Nakamura");
        event(i2, 30, "Kai_Nakamura", "Tobias_Vale", "probable_cause", "Warrant exception used by Kai_Nakamura");
        event(i2, 29.8, "Tobias_Vale", null, "statement", "Jasper drew a sword on me first, off-camera, before Kai arrived.");
        int c2 = trial("Tobias_Vale", "Clara_Diaz", "Nadia_Petrov", "Felix_Grant", false, "closed", "District Court", "not_guilty", 26.0, 29, "Two days and a fine of 10.", i2, false, "web");
        charge(c2, "1.1", "completed");
        filing(c2, "Felix_Grant", "defense", "PLEA_NOT_GUILTY", "The defendant, Tobias_Vale, enters a plea of NOT GUILTY: he acted in self-defence.", null, 28.5);
        filing(c2, "Jasper_Kidd", "witness", "WITNESS_TESTIMONY", "He hit me first. I only swung back.", null, 26.5);
        jury(c2, "not_guilty", "Mabel_Frye", "Quentin_Ames", "Hazel_Pryce", "Rowan_Black");
        jury(c2, "guilty", "Wren_Ashby", "Lyra_Moon", "Ivy_Hollow");
        civicRows.add(new Object[] {"arrest", c2, p("Kai_Nakamura"), p("Tobias_Vale"), 0, "arrest on probable cause (incident #" + i2 + ") at world 1210 70 -340 nearby [Jasper_Kidd, Kai_Nakamura]", "closed", ago(30).getTime(), 0L});
        log(26, "VERDICT", "Nadia_Petrov", "Tobias_Vale", "Case #" + c2 + ": not_guilty (jury 3-4)");

        // 3. Fraud: dismissed with prejudice.
        int i3 = incident("kidd", "Jasper_Kidd", null, "Zoe_Laurent", "report", 24, "Shop chest listed 64 iron for 1 diamond; buyers received cobblestone.");
        int c3 = trial("Jasper_Kidd", "Victor_Lang", "Nadia_Petrov", null, false, "dismissed", "District Court", null, null, 23, "Restitution and four days.", i3, false, null);
        charge(c3, "4.1", "completed");
        up("UPDATE gov_cases SET dismissal='prejudice' WHERE id=?", c3);
        filing(c3, "Jasper_Kidd", "defendant", "MOTION_TO_DISMISS", "The defendant moves to DISMISS: the shop was mislabelled by a hopper glitch.", "granted", 20.5);
        log(20, "DISMISSED", "Nadia_Petrov", "Jasper_Kidd", "Case #" + c3 + ": prejudice: the prosecution lost the shop screenshots");

        // 4. Civil suit in small claims: liable, judgment unpaid.
        int c4 = ins("INSERT INTO gov_cases (nation_id, kind, defendant, prosecutor, judge, status, bench, relief, verdict, verdict_at, damages_requested, damages, created, court, submitted_at, offense_at) VALUES (?, 'civil', ?, ?, ?, 'judgment', TRUE, ?, 'liable', ?, 40, 25, ?, 'Small Claims Court', ?, ?)",
            nid, p("Dexter_Finch"), p("Wren_Ashby"), p("Owen_Tate"), "Dexter's sheep trampled my wheat field. 40 diamonds for the lost harvest.", ago(16), ago(19), ago(19), ago(20));
        filing(c4, "Dexter_Finch", "defendant", "ANSWER", "ANSWER: the fence was Wren's responsibility.", null, 18);
        up("INSERT INTO gov_fines (nation_id, case_id, player, kind, payee, amount, paid, status, due, source_key) VALUES (?, ?, ?, 'judgment', ?, 25, 10, 'overdue', ?, ?)",
            nid, c4, p("Dexter_Finch"), p("Wren_Ashby"), ago(13), nid + ":judgment:" + c4 + ":" + p("Wren_Ashby"));

        // 5. Griefing: guilty plea, fine only.
        int i5 = incident("black", "Rowan_Black", null, "Ava_Brooks", "report", 15, "Lava cast over the Okafor Bakery roof.");
        int c5 = trial("Rowan_Black", "Clara_Diaz", "Julian_Frost", "Rhea_Quinn", true, "sentenced", "District Court", "guilty", 12.0, 14, "A fine of 12 diamonds and repairs.", i5, true, "web");
        charge(c5, "2.3", "completed");
        filing(c5, "Rhea_Quinn", "defense", "PLEA_GUILTY", "The defendant, Rowan_Black, enters a plea of GUILTY and will repair the roof.", "granted", 12.2);
        civicRows.add(new Object[] {"plea", c5, p("Clara_Diaz"), p("Rowan_Black"), 0, "12", "approved", ago(12.5).getTime(), 0L});
        up("INSERT INTO gov_fines (nation_id, case_id, player, kind, amount, paid, status, due, source_key) VALUES (?, ?, ?, 'fine', 12, 0, 'unpaid', ?, ?)",
            nid, c5, p("Rowan_Black"), new Timestamp(System.currentTimeMillis() + 2 * 86_400_000L), nid + ":sentence:" + c5);

        // 6. Smuggling: convicted, reversed on appeal.
        int i6 = incident("moon", "Lyra_Moon", null, "Ben_Carter", "report", 22, "Three chests of undeclared netherite found on a boat at the harbour.");
        int c6 = trial("Lyra_Moon", "Victor_Lang", "Julian_Frost", "Felix_Grant", false, "reversed", "District Court", "reversed", 18.0, 21, "Three days and a fine of 40.", i6, true, "web");
        charge(c6, "4.2", "completed");
        int a2 = ins("INSERT INTO gov_cases (nation_id, kind, parent_id, defendant, prosecutor, judge, counsel, status, bench, relief, verdict, verdict_at, created, court, submitted_at) VALUES (?, 'appeal', ?, ?, ?, ?, ?, 'decided', TRUE, ?, 'reverse', ?, ?, 'Court of Appeals', ?)",
            nid, c6, p("Lyra_Moon"), p("Victor_Lang"), p("Sofia_Albrecht"), p("Felix_Grant"), "The tariff was never posted, so nothing was evaded.", ago(11), ago(16), ago(16));
        filing(a2, "Sofia_Albrecht", "judge", "ORDER", "IT IS HEREBY ORDERED: no tariff was in force on netherite. The conviction is REVERSED.", null, 11);

        // 7. Theft: assigned, hearing in two days, public defender, bail set.
        int i7 = incident("hollow", "Ivy_Hollow", "Mabel_Frye", "Kai_Nakamura", "report", 4, "Mabel_Frye reports her enchanted pickaxe missing after Ivy_Hollow visited.");
        int c7 = trial("Ivy_Hollow", "Clara_Diaz", "Julian_Frost", "Rhea_Quinn", true, "assigned", "District Court", null, null, 3, "Two days and the return of the pickaxe.", i7, false, "web");
        charge(c7, "2.1", "completed");
        up("UPDATE gov_cases SET hearing_at=?, bail_amount=20 WHERE id=?", new Timestamp(System.currentTimeMillis() + 2 * 86_400_000L), c7);
        filing(c7, "Rhea_Quinn", "defense", "MOTION_FOR_DISCOVERY", "The defense moves to COMPEL DISCLOSURE of the snitch logs for Mabel's house.", null, 2);

        // 8. Trespass: filed, waiting for a judge.
        int i8 = incident("finch", "Dexter_Finch", null, "Ava_Brooks", "report", 1.5, "Dexter_Finch inside the Reed estate walls after being told to leave.");
        int c8 = trial("Dexter_Finch", "Victor_Lang", null, null, false, "filed", "District Court", null, null, 1.2, "A fine of 6.", i8, true, null);
        charge(c8, "2.4", "completed");

        // 9. A prosecutor's draft.
        int i9 = incident("crane2", "Silas_Crane", null, "Kai_Nakamura", "report", 0.6, "Shouting threats at the market after his release.");
        int c9 = trial("Silas_Crane", "Clara_Diaz", null, null, false, "draft", "District Court", null, null, 0.5, null, i9, false, null);
        charge(c9, "3.2", "completed");

        // 10. Escape: jury in session, some votes still out.
        int i10 = incident("kidd2", "Jasper_Kidd", null, "Leo_Fischer", "report", 8, "Jasper_Kidd broke out of Cell_A while held for questioning.");
        int c10 = trial("Jasper_Kidd", "Victor_Lang", "Nadia_Petrov", "Samuel_Ortiz", true, "in_session", "District Court", null, null, 7, "Three days in the Gaol.", i10, false, "web");
        charge(c10, "5.2", "completed");
        jury(c10, "guilty", "Mabel_Frye", "Hazel_Pryce");
        jury(c10, null, "Quentin_Ames", "Wren_Ashby", "Lyra_Moon", "Ivy_Hollow", "Rowan_Black");

        // 11. A civil suit waiting for a judge.
        ins("INSERT INTO gov_cases (nation_id, kind, defendant, prosecutor, status, bench, relief, damages_requested, created, court, submitted_at, offense_at) VALUES (?, 'civil', ?, ?, 'filed', TRUE, ?, 30, ?, 'District Court', ?, ?)",
            nid, p("Tobias_Vale"), p("Lena_Okafor"), "Tobias broke the glass roof of my greenhouse. 30 diamonds.", ago(0.8), ago(0.8), ago(2));

        // Warrants and tickets.
        up("INSERT INTO gov_warrants (nation_id, target, reason, issuer, status, created) VALUES (?, ?, 'Failure to pay judgment in case #" + c4 + "', ?, 'active', ?)", nid, p("Dexter_Finch"), p("Julian_Frost"), ago(1));
        up("INSERT INTO gov_warrants (nation_id, target, reason, issuer, status, created) VALUES (?, ?, 'Questioning about the harbour fire', ?, 'active', ?)", nid, p("Quentin_Ames"), p("Dominic_Ward"), ago(0.3));
        up("INSERT INTO gov_citations (nation_id, section_id, code, label, player, officer, amount, paid, status, contest_by, created) VALUES (?, ?, '3.1', '§3.1 PUBLIC: LITTERING', ?, ?, 2, 2, 'paid', ?, ?)",
            nid, sections.get("3.1"), p("Rowan_Black"), p("Ava_Brooks"), ago(8), ago(10));
        up("INSERT INTO gov_citations (nation_id, section_id, code, label, player, officer, amount, status, contest_by, created) VALUES (?, ?, '2.4', '§2.4 PROPERTY: TRESPASS', ?, ?, 4, 'issued', ?, ?)",
            nid, sections.get("2.4"), p("Hazel_Pryce"), p("Kai_Nakamura"), new Timestamp(System.currentTimeMillis() + 40 * 3_600_000L), ago(0.4));
        // A fresh fight an officer witnessed, not yet acted on.
        int i11 = incident("fresh", "Quentin_Ames", "Wren_Ashby", null, "combat", 0.2, "First observed hit: Quentin_Ames → Wren_Ashby at world (1180, 68, -300)");
        event(i11, 0.2, "Quentin_Ames", "Wren_Ashby", "hit", "first observed hit · Quentin_Ames → Wren_Ashby · ENTITY_ATTACK 4.00 damage · officers Ava_Brooks");
        event(i11, 0.2, "Wren_Ashby", "Quentin_Ames", "hit", "return hit (possible self-defense) · Wren_Ashby → Quentin_Ames · PROJECTILE 2.50 damage · officers Ava_Brooks");
    }

    private void reviews() throws SQLException {
        // The loitering law: upheld below, struck down by the Supreme Court.
        int r1 = ins("INSERT INTO gov_reviews (nation_id, kind, topic, original, author, grounds, quorum, status, opinion, opened, decided, court, judge, ruling) VALUES (?, 'section', '3.3', ?, ?, ?, 1, 'superseded', ?, ?, ?, 'District Court', ?, 'uphold')",
            nid, "§3.3 PUBLIC: LOITERING NEAR THE SENATE: Remaining within 20 blocks of the Senate without business there.", p("Hazel_Pryce"),
            "Citizens may gather peacefully to petition the Senate; the law punishes doing nothing.", "The Senate may keep its approaches clear.", ago(19), ago(17), p("Julian_Frost"));
        int r2 = ins("INSERT INTO gov_reviews (nation_id, kind, topic, original, author, grounds, quorum, status, opinion, opened, decided, court, parent_id, ruling) VALUES (?, 'section', '3.3', ?, ?, ?, 3, 'final', ?, ?, ?, 'Supreme Court', ?, 'strike')",
            nid, "§3.3 PUBLIC: LOITERING NEAR THE SENATE", p("Hazel_Pryce"), "Appeal by Hazel_Pryce: the District Court ignored the right to petition.",
            "Octavia_Reyes: A law that punishes standing still near the legislature chills petitioning.\nBennett_Shaw: Agreed; no harm is required by the text.\nDissent: Yara_Lindqvist: The Senate may set reasonable limits on its grounds.",
            ago(16), ago(12), r1);
        for (String[] v : new String[][] {{"Octavia_Reyes", "strike", "A law that punishes standing still near the legislature chills petitioning."},
            {"Bennett_Shaw", "strike", "Agreed; no harm is required by the text."}, {"Yara_Lindqvist", "uphold", "The Senate may set reasonable limits on its grounds."}}) {
            up("INSERT INTO gov_review_votes (review_id, justice, choice, reason) VALUES (?, ?, ?, ?)", r2, p(v[0]), v[1], v[2]);
        }
        log(12, "CONSTITUTIONAL_RULING", null, null, "Review #" + r2 + " (section 3.3): STRIKE");
        // The trespass law: upheld by the District Court a few hours ago; the appeal window is open.
        ins("INSERT INTO gov_reviews (nation_id, kind, topic, original, author, grounds, quorum, status, opinion, opened, decided, court, judge, ruling) VALUES (?, 'section', '2.4', ?, ?, ?, 1, 'decided', ?, ?, ?, 'District Court', ?, 'uphold')",
            nid, "§2.4 PROPERTY: TRESPASS", p("Dexter_Finch"), "A plot boundary is invisible in game; nobody can know they crossed it.",
            "The land registry is public and the website shows a map of every plot.", ago(1), ago(0.15), p("Nadia_Petrov"));
        // An interpretation before the Supreme Court, one vote in.
        int r4 = ins("INSERT INTO gov_reviews (nation_id, kind, topic, original, author, grounds, quorum, status, opened, court) VALUES (?, 'question', '-', 'Interpretation requested', ?, ?, 3, 'open', ?, 'Supreme Court')",
            nid, p("Cyrus_Dane"), "May the President pardon someone before a verdict, or only after conviction?", ago(2));
        up("INSERT INTO gov_review_votes (review_id, justice, choice, reason) VALUES (?, ?, 'uphold', 'A pardon follows a conviction; before that there is nothing to pardon.')", r4, p("Bennett_Shaw"));
    }

    // ------------------------------------------------------------------ treasury, land, parties

    private void treasury() throws SQLException {
        int k = 0;
        Treasury.post(c, nid, "demo:" + nid + ":" + k++, "deposit", p("Aurelia_Vance").toString(), 1200, null, null, 0, "Founding endowment from Aurelia_Vance");
        for (int week = 0; week < 6; week++) {
            Treasury.post(c, nid, "demo:" + nid + ":" + k++, "tax_head", null, 90, null, null, 0, "Head tax, week " + (week + 1));
            for (String[] s : new String[][] {{"Aurelia_Vance", "20"}, {"Helena_Cross", "12"}, {"Julian_Frost", "10"}, {"Nadia_Petrov", "10"}, {"Victor_Lang", "8"},
                {"Clara_Diaz", "8"}, {"Samuel_Ortiz", "8"}, {"Rhea_Quinn", "8"}, {"Ava_Brooks", "6"}, {"Kai_Nakamura", "6"}}) {
                String u = p(s[0]).toString();
                int amount = Integer.parseInt(s[1]);
                Treasury.post(c, nid, "demo:" + nid + ":" + k++, "payroll", u, 0, "wages", u, amount, "Wages for " + s[0]);
                if (week < 5) {
                    Treasury.post(c, nid, "demo:" + nid + ":" + k++, "payout", u, -amount, "wages", u, -amount, "Paid out to " + s[0]);
                }
            }
        }
        Treasury.post(c, nid, "demo:" + nid + ":" + k++, "debt_fine", p("Silas_Crane").toString(), 30, null, null, 0, "Debt (fine) paid by Silas_Crane, case fine");
        Treasury.post(c, nid, "demo:" + nid + ":" + k++, "spend", p("Arthur_Reed").toString(), 0, "wages", p("Arthur_Reed").toString(), 60, "Harbour survey (by Iris_Novak)");
        Treasury.post(c, nid, "demo:" + nid + ":" + k++, "payout", p("Arthur_Reed").toString(), -60, "wages", p("Arthur_Reed").toString(), -60, "Paid out to Arthur_Reed");
        Treasury.post(c, nid, "demo:" + nid + ":" + k++, "civic", p("Mira_Solberg").toString(), 0, "wages", p("Mira_Solberg").toString(), 45, "Seawall survey contract #1");
        long period = System.currentTimeMillis() / (168 * 3_600_000L);
        for (String[] person : PEOPLE) {
            boolean paid = person[0].hashCode() % 3 != 0;
            up("INSERT INTO gov_tax_bills (nation_id, period, payer, kind, amount, paid, status, detail, due) VALUES (?, ?, ?, 'head', 2, ?, ?, 'head tax', ?)",
                nid, period, p(person[0]), paid ? 2 : 0, paid ? "paid" : "unpaid", new Timestamp(System.currentTimeMillis() + 2 * 86_400_000L));
        }
        up("INSERT INTO gov_runs (nation_id, kind, period) VALUES (?, 'tax', ?)", nid, period);
    }

    private void land() throws SQLException {
        int x = 30000;
        String[][] plots = {{"Capitol", "government", "nation", "", "0"}, {"Senate_House", "government", "nation", "", "0"},
            {"Vance_Manor", "residential", "player", "Aurelia_Vance", "120"}, {"Harbour_Docks", "commercial", "business", "", "300"},
            {"Okafor_Bakery", "commercial", "business", "", "90"}, {"Reed_Estate", "residential", "player", "Arthur_Reed", "200"},
            {"North_Farms", "agricultural", "player", "Wren_Ashby", "80"}, {"Finch_Pasture", "agricultural", "player", "Dexter_Finch", "60"},
            {"Market_Square", "public", "nation", "", "0"}, {"Iron_Works", "industrial", "player", "Rufus_Pike", "150"}};
        int ship = ins("INSERT INTO gov_businesses (nation_id, name, type, owner, status, fee_paid, created) VALUES (?, 'Vance_Shipping', 'transport', ?, 'active', 10, ?)", nid, p("Aurelia_Vance"), ago(50));
        int bakery = ins("INSERT INTO gov_businesses (nation_id, name, type, owner, status, fee_paid, created) VALUES (?, 'Okafor_Bakery', 'shop', ?, 'active', 10, ?)", nid, p("Lena_Okafor"), ago(48));
        int crane = ins("INSERT INTO gov_businesses (nation_id, name, type, owner, status, fee_paid, note, created) VALUES (?, 'Crane_and_Co', 'services', ?, 'suspended', 10, 'Owner convicted of grand theft', ?)", nid, p("Silas_Crane"), ago(44));
        ins("INSERT INTO gov_businesses (nation_id, name, type, owner, status, fee_paid, created) VALUES (?, 'Moon_Imports', 'transport', ?, 'pending', 10, ?)", nid, p("Lyra_Moon"), ago(0.5));
        for (int[] m : new int[][] {{ship, 0}, {bakery, 1}, {crane, 2}}) {
            String[] staff = new String[][] {{"Aurelia_Vance", "Ines_Calder"}, {"Lena_Okafor", "Ivy_Hollow"}, {"Silas_Crane"}}[m[1]];
            for (int i = 0; i < staff.length; i++) {
                up("INSERT INTO gov_business_members (business_id, player, title) VALUES (?, ?, ?)", m[0], p(staff[i]), i == 0 ? "Owner" : "Clerk");
            }
        }
        up("INSERT INTO gov_business_reports (business_id, revenue, created) VALUES (?, 140, ?)", ship, ago(7));
        up("INSERT INTO gov_business_reports (business_id, revenue, created) VALUES (?, 55, ?)", bakery, ago(7));
        for (int i = 0; i < plots.length; i++) {
            String[] pl = plots[i];
            int x1 = x + (i % 5) * 40, z1 = x + (i / 5) * 40;
            String owner = pl[2].equals("player") ? p(pl[3]).toString() : pl[2].equals("business") ? String.valueOf(pl[0].equals("Harbour_Docks") ? ship : bakery) : null;
            int id = ins("INSERT INTO gov_plots (nation_id, name, world, x1, z1, x2, z2, zone, owner_type, owner, value, status, created) VALUES (?, ?, 'world', ?, ?, ?, ?, ?, ?, ?, ?, 'active', ?)",
                nid, pl[0], x1, z1, x1 + 30, z1 + 30, pl[1], pl[2], owner, Integer.parseInt(pl[4]), ago(55 - i));
            if (pl[0].equals("Reed_Estate")) {
                up("INSERT INTO gov_plot_tenants (plot_id, tenant, rent, next_rent) VALUES (?, ?, 5, NOW() + INTERVAL 5 DAY)", id, p("Mabel_Frye"));
            }
        }
        // Parties, affiliations, a contract with bids, a licence, disclosures.
        String[][] civic = {{"party", "Aurelia_Vance", "", "Unity", "active"}, {"party", "Cyrus_Dane", "", "Reform", "active"},
            {"affiliate", "Aurelia_Vance", "Aurelia_Vance", "Unity", "active"}, {"affiliate", "Lena_Okafor", "Lena_Okafor", "Unity", "active"},
            {"affiliate", "Mira_Solberg", "Mira_Solberg", "Unity", "active"}, {"affiliate", "Theo_Brandt", "Theo_Brandt", "Unity", "active"},
            {"affiliate", "Cyrus_Dane", "Cyrus_Dane", "Reform", "active"}, {"affiliate", "Petra_Kowal", "Petra_Kowal", "Reform", "active"},
            {"affiliate", "Rufus_Pike", "Rufus_Pike", "Reform", "active"}, {"register", "Mabel_Frye", "Mabel_Frye", "Registered", "active"},
            {"license", "Zoe_Laurent", "Lena_Okafor", "bakery", "active"}, {"gift", "Rufus_Pike", "Rufus_Pike", "A stack of iron from the Iron Works guild", "disclosed"},
            {"lobby", "Lyra_Moon", "Elena_Rossi", "Asked for a lower netherite tariff", "disclosed"}};
        for (String[] e : civic) {
            civicRows.add(new Object[] {e[0], 0, p(e[1]), e[2].isEmpty() ? null : p(e[2]), 0, e[3], e[4], ago(30).getTime(),
                e[0].equals("license") ? System.currentTimeMillis() + 20 * 86_400_000L : 0L});
        }
        civicRows.add(new Object[] {"contract", 0, p("Iris_Novak"), null, 120, "Build a stone seawall along the harbour", "active", ago(3).getTime(), 0L});
        for (String[] b : new String[][] {{"Rufus_Pike", "110", "Iron Works crew, 5 days"}, {"Quentin_Ames", "95", "Two builders, 8 days"}}) {
            civicRows.add(new Object[] {"bid", -1, p(b[0]), p("Iris_Novak"), Integer.parseInt(b[1]), b[2], "pending", ago(2).getTime(), 0L});
        }
    }

    // ------------------------------------------------------------------ after the transaction

    private void afterSeed(Nation n, Player op) {
        plugin.nations().register(n);
        int contract = 0;
        for (Object[] e : civicRows) {
            int ref = (int) e[1] == -1 ? contract : (int) e[1];
            Civic.Entry entry = plugin.civic().addAt(n, (String) e[0], ref, (UUID) e[2], (UUID) e[3], (int) e[4], (String) e[5], (String) e[6], (long) e[7], (long) e[8]);
            if (e[0].equals("contract")) {
                contract = entry.id();
            }
        }
        plugin.counsel().set(n, "Prosecutor", "8 within 14 noappeal");
        plugin.announce(n, "<gold>Welcome to " + esc(n.group) + ".</gold> This is a demonstration nation with its own history. Its operator can act as any citizen on the website.");
    }

    /** Names of a demo nation's personas, for the website menu. */
    Set<UUID> personasOf(int nation) {
        Set<UUID> out = new java.util.LinkedHashSet<>();
        personas.forEach((u, id) -> {
            if (id == nation) {
                out.add(u);
            }
        });
        return out;
    }
}
