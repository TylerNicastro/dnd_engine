import java.util.*;
import java.util.function.Consumer;

// Runs class features in Combat straight from their schema (FeatureSchema): no feature is known by name. Every activation
// type is an event the combat host reports, every condition type has an evaluator, and every effect type has an executor,
// so a homebrew feature built from the same parts works the same way as an official one.
//
//   Events      : the host (CombatPanel, or the headless FeatureSim) calls fire(Event) at each moment the schema can
//                 name: turn start / end, rounds, Initiative, attack rolls (before the d20, after it, once it hits or
//                 misses), damage rolls, saving throws, ability checks, Hit Points about to change / changed / reaching a
//                 value, a creature dropping, conditions gained / lost, spells cast, movement, signals, combat end.
//                 Each feature whose activation matches (type, timing, who does it, who it's aimed at, its list, its
//                 number, its result), whose condition holds and whose uses / economy allow it becomes an Offer. Offers
//                 with no cost and no rest-limited uses apply at once; the rest go back to the host to ask the player.
//   Active      : features used on purpose (Active activation) are prepared with prepare(), checked with blocker() and
//                 run with apply() once the host has the player's choices (targets, damage type, points, form).
//   Effects     : instant effects (damage, healing, conditions, resources, actions, movement, signals, roll changes on
//                 the triggering event) happen at once; the rest become lasting CombatSpells.Effects carrying their
//                 schema entries (Effect.fx), with durations and the feature's end condition.
//   Modifiers   : always-on features (and auras: effects whose "who" reaches allies / enemies in an area) plus lasting
//                 effects are read by the queries (attack / save / check / Initiative modifiers, damage bonuses, AC,
//                 Speed, damage affinities, condition immunities, senses, weapon changes...). Always-on effects the sheet
//                 already applies (FeatureSchema.sheetSafe + the kinds the sheet computes) are left to the sheet.
//
// Roles while a condition is read: Self = the feature's owner; Target = the other party (the creature the owner
// attacks or is attacked by, the event's actor when the owner isn't the actor, or the chosen target of a used feature).
final class FeatureRuntime {
private FeatureRuntime() { }

static final String PC = "PC";

// The combat world. CombatPanel implements it with its board, overlays and rolls; FeatureSim with a headless grid.
interface Host {
    List<CombatPanel.Tok> creatures();
    boolean inCombat();
    int round();
    CombatPanel.Tok active();
    int distance(CombatPanel.Tok a, CombatPanel.Tok b);
    boolean canSee(CombatPanel.Tok viewer, CombatPanel.Tok target);
    int cover(CombatPanel.Tok from, CombatPanel.Tok to);         // 0 none, 1 half, 2 three-quarters, 3 total
    int light(CombatPanel.Tok t);                                // Lighting.BRIGHT / DIM / DARK
    boolean terrain(CombatPanel.Tok t, String kind);             // "Difficult Terrain", "Underwater"
    int damage(CombatPanel.Tok target, int amount, String type, CombatPanel.Tok source); // resistances applied; returns HP lost
    int heal(CombatPanel.Tok t, int amount);
    void addEffect(CombatPanel.Tok t, CombatSpells.Effect e);
    void removeEffect(CombatPanel.Tok t, CombatSpells.Effect e);
    void addCondition(CombatPanel.Tok t, String c);
    void removeCondition(CombatPanel.Tok t, String c);
    boolean hasEconomy(CombatPanel.Tok t, String economy);       // FeatureSchema.E_ACTION / E_BONUS / E_REACTION
    void spendEconomy(CombatPanel.Tok t, String economy);
    void grant(CombatPanel.Tok t, String what, int n, CombatPanel.Tok toward); // Grant Action values, V_FREE_MOVE (n = feet); toward = the other party (a reaction attack's target)
    void move(CombatPanel.Tok t, CombatPanel.Tok from, String how, int ft); // V_PUSH / V_PULL / V_MOVE_ANY / V_TELEPORT
    int[] slots(CombatPanel.Tok t);                              // live array: levels 1-9 left, [9] = Pact Magic slots
    int[] maxSlots(CombatPanel.Tok t);
    void freeCast(CombatPanel.Tok t, String key, String spell, int n);
    void shape(CombatPanel.Tok t, CombatSpells.Effect e);        // a Wild Shape effect (e.form set) was added
    void concentrate(CombatPanel.Tok t, String what);
    void endConcentration(CombatPanel.Tok t, String why);
    SaveResult save(CombatPanel.Tok who, String ability, int dc, CombatPanel.Tok source); // rolled with every modifier
    void note(String s);
    Random rng();
}

static final class SaveResult {
    boolean success;
    int natural, total;
}

static Host host;
// Test hook (FeatureSim): told about every feature use with its log line
static java.util.function.BiConsumer<Offer, String> onApply;

// ===============================================================
// Events and offers
// ===============================================================
static final String T_START = "Start of", T_MIDDLE = "Middle of", T_END = "End of", T_AFTER = "After";

static final class Event {
    String type;                     // FeatureSchema.A_* (an attack moves through Start of / End of / After, then a Damage Roll)
    String timing = "";
    CombatPanel.Tok actor, target;   // who does it, who it's aimed at
    // what's being rolled / what happened
    String kind = "";                // "attack", "save", "check", "init", "death", "conc", "damage", "heal"
    String ability = "", skill = "", condition = "", rest = "", enterExit = "", spellName = "";
    String spellSource = "";         // the spell's class (a feature's spell modifiers only touch its own class's spells)
    WeaponRules.Attack attack;
    boolean spell, melee, ranged, unarmed, opportunity, cantrip, proficient;
    int spellLevel;
    final List<String> damageTypes = new ArrayList<>();
    int natural, total, dc, number, amount, hpBefore, hpAfter;
    boolean adv, dis, success, crit, hasOutcome, movedToward;
    boolean halfOnSuccess;           // a save that halves damage on a success (Evasion reads it as Roll: Half Damage on Success)
    // what features did to it (the host reads these back)
    int bonus, acBonus, reduce, setNatural = -1, minNatural, scoreMin, rerollBonus, stayAt = -1;
    boolean advAdded, disAdded, cancelAdv, cancelDis, forceHit, negate, halve, reroll, rerollAdv, maxDice;
    final List<Extra> extra = new ArrayList<>();     // extra damage on the triggering hit / damage roll
    final List<Deferred> deferred = new ArrayList<>(); // effects waiting for the roll's result (effect.resolve); settle() runs them
    Event src;                       // the event a signal came from (its damage dice can pay a payDice cost)
    final List<String> log = new ArrayList<>();

    Event(String type) { this.type = type; }

    Event timing(String t) { timing = t; return this; }
    Event by(CombatPanel.Tok a) { actor = a; return this; }
    Event at(CombatPanel.Tok t) { target = t; return this; }
}

// An effect that waits for the roll it was triggered on to succeed or fail (effect.resolve)
static final class Deferred {
    final Offer o;
    final Map<String, Object> e;

    Deferred(Offer o, Map<String, Object> e) {
        this.o = o;
        this.e = e;
    }
}

static final class Extra {
    String label, type;
    int count, sides, bonus;
    CombatPanel.Tok target;

    Extra(String label, String type, int count, int sides, int bonus) {
        this.label = label;
        this.type = type;
        this.count = count;
        this.sides = sides;
        this.bonus = bonus;
    }
}

static final class Offer {
    CombatPanel.Tok owner;
    ClassFeatures.Active a;
    Map<String, Object> act;         // the matching activation entry
    Event ev;
    boolean auto;
    String economy = "";             // cost to pay ("" = none)
    // the player's choices (the host fills them; defaults are used otherwise)
    List<CombatPanel.Tok> targets;
    String damageType;
    int spend = -1;                  // points to spend (spendAny pools)
    final Set<String> skip = new HashSet<>(); // effect types the player left out (Lay on Hands without curing)
    String form = "";                // Wild Shape: NPC id
    int slotLevel;                   // Font of Magic: slot to create / convert
    int stored = -1;                 // Stored Rolls: index of the number used (-1 = the best one for its user)
    String option;                   // a choice made when used (choice.pickWhen = PICK_USE): the option's name
    Map<CombatPanel.Tok, Integer> shares; // targeting.split: each creature's part of the total (null = even)
    int splitTotal = -1;             // targeting.split: a total the host rolled already (-1 = rolled here)
    // results
    final List<String> log = new ArrayList<>();
    boolean applied;

    String name() { return a.f.name; }

    String text() {
        return a.f.name + (economy.isEmpty() ? "" : " (" + economy + ")") + ": " + CustomAssets.snippet(a.f.description, 140);
    }
}

// ===============================================================
// A creature's features (cached per character record)
// ===============================================================
private static final IdentityHashMap<Object, List<ClassFeatures.Active>> FEATURES = new IdentityHashMap<>();

static void clearCache() {
    synchronized (FEATURES) {
        FEATURES.clear();
    }
}

static List<ClassFeatures.Active> features(CombatPanel.Tok t) {
    if (t == null || !PC.equals(t.kind) || t.source == null) return Collections.emptyList();
    List<ClassFeatures.Active> c;
    synchronized (FEATURES) {
        c = FEATURES.get(t.source);
    }
    if (c == null) {
        List<ClassFeatures.Active> out = new ArrayList<>();
        for (ClassFeatures.Active a : ClassFeatures.active(t.source)) if (ClassFeatures.K_FEATURE.equals(a.f.kind) && a.f.json != null) out.add(a);
        c = Collections.unmodifiableList(out);
        synchronized (FEATURES) {
            FEATURES.put(t.source, c);
        }
    }
    // options of a choice made when used (Starry Form's constellations): only the one picked for this token is in force
    boolean any = false;
    for (ClassFeatures.Active a : c) if (a.parent != null && a.parent.f.pickUse) { any = true; break; }
    if (!any) return c;
    List<ClassFeatures.Active> out = new ArrayList<>();
    for (ClassFeatures.Active a : c) {
        if (a.parent != null && a.parent.f.pickUse && !a.f.name.equalsIgnoreCase(t.featurePicks.get(a.parent.key()))) continue;
        out.add(a);
    }
    return out;
}

// The options a choice-when-used feature offers (its items), and the one in force for a token ("" = none yet)
static List<String> pickOptions(ClassFeatures.Active a) {
    List<String> out = new ArrayList<>();
    if (a != null && a.f.pickUse) for (ClassFeatures.Feature it : ClassFeatures.optionItems(a.f)) out.add(it.name);
    return out;
}

static String picked(CombatPanel.Tok t, ClassFeatures.Active a) {
    String s = t.featurePicks.get(a.key());
    return s == null ? "" : s;
}

// Features whose pick the token may change now (at the start of its turn): a choice-when-used feature with a re-pick
// level it has reached, while that feature's lasting effect is on
static List<ClassFeatures.Active> repicks(CombatPanel.Tok t) {
    List<ClassFeatures.Active> out = new ArrayList<>();
    if (t == null || t.source == null) return out;
    for (ClassFeatures.Active a : ClassFeatures.active(t.source)) {
        if (!a.f.pickUse || a.f.repickLevel <= 0 || a.clsLevel < a.f.repickLevel) continue;
        for (CombatSpells.Effect e : t.effects) if (e.feature && e.key.equals(a.key())) { out.add(a); break; }
    }
    return out;
}

static void setPick(CombatPanel.Tok t, ClassFeatures.Active a, String option) {
    if (option == null || option.isEmpty()) return;
    t.featurePicks.put(a.key(), option);
    if (host != null) host.note(t.label + "'s " + a.f.name + ": " + option + ".");
}

static List<Map<String, Object>> acts(ClassFeatures.Active a) { return FeatureSchema.entries(a.f.json, "activations"); }
static List<Map<String, Object>> effects(ClassFeatures.Active a) { return FeatureSchema.entries(a.f.json, "effects"); }
static List<Map<String, Object>> cond(ClassFeatures.Active a) { return FeatureSchema.entries(a.f.json, "condition"); }
static Map<String, Object> uses(ClassFeatures.Active a) { return FeatureSchema.map(a.f.json.get("uses")); }
static Map<String, Object> duration(ClassFeatures.Active a) { return FeatureSchema.map(a.f.json.get("duration")); }

static boolean isPassive(ClassFeatures.Active a) {
    List<Map<String, Object>> l = acts(a);
    if (l.isEmpty()) return true;
    for (Map<String, Object> x : l) if (FeatureSchema.A_PASSIVE.equals(x.get("type"))) return true;
    return false;
}

static Map<String, Object> activeEntry(ClassFeatures.Active a) {
    for (Map<String, Object> x : acts(a)) if (FeatureSchema.A_ACTIVE.equals(x.get("type"))) return x;
    return null;
}

static boolean hasTrigger(ClassFeatures.Active a, String type) {
    for (Map<String, Object> x : acts(a)) if (type.equals(x.get("type"))) return true;
    return false;
}

static CombatPanel.Tok byUid(String uid) {
    if (host == null || uid == null) return null;
    for (CombatPanel.Tok t : host.creatures()) if (t.uid.equals(uid)) return t;
    return null;
}

static ClassFeatures.Active featureByKey(CombatPanel.Tok owner, String key) {
    for (ClassFeatures.Active a : features(owner)) if (a.key().equals(key)) return a;
    return null;
}

static boolean ally(CombatPanel.Tok a, CombatPanel.Tok b) {
    return a == b || (a != null && b != null && a.team >= 0 && a.team == b.team);
}

static boolean alive(CombatPanel.Tok t) {
    return t != null && !t.dead && t.hp > 0;
}

static int statMod(CombatPanel.Tok t, String ab) {
    if (t == null || t.source == null) return 0;
    return CombatSpells.abilityMod(t.source, PC.equals(t.kind), ab);
}

// ===============================================================
// Conditions
// ===============================================================
static final class Ctx {
    CombatPanel.Tok owner, bearer, other;
    ClassFeatures.Active a;
    int lv = 1;
    Event ev;
    CombatSpells.Effect fx;
    boolean lenientTarget;           // a used feature's blocker: conditions about its Target are checked per target later

    Ctx(CombatPanel.Tok owner, CombatPanel.Tok other, ClassFeatures.Active a, Event ev) {
        this.owner = owner;
        this.bearer = owner;
        this.other = other;
        this.a = a;
        this.lv = a == null ? 1 : a.clsLevel;
        this.ev = ev;
    }

