import java.util.*;
import java.util.List;

// Class features as modular building blocks. Every class and subclass (the official ones in classes.json and homebrew
// ones from the Asset Library) is a list of these, edited in FeatureEditor; no class is defined in code.
//
// A feature is plain JSON (the class / subclass asset's "features" list). Only "name" and "description" are free text.
//   kind = "Feature"          : the schema in FeatureSchema (uses, duration, activations, magical, condition, effects) + choice
//   kind = "ASI / Feat"         : an Ability Score Improvement or feat at this level; epic: an Epic Boon (level 19)
//   kind = "Magic List Unlock"  : list (a Lists asset), listMode (LIST_MODES), spellLevel (Arcanum: the one spell level),
//                                 freeCasts: Amount (casts per Long Rest without a slot, e.g. Favored Enemy), upTo (highest spell
//                                 level it offers; -1 = any the class can cast, 0 = cantrips only). The class editor keeps these in
//                                 the class's / subclass's "spellLists" table (Magic tab); older ones in "features" still work.
//   kind = "Subclass Choice"    : the class level its subclass is chosen at (the class asset's "subclasses" tab)
//   choice  : {kind (CHOICE_KINDS), count: Amount, options[] (optional subset of the kind's list),
//              items[] (kind "Options": each option is itself a feature; the picked ones apply their parts)}
//   Amount  : {kind (AMOUNTS), value, ability, mult, table[20]}
//   Dice    : {count: Amount, die: Amount, ability ("" / STR..CHA), addLevel, addHalfLevel, addPb, bonus}
// parse() compiles a Feature's schema into the Feature fields below (FeatureSchema.compile); JSON in the older parts format
// (activation / effect / economy / onHit / passive, read by parseLegacy) is upgraded first. Class Resources (the asset's
// "resources") are read by resource() and join a character's features as pool owners (kind K_RESOURCE).
//
// Saved on the character record (CharacterStorage.carryOverProgression keeps both on wizard edits):
//   featureUses    : {"Barbarian:Rages": 1}           uses SPENT per pool (pool key = class + ":" + owning feature / resource)
//   featureChoices : {"Rogue:Expertise": [skills]}    picks made on the sheet (Expertise, Fighting Style, Metamagic...)
//   featureRolls   : {"Wizard:Portent Dice": [17, 4]} numbers left in Stored Rolls pools (rolled on the rests that refill them)
// Combat copies the uses left when a token is placed and at Start Combat (Tok.featureUses) and never writes back.
class ClassFeatures {

// ---- what an ability is (the Levels tab's "Add ability" menu) ----
static final String K_FEATURE = "Feature", K_ASI = "ASI / Feat", K_LIST = "Magic List Unlock", K_SUBCLASS = "Subclass Choice";
static final String[] KINDS = {K_FEATURE, K_ASI, K_LIST, K_SUBCLASS};
// Class Resources (not an ability kind: the class editor's Resources tab). They join a character's features as pool owners.
static final String K_RESOURCE = "Resource", R_VALUE = "Value", R_DICE = "Dice", R_ROLLS = "Stored Rolls";
// Stored Rolls: dice rolled whenever it replenishes, kept as numbers (featureRolls) that features use instead of a d20 (Portent)
static final String[] RESOURCE_TYPES = {R_VALUE, R_DICE, R_ROLLS};
static final String L_CHOOSE = "Spells it can choose from", L_ALWAYS = "Always prepared", L_ARCANUM = "One spell of a set level, once per Long Rest";
static final String[] LIST_MODES = {L_CHOOSE, L_ALWAYS, L_ARCANUM};
// ---- activation ----
static final String PASSIVE = "Passive", ACTION = "Action", MAGIC = "Magic action", BONUS = "Bonus Action", REACTION = "Reaction",
        FREE = "No action (on your turn)", ON_HIT = "When you hit (once per turn)", INITIATIVE = "When you roll Initiative",
        FAILED_CHECK = "When you fail an ability check", REST = "Outside combat";
static final String[] ACTIVATIONS = {PASSIVE, ACTION, MAGIC, BONUS, REACTION, FREE, ON_HIT, INITIATIVE, FAILED_CHECK, REST};

// ---- amounts ----
static final String A_NONE = "None", A_FIXED = "Fixed number", A_PB = "Proficiency Bonus", A_MOD = "Ability modifier (min 1)",
        A_LEVEL = "Class level", A_HALF = "Half class level (round up)", A_TABLE = "By class level",
        A_SPEED = "Speed", A_HALF_SPEED = "Half Speed", A_SLOT = "Spell slot level", A_SCORE = "Ability score";
static final String[] AMOUNTS = {A_FIXED, A_PB, A_MOD, A_LEVEL, A_HALF, A_TABLE, A_SPEED, A_HALF_SPEED, A_SLOT, A_SCORE};
// Combat context for amounts that depend on the moment (FeatureRuntime sets them while it resolves a feature)
static int ctxSpeed = -1, ctxSlot;

// ---- recharge ----
static final String R_LONG = "Long Rest", R_SHORT = "Short or Long Rest", R_SHORT_ONE = "Long Rest (one back on a Short Rest)";
static final String[] RECHARGES = {R_LONG, R_SHORT, R_SHORT_ONE};

// ---- targets ----
static final String T_SELF = "Self", T_ALLY = "One ally or yourself", T_OTHER_ALLY = "One other ally", T_ENEMY = "One enemy",
        T_ANY = "One creature", T_ALLIES = "Allies in range", T_ENEMIES = "Enemies in range";
static final String[] TARGETS = {T_SELF, T_ALLY, T_OTHER_ALLY, T_ENEMY, T_ANY, T_ALLIES, T_ENEMIES};

// ---- durations ----
static final String D_NONE = "Instant", D_TURN = "Until the end of this turn", D_START = "Until the start of your next turn",
        D_END_NEXT = "Until the end of your next turn", D_MINUTE = "1 minute", D_10MIN = "10 minutes", D_HOUR = "1 hour";
static final String[] DURATIONS = {D_NONE, D_TURN, D_START, D_END_NEXT, D_MINUTE, D_10MIN, D_HOUR};

// ---- immediate effects on resources ----
static final String RS_NONE = "None", RS_POOL = "Refill another feature's uses", RS_PACT = "Regain half your Pact Magic slots",
        RS_SLOTS = "Recover spell slots (total levels up to half class level)", RS_CREATE = "Spend uses to create a spell slot",
        RS_CONVERT = "Expend a spell slot to gain uses";
static final String[] RESTORES = {RS_NONE, RS_POOL, RS_PACT, RS_SLOTS, RS_CREATE, RS_CONVERT};

static final String[] ACTION_GRANTS = {"Dash", "Disengage", "Dodge", "Hide"};
static final String[] ABILITIES = {"STR", "DEX", "CON", "INT", "WIS", "CHA"};
static final String[] DICE_ABILITIES = {"", "STR", "DEX", "CON", "INT", "WIS", "CHA"};
static final int[] DIE_SIZES = {4, 6, 8, 10, 12, 20};

// ---- choices made on the sheet ----
static final String C_NONE = "None", C_EXPERTISE = "Expertise", C_SKILL = "Skill proficiency", C_LANGUAGE = "Language",
        C_STYLE = "Fighting Style", C_METAMAGIC = "Metamagic", C_INVOCATION = "Eldritch Invocation",
        C_DIVINE_ORDER = "Divine Order", C_PRIMAL_ORDER = "Primal Order", C_FORM = "Creature form",
        C_OPTIONS = "Options (defined on this feature)", C_TOOL = "Tool proficiency";
// Divine Order / Primal Order are older names: they now read as Options (the official classes define their items)
static final String[] CHOICE_KINDS = {C_NONE, C_OPTIONS, C_EXPERTISE, C_SKILL, C_TOOL, C_LANGUAGE, C_STYLE, C_METAMAGIC, C_INVOCATION, C_FORM};

static final String[] FIGHTING_STYLES = {"Archery", "Blind Fighting", "Defense", "Dueling", "Great Weapon Fighting", "Interception",
        "Protection", "Thrown Weapon Fighting", "Two-Weapon Fighting", "Unarmed Fighting", "Blessed Warrior", "Druidic Warrior"};
static final Map<String, Integer> METAMAGIC = new LinkedHashMap<>();
static {
    METAMAGIC.put("Careful Spell", 1);
    METAMAGIC.put("Distant Spell", 1);
    METAMAGIC.put("Empowered Spell", 1);
    METAMAGIC.put("Extended Spell", 1);
    METAMAGIC.put("Heightened Spell", 2);
    METAMAGIC.put("Quickened Spell", 2);
    METAMAGIC.put("Seeking Spell", 1);
    METAMAGIC.put("Subtle Spell", 1);
    METAMAGIC.put("Transmuted Spell", 1);
    METAMAGIC.put("Twinned Spell", 1);
}
static final String[] INVOCATIONS = {"Agonizing Blast", "Armor of Shadows", "Devil's Sight", "Eldritch Mind", "Eldritch Spear",
        "Fiendish Vigor", "Lessons of the First Ones", "Mask of Many Faces", "Misty Visions", "Otherworldly Leap",
        "Pact of the Blade", "Pact of the Chain", "Pact of the Tome", "Repelling Blast"};

// Rules text for each option a choice offers (shown when a pick is clicked)
static final Map<String, String> OPTION_INFO = new LinkedHashMap<>();
static {
    OPTION_INFO.put("Archery", "+2 bonus to attack rolls you make with Ranged weapons (applied to your attacks).");
    OPTION_INFO.put("Blind Fighting", "You have Blindsight with a range of 10 feet.");
    OPTION_INFO.put("Defense", "While you're wearing Light, Medium or Heavy armor, you gain a +1 bonus to Armor Class (applied to your AC).");
    OPTION_INFO.put("Dueling", "When you're holding a Melee weapon in one hand and no other weapons, you gain a +2 bonus to damage rolls with that weapon (applied to your attacks).");
    OPTION_INFO.put("Great Weapon Fighting", "When you roll damage for a melee attack with a weapon you hold with two hands, treat any 1 or 2 on a damage die as a 3 (applied to your attacks).");
    OPTION_INFO.put("Interception", "When a creature you can see hits another creature within 5 feet of you with an attack roll, you can take a Reaction to reduce the damage by 1d10 + your Proficiency Bonus. You must be holding a Shield or a Simple or Martial weapon.");
    OPTION_INFO.put("Protection", "When a creature you can see attacks a target other than you within 5 feet of you, you can take a Reaction to impose Disadvantage on that attack roll and all others against the target until the start of your next turn. You must be holding a Shield.");
    OPTION_INFO.put("Thrown Weapon Fighting", "When you hit with a ranged attack roll using a weapon that has the Thrown property, you gain a +2 bonus to the damage roll.");
    OPTION_INFO.put("Two-Weapon Fighting", "When you make an extra attack as a result of using a weapon that has the Light property, you can add your ability modifier to the damage of that attack (applied to your attacks).");
    OPTION_INFO.put("Unarmed Fighting", "Your Unarmed Strikes deal 1d6 + Strength modifier Bludgeoning damage (1d8 if you aren't holding any weapons or a Shield). At the start of each of your turns, you can deal 1d4 Bludgeoning damage to one creature Grappled by you.");
    OPTION_INFO.put("Blessed Warrior", "Paladin only. You learn two Cleric cantrips of your choice; they count as Paladin spells for you, using Charisma.");
    OPTION_INFO.put("Druidic Warrior", "Ranger only. You learn two Druid cantrips of your choice; they count as Ranger spells for you, using Wisdom.");
    OPTION_INFO.put("Careful Spell", "1 Sorcery Point. When you cast a spell that forces other creatures to make a saving throw, choose up to your Charisma modifier of them: they automatically succeed and take no damage if they'd normally take half on a success.");
    OPTION_INFO.put("Distant Spell", "1 Sorcery Point. Double a spell's range of 5 feet or more, or make a Touch spell's range 30 feet.");
    OPTION_INFO.put("Empowered Spell", "1 Sorcery Point. When you roll damage for a spell, reroll up to your Charisma modifier of the damage dice and use the new rolls.");
    OPTION_INFO.put("Extended Spell", "1 Sorcery Point. Double a spell's duration of 1 minute or longer (to a maximum of 24 hours), and you have Advantage on Concentration saves for it.");
    OPTION_INFO.put("Heightened Spell", "2 Sorcery Points. One target of your spell has Disadvantage on saves against it.");
    OPTION_INFO.put("Quickened Spell", "2 Sorcery Points. Change a spell's casting time from an action to a Bonus Action (not if you've already cast a level 1+ spell this turn).");
    OPTION_INFO.put("Seeking Spell", "1 Sorcery Point. If you miss with a spell attack roll, reroll the d20 and use the new roll.");
    OPTION_INFO.put("Subtle Spell", "1 Sorcery Point. Cast a spell without Verbal, Somatic or Material components (except costly ones).");
    OPTION_INFO.put("Transmuted Spell", "1 Sorcery Point. Change a spell's damage type (Acid, Cold, Fire, Lightning, Poison or Thunder) to another of those types.");
    OPTION_INFO.put("Twinned Spell", "1 Sorcery Point. A spell that can be cast with a higher slot to target one more creature counts as one level higher for that.");
    OPTION_INFO.put("Agonizing Blast", "Add your Charisma modifier to the damage of a Warlock damage cantrip you choose (usually Eldritch Blast).");
    OPTION_INFO.put("Armor of Shadows", "You can cast Mage Armor on yourself without expending a spell slot.");
    OPTION_INFO.put("Devil's Sight", "You can see normally in Dim Light and Darkness, both magical and nonmagical, within 120 feet.");
    OPTION_INFO.put("Eldritch Mind", "You have Advantage on Constitution saving throws to maintain Concentration.");
    OPTION_INFO.put("Eldritch Spear", "A Warlock damage cantrip with a range of 10+ feet you choose gains range equal to 30 × your Warlock level.");
    OPTION_INFO.put("Fiendish Vigor", "You can cast False Life on yourself without a slot, getting the maximum Temporary Hit Points.");
    OPTION_INFO.put("Lessons of the First Ones", "You gain one Origin feat of your choice.");
    OPTION_INFO.put("Mask of Many Faces", "You can cast Disguise Self without expending a spell slot.");
    OPTION_INFO.put("Misty Visions", "You can cast Silent Image without expending a spell slot.");
    OPTION_INFO.put("Otherworldly Leap", "You can cast Jump on yourself without expending a spell slot.");
    OPTION_INFO.put("Pact of the Blade", "As a Bonus Action, conjure a pact weapon or bond with a magic weapon; you can use Charisma for its attack and damage rolls and deal Necrotic, Psychic or Radiant damage.");
    OPTION_INFO.put("Pact of the Chain", "You learn Find Familiar and can cast it as a Magic action without a slot; your familiar can take special forms.");
    OPTION_INFO.put("Pact of the Tome", "A Book of Shadows holds three cantrips and two level 1 Ritual spells of your choice, always prepared.");
    OPTION_INFO.put("Repelling Blast", "When you hit a Large or smaller creature with a Warlock damage cantrip you choose, you can push it up to 10 feet straight away.");
}

// Options a choice kind offers (before the feature narrows them down)
static List<String> optionsFor(String kind, Map<?, ?> rec) {
    switch (kind) {
        case C_EXPERTISE: {
            if (rec == null) return Arrays.asList(GameData.ALL_SKILLS);
            return new ArrayList<>(CharacterStorage.recSkillProficiencies(rec));
        }
        case C_SKILL: return Arrays.asList(GameData.ALL_SKILLS);
        case C_TOOL: return GameData.allTools();
        case C_LANGUAGE: return new ArrayList<>(GameData.LANGUAGE_INFO.keySet());
        case C_STYLE: return Arrays.asList(FIGHTING_STYLES);
        case C_METAMAGIC: return new ArrayList<>(METAMAGIC.keySet());
        case C_INVOCATION: return Arrays.asList(INVOCATIONS);
        case C_FORM: { // every NPC (built-in beasts + homebrew); ClassFeatures.choiceOptions narrows it by type, CR and Fly Speed
            List<String> out = new ArrayList<>();
            for (Map<String, Object> n : CustomAssets.placeableNpcs()) if (!out.contains(CustomAssets.str(n, "name"))) out.add(CustomAssets.str(n, "name"));
            return out;
        }
        default: return Collections.emptyList();
    }
}

// Every option a kind could ever offer (the editor's "limit to" list)
static List<String> allOptionsFor(String kind) {
    return optionsFor(kind, null);
}

// Rules text for one option of a feature's choice (Options items describe themselves)
static String optionInfo(Feature f, String option) {
    if (C_OPTIONS.equals(f.choiceKind)) {
        for (Feature it : optionItems(f)) {
            if (!it.name.equalsIgnoreCase(option)) continue;
            List<String> mech = mechanics(it, null, f.level, null, "");
            return (it.description.isEmpty() ? it.name + "." : it.description) + (mech.isEmpty() ? "" : "\n\n" + String.join("\n", mech));
        }
        return option + ".";
    }
    return optionInfo(f.choiceKind, option);
}

static String optionInfo(String kind, String option) {
    if (C_EXPERTISE.equals(kind)) return "Expertise in " + option + ": your Proficiency Bonus is doubled for checks with it. "
            + GameData.SKILL_INFO.getOrDefault(option, "");
    if (C_SKILL.equals(kind)) return "Proficiency in " + option + ". " + GameData.SKILL_INFO.getOrDefault(option, "");
    if (C_LANGUAGE.equals(kind)) return GameData.LANGUAGE_INFO.getOrDefault(option, "A language you know.");
    if (C_TOOL.equals(kind)) return "Proficiency with " + option + ": add your Proficiency Bonus to ability checks you make with it. " + GameData.toolInfo(option);
    if (C_FORM.equals(kind)) {
        Map<String, Object> n = formNpc(option);
        return n == null ? "A creature form." : CustomAssets.npcStatText(n);
    }
    return OPTION_INFO.getOrDefault(option, option + ".");
}

// The NPC a form name refers to: a homebrew NPC of that name first, then a built-in beast
static Map<String, Object> formNpc(String name) {
    for (Map<String, Object> n : CustomAssets.placeableNpcs()) if (CustomAssets.str(n, "name").equalsIgnoreCase(name)) return n;
    return null;
}

// Does creature `n` fit a feature's form limits at this class level (creature types, max CR, Fly Speed)?
static boolean formAllowed(Feature f, Map<?, ?> n, int clsLevel) {
    if (n == null) return false;
    String type = CustomAssets.str(n, "creatureType").replaceAll("\\s*\\(.*\\)", ""); // "Beast (Dinosaur)" counts as a Beast
    if (!f.formTypes.isEmpty() && !f.formTypes.contains(type)) return false;
    if (f.maxCr != null) {
        int idx = Math.max(0, Math.min(CustomAssets.CHALLENGE_RATINGS.length - 1, f.maxCr.eval(null, clsLevel)));
        if (BeastData.crValue(CustomAssets.str(n, "cr")) > BeastData.crValue(CustomAssets.CHALLENGE_RATINGS[idx]) + 1e-9) return false;
    }
    return !BeastData.flies(n) || clsLevel >= f.flyFrom;
}

static String maxCrText(Feature f, int clsLevel) {
    if (f.maxCr == null) return "any";
    int idx = Math.max(0, Math.min(CustomAssets.CHALLENGE_RATINGS.length - 1, f.maxCr.eval(null, clsLevel)));
    return CustomAssets.CHALLENGE_RATINGS[idx];
}

// ===============================================================
// Amount: a number that may scale with the character
// ===============================================================
static final class Amount {
    String kind = A_FIXED, ability = "CHA";
    int value, mult = 1;
    int[] table = new int[20];

