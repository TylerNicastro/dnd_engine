import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.function.Supplier;

// The Feature builder (FeatureEditor's card body for an ability of kind "Feature"), one row per part of the schema in
// FeatureSchema: Uses, Duration, Activation, Magical, Condition, Effects. Lists are compact pickers (a button that opens a
// checklist overlay) instead of long checkbox grids; an empty list shows "Select at least one." in red but is allowed
// (the rules read it as "all"). Entries build only their own fields, so a card stays light until it's used.
final class FeatureRows {
private FeatureRows() { }

static final Color RED = new Color(235, 110, 100);
static final int ACT = 0, COND = 1, EFFECT = 2;

// ===============================================================
// Compact multi-select: a button showing the picks; clicking opens a checklist. Values with their own list / number
// ("[X:source]", "[N]", "[CN]") show those controls underneath once picked.
// ===============================================================
static final class Multi {
    final JPanel panel = new JPanel();
    final JButton button = new JButton();
    final JLabel warn = new JLabel("Select at least one.");
    final String title;
    final String[] options;              // fixed options (with markers), or null for a source
    final Supplier<List<String>> source;
    final boolean warnEmpty;
    final List<String> selected = new ArrayList<>();
    final Map<String, Multi> subs = new LinkedHashMap<>();
    final Map<String, JSpinner> nums = new LinkedHashMap<>();
    final Map<String, JComboBox<String>> cmps = new LinkedHashMap<>();
    final JPanel nested = new JPanel();
    final Map<String, Object> init;
    Runnable onChange = () -> { };

    Multi(String title, String[] options, Map<?, ?> init, boolean warnEmpty) {
        this(title, options, null, init, warnEmpty);
    }

    Multi(String title, Supplier<List<String>> source, Map<?, ?> init, boolean warnEmpty) {
        this(title, null, source, init, warnEmpty);
    }

    private Multi(String title, String[] options, Supplier<List<String>> source, Map<?, ?> init, boolean warnEmpty) {
        this.title = title;
        this.options = options;
        this.source = source;
        this.warnEmpty = warnEmpty;
        this.init = FeatureSchema.map(init);
        selected.addAll(CustomAssets.list(this.init, "values"));
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        styleButton(button);
        button.addActionListener(e -> open());
        warn.setForeground(RED);
        warn.setFont(new Font("SansSerif", Font.BOLD, 11));
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        top.setOpaque(false);
        top.setAlignmentX(Component.LEFT_ALIGNMENT);
        top.add(button);
        top.add(warn);
        panel.add(top);
        nested.setLayout(new BoxLayout(nested, BoxLayout.Y_AXIS));
        nested.setOpaque(false);
        nested.setAlignmentX(Component.LEFT_ALIGNMENT);
        nested.setBorder(new EmptyBorder(0, 18, 0, 0));
        panel.add(nested);
        refresh();
    }

    List<String> names() {
        List<String> out = new ArrayList<>();
        if (options != null) for (String o : options) out.add(FeatureSchema.optName(o));
        else out.addAll(source.get());
        for (String s : selected) if (!out.contains(s)) out.add(s); // keep picks that are no longer offered
        return out;
    }

    String marker(String name) {
        if (options == null) return "";
        for (String o : options) if (FeatureSchema.optName(o).equals(name)) return FeatureSchema.parseOpt(o)[0];
        return "";
    }

    void refresh() {
        String text;
        if (selected.isEmpty()) text = "Select…";
        else {
            // as many picks as fit in about 40 characters, then "+N more"
            StringBuilder sb = new StringBuilder();
            int shown = 0;
            for (String v : selected) {
                if (shown > 0 && sb.length() + v.length() > 40) break;
                if (shown > 0) sb.append(", ");
                sb.append(v.length() > 40 ? v.substring(0, 38) + "…" : v);
                shown++;
            }
            text = sb + (shown < selected.size() ? " +" + (selected.size() - shown) + " more" : "");
        }
        button.setText(text + "  ▾");
        button.setToolTipText(selected.isEmpty() ? "Nothing picked: counts as all" : String.join(", ", selected));
        warn.setVisible(warnEmpty && selected.isEmpty());
        nested.removeAll();
        for (String v : selected) {
            String mk = marker(v);
            if (mk.isEmpty()) continue;
            if (mk.startsWith("X:")) {
                Multi m = subs.get(v);
                if (m == null) {
                    String src = mk.substring(2);
                    Map<String, Object> si = new LinkedHashMap<>();
                    si.put("values", FeatureSchema.sub(init, v));
                    m = new Multi(v, () -> FeatureSchema.source(src), si, true);
                    m.onChange = () -> onChange.run();
                    subs.put(v, m);
                }
                nested.add(labelled(v, m.panel));
            } else {
                JSpinner sp = nums.get(v);
                if (sp == null) {
                    sp = AssetLibraryPanel.spinner(FeatureSchema.subNum(init, v, "Area of Effect".equals(v) ? 30 : 1), 0, 9999);
                    sp.setPreferredSize(new Dimension(74, 28));
                    sp.addChangeListener(e -> onChange.run());
                    nums.put(v, sp);
                }
                if (mk.startsWith("CN")) {
                    JComboBox<String> c = cmps.get(v);
                    if (c == null) {
                        c = FeatureEditor.combo(FeatureSchema.CMPS);
                        Object sc = init.get("subCmps");
                        c.setSelectedItem(sc instanceof Map && ((Map<?, ?>) sc).containsKey(v) ? String.valueOf(((Map<?, ?>) sc).get(v)) : ">=");
                        c.addActionListener(e -> onChange.run());
                        cmps.put(v, c);
                    }
                    nested.add(FeatureEditor.row(FeatureEditor.muted(v), c, sp));
                } else {
                    nested.add(FeatureEditor.row(FeatureEditor.muted(v + ("Area of Effect".equals(v) ? " (ft.)" : "")), sp));
                }
            }
        }
        nested.setVisible(nested.getComponentCount() > 0);
        panel.revalidate();
        panel.repaint();
    }

    void open() {
        List<String> all = names();
        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.setOpaque(false);
        JPanel grid = new JPanel(new GridLayout(0, all.size() > 24 ? 3 : all.size() > 8 ? 2 : 1, 10, 0));
        grid.setOpaque(false);
        Map<String, JCheckBox> boxes = new LinkedHashMap<>();
        for (String o : all) {
            String mk = marker(o);
            JCheckBox b = FeatureEditor.check(o + (mk.startsWith("X") ? "  ›" : mk.isEmpty() ? "" : "  #"));
            b.setSelected(selected.contains(o));
            b.addActionListener(e -> {
                selected.clear();
                for (Map.Entry<String, JCheckBox> en : boxes.entrySet()) if (en.getValue().isSelected()) selected.add(en.getKey());
            });
            boxes.put(o, b);
            grid.add(b);
        }
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        top.setOpaque(false);
        JButton allB = Tokens.smallButton("All", "Pick every option");
        JButton noneB = Tokens.smallButton("None", "Clear the picks");
        allB.addActionListener(e -> {
            for (JCheckBox b : boxes.values()) b.setSelected(true);
            selected.clear();
            selected.addAll(boxes.keySet());
        });
        noneB.addActionListener(e -> {
            for (JCheckBox b : boxes.values()) b.setSelected(false);
            selected.clear();
        });
        top.add(allB);
        top.add(noneB);
        if (all.size() > 30) { // long asset lists get a filter
            JTextField filter = AssetLibraryPanel.textField("", "Filter…");
            filter.setColumns(14);
            filter.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                void go() {
                    String q = filter.getText().trim().toLowerCase();
                    for (Map.Entry<String, JCheckBox> en : boxes.entrySet()) en.getValue().setVisible(q.isEmpty() || en.getKey().toLowerCase().contains(q));
                    grid.revalidate();
                }
                public void insertUpdate(javax.swing.event.DocumentEvent e) { go(); }
                public void removeUpdate(javax.swing.event.DocumentEvent e) { go(); }
                public void changedUpdate(javax.swing.event.DocumentEvent e) { go(); }
            });
            top.add(filter);
        }
        if (all.isEmpty()) grid.add(FeatureEditor.muted("Nothing to pick yet."));
        body.add(top, BorderLayout.NORTH);
        body.add(grid, BorderLayout.CENTER);
        JLabel note = FeatureEditor.muted("Nothing picked counts as all. › opens its own list once picked; # asks for a number.");
        note.setFont(new Font("SansSerif", Font.PLAIN, 11));
        Runnable[] close = new Runnable[1];
        JButton done = App.overlayButton("Done", true);
        done.addActionListener(e -> close[0].run());
        JPanel south = new JPanel(new BorderLayout(8, 0));
        south.setOpaque(false);
        south.add(note, BorderLayout.CENTER);
        south.add(done, BorderLayout.EAST);
        body.add(south, BorderLayout.SOUTH);
        close[0] = App.showSheetOverlay(button, title, body, null, () -> {
            refresh();
            onChange.run();
        });
    }

    // values + subs / subNums / subCmps (only for picked values)
    void write(Map<String, Object> out) {
        out.put("values", new ArrayList<Object>(selected));
        Map<String, Object> s = new LinkedHashMap<>(), n = new LinkedHashMap<>(), c = new LinkedHashMap<>();
        for (String v : selected) {
            String mk = marker(v);
            if (mk.startsWith("X:")) {
                Multi m = subs.get(v);
                s.put(v, new ArrayList<Object>(m != null ? m.selected : FeatureSchema.sub(init, v)));
            } else if (!mk.isEmpty()) {
                JSpinner sp = nums.get(v);
                if (sp != null) n.put(v, sp.getValue());
                JComboBox<String> cb = cmps.get(v);
                if (cb != null) c.put(v, String.valueOf(cb.getSelectedItem()));
            }
        }
        if (!s.isEmpty()) out.put("subs", s);
        if (!n.isEmpty()) out.put("subNums", n);
        if (!c.isEmpty()) out.put("subCmps", c);
    }

    Map<String, Object> value() {
        Map<String, Object> m = new LinkedHashMap<>();
        write(m);
        return m;
    }
}

