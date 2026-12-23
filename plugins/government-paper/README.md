# CivGov public services

A plugin for player-run governments: constitutions, elections, bills, courts, land, taxes and wars, built on NameLayer groups. Many forms and records are on a companion website, which is not part of this repository. Set its address with `web_url` in the config.

## First steps

Use `/gov web` to sign in. Open a nation’s **Public services** page or enter `/civic Avalon` in Minecraft. Replace Avalon with the NameLayer group. Use `/civic Avalon Courts` to see a category and `/civic Avalon list contract` to see recent records. IDs in the services register are separate from court, bill, plot and election numbers.

Every service has an additional constitutional access rule. For example, `access_contract` accepts `any`, `off`, or an existing role. The default `any` leaves the underlying official, personal and case checks in effect. The bill editor can attach `amend access_contract Procurement_Officer` or `grant Procurement_Officer PROCUREMENT`. Use `/nation settings Avalon` and `/role perms` for the full list. Numeric rules accept formulas.

The upgrade assigns INTAKE and DECLINE_CUSTODY to existing PROSECUTE offices, and COURT_ORDERS and PRETRIAL_RELEASE to existing JUDGE offices. Existing nations choose whom to grant other new powers. New nations also receive PRISON_LEAVE, PROCUREMENT, TRADE_INSPECTOR, LAND_OFFICER, DIPLOMAT, REGISTRAR and EXECUTIVE_ORDER through their presets.

## Arrests, charges and release

An open criminal or civil case does not require detention. A prosecutor can start with `/case file Avalon Sam`. Filing alone leaves Sam free. Police can also use `/arrest Avalon` and right-click Sam first. Most presets require an active warrant issued by an ISSUE_WARRANT holder. Set `warrant_requires_judge` for judicial approval of requests by nonjudges. Without a warrant, an officer may arrest only on probable cause: they saw the suspect strike first (see Incidents below). A separate private-property violation can be recorded even where the arrest itself was authorized.

1. Officers cuff a suspect. The plugin records the arrest and alerts the prosecution office. Arrest evidence includes coordinates, time, officer, suspect and nearby players, and the arrest is filed under an incident. Combat is reconstructed only from hits an officer witnessed; nothing records video.
2. A prosecutor runs `/civic Avalon intake` and `/civic Avalon claim 18` for arrest 18. The initial claim lasts an hour.
3. Use `/civic Avalon charge 18` to start a linked draft or `/civic Avalon link 18 42` to link an existing criminal case for this defendant. Charge the applicable section with `/case charge 42 5.1`, add relief and evidence, then submit with `/case submit 42`.
4. Before submission the claiming prosecutor may use `/civic Avalon decline 18 Mistaken identity`. This releases custody and dismisses the linked draft. After submission, the presiding judge can use `/civic Avalon release 42 No flight risk` for linked pretrial detention. The case stays open. A prosecutor who wants to end the prosecution after submission can move for dismissal. A warden retains release authority over detainees and prisoners of war. Staff can review habeas petitions.
5. `/case recuse 42 Prior representation` removes the judge before verdict, cancels the hearing and clears jury votes. A replacement must convene again. The prior judge cannot reclaim this case.

The normal limits are one hour in cuffs and 48 real hours detained without a trial in session or verdict. A separate clock runs from submission to verdict, including website trials. Its default is 14 real days. The default response is reassignment with a new deadline. Choose `/nation set Avalon speedy_trial_action dismiss` to dismiss instead. Recusal itself does not restart that deadline. Appeals start their own clock, and an appeal’s dismissal leaves the original conviction in place.

## How the new systems work

