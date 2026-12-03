import java.util.*;
import java.util.List;

// Every class, subclass and spell list, official or homebrew, read from data: nothing about a particular class is
// written in code. The official ones (2024 PHB classes + the Artificer, their subclasses, and the class / subclass spell
// lists) are bundled in classes.json, in exactly the shape the Asset Library's class editor saves, so they're read-only
// examples of the same system. A homebrew class with an official class's name replaces it while it exists.
//
// Class asset (CustomAssets.CLASSES, and every entry of classes.json "classes"):
//   name, description, template (TEMPLATES), hitDie, primaryAbilities[], tags[]
//   weaponMasteries (base count; a feature's Weapon Mastery part can raise it), masteryWeapons (MASTERY_FILTERS)
//   multiclass {abilities[], mode "All" | "Any", min}         ability scores needed to multiclass into it
//   packages [{name, items[], gold}]                          starting equipment choices (A, B, C...)
//   savingThrows[], skillChoices[], skillChoiceCount, armorTraining[], weaponProficiencies[] (WEAPON_GROUPS or weapon
//   names), toolProficiencies[], toolChoices [{count, from (TOOL_GROUPS)}]
//   spellcaster, casterType (CASTER_TYPES), spellcastingAbility, slotProgression (PROGRESSIONS),
//   cantripTable[20], preparedTable[20], spellbookStart, spellbookPerLevel
//   slotTable[20][9] (Custom progression: slots of spell levels 1-9 at each class level), multiclassSlots (MULTICLASS_SLOTS:
//   how a Custom table's levels count when multiclassing), pactSlotTable[20] + pactLevelTable[20] (Pact Magic: slot count
//   and slot level per class level; missing = the 2024 Warlock table)
//   cantripSwapTable[20], spellSwapTable[20] (cantrips / spells it can replace on gaining that level; missing = 1 each),
//   restSwap (SpellData.REST_SWAPS: what a Long Rest lets it change), ritualCasting (SpellData.RITUALS),
//   spellcastingFocus (SpellData.FOCUSES)
//   spellLists[] (Magic List Unlock abilities without "kind": level, name, description, list, listMode, spellLevel, upTo,
//                 freeCasts, passive; the lists it can choose from / always has prepared at each class level)
//   resources[]  (Class Resources: {name, description, type Value / Dice, level, max: Amount, die: Amount, replenish[], formerly[]})
//   features[]   (ability JSON, one per ability, each with its level; a Feature uses FeatureSchema)
//   subclasses[] {id, name, description, tags[], resources[], features[] (each labelled with its level), spellLists[], and
//                 optionally its own spellcasting: every Magic field above (spellcaster, casterType, slotProgression...)}
// Lists asset (CustomAssets.LISTS, and classes.json "lists"): name, description, fromClasses[] (every spell on those
//   classes' spell tags), spells[] (picked one by one), tags[]
//
// The rules tables the rest of the app reads (GameData.CLASS_INFO, CLASS_SAVING_THROWS, CLASS_DECISIONS,
// SPELL_SLOTS_LEVEL1, SpellData.CASTER_TYPE...) are rebuilt from these by apply(), run by CustomAssets.applyToRuntime().
class ClassData {

static final String FILE = "classes.json";

static final String T_FULL = "Full Caster", T_HALF = "Half Caster", T_MARTIAL = "Martial";
static final String[] TEMPLATES = {T_FULL, T_HALF, T_MARTIAL};
static final String[] CASTER_TYPES = {SpellData.PREPARED, SpellData.LEARNED, SpellData.SPELLBOOK};
static final String P_FULL = "Full", P_HALF = "Half", P_THIRD = "Third", P_PACT = "Pact Magic", P_CUSTOM = "Custom", P_NONE = "None";
static final String[] PROGRESSIONS = {P_FULL, P_HALF, P_THIRD, P_PACT, P_CUSTOM};
static final String[] MULTICLASS_SLOTS = {P_FULL, P_HALF, P_THIRD, P_NONE};
// Every Magic field (a subclass without its own spellcasting drops these)
static final String[] MAGIC_KEYS = {"casterType", "spellcastingAbility", "slotProgression", "cantripTable", "preparedTable", "spellbookStart",
        "spellbookPerLevel", "slotTable", "multiclassSlots", "pactSlotTable", "pactLevelTable", "cantripSwapTable", "spellSwapTable", "restSwap",
        "ritualCasting", "spellcastingFocus"};
static final String M_ANY = "Simple or Martial weapons", M_MELEE = "Simple or Martial Melee weapons", M_FINESSE = "Weapons with Finesse or Light";
static final String[] MASTERY_FILTERS = {M_ANY, M_MELEE, M_FINESSE};
static final String[] WEAPON_GROUPS = {"Simple", "Martial", "Simple Melee", "Simple Ranged", "Martial Melee", "Martial Ranged",
        "Martial (Finesse or Light)", "Martial (Light)", "Martial (Finesse)"};
static final String[] TOOL_GROUPS = {"Artisan's Tools", "Musical Instruments", "Artisan's Tools or Musical Instrument", "Gaming Sets", "Any tool"};

static final int[] FULL_CANTRIPS = {3, 3, 3, 4, 4, 4, 4, 4, 4, 5, 5, 5, 5, 5, 5, 5, 5, 5, 5, 5};
static final int[] FULL_PREPARED = {4, 5, 6, 7, 9, 10, 11, 12, 14, 15, 16, 16, 17, 17, 18, 18, 19, 20, 21, 22};
static final int[] HALF_PREPARED = {2, 3, 4, 5, 6, 6, 7, 7, 9, 9, 10, 10, 11, 11, 12, 12, 14, 14, 15, 15};
static final int[] NONE = new int[20];

// ===============================================================
// classes.json
// ===============================================================
private static List<Map<String, Object>> officialClasses, officialLists;

private static synchronized void load() {
    if (officialClasses != null) return;
    officialClasses = new ArrayList<>();
    officialLists = new ArrayList<>();
    try {
        String content = new String(java.nio.file.Files.readAllBytes(DataPaths.resource(FILE)), java.nio.charset.StandardCharsets.UTF_8);
        Object parsed = new MiniJsonParser(content).parse();
        if (parsed instanceof Map) {
            readInto(((Map<?, ?>) parsed).get("classes"), officialClasses);
            readInto(((Map<?, ?>) parsed).get("lists"), officialLists);
        }
    } catch (Exception ex) {
        // classes.json missing or unreadable: no official classes (homebrew still works)
    }
    for (Map<String, Object> c : officialClasses) {
        for (Object s : listOf(c.get("subclasses"))) if (s instanceof Map) castMap(s).put("builtin", true);
    }
    officialClasses = Collections.unmodifiableList(officialClasses);
    officialLists = Collections.unmodifiableList(officialLists);
}

private static void readInto(Object arr, List<Map<String, Object>> out) {
    if (!(arr instanceof List)) return;
    for (Object o : (List<?>) arr) {
        if (!(o instanceof Map)) continue;
        Map<String, Object> a = new LinkedHashMap<>();
        for (Map.Entry<?, ?> en : ((Map<?, ?>) o).entrySet()) a.put(String.valueOf(en.getKey()), en.getValue());
        a.put("builtin", true);
        if (CustomAssets.str(a, "id").isEmpty()) a.put("id", "off-" + CustomAssets.str(a, "name").toLowerCase().replaceAll("[^a-z0-9]+", "-"));
        out.add(a);
    }
}

@SuppressWarnings("unchecked")
static Map<String, Object> castMap(Object o) {
    return (Map<String, Object>) o;
}

static List<?> listOf(Object o) {
    return o instanceof List ? (List<?>) o : Collections.emptyList();
}

static List<Map<String, Object>> officialClasses() {
    load();
    return officialClasses;
}

static List<Map<String, Object>> officialLists() {
    load();
    return officialLists;
}

static boolean isOfficial(Map<?, ?> asset) {
    return asset != null && Boolean.TRUE.equals(asset.get("builtin"));
}

static Map<String, Object> official(String name) {
    for (Map<String, Object> c : officialClasses()) if (CustomAssets.str(c, "name").equalsIgnoreCase(name)) return c;
    return null;
}

static Map<String, Object> officialList(String name) {
    for (Map<String, Object> l : officialLists()) if (CustomAssets.str(l, "name").equalsIgnoreCase(name)) return l;
    return null;
}

static List<String> officialNames() {
    List<String> out = new ArrayList<>();
    for (Map<String, Object> c : officialClasses()) out.add(CustomAssets.str(c, "name"));
    return out;
}

static List<String> officialListNames() {
    List<String> out = new ArrayList<>();
    for (Map<String, Object> l : officialLists()) out.add(CustomAssets.str(l, "name"));
    return out;
}

// ===============================================================
// Effective classes (homebrew replaces the official class of the same name)
// ===============================================================
static Map<String, Object> get(String name) {
    if (name == null || name.isEmpty()) return null;
    Map<String, Object> hb = CustomAssets.findByName(CustomAssets.CLASSES, name);
    return hb != null ? hb : official(name);
}

// Every class name: official ones first (in book order), then homebrew-only classes
static List<String> names() {
    List<String> out = new ArrayList<>(officialNames());
    for (Map<String, Object> a : CustomAssets.all(CustomAssets.CLASSES)) {
        String n = CustomAssets.str(a, "name");
        boolean dup = false;
        for (String o : out) if (o.equalsIgnoreCase(n)) dup = true;
        if (!dup) out.add(n);
    }
    return out;
}

static List<Map<String, Object>> features(Map<String, Object> asset) {
    return CustomAssets.entries(asset, "features");
}

static String hitDie(String cls) {
    Map<String, Object> a = get(cls);
    String hd = a == null ? "" : CustomAssets.str(a, "hitDie");
    return hd.isEmpty() ? "d8" : hd;
}

// ===============================================================
// Subclasses: the class's own "subclasses" plus standalone Subclass assets that name it as their parent
// ===============================================================
static List<Map<String, Object>> subclasses(String cls) {
    List<Map<String, Object>> out = new ArrayList<>();
    Map<String, Object> ca = get(cls);
    if (ca != null) {
        for (Object o : listOf(ca.get("subclasses"))) {
            if (!(o instanceof Map)) continue;
            Map<String, Object> s = castMap(o);
            if (!CustomAssets.str(s, "name").trim().isEmpty()) out.add(s);
        }
    }
    for (Map<String, Object> a : CustomAssets.all(CustomAssets.SUBCLASSES)) {
        if (!cls.equals(CustomAssets.str(a, "parentClass"))) continue;
        boolean dup = false;
        for (Map<String, Object> s : out) if (CustomAssets.str(s, "name").equalsIgnoreCase(CustomAssets.str(a, "name"))) dup = true;
        if (!dup) out.add(a);
    }
    return out;
}

static Map<String, Object> subclass(String cls, String name) {
    if (name == null) return null;
    for (Map<String, Object> s : subclasses(cls)) if (CustomAssets.str(s, "name").equals(name)) return s;
    return null;
}

// Tags of an embedded subclass: its own, or its class's
static List<String> subclassTags(String cls, Map<String, Object> s) {
    if (s.get("tags") instanceof List) return CustomAssets.list(s, "tags");
    Map<String, Object> ca = get(cls);
    return ca == null ? new ArrayList<>() : Tags.tagsOf(CustomAssets.CLASSES, cls);
}

// The class level its subclass is chosen at: its Subclass Choice ability (a standalone subclass's own level if the
// class has none). 0 = the class has no subclass choice at all.
static int subclassLevel(String cls) {
    for (ClassFeatures.Feature f : ClassFeatures.ofClass(cls)) if (f.isKind(ClassFeatures.K_SUBCLASS)) return f.level;
    return 0;
}

static int subclassLevel(String cls, Map<String, Object> sub) {
    int lv = subclassLevel(cls);
    if (lv > 0) return lv;
    return sub == null ? 3 : CustomAssets.intVal(sub, "subclassLevel", 3);
}

// Every official subclass: {class name, subclass} pairs (Asset Library listing)
static List<Object[]> officialSubclasses() {
    List<Object[]> out = new ArrayList<>();
    for (Map<String, Object> c : officialClasses()) {
        for (Object o : listOf(c.get("subclasses"))) if (o instanceof Map) out.add(new Object[]{CustomAssets.str(c, "name"), castMap(o)});
    }
    return out;
}

static Object[] officialSubclass(String name) {
    for (Object[] p : officialSubclasses()) if (CustomAssets.str(castMap(p[1]), "name").equalsIgnoreCase(name)) return p;
    return null;
}

// The official feature named `name` that defines Options (older homebrew "Divine Order" choices borrow its items)
static ClassFeatures.Feature officialFeature(String name) {
    for (Map<String, Object> c : officialClasses()) {
        for (ClassFeatures.Feature f : ClassFeatures.fromAsset(c)) if (f.name.equalsIgnoreCase(name) && !f.items.isEmpty()) return f;
    }
    return null;
}

// ===============================================================
// Lists (spell lists classes can choose from or always have prepared)
// ===============================================================
static Map<String, Object> list(String name) {
    if (name == null || name.isEmpty()) return null;
    Map<String, Object> hb = CustomAssets.findByName(CustomAssets.LISTS, name);
    return hb != null ? hb : officialList(name);
}

static List<String> listNames() {
    List<String> out = new ArrayList<>(officialListNames());
    for (Map<String, Object> a : CustomAssets.all(CustomAssets.LISTS)) {
        String n = CustomAssets.str(a, "name");
        if (!out.contains(n)) out.add(n);
    }
    return out;
}

// Spell names on a list: every spell tagged with one of its classes, plus the ones picked by name
static LinkedHashSet<String> listSpells(Map<String, Object> list) {
    LinkedHashSet<String> out = new LinkedHashSet<>();
    if (list == null) return out;
    List<String> from = CustomAssets.list(list, "fromClasses");
    if (!from.isEmpty()) {
        for (Spell s : SpellData.SPELLS.values()) {
            for (String c : from) if (s.classes.contains(c)) { out.add(s.name); break; }
        }
    }
    for (String s : CustomAssets.list(list, "spells")) if (SpellData.lookup(s) != null) out.add(s);
    return out;
}

static LinkedHashSet<String> listSpells(String name) {
    return listSpells(list(name));
}

// ===============================================================
// Features a class has at a class level (with a subclass and the options picked on Options features)
// ===============================================================
static List<ClassFeatures.Feature> featuresAt(Map<?, ?> rec, String cls, int clsLevel, String subName) {
    List<ClassFeatures.Feature> out = new ArrayList<>();
    Map<String, Object> ca = get(cls);
    for (ClassFeatures.Feature f : ClassFeatures.fromAsset(ca)) if (f.level <= clsLevel) addWithPicks(out, rec, f, cls, "");
    Map<String, Object> sa = subName == null ? null : subclass(cls, subName);
    if (sa != null) for (ClassFeatures.Feature f : ClassFeatures.fromAsset(sa)) if (f.level <= clsLevel) addWithPicks(out, rec, f, cls, subName);
    return out;
}

private static void addWithPicks(List<ClassFeatures.Feature> out, Map<?, ?> rec, ClassFeatures.Feature f, String cls, String sub) {
    out.add(f);
    if (rec == null || !ClassFeatures.C_OPTIONS.equals(f.choiceKind)) return;
    ClassFeatures.Active a = new ClassFeatures.Active();
    a.f = f;
    a.cls = cls;
    a.subclass = sub;
    List<String> picks = ClassFeatures.choices(rec, a);
    for (ClassFeatures.Feature it : ClassFeatures.optionItems(f)) if (picks.contains(it.name)) out.add(it);
}

static String recSub(Map<?, ?> rec, String cls) {
    return rec == null ? null : CustomAssets.recSubclasses(rec).get(cls);
}

// ===============================================================
// Spellcasting: class casters are keyed by class name; a subclass with its own spellcasting (Eldritch Knight,
// Arcane Trickster) is keyed "Class:Subclass" and only for characters who have it.
// ===============================================================
static String casterKey(Map<?, ?> rec, String cls) {
    if (cls == null) return "";
    if (SpellData.CASTER_TYPE.containsKey(cls)) return cls;
    String sub = recSub(rec, cls);
    if (sub != null && SpellData.CASTER_TYPE.containsKey(cls + ":" + sub)) return cls + ":" + sub;
    return cls;
}

static boolean isCaster(Map<?, ?> rec, String cls) {
    return SpellData.isCaster(casterKey(rec, cls));
}

// The character's casting classes as {caster key: class level} (input for SpellData's slot tables)
static Map<String, Integer> casterLevels(Map<?, ?> rec) {
    Map<String, Integer> out = new LinkedHashMap<>();
    for (Map.Entry<String, Integer> en : CharacterStorage.recClassLevels(rec).entrySet()) out.put(casterKey(rec, en.getKey()), en.getValue());
    return out;
}

static Map<String, Integer> casterLevels(Map<?, ?> rec, Map<String, Integer> classLevels) {
    Map<String, Integer> out = new LinkedHashMap<>();
    for (Map.Entry<String, Integer> en : classLevels.entrySet()) out.put(casterKey(rec, en.getKey()), en.getValue());
    return out;
}

static int cantripsKnown(Map<?, ?> rec, String cls, int clsLevel) {
    int base = SpellData.cantripsKnown(casterKey(rec, cls), clsLevel);
    return base + (rec == null ? 0 : ClassFeatures.extraCantrips(rec, cls));
}

static int preparedCount(Map<?, ?> rec, String cls, int clsLevel) {
    return SpellData.preparedCount(casterKey(rec, cls), clsLevel);
}

static int maxSpellLevel(Map<?, ?> rec, String cls, int clsLevel) {
    return SpellData.maxSpellLevel(casterKey(rec, cls), clsLevel);
}

static String castingAbility(Map<?, ?> rec, String cls) {
    return SpellData.CASTING_ABILITY.getOrDefault(casterKey(rec, cls), "INT");
}

// Spells a class can choose from at a class level: every list its "Magic List Unlock" abilities open (choose-from mode).
// Classes without one fall back to the spells tagged with their name (or an older homebrew class's borrowed list).
static LinkedHashSet<String> spellPool(Map<?, ?> rec, String cls, int clsLevel) {
    LinkedHashSet<String> out = new LinkedHashSet<>();
    boolean any = false;
    for (ClassFeatures.Feature f : featuresAt(rec, cls, clsLevel, recSub(rec, cls))) {
        if (!f.isKind(ClassFeatures.K_LIST) || !ClassFeatures.L_CHOOSE.equals(f.listMode)) continue;
        any = true;
        for (String n : f.list.isEmpty() ? tagged(cls) : listSpells(f.list)) if (withinCap(f, n)) out.add(n);
    }
    if (!any) out.addAll(tagged(CustomAssets.spellListFor(cls)));
    return out;
}

// A list ability's "upTo" cap (only spells up to that level; 0 = cantrips only)
static boolean withinCap(ClassFeatures.Feature f, String spell) {
    if (f.upTo < 0) return true;
    Spell s = SpellData.lookup(spell);
    return s == null || s.level <= f.upTo;
}

private static LinkedHashSet<String> tagged(String cls) {
    LinkedHashSet<String> out = new LinkedHashSet<>();
    for (Spell s : SpellData.SPELLS.values()) if (s.classes.contains(cls)) out.add(s.name);
    return out;
}

// The pool as spells from minLevel to maxLevel, sorted by level then name
static List<Spell> spellPool(Map<?, ?> rec, String cls, int clsLevel, int minLevel, int maxLevel) {
    List<Spell> out = new ArrayList<>();
    for (String n : spellPool(rec, cls, clsLevel)) {
        Spell s = SpellData.lookup(n);
        if (s != null && s.level >= minLevel && s.level <= maxLevel) out.add(s);
    }
    out.sort(Comparator.comparingInt((Spell s) -> s.level).thenComparing(s -> s.name));
    return out;
}

// Mystic Arcanum-style abilities gained exactly at this class level: the spell level of each
static List<ClassFeatures.Feature> arcanaAt(Map<?, ?> rec, String cls, int clsLevel) {
    List<ClassFeatures.Feature> out = new ArrayList<>();
    for (ClassFeatures.Feature f : featuresAt(rec, cls, clsLevel, recSub(rec, cls))) {
        if (f.level == clsLevel && f.isKind(ClassFeatures.K_LIST) && ClassFeatures.L_ARCANUM.equals(f.listMode)) out.add(f);
    }
    return out;
}

static int arcanumCount(Map<?, ?> rec, String cls, int clsLevel) {
    int n = 0;
    for (ClassFeatures.Feature f : featuresAt(rec, cls, clsLevel, recSub(rec, cls))) {
        if (f.isKind(ClassFeatures.K_LIST) && ClassFeatures.L_ARCANUM.equals(f.listMode)) n++;
    }
    return n;
}

// A spell a character has from a class feature or another source without preparing it
static final class Grant {
    String source = "", ability = "", freeKey = "";
    int freeUses;
}

// Always-prepared spells from "Magic List Unlock" abilities (always-prepared mode): only spells of levels the class can
// cast (cantrips always), so a subclass list unlocks a little more at each spell level. Free casts per Long Rest come
// from the ability's freeCasts.
static LinkedHashMap<String, Grant> classGrants(Map<?, ?> rec) {
    LinkedHashMap<String, Grant> out = new LinkedHashMap<>();
    if (rec == null) return out;
    for (ClassFeatures.Active a : ClassFeatures.active(rec)) {
        ClassFeatures.Feature f = a.f;
        if (!f.isKind(ClassFeatures.K_LIST) || !ClassFeatures.L_ALWAYS.equals(f.listMode)) continue;
        int max = isCaster(rec, a.cls) ? maxSpellLevel(rec, a.cls, a.clsLevel) : 9; // non-casters (Wild Heart rituals) aren't capped
        int free = f.freeCasts == null ? 0 : Math.max(0, f.freeCasts.eval(rec, a.clsLevel));
        for (String n : listSpells(f.list)) {
            Spell s = SpellData.lookup(n);
            if (s == null || (s.level > Math.max(1, max) && s.level > 0) || !withinCap(f, n)) continue;
            if (out.containsKey(n)) continue;
            Grant g = new Grant();
            g.source = a.cls + " (" + f.name + ")";
            g.ability = castingAbility(rec, a.cls);
            if (free > 0 && s.level > 0) {
                g.freeKey = f.name;
                g.freeUses = free;
            }
            out.put(n, g);
        }
    }
    return out;
}

// ===============================================================
// Feats, packages, multiclassing, proficiencies
// ===============================================================
// 0 = nothing, 1 = ASI / feat, 2 = Epic Boon at this class level. Older homebrew classes without ASI abilities use
// the standard 4 / 8 / 12 / 16 and an Epic Boon at 19.
static int featAt(String cls, int clsLevel) {
    boolean anyAsi = false;
    int result = 0;
    for (ClassFeatures.Feature f : ClassFeatures.ofClass(cls)) {
        if (!f.isKind(ClassFeatures.K_ASI)) continue;
        anyAsi = true;
        if (f.level == clsLevel) result = Math.max(result, f.epic ? 2 : 1);
    }
    if (anyAsi) return result;
    if (clsLevel == 19) return 2;
    return clsLevel == 4 || clsLevel == 8 || clsLevel == 12 || clsLevel == 16 ? 1 : 0;
}

static List<Integer> featLevels(String cls) {
    List<Integer> out = new ArrayList<>();
    for (int lv = 1; lv <= 20; lv++) if (featAt(cls, lv) > 0) out.add(lv);
    return out;
}

// Starting equipment packages: [{name, items[], gold}]
static List<Map<String, Object>> packages(String cls) {
    List<Map<String, Object>> out = new ArrayList<>();
    Map<String, Object> a = get(cls);
    if (a == null) return out;
    for (Object o : listOf(a.get("packages"))) if (o instanceof Map) out.add(castMap(o));
    return out;
}

static Map<String, Object> pkg(String cls, String name) {
    for (Map<String, Object> p : packages(cls)) if (CustomAssets.str(p, "name").equalsIgnoreCase(name)) return p;
    return null;
}

// What a package gives, with packs (Explorer's Pack...) opened into their contents
static List<String> packageItems(Map<String, Object> pkg) {
    List<String> out = new ArrayList<>();
    if (pkg == null) return out;
    for (String it : CustomAssets.list(pkg, "items")) {
        String base = GameData.stripEquipmentCount(it);
        List<String> contents = GameData.packContents(base);
        int n = App.itemCount(it);
        if (contents == null) out.add(it);
        else for (int i = 0; i < Math.max(1, n); i++) out.addAll(contents);
    }
    return App.mergeItems(out);
}

// GP value of an equipment entry ("Dagger (2)" = 2 × 2 GP); -1 if the price is unknown
static double itemValueGp(String entry) {
    String base = GameData.stripEquipmentCount(entry);
    int n = Math.max(1, App.itemCount(entry));
    double unit = GameData.costGp(base);
    return unit < 0 ? -1 : unit * n;
}

static double packageValueGp(Map<String, Object> pkg) {
    double total = CustomAssets.intVal(pkg, "gold", 0);
    for (String it : CustomAssets.list(pkg, "items")) total += Math.max(0, itemValueGp(it));
    return total;
}

static String gpText(double gp) {
    if (Math.abs(gp - Math.rint(gp)) < 0.005) return (long) Math.rint(gp) + " GP";
    return String.format(Locale.ROOT, "%.2f GP", gp).replace(".00 GP", " GP");
}

static String packageText(Map<String, Object> pkg) {
    List<String> items = CustomAssets.list(pkg, "items");
    int gold = CustomAssets.intVal(pkg, "gold", 0);
    StringBuilder sb = new StringBuilder();
    for (String it : items) {
        sb.append("• ").append(it);
        List<String> contents = GameData.packContents(GameData.stripEquipmentCount(it));
        if (contents != null) sb.append(" (").append(String.join(", ", contents)).append(")");
        sb.append("\n");
    }
    if (gold > 0) sb.append(items.isEmpty() ? "" : "\nPlus ").append(gold).append(" GP\n");
    if (items.isEmpty() && gold == 0) sb.append("Nothing.\n");
    sb.append("\nWorth about ").append(gpText(packageValueGp(pkg))).append(" in all.");
    return sb.toString().trim();
}

// Can a character with these ability scores multiclass into the class? (true when it sets no requirement)
static boolean meetsMulticlass(String cls, Map<String, Integer> stats) {
    Map<String, Object> a = get(cls);
    Map<?, ?> mc = a != null && a.get("multiclass") instanceof Map ? (Map<?, ?>) a.get("multiclass") : null;
    if (mc == null) return true;
    List<String> abs = CustomAssets.list(mc, "abilities");
    if (abs.isEmpty()) return true;
    int min = CustomAssets.intVal(mc, "min", 13);
    boolean any = "Any".equals(CustomAssets.str(mc, "mode"));
    for (String ab : abs) {
        boolean ok = stats.getOrDefault(ab, 10) >= min;
        if (any && ok) return true;
        if (!any && !ok) return false;
    }
    return !any;
}

static String multiclassText(String cls) {
    Map<String, Object> a = get(cls);
    Map<?, ?> mc = a != null && a.get("multiclass") instanceof Map ? (Map<?, ?>) a.get("multiclass") : null;
    if (mc == null || CustomAssets.list(mc, "abilities").isEmpty()) return "No requirement";
    int min = CustomAssets.intVal(mc, "min", 13);
    List<String> abs = CustomAssets.list(mc, "abilities");
    return String.join("Any".equals(CustomAssets.str(mc, "mode")) ? " or " : " and ", abs) + " " + min + "+";
}

// Is a weapon covered by one of a class's weapon proficiency entries (groups or weapon names)?
static boolean weaponCovered(List<String> profs, WeaponEntry w) {
    if (w == null) return false;
    for (String p : profs) {
        switch (p) {
            case "Simple": if (w.simple) return true; break;
            case "Martial": if (!w.simple) return true; break;
            case "Simple Melee": if (w.simple && w.melee) return true; break;
            case "Simple Ranged": if (w.simple && !w.melee) return true; break;
            case "Martial Melee": if (!w.simple && w.melee) return true; break;
            case "Martial Ranged": if (!w.simple && !w.melee) return true; break;
            case "Martial (Finesse or Light)": if (!w.simple && (w.finesse() || w.light())) return true; break;
            case "Martial (Light)": if (!w.simple && w.light()) return true; break;
            case "Martial (Finesse)": if (!w.simple && w.finesse()) return true; break;
            default: if (p.equalsIgnoreCase(w.name)) return true;
        }
    }
    return false;
}

static boolean masteryFits(String cls, WeaponEntry w) {
    Map<String, Object> a = get(cls);
    String f = a == null ? M_ANY : CustomAssets.str(a, "masteryWeapons");
    if (M_MELEE.equals(f)) return w.melee;
    if (M_FINESSE.equals(f)) return w.finesse() || w.light();
    return true;
}

static String masteryFilterText(String cls) {
    Map<String, Object> a = get(cls);
    String f = a == null ? "" : CustomAssets.str(a, "masteryWeapons");
    return " (" + (f.isEmpty() ? M_ANY : f) + ")";
}

// Saving throw proficiencies: the primary class's, plus any feature's (Slippery Mind, Disciplined Survivor)
static Set<String> saveProficiencies(Map<?, ?> rec) {
    Set<String> out = new LinkedHashSet<>();
    String[] base = GameData.CLASS_SAVING_THROWS.get(CharacterStorage.recStr(rec, "characterClass"));
    if (base != null) out.addAll(Arrays.asList(base));
    out.addAll(ClassFeatures.savingThrowSources(rec).keySet());
    return out;
}

// ===============================================================
// Templates and older homebrew classes
// ===============================================================
static Map<String, Object> feature(int level, String kind, String name, String desc) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("level", level);
    if (!ClassFeatures.K_FEATURE.equals(kind)) m.put("kind", kind);
    m.put("name", name);
    m.put("description", desc);
    m.put("activation", ClassFeatures.PASSIVE);
    return m;
}

