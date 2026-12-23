package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.command.CommandSender;
import vg.civcraft.mc.namelayer.GroupManager;
import vg.civcraft.mc.namelayer.GroupManager.PlayerType;
import vg.civcraft.mc.namelayer.group.Group;

/**
 * War, peace, annexation and merger.
 *
 * <p>The plugin never decides who wins a fight. It records declarations and their consequences: while two nations
 * are at war, extradition between them stops, their treaties are suspended, MILITARY and police may cuff enemy
 * citizens without a warrant (if the constitution allows), and enemies taken into custody are held as prisoners of
 * war. A war ends by surrender (optionally into annexation) or by a peace treaty whose clauses can end the war,
 * impose reparations, cede plots, annex one party or merge two nations. Annexation dissolves the loser's government
 * and passes its land, treasury, prisons and records to the winner; a merger also keeps its non-conflicting laws.
 */
final class War {

    static final class Conflict {
        int id;
        int attacker;
        int defender;
        String reason;
    }

    private final GovernmentPlugin plugin;
    private final Map<Integer, Conflict> active = new LinkedHashMap<>();

    War(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void load(Connection c) throws SQLException {
        active.clear();
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_wars WHERE status='active'")) {
            Conflict w = new Conflict();
            w.id = Db.i(r, "id");
            w.attacker = Db.i(r, "attacker");
            w.defender = Db.i(r, "defender");
            w.reason = Db.s(r, "reason");
            active.put(w.id, w);
        }
    }

    int count(Nation n) {
        return (int) active.values().stream().filter(w -> w.attacker == n.id || w.defender == n.id).count();
    }

    Conflict between(int a, int b) {
        for (Conflict w : active.values()) {
            if ((w.attacker == a && w.defender == b) || (w.attacker == b && w.defender == a)) {
                return w;
            }
        }
        return null;
    }

    /** The war in which this player is an enemy citizen of n, if any. */
    Conflict enemyOf(Nation n, UUID player) {
        for (Conflict w : active.values()) {
            int other = w.attacker == n.id ? w.defender : w.defender == n.id ? w.attacker : -1;
            Nation enemy = other < 0 ? null : plugin.nations().get(other);
            if (enemy != null && !plugin.civic().foreign.paused(w.id) && plugin.nations().isCitizen(enemy, player) && !plugin.nations().isCitizen(n, player)) {
                return w;
            }
        }
        return null;
    }

    Conflict conflict(int id) { return active.get(id); }

    void start(Nation attacker, Nation defender, String reason, UUID actor) {
        start(attacker,defender,reason,actor,true);
    }

    void start(Nation attacker, Nation defender, String reason, UUID actor, boolean original) {
        if (between(attacker.id, defender.id) != null) {
            return;
        }
        plugin.db().query(null, c -> {
            int id = Db.insert(c, "INSERT INTO gov_wars (attacker, defender, reason, status, declared_by) VALUES (?, ?, ?, 'active', ?)", attacker.id, defender.id, reason,
                actor == null ? new UUID(0, 0) : actor);
            int suspended = Db.update(c, """
                UPDATE gov_treaties t SET t.status='suspended' WHERE t.status='active'
                AND EXISTS (SELECT 1 FROM gov_treaty_parties a WHERE a.treaty_id=t.id AND a.nation_id=?)
                AND EXISTS (SELECT 1 FROM gov_treaty_parties b WHERE b.treaty_id=t.id AND b.nation_id=?)""", attacker.id, defender.id);
            Db.log(c, attacker.id, "WAR_DECLARED", actor, null, "War #" + id + " on " + defender.group + ": " + reason);
            Db.log(c, defender.id, "WAR_DECLARED", actor, null, "War #" + id + " declared by " + attacker.group + ": " + reason);
            return new int[] {id, suspended};
        }, r -> {
            Conflict w = new Conflict();
            w.id = r[0];
            w.attacker = attacker.id;
            w.defender = defender.id;
            w.reason = reason;
            active.put(w.id, w);
            if (original) plugin.civic().foreign.allies(attacker,defender);
            String msg = "<dark_red><bold>WAR:</bold></dark_red> " + esc(attacker.group) + " has declared war on " + esc(defender.group) + " (war #" + w.id + "): " + esc(reason)
                + (r[1] > 0 ? ". " + r[1] + " treaties between them are suspended." : ".");
            plugin.announce(attacker, msg);
            plugin.announce(defender, msg);
        });
    }