    static Amount fixed(int v) {
        Amount a = new Amount();
        a.value = v;
        return a;
    }

    static Amount of(Object o) {
        Amount a = new Amount();
        if (o instanceof Number) {
            a.value = ((Number) o).intValue();
            return a;
        }
        if (!(o instanceof Map)) return null;
        Map<?, ?> m = (Map<?, ?>) o;
        String k = CustomAssets.str(m, "kind");
        if (A_NONE.equals(k)) return null;
        a.kind = Arrays.asList(AMOUNTS).contains(k) ? k : A_FIXED;
        a.value = CustomAssets.intVal(m, "value", 0);
        a.mult = Math.max(1, CustomAssets.intVal(m, "mult", 1));
        String ab = CustomAssets.str(m, "ability");
        if (Arrays.asList(ABILITIES).contains(ab)) a.ability = ab;
        Object t = m.get("table");
        if (t instanceof List) {
            List<?> l = (List<?>) t;
            int last = 0;
            for (int i = 0; i < 20; i++) {
                if (i < l.size() && l.get(i) instanceof Number) last = ((Number) l.get(i)).intValue();
                a.table[i] = last;
            }
        }
        return a;
    }

    Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind);
        switch (kind) {
            case A_MOD: m.put("ability", ability); if (mult > 1) m.put("mult", mult); break;
            case A_SCORE: m.put("ability", ability); break;
            case A_PB: case A_HALF: if (mult > 1) m.put("mult", mult); break;
            case A_LEVEL: case A_SPEED: m.put("mult", mult); break;
            case A_SLOT: m.put("mult", mult); m.put("value", value); break;
            case A_TABLE: {
                List<Object> l = new ArrayList<>();
                for (int v : table) l.add(v);
                m.put("table", l);
                break;
            }
            case A_FIXED: m.put("value", value); break;
            default:
        }
        return m;
    }

    int eval(Map<?, ?> rec, int clsLevel) {
        int lv = Math.max(1, Math.min(20, clsLevel));
        switch (kind) {
            case A_PB: return GameData.proficiencyBonus(rec == null ? lv : CharacterStorage.recLevel(rec)) * Math.max(1, mult);
            case A_MOD: {
                int mod = rec == null ? 0 : GameData.abilityModifier(CharacterStorage.recStatsMap(rec).getOrDefault(ability, 10));
                return Math.max(1, mod) * Math.max(1, mult);
            }
            case A_LEVEL: return lv * mult;
            case A_HALF: return (lv + 1) / 2 * Math.max(1, mult);
            case A_TABLE: return table[lv - 1];
            case A_SCORE: return rec == null ? 10 : CharacterStorage.recStatsMap(rec).getOrDefault(ability, 10);
            case A_SPEED: case A_HALF_SPEED: {
                int sp = ctxSpeed >= 0 ? ctxSpeed : rec == null ? 30 : speedOf(rec);
                return A_HALF_SPEED.equals(kind) ? sp / 2 : sp * Math.max(1, mult);
            }
            case A_SLOT: return Math.max(0, ctxSlot) * Math.max(1, mult) + value;
            default: return value;
        }
    }

    // "2", "Proficiency Bonus", "CHA modifier (min 1)", "5 × class level", "2 / 3 / 4 by class level"
    String text() {
        switch (kind) {
            case A_PB: return (mult > 1 ? mult + " × " : "") + "Proficiency Bonus";
            case A_MOD: return (mult > 1 ? mult + " × " : "") + ability + " modifier (min 1)";
            case A_LEVEL: return mult > 1 ? mult + " × class level" : "class level";
            case A_HALF: return (mult > 1 ? mult + " × " : "") + "half class level (round up)";
            case A_SCORE: return ability + " score";
            case A_SPEED: return mult > 1 ? mult + " × your Speed" : "your Speed";
            case A_HALF_SPEED: return "half your Speed";
            case A_SLOT: return (value != 0 ? value + " + " : "") + (mult > 1 ? mult + " × " : "") + "the spell slot's level";
            case A_TABLE: {
                StringBuilder sb = new StringBuilder();
                int prev = Integer.MIN_VALUE;
                for (int i = 0; i < 20; i++) {
                    if (table[i] == prev) continue;
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(table[i]).append(i == 0 ? "" : " at " + (i + 1));
                    prev = table[i];
                }
                return sb + " (by class level)";
            }
            default: return String.valueOf(value);
        }
    }
}

