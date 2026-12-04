import java.util.*;
import java.util.List;

// Debug / testing: ready-made characters added from the Characters screen ("+ Add Test Characters").
// "Test Archmage" is a level 20 Wizard with every spell in SpellData (built-in + homebrew) prepared, so any
// spell can be tried in combat. Characters already in the list (matched by name) are skipped.
class TestCharacters {

static final String[] NAMES = {"Test Archmage", "Test Fighter", "Test Cleric", "Test Rogue", "Test Barbarian"};

static void addMissing() {
    List<Object> all = CharacterStorage.loadSavedCharacters();
    Set<String> existing = new HashSet<>();
    for (Object o : all) if (o instanceof Map) existing.add(CharacterStorage.recStr((Map<?, ?>) o, "name"));
    for (Map<String, Object> rec : build()) {
        if (existing.contains(CharacterStorage.recStr(rec, "name"))) continue;
        all.add(rec);
    }
    CharacterStorage.saveAllCharacters(all);
}

private static List<Map<String, Object>> build() {
    List<Map<String, Object>> out = new ArrayList<>();

    // Every spell: all cantrips + all levelled spells, prepared and in the spellbook
    List<String> cantrips = new ArrayList<>(), leveled = new ArrayList<>();
    List<Spell> spells = new ArrayList<>(SpellData.SPELLS.values());
    spells.sort(Comparator.comparingInt((Spell s) -> s.level).thenComparing(s -> s.name));
    for (Spell s : spells) (s.level == 0 ? cantrips : leveled).add(s.name);
    Map<String, Object> archmage = base("Test Archmage", "Human", "", "Sage", "Wizard", 20,
            stats(10, 16, 16, 20, 14, 12), 4,
            Arrays.asList("Arcana", "History"), "Skills? (2)", Arrays.asList("Investigation", "Medicine"),
            Arrays.asList("Quarterstaff", "Dagger (2)", "Spellbook", "Arcane focus", "Robe", "Backpack"));
    archmage.put("classSpells", classSpells("Wizard", cantrips, leveled, leveled));
    out.add(archmage);

    Map<String, Object> fighter = base("Test Fighter", "Human", "", "Soldier", "Fighter", 5,
            stats(18, 14, 16, 10, 12, 8), 6,
            Arrays.asList("Athletics", "Intimidation"), "Which skills? (2)", Arrays.asList("Perception", "Survival"),
            Arrays.asList("Longsword", "Shield", "Chain mail", "Longbow", "Arrow (20)", "Quiver", "Handaxe (2)", "Backpack"));
    choices(fighter).put("Fighting Style?", new ArrayList<Object>(Collections.singletonList("Defense")));
    out.add(fighter);

    Map<String, Object> cleric = base("Test Cleric", "Dwarf", "", "Acolyte", "Cleric", 3,
            stats(14, 10, 14, 10, 17, 12), 5,
            Arrays.asList("Insight", "Religion"), "Which skills? (2)", Arrays.asList("Medicine", "History"),
            Arrays.asList("Mace", "Shield", "Chain mail", "Holy symbol", "Healer's kit", "Backpack"));
    choices(cleric).put("Divine Order?", new ArrayList<Object>(Collections.singletonList("Protector")));
    cleric.put("classSpells", classSpells("Cleric",
            existing("Sacred Flame", "Guidance", "Toll the Dead"),
            existing("Cure Wounds", "Bless", "Healing Word", "Guiding Bolt", "Shield of Faith", "Inflict Wounds"),
            new ArrayList<>()));
    out.add(cleric);

    Map<String, Object> rogue = base("Test Rogue", "Halfling", "", "Criminal", "Rogue", 3,
            stats(10, 17, 14, 12, 12, 14), 4,
            Arrays.asList("Sleight of Hand", "Stealth"), "Skills? (4)", Arrays.asList("Acrobatics", "Deception", "Perception", "Investigation"),
            Arrays.asList("Shortsword", "Dagger (2)", "Shortbow", "Arrow (20)", "Quiver", "Leather armor", "Thieves' tools", "Backpack"));
    out.add(rogue);

    Map<String, Object> barbarian = base("Test Barbarian", "Orc", "", "Soldier", "Barbarian", 1,
            stats(17, 14, 16, 8, 12, 10), 0,
            Arrays.asList("Athletics", "Intimidation"), "Which skills? (2)", Arrays.asList("Perception", "Survival"),
            Arrays.asList("Greataxe", "Handaxe (4)", "Javelin (4)", "Backpack"));
    out.add(barbarian);

    return out;
}

// ---------------------------------------------------------------
// Level 20 characters for every official class and subclass ("+ Level 20 Test Characters"), built from classes.json
// alone: primary abilities at 20, the first starting-equipment package, the first options of every class decision and
// feature choice, and spells filled from the class's own pool. Names: "L20 <class> (<subclass>)".
// ---------------------------------------------------------------
static int addLevel20() {
    List<Object> all = CharacterStorage.loadSavedCharacters();
    Set<String> existing = new HashSet<>();
    for (Object o : all) if (o instanceof Map) existing.add(CharacterStorage.recStr((Map<?, ?>) o, "name"));
    int added = 0;
    for (String cls : ClassData.officialNames()) {
        List<Map<String, Object>> subs = ClassData.subclasses(cls);
        List<String> subNames = new ArrayList<>();
        for (Map<String, Object> s : subs) subNames.add(CustomAssets.str(s, "name"));
        if (subNames.isEmpty()) subNames.add("");
        for (String sub : subNames) {
            String name = "L20 " + cls + (sub.isEmpty() ? "" : " (" + sub + ")");
            if (existing.contains(name)) continue;
            try {
                all.add(level20(cls, sub, name));
                added++;
            } catch (RuntimeException ex) {
                // a class whose data can't build a character is skipped
            }
        }
    }
    CharacterStorage.saveAllCharacters(all);
    return added;
}

static Map<String, Object> level20(String cls, String sub, String name) {
    Map<String, Object> asset = ClassData.get(cls);
    // ability scores: primary abilities 20, then CON 16, DEX 14, the rest 10
    int[] v = {10, 14, 16, 10, 10, 10};
    List<String> order = Arrays.asList(GameData.STAT_ORDER);
    List<?> primary = ClassData.listOf(asset.get("primaryAbilities"));
    for (Object p : primary) {
        int i = indexOfStat(order, String.valueOf(p));
        if (i >= 0) v[i] = 20;
    }
    List<String> equipment = new ArrayList<>();
    List<Map<String, Object>> pkgs = ClassData.packages(cls);
    if (!pkgs.isEmpty()) equipment.addAll(ClassData.packageItems(pkgs.get(0)));
    List<String> skills = new ArrayList<>();
    int skillCount = CustomAssets.intVal(asset, "skillChoiceCount", 2);
    for (Object s : ClassData.listOf(asset.get("skillChoices"))) if (skills.size() < skillCount) skills.add(String.valueOf(s));
    Map<String, Object> m = base(name, "Human", "", "Soldier", cls, 20, stats(v[0], v[1], v[2], v[3], v[4], v[5]),
            hdAverage(cls), Arrays.asList("Athletics", "Intimidation"), "Skills?", skills, equipment);
    if (!sub.isEmpty()) {
        Map<String, Object> subs = new LinkedHashMap<>();
        subs.put(cls, sub);
        m.put("subclasses", subs);
    }
    // class decisions (fighting styles, orders...): the first options
    Map<String, Object> ch = choices(m);
    ch.clear();
    for (DecisionItem d : GameData.CLASS_DECISIONS.getOrDefault(cls, Collections.emptyList())) {
        List<Object> pick = new ArrayList<>();
        if ("SKILLS".equals(d.type)) pick.addAll(skills);
        else if (d.options != null) for (String o : d.options) if (pick.size() < Math.max(1, d.count)) pick.add(o);
        if (!pick.isEmpty()) ch.put(d.label, pick);
    }
    if (!ch.containsKey("Skills?") && ch.isEmpty()) ch.put("Skills?", new ArrayList<Object>(skills));
    CharacterStorage.refreshDerived(m);
    // feature choices: the first options of each
    Map<String, Object> fc = new LinkedHashMap<>();
    m.put("featureChoices", fc);
    for (ClassFeatures.Active a : ClassFeatures.active(m)) {
        if (ClassFeatures.C_NONE.equals(a.f.choiceKind)) continue;
        List<String> opts = ClassFeatures.choiceOptions(m, a);
        int n = Math.max(1, ClassFeatures.choiceCount(m, a));
        List<Object> sel = new ArrayList<>();
        for (String o : opts) if (sel.size() < n) sel.add(o);
        if (!sel.isEmpty()) fc.put(a.key(), sel);
    }
    // weapon masteries: the weapons carried, as many as the class allows
    int masteries = WeaponRules.masteryCount(m);
    if (masteries > 0) {
        List<Object> picks = new ArrayList<>();
        for (String e : equipment) {
            WeaponEntry w = WeaponData.find(GameData.stripEquipmentCount(e));
            if (w != null && picks.size() < masteries && !picks.contains(w.name) && ClassData.masteryFits(cls, w)) picks.add(w.name);
        }
        m.put("weaponMasteries", picks);
    }
    if (ClassData.isCaster(m, cls)) m.put("classSpells", level20Spells(m, cls));
    CharacterStorage.refreshDerived(m);
    return m;
}

// Fixed hit points per level after 1: the hit die's average rounded up (d10 -> 6)
private static int hdAverage(String cls) {
    String hd = ClassData.hitDie(cls).replaceAll("[^0-9]", "");
    int sides = hd.isEmpty() ? 8 : Integer.parseInt(hd);
    return sides / 2 + 1;
}

private static int indexOfStat(List<String> order, String ab) {
    for (int i = 0; i < order.size(); i++) {
        String s = order.get(i);
        if (s.equalsIgnoreCase(ab) || s.toUpperCase().startsWith(ab.toUpperCase()) || ab.toUpperCase().startsWith(s.toUpperCase())) return i;
    }
    return -1;
}

// Cantrips and prepared spells from the class's pool, spread over every spell level it can cast (highest first);
// a spellbook holds the prepared spells plus the rest of the pool; Arcanum-style abilities get the first spell of their level
private static Map<String, Object> level20Spells(Map<String, Object> rec, String cls) {
    List<String> cantrips = new ArrayList<>();
    int nc = ClassData.cantripsKnown(rec, cls, 20);
    for (Spell s : ClassData.spellPool(rec, cls, 20, 0, 0)) if (cantrips.size() < nc) cantrips.add(s.name);
    int max = ClassData.maxSpellLevel(rec, cls, 20), np = ClassData.preparedCount(rec, cls, 20);
    List<List<String>> byLevel = new ArrayList<>();
    for (int l = 1; l <= max; l++) {
        List<String> names = new ArrayList<>();
        for (Spell s : ClassData.spellPool(rec, cls, 20, l, l)) names.add(s.name);
        byLevel.add(names);
    }
    List<String> prepared = new ArrayList<>();
    for (int round = 0; prepared.size() < np; round++) {
        boolean any = false;
        for (int l = byLevel.size() - 1; l >= 0 && prepared.size() < np; l--) {
            if (round < byLevel.get(l).size()) {
                prepared.add(byLevel.get(l).get(round));
                any = true;
            }
        }
        if (!any) break;
    }
    List<String> book = new ArrayList<>();
    if (SpellData.isPreparedFromBook(ClassData.casterKey(rec, cls))) {
        book.addAll(prepared);
        for (List<String> l : byLevel) for (String n : l) if (!book.contains(n)) book.add(n);
    }
    Map<String, List<String>> lists = CharacterStorage.emptyClassSpells();
    lists.get("cantrips").addAll(cantrips);
    lists.get("prepared").addAll(prepared);
    lists.get("spellbook").addAll(book);
    for (int lv = 1; lv <= 20; lv++) {
        for (ClassFeatures.Feature f : ClassData.arcanaAt(rec, cls, lv)) {
            List<Spell> pool = ClassData.spellPool(rec, cls, 20, f.spellLevel, f.spellLevel);
            if (!pool.isEmpty()) lists.get("arcanum").add(pool.get(0).name);
        }
    }
    Map<String, Map<String, List<String>>> all = new LinkedHashMap<>();
    all.put(cls, lists);
    return CharacterStorage.classSpellsToJson(all);
}

// hpRoll: the hit die result used for every level after 1 (0 for a level 1 character)
private static Map<String, Object> base(String name, String species, String lineage, String background, String cls, int level,
                                        Map<String, Object> stats, int hpRoll, List<String> bgSkills,
                                        String skillLabel, List<String> classSkills, List<String> equipment) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("name", name);
    m.put("species", species);
    m.put("lineage", lineage);
    m.put("characterClass", cls);
    m.put("background", background);
    m.put("backgroundSkills", new ArrayList<Object>(bgSkills));
    m.put("languages", new ArrayList<Object>(Arrays.asList("Common")));
    m.put("stats", stats);
    m.put("speed", GameData.computeSpeed(species, lineage));
    m.put("size", GameData.computeSize(species));
    m.put("creatureType", GameData.computeCreatureType(species));
    m.put("climbSpeed", GameData.computeClimbSpeed(species));
    m.put("cantripsKnown", new ArrayList<Object>());
    m.put("spellsKnown", new ArrayList<Object>());
    m.put("gold", 100);
    m.put("equipment", new ArrayList<Object>(equipment));
    Map<String, Object> choices = new LinkedHashMap<>();
    choices.put(skillLabel, new ArrayList<Object>(classSkills));
    m.put("classChoices", choices);
    m.put("asiMode", "PLUS2PLUS1");
    m.put("asiIncreases", new LinkedHashMap<String, Object>());
    m.put("level", level);
    Map<String, Object> classLevels = new LinkedHashMap<>();
    classLevels.put(cls, level);
    m.put("classLevels", classLevels);
    List<Object> rolls = new ArrayList<>();
    for (int i = 1; i < level; i++) rolls.add(hpRoll);
    m.put("hpRolls", rolls);
    m.put("feats", new ArrayList<Object>());
    m.put("conditions", new ArrayList<Object>(Arrays.asList("Conscious")));
    m.put("token", Tokens.read(null, Tokens.PC_COLOR));
    m.put("id", CustomAssets.newId());
    m.put("speciesRules", 2024);
    CharacterStorage.refreshDerived(m); // hp, hitDice
    return m;
}

