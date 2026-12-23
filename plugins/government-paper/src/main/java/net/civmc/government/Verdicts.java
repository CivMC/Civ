package net.civmc.government;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.civmc.government.Nations.Nation;

/**
 * Verdicts, one per charge. A case can mix charges a jury must decide with charges a judge decides: the law under each
 * charge says which, and how many votes convict. The case itself is guilty if any charge is, and only the charges
 * someone is guilty of count for the sentence.
 */
final class Verdicts {

    private Verdicts() {
    }

    /** One charge as decided: its label, the verdict and how it came about ("jury 5-0"). */
    record Decided(String label, String verdict, String how) {
    }

    /** Fills in the per-charge columns for cases that predate them. Changes nothing the second time. */
    static final String[] BACKFILL = {
        "UPDATE gov_case_charges ch JOIN gov_cases cs ON cs.id=ch.case_id SET ch.verdict=cs.verdict, ch.decider=IF(cs.bench,'judge','jury')"
            + " WHERE ch.decider IS NULL AND ch.verdict IS NULL AND cs.verdict IN ('guilty','not_guilty','reversed')",
        "UPDATE gov_case_charges ch JOIN gov_cases cs ON cs.id=ch.case_id SET ch.decider=CASE WHEN ch.jury='required' THEN 'jury' WHEN ch.jury='none' OR cs.bench THEN 'judge' ELSE 'jury' END"
            + " WHERE ch.decider IS NULL AND cs.status<>'draft'",
        "INSERT IGNORE INTO gov_case_votes (case_id, player, code, vote) SELECT j.case_id, j.player, ch.code, j.vote FROM gov_case_jurors j"
            + " JOIN gov_case_charges ch ON ch.case_id=j.case_id WHERE j.vote IS NOT NULL AND ch.decider='jury'",
        "UPDATE gov_cases cs SET cs.updated=cs.updated, cs.bench=NOT EXISTS (SELECT 1 FROM gov_case_charges ch WHERE ch.case_id=cs.id AND ch.verdict IS NULL AND ch.decider='jury')"
            + " WHERE cs.kind='trial' AND cs.status IN ('filed','assigned','in_session')",
        "UPDATE gov_cases cs SET cs.updated=cs.updated, cs.status='assigned' WHERE cs.kind='trial' AND cs.status='in_session' AND cs.bench=FALSE"
            + " AND NOT EXISTS (SELECT 1 FROM gov_case_jurors j WHERE j.case_id=cs.id AND j.status='sworn')"};

    /** Who decides a charge: the constitution's right to a jury comes first, then the law it is under, then the court. */
    static String decider(String law, boolean mandatory, boolean bench) {
        return mandatory || "required".equals(law) ? "jury" : "none".equals(law) || bench ? "judge" : "jury";
    }

    /** Settles who decides each open charge. `bench` is for the charges whose law leaves it open. */
    static void seat(Connection c, Nation n, int caseId, boolean bench) throws SQLException {
        for (Map<String, Object> ch : open(c, caseId, null)) {
            Db.update(c, "UPDATE gov_case_charges SET decider=? WHERE case_id=? AND section_id=?",
                decider(Db.s(ch, "jury"), n.setting("jury_right").equals("mandatory"), bench), caseId, Db.i(ch, "section_id"));
        }
        refresh(c, caseId);
    }

    /** gov_cases.bench says whether the case can go on without a jury. */
    static void refresh(Connection c, int caseId) throws SQLException {
        Db.update(c, "UPDATE gov_cases SET bench=? WHERE id=?", open(c, caseId, "jury").isEmpty(), caseId);
    }

    /** The charges without a verdict, of one decider or (null) of both. */
    static List<Map<String, Object>> open(Connection c, int caseId, String decider) throws SQLException {
        return Db.rows(c, "SELECT * FROM gov_case_charges WHERE case_id=? AND verdict IS NULL AND (? IS NULL OR decider=?) ORDER BY code", caseId, decider, decider);
    }

    /**
     * Reads "guilty" (every charge), "2.1 guilty", or "2.1=guilty 3.2=not_guilty". The key "*" stands for every charge.
     * Empty if nothing was given, null if it makes no sense.
     */
    static Map<String, String> parse(String[] args, int from, String yes) {
        Set<String> choices = Set.of(yes, "not_" + yes);
        Map<String, String> out = new LinkedHashMap<>();
        if (args.length == from + 1 && choices.contains(args[from].toLowerCase())) {
            out.put("*", args[from].toLowerCase());
            return out;
        }
        for (int i = from; i < args.length; i++) {
            int eq = args[i].indexOf('=');
            String code = Legislature.code(eq < 0 ? args[i] : args[i].substring(0, eq));
            String choice = eq >= 0 ? args[i].substring(eq + 1) : ++i < args.length ? args[i] : "";
            if (code == null || !choices.contains(choice.toLowerCase())) {
                return null;
            }
            out.put(code, choice.toLowerCase());
        }
        return out;
    }

