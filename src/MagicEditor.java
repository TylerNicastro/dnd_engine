import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import java.awt.*;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.util.*;
import java.util.List;

// The class editor's Magic controls, shared by the Magic tab (a class) and each subclass card (a subclass with its own
// spellcasting, like the Eldritch Knight). Everything the creation wizard, level up, the sheet and Combat need about a
// caster is set here and saved in the JSON documented at the top of ClassData:
//   Casting       caster type, spellcasting ability, focus, ritual casting, what a Long Rest lets it change
//   Spell slots   progression (Full / Half / Third / Pact Magic / Custom). Custom = its own 20 × 9 slot table (+ how it counts
//                 when multiclassing); Pact Magic can have its own slot count / slot level table. Standard ones show a preview.
//   Per level     cantrips known, prepared / known spells, cantrips and spells it may replace on gaining the level
//   Spellbook     spells at level 1 and per level after (Spellbook casters)
// Spell lists (SpellListsUI) are separate: a class or subclass can unlock lists without casting spells itself (Wild Heart).
// Only names and descriptions are typed; numbers are small cells (type a number, or Up / Down arrows).
final class MagicEditor {
private MagicEditor() { }

// ===============================================================
// Spellcasting settings
// ===============================================================
static final class UI {
    final JPanel panel = ClassEditor.column();
    final JCheckBox on;
    final JComboBox<String> type = ClassEditor.combo(ClassData.CASTER_TYPES), ability = ClassEditor.combo("INT", "WIS", "CHA"),
            focus = ClassEditor.combo(SpellData.FOCUSES), ritual = ClassEditor.combo(SpellData.RITUALS),
            restSwap = ClassEditor.combo(SpellData.REST_SWAPS), progression = ClassEditor.combo(ClassData.PROGRESSIONS),
            multiclass = ClassEditor.combo(ClassData.MULTICLASS_SLOTS);
    final NumTable perLevel, slots, pact;
    final JCheckBox customPact = ClassEditor.check("Use my own Pact Magic table (instead of the 2024 Warlock table)");
    final JSpinner bookStart, bookPer;
    final JPanel bookRow, slotHolder = ClassEditor.column(), slotPreview = ClassEditor.column();
    private final String template;

