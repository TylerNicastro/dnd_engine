import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.awt.event.*;
import java.util.ArrayList;
import java.util.List;

// Zooms the whole window like a browser: Ctrl + wheel, Ctrl + plus / minus, Ctrl + 0. Fonts and the sizes set on
// components are scaled from their own values, which are remembered on each component, so 100% restores them exactly.
// Components built later are scaled as they join the window. Drawings with sizes of their own (map and combat boards,
// which have their own zoom) are left alone.
// It also applies two Settings: the screen width (maximum widths of 400 px or more are widened toward the window's width,
// see wide()) and the color theme (new components pass through Settings.recolorNew). Its event queue hands mouse-wheel
// events over text to TextScroll first. In the browser build only the zoom keys are off (the browser zooms).
final class UiZoom {
private UiZoom() { }

static final double[] STEPS = {0.6, 0.7, 0.8, 0.9, 1.0, 1.1, 1.25, 1.4, 1.5};
private static final int NORMAL = 4;
private static final String FONT = "uiZoom.font", PREF = "uiZoom.pref", MIN = "uiZoom.min", MAX = "uiZoom.max", SKIP = "uiZoom.skip";

private static int step = NORMAL;
private static boolean used;                 // zoomed or widened at least once: new components need checking from then on
private static boolean zoomKeys = true;      // false in the browser (its own zoom)
private static int lastWidth = -1;
private static double wheel;                 // part of a wheel notch not yet acted on (touchpads)
private static JFrame frame;
private static final List<Component> added = new ArrayList<>();
private static JLabel notice;
private static javax.swing.Timer noticeTimer;

static double zoom() { return STEPS[step]; }

static void install(JFrame f, boolean withZoomKeys) {
    frame = f;
    zoomKeys = withZoomKeys;
    used = Settings.width > Settings.WIDTH_NORMAL;
    Toolkit.getDefaultToolkit().addAWTEventListener(e -> {
        if ((used || !Settings.DEFAULT_THEME.equals(Settings.theme)) && e.getID() == ContainerEvent.COMPONENT_ADDED) later(((ContainerEvent) e).getChild());
    }, AWTEvent.CONTAINER_EVENT_MASK);
    // widened sizes follow the window's width
    f.addComponentListener(new ComponentAdapter() {
        @Override
        public void componentResized(ComponentEvent e) {
            if (Settings.width <= Settings.WIDTH_NORMAL || f.getWidth() == lastWidth) return;
            lastWidth = f.getWidth();
            refresh();
        }
    });
    // taken before any component sees them, so Ctrl + wheel never also scrolls the list under the pointer
    Toolkit.getDefaultToolkit().getSystemEventQueue().push(new EventQueue() {
        @Override
        protected void dispatchEvent(AWTEvent e) {
            if (!handled(e)) super.dispatchEvent(e);
        }
    });
}

private static boolean handled(AWTEvent e) {
    if (e instanceof MouseWheelEvent && !((MouseWheelEvent) e).isControlDown()) {
        try {
            return TextScroll.handle((MouseWheelEvent) e);
        } catch (RuntimeException ex) {
            return false; // never let text scrolling break the wheel
        }
    }
    if (!zoomKeys) return false;
    if (e instanceof MouseWheelEvent && ((MouseWheelEvent) e).isControlDown()) {
        wheel += ((MouseWheelEvent) e).getPreciseWheelRotation();
        if (Math.abs(wheel) >= 1) {
            set(step + (wheel < 0 ? 1 : -1));
            wheel = 0;
        }
        return true;
    }
    if (e.getID() != KeyEvent.KEY_PRESSED) return false;
    KeyEvent k = (KeyEvent) e;
    if (!k.isControlDown() || k.isAltDown()) return false; // Ctrl + Alt is AltGr on some keyboards
    switch (k.getKeyCode()) {
        case KeyEvent.VK_EQUALS: case KeyEvent.VK_PLUS: case KeyEvent.VK_ADD: set(step + 1); return true;
        case KeyEvent.VK_MINUS: case KeyEvent.VK_SUBTRACT: set(step - 1); return true;
        case KeyEvent.VK_0: case KeyEvent.VK_NUMPAD0: set(NORMAL); return true;
        default: return false;
    }
}

static void set(int to) {
    int next = Math.max(0, Math.min(STEPS.length - 1, to));
    boolean changed = next != step;
    step = next;
    if (changed) {
        used = true;
        refresh();
    }
    showNotice();
}

static void step(int by) { set(step + by); }
static void reset() { set(NORMAL); }

// The screen width setting moved (Settings): re-apply every remembered size
static void widthChanged() {
    if (frame == null) return;
    used = true;
    refresh();
}

private static void refresh() {
    apply(frame.getRootPane());
    frame.getRootPane().revalidate();
    frame.repaint();
}

// A width cap widened by the screen width setting: from `w` (normal) toward `avail` (the full width)
static int wide(int w, int avail) {
    double t = Settings.widen();
    if (t <= 0 || avail <= w) return w;
    return (int) Math.round(w + (avail - w) * t);
}

// ...with the window's content width as the full width
static int wide(int w) {
    if (frame == null) return w;
    return wide(w, frame.getContentPane().getWidth() - 40);
}

// A component just added somewhere: scale it once the code building it has finished with it
private static void later(Component c) {
    synchronized (added) {
        added.add(c);
        if (added.size() > 1) return;
    }
    SwingUtilities.invokeLater(() -> {
        List<Component> now;
        synchronized (added) {
            now = new ArrayList<>(added);
            added.clear();
        }
        // one still detached is scaled when it (or its parent) is attached
        for (Component x : now) {
            if (!SwingUtilities.isDescendingFrom(x, frame)) continue;
            if (used) apply(x);
            Settings.recolorNew(x);
        }
    });
}

// Children first: a parent's new font must not be copied into a child before the child's own one is remembered
static void apply(Component c) {
    if (c instanceof JComponent && ((JComponent) c).getClientProperty(SKIP) != null) return;
    if (c instanceof Container) for (Component k : ((Container) c).getComponents()) apply(k);
    if (!(c instanceof JComponent)) return;
    JComponent j = (JComponent) c;
    if (j instanceof JComboBox) { // its drop-down list isn't a child until it opens, but is sized before then
        Object popup = ((JComboBox<?>) j).getUI().getAccessibleChild(j, 0);
        if (popup instanceof JPopupMenu) apply((JPopupMenu) popup);
    }
    if (j.isFontSet()) {
        Font cur = j.getFont();
        Font[] saved = (Font[]) j.getClientProperty(FONT);
        Font own = saved != null && saved[1] == cur ? saved[0] : cur; // anything else is a font set since
        Font next = zoom() == 1 ? own : own.deriveFont((float) (own.getSize2D() * zoom()));
        j.putClientProperty(FONT, new Font[]{own, next});
        if (next != cur) j.setFont(next);
    }
    if (j.isPreferredSizeSet()) j.setPreferredSize(scaled(j, PREF, j.getPreferredSize()));
    if (j.isMinimumSizeSet()) j.setMinimumSize(scaled(j, MIN, j.getMinimumSize()));
    if (j.isMaximumSizeSet()) j.setMaximumSize(scaled(j, MAX, j.getMaximumSize()));
}

private static Dimension scaled(JComponent j, String key, Dimension cur) {
    Dimension[] saved = (Dimension[]) j.getClientProperty(key);
    Dimension own = saved != null && saved[1].equals(cur) ? saved[0] : new Dimension(cur);
    Dimension next = new Dimension(length(own.width), length(own.height));
    // content-wide caps (rows, cards, forms) follow the screen width setting
    if (MAX.equals(key) && own.width >= 400 && own.width < Short.MAX_VALUE) next.width = wide(next.width);
    j.putClientProperty(key, new Dimension[]{own, next});
    return new Dimension(next);
}

// "as big as you like" values (Integer.MAX_VALUE, Short.MAX_VALUE) stay as they are
private static int length(int v) { return v >= Short.MAX_VALUE ? v : (int) Math.round(v * zoom()); }

// "Zoom 125%" for a moment at the top of the window; clicking it goes back to 100%
private static void showNotice() {
    JLayeredPane layers = frame.getRootPane().getLayeredPane();
    if (notice == null) {
        notice = new JLabel("", SwingConstants.CENTER);
        notice.putClientProperty(SKIP, true);
        notice.setOpaque(true);
        notice.setBackground(App.SHEET_CARD);
        notice.setForeground(App.GOLD);
        notice.setFont(new Font("SansSerif", Font.BOLD, 13));
        notice.setBorder(BorderFactory.createCompoundBorder(new LineBorder(App.GOLD, 1, true), new EmptyBorder(6, 14, 6, 14)));
        notice.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        notice.setToolTipText("Ctrl + wheel or Ctrl + plus / minus zooms. Click for 100%.");
        notice.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) { set(NORMAL); }
        });
        noticeTimer = new javax.swing.Timer(1500, e -> {
            Container p = notice.getParent();
            if (p == null) return;
            p.remove(notice);
            p.repaint();
        });
        noticeTimer.setRepeats(false);
    }
    notice.setText("Zoom " + Math.round(zoom() * 100) + "%");
    Dimension d = notice.getPreferredSize();
    notice.setBounds((layers.getWidth() - d.width) / 2, 12, d.width, d.height);
    if (notice.getParent() != layers) layers.add(notice, JLayeredPane.POPUP_LAYER);
    layers.repaint();
    noticeTimer.restart();
}
}