    Map<?, ?> rec() { return owner == null ? null : owner.source; }
}

// The other party of an event, seen from the feature's owner
static CombatPanel.Tok otherParty(CombatPanel.Tok owner, Event ev) {
    if (ev == null) return null;
    if (ev.actor != null && ev.actor != owner) return ev.actor;
    return ev.target;
}

// A condition list: items joined by AND / OR / NOT / brackets (two items in a row read as AND; NOT binds tightest, then AND)
static boolean test(List<Map<String, Object>> list, Ctx c) {
    if (list == null || list.isEmpty()) return true;
    int[] pos = {0};
    boolean r = orExpr(list, pos, c);
    return r;
}

private static boolean orExpr(List<Map<String, Object>> l, int[] p, Ctx c) {
    boolean v = andExpr(l, p, c);
    while (p[0] < l.size() && "OR".equals(l.get(p[0]).get("op"))) {
        p[0]++;
        boolean r = andExpr(l, p, c);
        v = v || r;
    }
    return v;
}

private static boolean andExpr(List<Map<String, Object>> l, int[] p, Ctx c) {
    boolean v = notExpr(l, p, c);
    while (p[0] < l.size()) {
        Object op = l.get(p[0]).get("op");
        if ("OR".equals(op) || ")".equals(op)) break;
        if ("AND".equals(op)) p[0]++;
        boolean r = notExpr(l, p, c);
        v = v && r;
    }
    return v;
}

private static boolean notExpr(List<Map<String, Object>> l, int[] p, Ctx c) {
    if (p[0] >= l.size()) return true;
    Map<String, Object> m = l.get(p[0]);
    Object op = m.get("op");
    if ("NOT".equals(op)) {
        p[0]++;
        return !notExpr(l, p, c);
    }
    if ("(".equals(op)) {
        p[0]++;
        boolean v = orExpr(l, p, c);
        if (p[0] < l.size() && ")".equals(l.get(p[0]).get("op"))) p[0]++;
        return v;
    }
    if (op != null) { // a stray AND / OR / ")"
        p[0]++;
        return true;
    }
    p[0]++;
    return item(m, c);
}

// The creatures a role names, seen from the context's owner
static List<CombatPanel.Tok> resolve(List<String> roles, Map<?, ?> e, Ctx c, boolean awakeOnly) {
    List<CombatPanel.Tok> out = new ArrayList<>();
    Map<String, Object> w = FeatureSchema.map(e.get("who"));
    if (roles.isEmpty()) roles = Collections.singletonList("Self");
    for (String r : roles) {
        switch (r) {
            case "Self": if (c.owner != null) out.add(c.owner); break;
            case "Target":
                if (c.other != null) out.add(c.other);
                break;
            case "Actor":
                if (c.ev != null && c.ev.actor != null) out.add(c.ev.actor);
                break;
            case "Aimed At":
                if (c.ev != null && c.ev.target != null) out.add(c.ev.target);
                break;
            case "Any Ally": case "Any Enemy": case "Any Creature": {
                if (host == null) break;
                List<String> names = FeatureSchema.sub(w, "Any Creature");
                for (CombatPanel.Tok t : host.creatures()) {
                    if (t == c.owner || !alive(t)) continue;
                    if (awakeOnly && CombatConditions.incapacitated(t.conditions)) continue;
                    if ("Any Ally".equals(r) && !ally(c.owner, t)) continue;
                    if ("Any Enemy".equals(r) && ally(c.owner, t)) continue;
                    if ("Any Creature".equals(r) && !names.isEmpty() && !names.contains(t.sourceName)) continue;
                    out.add(t);
                }
                break;
            }
            case "Marked Creature": {
                int id = FeatureSchema.subNum(w, "Marked Creature", 0);
                if (host == null) break;
                for (CombatPanel.Tok t : host.creatures()) if (markedBy(t, c.owner, id)) out.add(t);
                break;
            }
            default:
        }
    }
    return out;
}

static boolean markedBy(CombatPanel.Tok t, CombatPanel.Tok owner, int id) {
    if (t == null || owner == null) return false;
    for (CombatSpells.Effect e : t.effects) if (e.feature && e.mark == id && e.caster.equals(owner.uid)) return true;
    return false;
}

static boolean cmp(int a, String op, int b) {
    switch (op == null ? ">=" : op) {
        case "=": return a == b;
        case "≠": return a != b;
        case "<": return a < b;
        case "<=": return a <= b;
        case ">": return a > b;
        default: return a >= b;
    }
}

static boolean item(Map<String, Object> e, Ctx c) {
    String type = CustomAssets.str(e, "type");
    List<String> vals = FeatureSchema.values(e);
    switch (type) {
        case FeatureSchema.C_PRECEDED: return preceded(e, c);
        case FeatureSchema.C_DAMAGE: {
            if (c.ev == null) return false;
            for (String d : c.ev.damageTypes) if (vals.contains(DamageRules.normalizeType(d)) || vals.contains(d)) return true;
            return false;
        }
        case FeatureSchema.C_ATTACK: return attackKind(e, vals, c.ev);
        case FeatureSchema.C_ADV: {
            if (c.ev == null) return false;
            boolean adv = (c.ev.adv || c.ev.advAdded) && !(c.ev.dis || c.ev.disAdded) && !c.ev.cancelAdv;
            boolean dis = (c.ev.dis || c.ev.disAdded) && !(c.ev.adv || c.ev.advAdded);
            for (String v : vals) {
                if (FeatureSchema.V_HAS_ADV.equals(v) && adv) return true;
                if ("Has Disadvantage".equals(v) && dis) return true;
                if ("Neither (Normal Roll)".equals(v) && !adv && !dis) return true;
            }
            return false;
        }
        case FeatureSchema.C_ROLL: {
            if (c.ev == null) return false;
            String op = CustomAssets.str(e, "cmp");
            for (String v : vals) {
                int n = FeatureSchema.subNum(e, v, CustomAssets.intVal(e, "number", 0));
                if ("Specific Dice Roll".equals(v) && cmp(c.ev.setNatural > 0 ? c.ev.setNatural : c.ev.natural, op, n)) return true;
                if ("Total".equals(v) && cmp(c.ev.total + c.ev.bonus, op, n)) return true;
                if ("Roll Succeeded".equals(v) && c.ev.hasOutcome && c.ev.success) return true;
                if ("Roll Failed".equals(v) && c.ev.hasOutcome && !c.ev.success) return true;
                if ("Half Damage on Success".equals(v) && c.ev.halfOnSuccess) return true;
            }
            return false;
        }
        case FeatureSchema.C_ENV: {
            if (host == null) return false;
            List<CombatPanel.Tok> who = resolve(FeatureSchema.actors(e), e, c, false);
            if (who.isEmpty() && c.owner != null) who = Collections.singletonList(c.owner);
            for (CombatPanel.Tok t : who) for (String v : vals) if (host.terrain(t, v)) return true;
            return false;
        }
        case FeatureSchema.C_DIST: {
            List<String> roles = FeatureSchema.actors(e);
            int n = CustomAssets.intVal(e, "number", 5);
            String op = CustomAssets.str(e, "cmp");
            if (host == null) return false;
            if (roles.size() >= 2) {
                List<CombatPanel.Tok> as = resolve(Collections.singletonList(roles.get(0)), e, c, true);
                List<CombatPanel.Tok> bs = resolve(roles.subList(1, roles.size()), e, c, true);
                for (CombatPanel.Tok x : as) for (CombatPanel.Tok y : bs) if (x != y && cmp(host.distance(x, y), op, n)) return true;
                return false;
            }
            for (CombatPanel.Tok x : resolve(roles, e, c, true)) if (c.owner != null && cmp(x == c.owner ? 0 : host.distance(c.owner, x), op, n)) return true;
            return false;
        }
        default:
    }
    List<CombatPanel.Tok> who = resolve(FeatureSchema.actors(e), e, c, false);
    if (c.lenientTarget && FeatureSchema.actors(e).contains("Target") && c.other == null) return true;
    for (CombatPanel.Tok x : who) if (on(type, e, vals, x, c)) return true;
    return false;
}

private static boolean attackKind(Map<String, Object> e, List<String> vals, Event ev) {
    if (ev == null || (ev.attack == null && !ev.spell)) return false;
    WeaponRules.Attack a = ev.attack;
    boolean weapon = !ev.spell && a != null;
    boolean unarmed = ev.unarmed || (a != null && CombatPanel.isUnarmed(a));
    boolean melee = ev.melee || (a != null && a.melee && !ev.ranged);
    for (String v : vals) {
        switch (v) {
            case FeatureSchema.V_MELEE_ATTACK: if (weapon && melee) return true; break;
            case "Ranged Weapon Attack": if (weapon && !melee) return true; break;
            case "Melee Spell Attack": if (ev.spell && ev.attack != null && melee) return true; break;
            case "Ranged Spell Attack": if (ev.spell && ev.attack != null && !melee) return true; break;
            case "Unarmed Strike": if (unarmed) return true; break;
            case "Saving Throw Spell": if (ev.spell && ev.attack == null) return true; break;
            case "Cantrip": if (ev.spell && ev.cantrip) return true; break;
            case "Leveled Spell": if (ev.spell && !ev.cantrip && ev.spellLevel >= Math.max(1, FeatureSchema.subNum(e, v, 1))) return true; break;
            case FeatureSchema.V_WEAPON_ATTACK: if (weapon) return true; break;
            case FeatureSchema.V_OPPORTUNITY: if (ev.opportunity) return true; break;
            case FeatureSchema.V_SPELL_ATTACK_TYPE: if (ev.spell && ev.attack != null) return true; break;
            case "Specific Spell": if (ev.spell && FeatureSchema.sub(e, v).contains(ev.spellName)) return true; break;
            case FeatureSchema.V_SCHOOL: {
                Spell sp = ev.spell ? SpellData.lookup(ev.spellName) : null;
                if (sp != null) for (String s : FeatureSchema.sub(e, v)) if (s.equalsIgnoreCase(sp.school)) return true;
                break;
            }
            case FeatureSchema.V_USES_ABILITY: {
                List<String> abs = FeatureSchema.abbrs(FeatureSchema.sub(e, v));
                String ab = a != null ? a.ability : ev.ability;
                if (abs.isEmpty() || abs.contains(ab)) return true;
                break;
            }
            default:
        }
    }
    return false;
}

// One condition item checked on one creature
private static boolean on(String type, Map<String, Object> e, List<String> vals, CombatPanel.Tok x, Ctx c) {
    if (x == null) return false;
    boolean pc = PC.equals(x.kind);
    Map<?, ?> rec = x.source;
    String op = CustomAssets.str(e, "cmp");
    int n = CustomAssets.intVal(e, "number", 0);
    switch (type) {
        case FeatureSchema.C_HAS:
            for (String v : vals) {
                if ("Concentration".equals(v) && !x.concentration.isEmpty()) return true;
                if ("Concentrating On".equals(v)) {
                    if (FeatureSchema.sub(e, v).contains(x.concentration)) return true;
                    continue;
                }
                if ("Asset Condition".equals(v)) {
                    for (String s : FeatureSchema.sub(e, v)) if (hasCond(x, s)) return true;
                    continue;
                }
                if (hasCond(x, v)) return true;
                if ("Incapacitated".equals(v) && CombatConditions.incapacitated(x.conditions)) return true;
            }
            return false;
        case FeatureSchema.C_EQUIP:
            for (String v : vals) if (equipped(x, v, e, c)) return true;
            return false;
        case FeatureSchema.C_PROF:
            if (!pc || rec == null) return false;
            for (String v : vals) if (proficient(rec, v, e)) return true;
            return false;
        case FeatureSchema.C_SCORE: {
            if (rec == null) return false;
            Map<String, Integer> st = pc ? CharacterStorage.recStatsMap(rec) : CustomAssets.abilities(rec);
            for (String v : vals) if (cmp(st.getOrDefault(FeatureSchema.abbr(v), 10), op, n)) return true;
            return false;
        }
        case FeatureSchema.C_HP: {
            boolean pct = CustomAssets.bool(e, "percent");
            for (String v : vals) {
                int hp = "Temporary".equals(v) ? x.tempHp : "Max".equals(v) ? x.maxHp : x.hp;
                if (pct && !"Max".equals(v)) hp = x.maxHp <= 0 ? 0 : (int) Math.floor(hp * 100.0 / x.maxHp);
                if (cmp(hp, op, n)) return true;
            }
            if (vals.isEmpty()) return cmp(x.hp, op, n);
            return false;
        }
        case FeatureSchema.C_RES:
            for (String v : vals) {
                if (FeatureSchema.V_SLOTS.equals(v) || "Spell Slots".equals(v)) {
                    int sum = 0;
                    if (host != null) for (int s : host.slots(x)) sum += s;
                    if (cmp(sum, op, n)) return true;
                } else {
                    for (String r : FeatureSchema.sub(e, v)) if (cmp(resourceLeft(x, r), op, n)) return true;
                }
            }
            return false;
        case FeatureSchema.C_LEVEL: {
            int lv;
            if (x == c.owner && c.a != null) lv = c.a.clsLevel;
            else if (pc) lv = CharacterStorage.recLevel(rec);
            else lv = (int) Math.floor(BeastData.crValue(CustomAssets.str(rec, "cr")));
            return cmp(lv, op, n);
        }
        case FeatureSchema.C_TYPE: {
            String t = CombatSpells.creatureType(rec, pc);
            for (String v : vals) if (t != null && t.toLowerCase().contains(v.toLowerCase())) return true;
            return false;
        }
        case FeatureSchema.C_SIZE:
            return vals.contains(x.sizeName);
        case FeatureSchema.C_COVER: {
            if (host == null) return false;
            CombatPanel.Tok from = x == c.other ? c.owner : c.other;
            int cv = from == null ? 0 : host.cover(from, x);
            String[] names = {"No Cover", "Half Cover", "Three-Quarters Cover", "Total Cover"};
            return vals.contains(names[Math.max(0, Math.min(3, cv))]);
        }
        case FeatureSchema.C_LIGHT: {
            if (host == null) return false;
            int l = host.light(x);
            String name = l >= Lighting.DARK ? "Darkness" : l == Lighting.DIM ? "Dim Light" : "Bright Light";
            return vals.contains(name);
        }
        case FeatureSchema.C_VIS: {
            if (host == null) return false;
            CombatPanel.Tok viewer = x == c.owner ? c.other : c.owner;
            for (String v : vals) {
                switch (v) {
                    case "Has Line of Sight": if (viewer != null && host.canSee(c.owner == x ? x : c.owner, c.owner == x ? viewer : x)) return true; break;
                    case "Hidden / Unseen": if (viewer != null && !host.canSee(viewer, x)) return true; break;
                    case "Clear / Unobscured": if (host.light(x) == Lighting.BRIGHT) return true; break;
                    case "Lightly Obscured": if (host.light(x) == Lighting.DIM) return true; break;
                    case "Heavily Obscured": if (host.light(x) >= Lighting.DARK) return true; break;
                    default:
                }
            }
            return false;
        }
        case FeatureSchema.C_MOVE:
            for (String v : vals) {
                switch (v) {
                    case "Standing": if (!hasCond(x, "Prone")) return true; break;
                    case "Prone": if (hasCond(x, "Prone")) return true; break;
                    case "Moving": if (x.movedFt > 0) return true; break;
                    case "Flying": if (speedOf(x, FeatureSchema.V_FLY) > 0) return true; break;
                    case "Swimming": if (host != null && host.terrain(x, "Underwater")) return true; break;
                    case FeatureSchema.V_STRAIGHT: if (cmp(x.straightFt, subCmp(e, v), FeatureSchema.subNum(e, v, 5))) return true; break;
                    case FeatureSchema.V_TOWARD: if (c.ev != null && FeatureSchema.A_MOVE.equals(c.ev.type)
                            && x == c.ev.actor && c.ev.movedToward) return true; break;
                    case "Adjacent to Ally (within 5 ft)":
                        if (host != null) for (CombatPanel.Tok o : host.creatures()) {
                            if (o != x && alive(o) && ally(o, x) && !CombatConditions.incapacitated(o.conditions) && host.distance(o, x) <= 5) return true;
                        }
                        break;
                    case "No Other Creatures Within 5 ft": {
                        boolean any = false;
                        if (host != null) for (CombatPanel.Tok o : host.creatures()) if (o != x && alive(o) && host.distance(o, x) <= 5) any = true;
                        if (!any) return true;
                        break;
                    }
                    default:
                }
            }
            return false;
        case FeatureSchema.C_ACTIONS:
            for (String v : vals) {
                if (FeatureSchema.V_MOVEMENT.equals(v)) {
                    if (cmp(x.movedFt, subCmp(e, v), FeatureSchema.subNum(e, v, 1))) return true;
                } else if (x.turnActions.contains(v)) return true;
            }
            return false;
        case FeatureSchema.C_EVENT:
            for (String v : vals) if (eventSince(x, v, c.fx)) return true;
            return false;
        case FeatureSchema.C_EFFECT: {
            boolean mine = vals.contains(FeatureSchema.V_BY_YOU);
            List<String> feats = FeatureSchema.sub(e, FeatureSchema.V_AT_FEATURE), spells = FeatureSchema.sub(e, FeatureSchema.V_AT_SPELL);
            int mark = vals.contains(FeatureSchema.V_AT_MARK) ? FeatureSchema.subNum(e, FeatureSchema.V_AT_MARK, 0) : -1;
            for (CombatSpells.Effect fx : x.effects) {
                if (mine && (c.owner == null || !fx.caster.equals(c.owner.uid))) continue;
                if (vals.contains(FeatureSchema.V_AT_FEATURE) && fx.feature && (feats.isEmpty() || feats.contains(fx.spell))) return true;
                if (vals.contains(FeatureSchema.V_AT_SPELL) && !fx.feature && (spells.isEmpty() || spells.contains(fx.spell))) return true;
                if (mark >= 0 && fx.feature && fx.mark == mark) return true;
            }
            return false;
        }
        case FeatureSchema.C_IS:
            for (String v : vals) {
                if (FeatureSchema.V_IS_YOU.equals(v) && x == c.owner) return true;
                if (FeatureSchema.V_IS_ALLY.equals(v) && x != c.owner && ally(c.owner, x)) return true;
                if (FeatureSchema.V_IS_ENEMY.equals(v) && !ally(c.owner, x)) return true;
            }
            return false;
        case FeatureSchema.C_TURN:
            for (String v : vals) {
                if (FeatureSchema.V_THEIR_TURN.equals(v) && host != null && host.active() == x) return true;
                if (FeatureSchema.V_FIRST_ROUND.equals(v) && host != null && host.round() <= 1) return true;
                if (FeatureSchema.V_NOT_ACTED.equals(v) && !x.tookTurn) return true;
            }
            return false;
        default:
            return false;
    }
}

private static String subCmp(Map<String, Object> e, String value) {
    Object s = e.get("subCmps");
    String c = s instanceof Map ? CustomAssets.str((Map<?, ?>) s, value) : "";
    return c.isEmpty() ? ">=" : c;
}

static boolean hasCond(CombatPanel.Tok t, String c) {
    for (String s : t.conditions) if (s.equalsIgnoreCase(c)) return true;
    return false;
}

// Equipped / Wielding for one creature (the attack being made counts first)
private static boolean equipped(CombatPanel.Tok x, String v, Map<String, Object> e, Ctx c) {
    boolean pc = PC.equals(x.kind);
    Map<?, ?> rec = x.source;
    WeaponRules.Attack atk = c.ev != null && c.ev.actor == x ? c.ev.attack : null;
    WeaponEntry w = atk != null ? atk.weapon : null;
    List<WeaponEntry> held = new ArrayList<>();
    if (w != null) held.add(w);
    else if (pc && rec != null) {
        WeaponRules.Hands h = WeaponRules.hands(heldRec(x));
        WeaponEntry m = WeaponData.find(h.main), o = WeaponData.find(h.off);
        if (m != null) held.add(m);
        if (o != null) held.add(o);
    }
    switch (v) {
        case FeatureSchema.V_NO_ARMOR: return pc && rec != null && !ClassFeatures.wearsArmor(rec);
        case "Light Armor": case "Medium Armor": case FeatureSchema.V_HEAVY: return pc && rec != null && armorCategory(rec).equals(v);
        case FeatureSchema.V_SHIELD: {
            if (!pc || rec == null) return false;
            WeaponRules.Hands h = WeaponRules.hands(heldRec(x));
            return WeaponRules.isShield(h.main) || WeaponRules.isShield(h.off);
        }
        case "Unarmed":
            if (atk != null) return CombatPanel.isUnarmed(atk);
            return held.isEmpty();
        case "Spellcasting Focus":
            if (!pc || rec == null) return false;
            for (String it : CharacterStorage.recList(rec, "equipment")) {
                String s = it.toLowerCase();
                if (s.contains("focus") || s.contains("holy symbol") || s.contains("wand") || s.contains("staff") || s.contains("rod")
                        || s.contains("orb") || s.contains("crystal") || s.contains("totem") || s.contains("instrument")) return true;
            }
            return false;
        case "Asset Item":
            if (!pc || rec == null) return false;
            for (String it : FeatureSchema.sub(e, v)) for (String eq : CharacterStorage.recList(rec, "equipment")) if (GameData.stripEquipmentCount(eq).equalsIgnoreCase(it)) return true;
            return false;
        default:
    }
    for (WeaponEntry we : held) {
        switch (v) {
            case "Simple Weapon": if (we.simple) return true; break;
            case "Martial Weapon": if (!we.simple) return true; break;
            case "Melee Weapon": if (we.melee) return true; break;
            case FeatureSchema.V_RANGED: if (!we.melee) return true; break;
            case FeatureSchema.V_FINESSE: if (we.finesse()) return true; break;
            case "Heavy Weapon": if (we.has("Heavy")) return true; break;
            case "Light Weapon": if (we.has("Light")) return true; break;
            case "Two-Handed Weapon": if (we.has("Two-Handed")) return true; break;
            case "Versatile Weapon": if (we.has("Versatile")) return true; break;
            case "Thrown Weapon": if (we.thrown()) return true; break;
            default:
        }
    }
    // a melee attack with a thrown weapon at range counts as ranged
    if (FeatureSchema.V_RANGED.equals(v) && atk != null && c.ev != null && c.ev.ranged) return true;
    return false;
}

static Map<?, ?> heldRec(CombatPanel.Tok t) {
    if (t.source == null || t.hands == null) return t.source;
    Map<Object, Object> copy = new LinkedHashMap<>(t.source);
    copy.put("hands", t.hands);
    return copy;
}

private static String armorCategory(Map<?, ?> rec) {
    for (String e : CharacterStorage.recList(rec, "equipment")) {
        String n = GameData.stripEquipmentCount(e);
        GameData.ArmorInfo info = GameData.ARMOR_AC.get(n);
        if (info == null || info.isShield) continue;
        if (info.maxDexBonus == 0) return FeatureSchema.V_HEAVY;
        if (info.maxDexBonus == 2) return "Medium Armor";
        return "Light Armor";
    }
    return "";
}

private static boolean proficient(Map<?, ?> rec, String v, Map<String, Object> e) {
    switch (v) {
        case "Light Armor": case "Medium Armor": case "Heavy Armor": case "Shields": {
            String k = v.replace(" Armor", "");
            return ClassFeatures.armorTraining(rec).contains(k) || classArmor(rec).contains(k);
        }
        case "Simple Weapons": case "Martial Weapons": {
            WeaponEntry probe = null;
            for (WeaponEntry w : WeaponData.WEAPON_DB.weapons) if (w.simple != "Martial Weapons".equals(v)) { probe = w; break; }
            return probe != null && WeaponRules.proficient(rec, probe);
        }
        case "Skill":
            for (String s : FeatureSchema.sub(e, v)) if (CharacterStorage.recSkillProficiencies(rec).contains(s)) return true;
            return false;
        case "Saving Throw":
            for (String s : FeatureSchema.abbrs(FeatureSchema.sub(e, v))) if (ClassData.saveProficiencies(rec).contains(s)) return true;
            return false;
        case "Asset Tool":
            for (String s : FeatureSchema.sub(e, v)) if (ClassFeatures.toolSources(rec).containsKey(s) || CharacterStorage.recList(rec, "toolProficiencies").contains(s)) return true;
            return false;
        default:
            return false;
    }
}

private static List<String> classArmor(Map<?, ?> rec) {
    List<String> out = new ArrayList<>();
    Map<String, Object> ca = ClassData.get(CharacterStorage.recStr(rec, "characterClass"));
    if (ca != null) out.addAll(CustomAssets.list(ca, "armorTraining"));
    return out;
}

// ---- Event Since Your Last Turn: counters on the creature, measured from its last turn end (and the effect's start) ----
static void count(CombatPanel.Tok t, String event) {
    if (t == null) return;
    t.events.merge(event, 1, Integer::sum);
}

static boolean eventSince(CombatPanel.Tok x, String event, CombatSpells.Effect fx) {
    int now = x.events.getOrDefault(event, 0);
    int base = x.eventsBase.getOrDefault(event, 0);
    if (fx != null) base = Math.max(base, fx.base.getOrDefault(x.uid + "|" + event, 0));
    return now > base;
}

// ---- Preceded By: an earlier moment (this round or the last) when the prior condition held, not interrupted since ----
private static final List<Object[]> HISTORY = new ArrayList<>(); // {Event, round}

private static void remember(Event ev) {
    if (host == null) return;
    HISTORY.add(new Object[]{ev, host.round()});
    while (!HISTORY.isEmpty() && (Integer) HISTORY.get(0)[1] < host.round() - 1) HISTORY.remove(0);
    if (HISTORY.size() > 400) HISTORY.remove(0);
}

private static boolean preceded(Map<String, Object> e, Ctx c) {
    List<Map<String, Object>> prior = FeatureSchema.entries(e, "prior"), unless = FeatureSchema.entries(e, "interruptedBy");
    if (prior.isEmpty()) return false;
    for (int i = HISTORY.size() - 1; i >= 0; i--) {
        Event past = (Event) HISTORY.get(i)[0];
        if (past == c.ev) continue;
        Ctx pc = new Ctx(c.owner, otherParty(c.owner, past), c.a, past);
        if (!unless.isEmpty() && test(unless, pc)) return false;
        if (test(prior, pc)) return true;
    }
    return false;
}

// ===============================================================
// Uses: rest pools (the sheet's, copied to Tok.featureUses) and pools that refill each turn / round / Initiative
// ===============================================================
static boolean limited(ClassFeatures.Active a) {
    return CustomAssets.bool(uses(a), "limited");
}

static boolean perTurnPool(ClassFeatures.Active a) {
    return limited(a) && a.f.perTurn;
}

// The feature (or Class Resource) whose uses `a` spends: itself, or the one its "Spend from" names
static ClassFeatures.Active poolOwner(CombatPanel.Tok t, ClassFeatures.Active a) {
    if (a.f.shareWith.isEmpty()) return a;
    for (ClassFeatures.Active o : allActives(t)) if (o.cls.equals(a.cls) && o.f.name.equalsIgnoreCase(a.f.shareWith) && (o.f.uses != null || perTurnPool(o))) return o;
    return null;
}

static String poolKey(CombatPanel.Tok t, ClassFeatures.Active a) {
    if (!limited(a)) return "";
    ClassFeatures.Active o = poolOwner(t, a);
    if (o == null) return "";
    if (perTurnPool(o)) return "turn:" + o.key();
    return o.f.uses != null ? o.key() : "";
}

private static List<ClassFeatures.Active> allActives(CombatPanel.Tok t) {
    return t.source == null ? Collections.<ClassFeatures.Active>emptyList() : ClassFeatures.active(t.source);
}

static int maxUses(CombatPanel.Tok t, ClassFeatures.Active a) {
    if (!limited(a)) return -1;
    ClassFeatures.Active o = poolOwner(t, a);
    if (o == null) return 0;
    if (perTurnPool(o)) {
        ClassFeatures.Amount m = ClassFeatures.Amount.of(uses(o).get("max"));
        return m == null ? 1 : Math.max(0, m.eval(t.source, o.clsLevel));
    }
    return ClassFeatures.maxUses(o, t.source);
}

// Uses left (-1 = unlimited)
static int usesLeft(CombatPanel.Tok t, ClassFeatures.Active a) {
    if (!limited(a)) return -1;
    String k = poolKey(t, a);
    if (k.isEmpty()) return 0;
    Integer v = t.featureUses.get(k);
    if (v == null) {
        v = maxUses(t, a);
        t.featureUses.put(k, v);
    }
    return v;
}

static String turnKey() {
    return host == null ? "" : host.round() + ":" + (host.active() == null ? "" : host.active().uid);
}

static int cost(ClassFeatures.Active a) {
    return limited(a) ? Math.max(0, CustomAssets.intVal(uses(a), "cost", 1)) : 0;
}

static boolean canPay(CombatPanel.Tok t, ClassFeatures.Active a) {
    if (CustomAssets.bool(uses(a), "oncePerTurn") && host != null && turnKey().equals(t.featureTurn.get(a.key()))) return false;
    int left = usesLeft(t, a);
    if (left < 0) return true;
    return CustomAssets.bool(uses(a), "spendAny") ? left > 0 : left >= cost(a);
}

static void spendUses(CombatPanel.Tok t, ClassFeatures.Active a, int n) {
    if (!limited(a) || n <= 0) return;
    String k = poolKey(t, a);
    if (k.isEmpty()) return;
    int before = usesLeft(t, a);
    t.featureUses.put(k, Math.max(0, before - n));
    resourceChanged(t, k, before, t.featureUses.get(k));
}

// Uses left in a named pool of the owner (a Class Resource or a feature with uses)
static int resourceLeft(CombatPanel.Tok t, String name) {
    ClassFeatures.Active o = poolByName(t, name);
    if (o == null) return 0;
    Integer v = t.featureUses.get(o.key());
    return v == null ? ClassFeatures.maxUses(o, t.source) : v;
}

static ClassFeatures.Active poolByName(CombatPanel.Tok t, String name) {
    if (t == null || t.source == null) return null;
    for (ClassFeatures.Active a : allActives(t)) if (a.f.name.equalsIgnoreCase(name) && a.f.uses != null) return a;
    return null;
}

private static void setPool(CombatPanel.Tok t, ClassFeatures.Active o, int v) {
    int max = ClassFeatures.maxUses(o, t.source);
    int before = t.featureUses.containsKey(o.key()) ? t.featureUses.get(o.key()) : max;
    int now = Math.max(0, Math.min(max, v));
    t.featureUses.put(o.key(), now);
    resourceChanged(t, o.key(), before, now);
}

private static void resourceChanged(CombatPanel.Tok t, String key, int before, int now) {
    if (before == now || host == null || !host.inCombat()) return;
    Event ev = new Event(FeatureSchema.A_RES_CHANGE).by(t);
    ev.amount = now - before;
    ev.number = now;
    ev.condition = key;
    fireQuiet(ev);
    Event v = new Event(FeatureSchema.A_RES_VALUE).by(t);
    v.number = now;
    v.amount = now - before;
    v.condition = key;
    fireQuiet(v);
}

// Refill per-turn / per-round / Initiative / signal pools whose replenish rules match `when`
static void refill(CombatPanel.Tok t, String when, int number) {
    for (ClassFeatures.Active a : features(t)) {
        if (!limited(a)) continue;
        for (FeatureSchema.Rule r : FeatureSchema.rules(uses(a).get("replenish"))) {
            if (!r.when.contains(when)) continue;
            if (FeatureSchema.RP_ROUNDS.equals(when) && (number - 1) % Math.max(1, r.every) != 0) continue;
            if (FeatureSchema.RP_SIGNAL.equals(when) && r.signal != number) continue;
            String k = poolKey(t, a);
            if (k.isEmpty()) continue;
            int max = maxUses(t, a);
            int now = r.amount == null ? max : Math.min(max, usesLeft(t, a) + Math.max(0, r.amount.eval(t.source, a.clsLevel)));
            t.featureUses.put(k, now);
        }
    }
}

private static Map<String, Object> firstRule(ClassFeatures.Active a) {
    Object o = uses(a).get("replenish");
    if (o instanceof List) for (Object x : (List<?>) o) if (x instanceof Map) return FeatureSchema.map(x);
    return new LinkedHashMap<>();
}

// ===============================================================
// Always-on modifiers: passive features, auras, lasting effects
// ===============================================================
static final class Mod {
    Map<String, Object> e;
    CombatPanel.Tok owner, bearer;
    ClassFeatures.Active a;
    CombatSpells.Effect fx;
    List<Map<String, Object>> cond = Collections.emptyList();
    int lv = 1;

