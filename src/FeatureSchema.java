import java.util.*;
import java.util.List;

// The class-feature schema (v2): what FeatureEditor builds and classes.json / homebrew classes store for every ability of
// kind "Feature" (ASI / Feat, Magic List Unlock and Subclass Choice keep their own small fields, see ClassFeatures).
//
//   name, description, level, kind
//   uses        : {limited, max: Amount, cost, pool ("" = its own uses, else a Class Resource or another feature's name),
//                  spendAny (the player picks how many to spend), oncePerTurn (at most once a turn on top of its uses), keepOnFail (spent only if the
//                  roll it was added to then succeeds), replenish: [{when: [REPLENISH...], subNums: {"Every N Rounds": n},
//                  amount: Amount (absent = all)}], ask (always offered to the player, even when free), payDice: {from: feature name,
//                  count: n} (also paid with n dice of that feature's damage on the same roll, e.g. Cunning Strike from Sneak Attack)}
//   duration    : {type (DURATIONS), concentration, endsEarly, endCondition: [condition items]}
//   activations : [entry]   (ACTIVATIONS; several may be listed)
//   magical     : true / false
//   condition   : [entry | {op: AND / OR / NOT / ( / )}]   (CONDITIONS; read left to right, NOT binds tightest, then AND, then OR)
//   effects     : [entry]   (EFFECTS; the same effect may be listed more than once)
//   choice      : ClassFeatures (Expertise, Fighting Style, Options with their own feature items, creature forms...); Options also
//                 have pickWhen (PICK_WHEN: on the sheet, or each time the feature is used in combat) and repick + repickLevel
//                 ("Turn Start": the pick can change at the start of each of the owner's turns from that class level while it lasts)
//
// An entry is {type, ...the fields its type's codes ask for}:
//   X  values: [...] (+ subs {value: [...]} for a value that opens its own list, subNums {value: n}, subCmps {value: op})
//      An empty list means "all" when the rules read it; the editor shows "Select at least one." in red.
//   A  economy (ECONOMY)            L  timing (TIMINGS)
//   B  who: {values: [actors], subs {"Any Creature": [NPC names]}, subNums {"Marked Creature": id, "Area of Effect": ft}}
//      (conditions and effects also have "Actor": the creature doing the event, e.g. you or an ally who failed a save;
//       "Aimed At": the creature the event is aimed at, e.g. the ally an enemy attacks)
//   C  cmp (CMPS), percent (HP Value only)          N  number (activations / conditions) or amount / dice (effects)
//   T  targeting: {mode (TARGET_MODES), saves: [abilities], half, max, range (ft), dc ("Spell DC" or an ability)}
//   D  duration (EFFECT_DURATIONS; "Same as Feature" = the feature's Duration row)
//   O  economy, optional (OPTIONAL_COSTS; absent = no cost)
//   P  prior: [condition items], interruptedBy: [condition items]   (Preceded By: two nested conditions of their own)
//   R  at: {values: [actors]}   (activations: who the attack / damage / spell is aimed at; absent = anyone)
//   W  when: [condition items]  (effects: "Only when", the effect's own condition on top of the feature's)
//   targeting.dc "Fixed" reads dcValue (+ dcPerUse for each use since the pool last refilled)
//   targeting.onSave: "Fails" (default) / "Succeeds" / "Either": when a save-gated effect lands; targeting.repeat: the creature repeats the
//   save at the end of each of its turns, ending the effect on a success; targeting.split: one roll divided among the creatures
//   affected (the player sets the shares; evenly otherwise)
//   resolve (every effect): RESOLVES. On a trigger that fires before a roll's result (Roll to Hit Start / End, a save before it's
//   rolled), the effect waits for the result and happens only on a success (a hit) or a failure (a miss)
// plus a few type extras: outcome (checks / saves / Roll to Hit: Success = a hit), against (Modify Roll: rolls made against the affected creature),
// next (Modify Roll / Reroll that lasts: only the next roll it applies to, then it's used up),
// applies (Modify Roll with a number or dice: APPLIES; see heldForFailure), shield (Modify AC: a Shield still allowed
// with the base formula), cost (Remove Condition: uses spent per removal), extra (Modify Resource: {"Target Resource": [...]}).
//
// The rules engine (sheet, Level Up, Combat) reads features through ClassFeatures.Feature. compile() fills its fields from
// this schema, so everything the engine automates keeps working; entries it can't automate yet are kept, shown in the
// feature's text ("logged") and left for the table to apply. upgrade() turns a feature saved in the older parts format
// (activation / effect / economy / onHit / passive) into this schema; ClassFeatures.parse runs it on anything older.
final class FeatureSchema {
private FeatureSchema() { }

// ===============================================================
// Value lists. "[X:source]Name" opens a second list, "[N]Name" a number, "[CN]Name" a comparison and a number.
// ===============================================================
static final String[] ABILITY_NAMES = {"Strength (STR)", "Dexterity (DEX)", "Constitution (CON)", "Intelligence (INT)", "Wisdom (WIS)", "Charisma (CHA)"};
static final String[] CONDITIONS = {"Blinded", "Charmed", "Deafened", "Exhaustion", "Frightened", "Grappled", "Incapacitated", "Invisible",
        "Paralyzed", "Petrified", "Poisoned", "Prone", "Restrained", "Stunned", "Unconscious", "Concentration", "[X:assetConditions]Asset Condition"};
static final String[] CREATURE_TYPES = {"Aberration", "Beast", "Celestial", "Construct", "Dragon", "Elemental", "Fey", "Fiend", "Giant",
        "Humanoid", "Monstrosity", "Ooze", "Plant", "Undead"};
static final String[] SIZES = {"Tiny", "Small", "Medium", "Large", "Huge", "Gargantuan"};
static final String[] DAMAGE_TYPES = {"Acid", "Bludgeoning", "Cold", "Fire", "Force", "Lightning", "Necrotic", "Piercing", "Poison", "Psychic",
        "Radiant", "Slashing", "Thunder"};
static final String[] DICE = {"d4", "d6", "d8", "d10", "d12", "d20"};
static final String[] LANGUAGES = {"Common", "Dwarvish", "Elvish", "Giant", "Gnomish", "Goblin", "Halfling", "Orc", "Abyssal", "Celestial",
        "Draconic", "Deep Speech", "Infernal", "Primordial", "Sylvan", "Undercommon", "Thieves' Cant", "Druidic"};
static final String[] RESOURCES = {"Spell Slots", "[X:resources]Custom Resource"};

static final String[] TIMINGS = {"Start of", "Middle of", "End of", "After"};
static final String[] TIMING_HELP = {"before any choice is made", "before the numbers are worked out", "after the numbers are worked out",
        "after the original effect has applied"};
static final String E_ACTION = "Action", E_BONUS = "Bonus Action", E_REACTION = "Reaction", E_NONE = "No Action", E_OUTSIDE = "Outside Combat";
static final String[] ECONOMY = {E_ACTION, E_BONUS, E_REACTION, E_NONE, E_OUTSIDE};
static final String[] ACT_ACTORS = {"Self", "Any Ally", "Any Enemy", "[X:assetCreatures]Any Creature", "[N]Marked Creature"};
static final String[] COND_ACTORS = {"Self", "Target", "Actor", "Aimed At", "Any Ally", "Any Enemy", "[X:assetCreatures]Any Creature", "[N]Marked Creature"};
static final String[] EFFECT_ACTORS = {"Self", "Target", "Actor", "Aimed At", "Any Ally", "Any Enemy", "[X:assetCreatures]Any Creature", "[N]Marked Creature", "[N]Area of Effect", "[N]Area Around Target"};
static final String E_NO_COST = "None";
static final String[] OPTIONAL_COSTS = {E_NO_COST, E_ACTION, E_BONUS, E_REACTION};
// when a Modify Roll number or die counts
static final String AP_ROLL = "On the roll itself", AP_FAIL = "Only after a failed roll";
static final String[] APPLIES = {AP_ROLL, AP_FAIL};
static final String[] CMPS = {"=", "≠", "<", "<=", ">", ">="};
static final String[] OUTCOMES = {"Any result", "Success", "Failure"};
static final String M_AUTO = "Automatic / No Save", M_ATTACK = "Attack Roll", M_SAVE = "Saving Throw vs Spell DC";
static final String[] TARGET_MODES = {M_AUTO, M_ATTACK, M_SAVE};
static final String DC_SPELL = "Spell DC";
// "Fixed": targeting.dcValue (+ dcPerUse for every use since the feature's pool last refilled: Relentless Rage)
static final String[] DC_ABILITIES = {DC_SPELL, "STR", "DEX", "CON", "INT", "WIS", "CHA", "Fixed"};

static final String D_INSTANT = "Instantaneous", D_TURN = "Until End of Turn", D_START = "Until Start of Next Turn", D_END_NEXT = "Until End of Next Turn",
        D_MIN = "1 Minute", D_10MIN = "10 Minutes", D_HOUR = "1 Hour", D_8H = "8 Hours", D_24H = "24 Hours", D_SHORT = "Until Short Rest",
        D_LONG = "Until Long Rest", D_PERM = "Permanent / Passive", D_SAME = "Same as Feature", D_CONC = "Concentration", D_EARLY = "Ends Early If Condition Met";
static final String[] DURATIONS = {D_INSTANT, D_TURN, D_START, D_END_NEXT, D_MIN, D_10MIN, D_HOUR, D_8H, D_24H, D_SHORT, D_LONG, D_PERM};
static final String[] EFFECT_DURATIONS = {D_SAME, D_INSTANT, D_TURN, D_START, D_END_NEXT, D_MIN, D_10MIN, D_HOUR, D_8H, D_SHORT, D_LONG, D_PERM, D_CONC, D_EARLY};

static final String RP_SHORT = "Short Rest", RP_LONG = "Long Rest", RP_TURN_START = "Start of Your Turn", RP_TURN_END = "End of Your Turn",
        RP_INIT = "Initiative Roll", RP_COMBAT_END = "Combat End", RP_DAWN = "Dawn", RP_ROUNDS = "Every N Rounds",
        RP_EACH_TURN = "Start of Each Turn", RP_SIGNAL = "Signal ID Received";
static final String[] REPLENISH = {RP_SHORT, RP_LONG, RP_TURN_START, RP_EACH_TURN, RP_TURN_END, RP_INIT, RP_COMBAT_END, RP_DAWN, "[N]" + RP_ROUNDS,
        "[N]" + RP_SIGNAL};
static final String[] OPS = {"AND", "OR", "NOT", "(", ")"};

// ===============================================================
// Entry types: name, codes (which fields it shows), its X list, a one-line help
// ===============================================================
static final class Type {
    final String name, codes, help;
    final String[] values;
    final String extraName;     // a second list of its own (Modify Resource: Target Resource)
    final String[] extra;

    Type(String name, String codes, String[] values, String help) {
        this(name, codes, values, help, null, null);
    }

    Type(String name, String codes, String[] values, String help, String extraName, String[] extra) {
        this.name = name;
        this.codes = codes;
        this.values = values == null ? new String[0] : values;
        this.help = help;
        this.extraName = extraName;
        this.extra = extra;
    }

