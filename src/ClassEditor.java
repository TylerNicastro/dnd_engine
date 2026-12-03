import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

// The Asset Library's class editor (CustomAssets.CLASSES; the JSON is documented in ClassData).
//  1. A new class starts by picking a template: Full Caster, Half Caster or Martial (Magic defaults and a skeleton of abilities).
//  2. Tabs: Base (name, description, hit die, Weapon Mastery, multiclass requirement, starting packages with their GP worth),
//     Proficiencies (saves, skill options, armor, weapons with tag search, tools and tool choices), Magic (spellcasting on/off,
//     Prepared / Learned / Spellbook, ability, slot progression, per-level tables), Class Resources (value / dice trackers that
//     abilities spend, FeatureRows.ResourcesUI), Levels (abilities at each level 1-20) and Subclasses (only once the Levels
//     tab has a Subclass Choice; each subclass can have its own spellcasting and resources).
// Only names and descriptions are typed; everything else is a dropdown, checklist, spinner or button. Tabs are built the
// first time they're opened, and ability cards build their controls when expanded, so even the official classes open fast.
// Everything stays inside the main window: pickers are in-window overlays (App.showSheetOverlay).
class ClassEditor {

interface Host {
    void show(JComponent editor);   // put the editor (or the template picker) on screen
    void done(String status);       // back to the list, with a status line
}

private static final Color CARD = App.SHEET_CARD, ROW = App.SHEET_ROW_ALT;
static final String TAB_BASE = "Base", TAB_PROF = "Proficiencies", TAB_MAGIC = "Magic", TAB_RES = "Class Resources", TAB_LEVELS = "Levels",
        TAB_SUBS = "Subclasses";

// ===============================================================
// Step 1: template
// ===============================================================
static void openNew(Host host) {
    JPanel page = new JPanel(new BorderLayout());
    page.setBackground(App.SHEET_BG);
    JLabel title = new JLabel("New Class: choose a template");
    title.setForeground(App.GOLD);
    title.setFont(new Font("Serif", Font.BOLD, 26));
    title.setBorder(new EmptyBorder(20, 28, 4, 28));
    JLabel sub = new JLabel("<html><div style='width:640px'>The template sets the starting Magic settings (spellcasting on or off, slot progression, "
            + "spell tables) and a skeleton of abilities (Subclass Choice at level 3, ASIs at 4 / 8 / 12 / 16, an Epic Boon at 19). You can change all of it afterwards.</div></html>");
    sub.setForeground(App.TEXT_MUTED);
    sub.setFont(new Font("SansSerif", Font.PLAIN, 14));
    sub.setBorder(new EmptyBorder(0, 28, 12, 28));
    JPanel head = new JPanel(new BorderLayout());
    head.setOpaque(false);
    head.add(title, BorderLayout.NORTH);
    head.add(sub, BorderLayout.CENTER);
    page.add(head, BorderLayout.NORTH);

    JPanel cards = new JPanel(new GridLayout(1, 3, 16, 0));
    cards.setOpaque(false);
    cards.setBorder(new EmptyBorder(10, 28, 10, 28));
    String[][] t = {
            {ClassData.T_FULL, "✦", "Spells are the heart of the class: full spell slot progression up to level 9 spells, cantrips, and a large prepared list. "
                    + "Like the Wizard, Cleric, Druid or Sorcerer."},
            {ClassData.T_HALF, "⚔✦", "A warrior who also casts: half spell slot progression up to level 5 spells, no cantrips by default. "
                    + "Like the Paladin, Ranger or Artificer."},
            {ClassData.T_MARTIAL, "⚔", "No spellcasting by default (you can still switch it on, or give a subclass its own), Weapon Mastery and martial training. "
                    + "Like the Fighter, Barbarian, Monk or Rogue."}};
    for (String[] tp : t) {
        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(CARD);
        card.setBorder(BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), new EmptyBorder(18, 18, 18, 18)));
        JLabel icon = new JLabel(tp[1]);
        icon.setForeground(App.GOLD);
        icon.setFont(new Font("SansSerif", Font.BOLD, 34));
        JLabel name = new JLabel(tp[0]);
        name.setForeground(App.GOLD);
        name.setFont(new Font("Serif", Font.BOLD, 22));
        JLabel desc = new JLabel("<html><div style='width:220px'>" + App.escapeHtml(tp[2]) + "</div></html>");
        desc.setForeground(App.TEXT_LIGHT);
        desc.setFont(new Font("SansSerif", Font.PLAIN, 13));
        for (JComponent c : new JComponent[]{icon, name, desc}) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            card.add(c);
            card.add(Box.createRigidArea(new Dimension(0, 8)));
        }
        App.clickableCard(card, () -> open(host, ClassData.newClass(tp[0]), true, false));
        cards.add(card);
    }
    JPanel cardsWrap = new JPanel(new BorderLayout());
    cardsWrap.setOpaque(false);
    cardsWrap.add(cards, BorderLayout.NORTH);
    page.add(cardsWrap, BorderLayout.CENTER);
    JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 10));
    bottom.setBackground(App.BG_PANEL);
    JButton cancel = App.overlayButton("Cancel", false);
    cancel.addActionListener(e -> host.done(" "));
    bottom.add(cancel);
    page.add(bottom, BorderLayout.SOUTH);
    host.show(page);
}

// ===============================================================
// Step 2: the tabbed editor
// ===============================================================
static void open(Host host, Map<String, Object> existing, boolean isNew, boolean fromDraft) {
    new ClassEditor(host, existing, isNew, fromDraft);
}

private final Host host;
private final Map<String, Object> a;           // working copy (tabs write into it when collected)
private final boolean isNew;
private final CardLayout tabLayout = new CardLayout();
private final JPanel tabCards = new JPanel(tabLayout);
private final Map<String, Runnable> collectors = new LinkedHashMap<>();
private final Map<String, JButton> tabButtons = new LinkedHashMap<>();
private final Set<String> built = new HashSet<>();
private String currentTab = TAB_BASE;
private FeatureEditor.UI levelsUI;
private FeatureRows.ResourcesUI resourcesUI;
private final List<SubCard> subCards = new ArrayList<>();
private final JLabel error = new JLabel(" ");

private ClassEditor(Host host, Map<String, Object> existing, boolean isNew, boolean fromDraft) {
    this.host = host;
    this.isNew = isNew;
    this.a = CustomAssets.deepCopy(existing);
    a.remove("draftSaved");
    ClassData.migrate(a);
    if (!(a.get("subclasses") instanceof List)) a.put("subclasses", new ArrayList<>());
    if (!(a.get("packages") instanceof List)) a.put("packages", new ArrayList<>());

    JPanel shell = new JPanel(new BorderLayout());
    shell.setBackground(App.SHEET_BG);
    String shown = CustomAssets.str(existing, "name");
    JLabel title = new JLabel((fromDraft ? "Draft Class" : isNew ? "New Class" : "Edit Class") + (shown.isEmpty() ? "" : ": " + shown)
            + "  ·  " + (CustomAssets.str(a, "template").isEmpty() ? "" : CustomAssets.str(a, "template")));
    title.setForeground(App.GOLD);
    title.setFont(new Font("Serif", Font.BOLD, 24));
    title.setBorder(new EmptyBorder(14, 24, 6, 24));
    JPanel top = new JPanel(new BorderLayout());
    top.setBackground(App.SHEET_BG);
    top.add(title, BorderLayout.NORTH);
    JPanel tabs = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
    tabs.setOpaque(false);
    tabs.setBorder(new EmptyBorder(0, 20, 0, 20));
    for (String t : new String[]{TAB_BASE, TAB_PROF, TAB_MAGIC, TAB_RES, TAB_LEVELS, TAB_SUBS}) {
        JButton b = tabButton(t);
        b.addActionListener(e -> showTab(t));
        tabButtons.put(t, b);
        tabs.add(b);
    }
    JPanel tabRow = new JPanel(new BorderLayout());
    tabRow.setOpaque(false);
    tabRow.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, App.SHEET_BORDER));
    tabRow.add(tabs, BorderLayout.WEST);
    top.add(tabRow, BorderLayout.SOUTH);
    shell.add(top, BorderLayout.NORTH);
    tabCards.setBackground(App.SHEET_BG);
    shell.add(tabCards, BorderLayout.CENTER);

    error.setForeground(App.ACCENT_HOVER);
    error.setFont(new Font("SansSerif", Font.BOLD, 13));
    JButton cancel = App.overlayButton("Cancel", false);
    cancel.addActionListener(e -> host.done(" "));
    JButton draft = App.overlayButton("Save Draft", false);
    draft.setToolTipText("Save your progress without finishing: drafts aren't checked, and nothing uses them until you finish");
    draft.addActionListener(e -> {
        collectAll();
        a.put("name", CustomAssets.str(a, "name").trim());
        CustomAssets.putDraft(CustomAssets.CLASSES, CustomAssets.deepCopy(a));
        String nm = CustomAssets.str(a, "name");
        host.done("Draft saved" + (nm.isEmpty() ? "" : ": \"" + nm + "\"") + ". Find it under Drafts at the top of Classes.");
    });
    JButton save = App.overlayButton(isNew ? "Create Class" : "Save Changes", true);
    save.addActionListener(e -> {
        collectAll();
        a.put("name", CustomAssets.str(a, "name").trim());
        String problem = CustomAssets.validate(CustomAssets.CLASSES, a);
        if (problem != null) {
            error.setText("<html><div style='width:460px'>" + App.escapeHtml(problem) + " (Or use Save Draft to finish later.)</div></html>");
            return;
        }
        CustomAssets.deleteDraft(CustomAssets.CLASSES, CustomAssets.str(a, "id"));
        CustomAssets.put(CustomAssets.CLASSES, CustomAssets.deepCopy(a));
        host.done((isNew ? "Created \"" : "Saved \"") + CustomAssets.str(a, "name") + "\".");
    });
    JPanel bottom = new JPanel(new BorderLayout());
    bottom.setBackground(App.BG_PANEL);
    bottom.setBorder(new EmptyBorder(10, 24, 10, 24));
    bottom.add(error, BorderLayout.CENTER);
    JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
    btns.setOpaque(false);
    btns.add(cancel);
    btns.add(draft);
    btns.add(save);
    bottom.add(btns, BorderLayout.EAST);
    shell.add(bottom, BorderLayout.SOUTH);

    FeatureSchema.resourceNames = this::resourceNamesNow;
    refreshSubclassTab();
    showTab(TAB_BASE);
    host.show(shell);
}