@SuppressWarnings("unchecked")
private static Map<String, Object> choices(Map<String, Object> rec) {
    return (Map<String, Object>) rec.get("classChoices");
}

private static Map<String, Object> stats(int str, int dex, int con, int intel, int wis, int cha) {
    Map<String, Object> s = new LinkedHashMap<>();
    int[] v = {str, dex, con, intel, wis, cha};
    for (int i = 0; i < GameData.STAT_ORDER.length; i++) s.put(GameData.STAT_ORDER[i], v[i]);
    return s;
}

private static Map<String, Object> classSpells(String cls, List<String> cantrips, List<String> prepared, List<String> spellbook) {
    Map<String, List<String>> lists = CharacterStorage.emptyClassSpells();
    lists.get("cantrips").addAll(cantrips);
    lists.get("prepared").addAll(prepared);
    lists.get("spellbook").addAll(spellbook);
    Map<String, Map<String, List<String>>> all = new LinkedHashMap<>();
    all.put(cls, lists);
    return CharacterStorage.classSpellsToJson(all);
}

// The names that exist in SpellData (skips any a homebrew edit removed)
private static List<String> existing(String... names) {
    List<String> out = new ArrayList<>();
    for (String n : names) if (SpellData.lookup(n) != null) out.add(n);
    return out;
}
}