- **Courts.** A subpoena is a timed summons. Protected testimony appears under a system identity. The original association remains in the internal register. Sealing limits access to named case parties. Expungement hides the case and excludes it from repeat counts. Historical logs and previously delivered notices remain. A plea goes from prosecutor to defendant to judge. A judge still enters the actual sentence, which must match the approved terms. Attempts and conspiracy change the prison ceiling. Repeat convictions can raise it up to the national cap. Double jeopardy and dismissal with prejudice apply per incident and section, so a second theft is a new case while a retrial of the same theft is barred. A class action splits one damage award among the plaintiff and joining claimants.
- **Sentencing.** Probation and service replace the sentence after a conviction. Parole and suspension save the remaining prison time. Judges review conditions and can complete or revoke orders. Revocation restores a saved term or returns the case to sentencing. A restraining order limits movement into a named plot. Wardens can authorize timed visits and work or labour leave. A reported breach of leave can trigger an escape warrant, prosecution notice and funded recapture reward. A prosecutor chooses the actual escape charge.
- **Legislature.** Set committee_role to route submitted bills through committee review. Set upper_role to require a second chamber’s quorum and approval. A member of both chambers casts the same vote in each. Debate and filibuster hours delay voting. A sunset expires code sections, leaving completed appointments and payments intact. A line veto excludes one section before assent. Executive orders temporarily override a numeric rule and put its permanent adoption to a vote. Proxy votes use explicit delegation. A principal can replace a proxy vote. No-confidence votes use ordinary legislative approval. Gifts and lobbying are disclosures.
- **Elections.** Register a party, affiliate, then declare candidacy. DHONDT uses one vote for a list, with seats filled in filing order and UUID tie breaks. Independents have individual lists. A district is a registered plot and includes recognized users of that plot. Membership age counts from first observation by this version. Registration deadlines are relative to opening. Set absentee to allow website voting. Runoffs apply to single-seat plurality and winner-takes-all elections. Automatic elections open filing on term expiry. Supervisors still open voting, tally and certify under the nation’s rules. Recalls are petition-backed removal measures on an election in filing.
- **Commerce.** Imports, campaign spending, prices, wages and licence compliance require declarations or inspections. A procurement officer posts a contract, a citizen bids, then the officer awards, accepts evidence of delivery and authorizes payment. Public works pay against milestone budgets. Welfare measures carried currency, which can understate wealth. A Citizen salary covers universal payments. Inheritance requires a will and an inactive or banned owner. Personal bankruptcy covers rent, judgments and costs. Business tax bills are aggregated by owner, so a business discharge affects that owner’s eligible business bills.
- **Land.** Eminent domain creates a treasury obligation for at least the assessed value. Permits and zoning depend on inspector reports. Inactive property without a will can be reclaimed by an officer. Co-owners may manage tenants. Easements give recognized use. The primary holder remains the tax and rent account. Sales require the named buyer to pay in game, and the treasury retains the transfer tax. Citadel continues to handle block protection.
- **Foreign affairs.** Embassies require host confirmation before immunity begins. Sanctions and embargoes are public diplomatic records. Mutual defence can trigger one level of allied participation. A confirmed truce pauses special wartime arrest powers. Players handle actual combat. War crimes need a linked war and an ordinary code charge. Recognition of a foreign verdict records a national decision without automatically enforcing another nation’s punishment.
- **Citizenship.** Set resident_vote and honorary_vote for election voting by tier. Naturalisation uses a review period and NameLayer admission. Dual citizenship is checked on admission. Titles are honorary. Judicial exile and revocation require exile_sentences. Both remove a non-owner from the NameLayer group. Exile also blocks CivGov readmission until a registrar pardons it.

## Incidents, probable cause and double jeopardy

- Officers with ARREST who stand within `witness_radius` (24 blocks) of a PvP hit, with line of sight to both players, witness it. The first witnessed hit between two players opens a **combat incident** naming the attacker. Every later hit is logged in order as a follow-up hit or a "return hit (possible self-defense)", with damage, cause, positions and the witnessing officers. A pause longer than `combat_gap_seconds` starts a new incident.
- **Probable cause:** a witnessing officer may cuff the first attacker without a warrant within `probable_cause_seconds` (90), once per incident: `/arrest Avalon` (or `/arrest Avalon <incident>`), then right-click. The player who only hit back cannot be arrested this way. Turn it off with `probable_cause false`; turn off recording with `combat_observation false`.
- `/incident report Avalon Sam <account>` files a police report (INCIDENT_REPORT, given to arresting and prosecuting offices). `/incident note <id> <statement>` adds a statement, `/incident view <id>` shows the timeline, `/incident list Avalon` lists reports. Parties, reporters, judges and justices can read them.
- Every criminal case concerns one incident. `/case file Avalon Sam 12` files on incident 12. Without a number the case gets a new incident of its own. Charging from an arrest uses the arrest's incident, and linking a draft to an arrest adopts it (refused if a charge was already tried for that incident). A contested ticket is its own incident. Existing cases were each imported as their own incident.

## Courts and constitutional review

- **Court hierarchy by law.** `courtset <court> priority=<n>`: when several courts hear the same subject, the lowest number hears it first. `courtset <court> appeals_to=<court|none>`: where its appeals go (no circular chains). `courtset <court> subjects=criminal,civil,small_claims,tax,appeal,constitutional` (or `default`): what it hears, overriding its kind. New kinds: `constitutional` and `supreme`. A supreme court is always the last resort: it hears a subject only when no lower court does, or on appeal.
- **Appeals climb the ladder.** An appeal goes to the trial court's `appeals_to`, else the first court that hears appeals. An appellant whose appeal was dismissed (affirmed) can go one court higher with `/case appeal <appeal> <grounds>`. Raise `max_appeals` to allow more levels; it counts the whole chain. A higher court's ruling acts on the original trial.
- **Constitutional review.** Any citizen can challenge a code section, an enacted bill, a judgment or an executive order, or ask a question: `/review file Avalon section 5.1 <grounds>` (`bill <id>`, `case <id>`, `order <id>`, `question`). The challenge goes to the first court whose subjects include constitutional. One judge takes it (`/review take`) and rules (`/review rule <id> uphold|strike <opinion>`). The ruling takes effect when `appeal_window_hours` closes, unless appealed (`/review appeal <id> <grounds>`). The petitioner can appeal an uphold; the government (PROPOSE, AMEND or DECREE) can appeal a strike. Appeals follow `appeals_to`, or go straight to the supreme court.
- **Supreme court.** A court of kind supreme (its judge role, e.g. Supreme_Justice), or, without one, every holder of INTERPRET. Justices vote with `/review vote <id> uphold|strike <reasons>`. A majority of the sitting justices decides, a tie upholds, and at least `supreme_quorum` must vote. The ruling is final at once. Striking a section or bill takes it out of force, striking a judgment reverses it, and striking an order ends it. `/review recuse` works for judges and justices; the petitioner never sits. Existing nations get a Supreme_Justice office (3 seats, INTERPRET) wherever they had Appeals_Judge.