private static JButton tabButton(String text) {
    JButton b = new JButton(text);
    b.setFocusPainted(false);
    b.setFont(new Font("SansSerif", Font.BOLD, 14));
    b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    b.setContentAreaFilled(false);
    b.setOpaque(true);
    return b;
}

private void showTab(String t) {
    if (!built.contains(t)) {
        built.add(t);
        JComponent content;
        switch (t) {
            case TAB_PROF: content = buildProficiencies(); break;
            case TAB_MAGIC: content = buildMagic(); break;
            case TAB_RES: content = buildResources(); break;
            case TAB_LEVELS: content = buildLevels(); break;
            case TAB_SUBS: content = buildSubclasses(); break;
            default: content = buildBase();
        }
        tabCards.add(scroll(content), t);
    }
    currentTab = t;
    tabLayout.show(tabCards, t);
    for (Map.Entry<String, JButton> en : tabButtons.entrySet()) {
        boolean on = en.getKey().equals(t);
        en.getValue().setBackground(on ? App.SHEET_CARD : App.SHEET_BG);
        en.getValue().setForeground(on ? App.GOLD : App.TEXT_MUTED);
        en.getValue().setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 3, 0, on ? App.GOLD : App.SHEET_BG),
                new EmptyBorder(8, 16, 6, 16)));
    }
}

private void collectAll() {
    for (Runnable r : collectors.values()) r.run();
}

// The Subclasses tab only exists once the Levels tab has a Subclass Choice (or the class already has subclasses)
private void refreshSubclassTab() {
    boolean has = !ClassData.listOf(a.get("subclasses")).isEmpty();
    List<?> fs = levelsUI != null ? (List<?>) levelsUI.value.get() : ClassData.listOf(a.get("features"));
    for (Object o : fs) if (o instanceof Map && ClassFeatures.K_SUBCLASS.equals(CustomAssets.str((Map<?, ?>) o, "kind"))) has = true;
    JButton b = tabButtons.get(TAB_SUBS);
    if (b != null) {
        b.setVisible(has);
        b.getParent().revalidate();
    }
    if (!has && TAB_SUBS.equals(currentTab)) showTab(TAB_LEVELS);
}

// ===============================================================
// Base
// ===============================================================
private JComponent buildBase() {
    JPanel form = column();
    JTextField name = AssetLibraryPanel.textField(CustomAssets.str(a, "name"), "e.g. Runesmith");
    JTextArea desc = AssetLibraryPanel.textArea(CustomAssets.str(a, "description"), 4);
    JLabel override = muted(" ");
    Runnable checkName = () -> {
        String o = CustomAssets.overridesBuiltIn(CustomAssets.CLASSES, name.getText());
        override.setText(o == null ? " " : "Replaces the official \"" + o + "\" while this class exists (deleting it restores the original).");
    };
    name.getDocument().addDocumentListener(docListener(checkName));
    checkName.run();
    form.add(field("Name", name, null));
    form.add(override);
    form.add(field("Description", AssetLibraryPanel.areaScroll(desc, 640), null));

    JComboBox<String> template = combo(ClassData.TEMPLATES);
    template.setSelectedItem(CustomAssets.str(a, "template").isEmpty() ? ClassData.T_FULL : CustomAssets.str(a, "template"));
    JLabel templateNote = muted(" ");
    template.addActionListener(e -> {
        String t = String.valueOf(template.getSelectedItem());
        if (t.equals(CustomAssets.str(a, "template"))) return;
        if (collectors.containsKey(TAB_MAGIC)) collectors.get(TAB_MAGIC).run();
        a.put("template", t);
        ClassData.applyMagicTemplate(a, t);
        rebuildTab(TAB_MAGIC);
        templateNote.setText("Magic settings reset to the " + t + " defaults.");
    });
    form.add(field("Template", row(template, templateNote), "Changing it resets the Magic tab to the template's defaults; abilities aren't touched."));

    JComboBox<String> hitDie = combo(CustomAssets.HIT_DICE);
    hitDie.setSelectedItem(CustomAssets.str(a, "hitDie").isEmpty() ? "d8" : CustomAssets.str(a, "hitDie"));
    form.add(field("Hit die", hitDie, "Hit Points at level 1 are the die's maximum + Constitution modifier; each later level rolls it."));

    Set<String> primary = new LinkedHashSet<>(CustomAssets.list(a, "primaryAbilities"));
    form.add(field("Primary abilities", chips(Arrays.asList(GameData.STAT_ORDER), primary, 6, null), "Shown on the class card; a hint for players."));

    JSpinner mastery = AssetLibraryPanel.spinner(CustomAssets.intVal(a, "weaponMasteries", 0), 0, 10);
    JComboBox<String> masteryFilter = combo(ClassData.MASTERY_FILTERS);
    masteryFilter.setSelectedItem(CustomAssets.str(a, "masteryWeapons").isEmpty() ? ClassData.M_ANY : CustomAssets.str(a, "masteryWeapons"));
    form.add(field("Weapon Mastery", row(mastery, muted("weapons, from"), masteryFilter),
            "How many weapons' mastery properties the class can use from level 1 (0 = none). A Feature's Weapon Mastery part in the Levels tab can raise it at higher levels."));

    Map<?, ?> mc = a.get("multiclass") instanceof Map ? (Map<?, ?>) a.get("multiclass") : new LinkedHashMap<>();
    Set<String> mcAbs = new LinkedHashSet<>(CustomAssets.list(mc, "abilities"));
    JComboBox<String> mcMode = combo("All of these", "Any one of these");
    mcMode.setSelectedIndex("Any".equals(CustomAssets.str(mc, "mode")) ? 1 : 0);
    JComboBox<String> mcMin = combo("11", "12", "13", "14", "15", "16", "17");
    mcMin.setSelectedItem(String.valueOf(CustomAssets.intVal(mc, "min", 13)));
    JPanel mcBox = column();
    mcBox.add(chips(Arrays.asList(GameData.STAT_ORDER), mcAbs, 6, null));
    mcBox.add(row(muted("Needs"), mcMode, muted("at a score of"), mcMin, muted("or higher")));
    form.add(field("Multiclass requirement", mcBox, "Level up only offers multiclassing into (or out of) this class to characters with these scores. No abilities ticked = no requirement."));

    PackagesUI pk = new PackagesUI(CustomAssets.entries(a, "packages"));
    form.add(section("Starting equipment"));
    form.add(muted("<html><div style='width:580px'>Each package is one option in the creation wizard (Package A, B, C...). Add items from the catalog and gold; "
            + "its worth in GP updates as you go. Equipment packs (Explorer's Pack...) are given as their contents.</div></html>"));
    form.add(pk.panel);

    collectors.put(TAB_BASE, () -> {
        a.put("name", name.getText().trim());
        a.put("description", desc.getText().trim());
        a.put("template", String.valueOf(template.getSelectedItem()));
        a.put("hitDie", String.valueOf(hitDie.getSelectedItem()));
        a.put("primaryAbilities", ordered(GameData.STAT_ORDER, primary));
        a.put("weaponMasteries", mastery.getValue());
        a.put("masteryWeapons", String.valueOf(masteryFilter.getSelectedItem()));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("abilities", ordered(GameData.STAT_ORDER, mcAbs));
        m.put("mode", mcMode.getSelectedIndex() == 1 ? "Any" : "All");
        m.put("min", Integer.parseInt(String.valueOf(mcMin.getSelectedItem())));
        a.put("multiclass", m);
        a.put("packages", pk.value());
    });
    SwingUtilities.invokeLater(name::requestFocusInWindow);
    return form;
}

