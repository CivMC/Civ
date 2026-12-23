package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.command.CommandSender;

/**
 * Bills, the criminal code and the voting engine.
 *
 * <p>A bill has a title, a preamble, code sections ("§41.41.5 THEFT: GRAND THEFT", prison range, optional fine
 * range, text) and attached actions (grant/revoke permissions, create or edit roles, appoint, amend the
 * constitution...). When the bill becomes law, its sections enter into force and its actions are carried out. If the
 * constitution gives someone a veto, a passed bill waits for their assent; they can veto it, and the legislature can
 * override. Every other act is a proposal voted on by the legislature, or by all citizens in a referendum.
 */
final class Legislature {

    /** Action types (usable as proposals and as bill attachments) and whether they need the higher threshold. */
    static final Map<String, Boolean> ACTIONS = Map.ofEntries(
        Map.entry("repeal", false), Map.entry("grant", true), Map.entry("revoke", true), Map.entry("appoint", false),
        Map.entry("remove", false), Map.entry("impeach", true), Map.entry("createrole", true), Map.entry("deleterole", true),
        Map.entry("roleset", true), Map.entry("amend", true), Map.entry("salary", false), Map.entry("taxset", false), Map.entry("rentset", false), Map.entry("licenseset", false), Map.entry("immigrationset", false), Map.entry("ruleset", false),
        Map.entry("deptcreate", true), Map.entry("deptset", true), Map.entry("roledept", false), Map.entry("courtcreate", true), Map.entry("courtset", true), Map.entry("casepay", false));
    /** Proposal-only types. */
    private static final Map<String, Boolean> SPECIAL = Map.of("bill", false, "override", true, "ratify", false, "treaty", false, "war", false, "endemergency", false,
        "amend2", true, "emergency", false, "measure", false);

    private final GovernmentPlugin plugin;

    Legislature(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    static String code(String raw) {
        if (raw == null) {
            return null;
        }
        String c = raw.replace("§", "").trim();
        // Tab completion offers "41.41.5_GRAND_THEFT"; only the number counts.
        if (c.matches("[\\d.]+_.*")) {
            c = c.substring(0, c.indexOf('_'));
        }
        return c.matches("\\d+(\\.\\d+){0,4}") ? c : null;
    }

    static String label(Map<String, Object> section) {
        return "§" + Db.s(section, "code") + " " + Db.s(section, "title") + ": " + Db.s(section, "heading");
    }

    static String penalty(Nation n, Map<String, Object> s) {
        if (s.containsKey("offence") && !Db.b(s, "offence")) {
            return "no penalty";
        }
        String unit = n.setting("penalty_unit").replace("mc_days", "MC days");
        StringBuilder out = new StringBuilder(Db.i(s, "min_days") + "-" + Db.i(s, "max_days") + " " + unit);
        if (Db.i(s, "max_fine") > 0) {
            out.append(", fine ").append(Db.i(s, "min_fine")).append("-").append(Db.i(s, "max_fine"));
        }
        if ("required".equals(Db.s(s, "jury"))) {
            out.append(", jury required");
        } else if ("none".equals(Db.s(s, "jury"))) {
            out.append(", bench only");
        }
        if (s.get("convict_percent") != null) {
            out.append(", convict ").append(Db.i(s, "convict_percent") >= 100 ? "unanimous" : Db.i(s, "convict_percent") + "%");
        }
        if (s.containsKey("bailable") && !Db.b(s, "bailable")) {
            out.append(", no bail");
        }
        if (s.containsKey("suspendable") && !Db.b(s, "suspendable")) {
            out.append(", no suspension");
        }
        if (Db.s(s, "offense_class") != null) {
            out.append(", ").append(Db.s(s, "offense_class"));
        }
        if (s.get("ticket_fine") != null) {
            out.append(", ticketable (").append(Db.i(s, "ticket_fine")).append(")");
        }
        return out.toString();
    }

    /** Numbers a new section: next subsection under its title's existing number, or a new title number. */
    static String nextCode(java.sql.Connection c, int nation, int bill, String title) throws java.sql.SQLException {
        List<Map<String, Object>> same = Db.rows(c, "SELECT code FROM gov_sections WHERE nation_id=? AND title=? AND (status='active' OR bill_id=?)", nation, title, bill);
        if (!same.isEmpty()) {
            String best = null;
            int top = 0;
            for (Map<String, Object> r : same) {
                String code = Db.s(r, "code");
                int last = Integer.parseInt(code.substring(code.lastIndexOf('.') + 1));
                if (best == null || last > top) {
                    best = code;
                    top = last;
                }
            }
            return best.contains(".") ? best.substring(0, best.lastIndexOf('.') + 1) + (top + 1) : best + ".1";
        }
        int maxTitle = 0;
        for (Map<String, Object> r : Db.rows(c, "SELECT code FROM gov_sections WHERE nation_id=? AND (status='active' OR bill_id=?)", nation, bill)) {
            String code = Db.s(r, "code");
            maxTitle = Math.max(maxTitle, Integer.parseInt(code.contains(".") ? code.substring(0, code.indexOf('.')) : code));
        }
        return (maxTitle + 1) + ".1";
    }

    /** Tables a war declaration or other special vote. */
    void tableSpecial(CommandSender sender, Nation n, Actor p, String type, String a1, String a2) {
        table(sender, n, p, type, a1, a2, "legislature", null);
    }

    // ------------------------------------------------------------------ actions shared by bills and proposals

    /** Checks an action's arguments. Returns an error or null. Normalises player names to UUIDs in args[1]. */
    String validate(Nation n, String type, String[] a) {
        return validate(n, type, a, new java.util.HashSet<>());
    }

    /** As above, for one of several changes made in order: `planned` collects the offices and departments the earlier ones create. */
    String validate(Nation n, String type, String[] a, Set<String> planned) {
        Nations nations = plugin.nations();
        String a1 = a[0];
        String a2 = a[1];
        boolean office = n.role(a1) != null || a1 != null && planned.contains("office " + a1.toLowerCase());
        boolean department = a1 != null && (n.department(a1.replace('_', ' ')) != null || planned.contains("department " + a1.toLowerCase()));
        String error = switch (type) {
            case "repeal" -> code(a1) == null ? "Name a <code>." : null;
            case "grant", "revoke" -> !office ? "No role " + a1 + "." : Nations.perm(a2) == null ? "No permission " + a2 + "." : null;
            case "appoint", "remove", "impeach" -> !office ? "No role " + a1 + "." : player(a2) == null ? "Unknown player " + a2 + "." : null;
            case "createrole" -> a2 == null ? "Give an appointer." : office ? "There is already an office called " + a1 + "." : nations.validRoleName(n, a1) != null ? nations.validRoleName(n, a1) : a2.toLowerCase().startsWith("role:") && planned.contains("office " + a2.substring(5).toLowerCase()) ? null : nations.validAppointer(n, a2);
            case "deleterole" -> !office ? "No role " + a1 + "." : null;
            case "roleset" -> !office ? "No role " + a1 + "." : a2 == null || !a2.contains("=") ? "Use field=value." : null;
            case "amend" -> a1 != null && !a1.equalsIgnoreCase("discord_webhook") && Nations.SETTINGS.containsKey(a1.toLowerCase()) && a2 != null && !a2.isEmpty() ? Nations.settingError(a1, a2) : "Unknown setting or missing value.";
            case "salary" -> !office ? "No role " + a1 + "." : a2 == null || !a2.matches("\\d{1,6}") ? "salary <role> <amount per payday>" : null;
            case "taxset" -> a1 == null || a2 == null ? "taxset <rule> <value|none>" : plugin.taxes().error(n, a1, a2);
            case "rentset" -> a1 == null || a2 == null ? "rentset <limit> <value|none>" : Rent.error(n, a1, a2);
            case "licenseset" -> a1 == null || a2 == null ? "licenseset <Name> <fee=20 fine=50 days=30 business=bank approval=true required=false about=Words | none>" : LawRules.error(n, Licenses.key(a1), a2);
            case "immigrationset" -> a1 == null || a2 == null ? "immigrationset <rule> <value|none>" : Immigration.error(LawRules.STATUS + a1.toLowerCase(), a2);
            case "ruleset" -> a1 == null || a2 == null ? "ruleset <area>.<rule> <on|off>" : LawRules.error(n, Rules.KEY + a1.toLowerCase(), a2);
            case "deptcreate" -> a1 == null || a2 == null ? "deptcreate <Name_With_Underscores> <jurisdiction,...>" : department ? "That department exists." : null;
            case "deptset" -> !department ? "No department " + a1 + "." : a2 == null || !a2.contains("=") ? "deptset <dept> <head|jurisdiction|budget|policies|reserve|release|delete>=<value>" : Policies.ruleError(a2.substring(0, a2.indexOf('=')).trim(), a2.substring(a2.indexOf('=') + 1).trim());
            case "roledept" -> !office ? "No role " + a1 + "." : a2 == null ? "roledept <role> <department|none>" : null;
            case "courtcreate" -> a1 == null || a2 == null || a2.split(" ").length != 2 ? "courtcreate <Name> <kind> <judge role>  (kinds: " + String.join(", ", Justice.COURT_KINDS) + ")" : null;
            case "courtset" -> a1 == null || a2 == null || !a2.contains("=") ? "courtset <court> <field>=<value>  fields: kind, judge, jury, max_damages, priority (lower hears first), appeals_to (court or none), subjects ("
                + String.join(",", Justice.SUBJECTS) + " or default), delete"
                : Justice.courtFieldError(a2.substring(0, a2.indexOf('=')).trim(), a2.substring(a2.indexOf('=') + 1).trim());
            case "casepay" -> !office ? "No role " + a1 + "." : a2 == null || (!a2.trim().equalsIgnoreCase("none") && Counsel.Rule.parse(a2, 0) == null)
                ? "casepay <role> " + Counsel.SYNTAX + "  (or none), e.g. casepay Prosecutor 10 within 7 noappeal" : null;
            default -> "Unknown action " + type + ".";
        };
        if (error == null) {
            if (type.equals("createrole") || type.equals("deptcreate")) {
                planned.add((type.equals("createrole") ? "office " : "department ") + a1.toLowerCase());
            }
            if (type.equals("repeal")) {
                a[0] = code(a1);
            }
            if (Set.of("appoint", "remove", "impeach").contains(type)) {
                a[1] = player(a2).toString();
            }
        }
        return error;
    }

    /** A player by name, or by the id a saved bill holds. */
    private static UUID player(String who) {
        return who != null && who.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}") ? UUID.fromString(who) : Msg.uuid(who);
    }