    /**
     * What a jury's votes come to: "yes", "no" or "hung". `law` is the share of votes the law under the charge asks for
     * (0 if it says nothing), in which case the nation's rule applies: a majority or everyone.
     */
    static String tally(long yes, long votes, int law, boolean majority, boolean hungAcquits) {
        if (votes <= 0) {
            return "hung";
        }
        if (law > 0 && law < 100) {
            return yes * 100 >= law * votes ? "yes" : "no";
        }
        if (law == 0 && majority) {
            return yes * 2 > votes ? "yes" : "no";
        }
        return yes == votes ? "yes" : yes == 0 || hungAcquits ? "no" : "hung";
    }

    static void mark(Connection c, int caseId, Map<String, Object> charge, String verdict, String how) throws SQLException {
        Db.update(c, "UPDATE gov_case_charges SET verdict=?, verdict_how=? WHERE case_id=? AND section_id=? AND verdict IS NULL", verdict, how, caseId, Db.i(charge, "section_id"));
    }

    /** Gives every open charge (of one decider, or null for all) the same verdict. Returns the ones it decided. */
    static List<Decided> markAll(Connection c, int caseId, String decider, String verdict, String how) throws SQLException {
        List<Decided> out = new ArrayList<>();
        for (Map<String, Object> ch : open(c, caseId, decider)) {
            mark(c, caseId, ch, verdict, how);
            out.add(new Decided(Db.s(ch, "label"), verdict, how));
        }
        return out;
    }

    /** Once every charge is decided, gives the case its verdict and returns it: guilty, not_guilty or dismissed. Null if charges remain. */
    static String finish(Connection c, int caseId) throws SQLException {
        if (!open(c, caseId, null).isEmpty()) {
            refresh(c, caseId);
            return null;
        }
        String overall = overall(Db.rows(c, "SELECT verdict FROM gov_case_charges WHERE case_id=?", caseId).stream().map(r -> Db.s(r, "verdict")).toList());
        Db.update(c, "UPDATE gov_cases SET verdict=?, verdict_at=CURRENT_TIMESTAMP, status=? WHERE id=?", overall.equals("dismissed") ? null : overall,
            overall.equals("guilty") ? "verdict" : overall.equals("dismissed") ? "dismissed" : "closed", caseId);
        return overall;
    }

    static String overall(List<String> verdicts) {
        return verdicts.contains("guilty") ? "guilty" : verdicts.contains("not_guilty") ? "not_guilty" : "dismissed";
    }

    /**
     * Ends a case early. Verdicts already given stand and only the open charges are dropped, so someone found guilty of
     * one charge still has to be sentenced for it. Returns the case's outcome: guilty, not_guilty or dismissed.
     */
    static String drop(Connection c, int caseId, String status) throws SQLException {
        boolean decided = Db.count(c, "SELECT COUNT(*) FROM gov_case_charges WHERE case_id=? AND verdict IN ('guilty','not_guilty')", caseId) > 0;
        markAll(c, caseId, null, "dismissed", status);
        if (decided) {
            return finish(c, caseId);
        }
        Db.update(c, "UPDATE gov_cases SET status=? WHERE id=?", status, caseId);
        return "dismissed";
    }

    /** A sovereign's decree replaces every verdict in the case. */
    static void decree(Connection c, int caseId, String verdict) throws SQLException {
        Db.update(c, "UPDATE gov_case_charges SET verdict=?, verdict_how='decree' WHERE case_id=?", verdict, caseId);
    }

    static void clearVotes(Connection c, int caseId) throws SQLException {
        Db.update(c, "UPDATE gov_case_jurors SET vote=NULL WHERE case_id=?", caseId);
        Db.update(c, "DELETE FROM gov_case_votes WHERE case_id=?", caseId);
    }

    static void dismissJury(Connection c, int caseId) throws SQLException {
        Db.update(c, "DELETE FROM gov_case_jurors WHERE case_id=?", caseId);
        Db.update(c, "DELETE FROM gov_case_votes WHERE case_id=?", caseId);
    }

    private static final Pattern CITED = Pattern.compile("(?:§|\\bsec(?:tion)?\\.?)\\s*(\\d+(?:\\.\\d+){0,4})", Pattern.CASE_INSENSITIVE);

    /** The laws a claim relies on, written "§2.1" or "Sec. 2.1". */
    static List<String> cited(String claim) {
        List<String> out = new ArrayList<>();
        for (Matcher m = CITED.matcher(claim == null ? "" : claim); m.find(); ) {
            out.add(m.group(1));
        }
        return out;
    }

    /** Votes needed to hold someone liable: the strictest law the claim cites, otherwise the constitution's share (0: as other juries). */
    static int liablePercent(Connection c, Nation n, String claim) throws SQLException {
        int most = 0;
        for (String code : cited(claim)) {
            most = Math.max(most, Db.count(c, "SELECT COALESCE(MAX(convict_percent),0) FROM gov_sections WHERE nation_id=? AND code=? AND status='active'", n.id, code));
        }
        return most > 0 ? most : Math.max(0, Math.min(100, n.number("civil_liable_percent")));
    }
}