    String label() { return fx != null ? fx.spell : a != null ? a.f.name : "Feature"; }
}

// Kinds of always-on effects the sheet already applies (when the feature's condition is one the sheet can read)
static boolean sheetHandled(ClassFeatures.Active a, Map<String, Object> e) {
    if (!FeatureSchema.sheetSafe(cond(a), e)) return false;
    String type = CustomAssets.str(e, "type");
    List<String> v = FeatureSchema.values(e);
    switch (type) {
        case FeatureSchema.F_AC: return v.contains(FeatureSchema.V_BASE_AC);
        case FeatureSchema.F_SPEED: return v.contains(FeatureSchema.V_WALK) && v.size() == 1;
        case FeatureSchema.F_PROF: case FeatureSchema.F_LANGUAGE: return true;
        case FeatureSchema.F_SENSE: return v.equals(Collections.singletonList(FeatureSchema.V_DARKVISION));
        case FeatureSchema.F_HEAL: return v.contains(FeatureSchema.V_MAX_HP);
        case FeatureSchema.F_SPELL: return v.contains(FeatureSchema.V_CANTRIPS);
        case FeatureSchema.F_WEAPON: return v.equals(Collections.singletonList(FeatureSchema.V_DIE));
        case FeatureSchema.F_ACTION: {
            for (String x : v) if (!FeatureSchema.V_EXTRA_ATTACK.equals(x) && !"Dash".equals(x) && !"Disengage".equals(x) && !"Hide".equals(x)) return false;
            return true;
        }
        case FeatureSchema.F_AFFINITY: return v.contains(FeatureSchema.V_RESIST) && v.size() <= 2;
        case FeatureSchema.F_ROLL: return v.contains(FeatureSchema.V_JACK) || (v.contains(FeatureSchema.V_SKILL) && !v.contains(FeatureSchema.V_ADV) && !v.contains(FeatureSchema.V_DIS));
        default: return false;
    }
}

static List<Mod> mods(CombatPanel.Tok x) {
    List<Mod> out = new ArrayList<>();
    if (x == null) return out;
    // its own always-on features
    for (ClassFeatures.Active a : features(x)) {
        if (!isPassive(a)) continue;
        for (Map<String, Object> e : effects(a)) {
            List<String> who = FeatureSchema.actors(e);
            if (!who.isEmpty() && !who.contains("Self")) continue;
            if (sheetHandled(a, e)) continue;
            Mod m = new Mod();
            m.e = e;
            m.owner = x;
            m.bearer = x;
            m.a = a;
            m.cond = cond(a);
            m.lv = a.clsLevel;
            out.add(m);
        }
    }
    // auras: other creatures' always-on effects that reach allies / enemies (in an area)
    if (host != null) {
        for (CombatPanel.Tok o : host.creatures()) {
            if (o == x || !PC.equals(o.kind) || o.dead) continue;
            for (ClassFeatures.Active a : features(o)) {
                if (!isPassive(a)) continue;
                for (Map<String, Object> e : effects(a)) {
                    if (!reaches(o, x, e)) continue;
                    Mod m = new Mod();
                    m.e = e;
                    m.owner = o;
                    m.bearer = x;
                    m.a = a;
                    m.cond = cond(a);
                    m.lv = a.clsLevel;
                    out.add(m);
                }
            }
        }
    }
    // lasting effects on it
    for (CombatSpells.Effect fx : x.effects) {
        if (!fx.feature || fx.fx.isEmpty()) continue;
        CombatPanel.Tok owner = byUid(fx.caster);
        if (owner == null) owner = x;
        ClassFeatures.Active a = featureByKey(owner, fx.key);
        for (Map<String, Object> e : fx.fx) {
            Mod m = new Mod();
            m.e = e;
            m.owner = owner;
            m.bearer = x;
            m.a = a;
            m.fx = fx;
            m.lv = fx.lv;
            out.add(m);
        }
    }
    return out;
}

// Does an always-on effect of `o` reach creature `x` (an ally / enemy, within its area)?
private static boolean reaches(CombatPanel.Tok o, CombatPanel.Tok x, Map<String, Object> e) {
    List<String> who = FeatureSchema.actors(e);
    boolean allyOk = who.contains("Any Ally") && ally(o, x);
    boolean enemyOk = who.contains("Any Enemy") && !ally(o, x);
    boolean anyOk = who.contains("Any Creature");
    if (!allyOk && !enemyOk && !anyOk) return false;
    if (who.contains("Area of Effect")) {
        int area = FeatureSchema.subNum(FeatureSchema.map(e.get("who")), "Area of Effect", 10);
        if (host == null || host.distance(o, x) > area) return false;
    }
    return !o.down() || !CombatConditions.incapacitated(o.conditions);
}

// Is the modifier in force for this roll / moment?
static boolean live(Mod m, CombatPanel.Tok other, Event ev) {
    // a feature's spell modifiers only touch spells of its own class (Innate Sorcery: Sorcerer spells)
    if (ev != null && ev.spell && !ev.spellSource.isEmpty() && m.a != null && (is(m, FeatureSchema.F_ROLL) || is(m, FeatureSchema.F_META))
            && !ev.spellSource.toLowerCase().contains(m.a.cls.toLowerCase())) return false;
    Ctx c = new Ctx(m.owner, other, m.a, ev);
    c.bearer = m.bearer;
    c.fx = m.fx;
    c.lv = m.lv;
    if (m.bearer != m.owner && other == null) c.other = m.bearer; // an aura: its target is the creature it touches
    if (!test(m.cond, c)) return false;
    // Only when: read with the bearer's view of the roll (Target = the bearer's opponent; for an aura on someone else,
    // the creature it reaches is checked as "Target" only when no roll names one)
    Ctx w = new Ctx(m.owner, other != null ? other : (m.bearer != m.owner ? m.bearer : null), m.a, ev);
    w.bearer = m.bearer;
    w.fx = m.fx;
    w.lv = m.lv;
    return test(FeatureSchema.entries(m.e, "when"), w);
}

static boolean is(Mod m, String type) {
    return type.equals(m.e.get("type"));
}

static boolean has(Mod m, String value) {
    return FeatureSchema.values(m.e).contains(value);
}

// The value of an entry's number (amount, or a dice formula's flat part / average when it has dice) for its owner
static int number(Map<String, Object> e, CombatPanel.Tok owner, int lv) {
    ClassFeatures.Amount a = ClassFeatures.Amount.of(e.get("amount"));
    if (a != null) return a.eval(owner == null ? null : owner.source, lv);
    ClassFeatures.Dice d = ClassFeatures.Dice.of(e.get("dice"));
    if (d != null) return d.flat(owner == null ? null : owner.source, lv) + (d.count(owner == null ? null : owner.source, lv) == 0 ? 0 : 0);
    return CustomAssets.intVal(e, "number", 0);
}

static int roll(Map<String, Object> e, CombatPanel.Tok owner, int lv) {
    ClassFeatures.Dice d = ClassFeatures.Dice.of(e.get("dice"));
    Random r = host != null ? host.rng() : new Random();
    if (d != null) return d.roll(r, owner == null ? null : owner.source, lv);
    return number(e, owner, lv);
}

static String diceText(Map<String, Object> e, CombatPanel.Tok owner, int lv) {
    ClassFeatures.Dice d = ClassFeatures.Dice.of(e.get("dice"));
    if (d != null) return d.text(owner == null ? null : owner.source, lv);
    return String.valueOf(number(e, owner, lv));
}

// ---- roll modifiers ----
static final class RollMods {
    boolean adv, dis, noAdv, maxDice;
    int flat, min, critMin = 20, scoreMin;
    final List<Object[]> dice = new ArrayList<>(); // {count, sides, flat, label}
    final List<String> why = new ArrayList<>();
    final List<Object[]> once = new ArrayList<>(); // {bearer, effect, entry}: "next roll only" entries this roll used (spendOnce)

    void add(RollMods o) {
        adv |= o.adv;
        dis |= o.dis;
        noAdv |= o.noAdv;
        maxDice |= o.maxDice;
        flat += o.flat;
        min = Math.max(min, o.min);
        critMin = Math.min(critMin, o.critMin);
        dice.addAll(o.dice);
        why.addAll(o.why);
        once.addAll(o.once);
    }

