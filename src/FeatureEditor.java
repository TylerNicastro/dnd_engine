import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.function.Supplier;

// Editor for class / subclass abilities (field type CustomAssets.FEATURES, and the class editor's Levels and Subclasses
// tabs). Each ability is a card; what it is comes first (ClassFeatures.KINDS):
//  - Feature: the rows of FeatureRows.Body (Uses, Duration, Activation, Magical, Condition, Effects; schema in
//    FeatureSchema), plus an optional Choice (Expertise, Fighting Style, Options that are features themselves, forms)
//  - ASI / Feat (optionally an Epic Boon), Magic List Unlock (a Lists asset and how it's used), Subclass Choice
// Only the name and description are typed; every rule is a dropdown, a compact picker, a number or a button. Cards
// build their controls the first time they're opened, so a class with a hundred abilities opens instantly.
class FeatureEditor {

static final class UI {
    JComponent component;
    Supplier<Object> value;
}

private static final int FREE = 0, LEVELS = 1, OPTIONS = 2;

// Problems that stop a class from being finished (null = fine). Drafts skip this.
static String validate(List<Map<String, Object>> features) {
    Set<String> names = new HashSet<>();
    for (Map<String, Object> m : features) {
        String n = CustomAssets.str(m, "name").trim();
        if (n.isEmpty()) return "Give every ability a name (level " + CustomAssets.intVal(m, "level", 1) + " has one without).";
        // ASIs may share a name (nothing refers to them by name); everything else must be unique
        if (ClassFeatures.K_ASI.equals(CustomAssets.str(m, "kind"))) continue;
        if (!names.add(n.toLowerCase())) return "Two abilities are named \"" + n + "\". Names must be unique (other abilities refer to them).";
    }
    for (Map<String, Object> m : features) {
        String cp = FeatureSchema.conditionProblem(FeatureSchema.entries(m, "condition"));
        if (cp != null) return "\"" + CustomAssets.str(m, "name") + "\" condition: " + cp;
        Object dur = m.get("duration");
        if (dur instanceof Map) {
            String ep = FeatureSchema.conditionProblem(FeatureSchema.entries((Map<?, ?>) dur, "endCondition"));
            if (ep != null) return "\"" + CustomAssets.str(m, "name") + "\" ends-early condition: " + ep;
        }
        Object choice = m.get("choice");
        if (choice instanceof Map && ClassFeatures.C_NONE.equals(CustomAssets.str((Map<?, ?>) choice, "kind"))) {
            return "\"" + CustomAssets.str(m, "name") + "\" has a Choice part with no kind: pick what the player chooses, or switch the part off.";
        }
        if (choice instanceof Map && ClassFeatures.C_OPTIONS.equals(CustomAssets.str((Map<?, ?>) choice, "kind"))) {
            List<Map<String, Object>> items = CustomAssets.entries((Map<?, ?>) choice, "items");
            if (items.isEmpty()) return "\"" + CustomAssets.str(m, "name") + "\" offers Options but has none yet: add some.";
            String sub = validate(items);
            if (sub != null) return "\"" + CustomAssets.str(m, "name") + "\" options: " + sub;
        }
    }
    return null;
}

// Class Resources: named, unique, and not sharing a name with an ability (both are pools keyed "Class:Name")
static String validateResources(List<Map<String, Object>> resources, List<Map<String, Object>> features, Set<String> taken) {
    Set<String> names = new HashSet<>();
    Set<String> abilities = new HashSet<>();
    for (Map<String, Object> m : features) abilities.add(CustomAssets.str(m, "name").trim().toLowerCase());
    for (Map<String, Object> r : resources) {
        String n = CustomAssets.str(r, "name").trim();
        if (n.isEmpty()) return "Give every Class Resource a name.";
        String k = n.toLowerCase();
        if (!names.add(k) || taken.contains(k)) return "Two Class Resources are named \"" + n + "\".";
        if (abilities.contains(k)) return "The Class Resource \"" + n + "\" has the same name as an ability: rename one of them.";
    }
    return null;
}

// A list of abilities each labelled with its level (subclasses, standalone Subclass assets)
static UI build(List<Map<String, Object>> initial) {
    return buildList(initial, FREE, null, null);
}

static UI build(List<Map<String, Object>> initial, Supplier<List<String>> extraNames, Runnable onChange) {
    return buildList(initial, FREE, extraNames, onChange);
}

// The options of an Options choice (each one a feature of its own, without a level)
static UI buildOptions(List<Map<String, Object>> initial) {
    return buildList(initial, OPTIONS, null, null);
}

private static UI buildList(List<Map<String, Object>> initial, int mode, Supplier<List<String>> extraNames, Runnable onChange) {
    JPanel outer = new JPanel();
    outer.setLayout(new BoxLayout(outer, BoxLayout.Y_AXIS));
    outer.setOpaque(false);
    JPanel rows = new JPanel();
    rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
    rows.setOpaque(false);
    rows.setAlignmentX(Component.LEFT_ALIGNMENT);
    List<Card> cards = new ArrayList<>();
    JLabel empty = muted(mode == OPTIONS ? "No options yet. Each option is a small feature of its own: add one."
            : "No abilities yet. Add one, or copy an official one to start from.");

    Runnable[] relayout = new Runnable[1];
    relayout[0] = () -> {
        rows.removeAll();
        if (cards.isEmpty()) rows.add(empty);
        for (Card c : cards) {
            rows.add(c.panel);
            rows.add(Box.createRigidArea(new Dimension(0, 6)));
        }
        rows.revalidate();
        rows.repaint();
    };
    Supplier<List<String>> names = () -> {
        List<String> out = new ArrayList<>();
        for (Card c : cards) {
            String n = c.name.getText().trim();
            if (!n.isEmpty() && !out.contains(n)) out.add(n);
        }
        if (extraNames != null) for (String n : extraNames.get()) if (!out.contains(n)) out.add(n);
        return out;
    };
    java.util.function.BiConsumer<Map<String, Object>, Boolean> add = (m, expanded) -> {
        Card[] self = new Card[1];
        self[0] = new Card(m, mode, CustomAssets.intVal(m, "level", 1), names, expanded, () -> {
            cards.remove(self[0]);
            relayout[0].run();
            if (onChange != null) onChange.run();
        });
        cards.add(self[0]);
        relayout[0].run();
        if (onChange != null) onChange.run();
    };
    List<Map<String, Object>> sorted = new ArrayList<>(initial);
    if (mode == FREE) sorted.sort(Comparator.comparingInt(m -> CustomAssets.intVal(m, "level", 1)));
    for (Map<String, Object> m : sorted) {
        Card[] self = new Card[1];
        self[0] = new Card(m, mode, CustomAssets.intVal(m, "level", 1), names, false, () -> {
            cards.remove(self[0]);
            relayout[0].run();
            if (onChange != null) onChange.run();
        });
        cards.add(self[0]);
    }
    relayout[0].run();

    JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    btns.setOpaque(false);
    btns.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton addBtn = App.overlayButton(mode == OPTIONS ? "+ Add option" : "+ Add ability", false);
    addBtn.addActionListener(e -> {
        int next = 1;
        for (Card c : cards) next = Math.max(next, c.level());
        int lv = next;
        if (mode == OPTIONS) add.accept(blank(lv, ClassFeatures.K_FEATURE), true);
        else showAddMenu(addBtn, lv, false, m -> add.accept(m, true));
    });
    btns.add(addBtn);
    if (mode != OPTIONS) {
        JButton copy = App.overlayButton("Copy an official ability…", false);
        copy.setToolTipText("Start from any official class or subclass ability and change any part of it");
        copy.addActionListener(e -> showOfficialPicker(copy, m -> add.accept(m, true)));
        btns.add(copy);
    }
    outer.add(rows);
    outer.add(Box.createRigidArea(new Dimension(0, 6)));
    outer.add(btns);
    UI ui = new UI();
    ui.component = outer;
    ui.value = () -> {
        List<Object> out = new ArrayList<>();
        for (Card c : cards) out.add(c.read());
        return out;
    };
    return ui;
}

// The Levels tab: one section per class level 1-20, each with its abilities and an "Add ability" button
static UI buildLevels(List<Map<String, Object>> initial, Runnable onChange) {
    JPanel outer = new JPanel();
    outer.setLayout(new BoxLayout(outer, BoxLayout.Y_AXIS));
    outer.setOpaque(false);
    List<List<Card>> perLevel = new ArrayList<>();
    List<JPanel> holders = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
        perLevel.add(new ArrayList<>());
        JPanel h = new JPanel();
        h.setLayout(new BoxLayout(h, BoxLayout.Y_AXIS));
        h.setOpaque(false);
        h.setAlignmentX(Component.LEFT_ALIGNMENT);
        holders.add(h);
    }
    Supplier<List<String>> names = () -> {
        List<String> out = new ArrayList<>();
        for (List<Card> l : perLevel) for (Card c : l) {
            String n = c.name.getText().trim();
            if (!n.isEmpty() && !out.contains(n)) out.add(n);
        }
        return out;
    };
    java.util.function.IntConsumer layoutLevel = lv -> {
        JPanel h = holders.get(lv - 1);
        h.removeAll();
        for (Card c : perLevel.get(lv - 1)) {
            h.add(c.panel);
            h.add(Box.createRigidArea(new Dimension(0, 5)));
        }
        if (perLevel.get(lv - 1).isEmpty()) {
            JLabel none = muted("Nothing at this level.");
            none.setBorder(new EmptyBorder(2, 4, 4, 0));
            h.add(none);
        }
        h.revalidate();
        h.repaint();
    };
    java.util.function.BiFunction<Map<String, Object>, Boolean, Card> make = (m, expanded) -> {
        int lv = Math.max(1, Math.min(20, CustomAssets.intVal(m, "level", 1)));
        Card[] self = new Card[1];
        self[0] = new Card(m, LEVELS, lv, names, expanded, () -> {
            perLevel.get(self[0].level() - 1).remove(self[0]);
            layoutLevel.accept(self[0].level());
            if (onChange != null) onChange.run();
        });
        perLevel.get(lv - 1).add(self[0]);
        return self[0];
    };
    for (Map<String, Object> m : initial) make.apply(m, false);