    void end(Conflict w, String outcome, UUID actor) {
        active.remove(w.id);
        Nation a = plugin.nations().get(w.attacker);
        Nation d = plugin.nations().get(w.defender);
        plugin.db().exec(c -> {
            Db.update(c, "UPDATE gov_wars SET status='ended', outcome=?, ended=CURRENT_TIMESTAMP WHERE id=?", outcome, w.id);
            Db.log(c, w.attacker, "WAR_ENDED", actor, null, "War #" + w.id + ": " + outcome);
            Db.log(c, w.defender, "WAR_ENDED", actor, null, "War #" + w.id + ": " + outcome);
        });
        if (a != null && d != null) {
            plugin.prisons().releasePows(a, d);
            plugin.announce(a, "<green>War #" + w.id + " with " + esc(d.group) + " is over:</green> " + esc(outcome));
            plugin.announce(d, "<green>War #" + w.id + " with " + esc(a.group) + " is over:</green> " + esc(outcome));
        }
    }

    // ------------------------------------------------------------------ /war

    void command(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor a = Actor.of(sender);
        switch (sub) {
            case "declare" -> {
                Nation us = plugin.nations().require(sender, Msg.arg(args, 1));
                Nation them = us == null ? null : plugin.nations().require(sender, Msg.arg(args, 2));
                String reason = Msg.rest(args, 3);
                if (us == null || them == null || !plugin.nations().check(a, us, Perm.DECLARE_WAR)) {
                    return;
                }
                if (us.id == them.id || reason.isEmpty()) {
                    Msg.usage(sender, "/war declare <your nation> <enemy nation> <casus belli>");
                    return;
                }
                if (between(us.id, them.id) != null) {
                    Msg.err(sender, "You are already at war with " + them.group + ".");
                    return;
                }
                if (us.setting("war_declaration").equals("legislature")) {
                    plugin.legislature().tableSpecial(sender, us, a, "war", them.group, reason);
                    return;
                }
                start(us, them, reason, a.getUniqueId());
            }
            case "surrender" -> {
                Integer id = Msg.num(args, 1);
                Nation us = plugin.nations().require(sender, Msg.arg(args, 2));
                boolean annex = "annex".equalsIgnoreCase(Msg.arg(args, 3));
                Conflict w = id == null ? null : active.get(id);
                if (us == null || w == null || (w.attacker != us.id && w.defender != us.id)) {
                    Msg.usage(sender, "/war surrender <war> <your nation> [annex]");
                    return;
                }
                if (!plugin.nations().has(us, a.getUniqueId(), Perm.SIGN_TREATY) && !plugin.nations().check(a, us, Perm.DECLARE_WAR)) {
                    return;
                }
                Nation winner = plugin.nations().get(w.attacker == us.id ? w.defender : w.attacker);
                if (annex && !us.flag("surrender_allows_annexation")) {
                    Msg.err(sender, us.group + "'s constitution does not allow surrendering into annexation.");
                    return;
                }
                end(w, us.group + " surrendered" + (annex ? " and was annexed by " + winner.group : ""), a.getUniqueId());
                if (annex) {
                    absorb(us, winner, false, a.getUniqueId());
                }
            }
            case "list" -> plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_wars ORDER BY id DESC LIMIT 15"), rows -> {
                StringBuilder out = new StringBuilder("<gold>Wars</gold>");
                for (Map<String, Object> r : rows) {
                    Nation at = plugin.nations().get(Db.i(r, "attacker"));
                    Nation df = plugin.nations().get(Db.i(r, "defender"));
                    out.append("\n<white>#").append(Db.i(r, "id")).append(" ").append(esc(at == null ? "?" : at.group)).append(" vs ").append(esc(df == null ? "?" : df.group))
                        .append("</white> <gray>").append(Db.s(r, "status")).append(Db.s(r, "outcome") == null ? "" : ": " + esc(Db.s(r, "outcome")));
                }
                Msg.send(sender, out.toString());
            });
            default -> Msg.usage(sender, "/war declare <your nation> <enemy> <casus belli>  (DECLARE_WAR; may go to a vote)", "/war surrender <war> <your nation> [annex]",
                "/war list", "Peace: a treaty with an END_WAR <war id> clause; also REPARATIONS, CESSION, ANNEXATION, MERGER clauses");
        }
    }

    // ------------------------------------------------------------------ treaty clauses with effects

    /** Called when a treaty comes into force: carry out its clauses. */
    void applyTreaty(int treatyId) {
        plugin.db().query(null, c -> List.of(
            Db.rows(c, "SELECT * FROM gov_treaty_clauses WHERE treaty_id=? AND args IS NOT NULL ORDER BY id", treatyId),
            Db.rows(c, "SELECT nation_id FROM gov_treaty_parties WHERE treaty_id=? AND status='ratified'", treatyId)), data -> {
            var clauses = data.get(0);
            var parties = data.get(1).stream().map(r -> Db.i(r,"nation_id")).toList();
            for (Map<String, Object> cl : clauses) {
                String[] a = Db.s(cl, "args").trim().split("\\s+");
                try {
                    String problem = validateClause(Db.s(cl,"type"),Db.s(cl,"args"),parties);
                    if (problem != null) {
                        plugin.getLogger().warning("Skipping invalid treaty clause: " + problem);
                        continue;
                    }
                    switch (Db.s(cl, "type")) {
                        case "END_WAR" -> {
                            Conflict w = active.get(Integer.parseInt(a[0]));
                            if (w != null) {
                                end(w, "peace treaty #" + treatyId, null);
                            }
                        }
                        case "REPARATIONS" -> {
                            Nation payer = plugin.nations().get(a[0]);
                            Nation payee = plugin.nations().get(a[1]);
                            if (payer != null && payee != null) {
                                plugin.treasury().oweNation(payer, payee, Integer.parseInt(a[2]), "Reparations under treaty #" + treatyId);
                                plugin.announce(payer, "Under treaty #" + treatyId + ", " + esc(payer.group) + " owes " + esc(payee.group) + " " + Treasury.money(payer, Integer.parseInt(a[2]))
                                    + ". Pay with /treasury settle " + esc(payer.group) + " " + esc(payee.group) + " <amount>");
                            }
                        }
                        case "CESSION" -> {
                            Nation to = plugin.nations().get(a[1]);
                            List<Integer> ids = new ArrayList<>();
                            for (String s : a[0].split(",")) {
                                ids.add(Integer.parseInt(s));
                            }
                            if (to != null) {
                                plugin.land().cede(ids, to);
                                plugin.announce(to, "Plots " + esc(a[0]) + " are ceded to " + esc(to.group) + " under treaty #" + treatyId + ".");
                            }
                        }
                        case "ANNEXATION", "MERGER" -> {
                            Nation absorbed = plugin.nations().get(a[0]);
                            Nation into = plugin.nations().get(a[1]);
                            if (absorbed != null && into != null && absorbed.active()) {
                                absorb(absorbed, into, Db.s(cl, "type").equals("MERGER"), null);
                            }
                        }
                        default -> {
                        }
                    }
                } catch (RuntimeException e) {
                    plugin.getLogger().log(Level.WARNING, "Treaty #" + treatyId + " clause failed", e);
                }
            }
        });
    }

    /** Validates the arguments of an effect clause. Returns an error or null. */
    String validateClause(String type, String args, List<Integer> parties) {
        String[] a = args == null ? new String[0] : args.trim().split("\\s+");
        Nations nations = plugin.nations();
        if (parties!=null) {
            String invalid = "Every affected nation must ratify";
            if (type.equals("END_WAR")) {
                Conflict conflict = active.get(Integer.parseInt(a[0]));
                if (conflict==null || !parties.contains(conflict.attacker) || !parties.contains(conflict.defender)) return invalid;
            } else if (type.equals("CESSION")) {
                Nation into = nations.get(a[1]);
                if (into==null || !parties.contains(into.id)) return invalid;
                for (String raw : a[0].split(",")) {
                    int id = Integer.parseInt(raw);
                    if (parties.stream().map(nations::get).filter(java.util.Objects::nonNull)
                        .flatMap(n -> plugin.land().plots(n).stream()).noneMatch(plot -> plot.id==id)) return invalid;
                }
            } else {
                Nation x = nations.get(a[0]), y = nations.get(a[1]);
                if (x==null || y==null || !parties.contains(x.id) || !parties.contains(y.id)) return invalid;
            }
        }
        return switch (type) {
            case "END_WAR" -> a.length == 1 && a[0].matches("\\d+") && active.containsKey(Integer.parseInt(a[0])) ? null : "END_WAR <active war id>";
            case "REPARATIONS" -> a.length == 3 && nations.get(a[0]) != null && nations.get(a[1]) != null && a[2].matches("\\d+") ? null : "REPARATIONS <payer> <payee> <amount>";
            case "CESSION" -> a.length == 2 && a[0].matches("\\d+(,\\d+)*") && nations.get(a[1]) != null ? null : "CESSION <plot,ids> <receiving nation>";
            case "ANNEXATION", "MERGER" -> a.length == 2 && nations.get(a[0]) != null && nations.get(a[1]) != null && !a[0].equalsIgnoreCase(a[1]) ? null
                : type + " <absorbed nation> <surviving nation>";
            default -> null;
        };
    }

    // ------------------------------------------------------------------ annexation and merger

    void absorb(Nation from, Nation into, boolean merger, UUID actor) {
        String status = merger ? "merged" : "annexed";
        for (Conflict w : new ArrayList<>(active.values())) {
            if (w.attacker == from.id || w.defender == from.id) {
                end(w, from.group + " " + status + " into " + into.group, actor);
            }
        }
        plugin.nations().dissolve(from, into, status);
        plugin.treasury().absorb(from, into);
        plugin.land().absorb(from, into);
        List<UUID> members = new ArrayList<>();
        Group fromGroup = GroupManager.getGroup(from.group);
        if (fromGroup != null) {
            members.addAll(plugin.nations().citizens(from));
        }
        plugin.db().query(null, c -> {
            Db.update(c, "UPDATE gov_nations SET status=?, absorbed_into=? WHERE id=?", status, into.id, from.id);
            Db.update(c, "DELETE FROM gov_role_holders WHERE nation_id=?", from.id);
            if (merger) {
                for (Map<String, Object> s : Db.rows(c, "SELECT * FROM gov_sections WHERE nation_id=? AND status='active'", from.id)) {
                    boolean clash = Db.count(c, "SELECT COUNT(*) FROM gov_sections WHERE nation_id=? AND code=? AND status='active'", into.id, Db.s(s, "code")) > 0;
                    Db.update(c, "UPDATE gov_sections SET nation_id=?, status=? WHERE id=?", clash ? from.id : into.id, clash ? "archived" : "active", Db.i(s, "id"));
                }
            } else {
                Db.update(c, "UPDATE gov_sections SET status='archived' WHERE nation_id=? AND status='active'", from.id);
            }
            for (Map<String, Object> cell : Db.rows(c, "SELECT * FROM gov_cells WHERE nation_id=?", from.id)) {
                boolean clash = Db.count(c, "SELECT COUNT(*) FROM gov_cells WHERE nation_id=? AND name=?", into.id, Db.s(cell, "name")) > 0;
                Db.update(c, "UPDATE gov_cells SET nation_id=?, name=? WHERE id=?", into.id, clash ? (from.group + "_" + Db.s(cell, "name")) : Db.s(cell, "name"), Db.i(cell, "id"));
            }
            for (Map<String, Object> pr : Db.rows(c, "SELECT * FROM gov_prisons WHERE nation_id=?", from.id)) {
                boolean clash = Db.count(c, "SELECT COUNT(*) FROM gov_prisons WHERE nation_id=? AND name=?", into.id, Db.s(pr, "name")) > 0;
                Db.update(c, "UPDATE gov_prisons SET nation_id=?, name=? WHERE id=?", into.id, clash ? (from.group + "_" + Db.s(pr, "name")) : Db.s(pr, "name"), Db.i(pr, "id"));
            }
            Db.update(c, "UPDATE gov_confinements SET nation_id=? WHERE nation_id=? AND status='active'", into.id, from.id);
            Db.update(c, "UPDATE gov_cases SET nation_id=? WHERE nation_id=? AND status NOT IN ('closed','dismissed')", into.id, from.id);
            Db.update(c, merger ? "UPDATE gov_warrants SET nation_id=? WHERE nation_id=? AND status='active'"
                : "UPDATE gov_warrants SET status='revoked', closed=CURRENT_TIMESTAMP WHERE ? IS NOT NULL AND nation_id=? AND status='active'", into.id, from.id);
            Db.update(c, "UPDATE gov_proposals SET status='failed' WHERE nation_id=? AND status='open'", from.id);
            Db.update(c, "UPDATE gov_elections SET status='cancelled' WHERE nation_id=? AND status IN ('filing','voting','counted')", from.id);
            Db.update(c, "UPDATE gov_treaties t SET status='terminated' WHERE status IN ('active','sent','suspended','draft') AND EXISTS (SELECT 1 FROM gov_treaty_parties p WHERE p.treaty_id=t.id AND p.nation_id=?)", from.id);
            Db.log(c, into.id, merger ? "MERGER" : "ANNEXATION", actor, null, from.group + " " + status + " into " + into.group);
            Db.log(c, from.id, merger ? "MERGER" : "ANNEXATION", actor, null, from.group + " " + status + " into " + into.group);
            return null;
        }, x -> {
            plugin.reloadCaches();
            if (into.flag("absorb_members")) {
                Group intoGroup = GroupManager.getGroup(into.group);
                if (intoGroup != null) {
                    for (UUID m : members) {
                        if (intoGroup.isMember(m)) {
                            plugin.civic().accept(into, m);
                        } else {
                            intoGroup.addMemberAsync(intoGroup.getOwner(), m, PlayerType.MEMBERS, result -> {
                                if (result.success()) {
                                    plugin.civic().accept(into, m);
                                }
                            });
                        }
                    }
                }
            }
            String msg = "<gold><bold>" + esc(from.group) + " has been " + status + " into " + esc(into.group) + ".</bold></gold> Its land, treasury, prisons and records now belong to "
                + esc(into.group) + (merger ? ", and its laws that do not clash remain in force." : ".");
            plugin.announce(into, msg);
            for (UUID m : members) {
                plugin.notices().player(m, from, msg, true);
            }
        });
    }
}
