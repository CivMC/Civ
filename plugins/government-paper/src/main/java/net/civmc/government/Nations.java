package net.civmc.government;

import static net.civmc.government.Msg.esc;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import vg.civcraft.mc.namelayer.GroupManager;
import vg.civcraft.mc.namelayer.group.Group;

/**
 * Nations, their constitutions (government type + settings), roles, permissions and office holders. This state is
 * small and read constantly, so it lives in memory and is written through to the database.
 *
 * <p>A nation is always backed by a NameLayer group: its members are the citizens, and only the group's owner can
 * found a nation on it. While a nation is a draft, the founder can shape every rule; once ratified, the constitution
 * governs who may do what.
 */
final class Nations {

    static final String CITIZEN = "Citizen";

    enum GovType {
        ABSOLUTE_MONARCHY("The monarch rules by decree, appoints every office and can override any verdict."),
        CONSTITUTIONAL_MONARCHY("Parliament makes the law and appoints judges; the monarch can pardon."),
        PRESIDENTIAL_REPUBLIC("An elected president appoints judges and police; an elected senate makes law."),
        PARLIAMENTARY_REPUBLIC("An elected parliament makes law, appoints judges and elects the prime minister."),
        DIRECT_DEMOCRACY("Every citizen votes on every law; judges, prosecutors and sheriffs are elected.");

        final String description;

        GovType(String description) {
            this.description = description;
        }
    }

    enum Perm {
        DECREE("Enact bills and legislative proposals alone, without a vote"),
        PROPOSE("Draft bills and table legislative proposals"),
        VOTE("Vote on legislative proposals"),
        PRESIDE("Close votes early and run the chamber (presiding officer)"),
        MANAGE_ROLES("Create and edit roles and appoint to any office directly"),
        AMEND("Change constitutional settings directly"),
        PARDON("Pardon convicted prisoners"),
        OVERRIDE("Override court decisions by decree"),
        ISSUE_WARRANT("Issue and revoke warrants"),
        ARREST("Handcuff and detain suspects"),
        PROSECUTE("File and prosecute criminal cases"),
        INTERPRET("Issue final interpretations of the constitution and review laws and judgments"),
        INCIDENT_REPORT("Create and annotate incident reports"),
        PUBLIC_DEFENSE("Serve as assigned counsel for criminal defendants"),
        JUDGE("Take and preside over trials"),
        APPEALS_JUDGE("Hear appeals"),
        DEFEND("Act as defense counsel"),
        JUROR("Be called for jury duty"),
        WARDEN("Build prison cells, set the release point, release detainees"),
        SUPERVISE_ELECTION("Run elections and place ballot boxes"),
        CHECK_POLLS("Independently audit and certify election results"),
        TREASURER("Designate the treasury chest"),
        VETO("Give or withhold assent to passed bills"),
        NEGOTIATE_TREATY("Draft treaties and send them to other nations"),
        SIGN_TREATY("Sign or reject treaties on behalf of the nation"),
        EXTRADITE("Request extraditions and approve or deny requests from treaty partners"),
        PAYROLL("Run payroll early and view all wages owed"),
        COLLECT_TAX("Collect taxes in person from taxpayers"),
        ASSESS("Assess plot values for property tax"),
        MANAGE_PLOTS("Register, transfer and delete land plots"),
        REGISTER_BUSINESS("Approve, deny, suspend and dissolve business registrations"),
        DECLARE_WAR("Declare war (or table a declaration, if the legislature decides)"),
        MILITARY("Serve in the armed forces: arrest enemy citizens in wartime"),
        EMERGENCY("Declare and end a state of emergency"),
        ISSUE_CITATION("Write tickets for offences the law marks as ticketable"),
        INTAKE("Claim arrests and link charges"),
        DECLINE_CUSTODY("Release suspects before submission"),
        PRETRIAL_RELEASE("Release defendants pending trial"),
        COURT_ORDERS("Issue judicial orders in assigned cases"),
        PRISON_LEAVE("Grant temporary leave and record escapes"),
        EXECUTIVE_ORDER("Issue time-limited constitutional orders"),
        PROCUREMENT("Run government contracts and public works"),
        TRADE_INSPECTOR("Issue licences and inspect businesses"),
        REGISTRAR("Review citizenship, titles and inheritance"),
        DIPLOMAT("Negotiate truces, embassies and sanctions"),
        LAND_OFFICER("Issue permits, administer zoning and acquire land"),
        IMMIGRATION("Decide applications for permits and start removals"),
        SET_POLICY("Change the policies of the department the office belongs to");

        /** The department jurisdiction a permission belongs to, when departments_enforced is on. */
        static String jurisdiction(Perm p) {
            return switch (p) {
                case ARREST, ISSUE_WARRANT, ISSUE_CITATION -> "police";
                case INTERPRET, PUBLIC_DEFENSE, COURT_ORDERS, PRETRIAL_RELEASE, INTAKE, DECLINE_CUSTODY, PROSECUTE, JUDGE, APPEALS_JUDGE, DEFEND -> "justice";
                case WARDEN, PRISON_LEAVE -> "corrections";
                case COLLECT_TAX, ASSESS -> "revenue";
                case PROCUREMENT, TREASURER, PAYROLL -> "treasury";
                case TRADE_INSPECTOR, REGISTER_BUSINESS -> "commerce";
                case LAND_OFFICER, MANAGE_PLOTS -> "land";
                case MILITARY -> "defense";
                case IMMIGRATION -> "immigration";
                case DIPLOMAT, NEGOTIATE_TREATY, EXTRADITE -> "foreign";
                case SUPERVISE_ELECTION, CHECK_POLLS -> "elections";
                default -> null;
            };
        }

        final String description;

        Perm(String description) {
            this.description = description;
        }
    }

    /** Constitutional settings: key -> {default, kind, description}. Kinds: bool, int, role, or a|b|c choices. */
    static final Map<String, String[]> SETTINGS = new LinkedHashMap<>();

