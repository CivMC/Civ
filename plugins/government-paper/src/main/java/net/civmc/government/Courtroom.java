package net.civmc.government;

import static net.civmc.government.Msg.esc;

import io.papermc.paper.event.player.AsyncChatEvent;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.civmc.government.Nations.Nation;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import vg.civcraft.mc.civchat2.event.GroupChatEvent;

/**
 * Trials held in game. A judge opens a court day where they stand and that place is the courtroom until the day ends.
 * While the judge is there the trial's chat is open and what is said goes on the record; when the judge walks out or
 * logs off the chat closes, and if they stay away the day ends by itself. A trial can take several days.
 */
final class Courtroom implements Listener {

    /** The trial chat every nation gets unless it names a group chat of its own. */
    static final String TRIAL = "trial";
    private static final String SAME = "same:";
    /** The part of a protected witness, whose name stays off the record. */
    private static final String SHIELDED = "a witness";

    static final class Sitting {
        int id;
        int caseId;
        int nationId;
        int day;
        UUID judge;
        String world;
        double x, y, z;
        /** "trial", "same:" and the group everyone was in, the name of the court's group, or "off". */
        String channel;
        long opened;
        long awaySince;
        /** Whether the judge is in the courtroom. Read from chat threads. */
        volatile boolean open;
        volatile Set<UUID> present = Set.of();
        /** Everyone with a part in the trial, and what it is. */
        volatile Map<UUID, String> parties = Map.of();
        final Set<UUID> floor = ConcurrentHashMap.newKeySet();

        boolean speaks(UUID player) {
            return parties.containsKey(player) || floor.contains(player);
        }

        String part(UUID player) {
            return parties.getOrDefault(player, "witness");
        }
    }

    private final GovernmentPlugin plugin;
    private final Map<Integer, Sitting> sittings = new ConcurrentHashMap<>();
    /** Group chats that belong to a court: lower-case group -> nation. */
    private volatile Map<String, Integer> courtGroups = Map.of();
    private int seconds;

    Courtroom(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void load(Connection c) throws SQLException {
        sittings.clear();
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_sittings WHERE ended IS NULL")) {
            Sitting s = new Sitting();
            s.id = Db.i(r, "id");
            s.caseId = Db.i(r, "case_id");
            s.nationId = Db.i(r, "nation_id");
            s.day = Db.i(r, "day");
            s.judge = Db.u(r, "judge");
            s.world = Db.s(r, "world");
            s.x = ((Number) r.get("x")).doubleValue();
            s.y = ((Number) r.get("y")).doubleValue();
            s.z = ((Number) r.get("z")).doubleValue();
            s.channel = Db.s(r, "channel");
            s.opened = s.awaySince = System.currentTimeMillis();
            s.parties = parties(c, s.caseId);
            sittings.put(s.caseId, s);
        }
    }

    void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        if (Bukkit.getPluginManager().isPluginEnabled("CivChat2")) {
            plugin.getServer().getPluginManager().registerEvents(new GroupChat(), plugin);
        }
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    Sitting of(int caseId) {
        return sittings.get(caseId);
    }

    /** Everyone with a part in a case. */
    private static Map<UUID, String> parties(Connection c, int caseId) throws SQLException {
        Map<UUID, String> out = new java.util.LinkedHashMap<>();
        Map<String, Object> cs = Db.row(c, "SELECT * FROM gov_cases WHERE id=?", caseId);
        if (cs == null) {
            return out;
        }
        for (Map<String, Object> w : Db.rows(c, "SELECT subject, detail FROM gov_civic WHERE kind='summon' AND ref_id=? AND subject IS NOT NULL", caseId)) {
            out.put(Db.u(w, "subject"), String.valueOf(Db.s(w, "detail")).startsWith("protected") ? SHIELDED : "witness");
        }
        for (Map<String, Object> j : Db.rows(c, "SELECT player FROM gov_case_jurors WHERE case_id=? AND status='sworn'", caseId)) {
            out.put(Db.u(j, "player"), "juror");
        }
        String[][] named = {{"defendant", "defendant"}, {"counsel", "defense"}, {"prosecutor", Justice.civil(cs) ? "plaintiff" : "prosecution"}, {"judge", "judge"}};
        for (String[] k : named) {
            if (cs.get(k[0]) != null) {
                out.put(Db.u(cs, k[0]), k[1]);
            }
        }
        return Map.copyOf(out);
    }

