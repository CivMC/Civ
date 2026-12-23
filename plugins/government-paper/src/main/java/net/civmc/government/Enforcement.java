package net.civmc.government;

import static net.civmc.government.Msg.esc;

import com.devotedmc.ExilePearl.ExilePearl;
import com.devotedmc.ExilePearl.event.PlayerPearledEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.UUID;
import net.civmc.government.Nations.Nation;
import net.civmc.government.Nations.Perm;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Slime;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityUnleashEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerUnleashEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * Handcuffs. An officer (ARREST) runs /arrest, then right-clicks a player within reach. The suspect is leashed to the
 * officer and dragged along; they cannot attack anyone, build, use blocks or pearl away. Walking them into one of the
 * nation's cells detains them automatically (or use /detain). If they are not in a cell within cuff_max_minutes the
 * cuffs come off on their own and that officer cannot cuff them again for rearrest_cooldown_minutes. Cuffs also come
 * off if the officer gets too far away, dies or logs out. A suspect who logs out while cuffed is recorded as having
 * fled custody.
 *
 * <p>Players cannot be leashed in vanilla, so the lead is tied to an invisible, invulnerable slime that follows the
 * suspect's head every tick.
 */
final class Enforcement implements Listener {

    private static final String ANCHOR_TAG = "civgov_cuff";
    private static final long ARM_MILLIS = 10_000;
    private static final double BREAK_DISTANCE = 20;
    private static final double SLACK = 3.5;

    private static final class Cuff {
        UUID officer;
        UUID target;
        int nationId;
        Slime anchor;
        long since;
    }

    private record Armed(int nationId, long until, int incident) {
    }

    private final GovernmentPlugin plugin;
    private final Map<UUID, Cuff> cuffs = new ConcurrentHashMap<>();
    private final Map<UUID, Armed> armed = new HashMap<>();
    /** "officer:target" -> time the officer may cuff that target again. */
    private final Map<String, Long> cooldowns = new HashMap<>();