    boolean has(char code) { return codes.indexOf(code) >= 0; }
}

static final Map<String, Type> ACTIVATIONS = new LinkedHashMap<>();
static final Map<String, Type> CONDITION_TYPES = new LinkedHashMap<>();
static final Map<String, Type> EFFECTS = new LinkedHashMap<>();

private static void act(String n, String codes, String[] values, String help) { ACTIVATIONS.put(n, new Type(n, codes, values, help)); }
private static void cond(String n, String codes, String[] values, String help) { CONDITION_TYPES.put(n, new Type(n, codes, values, help)); }
private static void fx(String n, String codes, String[] values, String help) { EFFECTS.put(n, new Type(n, codes, values, help)); }

static final String A_PASSIVE = "Passive", A_ACTIVE = "Active", A_TURN_START = "Turn Start", A_TURN_END = "Turn End", A_DAMAGE = "Damage Roll",
        A_HIT = "Roll to Hit", A_SKILL = "Skill Check", A_CHECK = "Ability Check", A_INIT = "Initiative Roll", A_SPECIFIC = "Specific Turn Start",
        A_GAINED = "Condition Gained", A_LOST = "Condition Lost", A_ROUND = "Round of Combat", A_SIGNAL = "Signal ID Received",
        A_SAVE = "Saving Throw", A_DIES = "Creature Dies", A_CAST = "Cast a Spell", A_REST = "Rest", A_MOVE = "Move",
        A_PROXIMITY = "Proximity Change", A_RES_CHANGE = "Resource Change", A_RES_VALUE = "Resource Reaches Value",
        A_HP_CHANGE = "HP Change", A_HP_VALUE = "HP Reaches Value", A_COMBAT_END = "Combat End";

static final String C_HAS = "Has Condition", C_EQUIP = "Equipped / Wielding", C_PROF = "Proficient With", C_SCORE = "Ability Score",
        C_HP = "HP Value", C_RES = "Resource Value", C_LEVEL = "Level", C_TYPE = "Creature Type", C_SIZE = "Creature Size",
        C_DAMAGE = "Damage Type", C_ATTACK = "Attack / Spell Type", C_COVER = "Cover", C_LIGHT = "Lighting", C_VIS = "Visibility",
        C_MOVE = "Movement / Position", C_DIST = "Distance", C_ADV = "Advantage / Disadvantage", C_ENV = "Environment / Terrain",
        C_ROLL = "Roll", C_ACTIONS = "Actions Taken This Turn", C_EVENT = "Event Since Your Last Turn", C_PRECEDED = "Preceded By",
        C_EFFECT = "Under Effect", C_IS = "Is Creature", C_TURN = "Turn / Round";

static final String F_DAMAGE = "Deal Damage", F_HEAL = "Heal / Temp HP", F_APPLY = "Apply Condition", F_REMOVE = "Remove Condition",
        F_IMMUNE = "Condition Immunity", F_AFFINITY = "Damage Affinity", F_ROLL = "Modify Roll / DC", F_STAT = "Modify Ability / Stat",
        F_AC = "Modify AC", F_SPEED = "Modify Speed", F_PROF = "Grant Proficiency / Expertise", F_SENSE = "Grant Sense",
        F_LANGUAGE = "Grant Language", F_RESOURCE = "Modify Resource", F_ACTION = "Grant Action / Extra Attack",
        F_MOVE = "Forced Movement / Teleport", F_SHAPE = "Transform / Wild Shape", F_SUMMON = "Summon Creature", F_SPELL = "Grant / Cast Spell",
        F_WEAPON = "Modify Weapon / Unarmed", F_META = "Modify Spellcasting / Metamagic", F_MARK = "Mark Creature",
        F_PREVENT = "Prevent / Negate Effect", F_SIGNAL = "Emit Signal ID", F_REROLL = "Reroll / Set Die Value";

// value names the compiler reads
static final String V_DMG_TYPE = "Damage Type", V_SAME_DAMAGE = "Same as Weapon / Trigger", V_NORMAL_HP = "Normal HP", V_TEMP_HP = "Temporary HP",
        V_MAX_HP = "Max HP Increase", V_ATTACK = "Attack Roll", V_DAMAGE = "Damage Roll", V_SKILL = "Skill Check", V_CHECK = "Ability Check",
        V_SAVE = "Saving Throw", V_INIT = "Initiative Roll", V_DC = "Spell Save DC", V_CONC = "Concentration Check", V_ADV = "Advantage",
        V_DIS = "Disadvantage", V_CRIT = "Critical Hit Range (e.g., 19-20)", V_SPELL_ATTACK = "Spell Attack Roll",
        V_JACK = "Half Proficiency on Unproficient Checks", V_FLAT_AC = "Flat AC Bonus", V_BASE_AC = "Base AC Formula (e.g., 10 + DEX + CON)",
        V_MIN_AC = "Set Minimum AC", V_WALK = "Walking Speed", V_SKILL_PROF = "Skill", V_EXPERTISE = "Expertise Skill", V_TOOL = "Asset Tool",
        V_SAVE_PROF = "Saving Throw", V_MASTERY = "Weapon Mastery", V_DARKVISION = "Darkvision", V_RESIST = "Resistance",
        V_SPEND = "Spend Resource", V_RESTORE = "Restore Resource", V_RAISE = "Increase Max Resource", V_TO_SLOT = "Convert Uses to a Spell Slot",
        V_FROM_SLOT = "Convert a Spell Slot to Uses", V_TARGET_RES = "Target Resource", V_SLOTS = "Spell Slots", V_PACT = "Pact Magic Slots",
        V_CUSTOM_RES = "Custom Resource", V_EXTRA_ATTACK = "Extra Attack", V_EXTRA_ACTION = "Additional Action", V_ATTACK_ACTION = "Attack",
        V_DIE = "Override Damage Die (d4–d12)", V_CANTRIPS = "Extra Cantrips Known", V_NO_SPELLS = "Prevent Spellcasting",
        V_NO_ARMOR = "No Armor (Unarmored)", V_SHIELD = "Shield", V_HEAVY = "Heavy Armor", V_FINESSE = "Finesse Weapon", V_RANGED = "Ranged Weapon",
        V_MELEE_ATTACK = "Melee Weapon Attack", V_HAS_ADV = "Has Advantage", V_TOOK_DAMAGE = "Took Damage", V_ATTACKED = "Attacked an Enemy",
        V_FORCED_SAVE = "Forced an Enemy to Save", V_EXTENDED = "Used a Bonus Action to Extend",
        V_STRAIGHT = "Moved in a Straight Line", V_TOWARD = "Moved Toward Target", V_MOVEMENT = "Movement",
        // added with the combat runtime (FeatureRuntime)
        V_UNARMED_STRIKE = "Unarmed Strike", V_FREE_MOVE = "Move Without Provoking", V_NO_ADV = "Cancel Advantage",
        V_FORCE_HIT = "Turn a Miss Into a Hit", V_REFILL_TO = "Refill Up To", V_STAY_UP = "Drop to HP Instead of 0",
        V_REROLL = "Reroll Die", V_REROLL_ADV = "Reroll With Advantage", V_MIN_DIE = "Treat Die Roll as Minimum Value (e.g., Reliable Talent)",
        V_SET_DIE = "Replace Roll With Stored / Fixed Value", V_SCORE_MIN = "Use Ability Score as Minimum Total",
        V_NEGATE = "Negate / Cancel Triggering Action or Spell", V_HALVE = "Halve Incoming Damage", V_REDUCE = "Reduce Incoming Damage",
        V_NO_MOVE = "Prevent Movement (Speed = 0)", V_NO_HEAL = "Prevent Healing", V_SUPPRESS = "Suppress Condition",
        V_HP_DAMAGE = "Damage Taken", V_HP_HEALED = "Healing Received", V_WEAPON_ATTACK = "Weapon Attack", V_OPPORTUNITY = "Opportunity Attack",
        V_USES_ABILITY = "Attack Using Ability", V_SPELL_ATTACK_TYPE = "Spell Attack", V_AT_FEATURE = "Feature", V_AT_SPELL = "Spell",
        V_AT_MARK = "Mark ID", V_BY_YOU = "Applied by You", V_IS_YOU = "You", V_IS_ALLY = "Your Ally", V_IS_ENEMY = "Your Enemy",
        V_THEIR_TURN = "Their Turn", V_FIRST_ROUND = "First Round of Combat", V_NOT_ACTED = "Hasn't Taken a Turn Yet",
        V_ADD_MOD_DMG = "Add Ability Mod to Damage", V_AUTO_SAVE = "Allies Auto-Succeed Save", V_SPELL_DMG_TYPE = "Change Spell Damage Type",
        V_OVERRIDE_STAT = "Override Attack/Damage Stat", V_DMG_TYPE_WEAPON = "Change Damage Type", V_MAGICAL = "Count as Magical",
        V_CAST_FREE = "Cast Without Slot", V_CAST_WILL = "Cast At Will", V_ASSET_SPELL = "Asset Spell", V_BLINDSIGHT = "Blindsight",
        V_TRUESIGHT = "Truesight", V_TREMOR = "Tremorsense", V_FLY = "Flying Speed", V_SWIM = "Swimming Speed", V_CLIMB = "Climbing Speed",
        V_BURROW = "Burrowing Speed", V_REACH = "Reach", V_SCORE = "Ability Score", V_ASSIGN_MARK = "Assign Mark ID", V_CLEAR_MARK = "Clear Mark ID",
        V_PUSH = "Push Away", V_PULL = "Pull Toward", V_MOVE_ANY = "Move Any Direction", V_TELEPORT = "Teleport",
        // added for exact rules (wards, stored rolls, paying with another feature's dice, follow-up attacks...)
        V_IMMEDIATE_ATTACK = "Immediate Attack", V_TRIGGER_TYPE = "Triggering Damage Type", V_SPELL_DIE = "Spell Damage Die",
        V_SPELL_RANGE = "Increase Spell Range", V_STORED_ROLL = "Replace With a Stored Roll", V_SCHOOL = "Spell School",
        V_WARD_HP = "Hit Point Ward", V_WARD_DICE = "Dice Ward", V_WARD_RESTORE = "Restore Ward", V_WARD_ABSORB = "Absorb the Damage With Your Ward",
        A_AREA_TARGET = "Area Around Target";
static final String DC_FIXED = "Fixed";
static final String[] SPELL_SCHOOLS = {"Abjuration", "Conjuration", "Divination", "Enchantment", "Evocation", "Illusion", "Necromancy", "Transmutation"};
static final String F_WARD = "Ward (Absorbs Damage)";
// effect.resolve: when an effect of a trigger that fires before a roll's result happens ("" = right away)
static final String RS_NOW = "Right away", RS_SUCCESS = "If the roll succeeds (hits)", RS_FAILURE = "If the roll fails (misses)";
static final String[] RESOLVES = {RS_NOW, RS_SUCCESS, RS_FAILURE};
// choice.pickWhen: an Options choice made on the sheet (default) or each time its feature is used in combat
static final String PICK_SHEET = "On the character sheet", PICK_USE = "Each time the feature is used";
static final String[] PICK_WHEN = {PICK_SHEET, PICK_USE};

static {
    String[] none = new String[0];
    act(A_PASSIVE, "", none, "Always on while the character has the feature.");
    act(A_ACTIVE, "A", none, "Used on purpose, costing an Action, a Bonus Action or a Reaction (or nothing, or outside combat).");
    // B = who does it (the attacker, the roller, the creature whose turn it is), R = who it's aimed at (the attack's target),
    // O = an optional cost (a Reaction makes it a reaction). A trigger with a cost or rest-limited uses is offered; one with
    // no cost and no uses (or uses that refill every turn) applies on its own.
    act(A_TURN_START, "BO", none, "At the start of a turn of whoever you pick.");
    act(A_TURN_END, "BO", none, "At the end of a turn of whoever you pick.");
    act(A_DAMAGE, "LBRO", none, "When a damage roll is made (B = who rolls it, Aimed at = who takes it).");
    act(A_HIT, "LBRO", none, "When an attack roll is made. \"Start of\" = before the d20 is rolled, \"End of\" = after it's rolled but "
            + "before the hit is decided (add to it, change AC), \"After\" = once it hits or misses (Result; no Result = a hit).");
    act(A_SKILL, "XBO", GameData.ALL_SKILLS, "When a skill check is made.");
    act(A_CHECK, "XBO", ABILITY_NAMES, "When an ability check is made.");
    act(A_INIT, "LBO", none, "When Initiative is rolled.");
    act(A_SPECIFIC, "NLB", none, "At the start of one numbered turn (turn N of the combat).");
    act(A_GAINED, "XBO", CONDITIONS, "When a condition is gained.");
    act(A_LOST, "XBO", CONDITIONS, "When a condition ends.");
    act(A_ROUND, "NL", none, "On round N of combat.");
    act(A_SIGNAL, "NBO", none, "When another feature emits this signal ID (Emit Signal ID effect).");
    act(A_SAVE, "XLBO", ABILITY_NAMES, "When a saving throw is made (\"After\" = once it succeeds or fails; pick the Result).");
    act(A_DIES, "BXO", CREATURE_TYPES, "When a creature of these types drops to 0 Hit Points (B = the creature that drops).");
    act(A_CAST, "LBRO", none, "When a spell is cast.");
    act(A_REST, "XB", new String[]{"Short Rest", "Long Rest"}, "When a rest ends (the sheet's Short / Long Rest buttons run it).");
    act(A_MOVE, "BO", none, "After a creature completes voluntary movement.");
    act(A_PROXIMITY, "NXBO", new String[]{"Enter", "Exit"}, "After a creature comes within (or leaves) N feet of you.");
    act(A_RES_CHANGE, "XLN", RESOURCES, "When a resource goes up or down (by N or more).");
    act(A_RES_VALUE, "XLN", RESOURCES, "When a resource reaches N.");
    act(A_HP_CHANGE, "LNBXO", new String[]{"Temporary", "Normal", V_HP_DAMAGE, V_HP_HEALED}, "When Hit Points change (by N or more). "
            + "\"Start of\" = before damage lands (reduce it), \"After\" = once it has. B = whose Hit Points change.");
    act(A_HP_VALUE, "LNBXO", new String[]{"Temporary", "Normal", "Max"}, "When Hit Points reach N (\"Start of\" = before, so it can be prevented).");
    act(A_COMBAT_END, "", none, "When combat ends.");

    cond(C_HAS, "XB", withExtra(CONDITIONS, "[X:assetSpells]Concentrating On"), "The creature has one of these conditions (or is concentrating on one of these spells).");
    cond(C_EQUIP, "XB", new String[]{V_NO_ARMOR, "Light Armor", "Medium Armor", V_HEAVY, V_SHIELD, "Simple Weapon", "Martial Weapon",
            "Melee Weapon", V_RANGED, V_FINESSE, "Heavy Weapon", "Light Weapon", "Two-Handed Weapon", "Versatile Weapon", "Thrown Weapon",
            "Unarmed", "Spellcasting Focus", "[X:assetItems]Asset Item"}, "What the creature wears or holds.");
    cond(C_PROF, "XB", new String[]{"Light Armor", "Medium Armor", "Heavy Armor", "Shields", "Simple Weapons", "Martial Weapons",
            "[X:skills]Skill", "[X:assetTools]Asset Tool", "[X:abilities]Saving Throw"}, "The creature is proficient with these.");
    cond(C_SCORE, "XCNB", ABILITY_NAMES, "Compare an ability score.");
    cond(C_HP, "XCNB", new String[]{"Temporary", "Normal", "Max"}, "Compare Hit Points (exact or a percentage of the maximum).");
    cond(C_RES, "XCNB", RESOURCES, "Compare what's left of a resource.");
    cond(C_LEVEL, "CNB", null, "Compare the class level (or a creature's level / CR).");
    cond(C_TYPE, "XB", CREATURE_TYPES, "The creature is one of these types.");
    cond(C_SIZE, "XB", SIZES, "The creature is one of these sizes.");
    cond(C_DAMAGE, "X", DAMAGE_TYPES, "The damage involved is one of these types.");
    cond(C_ATTACK, "X", new String[]{V_MELEE_ATTACK, "Ranged Weapon Attack", "Melee Spell Attack", "Ranged Spell Attack", "Unarmed Strike",
            "Saving Throw Spell", "Cantrip", "[N]Leveled Spell", V_WEAPON_ATTACK, V_OPPORTUNITY, V_SPELL_ATTACK_TYPE, "[X:abilities]" + V_USES_ABILITY,
            "[X:assetSpells]Specific Spell", "[X:spellSchools]" + V_SCHOOL},
            "The attack or spell is one of these (Unarmed Strike counts as a melee weapon attack too).");
    cond(C_COVER, "XB", new String[]{"No Cover", "Half Cover", "Three-Quarters Cover", "Total Cover"}, "The creature's cover.");
    cond(C_LIGHT, "XB", new String[]{"Bright Light", "Dim Light", "Darkness", "Magical Darkness"}, "The light the creature is in.");
    cond(C_VIS, "XB", new String[]{"Clear / Unobscured", "Lightly Obscured", "Heavily Obscured", "Hidden / Unseen", "Has Line of Sight"}, "What can be seen.");
    cond(C_MOVE, "XB", new String[]{"Standing", "Moving", "Flying", "Swimming", "Climbing", "Burrowing", "Mounted", "Prone", "[CN]" + V_STRAIGHT,
            V_TOWARD, "Adjacent to Ally (within 5 ft)", "No Other Creatures Within 5 ft"},
            "How the creature is moving or placed. A straight line takes a distance in feet; Moved Toward Target checks whether the mover ended closer to its target.");
    cond(C_DIST, "NCB", null, "Distance in feet between two creatures (pick both).");
    cond(C_ADV, "XB", new String[]{V_HAS_ADV, "Has Disadvantage", "Neither (Normal Roll)"}, "The roll's Advantage state.");
    cond(C_ENV, "X", new String[]{"Difficult Terrain", "Underwater", "Arctic", "Coast", "Desert", "Forest", "Grassland", "Mountain", "Swamp", "Underdark"}, "Where it happens.");
    cond(C_ROLL, "XCNB", new String[]{"[X:dice]Specific Dice Roll", "Total", "Roll Succeeded", "Roll Failed", "Half Damage on Success"},
            "Compare a die or the roll's total, or check how the roll went (Half Damage on Success: a save that halves damage when it succeeds).");
    cond(C_ACTIONS, "BX", new String[]{V_ATTACK_ACTION, "Dash", "Disengage", "Dodge", "Magic", "[CN]" + V_MOVEMENT}, "What the creature did this turn.");
    cond(C_EVENT, "XB", new String[]{V_ATTACKED, V_FORCED_SAVE, V_TOOK_DAMAGE, V_EXTENDED, "Cast a Spell"},
            "What happened since the creature's last turn (Rage keeps going only if one of these did).");
    cond(C_PRECEDED, "P", null, "Something happened first (Prior Condition) and nothing broke the chain in between (Unless Interrupted By).");
    cond(C_EFFECT, "XB", new String[]{"[X:features]" + V_AT_FEATURE, "[X:assetSpells]" + V_AT_SPELL, "[N]" + V_AT_MARK, V_BY_YOU},
            "The creature is under a feature's lasting effect (\"while raging\"), a spell, or carries a mark. Applied by You: only yours count.");
    cond(C_IS, "XB", new String[]{V_IS_YOU, V_IS_ALLY, V_IS_ENEMY}, "Who the checked creature is, seen from you (Target is you, an ally, an enemy).");
    cond(C_TURN, "XB", new String[]{V_THEIR_TURN, V_FIRST_ROUND, V_NOT_ACTED}, "Whose turn it is, the first round of combat, or a creature that hasn't acted yet.");

    // W on every effect: "Only when" (its own condition, read with the same roles as the feature's condition)
    fx(F_DAMAGE, "BTDXNW", new String[]{"[X:damageTypes]" + V_DMG_TYPE, V_SAME_DAMAGE}, "Deals damage. With two or more damage types the player picks one when using it. "
            + "On a hit trigger the dice join the attack's damage (doubled on a Critical Hit).");
    fx(F_HEAL, "BTDXNW", new String[]{V_NORMAL_HP, V_TEMP_HP, V_MAX_HP}, "Restores Hit Points, gives Temporary Hit Points or raises the maximum.");
    fx(F_APPLY, "BTDXW", CONDITIONS, "Gives a condition.");
    fx(F_REMOVE, "BTXW", withExtra(CONDITIONS, "[X:features]Feature Effect"), "Ends a condition (or a feature's lasting effect on the creature).");
    fx(F_IMMUNE, "BTDXW", CONDITIONS, "Can't be given these conditions (and loses them if it has them).");
    fx(F_AFFINITY, "BTDXW", new String[]{V_RESIST, "Immunity", "Vulnerability", "[X:damageTypes]" + V_DMG_TYPE, V_TRIGGER_TYPE}, "Resistance, immunity or vulnerability to damage types (Triggering Damage Type: the type of the damage that triggered it). Taken before damage lands, it also covers that damage.");
    fx(F_ROLL, "BTDXNW", new String[]{"[X:abilities]" + V_ATTACK, "[X:abilities]" + V_DAMAGE, "[X:skills]" + V_SKILL, "[X:abilities]" + V_CHECK,
            "[X:abilities]" + V_SAVE, V_INIT, V_DC, V_CONC, "Death Saving Throw", "Healing Roll", V_ADV, V_DIS, V_CRIT, V_SPELL_ATTACK, V_JACK, V_NO_ADV, "Cancel Disadvantage", V_FORCE_HIT,
            "Maximize Dice", "Only With Proficiency"},
            "Adds to rolls or a save DC, or gives Advantage / Disadvantage. A number or dice counts on the roll itself, or is held "
            + "until a roll fails (Bardic Inspiration). On a trigger it changes the triggering roll. Cancel Advantage: the roll can't have Advantage.");
    fx(F_STAT, "BTDXNW", new String[]{"[X:abilities]" + V_SCORE, V_REACH, "Carrying Capacity"}, "Changes an ability score or a stat (Reach: added to melee reach).");
    fx(F_AC, "BTDXNW", new String[]{V_FLAT_AC, "[X:abilities]" + V_BASE_AC, V_MIN_AC}, "Changes Armor Class. The base formula is 10 + the picked modifiers.");
    fx(F_SPEED, "BTDXNW", new String[]{V_WALK, V_FLY, V_SWIM, V_CLIMB, V_BURROW, "Halve Speed"}, "Changes Speed (a Fly / Swim / Climb Speed: the number, or the creature's Speed if none).");
    fx(F_PROF, "BTDXW", new String[]{"Light Armor", "Medium Armor", "Heavy Armor", "Shields", "Simple Weapons", "Martial Weapons",
            "[X:skills]" + V_SKILL_PROF, "[X:skills]" + V_EXPERTISE, "[X:assetTools]" + V_TOOL, "[X:abilities]" + V_SAVE_PROF, V_MASTERY},
            "Gives proficiencies or Expertise. Weapon Mastery uses the number as the count of mastery weapons.");
    fx(F_SENSE, "BTDXNW", new String[]{V_DARKVISION, V_BLINDSIGHT, V_TREMOR, V_TRUESIGHT}, "Gives a sense; the number is its range in feet.");
    fx(F_LANGUAGE, "BTDXW", LANGUAGES, "Gives languages.");
    EFFECTS.put(F_RESOURCE, new Type(F_RESOURCE, "BTXNW", new String[]{V_SPEND, V_RESTORE, V_RAISE, V_TO_SLOT, V_FROM_SLOT, V_REFILL_TO},
            "Spends, restores or raises a resource (Class Resources, a feature's uses, spell slots). Refill Up To: back up to the number.", V_TARGET_RES,
            new String[]{V_SLOTS, V_PACT, "[X:resources]" + V_CUSTOM_RES}));
    fx(F_ACTION, "BTDXNW", new String[]{V_EXTRA_ATTACK, V_EXTRA_ACTION, "Additional Bonus Action", "Additional Reaction", V_ATTACK_ACTION, V_UNARMED_STRIKE,
            "Cast a Spell", "Dash", "Disengage", "Dodge", "Help", "Hide", "Ready", "Search", "Use an Object", V_IMMEDIATE_ATTACK},
            "Extra Attack (the number = attacks per Attack action), an extra action, attacks (Attack: weapon attacks, Unarmed Strike: strikes; "
            + "the number = how many), or actions it lets you take (on a passive feature: as a Bonus Action). Immediate Attack: weapon attacks right now (as part of this use) against the affected creature's other party, or the creature picked.");
    fx(F_MOVE, "BTXNW", new String[]{V_PUSH, V_PULL, V_MOVE_ANY, V_TELEPORT, V_FREE_MOVE, "Extra Movement"}, "Moves a creature; the number is the distance in feet "
            + "(Move Without Provoking: extra movement this turn that doesn't provoke Opportunity Attacks; Extra Movement: extra movement that does).");
    fx(F_SHAPE, "BTDXW", new String[]{"[X:assetCreatures]Asset Creature"}, "Turns the creature into one of these forms (or the forms its Creature form choice allows).");
    fx(F_SUMMON, "BTDXNW", new String[]{"[X:assetCreatures]Asset Creature"}, "Summons creatures; the number is how many.");
    fx(F_SPELL, "BTDXW", new String[]{"Add to Known/Prepared Spells", V_CAST_FREE, V_CAST_WILL, "[X:assetSpells]" + V_ASSET_SPELL,
            "[X:assetLists]Asset List", V_CANTRIPS}, "Gives spells or free casts. Extra Cantrips Known uses the number; Cast Without Slot uses it as the casts.");
    fx(F_WEAPON, "BTDXNW", new String[]{"[X:abilities]" + V_OVERRIDE_STAT, V_DIE, "[X:damageTypes]" + V_DMG_TYPE_WEAPON, V_MAGICAL, "[X:masteries]Use Mastery Property"},
            "Changes how weapons or Unarmed Strikes work (the attacks the feature's condition / Only when allows). The damage die uses the number "
            + "as its size (Martial Arts); a damage type is offered as another way to attack.");
    fx(F_META, "BTDXNW", new String[]{"Ignore V/S/M Components", "Double Range", "Double Duration", "[X:damageTypes]" + V_SPELL_DMG_TYPE,
            V_AUTO_SAVE, "[X:abilities]" + V_ADD_MOD_DMG, "[X:assetSpells]" + V_SPELL_DIE, V_SPELL_RANGE}, "Changes how spells are cast (Allies Auto-Succeed Save: up to the number of them; Spell Damage Die: the picked spells' damage die becomes a d<number>; Increase Spell Range: + the number in feet).");
    fx(F_MARK, "BTDXNW", new String[]{V_ASSIGN_MARK, V_CLEAR_MARK}, "Marks a creature with an ID (the number) that conditions and activations can check.");
    fx(F_PREVENT, "BTDXNW", new String[]{V_NEGATE, V_HALVE, V_REDUCE, V_NO_MOVE, V_NO_HEAL, V_SUPPRESS, V_NO_SPELLS, V_STAY_UP, "Prevent Reactions", "Prevent Opportunity Attacks"},
            "Stops or reduces something. Reduce uses the number; Drop to HP Instead of 0 uses it as the Hit Points kept.");
    fx(F_SIGNAL, "BTDNW", null, "Sends a signal ID that Signal ID Received activations listen for.");
    fx(F_REROLL, "BTDXNW", new String[]{V_REROLL, V_REROLL_ADV, V_MIN_DIE, V_SET_DIE, V_STORED_ROLL, V_SCORE_MIN, "[X:abilities]" + V_ATTACK, "[X:skills]" + V_SKILL,
            "[X:abilities]" + V_CHECK, "[X:abilities]" + V_SAVE, V_INIT, V_CONC, "Death Saving Throw", "Only With Proficiency"},
            "Rerolls or fixes a die (a number added to a reroll is a bonus; the minimum / fixed value uses the number; a stored roll comes from the Stored Rolls resource its Uses spend).");
    fx(F_WARD, "BTDXNW", new String[]{V_WARD_HP, V_WARD_DICE, V_WARD_RESTORE, V_WARD_ABSORB}, "A ward that takes damage before Temporary Hit Points. Hit Point Ward: the number (or dice) of Hit Points; Dice Ward: holds that many dice (the Formula's die size; points spent with Spend any = dice) rolled to reduce damage; Restore Ward: the creature's ward from this feature regains the number, up to its maximum; Absorb...: your ward takes the triggering damage for another creature.");
}

static String[] withExtra(String[] base, String... more) {
    String[] out = Arrays.copyOf(base, base.length + more.length);
    System.arraycopy(more, 0, out, base.length, more.length);
    return out;
}

// "[X:skills]Skill Check" -> {"X:skills", "Skill Check"}
static String[] parseOpt(String opt) {
    if (opt.startsWith("[")) {
        int e = opt.indexOf(']');
        return new String[]{opt.substring(1, e), opt.substring(e + 1)};
    }
    return new String[]{"", opt};
}

static String optName(String opt) { return parseOpt(opt)[1]; }

// Dynamic lists for X fields ("resources" comes from the class being edited: its resources and features with uses)
static java.util.function.Supplier<List<String>> resourceNames = ArrayList::new;
// "features" (Under Effect): ability names of the class being edited (ClassEditor sets it)
static java.util.function.Supplier<List<String>> featureNames = ArrayList::new;

static List<String> source(String src) {
    switch (src) {
        case "skills": return Arrays.asList(GameData.ALL_SKILLS);
        case "abilities": return Arrays.asList(ABILITY_NAMES);
        case "damageTypes": return Arrays.asList(DAMAGE_TYPES);
        case "dice": return Arrays.asList(DICE);
        case "assetConditions": return CustomAssets.conditionNames();
        case "assetItems": return ClassEditor.catalogNames();
        case "assetTools": return GameData.allTools();
        case "assetSpells": return CustomAssets.spellOptions();
        case "assetLists": return ClassData.listNames();
        case "assetCreatures": {
            List<String> out = new ArrayList<>();
            for (Map<String, Object> n : CustomAssets.placeableNpcs()) if (!out.contains(CustomAssets.str(n, "name"))) out.add(CustomAssets.str(n, "name"));
            return out;
        }
        case "resources": return resourceNames.get();
        case "features": return featureNames.get();
        case "masteries": return new ArrayList<>(WeaponRules.MASTERY_INFO.keySet());
        case "spellSchools": return Arrays.asList(SPELL_SCHOOLS);
        default: return Collections.emptyList();
    }
}

// "Strength (STR)" -> "STR" (and "STR" stays "STR")
static String abbr(String ability) {
    int o = ability.indexOf('('), c = ability.indexOf(')');
    return o >= 0 && c > o ? ability.substring(o + 1, c) : ability;
}

static String abilityName(String code) {
    for (String a : ABILITY_NAMES) if (abbr(a).equals(code)) return a;
    return code;
}

// ===============================================================
// Reading entries
// ===============================================================
static boolean isV2(Map<?, ?> m) {
    return m.containsKey("activations") || m.containsKey("effects") || (m.get("uses") instanceof Map && ((Map<?, ?>) m.get("uses")).containsKey("limited"));
}

static Map<String, Object> map(Object o) {
    Map<String, Object> out = new LinkedHashMap<>();
    if (o instanceof Map) for (Map.Entry<?, ?> en : ((Map<?, ?>) o).entrySet()) out.put(String.valueOf(en.getKey()), en.getValue());
    return out;
}

static List<Map<String, Object>> entries(Map<?, ?> m, String key) {
    List<Map<String, Object>> out = new ArrayList<>();
    if (m != null && m.get(key) instanceof List) for (Object o : (List<?>) m.get(key)) if (o instanceof Map) out.add(map(o));
    return out;
}

static List<String> values(Map<?, ?> e) { return CustomAssets.list(e, "values"); }

static List<String> sub(Map<?, ?> e, String value) {
    Object s = e.get("subs");
    return s instanceof Map ? CustomAssets.list((Map<?, ?>) s, value) : new ArrayList<>();
}

static int subNum(Map<?, ?> e, String value, int def) {
    Object s = e.get("subNums");
    return s instanceof Map ? CustomAssets.intVal((Map<?, ?>) s, value, def) : def;
}

static List<String> actors(Map<?, ?> e) { return values(map(e.get("who"))); }

static boolean hasValue(Map<?, ?> e, String v) { return values(e).contains(v); }

// A Modify Roll die that waits for a failed roll. Entries saved before the choice existed have no "applies": a die on an
// attack, check or save was always held back then.
static boolean heldForFailure(Map<?, ?> e) {
    String a = CustomAssets.str(e, "applies");
    if (!a.isEmpty()) return AP_FAIL.equals(a);
    List<String> v = values(e);
    return e.get("dice") != null && !v.contains(V_DAMAGE) && (v.contains(V_ATTACK) || v.contains(V_CHECK) || v.contains(V_SAVE));
}

// A Roll to Hit with an action cost and no Active activation: recorded for the table, not run by the engine yet
static boolean costedRollToHit(List<Map<String, Object>> activations) {
    boolean costed = false;
    for (Map<String, Object> a : activations) {
        if (A_ACTIVE.equals(a.get("type"))) return false;
        String eco = CustomAssets.str(a, "economy");
        if (A_HIT.equals(a.get("type")) && !eco.isEmpty() && !E_NO_COST.equals(eco)) costed = true;
    }
    return costed;
}

// A copy of the entry without leftover duplicate fields. Actions Taken This Turn once had a comparison of its own besides
// Movement's; only Movement's is kept (it takes the old one's number if its own was never filled in).
static Map<String, Object> tidy(Map<?, ?> e) {
    Map<String, Object> out = map(e);
    if (!C_ACTIONS.equals(out.get("type"))) return out;
    int old = CustomAssets.intVal(out, "number", 0);
    if (old > 0 && hasValue(out, V_MOVEMENT) && subNum(out, V_MOVEMENT, 1) <= 1) {
        Map<String, Object> nums = map(out.get("subNums")), cmps = map(out.get("subCmps"));
        nums.put(V_MOVEMENT, old);
        cmps.put(V_MOVEMENT, CustomAssets.str(out, "cmp").isEmpty() ? ">=" : CustomAssets.str(out, "cmp"));
        out.put("subNums", nums);
        out.put("subCmps", cmps);
    }
    out.remove("cmp");
    out.remove("number");
    return out;
}

// ===============================================================
// Building entries (upgrade + editor defaults)
// ===============================================================
static Map<String, Object> entry(String type, String... vals) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("type", type);
    if (vals.length > 0) m.put("values", new ArrayList<Object>(Arrays.asList(vals)));
    return m;
}

