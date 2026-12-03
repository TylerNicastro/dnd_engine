import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.util.*;
import java.util.List;

// A class's full page in the Asset Library (official or homebrew): the same tabs as the editor (Base, Proficiencies,
// Magic, Levels, Subclasses), read-only, scrollable, with every value clickable for what it is and where it comes from.
// Official classes can be duplicated into homebrew; homebrew ones can also be edited and deleted.
class ClassView {

static final class Actions {
    Runnable back, edit, duplicate, tags, delete;
}


// `focusSubclass`: open on the Subclasses tab, scrolled to that subclass (or null)
static JComponent build(Map<String, Object> a, Actions act, String focusSubclass) {
    boolean official = ClassData.isOfficial(a);
    String name = CustomAssets.str(a, "name");
    JPanel page = new JPanel(new BorderLayout());
    page.setBackground(App.SHEET_BG);

    // ---- header ----
    JPanel head = new JPanel(new BorderLayout(12, 4));
    head.setBackground(App.SHEET_BG);
    head.setBorder(new EmptyBorder(12, 24, 6, 24));
    JButton back = App.overlayButton("← Asset Library", false);
    back.addActionListener(e -> act.back.run());
    JLabel title = new JLabel(name);
    title.setForeground(App.GOLD);
    title.setFont(new Font("Serif", Font.BOLD, 30));
    JPanel titleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
    titleRow.setOpaque(false);
    titleRow.add(back);
    titleRow.add(title);
    List<String> tags = official ? Tags.tagsOfBuiltin(CustomAssets.CLASSES, name) : Tags.tagsOfAsset(CustomAssets.CLASSES, a);
    for (String t : tags) titleRow.add(AssetLibraryPanel.tagBadge(t));
    JLabel sum = new JLabel(CustomAssets.classSummary(a));
    sum.setForeground(App.TEXT_MUTED);
    sum.setFont(new Font("SansSerif", Font.ITALIC, 13));
    sum.setBorder(new EmptyBorder(2, 4, 0, 0));
    JPanel left = new JPanel(new BorderLayout());
    left.setOpaque(false);
    left.add(titleRow, BorderLayout.NORTH);
    left.add(sum, BorderLayout.CENTER);
    head.add(left, BorderLayout.CENTER);
    JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
    btns.setOpaque(false);
    JButton tagsBtn = App.overlayButton("Edit Tags", false);
    tagsBtn.addActionListener(e -> act.tags.run());
    btns.add(tagsBtn);
    JButton dup = App.overlayButton(official ? "Duplicate to Homebrew" : "Duplicate", !official);
    dup.setToolTipText(official ? "Make an editable homebrew copy of this class (with its subclasses)" : "Copy this class");
    dup.addActionListener(e -> act.duplicate.run());
    btns.add(dup);
    if (!official) {
        JButton del = App.overlayButton("Delete", false);
        del.setForeground(App.ACCENT_HOVER);
        del.addActionListener(e -> act.delete.run());
        JButton edit = App.overlayButton("Edit", true);
        edit.addActionListener(e -> act.edit.run());
        btns.add(del);
        btns.add(edit);
    }
    head.add(btns, BorderLayout.EAST);

    // ---- tabs ----
    CardLayout cl = new CardLayout();
    JPanel cards = new JPanel(cl);
    cards.setBackground(App.SHEET_BG);
    Map<String, JButton> tabBtns = new LinkedHashMap<>();
    Set<String> built = new HashSet<>();
    JPanel tabRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
    tabRow.setOpaque(false);
    List<String> tabNames = new ArrayList<>(Arrays.asList(ClassEditor.TAB_BASE, ClassEditor.TAB_PROF, ClassEditor.TAB_MAGIC, ClassEditor.TAB_RES, ClassEditor.TAB_LEVELS));
    if (!ClassData.listOf(a.get("subclasses")).isEmpty() || hasSubclassChoice(a)) tabNames.add(ClassEditor.TAB_SUBS);
    Runnable[] show = new Runnable[1];
    String[] current = {focusSubclass != null ? ClassEditor.TAB_SUBS : ClassEditor.TAB_BASE};
    show[0] = () -> {
        String t = current[0];
        if (!built.contains(t)) {
            built.add(t);
            JComponent c;
            switch (t) {
                case ClassEditor.TAB_PROF: c = proficiencies(a); break;
                case ClassEditor.TAB_MAGIC: c = magic(a); break;
                case ClassEditor.TAB_RES: c = resources(a); break;
                case ClassEditor.TAB_LEVELS: c = levels(a); break;
                case ClassEditor.TAB_SUBS: c = subclasses(a, focusSubclass); break;
                default: c = base(a);
            }
            cards.add(scroll(c), t);
        }
        cl.show(cards, t);
        for (Map.Entry<String, JButton> en : tabBtns.entrySet()) {
            boolean on = en.getKey().equals(t);
            en.getValue().setBackground(on ? App.SHEET_CARD : App.SHEET_BG);
            en.getValue().setForeground(on ? App.GOLD : App.TEXT_MUTED);
            en.getValue().setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 3, 0, on ? App.GOLD : App.SHEET_BG),
                    new EmptyBorder(8, 16, 6, 16)));
        }
    };
    for (String t : tabNames) {
        JButton b = new JButton(t);
        b.setFocusPainted(false);
        b.setFont(new Font("SansSerif", Font.BOLD, 14));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setContentAreaFilled(false);
        b.setOpaque(true);
        b.addActionListener(e -> {
            current[0] = t;
            show[0].run();
        });
        tabBtns.put(t, b);
        tabRow.add(b);
    }
    JPanel tabWrap = new JPanel(new BorderLayout());
    tabWrap.setBackground(App.SHEET_BG);
    tabWrap.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, App.SHEET_BORDER), new EmptyBorder(0, 20, 0, 20)));
    tabWrap.add(tabRow, BorderLayout.WEST);
    JPanel north = new JPanel(new BorderLayout());
    north.setBackground(App.SHEET_BG);
    north.add(head, BorderLayout.NORTH);
    north.add(tabWrap, BorderLayout.SOUTH);
    page.add(north, BorderLayout.NORTH);
    page.add(cards, BorderLayout.CENTER);
    show[0].run();
    return page;
}