    int rollDice(Random r) {
        int s = 0;
        for (Object[] d : dice) {
            int n = (Integer) d[0], sides = (Integer) d[1];
            for (int i = 0; i < n; i++) s += r.nextInt(Math.max(1, sides)) + 1;
            s += (Integer) d[2];
        }
        return s;
    }
}

// The roll was made: lasting entries that count for the next roll only ("next": Staggering Blow's Disadvantage on the next
// save, Sundering Blow's +5 on the next attack) are used up; an effect left with nothing ends. Hosts call this once per real
// roll (queries for previews don't spend anything).
static void spendOnce(RollMods r) {
    if (r == null || r.once.isEmpty() || host == null) return;
    for (Object[] o : r.once) {
        CombatPanel.Tok bearer = (CombatPanel.Tok) o[0];
        CombatSpells.Effect fx = (CombatSpells.Effect) o[1];
        Object entry = o[2];
        fx.fx.removeIf(x -> x == entry);
        if (fx.fx.isEmpty() && fx.conds.isEmpty() && fx.mark == 0 && fx.wardMax == 0 && fx.wardDice == 0 && bearer != null && bearer.effects.contains(fx)) host.removeEffect(bearer, fx);
    }
    r.once.clear();
}

// Does a Modify Roll / Reroll entry cover this roll (its roll kinds and their ability / skill lists)?
static boolean covers(Map<String, Object> e, Event ev) {
    List<String> v = FeatureSchema.values(e);
    String kind = ev.kind;
    switch (kind) {
        case "attack":
            if (v.contains(FeatureSchema.V_SPELL_ATTACK) && ev.spell) return true;
            if (v.contains(FeatureSchema.V_ATTACK)) {
                List<String> abs = FeatureSchema.abbrs(FeatureSchema.sub(e, FeatureSchema.V_ATTACK));
                return abs.isEmpty() || abs.contains(ev.ability);
            }
            return false;
        case "damage":
            if (v.contains(FeatureSchema.V_DAMAGE)) {
                List<String> abs = FeatureSchema.abbrs(FeatureSchema.sub(e, FeatureSchema.V_DAMAGE));
                return abs.isEmpty() || abs.contains(ev.ability);
            }
            return false;
        case "heal":
            return v.contains(V_HEALING);
        case "save": case "conc": case "death":
            if ("conc".equals(kind) && v.contains(FeatureSchema.V_CONC)) return true;
            if ("death".equals(kind) && v.contains(V_DEATH)) return true;
            if (v.contains(FeatureSchema.V_SAVE)) {
                List<String> abs = FeatureSchema.abbrs(FeatureSchema.sub(e, FeatureSchema.V_SAVE));
                return abs.isEmpty() || abs.contains(ev.ability);
            }
            return false;
        case "check":
            if (v.contains(FeatureSchema.V_SKILL) && !ev.skill.isEmpty()) {
                List<String> sk = FeatureSchema.sub(e, FeatureSchema.V_SKILL);
                if (sk.isEmpty() || sk.contains(ev.skill)) return onlyProf(e, ev);
            }
            if (v.contains(FeatureSchema.V_CHECK)) {
                List<String> abs = FeatureSchema.abbrs(FeatureSchema.sub(e, FeatureSchema.V_CHECK));
                if (abs.isEmpty() || abs.contains(ev.ability)) return onlyProf(e, ev);
            }
            return false;
        case "init":
            return v.contains(FeatureSchema.V_INIT);
        default:
            return false;
    }
}

private static boolean onlyProf(Map<String, Object> e, Event ev) {
    return !FeatureSchema.values(e).contains(V_ONLY_PROF) || ev.proficient;
}

// Roll kinds a Modify Roll / Reroll entry names at all (one with none is a modifier of something else: AC, DC...)
static boolean namesRoll(Map<String, Object> e) {
    List<String> v = FeatureSchema.values(e);
    return v.contains(FeatureSchema.V_ATTACK) || v.contains(FeatureSchema.V_SPELL_ATTACK) || v.contains(FeatureSchema.V_DAMAGE) || v.contains(FeatureSchema.V_SAVE)
            || v.contains(FeatureSchema.V_CHECK) || v.contains(FeatureSchema.V_SKILL) || v.contains(FeatureSchema.V_INIT) || v.contains(FeatureSchema.V_CONC)
            || v.contains(V_HEALING) || v.contains(V_DEATH);
}

static final String V_HEALING = "Healing Roll", V_DEATH = "Death Saving Throw", V_ONLY_PROF = "Only With Proficiency", V_MAX_DICE = "Maximize Dice",
        V_END_EFFECT = "Feature Effect";

// Modifiers on a roll made by `who` against `other` (attack: the target; save: the source; check: none).
// `against`: modifiers of the creature the roll is aimed at (attack rolls made against it).
static RollMods rollMods(CombatPanel.Tok who, CombatPanel.Tok other, Event ev) {
    RollMods r = new RollMods();
    if (who == null) return r;
    for (Mod m : mods(who)) {
        if (!is(m, FeatureSchema.F_ROLL) && !is(m, FeatureSchema.F_REROLL)) continue;
        if (CustomAssets.bool(m.e, "against")) continue;
        if (!covers(m.e, ev)) continue;
        if (FeatureSchema.heldForFailure(m.e)) continue; // a held die waits for a failed roll
        if (!live(m, other, ev)) continue;
        apply(r, m, ev);
    }
    if (other != null && ("attack".equals(ev.kind) || "save".equals(ev.kind))) {
        Event inv = ev;
        for (Mod m : mods(other)) {
            if (!is(m, FeatureSchema.F_ROLL) && !is(m, FeatureSchema.F_REROLL)) continue;
            if (!CustomAssets.bool(m.e, "against")) continue;
            if (!covers(m.e, inv) && namesRoll(m.e)) continue;
            if (!live(m, who, inv)) continue;
            apply(r, m, inv);
        }
    }
    if (r.noAdv && r.adv) {
        r.adv = false;
        r.why.add("Advantage cancelled");
    }
    return r;
}

private static void apply(RollMods r, Mod m, Event ev) {
    if (m.fx != null && CustomAssets.bool(m.e, "next")) r.once.add(new Object[]{m.bearer, m.fx, m.e});
    List<String> v = FeatureSchema.values(m.e);
    String label = m.label();
    if (is(m, FeatureSchema.F_REROLL)) {
        if (v.contains(FeatureSchema.V_MIN_DIE)) {
            int n = Math.max(1, number(m.e, m.owner, m.lv));
            r.min = Math.max(r.min, n);
            r.why.add(label + ": a d20 of " + (n - 1) + " or lower counts as " + n);
        }
        if (v.contains(FeatureSchema.V_SCORE_MIN) && m.bearer != null && m.bearer.source != null) {
            r.scoreMin = Math.max(r.scoreMin, CharacterStorage.recStatsMap(m.bearer.source).getOrDefault(ev.ability, 0));
            r.why.add(label + ": at least your " + ev.ability + " score");
        }
        return;
    }
    if (v.contains(FeatureSchema.V_ADV)) { r.adv = true; r.why.add(label + ": Advantage"); }
    if (v.contains(FeatureSchema.V_DIS)) { r.dis = true; r.why.add(label + ": Disadvantage"); }
    if (v.contains(FeatureSchema.V_NO_ADV)) { r.noAdv = true; r.why.add(label + ": can't have Advantage"); }
    if (v.contains(V_MAX_DICE)) { r.maxDice = true; r.why.add(label + ": dice count as their maximum"); }
    if (v.contains(FeatureSchema.V_CRIT)) {
        int cr = number(m.e, m.owner, m.lv);
        if (cr >= 15 && cr <= 20) r.critMin = Math.min(r.critMin, cr);
    }
    ClassFeatures.Dice d = ClassFeatures.Dice.of(m.e.get("dice"));
    ClassFeatures.Amount a = ClassFeatures.Amount.of(m.e.get("amount"));
    boolean numeric = !v.contains(FeatureSchema.V_CRIT);
    if (numeric && d != null) {
        Map<?, ?> rec = m.owner == null ? null : m.owner.source;
        int cnt = d.count(rec, m.lv), sides = d.sides(rec, m.lv), flat = d.flat(rec, m.lv);
        if (cnt > 0) r.dice.add(new Object[]{cnt, sides, flat, label});
        else r.flat += flat;
        r.why.add(label + ": +" + d.text(rec, m.lv));
    } else if (numeric && a != null) {
        int n = a.eval(m.owner == null ? null : m.owner.source, m.lv);
        r.flat += n;
        r.why.add(label + ": " + (n >= 0 ? "+" : "") + n);
    }
}

static Event attackEvent(CombatPanel.Tok att, CombatPanel.Tok target, WeaponRules.Attack atk, boolean spell, boolean ranged) {
    Event ev = new Event(FeatureSchema.A_HIT).by(att).at(target);
    ev.kind = "attack";
    ev.attack = atk;
    ev.spell = spell;
    ev.ranged = ranged;
    ev.melee = atk != null && atk.melee && !ranged;
    ev.unarmed = atk != null && CombatPanel.isUnarmed(atk);
    ev.ability = atk != null ? atk.ability : "";
    if (atk != null && !atk.damageType.isEmpty()) ev.damageTypes.add(atk.damageType);
    return ev;
}

// Attack roll modifiers: Advantage / Disadvantage / bonuses for `att` against `target`, crit range, can't-have-Advantage
static RollMods attackMods(CombatPanel.Tok att, CombatPanel.Tok target, WeaponRules.Attack atk, boolean spell, boolean ranged) {
    Event ev = attackEvent(att, target, atk, spell, ranged);
    return rollMods(att, target, ev);
}

// The same for a spell attack (spellSource = the spell's class, as CombatSpells.Known.source has it)
static RollMods spellAttackMods(CombatPanel.Tok att, CombatPanel.Tok target, WeaponRules.Attack atk, String spellSource, boolean ranged) {
    Event ev = attackEvent(att, target, atk, true, ranged);
    ev.spellSource = spellSource == null ? "" : spellSource;
    return rollMods(att, target, ev);
}

static RollMods saveMods(CombatPanel.Tok who, String ability, CombatPanel.Tok source, String kind) {
    Event ev = new Event(FeatureSchema.A_SAVE).by(who).at(source);
    ev.kind = kind == null || kind.isEmpty() ? "save" : kind;
    ev.ability = ability == null ? "" : ability;
    return rollMods(who, source, ev);
}

static RollMods checkMods(CombatPanel.Tok who, String ability, String skill, boolean proficient) {
    Event ev = new Event(skill == null || skill.isEmpty() ? FeatureSchema.A_CHECK : FeatureSchema.A_SKILL).by(who);
    ev.kind = "check";
    ev.ability = ability == null ? "" : ability;
    ev.skill = skill == null ? "" : skill;
    ev.proficient = proficient;
    return rollMods(who, null, ev);
}

static RollMods initiativeMods(CombatPanel.Tok who) {
    Event ev = new Event(FeatureSchema.A_INIT).by(who);
    ev.kind = "init";
    ev.ability = "DEX";
    return rollMods(who, null, ev);
}

// Flat damage bonuses (Rage, Potent Spellcasting...) on a damage roll by `att` against `target`; `why` gets the reasons
static int damageBonus(CombatPanel.Tok att, CombatPanel.Tok target, WeaponRules.Attack atk, boolean spell, boolean cantrip, String spellName,
                       String spellSource, String damageType, List<String> why) {
    Event ev = attackEvent(att, target, atk, spell, false);
    ev.spellSource = spellSource == null ? "" : spellSource;
    ev.kind = "damage";
    ev.cantrip = cantrip;
    ev.spellName = spellName == null ? "" : spellName;
    if (atk == null && spell) ev.ability = spellAbility(att);
    ev.damageTypes.clear();
    if (damageType != null && !damageType.isEmpty()) ev.damageTypes.add(damageType);
    int total = 0;
    Set<String> seen = new HashSet<>();
    for (Mod m : mods(att)) {
        if (is(m, FeatureSchema.F_ROLL)) {
            if (!covers(m.e, ev) || FeatureSchema.heldForFailure(m.e) || !live(m, target, ev)) continue;
            ClassFeatures.Amount a = ClassFeatures.Amount.of(m.e.get("amount"));
            ClassFeatures.Dice d = ClassFeatures.Dice.of(m.e.get("dice"));
            if (!seen.add(m.label() + "|" + m.e.hashCode())) continue;
            int n = a != null ? a.eval(m.owner.source, m.lv) : d != null ? d.roll(host != null ? host.rng() : new Random(), m.owner.source, m.lv) : 0;
            if (n == 0) continue;
            total += n;
            if (why != null) why.add(m.label() + " " + (n >= 0 ? "+" : "") + n);
        } else if (is(m, FeatureSchema.F_META) && spell && has(m, FeatureSchema.V_ADD_MOD_DMG)) {
            if (!live(m, target, ev)) continue;
            for (String ab : FeatureSchema.abbrs(FeatureSchema.sub(m.e, FeatureSchema.V_ADD_MOD_DMG))) {
                int n = statMod(m.owner, ab);
                if (n == 0) continue;
                total += n;
                if (why != null) why.add(m.label() + " " + (n >= 0 ? "+" : "") + n);
            }
        }
    }
    return total;
}

static String spellAbility(CombatPanel.Tok t) {
    if (t == null || t.source == null || !PC.equals(t.kind)) return "";
    String cls = CharacterStorage.recStr(t.source, "characterClass");
    return ClassData.castingAbility(t.source, cls);
}

// Spell save DC bonus (Innate Sorcery)
static int dcBonus(CombatPanel.Tok caster) {
    return dcBonus(caster, "");
}

static int dcBonus(CombatPanel.Tok caster, String spellSource) {
    int b = 0;
    Event ev = new Event(FeatureSchema.A_CAST).by(caster);
    ev.kind = "dc";
    ev.spell = true;
    ev.spellSource = spellSource == null ? "" : spellSource;
    for (Mod m : mods(caster)) {
        if (!is(m, FeatureSchema.F_ROLL) || !has(m, FeatureSchema.V_DC) || CustomAssets.bool(m.e, "against")) continue;
        if (!live(m, null, ev)) continue;
        b += number(m.e, m.owner, m.lv);
    }
    return b;
}

// Creatures (up to the number) a caster can let automatically succeed on its spell's save (Careful / Sculpt Spells); 0 = none
static int autoSaves(CombatPanel.Tok caster, String spellName) {
    int best = 0;
    Event ev = new Event(FeatureSchema.A_CAST).by(caster);
    ev.spell = true;
    ev.spellName = spellName == null ? "" : spellName;
    for (Mod m : mods(caster)) {
        if (!is(m, FeatureSchema.F_META) || !has(m, FeatureSchema.V_AUTO_SAVE) || !live(m, null, ev)) continue;
        best = Math.max(best, Math.max(1, number(m.e, m.owner, m.lv)));
    }
    return best;
}

// ---- AC, Speed, senses, affinities, immunities, prevention ----
static int acBonus(CombatPanel.Tok t) {
    int b = 0;
    Set<String> seen = new HashSet<>();
    for (Mod m : mods(t)) {
        if (!is(m, FeatureSchema.F_AC) || !has(m, FeatureSchema.V_FLAT_AC) || !live(m, null, null)) continue;
        if (!seen.add(m.label())) continue; // the same feature twice doesn't stack
        b += number(m.e, m.owner, m.lv);
    }
    return b;
}

// Lowest AC a lasting / always-on effect guarantees (Set Minimum AC, or a base formula from a lasting effect); 0 = none
static int minAc(CombatPanel.Tok t) {
    int best = 0;
    for (Mod m : mods(t)) {
        if (!is(m, FeatureSchema.F_AC) || !live(m, null, null)) continue;
        if (has(m, FeatureSchema.V_MIN_AC)) best = Math.max(best, number(m.e, m.owner, m.lv));
        if (has(m, FeatureSchema.V_BASE_AC) && (m.fx != null || !FeatureSchema.sheetSafe(m.cond, m.e))) {
            int ac = 10;
            for (String ab : FeatureSchema.abbrs(FeatureSchema.sub(m.e, FeatureSchema.V_BASE_AC))) ac += statMod(m.bearer, ab);
            best = Math.max(best, ac);
        }
    }
    return best;
}

static int speedBonus(CombatPanel.Tok t) {
    int b = 0;
    Set<String> seen = new HashSet<>();
    for (Mod m : mods(t)) {
        if (is(m, FeatureSchema.F_SPEED) && has(m, "Halve Speed") && live(m, null, null) && seen.add(m.label() + "/2")) b -= t.baseSpeed / 2;
        if (!is(m, FeatureSchema.F_SPEED) || !has(m, FeatureSchema.V_WALK) || !live(m, null, null)) continue;
        if (!seen.add(m.label())) continue;
        b += number(m.e, m.owner, m.lv);
    }
    return b;
}

// A Fly / Swim / Climb / Burrow Speed from features (0 = none); with no number it equals the walking Speed
static int speedOf(CombatPanel.Tok t, String kind) {
    int best = 0;
    for (Mod m : mods(t)) {
        if (!is(m, FeatureSchema.F_SPEED) || !has(m, kind) || !live(m, null, null)) continue;
        int n = number(m.e, m.owner, m.lv);
        best = Math.max(best, n > 0 ? n : t.speed);
    }
    return best;
}

static boolean prevented(CombatPanel.Tok t, String what) {
    for (Mod m : mods(t)) if (is(m, FeatureSchema.F_PREVENT) && has(m, what) && live(m, null, null)) return true;
    return false;
}

static String preventedBy(CombatPanel.Tok t, String what) {
    for (Mod m : mods(t)) if (is(m, FeatureSchema.F_PREVENT) && has(m, what) && live(m, null, null)) return m.label();
    return "";
}

static boolean speedZero(CombatPanel.Tok t) { return prevented(t, FeatureSchema.V_NO_MOVE); }
static boolean noSpells(CombatPanel.Tok t) { return prevented(t, FeatureSchema.V_NO_SPELLS); }
static boolean noHeal(CombatPanel.Tok t) { return prevented(t, FeatureSchema.V_NO_HEAL); }

static int sense(CombatPanel.Tok t, String sense) {
    int best = 0;
    for (Mod m : mods(t)) if (is(m, FeatureSchema.F_SENSE) && has(m, sense) && live(m, null, null)) best = Math.max(best, number(m.e, m.owner, m.lv));
    return best;
}

// Damage modifiers (DamageRules masks) from features and lasting effects, for an incoming hit (ev may be null)
static Map<String, Integer> affinities(CombatPanel.Tok t, Event ev) {
    Map<String, Integer> out = new LinkedHashMap<>();
    for (Mod m : mods(t)) {
        if (!is(m, FeatureSchema.F_AFFINITY) || !live(m, ev == null ? null : ev.actor, ev)) continue;
        List<String> v = FeatureSchema.values(m.e);
        int mask = v.contains("Immunity") ? DamageRules.IMMUNE : v.contains("Vulnerability") ? DamageRules.VULN : DamageRules.RESIST;
        for (String type : FeatureSchema.sub(m.e, FeatureSchema.V_DMG_TYPE)) out.merge(DamageRules.normalizeType(type), mask, (a, b) -> a | b);
    }
    return out;
}

static boolean immune(CombatPanel.Tok t, String condition) {
    for (Mod m : mods(t)) {
        if (!is(m, FeatureSchema.F_IMMUNE) || !live(m, null, null)) continue;
        List<String> v = FeatureSchema.values(m.e);
        if (v.contains(condition) || FeatureSchema.sub(m.e, "Asset Condition").contains(condition)) return true;
    }
    return false;
}

static String immuneBy(CombatPanel.Tok t, String condition) {
    for (Mod m : mods(t)) {
        if (!is(m, FeatureSchema.F_IMMUNE) || !live(m, null, null)) continue;
        if (FeatureSchema.values(m.e).contains(condition)) return m.label();
    }
    return "";
}

// Held dice (Bardic Inspiration and the like) a creature can add to a failed roll of this kind
static final class Held {
    Mod m;
    String label;
    int count, sides, flat;
}

static List<Held> held(CombatPanel.Tok t, String kind, String ability, String skill) {
    List<Held> out = new ArrayList<>();
    Event ev = new Event(FeatureSchema.A_CHECK).by(t);
    ev.kind = kind;
    ev.ability = ability == null ? "" : ability;
    ev.skill = skill == null ? "" : skill;
    ev.proficient = true;
    for (Mod m : mods(t)) {
        if (!is(m, FeatureSchema.F_ROLL) || m.fx == null || !FeatureSchema.heldForFailure(m.e)) continue;
        if (!covers(m.e, ev) || !live(m, null, ev)) continue;
        ClassFeatures.Dice d = ClassFeatures.Dice.of(m.e.get("dice"));
        if (d == null) continue;
        Held h = new Held();
        h.m = m;
        h.label = m.label();
        h.count = Math.max(1, d.count(m.owner.source, m.lv));
        h.sides = d.sides(m.owner.source, m.lv);
        h.flat = d.flat(m.owner.source, m.lv);
        out.add(h);
    }
    return out;
}

// Uses a held die: rolls it and removes the lasting effect that held it
static int useHeld(CombatPanel.Tok t, Held h) {
    Random r = host != null ? host.rng() : new Random();
    int s = h.flat;
    for (int i = 0; i < h.count; i++) s += r.nextInt(Math.max(1, h.sides)) + 1;
    if (h.m.fx != null && host != null) host.removeEffect(t, h.m.fx);
    return s;
}

// Actions a creature can take as a Bonus Action thanks to an always-on feature in force (Cunning Action, Eagle while raging):
// {action: feature}
static Map<String, String> bonusActions(CombatPanel.Tok t) {
    Map<String, String> out = new LinkedHashMap<>();
    for (Mod m : mods(t)) {
        if (!is(m, FeatureSchema.F_ACTION) || m.fx != null || m.bearer != m.owner || !live(m, null, null)) continue;
        for (String v : FeatureSchema.values(m.e)) if ("Dash".equals(v) || "Disengage".equals(v) || "Dodge".equals(v) || "Hide".equals(v)) out.putIfAbsent(v, m.label());
    }
    return out;
}

// Weapon changes from features: attack / damage ability, damage type variants, magical, reach
static List<WeaponRules.Attack> adjustAttacks(CombatPanel.Tok t, List<WeaponRules.Attack> attacks) {
    if (t == null || attacks == null) return attacks;
    List<Mod> ms = new ArrayList<>();
    for (Mod m : mods(t)) if (is(m, FeatureSchema.F_WEAPON) || (is(m, FeatureSchema.F_STAT) && has(m, FeatureSchema.V_REACH))) ms.add(m);
    if (ms.isEmpty()) return attacks;
    List<WeaponRules.Attack> out = new ArrayList<>();
    for (WeaponRules.Attack a : attacks) {
        Event ev = attackEvent(t, null, a, false, false);
        WeaponRules.Attack b = a;
        List<WeaponRules.Attack> variants = new ArrayList<>();
        for (Mod m : ms) {
            if (!live(m, null, ev)) continue;
            List<String> v = FeatureSchema.values(m.e);
            if (is(m, FeatureSchema.F_STAT) && b.melee) {
                b = copy(b);
                b.reach += number(m.e, m.owner, m.lv);
                continue;
            }
            if (v.contains(FeatureSchema.V_OVERRIDE_STAT)) {
                for (String ab : FeatureSchema.abbrs(FeatureSchema.sub(m.e, FeatureSchema.V_OVERRIDE_STAT))) {
                    int mod = statMod(t, ab);
                    if (mod > b.abilityMod) {
                        WeaponRules.Attack c = copy(b);
                        c.toHit += mod - b.abilityMod;
                        c.damageBonus += mod - b.abilityMod;
                        c.abilityMod = mod;
                        c.ability = ab;
                        c.source = (c.source.isEmpty() ? "" : c.source + ", ") + m.label() + " (" + ab + ")";
                        b = c;
                    }
                }
            }
            if (v.contains("Use Mastery Property") && !b.mastery.isEmpty()) { // swap the mastery for this attack (Tactical Master)
                for (String prop : FeatureSchema.sub(m.e, "Use Mastery Property")) {
                    if (prop.equalsIgnoreCase(b.mastery)) continue;
                    WeaponRules.Attack c = copy(b);
                    c.name = b.name + " (" + prop + ")";
                    c.mastery = prop;
                    c.source = (c.source.isEmpty() ? "" : c.source + ", ") + m.label();
                    variants.add(c);
                }
            }
            if (v.contains(FeatureSchema.V_DMG_TYPE_WEAPON)) {
                for (String type : FeatureSchema.sub(m.e, FeatureSchema.V_DMG_TYPE_WEAPON)) {
                    if (type.equalsIgnoreCase(b.damageType)) continue;
                    WeaponRules.Attack c = copy(b);
                    c.name = b.name + " (" + type + ")";
                    c.damageType = type;
                    c.source = (c.source.isEmpty() ? "" : c.source + ", ") + m.label();
                    variants.add(c);
                }
            }
        }
        out.add(b);
        for (WeaponRules.Attack c : variants) {
            c.reach = b.reach;
            c.toHit = b.toHit;
            c.damageBonus = b.damageBonus;
            c.abilityMod = b.abilityMod;
            c.ability = b.ability;
            out.add(c);
        }
    }
    return out;
}

static WeaponRules.Attack copy(WeaponRules.Attack a) {
    WeaponRules.Attack b = new WeaponRules.Attack();
    b.name = a.name;
    b.ability = a.ability;
    b.damageType = a.damageType;
    b.source = a.source;
    b.notes = a.notes;
    b.mastery = a.mastery;
    b.ammo = a.ammo;
    b.weapon = a.weapon;
    b.toHit = a.toHit;
    b.diceCount = a.diceCount;
    b.diceSides = a.diceSides;
    b.damageBonus = a.damageBonus;
    b.reach = a.reach;
    b.rangeNormal = a.rangeNormal;
    b.rangeLong = a.rangeLong;
    b.abilityMod = a.abilityMod;
    b.melee = a.melee;
    b.ranged = a.ranged;
    b.offHand = a.offHand;
    b.greatWeaponFighting = a.greatWeaponFighting;
    b.twoHands = a.twoHands;
    b.proficient = a.proficient;
    b.heavyPenalty = a.heavyPenalty;
    b.hitBreakdown = a.hitBreakdown;
    b.damageBreakdown = a.damageBreakdown;
    return b;
}

// ===============================================================
// Triggers
// ===============================================================
// Does an actor match a who / at list, seen from the owner?
private static boolean matches(List<String> roles, Map<String, Object> w, CombatPanel.Tok owner, CombatPanel.Tok x) {
    if (roles.isEmpty()) return x == owner;
    if (x == null) return false;
    for (String r : roles) {
        switch (r) {
            case "Self": if (x == owner) return true; break;
            case "Any Ally": if (x != owner && ally(owner, x)) return true; break;
            case "Any Enemy": if (!ally(owner, x)) return true; break;
            case "Any Creature": {
                List<String> names = FeatureSchema.sub(w, "Any Creature");
                if (names.isEmpty() || names.contains(x.sourceName)) return true;
                break;
            }
            case "Marked Creature": if (markedBy(x, owner, FeatureSchema.subNum(w, "Marked Creature", 0))) return true; break;
            case "Target": return true;
            default:
        }
    }
    return false;
}

private static boolean timingMatters(String type) {
    switch (type) {
        case FeatureSchema.A_HIT: case FeatureSchema.A_HP_CHANGE: case FeatureSchema.A_HP_VALUE: case FeatureSchema.A_SAVE: case FeatureSchema.A_CAST:
            return true;
        default:
            return false;
    }
}

// The activation entry of `a` that `ev` triggers (null = none)
static Map<String, Object> trigger(CombatPanel.Tok owner, ClassFeatures.Active a, Event ev) {
    for (Map<String, Object> act : acts(a)) {
        String type = CustomAssets.str(act, "type");
        if (!type.equals(ev.type)) continue;
        if (timingMatters(type)) {
            String tm = CustomAssets.str(act, "timing");
            if (tm.isEmpty()) tm = FeatureSchema.A_HIT.equals(type) || FeatureSchema.A_SAVE.equals(type) ? T_AFTER : T_START;
            if (!tm.equals(ev.timing)) continue;
        }
        Map<String, Object> w = FeatureSchema.map(act.get("who"));
        if ((FeatureSchema.A_MOVE.equals(type) || FeatureSchema.A_PROXIMITY.equals(type))
                && owner != ev.actor && owner != ev.target) continue;
        if (!matches(FeatureSchema.values(w), w, owner, ev.actor) && !(FeatureSchema.A_ROUND.equals(type) || FeatureSchema.A_COMBAT_END.equals(type))) continue;
        if (act.containsKey("at")) {
            Map<String, Object> at = FeatureSchema.map(act.get("at"));
            if (!FeatureSchema.values(at).isEmpty() && !matches(FeatureSchema.values(at), at, owner, ev.target)) continue;
        }
        List<String> vals = FeatureSchema.values(act);
        int n = CustomAssets.intVal(act, "number", 0);
        boolean ok = true;
        switch (type) {
            case FeatureSchema.A_SKILL: ok = vals.isEmpty() || vals.contains(ev.skill); break;
            case FeatureSchema.A_CHECK: case FeatureSchema.A_SAVE: ok = vals.isEmpty() || FeatureSchema.abbrs(vals).contains(ev.ability); break;
            case FeatureSchema.A_GAINED: case FeatureSchema.A_LOST: ok = vals.isEmpty() || vals.contains(ev.condition); break;
            case FeatureSchema.A_DIES: {
                String ct = ev.actor == null ? "" : CombatSpells.creatureType(ev.actor.source, PC.equals(ev.actor.kind));
                ok = vals.isEmpty();
                for (String v : vals) if (ct != null && ct.toLowerCase().contains(v.toLowerCase())) ok = true;
                break;
            }
            case FeatureSchema.A_REST: ok = vals.isEmpty() || vals.contains(ev.rest); break;
            case FeatureSchema.A_PROXIMITY: ok = (vals.isEmpty() || vals.contains(ev.enterExit)) && ev.number == n; break;
            case FeatureSchema.A_SPECIFIC: case FeatureSchema.A_ROUND: case FeatureSchema.A_SIGNAL: ok = ev.number == n; break;
            case FeatureSchema.A_HP_CHANGE: {
                boolean dmg = ev.amount < 0;
                if (vals.contains(FeatureSchema.V_HP_DAMAGE) && !dmg) ok = false;
                if (vals.contains(FeatureSchema.V_HP_HEALED) && dmg) ok = false;
                if (Math.abs(ev.amount) < n) ok = false;
                break;
            }
            case FeatureSchema.A_HP_VALUE: ok = ev.hpBefore > n && ev.hpAfter <= n; break;
            case FeatureSchema.A_RES_CHANGE: ok = Math.abs(ev.amount) >= Math.max(1, n); break;
            case FeatureSchema.A_RES_VALUE: ok = ev.number == n; break;
            default:
        }
        if (!ok) continue;
        String outcome = CustomAssets.str(act, "outcome");
        if (FeatureSchema.A_HIT.equals(type) && T_AFTER.equals(ev.timing) && outcome.isEmpty()) outcome = "Success"; // older data: After = a hit
        if (ev.hasOutcome && !outcome.isEmpty() && !FeatureSchema.OUTCOMES[0].equals(outcome)) {
            if ("Success".equals(outcome) != ev.success) continue;
        }
        return act;
    }
    return null;
}

// Movement is an event for the mover and each creature it moved relative to. This lets a feature's
// conditions inspect that creature as its Target without offering the same feature more than once.
static List<Offer> fireMove(CombatPanel.Tok mover) {
    return fireMove(mover, Collections.<CombatPanel.Tok, int[]>emptyMap());
}

static List<Offer> fireMove(CombatPanel.Tok mover, Map<CombatPanel.Tok, int[]> startPositions) {
    if (host == null || mover == null) return Collections.emptyList();
    List<CombatPanel.Tok> others = new ArrayList<>(host.creatures());
    others.remove(mover);
    if (others.isEmpty()) others.add(null);
    List<Offer> found = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (CombatPanel.Tok other : others) {
        Event ev = new Event(FeatureSchema.A_MOVE).by(mover).at(other);
        int[] from = startPositions.get(mover), otherFrom = startPositions.get(other);
        if (from != null && otherFrom != null) {
            int before = CombatPanel.distanceBetweenAt(from[0], from[1], mover.size, otherFrom[0], otherFrom[1], other.size);
            int after = CombatPanel.distanceBetweenAt(mover.x, mover.y, mover.size, other.x, other.y, other.size);
            ev.movedToward = after < before;
        }
        remember(ev);
        for (Offer o : offersFor(ev)) {
            String key = o.owner.uid + "|" + o.a.key();
            if (seen.add(key)) found.add(o);
        }
    }
    List<Offer> asked = new ArrayList<>();
    for (Offer o : found) {
        if (o.auto) apply(o);
        else asked.add(o);
    }
    return asked;
}

// Fire Proximity Change only when a configured distance threshold is crossed by one of its two creatures.
static List<Offer> proximityChanges(CombatPanel.Tok mover, CombatPanel.Tok other, int before, int after) {
    if (host == null || mover == null || other == null || mover == other || before == after) return Collections.emptyList();
    Set<Integer> thresholds = new LinkedHashSet<>();
    addProximityThresholds(thresholds, mover);
    addProximityThresholds(thresholds, other);
    List<Offer> out = new ArrayList<>();
    for (int n : thresholds) {
        String direction = before > n && after <= n ? "Enter" : before <= n && after > n ? "Exit" : "";
        if (direction.isEmpty()) continue;
        Event ev = new Event(FeatureSchema.A_PROXIMITY).by(mover).at(other);
        ev.number = n;
        ev.enterExit = direction;
        out.addAll(fire(ev));
    }
    return out;
}

private static void addProximityThresholds(Set<Integer> out, CombatPanel.Tok t) {
    for (ClassFeatures.Active a : features(t)) {
        for (Map<String, Object> act : acts(a)) {
            if (FeatureSchema.A_PROXIMITY.equals(CustomAssets.str(act, "type"))) {
                int n = CustomAssets.intVal(act, "number", 0);
                if (n > 0) out.add(n);
            }
        }
    }
}

// Every feature `ev` triggers, as offers (auto ones are applied by fire())
static List<Offer> offersFor(Event ev) {
    List<Offer> out = new ArrayList<>();
    if (host == null) return out;
    for (CombatPanel.Tok o : host.creatures()) {
        if (!PC.equals(o.kind) || o.dead) continue;
        for (ClassFeatures.Active a : features(o)) {
            Map<String, Object> act = trigger(o, a, ev);
            if (act == null) continue;
            Offer of = offer(o, a, act, ev);
            if (of != null) out.add(of);
        }
    }
    return out;
}

private static Offer offer(CombatPanel.Tok o, ClassFeatures.Active a, Map<String, Object> act, Event ev) {
    String eco = CustomAssets.str(act, "economy");
    if (FeatureSchema.E_NO_COST.equals(eco)) eco = "";
    boolean downOk = FeatureSchema.A_HP_VALUE.equals(ev.type) || FeatureSchema.A_HP_CHANGE.equals(ev.type);
    if (o.down() && !downOk) return null;
    if (!eco.isEmpty() && (CombatConditions.incapacitated(o.conditions) || !host.hasEconomy(o, eco))) return null;
    if (!canPay(o, a)) return null;
    if (!dicePayable(a, ev)) return null;
    Ctx c = new Ctx(o, otherParty(o, ev), a, ev);
    if (!test(cond(a), c)) return null;
    Offer of = new Offer();
    of.owner = o;
    of.a = a;
    of.act = act;
    of.ev = ev;
    of.economy = eco;
    boolean restLimited = limited(a) && !perTurnPool(a);
    of.auto = eco.isEmpty() && !restLimited && !CustomAssets.bool(uses(a), "spendAny") && !CustomAssets.bool(uses(a), "ask");
    return of;
}

// uses.payDice: {from, count} — also paid with dice taken off another feature's damage on the same roll
static Map<String, Object> payDice(ClassFeatures.Active a) {
    return FeatureSchema.map(uses(a).get("payDice"));
}

static Extra diceSource(Event ev, String from) {
    for (Event e = ev; e != null; e = e.src) for (Extra x : e.extra) if (x.label.equalsIgnoreCase(from)) return x;
    return null;
}

static boolean dicePayable(ClassFeatures.Active a, Event ev) {
    Map<String, Object> pd = payDice(a);
    String from = CustomAssets.str(pd, "from");
    if (from.isEmpty()) return true;
    Extra x = diceSource(ev, from);
    return x != null && x.count >= Math.max(1, CustomAssets.intVal(pd, "count", 1));
}

// Fires an event: applies the automatic offers, returns the optional ones for the host to ask about
static List<Offer> fire(Event ev) {
    if (host == null) return Collections.emptyList();
    remember(ev);
    List<Offer> asked = new ArrayList<>();
    for (Offer o : offersFor(ev)) {
        if (o.auto) apply(o);
        else asked.add(o);
    }
    return asked;
}

// Fires an event and takes every offer (internal events: resources, signals)
private static void fireQuiet(Event ev) {
    if (host == null) return;
    remember(ev);
    for (Offer o : offersFor(ev)) if (o.auto) apply(o);
}

// ===============================================================
// Used on purpose (Active activation)
// ===============================================================
static Offer prepare(CombatPanel.Tok t, ClassFeatures.Active a) {
    Map<String, Object> act = activeEntry(a);
    if (act == null) return null;
    Offer o = new Offer();
    o.owner = t;
    o.a = a;
    o.act = act;
    o.ev = new Event(FeatureSchema.A_ACTIVE).by(t);
    String eco = CustomAssets.str(act, "economy");
    o.economy = FeatureSchema.E_NONE.equals(eco) || FeatureSchema.E_OUTSIDE.equals(eco) ? "" : eco.isEmpty() ? FeatureSchema.E_ACTION : eco;
    return o;
}

// Why `t` can't use `a` now ("" = it can)
static String blocker(CombatPanel.Tok t, ClassFeatures.Active a) {
    Map<String, Object> act = activeEntry(a);
    if (act == null) return "It isn't used on purpose.";
    String eco = CustomAssets.str(act, "economy");
    if (FeatureSchema.E_OUTSIDE.equals(eco)) return "Used outside combat (on the character sheet).";
    if (host == null) return "";
    if (CombatConditions.incapacitated(t.conditions) || t.down()) return "Can't act: " + (t.down() ? "at 0 HP" : CombatConditions.incapacitatedBy(t.conditions)) + ".";
    String econ = FeatureSchema.E_NONE.equals(eco) ? "" : eco.isEmpty() ? FeatureSchema.E_ACTION : eco;
    if (!econ.isEmpty() && !host.hasEconomy(t, econ)) {
        if (FeatureSchema.E_REACTION.equals(econ)) return "No Reaction left.";
        if (host.active() != t) return "Only on " + t.label + "'s turn.";
        return econ + " already used this turn.";
    }
    if (econ.isEmpty() && host.active() != t && !FeatureSchema.E_REACTION.equals(econ)) return "Only on " + t.label + "'s turn.";
    if (!canPay(t, a)) {
        ClassFeatures.Active o = ClassFeatures.poolOwner(allActives(t), a);
        return "No uses left" + (o != null ? " (" + o.f.name + " recharges on a " + o.f.recharge + ")" : "") + ".";
    }
    if (hasTrigger(a, FeatureSchema.A_HIT) && "Start of".equals(timingOf(a, FeatureSchema.A_HIT)) && t.turnActions.contains("Attack")) {
        return "Only before your first attack roll this turn.";
    }
    Ctx c = new Ctx(t, null, a, o(t));
    c.lenientTarget = true;
    if (!test(cond(a), c)) return "Its condition isn't met: " + FeatureSchema.conditionText(cond(a)) + ".";
    for (CombatSpells.Effect e : t.effects) {
        if (e.feature && e.key.equals(a.key()) && e.caster.equals(t.uid) && selfOnlyLasting(a)) return a.f.name + " is already active.";
    }
    return "";
}

private static Event o(CombatPanel.Tok t) {
    return new Event(FeatureSchema.A_ACTIVE).by(t);
}

private static String timingOf(ClassFeatures.Active a, String type) {
    for (Map<String, Object> x : acts(a)) if (type.equals(x.get("type"))) return CustomAssets.str(x, "timing");
    return "";
}

// A feature whose lasting effects all sit on its user (Rage, Innate Sorcery): it can't be stacked
private static boolean selfOnlyLasting(ClassFeatures.Active a) {
    boolean any = false;
    for (Map<String, Object> e : effects(a)) {
        String d = durationOf(a, e);
        if (FeatureSchema.D_INSTANT.equals(d)) continue;
        if (FeatureSchema.F_SHAPE.equals(e.get("type"))) return false;
        if (!FeatureSchema.actors(e).equals(Collections.singletonList("Self"))) return false;
        any = true;
    }
    return any;
}

// Creatures `t` could pick for the feature's effects (range, allegiance, condition)
static List<CombatPanel.Tok> candidates(CombatPanel.Tok t, ClassFeatures.Active a) {
    LinkedHashSet<CombatPanel.Tok> out = new LinkedHashSet<>();
    for (Map<String, Object> e : effects(a)) out.addAll(candidates(t, a, e, null));
    return new ArrayList<>(out);
}

// Does the feature need the player to pick creatures (beyond itself / an area)?
static boolean picksTargets(ClassFeatures.Active a) {
    for (Map<String, Object> e : effects(a)) {
        List<String> who = FeatureSchema.actors(e);
        if (who.contains("Area of Effect")) continue;
        if (who.contains("Any Ally") || who.contains("Any Enemy") || who.contains("Any Creature") || who.contains("Target")) return true;
    }
    return false;
}

// Most creatures one use can affect (0 = no limit)
static int maxTargets(CombatPanel.Tok t, ClassFeatures.Active a) {
    int best = 0;
    for (Map<String, Object> e : effects(a)) {
        List<String> who = FeatureSchema.actors(e);
        if (who.contains("Area of Effect")) return 0;
        int m = CustomAssets.intVal(FeatureSchema.map(e.get("targeting")), "max", 1);
        if (m == 0) return 0;
        best = Math.max(best, m);
    }
    return Math.max(1, best);
}

private static List<CombatPanel.Tok> candidates(CombatPanel.Tok t, ClassFeatures.Active a, Map<String, Object> e, Event ev) {
    List<CombatPanel.Tok> out = new ArrayList<>();
    if (host == null) return out;
    List<String> who = FeatureSchema.actors(e);
    Map<String, Object> w = FeatureSchema.map(e.get("who"));
    Map<String, Object> tg = FeatureSchema.map(e.get("targeting"));
    int range = CustomAssets.intVal(tg, "range", 0);
    int area = who.contains("Area of Effect") ? Math.max(5, FeatureSchema.subNum(w, "Area of Effect", 10)) : 0;
    boolean healing = FeatureSchema.F_HEAL.equals(e.get("type"));
    for (CombatPanel.Tok o : host.creatures()) {
        if (o.dead) continue;
        boolean self = o == t, allied = ally(t, o);
        boolean fits = (who.contains("Self") && self) || (who.contains("Any Ally") && allied && !self) || (who.contains("Any Enemy") && !allied)
                || (who.contains("Any Creature") && !self) || (who.contains("Marked Creature") && markedBy(o, t, FeatureSchema.subNum(w, "Marked Creature", 0)));
        if (!fits) continue;
        if (o.down() && !healing && !self) continue;
        int reach = area > 0 ? Math.max(area, range) : Math.max(5, range);
        if (!self && host.distance(t, o) > reach) continue;
        Ctx c = new Ctx(t, o, a, ev);
        // a used feature's condition can be about its target; a trigger's was about the moment that started it
        boolean used = ev == null || FeatureSchema.A_ACTIVE.equals(ev.type);
        if (used && !test(cond(a), c)) continue;
        if (!test(FeatureSchema.entries(e, "when"), c)) continue;
        out.add(o);
    }
    return out;
}

// Pays for and resolves an offer (a trigger or a used feature)
static void apply(Offer o) {
    if (o.applied) return;
    o.applied = true;
    CombatPanel.Tok t = o.owner;
    ClassFeatures.Active a = o.a;
    Event ev = o.ev;
    // ---- pay ----
    if (!o.economy.isEmpty()) host.spendEconomy(t, o.economy);
    boolean spendAny = CustomAssets.bool(uses(a), "spendAny");
    boolean keepOnFail = CustomAssets.bool(uses(a), "keepOnFail");
    int usesBefore = usesLeft(t, a);
    int pay = spendAny ? Math.max(0, o.spend >= 0 ? o.spend : Math.min(Math.max(0, usesBefore), defaultSpend(t, a))) : cost(a);
    if (!keepOnFail) spendUses(t, a, pay);
    t.featureTurn.put(a.key(), turnKey());
    // dice taken off another feature's damage on this roll (Cunning Strike pays with Sneak Attack dice)
    Map<String, Object> pd = payDice(a);
    if (!CustomAssets.str(pd, "from").isEmpty()) {
        Extra x = diceSource(ev, CustomAssets.str(pd, "from"));
        int n = Math.max(1, CustomAssets.intVal(pd, "count", 1));
        if (x != null) {
            n = Math.min(n, x.count);
            x.count -= n;
            o.log.add("pays " + n + "d" + x.sides + " of " + x.label);
        }
    }
    // a choice made when it's used (Starry Form's constellation): the option picked now is the one in force
    if (a.f.pickUse) {
        List<String> opts = pickOptions(a);
        String pick = o.option != null && opts.contains(o.option) ? o.option : !picked(t, a).isEmpty() ? picked(t, a) : opts.isEmpty() ? "" : opts.get(0);
        if (!pick.isEmpty()) {
            t.featurePicks.put(a.key(), pick);
            o.log.add(pick);
        }
    }
    // ---- resolve ----
    resolve(o, pay, null);
    if (keepOnFail) {
        // spent only if the roll it was added to now succeeds
        boolean nowSucceeds = ev != null && ev.total + ev.bonus >= ev.dc && ev.dc > 0;
        if (nowSucceeds) spendUses(t, a, pay);
        else o.log.add("the use isn't expended (still a failure)");
    }
    String line = t.label + " uses " + a.f.name + (o.log.isEmpty() ? "" : ": " + String.join(", ", o.log)) + ".";
    if (ev != null) ev.log.add(line);
    host.note(line);
    if (onApply != null) onApply.accept(o, line);
    checkEnds(null);
}

// Runs an offer's effects (only = just these entries, for effects that waited for a roll's result)
private static void resolve(Offer o, int pay, List<Map<String, Object>> only) {
    CombatPanel.Tok t = o.owner;
    int savedSpeed = ClassFeatures.ctxSpeed, savedSlot = ClassFeatures.ctxSlot;
    ClassFeatures.ctxSpeed = t.speed;
    ClassFeatures.ctxSlot = o.ev != null ? o.ev.spellLevel : 0;
    try {
        Resolver r = new Resolver(o, pay);
        r.only = only;
        r.run();
    } finally {
        ClassFeatures.ctxSpeed = savedSpeed;
        ClassFeatures.ctxSlot = savedSlot;
    }
}

// The roll is decided: effects that waited for it (effect.resolve) happen now if it went their way. Hosts call this once
// the final result of an attack roll is known, before its riders and damage.
static void settle(Event ev) {
    if (ev == null || ev.deferred.isEmpty() || host == null) return;
    List<Deferred> waiting = new ArrayList<>(ev.deferred);
    ev.deferred.clear();
    Map<Offer, List<Map<String, Object>>> by = new LinkedHashMap<>();
    for (Deferred d : waiting) {
        boolean onSuccess = FeatureSchema.RS_SUCCESS.equals(CustomAssets.str(d.e, "resolve"));
        if (onSuccess == ev.success) by.computeIfAbsent(d.o, k -> new ArrayList<>()).add(d.e);
    }
    for (Map.Entry<Offer, List<Map<String, Object>>> en : by.entrySet()) {
        Offer o = en.getKey();
        o.log.clear();
        o.log.add(ev.success ? "on the success" : "on the failure");
        resolve(o, 0, en.getValue());
        String line = o.owner.label + " uses " + o.a.f.name + ": " + String.join(", ", o.log) + ".";
        ev.log.add(line);
        host.note(line);
        if (onApply != null) onApply.accept(o, line);
    }
    checkEnds(null);
}

// Is the roll this event is about still undecided (its trigger fired before the result)?
private static boolean undecided(Event ev) {
    if (ev == null || T_AFTER.equals(ev.timing)) return false;
    String ty = ev.type;
    return FeatureSchema.A_HIT.equals(ty) || FeatureSchema.A_SAVE.equals(ty) || FeatureSchema.A_CHECK.equals(ty) || FeatureSchema.A_SKILL.equals(ty);
}

private static int defaultSpend(CombatPanel.Tok t, ClassFeatures.Active a) {
    for (Map<String, Object> e : effects(a)) if (FeatureSchema.F_HEAL.equals(e.get("type"))) return 99;
    return 1;
}

// Resolves one use: each effect in order, sharing one save / attack roll per creature
private static final class Resolver {
    final Offer o;
    final CombatPanel.Tok t;
    final ClassFeatures.Active a;
    final Event ev;
    final int spent;
    final Map<String, SaveResult> saves = new HashMap<>();
    final Map<CombatPanel.Tok, boolean[]> attacks = new HashMap<>();
    // lasting entries grouped per creature and duration
    final Map<String, CombatSpells.Effect> lasting = new LinkedHashMap<>();
    final Map<CombatSpells.Effect, CombatPanel.Tok> lastingOn = new HashMap<>();
    final List<Runnable> afterLasting = new ArrayList<>();
    List<Map<String, Object>> only;  // effects that waited for a roll's result (settle): just these, now
    // targeting.split: the one total of each entry, and the creatures it's divided among
    final IdentityHashMap<Map<String, Object>, Integer> splitTotals = new IdentityHashMap<>();
    List<CombatPanel.Tok> curTargets = Collections.emptyList();