    private static boolean restTypes(String type) {
        return java.util.Set.of("roleset", "amend", "deptset", "courtcreate", "courtset", "casepay", "licenseset", "immigrationset").contains(type);
    }

    /** Carries out an action. Returns an error or null. */
    String apply(Nation n, String type, String a1, String a2, UUID actor, String how) {
        Nations nations = plugin.nations();
        return switch (type) {
            case "repeal" -> {
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_sections SET status='repealed' WHERE nation_id=? AND code=? AND status='active'", n.id, a1));
                yield null;
            }
            case "grant" -> nations.setPerm(n, a1, a2, true);
            case "revoke" -> nations.setPerm(n, a1, a2, false);
            case "appoint" -> nations.assign(n, a1, UUID.fromString(a2), actor, how);
            case "remove" -> n.role(a1)!=null && Nations.judicialTenure(n,n.role(a1)) ? "Tenured judges require impeachment." : nations.unassign(n, a1, UUID.fromString(a2), actor, how);
            case "impeach" -> nations.unassign(n, a1, UUID.fromString(a2), actor, "impeached");
            case "createrole" -> nations.createRole(n, a1, a2);
            case "deleterole" -> nations.deleteRole(n, a1);
            case "roleset" -> nations.setRoleField(n, a1, a2.substring(0, a2.indexOf('=')).trim(), a2.substring(a2.indexOf('=') + 1).trim());
            case "amend" -> amendNow(n, a1, a2, actor);
            case "salary" -> plugin.treasury().setSalary(n, a1, a2);
            case "taxset" -> plugin.taxes().set(n, a1, a2);
            case "rentset" -> plugin.land().setLimit(n, a1, a2);
            case "licenseset" -> LawRules.set(plugin, n, Licenses.key(a1), a2);
            case "immigrationset" -> LawRules.set(plugin, n, LawRules.STATUS + a1, a2);
            case "ruleset" -> LawRules.set(plugin, n, Rules.KEY + a1, a2);
            case "deptcreate" -> plugin.departments().create(n, a1, a2);
            case "deptset" -> plugin.departments().set(n, a1, a2.substring(0, a2.indexOf('=')).trim(), a2.substring(a2.indexOf('=') + 1).trim());
            case "roledept" -> plugin.departments().assign(n, a1, a2);
            case "courtcreate" -> plugin.justice().createCourt(n, a1, a2.split(" ")[0], a2.split(" ")[1]);
            case "courtset" -> plugin.justice().setCourt(n, a1, a2.substring(0, a2.indexOf('=')).trim(), a2.substring(a2.indexOf('=') + 1).trim());
            case "casepay" -> plugin.counsel().set(n, a1, a2);
            default -> "Unknown action.";
        };
    }

    /** Applies an amendment and starts the amendment cooldown. */
    String amendNow(Nation n, String key, String value, UUID actor) {
        String error = plugin.nations().setSetting(n, key, value);
        if (error == null && n.ratified) {
            n.lastAmendment = System.currentTimeMillis();
            plugin.db().exec(c -> Db.update(c, "UPDATE gov_nations SET last_amendment=CURRENT_TIMESTAMP WHERE id=?", n.id));
        }
        return error;
    }