static Map<String, Object> entry(String type, List<String> vals) {
    Map<String, Object> m = entry(type);
    m.put("values", new ArrayList<Object>(vals));
    return m;
}

@SuppressWarnings("unchecked")
static Map<String, Object> withSub(Map<String, Object> e, String value, List<String> list) {
    Map<String, Object> subs = e.get("subs") instanceof Map ? (Map<String, Object>) e.get("subs") : new LinkedHashMap<>();
    subs.put(value, new ArrayList<Object>(list));
    e.put("subs", subs);
    return e;
}

static Map<String, Object> who(String... actors) {
    Map<String, Object> w = new LinkedHashMap<>();
    w.put("values", new ArrayList<Object>(Arrays.asList(actors)));
    return w;
}

static Map<String, Object> op(String o) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("op", o);
    return m;
}

static List<String> abilityNames(List<String> codes) {
    List<String> out = new ArrayList<>();
    for (String c : codes) out.add(abilityName(c));
    return out;
}

static List<String> abbrs(List<String> names) {
    List<String> out = new ArrayList<>();
    for (String n : names) out.add(abbr(n));
    return out;
}

private static String durationName(String old) {
    switch (old) {
        case ClassFeatures.D_TURN: return D_TURN;
        case ClassFeatures.D_START: return D_START;
        case ClassFeatures.D_END_NEXT: return D_END_NEXT;
        case ClassFeatures.D_MINUTE: return D_MIN;
        case ClassFeatures.D_10MIN: return D_10MIN;
        case ClassFeatures.D_HOUR: return D_HOUR;
        default: return D_INSTANT;
    }
}