    UI(Map<String, Object> src, String onLabel, String template) {
        this.template = template.isEmpty() ? ClassData.T_FULL : template;
        on = ClassEditor.check(onLabel);
        on.setSelected(CustomAssets.bool(src, "spellcaster"));
        String ct = CustomAssets.str(src, "casterType");
        type.setSelectedItem(ct.isEmpty() ? SpellData.PREPARED : ct);
        ability.setSelectedItem(CustomAssets.str(src, "spellcastingAbility").isEmpty() ? "INT" : CustomAssets.str(src, "spellcastingAbility"));
        focus.setSelectedItem(CustomAssets.str(src, "spellcastingFocus").isEmpty() ? "None" : CustomAssets.str(src, "spellcastingFocus"));
        ritual.setSelectedItem(CustomAssets.str(src, "ritualCasting").isEmpty() ? SpellData.RITUAL_NONE : CustomAssets.str(src, "ritualCasting"));
        String rs = CustomAssets.str(src, "restSwap");
        restSwap.setSelectedItem(rs.isEmpty() ? ClassData.defaultRestSwap(String.valueOf(type.getSelectedItem())) : rs);
        progression.setSelectedItem(CustomAssets.str(src, "slotProgression").isEmpty() ? ClassData.P_FULL : CustomAssets.str(src, "slotProgression"));
        multiclass.setSelectedItem(CustomAssets.str(src, "multiclassSlots").isEmpty() ? ClassData.P_FULL : CustomAssets.str(src, "multiclassSlots"));
        // a caster type change moves the Long Rest rule to that type's usual one (it can still be changed after)
        type.addActionListener(e -> restSwap.setSelectedItem(ClassData.defaultRestSwap(String.valueOf(type.getSelectedItem()))));

        // ---- per level: cantrips, prepared, replacements ----
        perLevel = new NumTable(new String[]{"Cantrips", "Prepared", "Replace cantrips", "Replace spells"}, new int[]{30, 60, 10, 10},
                new String[]{"Cantrips known at class level %d", "Prepared / known spells at class level %d",
                        "Cantrips it can swap for others when it reaches class level %d", "Prepared / known spells it can swap when it reaches class level %d"});
        perLevel.setColumn(0, ClassData.table(src, "cantripTable", ClassData.NONE));
        perLevel.setColumn(1, ClassData.table(src, "preparedTable", ClassData.NONE));
        perLevel.setColumn(2, ClassData.table(src, "cantripSwapTable", ClassData.ONES));
        perLevel.setColumn(3, ClassData.table(src, "spellSwapTable", ClassData.ONES));

        // ---- slots: custom table, pact table ----
        String[] lv = new String[9];
        String[] tips = new String[9];
        for (int i = 0; i < 9; i++) {
            lv[i] = SpellData.ordinal(i + 1);
            tips[i] = "Level " + (i + 1) + " spell slots at class level %d";
        }
        int[] caps = new int[9];
        Arrays.fill(caps, 9);
        slots = new NumTable(lv, caps, tips);
        int[][] st = ClassData.slotTable(src);
        slots.setRows(st != null ? st : ClassData.standardSlots(ClassData.P_FULL));
        pact = new NumTable(new String[]{"Pact slots", "Slot level"}, new int[]{9, 9},
                new String[]{"Pact Magic slots at class level %d", "The level of every Pact Magic slot at class level %d"});
        int[][] dp = ClassData.standardPact();
        boolean hasPact = src.get("pactSlotTable") instanceof List && !((List<?>) src.get("pactSlotTable")).isEmpty();
        customPact.setSelected(hasPact);
        pact.setColumn(0, ClassData.table(src, "pactSlotTable", dp[0]));
        pact.setColumn(1, ClassData.table(src, "pactLevelTable", dp[1]));

        bookStart = AssetLibraryPanel.spinner(CustomAssets.intVal(src, "spellbookStart", 6), 0, 30);
        bookPer = AssetLibraryPanel.spinner(CustomAssets.intVal(src, "spellbookPerLevel", 2), 0, 10);
        bookRow = ClassEditor.row(ClassEditor.muted("Spells in the book at level 1"), bookStart, ClassEditor.muted("then per level"), bookPer,
                ClassEditor.help("Spellbook casters learn these spells into the book for free (level up asks for them) and prepare spells from the book."));

        // ---- layout ----
        JPanel details = ClassEditor.column();
        JPanel casting = card("Casting");
        casting.add(ClassEditor.row(label("Caster type"), type, ClassEditor.help("Prepared: change prepared spells after a Long Rest (Cleric, Druid, Paladin). "
                + "Learned: change only when gaining a level (Bard, Sorcerer, Warlock). Spellbook: learn spells into a book and prepare from it (Wizard).")));
        casting.add(ClassEditor.row(label("Spellcasting ability"), ability, ClassEditor.help("Sets the spell save DC (8 + Proficiency Bonus + modifier) and the spell attack bonus.")));
        casting.add(ClassEditor.row(label("Spellcasting focus"), focus, ClassEditor.help("What the character can use instead of Material components without a cost. Shown on the sheet.")));
        casting.add(ClassEditor.row(label("Ritual casting"), ritual, ClassEditor.help("Which spells with the Ritual tag it can cast as Rituals (10 minutes longer, no spell slot).")));
        casting.add(ClassEditor.row(label("After a Long Rest, change"), restSwap, ClassEditor.help("How many prepared spells the character can change after a Long Rest. "
                + "Level up always offers the replacements in the per-level table below.")));
        casting.add(bookRow);
        details.add(casting);

        JPanel slotCard = card("Spell slots");
        slotCard.add(ClassEditor.row(label("Slot progression"), progression, ClassEditor.help("Full: slots up to level 9 (Wizard). Half: up to level 5, round up (Paladin). "
                + "Third: up to level 4 (Eldritch Knight). Pact Magic: a few slots of one level that return on a Short Rest (Warlock). "
                + "Custom: type the slots for every class level yourself.")));
        slotCard.add(slotHolder);
        details.add(slotCard);

        JPanel levelCard = card("Spells per level");
        levelCard.add(note("Cantrips known and prepared / known spells at each class level, and how many of each the character may replace "
                + "when it reaches that level (level up offers the swaps)."));
        levelCard.add(perLevel.panel);
        JButton reset = Tokens.smallButton("Reset to the " + this.template + " defaults", "Put the template's cantrip and prepared numbers back");
        reset.addActionListener(e -> {
            Map<String, Object> d = new LinkedHashMap<>();
            ClassData.applyMagicTemplate(d, this.template);
            perLevel.setColumn(0, ClassData.table(d, "cantripTable", ClassData.NONE));
            perLevel.setColumn(1, ClassData.table(d, "preparedTable", ClassData.NONE));
            perLevel.setColumn(2, ClassData.ONES);
            perLevel.setColumn(3, ClassData.ONES);
        });
        JButton noSwaps = Tokens.smallButton("No replacements", "Set both replacement columns to 0 at every level");
        noSwaps.addActionListener(e -> {
            perLevel.setColumn(2, ClassData.NONE);
            perLevel.setColumn(3, ClassData.NONE);
        });
        levelCard.add(ClassEditor.row(reset, noSwaps));
        details.add(levelCard);

        panel.add(ClassEditor.row(on));
        panel.add(details);
        Runnable sync = () -> {
            setEnabledDeep(details, on.isSelected());
            bookRow.setVisible(SpellData.SPELLBOOK.equals(type.getSelectedItem()));
            rebuildSlots();
            panel.revalidate();
            panel.repaint();
        };
        on.addActionListener(e -> sync.run());
        type.addActionListener(e -> sync.run());
        progression.addActionListener(e -> sync.run());
        customPact.addActionListener(e -> sync.run());
        sync.run();
    }

