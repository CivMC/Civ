package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import net.civmc.government.Nations.Role;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;

/**
 * Elections for any office. A supervisor (SUPERVISE_ELECTION) creates the election, candidates file while it is in
 * the filing stage, then the supervisor opens voting and hands out ballot-box lanterns to place around the nation.
 * Voters right-click a ballot box to get a ballot screen. Ballots are stored without the voter's name. The plugin counts
 * them when voting closes; a poll checker (CHECK_POLLS) audits and then certifies or rejects the result. Certified winners
 * take office, replacing the previous holders.
 *
 * No election waits forever for an official. When a job is empty, those who can fill it are told and get a deadline; when
 * its holder does nothing, so does the holder. After that the step happens by itself (see tick).
 */
final class Elections implements Listener {

    /** The supervisor of an election the plugin called or that was handed over. */
    private static final UUID NOBODY = new UUID(0, 0);

    enum Method {
        PLURALITY("Each voter picks up to <seats> candidates; most votes win"),
        WINNER_TAKES_ALL("One office, one pick each; the top candidate wins"),
        APPROVAL("Voters approve any number of candidates; most approvals win"),
        DHONDT("One vote per list, D'Hondt proportional allocation, candidates in filing order"),
        RCV("Ranked choice: voters rank candidates; lowest is eliminated each round until someone has a majority");

        final String description;

        Method(String description) {
            this.description = description;
        }
    }

    private final GovernmentPlugin plugin;
    private final NamespacedKey boxKey;
    /** "world:x:y:z" -> election id. */
    private final Map<String, Integer> boxes = new HashMap<>();

    Elections(GovernmentPlugin plugin) {
        this.plugin = plugin;
        this.boxKey = new NamespacedKey(plugin, "ballot_box");
    }

