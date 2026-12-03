import javax.swing.*;
import javax.swing.border.Border;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.border.MatteBorder;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.List;

// App settings (main menu → Settings), saved to settings.json in the user folder (DataPaths.userFile):
//   width   how much of the window's width the screens may use, in percent. 33 = normal (content keeps its own
//           width, about the middle third of a wide screen); 100 = the whole width. UiZoom.wide(...) widens every
//           capped width (maximum sizes of 400 px or more, App.MaxWidthCenterLayout) between the two.
//   theme   a color theme (THEMES). Each theme sets the palette constants at the top of App (BG_DARK ... SHEET_HOVER);
//           paint code reads them live, and recolor(...) swaps the colors already set on components (backgrounds,
//           text, borders, the gold / muted colors inside HTML labels). Components built later get the new values,
//           and UiZoom passes freshly added components through recolorNew(...) for colors written as literals.
final class Settings {
private Settings() { }

static final String FILE = "settings.json";
static final int WIDTH_NORMAL = 33;

static int width = WIDTH_NORMAL;
static String theme = "Arcane Night";

// ===============================================================
// Themes: BG_DARK, BG_PANEL, BG_FIELD, ACCENT, ACCENT_HOVER, GOLD, TEXT_LIGHT, TEXT_MUTED,
//         SHEET_BG, SHEET_CARD, SHEET_ROW_ALT, SHEET_BORDER, SHEET_HOVER   (GOLD_SOFT = GOLD at alpha 130)
// ===============================================================
static final String[] SLOT_NAMES = {"Background", "Panels", "Fields", "Accent", "Accent (hover)", "Highlight", "Text", "Muted text",
        "Sheet background", "Cards", "Alternate rows", "Borders", "Hover"};
static final LinkedHashMap<String, int[]> THEMES = new LinkedHashMap<>();
static {
    THEMES.put("Arcane Night", new int[]{0x1E1B26, 0x282433, 0x322E3D, 0xC62828, 0xDC3C3C, 0xD4AF37, 0xEBE6DC, 0xAAA5A0,
            0x1E202C, 0x252836, 0x2A2E3F, 0x3A3F55, 0x34394F});
    THEMES.put("Midnight Blue", new int[]{0x141A26, 0x1C2434, 0x263042, 0x2F6FD0, 0x4A88E8, 0xE2B84A, 0xE6ECF5, 0x9AA6B8,
            0x121824, 0x1A2232, 0x212B3E, 0x34425C, 0x2C3A52});
    THEMES.put("Emerald Grove", new int[]{0x141E1A, 0x1B2822, 0x24342C, 0x2E8B57, 0x3FA86C, 0xD9C36A, 0xE6EFE6, 0xA2B2A6,
            0x12201A, 0x1A2A22, 0x20332A, 0x335244, 0x2A4237});
    THEMES.put("Crimson Keep", new int[]{0x1E1214, 0x2A191C, 0x362125, 0xB3261E, 0xD43C33, 0xE0A84A, 0xF0E4E0, 0xB8A3A0,
            0x1C1113, 0x26171A, 0x2E1C20, 0x4A2E33, 0x3B252A});
    THEMES.put("Slate", new int[]{0x1B1C1E, 0x242528, 0x2E3034, 0x2A9D8F, 0x38B8A8, 0xE9C46A, 0xECECEC, 0xA7A9AD,
            0x19191B, 0x222326, 0x2A2B2F, 0x3E4046, 0x35373C});
    THEMES.put("Amethyst", new int[]{0x1A1424, 0x241C32, 0x2E2540, 0x8E44AD, 0xA95CC9, 0xE8C15A, 0xEEE6F5, 0xAFA3BD,
            0x181222, 0x221A30, 0x2A213B, 0x433657, 0x382C4C});
    THEMES.put("High Contrast", new int[]{0x000000, 0x0D0D0D, 0x1A1A1A, 0xE53935, 0xFF5A52, 0xFFD54A, 0xFFFFFF, 0xD0D0D0,
            0x050505, 0x111111, 0x1C1C1C, 0x6A6A6A, 0x2A2A2A});
}
static final String DEFAULT_THEME = "Arcane Night";

// ===============================================================
// Load / save
// ===============================================================
static void load() {
    try {
        java.nio.file.Path p = DataPaths.userFile(FILE);
        if (!Files.exists(p)) return;
        Object o = new MiniJsonParser(new String(Files.readAllBytes(p), StandardCharsets.UTF_8)).parse();
        if (!(o instanceof Map)) return;
        Map<?, ?> m = (Map<?, ?>) o;
        if (m.get("width") instanceof Number) width = clampWidth(((Number) m.get("width")).intValue());
        if (m.get("theme") instanceof String && THEMES.containsKey(m.get("theme"))) theme = (String) m.get("theme");
    } catch (Exception ex) {
        // unreadable settings: defaults
    }
    setPalette(THEMES.get(theme));
}

static void save() {
    try {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("width", width);
        m.put("theme", theme);
        Files.write(DataPaths.userFile(FILE), JsonUtil.toPrettyJson(m).getBytes(StandardCharsets.UTF_8));
    } catch (Exception ex) {
        // not saved (read-only folder): the settings still apply for this session
    }
}

static int clampWidth(int w) {
    return Math.max(WIDTH_NORMAL, Math.min(100, w));
}

// 0 at the normal width, 1 at the full width
static double widen() {
    return (width - WIDTH_NORMAL) / (double) (100 - WIDTH_NORMAL);
}

// ===============================================================
// Palette
// ===============================================================
static Color[] palette() {
    return new Color[]{App.BG_DARK, App.BG_PANEL, App.BG_FIELD, App.ACCENT, App.ACCENT_HOVER, App.GOLD, App.TEXT_LIGHT, App.TEXT_MUTED,
            App.SHEET_BG, App.SHEET_CARD, App.SHEET_ROW_ALT, App.SHEET_BORDER, App.SHEET_HOVER, App.GOLD_SOFT};
}

static Color[] colors(int[] t) {
    Color[] out = new Color[14];
    for (int i = 0; i < 13; i++) out[i] = new Color(t[i]);
    out[13] = new Color(out[5].getRed(), out[5].getGreen(), out[5].getBlue(), 130);
    return out;
}

private static void setPalette(int[] t) {
    Color[] c = colors(t);
    App.BG_DARK = c[0];
    App.BG_PANEL = c[1];
    App.BG_FIELD = c[2];
    App.ACCENT = c[3];
    App.ACCENT_HOVER = c[4];
    App.GOLD = c[5];
    App.TEXT_LIGHT = c[6];
    App.TEXT_MUTED = c[7];
    App.SHEET_BG = c[8];
    App.SHEET_CARD = c[9];
    App.SHEET_ROW_ALT = c[10];
    App.SHEET_BORDER = c[11];
    App.SHEET_HOVER = c[12];
    App.GOLD_SOFT = c[13];
}

// Switches the theme now: new palette, then every component in the window is recolored from the old colors
static void applyTheme(String name, Component anyInWindow) {
    if (!THEMES.containsKey(name)) return;
    Color[] before = palette();
    theme = name;
    setPalette(THEMES.get(name));
    Color[] after = palette();
    Map<Integer, Color> map = mapping(before, after);
    Window w = anyInWindow == null ? null : SwingUtilities.getWindowAncestor(anyInWindow);
    if (w instanceof RootPaneContainer) {
        JRootPane root = ((RootPaneContainer) w).getRootPane();
        recolor(root, map, hexMap(before, after));
        w.setBackground(App.BG_DARK);
        ((RootPaneContainer) w).getContentPane().setBackground(App.BG_DARK);
        root.repaint();
    }
    save();
}

private static Map<Integer, Color> mapping(Color[] from, Color[] to) {
    Map<Integer, Color> m = new HashMap<>();
    for (int i = 0; i < from.length; i++) if (!from[i].equals(to[i])) m.putIfAbsent(from[i].getRGB(), to[i]);
    return m;
}

private static Map<String, String> hexMap(Color[] from, Color[] to) {
    Map<String, String> m = new LinkedHashMap<>();
    for (int i : new int[]{5, 7, 6}) { // highlight, muted text, text: the colors HTML labels name
        String a = hex(from[i]), b = hex(to[i]);
        if (!a.equals(b)) m.put(a, b);
    }
    return m;
}

static String hex(Color c) {
    return String.format("#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
}

// A component built after a theme change may still hold a color written as a literal of the default theme
static void recolorNew(Component c) {
    if (DEFAULT_THEME.equals(theme)) return;
    Color[] def = colors(THEMES.get(DEFAULT_THEME)), now = palette();
    recolor(c, mapping(def, now), hexMap(def, now));
}

static final String SKIP = "settings.keepColors"; // client property: a component that shows fixed colors (theme previews)

private static void recolor(Component c, Map<Integer, Color> map, Map<String, String> hex) {
    if (map.isEmpty() && hex.isEmpty()) return;
    if (c instanceof JComponent && ((JComponent) c).getClientProperty(SKIP) != null) return;
    if (c.isBackgroundSet()) {
        Color n = map.get(c.getBackground().getRGB());
        if (n != null) c.setBackground(n);
    }
    if (c.isForegroundSet()) {
        Color n = map.get(c.getForeground().getRGB());
        if (n != null) c.setForeground(n);
    }
    if (c instanceof JComponent) {
        JComponent j = (JComponent) c;
        Border b = j.getBorder();
        if (b != null) {
            Border nb = border(b, map);
            if (nb != b) j.setBorder(nb);
        }
        if (j instanceof javax.swing.text.JTextComponent) {
            javax.swing.text.JTextComponent t = (javax.swing.text.JTextComponent) j;
            Color n = t.getCaretColor() == null ? null : map.get(t.getCaretColor().getRGB());
            if (n != null) t.setCaretColor(n);
        }
        if (!hex.isEmpty()) {
            if (j instanceof JLabel) {
                String s = ((JLabel) j).getText();
                String ns = html(s, hex);
                if (ns != s) ((JLabel) j).setText(ns);
            } else if (j instanceof AbstractButton) {
                String s = ((AbstractButton) j).getText();
                String ns = html(s, hex);
                if (ns != s) ((AbstractButton) j).setText(ns);
            }
        }
    }
    if (c instanceof Container) for (Component k : ((Container) c).getComponents()) recolor(k, map, hex);
}

private static String html(String s, Map<String, String> hex) {
    if (s == null || !s.regionMatches(true, 0, "<html>", 0, 6)) return s;
    String out = s;
    for (Map.Entry<String, String> en : hex.entrySet()) out = out.replace(en.getKey(), en.getValue()).replace(en.getKey().toUpperCase(), en.getValue());
    return out.equals(s) ? s : out;
}

private static Border border(Border b, Map<Integer, Color> map) {
    if (b instanceof CompoundBorder) {
        CompoundBorder cb = (CompoundBorder) b;
        Border o = border(cb.getOutsideBorder(), map), i = border(cb.getInsideBorder(), map);
        return o == cb.getOutsideBorder() && i == cb.getInsideBorder() ? b : BorderFactory.createCompoundBorder(o, i);
    }
    if (b instanceof LineBorder) {
        LineBorder lb = (LineBorder) b;
        Color n = map.get(lb.getLineColor().getRGB());
        return n == null ? b : new LineBorder(n, lb.getThickness(), lb.getRoundedCorners());
    }
    if (b instanceof MatteBorder) {
        MatteBorder mb = (MatteBorder) b;
        if (mb.getMatteColor() == null) return b;
        Color n = map.get(mb.getMatteColor().getRGB());
        if (n == null) return b;
        Insets in = mb.getBorderInsets();
        return BorderFactory.createMatteBorder(in.top, in.left, in.bottom, in.right, n);
    }
    if (b instanceof TitledBorder) {
        TitledBorder tb = (TitledBorder) b;
        Color n = tb.getTitleColor() == null ? null : map.get(tb.getTitleColor().getRGB());
        if (n != null) tb.setTitleColor(n);
        Border inner = tb.getBorder() == null ? null : border(tb.getBorder(), map);
        if (inner != null && inner != tb.getBorder()) tb.setBorder(inner);
        return b;
    }
    return b;
}

// ===============================================================
// The Settings overlay
// ===============================================================
static void showOverlay(Component anchor) {
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);

    body.add(heading("Screen width"));
    body.add(note("How much of the window's width the screens use. Normal keeps each screen at its own width (about the middle third "
            + "of a wide screen); drag right to use more, up to the whole width."));
    JSlider slider = new JSlider(WIDTH_NORMAL, 100, width);
    slider.setOpaque(false);
    slider.setMajorTickSpacing(10);
    slider.setPaintTicks(true);
    slider.setForeground(App.TEXT_MUTED);
    slider.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    slider.setAlignmentX(Component.LEFT_ALIGNMENT);
    slider.setMaximumSize(new Dimension(520, 44));
    JLabel value = new JLabel();
    value.setForeground(App.GOLD);
    value.setFont(new Font("SansSerif", Font.BOLD, 14));
    Runnable showValue = () -> value.setText(width <= WIDTH_NORMAL ? "Normal (" + WIDTH_NORMAL + "%)" : width >= 100 ? "Full width (100%)" : width + "%");
    showValue.run();
    slider.addChangeListener(e -> {
        width = clampWidth(slider.getValue());
        showValue.run();
        UiZoom.widthChanged();
        if (!slider.getValueIsAdjusting()) save();
    });
    JButton normal = Tokens.smallButton("Normal", "Back to each screen's own width");
    normal.addActionListener(e -> slider.setValue(WIDTH_NORMAL));
    JButton full = Tokens.smallButton("Full width", "Use the whole window width");
    full.addActionListener(e -> slider.setValue(100));
    JPanel sliderRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
    sliderRow.setOpaque(false);
    sliderRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    sliderRow.add(value);
    sliderRow.add(normal);
    sliderRow.add(full);
    body.add(slider);
    body.add(sliderRow);

    body.add(Box.createRigidArea(new Dimension(0, 14)));
    body.add(heading("Color theme"));
    body.add(note("Changes the colors of every screen right away. Click a color square to see what it's used for."));
    JPanel grid = new JPanel(new GridLayout(0, 2, 8, 8));
    grid.setOpaque(false);
    grid.setAlignmentX(Component.LEFT_ALIGNMENT);
    List<Runnable> paints = new ArrayList<>();
    for (String name : THEMES.keySet()) {
        JPanel card = themeCard(name, paints, grid);
        grid.add(card);
    }
    body.add(grid);

    if (!DataPaths.web) {
        body.add(Box.createRigidArea(new Dimension(0, 14)));
        body.add(heading("Zoom"));
        body.add(note("Ctrl + mouse wheel, or Ctrl + plus / minus, zooms everything; Ctrl + 0 goes back to 100%."));
        JPanel zoomRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        zoomRow.setOpaque(false);
        zoomRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel z = new JLabel(Math.round(UiZoom.zoom() * 100) + "%");
        z.setForeground(App.GOLD);
        z.setFont(new Font("SansSerif", Font.BOLD, 14));
        JButton minus = Tokens.smallButton("−", "Zoom out");
        JButton reset = Tokens.smallButton("100%", "Normal size");
        JButton plus = Tokens.smallButton("+", "Zoom in");
        minus.addActionListener(e -> { UiZoom.step(-1); z.setText(Math.round(UiZoom.zoom() * 100) + "%"); });
        plus.addActionListener(e -> { UiZoom.step(1); z.setText(Math.round(UiZoom.zoom() * 100) + "%"); });
        reset.addActionListener(e -> { UiZoom.reset(); z.setText(Math.round(UiZoom.zoom() * 100) + "%"); });
        zoomRow.add(minus);
        zoomRow.add(z);
        zoomRow.add(plus);
        zoomRow.add(reset);
        body.add(zoomRow);
    }

    body.add(Box.createRigidArea(new Dimension(0, 14)));
    body.add(heading("Text boxes"));
    body.add(note("The mouse wheel scrolls any text box up and down; Shift + wheel scrolls it sideways. A one-line field you're typing in "
            + "scrolls sideways with the wheel when its text is longer than the box."));

    App.showSheetOverlay(anchor, "Settings", body, null); // the overlay scrolls a tall body itself
}

private static JPanel themeCard(String name, List<Runnable> paints, JComponent grid) {
    Color[] c = colors(THEMES.get(name));
    JPanel card = new JPanel(new BorderLayout(0, 6));
    card.putClientProperty(SKIP, true);
    card.setBackground(c[9]);
    card.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    JLabel title = new JLabel(name);
    title.setForeground(c[5]);
    title.setFont(new Font("SansSerif", Font.BOLD, 13));
    card.add(title, BorderLayout.NORTH);
    JPanel sw = new JPanel(new GridLayout(1, 0, 3, 0));
    sw.setOpaque(false);
    for (int i : new int[]{0, 9, 2, 3, 5, 6, 7}) {
        final int slot = i;
        JLabel s = new JLabel();
        s.setOpaque(true);
        s.setBackground(c[i]);
        s.setPreferredSize(new Dimension(26, 18));
        s.setBorder(new LineBorder(c[11], 1));
        s.setToolTipText(SLOT_NAMES[i] + " " + hex(c[i]));
        App.clickable(s, () -> App.showInfoOverlay(s, SLOT_NAMES[slot], name + " theme", "Used for " + slotUse(slot) + ". Color " + hex(c[slot]) + ".", null));
        sw.add(s);
    }
    card.add(sw, BorderLayout.CENTER);
    Runnable paint = () -> {
        boolean on = name.equals(theme);
        card.setBorder(BorderFactory.createCompoundBorder(new LineBorder(on ? c[5] : c[11], on ? 2 : 1, true), new EmptyBorder(on ? 7 : 8, on ? 9 : 10, on ? 7 : 8, on ? 9 : 10)));
        title.setText((on ? "✓ " : "") + name);
    };
    paints.add(paint);
    paint.run();
    card.addMouseListener(new java.awt.event.MouseAdapter() {
        @Override
        public void mouseReleased(java.awt.event.MouseEvent e) {
            if (!App.isClickRelease(e) || name.equals(theme)) return;
            applyTheme(name, grid);
            for (Runnable r : paints) r.run(); // the cards keep their own colors (the walk above may have touched them)
        }
    });
    return card;
}

private static String slotUse(int i) {
    switch (i) {
        case 0: return "the window background";
        case 2: return "text fields and other inputs";
        case 3: return "main buttons and warnings";
        case 5: return "titles, values and highlights";
        case 6: return "most text";
        case 7: return "hints and secondary text";
        case 9: return "cards on the character sheet and in editors";
        default: return "parts of the screens";
    }
}

private static JLabel heading(String text) {
    JLabel l = new JLabel(text.toUpperCase());
    l.setForeground(App.GOLD);
    l.setFont(new Font("SansSerif", Font.BOLD, 13));
    l.setBorder(new EmptyBorder(0, 0, 4, 0));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    return l;
}

private static JLabel note(String text) {
    JLabel l = new JLabel("<html><div style='width:470px'>" + App.escapeHtml(text) + "</div></html>");
    l.setForeground(App.TEXT_MUTED);
    l.setFont(new Font("SansSerif", Font.PLAIN, 12));
    l.setBorder(new EmptyBorder(0, 0, 8, 0));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    return l;
}
}