static void styleButton(JButton b) {
    b.setFont(new Font("SansSerif", Font.PLAIN, 12));
    b.setForeground(App.TEXT_LIGHT);
    b.setBackground(App.SHEET_CARD);
    b.setFocusPainted(false);
    b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    b.setBorder(BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), new EmptyBorder(4, 8, 4, 8)));
}

static JPanel labelled(String label, JComponent c) {
    JPanel p = new JPanel(new BorderLayout(6, 0));
    p.setOpaque(false);
    p.setAlignmentX(Component.LEFT_ALIGNMENT);
    JLabel l = FeatureEditor.muted(label);
    l.setPreferredSize(new Dimension(130, 24));
    l.setVerticalAlignment(SwingConstants.TOP);
    l.setBorder(new EmptyBorder(4, 0, 0, 0));
    p.add(l, BorderLayout.WEST);
    p.add(c, BorderLayout.CENTER);
    p.setMaximumSize(new Dimension(660, Integer.MAX_VALUE));
    return p;
}

static JComboBox<String> yesNo(boolean yes) {
    JComboBox<String> c = FeatureEditor.combo("No", "Yes");
    c.setSelectedIndex(yes ? 1 : 0);
    return c;
}

// ===============================================================
// A number or dice formula (fixed numbers, dice d4–d12, Proficiency Bonus, an ability modifier, class level, half class
// level, a per-level table). Built when its mode is picked.
// ===============================================================
static final class Formula {
    static final String NONE = "No number", NUMBER = "Number", DICE = "Dice formula";
    final JPanel panel = new JPanel();
    final JComboBox<String> mode = FeatureEditor.combo(NONE, NUMBER, DICE);
    final JPanel holder = new JPanel(new BorderLayout());
    FeatureEditor.AmountUI amount;
    FeatureEditor.DiceUI dice;
    final ClassFeatures.Amount initAmount;
    final ClassFeatures.Dice initDice;

    Formula(Map<?, ?> e) {
        initAmount = ClassFeatures.Amount.of(e.get("amount"));
        initDice = ClassFeatures.Dice.of(e.get("dice"));
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        holder.setOpaque(false);
        holder.setAlignmentX(Component.LEFT_ALIGNMENT);
        mode.setSelectedItem(initDice != null ? DICE : initAmount != null ? NUMBER : NONE);
        panel.add(FeatureEditor.row(mode));
        panel.add(holder);
        mode.addActionListener(e2 -> sync());
        sync();
    }

    void sync() {
        holder.removeAll();
        String m = String.valueOf(mode.getSelectedItem());
        if (NUMBER.equals(m)) {
            if (amount == null) amount = new FeatureEditor.AmountUI(initAmount != null ? initAmount : ClassFeatures.Amount.fixed(1), false);
            holder.add(amount.panel);
        } else if (DICE.equals(m)) {
            if (dice == null) dice = new FeatureEditor.DiceUI(initDice != null ? initDice : ClassFeatures.dice(1, 6));
            holder.add(dice.panel);
        }
        panel.revalidate();
        panel.repaint();
    }

    void write(Map<String, Object> out) {
        String m = String.valueOf(mode.getSelectedItem());
        if (NUMBER.equals(m) && amount != null) out.put("amount", amount.value().toJson());
        if (DICE.equals(m) && dice != null) out.put("dice", dice.value().toJson());
    }
}

// ===============================================================
// One activation / condition / effect
// ===============================================================
static final class Entry {
    final JPanel panel = new JPanel();
    final int kind;
    final String type;
    final FeatureSchema.Type spec;
    final Map<String, Object> orig;
    Multi values, extra, who, saves, at;
    JComboBox<String> economy, timing, cmp, duration, outcome, mode, dc, applies, onSave, resolve;
    JCheckBox repeat, split;
    ConditionUI prior, interrupted, when;
    JSpinner number, max, range, cost, dcValue, dcPerUse;
    JCheckBox percent, half, against, shield, next;
    Formula formula;