// Walking Speed on the sheet, with always-on Speed features
static int speedOf(Map<?, ?> rec) {
    Integer sp = CharacterStorage.recInt(rec, "speed");
    return (sp != null ? Math.max(0, sp) : 30) + speedBonus(rec);
}

static Amount table(int... perLevel) {
    Amount a = new Amount();
    a.kind = A_TABLE;
    int last = 0;
    for (int i = 0; i < 20; i++) {
        if (i < perLevel.length) last = perLevel[i];
        a.table[i] = last;
    }
    return a;
}

// Table from breakpoints: steps(2, 3, 3, 4) = 2 from level 1, 3 from level 3, 4 from level 4 (pairs: value, from-level)
static Amount steps(int... pairs) {
    int[] t = new int[20];
    for (int i = 0; i + 1 < pairs.length; i += 2) {
        for (int lv = Math.max(1, pairs[i + 1]); lv <= 20; lv++) t[lv - 1] = pairs[i];
    }
    return table(t);
}

static Amount kind(String kind) {
    Amount a = new Amount();
    a.kind = kind;
    return a;
}

static Amount mod(String ability) {
    Amount a = kind(A_MOD);
    a.ability = ability;
    return a;
}

static Amount levelTimes(int mult) {
    Amount a = kind(A_LEVEL);
    a.mult = mult;
    return a;
}

// ===============================================================
// Dice: NdM + ability modifier + class level + flat bonus
// ===============================================================
static class Dice {
    Amount count = Amount.fixed(1), die = Amount.fixed(6);
    String ability = "";
    boolean addLevel, addHalfLevel; // + class level, or + half class level (round down)
    int levelMult = 1;              // the class level added that many times (Arcane Ward: 2 × level)
    boolean addPb;                  // + Proficiency Bonus
    int bonus;

    static Dice of(Object o) {
        if (!(o instanceof Map)) return null;
        Map<?, ?> m = (Map<?, ?>) o;
        Dice d = new Dice();
        Amount c = Amount.of(m.get("count"));
        Amount s = Amount.of(m.get("die"));
        d.count = c != null ? c : Amount.fixed(0);
        d.die = s != null ? s : Amount.fixed(6);
        String ab = CustomAssets.str(m, "ability");
        d.ability = Arrays.asList(ABILITIES).contains(ab) ? ab : "";
        d.addLevel = CustomAssets.bool(m, "addLevel");
        d.addHalfLevel = CustomAssets.bool(m, "addHalfLevel");
        d.levelMult = Math.max(1, CustomAssets.intVal(m, "levelMult", 1));
        d.addPb = CustomAssets.bool(m, "addPb");
        d.bonus = CustomAssets.intVal(m, "bonus", 0);
        return d;
    }

    Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("count", count.toJson());
        m.put("die", die.toJson());
        if (!ability.isEmpty()) m.put("ability", ability);
        if (addLevel) m.put("addLevel", true);
        if (addLevel && levelMult > 1) m.put("levelMult", levelMult);
        if (addHalfLevel) m.put("addHalfLevel", true);
        if (addPb) m.put("addPb", true);
        if (bonus != 0) m.put("bonus", bonus);
        return m;
    }

    // builder helpers (built-in features)
    Dice ability(String ab) { ability = ab; return this; }
    Dice count(int n, int sides) { count = Amount.fixed(n); die = Amount.fixed(sides); return this; }
    Dice die(Amount sides) { count = Amount.fixed(1); die = sides; return this; }

    int count(Map<?, ?> rec, int lv) { return Math.max(0, count.eval(rec, lv)); }
    int sides(Map<?, ?> rec, int lv) { return Math.max(1, die.eval(rec, lv)); }

    int flat(Map<?, ?> rec, int lv) {
        int f = bonus + (addLevel ? Math.max(1, lv) * Math.max(1, levelMult) : 0) + (addHalfLevel ? Math.max(1, lv) / 2 : 0);
        if (!ability.isEmpty() && rec != null) f += GameData.abilityModifier(CharacterStorage.recStatsMap(rec).getOrDefault(ability, 10));
        if (addPb) f += GameData.proficiencyBonus(rec == null ? Math.max(1, lv) : CharacterStorage.recLevel(rec));
        return f;
    }

    // "1d10 + 3" for a character, or "1d10 + class level" in the abstract
    String text(Map<?, ?> rec, int lv) {
        if (rec == null) {
            StringBuilder sb = new StringBuilder();
            String c = A_FIXED.equals(count.kind) ? String.valueOf(count.value) : "(" + count.text() + ")";
            String s = A_FIXED.equals(die.kind) ? String.valueOf(die.value) : "(" + die.text() + ")";
            if (!(A_FIXED.equals(count.kind) && count.value == 0)) sb.append(c).append("d").append(s);
            if (!ability.isEmpty()) sb.append(sb.length() > 0 ? " + " : "").append(ability).append(" modifier");
            if (addLevel) sb.append(sb.length() > 0 ? " + " : "").append(levelMult > 1 ? levelMult + " × class level" : "class level");
            if (addHalfLevel) sb.append(sb.length() > 0 ? " + " : "").append("half class level");
            if (addPb) sb.append(sb.length() > 0 ? " + " : "").append("Proficiency Bonus");
            if (bonus != 0) sb.append(sb.length() > 0 ? (bonus > 0 ? " + " : " − ") : "").append(Math.abs(bonus));
            return sb.length() == 0 ? "0" : sb.toString();
        }
        return WeaponData.diceText(count(rec, lv), sides(rec, lv), flat(rec, lv));
    }

    int roll(Random rng, Map<?, ?> rec, int lv) {
        int total = flat(rec, lv);
        int n = count(rec, lv), s = sides(rec, lv);
        for (int i = 0; i < n; i++) total += rng.nextInt(s) + 1;
        return Math.max(0, total);
    }
}

static Dice dice(int count, int sides) {
    Dice d = new Dice();
    d.count = Amount.fixed(count);
    d.die = Amount.fixed(sides);
    return d;
}

// ===============================================================
// Feature
// ===============================================================
static final class Feature {
    Map<String, Object> json;
    String name = "", description = "", activation = PASSIVE;
    int level = 1;
    // what kind of ability it is (K_FEATURE unless it's an ASI, a spell list unlock or the subclass level)
    String kind = K_FEATURE;
    boolean epic;                       // ASI: Epic Boon
    String list = "", listMode = L_CHOOSE;
    int spellLevel = 1;                 // Arcanum: the spell level of its one spell
    int upTo = -1;                      // Choose from / Always prepared: only spells up to this level (-1 = any the class can cast, 0 = cantrips)
    Amount freeCasts;                   // list spells cast this many times per Long Rest without a slot
    // always-on extras (passive)
    Amount attacks;                     // attacks per Attack action (Extra Attack)
    int critRange = 20, hpPerLevel, passiveSpeed, darkvision, extraCantrips;
    List<String> skills = new ArrayList<>(), saves = new ArrayList<>(), tools = new ArrayList<>(), languages = new ArrayList<>(),
            passiveResist = new ArrayList<>(), skillBonusSkills = new ArrayList<>();
    String skillBonusAbility = "";
    // choice kind Options: each option is a feature of its own
    List<Feature> items = new ArrayList<>();
    // uses
    Amount uses;
    String recharge = R_LONG, shareWith = "";
    int cost = 1;
    boolean spendAny;
    // targets & rolls
    String target = T_SELF, dcAbility = "";
    int range;
    List<String> onlyTypes = new ArrayList<>();
    Dice heal, damage;
    String damageType = "", damageType2 = "", save = "";
    boolean half;
    // lasting effect
    String duration = D_NONE;
    boolean sustain, endOnDamage, endOnIncap, noSpells, advStr, recklessAtk, advAgainst, advSpellAtk;
    boolean shape;          // the target becomes one of the creature forms chosen for this feature (Wild Shape)
    List<String> conds = new ArrayList<>(), resist = new ArrayList<>(), advSaves = new ArrayList<>();
    Amount meleeDamage;
    int ac, speed, dcBonus;
    Dice inspiration, tempHp;
    // economy
    boolean extraAction, needsAttack, beforeAttack;
    List<String> actions = new ArrayList<>(), removeConds = new ArrayList<>();
    int strikes, removeCost;
    String restore = RS_NONE, restorePool = "";
    // on a hit
    Dice hitDice;
    boolean hitFinesseOrRanged, hitNeedsAdvantage, hitMeleeOnly;
    // always on
    String unarmoredAc = "";
    boolean unarmoredShield, jackOfAllTrades;
    Amount unarmoredSpeed, martialArts, weaponMastery;
    List<String> passiveAdvSaves = new ArrayList<>(), bonusActions = new ArrayList<>(), weaponTraining = new ArrayList<>(), armorTraining = new ArrayList<>();
    // choice
    String choiceKind = C_NONE;
    Amount choiceCount;
    List<String> choiceOptions = new ArrayList<>();
    // creature form choices (C_FORM): allowed creature types, max CR (an Amount of indexes into CHALLENGE_RATINGS), Fly Speed from this level
    List<String> formTypes = new ArrayList<>();
    Amount maxCr;
    // an Options choice made each time the feature is used in combat (choice.pickWhen = PICK_USE): every option joins the
    // character's features, and Combat keeps the one in force per token (Tok.featurePicks); repickLevel: from this class level
    // the pick can change at the start of each of the owner's turns while the feature lasts (0 = never)
    boolean pickUse;
    int repickLevel;
    int flyFrom;
    // schema extras (FeatureSchema): what the engine reads beyond the fields above, and what it only shows
    boolean magical, concentration, perTurn;
    String durationType = "";
    List<FeatureSchema.Rule> replenish = new ArrayList<>();
    List<Map<String, Object>> condition = new ArrayList<>(), endCondition = new ArrayList<>();
    List<String> triggers = new ArrayList<>(), logged = new ArrayList<>();
    // a Class Resource (kind K_RESOURCE): a value or a number of dice of a size (die, by class level)
    boolean dice, rolls;             // rolls: Stored Rolls (rolled on replenish, kept in featureRolls)
    Amount die;

