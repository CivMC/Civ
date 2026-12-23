package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import net.civmc.government.Nations.Nation;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.ACivMod;
import vg.civcraft.mc.civmodcore.dao.DatabaseCredentials;
import vg.civcraft.mc.civmodcore.dao.ManagedDatasource;

/**
 * Player-run governments for Civ: constitutions by government type, offices and permissions, a legislature with a
 * criminal code, criminal and civil courts, police, prisons, fines and bail, elections, treaties and extradition, and
 * a website bridge.
 *
 * <p>Every nation sits on a NameLayer group, and every power is granted by that nation's own constitution.
 */
public final class GovernmentPlugin extends ACivMod {

    private static final Map<String, List<String>> SUBCOMMANDS = Map.ofEntries(
        Map.entry("incident",List.of("report","note","view","list")),
        Map.entry("review",List.of("file","take","rule","appeal","vote","recuse","list","view")),
        Map.entry("gov", List.of("web", "demo")),
        Map.entry("civic",List.of()),
        Map.entry("nation", List.of("types", "list", "found", "info", "settings", "set", "ratify", "seize", "emergency", "log")),
        Map.entry("role", List.of("perms", "list", "info", "create", "delete", "perm", "set", "appoint", "remove", "resign")),
        Map.entry("bill", List.of("create", "preamble", "section", "replace", "unsection", "action", "unaction", "view", "list", "submit", "decree", "assent", "veto")),
        Map.entry("law", List.of("code", "view")),
        Map.entry("leg", List.of("propose", "list", "view", "vote", "close", "decree")),
        Map.entry("warrant", List.of("approve", "deny", "issue", "search", "revoke", "list", "check")),
        Map.entry("case", List.of("file", "charge", "uncharge", "relief", "evidence", "submit", "withdraw", "take", "recuse", "offense", "venue", "schedule", "counsel", "defender",
            "motion", "templates", "rule", "thread", "view", "list", "jury", "serve", "strike", "bail", "forfeit", "convene", "start", "adjourn", "end", "floor", "transcript", "vote", "verdict",
            "sentence", "judgment", "override", "pardon", "appeal", "ruling", "dismiss")),
        Map.entry("suit", List.of("file")),
        Map.entry("habeas", List.of("file", "list", "review")),
        Map.entry("prison", List.of("status", "wand", "create", "delete", "releasepoint", "cell", "cells", "list", "release")),
        Map.entry("election", List.of("methods", "create", "run", "withdraw", "open", "booth", "tally", "audit", "certify", "reject", "handover", "list", "view")),
        Map.entry("treaty", List.of("clauses", "create", "preamble", "clause", "unclause", "invite", "uninvite", "send", "sign", "reject", "withdraw", "view", "list")),
        Map.entry("extradite", List.of("request", "approve", "deny", "list")),
        Map.entry("fine", List.of("list", "pay", "collect", "waive")),
        Map.entry("treasury", List.of("view", "deposit", "ledger", "addvault", "removevault", "audit", "spend", "settle")),
        Map.entry("bail", List.of("pay")),
        Map.entry("salary", List.of("view", "collect")),
        Map.entry("payroll", List.of("view", "run", "bonus")),
        Map.entry("tax", List.of("rules", "set", "bills", "owed", "pay", "collect", "waive", "run")),
        Map.entry("plot", List.of("request", "create", "approve", "deny", "info", "list", "transfer", "assess", "zone", "delete", "rent", "accept", "decline", "leave", "evict", "tenants", "limit")),
        Map.entry("business", List.of("register", "approve", "deny", "suspend", "reinstate", "dissolve", "hire", "fire", "report", "transfer", "info", "list")),
        Map.entry("dept", List.of("list", "info", "policy", "vote", "create", "set", "assign")),
        Map.entry("license", List.of("list", "apply", "pay", "approve", "deny", "revoke", "fine", "set")),
        Map.entry("immigration", List.of("status", "apply", "pay", "renounce", "approve", "deny", "revoke", "remove", "contest", "rule", "appeal", "fine", "rules", "set")),
        Map.entry("rule", List.of("list", "stats", "check", "apply", "withdraw", "appeal", "approve", "refuse", "decide", "note", "reply", "ready", "start", "stop", "drop")),
        Map.entry("war", List.of("declare", "surrender", "list")),
        Map.entry("ticket", List.of("issue", "pay", "contest", "void", "list")),
        Map.entry("petition", List.of("create", "sign", "list")));