    // A modifier kind that stays on a creature for a while (its Only-when is read at query time)
    boolean lastingModifier(Map<String, Object> e) {
        String ty = CustomAssets.str(e, "type");
        boolean mod = FeatureSchema.F_ROLL.equals(ty) || FeatureSchema.F_AC.equals(ty) || FeatureSchema.F_SPEED.equals(ty) || FeatureSchema.F_AFFINITY.equals(ty)
                || FeatureSchema.F_IMMUNE.equals(ty) || FeatureSchema.F_WEAPON.equals(ty) || FeatureSchema.F_STAT.equals(ty) || FeatureSchema.F_SENSE.equals(ty)
                || FeatureSchema.F_META.equals(ty) || (FeatureSchema.F_PREVENT.equals(ty) && continuous(ty, FeatureSchema.values(e)));
        return mod && !FeatureSchema.D_INSTANT.equals(durationOf(a, e));
    }

    Resolver(Offer o, int spent) {
        this.o = o;
        this.t = o.owner;
        this.a = o.a;
        this.ev = o.ev;
        this.spent = spent;
    }

    void run() {
        List<Map<String, Object>> fx = effects(a);
        // Heal + Damage with the same targets (Divine Spark): allies are healed, enemies harmed
        boolean healHarm = false;
        boolean hasHeal = false, hasHarm = false;
        for (Map<String, Object> e : fx) {
            if (FeatureSchema.F_HEAL.equals(e.get("type"))) hasHeal = true;
            if (FeatureSchema.F_DAMAGE.equals(e.get("type"))) hasHarm = true;
        }
        healHarm = hasHeal && hasHarm;
        CombatPanel.Tok other = otherParty(t, ev);
        if (other == null && o.targets != null && !o.targets.isEmpty()) other = o.targets.get(0);
        boolean waits = false;
        for (Map<String, Object> e : fx) {
            String type = CustomAssets.str(e, "type");
            if (only != null) {
                boolean in = false;
                for (Map<String, Object> x : only) if (x.equals(e)) in = true; // effects(a) gives fresh copies: match by content
                if (!in) continue;
            } else {
                // an effect that happens only once the roll succeeds / fails
                String rs = CustomAssets.str(e, "resolve");
                boolean onSuccess = FeatureSchema.RS_SUCCESS.equals(rs), onFailure = FeatureSchema.RS_FAILURE.equals(rs);
                if (onSuccess || onFailure) {
                    if (undecided(ev)) {
                        ev.deferred.add(new Deferred(o, e));
                        waits = true;
                        continue;
                    }
                    if (ev != null && ev.hasOutcome && (onSuccess != ev.success)) continue;
                }
            }
            List<CombatPanel.Tok> targets = targets(e, other);
            curTargets = targets;
            if (healHarm && FeatureSchema.F_HEAL.equals(type)) targets.removeIf(x -> !ally(t, x));
            if (healHarm && FeatureSchema.F_DAMAGE.equals(type)) targets.removeIf(x -> ally(t, x));
            for (CombatPanel.Tok x : targets) {
                Ctx c = new Ctx(t, x == t ? other : x, a, ev);
                // a lasting modifier's Only-when is read whenever it's looked at (FeatureRuntime.live), not when it starts
                if (!lastingModifier(e) && !test(FeatureSchema.entries(e, "when"), c)) continue;
                effect(e, x, other);
            }
            if (targets.isEmpty() && (FeatureSchema.F_SIGNAL.equals(type) || FeatureSchema.F_ROLL.equals(type) || FeatureSchema.F_REROLL.equals(type)
                    || FeatureSchema.F_PREVENT.equals(type))) {
                if (test(FeatureSchema.entries(e, "when"), new Ctx(t, other, a, ev))) effect(e, t, other);
            }
        }
        for (Map.Entry<CombatSpells.Effect, CombatPanel.Tok> en : lastingOn.entrySet()) {
            CombatSpells.Effect e = en.getKey();
            CombatPanel.Tok x = en.getValue();
            for (CombatSpells.Effect old : new ArrayList<>(x.effects)) {
                if (old.feature && old.key.equals(e.key) && old.caster.equals(e.caster) && old.form.isEmpty() == e.form.isEmpty()) host.removeEffect(x, old);
            }
            List<String> want = new ArrayList<>(e.conds);
            e.conds.clear();
            for (String cnd : want) {
                if (immune(x, cnd)) o.log.add(x.label + " is immune to " + cnd);
                else e.conds.add(cnd);
            }
            host.addEffect(x, e);
            o.log.add((x == t ? "" : x.label + " ") + "under " + a.f.name + " (" + durationText(e) + ")");
            if (!e.form.isEmpty()) host.shape(x, e);
            if (e.conc) host.concentrate(t, a.f.name);
            for (Map<String, Object> en2 : e.fx) {
                if (FeatureSchema.F_PREVENT.equals(en2.get("type")) && FeatureSchema.values(en2).contains(FeatureSchema.V_NO_SPELLS)
                        && !x.concentration.isEmpty() && !(e.conc && x == t)) host.endConcentration(x, a.f.name);
            }
        }
        if (waits) o.log.add("the rest waits for the roll's result");
        // signals go out once the use's own lasting effects are on (features listening for them check "while raging")
        for (Runnable r : afterLasting) r.run();
    }