    // The slot area for the chosen progression: an editable table (Custom / own Pact table) or a read-only preview
    private void rebuildSlots() {
        slotHolder.removeAll();
        String p = String.valueOf(progression.getSelectedItem());
        if (ClassData.P_CUSTOM.equals(p)) {
            slotHolder.add(note("Slots of each spell level at every class level. The highest level with a slot is the highest spell level "
                    + "the class can learn or prepare. Start from a standard table, then change any number."));
            JPanel from = ClassEditor.row(ClassEditor.muted("Start from:"));
            for (String std : new String[]{ClassData.P_FULL, ClassData.P_HALF, ClassData.P_THIRD}) {
                JButton b = Tokens.smallButton(std, "Fill the table with the " + std + " caster slots");
                b.addActionListener(e -> slots.setRows(ClassData.standardSlots(std)));
                from.add(b);
            }
            JButton clear = Tokens.smallButton("Empty", "Set every slot to 0");
            clear.addActionListener(e -> slots.setRows(new int[20][9]));
            from.add(clear);
            slotHolder.add(from);
            slotHolder.add(slots.panel);
            slotHolder.add(ClassEditor.row(label("When multiclassing, its levels count as"), multiclass,
                    ClassEditor.help("A single-class character uses the table above. With other casting classes, the 2024 multiclass table adds up "
                            + "caster levels: Full = every level, Half = half (round up), Third = a third (round down), None = it adds nothing.")));
        } else if (ClassData.P_PACT.equals(p)) {
            slotHolder.add(note("Pact Magic slots are all the same level and come back on a Short or Long Rest. They're kept apart from "
                    + "other classes' slots, and Pact levels from several classes add up."));
            slotHolder.add(ClassEditor.row(customPact));
            if (customPact.isSelected()) {
                JButton std = Tokens.smallButton("Reset to the Warlock table", "Put the 2024 Warlock numbers back");
                std.addActionListener(e -> {
                    int[][] d = ClassData.standardPact();
                    pact.setColumn(0, d[0]);
                    pact.setColumn(1, d[1]);
                });
                slotHolder.add(ClassEditor.row(std));
                slotHolder.add(pact.panel);
            } else {
                slotHolder.add(preview(p));
            }
        } else {
            slotHolder.add(note("Standard " + p + " caster slots (preview). Pick Custom to set your own numbers."));
            slotHolder.add(preview(p));
        }
        slotHolder.revalidate();
        slotHolder.repaint();
    }