    static String describe(String type, String a1, String a2) {
        String x = esc(a1);
        String y = a2 != null && Set.of("appoint","remove","impeach","confidence").contains(type) && a2.length() == 36 ? esc(Msg.name(a2)) : esc(a2);
        return switch (type) {
            case "bill" -> "pass bill #" + x;
            case "override" -> "override the veto of bill #" + x;
            case "ratify" -> "ratify the constitution";
            case "treaty" -> "ratify treaty #" + x;
            case "confidence" -> "remove by no confidence " + y + " from " + x;
            case "repeal" -> "repeal §" + x;
            case "grant" -> "grant " + y + " to " + x;
            case "revoke" -> "revoke " + y + " from " + x;
            case "appoint" -> "appoint " + y + " as " + x;
            case "remove" -> "remove " + y + " from " + x;
            case "impeach" -> "impeach " + y + " as " + x;
            case "createrole" -> "create role " + x + " (appointed by " + y + ")";
            case "deleterole" -> "delete role " + x;
            case "roleset" -> "set " + x + " " + y;
            case "amend" -> "amend " + x + " to " + y;
            case "salary" -> "pay " + x + " a salary of " + y;
            case "taxset" -> "set tax rule " + x + " to " + y;
            case "rentset" -> "set the rent limit " + x + " to " + y;
            case "licenseset" -> "set the " + x + " licence: " + y;
            case "immigrationset" -> "set the immigration rule " + x + " to " + y;
            case "ruleset" -> (a2.equalsIgnoreCase("on") ? "start " : "end ") + Msg.esc(LawRules.rules.label(a1));
            case "deptcreate" -> "create the department " + x + " (" + y + ")";
            case "deptset" -> "set department " + x + " " + y;
            case "roledept" -> "move " + x + " into " + y;
            case "courtcreate" -> "establish the court " + x + " (" + y + ")";
            case "courtset" -> "set court " + x + " " + y;
            case "casepay" -> y != null && y.trim().equalsIgnoreCase("none") ? "end the case bonus for " + x : "pay " + x + " a case bonus of " + y;
            case "war" -> "declare war on " + x + ": " + y;
            case "endemergency" -> "end the state of emergency";
            case "amend2" -> "confirm the amendment of " + x + " to " + y;
            case "emergency" -> "extend the state of emergency by " + x + "h";
            case "measure" -> "put on the ballot of election #" + x + ": " + y;
            default -> type;
        };
    }

    static String describe(Map<String, Object> row) {
        return describe(Db.s(row, "type"), Db.s(row, "arg1"), Db.s(row, "arg2"));
    }

    // ------------------------------------------------------------------ /bill