    // Creatures an effect lands on
    List<CombatPanel.Tok> targets(Map<String, Object> e, CombatPanel.Tok other) {
        List<String> who = FeatureSchema.actors(e);
        List<CombatPanel.Tok> out = new ArrayList<>();
        Map<String, Object> w = FeatureSchema.map(e.get("who"));
        Map<String, Object> tg = FeatureSchema.map(e.get("targeting"));
        if (who.isEmpty()) who = Collections.singletonList("Self");
        boolean group0 = who.contains("Any Ally") || who.contains("Any Enemy") || who.contains("Any Creature") || who.contains("Marked Creature");
        // with a group, Self is one of the eligible creatures: picked targets decide whether you're in
        if (who.contains("Self") && !(group0 && o.targets != null && !o.targets.contains(t))) out.add(t);
        if (who.contains("Target") && other != null && !out.contains(other)) out.add(other);
        if (who.contains("Actor") && ev != null && ev.actor != null && !out.contains(ev.actor)) out.add(ev.actor);
        if (who.contains("Aimed At") && ev != null && ev.target != null && !out.contains(ev.target)) out.add(ev.target);
        boolean group = who.contains("Any Ally") || who.contains("Any Enemy") || who.contains("Any Creature") || who.contains("Marked Creature");
        if (group) {
            List<CombatPanel.Tok> cands = candidates(t, a, e, ev);
            cands.remove(t);
            if (o.targets != null) {
                for (CombatPanel.Tok x : o.targets) if (cands.contains(x) && !out.contains(x)) out.add(x);
            } else if (who.contains("Area of Effect")) {
                for (CombatPanel.Tok x : cands) if (!out.contains(x)) out.add(x);
            } else {
                int max = CustomAssets.intVal(tg, "max", 1);
                // on a trigger you started (your attack), "any enemy" means another one than the creature it was aimed at
                if (ev != null && ev.actor == t && ev.target != null && !who.contains("Target")) cands.remove(ev.target);
                for (CombatPanel.Tok x : cands) {
                    if (max > 0 && out.size() >= max) break;
                    if (!out.contains(x)) out.add(x);
                }
            }
            if (!who.contains("Self") && o.targets != null && o.targets.contains(t) && who.contains("Any Ally") && !out.contains(t)) out.add(t);
        }
        // every creature (but you) within N feet of the other party, that creature included (Mass Fear)
        if (who.contains(FeatureSchema.A_AREA_TARGET) && other != null && host != null) {
            int ft = Math.max(5, FeatureSchema.subNum(w, FeatureSchema.A_AREA_TARGET, 10));
            for (CombatPanel.Tok x : host.creatures()) {
                if (x == t || x.dead || out.contains(x)) continue;
                if (x != other && host.distance(other, x) > ft) continue;
                if (!test(FeatureSchema.entries(e, "when"), new Ctx(t, x, a, ev))) continue;
                out.add(x);
            }
        }
        return out;
    }

    int dc() {
        Map<String, Object> tg = null;
        for (Map<String, Object> e : effects(a)) {
            Map<String, Object> m = FeatureSchema.map(e.get("targeting"));
            if (FeatureSchema.M_SAVE.equals(m.get("mode"))) { tg = m; break; }
        }
        return dcOf(t, a, tg);
    }

    // Save (or attack) gate for one creature; null = the effect just happens
    Boolean gate(Map<String, Object> e, CombatPanel.Tok x) {
        Map<String, Object> tg = FeatureSchema.map(e.get("targeting"));
        String mode = CustomAssets.str(tg, "mode");
        if (FeatureSchema.M_SAVE.equals(mode)) {
            List<String> abs = FeatureSchema.abbrs(CustomAssets.list(tg, "saves"));
            String ab = abs.isEmpty() ? "CON" : abs.get(0);
            String k = x.uid + "|" + ab;
            SaveResult r = saves.get(k);
            if (r == null) {
                int dc = dcOf(t, a, tg);
                r = host.save(x, ab, dc, x == t ? null : t);
                saves.put(k, r);
                if (!ally(t, x)) count(t, FeatureSchema.V_FORCED_SAVE);
                o.log.add(x.label + " " + ab + " save " + r.total + " vs DC " + dc + (r.success ? " (success)" : " (failure)"));
            }
            // an enemy saves to avoid the effect; you (or an ally) save to get it (Relentless Rage)
            return ally(t, x) ? !r.success : r.success;
        }
        if (FeatureSchema.M_ATTACK.equals(mode) && x != t) {
            boolean[] hr = attacks.get(x);
            if (hr == null) {
                hr = featureAttack(t, a, x, tg);
                attacks.put(x, hr);
                o.log.add("attack on " + x.label + (hr[0] ? (hr[1] ? ": critical hit" : ": hit") : ": miss"));
            }
            return hr[0] ? Boolean.FALSE : Boolean.TRUE; // "success" here = the target avoided it
        }
        return null;
    }

    void effect(Map<String, Object> e, CombatPanel.Tok x, CombatPanel.Tok other) {
        String type = CustomAssets.str(e, "type");
        if (o.skip.contains(type)) return;
        // an always-on part of a feature that also has triggers: the trigger leaves it alone (it's already in force)
        if (isPassive(a) && ev != null && !FeatureSchema.A_ACTIVE.equals(ev.type) && FeatureSchema.D_PERM.equals(durationOf(a, e))) return;
        List<String> vals = FeatureSchema.values(e);
        String dur = durationOf(a, e);
        boolean instant = FeatureSchema.D_INSTANT.equals(dur);
        Boolean avoided = gate(e, x);
        String onSave = CustomAssets.str(FeatureSchema.map(e.get("targeting")), "onSave");
        if (avoided != null && "Succeeds".equals(onSave)) avoided = !avoided;
        else if (avoided != null && "Either".equals(onSave)) avoided = false;
        boolean half = CustomAssets.bool(FeatureSchema.map(e.get("targeting")), "half");
        Map<?, ?> rec = t.source;
        int lv = a.clsLevel;
        switch (type) {
            case FeatureSchema.F_DAMAGE: {
                if (avoided != null && avoided && !half) return;
                String dtype = damageType(e, other);
                ClassFeatures.Dice d = ClassFeatures.Dice.of(e.get("dice"));
                boolean onHit = ev != null && (FeatureSchema.A_HIT.equals(ev.type) || FeatureSchema.A_DAMAGE.equals(ev.type)) && x == ev.target && x != t;
                if (onHit && d != null && avoided == null) {
                    // joins the hit's damage (doubled on a Critical Hit)
                    int cnt = d.count(rec, lv);
                    ev.extra.add(new Extra(a.f.name, dtype, cnt, d.sides(rec, lv), d.flat(rec, lv)));
                    o.log.add("+" + d.text(rec, lv) + " " + dtype.toLowerCase());
                    return;
                }
                int amt = d != null ? d.roll(host.rng(), rec, lv) : number(e, t, lv);
                if (spentAny() && d != null) amt = rollTimes(d, rec, lv, spent);
                amt = share(e, x, amt);
                Map<String, Object> tg = FeatureSchema.map(e.get("targeting"));
                if (avoided != null && FeatureSchema.M_SAVE.equals(tg.get("mode"))) {
                    List<String> abs = FeatureSchema.abbrs(CustomAssets.list(tg, "saves"));
                    amt = saveDamage(x, abs.isEmpty() ? "CON" : abs.get(0), amt, avoided, half, t);
                } else if (avoided != null && avoided) amt /= 2;
                if (amt <= 0) {
                    o.log.add(x.label + " takes no damage");
                    return;
                }
                int lost = host.damage(x, amt, dtype, t);
                o.log.add(x.label + " takes " + amt + " " + dtype.toLowerCase() + (lost < amt ? " (" + lost + " after Temporary HP / resistance)" : ""));
                if (!ally(t, x)) count(t, FeatureSchema.V_ATTACKED);
                return;
            }
            case FeatureSchema.F_HEAL: {
                if (avoided != null && avoided) return;
                if (vals.contains(FeatureSchema.V_MAX_HP) && !instant) { lasting(e, x, dur); return; }
                ClassFeatures.Dice d = ClassFeatures.Dice.of(e.get("dice"));
                int amt;
                if (spentAny()) amt = d != null && d.count(rec, lv) > 0 ? rollTimes(d, rec, lv, spent) : spent + (d != null ? d.flat(rec, lv) : 0);
                else amt = d != null ? healRoll(d, rec, lv, x) : number(e, t, lv);
                amt = share(e, x, amt);
                if (vals.contains(FeatureSchema.V_TEMP_HP)) {
                    if (amt > x.tempHp) x.tempHp = amt;
                    o.log.add((x == t ? "gains " : x.label + " gains ") + amt + " Temporary Hit Points");
                }
                if (vals.contains(FeatureSchema.V_NORMAL_HP)) {
                    int got = host.heal(x, amt);
                    o.log.add((x == t ? "regains " : x.label + " regains ") + got + " HP");
                }
                return;
            }
            case FeatureSchema.F_APPLY: {
                if (avoided != null && avoided) return;
                List<String> conds = new ArrayList<>();
                for (String v : vals) if (!"Asset Condition".equals(v) && !"Concentration".equals(v)) conds.add(v);
                conds.addAll(FeatureSchema.sub(e, "Asset Condition"));
                if (instant) {
                    for (String cnd : conds) {
                        if (immune(x, cnd)) { o.log.add(x.label + " is immune to " + cnd); continue; }
                        host.addCondition(x, cnd);
                        o.log.add(x.label + " is " + cnd);
                    }
                    if (ev != null) fireConditions(x, conds, true);
                } else {
                    CombatSpells.Effect le = lasting(e, x, dur);
                    for (String cnd : conds) if (!le.conds.contains(cnd)) le.conds.add(cnd);
                    o.log.add(x.label + " is " + String.join(" and ", conds));
                }
                return;
            }
            case FeatureSchema.F_REMOVE: {
                if (avoided != null && avoided) return;
                int each = Math.max(0, CustomAssets.intVal(e, "cost", 0));
                for (String v : vals) {
                    if ("Asset Condition".equals(v) || V_END_EFFECT.equals(v)) continue;
                    if (!hasCond(x, v)) continue;
                    if (each > 0 && usesLeft(t, a) >= 0) {
                        if (usesLeft(t, a) < each) continue;
                        spendUses(t, a, each);
                    }
                    host.removeCondition(x, v);
                    for (CombatSpells.Effect fx : new ArrayList<>(x.effects)) if (fx.conds.contains(v)) fx.conds.remove(v);
                    o.log.add("ends " + v + " on " + (x == t ? "itself" : x.label));
                }
                for (String s : FeatureSchema.sub(e, "Asset Condition")) if (hasCond(x, s)) host.removeCondition(x, s);
                for (String name : FeatureSchema.sub(e, V_END_EFFECT)) {
                    for (CombatSpells.Effect fx : new ArrayList<>(x.effects)) if (fx.spell.equals(name)) { host.removeEffect(x, fx); o.log.add("ends " + name + " on " + x.label); }
                }
                return;
            }
            case FeatureSchema.F_RESOURCE:
                resource(e, x, vals);
                return;
            case FeatureSchema.F_ACTION: {
                for (String v : vals) {
                    if (FeatureSchema.V_EXTRA_ATTACK.equals(v)) continue;
                    int n = Math.max(1, number(e, t, lv));
                    if (FeatureSchema.V_IMMEDIATE_ATTACK.equals(v)) {
                        // you attack the affected creature right now (your other party when the effect is on you)
                        CombatPanel.Tok foe = x != t ? x : other;
                        if (foe == null || foe.down()) continue;
                        o.log.add("attacks " + foe.label + " now");
                        CombatPanel.Tok f2 = foe;
                        int n2 = n;
                        afterLasting.add(() -> host.grant(t, v, n2, f2));
                        continue;
                    }
                    host.grant(x, v, n, other);
                    o.log.add(grantText(v, n));
                }
                return;
            }
            case FeatureSchema.F_WARD:
                if (avoided != null && avoided) return;
                ward(e, x, vals, instant ? durationOf(a, null) : dur);
                return;
            case FeatureSchema.F_MOVE: {
                if (avoided != null && avoided) return;
                int ft = Math.max(0, number(e, t, lv));
                for (String v : vals) {
                    if ("Extra Movement".equals(v)) {
                        host.grant(x, "Extra Movement", ft, other);
                        o.log.add((x == t ? "" : x.label + " ") + "can move " + ft + " more feet");
                    } else if (FeatureSchema.V_FREE_MOVE.equals(v)) {
                        host.grant(x, FeatureSchema.V_FREE_MOVE, ft, other);
                        o.log.add((x == t ? "" : x.label + " ") + "can move " + ft + " ft. without provoking Opportunity Attacks");
                    } else {
                        host.move(x, t, v, ft);
                        o.log.add(v.toLowerCase() + " " + (x == t ? "itself" : x.label) + " up to " + ft + " ft.");
                    }
                }
                return;
            }
            case FeatureSchema.F_SHAPE: {
                CombatSpells.Effect le = lasting(e, x, dur);
                le.form = o.form == null ? "" : o.form;
                return;
            }
            case FeatureSchema.F_SPELL: {
                List<String> spells = FeatureSchema.sub(e, FeatureSchema.V_ASSET_SPELL);
                if (vals.contains(FeatureSchema.V_CAST_FREE) || vals.contains(FeatureSchema.V_CAST_WILL)) {
                    int n = vals.contains(FeatureSchema.V_CAST_WILL) ? 99 : Math.max(1, number(e, t, lv));
                    for (String s : spells) {
                        host.freeCast(x, a.f.name, s, n);
                        o.log.add("can cast " + s + " without a slot");
                    }
                }
                return;
            }
            case FeatureSchema.F_MARK: {
                if (avoided != null && avoided) return;
                int id = Math.max(1, number(e, t, lv));
                if (vals.contains(FeatureSchema.V_CLEAR_MARK)) {
                    for (CombatSpells.Effect fx : new ArrayList<>(x.effects)) if (fx.feature && fx.mark == id && fx.caster.equals(t.uid)) host.removeEffect(x, fx);
                } else {
                    CombatSpells.Effect le = lasting(e, x, instant ? durationOf(a, null) : dur);
                    le.mark = id;
                    o.log.add("marks " + x.label);
                }
                return;
            }
            case FeatureSchema.F_SIGNAL: {
                int id = number(e, t, lv);
                afterLasting.add(() -> signal(t, id, other, ev));
                return;
            }
            case FeatureSchema.F_ROLL: case FeatureSchema.F_REROLL: case FeatureSchema.F_PREVENT: case FeatureSchema.F_AC: {
                if (avoided != null && avoided) return;
                boolean onEvent = ev != null && !FeatureSchema.A_ACTIVE.equals(ev.type);
                // an instant entry changes the roll that triggered it
                if (onEvent && instant && changeEvent(e, x, type, vals)) return;
                if (instant && !continuous(type, vals)) return;
                // a lasting one becomes an effect; it also covers the triggering roll when that's the holder's own, still unresolved roll
                if (onEvent && eventRoll(ev) && x == ev.actor && !ev.hasOutcome && !FeatureSchema.F_AC.equals(type))
                    changeEvent(e, x, type, vals);
                lasting(e, x, instant ? durationOf(a, null) : dur);
                return;
            }
            case FeatureSchema.F_SUMMON:
                o.log.add("summoning isn't modeled on the board (add the creature with + Place Token)");
                return;
            default: {
                // always-on kinds carried by a lasting effect while it lasts
                if (avoided != null && avoided) return;
                if (instant) dur = durationOf(a, null);
                if (FeatureSchema.D_INSTANT.equals(dur)) return;
                if (FeatureSchema.F_AFFINITY.equals(type)) coverTriggeringDamage(e, x, vals);
                lasting(e, x, dur);
            }
        }
    }

    // An affinity taken before damage lands (HP Change · Start of, on the creature taking it) also covers that damage:
    // Resistance halves it, Immunity cancels it (when the creature didn't already have it for every type involved)
    void coverTriggeringDamage(Map<String, Object> e, CombatPanel.Tok x, List<String> vals) {
        if (ev == null || !FeatureSchema.A_HP_CHANGE.equals(ev.type) || !T_START.equals(ev.timing) || ev.actor != x || ev.amount >= 0) return;
        List<String> types = affinityTypes(e);
        if (ev.damageTypes.isEmpty() || !types.containsAll(ev.damageTypes)) return;
        Map<String, Integer> had = x.damageMods();
        boolean already = true;
        for (String ty : ev.damageTypes) {
            int mask = had.getOrDefault(DamageRules.normalizeType(ty), 0);
            if ((mask & (DamageRules.RESIST | DamageRules.IMMUNE)) == 0) already = false;
        }
        if (already) return;
        if (vals.contains("Immunity")) { ev.negate = true; o.log.add("immune to this damage"); }
        else if (vals.contains(FeatureSchema.V_RESIST)) { ev.halve = true; o.log.add("Resistance to this damage (halved)"); }
    }

    // The damage types an affinity entry names (Triggering Damage Type: the triggering event's)
    List<String> affinityTypes(Map<String, Object> e) {
        List<String> out = new ArrayList<>(FeatureSchema.sub(e, FeatureSchema.V_DMG_TYPE));
        if (FeatureSchema.values(e).contains(FeatureSchema.V_TRIGGER_TYPE) && ev != null) for (String ty : ev.damageTypes) if (!out.contains(ty)) out.add(ty);
        return out;
    }

    // Wards (FeatureSchema.F_WARD): made, topped up, or used to take another creature's damage
    void ward(Map<String, Object> e, CombatPanel.Tok x, List<String> vals, String dur) {
        int lv = a.clsLevel;
        Map<?, ?> rec = t.source;
        ClassFeatures.Dice d = ClassFeatures.Dice.of(e.get("dice"));
        if (vals.contains(FeatureSchema.V_WARD_ABSORB)) {
            // your ward takes the damage the triggering event is about to deal (Projected Ward)
            CombatSpells.Effect w = wardOf(t, t);
            if (ev == null || ev.amount >= 0 || w == null) {
                o.log.add("no ward to take it");
                return;
            }
            int left = Math.max(0, -ev.amount - ev.reduce);
            int taken = Math.min(left, w.wardHp);
            w.wardHp -= taken;
            ev.reduce += taken;
            o.log.add("its ward takes " + taken + " damage (" + w.wardHp + " left)");
            return;
        }
        if (vals.contains(FeatureSchema.V_WARD_RESTORE)) {
            CombatSpells.Effect w = wardOf(x, t);
            if (w == null) return;
            int n = d != null ? d.roll(host.rng(), rec, lv) : number(e, t, lv);
            int before = w.wardHp;
            w.wardHp = Math.min(w.wardMax, w.wardHp + Math.max(0, n));
            o.log.add((x == t ? "its" : x.label + "'s") + " ward regains " + (w.wardHp - before) + " (" + w.wardHp + "/" + w.wardMax + ")");
            return;
        }
        if (FeatureSchema.D_INSTANT.equals(dur)) dur = FeatureSchema.D_LONG; // a ward lasts until it's used up or replaced
        // a feature keeps one ward at a time: making a new one ends the old (on whichever creature it was)
        for (CombatPanel.Tok c : host.creatures()) {
            if (c == x) continue;
            for (CombatSpells.Effect old : new ArrayList<>(c.effects)) {
                if (old.feature && old.key.equals(a.key()) && old.caster.equals(t.uid) && (old.wardMax > 0 || old.wardDice > 0)) host.removeEffect(c, old);
            }
        }
        CombatSpells.Effect le = lasting(e, x, dur);
        if (vals.contains(FeatureSchema.V_WARD_DICE)) {
            int count = spentAny() ? spent : d != null ? d.count(rec, lv) : Math.max(1, number(e, t, lv));
            le.wardDice = Math.max(1, count);
            le.wardSides = d != null ? d.sides(rec, lv) : 8;
            o.log.add((x == t ? "" : x.label + " gets ") + "a ward of " + le.wardDice + "d" + le.wardSides);
        } else {
            int n = d != null ? (spentAny() ? rollTimes(d, rec, lv, spent) : d.roll(host.rng(), rec, lv)) : number(e, t, lv);
            le.wardHp = le.wardMax = Math.max(1, n);
            o.log.add((x == t ? "" : x.label + " gets ") + "a ward of " + le.wardHp + " Hit Points");
        }
    }

    boolean spentAny() { return CustomAssets.bool(uses(a), "spendAny"); }

    // targeting.split: the entry is rolled once (the first creature's roll, or the host's) and divided among its creatures,
    // by the player's shares or evenly (the first ones get the remainder)
    int share(Map<String, Object> e, CombatPanel.Tok x, int rolled) {
        if (!CustomAssets.bool(FeatureSchema.map(e.get("targeting")), "split")) return rolled;
        Integer total = splitTotals.get(e);
        if (total == null) {
            total = o.splitTotal >= 0 ? o.splitTotal : rolled;
            splitTotals.put(e, total);
            o.log.add(total + " divided among " + curTargets.size() + " creature" + (curTargets.size() == 1 ? "" : "s"));
        }
        if (o.shares != null) {
            int given = 0;
            for (Map.Entry<CombatPanel.Tok, Integer> en : o.shares.entrySet()) if (en.getKey() != x) given += Math.max(0, en.getValue());
            return Math.max(0, Math.min(total - Math.min(total, given), o.shares.getOrDefault(x, 0)));
        }
        int n = Math.max(1, curTargets.size()), i = Math.max(0, curTargets.indexOf(x));
        return total / n + (i < total % n ? 1 : 0);
    }

    String damageType(Map<String, Object> e, CombatPanel.Tok other) {
        List<String> types = FeatureSchema.sub(e, FeatureSchema.V_DMG_TYPE);
        if (o.damageType != null && types.contains(o.damageType)) return o.damageType;
        if (FeatureSchema.values(e).contains(FeatureSchema.V_SAME_DAMAGE) || types.isEmpty()) {
            if (ev != null && !ev.damageTypes.isEmpty()) return ev.damageTypes.get(0);
            if (ev != null && ev.attack != null) return ev.attack.damageType;
            return types.isEmpty() ? "Force" : types.get(0);
        }
        return types.get(0);
    }

    int healRoll(ClassFeatures.Dice d, Map<?, ?> rec, int lv, CombatPanel.Tok x) {
        Event hev = new Event(FeatureSchema.A_HP_CHANGE).by(t).at(x);
        hev.kind = "heal";
        RollMods rm = rollMods(t, x, hev);
        if (rm.maxDice) return d.count(rec, lv) * d.sides(rec, lv) + d.flat(rec, lv) + rm.flat;
        return d.roll(host.rng(), rec, lv) + rm.flat;
    }

    int rollTimes(ClassFeatures.Dice d, Map<?, ?> rec, int lv, int times) {
        int s = 0;
        for (int i = 0; i < times; i++) s += d.roll(host.rng(), rec, lv) - d.flat(rec, lv);
        return s + d.flat(rec, lv);
    }