    // Read-only slot table of a standard progression
    private JComponent preview(String p) {
        boolean isPact = ClassData.P_PACT.equals(p);
        String[] cols = isPact ? new String[]{"Pact slots", "Slot level"} : new String[]{"1st", "2nd", "3rd", "4th", "5th", "6th", "7th", "8th", "9th"};
        NumTable t = new NumTable(cols, null, null);
        if (isPact) {
            int[][] d = ClassData.standardPact();
            t.setColumn(0, d[0]);
            t.setColumn(1, d[1]);
        } else {
            t.setRows(ClassData.standardSlots(p));
        }
        t.setEditable(false);
        return t.panel;
    }

    void write(Map<String, Object> out) {
        out.put("spellcaster", on.isSelected());
        out.put("casterType", String.valueOf(type.getSelectedItem()));
        out.put("spellcastingAbility", String.valueOf(ability.getSelectedItem()));
        out.put("spellcastingFocus", String.valueOf(focus.getSelectedItem()));
        out.put("ritualCasting", String.valueOf(ritual.getSelectedItem()));
        out.put("restSwap", String.valueOf(restSwap.getSelectedItem()));
        String p = String.valueOf(progression.getSelectedItem());
        out.put("slotProgression", p);
        out.put("cantripTable", ClassData.ints(perLevel.column(0)));
        out.put("preparedTable", ClassData.ints(perLevel.column(1)));
        int[] cs = perLevel.column(2), ss = perLevel.column(3);
        // tables equal to the default (1 at every level) aren't saved
        if (Arrays.equals(cs, ClassData.ONES)) out.remove("cantripSwapTable");
        else out.put("cantripSwapTable", ClassData.ints(cs));
        if (Arrays.equals(ss, ClassData.ONES)) out.remove("spellSwapTable");
        else out.put("spellSwapTable", ClassData.ints(ss));
        out.put("spellbookStart", bookStart.getValue());
        out.put("spellbookPerLevel", bookPer.getValue());
        if (ClassData.P_CUSTOM.equals(p)) {
            out.put("slotTable", ClassData.slotRows(slots.rows()));
            out.put("multiclassSlots", String.valueOf(multiclass.getSelectedItem()));
        } else {
            out.remove("slotTable");
            out.remove("multiclassSlots");
        }
        if (ClassData.P_PACT.equals(p) && customPact.isSelected()) {
            out.put("pactSlotTable", ClassData.ints(pact.column(0)));
            out.put("pactLevelTable", ClassData.ints(pact.column(1)));
        } else {
            out.remove("pactSlotTable");
            out.remove("pactLevelTable");
        }
    }
}

// ===============================================================
// Spell lists: the Magic List Unlock entries of a class or subclass ("spellLists")
// ===============================================================
static final class SpellListsUI {
    final JPanel panel = ClassEditor.column();
    private final JPanel rowsPanel = ClassEditor.column();
    private final List<ListRow> rows = new ArrayList<>();
    private final boolean subclass;

    SpellListsUI(List<Map<String, Object>> entries, boolean subclass) {
        this.subclass = subclass;
        panel.add(note(subclass
                ? "Lists this subclass unlocks, each from a class level: usually its subclass spells, always prepared (Life Domain Spells). "
                + "Always-prepared spells only appear once the character can cast spells of their level, and don't count against prepared spells."
                : "The spell lists the class chooses its spells from, and lists it always has prepared, each from a class level. "
                + "Add a second list later (Magical Secrets), cap it at a spell level, or give a list free casts per Long Rest. "
                + "Lists themselves live in the Asset Library's Lists category."));
        panel.add(rowsPanel);
        JButton add = App.overlayButton("+ Add spell list", true);
        add.addActionListener(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("level", subclass ? 3 : 1);
            m.put("name", "");
            m.put("list", "");
            m.put("listMode", subclass ? ClassFeatures.L_ALWAYS : ClassFeatures.L_CHOOSE);
            rows.add(new ListRow(m));
            relayout();
        });
        panel.add(ClassEditor.row(add));
        for (Map<String, Object> e : entries) rows.add(new ListRow(e));
        relayout();
    }