    for (int lv = 1; lv <= 20; lv++) {
        final int L = lv;
        JPanel sec = new JPanel(new BorderLayout(0, 4));
        sec.setOpaque(false);
        sec.setAlignmentX(Component.LEFT_ALIGNMENT);
        sec.setBorder(new EmptyBorder(8, 0, 6, 0));
        JPanel head = new JPanel(new BorderLayout(8, 0));
        head.setOpaque(false);
        head.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, App.SHEET_BORDER));
        JLabel title = new JLabel("LEVEL " + lv);
        title.setForeground(App.GOLD);
        title.setFont(new Font("SansSerif", Font.BOLD, 14));
        JLabel pb = muted("Proficiency Bonus +" + GameData.proficiencyBonus(lv));
        pb.setFont(new Font("SansSerif", Font.PLAIN, 11));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 2));
        left.setOpaque(false);
        left.add(title);
        left.add(pb);
        head.add(left, BorderLayout.WEST);
        JButton addBtn = Tokens.smallButton("+ Add ability", "Add a feature, an ASI / Feat, a Magic List Unlock or the Subclass Choice at level " + lv);
        addBtn.addActionListener(e -> showAddMenu(addBtn, L, true, m -> {
            m.put("level", L);
            make.apply(m, true);
            layoutLevel.accept(L);
            if (onChange != null) onChange.run();
        }));
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 2));
        right.setOpaque(false);
        right.add(addBtn);
        head.add(right, BorderLayout.EAST);
        head.setMaximumSize(new Dimension(760, 36));
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        sec.add(head, BorderLayout.NORTH);
        sec.add(holders.get(lv - 1), BorderLayout.CENTER);
        sec.setMaximumSize(new Dimension(760, Integer.MAX_VALUE));
        outer.add(sec);
        layoutLevel.accept(lv);
    }
    UI ui = new UI();
    ui.component = outer;
    ui.value = () -> {
        List<Object> out = new ArrayList<>();
        for (List<Card> l : perLevel) for (Card c : l) out.add(c.read());
        return out;
    };
    return ui;
}