    private ManagedDatasource source;
    private Db db;
    private Nations nations;
    private Legislature legislature;
    private Justice justice;
    private Courtroom courtroom;
    private Prisons prisons;
    private Enforcement enforcement;
    private Elections elections;
    private Treasury treasury;
    private Diplomacy diplomacy;
    private Notify notify;
    private Web web;
    private Departments departments;
    private Policies policies;
    private Licenses licenses;
    private Immigration immigration;
    private Stats stats;
    private Rules rules;
    private Taxes taxes;
    private Land land;
    private War war;
    private Citations citations;
    private Measures measures;
    private Incidents incidents;
    private SupremeCourt supreme;
    private Counsel counsel;
    private Demo demo;
    Demo demo() { return demo; }
    Incidents incidents() { return incidents; }
    SupremeCourt supreme() { return supreme; }
    Counsel counsel() { return counsel; }
    private Constitution constitution;
    Constitution constitution() { return constitution; }
    private Civic civic;
    Civic civic() { return civic; }
    Elections elections() { return elections; }
    private final Map<Integer, Object[]> variableCache = new java.util.HashMap<>();

    @Override
    public void onEnable() {
        super.onEnable();
        getConfig().addDefault("web_url", "http://localhost:3000");
        getConfig().options().copyDefaults(true);
        DatabaseCredentials credentials = getConfig().get("database") instanceof DatabaseCredentials c ? c : null;
        if (credentials == null) {
            credentials = new DatabaseCredentials("root", "", "localhost", 3306, "mysql", "government", 5, 10_000L, 600_000L, 7_200_000L);
            getConfig().set("database", credentials);
        }
        saveConfig();
        source = ManagedDatasource.construct(this, credentials);
        if (source == null) {
            severe("Could not connect to the database, disabling.");
            disable();
            return;
        }
        db = new Db(this, source);
        db.registerMigrations();
        if (!source.updateDatabase()) {
            severe("Database migration failed, disabling.");
            disable();
            return;
        }

        nations = new Nations(this);
        legislature = new Legislature(this);
        justice = new Justice(this);
        courtroom = new Courtroom(this);
        prisons = new Prisons(this);
        enforcement = new Enforcement(this);
        elections = new Elections(this);
        treasury = new Treasury(this);
        diplomacy = new Diplomacy(this);
        notify = new Notify(this);
        web = new Web(this);
        departments = new Departments(this);
        policies = new Policies(this);
        licenses = new Licenses(this);
        immigration = new Immigration(this);
        stats = new Stats(this);
        rules = new Rules(this);
        LawRules.rules = rules;
        taxes = new Taxes(this);
        land = new Land(this);
        war = new War(this);
        citations = new Citations(this);
        measures = new Measures(this);
        civic = new Civic(this);
        incidents = new Incidents(this);
        supreme = new SupremeCourt(this);
        counsel = new Counsel(this);
        constitution = new Constitution(this);
        demo = new Demo(this);
        Nations.variables = this::variables;
        try {
            db.now(c -> {
                nations.load(c);
                civic.load(c);
                stats.load(c);
                rules.load(c);
                incidents.load(c);
                counsel.load(c);
                demo.load(c);
                justice.load(c);
                courtroom.load(c);
                prisons.load(c);
                elections.load(c);
                treasury.load(c);
                taxes.load(c);
                land.load(c);
                war.load(c);
                return null;
            });
        } catch (SQLException e) {
            getLogger().log(Level.SEVERE, "Could not load government data, disabling.", e);
            disable();
            return;
        }
        registerListener(new Suggest(this));
        registerListener(civic);
        registerListener(incidents);
        registerListener(prisons);
        registerListener(enforcement);
        registerListener(elections);
        registerListener(treasury);
        registerListener(notify);
        registerListener(taxes);
        registerListener(new org.bukkit.event.Listener() {
            @org.bukkit.event.EventHandler
            public void onTransfer(vg.civcraft.mc.namelayer.events.GroupTransferEvent event) {
                Nation n = nations.get(event.getGroup().getName());
                if (n != null && n.active() && n.setting("coup_rule").equals("group_owner")) {
                    Bukkit.getScheduler().runTaskLater(GovernmentPlugin.this, () -> Msg.send(event.getNewOwner(), "<gold>You now own the group behind "
                        + esc(n.group) + ".</gold> Its constitution lets the group owner seize the government: /nation seize " + esc(n.group)), 20L);
                }
            }
        });
        prisons.start();
        enforcement.start();
        web.start();
        courtroom.start();
        immigration.start();
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            nations.syncMembership();
            immigration.tick();
            licenses.tick();
            civic.tick();
            stats.tick();
            rules.tick();
            counsel.tick();
            supreme.tick();
            incidents.cleanup();
            legislature.tick();
            elections.tick();
            justice.tick();
            treasury.tick();
            taxes.tick();
            land.tick();
            policies.tick();
            citations.tick();
        }, 20 * 60L, 20 * 60L);
        exportMeta();
        info("Loaded " + nations.all().size() + " nations.");
    }

    /** Publishes the rule definitions for the website, so its forms always match this plugin version. */
    private void exportMeta() {
        StringBuilder settings = new StringBuilder("[");
        Nations.SETTINGS.forEach((k, d) -> settings.append(settings.length() > 1 ? "," : "").append("{\"key\":").append(json(k)).append(",\"default\":")
            .append(json(d[0])).append(",\"kind\":").append(json(d[1])).append(",\"description\":").append(json(d[2])).append("}"));
        StringBuilder perms = new StringBuilder("[");
        for (Nations.Perm perm : Nations.Perm.values()) {
            perms.append(perms.length() > 1 ? "," : "").append("{\"key\":").append(json(perm.name())).append(",\"description\":").append(json(perm.description)).append("}");
        }
        StringBuilder templates = new StringBuilder("[");
        Justice.TEMPLATES.forEach((k, v) -> templates.append(templates.length() > 1 ? "," : "").append("{\"key\":").append(json(k)).append(",\"text\":").append(json(v)).append("}"));
        StringBuilder clauses = new StringBuilder("[");
        Diplomacy.CLAUSES.forEach((k, v) -> clauses.append(clauses.length() > 1 ? "," : "").append("{\"key\":").append(json(k)).append(",\"text\":").append(json(v)).append("}"));
        StringBuilder methods = new StringBuilder("[");
        for (Elections.Method m : Elections.Method.values()) {
            methods.append(methods.length() > 1 ? "," : "").append("{\"key\":").append(json(m.name())).append(",\"description\":").append(json(m.description)).append("}");
        }
        StringBuilder types = new StringBuilder("[");
        for (Nations.GovType t : Nations.GovType.values()) {
            types.append(types.length() > 1 ? "," : "").append("{\"key\":").append(json(t.name())).append(",\"description\":").append(json(t.description)).append("}");
        }
        Map<String, String> meta = new java.util.HashMap<>(Map.of("settings", settings + "]", "perms", perms + "]", "templates", templates + "]", "clauses", clauses + "]",
            "methods", methods + "]", "types", types + "]",
            "zones", "[" + String.join(",", Taxes.ZONES.stream().sorted().map(GovernmentPlugin::json).toList()) + "]",
            "courts", "[" + String.join(",", Justice.COURT_KINDS.stream().map(GovernmentPlugin::json).toList()) + "]",
            "jurisdictions", "[" + String.join(",", Nations.JURISDICTIONS.stream().sorted().map(GovernmentPlugin::json).toList()) + "]", "actions", "[" + String.join(",", Legislature.ACTIONS.keySet().stream().sorted().map(GovernmentPlugin::json).toList()) + "]"));
        meta.put("policies", Policies.json());
        meta.put("stats", Stats.json());
        meta.put("records", Records.json());
        db.exec(c -> {
            Db.update(c, "REPLACE INTO gov_meta (k,v) VALUES ('civic',?)", json(Civic.MENU));
            Db.update(c, "REPLACE INTO gov_meta (k,v) VALUES ('presets',?)", Constitution.presets());
            for (Map.Entry<String, String> e : meta.entrySet()) {
                Db.update(c, "REPLACE INTO gov_meta (k, v) VALUES (?, ?)", e.getKey(), e.getValue());
            }
        });
    }

    private static String json(String s) {
        StringBuilder out = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                default -> {
                    if (ch < 0x20) {
                        out.append(String.format("\\u%04x", (int) ch));
                    } else {
                        out.append(ch);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    @Override
    public void onDisable() {
        if (enforcement != null) {
            enforcement.shutdown();
        }
        if (civic != null) civic.close();
        if (db != null) db.close();
        if (source != null) {
            source.close();
        }
        super.onDisable();
    }

    Db db() {
        return db;
    }

    Nations nations() {
        return nations;
    }

    Legislature legislature() {
        return legislature;
    }

    Justice justice() {
        return justice;
    }

    Prisons prisons() {
        return prisons;
    }

    Enforcement enforcement() {
        return enforcement;
    }

    Treasury treasury() {
        return treasury;
    }

    Diplomacy diplomacy() {
        return diplomacy;
    }

    Notify notices() {
        return notify;
    }

    Measures measures() {
        return measures;
    }

    /** Live values formula settings can refer to, cached for 30 seconds. */
    Map<String, Double> variables(Nation n) {
        Object[] cached = variableCache.get(n.id);
        if (cached != null && System.currentTimeMillis() - (long) cached[0] < 30_000) {
            @SuppressWarnings("unchecked") Map<String, Double> v = (Map<String, Double>) cached[1];
            return v;
        }
        Map<String, Double> v = new java.util.HashMap<>();
        v.put("citizens", (double) nations.citizens(n).size());
        int[] active = stats == null ? new int[2] : stats.recent(n, 7);
        v.put("active_citizens", (double) active[0]);
        v.put("active_visitors", (double) active[1]);
        v.put("legislators", (double) nations.holdersOf(n, Nations.Perm.VOTE).size());
        v.put("officials", (double) n.roles.values().stream().filter(r -> !r.isCitizen()).mapToInt(r -> r.holders.size()).sum());
        long[] books = treasury == null ? new long[] {0, 0} : treasury.books(n);
        v.put("cash", (double) books[0]);
        v.put("debt", (double) Math.max(0, books[1] - books[0]));
        v.put("plots", (double) (land == null ? 0 : land.plots(n).size()));
        v.put("businesses", (double) (land == null ? 0 : land.businessCount(n)));
        v.put("prisoners", (double) (prisons == null ? 0 : prisons.count(n)));
        v.put("wars", (double) (war == null ? 0 : war.count(n)));
        v.put("days", Math.floor((System.currentTimeMillis() - n.created) / 86_400_000.0));
        variableCache.put(n.id, new Object[] {System.currentTimeMillis(), v});
        return v;
    }

    Licenses licenses() {
        return licenses;
    }

    Immigration immigration() {
        return immigration;
    }

    Stats stats() {
        return stats;
    }

    Rules rules() {
        return rules;
    }

    Policies policies() {
        return policies;
    }

    Departments departments() {
        return departments;
    }

    Taxes taxes() {
        return taxes;
    }

    Land land() {
        return land;
    }

    Courtroom courtroom() {
        return courtroom;
    }

    War war() {
        return war;
    }

    /** Re-reads cached state after a large change (annexation or merger). */
    void reloadCaches() {
        try {
            db.now(c -> {
                justice.load(c);
                prisons.load(c);
                treasury.load(c);
                taxes.load(c);
                land.load(c);
                war.load(c);
                return null;
            });
        } catch (SQLException e) {
            getLogger().log(Level.SEVERE, "Could not reload government caches", e);
        }
    }

    String webUrl() {
        return getConfig().getString("web_url", "http://localhost:3000");
    }

    /** Tells every online citizen of a nation, and the nation's Discord webhook if it has one. */
    void announce(Nation n, String miniMessage) {
        String line = "<gold>[" + esc(n.group) + "]</gold> " + miniMessage;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (nations.isCitizen(n, p.getUniqueId())) {
                Msg.send(p, line);
            }
        }
        notify.webhook(n, miniMessage);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        return dispatch(sender, command.getName().toLowerCase(), args);
    }

    static boolean isSubcommand(String command, String sub) {
        return SUBCOMMANDS.getOrDefault(command, List.of()).contains(sub);
    }

    boolean dispatch(CommandSender sender, String name, String[] given) {
        // "/case view Libria 12" means case 12: the number already says which nation.
        String[] args = given.length > 2 && Suggest.NATION_FIRST.containsKey(name) && java.util.Set.of("case", "bill", "leg", "warrant", "election", "treaty").contains(name)
            && !Suggest.takesNation(name, given[0]) && nations.get(given[1]) != null && Msg.num(given, 1) == null && Msg.num(given, 2) != null
            ? java.util.stream.IntStream.range(0, given.length).filter(i -> i != 1).mapToObj(i -> given[i]).toArray(String[]::new) : given;
        switch (name) {
            case "gov" -> {
                if (args.length > 0 && args[0].equalsIgnoreCase("web") && sender instanceof Player p) {
                    web.code(p);
                } else if (args.length > 0 && args[0].equalsIgnoreCase("demo")) {
                    demo.command(sender, args);
                } else if (args.length > 1 && args[0].equalsIgnoreCase("release") && sender.hasPermission("government.admin")) {
                    java.util.UUID target = Msg.uuid(args[1]);
                    enforcement.uncuff(target, "released by server staff");
                    boolean freed = target != null && prisons.staffRelease(target, "released by server staff");
                    Msg.send(sender, freed ? "<green>Released." : "<gray>Not in custody (cuffs, if any, removed).");
                } else {
                    help(sender);
                }
            }
            case "nation" -> nations.nationCommand(sender, args);
            case "role" -> nations.roleCommand(sender, args);
            case "bill" -> legislature.billCommand(sender, args);
            case "law" -> legislature.lawCommand(sender, args);
            case "leg" -> legislature.legCommand(sender, args);
            case "warrant" -> justice.warrantCommand(sender, args);
            case "case" -> justice.caseCommand(sender, args);
            case "suit" -> justice.suitCommand(sender, args);
            case "habeas" -> justice.habeasCommand(sender, args);
            case "arrest" -> enforcement.arrestCommand(sender, args);
            case "uncuff" -> enforcement.uncuffCommand(sender, args);
            case "detain" -> enforcement.detainCommand(sender, args);
            case "escort" -> enforcement.escortCommand(sender, args);
            case "prison" -> prisons.prisonCommand(sender, args);
            case "election" -> elections.electionCommand(sender, args);
            case "treaty" -> diplomacy.treatyCommand(sender, args);
            case "extradite" -> diplomacy.extraditeCommand(sender, args);
            case "fine" -> treasury.fineCommand(sender, args);
            case "treasury" -> treasury.treasuryCommand(sender, args);
            case "bail" -> treasury.bailCommand(sender, args);
            case "salary" -> treasury.salaryCommand(sender, args);
            case "payroll" -> treasury.payrollCommand(sender, args);
            case "tax" -> taxes.command(sender, args);
            case "plot" -> land.plotCommand(sender, args);
            case "business" -> land.businessCommand(sender, args);
            case "dept" -> departments.command(sender, args);
            case "license" -> licenses.command(sender, args);
            case "immigration" -> immigration.command(sender, args);
            case "rule" -> rules.command(sender, args);
            case "war" -> war.command(sender, args);
            case "ticket" -> citations.command(sender, args);
            case "incident" -> incidents.command(sender,args);
            case "review", "supreme" -> supreme.command(sender,args);
            case "civic" -> civic.command(sender, args);
            case "petition" -> measures.petitionCommand(sender, args);
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
        List<String> subs = SUBCOMMANDS.get(command.getName().toLowerCase());
        List<String> out = new ArrayList<>();
        if (command.getName().equalsIgnoreCase("civic")) {
            if (args.length==1) nations.all().stream().map(n -> n.group).filter(g -> g.toLowerCase().startsWith(args[0].toLowerCase())).forEach(out::add);
            if (args.length==2) Civic.usage.keySet().stream().filter(k -> k.startsWith(args[1].toLowerCase())).forEach(out::add);
            return out;
        }
        if (subs != null && args.length == 1) {
            subs.stream().filter(s -> s.startsWith(args[0].toLowerCase())).forEach(out::add);
        } else if (args.length == 2 && Suggest.takesNation(command.getName().toLowerCase(), args[0])) {
            nations.all().stream().map(n -> n.group).filter(g -> g.toLowerCase().startsWith(args[1].toLowerCase())).forEach(out::add);
        }
        return out;
    }

    private void help(CommandSender sender) {
        Msg.send(sender, """
            <gold><bold>Government</bold></gold> <gray>player-run nations on top of NameLayer groups
            <yellow>/nation</yellow> <gray>found a nation, pick a government type, set its constitution, ratify
            <yellow>/role</yellow> <gray>offices, their permissions, who appoints them, who is eligible
            <yellow>/bill /law /leg</yellow> <gray>draft laws (with attached role and constitution changes), vote, veto
            <yellow>/warrant /arrest /detain /escort /uncuff /ticket</yellow> <gray>police and tickets
            <yellow>/case /suit</yellow> <gray>criminal and civil courts, juries, bail, verdicts, sentences, appeals
            <yellow>/prison</yellow> <gray>prisons, cells, release points   <yellow>/habeas</yellow> <gray>petition staff
            <yellow>/fine /treasury /bail /salary /payroll</yellow> <gray>the treasury, wages, fines, judgments and bail
            <yellow>/tax</yellow> <gray>income, head, property and business taxes   <yellow>/dept</yellow> <gray>departments
            <yellow>/rule</yellow> <gray>the nation's own rules, their forms, and what is counted about you
            <yellow>/plot /business</yellow> <gray>land registry, tenants and the business register
            <yellow>/treaty /extradite /war</yellow> <gray>diplomacy, extradition, war, annexation and merger
            <yellow>/election /petition</yellow> <gray>candidates, referendums, ballot measures, petitions, ballot boxes
            <yellow>/incident /review /case defender</yellow> <gray>incident reports, constitutional review, public defenders
            <yellow>/civic NATION</yellow> <gray>public services, intake and advanced government actions
            <yellow>/gov web</yellow> <gray>log in to the website""");
    }
}
