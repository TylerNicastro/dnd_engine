import java.util.*;

// Headless combat for class features: builds a level 20 character for every class and subclass (from classes.json,
// options picked one by one), puts it on a board with an ally and enemies, and drives each feature through the moment
// its own activation names (FeatureRuntime events), then reports what fired and what changed. Nothing here knows a
// feature by name: the test for a feature comes from its activation type, its condition and its effects.
//
//   java -cp <classes> FeatureSim [report.md] [results.json] [filter]
public class FeatureSim implements FeatureRuntime.Host {

// ---------------- the board ----------------
final List<CombatPanel.Tok> toks = new ArrayList<>();
int round = 1;
CombatPanel.Tok active;
boolean actionUsed, bonusUsed;
final Random rng;
final List<String> log = new ArrayList<>();
int light = Lighting.BRIGHT;

FeatureSim(long seed) { rng = new Random(seed); }

public List<CombatPanel.Tok> creatures() { return toks; }
public boolean inCombat() { return true; }
public int round() { return round; }
public CombatPanel.Tok active() { return active; }
public int distance(CombatPanel.Tok a, CombatPanel.Tok b) { return CombatPanel.distanceFt(a, b); }
public boolean canSee(CombatPanel.Tok v, CombatPanel.Tok t) {
    if (FeatureRuntime.hasCond(t, "Invisible") && FeatureRuntime.sense(v, FeatureSchema.V_BLINDSIGHT) < distance(v, t)) return false;
    return !FeatureRuntime.hasCond(v, "Blinded");
}
public int cover(CombatPanel.Tok from, CombatPanel.Tok to) { return 0; }
public int light(CombatPanel.Tok t) { return light; }
public boolean terrain(CombatPanel.Tok t, String kind) { return false; }

public int damage(CombatPanel.Tok target, int amount, String type, CombatPanel.Tok source) {
    int taken = DamageRules.apply(Math.max(0, amount), type, target.damageMods());
    return deal(target, taken, source, Collections.singletonList(type), false);
}

int deal(CombatPanel.Tok target, int amount, CombatPanel.Tok source, List<String> types, boolean melee) {
    if (amount <= 0) return 0;
    FeatureRuntime.Event pre = new FeatureRuntime.Event(FeatureSchema.A_HP_CHANGE).by(target).at(source).timing(FeatureRuntime.T_START);
    pre.kind = "damage";
    pre.amount = -amount;
    pre.melee = melee;
    pre.damageTypes.addAll(types);
    accept(FeatureRuntime.fire(pre));
    if (pre.negate) amount = 0;
    if (pre.halve) amount /= 2;
    amount = Math.max(0, amount - pre.reduce);
    amount = FeatureRuntime.absorbWard(target, amount);
    if (amount <= 0) return 0;
    int absorbed = Math.min(target.tempHp, amount);
    target.tempHp -= absorbed;
    int lost = amount - absorbed;
    int before = target.hp;
    target.hp = Math.max(0, target.hp - lost);
    if (before > 0 && target.hp == 0) {
        FeatureRuntime.Event zero = new FeatureRuntime.Event(FeatureSchema.A_HP_VALUE).by(target).at(source).timing(FeatureRuntime.T_START);
        zero.hpBefore = before;
        zero.hpAfter = 0;
        for (FeatureRuntime.Offer o : FeatureRuntime.offersFor(zero)) {
            if (zero.stayAt >= 0) break;
            FeatureRuntime.apply(o);
        }
        if (zero.stayAt > 0) target.hp = Math.max(target.hp, Math.min(target.maxHp, zero.stayAt));
    }
    FeatureRuntime.count(target, FeatureSchema.V_TOOK_DAMAGE);
    if (target.hp == 0) {
        if (!target.conditions.contains("Unconscious") && "PC".equals(target.kind)) target.conditions.add("Unconscious");
        if (!target.concentration.isEmpty()) endConcentration(target, "dropped to 0 HP");
    }
    FeatureRuntime.Event post = new FeatureRuntime.Event(FeatureSchema.A_HP_CHANGE).by(target).at(source).timing(FeatureRuntime.T_AFTER);
    post.kind = "damage";
    post.amount = -amount;
    post.hpBefore = before;
    post.hpAfter = target.hp;
    post.damageTypes.addAll(types);
    post.melee = melee;
    accept(FeatureRuntime.fire(post));
    if (before > 0 && target.hp == 0) accept(FeatureRuntime.fire(new FeatureRuntime.Event(FeatureSchema.A_DIES).by(target).at(source)));
    FeatureRuntime.checkEnds(null);
    return lost;
}

public int heal(CombatPanel.Tok t, int amount) {
    if (FeatureRuntime.noHeal(t) || t.dead) return 0;
    int b = t.hp;
    t.hp = Math.min(t.maxHp, t.hp + Math.max(0, amount));
    if (b == 0 && t.hp > 0) t.conditions.remove("Unconscious");
    return t.hp - b;
}

public void addEffect(CombatPanel.Tok t, CombatSpells.Effect e) {
    List<String> want = new ArrayList<>(e.conds);
    e.conds.clear();
    List<String> gained = new ArrayList<>();
    for (String c : want) {
        if (FeatureRuntime.immune(t, c)) continue;
        if (!FeatureRuntime.hasCond(t, c)) {
            t.conditions.add(c);
            e.conds.add(c);
            gained.add(c);
        }
    }
    t.effects.add(e);
    if (!gained.isEmpty()) FeatureRuntime.fireConditions(t, gained, true);
    stats(t);
}

public void removeEffect(CombatPanel.Tok t, CombatSpells.Effect e) {
    if (!t.effects.remove(e)) return;
    for (String c : e.conds) {
        boolean other = false;
        for (CombatSpells.Effect o : t.effects) if (o.conds.contains(c)) other = true;
        if (!other) t.conditions.removeIf(x -> x.equalsIgnoreCase(c));
    }
    if (e.conc) {
        CombatPanel.Tok c = FeatureRuntime.byUid(e.caster);
        if (c != null && e.spell.equals(c.concentration)) c.concentration = "";
    }
    stats(t);
}

public void addCondition(CombatPanel.Tok t, String c) { if (!FeatureRuntime.hasCond(t, c)) t.conditions.add(c); }
public void removeCondition(CombatPanel.Tok t, String c) { t.conditions.removeIf(x -> x.equalsIgnoreCase(c)); }

public boolean hasEconomy(CombatPanel.Tok t, String eco) {
    switch (eco == null ? "" : eco) {
        case FeatureSchema.E_REACTION: return t.reactionsUsed < t.reactionsPerRound && !CombatConditions.incapacitated(t.conditions) && t.hp > 0;
        case FeatureSchema.E_BONUS: return t == active && !bonusUsed;
        case FeatureSchema.E_ACTION: return t == active && !actionUsed;
        default: return true;
    }
}

public void spendEconomy(CombatPanel.Tok t, String eco) {
    switch (eco == null ? "" : eco) {
        case FeatureSchema.E_REACTION: t.reactionsUsed++; break;
        case FeatureSchema.E_BONUS: bonusUsed = true; break;
        case FeatureSchema.E_ACTION: actionUsed = true; break;
        default:
    }
}

final Map<String, Integer> granted = new LinkedHashMap<>();

public void grant(CombatPanel.Tok t, String what, int n, CombatPanel.Tok toward) {
    granted.merge(what, n, Integer::sum);
    switch (what) {
        case FeatureSchema.V_EXTRA_ACTION: if (t == active) actionUsed = false; break;
        case "Additional Bonus Action": if (t == active) bonusUsed = false; break;
        case FeatureSchema.V_ATTACK_ACTION: t.extraAttacks += n; break;
        case FeatureSchema.V_UNARMED_STRIKE: t.extraStrikes += n; break;
        case "Dodge": t.dodging = true; break;
        case FeatureSchema.V_FREE_MOVE: t.freeMove += n; break;
        default:
    }
}

final List<String> moves = new ArrayList<>();

public void move(CombatPanel.Tok t, CombatPanel.Tok from, String how, int ft) {
    int steps = ft / 5;
    if (FeatureSchema.V_PUSH.equals(how) && from != null) {
        int dx = Integer.signum(t.x - from.x), dy = Integer.signum(t.y - from.y);
        if (dx == 0 && dy == 0) dx = 1;
        t.x += dx * steps;
        t.y += dy * steps;
    } else if (FeatureSchema.V_PULL.equals(how) && from != null) {
        for (int i = 0; i < steps && distance(t, from) > 5; i++) {
            t.x -= Integer.signum(t.x - from.x);
            t.y -= Integer.signum(t.y - from.y);
        }
    } // teleport / move anywhere: the creature stays put on this test board (the move is logged)
    moves.add(t.label + " " + how + " " + ft);
}

public int[] slots(CombatPanel.Tok t) { return t.slots; }
public int[] maxSlots(CombatPanel.Tok t) { return t.source == null ? new int[10] : CombatSpells.maxSlots(t.source, "PC".equals(t.kind)); }
public void freeCast(CombatPanel.Tok t, String key, String spell, int n) { t.freeCasts.merge("★ " + spell, n, Integer::sum); }
public void shape(CombatPanel.Tok t, CombatSpells.Effect e) { }
public void concentrate(CombatPanel.Tok t, String what) {
    if (!t.concentration.isEmpty()) endConcentration(t, "new concentration");
    t.concentration = what;
}
public void endConcentration(CombatPanel.Tok t, String why) {
    String s = t.concentration;
    t.concentration = "";
    for (CombatPanel.Tok o : toks) for (CombatSpells.Effect e : new ArrayList<>(o.effects)) if (e.conc && e.caster.equals(t.uid) && e.spell.equals(s)) removeEffect(o, e);
}

public FeatureRuntime.SaveResult save(CombatPanel.Tok who, String ability, int dc, CombatPanel.Tok source) {
    FeatureRuntime.RollMods m = FeatureRuntime.saveMods(who, ability, source, "save");
    FeatureRuntime.spendOnce(m);
    int a = d20(), b = d20();
    int nat = m.adv && !m.dis ? Math.max(a, b) : m.dis && !m.adv ? Math.min(a, b) : a;
    nat = Math.max(nat, m.min);
    boolean auto = ("STR".equals(ability) || "DEX".equals(ability)) && CombatConditions.incapacitated(who.conditions);
    FeatureRuntime.SaveResult r = new FeatureRuntime.SaveResult();
    r.natural = nat;
    r.total = nat + CombatSpells.saveBonus(who.source, "PC".equals(who.kind), ability) + m.flat + m.rollDice(rng);
    if (m.scoreMin > 0) r.total = Math.max(r.total, m.scoreMin);
    r.success = !auto && r.total >= dc;
    return r;
}

public void note(String s) { log.add(s); }
public Random rng() { return rng; }

int d20() { return rng.nextInt(20) + 1; }

void stats(CombatPanel.Tok t) {
    t.ac = Math.max(t.baseAc, FeatureRuntime.minAc(t)) + FeatureRuntime.acBonus(t);
    t.speed = FeatureRuntime.speedZero(t) ? 0 : t.baseSpeed + FeatureRuntime.speedBonus(t);
}

// takes every optional offer (the sim plays a player who uses everything)
void accept(List<FeatureRuntime.Offer> offers) {
    offers = new ArrayList<>(offers);
    offers.addAll(FeatureRuntime.takePending());
    for (FeatureRuntime.Offer o : offers) {
        if (o.applied) continue;
        if (!o.economy.isEmpty() && !hasEconomy(o.owner, o.economy)) continue;
        if (!FeatureRuntime.canPay(o.owner, o.a)) continue;
        FeatureRuntime.apply(o);
    }
    List<FeatureRuntime.Offer> more = FeatureRuntime.takePending();
    if (!more.isEmpty()) accept(more);
}

// ---------------- combat flow ----------------
void startCombat(CombatPanel.Tok first) {
    for (CombatPanel.Tok t : toks) {
        t.reactionsUsed = 0;
        if ("PC".equals(t.kind)) t.featureUses = ClassFeatures.poolsLeft(t.source);
    }
    accept(FeatureRuntime.combatStart(toks));
    accept(FeatureRuntime.roundStart(1));
    beginTurn(first);
}

void beginTurn(CombatPanel.Tok t) {
    active = t;
    actionUsed = false;
    bonusUsed = false;
    t.reactionsUsed = 0;
    t.extraStrikes = 0;
    t.dodging = false;
    for (CombatPanel.Tok o : toks) {
        for (CombatSpells.Effect e : new ArrayList<>(o.effects)) if (e.caster.equals(t.uid) && e.casterStarts > 0 && --e.casterStarts == 0) removeEffect(o, e);
    }
    for (CombatSpells.Effect e : new ArrayList<>(t.effects)) if (e.ownStarts > 0 && --e.ownStarts == 0) removeEffect(t, e);
    accept(FeatureRuntime.turnStart(t));
}

void endTurn() {
    CombatPanel.Tok t = active;
    accept(FeatureRuntime.turnEnd(t));
    for (CombatPanel.Tok o : toks) {
        for (CombatSpells.Effect e : new ArrayList<>(o.effects)) if (e.caster.equals(t.uid) && e.casterEnds > 0 && --e.casterEnds == 0) removeEffect(o, e);
    }
    for (CombatSpells.Effect e : new ArrayList<>(t.effects)) if (e.ownEnds > 0 && --e.ownEnds == 0) removeEffect(t, e);
    // repeat saves at the end of its turn (a success ends the effect)
    for (CombatSpells.Effect e : new ArrayList<>(t.effects)) {
        if (e.endSave.isEmpty()) continue;
        CombatPanel.Tok src = FeatureRuntime.byUid(e.caster);
        if (save(t, e.endSave, e.dc, src).success) { removeEffect(t, e); repeatEnds++; }
    }
}

int repeatEnds;

// The next creature's turn (simple order: the list), ending this one
void nextTurn() {
    endTurn();
    int i = toks.indexOf(active);
    int j = (i + 1) % toks.size();
    if (j == 0) {
        round++;
        accept(FeatureRuntime.roundStart(round));
    }
    beginTurn(toks.get(j));
}

// One attack roll through every moment the runtime knows: before the d20, after it, once it hits or misses, the damage
int forceNat; // the next attack's d20 (0 = rolled)

boolean attack(CombatPanel.Tok att, CombatPanel.Tok target, WeaponRules.Attack atk, boolean reaction, boolean forceAdv) {
    if (atk == null || target == null) return false;
    boolean isSpell = spellAttack != null;
    FeatureRuntime.Event ev = FeatureRuntime.attackEvent(att, target, atk, isSpell, isSpell);
    ev.opportunity = reaction;
    String src = att.source == null || !"PC".equals(att.kind) ? "" : CharacterStorage.recStr(att.source, "characterClass");
    if (isSpell) {
        ev.spellName = spellAttack;
        ev.spellSource = src;
        ev.cantrip = true;
    }
    FeatureRuntime.RollMods fm = isSpell ? FeatureRuntime.spellAttackMods(att, target, atk, src, true) : FeatureRuntime.attackMods(att, target, atk, false, false);
    FeatureRuntime.spendOnce(fm);
    if (!target.conditions.contains("Unconscious") && !ally(att, target)) FeatureRuntime.count(att, FeatureSchema.V_ATTACKED);
    if (att == active && !reaction) att.turnActions.add("Attack");
    ev.adv = (fm.adv || forceAdv) && !fm.dis;
    ev.dis = fm.dis && !(fm.adv || forceAdv);
    ev.timing = FeatureRuntime.T_START;
    accept(FeatureRuntime.offersFor(ev));
    boolean adv = (fm.adv || ev.advAdded || forceAdv) && !fm.noAdv && !ev.cancelAdv;
    boolean dis = (fm.dis || ev.disAdded || FeatureRuntime.hasCond(att, "Poisoned")) && !ev.cancelDis;
    int a = d20(), b = d20();
    int nat = adv && !dis ? Math.max(a, b) : dis && !adv ? Math.min(a, b) : a;
    if (forceNat > 0) { nat = forceNat; forceNat = 0; }
    nat = Math.max(nat, fm.min);
    int bonus = atk.toHit + fm.flat + fm.rollDice(rng);
    ev.natural = nat;
    ev.adv = adv && !dis;
    ev.dis = dis && !adv;
    ev.dc = target.ac;
    ev.total = nat + bonus;
    ev.hasOutcome = true;
    int critMin = Math.min(fm.critMin, ClassFeatures.critRange(att.source == null || !"PC".equals(att.kind) ? new HashMap<>() : att.source));
    java.util.function.BooleanSupplier hit = () -> !ev.negate && (ev.forceHit || ev.natural >= critMin || (ev.natural != 1 && ev.total + ev.bonus >= target.ac + ev.acBonus));
    ev.success = hit.getAsBoolean();
    ev.timing = FeatureRuntime.T_END;
    for (FeatureRuntime.Offer o : FeatureRuntime.offersFor(ev)) {
        boolean attackerSide = ally(o.owner, att);
        if (o.auto || (attackerSide && !hit.getAsBoolean()) || (!attackerSide && hit.getAsBoolean())) {
            if (o.economy.isEmpty() || hasEconomy(o.owner, o.economy)) FeatureRuntime.apply(o);
            if (ev.reroll) {
                ev.natural = Math.max(d20(), fm.min);
                ev.total = ev.natural + bonus + ev.rerollBonus;
                ev.reroll = false;
            }
            if (ev.setNatural > 0) {
                ev.total += ev.setNatural - ev.natural;
                ev.natural = ev.setNatural;
                ev.setNatural = -1;
            }
        }
    }
    boolean h = hit.getAsBoolean();
    ev.success = h;
    ev.crit = h && (ev.natural >= critMin || CombatConditions.incapacitated(target.conditions));
    ev.timing = FeatureRuntime.T_AFTER;
    FeatureRuntime.settle(ev); // effects that waited for the result (Brutal Strike)
    List<FeatureRuntime.Offer> after = new ArrayList<>(FeatureRuntime.offersFor(ev));
    if (h) {
        ev.type = FeatureSchema.A_DAMAGE;
        ev.kind = "damage";
        after.addAll(FeatureRuntime.offersFor(ev));
        ev.type = FeatureSchema.A_HIT;
        ev.kind = "attack";
    }
    Set<String> seen = new HashSet<>();
    for (FeatureRuntime.Offer o : after) {
        if (!seen.add(o.a.key() + o.owner.uid)) continue;
        if (!o.economy.isEmpty() && !hasEconomy(o.owner, o.economy)) continue;
        if (!FeatureRuntime.canPay(o.owner, o.a)) continue;
        FeatureRuntime.apply(o);
    }
    accept(new ArrayList<>()); // offers started by signals (Cunning Strike after Sneak Attack)
    if (!h) return false;
    int dmg = rollDice(atk.diceCount * (ev.crit ? 2 : 1), atk.diceSides) + atk.damageBonus;
    dmg += FeatureRuntime.damageBonus(att, target, atk, isSpell, isSpell, isSpell ? spellAttack : "", isSpell ? src : "", atk.damageType, null);
    List<String> types = new ArrayList<>(Collections.singletonList(atk.damageType));
    int total = DamageRules.apply(Math.max(0, dmg), atk.damageType, target.damageMods());
    for (FeatureRuntime.Extra x : ev.extra) {
        String ty = x.type == null || x.type.isEmpty() ? atk.damageType : x.type;
        int v = rollDice(x.count * (ev.crit ? 2 : 1), x.sides) + x.bonus;
        total += DamageRules.apply(Math.max(0, v), ty, target.damageMods());
        if (!types.contains(ty)) types.add(ty);
    }
    if (ev.halve) total /= 2;
    total = Math.max(0, total - ev.reduce);
    deal(target, total, att, types, atk.melee);
    return true;
}

int rollDice(int n, int sides) {
    int s = 0;
    for (int i = 0; i < n; i++) s += rng.nextInt(Math.max(1, sides)) + 1;
    return s;
}

static boolean ally(CombatPanel.Tok a, CombatPanel.Tok b) { return FeatureRuntime.ally(a, b); }

// A saving throw the creature makes against a source (damage at stake, half on a success when `half`)
boolean forcedSave(CombatPanel.Tok who, String ability, int dc, CombatPanel.Tok source, int damage, boolean half, String type) {
    FeatureRuntime.SaveResult r = save(who, ability, dc, source);
    FeatureRuntime.Event ev = new FeatureRuntime.Event(FeatureSchema.A_SAVE).by(who).at(source).timing(FeatureRuntime.T_AFTER);
    ev.kind = "save";
    ev.ability = ability;
    ev.natural = r.natural;
    ev.total = r.total;
    ev.dc = dc;
    ev.success = r.success;
    ev.hasOutcome = true;
    if (r.success) accept(FeatureRuntime.offersFor(ev).stream().filter(x -> !x.auto).collect(java.util.stream.Collectors.toList())); // success reactions (Beguiling Twist)
    if (!r.success) {
        for (FeatureRuntime.Offer o : FeatureRuntime.offersFor(ev)) {
            if (o.auto || !FeatureRuntime.canPay(o.owner, o.a) || (!o.economy.isEmpty() && !hasEconomy(o.owner, o.economy))) continue;
            FeatureRuntime.apply(o);
            if (o.ev.reroll) r.total = d20() + CombatSpells.saveBonus(who.source, "PC".equals(who.kind), ability) + o.ev.rerollBonus;
            if (o.ev.setNatural > 0) r.total += o.ev.setNatural - r.natural;
            r.total += o.ev.bonus;
            r.success = r.total >= dc;
            if (r.success) break;
        }
    }
    if (damage > 0) {
        int d = FeatureRuntime.saveDamage(who, ability, damage, r.success, half, source);
        if (d > 0) damage(who, d, type, source);
    }
    return r.success;
}

// An ability check (skill) against a DC: modifiers, then features that react to a failure
boolean check(CombatPanel.Tok who, String skill, int dc) {
    String ab = CombatActions.abilityOf(skill);
    boolean prof = CharacterStorage.recSkillProficiencies(who.source).contains(skill);
    FeatureRuntime.RollMods m = FeatureRuntime.checkMods(who, ab, skill, prof);
    FeatureRuntime.spendOnce(m);
    int a = d20(), b = d20();
    int nat = m.adv && !m.dis ? Math.max(a, b) : m.dis && !m.adv ? Math.min(a, b) : a;
    nat = Math.max(nat, m.min);
    int total = nat + CombatActions.skillBonus(who.source, true, skill) + m.flat;
    if (total >= dc) return true;
    for (String type : new String[]{FeatureSchema.A_SKILL, FeatureSchema.A_CHECK}) {
        FeatureRuntime.Event ev = new FeatureRuntime.Event(type).by(who).timing(FeatureRuntime.T_AFTER);
        ev.kind = "check";
        ev.skill = skill;
        ev.ability = ab;
        ev.total = total;
        ev.dc = dc;
        ev.natural = nat;
        ev.hasOutcome = true;
        ev.success = false;
        ev.proficient = prof;
        for (FeatureRuntime.Offer o : FeatureRuntime.offersFor(ev)) {
            if (o.auto || !FeatureRuntime.canPay(o.owner, o.a)) continue;
            FeatureRuntime.apply(o);
            total += o.ev.bonus;
            if (total >= dc) return true;
        }
    }
    return false;
}

// ---------------- building characters ----------------
static final Map<String, Object[]> KITS = new LinkedHashMap<>();
static {
    // stats STR DEX CON INT WIS CHA, equipment, hands {main, off, twoHanded}
    kit("Artificer", new int[]{10, 14, 16, 20, 12, 8}, "Mace,Shield,Studded leather armor,Light Crossbow,Bolt (20),Smith's Tools,Thieves' Tools,Tinker's Tools", "Mace", "Shield", false);
    kit("Barbarian", new int[]{20, 14, 20, 8, 12, 10}, "Greataxe,Handaxe (4)", "Greataxe", "", true);
    kit("Bard", new int[]{8, 14, 14, 10, 12, 20}, "Rapier,Lute", "Rapier", "", false);
    kit("Cleric", new int[]{14, 10, 14, 10, 20, 12}, "Mace,Shield,Chain mail,Holy symbol", "Mace", "Shield", false);
    kit("Druid", new int[]{10, 14, 14, 12, 20, 10}, "Quarterstaff,Leather armor,Druidic focus", "Quarterstaff", "", false);
    kit("Fighter", new int[]{20, 14, 18, 10, 12, 8}, "Longsword,Shield,Plate armor,Longbow,Arrow (20)", "Longsword", "Shield", false);
    kit("Monk", new int[]{10, 20, 14, 10, 20, 8}, "Quarterstaff,Dart (10)", "", "", false);
    kit("Paladin", new int[]{20, 10, 14, 8, 12, 18}, "Longsword,Shield,Plate armor,Holy symbol", "Longsword", "Shield", false);
    kit("Ranger", new int[]{10, 20, 14, 10, 16, 8}, "Shortsword (2),Longbow,Arrow (40),Studded leather armor", "Shortsword", "Shortsword", false);
    kit("Rogue", new int[]{8, 20, 14, 14, 12, 10}, "Rapier,Shortbow,Arrow (20),Leather armor,Thieves' tools", "Rapier", "", false);
    kit("Sorcerer", new int[]{8, 14, 16, 10, 10, 20}, "Dagger (2),Arcane focus", "Dagger", "", false);
    kit("Warlock", new int[]{8, 14, 16, 10, 10, 20}, "Dagger (2),Arcane focus", "Dagger", "", false);
    kit("Wizard", new int[]{8, 14, 16, 20, 12, 10}, "Quarterstaff,Arcane focus", "Quarterstaff", "", false);
}

static void kit(String cls, int[] st, String eq, String main, String off, boolean two) {
    KITS.put(cls, new Object[]{st, eq, main, off, two});
}

static Map<String, Object> character(String cls, String sub, Map<String, String> pick) {
    if (Boolean.getBoolean("l20")) {
        // the app's "+ Level 20 Test Characters" records, with the option under test picked
        Map<String, Object> m = TestCharacters.level20(cls, sub, "L20 " + cls + (sub.isEmpty() ? "" : " (" + sub + ")"));
        m.put("id", "sim-" + cls + "-" + sub);
        @SuppressWarnings("unchecked") Map<String, Object> fc = (Map<String, Object>) m.get("featureChoices");
        for (ClassFeatures.Active a : ClassFeatures.active(m)) {
            String want = pick.get(a.key());
            if (want == null || ClassFeatures.C_NONE.equals(a.f.choiceKind)) continue;
            List<Object> sel = new ArrayList<>();
            sel.add(want);
            int n = Math.max(1, ClassFeatures.choiceCount(m, a));
            for (String o : ClassFeatures.choiceOptions(m, a)) if (sel.size() < n && !sel.contains(o)) sel.add(o);
            fc.put(a.key(), sel);
        }
        return m;
    }
    Object[] k = KITS.get(cls);
    int[] st = (int[]) k[0];
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("name", "Test " + cls + (sub.isEmpty() ? "" : " (" + sub + ")"));
    m.put("species", "Human");
    m.put("lineage", "");
    m.put("characterClass", cls);
    m.put("background", "Soldier");
    m.put("backgroundSkills", new ArrayList<Object>(Arrays.asList("Athletics", "Intimidation")));
    m.put("languages", new ArrayList<Object>(Collections.singletonList("Common")));
    Map<String, Object> stats = new LinkedHashMap<>();
    for (int i = 0; i < 6; i++) stats.put(GameData.STAT_ORDER[i], st[i]);
    m.put("stats", stats);
    m.put("speed", 30);
    m.put("size", "Medium");
    m.put("creatureType", "Humanoid");
    m.put("equipment", new ArrayList<Object>(Arrays.asList(((String) k[1]).split(","))));
    Map<String, Object> hands = new LinkedHashMap<>();
    hands.put("main", k[2]);
    hands.put("off", k[3]);
    hands.put("twoHanded", k[4]);
    m.put("hands", hands);
    Map<String, Object> choices = new LinkedHashMap<>();
    choices.put("Skills?", new ArrayList<Object>(Arrays.asList("Perception", "Stealth", "Acrobatics", "Insight")));
    m.put("classChoices", choices);
    m.put("level", 20);
    Map<String, Object> cl = new LinkedHashMap<>();
    cl.put(cls, 20);
    m.put("classLevels", cl);
    List<Object> rolls = new ArrayList<>();
    for (int i = 1; i < 20; i++) rolls.add(6);
    m.put("hpRolls", rolls);
    m.put("feats", new ArrayList<Object>());
    m.put("conditions", new ArrayList<Object>(Collections.singletonList("Conscious")));
    m.put("id", "sim-" + cls + "-" + sub);
    m.put("speciesRules", 2024);
    if (!sub.isEmpty()) {
        Map<String, Object> subs = new LinkedHashMap<>();
        subs.put(cls, sub);
        m.put("subclasses", subs);
    }
    CharacterStorage.refreshDerived(m);
    // feature choices: options (the one under test, else the first), forms, skills
    Map<String, Object> fc = new LinkedHashMap<>();
    m.put("featureChoices", fc);
    for (ClassFeatures.Active a : ClassFeatures.active(m)) {
        ClassFeatures.Feature f = a.f;
        if (ClassFeatures.C_NONE.equals(f.choiceKind)) continue;
        List<String> opts = ClassFeatures.choiceOptions(m, a);
        int n = Math.max(1, ClassFeatures.choiceCount(m, a));
        List<Object> sel = new ArrayList<>();
        String want = pick.get(a.key());
        if (want != null) sel.add(want);
        for (String o : opts) {
            if (sel.size() >= n) break;
            if (!sel.contains(o)) sel.add(o);
        }
        fc.put(a.key(), sel);
    }
    return m;
}

static CombatPanel.Tok pcTok(Map<String, Object> rec0, int team, int x, int y) {
    @SuppressWarnings("unchecked")
    Map<String, Object> rec = (Map<String, Object>) FeatureRuntime.withFeatureStats(rec0);
    CombatPanel.Tok t = new CombatPanel.Tok();
    t.uid = "u" + rec.get("id");
    t.kind = "PC";
    t.source = rec;
    t.label = CharacterStorage.recStr(rec, "name");
    t.sourceName = t.label;
    t.team = team;
    t.x = x;
    t.y = y;
    Integer hp = CharacterStorage.recInt(rec, "hp");
    t.maxHp = hp == null ? 100 : hp;
    t.hp = t.maxHp;
    t.speed = 30 + ClassFeatures.speedBonus(rec);
    t.baseSpeed = t.speed;
    t.ac = WeaponRules.armorClass(rec);
    t.baseAc = t.ac;
    t.hands = WeaponRules.handsJson(WeaponRules.hands(rec));
    t.attacks = WeaponRules.characterAttacks(rec);
    t.attacksPerAction = WeaponRules.attacksPerAction(rec);
    t.featureUses = ClassFeatures.poolsLeft(rec);
    t.featuresLoaded = true;
    t.slots = CombatSpells.maxSlots(rec, true);
    t.slotsLoaded = true;
    return t;
}

static CombatPanel.Tok npcTok(String name, String type, int hp, int ac, int team, int x, int y) {
    Map<String, Object> n = null;
    for (Map<String, Object> b : CustomAssets.placeableNpcs()) if ("Dire Wolf".equals(CustomAssets.str(b, "name"))) n = new LinkedHashMap<>(b);
    if (n == null) n = new LinkedHashMap<>();
    n.put("name", name);
    n.put("creatureType", type);
    n.put("hp", String.valueOf(hp));
    n.put("ac", ac);
    n.put("id", "sim-" + name);
    CombatPanel.Tok t = new CombatPanel.Tok();
    t.uid = "n" + name;
    t.kind = "NPC";
    t.source = n;
    t.label = name;
    t.sourceName = name;
    t.team = team;
    t.x = x;
    t.y = y;
    t.maxHp = hp;
    t.hp = hp;
    t.ac = ac;
    t.baseAc = ac;
    t.speed = 50;
    t.baseSpeed = 50;
    @SuppressWarnings("unchecked")
    Map<String, Object> nn = n;
    t.attacks = WeaponRules.npcAttacks(nn);
    t.sourceMods = new LinkedHashMap<>();
    return t;
}

// ---------------- running one feature ----------------
static final class Result {
    String cls, sub, name, option = "", level, activation, status, notes = "";
    final List<String> fired = new ArrayList<>(), logged = new ArrayList<>();
    boolean defined, outside;
}

CombatPanel.Tok pc, ally, foe, foe2, undead;
final Set<String> firedKeys = new LinkedHashSet<>();
final List<String> firedLines = new ArrayList<>();

void setup(Map<String, Object> rec) {
    toks.clear();
    FeatureRuntime.host = this;
    FeatureRuntime.clearCache();
    pc = pcTok(rec, 0, 5, 5);
    ally = npcTok("Ally", "Humanoid", 60, 14, 0, 4, 5);
    foe = npcTok("Foe", "Humanoid", 400, 13, 1, 6, 5);
    foe2 = npcTok("Foe Two", "Fiend", 400, 13, 1, 6, 6);
    undead = npcTok("Ghoul", "Undead", 400, 12, 1, 5, 4);
    toks.addAll(Arrays.asList(pc, ally, foe, foe2, undead));
    FeatureRuntime.onApply = (o, line) -> {
        firedKeys.add(o.a.key());
        firedLines.add(line);
    };
    startCombat(pc);
}

static List<String> condFeatureNames(ClassFeatures.Active a) {
    List<String> out = new ArrayList<>();
    List<Map<String, Object>> all = new ArrayList<>(FeatureRuntime.cond(a));
    for (Map<String, Object> e : FeatureRuntime.effects(a)) all.addAll(FeatureSchema.entries(e, "when"));
    for (Map<String, Object> c : all) {
        if (!FeatureSchema.C_EFFECT.equals(c.get("type"))) continue;
        out.addAll(FeatureSchema.sub(c, FeatureSchema.V_AT_FEATURE));
    }
    return out;
}

// Uses a feature on purpose with default choices (targets in range, the first form / damage type, points)
boolean use(ClassFeatures.Active a) {
    FeatureRuntime.Offer o = FeatureRuntime.prepare(pc, a);
    if (o == null) return false;
    String why = FeatureRuntime.blocker(pc, a);
    if (!why.isEmpty() && why.contains("Attack")) { // "take the Attack action first" style conditions
        attack(pc, foe, mainAttack(), false, false);
        why = FeatureRuntime.blocker(pc, a);
    }
    if (!why.isEmpty() && (why.contains("already used") || why.contains("turn"))) {
        actionUsed = false;
        bonusUsed = false;
        why = FeatureRuntime.blocker(pc, a);
    }
    if (!why.isEmpty()) {
        lastBlock = why;
        return false;
    }
    for (Map<String, Object> e : FeatureRuntime.effects(a)) {
        if (FeatureSchema.F_SHAPE.equals(e.get("type"))) {
            for (ClassFeatures.Active c : FeatureRuntime.features(pc)) {
                if (!ClassFeatures.C_FORM.equals(c.f.choiceKind)) continue;
                for (String n : ClassFeatures.choices(pc.source, c)) {
                    Map<String, Object> npc = ClassFeatures.formNpc(n);
                    if (npc != null) { o.form = CustomAssets.str(npc, "id"); break; }
                }
            }
        }
        List<String> v = FeatureSchema.values(e);
        if (FeatureSchema.F_RESOURCE.equals(e.get("type")) && v.contains(FeatureSchema.V_FROM_SLOT)) {
            o.slotLevel = 1;
            FeatureRuntime.spendUses(pc, a, 0);
            pc.featureUses.replaceAll((kk, vv) -> Math.max(0, vv - 2)); // room to gain points
        }
        if (FeatureSchema.F_RESOURCE.equals(e.get("type")) && v.contains(FeatureSchema.V_TO_SLOT)) o.slotLevel = 1;
    }
    if (FeatureRuntime.picksTargets(a)) {
        List<CombatPanel.Tok> c = FeatureRuntime.candidates(pc, a);
        int max = FeatureRuntime.maxTargets(pc, a);
        o.targets = new ArrayList<>(c.subList(0, max == 0 ? c.size() : Math.min(max, c.size())));
    }
    if (CustomAssets.bool(FeatureRuntime.uses(a), "spendAny")) o.spend = Math.min(5, Math.max(1, FeatureRuntime.usesLeft(pc, a)));
    for (Map<String, Object> e : FeatureRuntime.effects(a)) { // something spent, for features that restore it
        List<String> v = FeatureSchema.values(e);
        if (FeatureSchema.F_RESOURCE.equals(e.get("type")) && (v.contains(FeatureSchema.V_RESTORE) || v.contains(FeatureSchema.V_REFILL_TO))) {
            String own = FeatureRuntime.poolKey(pc, a);
            pc.featureUses.replaceAll((k, val) -> k.equals(own) ? val : 0);
            Arrays.fill(pc.slots, 0);
        }
    }
    pc.hp = Math.max(1, pc.maxHp - 30); // room to heal
    ally.hp = Math.max(1, ally.maxHp - 30);
    FeatureRuntime.apply(o);
    accept(new ArrayList<>());
    return true;
}

String lastBlock = "";

WeaponRules.Attack mainAttack() {
    for (WeaponRules.Attack a : pc.attacks) if (!a.offHand && a.weapon != null && a.melee) return a;
    for (WeaponRules.Attack a : pc.attacks) if (!a.offHand && a.weapon != null) return a;
    for (WeaponRules.Attack a : pc.attacks) if (!a.offHand) return a;
    return pc.attacks.isEmpty() ? null : pc.attacks.get(0);
}

WeaponRules.Attack unarmed() {
    for (WeaponRules.Attack a : pc.attacks) if (CombatPanel.isUnarmed(a)) return a;
    return mainAttack();
}

// Drives a feature through the moments its activations name
int depth;

// Gets a feature going for a prerequisite: used on purpose if it can be, else driven through its own trigger
void prime(ClassFeatures.Active p) {
    if (depth > 3) return;
    depth++;
    try {
        if (FeatureRuntime.activeEntry(p) != null) use(p);
        else exercise(p);
    } finally {
        depth--;
    }
    actionUsed = false;
    bonusUsed = false;
}

// Puts what a feature's condition (and its effects' Only-when) asks for on the creatures it checks: conditions, light, a
// spell on the target, concentration, Hit Points, spent pools (Self -> the character, Target -> the foe, Actor -> the ally)
void seedConditions(ClassFeatures.Active a) {
    boolean not = false;
    List<Map<String, Object>> all = new ArrayList<>(FeatureRuntime.cond(a));
    for (Map<String, Object> e : FeatureRuntime.effects(a)) all.addAll(FeatureSchema.entries(e, "when"));
    for (Map<String, Object> c : all) {
        if ("NOT".equals(c.get("op"))) { not = true; continue; }
        if (c.containsKey("op")) continue;
        if (!not && FeatureSchema.C_LIGHT.equals(c.get("type"))) light = FeatureSchema.values(c).contains("Darkness") ? Lighting.DARK : Lighting.DIM;
        if (!not && FeatureSchema.C_HAS.equals(c.get("type")) && !FeatureSchema.values(c).isEmpty()) {
            String cnd = FeatureSchema.values(c).get(0);
            List<String> who = FeatureSchema.actors(c);
            CombatPanel.Tok x = who.contains("Target") ? foe : pc;
            if ("Concentrating On".equals(cnd)) { if (!FeatureSchema.sub(c, cnd).isEmpty()) pc.concentration = FeatureSchema.sub(c, cnd).get(0); }
            else if (!"Incapacitated".equals(cnd) && !"Concentration".equals(cnd)) addCondition(x, cnd);
        }
        String ty = CustomAssets.str(c, "type");
        List<String> who = FeatureSchema.actors(c);
        CombatPanel.Tok x = who.contains("Target") ? foe : who.contains("Actor") ? ally : pc;
        if (!not && FeatureSchema.C_EFFECT.equals(ty)) {
            for (String sp : FeatureSchema.sub(c, FeatureSchema.V_AT_SPELL)) { // a spell of yours on it (Hunter's Mark)
                CombatSpells.Effect fx = new CombatSpells.Effect();
                fx.spell = sp;
                fx.caster = pc.uid;
                x.effects.add(fx);
            }
        }
        if (!not && FeatureSchema.C_HP.equals(ty) && "=".equals(CustomAssets.str(c, "cmp"))) x.hp = CustomAssets.intVal(c, "number", 0);
        if (!not && FeatureSchema.C_RES.equals(ty)) {
            int n = CustomAssets.intVal(c, "number", 0);
            String op = CustomAssets.str(c, "cmp");
            for (String pn : FeatureSchema.sub(c, FeatureSchema.V_CUSTOM_RES)) {
                ClassFeatures.Active p = FeatureRuntime.poolByName(pc, pn);
                if (p == null) continue;
                int v = "=".equals(op) || "<=".equals(op) ? n : "<".equals(op) ? Math.max(0, n - 1) : ClassFeatures.maxUses(p, pc.source);
                pc.featureUses.put(p.key(), v);
            }
        }
        not = false;
    }
}

static final String[] P_TYPES = {"Fire", "Radiant", "Acid", "Cold", "Lightning", "Poison", "Necrotic", "Force"};

// Does the feature's condition (or an Only-when) name this value anywhere?
static boolean mentions(ClassFeatures.Active a, String value) {
    return JsonUtil.toJson(a.f.json).contains("\"" + value + "\"");
}

// Spells a feature's condition names ("Specific Spell")
static List<String> spellNames(ClassFeatures.Active a) {
    List<String> out = new ArrayList<>();
    List<Map<String, Object>> all = new ArrayList<>(FeatureRuntime.cond(a));
    for (Map<String, Object> e : FeatureRuntime.effects(a)) all.addAll(FeatureSchema.entries(e, "when"));
    for (Map<String, Object> c : all) out.addAll(FeatureSchema.sub(c, "Specific Spell"));
    return out;
}

String spellAttack; // the spell the next attack is (null = a weapon attack)

WeaponRules.Attack spellAtk(String name) {
    WeaponRules.Attack x = new WeaponRules.Attack();
    x.name = name;
    x.ability = "CHA";
    x.damageType = "Force";
    x.diceCount = 1;
    x.diceSides = 10;
    x.toHit = 11;
    x.melee = false;
    x.ranged = true;
    x.rangeNormal = 120;
    x.rangeLong = 120;
    return x;
}

// Has the feature fired with a visible result yet?
boolean done(ClassFeatures.Active a) {
    for (String l : firedLines) if (l.contains(" uses " + a.f.name + ":")) return true;
    return false;
}

void exercise(ClassFeatures.Active a) {
    // prerequisites: features named in "Under Effect" conditions (while raging, in Wild Shape...) are got going first
    for (String n : condFeatureNames(a)) {
        for (ClassFeatures.Active p : FeatureRuntime.features(pc)) if (p.f.name.equals(n) && p != a) prime(p);
        actionUsed = false;
        bonusUsed = false;
    }
    seedConditions(a);
    // effects aimed at a marked creature: the features that place that mark go first
    List<Map<String, Object>> markUsers = new ArrayList<>(FeatureRuntime.effects(a));
    markUsers.addAll(FeatureRuntime.acts(a));
    for (Map<String, Object> e : markUsers) {
        if (!FeatureSchema.actors(e).contains("Marked Creature")) continue;
        int id = FeatureSchema.subNum(FeatureSchema.map(e.get("who")), "Marked Creature", 0);
        for (ClassFeatures.Active p : FeatureRuntime.features(pc)) {
            if (p == a) continue;
            for (Map<String, Object> pe : FeatureRuntime.effects(p)) if (FeatureSchema.F_MARK.equals(pe.get("type")) && FeatureRuntime.number(pe, pc, p.clsLevel) == id) prime(p);
        }
    }
    List<Map<String, Object>> acts = FeatureRuntime.acts(a);
    for (Map<String, Object> act : acts) {
        String type = CustomAssets.str(act, "type");
        Map<String, Object> w = FeatureSchema.map(act.get("who"));
        List<String> who = FeatureSchema.values(w);
        boolean mine = who.isEmpty() || who.contains("Self");
        boolean enemy = who.contains("Any Enemy") || who.contains("Any Creature") || who.contains("Marked Creature");
        boolean allyT = who.contains("Any Ally");
        String outcome = CustomAssets.str(act, "outcome");
        switch (type) {
            case FeatureSchema.A_ACTIVE:
                use(a);
                break;
            case FeatureSchema.A_HIT: case FeatureSchema.A_DAMAGE: {
                boolean miss = "Failure".equals(outcome);
                int ac0 = foe.ac, pcAc = pc.ac;
                if (miss) { foe.ac = 40; pc.ac = 40; }
                boolean opp = mentions(a, FeatureSchema.V_OPPORTUNITY);
                List<String> spells = spellNames(a);
                for (int i = 0; i < 12 && !done(a); i++) {
                    foe.hp = foe.maxHp - 10; // hurt a little (features that need a wounded target)
                    if (!miss && i % 3 == 2) forceNat = 20; // a Critical Hit now and then
                    if (mine && !spells.isEmpty()) {
                        spellAttack = spells.get(i % spells.size()); // a spell attack with the spell its condition names (Eldritch Blast)
                        attack(pc, foe, spellAtk(spellAttack), false, !miss);
                        spellAttack = null;
                    } else if (mine) {
                        WeaponRules.Attack atk = i % 2 == 0 ? mainAttack() : unarmed();
                        attack(pc, foe, atk, opp, !miss);
                        actionUsed = false;
                    } else if (enemy) {
                        pc.hp = pc.maxHp;
                        pc.reactionsUsed = 0;
                        attack(foe, "Failure".equals(outcome) ? pc : (who.contains("Any Creature") ? ally : pc), foe.attacks.isEmpty() ? null : foe.attacks.get(0), false, i % 2 == 1);
                        if (!done(a)) attack(foe, pc, foe.attacks.isEmpty() ? null : foe.attacks.get(0), false, false);
                    } else if (allyT) {
                        attack(ally, foe, ally.attacks.isEmpty() ? null : ally.attacks.get(0), false, true);
                    }
                    if (i == 5) { nextTurn(); while (active != pc) nextTurn(); }
                }
                foe.ac = ac0;
                pc.ac = pcAc;
                break;
            }
            case FeatureSchema.A_SAVE:
                for (int i = 0; i < 12 && !done(a); i++) {
                    List<String> abs = FeatureSchema.abbrs(FeatureSchema.values(act));
                    String ab = abs.isEmpty() ? "WIS" : abs.get(0);
                    pc.hp = pc.maxHp;
                    pc.reactionsUsed = 0;
                    forcedSave(mine ? pc : ally, ab, i < 6 ? 30 : 5, foe, 20, true, "Fire");
                }
                break;
            case FeatureSchema.A_SKILL: case FeatureSchema.A_CHECK:
                for (int i = 0; i < 8 && !done(a); i++) {
                    List<String> v = FeatureSchema.values(act);
                    String skill = FeatureSchema.A_SKILL.equals(type) && !v.isEmpty() ? v.get(0) : "Athletics";
                    if (FeatureSchema.A_CHECK.equals(type) && !v.isEmpty()) {
                        String ab = FeatureSchema.abbr(v.get(0));
                        for (String s : GameData.ALL_SKILLS) if (CombatActions.abilityOf(s).equals(ab)) { skill = s; break; }
                    }
                    check(mine ? pc : ally, skill, 35);
                }
                break;
            case FeatureSchema.A_INIT:
                { String own = FeatureRuntime.poolKey(pc, a); pc.featureUses.replaceAll((k, v) -> k.equals(own) ? FeatureRuntime.maxUses(pc, a) : 0); } // spent pools (not its own), so restoring ones show
                accept(FeatureRuntime.combatStart(toks));
                break;
            case FeatureSchema.A_TURN_START: case FeatureSchema.A_TURN_END: case FeatureSchema.A_SPECIFIC: case FeatureSchema.A_ROUND:
                if (pc.hp > 0) pc.hp = Math.max(1, pc.maxHp / 3);
                if (ally.hp > 0) ally.hp = Math.max(1, ally.maxHp / 2);
                for (int i = 0; i < 12 && !done(a); i++) nextTurn();
                break;
            case FeatureSchema.A_HP_CHANGE:
                for (int i = 0; i < 6 && !done(a); i++) {
                    pc.reactionsUsed = 0;
                    pc.hp = pc.maxHp;
                    if (mine) attack(foe, pc, foe.attacks.isEmpty() ? null : foe.attacks.get(0), false, true);
                    else damage(allyT ? ally : foe, 12, "Fire", allyT ? foe : pc);
                    if (mine && !done(a)) damage(pc, 15, "Slashing", foe);
                }
                break;
            case FeatureSchema.A_HP_VALUE:
                pc.reactionsUsed = 0;
                if (mine || allyT) {
                    CombatPanel.Tok victim = allyT ? ally : pc;
                    victim.hp = 5;
                    damage(victim, 40, "Slashing", foe);
                }
                break;
            case FeatureSchema.A_DIES:
                foe.hp = 3;
                if (mine) attack(pc, foe, mainAttack(), false, true);
                damage(foe, 50, "Force", pc);
                break;
            case FeatureSchema.A_CAST: {
                List<String> names = new ArrayList<>(spellNames(a));
                names.add("Fire Bolt");
                names.add("Fireball");
                for (String sn : names) {
                    if (done(a)) break;
                    FeatureRuntime.Event ev = new FeatureRuntime.Event(FeatureSchema.A_CAST).by(pc).at(foe).timing(CustomAssets.str(act, "timing").isEmpty() ? FeatureRuntime.T_AFTER : CustomAssets.str(act, "timing"));
                    ev.spell = true;
                    ev.spellName = sn;
                    ev.cantrip = "Fire Bolt".equals(sn);
                    ev.spellLevel = ev.cantrip ? 0 : 3;
                    ev.spellSource = pc.source == null ? "" : CharacterStorage.recStr(pc.source, "characterClass");
                    accept(FeatureRuntime.fire(ev));
                }
                break;
            }
            case FeatureSchema.A_SIGNAL: {
                // run the features of this character that emit the signal
                int id = CustomAssets.intVal(act, "number", 0);
                for (ClassFeatures.Active p : FeatureRuntime.features(pc)) {
                    if (firedKeys.contains(a.key())) break;
                    for (Map<String, Object> e : FeatureRuntime.effects(p)) {
                        if (FeatureSchema.F_SIGNAL.equals(e.get("type")) && FeatureRuntime.number(e, pc, p.clsLevel) == id && p != a) {
                            for (CombatSpells.Effect fx : new ArrayList<>(pc.effects)) if (fx.key.equals(p.key())) removeEffect(pc, fx); // so it can start again
                            prime(p);
                        }
                    }
                }
                break;
            }
            case FeatureSchema.A_REST: {
                // the sheet's rest on a copy of the record with every pool and slot spent
                Map<String, Object> copy = App.recCopy(pc.source);
                Map<String, Object> used = new LinkedHashMap<>();
                for (ClassFeatures.Active p : ClassFeatures.active(copy)) if (p.f.hasUses() && !p.key().equals(a.key())) used.put(p.key(), ClassFeatures.maxUses(p, copy));
                copy.put("featureUses", used);
                Map<String, Object> slots = new LinkedHashMap<>();
                int[] mx = CombatSpells.maxSlots(copy, true);
                for (int l = 1; l <= 9; l++) slots.put(String.valueOf(l), mx[l - 1]);
                copy.put("spellSlotsUsed", slots);
                copy.put("pactSlotsUsed", mx[9]);
                List<String> vv = FeatureSchema.values(act);
                for (String n : FeatureRuntime.restTriggers(copy, vv.contains("Long Rest") && !vv.contains("Short Rest"))) {
                    if (!n.startsWith(a.f.name + ":")) continue;
                    firedKeys.add(a.key());
                    firedLines.add(pc.label + " uses " + n);
                }
                break;
            }
            case FeatureSchema.A_COMBAT_END:
                accept(FeatureRuntime.combatEnd());
                break;
            default:
        }
    }
}

// Is an always-on feature doing something right now? (one of its modifiers is live in a representative moment)
String passiveCheck(ClassFeatures.Active a) {
    List<String> hits = new ArrayList<>();
    // spell damage it adds (Potent Spellcasting, Agonizing Blast, Elemental Affinity...)
    List<String> sp = new ArrayList<>(spellNames(a));
    sp.add("Fire Bolt");
    sp.add("Fireball");
    String src = CharacterStorage.recStr(pc.source, "characterClass");
    for (String s : sp) for (String ty : P_TYPES) {
        List<String> why = new ArrayList<>();
        FeatureRuntime.damageBonus(pc, foe, null, true, "Fire Bolt".equals(s), s, src, ty, why);
        for (String w : why) if (w.startsWith(a.f.name + " ")) hits.add("spell damage: " + w);
    }
    for (Map<String, Object> e : FeatureRuntime.effects(a)) {
        if (FeatureRuntime.sheetHandled(a, e)) {
            hits.add("sheet: " + CustomAssets.str(e, "type"));
            continue;
        }
        for (CombatPanel.Tok bearer : new CombatPanel.Tok[]{pc, ally, foe}) {
            for (FeatureRuntime.Mod m : FeatureRuntime.mods(bearer)) {
                if (m.a != a || !m.e.equals(e)) continue;
                for (CombatPanel.Tok other : new CombatPanel.Tok[]{foe, pc, ally, foe2}) {
                if (other == bearer) continue;
                List<FeatureRuntime.Event> evs = new ArrayList<>();
                evs.add(null);
                evs.add(FeatureRuntime.attackEvent(bearer, other, bearer.attacks.isEmpty() ? null : bearer.attacks.get(0), false, false));
                FeatureRuntime.Event opp = FeatureRuntime.attackEvent(other, bearer, other.attacks.isEmpty() ? null : other.attacks.get(0), false, false);
                opp.opportunity = true;
                evs.add(opp);
                for (String ab : ClassFeatures.ABILITIES) {
                    FeatureRuntime.Event s = new FeatureRuntime.Event(FeatureSchema.A_SAVE).by(bearer).at(other);
                    s.kind = "save";
                    s.ability = ab;
                    evs.add(s);
                }
                for (FeatureRuntime.Event ev : evs) {
                    if (FeatureRuntime.live(m, other, ev)) {
                        hits.add("live on " + bearer.label + ": " + CustomAssets.str(e, "type"));
                        break;
                    }
                }
                }
            }
        }
    }
    return String.join("; ", new LinkedHashSet<>(hits));
}

Result run(ClassFeatures.Active a, Map<String, String> pick, String cls, String sub, String option) {
    Result r = new Result();
    r.cls = cls;
    r.sub = sub;
    r.name = a.f.name;
    r.option = option;
    r.level = String.valueOf(a.f.level);
    List<String> types = new ArrayList<>();
    for (Map<String, Object> x : FeatureRuntime.acts(a)) types.add(FeatureSchema.entryText(x, null, 1));
    r.activation = types.isEmpty() ? "Passive" : String.join(" + ", types);
    r.defined = !FeatureRuntime.effects(a).isEmpty();
    r.logged.addAll(a.f.logged);
    Map<String, Object> act = FeatureRuntime.activeEntry(a);
    r.outside = act != null && FeatureSchema.E_OUTSIDE.equals(CustomAssets.str(act, "economy"));
    firedKeys.clear();
    firedLines.clear();
    lastBlock = "";
    try {
        if (FeatureRuntime.isPassive(a) && FeatureRuntime.acts(a).size() <= 1) {
            seedConditions(a);
            for (String n : condFeatureNames(a)) for (ClassFeatures.Active p : FeatureRuntime.features(pc)) if (p.f.name.equals(n) && p != a) use(p);
            String pcheck = passiveCheck(a);
            r.status = !r.defined ? "NO-DEF" : pcheck.isEmpty() ? "PASSIVE-IDLE" : "PASSIVE-OK";
            r.notes = pcheck;
        } else {
            exercise(a);
            boolean fired = firedKeys.contains(a.key());
            boolean effective = false;
            if (fired) for (String l : firedLines) if (l.contains(" uses " + a.f.name)) {
                r.fired.add(l);
                if (l.contains(" uses " + a.f.name + ":") && !l.matches(".* uses [^:]*: marks [^,]*[.]")) effective = true;
            }
            r.status = r.outside ? "OUTSIDE" : !r.defined && !fired ? "NO-DEF" : fired ? (effective ? "FIRED" : "FIRED-EMPTY") : "NOT-FIRED";
            if (!fired && !lastBlock.isEmpty()) r.notes = "blocked: " + lastBlock;
        }
    } catch (RuntimeException ex) {
        r.status = "ERROR";
        StringBuilder sb = new StringBuilder(ex.toString());
        for (StackTraceElement el : ex.getStackTrace()) {
            if (sb.length() > 600) break;
            sb.append(" @ ").append(el.getFileName()).append(":").append(el.getLineNumber());
        }
        r.notes = sb.toString();
    }
    return r;
}

// ---------------- main ----------------
// The rules data the app loads at startup (official only: the user's homebrew isn't read, so the official classes are tested)
static boolean booted;

static void boot() {
    if (booted) return;
    booted = true;
    try {
        DataPaths.init(new String[0]);
    } catch (Exception ignored) {
        // desktop defaults
    }
    SpellData.loadExtraSpells();
    WeaponData.WEAPON_DB = WeaponData.loadWeaponDatabase();
    CustomAssets.applyToRuntime();
}

public static void main(String[] args) throws Exception {
    String report = args.length > 0 ? args[0] : "feature-sim.md";
    String filter = args.length > 2 ? args[2].toLowerCase() : "";
    boot();
    List<Result> results = new ArrayList<>();
    for (Map<String, Object> c : ClassData.officialClasses()) {
        String cls = CustomAssets.str(c, "name");
        if (!KITS.containsKey(cls)) continue;
        List<String> subs = new ArrayList<>();
        subs.add("");
        for (Object s : ClassData.listOf(c.get("subclasses"))) subs.add(CustomAssets.str((Map<?, ?>) s, "name"));
        for (String sub : subs) {
            Map<String, Object> base = character(cls, sub, new HashMap<>());
            for (ClassFeatures.Active a : ClassFeatures.active(base)) {
                if (!ClassFeatures.K_FEATURE.equals(a.f.kind)) continue;
                boolean classOwn = a.subclass.isEmpty();
                if (!sub.isEmpty() && classOwn) continue; // class features are tested with the plain character
                if (sub.isEmpty() && !classOwn) continue;
                if (a.parent != null) continue;       // options are run below, one at a time
                String id = (cls + "/" + sub + "/" + a.f.name).toLowerCase();
                List<String[]> variants = new ArrayList<>(); // {option, pick key}
                if (ClassFeatures.C_OPTIONS.equals(a.f.choiceKind)) for (ClassFeatures.Feature it : ClassFeatures.optionItems(a.f)) variants.add(new String[]{it.name, a.key()});
                if (variants.isEmpty() || !FeatureRuntime.effects(a).isEmpty() || FeatureRuntime.activeEntry(a) != null) variants.add(0, new String[]{"", ""});
                for (String[] v : variants) {
                    if (!filter.isEmpty() && !(id + "/" + v[0].toLowerCase()).contains(filter)) continue;
                    Map<String, String> pick = new HashMap<>();
                    if (!v[1].isEmpty()) pick.put(v[1], v[0]);
                    Map<String, Object> rec = character(cls, sub, pick);
                    FeatureSim sim = new FeatureSim(Objects.hash(cls, sub, a.f.name, v[0]));
                    sim.setup(rec);
                    ClassFeatures.Active target = null;
                    for (ClassFeatures.Active x : FeatureRuntime.features(sim.pc)) {
                        if (v[0].isEmpty() ? x.key().equals(a.key()) && x.parent == null : x.f.name.equalsIgnoreCase(v[0]) && x.parent != null) target = x;
                    }
                    if (target == null) continue;
                    results.add(sim.run(target, pick, cls, sub, v[0]));
                }
            }
        }
    }
    // ---- report ----
    Map<String, Integer> counts = new TreeMap<>();
    for (Result r : results) counts.merge(r.status, 1, Integer::sum);
    StringBuilder sb = new StringBuilder("# Feature simulation (level 20)\n\n");
    sb.append("Totals: ").append(counts).append(" of ").append(results.size()).append("\n\n");
    sb.append("| Class | Subclass | Feature | Option | Lv | Status | Activation | Notes |\n|---|---|---|---|---|---|---|---|\n");
    for (Result r : results) {
        String notes = r.notes + (r.fired.isEmpty() ? "" : " FIRED: " + r.fired.get(0)) + (r.logged.isEmpty() ? "" : " TRACKED: " + String.join("; ", r.logged));
        sb.append("| ").append(r.cls).append(" | ").append(r.sub).append(" | ").append(r.name).append(" | ").append(r.option).append(" | ").append(r.level)
                .append(" | ").append(r.status).append(" | ").append(r.activation.replace("|", "/")).append(" | ").append(notes.replace("|", "/").replace("\n", " ")).append(" |\n");
    }
    java.nio.file.Files.write(java.nio.file.Paths.get(report), sb.toString().getBytes("UTF-8"));
    if (args.length > 1) {
        List<Object> js = new ArrayList<>();
        for (Result r : results) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("cls", r.cls);
            m.put("sub", r.sub);
            m.put("name", r.name);
            m.put("option", r.option);
            m.put("level", r.level);
            m.put("status", r.status);
            m.put("activation", r.activation);
            m.put("notes", r.notes);
            m.put("fired", new ArrayList<Object>(r.fired));
            m.put("tracked", new ArrayList<Object>(r.logged));
            js.add(m);
        }
        java.nio.file.Files.write(java.nio.file.Paths.get(args[1]), JsonUtil.toPrettyJson(js).getBytes("UTF-8"));
    }
    System.out.println("Totals: " + counts + " of " + results.size());
}
}