// A new ability of a kind, with sensible defaults
static Map<String, Object> blank(int level, String kind) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("level", level);
    if (!ClassFeatures.K_FEATURE.equals(kind)) m.put("kind", kind);
    switch (kind) {
        case ClassFeatures.K_ASI:
            m.put("name", level == 19 ? "Epic Boon" : "Ability Score Improvement");
            m.put("description", level == 19 ? "You gain an Epic Boon feat or another feat of your choice."
                    : "Increase one ability score by 2 or two scores by 1 (max 20), or take a feat you qualify for.");
            if (level == 19) m.put("epic", true);
            break;
        case ClassFeatures.K_LIST:
            m.put("name", "Spell List");
            m.put("description", "");
            m.put("list", "");
            m.put("listMode", ClassFeatures.L_CHOOSE);
            break;
        case ClassFeatures.K_SUBCLASS:
            m.put("name", "Subclass");
            m.put("description", "You choose a subclass. Its features are gained at the levels it lists.");
            break;
        default:
            m.put("name", "");
            m.put("description", "");
            Map<String, Object> u = new LinkedHashMap<>();
            u.put("limited", false);
            m.put("uses", u);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("type", FeatureSchema.D_PERM);
            d.put("concentration", false);
            d.put("endsEarly", false);
            m.put("duration", d);
            m.put("activations", new ArrayList<Object>(Collections.singletonList(FeatureSchema.entry(FeatureSchema.A_PASSIVE))));
            m.put("magical", false);
            m.put("condition", new ArrayList<>());
            m.put("effects", new ArrayList<>());
            return m;
    }
    m.put("activation", ClassFeatures.PASSIVE);
    return m;
}

// "Add ability" overlay: what kind of ability to add (or a copy of an official one)
private static void showAddMenu(Component anchor, int level, boolean levelsTab, java.util.function.Consumer<Map<String, Object>> onPick) {
    JPanel list = new JPanel();
    list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
    list.setOpaque(false);
    Runnable[] close = new Runnable[1];
    String[][] kinds = {
            {ClassFeatures.K_FEATURE, "An ability built from rows: uses, duration, activations, magical, a condition and effects (plus an optional choice)."},
            {ClassFeatures.K_ASI, "An Ability Score Improvement or feat (tick Epic Boon for level 19). Level up offers the choice at this level."},
            {ClassFeatures.K_SUBCLASS, "The level the subclass is chosen at. Adds the Subclasses tab, where you build the subclasses."}};
    for (String[] k : kinds) {
        JButton b = App.overlayButton("", false);
        b.setHorizontalAlignment(SwingConstants.LEFT);
        b.setText("<html><div style='width:350px'><b>" + App.escapeHtml(k[0]) + "</b><br><span style='color:#aaa5a0; font-size:9px'>" + App.escapeHtml(k[1]) + "</span></div></html>");
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.setMaximumSize(new Dimension(520, b.getPreferredSize().height));
        b.addActionListener(e -> {
            close[0].run();
            onPick.accept(blank(level, k[0]));
        });
        list.add(b);
        list.add(Box.createRigidArea(new Dimension(0, 5)));
    }
    JButton copy = App.overlayButton("Copy an official ability…", false);
    copy.setAlignmentX(Component.LEFT_ALIGNMENT);
    copy.addActionListener(e -> {
        close[0].run();
        showOfficialPicker(anchor, m -> {
            m.put("level", level);
            onPick.accept(m);
        });
    });
    list.add(copy);
    list.setPreferredSize(new Dimension(540, list.getPreferredSize().height));
    close[0] = App.showSheetOverlay(anchor, "Add an ability" + (levelsTab ? " at level " + level : ""), list, null);
}

// Every official class and subclass ability, searchable: picking one adds a copy of its JSON
private static void showOfficialPicker(Component anchor, java.util.function.Consumer<Map<String, Object>> onPick) {
    List<Object[]> all = new ArrayList<>(); // {owner label, Feature}
    for (Map<String, Object> c : ClassData.officialClasses()) {
        String cn = CustomAssets.str(c, "name");
        for (ClassFeatures.Feature f : ClassFeatures.fromAsset(c)) all.add(new Object[]{cn, f});
        for (Object o : ClassData.listOf(c.get("subclasses"))) {
            if (!(o instanceof Map)) continue;
            String sn = CustomAssets.str((Map<?, ?>) o, "name");
            for (ClassFeatures.Feature f : ClassFeatures.fromAsset(ClassData.castMap(o))) all.add(new Object[]{cn + " · " + sn, f});
        }
    }
    JPanel box = new JPanel(new BorderLayout(0, 8));
    box.setOpaque(false);
    JTextField search = new JTextField();
    App.styleTextField(search);
    search.setToolTipText("Filter by name, class or subclass");
    JPanel top = new JPanel(new BorderLayout(6, 0));
    top.setOpaque(false);
    top.add(muted("Filter"), BorderLayout.WEST);
    top.add(search, BorderLayout.CENTER);
    box.add(top, BorderLayout.NORTH);
    JPanel list = new JPanel();
    list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
    list.setOpaque(false);
    Runnable[] close = new Runnable[1];
    Runnable fill = () -> {
        list.removeAll();
        String q = search.getText().trim().toLowerCase();
        int shown = 0;
        for (Object[] p : all) {
            ClassFeatures.Feature f = (ClassFeatures.Feature) p[1];
            String owner = (String) p[0];
            if (!q.isEmpty() && !(f.name + " " + owner + " " + f.kind).toLowerCase().contains(q)) continue;
            if (shown++ >= 80) break;
            JButton b = App.overlayButton("", false);
            b.setHorizontalAlignment(SwingConstants.LEFT);
            String sum = ClassFeatures.summary(f);
            b.setText("<html><b>" + App.escapeHtml(f.name) + "</b> <span style='color:#aaa5a0'>· " + App.escapeHtml(owner) + " " + f.level + "</span>"
                    + (sum.isEmpty() ? "" : "<br><span style='color:#aaa5a0; font-size:9px'>" + App.escapeHtml(CustomAssets.snippet(sum, 110)) + "</span>") + "</html>");
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            b.setMaximumSize(new Dimension(580, 60));
            b.addActionListener(e -> {
                close[0].run();
                onPick.accept(CustomAssets.deepCopy(f.json));
            });
            list.add(b);
            list.add(Box.createRigidArea(new Dimension(0, 4)));
        }
        if (shown == 0) list.add(muted("Nothing matches."));
        list.revalidate();
        list.repaint();
    };
    javax.swing.Timer t = new javax.swing.Timer(150, e -> fill.run());
    t.setRepeats(false);
    search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
        public void insertUpdate(javax.swing.event.DocumentEvent e) { t.restart(); }
        public void removeUpdate(javax.swing.event.DocumentEvent e) { t.restart(); }
        public void changedUpdate(javax.swing.event.DocumentEvent e) { t.restart(); }
    });
    fill.run();
    JScrollPane sp = new JScrollPane(list);
    App.applyDarkScrollBar(sp);
    sp.setBorder(null);
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setPreferredSize(new Dimension(620, 440));
    box.add(sp, BorderLayout.CENTER);
    close[0] = App.showSheetOverlay(anchor, "Copy an official ability", box, null);
    SwingUtilities.invokeLater(search::requestFocusInWindow);
}