// The engine's duration for a schema duration (combat never outlasts an hour, so longer ones count as 1 hour)
static String runtimeDuration(String d) {
    switch (d) {
        case D_TURN: return ClassFeatures.D_TURN;
        case D_START: return ClassFeatures.D_START;
        case D_END_NEXT: return ClassFeatures.D_END_NEXT;
        case D_MIN: return ClassFeatures.D_MINUTE;
        case D_10MIN: return ClassFeatures.D_10MIN;
        case D_HOUR: case D_8H: case D_24H: case D_SHORT: case D_LONG: return ClassFeatures.D_HOUR;
        default: return ClassFeatures.D_NONE;
    }
}

static List<Object> rechargeRules(String recharge) {
    List<Object> out = new ArrayList<>();
    Map<String, Object> r = new LinkedHashMap<>();
    if (ClassFeatures.R_SHORT.equals(recharge)) r.put("when", new ArrayList<Object>(Arrays.asList(RP_SHORT, RP_LONG)));
    else r.put("when", new ArrayList<Object>(Collections.singletonList(RP_LONG)));
    out.add(r);
    if (ClassFeatures.R_SHORT_ONE.equals(recharge)) {
        Map<String, Object> one = new LinkedHashMap<>();
        one.put("when", new ArrayList<Object>(Collections.singletonList(RP_SHORT)));
        one.put("amount", ClassFeatures.Amount.fixed(1).toJson());
        out.add(one);
    }
    return out;
}

static Map<String, Object> usesOf(ClassFeatures.Amount max, String pool, int cost, boolean spendAny, List<Object> replenish) {
    Map<String, Object> u = new LinkedHashMap<>();
    u.put("limited", true);
    if (pool.isEmpty()) {
        u.put("max", (max != null ? max : ClassFeatures.Amount.fixed(1)).toJson());
        u.put("replenish", replenish);
    } else {
        u.put("pool", pool);
    }
    u.put("cost", cost);
    if (spendAny) u.put("spendAny", true);
    return u;
}

private static void addAnd(List<Object> cond, Object... items) {
    if (!cond.isEmpty()) cond.add(op("AND"));
    cond.addAll(Arrays.asList(items));
}

private static Map<String, Object> self(Map<String, Object> e) {
    e.put("who", who("Self"));
    return e;
}