    boolean hasEffect() {
        return !D_NONE.equals(duration);
    }

    boolean usable() {
        return K_FEATURE.equals(kind) && !PASSIVE.equals(activation) && !ON_HIT.equals(activation) && !FAILED_CHECK.equals(activation);
    }

    boolean isKind(String k) {
        return k.equals(kind);
    }

    boolean hasUses() {
        return uses != null && shareWith.isEmpty();
    }

    boolean hostile() {
        return T_ENEMY.equals(target) || T_ENEMIES.equals(target);
    }
}

// A feature from its JSON. Features (kind "Feature") are read through FeatureSchema: older JSON is upgraded first, then
// compiled into the fields the engine reads. ASI / Feat, Magic List Unlock and Subclass Choice keep their small fields.
static Feature parse(Map<?, ?> m) {
    String kd = CustomAssets.str(m, "kind");
    if (Arrays.asList(KINDS).contains(kd) && !K_FEATURE.equals(kd)) return parseLegacy(m);
    Map<String, Object> v2 = FeatureSchema.isV2(m) ? FeatureSchema.map(m) : FeatureSchema.upgrade(m);
    Feature f = new Feature();
    f.json = v2;
    f.name = CustomAssets.str(v2, "name").trim();
    f.description = CustomAssets.str(v2, "description");
    f.level = Math.max(1, Math.min(20, CustomAssets.intVal(v2, "level", 1)));
    f.kind = K_FEATURE;
    FeatureSchema.compile(v2, f);
    parseChoice(v2, f);
    return f;
}

// A Class Resource (the class editor's Resources tab): a pool of uses (or dice) that features spend through their Uses row
static Feature resource(Map<?, ?> m) {
    Feature f = new Feature();
    f.json = FeatureSchema.map(m);
    f.kind = K_RESOURCE;
    f.name = CustomAssets.str(m, "name").trim();
    f.description = CustomAssets.str(m, "description");
    f.level = Math.max(1, Math.min(20, CustomAssets.intVal(m, "level", 1)));
    f.uses = Amount.of(m.get("max"));
    if (f.uses == null) f.uses = Amount.fixed(1);
    f.dice = R_DICE.equals(CustomAssets.str(m, "type"));
    f.rolls = R_ROLLS.equals(CustomAssets.str(m, "type"));
    f.die = f.dice || f.rolls ? Amount.of(m.get("die")) : null;
    if (f.dice && f.die == null) f.die = Amount.fixed(6);
    if (f.rolls && f.die == null) f.die = Amount.fixed(20);
    f.replenish = FeatureSchema.rules(m.get("replenish"));
    f.recharge = FeatureSchema.rechargeText(f.replenish);
    return f;
}

private static void parseChoice(Map<?, ?> m, Feature f) {
    if (!(m.get("choice") instanceof Map)) return;
    Map<?, ?> e = (Map<?, ?>) m.get("choice");
    String k = CustomAssets.str(e, "kind");
    if (C_DIVINE_ORDER.equals(k) || C_PRIMAL_ORDER.equals(k)) k = C_OPTIONS; // older name
    f.choiceKind = Arrays.asList(CHOICE_KINDS).contains(k) ? k : C_NONE;
    f.pickUse = C_OPTIONS.equals(f.choiceKind) && FeatureSchema.PICK_USE.equals(CustomAssets.str(e, "pickWhen"));
    f.repickLevel = f.pickUse && "Turn Start".equals(CustomAssets.str(e, "repick")) ? Math.max(1, CustomAssets.intVal(e, "repickLevel", 1)) : 0;
    if (e.get("items") instanceof List) {
        for (Object o : (List<?>) e.get("items")) {
            if (!(o instanceof Map)) continue;
            Feature it = parse((Map<?, ?>) o);
            if (!it.name.isEmpty()) {
                it.level = f.level;
                f.items.add(it);
            }
        }
    }
    f.choiceCount = Amount.of(e.get("count"));
    if (f.choiceCount == null) f.choiceCount = Amount.fixed(1);
    f.choiceOptions = CustomAssets.list(e, "options");
    f.formTypes = CustomAssets.list(e, "formTypes");
    f.maxCr = Amount.of(e.get("maxCr"));
    f.flyFrom = Math.max(0, CustomAssets.intVal(e, "flyFrom", 0));
}

// The older parts format (activation / effect / economy / onHit / passive); FeatureSchema.upgrade reads features through it
static Feature parseLegacy(Map<?, ?> m) {
    Feature f = new Feature();
    Map<String, Object> copy = new LinkedHashMap<>();
    for (Map.Entry<?, ?> en : m.entrySet()) copy.put(String.valueOf(en.getKey()), en.getValue());
    f.json = copy;
    f.name = CustomAssets.str(m, "name").trim();
    f.description = CustomAssets.str(m, "description");
    f.level = Math.max(1, Math.min(20, CustomAssets.intVal(m, "level", 1)));
    String act = CustomAssets.str(m, "activation");
    f.activation = Arrays.asList(ACTIVATIONS).contains(act) ? act : PASSIVE;
    String kd = CustomAssets.str(m, "kind");
    f.kind = Arrays.asList(KINDS).contains(kd) ? kd : K_FEATURE;
    f.epic = CustomAssets.bool(m, "epic");
    f.list = CustomAssets.str(m, "list").trim();
    String lm = CustomAssets.str(m, "listMode");
    f.listMode = Arrays.asList(LIST_MODES).contains(lm) ? lm : L_CHOOSE;
    f.spellLevel = Math.max(0, Math.min(9, CustomAssets.intVal(m, "spellLevel", 1)));
    f.upTo = Math.max(-1, Math.min(9, CustomAssets.intVal(m, "upTo", -1)));
    f.freeCasts = Amount.of(m.get("freeCasts"));
    f.uses = Amount.of(m.get("uses"));
    String rc = CustomAssets.str(m, "recharge");
    f.recharge = Arrays.asList(RECHARGES).contains(rc) ? rc : R_LONG;
    f.shareWith = CustomAssets.str(m, "shareWith").trim();
    f.cost = Math.max(0, CustomAssets.intVal(m, "cost", 1));
    f.spendAny = CustomAssets.bool(m, "spendAny");
    String tg = CustomAssets.str(m, "target");
    f.target = Arrays.asList(TARGETS).contains(tg) ? tg : T_SELF;
    f.range = Math.max(0, CustomAssets.intVal(m, "range", 0));
    f.onlyTypes = CustomAssets.list(m, "onlyTypes");
    String dca = CustomAssets.str(m, "dcAbility");
    f.dcAbility = Arrays.asList(ABILITIES).contains(dca) ? dca : "";
    f.heal = Dice.of(m.get("heal"));
    f.damage = Dice.of(m.get("damage"));
    f.damageType = CustomAssets.str(m, "damageType");
    f.damageType2 = CustomAssets.str(m, "damageType2");
    if ("None".equals(f.damageType2)) f.damageType2 = "";
    String sv = CustomAssets.str(m, "save");
    f.save = Arrays.asList(ABILITIES).contains(sv) ? sv : "";
    f.half = CustomAssets.bool(m, "halfOnSave");
    if (m.get("effect") instanceof Map) {
        Map<?, ?> e = (Map<?, ?>) m.get("effect");
        String d = CustomAssets.str(e, "duration");
        f.duration = Arrays.asList(DURATIONS).contains(d) ? d : D_NONE;
        f.sustain = CustomAssets.bool(e, "sustain");
        f.endOnDamage = CustomAssets.bool(e, "endOnDamage");
        f.endOnIncap = CustomAssets.bool(e, "endOnIncap");
        f.noSpells = CustomAssets.bool(e, "noSpells");
        f.advStr = CustomAssets.bool(e, "advStr");
        f.recklessAtk = CustomAssets.bool(e, "recklessAtk");
        f.advAgainst = CustomAssets.bool(e, "advAgainst");
        f.advSpellAtk = CustomAssets.bool(e, "advSpellAtk");
        f.shape = CustomAssets.bool(e, "shape");
        f.conds = CustomAssets.list(e, "conds");
        f.resist = CustomAssets.list(e, "resist");
        f.advSaves = CustomAssets.list(e, "advSaves");
        f.meleeDamage = Amount.of(e.get("meleeDamage"));
        f.ac = CustomAssets.intVal(e, "ac", 0);
        f.speed = CustomAssets.intVal(e, "speed", 0);
        f.dcBonus = CustomAssets.intVal(e, "dcBonus", 0);
        f.inspiration = Dice.of(e.get("inspiration"));
        f.tempHp = Dice.of(e.get("tempHp"));
    }
    if (m.get("economy") instanceof Map) {
        Map<?, ?> e = (Map<?, ?>) m.get("economy");
        f.extraAction = CustomAssets.bool(e, "extraAction");
        f.needsAttack = CustomAssets.bool(e, "needsAttack");
        f.beforeAttack = CustomAssets.bool(e, "beforeAttack");
        f.actions = CustomAssets.list(e, "actions");
        f.strikes = Math.max(0, CustomAssets.intVal(e, "strikes", 0));
        String rs = CustomAssets.str(e, "restore");
        f.restore = Arrays.asList(RESTORES).contains(rs) ? rs : RS_NONE;
        f.restorePool = CustomAssets.str(e, "restorePool");
        f.removeConds = CustomAssets.list(e, "removeConds");
        f.removeCost = Math.max(0, CustomAssets.intVal(e, "removeCost", 0));
    }
    if (m.get("onHit") instanceof Map) {
        Map<?, ?> e = (Map<?, ?>) m.get("onHit");
        f.hitDice = Dice.of(e.get("dice"));
        f.hitFinesseOrRanged = CustomAssets.bool(e, "finesseOrRanged");
        f.hitNeedsAdvantage = CustomAssets.bool(e, "needsAdvantage");
        f.hitMeleeOnly = CustomAssets.bool(e, "meleeOnly");
    }
    if (m.get("passive") instanceof Map) {
        Map<?, ?> e = (Map<?, ?>) m.get("passive");
        String ua = CustomAssets.str(e, "unarmoredAc");
        f.unarmoredAc = Arrays.asList(ABILITIES).contains(ua) ? ua : "";
        f.unarmoredShield = CustomAssets.bool(e, "unarmoredShield");
        f.unarmoredSpeed = Amount.of(e.get("unarmoredSpeed"));
        f.jackOfAllTrades = CustomAssets.bool(e, "jackOfAllTrades");
        f.passiveAdvSaves = CustomAssets.list(e, "advSaves");
        f.martialArts = Amount.of(e.get("martialArts"));
        f.bonusActions = CustomAssets.list(e, "bonusActions");
        f.weaponTraining = CustomAssets.list(e, "weaponTraining");
        f.armorTraining = CustomAssets.list(e, "armorTraining");
        f.weaponMastery = Amount.of(e.get("weaponMastery"));
        f.attacks = Amount.of(e.get("attacks"));
        int cr = CustomAssets.intVal(e, "critRange", 20);
        f.critRange = cr >= 15 && cr <= 20 ? cr : 20;
        f.hpPerLevel = Math.max(0, CustomAssets.intVal(e, "hpPerLevel", 0));
        f.passiveSpeed = CustomAssets.intVal(e, "speed", 0);
        f.darkvision = Math.max(0, CustomAssets.intVal(e, "darkvision", 0));
        f.extraCantrips = Math.max(0, CustomAssets.intVal(e, "cantrips", 0));
        f.skills = CustomAssets.list(e, "skills");
        f.saves = CustomAssets.list(e, "saves");
        f.tools = CustomAssets.list(e, "tools");
        f.languages = CustomAssets.list(e, "languages");
        f.passiveResist = CustomAssets.list(e, "resist");
        if (e.get("skillBonus") instanceof Map) {
            Map<?, ?> sb = (Map<?, ?>) e.get("skillBonus");
            String ab = CustomAssets.str(sb, "ability");
            f.skillBonusAbility = Arrays.asList(ABILITIES).contains(ab) ? ab : "";
            f.skillBonusSkills = CustomAssets.list(sb, "skills");
        }
    }
    if (m.get("choice") instanceof Map) {
        Map<?, ?> e = (Map<?, ?>) m.get("choice");
        String k = CustomAssets.str(e, "kind");
        if (C_DIVINE_ORDER.equals(k) || C_PRIMAL_ORDER.equals(k)) k = C_OPTIONS; // older name
        f.choiceKind = Arrays.asList(CHOICE_KINDS).contains(k) ? k : C_NONE;
        if (e.get("items") instanceof List) {
            for (Object o : (List<?>) e.get("items")) {
                if (!(o instanceof Map)) continue;
                Feature it = parse((Map<?, ?>) o);
                if (!it.name.isEmpty()) {
                    it.level = f.level;
                    f.items.add(it);
                }
            }
        }
        f.choiceCount = Amount.of(e.get("count"));
        if (f.choiceCount == null) f.choiceCount = Amount.fixed(1);
        f.choiceOptions = CustomAssets.list(e, "options");
        f.formTypes = CustomAssets.list(e, "formTypes");
        f.maxCr = Amount.of(e.get("maxCr"));
        f.flyFrom = Math.max(0, CustomAssets.intVal(e, "flyFrom", 0));
    }
    return f;
}