    private void relayout() {
        rowsPanel.removeAll();
        rows.sort(Comparator.comparingInt(ListRow::level));
        for (ListRow r : rows) {
            rowsPanel.add(r.panel);
            rowsPanel.add(Box.createRigidArea(new Dimension(0, 6)));
        }
        if (rows.isEmpty()) rowsPanel.add(ClassEditor.muted(subclass ? "No spell lists." : "No spell lists yet: the class uses spells tagged with its name."));
        rowsPanel.revalidate();
        rowsPanel.repaint();
    }

    List<Object> read() {
        List<Object> out = new ArrayList<>();
        for (ListRow r : rows) out.add(r.read());
        return out;
    }

    // One list: level, list, how it's used, name / cap / Arcanum level, description and free casts
    private final class ListRow {
        final JPanel panel = new JPanel(new BorderLayout(0, 4));
        final Map<String, Object> orig;
        final JSpinner level, spellLevel;
        final JComboBox<String> list, mode, upTo;
        final JTextField name;
        final JTextArea desc;
        final FeatureEditor.OptAmount free;

        ListRow(Map<String, Object> m) {
            orig = m;
            Map<String, Object> asList = new LinkedHashMap<>(m);
            asList.put("kind", ClassFeatures.K_LIST); // parsed as a list ability (without "kind" it would read as a Feature)
            ClassFeatures.Feature f = ClassFeatures.parse(asList);
            panel.setBackground(App.SHEET_ROW_ALT);
            panel.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), BorderFactory.createMatteBorder(0, 4, 0, 0, new Color(170, 120, 220))),
                    new EmptyBorder(6, 10, 6, 6)));
            panel.setAlignmentX(Component.LEFT_ALIGNMENT);
            panel.setMaximumSize(new Dimension(760, Integer.MAX_VALUE));
            level = AssetLibraryPanel.spinner(f.level, 1, 20);
            level.setPreferredSize(new Dimension(64, 30));
            level.setMaximumSize(new Dimension(64, 30));
            level.addChangeListener(e -> SwingUtilities.invokeLater(SpellListsUI.this::relayout));
            List<String> lists = new ArrayList<>();
            lists.add("");
            lists.addAll(ClassData.listNames());
            if (!f.list.isEmpty() && !lists.contains(f.list)) lists.add(f.list);
            list = ClassEditor.combo(lists.toArray(new String[0]));
            list.setSelectedItem(f.list);
            list.setMaximumRowCount(16);
            list.setRenderer(new DefaultListCellRenderer() {
                @Override
                public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean foc) {
                    return super.getListCellRendererComponent(l, v == null || "".equals(v) ? "(spells tagged with this class)" : v, i, sel, foc);
                }
            });
            mode = ClassEditor.combo(ClassFeatures.LIST_MODES);
            mode.setSelectedItem(f.listMode);
            String[] caps = new String[11];
            caps[0] = "Any level it can cast";
            caps[1] = "Cantrips only";
            for (int i = 1; i <= 9; i++) caps[i + 1] = "Up to level " + i;
            upTo = ClassEditor.combo(caps);
            upTo.setSelectedIndex(f.upTo + 1);
            mode.setPreferredSize(new Dimension(250, mode.getPreferredSize().height));
            list.setPreferredSize(new Dimension(300, list.getPreferredSize().height));
            spellLevel = AssetLibraryPanel.spinner(Math.max(1, f.spellLevel), 1, 9);
            spellLevel.setPreferredSize(new Dimension(64, 30));
            name = AssetLibraryPanel.textField(CustomAssets.str(m, "name"), "Name shown on the sheet (optional: the list's name)");
            name.setColumns(18);
            name.setMaximumSize(new Dimension(260, 32));
            desc = AssetLibraryPanel.textArea(f.description, 2);
            free = new FeatureEditor.OptAmount("Cast its spells without a slot this many times per Long Rest (Favored Enemy, Paladin's Smite)",
                    f.freeCasts, ClassFeatures.Amount.fixed(1));

            JButton info = Tokens.smallButton("Spells", "See the spells on this list");
            info.addActionListener(e -> {
                Object l = list.getSelectedItem();
                Map<String, Object> la = l == null || "".equals(l) ? null : ClassData.list(String.valueOf(l));
                if (la != null) AssetLibraryPanel.showListDetail(info, la, null);
                else App.showInfoOverlay(info, "Spells tagged with this class", "Spell list",
                        "With no list picked, the class uses every spell whose class tags include its name.", null);
            });
            JPanel line1 = ClassEditor.row(label("From class level"), level, list, info);
            line1.add(AssetLibraryPanel.iconButton("✕", "Remove this spell list", () -> {
                rows.remove(this);
                relayout();
            }));
            JLabel capLabel = small("Spell levels"), arcLabel = small("Spell level");
            JComponent capHelp = ClassEditor.help("Limit this list to cantrips, or to spells up to a level (on top of what the class can cast at that level).");
            JComponent arcHelp = ClassEditor.help("Mystic Arcanum: the player picks one spell of this level from the class's lists at this class level, "
                    + "and casts it once per Long Rest without a slot.");
            JPanel line2 = ClassEditor.row(label("How it's used"), mode, ClassEditor.help("Choose from: the class prepares / learns its spells from this list. "
                    + "Always prepared: its spells of levels the class can cast are always prepared. One spell of a set level: Mystic Arcanum."),
                    capLabel, upTo, capHelp, arcLabel, spellLevel, arcHelp);
            JPanel more = ClassEditor.column();
            more.add(ClassEditor.caption("Description (shown on the sheet)"));
            JScrollPane ds = AssetLibraryPanel.areaScroll(desc, 640);
            ds.setAlignmentX(Component.LEFT_ALIGNMENT);
            more.add(ds);
            more.add(free.panel);
            more.setVisible(false);
            String closed = f.freeCasts != null ? "Description & free casts ✓" : "Description & free casts";
            JButton toggle = Tokens.smallButton(closed, "Show or hide the rest of this list's settings");
            toggle.addActionListener(e -> {
                more.setVisible(!more.isVisible());
                toggle.setText(more.isVisible() ? "Hide details" : closed);
                panel.revalidate();
            });
            JPanel body = ClassEditor.column();
            body.add(line1);
            body.add(line2);
            body.add(ClassEditor.row(label("Name"), name, toggle));
            body.add(more);
            Runnable sync = () -> {
                boolean arc = ClassFeatures.L_ARCANUM.equals(mode.getSelectedItem());
                arcLabel.setVisible(arc);
                spellLevel.setVisible(arc);
                arcHelp.setVisible(arc);
                capLabel.setVisible(!arc);
                upTo.setVisible(!arc);
                capHelp.setVisible(!arc);
                free.panel.setVisible(ClassFeatures.L_ALWAYS.equals(mode.getSelectedItem()));
                panel.revalidate();
            };
            mode.addActionListener(e -> sync.run());
            sync.run();
            panel.add(body, BorderLayout.CENTER);
        }

        int level() { return (Integer) level.getValue(); }

        Map<String, Object> read() {
            Map<String, Object> out = CustomAssets.deepCopy(orig); // keeps extras such as "passive" (Druidic's language)
            out.remove("kind");
            out.remove("activation");
            out.put("level", level());
            out.put("name", name.getText().trim());
            out.put("description", desc.getText().trim());
            Object l = list.getSelectedItem();
            out.put("list", l == null ? "" : String.valueOf(l));
            String lm = String.valueOf(mode.getSelectedItem());
            out.put("listMode", lm);
            if (ClassFeatures.L_ARCANUM.equals(lm)) out.put("spellLevel", spellLevel.getValue());
            else out.remove("spellLevel");
            int cap = upTo.getSelectedIndex() - 1;
            if (cap >= 0 && !ClassFeatures.L_ARCANUM.equals(lm)) out.put("upTo", cap);
            else out.remove("upTo");
            if (ClassFeatures.L_ALWAYS.equals(lm) && free.on()) out.put("freeCasts", free.value().toJson());
            else out.remove("freeCasts");
            return out;
        }
    }
}