private void rebuildTab(String t) {
    if (!built.contains(t)) return;
    collectors.remove(t);
    built.remove(t);
    for (Component c : tabCards.getComponents()) {
        // tab panels are added in order; find by name
        if (t.equals(c.getName())) tabCards.remove(c);
    }
    if (t.equals(currentTab)) showTab(t);
}

// Starting equipment packages: items (with counts), gold, and what it's all worth
private static final class PackagesUI {
    final JPanel panel = column();
    final List<Pkg> pkgs = new ArrayList<>();
    final JPanel list = column();

    PackagesUI(List<Map<String, Object>> initial) {
        for (Map<String, Object> m : initial) pkgs.add(new Pkg(this, m));
        JButton add = App.overlayButton("+ Add package", false);
        add.addActionListener(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("items", new ArrayList<>());
            m.put("gold", 0);
            pkgs.add(new Pkg(this, m));
            relayout();
        });
        panel.add(list);
        panel.add(Box.createRigidArea(new Dimension(0, 6)));
        panel.add(row(add));
        relayout();
    }

    void relayout() {
        list.removeAll();
        for (int i = 0; i < pkgs.size(); i++) {
            pkgs.get(i).setLetter(String.valueOf((char) ('A' + Math.min(25, i))));
            list.add(pkgs.get(i).card);
            list.add(Box.createRigidArea(new Dimension(0, 8)));
        }
        if (pkgs.isEmpty()) list.add(muted("No packages: characters of this class start with no class equipment."));
        list.revalidate();
        list.repaint();
    }

    List<Object> value() {
        List<Object> out = new ArrayList<>();
        for (Pkg p : pkgs) out.add(p.value());
        return out;
    }
}

private static final class Pkg {
    final JPanel card = new JPanel(new BorderLayout(0, 6));
    final LinkedHashMap<String, Integer> items = new LinkedHashMap<>(); // base name -> count
    final JSpinner gold;
    final JLabel title = new JLabel(), worth = new JLabel();
    final JPanel rows = column();
    String letter = "A";

    Pkg(PackagesUI owner, Map<String, Object> m) {
        for (String it : CustomAssets.list(m, "items")) items.merge(GameData.stripEquipmentCount(it), Math.max(1, App.itemCount(it)), Integer::sum);
        gold = AssetLibraryPanel.spinner(CustomAssets.intVal(m, "gold", 0), 0, 100000);
        gold.setPreferredSize(new Dimension(90, 30));
        gold.addChangeListener(e -> refresh());
        card.setBackground(CARD);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), BorderFactory.createMatteBorder(0, 3, 0, 0, App.GOLD)),
                new EmptyBorder(8, 12, 8, 10)));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.setMaximumSize(new Dimension(720, Integer.MAX_VALUE));
        title.setForeground(App.GOLD);
        title.setFont(new Font("Serif", Font.BOLD, 17));
        worth.setForeground(App.TEXT_LIGHT);
        worth.setFont(new Font("SansSerif", Font.BOLD, 13));
        JPanel head = new JPanel(new BorderLayout(10, 0));
        head.setOpaque(false);
        JPanel hl = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        hl.setOpaque(false);
        hl.add(title);
        hl.add(worth);
        head.add(hl, BorderLayout.WEST);
        head.add(AssetLibraryPanel.iconButton("✕", "Remove this package", () -> {
            owner.pkgs.remove(this);
            owner.relayout();
        }), BorderLayout.EAST);
        card.add(head, BorderLayout.NORTH);
        card.add(rows, BorderLayout.CENTER);
        JButton add = Tokens.smallButton("+ Add item…", "Pick weapons, armor, packs, tools and gear from the catalog");
        add.addActionListener(e -> showItemPicker(add, (n, c) -> {
            items.merge(n, c, Integer::sum);
            refresh();
        }));
        JPanel foot = row(add, muted("Gold"), gold, muted("GP"));
        card.add(foot, BorderLayout.SOUTH);
        refresh();
    }

    void setLetter(String l) {
        letter = l;
        title.setText("Package " + l);
    }

    void refresh() {
        rows.removeAll();
        for (Map.Entry<String, Integer> en : new ArrayList<>(items.entrySet())) {
            String n = en.getKey();
            int c = en.getValue();
            double unit = GameData.costGp(n);
            JPanel r = new JPanel(new BorderLayout(8, 0));
            r.setBackground(ROW);
            r.setBorder(new EmptyBorder(3, 8, 3, 4));
            r.setMaximumSize(new Dimension(690, 32));
            r.setAlignmentX(Component.LEFT_ALIGNMENT);
            JLabel nl = new JLabel(n + (c > 1 ? "  ×" + c : ""));
            nl.setForeground(App.TEXT_LIGHT);
            nl.setFont(new Font("SansSerif", Font.PLAIN, 13));
            App.clickable(nl, () -> showItemInfo(nl, n));
            JLabel cost = muted(unit < 0 ? "price unknown" : ClassData.gpText(unit * c));
            JButton minus = Tokens.smallButton("−", "One fewer"), plus = Tokens.smallButton("+", "One more");
            minus.addActionListener(e -> {
                if (c <= 1) items.remove(n);
                else items.put(n, c - 1);
                refresh();
            });
            plus.addActionListener(e -> {
                items.put(n, c + 1);
                refresh();
            });
            JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
            right.setOpaque(false);
            right.add(cost);
            right.add(minus);
            right.add(plus);
            right.add(AssetLibraryPanel.iconButton("✕", "Remove", () -> {
                items.remove(n);
                refresh();
            }));
            r.add(nl, BorderLayout.CENTER);
            r.add(right, BorderLayout.EAST);
            rows.add(r);
            rows.add(Box.createRigidArea(new Dimension(0, 3)));
        }
        if (items.isEmpty()) rows.add(muted("No items" + ((Integer) gold.getValue() > 0 ? ": just gold." : ".")));
        worth.setText("Worth " + ClassData.gpText(ClassData.packageValueGp(value())));
        rows.revalidate();
        rows.repaint();
    }

    Map<String, Object> value() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", letter);
        List<Object> l = new ArrayList<>();
        for (Map.Entry<String, Integer> en : items.entrySet()) l.add(en.getValue() > 1 ? en.getKey() + " (" + en.getValue() + ")" : en.getKey());
        m.put("items", l);
        m.put("gold", gold.getValue());
        return m;
    }
}

// What an item is and costs (the package rows and the picker)
static void showItemInfo(Component anchor, String name) {
    List<String[]> rows = new ArrayList<>();
    double gp = GameData.costGp(name);
    rows.add(App.row("Price", gp < 0 ? "unknown" : ClassData.gpText(gp)));
    String cat = GameData.gearCategory(name);
    WeaponEntry w = WeaponData.find(name);
    if (w != null) cat = w.category + " weapon";
    if (!cat.isEmpty()) rows.add(App.row("Category", cat));
    StringBuilder text = new StringBuilder();
    List<String> contents = GameData.packContents(name);
    if (contents != null) text.append("Contains: ").append(String.join(", ", contents)).append(".\n\nThe wizard gives the contents, so the sheet lists real items.");
    else if (w != null) text.append(w.infoText());
    else if (GameData.ARMOR_AC.containsKey(name)) text.append(CustomAssets.builtinDescription(CustomAssets.ARMOR, name));
    else {
        String hb = CustomAssets.itemDescription(name);
        String preset = App.ITEM_PRESETS.get(name);
        text.append(hb != null ? hb : preset != null ? preset.replace(" Placeholder description.", "") : GameData.toolInfo(name));
    }
    App.showInfoOverlay(anchor, name, "Equipment", text.length() == 0 ? name + "." : text.toString(), rows);
}

// ---- equipment catalog: {name, category, price, tags} ----
private static final class CatalogItem {
    String name, category;
    double gp;
    List<String> tags = new ArrayList<>();
}

// Every equipment name the catalog offers (feature conditions: Equipped / Wielding → Asset Item)
static List<String> catalogNames() {
    List<String> out = new ArrayList<>();
    for (CatalogItem c : catalog()) if (!out.contains(c.name)) out.add(c.name);
    return out;
}