// ===============================================================
// One ability
// ===============================================================
private static final String[] LEVEL_NAMES = new String[20];
static {
    for (int i = 0; i < 20; i++) LEVEL_NAMES[i] = "Level " + (i + 1);
}

private static final class Card {
    final JPanel panel = new JPanel(new BorderLayout(0, 4));
    final int mode;
    final Map<String, Object> orig;
    final String kind;
    final int fixedLevel;
    final JTextField name;
    final JComboBox<String> levelCombo;
    final JLabel summary = new JLabel();
    final JPanel bodyHolder = new JPanel(new BorderLayout());
    final Supplier<List<String>> names;
    final Runnable onRemove;
    boolean built;
    // built on first open
    JTextArea desc;
    FeatureRows.Body body;
    final List<Part> parts = new ArrayList<>();
    JCheckBox epic;
    JComboBox<String> list, listMode;
    JSpinner spellLevel;
    OptAmount freeCasts;

    Card(Map<String, Object> m, int mode, int level, Supplier<List<String>> names, boolean expanded, Runnable onRemove) {
        this.mode = mode;
        this.orig = m;
        this.names = names;
        this.onRemove = onRemove;
        this.fixedLevel = Math.max(1, Math.min(20, level));
        ClassFeatures.Feature f = ClassFeatures.parse(m);
        this.kind = mode == OPTIONS ? ClassFeatures.K_FEATURE : f.kind;
        panel.setBackground(App.SHEET_CARD);
        Color edge = ClassFeatures.K_ASI.equals(kind) ? new Color(120, 170, 230) : ClassFeatures.K_LIST.equals(kind) ? new Color(170, 120, 220)
                : ClassFeatures.K_SUBCLASS.equals(kind) ? new Color(110, 190, 120) : App.GOLD;
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), BorderFactory.createMatteBorder(0, 3, 0, 0, edge)),
                new EmptyBorder(6, 10, 6, 8)));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.setMaximumSize(new Dimension(740, Integer.MAX_VALUE));

        name = AssetLibraryPanel.textField(f.name, "Ability name (flavor)");
        name.setColumns(16);
        levelCombo = combo(LEVEL_NAMES);
        levelCombo.setSelectedIndex(fixedLevel - 1);
        levelCombo.setToolTipText("The class level this is gained at");

        JPanel head = new JPanel(new BorderLayout(8, 0));
        head.setOpaque(false);
        JLabel kindLbl = new JLabel(kind.toUpperCase());
        kindLbl.setForeground(edge);
        kindLbl.setFont(new Font("SansSerif", Font.BOLD, 10));
        JPanel west = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        west.setOpaque(false);
        west.add(kindLbl);
        if (mode == FREE) west.add(levelCombo);
        head.add(west, BorderLayout.WEST);
        head.add(name, BorderLayout.CENTER);
        JButton toggle = Tokens.smallButton(expanded ? "Hide" : "Edit", "Show or hide this ability's rules");
        JButton remove = AssetLibraryPanel.iconButton("✕", "Remove this ability", () -> { if (this.onRemove != null) this.onRemove.run(); });
        JPanel hb = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        hb.setOpaque(false);
        hb.add(toggle);
        hb.add(remove);
        head.add(hb, BorderLayout.EAST);
        panel.add(head, BorderLayout.NORTH);

        JPanel center = new JPanel();
        center.setLayout(new BoxLayout(center, BoxLayout.Y_AXIS));
        center.setOpaque(false);
        summary.setForeground(App.TEXT_MUTED);
        summary.setFont(new Font("SansSerif", Font.PLAIN, 12));
        summary.setAlignmentX(Component.LEFT_ALIGNMENT);
        center.add(summary);
        bodyHolder.setOpaque(false);
        bodyHolder.setAlignmentX(Component.LEFT_ALIGNMENT);
        bodyHolder.setVisible(false);
        center.add(bodyHolder);
        panel.add(center, BorderLayout.CENTER);
        refreshSummary();
        toggle.addActionListener(e -> {
            if (!built) build();
            bodyHolder.setVisible(!bodyHolder.isVisible());
            toggle.setText(bodyHolder.isVisible() ? "Hide" : "Edit");
            refreshSummary();
            panel.revalidate();
            panel.repaint();
        });
        if (expanded) {
            build();
            bodyHolder.setVisible(true);
        }
    }

    int level() {
        return mode == FREE ? levelCombo.getSelectedIndex() + 1 : fixedLevel;
    }

    void refreshSummary() {
        ClassFeatures.Feature now = ClassFeatures.parse(read());
        String s = ClassFeatures.summary(now);
        if (s.isEmpty()) s = now.description.isEmpty() ? "Passive · no rules (a text-only feature)." : CustomAssets.snippet(now.description, 120);
        summary.setText("<html><div style='width:560px'>" + App.escapeHtml(s) + "</div></html>");
    }

    // The ability's controls, built the first time the card opens
    void build() {
        built = true;
        ClassFeatures.Feature f = ClassFeatures.parse(orig);
        JPanel details = new JPanel();
        details.setLayout(new BoxLayout(details, BoxLayout.Y_AXIS));
        details.setOpaque(false);
        details.add(caption("Description (flavor text, shown on the sheet)"));
        desc = AssetLibraryPanel.textArea(f.description, 3);
        JScrollPane ds = AssetLibraryPanel.areaScroll(desc, 660);
        ds.setAlignmentX(Component.LEFT_ALIGNMENT);
        details.add(ds);
        details.add(Box.createRigidArea(new Dimension(0, 6)));
        switch (kind) {
            case ClassFeatures.K_ASI:
                epic = check("Epic Boon (an Epic Boon feat, scores up to 30) instead of a regular ASI / feat");
                epic.setSelected(f.epic);
                details.add(row(epic, help("Level up offers the choice at this class level: +2 / +1 +1 to ability scores, or a feat.")));
                break;
            case ClassFeatures.K_LIST: {
                List<String> lists = new ArrayList<>();
                lists.add("");
                lists.addAll(ClassData.listNames());
                if (!f.list.isEmpty() && !lists.contains(f.list)) lists.add(f.list);
                list = combo(lists.toArray(new String[0]));
                list.setSelectedItem(f.list);
                list.setRenderer(new DefaultListCellRenderer() {
                    @Override
                    public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean foc) {
                        return super.getListCellRendererComponent(l, v == null || "".equals(v) ? "(spells tagged with this class)" : v, i, sel, foc);
                    }
                });
                list.setMaximumRowCount(16);
                listMode = combo(ClassFeatures.LIST_MODES);
                listMode.setSelectedItem(f.listMode);
                spellLevel = AssetLibraryPanel.spinner(f.spellLevel, 1, 9);
                JPanel slRow = row(muted("Spell level"), spellLevel, help("Mystic Arcanum: the player picks one spell of this level from the class's lists."));
                freeCasts = new OptAmount("Cast its spells without a slot this many times per Long Rest (Favored Enemy, Paladin's Smite)", f.freeCasts, ClassFeatures.Amount.fixed(1));
                details.add(row(muted("List"), list, help("Lists live in the Asset Library's Lists category (official class and subclass lists are there, and you can make your own).")));
                details.add(row(muted("How it's used"), listMode, help("Choose from: the class prepares / learns its spells from this list. "
                        + "Always prepared: its spells of levels the class can cast are always prepared (subclass spells). One spell of a set level: Mystic Arcanum.")));
                details.add(slRow);
                details.add(freeCasts.panel);
                Runnable sync = () -> {
                    slRow.setVisible(ClassFeatures.L_ARCANUM.equals(listMode.getSelectedItem()));
                    freeCasts.panel.setVisible(ClassFeatures.L_ALWAYS.equals(listMode.getSelectedItem()));
                    details.revalidate();
                };
                listMode.addActionListener(e -> sync.run());
                sync.run();
                break;
            }
            case ClassFeatures.K_SUBCLASS:
                details.add(row(muted("Characters choose a subclass at this class level."),
                        help("Build the subclasses in the class editor's Subclasses tab. Each subclass lists the levels its features arrive at.")));
                break;
            default:
                body = new FeatureRows.Body(FeatureSchema.isV2(orig) ? FeatureSchema.map(orig) : FeatureSchema.upgrade(orig), names);
                details.add(body.panel);
                parts.add(new ChoicePart(f));
                for (Part p : parts) details.add(p.panel);
        }
        bodyHolder.add(details, BorderLayout.CENTER);
    }

    Map<String, Object> read() {
        if (!built) {
            Map<String, Object> out = ClassFeatures.K_FEATURE.equals(kind) && !FeatureSchema.isV2(orig) ? FeatureSchema.upgrade(orig) : CustomAssets.deepCopy(orig);
            out.put("name", name.getText().trim());
            if (mode != OPTIONS) out.put("level", level());
            else out.remove("level");
            return out;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (mode != OPTIONS) out.put("level", level());
        if (!ClassFeatures.K_FEATURE.equals(kind)) out.put("kind", kind);
        out.put("name", name.getText().trim());
        out.put("description", desc.getText().trim());
        switch (kind) {
            case ClassFeatures.K_ASI:
                out.put("activation", ClassFeatures.PASSIVE);
                if (epic.isSelected()) out.put("epic", true);
                break;
            case ClassFeatures.K_LIST: {
                out.put("activation", ClassFeatures.PASSIVE);
                Object l = list.getSelectedItem();
                out.put("list", l == null ? "" : String.valueOf(l));
                String lm = String.valueOf(listMode.getSelectedItem());
                out.put("listMode", lm);
                if (ClassFeatures.L_ARCANUM.equals(lm)) out.put("spellLevel", spellLevel.getValue());
                if (ClassFeatures.L_ALWAYS.equals(lm) && freeCasts.on()) out.put("freeCasts", freeCasts.value().toJson());
                break;
            }
            case ClassFeatures.K_SUBCLASS:
                out.put("activation", ClassFeatures.PASSIVE);
                break;
            default:
                body.write(out);
                for (Part p : parts) if (p.on.isSelected()) p.write(out);
        }
        return out;
    }
}