static List<Object> ints(int[] t) {
    List<Object> l = new ArrayList<>();
    for (int i = 0; i < 20; i++) l.add(t != null && i < t.length ? t[i] : 0);
    return l;
}

// Magic defaults for a template (spellcasting on for casters, off for martial classes; it can be switched either way)
static void applyMagicTemplate(Map<String, Object> a, String template) {
    boolean full = T_FULL.equals(template), half = T_HALF.equals(template);
    a.put("spellcaster", full || half);
    a.put("casterType", SpellData.PREPARED);
    if (CustomAssets.str(a, "spellcastingAbility").isEmpty()) a.put("spellcastingAbility", "INT");
    a.put("slotProgression", full ? P_FULL : P_HALF);
    a.put("cantripTable", ints(full ? FULL_CANTRIPS : NONE));
    a.put("preparedTable", ints(full ? FULL_PREPARED : half ? HALF_PREPARED : NONE));
    a.put("spellbookStart", 6);
    a.put("spellbookPerLevel", 2);
}

// A new homebrew class built from a template, with the usual skeleton of abilities to edit
static Map<String, Object> newClass(String template) {
    Map<String, Object> a = CustomAssets.newAsset(CustomAssets.CLASSES);
    a.put("template", template);
    boolean caster = !T_MARTIAL.equals(template);
    a.put("hitDie", T_FULL.equals(template) ? "d6" : T_HALF.equals(template) ? "d10" : "d10");
    a.put("weaponMasteries", caster ? 0 : 2);
    a.put("masteryWeapons", M_ANY);
    a.put("skillChoiceCount", 2);
    Map<String, Object> mc = new LinkedHashMap<>();
    mc.put("abilities", new ArrayList<>());
    mc.put("mode", "All");
    mc.put("min", 13);
    a.put("multiclass", mc);
    List<Object> pk = new ArrayList<>();
    Map<String, Object> pa = new LinkedHashMap<>();
    pa.put("name", "A");
    pa.put("items", new ArrayList<>());
    pa.put("gold", 10);
    Map<String, Object> pb = new LinkedHashMap<>();
    pb.put("name", "B");
    pb.put("items", new ArrayList<>());
    pb.put("gold", 75);
    pk.add(pa);
    pk.add(pb);
    a.put("packages", pk);
    a.put("savingThrows", new ArrayList<>());
    a.put("armorTraining", new ArrayList<Object>(caster ? Collections.singletonList("Light") : Arrays.asList("Light", "Medium", "Shields")));
    a.put("weaponProficiencies", new ArrayList<Object>(caster ? Collections.singletonList("Simple") : Arrays.asList("Simple", "Martial")));
    a.put("toolChoices", new ArrayList<>());
    applyMagicTemplate(a, template);
    List<Object> fs = new ArrayList<>();
    if (caster) {
        fs.add(feature(1, ClassFeatures.K_FEATURE, "Spellcasting", "You cast spells from your class's spell list. Your spells, slots and save DC are on the Spells tab."));
        Map<String, Object> list = new LinkedHashMap<>();
        list.put("level", 1);
        list.put("name", "Spell List");
        list.put("description", "The spells you can choose from.");
        list.put("list", "");
        list.put("listMode", ClassFeatures.L_CHOOSE);
        List<Object> lists = new ArrayList<>();
        lists.add(list);
        a.put("spellLists", lists);
    } else {
        Map<String, Object> wm = feature(1, ClassFeatures.K_FEATURE, "Weapon Mastery", "You can use the mastery properties of two kinds of weapons you're proficient with. Pick them on the sheet's Weapon Mastery card.");
        fs.add(wm);
    }
    fs.add(feature(3, ClassFeatures.K_SUBCLASS, "Subclass", "You choose a subclass. Its features are gained at the levels it lists."));
    for (int lv : new int[]{4, 8, 12, 16}) fs.add(feature(lv, ClassFeatures.K_ASI, "Ability Score Improvement", "Increase one ability score by 2 or two scores by 1 (max 20), or take a feat you qualify for."));
    Map<String, Object> epic = feature(19, ClassFeatures.K_ASI, "Epic Boon", "You gain an Epic Boon feat or another feat of your choice.");
    epic.put("epic", true);
    fs.add(epic);
    a.put("features", fs);
    a.put("subclasses", new ArrayList<>());
    return a;
}