private static List<CatalogItem> catalog() {
    List<CatalogItem> out = new ArrayList<>();
    for (WeaponEntry w : WeaponData.WEAPON_DB.weapons) {
        CatalogItem c = new CatalogItem();
        c.name = w.name;
        c.category = w.category + " Weapon";
        c.gp = w.costCp >= 0 ? w.costCp / 100.0 : -1;
        c.tags.add("Weapons");
        c.tags.add(w.simple ? "Simple" : "Martial");
        c.tags.add(w.melee ? "Melee" : "Ranged");
        c.tags.addAll(w.rawProperties);
        if (CustomAssets.findByName(CustomAssets.WEAPONS, w.name) != null) c.tags.add(Tags.HOMEBREW);
        if (Tags.allowed(CustomAssets.WEAPONS, w.name)) out.add(c);
    }
    for (Map.Entry<String, Object[]> en : GameData.GEAR.entrySet()) {
        CatalogItem c = new CatalogItem();
        c.name = en.getKey();
        c.category = (String) en.getValue()[0];
        c.gp = (Double) en.getValue()[1];
        c.tags.add(c.category);
        if (GameData.G_ARMOR.equals(c.category)) {
            GameData.ArmorInfo ai = GameData.ARMOR_AC.get(c.name);
            if (ai != null) c.tags.add(ai.isShield ? "Shield" : ai.maxDexBonus == Integer.MAX_VALUE ? "Light" : ai.maxDexBonus > 0 ? "Medium" : "Heavy");
        }
        if (GameData.G_ARTISAN.equals(c.category) || GameData.G_INSTRUMENT.equals(c.category) || GameData.G_GAMING.equals(c.category) || GameData.G_KIT.equals(c.category)) c.tags.add("Tools");
        out.add(c);
    }
    for (String cat : new String[]{CustomAssets.ITEMS, CustomAssets.ARMOR}) {
        for (Map<String, Object> m : CustomAssets.all(cat)) {
            CatalogItem c = new CatalogItem();
            c.name = CustomAssets.str(m, "name");
            c.category = "Homebrew " + CustomAssets.SINGULAR.get(cat);
            c.gp = GameData.parseGp(CustomAssets.str(m, "value"));
            c.tags.add(Tags.HOMEBREW);
            c.tags.add(CustomAssets.ARMOR.equals(cat) ? "Armor" : CustomAssets.str(m, "category"));
            c.tags.addAll(CustomAssets.list(m, "tags"));
            out.add(c);
        }
    }
    return out;
}

private static final String[] ITEM_FILTERS = {"All", "Weapons", "Simple", "Martial", "Melee", "Ranged", "Finesse", "Light", "Heavy", "Two-Handed", "Thrown",
        GameData.G_ARMOR, "Shield", GameData.G_PACK, "Tools", GameData.G_INSTRUMENT, GameData.G_FOCUS, GameData.G_AMMO, GameData.G_GEAR, GameData.G_CLOTHES, Tags.HOMEBREW};

// Searchable, filterable equipment catalog in an overlay; it stays open so several items can be added
static void showItemPicker(Component anchor, java.util.function.BiConsumer<String, Integer> onPick) {
    List<CatalogItem> all = catalog();
    JPanel box = new JPanel(new BorderLayout(0, 8));
    box.setOpaque(false);
    JTextField search = new JTextField();
    App.styleTextField(search);
    String[] filter = {"All"};
    JPanel chipRow = new JPanel(new AssetLibraryPanel.WrapLayout(FlowLayout.LEFT, 4, 4));
    chipRow.setOpaque(false);
    JPanel list = column();
    JLabel status = muted(" ");
    Runnable[] fill = new Runnable[1];
    Runnable buildChips = () -> {
        chipRow.removeAll();
        for (String f : ITEM_FILTERS) chipRow.add(AssetLibraryPanel.filterChip(f, f.equals(filter[0]), () -> {
            filter[0] = f;
            fill[0].run();
        }));
        chipRow.revalidate();
        chipRow.repaint();
    };
    fill[0] = () -> {
        buildChips.run();
        list.removeAll();
        String q = search.getText().trim().toLowerCase();
        int shown = 0;
        for (CatalogItem c : all) {
            if (!"All".equals(filter[0]) && !Tags.containsCI(c.tags, filter[0])) continue;
            if (!q.isEmpty() && !(c.name + " " + c.category + " " + String.join(" ", c.tags)).toLowerCase().contains(q)) continue;
            if (shown++ >= 150) break;
            JPanel r = new JPanel(new BorderLayout(8, 0));
            r.setBackground(ROW);
            r.setBorder(new EmptyBorder(4, 8, 4, 6));
            r.setMaximumSize(new Dimension(600, 34));
            r.setAlignmentX(Component.LEFT_ALIGNMENT);
            JLabel nl = new JLabel("<html><b>" + App.escapeHtml(c.name) + "</b> <span style='color:#aaa5a0'>· " + App.escapeHtml(c.category) + "</span></html>");
            nl.setForeground(App.TEXT_LIGHT);
            nl.setFont(new Font("SansSerif", Font.PLAIN, 13));
            App.clickable(nl, () -> showItemInfo(nl, c.name));
            JButton add = Tokens.smallButton("Add", "Add one " + c.name);
            add.addActionListener(e -> {
                onPick.accept(c.name, 1);
                status.setText("Added " + c.name + ".");
            });
            JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
            right.setOpaque(false);
            right.add(muted(c.gp < 0 ? "—" : ClassData.gpText(c.gp)));
            right.add(add);
            r.add(nl, BorderLayout.CENTER);
            r.add(right, BorderLayout.EAST);
            list.add(r);
            list.add(Box.createRigidArea(new Dimension(0, 3)));
        }
        if (shown == 0) list.add(muted("Nothing matches."));
        list.revalidate();
        list.repaint();
    };
    javax.swing.Timer t = new javax.swing.Timer(150, e -> fill[0].run());
    t.setRepeats(false);
    search.getDocument().addDocumentListener(docListener(t::restart));
    JPanel top = column();
    top.add(row(muted("Search"), search));
    search.setColumns(28);
    top.add(chipRow);
    box.add(top, BorderLayout.NORTH);
    JScrollPane sp = new JScrollPane(list);
    App.applyDarkScrollBar(sp);
    sp.setBorder(null);
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setPreferredSize(new Dimension(620, 380));
    box.add(sp, BorderLayout.CENTER);
    box.add(status, BorderLayout.SOUTH);
    fill[0].run();
    App.showSheetOverlay(anchor, "Add equipment", box, search);
}