private static boolean hasSubclassChoice(Map<String, Object> a) {
    for (ClassFeatures.Feature f : ClassFeatures.fromAsset(a)) if (f.isKind(ClassFeatures.K_SUBCLASS)) return true;
    return false;
}

// ===============================================================
// Base
// ===============================================================
private static JComponent base(Map<String, Object> a) {
    JPanel p = ClassEditor.column();
    String name = CustomAssets.str(a, "name");
    if (!CustomAssets.str(a, "description").isEmpty()) {
        JEditorPane d = App.conditionLinkedText(CustomAssets.str(a, "description"), 700, 14, App.TEXT_LIGHT, null);
        d.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(d);
    }
    p.add(ClassEditor.section("At a glance"));
    JPanel grid = new JPanel(new GridLayout(0, 2, 8, 8));
    grid.setOpaque(false);
    grid.setAlignmentX(Component.LEFT_ALIGNMENT);
    String template = CustomAssets.str(a, "template");
    grid.add(tile(template.isEmpty() ? "—" : template, "TEMPLATE", () -> App.showInfoOverlay(grid, template, name,
            "The template this class was built from. It set the starting Magic settings and the skeleton of abilities.", null)));
    String hd = CustomAssets.str(a, "hitDie").isEmpty() ? "d8" : CustomAssets.str(a, "hitDie");
    int die = 8;
    try { die = Integer.parseInt(hd.substring(1)); } catch (Exception ignored) { }
    final int dieF = die;
    grid.add(tile(hd, "HIT DIE", () -> App.showInfoOverlay(grid, "Hit Die " + hd, name,
            "At level 1 a " + name + " has " + dieF + " + Constitution modifier Hit Points. Each later level adds a roll of " + hd
                    + " + Constitution modifier (minimum 1). Hit Dice are also spent on Short Rests to heal.",
            Arrays.asList(App.row("Level 1 HP", dieF + " + CON"), App.row("Average per level", (dieF / 2 + 1) + " + CON")))));
    List<String> prim = CustomAssets.list(a, "primaryAbilities");
    grid.add(tile(prim.isEmpty() ? "—" : String.join(", ", prim), "PRIMARY ABILITIES", () -> App.showInfoOverlay(grid, "Primary Abilities", name,
            "The abilities this class relies on most. " + (prim.isEmpty() ? "" : prim.get(0) + ": " + GameData.STAT_INFO.getOrDefault(prim.get(0), "")), null)));
    int wm = CustomAssets.intVal(a, "weaponMasteries", 0);
    String filter = CustomAssets.str(a, "masteryWeapons").isEmpty() ? ClassData.M_ANY : CustomAssets.str(a, "masteryWeapons");
    grid.add(tile(wm == 0 ? "None" : wm + " weapons", "WEAPON MASTERY", () -> App.showInfoOverlay(grid, "Weapon Mastery", name,
            wm == 0 ? "This class doesn't start with Weapon Mastery." : "A " + name + " can use the mastery properties of " + wm + " kinds of weapons (" + filter
                    + ") from level 1. Weapon Mastery abilities in the Levels tab can raise it. Picks are made on the sheet's Weapon Mastery card.", null)));
    grid.add(tile(ClassData.multiclassText(name.isEmpty() ? "" : name), "MULTICLASS REQUIREMENT", () -> App.showInfoOverlay(grid, "Multiclassing", name,
            "To multiclass into or out of this class, a character needs these ability scores (2024 rules). Level up only offers classes whose requirements are met.", null)));
    int subs = ClassData.listOf(a.get("subclasses")).size();
    int subLv = 0;
    for (ClassFeatures.Feature f : ClassFeatures.fromAsset(a)) if (f.isKind(ClassFeatures.K_SUBCLASS)) subLv = f.level;
    final int subLvF = subLv;
    grid.add(tile(subs + (subLv > 0 ? " · at level " + subLv : ""), "SUBCLASSES", () -> App.showInfoOverlay(grid, "Subclasses", name,
            subLvF > 0 ? "Characters choose a subclass at " + name + " level " + subLvF + ". See the Subclasses tab." : "This class has no Subclass Choice.", null)));
    p.add(grid);

    p.add(ClassEditor.section("Starting equipment"));
    List<Map<String, Object>> pk = CustomAssets.entries(a, "packages");
    if (pk.isEmpty()) p.add(ClassEditor.muted("No starting equipment packages."));
    for (Map<String, Object> pkg : pk) {
        JPanel card = card();
        JLabel t = new JLabel("Package " + CustomAssets.str(pkg, "name") + "  ·  worth " + ClassData.gpText(ClassData.packageValueGp(pkg)));
        t.setForeground(App.GOLD);
        t.setFont(new Font("Serif", Font.BOLD, 16));
        card.add(t);
        JPanel items = new JPanel(new AssetLibraryPanel.WrapLayout(FlowLayout.LEFT, 4, 4));
        items.setOpaque(false);
        items.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (String it : CustomAssets.list(pkg, "items")) {
            String base = GameData.stripEquipmentCount(it);
            items.add(chip(it, () -> ClassEditor.showItemInfo(items, base)));
        }
        int gold = CustomAssets.intVal(pkg, "gold", 0);
        if (gold > 0) items.add(chip(gold + " GP", () -> App.showInfoOverlay(items, gold + " GP", "Package " + CustomAssets.str(pkg, "name"),
                "Gold pieces the character starts with if they take this package.", null)));
        card.add(items);
        p.add(card);
        p.add(Box.createRigidArea(new Dimension(0, 8)));
    }
    return p;
}