// Moves a class's (and its subclasses') abilities saved in the older parts format to the feature schema; true if any moved
static boolean upgradeFeatures(Map<String, Object> a) {
    boolean changed = false;
    List<Object> out = new ArrayList<>();
    for (Object o : listOf(a.get("features"))) {
        if (o instanceof Map && !FeatureSchema.isV2((Map<?, ?>) o)) {
            String kd = CustomAssets.str((Map<?, ?>) o, "kind");
            if (kd.isEmpty() || ClassFeatures.K_FEATURE.equals(kd)) {
                out.add(FeatureSchema.upgrade((Map<?, ?>) o));
                changed = true;
                continue;
            }
        }
        out.add(o);
    }
    if (changed) a.put("features", out);
    for (Object s : listOf(a.get("subclasses"))) if (s instanceof Map && upgradeFeatures(castMap(s))) changed = true;
    return changed;
}

// Updates a homebrew class saved before the class editor (single "Package A", "spellcasting" text, borrowed spell list)
static boolean migrate(Map<String, Object> a) {
    if (a.containsKey("spellcaster")) return false;
    String old = CustomAssets.str(a, "spellcasting");
    boolean caster = !old.isEmpty() && !"None".equals(old);
    a.put("template", "Full".equals(old) || "Pact".equals(old) ? T_FULL : "Half".equals(old) ? T_HALF : T_MARTIAL);
    applyMagicTemplate(a, CustomAssets.str(a, "template"));
    a.put("spellcaster", caster);
    if ("Pact".equals(old)) {
        a.put("slotProgression", P_PACT);
        a.put("cantripTable", ints(new int[]{2, 2, 2, 3, 3, 3, 3, 3, 3, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4}));
        a.put("preparedTable", ints(new int[]{2, 3, 4, 5, 6, 7, 8, 9, 10, 10, 11, 11, 12, 12, 13, 13, 14, 14, 15, 15}));
    } else if ("Half".equals(old)) {
        a.put("cantripTable", ints(NONE));
    }
    a.remove("spellcasting");
    List<Object> pk = new ArrayList<>();
    Map<String, Object> pa = new LinkedHashMap<>();
    pa.put("name", "A");
    pa.put("items", new ArrayList<Object>(CustomAssets.list(a, "startingEquipment")));
    pa.put("gold", CustomAssets.intVal(a, "startingGold", 0));
    Map<String, Object> pb = new LinkedHashMap<>();
    pb.put("name", "B");
    pb.put("items", new ArrayList<>());
    pb.put("gold", CustomAssets.intVal(a, "packageBGold", 0));
    pk.add(pa);
    pk.add(pb);
    a.put("packages", pk);
    a.remove("startingEquipment");
    a.remove("startingGold");
    a.remove("packageBGold");
    String from = CustomAssets.str(a, "spellListFrom");
    if (caster) {
        List<Object> fs = new ArrayList<>(listOf(a.get("features")));
        Map<String, Object> list = feature(1, ClassFeatures.K_LIST, "Spell List", "The spells you can choose from.");
        list.put("list", from.isEmpty() || CustomAssets.OWN_SPELL_LIST.equals(from) ? "" : from + " Spell List");
        list.put("listMode", ClassFeatures.L_CHOOSE);
        fs.add(0, list);
        a.put("features", fs);
    }
    if (!(a.get("subclasses") instanceof List)) a.put("subclasses", new ArrayList<>());
    return true;
}