    // Instant roll / damage changes on the triggering event; false = nothing to change (it becomes lasting instead)
    boolean changeEvent(Map<String, Object> e, CombatPanel.Tok x, String type, List<String> vals) {
        int lv = a.clsLevel;
        if (FeatureSchema.F_AC.equals(type)) {
            if (!vals.contains(FeatureSchema.V_FLAT_AC)) return false;
            int n = roll(e, t, lv);
            ev.acBonus += n;
            o.log.add("+" + n + " AC against it");
            return true;
        }
        if (FeatureSchema.F_PREVENT.equals(type)) {
            boolean any = false;
            if (vals.contains(FeatureSchema.V_NEGATE)) { ev.negate = true; o.log.add("negates it"); any = true; }
            if (vals.contains(FeatureSchema.V_HALVE)) { ev.halve = true; o.log.add("halves the damage"); any = true; }
            if (vals.contains(FeatureSchema.V_REDUCE)) {
                int n = roll(e, t, lv);
                ev.reduce += n;
                o.log.add("reduces the damage by " + n);
                any = true;
            }
            if (vals.contains(FeatureSchema.V_STAY_UP)) {
                ev.stayAt = Math.max(ev.stayAt, Math.max(1, number(e, t, lv)));
                if (x.hp < ev.stayAt) x.hp = Math.min(Math.max(1, x.maxHp), ev.stayAt); // it drops to that instead of 0, before anything else of this use (healing) lands
                o.log.add((x == t ? "" : x.label + " ") + "drops to " + ev.stayAt + " HP instead of 0");
                any = true;
            }
            return any;
        }
        if (FeatureSchema.F_REROLL.equals(type)) {
            if (namesRoll(e) && !covers(e, ev)) return false;
            if (vals.contains(FeatureSchema.V_REROLL)) { ev.reroll = true; ev.rerollBonus += number(e, t, lv); o.log.add("rerolls" + (ev.rerollBonus != 0 ? " with +" + ev.rerollBonus : "")); }
            if (vals.contains(FeatureSchema.V_REROLL_ADV)) { ev.reroll = true; ev.rerollAdv = true; o.log.add("rerolls with Advantage"); }
            if (vals.contains(FeatureSchema.V_MIN_DIE)) ev.minNatural = Math.max(ev.minNatural, number(e, t, lv));
            if (vals.contains(FeatureSchema.V_SET_DIE)) { ev.setNatural = Math.max(1, Math.min(20, number(e, t, lv))); o.log.add("the d20 becomes " + ev.setNatural); }
            if (vals.contains(FeatureSchema.V_STORED_ROLL)) {
                // one of the numbers kept in the Stored Rolls pool its Uses spend (Portent)
                List<Integer> left = t.featureRolls.get(poolKey(t, a));
                if (left == null || left.isEmpty()) o.log.add("no stored roll left");
                else {
                    int i = o.stored >= 0 && o.stored < left.size() ? o.stored : bestStored(left, x);
                    ev.setNatural = left.remove(i);
                    o.log.add("the d20 becomes " + ev.setNatural + " (a stored roll)");
                }
            }
            if (vals.contains(FeatureSchema.V_SCORE_MIN) && x.source != null) ev.scoreMin = Math.max(ev.scoreMin, CharacterStorage.recStatsMap(x.source).getOrDefault(ev.ability, 0));
            return true;
        }
        // Modify Roll on the triggering roll
        if (namesRoll(e) && !covers(e, ev) && !("damage".equals(ev.kind) || FeatureSchema.A_DAMAGE.equals(ev.type) || hitEvent())) return false;
        boolean any = false;
        if (vals.contains(FeatureSchema.V_ADV)) { ev.advAdded = true; o.log.add("Advantage"); any = true; }
        if (vals.contains(FeatureSchema.V_DIS)) { ev.disAdded = true; o.log.add("Disadvantage"); any = true; }
        if (vals.contains(FeatureSchema.V_NO_ADV)) { ev.cancelAdv = true; o.log.add("no Advantage on the roll"); any = true; }
        if (vals.contains("Cancel Disadvantage")) { ev.cancelDis = true; o.log.add("no Disadvantage on the roll"); any = true; }
        if (vals.contains(FeatureSchema.V_FORCE_HIT)) { ev.forceHit = true; o.log.add("the miss becomes a hit"); any = true; }
        if (vals.contains(V_MAX_DICE)) { ev.maxDice = true; any = true; }
        ClassFeatures.Dice d = ClassFeatures.Dice.of(e.get("dice"));
        ClassFeatures.Amount am = ClassFeatures.Amount.of(e.get("amount"));
        if (d != null || am != null) {
            boolean damage = vals.contains(FeatureSchema.V_DAMAGE) && (hitEvent() || FeatureSchema.A_DAMAGE.equals(ev.type));
            if (damage && d != null) {
                ev.extra.add(new Extra(a.f.name, ev.damageTypes.isEmpty() ? "" : ev.damageTypes.get(0), d.count(t.source, lv), d.sides(t.source, lv), d.flat(t.source, lv)));
                o.log.add("+" + d.text(t.source, lv) + " damage");
            } else if (damage) {
                int n = am.eval(t.source, lv);
                ev.extra.add(new Extra(a.f.name, ev.damageTypes.isEmpty() ? "" : ev.damageTypes.get(0), 0, 0, n));
                o.log.add("+" + n + " damage");
            } else {
                int n = d != null ? d.roll(host.rng(), t.source, lv) : am.eval(t.source, lv);
                boolean subtract = x != t && !ally(t, x) && !against(e);
                ev.bonus += subtract ? -n : n;
                o.log.add((subtract ? "−" : "+") + n + " to the roll" + (d != null ? " (" + d.text(t.source, lv) + ")" : ""));
            }
            any = true;
        }
        return any;
    }

    // The stored number that serves the feature's user best: the lowest that makes an ally's roll succeed (else the
    // highest), or the highest that makes an enemy's roll fail (else the lowest)
    int bestStored(List<Integer> left, CombatPanel.Tok roller) {
        boolean helping = roller == null || ally(t, roller);
        int mod = ev.total - ev.natural + ev.bonus, dc = ev.dc + (hitEvent() ? ev.acBonus : 0);
        int best = -1;
        for (int i = 0; i < left.size(); i++) {
            int v = left.get(i);
            boolean ok = hitEvent() ? (v == 20 || (v != 1 && v + mod >= dc)) : v + mod >= dc;
            if (helping && ok && (best < 0 || v < left.get(best))) best = i;
            if (!helping && !ok && (best < 0 || v > left.get(best))) best = i;
        }
        if (best >= 0) return best;
        int ext = 0;
        for (int i = 1; i < left.size(); i++) if (helping ? left.get(i) > left.get(ext) : left.get(i) < left.get(ext)) ext = i;
        return ext;
    }

    boolean against(Map<String, Object> e) { return CustomAssets.bool(e, "against"); }

    boolean hitEvent() { return ev != null && FeatureSchema.A_HIT.equals(ev.type); }

    // Puts an entry on creature x as part of this use's lasting effect (one Effect per creature and duration)
    CombatSpells.Effect lasting(Map<String, Object> e, CombatPanel.Tok x, String dur) {
        Map<String, Object> d = duration(a);
        String k = x.uid + "|" + dur;
        CombatSpells.Effect le = lasting.get(k);
        if (le == null) {
            le = new CombatSpells.Effect();
            le.spell = a.f.name;
            le.caster = t.uid;
            le.feature = true;
            le.choice = a.cls;
            le.key = a.key();
            le.lv = a.clsLevel;
            le.castRound = host.round();
            le.dc = dc();
            le.conc = CustomAssets.bool(d, "concentration") || FeatureSchema.D_CONC.equals(dur);
            if (CustomAssets.bool(d, "endsEarly")) le.ends = FeatureSchema.entries(d, "endCondition");
            setDuration(le, dur, t);
            for (CombatPanel.Tok c : new CombatPanel.Tok[]{t, x}) {
                for (Map.Entry<String, Integer> en : c.events.entrySet()) le.base.put(c.uid + "|" + en.getKey(), en.getValue());
            }
            le.base.put("#turn", turnCount);
            lasting.put(k, le);
            lastingOn.put(le, x);
        }
        // a save-gated effect the creature shakes off with a repeat save at the end of each of its turns
        Map<String, Object> tgm = FeatureSchema.map(e.get("targeting"));
        if (CustomAssets.bool(tgm, "repeat") && FeatureSchema.M_SAVE.equals(tgm.get("mode")) && le.endSave.isEmpty()) {
            List<String> abs = FeatureSchema.abbrs(CustomAssets.list(tgm, "saves"));
            le.endSave = abs.isEmpty() ? "CON" : abs.get(0);
            le.dc = dcOf(t, a, tgm);
        }
        List<String> vals = FeatureSchema.values(e);
        if (FeatureSchema.F_PREVENT.equals(e.get("type"))) {
            if (vals.contains("Prevent Reactions")) le.noReactions = true;
            if (vals.contains("Prevent Opportunity Attacks")) le.noOA = true;
        }
        if (!FeatureSchema.F_APPLY.equals(e.get("type")) && !FeatureSchema.F_SHAPE.equals(e.get("type")) && !FeatureSchema.F_MARK.equals(e.get("type"))) {
            Map<String, Object> copy = new LinkedHashMap<>(e);
            copy.remove("targeting");
            // "Triggering Damage Type": the type of the damage that started it, fixed now (Superior Hunter's Defense)
            if (FeatureSchema.F_AFFINITY.equals(e.get("type")) && vals.contains(FeatureSchema.V_TRIGGER_TYPE)) {
                List<Object> nv = new ArrayList<>();
                for (String v : vals) if (!FeatureSchema.V_TRIGGER_TYPE.equals(v)) nv.add(v);
                if (!nv.contains(FeatureSchema.V_DMG_TYPE)) nv.add(FeatureSchema.V_DMG_TYPE);
                copy.put("values", nv);
                Map<String, Object> subs = new LinkedHashMap<>(FeatureSchema.map(e.get("subs")));
                subs.put(FeatureSchema.V_DMG_TYPE, new ArrayList<Object>(affinityTypes(e)));
                copy.put("subs", subs);
            }
            // numbers that are rolled once when the effect starts (an AC bonus of a die), not on every look
            String ty = CustomAssets.str(e, "type");
            if (copy.get("dice") instanceof Map && (FeatureSchema.F_AC.equals(ty) || FeatureSchema.F_SPEED.equals(ty) || FeatureSchema.F_STAT.equals(ty) || FeatureSchema.F_SENSE.equals(ty))) {
                copy.put("amount", ClassFeatures.Amount.fixed(roll(e, t, a.clsLevel)).toJson());
                copy.remove("dice");
            }
            le.fx.add(copy);
        }
        return le;
    }