// ===============================================================
// Proficiencies
// ===============================================================
private JComponent buildProficiencies() {
    JPanel form = column();
    Set<String> saves = new LinkedHashSet<>(CustomAssets.list(a, "savingThrows"));
    form.add(field("Saving throw proficiencies", chips(Arrays.asList(GameData.STAT_ORDER), saves, 6, null), "Characters who start in this class are proficient in these saves."));

    Set<String> skills = new LinkedHashSet<>(CustomAssets.list(a, "skillChoices"));
    JSpinner count = AssetLibraryPanel.spinner(CustomAssets.intVal(a, "skillChoiceCount", 2), 0, 18);
    JPanel skillBox = column();
    JPanel[] skillGrid = {chips(Arrays.asList(GameData.ALL_SKILLS), skills, 4, null)};
    JPanel gridHolder = new JPanel(new BorderLayout());
    gridHolder.setOpaque(false);
    gridHolder.setAlignmentX(Component.LEFT_ALIGNMENT);
    gridHolder.add(skillGrid[0]);
    JButton allSkills = Tokens.smallButton("All skills", "Offer every skill"), noSkills = Tokens.smallButton("None", "Clear the skill options");
    Runnable regrid = () -> {
        gridHolder.removeAll();
        gridHolder.add(chips(Arrays.asList(GameData.ALL_SKILLS), skills, 4, null));
        gridHolder.revalidate();
        gridHolder.repaint();
    };
    allSkills.addActionListener(e -> { skills.addAll(Arrays.asList(GameData.ALL_SKILLS)); regrid.run(); });
    noSkills.addActionListener(e -> { skills.clear(); regrid.run(); });
    skillBox.add(gridHolder);
    skillBox.add(row(muted("The player chooses"), count, muted("of them"), allSkills, noSkills));
    form.add(field("Skill proficiency options", skillBox, "The creation wizard asks the player to pick this many skills from the ticked ones."));

    Set<String> armor = new LinkedHashSet<>(CustomAssets.list(a, "armorTraining"));
    form.add(field("Armor training", chips(Arrays.asList(CustomAssets.ARMOR_TRAINING), armor, 4, null), "Armor this class can wear without penalty."));

    // weapons: groups as chips, plus specific weapons from a tag-filtered picker
    List<String> current = CustomAssets.list(a, "weaponProficiencies");
    Set<String> groups = new LinkedHashSet<>();
    List<String> specific = new ArrayList<>();
    for (String w : current) {
        if (Arrays.asList(ClassData.WEAPON_GROUPS).contains(w)) groups.add(w);
        else specific.add(w);
    }
    JPanel weaponBox = column();
    weaponBox.add(chips(Arrays.asList(ClassData.WEAPON_GROUPS), groups, 3, null));
    JPanel specChips = new JPanel(new AssetLibraryPanel.WrapLayout(FlowLayout.LEFT, 4, 4));
    specChips.setOpaque(false);
    specChips.setAlignmentX(Component.LEFT_ALIGNMENT);
    Runnable[] drawSpec = new Runnable[1];
    drawSpec[0] = () -> {
        specChips.removeAll();
        for (String w : specific) specChips.add(removableChip(w, () -> { specific.remove(w); drawSpec[0].run(); }, () -> showItemInfo(specChips, w)));
        if (specific.isEmpty()) specChips.add(muted("No individual weapons."));
        specChips.revalidate();
        specChips.repaint();
    };
    drawSpec[0].run();
    JButton addWeapon = Tokens.smallButton("+ Add a weapon…", "Pick individual weapons (search and filter by Simple, Martial, Melee, Ranged, Finesse, Light...)");
    addWeapon.addActionListener(e -> showWeaponPicker(addWeapon, w -> {
        if (!specific.contains(w)) specific.add(w);
        drawSpec[0].run();
    }));
    weaponBox.add(caption("Individual weapons"));
    weaponBox.add(specChips);
    weaponBox.add(row(addWeapon));
    form.add(field("Weapon proficiencies", weaponBox, "Groups cover every weapon of that kind (homebrew ones too). \"Martial (Finesse or Light)\" is the Rogue's training."));

    // tools: fixed ones and choices
    List<String> tools = new ArrayList<>(CustomAssets.list(a, "toolProficiencies"));
    JPanel toolChips = new JPanel(new AssetLibraryPanel.WrapLayout(FlowLayout.LEFT, 4, 4));
    toolChips.setOpaque(false);
    toolChips.setAlignmentX(Component.LEFT_ALIGNMENT);
    Runnable[] drawTools = new Runnable[1];
    drawTools[0] = () -> {
        toolChips.removeAll();
        for (String t : tools) toolChips.add(removableChip(t, () -> { tools.remove(t); drawTools[0].run(); }, () -> showItemInfo(toolChips, t)));
        if (tools.isEmpty()) toolChips.add(muted("None."));
        toolChips.revalidate();
        toolChips.repaint();
    };
    drawTools[0].run();
    JButton addTool = Tokens.smallButton("+ Add a tool…", "Artisan's tools, instruments, gaming sets and kits");
    addTool.addActionListener(e -> showListPicker(addTool, "Add a tool proficiency", GameData.allTools(), t -> {
        if (!tools.contains(t)) tools.add(t);
        drawTools[0].run();
    }));
    List<Object[]> choices = new ArrayList<>(); // {JSpinner, JComboBox}
    JPanel choiceRows = column();
    Runnable[] drawChoices = new Runnable[1];
    java.util.function.BiConsumer<Integer, String> addChoice = (n, from) -> {
        JSpinner sp = AssetLibraryPanel.spinner(n, 1, 10);
        JComboBox<String> cb = combo(ClassData.TOOL_GROUPS);
        cb.setSelectedItem(from);
        choices.add(new Object[]{sp, cb});
        drawChoices[0].run();
    };
    drawChoices[0] = () -> {
        choiceRows.removeAll();
        for (Object[] c : new ArrayList<>(choices)) {
            choiceRows.add(row(muted("Choose"), (JComponent) c[0], muted("from"), (JComponent) c[1],
                    AssetLibraryPanel.iconButton("✕", "Remove this choice", () -> { choices.remove(c); drawChoices[0].run(); })));
        }
        choiceRows.revalidate();
        choiceRows.repaint();
    };
    for (Object o : ClassData.listOf(a.get("toolChoices"))) {
        if (o instanceof Map) addChoice.accept(CustomAssets.intVal((Map<?, ?>) o, "count", 1), CustomAssets.str((Map<?, ?>) o, "from"));
    }
    drawChoices[0].run();
    JButton addChoiceBtn = Tokens.smallButton("+ Add a tool choice", "The player picks tools in the creation wizard (Bard: three Musical Instruments)");
    addChoiceBtn.addActionListener(e -> addChoice.accept(1, "Artisan's Tools"));
    JPanel toolBox = column();
    toolBox.add(toolChips);
    toolBox.add(row(addTool));
    toolBox.add(caption("Tools the player chooses"));
    toolBox.add(choiceRows);
    toolBox.add(row(addChoiceBtn));
    form.add(field("Tool proficiencies", toolBox, null));

    collectors.put(TAB_PROF, () -> {
        a.put("savingThrows", ordered(GameData.STAT_ORDER, saves));
        a.put("skillChoices", ordered(GameData.ALL_SKILLS, skills));
        a.put("skillChoiceCount", count.getValue());
        a.put("armorTraining", ordered(CustomAssets.ARMOR_TRAINING, armor));
        List<Object> w = ordered(ClassData.WEAPON_GROUPS, groups);
        w.addAll(specific);
        a.put("weaponProficiencies", w);
        a.put("toolProficiencies", new ArrayList<Object>(tools));
        List<Object> tc = new ArrayList<>();
        for (Object[] c : choices) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("count", ((JSpinner) c[0]).getValue());
            m.put("from", String.valueOf(((JComboBox<?>) c[1]).getSelectedItem()));
            tc.add(m);
        }
        a.put("toolChoices", tc);
    });
    return form;
}

private static final String[] WEAPON_FILTERS = {"All", "Simple", "Martial", "Melee", "Ranged", "Finesse", "Light", "Heavy", "Thrown", "Two-Handed", "Versatile", "Reach", "Ammunition", Tags.HOMEBREW};

static void showWeaponPicker(Component anchor, Consumer<String> onPick) {
    List<CatalogItem> weapons = new ArrayList<>();
    for (CatalogItem c : catalog()) if (c.tags.contains("Weapons")) weapons.add(c);
    JPanel box = new JPanel(new BorderLayout(0, 8));
    box.setOpaque(false);
    JTextField search = new JTextField(24);
    App.styleTextField(search);
    String[] filter = {"All"};
    JPanel chipRow = new JPanel(new AssetLibraryPanel.WrapLayout(FlowLayout.LEFT, 4, 4));
    chipRow.setOpaque(false);
    JPanel list = column();
    Runnable[] close = new Runnable[1];
    Runnable[] fill = new Runnable[1];
    fill[0] = () -> {
        chipRow.removeAll();
        for (String f : WEAPON_FILTERS) chipRow.add(AssetLibraryPanel.filterChip(f, f.equals(filter[0]), () -> { filter[0] = f; fill[0].run(); }));
        chipRow.revalidate();
        list.removeAll();
        String q = search.getText().trim().toLowerCase();
        for (CatalogItem c : weapons) {
            if (!"All".equals(filter[0]) && !Tags.containsCI(c.tags, filter[0])) continue;
            if (!q.isEmpty() && !c.name.toLowerCase().contains(q)) continue;
            JButton b = App.overlayButton("", false);
            b.setHorizontalAlignment(SwingConstants.LEFT);
            b.setText("<html><b>" + App.escapeHtml(c.name) + "</b> <span style='color:#aaa5a0'>· " + App.escapeHtml(c.category) + "</span></html>");
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            b.setMaximumSize(new Dimension(560, 40));
            b.addActionListener(e -> { close[0].run(); onPick.accept(c.name); });
            list.add(b);
            list.add(Box.createRigidArea(new Dimension(0, 3)));
        }
        list.revalidate();
        list.repaint();
    };
    javax.swing.Timer t = new javax.swing.Timer(150, e -> fill[0].run());
    t.setRepeats(false);
    search.getDocument().addDocumentListener(docListener(t::restart));
    JPanel top = column();
    top.add(row(muted("Search"), search));
    top.add(chipRow);
    box.add(top, BorderLayout.NORTH);
    JScrollPane sp = new JScrollPane(list);
    App.applyDarkScrollBar(sp);
    sp.setBorder(null);
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setPreferredSize(new Dimension(600, 380));
    box.add(sp, BorderLayout.CENTER);
    fill[0].run();
    close[0] = App.showSheetOverlay(anchor, "Add a weapon proficiency", box, search);
}