// ===============================================================
// Runtime tables
// ===============================================================
static int[] table(Map<?, ?> a, String key, int[] def) {
    Object v = a.get(key);
    if (!(v instanceof List) || ((List<?>) v).isEmpty()) return def;
    int[] out = new int[20];
    List<?> l = (List<?>) v;
    for (int i = 0; i < 20; i++) out[i] = i < l.size() && l.get(i) instanceof Number ? ((Number) l.get(i)).intValue() : (i > 0 ? out[i - 1] : 0);
    return out;
}

static String progressionType(String p) {
    switch (p) {
        case P_HALF: return SpellData.HALF;
        case P_THIRD: return SpellData.THIRD;
        case P_PACT: return SpellData.PACT;
        case P_CUSTOM: return SpellData.CUSTOM;
        case P_NONE: return SpellData.NONE;
        default: return SpellData.FULL;
    }
}

// slotTable: 20 rows of 9 slot counts (missing rows repeat the one above)
static int[][] slotTable(Map<?, ?> a) {
    Object v = a.get("slotTable");
    if (!(v instanceof List) || ((List<?>) v).isEmpty()) return null;
    List<?> rows = (List<?>) v;
    int[][] out = new int[20][9];
    for (int i = 0; i < 20; i++) {
        Object r = i < rows.size() ? rows.get(i) : null;
        for (int j = 0; j < 9; j++) {
            if (r instanceof List && j < ((List<?>) r).size() && ((List<?>) r).get(j) instanceof Number) out[i][j] = Math.max(0, ((Number) ((List<?>) r).get(j)).intValue());
            else if (!(r instanceof List) && i > 0) out[i][j] = out[i - 1][j];
        }
    }
    return out;
}