    static {
        SETTINGS.put("sovereign_role", new String[] {"none", "role", "Head of state; appoints every office whose appointer is SOVEREIGN"});
        SETTINGS.put("ratification", new String[] {"founder", "founder|referendum", "How the constitution is adopted: by the founder alone, or by a referendum of all citizens"});
        SETTINGS.put("ratify_percent", new String[] {"60", "int", "Yes share needed in the ratification referendum, exclusive"});
        SETTINGS.put("amendment_method", new String[] {"legislature", "legislature|referendum|sovereign", "Who amends the constitution after ratification"});
        SETTINGS.put("referendum_hours", new String[] {"72", "int", "How long citizen referendums stay open"});
        SETTINGS.put("vote_hours", new String[] {"48", "int", "How long legislative votes stay open"});
        SETTINGS.put("auto_close_votes", new String[] {"true", "bool", "Close and count legislative votes automatically when their time is up"});
        SETTINGS.put("quorum_percent", new String[] {"50", "int", "Share of eligible voters who must vote for a result to count"});
        SETTINGS.put("pass_percent", new String[] {"50", "int", "Yes share (of yes+no) needed to pass ordinary proposals, exclusive"});
        SETTINGS.put("amend_percent", new String[] {"66", "int", "Yes share needed for amendments, impeachments, role changes and veto overrides, exclusive"});
        SETTINGS.put("max_open_proposals", new String[] {"5", "int", "Open proposals any one member may have at once"});
        SETTINGS.put("veto_enabled", new String[] {"false", "bool", "Passed bills need assent from a VETO holder, who may veto them"});
        SETTINGS.put("veto_hours", new String[] {"24", "int", "Hours a VETO holder has to act before a bill becomes law without assent"});
        SETTINGS.put("treaty_ratification", new String[] {"signer", "signer|legislature", "Whether a SIGN_TREATY holder's signature binds the nation, or the legislature must also approve"});
        SETTINGS.put("penalty_unit", new String[] {"days", "days|hours|mc_days", "Unit for prison terms in the criminal code (real days, real hours, or 20-minute Minecraft days)"});
        SETTINGS.put("max_sentence", new String[] {"30", "int", "Longest prison term any sentence may impose, in penalty units"});
        SETTINGS.put("fines_enabled", new String[] {"true", "bool", "Courts may impose fines"});
        SETTINGS.put("fine_currency", new String[] {"DIAMOND", "material", "Item used for fines, damages, bail and the treasury"});
        SETTINGS.put("fine_due_hours", new String[] {"72", "int", "Hours to pay a fine or judgment before it is overdue"});
        SETTINGS.put("unpaid_fine_action", new String[] {"warrant", "warrant|none", "What happens when a fine goes unpaid"});
        SETTINGS.put("civil_default_action", new String[] {"none", "warrant|none", "What happens when a civil judgment goes unpaid"});
        SETTINGS.put("double_jeopardy", new String[] {"true", "bool", "Nobody can be tried twice for the same code section after a verdict"});
        SETTINGS.put("warrant_expiry_hours", new String[] {"168", "int", "Warrants expire after this many hours (0 = never)"});
        SETTINGS.put("case_records_public", new String[] {"true", "bool", "Anyone may read case files and threads; if false only parties and citizens"});
        SETTINGS.put("jury_trials", new String[] {"true", "bool", "Criminal trials are decided by a jury unless a bench trial is granted"});
        SETTINGS.put("jury_size", new String[] {"5", "int", "Jurors called per trial"});
        SETTINGS.put("civil_liable_percent", new String[] {"0", "int", "Percent of a civil jury needed to hold someone liable, unless a law the claim cites says otherwise (0 = as jury_verdict)"});
        SETTINGS.put("sentence_limit", new String[] {"law", "law|requested", "The most a judge may impose: what the law allows, or what the prosecution asked for"});
        SETTINGS.put("suspended_sentences", new String[] {"true", "bool", "Judges may suspend a prison sentence, served only if its conditions are broken"});
        SETTINGS.put("suspended_max", new String[] {"0", "int", "Longest prison sentence a judge may suspend, in penalty units (0 = no limit)"});
        SETTINGS.put("jury_verdict", new String[] {"unanimous", "unanimous|majority", "Jury votes needed to convict"});
        SETTINGS.put("jury_deadlock", new String[] {"mistrial", "mistrial|acquit", "What a hung jury means"});
        SETTINGS.put("jury_strikes", new String[] {"2", "int", "Jurors each side may strike without giving a reason"});
        SETTINGS.put("trial_in_absentia", new String[] {"false", "bool", "Trials may convene without the defendant present"});
        SETTINGS.put("record_trials", new String[] {"true", "bool", "What is said in an in-game trial is written down on the case page"});
        SETTINGS.put("court_absence_minutes", new String[] {"10", "int", "Minutes a judge may be gone before the court day ends by itself (0 = never)"});
        SETTINGS.put("court_radius", new String[] {"24", "int", "Blocks from the judge that parties must be within to convene an in-game trial"});
        SETTINGS.put("court_chat", new String[] {"trial", "text", "In-game trials: trial (a chat of its own for each trial), same (everyone in one group chat), the name of the court's group chat, or off"});
        SETTINGS.put("defense_needs_bar", new String[] {"true", "bool", "Defense counsel must hold a role with DEFEND"});
        SETTINGS.put("allow_pro_se", new String[] {"true", "bool", "Defendants may represent themselves"});
        SETTINGS.put("appeals_enabled", new String[] {"true", "bool", "Convictions and civil judgments may be appealed"});
        SETTINGS.put("appeal_window_hours", new String[] {"72", "int", "Hours after a verdict to file an appeal"});
        SETTINGS.put("max_appeals", new String[] {"1", "int", "Appeals allowed per case"});
        SETTINGS.put("hearing_reminder_minutes", new String[] {"15", "int", "Remind parties this long before a scheduled hearing"});
        SETTINGS.put("bail_enabled", new String[] {"true", "bool", "Judges may set bail for detained defendants"});
        SETTINGS.put("bail_max", new String[] {"256", "int", "Highest bail a judge may set"});
        SETTINGS.put("bail_forfeit_on_absence", new String[] {"true", "bool", "Bail is forfeited if the defendant misses a trial that convenes without them"});
        SETTINGS.put("civil_suits", new String[] {"true", "bool", "The courts hear civil lawsuits"});
        SETTINGS.put("civil_outsiders_may_sue", new String[] {"true", "bool", "Non-citizens may file lawsuits here"});
        SETTINGS.put("civil_jury", new String[] {"false", "bool", "Civil suits are decided by a jury"});
        SETTINGS.put("civil_max_damages", new String[] {"1000", "int", "Highest damages a civil suit may claim"});
        SETTINGS.put("arrest_needs_warrant", new String[] {"true", "bool", "Officers can only cuff people with an active warrant from this nation"});
        SETTINGS.put("cuffs_enabled", new String[] {"true", "bool", "Police may handcuff at all"});
        SETTINGS.put("cuff_max_minutes", new String[] {"60", "int", "Cuffs come off automatically if the suspect is not in a cell by then"});
        SETTINGS.put("rearrest_cooldown_minutes", new String[] {"5", "int", "After cuffs time out, that officer cannot cuff the same person for this long"});
        SETTINGS.put("cuff_leash_length", new String[] {"4", "int", "Blocks of slack on the cuff lead"});
        SETTINGS.put("cuffed_can_chat", new String[] {"true", "bool", "People in cuffs may talk in chat"});
        SETTINGS.put("detention_max_hours", new String[] {"48", "int", "Longest anyone may be held without trial before automatic release"});
        SETTINGS.put("prisoners_can_chat", new String[] {"true", "bool", "Prisoners may talk in chat"});
        SETTINGS.put("prisoners_can_run", new String[] {"false", "bool", "Prisoners may stand for election"});
        SETTINGS.put("remove_offices_on_conviction", new String[] {"true", "bool", "Convictions strip offices flagged remove_on_conviction (off: nobody loses office)"});
        SETTINGS.put("habeas_corpus", new String[] {"true", "bool", "Prisoners may petition server staff for habeas corpus"});
        SETTINGS.put("poll_checker_required", new String[] {"true", "bool", "A poll checker must certify results before winners take office"});
        SETTINGS.put("election_staff_hours", new String[] {"48", "int", "Hours to fill an empty election job, or for its holder to act, before the election goes on without them (0: wait for them)"});
        SETTINGS.put("supervisor_may_run", new String[] {"true", "bool", "Whoever runs an election may also stand in it; someone independent then decides about the result, and everyone can vote on the website"});
        SETTINGS.put("election_auto_count", new String[] {"true", "bool", "Votes are counted as soon as voting closes"});
        SETTINGS.put("election_rejections", new String[] {"1", "int", "Times the result for an office may be rejected and voted on again before it stands (0: never)"});
        SETTINGS.put("election_turnout_percent", new String[] {"0", "int", "Minimum turnout of the electorate for an election to count"});
        SETTINGS.put("web_voting", new String[] {"false", "bool", "Citizens may also vote in elections on the website"});
        SETTINGS.put("discord_webhook", new String[] {"none", "text", "Discord webhook URL for public announcements"});
        SETTINGS.put("notify_discord_dm", new String[] {"true", "bool", "Send important notices (summons, charges, jury duty) as Discord DMs to linked accounts"});
        SETTINGS.put("coup_rule", new String[] {"group_owner", "group_owner|none", "Whether whoever owns the NameLayer group can seize the government (/nation seize)"});
        SETTINGS.put("coup_purge", new String[] {"true", "bool", "A coup vacates every office"});
        SETTINGS.put("emergency_powers", new String[] {"false", "bool", "The constitution allows a state of emergency"});
        SETTINGS.put("emergency_max_hours", new String[] {"72", "int", "Longest a state of emergency may last"});
        SETTINGS.put("emergency_detention_hours", new String[] {"168", "int", "Detention limit without trial during an emergency"});
        SETTINGS.put("departments_enforced", new String[] {"false", "bool", "Powers only count when the office sits in a department with that jurisdiction"});
        SETTINGS.put("department_policies", new String[] {"true", "bool", "Department heads may change the policies of their department"});
        SETTINGS.put("department_vote_hours", new String[] {"24", "int", "How long a department votes on a change of policy"});
        SETTINGS.put("payroll_enabled", new String[] {"true", "bool", "Pay salaries automatically"});
        SETTINGS.put("payroll_period_hours", new String[] {"168", "int", "Hours between paydays"});
        SETTINGS.put("treasury_allow_debt", new String[] {"true", "bool", "Unpaid wages stay owed (the balance goes negative) instead of being cancelled"});
        SETTINGS.put("spend_limit_per_day", new String[] {"0", "int", "Most a treasurer may spend by hand per day (0 = no limit)"});
        SETTINGS.put("tax_enabled", new String[] {"true", "bool", "Collect taxes"});
        SETTINGS.put("tax_period_hours", new String[] {"168", "int", "Hours between tax collections, unless a tax law says otherwise"});
        SETTINGS.put("tax_period_by_law", new String[] {"true", "bool", "The legislature may set how often taxes are collected by ordinary law"});
        SETTINGS.put("tax_period_min_hours", new String[] {"24", "int", "Fewest hours a tax law may put between collections"});
        SETTINGS.put("tax_collection", new String[] {"automatic", "automatic|collectors|both", "Taxes are taken from inventories automatically, by tax collectors in person, or both"});
        SETTINGS.put("tax_grace_hours", new String[] {"72", "int", "Hours to pay a tax bill before it is delinquent"});
        SETTINGS.put("tax_delinquency_action", new String[] {"none", "warrant|none", "What happens to delinquent taxpayers"});
        SETTINGS.put("tax_collector_commission", new String[] {"5", "int", "Percent of each collection paid to the collector"});
        SETTINGS.put("tax_collector_range", new String[] {"6", "int", "Blocks a tax collector must be within"});
        SETTINGS.put("income_tax_withholding", new String[] {"true", "bool", "Income tax is withheld from salaries at payday"});
        SETTINGS.put("plot_free_transfers", new String[] {"true", "bool", "Allow plot ownership transfers without approval"});
        SETTINGS.put("plot_requests", new String[] {"true", "bool", "Citizens may request plot registration (a registrar approves)"});
        SETTINGS.put("plot_max_area", new String[] {"10000", "int", "Largest plot area in blocks"});
        SETTINGS.put("business_registration_fee", new String[] {"10", "int", "Fee to register a business, refunded if denied"});
        SETTINGS.put("business_requires_citizenship", new String[] {"true", "bool", "Only citizens may register businesses"});
        SETTINGS.put("business_max_per_owner", new String[] {"3", "int", "Businesses one person may own"});
        SETTINGS.put("business_types", new String[] {"shop,farm,factory,bank,mine,transport,construction,services,media", "text", "Kinds of business that can be registered"});
        SETTINGS.put("arrest_on_private_property", new String[] {"warrant", "allowed|warrant|search_warrant", "What makes an arrest on private property lawful: nothing, an arrest warrant, or a search warrant for the plot (arrests without it go ahead but are recorded as warrantless for the court)"});
        SETTINGS.put("armed_entry_warning", new String[] {"true", "bool", "Warn officers with cuffs ready when they step onto private property"});
        SETTINGS.put("war_declaration", new String[] {"sovereign", "sovereign|legislature", "Who declares war: a DECLARE_WAR holder alone, or the legislature by vote"});
        SETTINGS.put("war_arrest_enemies", new String[] {"true", "bool", "In wartime, MILITARY and police may cuff enemy citizens without a warrant"});
        SETTINGS.put("pow_no_time_limit", new String[] {"true", "bool", "Prisoners of war are not released by the detention limit"});
        SETTINGS.put("release_pows_on_peace", new String[] {"true", "bool", "Prisoners of war are freed when the war ends"});
        SETTINGS.put("surrender_allows_annexation", new String[] {"true", "bool", "A nation may surrender into annexation"});
        SETTINGS.put("absorb_members", new String[] {"true", "bool", "Annexation and merger add the absorbed nation's members to this nation's group"});
        SETTINGS.put("jury_right", new String[] {"request", "none|request|mandatory", "Defendants' right to a jury: none (judge decides), on request (granted automatically), or mandatory"});
        SETTINGS.put("tax_max_percent", new String[] {"50", "int", "Constitutional cap on any tax rate or bracket"});
        SETTINGS.put("rent_by_law", new String[] {"true", "bool", "The legislature may limit rents by ordinary law"});
        SETTINGS.put("eviction_notice_hours", new String[] {"24", "int", "Notice a landlord must give before an eviction takes effect"});
        SETTINGS.put("max_warrants_per_day", new String[] {"10", "int", "Warrants one official may issue per day"});
        SETTINGS.put("treasury_self_payment", new String[] {"false", "bool", "Treasurers may pay themselves from the treasury by hand"});
        SETTINGS.put("citations_enabled", new String[] {"true", "bool", "Police may write tickets for ticketable offences"});
        SETTINGS.put("citation_contest_hours", new String[] {"48", "int", "Hours to pay or contest a ticket before it becomes a fine"});
        SETTINGS.put("citation_requires_presence", new String[] {"true", "bool", "The officer must be near the person, in game, to write a ticket"});
        SETTINGS.put("citation_range", new String[] {"8", "int", "Blocks an officer must be within to write a ticket"});
        SETTINGS.put("max_citations_per_day", new String[] {"20", "int", "Tickets one officer may write per day"});
        SETTINGS.put("case_deadline_days", new String[] {"14", "int", "Days from filing to verdict before the speedy-trial rule acts"});
        SETTINGS.put("speedy_trial_action", new String[] {"escalate", "dismiss|escalate", "When a case misses its deadline: dismiss it, or take it from the judge and reassign"});
        SETTINGS.put("max_reschedules", new String[] {"3", "int", "How many times a judge may reschedule a hearing"});
        SETTINGS.put("judicial_tenure", new String[] {"true", "bool", "Judges can only be removed by impeachment, never at will"});
        SETTINGS.put("judge_appointment_cooldown_hours", new String[] {"24", "int", "Newly appointed judges must wait this long before hearing cases (stops court-packing for one case)"});
        SETTINGS.put("case_assignment", new String[] {"self", "self|random", "Judges take cases themselves, or each case gets a random eligible judge"});
        SETTINGS.put("jury_pool", new String[] {"all", "online|all", "Jurors are drawn from online citizens only, or from all eligible citizens (summoned by mail and Discord)"});
        SETTINGS.put("jury_min_pool", new String[] {"6", "int", "A jury can only be drawn when at least this many eligible jurors exist"});
        SETTINGS.put("jury_response_hours", new String[] {"24", "int", "Unanswered jury summonses lapse after this long"});
        SETTINGS.put("conflict_of_interest", new String[] {"true", "bool", "Judges may not hear cases involving their own department colleagues or business partners"});
        SETTINGS.put("ex_post_facto_protection", new String[] {"true", "bool", "Nobody can be charged under a law enacted after the offence"});
        SETTINGS.put("max_warrants_per_target", new String[] {"2", "int", "Active warrants one nation may hold against one person"});
        SETTINGS.put("warrant_requires_judge", new String[] {"false", "bool", "Warrants from anyone but a judge need a judge's approval"});
        SETTINGS.put("redetention_cooldown_hours", new String[] {"24", "int", "After release from detention, the same nation cannot detain the person again this soon without a new warrant"});
        SETTINGS.put("arrest_jurisdiction", new String[] {"anywhere", "anywhere|own_land", "Where police may arrest: anywhere, or only on this nation's registered land (wartime and extradition excepted)"});
        SETTINGS.put("max_cases_per_target_per_week", new String[] {"3", "int", "Cases one prosecutor or plaintiff may file against the same person per week"});
        SETTINGS.put("civil_filing_fee", new String[] {"0", "int", "Fee to file a lawsuit (paid in game, refunded if the plaintiff wins)"});
        SETTINGS.put("frivolous_costs", new String[] {"10", "int", "Costs a plaintiff pays the defendant when a suit is dismissed as frivolous"});
        SETTINGS.put("max_exempt_roles", new String[] {"3", "int", "Most offices a tax law may exempt"});
        SETTINGS.put("tax_zone_max_ratio", new String[] {"4", "int", "Highest zone property rate may be at most this many times the lowest"});
        SETTINGS.put("salary_raise_delay", new String[] {"hours", "none|hours|next_election", "Pay raises take effect at once, after a delay, or only after the next certified election"});
        SETTINGS.put("salary_raise_delay_hours", new String[] {"168", "int", "Delay before pay raises take effect"});
        SETTINGS.put("max_salary", new String[] {"0", "int", "Highest salary any office may have per payday (0 = no cap)"});
        SETTINGS.put("emergency_cooldown_hours", new String[] {"168", "int", "Hours that must pass between emergencies"});
        SETTINGS.put("emergency_extension_needs_legislature", new String[] {"true", "bool", "Extending an emergency needs a legislative vote"});
        SETTINGS.put("coup_delay_minutes", new String[] {"30", "int", "A seizure of power is announced and only takes effect after this delay"});
        SETTINGS.put("auto_audit_hours", new String[] {"24", "int", "Count the vaults against the books automatically this often (0 = never)"});
        SETTINGS.put("vault_removal_second_official", new String[] {"true", "bool", "Removing a vault that holds money needs a second treasurer to confirm"});
        SETTINGS.put("rent_change_notice_hours", new String[] {"72", "int", "Notice before a rent increase takes effect"});
        SETTINGS.put("max_rent_increase_percent", new String[] {"50", "int", "Largest rent increase allowed at once"});
        SETTINGS.put("amendment_cooldown_hours", new String[] {"24", "int", "Hours between constitutional amendments"});
        SETTINGS.put("amendment_confirmations", new String[] {"1", "int", "Votes an amendment must pass (2 = a second confirming vote later)"});
        SETTINGS.put("amendment_confirm_delay_hours", new String[] {"24", "int", "Hours before the confirming vote on an amendment may close"});
        SETTINGS.put("election_min_hours", new String[] {"24", "int", "Shortest voting period an election may have"});
        SETTINGS.put("election_notice_hours", new String[] {"12", "int", "Candidate filing must stay open at least this long before voting opens"});
        SETTINGS.put("ballot_measures", new String[] {"true", "bool", "Elections may carry ballot measures (amendments, bills, questions)"});
        SETTINGS.put("measures_by", new String[] {"both", "legislature|initiative|both", "Who can put measures on a ballot: the legislature by vote, citizens by petition, or both"});
        SETTINGS.put("measure_pass_percent", new String[] {"50", "int", "Yes share needed for an ordinary ballot measure, exclusive (amendments use amend_percent)"});
        SETTINGS.put("initiative_signatures_percent", new String[] {"10", "int", "Share of citizens who must sign a petition to put it on the ballot"});
        SETTINGS.put("intake_alerts", new String[] {"true", "bool", "Alert prosecutors when suspects are cuffed"});
        SETTINGS.put("arrest_evidence", new String[] {"true", "bool", "Record location, time and nearby players"});
        SETTINGS.put("prison_visits", new String[] {"true", "bool", "Allow supervised visits and private calls"});
        SETTINGS.put("work_release", new String[] {"true", "bool", "Allow temporary leave for work, labour or visits"});
        SETTINGS.put("escape_section", new String[] {"none", "text", "Criminal code section for escape charges"});
        SETTINGS.put("recapture_bounty", new String[] {"0", "int", "Reward in treasury items on recapture"});
        SETTINGS.put("limitation_days", new String[] {"0", "int", "Filing limit from the offence date (0 disables)"});
        SETTINGS.put("repeat_percent", new String[] {"0", "int", "Extra maximum prison time per prior conviction"});
        SETTINGS.put("attempt_percent", new String[] {"50", "int", "Maximum prison percentage for attempts"});
        SETTINGS.put("conspiracy_percent", new String[] {"100", "int", "Maximum prison percentage for conspiracy"});
        SETTINGS.put("expunge_days", new String[] {"30", "int", "Minimum conviction age before expungement"});
        SETTINGS.put("contempt_max", new String[] {"10", "int", "Maximum contempt fine"});
        SETTINGS.put("class_actions", new String[] {"true", "bool", "Allow parties to opt into civil suits"});
        SETTINGS.put("conditional_release", new String[] {"true", "bool", "Allow probation, community service and parole"});
        SETTINGS.put("committee_role", new String[] {"none", "role", "Committee office reviewing bills before floor votes"});
        SETTINGS.put("upper_role", new String[] {"none", "role", "Second chamber role for bills"});
        SETTINGS.put("debate_hours", new String[] {"0", "int", "Minimum debate time before voting on proposals"});
        SETTINGS.put("filibuster_hours", new String[] {"0", "int", "Maximum one-time debate extension in hours"});
        SETTINGS.put("proxy_votes", new String[] {"false", "bool", "Allow delegated legislative votes"});
        SETTINGS.put("line_veto", new String[] {"false", "bool", "Allow vetoing individual code sections before assent"});
        SETTINGS.put("order_hours", new String[] {"24", "int", "Maximum duration of an executive order"});
        SETTINGS.put("auto_elections", new String[] {"true", "bool", "Open election filing when an elected term expires"});
        SETTINGS.put("campaign_cap", new String[] {"0", "int", "Declared campaign spending limit per candidate"});
        SETTINGS.put("runoff", new String[] {"false", "bool", "Require a majority in single-seat plurality elections"});
        SETTINGS.put("registration_hours", new String[] {"0", "int", "Registration cutoff hours before voting opens (0 disables)"});
        SETTINGS.put("citizenship_days", new String[] {"0", "int", "Minimum observed citizenship days for voting"});
        SETTINGS.put("absentee", new String[] {"false", "bool", "Allow absentee voting through the website"});
        SETTINGS.put("license_required", new String[] {"none", "text", "A kind of business that needs a licence of the same name, besides those the law names"});
        SETTINGS.put("license_fine", new String[] {"0", "int", "Fine for operating without a licence, unless that licence has its own"});
        SETTINGS.put("tariff_percent", new String[] {"0", "int", "Tariff on declared imports"});
        SETTINGS.put("minimum_wage", new String[] {"0", "int", "Minimum wage for registered firms"});
        SETTINGS.put("price_cap", new String[] {"0", "int", "Maximum allowed sale price (0 disables)"});
        SETTINGS.put("trade_fine", new String[] {"0", "int", "Penalty for wage or price violations"});
        SETTINGS.put("welfare_floor", new String[] {"0", "int", "Top up players below this carried item balance"});
        SETTINGS.put("welfare_hours", new String[] {"168", "int", "Cooldown between welfare grants"});
        SETTINGS.put("inactive_days", new String[] {"90", "int", "Days offline before inheritance or reversion"});
        SETTINGS.put("bankruptcy_percent", new String[] {"50", "int", "Percentage of eligible debts discharged"});
        SETTINGS.put("transfer_percent", new String[] {"0", "int", "Tax retained on a land sale"});
        SETTINGS.put("zoning_fine", new String[] {"0", "int", "Fine for a recorded zoning violation"});
        SETTINGS.put("permit_required", new String[] {"false", "bool", "Require an active building permit in zoning inspections"});
        SETTINGS.put("immunity", new String[] {"true", "bool", "Respect accredited envoys"});
        SETTINGS.put("mutual_defense", new String[] {"true", "bool", "Enter a defensive war under an alliance"});
        SETTINGS.put("dual_citizenship", new String[] {"true", "bool", "Allow naturalisation with another citizenship"});
        SETTINGS.put("immigration", new String[] {"true", "bool", "People may apply for permits to visit, work or live here"});
        SETTINGS.put("citizenship_by_approval", new String[] {"true", "bool", "Someone invited to the nation's group becomes a citizen only once an official accepts them. If not, the invitation is enough"});
        SETTINGS.put("custom_rules", new String[] {"true", "bool", "The nation can write its own rules on the website, from forms, conditions and results"});
        SETTINGS.put("rule_auto_citizenship", new String[] {"false", "bool", "A custom rule may make someone a citizen without an official looking at it"});
        SETTINGS.put("rule_fee_limit", new String[] {"10", "int", "The most a custom rule may charge when a department started it and not a law"});
        SETTINGS.put("rule_daily_limit", new String[] {"20", "int", "How many people a day a custom rule accepts by itself. After that an official decides"});
        SETTINGS.put("activity_minutes", new String[] {"10", "int", "Minutes someone must spend on the nation's land for a day to count as active"});
        SETTINGS.put("statistics_public", new String[] {"false", "bool", "Everyone may look up the activity of anyone here. If not, only officials and the person"});
        SETTINGS.put("review_hours", new String[] {"24", "int", "Naturalisation review period"});
        SETTINGS.put("resident_vote", new String[] {"false", "bool", "Give residents the franchise"});
        SETTINGS.put("honorary_vote", new String[] {"false", "bool", "Give honorary citizens the franchise"});
        SETTINGS.put("exile_sentences", new String[] {"false", "bool", "Allow judicial removal from NameLayer"});
        Civic.usage.forEach((key, syntax) -> SETTINGS.put("access_" + key, new String[] {"any","text","Additional access for " + syntax + " (any, off or role name)"}));
        SETTINGS.put("judicial_review", new String[]{"true","bool","Citizens may challenge laws, judgments and orders as unconstitutional (/review)"});
        SETTINGS.put("supreme_quorum", new String[]{"2","int","Fewest justices who must sit and vote for a supreme court ruling to bind"});
        SETTINGS.put("combat_observation", new String[]{"true","bool","Record PvP hits witnessed by on-duty officers"});
        SETTINGS.put("witness_radius", new String[]{"24","int","Distance from the victim within which officers observe a hit (1-96 blocks)"});
        SETTINGS.put("probable_cause", new String[]{"true","bool","Permit a witnessing officer to arrest the first observed attacker without a warrant"});
        SETTINGS.put("probable_cause_seconds", new String[]{"90","int","Time from the witnessed opening hit to use probable cause (1-600 seconds)"});
        SETTINGS.put("combat_gap_seconds", new String[]{"120","int","Silence separating fights between the same players (10-900 seconds)"});
        SETTINGS.put("public_defense", new String[]{"automatic","automatic|request|off","Appoint public defenders on filing or on request"});
        SETTINGS.put("defender_caseload", new String[]{"5","int","Maximum simultaneous public defense assignments per player"});
        SETTINGS.put("case_bonus_cap", new String[]{"64","int","Highest case bonus (set by law with casepay) one side may earn per case; 0 disables bonuses"});
        SETTINGS.put("web_session_days", new String[] {"7", "int", "How long a website login lasts"});
    }

