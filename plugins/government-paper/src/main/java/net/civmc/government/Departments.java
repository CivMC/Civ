package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.util.ArrayList;
import java.util.List;
import net.civmc.government.Nations.Department;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import net.civmc.government.Nations.Role;
import org.bukkit.command.CommandSender;

/**
 * Government departments: named groups of offices with jurisdictions (justice, police, corrections, revenue, treasury,
 * commerce, land, defense, foreign, elections, legislature, interior), a head office and an optional payroll budget.
 * With departments_enforced on, a power only counts when the office sits in a department with the matching
 * jurisdiction. Departments are changed directly by MANAGE_ROLES holders, or through bills and proposals.
 */
final class Departments {

    private final GovernmentPlugin plugin;

    Departments(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ mutations shared with bills

    String create(Nation n, String name, String jurisdictions) {
        String clean = name.replace('_', ' ').trim();
        if (!clean.matches("[A-Za-z0-9' ]{2,48}") || n.department(clean) != null) {
            return n.department(clean) != null ? "Department " + clean + " exists." : "Department names are 2-48 letters, digits and spaces (use _ for spaces in commands).";
        }
        String error = validJurisdictions(jurisdictions);
        if (error != null) {
            return error;
        }
        Department d = n.addDepartment(clean, jurisdictions, null);
        plugin.db().exec(c -> Db.update(c, "INSERT INTO gov_departments (nation_id, name, jurisdictions) VALUES (?, ?, ?)", n.id, d.name, String.join(",", d.jurisdictions)));
        return null;
    }

    String set(Nation n, String deptName, String field, String value) {
        Department d = n.department(deptName.replace('_', ' '));
        if (d == null) {
            return "No department " + deptName + ".";
        }
        switch (field.toLowerCase()) {
            case "head" -> {
                if (!value.equalsIgnoreCase("none") && n.role(value) == null) {
                    return "No role " + value + ".";
                }
                d.headRole = value.equalsIgnoreCase("none") ? null : n.role(value).name;
            }
            case "jurisdiction", "jurisdictions" -> {
                String error = validJurisdictions(value);
                if (error != null) {
                    return error;
                }
                d.jurisdictions.clear();
                for (String j : value.split(",")) {
                    if (!j.isBlank() && !j.equalsIgnoreCase("none")) {
                        d.jurisdictions.add(j.trim().toLowerCase());
                    }
                }
            }
            case "budget" -> {
                try {
                    d.budget = value.equalsIgnoreCase("none") ? null : Math.max(0, Integer.parseInt(value));
                } catch (NumberFormatException e) {
                    return "Budget must be a number or none.";
                }
            }
            case "policies", "reserve", "release" -> {
                String error = Policies.ruleError(field, value);
                if (error != null) {
                    return error;
                }
                switch (field.toLowerCase()) {
                    case "policies" -> d.policies = value.toLowerCase();
                    case "reserve" -> d.reserved.add(value.toLowerCase());
                    default -> d.reserved.remove(value.toLowerCase());
                }
            }
            case "delete" -> {
                n.departments.remove(d.name.toLowerCase());
                for (Role r : n.roles.values()) {
                    if (d.name.equalsIgnoreCase(r.department)) {
                        r.department = null;
                    }
                }
                plugin.db().exec(c -> {
                    Db.update(c, "DELETE FROM gov_departments WHERE nation_id=? AND name=?", n.id, d.name);
                    Db.update(c, "UPDATE gov_roles SET department=NULL WHERE nation_id=? AND department=?", n.id, d.name);
                    Db.update(c, "UPDATE gov_policy_votes SET status='withdrawn' WHERE nation_id=? AND department=? AND status='open'", n.id, d.name);
                });
                return null;
            }
            default -> {
                return "Department fields: head, jurisdiction, budget, policies, reserve, release, delete.";
            }
        }
        plugin.db().exec(c -> Db.update(c, "UPDATE gov_departments SET head_role=?, jurisdictions=?, budget=?, policies=?, reserved=? WHERE nation_id=? AND name=?",
            d.headRole, String.join(",", d.jurisdictions), d.budget, d.policies, String.join(",", d.reserved), n.id, d.name));
        return null;
    }

    String assign(Nation n, String roleName, String deptName) {
        Role r = n.role(roleName);
        Department d = deptName.equalsIgnoreCase("none") ? null : n.department(deptName.replace('_', ' '));
        if (r == null || (d == null && !deptName.equalsIgnoreCase("none"))) {
            return r == null ? "No role " + roleName + "." : "No department " + deptName + ".";
        }
        r.department = d == null ? null : d.name;
        plugin.db().exec(c -> Db.update(c, "UPDATE gov_roles SET department=? WHERE nation_id=? AND name=?", r.department, n.id, r.name));
        return null;
    }

    private static String validJurisdictions(String list) {
        for (String j : list.split(",")) {
            if (!j.isBlank() && !j.equalsIgnoreCase("none") && !Nations.JURISDICTIONS.contains(j.trim().toLowerCase())) {
                return "Unknown jurisdiction " + j + ". Choose from " + String.join(", ", Nations.JURISDICTIONS) + ".";
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ /dept

    void command(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Nation n = args.length > 1 ? plugin.nations().require(sender, args[1]) : null;
        if (n == null) {
            if (args.length <= 1) {
                Msg.usage(sender, "/dept list <nation>", "/dept info <nation> <department>", "/dept create <nation> <Name_With_Underscores> <jurisdiction,...>",
                    "/dept set <nation> <department> <head|jurisdiction|budget|policies|reserve|release|delete> [value]", "/dept policy <nation> <department> [policy] [value]", "/dept vote <nation> <vote number> <yes|no>", "/dept assign <nation> <role> <department|none>",
                    "Jurisdictions: " + String.join(", ", Nations.JURISDICTIONS));
            }
            return;
        }
        switch (sub) {
            case "list" -> {
                StringBuilder out = new StringBuilder("<gold>Departments of " + esc(n.group) + "</gold>");
                for (Department d : n.departments.values()) {
                    out.append("\n<yellow>").append(esc(d.name)).append("</yellow> <gray>").append(esc(String.join(", ", d.jurisdictions)))
                        .append(d.headRole == null ? "" : ", headed by " + esc(d.headRole)).append(d.budget == null ? "" : ", budget " + d.budget);
                }
                Msg.send(sender, out.toString());
            }
            case "info" -> {
                Department d = n.department(Msg.rest(args, 2).replace('_', ' '));
                if (d == null) {
                    Msg.err(sender, "No such department.");
                    return;
                }
                StringBuilder out = new StringBuilder("<gold>" + esc(d.name) + "</gold> <gray>(" + esc(String.join(", ", d.jurisdictions)) + ")"
                    + (d.budget == null ? "" : " budget " + d.budget + " per payday"));
                for (Role r : n.roles.values()) {
                    if (d.name.equalsIgnoreCase(r.department)) {
                        List<String> names = new ArrayList<>();
                        r.holders.forEach(h -> names.add(Msg.name(h)));
                        out.append("\n").append(r.name.equals(d.headRole) ? "<gold>★ " : "<white>").append(esc(r.name)).append("</white></gold> <gray>")
                            .append(esc(r.perms.toString())).append(" ").append(names.isEmpty() ? "vacant" : esc(String.join(", ", names)));
                    }
                }
                Msg.send(sender, out.toString());
            }
            case "policy" -> {
                Department d = args.length < 3 ? null : n.department(args[2].replace('_', ' '));
                if (d == null) {
                    Msg.err(sender, "No such department. /dept policy <nation> <Department_Name> [policy] [value]");
                    return;
                }
                plugin.policies().policy(sender, n, d, args);
            }
            case "vote" -> plugin.policies().vote(sender, n, args);
            case "create", "set", "assign" -> {
                Actor a = Actor.of(sender);
                if (a == null) {
                    return;
                }
                if (!plugin.nations().has(n, a.getUniqueId(), Perm.MANAGE_ROLES)) {
                    Msg.err(sender, "Reorganising departments needs MANAGE_ROLES, or a bill (/bill action <bill> deptcreate|deptset|roledept ...).");
                    return;
                }
                Department own = sub.equals("set") && args.length > 3 ? n.department(args[2].replace('_', ' ')) : null;
                if (own != null && n.ratified && List.of("policies", "reserve", "release").contains(args[3].toLowerCase()) && Policies.runs(n, own, a.getUniqueId())) {
                    // Whoever is held to a rule does not get to lift it with a command.
                    Msg.err(sender, "You run this department, so how its policies change is for the law: /bill action <bill> deptset " + args[2] + " " + args[3] + "=" + (args.length > 4 ? args[4] : "<value>"));
                    return;
                }
                String error = switch (sub) {
                    case "create" -> args.length < 4 ? "Usage: /dept create <nation> <Name> <jurisdictions>" : create(n, args[2], args[3]);
                    case "set" -> args.length < 4 ? "Usage: /dept set <nation> <department> <field> [value]" : set(n, args[2], args[3], Msg.arg(args, 4) == null ? "" : args[4]);
                    default -> args.length < 4 ? "Usage: /dept assign <nation> <role> <department|none>" : assign(n, args[2], args[3]);
                };
                if (error != null) {
                    Msg.err(sender, error);
                    return;
                }
                plugin.db().exec(c -> Db.log(c, n.id, "DEPARTMENTS", a.getUniqueId(), null, "/dept " + String.join(" ", args)));
                Msg.ok(sender, "Done.");
            }
            default -> command(sender, new String[0]);
        }
    }
}