// Feature in the older parts format -> this schema
static Map<String, Object> upgrade(Map<?, ?> old) {
    ClassFeatures.Feature L = ClassFeatures.parseLegacy(old);
    Map<String, Object> out = new LinkedHashMap<>();
    if (old.containsKey("level")) out.put("level", L.level);
    if (!ClassFeatures.K_FEATURE.equals(L.kind)) {
        out.putAll(map(old));
        out.remove("activation");
        return out;
    }
    out.put("name", L.name);
    out.put("description", L.description);

    // ---- uses ----
    boolean onHit = ClassFeatures.ON_HIT.equals(L.activation);
    if (L.uses != null || !L.shareWith.isEmpty()) {
        out.put("uses", usesOf(L.uses, L.shareWith, L.cost, L.spendAny, rechargeRules(L.recharge)));
    } else if (onHit) { // once per turn
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("when", new ArrayList<Object>(Collections.singletonList(RP_TURN_START)));
        out.put("uses", usesOf(ClassFeatures.Amount.fixed(1), "", 1, false, new ArrayList<Object>(Collections.singletonList(r))));
    } else {
        Map<String, Object> u = new LinkedHashMap<>();
        u.put("limited", false);
        out.put("uses", u);
    }

    // ---- duration ----
    boolean passive = ClassFeatures.PASSIVE.equals(L.activation);
    Map<String, Object> dur = new LinkedHashMap<>();
    dur.put("type", passive ? D_PERM : durationName(L.duration));
    dur.put("concentration", false);
    List<Object> ends = new ArrayList<>();
    if (L.sustain) {
        Map<String, Object> ev = entry(C_EVENT, V_ATTACKED, V_FORCED_SAVE, V_EXTENDED);
        ev.put("who", who("Self"));
        ends.add(op("NOT"));
        ends.add(ev);
    }
    if (L.endOnIncap) {
        Map<String, Object> c = entry(C_HAS, "Incapacitated");
        c.put("who", who("Self"));
        if (!ends.isEmpty()) ends.add(op("OR"));
        ends.add(c);
    }
    if (L.endOnDamage) {
        Map<String, Object> c = entry(C_EVENT, V_TOOK_DAMAGE);
        c.put("who", who(ClassFeatures.T_SELF.equals(L.target) ? "Self" : "Target"));
        if (!ends.isEmpty()) ends.add(op("OR"));
        ends.add(c);
    }
    dur.put("endsEarly", !ends.isEmpty());
    if (!ends.isEmpty()) dur.put("endCondition", ends);
    out.put("duration", dur);

    // ---- activations ----
    List<Object> acts = new ArrayList<>();
    Map<String, Object> a;
    switch (L.activation) {
        case ClassFeatures.ACTION: case ClassFeatures.MAGIC: a = entry(A_ACTIVE); a.put("economy", E_ACTION); break;
        case ClassFeatures.BONUS: a = entry(A_ACTIVE); a.put("economy", E_BONUS); break;
        case ClassFeatures.REACTION: a = entry(A_ACTIVE); a.put("economy", E_REACTION); break;
        case ClassFeatures.FREE: a = entry(A_ACTIVE); a.put("economy", E_NONE); break;
        case ClassFeatures.REST: a = entry(A_ACTIVE); a.put("economy", E_OUTSIDE); break;
        case ClassFeatures.ON_HIT: a = self(entry(A_HIT)); a.put("timing", "After"); break;
        case ClassFeatures.INITIATIVE: a = self(entry(A_INIT)); a.put("timing", "Start of"); break;
        case ClassFeatures.FAILED_CHECK: a = self(entry(A_CHECK)); a.put("timing", "After"); a.put("outcome", "Failure"); break;
        default: a = entry(A_PASSIVE);
    }
    acts.add(a);
    if (L.beforeAttack) {
        Map<String, Object> b = self(entry(A_HIT));
        b.put("timing", "Start of");
        acts.add(b);
    }
    out.put("activations", acts);
    out.put("magical", ClassFeatures.MAGIC.equals(L.activation));

    // ---- condition ----
    List<Object> cond = new ArrayList<>();
    if (!L.onlyTypes.isEmpty()) {
        Map<String, Object> c = entry(C_TYPE, L.onlyTypes);
        c.put("who", who("Target"));
        addAnd(cond, c);
    }
    if (L.hitFinesseOrRanged) addAnd(cond, self(entry(C_EQUIP, V_FINESSE, V_RANGED)));
    if (L.hitMeleeOnly) addAnd(cond, entry(C_ATTACK, V_MELEE_ATTACK));
    if (L.hitNeedsAdvantage) addAnd(cond, self(entry(C_ADV, V_HAS_ADV)));
    if (L.needsAttack) addAnd(cond, self(entry(C_ACTIONS, V_ATTACK_ACTION)));
    if (!L.unarmoredAc.isEmpty() || L.unarmoredSpeed != null || L.martialArts != null) addAnd(cond, self(entry(C_EQUIP, V_NO_ARMOR)));
    if (L.unarmoredSpeed != null || L.martialArts != null) addAnd(cond, op("NOT"), self(entry(C_EQUIP, V_SHIELD)));
    if (L.passiveSpeed != 0) addAnd(cond, op("NOT"), self(entry(C_EQUIP, V_HEAVY)));
    out.put("condition", cond);

    // ---- effects ----
    Map<String, Object> w = new LinkedHashMap<>();
    List<Object> wa = new ArrayList<>();
    int area = 0;
    switch (L.target) {
        case ClassFeatures.T_ALLY: wa.add("Self"); wa.add("Any Ally"); break;
        case ClassFeatures.T_OTHER_ALLY: wa.add("Any Ally"); break;
        case ClassFeatures.T_ENEMY: wa.add("Any Enemy"); break;
        case ClassFeatures.T_ANY: wa.add("Any Creature"); break;
        case ClassFeatures.T_ALLIES: wa.add("Self"); wa.add("Any Ally"); wa.add("Area of Effect"); area = Math.max(5, L.range); break;
        case ClassFeatures.T_ENEMIES: wa.add("Any Enemy"); wa.add("Area of Effect"); area = Math.max(5, L.range); break;
        default: wa.add("Self");
    }
    w.put("values", wa);
    if (area > 0) {
        Map<String, Object> sn = new LinkedHashMap<>();
        sn.put("Area of Effect", area);
        w.put("subNums", sn);
    }
    Map<String, Object> tg = new LinkedHashMap<>();
    tg.put("mode", L.save.isEmpty() ? M_AUTO : M_SAVE);
    if (!L.save.isEmpty()) tg.put("saves", new ArrayList<Object>(Collections.singletonList(abilityName(L.save))));
    tg.put("half", L.half);
    tg.put("max", area > 0 || ClassFeatures.T_SELF.equals(L.target) ? 0 : 1);
    tg.put("range", area > 0 ? 0 : L.range);
    tg.put("dc", L.dcAbility.isEmpty() ? DC_SPELL : L.dcAbility);
    List<Object> fx = new ArrayList<>();
    java.util.function.Function<Map<String, Object>, Map<String, Object>> target = e -> {
        e.put("who", CustomAssets.deepCopy(w));
        e.put("targeting", CustomAssets.deepCopy(tg));
        if (EFFECTS.get(String.valueOf(e.get("type"))).has('D')) e.put("duration", D_SAME);
        return e;
    };
    java.util.function.Function<Map<String, Object>, Map<String, Object>> mine = e -> {
        e.put("who", who("Self"));
        if (EFFECTS.get(String.valueOf(e.get("type"))).has('D')) e.put("duration", D_SAME);
        return e;
    };
    if (L.heal != null) { Map<String, Object> e = target.apply(entry(F_HEAL, V_NORMAL_HP)); e.put("dice", L.heal.toJson()); fx.add(e); }
    if (L.damage != null) {
        List<String> types = new ArrayList<>();
        if (!L.damageType.isEmpty()) types.add(L.damageType);
        if (!L.damageType2.isEmpty()) types.add(L.damageType2);
        Map<String, Object> e = target.apply(withSub(entry(F_DAMAGE, V_DMG_TYPE), V_DMG_TYPE, types));
        e.put("dice", L.damage.toJson());
        fx.add(e);
    }
    if (L.hitDice != null) {
        Map<String, Object> e = entry(F_DAMAGE, V_SAME_DAMAGE);
        e.put("who", who("Target"));
        e.put("duration", D_INSTANT);
        e.put("dice", L.hitDice.toJson());
        fx.add(e);
    }
    if (!L.conds.isEmpty()) fx.add(target.apply(entry(F_APPLY, L.conds)));
    if (!L.resist.isEmpty()) fx.add(target.apply(withSub(entry(F_AFFINITY, V_RESIST, V_DMG_TYPE), V_DMG_TYPE, L.resist)));
    if (L.meleeDamage != null) {
        Map<String, Object> e = target.apply(withSub(entry(F_ROLL, V_DAMAGE), V_DAMAGE, Collections.singletonList(abilityName("STR"))));
        e.put("amount", L.meleeDamage.toJson());
        fx.add(e);
    }
    if (L.advStr) {
        Map<String, Object> e = withSub(entry(F_ROLL, V_CHECK, V_SAVE, V_ADV), V_CHECK, Collections.singletonList(abilityName("STR")));
        fx.add(target.apply(withSub(e, V_SAVE, Collections.singletonList(abilityName("STR")))));
    }
    if (!L.advSaves.isEmpty()) fx.add(target.apply(withSub(entry(F_ROLL, V_SAVE, V_ADV), V_SAVE, abilityNames(L.advSaves))));
    if (L.recklessAtk) fx.add(target.apply(withSub(entry(F_ROLL, V_ATTACK, V_ADV), V_ATTACK, Collections.singletonList(abilityName("STR")))));
    if (L.advAgainst) { Map<String, Object> e = target.apply(entry(F_ROLL, V_ATTACK, V_ADV)); e.put("against", true); fx.add(e); }
    if (L.ac != 0) { Map<String, Object> e = target.apply(entry(F_AC, V_FLAT_AC)); e.put("amount", ClassFeatures.Amount.fixed(L.ac).toJson()); fx.add(e); }
    if (L.speed != 0) { Map<String, Object> e = target.apply(entry(F_SPEED, V_WALK)); e.put("amount", ClassFeatures.Amount.fixed(L.speed).toJson()); fx.add(e); }
    if (L.dcBonus != 0) { Map<String, Object> e = target.apply(entry(F_ROLL, V_DC)); e.put("amount", ClassFeatures.Amount.fixed(L.dcBonus).toJson()); fx.add(e); }
    if (L.advSpellAtk) fx.add(target.apply(entry(F_ROLL, V_SPELL_ATTACK, V_ADV)));
    if (L.noSpells) fx.add(target.apply(entry(F_PREVENT, V_NO_SPELLS)));
    if (L.shape) fx.add(target.apply(entry(F_SHAPE)));
    if (L.inspiration != null) { Map<String, Object> e = target.apply(entry(F_ROLL, V_ATTACK, V_CHECK, V_SAVE)); e.put("dice", L.inspiration.toJson()); fx.add(e); }
    if (L.tempHp != null) { Map<String, Object> e = target.apply(entry(F_HEAL, V_TEMP_HP)); e.put("dice", L.tempHp.toJson()); fx.add(e); }
    // turn economy
    if (L.extraAction) fx.add(mine.apply(entry(F_ACTION, V_EXTRA_ACTION)));
    if (!L.actions.isEmpty()) fx.add(mine.apply(entry(F_ACTION, L.actions)));
    if (L.strikes > 0) { Map<String, Object> e = mine.apply(entry(F_ACTION, V_ATTACK_ACTION)); e.put("amount", ClassFeatures.Amount.fixed(L.strikes).toJson()); fx.add(e); }
    if (!ClassFeatures.RS_NONE.equals(L.restore)) {
        String v = ClassFeatures.RS_CREATE.equals(L.restore) ? V_TO_SLOT : ClassFeatures.RS_CONVERT.equals(L.restore) ? V_FROM_SLOT : V_RESTORE;
        Map<String, Object> e = entry(F_RESOURCE, v);
        e.put("who", who("Self"));
        Map<String, Object> extra = new LinkedHashMap<>();
        String res = ClassFeatures.RS_POOL.equals(L.restore) ? V_CUSTOM_RES : ClassFeatures.RS_PACT.equals(L.restore) ? V_PACT : V_SLOTS;
        List<Object> targets = new ArrayList<>(Collections.singletonList(res));
        if (!V_CUSTOM_RES.equals(res) && !L.restorePool.isEmpty()) targets.add(V_CUSTOM_RES);
        extra.put(V_TARGET_RES, targets);
        e.put("extra", extra);
        if (!L.restorePool.isEmpty()) withSub(e, V_CUSTOM_RES, Collections.singletonList(L.restorePool));
        if (ClassFeatures.RS_SLOTS.equals(L.restore)) e.put("amount", ClassFeatures.kind(ClassFeatures.A_HALF).toJson());
        fx.add(e);
    }
    if (!L.removeConds.isEmpty()) {
        Map<String, Object> e = target.apply(entry(F_REMOVE, L.removeConds));
        if (L.removeCost > 0) e.put("cost", L.removeCost);
        fx.add(e);
    }
    // always on
    if (!L.unarmoredAc.isEmpty()) {
        List<String> abs = new ArrayList<>(Collections.singletonList(abilityName("DEX")));
        if (!"DEX".equals(L.unarmoredAc)) abs.add(abilityName(L.unarmoredAc));
        Map<String, Object> e = mine.apply(withSub(entry(F_AC, V_BASE_AC), V_BASE_AC, abs));
        e.put("shield", L.unarmoredShield);
        fx.add(e);
    }
    if (L.unarmoredSpeed != null) { Map<String, Object> e = mine.apply(entry(F_SPEED, V_WALK)); e.put("amount", L.unarmoredSpeed.toJson()); fx.add(e); }
    if (L.jackOfAllTrades) fx.add(mine.apply(entry(F_ROLL, V_JACK)));
    if (!L.passiveAdvSaves.isEmpty()) fx.add(mine.apply(withSub(entry(F_ROLL, V_SAVE, V_ADV), V_SAVE, abilityNames(L.passiveAdvSaves))));
    if (L.martialArts != null) { Map<String, Object> e = mine.apply(entry(F_WEAPON, V_DIE)); e.put("amount", L.martialArts.toJson()); fx.add(e); }
    if (!L.bonusActions.isEmpty()) fx.add(mine.apply(entry(F_ACTION, L.bonusActions)));
    List<String> profs = new ArrayList<>();
    for (String t : L.armorTraining) profs.add("Shields".equals(t) ? "Shields" : t + " Armor");
    for (String t : L.weaponTraining) profs.add(t + " Weapons");
    if (!profs.isEmpty()) fx.add(mine.apply(entry(F_PROF, profs)));
    if (L.weaponMastery != null) { Map<String, Object> e = mine.apply(entry(F_PROF, V_MASTERY)); e.put("amount", L.weaponMastery.toJson()); fx.add(e); }
    if (L.attacks != null) { Map<String, Object> e = mine.apply(entry(F_ACTION, V_EXTRA_ATTACK)); e.put("amount", L.attacks.toJson()); fx.add(e); }
    if (L.critRange < 20) { Map<String, Object> e = mine.apply(entry(F_ROLL, V_CRIT)); e.put("amount", ClassFeatures.Amount.fixed(L.critRange).toJson()); fx.add(e); }
    if (L.hpPerLevel > 0) { Map<String, Object> e = mine.apply(entry(F_HEAL, V_MAX_HP)); e.put("amount", ClassFeatures.levelTimes(L.hpPerLevel).toJson()); fx.add(e); }
    if (L.passiveSpeed != 0) { Map<String, Object> e = mine.apply(entry(F_SPEED, V_WALK)); e.put("amount", ClassFeatures.Amount.fixed(L.passiveSpeed).toJson()); fx.add(e); }
    if (L.darkvision > 0) { Map<String, Object> e = mine.apply(entry(F_SENSE, V_DARKVISION)); e.put("amount", ClassFeatures.Amount.fixed(L.darkvision).toJson()); fx.add(e); }
    if (!L.skills.isEmpty()) fx.add(mine.apply(withSub(entry(F_PROF, V_SKILL_PROF), V_SKILL_PROF, L.skills)));
    if (!L.saves.isEmpty()) fx.add(mine.apply(withSub(entry(F_PROF, V_SAVE_PROF), V_SAVE_PROF, abilityNames(L.saves))));
    if (!L.tools.isEmpty()) fx.add(mine.apply(withSub(entry(F_PROF, V_TOOL), V_TOOL, L.tools)));
    if (!L.languages.isEmpty()) fx.add(mine.apply(entry(F_LANGUAGE, L.languages)));
    if (!L.passiveResist.isEmpty()) fx.add(mine.apply(withSub(entry(F_AFFINITY, V_RESIST, V_DMG_TYPE), V_DMG_TYPE, L.passiveResist)));
    if (L.extraCantrips > 0) { Map<String, Object> e = mine.apply(entry(F_SPELL, V_CANTRIPS)); e.put("amount", ClassFeatures.Amount.fixed(L.extraCantrips).toJson()); fx.add(e); }
    if (!L.skillBonusAbility.isEmpty() && !L.skillBonusSkills.isEmpty()) {
        Map<String, Object> e = mine.apply(withSub(entry(F_ROLL, V_SKILL), V_SKILL, L.skillBonusSkills));
        e.put("amount", ClassFeatures.mod(L.skillBonusAbility).toJson());
        fx.add(e);
    }
    // a feature that picks a target but has no effect the engine models yet keeps its target on a Mark Creature effect
    boolean carried = false;
    for (Object o : fx) {
        Map<?, ?> e = (Map<?, ?>) o;
        String t = String.valueOf(e.get("type"));
        if (e.containsKey("targeting") && !F_ACTION.equals(t) && !F_RESOURCE.equals(t)) carried = true;
    }
    if (!carried && (!ClassFeatures.T_SELF.equals(L.target) || !L.save.isEmpty() || L.range > 0) && L.hitDice == null) {
        Map<String, Object> e = target.apply(entry(F_MARK, "Assign Mark ID"));
        e.put("amount", ClassFeatures.Amount.fixed(1).toJson());
        fx.add(0, e);
    }
    out.put("effects", fx);

    // ---- choice (its Options items are features too) ----
    if (old.get("choice") instanceof Map) {
        Map<String, Object> ch = map(old.get("choice"));
        if (ch.get("items") instanceof List) {
            List<Object> items = new ArrayList<>();
            for (Object o : (List<?>) ch.get("items")) if (o instanceof Map) items.add(isV2((Map<?, ?>) o) ? o : upgrade((Map<?, ?>) o));
            ch.put("items", items);
        }
        out.put("choice", ch);
    }
    return out;
}