    void billCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor p = Actor.of(sender);
        Integer id = Msg.num(args, 1);
        switch (sub) {
            case "create" -> {
                Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
                String title = Msg.rest(args, 2);
                if (n == null || !plugin.nations().check(p, n, Perm.PROPOSE)) {
                    return;
                }
                if (title.isEmpty() || title.length() > 128) {
                    Msg.usage(sender, "/bill create <nation> <title>");
                    return;
                }
                plugin.db().query(sender, c -> Db.insert(c, "INSERT INTO gov_bills (nation_id, title, sponsor, status) VALUES (?, ?, ?, 'draft')",
                    n.id, title, p.getUniqueId()), bid -> Msg.send(sender, "<green>Drafted bill #" + bid + ".</green> <gray>Next:\n"
                    + "/bill preamble " + bid + " <text>\n/bill section " + bid + " auto THEFT: GRAND THEFT | 1-7 | Taking property worth over 64 diamonds. | fine 0-64\n"
                    + "/bill section " + bid + " auto SENATE: MEETINGS | none | The Senate meets every Saturday.   (a rule, no penalty)\n"
                    + "/bill action " + bid + " grant Speaker AMEND   (any /leg action can ride on a bill)\n/bill submit " + bid));
            }
            case "preamble" -> withDraft(sender, p, id, (n, bill) -> {
                String text = Msg.rest(args, 2);
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_bills SET preamble=? WHERE id=?", text.isEmpty() ? null : text, id));
                Msg.ok(sender, "Preamble set.");
            });
            case "section", "replace" -> withDraft(sender, p, id, (n, bill) -> {
                String rawCode = Msg.arg(args, 2);
                boolean replace = sub.equals("replace");
                boolean auto = !replace && "auto".equalsIgnoreCase(rawCode);
                String code = auto ? null : code(rawCode);
                String[] parts = Msg.rest(args, 3).split("\\|");
                boolean offence = parts.length < 2 || !parts[1].trim().equalsIgnoreCase("none");
                if ((code == null && !auto) || parts.length < 3 || !parts[0].contains(":") || (offence && !parts[1].trim().matches("\\d{1,4}-\\d{1,4}"))) {
                    Msg.usage(sender, "A rule: /bill " + sub + " <bill> <code" + (replace ? "" : "|auto") + "> <TITLE>: <HEADING> | none | <text>",
                        "An offence: /bill " + sub + " <bill> <code" + (replace ? "" : "|auto") + "> <TITLE>: <HEADING> | <min>-<max> | <text> [| fine <min>-<max>] [| jury|nojury] [| convict <percent|unanimous>] [| nobail] [| nosuspend] [| class <name>] [| ticket <amount>]",
                        "e.g. /bill section 3 auto SENATE: MEETINGS | none | The Senate meets every Saturday.",
                        "e.g. /bill section 3 41.41.5 THEFT: GRAND THEFT | 1-7 | Taking property worth over 64 diamonds. | fine 0-64 | jury | convict 75",
                        "Prison terms are in " + n.setting("penalty_unit") + " (nation setting penalty_unit). 'auto' numbers the section for you.");
                    return;
                }
                String title = parts[0].substring(0, parts[0].indexOf(':')).trim().toUpperCase();
                String heading = parts[0].substring(parts[0].indexOf(':') + 1).trim().toUpperCase();
                if (!offence && parts.length > 3) {
                    Msg.err(sender, "A section without a penalty cannot have fines, juries or tickets. Give it a prison range such as 0-0 to make it an offence.");
                    return;
                }
                String[] range = offence ? parts[1].trim().split("-") : new String[] {"0", "0"};
                int min = Integer.parseInt(range[0]);
                int max = Integer.parseInt(range[1]);
                int[] fine = {0, 0};
                String[] jury = {null};
                Integer[] convict = {null};
                boolean[] bailable = {true};
                boolean[] suspendable = {true};
                String[] offenseClass = {null};
                Integer[] ticket = {null};
                for (int i = 3; i < parts.length; i++) {
                    String opt = parts[i].trim().toLowerCase();
                    if (opt.matches("fine \\d{1,5}-\\d{1,5}")) {
                        String[] f = opt.substring(5).split("-");
                        fine[0] = Integer.parseInt(f[0]);
                        fine[1] = Integer.parseInt(f[1]);
                    } else if (opt.equals("jury") || opt.equals("jury required")) {
                        jury[0] = "required";
                    } else if (opt.equals("nojury") || opt.equals("no jury") || opt.equals("bench")) {
                        jury[0] = "none";
                    } else if (opt.matches("convict (\\d{1,3}%?|unanimous|majority)")) {
                        String v = opt.substring(8).replace("%", "");
                        convict[0] = v.equals("unanimous") ? 100 : v.equals("majority") ? 51 : Math.min(100, Math.max(1, Integer.parseInt(v)));
                    } else if (opt.equals("nobail") || opt.equals("no bail")) {
                        bailable[0] = false;
                    } else if (opt.equals("nosuspend") || opt.equals("no suspension")) {
                        suspendable[0] = false;
                    } else if (opt.matches("class [a-z_]{1,16}")) {
                        offenseClass[0] = opt.substring(6);
                    } else if (opt.matches("ticket(able)? \\d{1,5}")) {
                        ticket[0] = Integer.parseInt(opt.substring(opt.lastIndexOf(' ') + 1));
                    } else {
                        Msg.err(sender, "Unknown section option: " + opt);
                        return;
                    }
                }
                BillDoc.Section section = new BillDoc.Section(code, title, heading, parts[2].trim(), offence, min, max, fine[0], fine[1], jury[0], convict[0], bailable[0], suspendable[0], offenseClass[0], ticket[0]);
                if (section.error() != null) {
                    Msg.err(sender, section.error()[1]);
                    return;
                }
                plugin.db().query(sender, c -> Db.transaction(c, t -> {
                    String finalCode = auto ? nextCode(c, n.id, id, title) : code;
                    if (replace && Db.update(c, "DELETE FROM gov_sections WHERE bill_id=? AND code=?", id, code) == 0) {
                        return "!That bill has no §" + code + ".";
                    }
                    if (Db.count(c, "SELECT COUNT(*) FROM gov_sections WHERE bill_id=? AND code=?", id, finalCode) > 0) {
                        return "!That bill already has §" + finalCode + ".";
                    }
                    section.insert(c, n.id, id, finalCode);
                    return finalCode;
                }), result -> {
                    if (result.startsWith("!")) {
                        Msg.err(sender, result.substring(1));
                    } else {
                        Msg.ok(sender, (replace ? "Rewrote §" : "Added §") + result + " " + title + ": " + heading + " " + (replace ? "in" : "to") + " bill #" + id + ".");
                    }
                });
            });
            case "load" -> withDraft(sender, p, id, (n, bill) -> BillDoc.load(plugin, sender, n, id));
            case "unsection" -> withDraft(sender, p, id, (n, bill) -> {
                String code = code(Msg.arg(args, 2));
                plugin.db().query(sender, c -> Db.update(c, "DELETE FROM gov_sections WHERE bill_id=? AND code=?", id, code),
                    k -> Msg.send(sender, k > 0 ? "<green>Removed §" + esc(code) + "." : "<red>No such section."));
            });
            case "action" -> withDraft(sender, p, id, (n, bill) -> {
                String type = Msg.arg(args, 2) == null ? "" : args[2].toLowerCase();
                String[] a = {Msg.arg(args, 3), restTypes(type) ? Msg.rest(args, 4) : Msg.arg(args, 4)};
                if (!ACTIONS.containsKey(type)) {
                    Msg.usage(sender, "/bill action <bill> <type> <args>   types: " + String.join(", ", ACTIONS.keySet()));
                    return;
                }
                String error = validate(n, type, a);
                if (error != null) {
                    Msg.err(sender, error);
                    return;
                }
                plugin.db().query(sender, c -> Db.insert(c, "INSERT INTO gov_bill_actions (bill_id, type, arg1, arg2) VALUES (?, ?, ?, ?)", id, type, a[0], a[1]),
                    aid -> Msg.ok(sender, "Attached action [" + aid + "]: " + Notify.plain(describe(type, a[0], a[1])) + ". It takes effect if the bill becomes law."));
            });
            case "unaction" -> withDraft(sender, p, id, (n, bill) -> {
                Integer aid = Msg.num(args, 2);
                plugin.db().query(sender, c -> Db.update(c, "DELETE FROM gov_bill_actions WHERE id=? AND bill_id=?", aid, id),
                    k -> Msg.send(sender, k > 0 ? "<green>Removed." : "<red>No such action."));
            });
            case "view" -> {
                if (id == null) {
                    Msg.usage(sender, "/bill view <bill>");
                    return;
                }
                plugin.db().query(sender, c -> {
                    Map<String, Object> bill = Db.row(c, "SELECT * FROM gov_bills WHERE id=?", id);
                    return bill == null ? null : List.of(List.of(bill), Db.rows(c, "SELECT * FROM gov_sections WHERE bill_id=? ORDER BY code", id),
                        Db.rows(c, "SELECT * FROM gov_bill_actions WHERE bill_id=? ORDER BY id", id));
                }, result -> {
                    if (result == null) {
                        Msg.err(sender, "No bill #" + id + ".");
                        return;
                    }
                    Map<String, Object> bill = result.get(0).get(0);
                    Nation n = plugin.nations().get(Db.i(bill, "nation_id"));
                    StringBuilder out = new StringBuilder("<gold>Bill #" + id + ": " + esc(Db.s(bill, "title")) + "</gold> <gray>(" + Db.s(bill, "status")
                        + ", sponsored by " + esc(Msg.name(Db.s(bill, "sponsor"))) + ")");
                    if (Db.s(bill, "preamble") != null) {
                        out.append("\n<italic><gray>").append(esc(Db.s(bill, "preamble"))).append("</gray></italic>");
                    }
                    for (Map<String, Object> s : result.get(1)) {
                        out.append("\n<yellow>").append(esc(label(s))).append("</yellow> <gray>[").append(n == null ? "" : esc(penalty(n, s)))
                            .append("]</gray>\n<white>").append(esc(Db.s(s, "body")));
                    }
                    for (Map<String, Object> a : result.get(2)) {
                        out.append("\n<aqua>[").append(Db.i(a, "id")).append("] Upon enactment: ").append(describe(Db.s(a, "type"), Db.s(a, "arg1"), Db.s(a, "arg2"))).append("</aqua>");
                    }
                    Msg.send(sender, out.toString());
                });
            }
            case "list" -> {
                Nation n = plugin.nations().pick(sender, Msg.arg(args, 1), "/bill list");
                if (n == null) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_bills WHERE nation_id=? ORDER BY id DESC LIMIT 15", n.id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Bills of " + esc(n.group) + "</gold>");
                    rows.forEach(b -> out.append("\n<white>#").append(Db.i(b, "id")).append(" ").append(esc(Db.s(b, "title")))
                        .append("</white> <gray>").append(Db.s(b, "status")));
                    Msg.send(sender, out.toString());
                });
            }
            case "submit", "decree" -> withDraft(sender, p, id, (n, bill) -> {
                if (bill.get("unsaved") != null) {
                    Msg.err(sender, "The newest text of this bill has mistakes. Open it on the website and fix them first.");
                    return;
                }
                if (sub.equals("decree")) {
                    if (plugin.nations().check(p, n, Perm.DECREE)) {
                        enact(n, id, p.getUniqueId(), "decree of " + p.getName());
                    }
                    return;
                }
                if (!plugin.nations().check(p, n, Perm.PROPOSE)) {
                    return;
                }
                if (!n.setting("committee_role").equals("none")) {
                    plugin.db().exec(c -> Db.update(c,"UPDATE gov_bills SET status='committee' WHERE id=?",id));
                    plugin.announce(n,"Bill #"+id+" is in committee. /civic "+esc(n.group)+" review "+id+" approve|reject");
                    return;
                }
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_bills SET status='proposed'  WHERE id=?", id));
                table(sender, n, p, "bill", String.valueOf(id), null, "legislature", "Bill #" + id + ": " + Db.s(bill, "title"));
            });
            case "assent", "veto" -> {
                if (id == null || p == null) {
                    Msg.usage(sender, "/bill " + sub + " <bill>" + (sub.equals("veto") ? " [reason]" : ""));
                    return;
                }
                plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_bills WHERE id=? AND status='awaiting_assent'", id), bill -> {
                    Nation n = bill == null ? null : plugin.nations().get(Db.i(bill, "nation_id"));
                    if (n == null) {
                        Msg.err(sender, "Bill #" + id + " is not awaiting assent.");
                        return;
                    }
                    if (Nations.fenced(sender, n)) {
                        return;
                    }
                    if (!plugin.nations().check(p, n, Perm.VETO)) {
                        return;
                    }
                    if (sub.equals("assent")) {
                        enact(n, id, p.getUniqueId(), "assent of " + p.getName());
                        return;
                    }
                    String reason = Msg.rest(args, 2);
                    plugin.db().exec(c -> {
                        Db.update(c, "UPDATE gov_bills SET status='vetoed', decided=CURRENT_TIMESTAMP WHERE id=?", id);
                        Db.log(c, n.id, "VETO", p.getUniqueId(), null, "Bill #" + id + " vetoed" + (reason.isEmpty() ? "" : ": " + reason));
                    });
                    plugin.announce(n, "<red>Bill #" + id + " was vetoed by " + esc(p.getName()) + "</red>" + (reason.isEmpty() ? "." : ": " + esc(reason))
                        + " The legislature may override: /leg propose " + esc(n.group) + " override " + id);
                });
            }
            default -> Msg.usage(sender, "/bill create <nation> <title>", "/bill preamble <bill> <text>",
                "/bill section <bill> <code|auto> <TITLE>: <HEADING> | <min>-<max, or none for a rule> | <text> [| fine <min>-<max>]",
                "/bill replace <bill> <code> ...  (rewrite a section, same form)  |  /bill unsection <bill> <code>",
                "/bill action <bill> <type> <args>  (grant, revoke, createrole, roleset, appoint, amend, repeal, salary, casepay, taxset, rentset, licenseset, immigrationset, ruleset, deptcreate, deptset, roledept, courtcreate, courtset)",
                "  courts: courtcreate Supreme_Court supreme Supreme_Justice | courtset District_Court priority=1 | courtset District_Court appeals_to=Supreme_Court | courtset District_Court subjects=criminal,constitutional",
                "/bill unaction <bill> <action id>",
                "/bill view <bill> | list <nation>", "/bill submit <bill>  (to a vote)  |  /bill decree <bill>  (DECREE)",
                "/bill assent|veto <bill>  (VETO holder, when the constitution requires assent)");
        }
    }

    private interface BillHandler {
        void handle(Nation n, Map<String, Object> bill);
    }

    private void withDraft(CommandSender sender, Actor p, Integer id, BillHandler handler) {
        if (p == null || id == null) {
            Msg.err(sender, "Give a bill number.");
            return;
        }
        plugin.db().query(sender, c -> Db.row(c, "SELECT b.*, d.bill_id unsaved FROM gov_bills b LEFT JOIN gov_bill_docs d ON d.bill_id=b.id WHERE b.id=? AND b.status='draft'", id), bill -> {
            Nation n = bill == null ? null : plugin.nations().get(Db.i(bill, "nation_id"));
            if (n != null && Nations.fenced(sender, n)) {
                return;
            }
            if (n == null || !p.getUniqueId().toString().equals(Db.s(bill, "sponsor"))) {
                Msg.err(sender, "Bill #" + id + " is not a draft you sponsor.");
                return;
            }
            handler.handle(n, bill);
        });
    }

    /** A bill has passed (or been decreed): it becomes law, unless it needs assent first. */
    private void passed(Nation n, int billId, UUID actor) {
        if (n.flag("veto_enabled") && !plugin.nations().holdersOf(n, Perm.VETO).isEmpty()) {
            Timestamp deadline = new Timestamp(System.currentTimeMillis() + n.number("veto_hours") * 3_600_000L);
            plugin.db().exec(c -> Db.update(c, "UPDATE gov_bills SET status='awaiting_assent', assent_deadline=? WHERE id=?", deadline, billId));
            for (UUID holder : plugin.nations().holdersOf(n, Perm.VETO)) {
                plugin.notices().player(holder, n, "Bill #" + billId + " awaits your assent until " + Msg.date(deadline)
                    + ": /bill assent " + billId + " or /bill veto " + billId + " [reason]. Silence means it becomes law.", true);
            }
            plugin.announce(n, "Bill #" + billId + " passed and awaits assent.");
            return;
        }
        enact(n, billId, actor, "vote");
    }

    void enact(Nation n, int billId, UUID actor, String how) {
        plugin.db().query(null, c -> {
            List<Map<String, Object>> sections = Db.rows(c, "SELECT * FROM gov_sections WHERE bill_id=? AND vetoed=FALSE", billId);
            for (Map<String, Object> s : sections) {
                Db.update(c, "UPDATE gov_sections SET status='superseded' WHERE nation_id=? AND code=? AND status='active'", n.id, Db.s(s, "code"));
            }
            Db.update(c, "UPDATE gov_sections SET status='active' WHERE bill_id=? AND vetoed=FALSE", billId);
            Db.update(c, "UPDATE gov_bills SET status='enacted', decided=CURRENT_TIMESTAMP, expires_at=DATE_ADD(NOW(), INTERVAL sunset_hours HOUR) WHERE id=?", billId);
            Db.log(c, n.id, "LAW_ENACTED", actor, null, "Bill #" + billId + " enacted by " + how + " (" + sections.size() + " sections)");
            return List.of(sections, Db.rows(c, "SELECT * FROM gov_bill_actions WHERE bill_id=? ORDER BY id", billId));
        }, result -> {
            for (Map<String, Object> a : result.get(1)) {
                String error = apply(n, Db.s(a, "type"), Db.s(a, "arg1"), Db.s(a, "arg2"), actor, "by bill #" + billId);
                if (error != null) {
                    plugin.announce(n, "<red>Bill #" + billId + " action [" + Db.i(a, "id") + "] could not take effect: " + esc(error));
                }
            }
            plugin.announce(n, "Bill #" + billId + " is now law (" + result.get(0).size() + " sections, " + result.get(1).size() + " actions, by " + esc(how) + ").");
        });
    }

    // ------------------------------------------------------------------ /law

    void lawCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Nation n = sub.equals("code") ? plugin.nations().pick(sender, Msg.arg(args, 1), "/law code") : plugin.nations().require(sender, Msg.arg(args, 1));
        if (n == null) {
            return;
        }
        switch (sub) {
            case "code" -> {
                String filter = Msg.arg(args, 2);
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_sections WHERE nation_id=? AND status='active' ORDER BY code", n.id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Laws of " + esc(n.group) + "</gold>");
                    for (Map<String, Object> s : rows) {
                        if (filter == null || Db.s(s, "title").equalsIgnoreCase(filter) || Db.s(s, "code").startsWith(filter.replace("§", ""))) {
                            out.append("\n<yellow>").append(esc(label(s))).append("</yellow> <gray>").append(esc(penalty(n, s)));
                        }
                    }
                    Msg.send(sender, out.toString());
                });
            }
            case "view" -> {
                String code = code(Msg.arg(args, 2));
                plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_sections WHERE nation_id=? AND code=? AND status='active'", n.id, code), s -> {
                    if (s == null) {
                        Msg.err(sender, "No section §" + code + " in force.");
                        return;
                    }
                    Msg.send(sender, "<gold>" + esc(label(s)) + "</gold> <gray>(" + esc(penalty(n, s)) + ", bill #" + Db.i(s, "bill_id") + ")\n<white>" + esc(Db.s(s, "body")));
                });
            }
            default -> Msg.usage(sender, "/law code <nation> [title or §prefix]", "/law view <nation> <code>");
        }
    }

    // ------------------------------------------------------------------ /leg

    void legCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor p = Actor.of(sender);
        Integer id = Msg.num(args, 1);
        switch (sub) {
            case "propose" -> propose(sender, p, args);
            case "list" -> {
                Nation n = plugin.nations().pick(sender, Msg.arg(args, 1), "/leg list");
                if (n == null) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, """
                    SELECT p.*, SUM(v.vote='yes') yes, SUM(v.vote='no') no
                    FROM gov_proposals p LEFT JOIN gov_proposal_votes v ON v.proposal_id=p.id
                    WHERE p.nation_id=? GROUP BY p.id ORDER BY p.status='open' DESC, p.id DESC LIMIT 15""", n.id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Legislative agenda of " + esc(n.group) + "</gold>");
                    for (Map<String, Object> r : rows) {
                        out.append("\n<white>#").append(Db.i(r, "id")).append(" ").append(describe(r)).append("</white> <gray>")
                            .append(Db.s(r, "electorate").equals("citizens") ? "referendum, " : "").append(Db.s(r, "status")).append(" ")
                            .append(Db.i(r, "yes")).append("-").append(Db.i(r, "no"))
                            .append(Db.s(r, "status").equals("open") ? ", closes " + Msg.date(Db.t(r, "closes")) : "");
                    }
                    Msg.send(sender, out.toString());
                });
            }
            case "vote" -> {
                String vote = Msg.arg(args, 2) == null ? "" : args[2].toLowerCase();
                if (p == null || id == null || !Set.of("yes", "no", "abstain").contains(vote)) {
                    Msg.usage(sender, "/leg vote <id> <yes|no|abstain>");
                    return;
                }
                withOpen(sender, id, (n, row) -> {
                    Politics politics = plugin.civic().politics;
                    if (politics.debating(n,row) || Db.t(row,"closes").getTime()<=System.currentTimeMillis()) {
                        Msg.err(sender,"Still debating or the deadline has passed."); return;
                    }
                    if (politics.upper(n,row) && politics.hold(n,p.getUniqueId(),"upper_role")) {
                        plugin.db().exec(c -> Db.update(c,"REPLACE INTO gov_upper_votes(proposal_id,voter,vote) VALUES(?,?,?)",id,p.getUniqueId(),vote));
                        Msg.ok(sender,"Upper chamber vote recorded.");
                        if (!eligible(n,row,p.getUniqueId())) return;
                    }
                    if (!eligible(n, row, p.getUniqueId())) {
                        Msg.err(sender, Db.s(row, "electorate").equals("citizens") ? "Only citizens of " + n.group + " vote in this referendum."
                            : "You need VOTE in " + n.group + ". Roles with it: " + plugin.nations().rolesWith(n, Perm.VOTE) + ".");
                        return;
                    }
                    plugin.db().exec(c -> Db.update(c, "REPLACE INTO gov_proposal_votes (proposal_id, voter, vote) VALUES (?, ?, ?)", id, p.getUniqueId(), vote));
                    Msg.ok(sender, "Voted " + vote + " on #" + id + ".");
                });
            }
            case "close", "decree" -> {
                if (p == null || id == null) {
                    Msg.usage(sender, "/leg " + sub + " <id>");
                    return;
                }
                withOpen(sender, id, (n, row) -> {
                    if (sub.equals("decree")) {
                        if (Db.s(row, "electorate").equals("citizens")) {
                            Msg.err(sender, "Referendums cannot be decided by decree.");
                        } else if (plugin.nations().check(p, n, Perm.DECREE)) {
                            decide(n, row, true, p.getUniqueId(), "decree by " + p.getName());
                        }
                        return;
                    }
                    if (plugin.civic().politics.debating(n,row)) { Msg.err(sender,"Debate is still open."); return; }
                    boolean presiding = plugin.nations().has(n, p.getUniqueId(), Perm.PRESIDE);
                    boolean ended = Db.t(row, "closes").getTime() <= System.currentTimeMillis();
                    if (Db.s(row, "type").equals("amend2") && System.currentTimeMillis() < Db.t(row, "created").getTime() + n.number("amendment_confirm_delay_hours") * 3_600_000L) {
                        Msg.err(sender, "A confirming vote on an amendment cannot close before " + n.number("amendment_confirm_delay_hours") + "h have passed.");
                        return;
                    }
                    if (!(ended && eligible(n, row, p.getUniqueId())) && !(presiding && Db.s(row, "electorate").equals("legislature"))) {
                        Msg.err(sender, "The vote is still open. Only the presiding officer (PRESIDE) can close a legislative vote early.");
                        return;
                    }
                    tally(n, row, p.getUniqueId());
                });
            }
            case "view" -> {
                if (id == null) {
                    Msg.usage(sender, "/leg view <id>");
                    return;
                }
                plugin.db().query(sender, c -> {
                    Map<String, Object> row = Db.row(c, "SELECT * FROM gov_proposals WHERE id=?", id);
                    return row == null ? null : List.of(List.of(row), Db.rows(c, "SELECT * FROM gov_proposal_votes WHERE proposal_id=?", id));
                }, result -> {
                    if (result == null) {
                        Msg.err(sender, "No proposal #" + id + ".");
                        return;
                    }
                    Map<String, Object> row = result.get(0).get(0);
                    StringBuilder out = new StringBuilder("<gold>Proposal #" + id + "</gold> <white>" + describe(row) + "</white> <gray>("
                        + Db.s(row, "status") + ", tabled by " + esc(Msg.name(Db.s(row, "proposer"))) + ", voters: " + Db.s(row, "electorate") + ")");
                    result.get(1).forEach(v -> out.append("\n<gray>").append(esc(Msg.name(Db.s(v, "voter")))).append(": <white>").append(Db.s(v, "vote")));
                    Msg.send(sender, out.toString());
                });
            }
            default -> Msg.usage(sender, "/leg propose <nation> <type> ...  types:",
                "  repeal <code> | grant <role> <PERM> | revoke <role> <PERM>",
                "  appoint <role> <player> | remove <role> <player> | impeach <role> <player>",
                "  createrole <name> <appointer> | deleterole <role> | roleset <role> <field>=<value> | amend <setting> <value>",
                "  salary <role> <amount> | taxset <rule> <value> | rentset <limit> <value> | licenseset <Name> <terms> | immigrationset <rule> <value> | ruleset <area>.<rule> <on/off> | deptcreate <Name> <jurisdictions> | deptset <dept> <field>=<value> | roledept <role> <dept>",
                "  courtcreate <Name> <kind> <judge role> | courtset <court> <field>=<value> (priority, appeals_to, subjects...) | casepay <role> <rule>",
                "  override <vetoed bill> | endemergency",
                "  measure <election id> <amend|bill|question|action> <args>  (put something on an election ballot)",
                "/leg list <nation> | view <id> | vote <id> <yes|no|abstain>",
                "/leg close <id>  (PRESIDE, or any voter once time is up)", "/leg decree <id>  (DECREE)", "Bills: /bill submit <bill>");
        }
    }

    private void propose(CommandSender sender, Actor p, String[] args) {
        Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
        String type = Msg.arg(args, 2) == null ? "" : args[2].toLowerCase();
        if (n == null || !plugin.nations().check(p, n, Perm.PROPOSE)) {
            return;
        }
        if (type.equals("override")) {
            Integer bill = Msg.num(args, 3);
            if (bill == null) {
                Msg.usage(sender, "/leg propose <nation> override <bill>");
                return;
            }
            plugin.db().query(sender, c -> Db.count(c, "SELECT COUNT(*) FROM gov_bills WHERE id=? AND nation_id=? AND status='vetoed'", bill, n.id), k -> {
                if (k == 0) {
                    Msg.err(sender, "Bill #" + bill + " has not been vetoed.");
                } else {
                    table(sender, n, p, "override", String.valueOf(bill), null, "legislature", null);
                }
            });
            return;
        }
        if (type.equals("measure")) {
            Integer election = Msg.num(args, 3);
            String rest = Msg.rest(args, 4);
            if (election == null || rest.isEmpty()) {
                Msg.usage(sender, "/leg propose <nation> measure <election id> <amend|bill|question|any action> <args or question>");
                return;
            }
            if (!n.flag("ballot_measures") || n.setting("measures_by").equals("initiative")) {
                Msg.err(sender, n.group + "'s constitution does not let the legislature place ballot measures.");
                return;
            }
            String error = plugin.measures().validate(n, election, rest);
            if (error != null) {
                Msg.err(sender, error);
                return;
            }
            table(sender, n, p, "measure", String.valueOf(election), rest, "legislature", null);
            return;
        }
        if (type.equals("endemergency")) {
            if (!n.emergency()) {
                Msg.err(sender, n.group + " is not in a state of emergency.");
            } else {
                table(sender, n, p, "endemergency", null, null, "legislature", null);
            }
            return;
        }
        if (!ACTIONS.containsKey(type)) {
            legCommand(sender, new String[0]);
            return;
        }
        String[] a = {Msg.arg(args, 3), restTypes(type) ? Msg.rest(args, 4) : Msg.arg(args, 4)};
        String error = validate(n, type, a);
        if (error != null) {
            Msg.err(sender, error);
            return;
        }
        if (type.equals("amend")) {
            long since = System.currentTimeMillis() - n.lastAmendment;
            if (n.ratified && n.lastAmendment > 0 && since < n.number("amendment_cooldown_hours") * 3_600_000L) {
                Msg.err(sender, "The constitution was amended " + Msg.dur(since / 1000) + " ago; " + n.number("amendment_cooldown_hours") + "h must pass between amendments.");
                return;
            }
            switch (n.setting("amendment_method")) {
                case "sovereign" -> Msg.err(sender, n.group + "'s constitution is amended by the sovereign alone (AMEND): /nation set");
                case "referendum" -> referendum(sender, n, p, "amend", a[0], a[1]);
                default -> table(sender, n, p, "amend", a[0], a[1], "legislature", null);
            }
            return;
        }
        table(sender, n, p, type, a[0], a[1], "legislature", null);
    }

    /** A vote of all citizens (ratification, or amendments where the constitution requires it). */
    void referendum(CommandSender sender, Nation n, Actor p, String type, String a1, String a2) {
        table(sender, n, p, type, a1, a2, "citizens", null);
    }

    /** Puts a treaty to this nation's legislature (when the constitution requires legislative ratification). */
    void treatyVote(Nation n, int treatyId, UUID signer) {
        Timestamp closes = new Timestamp(System.currentTimeMillis() + n.number("vote_hours") * 3_600_000L);
        plugin.db().query(null, c -> Db.insert(c, "INSERT INTO gov_proposals (nation_id, type, arg1, proposer, electorate, status, closes) VALUES (?, 'treaty', ?, ?, 'legislature', 'open', ?)",
            n.id, String.valueOf(treatyId), signer, closes), pid -> plugin.announce(n, "Treaty #" + treatyId + " was signed and needs ratification: proposal #" + pid
            + ". Legislators vote with /leg vote " + pid + " yes|no"));
    }

    private void table(CommandSender sender, Nation n, Actor p, String type, String a1, String a2, String electorate, String title) {
        int hours = n.number(electorate.equals("citizens") ? "referendum_hours" : "vote_hours") + n.number("debate_hours");
        Timestamp closes = new Timestamp(System.currentTimeMillis() + hours * 3_600_000L);
        plugin.db().query(sender, c -> {
            if (Db.count(c, "SELECT COUNT(*) FROM gov_proposals WHERE nation_id=? AND proposer=? AND status='open'", n.id, p.getUniqueId()) >= n.number("max_open_proposals")) {
                return -1;
            }
            int pid = Db.insert(c, "INSERT INTO gov_proposals (nation_id, type, arg1, arg2, proposer, electorate, status, closes) VALUES (?, ?, ?, ?, ?, ?, 'open', ?)",
                n.id, type, a1, a2, p.getUniqueId(), electorate, closes);
            Db.log(c, n.id, "PROPOSED", p.getUniqueId(), null, "#" + pid + " " + Notify.plain(describe(type, a1, a2)));
            return pid;
        }, pid -> {
            if (pid < 0) {
                Msg.err(sender, "You already have " + n.number("max_open_proposals") + " open proposals.");
                return;
            }
            plugin.announce(n, (electorate.equals("citizens") ? "<light_purple>Referendum</light_purple> #" : "Proposal <white>#") + pid + "</white> by "
                + esc(p.getName()) + ": <white>" + (title != null ? esc(title) : describe(type, a1, a2)) + "</white>. "
                + (electorate.equals("citizens") ? "Every citizen" : "Legislators") + " vote with /leg vote " + pid + " yes|no until " + Msg.date(closes));
        });
    }

    private boolean eligible(Nation n, Map<String, Object> row, UUID voter) {
        return Db.s(row, "electorate").equals("citizens") ? plugin.nations().isCitizen(n, voter) : plugin.nations().has(n, voter, Perm.VOTE);
    }

    private int electorateSize(Nation n, Map<String, Object> row) {
        if (Db.s(row, "electorate").equals("citizens")) {
            return Math.max(1, plugin.nations().citizens(n).size());
        }
        return Math.max(1, plugin.nations().holdersOf(n, Perm.VOTE).size());
    }

    private interface OpenHandler {
        void handle(Nation n, Map<String, Object> row);
    }

    private void withOpen(CommandSender sender, int id, OpenHandler handler) {
        plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_proposals WHERE id=? AND status='open'", id), row -> {
            Nation n = row == null ? null : plugin.nations().get(Db.i(row, "nation_id"));
            if (n == null) {
                Msg.err(sender, "Proposal #" + id + " is not open.");
                return;
            }
            if (Nations.fenced(sender, n)) {
                return;
            }
            handler.handle(n, row);
        });
    }

    private void tally(Nation n, Map<String, Object> row, UUID closer) {
        if (plugin.civic().politics.debating(n,row)) return;
        int id = Db.i(row, "id");
        plugin.db().query(null, c -> new int[] {

            Db.count(c, "SELECT COUNT(*) FROM gov_proposal_votes WHERE proposal_id=? AND vote='yes'", id),
            Db.count(c, "SELECT COUNT(*) FROM gov_proposal_votes WHERE proposal_id=? AND vote='no'", id),
            Db.count(c, "SELECT COUNT(*) FROM gov_proposal_votes WHERE proposal_id=?", id),
            Db.count(c,"SELECT COUNT(*) FROM gov_upper_votes WHERE proposal_id=? AND vote='yes'",id),
            Db.count(c,"SELECT COUNT(*) FROM gov_upper_votes WHERE proposal_id=? AND vote='no'",id),
            Db.count(c,"SELECT COUNT(*) FROM gov_upper_votes WHERE proposal_id=?",id)}, v -> {
            int voters = electorateSize(n, row);
            boolean quorum = v[2] * 100 >= n.number("quorum_percent") * voters;
            String type = Db.s(row, "type");
            boolean exemption = type.equals("taxset") && Db.s(row, "arg1") != null && Db.s(row, "arg1").startsWith("exempt");
            int pct = type.equals("ratify") ? n.number("ratify_percent")
                : exemption || ACTIONS.getOrDefault(type, SPECIAL.getOrDefault(type, false)) ? n.number("amend_percent") : n.number("pass_percent");
            boolean passed = quorum && v[0] * 100 > pct * (v[0] + v[1]);
            if (plugin.civic().politics.upper(n,row)) {
                var role = n.role(n.setting("upper_role"));
                int size = role==null ? 0 : role.isCitizen() ? electorateSize(n,Map.of("electorate","citizens")) : role.holders.size();
                passed &= size>0 && v[5]*100>=n.number("quorum_percent")*size && v[3]*100>pct*(v[3]+v[4]);
            }
            decide(n, row, passed, closer, v[0] + "-" + v[1] + " of " + voters + " eligible" + (quorum ? "" : ", no quorum"));
        });
    }

    private String nationsRemove(Nation n,String role,String target,UUID actor) {
        return plugin.nations().unassign(n,role,UUID.fromString(target),actor,"vote of no confidence");
    }

    private void decide(Nation n, Map<String, Object> row, boolean passed, UUID actor, String how) {
        int id = Db.i(row, "id");
        String type = Db.s(row, "type");
        String a1 = Db.s(row, "arg1");
        String a2 = Db.s(row, "arg2");
        plugin.db().exec(c -> {
            Db.update(c, "UPDATE gov_proposals SET status=?, decided=CURRENT_TIMESTAMP WHERE id=?", passed ? "passed" : "failed", id);
            Db.log(c, n.id, passed ? "PASSED" : "FAILED", actor, null, "#" + id + " " + type + " (" + how + ")");
            if (!passed && type.equals("bill")) {
                Db.update(c, "UPDATE gov_bills SET status='rejected', decided=CURRENT_TIMESTAMP WHERE id=?", Integer.parseInt(a1));
            }
        });
        plugin.announce(n, "#" + id + " <white>" + describe(row) + "</white> " + (passed ? "<green>passed</green>" : "<red>failed</red>") + " (" + esc(how) + ").");
        if (!passed) {
            if (type.equals("treaty")) {
                plugin.diplomacy().ratified(n, Integer.parseInt(a1), false, actor);
            }
            return;
        }
        String error = switch (type) {
            case "confidence" -> nationsRemove(n,a1,a2,actor);
            case "bill" -> {
                passed(n, Integer.parseInt(a1), actor);
                yield null;
            }
            case "override" -> {
                enact(n, Integer.parseInt(a1), actor, "veto override");
                yield null;
            }
            case "ratify" -> {
                plugin.nations().ratify(n, actor, "referendum " + how);
                yield null;
            }
            case "treaty" -> {
                plugin.diplomacy().ratified(n, Integer.parseInt(a1), true, actor);
                yield null;
            }
            case "war" -> {
                Nations.Nation enemy = plugin.nations().get(a1);
                if (enemy == null || !enemy.active()) {
                    yield "The enemy nation no longer exists.";
                }
                plugin.war().start(n, enemy, a2, actor);
                yield null;
            }
            case "endemergency" -> {
                plugin.nations().endEmergency(n, actor, "ended by the legislature");
                yield null;
            }
            case "emergency" -> {
                plugin.nations().extendEmergency(n, Integer.parseInt(a1), actor);
                yield null;
            }
            case "measure" -> plugin.measures().attach(n, Integer.parseInt(a1), a2, "legislature", actor);
            case "amend" -> {
                if (n.ratified && n.number("amendment_confirmations") >= 2) {
                    Timestamp closes = new Timestamp(System.currentTimeMillis() + (n.number("amendment_confirm_delay_hours") + n.number("vote_hours")) * 3_600_000L);
                    plugin.db().query(null, c -> Db.insert(c, "INSERT INTO gov_proposals (nation_id, type, arg1, arg2, proposer, electorate, status, closes) VALUES (?, 'amend2', ?, ?, ?, ?, 'open', ?)",
                        n.id, a1, a2, Db.s(row, "proposer"), Db.s(row, "electorate"), closes), pid -> plugin.announce(n, "The amendment passed its first vote. The confirming vote is #" + pid
                        + "; it may close after " + n.number("amendment_confirm_delay_hours") + "h."));
                    yield null;
                }
                yield amendNow(n, a1, a2, actor);
            }
            case "amend2" -> amendNow(n, a1, a2, actor);
            default -> apply(n, type, a1, a2, actor, "by the legislature");
        };
        if (error != null) {
            plugin.announce(n, "<red>#" + id + " passed but could not take effect: " + esc(error));
        }
    }

    /** Every minute: close expired votes and enact bills whose assent window ran out. */
    void tick() {
        plugin.db().exec(c -> {
            Db.update(c,"UPDATE gov_sections s JOIN gov_bills b ON b.id=s.bill_id SET s.status='expired' WHERE s.status='active' AND b.expires_at<=NOW()");
            Db.update(c,"UPDATE gov_bills SET status='expired' WHERE status='enacted' AND expires_at<=NOW()");
        });
        plugin.db().query(null, c -> List.of(
            Db.rows(c, "SELECT * FROM gov_proposals WHERE status='open' AND closes <= CURRENT_TIMESTAMP"),
            Db.rows(c, "SELECT * FROM gov_bills WHERE status='awaiting_assent' AND assent_deadline <= CURRENT_TIMESTAMP")), lists -> {
            for (Map<String, Object> row : lists.get(0)) {
                Nation n = plugin.nations().get(Db.i(row, "nation_id"));
                if (n != null && (n.flag("auto_close_votes") || Db.s(row, "electorate").equals("citizens"))) {
                    tally(n, row, null);
                }
            }
            for (Map<String, Object> bill : lists.get(1)) {
                Nation n = plugin.nations().get(Db.i(bill, "nation_id"));
                if (n != null) {
                    enact(n, Db.i(bill, "id"), null, "lapse of the assent period");
                }
            }
        });
    }
}