// ===============================================================
// Proficiencies
// ===============================================================
private static JComponent proficiencies(Map<String, Object> a) {
    JPanel p = ClassEditor.column();
    String name = CustomAssets.str(a, "name");
    p.add(ClassEditor.section("Saving throws"));
    p.add(chipRow(CustomAssets.list(a, "savingThrows"), v -> AssetLibraryPanel.openLink(p, CustomAssets.LINK_STAT, v), "None"));
    p.add(ClassEditor.section("Skills: choose " + CustomAssets.intVal(a, "skillChoiceCount", 2)));
    p.add(chipRow(CustomAssets.list(a, "skillChoices"), v -> AssetLibraryPanel.openLink(p, CustomAssets.LINK_SKILL, v), "None"));
    p.add(ClassEditor.section("Armor training"));
    p.add(chipRow(CustomAssets.list(a, "armorTraining"), v -> App.showInfoOverlay(p, v + " armor", name,
            AssetLibraryPanel.propertyInfo("armorTraining", v), null), "None"));
    p.add(ClassEditor.section("Weapon proficiencies"));
    p.add(chipRow(CustomAssets.list(a, "weaponProficiencies"), v -> {
        if (Arrays.asList(ClassData.WEAPON_GROUPS).contains(v)) {
            List<String> covered = new ArrayList<>();
            for (WeaponEntry w : WeaponData.WEAPON_DB.weapons) if (ClassData.weaponCovered(Collections.singletonList(v), w)) covered.add(w.name);
            App.showInfoOverlay(p, v + " weapons", name, "Proficiency with every weapon in this group: add your Proficiency Bonus to attack rolls with them.\n\nIncludes: "
                    + String.join(", ", covered) + ".", null);
        } else {
            ClassEditor.showItemInfo(p, v);
        }
    }, "None"));
    p.add(ClassEditor.section("Tools"));
    p.add(chipRow(CustomAssets.list(a, "toolProficiencies"), v -> ClassEditor.showItemInfo(p, v), "None"));
    for (Object o : ClassData.listOf(a.get("toolChoices"))) {
        if (!(o instanceof Map)) continue;
        int n = CustomAssets.intVal((Map<?, ?>) o, "count", 1);
        String from = CustomAssets.str((Map<?, ?>) o, "from");
        JLabel l = new JLabel("Choose " + n + " from " + from);
        l.setForeground(App.GOLD);
        l.setFont(new Font("SansSerif", Font.BOLD, 13));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        App.clickable(l, () -> App.showInfoOverlay(l, from, "Tool choice", "The player picks " + n + " in the creation wizard from: "
                + String.join(", ", GameData.toolGroup(from)) + ".", null));
        p.add(l);
    }
    return p;
}