    Entry(int kind, Map<String, Object> saved, JComponent[] headButtons, Runnable onRemove, Runnable onChange) {
        Map<String, Object> m = FeatureSchema.tidy(saved);
        this.kind = kind;
        this.orig = m;
        this.type = CustomAssets.str(m, "type");
        Map<String, FeatureSchema.Type> types = kind == ACT ? FeatureSchema.ACTIVATIONS : kind == COND ? FeatureSchema.CONDITION_TYPES : FeatureSchema.EFFECTS;
        FeatureSchema.Type t = types.get(type);
        this.spec = t != null ? t : new FeatureSchema.Type(type, "", null, "Unknown type (kept as it is).");
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBackground(App.SHEET_CARD);
        Color edge = kind == ACT ? new Color(110, 170, 230) : kind == COND ? new Color(200, 160, 90) : new Color(120, 200, 140);
        panel.setBorder(BorderFactory.createCompoundBorder(new EmptyBorder(3, 0, 3, 0), BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 3, 0, 0, edge), new EmptyBorder(4, 8, 6, 6))));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.setMaximumSize(new Dimension(650, Integer.MAX_VALUE));

        JPanel head = new JPanel(new BorderLayout(6, 0));
        head.setOpaque(false);
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel tl = new JLabel(type);
        tl.setForeground(edge);
        tl.setFont(new Font("SansSerif", Font.BOLD, 13));
        JPanel west = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        west.setOpaque(false);
        west.add(tl);
        west.add(FeatureEditor.help(spec.help));
        head.add(west, BorderLayout.WEST);
        JPanel east = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        east.setOpaque(false);
        if (headButtons != null) for (JComponent b : headButtons) east.add(b);
        east.add(AssetLibraryPanel.iconButton("✕", "Remove this", onRemove));
        head.add(east, BorderLayout.EAST);
        head.setMaximumSize(new Dimension(650, 30));
        panel.add(head);

        String[] whoOpts = kind == ACT ? FeatureSchema.ACT_ACTORS : kind == COND ? FeatureSchema.COND_ACTORS : FeatureSchema.EFFECT_ACTORS;
        for (char code : "XANLOCBRTDPW".toCharArray()) {
            if (!spec.has(code)) continue;
            switch (code) {
                case 'X':
                    if (spec.values.length > 0) {
                        values = new Multi(type, spec.values, m, true);
                        values.onChange = onChange;
                        panel.add(labelled(kind == EFFECT ? "Kind" : "Which", values.panel));
                    }
                    if (spec.extraName != null) {
                        Map<String, Object> ex = FeatureSchema.map(m.get("extra"));
                        Map<String, Object> ei = new LinkedHashMap<>();
                        ei.put("values", CustomAssets.list(ex, spec.extraName));
                        Object subs = m.get("subs");
                        if (subs != null) ei.put("subs", subs);
                        extra = new Multi(spec.extraName, spec.extra, ei, true);
                        extra.onChange = onChange;
                        panel.add(labelled(spec.extraName, extra.panel));
                    }
                    break;
                case 'A':
                    economy = FeatureEditor.combo(FeatureSchema.ECONOMY);
                    economy.setSelectedItem(CustomAssets.str(m, "economy").isEmpty() ? FeatureSchema.E_ACTION : CustomAssets.str(m, "economy"));
                    panel.add(labelled("Costs", FeatureEditor.row(economy)));
                    break;
                case 'L': {
                    timing = FeatureEditor.combo(FeatureSchema.TIMINGS);
                    timing.setSelectedItem(CustomAssets.str(m, "timing").isEmpty() ? FeatureSchema.TIMINGS[0] : CustomAssets.str(m, "timing"));
                    JLabel tip = FeatureEditor.muted("");
                    tip.setFont(new Font("SansSerif", Font.PLAIN, 11));
                    Runnable st = () -> tip.setText("(" + FeatureSchema.TIMING_HELP[Math.max(0, timing.getSelectedIndex())] + ")");
                    timing.addActionListener(e -> st.run());
                    st.run();
                    panel.add(labelled("When", FeatureEditor.row(timing, tip)));
                    break;
                }
                case 'O':
                    economy = FeatureEditor.combo(FeatureSchema.OPTIONAL_COSTS);
                    economy.setSelectedItem(CustomAssets.str(m, "economy").isEmpty() ? FeatureSchema.E_NO_COST : CustomAssets.str(m, "economy"));
                    panel.add(labelled("Costs", FeatureEditor.row(economy)));
                    break;
                case 'P':
                    prior = chain(m, "prior", "Prior Condition", "what must have happened first", onChange);
                    interrupted = chain(m, "interruptedBy", "Unless Interrupted By", "what breaks the chain if it happens in between", onChange);
                    break;
                case 'C':
                    cmpOrNew(m);
                    if (!spec.has('N')) panel.add(labelled("Compare", FeatureEditor.row(cmp)));
                    break;
                case 'N':
                    if (kind == EFFECT) {
                        formula = new Formula(m);
                        panel.add(labelled("Amount", formula.panel));
                        if (FeatureSchema.F_ROLL.equals(type)) {
                            applies = FeatureEditor.combo(FeatureSchema.APPLIES);
                            applies.setSelectedItem(FeatureSchema.heldForFailure(m) ? FeatureSchema.AP_FAIL : FeatureSchema.AP_ROLL);
                            JPanel row = labelled("Bonus counts", FeatureEditor.row(applies));
                            Runnable show = () -> row.setVisible(!Formula.NONE.equals(formula.mode.getSelectedItem()));
                            formula.mode.addActionListener(e -> show.run());
                            show.run();
                            panel.add(row);
                        }
                    } else {
                        number = AssetLibraryPanel.spinner(CustomAssets.intVal(m, "number", 0), -999, 9999);
                        number.setPreferredSize(new Dimension(80, 28));
                        JPanel r = spec.has('C') ? FeatureEditor.row(cmpOrNew(m), number) : FeatureEditor.row(number);
                        if (FeatureSchema.C_HP.equals(type)) {
                            percent = FeatureEditor.check("Percentage of max (%)");
                            percent.setSelected(CustomAssets.bool(m, "percent"));
                            r.add(percent);
                        }
                        panel.add(labelled(spec.has('C') ? "Compare" : "Number", r));
                    }
                    break;
                case 'B': {
                    Map<String, Object> wi = FeatureSchema.map(m.get("who"));
                    if (!m.containsKey("who")) wi.put("values", new ArrayList<Object>(Collections.singletonList("Self")));
                    who = new Multi(kind == ACT ? "Who triggers it" : kind == COND ? "Who is checked" : "Who is affected", whoOpts, wi, true);
                    who.onChange = onChange;
                    panel.add(labelled(kind == ACT ? "Who triggers it" : kind == COND ? "Who is checked" : "Who is affected", who.panel));
                    break;
                }
                case 'R': {
                    Map<String, Object> ai = FeatureSchema.map(m.get("at"));
                    at = new Multi("Aimed at", FeatureSchema.ACT_ACTORS, ai, true);
                    at.onChange = onChange;
                    panel.add(labelled("Aimed at", FeatureEditor.row(at.panel, FeatureEditor.help("Who the attack, damage or spell is aimed at. Leave it empty for anyone."))));
                    break;
                }
                case 'W':
                    when = chain(m, "when", "Only when", "this effect's own condition, on top of the feature's", onChange);
                    break;
                case 'T':
                    panel.add(labelled("Targeting", targeting(FeatureSchema.map(m.get("targeting")), onChange)));
                    break;
                case 'D':
                    duration = FeatureEditor.combo(FeatureSchema.EFFECT_DURATIONS);
                    duration.setSelectedItem(CustomAssets.str(m, "duration").isEmpty() ? FeatureSchema.D_SAME : CustomAssets.str(m, "duration"));
                    panel.add(labelled("Duration", FeatureEditor.row(duration)));
                    break;
                default:
            }
        }
        // type extras
        if (FeatureSchema.A_SKILL.equals(type) || FeatureSchema.A_CHECK.equals(type) || FeatureSchema.A_SAVE.equals(type) || FeatureSchema.A_HIT.equals(type)) {
            outcome = FeatureEditor.combo(FeatureSchema.OUTCOMES);
            outcome.setSelectedItem(CustomAssets.str(m, "outcome").isEmpty() ? FeatureSchema.OUTCOMES[0] : CustomAssets.str(m, "outcome"));
            panel.add(labelled("Result", FeatureEditor.row(outcome)));
        }
        if (FeatureSchema.F_ROLL.equals(type)) {
            against = FeatureEditor.check("Applies to rolls made against the affected creature (not by it)");
            against.setSelected(CustomAssets.bool(m, "against"));
            panel.add(labelled("", FeatureEditor.row(against)));
        }
        if (FeatureSchema.F_ROLL.equals(type) || FeatureSchema.F_REROLL.equals(type)) {
            next = FeatureEditor.check("Only the next roll it applies to while it lasts (then it's used up)");
            next.setSelected(CustomAssets.bool(m, "next"));
            panel.add(labelled("", FeatureEditor.row(next)));
        }
        if (FeatureSchema.F_AC.equals(type)) {
            shield = FeatureEditor.check("A Shield still adds its bonus with the base formula");
            shield.setSelected(CustomAssets.bool(m, "shield"));
            panel.add(labelled("", FeatureEditor.row(shield)));
        }
        if (FeatureSchema.F_REMOVE.equals(type)) {
            cost = AssetLibraryPanel.spinner(CustomAssets.intVal(m, "cost", 0), 0, 99);
            cost.setPreferredSize(new Dimension(64, 28));
            panel.add(labelled("Extra cost", FeatureEditor.row(cost, FeatureEditor.muted("uses spent per condition removed (0 = none)"))));
        }
        // every effect: happens now, or waits for the triggering roll's result (Brutal Strike's damage on a hit)
        if (kind == EFFECT) {
            resolve = FeatureEditor.combo(FeatureSchema.RESOLVES);
            String rs = CustomAssets.str(m, "resolve");
            resolve.setSelectedItem(rs.isEmpty() ? FeatureSchema.RS_NOW : rs);
            panel.add(labelled("Happens", FeatureEditor.row(resolve, FeatureEditor.help("For a trigger that fires before a roll's result "
                    + "(Roll to Hit \"Start of\" / \"End of\", a save before it's rolled): right away, or only once the roll succeeds (hits) or fails (misses)."))));
        }
        // a condition's readout follows its numbers and comparisons
        if (kind == COND) {
            if (cmp != null) cmp.addActionListener(e -> onChange.run());
            if (number != null) number.addChangeListener(e -> onChange.run());
            if (percent != null) percent.addActionListener(e -> onChange.run());
        }
    }

    // One of Preceded By's nested conditions: the same builder as the Condition row, indented under its name
    private ConditionUI chain(Map<String, Object> m, String key, String title, String hint, Runnable onChange) {
        ConditionUI ui = new ConditionUI(FeatureSchema.entries(m, key), onChange, true);
        JLabel name = new JLabel(title);
        name.setForeground(App.TEXT_LIGHT);
        name.setFont(new Font("SansSerif", Font.BOLD, 12));
        JLabel tip = FeatureEditor.muted(hint);
        tip.setFont(new Font("SansSerif", Font.PLAIN, 11));
        panel.add(FeatureEditor.row(name, tip));
        JPanel box = new JPanel(new BorderLayout());
        box.setOpaque(false);
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, App.SHEET_BORDER), new EmptyBorder(0, 8, 2, 0)));
        box.add(ui.panel);
        panel.add(box);
        return ui;
    }

    private JComboBox<String> cmpOrNew(Map<String, Object> m) {
        if (cmp == null) {
            cmp = FeatureEditor.combo(FeatureSchema.CMPS);
            cmp.setSelectedItem(CustomAssets.str(m, "cmp").isEmpty() ? ">=" : CustomAssets.str(m, "cmp"));
        }
        return cmp;
    }

    private JComponent targeting(Map<String, Object> tg, Runnable onChange) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        mode = FeatureEditor.combo(FeatureSchema.TARGET_MODES);
        mode.setSelectedItem(CustomAssets.str(tg, "mode").isEmpty() ? FeatureSchema.M_AUTO : CustomAssets.str(tg, "mode"));
        Map<String, Object> si = new LinkedHashMap<>();
        si.put("values", CustomAssets.list(tg, "saves"));
        saves = new Multi("Saving throw", FeatureSchema.ABILITY_NAMES, si, true);
        saves.onChange = onChange;
        half = FeatureEditor.check("Half effect on a successful save");
        half.setSelected(CustomAssets.bool(tg, "half"));
        max = AssetLibraryPanel.spinner(CustomAssets.intVal(tg, "max", 0), 0, 99);
        max.setPreferredSize(new Dimension(60, 28));
        range = AssetLibraryPanel.spinner(CustomAssets.intVal(tg, "range", 0), 0, 9999);
        range.setPreferredSize(new Dimension(70, 28));
        dc = FeatureEditor.combo(FeatureSchema.DC_ABILITIES);
        dc.setSelectedItem(CustomAssets.str(tg, "dc").isEmpty() ? FeatureSchema.DC_SPELL : CustomAssets.str(tg, "dc"));
        dcValue = AssetLibraryPanel.spinner(CustomAssets.intVal(tg, "dcValue", 10), 1, 40);
        dcValue.setPreferredSize(new Dimension(60, 28));
        dcPerUse = AssetLibraryPanel.spinner(CustomAssets.intVal(tg, "dcPerUse", 0), 0, 20);
        dcPerUse.setPreferredSize(new Dimension(56, 28));
        JPanel fixedRow = FeatureEditor.row(FeatureEditor.muted("DC"), dcValue, FeatureEditor.muted("+"), dcPerUse, FeatureEditor.muted("per use since it last refilled"));
        onSave = FeatureEditor.combo("Fails", "Succeeds", "Either");
        onSave.setSelectedItem(CustomAssets.str(tg, "onSave").isEmpty() ? "Fails" : CustomAssets.str(tg, "onSave"));
        repeat = FeatureEditor.check("Repeats the save at the end of each of its turns (a success ends it)");
        repeat.setSelected(CustomAssets.bool(tg, "repeat"));
        JPanel landsRow = FeatureEditor.row(FeatureEditor.muted("Lands when the creature"), onSave, repeat);
        split = FeatureEditor.check("Roll once and divide the total among the creatures (the player sets the shares)");
        split.setSelected(CustomAssets.bool(tg, "split"));
        JPanel saveRow = FeatureEditor.row(FeatureEditor.muted("Save"), saves.panel, half);
        JPanel dcRow = FeatureEditor.row(FeatureEditor.muted("DC from"), dc, FeatureEditor.help("8 + Proficiency Bonus + this ability's modifier. Spell DC uses the class's spellcasting ability (Wisdom if it has none)."));
        p.add(FeatureEditor.row(mode));
        p.add(saveRow);
        p.add(dcRow);
        p.add(fixedRow);
        p.add(landsRow);
        p.add(FeatureEditor.row(FeatureEditor.muted("Max targets"), max, FeatureEditor.muted("(0 = no limit)"), FeatureEditor.muted("Range"), range, FeatureEditor.muted("ft. (0 = self / touch)")));
        p.add(FeatureEditor.row(split));
        Runnable sync = () -> {
            boolean save = FeatureSchema.M_SAVE.equals(mode.getSelectedItem());
            saveRow.setVisible(save);
            dcRow.setVisible(save);
            fixedRow.setVisible(save && FeatureSchema.DC_FIXED.equals(dc.getSelectedItem()));
            landsRow.setVisible(save);
            p.revalidate();
        };
        dc.addActionListener(e -> sync.run());
        mode.addActionListener(e -> sync.run());
        sync.run();
        return p;
    }

    Map<String, Object> read() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", type);
        if (values != null) values.write(out);
        if (extra != null) {
            Map<String, Object> ev = extra.value();
            Map<String, Object> ex = new LinkedHashMap<>();
            ex.put(spec.extraName, ev.get("values"));
            out.put("extra", ex);
            if (ev.containsKey("subs")) {
                Map<String, Object> s = FeatureSchema.map(out.get("subs"));
                s.putAll(FeatureSchema.map(ev.get("subs")));
                out.put("subs", s);
            }
        }
        if (economy != null && !FeatureSchema.E_NO_COST.equals(economy.getSelectedItem())) out.put("economy", economy.getSelectedItem());
        if (prior != null) out.put("prior", prior.read());
        if (interrupted != null) out.put("interruptedBy", interrupted.read());
        if (timing != null) out.put("timing", timing.getSelectedItem());
        if (cmp != null) out.put("cmp", cmp.getSelectedItem());
        if (number != null) out.put("number", number.getValue());
        if (percent != null && percent.isSelected()) out.put("percent", true);
        if (formula != null) formula.write(out);
        if (applies != null && !Formula.NONE.equals(formula.mode.getSelectedItem())) out.put("applies", applies.getSelectedItem());
        if (who != null) out.put("who", who.value());
        if (at != null && !at.selected.isEmpty()) out.put("at", at.value());
        if (when != null && !when.read().isEmpty()) out.put("when", when.read());
        if (mode != null) {
            Map<String, Object> tg = new LinkedHashMap<>();
            tg.put("mode", mode.getSelectedItem());
            if (FeatureSchema.M_SAVE.equals(mode.getSelectedItem())) {
                tg.put("saves", new ArrayList<Object>(saves.selected));
                tg.put("half", half.isSelected());
                tg.put("dc", dc.getSelectedItem());
                if (FeatureSchema.DC_FIXED.equals(dc.getSelectedItem())) {
                    tg.put("dcValue", dcValue.getValue());
                    tg.put("dcPerUse", dcPerUse.getValue());
                }
                if (!"Fails".equals(onSave.getSelectedItem())) tg.put("onSave", onSave.getSelectedItem());
                if (repeat.isSelected()) tg.put("repeat", true);
            }
            tg.put("max", max.getValue());
            tg.put("range", range.getValue());
            if (split.isSelected()) tg.put("split", true);
            out.put("targeting", tg);
        }
        if (duration != null) out.put("duration", duration.getSelectedItem());
        if (outcome != null) out.put("outcome", outcome.getSelectedItem());
        if (against != null && against.isSelected()) out.put("against", true);
        if (next != null && next.isSelected()) out.put("next", true);
        if (shield != null) out.put("shield", shield.isSelected());
        if (cost != null && (Integer) cost.getValue() > 0) out.put("cost", cost.getValue());
        if (resolve != null && !FeatureSchema.RS_NOW.equals(resolve.getSelectedItem())) out.put("resolve", resolve.getSelectedItem());
        // keep anything an unknown type carried
        if (spec.codes.isEmpty() && spec.values.length == 0) for (Map.Entry<String, Object> en : orig.entrySet()) out.putIfAbsent(en.getKey(), en.getValue());
        return out;
    }
}