// ===============================================================
// A 20-row table of small number cells (one row per class level)
// ===============================================================
static final class NumTable {
    final JPanel panel;
    private final NumCell[][] cells;
    private final int cols;

    // caps: highest value per column (null = read-only display); tips: "%d" = the class level
    NumTable(String[] headers, int[] caps, String[] tips) {
        cols = headers.length;
        cells = new NumCell[20][cols];
        JPanel grid = new JPanel(new GridBagLayout());
        grid.setOpaque(false);
        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.BOTH;
        g.insets = new Insets(1, 1, 1, 1);
        g.gridy = 0;
        g.gridx = 0;
        grid.add(head("Level"), g);
        for (int c = 0; c < cols; c++) {
            g.gridx = c + 1;
            g.weightx = 1;
            grid.add(head(headers[c]), g);
        }
        for (int r = 0; r < 20; r++) {
            g.gridy = r + 1;
            g.gridx = 0;
            g.weightx = 0;
            JLabel lv = new JLabel(String.valueOf(r + 1), SwingConstants.CENTER);
            lv.setForeground(App.GOLD);
            lv.setFont(new Font("SansSerif", Font.BOLD, 12));
            lv.setOpaque(true);
            lv.setBackground(r % 2 == 0 ? App.SHEET_CARD : App.SHEET_ROW_ALT);
            lv.setPreferredSize(new Dimension(44, 24));
            grid.add(lv, g);
            for (int c = 0; c < cols; c++) {
                g.gridx = c + 1;
                g.weightx = 1;
                NumCell cell = new NumCell(caps == null ? 99 : caps[c]);
                cell.setBackground(r % 2 == 0 ? App.BG_FIELD : App.SHEET_ROW_ALT);
                if (tips != null && tips[c] != null) cell.setToolTipText(String.format(tips[c], r + 1));
                final int row = r, col = c;
                cell.addKeyListener(new KeyAdapter() {
                    @Override
                    public void keyPressed(KeyEvent e) { // Enter / Tab-like movement down the column
                        if (e.getKeyCode() == KeyEvent.VK_ENTER && row < 19) cells[row + 1][col].requestFocusInWindow();
                    }
                });
                cells[r][c] = cell;
                grid.add(cell, g);
            }
        }
        if (caps == null) setEditable(false);
        int w = 44 + cols * (cols > 4 ? 56 : 120);
        panel = new JPanel(new BorderLayout()) {
            @Override
            public Dimension getMaximumSize() { return new Dimension(Math.max(w, 720), getPreferredSize().height); }
        };
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.setBorder(new EmptyBorder(4, 0, 4, 0));
        panel.add(grid, BorderLayout.CENTER);
    }