// A simple pick-one list with a filter (tools)
static void showListPicker(Component anchor, String title, List<String> options, Consumer<String> onPick) {
    JPanel box = new JPanel(new BorderLayout(0, 8));
    box.setOpaque(false);
    JTextField search = new JTextField(24);
    App.styleTextField(search);
    JPanel list = column();
    Runnable[] close = new Runnable[1];
    Runnable fill = () -> {
        list.removeAll();
        String q = search.getText().trim().toLowerCase();
        for (String o : options) {
            if (!q.isEmpty() && !o.toLowerCase().contains(q)) continue;
            JButton b = App.overlayButton(o + "  ·  " + GameData.gearCategory(o), false);
            b.setHorizontalAlignment(SwingConstants.LEFT);
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            b.setMaximumSize(new Dimension(520, 36));
            b.addActionListener(e -> { close[0].run(); onPick.accept(o); });
            list.add(b);
            list.add(Box.createRigidArea(new Dimension(0, 3)));
        }
        list.revalidate();
        list.repaint();
    };
    search.getDocument().addDocumentListener(docListener(fill));
    box.add(row(muted("Search"), search), BorderLayout.NORTH);
    JScrollPane sp = new JScrollPane(list);
    App.applyDarkScrollBar(sp);
    sp.setBorder(null);
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setPreferredSize(new Dimension(560, 360));
    box.add(sp, BorderLayout.CENTER);
    fill.run();
    close[0] = App.showSheetOverlay(anchor, title, box, search);
}

// ===============================================================
// Magic
// ===============================================================
// Spellcasting controls for a class or a subclass (writes into `target` when collected)
private static final class MagicUI {
    final JPanel panel = column();
    final JCheckBox on;
    final JComboBox<String> type = combo(ClassData.CASTER_TYPES), ability = combo("INT", "WIS", "CHA"), progression = combo(ClassData.PROGRESSIONS);
    final JSpinner[] cantrips = new JSpinner[20], prepared = new JSpinner[20];
    final JSpinner bookStart, bookPer;
    final JPanel bookRow;

    MagicUI(Map<String, Object> src, String onLabel, String template) {
        on = check(onLabel);
        on.setSelected(CustomAssets.bool(src, "spellcaster"));
        type.setSelectedItem(CustomAssets.str(src, "casterType").isEmpty() ? SpellData.PREPARED : CustomAssets.str(src, "casterType"));
        ability.setSelectedItem(CustomAssets.str(src, "spellcastingAbility").isEmpty() ? "INT" : CustomAssets.str(src, "spellcastingAbility"));
        progression.setSelectedItem(CustomAssets.str(src, "slotProgression").isEmpty() ? ClassData.P_FULL : CustomAssets.str(src, "slotProgression"));
        int[] ct = ClassData.table(src, "cantripTable", ClassData.NONE), pt = ClassData.table(src, "preparedTable", ClassData.NONE);
        JPanel grid = new JPanel(new GridLayout(6, 10, 3, 2));
        grid.setOpaque(false);
        for (int i = 0; i < 20; i++) {
            cantrips[i] = AssetLibraryPanel.spinner(ct[i], 0, 30);
            prepared[i] = AssetLibraryPanel.spinner(pt[i], 0, 60);
            cantrips[i].setPreferredSize(new Dimension(54, 26));
            prepared[i].setPreferredSize(new Dimension(54, 26));
            cantrips[i].setToolTipText("Cantrips known at class level " + (i + 1));
            prepared[i].setToolTipText("Prepared / known spells at class level " + (i + 1));
        }
        for (int half = 0; half < 2; half++) {
            for (int c = 0; c < 10; c++) {
                JLabel l = new JLabel("Lv " + (half * 10 + c + 1), SwingConstants.CENTER);
                l.setForeground(App.TEXT_MUTED);
                l.setFont(new Font("SansSerif", Font.PLAIN, 10));
                grid.add(l);
            }
            for (int c = 0; c < 10; c++) grid.add(cantrips[half * 10 + c]);
            for (int c = 0; c < 10; c++) grid.add(prepared[half * 10 + c]);
        }
        grid.setAlignmentX(Component.LEFT_ALIGNMENT);
        bookStart = AssetLibraryPanel.spinner(CustomAssets.intVal(src, "spellbookStart", 6), 0, 30);
        bookPer = AssetLibraryPanel.spinner(CustomAssets.intVal(src, "spellbookPerLevel", 2), 0, 10);
        bookRow = row(muted("Spellbook: spells at level 1"), bookStart, muted("then per level"), bookPer);
        JPanel details = column();
        details.add(row(muted("Caster type"), type, help("Prepared: change prepared spells after a Long Rest (Cleric, Druid, Paladin). "
                + "Learned: change only when gaining a level (Bard, Sorcerer, Warlock). Spellbook: learn spells into a book and prepare from it (Wizard).")));
        details.add(row(muted("Spellcasting ability"), ability));
        details.add(row(muted("Spell slot progression"), progression, help("Full: slots up to level 9 (Wizard). Half: up to level 5, round up (Paladin). "
                + "Third: up to level 4 (Eldritch Knight). Pact Magic: a few slots of your highest level that return on a Short Rest (Warlock).")));
        details.add(bookRow);
        details.add(caption("Per level: cantrips known (first row) and prepared / known spells (second row)"));
        details.add(grid);
        JButton reset = Tokens.smallButton("Reset tables to the " + (template.isEmpty() ? "template" : template) + " defaults", "Put the template's numbers back");
        reset.addActionListener(e -> {
            Map<String, Object> d = new LinkedHashMap<>();
            ClassData.applyMagicTemplate(d, template.isEmpty() ? ClassData.T_FULL : template);
            int[] dc = ClassData.table(d, "cantripTable", ClassData.NONE), dp = ClassData.table(d, "preparedTable", ClassData.NONE);
            for (int i = 0; i < 20; i++) {
                cantrips[i].setValue(dc[i]);
                prepared[i].setValue(dp[i]);
            }
        });
        details.add(row(reset));
        panel.add(row(on));
        panel.add(details);
        Runnable sync = () -> {
            setEnabledDeep(details, on.isSelected());
            bookRow.setVisible(SpellData.SPELLBOOK.equals(type.getSelectedItem()));
            panel.revalidate();
        };
        on.addActionListener(e -> sync.run());
        type.addActionListener(e -> sync.run());
        sync.run();
    }

    void write(Map<String, Object> out) {
        out.put("spellcaster", on.isSelected());
        out.put("casterType", String.valueOf(type.getSelectedItem()));
        out.put("spellcastingAbility", String.valueOf(ability.getSelectedItem()));
        out.put("slotProgression", String.valueOf(progression.getSelectedItem()));
        List<Object> ct = new ArrayList<>(), pt = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            ct.add(cantrips[i].getValue());
            pt.add(prepared[i].getValue());
        }
        out.put("cantripTable", ct);
        out.put("preparedTable", pt);
        out.put("spellbookStart", bookStart.getValue());
        out.put("spellbookPerLevel", bookPer.getValue());
    }
}

private static void setEnabledDeep(Component c, boolean on) {
    c.setEnabled(on);
    if (c instanceof Container) for (Component k : ((Container) c).getComponents()) setEnabledDeep(k, on);
}

private JComponent buildMagic() {
    JPanel form = column();
    form.setName(TAB_MAGIC);
    MagicUI m = new MagicUI(a, "This class casts spells", CustomAssets.str(a, "template"));
    form.add(field("Spellcasting", m.panel, "Martial classes start with this off and casters with it on; either can be switched."));
    form.add(section("Spell lists"));
    form.add(muted("<html><div style='width:580px'>The spells this class can choose from come from <b>Magic List Unlock</b> abilities in the Levels tab "
            + "(a list from the Asset Library's Lists category). Subclass lists (always prepared) go on the subclass's abilities.</div></html>"));
    JPanel unlocks = column();
    for (ClassFeatures.Feature f : featuresNow()) {
        if (!f.isKind(ClassFeatures.K_LIST)) continue;
        JLabel l = new JLabel("• Level " + f.level + ": " + f.name + " — " + (f.list.isEmpty() ? "spells tagged with this class" : f.list) + " (" + f.listMode + ")");
        l.setForeground(App.TEXT_LIGHT);
        l.setFont(new Font("SansSerif", Font.PLAIN, 13));
        unlocks.add(l);
    }
    if (unlocks.getComponentCount() == 0) unlocks.add(muted("No Magic List Unlock yet: the class uses spells tagged with its name."));
    form.add(unlocks);
    JButton toLevels = Tokens.smallButton("Open the Levels tab", "Add or change Magic List Unlock abilities");
    toLevels.addActionListener(e -> showTab(TAB_LEVELS));
    form.add(row(toLevels));
    collectors.put(TAB_MAGIC, () -> m.write(a));
    return form;
}

private List<ClassFeatures.Feature> featuresNow() {
    List<ClassFeatures.Feature> out = new ArrayList<>();
    List<?> fs = levelsUI != null ? (List<?>) levelsUI.value.get() : ClassData.listOf(a.get("features"));
    for (Object o : fs) if (o instanceof Map) out.add(ClassFeatures.parse((Map<?, ?>) o));
    out.sort(Comparator.comparingInt(f -> f.level));
    return out;
}