// A combo whose first item is a prompt; picking a type calls onPick and resets it
static JComboBox<String> adder(String prompt, Collection<String> types, java.util.function.Consumer<String> onPick) {
    List<String> items = new ArrayList<>();
    items.add(prompt);
    items.addAll(types);
    JComboBox<String> c = FeatureEditor.combo(items.toArray(new String[0]));
    c.setMaximumRowCount(16);
    c.addActionListener(e -> {
        if (c.getSelectedIndex() <= 0) return;
        String t = String.valueOf(c.getSelectedItem());
        c.setSelectedIndex(0);
        onPick.accept(t);
    });
    return c;
}

// ===============================================================
// A list of activations or effects
// ===============================================================
static final class EntryList {
    final JPanel panel = new JPanel();
    final JPanel list = new JPanel();
    final List<Entry> entries = new ArrayList<>();
    final int kind;
    final Runnable onChange;
    final JLabel empty;

    EntryList(int kind, List<Map<String, Object>> init, Runnable onChange) {
        this.kind = kind;
        this.onChange = onChange;
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setOpaque(false);
        list.setAlignmentX(Component.LEFT_ALIGNMENT);
        empty = new JLabel(kind == ACT ? "Select at least one (none counts as Passive)." : "No effects: a text-only feature.");
        empty.setForeground(kind == ACT ? RED : App.TEXT_MUTED);
        empty.setFont(new Font("SansSerif", Font.BOLD, 11));
        empty.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(list);
        panel.add(empty);
        for (Map<String, Object> m : init) add(m);
        Collection<String> types = kind == ACT ? FeatureSchema.ACTIVATIONS.keySet() : FeatureSchema.EFFECTS.keySet();
        JComboBox<String> add = adder(kind == ACT ? "+ Add an activation…" : "+ Add an effect…", types, t -> {
            add(defaults(kind, t));
            onChange.run();
        });
        panel.add(FeatureEditor.row(add));
        sync();
    }