// ===============================================================
// Magic
// ===============================================================
private static JComponent magic(Map<String, Object> a) {
    JPanel p = ClassEditor.column();
    String name = CustomAssets.str(a, "name");
    p.add(magicBlock(a, name, name));
    p.add(ClassEditor.section("Spell lists"));
    boolean any = false;
    for (ClassFeatures.Feature f : ClassFeatures.fromAsset(a)) {
        if (!f.isKind(ClassFeatures.K_LIST)) continue;
        any = true;
        p.add(listLine(p, f, name + " " + f.level));
    }
    if (!any) p.add(ClassEditor.muted("No Magic List Unlock abilities: the class uses spells tagged with its name."));
    return p;
}

// Spellcasting facts and the per-level table for a class or a subclass
private static JComponent magicBlock(Map<String, Object> src, String owner, String clsName) {
    JPanel p = ClassEditor.column();
    if (!CustomAssets.bool(src, "spellcaster")) {
        p.add(ClassEditor.muted("No spellcasting."));
        return p;
    }
    String type = CustomAssets.str(src, "casterType"), ab = CustomAssets.str(src, "spellcastingAbility"), prog = CustomAssets.str(src, "slotProgression");
    JPanel grid = new JPanel(new GridLayout(1, 3, 8, 8));
    grid.setOpaque(false);
    grid.setAlignmentX(Component.LEFT_ALIGNMENT);
    grid.add(tile(type, "CASTER TYPE", () -> App.showInfoOverlay(grid, type + " caster", owner,
            SpellData.LEARNED.equals(type) ? "Learned: the character changes spells only when gaining a level (like the Bard, Sorcerer and Warlock)."
                    : SpellData.SPELLBOOK.equals(type) ? "Spellbook: the character copies spells into a spellbook and prepares from it after a Long Rest (like the Wizard)."
                    : "Prepared: the character can change prepared spells after a Long Rest (like the Cleric and Druid).", null)));
    grid.add(tile(ab, "SPELLCASTING ABILITY", () -> AssetLibraryPanel.openLink(grid, CustomAssets.LINK_STAT, ab)));
    grid.add(tile(prog, "SLOT PROGRESSION", () -> App.showInfoOverlay(grid, prog, owner,
            ClassData.P_PACT.equals(prog) ? "Pact Magic: a few slots that are always your highest slot level and return on a Short or Long Rest."
                    : ClassData.P_THIRD.equals(prog) ? "Third caster: spell slots like a full caster of a third of your level (up to level 4 spells)."
                    : ClassData.P_HALF.equals(prog) ? "Half caster: spell slots like a full caster of half your level, rounded up (up to level 5 spells)."
                    : ClassData.P_CUSTOM.equals(prog) ? "Custom: the class's own slot table below. When multiclassing its levels count as "
                    + (CustomAssets.str(src, "multiclassSlots").isEmpty() ? ClassData.P_FULL : CustomAssets.str(src, "multiclassSlots")) + " caster levels."
                    : "Full caster: every class level counts toward spell slots (up to level 9 spells).", null)));
    p.add(grid);
    // the rest of the Magic settings
    String key = "__view__";
    ClassData.registerCaster(key, src);
    SpellData.Rules r = SpellData.rules(key);
    JPanel grid2 = new JPanel(new GridLayout(1, 3, 8, 8));
    grid2.setOpaque(false);
    grid2.setAlignmentX(Component.LEFT_ALIGNMENT);
    grid2.setBorder(new EmptyBorder(8, 0, 0, 0));
    grid2.add(tile(r.focus, "SPELLCASTING FOCUS", () -> App.showInfoOverlay(grid2, "Spellcasting Focus", owner,
            "None".equals(r.focus) ? "This class has no particular spellcasting focus: Material components need a component pouch or the items themselves."
                    : "The character can use a " + r.focus + " in place of Material components that have no cost listed.", null)));
    grid2.add(tile(r.ritual, "RITUAL CASTING", () -> App.showInfoOverlay(grid2, "Ritual Casting", owner,
            SpellData.RITUAL_NONE.equals(r.ritual) ? "This class can't cast spells as Rituals."
                    : "The character can cast a spell with the Ritual tag as a Ritual (10 minutes longer, no spell slot): " + r.ritual + ".", null)));
    String changeText = SpellData.changeRule(key, owner); // read now: the view key is unregistered below
    grid2.add(tile(r.restSwap, "LONG REST CHANGES", () -> App.showInfoOverlay(grid2, "Changing Spells", owner, changeText, null)));
    p.add(grid2);
    // per-level table: cantrips, prepared, replacements, slots
    int[] ct = ClassData.table(src, "cantripTable", ClassData.NONE), pt = ClassData.table(src, "preparedTable", ClassData.NONE);
    JPanel table = new JPanel(new GridLayout(0, 6, 2, 2));
    table.setOpaque(false);
    table.setAlignmentX(Component.LEFT_ALIGNMENT);
    table.setBorder(new EmptyBorder(10, 0, 0, 0));
    for (String h : new String[]{"LEVEL", "CANTRIPS", "PREPARED", "REPLACE (C / S)", "MAX SPELL", SpellData.isPact(key) ? "PACT SLOTS" : "SLOTS (1ST / 2ND / 3RD...)"}) table.add(header(h));
    for (int lv = 1; lv <= 20; lv++) {
        Map<String, Integer> one = new LinkedHashMap<>();
        one.put(key, lv);
        String slots;
        if (SpellData.isPact(key)) {
            int[] ps = SpellData.pactSlots(one);
            slots = ps[0] == 0 ? "—" : ps[0] + " × level " + ps[1];
        } else {
            List<String> per = new ArrayList<>();
            for (int sl : SpellData.spellSlots(one)) if (sl > 0) per.add(String.valueOf(sl));
            slots = per.isEmpty() ? "—" : String.join(" / ", per);
        }
        int max = SpellData.maxSpellLevel(key, lv);
        table.add(cell(String.valueOf(lv), lv));
        table.add(cell(String.valueOf(ct[lv - 1]), lv));
        table.add(cell(String.valueOf(pt[lv - 1]), lv));
        table.add(cell(lv == 1 ? "—" : SpellData.cantripSwaps(key, lv) + " / " + SpellData.spellSwaps(key, lv), lv));
        table.add(cell(max == 0 ? "—" : String.valueOf(max), lv));
        table.add(cell(slots, lv));
    }
    ClassData.unregisterCaster(key);
    table.setMaximumSize(new Dimension(760, table.getPreferredSize().height));
    p.add(table);
    return p;
}