// ===============================================================
// Class Resources
// ===============================================================
private JComponent buildResources() {
    JPanel form = column();
    form.add(muted("<html><div style='width:580px'>Trackers the class's abilities spend: a <b>value</b> (Rages, Focus Points, Sorcery Points) "
            + "or a number of <b>dice</b> of a size (Superiority Dice). Set the maximum (a number, Proficiency Bonus, an ability modifier, "
            + "class level or a per-level table) and when it comes back. In an ability's Uses row, pick the resource under <b>Spend from</b>. "
            + "Characters see each resource as a tracker on the sheet. Subclasses can have their own (Subclasses tab).</div></html>"));
    form.add(Box.createRigidArea(new Dimension(0, 8)));
    resourcesUI = new FeatureRows.ResourcesUI(CustomAssets.entries(a, "resources"));
    form.add(resourcesUI.panel);
    collectors.put(TAB_RES, () -> a.put("resources", resourcesUI.read()));
    return form;
}

// Resource names the abilities can spend (the class's and every subclass's), plus abilities that have their own uses
private List<String> resourceNamesNow() {
    List<String> out = new ArrayList<>();
    if (resourcesUI != null) out.addAll(resourcesUI.names());
    else for (Map<String, Object> r : CustomAssets.entries(a, "resources")) out.add(CustomAssets.str(r, "name"));
    if (built.contains(TAB_SUBS)) {
        for (SubCard c : subCards) for (String n : c.resourceNames()) if (!out.contains(n)) out.add(n);
    } else {
        for (Map<String, Object> s : CustomAssets.entries(a, "subclasses"))
            for (Map<String, Object> r : CustomAssets.entries(s, "resources")) if (!out.contains(CustomAssets.str(r, "name"))) out.add(CustomAssets.str(r, "name"));
    }
    for (ClassFeatures.Feature f : featuresNow()) if (f.hasUses() && !out.contains(f.name)) out.add(f.name);
    out.removeIf(String::isEmpty);
    return out;
}

// ===============================================================
// Levels
// ===============================================================
private JComponent buildLevels() {
    JPanel form = column();
    form.add(muted("<html><div style='width:580px'>Add as many abilities as you like at each level with <b>+ Add ability</b>: a <b>Feature</b> built from rows (uses, duration, activations, condition, effects), "
            + "an <b>ASI / Feat</b>, a <b>Magic List Unlock</b> (spells to choose from, always prepared, or Mystic Arcanum style) or the <b>Subclass Choice</b> "
            + "(which adds the Subclasses tab). Click Edit on a card to change its rules.</div></html>"));
    form.add(Box.createRigidArea(new Dimension(0, 8)));
    levelsUI = FeatureEditor.buildLevels(CustomAssets.entries(a, "features"), this::refreshSubclassTab);
    levelsUI.component.setAlignmentX(Component.LEFT_ALIGNMENT);
    form.add(levelsUI.component);
    collectors.put(TAB_LEVELS, () -> a.put("features", levelsUI.value.get()));
    return form;
}

// ===============================================================
// Subclasses
// ===============================================================
private JComponent buildSubclasses() {
    JPanel form = column();
    int lv = 3;
    for (ClassFeatures.Feature f : featuresNow()) if (f.isKind(ClassFeatures.K_SUBCLASS)) lv = f.level;
    form.add(muted("<html><div style='width:580px'>Characters choose one of these at class level " + lv + " (the Subclass Choice in the Levels tab). "
            + "Label each subclass ability with the level it's gained at. A subclass can have its own spellcasting (Eldritch Knight, Arcane Trickster).</div></html>"));
    form.add(Box.createRigidArea(new Dimension(0, 8)));
    List<SubCard> cards = subCards;
    JPanel list = column();
    Runnable[] relayout = new Runnable[1];
    Supplier<List<String>> classNames = () -> {
        List<String> out = new ArrayList<>();
        for (ClassFeatures.Feature f : featuresNow()) out.add(f.name);
        return out;
    };
    relayout[0] = () -> {
        list.removeAll();
        for (SubCard c : cards) {
            list.add(c.panel);
            list.add(Box.createRigidArea(new Dimension(0, 10)));
        }
        if (cards.isEmpty()) list.add(muted("No subclasses yet."));
        list.revalidate();
        list.repaint();
    };
    // make(json, open, insertAt): a subclass card whose Duplicate inserts a copy right after it
    @SuppressWarnings("unchecked")
    java.util.function.BiFunction<Map<String, Object>, Boolean, SubCard>[] make = new java.util.function.BiFunction[1];
    make[0] = (m, open) -> {
        SubCard[] self = new SubCard[1];
        self[0] = new SubCard(m, open, classNames, () -> {
            cards.remove(self[0]);
            relayout[0].run();
        }, src -> {
            Map<String, Object> copy = CustomAssets.deepCopy(src);
            copy.put("id", CustomAssets.newId());
            copy.put("name", CustomAssets.str(src, "name") + " (Copy)");
            copy.remove("builtin");
            cards.add(cards.indexOf(self[0]) + 1, make[0].apply(copy, true));
            relayout[0].run();
        });
        return self[0];
    };
    for (Map<String, Object> s : CustomAssets.entries(a, "subclasses")) cards.add(make[0].apply(s, false));
    relayout[0].run();
    JButton addSub = App.overlayButton("+ Add subclass", true);
    addSub.addActionListener(e -> {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", CustomAssets.newId());
        m.put("name", "");
        m.put("description", "");
        m.put("features", new ArrayList<>());
        cards.add(make[0].apply(m, true));
        relayout[0].run();
    });
    form.add(list);
    form.add(row(addSub));
    collectors.put(TAB_SUBS, () -> {
        List<Object> out = new ArrayList<>();
        for (SubCard c : cards) out.add(c.value());
        a.put("subclasses", out);
    });
    return form;
}

// One subclass: name, description, optional spellcasting, and its abilities (each labelled with a level)
private final class SubCard {
    final JPanel panel = new JPanel(new BorderLayout(0, 6));
    final Map<String, Object> orig;
    final JTextField name;
    final JPanel bodyHolder = new JPanel(new BorderLayout());
    final Supplier<List<String>> classNames;
    Consumer<Map<String, Object>> onDuplicate;
    JTextArea desc;
    MagicUI magic;
    FeatureRows.ResourcesUI resources;
    FeatureEditor.UI feats;
    boolean builtBody;

    SubCard(Map<String, Object> m, boolean open, Supplier<List<String>> classNames, Runnable onRemove, Consumer<Map<String, Object>> onDuplicate) {
        this.orig = m;
        this.classNames = classNames;
        this.onDuplicate = onDuplicate;
        panel.setBackground(CARD);
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), BorderFactory.createMatteBorder(0, 4, 0, 0, new Color(110, 190, 120))),
                new EmptyBorder(10, 12, 10, 10)));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.setMaximumSize(new Dimension(760, Integer.MAX_VALUE));
        name = AssetLibraryPanel.textField(CustomAssets.str(m, "name"), "Subclass name");
        name.setFont(new Font("Serif", Font.BOLD, 16));
        JLabel count = muted(CustomAssets.entries(m, "features").size() + " abilities");
        JButton toggle = Tokens.smallButton(open ? "Hide" : "Edit", "Show or hide this subclass");
        JButton dup = Tokens.smallButton("Duplicate", "Copy this subclass");
        dup.addActionListener(e -> { if (this.onDuplicate != null) this.onDuplicate.accept(value()); });
        JPanel head = new JPanel(new BorderLayout(8, 0));
        head.setOpaque(false);
        head.add(name, BorderLayout.CENTER);
        JPanel hb = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        hb.setOpaque(false);
        hb.add(count);
        hb.add(toggle);
        hb.add(dup);
        hb.add(AssetLibraryPanel.iconButton("✕", "Remove this subclass", onRemove));
        head.add(hb, BorderLayout.EAST);
        panel.add(head, BorderLayout.NORTH);
        bodyHolder.setOpaque(false);
        bodyHolder.setVisible(false);
        panel.add(bodyHolder, BorderLayout.CENTER);
        toggle.addActionListener(e -> {
            if (!builtBody) buildBody();
            bodyHolder.setVisible(!bodyHolder.isVisible());
            toggle.setText(bodyHolder.isVisible() ? "Hide" : "Edit");
            panel.revalidate();
        });
        if (open) {
            buildBody();
            bodyHolder.setVisible(true);
        }
    }

    void buildBody() {
        builtBody = true;
        JPanel b = column();
        desc = AssetLibraryPanel.textArea(CustomAssets.str(orig, "description"), 3);
        b.add(caption("Description (flavor text)"));
        JScrollPane ds = AssetLibraryPanel.areaScroll(desc, 680);
        ds.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.add(ds);
        b.add(caption("Spellcasting (optional)"));
        magic = new MagicUI(orig, "This subclass has its own spellcasting (third casters like the Eldritch Knight)", ClassData.T_HALF);
        b.add(magic.panel);
        b.add(caption("Resources (optional: trackers only this subclass has, like Superiority Dice)"));
        resources = new FeatureRows.ResourcesUI(CustomAssets.entries(orig, "resources"));
        b.add(resources.panel);
        b.add(caption("Abilities (label each with its level)"));
        feats = FeatureEditor.build(CustomAssets.entries(orig, "features"), classNames, null);
        feats.component.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.add(feats.component);
        bodyHolder.add(b, BorderLayout.CENTER);
    }

    Map<String, Object> value() {
        Map<String, Object> out = CustomAssets.deepCopy(orig);
        out.remove("builtin");
        if (CustomAssets.str(out, "id").isEmpty()) out.put("id", CustomAssets.newId());
        out.put("name", name.getText().trim());
        if (builtBody) {
            out.put("description", desc.getText().trim());
            magic.write(out);
            if (!magic.on.isSelected()) {
                for (String k : new String[]{"casterType", "spellcastingAbility", "slotProgression", "cantripTable", "preparedTable", "spellbookStart", "spellbookPerLevel"}) out.remove(k);
            }
            out.put("features", feats.value.get());
            List<Object> res = resources.read();
            if (res.isEmpty()) out.remove("resources");
            else out.put("resources", res);
        }
        return out;
    }

    List<String> resourceNames() {
        if (resources != null) return resources.names();
        List<String> out = new ArrayList<>();
        for (Map<String, Object> r : CustomAssets.entries(orig, "resources")) out.add(CustomAssets.str(r, "name"));
        return out;
    }
}