    /** Opens a court day where the judge stands. */
    void open(Nation n, int caseId, Player judge, String channel, Runnable done) {
        Location at = judge.getLocation();
        Sitting s = new Sitting();
        s.caseId = caseId;
        s.nationId = n.id;
        s.judge = judge.getUniqueId();
        s.world = at.getWorld().getName();
        s.x = at.getX();
        s.y = at.getY();
        s.z = at.getZ();
        s.channel = channel;
        plugin.db().query(judge, c -> {
            s.day = 1 + Db.count(c, "SELECT COALESCE(MAX(day),0) FROM gov_sittings WHERE case_id=?", caseId);
            s.id = Db.insert(c, "INSERT INTO gov_sittings (case_id, nation_id, day, judge, world, x, y, z, channel) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                caseId, n.id, s.day, s.judge, s.world, s.x, s.y, s.z, channel);
            s.parties = parties(c, caseId);
            return s;
        }, x -> {
            s.opened = System.currentTimeMillis();
            s.open = true;
            look(s);
            sittings.put(caseId, s);
            record(s, null, "court", "Court day " + s.day + " opened by Judge " + judge.getName() + ".");
            tell(s, "<white><bold>All rise.</bold></white> <gold>Court day " + s.day + " in case #" + caseId + " is open.</gold>"
                + (channel.equals(TRIAL) ? " <gray>What the parties, witnesses and jurors say here goes to the trial chat." : "")
                + (recorded(s) ? " <gray>It is recorded and shown on the case page." : ""));
            done.run();
        });
    }

    /** Ends the court day, if one is open. */
    void close(int caseId, String why) {
        Sitting s = sittings.remove(caseId);
        if (s == null) {
            return;
        }
        record(s, null, "court", "Court day " + s.day + " ended: " + why + ".");
        plugin.db().exec(c -> Db.update(c, "UPDATE gov_sittings SET ended=CURRENT_TIMESTAMP, reason=? WHERE id=?", why.length() > 120 ? why.substring(0, 120) : why, s.id));
        tell(s, "<gold>Court day " + s.day + " in case #" + caseId + " is over</gold> <gray>(" + esc(why) + "). The trial chat is closed.");
    }

    private void tick() {
        seconds++;
        Map<String, Integer> groups = new java.util.HashMap<>();
        for (Nation n : plugin.nations().all()) {
            String chat = n.setting("court_chat");
            if (n.active() && !Set.of(TRIAL, "same", "off").contains(chat.toLowerCase())) {
                groups.put(chat.toLowerCase(), n.id);
            }
        }
        courtGroups = Map.copyOf(groups);
        long now = System.currentTimeMillis();
        for (Sitting s : sittings.values()) {
            Nation n = plugin.nations().get(s.nationId);
            if (n == null) {
                close(s.caseId, "the nation is gone");
                continue;
            }
            look(s);
            boolean here = s.present.contains(s.judge);
            if (here != s.open) {
                s.open = here;
                s.awaySince = now;
                record(s, null, "court", here ? "The judge returned. The session goes on." : "The judge left. The session is paused.");
                tell(s, here ? "<gold>The judge is back. Trial chat is open again.</gold>"
                    : "<yellow>The judge has left, so trial chat is closed until they return.</yellow> <gray>Nothing said now is on the record.");
            }
            int patience = n.number("court_absence_minutes");
            if (!here && patience > 0 && now - s.awaySince > patience * 60_000L) {
                s.awaySince = now; // asked once, not every second until it is done
                plugin.justice().adjourn(n, s.caseId, null, null, "the judge was away for " + patience + " minutes");
            }
        }
        if (seconds % 5 == 0 && !sittings.isEmpty()) {
            List<Sitting> all = List.copyOf(sittings.values());
            plugin.db().query(null, c -> {
                List<Object[]> out = new ArrayList<>();
                for (Sitting s : all) {
                    Map<String, Object> cs = Db.row(c, "SELECT status, judge FROM gov_cases WHERE id=?", s.caseId);
                    out.add(new Object[] {s, cs == null ? "gone" : Db.s(cs, "status"), cs == null ? null : Db.u(cs, "judge"), parties(c, s.caseId)});
                }
                return out;
            }, rows -> {
                for (Object[] r : rows) {
                    Sitting s = (Sitting) r[0];
                    if (System.currentTimeMillis() - s.opened < 10_000) {
                        continue; // the case may still be on its way into session
                    }
                    @SuppressWarnings("unchecked")
                    Map<UUID, String> parties = (Map<UUID, String>) r[3];
                    s.parties = parties;
                    if (!Set.of("in_session", "verdict").contains(r[1]) || !s.judge.equals(r[2])) {
                        close(s.caseId, !s.judge.equals(r[2]) ? "the judge no longer presides" : r[1].equals("assigned") ? "the session stopped" : "the case is " + String.valueOf(r[1]).replace('_', ' '));
                    }
                }
            });
        }
    }

    /** Sees who is in the courtroom. */
    private void look(Sitting s) {
        World w = Bukkit.getWorld(s.world);
        Nation n = plugin.nations().get(s.nationId);
        if (w == null || n == null) {
            s.present = Set.of();
            return;
        }
        Location bench = new Location(w, s.x, s.y, s.z);
        double radius = n.number("court_radius");
        Set<UUID> in = new java.util.HashSet<>();
        for (Player p : w.getPlayers()) {
            if (p.getLocation().distance(bench) <= radius) {
                in.add(p.getUniqueId());
            }
        }
        s.present = Set.copyOf(in);
    }

    private void tell(Sitting s, String text) {
        Set<UUID> to = new java.util.HashSet<>(s.present);
        to.addAll(s.parties.keySet());
        for (UUID u : to) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) {
                Msg.send(p, text);
            }
        }
    }

    private boolean recorded(Sitting s) {
        Nation n = plugin.nations().get(s.nationId);
        return n != null && n.flag("record_trials");
    }

    /** Adds a line to the transcript. Safe from any thread. */
    private void record(Sitting s, UUID speaker, String part, String text) {
        if (!recorded(s)) {
            return;
        }
        long at = System.currentTimeMillis();
        String line = text.length() > 1000 ? text.substring(0, 1000) : text;
        plugin.db().exec(c -> Db.insert(c, "INSERT INTO gov_transcripts (case_id, sitting_id, speaker, part, line, spoken) VALUES (?, ?, ?, ?, ?, ?)", s.caseId, s.id, part.equals(SHIELDED) ? null : speaker, part, line, at));
    }

    /** Trial chat: what people with a part in the trial say in the courtroom is heard there and written down. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Player p = event.getPlayer();
        UUID me = p.getUniqueId();
        for (Sitting s : sittings.values()) {
            if (!s.channel.equals(TRIAL) || !s.open || !s.present.contains(me) || !s.speaks(me)) {
                continue;
            }
            event.setCancelled(true);
            String text = PlainTextComponentSerializer.plainText().serialize(event.message());
            String line = "<gold>[Case #" + s.caseId + "]</gold> <gray>" + esc(s.part(me)) + "</gray> <white>" + esc(p.getName()) + ": " + esc(text);
            for (UUID u : s.present) {
                Player to = Bukkit.getPlayer(u);
                if (to != null) {
                    Msg.send(to, line);
                }
            }
            record(s, me, s.part(me), text);
            return;
        }
    }

    /** What to do with a message in a group chat: null to leave it alone, "" to let it through and record it, or why it is refused. */
    static String gate(boolean courtGroup, List<Sitting> here, UUID speaker) {
        if (here.isEmpty()) {
            return courtGroup ? "Court chat is closed. It opens when a judge starts a court day: /case start <id>" : null;
        }
        List<Sitting> mine = here.stream().filter(s -> s.speaks(speaker)).toList();
        if (mine.isEmpty()) {
            return courtGroup ? "Only people in the trial can speak in court chat. The judge can give you the floor." : null;
        }
        if (mine.stream().noneMatch(s -> s.open)) {
            return "Court chat is closed until the judge is back in the courtroom.";
        }
        return "";
    }

    /** Kept apart because it needs CivChat2, which a server may not have. */
    private final class GroupChat implements Listener {
        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onGroupChat(GroupChatEvent event) {
            Player p = event.getPlayer();
            UUID me = p.getUniqueId();
            Integer nation = courtGroups.get(event.getGroup().toLowerCase());
            List<Sitting> here = sittings.values().stream().filter(s -> nation != null ? s.nationId == nation && s.channel.equalsIgnoreCase(event.getGroup())
                : s.channel.equalsIgnoreCase(SAME + event.getGroup())).toList();
            String verdict = gate(nation != null, here, me);
            if (verdict == null) {
                return;
            }
            if (!verdict.isEmpty()) {
                event.setCancelled(true);
                Msg.err(p, verdict);
                return;
            }
            // With two trials at once, the words belong to the one whose courtroom the speaker is in.
            List<Sitting> mine = here.stream().filter(s -> s.open && s.speaks(me)).toList();
            Sitting s = mine.stream().filter(x -> x.present.contains(me)).findFirst().orElse(mine.size() == 1 && nation != null ? mine.get(0) : null);
            if (s != null) {
                record(s, me, s.part(me), event.getMessage());
            }
        }
    }
}