// ===============================================================
// A character's features
// ===============================================================
static int crIndex(String cr) {
    return Math.max(0, Arrays.asList(CustomAssets.CHALLENGE_RATINGS).indexOf(cr));
}

static final class Active {
    Feature f;
    String cls = "", source = "";   // class the feature belongs to; "Barbarian 1" / "Path of the Tide 3"
    String subclass = "";           // the subclass it comes from ("" = the class itself)
    int clsLevel = 1;
    boolean homebrew;
    Active parent;                  // an option picked on an Options feature: that feature

    String key() { return cls + ":" + f.name; }
}

// Parsed features of each class / subclass asset, cached until the rules are re-applied (CustomAssets.applyToRuntime)
private static final IdentityHashMap<Object, List<Feature>> PARSED = new IdentityHashMap<>();

static void clearCache() {
    synchronized (PARSED) {
        PARSED.clear();
    }
}

// Features of a class or subclass asset (official or homebrew), sorted by level
static List<Feature> fromAsset(Map<String, Object> asset) {
    if (asset == null) return Collections.emptyList();
    synchronized (PARSED) {
        List<Feature> c = PARSED.get(asset);
        if (c != null) return c;
    }
    List<Feature> out = new ArrayList<>();
    for (Map<String, Object> e : CustomAssets.entries(asset, "resources")) {
        Feature f = resource(e);
        if (!f.name.isEmpty()) out.add(f);
    }
    for (Map<String, Object> e : CustomAssets.entries(asset, "features")) {
        Feature f = parse(e);
        if (!f.name.isEmpty()) out.add(f);
    }
    // the Magic tab's spell lists are Magic List Unlock abilities kept in their own table
    for (Map<String, Object> e : CustomAssets.entries(asset, "spellLists")) {
        Map<String, Object> m = new LinkedHashMap<>(e);
        m.put("kind", K_LIST);
        if (CustomAssets.str(m, "name").trim().isEmpty()) m.put("name", CustomAssets.str(m, "list").isEmpty() ? "Spell List" : CustomAssets.str(m, "list"));
        Feature f = parse(m);
        out.add(f);
    }
    out.sort(Comparator.comparingInt(x -> x.level));
    List<Feature> ro = Collections.unmodifiableList(out);
    synchronized (PARSED) {
        PARSED.put(asset, ro);
    }
    return ro;
}

// Features of a class by name (the effective class: a homebrew class of that name replaces the official one)
static List<Feature> ofClass(String cls) {
    return fromAsset(ClassData.get(cls));
}

// The items an Options choice offers (older features without items borrow the official feature of the same name)
static List<Feature> optionItems(Feature f) {
    if (!f.items.isEmpty()) return f.items;
    Feature off = ClassData.officialFeature(f.name);
    return off != null ? off.items : Collections.<Feature>emptyList();
}

// Every feature the character has right now, in class order (primary first), then level. Options picked on an Options
// feature follow it as features of their own, so their parts (training, bonuses, spell lists...) apply like any other.
static List<Active> active(Map<?, ?> rec) {
    List<Active> out = new ArrayList<>();
    if (rec == null) return out;
    Map<String, String> subs = CustomAssets.recSubclasses(rec);
    for (Map.Entry<String, Integer> en : CharacterStorage.recClassLevels(rec).entrySet()) {
        String cls = en.getKey();
        int lv = en.getValue();
        Map<String, Object> ca = ClassData.get(cls);
        boolean hb = ca != null && !ClassData.isOfficial(ca);
        for (Feature f : fromAsset(ca)) {
            if (f.level <= lv) addActive(out, rec, f, cls, lv, hb, cls + " " + f.level, "");
        }
        String subName = subs.get(cls);
        Map<String, Object> sa = subName == null ? null : ClassData.subclass(cls, subName);
        if (sa != null) {
            boolean shb = hb || !ClassData.isOfficial(sa);
            for (Feature f : fromAsset(sa)) {
                if (f.level <= lv) addActive(out, rec, f, cls, lv, shb, subName + " " + f.level, subName);
            }
        }
    }
    return out;
}

private static void addActive(List<Active> out, Map<?, ?> rec, Feature f, String cls, int lv, boolean hb, String source, String sub) {
    Active a = new Active();
    a.f = f;
    a.cls = cls;
    a.clsLevel = lv;
    a.homebrew = hb;
    a.source = source;
    a.subclass = sub;
    out.add(a);
    if (!C_OPTIONS.equals(f.choiceKind)) return;
    List<Feature> items = optionItems(f);
    List<String> picks = choices(rec, a);
    if (f.pickUse) { // chosen in combat: every option is available
        picks = new ArrayList<>();
        for (Feature it : items) picks.add(it.name);
    }
    for (String pick : picks) {
        for (Feature it : items) {
            if (!it.name.equalsIgnoreCase(pick)) continue;
            Active o = new Active();
            o.f = it;
            o.cls = cls;
            o.clsLevel = lv;
            o.homebrew = hb;
            o.source = f.name + " · " + source;
            o.subclass = sub;
            o.parent = a;
            out.add(o);
        }
    }
}

static Active find(List<Active> all, String cls, String name) {
    for (Active a : all) if (a.cls.equals(cls) && a.f.name.equalsIgnoreCase(name)) return a;
    return null;
}

// The feature whose uses `a` spends (itself, or the one it shares with); null if that one isn't available
static Active poolOwner(List<Active> all, Active a) {
    if (a.f.shareWith.isEmpty()) return a.f.uses != null ? a : null;
    Active o = find(all, a.cls, a.f.shareWith);
    return o != null && o.f.uses != null ? o : null;
}

static String poolKey(List<Active> all, Active a) {
    Active o = poolOwner(all, a);
    return o == null ? "" : o.key();
}

static int maxUses(Active owner, Map<?, ?> rec) {
    return owner == null || owner.f.uses == null ? 0 : Math.max(0, owner.f.uses.eval(rec, owner.clsLevel));
}

// ---------------- uses on the sheet ----------------
static Map<String, Integer> usedMap(Map<?, ?> rec) {
    return CombatPanel.intMap(rec.get("featureUses"));
}

static int usesLeft(Map<?, ?> rec, Active owner) {
    if (owner == null) return 0;
    return Math.max(0, maxUses(owner, rec) - usedMap(rec).getOrDefault(owner.key(), 0));
}

// Uses left in every pool (combat copies this when a token is placed and at Start Combat)
static Map<String, Integer> poolsLeft(Map<?, ?> rec) {
    Map<String, Integer> out = new LinkedHashMap<>();
    for (Active a : active(rec)) if (a.f.hasUses()) out.put(a.key(), usesLeft(rec, a));
    return out;
}

static void setUsed(Map<String, Object> rec, String key, int used) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (Map.Entry<String, Integer> en : usedMap(rec).entrySet()) m.put(en.getKey(), en.getValue());
    if (used <= 0) m.remove(key);
    else m.put(key, used);
    rec.put("featureUses", m);
}

// ---------------- Stored Rolls (a Class Resource of type R_ROLLS: Portent) ----------------
// The record keeps the numbers left per pool: featureRolls {"Wizard:Portent Dice": [17, 4]}. Combat copies them (Tok.featureRolls).
static Map<String, List<Integer>> rollsMap(Object o) {
    Map<String, List<Integer>> out = new LinkedHashMap<>();
    if (!(o instanceof Map)) return out;
    for (Map.Entry<?, ?> en : ((Map<?, ?>) o).entrySet()) {
        List<Integer> l = new ArrayList<>();
        if (en.getValue() instanceof List) for (Object v : (List<?>) en.getValue()) if (v instanceof Number) l.add(((Number) v).intValue());
        out.put(String.valueOf(en.getKey()), l);
    }
    return out;
}

static Map<String, Object> rollsJson(Map<String, List<Integer>> m) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (Map.Entry<String, List<Integer>> en : m.entrySet()) out.put(en.getKey(), new ArrayList<Object>(en.getValue()));
    return out;
}

// The stored numbers each Stored Rolls pool has left (as many as its uses left). Pools never rolled yet (a new character)
// are rolled now on this copy.
static Map<String, List<Integer>> rollsLeft(Map<?, ?> rec, Random rng) {
    Map<String, List<Integer>> saved = rollsMap(rec.get("featureRolls")), out = new LinkedHashMap<>();
    for (Active a : active(rec)) {
        if (!a.f.rolls || !a.f.hasUses()) continue;
        int left = usesLeft(rec, a);
        List<Integer> l = new ArrayList<>(saved.getOrDefault(a.key(), Collections.<Integer>emptyList()));
        while (l.size() > left) l.remove(l.size() - 1);
        int sides = Math.max(2, a.f.die == null ? 20 : a.f.die.eval(rec, a.clsLevel));
        while (l.size() < left) l.add(rng.nextInt(sides) + 1);
        out.put(a.key(), l);
    }
    return out;
}