    private static JLabel head(String text) {
        JLabel l = new JLabel("<html><div style='text-align:center'>" + App.escapeHtml(text) + "</div></html>", SwingConstants.CENTER);
        l.setForeground(App.TEXT_MUTED);
        l.setFont(new Font("SansSerif", Font.BOLD, 10));
        l.setBorder(new EmptyBorder(2, 2, 4, 2));
        return l;
    }

    void setEditable(boolean on) {
        for (NumCell[] row : cells) for (NumCell c : row) {
            c.setEditable(on);
            c.setFocusable(on);
            if (!on) c.setForeground(App.TEXT_MUTED);
        }
    }

    int[] column(int c) {
        int[] out = new int[20];
        for (int r = 0; r < 20; r++) out[r] = cells[r][c].value();
        return out;
    }

    void setColumn(int c, int[] values) {
        for (int r = 0; r < 20; r++) cells[r][c].setValue(values == null || r >= values.length ? 0 : values[r]);
    }

    int[][] rows() {
        int[][] out = new int[20][cols];
        for (int r = 0; r < 20; r++) for (int c = 0; c < cols; c++) out[r][c] = cells[r][c].value();
        return out;
    }

    void setRows(int[][] t) {
        for (int r = 0; r < 20; r++) for (int c = 0; c < cols; c++) cells[r][c].setValue(t != null && r < t.length && c < t[r].length ? t[r][c] : 0);
    }
}