private static JComponent listLine(JComponent anchor, ClassFeatures.Feature f, String source) {
    String listName = f.list.isEmpty() ? "" : f.list;
    String what = ClassFeatures.L_ARCANUM.equals(f.listMode) ? "one level " + f.spellLevel + " spell, once per Long Rest"
            : ClassFeatures.L_ALWAYS.equals(f.listMode) ? "always prepared" : "spells to choose from";
    if (f.upTo == 0) what += " (cantrips only)";
    else if (f.upTo > 0) what += " (up to level " + f.upTo + ")";
    JLabel l = new JLabel("<html><b style='color:#d4af37'>" + App.escapeHtml(listName.isEmpty() ? "Spells tagged with this class" : listName)
            + "</b> <span style='color:#aaa5a0'>· " + App.escapeHtml(what) + " · from " + App.escapeHtml(source) + " (" + App.escapeHtml(f.name) + ")</span></html>");
    l.setFont(new Font("SansSerif", Font.PLAIN, 13));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    l.setBorder(new EmptyBorder(2, 0, 2, 0));
    Map<String, Object> list = ClassData.list(listName);
    if (list != null) App.clickable(l, () -> AssetLibraryPanel.showListDetail(l, list, null));
    return l;
}

// ===============================================================
// Class Resources
// ===============================================================
private static JComponent resources(Map<String, Object> a) {
    JPanel p = ClassEditor.column();
    String name = CustomAssets.str(a, "name");
    p.add(ClassEditor.muted("<html><div style='width:600px'>Trackers this class's abilities spend. Characters see each one on the sheet "
            + "with its uses left; click a card for the details.</div></html>"));
    boolean any = false;
    for (ClassFeatures.Feature f : ClassFeatures.fromAsset(a)) {
        if (!ClassFeatures.K_RESOURCE.equals(f.kind)) continue;
        if (!any) p.add(ClassEditor.caption(name));
        any = true;
        p.add(Box.createRigidArea(new Dimension(0, 4)));
        p.add(AssetLibraryPanel.featureCard(name, f));
    }
    for (Object o : ClassData.listOf(a.get("subclasses"))) {
        if (!(o instanceof Map)) continue;
        Map<String, Object> s = ClassData.castMap(o);
        boolean head = false;
        for (ClassFeatures.Feature f : ClassFeatures.fromAsset(s)) {
            if (!ClassFeatures.K_RESOURCE.equals(f.kind)) continue;
            if (!head) p.add(ClassEditor.caption(CustomAssets.str(s, "name") + " (subclass)"));
            head = true;
            any = true;
            p.add(Box.createRigidArea(new Dimension(0, 4)));
            p.add(AssetLibraryPanel.featureCard(CustomAssets.str(s, "name"), f));
        }
    }
    if (!any) p.add(ClassEditor.muted("This class has no Class Resources."));
    return p;
}