// ===============================================================
// Parts: a checkbox header, then its controls (shown while ticked)
// ===============================================================
private abstract static class Part {
    final JPanel panel = new JPanel(new BorderLayout(0, 4));
    final JCheckBox on;
    final JPanel body = new JPanel();

    Part(String title, String tip, boolean enabled) {
        panel.setOpaque(true);
        panel.setBackground(App.SHEET_ROW_ALT);
        panel.setBorder(BorderFactory.createCompoundBorder(new EmptyBorder(6, 0, 0, 0),
                BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), new EmptyBorder(4, 8, 6, 8))));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.setMaximumSize(new Dimension(680, Integer.MAX_VALUE));
        on = new JCheckBox(title, enabled);
        on.setOpaque(false);
        on.setForeground(App.GOLD);
        on.setFont(new Font("SansSerif", Font.BOLD, 13));
        on.setToolTipText(tip);
        on.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        panel.add(on, BorderLayout.NORTH);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setOpaque(false);
        panel.add(body, BorderLayout.CENTER);
        body.setVisible(enabled);
        on.addActionListener(e -> {
            body.setVisible(on.isSelected());
            panel.revalidate();
            panel.repaint();
        });
    }

    void add(JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(c);
    }

    abstract void write(Map<String, Object> out);
}