## Public defenders and case bonuses

- Public_Defender is an ordinary office (DEFEND and PUBLIC_DEFENSE), so the nation pays it a normal salary (`salary Public_Defender 5`). With `public_defense automatic`, each submitted criminal case without counsel gets the least-loaded available defender; with `request`, the defendant uses `/case defender <id>`. Nobody takes more than `defender_caseload` open cases, and parties and the prosecutor's business partners are skipped. Choosing private counsel replaces the defender.
- Case bonuses are set by law for any office: `casepay Prosecutor 10 within 7 noappeal` (bill action or proposal; AMEND holders can use `/payroll bonus Avalon Prosecutor 10 within 7 noappeal`). A holder who wins a criminal case earns the amount. `within N` requires a decision within N days of submission. `noappeal` pays only once the appeal window closes with no appeal. Prosecutors win with a conviction that stands; defense counsel win with an acquittal, a dismissal or a reversal. Bonuses are capped by `case_bonus_cap`, owed by the treasury like wages, and paid once per case and side. Only cases decided after the rule was enacted count. `/payroll bonus Avalon` lists the rules.

## Duplicate transactions

- Debts (fines, judgments, contempt, costs, tariffs, inspection and zoning fines, rent periods, converted tickets) carry a unique source key, so a repeated command or a retried job records one debt.
- Payments against a debt, a tax bill or a ticket use a ledger key tied to the amount already paid, so two simultaneous payments cannot both succeed; the second is refused and its items are returned. Marking the debt paid and holding money for a creditor commit in one transaction.
- Sentencing, civil judgment, appellate rulings and ticket contests change their status exactly once, so a double click cannot imprison twice, fine twice or open two cases.
- Website forms carry a one-time request key; a double-submitted form runs once and shows the first result.
- Payroll, bonuses and contract payments already used per-period or per-record keys.

## Database

The plugin needs its own MariaDB database (`government`). It creates and upgrades its tables by itself at startup. Back up the database before an upgrade.

## Command reference

Use each line after `/civic Avalon`. Replace field names with values. Words separated by slashes are alternatives. A final text field can contain spaces.

### Custody

- `intake`
- `claim arrestID`
- `decline arrestID reason`
- `charge arrestID`
- `link arrestID caseID`
- `release caseID reason`
- `visit prisoner`
- `call player message`
- `leave prisoner hours labour/work/visit terms`
- `escape prisoner reason`

### Courts

- `summon caseID witness normal/protected`
- `testify summonsID statement`
- `plea caseID units fine`
- `agree pleaID`
- `accept pleaID`
- `seal caseID on/off`
- `restrict caseID plotID hours`
- `contempt caseID player amount reason`
- `service caseID hours duties`
- `probation caseID hours conditions`
- `suspend caseID hours conditions`
- `parole caseID hours conditions`
- `complete orderID`
- `revoke orderID reason`
- `expunge caseID`
- `join caseID`
- `theory caseID section attempt/conspiracy/completed`
- `recognize foreignCaseID`
- `sentence caseID exile/revoke`
- `warcrime caseID warID details`

### Legislature

- `review billID approve/reject`
- `debate proposalID hours`
- `sunset billID hours`
- `veto billID section reason`
- `order numericRule value hours`
- `proxy delegate/none`
- `cast proposalID voter yes/no/abstain`
- `gift amount donor-and-purpose`
- `lobby official details`
- `confidence role holder`

### Elections

- `party name`
- `affiliate party/none`
- `campaign electionID amount purpose`
- `district electionID plotID`
- `register`
- `statement electionID text`
- `schedule electionID hours-from-now venue`
- `recall electionID role holder`

### Commerce

- `tariff amount goods`
- `license player days activity`
- `contract budget description`
- `bid contractID price plan`
- `award bidID`
- `deliver contractID evidence`
- `pay contractID`
- `project budget description`
- `milestone projectID payee amount evidence`
- `welfare reason`
- `will beneficiary`
- `inherit owner`
- `bankruptcy personal/businessID reason`
- `discharge bankruptcyID`
- `subsidy businessID amount purpose`
- `inspect businessID price/wage observed`

### Land

- `domain plotID compensation reason`
- `permit plotID days scope`
- `zoning plotID observedZone`
- `abandon plotID`
- `share plotID player coowner/easement/remove`
- `sell plotID buyer price`
- `buy offerID`

### Diplomacy

- `embassy partner plotID ambassador`
- `sanction target days sanction/embargo reason`
- `truce warID hours ceasefire/armistice`
- `confirm proposalID`

### Society

- `tier player resident/citizen/honorary`
- `apply reason`
- `admit applicationID approve/reject`
- `title player title/none`
- `pardon player`