    void load(Connection c) throws SQLException {
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_ballot_boxes")) {
            boxes.put(Db.s(r, "world") + ":" + Db.i(r, "x") + ":" + Db.i(r, "y") + ":" + Db.i(r, "z"), Db.i(r, "election_id"));
        }
    }

    private static String key(Block b) {
        return b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
    }

    private interface ElectionHandler {
        void handle(Nation n, Map<String, Object> e);
    }

    private void withElection(CommandSender sender, Integer id, ElectionHandler handler) {
        if (id == null) {
            Msg.err(sender, "Give an election number.");
            return;
        }
        plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_elections WHERE id=?", id), e -> {
            Nation n = e == null ? null : plugin.nations().get(Db.i(e, "nation_id"));
            if (n == null) {
                Msg.err(sender, "No election #" + id + ".");
                return;
            }
            if (Nations.fenced(sender, n)) {
                return;
            }
            handler.handle(n, e);
        });
    }

    private boolean supervisor(Actor p, Nation n) {
        return p != null && plugin.nations().check(p, n, Perm.SUPERVISE_ELECTION);
    }

    private boolean inStatus(CommandSender sender, Map<String, Object> e, String status) {
        if (!Db.s(e, "status").equals(status)) {
            Msg.err(sender, "Election #" + Db.i(e, "id") + " is " + Db.s(e, "status") + ", not " + status + ".");
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ /election

    void electionCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor p = Actor.of(sender);
        Integer id = Msg.num(args, 1);
        switch (sub) {
            case "webvote" -> withElection(sender, id, (n, e) -> webVote(sender, p, n, e, Msg.arg(args, 2), Msg.arg(args, 3)));
            case "methods" -> {
                StringBuilder out = new StringBuilder("<gold>Voting methods</gold>");
                for (Method m : Method.values()) {
                    out.append("\n<white>").append(m).append("</white> <gray>").append(esc(m.description));
                }
                Msg.send(sender, out.toString());
            }
            case "create" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null || !supervisor(p, n)) {
                    return;
                }
                boolean referendum = "REFERENDUM".equalsIgnoreCase(Msg.arg(args, 2));
                Role role = referendum ? null : n.role(Msg.arg(args, 2));
                Method method = referendum ? Method.PLURALITY : parse(Msg.arg(args, 3));
                Integer hours = Msg.num(args, referendum ? 3 : 4);
                Role electorate = n.role(referendum ? (args.length > 4 ? args[4] : Nations.CITIZEN) : args.length > 6 ? args[6] : Nations.CITIZEN);
                if ((!referendum && (role == null || role.isCitizen())) || method == null || hours == null || hours < 1 || electorate == null) {
                    Msg.usage(sender, "/election create <nation> <office> <method> <hours> [seats] [electorate role]",
                        "/election create <nation> REFERENDUM <hours> [electorate role]   (measures only, no candidates)", "Methods: /election methods");
                    return;
                }
                if (referendum && !n.flag("ballot_measures")) {
                    Msg.err(sender, n.group + "'s constitution does not allow ballot measures.");
                    return;
                }
                if (hours < n.number("election_min_hours")) {
                    Msg.err(sender, "Voting must last at least " + n.number("election_min_hours") + "h (election_min_hours).");
                    return;
                }
                Integer seatsArg = referendum ? null : Msg.num(args, 5);
                int seats = referendum || method == Method.WINNER_TAKES_ALL ? 1 : seatsArg != null && seatsArg > 0 ? seatsArg : Math.max(1, role.seats);
                String office = referendum ? "REFERENDUM" : role.name;
                Timestamp notice = new Timestamp(System.currentTimeMillis() + n.number("election_notice_hours") * 3_600_000L);
                plugin.db().query(sender, c -> {
                    int eid = Db.insert(c, "INSERT INTO gov_elections (nation_id, role, electorate, method, seats, status, supervisor, hours, notice_until) VALUES (?, ?, ?, ?, ?, 'filing', ?, ?, ?)",
                        n.id, office, electorate.name, method, seats, p.getUniqueId(), hours, notice);
                    ran(c, eid, p.getUniqueId());
                    Db.log(c, n.id, "ELECTION", p.getUniqueId(), null, "#" + eid + " " + (referendum ? "referendum" : "for " + office + " (" + method + ", " + seats + " seats)"));
                    return eid;
                }, eid -> plugin.announce(n, referendum ? "<light_purple>Referendum #" + eid + "</light_purple> called. Measures can be added until voting opens (no earlier than "
                    + Msg.date(notice) + "): /leg propose " + esc(n.group) + " measure " + eid + " ... or /petition create " + esc(n.group) + " " + eid + " ..."
                    : "<white>Election #" + eid + " for " + esc(office) + "</white> (" + method + ", " + seats + " seat" + (seats == 1 ? "" : "s") + ", voters: "
                    + esc(electorate.name) + ") is open for candidates until at least " + Msg.date(notice) + ": /election run " + eid));
            }
            case "run", "withdraw" -> withElection(sender, id, (n, e) -> {
                if (p == null || !inStatus(sender, e, "filing")) {
                    return;
                }
                if (sub.equals("withdraw")) {
                    plugin.db().exec(c -> Db.update(c, "DELETE FROM gov_candidates WHERE election_id=? AND player=?", id, p.getUniqueId()));
                    Msg.ok(sender, "Withdrawn.");
                    return;
                }
                Role role = n.role(Db.s(e, "role"));
                if (role == null) {
                    Msg.err(sender, "A referendum has no candidates.");
                    return;
                }
                if (role.maxTerms > 0 && role.termsServed(p.getUniqueId()) >= role.maxTerms) {
                    Msg.err(sender, "You have served the most terms allowed as " + role.name + " (" + role.maxTerms + " " + role.termMode + ").");
                    return;
                }
                if (!plugin.nations().isCitizen(n, p.getUniqueId())) {
                    Msg.err(sender, "Only citizens of " + n.group + " can run.");
                    return;
                }
                if (role != null && role.eligibleRole != null && !plugin.nations().holds(n, n.role(role.eligibleRole), p.getUniqueId())) {
                    Msg.err(sender, "Candidates for " + role.name + " must hold " + role.eligibleRole + ".");
                    return;
                }
                if (!n.flag("prisoners_can_run") && plugin.prisons().isConfined(p.getUniqueId())) {
                    Msg.err(sender, "Prisoners cannot stand for office.");
                    return;
                }
                String party = plugin.civic().politics.affiliation(n,p.getUniqueId());
                plugin.db().query(sender, c -> {
                    if (!n.flag("supervisor_may_run") && Db.count(c, "SELECT COUNT(*) FROM gov_election_staff WHERE election_id=? AND player=? AND stood_down=FALSE", id, p.getUniqueId()) > 0) {
                        return false;
                    }
                    Db.update(c, "INSERT IGNORE INTO gov_candidates (election_id, player, party) VALUES (?, ?, ?)", id, p.getUniqueId(), party);
                    return true;
                }, ok -> {
                    if (!ok) {
                        Msg.err(sender, "You are running this election and cannot also stand in it. Hand it over first: /election handover " + id);
                        return;
                    }
                    plugin.announce(n, "<white>" + esc(p.getName()) + "</white> is running for " + esc(Db.s(e, "role")) + " (election #" + id + ").");
                });
            });
            case "open" -> withElection(sender, id, (n, e) -> {
                if (!supervisor(p, n) || !inStatus(sender, e, "filing")) {
                    return;
                }
                if (Db.t(e, "notice_until") != null && Db.t(e, "notice_until").getTime() > System.currentTimeMillis()) {
                    Msg.err(sender, "Filing must stay open until " + Msg.date(Db.t(e, "notice_until")) + " (election_notice_hours).");
                    return;
                }
                mayRun(sender, n, p, id, () -> open(sender, n, e, p));
            });
            case "handover" -> withElection(sender, id, (n, e) -> {
                if (p == null || !inStatus(sender, e, "filing")) {
                    return;
                }
                plugin.db().query(sender, c -> {
                    if (Db.update(c, "UPDATE gov_election_staff SET stood_down=TRUE WHERE election_id=? AND player=? AND stood_down=FALSE", id, p.getUniqueId()) == 0) {
                        return false;
                    }
                    Db.update(c, "UPDATE gov_elections SET supervisor=? WHERE id=? AND supervisor=?", NOBODY, id, p.getUniqueId());
                    Db.log(c, n.id, "ELECTION", p.getUniqueId(), null, "#" + id + ": " + p.getName() + " handed the election over");
                    return true;
                }, ok -> {
                    if (!ok) {
                        Msg.err(sender, "You are not running this election.");
                        return;
                    }
                    plugin.announce(n, esc(p.getName()) + " handed over election #" + id + ". Another supervisor runs it, or it goes on by itself.");
                });
            });
            case "booth" -> withElection(sender, id, (n, e) -> {
                Player inGame = p == null ? null : p.ingame();
                if (inGame == null || !supervisor(p, n) || Db.s(e, "status").equals("certified")) {
                    return;
                }
                mayRun(sender, n, p, id, () -> {
                ItemStack lantern = new ItemStack(Material.LANTERN);
                plugin.db().exec(c -> ran(c, id, p.getUniqueId()));
                lantern.editMeta(meta -> {
                    meta.displayName(Msg.mm("<gold>Ballot Box</gold> <gray>#" + id));
                    meta.lore(List.of(Msg.mm("<gray>Election for " + esc(Db.s(e, "role")) + " in " + esc(n.group)),
                        Msg.mm("<gray>Place it; voters right-click it to vote.")));
                    meta.getPersistentDataContainer().set(boxKey, PersistentDataType.INTEGER, id);
                });
                inGame.getInventory().addItem(lantern);
                Msg.ok(sender, "Place the ballot box where voters can reach it.");
                });
            });
            case "tally" -> withElection(sender, id, (n, e) -> {
                if (!supervisor(p, n) || !inStatus(sender, e, "voting")) {
                    return;
                }
                if (Db.t(e, "closes").getTime() > System.currentTimeMillis()) {
                    Msg.err(sender, "Voting is open until " + Msg.date(Db.t(e, "closes")) + ".");
                    return;
                }
                close(sender, n, e, p.getUniqueId());
            });
            case "audit" -> withElection(sender, id, (n, e) -> {
                if (p == null || !(plugin.nations().has(n, p.getUniqueId(), Perm.CHECK_POLLS) || plugin.nations().has(n, p.getUniqueId(), Perm.SUPERVISE_ELECTION))) {
                    Msg.err(sender, "Audits are for poll checkers and supervisors.");
                    return;
                }
                // Not while people vote: it would give away the running totals.
                if (inStatus(sender, e, "counted")) {
                    audit(sender, n, e, p);
                }
            });
            case "certify" -> withElection(sender, id, (n, e) -> {
                if (p != null && inStatus(sender, e, "counted")) {
                    judge(sender, n, e, p, () -> certify(sender, n, e, p.getUniqueId(), p.getName()));
                }
            });
            case "reject" -> withElection(sender, id, (n, e) -> {
                String reason = Msg.rest(args, 2);
                if (p == null || !inStatus(sender, e, "counted")) {
                    return;
                }
                if (reason.length() < 10 || reason.length() > 500) {
                    Msg.err(sender, "Say what was wrong, in 10 to 500 characters. Everyone can read it: /election reject " + id + " <reason>");
                    return;
                }
                judge(sender, n, e, p, () -> reject(sender, n, e, p.getUniqueId(), p.getName(), reason));
            });
            case "list" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                if (n == null) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_elections WHERE nation_id=? ORDER BY id DESC LIMIT 10", n.id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Elections in " + esc(n.group) + "</gold>");
                    rows.forEach(e -> out.append("\n<white>#").append(Db.i(e, "id")).append(" ").append(esc(Db.s(e, "role"))).append("</white> <gray>")
                        .append(Db.s(e, "method")).append(", ").append(Db.s(e, "status"))
                        .append(Db.s(e, "status").equals("voting") ? " until " + Msg.date(Db.t(e, "closes")) : ""));
                    Msg.send(sender, out.toString());
                });
            }
            case "view" -> withElection(sender, id, (n, e) -> plugin.db().query(sender, c -> List.of(
                Db.rows(c, "SELECT player FROM gov_candidates WHERE election_id=?", id),
                Db.rows(c, "SELECT player, votes FROM gov_election_results WHERE election_id=? ORDER BY votes DESC", id),
                Db.rows(c, "SELECT * FROM gov_measures WHERE election_id=? ORDER BY id", id)), lists -> {
                StringBuilder out = new StringBuilder("<gold>Election #" + id + " for " + esc(Db.s(e, "role")) + "</gold> <gray>"
                    + Db.s(e, "method") + ", " + Db.i(e, "seats") + " seat(s), voters: " + esc(Db.s(e, "electorate")) + ", " + Db.s(e, "status"));
                out.append("\n<gray>Candidates: <white>").append(esc(lists.get(0).stream().map(r -> Msg.name(Db.s(r, "player"))).collect(Collectors.joining(", "))));
                if (!lists.get(1).isEmpty()) {
                    out.append("\n<gray>Winners: <white>").append(esc(lists.get(1).stream().map(r -> Msg.name(Db.s(r, "player")) + " (" + Db.i(r, "votes") + ")")
                        .collect(Collectors.joining(", "))));
                }
                lists.get(2).forEach(m -> out.append("\n<light_purple>Measure #").append(Db.i(m, "id")).append("</light_purple> <white>").append(esc(Db.s(m, "question")))
                    .append("</white> <gray>(").append(Db.s(m, "origin")).append(", ").append(Db.s(m, "status"))
                    .append(Db.s(m, "status").equals("ballot") ? "" : ", " + Db.i(m, "yes") + "-" + Db.i(m, "no")).append(")"));
                Msg.send(sender, out.toString());
            }));
            default -> Msg.usage(sender, "Supervisor: /election create <nation> <office> <method> <hours> [seats] [electorate] | create <nation> REFERENDUM <hours>, open <id>, booth <id>, handover <id>",
                "Measures: /leg propose <nation> measure <id> ..., /petition create <nation> <id> ...",
                "Candidates: /election run <id>, withdraw <id>", "Poll checker: /election audit <id>, then certify <id> or reject <id> <reason>",
                "Anyone: /election list <nation>, view <id>, methods");
        }
    }

    private static Method parse(String s) {
        try {
            return s == null ? null : Method.valueOf(s.toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Puts the winners into office, replacing whoever held it before. */
    private int citizens(Nation n) {
        return plugin.nations().citizens(n).size();
    }

    /** Website ballots: /election webvote <id> <uuid,uuid,...> sent by the website on a citizen's behalf. */
    private void webVote(CommandSender sender, Actor p, Nation n, Map<String, Object> e, String choices, String measureChoices) {
        // Nobody hands out ballot boxes in an election that runs itself, so everyone can vote on the website.
        if (p == null || !p.onWeb() || (!n.flag("web_voting") && !n.flag("absentee") && !Db.b(e, "auto"))) {
            Msg.err(sender, n.group + " does not allow voting on the website. Use a ballot box.");
            return;
        }
        Role electorate = n.role(Db.s(e, "electorate"));
        if (electorate == null || !plugin.nations().holds(n, electorate, p.getUniqueId()) || !plugin.civic().politics.eligible(n,p.getUniqueId(),e)) {
            Msg.err(sender, "Only " + Db.s(e, "electorate") + " of " + n.group + " can vote in this election.");
            return;
        }
        int id = Db.i(e, "id");
        Method method = Method.valueOf(Db.s(e, "method"));
        int max = method == Method.DHONDT || method == Method.WINNER_TAKES_ALL ? 1 : method == Method.PLURALITY ? Db.i(e, "seats") : Integer.MAX_VALUE;
        plugin.db().query(sender, c -> {
            Map<String, Object> live = Db.row(c, "SELECT status, closes FROM gov_elections WHERE id=?", id);
            if (live == null || !Db.s(live, "status").equals("voting") || Db.t(live, "closes").getTime() < System.currentTimeMillis()) {
                return "Voting is not open.";
            }
            Set<String> valid = new LinkedHashSet<>();
            Db.rows(c, "SELECT player FROM gov_candidates WHERE election_id=?", id).forEach(r -> valid.add(Db.s(r, "player")));
            List<String> picks = new ArrayList<>();
            for (String s : (choices == null ? "" : choices).split(",")) {
                if (valid.contains(s.trim()) && !picks.contains(s.trim())) {
                    picks.add(s.trim());
                }
            }
            Map<Integer, String> answers = new LinkedHashMap<>();
            Set<Integer> onBallot = new LinkedHashSet<>();
            Db.rows(c, "SELECT id FROM gov_measures WHERE election_id=? AND status='ballot'", id).forEach(r -> onBallot.add(Db.i(r, "id")));
            for (String pair : (measureChoices == null ? "" : measureChoices).split(",")) {
                String[] kv = pair.split("=");
                if (kv.length == 2 && kv[0].matches("\\d+") && onBallot.contains(Integer.parseInt(kv[0])) && (kv[1].equals("yes") || kv[1].equals("no"))) {
                    answers.put(Integer.parseInt(kv[0]), kv[1]);
                }
            }
            if ((picks.isEmpty() && answers.isEmpty()) || picks.size() > max) {
                return picks.size() > max ? "You can pick at most " + max + "." : "Make at least one choice.";
            }
            return cast(c, id, p.getUniqueId(), String.join(",", picks), answers);
        }, error -> {
            if (error != null) {
                Msg.err(sender, error);
            } else {
                Msg.ok(sender, "Your ballot has been cast. It is stored without your name.");
            }
        });
    }

    /** One ballot: that someone voted, and what was voted, are saved together or not at all. Null, or why not. */
    private static String cast(Connection db, int id, UUID voter, String choices, Map<Integer, String> answers) throws SQLException {
        return Db.repeatable(db, c -> {
            if (Db.update(c, "INSERT IGNORE INTO gov_voters (election_id, voter) VALUES (?, ?)", id, voter) == 0) {
                return "You have already voted.";
            }
            Db.insert(c, "INSERT INTO gov_ballots (election_id, choices) VALUES (?, ?)", id, choices);
            for (Map.Entry<Integer, String> a : answers.entrySet()) {
                Db.insert(c, "INSERT INTO gov_measure_votes (measure_id, choice) VALUES (?, ?)", a.getKey(), a.getValue());
            }
            return null;
        });
    }

    // ------------------------------------------------------------------ who runs an election

    /** Puts on record that someone ran this election, whoever called it. */
    static void ran(Connection c, int id, UUID who) throws SQLException {
        Db.update(c, "INSERT INTO gov_election_staff (election_id, player) VALUES (?, ?) ON DUPLICATE KEY UPDATE stood_down=FALSE", id, who);
        Db.update(c, "UPDATE gov_elections SET supervisor=? WHERE id=? AND supervisor=?", who, id, NOBODY);
    }

    /** Goes on unless this person is a candidate where a candidate may not run the election. */
    private void mayRun(CommandSender sender, Nation n, Actor p, int id, Runnable then) {
        if (n.flag("supervisor_may_run")) {
            then.run();
            return;
        }
        plugin.db().query(sender, c -> Db.count(c, "SELECT COUNT(*) FROM gov_candidates WHERE election_id=? AND player=?", id, p.getUniqueId()), standing -> {
            if (standing > 0) {
                Msg.err(sender, "You are a candidate in this election, so someone else has to run it. It also goes on by itself.");
            } else {
                then.run();
            }
        });
    }

    /** Who may decide about a result: independent of the candidates and, where a poll checker is required, of those who ran it. */
    static boolean independent(boolean checkerRequired, boolean checker, boolean supervisor, boolean candidate, boolean ran) {
        return !candidate && (checkerRequired ? checker && !ran : checker || supervisor);
    }

    /** Checks that someone may certify or reject, and has looked at the ballots first. */
    private void judge(CommandSender sender, Nation n, Map<String, Object> e, Actor p, Runnable then) {
        int id = Db.i(e, "id");
        UUID me = p.getUniqueId();
        boolean required = n.flag("poll_checker_required");
        boolean checker = plugin.nations().has(n, me, Perm.CHECK_POLLS);
        boolean supervisor = plugin.nations().has(n, me, Perm.SUPERVISE_ELECTION);
        if (required ? !checker : !(checker || supervisor)) {
            Msg.err(sender, required ? "A poll checker (CHECK_POLLS) decides about the result." : "Only supervisors or poll checkers decide about the result.");
            return;
        }
        plugin.db().query(sender, c -> new int[] {
            Db.count(c, "SELECT COUNT(*) FROM gov_candidates WHERE election_id=? AND player=?", id, me),
            Db.count(c, "SELECT COUNT(*) FROM gov_election_staff WHERE election_id=? AND player=?", id, me),
            Db.count(c, "SELECT COUNT(*) FROM gov_election_audits WHERE election_id=? AND player=?", id, me)}, found -> {
            if (!independent(required, checker, supervisor, found[0] > 0, found[1] > 0)) {
                Msg.err(sender, found[0] > 0 ? "Candidates cannot decide about their own election." : "You ran this election, so an independent poll checker has to decide about the result.");
            } else if (found[2] == 0) {
                Msg.err(sender, "Audit the ballots first: /election audit " + id);
            } else {
                then.run();
            }
        });
    }

    // ------------------------------------------------------------------ the steps, taken by an official or by the clock (by = null)

    private void open(CommandSender sender, Nation n, Map<String, Object> e, Actor by) {
        int id = Db.i(e, "id");
        boolean referendum = Db.s(e, "role").equals("REFERENDUM");
        Timestamp closes = new Timestamp(System.currentTimeMillis() + Db.i(e, "hours") * 3_600_000L);
        plugin.db().query(sender, c -> {
            if (Db.count(c, referendum ? "SELECT COUNT(*) FROM gov_measures WHERE election_id=?" : "SELECT COUNT(*) FROM gov_candidates WHERE election_id=?", id) == 0) {
                if (by == null) {
                    // Asks again after another deadline, not every minute.
                    Db.update(c, "UPDATE gov_elections SET alerted=? WHERE id=?", new Timestamp(System.currentTimeMillis()), id);
                }
                return 0;
            }
            if (by != null) {
                ran(c, id, by.getUniqueId());
            }
            // A candidate who runs the vote could put the ballot boxes where only friends find them, so then everyone can vote on the website too.
            boolean everywhere = by == null || Db.count(c, "SELECT COUNT(*) FROM gov_election_staff s JOIN gov_candidates k ON k.election_id=s.election_id AND k.player=s.player WHERE s.election_id=? AND s.stood_down=FALSE", id) > 0;
            if (Db.update(c, "UPDATE gov_elections SET status='voting', closes=?, auto=?, alert_step=NULL WHERE id=? AND status='filing'", closes, everywhere, id) != 1) {
                return -1;
            }
            Db.log(c, n.id, "ELECTION", by == null ? null : by.getUniqueId(), null, "#" + id + ": voting opened" + (by == null ? " by itself, as nobody did it in time" : ""));
            return everywhere ? 2 : 1;
        }, done -> {
            if (done == 0) {
                if (by == null) {
                    plugin.announce(n, "Election #" + id + " for " + esc(Db.s(e, "role")) + " still needs " + (referendum ? "a measure" : "a candidate: /election run " + id));
                } else {
                    Msg.err(sender, referendum ? "The referendum has no measures yet." : "No candidates have filed yet.");
                }
            } else if (done > 0) {
                plugin.announce(n, "<white>Voting is open in election #" + id + " for " + esc(Db.s(e, "role")) + "</white> until " + Msg.date(closes) + ". "
                    + (by == null ? "Nobody opened it in time, so it opened by itself. Everyone can vote on the website." : done == 2 ? "Someone who runs it is also a candidate, so everyone can vote on the website as well as at a ballot box." : "Find a ballot box and right-click it."));
                if (by != null) {
                    Msg.send(sender, "<gray>Get ballot boxes to place with /election booth " + id);
                }
            }
        });
    }

    /** Counts the votes once voting has closed. The result is provisional until it is certified. */
    private void close(CommandSender sender, Nation n, Map<String, Object> e, UUID by) {
        int id = Db.i(e, "id");
        count(sender, e, result -> {
            Role electorate = n.role(Db.s(e, "electorate"));
            var group = vg.civcraft.mc.namelayer.GroupManager.getGroup(n.group);
            java.util.Collection<UUID> pool = electorate == null || group == null ? List.of() : electorate.isCitizen() ? plugin.nations().citizens(n) : electorate.holders;
            int eligible = Math.max(1, (int) pool.stream().filter(u -> plugin.civic().politics.eligible(n, u, e)).count());
            if (result.voters * 100 < n.number("election_turnout_percent") * eligible) {
                end(n, e, "Election #" + id + " void for low turnout. Offices and measures unchanged.");
                return;
            }
            if (n.flag("runoff") && e.get("runoff_of") == null && Db.i(e, "seats") == 1
                    && Set.of("PLURALITY", "WINNER_TAKES_ALL").contains(Db.s(e, "method")) && result.finalists.size() == 2) {
                runoff(n, e, result.finalists);
                return;
            }
            if (result.winners.isEmpty() && !Db.s(e, "role").equals("REFERENDUM")) {
                end(n, e, "Election #" + id + " has no winner. Incumbent offices unchanged.");
                return;
            }
            plugin.db().query(sender, c -> Db.transaction(c, t -> {
                if (Db.update(t, "UPDATE gov_elections SET status='counted', alert_step=NULL WHERE id=? AND status='voting'", id) != 1) {
                    return false;
                }
                for (Map.Entry<UUID, Integer> w : result.winners.entrySet()) {
                    Db.update(t, "INSERT INTO gov_election_results (election_id, player, votes) VALUES (?, ?, ?)", id, w.getKey(), w.getValue());
                }
                plugin.measures().tally(t, id);
                Db.log(t, n.id, "TALLIED", by, null, "#" + id + ": " + result.summary);
                return true;
            }), counted -> {
                if (counted) {
                    plugin.announce(n, "Provisional result of election #" + id + " for " + esc(Db.s(e, "role")) + ": <white>" + esc(result.summary) + "</white>. "
                        + (n.flag("poll_checker_required") ? "A poll checker now audits it." : "It now has to be certified."));
                }
            });
        });
    }

    /** An election without a result. An office left empty by it is put up for election again. */
    private void end(Nation n, Map<String, Object> e, String why) {
        int id = Db.i(e, "id");
        plugin.db().query(null, c -> Db.update(c, "UPDATE gov_elections SET status='void' WHERE id=? AND status='voting'", id), changed -> {
            if (changed != 1) {
                return;
            }
            plugin.announce(n, why);
            Role role = n.role(Db.s(e, "role"));
            if (role != null && role.appointedBy.equals("ELECTION") && role.holders.isEmpty()) {
                plugin.civic().politics.vacancy(n, role);
            }
        });
    }

    private void audit(CommandSender sender, Nation n, Map<String, Object> e, Actor p) {
        int id = Db.i(e, "id");
        count(sender, e, result -> plugin.db().query(sender, c -> {
            Db.update(c, "REPLACE INTO gov_election_audits (election_id, player, matched) VALUES (?, ?, ?)", id, p.getUniqueId(), result.voters == result.ballots.size());
            return List.of(Db.rows(c, "SELECT voter FROM gov_voters WHERE election_id=?", id),
                Db.rows(c, "SELECT details FROM gov_log WHERE nation_id=? AND type='BALLOT_BOX' AND details LIKE ? ORDER BY id", n.id, "Election #" + id + ":%"));
        }, found -> {
            boolean match = result.voters == result.ballots.size();
            StringBuilder out = new StringBuilder("<gold>Audit of election #" + id + "</gold>\n<reset><gray>Voters recorded: <white>" + result.voters
                + "</white>  Ballots stored: <white>" + result.ballots.size() + "</white> " + (match ? "<green>match" : "<red>MISMATCH") + "\n<reset><gray>Recount: <white>" + esc(result.summary));
            result.rounds.forEach(r -> out.append("\n<reset><gray>").append(esc(r)));
            // Counting cannot be cheated, but who gets to vote can: people let in just before, and ballot boxes taken away.
            long since = Db.t(e, "closes").getTime() - Db.i(e, "hours") * 3_600_000L - 7 * 86_400_000L;
            Map<UUID, Long> joined = plugin.civic().joined.getOrDefault(n.id, Map.of());
            List<String> fresh = found.get(0).stream().map(v -> Db.u(v, "voter")).filter(u -> joined.getOrDefault(u, 0L) > since).map(Msg::name).toList();
            List<String> gone = found.get(0).stream().map(v -> Db.u(v, "voter")).filter(u -> !plugin.nations().isCitizen(n, u)).map(Msg::name).toList();
            out.append("\n<reset><gray>Voters who joined within a week of the vote: <white>").append(fresh.isEmpty() ? "none" : esc(String.join(", ", fresh)));
            out.append("\n<reset><gray>Voters who are no longer citizens: <white>").append(gone.isEmpty() ? "none" : esc(String.join(", ", gone)));
            out.append("\n<reset><gray>Ballot boxes broken during the vote: <white>").append(found.get(1).isEmpty() ? "none" : esc(String.join("; ",
                found.get(1).stream().map(l -> Db.s(l, "details").replaceFirst("^Election #\\d+: ", "")).toList())));
            // In no particular order, or the order of voting would tell who cast which.
            java.util.Collections.shuffle(result.ballots);
            for (int i = 0; i < Math.min(10, result.ballots.size()); i++) {
                out.append("\n<reset><dark_gray>a ballot: ").append(esc(result.ballots.get(i).stream().map(Msg::name).collect(Collectors.joining(" > "))));
            }
            if (!p.onWeb()) {
                out.append("\n<reset><yellow>Next: /election certify ").append(id).append(" or /election reject ").append(id).append(" \\<reason>");
            }
            Msg.send(sender, out.toString());
        }));
    }

    /** Makes a counted result binding. */
    private void certify(CommandSender sender, Nation n, Map<String, Object> e, UUID by, String name) {
        int id = Db.i(e, "id");
        plugin.db().query(sender, c -> Db.transaction(c, t -> {
            if (!matches(t, id)) {
                return null;
            }
            if (Db.update(t, "UPDATE gov_elections SET status='certified' WHERE id=? AND status='counted'", id) != 1) {
                return List.<Map<String, Object>>of(Map.of());
            }
            if (by != null) {
                Db.update(t, "INSERT IGNORE INTO gov_certifications (election_id, checker) VALUES (?, ?)", id, by);
            }
            Db.log(t, n.id, "CERTIFIED", by, null, "#" + id + (by == null ? " by itself, as nobody did it in time" : ""));
            return Db.rows(t, "SELECT player FROM gov_election_results WHERE election_id=? ORDER BY votes DESC", id);
        }), winners -> {
            if (winners == null) {
                if (by == null) {
                    reject(null, n, e, null, null, "The number of ballots does not match the number of voters.");
                } else {
                    Msg.err(sender, "The ballots do not match the voters, so this result cannot be certified. Reject it: /election reject " + id + " <reason>");
                }
                return;
            }
            if (winners.size() == 1 && winners.get(0).isEmpty()) {
                Msg.err(sender, "This result has already been decided.");
                return;
            }
            String how = by == null ? "Nobody decided about it in time, so the result of election #" + id + " <green>stands</green>." : "Election #" + id + " is <green>certified</green> by " + esc(name) + ".";
            if (!Db.s(e, "role").equals("REFERENDUM")) {
                install(n, e, winners, by);
            }
            plugin.announce(n, how);
            plugin.measures().applyPassed(n, id, by);
            if (e.get("runoff_of") != null) {
                plugin.measures().applyPassed(n, Db.i(e, "runoff_of"), by);
            }
            plugin.treasury().applyRaises(n, true);
        });
    }

    private static boolean matches(Connection c, int id) throws SQLException {
        return Db.count(c, "SELECT COUNT(*) FROM gov_voters WHERE election_id=?", id) == Db.count(c, "SELECT COUNT(*) FROM gov_ballots WHERE election_id=?", id);
    }

    /** Turns a result down in public. The same people are voted on again, a limited number of times. */
    private void reject(CommandSender sender, Nation n, Map<String, Object> e, UUID by, String name, String reason) {
        int id = Db.i(e, "id");
        int limit = n.number("election_rejections");
        Timestamp closes = new Timestamp(System.currentTimeMillis() + Db.i(e, "hours") * 3_600_000L);
        plugin.db().query(sender, c -> Db.transaction(c, t -> {
            int before = 0;
            Map<String, Object> at = Db.row(t, "SELECT rerun_of, runoff_of FROM gov_elections WHERE id=?", id);
            for (int i = 0; at != null && i < 50; i++) {
                Object earlier = at.get("rerun_of") != null ? at.get("rerun_of") : at.get("runoff_of");
                before += at.get("rerun_of") != null ? 1 : 0;
                at = earlier == null ? null : Db.row(t, "SELECT rerun_of, runoff_of FROM gov_elections WHERE id=?", earlier);
            }
            // Ballots that do not add up are never let through, whatever the limit.
            if (before >= limit && matches(t, id)) {
                return -1;
            }
            if (Db.update(t, "UPDATE gov_elections SET status='rejected', reject_reason=?, rejected_by=? WHERE id=? AND status='counted'", reason, by, id) != 1) {
                return -2;
            }
            int next = Db.insert(t, "INSERT INTO gov_elections (nation_id, role, electorate, method, seats, status, supervisor, hours, closes, district, runoff_of, rerun_of, auto)"
                + " SELECT nation_id, role, electorate, method, seats, 'voting', supervisor, hours, ?, district, runoff_of, id, auto FROM gov_elections WHERE id=?", closes, id);
            Db.update(t, "INSERT INTO gov_candidates (election_id, player, party, statement, filed) SELECT ?, player, party, statement, filed FROM gov_candidates WHERE election_id=?", next, id);
            Db.update(t, "INSERT INTO gov_measures (election_id, nation_id, type, arg1, arg2, question, origin, status) SELECT ?, nation_id, type, arg1, arg2, question, origin, 'ballot'"
                + " FROM gov_measures WHERE election_id=? AND status='ballot'", next, id);
            Db.update(t, "UPDATE gov_measures SET status='void' WHERE election_id=? AND status='ballot'", id);
            follow(t, id, next);
            Db.log(t, n.id, "REJECTED", by, null, "Election #" + id + ": " + reason);
            return next;
        }), next -> {
            if (next == -1) {
                Msg.err(sender, limit == 0 ? "The constitution does not let a result be rejected. Take your objection to court." : "This was already voted on again, so the result stands. Take your objection to court.");
            } else if (next == -2) {
                Msg.err(sender, "This result has already been decided.");
            } else {
                boxes.replaceAll((at, box) -> box == id ? next : box);
                plugin.announce(n, "<red>The result of election #" + id + " was rejected" + (by == null ? "" : " by " + esc(name)) + ":</red> " + esc(reason) + " <white>Everyone votes again in election #" + next + "</white> until " + Msg.date(closes) + ".");
            }
        });
    }

    /** A second vote keeps the ballot boxes and the people who ran the first. */
    private static void follow(Connection c, int id, int next) throws SQLException {
        Db.update(c, "UPDATE gov_ballot_boxes SET election_id=? WHERE election_id=?", next, id);
        Db.update(c, "INSERT IGNORE INTO gov_election_staff (election_id, player, stood_down) SELECT ?, player, stood_down FROM gov_election_staff WHERE election_id=?", next, id);
    }

    private void install(Nation n, Map<String, Object> e, List<Map<String, Object>> winners, UUID by) {
        Role role = n.role(Db.s(e, "role"));
        if (role == null) {
            plugin.announce(n, "<red>The office of " + esc(Db.s(e, "role")) + " no longer exists.</red>");
            return;
        }
        if (winners.isEmpty()) return;
        Set<UUID> incoming = new LinkedHashSet<>();
        winners.forEach(w -> incoming.add(Db.u(w, "player")));
        for (UUID old : new ArrayList<>(role.holders)) {
            if (!incoming.contains(old) || role.termDays>0) {
                plugin.nations().unassign(n, role.name, old, by, "term ended, election #" + Db.i(e, "id"));
            }
        }
        for (UUID w : incoming) {
            if (!role.holders.contains(w)) {
                String error = plugin.nations().assign(n, role.name, w, by, "won election #" + Db.i(e, "id"));
                if (error != null) {
                    plugin.announce(n, "<red>" + esc(Msg.name(w)) + " won but cannot take office: " + esc(error));
                }
            }
        }
    }

    // ------------------------------------------------------------------ the clock

    private record Race(Map<String, Object> election, Set<UUID> candidates, Set<UUID> staff) {
    }

    /** Every minute: takes the steps that are due and that no official took in time. */
    void tick() {
        plugin.db().query(null, c -> {
            List<Race> out = new ArrayList<>();
            for (Map<String, Object> e : Db.rows(c, "SELECT * FROM gov_elections WHERE status IN ('filing','voting','counted')")) {
                Set<UUID> candidates = new java.util.HashSet<>(), staff = new java.util.HashSet<>();
                for (Map<String, Object> r : Db.rows(c, "SELECT player FROM gov_candidates WHERE election_id=?", Db.i(e, "id"))) {
                    candidates.add(Db.u(r, "player"));
                }
                for (Map<String, Object> r : Db.rows(c, "SELECT player FROM gov_election_staff WHERE election_id=?", Db.i(e, "id"))) {
                    staff.add(Db.u(r, "player"));
                }
                out.add(new Race(e, candidates, staff));
            }
            return out;
        }, races -> races.forEach(this::advance));
    }

    private void advance(Race race) {
        Map<String, Object> e = race.election;
        Nation n = plugin.nations().get(Db.i(e, "nation_id"));
        if (n == null || !n.active() || !n.ratified) {
            return;
        }
        long now = System.currentTimeMillis();
        switch (Db.s(e, "status")) {
            case "filing" -> {
                boolean ready = Db.t(e, "notice_until") == null || Db.t(e, "notice_until").getTime() <= now;
                Set<UUID> able = new java.util.HashSet<>(plugin.nations().holdersOf(n, Perm.SUPERVISE_ELECTION));
                if (!n.flag("supervisor_may_run")) {
                    able.removeAll(race.candidates);
                }
                if ((ready || able.isEmpty()) && overdue(n, e, "open", able, Perm.SUPERVISE_ELECTION) && ready) {
                    open(null, n, e, null);
                }
            }
            case "voting" -> {
                if (Db.t(e, "closes").getTime() > now) {
                    return;
                }
                if (n.flag("election_auto_count") || overdue(n, e, "count", plugin.nations().holdersOf(n, Perm.SUPERVISE_ELECTION), Perm.SUPERVISE_ELECTION)) {
                    close(null, n, e, null);
                }
            }
            default -> {
                boolean required = n.flag("poll_checker_required");
                Set<UUID> checkers = plugin.nations().holdersOf(n, Perm.CHECK_POLLS), supervisors = plugin.nations().holdersOf(n, Perm.SUPERVISE_ELECTION);
                Set<UUID> able = new java.util.HashSet<>(checkers);
                able.addAll(supervisors);
                able.removeIf(u -> !independent(required, checkers.contains(u), supervisors.contains(u), race.candidates.contains(u), race.staff.contains(u)));
                if (overdue(n, e, "certify", able, required ? Perm.CHECK_POLLS : Perm.SUPERVISE_ELECTION)) {
                    certify(null, n, e, null, null);
                }
            }
        }
    }

    /**
     * Tells the officials who can take a step, or those who can appoint one when there is none, and says whether their
     * time is up. The step on record ends in 0 (nobody can do it), 1 (somebody can) or 2 (somebody could, but left). A
     * newly appointed official gets the full time once; leaving and coming back never starts it over.
     */
    private boolean overdue(Nation n, Map<String, Object> e, String step, Set<UUID> able, Perm perm) {
        int id = Db.i(e, "id"), hours = n.number("election_staff_hours");
        long now = System.currentTimeMillis();
        String next = phase(step, Db.s(e, "alert_step"), able.isEmpty());
        boolean restart = restarts(step, Db.s(e, "alert_step"), next);
        Timestamp since = restart || Db.t(e, "alerted") == null ? new Timestamp(now) : Db.t(e, "alerted");
        if (!next.equals(Db.s(e, "alert_step"))) {
            plugin.db().exec(c -> Db.update(c, "UPDATE gov_elections SET alert_step=?, alerted=? WHERE id=?", next, since, id));
            long due = since.getTime() + hours * 3_600_000L;
            if (step.equals("open") && Db.t(e, "notice_until") != null) {
                due = Math.max(due, Db.t(e, "notice_until").getTime());
            }
            String what = (step.equals("open") ? "open voting in" : step.equals("count") ? "count" : "certify") + " election #" + id + " for " + esc(Db.s(e, "role"));
            String by = hours == 0 ? "" : " by " + Msg.date(new Timestamp(due));
            String then = hours == 0 ? "" : " After that it goes on by itself.";
            if (able.isEmpty()) {
                alert(n, perm, "<yellow>There is nobody to " + what + ".</yellow> Appoint someone" + by + ": " + appointing(n, perm) + "." + then);
            } else {
                String how = step.equals("open") ? "/election open " + id : step.equals("count") ? "/election tally " + id : "/election audit " + id + ", then certify or reject it";
                able.forEach(u -> plugin.notices().player(u, n, "Please " + what + by + ": " + how + "." + then, true));
            }
        }
        return hours > 0 && now >= since.getTime() + hours * 3_600_000L;
    }

    static String phase(String step, String before, boolean empty) {
        boolean same = before != null && before.startsWith(step);
        char was = same ? before.charAt(before.length() - 1) : '-';
        return step + (was == '-' ? empty ? '0' : '1' : was == '0' ? empty ? '0' : '1' : was == '1' && empty ? '2' : was);
    }

    static boolean restarts(String step, String before, String next) {
        return before == null || !before.startsWith(step) || (before.endsWith("0") && next.endsWith("1"));
    }

    /** How the job is filled, in the words of the command that does it. */
    private String appointing(Nation n, Perm perm) {
        List<String> ways = new ArrayList<>();
        // Nobody appoints a new head of state to run an election, unless no other office could.
        Role head = n.role(n.setting("sovereign_role"));
        boolean others = n.roles.values().stream().anyMatch(r -> r != head && r.perms.contains(perm) && !r.isCitizen());
        for (Role r : n.roles.values()) {
            if (r.perms.contains(perm) && !r.isCitizen() && !(others && r == head)) {
                ways.add(r.appointedBy.equals("LEGISLATURE") ? "/leg propose " + esc(n.group) + " appoint " + esc(r.name) + " \\<player>"
                    : r.appointedBy.equals("ELECTION") ? esc(r.name) + " is itself elected" : "/role appoint " + esc(n.group) + " " + esc(r.name) + " \\<player>");
            }
        }
        return ways.isEmpty() ? "no office has the power to do it yet" : String.join(" or ", ways);
    }

    /** Reaches the legislature, and whoever else can fill the job. If there is nobody, everyone hears it. */
    private void alert(Nation n, Perm perm, String text) {
        Set<UUID> told = new java.util.HashSet<>(plugin.nations().holdersOf(n, Perm.VOTE));
        told.addAll(plugin.nations().holdersOf(n, Perm.MANAGE_ROLES));
        for (Role r : n.roles.values()) {
            Role by = !r.perms.contains(perm) ? null : r.appointedBy.equals("SOVEREIGN") ? n.role(n.setting("sovereign_role"))
                : r.appointedBy.startsWith("ROLE:") ? n.role(r.appointedBy.substring(5)) : null;
            if (by != null) {
                told.addAll(by.holders);
            }
        }
        if (told.isEmpty()) {
            plugin.announce(n, text);
        }
        told.forEach(u -> plugin.notices().player(u, n, text, true));
    }

    // ------------------------------------------------------------------ counting

    static final class Result {
        final Map<UUID, Integer> winners = new LinkedHashMap<>();
        List<UUID> finalists = List.of();
        final Map<UUID,String> lists = new LinkedHashMap<>();
        final List<String> rounds = new ArrayList<>();
        List<List<UUID>> ballots = new ArrayList<>();
        int voters;
        String summary = "";
    }

    private void count(CommandSender sender, Map<String, Object> e, java.util.function.Consumer<Result> done) {
        int id = Db.i(e, "id");
        plugin.db().query(sender, c -> {
            Result r = new Result();
            r.voters = Db.count(c, "SELECT COUNT(*) FROM gov_voters WHERE election_id=?", id);
            for (Map<String, Object> b : Db.rows(c, "SELECT choices FROM gov_ballots WHERE election_id=?", id)) {
                List<UUID> ranking = new ArrayList<>();
                for (String s : Db.s(b, "choices").split(",")) {
                    if (!s.isBlank()) {
                        ranking.add(UUID.fromString(s));
                    }
                }
                r.ballots.add(ranking);
            }
            List<UUID> candidates = new ArrayList<>();
            for (var candidate : Db.rows(c,"SELECT player,party FROM gov_candidates WHERE election_id=? ORDER BY filed,player",id)) {
                UUID u = Db.u(candidate,"player");
                candidates.add(u);
                r.lists.put(u,candidate.get("party")==null?u.toString():Db.s(candidate,"party"));
            }
            tally(r, Method.valueOf(Db.s(e, "method")), Db.i(e, "seats"), candidates);
            return r;
        }, done);
    }

    static void tally(Result r, Method method, int seats, List<UUID> candidates) {
        if (method == Method.DHONDT) {
            r.winners.putAll(allocate(r.lists,r.ballots,seats));
            r.rounds.add("D’Hondt allocation in filing order: "+r.winners);
        } else if (method == Method.RCV) {
            List<UUID> remaining = new ArrayList<>(candidates);
            for (int seat = 0; seat < seats && !remaining.isEmpty(); seat++) {
                List<UUID> pool = new ArrayList<>(remaining);
                int round = 1;
                while (true) {
                    Map<UUID, Integer> counts = new LinkedHashMap<>();
                    pool.forEach(cand -> counts.put(cand, 0));
                    int active = 0;
                    for (List<UUID> ballot : r.ballots) {
                        for (UUID choice : ballot) {
                            if (counts.containsKey(choice)) {
                                counts.merge(choice, 1, Integer::sum);
                                active++;
                                break;
                            }
                        }
                    }
                    r.rounds.add("Seat " + (seat + 1) + " round " + round + ": " + counts.entrySet().stream()
                        .map(en -> Msg.name(en.getKey()) + " " + en.getValue()).collect(Collectors.joining(", ")));
                    UUID top = counts.entrySet().stream().max(Map.Entry.<UUID, Integer>comparingByValue().thenComparing(en -> en.getKey().toString()))
                        .map(Map.Entry::getKey).orElse(null);
                    if (top == null || active == 0) {
                        break;
                    }
                    if (counts.get(top) * 2 > active || pool.size() == 1) {
                        r.winners.put(top, counts.get(top));
                        remaining.remove(top);
                        break;
                    }
                    UUID lowest = counts.entrySet().stream().min(Map.Entry.<UUID, Integer>comparingByValue().thenComparing(en -> en.getKey().toString()))
                        .map(Map.Entry::getKey).orElseThrow();
                    pool.remove(lowest);
                    round++;
                }
            }
        } else {
            Map<UUID, Integer> counts = new LinkedHashMap<>();
            candidates.forEach(cand -> counts.put(cand, 0));
            int limit = method == Method.APPROVAL ? Integer.MAX_VALUE : method == Method.WINNER_TAKES_ALL ? 1 : seats;
            for (List<UUID> ballot : r.ballots) {
                ballot.stream().distinct().limit(limit).filter(counts::containsKey).forEach(cand -> counts.merge(cand, 1, Integer::sum));
            }
            int total = counts.values().stream().mapToInt(Integer::intValue).sum();
            if (total>0 && candidates.size()>2 && counts.values().stream().noneMatch(x -> x*2>total))
                r.finalists = counts.entrySet().stream().sorted(Map.Entry.<UUID,Integer>comparingByValue().reversed().thenComparing(Map.Entry::getKey))
                    .limit(2).map(Map.Entry::getKey).toList();
            r.rounds.add("Totals: " + counts.entrySet().stream().map(en -> Msg.name(en.getKey()) + " " + en.getValue()).collect(Collectors.joining(", ")));
            counts.entrySet().stream().sorted(Map.Entry.<UUID, Integer>comparingByValue().reversed().thenComparing(en -> en.getKey().toString()))
                .limit(method == Method.WINNER_TAKES_ALL ? 1 : seats).filter(en -> en.getValue() > 0).forEach(en -> r.winners.put(en.getKey(), en.getValue()));
        }
        r.summary = r.winners.isEmpty() ? "no winner" : r.winners.entrySet().stream().map(en -> Msg.name(en.getKey()) + " (" + en.getValue() + ")")
            .collect(Collectors.joining(", ")) + " elected";
    }

    /** One vote per list. The map's insertion order is the published list order. */
    static Map<UUID,Integer> allocate(Map<UUID,String> lists,List<List<UUID>> ballots,int seats) {
        Map<String,List<UUID>> candidates = new LinkedHashMap<>();
        lists.forEach((u,k) -> candidates.computeIfAbsent(k,x -> new ArrayList<>()).add(u));
        Map<String,Integer> votes = new LinkedHashMap<>(), won = new LinkedHashMap<>();
        for (var ballot : ballots) if (ballot.size()==1 && lists.containsKey(ballot.get(0)))
            votes.merge(lists.get(ballot.get(0)),1,Integer::sum);
        Map<UUID,Integer> winners = new LinkedHashMap<>();
        while (winners.size()<seats) {
            String best = null;
            for (String party : candidates.keySet()) {
                int count = won.getOrDefault(party,0);
                if (!votes.containsKey(party) || count==candidates.get(party).size()) continue;
                if (best==null || (long)votes.get(party)*(won.getOrDefault(best,0)+1)>(long)votes.get(best)*(count+1)) best=party;
            }
            if (best==null) break;
            int index = won.merge(best,1,Integer::sum)-1;
            winners.put(candidates.get(best).get(index),votes.get(best));
        }
        return winners;
    }

    private void runoff(Nation n,Map<String,Object> e,List<UUID> finalists) {
        int id = Db.i(e,"id");
        Timestamp closes = new Timestamp(System.currentTimeMillis()+Db.i(e,"hours")*Civic.HOUR);
        plugin.db().query(null,db -> {
            if (Db.update(db,"UPDATE gov_elections SET status='runoff' WHERE id=? AND status='voting'",id)!=1) return -1;
            int next = Db.insert(db,"INSERT INTO gov_elections(nation_id,role,electorate,method,seats,status,supervisor,hours,closes,district,runoff_of,auto) SELECT nation_id,role,electorate,method,seats,'voting',supervisor,hours,?,district,id,auto FROM gov_elections WHERE id=?",closes,id);
            for (UUID u : finalists) Db.update(db,"INSERT INTO gov_candidates(election_id,player,party,statement) SELECT ?,player,party,statement FROM gov_candidates WHERE election_id=? AND player=?",next,id,u);
            plugin.measures().tally(db,id);
            follow(db,id,next);
            return next;
        },next -> {
            if (next<=0) return;
            boxes.replaceAll((at,box) -> box==id ? next : box);
            plugin.announce(n,"No majority. Runoff #"+next+" now open, at the same ballot boxes.");
        });
    }

    // ------------------------------------------------------------------ ballot boxes and the ballot screen

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlaceBox(BlockPlaceEvent event) {
        ItemStack item = event.getItemInHand();
        Integer id = item.hasItemMeta() ? item.getItemMeta().getPersistentDataContainer().get(boxKey, PersistentDataType.INTEGER) : null;
        if (id == null) {
            return;
        }
        Block b = event.getBlockPlaced();
        boxes.put(key(b), id);
        plugin.db().exec(c -> Db.update(c, "REPLACE INTO gov_ballot_boxes (election_id, world, x, y, z) VALUES (?, ?, ?, ?, ?)",
            id, b.getWorld().getName(), b.getX(), b.getY(), b.getZ()));
        Msg.ok(event.getPlayer(), "Ballot box for election #" + id + " placed.");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreakBox(BlockBreakEvent event) {
        Block b = event.getBlock();
        Integer id = boxes.remove(key(b));
        if (id != null) {
            event.setDropItems(false);
            String who = event.getPlayer().getName();
            UUID player = event.getPlayer().getUniqueId();
            plugin.db().exec(c -> {
                Db.update(c, "DELETE FROM gov_ballot_boxes WHERE world=? AND x=? AND y=? AND z=?", b.getWorld().getName(), b.getX(), b.getY(), b.getZ());
                Map<String, Object> e = Db.row(c, "SELECT nation_id FROM gov_elections WHERE id=? AND status='voting'", id);
                if (e != null) {
                    // On the record for the audit: taking a box away is the one way to keep people from voting.
                    Db.log(c, Db.i(e, "nation_id"), "BALLOT_BOX", player, null, "Election #" + id + ": " + who + " broke the ballot box at " + b.getX() + " " + b.getY() + " " + b.getZ());
                }
            });
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUseBox(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND || event.getClickedBlock() == null) {
            return;
        }
        Integer id = boxes.get(key(event.getClickedBlock()));
        if (id == null) {
            return;
        }
        event.setCancelled(true);
        Player p = event.getPlayer();
        plugin.db().query(p, c -> {
            Map<String, Object> e = Db.row(c, "SELECT * FROM gov_elections WHERE id=?", id);
            if (e == null) {
                return null;
            }
            e.put("_voted", Db.count(c, "SELECT COUNT(*) FROM gov_voters WHERE election_id=? AND voter=?", id, p.getUniqueId()));
            List<UUID> cands = new ArrayList<>();
            Db.rows(c, "SELECT player FROM gov_candidates WHERE election_id=?", id).forEach(r -> cands.add(Db.u(r, "player")));
            e.put("_candidates", cands);
            e.put("_manifest",Db.rows(c,"SELECT player,party,statement FROM gov_candidates WHERE election_id=? ORDER BY filed,player",id));
            e.put("_measures", Db.rows(c, "SELECT id, question FROM gov_measures WHERE election_id=? AND status='ballot' ORDER BY id", id));
            return e;
        }, e -> openBallot(p, e));
    }

    private void openBallot(Player p, Map<String, Object> e) {
        Nation n = e == null ? null : plugin.nations().get(Db.i(e, "nation_id"));
        if (n == null || !Db.s(e, "status").equals("voting") || Db.t(e, "closes").getTime() < System.currentTimeMillis()) {
            Msg.err(p, "This ballot box is not accepting votes right now.");
            return;
        }
        Role electorate = n.role(Db.s(e, "electorate"));
        if (electorate == null || !plugin.nations().holds(n, electorate, p.getUniqueId()) || !plugin.civic().politics.eligible(n,p.getUniqueId(),e)) {
            Msg.err(p, "Only " + Db.s(e, "electorate") + " of " + n.group + " can vote in this election.");
            return;
        }
        if (Db.i(e, "_voted") > 0) {
            Msg.err(p, "You have already voted.");
            return;
        }
        @SuppressWarnings("unchecked") List<UUID> candidates = (List<UUID>) e.get("_candidates");
        @SuppressWarnings("unchecked") List<Map<String, Object>> measures = (List<Map<String, Object>>) e.get("_measures");
        @SuppressWarnings("unchecked") List<Map<String,Object>> manifest = (List<Map<String,Object>>) e.get("_manifest");
        for (var m : manifest) Msg.ok(p,Msg.name(Db.u(m,"player"))+" · "+m.getOrDefault("party","")+" "+(m.get("statement")==null?"":m.get("statement")));
        new Ballot(Db.i(e, "id"), Method.valueOf(Db.s(e, "method")), Db.i(e, "seats"), candidates, measures, Db.s(e, "role")).open(p);
    }

    final class Ballot implements InventoryHolder {
        final int electionId;
        final Method method;
        final int seats;
        final List<UUID> candidates;
        final List<UUID> picks = new ArrayList<>();
        final List<Map<String, Object>> measures;
        /** measure id -> "yes" / "no" (absent = abstain). */
        final Map<Integer, String> answers = new LinkedHashMap<>();
        final Inventory inventory;

        Ballot(int electionId, Method method, int seats, List<UUID> candidates, List<Map<String, Object>> measures, String office) {
            this.electionId = electionId;
            this.method = method;
            this.seats = seats;
            this.candidates = candidates;
            this.measures = measures == null ? List.of() : measures;
            int rows = Math.min(6, (candidates.size() + this.measures.size() + 8) / 9 + 1);
            this.inventory = Bukkit.createInventory(this, rows * 9, Msg.mm("<dark_blue>Ballot: " + esc(office) + " #" + electionId));
            render();
        }

        int maxPicks() {
            return switch (method) {
                case DHONDT, WINNER_TAKES_ALL -> 1;
                case PLURALITY -> seats;
                default -> candidates.size();
            };
        }

        void open(Player p) {
            p.openInventory(inventory);
            Msg.send(p, "<gray>" + esc(method.description.replace("<seats>", String.valueOf(seats))) + (method == Method.RCV ? ". Click candidates in order of preference." : "."));
        }

        void render() {
            inventory.clear();
            for (int i = 0; i < candidates.size() && i < inventory.getSize() - 9; i++) {
                UUID cand = candidates.get(i);
                int rank = picks.indexOf(cand);
                ItemStack head = new ItemStack(Material.PLAYER_HEAD);
                head.editMeta(SkullMeta.class, meta -> {
                    meta.setOwningPlayer(Bukkit.getOfflinePlayer(cand));
                    meta.displayName(Msg.mm((rank >= 0 ? "<green>" : "<white>") + esc(Msg.name(cand))));
                    meta.lore(List.of(Msg.mm(rank < 0 ? "<gray>Click to select" : method == Method.RCV ? "<green>Your choice #" + (rank + 1) : "<green>Selected")));
                });
                inventory.setItem(i, head);
            }
            for (int j = 0; j < measures.size() && candidates.size() + j < inventory.getSize() - 9; j++) {
                Map<String, Object> m = measures.get(j);
                String answer = answers.get(Db.i(m, "id"));
                ItemStack paper = new ItemStack(answer == null ? Material.PAPER : answer.equals("yes") ? Material.LIME_DYE : Material.RED_DYE);
                paper.editMeta(meta -> {
                    meta.displayName(Msg.mm("<light_purple>Measure #" + Db.i(m, "id")));
                    meta.lore(List.of(Msg.mm("<white>" + esc(Db.s(m, "question"))),
                        Msg.mm(answer == null ? "<gray>Click: YES, again: NO, again: abstain" : answer.equals("yes") ? "<green>You vote YES" : "<red>You vote NO")));
                });
                inventory.setItem(candidates.size() + j, paper);
            }
            int last = inventory.getSize() - 1;
            inventory.setItem(last - 8, named(Material.BARRIER, "<red>Clear selections"));
            inventory.setItem(last, named(Material.WRITABLE_BOOK, picks.isEmpty() && answers.isEmpty() ? "<gray>Make a choice first" : "<green>Cast ballot"));
        }

        private ItemStack named(Material m, String name) {
            ItemStack item = new ItemStack(m);
            item.editMeta(meta -> meta.displayName(Msg.mm(name)));
            return item;
        }

        void click(Player p, int slot) {
            int last = inventory.getSize() - 1;
            if (slot == last - 8) {
                picks.clear();
                answers.clear();
            } else if (slot == last) {
                if (!picks.isEmpty() || !answers.isEmpty()) {
                    cast(p);
                    return;
                }
            } else if (slot >= candidates.size() && slot < candidates.size() + measures.size()) {
                int mid = Db.i(measures.get(slot - candidates.size()), "id");
                String now = answers.get(mid);
                if (now == null) {
                    answers.put(mid, "yes");
                } else if (now.equals("yes")) {
                    answers.put(mid, "no");
                } else {
                    answers.remove(mid);
                }
            } else if (slot >= 0 && slot < candidates.size()) {
                UUID cand = candidates.get(slot);
                if (!picks.remove(cand)) {
                    if (picks.size() >= maxPicks()) {
                        if (maxPicks() == 1) {
                            picks.clear();
                        } else {
                            Msg.err(p, "You can pick at most " + maxPicks() + ".");
                            return;
                        }
                    }
                    picks.add(cand);
                }
            }
            render();
        }

        private void cast(Player p) {
            p.closeInventory();
            String choices = picks.stream().map(UUID::toString).collect(Collectors.joining(","));
            plugin.db().query(p, c -> {
                Map<String, Object> e = Db.row(c, "SELECT status, closes FROM gov_elections WHERE id=?", electionId);
                if (e == null || !Db.s(e, "status").equals("voting") || Db.t(e, "closes").getTime() < System.currentTimeMillis()) {
                    return "Voting has closed.";
                }
                return Elections.cast(c, electionId, p.getUniqueId(), choices, answers);
            }, error -> {
                if (error != null) {
                    Msg.err(p, error);
                } else {
                    Msg.send(p, "<green>Your ballot has been cast.</green> <gray>It is stored without your name.");
                }
            });
        }

        @Override
        public @NotNull Inventory getInventory() {
            return inventory;
        }
    }

    @EventHandler
    public void onBallotClick(InventoryClickEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Ballot ballot) {
            event.setCancelled(true);
            if (event.getClickedInventory() == event.getView().getTopInventory() && event.getWhoClicked() instanceof Player p) {
                ballot.click(p, event.getSlot());
            }
        }
    }

    @EventHandler
    public void onBallotDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Ballot) {
            event.setCancelled(true);
        }
    }
}