// ===============================================================
// Levels
// ===============================================================
private static JComponent levels(Map<String, Object> a) {
    JPanel p = ClassEditor.column();
    String name = CustomAssets.str(a, "name");
    List<ClassFeatures.Feature> fs = ClassFeatures.fromAsset(a);
    for (int lv = 1; lv <= 20; lv++) {
        JPanel sec = ClassEditor.column();
        sec.setBorder(new EmptyBorder(6, 0, 6, 0));
        JLabel h = new JLabel("LEVEL " + lv + "   ·   Proficiency Bonus +" + GameData.proficiencyBonus(lv));
        h.setForeground(App.GOLD);
        h.setFont(new Font("SansSerif", Font.BOLD, 13));
        h.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, App.SHEET_BORDER), new EmptyBorder(0, 0, 4, 0)));
        h.setAlignmentX(Component.LEFT_ALIGNMENT);
        h.setMaximumSize(new Dimension(760, 30));
        sec.add(h);
        boolean any = false;
        for (ClassFeatures.Feature f : fs) {
            if (f.level != lv || ClassFeatures.K_RESOURCE.equals(f.kind)) continue;
            any = true;
            sec.add(Box.createRigidArea(new Dimension(0, 4)));
            sec.add(AssetLibraryPanel.featureCard(name, f));
        }
        if (!any) sec.add(ClassEditor.muted("—"));
        p.add(sec);
    }
    return p;
}

