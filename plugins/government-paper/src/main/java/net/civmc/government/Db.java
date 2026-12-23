package net.civmc.government;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import vg.civcraft.mc.civmodcore.dao.ManagedDatasource;

/**
 * Database access. Queries run off the main thread; results come back to the main thread so game state is only
 * touched there. Rows are returned as maps keyed by lower-case column name.
 */
final class Db {

    interface SqlTask {
        void run(Connection c) throws SQLException;
    }

    interface SqlFn<T> {
        T apply(Connection c) throws SQLException;
    }

    private final GovernmentPlugin plugin;
    private final ManagedDatasource source;

    Db(GovernmentPlugin plugin, ManagedDatasource source) {
        this.plugin = plugin;
        this.source = source;
    }

    /** Runs fn asynchronously, then hands its result to onMain on the main thread. */
    <T> void query(CommandSender who, SqlFn<T> fn, Consumer<T> onMain) {
        // Sees everything that was written before it was asked.
        java.util.concurrent.CompletableFuture<Void> before = written;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            before.join();
            T result;
            try (Connection c = source.getConnection()) {
                result = fn.apply(c);
            } catch (SQLException e) {
                plugin.getLogger().log(Level.SEVERE, "Government database error", e);
                Msg.err(who, "Database error, try again later.");
                return;
            }
            if (onMain != null) {
                Bukkit.getScheduler().runTask(plugin, () -> onMain.accept(result));
            }
        });
    }

    /** Fire-and-forget write. */
    void exec(SqlTask task) {
        java.util.concurrent.CompletableFuture<Void> done = new java.util.concurrent.CompletableFuture<>();
        synchronized (writes) {
            written = done;
            writes.execute(() -> {
                try (Connection c = source.getConnection()) {
                    task.run(c);
                } catch (SQLException | RuntimeException e) {
                    plugin.getLogger().log(Level.SEVERE, "Government database error", e);
                } finally {
                    done.complete(null);
                }
            });
        }
    }

    /**
     * Writes happen one after another in the order they were asked for. Each used to run on a thread of its own, so of two
     * quick changes to the same thing the first could be saved last.
     */
    private final java.util.concurrent.ExecutorService writes = java.util.concurrent.Executors.newSingleThreadExecutor(r -> new Thread(r, "government-writes"));
    private volatile java.util.concurrent.CompletableFuture<Void> written = java.util.concurrent.CompletableFuture.completedFuture(null);

    /** Finishes the writes that are still waiting. */
    void close() {
        writes.shutdown();
        try {
            if (!writes.awaitTermination(20, java.util.concurrent.TimeUnit.SECONDS)) {
                plugin.getLogger().severe("Some government records were not saved in time.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** One transaction, including any ledger postings made by the operation. */
    static <T> T transaction(Connection db, SqlFn<T> op) throws SQLException {
        if (!db.getAutoCommit()) return op.apply(db);
        db.setAutoCommit(false);
        try {
            T result = op.apply(db);
            db.commit();
            return result;
        } catch (SQLException | RuntimeException failure) {
            db.rollback();
            throw failure;
        } finally {
            db.setAutoCommit(true);
        }
    }

    /** Synchronous access, only for startup and shutdown. */
    <T> T now(SqlFn<T> fn) throws SQLException {
        try (Connection c = source.getConnection()) {
            return fn.apply(c);
        }
    }

    // ------------------------------------------------------------------ statement helpers

    static PreparedStatement prepare(Connection c, String sql, boolean keys, Object... params) throws SQLException {
        PreparedStatement ps = keys ? c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS) : c.prepareStatement(sql);
        for (int i = 0; i < params.length; i++) {
            Object p = params[i];
            ps.setObject(i + 1, p instanceof UUID u ? u.toString() : p instanceof Enum<?> e ? e.name() : p);
        }
        return ps;
    }

    /**
     * When two people save at the same moment, the database may refuse one of them and undo what it did ("deadlock").
     * A statement on its own was then not carried out at all, so it is simply tried again. Inside a transaction the
     * earlier statements are gone too, so there the whole transaction has to be repeated by whoever began it.
     */
    private static <T> T patiently(Connection c, boolean alone, SqlFn<T> work) throws SQLException {
        for (int tries = 1; ; tries++) {
            try {
                return work.apply(c);
            } catch (java.sql.SQLTransactionRollbackException e) {
                if (!alone || tries == 6) {
                    throw e;
                }
                java.util.concurrent.locks.LockSupport.parkNanos(java.util.concurrent.ThreadLocalRandom.current().nextLong(2, 20L * tries) * 1_000_000L);
            }
        }
    }

    /** A transaction that is repeated when the database refuses it. Only for work that changes nothing but the database. */
    static <T> T repeatable(Connection db, SqlFn<T> op) throws SQLException {
        return patiently(db, db.getAutoCommit(), c -> transaction(c, op));
    }

    static int update(Connection c, String sql, Object... params) throws SQLException {
        return patiently(c, c.getAutoCommit(), x -> {
            try (PreparedStatement ps = prepare(x, sql, false, params)) {
                return ps.executeUpdate();
            }
        });
    }

    static int insert(Connection c, String sql, Object... params) throws SQLException {
        return patiently(c, c.getAutoCommit(), x -> {
            try (PreparedStatement ps = prepare(x, sql, true, params)) {
                ps.executeUpdate();
                ResultSet keys = ps.getGeneratedKeys();
                return keys.next() ? keys.getInt(1) : -1;
            }
        });
    }

    static int count(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = prepare(c, sql, false, params)) {
            ResultSet rs = ps.executeQuery();
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    static List<Map<String, Object>> rows(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = prepare(c, sql, false, params)) {
            ResultSet rs = ps.executeQuery();
            ResultSetMetaData meta = rs.getMetaData();
            List<Map<String, Object>> out = new ArrayList<>();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    row.put(meta.getColumnLabel(i).toLowerCase(), rs.getObject(i));
                }
                out.add(row);
            }
            return out;
        }
    }

    static Map<String, Object> row(Connection c, String sql, Object... params) throws SQLException {
        List<Map<String, Object>> rows = rows(c, sql, params);
        return rows.isEmpty() ? null : rows.get(0);
    }

    static void log(Connection c, Integer nation, String type, UUID actor, UUID subject, String details) throws SQLException {
        update(c, "INSERT INTO gov_log (nation_id, type, actor, subject, details) VALUES (?, ?, ?, ?, ?)",
            nation, type, actor, subject, details.length() > 1000 ? details.substring(0, 1000) : details);
    }

    // ------------------------------------------------------------------ row readers

    static int i(Map<String, Object> row, String key) {
        Object v = row.get(key);
        return v == null ? 0 : v instanceof Boolean b ? (b ? 1 : 0) : ((Number) v).intValue();
    }

    static long l(Map<String, Object> row, String key) {
        Object v = row.get(key);
        return v == null ? 0 : ((Number) v).longValue();
    }

    static String s(Map<String, Object> row, String key) {
        Object v = row.get(key);
        return v == null ? null : v.toString();
    }

    static UUID u(Map<String, Object> row, String key) {
        String v = s(row, key);
        return v == null ? null : UUID.fromString(v);
    }

    static boolean b(Map<String, Object> row, String key) {
        return i(row, key) != 0;
    }

    static Timestamp t(Map<String, Object> row, String key) {
        Object v = row.get(key);
        return v instanceof Timestamp ts ? ts : v instanceof java.time.LocalDateTime ldt ? Timestamp.valueOf(ldt) : null;
    }

    // ------------------------------------------------------------------ schema

    void registerMigrations() {
        source.registerMigration(1, false,
            "CREATE TABLE gov_nations (id INT AUTO_INCREMENT PRIMARY KEY, grp VARCHAR(64) NOT NULL UNIQUE, gov_type VARCHAR(32) NOT NULL,"
                + " founder CHAR(36) NOT NULL, ratified BOOLEAN NOT NULL DEFAULT FALSE, created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)",
            "CREATE TABLE gov_settings (nation_id INT NOT NULL, k VARCHAR(48) NOT NULL, v VARCHAR(256) NOT NULL, PRIMARY KEY (nation_id, k))",
            "CREATE TABLE gov_roles (nation_id INT NOT NULL, name VARCHAR(32) NOT NULL, appointed_by VARCHAR(48) NOT NULL, eligible_role VARCHAR(32) NULL,"
                + " remove_on_conviction BOOLEAN NOT NULL DEFAULT TRUE, seats INT NOT NULL DEFAULT 0, PRIMARY KEY (nation_id, name))",
            "CREATE TABLE gov_role_perms (nation_id INT NOT NULL, role VARCHAR(32) NOT NULL, perm VARCHAR(32) NOT NULL, PRIMARY KEY (nation_id, role, perm))",
            "CREATE TABLE gov_role_holders (nation_id INT NOT NULL, role VARCHAR(32) NOT NULL, player CHAR(36) NOT NULL,"
                + " since TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY (nation_id, role, player))",
            "CREATE TABLE gov_bills (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, title VARCHAR(128) NOT NULL, preamble TEXT NULL,"
                + " sponsor CHAR(36) NOT NULL, status VARCHAR(16) NOT NULL, assent_deadline TIMESTAMP NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, decided TIMESTAMP NULL, INDEX (nation_id))",
            "CREATE TABLE gov_bill_actions (id INT AUTO_INCREMENT PRIMARY KEY, bill_id INT NOT NULL, type VARCHAR(16) NOT NULL,"
                + " arg1 VARCHAR(64) NULL, arg2 VARCHAR(256) NULL, INDEX (bill_id))",
            "CREATE TABLE gov_sections (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, bill_id INT NOT NULL, code VARCHAR(32) NOT NULL,"
                + " title VARCHAR(64) NOT NULL, heading VARCHAR(128) NOT NULL, body TEXT NOT NULL, min_days INT NOT NULL, max_days INT NOT NULL,"
                + " min_fine INT NOT NULL DEFAULT 0, max_fine INT NOT NULL DEFAULT 0, status VARCHAR(16) NOT NULL, INDEX (nation_id, code))",
            "CREATE TABLE gov_proposals (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, type VARCHAR(16) NOT NULL, arg1 VARCHAR(64) NULL,"
                + " arg2 VARCHAR(256) NULL, proposer CHAR(36) NOT NULL, electorate VARCHAR(16) NOT NULL DEFAULT 'legislature', status VARCHAR(16) NOT NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, closes TIMESTAMP NOT NULL, decided TIMESTAMP NULL, INDEX (nation_id))",
            "CREATE TABLE gov_proposal_votes (proposal_id INT NOT NULL, voter CHAR(36) NOT NULL, vote VARCHAR(8) NOT NULL, PRIMARY KEY (proposal_id, voter))",
            "CREATE TABLE gov_warrants (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, target CHAR(36) NOT NULL, reason VARCHAR(512) NOT NULL,"
                + " issuer CHAR(36) NOT NULL, status VARCHAR(16) NOT NULL, created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + " closed TIMESTAMP NULL, INDEX (target))",
            "CREATE TABLE gov_cases (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, kind VARCHAR(8) NOT NULL, parent_id INT NULL,"
                + " defendant CHAR(36) NOT NULL, prosecutor CHAR(36) NOT NULL, judge CHAR(36) NULL, counsel CHAR(36) NULL, status VARCHAR(16) NOT NULL,"
                + " venue VARCHAR(8) NULL, bench BOOLEAN NOT NULL DEFAULT FALSE, relief TEXT NULL, verdict VARCHAR(16) NULL, verdict_at TIMESTAMP NULL,"
                + " hearing_at TIMESTAMP NULL, reminded BOOLEAN NOT NULL DEFAULT FALSE, bail_amount INT NULL, damages_requested INT NULL, damages INT NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, updated TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                + " INDEX (nation_id), INDEX (defendant))",
            "CREATE TABLE gov_case_charges (case_id INT NOT NULL, section_id INT NOT NULL, code VARCHAR(32) NOT NULL, label VARCHAR(256) NOT NULL,"
                + " min_days INT NOT NULL, max_days INT NOT NULL, min_fine INT NOT NULL, max_fine INT NOT NULL, PRIMARY KEY (case_id, section_id))",
            "CREATE TABLE gov_case_evidence (id INT AUTO_INCREMENT PRIMARY KEY, case_id INT NOT NULL, submitter CHAR(36) NOT NULL, url VARCHAR(512) NOT NULL,"
                + " description VARCHAR(512) NULL, created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX (case_id))",
            "CREATE TABLE gov_case_filings (id INT AUTO_INCREMENT PRIMARY KEY, case_id INT NOT NULL, author CHAR(36) NOT NULL, party VARCHAR(16) NOT NULL,"
                + " template VARCHAR(32) NOT NULL, body TEXT NOT NULL, ruling VARCHAR(16) NULL, ruling_note VARCHAR(512) NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX (case_id))",
            "CREATE TABLE gov_case_jurors (case_id INT NOT NULL, player CHAR(36) NOT NULL, status VARCHAR(16) NOT NULL, struck_by VARCHAR(16) NULL,"
                + " vote VARCHAR(16) NULL, PRIMARY KEY (case_id, player))",
            "CREATE TABLE gov_prisons (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, name VARCHAR(32) NOT NULL, world VARCHAR(64) NULL,"
                + " x DOUBLE NULL, y DOUBLE NULL, z DOUBLE NULL, UNIQUE (nation_id, name))",
            "CREATE TABLE gov_cells (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, prison_id INT NOT NULL, name VARCHAR(32) NOT NULL,"
                + " world VARCHAR(64) NOT NULL, x1 INT NOT NULL, y1 INT NOT NULL, z1 INT NOT NULL, x2 INT NOT NULL, y2 INT NOT NULL, z2 INT NOT NULL,"
                + " UNIQUE (nation_id, name))",
            "CREATE TABLE gov_confinements (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, case_id INT NULL, prisoner CHAR(36) NOT NULL,"
                + " cell_id INT NOT NULL, kind VARCHAR(16) NOT NULL, mode VARCHAR(8) NOT NULL, seconds_required BIGINT NOT NULL,"
                + " seconds_served BIGINT NOT NULL DEFAULT 0, started TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, status VARCHAR(16) NOT NULL,"
                + " released TIMESTAMP NULL, release_x DOUBLE NULL, release_y DOUBLE NULL, release_z DOUBLE NULL, release_world VARCHAR(64) NULL,"
                + " needs_release_tp BOOLEAN NOT NULL DEFAULT FALSE, INDEX (prisoner))",
            "CREATE TABLE gov_habeas (id INT AUTO_INCREMENT PRIMARY KEY, prisoner CHAR(36) NOT NULL, confinement_id INT NOT NULL, reason VARCHAR(512) NOT NULL,"
                + " status VARCHAR(16) NOT NULL, reviewer CHAR(36) NULL, note VARCHAR(512) NULL, created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + " decided TIMESTAMP NULL)",
            "CREATE TABLE gov_treasuries (nation_id INT PRIMARY KEY, world VARCHAR(64) NOT NULL, x INT NOT NULL, y INT NOT NULL, z INT NOT NULL)",
            "CREATE TABLE gov_fines (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, case_id INT NULL, player CHAR(36) NOT NULL,"
                + " kind VARCHAR(8) NOT NULL DEFAULT 'fine', payee CHAR(36) NULL, collected INT NOT NULL DEFAULT 0, amount INT NOT NULL, paid INT NOT NULL DEFAULT 0, status VARCHAR(16) NOT NULL, due TIMESTAMP NOT NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX (player))",
            "CREATE TABLE gov_bails (case_id INT PRIMARY KEY, nation_id INT NOT NULL, player CHAR(36) NOT NULL, amount INT NOT NULL,"
                + " status VARCHAR(16) NOT NULL, created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)",
            "CREATE TABLE gov_elections (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, role VARCHAR(32) NOT NULL, electorate VARCHAR(32) NOT NULL,"
                + " method VARCHAR(24) NOT NULL, seats INT NOT NULL, status VARCHAR(16) NOT NULL, supervisor CHAR(36) NOT NULL, hours INT NOT NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, closes TIMESTAMP NULL, INDEX (nation_id))",
            "CREATE TABLE gov_candidates (election_id INT NOT NULL, player CHAR(36) NOT NULL, PRIMARY KEY (election_id, player))",
            "CREATE TABLE gov_voters (election_id INT NOT NULL, voter CHAR(36) NOT NULL, PRIMARY KEY (election_id, voter))",
            "CREATE TABLE gov_ballots (id INT AUTO_INCREMENT PRIMARY KEY, election_id INT NOT NULL, choices VARCHAR(1024) NOT NULL, INDEX (election_id))",
            "CREATE TABLE gov_ballot_boxes (election_id INT NOT NULL, world VARCHAR(64) NOT NULL, x INT NOT NULL, y INT NOT NULL, z INT NOT NULL,"
                + " PRIMARY KEY (world, x, y, z))",
            "CREATE TABLE gov_election_results (election_id INT NOT NULL, player CHAR(36) NOT NULL, votes INT NOT NULL, PRIMARY KEY (election_id, player))",
            "CREATE TABLE gov_certifications (election_id INT NOT NULL, checker CHAR(36) NOT NULL, PRIMARY KEY (election_id, checker))",
            "CREATE TABLE gov_mail (id BIGINT AUTO_INCREMENT PRIMARY KEY, player CHAR(36) NOT NULL, body TEXT NOT NULL, delivered BOOLEAN NOT NULL DEFAULT FALSE,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX (player, delivered))",
            "CREATE TABLE gov_web_codes (code CHAR(6) PRIMARY KEY, player CHAR(36) NOT NULL, name VARCHAR(16) NOT NULL, expires TIMESTAMP NOT NULL)",
            "CREATE TABLE gov_web_sessions (token CHAR(48) PRIMARY KEY, player CHAR(36) NOT NULL, name VARCHAR(16) NOT NULL, expires TIMESTAMP NOT NULL)",
            "CREATE TABLE gov_web_requests (id BIGINT AUTO_INCREMENT PRIMARY KEY, player CHAR(36) NOT NULL, name VARCHAR(16) NOT NULL,"
                + " command VARCHAR(2000) NOT NULL, status VARCHAR(8) NOT NULL DEFAULT 'pending', response TEXT NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX (status))",
            "CREATE TABLE gov_web_themes (nation_id INT PRIMARY KEY, accent VARCHAR(16) NOT NULL, paper VARCHAR(16) NOT NULL, ink VARCHAR(16) NOT NULL,"
                + " font VARCHAR(32) NOT NULL, motto VARCHAR(128) NULL, seal VARCHAR(8) NULL)",
            "CREATE TABLE gov_treaties (id INT AUTO_INCREMENT PRIMARY KEY, author_nation INT NOT NULL, title VARCHAR(128) NOT NULL, preamble TEXT NULL,"
                + " author CHAR(36) NOT NULL, status VARCHAR(16) NOT NULL, created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, effective TIMESTAMP NULL)",
            "CREATE TABLE gov_treaty_parties (treaty_id INT NOT NULL, nation_id INT NOT NULL, status VARCHAR(16) NOT NULL, signed_by CHAR(36) NULL,"
                + " signed_at TIMESTAMP NULL, PRIMARY KEY (treaty_id, nation_id))",
            "CREATE TABLE gov_treaty_clauses (id INT AUTO_INCREMENT PRIMARY KEY, treaty_id INT NOT NULL, type VARCHAR(32) NOT NULL, text VARCHAR(1000) NULL,"
                + " INDEX (treaty_id))",
            "CREATE TABLE gov_extraditions (id INT AUTO_INCREMENT PRIMARY KEY, from_nation INT NOT NULL, to_nation INT NOT NULL, player CHAR(36) NOT NULL,"
                + " kind VARCHAR(8) NOT NULL, basis VARCHAR(64) NOT NULL, target_cell VARCHAR(32) NULL, treaty_id INT NOT NULL, status VARCHAR(16) NOT NULL,"
                + " requested_by CHAR(36) NOT NULL, decided_by CHAR(36) NULL, warrant_id INT NULL, created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + " INDEX (player))",
            "CREATE TABLE gov_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, nation_id INT NULL, type VARCHAR(24) NOT NULL, actor CHAR(36) NULL,"
                + " subject CHAR(36) NULL, details VARCHAR(1000) NOT NULL, at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX (nation_id), INDEX (subject))");
        source.registerMigration(2, false, "CREATE TABLE gov_meta (k VARCHAR(32) PRIMARY KEY, v MEDIUMTEXT NOT NULL)");
        source.registerMigration(3, false, "CREATE TABLE gov_names (uuid CHAR(36) PRIMARY KEY, name VARCHAR(16) NOT NULL, seen TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX (name))");
        source.registerMigration(4, false,
            "CREATE TABLE gov_vaults (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, world VARCHAR(64) NOT NULL, x INT NOT NULL, y INT NOT NULL,"
                + " z INT NOT NULL, label VARCHAR(32) NULL, INDEX (nation_id))",
            "INSERT INTO gov_vaults (nation_id, world, x, y, z, label) SELECT nation_id, world, x, y, z, 'main' FROM gov_treasuries",
            "CREATE TABLE gov_accounts (nation_id INT NOT NULL, kind VARCHAR(16) NOT NULL, owner VARCHAR(36) NOT NULL DEFAULT '', balance BIGINT NOT NULL DEFAULT 0,"
                + " PRIMARY KEY (nation_id, kind, owner))",
            "CREATE TABLE gov_ledger (id BIGINT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, idem VARCHAR(120) NOT NULL UNIQUE, kind VARCHAR(24) NOT NULL,"
                + " party VARCHAR(36) NULL, cash_delta BIGINT NOT NULL, owed_delta BIGINT NOT NULL DEFAULT 0, memo VARCHAR(255) NOT NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX (nation_id))",
            "CREATE TABLE gov_salaries (nation_id INT NOT NULL, role VARCHAR(32) NOT NULL, amount INT NOT NULL, PRIMARY KEY (nation_id, role))",
            "CREATE TABLE gov_runs (nation_id INT NOT NULL, kind VARCHAR(8) NOT NULL, period BIGINT NOT NULL, ran TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + " PRIMARY KEY (nation_id, kind, period))",
            "CREATE TABLE gov_tax_rules (nation_id INT NOT NULL, k VARCHAR(48) NOT NULL, v VARCHAR(255) NOT NULL, PRIMARY KEY (nation_id, k))",
            "CREATE TABLE gov_tax_bills (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, period BIGINT NOT NULL, payer CHAR(36) NOT NULL,"
                + " kind VARCHAR(16) NOT NULL, amount INT NOT NULL, paid INT NOT NULL DEFAULT 0, status VARCHAR(12) NOT NULL, detail VARCHAR(255) NULL,"
                + " due TIMESTAMP NOT NULL, created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, UNIQUE (nation_id, period, payer, kind), INDEX (payer))",
            "CREATE TABLE gov_plots (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, name VARCHAR(48) NOT NULL, world VARCHAR(64) NOT NULL,"
                + " x1 INT NOT NULL, z1 INT NOT NULL, x2 INT NOT NULL, z2 INT NOT NULL, zone VARCHAR(16) NOT NULL, owner_type VARCHAR(10) NOT NULL,"
                + " owner VARCHAR(36) NULL, value INT NOT NULL DEFAULT 0, status VARCHAR(10) NOT NULL, requested_by CHAR(36) NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX (nation_id))",
            "CREATE TABLE gov_businesses (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, name VARCHAR(48) NOT NULL, type VARCHAR(24) NOT NULL,"
                + " owner CHAR(36) NOT NULL, status VARCHAR(12) NOT NULL, fee_paid INT NOT NULL DEFAULT 0, note VARCHAR(255) NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, UNIQUE (nation_id, name))",
            "CREATE TABLE gov_business_members (business_id INT NOT NULL, player CHAR(36) NOT NULL, title VARCHAR(32) NOT NULL, PRIMARY KEY (business_id, player))",
            "CREATE TABLE gov_business_reports (id INT AUTO_INCREMENT PRIMARY KEY, business_id INT NOT NULL, revenue INT NOT NULL, period BIGINT NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX (business_id))",
            "CREATE TABLE gov_departments (nation_id INT NOT NULL, name VARCHAR(48) NOT NULL, jurisdictions VARCHAR(255) NOT NULL DEFAULT '',"
                + " head_role VARCHAR(32) NULL, budget INT NULL, PRIMARY KEY (nation_id, name))",
            "ALTER TABLE gov_roles ADD COLUMN department VARCHAR(48) NULL",
            "CREATE TABLE gov_wars (id INT AUTO_INCREMENT PRIMARY KEY, attacker INT NOT NULL, defender INT NOT NULL, reason VARCHAR(512) NOT NULL,"
                + " status VARCHAR(12) NOT NULL, declared_by CHAR(36) NOT NULL, outcome VARCHAR(255) NULL, created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + " ended TIMESTAMP NULL)",
            "ALTER TABLE gov_nations ADD COLUMN status VARCHAR(12) NOT NULL DEFAULT 'active', ADD COLUMN absorbed_into INT NULL, ADD COLUMN emergency_until TIMESTAMP NULL",
            "ALTER TABLE gov_treaty_clauses ADD COLUMN args VARCHAR(255) NULL",
            "ALTER TABLE gov_treaties MODIFY status VARCHAR(16) NOT NULL",
            "ALTER TABLE gov_warrants ADD COLUMN plot_id INT NULL",
            "CREATE TABLE gov_plot_tenants (plot_id INT NOT NULL, tenant CHAR(36) NOT NULL, rent INT NOT NULL DEFAULT 0, evict_at TIMESTAMP NULL,"
                + " since TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY (plot_id, tenant))",
            "CREATE TABLE gov_courts (nation_id INT NOT NULL, name VARCHAR(48) NOT NULL, kind VARCHAR(16) NOT NULL, judge_role VARCHAR(32) NOT NULL,"
                + " jury VARCHAR(10) NOT NULL DEFAULT 'default', max_damages INT NULL, PRIMARY KEY (nation_id, name))",
            "ALTER TABLE gov_cases ADD COLUMN court VARCHAR(48) NULL",
            "ALTER TABLE gov_sections ADD COLUMN jury VARCHAR(10) NULL, ADD COLUMN convict_percent INT NULL, ADD COLUMN bailable BOOLEAN NOT NULL DEFAULT TRUE,"
                + " ADD COLUMN offense_class VARCHAR(16) NULL",
            "ALTER TABLE gov_case_charges ADD COLUMN jury VARCHAR(10) NULL, ADD COLUMN convict_percent INT NULL, ADD COLUMN bailable BOOLEAN NOT NULL DEFAULT TRUE");
        source.registerMigration(5, false,
            "ALTER TABLE gov_sections ADD COLUMN ticket_fine INT NULL",
            "CREATE TABLE gov_citations (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, section_id INT NOT NULL, code VARCHAR(32) NOT NULL,"
                + " label VARCHAR(256) NOT NULL, player CHAR(36) NOT NULL, officer CHAR(36) NOT NULL, amount INT NOT NULL, paid INT NOT NULL DEFAULT 0,"
                + " note VARCHAR(255) NULL, status VARCHAR(12) NOT NULL, contest_by TIMESTAMP NOT NULL, case_id INT NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX (player), INDEX (nation_id))");
        source.registerMigration(6, false,
            "ALTER TABLE gov_cases ADD COLUMN offense_at TIMESTAMP NULL, ADD COLUMN submitted_at TIMESTAMP NULL, ADD COLUMN reschedules INT NOT NULL DEFAULT 0,"
                + " ADD COLUMN dismissal VARCHAR(16) NULL, ADD COLUMN filing_fee INT NULL",
            "ALTER TABLE gov_case_jurors ADD COLUMN invited_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP",
            "ALTER TABLE gov_warrants ADD COLUMN requested_by CHAR(36) NULL",
            "ALTER TABLE gov_salaries ADD COLUMN pending_amount INT NULL, ADD COLUMN effective_at TIMESTAMP NULL, ADD COLUMN after_election BOOLEAN NOT NULL DEFAULT FALSE",
            "ALTER TABLE gov_plot_tenants ADD COLUMN pending_rent INT NULL, ADD COLUMN rent_effective_at TIMESTAMP NULL",
            "ALTER TABLE gov_elections ADD COLUMN notice_until TIMESTAMP NULL",
            "ALTER TABLE gov_nations ADD COLUMN last_emergency_end TIMESTAMP NULL, ADD COLUMN last_amendment TIMESTAMP NULL, ADD COLUMN coup_by CHAR(36) NULL,"
                + " ADD COLUMN coup_at TIMESTAMP NULL",
            "CREATE TABLE gov_measures (id INT AUTO_INCREMENT PRIMARY KEY, election_id INT NOT NULL, nation_id INT NOT NULL, type VARCHAR(12) NOT NULL,"
                + " arg1 VARCHAR(64) NULL, arg2 VARCHAR(255) NULL, question VARCHAR(512) NOT NULL, origin VARCHAR(16) NOT NULL, status VARCHAR(12) NOT NULL,"
                + " yes INT NOT NULL DEFAULT 0, no INT NOT NULL DEFAULT 0, INDEX (election_id))",
            "CREATE TABLE gov_measure_votes (id BIGINT AUTO_INCREMENT PRIMARY KEY, measure_id INT NOT NULL, choice VARCHAR(8) NOT NULL, INDEX (measure_id))",
            "CREATE TABLE gov_petitions (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, election_id INT NOT NULL, type VARCHAR(12) NOT NULL,"
                + " arg1 VARCHAR(64) NULL, arg2 VARCHAR(255) NULL, question VARCHAR(512) NOT NULL, author CHAR(36) NOT NULL, status VARCHAR(12) NOT NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)",
            "CREATE TABLE gov_petition_signatures (petition_id INT NOT NULL, signer CHAR(36) NOT NULL, PRIMARY KEY (petition_id, signer))",
            "ALTER TABLE gov_roles ADD COLUMN term_days INT NOT NULL DEFAULT 0, ADD COLUMN max_terms INT NOT NULL DEFAULT 0, ADD COLUMN term_limit_mode VARCHAR(12) NOT NULL DEFAULT 'consecutive'",
            "CREATE TABLE gov_role_terms (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, role VARCHAR(32) NOT NULL, player CHAR(36) NOT NULL,"
                + " started TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, ended TIMESTAMP NULL, INDEX (nation_id, role, player))",
            "INSERT INTO gov_role_terms (nation_id, role, player, started) SELECT nation_id, role, player, since FROM gov_role_holders");

        source.registerMigration(7, false,
            "ALTER TABLE gov_cases ADD COLUMN sealed BOOLEAN NOT NULL DEFAULT FALSE, ADD COLUMN expunged BOOLEAN NOT NULL DEFAULT FALSE, ADD COLUMN recusals TEXT NULL",
            "UPDATE gov_cases SET submitted_at=created WHERE submitted_at IS NULL AND status IN ('filed','assigned','in_session')",
            "ALTER TABLE gov_case_charges ADD COLUMN theory VARCHAR(20) NOT NULL DEFAULT 'completed'",
            "ALTER TABLE gov_measures MODIFY status VARCHAR(24) NOT NULL",
            "ALTER TABLE gov_petitions MODIFY arg2 VARCHAR(512) NULL",
            "ALTER TABLE gov_elections ADD COLUMN district INT NULL, ADD COLUMN runoff_of INT NULL",
            "ALTER TABLE gov_candidates ADD COLUMN party VARCHAR(32) NULL, ADD COLUMN statement VARCHAR(512) NULL, ADD COLUMN filed TIMESTAMP DEFAULT CURRENT_TIMESTAMP",
            "ALTER TABLE gov_bills ADD COLUMN sunset_hours INT NULL, ADD COLUMN expires_at TIMESTAMP NULL",
            "ALTER TABLE gov_sections ADD COLUMN vetoed BOOLEAN NOT NULL DEFAULT FALSE",
            "ALTER TABLE gov_proposal_votes ADD COLUMN proxy CHAR(36) NULL",
            "CREATE TABLE gov_upper_votes LIKE gov_proposal_votes",
            "CREATE TABLE gov_membership (nation_id INT NOT NULL, player CHAR(36) NOT NULL, joined BIGINT NOT NULL, PRIMARY KEY(nation_id,player))",
            "INSERT IGNORE INTO gov_role_perms SELECT nation_id,role,'INTAKE' FROM gov_role_perms WHERE perm='PROSECUTE'",
            "INSERT IGNORE INTO gov_role_perms SELECT nation_id,role,'DECLINE_CUSTODY' FROM gov_role_perms WHERE perm='PROSECUTE'",
            "INSERT IGNORE INTO gov_role_perms SELECT nation_id,role,'COURT_ORDERS' FROM gov_role_perms WHERE perm='JUDGE'",
            "INSERT IGNORE INTO gov_role_perms SELECT nation_id,role,'PRETRIAL_RELEASE' FROM gov_role_perms WHERE perm='JUDGE'",
            "CREATE TABLE gov_civic (id INT PRIMARY KEY, nation_id INT NOT NULL, kind VARCHAR(32) NOT NULL, ref_id INT NOT NULL, actor CHAR(36) NULL, subject CHAR(36) NULL,"
                + " amount INT NOT NULL, detail VARCHAR(1000) NOT NULL, state VARCHAR(24) NOT NULL, created BIGINT NOT NULL, expires BIGINT NOT NULL, INDEX(nation_id,kind,state))");

        source.registerMigration(8, false,
            "CREATE TABLE gov_incidents (id INT PRIMARY KEY, nation_id INT NOT NULL, subject CHAR(36) NOT NULL, other_player CHAR(36), reporter CHAR(36), kind VARCHAR(16) NOT NULL, occurred BIGINT NOT NULL, details VARCHAR(1000) NOT NULL, INDEX(nation_id,subject))",
            "CREATE TABLE gov_incident_events (id BIGINT AUTO_INCREMENT PRIMARY KEY, incident_id INT NOT NULL, observed BIGINT NOT NULL, actor CHAR(36) NOT NULL, target CHAR(36), kind VARCHAR(24) NOT NULL, detail TEXT NOT NULL, INDEX(incident_id,id))",
            "CREATE TABLE gov_arrest_incidents (arrest_id INT PRIMARY KEY,incident_id INT NOT NULL)",
            "ALTER TABLE gov_cases ADD COLUMN incident_id INT, ADD COLUMN public_defender BOOLEAN NOT NULL DEFAULT FALSE, ADD COLUMN supreme_id INT, ADD INDEX (nation_id,incident_id,defendant)",
            "INSERT INTO gov_incidents(id,nation_id,subject,reporter,kind,occurred,details) SELECT id,nation_id,defendant,prosecutor,'legacy',UNIX_TIMESTAMP(COALESCE(offense_at,created))*1000,CONCAT('Imported case #',id) FROM gov_cases WHERE kind='trial'",
            "UPDATE gov_cases SET incident_id=id WHERE kind='trial'",
            "CREATE TABLE gov_reviews (id INT AUTO_INCREMENT PRIMARY KEY,nation_id INT NOT NULL,kind VARCHAR(12) NOT NULL,topic VARCHAR(64) NOT NULL,original VARCHAR(256),author CHAR(36) NOT NULL,grounds VARCHAR(600) NOT NULL,quorum INT NOT NULL,status VARCHAR(16) NOT NULL DEFAULT 'open',opinion TEXT,opened TIMESTAMP DEFAULT CURRENT_TIMESTAMP,decided TIMESTAMP NULL,"
                + " court VARCHAR(48) NULL,parent_id INT NULL,judge CHAR(36) NULL,recusals TEXT NULL,ruling VARCHAR(16) NULL, INDEX(nation_id,kind,topic), INDEX(parent_id))",
            "ALTER TABLE gov_courts ADD COLUMN priority INT NOT NULL DEFAULT 0, ADD COLUMN appeals_to VARCHAR(48) NULL, ADD COLUMN subjects VARCHAR(255) NOT NULL DEFAULT ''",
            "CREATE TABLE gov_review_votes (review_id INT NOT NULL,justice CHAR(36) NOT NULL,choice VARCHAR(16) NOT NULL,reason VARCHAR(600) NOT NULL, PRIMARY KEY(review_id,justice))",
            "CREATE TABLE gov_case_pay (nation_id INT NOT NULL,role VARCHAR(32) NOT NULL,rule_text VARCHAR(256) NOT NULL,since BIGINT NOT NULL DEFAULT 0,PRIMARY KEY(nation_id,role))",
            "CREATE TABLE gov_case_earnings (case_id INT NOT NULL,side VARCHAR(12) NOT NULL,player CHAR(36) NOT NULL,role VARCHAR(32) NOT NULL,rule_text VARCHAR(256) NOT NULL,amount INT NOT NULL,eligible_at BIGINT NOT NULL,state VARCHAR(16) NOT NULL,PRIMARY KEY(case_id,side),INDEX(state,eligible_at))",
            "ALTER TABLE gov_web_requests ADD COLUMN request_key CHAR(36) NULL,ADD UNIQUE KEY uq_request(player,request_key)",
            "ALTER TABLE gov_fines ADD COLUMN source_key VARCHAR(120) NULL,ADD UNIQUE KEY uq_fine_source(source_key)",
            "ALTER TABLE gov_cases ADD COLUMN award_round INT NOT NULL DEFAULT 0",
            "INSERT IGNORE INTO gov_roles(nation_id,name,appointed_by,eligible_role,remove_on_conviction,seats,department) SELECT nation_id,'Supreme_Justice',appointed_by,NULL,TRUE,3,department FROM gov_roles WHERE name='Appeals_Judge'",
            "INSERT IGNORE INTO gov_role_perms SELECT nation_id,name,'INTERPRET' FROM gov_roles WHERE name='Supreme_Justice'",
            "INSERT IGNORE INTO gov_role_perms SELECT nation_id,role,'INCIDENT_REPORT' FROM gov_role_perms WHERE perm IN ('ARREST','PROSECUTE')",
            "INSERT IGNORE INTO gov_role_perms SELECT nation_id,name,'PUBLIC_DEFENSE' FROM gov_roles WHERE name='Public_Defender'");

        source.registerMigration(9, false,
            "CREATE TABLE gov_demo (nation_id INT PRIMARY KEY, operator CHAR(36) NOT NULL, created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)",
            "CREATE TABLE gov_demo_personas (nation_id INT NOT NULL, player CHAR(36) NOT NULL, name VARCHAR(16) NOT NULL, PRIMARY KEY (nation_id, player))",
            "ALTER TABLE gov_web_requests ADD COLUMN as_player CHAR(36) NULL");

        source.registerMigration(10, false,
            // Not every section of a law is a crime: rules, definitions and procedures carry no penalty and cannot be charged.
            "ALTER TABLE gov_sections ADD COLUMN offence BOOLEAN NOT NULL DEFAULT TRUE",
            // Whether a website action worked, so the site can say so in its own words instead of echoing chat.
            "ALTER TABLE gov_web_requests ADD COLUMN ok BOOLEAN NULL");

        source.registerMigration(11, false,
            // Constitutions written on the website. They do nothing until their author ratifies them in game.
            "CREATE TABLE gov_constitutions (id INT AUTO_INCREMENT PRIMARY KEY, author CHAR(36) NOT NULL, name VARCHAR(64) NOT NULL, doc MEDIUMTEXT NOT NULL, rev INT NOT NULL DEFAULT 1,"
                + " status VARCHAR(12) NOT NULL DEFAULT 'draft', nation_id INT NULL, updated TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, KEY by_author (author, status))",
            // A bill's newest text from the website's editor, until the plugin accepts it into gov_sections and gov_bill_actions.
            "CREATE TABLE gov_bill_docs (bill_id INT NOT NULL PRIMARY KEY, doc MEDIUMTEXT NOT NULL, rev BIGINT NOT NULL)");

        List<String> steps = new java.util.ArrayList<>(List.of(
            // Each charge has its own verdict, given by a jury or by the judge, and the penalty the prosecution asks for.
            "ALTER TABLE gov_case_charges ADD COLUMN decider VARCHAR(8) NULL, ADD COLUMN verdict VARCHAR(16) NULL, ADD COLUMN verdict_how VARCHAR(64) NULL,"
                + " ADD COLUMN sought_days INT NULL, ADD COLUMN sought_fine INT NULL, ADD COLUMN suspendable BOOLEAN NOT NULL DEFAULT TRUE",
            "ALTER TABLE gov_sections ADD COLUMN suspendable BOOLEAN NOT NULL DEFAULT TRUE",
            "CREATE TABLE gov_case_votes (case_id INT NOT NULL, player CHAR(36) NOT NULL, code VARCHAR(32) NOT NULL, vote VARCHAR(16) NOT NULL, PRIMARY KEY (case_id, player, code))"));
        steps.addAll(List.of(Verdicts.BACKFILL));
        steps.addAll(List.of(
            "INSERT IGNORE INTO gov_settings (nation_id, k, v) SELECT nation_id, 'suspended_sentences', 'false' FROM gov_settings WHERE k='conditional_release' AND v='false'",
            // Court days held in game, and what was said.
            "CREATE TABLE gov_sittings (id INT AUTO_INCREMENT PRIMARY KEY, case_id INT NOT NULL, nation_id INT NOT NULL, day INT NOT NULL, judge CHAR(36) NOT NULL, world VARCHAR(64) NOT NULL,"
                + " x DOUBLE NOT NULL, y DOUBLE NOT NULL, z DOUBLE NOT NULL, channel VARCHAR(64) NOT NULL, started TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, ended TIMESTAMP NULL, reason VARCHAR(128) NULL, INDEX (case_id))",
            "CREATE TABLE gov_transcripts (id BIGINT AUTO_INCREMENT PRIMARY KEY, case_id INT NOT NULL, sitting_id INT NOT NULL, speaker CHAR(36) NULL, part VARCHAR(16) NOT NULL, line VARCHAR(1000) NOT NULL,"
                + " spoken BIGINT NOT NULL, INDEX (case_id, spoken))",
            // Rent has its own schedule, agreed between landlord and tenant. Until now it followed the tax period.
            "ALTER TABLE gov_plot_tenants ADD COLUMN every_hours INT NOT NULL DEFAULT 168, ADD COLUMN pending_every INT NULL, ADD COLUMN next_rent TIMESTAMP NULL",
            "UPDATE gov_plot_tenants t JOIN gov_plots p ON p.id=t.plot_id JOIN gov_settings s ON s.nation_id=p.nation_id AND s.k='tax_period_hours' AND s.v REGEXP '^[0-9]{1,4}$' SET t.every_hours=GREATEST(1, s.v)",
            "UPDATE gov_plot_tenants SET next_rent=CURRENT_TIMESTAMP + INTERVAL every_hours HOUR",
            // Departments run their own policies, as far as the legislature lets them.
            "ALTER TABLE gov_departments ADD COLUMN policies VARCHAR(8) NOT NULL DEFAULT 'head', ADD COLUMN reserved VARCHAR(1024) NOT NULL DEFAULT ''",
            "CREATE TABLE gov_policy_votes (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, department VARCHAR(48) NOT NULL, k VARCHAR(48) NOT NULL, v VARCHAR(255) NOT NULL, was VARCHAR(255) NOT NULL,"
                + " proposer CHAR(36) NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'open', tally VARCHAR(32) NULL, created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, closes TIMESTAMP NULL, INDEX (nation_id, department, status))",
            "CREATE TABLE gov_policy_ballots (vote_id INT NOT NULL, player CHAR(36) NOT NULL, yes BOOLEAN NOT NULL, PRIMARY KEY (vote_id, player))",
            // Where transfers need approval, the ones waiting for a registrar.
            "CREATE TABLE gov_plot_transfers (plot_id INT PRIMARY KEY, owner_type VARCHAR(12) NOT NULL, owner VARCHAR(36) NULL, seller VARCHAR(36) NULL, asked_by CHAR(36) NOT NULL, asked TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)",
            "CREATE TABLE gov_rent_offers (plot_id INT NOT NULL, tenant CHAR(36) NOT NULL, landlord CHAR(36) NOT NULL, rent INT NOT NULL, every_hours INT NOT NULL,"
                + " offered TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY (plot_id, tenant))"));
        source.registerMigration(12, false, steps.toArray(String[]::new));

        source.registerMigration(13, false,
            // Elections go on when an election job is empty or nobody does it: when officials were told, and which step they were told about.
            "ALTER TABLE gov_elections ADD COLUMN auto BOOLEAN NOT NULL DEFAULT FALSE, ADD COLUMN alerted TIMESTAMP NULL, ADD COLUMN alert_step VARCHAR(12) NULL,"
                + " ADD COLUMN rerun_of INT NULL, ADD COLUMN reject_reason VARCHAR(512) NULL, ADD COLUMN rejected_by CHAR(36) NULL",
            // Everyone who ran an election, whoever called it. They cannot stand in it or certify it.
            "CREATE TABLE gov_election_staff (election_id INT NOT NULL, player CHAR(36) NOT NULL, stood_down BOOLEAN NOT NULL DEFAULT FALSE, PRIMARY KEY (election_id, player))",
            "INSERT IGNORE INTO gov_election_staff (election_id, player) SELECT id, supervisor FROM gov_elections WHERE supervisor<>'00000000-0000-0000-0000-000000000000'",
            "CREATE TABLE gov_election_audits (election_id INT NOT NULL, player CHAR(36) NOT NULL, matched BOOLEAN NOT NULL, at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY (election_id, player))");

        source.registerMigration(14, false,
            // Minutes of play by day, in each nation and (nation 0) anywhere. The day counts from 1970.
            "CREATE TABLE gov_stats_days (nation_id INT NOT NULL, player CHAR(36) NOT NULL, day INT NOT NULL, minutes INT NOT NULL, PRIMARY KEY (nation_id, player, day))",
            "CREATE TABLE gov_left (nation_id INT NOT NULL, player CHAR(36) NOT NULL, at BIGINT NOT NULL, PRIMARY KEY (nation_id, player))",
            // Rules a nation writes itself. The website saves "draft"; the plugin checks it and fixes "body".
            "CREATE TABLE gov_rules (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, author CHAR(36) NOT NULL, name VARCHAR(48) NOT NULL, area VARCHAR(16) NOT NULL DEFAULT '', draft MEDIUMTEXT NOT NULL,"
                + " body MEDIUMTEXT NULL, status VARCHAR(8) NOT NULL DEFAULT 'draft', replaces INT NULL, origin VARCHAR(12) NULL, rev INT NOT NULL DEFAULT 1, started BIGINT NULL, ended BIGINT NULL,"
                + " created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX (nation_id, status))",
            "CREATE TABLE gov_rule_cases (id INT AUTO_INCREMENT PRIMARY KEY, rule_id INT NOT NULL, nation_id INT NOT NULL, player CHAR(36) NOT NULL, answers TEXT NOT NULL, state VARCHAR(12) NOT NULL, created BIGINT NOT NULL,"
                + " due BIGINT NOT NULL DEFAULT 0, decided BIGINT NULL, decided_by CHAR(36) NULL, reason VARCHAR(600) NULL, appeal VARCHAR(1000) NULL, appealed BIGINT NULL, judge CHAR(36) NULL, ruling VARCHAR(600) NULL,"
                + " INDEX (rule_id, player), INDEX (nation_id, player), INDEX (state, due))",
            "CREATE TABLE gov_rule_notes (id INT AUTO_INCREMENT PRIMARY KEY, nation_id INT NOT NULL, target VARCHAR(32) NOT NULL, player CHAR(36) NOT NULL, author CHAR(36) NOT NULL, broke BOOLEAN NOT NULL,"
                + " body VARCHAR(600) NOT NULL, reply VARCHAR(600) NULL, at BIGINT NOT NULL, INDEX (nation_id, target), INDEX (nation_id, player))");
    }
}
