import javax.swing.*;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.awt.event.MouseWheelEvent;

// Mouse-wheel scrolling for every text field and text area, both ways, stopping exactly where the text ends.
//   Wheel                 scrolls a text area (in a scroll pane) up / down
//   Shift + wheel (or a   scrolls it left / right; also scrolls a one-line text field sideways
//   sideways tilt)
//   Wheel on a focused    scrolls it sideways when its text is wider than the field
//   one-line field
// The limits come from the text's own size (the text UI's preferred size), not from a size set on the component, so
// text that a fixed size would cut off can still be scrolled fully into view: at the end, the last character (or the
// last line) sits exactly at the edge. Once a text area reaches its end, the wheel moves on to the scroll pane around it,
// so a page with a text box in it still scrolls. Ctrl + wheel stays the zoom (UiZoom). Called from UiZoom's event queue
// before Swing sees the event; anything that isn't text returns false and keeps Swing's normal scrolling.
final class TextScroll {
private TextScroll() { }

private static double carryX, carryY; // touchpad fractions not yet scrolled

static boolean handle(MouseWheelEvent e) {
    if (e.isControlDown() || e.getID() != MouseEvent_WHEEL) return false;
    Component src = e.getComponent();
    if (src == null) return false;
    Window w = src instanceof Window ? (Window) src : SwingUtilities.getWindowAncestor(src);
    if (w == null) return false;
    Point p = SwingUtilities.convertPoint(src, e.getPoint(), w);
    Component hit = deepest(w, p);
    JTextComponent t = hit instanceof JTextComponent ? (JTextComponent) hit
            : (JTextComponent) SwingUtilities.getAncestorOfClass(JTextComponent.class, hit);
    if (t == null || !t.isShowing()) return false;
    // components that handle the wheel themselves (spinner editors, the number cells' owners...) keep it
    if (t.getMouseWheelListeners().length > 0) return false;
    double rot = e.getPreciseWheelRotation();
    if (rot == 0) return false;
    boolean sideways = e.isShiftDown();

    if (t instanceof JTextField) {
        JTextField f = (JTextField) t;
        try {
            f.getUI().modelToView(f, 0); // brings the field's visibility model up to date with its current size and text
        } catch (Exception ignored) {
            // no layout yet
        }
        BoundedRangeModel m = f.getHorizontalVisibility();
        boolean overflow = m.getMaximum() - m.getMinimum() > m.getExtent();
        if (!overflow || !(sideways || f.isFocusOwner())) return false;
        int step = Math.max(8, f.getFontMetrics(f.getFont()).charWidth('m') * 3);
        int next = clamp(m.getValue() + amount(rot, step, true), m.getMinimum(), m.getMaximum() - m.getExtent());
        if (next == m.getValue()) return sideways; // at the end: sideways stops here; the plain wheel goes on to the page
        m.setValue(next);
        f.repaint();
        return true;
    }

    // a multi-line text component: scroll its viewport by the text's real size
    if (!(t.getParent() instanceof JViewport)) return false;
    JViewport vp = (JViewport) t.getParent();
    Dimension need = contentSize(t, vp);
    Dimension ext = vp.getExtentSize();
    // vertical unless Shift, or there's nothing to scroll vertically but the text is wider than the box
    boolean horiz = sideways || (need.height <= ext.height && need.width > ext.width);
    int line = Math.max(12, t.getFontMetrics(t.getFont()).getHeight());
    Point pos = vp.getViewPosition();
    Point next = new Point(pos);
    if (horiz) next.x = clamp(pos.x + amount(rot, line * 3, true), 0, Math.max(0, need.width - ext.width));
    else next.y = clamp(pos.y + amount(rot, line * 3, false), 0, Math.max(0, need.height - ext.height));
    if (next.equals(pos)) return scrollOuter(vp, rot, horiz); // at the end: hand over to the scroll pane around it
    Dimension size = t.getSize();
    if (size.width < need.width || size.height < need.height) t.setSize(Math.max(size.width, need.width), Math.max(size.height, need.height));
    vp.setViewPosition(next);
    return true;
}

private static final int MouseEvent_WHEEL = java.awt.event.MouseEvent.MOUSE_WHEEL;

// The size the text needs: the larger of the component's size and the text UI's own preferred size (a size set on the
// component, or a layout, can be smaller than the text). A wrapping text area only needs the viewport's width.
private static Dimension contentSize(JTextComponent t, JViewport vp) {
    Dimension own = t.getUI().getPreferredSize(t);
    Dimension cur = t.getSize();
    int w = Math.max(cur.width, own.width), h = Math.max(cur.height, own.height);
    if (t instanceof JTextArea && ((JTextArea) t).getLineWrap()) w = Math.max(cur.width, vp.getExtentSize().width);
    return new Dimension(w, h);
}

// Wheel steps to pixels; leftover fractions of a notch (touchpads) are kept for the next event
private static int amount(double rot, int step, boolean horiz) {
    double px = rot * step + (horiz ? carryX : carryY);
    int whole = (int) px;
    if (horiz) carryX = px - whole;
    else carryY = px - whole;
    return whole;
}

// Scrolls the next scroll pane out from `inner` the same way (true if it moved, or there's none to move)
private static boolean scrollOuter(JViewport inner, double rot, boolean horiz) {
    JScrollPane outer = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, inner.getParent());
    while (outer != null) {
        JScrollBar bar = horiz ? outer.getHorizontalScrollBar() : outer.getVerticalScrollBar();
        if (bar != null && outer.isWheelScrollingEnabled()) {
            int step = Math.max(bar.getUnitIncrement(rot < 0 ? -1 : 1), 16) * 3;
            int next = clamp(bar.getValue() + (int) Math.round(rot * step), bar.getMinimum(), bar.getMaximum() - bar.getVisibleAmount());
            if (next != bar.getValue()) {
                bar.setValue(next);
                return true;
            }
        }
        outer = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, outer.getParent());
    }
    return true; // nothing further to scroll: swallow it so the text box doesn't jump
}

// The deepest visible component under `p` (window coordinates), overlays first
private static Component deepest(Window w, Point p) {
    if (w instanceof RootPaneContainer) {
        JRootPane root = ((RootPaneContainer) w).getRootPane();
        Point rp = SwingUtilities.convertPoint(w, p, root);
        Component glass = root.getGlassPane();
        if (glass != null && glass.isVisible()) {
            Point gp = SwingUtilities.convertPoint(root, rp, glass);
            Component g = SwingUtilities.getDeepestComponentAt(glass, gp.x, gp.y);
            if (g != null && g != glass) return g;
        }
        JLayeredPane layers = root.getLayeredPane();
        Point lp = SwingUtilities.convertPoint(root, rp, layers);
        return SwingUtilities.getDeepestComponentAt(layers, lp.x, lp.y);
    }
    return SwingUtilities.getDeepestComponentAt(w, p.x, p.y);
}

private static int clamp(int v, int lo, int hi) {
    return Math.max(lo, Math.min(Math.max(lo, hi), v));
}
}