// A small centered number field: digits only, Up / Down arrows add or take one, capped at `max`. A 0 shows as a dim "–".
static final class NumCell extends JTextField {
    private final int max;

    NumCell(int max) {
        super(2);
        this.max = max;
        setHorizontalAlignment(SwingConstants.CENTER);
        setFont(new Font("SansSerif", Font.PLAIN, 13));
        setForeground(App.TEXT_LIGHT);
        setCaretColor(App.TEXT_LIGHT);
        setBorder(new EmptyBorder(3, 2, 3, 2));
        setPreferredSize(new Dimension(40, 24));
        ((AbstractDocument) getDocument()).setDocumentFilter(new DocumentFilter() {
            @Override
            public void insertString(FilterBypass fb, int off, String s, AttributeSet a) throws BadLocationException {
                if (s != null && s.matches("\\d*")) super.insertString(fb, off, s, a);
            }
            @Override
            public void replace(FilterBypass fb, int off, int len, String s, AttributeSet a) throws BadLocationException {
                if (s == null || s.matches("\\d*")) super.replace(fb, off, len, s, a);
            }
        });
        addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (!isEditable()) return;
                if (e.getKeyCode() == KeyEvent.VK_UP) { setValue(value() + 1); e.consume(); }
                else if (e.getKeyCode() == KeyEvent.VK_DOWN) { setValue(value() - 1); e.consume(); }
            }
        });
        getDocument().addDocumentListener(ClassEditor.docListener(this::tint));
        addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) { selectAll(); }
            @Override
            public void focusLost(FocusEvent e) { setValue(value()); }
        });
    }

    int value() {
        String t = getText().trim();
        if (t.isEmpty()) return 0;
        try {
            return Math.max(0, Math.min(max, Integer.parseInt(t.length() > 4 ? t.substring(0, 4) : t)));
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    void setValue(int v) {
        setText(String.valueOf(Math.max(0, Math.min(max, v))));
    }

    // zeros are dimmed so the numbers that matter stand out
    private void tint() {
        if (!isEditable()) return;
        setForeground(value() == 0 ? App.TEXT_MUTED : App.TEXT_LIGHT);
    }
}

// ===============================================================
// Small helpers
// ===============================================================
static JPanel card(String title) {
    JPanel c = new JPanel();
    c.setLayout(new BoxLayout(c, BoxLayout.Y_AXIS));
    c.setBackground(App.SHEET_CARD);
    c.setBorder(BorderFactory.createCompoundBorder(new EmptyBorder(6, 0, 6, 0),
            BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), new EmptyBorder(8, 12, 10, 12))));
    c.setAlignmentX(Component.LEFT_ALIGNMENT);
    c.setMaximumSize(new Dimension(780, Integer.MAX_VALUE));
    JLabel t = new JLabel(title.toUpperCase());
    t.setForeground(App.GOLD);
    t.setFont(new Font("SansSerif", Font.BOLD, 12));
    t.setBorder(new EmptyBorder(0, 0, 6, 0));
    t.setAlignmentX(Component.LEFT_ALIGNMENT);
    c.add(t);
    return c;
}

static JLabel label(String text) {
    JLabel l = new JLabel(text);
    l.setForeground(App.TEXT_LIGHT);
    l.setFont(new Font("SansSerif", Font.PLAIN, 13));
    l.setPreferredSize(new Dimension(Math.max(l.getPreferredSize().width, 150), 26));
    return l;
}

static JLabel small(String text) {
    JLabel l = new JLabel(text);
    l.setForeground(App.TEXT_MUTED);
    l.setFont(new Font("SansSerif", Font.PLAIN, 12));
    return l;
}

static JLabel note(String text) {
    JLabel l = new JLabel("<html><div style='width:560px'>" + App.escapeHtml(text) + "</div></html>");
    l.setForeground(App.TEXT_MUTED);
    l.setFont(new Font("SansSerif", Font.PLAIN, 12));
    l.setBorder(new EmptyBorder(0, 0, 6, 0));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    return l;
}

static void setEnabledDeep(Component c, boolean on) {
    c.setEnabled(on);
    if (c instanceof Container) for (Component k : ((Container) c).getComponents()) setEnabledDeep(k, on);
}
}