    void add(Map<String, Object> m) {
        Entry[] self = new Entry[1];
        self[0] = new Entry(kind, m, null, () -> {
            entries.remove(self[0]);
            list.remove(self[0].panel);
            sync();
            onChange.run();
        }, onChange);
        entries.add(self[0]);
        list.add(self[0].panel);
        sync();
    }

    void sync() {
        empty.setVisible(entries.isEmpty());
        panel.revalidate();
        panel.repaint();
    }

    List<Object> read() {
        List<Object> out = new ArrayList<>();
        for (Entry e : entries) out.add(e.read());
        return out;
    }
}

// Fields a freshly added entry starts with
static Map<String, Object> defaults(int kind, String type) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("type", type);
    if (kind == ACT && FeatureSchema.A_ACTIVE.equals(type)) m.put("economy", FeatureSchema.E_ACTION);
    if (kind == EFFECT) {
        FeatureSchema.Type t = FeatureSchema.EFFECTS.get(type);
        boolean hostile = FeatureSchema.F_DAMAGE.equals(type) || FeatureSchema.F_APPLY.equals(type) || FeatureSchema.F_MOVE.equals(type)
                || FeatureSchema.F_MARK.equals(type);
        m.put("who", FeatureSchema.who(hostile ? "Any Enemy" : "Self"));
        if (t != null && t.has('D')) m.put("duration", FeatureSchema.D_SAME);
        if (FeatureSchema.F_DAMAGE.equals(type) || FeatureSchema.F_HEAL.equals(type)) m.put("dice", ClassFeatures.dice(1, 6).toJson());
    }
    return m;
}

// ===============================================================
// Condition builder: conditions joined with AND / OR / NOT and brackets
// ===============================================================
static final class ConditionUI {
    final JPanel panel = new JPanel();
    final JPanel list = new JPanel();
    final List<Object> tokens = new ArrayList<>();    // Entry or an operator String
    final Map<Object, JComponent> views = new IdentityHashMap<>();
    final JLabel preview = new JLabel(), problem = new JLabel();
    final Runnable onChange;
    final boolean nestedUI;    // inside a Preceded By

    ConditionUI(List<Map<String, Object>> init, Runnable onChange) {
        this(init, onChange, false);
    }

    ConditionUI(List<Map<String, Object>> init, Runnable onChange, boolean nestedUI) {
        this.onChange = onChange;
        this.nestedUI = nestedUI;
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setOpaque(false);
        list.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(list);
        for (Map<String, Object> m : init) {
            if (m.containsKey("op")) tokens.add(String.valueOf(m.get("op")));
            else tokens.add(newEntry(m));
        }
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 3));
        bar.setOpaque(false);
        bar.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (String op : FeatureSchema.OPS) {
            JButton b = Tokens.smallButton(op, "Add " + op);
            b.addActionListener(e -> {
                tokens.add(op);
                rebuild();
                onChange.run();
            });
            bar.add(b);
        }
        bar.add(adder("+ Add a condition…", FeatureSchema.CONDITION_TYPES.keySet(), t -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", t);
            tokens.add(newEntry(m));
            rebuild();
            onChange.run();
        }));
        bar.setMaximumSize(new Dimension(660, 80));
        panel.add(bar);
        preview.setForeground(App.TEXT_MUTED);
        preview.setFont(new Font("SansSerif", Font.ITALIC, 11));
        preview.setAlignmentX(Component.LEFT_ALIGNMENT);
        problem.setForeground(RED);
        problem.setFont(new Font("SansSerif", Font.BOLD, 11));
        problem.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(preview);
        panel.add(problem);
        rebuild();
    }

    private Entry newEntry(Map<String, Object> m) {
        Object[] holder = new Object[1];
        JButton up = Tokens.smallButton("↑", "Move up"), down = Tokens.smallButton("↓", "Move down");
        Entry e = new Entry(COND, m, new JComponent[]{up, down}, () -> {
            tokens.remove(holder[0]);
            rebuild();
            onChange.run();
        }, () -> {
            changed();
            onChange.run(); // an outer readout (around a Preceded By) follows too
        });
        holder[0] = e;
        up.addActionListener(ev -> move(holder[0], -1));
        down.addActionListener(ev -> move(holder[0], 1));
        return e;
    }

    private void move(Object token, int dir) {
        int i = indexOf(token), j = i + dir;
        if (i < 0 || j < 0 || j >= tokens.size()) return;
        Collections.swap(tokens, i, j);
        rebuild();
        onChange.run();
    }

    private int indexOf(Object token) {
        for (int i = 0; i < tokens.size(); i++) if (tokens.get(i) == token) return i;
        return -1;
    }

    private JComponent opView(Object token) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 1));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel l = new JLabel(String.valueOf(token));
        l.setForeground(App.GOLD);
        l.setFont(new Font("Monospaced", Font.BOLD, 13));
        l.setBorder(BorderFactory.createCompoundBorder(new LineBorder(App.GOLD, 1, true), new EmptyBorder(1, 8, 1, 8)));
        JButton up = Tokens.smallButton("↑", "Move up"), down = Tokens.smallButton("↓", "Move down");
        up.addActionListener(e -> move(token, -1));
        down.addActionListener(e -> move(token, 1));
        p.add(l);
        p.add(up);
        p.add(down);
        p.add(AssetLibraryPanel.iconButton("✕", "Remove", () -> {
            int i = indexOf(token);
            if (i >= 0) tokens.remove(i);
            rebuild();
            onChange.run();
        }));
        p.setMaximumSize(new Dimension(660, 32));
        return p;
    }

    void rebuild() {
        list.removeAll();
        for (Object t : tokens) {
            JComponent v;
            if (t instanceof Entry) v = ((Entry) t).panel;
            else {
                v = views.get(t);
                if (v == null) {
                    v = opView(t);
                    views.put(t, v);
                }
            }
            list.add(v);
        }
        changed();
    }

    void changed() {
        List<Map<String, Object>> r = read();
        preview.setText(r.isEmpty() ? (nestedUI ? "Nothing set." : "No condition: always applies.") : "<html><div style='width:"
                + (nestedUI ? 400 : 470) + "px'>Reads: " + App.escapeHtml(FeatureSchema.conditionText(r)) + "</div></html>");
        String pr = FeatureSchema.conditionProblem(r);
        problem.setText(pr == null ? "" : pr);
        problem.setVisible(pr != null);
        panel.revalidate();
        panel.repaint();
    }

    List<Map<String, Object>> read() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object t : tokens) out.add(t instanceof Entry ? ((Entry) t).read() : FeatureSchema.op(String.valueOf(t)));
        return out;
    }
}