    static final class Role {
        final String name;
        String appointedBy;
        String eligibleRole;
        boolean removeOnConviction = true;
        int seats;
        String department;
        final EnumSet<Perm> perms = EnumSet.noneOf(Perm.class);
        final Set<UUID> holders = new LinkedHashSet<>();
        final Map<UUID, Long> since = new java.util.HashMap<>();
        int termDays;
        int maxTerms;
        String termMode = "consecutive";
        /** player -> past and current terms as {started, ended (0 while serving)}. */
        final Map<UUID, List<long[]>> terms = new java.util.HashMap<>();

        /** Terms counted toward the limit: all of them (lifetime), or the current unbroken run (consecutive). */
        int termsServed(UUID player) {
            List<long[]> list = new ArrayList<>(terms.getOrDefault(player, List.of()));
            if (termMode.equals("lifetime")) {
                return list.size();
            }
            list.sort((x, y) -> Long.compare(y[0], x[0]));
            long gap = Math.max(1, termDays) * 86_400_000L;
            int count = 0;
            long nextStart = System.currentTimeMillis();
            for (long[] t : list) {
                long end = t[1] == 0 ? System.currentTimeMillis() : t[1];
                if (nextStart - end > gap) {
                    break;
                }
                count++;
                nextStart = t[0];
            }
            return count;
        }

        Role(String name, String appointedBy) {
            this.name = name;
            this.appointedBy = appointedBy;
        }

        boolean isCitizen() {
            return name.equalsIgnoreCase(CITIZEN);
        }
    }

    static final class Department {
        final String name;
        final Set<String> jurisdictions = new LinkedHashSet<>();
        String headRole;
        Integer budget;
        /** How its policies change: head, vote or law. */
        String policies = "head";
        /** Policies the legislature keeps to itself. */
        final Set<String> reserved = new LinkedHashSet<>();

        Department(String name) {
            this.name = name;
        }
    }

    /** Supplies the live variables (citizens, cash, ...) that formula settings can use. */
    static java.util.function.Function<Nation, Map<String, Double>> variables;

    static final Set<String> JURISDICTIONS = Set.of("justice", "police", "corrections", "revenue", "treasury", "commerce", "land", "defense",
        "foreign", "elections", "legislature", "interior", "immigration");

    static final class Nation {
        int id;
        String group;
        GovType type;
        UUID founder;
        boolean ratified;
        String status = "active";
        long emergencyUntil;
        long lastEmergencyEnd;
        long lastAmendment;
        long created;
        UUID coupBy;
        long coupAt;
        final Map<String, String> orders = new java.util.concurrent.ConcurrentHashMap<>();
        final Map<String, String> settings = new LinkedHashMap<>();
        final Map<String, Role> roles = new LinkedHashMap<>();
        final Map<String, Department> departments = new LinkedHashMap<>();

        boolean active() {
            return status.equals("active");
        }

        boolean emergency() {
            return emergencyUntil > System.currentTimeMillis();
        }

        Department department(String name) {
            return name == null ? null : departments.get(name.toLowerCase());
        }

        Department addDepartment(String name, String jurisdictions, String head) {
            Department d = new Department(name);
            for (String j : jurisdictions.split(",")) {
                if (!j.isBlank()) {
                    d.jurisdictions.add(j.trim().toLowerCase());
                }
            }
            d.headRole = head;
            departments.put(name.toLowerCase(), d);
            return d;
        }

        Role role(String name) {
            return name == null ? null : roles.get(name.toLowerCase());
        }

        String setting(String key) {
            if (emergency()) {
                switch (key) {
                    case "arrest_needs_warrant" -> {
                        return "false";
                    }
                    case "arrest_on_private_property" -> {
                        return "allowed";
                    }
                    case "detention_max_hours" -> {
                        return settings.getOrDefault("emergency_detention_hours", SETTINGS.get("emergency_detention_hours")[0]);
                    }
                    default -> {
                    }
                }
            }
            return orders.getOrDefault(key,settings.getOrDefault(key, SETTINGS.get(key)[0]));
        }