// The standard slot table of a progression for one class of that type (Custom tables start from these)
static int[][] standardSlots(String progression) {
    int[][] out = new int[20][9];
    for (int lv = 1; lv <= 20; lv++) {
        int cl = P_HALF.equals(progression) ? (lv + 1) / 2 : P_THIRD.equals(progression) ? (lv >= 3 ? (lv + 2) / 3 : 0) : lv;
        if (P_HALF.equals(progression) && lv < 2) cl = 1;
        if (cl < 1) continue;
        int[] row = SpellData.FULL_CASTER_SLOTS[Math.min(19, cl - 1)];
        System.arraycopy(row, 0, out[lv - 1], 0, row.length);
    }
    return out;
}

static List<Object> slotRows(int[][] t) {
    List<Object> rows = new ArrayList<>();
    for (int[] r : t) rows.add(ints9(r));
    return rows;
}

private static List<Object> ints9(int[] r) {
    List<Object> l = new ArrayList<>();
    for (int j = 0; j < 9; j++) l.add(j < r.length ? r[j] : 0);
    return l;
}

// Default Pact Magic table (2024 Warlock): {slot counts, slot levels}
static int[][] standardPact() {
    int[][] out = new int[2][20];
    for (int lv = 1; lv <= 20; lv++) {
        out[0][lv - 1] = SpellData.pactSlotCount(lv);
        out[1][lv - 1] = SpellData.pactSlotLevel(lv);
    }
    return out;
}