// ===============================================================
// Uses: Unlimited, or Limited (max uses, cost per activation, replenish rules) — or spent from a Class Resource /
// another feature's pool
// ===============================================================
static final String OWN = "Its own uses", NO_DICE = "(no dice)";

static final class UsesUI {
    final JPanel panel = new JPanel();
    final JComboBox<String> limited = FeatureEditor.combo("Unlimited", "Limited");
    final JComboBox<String> pool;
    final JPanel limitedPanel = new JPanel(), ownPanel = new JPanel(), rulesList = new JPanel();
    final FeatureEditor.AmountUI max;
    final JSpinner cost;
    final JCheckBox spendAny = FeatureEditor.check("The player picks how many to spend (a pool of points)");
    final JCheckBox keepOnFail = FeatureEditor.check("Spent only if the roll it was added to then succeeds");
    final JCheckBox oncePerTurn = FeatureEditor.check("At most once per turn (on top of its uses)");
    final JCheckBox ask = FeatureEditor.check("Always ask the player before using it (even when it costs nothing)");
    final JComboBox<String> payFrom;
    final JSpinner payCount;
    final List<RuleUI> rules = new ArrayList<>();

    UsesUI(Map<String, Object> u, Supplier<List<String>> names) {
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        limited.setSelectedIndex(CustomAssets.bool(u, "limited") ? 1 : 0);
        String cur = CustomAssets.str(u, "pool");
        pool = FeatureEditor.namesCombo(() -> {
            List<String> out = new ArrayList<>();
            out.add(OWN);
            for (String s : FeatureSchema.resourceNames.get()) if (!out.contains(s)) out.add(s);
            for (String s : names.get()) if (!out.contains(s)) out.add(s);
            return out;
        }, cur.isEmpty() ? OWN : cur);
        ClassFeatures.Amount mx = ClassFeatures.Amount.of(u.get("max"));
        max = new FeatureEditor.AmountUI(mx != null ? mx : ClassFeatures.Amount.fixed(1), false);
        cost = AssetLibraryPanel.spinner(CustomAssets.intVal(u, "cost", 1), 0, 99);
        cost.setPreferredSize(new Dimension(64, 28));
        spendAny.setSelected(CustomAssets.bool(u, "spendAny"));
        keepOnFail.setSelected(CustomAssets.bool(u, "keepOnFail"));
        oncePerTurn.setSelected(CustomAssets.bool(u, "oncePerTurn"));
        ask.setSelected(CustomAssets.bool(u, "ask"));
        Map<String, Object> pd = FeatureSchema.map(u.get("payDice"));
        String pf = CustomAssets.str(pd, "from");
        payFrom = FeatureEditor.namesCombo(() -> {
            List<String> out = new ArrayList<>();
            out.add(NO_DICE);
            for (String s : names.get()) if (!out.contains(s)) out.add(s);
            return out;
        }, pf.isEmpty() ? NO_DICE : pf);
        payCount = AssetLibraryPanel.spinner(Math.max(1, CustomAssets.intVal(pd, "count", 1)), 1, 40);
        payCount.setPreferredSize(new Dimension(60, 28));

        limitedPanel.setLayout(new BoxLayout(limitedPanel, BoxLayout.Y_AXIS));
        limitedPanel.setOpaque(false);
        limitedPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        ownPanel.setLayout(new BoxLayout(ownPanel, BoxLayout.Y_AXIS));
        ownPanel.setOpaque(false);
        ownPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        rulesList.setLayout(new BoxLayout(rulesList, BoxLayout.Y_AXIS));
        rulesList.setOpaque(false);
        rulesList.setAlignmentX(Component.LEFT_ALIGNMENT);

        limitedPanel.add(labelled("Spend from", FeatureEditor.row(pool, FeatureEditor.help("Its own uses: this ability has a pool of its own. "
                + "Or spend a Class Resource (the class's Resources tab: Rages, Focus Points, Superiority Dice…) or another ability's uses."))));
        ownPanel.add(labelled("Max uses", max.panel));
        JButton addRule = Tokens.smallButton("+ Add a replenish rule", "Another time it comes back, with its own amount (e.g. all on a Long Rest, one on a Short Rest)");
        addRule.addActionListener(e -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("when", new ArrayList<Object>(Collections.singletonList(FeatureSchema.RP_SHORT)));
            addRule(r);
        });
        JPanel rp = new JPanel();
        rp.setLayout(new BoxLayout(rp, BoxLayout.Y_AXIS));
        rp.setOpaque(false);
        rp.add(rulesList);
        rp.add(FeatureEditor.row(addRule));
        ownPanel.add(labelled("Replenish", rp));
        limitedPanel.add(ownPanel);
        limitedPanel.add(labelled("Cost per use", FeatureEditor.row(cost, FeatureEditor.muted("spent each time it's used"))));
        limitedPanel.add(labelled("", FeatureEditor.row(spendAny)));
        limitedPanel.add(labelled("", FeatureEditor.row(keepOnFail)));
        limitedPanel.add(labelled("", FeatureEditor.row(oncePerTurn)));
        List<Map<String, Object>> rs = FeatureSchema.entries(u, "replenish");
        if (rs.isEmpty()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("when", new ArrayList<Object>(Collections.singletonList(FeatureSchema.RP_LONG)));
            rs.add(r);
        }
        for (Map<String, Object> r : rs) addRule(r);

        panel.add(FeatureEditor.row(limited));
        panel.add(labelled("", FeatureEditor.row(ask)));
        panel.add(labelled("Also pays with", FeatureEditor.row(payCount, FeatureEditor.muted("dice of"), payFrom, FeatureEditor.help("Paid with dice taken off another "
                + "ability's damage on the same roll (Cunning Strike spends Sneak Attack dice). It can't be used when that damage has too few dice."))));
        panel.add(limitedPanel);
        Runnable sync = () -> {
            limitedPanel.setVisible(limited.getSelectedIndex() == 1);
            Object p = pool.getSelectedItem();
            ownPanel.setVisible(p == null || OWN.equals(p) || String.valueOf(p).isEmpty());
            panel.revalidate();
            panel.repaint();
        };
        limited.addActionListener(e -> sync.run());
        pool.addActionListener(e -> sync.run());
        sync.run();
    }

    void addRule(Map<String, Object> r) {
        RuleUI[] self = new RuleUI[1];
        self[0] = new RuleUI(r, () -> {
            rules.remove(self[0]);
            rulesList.remove(self[0].panel);
            rulesList.revalidate();
            rulesList.repaint();
        });
        rules.add(self[0]);
        rulesList.add(self[0].panel);
        rulesList.revalidate();
    }

    Map<String, Object> read() {
        Map<String, Object> u = new LinkedHashMap<>();
        boolean lim = limited.getSelectedIndex() == 1;
        u.put("limited", lim);
        if (ask.isSelected()) u.put("ask", true);
        Object pf = payFrom.getSelectedItem();
        if (pf != null && !NO_DICE.equals(pf) && !String.valueOf(pf).isEmpty()) {
            Map<String, Object> pd = new LinkedHashMap<>();
            pd.put("from", String.valueOf(pf));
            pd.put("count", payCount.getValue());
            u.put("payDice", pd);
        }
        if (!lim) return u;
        Object p = pool.getSelectedItem();
        String ps = p == null || OWN.equals(p) ? "" : String.valueOf(p);
        if (ps.isEmpty()) {
            u.put("max", max.value().toJson());
            List<Object> rl = new ArrayList<>();
            for (RuleUI r : rules) rl.add(r.read());
            u.put("replenish", rl);
        } else {
            u.put("pool", ps);
        }
        u.put("cost", cost.getValue());
        if (spendAny.isSelected()) u.put("spendAny", true);
        if (keepOnFail.isSelected()) u.put("keepOnFail", true);
        if (oncePerTurn.isSelected()) u.put("oncePerTurn", true);
        return u;
    }
}