        boolean flag(String key) {
            return Boolean.parseBoolean(setting(key));
        }

        int number(String key) {
            String v = setting(key);
            try {
                return Integer.parseInt(v);
            } catch (NumberFormatException e) {
                try {
                    return (int) Math.floor(Expr.eval(v, variables == null ? Map.of() : variables.apply(this)));
                } catch (RuntimeException bad) {
                    return Integer.parseInt(SETTINGS.get(key)[0]);
                }
            }
        }

        Role addRole(String name, String appointedBy, Perm... perms) {
            Role role = new Role(name, appointedBy);
            role.perms.addAll(List.of(perms));
            roles.put(name.toLowerCase(), role);
            return role;
        }
    }

    private final GovernmentPlugin plugin;
    private final Map<Integer, Nation> byId = new LinkedHashMap<>();
    private final Map<String, Nation> byGroup = new LinkedHashMap<>();

    Nations(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ loading and lookup

    void load(Connection c) throws SQLException {
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_nations")) {
            Nation n = new Nation();
            n.id = Db.i(r, "id");
            n.group = Db.s(r, "grp");
            n.type = GovType.valueOf(Db.s(r, "gov_type"));
            n.founder = Db.u(r, "founder");
            n.ratified = Db.b(r, "ratified");
            n.status = Db.s(r, "status") == null ? "active" : Db.s(r, "status");
            n.emergencyUntil = Db.t(r, "emergency_until") == null ? 0 : Db.t(r, "emergency_until").getTime();
            n.lastEmergencyEnd = Db.t(r, "last_emergency_end") == null ? 0 : Db.t(r, "last_emergency_end").getTime();
            n.lastAmendment = Db.t(r, "last_amendment") == null ? 0 : Db.t(r, "last_amendment").getTime();
            n.created = Db.t(r, "created") == null ? System.currentTimeMillis() : Db.t(r, "created").getTime();
            n.coupBy = Db.u(r, "coup_by");
            n.coupAt = Db.t(r, "coup_at") == null ? 0 : Db.t(r, "coup_at").getTime();
            if (r.get("absorbed_into") != null) {
                absorbedInto.put(n.id, Db.i(r, "absorbed_into"));
            }
            byId.put(n.id, n);
            byGroup.put(n.group.toLowerCase(), n);
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_settings")) {
            Nation n = byId.get(Db.i(r, "nation_id"));
            if (n != null) {
                n.settings.put(Db.s(r, "k"), Db.s(r, "v"));
            }
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_roles")) {
            Nation n = byId.get(Db.i(r, "nation_id"));
            if (n != null) {
                Role role = n.addRole(Db.s(r, "name"), Db.s(r, "appointed_by"));
                role.eligibleRole = Db.s(r, "eligible_role");
                role.removeOnConviction = Db.b(r, "remove_on_conviction");
                role.seats = Db.i(r, "seats");
                role.department = Db.s(r, "department");
                role.termDays = Db.i(r, "term_days");
                role.maxTerms = Db.i(r, "max_terms");
                role.termMode = Db.s(r, "term_limit_mode") == null ? "consecutive" : Db.s(r, "term_limit_mode");
            }
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_role_terms")) {
            Nation n = byId.get(Db.i(r, "nation_id"));
            Role role = n == null ? null : n.role(Db.s(r, "role"));
            if (role != null) {
                role.terms.computeIfAbsent(Db.u(r, "player"), k -> new ArrayList<>())
                    .add(new long[] {Db.t(r, "started").getTime(), Db.t(r, "ended") == null ? 0 : Db.t(r, "ended").getTime()});
            }
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_departments")) {
            Nation n = byId.get(Db.i(r, "nation_id"));
            if (n != null) {
                Department d = n.addDepartment(Db.s(r, "name"), Db.s(r, "jurisdictions"), Db.s(r, "head_role"));
                d.budget = r.get("budget") == null ? null : Db.i(r, "budget");
                d.policies = Db.s(r, "policies");
                d.reserved.addAll(List.of(Db.s(r, "reserved").split(",")));
                d.reserved.remove("");
            }
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_role_perms")) {
            Nation n = byId.get(Db.i(r, "nation_id"));
            Role role = n == null ? null : n.role(Db.s(r, "role"));
            if (role != null) {
                role.perms.add(Perm.valueOf(Db.s(r, "perm")));
            }
        }
        for (Map<String, Object> r : Db.rows(c, "SELECT * FROM gov_role_holders")) {
            Nation n = byId.get(Db.i(r, "nation_id"));
            Role role = n == null ? null : n.role(Db.s(r, "role"));
            if (role != null) {
                role.holders.add(Db.u(r, "player"));
                role.since.put(Db.u(r, "player"), Db.t(r, "since") == null ? 0L : Db.t(r, "since").getTime());
            }
        }
    }

    /** Adds a nation built elsewhere (the demo seed) to the in-memory registry. */
    void register(Nation n) {
        byId.put(n.id, n);
        byGroup.put(n.group.toLowerCase(), n);
    }

    Nation get(String group) {
        return group == null ? null : byGroup.get(group.toLowerCase());
    }

    Nation get(int id) {
        return byId.get(id);
    }

    Collection<Nation> all() {
        return byId.values();
    }

    Nation require(CommandSender sender, String group) {
        Nation n = get(group);
        if (n == null) {
            Msg.err(sender, group == null ? "Name a nation." : "No nation has been founded on group " + group + ".");
            return null;
        }
        if (!n.active()) {
            Nation into = absorbedInto.containsKey(n.id) ? byId.get(absorbedInto.get(n.id)) : null;
            Msg.err(sender, n.group + " no longer exists as a nation (" + n.status + (into == null ? "" : " into " + into.group) + ").");
            return null;
        }
        return fenced(sender, n) ? null : n;
    }

    /** The active nations a player belongs to or serves. */
    List<Nation> of(UUID player) {
        return all().stream().filter(n -> n.active() && (isCitizen(n, player) || n.roles.values().stream().anyMatch(r -> r.holders.contains(player)))).toList();
    }

    /** The nation for a read-only command. Without a name it is the player's own nation, or a list to click if there are several. */
    Nation pick(CommandSender sender, String group, String command) {
        Actor a = Actor.of(sender);
        if (group != null || a == null) {
            return require(sender, group);
        }
        List<Nation> mine = of(a.getUniqueId());
        if (mine.size() == 1) {
            return fenced(sender, mine.get(0)) ? null : mine.get(0);
        }
        if (mine.isEmpty()) {
            Msg.err(sender, "Name a nation: " + command + " <nation>");
            return null;
        }
        StringBuilder out = new StringBuilder("<yellow>Which nation?</yellow> <gray>Click one:");
        mine.stream().limit(12).forEach(n -> out.append(" <click:run_command:'").append(command).append(' ').append(n.group).append("'><aqua><u>")
            .append(Msg.esc(n.group)).append("</u></aqua></click>"));
        Msg.send(sender, out.toString());
        return null;
    }

    final Map<Integer, Integer> absorbedInto = new java.util.HashMap<>();

    /** A demo persona may only act in its own demo nation. Explains and returns true when this is another nation. */
    static boolean fenced(CommandSender sender, Nation n) {
        if (sender instanceof Web.WebSender w && w.fence > 0 && (n == null || n.id != w.fence)) {
            Msg.err(sender, "Demo citizens can only act in their own demo nation.");
            return true;
        }
        return false;
    }

    boolean isCitizen(Nation n, UUID player) {
        Group g = GroupManager.getGroup(n.group);
        return g != null && g.isMember(player) && (plugin.civic() == null || (accepted(n, g, player) && plugin.civic().find(n, "exile", player) == null));
    }

    /** Whether being in the group is enough to be a citizen, or an official has to accept people first. */
    static boolean byApproval(Nation n) {
        return n.ratified && n.flag("citizenship_by_approval");
    }

    private boolean accepted(Nation n, Group g, UUID player) {
        return !byApproval(n) || g.isOwner(player) || plugin.civic().joined.getOrDefault(n.id, Map.of()).containsKey(player);
    }

    /** Every citizen. */
    List<UUID> citizens(Nation n) {
        Group g = GroupManager.getGroup(n.group);
        if (g == null) {
            return List.of();
        }
        Set<UUID> exiled = new java.util.HashSet<>();
        if (plugin.civic() != null) {
            plugin.civic().active(n, "exile").forEach(e -> exiled.add(e.subject()));
        }
        return g.getAllMembers().stream().filter(u -> !exiled.contains(u) && (plugin.civic() == null || accepted(n, g, u))).toList();
    }

    boolean holds(Nation n, Role role, UUID player) {
        return role.isCitizen() ? isCitizen(n, player) : role.holders.contains(player);
    }

    List<Role> rolesOf(Nation n, UUID player) {
        List<Role> out = new ArrayList<>();
        for (Role r : n.roles.values()) {
            if (!r.isCitizen() && r.holders.contains(player)) {
                out.add(r);
            }
        }
        return out;
    }