    Enforcement(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 2L, 2L);
        for (org.bukkit.World w : Bukkit.getWorlds()) {
            for (Entity e : w.getEntities()) {
                if (e.getScoreboardTags().contains(ANCHOR_TAG)) {
                    e.remove();
                }
            }
        }
    }

    void shutdown() {
        cuffs.values().forEach(c -> c.anchor.remove());
        cuffs.clear();
    }

    boolean heldBy(Nation n, UUID u) {
        Cuff c = cuffs.get(u);
        return c != null && c.nationId == n.id;
    }

    boolean isCuffed(UUID player) {
        return cuffs.containsKey(player);
    }

    private Cuff cuffHeldBy(UUID officer) {
        for (Cuff c : cuffs.values()) {
            if (c.officer.equals(officer)) {
                return c;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ commands

    void arrestCommand(CommandSender sender, String[] args) {
        Actor a = Actor.of(sender);
        Player p = a == null ? null : a.ingame();
        if (p == null) {
            return;
        }
        Nation n = args.length > 0 ? plugin.nations().require(sender, args[0]) : plugin.nations().onlyNationWith(p.getUniqueId(), Perm.ARREST);
        if (n == null) {
            if (args.length == 0) {
                Msg.err(sender, "Name the nation you are arresting for: /arrest <nation>");
            }
            return;
        }
        if (!plugin.nations().has(n, p.getUniqueId(), Perm.ARREST) && !plugin.nations().check(a, n, Perm.MILITARY)) {
            return;
        }
        if (!n.flag("cuffs_enabled")) {
            Msg.err(sender, n.group + "'s police do not use handcuffs. Arrests are made by pearling.");
            return;
        }
        if (cuffHeldBy(p.getUniqueId()) != null) {
            Msg.err(sender, "You already have someone in cuffs.");
            return;
        }
        Integer incident = Msg.num(args, 1);
        armed.put(p.getUniqueId(), new Armed(n.id, System.currentTimeMillis() + ARM_MILLIS, incident == null ? 0 : incident));
        Msg.send(sender, "<gold>Cuffs ready.</gold> <gray>Right-click the suspect within 10 seconds." + (n.flag("arrest_needs_warrant")
            ? " " + esc(n.group) + " requires an active warrant" + (n.flag("probable_cause") ? ", unless you saw them strike first (probable cause)." : ".") : ""));
    }

    void uncuffCommand(CommandSender sender, String[] args) {
        Actor a = Actor.of(sender);
        Player p = a == null ? null : a.ingame();
        if (p == null) {
            return;
        }
        Cuff c = cuffHeldBy(p.getUniqueId());
        if (c == null) {
            Msg.err(sender, "You have nobody in cuffs.");
            return;
        }
        uncuff(c.target, "released by " + p.getName());
    }

    void detainCommand(CommandSender sender, String[] args) {
        Actor a = Actor.of(sender);
        Player p = a == null ? null : a.ingame();
        if (p == null) {
            return;
        }
        Cuff c = cuffHeldBy(p.getUniqueId());
        Nation n = c == null ? null : plugin.nations().get(c.nationId);
        if (n == null) {
            Msg.err(sender, "Cuff a suspect first, then /detain <cell>.");
            return;
        }
        Prisons.Cell cell = plugin.prisons().cell(n, Msg.arg(args, 0));
        if (cell == null) {
            Msg.err(sender, "No such cell. See /prison cells " + n.group);
            return;
        }
        UUID target = c.target;
        uncuff(target, "taken to " + cell.name);
        plugin.prisons().confine(n, null, target, cell, 0, "any", "detention", p.getUniqueId());
    }

    void escortCommand(CommandSender sender, String[] args) {
        Actor a = Actor.of(sender);
        Player p = a == null ? null : a.ingame();
        if (p == null) {
            return;
        }
        UUID target = Msg.uuid(Msg.arg(args, 0));
        Player t = target == null ? null : Bukkit.getPlayer(target);
        Prisons.Confinement conf = target == null ? null : plugin.prisons().confinementOf(target);
        Nation n = conf == null ? null : plugin.nations().get(conf.nationId);
        if (t == null || n == null || !conf.kind.equals("detention")) {
            Msg.err(sender, "You can escort an online detainee (not a sentenced prisoner): /escort <player>");
            return;
        }
        if (!plugin.nations().check(a, n, Perm.ARREST)) {
            return;
        }
        if (!t.getWorld().equals(p.getWorld()) || t.getLocation().distance(p.getLocation()) > 6) {
            Msg.err(sender, "Stand next to the detainee's cell.");
            return;
        }
        plugin.prisons().release(conf.id, "escorted out by " + p.getName());
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (t.isOnline() && p.isOnline()) {
                t.teleport(p.getLocation(), PlayerTeleportEvent.TeleportCause.PLUGIN);
                cuff(p, t, n, "escort", 0);
            }
        }, 2L);
    }

    // ------------------------------------------------------------------ cuffing

    private void cuff(Player officer, Player target, Nation n, String how, int incident) {
        Slime anchor = target.getWorld().spawn(anchorSpot(target), Slime.class, s -> {
            s.setSize(1);
            s.setInvisible(true);
            s.setAI(false);
            s.setSilent(true);
            s.setInvulnerable(true);
            s.setGravity(false);
            s.setCollidable(false);
            s.setPersistent(false);
            s.addScoreboardTag(ANCHOR_TAG);
            s.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, PotionEffect.INFINITE_DURATION, 0, false, false));
        });
        anchor.setLeashHolder(officer);
        Cuff c = new Cuff();
        c.officer = officer.getUniqueId();
        c.target = target.getUniqueId();
        c.nationId = n.id;
        c.anchor = anchor;
        c.since = System.currentTimeMillis();
        cuffs.put(target.getUniqueId(), c);
        if (!how.equals("escort")) plugin.civic().courts.arrest(n,officer,target,how,incident);
        plugin.justice().executeWarrants(n, target.getUniqueId(), officer.getUniqueId());
        plugin.db().exec(db -> Db.log(db, n.id, "ARREST", officer.getUniqueId(), target.getUniqueId(),
            Msg.name(target.getUniqueId()) + " cuffed by " + officer.getName() + " (" + how + ")"));
        Msg.send(target, "<red><bold>You are under arrest</bold></red> <gray>by " + esc(officer.getName()) + " for " + esc(n.group) + ".");
        Msg.send(officer, "<green>" + esc(target.getName()) + " is in cuffs.</green> <gray>Walk them into a cell to detain them (or /detain <cell>). "
            + "The cuffs come off by themselves after " + n.number("cuff_max_minutes") + " minutes.");
    }

    void uncuff(UUID target, String reason) {
        Cuff c = cuffs.remove(target);
        if (c == null) {
            return;
        }
        c.anchor.remove();
        Nation n = plugin.nations().get(c.nationId);
        if (n != null && !reason.startsWith("taken to ") && !reason.startsWith("brought into "))
            plugin.civic().courts.closeIntake(n,target,0);
        Msg.send(c.target, "<yellow>Your cuffs are off (" + esc(reason) + ").");
        Msg.send(c.officer, "<yellow>" + esc(Msg.name(c.target)) + " is out of cuffs (" + esc(reason) + ").");
    }

    private static Location anchorSpot(Player target) {
        return target.getLocation().add(0, 2.3, 0);
    }

    private void tick() {
        for (Cuff c : cuffs.values().toArray(new Cuff[0])) {
            Player officer = Bukkit.getPlayer(c.officer);
            Player target = Bukkit.getPlayer(c.target);
            if (officer == null || target == null || officer.isDead() || target.isDead()) {
                uncuff(c.target, officer == null || officer.isDead() ? "officer gone" : "suspect gone");
                continue;
            }
            if (!officer.getWorld().equals(target.getWorld()) || officer.getLocation().distance(target.getLocation()) > BREAK_DISTANCE) {
                uncuff(c.target, "the lead snapped");
                continue;
            }
            if (!c.anchor.isValid()) {
                c.anchor = target.getWorld().spawn(anchorSpot(target), Slime.class, s -> {
                    s.setSize(1);
                    s.setInvisible(true);
                    s.setAI(false);
                    s.setInvulnerable(true);
                    s.setGravity(false);
                    s.setPersistent(false);
                    s.addScoreboardTag(ANCHOR_TAG);
                });
            }
            Nation n = plugin.nations().get(c.nationId);
            if (n != null && System.currentTimeMillis() - c.since > n.number("cuff_max_minutes") * 60_000L) {
                cooldowns.put(c.officer + ":" + c.target, System.currentTimeMillis() + n.number("rearrest_cooldown_minutes") * 60_000L);
                uncuff(c.target, "held " + n.number("cuff_max_minutes") + " minutes without being jailed");
                plugin.db().exec(db -> Db.log(db, n.id, "CUFF_TIMEOUT", c.officer, c.target, Msg.name(c.target) + " released: custody time limit"));
                continue;
            }
            Prisons.Cell cell = n == null ? null : plugin.prisons().cellAt(n, target.getLocation());
            if (cell != null) {
                uncuff(c.target, "brought into " + cell.name);
                plugin.prisons().confine(n, null, c.target, cell, 0, "any", "detention", c.officer);
                Msg.send(officer, "<green>" + esc(target.getName()) + " is detained in " + esc(cell.name) + ".</green> <gray>File charges within "
                    + n.number("detention_max_hours") + "h: /case file " + esc(n.group) + " " + esc(target.getName()));
                continue;
            }
            c.anchor.teleport(anchorSpot(target));
            if (!c.anchor.isLeashed()) {
                c.anchor.setLeashHolder(officer);
            }
            double dist = officer.getLocation().distance(target.getLocation());
            double slack = n == null ? SLACK : Math.max(1.5, n.number("cuff_leash_length"));
            if (dist > slack) {
                Vector pull = officer.getLocation().toVector().subtract(target.getLocation().toVector()).normalize()
                    .multiply(Math.min(1.2, (dist - slack) * 0.3));
                pull.setY(Math.max(pull.getY(), target.isOnGround() && officer.getLocation().getY() > target.getLocation().getY() + 0.5 ? 0.42 : pull.getY()));
                target.setVelocity(pull);
            }
        }
        long now = System.currentTimeMillis();
        armed.values().removeIf(a -> a.until() < now);
        cooldowns.values().removeIf(until -> until < now);
    }

    // ------------------------------------------------------------------ events

    @EventHandler(priority = EventPriority.HIGH)
    public void onRightClickPlayer(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !(event.getRightClicked() instanceof Player target)) {
            return;
        }
        Player officer = event.getPlayer();
        Armed a = armed.get(officer.getUniqueId());
        if (a == null || a.until() < System.currentTimeMillis()) {
            return;
        }
        event.setCancelled(true);
        armed.remove(officer.getUniqueId());
        Nation n = plugin.nations().get(a.nationId());
        War.Conflict war = n == null ? null : plugin.war().enemyOf(n, target.getUniqueId());
        boolean wartime = war != null && n.flag("war_arrest_enemies");
        if (n == null || !(plugin.nations().has(n, officer.getUniqueId(), Perm.ARREST) || (wartime && plugin.nations().has(n, officer.getUniqueId(), Perm.MILITARY)))) {
            if (n != null) {
                Msg.err(officer, plugin.nations().has(n, officer.getUniqueId(), Perm.MILITARY) ? "Soldiers can only cuff enemy citizens in wartime." : "You cannot make arrests.");
            }
            return;
        }
        if (cuffs.containsKey(target.getUniqueId()) || cuffs.containsKey(officer.getUniqueId()) || plugin.prisons().isConfined(target.getUniqueId())) {
            Msg.err(officer, "They are already in custody (or you are).");
            return;
        }
        Long until = cooldowns.get(officer.getUniqueId() + ":" + target.getUniqueId());
        if (until != null && until > System.currentTimeMillis()) {
            Msg.err(officer, "You held " + target.getName() + " too long without jailing them; you can cuff them again in "
                + Msg.dur((until - System.currentTimeMillis()) / 1000) + ".");
            return;
        }
        if (!wartime && n.setting("arrest_jurisdiction").equals("own_land") && !plugin.land().onNationLand(n, target.getLocation())) {
            Msg.err(officer, target.getName() + " is not on " + n.group + "'s registered land; your arrest powers end at its borders (request extradition instead).");
            return;
        }
        if (plugin.civic().foreign.immune(n, target.getUniqueId())) {
            Msg.err(officer, "This accredited envoy has diplomatic immunity.");
            return;
        }
        String cycling = wartime ? null : plugin.prisons().redetentionProblem(n, target.getUniqueId());
        if (cycling != null) {
            Msg.err(officer, cycling);
            return;
        }
        int incident = a.incident();
        String basis = null;
        if (!wartime && n.flag("arrest_needs_warrant") && !plugin.justice().hasWarrant(n, target.getUniqueId())) {
            // Probable cause: an officer who saw this person strike first may arrest them without a warrant, once, soon after.
            int seen = plugin.incidents().probableCause(n, officer.getUniqueId(), target.getUniqueId(), incident);
            if (seen == 0) {
                Msg.err(officer, target.getName() + " has no active warrant from " + n.group + "."
                    + (n.flag("probable_cause") ? " Without one you may only arrest someone you saw strike first, within "
                    + Math.clamp(n.number("probable_cause_seconds"), 1, 600) + "s." : " A judge must issue one first."));
                return;
            }
            incident = seen;
            basis = "probable cause (incident #" + seen + ")";
        }
        String propertyProblem = wartime ? null : propertyCheck(n, officer, target);
        cuff(officer, target, n, wartime ? "wartime arrest of an enemy citizen (war #" + war.id + ")" : basis != null ? "arrest on " + basis
            : propertyProblem == null ? "arrest" : "arrest WITHOUT the required warrant", incident);
        if (propertyProblem != null) {
            // Allowed, but on the record: courts see it, and the defense can move to suppress.
            plugin.db().exec(db -> Db.log(db, n.id, "WARRANTLESS_ENTRY", officer.getUniqueId(), target.getUniqueId(), officer.getName() + " arrested "
                + target.getName() + " on private property without the required warrant (" + propertyProblem + ")"));
            Msg.send(officer, "<yellow>This arrest was made on private property without the required warrant. It is on the record for the court.");
            Msg.send(target, "<yellow>You were arrested on private property without the required warrant. This is on the record; your defense can raise it in court.");
            for (UUID judge : plugin.nations().holdersOf(n, Perm.JUDGE)) {
                plugin.notices().player(judge, n, "Warrantless arrest on private property: " + esc(officer.getName()) + " arrested " + esc(target.getName()) + ".", false);
            }
        }
    }

    /**
     * Whether an arrest on someone's registered private plot lacks the warrant the constitution requires (null if lawful).
     * It looks at where the officer and the suspect stand, not at doors. A warrantless arrest still happens, but it is
     * recorded so the court knows.
     */
    private String propertyCheck(Nation n, Player officer, Player target) {
        String rule = n.setting("arrest_on_private_property");
        if (rule.equals("allowed")) {
            return null;
        }
        for (Location where : new Location[] {target.getLocation(), officer.getLocation()}) {
            Land.Plot plot = plugin.land().plotAt(where);
            if (plot == null || !plot.isPrivate() || plugin.land().belongsTo(plot, officer.getUniqueId())) {
                continue;
            }
            boolean ok = rule.equals("warrant") ? plugin.justice().hasWarrant(n, target.getUniqueId()) : plugin.justice().hasSearchWarrant(n, plot.id);
            if (!ok) {
                return "plot #" + plot.id + " of " + plugin.land().ownerName(plot) + ", which needs " + (rule.equals("warrant") ? "an arrest warrant" : "a search warrant for the plot");
            }
        }
        return null;
    }

    @EventHandler(ignoreCancelled = true)
    public void onArmedEntry(PlayerMoveEvent event) {
        if (event.getFrom().getBlockX() == event.getTo().getBlockX() && event.getFrom().getBlockZ() == event.getTo().getBlockZ()) {
            return;
        }
        Player p = event.getPlayer();
        Armed a = armed.get(p.getUniqueId());
        Cuff held = cuffHeldBy(p.getUniqueId());
        if (a == null && held == null) {
            return;
        }
        Nation n = plugin.nations().get(a != null ? a.nationId() : held.nationId);
        Land.Plot to = plugin.land().plotAt(event.getTo());
        if (n == null || !n.flag("armed_entry_warning") || to == null || !to.isPrivate() || to == plugin.land().plotAt(event.getFrom())
            || plugin.land().belongsTo(to, p.getUniqueId()) || n.setting("arrest_on_private_property").equals("allowed")) {
            return;
        }
        Msg.send(p, "<yellow>You are entering private property (plot #" + to.id + ", " + esc(plugin.land().ownerName(to)) + "). "
            + (n.setting("arrest_on_private_property").equals("warrant") ? "An arrest here without an arrest warrant" : "An arrest here without a search warrant for the plot")
            + " will be recorded as warrantless for the court.");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (event.getEntity().getScoreboardTags().contains(ANCHOR_TAG)) {
            event.setCancelled(true);
            return;
        }
        Entity damager = event.getDamager();
        if (damager instanceof Projectile proj && proj.getShooter() instanceof Player shooter) {
            damager = shooter;
        }
        if (!(damager instanceof Player attacker)) {
            return;
        }
        if (cuffs.containsKey(attacker.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Cuff c = cuffs.get(event.getPlayer().getUniqueId());
        Nation n = c == null ? null : plugin.nations().get(c.nationId);
        if (n != null && !n.flag("cuffed_can_chat")) {
            event.setCancelled(true);
            Msg.err(event.getPlayer(), "You cannot speak while in " + n.group + "'s custody.");
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onAnchorDamage(EntityDamageEvent event) {
        if (event.getEntity().getScoreboardTags().contains(ANCHOR_TAG)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onUnleash(EntityUnleashEvent event) {
        if (event.getEntity().getScoreboardTags().contains(ANCHOR_TAG)) {
            event.setDropLeash(false);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlayerUnleash(PlayerUnleashEntityEvent event) {
        if (event.getEntity().getScoreboardTags().contains(ANCHOR_TAG)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (cuffs.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (cuffs.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getClickedBlock() != null && cuffs.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        PlayerTeleportEvent.TeleportCause cause = event.getCause();
        if ((cause == PlayerTeleportEvent.TeleportCause.ENDER_PEARL || cause == PlayerTeleportEvent.TeleportCause.CONSUMABLE_EFFECT)
            && cuffs.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        armed.remove(id);
        Cuff asTarget = cuffs.get(id);
        if (asTarget != null) {
            Nation n = plugin.nations().get(asTarget.nationId);
            uncuff(id, "logged out");
            if (n != null) {
                plugin.db().exec(db -> Db.log(db, n.id, "FLED_CUSTODY", id, asTarget.officer, event.getPlayer().getName() + " logged out while in cuffs"));
                plugin.announce(n, "<red>" + esc(event.getPlayer().getName()) + " fled custody by logging out.</red>");
            }
        }
        Cuff asOfficer = cuffHeldBy(id);
        if (asOfficer != null) {
            uncuff(asOfficer.target, "officer logged out");
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        UUID id = event.getEntity().getUniqueId();
        uncuff(id, "died");
        Cuff asOfficer = cuffHeldBy(id);
        if (asOfficer != null) {
            uncuff(asOfficer.target, "officer died");
        }
    }

    /** Pearling still works the Civ way: an officer pearling someone they have a warrant for counts as the arrest. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPearled(PlayerPearledEvent event) {
        ExilePearl pearl = event.getPearl();
        UUID target = pearl.getPlayerId();
        UUID killer = pearl.getKillerId();
        uncuff(target, "pearled");
        if (killer == null) {
            return;
        }
        for (Nation n : plugin.nations().all()) {
            if (n.ratified && plugin.justice().hasWarrant(n, target) && plugin.nations().has(n, killer, Perm.ARREST)) {
                plugin.justice().executeWarrants(n, target, killer);
                plugin.db().exec(db -> Db.log(db, n.id, "ARREST", killer, target, Msg.name(target) + " pearled under warrant by " + Msg.name(killer)));
                plugin.announce(n, "<white>" + esc(Msg.name(target)) + "</white> was pearled under warrant by " + esc(Msg.name(killer)) + ".");
            }
        }
    }
}