static final int[] ONES = {1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1};

// Registers one caster (a class, or "Class:Subclass") from the spellcasting fields of a class / subclass asset
static void registerCaster(String key, Map<String, Object> a) {
    if (!CustomAssets.bool(a, "spellcaster")) return;
    String ab = CustomAssets.str(a, "spellcastingAbility");
    String style = CustomAssets.str(a, "casterType");
    String prog = CustomAssets.str(a, "slotProgression");
    SpellData.caster(key, ab.isEmpty() ? "INT" : ab, progressionType(prog),
            Arrays.asList(CASTER_TYPES).contains(style) ? style : SpellData.PREPARED,
            table(a, "cantripTable", NONE), table(a, "preparedTable", HALF_PREPARED),
            CustomAssets.intVal(a, "spellbookStart", 6), CustomAssets.intVal(a, "spellbookPerLevel", 2));
    SpellData.Rules r = new SpellData.Rules();
    if (P_CUSTOM.equals(prog)) {
        r.slots = slotTable(a);
        if (r.slots == null) r.slots = standardSlots(P_FULL);
        String mc = CustomAssets.str(a, "multiclassSlots");
        r.multiclass = progressionType(mc.isEmpty() ? P_FULL : mc);
    }
    if (P_PACT.equals(prog) && a.get("pactSlotTable") instanceof List && !((List<?>) a.get("pactSlotTable")).isEmpty()) {
        int[][] def = standardPact();
        r.pactSlots = table(a, "pactSlotTable", def[0]);
        r.pactLevels = table(a, "pactLevelTable", def[1]);
    }
    r.cantripSwaps = table(a, "cantripSwapTable", null);
    r.spellSwaps = table(a, "spellSwapTable", null);
    String rs = CustomAssets.str(a, "restSwap");
    r.restSwap = Arrays.asList(SpellData.REST_SWAPS).contains(rs) ? rs : defaultRestSwap(SpellData.CASTER_STYLE.get(key));
    String rit = CustomAssets.str(a, "ritualCasting");
    r.ritual = Arrays.asList(SpellData.RITUALS).contains(rit) ? rit : SpellData.RITUAL_NONE;
    String foc = CustomAssets.str(a, "spellcastingFocus");
    r.focus = foc.isEmpty() ? "None" : foc;
    SpellData.RULES.put(key, r);
}

