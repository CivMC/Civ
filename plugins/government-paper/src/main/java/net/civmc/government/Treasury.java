package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.logging.Level;
import net.civmc.government.Nations.Department;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import net.civmc.government.Nations.Role;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import vg.civcraft.mc.namelayer.GroupManager;
import vg.civcraft.mc.namelayer.group.Group;

/**
 * The nation's money: physical items in treasury vaults (chests or barrels), with a ledger.
 *
 * <p>Nothing is ever created from nothing. Every movement of items runs through one serial transaction queue in three
 * steps: the items are taken into escrow on the main thread (the check and the removal happen in the same tick, so
 * nothing can change in between), the ledger entry is committed in a database transaction under a unique idempotency
 * key (a duplicate is refused, so nothing is ever paid twice), then the items are delivered, or put back where they
 * came from if the commit failed. Wages and other payables the treasury cannot cover stay owed, and the nation's net
 * balance (cash minus everything owed) goes negative.
 */
final class Treasury implements Listener {

    private final GovernmentPlugin plugin;
    /** nation id -> vault blocks. */
    private final Map<Integer, List<Block>> vaults = new HashMap<>();
    /** nation id -> role name (lower case) -> salary per payday. */
    private final Map<Integer, Map<String, Integer>> salaries = new HashMap<>();
    /** nation id -> {cash, owed} as of the last refresh, for formula variables. */
    private final Map<Integer, long[]> books = new HashMap<>();
    private final Map<Integer, Long> lastAutoAudit = new HashMap<>();
    /** vault location -> {treasurer who asked first, time}, for the second-official rule. */
    private final Map<String, Object[]> pendingVaultRemoval = new HashMap<>();
    private final ArrayDeque<Consumer<Runnable>> queue = new ArrayDeque<>();
    private boolean busy;
    private long jobStarted;

    Treasury(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void load(Connection c) throws SQLException {
        vaults.clear();
        salaries.clear();
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_vaults ORDER BY id")) {
            World w = Bukkit.getWorld(Db.s(r, "world"));
            if (w != null) {
                vaults.computeIfAbsent(Db.i(r, "nation_id"), k -> new ArrayList<>()).add(w.getBlockAt(Db.i(r, "x"), Db.i(r, "y"), Db.i(r, "z")));
            }
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_salaries")) {
            salaries.computeIfAbsent(Db.i(r, "nation_id"), k -> new LinkedHashMap<>()).put(Db.s(r, "role").toLowerCase(), Db.i(r, "amount"));
        }
    }

    long[] books(Nation n) {
        return books.getOrDefault(n.id, new long[] {0, 0});
    }

    static Material currency(Nation n) {
        Material m = Material.matchMaterial(n.setting("fine_currency"));
        return m == null || !m.isItem() ? Material.DIAMOND : m;
    }

    static String money(Nation n, long amount) {
        return amount + " " + currency(n).name().toLowerCase().replace('_', ' ') + (Math.abs(amount) == 1 ? "" : "s");
    }

    // ------------------------------------------------------------------ the transaction queue

    /** Runs jobs strictly one at a time. A job calls the runnable it is given exactly once when it is finished. */
    private void enqueue(Consumer<Runnable> job) {
        queue.add(job);
        pump();
    }