static final class RuleUI {
    final JPanel panel = new JPanel();
    final Multi when;
    final JComboBox<String> all = FeatureEditor.combo("All", "A number");
    final JPanel amountHolder = new JPanel(new BorderLayout());
    FeatureEditor.AmountUI amount;
    final ClassFeatures.Amount init;

    RuleUI(Map<String, Object> r, Runnable onRemove) {
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.setBorder(new EmptyBorder(0, 0, 4, 0));
        Map<String, Object> wi = new LinkedHashMap<>();
        wi.put("values", CustomAssets.list(r, "when"));
        if (r.get("subNums") != null) wi.put("subNums", r.get("subNums"));
        when = new Multi("Replenish when", FeatureSchema.REPLENISH, wi, true);
        init = ClassFeatures.Amount.of(r.get("amount"));
        all.setSelectedIndex(init == null ? 0 : 1);
        amountHolder.setOpaque(false);
        amountHolder.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel top = FeatureEditor.row(when.panel, FeatureEditor.muted("regain"), all, AssetLibraryPanel.iconButton("✕", "Remove this rule", onRemove));
        panel.add(top);
        panel.add(amountHolder);
        all.addActionListener(e -> sync());
        sync();
    }

    void sync() {
        amountHolder.removeAll();
        if (all.getSelectedIndex() == 1) {
            if (amount == null) amount = new FeatureEditor.AmountUI(init != null ? init : ClassFeatures.Amount.fixed(1), false);
            amountHolder.add(amount.panel);
        }
        panel.revalidate();
        panel.repaint();
    }

    Map<String, Object> read() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> w = when.value();
        out.put("when", w.get("values"));
        if (w.containsKey("subNums")) out.put("subNums", w.get("subNums"));
        if (all.getSelectedIndex() == 1 && amount != null) out.put("amount", amount.value().toJson());
        return out;
    }
}

// ===============================================================
// Duration: type, Concentration, ends early (with its own condition)
// ===============================================================
static final class DurationUI {
    final JPanel panel = new JPanel();
    final JComboBox<String> type = FeatureEditor.combo(FeatureSchema.DURATIONS);
    final JComboBox<String> conc, early;
    final JPanel earlyHolder = new JPanel(new BorderLayout());
    ConditionUI endCondition;
    final List<Map<String, Object>> initEnd;

    DurationUI(Map<String, Object> d, boolean passive) {
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        String t = CustomAssets.str(d, "type");
        type.setSelectedItem(t.isEmpty() ? (passive ? FeatureSchema.D_PERM : FeatureSchema.D_INSTANT) : t);
        conc = yesNo(CustomAssets.bool(d, "concentration"));
        early = yesNo(CustomAssets.bool(d, "endsEarly"));
        initEnd = FeatureSchema.entries(d, "endCondition");
        earlyHolder.setOpaque(false);
        earlyHolder.setAlignmentX(Component.LEFT_ALIGNMENT);
        earlyHolder.setBorder(new EmptyBorder(0, 12, 0, 0));
        panel.add(FeatureEditor.row(type, FeatureEditor.muted("Concentration"), conc, FeatureEditor.muted("Ends early if a condition is met"), early));
        panel.add(earlyHolder);
        early.addActionListener(e -> sync());
        sync();
    }

    void sync() {
        earlyHolder.removeAll();
        if (early.getSelectedIndex() == 1) {
            if (endCondition == null) endCondition = new ConditionUI(initEnd, () -> { });
            earlyHolder.add(endCondition.panel);
        }
        panel.revalidate();
        panel.repaint();
    }

    Map<String, Object> read() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", type.getSelectedItem());
        out.put("concentration", conc.getSelectedIndex() == 1);
        boolean e = early.getSelectedIndex() == 1;
        out.put("endsEarly", e);
        if (e) out.put("endCondition", endCondition != null ? endCondition.read() : initEnd);
        return out;
    }
}

// ===============================================================
// The whole Feature body
// ===============================================================
static final class Body {
    final JPanel panel = new JPanel();
    final UsesUI uses;
    final DurationUI duration;
    final EntryList activations, effects;
    final JComboBox<String> magical;
    final ConditionUI condition;

    Body(Map<String, Object> v2, Supplier<List<String>> names) {
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        List<Map<String, Object>> acts = FeatureSchema.entries(v2, "activations");
        boolean passive = acts.isEmpty() || (acts.size() == 1 && FeatureSchema.A_PASSIVE.equals(acts.get(0).get("type")));
        uses = new UsesUI(FeatureSchema.map(v2.get("uses")), names);
        duration = new DurationUI(FeatureSchema.map(v2.get("duration")), passive);
        activations = new EntryList(ACT, acts, () -> { });
        magical = yesNo(CustomAssets.bool(v2, "magical"));
        condition = new ConditionUI(FeatureSchema.entries(v2, "condition"), () -> { });
        effects = new EntryList(EFFECT, FeatureSchema.entries(v2, "effects"), () -> { });
        panel.add(section("Uses", "Unlimited, or a number of uses that come back on rests (or other moments), or spent from a Class Resource.", uses.panel));
        panel.add(section("Duration", "How long what it does lasts. Effects can follow this or set their own.", duration.panel));
        panel.add(section("Activation", "How it's used or what sets it off. You can list several; each shows its own fields.", activations.panel));
        panel.add(section("Magical", "Whether it counts as magic (Antimagic, Counterspell-style rules, the Magic action).", FeatureEditor.row(magical)));
        panel.add(section("Condition", "When it works. Join conditions with AND / OR / NOT and group them with ( ). Two conditions in a row read as AND.", condition.panel));
        panel.add(section("Effects", "What it does. List as many as you like; each shows its own fields.", effects.panel));
    }

    void write(Map<String, Object> out) {
        out.put("uses", uses.read());
        out.put("duration", duration.read());
        out.put("activations", activations.read());
        out.put("magical", magical.getSelectedIndex() == 1);
        out.put("condition", condition.read());
        out.put("effects", effects.read());
    }
}

static JPanel section(String title, String help, JComponent content) {
    JPanel p = new JPanel(new BorderLayout(10, 0));
    p.setBackground(App.SHEET_ROW_ALT);
    p.setBorder(BorderFactory.createCompoundBorder(new EmptyBorder(5, 0, 0, 0),
            BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), new EmptyBorder(6, 8, 6, 8))));
    p.setAlignmentX(Component.LEFT_ALIGNMENT);
    p.setMaximumSize(new Dimension(690, Integer.MAX_VALUE));
    JPanel west = new JPanel();
    west.setLayout(new BoxLayout(west, BoxLayout.Y_AXIS));
    west.setOpaque(false);
    JLabel t = new JLabel(title);
    t.setForeground(App.GOLD);
    t.setFont(new Font("SansSerif", Font.BOLD, 13));
    t.setAlignmentX(Component.LEFT_ALIGNMENT);
    JLabel h = FeatureEditor.help(help);
    h.setAlignmentX(Component.LEFT_ALIGNMENT);
    west.add(t);
    west.add(h);
    west.setPreferredSize(new Dimension(84, 40));
    p.add(west, BorderLayout.WEST);
    p.add(content, BorderLayout.CENTER);
    return p;
}

// ===============================================================
// Class Resources: trackers (a value, or a number of dice of a size) that abilities spend through their Uses row
// ===============================================================
static final class ResourcesUI {
    final JPanel panel = new JPanel();
    final JPanel list = new JPanel();
    final List<ResourceCard> cards = new ArrayList<>();
    final JLabel empty = FeatureEditor.muted("No resources yet.");