static String defaultRestSwap(String casterType) {
    return SpellData.LEARNED.equals(casterType) ? SpellData.SWAP_NONE : SpellData.SWAP_ANY;
}

static void unregisterCaster(String key) {
    SpellData.CASTING_ABILITY.remove(key);
    SpellData.CASTER_TYPE.remove(key);
    SpellData.CASTER_STYLE.remove(key);
    SpellData.CANTRIPS_BY_LEVEL.remove(key);
    SpellData.PREPARED_BY_LEVEL.remove(key);
    SpellData.SPELLBOOK_SIZE.remove(key);
    SpellData.RULES.remove(key);
}

// Moves Magic List Unlock abilities out of "features" into the "spellLists" table (class and subclasses); true if any moved.
// The editor does this on open so spell lists are edited in one place (the Magic tab / a subclass's Spellcasting section).
static boolean moveListAbilities(Map<String, Object> a) {
    boolean changed = false;
    List<Object> keep = new ArrayList<>(), lists = new ArrayList<>(listOf(a.get("spellLists")));
    for (Object o : listOf(a.get("features"))) {
        if (o instanceof Map && ClassFeatures.K_LIST.equals(CustomAssets.str((Map<?, ?>) o, "kind"))) {
            Map<String, Object> m = new LinkedHashMap<>(castMap(o));
            m.remove("kind");
            m.remove("activation");
            lists.add(m);
            changed = true;
        } else keep.add(o);
    }
    if (changed) {
        a.put("features", keep);
        lists.sort(Comparator.comparingInt(o -> o instanceof Map ? CustomAssets.intVal((Map<?, ?>) o, "level", 1) : 1));
        a.put("spellLists", lists);
    }
    for (Object sub : listOf(a.get("subclasses"))) if (sub instanceof Map && moveListAbilities(castMap(sub))) changed = true;
    return changed;
}