// After a rest: a Long Rest rolls every Stored Rolls pool anew; a shorter refill rolls only the uses it gave back
static void rerollStored(Map<String, Object> rec, boolean longRest, Random rng) {
    Map<String, List<Integer>> saved = rollsMap(rec.get("featureRolls"));
    if (longRest) saved.clear();
    rec.put("featureRolls", rollsJson(saved));
    Map<String, List<Integer>> now = rollsLeft(rec, rng);
    if (now.isEmpty()) rec.remove("featureRolls");
    else rec.put("featureRolls", rollsJson(now));
}

// Short Rest: Short-Rest pools refill, "one back" pools regain one, Pact Magic slots return. Long Rest: everything.
static void rest(Map<String, Object> rec, boolean longRest) {
    List<Active> all = active(rec);
    Map<String, Object> m = new LinkedHashMap<>();
    for (Map.Entry<String, Integer> en : usedMap(rec).entrySet()) {
        Active owner = null;
        for (Active a : all) if (a.key().equals(en.getKey())) owner = a;
        int used = en.getValue();
        if (longRest || owner == null) used = 0;
        else used -= regained(owner, false, used, rec);
        if (used > 0) m.put(en.getKey(), used);
    }
    rec.put("featureUses", m);
    rec.remove("pactSlotsUsed");
    if (longRest) {
        rec.remove("spellSlotsUsed");
        rec.remove("freeCastsUsed");
    }
    rerollStored(rec, longRest, new Random());
    // features that act when a rest ends (Font of Inspiration, Sorcerous Restoration, Natural Recovery...)
    FeatureRuntime.restTriggers(rec, longRest);
}

// Uses a pool owner gets back on a rest, from its Replenish rules (a Long Rest brings everything back)
static int regained(Active owner, boolean longRest, int used, Map<?, ?> rec) {
    List<FeatureSchema.Rule> rules = owner.f.replenish;
    if (rules.isEmpty()) rules = FeatureSchema.rules(FeatureSchema.rechargeRules(owner.f.recharge));
    return FeatureSchema.regained(rules, longRest, used, rec, owner.clsLevel);
}

// Older saves keyed a pool by the feature that owned it ("Fighter:Combat Superiority"); a Class Resource that lists that
// name under "formerly" owns it now ("Fighter:Superiority Dice"). Moves spent uses over; true if anything changed.
static boolean migrateUses(Map<String, Object> rec) {
    Map<String, Integer> used = usedMap(rec);
    if (used.isEmpty()) return false;
    List<Active> all = active(rec);
    Map<String, Object> out = new LinkedHashMap<>();
    boolean changed = false;
    for (Map.Entry<String, Integer> en : used.entrySet()) {
        String key = en.getKey();
        boolean owned = false;
        for (Active a : all) if (a.key().equals(key) && a.f.uses != null) owned = true;
        if (!owned) {
            for (Active a : all) {
                if (!K_RESOURCE.equals(a.f.kind)) continue;
                for (String old : CustomAssets.list(a.f.json, "formerly")) {
                    if ((a.cls + ":" + old).equals(key)) {
                        key = a.key();
                        changed = true;
                    }
                }
            }
        }
        out.put(key, en.getValue());
    }
    if (changed) rec.put("featureUses", out);
    return changed;
}

// ---------------- choices ----------------
static List<String> choices(Map<?, ?> rec, Active a) {
    Object v = rec.get("featureChoices");
    if (v instanceof Map && ((Map<?, ?>) v).get(a.key()) instanceof List) return CustomAssets.list((Map<?, ?>) v, a.key());
    // Level-1 choices made in the creation wizard ("Divine Order?", "Fighting Style?", "Eldritch Invocations?")
    List<DecisionItem> decisions = GameData.CLASS_DECISIONS.get(a.cls);
    if (decisions != null && a.parent == null && a.subclass.isEmpty()) {
        Map<String, List<String>> picks = CharacterStorage.recChoicesMap(rec);
        for (DecisionItem item : decisions) {
            if (!"CHOICE".equals(item.type)) continue;
            String label = item.label.replace("?", "").trim();
            if (label.equalsIgnoreCase(a.f.choiceKind) || label.equalsIgnoreCase(a.f.name)
                    || (C_INVOCATION.equals(a.f.choiceKind) && label.startsWith("Eldritch Invocation"))
                    || (C_STYLE.equals(a.f.choiceKind) && label.startsWith("Fighting Style") && a.f.level == 1)) {
                List<String> p = picks.get(item.label);
                if (p != null) return new ArrayList<>(p);
            }
        }
    }
    return new ArrayList<>();
}

@SuppressWarnings("unchecked")
static void setChoices(Map<String, Object> rec, Active a, List<String> picks) {
    Map<String, Object> m = new LinkedHashMap<>();
    if (rec.get("featureChoices") instanceof Map) m.putAll((Map<String, Object>) rec.get("featureChoices"));
    m.put(a.key(), new ArrayList<Object>(picks));
    rec.put("featureChoices", m);
}

static int choiceCount(Map<?, ?> rec, Active a) {
    return a.f.choiceCount == null ? 0 : Math.max(0, a.f.choiceCount.eval(rec, a.clsLevel));
}

// Options the feature offers this character (its own subset of the kind's list, if it has one)
static List<String> choiceOptions(Map<?, ?> rec, Active a) {
    if (C_OPTIONS.equals(a.f.choiceKind)) {
        List<String> out = new ArrayList<>();
        for (Feature it : optionItems(a.f)) out.add(it.name);
        return out;
    }
    List<String> base = optionsFor(a.f.choiceKind, rec);
    if (C_FORM.equals(a.f.choiceKind)) { // creature type, max CR and Fly Speed limits at this class level
        List<String> fit = new ArrayList<>();
        for (String n : base) if (formAllowed(a.f, formNpc(n), a.clsLevel)) fit.add(n);
        base = fit;
    }
    if (!a.f.choiceOptions.isEmpty()) {
        List<String> out = new ArrayList<>();
        for (String o : a.f.choiceOptions) if (base.contains(o)) out.add(o);
        base = out;
    }
    if (C_EXPERTISE.equals(a.f.choiceKind)) {
        // a skill can't have Expertise twice
        Set<String> elsewhere = new HashSet<>();
        for (Active o : active(rec)) if (o != a && C_EXPERTISE.equals(o.f.choiceKind) && !o.key().equals(a.key())) elsewhere.addAll(choices(rec, o));
        List<String> out = new ArrayList<>();
        for (String s : base) if (!elsewhere.contains(s)) out.add(s);
        return out;
    }
    return base;
}

// Every pick of one kind across the character's features
static Set<String> picksOfKind(Map<?, ?> rec, String kind) {
    Set<String> out = new LinkedHashSet<>();
    if (rec == null) return out;
    for (Active a : active(rec)) if (kind.equals(a.f.choiceKind)) out.addAll(choices(rec, a));
    return out;
}

// Where each pick of one kind comes from: {pick: "Rogue 1 (Expertise)"}
static Map<String, String> pickSources(Map<?, ?> rec, String kind) {
    Map<String, String> out = new LinkedHashMap<>();
    if (rec == null) return out;
    for (Active a : active(rec)) {
        if (!kind.equals(a.f.choiceKind)) continue;
        for (String p : choices(rec, a)) out.putIfAbsent(p, a.f.name + " (" + a.source + ")");
    }
    return out;
}

// ===============================================================
// Passive rules (sheet + combat)
// ===============================================================
static Set<String> expertise(Map<?, ?> rec) {
    return picksOfKind(rec, C_EXPERTISE);
}

static boolean jackOfAllTrades(Map<?, ?> rec) {
    for (Active a : active(rec)) if (a.f.jackOfAllTrades) return true;
    return false;
}

// Ability check bonus for a skill: modifier + PB (proficient) or 2 × PB (Expertise) or PB / 2 (Jack of All Trades),
// plus any feature's "+ ability modifier to these skills" part (Thaumaturge, Magician...)
static int skillBonus(Map<?, ?> rec, String skill) {
    String ability = GameData.SKILL_ABILITY.getOrDefault(skill, "WIS");
    Map<String, Integer> stats = CharacterStorage.recStatsMap(rec);
    int mod = GameData.abilityModifier(stats.getOrDefault(ability, 10));
    int pb = GameData.proficiencyBonus(CharacterStorage.recLevel(rec));
    boolean prof = CharacterStorage.recSkillProficiencies(rec).contains(skill);
    int total = mod;
    if (prof) total += expertise(rec).contains(skill) ? 2 * pb : pb;
    else if (jackOfAllTrades(rec)) total += pb / 2;
    total += orderSkillBonus(rec, skill);
    return total;
}

// Features that add an ability modifier (min +1) to checks with a skill; the best one counts
static int orderSkillBonus(Map<?, ?> rec, String skill) {
    int best = 0;
    for (Active a : active(rec)) {
        if (a.f.skillBonusAbility.isEmpty() || !a.f.skillBonusSkills.contains(skill)) continue;
        best = Math.max(best, Math.max(1, GameData.abilityModifier(CharacterStorage.recStatsMap(rec).getOrDefault(a.f.skillBonusAbility, 10))));
    }
    return best;
}

static String orderSkillSource(Map<?, ?> rec, String skill) {
    for (Active a : active(rec)) {
        if (!a.f.skillBonusAbility.isEmpty() && a.f.skillBonusSkills.contains(skill)) {
            return a.f.name + (a.parent != null ? " (" + a.parent.f.name + ")" : "") + ": + " + a.f.skillBonusAbility + " modifier";
        }
    }
    return "";
}

// ---- always-on proficiencies and senses from features ----
static Map<String, String> savingThrowSources(Map<?, ?> rec) {
    Map<String, String> out = new LinkedHashMap<>();
    for (Active a : active(rec)) for (String s : a.f.saves) out.putIfAbsent(s, a.f.name + " (" + a.source + ")");
    return out;
}

static Map<String, String> skillSources(Map<?, ?> rec) {
    Map<String, String> out = new LinkedHashMap<>();
    for (Active a : active(rec)) for (String s : a.f.skills) out.putIfAbsent(s, a.f.name + " (" + a.source + ")");
    return out;
}

static Map<String, String> toolSources(Map<?, ?> rec) {
    Map<String, String> out = new LinkedHashMap<>();
    for (Active a : active(rec)) for (String s : a.f.tools) out.putIfAbsent(s, a.f.name + " (" + a.source + ")");
    for (Map.Entry<String, String> en : pickSources(rec, C_TOOL).entrySet()) out.putIfAbsent(en.getKey(), en.getValue());
    return out;
}

static Map<String, String> languageSources(Map<?, ?> rec) {
    Map<String, String> out = new LinkedHashMap<>();
    for (Active a : active(rec)) for (String s : a.f.languages) out.putIfAbsent(s, a.f.name + " (" + a.source + ")");
    return out;
}