    ResourcesUI(List<Map<String, Object>> init) {
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setOpaque(false);
        list.setAlignmentX(Component.LEFT_ALIGNMENT);
        empty.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(list);
        panel.add(empty);
        for (Map<String, Object> m : init) add(m, false);
        JButton addValue = App.overlayButton("+ Add a value tracker", false);
        addValue.setToolTipText("A number of points or uses (Rages, Focus Points, Sorcery Points…)");
        addValue.addActionListener(e -> add(blank(ClassFeatures.R_VALUE), true));
        JButton addDice = App.overlayButton("+ Add a dice tracker", false);
        addDice.setToolTipText("A number of dice of a size (Superiority Dice, Bardic Inspiration…)");
        addDice.addActionListener(e -> add(blank(ClassFeatures.R_DICE), true));
        JButton addRolls = App.overlayButton("+ Add stored rolls", false);
        addRolls.setToolTipText("Dice rolled when it replenishes and kept as numbers to use later (Portent): the maximum is how many, the die their size");
        addRolls.addActionListener(e -> add(blank(ClassFeatures.R_ROLLS), true));
        JPanel bar = FeatureEditor.row(addValue, addDice, addRolls);
        panel.add(bar);
        sync();
    }

    static Map<String, Object> blank(String type) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", "");
        m.put("description", "");
        m.put("type", type);
        m.put("level", 1);
        m.put("max", ClassFeatures.Amount.fixed(2).toJson());
        if (ClassFeatures.R_DICE.equals(type)) m.put("die", ClassFeatures.Amount.fixed(8).toJson());
        if (ClassFeatures.R_ROLLS.equals(type)) m.put("die", ClassFeatures.Amount.fixed(20).toJson());
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("when", new ArrayList<Object>(Collections.singletonList(FeatureSchema.RP_LONG)));
        m.put("replenish", new ArrayList<Object>(Collections.singletonList(r)));
        return m;
    }

    void add(Map<String, Object> m, boolean open) {
        ResourceCard[] self = new ResourceCard[1];
        self[0] = new ResourceCard(m, open, () -> {
            cards.remove(self[0]);
            list.remove(self[0].panel);
            sync();
        });
        cards.add(self[0]);
        list.add(self[0].panel);
        sync();
    }

    void sync() {
        empty.setVisible(cards.isEmpty());
        panel.revalidate();
        panel.repaint();
    }

    List<String> names() {
        List<String> out = new ArrayList<>();
        for (ResourceCard c : cards) if (!c.name.getText().trim().isEmpty()) out.add(c.name.getText().trim());
        return out;
    }

    List<Object> read() {
        List<Object> out = new ArrayList<>();
        for (ResourceCard c : cards) out.add(c.read());
        return out;
    }
}

static final class ResourceCard {
    final JPanel panel = new JPanel();
    final Map<String, Object> orig;
    final JTextField name;
    final JTextArea desc;
    final JComboBox<String> type = FeatureEditor.combo(ClassFeatures.RESOURCE_TYPES);
    final JComboBox<String> level;
    final FeatureEditor.AmountUI max, die;
    final JPanel dieRow, rulesList = new JPanel();
    final List<RuleUI> rules = new ArrayList<>();

    ResourceCard(Map<String, Object> m, boolean open, Runnable onRemove) {
        this.orig = m;
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBackground(App.SHEET_CARD);
        panel.setBorder(BorderFactory.createCompoundBorder(new EmptyBorder(4, 0, 4, 0), BorderFactory.createCompoundBorder(
                BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), BorderFactory.createMatteBorder(0, 3, 0, 0, new Color(230, 150, 90))),
                new EmptyBorder(6, 10, 8, 8))));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.setMaximumSize(new Dimension(740, Integer.MAX_VALUE));
        name = AssetLibraryPanel.textField(CustomAssets.str(m, "name"), "Resource name (e.g. Focus Points)");
        name.setColumns(18);
        String ty0 = CustomAssets.str(m, "type");
        type.setSelectedItem(Arrays.asList(ClassFeatures.RESOURCE_TYPES).contains(ty0) ? ty0 : ClassFeatures.R_VALUE);
        String[] lv = new String[20];
        for (int i = 0; i < 20; i++) lv[i] = "From level " + (i + 1);
        level = FeatureEditor.combo(lv);
        level.setSelectedIndex(Math.max(1, Math.min(20, CustomAssets.intVal(m, "level", 1))) - 1);
        JPanel head = new JPanel(new BorderLayout(8, 0));
        head.setOpaque(false);
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel kind = new JLabel("RESOURCE");
        kind.setForeground(new Color(230, 150, 90));
        kind.setFont(new Font("SansSerif", Font.BOLD, 10));
        JPanel west = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        west.setOpaque(false);
        west.add(kind);
        west.add(type);
        west.add(level);
        head.add(west, BorderLayout.WEST);
        head.add(name, BorderLayout.CENTER);
        head.add(AssetLibraryPanel.iconButton("✕", "Remove this resource", onRemove), BorderLayout.EAST);
        head.setMaximumSize(new Dimension(740, 36));
        panel.add(head);
        desc = AssetLibraryPanel.textArea(CustomAssets.str(m, "description"), 2);
        JScrollPane ds = AssetLibraryPanel.areaScroll(desc, 640);
        ds.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(FeatureEditor.caption("Description (flavor text)"));
        panel.add(ds);
        ClassFeatures.Amount mx = ClassFeatures.Amount.of(m.get("max"));
        max = new FeatureEditor.AmountUI(mx != null ? mx : ClassFeatures.Amount.fixed(2), false);
        ClassFeatures.Amount dz = ClassFeatures.Amount.of(m.get("die"));
        die = new FeatureEditor.AmountUI(dz != null ? dz : ClassFeatures.Amount.fixed(8), true);
        panel.add(labelled("Maximum", max.panel));
        dieRow = labelled("Die size", die.panel);
        panel.add(dieRow);
        rulesList.setLayout(new BoxLayout(rulesList, BoxLayout.Y_AXIS));
        rulesList.setOpaque(false);
        rulesList.setAlignmentX(Component.LEFT_ALIGNMENT);
        List<Map<String, Object>> rs = FeatureSchema.entries(m, "replenish");
        for (Map<String, Object> r : rs) addRule(r);
        JButton addRule = Tokens.smallButton("+ Add a replenish rule", "Another time it comes back, with its own amount");
        addRule.addActionListener(e -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("when", new ArrayList<Object>(Collections.singletonList(FeatureSchema.RP_SHORT)));
            addRule(r);
        });
        JPanel rp = new JPanel();
        rp.setLayout(new BoxLayout(rp, BoxLayout.Y_AXIS));
        rp.setOpaque(false);
        rp.add(rulesList);
        rp.add(FeatureEditor.row(addRule));
        panel.add(labelled("Replenish", rp));
        Runnable sync = () -> {
            dieRow.setVisible(ClassFeatures.R_DICE.equals(type.getSelectedItem()) || ClassFeatures.R_ROLLS.equals(type.getSelectedItem()));
            panel.revalidate();
        };
        type.addActionListener(e -> sync.run());
        sync.run();
    }

    void addRule(Map<String, Object> r) {
        RuleUI[] self = new RuleUI[1];
        self[0] = new RuleUI(r, () -> {
            rules.remove(self[0]);
            rulesList.remove(self[0].panel);
            rulesList.revalidate();
            rulesList.repaint();
        });
        rules.add(self[0]);
        rulesList.add(self[0].panel);
        rulesList.revalidate();
    }

    Map<String, Object> read() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name.getText().trim());
        out.put("description", desc.getText().trim());
        String t = String.valueOf(type.getSelectedItem());
        out.put("type", t);
        out.put("level", level.getSelectedIndex() + 1);
        out.put("max", max.value().toJson());
        if (ClassFeatures.R_DICE.equals(t) || ClassFeatures.R_ROLLS.equals(t)) out.put("die", die.value().toJson());
        List<Object> rl = new ArrayList<>();
        for (RuleUI r : rules) rl.add(r.read());
        out.put("replenish", rl);
        if (orig.get("formerly") != null) out.put("formerly", orig.get("formerly")); // older pool names (save migration)
        return out;
    }
}
}