static String infoText(Map<String, Object> a) {
    StringBuilder sb = new StringBuilder(CustomAssets.str(a, "description"));
    List<String> facts = new ArrayList<>();
    List<String> prim = CustomAssets.list(a, "primaryAbilities");
    if (!prim.isEmpty()) facts.add("Primary abilities: " + String.join(", ", prim));
    List<String> saves = CustomAssets.list(a, "savingThrows");
    if (!saves.isEmpty()) facts.add("Saving throws: " + String.join(", ", saves));
    if (CustomAssets.bool(a, "spellcaster")) {
        facts.add("Spellcasting: " + CustomAssets.str(a, "slotProgression") + " (" + CustomAssets.str(a, "casterType") + ", "
                + CustomAssets.str(a, "spellcastingAbility") + ")");
        String foc = CustomAssets.str(a, "spellcastingFocus");
        if (!foc.isEmpty() && !"None".equals(foc)) facts.add("Spellcasting focus: " + foc);
        String rit = CustomAssets.str(a, "ritualCasting");
        if (!rit.isEmpty() && !SpellData.RITUAL_NONE.equals(rit)) facts.add("Ritual casting: " + rit);
    }
    if (sb.length() > 0 && !facts.isEmpty()) sb.append("\n\n");
    sb.append(String.join("\n", facts));
    return sb.toString();
}

// Rebuilds the class rules tables from every effective class (called by CustomAssets.applyToRuntime after it restores
// the empty built-in tables)
static void apply() {
    ClassFeatures.clearCache();
    Map<String, String[]> info = new LinkedHashMap<>();
    for (String name : names()) {
        Map<String, Object> a = get(name);
        if (a == null) continue;
        info.put(name, new String[]{hitDie(name), infoText(a)});
        GameData.CLASS_SAVING_THROWS.put(name, CustomAssets.list(a, "savingThrows").toArray(new String[0]));
        registerCaster(name, a);
        for (Map<String, Object> s : subclasses(name)) registerCaster(name + ":" + CustomAssets.str(s, "name"), s);
        if (CustomAssets.bool(a, "spellcaster")) {
            Map<String, Integer> one = new LinkedHashMap<>();
            one.put(name, 1);
            GameData.SPELL_SLOTS_LEVEL1.put(name, P_PACT.equals(CustomAssets.str(a, "slotProgression")) ? SpellData.pactSlots(one)[0]
                    : SpellData.spellSlots(one)[0]);
            if (GameData.SPELL_SLOTS_LEVEL1.get(name) == 0) GameData.SPELL_SLOTS_LEVEL1.remove(name);
        }
    }
    CustomAssets.insertClasses(info);
}

// Level-1 choices for the creation wizard: skills, tool picks, level-1 choice abilities, cantrips and spells
static void applyDecisions() {
    for (String name : names()) {
        Map<String, Object> a = get(name);
        if (a == null) continue;
        List<DecisionItem> items = new ArrayList<>();
        List<String> skillOpts = CustomAssets.list(a, "skillChoices");
        int n = Math.min(CustomAssets.intVal(a, "skillChoiceCount", 2), skillOpts.size());
        if (n > 0) items.add(GameData.skills("Which skills? (" + n + ")", n, skillOpts.toArray(new String[0])));
        for (Object o : listOf(a.get("toolChoices"))) {
            if (!(o instanceof Map)) continue;
            int c = Math.max(1, CustomAssets.intVal((Map<?, ?>) o, "count", 1));
            String from = CustomAssets.str((Map<?, ?>) o, "from");
            List<String> opts = GameData.toolGroup(from);
            if (!opts.isEmpty()) items.add(GameData.choice(from + "? (" + c + ")", Math.min(c, opts.size()), opts.toArray(new String[0])));
        }
        // level-1 abilities whose options are fixed (Fighting Style, Divine Order, Eldritch Invocations...)
        for (ClassFeatures.Feature f : ClassFeatures.ofClass(name)) {
            if (f.level != 1 || ClassFeatures.C_NONE.equals(f.choiceKind)) continue;
            List<String> opts;
            if (ClassFeatures.C_OPTIONS.equals(f.choiceKind)) {
                opts = new ArrayList<>();
                for (ClassFeatures.Feature it : ClassFeatures.optionItems(f)) opts.add(it.name);
            } else if (ClassFeatures.C_STYLE.equals(f.choiceKind) || ClassFeatures.C_INVOCATION.equals(f.choiceKind)) {
                opts = f.choiceOptions.isEmpty() ? ClassFeatures.allOptionsFor(f.choiceKind) : f.choiceOptions;
            } else {
                continue; // Expertise, languages, skills and forms are picked on the sheet
            }
            int c = f.choiceCount == null ? 1 : Math.max(1, f.choiceCount.eval(null, 1));
            if (!opts.isEmpty()) items.add(GameData.choice(f.name + "?", Math.min(c, opts.size()), opts.toArray(new String[0])));
        }
        if (SpellData.isCaster(name)) {
            int c = Math.min(SpellData.cantripsKnown(name, 1), spellPool(null, name, 1, 0, 0).size());
            if (c > 0) items.add(GameData.cantrips("Cantrips? (" + c + ")", c));
            int lv1 = spellPool(null, name, 1, 1, 1).size();
            if (SpellData.isPreparedFromBook(name)) {
                int book = Math.min(SpellData.spellbookStart(name), lv1);
                if (book > 0) items.add(GameData.spellsLevel1("Spells known? (" + book + ")", book));
            }
            int p = Math.min(SpellData.preparedCount(name, 1), lv1);
            if (p > 0) items.add(GameData.spellsLevel1("Prepared spells? (" + p + ")", p));
        }
        GameData.CLASS_DECISIONS.put(name, items);
    }
}
}