static List<String> damageResistances(Map<?, ?> rec) {
    List<String> out = new ArrayList<>();
    for (Active a : active(rec)) for (String s : a.f.passiveResist) if (!out.contains(s)) out.add(s);
    return out;
}

static int darkvision(Map<?, ?> rec) {
    int best = 0;
    for (Active a : active(rec)) best = Math.max(best, a.f.darkvision);
    return best;
}

// Extra max HP: hpPerLevel × class level for every feature that has it (Draconic Resilience)
static int hpBonus(Map<?, ?> rec) {
    int total = 0;
    for (Active a : active(rec)) total += a.f.hpPerLevel * Math.max(1, a.clsLevel);
    return total;
}

// Attacks per Attack action from Extra Attack features (the best one; they don't add up)
static int attacks(Map<?, ?> rec) {
    int best = 1;
    for (Active a : active(rec)) if (a.f.attacks != null) best = Math.max(best, a.f.attacks.eval(rec, a.clsLevel));
    return best;
}

// Lowest natural d20 roll that's a Critical Hit with weapon attacks (Improved Critical: 19)
static int critRange(Map<?, ?> rec) {
    int best = 20;
    for (Active a : active(rec)) best = Math.min(best, a.f.critRange);
    return best;
}

// Extra cantrips known for one class (Thaumaturge, Magician)
static int extraCantrips(Map<?, ?> rec, String cls) {
    int n = 0;
    for (Active a : active(rec)) if (a.cls.equals(cls)) n += a.f.extraCantrips;
    return n;
}

// Saving throws with Advantage from always-on features (Danger Sense)
static Map<String, String> advantageSaves(Map<?, ?> rec) {
    Map<String, String> out = new LinkedHashMap<>();
    for (Active a : active(rec)) for (String s : a.f.passiveAdvSaves) out.putIfAbsent(s, a.f.name);
    return out;
}

// Actions the character can take as a Bonus Action for free (Cunning Action, Patient Defense, Step of the Wind)
static Map<String, String> bonusActions(Map<?, ?> rec) {
    Map<String, String> out = new LinkedHashMap<>();
    for (Active a : active(rec)) for (String s : a.f.bonusActions) out.putIfAbsent(s, a.f.name);
    return out;
}

// Weapon / armor training from features (and options picked on them: Protector, Warden, Martial Training...)
static Set<String> weaponTraining(Map<?, ?> rec) {
    Set<String> out = new LinkedHashSet<>();
    for (Active a : active(rec)) out.addAll(a.f.weaponTraining);
    return out;
}

static Set<String> armorTraining(Map<?, ?> rec) {
    Set<String> out = new LinkedHashSet<>();
    for (Active a : active(rec)) out.addAll(a.f.armorTraining);
    return out;
}

// Weapon Mastery count at a class level: the class's base count, or more from a feature's Weapon Mastery part
static int masteryCount(String cls, int clsLevel) {
    Map<String, Object> ca = ClassData.get(cls);
    int best = ca == null || clsLevel < 1 ? 0 : CustomAssets.intVal(ca, "weaponMasteries", 0);
    for (Feature f : fromAsset(ca)) if (f.level <= clsLevel && f.weaponMastery != null) best = Math.max(best, f.weaponMastery.eval(null, clsLevel));
    return best;
}

static boolean wearsArmor(Map<?, ?> rec) {
    for (String e : CharacterStorage.recList(rec, "equipment")) {
        GameData.ArmorInfo info = GameData.ARMOR_AC.get(GameData.stripEquipmentCount(e));
        if (info != null && !info.isShield) return true;
    }
    return false;
}

static boolean holdsShield(Map<?, ?> rec) {
    WeaponRules.Hands h = WeaponRules.hands(rec);
    return WeaponRules.isShield(h.main) || WeaponRules.isShield(h.off);
}

// Unarmored Defense: the best "10 + DEX + ability" a feature offers while unarmored (0 = none applies)
static int unarmoredAc(Map<?, ?> rec) {
    if (rec == null || wearsArmor(rec)) return 0;
    boolean shield = holdsShield(rec);
    Map<String, Integer> stats = CharacterStorage.recStatsMap(rec);
    int dex = GameData.abilityModifier(stats.getOrDefault("DEX", 10));
    int best = 0;
    for (Active a : active(rec)) {
        if (a.f.unarmoredAc.isEmpty() || (shield && !a.f.unarmoredShield)) continue;
        best = Math.max(best, 10 + dex + GameData.abilityModifier(stats.getOrDefault(a.f.unarmoredAc, 10)));
    }
    return best;
}

static String unarmoredAcSource(Map<?, ?> rec) {
    if (rec == null || wearsArmor(rec)) return "";
    boolean shield = holdsShield(rec);
    Map<String, Integer> stats = CharacterStorage.recStatsMap(rec);
    int dex = GameData.abilityModifier(stats.getOrDefault("DEX", 10));
    int best = 0;
    String src = "";
    for (Active a : active(rec)) {
        if (a.f.unarmoredAc.isEmpty() || (shield && !a.f.unarmoredShield)) continue;
        int v = 10 + dex + GameData.abilityModifier(stats.getOrDefault(a.f.unarmoredAc, 10));
        if (v > best) {
            best = v;
            src = a.f.name + " (" + a.cls + "): 10 + DEX + " + a.f.unarmoredAc;
        }
    }
    return src;
}

// Unarmored Movement: extra Speed while wearing no armor and holding no Shield
// Extra Speed: Unarmored Movement (no armor, no Shield) plus always-on Speed parts (not in Heavy armor: Fast Movement, Roving)
static int speedBonus(Map<?, ?> rec) {
    if (rec == null) return 0;
    int unarmored = 0, flat = 0;
    boolean noArmor = !wearsArmor(rec) && !holdsShield(rec), noHeavy = !wearsHeavyArmor(rec);
    for (Active a : active(rec)) {
        if (noArmor && a.f.unarmoredSpeed != null) unarmored = Math.max(unarmored, a.f.unarmoredSpeed.eval(rec, a.clsLevel));
        if (noHeavy) flat += a.f.passiveSpeed;
    }
    return unarmored + flat;
}

static String speedBonusSource(Map<?, ?> rec) {
    if (speedBonus(rec) == 0) return "";
    List<String> src = new ArrayList<>();
    boolean noArmor = !wearsArmor(rec) && !holdsShield(rec), noHeavy = !wearsHeavyArmor(rec);
    for (Active a : active(rec)) {
        if ((noArmor && a.f.unarmoredSpeed != null) || (noHeavy && a.f.passiveSpeed != 0)) src.add(a.f.name + " (" + a.cls + ")");
    }
    return String.join(", ", src);
}

static boolean wearsHeavyArmor(Map<?, ?> rec) {
    for (String e : CharacterStorage.recList(rec, "equipment")) {
        GameData.ArmorInfo info = GameData.ARMOR_AC.get(GameData.stripEquipmentCount(e));
        if (info != null && !info.isShield && info.maxDexBonus == 0) return true;
    }
    return false;
}

// Martial Arts die size (0 = no Martial Arts, or wearing armor / holding a Shield)
static int martialArtsDie(Map<?, ?> rec) {
    if (rec == null || wearsArmor(rec) || holdsShield(rec)) return 0;
    int best = 0;
    for (Active a : active(rec)) if (a.f.martialArts != null) best = Math.max(best, a.f.martialArts.eval(rec, a.clsLevel));
    return best;
}

// Fighting styles picked through features (Paladin / Ranger level 2, homebrew)
static Set<String> styles(Map<?, ?> rec) {
    return picksOfKind(rec, C_STYLE);
}

// ===============================================================
// Text: what a feature does, for the sheet card, the Asset Library and Combat tooltips
// ===============================================================
static String activationShort(String act) {
    switch (act) {
        case FREE: return "No action";
        case ON_HIT: return "On a hit";
        case INITIATIVE: return "On Initiative";
        case FAILED_CHECK: return "On a failed check";
        default: return act;
    }
}