// ===============================================================
// Subclasses
// ===============================================================
private static JComponent subclasses(Map<String, Object> a, String focus) {
    JPanel p = ClassEditor.column();
    String name = CustomAssets.str(a, "name");
    int lv = 0;
    for (ClassFeatures.Feature f : ClassFeatures.fromAsset(a)) if (f.isKind(ClassFeatures.K_SUBCLASS)) lv = f.level;
    p.add(ClassEditor.muted(lv > 0 ? "Chosen at " + name + " level " + lv + "." : "This class has no Subclass Choice ability."));
    JComponent[] focusComp = {null};
    for (Object o : ClassData.listOf(a.get("subclasses"))) {
        if (!(o instanceof Map)) continue;
        Map<String, Object> s = ClassData.castMap(o);
        String sn = CustomAssets.str(s, "name");
        JPanel card = card();
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), BorderFactory.createMatteBorder(0, 4, 0, 0, new Color(110, 190, 120))),
                new EmptyBorder(10, 12, 10, 10)));
        JLabel t = new JLabel(sn);
        t.setForeground(App.GOLD);
        t.setFont(new Font("Serif", Font.BOLD, 20));
        card.add(t);
        if (!CustomAssets.str(s, "description").isEmpty()) {
            JEditorPane d = App.conditionLinkedText(CustomAssets.str(s, "description"), 680, 13, App.TEXT_LIGHT, null);
            d.setAlignmentX(Component.LEFT_ALIGNMENT);
            card.add(d);
        }
        if (CustomAssets.bool(s, "spellcaster")) {
            card.add(ClassEditor.caption("Spellcasting"));
            card.add(magicBlock(s, sn, name));
        }
        for (ClassFeatures.Feature f : ClassFeatures.fromAsset(s)) {
            card.add(Box.createRigidArea(new Dimension(0, 4)));
            card.add(AssetLibraryPanel.featureCard(sn, f));
        }
        p.add(Box.createRigidArea(new Dimension(0, 10)));
        p.add(card);
        if (sn.equalsIgnoreCase(focus)) focusComp[0] = card;
    }
    if (focusComp[0] != null) {
        JComponent target = focusComp[0];
        SwingUtilities.invokeLater(() -> SwingUtilities.invokeLater(() -> target.scrollRectToVisible(new Rectangle(0, 0, 10, target.getHeight()))));
    }
    return p;
}