// ===============================================================
// Compiling: schema -> the engine's Feature fields
// ===============================================================
static final class Rule {
    List<String> when = new ArrayList<>();
    int every;                       // Every N Rounds
    int signal;                      // Signal ID Received
    ClassFeatures.Amount amount;     // null = all

    boolean onRest() {
        return when.contains(RP_SHORT) || when.contains(RP_LONG) || when.contains(RP_DAWN);
    }
}

static List<Rule> rules(Object o) {
    List<Rule> out = new ArrayList<>();
    if (!(o instanceof List)) return out;
    for (Object x : (List<?>) o) {
        if (!(x instanceof Map)) continue;
        Map<?, ?> m = (Map<?, ?>) x;
        Rule r = new Rule();
        r.when = CustomAssets.list(m, "when");
        r.every = Math.max(1, subNum(m, RP_ROUNDS, 1));
        r.signal = subNum(m, RP_SIGNAL, 0);
        r.amount = ClassFeatures.Amount.of(m.get("amount"));
        out.add(r);
    }
    return out;
}

// "Long Rest", "Short or Long Rest", "Long Rest (one back on a Short Rest)", or the rules spelled out
static String rechargeText(List<Rule> rules) {
    if (rules.isEmpty()) return "Long Rest";
    if (rules.size() == 1 && rules.get(0).amount == null) {
        Set<String> w = new HashSet<>(rules.get(0).when);
        if (w.equals(new HashSet<>(Collections.singletonList(RP_LONG)))) return ClassFeatures.R_LONG;
        if (w.equals(new HashSet<>(Arrays.asList(RP_SHORT, RP_LONG)))) return ClassFeatures.R_SHORT;
    }
    if (rules.size() == 2 && rules.get(0).amount == null && rules.get(0).when.equals(Collections.singletonList(RP_LONG))
            && rules.get(1).when.equals(Collections.singletonList(RP_SHORT)) && rules.get(1).amount != null
            && ClassFeatures.A_FIXED.equals(rules.get(1).amount.kind) && rules.get(1).amount.value == 1) return ClassFeatures.R_SHORT_ONE;
    List<String> parts = new ArrayList<>();
    for (Rule r : rules) parts.add(ruleText(r, null, 1));
    return String.join("; ", parts);
}

static String ruleText(Rule r, Map<?, ?> rec, int lv) {
    List<String> w = new ArrayList<>();
    for (String s : r.when) w.add(RP_ROUNDS.equals(s) ? "every " + r.every + " rounds" : RP_SIGNAL.equals(s) ? "signal " + r.signal : s);
    String amt = r.amount == null ? "all" : rec != null ? String.valueOf(r.amount.eval(rec, lv)) : r.amount.text();
    return (w.isEmpty() ? "never" : String.join(" / ", w)) + ": regain " + amt;
}

// Uses an owner regains on a rest (used = uses spent now, max = its maximum)
static int regained(List<Rule> rules, boolean longRest, int used, Map<?, ?> rec, int lv) {
    if (longRest) return used; // a Long Rest brings everything back
    int back = 0;
    for (Rule r : rules) {
        if (!r.when.contains(RP_SHORT)) continue;
        if (r.amount == null) return used;
        back += Math.max(0, r.amount.eval(rec, lv));
    }
    return Math.min(used, back);
}

// Read item lists in a condition; `negated` = the item directly follows a NOT
private static final class CondItem {
    Map<String, Object> e;
    boolean negated;
}

static List<CondItem> condItems(List<Map<String, Object>> list) {
    List<CondItem> out = new ArrayList<>();
    boolean not = false;
    for (Map<String, Object> m : list) {
        if (m.containsKey("op")) {
            not = "NOT".equals(m.get("op"));
            continue;
        }
        CondItem c = new CondItem();
        c.e = m;
        c.negated = not;
        not = false;
        out.add(c);
    }
    return out;
}

private static boolean condHas(List<CondItem> items, String type, String value, boolean negated) {
    for (CondItem c : items) {
        if (c.negated == negated && type.equals(c.e.get("type")) && (value == null || hasValue(c.e, value))) return true;
    }
    return false;
}