// ===============================================================
// Small helpers
// ===============================================================
static JPanel column() {
    JPanel p = new JPanel();
    p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
    p.setOpaque(false);
    p.setAlignmentX(Component.LEFT_ALIGNMENT);
    return p;
}

static JPanel row(JComponent... cs) {
    JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 3));
    p.setOpaque(false);
    p.setAlignmentX(Component.LEFT_ALIGNMENT);
    for (JComponent c : cs) p.add(c);
    p.setMaximumSize(new Dimension(760, p.getPreferredSize().height + 30));
    return p;
}

static JLabel muted(String text) {
    JLabel l = new JLabel(text);
    l.setForeground(App.TEXT_MUTED);
    l.setFont(new Font("SansSerif", Font.PLAIN, 13));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    return l;
}

static JLabel caption(String text) {
    JLabel l = new JLabel(text.toUpperCase());
    l.setForeground(App.TEXT_MUTED);
    l.setFont(new Font("SansSerif", Font.BOLD, 11));
    l.setBorder(new EmptyBorder(8, 0, 3, 0));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    return l;
}

static JLabel section(String text) {
    JLabel sec = new JLabel(text.toUpperCase());
    sec.setForeground(App.TEXT_MUTED);
    sec.setFont(new Font("SansSerif", Font.BOLD, 12));
    sec.setBorder(BorderFactory.createCompoundBorder(new EmptyBorder(16, 0, 6, 0), BorderFactory.createMatteBorder(0, 0, 1, 0, App.SHEET_BORDER)));
    sec.setAlignmentX(Component.LEFT_ALIGNMENT);
    sec.setMaximumSize(new Dimension(760, 44));
    return sec;
}

static JComponent field(String label, JComponent input, String help) {
    JPanel block = column();
    block.setBorder(new EmptyBorder(6, 0, 8, 0));
    JLabel l = new JLabel(label);
    l.setForeground(App.GOLD);
    l.setFont(new Font("SansSerif", Font.BOLD, 14));
    l.setBorder(new EmptyBorder(0, 0, 4, 0));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    block.add(l);
    input.setAlignmentX(Component.LEFT_ALIGNMENT);
    block.add(input);
    if (help != null) {
        JLabel h = new JLabel("<html><div style='width:600px'>" + App.escapeHtml(help) + "</div></html>");
        h.setForeground(App.TEXT_MUTED);
        h.setFont(new Font("SansSerif", Font.PLAIN, 12));
        h.setBorder(new EmptyBorder(3, 0, 0, 0));
        h.setAlignmentX(Component.LEFT_ALIGNMENT);
        block.add(h);
    }
    return block;
}

static JComboBox<String> combo(String... options) {
    JComboBox<String> c = new JComboBox<>(options);
    App.styleCombo(c);
    c.setFont(new Font("SansSerif", Font.PLAIN, 13));
    c.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    c.setMaximumSize(new Dimension(360, 32));
    return c;
}

static JCheckBox check(String text) {
    JCheckBox b = new JCheckBox(text);
    b.setOpaque(false);
    b.setForeground(App.TEXT_LIGHT);
    b.setFont(new Font("SansSerif", Font.BOLD, 13));
    b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    b.setAlignmentX(Component.LEFT_ALIGNMENT);
    return b;
}

static JLabel help(String text) {
    JLabel l = new JLabel("ⓘ");
    l.setForeground(App.GOLD);
    l.setFont(new Font("SansSerif", Font.BOLD, 14));
    l.setToolTipText("<html><div style='width:300px'>" + App.escapeHtml(text) + "</div></html>");
    App.clickable(l, () -> App.showInfoOverlay(l, "How this works", "Class editor", text, null));
    return l;
}

// A grid of toggle chips over `options`, selection kept in `selected`
static JPanel chips(List<String> options, Set<String> selected, int cols, Runnable onChange) {
    JPanel grid = new JPanel(new GridLayout(0, Math.max(1, Math.min(cols, options.size())), 6, 6));
    grid.setOpaque(false);
    for (String o : options) grid.add(toggleChip(o, selected, onChange));
    JPanel wrap = new JPanel(new BorderLayout()) {
        @Override
        public Dimension getMaximumSize() { return new Dimension(760, getPreferredSize().height); }
    };
    wrap.setOpaque(false);
    wrap.setAlignmentX(Component.LEFT_ALIGNMENT);
    wrap.add(grid, BorderLayout.WEST);
    return wrap;
}

static JComponent toggleChip(String option, Set<String> selected, Runnable onChange) {
    JLabel chip = new JLabel(option, SwingConstants.CENTER);
    chip.setFont(new Font("SansSerif", Font.BOLD, 12));
    chip.setOpaque(true);
    chip.setPreferredSize(new Dimension(Math.max(100, chip.getPreferredSize().width + 34), 30));
    Runnable paint = () -> {
        boolean on = selected.contains(option);
        chip.setText((on ? "☑ " : "☐ ") + option);
        chip.setBackground(on ? new Color(70, 60, 38) : App.SHEET_ROW_ALT);
        chip.setForeground(on ? App.GOLD : App.TEXT_LIGHT);
        chip.setBorder(BorderFactory.createCompoundBorder(new LineBorder(on ? App.GOLD : App.SHEET_BORDER, 1, true), new EmptyBorder(3, 6, 3, 6)));
    };
    paint.run();
    chip.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    chip.addMouseListener(new MouseAdapter() {
        @Override
        public void mouseReleased(MouseEvent e) {
            if (!App.isClickRelease(e)) return;
            if (!selected.remove(option)) selected.add(option);
            paint.run();
            if (onChange != null) onChange.run();
        }
        @Override
        public void mouseEntered(MouseEvent e) {
            if (!selected.contains(option)) chip.setBackground(App.SHEET_HOVER);
        }
        @Override
        public void mouseExited(MouseEvent e) { paint.run(); }
    });
    return chip;
}

// A chip with a remove ✕ (click the name for details)
static JComponent removableChip(String text, Runnable onRemove, Runnable onInfo) {
    JPanel chip = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
    chip.setBackground(App.SHEET_ROW_ALT);
    chip.setBorder(BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), new EmptyBorder(2, 6, 2, 2)));
    JLabel l = new JLabel(text);
    l.setForeground(App.TEXT_LIGHT);
    l.setFont(new Font("SansSerif", Font.PLAIN, 12));
    if (onInfo != null) App.clickable(l, onInfo);
    chip.add(l);
    JButton x = AssetLibraryPanel.iconButton("✕", "Remove " + text, onRemove);
    x.setFont(new Font("SansSerif", Font.PLAIN, 11));
    x.setBorder(new EmptyBorder(0, 4, 0, 4));
    chip.add(x);
    return chip;
}

static List<Object> ordered(String[] order, Set<String> picked) {
    List<Object> out = new ArrayList<>();
    for (String o : order) if (picked.contains(o)) out.add(o);
    for (String p : picked) if (!out.contains(p)) out.add(p);
    return out;
}

static javax.swing.event.DocumentListener docListener(Runnable r) {
    return new javax.swing.event.DocumentListener() {
        public void insertUpdate(javax.swing.event.DocumentEvent e) { r.run(); }
        public void removeUpdate(javax.swing.event.DocumentEvent e) { r.run(); }
        public void changedUpdate(javax.swing.event.DocumentEvent e) { r.run(); }
    };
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
    sp.setName(content.getName());
    return sp;
}
}