private static final class ChoicePart extends Part {
    final JComboBox<String> kind = combo(ClassFeatures.CHOICE_KINDS);
    final AmountUI count;
    final JPanel optsHolder = new JPanel(new BorderLayout());
    final JLabel optsCaption = caption("Limit to these options (none ticked = all)");
    MultiUI opts;
    // Options: each option is a small feature of its own
    final JPanel itemsPanel = new JPanel(new BorderLayout());
    final UI items;
    // creature forms (Wild Shape): allowed types, max CR by class level, Fly Speed from a level
    final JPanel formPanel = new JPanel();
    final MultiUI formTypes;
    final CrUI maxCr;
    final JSpinner flyFrom;
    // Options: picked on the sheet, or each time the feature is used in combat (with an optional change at each turn start)
    final JComboBox<String> pickWhen = combo(FeatureSchema.PICK_WHEN);
    final JCheckBox repick = check("The pick can change at the start of each of the owner's turns while it lasts, from class level");
    final JSpinner repickLevel;
    final JPanel pickPanel = new JPanel();

    ChoicePart(ClassFeatures.Feature f) {
        super("Choice", "Something the player picks (Options you define here, Expertise, a Fighting Style, Metamagic, Wild Shape forms...)", !ClassFeatures.C_NONE.equals(f.choiceKind));
        kind.setSelectedItem(f.choiceKind);
        count = new AmountUI(f.choiceCount != null ? f.choiceCount : ClassFeatures.Amount.fixed(1), false);
        optsHolder.setOpaque(false);
        optsHolder.setAlignmentX(Component.LEFT_ALIGNMENT);
        List<Map<String, Object>> itemJson = new ArrayList<>();
        for (ClassFeatures.Feature it : f.items) itemJson.add(it.json);
        items = buildOptions(itemJson);
        itemsPanel.setOpaque(false);
        itemsPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        itemsPanel.setBorder(new EmptyBorder(4, 12, 4, 0));
        itemsPanel.add(items.component, BorderLayout.CENTER);
        formTypes = new MultiUI(Arrays.asList(CustomAssets.CREATURE_TYPES), f.formTypes.isEmpty() && f.maxCr == null ? Collections.singletonList("Beast") : f.formTypes, 4);
        maxCr = new CrUI(f.maxCr != null ? f.maxCr : ClassFeatures.Amount.fixed(ClassFeatures.crIndex("1/4")));
        flyFrom = AssetLibraryPanel.spinner(f.flyFrom, 0, 21);
        pickWhen.setSelectedItem(f.pickUse ? FeatureSchema.PICK_USE : FeatureSchema.PICK_SHEET);
        repick.setSelected(f.repickLevel > 0);
        repickLevel = AssetLibraryPanel.spinner(Math.max(1, f.repickLevel), 1, 20);
        pickPanel.setLayout(new BoxLayout(pickPanel, BoxLayout.Y_AXIS));
        pickPanel.setOpaque(false);
        pickPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        pickPanel.add(row(muted("Chosen"), pickWhen, help("Each time the feature is used: Combat asks which option when it's used (Starry Form's constellation), and every option is available; the sheet doesn't ask.")));
        pickPanel.add(row(repick, repickLevel));
        formPanel.setLayout(new BoxLayout(formPanel, BoxLayout.Y_AXIS));
        formPanel.setOpaque(false);
        formPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        formPanel.add(caption("Forms of these creature types (none ticked = any)"));
        formPanel.add(formTypes.panel);
        formPanel.add(row(muted("Highest CR"), maxCr.panel));
        formPanel.add(row(muted("Forms with a Fly Speed from class level"), flyFrom, help("0 = always allowed, 21 = never. Wild Shape: 8.")));
        add(row(muted("The player chooses"), kind));
        add(row(muted("How many"), count.panel));
        add(pickPanel);
        add(itemsPanel);
        add(formPanel);
        add(optsCaption);
        add(optsHolder);
        List<String> initial = new ArrayList<>(f.choiceOptions);
        Runnable rebuild = () -> {
            String k = String.valueOf(kind.getSelectedItem());
            boolean forms = ClassFeatures.C_FORM.equals(k), options = ClassFeatures.C_OPTIONS.equals(k);
            formPanel.setVisible(forms);
            itemsPanel.setVisible(options);
            pickPanel.setVisible(options);
            // forms are limited by type / CR / Fly Speed instead of a list of a hundred creatures; Options define their own
            optsCaption.setVisible(!forms && !options);
            optsHolder.setVisible(!forms && !options);
            List<String> keep = opts == null ? initial : opts.value();
            opts = new MultiUI(forms || options ? Collections.<String>emptyList() : ClassFeatures.allOptionsFor(k), keep, 3);
            optsHolder.removeAll();
            optsHolder.add(opts.panel, BorderLayout.CENTER);
            optsHolder.revalidate();
            optsHolder.repaint();
        };
        kind.addActionListener(e -> rebuild.run());
        rebuild.run();
    }

    void write(Map<String, Object> out) {
        Map<String, Object> e = new LinkedHashMap<>();
        String k = String.valueOf(kind.getSelectedItem());
        e.put("kind", k);
        e.put("count", count.value().toJson());
        if (ClassFeatures.C_OPTIONS.equals(k)) {
            e.put("items", items.value.get());
            if (FeatureSchema.PICK_USE.equals(pickWhen.getSelectedItem())) {
                e.put("pickWhen", FeatureSchema.PICK_USE);
                if (repick.isSelected()) {
                    e.put("repick", "Turn Start");
                    e.put("repickLevel", repickLevel.getValue());
                }
            }
        }
        else if (opts != null && !opts.value().isEmpty()) e.put("options", new ArrayList<Object>(opts.value()));
        if (ClassFeatures.C_FORM.equals(k)) {
            e.put("formTypes", new ArrayList<Object>(formTypes.value()));
            e.put("maxCr", maxCr.value().toJson());
            e.put("flyFrom", flyFrom.getValue());
        }
        out.put("choice", e);
    }
}

// A challenge rating limit: one CR, or one per class level (stored as indexes into CustomAssets.CHALLENGE_RATINGS)
static final class CrUI {
    final JPanel panel = new JPanel();
    final JComboBox<String> kind = combo(ClassFeatures.A_FIXED, ClassFeatures.A_TABLE);
    final JComboBox<String> fixed = combo(CustomAssets.CHALLENGE_RATINGS);
    final List<JComboBox<String>> table = new ArrayList<>();