static void compile(Map<?, ?> m, ClassFeatures.Feature f) {
    boolean magical = CustomAssets.bool(m, "magical");
    f.magical = magical;
    // ---- activation ----
    List<Map<String, Object>> acts = entries(m, "activations");
    boolean recordOnly = costedRollToHit(acts); // never a button, an automatic hit rider or an always-on bonus
    String act = null;
    for (Map<String, Object> a : acts) {
        if (!A_ACTIVE.equals(a.get("type"))) continue;
        switch (CustomAssets.str(a, "economy")) {
            case E_BONUS: act = ClassFeatures.BONUS; break;
            case E_REACTION: act = ClassFeatures.REACTION; break;
            case E_NONE: act = ClassFeatures.FREE; break;
            case E_OUTSIDE: act = ClassFeatures.REST; break;
            default: act = magical ? ClassFeatures.MAGIC : ClassFeatures.ACTION;
        }
        break;
    }
    if (act == null) for (Map<String, Object> a : acts) {
        String t = CustomAssets.str(a, "type"), tm = CustomAssets.str(a, "timing");
        if (A_DAMAGE.equals(t) || (A_HIT.equals(t) && !"Start of".equals(tm))) { act = ClassFeatures.ON_HIT; break; }
    }
    if (act == null) for (Map<String, Object> a : acts) if (A_INIT.equals(a.get("type"))) { act = ClassFeatures.INITIATIVE; break; }
    if (act == null) for (Map<String, Object> a : acts) {
        String t = CustomAssets.str(a, "type");
        if ((A_CHECK.equals(t) || A_SKILL.equals(t)) && "Failure".equals(CustomAssets.str(a, "outcome"))) { act = ClassFeatures.FAILED_CHECK; break; }
    }
    f.activation = act == null || recordOnly ? ClassFeatures.PASSIVE : act;
    // Combat runs every activation through FeatureRuntime; the compiled activation only drives the sheet's text and buttons.
    // Triggers are listed so the card says when the feature fires.
    boolean hasPassive = acts.isEmpty();
    for (Map<String, Object> a : acts) {
        String t = CustomAssets.str(a, "type");
        if (A_PASSIVE.equals(t)) hasPassive = true;
        if (A_HIT.equals(t) && "Start of".equals(CustomAssets.str(a, "timing")) && act != null && !ClassFeatures.ON_HIT.equals(act)) f.beforeAttack = true;
        if (!A_PASSIVE.equals(t) && !A_ACTIVE.equals(t)) f.triggers.add(entryText(a, null, f.level));
    }
    // a feature that only fires on triggers isn't an always-on bonus on the sheet
    if (ClassFeatures.PASSIVE.equals(f.activation) && !hasPassive) recordOnly = true;
    boolean passive = ClassFeatures.PASSIVE.equals(f.activation);

    // ---- uses ----
    Map<String, Object> u = map(m.get("uses"));
    if (CustomAssets.bool(u, "limited")) {
        String pool = CustomAssets.str(u, "pool").trim();
        f.cost = Math.max(0, CustomAssets.intVal(u, "cost", 1));
        f.spendAny = CustomAssets.bool(u, "spendAny");
        f.replenish = rules(u.get("replenish"));
        if (!pool.isEmpty()) {
            f.shareWith = pool;
        } else {
            boolean rest = f.replenish.isEmpty();
            for (Rule r : f.replenish) rest |= r.onRest();
            if (rest) {
                f.uses = ClassFeatures.Amount.of(u.get("max"));
                if (f.uses == null) f.uses = ClassFeatures.Amount.fixed(1);
                f.recharge = rechargeText(f.replenish);
            } else {
                f.perTurn = true; // refills each turn / round: tracked in the text, not as a pool
            }
        }
    }

    // ---- duration ----
    Map<String, Object> d = map(m.get("duration"));
    f.durationType = CustomAssets.str(d, "type").isEmpty() ? (passive ? D_PERM : D_INSTANT) : CustomAssets.str(d, "type");
    f.duration = runtimeDuration(f.durationType);
    f.concentration = CustomAssets.bool(d, "concentration");
    if (CustomAssets.bool(d, "endsEarly")) {
        List<Map<String, Object>> ec = entries(d, "endCondition");
        f.endCondition = ec;
        List<CondItem> items = condItems(ec);
        f.endOnDamage = condHas(items, C_EVENT, V_TOOK_DAMAGE, false);
        f.endOnIncap = condHas(items, C_HAS, "Incapacitated", false);
        f.sustain = condHas(items, C_EVENT, V_ATTACKED, true);
    }

    // ---- condition ----
    List<Map<String, Object>> cond = entries(m, "condition");
    f.condition = cond;
    List<CondItem> ci = condItems(cond);
    boolean unarmored = condHas(ci, C_EQUIP, V_NO_ARMOR, false);
    for (CondItem c : ci) {
        if (c.negated) continue;
        String t = CustomAssets.str(c.e, "type");
        if (C_TYPE.equals(t) && actors(c.e).contains("Target")) f.onlyTypes.addAll(values(c.e));
    }
    if (ClassFeatures.ON_HIT.equals(f.activation)) {
        f.hitFinesseOrRanged = condHas(ci, C_EQUIP, V_FINESSE, false) || condHas(ci, C_EQUIP, V_RANGED, false);
        f.hitMeleeOnly = condHas(ci, C_ATTACK, V_MELEE_ATTACK, false);
        f.hitNeedsAdvantage = condHas(ci, C_ADV, V_HAS_ADV, false);
    }
    f.needsAttack = condHas(ci, C_ACTIONS, V_ATTACK_ACTION, false);

    // ---- effects ----
    boolean targetSet = false;
    for (Map<String, Object> e : entries(m, "effects")) {
        String type = CustomAssets.str(e, "type");
        Type spec = EFFECTS.get(type);
        if (spec == null) continue;
        List<String> vals = values(e);
        // triggered-only features, and always-on effects the sheet can't apply on its own terms (a condition beyond what's
        // worn, an Only-when, a creature other than you): Combat's FeatureRuntime runs them, the sheet doesn't
        boolean runtimeOnly = recordOnly || (passive && !sheetSafe(cond, e));
        if (runtimeOnly) {
            if (!FeatureRuntime.automated(type, vals)) f.logged.add(entryText(e, null, f.level));
            continue;
        }
        ClassFeatures.Amount amount = ClassFeatures.Amount.of(e.get("amount"));
        ClassFeatures.Dice dice = ClassFeatures.Dice.of(e.get("dice"));
        boolean selfOnly = actors(e).equals(Collections.singletonList("Self"));
        if (!targetSet && spec.has('B') && !F_ACTION.equals(type) && !F_RESOURCE.equals(type) && !(ClassFeatures.ON_HIT.equals(f.activation) && F_DAMAGE.equals(type))) {
            targetSet = true;
            applyTargeting(e, f);
        }
        boolean used = false;
        switch (type) {
            case F_DAMAGE:
                if (dice == null) break;
                if (ClassFeatures.ON_HIT.equals(f.activation)) {
                    f.hitDice = dice;
                } else {
                    f.damage = dice;
                    List<String> types = sub(e, V_DMG_TYPE);
                    if (!types.isEmpty()) f.damageType = types.get(0);
                    if (types.size() > 1) f.damageType2 = types.get(1);
                }
                used = true;
                break;
            case F_HEAL:
                if (vals.contains(V_NORMAL_HP) && dice != null) { f.heal = dice; used = true; }
                if (vals.contains(V_TEMP_HP) && dice != null) { f.tempHp = dice; used = true; }
                if (vals.contains(V_MAX_HP) && amount != null && ClassFeatures.A_LEVEL.equals(amount.kind)) { f.hpPerLevel = amount.mult; used = true; }
                break;
            case F_APPLY:
                for (String v : vals) if (!"Asset Condition".equals(v)) f.conds.add(v);
                f.conds.addAll(sub(e, "Asset Condition"));
                used = !f.conds.isEmpty();
                break;
            case F_REMOVE:
                for (String v : vals) if (!"Asset Condition".equals(v)) f.removeConds.add(v);
                f.removeConds.addAll(sub(e, "Asset Condition"));
                f.removeCost = Math.max(0, CustomAssets.intVal(e, "cost", 0));
                used = true;
                break;
            case F_AFFINITY:
                if (vals.contains(V_RESIST)) {
                    List<String> types = sub(e, V_DMG_TYPE);
                    (passive ? f.passiveResist : f.resist).addAll(types);
                    used = !types.isEmpty();
                }
                break;
            case F_ROLL:
                used = compileRoll(e, vals, amount, dice, passive, f);
                break;
            case F_AC:
                if (vals.contains(V_BASE_AC)) {
                    String ab = "DEX";
                    for (String a : abbrs(sub(e, V_BASE_AC))) if (!"DEX".equals(a)) ab = a;
                    f.unarmoredAc = ab;
                    f.unarmoredShield = CustomAssets.bool(e, "shield");
                    used = true;
                }
                if (vals.contains(V_FLAT_AC) && amount != null && !passive) { f.ac = amount.eval(null, 1); used = true; }
                break;
            case F_SPEED:
                if (vals.contains(V_WALK) && amount != null) {
                    if (!passive) f.speed = amount.eval(null, 1);
                    else if (unarmored) f.unarmoredSpeed = amount;
                    else f.passiveSpeed = amount.eval(null, 1);
                    used = true;
                }
                break;
            case F_PROF:
                for (String v : vals) {
                    switch (v) {
                        case "Light Armor": f.armorTraining.add("Light"); used = true; break;
                        case "Medium Armor": f.armorTraining.add("Medium"); used = true; break;
                        case "Heavy Armor": f.armorTraining.add("Heavy"); used = true; break;
                        case "Shields": f.armorTraining.add("Shields"); used = true; break;
                        case "Simple Weapons": f.weaponTraining.add("Simple"); used = true; break;
                        case "Martial Weapons": f.weaponTraining.add("Martial"); used = true; break;
                        case V_SKILL_PROF: f.skills.addAll(sub(e, V_SKILL_PROF)); used = true; break;
                        case V_TOOL: f.tools.addAll(sub(e, V_TOOL)); used = true; break;
                        case V_SAVE_PROF: f.saves.addAll(abbrs(sub(e, V_SAVE_PROF))); used = true; break;
                        case V_MASTERY: if (amount != null) { f.weaponMastery = amount; used = true; } break;
                        default:
                    }
                }
                break;
            case F_SENSE:
                if (vals.contains(V_DARKVISION) && amount != null) { f.darkvision = Math.max(0, amount.eval(null, 1)); used = true; }
                break;
            case F_LANGUAGE:
                f.languages.addAll(vals);
                used = !vals.isEmpty();
                break;
            case F_RESOURCE: {
                Map<String, Object> extra = map(e.get("extra"));
                List<String> res = CustomAssets.list(extra, V_TARGET_RES);
                if (res.contains(V_CUSTOM_RES) && !sub(e, V_CUSTOM_RES).isEmpty()) f.restorePool = sub(e, V_CUSTOM_RES).get(0);
                if (vals.contains(V_TO_SLOT)) { f.restore = ClassFeatures.RS_CREATE; used = true; }
                else if (vals.contains(V_FROM_SLOT)) { f.restore = ClassFeatures.RS_CONVERT; used = true; }
                else if (vals.contains(V_RESTORE)) {
                    if (res.contains(V_CUSTOM_RES) && !sub(e, V_CUSTOM_RES).isEmpty()) {
                        f.restore = ClassFeatures.RS_POOL;
                        f.restorePool = sub(e, V_CUSTOM_RES).get(0);
                        used = true;
                    } else if (res.contains(V_PACT)) { f.restore = ClassFeatures.RS_PACT; used = true; }
                    else if (res.contains(V_SLOTS)) { f.restore = ClassFeatures.RS_SLOTS; used = true; }
                }
                break;
            }
            case F_ACTION:
                for (String v : vals) {
                    switch (v) {
                        case V_EXTRA_ATTACK: if (amount != null) { f.attacks = amount; used = true; } break;
                        case V_EXTRA_ACTION: f.extraAction = true; used = true; break;
                        case V_ATTACK_ACTION: f.strikes = amount == null ? 1 : Math.max(0, amount.eval(null, 1)); used = true; break;
                        case "Dash": case "Disengage": case "Dodge": case "Hide":
                            (passive ? f.bonusActions : f.actions).add(v);
                            used = true;
                            break;
                        default:
                    }
                }
                break;
            case F_SHAPE:
                f.shape = true;
                used = true;
                break;
            case F_SPELL:
                if (vals.contains(V_CANTRIPS) && amount != null) { f.extraCantrips = Math.max(0, amount.eval(null, 1)); used = true; }
                break;
            case F_WEAPON:
                if (vals.contains(V_DIE) && amount != null) { f.martialArts = amount; used = true; }
                break;
            case F_PREVENT:
                if (vals.contains(V_NO_SPELLS)) { f.noSpells = true; used = true; }
                break;
            default:
        }
        if (!used && !FeatureRuntime.automated(type, vals)) f.logged.add(entryText(e, null, f.level));
    }
}

// Can the sheet apply this always-on effect by itself? Only when the feature's condition is about what the character wears
// (the sheet's armor / Shield checks) and the effect has no Only-when of its own and affects only the character.
static boolean sheetSafe(List<Map<String, Object>> cond, Map<String, Object> e) {
    if (!entries(e, "when").isEmpty()) return false;
    List<String> who = actors(e);
    if (!who.isEmpty() && !who.equals(Collections.singletonList("Self"))) return false;
    for (Map<String, Object> c : cond) {
        if (c.containsKey("op")) continue;
        if (!C_EQUIP.equals(c.get("type"))) return false;
        for (String v : values(c)) {
            if (!V_NO_ARMOR.equals(v) && !V_SHIELD.equals(v) && !V_HEAVY.equals(v) && !"Light Armor".equals(v) && !"Medium Armor".equals(v)) return false;
        }
    }
    return true;
}