// ===============================================================
// Helpers
// ===============================================================
private static JPanel card() {
    JPanel c = ClassEditor.column();
    c.setOpaque(true);
    c.setBackground(App.SHEET_CARD);
    c.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), BorderFactory.createMatteBorder(0, 3, 0, 0, App.GOLD)),
            new EmptyBorder(8, 12, 8, 10)));
    c.setMaximumSize(new Dimension(760, Integer.MAX_VALUE));
    return c;
}

private static JPanel tile(String value, String caption, Runnable onClick) {
    JPanel tile = new JPanel(new BorderLayout(0, 2));
    tile.setBackground(App.SHEET_ROW_ALT);
    tile.setBorder(BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), new EmptyBorder(8, 10, 6, 10)));
    JLabel v = new JLabel(value);
    v.setForeground(App.GOLD);
    v.setFont(new Font("SansSerif", Font.BOLD, 16));
    JLabel c = new JLabel(caption);
    c.setForeground(App.TEXT_MUTED);
    c.setFont(new Font("SansSerif", Font.BOLD, 10));
    tile.add(v, BorderLayout.CENTER);
    tile.add(c, BorderLayout.SOUTH);
    App.clickableCard(tile, onClick);
    return tile;
}

private static JLabel header(String s) {
    JLabel l = new JLabel(s);
    l.setForeground(App.TEXT_MUTED);
    l.setFont(new Font("SansSerif", Font.BOLD, 10));
    l.setBorder(new EmptyBorder(2, 6, 2, 6));
    return l;
}

private static JLabel cell(String s, int lv) {
    JLabel l = new JLabel(s);
    l.setOpaque(true);
    l.setBackground(lv % 2 == 0 ? App.SHEET_ROW_ALT : App.SHEET_CARD);
    l.setForeground(App.TEXT_LIGHT);
    l.setFont(new Font("SansSerif", Font.PLAIN, 12));
    l.setBorder(new EmptyBorder(2, 6, 2, 6));
    return l;
}

static JComponent chip(String text, Runnable onClick) {
    JLabel l = new JLabel(text);
    l.setForeground(App.TEXT_LIGHT);
    l.setFont(new Font("SansSerif", Font.PLAIN, 12));
    l.setOpaque(true);
    l.setBackground(App.SHEET_ROW_ALT);
    l.setBorder(BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), new EmptyBorder(3, 8, 3, 8)));
    if (onClick != null) App.clickable(l, onClick);
    return l;
}

private static JComponent chipRow(List<String> values, java.util.function.Consumer<String> onClick, String none) {
    JPanel row = new JPanel(new AssetLibraryPanel.WrapLayout(FlowLayout.LEFT, 4, 4));
    row.setOpaque(false);
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    for (String v : values) row.add(chip(v, () -> onClick.accept(v)));
    if (values.isEmpty()) row.add(ClassEditor.muted(none));
    return row;
}

private static JScrollPane scroll(JComponent content) {
    JPanel pad = new JPanel(new BorderLayout());
    pad.setBackground(App.SHEET_BG);
    pad.setBorder(new EmptyBorder(12, 24, 24, 24));
    pad.add(content, BorderLayout.NORTH);
    JPanel wrap = new JPanel(new App.MaxWidthCenterLayout(820));
    wrap.setBackground(App.SHEET_BG);
    wrap.add(pad);
    JScrollPane sp = new JScrollPane(wrap);
    App.applyDarkScrollBar(sp);
    sp.getViewport().setBackground(App.SHEET_BG);
    sp.setBorder(null);
    sp.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    sp.getVerticalScrollBar().setUnitIncrement(18);
    return sp;
}
}