    private void pump() {
        if (busy) {
            if (System.currentTimeMillis() - jobStarted > 30_000) {
                plugin.getLogger().warning("Treasury job took over 30s; releasing the queue.");
                busy = false;
            } else {
                return;
            }
        }
        Consumer<Runnable> job = queue.poll();
        if (job == null) {
            return;
        }
        busy = true;
        jobStarted = System.currentTimeMillis();
        boolean[] finished = {false};
        Runnable done = () -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (!finished[0]) {
                finished[0] = true;
                busy = false;
                pump();
            }
        });
        try {
            job.accept(done);
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Treasury job failed", e);
            done.run();
        }
    }

    private interface Sql<T> {
        T run(Connection c) throws SQLException;
    }

    /** Runs a database step off the main thread and reports success or failure back on the main thread. */
    private <T> void async(Sql<T> step, Consumer<T> ok, Runnable failed) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                T result = plugin.db().now(step::run);
                Bukkit.getScheduler().runTask(plugin, () -> ok.accept(result));
            } catch (SQLException e) {
                plugin.getLogger().log(Level.SEVERE, "Treasury database step failed", e);
                Bukkit.getScheduler().runTask(plugin, failed);
            }
        });
    }

    /**
     * Commits one ledger entry atomically. Returns false if the idempotency key was already used (nothing changes).
     * cash changes the nation's cash; owed changes an owed account (wages owed to a player, debts to another nation).
     */
    static boolean post(Connection c, int nation, String idem, String kind, String party, long cash, String owedKind, String owedOwner, long owed, String memo)
        throws SQLException {
        boolean auto = c.getAutoCommit();
        if (!auto) {
            // Inside a caller's transaction: let the caller commit or roll back as a whole.
            if (Db.update(c, "INSERT IGNORE INTO gov_ledger (nation_id, idem, kind, party, cash_delta, owed_delta, memo) VALUES (?, ?, ?, ?, ?, ?, ?)",
                nation, idem, kind, party, cash, owed, memo.length() > 255 ? memo.substring(0, 255) : memo) == 0) {
                return false;
            }
            if (cash != 0) {
                Db.update(c, "INSERT INTO gov_accounts (nation_id, kind, owner, balance) VALUES (?, 'cash', '', ?) ON DUPLICATE KEY UPDATE balance=balance+VALUES(balance)", nation, cash);
            }
            if (owed != 0) {
                Db.update(c, "INSERT INTO gov_accounts (nation_id, kind, owner, balance) VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE balance=balance+VALUES(balance)",
                    nation, owedKind, owedOwner, owed);
            }
            return true;
        }
        c.setAutoCommit(false);
        try {
            if (Db.update(c, "INSERT IGNORE INTO gov_ledger (nation_id, idem, kind, party, cash_delta, owed_delta, memo) VALUES (?, ?, ?, ?, ?, ?, ?)",
                nation, idem, kind, party, cash, owed, memo.length() > 255 ? memo.substring(0, 255) : memo) == 0) {
                c.rollback();
                return false;
            }
            if (cash != 0) {
                Db.update(c, "INSERT INTO gov_accounts (nation_id, kind, owner, balance) VALUES (?, 'cash', '', ?) ON DUPLICATE KEY UPDATE balance=balance+VALUES(balance)", nation, cash);
            }
            if (owed != 0) {
                Db.update(c, "INSERT INTO gov_accounts (nation_id, kind, owner, balance) VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE balance=balance+VALUES(balance)",
                    nation, owedKind, owedOwner, owed);
            }
            c.commit();
            return true;
        } catch (SQLException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(auto);
        }
    }

    static long balance(Connection c, int nation, String kind, String owner) throws SQLException {
        Map<String, Object> r = Db.row(c, "SELECT balance FROM gov_accounts WHERE nation_id=? AND kind=? AND owner=?", nation, kind, owner);
        return r == null ? 0 : Db.l(r, "balance");
    }

    private static String idem(String prefix) {
        return prefix + ":" + System.nanoTime() + ":" + Integer.toHexString((int) (Math.random() * 0xffff));
    }

    // ------------------------------------------------------------------ physical items

    private List<Inventory> vaultInventories(Nation n) {
        List<Inventory> out = new ArrayList<>();
        for (Block b : vaults.getOrDefault(n.id, List.of())) {
            if (b.getState() instanceof Container container) {
                out.add(container.getInventory());
            }
        }
        return out;
    }

    static int count(Inventory inv, Material m) {
        int total = 0;
        for (ItemStack it : inv.getStorageContents()) {
            if (it != null && it.getType() == m && !it.hasItemMeta()) {
                total += it.getAmount();
            }
        }
        return total;
    }

    static int room(Inventory inv, Material m) {
        int free = 0;
        for (ItemStack it : inv.getStorageContents()) {
            if (it == null || it.getType().isAir()) {
                free += m.getMaxStackSize();
            } else if (it.getType() == m && !it.hasItemMeta()) {
                free += m.getMaxStackSize() - it.getAmount();
            }
        }
        return free;
    }

    int vaultCount(Nation n) {
        Material m = currency(n);
        return vaultInventories(n).stream().mapToInt(inv -> count(inv, m)).sum();
    }

    private int vaultRoom(Nation n) {
        Material m = currency(n);
        return vaultInventories(n).stream().mapToInt(inv -> room(inv, m)).sum();
    }

    private int takeFromVaults(Nation n, int amount) {
        Material m = currency(n);
        int left = amount;
        for (Inventory inv : vaultInventories(n)) {
            int here = Math.min(left, count(inv, m));
            if (here > 0) {
                inv.removeItem(new ItemStack(m, here));
                left -= here;
            }
        }
        return amount - left;
    }

    /** Puts items into the vaults; anything that does not fit is dropped beside the first vault so it is never lost. */
    private void putIntoVaults(Nation n, int amount) {
        Material m = currency(n);
        int left = amount;
        for (Inventory inv : vaultInventories(n)) {
            if (left <= 0) {
                break;
            }
            int fit = Math.min(left, room(inv, m));
            if (fit > 0) {
                inv.addItem(new ItemStack(m, fit));
                left -= fit;
            }
        }
        if (left > 0) {
            List<Block> blocks = vaults.getOrDefault(n.id, List.of());
            if (!blocks.isEmpty()) {
                Location at = blocks.get(0).getLocation().add(0.5, 1.2, 0.5);
                dropStacks(at, m, left);
                plugin.getLogger().warning(n.group + " vaults were full; dropped " + left + " beside the vault.");
            }
        }
    }

    private static void dropStacks(Location at, Material m, int amount) {
        while (amount > 0) {
            int stack = Math.min(amount, m.getMaxStackSize());
            at.getWorld().dropItemNaturally(at, new ItemStack(m, stack));
            amount -= stack;
        }
    }

    private static int takeFromPlayer(Player p, Material m, int amount) {
        int have = count(p.getInventory(), m);
        int take = Math.min(have, amount);
        if (take > 0) {
            p.getInventory().removeItem(new ItemStack(m, take));
        }
        return take;
    }

    /** Gives items; overflow is dropped at the player's feet if drop is true, otherwise returned (not given). */
    private static int giveToPlayer(Player p, Material m, int amount, boolean drop) {
        int fit = Math.min(amount, room(p.getInventory(), m));
        if (fit > 0) {
            p.getInventory().addItem(new ItemStack(m, fit));
        }
        if (drop && amount > fit) {
            dropStacks(p.getLocation(), m, amount - fit);
            return amount;
        }
        return fit;
    }

    // ------------------------------------------------------------------ primitive transactions

    /** Player -> treasury. done receives how much actually moved (0 on failure). */
    void deposit(Nation n, Player from, int amount, String kind, String memo, String idemKey, IntConsumer done) {
        enqueue(finish -> {
            if (vaults.getOrDefault(n.id, List.of()).isEmpty() || !from.isOnline()) {
                done.accept(0);
                finish.run();
                return;
            }
            Material m = currency(n);
            int escrow = takeFromPlayer(from, m, Math.min(amount, vaultRoom(n)));
            if (escrow == 0) {
                done.accept(0);
                finish.run();
                return;
            }
            async(c -> post(c, n.id, idemKey, kind, from.getUniqueId().toString(), escrow, null, null, 0, memo), posted -> {
                if (posted) {
                    putIntoVaults(n, escrow);
                    done.accept(escrow);
                } else {
                    giveToPlayer(from, m, escrow, true);
                    done.accept(0);
                }
                finish.run();
            }, () -> {
                giveToPlayer(from, m, escrow, true);
                done.accept(0);
                finish.run();
            });
        });
    }

    /**
     * Pays out what a player is owed (wages, refunds, judgments forwarded to them) from the treasury.
     * respectRoom: only pay what fits in their inventory (automatic payday); otherwise drop the overflow (/salary collect).
     */
    void payOwed(Nation n, Player to, boolean respectRoom, IntConsumer done) {
        enqueue(finish -> async(c -> balance(c, n.id, "wages", to.getUniqueId().toString()), owed -> {
            Material m = currency(n);
            int want = (int) Math.min(Integer.MAX_VALUE, owed);
            if (respectRoom) {
                want = Math.min(want, room(to.getInventory(), m));
            }
            int escrow = !to.isOnline() || want <= 0 ? 0 : takeFromVaults(n, want);
            if (escrow == 0) {
                done.accept(0);
                finish.run();
                return;
            }
            async(c -> post(c, n.id, idem("payout:" + to.getUniqueId()), "payout", to.getUniqueId().toString(), -escrow, "wages", to.getUniqueId().toString(), -escrow,
                "Paid out to " + to.getName()), posted -> {
                if (posted) {
                    giveToPlayer(to, m, escrow, true);
                    done.accept(escrow);
                } else {
                    putIntoVaults(n, escrow);
                    done.accept(0);
                }
                finish.run();
            }, () -> {
                putIntoVaults(n, escrow);
                done.accept(0);
                finish.run();
            });
        }, () -> {
            done.accept(0);
            finish.run();
        }));
    }

    /** Ledger-only entry (accruing wages owed, recording withheld tax...). */
    void accrue(Nation n, String idemKey, String kind, UUID party, long owed, String memo, Runnable after) {
        enqueue(finish -> async(c -> post(c, n.id, idemKey, kind, party == null ? null : party.toString(), 0, "wages", party == null ? "" : party.toString(), owed, memo),
            ok -> {
                if (after != null) {
                    after.run();
                }
                finish.run();
            }, finish));
    }

    /** Pays someone now if they are online and there is cash; whatever cannot be paid stays owed. */
    void payNowOrOwe(Nation n, UUID payee, String why) {
        Player p = Bukkit.getPlayer(payee);
        if (p == null) {
            plugin.notices().player(payee, n, "You are owed money (" + esc(why) + "). Collect it in game with /salary collect.", false);
            return;
        }
        payOwed(n, p, true, paid -> owedReminder(n, p, paid, why));
    }

    private void owedReminder(Nation n, Player p, int paid, String why) {
        enqueue(finish -> async(c -> balance(c, n.id, "wages", p.getUniqueId().toString()), left -> {
            if (paid > 0) {
                Msg.send(p, "<gold>[" + esc(n.group) + "]</gold> <green>You received " + money(n, paid) + "</green> (" + esc(why) + ").");
            }
            if (left > 0) {
                Msg.send(p, "<gold>[" + esc(n.group) + "]</gold> <yellow>You have " + money(n, left) + " in outstanding wages.</yellow> "
                    + (paid == 0 && vaultCount(n) == 0 ? "The treasury is empty right now. " : "") + "Use /salary collect (anything that does not fit drops at your feet).");
            }
            finish.run();
        }, finish));
    }

    // ------------------------------------------------------------------ fines, judgments, rent, bail

    /** A debt owed to the nation (payee null) or to a person (civil judgment, rent). */
    void charge(Nation n, Integer caseId, UUID debtor, int amount, UUID payee, String kind) {
        charge(n, caseId, debtor, amount, payee, kind, null);
    }

    /**
     * As above, recorded at most once per source (a sentence, a ticket, a contempt order, a rent period...). A repeated
     * command or a retry after a crash finds the existing debt and adds nothing.
     */
    void charge(Nation n, Integer caseId, UUID debtor, int amount, UUID payee, String kind, String sourceKey) {
        Timestamp due = new Timestamp(System.currentTimeMillis() + n.number(kind.equals("rent") ? "tax_grace_hours" : "fine_due_hours") * 3_600_000L);
        String key = sourceKey == null ? null : (n.id + ":" + sourceKey).substring(0, Math.min(120, (n.id + ":" + sourceKey).length()));
        plugin.db().query(null, c -> Db.insert(c, "INSERT IGNORE INTO gov_fines (nation_id, case_id, player, kind, payee, amount, status, due, source_key) VALUES (?, ?, ?, ?, ?, ?, 'unpaid', ?, ?)",
            n.id, caseId, debtor, kind, payee, amount, due, key), id -> {
            if (id <= 0) {
                return; // already recorded for this source
            }
            plugin.notices().player(debtor, n, "<red>You owe " + money(n, amount) + " "
                + (payee == null ? "in fines" : (kind.equals("rent") ? "rent " : "") + "to " + esc(Msg.name(payee))) + "</red> (debt #" + id + ", due " + Msg.date(due)
                + "). Pay in game with /fine pay " + id, true);
        });
    }

    private void payDebt(CommandSender sender, Player p, Nation n, Map<String, Object> f, Integer want) {
        int id = Db.i(f, "id");
        int remaining = Db.i(f, "amount") - Db.i(f, "paid");
        deposit(n, p, want == null ? remaining : Math.min(want, remaining), "debt_" + Db.s(f, "kind"), "Debt #" + id + " (" + Db.s(f, "kind") + ") paid by " + p.getName(),
            "debt:" + id + ":" + Db.i(f, "paid"), moved -> {
                if (moved == 0) {
                    Msg.err(sender, vaults.getOrDefault(n.id, List.of()).isEmpty() ? n.group + " has no treasury vault." : "You have no " + currency(n).name().toLowerCase()
                        + " to pay with, or the treasury vaults are full.");
                    return;
                }
                boolean settled = moved >= remaining;
                UUID payee = Db.u(f, "payee");
                plugin.db().exec(c -> {
                    Db.transaction(c, db -> {
                        Db.update(db, "UPDATE gov_fines SET paid=paid+?, status=IF(paid>=amount,'paid',status) WHERE id=?", moved, id);
                        if (payee != null) {
                            // money held for a creditor is a liability of the treasury until they receive it
                            post(db, n.id, "held:" + id + ":" + Db.i(f, "paid"), "held_for_creditor", payee.toString(), 0, "wages", payee.toString(), moved,
                                "Held for " + Msg.name(payee) + " from debt #" + id);
                        }
                        return null;
                    });
                });
                Msg.ok(sender, "Paid " + money(n, moved) + (settled ? ". Debt settled." : ". " + money(n, remaining - moved) + " left."));
                if (payee != null) {
                    Bukkit.getScheduler().runTaskLater(plugin, () -> payNowOrOwe(n, payee, Db.s(f, "kind") + " #" + id + " from " + p.getName()), 20L);
                }
            });
    }

    void postBail(Nation n, int caseId, Player p, int amount) {
        if (count(p.getInventory(), currency(n)) < amount) {
            Msg.err(p, "Bail is " + money(n, amount) + "; you need all of it in your inventory.");
            return;
        }
        deposit(n, p, amount, "bail", "Bail for case #" + caseId, "bail:" + caseId + ":" + p.getUniqueId(), moved -> {
            if (moved < amount) {
                Msg.err(p, vaults.getOrDefault(n.id, List.of()).isEmpty() ? n.group + " has no treasury vault." : "The treasury vaults are too full to accept bail.");
                if (moved > 0) {
                    accrue(n, idem("bailrefund:" + caseId), "bail_refund", p.getUniqueId(), moved, "Partial bail returned", () -> payNowOrOwe(n, p.getUniqueId(), "bail returned"));
                }
                return;
            }
            plugin.db().exec(c -> Db.update(c, "REPLACE INTO gov_bails (case_id, nation_id, player, amount, status) VALUES (?, ?, ?, ?, 'posted')", caseId, n.id, p.getUniqueId(), amount));
            plugin.prisons().releaseDetention(p.getUniqueId(), "bail posted (" + money(n, amount) + ")");
            Msg.ok(p, "Bail posted. Appear at every hearing or it is forfeited.");
        });
    }

    void refundBail(int caseId) {
        plugin.db().query(null, c -> {
            Map<String, Object> bail = Db.row(c, "SELECT * FROM gov_bails WHERE case_id=? AND status='posted'", caseId);
            if (bail != null) {
                Db.update(c, "UPDATE gov_bails SET status='refunded' WHERE case_id=?", caseId);
            }
            return bail;
        }, bail -> {
            Nation n = bail == null ? null : plugin.nations().get(Db.i(bail, "nation_id"));
            if (n != null) {
                accrue(n, "bailrefund:" + caseId, "bail_refund", Db.u(bail, "player"), Db.i(bail, "amount"), "Bail refund, case #" + caseId,
                    () -> payNowOrOwe(n, Db.u(bail, "player"), "bail refund for case #" + caseId));
            }
        });
    }

    void forfeitBail(int caseId) {
        plugin.db().exec(c -> Db.update(c, "UPDATE gov_bails SET status='forfeited' WHERE case_id=? AND status='posted'", caseId));
    }

    // ------------------------------------------------------------------ payroll

    Map<String, Integer> salaries(Nation n) {
        return salaries.getOrDefault(n.id, Map.of());
    }

    String setSalary(Nation n, String roleName, String amountText) {
        Role r = n.role(roleName);
        int amount;
        try {
            amount = Integer.parseInt(amountText);
        } catch (NumberFormatException e) {
            return "Salary must be a whole number.";
        }
        if (r == null || amount < 0) {
            return r == null ? "No role " + roleName + "." : "Salary cannot be negative.";
        }
        if (n.number("max_salary") > 0 && amount > n.number("max_salary")) {
            return "No office may be paid more than " + n.number("max_salary") + " per payday (max_salary).";
        }
        int current = salaries(n).getOrDefault(r.name.toLowerCase(), 0);
        String delay = n.setting("salary_raise_delay");
        if (amount > current && !delay.equals("none") && n.ratified) {
            boolean afterElection = delay.equals("next_election");
            Timestamp at = afterElection ? null : new Timestamp(System.currentTimeMillis() + n.number("salary_raise_delay_hours") * 3_600_000L);
            plugin.db().exec(c -> Db.update(c, "INSERT INTO gov_salaries (nation_id, role, amount, pending_amount, effective_at, after_election) VALUES (?, ?, ?, ?, ?, ?)"
                    + " ON DUPLICATE KEY UPDATE pending_amount=VALUES(pending_amount), effective_at=VALUES(effective_at), after_election=VALUES(after_election)",
                n.id, r.name, current, amount, at, afterElection));
            plugin.announce(n, "A raise for " + esc(r.name) + " (" + current + " to " + amount + ") takes effect "
                + (afterElection ? "after the next certified election." : "on " + Msg.date(at) + "."));
            return null;
        }
        Map<String, Integer> map = salaries.computeIfAbsent(n.id, k -> new LinkedHashMap<>());
        if (amount == 0) {
            map.remove(r.name.toLowerCase());
        } else {
            map.put(r.name.toLowerCase(), amount);
        }
        plugin.db().exec(c -> Db.update(c, amount == 0 ? "DELETE FROM gov_salaries WHERE nation_id=? AND role=? AND ?=0"
            : "REPLACE INTO gov_salaries (nation_id, role, amount) VALUES (?, ?, ?)", n.id, r.name, amount));
        return null;
    }

    /** Applies pending raises: those whose delay is over, or (afterElection) all waiting for an election. */
    void applyRaises(Nation n, boolean election) {
        plugin.db().query(null, c -> {
            List<Map<String, Object>> due = Db.rows(c, election
                ? "SELECT * FROM gov_salaries WHERE nation_id=? AND pending_amount IS NOT NULL AND after_election=TRUE"
                : "SELECT * FROM gov_salaries WHERE nation_id=? AND pending_amount IS NOT NULL AND after_election=FALSE AND effective_at <= CURRENT_TIMESTAMP", n.id);
            for (Map<String, Object> r : due) {
                Db.update(c, "UPDATE gov_salaries SET amount=pending_amount, pending_amount=NULL, effective_at=NULL, after_election=FALSE WHERE nation_id=? AND role=?", n.id, Db.s(r, "role"));
            }
            return due;
        }, due -> {
            for (Map<String, Object> r : due) {
                salaries.computeIfAbsent(n.id, k -> new LinkedHashMap<>()).put(Db.s(r, "role").toLowerCase(), Db.i(r, "pending_amount"));
                plugin.announce(n, "The raise for " + esc(Db.s(r, "role")) + " to " + Db.i(r, "pending_amount") + " is now in effect.");
            }
        });
    }

    /** Gross pay per person this payday, after department budget limits. */
    Map<UUID, Integer> grossPay(Nation n) {
        Map<String, Integer> sal = salaries(n);
        Map<String, Double> deptScale = new HashMap<>();
        for (Department d : n.departments.values()) {
            if (d.budget == null) {
                continue;
            }
            long total = 0;
            for (Role r : n.roles.values()) {
                if (d.name.equalsIgnoreCase(r.department)) {
                    total += (long) sal.getOrDefault(r.name.toLowerCase(), 0) * holders(n, r).size();
                }
            }
            if (total > d.budget) {
                deptScale.put(d.name.toLowerCase(), d.budget / (double) total);
            }
        }
        Map<UUID, Integer> gross = new LinkedHashMap<>();
        for (Role r : n.roles.values()) {
            int amount = sal.getOrDefault(r.name.toLowerCase(), 0);
            if (amount <= 0) {
                continue;
            }
            double scale = r.department == null ? 1 : deptScale.getOrDefault(r.department.toLowerCase(), 1.0);
            int pay = (int) Math.floor(amount * scale);
            for (UUID u : holders(n, r)) {
                gross.merge(u, pay, Integer::sum);
            }
        }
        return gross;
    }

    private List<UUID> holders(Nation n, Role r) {
        if (r.isCitizen()) {
            return plugin.nations().citizens(n);
        }
        return new ArrayList<>(r.holders);
    }

    /** Runs payday for the current period, once. manual=true when a PAYROLL holder forces it. */
    void runPayroll(Nation n, CommandSender reply) {
        long period = System.currentTimeMillis() / (Math.max(1, n.number("payroll_period_hours")) * 3_600_000L);
        Map<UUID, Integer> gross = grossPay(n);
        Map<UUID, Integer> withheld = new LinkedHashMap<>();
        if (n.flag("income_tax_withholding") && n.flag("tax_enabled")) {
            gross.forEach((u, g) -> withheld.put(u, plugin.taxes().incomeTax(n, u, g)));
        }
        boolean allowDebt = n.flag("treasury_allow_debt");
        enqueue(finish -> async(c -> {
            if (Db.update(c, "INSERT IGNORE INTO gov_runs (nation_id, kind, period) VALUES (?, 'payroll', ?)", n.id, period) == 0) {
                return null;
            }
            long cash = balance(c, n.id, "cash", "");
            Map<String, Object> owedRow = Db.row(c, "SELECT COALESCE(SUM(balance),0) s FROM gov_accounts WHERE nation_id=? AND kind IN ('wages','owed_nation')", n.id);
            long available = cash - Db.l(owedRow, "s");
            Map<UUID, Integer> credited = new LinkedHashMap<>();
            for (Map.Entry<UUID, Integer> e : gross.entrySet()) {
                int tax = withheld.getOrDefault(e.getKey(), 0);
                int net = Math.max(0, e.getValue() - tax);
                if (!allowDebt) {
                    net = (int) Math.max(0, Math.min(net, available));
                }
                available -= net;
                String who = e.getKey().toString();
                if (net > 0) {
                    post(c, n.id, "payroll:" + n.id + ":" + period + ":" + who, "payroll", who, 0, "wages", who, net,
                        "Wages for " + Msg.name(e.getKey()) + ": gross " + e.getValue() + ", tax " + tax);
                    credited.put(e.getKey(), net);
                }
                if (tax > 0) {
                    post(c, n.id, "incometax:" + n.id + ":" + period + ":" + who, "income_tax", who, 0, null, null, 0,
                        "Income tax withheld from " + Msg.name(e.getKey()) + ": " + tax);
                }
            }
            Db.log(c, n.id, "PAYROLL", null, null, "Payday: " + credited.size() + " paid, " + credited.values().stream().mapToInt(Integer::intValue).sum() + " in wages");
            return credited;
        }, credited -> {
            if (credited == null) {
                Msg.err(reply, n.group + " has already been paid for this pay period.");
            } else {
                Msg.ok(reply, "Payday run: " + credited.size() + " paid.");
                credited.forEach((u, net) -> payNowOrOwe(n, u, "wages"));
            }
            finish.run();
        }, finish));
    }

    /** Every minute: payday when a new period starts; overdue debts; delayed raises; book balances; automatic audits. */
    void tick() {
        long now = System.currentTimeMillis();
        plugin.db().query(null, c -> Db.rows(c, "SELECT nation_id, SUM(CASE WHEN kind='cash' THEN balance ELSE 0 END) cash, SUM(CASE WHEN kind IN ('wages','owed_nation') THEN balance ELSE 0 END) owed FROM gov_accounts GROUP BY nation_id"),
            rows -> rows.forEach(r -> books.put(Db.i(r, "nation_id"), new long[] {Db.l(r, "cash"), Db.l(r, "owed")})));
        for (Nation n : plugin.nations().all()) {
            if (!n.active()) {
                continue;
            }
            applyRaises(n, false);
            int every = n.number("auto_audit_hours");
            if (every > 0 && !vaults.getOrDefault(n.id, List.of()).isEmpty() && now - lastAutoAudit.getOrDefault(n.id, 0L) >= every * 3_600_000L) {
                lastAutoAudit.put(n.id, now);
                autoAudit(n);
            }
        }
        for (Nation n : plugin.nations().all()) {
            if (n.active() && n.ratified && n.flag("payroll_enabled") && !salaries(n).isEmpty()) {
                long period = now / (Math.max(1, n.number("payroll_period_hours")) * 3_600_000L);
                plugin.db().query(null, c -> Db.count(c, "SELECT COUNT(*) FROM gov_runs WHERE nation_id=? AND kind='payroll' AND period=?", n.id, period), k -> {
                    if (k == 0) {
                        runPayroll(n, null);
                    }
                });
            }
        }
        plugin.db().query(null, c -> {
            List<Map<String, Object>> overdue = Db.rows(c, "SELECT * FROM gov_fines WHERE status='unpaid' AND due < CURRENT_TIMESTAMP");
            for (Map<String, Object> f : overdue) {
                Db.update(c, "UPDATE gov_fines SET status='overdue' WHERE id=?", Db.i(f, "id"));
            }
            return overdue;
        }, overdue -> {
            for (Map<String, Object> f : overdue) {
                Nation n = plugin.nations().get(Db.i(f, "nation_id"));
                if (n == null || !n.active()) {
                    continue;
                }
                String action = n.setting(Db.s(f, "kind").equals("fine") ? "unpaid_fine_action" : "civil_default_action");
                if (action.equals("warrant")) {
                    plugin.justice().issueWarrant(n, Db.u(f, "player"), null, "Unpaid " + Db.s(f, "kind") + " #" + Db.i(f, "id")
                        + " (" + money(n, Db.i(f, "amount") - Db.i(f, "paid")) + ")");
                }
            }
        });
    }

    private void autoAudit(Nation n) {
        enqueue(finish -> {
            int physical = vaultCount(n);
            async(c -> {
                long books = balance(c, n.id, "cash", "");
                if (books != physical) {
                    post(c, n.id, idem("autoaudit"), "audit", null, physical - books, null, null, 0,
                        "Automatic audit: vaults hold " + physical + ", books said " + books + " (raid, theft or untracked deposit)");
                }
                return books;
            }, books -> {
                if (books != physical) {
                    plugin.announce(n, "<yellow>Automatic treasury audit: the vaults hold " + money(n, physical) + " but the books said " + money(n, books) + ". The difference is recorded.</yellow>");
                }
                finish.run();
            }, finish);
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        plugin.db().query(null, c -> Db.rows(c, "SELECT nation_id, balance FROM gov_accounts WHERE kind='wages' AND owner=? AND balance > 0", id.toString()), rows ->
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                Player p = Bukkit.getPlayer(id);
                for (Map<String, Object> r : rows) {
                    Nation n = plugin.nations().get(Db.i(r, "nation_id"));
                    if (p != null && n != null) {
                        Msg.send(p, "<gold>[" + esc(n.group) + "]</gold> <yellow>You have " + money(n, Db.l(r, "balance"))
                            + " waiting for you.</yellow> /salary collect");
                    }
                }
            }, 60L));
    }

    // ------------------------------------------------------------------ commands

    void salaryCommand(CommandSender sender, String[] args) {
        Actor a = Actor.of(sender);
        if (a == null) {
            return;
        }
        String sub = args.length > 0 ? args[0].toLowerCase() : "view";
        if (sub.equals("collect")) {
            Player p = a.ingame();
            if (p == null) {
                return;
            }
            plugin.db().query(sender, c -> Db.rows(c, "SELECT nation_id, balance FROM gov_accounts WHERE kind='wages' AND owner=? AND balance > 0", p.getUniqueId().toString()), rows -> {
                if (rows.isEmpty()) {
                    Msg.ok(sender, "You are not owed anything.");
                    return;
                }
                for (Map<String, Object> r : rows) {
                    Nation n = plugin.nations().get(Db.i(r, "nation_id"));
                    if (n != null) {
                        long owed = Db.l(r, "balance");
                        payOwed(n, p, false, paid -> Msg.send(p, "<gold>[" + esc(n.group) + "]</gold> " + (paid > 0 ? "<green>Collected " + money(n, paid) + ".</green>" : "")
                            + (paid < owed ? " <yellow>" + money(n, owed - paid) + " is still owed; the treasury cannot cover it right now.</yellow>" : "")));
                    }
                }
            });
            return;
        }
        plugin.db().query(sender, c -> Db.rows(c, "SELECT nation_id, balance FROM gov_accounts WHERE kind='wages' AND owner=?", a.getUniqueId().toString()), rows -> {
            StringBuilder out = new StringBuilder("<gold>Your pay</gold>");
            for (Nation n : plugin.nations().all()) {
                if (!n.active()) {
                    continue;
                }
                int gross = grossPay(n).getOrDefault(a.getUniqueId(), 0);
                long owed = rows.stream().filter(r -> Db.i(r, "nation_id") == n.id).mapToLong(r -> Db.l(r, "balance")).sum();
                if (gross > 0 || owed > 0) {
                    out.append("\n<white>").append(esc(n.group)).append("</white> <gray>salary ").append(money(n, gross)).append(" every ")
                        .append(n.number("payroll_period_hours")).append("h, owed now: ").append(money(n, owed));
                }
            }
            Msg.send(sender, out + "\n<gray>/salary collect pays out what you are owed.");
        });
    }

    void payrollCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
        Actor a = Actor.of(sender);
        if (n == null) {
            if (args.length < 2) {
                Msg.usage(sender, "/payroll view <nation>", "/payroll run <nation>  (PAYROLL: pay this period now, if not yet paid)",
                    "/payroll bonus <nation> [role <rule|none>]  (case bonuses; AMEND, or by bill: casepay)",
                    "Salaries are set by law: /bill action <bill> salary <role> <amount>");
            }
            return;
        }
        if (sub.equals("run")) {
            if (plugin.nations().check(a, n, Perm.PAYROLL)) {
                runPayroll(n, sender);
            }
            return;
        }
        if (sub.equals("bonus")) {
            plugin.counsel().bonusCommand(sender, a, n, args);
            return;
        }
        Map<UUID, Integer> gross = grossPay(n);
        plugin.db().query(sender, c -> Db.rows(c, "SELECT owner, balance FROM gov_accounts WHERE nation_id=? AND kind='wages' AND balance<>0 ORDER BY balance DESC LIMIT 20", n.id), owed -> {
            StringBuilder out = new StringBuilder("<gold>Payroll of " + esc(n.group) + "</gold> <gray>every " + n.number("payroll_period_hours") + "h, "
                + (n.flag("payroll_enabled") ? "automatic" : "disabled"));
            salaries(n).forEach((role, amt) -> out.append("\n<white>").append(esc(n.role(role) == null ? role : n.role(role).name)).append("</white> <gray>").append(money(n, amt)));
            plugin.counsel().rules(n).forEach((role, rule) -> out.append("\n<white>").append(esc(n.role(role) == null ? role : n.role(role).name)).append("</white> <gray>case bonus ").append(esc(rule.describe())));
            out.append("\n<gray>Total per payday: <white>").append(money(n, gross.values().stream().mapToInt(Integer::intValue).sum())).append("</white> to ").append(gross.size()).append(" people");
            if (!owed.isEmpty()) {
                out.append("\n<yellow>Owed:</yellow>");
                owed.forEach(r -> out.append(" ").append(esc(Msg.name(Db.s(r, "owner")))).append(" ").append(Db.l(r, "balance")));
            }
            Msg.send(sender, out.toString());
        });
    }

    void treasuryCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        Actor a = Actor.of(sender);
        Nation n = plugin.nations().require(sender, Msg.arg(args, 1));
        if (n == null) {
            if (args.length < 2) {
                Msg.usage(sender, "/treasury view <nation>", "/treasury ledger <nation>", "/treasury deposit <nation> <amount>", "/treasury addvault <nation> [label]  (look at a chest or barrel)",
                    "/treasury removevault <nation>  (look at it)", "/treasury audit <nation>  (count the vaults against the ledger)",
                    "/treasury spend <nation> <player> <amount> <purpose>", "/treasury settle <payer nation> <payee nation> <amount>  (debts between nations)");
            }
            return;
        }
        switch (sub) {
            case "view" -> plugin.db().query(sender, c -> new long[] {
                balance(c, n.id, "cash", ""),
                Db.l(Db.row(c, "SELECT COALESCE(SUM(balance),0) s FROM gov_accounts WHERE nation_id=? AND kind='wages'", n.id), "s"),
                Db.l(Db.row(c, "SELECT COALESCE(SUM(balance),0) s FROM gov_accounts WHERE nation_id=? AND kind='owed_nation'", n.id), "s"),
                Db.l(Db.row(c, "SELECT COALESCE(SUM(amount-paid),0) s FROM gov_tax_bills WHERE nation_id=? AND status IN ('unpaid','delinquent')", n.id), "s"),
                Db.l(Db.row(c, "SELECT COALESCE(SUM(amount-paid),0) s FROM gov_fines WHERE nation_id=? AND payee IS NULL AND status IN ('unpaid','overdue')", n.id), "s")}, v -> {
                long net = v[0] - v[1] - v[2];
                int physical = vaultCount(n);
                Msg.send(sender, "<gold>Treasury of " + esc(n.group) + "</gold>"
                    + "\n<gray>Cash on the books: <white>" + money(n, v[0]) + "</white>  In the vaults right now: <white>" + money(n, physical) + "</white>"
                    + (physical != v[0] ? " <red>(differs; run /treasury audit)</red>" : "")
                    + "\n<gray>Owed to people (wages, refunds, judgments): <white>" + money(n, v[1]) + "</white>  Owed to nations: <white>" + money(n, v[2]) + "</white>"
                    + "\n<gray>Net balance: " + (net < 0 ? "<red>" : "<green>") + money(n, net) + (net < 0 ? " (in debt)" : "") + "</red></green>"
                    + "\n<gray>Receivable: taxes " + money(n, v[3]) + ", fines " + money(n, v[4])
                    + "\n<gray>Vaults: " + vaults.getOrDefault(n.id, List.of()).size() + ", payroll per payday: " + money(n, grossPay(n).values().stream().mapToInt(Integer::intValue).sum()));
            });
            case "deposit" -> {
                Player p = a == null ? null : a.ingame();
                Integer amount = Msg.num(args, 2);
                if (p == null) {
                    return;
                }
                if (amount == null || amount <= 0) {
                    Msg.usage(sender, "/treasury deposit <nation> <amount>  (anyone may pay into a nation's treasury)");
                    return;
                }
                deposit(n, p, amount, "deposit", "Deposit by " + p.getName(), idem("deposit:" + p.getUniqueId()), moved -> {
                    if (moved == 0) {
                        Msg.err(sender, vaults.getOrDefault(n.id, List.of()).isEmpty() ? n.group + " has no treasury vault." : "You have no " + currency(n).name().toLowerCase() + ", or the vaults are full.");
                    } else {
                        Msg.ok(sender, "Deposited " + money(n, moved) + " into the treasury of " + n.group + ".");
                    }
                });
            }
            case "ledger" -> plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_ledger WHERE nation_id=? ORDER BY id DESC LIMIT 15", n.id), rows -> {
                StringBuilder out = new StringBuilder("<gold>Ledger of " + esc(n.group) + "</gold>");
                rows.forEach(r -> out.append("\n<gray>").append(Msg.date(Db.t(r, "created"))).append(" <white>").append(Db.s(r, "kind")).append("</white> ")
                    .append(Db.l(r, "cash_delta") == 0 ? "" : (Db.l(r, "cash_delta") > 0 ? "<green>+" : "<red>") + Db.l(r, "cash_delta") + "</red></green> ")
                    .append(esc(Db.s(r, "memo"))));
                Msg.send(sender, out.toString());
            });
            case "addvault", "removevault" -> {
                Player p = a == null ? null : a.ingame();
                if (p == null || !plugin.nations().check(a, n, Perm.TREASURER)) {
                    return;
                }
                Block b = p.getTargetBlockExact(5);
                if (b == null || !(b.getState() instanceof Container)) {
                    Msg.err(sender, "Look at a chest or barrel within 5 blocks.");
                    return;
                }
                List<Block> list = vaults.computeIfAbsent(n.id, k -> new ArrayList<>());
                boolean exists = list.stream().anyMatch(x -> x.getLocation().equals(b.getLocation()));
                if (sub.equals("addvault") == exists) {
                    Msg.err(sender, exists ? "That is already a vault." : "That is not one of " + n.group + "'s vaults.");
                    return;
                }
                int contents = count(((Container) b.getState()).getInventory(), currency(n));
                String label = Msg.rest(args, 2).isEmpty() ? "vault" : Msg.rest(args, 2);
                if (sub.equals("removevault") && contents > 0 && n.flag("vault_removal_second_official")) {
                    String key = b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
                    Object[] pending = pendingVaultRemoval.get(key);
                    if (pending == null || pending[0].equals(a.getUniqueId()) || System.currentTimeMillis() - (long) pending[1] > 600_000L) {
                        pendingVaultRemoval.put(key, new Object[] {a.getUniqueId(), System.currentTimeMillis()});
                        for (UUID t : plugin.nations().holdersOf(n, Perm.TREASURER)) {
                            if (!t.equals(a.getUniqueId())) {
                                plugin.notices().player(t, n, esc(a.getName()) + " wants to remove a vault holding " + money(n, contents) + ". A second treasurer must confirm within 10 minutes by running /treasury removevault while looking at it.", true);
                            }
                        }
                        Msg.send(sender, "<yellow>This vault holds " + money(n, contents) + ". A second treasurer must confirm the removal within 10 minutes.");
                        return;
                    }
                    pendingVaultRemoval.remove(key);
                }
                if (sub.equals("addvault")) {
                    list.add(b);
                } else {
                    list.removeIf(x -> x.getLocation().equals(b.getLocation()));
                }
                boolean add = sub.equals("addvault");
                enqueue(finish -> async(c -> {
                    Db.update(c, add ? "INSERT INTO gov_vaults (nation_id, world, x, y, z, label) VALUES (?, ?, ?, ?, ?, ?)"
                        : "DELETE FROM gov_vaults WHERE nation_id=? AND world=? AND x=? AND y=? AND z=? AND ? IS NOT NULL", n.id, b.getWorld().getName(), b.getX(), b.getY(), b.getZ(), label);
                    if (contents > 0) {
                        post(c, n.id, idem("vault"), add ? "vault_added" : "vault_removed", a.getUniqueId().toString(), add ? contents : -contents, null, null, 0,
                            (add ? "Vault added with " : "Vault removed with ") + contents + " inside, by " + a.getName());
                    }
                    return null;
                }, x -> finish.run(), finish));
                Msg.ok(sender, (add ? "Vault added" : "Vault removed") + (contents > 0 ? " (" + money(n, contents) + (add ? " counted in." : " taken off the books.") + ")" : "."));
            }
            case "audit" -> {
                if (!plugin.nations().check(a, n, Perm.TREASURER)) {
                    return;
                }
                enqueue(finish -> {
                    int physical = vaultCount(n);
                    async(c -> {
                        long books = balance(c, n.id, "cash", "");
                        if (books != physical) {
                            post(c, n.id, idem("audit"), "audit", a.getUniqueId().toString(), physical - books, null, null, 0,
                                "Audit by " + a.getName() + ": vaults hold " + physical + ", books said " + books + " (raid, theft or untracked deposit)");
                        }
                        return books;
                    }, books -> {
                        Msg.send(sender, books == physical ? "<green>Audit: the vaults match the books (" + money(n, physical) + ")."
                            : "<yellow>Audit: the vaults hold " + money(n, physical) + " but the books said " + money(n, books) + ". The books are corrected and the difference recorded.");
                        if (books != physical) {
                            plugin.announce(n, "<yellow>Treasury audit found a difference of " + money(n, physical - books) + ".</yellow>");
                        }
                        finish.run();
                    }, finish);
                });
            }
            case "spend" -> {
                UUID payee = Msg.uuid(Msg.arg(args, 2));
                Integer amount = Msg.num(args, 3);
                String purpose = Msg.rest(args, 4);
                if (!plugin.nations().check(a, n, Perm.TREASURER)) {
                    return;
                }
                if (payee == null || amount == null || amount <= 0 || purpose.isEmpty()) {
                    Msg.usage(sender, "/treasury spend <nation> <player> <amount> <purpose>");
                    return;
                }
                if (payee.equals(a.getUniqueId()) && !n.flag("treasury_self_payment")) {
                    Msg.err(sender, n.group + " does not let treasurers pay themselves.");
                    return;
                }
                int limit = n.number("spend_limit_per_day");
                enqueue(finish -> async(c -> {
                    long spent = Db.l(Db.row(c, "SELECT COALESCE(SUM(owed_delta),0) s FROM gov_ledger WHERE nation_id=? AND kind='spend' AND created > NOW() - INTERVAL 1 DAY", n.id), "s");
                    if (limit > 0 && spent + amount > limit) {
                        return "The daily spending limit is " + money(n, limit) + "; " + money(n, spent) + " already spent today.";
                    }
                    post(c, n.id, idem("spend"), "spend", payee.toString(), 0, "wages", payee.toString(), amount, purpose + " (by " + a.getName() + ")");
                    return null;
                }, error -> {
                    if (error != null) {
                        Msg.err(sender, error);
                    } else {
                        Msg.ok(sender, "Paid " + money(n, amount) + " to " + Msg.name(payee) + " (owed until they receive it).");
                        payNowOrOwe(n, payee, purpose);
                    }
                    finish.run();
                }, finish));
            }
            case "settle" -> {
                Nation payee = plugin.nations().require(sender, Msg.arg(args, 2));
                Integer amount = Msg.num(args, 3);
                if (payee == null || amount == null || amount <= 0 || !plugin.nations().check(a, n, Perm.TREASURER)) {
                    return;
                }
                enqueue(finish -> async(c -> balance(c, n.id, "owed_nation", String.valueOf(payee.id)), owed -> {
                    int want = (int) Math.min(amount, owed);
                    int escrow = want <= 0 || vaults.getOrDefault(payee.id, List.of()).isEmpty() ? 0 : takeFromVaults(n, want);
                    if (escrow == 0) {
                        Msg.err(sender, owed <= 0 ? n.group + " owes " + payee.group + " nothing." : "No cash to send, or " + payee.group + " has no vault.");
                        finish.run();
                        return;
                    }
                    async(c -> {
                        String key = idem("settle:" + n.id + ":" + payee.id);
                        post(c, n.id, key + ":out", "settlement", String.valueOf(payee.id), -escrow, "owed_nation", String.valueOf(payee.id), -escrow, "Paid to " + payee.group);
                        post(c, payee.id, key + ":in", "settlement", String.valueOf(n.id), escrow, null, null, 0, "Received from " + n.group);
                        return true;
                    }, ok -> {
                        putIntoVaults(payee, escrow);
                        plugin.announce(n, "Paid " + money(n, escrow) + " to " + esc(payee.group) + ".");
                        plugin.announce(payee, "Received " + money(payee, escrow) + " from " + esc(n.group) + ".");
                        finish.run();
                    }, () -> {
                        putIntoVaults(n, escrow);
                        finish.run();
                    });
                }, finish));
            }
            default -> treasuryCommand(sender, new String[0]);
        }
    }

    /** Records that one nation owes another (reparations). */
    void oweNation(Nation debtor, Nation creditor, int amount, String memo) {
        enqueue(finish -> async(c -> post(c, debtor.id, idem("owe:" + creditor.id), "reparations", String.valueOf(creditor.id), 0, "owed_nation", String.valueOf(creditor.id), amount, memo),
            ok -> finish.run(), finish));
    }

    /** Annexation or merger: the absorbed nation's vaults, cash and obligations pass to the survivor. */
    void absorb(Nation from, Nation into) {
        enqueue(finish -> async(c -> {
            Db.update(c, "UPDATE gov_vaults SET nation_id=? WHERE nation_id=?", into.id, from.id);
            long cash = balance(c, from.id, "cash", "");
            if (cash != 0) {
                post(c, from.id, "absorb:" + from.id + ":out", "absorbed", String.valueOf(into.id), -cash, null, null, 0, "Treasury passed to " + into.group);
                post(c, into.id, "absorb:" + from.id + ":in", "absorbed", String.valueOf(from.id), cash, null, null, 0, "Treasury of " + from.group + " received");
            }
            for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_accounts WHERE nation_id=? AND kind='wages' AND balance<>0", from.id)) {
                long owed = Db.l(r, "balance");
                post(c, from.id, "absorbw:" + from.id + ":" + Db.s(r, "owner") + ":out", "absorbed", Db.s(r, "owner"), 0, "wages", Db.s(r, "owner"), -owed, "Obligation passed on");
                post(c, into.id, "absorbw:" + from.id + ":" + Db.s(r, "owner") + ":in", "absorbed", Db.s(r, "owner"), 0, "wages", Db.s(r, "owner"), owed,
                    "Obligation inherited from " + from.group);
            }
            Db.update(c, "UPDATE gov_fines SET nation_id=? WHERE nation_id=? AND status IN ('unpaid','overdue')", into.id, from.id);
            return null;
        }, x -> {
            List<Block> moved = vaults.remove(from.id);
            if (moved != null) {
                vaults.computeIfAbsent(into.id, k -> new ArrayList<>()).addAll(moved);
            }
            finish.run();
        }, finish));
    }

    void fineCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "list";
        Actor a = Actor.of(sender);
        if (a == null) {
            return;
        }
        Integer id = Msg.num(args, 1);
        switch (sub) {
            case "list" -> plugin.db().query(sender, c -> Db.rows(c,
                "SELECT * FROM gov_fines WHERE (player=? OR payee=?) AND status IN ('unpaid','overdue','paid') ORDER BY id DESC LIMIT 20", a.getUniqueId(), a.getUniqueId()), rows -> {
                StringBuilder out = new StringBuilder("<gold>Your debts, judgments and rent</gold>");
                for (Map<String, Object> f : rows) {
                    Nation n = plugin.nations().get(Db.i(f, "nation_id"));
                    if (n == null) {
                        continue;
                    }
                    boolean owe = a.getUniqueId().toString().equals(Db.s(f, "player"));
                    out.append("\n<white>#").append(Db.i(f, "id")).append(" ").append(Db.s(f, "kind")).append("</white> <gray>").append(esc(n.group)).append(": ")
                        .append(owe ? "you owe " + money(n, Db.i(f, "amount") - Db.i(f, "paid")) + " of " + Db.i(f, "amount") + ", " + Db.s(f, "status")
                            : esc(Msg.name(Db.s(f, "player"))) + " owes you " + money(n, Db.i(f, "amount") - Db.i(f, "paid")) + ", " + Db.s(f, "status"));
                }
                Msg.send(sender, out + "\n<gray>Payments to you arrive automatically when you are online, or wait for /salary collect.");
            });
            case "pay" -> {
                Player p = a.ingame();
                if (p == null || id == null) {
                    if (p != null) {
                        Msg.usage(sender, "/fine pay <id> [amount]");
                    }
                    return;
                }
                plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_fines WHERE id=? AND player=? AND status IN ('unpaid','overdue')", id, p.getUniqueId()), f -> {
                    Nation n = f == null ? null : plugin.nations().get(Db.i(f, "nation_id"));
                    if (n == null) {
                        Msg.err(sender, "You have no open debt #" + id + ".");
                        return;
                    }
                    payDebt(sender, p, n, f, Msg.num(args, 2));
                });
            }
            case "collect" -> salaryCommand(sender, new String[] {"collect"});
            case "waive" -> {
                if (id == null) {
                    Msg.usage(sender, "/fine waive <id>");
                    return;
                }
                plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_fines WHERE id=? AND status IN ('unpaid','overdue')", id), f -> {
                    Nation n = f == null ? null : plugin.nations().get(Db.i(f, "nation_id"));
                    if (n == null) {
                        Msg.err(sender, "No open debt #" + id + ".");
                        return;
                    }
                    if (Nations.fenced(sender, n)) {
                        return;
                    }
                    boolean creditor = a.getUniqueId().toString().equals(Db.s(f, "payee"));
                    if (!creditor && !(Db.s(f, "payee") == null && plugin.nations().check(a, n, Perm.PARDON))) {
                        if (Db.s(f, "payee") != null) {
                            Msg.err(sender, "Only the creditor can forgive this debt.");
                        }
                        return;
                    }
                    plugin.db().exec(c -> {
                        Db.update(c, "UPDATE gov_fines SET status='waived' WHERE id=?", id);
                        Db.log(c, n.id, "WAIVED", a.getUniqueId(), Db.u(f, "player"), "Debt #" + id + " waived");
                    });
                    plugin.notices().player(Db.u(f, "player"), n, "Your debt #" + id + " was waived by " + esc(a.getName()) + ".", true);
                    Msg.ok(sender, "Waived.");
                });
            }
            default -> Msg.usage(sender, "/fine list", "/fine pay <id> [amount]  (in game)", "/fine waive <id>", "Money owed to you: /salary collect");
        }
    }

    void bailCommand(CommandSender sender, String[] args) {
        Actor a = Actor.of(sender);
        Player p = a == null ? null : a.ingame();
        Integer caseId = Msg.num(args, 1);
        if (p == null || !"pay".equalsIgnoreCase(Msg.arg(args, 0)) || caseId == null) {
            if (p != null) {
                Msg.usage(sender, "/bail pay <case>");
            }
            return;
        }
        plugin.db().query(sender, c -> Db.row(c, "SELECT * FROM gov_cases WHERE id=? AND defendant=?", caseId, p.getUniqueId()), cs -> {
            Nation n = cs == null ? null : plugin.nations().get(Db.i(cs, "nation_id"));
            Prisons.Confinement conf = plugin.prisons().confinementOf(p.getUniqueId());
            if (n == null || cs.get("bail_amount") == null) {
                Msg.err(sender, "No bail has been set for you in case #" + caseId + ".");
                return;
            }
            if (conf == null || conf.nationId != n.id || !java.util.Objects.equals(conf.caseId,caseId) || !conf.kind.equals("detention")) {
                Msg.err(sender, "You are not being held pending trial.");
                return;
            }
            postBail(n, caseId, p, Db.i(cs, "bail_amount"));
        });
    }

    /** Used by taxes: take what is owed from a player's inventory into the treasury. */
    void collectFrom(Nation n, Player payer, int amount, String kind, String memo, String idemKey, IntConsumer done) {
        deposit(n, payer, amount, kind, memo, idemKey, done);
    }
}