private static void applyTargeting(Map<String, Object> e, ClassFeatures.Feature f) {
    List<String> a = actors(e);
    Map<String, Object> w = map(e.get("who"));
    int area = a.contains("Area of Effect") ? Math.max(5, subNum(w, "Area of Effect", 30)) : 0;
    Map<String, Object> tg = map(e.get("targeting"));
    if (area > 0) {
        f.target = a.contains("Any Enemy") ? ClassFeatures.T_ENEMIES : ClassFeatures.T_ALLIES;
        f.range = area;
    } else {
        if (a.isEmpty() || a.equals(Collections.singletonList("Self"))) f.target = ClassFeatures.T_SELF;
        else if (a.contains("Self") && a.contains("Any Ally") && !a.contains("Any Enemy")) f.target = ClassFeatures.T_ALLY;
        else if (a.contains("Any Ally") && !a.contains("Any Enemy")) f.target = ClassFeatures.T_OTHER_ALLY;
        else if (a.contains("Any Enemy") && a.size() == 1) f.target = ClassFeatures.T_ENEMY;
        else f.target = ClassFeatures.T_ANY;
        f.range = Math.max(0, CustomAssets.intVal(tg, "range", 0));
    }
    if (M_SAVE.equals(CustomAssets.str(tg, "mode"))) {
        List<String> saves = abbrs(CustomAssets.list(tg, "saves"));
        f.save = saves.isEmpty() ? "" : saves.get(0);
        f.half = CustomAssets.bool(tg, "half");
    }
    String dc = CustomAssets.str(tg, "dc");
    f.dcAbility = Arrays.asList(ClassFeatures.ABILITIES).contains(dc) ? dc : "";
}

private static boolean compileRoll(Map<String, Object> e, List<String> vals, ClassFeatures.Amount amount, ClassFeatures.Dice dice,
                                   boolean passive, ClassFeatures.Feature f) {
    boolean adv = vals.contains(V_ADV);
    boolean used = false;
    if (vals.contains(V_JACK)) { f.jackOfAllTrades = true; used = true; }
    if (vals.contains(V_CRIT) && amount != null) {
        int cr = amount.eval(null, 1);
        f.critRange = cr >= 15 && cr <= 20 ? cr : 20;
        used = true;
    }
    if (vals.contains(V_DC) && amount != null && !passive) { f.dcBonus = amount.eval(null, 1); used = true; }
    if (adv && vals.contains(V_SPELL_ATTACK) && !passive) { f.advSpellAtk = true; used = true; }
    if (adv && vals.contains(V_ATTACK) && CustomAssets.bool(e, "against") && !passive) { f.advAgainst = true; used = true; }
    else if (adv && vals.contains(V_ATTACK) && abbrs(sub(e, V_ATTACK)).contains("STR") && !passive) { f.recklessAtk = true; used = true; }
    if (adv && vals.contains(V_CHECK) && vals.contains(V_SAVE) && abbrs(sub(e, V_CHECK)).equals(Collections.singletonList("STR")) && !passive) {
        f.advStr = true;
        used = true;
    } else if (adv && vals.contains(V_SAVE) && !vals.contains(V_ATTACK)) {
        List<String> abs = abbrs(sub(e, V_SAVE));
        if (abs.isEmpty()) abs = Arrays.asList(ClassFeatures.ABILITIES);
        (passive ? f.passiveAdvSaves : f.advSaves).addAll(abs);
        used = true;
    }
    if (vals.contains(V_DAMAGE) && amount != null && !passive) { f.meleeDamage = amount; used = true; }
    // a held die (Bardic Inspiration); on a failed-check feature the roll itself is the failed one
    if (dice != null && !vals.contains(V_DAMAGE) && (vals.contains(V_ATTACK) || vals.contains(V_CHECK) || vals.contains(V_SAVE))
            && (heldForFailure(e) || ClassFeatures.FAILED_CHECK.equals(f.activation))) {
        f.inspiration = dice;
        used = true;
    }
    if (vals.contains(V_SKILL) && amount != null && ClassFeatures.A_MOD.equals(amount.kind) && !adv) {
        f.skillBonusAbility = amount.ability;
        f.skillBonusSkills.addAll(sub(e, V_SKILL));
        used = true;
    }
    return used;
}

// ===============================================================
// Text
// ===============================================================
static String listText(Map<?, ?> e, List<String> vals) {
    List<String> out = new ArrayList<>();
    for (String v : vals) {
        List<String> s = sub(e, v);
        Object nums = e.get("subNums"), cmps = e.get("subCmps");
        String extra = "";
        if (!s.isEmpty()) extra = ": " + String.join(", ", s);
        if (nums instanceof Map && ((Map<?, ?>) nums).containsKey(v)) {
            String c = cmps instanceof Map && ((Map<?, ?>) cmps).containsKey(v) ? CustomAssets.str((Map<?, ?>) cmps, v) + " " : "";
            extra += " " + c + CustomAssets.intVal((Map<?, ?>) nums, v, 0);
        }
        out.add(v + extra);
    }
    return String.join(", ", out);
}

static String whoText(Map<?, ?> e) {
    Map<String, Object> w = map(e.get("who"));
    List<String> a = values(w);
    if (a.isEmpty()) return "";
    List<String> parts = new ArrayList<>();
    for (String s : a) {
        if ("Area of Effect".equals(s)) parts.add(subNum(w, s, 0) + " ft. area");
        else if ("Marked Creature".equals(s)) parts.add("creature with mark " + subNum(w, s, 0));
        else if ("Any Creature".equals(s) && !sub(w, s).isEmpty()) parts.add(String.join(" / ", sub(w, s)));
        else parts.add(s.toLowerCase().replace("any ", "any ").replace("self", "you"));
    }
    return String.join(" or ", parts);
}

static String amountText(Map<?, ?> e, Map<?, ?> rec, int lv) {
    ClassFeatures.Dice d = ClassFeatures.Dice.of(e.get("dice"));
    if (d != null) return d.text(rec, lv);
    ClassFeatures.Amount a = ClassFeatures.Amount.of(e.get("amount"));
    if (a != null) return rec != null ? String.valueOf(a.eval(rec, lv)) : a.text();
    if (e.containsKey("number")) return String.valueOf(CustomAssets.intVal(e, "number", 0));
    return "";
}

// One line for an activation / condition / effect entry
static String entryText(Map<?, ?> raw, Map<?, ?> rec, int lv) {
    Map<String, Object> e = tidy(raw);
    String type = CustomAssets.str(e, "type");
    StringBuilder sb = new StringBuilder(type);
    if (C_PRECEDED.equals(type)) {
        List<Map<String, Object>> prior = entries(e, "prior"), unless = entries(e, "interruptedBy");
        sb.append(" [").append(prior.isEmpty() ? "nothing set" : conditionText(prior)).append("]");
        if (!unless.isEmpty()) sb.append(" unless interrupted by [").append(conditionText(unless)).append("]");
        return sb.toString();
    }
    List<String> vals = values(e);
    Map<String, Object> extra = map(e.get("extra"));
    for (Map.Entry<String, Object> en : extra.entrySet()) {
        List<String> l = CustomAssets.list(extra, en.getKey());
        if (!l.isEmpty()) sb.append(" [").append(en.getKey()).append(": ").append(listText(e, l)).append("]");
    }
    if (!vals.isEmpty()) sb.append(": ").append(listText(e, vals));
    String eco = CustomAssets.str(e, "economy");
    if (!eco.isEmpty()) sb.append(" (").append(eco).append(")");
    String timing = CustomAssets.str(e, "timing");
    if (!timing.isEmpty()) sb.append(" · ").append(timing.toLowerCase()).append(" it");
    String cmp = CustomAssets.str(e, "cmp");
    if (!cmp.isEmpty() || e.containsKey("number")) {
        if (!cmp.isEmpty()) sb.append(" ").append(cmp);
        if (e.containsKey("number")) sb.append(" ").append(CustomAssets.intVal(e, "number", 0)).append(CustomAssets.bool(e, "percent") ? "%" : "");
    }
    String amt = e.containsKey("dice") || e.containsKey("amount") ? amountText(e, rec, lv) : "";
    if (!amt.isEmpty()) sb.append(" · ").append(amt);
    if (F_ROLL.equals(type) && !amt.isEmpty()) {
        if (heldForFailure(e)) sb.append(" · ").append(AP_FAIL.toLowerCase());
        else if (e.containsKey("applies")) sb.append(" · ").append(AP_ROLL.toLowerCase());
    }
    String w = whoText(e);
    if (!w.isEmpty()) sb.append(" · ").append(w);
    Map<String, Object> tg = map(e.get("targeting"));
    String mode = CustomAssets.str(tg, "mode");
    if (M_SAVE.equals(mode)) {
        List<String> s = abbrs(CustomAssets.list(tg, "saves"));
        sb.append(" · ").append(s.isEmpty() ? "any" : String.join("/", s)).append(" save").append(CustomAssets.bool(tg, "half") ? " (half on success)" : "");
    } else if (M_ATTACK.equals(mode)) sb.append(" · attack roll");
    int range = CustomAssets.intVal(tg, "range", 0), max = CustomAssets.intVal(tg, "max", 0);
    if (range > 0) sb.append(" · ").append(range).append(" ft.");
    if (max > 1) sb.append(" · up to ").append(max).append(" targets");
    if (CustomAssets.bool(tg, "split")) sb.append(" · divided among them");
    String rs = CustomAssets.str(e, "resolve");
    if (RS_SUCCESS.equals(rs)) sb.append(" · if the roll succeeds");
    if (RS_FAILURE.equals(rs)) sb.append(" · if the roll fails");
    String dur = CustomAssets.str(e, "duration");
    if (!dur.isEmpty() && !D_SAME.equals(dur) && !D_INSTANT.equals(dur)) sb.append(" · ").append(dur.toLowerCase());
    String outcome = CustomAssets.str(e, "outcome");
    if (!outcome.isEmpty() && !OUTCOMES[0].equals(outcome)) sb.append(" · on a ").append(outcome.toLowerCase());
    if (CustomAssets.bool(e, "against")) sb.append(" · rolls made against it");
    if (CustomAssets.bool(e, "next")) sb.append(" · the next roll only");
    if (CustomAssets.intVal(e, "cost", 0) > 0) sb.append(" · costs ").append(CustomAssets.intVal(e, "cost", 0));
    return sb.toString();
}

// "Self Has Condition: Incapacitated OR NOT ( ... )"
static String conditionText(List<Map<String, Object>> list) {
    List<String> out = new ArrayList<>();
    String prev = null;
    for (Map<String, Object> m : list) {
        String piece = m.containsKey("op") ? String.valueOf(m.get("op")) : condText(m);
        // two conditions in a row read as AND
        if (prev != null && !m.containsKey("op") && !"op".equals(prev)) out.add("AND");
        out.add(piece);
        prev = m.containsKey("op") ? ("(".equals(m.get("op")) || "NOT".equals(m.get("op")) || "AND".equals(m.get("op")) || "OR".equals(m.get("op")) ? "op" : "item") : "item";
    }
    return String.join(" ", out);
}

// "you — Equipped / Wielding: No Armor (Unarmored)"
static String condText(Map<?, ?> e) {
    String w = whoText(e);
    Map<String, Object> copy = map(e);
    copy.remove("who");
    return (w.isEmpty() ? "" : w + " — ") + entryText(copy, null, 1);
}

// Problems with a condition's brackets (null = fine)
static String conditionProblem(List<Map<String, Object>> list) {
    int depth = 0;
    for (Map<String, Object> m : list) {
        if (C_PRECEDED.equals(m.get("type"))) {
            String p = conditionProblem(entries(m, "prior")), u = conditionProblem(entries(m, "interruptedBy"));
            if (p != null) return "Prior Condition: " + p;
            if (u != null) return "Unless Interrupted By: " + u;
        }
        if ("(".equals(m.get("op"))) depth++;
        if (")".equals(m.get("op")) && --depth < 0) return "A \")\" has no matching \"(\".";
    }
    return depth > 0 ? "A \"(\" is never closed." : null;
}

static String usesText(Map<?, ?> m, Map<?, ?> rec, int lv) {
    Map<String, Object> u = map(m.get("uses"));
    if (!CustomAssets.bool(u, "limited")) return "";
    String pool = CustomAssets.str(u, "pool");
    int cost = CustomAssets.intVal(u, "cost", 1);
    if (!pool.isEmpty()) return CustomAssets.bool(u, "spendAny") ? "Spends any amount of " + pool : "Costs " + cost + " of " + pool;
    ClassFeatures.Amount max = ClassFeatures.Amount.of(u.get("max"));
    String n = max == null ? "1" : rec != null ? String.valueOf(max.eval(rec, lv)) : max.text();
    List<String> rs = new ArrayList<>();
    for (Rule r : rules(u.get("replenish"))) rs.add(ruleText(r, rec, lv));
    return "Uses: " + n + (cost != 1 ? " · costs " + cost : "") + (CustomAssets.bool(u, "spendAny") ? " · spend any amount" : "")
            + (rs.isEmpty() ? "" : " · " + String.join("; ", rs));
}
}