    CrUI(ClassFeatures.Amount a) {
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        boolean tbl = ClassFeatures.A_TABLE.equals(a.kind);
        kind.setSelectedItem(tbl ? ClassFeatures.A_TABLE : ClassFeatures.A_FIXED);
        fixed.setSelectedIndex(clamp(a.value));
        JPanel grid = new JPanel(new GridLayout(8, 5, 3, 2));
        grid.setOpaque(false);
        for (int i = 0; i < 20; i++) {
            JComboBox<String> c = combo(CustomAssets.CHALLENGE_RATINGS);
            c.setSelectedIndex(clamp(tbl ? a.table[i] : a.value));
            c.setToolTipText("At class level " + (i + 1));
            c.setPreferredSize(new Dimension(58, 26));
            table.add(c);
        }
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 5; c++) {
                JLabel l = new JLabel("Lv " + (r * 5 + c + 1), SwingConstants.CENTER);
                l.setForeground(App.TEXT_MUTED);
                l.setFont(new Font("SansSerif", Font.PLAIN, 10));
                grid.add(l);
            }
            for (int c = 0; c < 5; c++) grid.add(table.get(r * 5 + c));
        }
        grid.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(row(kind, fixed));
        panel.add(grid);
        Runnable sync = () -> {
            boolean t = ClassFeatures.A_TABLE.equals(kind.getSelectedItem());
            fixed.setVisible(!t);
            grid.setVisible(t);
            panel.revalidate();
        };
        kind.addActionListener(e -> sync.run());
        sync.run();
    }

    private static int clamp(int i) {
        return Math.max(0, Math.min(CustomAssets.CHALLENGE_RATINGS.length - 1, i));
    }

    ClassFeatures.Amount value() {
        ClassFeatures.Amount a = new ClassFeatures.Amount();
        a.kind = String.valueOf(kind.getSelectedItem());
        a.value = fixed.getSelectedIndex();
        for (int i = 0; i < 20; i++) a.table[i] = table.get(i).getSelectedIndex();
        return a;
    }
}

// ===============================================================
// Value widgets
// ===============================================================
// An Amount: fixed number, Proficiency Bonus, ability modifier, class level (× N), half class level, or a per-level table
static final class AmountUI {
    final JPanel panel = new JPanel();
    final JComboBox<String> kind = combo(ClassFeatures.AMOUNTS);
    final JSpinner value, mult;
    final JComboBox<String> ability = combo(ClassFeatures.ABILITIES);
    final JSpinner[] table = new JSpinner[20];
    final JPanel tablePanel = new JPanel(new GridLayout(8, 5, 3, 2));
    final boolean die;
    final JComboBox<String> dieCombo;

    AmountUI(ClassFeatures.Amount a, boolean die) {
        this.die = die;
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        kind.setSelectedItem(a.kind);
        value = AssetLibraryPanel.spinner(a.value, -50, 500);
        value.setPreferredSize(new Dimension(70, 30));
        mult = AssetLibraryPanel.spinner(a.mult, 1, 20);
        mult.setPreferredSize(new Dimension(60, 30));
        ability.setSelectedItem(a.ability);
        String[] dies = new String[ClassFeatures.DIE_SIZES.length];
        for (int i = 0; i < dies.length; i++) dies[i] = "d" + ClassFeatures.DIE_SIZES[i];
        dieCombo = combo(dies);
        dieCombo.setSelectedItem("d" + a.value);
        tablePanel.setOpaque(false);
        for (int i = 0; i < 20; i++) {
            table[i] = AssetLibraryPanel.spinner(a.table[i], -50, 500);
            table[i].setPreferredSize(new Dimension(54, 26));
            table[i].setToolTipText("At class level " + (i + 1));
        }
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 5; c++) {
                JLabel l = new JLabel("Lv " + (r * 5 + c + 1), SwingConstants.CENTER);
                l.setForeground(App.TEXT_MUTED);
                l.setFont(new Font("SansSerif", Font.PLAIN, 10));
                tablePanel.add(l);
            }
            for (int c = 0; c < 5; c++) tablePanel.add(table[r * 5 + c]);
        }
        tablePanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel top = row(kind, die ? dieCombo : value, muted("×"), mult, ability);
        JLabel times = (JLabel) top.getComponent(2);
        panel.add(top);
        panel.add(tablePanel);
        Runnable sync = () -> {
            String k = String.valueOf(kind.getSelectedItem());
            (die ? dieCombo : value).setVisible(ClassFeatures.A_FIXED.equals(k));
            boolean lvl = (ClassFeatures.A_LEVEL.equals(k) || ClassFeatures.A_MOD.equals(k) || ClassFeatures.A_PB.equals(k) || ClassFeatures.A_HALF.equals(k)
                    || ClassFeatures.A_SPEED.equals(k) || ClassFeatures.A_SLOT.equals(k)) && !die; // shows the × multiplier
            times.setVisible(lvl);
            mult.setVisible(lvl);
            ability.setVisible(ClassFeatures.A_MOD.equals(k));
            tablePanel.setVisible(ClassFeatures.A_TABLE.equals(k));
            panel.revalidate();
        };
        kind.addActionListener(e -> sync.run());
        sync.run();
    }

    ClassFeatures.Amount value() {
        ClassFeatures.Amount a = new ClassFeatures.Amount();
        a.kind = String.valueOf(kind.getSelectedItem());
        if (die) {
            String d = String.valueOf(dieCombo.getSelectedItem());
            a.value = Integer.parseInt(d.substring(1));
        } else {
            a.value = (Integer) value.getValue();
        }
        a.mult = (Integer) mult.getValue();
        a.ability = String.valueOf(ability.getSelectedItem());
        for (int i = 0; i < 20; i++) a.table[i] = (Integer) table[i].getValue();
        return a;
    }
}

// Dice: count (an Amount) d die (an Amount) + ability modifier + class level + flat bonus
static final class DiceUI {
    final JPanel panel = new JPanel();
    final AmountUI count, die;
    final JComboBox<String> ability = combo(ClassFeatures.DICE_ABILITIES);
    final JCheckBox level = check("+ class level"), half = check("+ half class level"), pb = check("+ Proficiency Bonus");
    final JSpinner levelMult;
    final JSpinner bonus;