// Mechanics lines; with `rec` the numbers are the character's (null: the formulas)
static List<String> mechanics(Feature f, Map<?, ?> rec, int lv, List<Active> all, String cls) {
    List<String> out = new ArrayList<>();
    if (K_ASI.equals(f.kind)) {
        out.add(f.epic ? "Epic Boon: choose an Epic Boon feat (scores can reach 30), or another feat you qualify for"
                : "Ability Score Improvement: +2 to one score or +1 to two (max 20), or a feat you qualify for");
        return out;
    }
    if (K_SUBCLASS.equals(f.kind)) {
        out.add("Choose a subclass at this level; its features are gained at the levels it lists");
        return out;
    }
    if (K_LIST.equals(f.kind)) {
        String l = f.list.isEmpty() ? "the class's own spells" : f.list;
        if (L_ARCANUM.equals(f.listMode)) out.add("Choose one level " + f.spellLevel + " spell from " + l + "; cast it once per Long Rest without a slot");
        else if (L_ALWAYS.equals(f.listMode)) out.add("Always prepared: " + l + " (spells of levels you can cast; they don't count against prepared spells)");
        else out.add("Unlocks " + l + ": you can choose your spells from it");
        if (f.upTo == 0) out.add("Cantrips only");
        else if (f.upTo > 0) out.add("Only spells of level " + f.upTo + " or lower (and cantrips)");
        if (f.freeCasts != null) out.add("Cast its spells " + (rec != null ? String.valueOf(f.freeCasts.eval(rec, lv)) : f.freeCasts.text())
                + " times per Long Rest without a spell slot");
        return out;
    }
    if (K_RESOURCE.equals(f.kind)) {
        String n = rec != null ? String.valueOf(f.uses.eval(rec, lv)) : f.uses.text();
        String die = f.die == null ? "" : rec != null ? "d" + f.die.eval(rec, lv) : dieText(f.die);
        List<String> rs = new ArrayList<>();
        for (FeatureSchema.Rule r : f.replenish) rs.add(FeatureSchema.ruleText(r, rec, lv));
        out.add("Class Resource: " + n + (f.dice ? " × " + die : "") + (rs.isEmpty() ? " · regained on a Long Rest" : " · " + String.join("; ", rs)));
        return out;
    }
    if (!PASSIVE.equals(f.activation)) {
        String t = f.activation;
        if (!T_SELF.equals(f.target) && f.usable()) t += " · " + f.target + (f.range > 0 ? " within " + f.range + " ft." : "");
        if (!f.onlyTypes.isEmpty()) t += " (" + String.join(", ", f.onlyTypes) + " only)";
        out.add(t);
    }
    if (f.uses != null && f.shareWith.isEmpty()) {
        String n = rec != null ? String.valueOf(f.uses.eval(rec, lv)) : f.uses.text();
        out.add((f.spendAny ? "Pool: " + n + " points" : "Uses: " + n) + " · recharge on a " + f.recharge);
    } else if (!f.shareWith.isEmpty()) {
        out.add(f.cost > 0 ? "Costs " + f.cost + " use" + (f.cost == 1 ? "" : "s") + " of " + f.shareWith : "Uses " + f.shareWith);
    }
    if (f.heal != null) out.add(f.spendAny ? "Heals 1 Hit Point per point spent" : "Heals " + f.heal.text(rec, lv) + " Hit Points");
    if (f.damage != null) {
        String type = f.damageType + (f.damageType2.isEmpty() ? "" : " or " + f.damageType2);
        out.add("Damage " + f.damage.text(rec, lv) + " " + type.toLowerCase()
                + (f.save.isEmpty() ? "" : " · " + f.save + " save" + (f.half ? " for half" : " negates")
                + (rec != null ? " (DC " + saveDc(rec, f, cls) + ")" : "")));
    } else if (!f.save.isEmpty()) {
        out.add(f.save + " save" + (rec != null ? " (DC " + saveDc(rec, f, cls) + ")" : "") + " or suffer the effect");
    }
    if (f.hasEffect()) {
        List<String> fx = new ArrayList<>();
        if (!f.conds.isEmpty()) fx.add(String.join(" and ", f.conds));
        if (!f.resist.isEmpty()) fx.add("Resistance to " + String.join(", ", f.resist));
        if (f.meleeDamage != null) fx.add("+" + (rec != null ? String.valueOf(f.meleeDamage.eval(rec, lv)) : f.meleeDamage.text()) + " damage on Strength attacks");
        if (f.advStr) fx.add("Advantage on Strength checks and saves");
        if (!f.advSaves.isEmpty()) fx.add("Advantage on " + String.join(", ", f.advSaves) + " saves");
        if (f.recklessAtk) fx.add("Advantage on Strength attack rolls");
        if (f.advAgainst) fx.add("attack rolls against it have Advantage");
        if (f.ac != 0) fx.add((f.ac > 0 ? "+" : "") + f.ac + " AC");
        if (f.speed != 0) fx.add((f.speed > 0 ? "+" : "") + f.speed + " ft. Speed");
        if (f.dcBonus != 0) fx.add("+" + f.dcBonus + " spell save DC");
        if (f.advSpellAtk) fx.add("Advantage on spell attack rolls");
        if (f.noSpells) fx.add("can't cast spells or concentrate");
        if (f.shape) fx.add("becomes one of its chosen forms (the form's size, Speed, AC, attacks, STR, DEX and CON); can't cast spells");
        if (f.inspiration != null) fx.add("a " + f.inspiration.text(rec, lv) + " to add to one failed D20 Test");
        if (f.tempHp != null) fx.add(f.tempHp.text(rec, lv) + " Temporary Hit Points");
        String d = f.duration.toLowerCase();
        out.add("Effect (" + d + (f.sustain ? ", extended by attacking" : "") + (f.endOnDamage ? ", ends on damage" : "")
                + (f.endOnIncap ? ", ends if Incapacitated" : "") + "): " + (fx.isEmpty() ? "tracked" : String.join("; ", fx)));
    } else if (f.inspiration != null && FAILED_CHECK.equals(f.activation)) {
        out.add("Adds " + f.inspiration.text(rec, lv) + " to the failed check");
    }
    List<String> eco = new ArrayList<>();
    if (f.extraAction) eco.add("one additional action");
    if (!f.actions.isEmpty()) eco.add(String.join(" + ", f.actions));
    if (f.strikes > 0) eco.add(f.strikes + " Unarmed Strike" + (f.strikes == 1 ? "" : "s") + (f.needsAttack ? " (after the Attack action)" : ""));
    if (!RS_NONE.equals(f.restore)) eco.add(RS_POOL.equals(f.restore) ? "refills " + f.restorePool : f.restore.toLowerCase());
    if (!f.removeConds.isEmpty()) eco.add("remove " + String.join(", ", f.removeConds) + (f.removeCost > 0 ? " for " + f.removeCost + " points" : ""));
    if (f.beforeAttack) eco.add("before your first attack roll of the turn");
    if (!eco.isEmpty()) out.add("Gives " + String.join("; ", eco));
    if (f.hitDice != null) {
        List<String> req = new ArrayList<>();
        if (f.hitFinesseOrRanged) req.add("Finesse or Ranged weapon");
        if (f.hitMeleeOnly) req.add("melee attack");
        if (f.hitNeedsAdvantage) req.add("Advantage, or an ally within 5 ft. of the target");
        out.add("+" + f.hitDice.text(rec, lv) + " damage once per turn" + (req.isEmpty() ? "" : " (" + String.join("; ", req) + ")"));
    }
    if (!f.unarmoredAc.isEmpty()) out.add("Unarmored AC: 10 + DEX + " + f.unarmoredAc + (f.unarmoredShield ? " (Shield allowed)" : " (no Shield)"));
    if (f.unarmoredSpeed != null) out.add("+" + (rec != null ? String.valueOf(f.unarmoredSpeed.eval(rec, lv)) : f.unarmoredSpeed.text()) + " ft. Speed while unarmored");
    if (f.jackOfAllTrades) out.add("+half Proficiency Bonus to checks without proficiency");
    if (!f.passiveAdvSaves.isEmpty()) out.add("Advantage on " + String.join(", ", f.passiveAdvSaves) + " saving throws");
    if (f.martialArts != null) out.add("Martial Arts die: d" + (rec != null ? String.valueOf(f.martialArts.eval(rec, lv)) : f.martialArts.text()));
    if (!f.bonusActions.isEmpty()) out.add(String.join(", ", f.bonusActions) + " as a Bonus Action");
    if (!f.weaponTraining.isEmpty()) out.add(String.join(", ", f.weaponTraining) + " weapon proficiency");
    if (!f.armorTraining.isEmpty()) out.add(String.join(", ", f.armorTraining) + " armor training");
    if (f.weaponMastery != null) out.add("Weapon Mastery: " + (rec != null ? String.valueOf(f.weaponMastery.eval(rec, lv)) : f.weaponMastery.text()) + " weapons");
    if (f.attacks != null) out.add("Attacks per Attack action: " + (rec != null ? String.valueOf(f.attacks.eval(rec, lv)) : f.attacks.text()));
    if (f.critRange < 20) out.add("Critical Hit on a " + f.critRange + "–20 with weapon attacks and Unarmed Strikes");
    if (f.hpPerLevel > 0) out.add("+" + f.hpPerLevel + " Hit Point maximum per class level");
    if (f.passiveSpeed != 0) out.add((f.passiveSpeed > 0 ? "+" : "") + f.passiveSpeed + " ft. Speed (not while wearing Heavy armor)");
    if (f.darkvision > 0) out.add("Darkvision " + f.darkvision + " ft.");
    if (!f.skills.isEmpty()) out.add("Skill proficiency: " + String.join(", ", f.skills));
    if (!f.saves.isEmpty()) out.add("Saving throw proficiency: " + String.join(", ", f.saves));
    if (!f.tools.isEmpty()) out.add("Tool proficiency: " + String.join(", ", f.tools));
    if (!f.languages.isEmpty()) out.add("Languages: " + String.join(", ", f.languages));
    if (!f.passiveResist.isEmpty()) out.add("Resistance to " + String.join(", ", f.passiveResist) + " damage");
    if (f.extraCantrips > 0) out.add("+" + f.extraCantrips + " cantrip" + (f.extraCantrips == 1 ? "" : "s") + " known");
    if (!f.skillBonusAbility.isEmpty() && !f.skillBonusSkills.isEmpty()) {
        out.add("+ " + f.skillBonusAbility + " modifier (min +1) to " + String.join(", ", f.skillBonusSkills) + " checks");
    }
    if (f.perTurn) out.add("Once per turn");
    if (f.magical) out.add("Magical");
    if (f.concentration) out.add("Requires Concentration");
    if (!f.triggers.isEmpty()) out.add("Triggers: " + String.join("; ", f.triggers));
    if (!f.condition.isEmpty()) out.add("Only when: " + FeatureSchema.conditionText(f.condition));
    if (!f.endCondition.isEmpty()) out.add("Ends early if: " + FeatureSchema.conditionText(f.endCondition));
    for (String l : f.logged) out.add("Tracked (apply it at the table): " + l);
    if (!C_NONE.equals(f.choiceKind)) {
        String n = f.choiceCount == null ? "1" : rec != null ? String.valueOf(f.choiceCount.eval(rec, lv)) : f.choiceCount.text();
        if (C_OPTIONS.equals(f.choiceKind)) {
            List<String> names = new ArrayList<>();
            for (Feature it : optionItems(f)) names.add(it.name);
            out.add("Choose " + n + " of: " + (names.isEmpty() ? "(no options yet)" : String.join(", ", names)));
        } else
        out.add("Choose " + n + " × " + f.choiceKind + (f.choiceOptions.isEmpty() ? "" : " (" + String.join(", ", f.choiceOptions) + ")"));
        if (C_FORM.equals(f.choiceKind)) {
            String cr;
            if (rec != null || f.maxCr == null || A_FIXED.equals(f.maxCr.kind)) cr = maxCrText(f, lv);
            else { // per-level table, in CR terms
                StringBuilder sb = new StringBuilder();
                int prev = -1;
                for (int i = 0; i < 20; i++) {
                    if (f.maxCr.table[i] == prev) continue;
                    prev = f.maxCr.table[i];
                    sb.append(sb.length() > 0 ? ", " : "").append(CustomAssets.CHALLENGE_RATINGS[Math.max(0, Math.min(CustomAssets.CHALLENGE_RATINGS.length - 1, prev))])
                            .append(i == 0 ? "" : " at " + (i + 1));
                }
                cr = sb.toString();
            }
            out.add("Forms: " + (f.formTypes.isEmpty() ? "any creature" : String.join(" / ", f.formTypes)) + ", CR " + cr + " or lower"
                    + (f.flyFrom <= 1 ? "" : f.flyFrom > 20 ? ", no Fly Speed" : ", Fly Speed from level " + f.flyFrom));
        }
    }
    return out;
}

// A die size that may grow: "d8", or "d8, d10 at 10, d12 at 18"
static String dieText(Amount die) {
    if (A_FIXED.equals(die.kind)) return "d" + die.value;
    if (!A_TABLE.equals(die.kind)) return "d(" + die.text() + ")";
    StringBuilder sb = new StringBuilder();
    int prev = -1;
    for (int i = 0; i < 20; i++) {
        if (die.table[i] == prev) continue;
        prev = die.table[i];
        sb.append(sb.length() > 0 ? ", " : "").append("d").append(prev).append(i == 0 ? "" : " at " + (i + 1));
    }
    return sb.toString();
}

static String summary(Feature f) {
    List<String> m = mechanics(f, null, 1, null, "");
    return String.join(" · ", m);
}

// Save DC for a feature: 8 + Proficiency Bonus + its DC ability (or the class's spellcasting ability, else WIS)
static int saveDc(Map<?, ?> rec, Feature f, String cls) {
    String ab = f.dcAbility;
    if (ab.isEmpty()) ab = SpellData.CASTING_ABILITY.getOrDefault(cls, "WIS");
    int mod = GameData.abilityModifier(CharacterStorage.recStatsMap(rec).getOrDefault(ab, 10));
    return 8 + GameData.proficiencyBonus(CharacterStorage.recLevel(rec)) + mod;
}

// Font of Magic: Sorcery Points to create a spell slot of each level (index = slot level)
static final int[] SLOT_COST = {0, 2, 3, 5, 6, 7};

// Sheet-only features that need no card (none yet); kept for homebrew that wants to hide helpers
static boolean hidden(Feature f) {
    return false;
}
}