    boolean has(Nation n, UUID player, Perm perm) {
        if (!n.ratified && player.equals(n.founder)) {
            return true;
        }
        for (Role r : n.roles.values()) {
            // Most people hold no such office, so the settings are only read for those who do.
            if (r.perms.contains(perm) && holds(n, r, player)) {
                String jurisdiction = n.flag("departments_enforced") ? Perm.jurisdiction(perm) : null;
                if (jurisdiction == null || r.name.equalsIgnoreCase(n.setting("sovereign_role")) || inJurisdiction(n, r, jurisdiction)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean inJurisdiction(Nation n, Role r, String jurisdiction) {
        Department d = n.department(r.department);
        return d != null && d.jurisdictions.contains(jurisdiction);
    }

    /** Checks a permission and explains the refusal. */
    boolean check(Actor p, Nation n, Perm perm) {
        if (p == null) {
            return false;
        }
        if (has(n, p.getUniqueId(), perm)) {
            return true;
        }
        Msg.err(p.sender(), "You need " + perm + " in " + n.group + ". Roles with it: " + rolesWith(n, perm) + ".");
        return false;
    }

    String rolesWith(Nation n, Perm perm) {
        List<String> names = new ArrayList<>();
        for (Role r : n.roles.values()) {
            if (r.perms.contains(perm)) {
                names.add(r.name);
            }
        }
        return names.isEmpty() ? "none" : String.join(", ", names);
    }

    /** Everyone who currently holds a permission (Citizen grants expand to every group member). */
    Set<UUID> holdersOf(Nation n, Perm perm) {
        Set<UUID> out = new LinkedHashSet<>();
        for (Role r : n.roles.values()) {
            if (!r.perms.contains(perm)) {
                continue;
            }
            if (r.isCitizen()) {
                out.addAll(citizens(n));
            } else {
                out.addAll(r.holders);
            }
        }
        return out;
    }

    /** The nation a player holds a permission in, if they hold it in exactly one; otherwise null. */
    Nation onlyNationWith(UUID player, Perm perm) {
        Nation found = null;
        for (Nation n : byId.values()) {
            if (n.ratified && has(n, player, perm)) {
                if (found != null) {
                    return null;
                }
                found = n;
            }
        }
        return found;
    }

    // ------------------------------------------------------------------ mutations (main thread, written through)

    String validRoleName(Nation n, String name) {
        if (name == null || !name.matches("[A-Za-z][A-Za-z0-9_]{1,31}")) {
            return "Role names are 2-32 letters, digits or underscores.";
        }
        return n.role(name) != null ? "Role " + name + " already exists." : null;
    }

    String validAppointer(Nation n, String value) {
        String v = value.toUpperCase();
        if (v.equals("SOVEREIGN") || v.equals("LEGISLATURE") || v.equals("ELECTION")) {
            return null;
        }
        if (v.startsWith("ROLE:") && n.role(value.substring(5)) != null) {
            return null;
        }
        return "Appointer must be SOVEREIGN, LEGISLATURE, ELECTION or ROLE:<existing role>.";
    }

    String createRole(Nation n, String name, String appointedBy) {
        String error = validRoleName(n, name);
        if (error == null) {
            error = validAppointer(n, appointedBy);
        }
        if (error != null) {
            return error;
        }
        Role role = n.addRole(name, normalizeAppointer(n, appointedBy));
        plugin.db().exec(c -> Db.update(c, "INSERT INTO gov_roles (nation_id, name, appointed_by, remove_on_conviction, seats) VALUES (?, ?, ?, TRUE, 0)",
            n.id, role.name, role.appointedBy));
        return null;
    }

    String deleteRole(Nation n, String name) {
        Role role = n.role(name);
        if (role == null || role.isCitizen()) {
            return role == null ? "No role " + name + "." : "The Citizen role cannot be deleted.";
        }
        n.roles.remove(role.name.toLowerCase());
        plugin.db().exec(c -> {
            Db.update(c, "DELETE FROM gov_roles WHERE nation_id=? AND name=?", n.id, role.name);
            Db.update(c, "DELETE FROM gov_role_perms WHERE nation_id=? AND role=?", n.id, role.name);
            Db.update(c, "DELETE FROM gov_role_holders WHERE nation_id=? AND role=?", n.id, role.name);
        });
        return null;
    }

    String setPerm(Nation n, String roleName, String permName, boolean grant) {
        Role role = n.role(roleName);
        Perm perm = perm(permName);
        if (role == null || perm == null) {
            return role == null ? "No role " + roleName + "." : "No permission " + permName + ". See /role perms.";
        }
        if (grant ? !role.perms.add(perm) : !role.perms.remove(perm)) {
            return role.name + (grant ? " already has " : " does not have ") + perm + ".";
        }
        plugin.db().exec(c -> Db.update(c, grant
                ? "INSERT IGNORE INTO gov_role_perms (nation_id, role, perm) VALUES (?, ?, ?)"
                : "DELETE FROM gov_role_perms WHERE nation_id=? AND role=? AND perm=?",
            n.id, role.name, perm));
        return null;
    }

    String setRoleField(Nation n, String roleName, String key, String value) {
        Role role = n.role(roleName);
        if (role == null) {
            return "No role " + roleName + ".";
        }
        switch (key.toLowerCase()) {
            case "appointed_by" -> {
                String error = validAppointer(n, value);
                if (error != null) {
                    return error;
                }
                role.appointedBy = normalizeAppointer(n, value);
            }
            case "eligible" -> {
                if (!value.equalsIgnoreCase("none") && n.role(value) == null) {
                    return "No role " + value + ".";
                }
                role.eligibleRole = value.equalsIgnoreCase("none") ? null : n.role(value).name;
            }
            case "seats" -> {
                try {
                    role.seats = Math.max(0, Integer.parseInt(value));
                } catch (NumberFormatException e) {
                    return "Seats must be a number (0 = unlimited).";
                }
            }
            case "remove_on_conviction" -> role.removeOnConviction = Boolean.parseBoolean(value);
            case "term_days", "max_terms" -> {
                if (!value.matches("\\d{1,4}")) {
                    return key + " must be a whole number (0 = none).";
                }
                if (key.equalsIgnoreCase("term_days")) {
                    role.termDays = Integer.parseInt(value);
                } else {
                    role.maxTerms = Integer.parseInt(value);
                }
            }
            case "term_limit_mode" -> {
                if (!value.equalsIgnoreCase("consecutive") && !value.equalsIgnoreCase("lifetime")) {
                    return "term_limit_mode is consecutive or lifetime.";
                }
                role.termMode = value.toLowerCase();
            }
            default -> {
                return "Role fields: appointed_by, eligible, seats, remove_on_conviction, term_days, max_terms, term_limit_mode.";
            }
        }
        plugin.db().exec(c -> Db.update(c, "UPDATE gov_roles SET appointed_by=?, eligible_role=?, seats=?, remove_on_conviction=?, term_days=?, max_terms=?, term_limit_mode=? WHERE nation_id=? AND name=?",
            role.appointedBy, role.eligibleRole, role.seats, role.removeOnConviction, role.termDays, role.maxTerms, role.termMode, n.id, role.name));
        return null;
    }

    /** What is wrong with a value for a setting, or null. An office it names may not exist yet, so that is not checked here. */
    static String settingError(String key, String value) {
        String kind = SETTINGS.get(key.toLowerCase())[1];
        if (kind.equals("bool") && !value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false")) {
            return key + " must be true or false.";
        }
        if (kind.equals("int") && !value.matches("\\d{1,6}")) {
            String error = Expr.validate(value);
            if (error != null) {
                return key + " must be a whole number or a formula. " + error;
            }
        }
        if (kind.equals("material") && (org.bukkit.Material.matchMaterial(value) == null || !org.bukkit.Material.matchMaterial(value).isItem())) {
            return key + " must be an item name like DIAMOND.";
        }
        if (kind.equals("text") && value.length() > 250) {
            return key + " is too long.";
        }
        if (kind.contains("|") && !List.of(kind.split("\\|")).contains(value.toLowerCase())) {
            return key + " must be one of " + kind.replace("|", ", ") + ".";
        }
        return null;
    }

    /** What is wrong with the office a setting names, or null. */
    static String settingRoleError(Nation n, String key, String value) {
        if (key.toLowerCase().startsWith("access_") && !value.equals("off") && !value.equals("any") && n.role(value) == null) {
            return "Use any, off, or an existing role.";
        }
        return SETTINGS.get(key.toLowerCase())[1].equals("role") && !value.equalsIgnoreCase("none") && n.role(value) == null ? "No role " + value + "." : null;
    }

    /** A valid value as it is stored: offices and items by their exact name, choices in lower case. */
    static String normalSetting(Nation n, String key, String value) {
        String kind = SETTINGS.get(key.toLowerCase())[1];
        return switch (kind) {
            case "role" -> value.equalsIgnoreCase("none") ? "none" : n.role(value).name;
            case "material" -> org.bukkit.Material.matchMaterial(value).name();
            case "bool" -> value.toLowerCase();
            default -> kind.contains("|") ? value.toLowerCase() : value;
        };
    }

    String setSetting(Nation n, String key, String value) {
        String[] def = SETTINGS.get(key.toLowerCase());
        if (def == null) {
            return "Unknown setting. See /nation settings " + n.group + ".";
        }
        String wrong = settingError(key, value);
        if (wrong != null) {
            return wrong;
        }
        wrong = settingRoleError(n, key, value);
        if (wrong != null) {
            return wrong;
        }
        if (key.equalsIgnoreCase("discord_webhook") && !value.equals("none") && !value.startsWith("https://discord.com/api/webhooks/")) {
            return "discord_webhook must be a https://discord.com/api/webhooks/ URL or none.";
        }
        String k = key.toLowerCase();
        String finalV = normalSetting(n, key, value);
        n.settings.put(k, finalV);
        plugin.db().exec(c -> Db.update(c, "REPLACE INTO gov_settings (nation_id, k, v) VALUES (?, ?, ?)", n.id, k, finalV));
        return null;
    }

    /** Puts a player into an office after checking seats and eligibility. */
    String assign(Nation n, String roleName, UUID player, UUID actor, String how) {
        Role role = n.role(roleName);
        if (role == null || role.isCitizen()) {
            return role == null ? "No role " + roleName + "." : "Citizenship comes from membership in the NameLayer group.";
        }
        if (!isCitizen(n, player) && !plugin.immigration().mayHold(n, role, player)) {
            return Msg.name(player) + " is not a citizen (member of " + n.group + ").";
        }
        if (role.eligibleRole != null && !holds(n, n.role(role.eligibleRole), player)) {
            return Msg.name(player) + " must hold " + role.eligibleRole + " to be eligible for " + role.name + ".";
        }
        if (role.holders.contains(player)) {
            return Msg.name(player) + " already holds " + role.name + ".";
        }
        if (role.seats > 0 && role.holders.size() >= role.seats) {
            return role.name + " is full (" + role.seats + " seats). Remove someone first.";
        }
        if (role.maxTerms > 0 && role.termsServed(player) >= role.maxTerms) {
            return Msg.name(player) + " has served " + role.termsServed(player) + " " + (role.termMode.equals("lifetime") ? "" : "consecutive ") + "term(s) as "
                + role.name + ", the limit.";
        }
        role.holders.add(player);
        role.since.put(player, System.currentTimeMillis());
        role.terms.computeIfAbsent(player, k -> new ArrayList<>()).add(new long[] {System.currentTimeMillis(), 0});
        plugin.civic().write(c -> {
            Db.update(c, "INSERT INTO gov_role_terms (nation_id, role, player) VALUES (?, ?, ?)", n.id, role.name, player);
            Db.update(c, "INSERT IGNORE INTO gov_role_holders (nation_id, role, player) VALUES (?, ?, ?)", n.id, role.name, player);
            Db.log(c, n.id, "APPOINTED", actor, player, Msg.name(player) + " became " + role.name + " (" + how + ")");
        });
        plugin.announce(n, "<white>" + esc(Msg.name(player)) + "</white> is now <gold>" + esc(role.name) + "</gold> (" + esc(how) + ").");
        return null;
    }

    String unassign(Nation n, String roleName, UUID player, UUID actor, String how) {
        Role role = n.role(roleName);
        if (role == null || !role.holders.remove(player)) {
            return Msg.name(player) + " does not hold " + roleName + ".";
        }
        for (long[] t : role.terms.getOrDefault(player, List.of())) {
            if (t[1] == 0) {
                t[1] = System.currentTimeMillis();
            }
        }
        plugin.civic().write(c -> {
            Db.update(c, "UPDATE gov_role_terms SET ended=CURRENT_TIMESTAMP WHERE nation_id=? AND role=? AND player=? AND ended IS NULL", n.id, role.name, player);
            Db.update(c, "DELETE FROM gov_role_holders WHERE nation_id=? AND role=? AND player=?", n.id, role.name, player);
            Db.log(c, n.id, "REMOVED", actor, player, Msg.name(player) + " left " + role.name + " (" + how + ")");
        });
        plugin.announce(n, "<white>" + esc(Msg.name(player)) + "</white> no longer holds <gold>" + esc(role.name) + "</gold> (" + esc(how) + ").");
        return null;
    }

    static boolean judicialTenure(Nation n, Role r) {
        return n.flag("judicial_tenure") && (r.perms.contains(Perm.INTERPRET) || r.perms.contains(Perm.JUDGE) || r.perms.contains(Perm.APPEALS_JUDGE));
    }

    /** Strips offices flagged remove_on_conviction. Returns the names removed. */
    List<String> removeConvicted(Nation n, UUID player) {
        List<String> removed = new ArrayList<>();
        if (!n.flag("remove_offices_on_conviction")) {
            return removed;
        }
        for (Role r : rolesOf(n, player)) {
            if (r.removeOnConviction) {
                unassign(n, r.name, player, null, "removed on conviction");
                removed.add(r.name);
            }
        }
        return removed;
    }

    /** Who may appoint to a role: returns null if the actor may, else the reason they may not. */
    String canAppoint(Nation n, Role role, UUID actor) {
        if (has(n, actor, Perm.MANAGE_ROLES)) {
            return null;
        }
        String by = role.appointedBy;
        if (by.equals("SOVEREIGN")) {
            Role sovereign = n.role(n.setting("sovereign_role"));
            return sovereign != null && sovereign.holders.contains(actor) ? null
                : role.name + " is appointed by the sovereign (" + n.setting("sovereign_role") + ").";
        }
        if (by.startsWith("ROLE:")) {
            Role appointer = n.role(by.substring(5));
            return appointer != null && holds(n, appointer, actor) ? null : role.name + " is appointed by " + by.substring(5) + ".";
        }
        if (by.equals("LEGISLATURE")) {
            return role.name + " is appointed by the legislature: /leg propose " + n.group + " appoint " + role.name + " <player>";
        }
        return role.name + " is elected: see /election.";
    }

    private static String normalizeAppointer(Nation n, String value) {
        return value.toUpperCase().startsWith("ROLE:") ? "ROLE:" + n.role(value.substring(5)).name : value.toUpperCase();
    }

    static Perm perm(String name) {
        try {
            return name == null ? null : Perm.valueOf(name.toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ presets

    private static Role role(Nation n, String name, String appointer, String dept, int seats, Perm... perms) {
        Role r = n.addRole(name, appointer, perms);
        r.department = dept;
        r.seats = seats;
        return r;
    }

    /** Standard departments and their staff. Each department head appoints their own staff. */
    private static void standardDepartments(Nation n, String headAppointer, String judgeAppointer, String names) {
        // names: comma list of 9 department titles in the order below, then 9 head titles
        String[] t = names.split(",");
        n.addDepartment(t[0], "justice", t[9]);
        n.addDepartment(t[1], "police", t[10]);
        n.addDepartment(t[2], "corrections", t[11]);
        n.addDepartment(t[3], "treasury", t[12]);
        n.addDepartment(t[4], "revenue", t[13]);
        n.addDepartment(t[5], "commerce", t[14]);
        n.addDepartment(t[6], "land", t[15]);
        n.addDepartment(t[7], "defense", t[16]);
        n.addDepartment(t[8], "foreign", t[17]);
        role(n, t[9], judgeAppointer, t[0], 1, Perm.APPEALS_JUDGE, Perm.JUDGE, Perm.ISSUE_WARRANT);
        role(n, "Supreme_Justice", judgeAppointer, t[0], 3, Perm.INTERPRET);
        role(n, "Appeals_Judge", judgeAppointer, t[0], 3, Perm.APPEALS_JUDGE);
        role(n, "Judge", judgeAppointer, t[0], 0, Perm.JUDGE, Perm.ISSUE_WARRANT);
        role(n, "Magistrate", "ROLE:" + t[9], t[0], 0, Perm.ISSUE_WARRANT);
        role(n, "Prosecutor", headAppointer, t[0], 0, Perm.PROSECUTE);
        role(n, "Public_Defender", "ROLE:" + t[9], t[0], 0, Perm.DEFEND, Perm.PUBLIC_DEFENSE);
        role(n, "Lawyer", "ROLE:" + t[9], t[0], 0, Perm.DEFEND);
        role(n, t[10], headAppointer, t[1], 1, Perm.ARREST, Perm.ISSUE_WARRANT, Perm.ISSUE_CITATION);
        role(n, "Police_Officer", "ROLE:" + t[10], t[1], 0, Perm.ARREST, Perm.ISSUE_CITATION);
        role(n, "Traffic_Warden", "ROLE:" + t[10], t[1], 0, Perm.ISSUE_CITATION);
        role(n, "Detective", "ROLE:" + t[10], t[1], 0, Perm.ARREST);
        role(n, t[11], headAppointer, t[2], 1, Perm.WARDEN);
        role(n, "Prison_Guard", "ROLE:" + t[11], t[2], 0, Perm.WARDEN, Perm.ARREST);
        role(n, t[12], headAppointer, t[3], 1, Perm.TREASURER, Perm.PAYROLL);
        role(n, "Accountant", "ROLE:" + t[12], t[3], 0, Perm.PAYROLL);
        role(n, t[13], headAppointer, t[4], 1, Perm.COLLECT_TAX, Perm.ASSESS);
        role(n, "Tax_Collector", "ROLE:" + t[13], t[4], 0, Perm.COLLECT_TAX);
        role(n, "Assessor", "ROLE:" + t[13], t[4], 0, Perm.ASSESS);
        role(n, t[14], headAppointer, t[5], 1, Perm.REGISTER_BUSINESS);
        role(n, "Business_Registrar", "ROLE:" + t[14], t[5], 0, Perm.REGISTER_BUSINESS);
        role(n, t[15], headAppointer, t[6], 1, Perm.MANAGE_PLOTS, Perm.ASSESS);
        role(n, "Land_Registrar", "ROLE:" + t[15], t[6], 0, Perm.MANAGE_PLOTS);
        role(n, "Surveyor", "ROLE:" + t[15], t[6], 0, Perm.MANAGE_PLOTS);
        role(n, t[16], headAppointer, t[7], 1, Perm.MILITARY, Perm.ARREST);
        role(n, "Officer", "ROLE:" + t[16], t[7], 0, Perm.MILITARY, Perm.ARREST);
        role(n, "Soldier", "ROLE:" + t[16], t[7], 0, Perm.MILITARY);
        role(n, t[17], headAppointer, t[8], 1, Perm.NEGOTIATE_TREATY, Perm.EXTRADITE);
        role(n, "Ambassador", "ROLE:" + t[17], t[8], 0, Perm.NEGOTIATE_TREATY);
        n.addDepartment("Immigration Office", "immigration", "Immigration_Director");
        role(n, "Immigration_Director", headAppointer, "Immigration Office", 1, Perm.IMMIGRATION);
        role(n, "Immigration_Officer", "ROLE:Immigration_Director", "Immigration Office", 0, Perm.IMMIGRATION);
        n.addDepartment("Election Commission", "elections", "Election_Supervisor");
        role(n, "Election_Supervisor", "LEGISLATURE", "Election Commission", 0, Perm.SUPERVISE_ELECTION);
        role(n, "Poll_Checker", "LEGISLATURE", "Election Commission", 0, Perm.CHECK_POLLS);
    }

    /** Elected offices get terms: 30 days, at most 2 in a row for heads of government, unlimited for legislators. */
    private static void defaultTerms(Nation n) {
        for (Role r : n.roles.values()) {
            if (r.appointedBy.equals("ELECTION") && !r.isCitizen()) {
                r.termDays = 30;
                r.maxTerms = r.seats == 1 ? 2 : 0;
            }
        }
    }

    static void applyPreset(Nation n) {
        applyPresetRoles(n);
        defaultTerms(n);
        for (Role r : n.roles.values()) {
            if (r.perms.contains(Perm.ARREST) || r.perms.contains(Perm.PROSECUTE)) r.perms.add(Perm.INCIDENT_REPORT);
            if (r.perms.contains(Perm.PROSECUTE)) r.perms.addAll(List.of(Perm.INTAKE, Perm.DECLINE_CUSTODY));
            if (r.perms.contains(Perm.JUDGE)) r.perms.addAll(List.of(Perm.PRETRIAL_RELEASE, Perm.COURT_ORDERS));
            if (r.perms.contains(Perm.WARDEN)) r.perms.add(Perm.PRISON_LEAVE);
            if (r.perms.contains(Perm.TREASURER)) r.perms.add(Perm.PROCUREMENT);
            if (r.perms.contains(Perm.REGISTER_BUSINESS)) r.perms.add(Perm.TRADE_INSPECTOR);
            if (r.perms.contains(Perm.MANAGE_PLOTS)) r.perms.add(Perm.LAND_OFFICER);
            if (r.perms.contains(Perm.SIGN_TREATY)) r.perms.add(Perm.DIPLOMAT);
            if (r.name.equals(n.setting("sovereign_role")) || r.name.equals("Moderator")) {
                r.perms.add(Perm.EXECUTIVE_ORDER);
                r.perms.add(Perm.REGISTRAR);
            }
        }
    }

    private static void applyPresetRoles(Nation n) {
        switch (n.type) {
            case ABSOLUTE_MONARCHY -> {
                n.addDepartment("Royal Court", "interior,legislature", "Monarch");
                Role monarch = role(n, "Monarch", "SOVEREIGN", "Royal Court", 1, Perm.DECREE, Perm.PROPOSE, Perm.MANAGE_ROLES, Perm.AMEND,
                    Perm.PARDON, Perm.OVERRIDE, Perm.ISSUE_WARRANT, Perm.ARREST, Perm.JUDGE, Perm.APPEALS_JUDGE, Perm.WARDEN, Perm.SUPERVISE_ELECTION,
                    Perm.TREASURER, Perm.PAYROLL, Perm.NEGOTIATE_TREATY, Perm.SIGN_TREATY, Perm.EXTRADITE, Perm.DECLARE_WAR, Perm.MILITARY,
                    Perm.EMERGENCY, Perm.MANAGE_PLOTS, Perm.REGISTER_BUSINESS, Perm.ASSESS, Perm.COLLECT_TAX, Perm.ISSUE_CITATION);
                monarch.removeOnConviction = false;
                role(n, "Heir", "SOVEREIGN", "Royal Court", 1);
                role(n, "Royal_Council", "SOVEREIGN", "Royal Court", 0, Perm.PROPOSE, Perm.VOTE);
                standardDepartments(n, "SOVEREIGN", "SOVEREIGN", "Royal Courts of Justice,Royal Guard,Royal Prisons,Exchequer,Royal Revenue,Board of Trade,"
                    + "Royal Land Office,Royal Army,Foreign Office,Lord_Chief_Justice,Captain_of_the_Guard,Royal_Warden,Chancellor_of_the_Exchequer,"
                    + "Master_of_Revenue,Master_of_Trade,Royal_Surveyor,Marshal,Royal_Envoy");
                n.addRole(CITIZEN, "ELECTION", Perm.JUROR);
                n.settings.put("sovereign_role", "Monarch");
                n.settings.put("jury_trials", "false");
                n.settings.put("arrest_needs_warrant", "false");
                n.settings.put("arrest_on_private_property", "allowed");
                n.settings.put("trial_in_absentia", "true");
                n.settings.put("habeas_corpus", "false");
                n.settings.put("poll_checker_required", "false");
                n.settings.put("emergency_powers", "true");
                n.settings.put("tax_collection", "both");
            }
            case CONSTITUTIONAL_MONARCHY -> {
                n.addDepartment("Crown", "interior", "Monarch");
                n.addDepartment("Parliament", "legislature", "Speaker");
                n.addDepartment("Cabinet Office", "interior", "Prime_Minister");
                role(n, "Monarch", "SOVEREIGN", "Crown", 1, Perm.PARDON, Perm.VETO).removeOnConviction = false;
                role(n, "Parliament", "ELECTION", "Parliament", 7, Perm.PROPOSE, Perm.VOTE);
                role(n, "Speaker", "ELECTION", "Parliament", 1, Perm.PRESIDE).eligibleRole = "Parliament";
                role(n, "Prime_Minister", "LEGISLATURE", "Cabinet Office", 1, Perm.PROPOSE, Perm.NEGOTIATE_TREATY, Perm.SIGN_TREATY, Perm.EXTRADITE,
                    Perm.DECLARE_WAR, Perm.EMERGENCY).eligibleRole = "Parliament";
                standardDepartments(n, "ROLE:Prime_Minister", "LEGISLATURE", "Courts of Justice,Police Service,Prison Service,Treasury,Revenue and Customs,"
                    + "Department for Business,Land Registry,Ministry of Defence,Foreign Office,Lord_Chief_Justice,Police_Commissioner,Prison_Governor,"
                    + "Chancellor,Revenue_Commissioner,Business_Secretary,Chief_Land_Registrar,Defence_Secretary,Foreign_Secretary");
                n.addRole(CITIZEN, "ELECTION", Perm.JUROR);
                n.settings.put("sovereign_role", "Monarch");
                n.settings.put("veto_enabled", "true");
                n.settings.put("treaty_ratification", "legislature");
                n.settings.put("war_declaration", "legislature");
            }
            case PRESIDENTIAL_REPUBLIC -> {
                n.addDepartment("Executive Office", "interior", "President");
                n.addDepartment("Senate", "legislature", "Speaker");
                role(n, "President", "ELECTION", "Executive Office", 1, Perm.PROPOSE, Perm.PARDON, Perm.VETO, Perm.NEGOTIATE_TREATY, Perm.SIGN_TREATY,
                    Perm.EXTRADITE, Perm.DECLARE_WAR, Perm.EMERGENCY);
                role(n, "Vice_President", "ELECTION", "Executive Office", 1, Perm.PRESIDE);
                role(n, "Chief_of_Staff", "SOVEREIGN", "Executive Office", 1, Perm.PAYROLL);
                role(n, "Senate", "ELECTION", "Senate", 7, Perm.PROPOSE, Perm.VOTE);
                role(n, "Speaker", "ELECTION", "Senate", 1, Perm.PRESIDE).eligibleRole = "Senate";
                standardDepartments(n, "SOVEREIGN", "SOVEREIGN", "Department of Justice,Police Department,Department of Corrections,Department of the Treasury,"
                    + "Internal Revenue Service,Department of Commerce,Bureau of Land Management,Department of Defense,Department of State,Chief_Justice,"
                    + "Police_Chief,Corrections_Director,Treasury_Secretary,Revenue_Commissioner,Commerce_Secretary,Land_Commissioner,Defense_Secretary,"
                    + "Secretary_of_State");
                n.addRole(CITIZEN, "ELECTION", Perm.JUROR);
                n.settings.put("sovereign_role", "President");
                n.settings.put("veto_enabled", "true");
                n.settings.put("treaty_ratification", "legislature");
                n.settings.put("war_declaration", "legislature");
            }
            case PARLIAMENTARY_REPUBLIC -> {
                n.addDepartment("Parliament", "legislature", "Speaker");
                n.addDepartment("Cabinet", "interior", "Prime_Minister");
                role(n, "Parliament", "ELECTION", "Parliament", 9, Perm.PROPOSE, Perm.VOTE);
                role(n, "Speaker", "ELECTION", "Parliament", 1, Perm.PRESIDE).eligibleRole = "Parliament";
                role(n, "Prime_Minister", "ELECTION", "Cabinet", 1, Perm.PROPOSE, Perm.NEGOTIATE_TREATY, Perm.SIGN_TREATY, Perm.EXTRADITE,
                    Perm.DECLARE_WAR, Perm.EMERGENCY).eligibleRole = "Parliament";
                role(n, "Deputy_Prime_Minister", "ROLE:Prime_Minister", "Cabinet", 1, Perm.PAYROLL);
                standardDepartments(n, "ROLE:Prime_Minister", "LEGISLATURE", "Ministry of Justice,National Police,Prison Administration,Ministry of Finance,"
                    + "Tax Agency,Ministry of Economy,Cadastre,Ministry of Defence,Ministry of Foreign Affairs,President_of_the_Supreme_Court,"
                    + "Police_Commissioner,Prison_Director,Finance_Minister,Tax_Director,Economy_Minister,Cadastre_Director,Defence_Minister,Foreign_Minister");
                n.addRole(CITIZEN, "ELECTION", Perm.JUROR);
                n.settings.put("sovereign_role", "Prime_Minister");
                n.settings.put("war_declaration", "legislature");
            }
            case DIRECT_DEMOCRACY -> {
                n.addDepartment("Assembly", "legislature", "Moderator");
                n.addRole(CITIZEN, "ELECTION", Perm.PROPOSE, Perm.VOTE, Perm.JUROR, Perm.NEGOTIATE_TREATY);
                role(n, "Moderator", "ELECTION", "Assembly", 1, Perm.PRESIDE, Perm.SIGN_TREATY, Perm.EXTRADITE, Perm.DECLARE_WAR);
                standardDepartments(n, "ELECTION", "ELECTION", "Courts,Sheriff's Office,Jail,Treasury,Tax Office,Commerce Office,Land Office,Militia,"
                    + "Envoys,Chief_Judge,Sheriff,Jailer,Treasurer,Tax_Assessor,Commerce_Clerk,Land_Clerk,Militia_Captain,Chief_Envoy");
                n.settings.put("sovereign_role", "none");
                n.settings.put("treaty_ratification", "legislature");
                n.settings.put("ratification", "referendum");
                n.settings.put("war_declaration", "legislature");
            }
            default -> n.addRole(CITIZEN, "ELECTION");
        }
    }

    // ------------------------------------------------------------------ coups, emergencies, membership

    /** Every minute: officials who are no longer members of the nation's group lose their offices. */
    void syncMembership() {
        for (Nation n : byId.values()) {
            if (!n.active()) {
                continue;
            }
            for (Role r : n.roles.values()) {
                if (r.isCitizen()) {
                    continue;
                }
                for (UUID holder : new ArrayList<>(r.holders)) {
                    if (!isCitizen(n, holder) && !plugin.immigration().mayHold(n, r, holder)) {
                        unassign(n, r.name, holder, null, "no longer a member of " + n.group);
                    } else if (r.termDays > 0 && n.ratified && System.currentTimeMillis() - r.since.getOrDefault(holder, System.currentTimeMillis()) > r.termDays * 86_400_000L) {
                        unassign(n, r.name, holder, null, "term of " + r.termDays + " days ended");
                        if (r.appointedBy.equals("ELECTION")) {
                        plugin.civic().politics.vacancy(n,r);
                            for (UUID sup : holdersOf(n, Perm.SUPERVISE_ELECTION)) {
                                plugin.notices().player(sup, n, "A term as " + esc(r.name) + " has ended. Check /election list for filing.", true);
                            }
                        }
                    }
                }
            }
            if (n.coupBy != null && System.currentTimeMillis() >= n.coupAt) {
                completeSeizure(n);
            }
            if (n.emergencyUntil != 0 && !n.emergency()) {
                n.emergencyUntil = 0;
                n.lastEmergencyEnd = System.currentTimeMillis();
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_nations SET emergency_until=NULL, last_emergency_end=CURRENT_TIMESTAMP WHERE id=?", n.id));
                plugin.announce(n, "<green>The state of emergency has ended.</green>");
            }
        }
    }

    /** Whoever really holds the group can take the government, if the constitution says power follows the group. */
    void seize(CommandSender sender, Actor a, Nation n) {
        Group g = GroupManager.getGroup(n.group);
        if (g == null || !g.isOwner(a.getUniqueId())) {
            Msg.err(sender, "Only the owner of the NameLayer group " + n.group + " can seize its government.");
            return;
        }
        if (!n.setting("coup_rule").equals("group_owner")) {
            Msg.err(sender, n.group + "'s constitution does not let the group owner seize power (coup_rule=none). Found a rival government instead.");
            return;
        }
        if (n.founder.equals(a.getUniqueId()) && !n.ratified) {
            Msg.err(sender, "You already hold provisional power.");
            return;
        }
        int delay = n.number("coup_delay_minutes");
        n.coupBy = a.getUniqueId();
        n.coupAt = System.currentTimeMillis() + delay * 60_000L;
        java.sql.Timestamp at = new java.sql.Timestamp(n.coupAt);
        plugin.db().exec(c -> {
            Db.update(c, "UPDATE gov_nations SET coup_by=?, coup_at=? WHERE id=?", a.getUniqueId(), at, n.id);
            Db.log(c, n.id, "COUP_ATTEMPT", a.getUniqueId(), null, a.getName() + " moves to seize the government, effective " + Msg.date(at));
        });
        plugin.announce(n, "<dark_red><bold>COUP ATTEMPT:</bold></dark_red> " + esc(a.getName()) + ", owner of the group, moves to seize the government. It takes effect at "
            + Msg.date(at) + " unless they lose the group before then.");
        if (delay == 0) {
            completeSeizure(n);
        }
    }

    private void completeSeizure(Nation n) {
        UUID seizer = n.coupBy;
        n.coupBy = null;
        Group g = GroupManager.getGroup(n.group);
        if (seizer == null || g == null || !g.isOwner(seizer)) {
            plugin.db().exec(c -> Db.update(c, "UPDATE gov_nations SET coup_by=NULL, coup_at=NULL WHERE id=?", n.id));
            plugin.announce(n, "<green>The coup attempt failed: " + esc(Msg.name(seizer)) + " no longer owns the group.</green>");
            return;
        }
        if (n.flag("coup_purge")) {
            for (Role r : n.roles.values()) {
                for (UUID holder : new ArrayList<>(r.holders)) {
                    unassign(n, r.name, holder, seizer, "removed in the coup");
                }
            }
        }
        n.founder = seizer;
        n.ratified = false;
        n.emergencyUntil = 0;
        plugin.db().exec(c -> {
            Db.update(c, "UPDATE gov_nations SET founder=?, ratified=FALSE, emergency_until=NULL, coup_by=NULL, coup_at=NULL WHERE id=?", seizer, n.id);
            Db.log(c, n.id, "COUP", seizer, null, Msg.name(seizer) + " seized the government");
        });
        plugin.announce(n, "<dark_red><bold>COUP:</bold></dark_red> " + esc(Msg.name(seizer)) + " has seized the government of " + esc(n.group)
            + ". The constitution is suspended until a new one is ratified.");
    }

    void emergency(CommandSender sender, Actor a, Nation n, String action, Integer hours) {
        if (!check(a, n, Perm.EMERGENCY)) {
            return;
        }
        if (action.equals("end")) {
            endEmergency(n, a.getUniqueId(), "ended by " + a.getName());
            return;
        }
        if (!n.flag("emergency_powers")) {
            Msg.err(sender, n.group + "'s constitution does not provide for a state of emergency.");
            return;
        }
        if (hours == null || hours < 1 || hours > n.number("emergency_max_hours")) {
            Msg.usage(sender, "/nation emergency <nation> declare <hours (max " + n.number("emergency_max_hours") + ")>", "/nation emergency <nation> end");
            return;
        }
        if (n.emergency() && n.flag("emergency_extension_needs_legislature")) {
            plugin.legislature().tableSpecial(sender, n, a, "emergency", String.valueOf(hours), null);
            Msg.send(sender, "<yellow>Extending an emergency needs the legislature: the extension has been put to a vote.");
            return;
        }
        long sinceLast = System.currentTimeMillis() - n.lastEmergencyEnd;
        if (!n.emergency() && n.lastEmergencyEnd > 0 && sinceLast < n.number("emergency_cooldown_hours") * 3_600_000L) {
            Msg.err(sender, "The last emergency ended " + Msg.dur(sinceLast / 1000) + " ago; " + n.number("emergency_cooldown_hours") + "h must pass before another.");
            return;
        }
        n.emergencyUntil = System.currentTimeMillis() + hours * 3_600_000L;
        java.sql.Timestamp until = new java.sql.Timestamp(n.emergencyUntil);
        plugin.db().exec(c -> {
            Db.update(c, "UPDATE gov_nations SET emergency_until=? WHERE id=?", until, n.id);
            Db.log(c, n.id, "EMERGENCY", a.getUniqueId(), null, "State of emergency for " + hours + "h");
        });
        plugin.announce(n, "<red><bold>State of emergency</bold></red> declared by " + esc(a.getName()) + " for " + hours
            + "h: arrests need no warrant, private property gives no protection, and detention may last " + n.number("emergency_detention_hours")
            + "h. The legislature may end it: /leg propose " + esc(n.group) + " endemergency");
    }

    void extendEmergency(Nation n, int hours, UUID actor) {
        n.emergencyUntil = Math.max(n.emergencyUntil, System.currentTimeMillis()) + hours * 3_600_000L;
        java.sql.Timestamp until = new java.sql.Timestamp(n.emergencyUntil);
        plugin.db().exec(c -> {
            Db.update(c, "UPDATE gov_nations SET emergency_until=? WHERE id=?", until, n.id);
            Db.log(c, n.id, "EMERGENCY_EXTENDED", actor, null, "Extended by " + hours + "h");
        });
        plugin.announce(n, "<red>The state of emergency is extended until " + Msg.date(until) + ".</red>");
    }

    void endEmergency(Nation n, UUID actor, String how) {
        if (!n.emergency()) {
            return;
        }
        n.emergencyUntil = 0;
        n.lastEmergencyEnd = System.currentTimeMillis();
        plugin.db().exec(c -> {
            Db.update(c, "UPDATE gov_nations SET emergency_until=NULL, last_emergency_end=CURRENT_TIMESTAMP WHERE id=?", n.id);
            Db.log(c, n.id, "EMERGENCY_ENDED", actor, null, how);
        });
        plugin.announce(n, "<green>The state of emergency has ended (" + esc(how) + ").</green>");
    }

    /** Called by the war system when a nation is annexed or merged away. */
    void dissolve(Nation n, Nation into, String status) {
        for (Role r : n.roles.values()) {
            r.holders.clear();
        }
        n.status = status;
        absorbedInto.put(n.id, into.id);
    }

    // ------------------------------------------------------------------ /nation

    void nationCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        switch (sub) {
            case "types" -> {
                StringBuilder out = new StringBuilder("<gold>Government types</gold>");
                for (GovType t : GovType.values()) {
                    out.append("\n<white>").append(t).append("</white> <gray>").append(esc(t.description));
                }
                Msg.send(sender, out.toString());
            }
            case "list" -> {
                StringBuilder out = new StringBuilder("<gold>Nations</gold>");
                for (Nation n : byId.values()) {
                    out.append("\n<white>").append(esc(n.group)).append("</white> <gray>").append(n.type)
                        .append(n.ratified ? "" : " (draft)").append(n.active() ? "" : " - " + n.status).append(n.emergency() ? " - EMERGENCY" : "");
                }
                Msg.send(sender, out.toString());
            }
            case "found" -> found(sender, args);
            case "info" -> {
                Nation n = require(sender, Msg.arg(args, 1));
                if (n != null) {
                    info(sender, n);
                }
            }
            case "settings" -> {
                Nation n = require(sender, Msg.arg(args, 1));
                if (n == null) {
                    return;
                }
                StringBuilder out = new StringBuilder("<gold>Constitution of " + esc(n.group) + "</gold>");
                SETTINGS.forEach((k, def) -> out.append("\n<white>").append(k).append(" = <yellow>").append(esc(k.equals("discord_webhook")?"private":n.setting(k)))
                    .append("</yellow></white> <gray>").append(esc(def[2])));
                Msg.send(sender, out.toString());
            }
            case "set" -> {
                Nation n = require(sender, Msg.arg(args, 1));
                Actor p = Actor.of(sender);
                if (n == null || p == null) {
                    return;
                }
                if (args.length < 4) {
                    Msg.usage(sender, "/nation set <nation> <setting> <value>");
                    return;
                }
                if (!has(n, p.getUniqueId(), Perm.AMEND)) {
                    Msg.err(sender, "Changing the constitution needs AMEND, or an amendment vote: /leg propose " + n.group + " amend " + args[2] + " " + args[3]);
                    return;
                }
                String error = setSetting(n, args[2], Msg.rest(args, 3));
                if (error != null) {
                    Msg.err(sender, error);
                    return;
                }
                plugin.db().exec(c -> Db.log(c, n.id, "AMENDED", p.getUniqueId(), null, args[2] + " = " + (args[2].equalsIgnoreCase("discord_webhook")?"private":Msg.rest(args,3))));
                Msg.ok(sender, args[2] + " is now " + n.setting(args[2].toLowerCase()) + ".");
            }
            case "ratify" -> plugin.constitution().ratify(sender, Msg.arg(args, 1), Msg.arg(args, 2));
            case "check" -> plugin.constitution().check(sender, Msg.num(args, 1));
            case "seize" -> {
                Nation n = require(sender, Msg.arg(args, 1));
                Actor a = Actor.of(sender);
                if (n != null && a != null) {
                    seize(sender, a, n);
                }
            }
            case "emergency" -> {
                Nation n = require(sender, Msg.arg(args, 1));
                Actor a = Actor.of(sender);
                String action = Msg.arg(args, 2) == null ? "" : args[2].toLowerCase();
                if (n != null && a != null) {
                    if (!action.equals("declare") && !action.equals("end")) {
                        Msg.usage(sender, "/nation emergency <nation> declare <hours> | end");
                    } else {
                        emergency(sender, a, n, action, Msg.num(args, 3));
                    }
                }
            }
            case "log" -> {
                Nation n = require(sender, Msg.arg(args, 1));
                if (n == null) {
                    return;
                }
                plugin.db().query(sender, c -> Db.rows(c, "SELECT * FROM gov_log WHERE nation_id=? ORDER BY id DESC LIMIT 15", n.id), rows -> {
                    StringBuilder out = new StringBuilder("<gold>Public record of " + esc(n.group) + "</gold>");
                    for (Map<String, Object> r : rows) {
                        out.append("\n<gray>").append(Msg.date(Db.t(r, "at"))).append(" <white>").append(Db.s(r, "type"))
                            .append("</white> ").append(esc(Db.s(r, "details")));
                    }
                    Msg.send(sender, out.toString());
                });
            }
            default -> Msg.usage(sender, "/nation types | list", "/nation found <group> <type>", "/nation info|settings|log <nation>",
                "/nation set <nation> <setting> <value>", "/nation ratify <nation>   (or a constitution you wrote on the website)",
                "/nation seize <nation>  (group owner, if coup_rule allows)", "/nation emergency <nation> declare <hours> | end");
        }
    }

    /** The founder ratifies the draft nation as it stands, or puts it to a referendum. */
    void ratifyDraft(CommandSender sender, Actor p, Nation n) {
        if (n.ratified || !p.getUniqueId().equals(n.founder)) {
            Msg.err(sender, n.ratified ? "Already ratified." : "Only the founder can put the constitution into force.");
            return;
        }
        if (n.setting("ratification").equals("referendum")) {
            plugin.legislature().referendum(sender, n, p, "ratify", null, null);
            return;
        }
        ratify(n, p.getUniqueId(), "by the founder");
    }

    /** Registers a constitution stored under `id`: as a new nation, or in place of the draft nation `now`. */
    Nation adopt(Nation n, Nation now, int id) {
        if (now == null) {
            n.id = id;
            n.created = System.currentTimeMillis();
            byId.put(id, n);
            byGroup.put(n.group.toLowerCase(), n);
        }
        for (Role r : n.roles.values()) {
            Role old = now == null ? null : now.role(r.name);
            if (old != null) {
                old.terms.forEach((player, terms) -> terms.stream().filter(t -> t[1] == 0).forEach(t -> t[1] = System.currentTimeMillis()));
                r.terms.putAll(old.terms);
            }
            r.holders.forEach(player -> r.terms.computeIfAbsent(player, k -> new ArrayList<>()).add(new long[] {r.since.get(player), 0}));
        }
        if (now == null) {
            return n;
        }
        now.type = n.type;
        now.settings.clear();
        now.settings.putAll(n.settings);
        now.roles.clear();
        now.roles.putAll(n.roles);
        now.departments.clear();
        now.departments.putAll(n.departments);
        return now;
    }

    /** Writes a nation's offices, powers, rules and departments. */
    static void insertConstitution(Connection c, int id, Nation n) throws SQLException {
        for (Role r : n.roles.values()) {
            Db.update(c, "INSERT INTO gov_roles (nation_id, name, appointed_by, eligible_role, remove_on_conviction, seats, department, term_days, max_terms, term_limit_mode)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, r.name, r.appointedBy, r.eligibleRole, r.removeOnConviction, r.seats, r.department, r.termDays, r.maxTerms, r.termMode);
            for (Perm perm : r.perms) {
                Db.update(c, "INSERT INTO gov_role_perms (nation_id, role, perm) VALUES (?, ?, ?)", id, r.name, perm);
            }
        }
        for (Map.Entry<String, String> e : n.settings.entrySet()) {
            Db.update(c, "INSERT INTO gov_settings (nation_id, k, v) VALUES (?, ?, ?)", id, e.getKey(), e.getValue());
        }
        for (Department d : n.departments.values()) {
            Db.update(c, "INSERT INTO gov_departments (nation_id, name, jurisdictions, head_role, budget, policies, reserved) VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, d.name, String.join(",", d.jurisdictions), d.headRole, d.budget, d.policies, String.join(",", d.reserved));
        }
    }

    void ratify(Nation n, UUID actor, String how) {
        // Whoever is in the group on this day is a citizen. Later members may need to be accepted.
        plugin.civic().recordMembers(n);
        n.ratified = true;
        plugin.db().exec(c -> {
            Db.update(c, "UPDATE gov_nations SET ratified=TRUE WHERE id=?", n.id);
            Db.log(c, n.id, "RATIFIED", actor, null, "Constitution ratified as " + n.type + " (" + how + ")");
        });
        plugin.announce(n, "The constitution of <white>" + esc(n.group) + "</white> is ratified (" + esc(how) + "). The founder no longer has special powers.");
    }

    private void found(CommandSender sender, String[] args) {
        Actor p = Actor.of(sender);
        if (p == null) {
            return;
        }
        if (args.length < 3) {
            Msg.usage(sender, "/nation found <group> <type>   (see /nation types)");
            return;
        }
        Group group = GroupManager.getGroup(args[1]);
        if (group == null || !group.isOwner(p.getUniqueId())) {
            Msg.err(sender, group == null ? "No NameLayer group " + args[1] + "." : "Only the owner of " + group.getName() + " can found a nation on it.");
            return;
        }
        if (get(group.getName()) != null) {
            Msg.err(sender, group.getName() + " is already a nation" + (get(group.getName()).active() ? "." : " record (" + get(group.getName()).status + ")."));
            return;
        }
        GovType type;
        try {
            type = GovType.valueOf(args[2].toUpperCase());
        } catch (IllegalArgumentException e) {
            Msg.err(sender, "Unknown type. See /nation types.");
            return;
        }
        Nation n = new Nation();
        n.created = System.currentTimeMillis();
        n.group = group.getName();
        n.type = type;
        n.founder = p.getUniqueId();
        applyPreset(n);
        plugin.db().query(sender, c -> {
            int id = Db.insert(c, "INSERT INTO gov_nations (grp, gov_type, founder) VALUES (?, ?, ?)", n.group, n.type, n.founder);
            insertConstitution(c, id, n);
            Db.log(c, id, "FOUNDED", n.founder, null, n.group + " founded as " + n.type);
            return id;
        }, id -> {
            n.id = id;
            byId.put(id, n);
            byGroup.put(n.group.toLowerCase(), n);
            Msg.send(sender, "<gold>" + esc(n.group) + " is founded as " + n.type + " (draft).</gold>\n<gray>While it is a draft you can do anything: "
                + "edit roles with /role, change rules with /nation set, appoint the first officials with /role appoint. "
                + "When the constitution is ready: /nation ratify " + esc(n.group) + "\nOr edit all of it on one page: " + esc(plugin.webUrl()) + "/constitution");
        });
    }

    private void info(CommandSender sender, Nation n) {
        StringBuilder out = new StringBuilder("<gold>" + esc(n.group) + "</gold> <gray>" + n.type + (n.ratified ? "" : " (draft)")
            + ", founded by " + esc(Msg.name(n.founder)));
        out.append("\n<gray>").append(esc(n.type.description));
        if (n.emergency()) {
            out.append("\n<red>State of emergency until ").append(Msg.date(new java.sql.Timestamp(n.emergencyUntil))).append("</red>");
        }
        for (Role r : n.roles.values()) {
            out.append("\n<yellow>").append(esc(r.name)).append("</yellow>").append(r.department == null ? "" : " <dark_gray>(" + esc(r.department) + ")</dark_gray>").append(" <gray>");
            if (r.isCitizen()) {
                out.append("(all members)");
            } else {
                List<String> names = new ArrayList<>();
                r.holders.forEach(h -> names.add(Msg.name(h)));
                out.append(names.isEmpty() ? "vacant" : esc(String.join(", ", names)));
            }
        }
        Msg.send(sender, out.toString());
    }

    // ------------------------------------------------------------------ /role

    void roleCommand(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "help";
        if (sub.equals("perms")) {
            StringBuilder out = new StringBuilder("<gold>Permissions</gold>");
            for (Perm perm : Perm.values()) {
                out.append("\n<white>").append(perm).append("</white> <gray>").append(esc(perm.description));
            }
            Msg.send(sender, out.toString());
            return;
        }
        Nation n = args.length > 1 ? require(sender, args[1]) : null;
        if (n == null) {
            if (args.length <= 1) {
                Msg.usage(sender, "/role perms", "/role list <nation>", "/role info <nation> <role>",
                    "/role create <nation> <name> <SOVEREIGN|LEGISLATURE|ELECTION|ROLE:name>", "/role delete <nation> <role>",
                    "/role perm <nation> <role> <+PERM|-PERM>...", "/role set <nation> <role> <appointed_by|eligible|seats|remove_on_conviction|term_days|max_terms|term_limit_mode> <value>",
                    "/role appoint|remove <nation> <role> <player>", "/role resign <nation> <role>");
            }
            return;
        }
        switch (sub) {
            case "list" -> info(sender, n);
            case "info" -> {
                Role r = n.role(Msg.arg(args, 2));
                if (r == null) {
                    Msg.err(sender, "No such role.");
                    return;
                }
                Msg.send(sender, "<gold>" + esc(r.name) + "</gold> of " + esc(n.group)
                    + "\n<gray>Appointed by: <white>" + esc(r.appointedBy) + "</white>  Seats: <white>" + (r.seats == 0 ? "unlimited" : r.seats)
                    + "</white>  Eligible: <white>" + esc(r.eligibleRole == null ? "any citizen" : r.eligibleRole)
                    + "</white>  Removed on conviction: <white>" + r.removeOnConviction
                    + "</white>\n<gray>Term: <white>" + (r.termDays == 0 ? "indefinite" : r.termDays + " days") + "</white>  Term limit: <white>"
                    + (r.maxTerms == 0 ? "none" : r.maxTerms + " " + r.termMode)
                    + "</white>\n<gray>Permissions: <white>" + (r.perms.isEmpty() ? "none" : esc(r.perms.toString())));
            }
            case "create", "delete", "perm", "set" -> {
                Actor p = Actor.of(sender);
                if (p == null) {
                    return;
                }
                if (!has(n, p.getUniqueId(), Perm.MANAGE_ROLES)) {
                    Msg.err(sender, "Changing roles needs MANAGE_ROLES, or a legislative vote (/leg propose " + n.group + " createrole|grant|revoke|roleset ..., or attach it to a bill).");
                    return;
                }
                String error = switch (sub) {
                    case "create" -> args.length < 4 ? "Usage: /role create <nation> <name> <appointer>" : createRole(n, args[2], args[3]);
                    case "delete" -> deleteRole(n, Msg.arg(args, 2));
                    case "set" -> args.length < 5 ? "Usage: /role set <nation> <role> <field> <value>" : setRoleField(n, args[2], args[3], args[4]);
                    default -> {
                        if (args.length < 4) {
                            yield "Usage: /role perm <nation> <role> <+PERM|-PERM>...";
                        }
                        String last = null;
                        for (int i = 3; i < args.length && last == null; i++) {
                            String a = args[i];
                            last = setPerm(n, args[2], a.replaceFirst("^[+-]", ""), !a.startsWith("-"));
                        }
                        yield last;
                    }
                };
                if (error != null) {
                    Msg.err(sender, error);
                    return;
                }
                plugin.db().exec(c -> Db.log(c, n.id, "ROLES_CHANGED", p.getUniqueId(), null, "/role " + String.join(" ", args)));
                Msg.ok(sender, "Done.");
            }
            case "appoint", "remove" -> {
                Actor p = Actor.of(sender);
                if (p == null) {
                    return;
                }
                Role r = n.role(Msg.arg(args, 2));
                UUID target = Msg.uuid(Msg.arg(args, 3));
                if (r == null || target == null) {
                    Msg.usage(sender, "/role " + sub + " <nation> <role> <player>");
                    return;
                }
                String denied = canAppoint(n, r, p.getUniqueId());
                if (denied != null) {
                    Msg.err(sender, denied);
                    return;
                }
                if (sub.equals("remove") && judicialTenure(n, r) && n.ratified) {
                    Msg.err(sender, n.group + " grants judges tenure: a judge can only be removed by impeachment (/leg propose " + n.group + " impeach " + r.name + " <player>).");
                    return;
                }
                String how = (sub.equals("appoint") ? "appointed by " : "removed by ") + p.getName();
                String error = sub.equals("appoint") ? assign(n, r.name, target, p.getUniqueId(), how)
                    : unassign(n, r.name, target, p.getUniqueId(), how);
                if (error != null) {
                    Msg.err(sender, error);
                }
            }
            case "resign" -> {
                Actor p = Actor.of(sender);
                if (p != null) {
                    String error = unassign(n, Msg.arg(args, 2), p.getUniqueId(), p.getUniqueId(), "resigned");
                    if (error != null) {
                        Msg.err(sender, error);
                    }
                }
            }
            default -> roleCommand(sender, new String[0]);
        }
    }
}