    DiceUI(ClassFeatures.Dice d) {
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        count = new AmountUI(d.count, false);
        die = new AmountUI(d.die, true);
        ability.setSelectedItem(d.ability);
        level.setSelected(d.addLevel);
        levelMult = AssetLibraryPanel.spinner(Math.max(1, d.levelMult), 1, 10);
        levelMult.setPreferredSize(new Dimension(52, 30));
        levelMult.setToolTipText("How many times the class level is added (2 = twice your level)");
        half.setSelected(d.addHalfLevel);
        pb.setSelected(d.addPb);
        bonus = AssetLibraryPanel.spinner(d.bonus, -50, 100);
        bonus.setPreferredSize(new Dimension(64, 30));
        panel.add(row(muted("Number of dice"), count.panel));
        panel.add(row(muted("Die"), die.panel));
        panel.add(row(muted("+ modifier of"), ability, muted("+"), bonus));
        panel.add(row(level, muted("×"), levelMult, half, pb));
    }

    ClassFeatures.Dice value() {
        ClassFeatures.Dice d = new ClassFeatures.Dice();
        d.count = count.value();
        d.die = die.value();
        d.ability = String.valueOf(ability.getSelectedItem());
        d.addLevel = level.isSelected();
        d.levelMult = (Integer) levelMult.getValue();
        d.addHalfLevel = half.isSelected();
        d.addPb = pb.isSelected();
        d.bonus = (Integer) bonus.getValue();
        return d;
    }
}

// An optional Amount (checkbox + amount)
static final class OptAmount {
    final JPanel panel = new JPanel();
    final JCheckBox box;
    final AmountUI amount;

    OptAmount(String label, ClassFeatures.Amount current, ClassFeatures.Amount fallback) {
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        box = check(label);
        box.setSelected(current != null);
        amount = new AmountUI(current != null ? current : fallback, false);
        amount.panel.setVisible(current != null);
        box.addActionListener(e -> {
            amount.panel.setVisible(box.isSelected());
            panel.revalidate();
        });
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        amount.panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        amount.panel.setBorder(new EmptyBorder(0, 22, 0, 0));
        panel.add(box);
        panel.add(amount.panel);
    }

    boolean on() { return box.isSelected(); }
    ClassFeatures.Amount value() { return amount.value(); }
}

// Optional Dice (checkbox + dice)
private static final class OptDice {
    final JPanel panel = new JPanel();
    final JCheckBox box;
    final DiceUI dice;

    OptDice(String label, ClassFeatures.Dice current, ClassFeatures.Dice fallback) {
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        box = check(label);
        box.setSelected(current != null);
        dice = new DiceUI(current != null ? current : fallback);
        dice.panel.setVisible(current != null);
        box.addActionListener(e -> {
            dice.panel.setVisible(box.isSelected());
            panel.revalidate();
        });
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        dice.panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        dice.panel.setBorder(new EmptyBorder(0, 22, 0, 0));
        panel.add(box);
        panel.add(dice.panel);
    }

    boolean on() { return box.isSelected(); }
    ClassFeatures.Dice value() { return dice.value(); }
}

// A grid of checkboxes
private static final class MultiUI {
    final JPanel panel;
    final Map<String, JCheckBox> boxes = new LinkedHashMap<>();

    MultiUI(List<String> options, List<String> selected, int cols) {
        panel = new JPanel(new GridLayout(0, Math.max(1, cols), 6, 0));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (String o : options) {
            JCheckBox b = check(o);
            b.setSelected(selected != null && selected.contains(o));
            boxes.put(o, b);
            panel.add(b);
        }
        panel.setMaximumSize(new Dimension(660, panel.getPreferredSize().height));
    }

    List<String> value() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, JCheckBox> en : boxes.entrySet()) if (en.getValue().isSelected()) out.add(en.getKey());
        return out;
    }
}

// ===============================================================
// Small helpers
// ===============================================================
private static void flag(Map<String, Object> m, String key, JCheckBox b) {
    if (b.isSelected()) m.put(key, true);
}

static JComboBox<String> combo(String... options) {
    JComboBox<String> c = new JComboBox<>(options);
    App.styleCombo(c);
    c.setFont(new Font("SansSerif", Font.PLAIN, 13));
    c.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    c.setMaximumSize(new Dimension(420, 30));
    return c;
}

// The other features' names (refreshed each time the list opens), keeping `current` even before the list loads
static JComboBox<String> namesCombo(Supplier<List<String>> names, String current) {
    JComboBox<String> c = combo();
    c.addItem(current == null ? "" : current);
    c.setSelectedIndex(0);
    c.setPrototypeDisplayValue("Font of Magic: Create Spell Slot");
    c.addPopupMenuListener(new javax.swing.event.PopupMenuListener() {
        public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) {
            Object sel = c.getSelectedItem();
            c.removeAllItems();
            List<String> ns = new ArrayList<>(names.get());
            if (sel != null && !String.valueOf(sel).isEmpty() && !ns.contains(String.valueOf(sel))) ns.add(0, String.valueOf(sel));
            if (ns.isEmpty()) ns.add("");
            for (String n : ns) c.addItem(n);
            c.setSelectedItem(sel == null || String.valueOf(sel).isEmpty() ? ns.get(0) : sel);
        }
        public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) { }
        public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) { }
    });
    return c;
}

static JCheckBox check(String text) {
    JCheckBox b = new JCheckBox(text);
    b.setOpaque(false);
    b.setForeground(App.TEXT_LIGHT);
    b.setFont(new Font("SansSerif", Font.PLAIN, 13));
    b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    b.setAlignmentX(Component.LEFT_ALIGNMENT);
    return b;
}

static JPanel row(JComponent... cs) {
    JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 3)) {
        // follows the contents: parts shown later (a per-level table, dice fields) must not be cut off
        @Override
        public Dimension getMaximumSize() { return new Dimension(680, getPreferredSize().height + 40); }
    };
    p.setOpaque(false);
    p.setAlignmentX(Component.LEFT_ALIGNMENT);
    for (JComponent c : cs) p.add(c);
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
    JLabel l = new JLabel(text);
    l.setForeground(App.TEXT_MUTED);
    l.setFont(new Font("SansSerif", Font.BOLD, 11));
    l.setBorder(new EmptyBorder(6, 0, 2, 0));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    return l;
}

// A small gold "?" that explains a control when clicked
static JLabel help(String text) {
    JLabel l = new JLabel("ⓘ");
    l.setForeground(App.GOLD);
    l.setFont(new Font("SansSerif", Font.BOLD, 14));
    l.setToolTipText("<html><div style='width:300px'>" + App.escapeHtml(text) + "</div></html>");
    App.clickable(l, () -> App.showInfoOverlay(l, "How this works", "Feature builder", text, null));
    return l;
}
}