    void resource(Map<String, Object> e, CombatPanel.Tok x, List<String> vals) {
        int lv = a.clsLevel;
        Map<String, Object> extra = FeatureSchema.map(e.get("extra"));
        List<String> res = CustomAssets.list(extra, FeatureSchema.V_TARGET_RES);
        List<String> pools = FeatureSchema.sub(e, FeatureSchema.V_CUSTOM_RES);
        ClassFeatures.Amount am = ClassFeatures.Amount.of(e.get("amount"));
        int n = am == null ? -1 : am.eval(t.source, lv);
        if (vals.contains(FeatureSchema.V_TO_SLOT) || vals.contains(FeatureSchema.V_FROM_SLOT)) {
            int level = Math.max(1, o.slotLevel);
            ClassFeatures.Active pool = pools.isEmpty() ? null : poolByName(t, pools.get(0));
            if (pool == null) return;
            int left = resourceLeft(t, pool.f.name);
            int[] slots = host.slots(t);
            if (vals.contains(FeatureSchema.V_TO_SLOT)) {
                int cost = level < ClassFeatures.SLOT_COST.length ? ClassFeatures.SLOT_COST[level] : 99;
                if (left < cost) return;
                setPool(t, pool, left - cost);
                slots[level - 1]++;
                o.log.add("creates a level " + level + " spell slot (" + cost + " " + pool.f.name + ")");
            } else {
                if (slots[level - 1] <= 0) return;
                slots[level - 1]--;
                setPool(t, pool, left + level);
                o.log.add("turns a level " + level + " slot into " + level + " " + pool.f.name);
            }
            return;
        }
        for (String r : res) {
            if (FeatureSchema.V_CUSTOM_RES.equals(r)) {
                for (String pn : pools) {
                    ClassFeatures.Active pool = poolByName(x, pn);
                    if (pool == null) continue;
                    int left = resourceLeft(x, pn), max = ClassFeatures.maxUses(pool, x.source);
                    int now = left;
                    if (vals.contains(FeatureSchema.V_RESTORE)) now = n < 0 ? max : left + n;
                    if (vals.contains(V_REFILL)) now = Math.max(left, n < 0 ? max : n);
                    if (vals.contains(FeatureSchema.V_SPEND)) now = left - Math.max(1, n);
                    now = Math.max(0, Math.min(max, now));
                    if (now != left) {
                        setPool(x, pool, now);
                        o.log.add((now > left ? "regains " + (now - left) : "spends " + (left - now)) + " " + pn);
                    }
                }
            } else if (FeatureSchema.V_PACT.equals(r)) {
                int[] s = host.slots(x), max = host.maxSlots(x);
                int before = s[9];
                s[9] = Math.min(max[9], n < 0 ? max[9] : s[9] + n);
                if (s[9] != before) o.log.add("regains " + (s[9] - before) + " Pact Magic slot" + (s[9] - before == 1 ? "" : "s"));
            } else if (FeatureSchema.V_SLOTS.equals(r) && vals.contains(FeatureSchema.V_SPEND)) {
                int[] s = host.slots(x);
                for (int lvl = 1; lvl <= 9; lvl++) if (s[lvl - 1] > 0) { s[lvl - 1]--; o.log.add("expends a level " + lvl + " spell slot"); break; }
            } else if (FeatureSchema.V_SLOTS.equals(r)) {
                int[] s = host.slots(x), max = host.maxSlots(x);
                int budget = n < 0 ? 99 : n;
                List<String> got = new ArrayList<>();
                for (int lvl = Math.min(5, 9); lvl >= 1 && budget > 0; lvl--) {
                    while (s[lvl - 1] < max[lvl - 1] && budget >= lvl) {
                        s[lvl - 1]++;
                        budget -= lvl;
                        got.add("level " + lvl);
                    }
                }
                if (!got.isEmpty()) o.log.add("recovers " + String.join(", ", got) + " slot" + (got.size() == 1 ? "" : "s"));
            }
        }
    }
}

static final String V_REFILL = FeatureSchema.V_REFILL_TO;

// ---------------- wards (FeatureSchema.F_WARD) ----------------
// The ward `owner` made on creature x (null = none)
static CombatSpells.Effect wardOf(CombatPanel.Tok x, CombatPanel.Tok owner) {
    if (x == null) return null;
    for (CombatSpells.Effect e : x.effects) if ((e.wardMax > 0 || e.wardHp > 0 || e.wardDice > 0) && (owner == null || e.caster.equals(owner.uid))) return e;
    return null;
}

// Damage about to reach creature x (after resistances) goes through its wards first: a Hit Point ward takes it, a dice
// ward rolls its dice one at a time until the damage is cut to 0 or the dice run out. Returns what's left.
static int absorbWard(CombatPanel.Tok x, int amount) {
    if (x == null || amount <= 0) return amount;
    for (CombatSpells.Effect e : x.effects) {
        if (amount <= 0) break;
        if (e.wardHp > 0) {
            int took = Math.min(e.wardHp, amount);
            e.wardHp -= took;
            amount -= took;
            if (host != null) host.note(x.label + "'s " + e.spell + " ward takes " + took + " damage (" + e.wardHp + " left).");
        } else if (e.wardDice > 0) {
            int cut = 0, used = 0;
            Random r = host != null ? host.rng() : new Random();
            while (e.wardDice > 0 && cut < amount) {
                cut += r.nextInt(Math.max(1, e.wardSides)) + 1;
                e.wardDice--;
                used++;
            }
            int took = Math.min(cut, amount);
            amount -= took;
            if (host != null) host.note(x.label + "'s " + e.spell + " ward spends " + used + "d" + e.wardSides + " and cuts " + took + " damage (" + e.wardDice + " dice left).");
        }
    }
    return amount;
}

// ---------------- spell changes read by the host ----------------
// A spell's damage die for its caster (Spell Damage Die: Foe Slayer's d10 Hunter's Mark); `sides` when nothing changes it
static int spellDie(CombatPanel.Tok caster, String spell, String spellSource, int sides) {
    if (caster == null) return sides;
    Event ev = new Event(FeatureSchema.A_CAST).by(caster);
    ev.spell = true;
    ev.spellName = spell == null ? "" : spell;
    ev.spellSource = spellSource == null ? "" : spellSource;
    for (Mod m : mods(caster)) {
        if (!is(m, FeatureSchema.F_META) || !has(m, FeatureSchema.V_SPELL_DIE)) continue;
        List<String> names = FeatureSchema.sub(m.e, FeatureSchema.V_SPELL_DIE);
        if (!names.isEmpty() && !names.contains(ev.spellName)) continue;
        if (!live(m, null, ev)) continue;
        sides = Math.max(sides, number(m.e, m.owner, m.lv));
    }
    return sides;
}

// Feet added to a spell's range (Increase Spell Range: Improved Elemental Fury); only spells with a range beyond Touch
static int spellRangeBonus(CombatPanel.Tok caster, String spell, int spellLevel, String spellSource, int baseRange) {
    if (caster == null || baseRange <= 5) return 0;
    Event ev = new Event(FeatureSchema.A_CAST).by(caster);
    ev.spell = true;
    ev.spellName = spell == null ? "" : spell;
    ev.spellLevel = spellLevel;
    ev.cantrip = spellLevel == 0;
    ev.spellSource = spellSource == null ? "" : spellSource;
    int b = 0;
    for (Mod m : mods(caster)) {
        if (!is(m, FeatureSchema.F_META) || !has(m, FeatureSchema.V_SPELL_RANGE) || !live(m, null, ev)) continue;
        b += Math.max(0, number(m.e, m.owner, m.lv));
    }
    return b;
}

// Stored Rolls: does the feature use one, and which numbers are left for it
static boolean usesStoredRoll(ClassFeatures.Active a) {
    for (Map<String, Object> e : effects(a)) if (FeatureSchema.F_REROLL.equals(e.get("type")) && FeatureSchema.values(e).contains(FeatureSchema.V_STORED_ROLL)) return true;
    return false;
}

static List<Integer> storedRolls(CombatPanel.Tok t, ClassFeatures.Active a) {
    List<Integer> l = t.featureRolls.get(poolKey(t, a));
    return l == null ? Collections.<Integer>emptyList() : l;
}

// Does any of the feature's effects divide one total among creatures (targeting.split)?
static boolean splits(ClassFeatures.Active a) {
    for (Map<String, Object> e : effects(a)) if (CustomAssets.bool(FeatureSchema.map(e.get("targeting")), "split")) return true;
    return false;
}

// Rolls the total a split effect divides (the host shows it before the player sets the shares)
static int rollSplitTotal(Offer o) {
    for (Map<String, Object> e : effects(o.a)) {
        if (!CustomAssets.bool(FeatureSchema.map(e.get("targeting")), "split")) continue;
        ClassFeatures.Dice d = ClassFeatures.Dice.of(e.get("dice"));
        int lv = o.a.clsLevel;
        o.splitTotal = d != null ? d.roll(host.rng(), o.owner.source, lv) : number(e, o.owner, lv);
        return o.splitTotal;
    }
    return 0;
}

private static boolean eventRoll(Event ev) {
    return ev != null && (!ev.kind.isEmpty() || FeatureSchema.A_HP_CHANGE.equals(ev.type) || FeatureSchema.A_HP_VALUE.equals(ev.type) || FeatureSchema.A_HIT.equals(ev.type));
}

// Kinds that mean something while they last (as opposed to a one-off change to a roll)
private static boolean continuous(String type, List<String> vals) {
    if (FeatureSchema.F_PREVENT.equals(type)) return vals.contains(FeatureSchema.V_NO_MOVE) || vals.contains(FeatureSchema.V_NO_HEAL) || vals.contains(FeatureSchema.V_NO_SPELLS) || vals.contains(FeatureSchema.V_SUPPRESS);
    return true;
}

static String grantText(String v, int n) {
    switch (v) {
        case FeatureSchema.V_EXTRA_ACTION: return "takes one more action";
        case FeatureSchema.V_ATTACK_ACTION: return "can make " + n + " more attack" + (n == 1 ? "" : "s");
        case FeatureSchema.V_UNARMED_STRIKE: return "can make " + n + " Unarmed Strike" + (n == 1 ? "" : "s");
        case "Additional Bonus Action": return "gets another Bonus Action";
        case "Additional Reaction": return "gets another Reaction";
        default: return "takes the " + v + " action";
    }
}

// Damage a creature takes from an effect it saved against: half / none on a success, then features that change it
// (Evasion: none on a success, half on a failure). Fires "Saving Throw · After" with the damage at stake.
static int saveDamage(CombatPanel.Tok who, String ability, int full, boolean success, boolean halfOnSuccess, CombatPanel.Tok source) {
    int base = success ? (halfOnSuccess ? full / 2 : 0) : full;
    if (host == null || full <= 0 || who == null) return base;
    Event ev = new Event(FeatureSchema.A_SAVE).by(who).at(source).timing(T_AFTER);
    ev.kind = "save";
    ev.ability = ability == null ? "" : ability;
    ev.success = success;
    ev.hasOutcome = true;
    ev.amount = full;
    ev.halfOnSuccess = halfOnSuccess;
    remember(ev);
    for (Offer o : offersFor(ev)) if (o.auto) apply(o);
    if (ev.negate) return 0;
    if (ev.halve) return base / 2;
    return Math.max(0, base - ev.reduce);
}

// Save DC for a feature's targeting (Spell DC, an ability, or Fixed + per use)
static int dcOf(CombatPanel.Tok t, ClassFeatures.Active a, Map<String, Object> tg) {
    String dc = tg == null ? "" : CustomAssets.str(tg, "dc");
    if (FeatureSchema.DC_FIXED.equals(dc)) {
        int base = CustomAssets.intVal(tg, "dcValue", 10), per = CustomAssets.intVal(tg, "dcPerUse", 0);
        int max = maxUses(t, a), left = usesLeft(t, a);
        int used = max > 0 && left >= 0 ? Math.max(0, max - left - 1) : 0;
        return base + per * used;
    }
    String ab = Arrays.asList(ClassFeatures.ABILITIES).contains(dc) ? dc : "";
    if (ab.isEmpty() && t.source != null) {
        String cast = ClassData.castingAbility(t.source, a.cls);
        ab = cast == null || cast.isEmpty() ? "WIS" : cast;
    }
    int pb = t.source == null ? 2 : GameData.proficiencyBonus(CharacterStorage.recLevel(t.source));
    return 8 + pb + statMod(t, ab) + (ab.isEmpty() ? 0 : dcBonus(t));
}

// A feature's own attack roll (targeting mode Attack Roll): d20 + PB + its DC ability, Advantage from features. {hit, crit}
static boolean[] featureAttack(CombatPanel.Tok t, ClassFeatures.Active a, CombatPanel.Tok x, Map<String, Object> tg) {
    String dc = CustomAssets.str(tg, "dc");
    String ab = Arrays.asList(ClassFeatures.ABILITIES).contains(dc) ? dc : ClassData.castingAbility(t.source, a.cls);
    if (ab == null || ab.isEmpty()) ab = "WIS";
    int pb = GameData.proficiencyBonus(CharacterStorage.recLevel(t.source));
    RollMods rm = attackMods(t, x, null, true, true);
    Random r = host.rng();
    int d1 = r.nextInt(20) + 1, d2 = r.nextInt(20) + 1;
    int nat = rm.adv && !rm.dis ? Math.max(d1, d2) : rm.dis && !rm.adv ? Math.min(d1, d2) : d1;
    int total = nat + pb + statMod(t, ab) + rm.flat + rm.rollDice(r);
    boolean hit = nat == 20 || (nat != 1 && total >= x.ac);
    return new boolean[]{hit, hit && nat >= rm.critMin};
}

static String durationText(CombatSpells.Effect e) {
    if (e.anyEnds > 0) return "until the end of the turn";
    if (e.casterEnds == 1) return "until the end of this turn";
    if (e.casterEnds == 2) return "until the end of its next turn";
    if (e.casterStarts == 1) return "until the start of its next turn";
    if (e.casterStarts > 1) return e.casterStarts / 10 >= 10 ? "10 minutes" : "1 minute";
    return e.conc ? "while concentrating" : "lasting";
}

// The duration an effect entry lasts ("Same as Feature" = the feature's Duration row)
static String durationOf(ClassFeatures.Active a, Map<String, Object> e) {
    // kinds with no Duration (movement, resources, ending a condition) happen at once
    if (e != null) {
        FeatureSchema.Type spec = FeatureSchema.EFFECTS.get(CustomAssets.str(e, "type"));
        if (spec != null && !spec.has('D')) return FeatureSchema.D_INSTANT;
    }
    String d = e == null ? "" : CustomAssets.str(e, "duration");
    if (d.isEmpty() || FeatureSchema.D_SAME.equals(d) || FeatureSchema.D_CONC.equals(d) || FeatureSchema.D_EARLY.equals(d)) {
        String f = CustomAssets.str(duration(a), "type");
        if (f.isEmpty()) return isPassive(a) ? FeatureSchema.D_PERM : FeatureSchema.D_INSTANT;
        return f;
    }
    return d;
}

static void setDuration(CombatSpells.Effect e, String d, CombatPanel.Tok owner) {
    boolean own = host != null && host.active() == owner;
    switch (d) {
        case FeatureSchema.D_TURN: if (own) e.casterEnds = 1; else e.anyEnds = 1; break;
        case FeatureSchema.D_START: e.casterStarts = 1; break;
        case FeatureSchema.D_END_NEXT: e.casterEnds = own ? 2 : 1; break;
        case FeatureSchema.D_MIN: e.casterStarts = 10; break;
        case FeatureSchema.D_10MIN: e.casterStarts = 100; break;
        default: break; // an hour or longer: kept after the fight
    }
}

// ===============================================================
// Signals, conditions gained / lost
// ===============================================================
static void signal(CombatPanel.Tok from, int id) {
    signal(from, id, null, null);
}

// A signal carries the moment it came from (its other party, damage types, attack) so the features it starts can act on it.
// Optional offers it starts wait in PENDING for the host to ask about (takePending).
static void signal(CombatPanel.Tok from, int id, CombatPanel.Tok other, Event src) {
    if (host == null) return;
    refill(from, FeatureSchema.RP_SIGNAL, id);
    Event ev = new Event(FeatureSchema.A_SIGNAL).by(from).at(other);
    ev.src = src;
    ev.number = id;
    if (src != null) {
        ev.damageTypes.addAll(src.damageTypes);
        ev.attack = src.attack;
        ev.melee = src.melee;
        ev.ranged = src.ranged;
        ev.unarmed = src.unarmed;
        ev.spell = src.spell;
        ev.spellName = src.spellName;
        ev.spellSource = src.spellSource;
    }
    remember(ev);
    for (Offer o : offersFor(ev)) {
        if (o.auto) apply(o);
        else PENDING.add(o);
    }
}

static final List<Offer> PENDING = new ArrayList<>();

static List<Offer> takePending() {
    List<Offer> out = new ArrayList<>(PENDING);
    PENDING.clear();
    return out;
}

static void fireConditions(CombatPanel.Tok t, List<String> conds, boolean gained) {
    for (String c : conds) {
        Event ev = new Event(gained ? FeatureSchema.A_GAINED : FeatureSchema.A_LOST).by(t);
        ev.condition = c;
        fireQuiet(ev);
    }
}

// ===============================================================
// Lifecycle: combat start, turns, rounds, combat end; lasting effects ending early
// ===============================================================
static int turnCount;

static void resetTurnState(CombatPanel.Tok t) {
    t.turnActions.clear();
    t.movedFt = 0;
    t.straightFt = 0;
    t.freeMove = 0;
    t.extraAttacks = 0;
}

// Combat starts (Initiative rolled): per-combat state, then Initiative triggers. Returns the optional offers.
static List<Offer> combatStart(List<CombatPanel.Tok> toks) {
    HISTORY.clear();
    turnCount = 0;
    List<Offer> out = new ArrayList<>();
    for (CombatPanel.Tok t : toks) {
        resetTurnState(t);
        t.events.clear();
        t.eventsBase.clear();
        t.tookTurn = false;
        // pools that refill every turn start full
        for (ClassFeatures.Active a : features(t)) if (perTurnPool(a)) t.featureUses.put(poolKey(t, a), maxUses(t, a));
        refill(t, FeatureSchema.RP_INIT, 0);
    }
    // casts without a slot that always-on features grant (Steps of the Fey, Spell Mastery...) are put on each character
    for (CombatPanel.Tok t : toks) {
        for (ClassFeatures.Active a : features(t)) {
            if (!isPassive(a) || !test(cond(a), new Ctx(t, null, a, null))) continue;
            for (Map<String, Object> e : effects(a)) {
                if (!FeatureSchema.F_SPELL.equals(e.get("type"))) continue;
                List<String> v = FeatureSchema.values(e);
                if (!v.contains(FeatureSchema.V_CAST_FREE) && !v.contains(FeatureSchema.V_CAST_WILL)) continue;
                int n = v.contains(FeatureSchema.V_CAST_WILL) ? 99 : Math.max(1, number(e, t, a.clsLevel));
                for (String s : FeatureSchema.sub(e, FeatureSchema.V_ASSET_SPELL)) host.freeCast(t, a.f.name, s, n);
            }
        }
    }
    for (CombatPanel.Tok t : toks) {
        if (!PC.equals(t.kind)) continue;
        Event ev = new Event(FeatureSchema.A_INIT).by(t).timing(T_AFTER);
        ev.kind = "init";
        out.addAll(fire(ev));
    }
    return out;
}

static List<Offer> roundStart(int round) {
    if (host == null) return Collections.emptyList();
    for (CombatPanel.Tok t : host.creatures()) refill(t, FeatureSchema.RP_ROUNDS, round);
    Event ev = new Event(FeatureSchema.A_ROUND);
    ev.number = round;
    return fire(ev);
}

static List<Offer> turnStart(CombatPanel.Tok t) {
    if (host == null || t == null) return Collections.emptyList();
    turnCount++;
    resetTurnState(t);
    t.tookTurn = true;
    for (CombatPanel.Tok o : host.creatures()) refill(o, FeatureSchema.RP_EACH_TURN, 0);
    refill(t, FeatureSchema.RP_TURN_START, 0);
    List<Offer> out = new ArrayList<>();
    Event ev = new Event(FeatureSchema.A_TURN_START).by(t);
    out.addAll(fire(ev));
    Event sp = new Event(FeatureSchema.A_SPECIFIC).by(t);
    sp.number = turnCount;
    out.addAll(fire(sp));
    checkEnds(null);
    return out;
}

static List<Offer> turnEnd(CombatPanel.Tok t) {
    if (host == null || t == null) return Collections.emptyList();
    Event ev = new Event(FeatureSchema.A_TURN_END).by(t);
    List<Offer> out = new ArrayList<>(fire(ev));
    checkEnds(t);
    // "until the end of the turn" effects started on someone else's turn
    for (CombatPanel.Tok o : host.creatures()) {
        for (CombatSpells.Effect e : new ArrayList<>(o.effects)) {
            if (e.anyEnds > 0 && --e.anyEnds == 0) {
                host.removeEffect(o, e);
                host.note(e.spell + " on " + o.label + " ends.");
            }
        }
    }
    refill(t, FeatureSchema.RP_TURN_END, 0);
    t.eventsBase = new HashMap<>(t.events);
    return out;
}

static List<Offer> combatEnd() {
    if (host == null) return Collections.emptyList();
    List<Offer> out = fire(new Event(FeatureSchema.A_COMBAT_END));
    for (CombatPanel.Tok t : host.creatures()) {
        refill(t, FeatureSchema.RP_COMBAT_END, 0);
        resetTurnState(t);
    }
    HISTORY.clear();
    return out;
}

// Ends lasting feature effects whose end condition now holds, and drops conditions a creature has become immune to.
// `turnEnded`: the creature whose turn just ended (terms like "NOT attacked since its last turn" are read only then).
static void checkEnds(CombatPanel.Tok turnEnded) {
    if (host == null) return;
    for (CombatPanel.Tok x : host.creatures()) {
        for (CombatSpells.Effect e : new ArrayList<>(x.effects)) {
            if (!e.feature || e.ends.isEmpty()) continue;
            CombatPanel.Tok owner = byUid(e.caster);
            if (owner == null) owner = x;
            Ctx c = new Ctx(owner, x == owner ? null : x, featureByKey(owner, e.key), null);
            c.bearer = x;
            c.fx = e;
            c.lv = e.lv;
            boolean atTurnEnd = turnEnded != null && (turnEnded == owner || turnEnded == x) && e.base.getOrDefault("#turn", -1) != turnCount;
            for (List<Map<String, Object>> term : orTerms(e.ends)) {
                if (negatedEvent(term) && !atTurnEnd) continue;
                if (test(term, c)) {
                    host.removeEffect(x, e);
                    host.note(e.spell + " on " + x.label + " ends.");
                    break;
                }
            }
        }
        // immunity gained while a condition was already on: the condition goes
        for (String cnd : new ArrayList<>(x.conditions)) {
            if (immune(x, cnd)) {
                host.removeCondition(x, cnd);
                host.note(x.label + " is no longer " + cnd + " (" + immuneBy(x, cnd) + ").");
            }
        }
    }
}

// Top-level OR terms of a condition list (brackets kept together)
static List<List<Map<String, Object>>> orTerms(List<Map<String, Object>> l) {
    List<List<Map<String, Object>>> out = new ArrayList<>();
    List<Map<String, Object>> cur = new ArrayList<>();
    int depth = 0;
    for (Map<String, Object> m : l) {
        Object op = m.get("op");
        if ("(".equals(op)) depth++;
        if (")".equals(op)) depth--;
        if ("OR".equals(op) && depth == 0) {
            out.add(cur);
            cur = new ArrayList<>();
            continue;
        }
        cur.add(m);
    }
    out.add(cur);
    return out;
}

private static boolean negatedEvent(List<Map<String, Object>> term) {
    boolean not = false;
    for (Map<String, Object> m : term) {
        if ("NOT".equals(m.get("op"))) { not = true; continue; }
        if (m.containsKey("op")) continue;
        if (not && FeatureSchema.C_EVENT.equals(m.get("type"))) return true;
        not = false;
    }
    return false;
}

// Lasting effects of a creature that want a Bonus Action to keep going (their end condition counts "Used a Bonus Action to Extend")
static List<CombatSpells.Effect> extendable(CombatPanel.Tok t) {
    List<CombatSpells.Effect> out = new ArrayList<>();
    for (CombatSpells.Effect e : t.effects) {
        if (!e.feature || !e.caster.equals(t.uid)) continue;
        for (Map<String, Object> m : e.ends) if (FeatureSchema.C_EVENT.equals(m.get("type")) && FeatureSchema.values(m).contains(FeatureSchema.V_EXTENDED)) { out.add(e); break; }
    }
    return out;
}

// The character as Combat reads it: ability score increases from always-on features (Primal Champion, Body and Mind:
// Modify Ability / Stat · Ability Score) added to its scores (max 30), and its Hit Point maximum worked out again. The record
// itself is returned when no feature raises a score (the sheet keeps the scores the player set).
// The always-on ability score increases of a character's features, per ability: "Primal Champion +4 (max 30)"
static Map<String, List<String>> featureStatSources(Map<?, ?> rec) {
    Map<String, List<String>> out = new LinkedHashMap<>();
    if (rec == null) return out;
    for (ClassFeatures.Active a : ClassFeatures.active(rec)) {
        if (!ClassFeatures.K_FEATURE.equals(a.f.kind) || a.f.json == null || !isPassive(a)) continue;
        for (Map<String, Object> e : effects(a)) {
            if (!FeatureSchema.F_STAT.equals(e.get("type")) || !FeatureSchema.values(e).contains(FeatureSchema.V_SCORE)) continue;
            if (!FeatureSchema.sheetSafe(cond(a), e)) continue;
            ClassFeatures.Amount am = ClassFeatures.Amount.of(e.get("amount"));
            int n = am == null ? 0 : am.eval(rec, a.clsLevel);
            for (String ab : FeatureSchema.abbrs(FeatureSchema.sub(e, FeatureSchema.V_SCORE))) {
                out.computeIfAbsent(ab, k -> new ArrayList<>()).add(a.f.name + " " + (n >= 0 ? "+" : "") + n + " (max 30)");
            }
        }
    }
    return out;
}

static Map<?, ?> withFeatureStats(Map<?, ?> rec) {
    if (rec == null) return null;
    Map<String, Integer> plus = new LinkedHashMap<>();
    for (ClassFeatures.Active a : ClassFeatures.active(rec)) {
        if (!ClassFeatures.K_FEATURE.equals(a.f.kind) || a.f.json == null || !isPassive(a)) continue;
        for (Map<String, Object> e : effects(a)) {
            if (!FeatureSchema.F_STAT.equals(e.get("type")) || !FeatureSchema.values(e).contains(FeatureSchema.V_SCORE)) continue;
            if (!FeatureSchema.sheetSafe(cond(a), e)) continue;
            ClassFeatures.Amount am = ClassFeatures.Amount.of(e.get("amount"));
            int n = am == null ? 0 : am.eval(rec, a.clsLevel);
            for (String ab : FeatureSchema.abbrs(FeatureSchema.sub(e, FeatureSchema.V_SCORE))) plus.merge(ab, n, Integer::sum);
        }
    }
    if (plus.isEmpty()) return rec;
    Map<String, Object> copy = new LinkedHashMap<>();
    for (Map.Entry<?, ?> en : rec.entrySet()) copy.put(String.valueOf(en.getKey()), en.getValue());
    Map<String, Object> stats = new LinkedHashMap<>();
    for (Map.Entry<String, Integer> en : CharacterStorage.recStatsMap(rec).entrySet()) stats.put(en.getKey(), Math.min(30, en.getValue() + plus.getOrDefault(en.getKey(), 0)));
    copy.put("stats", stats);
    CharacterStorage.refreshDerived(copy); // a higher CON raises the Hit Point maximum
    return copy;
}

// ===============================================================
// Rests on the character sheet: features whose activation is "Rest" (Short / Long) run their resource effects on the
// record (feature uses, spell slots, Pact Magic slots). Other effects are listed for the table. Returns what happened.
// ===============================================================
@SuppressWarnings("unchecked")
static List<String> restTriggers(Map<String, Object> rec, boolean longRest) {
    List<String> out = new ArrayList<>();
    String kind = longRest ? "Long Rest" : "Short Rest";
    for (ClassFeatures.Active a : ClassFeatures.active(rec)) {
        if (!ClassFeatures.K_FEATURE.equals(a.f.kind) || a.f.json == null) continue;
        boolean fires = false;
        for (Map<String, Object> act : acts(a)) {
            if (!FeatureSchema.A_REST.equals(act.get("type"))) continue;
            List<String> v = FeatureSchema.values(act);
            if (v.isEmpty() || v.contains(kind)) fires = true;
        }
        if (!fires) continue;
        // its own uses (Sorcerous Restoration: once per Long Rest)
        ClassFeatures.Active owner = ClassFeatures.poolOwner(ClassFeatures.active(rec), a);
        if (limited(a) && owner != null) {
            if (ClassFeatures.usesLeft(rec, owner) < Math.max(1, cost(a))) continue;
            Map<String, Integer> used = ClassFeatures.usedMap(rec);
            ClassFeatures.setUsed(rec, owner.key(), used.getOrDefault(owner.key(), 0) + Math.max(1, cost(a)));
        }
        List<String> did = new ArrayList<>();
        for (Map<String, Object> e : effects(a)) {
            if (!FeatureSchema.F_RESOURCE.equals(e.get("type"))) {
                did.add(FeatureSchema.entryText(e, rec, a.clsLevel) + " (at the table)");
                continue;
            }
            List<String> vals = FeatureSchema.values(e);
            List<String> res = CustomAssets.list(FeatureSchema.map(e.get("extra")), FeatureSchema.V_TARGET_RES);
            ClassFeatures.Amount am = ClassFeatures.Amount.of(e.get("amount"));
            int n = am == null ? -1 : am.eval(rec, a.clsLevel);
            boolean restore = vals.contains(FeatureSchema.V_RESTORE) || vals.contains(FeatureSchema.V_REFILL_TO);
            if (!restore) continue;
            for (String r : res) {
                if (FeatureSchema.V_CUSTOM_RES.equals(r)) {
                    for (String pn : FeatureSchema.sub(e, FeatureSchema.V_CUSTOM_RES)) {
                        for (ClassFeatures.Active p : ClassFeatures.active(rec)) {
                            if (!p.f.name.equalsIgnoreCase(pn) || p.f.uses == null) continue;
                            int used = ClassFeatures.usedMap(rec).getOrDefault(p.key(), 0), max = ClassFeatures.maxUses(p, rec);
                            int left = max - used;
                            int now = vals.contains(FeatureSchema.V_REFILL_TO) ? Math.max(left, n < 0 ? max : n) : n < 0 ? max : left + n;
                            now = Math.max(0, Math.min(max, now));
                            if (now != left) {
                                ClassFeatures.setUsed(rec, p.key(), max - now);
                                did.add(pn + " +" + (now - left));
                            }
                        }
                    }
                } else if (FeatureSchema.V_PACT.equals(r)) {
                    Integer pu = CharacterStorage.recInt(rec, "pactSlotsUsed");
                    int u = pu == null ? 0 : pu;
                    int back = n < 0 ? u : Math.min(u, n);
                    if (back > 0) {
                        rec.put("pactSlotsUsed", u - back);
                        did.add("Pact Magic slots +" + back);
                    }
                } else if (FeatureSchema.V_SLOTS.equals(r)) {
                    Map<String, Object> used = rec.get("spellSlotsUsed") instanceof Map ? new LinkedHashMap<>((Map<String, Object>) rec.get("spellSlotsUsed")) : new LinkedHashMap<>();
                    int budget = n < 0 ? 99 : n;
                    for (int lvl = 5; lvl >= 1 && budget > 0; lvl--) {
                        int u = used.get(String.valueOf(lvl)) instanceof Number ? ((Number) used.get(String.valueOf(lvl))).intValue() : 0;
                        while (u > 0 && budget >= lvl) {
                            u--;
                            budget -= lvl;
                            did.add("level " + lvl + " slot");
                        }
                        used.put(String.valueOf(lvl), u);
                    }
                    rec.put("spellSlotsUsed", used);
                }
            }
        }
        if (!did.isEmpty()) out.add(a.f.name + ": " + String.join(", ", did));
    }
    return out;
}

// ===============================================================
// What the runtime automates (FeatureSchema.compile lists the rest as "apply it at the table")
// ===============================================================
static boolean automated(String type, List<String> vals) {
    switch (type) {
        case FeatureSchema.F_SUMMON: return false;
        case FeatureSchema.F_META:
            for (String v : vals) if (!FeatureSchema.V_ADD_MOD_DMG.equals(v) && !FeatureSchema.V_AUTO_SAVE.equals(v)
                    && !FeatureSchema.V_SPELL_DIE.equals(v) && !FeatureSchema.V_SPELL_RANGE.equals(v)) return false;
            return true;
        case FeatureSchema.F_STAT:
            return !vals.contains("Carrying Capacity");
        case FeatureSchema.F_SPELL:
            for (String v : vals) if (!FeatureSchema.V_CAST_FREE.equals(v) && !FeatureSchema.V_CAST_WILL.equals(v) && !FeatureSchema.V_ASSET_SPELL.equals(v) && !FeatureSchema.V_CANTRIPS.equals(v)) return false;
            return true;
        case FeatureSchema.F_SPEED:
            return !vals.contains(FeatureSchema.V_BURROW) && !vals.contains(FeatureSchema.V_CLIMB);
        case FeatureSchema.F_SENSE:
            return !vals.contains(FeatureSchema.V_TREMOR);
        case FeatureSchema.F_ACTION:
            for (String v : vals) if ("Help".equals(v) || "Ready".equals(v) || "Search".equals(v) || "Use an Object".equals(v) || "Cast a Spell".equals(v)) return false;
            return true;
        case FeatureSchema.F_PREVENT:
            return !vals.contains(FeatureSchema.V_SUPPRESS);
        default:
            return true;
    }
}
}
