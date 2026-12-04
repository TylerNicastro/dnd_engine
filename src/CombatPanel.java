import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.util.*;
import java.util.List;

// Combat screen (main card "COMBAT").
//   PICK  : choose one of the Asset Library's maps.
//   BOARD : the map with tokens. Before combat ("placement mode") you place characters and NPCs and drag them
//           around freely. Start Combat assigns teams and rolls initiative; then the side panel (Current Turn,
//           Initiative Order, Teams, Combat Settings) runs the turns. End Combat returns to placement mode.
//
// Everything is saved in the Maps asset (custom_assets.json) next to its "grid", so it survives leaving the screen:
//   tokens    : [{uid, kind ("PC" | "NPC"), refId, label, x, y, hp, team (-1 none, 0-9), init,
//                 ammo {Arrow: 19, ...}, items {"Potion of Healing": 2, ...}, conditions [...], damageMods {Fire: mask, ...},
//                 dodging, reactionsPerRound, reactionsUsed, hands {main, off, twoHanded} (characters), torch (NPC carries one),
//                 tempHp, effects [CombatSpells.Effect...], concentration (spell name), slots [levels 1-9 left, pact left],
//                 freeCasts {"Favored Enemy": 2, ...}, slotTurn (round:uid of the turn it last expended a slot),
//                 deathSaves [successes, failures], dead (characters), ready {kind, trigger, attack} (Ready action),
//                 featureUses {"Barbarian:Rage": 1, ...} (class feature uses left, copied from the sheet like slots),
//                 featureTurn {feature key: turn key last used}, featureRolls {pool key: [stored d20s left]} (Portent),
//                 featurePicks {feature key: option picked when used} (Starry Form), sustained (Rage extended since its last turn),
//                 extraStrikes (Unarmed Strikes granted this turn: Flurry of Blows, Martial Arts)}]
//               (x, y) is the token's top-left square. Size, max HP, speed, AC, initiative bonus, attacks and the
//               token's look are read from the character (by its "id", see CharacterStorage.loadWithIds) or the NPC
//               asset every time, so edits made elsewhere show up. Tokens whose character / NPC was deleted are dropped.
//               Combat-only state never touches the character sheet: ammo is copied from the character's Equipment
//               when the token is placed and when combat starts, then counted here; damageMods are per-token
//               adjustments (DamageRules masks, 0 = normal) on top of an NPC's typed traits. `hands` is the
//               character's grip in this encounter: copied from the sheet when placed, changed with Use Item, and
//               used (through combatRec) for its attacks and AC; the sheet's own grip is never changed.
//               Spell slots are a combat-only copy too: what the sheet has left, copied when placed and at Start Combat.
//   spellZones: [CombatSpells.Zone...] lasting spell areas (Entangle, Grease, Fog Cloud)
//   teamNames : TEAMS strings ("" shows as "Team N")
//   combat    : {round, active (uid), moveLeft, order: [uid, ...], attacksLeft, actionUsed, attackAction,
//                bonusAttackUsed (= Bonus Action used), disengaged} while combat is running (absent otherwise)
//
// Light (Lighting.java): the map's grid holds its default light, painted Bright / Dim / Dark squares and mounted torches.
// Creatures holding a Torch / Lamp / Hooded Lantern / Candle (characters: in a hand; NPCs: the token's `torch` flag) light
// the squares around them. Attacking a creature you can't see (it's in Darkness beyond your Darkvision) has Disadvantage;
// a target that can't see its attacker is attacked with Advantage; opportunity attacks need a mover you can see.
// Mounted torches can be attacked like creatures (a stand-in Tok of kind OBJ); their HP is written back to the grid.
// Characters' damage modifiers start from their species' resistances (SpeciesTraits.damageMods).
//
// Turn economy: one action (Attack, Magic, Dash, Disengage, Dodge, Help, Hide, Influence, Ready, Search, Study or Utilize),
// one Bonus Action (the Light-weapon extra attack, a potion, a Bonus Action spell, or a Rogue's Cunning Action Dash /
// Disengage / Hide) and one Reaction per round (opportunity attacks, reaction spells, readied actions). Grapple and Shove
// replace one attack of the Attack action. Leaving an enemy's reach with a Move provokes an opportunity attack unless
// the mover Disengaged; dragging a token never does. The other actions' rules are in CombatActions.java and their
// lasting results (Grappled, Hidden, Help) are CombatSpells.Effects on the tokens.
//
// Death & dying: a character dropping to 0 HP falls Unconscious and Prone (dropping held weapons) unless the damage
// left over equals its HP maximum (instant death). Dying characters keep their turns and roll a death save at the start
// of each; damage at 0 HP adds failures (two on a Critical Hit). Stable / dead characters and NPCs at 0 HP are skipped
// ("Skip defeated" setting). Healing ends Unconscious and resets the tallies; dead characters need Revive.
//
// Movement: 5 ft. per square (diagonals too), Water squares cost double, walls / closed doors / windows block,
// open doors don't, and corners can't be cut. Clear (no floor) and Pit squares can't be entered. Creatures can
// pass through allies (same team) but not enemies, and can't end their move in another creature's space.
class CombatPanel implements FeatureRuntime.Host {

static final int TEAMS = 10;
static final Color[] TEAM_COLORS = {
        new Color(0x3B, 0x82, 0xF6), new Color(0xEF, 0x44, 0x44), new Color(0x22, 0xC5, 0x5E), new Color(0xEA, 0xB3, 0x08),
        new Color(0xA8, 0x55, 0xF7), new Color(0xF9, 0x73, 0x16), new Color(0x06, 0xB6, 0xD4), new Color(0xEC, 0x48, 0x99),
        new Color(0x84, 0xCC, 0x16), new Color(0xE5, 0xE7, 0xEB)};
static final String[] TEAM_COLOR_NAMES = {"Blue", "Red", "Green", "Yellow", "Purple", "Orange", "Cyan", "Pink", "Lime", "White"};
private static final Color NO_TEAM = new Color(0x9A, 0x96, 0x8C);
private static final Color REACH_FILL = new Color(80, 170, 255, 60), REACH_EDGE = new Color(120, 190, 255, 150);
private static final String TAB_TURN = "Current Turn", TAB_ORDER = "Initiative Order", TAB_TEAMS = "Teams", TAB_SETTINGS = "Combat Settings";
private static final String PC = "PC", NPC = "NPC", OBJ = "OBJ"; // OBJ: a mounted torch being attacked (never saved)

// ===============================================================
// Size helpers (also used by the sheet and the NPC detail)
// ===============================================================
static int sizeSquares(String size) {
    if (size == null) return 1;
    switch (size.trim()) {
        case "Large": return 2;
        case "Huge": return 3;
        case "Gargantuan": return 4;
        default: return 1; // Tiny, Small, Medium
    }
}

static String footprintText(String size) {
    int n = sizeSquares(size);
    return n == 1 ? "1 × 1 square (5 ft.)" : n + " × " + n + " squares (" + n * 5 + " ft.)";
}

private static int leadingInt(String s, int def) {
    if (s == null) return def;
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("-?\\d+").matcher(s);
    return m.find() ? Integer.parseInt(m.group()) : def;
}

static String teamColorName(int team) {
    return team >= 0 && team < TEAMS ? TEAM_COLOR_NAMES[team] : "None";
}

// ===============================================================
// Token on the board
// ===============================================================
static class Tok {
    String uid = "", kind = NPC, refId = "", label = "";
    int x, y, hp = -1, team = -1, init;
    // read from the character / NPC (see applySource)
    String sourceName = "", sizeName = "Medium", subtitle = "";
    int size = 1, maxHp = 1, speed = 30, ac = 10, initBonus;
    Map<String, Object> style = Tokens.defaults(Tokens.NPC_COLOR);
    Map<?, ?> source; // the character record or NPC asset
    List<WeaponRules.Attack> attacks = new ArrayList<>(); // from held weapons (characters) or stat-block actions (NPCs)
    int attacksPerAction = 1;                              // Extra Attack / Multiattack
    Map<String, Integer> sourceMods = new LinkedHashMap<>(); // damage modifiers from NPC traits (DamageRules masks)
    // combat-only state (saved with the map)
    Map<String, Integer> modOverrides = new LinkedHashMap<>(); // per-token damage modifier adjustments
    Map<String, Integer> ammo = new LinkedHashMap<>();         // ammunition left, by item name
    boolean dodging;      // took the Dodge action: attacks against it have Disadvantage until its next turn
    int reactionsPerRound = 1; // Reactions it gets each round (1 for most creatures)
    int reactionsUsed;          // used since its last turn started (opportunity attacks, Shield, ...)
    List<String> conditions = new ArrayList<>(); // combat-only conditions (characters start from their sheet)
    Map<String, Integer> items = new LinkedHashMap<>(); // combat-only usable items (characters start from Equipment)
    boolean itemsLoaded;        // items / conditions were copied from the source once
    Map<String, Object> hands;  // combat-only grip {main, off, twoHanded} (characters; copied from the sheet when placed)
    // spells (combat-only; see CombatSpells)
    int tempHp;                 // Temporary Hit Points (False Life, Armor of Agathys, Heroism)
    List<CombatSpells.Effect> effects = new ArrayList<>(); // spell effects on this creature
    String concentration = "";  // spell it's concentrating on ("" = none)
    int[] slots = new int[10];  // spell slots left: levels 1-9, then Pact Magic slots (copied from the sheet)
    boolean slotsLoaded;
    Map<String, Integer> freeCasts = new LinkedHashMap<>(); // casts without a slot left (species, Favored Enemy, Paladin's Smite)
    String slotTurn = "";       // turn key (round:active uid) on which it last expended a spell slot
    int baseSpeed = 30, baseAc = 10; // before spell effects (Longstrider, Mage Armor, Shield...)
    // death & dying (characters only; NPCs die at 0 HP)
    int deathSuccesses, deathFailures;
    boolean dead;
    // Ready action: response kind ("Attack", "Move", "Other"; "" = nothing readied), its trigger, the attack's name
    String readyKind = "", readyTrigger = "", readyAttack = "";
    // class features (characters; see ClassFeatures and the "Class features" section)
    Map<String, Integer> featureUses = new LinkedHashMap<>(); // uses left per pool ("Barbarian:Rage" -> 2), copied from the sheet
    boolean featuresLoaded;
    Map<String, String> featureTurn = new LinkedHashMap<>();  // feature key -> turn key it was last used on (once per turn)
    Map<String, List<Integer>> featureRolls = new LinkedHashMap<>(); // Stored Rolls left per pool (Portent), copied from the sheet
    Map<String, String> featurePicks = new LinkedHashMap<>(); // option picked for a feature whose choice is made when used (Starry Form)
    boolean sustained;          // attacked / forced a save / extended since its last turn ended (keeps Rage going)
    int extraStrikes;           // Unarmed Strikes it can still make this turn without the action (Flurry of Blows, Martial Arts)
    // FeatureRuntime: this turn's actions and movement, free attacks / movement granted by features, event counters
    // (Event Since Your Last Turn: counts now, and at the end of its last turn) and whether it has had a turn this combat
    Set<String> turnActions = new HashSet<>();
    int movedFt, straightFt, freeMove, extraAttacks;
    Map<String, Integer> events = new HashMap<>(), eventsBase = new HashMap<>();
    boolean tookTurn;
    // animation only (not saved)
    double drawX = Double.NaN, drawY = Double.NaN; // drawn position while sliding (in squares)
    double shakeDx;             // sideways shake offset in pixels
    boolean alert;              // red ring: waiting on its opportunity attack choice
    // lighting
    boolean carriesTorch;       // NPCs: carrying a lit torch this encounter (characters hold lights in their hands instead)
    MapEditorPanel.Torch fixture; // OBJ targets only: the mounted torch this stands for

    boolean hasReaction() {
        return reactionsUsed < reactionsPerRound && !CombatConditions.incapacitated(conditions) && !down()
                && !CombatSpells.any(effects, e -> e.noReactions); // e.g. Arms of Hadar: no Reactions until its next turn
    }

    Map<String, Integer> damageMods() {
        Map<String, Integer> m = DamageRules.effective(sourceMods, modOverrides);
        // class features and their lasting effects (FeatureRuntime): Rage, Bear, Superior Defense...
        if (FeatureRuntime.host != null && !OBJ.equals(kind)) for (Map.Entry<String, Integer> en : FeatureRuntime.affinities(this, null).entrySet()) m.merge(en.getKey(), en.getValue(), (x, y) -> x | y);
        // Resistance from class feature effects (Rage: Bludgeoning, Piercing, Slashing)
        for (CombatSpells.Effect e : effects) {
            for (String r : e.resist) m.merge(DamageRules.normalizeType(r), DamageRules.RESIST, (x, y) -> x | y);
        }
        return m;
    }

    // Longest melee reach among its attacks (opportunity attacks); 5 ft. by default
    int meleeReach() {
        int r = 0;
        for (WeaponRules.Attack a : attacks) if (a.melee) r = Math.max(r, a.reach);
        return r > 0 ? r : 5;
    }

    boolean down() {
        return hp <= 0;
    }

    boolean stable() {
        for (String c : conditions) if ("Stable".equalsIgnoreCase(c)) return true;
        return false;
    }

    // A character at 0 HP who still makes death saving throws
    boolean dying() {
        return PC.equals(kind) && hp <= 0 && !dead && !stable();
    }

    // Out of the fight: an NPC at 0 HP, or a character who is dead or Stable (dying characters still take turns)
    boolean out() {
        return hp <= 0 && (!PC.equals(kind) || dead || stable());
    }

    // "dead", "dying", "stable" or "down" (for lists); "" while above 0 HP
    String downWord() {
        if (hp > 0) return "";
        if (!PC.equals(kind) || dead) return PC.equals(kind) ? "dead" : "down";
        return stable() ? "stable" : "dying";
    }

    boolean covers(int cx, int cy) {
        return cx >= x && cy >= y && cx < x + size && cy < y + size;
    }
}

// ===============================================================
// State
// ===============================================================
final JPanel panel = new JPanel(new BorderLayout());

private final CardLayout outerLayout;
private final JPanel outerCards;
private final MapEditorPanel mapEditor;
private final CardLayout innerLayout = new CardLayout();
private final JPanel inner = new JPanel(innerLayout);
private final JPanel pickList = new JPanel();
private boolean boardShown;

private Map<String, Object> asset;
private MapEditorPanel.MapModel model = MapEditorPanel.MapModel.blank(20, 15);
private final List<Tok> tokens = new ArrayList<>();
private final String[] teamNames = new String[TEAMS];

private final Board board = new Board();
private final JLabel titleLabel = new JLabel();
private final JLabel savedLabel = new JLabel(" ");
private final JLabel statusLabel = new JLabel(" ");
private final JButton placeButton = Tokens.smallButton("+ Place Token", "Place a character or NPC on the map");
private final JButton startButton = App.overlayButton("⚔ Start Combat", true);
private final JButton editMapButton = Tokens.smallButton("✎ Edit Map", "Edit this map's walls, doors and floors");
private final JLabel combatBadge = new JLabel();

private final JPanel side = new JPanel(new BorderLayout());
private final JPanel sideContent = new JPanel();
private final JScrollPane sideScroll;
private final Map<String, JButton> tabButtons = new LinkedHashMap<>();
private String tab = TAB_TURN;

// placement mode
private Tok placing;      // template of the character / NPC being placed, or null
private int placingLeft;

// combat
private boolean inCombat;
private final List<Tok> order = new ArrayList<>();
private Tok active;
private int round = 1;
private int moveLeft;
private int attacksLeft;              // attacks left in this turn's Attack action
private boolean bonusAttackUsed;      // the Bonus Action is used (Light-weapon extra attack, or Cunning Action)
private boolean actionUsed;           // the action is used (Attack, Dash, Disengage or Dodge)
private boolean attackAction;         // the action used was Attack (more attacks may follow)
private boolean disengaged;           // took Disengage: this turn's movement doesn't provoke opportunity attacks
private WeaponRules.Attack targeting; // attack waiting for a target click, or null
private boolean moveMode;
private Map<Integer, Integer> reach = new HashMap<>(); // anchor key (y * width + x) -> movement cost in feet
private boolean[][] reachCells = new boolean[0][0];
private int[] reachPrev;             // movement search: previous anchor key on the best path (-1 = none)
private boolean animating;           // a token is sliding (or paused for an opportunity attack): board input waits
// spells (see the "Spellcasting" section)
private final List<CombatSpells.Zone> zones = new ArrayList<>(); // lasting areas: Entangle, Grease, Fog Cloud (saved as "spellZones")
private SpellCast spellTargeting;    // spell waiting for targets / an area on the board, or null
private final Deque<Runnable> prompts = new ArrayDeque<>(); // queued saves / reactions shown one after another

// view toggles (Combat Settings)
private boolean showHp = true, showNames = true, showRange = true, showCoords = false, skipDefeated = true, showLight = true;

// lighting cache (see Lighting.java): recomputed when a light source moves, a door or torch changes, or the map reloads
private int[][] lightCache;
private String lightKey = "";

private final javax.swing.Timer saveTimer = new javax.swing.Timer(500, e -> persistNow());
private final Random rng = new Random();
private List<String> pendingDamageTypes = new ArrayList<>(); // damage types of the hit being dealt (features read them)

CombatPanel(CardLayout outerLayout, JPanel outerCards, MapEditorPanel mapEditor) {
    this.outerLayout = outerLayout;
    this.outerCards = outerCards;
    this.mapEditor = mapEditor;
    Arrays.fill(teamNames, "");
    saveTimer.setRepeats(false);
    FeatureRuntime.host = this; // class features act through this board (FeatureRuntime.Host)

    panel.setBackground(App.BG_DARK);
    inner.setBackground(App.BG_DARK);
    panel.add(inner, BorderLayout.CENTER);

    // ---------------- PICK card ----------------
    JPanel pick = App.buildSectionShell("Combat", outerLayout, outerCards, "MENU");
    pickList.setLayout(new BoxLayout(pickList, BoxLayout.Y_AXIS));
    pickList.setBackground(App.BG_DARK);
    pickList.setBorder(new EmptyBorder(40, 30, 30, 30));
    JScrollPane pickScroll = new JScrollPane(pickList);
    App.applyDarkScrollBar(pickScroll);
    pick.add(pickScroll, BorderLayout.CENTER);
    inner.add(pick, "PICK");

    // ---------------- BOARD card ----------------
    JPanel boardCard = new JPanel(new BorderLayout());
    boardCard.setBackground(App.SHEET_BG);

    JPanel top = new JPanel(new BorderLayout());
    top.setBackground(App.BG_PANEL);
    top.setBorder(new EmptyBorder(8, 14, 8, 14));
    JButton back = new JButton("← Maps");
    App.styleSecondaryButton(back);
    back.setBorder(BorderFactory.createCompoundBorder(new LineBorder(App.TEXT_MUTED, 1, true), new EmptyBorder(6, 12, 6, 12)));
    back.setToolTipText("Back to the map list (tokens and combat are saved with the map)");
    back.addActionListener(e -> showPick());
    titleLabel.setForeground(App.GOLD);
    titleLabel.setFont(new Font("Serif", Font.BOLD, 24));
    titleLabel.setBorder(new EmptyBorder(0, 16, 0, 12));
    titleLabel.setToolTipText("Map details");
    hoverLabel(titleLabel, App.GOLD, this::showMapInfo);
    savedLabel.setForeground(App.TEXT_MUTED);
    savedLabel.setFont(new Font("SansSerif", Font.PLAIN, 12));
    JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    left.setOpaque(false);
    left.add(back);
    left.add(titleLabel);
    left.add(savedLabel);
    top.add(left, BorderLayout.WEST);

    combatBadge.setForeground(App.GOLD);
    combatBadge.setFont(new Font("SansSerif", Font.BOLD, 13));
    combatBadge.setBorder(BorderFactory.createCompoundBorder(new LineBorder(App.GOLD, 1, true), new EmptyBorder(5, 10, 5, 10)));
    combatBadge.setToolTipText("Initiative order");
    hoverLabel(combatBadge, App.GOLD, () -> setTab(TAB_ORDER));

    JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
    right.setOpaque(false);
    placeButton.addActionListener(e -> showPlacePicker());
    startButton.setToolTipText("Assign teams, roll initiative and start the encounter");
    startButton.addActionListener(e -> showCombatSetup());
    editMapButton.addActionListener(e -> {
        if (asset == null) return;
        persistNow();
        String id = CustomAssets.str(asset, "id");
        mapEditor.open(id, true, "COMBAT", () -> reloadMap(id));
    });
    JButton zoomOut = Tokens.smallButton("−", "Zoom out");
    zoomOut.addActionListener(e -> board.zoomBy(1 / 1.25, board.getWidth() / 2.0, board.getHeight() / 2.0));
    JButton zoomIn = Tokens.smallButton("+", "Zoom in");
    zoomIn.addActionListener(e -> board.zoomBy(1.25, board.getWidth() / 2.0, board.getHeight() / 2.0));
    JButton fit = Tokens.smallButton("Fit", "Fit the whole map in view");
    fit.addActionListener(e -> board.fit());
    right.add(combatBadge);
    right.add(placeButton);
    right.add(startButton);
    right.add(editMapButton);
    right.add(zoomOut);
    right.add(zoomIn);
    right.add(fit);
    top.add(right, BorderLayout.EAST);
    boardCard.add(top, BorderLayout.NORTH);

    boardCard.add(board, BorderLayout.CENTER);

    // side panel (combat only)
    side.setBackground(App.SHEET_CARD);
    side.setBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, App.SHEET_BORDER));
    side.setPreferredSize(new Dimension(350, 100));
    JPanel tabs = new JPanel(new GridLayout(2, 2, 6, 6));
    tabs.setBackground(App.SHEET_CARD);
    tabs.setBorder(new EmptyBorder(10, 10, 8, 10));
    for (String t : new String[]{TAB_TURN, TAB_ORDER, TAB_TEAMS, TAB_SETTINGS}) {
        JButton b = new JButton(t);
        b.setFont(new Font("SansSerif", Font.BOLD, 12));
        b.setFocusPainted(false);
        b.setOpaque(true);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(e -> setTab(t));
        tabButtons.put(t, b);
        tabs.add(b);
    }
    side.add(tabs, BorderLayout.NORTH);
    sideContent.setLayout(new BoxLayout(sideContent, BoxLayout.Y_AXIS));
    sideContent.setBackground(App.SHEET_CARD);
    sideContent.setBorder(new EmptyBorder(6, 14, 14, 14));
    JPanel sideTop = new WidthTrackingPanel(); // follows the viewport width so rows never get clipped
    sideTop.setBackground(App.SHEET_CARD);
    sideTop.add(sideContent, BorderLayout.NORTH);
    sideScroll = new JScrollPane(sideTop);
    App.applyDarkScrollBar(sideScroll);
    sideScroll.setBorder(null);
    sideScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    sideScroll.getViewport().setBackground(App.SHEET_CARD);
    side.add(sideScroll, BorderLayout.CENTER);
    side.setVisible(false);
    boardCard.add(side, BorderLayout.EAST);

    JPanel bottom = new JPanel(new BorderLayout());
    bottom.setBackground(App.BG_PANEL);
    bottom.setBorder(new EmptyBorder(6, 14, 6, 14));
    statusLabel.setForeground(App.TEXT_MUTED);
    statusLabel.setFont(new Font("SansSerif", Font.PLAIN, 12));
    bottom.add(statusLabel, BorderLayout.WEST);
    JLabel help = new JLabel("1 square = 5 ft.   •   Drag tokens to reposition   •   Wheel: zoom   •   Right-drag: pan   •   Esc: cancel");
    help.setForeground(App.TEXT_MUTED);
    help.setFont(new Font("SansSerif", Font.PLAIN, 12));
    bottom.add(help, BorderLayout.EAST);
    boardCard.add(bottom, BorderLayout.SOUTH);
    inner.add(boardCard, "BOARD");

    // Esc cancels placing / moving (overlays answer Esc first when one is open)
    panel.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "combatCancel");
    panel.getActionMap().put("combatCancel", new AbstractAction() {
        @Override
        public void actionPerformed(ActionEvent e) {
            cancelModes();
        }

        @Override
        public boolean isEnabled() {
            if (!panel.isShowing() || !boardShown || (placing == null && !moveMode && targeting == null && spellTargeting == null)) return false;
            JRootPane root = SwingUtilities.getRootPane(panel);
            return root != null && root.getLayeredPane().getComponentsInLayer(JLayeredPane.MODAL_LAYER).length == 0;
        }
    });

    panel.addComponentListener(new ComponentAdapter() {
        @Override
        public void componentShown(ComponentEvent e) {
            if (boardShown && asset != null) {
                // characters / NPCs may have been edited elsewhere (token look, HP, size...)
                refreshSources();
                refreshAll();
            } else {
                showPick();
            }
        }
    });
    showPick();
}

// ===============================================================
// Map list
// ===============================================================
private void showPick() {
    if (asset != null) persistNow();
    cancelModes();
    boardShown = false;
    pickList.removeAll();
    JLabel selectMapLabel = new JLabel("Select a map");
    selectMapLabel.setForeground(App.TEXT_LIGHT);
    selectMapLabel.setFont(new Font("SansSerif", Font.BOLD, 20));
    selectMapLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
    pickList.add(selectMapLabel);
    pickList.add(Box.createRigidArea(new Dimension(0, 14)));

    List<Map<String, Object>> maps = CustomAssets.all(CustomAssets.MAPS);
    if (maps.isEmpty()) {
        JLabel none = new JLabel("None available. Create maps in Assets → Maps.");
        none.setForeground(App.TEXT_MUTED);
        none.setFont(new Font("SansSerif", Font.PLAIN, 16));
        none.setAlignmentX(Component.CENTER_ALIGNMENT);
        pickList.add(none);
    }
    for (Map<String, Object> m : maps) {
        String id = CustomAssets.str(m, "id");
        JPanel row = new JPanel(new BorderLayout(10, 2));
        row.setBackground(App.BG_PANEL);
        row.setBorder(BorderFactory.createCompoundBorder(new LineBorder(App.BG_FIELD, 1, true), new EmptyBorder(10, 14, 10, 14)));
        row.setMaximumSize(new Dimension(520, 64));
        row.setAlignmentX(Component.CENTER_ALIGNMENT);
        JLabel name = new JLabel(CustomAssets.str(m, "name"));
        name.setForeground(App.GOLD);
        name.setFont(new Font("Serif", Font.BOLD, 17));
        int placed = m.get("tokens") instanceof List ? ((List<?>) m.get("tokens")).size() : 0;
        String extra = (placed > 0 ? "  •  " + placed + (placed == 1 ? " token" : " tokens") : "")
                + (m.get("combat") instanceof Map ? "  •  combat in progress" : "");
        JLabel sub = new JLabel(CustomAssets.summary(CustomAssets.MAPS, m) + extra);
        sub.setForeground(App.TEXT_MUTED);
        sub.setFont(new Font("SansSerif", Font.PLAIN, 12));
        row.add(name, BorderLayout.NORTH);
        row.add(sub, BorderLayout.CENTER);
        App.clickableCard(row, () -> open(id));
        pickList.add(row);
        pickList.add(Box.createRigidArea(new Dimension(0, 10)));
    }
    pickList.revalidate();
    pickList.repaint();
    innerLayout.show(inner, "PICK");
}

// ===============================================================
// Loading / saving
// ===============================================================
void open(String mapId) {
    Map<String, Object> a = CustomAssets.find(CustomAssets.MAPS, mapId);
    if (a == null) return;
    asset = a;
    model = MapEditorPanel.MapModel.fromJson(a.get("grid"));
    titleLabel.setText(CustomAssets.str(a, "name"));
    savedLabel.setText(" ");
    placing = null;
    moveMode = false;
    tab = TAB_TURN;
    loadState();
    refreshSources();
    boardShown = true;
    innerLayout.show(inner, "BOARD");
    refreshAll();
    setStatus(tokens.isEmpty() ? "Use + Place Token to put characters and NPCs on the map." : defaultStatus());
    SwingUtilities.invokeLater(board::fit);
}

// After the map editor closes: keep tokens, pick up the new grid (and size)
private void reloadMap(String mapId) {
    Map<String, Object> a = CustomAssets.find(CustomAssets.MAPS, mapId);
    if (a == null) {
        asset = null;
        showPick();
        return;
    }
    asset = a;
    model = MapEditorPanel.MapModel.fromJson(a.get("grid"));
    titleLabel.setText(CustomAssets.str(a, "name"));
    refreshSources();
    persistNow();
    refreshAll();
}

private void loadState() {
    tokens.clear();
    order.clear();
    active = null;
    inCombat = false;
    round = 1;
    Arrays.fill(teamNames, "");
    Object tl = asset.get("tokens");
    if (tl instanceof List) {
        for (Object o : (List<?>) tl) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            Tok t = new Tok();
            t.uid = CustomAssets.str(m, "uid");
            if (t.uid.isEmpty()) t.uid = CustomAssets.newId();
            t.kind = PC.equals(CustomAssets.str(m, "kind")) ? PC : NPC;
            t.refId = CustomAssets.str(m, "refId");
            t.label = CustomAssets.str(m, "label");
            t.x = CustomAssets.intVal(m, "x", 0);
            t.y = CustomAssets.intVal(m, "y", 0);
            t.hp = CustomAssets.intVal(m, "hp", -1);
            t.team = Math.max(-1, Math.min(TEAMS - 1, CustomAssets.intVal(m, "team", -1)));
            t.init = CustomAssets.intVal(m, "init", 0);
            t.ammo = intMap(m.get("ammo"));
            t.modOverrides = intMap(m.get("damageMods"));
            t.dodging = CustomAssets.bool(m, "dodging");
            t.reactionsPerRound = Math.max(0, CustomAssets.intVal(m, "reactionsPerRound", 1));
            t.reactionsUsed = CustomAssets.intVal(m, "reactionsUsed", CustomAssets.bool(m, "reactionUsed") ? 1 : 0);
            t.conditions = CustomAssets.list(m, "conditions");
            t.items = intMap(m.get("items"));
            t.itemsLoaded = m.get("items") instanceof Map;
            if (m.get("hands") instanceof Map) {
                t.hands = new LinkedHashMap<>();
                for (Map.Entry<?, ?> en : ((Map<?, ?>) m.get("hands")).entrySet()) t.hands.put(String.valueOf(en.getKey()), en.getValue());
            }
            t.carriesTorch = CustomAssets.bool(m, "torch");
            t.tempHp = Math.max(0, CustomAssets.intVal(m, "tempHp", 0));
            t.effects = CombatSpells.readEffects(m.get("effects"));
            t.concentration = CustomAssets.str(m, "concentration");
            if (m.get("slots") instanceof List) {
                List<?> sl = (List<?>) m.get("slots");
                for (int i = 0; i < 10 && i < sl.size(); i++) t.slots[i] = sl.get(i) instanceof Number ? Math.max(0, ((Number) sl.get(i)).intValue()) : 0;
                t.slotsLoaded = true;
            }
            t.freeCasts = intMap(m.get("freeCasts"));
            t.slotTurn = CustomAssets.str(m, "slotTurn");
            if (m.get("deathSaves") instanceof List) {
                List<?> ds = (List<?>) m.get("deathSaves");
                t.deathSuccesses = ds.size() > 0 && ds.get(0) instanceof Number ? Math.max(0, Math.min(3, ((Number) ds.get(0)).intValue())) : 0;
                t.deathFailures = ds.size() > 1 && ds.get(1) instanceof Number ? Math.max(0, Math.min(3, ((Number) ds.get(1)).intValue())) : 0;
            }
            t.dead = CustomAssets.bool(m, "dead");
            if (m.get("ready") instanceof Map) {
                Map<?, ?> r = (Map<?, ?>) m.get("ready");
                t.readyKind = CustomAssets.str(r, "kind");
                t.readyTrigger = CustomAssets.str(r, "trigger");
                t.readyAttack = CustomAssets.str(r, "attack");
            }
            if (m.get("featureUses") instanceof Map) {
                t.featureUses = intMap(m.get("featureUses"));
                t.featuresLoaded = true;
            }
            if (m.get("featureTurn") instanceof Map) {
                for (Map.Entry<?, ?> en : ((Map<?, ?>) m.get("featureTurn")).entrySet()) t.featureTurn.put(String.valueOf(en.getKey()), String.valueOf(en.getValue()));
            }
            if (m.get("featureRolls") instanceof Map) t.featureRolls = ClassFeatures.rollsMap(m.get("featureRolls"));
            if (m.get("featurePicks") instanceof Map) {
                for (Map.Entry<?, ?> en : ((Map<?, ?>) m.get("featurePicks")).entrySet()) t.featurePicks.put(String.valueOf(en.getKey()), String.valueOf(en.getValue()));
            }
            t.sustained = CustomAssets.bool(m, "sustained");
            t.extraStrikes = Math.max(0, CustomAssets.intVal(m, "extraStrikes", 0));
            // FeatureRuntime state
            t.extraAttacks = Math.max(0, CustomAssets.intVal(m, "extraAttacks", 0));
            t.freeMove = Math.max(0, CustomAssets.intVal(m, "freeMove", 0));
            t.movedFt = Math.max(0, CustomAssets.intVal(m, "movedFt", 0));
            t.events = new HashMap<>(intMap(m.get("events")));
            t.eventsBase = new HashMap<>(intMap(m.get("eventsBase")));
            t.tookTurn = CustomAssets.bool(m, "tookTurn");
            t.turnActions = new HashSet<>(CustomAssets.list(m, "turnActions"));
            tokens.add(t);
        }
    }
    zones.clear();
    if (asset.get("spellZones") instanceof List) {
        for (Object o : (List<?>) asset.get("spellZones")) if (o instanceof Map) zones.add(CombatSpells.Zone.fromJson((Map<?, ?>) o));
    }
    List<String> names = CustomAssets.list(asset, "teamNames");
    Object rawNames = asset.get("teamNames");
    if (rawNames instanceof List) {
        List<?> rn = (List<?>) rawNames;
        for (int i = 0; i < TEAMS && i < rn.size(); i++) teamNames[i] = rn.get(i) == null ? "" : String.valueOf(rn.get(i)).trim();
    } else {
        for (int i = 0; i < TEAMS && i < names.size(); i++) teamNames[i] = names.get(i);
    }
    Object c = asset.get("combat");
    if (c instanceof Map) {
        Map<?, ?> cm = (Map<?, ?>) c;
        inCombat = true;
        round = Math.max(1, CustomAssets.intVal(cm, "round", 1));
        moveLeft = CustomAssets.intVal(cm, "moveLeft", 0);
        attacksLeft = CustomAssets.intVal(cm, "attacksLeft", 1);
        bonusAttackUsed = CustomAssets.bool(cm, "bonusAttackUsed");
        actionUsed = CustomAssets.bool(cm, "actionUsed");
        attackAction = CustomAssets.bool(cm, "attackAction");
        disengaged = CustomAssets.bool(cm, "disengaged");
        for (String uid : CustomAssets.list(cm, "order")) {
            Tok t = byUid(uid);
            if (t != null && !order.contains(t)) order.add(t);
        }
        for (Tok t : tokens) if (!order.contains(t)) order.add(t);
        active = byUid(CustomAssets.str(cm, "active"));
        if (active == null && !order.isEmpty()) active = order.get(0);
    }
}

private Tok byUid(String uid) {
    for (Tok t : tokens) if (t.uid.equals(uid)) return t;
    return null;
}

// Re-reads every token's character / NPC; drops tokens whose source is gone and keeps the rest on the map
private void refreshSources() {
    Map<String, Map<?, ?>> pcs = new HashMap<>();
    FeatureRuntime.clearCache(); // characters may have changed (features, choices)
    FeatureRuntime.host = this;
    for (Object o : CharacterStorage.loadWithIds()) {
        if (o instanceof Map) pcs.put(CharacterStorage.recStr((Map<?, ?>) o, "id"), (Map<?, ?>) o);
    }
    boolean changed = false;
    for (Iterator<Tok> it = tokens.iterator(); it.hasNext(); ) {
        Tok t = it.next();
        if (!applySource(t, pcs)) {
            it.remove();
            order.remove(t);
            if (active == t) active = order.isEmpty() ? null : order.get(0);
            changed = true;
            continue;
        }
        int nx = Math.max(0, Math.min(model.width - t.size, t.x)), ny = Math.max(0, Math.min(model.height - t.size, t.y));
        if (nx != t.x || ny != t.y) {
            t.x = nx;
            t.y = ny;
            changed = true;
        }
    }
    if (inCombat && order.isEmpty()) {
        inCombat = false;
        changed = true;
    }
    if (placing != null && !applySource(placing, pcs)) placing = null;
    if (moveMode) computeReach();
    if (changed) persistNow();
}

private boolean applySource(Tok t, Map<String, Map<?, ?>> pcs) {
    if (PC.equals(t.kind)) {
        Map<?, ?> rec = pcs.get(t.refId);
        if (rec == null) return false;
        rec = FeatureRuntime.withFeatureStats(rec); // ability score increases from class features (Primal Champion)
        t.source = rec;
        t.sourceName = CharacterStorage.recStr(rec, "name");
        if (t.sourceName.isEmpty()) t.sourceName = "Unnamed Character";
        t.sizeName = CharacterStorage.recStr(rec, "size").isEmpty() ? "Medium" : CharacterStorage.recStr(rec, "size");
        Integer hp = CharacterStorage.recInt(rec, "hp");
        t.maxHp = hp != null && hp > 0 ? hp : 1;
        Integer sp = CharacterStorage.recInt(rec, "speed");
        t.speed = sp != null ? Math.max(0, sp) : 30;
        if (t.hands == null) t.hands = WeaponRules.handsJson(WeaponRules.hands(rec));
        t.speed += ClassFeatures.speedBonus(combatRec(t)); // Unarmed Movement (no armor, no Shield in hand)
        int dexMod = GameData.abilityModifier(CharacterStorage.recStatsMap(rec).getOrDefault("DEX", 10));
        t.initBonus = dexMod;
        // what it holds in this encounter: starts as the sheet's grip, then changes with Use Item (never written back)
        if (t.hands == null) t.hands = WeaponRules.handsJson(WeaponRules.hands(rec));
        t.hands = WeaponRules.handsJson(WeaponRules.hands(combatRec(t))); // drops items the character no longer owns
        t.ac = WeaponRules.armorClass(combatRec(t));
        t.style = Tokens.read(rec.get("token"), Tokens.PC_COLOR);
        String cls = CharacterStorage.recStr(rec, "characterClass");
        t.subtitle = "Character · Level " + CharacterStorage.recLevel(rec) + (cls.isEmpty() ? "" : " " + cls);
        if (t.label.isEmpty() || !t.label.equals(t.sourceName)) t.label = t.sourceName; // characters always show their name
    } else {
        Map<String, Object> a = CustomAssets.find(CustomAssets.NPCS, t.refId);
        if (a == null) return false;
        t.source = a;
        t.sourceName = CustomAssets.str(a, "name");
        t.sizeName = CustomAssets.str(a, "size").isEmpty() ? "Medium" : CustomAssets.str(a, "size");
        t.maxHp = Math.max(1, leadingInt(CustomAssets.str(a, "hp"), 1));
        t.speed = Math.max(0, leadingInt(CustomAssets.str(a, "speed"), 30));
        int initField = CustomAssets.intVal(a, "initiative", 0); // 2024 stat blocks list it (0 = the DEX modifier)
        t.initBonus = initField != 0 ? initField : GameData.abilityModifier(CustomAssets.abilities(a).get("DEX"));
        t.ac = CustomAssets.intVal(a, "ac", 10);
        t.style = Tokens.read(a.get("token"), Tokens.NPC_COLOR);
        String role = CustomAssets.str(a, "role");
        t.subtitle = "NPC · CR " + CustomAssets.str(a, "cr") + (role.isEmpty() ? "" : " · " + role);
        if (t.label.isEmpty()) t.label = t.sourceName;
    }
    if (PC.equals(t.kind)) {
        t.attacks = WeaponRules.characterAttacks(combatRec(t));
        t.attacksPerAction = WeaponRules.attacksPerAction(t.source);
    } else {
        @SuppressWarnings("unchecked")
        Map<String, Object> npc = (Map<String, Object>) t.source;
        t.attacks = WeaponRules.npcAttacks(npc);
        t.attacksPerAction = WeaponRules.npcAttacksPerAction(npc);
    }
    adjustSpellAttacks(t); // Shillelagh
    // damage modifiers: an NPC's typed traits, or a character's species resistances (e.g. a Dwarf resists Poison)
    t.sourceMods = NPC.equals(t.kind) ? DamageRules.fromTraits(t.source) : SpeciesTraits.damageMods(t.source);
    applyForm(t); // Wild Shape: the creature form's size, Speed, AC, attacks and damage traits
    if (PC.equals(t.kind)) t.attacks = FeatureRuntime.adjustAttacks(t, t.attacks); // class features: attack ability, damage types, reach, mastery
    // ammunition this token's attacks need but isn't tracking yet (combat-only copy; the sheet is never changed)
    for (WeaponRules.Attack a : t.attacks) if (!a.ammo.isEmpty() && !t.ammo.containsKey(a.ammo)) t.ammo.put(a.ammo, startingAmmo(t, a.ammo));
    if (!t.itemsLoaded) {
        // first time: copy usable items and current conditions from the character sheet (combat-only copies)
        t.itemsLoaded = true;
        if (PC.equals(t.kind)) {
            t.items = CombatItems.fromEquipment(CharacterStorage.recList(t.source, "equipment"));
            for (String c : App.recConditions(t.source)) if (!"Conscious".equals(c) && !t.conditions.contains(c)) t.conditions.add(c);
        }
    }
    if (!t.slotsLoaded) loadSlots(t); // first time: spell slots left on the sheet (combat-only copy)
    if (!t.featuresLoaded) loadFeatures(t); // first time: class feature uses left on the sheet (combat-only copy)
    t.size =Math.min(sizeSquares(t.sizeName), Math.max(1, Math.min(model.width, model.height)));
    if (t.hp < 0 || t.hp > t.maxHp) t.hp = t.maxHp;
    t.baseAc = t.ac;
    t.baseSpeed = t.speed;
    applySpellStats(t);
    return true;
}

// The character record as combat sees it: the sheet, but holding this token's combat grip
private static Map<?, ?> combatRec(Tok t) {
    if (t.source == null || t.hands == null) return t.source;
    Map<Object, Object> copy = new LinkedHashMap<>(t.source);
    copy.put("hands", t.hands);
    return copy;
}

// Changes what a character token holds (combat only) and rebuilds its attacks and AC
private void equipHand(Tok t, String item, int which) {
    if (t.source == null) return;
    WeaponRules.Hands h = WeaponRules.hands(combatRec(t));
    WeaponRules.equip(h, item, which, CharacterStorage.recList(t.source, "equipment"));
    t.hands = WeaponRules.handsJson(h);
    t.hands = WeaponRules.handsJson(WeaponRules.hands(combatRec(t)));
    t.ac = WeaponRules.armorClass(combatRec(t));
    t.baseAc = t.ac;
    applySpellStats(t); // Mage Armor / Shield of Faith / Shield on top of the new grip
    rebuildAttacks(t);
    for (WeaponRules.Attack a : t.attacks) if (!a.ammo.isEmpty() && !t.ammo.containsKey(a.ammo)) t.ammo.put(a.ammo, startingAmmo(t, a.ammo));
    persistSoon();
    refreshAll();
}

// "Hand 1: Longsword · Hand 2: Shield" (or "Both hands: Greatsword")
private static String handsText(Tok t) {
    WeaponRules.Hands h = WeaponRules.hands(combatRec(t));
    String main = h.main.isEmpty() ? "empty" : h.main, off = h.off.isEmpty() ? "empty" : h.off;
    if (h.twoHanded && !h.main.isEmpty()) return "Both hands: " + main;
    return "Hand 1: " + main + "  ·  Hand 2: " + off;
}

private void persistSoon() {
    savedLabel.setText(" ");
    saveTimer.restart();
}

private void persistNow() {
    saveTimer.stop();
    if (asset == null) return;
    List<Object> tl = new ArrayList<>();
    for (Tok t : tokens) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uid", t.uid);
        m.put("kind", t.kind);
        m.put("refId", t.refId);
        m.put("label", t.label);
        m.put("x", t.x);
        m.put("y", t.y);
        m.put("hp", t.hp);
        m.put("team", t.team);
        m.put("init", t.init);
        m.put("ammo", new LinkedHashMap<String, Object>(t.ammo));
        m.put("damageMods", new LinkedHashMap<String, Object>(t.modOverrides));
        m.put("dodging", t.dodging);
        m.put("reactionsPerRound", t.reactionsPerRound);
        m.put("reactionsUsed", t.reactionsUsed);
        m.put("conditions", new ArrayList<Object>(t.conditions));
        m.put("items", new LinkedHashMap<String, Object>(t.items));
        if (t.hands != null) m.put("hands", new LinkedHashMap<String, Object>(t.hands));
        if (t.carriesTorch) m.put("torch", true);
        if (t.tempHp > 0) m.put("tempHp", t.tempHp);
        if (!t.effects.isEmpty()) m.put("effects", CombatSpells.writeEffects(t.effects));
        if (!t.concentration.isEmpty()) m.put("concentration", t.concentration);
        if (t.slotsLoaded) {
            List<Object> sl = new ArrayList<>();
            for (int v : t.slots) sl.add(v);
            m.put("slots", sl);
            m.put("freeCasts", new LinkedHashMap<String, Object>(t.freeCasts));
        }
        if (!t.slotTurn.isEmpty()) m.put("slotTurn", t.slotTurn);
        if (t.deathSuccesses > 0 || t.deathFailures > 0) m.put("deathSaves", new ArrayList<Object>(Arrays.asList(t.deathSuccesses, t.deathFailures)));
        if (t.dead) m.put("dead", true);
        if (!t.readyKind.isEmpty()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("kind", t.readyKind);
            r.put("trigger", t.readyTrigger);
            r.put("attack", t.readyAttack);
            m.put("ready", r);
        }
        if (t.featuresLoaded) m.put("featureUses", new LinkedHashMap<String, Object>(t.featureUses));
        if (!t.featureTurn.isEmpty()) m.put("featureTurn", new LinkedHashMap<String, Object>(t.featureTurn));
        if (!t.featureRolls.isEmpty()) m.put("featureRolls", ClassFeatures.rollsJson(t.featureRolls));
        if (!t.featurePicks.isEmpty()) m.put("featurePicks", new LinkedHashMap<String, Object>(t.featurePicks));
        if (t.sustained) m.put("sustained", true);
        if (t.extraStrikes > 0) m.put("extraStrikes", t.extraStrikes);
        if (t.extraAttacks > 0) m.put("extraAttacks", t.extraAttacks);
        if (t.freeMove > 0) m.put("freeMove", t.freeMove);
        if (t.movedFt > 0) m.put("movedFt", t.movedFt);
        if (!t.events.isEmpty()) m.put("events", new LinkedHashMap<String, Object>(t.events));
        if (!t.eventsBase.isEmpty()) m.put("eventsBase", new LinkedHashMap<String, Object>(t.eventsBase));
        if (t.tookTurn) m.put("tookTurn", true);
        if (!t.turnActions.isEmpty()) m.put("turnActions", new ArrayList<Object>(t.turnActions));
        tl.add(m);
    }
    asset.put("tokens", tl);
    if (zones.isEmpty()) asset.remove("spellZones");
    else {
        List<Object> zl = new ArrayList<>();
        for (CombatSpells.Zone z : zones) zl.add(z.toJson());
        asset.put("spellZones", zl);
    }
    asset.put("teamNames", new ArrayList<Object>(Arrays.asList((Object[]) teamNames)));
    if (inCombat) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("round", round);
        c.put("active", active == null ? "" : active.uid);
        c.put("moveLeft", moveLeft);
        c.put("attacksLeft", attacksLeft);
        c.put("bonusAttackUsed", bonusAttackUsed);
        c.put("actionUsed", actionUsed);
        c.put("attackAction", attackAction);
        c.put("disengaged", disengaged);
        List<Object> ids = new ArrayList<>();
        for (Tok t : order) ids.add(t.uid);
        c.put("order", ids);
        asset.put("combat", c);
    } else {
        asset.remove("combat");
    }
    CustomAssets.putQuiet(CustomAssets.MAPS, asset);
    savedLabel.setText("Saved");
}

// ===============================================================
// Refresh helpers
// ===============================================================
private void refreshAll() {
    checkGrapples();
    startButton.setVisible(!inCombat);
    combatBadge.setVisible(inCombat);
    combatBadge.setText("Round " + round + (active != null ? "  •  " + active.label + "'s turn" : ""));
    side.setVisible(inCombat);
    refreshSide();
    board.repaint();
    panel.revalidate();
}

private void setStatus(String s) {
    statusLabel.setText(s == null || s.isEmpty() ? " " : s);
}

private String defaultStatus() {
    if (inCombat && active != null) {
        return "Round " + round + ": " + active.label + "'s turn. " + moveLeft + " ft. of movement left.";
    }
    return tokens.size() + (tokens.size() == 1 ? " token" : " tokens") + " on the map. Drag tokens to move them, click one for details.";
}

private void cancelModes() {
    boolean had = placing != null || moveMode || targeting != null || spellTargeting != null || teleporting != null;
    if (targetingCast != null && targetingCast.refund != null) targetingCast.refund.run(); // True Strike cancelled: refund it
    targetingCast = null;
    targeting = null;
    spellTargeting = null;
    teleporting = null;
    placing = null;
    placingLeft = 0;
    if (moveMode) setMoveMode(false);
    if (had) {
        setStatus(defaultStatus());
        board.repaint();
    }
}

static String teamName(String[] names, int team) {
    if (team < 0 || team >= TEAMS) return "No team";
    String n = names[team] == null ? "" : names[team].trim();
    return n.isEmpty() ? "Team " + (team + 1) : n;
}

private String teamName(int team) {
    return teamName(teamNames, team);
}

private Color teamColor(int team) {
    return team >= 0 && team < TEAMS ? TEAM_COLORS[team] : NO_TEAM;
}

// ===============================================================
// Placement
// ===============================================================
private void showPlacePicker() {
    cancelModes();
    JPanel list = new JPanel();
    list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
    list.setOpaque(false);
    Runnable[] close = new Runnable[1];
    Map<String, Map<?, ?>> pcs = new LinkedHashMap<>();
    for (Object o : CharacterStorage.loadWithIds()) {
        if (o instanceof Map) pcs.put(CharacterStorage.recStr((Map<?, ?>) o, "id"), (Map<?, ?>) o);
    }

    list.add(sectionCaption("CHARACTERS"));
    if (pcs.isEmpty()) list.add(muted("No characters yet. Create them from Characters on the main menu."));
    for (Map.Entry<String, Map<?, ?>> en : pcs.entrySet()) {
        Tok tpl = new Tok();
        tpl.kind = PC;
        tpl.refId = en.getKey();
        if (!applySource(tpl, pcs)) continue;
        boolean onMap = false;
        for (Tok t : tokens) if (PC.equals(t.kind) && t.refId.equals(tpl.refId)) onMap = true;
        JButton act = App.overlayButton(onMap ? "On Map" : "Place", !onMap);
        act.setEnabled(!onMap);
        if (onMap) act.setToolTipText("Each character can be on the map once. Drag their token to move it.");
        act.addActionListener(e -> {
            close[0].run();
            startPlacing(tpl, 1);
        });
        list.add(pickerRow(tpl, tpl.subtitle + " · " + tpl.sizeName, null, act));
    }

    list.add(Box.createRigidArea(new Dimension(0, 12)));
    // NPCs: homebrew, then the built-in beasts; a search box filters both (there are a lot of beasts)
    JTextField search = new JTextField();
    App.styleTextField(search);
    search.setToolTipText("Filter NPCs by name, creature type or CR");
    search.setMaximumSize(new Dimension(540, 32));
    search.setAlignmentX(Component.LEFT_ALIGNMENT);
    JPanel npcRows = new JPanel();
    npcRows.setLayout(new BoxLayout(npcRows, BoxLayout.Y_AXIS));
    npcRows.setOpaque(false);
    npcRows.setAlignmentX(Component.LEFT_ALIGNMENT);
    JPanel searchRow = new JPanel(new BorderLayout(8, 0));
    searchRow.setOpaque(false);
    searchRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    searchRow.setMaximumSize(new Dimension(540, 32));
    searchRow.add(sectionCaption("NPCS"), BorderLayout.WEST);
    searchRow.add(search, BorderLayout.CENTER);
    list.add(searchRow);
    list.add(Box.createRigidArea(new Dimension(0, 6)));
    list.add(npcRows);
    Runnable fill = () -> {
        npcRows.removeAll();
        String q = search.getText().trim().toLowerCase();
        int shown = 0;
        boolean beastHeader = false;
        for (Map<String, Object> a : CustomAssets.placeableNpcs()) {
            String id = CustomAssets.str(a, "id");
            boolean builtin = BeastData.isBuiltin(a);
            boolean onMap = false;
            for (Tok t : tokens) if (NPC.equals(t.kind) && t.refId.equals(id)) onMap = true;
            if (!builtin && !onMap && !Tags.allowedAsset(CustomAssets.NPCS, a)) continue; // campaign content filters
            String hay = (CustomAssets.str(a, "name") + " " + CustomAssets.str(a, "creatureType") + " cr " + CustomAssets.str(a, "cr")).toLowerCase();
            if (!q.isEmpty() && !hay.contains(q)) continue;
            Tok tpl = new Tok();
            tpl.kind = NPC;
            tpl.refId = id;
            if (!applySource(tpl, pcs)) continue;
            if (builtin && !beastHeader) {
                beastHeader = true;
                JLabel h = muted("Built-in beasts (SRD)");
                h.setBorder(new EmptyBorder(8, 0, 4, 0));
                npcRows.add(h);
            }
            JSpinner qty = new JSpinner(new SpinnerNumberModel(1, 1, 20, 1));
            qty.setToolTipText("How many to place (they're numbered: " + tpl.sourceName + " 1, " + tpl.sourceName + " 2, ...)");
            qty.setPreferredSize(new Dimension(54, 28));
            styleSpinner(qty);
            JButton act = App.overlayButton("Place", true);
            act.addActionListener(e -> {
                close[0].run();
                startPlacing(tpl, (Integer) qty.getValue());
            });
            npcRows.add(pickerRow(tpl, tpl.subtitle + " · " + tpl.sizeName + " · HP " + tpl.maxHp, qty, act));
            shown++;
        }
        if (shown == 0) npcRows.add(muted(q.isEmpty() ? "No NPCs to place. Create them with Characters → Add New Character → NPC, or in Assets → NPCs."
                : "No NPC matches \"" + search.getText().trim() + "\"."));
        npcRows.revalidate();
        npcRows.repaint();
    };
    fill.run();
    search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
        public void insertUpdate(javax.swing.event.DocumentEvent e) { fill.run(); }
        public void removeUpdate(javax.swing.event.DocumentEvent e) { fill.run(); }
        public void changedUpdate(javax.swing.event.DocumentEvent e) { fill.run(); }
    });

    JScrollPane sp = new JScrollPane(list);
    App.applyDarkScrollBar(sp);
    sp.setBorder(null);
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    sp.setPreferredSize(new Dimension(560, Math.min(460, list.getPreferredSize().height + 8)));
    close[0] = App.showSheetOverlay(board, "Place Token", sp, null);
}

private JPanel pickerRow(Tok tpl, String sub, JComponent extra, JButton act) {
    JPanel row = new JPanel(new BorderLayout(10, 0));
    row.setOpaque(false);
    row.setBorder(new EmptyBorder(4, 2, 4, 2));
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    row.setMaximumSize(new Dimension(560, 52));
    row.add(new Tokens.Preview(tpl.style, tpl.sourceName, 40, null), BorderLayout.WEST);
    JLabel l = new JLabel("<html><b>" + App.escapeHtml(tpl.sourceName) + "</b><br><span style='color:#aaa5a0'>"
            + App.escapeHtml(sub) + "</span></html>");
    l.setForeground(App.GOLD);
    l.setFont(new Font("SansSerif", Font.PLAIN, 13));
    App.clickable(l, () -> showSourceDetail(l, tpl));
    row.add(l, BorderLayout.CENTER);
    JPanel r = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 6));
    r.setOpaque(false);
    if (extra != null) r.add(extra);
    r.add(act);
    row.add(r, BorderLayout.EAST);
    return row;
}

private void startPlacing(Tok tpl, int count) {
    placing = tpl;
    placingLeft = count;
    setStatus(placingStatus());
    board.repaint();
}

private String placingStatus() {
    return "Click a square to place " + placing.sourceName + (placingLeft > 1 ? " (" + placingLeft + " left)" : "")
            + ". Right-click or Esc to stop.";
}

// Next label for a new token: characters use their name; NPCs are numbered once there's more than one
private String labelFor(Tok tpl) {
    if (PC.equals(tpl.kind)) return tpl.sourceName;
    String name = tpl.sourceName;
    int max = 0;
    boolean any = false;
    for (Tok t : tokens) {
        if (!NPC.equals(t.kind) || !t.refId.equals(tpl.refId)) continue;
        any = true;
        if (t.label.equals(name)) {
            t.label = name + " 1"; // the first one gets a number once a second arrives
            max = Math.max(max, 1);
        } else if (t.label.startsWith(name + " ")) {
            try {
                max = Math.max(max, Integer.parseInt(t.label.substring(name.length() + 1).trim()));
            } catch (NumberFormatException ignored) {
                // renamed token: doesn't affect numbering
            }
        }
    }
    return any ? name + " " + (max + 1) : name;
}

private int[] anchorFor(int size, int cx, int cy) {
    return new int[]{Math.max(0, Math.min(model.width - size, cx)), Math.max(0, Math.min(model.height - size, cy))};
}

// In bounds and not overlapping another token (`ignoreDown`: defeated tokens don't count)
private boolean fits(Tok self, int size, int x, int y, boolean ignoreDown) {
    if (x < 0 || y < 0 || x + size > model.width || y + size > model.height) return false;
    for (Tok o : tokens) {
        if (o == self || (ignoreDown && o.down())) continue;
        if (x < o.x + o.size && o.x < x + size && y < o.y + o.size && o.y < y + size) return false;
    }
    return true;
}

private void placeAt(int cx, int cy) {
    int[] a = anchorFor(placing.size, cx, cy);
    if (!fits(null, placing.size, a[0], a[1], false)) {
        setStatus("That space is taken. " + placingStatus());
        return;
    }
    Tok t = new Tok();
    t.uid = CustomAssets.newId();
    t.kind = placing.kind;
    t.refId = placing.refId;
    t.label = labelFor(placing);
    t.x = a[0];
    t.y = a[1];
    Map<String, Map<?, ?>> pcs = new HashMap<>();
    if (placing.source != null && PC.equals(placing.kind)) pcs.put(placing.refId, placing.source);
    applySource(t, pcs);
    t.hp = t.maxHp;
    tokens.add(t);
    if (inCombat) {
        // joins the fight: default team, rolled initiative, slotted into the order
        t.team = PC.equals(t.kind) ? 0 : 1;
        t.init = rollD20() + t.initBonus;
        order.add(t);
        sortOrder();
    }
    placingLeft--;
    if (placingLeft <= 0 || PC.equals(t.kind)) {
        placing = null;
        setStatus("Placed " + t.label + "." + (inCombat ? " Joined combat with initiative " + t.init + "." : ""));
    } else {
        setStatus("Placed " + t.label + ". " + placingStatus());
    }
    if (moveMode) computeReach();
    persistSoon();
    refreshAll();
}

private void removeToken(Tok t) {
    endConcentration(t, null); // its concentration spells end, and so does everything else it cast on others
    for (Tok o : tokens) {
        for (CombatSpells.Effect e : new ArrayList<>(o.effects)) if (e.caster.equals(t.uid)) removeEffect(o, e);
    }
    zones.removeIf(z -> z.caster.equals(t.uid));
    tokens.remove(t);
    if (inCombat) {
        int idx = order.indexOf(t);
        order.remove(t);
        if (active == t) {
            setMoveMode(false);
            if (order.isEmpty()) active = null;
            else {
                active = order.get(Math.min(idx, order.size() - 1));
                moveLeft = active.speed;
                startTurnActions();
            }
        }
        if (order.isEmpty()) endCombat();
    }
    if (moveMode) computeReach();
    setStatus("Removed " + t.label + " from the map.");
    persistSoon();
    refreshAll();
}

// ===============================================================
// Combat flow
// ===============================================================
private int rollD20() {
    return rng.nextInt(20) + 1;
}

private void sortOrder() {
    order.sort((a, b) -> {
        if (a.init != b.init) return b.init - a.init;
        if (a.initBonus != b.initBonus) return b.initBonus - a.initBonus;
        return a.label.compareToIgnoreCase(b.label);
    });
}

private void showCombatSetup() {
    cancelModes();
    if (tokens.isEmpty()) {
        setStatus("Place at least one token before starting combat (+ Place Token).");
        return;
    }
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);

    // ---- team names ----
    body.add(sectionCaption("TEAMS"));
    JLabel teamHelp = muted("Up to 10 color-coded teams. Leave a name blank to show \"Team 1\", \"Team 2\" and so on.");
    body.add(teamHelp);
    body.add(Box.createRigidArea(new Dimension(0, 6)));
    JPanel teamGrid = new JPanel(new GridLayout(0, 2, 10, 6));
    teamGrid.setOpaque(false);
    teamGrid.setAlignmentX(Component.LEFT_ALIGNMENT);
    JTextField[] nameFields = new JTextField[TEAMS];
    for (int i = 0; i < TEAMS; i++) {
        JPanel r = new JPanel(new BorderLayout(6, 0));
        r.setOpaque(false);
        r.add(swatch(TEAM_COLORS[i], 18, TEAM_COLOR_NAMES[i]), BorderLayout.WEST);
        JTextField f = App.overlayField(teamNames[i], 12);
        f.setToolTipText(TEAM_COLOR_NAMES[i] + " team name (blank = Team " + (i + 1) + ")");
        nameFields[i] = f;
        r.add(f, BorderLayout.CENTER);
        teamGrid.add(r);
    }
    body.add(teamGrid);
    body.add(Box.createRigidArea(new Dimension(0, 14)));

    // ---- combatants ----
    body.add(sectionCaption("COMBATANTS & INITIATIVE (d20 + DEX modifier)"));
    JPanel rows = new JPanel(new GridBagLayout());
    rows.setOpaque(false);
    GridBagConstraints c = new GridBagConstraints();
    c.insets = new Insets(3, 4, 3, 4);
    c.anchor = GridBagConstraints.WEST;
    List<Tok> list = new ArrayList<>(tokens);
    Map<Tok, JComboBox<Integer>> teamCombos = new LinkedHashMap<>();
    Map<Tok, JSpinner> initSpins = new LinkedHashMap<>();
    List<Runnable> rerolls = new ArrayList<>();
    int y = 0;
    for (Tok t : list) {
        c.gridy = y++;
        c.gridx = 0;
        rows.add(new Tokens.Preview(t.style, t.label, 30, teamColor(t.team)), c);
        c.gridx = 1;
        JLabel nm = new JLabel(t.label);
        nm.setForeground(App.TEXT_LIGHT);
        nm.setFont(new Font("SansSerif", Font.BOLD, 13));
        nm.setPreferredSize(new Dimension(150, 22));
        App.clickable(nm, () -> showTokenDetail(nm, t));
        rows.add(nm, c);
        c.gridx = 2;
        JComboBox<Integer> tc = teamCombo(t.team >= 0 ? t.team : (PC.equals(t.kind) ? 0 : 1), nameFields);
        teamCombos.put(t, tc);
        rows.add(tc, c);
        c.gridx = 3;
        JLabel rollLbl = new JLabel();
        rollLbl.setForeground(App.TEXT_MUTED);
        rollLbl.setFont(new Font("SansSerif", Font.PLAIN, 12));
        rollLbl.setPreferredSize(new Dimension(92, 22));
        rows.add(rollLbl, c);
        c.gridx = 4;
        JSpinner sp = new JSpinner(new SpinnerNumberModel(0, -20, 60, 1));
        sp.setPreferredSize(new Dimension(60, 28));
        sp.setToolTipText("Initiative (type to overwrite the roll)");
        styleSpinner(sp);
        initSpins.put(t, sp);
        rows.add(sp, c);
        c.gridx = 5;
        JButton re = Tokens.smallButton("🎲", "Re-roll initiative for " + t.label);
        Runnable roll = () -> {
            // class features: Advantage (Feral Instinct), bonuses (Dread Ambusher), dice (Adventurer's Atlas)
            FeatureRuntime.RollMods im = FeatureRuntime.initiativeMods(t);
            FeatureRuntime.spendOnce(im);
            int d1 = rollD20(), d2 = rollD20();
            boolean adv = im.adv && !im.dis && !im.noAdv, dis = im.dis && !im.adv;
            int d = adv ? Math.max(d1, d2) : dis ? Math.min(d1, d2) : d1;
            int extra = im.flat + im.rollDice(rng);
            rollLbl.setText("d20 " + d + (adv ? " (adv)" : dis ? " (dis)" : "") + " " + (t.initBonus >= 0 ? "+ " : "− ") + Math.abs(t.initBonus)
                    + (extra != 0 ? (extra > 0 ? " + " : " − ") + Math.abs(extra) : ""));
            rollLbl.setToolTipText(im.why.isEmpty() ? null : String.join("; ", im.why));
            sp.setValue(d + t.initBonus + extra);
        };
        re.addActionListener(e -> roll.run());
        rerolls.add(roll);
        roll.run();
        rows.add(re, c);
    }
    JScrollPane sp = new JScrollPane(rows);
    App.applyDarkScrollBar(sp);
    sp.setBorder(new LineBorder(App.SHEET_BORDER, 1, true));
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setPreferredSize(new Dimension(Math.max(560, rows.getPreferredSize().width + 20), Math.min(300, rows.getPreferredSize().height + 8)));
    sp.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(sp);
    body.add(Box.createRigidArea(new Dimension(0, 12)));

    Runnable[] close = new Runnable[1];
    JPanel buttons = new JPanel(new BorderLayout());
    buttons.setOpaque(false);
    buttons.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton rerollAll = App.overlayButton("🎲 Re-roll All", false);
    rerollAll.addActionListener(e -> {
        for (Runnable r : rerolls) r.run();
    });
    JPanel rightB = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
    rightB.setOpaque(false);
    JButton cancel = App.overlayButton("Cancel", false);
    cancel.addActionListener(e -> close[0].run());
    JButton begin = App.overlayButton("⚔ Begin Combat", true);
    begin.addActionListener(e -> {
        for (int i = 0; i < TEAMS; i++) teamNames[i] = nameFields[i].getText().trim();
        for (Tok t : list) {
            if (!tokens.contains(t)) continue;
            Object sel = teamCombos.get(t).getSelectedItem();
            t.team = sel instanceof Integer ? (Integer) sel : -1;
            try {
                initSpins.get(t).commitEdit();
            } catch (java.text.ParseException ignored) {
                // keep the last valid value
            }
            t.init = (Integer) initSpins.get(t).getValue();
        }
        close[0].run();
        beginCombat();
    });
    rightB.add(cancel);
    rightB.add(begin);
    buttons.add(rerollAll, BorderLayout.WEST);
    buttons.add(rightB, BorderLayout.EAST);
    body.add(buttons);
    close[0] = App.showSheetOverlay(board, "Start Combat", body, begin);
}

private void beginCombat() {
    inCombat = true;
    order.clear();
    order.addAll(tokens);
    for (Tok t : tokens) {
        resetAmmo(t); // fresh encounter: ammunition and usable items copied from Equipment again
        if (PC.equals(t.kind) && t.source != null) t.items = CombatItems.fromEquipment(CharacterStorage.recList(t.source, "equipment"));
        t.dodging = false;
        t.reactionsUsed = 0;
        loadSlots(t); // spell slots and free casts copied from the sheet again
        loadFeatures(t); // class feature uses too
        t.featureTurn.clear();
        t.sustained = false;
        t.extraStrikes = 0;
        t.slotTurn = "";
        clearReady(t);
    }
    sortOrder();
    round = 1;
    // class features: Initiative triggers (Persistent Rage, Uncanny Metabolism...), pools that refill per combat, round 1
    queueOffers(FeatureRuntime.combatStart(order));
    queueOffers(FeatureRuntime.roundStart(1));
    active = null;
    for (Tok t : order) {
        if (!skipDefeated || !t.out()) {
            active = t;
            break;
        }
    }
    if (active == null && !order.isEmpty()) active = order.get(0);
    moveLeft = active != null ? active.speed : 0;
    startTurnActions();
    tab = TAB_TURN;
    setStatus(defaultStatus());
    persistNow();
    refreshAll();
}

private void endTurn() {
    if (animating) return; // finish the slide (and any opportunity attacks) first
    if (!inCombat || order.isEmpty()) return;
    setMoveMode(false);
    spellTargeting = null;
    if (active != null) queueOffers(FeatureRuntime.turnEnd(active)); // class features: end-of-turn triggers, effects ending
    int roundBefore = round;
    if (active != null) onTurnEnd(active); // "end of its turn" spell effects and repeat saves
    int n = order.size();
    int i = Math.max(0, order.indexOf(active));
    Tok next = active;
    for (int step = 0; step < n; step++) {
        i = (i + 1) % n;
        if (i == 0) round++;
        next = order.get(i);
        if (!skipDefeated || !next.out()) break;
    }
    if (round != roundBefore) queueOffers(FeatureRuntime.roundStart(round));
    active = next;
    moveLeft = active.speed;
    startTurnActions();
    setStatus(defaultStatus());
    persistSoon();
    refreshAll();
}

private void endCombat() {
    setMoveMode(false);
    inCombat = false;
    order.clear();
    active = null;
    round = 1;
    for (Tok t : tokens) {
        t.dodging = false;
        t.reactionsUsed = 0;
        clearReady(t);
        // grapples, hiding and Help end with the fight
        for (CombatSpells.Effect e : new ArrayList<>(t.effects)) if (CombatActions.isActionEffect(e.spell)) removeEffect(t, e);
    }
    queueOffers(FeatureRuntime.combatEnd());
    endShortSpellEffects(); // effects timed in rounds end with the fight; hour-long ones (Mage Armor, Longstrider...) stay
    setStatus("Combat ended. Back to placement: drag tokens freely, or Start Combat again. "
            + "Ammunition and spell slots used in the fight aren't removed from character sheets (mark used slots on the sheet's Spells tab).");
    persistNow();
    refreshAll();
}

private void setMoveMode(boolean on) {
    if (on && animating) return;
    if (on) targeting = null;
    moveMode = on && inCombat && active != null && moveLeft > 0 && !active.down() && CombatConditions.speedZeroBy(active.conditions).isEmpty() && !FeatureRuntime.speedZero(active);
    if (moveMode) {
        computeReach();
        setStatus(reach.isEmpty() ? active.label + " can't reach any open square from here."
                : "Click a highlighted square to move " + active.label + " (" + moveLeft + " ft. left). Right-click or Esc to stop.");
    } else {
        reach = new HashMap<>();
        reachCells = new boolean[0][0];
    }
    board.repaint();
}

// ===============================================================
// Movement (reachable squares)
// ===============================================================
private boolean passable(int cx, int cy) {
    if (cx < 0 || cy < 0 || cx >= model.width || cy >= model.height) return false;
    int f = model.floor[cy][cx];
    return f != 0 && f != 5; // no floor / pit
}

// True if the edge crossed when stepping from (cx, cy) by one orthogonal square blocks movement
private boolean edgeBlocks(int cx, int cy, int dx, int dy) {
    if (cx < 0 || cy < 0 || cx >= model.width || cy >= model.height) return true;
    int v;
    if (dx == 1) v = model.vEdges[cy][cx + 1];
    else if (dx == -1) v = model.vEdges[cy][cx];
    else if (dy == 1) v = model.hEdges[cy + 1][cx];
    else v = model.hEdges[cy][cx];
    return v == MapEditorPanel.WALL || v == MapEditorPanel.DOOR_CLOSED || v == MapEditorPanel.WINDOW;
}

private boolean enemyAt(Tok self, int cx, int cy) {
    for (Tok o : tokens) {
        if (o == self || o.down() || !o.covers(cx, cy)) continue;
        if (self.team < 0 || o.team != self.team) return true;
    }
    return false;
}

private boolean canStep(Tok t, int x, int y, int dx, int dy) {
    for (int oy = 0; oy < t.size; oy++) {
        for (int ox = 0; ox < t.size; ox++) {
            int cx = x + ox, cy = y + oy, nx = cx + dx, ny = cy + dy;
            if (!passable(nx, ny) || enemyAt(t, nx, ny)) return false;
            if (dx != 0 && dy != 0) {
                // no corner cutting: both L-shaped paths around the corner must be open
                if (edgeBlocks(cx, cy, dx, 0) || edgeBlocks(cx + dx, cy, 0, dy)
                        || edgeBlocks(cx, cy, 0, dy) || edgeBlocks(cx, cy + dy, dx, 0)) return false;
            } else if (edgeBlocks(cx, cy, dx, dy)) {
                return false;
            }
        }
    }
    return true;
}

private boolean difficultAt(int x, int y, int size) {
    for (int oy = 0; oy < size; oy++) {
        for (int ox = 0; ox < size; ox++) {
            if (model.floor[y + oy][x + ox] == 4) return true;
            if (zoneAt(x + ox, y + oy, true, false) != null) return true; // Entangle / Grease: Difficult Terrain
        }
    }
    return false;
}

private void computeReach() {
    reach = new HashMap<>();
    reachCells = new boolean[model.height][model.width];
    if (active == null) return;
    int w = model.width, h = model.height, size = active.size;
    int[] dist = new int[w * h];
    int[] diag = new int[w * h]; // tie-breaker: fewer diagonal steps, so equal-cost paths look straight
    reachPrev = new int[w * h];
    Arrays.fill(dist, Integer.MAX_VALUE);
    Arrays.fill(reachPrev, -1);
    int start = active.y * w + active.x;
    if (start < 0 || start >= dist.length) return;
    int drag = draggingExtra(active) ? 2 : 1; // dragging a grappled creature: each foot costs 1 extra foot
    dist[start] = 0;
    PriorityQueue<int[]> pq = new PriorityQueue<>((a, b) -> a[0] != b[0] ? a[0] - b[0] : a[2] - b[2]);
    pq.add(new int[]{0, start, 0});
    while (!pq.isEmpty()) {
        int[] cur = pq.poll();
        if (cur[0] > dist[cur[1]] || (cur[0] == dist[cur[1]] && cur[2] > diag[cur[1]])) continue;
        int x = cur[1] % w, y = cur[1] / w;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dy == 0) continue;
                int nx = x + dx, ny = y + dy;
                if (nx < 0 || ny < 0 || nx + size > w || ny + size > h) continue;
                if (!canStep(active, x, y, dx, dy)) continue;
                int nc = cur[0] + (difficultAt(nx, ny, size) ? 10 : 5) * drag;
                int nd = cur[2] + (dx != 0 && dy != 0 ? 1 : 0);
                int nk = ny * w + nx;
                if (nc > moveLeft || nc > dist[nk] || (nc == dist[nk] && nd >= diag[nk])) continue;
                dist[nk] = nc;
                diag[nk] = nd;
                reachPrev[nk] = cur[1];
                pq.add(new int[]{nc, nk, nd});
            }
        }
    }
    for (int k = 0; k < dist.length; k++) {
        if (k == start || dist[k] == Integer.MAX_VALUE) continue;
        int x = k % w, y = k / w;
        if (!fits(active, size, x, y, true)) continue; // can't end in another creature's space
        reach.put(k, dist[k]);
        for (int oy = 0; oy < size; oy++) for (int ox = 0; ox < size; ox++) reachCells[y + oy][x + ox] = true;
    }
}

// Cheapest reachable anchor whose footprint covers square (cx, cy), or null
private int[] reachAnchorFor(int cx, int cy, double fx, double fy) {
    if (active == null || reach.isEmpty()) return null;
    int w = model.width, size = active.size;
    int[] best = null;
    double bestScore = Double.MAX_VALUE;
    for (Map.Entry<Integer, Integer> en : reach.entrySet()) {
        int ax = en.getKey() % w, ay = en.getKey() / w;
        if (cx < ax || cy < ay || cx >= ax + size || cy >= ay + size) continue;
        double d = Math.hypot(ax + size / 2.0 - fx, ay + size / 2.0 - fy);
        double score = en.getValue() * 10 + d;
        if (score < bestScore) {
            bestScore = score;
            best = new int[]{ax, ay, en.getValue()};
        }
    }
    return best;
}

// Moves the active creature to a reachable anchor, sliding square by square along the path the movement
// search found. Before each step that leaves an enemy's reach (without Disengage), the slide pauses, that enemy's
// token shakes, and it may make an opportunity attack; then the movement carries on (or stops if the mover drops).
private void moveActiveTo(int ax, int ay, int cost) {
    Tok mover = active;
    Map<Tok, int[]> startPositions = positions();
    List<int[]> path = reachPath(ax, ay);
    moveLeft = Math.max(0, moveLeft - cost);
    // Track actual movement as the animation advances, so an interrupted path only counts the steps taken.
    int[] stepCosts = new int[path.size()], straightAt = new int[path.size()];
    int drag = draggingExtra(mover) ? 2 : 1;
    int run = 0, pdx = 9, pdy = 9;
    for (int s = 1; s < path.size(); s++) {
        int dx = path.get(s)[0] - path.get(s - 1)[0], dy = path.get(s)[1] - path.get(s - 1)[1];
        run = dx == pdx && dy == pdy ? run + 5 : 5;
        pdx = dx;
        pdy = dy;
        stepCosts[s] = (difficultAt(path.get(s)[0], path.get(s)[1], mover.size) ? 10 : 5) * drag;
        straightAt[s] = run;
    }
    mover.straightFt = 0;
    mover.turnActions.add("Move");
    // hide the range overlay while sliding
    moveMode = false;
    reach = new HashMap<>();
    reachCells = new boolean[0][0];
    animating = true;
    setStatus(mover.label + " moves " + cost + " ft.");
    refreshSide();
    animateStep(mover, path, 0, cost, stepCosts, straightAt, startPositions, new HashSet<>());
}

// Anchors from the active creature's square to (ax, ay), following the movement search's predecessors
private List<int[]> reachPath(int ax, int ay) {
    List<int[]> path = new ArrayList<>();
    int w = model.width;
    int start = active.y * w + active.x, k = ay * w + ax;
    int guard = w * model.height;
    while (k >= 0 && k != start && guard-- > 0) {
        path.add(0, new int[]{k % w, k / w});
        k = reachPrev != null && k < reachPrev.length ? reachPrev[k] : -1;
    }
    path.add(0, new int[]{active.x, active.y});
    if (path.size() == 1) path.add(new int[]{ax, ay}); // no recorded path: slide straight there
    return path;
}

private static int distanceAt(Tok a, int bx, int by, int bsize) {
    return distanceBetweenAt(a.x, a.y, a.size, bx, by, bsize);
}

static int distanceBetweenAt(int ax, int ay, int aSize, int bx, int by, int bSize) {
    return Math.max(gapCells(ax, aSize, bx, bSize), gapCells(ay, aSize, by, bSize)) * 5;
}

private Map<Tok, int[]> positions() {
    Map<Tok, int[]> out = new LinkedHashMap<>();
    for (Tok t : tokens) out.put(t, new int[]{t.x, t.y});
    return out;
}

private List<FeatureRuntime.Offer> proximityOffers(Map<Tok, int[]> before, Tok primaryMover) {
    List<FeatureRuntime.Offer> out = new ArrayList<>();
    List<Tok> creatures = new ArrayList<>(before.keySet());
    for (int i = 0; i < creatures.size(); i++) {
        Tok a = creatures.get(i);
        int[] ap = before.get(a);
        for (int j = i + 1; j < creatures.size(); j++) {
            Tok b = creatures.get(j);
            int[] bp = before.get(b);
            boolean aMoved = a.x != ap[0] || a.y != ap[1];
            boolean bMoved = b.x != bp[0] || b.y != bp[1];
            if (!aMoved && !bMoved) continue;
            int was = distanceBetweenAt(ap[0], ap[1], a.size, bp[0], bp[1], b.size);
            int now = distanceAt(a, b.x, b.y, b.size);
            if (was == now) continue;
            Tok actor = primaryMover == a || primaryMover == b ? primaryMover : aMoved ? a : b;
            Tok other = actor == a ? b : a;
            out.addAll(FeatureRuntime.proximityChanges(actor, other, was, now));
        }
    }
    return out;
}

private static boolean hasMelee(Tok t) {
    for (WeaponRules.Attack a : t.attacks) if (a.melee) return true;
    return false;
}

private void animateStep(Tok mover, List<int[]> path, int i, int cost, int[] stepCosts, int[] straightAt,
                         Map<Tok, int[]> startPositions, Set<Tok> asked) {
    if (i >= path.size() - 1 || mover.down() || !tokens.contains(mover)) {
        finishMove(mover, cost, i < path.size() - 1, i > 0, startPositions);
        return;
    }
    int[] from = path.get(i), to = path.get(i + 1);
    boolean freeStep = mover.freeMove > 0; // movement a class feature granted without provoking (Tactical Shift, Withdraw...)
    if (!disengaged && !freeStep) {
        // enemies whose reach this step leaves get one chance each (in initiative order)
        for (Tok e : order) {
            if (e == mover || asked.contains(e) || !e.hasReaction() || !hasMelee(e)) continue;
            if (CombatSpells.any(e.effects, x -> x.noOA)) continue; // Shocking Grasp: no opportunity attacks
            if (mover.team >= 0 && e.team == mover.team) continue;
            // opportunity attacks need a creature you can see (Darkness or being Blinded hides it)
            if (!canSee(e, mover) || e.conditions.stream().anyMatch("Blinded"::equalsIgnoreCase)) continue;
            int r = e.meleeReach();
            if (distanceAt(e, from[0], from[1], mover.size) <= r && distanceAt(e, to[0], to[1], mover.size) > r) {
                asked.add(e);
                Runnable resume = () -> {
                    e.alert = false;
                    board.repaint();
                    animateStep(mover, path, i, cost, stepCosts, straightAt, startPositions, asked); // re-check this step for the next enemy, then slide on
                };
                setStatus(mover.label + " is leaving " + e.label + "'s reach: opportunity attack?");
                afterDelay(220, () -> shake(e, () -> offerOpportunityAttack(mover, e, resume)));
                return;
            }
        }
    }
    slide(mover, from, to, () -> {
        boolean wasGreased = greaseUnder(mover) != null;
        Map<Tok, int[]> previous = positions();
        if (freeStep) mover.freeMove = Math.max(0, mover.freeMove - 5);
        mover.x = to[0];
        mover.y = to[1];
        mover.movedFt += stepCosts[i + 1];
        mover.straightFt = straightAt[i + 1];
        dragGrappled(mover, to[0] - from[0], to[1] - from[1]);
        CombatSpells.Zone g = greaseUnder(mover);
        if (g != null && !wasGreased && !asked.contains(mover)) {
            asked.add(mover); // one Grease save per move
            queueGreaseSave(mover, g, "enters the grease");
        }
        List<FeatureRuntime.Offer> offers = proximityOffers(previous, mover);
        Runnable next = () -> animateStep(mover, path, i + 1, cost, stepCosts, straightAt, startPositions, asked);
        if (offers.isEmpty()) next.run();
        else presentOffers(offers, next);
    });
}

private void finishMove(Tok mover, int cost, boolean interrupted, boolean moved, Map<Tok, int[]> startPositions) {
    animating = false;
    mover.drawX = Double.NaN;
    mover.drawY = Double.NaN;
    if (moved) queueOffers(FeatureRuntime.fireMove(mover, startPositions));
    if (interrupted && mover.down()) setStatus(mover.label + " drops to 0 HP; the movement stops.");
    else if (active == mover) {
        setMoveMode(moveLeft > 0 && !mover.down());
        if (!moveMode) setStatus(mover.label + " moved " + cost + " ft. No movement left this turn.");
        else setStatus(mover.label + " moved " + cost + " ft. " + moveLeft + " ft. left: click another square, or Esc to stop.");
    }
    persistSoon();
    refreshAll();
    flushPrompts(); // e.g. a Grease save from entering the slick area
}

private static final int SLIDE_MS = 130, FRAME_MS = 15;

// Slides a token's drawn position from one anchor to the next, then runs `then`
private void slide(Tok t, int[] from, int[] to, Runnable then) {
    long start = System.currentTimeMillis();
    javax.swing.Timer timer = new javax.swing.Timer(FRAME_MS, null);
    timer.addActionListener(e -> {
        double p = Math.min(1, (System.currentTimeMillis() - start) / (double) SLIDE_MS);
        double ease = p < 0.5 ? 2 * p * p : 1 - Math.pow(-2 * p + 2, 2) / 2; // ease in-out
        t.drawX = from[0] + (to[0] - from[0]) * ease;
        t.drawY = from[1] + (to[1] - from[1]) * ease;
        board.repaint();
        if (p >= 1) {
            timer.stop();
            then.run();
        }
    });
    t.drawX = from[0];
    t.drawY = from[1];
    timer.start();
}

// Shakes a token side to side with a red alert ring (it stays ringed until its choice is made)
private void shake(Tok t, Runnable then) {
    long start = System.currentTimeMillis();
    int duration = 520;
    t.alert = true;
    javax.swing.Timer timer = new javax.swing.Timer(FRAME_MS, null);
    timer.addActionListener(e -> {
        double p = Math.min(1, (System.currentTimeMillis() - start) / (double) duration);
        t.shakeDx = Math.sin(p * Math.PI * 2 * 5) * Math.min(9, board.scale * 0.16) * (1 - p);
        board.repaint();
        if (p >= 1) {
            timer.stop();
            t.shakeDx = 0;
            board.repaint();
            then.run();
        }
    });
    timer.start();
}

private static void afterDelay(int ms, Runnable r) {
    javax.swing.Timer t = new javax.swing.Timer(ms, e -> r.run());
    t.setRepeats(false);
    t.start();
}

// One enemy's opportunity attack: pick a melee attack (then roll) or let the mover go. Whatever happens,
// closing the prompt or the attack roll resumes the movement; there's no separate "done" step.
private void offerOpportunityAttack(Tok mover, Tok e, Runnable resume) {
    boolean[] handled = {false};
    Runnable once = () -> {
        if (handled[0]) return;
        handled[0] = true;
        resume.run();
    };
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    JPanel head = new JPanel(new BorderLayout(10, 0));
    head.setOpaque(false);
    head.setAlignmentX(Component.LEFT_ALIGNMENT);
    head.add(new Tokens.Preview(e.style, e.label, 48, teamColor(e.team)), BorderLayout.WEST);
    JLabel intro = new JLabel("<html><div style='width:340px'><b>" + App.escapeHtml(mover.label) + "</b> is leaving <b>"
            + App.escapeHtml(e.label) + "</b>'s reach (" + e.meleeReach() + " ft.). " + App.escapeHtml(e.label)
            + " can use its <span style='color:#9b6bdf'>Reaction</span> to make one melee attack first.</div></html>");
    intro.setForeground(App.TEXT_LIGHT);
    intro.setFont(new Font("SansSerif", Font.PLAIN, 13));
    App.clickable(intro, () -> App.showInfoOverlay(intro, "Opportunity Attack", "Reaction",
            "You can make an opportunity attack when a creature you can see leaves your reach using its action, Bonus Action, "
                    + "Reaction or movement. You use your Reaction to make one melee attack with a weapon or an Unarmed Strike against the provoking creature, "
                    + "just before it leaves your reach. Taking the Disengage action prevents this, and so does being moved without using movement "
                    + "(teleporting, being pushed, or dragging a token here).", null));
    head.add(intro, BorderLayout.CENTER);
    body.add(head);
    body.add(Box.createRigidArea(new Dimension(0, 12)));
    JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    btns.setOpaque(false);
    btns.setAlignmentX(Component.LEFT_ALIGNMENT);
    Runnable[] close = new Runnable[1];
    for (WeaponRules.Attack a : e.attacks) {
        if (!a.melee) continue;
        JButton b = economyButton(a.name + "  " + WeaponRules.signed(a.toHit), REACTION_COLOR, "Reaction: " + a.damageText() + " · " + a.reachText());
        b.addActionListener(ev -> {
            handled[0] = true; // the attack roll's closing resumes the movement instead
            close[0].run();
            e.reactionsUsed++;
            TargetCheck tc = new TargetCheck();
            tc.distance = distanceFt(e, mover);
            tc.notes.add("Opportunity attack (uses " + e.label + "'s Reaction).");
            int[] fx = CombatConditions.attackEffects(e.conditions, visibleConditions(mover), tc.distance, tc.notes);
            if (fx[0] == 1) tc.advantage = true;
            if (fx[1] == 1) tc.disadvantage = true;
            if (fx[2] == 1) tc.autoCrit = true;
            if (mover.dodging) {
                tc.disadvantage = true;
                tc.notes.add(mover.label + " is Dodging: Disadvantage.");
            }
            spellAttackEffects(e, mover, tc);
            if (a.heavyPenalty) tc.disadvantage = true;
            persistSoon();
            showAttackRoll(board, e, mover, a, tc, true, resume);
        });
        btns.add(b);
    }
    JButton skip = Tokens.smallButton("Don't attack", "Keep the Reaction and let " + mover.label + " go");
    skip.addActionListener(ev -> close[0].run());
    btns.add(skip);
    body.add(btns);
    close[0] = App.showSheetOverlay(board, "Opportunity Attack", body, null, once);
}

// ---------------- Dash / Disengage / Dodge ----------------
// Class features that let a character take an action as a Bonus Action (ClassFeatures "Always on" bonusActions):
// Cunning Action (Dash, Disengage, Hide), Patient Defense (Disengage), Step of the Wind (Dash). Returns the feature, or null.
private static String bonusActionFeature(Tok t, String action) {
    if (!PC.equals(t.kind) || t.source == null || action == null) return null;
    String via = ClassFeatures.bonusActions(t.source).get(action);
    return via != null ? via : FeatureRuntime.bonusActions(t).get(action); // + features in force (Eagle while raging)
}

// Uses the action, or (a feature like Cunning Action) the Bonus Action. Returns what was used, or null if neither is free.
private String spendForAction(Tok t, boolean bonusAllowed) {
    return spendForAction(t, bonusAllowed ? "Hide" : null);
}

private String spendForAction(Tok t, String action) {
    if (!actionUsed) {
        actionUsed = true;
        attackAction = false;
        return "action";
    }
    String via = bonusActionFeature(t, action);
    if (via != null && !bonusAttackUsed) {
        bonusAttackUsed = true;
        return "Bonus Action (" + via + ")";
    }
    return null;
}

private void doDash(Tok t) {
    String used = spendForAction(t, "Dash");
    if (used == null) return;
    t.turnActions.add("Dash");
    moveLeft += t.speed;
    setStatus(t.label + " Dashes (" + used + "): +" + t.speed + " ft., " + moveLeft + " ft. of movement left.");
    if (moveMode) computeReach();
    persistSoon();
    refreshAll();
}

private void doDisengage(Tok t) {
    String used = spendForAction(t, "Disengage");
    if (used == null) return;
    t.turnActions.add("Disengage");
    disengaged = true;
    setStatus(t.label + " Disengages (" + used + "): moving this turn won't provoke opportunity attacks.");
    persistSoon();
    refreshAll();
}

private void doDodge(Tok t) {
    if (spendForAction(t, false) == null) return;
    t.turnActions.add("Dodge");
    t.dodging = true;
    setStatus(t.label + " Dodges: attacks against it have Disadvantage until its next turn, and it has Advantage on DEX saves.");
    persistSoon();
    refreshAll();
}

// ===============================================================
// Attacks: range, line of sight, rolls
// ===============================================================
// A new turn: action, Bonus Action, movement extras and the active creature's Reaction / Dodge reset
private void startTurnActions() {
    attacksLeft = active != null ? Math.max(1, active.attacksPerAction) : 0;
    bonusAttackUsed = false;
    actionUsed = false;
    attackAction = false;
    disengaged = false;
    targeting = null;
    spellTargeting = null;
    if (active != null) {
        active.reactionsUsed = 0; // Reactions come back at the start of your turn
        active.extraStrikes = 0;     // Flurry of Blows / Martial Arts strikes don't carry over
        active.dodging = false;      // Dodge lasts until the start of your next turn
        if (!active.readyKind.isEmpty()) {
            note(active.label + "'s readied action (" + active.readyTrigger + ") lapses.");
            clearReady(active);      // a readied action lasts until the start of your next turn
        }
        queueOffers(FeatureRuntime.turnStart(active)); // class features: start-of-turn triggers and per-turn uses
        for (ClassFeatures.Active ra : FeatureRuntime.repicks(active)) { // a choice that can change at the start of each turn (Twinkling Constellations)
            Tok rt = active;
            prompts.add(() -> repickPrompt(rt, ra));
        }
        onTurnStart(active);         // spell effects: durations, start-of-turn damage, Heroism...
        startOfTurnDying(active);    // dying characters roll a death saving throw
    }
}

private static boolean hasOffHandAttack(Tok t) {
    for (WeaponRules.Attack a : t.attacks) if (a.offHand) return true;
    return false;
}

// Main attacks: the first one takes the action (Attack); the rest of the Attack action's attacks follow
private boolean canMainAttack() {
    return attacksLeft > 0 && (attackAction || !actionUsed);
}

// The Light-property extra attack needs an attack made this turn (with the Attack action) first
private boolean canBonusAttack(Tok t) {
    return hasOffHandAttack(t) && !bonusAttackUsed && attackAction && attacksLeft < Math.max(1, t.attacksPerAction);
}

static boolean isUnarmed(WeaponRules.Attack a) {
    return a.weapon == null && "Unarmed Strike".equals(a.name);
}

// Can `t` make this attack now: Attack action attacks, the Light extra attack, or a granted Unarmed Strike (Flurry of Blows)
private boolean canUseAttack(Tok t, WeaponRules.Attack a) {
    if (a.offHand) return canBonusAttack(t);
    return canMainAttack() || (t.extraStrikes > 0 && isUnarmed(a)) || t.extraAttacks > 0;
}

private static int gapCells(int a, int as, int b, int bs) {
    if (b > a + as - 1) return b - (a + as - 1);
    if (a > b + bs - 1) return a - (b + bs - 1);
    return 0;
}

// Grid distance between two creatures' nearest squares (2024: every square, diagonals too, is 5 ft.)
static int distanceFt(Tok a, Tok b) {
    return Math.max(gapCells(a.x, a.size, b.x, b.size), gapCells(a.y, a.size, b.y, b.size)) * 5;
}

// {blocked (1/0), cover (1 = half cover from a window / low wall)} along the line between the creatures' centers
private int[] lineOfSight(Tok a, Tok b) {
    return Lighting.sight(model, a.x + a.size / 2.0, a.y + a.size / 2.0, b.x + b.size / 2.0, b.y + b.size / 2.0);
}

// ===============================================================
// Light & vision (Lighting.java)
// ===============================================================
// The light a token carries: the brightest light item a character holds, or an NPC's torch; null for none
private static int[] carriedLight(Tok t) {
    if (OBJ.equals(t.kind)) return null;
    // Light (an object it carries) and Produce Flame shed Bright Light 20 ft. and Dim Light 20 ft. more, like a torch
    boolean spellLight = CombatSpells.has(t.effects, "Light") || CombatSpells.has(t.effects, "Produce Flame");
    if (NPC.equals(t.kind)) return t.carriesTorch || spellLight ? Lighting.TORCH_LIGHT : null;
    if (spellLight) return Lighting.TORCH_LIGHT;
    if (t.source == null) return null;
    WeaponRules.Hands h = WeaponRules.hands(combatRec(t));
    int[] best = null;
    for (String item : new String[]{h.main, h.off}) {
        int[] l = Lighting.heldLight(item);
        if (l != null && (best == null || l[0] + l[1] > best[0] + best[1])) best = l;
    }
    return best;
}

private static String carriedLightName(Tok t) {
    if (NPC.equals(t.kind)) return t.carriesTorch ? "Torch" : "";
    if (t.source == null) return "";
    WeaponRules.Hands h = WeaponRules.hands(combatRec(t));
    if (Lighting.heldLight(h.main) != null) return h.main;
    if (Lighting.heldLight(h.off) != null) return h.off;
    return "";
}

// Light level of every square right now: map light + mounted torches + carried lights
private int[][] lightLevels() {
    List<Lighting.Source> sources = Lighting.torchSources(model);
    for (Tok t : tokens) {
        int[] l = carriedLight(t);
        if (l != null) sources.add(new Lighting.Source(t.x, t.y, t.size, l[0], l[1]));
    }
    StringBuilder key = new StringBuilder().append(System.identityHashCode(model)).append('|').append(model.ambient);
    for (Lighting.Source s : sources) key.append('|').append(s.key());
    for (int[] row : model.hEdges) key.append(Arrays.hashCode(row));
    for (int[] row : model.vEdges) key.append(Arrays.hashCode(row));
    for (int[] row : model.light) key.append(Arrays.hashCode(row));
    String k = key.toString();
    if (lightCache == null || !k.equals(lightKey) || lightCache.length != model.height) {
        lightCache = Lighting.compute(model, sources);
        lightKey = k;
    }
    return lightCache;
}

static int darkvisionOf(Tok t) {
    if (t.source == null || OBJ.equals(t.kind)) return 0;
    if (PC.equals(t.kind)) { // a Wild Shape form sees at least as far as the character
        Map<String, Object> form = formOf(t);
        int dv = Math.max(SpeciesTraits.darkvision(t.source), form == null ? 0 : CustomAssets.intVal(form, "darkvision", 0));
        return Math.max(dv, FeatureRuntime.host == null ? 0 : FeatureRuntime.sense(t, FeatureSchema.V_DARKVISION)); // + lasting / conditional features (The Third Eye)
    }
    return CustomAssets.intVal(t.source, "darkvision", 0);
}

// Best light level `viewer` perceives anywhere in `target`'s footprint (Darkvision applied), ignoring walls
private int perceivedLevel(Tok viewer, Tok target) {
    int[][] lv = lightLevels();
    int dv = darkvisionOf(viewer), best = Lighting.DARK;
    for (int y = target.y; y < target.y + target.size && y < model.height; y++) {
        for (int x = target.x; x < target.x + target.size && x < model.width; x++) {
            int d = Lighting.gapFt(viewer.x, viewer.y, viewer.size, x, y);
            best = Math.min(best, Lighting.perceived(lv[y][x], d, dv));
        }
    }
    return best;
}

// Light level of the brightest square a token occupies (as the map is lit, not as anyone sees it)
private int levelAt(Tok t) {
    int[][] lv = lightLevels();
    int best = Lighting.DARK;
    for (int y = t.y; y < t.y + t.size && y < model.height; y++) {
        for (int x = t.x; x < t.x + t.size && x < model.width; x++) best = Math.min(best, lv[y][x]);
    }
    return best;
}

// Can `viewer` see `target`? Needs line of sight, and the target mustn't be in Darkness (to the viewer's eyes).
// Blinded / Invisible are handled by CombatConditions.
public boolean canSee(Tok viewer, Tok target) {
    if (OBJ.equals(viewer.kind)) return false;
    if (lineOfSight(viewer, target)[0] == 1) return false;
    // Blindsight / Truesight from class features: sees within range regardless of light and fog
    int sense = Math.max(FeatureRuntime.sense(viewer, FeatureSchema.V_BLINDSIGHT), FeatureRuntime.sense(viewer, FeatureSchema.V_TRUESIGHT));
    if (sense > 0 && distanceFt(viewer, target) <= sense) return true;
    if (fogBetween(viewer, target)) return false; // Fog Cloud: Heavily Obscured
    return perceivedLevel(viewer, target) < Lighting.DARK;
}

// ===============================================================
// Mounted torches (map objects that can be attacked)
// ===============================================================
private static final Map<String, Integer> TORCH_IMMUNITIES = new LinkedHashMap<>();
static {
    TORCH_IMMUNITIES.put("Poison", DamageRules.IMMUNE);
    TORCH_IMMUNITIES.put("Psychic", DamageRules.IMMUNE);
}

// A stand-in target for attacking a mounted torch (AC, HP and immunities from the map; never saved as a token)
private static Tok torchTarget(MapEditorPanel.Torch tr) {
    Tok t = new Tok();
    t.kind = OBJ;
    t.uid = "torch:" + tr.x + "," + tr.y;
    t.label = "Mounted Torch";
    t.sourceName = "Mounted Torch";
    t.x = tr.x;
    t.y = tr.y;
    t.size = 1;
    t.ac = tr.ac;
    t.hp = tr.hp;
    t.maxHp = tr.maxHp;
    t.reactionsPerRound = 0;
    t.sourceMods = new LinkedHashMap<>(TORCH_IMMUNITIES);
    t.fixture = tr;
    return t;
}

// Intact torches as attack targets
private List<Tok> torchTargets() {
    List<Tok> out = new ArrayList<>();
    for (MapEditorPanel.Torch tr : model.torches) if (tr.hp > 0) out.add(torchTarget(tr));
    return out;
}

// After damage to a torch stand-in: write its HP back to the map (at 0 it's destroyed and stops shedding light)
private void syncFixture(Tok t) {
    if (t.fixture == null) return;
    t.fixture.hp = Math.max(0, t.hp);
    if (asset != null) asset.put("grid", model.toJson());
    lightCache = null;
    board.repaint();
}

private void saveTorch(MapEditorPanel.Torch tr) {
    if (asset != null) asset.put("grid", model.toJson());
    lightCache = null;
    persistNow();
    refreshAll();
}

// Torch details: AC / HP / status, light or put it out, repair, and set its HP
private void showTorchDetail(Component anchor, MapEditorPanel.Torch tr) {
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    Runnable[] close = new Runnable[1];
    JLabel info = new JLabel("<html><div style='width:400px'>" + App.escapeHtml(Lighting.MOUNTED_TORCH_INFO)
            + (inCombat ? "<br><br>To attack it, choose an attack on the Current Turn tab and click the torch." : "") + "</div></html>");
    info.setForeground(App.TEXT_LIGHT);
    info.setFont(new Font("SansSerif", Font.PLAIN, 13));
    info.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(info);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JPanel tiles = new JPanel(new GridLayout(1, 3, 6, 0));
    tiles.setOpaque(false);
    tiles.setAlignmentX(Component.LEFT_ALIGNMENT);
    tiles.setMaximumSize(new Dimension(420, 52));
    tiles.add(statTile(String.valueOf(tr.ac), "AC", () -> App.showInfoOverlay(tiles, "Armor Class", "Mounted Torch",
            "An attack hits the torch if its roll equals or beats this. Set in the map editor's Light layer.", null)));
    tiles.add(statTile(tr.hp + " / " + tr.maxHp, "HIT POINTS", () -> App.showInfoOverlay(tiles, "Hit Points", "Mounted Torch",
            "Damage from attacks lowers this. At 0 the torch is destroyed and its light goes out. It is immune to Poison and Psychic damage.", null)));
    tiles.add(statTile(Lighting.torchStatus(tr), "STATUS", () -> App.showInfoOverlay(tiles, Lighting.torchStatus(tr), "Mounted Torch",
            tr.hp <= 0 ? "Destroyed: it sheds no light. Repair it below to restore it." : tr.lit
                    ? "Lit: Bright Light in a 20-foot radius and Dim Light for an additional 20 feet." : "Unlit: it sheds no light until lit again.", null)));
    body.add(tiles);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JLabel imm = muted("Immune to Poison and Psychic damage.");
    App.clickable(imm, () -> App.showInfoOverlay(imm, "Damage Immunity", "Mounted Torch", DamageRules.INFO, null));
    body.add(imm);
    body.add(Box.createRigidArea(new Dimension(0, 10)));

    JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    buttons.setOpaque(false);
    buttons.setAlignmentX(Component.LEFT_ALIGNMENT);
    if (tr.hp > 0) {
        JButton toggle = Tokens.smallButton(tr.lit ? "Put Out" : "Light It", tr.lit ? "Extinguish the torch" : "Light the torch");
        toggle.addActionListener(e -> {
            tr.lit = !tr.lit;
            close[0].run();
            saveTorch(tr);
            setStatus("The mounted torch is " + (tr.lit ? "lit." : "put out."));
        });
        buttons.add(toggle);
    }
    if (tr.hp < tr.maxHp) {
        JButton repair = Tokens.smallButton("Repair", "Restore it to full Hit Points" + (tr.hp <= 0 ? " (relit)" : ""));
        repair.addActionListener(e -> {
            if (tr.hp <= 0) tr.lit = true;
            tr.hp = tr.maxHp;
            close[0].run();
            saveTorch(tr);
            setStatus("The mounted torch is repaired.");
        });
        buttons.add(repair);
    }
    JSpinner hpSpin = new JSpinner(new SpinnerNumberModel(Math.max(0, tr.hp), 0, tr.maxHp, 1));
    hpSpin.setPreferredSize(new Dimension(64, 28));
    styleSpinner(hpSpin);
    JButton setHp = Tokens.smallButton("Set HP", "Set its current Hit Points");
    setHp.addActionListener(e -> {
        commit(hpSpin);
        tr.hp = (Integer) hpSpin.getValue();
        close[0].run();
        saveTorch(tr);
        setStatus(tr.hp <= 0 ? "The mounted torch is destroyed." : "Mounted torch: " + tr.hp + " / " + tr.maxHp + " HP.");
    });
    buttons.add(muted2("HP:"));
    buttons.add(hpSpin);
    buttons.add(setHp);
    body.add(buttons);
    close[0] = App.showSheetOverlay(anchor, "Mounted Torch (" + colName(tr.x) + (tr.y + 1) + ")", body, null);
}

static final class TargetCheck {
    boolean ok = true, disadvantage, advantage, ranged, autoCrit;
    int distance, cover;
    String reason = "";
    List<String> notes = new ArrayList<>();
    SpellCast cast; // a spell attack (its slot and action are already spent), or null for a weapon attack
}

private boolean enemyWithin5(Tok att) {
    for (Tok o : tokens) {
        if (o == att || o.down()) continue;
        if (att.team >= 0 && o.team == att.team) continue;
        if (distanceFt(att, o) <= 5) return true;
    }
    return false;
}

TargetCheck checkTarget(Tok att, Tok target, WeaponRules.Attack atk) {
    TargetCheck tc = new TargetCheck();
    tc.distance = distanceFt(att, target);
    boolean inReach = atk.melee && tc.distance <= atk.reach;
    boolean inRange = atk.rangeLong > 0 && tc.distance <= atk.rangeLong;
    if (!inReach && !inRange) {
        tc.ok = false;
        tc.reason = "Out of range (" + tc.distance + " ft.; " + atk.reachText() + ").";
        return tc;
    }
    int[] los = lineOfSight(att, target);
    if (los[0] == 1) {
        tc.ok = false;
        tc.reason = "No line of sight: a wall or closed door is in the way.";
        return tc;
    }
    tc.cover = los[1];
    if (tc.cover > 0) tc.notes.add("Half cover from a window or low wall: +2 AC.");
    tc.ranged = !inReach;
    if (tc.ranged) {
        if (atk.rangeNormal > 0 && tc.distance > atk.rangeNormal) {
            tc.disadvantage = true;
            tc.notes.add("Beyond normal range (" + atk.rangeNormal + " ft.): Disadvantage.");
        }
        boolean crossbowExpert = PC.equals(att.kind) && att.source != null && WeaponRules.featCount(att.source, "Crossbow Expert") > 0;
        if (enemyWithin5(att) && !crossbowExpert) {
            tc.disadvantage = true;
            tc.notes.add("An enemy is within 5 ft. of you: ranged attacks have Disadvantage.");
        }
        if (atk.melee && atk.weapon != null && atk.weapon.thrown()) tc.notes.add("Thrown: the weapon lands near the target.");
    }
    if (atk.heavyPenalty) {
        tc.disadvantage = true;
        tc.notes.add("Heavy weapon without 13 " + (atk.melee ? "Strength" : "Dexterity") + ": Disadvantage.");
    }
    // light: attacking what you can't see has Disadvantage; a target that can't see you is attacked with Advantage
    int targetLight = levelAt(target);
    if (perceivedLevel(att, target) >= Lighting.DARK) {
        tc.disadvantage = true;
        tc.notes.add(target.label + " is in Darkness and you can't see it: Disadvantage"
                + (darkvisionOf(att) > 0 ? " (beyond your " + darkvisionOf(att) + " ft. Darkvision)." : "."));
    } else if (targetLight == Lighting.DARK) {
        tc.notes.add("Darkvision: you see " + target.label + " in the Darkness as if it were Dim Light.");
    }
    if (!OBJ.equals(target.kind) && !canSee(target, att)) {
        tc.advantage = true;
        tc.notes.add(target.label + " can't see you in the Darkness: Advantage.");
    }
    int[] condFx = CombatConditions.attackEffects(att.conditions, visibleConditions(target), tc.distance, tc.notes);
    if (condFx[0] == 1) tc.advantage = true;
    if (condFx[1] == 1) tc.disadvantage = true;
    if (condFx[2] == 1) tc.autoCrit = true;
    if (target.dodging) {
        tc.disadvantage = true;
        tc.notes.add(target.label + " is Dodging: attacks against it have Disadvantage.");
    }
    spellAttackEffects(att, target, tc);
    // older saves: Reckless Attack stored on the effect
    for (CombatSpells.Effect e : att.effects) {
        if (e.feature && e.recklessAtk && "STR".equals(atk.ability)) {
            tc.advantage = true;
            tc.notes.add(e.spell + ": Advantage on this Strength attack.");
            break;
        }
    }
    // class features and their lasting effects (FeatureRuntime): Advantage / Disadvantage from the attacker's and the target's side
    if (!OBJ.equals(target.kind)) {
        FeatureRuntime.RollMods fm = FeatureRuntime.attackMods(att, target, atk, false, tc.ranged);
        if (fm.adv) tc.advantage = true;
        if (fm.dis) tc.disadvantage = true;
        for (String w : fm.why) if (w.contains("Advantage") || w.contains("Disadvantage")) tc.notes.add(w + ".");
    }
    int mask = target.damageMods().getOrDefault(DamageRules.normalizeType(atk.damageType), 0);
    if (mask != 0) tc.notes.add(target.label + " is " + DamageRules.levelName(mask).toLowerCase() + " to " + atk.damageType.toLowerCase() + " damage.");
    if (target.down()) {
        tc.advantage = true;
        tc.notes.add(target.label + " is down (0 HP): attacks have Advantage" + (tc.distance <= 5 ? ", and a hit from within 5 ft. is a Critical Hit." : "."));
        if (tc.distance <= 5) tc.autoCrit = true;
    }
    return tc;
}

static final int NPC_DEFAULT_AMMO = 20;

// Ammunition a token starts with: what the character carries in Equipment, or NPC_DEFAULT_AMMO for NPCs
// (NPC stat blocks don't list ammunition; adjust it in the token's details)
private static int startingAmmo(Tok t, String ammo) {
    if (!PC.equals(t.kind)) return NPC_DEFAULT_AMMO;
    int n = 0;
    if (t.source != null) {
        for (String e : CharacterStorage.recList(t.source, "equipment")) {
            AmmoItem a = WeaponData.findAmmo(e);
            if (a != null && a.name.equalsIgnoreCase(ammo)) n += App.itemCount(e);
        }
    }
    return n;
}

// Re-copies every ammunition count from the source (used when combat starts)
private void resetAmmo(Tok t) {
    t.ammo.clear();
    for (WeaponRules.Attack a : t.attacks) if (!a.ammo.isEmpty()) t.ammo.put(a.ammo, startingAmmo(t, a.ammo));
}

// Ammunition left for this token in the encounter (-1 = the attack doesn't use any)
private int ammoCount(Tok t, String ammo) {
    if (ammo == null || ammo.isEmpty()) return -1;
    return t.ammo.getOrDefault(ammo, 0);
}

// Uses (-1) or gives back (+1) ammunition in the encounter's count (the character sheet isn't changed)
private void changeAmmo(Tok t, String ammo, int delta) {
    t.ammo.put(ammo, Math.max(0, t.ammo.getOrDefault(ammo, 0) + delta));
}

static Map<String, Integer> intMap(Object o) {
    Map<String, Integer> out = new LinkedHashMap<>();
    if (o instanceof Map) {
        for (Map.Entry<?, ?> en : ((Map<?, ?>) o).entrySet()) {
            if (en.getValue() instanceof Number) out.put(String.valueOf(en.getKey()), ((Number) en.getValue()).intValue());
        }
    }
    return out;
}

private void showAttackPicker(Component anchor, Tok t) {
    if (t.attacks.isEmpty()) {
        setStatus(t.label + " has no attacks.");
        return;
    }
    JPanel list = new JPanel();
    list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
    list.setOpaque(false);
    Runnable[] close = new Runnable[1];
    for (WeaponRules.Attack a : t.attacks) {
        boolean usable = canUseAttack(t, a);
        int ammo = a.ammo.isEmpty() ? -1 : ammoCount(t, a.ammo);
        boolean ammoOk = ammo != 0 || a.melee; // thrown / melee weapons with ammo text still work in melee
        String why = !usable ? (a.offHand ? (bonusAttackUsed ? "Bonus Action already used this turn." : "Attack with a Light weapon first.") : actionUsed && !attackAction ? "Your action is already used this turn." : "No attacks left this turn.")
                : !ammoOk ? "No " + a.ammo.toLowerCase() + "s left in Equipment." : "";
        JButton b = App.overlayButton("", false);
        b.setHorizontalAlignment(SwingConstants.LEFT);
        b.setText("<html><b>" + App.escapeHtml(a.name) + "</b>  <span style='color:#d4af37'>" + WeaponRules.signed(a.toHit) + " to hit</span>"
                + (a.mastery.isEmpty() ? "" : "  <span style='color:#aaa5a0'>· Mastery: " + a.mastery + "</span>")
                + "<br><span style='color:#aaa5a0'>" + App.escapeHtml(a.damageText() + " · " + a.reachText()
                + (ammo >= 0 ? " · " + ammo + " " + a.ammo.toLowerCase() + (ammo == 1 ? "" : "s") : "")
                + (a.offHand ? " · Bonus Action" : "") + (isUnarmed(a) && t.extraStrikes > 0 && !canMainAttack() ? " · granted strike (" + t.extraStrikes + " left)" : "")) + "</span>"
                + (why.isEmpty() ? "" : "<br><span style='color:#dc3c3c'>" + App.escapeHtml(why) + "</span>") + "</html>");
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.setMaximumSize(new Dimension(520, 70));
        b.setEnabled(usable && ammoOk);
        b.addActionListener(e -> {
            close[0].run();
            startTargeting(a);
        });
        JPanel row = new JPanel(new BorderLayout(6, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(560, 72));
        row.add(b, BorderLayout.CENTER);
        JButton info = Tokens.smallButton("i", "Attack breakdown");
        info.addActionListener(e -> SheetWeapons.showAttackDetail(info, PC.equals(t.kind) ? t.source : null, a));
        row.add(info, BorderLayout.EAST);
        list.add(row);
        list.add(Box.createRigidArea(new Dimension(0, 5)));
    }
    if (PC.equals(t.kind) && t.source != null) {
        list.add(muted(handsText(t) + ". Attacks come from what " + t.label + " holds."));
        list.add(Box.createRigidArea(new Dimension(0, 4)));
        JButton swap = Tokens.smallButton("Draw / swap weapons", "Change what each hand holds for this encounter (Use Item)");
        swap.setAlignmentX(Component.LEFT_ALIGNMENT);
        swap.addActionListener(e -> {
            close[0].run();
            showUseItem(board, t); // the side-panel button that opened this may be gone by now
        });
        list.add(swap);
    }
    // spells riding on these attacks: marks on enemies, Divine Favor, a readied smite
    List<String> riders = new ArrayList<>();
    for (Map.Entry<CombatSpells.Effect, Tok> en : marksBy(t).entrySet()) {
        CombatSpells.Effect e = en.getKey();
        riders.add(e.spell + ": hits against " + en.getValue().label + " add " + e.markDice + "d" + FeatureRuntime.spellDie(t, e.spell, "", e.markSides) + " " + e.markType);
    }
    if (CombatSpells.has(t.effects, "Divine Favor")) riders.add("Divine Favor: weapon hits add 1d4 Radiant");
    if (readySmite != null && readySmite.caster == t) riders.add("⚡ " + readySmite.known.name + " readied for the next hit with " + smiteNeeds(readySmite.def));
    if (!riders.isEmpty()) {
        list.add(Box.createRigidArea(new Dimension(0, 8)));
        JLabel rl = new JLabel("<html><div style='width:520px'><span style='color:#b8d0ff'>✦ " + App.escapeHtml(String.join("<br>✦ ", riders)).replace("&lt;br&gt;", "<br>")
                + "</span></div></html>");
        rl.setFont(new Font("SansSerif", Font.PLAIN, 12));
        rl.setAlignmentX(Component.LEFT_ALIGNMENT);
        list.add(rl);
    }
    JScrollPane sp = new JScrollPane(list);
    App.applyDarkScrollBar(sp);
    sp.setBorder(null);
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setPreferredSize(new Dimension(580, Math.min(440, list.getPreferredSize().height + 10)));
    close[0] = App.showSheetOverlay(anchor, t.label + ": Attack", sp, null);
}

private void startTargeting(WeaponRules.Attack a) {
    if (animating) return;
    if (moveMode) setMoveMode(false);
    placing = null;
    targeting = a;
    int inRange = 0;
    for (Tok o : tokens) if (o != active && checkTarget(active, o, a).ok) inRange++;
    setStatus("Attack with " + a.name + " (" + a.reachText() + "): click a target. " + inRange
            + (inRange == 1 ? " creature is" : " creatures are") + " in range. Right-click or Esc to cancel.");
    refreshSide();
    board.repaint();
}

// Roll to hit (Advantage / Disadvantage, reroll, or replace the d20 with your own roll), then roll damage
// (doubled dice on a Critical Hit, reroll or replace the total) and apply it to the target
// `reaction`: an opportunity attack (the caller has spent the attacker's Reaction; no action or attack is used)
private void showAttackRoll(Component anchor, Tok att, Tok target, WeaponRules.Attack atk, TargetCheck tc, boolean reaction) {
    showAttackRoll(anchor, att, target, atk, tc, reaction, null);
}

// `afterClose` runs once the roll overlay closes (e.g. to resume a movement after an opportunity attack)
private void showAttackRoll(Component anchor, Tok att, Tok target, WeaponRules.Attack atk, TargetCheck tc, boolean reaction, Runnable afterClose) {
    final SpellCast cast = tc.cast;
    final boolean byFeature = featureAttack; // made as part of a class feature (Glorious Defense's attack): not an Opportunity Attack
    featureAttack = false;
    final boolean isObj = OBJ.equals(target.kind);
    // the attack is made: spend it (Undo gives it back). A spell attack's slot and action were spent when it was cast.
    final boolean usedBonus = cast == null && !reaction && atk.offHand;
    // a granted Unarmed Strike (Flurry of Blows, Martial Arts) once the Attack action's attacks are spent
    final boolean usedStrike = cast == null && !reaction && !usedBonus && isUnarmed(atk) && !canMainAttack() && att.extraStrikes > 0;
    // an attack a feature granted this turn (War Priest, Battle Magic, Flurry-style grants of weapon attacks)
    final boolean usedExtra = cast == null && !reaction && !usedBonus && !usedStrike && !canMainAttack() && att.extraAttacks > 0;
    final boolean startedAttackAction = cast == null && !reaction && !usedBonus && !usedStrike && !usedExtra && !attackAction;
    if (!OBJ.equals(target.kind) && (att.team < 0 || target.team != att.team)) {
        att.sustained = true; // attacking an enemy extends Rage (older saves)
        FeatureRuntime.count(att, FeatureSchema.V_ATTACKED); // Event Since Your Last Turn: Attacked an Enemy
    }
    if (cast == null) {
        if (usedBonus) bonusAttackUsed = true;
        else if (usedStrike) att.extraStrikes--;
        else if (usedExtra) att.extraAttacks--;
        else if (!reaction) {
            attacksLeft = Math.max(0, attacksLeft - 1);
            if (startedAttackAction) {
                actionUsed = true;   // taking the Attack action
                attackAction = true;
                att.turnActions.add("Attack");
            }
        }
    }
    final boolean weaponAttack = cast == null || cast.weaponAtk != null; // True Strike is a weapon attack too
    final boolean usedAmmo = weaponAttack && tc.ranged && !atk.ammo.isEmpty() && ammoCount(att, atk.ammo) > 0;
    if (usedAmmo) changeAmmo(att, atk.ammo, -1);
    Map<String, Integer> targetMods = target.damageMods();
    persistSoon();
    refreshSide();

    // Spellfire Flare ignores Half and Three-Quarters Cover
    final boolean ignoresCover = cast != null && cast.def.ignoreCover;
    final int coverBonus = tc.cover > 0 && !ignoresCover ? 2 : 0;
    int[] mode = {tc.advantage && !tc.disadvantage ? 1 : tc.disadvantage && !tc.advantage ? 2 : 0};
    int[][] d20 = {new int[0]};
    boolean[] replaced = {false}, applied = {false}, dmgReplaced = {false}, undone = {false}, smited = {false};
    int[] natural = {0};
    // Bless / Bane / Blade Ward...: dice added to / subtracted from the attack roll (rolled with the d20)
    final List<Object[]> rollDice = attackRollDice(att, target);
    int[] dieRolls = new int[rollDice.size()];
    // Sanctuary: the attacker makes a WIS save first; on a failure the attack is lost (Undo to pick another target)
    final CombatSpells.Effect sanct = isObj ? null : CombatSpells.find(target.effects, "Sanctuary");
    boolean[] sanctFail = {false};
    int[] sanctTotal = {0};
    if (sanct != null) {
        sanctTotal[0] = rollD20() + saveBonusOf(att, "WIS");
        sanctFail[0] = sanctTotal[0] < sanct.dc;
    }

    // damage: the attack's own dice plus extra dice (Hex, Hunter's Mark, Divine Favor, smites), each with its own type
    List<DmgPart> parts = new ArrayList<>();
    DmgPart main = new DmgPart(atk.name, atk.damageType, atk.diceCount, atk.diceSides, atk.damageBonus);
    main.gwf = atk.greatWeaponFighting;
    parts.add(main);
    if (cast != null && "Sorcerous Burst".equals(cast.def.name)) main.explodeMax = Math.max(0, cast.mod);
    if (!isObj) { // marks: Hex, Hunter's Mark, homebrew (only the caster's own hits)
        for (CombatSpells.Effect e : target.effects) {
            if (e.caster.equals(att.uid) && e.markDice > 0) parts.add(new DmgPart(e.spell, e.markType, e.markDice, FeatureRuntime.spellDie(att, e.spell, "", e.markSides), 0));
        }
    }
    if (atk.weapon != null && CombatSpells.has(att.effects, "Divine Favor")) parts.add(new DmgPart("Divine Favor", "Radiant", 1, 4, 0));
    // older saves: Rage's bonus stored on the effect itself
    if (cast == null && "STR".equals(atk.ability)) {
        Set<String> seenFx = new HashSet<>();
        for (CombatSpells.Effect e : att.effects) {
            if (e.feature && e.meleeDmg != 0 && seenFx.add(e.spell)) parts.add(new DmgPart(e.spell, atk.damageType, 0, 0, e.meleeDmg));
        }
    }
    // the feature runtime's view of this attack: one event that moves through the roll's moments (before the d20,
    // after it, once it hits or misses, the damage roll); features read it and write what they change into it
    final FeatureRuntime.Event fev = FeatureRuntime.attackEvent(att, target, atk, cast != null, tc.ranged);
    fev.opportunity = reaction && cast == null && !byFeature;
    fev.spellSource = cast != null && cast.source != null ? cast.source : "";
    fev.cantrip = cast != null && cast.spell.level == 0;
    fev.spellLevel = cast != null ? cast.slot : 0;
    if (cast != null) fev.spellName = cast.def.name;
    final FeatureRuntime.RollMods fm = isObj ? new FeatureRuntime.RollMods()
            : cast != null ? FeatureRuntime.spellAttackMods(att, target, atk, fev.spellSource, tc.ranged) : FeatureRuntime.attackMods(att, target, atk, false, tc.ranged);
    final int[] featHit = {fm.flat + fm.rollDice(rng)}; // feature bonuses to the attack roll (rolled with the d20)
    if (!isObj) FeatureRuntime.spendOnce(fm); // "next roll only" changes (Sundering Blow) are used up by this attack
    // always-on damage bonuses from class features and their effects (Rage, Potent Spellcasting...)
    if (!isObj) {
        List<String> bw = new ArrayList<>();
        int fb = FeatureRuntime.damageBonus(att, target, atk, cast != null, fev.cantrip, fev.spellName, fev.spellSource, atk.damageType, bw);
        if (fb != 0) parts.add(new DmgPart(String.join(", ", bw), atk.damageType, 0, 0, fb));
    }
    // triggered features: offered or applied as the roll goes (see buildSpellRow); `wanted` = riders ticked for the hit
    final Map<FeatureRuntime.Offer, Boolean> wanted = new LinkedHashMap<>();
    final List<FeatureRuntime.Offer>[] riderList = new List[]{null};
    final boolean[] riderHit = {false};
    final Set<String> usedHere = new HashSet<>();
    final List<FeatureRuntime.Offer> startOffers = new ArrayList<>();
    if (!isObj) {
        fev.timing = FeatureRuntime.T_START;
        fev.adv = tc.advantage && !tc.disadvantage;
        fev.dis = tc.disadvantage && !tc.advantage;
        for (FeatureRuntime.Offer o : FeatureRuntime.offersFor(fev)) {
            if (o.auto) FeatureRuntime.apply(o);
            else startOffers.add(o);
        }
        if (fev.advAdded) tc.advantage = true;
        if (fev.disAdded) tc.disadvantage = true;
        if (fev.cancelDis) tc.disadvantage = false;
    }
    boolean advNow = tc.advantage && !fm.noAdv && !fev.cancelAdv;
    if (fm.noAdv && tc.advantage) tc.notes.add("Advantage is cancelled (" + String.join(", ", fm.why) + ").");
    mode[0] = advNow && !tc.disadvantage ? 1 : tc.disadvantage && !advNow ? 2 : 0;
    final int extraAdded[] = {0}; // fev.extra entries already turned into damage parts
    // Bardic Inspiration (or another held die): added after a miss, used up
    final int[] inspBonus = {0};
    final CombatSpells.Effect[] inspUsed = {null};
    if (cast != null && "True Strike".equals(cast.def.name) && cast.scale > 0) parts.add(new DmgPart("True Strike", "Radiant", cast.scale, 6, 0));
    List<Runnable> riders = new ArrayList<>(); // smite effects applied when the hit lands
    Runnable[] smiteRefund = {null};
    boolean[] rolledDmg = {false};

    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    Runnable[] close = new Runnable[1];
    Runnable[] render = new Runnable[1];

    JLabel head = new JLabel("<html><div style='width:430px'><b>" + App.escapeHtml(att.label) + "</b> " + (cast != null ? "casts" : "attacks")
            + " <b>" + App.escapeHtml(cast != null ? atk.name : target.label) + "</b> " + (cast != null ? "at <b>" + App.escapeHtml(target.label) + "</b>"
            + (cast.slot > 1 ? " (level " + cast.slot + " slot)" : "") : "with <b>" + App.escapeHtml(atk.name) + "</b>") + "</div></html>");
    head.setForeground(App.TEXT_LIGHT);
    head.setFont(new Font("SansSerif", Font.PLAIN, 14));
    head.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(head);
    body.add(Box.createRigidArea(new Dimension(0, 8)));

    JPanel facts = new JPanel(new GridLayout(1, 3, 6, 0));
    facts.setOpaque(false);
    facts.setAlignmentX(Component.LEFT_ALIGNMENT);
    facts.setMaximumSize(new Dimension(460, 52));
    facts.add(statTile(tc.distance + " ft.", tc.ranged ? "RANGED" : "MELEE", () -> App.showInfoOverlay(facts, "Distance", atk.name,
            "Measured square to square (every square, diagonals too, is 5 ft.). " + atk.reachText() + ".",
            Arrays.asList(App.row("Distance", tc.distance + " ft."), App.row("Attack type", tc.ranged ? "Ranged" : "Melee")))));
    JPanel acTile = statTile(String.valueOf(target.ac + coverBonus), "TARGET AC", () -> App.showInfoOverlay(facts, "Armor Class", target.label,
            "The attack hits if the d20 + attack bonus equals or beats this. A natural 20 always hits (Critical Hit) and a natural 1 always misses.",
            Arrays.asList(App.row("AC", String.valueOf(target.ac)), App.row("Cover", coverBonus > 0 ? "+2 (half cover)" : tc.cover > 0 ? "ignored (" + atk.name + ")" : "none"),
                    App.row("Spells", target.ac != target.baseAc ? signedInt(target.ac - target.baseAc) + " (" + spellAcText(target) + ")" : "none"))));
    facts.add(acTile);
    facts.add(statTile(WeaponRules.signed(atk.toHit), "TO HIT", () -> {
        if (cast != null) App.showSpellOverlay(facts, cast.spell, cast.def.name, cast.source, false);
        else SheetWeapons.showAttackDetail(facts, PC.equals(att.kind) ? att.source : null, atk);
    }));
    body.add(facts);
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    for (String n : tc.notes) {
        if (ignoresCover && n.startsWith("Half cover")) n = "Half cover is ignored: " + atk.name + " ignores Half and Three-Quarters Cover.";
        body.add(muted(n));
    }
    for (Object[] rd : rollDice) {
        int die = (Integer) rd[0];
        body.add(muted(rd[1] + ": " + (die > 0 ? "+" : "−") + "1d" + Math.abs(die) + " to this attack roll."));
    }
    for (DmgPart p : parts) if (p != main) body.add(muted(p.label + ": +" + p.count + "d" + p.sides + " " + p.type + " on a hit."));
    // a readied smite fires on Done when the attack hits
    final boolean readyFits = readySmite != null && readySmite.caster == att && weaponAttack && !reaction && att == active && smiteFits(readySmite.def, atk) && !isObj;
    if (readyFits) {
        JLabel rl = new JLabel("<html><div style='width:430px'><span style='color:#e08a2e'>⚡ " + App.escapeHtml(readySmite.known.name)
                + " is readied:</span> it's cast when you press Done on a hit.</div></html>");
        rl.setFont(new Font("SansSerif", Font.PLAIN, 12));
        rl.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(rl);
    }

    // Sanctuary save
    JPanel sanctRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
    sanctRow.setOpaque(false);
    sanctRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    JLabel sanctLbl = new JLabel();
    sanctLbl.setFont(new Font("SansSerif", Font.BOLD, 12));
    JButton sanctFlip = Tokens.smallButton("Flip", "Swap the Sanctuary save result (e.g. you rolled it at the table)");
    sanctFlip.addActionListener(e -> {
        sanctFail[0] = !sanctFail[0];
        render[0].run();
    });
    if (sanct != null) {
        sanctRow.add(sanctLbl);
        sanctRow.add(sanctFlip);
        body.add(sanctRow);
    }

    // ---- roll mode ----
    JPanel modeRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    modeRow.setOpaque(false);
    modeRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    String[] modeNames = {"Normal", "Advantage", "Disadvantage"};
    JButton[] modeButtons = new JButton[3];
    Runnable rollMods = () -> {
        for (int i = 0; i < rollDice.size(); i++) dieRolls[i] = rng.nextInt(Math.abs((Integer) rollDice.get(i)[0])) + 1;
        featHit[0] = fm.flat + fm.rollDice(rng);
        if (fm.min > 0) natural[0] = Math.max(natural[0], fm.min); // a lowest d20 from a feature (Trance of Order)
    };
    for (int i = 0; i < 3; i++) {
        final int m = i;
        modeButtons[i] = Tokens.smallButton(modeNames[i], i == 0 ? "Roll one d20" : i == 1 ? "Roll two d20s, keep the higher" : "Roll two d20s, keep the lower");
        modeButtons[i].addActionListener(e -> {
            mode[0] = m;
            rollD20s(d20, natural, mode[0]);
            rollMods.run();
            replaced[0] = false;
            render[0].run();
        });
        modeRow.add(modeButtons[i]);
    }
    body.add(modeRow);

    // ---- attack roll ----
    JLabel rollLbl = new JLabel();
    rollLbl.setFont(new Font("SansSerif", Font.BOLD, 16));
    rollLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
    rollLbl.setBorder(new EmptyBorder(6, 0, 4, 0));
    body.add(rollLbl);
    JPanel rollRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    rollRow.setOpaque(false);
    rollRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton reroll = Tokens.smallButton("🎲 Reroll", "Roll the attack again (e.g. Lucky, or a feature that grants a reroll)");
    reroll.addActionListener(e -> {
        rollD20s(d20, natural, mode[0]);
        rollMods.run();
        replaced[0] = false;
        render[0].run();
    });
    JSpinner own = new JSpinner(new SpinnerNumberModel(10, 1, 20, 1));
    own.setPreferredSize(new Dimension(58, 28));
    own.setToolTipText("Your own d20 result");
    styleSpinner(own);
    JButton useOwn = Tokens.smallButton("Use this d20", "Replace the rolled d20 with the value you rolled at the table");
    useOwn.addActionListener(e -> {
        commit(own);
        natural[0] = (Integer) own.getValue();
        d20[0] = new int[]{natural[0]};
        replaced[0] = true;
        render[0].run();
    });
    rollRow.add(reroll);
    rollRow.add(muted2("or set d20:"));
    rollRow.add(own);
    rollRow.add(useOwn);
    body.add(rollRow);

    // ---- reactions / smites that depend on the roll ----
    JPanel spellRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    spellRow.setOpaque(false);
    spellRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(spellRow);
    body.add(Box.createRigidArea(new Dimension(0, 6)));

    // ---- damage ----
    JLabel dmgCap = sectionCaption("DAMAGE");
    body.add(dmgCap);
    JLabel dmgLbl = new JLabel(" ");
    dmgLbl.setFont(new Font("SansSerif", Font.BOLD, 15));
    dmgLbl.setForeground(App.TEXT_LIGHT);
    dmgLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(dmgLbl);
    JPanel dmgRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    dmgRow.setOpaque(false);
    dmgRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton rollDmg = App.overlayButton("🎲 Roll Damage", true);
    JSpinner ownDmg = new JSpinner(new SpinnerNumberModel(0, 0, 999, 1));
    ownDmg.setPreferredSize(new Dimension(64, 28));
    ownDmg.setToolTipText("Your own damage total for " + atk.name + (parts.size() > 1 ? " (extra dice are still rolled)" : ""));
    styleSpinner(ownDmg);
    JButton useOwnDmg = Tokens.smallButton("Use total", "Replace the damage with the total you rolled at the table");
    JButton apply = App.overlayButton("Apply Damage", true);
    dmgRow.add(rollDmg);
    dmgRow.add(muted2("or set:"));
    dmgRow.add(ownDmg);
    dmgRow.add(useOwnDmg);
    body.add(dmgRow);
    JButton graze = App.overlayButton("Apply Graze", false);
    graze.setToolTipText("Graze mastery: on a miss, deal damage equal to the ability modifier used for the attack");
    JLabel autoNote = muted2("Damage is applied to " + target.label + " when you press Done (rolled for you if you haven't).");
    autoNote.setAlignmentX(Component.LEFT_ALIGNMENT);
    autoNote.setBorder(new EmptyBorder(4, 0, 0, 0));
    body.add(autoNote); // apply / graze stay as hidden helpers that Done triggers

    JLabel masteryLbl = new JLabel();
    masteryLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
    masteryLbl.setFont(new Font("SansSerif", Font.PLAIN, 12));
    masteryLbl.setForeground(App.TEXT_LIGHT);
    masteryLbl.setBorder(new EmptyBorder(8, 0, 0, 0));
    body.add(masteryLbl);

    java.util.function.IntSupplier effAC = () -> target.ac + coverBonus + fev.acBonus;
    java.util.function.IntSupplier rollTotal = () -> {
        int s = natural[0] + atk.toHit + inspBonus[0] + featHit[0] + fev.bonus;
        for (int i = 0; i < rollDice.size(); i++) s += (Integer) rollDice.get(i)[0] > 0 ? dieRolls[i] : -dieRolls[i];
        return s;
    };
    // Critical Hit range: 20, or lower from a class feature's "Critical Hit on" part (Champion's Improved Critical)
    int critMin = Math.min(fm.critMin, PC.equals(att.kind) && att.source != null ? ClassFeatures.critRange(att.source) : 20);
    java.util.function.BooleanSupplier isHit = () -> !sanctFail[0] && !fev.negate
            && (fev.forceHit || natural[0] >= critMin || (natural[0] != 1 && rollTotal.getAsInt() >= effAC.getAsInt()));
    java.util.function.BooleanSupplier isCrit = () -> isHit.getAsBoolean() && (natural[0] >= critMin || tc.autoCrit);

    rollDmg.addActionListener(e -> {
        boolean crit = isCrit.getAsBoolean();
        for (DmgPart p : parts) {
            if (p == main && dmgReplaced[0]) continue;
            p.roll(rng, crit);
        }
        rolledDmg[0] = true;
        render[0].run();
    });
    useOwnDmg.addActionListener(e -> {
        commit(ownDmg);
        if (!rolledDmg[0]) {
            boolean crit = isCrit.getAsBoolean();
            for (DmgPart p : parts) if (p != main) p.roll(rng, crit);
            rolledDmg[0] = true;
        }
        main.rolled = new int[0];
        main.total = (Integer) ownDmg.getValue();
        dmgReplaced[0] = true;
        render[0].run();
    });
    apply.addActionListener(e -> {
        if (!rolledDmg[0] || applied[0]) return;
        int taken = 0;
        List<String> bits = new ArrayList<>();
        for (DmgPart p : parts) {
            int t = DamageRules.apply(Math.max(0, p.total), p.type, targetMods);
            taken += t;
            String why = DamageRules.explain(Math.max(0, p.total), p.type, targetMods);
            bits.add(t + (p.type.isEmpty() ? "" : " " + p.type.toLowerCase()) + (why.isEmpty() ? "" : " [" + why + "]"));
        }
        // features that cut the hit's damage (Uncanny Dodge halves it, Deflect Attacks / Parry reduce it)
        if (fev.halve && taken > 0) {
            bits.add("halved");
            taken /= 2;
        }
        if (fev.reduce > 0 && taken > 0) {
            bits.add("−" + Math.min(taken, fev.reduce) + " reduced");
            taken = Math.max(0, taken - fev.reduce);
        }
        pendingDamageTypes = new ArrayList<>();
        for (DmgPart p : parts) if (!p.type.isEmpty() && !pendingDamageTypes.contains(p.type)) pendingDamageTypes.add(p.type);
        critDamage = isCrit.getAsBoolean(); // a Critical Hit on a dying character is two death save failures
        int lost = dealDamage(target, taken, att, atk.melee && !tc.ranged);
        pendingDamageTypes = new ArrayList<>();
        critDamage = false;
        applied[0] = true;
        setStatus(att.label + " hits " + target.label + " for " + String.join(" + ", bits) + " damage"
                + (lost < taken ? " (" + (taken - lost) + " absorbed by Temporary Hit Points)" : "")
                + (target.down() ? (isObj ? ". The torch is destroyed and its light goes out!" : ". " + target.label + " is down!")
                        : " (" + target.hp + " / " + target.maxHp + " HP)."));
        syncFixture(target);
        persistSoon();
        refreshAll();
        render[0].run();
    });
    graze.addActionListener(e -> {
        if (applied[0]) return;
        int g = DamageRules.apply(Math.max(0, atk.abilityMod), atk.damageType, targetMods);
        dealDamage(target, g, att, false); // a Graze is a miss: no "hit with a melee attack" triggers
        applied[0] = true;
        setStatus("Graze: " + target.label + " takes " + g + " " + atk.damageType.toLowerCase() + " damage on the miss.");
        syncFixture(target);
        persistSoon();
        refreshAll();
        render[0].run();
    });

    // ---- footer ----
    body.add(Box.createRigidArea(new Dimension(0, 12)));
    JPanel foot = new JPanel(new BorderLayout());
    foot.setOpaque(false);
    foot.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton undo = App.overlayButton(cast != null ? "Undo Spell" : "Undo Attack", false);
    undo.setToolTipText(cast != null ? "Take the spell back: no damage, and its slot and action are refunded"
            : "Take the attack back: no damage, and the attack" + (usedAmmo ? " and the " + atk.ammo.toLowerCase() : "") + " are refunded");
    undo.addActionListener(e -> {
        if (applied[0]) return;
        undone[0] = true;
        if (cast != null) {
            if (cast.refund != null) cast.refund.run();
        } else if (reaction && !byFeature) att.reactionsUsed = Math.max(0, att.reactionsUsed - 1);
        else if (reaction) { /* a feature's attack: nothing was spent for it */ }
        else if (usedBonus) bonusAttackUsed = false;
        else if (usedStrike) att.extraStrikes++;
        else if (usedExtra) att.extraAttacks++;
        else {
            attacksLeft++;
            if (startedAttackAction) {
                actionUsed = false;
                attackAction = false;
                att.turnActions.remove("Attack");
            }
        }
        if (usedAmmo) changeAmmo(att, atk.ammo, 1);
        if (smiteRefund[0] != null) smiteRefund[0].run();
        if (inspUsed[0] != null) addEffect(att, inspUsed[0]); // the inspiration die comes back
        close[0].run();
        setStatus(cast != null ? atk.name + " undone." : "Attack undone.");
        persistSoon();
        refreshAll();
    });
    // smites: the attacker's Bonus Action spells that ride on a weapon hit (from a button, or readied from the picker)
    java.util.function.Consumer<SpellCast> applySmite = sc -> {
        if (smited[0]) return;
        smited[0] = true;
        smiteRefund[0] = spendSpell(att, sc.known, sc.pick);
        if (readySmite == sc) readySmite = null;
        DmgPart extra = smitePart(sc.def, sc.scale, target);
        if (extra != null) {
            parts.add(extra);
            if (rolledDmg[0]) extra.roll(rng, isCrit.getAsBoolean());
        }
        riders.add(() -> smiteRider(att, target, sc));
        setStatus(att.label + " casts " + sc.known.name + sc.levelText() + (sc.pick.free ? " without a slot" : "") + ".");
        persistSoon();
        refreshSide();
    };
    // the runtime's event follows the roll as it stands
    Runnable syncEv = () -> {
        fev.natural = natural[0];
        fev.total = rollTotal.getAsInt() - fev.bonus;
        fev.dc = effAC.getAsInt();
        fev.adv = mode[0] == 1;
        fev.dis = mode[0] == 2;
        fev.success = isHit.getAsBoolean();
        fev.crit = isCrit.getAsBoolean();
        fev.hasOutcome = true;
    };
    // ticked riders (Sneak Attack, maneuvers, Stunning Strike, Uncanny Dodge...) are used; their extra dice join the damage
    Runnable useRiders = () -> {
        syncEv.run();
        fev.timing = FeatureRuntime.T_AFTER;
        FeatureRuntime.settle(fev); // effects that waited for the result (Brutal Strike's damage on a hit) happen first
        for (Map.Entry<FeatureRuntime.Offer, Boolean> en : new ArrayList<>(wanted.entrySet())) {
            FeatureRuntime.Offer o = en.getKey();
            if (!en.getValue() || o.applied || usedHere.contains(o.a.key()) || (!o.auto && !stillOffered(o))) continue;
            usedHere.add(o.a.key());
            FeatureRuntime.apply(o);
        }
    };
    // the riders' extra dice (as features left them: Cunning Strike may have paid with some) join the damage
    Runnable addExtras = () -> {
        boolean crit = isCrit.getAsBoolean();
        for (int i = extraAdded[0]; i < fev.extra.size(); i++) {
            FeatureRuntime.Extra x = fev.extra.get(i);
            DmgPart p = new DmgPart(x.label, x.type == null || x.type.isEmpty() ? atk.damageType : x.type, x.count, x.sides, x.bonus);
            parts.add(p);
            if (rolledDmg[0]) p.roll(rng, crit);
        }
        extraAdded[0] = fev.extra.size();
    };
    JButton done = App.overlayButton("Done", true);
    done.addActionListener(e -> {
        // apply automatically: a hit deals its damage (rolled now if needed); a Graze miss deals the ability modifier
        boolean hitNow = isHit.getAsBoolean();
        if (!applied[0] && hitNow && readyFits && !smited[0] && readySmite != null && castBlocker(att, readySmite.known, readySmite.def).isEmpty()) {
            applySmite.accept(readySmite); // the readied smite lands with this hit
        }
        Runnable finish;
        if (!applied[0] && hitNow) {
            // the ticked hit riders land first (their extra dice join the damage; saves and conditions happen now)
            useRiders.run();
            finish = () -> {
                addExtras.run();
                if (!rolledDmg[0]) rollDmg.doClick();
                apply.doClick();
                close[0].run();
                refreshAll();
            };
        } else if (!applied[0]) {
            useRiders.run(); // riders that answer a miss (Studied Attacks, Riposte)
            finish = () -> {
                addExtras.run();
                if (weaponAttack && cast == null && !sanctFail[0] && "Graze".equals(atk.mastery) && atk.abilityMod > 0) {
                    graze.doClick();
                } else {
                    setStatus(sanctFail[0] ? att.label + " fails the Sanctuary save: the attack on " + target.label + " is lost."
                            : att.label + "'s " + (cast != null ? atk.name : "attack") + " on " + target.label + " misses.");
                }
                close[0].run();
                refreshAll();
            };
        } else {
            finish = () -> {
                close[0].run();
                refreshAll();
            };
        }
        // features the riders started that are about this roll (Cunning Strike after Sneak Attack, a Brutal Strike effect):
        // asked now, before the damage is rolled, since they can change it
        Runnable[] drain = new Runnable[1];
        drain[0] = () -> {
            List<FeatureRuntime.Offer> more = FeatureRuntime.takePending();
            if (more.isEmpty()) finish.run();
            else presentOffers(more, drain[0]);
        };
        drain[0].run();
    });
    foot.add(undo, BorderLayout.WEST);
    foot.add(done, BorderLayout.EAST);
    body.add(foot);

    // Shield (the target's Reaction) and smites (the attacker's Bonus Action), with the reason when one can't be used
    List<CombatSpells.Known> smites = new ArrayList<>();
    if (weaponAttack && !reaction && inCombat && att == active && !isObj) {
        for (CombatSpells.Known k : spellsOf(att)) if (CombatSpells.SMITE.equals(defOf(k).mode)) smites.add(k);
    }
    spellRow.setLayout(new BoxLayout(spellRow, BoxLayout.Y_AXIS));
    Runnable[] buildSpellRow = new Runnable[1];
    buildSpellRow[0] = () -> {
        spellRow.removeAll();
        boolean hit = isHit.getAsBoolean();
        if (hit && !applied[0] && !isObj && canCastReaction(target, "Shield") && !CombatSpells.has(target.effects, "Shield")) {
            JButton sh = economyButton("🛡 " + target.label + ": Shield (+5 AC)", REACTION_COLOR,
                    "Reaction: " + target.label + " casts Shield. +5 AC until the start of its next turn, including against this attack");
            sh.setAlignmentX(Component.LEFT_ALIGNMENT);
            sh.addActionListener(ev -> {
                castShield(target);
                render[0].run();
            });
            spellRow.add(sh);
            spellRow.add(Box.createRigidArea(new Dimension(0, 6)));
        }
        if (!smites.isEmpty() && !applied[0]) {
            JLabel cap = sectionCaption(smited[0] ? "SMITE CAST" : "BONUS ACTION: SMITE ON A HIT");
            spellRow.add(cap);
            JPanel grid = new JPanel(new GridLayout(0, 2, 6, 6));
            grid.setOpaque(false);
            grid.setAlignmentX(Component.LEFT_ALIGNMENT);
            grid.setMaximumSize(new Dimension(460, 200));
            List<String> reasons = new ArrayList<>();
            for (CombatSpells.Known k : smites) {
                CombatSpells.Def sd = defOf(k);
                String why = !smiteFits(sd, atk) ? "needs " + smiteNeeds(sd) : smited[0] ? "already smote" : !hit ? "only after a hit" : castBlocker(att, k, sd);
                JButton sb = economyButton("⚡ " + k.name, BONUS_COLOR, why.isEmpty() ? "Bonus Action: " + sd.how : k.name + ": " + why);
                sb.setEnabled(why.isEmpty());
                if (!why.isEmpty() && smiteFits(sd, atk) && !smited[0]) reasons.add(k.name + ": " + why);
                sb.addActionListener(ev -> chooseSlot(att, k, pick -> {
                    applySmite.accept(newCast(att, k, sd, pick));
                    render[0].run();
                }));
                grid.add(sb);
            }
            spellRow.add(grid);
            if (!reasons.isEmpty() && hit) {
                JLabel rl = mutedHtml("<html><div style='width:440px'>" + App.escapeHtml(String.join(" · ", reasons)) + "</div></html>");
                rl.setForeground(new Color(0xDC, 0x8C, 0x5C));
                spellRow.add(rl);
            }
        }
        // class features on this roll (FeatureRuntime): before the d20, after it (bonuses, AC, a new d20), and once it
        // hits or misses (riders: ticked ones land with the hit; free ones start ticked)
        if (!applied[0] && !isObj) {
            syncEv.run();
            List<JComponent> featButtons = new ArrayList<>();
            for (FeatureRuntime.Offer o : startOffers) {
                if (usedHere.contains(o.a.key()) || !stillOffered(o)) continue;
                JButton fb = economyButton("⚡ " + (o.owner == att ? "" : o.owner.label + ": ") + o.name(), featureColor(o.economy), o.text());
                fb.addActionListener(ev -> {
                    usedHere.add(o.a.key());
                    FeatureRuntime.apply(o);
                    boolean a2 = (mode[0] == 1 || fev.advAdded) && !fev.cancelAdv, d2 = mode[0] == 2 || fev.disAdded;
                    mode[0] = a2 && !d2 ? 1 : d2 && !a2 ? 2 : 0;
                    rollD20s(d20, natural, mode[0]);
                    rollMods.run();
                    flushPrompts();
                    render[0].run();
                });
                featButtons.add(fb);
            }
            fev.timing = FeatureRuntime.T_END;
            for (FeatureRuntime.Offer o : FeatureRuntime.offersFor(fev)) {
                if (usedHere.contains(o.a.key())) continue;
                if (o.auto) {
                    usedHere.add(o.a.key());
                    FeatureRuntime.apply(o);
                    continue;
                }
                JButton fb = economyButton("⚡ " + (o.owner == att ? "" : o.owner.label + ": ") + o.name(), featureColor(o.economy), o.text());
                fb.addActionListener(ev -> withChoices(o, () -> {
                    usedHere.add(o.a.key());
                    FeatureRuntime.apply(o);
                    if (fev.reroll) {
                        rollD20s(d20, natural, fev.rerollAdv ? 1 : mode[0]);
                        rollMods.run();
                        fev.bonus += fev.rerollBonus;
                        fev.reroll = false;
                    }
                    if (fev.setNatural > 0) {
                        natural[0] = fev.setNatural;
                        d20[0] = new int[]{fev.setNatural};
                        fev.setNatural = -1;
                    }
                    flushPrompts();
                    render[0].run();
                }));
                featButtons.add(fb);
            }
            // riders for the outcome as it stands
            syncEv.run();
            if (riderList[0] == null || riderHit[0] != hit) {
                riderHit[0] = hit;
                Map<String, Boolean> prev = new HashMap<>();
                for (Map.Entry<FeatureRuntime.Offer, Boolean> en : wanted.entrySet()) prev.put(en.getKey().a.key() + "|" + en.getKey().owner.uid, en.getValue());
                List<FeatureRuntime.Offer> l = new ArrayList<>();
                fev.timing = FeatureRuntime.T_AFTER;
                l.addAll(FeatureRuntime.offersFor(fev));
                if (hit) {
                    String ty = fev.type;
                    fev.type = FeatureSchema.A_DAMAGE;
                    fev.kind = "damage";
                    l.addAll(FeatureRuntime.offersFor(fev));
                    fev.type = ty;
                    fev.kind = "attack";
                }
                wanted.clear();
                Set<String> seenKeys = new HashSet<>();
                for (FeatureRuntime.Offer o : l) {
                    String k = o.a.key() + "|" + o.owner.uid;
                    if (!seenKeys.add(k) || usedHere.contains(o.a.key())) continue;
                    wanted.put(o, prev.getOrDefault(k, o.auto));
                }
                riderList[0] = l;
            }
            if (!featButtons.isEmpty()) {
                JPanel fg = new JPanel(new GridLayout(0, 2, 6, 6));
                fg.setOpaque(false);
                fg.setAlignmentX(Component.LEFT_ALIGNMENT);
                fg.setMaximumSize(new Dimension(460, 40 * ((featButtons.size() + 1) / 2)));
                for (JComponent c : featButtons) fg.add(c);
                spellRow.add(sectionCaption("CLASS FEATURES ON THIS ROLL"));
                spellRow.add(fg);
                spellRow.add(Box.createRigidArea(new Dimension(0, 6)));
            }
            if (!wanted.isEmpty()) {
                spellRow.add(sectionCaption(hit ? "ON A HIT" : "ON A MISS"));
                for (Map.Entry<FeatureRuntime.Offer, Boolean> en : wanted.entrySet()) {
                    FeatureRuntime.Offer o = en.getKey();
                    int left = FeatureRuntime.usesLeft(o.owner, o.a);
                    String cost = (o.economy.isEmpty() ? "" : o.economy) + (left >= 0 ? (o.economy.isEmpty() ? "" : ", ") + left + " left" : "");
                    JCheckBox cb = new JCheckBox("<html>" + (o.owner == att ? "" : App.escapeHtml(o.owner.label) + ": ") + "<b>" + App.escapeHtml(o.name()) + "</b>"
                            + (cost.isEmpty() ? "" : " <span style='color:#aaa5a0'>(" + App.escapeHtml(cost) + ")</span>") + "</html>", en.getValue());
                    cb.setOpaque(false);
                    cb.setForeground(App.TEXT_LIGHT);
                    cb.setFont(new Font("SansSerif", Font.PLAIN, 12));
                    cb.setAlignmentX(Component.LEFT_ALIGNMENT);
                    cb.setToolTipText("<html><div style='width:300px'>" + App.escapeHtml(o.a.f.description) + "</div></html>");
                    cb.addActionListener(ev -> wanted.put(o, cb.isSelected()));
                    spellRow.add(cb);
                }
            }
        }
        // a held die (Bardic Inspiration) can turn a miss into a hit
        if (!hit && !applied[0] && natural[0] != 1 && !sanctFail[0] && !isObj) {
            for (FeatureRuntime.Held h : FeatureRuntime.held(att, "attack", atk.ability, "")) {
                JButton ib = economyButton("🎵 Add " + h.label + " (+" + h.count + "d" + h.sides + ")", FREE_COLOR,
                        "The attack missed: roll the die and add it to the attack roll (the die is used up)");
                ib.setAlignmentX(Component.LEFT_ALIGNMENT);
                ib.addActionListener(ev -> {
                    inspUsed[0] = h.m.fx;
                    int roll = FeatureRuntime.useHeld(att, h);
                    inspBonus[0] += roll;
                    setStatus(att.label + " adds " + h.label + ": +" + roll + " to the attack roll.");
                    render[0].run();
                });
                spellRow.add(ib);
            }
        }
        spellRow.setVisible(spellRow.getComponentCount() > 0);
        spellRow.revalidate();
    };

    render[0] = () -> {
        for (int i = 0; i < 3; i++) {
            boolean on = i == mode[0];
            modeButtons[i].setBackground(on ? App.GOLD : App.SHEET_ROW_ALT);
            modeButtons[i].setForeground(on ? App.SHEET_BG : App.TEXT_LIGHT);
        }
        int ac = effAC.getAsInt();
        ((JLabel) acTile.getComponent(0)).setText(String.valueOf(ac));
        if (sanct != null) {
            sanctLbl.setText("Sanctuary: " + att.label + " WIS save " + sanctTotal[0] + " vs DC " + sanct.dc + " → "
                    + (sanctFail[0] ? "fails: the attack is lost (Undo to pick another target)" : "succeeds"));
            sanctLbl.setForeground(sanctFail[0] ? new Color(0xDC, 0x3C, 0x3C) : new Color(0x7C, 0xD3, 0x8A));
        }
        boolean fumble = natural[0] == 1;
        int total = rollTotal.getAsInt();
        boolean hit = isHit.getAsBoolean();
        boolean crit = isCrit.getAsBoolean();
        StringBuilder dice = new StringBuilder();
        for (int v : d20[0]) {
            if (dice.length() > 0) dice.append(" ");
            dice.append(v == natural[0] ? "[" + v + "]" : "(" + v + ")");
        }
        String verdict = sanctFail[0] ? "LOST (Sanctuary)" : crit ? "CRITICAL HIT!" : fumble ? "MISS (natural 1)" : hit ? "HIT" : "MISS";
        rollLbl.setText("<html>d20 " + dice + (replaced[0] ? " <span style='color:#aaa5a0'>(your roll)</span>" : "")
                + " " + WeaponRules.signed(atk.toHit) + rollDiceText(rollDice, dieRolls)
                + (inspBonus[0] > 0 ? " + " + inspBonus[0] + " (" + (inspUsed[0] != null ? inspUsed[0].spell : "inspiration") + ")" : "")
                + " = <b>" + total + "</b> vs AC " + ac + "  →  "
                + "<span style='color:" + (hit ? "#7cd38a" : "#dc3c3c") + "'>" + verdict + "</span></html>");
        rollLbl.setForeground(App.TEXT_LIGHT);
        boolean canDamage = hit && !applied[0];
        rollDmg.setEnabled(canDamage);
        useOwnDmg.setEnabled(canDamage);
        ownDmg.setEnabled(canDamage);
        apply.setEnabled(canDamage && rolledDmg[0]);
        boolean canGraze = cast == null && !sanctFail[0] && "Graze".equals(atk.mastery) && atk.abilityMod > 0;
        graze.setEnabled(!hit && !applied[0] && canGraze);
        int preview = 0;
        for (DmgPart p : parts) preview += DamageRules.apply(Math.max(0, p.total), p.type, targetMods);
        if (applied[0]) done.setText("Done");
        else if (hit) done.setText(!rolledDmg[0] ? "Done: Roll & Apply Damage" : "Done: Apply " + preview + " Damage");
        else if (canGraze) done.setText("Done: Apply Graze (" + DamageRules.apply(atk.abilityMod, atk.damageType, targetMods) + ")");
        else done.setText("Done");
        reroll.setEnabled(!applied[0]);
        useOwn.setEnabled(!applied[0]);
        undo.setEnabled(!applied[0]);
        StringBuilder cap = new StringBuilder("DAMAGE: ");
        for (int i = 0; i < parts.size(); i++) {
            DmgPart p = parts.get(i);
            if (i > 0) cap.append(" + ");
            cap.append(WeaponData.diceText(p.count * (crit ? 2 : 1), p.sides, p.bonus)).append(" ").append(p.type.toUpperCase());
            if (p != main) cap.append(" (").append(p.label).append(")");
        }
        dmgCap.setText(cap + (crit ? " · dice doubled: Critical Hit" : "") + (atk.greatWeaponFighting ? " · GWF: 1s and 2s count as 3" : ""));
        if (applied[0]) {
            dmgLbl.setText("Applied. " + target.label + " now has " + target.hp + " / " + target.maxHp + " HP" + (target.tempHp > 0 ? " + " + target.tempHp + " temp" : "") + (target.down() ? " (down)." : "."));
        } else if (!hit) {
            dmgLbl.setText(sanctFail[0] ? "The attack is lost." : "No damage on a miss" + (canGraze ? " (Graze still deals " + atk.abilityMod + ")." : "."));
        } else if (!rolledDmg[0]) {
            dmgLbl.setText("Roll damage, or set your own total.");
        } else {
            StringBuilder sb = new StringBuilder("<html>");
            for (int i = 0; i < parts.size(); i++) {
                DmgPart p = parts.get(i);
                if (i > 0) sb.append("<br>");
                sb.append(App.escapeHtml(p.describe(p == main && dmgReplaced[0]) + modText(Math.max(0, p.total), p.type, targetMods)));
            }
            dmgLbl.setText(sb + "</html>");
        }
        if (!atk.mastery.isEmpty() && cast == null) {
            boolean onMiss = "Graze".equals(atk.mastery);
            boolean relevant = onMiss ? !hit : hit || "Nick".equals(atk.mastery);
            masteryLbl.setText("<html><div style='width:430px'><b style='color:#d4af37'>Mastery: " + atk.mastery + "</b>"
                    + (relevant ? "" : " <span style='color:#aaa5a0'>(only " + (onMiss ? "on a miss" : "on a hit") + ")</span>")
                    + "<br>" + App.escapeHtml(WeaponRules.MASTERY_INFO.getOrDefault(atk.mastery, "")) + "</div></html>");
            masteryLbl.setForeground(relevant ? App.TEXT_LIGHT : App.TEXT_MUTED);
        } else if (cast != null) {
            masteryLbl.setText("<html><div style='width:430px'><b style='color:#d4af37'>" + App.escapeHtml(atk.name) + "</b><br>"
                    + App.escapeHtml(cast.def.how) + "</div></html>");
        }
        buildSpellRow[0].run();
        body.revalidate();
        body.repaint();
    };
    rollD20s(d20, natural, mode[0]);
    rollMods.run();
    render[0].run();
    // Closing commits the attack's side effects (unless it was undone): attacking ends the attacker's Sanctuary,
    // Guiding Bolt's Advantage is used up, smite riders and spell riders (Ice Knife, leaps, more blasts) happen
    Runnable onClose = () -> {
        if (!undone[0]) {
            boolean hit = isHit.getAsBoolean();
            afterAttackMade(att, target, cast);
            if (hit && !isObj) for (Runnable r : riders) r.run();
            if (cast != null) afterSpellAttack(cast, att, target, hit, !sanctFail[0], main.rolled);
            persistSoon();
            refreshAll();
        }
        if (afterClose != null) afterClose.run();
        flushPrompts();
    };
    close[0] = App.showSheetOverlay(anchor, cast != null ? atk.name : "Attack Roll", body, null, onClose);
}

// " + d4 3 − d4 2" for the spell dice on an attack roll
private static String rollDiceText(List<Object[]> dice, int[] rolls) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < dice.size(); i++) {
        int die = (Integer) dice.get(i)[0];
        sb.append(die > 0 ? " + d" : " − d").append(Math.abs(die)).append(" ").append(rolls[i]);
    }
    return sb.toString();
}

// " → target is resistant: takes 6" (empty when the target has no modifier for this type)
private static String modText(int amount, String type, Map<String, Integer> mods) {
    int mask = type == null || type.isEmpty() ? 0 : mods.getOrDefault(DamageRules.normalizeType(type), 0);
    if (mask == 0) return "";
    return "  →  " + DamageRules.levelName(mask).toLowerCase() + ": takes " + DamageRules.apply(amount, type, mods);
}

private void rollD20s(int[][] d20, int[] natural, int mode) {
    if (mode == 0) {
        d20[0] = new int[]{rollD20()};
        natural[0] = d20[0][0];
    } else {
        int a = rollD20(), b = rollD20();
        d20[0] = new int[]{a, b};
        natural[0] = mode == 1 ? Math.max(a, b) : Math.min(a, b);
    }
}

private static JLabel muted2(String text) {
    JLabel l = new JLabel(text);
    l.setForeground(App.TEXT_MUTED);
    l.setFont(new Font("SansSerif", Font.PLAIN, 12));
    return l;
}

// ===============================================================
// Spellcasting (mechanics in CombatSpells.java, deviations from the rules in SPELLS_RAW.md)
//   Magic → Cast a Spell (Current Turn tab, characters and NPCs with spells) -> pick a spell -> pick a slot -> pick targets /
//   aim the area on the board -> attack roll, saving throws, healing or an effect. Smites can be readied from the
//   picker (cast automatically on the next weapon hit) or cast from the attack roll's buttons.
//   Slots are a per-token copy (characters: what the sheet has left; NPCs: their stat block's slots and per-day uses),
//   copied when placed and at Start Combat, never written back. 2024 rule: one spell slot per turn.
//   Effects live on tokens (CombatSpells.Effect, copied from the spell's template) and tick at turn starts / ends.
//   Damage goes through dealDamage: Temporary Hit Points, Concentration saves, Armor of Agathys, Hellish Rebuke,
//   Sleep / Tasha's Hideous Laughter / Charm Person / Sanctuary endings. Follow-up prompts queue up in `prompts`.
//   Spell overlays are anchored to the board: the side panel is rebuilt while they're open.
// ===============================================================
static final Color SPELL_COLOR = new Color(0x6E, 0xA8, 0xFE); // spell slots / Cast a Spell
static final Color PACT_COLOR = new Color(170, 120, 220);
static final Color FREE_COLOR = new Color(0x7C, 0xD3, 0x8A);

// A spell slot choice: a regular slot of `level`, a Pact Magic slot, a free cast, or at will (cantrips)
static final class SlotPick {
    final int level;
    final boolean pact, free, atWill;
    String key = ""; // a free cast a class feature granted in this encounter (Tok.freeCasts key), "" = the spell's own

    SlotPick(int level, boolean pact, boolean free) {
        this(level, pact, free, false);
    }

    SlotPick(int level, boolean pact, boolean free, boolean atWill) {
        this.level = level;
        this.pact = pact;
        this.free = free;
        this.atWill = atWill;
    }

    String text(Tok t, CombatSpells.Known k) {
        if (atWill) return "At will";
        if (free && !key.isEmpty()) return "No slot (class feature, " + t.freeCasts.getOrDefault(key, 0) + " left)";
        if (free) return "No slot (" + (k.freeKey.equals(k.name) ? "once per Long Rest" : k.freeKey) + ", " + t.freeCasts.getOrDefault(k.freeKey, 0) + " left)";
        if (pact) return "Pact slot · level " + level + " (" + t.slots[9] + " left)";
        return "Level " + level + " slot (" + t.slots[level - 1] + " left)";
    }
}

// One casting in progress: who, what, which slot, and the targeting state on the board
final class SpellCast {
    Tok caster;
    CombatSpells.Known known;
    CombatSpells.Def def;
    Spell spell;
    String source = "";
    SlotPick pick;
    int slot = 1, scale, dc = 10, atkBonus, mod; // scale: slot levels above the spell's level, or cantrip tiers
    String choice = "";
    Runnable refund;          // gives back the slot / action / concentration (Undo)
    boolean spent, ownTurn;
    List<Tok> picked = new ArrayList<>();
    Set<Tok> struck = new HashSet<>(); // Chromatic Orb: creatures already targeted
    Tok leapFrom;             // Chromatic Orb leap: range is measured from the creature it leaps from
    int leapsLeft, blastsLeft, blastNo = 1;
    Set<Integer> areaCells = new LinkedHashSet<>();
    double ox, oy;            // area origin (squares)
    boolean areaOk, moveMark;
    String areaWhy = "";
    WeaponRules.Attack weaponAtk; // True Strike: the weapon attack it's made with

    String levelText() {
        if (spell.level == 0) return scale > 0 ? " (cantrip tier " + (scale + 1) + ")" : "";
        return slot > spell.level ? " (level " + slot + ")" : "";
    }
}

// A damage roll component: the weapon / spell dice or an extra (Hex, Divine Favor, a smite)
static final class DmgPart {
    final String label, type;
    final int count, sides, bonus;
    boolean gwf;
    int explodeMax;           // Sorcerous Burst: each max roll adds a die, up to this many extra dice
    int[] rolled = new int[0];
    int total = -1;

    DmgPart(String label, String type, int count, int sides, int bonus) {
        this.label = label;
        this.type = type == null ? "" : type;
        this.count = count;
        this.sides = sides;
        this.bonus = bonus;
    }

    void roll(Random rng, boolean crit) {
        List<Integer> dice = new ArrayList<>();
        for (int v : WeaponRules.rollDice(rng, count * (crit ? 2 : 1), sides, gwf)) dice.add(v);
        int extra = 0;
        for (int i = 0; i < dice.size() && extra < explodeMax; i++) {
            if (dice.get(i) == sides) {
                dice.add(rng.nextInt(sides) + 1);
                extra++;
            }
        }
        rolled = new int[dice.size()];
        int s = bonus;
        for (int i = 0; i < dice.size(); i++) {
            rolled[i] = dice.get(i);
            s += rolled[i];
        }
        total = Math.max(0, s);
    }

    String describe(boolean replaced) {
        if (replaced) return total + " " + type.toLowerCase() + " damage (your roll)";
        StringBuilder sb = new StringBuilder();
        for (int v : rolled) sb.append(sb.length() == 0 ? "" : " + ").append(v);
        return label + ": " + (rolled.length > 0 ? "[" + sb + "]" : "") + (bonus != 0 || rolled.length == 0 ? (rolled.length > 0 ? (bonus >= 0 ? " + " : " − ") + Math.abs(bonus) : String.valueOf(bonus)) : "")
                + " = " + total + " " + type.toLowerCase();
    }
}

// ---------------- slots & known spells ----------------
private void loadSlots(Tok t) {
    t.slotsLoaded = true;
    boolean pc = PC.equals(t.kind);
    if (t.source == null || OBJ.equals(t.kind)) {
        t.slots = new int[10];
        t.freeCasts = new LinkedHashMap<>();
        return;
    }
    t.slots = CombatSpells.remainingSlots(t.source, pc);
    t.freeCasts = CombatSpells.freeCasts(t.source, pc);
}

private List<CombatSpells.Known> spellsOf(Tok t) {
    if (t.source == null || OBJ.equals(t.kind)) return Collections.emptyList();
    return CombatSpells.castable(t.source, PC.equals(t.kind));
}

private int[] maxSlotsOf(Tok t) {
    if (t.source == null || OBJ.equals(t.kind)) return new int[10];
    return CombatSpells.maxSlots(t.source, PC.equals(t.kind));
}

private boolean isCaster(Tok t) {
    if (!spellsOf(t).isEmpty()) return true;
    for (int v : maxSlotsOf(t)) if (v > 0) return true;
    return false;
}

private String turnKey() {
    return round + ":" + (active == null ? "" : active.uid);
}

// Slot choices for casting `k` now (empty = can't). 2024: only one spell slot per turn, so after one only free
// casts and at-will spells remain.
private List<SlotPick> slotOptions(Tok t, CombatSpells.Known k) {
    List<SlotPick> out = new ArrayList<>();
    if (k.atWill) {
        out.add(new SlotPick(k.spell.level, false, false, true));
        return out;
    }
    if (!k.freeKey.isEmpty() && t.freeCasts.getOrDefault(k.freeKey, 0) > 0) out.add(new SlotPick(Math.max(1, k.spell.level), false, true));
    if (t.freeCasts.getOrDefault(FEATURE_CAST + k.name, 0) > 0) { // a class feature let it cast this without a slot
        SlotPick p = new SlotPick(Math.max(1, k.spell.level), false, true);
        p.key = FEATURE_CAST + k.name;
        out.add(p);
    }
    if (!k.slots || (inCombat && turnKey().equals(t.slotTurn))) return out;
    int pact = PC.equals(t.kind) ? CombatSpells.pactLevel(t.source) : 0;
    for (int lv = Math.max(1, k.spell.level); lv <= 9; lv++) if (t.slots[lv - 1] > 0) out.add(new SlotPick(lv, false, false));
    if (t.slots[9] > 0 && pact >= k.spell.level) out.add(new SlotPick(pact, true, false));
    return out;
}

private CombatSpells.Known knownSpell(Tok t, String name) {
    for (CombatSpells.Known k : spellsOf(t)) if (k.name.equals(name)) return k;
    return null;
}

private CombatSpells.Def defOf(CombatSpells.Known k) {
    return CombatSpells.defOrUtility(k.spell);
}

// Why `t` can't cast `k` right now ("" = it can)
private String castBlocker(Tok t, CombatSpells.Known k, CombatSpells.Def def) {
    if (def == null) def = defOf(k);
    if (CombatSpells.LONG.equals(def.mode)) return def.how;
    if (t.down()) return t.label + " is at 0 HP.";
    String inc = CombatConditions.incapacitatedBy(t.conditions);
    if (!inc.isEmpty()) return t.label + " is " + inc + ": no spellcasting.";
    for (CombatSpells.Effect e : t.effects) if (e.feature && e.noSpells) return e.spell + ": " + t.label + " can't cast spells.";
    if (FeatureRuntime.noSpells(t)) return FeatureRuntime.preventedBy(t, FeatureSchema.V_NO_SPELLS) + ": " + t.label + " can't cast spells.";
    String time = k.spell.castingTime;
    boolean myTurn = inCombat && t == active;
    if ("Action".equals(time)) {
        if (!myTurn) return "Only on its own turn.";
        if (actionUsed) return "Action already used this turn.";
    } else if ("Bonus Action".equals(time)) {
        if (!myTurn) return "Only on its own turn.";
        if (bonusAttackUsed) return "Bonus Action already used this turn.";
    } else if ("Reaction".equals(time)) {
        if (!t.hasReaction()) return "No Reaction left.";
    } else {
        return "Casting time " + time + ": too long for a combat turn.";
    }
    if (slotOptions(t, k).isEmpty()) {
        if (!k.slots && !k.freeKey.isEmpty()) return "No uses left (" + k.freeKey + ").";
        return inCombat && turnKey().equals(t.slotTurn) ? "Already expended a spell slot this turn (2024: one slot per turn)." : "No spell slots of level " + k.spell.level + "+ left.";
    }
    return "";
}

// Can `t` cast this reaction spell right now (Shield, Hellish Rebuke)?
private boolean canCastReaction(Tok t, String spell) {
    if (!inCombat || t.source == null || OBJ.equals(t.kind) || t.down() || !t.hasReaction()) return false;
    CombatSpells.Known k = knownSpell(t, spell);
    return k != null && !slotOptions(t, k).isEmpty();
}

// Pick a slot (skipped when there's only one choice), then run `then`. Always anchored to the board.
private void chooseSlot(Tok t, CombatSpells.Known k, java.util.function.Consumer<SlotPick> then) {
    List<SlotPick> opts = slotOptions(t, k);
    if (opts.isEmpty()) {
        setStatus(t.label + " has no spell slot to cast " + k.name + ".");
        return;
    }
    if (opts.size() == 1) {
        then.accept(opts.get(0));
        return;
    }
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    Runnable[] close = new Runnable[1];
    String higher = k.spell.higherLevels;
    body.add(mutedHtml("<html><div style='width:400px'>Cast <b>" + App.escapeHtml(k.name) + "</b> with which slot?"
            + (higher.isEmpty() ? "" : "<br><span style='color:#d4af37'>Higher-level slot:</span> " + App.escapeHtml(higher)) + "</div></html>"));
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    for (SlotPick p : opts) {
        JButton b = economyButton(p.text(t, k), p.pact ? PACT_COLOR : p.free ? FREE_COLOR : SPELL_COLOR,
                p.free ? "Cast without expending a slot" : "Cast at level " + p.level);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.setMaximumSize(new Dimension(440, 38));
        b.addActionListener(e -> {
            close[0].run();
            then.accept(p);
        });
        body.add(b);
        body.add(Box.createRigidArea(new Dimension(0, 6)));
    }
    close[0] = App.showSheetOverlay(board, k.name + ": Spell Slot", body, null);
}

// Spends what casting costs: the action / Bonus Action / Reaction, the slot (or free cast), starts Concentration,
// and ends the caster's Sanctuary (casting a spell ends it). Returns the refund for Undo.
private Runnable spendSpell(Tok t, CombatSpells.Known k, SlotPick pick) {
    endHidden(t, "cast a spell");
    String time = k.spell.castingTime;
    boolean myTurn = inCombat && t == active;
    boolean usedAction = false, usedBonus = false, usedReaction = false;
    boolean prevAttackAction = attackAction;
    if ("Action".equals(time) && myTurn && !actionUsed) {
        actionUsed = true;
        attackAction = false;
        usedAction = true;
    } else if ("Bonus Action".equals(time) && myTurn && !bonusAttackUsed) {
        bonusAttackUsed = true;
        usedBonus = true;
    } else if ("Reaction".equals(time)) {
        t.reactionsUsed++;
        usedReaction = true;
    }
    String prevSlotTurn = t.slotTurn;
    if (pick.atWill) {
        // cantrips / at-will spells cost nothing but the action
    } else if (pick.free) t.freeCasts.merge(pick.key.isEmpty() ? k.freeKey : pick.key, -1, Integer::sum);
    else {
        if (pick.pact) t.slots[9] = Math.max(0, t.slots[9] - 1);
        else t.slots[pick.level - 1] = Math.max(0, t.slots[pick.level - 1] - 1);
        if (inCombat) t.slotTurn = turnKey();
    }
    String prevConc = t.concentration;
    if (k.spell.concentration) startConcentration(t, k.name);
    CombatSpells.Effect sanct = CombatSpells.find(t.effects, "Sanctuary");
    if (sanct != null) removeEffect(t, sanct);
    final boolean ua = usedAction, ub = usedBonus, ur = usedReaction;
    // class features: casting counts as an event (Rage-style effects, Cast a Spell triggers: Battle Magic, War Magic...)
    FeatureRuntime.count(t, "Cast a Spell");
    if (ua) t.turnActions.add("Magic");
    FeatureRuntime.Event castEv = new FeatureRuntime.Event(FeatureSchema.A_CAST).by(t).timing(FeatureRuntime.T_AFTER);
    castEv.spell = true;
    castEv.spellName = k.name;
    castEv.spellSource = k.source == null ? "" : k.source;
    castEv.spellLevel = pick.atWill ? k.spell.level : pick.level;
    castEv.cantrip = k.spell.level == 0;
    queueOffers(FeatureRuntime.fire(castEv));
    persistSoon();
    return () -> {
        if (ua) {
            actionUsed = false;
            attackAction = prevAttackAction;
        }
        if (ub) bonusAttackUsed = false;
        if (ur) t.reactionsUsed = Math.max(0, t.reactionsUsed - 1);
        if (pick.atWill) {
            // nothing to give back
        } else if (pick.free) t.freeCasts.merge(pick.key.isEmpty() ? k.freeKey : pick.key, 1, Integer::sum);
        else if (pick.pact) t.slots[9]++;
        else t.slots[pick.level - 1]++;
        t.slotTurn = prevSlotTurn;
        if (k.spell.concentration && k.name.equals(t.concentration)) {
            endConcentration(t, null);
            if (!prevConc.isEmpty()) t.concentration = prevConc; // its effects already ended; only the label comes back
        }
        if (sanct != null && !t.effects.contains(sanct)) t.effects.add(sanct);
        persistSoon();
    };
}

private SpellCast newCast(Tok t, CombatSpells.Known k, CombatSpells.Def def, SlotPick pick) {
    SpellCast c = new SpellCast();
    boolean pc = PC.equals(t.kind);
    c.caster = t;
    c.known = k;
    c.def = def != null ? def : defOf(k);
    c.spell = k.spell;
    c.source = k.source;
    c.pick = pick;
    c.slot = pick == null ? Math.max(1, k.spell.level) : pick.level;
    c.scale = k.spell.level == 0 ? CombatSpells.cantripSteps(CombatSpells.casterLevel(t.source, pc)) : Math.max(0, c.slot - k.spell.level);
    c.mod = CombatSpells.abilityMod(t.source, pc, k.ability);
    int pb = pc ? CombatSpells.profBonus(t.source) : CombatSpells.crProficiency(CustomAssets.str(t.source, "cr"));
    c.dc = k.dc >= 0 ? k.dc : 8 + pb + c.mod;
    c.dc += featureDcBonus(t, k); // older saves: Innate Sorcery stored on the effect
    c.dc += FeatureRuntime.dcBonus(t, k.source); // class features: +1 to the class's spells (Innate Sorcery)
    c.atkBonus = k.atk != Integer.MIN_VALUE ? k.atk : pb + c.mod;
    c.ownTurn = inCombat && t == active;
    c.leapsLeft = c.slot;
    c.blastsLeft = c.def.targetsAt(c.scale);
    return c;
}

// Spell save DC bonus from class feature effects on the caster (only for spells of that feature's class; e.choice = class)
private static int featureDcBonus(Tok t, CombatSpells.Known k) {
    int best = 0;
    for (CombatSpells.Effect e : t.effects) if (e.feature && e.dcBonus != 0 && featureCovers(e, k)) best = Math.max(best, e.dcBonus);
    return best;
}

// Does a class feature effect (e.choice = its class) apply to this spell? Spells of other classes don't count.
private static boolean featureCovers(CombatSpells.Effect e, CombatSpells.Known k) {
    return e.choice.isEmpty() || k == null || k.source == null || k.source.toLowerCase().contains(e.choice.toLowerCase());
}

private int spellDcFor(Tok caster, String spell) {
    CombatSpells.Known k = knownSpell(caster, spell);
    if (k == null) return 13;
    return newCast(caster, k, null, null).dc;
}

// ---------------- concentration & effects ----------------
private void startConcentration(Tok t, String spell) {
    if (!t.concentration.isEmpty()) endConcentration(t, "starts concentrating on " + spell);
    t.concentration = spell;
}

// Ends `t`'s Concentration and every effect / zone that depends on it
public void endConcentration(Tok t, String why) {
    if (t.concentration.isEmpty()) return;
    String spell = t.concentration;
    t.concentration = "";
    for (Tok o : tokens) {
        for (CombatSpells.Effect e : new ArrayList<>(o.effects)) if (e.conc && e.caster.equals(t.uid) && e.spell.equals(spell)) removeEffect(o, e);
    }
    zones.removeIf(z -> z.conc && z.caster.equals(t.uid) && z.spell.equals(spell));
    if (why != null) note(t.label + "'s concentration on " + spell + " ends (" + why + ").");
    persistSoon();
}

// Puts an effect on a token, adding its conditions (Heroism: immune to Frightened)
public void addEffect(Tok t, CombatSpells.Effect e) {
    List<String> want = new ArrayList<>(e.conds);
    e.conds.clear();
    List<String> gained = new ArrayList<>();
    for (String c : want) {
        if ("Frightened".equals(c) && CombatSpells.has(t.effects, "Heroism")) continue;
        if (FeatureRuntime.immune(t, c)) { // a class feature's Condition Immunity (Mindless Rage, Aura of Courage...)
            note(t.label + " is immune to " + c + " (" + FeatureRuntime.immuneBy(t, c) + ").");
            continue;
        }
        if (!hasCond(t, c)) {
            t.conditions.add(c);
            e.conds.add(c); // only conditions this effect added are removed with it
            gained.add(c);
        }
    }
    t.effects.add(e);
    if (!gained.isEmpty()) FeatureRuntime.fireConditions(t, gained, true);
    applySpellStats(t);
    if ("Shillelagh".equals(e.spell)) rebuildAttacks(t);
    else if (changesAttacks(e)) rebuildAttacks(t); // a class feature effect that changes weapons (damage type, reach, mastery)
    if (!e.form.isEmpty()) reshape(t); // Wild Shape: the form's stats
    if (!t.concentration.isEmpty() && CombatConditions.incapacitated(t.conditions)) endConcentration(t, "Incapacitated");
    endIfIncapacitated(t);
}

// Class feature effects that end when their creature is Incapacitated (Rage)
private void endIfIncapacitated(Tok t) {
    if (!CombatConditions.incapacitated(t.conditions) && !t.down()) return;
    for (CombatSpells.Effect e : new ArrayList<>(t.effects)) {
        if (e.feature && e.endOnIncap) {
            removeEffect(t, e);
            note(e.spell + " on " + t.label + " ends: it's " + (t.down() ? "at 0 HP" : "Incapacitated") + ".");
        }
    }
}

public void removeEffect(Tok t, CombatSpells.Effect e) {
    if (!t.effects.remove(e)) return;
    List<String> lostConds = new ArrayList<>();
    // Heroism: the target loses any Temporary Hit Points left from the spell when it ends
    if ("Heroism".equals(e.spell) && t.tempHp <= e.value) t.tempHp = 0;
    for (String c : e.conds) {
        boolean other = false;
        for (CombatSpells.Effect o : t.effects) if (o.conds.contains(c)) other = true;
        if (!other) t.conditions.removeIf(x -> x.equalsIgnoreCase(c));
    }
    for (String c : e.conds) if (!hasCond(t, c)) lostConds.add(c);
    if (!lostConds.isEmpty()) FeatureRuntime.fireConditions(t, lostConds, false);
    applySpellStats(t);
    if ("Shillelagh".equals(e.spell) || changesAttacks(e)) rebuildAttacks(t);
    if (!e.form.isEmpty()) reshape(t); // leaving Wild Shape: back to the character's own stats
    // the last effect of a concentration spell gone: its caster stops concentrating
    if (e.conc) {
        Tok caster = byUid(e.caster);
        if (caster != null && e.spell.equals(caster.concentration) && !spellStillActive(caster, e.spell)) caster.concentration = "";
    }
}

private boolean spellStillActive(Tok caster, String spell) {
    for (Tok o : tokens) for (CombatSpells.Effect e : o.effects) if (e.caster.equals(caster.uid) && e.spell.equals(spell)) return true;
    for (CombatSpells.Zone z : zones) if (z.caster.equals(caster.uid) && z.spell.equals(spell)) return true;
    return false;
}

private static boolean hasCond(Tok t, String c) {
    for (String s : t.conditions) if (s.equalsIgnoreCase(c)) return true;
    return false;
}

// AC and Speed with spell effects: Mage Armor (13 + DEX unarmored), then each spell's AC / Speed change
// (the same spell twice doesn't stack)
private void applySpellStats(Tok t) {
    int ac = t.baseAc;
    if (CombatSpells.has(t.effects, "Mage Armor") && t.source != null && !wearsArmor(t)) {
        int dex = CombatSpells.abilityMod(t.source, PC.equals(t.kind), "DEX");
        int shield = PC.equals(t.kind) ? Math.max(0, t.baseAc - GameData.computeAC(withoutShields(t), dex) - SpeciesTraits.acBonus(t.source)) : 0;
        ac = Math.max(ac, 13 + dex + shield + (PC.equals(t.kind) ? SpeciesTraits.acBonus(t.source) : 0));
    }
    int speed = t.baseSpeed;
    Set<String> seen = new HashSet<>();
    for (CombatSpells.Effect e : t.effects) {
        if (!seen.add(e.spell)) continue;
        ac += e.ac;
        speed += e.speed;
    }
    // class features and their lasting effects (FeatureRuntime): a lowest AC (Circle Forms), AC bonuses, Speed, Speed 0
    if (FeatureRuntime.host != null) {
        ac = Math.max(ac, FeatureRuntime.minAc(t));
        ac += FeatureRuntime.acBonus(t);
        speed += FeatureRuntime.speedBonus(t);
        if (FeatureRuntime.speedZero(t)) speed = 0;
    }
    t.ac = ac;
    t.speed = Math.max(0, speed);
}

private List<String> withoutShields(Tok t) {
    List<String> eq = new ArrayList<>(CharacterStorage.recList(t.source, "equipment"));
    eq.removeIf(WeaponRules::isShield);
    return eq;
}

// A character wearing body armor (armor in Equipment counts as worn, as on the sheet); NPCs: unknown, assumed not
private static boolean wearsArmor(Tok t) {
    if (!PC.equals(t.kind) || t.source == null) return false;
    for (String e : CharacterStorage.recList(t.source, "equipment")) {
        GameData.ArmorInfo a = GameData.ARMOR_AC.get(GameData.stripEquipmentCount(e));
        if (a != null && !a.isShield) return true;
    }
    return false;
}

private static String spellAcText(Tok t) {
    List<String> p = new ArrayList<>();
    if (CombatSpells.has(t.effects, "Mage Armor")) p.add("Mage Armor");
    for (CombatSpells.Effect e : t.effects) if (e.ac != 0 && !p.contains(e.spell)) p.add(e.spell + " " + signedInt(e.ac));
    return String.join(", ", p);
}

// Rebuilds a token's attacks (Shillelagh changes its Club / Quarterstaff attacks)
private void rebuildAttacks(Tok t) {
    if (t.source == null) return;
    if (PC.equals(t.kind)) t.attacks = WeaponRules.characterAttacks(combatRec(t));
    adjustSpellAttacks(t);
    if (PC.equals(t.kind)) t.attacks = FeatureRuntime.adjustAttacks(t, t.attacks);
}

// Shillelagh: Club / Quarterstaff attacks use the spellcasting ability, a d8 (d10 / d12 / 2d6 at levels 5 / 11 / 17)
// and the damage type picked when casting
private void adjustSpellAttacks(Tok t) {
    CombatSpells.Effect sh = CombatSpells.find(t.effects, "Shillelagh");
    if (sh == null) return;
    List<WeaponRules.Attack> out = new ArrayList<>();
    for (WeaponRules.Attack a : t.attacks) {
        if (a.weapon == null || !(a.weapon.name.equalsIgnoreCase("Club") || a.weapon.name.equalsIgnoreCase("Quarterstaff")) || a.offHand) {
            out.add(a);
            continue;
        }
        WeaponRules.Attack b = new WeaponRules.Attack();
        b.name = a.name + " (Shillelagh)";
        b.weapon = a.weapon;
        b.melee = true;
        b.reach = a.reach;
        b.mastery = a.mastery;
        b.toHit = a.toHit - a.abilityMod + sh.value;
        b.damageBonus = a.damageBonus - a.abilityMod + sh.value;
        b.abilityMod = sh.value;
        int tier = sh.slot; // cantrip tier steps
        b.diceCount = tier >= 3 ? 2 : 1;
        b.diceSides = tier >= 3 ? 6 : tier == 2 ? 12 : tier == 1 ? 10 : 8;
        b.damageType = sh.choice.isEmpty() ? a.damageType : sh.choice;
        b.source = "Shillelagh";
        b.hitBreakdown = a.hitBreakdown;
        b.damageBreakdown = a.damageBreakdown;
        out.add(b);
    }
    t.attacks = out;
}

// Effects that end with the fight (anything counted in rounds); hour-long ones stay on the token
private void endShortSpellEffects() {
    for (Tok t : tokens) {
        for (CombatSpells.Effect e : new ArrayList<>(t.effects)) if (!e.lasting()) removeEffect(t, e);
        t.slotTurn = "";
    }
    zones.removeIf(z -> z.casterStarts >= 0);
    for (Tok t : tokens) if (!t.concentration.isEmpty() && !spellStillActive(t, t.concentration)) t.concentration = "";
    readySmite = null;
}

// Conditions as attackers see them: Faerie Fire / Starry Wisp / Buzzing Bee stop a creature benefiting from Invisible
private List<String> visibleConditions(Tok t) {
    if (!CombatSpells.any(t.effects, e -> e.reveal)) return t.conditions;
    List<String> out = new ArrayList<>(t.conditions);
    out.removeIf("Invisible"::equalsIgnoreCase);
    return out;
}

// Spell effects on an attack roll (weapon or spell)
private void spellAttackEffects(Tok att, Tok target, TargetCheck tc) {
    if (OBJ.equals(target.kind)) return;
    for (CombatSpells.Effect e : target.effects) {
        if (e.advAgainst) {
            tc.advantage = true;
            tc.notes.add(target.label + " is under " + e.spell + ": attacks against it have Advantage.");
        }
    }
    if (CombatSpells.has(target.effects, "Guiding Bolt")) {
        tc.advantage = true;
        tc.notes.add("Guiding Bolt: this attack roll against " + target.label + " has Advantage (used up by it).");
    }
    for (CombatSpells.Effect e : att.effects) {
        if (e.nextAttackDis) {
            tc.disadvantage = true;
            tc.notes.add(e.spell + ": " + att.label + " has Disadvantage on this attack roll (used up by it).");
        }
    }
    if (CombatSpells.has(target.effects, "Protection from Evil and Good")
            && CombatSpells.isAny(CombatSpells.creatureType(att.source, PC.equals(att.kind)), CombatSpells.EXTRAPLANAR)) {
        tc.disadvantage = true;
        tc.notes.add(target.label + " has Protection from Evil and Good against " + CombatSpells.creatureType(att.source, PC.equals(att.kind)) + "s: Disadvantage.");
    }
    CombatSpells.Effect duel = CombatSpells.find(att.effects, "Compelled Duel");
    if (duel != null && !duel.caster.equals(target.uid)) {
        tc.disadvantage = true;
        Tok c = byUid(duel.caster);
        tc.notes.add("Compelled Duel: Disadvantage on attacks against anyone but " + (c == null ? "its challenger" : c.label) + ".");
    }
    if (CombatSpells.has(target.effects, "Sanctuary")) tc.notes.add(target.label + " is warded by Sanctuary: the attacker makes a WIS save first.");
    // Help (assist an attack): the helper's allies get Advantage on their next attack roll against the target
    CombatSpells.Effect help = helpFor(att, target);
    if (help != null) {
        tc.advantage = true;
        Tok h = byUid(help.caster);
        tc.notes.add((h == null ? "An ally" : h.label) + " is Helping: Advantage on this attack roll (used up by it).");
    }
    // Grappled: Disadvantage on attacks against anyone but the grappler
    for (CombatSpells.Effect e : att.effects) {
        if (CombatActions.GRAPPLED.equals(e.spell) && !e.caster.equals(target.uid)) {
            tc.disadvantage = true;
            Tok g = byUid(e.caster);
            tc.notes.add(att.label + " is Grappled: Disadvantage on attacks against anyone but " + (g == null ? "the grappler" : g.label) + ".");
            break;
        }
    }
}

// The Help effect on `target` that `att` can use (from one of its allies, not itself), or null
private CombatSpells.Effect helpFor(Tok att, Tok target) {
    for (CombatSpells.Effect e : target.effects) {
        if (!CombatActions.HELP.equals(e.spell) || e.caster.equals(att.uid)) continue;
        Tok h = byUid(e.caster);
        if (h != null && h.team >= 0 && h.team == att.team) return e;
    }
    return null;
}

// What making an attack does to spells: it ends the attacker's Sanctuary, Compelled Duel's caster attacking someone
// else ends the duel, and single-use effects (Guiding Bolt, Vicious Mockery) are used up
private void afterAttackMade(Tok att, Tok target, SpellCast cast) {
    for (CombatSpells.Effect e : new ArrayList<>(att.effects)) if (e.nextAttackDis) removeEffect(att, e);
    endHidden(att, "attacked");
    if (OBJ.equals(target.kind)) return;
    CombatSpells.Effect help = helpFor(att, target);
    if (help != null) removeEffect(target, help);
    CombatSpells.Effect s = CombatSpells.find(att.effects, "Sanctuary");
    if (s != null && cast == null) removeEffect(att, s);
    if (att.concentration.equals("Compelled Duel")) {
        for (Tok o : tokens) {
            CombatSpells.Effect d = CombatSpells.find(o.effects, "Compelled Duel");
            if (d != null && d.caster.equals(att.uid) && o != target) endConcentration(att, "attacked another creature");
        }
    }
    CombatSpells.Effect gb = CombatSpells.find(target.effects, "Guiding Bolt");
    if (gb != null) removeEffect(target, gb);
}

// d4-style dice an attack roll gets from spells: {signed die, label} (Bless +1d4, Bane −1d4, Blade Ward −1d4 against)
private List<Object[]> attackRollDice(Tok att, Tok target) {
    List<Object[]> out = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (CombatSpells.Effect e : att.effects) if (e.rollDie != 0 && seen.add(e.spell)) out.add(new Object[]{e.rollDie, e.spell});
    if (!OBJ.equals(target.kind)) {
        seen.clear();
        for (CombatSpells.Effect e : target.effects) if (e.againstDie > 0 && seen.add(e.spell)) out.add(new Object[]{-e.againstDie, e.spell + " (" + target.label + ")"});
    }
    return out;
}

// ---------------- zones ----------------
private CombatSpells.Zone zoneAt(int x, int y, boolean difficult, boolean obscured) {
    int k = y * model.width + x;
    for (CombatSpells.Zone z : zones) {
        if (!z.cells.contains(k)) continue;
        if (difficult && !z.difficult()) continue;
        if (obscured && !z.obscured()) continue;
        return z;
    }
    return null;
}

// Fog Cloud between (or around) two creatures: Heavily Obscured, so neither sees the other
private boolean fogBetween(Tok a, Tok b) {
    boolean any = false;
    for (CombatSpells.Zone z : zones) if (z.obscured()) any = true;
    if (!any) return false;
    double ax = a.x + a.size / 2.0, ay = a.y + a.size / 2.0, bx = b.x + b.size / 2.0, by = b.y + b.size / 2.0;
    int steps = (int) Math.ceil(Math.hypot(bx - ax, by - ay) * 3) + 1;
    for (int i = 0; i <= steps; i++) {
        double f = i / (double) steps;
        int cx = (int) Math.floor(ax + (bx - ax) * f), cy = (int) Math.floor(ay + (by - ay) * f);
        if (cx >= 0 && cy >= 0 && cx < model.width && cy < model.height && zoneAt(cx, cy, false, true) != null) return true;
    }
    return false;
}

private CombatSpells.Zone greaseUnder(Tok t) {
    for (int oy = 0; oy < t.size; oy++) {
        for (int ox = 0; ox < t.size; ox++) {
            int x = t.x + ox, y = t.y + oy;
            if (x >= model.width || y >= model.height) continue;
            int k = y * model.width + x;
            for (CombatSpells.Zone z : zones) if ("Grease".equals(z.spell) && z.cells.contains(k)) return z;
        }
    }
    return null;
}

private void queueGreaseSave(Tok t, CombatSpells.Zone z, String why) {
    if (hasCond(t, "Prone") || t.down()) return;
    Tok caster = byUid(z.caster);
    int dc = caster != null ? spellDcFor(caster, "Grease") : 13;
    prompts.add(() -> showSaveList("Grease", t.label + " " + why + ": DEX save or fall Prone.",
            Collections.singletonList(rollSave(t, "DEX", dc, 0, false, false)), rows -> {
                if (!rows.get(0).success) {
                    if (!hasCond(t, "Prone")) t.conditions.add("Prone");
                    note(t.label + " slips in the grease and falls Prone.");
                } else note(t.label + " keeps its footing in the grease.");
            }));
}

// ---------------- prompts & notes ----------------
private final List<String> notes = new ArrayList<>();

public void note(String s) {
    notes.add(s);
}

// Shows every queued prompt (stacked so the first one queued is on top; closing it reveals the next), then any
// notes in the status bar. Prompts check the current state when they run, so a stale one closes itself.
private void flushPrompts() {
    queueOffers(FeatureRuntime.takePending()); // offers a feature's signal started (Cunning Strike after Sneak Attack)
    if (!notes.isEmpty()) {
        String cur = statusLabel.getText() == null ? "" : statusLabel.getText().trim();
        setStatus((cur.isEmpty() ? "" : cur + "  ") + String.join("  ", notes));
        notes.clear();
    }
    List<Runnable> batch = new ArrayList<>(prompts);
    prompts.clear();
    for (int i = batch.size() - 1; i >= 0; i--) batch.get(i).run();
    persistSoon();
    refreshAll();
}

// ---------------- damage & healing ----------------
// Deals damage already adjusted for resistances: Temporary Hit Points first, then HP. Triggers Concentration saves,
// Armor of Agathys (melee hit), Hellish Rebuke, and ends Sleep / Charm Person / the source's Sanctuary.
// Returns the Hit Points actually lost.
private int dealDamage(Tok target, int amount, Tok source, boolean meleeHit) {
    if (amount <= 0) return 0;
    if (OBJ.equals(target.kind)) {
        target.hp = Math.max(0, target.hp - amount);
        return amount;
    }
    // class features about to see the damage (FeatureRuntime "HP Change · Start of"): free ones cut it now; ones with a
    // cost (Protective Field, Parry...) are offered after it lands and give the difference back
    FeatureRuntime.Event pre = new FeatureRuntime.Event(FeatureSchema.A_HP_CHANGE).by(target).at(source).timing(FeatureRuntime.T_START);
    pre.kind = "damage";
    pre.amount = -amount;
    pre.hpBefore = target.hp;
    pre.damageTypes.addAll(pendingDamageTypes);
    pre.melee = meleeHit;
    List<FeatureRuntime.Offer> preAsk = FeatureRuntime.fire(pre);
    if (pre.negate) amount = 0;
    if (pre.halve) amount /= 2;
    amount = Math.max(0, amount - pre.reduce);
    if (amount <= 0) return 0;
    amount = FeatureRuntime.absorbWard(target, amount); // a ward (Arcane Ward, Bastion of Law) takes damage before Temporary Hit Points
    if (amount <= 0) return 0;
    boolean hadTemp = target.tempHp > 0;
    int absorbed = Math.min(target.tempHp, amount);
    target.tempHp -= absorbed;
    int lost = amount - absorbed;
    int hpBefore = target.hp;
    target.hp = Math.max(0, target.hp - lost);
    if (hpBefore > 0 && target.hp <= 0) {
        // about to drop to 0: features that keep it up (Relentless Rage, Undying Sentinel) are used at once
        FeatureRuntime.Event zero = new FeatureRuntime.Event(FeatureSchema.A_HP_VALUE).by(target).at(source).timing(FeatureRuntime.T_START);
        zero.hpBefore = hpBefore;
        zero.hpAfter = 0;
        zero.amount = -lost;
        for (FeatureRuntime.Offer o : FeatureRuntime.offersFor(zero)) {
            if (zero.stayAt >= 0) break;
            FeatureRuntime.apply(o);
        }
        if (zero.stayAt > 0) target.hp = Math.max(target.hp, Math.min(target.maxHp, zero.stayAt));
    }
    if (lost > 0 || absorbed > 0) FeatureRuntime.count(target, FeatureSchema.V_TOOK_DAMAGE);
    if (lost > 0) damageAtZero(target, hpBefore, lost);
    if (lost > 0 && target.hp <= 0) clearReady(target);
    // after it landed: triggers ("HP Change · After": Retaliation...) and a creature dropping (Dark One's Blessing)
    FeatureRuntime.Event post = new FeatureRuntime.Event(FeatureSchema.A_HP_CHANGE).by(target).at(source).timing(FeatureRuntime.T_AFTER);
    post.kind = "damage";
    post.amount = -amount;
    post.hpBefore = hpBefore;
    post.hpAfter = target.hp;
    post.damageTypes.addAll(pendingDamageTypes);
    post.melee = meleeHit;
    queueOffers(FeatureRuntime.fire(post));
    if (hpBefore > 0 && target.hp <= 0) {
        FeatureRuntime.Event dies = new FeatureRuntime.Event(FeatureSchema.A_DIES).by(target).at(source);
        queueOffers(FeatureRuntime.fire(dies));
    }
    final int dealt = amount;
    if (!preAsk.isEmpty()) prompts.add(() -> presentOffers(preAsk, () -> {
        // a damage cut chosen after the fact: the Hit Points come back
        int back = 0;
        for (FeatureRuntime.Offer o : preAsk) {
            if (!o.applied) continue;
            int keep = o.ev.negate ? 0 : o.ev.halve ? dealt / 2 : dealt;
            back += Math.max(0, dealt - Math.max(0, keep - o.ev.reduce));
        }
        if (back > 0) {
            int got = healTok(target, Math.min(back, dealt));
            note(target.label + " regains " + got + " HP the feature prevented.");
        }
        flushPrompts();
    }));
    FeatureRuntime.checkEnds(null);

    CombatSpells.Effect aoa = CombatSpells.find(target.effects, "Armor of Agathys");
    if (aoa != null && hadTemp && meleeHit && source != null && source != target && !OBJ.equals(source.kind) && !source.down()) {
        int cold = DamageRules.apply(aoa.value, "Cold", source.damageMods());
        dealDamage(source, cold, null, false);
        note("Armor of Agathys: " + source.label + " takes " + cold + " cold damage.");
    }
    if (aoa != null && target.tempHp <= 0) removeEffect(target, aoa); // ends when its Temporary Hit Points are gone
    CombatSpells.Effect sleep = CombatSpells.find(target.effects, "Sleep");
    if (sleep != null) {
        removeEffect(target, sleep);
        note(target.label + " wakes up (Sleep ends when it takes damage).");
    }
    // class feature effects that end on any damage (Turn Undead)
    for (CombatSpells.Effect e : new ArrayList<>(target.effects)) {
        if (e.feature && e.endOnDamage) {
            removeEffect(target, e);
            note(e.spell + " on " + target.label + " ends: it took damage.");
        }
    }
    if (source != null && source != target && (source.team < 0 || source.team != target.team)) source.sustained = true; // damaging an enemy keeps Rage going
    if (source != null) {
        for (CombatSpells.Effect e : new ArrayList<>(target.effects)) {
            if (!"Charm Person".equals(e.spell)) continue;
            Tok c = byUid(e.caster);
            if (c != null && (c == source || (c.team >= 0 && c.team == source.team))) {
                removeEffect(target, e);
                note("Charm Person on " + target.label + " ends: it was damaged by " + source.label + ".");
            }
        }
        CombatSpells.Effect s = CombatSpells.find(source.effects, "Sanctuary");
        if (s != null) removeEffect(source, s);
    }
    CombatSpells.Effect laugh = CombatSpells.find(target.effects, "Tasha's Hideous Laughter");
    if (laugh != null && !target.down()) prompts.add(() -> repeatSave(target, laugh, true));
    if (!target.concentration.isEmpty()) {
        if (target.down()) endConcentration(target, "dropped to 0 HP");
        else prompts.add(() -> concentrationSave(target, dealt));
    }
    if (source != null && source != target && !OBJ.equals(source.kind) && !target.down() && distanceFt(target, source) <= 60
            && canSee(target, source) && canCastReaction(target, "Hellish Rebuke")) {
        prompts.add(() -> offerHellishRebuke(target, source));
    }
    return lost;
}

// Heals unless a spell stops it (Chill Touch). Returns the HP regained.
private int healTok(Tok t, int amount) {
    if (t.dead) {
        note(t.label + " is dead: healing doesn't help. A spell like Revivify is needed (Revive in its details).");
        return 0;
    }
    for (CombatSpells.Effect e : t.effects) {
        if (e.noHeal) {
            note(t.label + " can't regain Hit Points (" + e.spell + ").");
            return 0;
        }
    }
    if (FeatureRuntime.noHeal(t)) {
        note(t.label + " can't regain Hit Points (" + FeatureRuntime.preventedBy(t, FeatureSchema.V_NO_HEAL) + ").");
        return 0;
    }
    int before = t.hp;
    t.hp = Math.min(t.maxHp, t.hp + Math.max(0, amount));
    if (before <= 0 && t.hp > 0) {
        // Unconscious until healed: any healing wakes it (it stays Prone) and resets the death save tallies
        t.conditions.removeIf(c -> "Unconscious".equalsIgnoreCase(c) || "Stable".equalsIgnoreCase(c));
        t.deathSuccesses = 0;
        t.deathFailures = 0;
    }
    return t.hp - before;
}

// ---------------- saving throws ----------------
static final class SaveRoll {
    Tok who;
    String ability;
    int dc, bonus, natural, total, cover;
    int[] dice = new int[0];
    List<Object[]> dieMods = new ArrayList<>(); // {signed die, label}
    int[] dieRolls = new int[0];
    boolean adv, dis, autoFail, autoSucceed, success, include = true, noSave;
    List<String> why = new ArrayList<>();
    // FeatureRuntime: who forced it, the kind of save ("save", "conc", "death"), the lowest d20 / total features allow,
    // and a creature a caster let off entirely (Careful / Sculpt Spells: no damage on its success)
    Tok source;
    String kind = "save";
    int minNat, scoreMin;
    boolean spared;
    Set<String> usedOffers = new HashSet<>();
}

// Rolls a saving throw with everything Combat knows: proficiency, Bless / Bane / Mind Sliver, Dodge (DEX Advantage),
// Restrained (DEX Disadvantage), Paralyzed / Stunned / Unconscious / Petrified (STR and DEX fail), half cover (+2 DEX)
private SaveRoll rollSave(Tok who, String ability, int dc, int cover, boolean adv, boolean dis) {
    return rollSave(who, ability, dc, cover, adv, dis, null, "save");
}

// `source`: the creature forcing it (features that change saves against it); `kind`: "save", "conc" or "death"
private SaveRoll rollSave(Tok who, String ability, int dc, int cover, boolean adv, boolean dis, Tok source, String kind) {
    SaveRoll r = new SaveRoll();
    r.who = who;
    r.ability = ability;
    r.dc = dc;
    r.source = source;
    r.kind = kind == null ? "save" : kind;
    if (ability == null || ability.isEmpty()) { // automatic damage: no save
        r.noSave = true;
        r.success = false;
        return r;
    }
    r.bonus = saveBonusOf(who, ability);
    r.adv = adv;
    r.dis = dis;
    boolean strDex = "STR".equals(ability) || "DEX".equals(ability);
    for (String c : new String[]{"Paralyzed", "Stunned", "Unconscious", "Petrified"}) {
        if (strDex && hasCond(who, c)) {
            r.autoFail = true;
            r.why.add(c + ": fails STR and DEX saves");
        }
    }
    if ("DEX".equals(ability) && who.dodging) { r.adv = true; r.why.add("Dodging: Advantage"); }
    // class features: Rage (STR saves), lasting effects with save Advantage, Danger Sense (always on, unless Incapacitated)
    for (CombatSpells.Effect e : who.effects) {
        if (!e.feature) continue;
        if ((e.advStr && "STR".equals(ability)) || e.advSaves.contains(ability)) {
            r.adv = true;
            r.why.add(e.spell + ": Advantage");
        }
    }
    // class features and their lasting effects (FeatureRuntime): Advantage, bonuses, dice, a lowest d20 or total
    FeatureRuntime.RollMods fm = FeatureRuntime.saveMods(who, ability, source, r.kind);
    FeatureRuntime.spendOnce(fm); // "next roll only" changes (Staggering Blow) are used up by this save
    if (fm.adv) r.adv = true;
    if (fm.dis) r.dis = true;
    if (fm.noAdv) r.adv = false;
    r.bonus += fm.flat;
    r.minNat = fm.min;
    r.scoreMin = fm.scoreMin;
    r.why.addAll(fm.why);
    for (Object[] d : fm.dice) {
        for (int i = 0; i < (Integer) d[0]; i++) r.dieMods.add(new Object[]{d[1], d[3]});
        r.bonus += (Integer) d[2];
    }
    if ("DEX".equals(ability) && hasCond(who, "Restrained")) { r.dis = true; r.why.add("Restrained: Disadvantage"); }
    if ("DEX".equals(ability) && cover > 0) { r.cover = 2; r.why.add("half cover: +2"); }
    Set<String> seen = new HashSet<>();
    for (CombatSpells.Effect e : who.effects) if (e.rollDie != 0 && seen.add(e.spell)) r.dieMods.add(new Object[]{e.rollDie, e.spell});
    for (CombatSpells.Effect e : new ArrayList<>(who.effects)) {
        if (e.nextSaveDie) { // Mind Sliver: used up by this save
            r.dieMods.add(new Object[]{-4, e.spell});
            removeEffect(who, e);
        }
    }
    rerollSave(r);
    return r;
}

private void rerollSave(SaveRoll r) {
    if (r.noSave) return;
    boolean two = r.adv != r.dis;
    int a = rollD20(), b = rollD20();
    r.dice = two ? new int[]{a, b} : new int[]{a};
    r.natural = !two ? a : r.adv ? Math.max(a, b) : Math.min(a, b);
    if (r.minNat > 0) r.natural = Math.max(r.natural, r.minNat);
    r.dieRolls = new int[r.dieMods.size()];
    int mods = 0;
    for (int i = 0; i < r.dieMods.size(); i++) {
        int die = (Integer) r.dieMods.get(i)[0];
        r.dieRolls[i] = rng.nextInt(Math.abs(die)) + 1;
        mods += die > 0 ? r.dieRolls[i] : -r.dieRolls[i];
    }
    r.total = r.natural + r.bonus + r.cover + mods;
    if (r.scoreMin > 0) r.total = Math.max(r.total, r.scoreMin);
    r.success = !r.autoFail && (r.autoSucceed || r.total >= r.dc);
}

// Features that react to this save once it's rolled (rerolls, bonuses, a new d20): optional offers not used on it yet
private List<FeatureRuntime.Offer> saveOffers(SaveRoll r) {
    List<FeatureRuntime.Offer> out = new ArrayList<>();
    if (r.noSave || !inCombat) return out;
    for (FeatureRuntime.Offer o : FeatureRuntime.offersFor(saveEvent(r))) if (!o.auto && !r.usedOffers.contains(o.a.key())) out.add(o);
    return out;
}

private FeatureRuntime.Event saveEvent(SaveRoll r) {
    FeatureRuntime.Event ev = new FeatureRuntime.Event(FeatureSchema.A_SAVE).by(r.who).at(r.source).timing(FeatureRuntime.T_AFTER);
    ev.kind = r.kind;
    ev.ability = r.ability == null ? "" : r.ability;
    ev.natural = r.natural;
    ev.total = r.total;
    ev.dc = r.dc;
    ev.success = r.success;
    ev.hasOutcome = true;
    ev.adv = r.adv;
    ev.dis = r.dis;
    return ev;
}

// Uses a feature on a rolled save and folds what it did into the roll
private void applySaveOffer(SaveRoll r, FeatureRuntime.Offer o) {
    r.usedOffers.add(o.a.key());
    FeatureRuntime.apply(o);
    FeatureRuntime.Event ev = o.ev;
    if (ev.reroll) {
        if (ev.rerollAdv) r.adv = true;
        rerollSave(r);
        r.total += ev.rerollBonus;
    }
    if (ev.setNatural > 0) {
        r.total += ev.setNatural - r.natural;
        r.natural = ev.setNatural;
    }
    r.total += ev.bonus;
    r.success = !r.autoFail && (r.autoSucceed || r.total >= r.dc);
    r.why.add(o.name());
    flushPrompts();
}

private int saveBonusOf(Tok t, String ability) {
    if (OBJ.equals(t.kind)) return 0;
    Map<String, Object> form = formOf(t);
    if (form != null && PHYSICAL.contains(ability)) {
        // Wild Shape: the form's score with the character's proficiency, or the form's own bonus if that's higher
        return Math.max(CombatSpells.saveBonus(formRec(t, form), true, ability), CombatSpells.saveBonus(form, false, ability));
    }
    return CombatSpells.saveBonus(t.source, PC.equals(t.kind), ability);
}

private static final Set<String> PHYSICAL = new HashSet<>(Arrays.asList("STR", "DEX", "CON"));

// Ability check bonus for a skill, Wild Shape aware (physical skills use the form's score, keeping proficiency / Expertise)
private int skillBonusOf(Tok t, String skill) {
    boolean pc = PC.equals(t.kind);
    Map<String, Object> form = formOf(t);
    if (form != null && PHYSICAL.contains(CombatActions.abilityOf(skill))) {
        return Math.max(CombatActions.skillBonus(formRec(t, form), true, skill), CombatActions.skillBonus(form, false, skill));
    }
    return CombatActions.skillBonus(t.source, pc, skill);
}

// ===============================================================
// Wild Shape (a class feature effect with `form` set: ClassFeatures "shape" part + C_FORM choice)
//   The character keeps its own Hit Points, INT / WIS / CHA, proficiencies and features; the form gives size, Speed,
//   AC, attacks, damage traits, Darkvision and STR / DEX / CON. applySource calls applyForm last, so ending the effect
//   (or the form being replaced) re-reads the character as usual.
// ===============================================================
private static Map<String, Object> formOf(Tok t) {
    if (t == null || !PC.equals(t.kind)) return null;
    for (CombatSpells.Effect e : t.effects) if (e.feature && !e.form.isEmpty()) return CustomAssets.find(CustomAssets.NPCS, e.form);
    return null;
}

private static CombatSpells.Effect formEffect(Tok t) {
    for (CombatSpells.Effect e : t.effects) if (e.feature && !e.form.isEmpty()) return e;
    return null;
}

// The character record with the form's STR / DEX / CON (for saves and checks made in Wild Shape)
private static Map<?, ?> formRec(Tok t, Map<String, Object> form) {
    Map<String, Object> copy = App.recCopy(t.source);
    Map<String, Object> stats = new LinkedHashMap<>(CharacterStorage.recStatsMap(t.source));
    Map<String, Integer> fa = CustomAssets.abilities(form);
    for (String s : PHYSICAL) stats.put(s, fa.get(s));
    copy.put("stats", stats);
    return copy;
}

private void applyForm(Tok t) {
    Map<String, Object> form = formOf(t);
    if (form == null) return;
    String size = CustomAssets.str(form, "size");
    t.sizeName = size.isEmpty() ? "Medium" : size;
    t.speed = Math.max(0, leadingInt(CustomAssets.str(form, "speed"), 30));
    t.ac = CustomAssets.intVal(form, "ac", 10);
    t.attacks = WeaponRules.npcAttacks(form);
    t.attacksPerAction = WeaponRules.npcAttacksPerAction(form);
    t.sourceMods = DamageRules.fromTraits(form);
    t.subtitle = t.subtitle + " · Wild Shape: " + CustomAssets.str(form, "name");
}

// Re-reads a token's character after its form changes (keeps HP, effects and every other combat state)
private void reshape(Tok t) {
    if (t.source == null || !PC.equals(t.kind)) return;
    Map<String, Map<?, ?>> m = new HashMap<>();
    m.put(t.refId, t.source);
    applySource(t, m);
    if (t == active) attacksLeft = Math.min(attacksLeft, Math.max(1, t.attacksPerAction));
    lightKey = ""; // a form can change size and Darkvision
}

private String saveText(SaveRoll r) {
    if (r.noSave) return "no save: hit automatically";
    if (r.autoSucceed) return r.ability + " save: succeeds automatically" + (r.why.isEmpty() ? "" : " (" + String.join(", ", r.why) + ")");
    StringBuilder d = new StringBuilder();
    for (int v : r.dice) d.append(d.length() == 0 ? "" : " ").append(v == r.natural ? "[" + v + "]" : "(" + v + ")");
    StringBuilder m = new StringBuilder();
    for (int i = 0; i < r.dieMods.size(); i++) {
        int die = (Integer) r.dieMods.get(i)[0];
        m.append(die > 0 ? " + " : " − ").append("d").append(Math.abs(die)).append(" ").append(r.dieRolls.length > i ? r.dieRolls[i] : 0)
                .append(" (").append(r.dieMods.get(i)[1]).append(")");
    }
    return r.ability + " save: d20 " + d + " " + signedInt(r.bonus) + (r.cover > 0 ? " +2 cover" : "") + m
            + " = " + r.total + " vs DC " + r.dc + (r.autoFail ? " (fails automatically)" : "");
}

// One row per save with Reroll / Flip (and an include box for area spells); `onChange` re-renders the caller
private JPanel saveRow(SaveRoll r, boolean includeBox, Runnable onChange) {
    JPanel row = new JPanel(new BorderLayout(8, 0));
    row.setOpaque(true);
    row.setBackground(App.SHEET_ROW_ALT);
    row.setBorder(new EmptyBorder(4, 6, 4, 6));
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    row.setMaximumSize(new Dimension(640, 60));
    JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
    left.setOpaque(false);
    if (includeBox) {
        JCheckBox inc = new JCheckBox("", r.include);
        inc.setOpaque(false);
        inc.setToolTipText("Affected by the spell (untick to leave this creature out)");
        inc.addActionListener(e -> {
            r.include = inc.isSelected();
            onChange.run();
        });
        left.add(inc);
    }
    left.add(new Tokens.Preview(r.who.style, r.who.label, 28, teamColor(r.who.team)));
    JLabel l = new JLabel();
    l.setFont(new Font("SansSerif", Font.PLAIN, 12));
    Runnable paint = () -> {
        String verdict = !r.include ? "not affected" : r.noSave ? "HIT" : r.success ? "SUCCESS" : "FAIL";
        String col = !r.include ? "#77736e" : r.success ? "#7cd38a" : "#dc3c3c";
        l.setText("<html><b>" + App.escapeHtml(r.who.label) + "</b>  <span style='color:" + col + "'><b>" + verdict + "</b></span><br><span style='color:#aaa5a0'>"
                + App.escapeHtml(saveText(r) + (r.why.isEmpty() || r.autoSucceed ? "" : " · " + String.join(", ", r.why))) + "</span></html>");
        l.setForeground(App.TEXT_LIGHT);
    };
    paint.run();
    App.clickable(l, () -> showTokenDetail(l, r.who));
    left.add(l);
    row.add(left, BorderLayout.CENTER);
    if (!r.noSave) {
        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 6));
        btns.setOpaque(false);
        // a failed save: held dice (Bardic Inspiration) and features that react to it (Indomitable, Flash of Genius...)
        JPanel featRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        featRow.setOpaque(false);
        Runnable[] vis = new Runnable[1];
        vis[0] = () -> {
            featRow.removeAll();
            if (!r.success && r.include && !r.autoFail) {
                for (FeatureRuntime.Held h : FeatureRuntime.held(r.who, r.kind, r.ability, "")) {
                    JButton hb = Tokens.smallButton("🎵 +" + h.count + "d" + h.sides, h.label + ": add the die to this failed save (it's used up)");
                    hb.addActionListener(e -> {
                        int roll = FeatureRuntime.useHeld(r.who, h);
                        r.total += roll;
                        r.why.add(h.label + " +" + roll);
                        r.success = !r.autoFail && (r.autoSucceed || r.total >= r.dc);
                        vis[0].run();
                        paint.run();
                        onChange.run();
                    });
                    featRow.add(hb);
                }
                for (FeatureRuntime.Offer o : saveOffers(r)) {
                    JButton ob = Tokens.smallButton("⚡ " + o.name(), o.owner.label + ": " + o.text());
                    ob.addActionListener(e -> withChoices(o, () -> {
                        applySaveOffer(r, o);
                        vis[0].run();
                        paint.run();
                        onChange.run();
                    }));
                    featRow.add(ob);
                }
            }
            featRow.setVisible(featRow.getComponentCount() > 0);
            featRow.revalidate();
        };
        vis[0].run();
        JButton rr = Tokens.smallButton("🎲", "Reroll this save");
        rr.addActionListener(e -> {
            rerollSave(r);
            vis[0].run();
            paint.run();
            onChange.run();
        });
        JButton flip = Tokens.smallButton("Flip", "Swap success / failure (e.g. the player rolled at the table, or a feature changed it)");
        flip.addActionListener(e -> {
            r.success = !r.success;
            vis[0].run();
            paint.run();
            onChange.run();
        });
        btns.add(featRow);
        btns.add(rr);
        btns.add(flip);
        row.add(btns, BorderLayout.EAST);
    }
    return row;
}

// A simple list of saves (repeat saves, Concentration, smite riders); `onDone` gets the results once
private void showSaveList(String title, String intro, List<SaveRoll> rows, java.util.function.Consumer<List<SaveRoll>> onDone) {
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    JLabel il = new JLabel("<html><div style='width:470px'>" + App.escapeHtml(intro) + "</div></html>");
    il.setForeground(App.TEXT_LIGHT);
    il.setFont(new Font("SansSerif", Font.PLAIN, 13));
    il.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(il);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    for (SaveRoll r : rows) {
        body.add(saveRow(r, false, () -> { }));
        body.add(Box.createRigidArea(new Dimension(0, 4)));
    }
    boolean[] done = {false};
    Runnable finish = () -> {
        if (done[0]) return;
        done[0] = true;
        onDone.accept(rows);
        persistSoon();
        refreshAll();
    };
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JButton ok = App.overlayButton("Done", true);
    Runnable[] close = new Runnable[1];
    ok.addActionListener(e -> close[0].run());
    JPanel foot = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
    foot.setOpaque(false);
    foot.setAlignmentX(Component.LEFT_ALIGNMENT);
    foot.add(ok);
    body.add(foot);
    close[0] = App.showSheetOverlay(board, title, body, ok, () -> {
        finish.run(); // closing any way keeps the shown results
        flushPrompts();
    });
}

// Concentration: CON save, DC 10 or half the damage (max 30). War Caster: Advantage; Buzzing Bee / Insidious Rhythm: Disadvantage.
private void concentrationSave(Tok t, int damage) {
    if (t.concentration.isEmpty() || t.down()) {
        flushPrompts();
        return;
    }
    int dc = Math.min(30, Math.max(10, damage / 2));
    boolean adv = PC.equals(t.kind) && t.source != null && WeaponRules.featCount(t.source, "War Caster") > 0;
    boolean dis = CombatSpells.has(t.effects, "Buzzing Bee") || CombatSpells.has(t.effects, "Insidious Rhythm");
    SaveRoll r = rollSave(t, "CON", dc, 0, adv, dis, null, "conc");
    if (adv) r.why.add("War Caster: Advantage");
    if (dis) r.why.add((CombatSpells.has(t.effects, "Buzzing Bee") ? "Buzzing Bee" : "Insidious Rhythm") + ": Disadvantage");
    String spell = t.concentration;
    showSaveList("Concentration", t.label + " took " + damage + " damage while concentrating on " + spell
            + ". CON save DC " + dc + " (10 or half the damage, whichever is higher) to keep it.", Collections.singletonList(r), rows -> {
                if (!rows.get(0).success && spell.equals(t.concentration)) endConcentration(t, "failed the Concentration save");
                else if (rows.get(0).success) note(t.label + " keeps concentrating on " + spell + ".");
            });
}

// Repeat save for an effect (end of turn, or Tasha's when damaged). Success ends the effect.
private void repeatSave(Tok t, CombatSpells.Effect e, boolean fromDamage) {
    if (!t.effects.contains(e) || t.down()) {
        flushPrompts();
        return;
    }
    String ab = e.endSave.isEmpty() ? "WIS" : e.endSave;
    SaveRoll r = rollSave(t, ab, e.dc, 0, fromDamage, false);
    if (fromDamage) r.why.add("triggered by damage: Advantage");
    String intro = t.label + " repeats its " + ab + " save against " + e.spell + (fromDamage ? " (it took damage)" : " (end of its turn)") + ". Success ends the spell on it.";
    showSaveList(e.spell, intro, Collections.singletonList(r), rows -> {
        if (rows.get(0).success) {
            removeEffect(t, e);
            note(e.spell + " ends on " + t.label + ".");
        } else note(t.label + " is still under " + e.spell + ".");
    });
}

// ---------------- turn boundaries ----------------
private void onTurnStart(Tok t) {
    // durations counted on the caster's turn starts (1 minute = 10), and zones
    for (Tok o : tokens) {
        for (CombatSpells.Effect e : new ArrayList<>(o.effects)) {
            if (e.caster.equals(t.uid) && e.casterStarts > 0 && --e.casterStarts == 0) {
                removeEffect(o, e);
                note(e.spell + " on " + o.label + " ends.");
            }
        }
    }
    for (Iterator<CombatSpells.Zone> it = zones.iterator(); it.hasNext(); ) {
        CombatSpells.Zone z = it.next();
        if (z.caster.equals(t.uid) && z.casterStarts > 0 && --z.casterStarts == 0) {
            it.remove();
            note(z.spell + " ends.");
        }
    }
    if (!t.concentration.isEmpty() && !spellStillActive(t, t.concentration)) t.concentration = "";
    // the creature's own effects
    for (CombatSpells.Effect e : new ArrayList<>(t.effects)) {
        if (e.ownStarts > 0 && --e.ownStarts == 0) removeEffect(t, e);
    }
    if (!t.concentration.isEmpty() && CombatConditions.incapacitated(t.conditions)) endConcentration(t, "Incapacitated");
    endIfIncapacitated(t); // Rage ends if the creature is Incapacitated
    // Witch Bolt ends if its target is out of range or behind Total Cover
    if ("Witch Bolt".equals(t.concentration)) {
        Tok wt = witchBoltTarget(t);
        if (wt == null || distanceFt(t, wt) > 60 || lineOfSight(t, wt)[0] == 1) endConcentration(t, "the target is out of range or behind Total Cover");
    }
    // Heroism: Temporary Hit Points equal to the caster's spellcasting modifier
    CombatSpells.Effect hero = CombatSpells.find(t.effects, "Heroism");
    if (hero != null && hero.value > t.tempHp) {
        t.tempHp = hero.value;
        note("Heroism: " + t.label + " has " + hero.value + " Temporary Hit Points.");
    }
    // Wardaway: half Speed and only an action or a Bonus Action this turn
    if (CombatSpells.has(t.effects, "Wardaway")) {
        moveLeft = moveLeft / 2;
        note("Wardaway: " + t.label + " has half Speed (" + moveLeft + " ft.) and can take only an action or a Bonus Action this turn.");
    }
    // Command (2024): the target follows it on its next turn
    CombatSpells.Effect cmd = CombatSpells.find(t.effects, "Command");
    if (cmd != null) {
        switch (cmd.choice) {
            case "Grovel":
                if (!hasCond(t, "Prone")) t.conditions.add("Prone");
                note("Command (Grovel): " + t.label + " falls Prone and ends its turn.");
                break;
            case "Halt":
                moveLeft = 0;
                actionUsed = true;
                bonusAttackUsed = true;
                note("Command (Halt): " + t.label + " doesn't move and takes no action or Bonus Action.");
                break;
            case "Drop":
                note("Command (Drop): " + t.label + " drops whatever it's holding and ends its turn.");
                break;
            case "Approach":
                note("Command (Approach): " + t.label + " moves toward its caster by the most direct route, ending its turn within 5 ft.");
                break;
            default:
                note("Command (Flee): " + t.label + " spends its turn moving away from its caster by the fastest means.");
        }
    }
    // start-of-turn damage: Searing Smite (then a CON save ends it), Ensnaring Strike (while Restrained), homebrew
    for (CombatSpells.Effect e : new ArrayList<>(t.effects)) {
        if (e.dotDice <= 0) continue;
        prompts.add(() -> startOfTurnDamage(t, e));
    }
    if (!prompts.isEmpty() || !notes.isEmpty()) SwingUtilities.invokeLater(this::flushPrompts);
}

private void onTurnEnd(Tok t) {
    readySmite = null;
    // Rage-like effects end unless extended since the creature's last turn (attacked an enemy, forced a save, or extended)
    for (CombatSpells.Effect e : new ArrayList<>(t.effects)) {
        if (e.feature && e.sustain && !t.sustained && e.caster.equals(t.uid)) {
            removeEffect(t, e);
            note(e.spell + " on " + t.label + " ends: it didn't attack an enemy, force a save or extend it since its last turn.");
        }
    }
    t.sustained = false;
    endIfIncapacitated(t);
    for (Tok o : tokens) {
        for (CombatSpells.Effect e : new ArrayList<>(o.effects)) {
            if (e.caster.equals(t.uid) && e.casterEnds > 0 && --e.casterEnds == 0) {
                removeEffect(o, e);
                note(e.spell + " on " + o.label + " ends.");
            }
        }
    }
    for (CombatSpells.Effect e : new ArrayList<>(t.effects)) {
        if ("Sleep".equals(e.spell) && e.phase == 0 && e.ownEnds > 0 && --e.ownEnds == 0) {
            prompts.add(() -> sleepSecondSave(t, e));
            continue;
        }
        if (e.ownEnds > 0 && --e.ownEnds == 0) {
            removeEffect(t, e);
            continue;
        }
        if (!e.endSave.isEmpty()) prompts.add(() -> repeatSave(t, e, false));
    }
    CombatSpells.Zone g = greaseUnder(t);
    if (g != null) queueGreaseSave(t, g, "ends its turn in the grease");
    SwingUtilities.invokeLater(this::flushPrompts);
}

// Sleep: at the end of its next turn the drowsy creature saves again; a failure means Unconscious for the duration
private void sleepSecondSave(Tok t, CombatSpells.Effect e) {
    if (!t.effects.contains(e)) {
        flushPrompts();
        return;
    }
    SaveRoll r = rollSave(t, "WIS", e.dc, 0, false, false);
    if (CombatSpells.sleepless(t.source, PC.equals(t.kind))) {
        r.autoSucceed = true;
        r.success = true;
    }
    showSaveList("Sleep", t.label + " repeats the WIS save against Sleep. On a failure it falls Unconscious until the spell ends; on a success the spell ends on it.",
            Collections.singletonList(r), rows -> {
                if (rows.get(0).success) {
                    removeEffect(t, e);
                    note(t.label + " shakes off the Sleep spell.");
                } else {
                    removeEffect(t, e);
                    e.phase = 1;
                    e.conds = new ArrayList<>(Collections.singletonList("Unconscious"));
                    addEffect(t, e);
                    note(t.label + " falls Unconscious (Sleep). Damage, or someone using an action to shake it, wakes it.");
                }
            });
}

private void startOfTurnDamage(Tok t, CombatSpells.Effect e) {
    if (!t.effects.contains(e) || t.down()) {
        flushPrompts();
        return;
    }
    int[] dice = WeaponRules.rollDice(rng, e.dotDice, e.dotSides, false);
    int sum = 0;
    for (int v : dice) sum += v;
    int taken = DamageRules.apply(sum, e.dotType, t.damageMods());
    Tok caster = byUid(e.caster);
    int lost = dealDamage(t, taken, caster, false);
    String dmgText = t.label + " takes " + taken + " " + e.dotType.toLowerCase() + " damage from " + e.spell + " (" + e.dotDice + "d" + e.dotSides + ": "
            + Arrays.toString(dice) + ")" + (lost < taken ? ", " + (taken - lost) + " absorbed by Temporary Hit Points" : "") + ".";
    persistSoon();
    refreshAll();
    if (!e.startSave.isEmpty() && !t.down()) {
        showSaveList(e.spell, dmgText + " Then it makes a " + e.startSave + " save: success ends the spell.",
                Collections.singletonList(rollSave(t, e.startSave, e.dc, 0, false, false)), rows -> {
                    if (rows.get(0).success) {
                        removeEffect(t, e);
                        note(e.spell + " ends on " + t.label + ".");
                    }
                });
    } else {
        note(dmgText);
        flushPrompts();
    }
}

// Escape check (an action): STR (Athletics) against the spell's DC ends Entangle / Ensnaring Strike on the creature
private void escapeCheck(Tok t, CombatSpells.Effect e) {
    int bonus = athleticsBonus(t);
    int d = rollD20(), total = d + bonus;
    boolean ok = total >= e.dc;
    if (inCombat && t == active && !actionUsed) {
        actionUsed = true;
        attackAction = false;
    }
    if (ok) {
        removeEffect(t, e);
        if ("Ensnaring Strike".equals(e.spell)) {
            Tok c = byUid(e.caster);
            if (c != null && "Ensnaring Strike".equals(c.concentration)) endConcentration(c, t.label + " broke free");
        }
    }
    setStatus(t.label + " tries to break free of " + e.spell + ": STR (Athletics) d20 " + d + " " + signedInt(bonus) + " = " + total + " vs DC " + e.dc
            + (ok ? ": free!" : ": still Restrained."));
    persistSoon();
    refreshAll();
}

private int athleticsBonus(Tok t) {
    if (t.source == null) return 0;
    if (PC.equals(t.kind)) {
        int mod = CombatSpells.abilityMod(t.source, "STR");
        return mod + (CharacterStorage.recSkillProficiencies(t.source).contains("Athletics") ? CombatSpells.profBonus(t.source) : 0);
    }
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("Athletics\\s*([+-]\\s*\\d+)").matcher(CustomAssets.str(t.source, "skills"));
    if (m.find()) return Integer.parseInt(m.group(1).replace(" ", "").replace("+", ""));
    return CombatSpells.abilityMod(t.source, false, "STR");
}

// ---------------- reactions ----------------
// Shield: the lowest slot available (a higher slot does nothing more); +5 AC until the start of the caster's next turn
private void castShield(Tok t) {
    CombatSpells.Known k = knownSpell(t, "Shield");
    if (k == null) return;
    List<SlotPick> opts = slotOptions(t, k);
    if (opts.isEmpty()) return;
    spendSpell(t, k, opts.get(0));
    CombatSpells.Effect e = new CombatSpells.Effect();
    e.spell = "Shield";
    e.caster = t.uid;
    e.casterStarts = 1;
    e.castRound = round;
    e.copyTemplate(CombatSpells.def("Shield"));
    addEffect(t, e);
    note(t.label + " casts Shield: +5 AC until the start of its next turn.");
    persistSoon();
    refreshAll();
}

private void offerHellishRebuke(Tok t, Tok attacker) {
    CombatSpells.Known k = knownSpell(t, "Hellish Rebuke");
    if (k == null || !canCastReaction(t, "Hellish Rebuke") || attacker.down() || !tokens.contains(attacker)) {
        flushPrompts();
        return;
    }
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    JLabel l = new JLabel("<html><div style='width:400px'><b>" + App.escapeHtml(attacker.label) + "</b> damaged <b>" + App.escapeHtml(t.label)
            + "</b>. " + App.escapeHtml(t.label) + " can use its <span style='color:#9b6bdf'>Reaction</span> to cast Hellish Rebuke: "
            + App.escapeHtml(attacker.label) + " makes a DEX save, taking 2d10 Fire damage on a failure or half on a success.</div></html>");
    l.setForeground(App.TEXT_LIGHT);
    l.setFont(new Font("SansSerif", Font.PLAIN, 13));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    App.clickable(l, () -> App.showSpellOverlay(l, k.spell, k.name, k.source, false));
    body.add(l);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    btns.setOpaque(false);
    btns.setAlignmentX(Component.LEFT_ALIGNMENT);
    Runnable[] close = new Runnable[1];
    boolean[] casting = {false};
    JButton cast = economyButton("Cast Hellish Rebuke", REACTION_COLOR, "Reaction");
    cast.addActionListener(e -> {
        casting[0] = true;
        close[0].run();
        chooseSlot(t, k, pick -> {
            SpellCast c = newCast(t, k, null, pick);
            c.refund = spendSpell(t, k, pick);
            c.spent = true;
            resolveSave(c, Collections.singletonList(attacker), t.x + t.size / 2.0, t.y + t.size / 2.0, null);
        });
    });
    JButton skip = Tokens.smallButton("Don't", "Keep the Reaction");
    skip.addActionListener(e -> close[0].run());
    btns.add(cast);
    btns.add(skip);
    body.add(btns);
    close[0] = App.showSheetOverlay(board, "Hellish Rebuke?", body, null, () -> {
        if (!casting[0]) flushPrompts();
    });
}

// ---------------- smites (readied from the picker, or cast from the attack roll) ----------------
private SpellCast readySmite; // a smite waiting for this turn's next weapon hit (not spent until it lands)

private static boolean smiteFits(CombatSpells.Def d, WeaponRules.Attack atk) {
    boolean unarmed = "Unarmed Strike".equals(atk.name);
    switch (d.smiteWith) {
        case "MELEE": return unarmed || (atk.weapon != null && atk.weapon.melee);   // a Melee weapon (even thrown) or an Unarmed Strike
        case "RANGED": return atk.weapon != null && !atk.weapon.melee;             // a Ranged weapon
        default: return atk.weapon != null;                                         // any weapon
    }
}

private static String smiteNeeds(CombatSpells.Def d) {
    switch (d.smiteWith) {
        case "MELEE": return "a Melee weapon or Unarmed Strike";
        case "RANGED": return "a Ranged weapon";
        default: return "a weapon";
    }
}

// Extra damage the smite adds to the hit (null: its damage comes later, through a save)
private DmgPart smitePart(CombatSpells.Def d, int scale, Tok target) {
    switch (d.name) {
        case "Divine Smite":
            boolean extra = CombatSpells.isAny(CombatSpells.creatureType(target.source, PC.equals(target.kind)), new String[]{"Fiend", "Undead"});
            return new DmgPart("Divine Smite" + (extra ? " (+1d8 vs " + CombatSpells.creatureType(target.source, false) + ")" : ""), "Radiant", d.diceAt(scale) + (extra ? 1 : 0), 8, 0);
        case "Ensnaring Strike":
        case "Hail of Thorns":
            return null;
        default:
            if (d.dice <= 0) return null;
            if (d.custom && !d.save.isEmpty() && d.half) return null; // homebrew save-for-half smites deal damage through the save
            return new DmgPart(d.name, d.type, d.diceAt(scale), d.sides, d.bonusAt(scale));
    }
}

private void smiteRider(Tok att, Tok target, SpellCast c) {
    CombatSpells.Def d = c.def;
    switch (d.name) {
        case "Searing Smite": {
            CombatSpells.Effect e = effectFor(c, target);
            e.casterStarts = 10;
            e.dotDice = d.diceAt(c.scale);
            e.dotSides = 6;
            e.dotType = "Fire";
            e.startSave = "CON";
            addEffect(target, e);
            note(target.label + " is burning (Searing Smite): " + e.dotDice + "d6 Fire at the start of each of its turns until it succeeds on a CON save.");
            break;
        }
        case "Divine Smite":
            break;
        case "Hail of Thorns": {
            List<Tok> hit = new ArrayList<>();
            hit.add(target);
            for (Tok o : tokens) if (o != target && !OBJ.equals(o.kind) && distanceFt(target, o) <= 5) hit.add(o);
            prompts.add(() -> resolveSave(c, hit, target.x + target.size / 2.0, target.y + target.size / 2.0, null));
            break;
        }
        default:
            if (!d.save.isEmpty()) {
                SaveSpec s = d.custom && d.half ? saveSpecOf(c) : saveSpecNoDamage(c);
                prompts.add(() -> resolveSave(c, Collections.singletonList(target), att.x + att.size / 2.0, att.y + att.size / 2.0, s));
            } else if (d.lasting()) {
                addEffect(target, templateEffect(c, target));
            }
    }
}

// ---------------- Witch Bolt / marks / Produce Flame ----------------
private Tok witchBoltTarget(Tok caster) {
    for (Tok o : tokens) {
        CombatSpells.Effect e = CombatSpells.find(o.effects, "Witch Bolt");
        if (e != null && e.caster.equals(caster.uid)) return o;
    }
    return null;
}

// Witch Bolt on a later turn: a Bonus Action deals 1d12 Lightning automatically
private void witchBoltSustain(Tok t) {
    Tok wt = witchBoltTarget(t);
    if (wt == null || bonusAttackUsed) return;
    bonusAttackUsed = true;
    int d = rng.nextInt(12) + 1;
    int taken = DamageRules.apply(d, "Lightning", wt.damageMods());
    dealDamage(wt, taken, t, false);
    setStatus(t.label + "'s Witch Bolt arcs to " + wt.label + " (Bonus Action): 1d12 = " + d + ", " + taken + " lightning damage"
            + (wt.down() ? ". " + wt.label + " is down!" : " (" + wt.hp + " / " + wt.maxHp + " HP)."));
    persistSoon();
    refreshAll();
    flushPrompts();
}

private boolean canSustainWitchBolt(Tok t) {
    if (!"Witch Bolt".equals(t.concentration) || bonusAttackUsed || t != active) return false;
    Tok wt = witchBoltTarget(t);
    if (wt == null || wt.down()) return false;
    CombatSpells.Effect e = CombatSpells.find(wt.effects, "Witch Bolt");
    return e != null && !turnKey().equals(e.choice) && distanceFt(t, wt) <= 60 && lineOfSight(t, wt)[0] == 0;
}

// Creatures carrying this caster's mark-type effects (Hex, Hunter's Mark, homebrew marks): effect -> holder
private Map<CombatSpells.Effect, Tok> marksBy(Tok caster) {
    Map<CombatSpells.Effect, Tok> out = new LinkedHashMap<>();
    for (Tok o : tokens) for (CombatSpells.Effect e : o.effects) if (e.markDice > 0 && e.caster.equals(caster.uid)) out.put(e, o);
    return out;
}

// Hex / Hunter's Mark: when the marked creature drops to 0 HP, a Bonus Action on a later turn moves the mark
private boolean canMoveMark(Tok t, String spell) {
    if (!spell.equals(t.concentration) || bonusAttackUsed || t != active) return false;
    for (Map.Entry<CombatSpells.Effect, Tok> en : marksBy(t).entrySet()) if (en.getKey().spell.equals(spell)) return en.getValue().down();
    return true; // concentrating but the mark is gone (its target left the map)
}

private void startMoveMark(Tok t, String spell) {
    CombatSpells.Known k = knownSpell(t, spell);
    if (k == null) return;
    CombatSpells.Effect old = null;
    for (CombatSpells.Effect e : marksBy(t).keySet()) if (e.spell.equals(spell)) old = e;
    SpellCast c = newCast(t, k, null, new SlotPick(old != null ? old.slot : 1, false, true));
    c.spent = true;
    c.choice = old != null ? old.choice : "";
    c.moveMark = true;
    spellTargeting = c;
    setStatus("Move " + spell + ": click an enemy within " + c.def.range + " ft. (Bonus Action). Esc to cancel.");
    refreshSide();
    board.repaint();
}

// Produce Flame: hurl the flame (a Magic action): ranged spell attack, then the flame is gone
private void hurlProduceFlame(Tok t) {
    CombatSpells.Effect pf = CombatSpells.find(t.effects, "Produce Flame");
    CombatSpells.Known k = knownSpell(t, "Produce Flame");
    if (pf == null || k == null || actionUsed) return;
    CombatSpells.Def hurl = new CombatSpells.Def("Produce Flame", CombatSpells.ATTACK, CombatSpells.ONE).range(60).dmg(1, 8, 1, "Fire")
            .how("Hurl the flame: a ranged spell attack for the Fire damage. The spell ends.");
    hurl.level = 0;
    SpellCast c = newCast(t, k, hurl, new SlotPick(0, false, false, true));
    c.spent = true;
    boolean prev = attackAction;
    actionUsed = true;
    attackAction = false;
    c.refund = () -> {
        actionUsed = false;
        attackAction = prev;
    };
    spellTargeting = c;
    setStatus("Hurl Produce Flame: click a creature within 60 ft. Esc to cancel.");
    refreshSide();
    board.repaint();
}

// ---------------- picker & casting flow ----------------
private void showSpellPicker(Tok t) {
    List<CombatSpells.Known> known = spellsOf(t);
    JPanel list = new JPanel();
    list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
    list.setOpaque(false);
    Runnable[] close = new Runnable[1];
    // header: slots left and casts without a slot
    JPanel slotRow = slotPipsRow(t, false);
    if (slotRow.getComponentCount() > 0) {
        slotRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        list.add(slotRow);
    }
    String free = freeCastsText(t);
    JLabel intro = new JLabel("<html><div style='width:580px'>" + (free.isEmpty() ? "" : App.escapeHtml("Without a slot: " + free) + "<br>")
            + "<span style='color:#77736e'>Spell slots are this encounter's copy (the character sheet isn't changed). On a turn you can expend only one spell slot. "
            + "<span style='color:#3fa34d'>■</span> Action <span style='color:#e08a2e'>■</span> Bonus Action <span style='color:#9b6bdf'>■</span> Reaction</span></div></html>");
    intro.setForeground(App.TEXT_MUTED);
    intro.setFont(new Font("SansSerif", Font.PLAIN, 12));
    intro.setAlignmentX(Component.LEFT_ALIGNMENT);
    list.add(intro);
    list.add(Box.createRigidArea(new Dimension(0, 8)));
    if (known.isEmpty()) list.add(muted(PC.equals(t.kind) ? "No spells prepared. Prepare spells on the character sheet's Spells tab."
            : "This NPC has no spells. Add them in its stat block (Assets → NPCs → Spellcasting)."));
    int lastLevel = -1;
    for (CombatSpells.Known k : known) {
        if (k.spell.level != lastLevel) {
            lastLevel = k.spell.level;
            JLabel cap = sectionCaption(lastLevel == 0 ? "CANTRIPS · AT WILL" : "LEVEL " + lastLevel + " SPELLS");
            cap.setBorder(new EmptyBorder(8, 0, 4, 0));
            list.add(cap);
        }
        CombatSpells.Def def = defOf(k);
        String time = k.spell.castingTime;
        Color c = "Bonus Action".equals(time) ? BONUS_COLOR : "Reaction".equals(time) ? REACTION_COLOR : "Action".equals(time) ? ACTION_COLOR : App.TEXT_MUTED;
        boolean smite = CombatSpells.SMITE.equals(def.mode);
        String why = "Shield".equals(k.name) ? "Offered automatically in the attack roll when " + t.label + " is hit."
                : "Hellish Rebuke".equals(k.name) ? "Offered automatically when a creature " + t.label + " can see damages it."
                : castBlocker(t, k, def);
        boolean ready = readySmite != null && readySmite.caster == t && readySmite.known.name.equals(k.name);
        JButton b = economyButton("", c, why.isEmpty() ? (smite ? "Ready it: it's cast on your next weapon hit this turn" : "Cast " + k.name) : why);
        b.setHorizontalAlignment(SwingConstants.LEFT);
        String hex = String.format("#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
        String uses = k.atWill ? "at will" : !k.freeKey.isEmpty() && !k.slots ? t.freeCasts.getOrDefault(k.freeKey, 0) + " left" : "";
        b.setText("<html><b>" + App.escapeHtml(k.name) + "</b>  <span style='color:" + hex + "'>" + App.escapeHtml(time) + "</span>"
                + (k.spell.concentration ? "  <span style='color:#d4af37'>◆ Concentration</span>" : "")
                + (uses.isEmpty() ? "" : "  <span style='color:#7cd38a'>" + uses + "</span>")
                + (ready ? "  <span style='color:#e08a2e'>⚡ READIED</span>" : "")
                + "  <span style='color:#aaa5a0'>· " + App.escapeHtml(k.spell.range) + " · " + App.escapeHtml(k.source) + "</span>"
                + "<br><span style='color:#cfcac2'>" + App.escapeHtml(def.how) + "</span>"
                + (why.isEmpty() ? (smite ? "<br><span style='color:#e08a2e'>Click to ready it for your next hit with " + App.escapeHtml(smiteNeeds(def)) + " (or pick it in the attack roll).</span>" : "")
                : "<br><span style='color:#dc3c3c'>" + App.escapeHtml(why) + "</span>") + "</html>");
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.setMaximumSize(new Dimension(600, 100));
        b.setEnabled(why.isEmpty());
        b.addActionListener(e -> {
            close[0].run();
            startCast(t, k, def);
        });
        JPanel row = new JPanel(new BorderLayout(6, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(640, 102));
        row.add(b, BorderLayout.CENTER);
        JButton info = Tokens.smallButton("i", "Spell details");
        info.addActionListener(e -> App.showSpellOverlay(info, k.spell, k.name, k.source, false));
        row.add(info, BorderLayout.EAST);
        list.add(row);
        list.add(Box.createRigidArea(new Dimension(0, 5)));
    }
    JScrollPane sp = new JScrollPane(list);
    App.applyDarkScrollBar(sp);
    sp.setBorder(null);
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    sp.getVerticalScrollBar().setUnitIncrement(16);
    sp.setPreferredSize(new Dimension(680, Math.min(560, list.getPreferredSize().height + 12)));
    close[0] = App.showSheetOverlay(board, t.label + ": Cast a Spell", sp, null);
}

// Slot pips (gold per level, purple Pact Magic), clickable to adjust when `editable`
private JPanel slotPipsRow(Tok t, boolean editable) {
    JPanel pips = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
    pips.setOpaque(false);
    int[] max = maxSlotsOf(t);
    for (int i = 0; i < 10; i++) {
        if (max[i] <= 0) continue;
        final int idx = i;
        String lbl = i < 9 ? SpellData.ordinal(i + 1).toUpperCase() : "PACT " + CombatSpells.pactLevel(t.source);
        Pips p = new Pips(lbl, i < 9 ? App.GOLD : PACT_COLOR, max[i], t.slots[i], t.slots[i] + " left");
        p.setPreferredSize(new Dimension(Math.max(64, max[i] * 19 + 14), 48));
        p.setToolTipText((i < 9 ? "Level " + (i + 1) + " slots" : "Pact Magic slots") + ": " + t.slots[i] + " of " + max[i] + " left this encounter." + (editable ? " Click to adjust." : ""));
        if (editable) App.clickable(p, () -> showSlotEditor(p, t, idx));
        pips.add(p);
    }
    return pips;
}

private String freeCastsText(Tok t) {
    List<String> fc = new ArrayList<>();
    for (Map.Entry<String, Integer> en : t.freeCasts.entrySet()) fc.add(en.getKey() + " ×" + en.getValue());
    return String.join(", ", fc);
}

private String slotsText(Tok t) {
    List<String> p = new ArrayList<>();
    int[] max = maxSlotsOf(t);
    for (int i = 0; i < 9; i++) if (max[i] > 0) p.add(SpellData.ordinal(i + 1) + " " + t.slots[i] + "/" + max[i]);
    if (max[9] > 0) p.add("Pact (" + SpellData.ordinal(CombatSpells.pactLevel(t.source)) + ") " + t.slots[9] + "/" + max[9]);
    for (Map.Entry<String, Integer> en : t.freeCasts.entrySet()) if (en.getValue() > 0) p.add(en.getKey() + " ×" + en.getValue() + " free");
    return p.isEmpty() ? "none" : String.join(", ", p);
}

// Choice (damage type, command word, ability), slot, then targets. Smites are readied instead; True Strike picks a weapon.
private void startCast(Tok t, CombatSpells.Known k, CombatSpells.Def def) {
    java.util.function.Consumer<String> withChoice = choice -> chooseSlot(t, k, pick -> {
        SpellCast c = newCast(t, k, def, pick);
        c.choice = choice;
        if (CombatSpells.SMITE.equals(def.mode)) {
            readySmite = c;
            setStatus(k.name + " is readied: it's cast (and its slot spent) on " + t.label + "'s next hit with " + smiteNeeds(def) + " this turn. Make an attack.");
            refreshAll();
            if (canMainAttack() || canBonusAttack(t)) showAttackPicker(board, t);
            return;
        }
        if ("True Strike".equals(def.name)) {
            chooseTrueStrikeWeapon(c);
            return;
        }
        beginSpellTargeting(c);
    });
    String[] choices = def.choices;
    if ("Shillelagh".equals(def.name)) choices = new String[]{"Bludgeoning", "Force"};
    if (choices == null) {
        withChoice.accept("");
        return;
    }
    JPanel body = new JPanel(new GridLayout(0, 3, 6, 6));
    body.setOpaque(false);
    Runnable[] close = new Runnable[1];
    for (String ch : choices) {
        JButton b = Tokens.smallButton(ch, (def.choiceLabel.isEmpty() ? "Damage type" : def.choiceLabel) + ": " + ch);
        b.addActionListener(e -> {
            close[0].run();
            withChoice.accept(ch);
        });
        body.add(b);
    }
    close[0] = App.showSheetOverlay(board, k.name + ": " + (def.choiceLabel.isEmpty() ? "Damage type" : def.choiceLabel), body, null);
}

// True Strike: pick the weapon (and Radiant or its normal damage type), then a target as for an attack
private void chooseTrueStrikeWeapon(SpellCast c) {
    Tok t = c.caster;
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    body.add(mutedHtml("<html><div style='width:420px'>Make one attack with a weapon you're holding, using your spellcasting ability (" + signedInt(c.mod)
            + ") instead of STR or DEX." + (c.scale > 0 ? " The hit adds " + c.scale + "d6 Radiant damage." : "") + "</div></html>"));
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    Runnable[] close = new Runnable[1];
    int n = 0;
    for (WeaponRules.Attack a : t.attacks) {
        if (a.weapon == null || a.offHand) continue;
        for (String type : new String[]{a.damageType, "Radiant"}) {
            if ("Radiant".equals(type) && "Radiant".equalsIgnoreCase(a.damageType) && n > 0) continue;
            WeaponRules.Attack b = new WeaponRules.Attack();
            b.name = "True Strike (" + a.name + ")";
            b.weapon = a.weapon;
            b.melee = a.melee;
            b.reach = a.reach;
            b.rangeNormal = a.rangeNormal;
            b.rangeLong = a.rangeLong;
            b.ammo = a.ammo;
            b.mastery = a.mastery;
            b.diceCount = a.diceCount;
            b.diceSides = a.diceSides;
            b.toHit = a.toHit - a.abilityMod + c.mod;
            b.damageBonus = a.damageBonus - a.abilityMod + c.mod;
            b.abilityMod = c.mod;
            b.damageType = type;
            b.heavyPenalty = false;
            JButton btn = economyButton(a.name + " · " + WeaponRules.signed(b.toHit) + " · " + b.damageText(), ACTION_COLOR, "Attack with " + a.name + " (" + type + ")");
            btn.setAlignmentX(Component.LEFT_ALIGNMENT);
            btn.setMaximumSize(new Dimension(440, 36));
            btn.addActionListener(e -> {
                close[0].run();
                c.weaponAtk = b;
                c.refund = spendSpell(t, c.known, c.pick);
                c.spent = true;
                targetingCast = c;
                startTargeting(b);
            });
            body.add(btn);
            body.add(Box.createRigidArea(new Dimension(0, 5)));
            n++;
        }
    }
    if (n == 0) body.add(muted(t.label + " isn't holding a weapon (Use Item → Hands)."));
    close[0] = App.showSheetOverlay(board, "True Strike: Weapon", body, null);
}

private SpellCast targetingCast; // True Strike: the spell behind the weapon attack waiting for a target

private void beginSpellTargeting(SpellCast c) {
    if (moveMode) setMoveMode(false);
    targeting = null;
    placing = null;
    CombatSpells.Def d = c.def;
    if (CombatSpells.SELF.equals(d.target)) {
        resolveSpell(c, new ArrayList<>(Collections.singletonList(c.caster)));
        return;
    }
    if (CombatSpells.EMANATION.equals(d.target)) {
        List<Tok> in = new ArrayList<>();
        for (Tok o : tokens) {
            if (o == c.caster || OBJ.equals(o.kind) || distanceFt(c.caster, o) > d.size) continue;
            if (lineOfSight(c.caster, o)[0] == 1) continue; // Total Cover from the origin
            in.add(o);
        }
        c.ox = c.caster.x + c.caster.size / 2.0;
        c.oy = c.caster.y + c.caster.size / 2.0;
        resolveSpell(c, in);
        return;
    }
    spellTargeting = c;
    setStatus(spellPrompt(c));
    refreshSide();
    board.repaint();
}

private int spellRange(SpellCast c) {
    if ("Spare the Dying".equals(c.def.name)) return 15 << c.scale; // doubles at levels 5, 11 and 17
    int base = c.def.meleeAttack ? c.def.reach : c.def.range;
    return base + FeatureRuntime.spellRangeBonus(c.caster, c.def.name, c.spell.level, c.source, base); // Increase Spell Range
}

private String spellPrompt(SpellCast c) {
    CombatSpells.Def d = c.def;
    if (d.area()) {
        switch (d.target) {
            case CombatSpells.CONE: return d.name + ": point the " + d.size + "-ft. Cone with the mouse, click to cast. Esc to cancel.";
            case CombatSpells.CUBE_SELF: return d.name + ": point to the side the " + d.size + "-ft. Cube comes out of, click to cast. Esc to cancel.";
            case CombatSpells.SPHERE: return d.name + ": place the " + d.sizeAt(c.scale) + "-ft.-radius Sphere within " + d.range + " ft., click to cast. Esc to cancel.";
            default: return d.name + ": place the " + d.size + "-ft. area within " + d.range + " ft., click to cast. Esc to cancel.";
        }
    }
    if (c.moveMark) return "Move " + d.name + ": click an enemy within " + d.range + " ft. (Bonus Action). Esc to cancel.";
    if (c.leapFrom != null) return "Chromatic Orb leaps: click a creature within 30 ft. of " + c.leapFrom.label + " (" + c.leapsLeft + " leap" + (c.leapsLeft == 1 ? "" : "s") + " left). Esc to stop.";
    int total = d.targetsAt(c.scale);
    if (CombatSpells.ATTACK.equals(d.mode) && total > 1)
        return d.name + ": click the target for " + ("Eldritch Blast".equals(d.name) ? "beam" : "blast") + " " + c.blastNo + " of " + total + ". Esc to stop.";
    if (CombatSpells.MULTI.equals(d.target))
        return d.name + ": click up to " + total + " creature" + (total == 1 ? "" : "s") + " (" + c.picked.size() + " picked), then Cast in the side panel. Esc to cancel.";
    int r = spellRange(c);
    return d.name + ": click " + (d.hostile ? "an enemy" : "a creature") + " within " + (r <= 5 ? "reach (Touch)" : r + " ft.") + ". Esc to cancel.";
}

// Why `o` can't be targeted by this casting ("" = it can)
private String spellTargetProblem(SpellCast c, Tok o) {
    CombatSpells.Def d = c.def;
    if (OBJ.equals(o.kind)) return "Spells here target creatures.";
    Tok from = c.leapFrom != null ? c.leapFrom : c.caster;
    int range = c.leapFrom != null ? 30 : Math.max(5, spellRange(c)); // Touch = an adjacent creature (5 ft.)
    boolean self = o == c.caster;
    if (self && d.hostile) return "Pick another creature.";
    if (c.leapFrom != null && (o == c.leapFrom || c.struck.contains(o))) return "Each creature can be targeted only once by this casting.";
    int dist = self ? 0 : distanceFt(from, o);
    if (dist > range) return "Out of range (" + dist + " ft.; " + (range <= 5 && c.leapFrom == null ? "Touch" : range + " ft.") + ").";
    if (!self && lineOfSight(from, o)[0] == 1) return "No line of sight: a wall or closed door is in the way.";
    if (!self && d.sight && hasCond(c.caster, "Blinded")) return "You're Blinded: this spell needs a creature you can see.";
    if (!self && d.sight && visibleConditions(o).stream().anyMatch("Invisible"::equalsIgnoreCase)) return o.label + " is Invisible: you can't see it.";
    if (!self && d.sight && !canSee(c.caster, o)) return "You can't see it (Darkness or Fog Cloud).";
    String type = CombatSpells.creatureType(o.source, PC.equals(o.kind));
    if (d.onlyTypes != null && !CombatSpells.isAny(type, d.onlyTypes)) return d.name + " only affects " + String.join(" / ", d.onlyTypes) + "s (this is a" + (type.isEmpty() ? " creature" : " " + type) + ").";
    if (d.notTypes != null && CombatSpells.isAny(type, d.notTypes)) return d.name + " can't affect " + type + "s.";
    if ("Mage Armor".equals(d.name) && wearsArmor(o)) return o.label + " is wearing armor.";
    if ("Spare the Dying".equals(d.name) && !o.down()) return o.label + " isn't at 0 Hit Points.";
    return "";
}

// Board: hover / click while a spell waits for targets
private void spellHover(double x, double y) {
    SpellCast c = spellTargeting;
    if (c == null || !c.def.area()) return;
    CombatSpells.Def d = c.def;
    Tok t = c.caster;
    int w = model.width, h = model.height;
    c.areaOk = true;
    c.areaWhy = "";
    double mx = t.x + t.size / 2.0, my = t.y + t.size / 2.0;
    switch (d.target) {
        case CombatSpells.CONE: {
            double ang = Math.atan2(y - my, x - mx);
            c.areaCells = CombatSpells.cone(t.x, t.y, t.size, ang, d.sizeAt(c.scale), w, h);
            c.ox = mx;
            c.oy = my;
            break;
        }
        case CombatSpells.CUBE_SELF: {
            int dir = CombatSpells.dir8(Math.atan2(y - my, x - mx));
            c.areaCells = CombatSpells.cubeFromSelf(t.x, t.y, t.size, dir, d.sizeAt(c.scale), w, h);
            c.ox = mx;
            c.oy = my;
            break;
        }
        case CombatSpells.SPHERE: {
            double px = Math.round(x), py = Math.round(y);
            c.areaCells = CombatSpells.sphere(px, py, d.sizeAt(c.scale), w, h);
            c.ox = px;
            c.oy = py;
            double gx = Math.max(0, Math.max(t.x - px, px - (t.x + t.size))), gy = Math.max(0, Math.max(t.y - py, py - (t.y + t.size)));
            int dist = (int) Math.round(Math.max(gx, gy) * 5);
            if (dist > d.range) { c.areaOk = false; c.areaWhy = "The center is out of range (" + dist + " ft.; " + d.range + " ft.)."; }
            else if (Lighting.sight(model, mx, my, px, py)[0] == 1) { c.areaOk = false; c.areaWhy = "No line of sight to that point."; }
            break;
        }
        default: { // SQUARE
            int n = Math.max(1, d.sizeAt(c.scale) / 5);
            int x0 = (int) Math.floor(x - n / 2.0 + (n % 2 == 1 ? 0.5 : 0)), y0 = (int) Math.floor(y - n / 2.0 + (n % 2 == 1 ? 0.5 : 0));
            x0 = Math.max(0, Math.min(w - n, x0));
            y0 = Math.max(0, Math.min(h - n, y0));
            c.areaCells = CombatSpells.square(x0, y0, n * 5, w, h);
            c.ox = x0 + n / 2.0;
            c.oy = y0 + n / 2.0;
            int gx = Math.max(0, Math.max(x0 - (t.x + t.size - 1), t.x - (x0 + n - 1))), gy = Math.max(0, Math.max(y0 - (t.y + t.size - 1), t.y - (y0 + n - 1)));
            int dist = Math.max(gx, gy) * 5;
            if (dist > d.range) { c.areaOk = false; c.areaWhy = "Out of range (" + dist + " ft.; " + d.range + " ft.)."; }
            else if (Lighting.sight(model, mx, my, c.ox, c.oy)[0] == 1) { c.areaOk = false; c.areaWhy = "No line of sight to that area."; }
        }
    }
    List<Tok> in = areaTargets(c);
    setStatus(c.areaOk ? d.name + ": " + in.size() + (in.size() == 1 ? " creature" : " creatures") + " in the area. Click to cast, Esc to cancel." : d.name + ": " + c.areaWhy);
}

// Creatures with any square in the area, and no Total Cover from its origin
private List<Tok> areaTargets(SpellCast c) {
    List<Tok> out = new ArrayList<>();
    for (Tok o : tokens) {
        if (OBJ.equals(o.kind)) continue;
        if (o == c.caster && (CombatSpells.CONE.equals(c.def.target) || CombatSpells.CUBE_SELF.equals(c.def.target) || "Entangle".equals(c.def.name))) continue;
        boolean in = false;
        for (int oy = 0; oy < o.size && !in; oy++) for (int ox = 0; ox < o.size && !in; ox++) if (c.areaCells.contains((o.y + oy) * model.width + o.x + ox)) in = true;
        if (!in) continue;
        if (Lighting.sight(model, c.ox, c.oy, o.x + o.size / 2.0, o.y + o.size / 2.0)[0] == 1) continue;
        out.add(o);
    }
    return out;
}

private void spellClick(double x, double y, Tok clicked) {
    SpellCast c = spellTargeting;
    if (c.def.area()) {
        spellHover(x, y);
        if (!c.areaOk) {
            setStatus(c.def.name + ": " + c.areaWhy);
            return;
        }
        resolveSpell(c, areaTargets(c));
        return;
    }
    if (clicked == null) {
        setStatus(spellPrompt(c));
        return;
    }
    String why = spellTargetProblem(c, clicked);
    if (!why.isEmpty()) {
        setStatus(clicked.label + ": " + why);
        return;
    }
    if (c.moveMark) { // moving Hex / Hunter's Mark (or a homebrew mark)
        spellTargeting = null;
        CombatSpells.Effect old = null;
        Tok holder = null;
        for (Map.Entry<CombatSpells.Effect, Tok> en : marksBy(c.caster).entrySet()) {
            if (en.getKey().spell.equals(c.def.name)) {
                old = en.getKey();
                holder = en.getValue();
            }
        }
        if (old != null && holder != null) holder.effects.remove(old);
        CombatSpells.Effect e = old != null ? old : templateEffect(c, clicked);
        e.conc = true;
        clicked.effects.add(e);
        bonusAttackUsed = true;
        setStatus(c.caster.label + " moves " + c.def.name + " to " + clicked.label + " (Bonus Action).");
        persistSoon();
        refreshAll();
        return;
    }
    if (CombatSpells.MULTI.equals(c.def.target)) {
        if (c.picked.contains(clicked)) c.picked.remove(clicked);
        else if (c.picked.size() < c.def.targetsAt(c.scale)) c.picked.add(clicked);
        if (c.picked.size() >= c.def.targetsAt(c.scale)) {
            resolveSpell(c, new ArrayList<>(c.picked));
            return;
        }
        setStatus(spellPrompt(c));
        refreshSide();
        board.repaint();
        return;
    }
    resolveSpell(c, new ArrayList<>(Collections.singletonList(clicked)));
}

// Targets chosen: pay for the spell (once) and resolve it
private void resolveSpell(SpellCast c, List<Tok> targets) {
    spellTargeting = null;
    if (!c.spent) {
        c.refund = spendSpell(c.caster, c.known, c.pick);
        c.spent = true;
    }
    if (!c.def.area() || (c.ox == 0 && c.oy == 0)) {
        c.ox = c.caster.x + c.caster.size / 2.0;
        c.oy = c.caster.y + c.caster.size / 2.0;
    }
    refreshAll();
    switch (c.def.mode) {
        case CombatSpells.ATTACK:
            spellAttack(c, targets.isEmpty() ? null : targets.get(0));
            break;
        case CombatSpells.SAVE:
        case CombatSpells.AUTO: {
            makeZone(c);
            SaveSpec s = null;
            if ("Toll the Dead".equals(c.def.name) && !targets.isEmpty() && targets.get(0).hp < targets.get(0).maxHp) {
                s = saveSpecOf(c);
                s.sides = 12;
                s.note = targets.get(0).label + " is missing Hit Points: d12s instead of d8s.";
            }
            resolveSave(c, targets, c.ox, c.oy, s);
            break;
        }
        case CombatSpells.DARTS:
            resolveDarts(c, targets);
            break;
        case CombatSpells.HEAL:
            resolveHeal(c, targets);
            break;
        case CombatSpells.BUFF:
            resolveBuff(c, targets);
            break;
        default:
            resolveUtility(c);
    }
}

private void makeZone(SpellCast c) {
    String n = c.def.name;
    if (!"Entangle".equals(n) && !"Grease".equals(n) && !"Fog Cloud".equals(n)) return;
    CombatSpells.Zone z = new CombatSpells.Zone();
    z.spell = n;
    z.caster = c.caster.uid;
    z.cells = new LinkedHashSet<>(c.areaCells);
    z.conc = c.spell.concentration;
    z.casterStarts = "Fog Cloud".equals(n) ? -1 : 10; // Fog Cloud: 1 hour (until concentration ends)
    zones.add(z);
    if (moveMode) computeReach();
}

// ---------------- spell attacks ----------------
private WeaponRules.Attack spellAttackFor(SpellCast c) {
    WeaponRules.Attack a = new WeaponRules.Attack();
    CombatSpells.Def d = c.def;
    int total = d.targetsAt(c.scale);
    a.name = d.name + (total > 1 ? " (" + ("Eldritch Blast".equals(d.name) ? "beam " : "blast ") + c.blastNo + " of " + total + ")" : c.leapFrom != null ? " (leap)" : "");
    a.toHit = c.atkBonus;
    // Eldritch Blast and Spellfire Flare scale by beams / blasts, not dice
    a.diceCount = d.targetsPerLevel > 0 && CombatSpells.ATTACK.equals(d.mode) ? d.dice : d.diceAt(c.scale);
    a.diceSides = d.sides;
    a.damageBonus = d.bonusAt(c.scale) + (d.addMod ? c.mod : 0);
    a.damageType = d.type.isEmpty() ? (c.choice.isEmpty() ? "Force" : c.choice) : d.type;
    a.melee = d.meleeAttack;
    a.ranged = !d.meleeAttack;
    a.reach = d.meleeAttack ? d.reach : 5;
    a.rangeNormal = d.meleeAttack ? 0 : d.range;
    a.rangeLong = a.rangeNormal; // spells have no long range
    a.abilityMod = c.mod;
    a.source = c.source;
    return a;
}

private static boolean d0melee(SpellCast c) {
    return c.def != null && c.def.meleeAttack;
}

private void spellAttack(SpellCast c, Tok target) {
    if (target == null) return;
    WeaponRules.Attack a = spellAttackFor(c);
    TargetCheck tc = checkTarget(c.caster, target, a);
    tc.ok = true;
    tc.cast = c;
    for (CombatSpells.Effect e : c.caster.effects) {
        if (e.feature && e.advSpellAtk && featureCovers(e, c.known)) { // older saves: Innate Sorcery stored on the effect
            tc.advantage = true;
            tc.notes.add(e.spell + ": Advantage on this spell attack roll.");
            break;
        }
    }
    FeatureRuntime.RollMods sm = FeatureRuntime.spellAttackMods(c.caster, target, a, c.source, !d0melee(c));
    if (sm.adv) { tc.advantage = true; tc.notes.add(String.join(", ", sm.why) + "."); }
    if (sm.dis) tc.disadvantage = true;
    if (c.leapFrom != null) tc.notes.add(0, "Leaping from " + c.leapFrom.label + " (" + distanceFt(c.leapFrom, target) + " ft.).");
    showAttackRoll(board, c.caster, target, a, tc, false);
}

// After a spell attack's roll closes: on-hit riders and follow-up attacks
private void afterSpellAttack(SpellCast c, Tok att, Tok target, boolean hit, boolean made, int[] mainDice) {
    String n = c.def.name;
    c.refund = null; // the spell is cast: later blasts / leaps can't refund its slot
    if ("Produce Flame".equals(n)) {
        CombatSpells.Effect pf = CombatSpells.find(att.effects, "Produce Flame");
        if (pf != null) removeEffect(att, pf);
    }
    boolean multi = CombatSpells.ATTACK.equals(c.def.mode) && c.def.targetsAt(c.scale) > 1;
    if (multi && --c.blastsLeft > 0) { // more beams / blasts: pick the next target
        c.blastNo++;
        spellTargeting = c;
        setStatus(spellPrompt(c));
    }
    if (!made) {
        if ("Witch Bolt".equals(n)) endConcentration(att, "the bolt was lost");
        return;
    }
    if (hit && "Guiding Bolt".equals(n)) {
        CombatSpells.Effect e = effectFor(c, target);
        e.casterEnds = c.ownTurn ? 2 : 1; // until the end of your next turn
        addEffect(target, e);
    }
    if ("Witch Bolt".equals(n)) {
        if (hit) {
            CombatSpells.Effect e = effectFor(c, target);
            e.conc = true;
            e.choice = turnKey(); // can't sustain on the turn it was cast
            addEffect(target, e);
        } else endConcentration(att, "the bolt missed");
    }
    if (hit && "Thorn Whip".equals(n) && target.size <= 2 && !target.down()) {
        int moved = pushAway(att, target, 10, true);
        if (moved > 0) note(target.label + " is pulled " + moved + " ft toward " + att.label + ".");
    }
    if (hit && c.def.lasting() && !target.down() && !"Witch Bolt".equals(n)) addEffect(target, templateEffect(c, target));
    if ("Ice Knife".equals(n)) {
        List<Tok> hitBy = new ArrayList<>();
        hitBy.add(target);
        for (Tok o : tokens) if (o != target && !OBJ.equals(o.kind) && distanceFt(target, o) <= 5) hitBy.add(o);
        SaveSpec s = new SaveSpec();
        s.ability = "DEX";
        s.half = false;
        s.count = 2 + c.scale;
        s.sides = 6;
        s.type = "Cold";
        s.title = "Ice Knife: Explosion";
        s.note = "Hit or miss, the shard explodes: " + target.label + " and each creature within 5 ft. of it make a DEX save or take " + s.count + "d6 Cold damage.";
        prompts.add(() -> resolveSave(c, hitBy, target.x + target.size / 2.0, target.y + target.size / 2.0, s));
    }
    if ("Chromatic Orb".equals(n)) {
        c.struck.add(target);
        boolean dupes = false;
        Set<Integer> seen = new HashSet<>();
        for (int v : mainDice) if (!seen.add(v)) dupes = true;
        if (hit && dupes && c.leapsLeft > 0) {
            prompts.add(() -> App.showConfirmOverlay(board, "Chromatic Orb Leaps", "Two of the d8s rolled the same number: the orb can leap to a different creature within 30 ft. of "
                    + target.label + " (new attack roll). Leaps left: " + c.leapsLeft + ".", "Pick a Target", () -> {
                c.leapsLeft--;
                c.leapFrom = target;
                spellTargeting = c;
                setStatus(spellPrompt(c));
                refreshSide();
                board.repaint();
            }));
        }
    }
}

// ---------------- saving-throw spells ----------------
static final class SaveSpec {
    String title = "", ability = "", type = "", note = "";
    boolean half;
    int count, sides, bonus;
}

private SaveSpec saveSpecOf(SpellCast c) {
    SaveSpec s = new SaveSpec();
    CombatSpells.Def d = c.def;
    s.title = d.name;
    s.ability = CombatSpells.AUTO.equals(d.mode) ? "" : d.save;
    s.half = d.half;
    boolean smiteNoDamage = CombatSpells.SMITE.equals(d.mode) && !"Hail of Thorns".equals(d.name) && !(d.custom && d.half);
    s.count = smiteNoDamage ? 0 : d.diceAt(c.scale);
    s.sides = d.sides;
    s.bonus = smiteNoDamage ? 0 : d.bonusAt(c.scale) + (d.addMod ? c.mod : 0);
    s.type = d.type.isEmpty() ? c.choice : d.type;
    s.note = d.how;
    // class features: + damage on this spell (Potent Spellcasting, Empowered Evocation, Elemental Affinity...)
    if (s.count > 0 || s.bonus > 0) {
        List<String> bw = new ArrayList<>();
        int fb = FeatureRuntime.damageBonus(c.caster, null, null, true, c.spell.level == 0, d.name, c.source, s.type, bw);
        if (fb != 0) {
            s.bonus += fb;
            s.note = (s.note.isEmpty() ? "" : s.note + " ") + "(" + String.join(", ", bw) + ")";
        }
    }
    return s;
}

private SaveSpec saveSpecNoDamage(SpellCast c) {
    SaveSpec s = saveSpecOf(c);
    s.count = 0;
    s.bonus = 0;
    return s;
}

private CombatSpells.Effect effectFor(SpellCast c, Tok target) {
    CombatSpells.Effect e = new CombatSpells.Effect();
    e.spell = c.def.name;
    e.caster = c.caster.uid;
    e.slot = c.slot;
    e.dc = c.dc;
    e.choice = c.choice;
    e.castRound = round;
    e.conc = c.spell.concentration;
    return e;
}

// The spell's lasting-effect template as an Effect on `target` (conditions, duration, AC / Speed, dice, marks...)
private CombatSpells.Effect templateEffect(SpellCast c, Tok target) {
    CombatSpells.Def d = c.def;
    CombatSpells.Effect e = effectFor(c, target);
    e.copyTemplate(d);
    e.conds.addAll(d.conds);
    switch (d.dur) {
        case CombatSpells.DUR_CASTER_END: e.casterEnds = c.ownTurn ? 2 : 1; break;
        case CombatSpells.DUR_CASTER_START: e.casterStarts = 1; break;
        case CombatSpells.DUR_OWN_START: e.ownStarts = 1; break;
        case CombatSpells.DUR_OWN_END: e.ownEnds = 1; break;
        default: {
            int r = roundsFor(c.spell.duration);
            if (r > 0) e.casterStarts = r;
            else if (r == 0 && !e.conc) e.casterEnds = c.ownTurn ? 2 : 1; // instantaneous spell with a lingering effect
        }
    }
    if (d.endSave && !d.save.isEmpty()) e.endSave = d.save;
    if (d.dotDice > 0) {
        e.dotDice = d.dotDice;
        e.dotSides = d.dotSides;
        e.dotType = d.dotType;
        if (d.dotSave && !d.save.isEmpty()) e.startSave = d.save;
    }
    return e;
}

// Saving throws for every target, one shared damage roll, then damage (half on a success where the spell says so)
// and the spell's effect on each failure
// Creatures a caster can spare from its own spell (Careful Spell, Sculpt Spells: their number may grow with the slot)
private int spareCount(SpellCast c) {
    int saved = ClassFeatures.ctxSlot;
    ClassFeatures.ctxSlot = c.slot;
    try {
        return FeatureRuntime.autoSaves(c.caster, c.def.name);
    } finally {
        ClassFeatures.ctxSlot = saved;
    }
}

private void resolveSave(SpellCast c, List<Tok> targets, double ox, double oy, SaveSpec spec) {
    SaveSpec s = spec != null ? spec : saveSpecOf(c);
    List<SaveRoll> rows = new ArrayList<>();
    int[] spared = {0};
    for (Tok o : targets) {
        if (o.down() && s.count == 0) continue;
        int cover = c.def.ignoreCover ? 0 : Lighting.sight(model, ox, oy, o.x + o.size / 2.0, o.y + o.size / 2.0)[1];
        boolean adv = false;
        List<String> why = new ArrayList<>();
        if ("Charm Person".equals(c.def.name) && o.team != c.caster.team) { adv = true; why.add("you're fighting it: Advantage"); }
        if ("Ensnaring Strike".equals(c.def.name) && o.size >= 2) { adv = true; why.add("Large or larger: Advantage"); }
        SaveRoll r = rollSave(o, s.ability, c.dc, cover, adv, false, c.caster, "save");
        r.why.addAll(0, why);
        // class features: allies the caster spares (Careful Spell, Sculpt Spells) succeed and take no damage
        if (!s.ability.isEmpty() && o != c.caster && c.caster.team >= 0 && o.team == c.caster.team && spared[0] < spareCount(c)) {
            spared[0]++;
            r.autoSucceed = true;
            r.success = true;
            r.spared = true;
            r.why.add("spared by its caster");
        }
        if (!s.ability.isEmpty() && (c.caster.team < 0 || o.team != c.caster.team)) c.caster.sustained = true; // forcing an enemy's save extends Rage
        if (!s.ability.isEmpty() && (c.caster.team < 0 || o.team != c.caster.team)) FeatureRuntime.count(c.caster, FeatureSchema.V_FORCED_SAVE);
        if ("Sleep".equals(c.def.name) && CombatSpells.sleepless(o.source, PC.equals(o.kind))) {
            r.autoSucceed = true;
            r.success = true;
            r.why.add("doesn't sleep");
        }
        if ("Friends".equals(c.def.name) && o.team >= 0 && o.team != c.caster.team) {
            r.autoSucceed = true;
            r.success = true;
            r.why.add("you're fighting it");
        }
        if (c.def.choose) r.include = o.team < 0 || o.team != c.caster.team; // creatures of your choice: enemies preselected
        rows.add(r);
    }
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    boolean auto = s.ability.isEmpty();
    JLabel head = new JLabel("<html><div style='width:540px'><b>" + App.escapeHtml(c.caster.label) + "</b> casts <b>" + App.escapeHtml(c.def.name) + "</b>"
            + App.escapeHtml(c.levelText()) + (s.title.equals(c.def.name) ? "" : ": " + App.escapeHtml(s.title))
            + (auto ? "." : ". " + s.ability + " save DC " + c.dc + ".") + "<br><span style='color:#aaa5a0'>" + App.escapeHtml(s.note) + "</span></div></html>");
    head.setForeground(App.TEXT_LIGHT);
    head.setFont(new Font("SansSerif", Font.PLAIN, 13));
    head.setAlignmentX(Component.LEFT_ALIGNMENT);
    App.clickable(head, () -> App.showSpellOverlay(head, c.spell, c.def.name, c.source, false));
    body.add(head);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    body.add(sectionCaption(auto ? "TARGETS" : "SAVING THROWS"));
    if (rows.isEmpty()) body.add(muted("No creatures are affected." + (c.def.area() ? " The area still takes effect." : "")));
    int[][] dice = {new int[0]};
    int[] total = {-1};
    boolean[] own = {false};
    JLabel dmgLbl = new JLabel(" ");
    Runnable[] render = new Runnable[1];
    Runnable roll = () -> {
        dice[0] = WeaponRules.rollDice(rng, s.count, s.sides, false);
        int sum = s.bonus;
        for (int v : dice[0]) sum += v;
        total[0] = Math.max(0, sum);
        own[0] = false;
    };
    for (SaveRoll r : rows) {
        body.add(saveRow(r, true, () -> render[0].run()));
        body.add(Box.createRigidArea(new Dimension(0, 3)));
    }
    if (s.count > 0 || s.bonus > 0) {
        body.add(Box.createRigidArea(new Dimension(0, 8)));
        body.add(sectionCaption("DAMAGE: " + WeaponData.diceText(s.count, s.sides, s.bonus) + " " + s.type.toUpperCase()
                + (auto ? "" : s.half ? " · half on a success" : " · none on a success")));
        dmgLbl.setFont(new Font("SansSerif", Font.BOLD, 14));
        dmgLbl.setForeground(App.TEXT_LIGHT);
        dmgLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(dmgLbl);
        JPanel dr = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        dr.setOpaque(false);
        dr.setAlignmentX(Component.LEFT_ALIGNMENT);
        JButton rd = Tokens.smallButton("🎲 Reroll", "Roll the damage again (everyone takes the same roll)");
        rd.addActionListener(e -> {
            roll.run();
            render[0].run();
        });
        JSpinner ownSp = new JSpinner(new SpinnerNumberModel(0, 0, 999, 1));
        ownSp.setPreferredSize(new Dimension(64, 28));
        styleSpinner(ownSp);
        JButton useOwn = Tokens.smallButton("Use total", "Replace the damage with your own roll");
        useOwn.addActionListener(e -> {
            commit(ownSp);
            total[0] = (Integer) ownSp.getValue();
            own[0] = true;
            render[0].run();
        });
        dr.add(rd);
        dr.add(muted2("or set:"));
        dr.add(ownSp);
        dr.add(useOwn);
        body.add(dr);
        roll.run();
    }
    body.add(Box.createRigidArea(new Dimension(0, 12)));
    JPanel foot = new JPanel(new BorderLayout());
    foot.setOpaque(false);
    foot.setAlignmentX(Component.LEFT_ALIGNMENT);
    boolean mainCast = c.refund != null && (spec == null || "Toll the Dead".equals(c.def.name));
    JButton undo = App.overlayButton("Undo Spell", false);
    undo.setToolTipText("Take the spell back: its slot and action are refunded");
    JButton done = App.overlayButton("Done: Apply", true);
    foot.add(mainCast ? undo : new JLabel(), BorderLayout.WEST);
    foot.add(done, BorderLayout.EAST);
    body.add(foot);
    boolean[] finished = {false};
    Runnable[] close = new Runnable[1];
    Runnable apply = () -> {
        if (finished[0]) return;
        finished[0] = true;
        c.refund = null;
        List<String> out = new ArrayList<>();
        for (SaveRoll r : rows) {
            if (!r.include) continue;
            Tok o = r.who;
            boolean failed = !r.success;
            String part = o.label + (r.noSave ? " is hit" : failed ? " fails" : " saves");
            if ((s.count > 0 || s.bonus > 0) && total[0] > 0) {
                // half / none on a success, then class features (Evasion); a spared creature takes none
                int dmg = r.spared ? 0 : r.noSave ? total[0] : FeatureRuntime.saveDamage(o, s.ability, total[0], !failed, s.half, c.caster);
                int taken = DamageRules.apply(dmg, s.type, o.damageMods());
                if (taken > 0) dealDamage(o, taken, c.caster, false);
                part += " (" + taken + (s.type.isEmpty() ? "" : " " + s.type.toLowerCase()) + (o.down() ? ", down" : "") + ")";
            }
            out.add(part);
            if (!o.down() || "Sleep".equals(c.def.name)) applySaveOutcome(c, o, failed, s);
        }
        setStatus(c.caster.label + "'s " + s.title + ": " + (out.isEmpty() ? "no creatures affected." : String.join("; ", out) + "."));
        persistSoon();
        refreshAll();
    };
    undo.addActionListener(e -> {
        if (finished[0]) return;
        finished[0] = true;
        if (c.refund != null) c.refund.run();
        zones.removeIf(z -> z.caster.equals(c.caster.uid) && z.spell.equals(c.def.name) && z.cells.equals(c.areaCells));
        close[0].run();
        setStatus(c.def.name + " undone.");
        persistSoon();
        refreshAll();
    });
    done.addActionListener(e -> close[0].run());
    render[0] = () -> {
        if (s.count > 0 || s.bonus > 0) {
            StringBuilder sb = new StringBuilder();
            for (int v : dice[0]) sb.append(sb.length() == 0 ? "" : " + ").append(v);
            dmgLbl.setText(own[0] ? total[0] + " " + s.type.toLowerCase() + " damage (your roll)" : "[" + sb + "]" + (s.bonus != 0 ? " " + signedInt(s.bonus) : "") + " = " + total[0]
                    + " " + s.type.toLowerCase() + (s.half && !auto ? "  ·  on a success: " + total[0] / 2 : ""));
        }
        int n = 0;
        for (SaveRoll r : rows) if (r.include && !r.success) n++;
        done.setText(auto ? "Done: Apply" : "Done: Apply (" + n + " failed)");
        body.revalidate();
        body.repaint();
    };
    render[0].run();
    JScrollPane sp = new JScrollPane(body);
    App.applyDarkScrollBar(sp);
    sp.setBorder(null);
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    sp.setPreferredSize(new Dimension(680, Math.min(560, body.getPreferredSize().height + 16)));
    close[0] = App.showSheetOverlay(board, s.title, sp, done, () -> {
        apply.run(); // closing applies what's shown (use Undo Spell to take it back)
        flushPrompts();
    });
}

// What failing (or passing) a spell's save does, beyond damage. Named spells have their own rules; everything else
// (homebrew included) applies the spell's lasting-effect template on a failure.
private void applySaveOutcome(SpellCast c, Tok o, boolean failed, SaveSpec s) {
    String n = c.def.name;
    if ("Ice Knife: Explosion".equals(s.title)) return;
    CombatSpells.Effect e = effectFor(c, o);
    switch (n) {
        case "Compelled Duel":
            if (failed) { e.casterStarts = 10; addEffect(o, e); }
            break;
        case "Command":
            if (failed) { e.ownEnds = 1; addEffect(o, e); }
            break;
        case "Dissonant Whispers":
            if (failed && o.hasReaction()) {
                o.reactionsUsed++;
                note(o.label + " uses its Reaction to flee from " + c.caster.label + " as far as its Speed allows: drag its token away (this movement can provoke opportunity attacks).");
            } else if (failed) note(o.label + " has no Reaction left, so it doesn't flee.");
            break;
        case "Grease":
            if (failed && !hasCond(o, "Prone")) o.conditions.add("Prone");
            break;
        case "Sleep":
            if (failed) { e.casterStarts = 10; e.ownEnds = 1; e.phase = 0; e.conds.add("Incapacitated"); addEffect(o, e); }
            break;
        case "Tasha's Hideous Laughter":
            if (failed) {
                // Prone stays after the spell ends (it just can't stand up while laughing); Incapacitated ends with it
                if (!hasCond(o, "Prone")) o.conditions.add("Prone");
                e.casterStarts = 10;
                e.endSave = "WIS";
                e.conds.add("Incapacitated");
                addEffect(o, e);
            }
            break;
        case "Thunderwave":
        case "Thunderous Smite":
            if (failed) {
                int moved = pushAway(c.caster, o, 10, false);
                if ("Thunderous Smite".equals(n) && !hasCond(o, "Prone")) o.conditions.add("Prone");
                note(o.label + " is pushed " + moved + " ft" + (moved < 10 ? " (blocked)" : "") + ("Thunderous Smite".equals(n) ? " and knocked Prone." : "."));
            }
            break;
        case "Wrathful Smite":
            if (failed) { e.casterStarts = 10; e.endSave = "WIS"; e.conds.add("Frightened"); addEffect(o, e); }
            break;
        case "Ensnaring Strike":
            if (failed) {
                e.casterStarts = 10;
                e.dotDice = c.def.diceAt(c.scale);
                e.dotSides = 6;
                e.dotType = "Piercing";
                e.conds.add("Restrained");
                addEffect(o, e);
                note(o.label + " is Restrained by thorny vines (Ensnaring Strike): " + e.dotDice + "d6 Piercing at the start of each of its turns.");
            } else endConcentration(c.caster, o.label + " succeeded on the save");
            break;
        case "Wardaway":
            if (failed) { e.ownEnds = 1; addEffect(o, e); }
            break;
        case "Hellish Rebuke":
        case "Hail of Thorns":
            break;
        default:
            if (failed && c.def.lasting()) addEffect(o, templateEffect(c, o));
    }
}

// Pushes `t` straight away from `from` (or pulls it toward `from`) up to `feet`, stopping at walls, closed doors,
// other creatures, and (pulling) when it reaches `from`
private int pushAway(Tok from, Tok t, int feet, boolean toward) {
    double dx = (t.x + t.size / 2.0) - (from.x + from.size / 2.0), dy = (t.y + t.size / 2.0) - (from.y + from.size / 2.0);
    if (toward) {
        dx = -dx;
        dy = -dy;
    }
    int sx = Math.abs(dx) < 0.25 ? 0 : (int) Math.signum(dx), sy = Math.abs(dy) < 0.25 ? 0 : (int) Math.signum(dy);
    if (Math.abs(dx) > 2.4 * Math.abs(dy)) sy = 0;
    if (Math.abs(dy) > 2.4 * Math.abs(dx)) sx = 0;
    if (sx == 0 && sy == 0) return 0;
    int moved = 0;
    for (int i = 0; i < feet / 5; i++) {
        if (toward && distanceFt(from, t) <= 5) break;
        int nx = t.x + sx, ny = t.y + sy;
        if (nx < 0 || ny < 0 || nx + t.size > model.width || ny + t.size > model.height) break;
        if (!canStep(t, t.x, t.y, sx, sy) || !fits(t, t.size, nx, ny, true)) break;
        t.x = nx;
        t.y = ny;
        moved += 5;
    }
    if (moved > 0 && moveMode) computeReach();
    return moved;
}

// ---------------- healing ----------------
private void resolveHeal(SpellCast c, List<Tok> targets) {
    if (targets.isEmpty()) return;
    Tok o = targets.get(0);
    int count = c.def.diceAt(c.scale);
    // class features on healing spells (FeatureRuntime "Healing Roll"): + slot level (Disciple of Life), dice at maximum (Supreme Healing)
    FeatureRuntime.Event hev = new FeatureRuntime.Event(FeatureSchema.A_HP_CHANGE).by(c.caster).at(o);
    hev.kind = "heal";
    hev.spell = true;
    hev.spellName = c.def.name;
    hev.spellSource = c.source == null ? "" : c.source;
    hev.spellLevel = c.pick != null && (c.pick.free || c.pick.atWill) ? 0 : c.slot;
    int savedSlot = ClassFeatures.ctxSlot;
    ClassFeatures.ctxSlot = hev.spellLevel;
    FeatureRuntime.RollMods hm = c.spell.level == 0 || hev.spellLevel == 0 ? new FeatureRuntime.RollMods() : FeatureRuntime.rollMods(c.caster, o, hev);
    ClassFeatures.ctxSlot = savedSlot;
    int bonus = c.def.bonusAt(c.scale) + (c.def.addMod ? c.mod : 0) + hm.flat;
    int[][] dice = {new int[0]};
    int[] total = {0};
    boolean[] own = {false}, finished = {false};
    Runnable roll = () -> {
        dice[0] = WeaponRules.rollDice(rng, count, c.def.sides, false);
        if (hm.maxDice) Arrays.fill(dice[0], c.def.sides);
        int s = bonus;
        for (int v : dice[0]) s += v;
        total[0] = Math.max(0, s);
        own[0] = false;
    };
    roll.run();
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    JLabel head = new JLabel("<html><div style='width:420px'><b>" + App.escapeHtml(c.caster.label) + "</b> casts <b>" + App.escapeHtml(c.def.name) + "</b>"
            + App.escapeHtml(c.levelText()) + " on <b>" + App.escapeHtml(o.label) + "</b> (" + o.hp + " / " + o.maxHp + " HP): "
            + WeaponData.diceText(count, c.def.sides, bonus) + " Hit Points.</div></html>");
    head.setForeground(App.TEXT_LIGHT);
    head.setFont(new Font("SansSerif", Font.PLAIN, 13));
    head.setAlignmentX(Component.LEFT_ALIGNMENT);
    App.clickable(head, () -> App.showSpellOverlay(head, c.spell, c.def.name, c.source, false));
    body.add(head);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JLabel res = new JLabel();
    res.setFont(new Font("SansSerif", Font.BOLD, 16));
    res.setForeground(FREE_COLOR);
    res.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(res);
    Runnable render = () -> {
        StringBuilder sb = new StringBuilder();
        for (int v : dice[0]) sb.append(sb.length() == 0 ? "" : " + ").append(v);
        res.setText(own[0] ? "Heals " + total[0] + " HP (your roll)" : "[" + sb + "] " + signedInt(bonus) + " = heals " + total[0] + " HP");
    };
    render.run();
    JPanel rr = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 6));
    rr.setOpaque(false);
    rr.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton re = Tokens.smallButton("🎲 Reroll", "Roll the healing again");
    re.addActionListener(e -> {
        roll.run();
        render.run();
    });
    JSpinner ownSp = new JSpinner(new SpinnerNumberModel(total[0], 0, 999, 1));
    ownSp.setPreferredSize(new Dimension(64, 28));
    styleSpinner(ownSp);
    JButton useOwn = Tokens.smallButton("Use total", "Replace the healing with your own roll");
    useOwn.addActionListener(e -> {
        commit(ownSp);
        total[0] = (Integer) ownSp.getValue();
        own[0] = true;
        render.run();
    });
    rr.add(re);
    rr.add(muted2("or set:"));
    rr.add(ownSp);
    rr.add(useOwn);
    body.add(rr);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JPanel foot = new JPanel(new BorderLayout());
    foot.setOpaque(false);
    foot.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton undo = App.overlayButton("Undo Spell", false);
    JButton done = App.overlayButton("Done: Heal", true);
    foot.add(undo, BorderLayout.WEST);
    foot.add(done, BorderLayout.EAST);
    body.add(foot);
    Runnable[] close = new Runnable[1];
    undo.addActionListener(e -> {
        finished[0] = true;
        if (c.refund != null) c.refund.run();
        close[0].run();
        setStatus(c.def.name + " undone.");
        refreshAll();
    });
    done.addActionListener(e -> close[0].run());
    close[0] = App.showSheetOverlay(board, c.def.name, body, done, () -> {
        if (!finished[0]) {
            finished[0] = true;
            int got = healTok(o, total[0]);
            setStatus(c.caster.label + " casts " + c.def.name + ": " + o.label + " regains " + got + " HP (" + o.hp + " / " + o.maxHp + ").");
            persistSoon();
            refreshAll();
        }
        flushPrompts();
    });
}

// ---------------- Magic Missile ----------------
private void resolveDarts(SpellCast c, List<Tok> targets) {
    if (targets.isEmpty()) return;
    int darts = c.def.targetsAt(c.scale);
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    JLabel head = new JLabel("<html><div style='width:460px'><b>" + App.escapeHtml(c.caster.label) + "</b> casts <b>Magic Missile</b>" + App.escapeHtml(c.levelText())
            + ": " + darts + " darts, each hitting automatically for 1d4 + 1 Force damage. Split them between the targets.</div></html>");
    head.setForeground(App.TEXT_LIGHT);
    head.setFont(new Font("SansSerif", Font.PLAIN, 13));
    head.setAlignmentX(Component.LEFT_ALIGNMENT);
    App.clickable(head, () -> App.showSpellOverlay(head, c.spell, c.def.name, c.source, false));
    body.add(head);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    Map<Tok, JSpinner> counts = new LinkedHashMap<>();
    Map<Tok, Boolean> shielded = new LinkedHashMap<>();
    JLabel sumLbl = muted("");
    Runnable[] render = new Runnable[1];
    for (int i = 0; i < targets.size(); i++) {
        Tok o = targets.get(i);
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.add(new Tokens.Preview(o.style, o.label, 26, teamColor(o.team)));
        JLabel nl = new JLabel(o.label + "  ·  " + o.hp + " / " + o.maxHp + " HP");
        nl.setForeground(App.TEXT_LIGHT);
        nl.setPreferredSize(new Dimension(200, 24));
        row.add(nl);
        int share = darts / targets.size() + (i < darts % targets.size() ? 1 : 0);
        JSpinner sp = new JSpinner(new SpinnerNumberModel(share, 0, darts, 1));
        sp.setPreferredSize(new Dimension(56, 28));
        styleSpinner(sp);
        sp.addChangeListener(e -> render[0].run());
        counts.put(o, sp);
        row.add(muted2("darts"));
        row.add(sp);
        shielded.put(o, false);
        if (canCastReaction(o, "Shield")) {
            JButton sh = economyButton("Shield", REACTION_COLOR, o.label + " casts Shield (Reaction): no damage from Magic Missile, +5 AC until its next turn");
            sh.addActionListener(e -> {
                castShield(o);
                shielded.put(o, true);
                sh.setEnabled(false);
                sh.setText("Shielded");
                render[0].run();
            });
            row.add(sh);
        }
        body.add(row);
    }
    body.add(sumLbl);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JPanel foot = new JPanel(new BorderLayout());
    foot.setOpaque(false);
    foot.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton undo = App.overlayButton("Undo Spell", false);
    JButton done = App.overlayButton("Done: Roll & Apply", true);
    foot.add(undo, BorderLayout.WEST);
    foot.add(done, BorderLayout.EAST);
    body.add(foot);
    boolean[] finished = {false};
    Runnable[] close = new Runnable[1];
    render[0] = () -> {
        int sum = 0;
        for (JSpinner sp : counts.values()) sum += (Integer) sp.getValue();
        sumLbl.setText(sum + " of " + darts + " darts assigned" + (sum != darts ? " (assign exactly " + darts + ")" : "."));
        sumLbl.setForeground(sum == darts ? App.TEXT_MUTED : new Color(0xDC, 0x3C, 0x3C));
        done.setEnabled(sum == darts);
    };
    render[0].run();
    undo.addActionListener(e -> {
        finished[0] = true;
        if (c.refund != null) c.refund.run();
        close[0].run();
        setStatus("Magic Missile undone.");
        refreshAll();
    });
    done.addActionListener(e -> {
        finished[0] = true;
        List<String> out = new ArrayList<>();
        for (Map.Entry<Tok, JSpinner> en : counts.entrySet()) {
            Tok o = en.getKey();
            commit(en.getValue());
            int n = (Integer) en.getValue().getValue();
            if (n <= 0) continue;
            if (shielded.get(o) || CombatSpells.has(o.effects, "Shield")) {
                out.add(o.label + ": blocked by Shield");
                continue;
            }
            int sum = 0;
            List<Integer> each = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int v = rng.nextInt(4) + 2; // 1d4 + 1 per dart
                each.add(v);
                sum += v;
            }
            int taken = DamageRules.apply(sum, "Force", o.damageMods());
            dealDamage(o, taken, c.caster, false);
            out.add(o.label + ": " + n + " dart" + (n == 1 ? "" : "s") + " " + each + " = " + taken + " force" + (o.down() ? " (down)" : ""));
        }
        close[0].run();
        setStatus("Magic Missile: " + String.join("; ", out) + ".");
        persistSoon();
        refreshAll();
    });
    close[0] = App.showSheetOverlay(board, "Magic Missile", body, done, () -> {
        if (!finished[0]) done.doClick(); // closing applies the darts as assigned (Undo Spell takes it back)
        flushPrompts();
    });
}

// ---------------- buffs (no roll) ----------------
private void resolveBuff(SpellCast c, List<Tok> targets) {
    Tok me = c.caster;
    String n = c.def.name;
    List<String> names = new ArrayList<>();
    for (Tok o : targets) names.add(o.label);
    String who = String.join(", ", names);
    switch (n) {
        case "Armor of Agathys": {
            int amt = c.def.bonusAt(c.scale);
            me.tempHp = Math.max(me.tempHp, amt);
            CombatSpells.Effect old = CombatSpells.find(me.effects, n);
            if (old != null) removeEffect(me, old);
            CombatSpells.Effect e = effectFor(c, me);
            e.value = amt;
            addEffect(me, e);
            setStatus(me.label + " casts Armor of Agathys: " + amt + " Temporary Hit Points; melee attackers that hit take " + amt + " Cold damage.");
            break;
        }
        case "Divine Favor": {
            CombatSpells.Effect e = effectFor(c, me);
            e.casterStarts = 10;
            addEffect(me, e);
            setStatus(me.label + " casts Divine Favor: weapon hits deal +1d4 Radiant damage for 1 minute.");
            break;
        }
        case "Expeditious Retreat": {
            CombatSpells.Effect e = effectFor(c, me);
            e.casterStarts = 100;
            addEffect(me, e);
            moveLeft += me.speed;
            if (moveMode) computeReach();
            setStatus(me.label + " casts Expeditious Retreat and Dashes: " + moveLeft + " ft. of movement left. Later turns: Dash as a Bonus Action.");
            break;
        }
        case "Goodberry":
            me.items.merge("Goodberry", 10, Integer::sum);
            setStatus(me.label + " casts Goodberry: 10 berries in its items (Use Item: Bonus Action, restores 1 HP each).");
            break;
        case "Fog Cloud":
            makeZone(c);
            setStatus(me.label + " casts Fog Cloud: the area is Heavily Obscured while it concentrates.");
            break;
        case "Produce Flame": {
            CombatSpells.Effect old = CombatSpells.find(me.effects, n);
            if (old != null) removeEffect(me, old);
            CombatSpells.Effect e = effectFor(c, me);
            e.casterStarts = 100;
            addEffect(me, e);
            setStatus(me.label + " conjures a flame (lights 20 ft.). Hurl it later with the Magic action button in the side panel.");
            break;
        }
        case "Shillelagh": {
            CombatSpells.Effect old = CombatSpells.find(me.effects, n);
            if (old != null) removeEffect(me, old);
            CombatSpells.Effect e = effectFor(c, me);
            e.casterStarts = 10;
            e.value = c.mod;
            e.slot = c.scale;
            addEffect(me, e);
            setStatus(me.label + " casts Shillelagh: Club and Quarterstaff attacks now use " + signedInt(c.mod) + " and deal "
                    + (c.scale >= 3 ? "2d6" : "1d" + (c.scale == 2 ? 12 : c.scale == 1 ? 10 : 8)) + " " + (c.choice.isEmpty() ? "" : c.choice.toLowerCase() + " ") + "damage.");
            break;
        }
        case "Spare the Dying":
            for (Tok o : targets) if (o.down() && !hasCond(o, "Stable")) o.conditions.add("Stable");
            setStatus(me.label + " casts Spare the Dying: " + who + " is Stable.");
            break;
        default: {
            List<String> extra = new ArrayList<>();
            for (Tok o : targets) {
                CombatSpells.Effect old = CombatSpells.find(o.effects, n);
                if (old != null && old.caster.equals(me.uid)) removeEffect(o, old);
                CombatSpells.Effect e = templateEffect(c, o);
                if ("Heroism".equals(n)) {
                    e.value = Math.max(0, c.mod);
                    o.conditions.removeIf("Frightened"::equalsIgnoreCase);
                }
                if (c.def.tempDice > 0 || c.def.tempBonus > 0) { // Temporary Hit Points (False Life, homebrew)
                    int[] d = WeaponRules.rollDice(rng, c.def.tempDice, c.def.tempSides, false);
                    int amt = c.def.tempBonus + c.def.tempPerLevel * c.scale + (c.def.tempMod ? c.mod : 0);
                    for (int v : d) amt += v;
                    boolean better = amt > o.tempHp;
                    o.tempHp = Math.max(o.tempHp, amt);
                    extra.add(o.label + " gains " + amt + " Temporary Hit Points" + (better ? "" : " (keeps " + o.tempHp + ": they don't stack)"));
                }
                if (c.def.lasting() || !"False Life".equals(n)) addEffect(o, e);
            }
            String choice = "Hex".equals(n) ? " (Disadvantage on " + c.choice + " checks)" : "Resistance".equals(n) ? " (" + c.choice + ")" : "";
            String mark = c.def.markDice > 0 ? " Your attack-roll hits against it deal +" + c.def.markDice + "d" + c.def.markSides + " " + c.def.markType + "." : "";
            setStatus(me.label + " casts " + n + c.levelText() + " on " + (who.isEmpty() ? "no one" : who) + choice + "." + mark
                    + (extra.isEmpty() ? "" : " " + String.join("; ", extra) + "."));
        }
    }
    persistSoon();
    refreshAll();
    flushPrompts();
}

private void resolveUtility(SpellCast c) {
    Tok me = c.caster;
    CombatSpells.Effect e = effectFor(c, me);
    int r = roundsFor(c.spell.duration);
    if (r > 0) e.casterStarts = r;
    if (r != 0) addEffect(me, e); // instantaneous spells leave nothing to track
    setStatus(me.label + " casts " + c.def.name + c.levelText() + ". " + c.def.how);
    persistSoon();
    refreshAll();
}

// Rounds a duration lasts (1 minute = 10), -1 for an hour or more, 0 for instantaneous
static int roundsFor(String duration) {
    String d = duration.replace("C ", "").toLowerCase();
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)\\s*(round|minute|hour|day)").matcher(d);
    if (!m.find()) return d.contains("until") ? -1 : 0;
    int n = Integer.parseInt(m.group(1));
    switch (m.group(2)) {
        case "round": return n;
        case "minute": return n * 10;
        default: return -1;
    }
}

// ---------------- side panel ----------------
// Targeting banner, slots, Concentration, spells in play, readied smite and ongoing spell actions
private void addSpellSection(Tok t, boolean incap) {
    boolean caster = isCaster(t);
    // a spell waiting for targets: what to do next, with Confirm / Cancel
    if (spellTargeting != null && spellTargeting.caster == t) {
        SpellCast sc = spellTargeting;
        JPanel ban = new JPanel();
        ban.setLayout(new BoxLayout(ban, BoxLayout.Y_AXIS));
        ban.setBackground(new Color(0x24, 0x2E, 0x48));
        ban.setBorder(BorderFactory.createCompoundBorder(new LineBorder(SPELL_COLOR, 1, true), new EmptyBorder(8, 10, 8, 10)));
        ban.setMaximumSize(new Dimension(400, 220));
        JLabel tl = new JLabel("<html><div style='width:270px'><b style='color:#b8d0ff'>✦ " + App.escapeHtml(sc.moveMark ? "Move " + sc.def.name : sc.def.name + sc.levelText())
                + "</b><br><span style='color:#cfcac2'>" + App.escapeHtml(spellPrompt(sc)) + "</span>"
                + (sc.picked.isEmpty() ? "" : "<br><span style='color:#d4af37'>Picked: " + App.escapeHtml(labels(sc.picked)) + "</span>") + "</div></html>");
        tl.setFont(new Font("SansSerif", Font.PLAIN, 12));
        tl.setAlignmentX(Component.LEFT_ALIGNMENT);
        ban.add(tl);
        ban.add(Box.createRigidArea(new Dimension(0, 6)));
        JPanel bb = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        bb.setOpaque(false);
        bb.setAlignmentX(Component.LEFT_ALIGNMENT);
        if (CombatSpells.MULTI.equals(sc.def.target) && !sc.picked.isEmpty() && !sc.moveMark) {
            JButton go = economyButton("Cast on " + sc.picked.size(), SPELL_COLOR, "Cast " + sc.def.name + " on the creatures picked so far");
            go.addActionListener(e -> resolveSpell(sc, new ArrayList<>(sc.picked)));
            bb.add(go);
        }
        JButton cancel = Tokens.smallButton("Cancel", "Stop casting (nothing is spent until targets are confirmed)");
        cancel.addActionListener(e -> {
            if (sc.spent && sc.refund != null && !sc.moveMark && sc.blastNo == 1 && sc.leapFrom == null) sc.refund.run();
            cancelModes();
            refreshAll();
        });
        bb.add(cancel);
        ban.add(bb);
        addSide(ban);
        gap(8);
    }
    if (caster) {
        addSide(sectionCaption("SPELLS"));
        JPanel pips = slotPipsRow(t, true);
        if (pips.getComponentCount() > 0) addSide(pips);
        if (!t.freeCasts.isEmpty()) {
            JLabel fl = muted("Without a slot: " + freeCastsText(t));
            App.clickable(fl, () -> App.showInfoOverlay(fl, "Casting Without a Slot", t.label,
                    "Some features let you cast a spell without expending a slot a few times per Long Rest: species and feat spells (once each), "
                            + "a Ranger's Favored Enemy (Hunter's Mark), a Paladin's Smite (Divine Smite), Mystic Arcanum, and an NPC's per-day spells. "
                            + "Counts start from the full amount each combat.", null));
            addSide(fl);
        }
        gap(4);
    }
    if (!t.concentration.isEmpty()) {
        JLabel cl = new JLabel("◆ Concentrating on " + t.concentration);
        cl.setForeground(App.GOLD);
        cl.setFont(new Font("SansSerif", Font.BOLD, 12));
        cl.setToolTipText("Click for details or to end it");
        App.clickable(cl, () -> showConcentrationInfo(cl, t));
        addSide(cl);
        gap(4);
    }
    // spells this creature has in play on others (Hunter's Mark → Goblin 7, Bless → ...)
    Map<String, List<String>> inPlay = new LinkedHashMap<>();
    Map<String, Object[]> firstOf = new LinkedHashMap<>();
    for (Tok o : tokens) {
        if (o == t) continue;
        for (CombatSpells.Effect e : o.effects) {
            if (!e.caster.equals(t.uid)) continue;
            inPlay.computeIfAbsent(e.spell, k -> new ArrayList<>()).add(o.label + (o.down() ? " (down)" : ""));
            firstOf.putIfAbsent(e.spell, new Object[]{o, e});
        }
    }
    for (CombatSpells.Zone z : zones) if (z.caster.equals(t.uid)) inPlay.computeIfAbsent(z.spell, k -> new ArrayList<>()).add("area on the map");
    if (!inPlay.isEmpty()) {
        for (Map.Entry<String, List<String>> en : inPlay.entrySet()) {
            Object[] fe = firstOf.get(en.getKey());
            CombatSpells.Effect e = fe == null ? null : (CombatSpells.Effect) fe[1];
            String extra = e != null && e.markDice > 0 ? "  ·  your hits +" + e.markDice + "d" + e.markSides + " " + e.markType : "";
            JLabel l = new JLabel("<html><div style='width:280px'><span style='color:#b8d0ff'>✦ " + App.escapeHtml(en.getKey()) + "</span> → "
                    + App.escapeHtml(String.join(", ", en.getValue())) + "<span style='color:#aaa5a0'>" + App.escapeHtml(extra) + "</span></div></html>");
            l.setForeground(App.TEXT_LIGHT);
            l.setFont(new Font("SansSerif", Font.PLAIN, 12));
            if (fe != null) App.clickable(l, () -> showEffectInfo(l, (Tok) fe[0], (CombatSpells.Effect) fe[1]));
            addSide(l);
        }
        gap(4);
    }
    if (readySmite != null && readySmite.caster == t) {
        JPanel rs = new JPanel(new BorderLayout(6, 0));
        rs.setOpaque(false);
        rs.setMaximumSize(new Dimension(400, 30));
        JLabel rl = new JLabel("<html><span style='color:#e08a2e'>⚡ " + App.escapeHtml(readySmite.known.name) + " readied</span> <span style='color:#aaa5a0'>· next hit with "
                + App.escapeHtml(smiteNeeds(readySmite.def)) + "</span></html>");
        rl.setFont(new Font("SansSerif", Font.PLAIN, 12));
        rs.add(rl, BorderLayout.CENTER);
        JButton x = Tokens.smallButton("✕", "Don't smite (nothing was spent)");
        x.addActionListener(e -> {
            readySmite = null;
            refreshSide();
        });
        rs.add(x, BorderLayout.EAST);
        addSide(rs);
        gap(4);
    }
    if (caster) {
        JPanel row = new JPanel(new GridLayout(0, 1, 0, 6));
        row.setOpaque(false);
        row.setMaximumSize(new Dimension(400, 220));
        // casting itself is under the Magic action (Current Turn's action buttons); these are ongoing spell actions
        if (canSustainWitchBolt(t)) {
            Tok wt = witchBoltTarget(t);
            JButton wb = economyButton("Witch Bolt → " + wt.label + " (1d12)", BONUS_COLOR, "Bonus Action: 1d12 Lightning damage to the target automatically");
            wb.addActionListener(e -> witchBoltSustain(t));
            row.add(wb);
        }
        if (CombatSpells.has(t.effects, "Expeditious Retreat") && !bonusAttackUsed && t == active) {
            JButton er = economyButton("Dash (Expeditious Retreat)", BONUS_COLOR, "Bonus Action: gain extra movement equal to your Speed");
            er.setEnabled(!incap);
            er.addActionListener(e -> {
                bonusAttackUsed = true;
                moveLeft += t.speed;
                if (moveMode) computeReach();
                setStatus(t.label + " Dashes with Expeditious Retreat (Bonus Action): " + moveLeft + " ft. left.");
                persistSoon();
                refreshAll();
            });
            row.add(er);
        }
        if (CombatSpells.has(t.effects, "Produce Flame") && t == active) {
            JButton pf = economyButton("Hurl Produce Flame", ACTION_COLOR, "Magic action: ranged spell attack (60 ft.) for the Fire damage; the flame is gone");
            pf.setEnabled(!incap && !actionUsed);
            pf.addActionListener(e -> hurlProduceFlame(t));
            row.add(pf);
        }
        for (String mark : new String[]{"Hex", "Hunter's Mark"}) {
            if (!canMoveMark(t, mark)) continue;
            JButton mm = economyButton("Move " + mark, BONUS_COLOR, "Bonus Action: the marked creature dropped to 0 HP; mark a new creature within 90 ft.");
            mm.addActionListener(e -> startMoveMark(t, mark));
            row.add(mm);
        }
        if (row.getComponentCount() > 0) {
            addSide(row);
            gap(6);
        }
    }
    if (t.tempHp > 0) {
        JLabel th = new JLabel("Temporary Hit Points: " + t.tempHp);
        th.setForeground(new Color(0x7F, 0xB8, 0xF0));
        th.setFont(new Font("SansSerif", Font.BOLD, 12));
        App.clickable(th, () -> showTokenDetail(th, t));
        th.setToolTipText("Damage comes off these first (click to adjust in the token's details)");
        addSide(th);
        gap(4);
    }
    if (!t.effects.isEmpty()) {
        addSide(effectChips(t));
        gap(6);
    }
    if (CombatSpells.has(t.effects, "Wardaway") && t == active && inCombat && (actionUsed || bonusAttackUsed)) {
        if (!actionUsed) {
            actionUsed = true;
            attackAction = false;
        }
        if (!(attackAction && attacksLeft > 0)) bonusAttackUsed = true;
    }
}

private static String labels(List<Tok> toks) {
    List<String> out = new ArrayList<>();
    for (Tok t : toks) out.add(t.label);
    return String.join(", ", out);
}

private JPanel effectChips(Tok t) {
    JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
    p.setOpaque(false);
    p.setAlignmentX(Component.LEFT_ALIGNMENT);
    p.setMaximumSize(new Dimension(420, 200));
    for (CombatSpells.Effect e : new ArrayList<>(t.effects)) {
        Tok caster = byUid(e.caster);
        JLabel chip = new JLabel(CombatSpells.effectLabel(e) + (caster != null && caster != t && e.markDice > 0 ? " · " + caster.label : ""));
        chip.setOpaque(true);
        boolean mark = e.markDice > 0;
        chip.setBackground(mark ? new Color(0x4A, 0x24, 0x28) : new Color(0x2B, 0x35, 0x52));
        chip.setForeground(mark ? new Color(0xFF, 0xB0, 0xB0) : new Color(0xB8, 0xD0, 0xFF));
        chip.setFont(new Font("SansSerif", Font.BOLD, 11));
        chip.setBorder(BorderFactory.createCompoundBorder(new LineBorder(mark ? new Color(0xE0, 0x50, 0x50) : SPELL_COLOR, 1, true), new EmptyBorder(2, 6, 2, 6)));
        chip.setToolTipText(e.spell + ": click for details");
        App.clickable(chip, () -> showEffectInfo(chip, t, e));
        p.add(chip);
    }
    return p;
}

private void showEffectInfo(Component anchor, Tok t, CombatSpells.Effect e) {
    Tok caster = byUid(e.caster);
    boolean actionFx = CombatActions.isActionEffect(e.spell); // Grappled, Hidden, Help: not spells
    ClassFeatures.Active feat = e.feature ? featureOf(e) : null; // Rage, Bardic Inspiration, Turn Undead...
    Spell sp = actionFx || e.feature ? null : SpellData.lookup(e.spell);
    CombatSpells.Def d = actionFx || e.feature ? null : sp != null ? CombatSpells.defOrUtility(sp) : CombatSpells.def(e.spell);
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    JLabel l = new JLabel("<html><div style='width:420px'>" + App.escapeHtml(actionFx ? CombatActions.effectHow(e.spell)
            : e.feature ? (feat != null ? feat.f.description : "A class feature's effect.")
            : d != null ? d.how : sp != null ? sp.description : "") + "</div></html>");
    l.setForeground(App.TEXT_LIGHT);
    l.setFont(new Font("SansSerif", Font.PLAIN, 13));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(l);
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    List<String> facts = new ArrayList<>();
    String cn = caster == null ? "the caster" : caster.label;
    if (actionFx) facts.add((CombatActions.HIDDEN.equals(e.spell) ? "Hid" : CombatActions.GRAPPLED.equals(e.spell) ? "Grappled by " + cn : "From " + cn)
            + " in round " + e.castRound + ".");
    else if (e.feature) facts.add("From " + (caster == null ? "someone no longer on the map" : caster.label + "'s " + e.choice + " feature") + " in round " + e.castRound + ".");
    else facts.add("Cast by " + (caster == null ? "someone no longer on the map" : caster.label) + (e.slot > 1 ? " with a level " + e.slot + " slot" : "") + " in round " + e.castRound + ".");
    if (!e.resist.isEmpty()) facts.add("Resistance to " + String.join(", ", e.resist) + " damage.");
    if (e.meleeDmg != 0) facts.add("+" + e.meleeDmg + " damage on attacks using Strength.");
    if (e.advStr) facts.add("Advantage on Strength checks and saving throws.");
    if (!e.advSaves.isEmpty()) facts.add("Advantage on " + String.join(", ", e.advSaves) + " saving throws.");
    if (e.recklessAtk) facts.add("Advantage on attack rolls using Strength.");
    if (e.advAgainst && e.feature) facts.add("Attack rolls against it have Advantage.");
    if (e.noSpells) facts.add("It can't cast spells or concentrate.");
    if (e.dcBonus != 0) facts.add("+" + e.dcBonus + " to its " + e.choice + " spell save DC.");
    if (e.advSpellAtk) facts.add("Advantage on " + e.choice + " spell attack rolls.");
    if (e.inspDie > 0) facts.add("It can add " + Math.max(1, e.inspCount) + "d" + e.inspDie + " to one failed attack roll, saving throw or ability check (offered on the roll; used up).");
    if (e.sustain) facts.add("Ends at the end of " + t.label + "'s turn unless it attacked an enemy, forced a save or used a Bonus Action to extend it since its last turn.");
    if (e.endOnDamage) facts.add("Ends if it takes damage.");
    if (e.endOnIncap) facts.add("Ends if it's Incapacitated.");
    if (e.markDice > 0) facts.add(cn + "'s attack-roll hits against " + t.label + " deal +" + e.markDice + "d" + FeatureRuntime.spellDie(FeatureRuntime.byUid(e.caster), e.spell, "", e.markSides) + " " + e.markType + " damage.");
    if (e.wardHp > 0 || e.wardMax > 0) facts.add("A ward with " + e.wardHp + " of " + e.wardMax + " Hit Points: it takes damage before Temporary Hit Points.");
    if (e.wardDice > 0) facts.add("A ward of " + e.wardDice + "d" + e.wardSides + ": when it takes damage it rolls them (one at a time, as needed) to cut the damage.");
    if (e.ac != 0) facts.add(signedInt(e.ac) + " AC.");
    if (e.speed != 0) facts.add(signedInt(e.speed) + " ft. Speed.");
    if (e.rollDie != 0) facts.add((e.rollDie > 0 ? "+" : "−") + "1d" + Math.abs(e.rollDie) + " to its attack rolls and saving throws.");
    if (e.againstDie > 0) facts.add("Attack rolls against it subtract 1d" + e.againstDie + ".");
    if (e.conc) facts.add("Lasts while " + cn + " concentrates.");
    if (e.casterStarts > 0) facts.add("Ends at the start of " + cn + "'s turn in " + e.casterStarts + (e.casterStarts == 1 ? " round." : " rounds."));
    if (e.casterEnds > 0) facts.add("Ends at the end of " + cn + "'s " + (e.casterEnds == 1 ? "current / next turn." : "next turn."));
    if (e.ownStarts > 0) facts.add("Ends at the start of " + t.label + "'s next turn.");
    if (e.ownEnds > 0) facts.add("Ends at the end of " + t.label + "'s next turn.");
    if (e.lasting() && !e.conc) facts.add("Lasts an hour or more (kept after combat).");
    if (!e.endSave.isEmpty()) facts.add(e.endSave + " save (DC " + e.dc + ") at the end of each of its turns ends it.");
    if (e.dotDice > 0) facts.add(e.dotDice + "d" + e.dotSides + " " + e.dotType + " at the start of each of its turns" + (e.startSave.isEmpty() ? "." : ", then a " + e.startSave + " save (DC " + e.dc + ") ends it."));
    if (!e.conds.isEmpty()) facts.add("Conditions: " + String.join(", ", e.conds) + ".");
    body.add(mutedHtml("<html><div style='width:420px'>" + App.escapeHtml(String.join(" ", facts)) + "</div></html>"));
    body.add(Box.createRigidArea(new Dimension(0, 12)));
    JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    btns.setOpaque(false);
    btns.setAlignmentX(Component.LEFT_ALIGNMENT);
    Runnable[] close = new Runnable[1];
    if (CombatActions.GRAPPLED.equals(e.spell)) {
        JButton esc = economyButton("Escape (action)", ACTION_COLOR, "STR (Athletics) or DEX (Acrobatics) check against DC " + e.dc);
        esc.setEnabled(!(inCombat && t == active && actionUsed) && !CombatConditions.incapacitated(t.conditions) && !t.down());
        esc.addActionListener(ev -> {
            close[0].run();
            escapeGrapple(t, e);
        });
        btns.add(esc);
    }
    if (e.conds.contains("Restrained") && ("Entangle".equals(e.spell) || "Ensnaring Strike".equals(e.spell) || e.dc > 0)) {
        JButton esc = economyButton("Escape check (action)", ACTION_COLOR, "STR (Athletics) check against DC " + e.dc + " to break free");
        esc.addActionListener(ev -> {
            close[0].run();
            escapeCheck(t, e);
        });
        btns.add(esc);
    }
    if ("Sleep".equals(e.spell)) {
        JButton wake = economyButton("Shake awake (action)", ACTION_COLOR, "A creature within 5 ft. uses an action to wake it");
        wake.addActionListener(ev -> {
            close[0].run();
            removeEffect(t, e);
            if (inCombat && active != null && active != t && !actionUsed) {
                actionUsed = true;
                attackAction = false;
            }
            setStatus(t.label + " is shaken awake: Sleep ends on it.");
            persistSoon();
            refreshAll();
        });
        btns.add(wake);
    }
    JButton end = App.overlayButton("End Effect", false);
    end.addActionListener(ev -> {
        close[0].run();
        removeEffect(t, e);
        setStatus(e.spell + " on " + t.label + " ended.");
        persistSoon();
        refreshAll();
    });
    btns.add(end);
    if (sp != null) {
        JButton info = Tokens.smallButton("Spell", "Full spell text");
        info.addActionListener(ev -> App.showSpellOverlay(info, sp, e.spell, caster == null ? null : caster.label, false));
        btns.add(info);
    }
    body.add(btns);
    close[0] = App.showSheetOverlay(board, CombatSpells.effectLabel(e) + ": " + t.label, body, null);
}

private void showConcentrationInfo(Component anchor, Tok t) {
    String spell = t.concentration;
    List<String> on = new ArrayList<>();
    for (Tok o : tokens) for (CombatSpells.Effect e : o.effects) if (e.conc && e.caster.equals(t.uid) && e.spell.equals(spell)) on.add(o.label);
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    body.add(mutedHtml("<html><div style='width:400px'>" + App.escapeHtml(t.label + " is concentrating on " + spell
            + (on.isEmpty() ? "." : " (affecting " + String.join(", ", on) + ").")
            + " It ends if " + t.label + " casts another Concentration spell, is Incapacitated or drops to 0 HP, or fails the CON save "
            + "(DC 10 or half the damage, max 30) after taking damage.") + "</div></html>"));
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JButton end = App.overlayButton("End Concentration", false);
    Runnable[] close = new Runnable[1];
    end.addActionListener(e -> {
        close[0].run();
        endConcentration(t, "ended by choice");
        setStatus(t.label + " stops concentrating on " + spell + ".");
        refreshAll();
    });
    end.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(end);
    close[0] = App.showSheetOverlay(board, "Concentration: " + spell, body, null);
}

// Adjust one level's slots left this encounter (index 9 = Pact Magic)
private void showSlotEditor(Component anchor, Tok t, int idx) {
    int[] max = maxSlotsOf(t);
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    body.add(mutedHtml("<html><div style='width:380px'>" + (idx < 9 ? "Level " + (idx + 1) + " spell slots" : "Pact Magic slots (level " + CombatSpells.pactLevel(t.source) + ")")
            + " left in this encounter. They start from what " + (PC.equals(t.kind) ? "the character sheet has left" : "the NPC's stat block lists")
            + " when the token is placed and when combat starts; spending them here doesn't change the source.</div></html>"));
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JSpinner sp = new JSpinner(new SpinnerNumberModel(t.slots[idx], 0, Math.max(max[idx], t.slots[idx]), 1));
    sp.setPreferredSize(new Dimension(64, 28));
    sp.setMaximumSize(new Dimension(64, 28));
    styleSpinner(sp);
    sp.setAlignmentX(Component.LEFT_ALIGNMENT);
    sp.addChangeListener(e -> {
        t.slots[idx] = (Integer) sp.getValue();
        persistSoon();
        refreshSide();
    });
    body.add(sp);
    App.showSheetOverlay(board, t.label + ": Spell Slots", body, null);
}

// ===============================================================
// Turn economy display, reactions, conditions, items
// ===============================================================
static final Color ACTION_COLOR = new Color(0x3F, 0xA3, 0x4D);   // green: takes your action
static final Color BONUS_COLOR = new Color(0xE0, 0x8A, 0x2E);    // orange: takes your Bonus Action
static final Color REACTION_COLOR = new Color(0x9B, 0x6B, 0xDF); // purple: takes a Reaction
static final Color MOVE_COLOR = new Color(0x4F, 0x9D, 0xE8);     // blue: movement (no action)

// Circles for one resource: filled = still available, outline = used
private static class Pips extends JComponent {
    final String label, status;
    final Color color;
    final int total, available;

    Pips(String label, Color color, int total, int available, String status) {
        this.label = label;
        this.color = color;
        this.total = Math.max(0, total);
        this.available = available;
        this.status = status;
        setPreferredSize(new Dimension(100, 48));
        setOpaque(false);
    }

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        if (isOpaque()) {
            g.setColor(getBackground());
            g.fillRect(0, 0, getWidth(), getHeight());
        }
        g.setFont(new Font("SansSerif", Font.BOLD, 10));
        FontMetrics fm = g.getFontMetrics();
        g.setColor(color);
        g.drawString(label, (getWidth() - fm.stringWidth(label)) / 2, 11);
        int d = 14, gapPx = 5, n = Math.max(1, total);
        int w = n * d + (n - 1) * gapPx, x0 = (getWidth() - w) / 2, y = 16;
        for (int i = 0; i < n; i++) {
            int x = x0 + i * (d + gapPx);
            if (total == 0) {
                g.setColor(App.TEXT_MUTED);
                g.drawLine(x + 2, y + d / 2, x + d - 2, y + d / 2);
                continue;
            }
            if (i < available) {
                g.setColor(color);
                g.fillOval(x, y, d, d);
            } else {
                g.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 160));
                g.setStroke(new BasicStroke(2f));
                g.drawOval(x + 1, y + 1, d - 2, d - 2);
            }
        }
        g.setFont(new Font("SansSerif", Font.PLAIN, 10));
        fm = g.getFontMetrics();
        g.setColor(App.TEXT_MUTED);
        String s = status.length() > 20 ? status.substring(0, 19) + "…" : status;
        g.drawString(s, (getWidth() - fm.stringWidth(s)) / 2, y + d + 13);
        g.dispose();
    }
}

private JComponent economyPips(String label, Color color, int total, int available, String status, Runnable onClick) {
    Pips p = new Pips(label, color, total, available, status);
    p.setToolTipText(label.charAt(0) + label.substring(1).toLowerCase() + ": " + available + " of " + total + " available (filled = available)");
    App.clickable(p, onClick);
    return p;
}

// A button whose colored stripe and text show what it costs (green action, orange Bonus Action, purple Reaction)
static JButton economyButton(String text, Color color, String tip) {
    JButton b = new JButton(text) {
        @Override
        public void setEnabled(boolean on) {
            super.setEnabled(on);
            setForeground(on ? color.brighter() : App.TEXT_MUTED);
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createCompoundBorder(new LineBorder(on ? color : App.SHEET_BORDER, 1, true),
                            BorderFactory.createMatteBorder(0, 5, 0, 0, on ? color : App.SHEET_BORDER)),
                    new EmptyBorder(6, 8, 6, 8)));
        }
    };
    b.setToolTipText(tip);
    b.setFont(new Font("SansSerif", Font.BOLD, 13));
    b.setBackground(App.SHEET_ROW_ALT);
    b.setOpaque(true);
    b.setFocusPainted(false);
    b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    b.setEnabled(true);
    b.addMouseListener(new MouseAdapter() {
        @Override
        public void mouseEntered(MouseEvent e) { if (b.isEnabled()) b.setBackground(App.SHEET_HOVER); }
        @Override
        public void mouseExited(MouseEvent e) { b.setBackground(App.SHEET_ROW_ALT); }
    });
    return b;
}

private JComponent economyLegend(Tok t) {
    JLabel l = new JLabel("<html><span style='color:#3fa34d'>●</span> Action &nbsp; <span style='color:#e08a2e'>●</span> Bonus Action &nbsp; "
            + "<span style='color:#9b6bdf'>●</span> Reaction &nbsp; <span style='color:#4f9de8'>●</span> Movement</html>");
    l.setForeground(App.TEXT_MUTED);
    l.setFont(new Font("SansSerif", Font.PLAIN, 11));
    App.clickable(l, () -> showEconomyInfo(t));
    return l;
}

private void showEconomyInfo(Tok t) {
    App.showInfoOverlay(sideContent, "Your Turn", t.label,
            "On your turn you can move up to your Speed and take one action (green): Attack (Grapple and Shove replace one of its attacks), "
                    + "Magic (cast a spell or use a magic item), Dash, Disengage, Dodge, Help, Hide, Influence, Ready, Search, Study, "
                    + "or Utilize an item (Use Item). Hover over a button for its rules.\n\n"
                    + "Bonus Action (orange): only when something gives you one, like the Light-weapon extra attack, drinking a healing potion, "
                    + "a Bonus Action spell or a Rogue's Cunning Action (Dash, Disengage or Hide).\n\n"
                    + "Reaction (purple): an instant response, like an opportunity attack, usable even on other creatures' turns. "
                    + "It comes back at the start of your turn.\n\n"
                    + "Filled circles are still available; empty circles are used.",
            Arrays.asList(App.row("Action", actionUsed && t == active ? "used" : "available"),
                    App.row("Bonus Action", bonusAttackUsed && t == active ? "used" : "available"),
                    App.row("Reactions", Math.max(0, t.reactionsPerRound - t.reactionsUsed) + " of " + t.reactionsPerRound + " left")));
}

// Reactions can be spent any time (e.g. on someone else's turn): use / restore, and set how many per round
private void showReactionEditor(Component anchor, Tok t) {
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    JLabel intro = new JLabel("<html><div style='width:360px'>A Reaction is an instant response to a trigger, such as an opportunity attack "
            + "or a spell like <i>Shield</i>, and can happen on any creature's turn. " + App.escapeHtml(t.label)
            + "'s Reactions come back at the start of its turn.</div></html>");
    intro.setForeground(App.TEXT_LIGHT);
    intro.setFont(new Font("SansSerif", Font.PLAIN, 13));
    intro.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(intro);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JPanel holder = new JPanel(new BorderLayout());
    holder.setOpaque(false);
    holder.setAlignmentX(Component.LEFT_ALIGNMENT);
    Runnable[] render = new Runnable[1];
    render[0] = () -> {
        holder.removeAll();
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        row.setOpaque(false);
        Pips p = new Pips("REACTIONS", REACTION_COLOR, t.reactionsPerRound, Math.max(0, t.reactionsPerRound - t.reactionsUsed),
                Math.max(0, t.reactionsPerRound - t.reactionsUsed) + " of " + t.reactionsPerRound + " left");
        p.setPreferredSize(new Dimension(130, 48));
        row.add(p);
        JButton use = economyButton("Use one", REACTION_COLOR, "Mark a Reaction as used");
        use.setEnabled(t.reactionsUsed < t.reactionsPerRound);
        use.addActionListener(e -> {
            t.reactionsUsed++;
            persistSoon();
            refreshAll();
            render[0].run();
        });
        JButton restore = Tokens.smallButton("Restore", "Give a Reaction back");
        restore.setEnabled(t.reactionsUsed > 0);
        restore.addActionListener(e -> {
            t.reactionsUsed = Math.max(0, t.reactionsUsed - 1);
            persistSoon();
            refreshAll();
            render[0].run();
        });
        row.add(use);
        row.add(restore);
        holder.add(row, BorderLayout.NORTH);
        JPanel per = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        per.setOpaque(false);
        JLabel pl = new JLabel("Reactions per round");
        pl.setForeground(App.TEXT_MUTED);
        JSpinner sp = new JSpinner(new SpinnerNumberModel(t.reactionsPerRound, 0, 10, 1));
        sp.setPreferredSize(new Dimension(56, 28));
        styleSpinner(sp);
        sp.setToolTipText("Most creatures have 1; some monsters and features give more");
        sp.addChangeListener(e -> {
            t.reactionsPerRound = (Integer) sp.getValue();
            t.reactionsUsed = Math.min(t.reactionsUsed, t.reactionsPerRound);
            persistSoon();
            refreshAll();
            SwingUtilities.invokeLater(render[0]);
        });
        per.add(pl);
        per.add(sp);
        holder.add(per, BorderLayout.SOUTH);
        if (CombatConditions.incapacitated(t.conditions)) {
            JLabel no = new JLabel(t.label + " is " + CombatConditions.incapacitatedBy(t.conditions) + " and can't take Reactions.");
            no.setForeground(App.ACCENT_HOVER);
            holder.add(no, BorderLayout.CENTER);
        }
        holder.revalidate();
        holder.repaint();
    };
    render[0].run();
    body.add(holder);
    App.showSheetOverlay(anchor, "Reactions: " + t.label, body, null);
}

// Condition chips: click for the rules; with `editable`, ✕ removes and + adds (combat-only, never the sheet)
private JPanel conditionChips(Tok t, boolean editable) {
    JPanel p = new JPanel(new AssetLibraryPanel.WrapLayout(FlowLayout.LEFT, 4, 4));
    p.setOpaque(false);
    p.setAlignmentX(Component.LEFT_ALIGNMENT);
    for (String c : new ArrayList<>(t.conditions)) {
        JPanel chip = new JPanel(new BorderLayout(4, 0));
        chip.setBackground(App.SHEET_ROW_ALT);
        chip.setBorder(BorderFactory.createCompoundBorder(new LineBorder(new Color(0xE0, 0xA0, 0x30), 1, true), new EmptyBorder(1, 6, 1, 4)));
        JLabel l = new JLabel(c);
        l.setForeground(new Color(0xF0, 0xC0, 0x60));
        l.setFont(new Font("SansSerif", Font.BOLD, 11));
        chip.add(l, BorderLayout.CENTER);
        if (editable) {
            JButton x = new JButton("✕");
            x.setFont(new Font("SansSerif", Font.BOLD, 10));
            x.setForeground(App.TEXT_MUTED);
            x.setContentAreaFilled(false);
            x.setBorderPainted(false);
            x.setFocusPainted(false);
            x.setBorder(new EmptyBorder(0, 2, 0, 0));
            x.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            x.setToolTipText("Remove " + c);
            x.addActionListener(e -> {
                t.conditions.remove(c);
                persistSoon();
                refreshAll();
                p.remove(chip);
                p.revalidate();
                p.repaint();
            });
            chip.add(x, BorderLayout.EAST);
        }
        App.clickable(chip, () -> App.showInfoOverlay(chip, c, "Condition · " + t.label, CombatConditions.info(c)
                + "\n\nTracked for this encounter only (the character sheet isn't changed).", null));
        p.add(chip);
    }
    return p;
}

private void showConditionPicker(Component anchor, Tok t, Runnable after) {
    JPanel grid = new JPanel(new GridLayout(0, 3, 6, 6));
    grid.setOpaque(false);
    Runnable[] close = new Runnable[1];
    for (String c : CombatConditions.options()) {
        if (t.conditions.contains(c)) continue;
        JButton b = App.overlayButton(c, false);
        b.setToolTipText(CombatConditions.info(c));
        b.addActionListener(e -> {
            t.conditions.add(c);
            if (CombatConditions.incapacitated(t.conditions) && t == active && moveMode) setMoveMode(false);
            close[0].run();
            setStatus(t.label + " is now " + c + ".");
            persistSoon();
            refreshAll();
            after.run();
        });
        grid.add(b);
    }
    if (grid.getComponentCount() == 0) {
        JLabel all = new JLabel("Every condition is already applied.");
        all.setForeground(App.TEXT_MUTED);
        grid.add(all);
    }
    close[0] = App.showSheetOverlay(anchor, "Add Condition: " + t.label, grid, null);
}

// Use Item: hands, and nonmagical items (the Utilize action). Magic items (potions included) are under Magic (showMagic).
private void showUseItem(Component anchor, Tok t) {
    JPanel list = new JPanel();
    list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
    list.setOpaque(false);
    Runnable[] close = new Runnable[1];
    boolean myTurn = inCombat && t == active;
    JLabel intro = new JLabel("<html><div style='width:440px'>Items " + App.escapeHtml(t.label) + " can use in this encounter"
            + (PC.equals(t.kind) ? " (copied from Equipment; using one here doesn't change the character sheet)" : "")
            + ". Nonmagical items take the Utilize action; magic items are used through Magic.</div></html>");
    intro.setForeground(App.TEXT_MUTED);
    intro.setFont(new Font("SansSerif", Font.PLAIN, 12));
    intro.setAlignmentX(Component.LEFT_ALIGNMENT);
    list.add(intro);
    list.add(Box.createRigidArea(new Dimension(0, 8)));
    if (PC.equals(t.kind) && t.source != null) {
        addHandsSection(list, anchor, t, close);
        list.add(sectionCaption("OTHER ITEMS"));
    }
    int mundane = 0, magicCount = 0;
    for (String item : t.items.keySet()) {
        if (CombatItems.magic(item)) magicCount++;
        else mundane++;
    }
    if (mundane == 0) list.add(muted("No nonmagical items to use. Add one below (e.g. a Healer's Kit or Caltrops)."));
    if (magicCount > 0) {
        JButton toMagic = Tokens.smallButton(magicCount + " magic item" + (magicCount == 1 ? "" : "s") + " (potions, scrolls...) → Magic",
                "Magic items are used with the Magic action (potions with a Bonus Action)");
        toMagic.setAlignmentX(Component.LEFT_ALIGNMENT);
        toMagic.addActionListener(e -> {
            close[0].run();
            showMagic(board, t);
        });
        list.add(toMagic);
        list.add(Box.createRigidArea(new Dimension(0, 6)));
    }
    for (Map.Entry<String, Integer> en : new ArrayList<>(t.items.entrySet())) {
        String item = en.getKey();
        if (CombatItems.magic(item)) continue; // used through Magic
        int[] potion = CombatItems.potion(item);
        boolean bonus = potion != null;
        boolean free = !myTurn || (bonus ? !bonusAttackUsed : !actionUsed);
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(520, 56));
        String desc = App.itemDescription(item);
        JLabel l = new JLabel("<html><b>" + App.escapeHtml(item) + "</b> ×" + en.getValue() + "<br><span style='color:#aaa5a0'>"
                + App.escapeHtml(bonus ? "Bonus Action · heals " + WeaponData.diceText(potion[0], potion[1], potion[2]) : "Action (Utilize)"
                + (CombatItems.consumable(item) ? " · used up" : "")) + "</span></html>");
        l.setForeground(App.TEXT_LIGHT);
        l.setFont(new Font("SansSerif", Font.PLAIN, 12));
        App.clickable(l, () -> App.showInfoOverlay(l, item, bonus ? "Potion · Bonus Action" : "Item · Utilize action",
                desc == null || desc.isEmpty() ? "No description." : desc, null));
        row.add(l, BorderLayout.CENTER);
        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 6));
        btns.setOpaque(false);
        JButton use = economyButton(bonus ? "Drink / Give" : "Use", bonus ? BONUS_COLOR : ACTION_COLOR,
                !free ? (bonus ? "Bonus Action already used this turn" : "Action already used this turn")
                        : bonus ? "Bonus Action: drink it, or give it to a creature within 5 ft." : "Action (Utilize)");
        use.setEnabled(free && en.getValue() > 0);
        use.addActionListener(e -> {
            close[0].run();
            if (bonus) showPotion(anchor, t, item, potion);
            else useGenericItem(t, item);
        });
        JButton minus = Tokens.smallButton("−", "Remove one from this encounter's items");
        minus.addActionListener(e -> {
            int n = t.items.getOrDefault(item, 0) - 1;
            if (n <= 0) t.items.remove(item);
            else t.items.put(item, n);
            persistSoon();
            close[0].run();
            showUseItem(anchor, t);
        });
        btns.add(use);
        btns.add(minus);
        row.add(btns, BorderLayout.EAST);
        list.add(row);
        list.add(Box.createRigidArea(new Dimension(0, 4)));
    }
    // add an item for this encounter
    list.add(Box.createRigidArea(new Dimension(0, 8)));
    list.add(sectionCaption("ADD AN ITEM FOR THIS ENCOUNTER"));
    JPanel add = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    add.setOpaque(false);
    add.setAlignmentX(Component.LEFT_ALIGNMENT);
    List<String> presets = new ArrayList<>(CombatItems.POTIONS.keySet());
    for (String k : App.ITEM_PRESETS.keySet()) {
        if (!presets.contains(k) && WeaponData.find(k) == null && WeaponData.findAmmo(k) == null && GameData.ARMOR_AC.get(k) == null) presets.add(k);
    }
    for (Map<String, Object> hb : CustomAssets.all(CustomAssets.ITEMS)) {
        String n = CustomAssets.str(hb, "name");
        if (!presets.contains(n) && Tags.allowedAsset(CustomAssets.ITEMS, hb)) presets.add(n);
    }
    presets.removeIf(n -> !Tags.allowed(CustomAssets.ITEMS, n));
    JComboBox<String> pick = new JComboBox<>(presets.toArray(new String[0]));
    App.styleCombo(pick);
    pick.setEditable(true);
    pick.setFont(new Font("SansSerif", Font.PLAIN, 13));
    pick.setPreferredSize(new Dimension(230, 30));
    JSpinner qty = new JSpinner(new SpinnerNumberModel(1, 1, 99, 1));
    qty.setPreferredSize(new Dimension(54, 28));
    styleSpinner(qty);
    JButton addB = Tokens.smallButton("Add", "Add to this token's items (this encounter only)");
    addB.addActionListener(e -> {
        Object v = pick.getEditor().getItem();
        String name = v == null ? "" : String.valueOf(v).trim();
        if (name.isEmpty()) return;
        commit(qty);
        t.items.merge(name, (Integer) qty.getValue(), Integer::sum);
        persistSoon();
        close[0].run();
        refreshSide();
        showUseItem(anchor, t);
    });
    add.add(pick);
    add.add(qty);
    add.add(addB);
    list.add(add);
    JScrollPane sp = new JScrollPane(list);
    App.applyDarkScrollBar(sp);
    sp.setBorder(null);
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setPreferredSize(new Dimension(560, Math.min(460, list.getPreferredSize().height + 12)));
    sp.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    close[0] = App.showSheetOverlay(anchor, "Use Item: " + t.label, sp, null);
}

// Use Item's HANDS part: what each hand holds now (with Stow), then every weapon and shield from Equipment with
// buttons to put it in Hand 1, Hand 2 or both hands. Combat only: the sheet's grip is left alone.
private void addHandsSection(JPanel list, Component anchor, Tok t, Runnable[] close) {
    List<String> equipment = CharacterStorage.recList(t.source, "equipment");
    WeaponRules.Hands h = WeaponRules.hands(combatRec(t));
    Runnable reopen = () -> {
        close[0].run();
        showUseItem(anchor, t);
    };
    list.add(sectionCaption("HANDS"));
    String[][] held = h.twoHanded && !h.main.isEmpty() ? new String[][]{{"Both hands", h.main, "1"}}
            : new String[][]{{"Hand 1", h.main, "1"}, {"Hand 2", h.off, "2"}};
    for (String[] hd : held) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(520, 34));
        JLabel l = new JLabel("<html><span style='color:#aaa5a0'>" + hd[0] + ":</span> <b>" + App.escapeHtml(hd[1].isEmpty() ? "empty" : hd[1]) + "</b></html>");
        l.setForeground(App.TEXT_LIGHT);
        l.setFont(new Font("SansSerif", Font.PLAIN, 13));
        String item = hd[1];
        App.clickable(l, () -> App.showInfoOverlay(l, item.isEmpty() ? "Empty Hand" : item, hd[0],
                item.isEmpty() ? "Nothing held. A free hand can hold a spellcasting focus or component, grapple, or draw an item."
                        : handItemInfo(item), null));
        row.add(l, BorderLayout.CENTER);
        if (!item.isEmpty()) {
            JButton stow = Tokens.smallButton("Stow", "Put it away (this encounter only)");
            int which = Integer.parseInt(hd[2]);
            stow.addActionListener(e -> {
                if (which == 1 && h.twoHanded) equipHand(t, "", 3);
                else equipHand(t, "", which);
                reopen.run();
            });
            JPanel b = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
            b.setOpaque(false);
            b.add(stow);
            row.add(b, BorderLayout.EAST);
        }
        list.add(row);
    }
    // weapons and shields the character owns
    List<String> holdable = new ArrayList<>();
    for (String e : equipment) {
        String base = GameData.stripEquipmentCount(e);
        boolean light = Lighting.heldLight(base) != null; // Torch, Lamp, Hooded Lantern, Candle
        if ((WeaponData.find(base) != null || WeaponRules.isShield(base) || light) && holdable.stream().noneMatch(base::equalsIgnoreCase)) holdable.add(base);
    }
    list.add(Box.createRigidArea(new Dimension(0, 6)));
    if (holdable.isEmpty()) {
        list.add(muted("No weapons, shields or light sources in " + t.label + "'s Equipment. Add them on the character sheet."));
    }
    for (String item : holdable) {
        WeaponEntry w = WeaponData.find(item);
        int owned = WeaponRules.countOf(equipment, item);
        boolean pair = owned >= 2;
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(520, 52));
        int[] lightOf = Lighting.heldLight(item);
        String sub = w != null ? w.damage + (w.versatile() ? " (" + w.damageText(true) + " two-handed)" : "") + (w.twoHanded() ? " · Two-Handed" : "") + (w.light() ? " · Light" : "")
                : lightOf != null ? "Light source: " + Lighting.heldLightText(lightOf)
                : "+" + GameData.shieldBonus(GameData.ARMOR_AC.get(item)) + " AC while held";
        JLabel l = new JLabel("<html><b>" + App.escapeHtml(item) + "</b>" + (owned > 1 ? " ×" + owned : "") + "<br><span style='color:#aaa5a0'>"
                + App.escapeHtml(sub) + "</span></html>");
        l.setForeground(App.TEXT_LIGHT);
        l.setFont(new Font("SansSerif", Font.PLAIN, 12));
        App.clickable(l, () -> App.showInfoOverlay(l, item, w != null ? w.category + " Weapon" : lightOf != null ? "Light source" : "Shield", handItemInfo(item), null));
        row.add(l, BorderLayout.CENTER);
        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 6));
        btns.setOpaque(false);
        boolean inMain = item.equalsIgnoreCase(h.main), inOff = item.equalsIgnoreCase(h.off);
        boolean twoOnly = w != null && w.twoHanded();
        if (!twoOnly) {
            JButton h1 = Tokens.smallButton("Hand 1", "Hold it in your main hand");
            h1.setEnabled(!(inMain && !h.twoHanded));
            h1.addActionListener(e -> { equipHand(t, item, 1); reopen.run(); });
            JButton h2 = Tokens.smallButton("Hand 2", "Hold it in your off hand");
            h2.setEnabled(!inOff);
            h2.addActionListener(e -> { equipHand(t, item, 2); reopen.run(); });
            btns.add(h1);
            btns.add(h2);
        }
        boolean twoGrip = w != null && (w.twoHanded() || w.versatile());
        if (twoGrip || pair && w != null) {
            JButton both = Tokens.smallButton("Both", twoGrip ? (twoOnly ? "Two-Handed: it takes both hands" : "Wield it with both hands (Versatile damage)")
                    : "One in each hand");
            both.setEnabled(twoGrip ? !(inMain && h.twoHanded) : !(inMain && inOff));
            both.addActionListener(e -> { equipHand(t, item, 3); reopen.run(); });
            btns.add(both);
        }
        row.add(btns, BorderLayout.EAST);
        list.add(row);
        list.add(Box.createRigidArea(new Dimension(0, 2)));
    }
    JLabel note = new JLabel("<html><div style='width:400px'>Drawing or stowing a weapon is part of an attack or your free object "
            + "interaction, so it doesn't use an action here. Only this encounter changes; the sheet keeps its own grip.</div></html>");
    note.setForeground(App.TEXT_MUTED);
    note.setFont(new Font("SansSerif", Font.PLAIN, 11));
    note.setAlignmentX(Component.LEFT_ALIGNMENT);
    list.add(Box.createRigidArea(new Dimension(0, 4)));
    list.add(note);
    list.add(Box.createRigidArea(new Dimension(0, 12)));
}

private static String handItemInfo(String item) {
    WeaponEntry w = WeaponData.find(item);
    if (w != null) return w.infoText();
    String d = App.itemDescription(item);
    return d == null || d.isEmpty() ? "No description." : d;
}

private void useGenericItem(Tok t, String item) {
    if (inCombat && t == active) spendForAction(t, false);
    boolean usedUp = CombatItems.consumable(item);
    if (usedUp) {
        int n = t.items.getOrDefault(item, 0) - 1;
        if (n <= 0) t.items.remove(item);
        else t.items.put(item, n);
    }
    setStatus(t.label + " uses " + item + (inCombat && t == active ? " (Utilize action)" : "") + (usedUp ? "; it's used up." : "."));
    persistSoon();
    refreshAll();
}

// Healing potion: pick who drinks it (self or a creature within 5 ft.), roll the healing (reroll or set), apply on Done
private void showPotion(Component anchor, Tok user, String item, int[] dice) {
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    Runnable[] close = new Runnable[1];
    List<Tok> targets = new ArrayList<>();
    targets.add(user);
    for (Tok o : tokens) if (o != user && distanceFt(user, o) <= 5) targets.add(o);
    JLabel intro = new JLabel("<html><div style='width:420px'>As a <b style='color:#e08a2e'>Bonus Action</b>, " + App.escapeHtml(user.label)
            + " drinks the " + App.escapeHtml(item) + " or gives it to a creature within 5 ft. The drinker regains "
            + WeaponData.diceText(dice[0], dice[1], dice[2]) + " Hit Points.</div></html>");
    intro.setForeground(App.TEXT_LIGHT);
    intro.setFont(new Font("SansSerif", Font.PLAIN, 13));
    intro.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(intro);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JPanel whoRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    whoRow.setOpaque(false);
    whoRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    JLabel wl = new JLabel("Drinker");
    wl.setForeground(App.TEXT_MUTED);
    String[] names = new String[targets.size()];
    for (int i = 0; i < targets.size(); i++) {
        Tok o = targets.get(i);
        names[i] = (o == user ? o.label + " (self)" : o.label) + "  ·  " + o.hp + " / " + o.maxHp + " HP";
    }
    JComboBox<String> who = new JComboBox<>(names);
    App.styleCombo(who);
    who.setFont(new Font("SansSerif", Font.PLAIN, 13));
    whoRow.add(wl);
    whoRow.add(who);
    body.add(whoRow);
    body.add(Box.createRigidArea(new Dimension(0, 10)));

    int[][] rolled = {new int[0]};
    int[] total = {0};
    boolean[] replaced = {false};
    JLabel result = new JLabel();
    result.setFont(new Font("SansSerif", Font.BOLD, 16));
    result.setForeground(new Color(0x7C, 0xD3, 0x8A));
    result.setAlignmentX(Component.LEFT_ALIGNMENT);
    Runnable roll = () -> {
        rolled[0] = WeaponRules.rollDice(rng, dice[0], dice[1], false);
        int s = dice[2];
        for (int v : rolled[0]) s += v;
        total[0] = s;
        replaced[0] = false;
    };
    Runnable render = () -> {
        StringBuilder sb = new StringBuilder();
        for (int v : rolled[0]) sb.append(sb.length() == 0 ? "" : " + ").append(v);
        result.setText(replaced[0] ? "Heals " + total[0] + " HP (your roll)" : dice[0] == 0 ? "Heals " + total[0] + " HP"
                : dice[0] + "d" + dice[1] + " [" + sb + "] + " + dice[2] + " = heals " + total[0] + " HP");
    };
    roll.run();
    render.run();
    body.add(result);
    JPanel rr = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 6));
    rr.setOpaque(false);
    rr.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton reroll = Tokens.smallButton("🎲 Reroll", "Roll the healing again");
    reroll.addActionListener(e -> {
        roll.run();
        render.run();
    });
    JSpinner own = new JSpinner(new SpinnerNumberModel(dice[0] * dice[1] / 2 + dice[2], 0, 999, 1));
    own.setPreferredSize(new Dimension(64, 28));
    styleSpinner(own);
    JButton useOwn = Tokens.smallButton("Use total", "Replace the healing with the total you rolled at the table");
    useOwn.addActionListener(e -> {
        commit(own);
        total[0] = (Integer) own.getValue();
        replaced[0] = true;
        render.run();
    });
    rr.add(reroll);
    rr.add(muted2("or set:"));
    rr.add(own);
    rr.add(useOwn);
    body.add(rr);
    body.add(Box.createRigidArea(new Dimension(0, 12)));
    JPanel foot = new JPanel(new BorderLayout());
    foot.setOpaque(false);
    foot.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton cancel = App.overlayButton("Cancel", false);
    cancel.addActionListener(e -> close[0].run());
    JButton done = App.overlayButton("Done: Heal", true);
    done.setToolTipText("Uses the Bonus Action and the potion, and heals the drinker");
    done.addActionListener(e -> {
        Tok drinker = targets.get(Math.max(0, who.getSelectedIndex()));
        int before = drinker.hp;
        healTok(drinker, total[0]);
        if (inCombat && user == active) bonusAttackUsed = true;
        int n = user.items.getOrDefault(item, 0) - 1;
        if (n <= 0) user.items.remove(item);
        else user.items.put(item, n);
        close[0].run();
        setStatus((drinker == user ? user.label + " drinks " : user.label + " gives " + drinker.label + " ") + item + ": +"
                + (drinker.hp - before) + " HP (" + drinker.hp + " / " + drinker.maxHp + ").");
        persistSoon();
        refreshAll();
    });
    foot.add(cancel, BorderLayout.WEST);
    foot.add(done, BorderLayout.EAST);
    body.add(foot);
    close[0] = App.showSheetOverlay(anchor, item, body, done);
}

// ===============================================================
// Death & dying (characters; rules text in CombatActions.DEATH_INFO)
// ===============================================================
private boolean critDamage; // the damage being dealt is from a Critical Hit (two death save failures)

// Damage that takes a character to 0 HP, or lands while it's at 0 HP. NPCs simply die at 0 HP.
private void damageAtZero(Tok t, int hpBefore, int lost) {
    if (!PC.equals(t.kind) || t.dead || OBJ.equals(t.kind)) return;
    if (hpBefore > 0) {
        if (t.hp > 0) return;
        int over = lost - hpBefore;
        if (over >= t.maxHp) die(t, "the " + over + " damage left over at 0 HP equals or exceeds its Hit Point maximum (" + t.maxHp + ")");
        else fallUnconscious(t);
        return;
    }
    // already at 0 HP
    if (lost >= t.maxHp) {
        die(t, "it took " + lost + " damage at 0 HP, at least its Hit Point maximum");
        return;
    }
    boolean wasStable = t.stable();
    t.conditions.removeIf("Stable"::equalsIgnoreCase);
    int f = critDamage ? 2 : 1;
    t.deathFailures = Math.min(3, t.deathFailures + f);
    if (t.deathFailures >= 3) die(t, "three death save failures");
    else note(t.label + " takes damage at 0 HP: " + f + " death save failure" + (f == 1 ? "" : "s") + (critDamage ? " (Critical Hit)" : "")
            + " (" + t.deathFailures + " / 3)" + (wasStable ? "; it's no longer Stable." : "."));
}

private void fallUnconscious(Tok t) {
    t.deathSuccesses = 0;
    t.deathFailures = 0;
    t.conditions.removeIf("Stable"::equalsIgnoreCase);
    if (!hasCond(t, "Unconscious")) t.conditions.add("Unconscious");
    if (!hasCond(t, "Prone")) t.conditions.add("Prone");
    String dropped = dropHeld(t);
    endHidden(t, "");
    note(t.label + " drops to 0 HP and falls Unconscious and Prone" + (dropped.isEmpty() ? "" : ", dropping " + dropped)
            + ". It makes death saving throws at the start of its turns.");
}

// Unconscious: drop whatever it holds (weapons and lights; a shield stays on the arm). Returns what was dropped.
private String dropHeld(Tok t) {
    if (!PC.equals(t.kind) || t.source == null) return "";
    WeaponRules.Hands h = WeaponRules.hands(combatRec(t));
    List<String> out = new ArrayList<>();
    if (!h.main.isEmpty() && !WeaponRules.isShield(h.main)) {
        out.add(h.main);
        h.main = "";
        h.twoHanded = false;
    }
    if (!h.off.isEmpty() && !WeaponRules.isShield(h.off)) {
        out.add(h.off);
        h.off = "";
    }
    if (out.isEmpty()) return "";
    t.hands = WeaponRules.handsJson(h);
    t.ac = WeaponRules.armorClass(combatRec(t));
    t.baseAc = t.ac;
    applySpellStats(t);
    rebuildAttacks(t);
    return String.join(" and ", out);
}

private void die(Tok t, String why) {
    t.dead = true;
    t.deathFailures = 3;
    t.conditions.removeIf("Stable"::equalsIgnoreCase);
    if (!hasCond(t, "Unconscious")) t.conditions.add("Unconscious");
    if (!t.concentration.isEmpty()) endConcentration(t, "died");
    clearReady(t);
    note(t.label + " dies: " + why + ".");
}

private void stabilize(Tok t, String how) {
    if (!t.dying()) return;
    if (!hasCond(t, "Stable")) t.conditions.add("Stable");
    t.deathSuccesses = 0;
    t.deathFailures = 0;
    note(t.label + " is Stable (" + how + "): no more death saves, still Unconscious at 0 HP until healed.");
}

// Start of a turn at 0 HP: dying characters roll a death save; Unconscious stays until healed
private void startOfTurnDying(Tok t) {
    if (!PC.equals(t.kind) || t.hp > 0 || t.dead) return;
    if (!hasCond(t, "Unconscious")) t.conditions.add("Unconscious");
    if (!t.dying()) return;
    prompts.add(() -> showDeathSave(t));
    SwingUtilities.invokeLater(this::flushPrompts);
}

// Death saving throw: a plain d20 (reroll or type your own roll), applied when the overlay closes
private void showDeathSave(Tok t) {
    if (!t.dying()) return;
    // class features: Advantage on death saves (Survivor), bonuses
    FeatureRuntime.RollMods dm = FeatureRuntime.saveMods(t, "", null, "death");
    FeatureRuntime.spendOnce(dm);
    java.util.function.IntSupplier deathRoll = () -> {
        int a = rollD20(), b = rollD20();
        int r = dm.adv && !dm.dis ? Math.max(a, b) : dm.dis && !dm.adv ? Math.min(a, b) : a;
        return Math.max(r, dm.min);
    };
    int[] d = {deathRoll.getAsInt()};
    boolean[] own = {false}, done = {false};
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    JLabel intro = new JLabel("<html><div style='width:420px'><b>" + App.escapeHtml(t.label) + "</b> is dying at 0 Hit Points. "
            + "Roll a d20: 10 or higher is a success, 9 or lower a failure. A natural 1 is two failures; a natural 20 regains 1 Hit Point.</div></html>");
    intro.setForeground(App.TEXT_LIGHT);
    intro.setFont(new Font("SansSerif", Font.PLAIN, 13));
    intro.setAlignmentX(Component.LEFT_ALIGNMENT);
    App.clickable(intro, () -> App.showInfoOverlay(intro, "Death Saving Throws", "At 0 Hit Points", CombatActions.DEATH_INFO, null));
    body.add(intro);
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    body.add(deathPips(t));
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    JLabel res = new JLabel();
    res.setFont(new Font("SansSerif", Font.BOLD, 16));
    res.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(res);
    Runnable render = () -> {
        int v = d[0];
        String what = v == 20 ? "Natural 20: regains 1 Hit Point!" : v == 1 ? "Natural 1: two failures" : v >= 10 ? "Success" : "Failure";
        res.setText("d20 " + v + (own[0] ? " (your roll)" : "") + "  →  " + what);
        res.setForeground(v >= 10 ? FREE_COLOR : App.ACCENT_HOVER);
    };
    render.run();
    JPanel rr = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 6));
    rr.setOpaque(false);
    rr.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton reroll = Tokens.smallButton("Reroll", "Roll the d20 again");
    reroll.addActionListener(e -> {
        d[0] = deathRoll.getAsInt();
        own[0] = false;
        render.run();
    });
    JSpinner sp = new JSpinner(new SpinnerNumberModel(10, 1, 20, 1));
    sp.setPreferredSize(new Dimension(56, 28));
    styleSpinner(sp);
    JButton use = Tokens.smallButton("Use my roll", "Use the d20 you rolled at the table");
    use.addActionListener(e -> {
        commit(sp);
        d[0] = (Integer) sp.getValue();
        own[0] = true;
        render.run();
    });
    rr.add(reroll);
    rr.add(muted2("or my d20:"));
    rr.add(sp);
    rr.add(use);
    body.add(rr);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JButton ok = App.overlayButton("Done", true);
    Runnable[] close = new Runnable[1];
    ok.addActionListener(e -> close[0].run());
    JPanel foot = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
    foot.setOpaque(false);
    foot.setAlignmentX(Component.LEFT_ALIGNMENT);
    foot.add(ok);
    body.add(foot);
    close[0] = App.showSheetOverlay(board, "Death Saving Throw: " + t.label, body, ok, () -> {
        if (done[0]) return;
        done[0] = true;
        applyDeathSave(t, d[0]); // closing any way keeps the shown roll
        flushPrompts();
    });
}

private void applyDeathSave(Tok t, int d20) {
    if (!t.dying()) return;
    if (d20 >= 20) {
        healTok(t, 1);
        note(t.label + " rolls a natural 20 on its death save: it regains 1 Hit Point and wakes (still Prone).");
        return;
    }
    if (d20 >= 10) {
        t.deathSuccesses++;
        if (t.deathSuccesses >= 3) stabilize(t, "three death save successes");
        else note(t.label + "'s death save: " + d20 + ", a success (" + t.deathSuccesses + " / 3).");
        return;
    }
    t.deathFailures = Math.min(3, t.deathFailures + (d20 <= 1 ? 2 : 1));
    if (t.deathFailures >= 3) die(t, "three death save failures");
    else note(t.label + "'s death save: " + d20 + (d20 <= 1 ? ", a natural 1: two failures" : ", a failure") + " (" + t.deathFailures + " / 3).");
}

// Successes / failures circles (filled = marked)
private JPanel deathPips(Tok t) {
    JPanel p = new JPanel(new GridLayout(1, 2, 6, 0));
    p.setOpaque(false);
    p.setAlignmentX(Component.LEFT_ALIGNMENT);
    p.setMaximumSize(new Dimension(300, 50));
    p.add(new Pips("SUCCESSES", FREE_COLOR, 3, t.deathSuccesses, t.stable() ? "Stable" : t.deathSuccesses + " / 3"));
    p.add(new Pips("FAILURES", App.ACCENT_HOVER, 3, t.deathFailures, t.dead ? "Dead" : t.deathFailures + " / 3"));
    return p;
}

// Death saves block for the Current Turn tab and the token's details: tallies, status and what can be done
private JPanel deathSavePanel(Tok t, Runnable after) {
    JPanel box = new JPanel();
    box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
    box.setOpaque(false);
    box.setAlignmentX(Component.LEFT_ALIGNMENT);
    box.add(sectionCaption("DEATH SAVES"));
    JPanel pips = deathPips(t);
    App.clickable(pips, () -> showDeathSaveEditor(pips, t, after));
    pips.setToolTipText("Click to adjust, stabilize or revive");
    box.add(pips);
    String status = t.dead ? t.label + " is dead."
            : t.stable() ? t.label + " is Stable: Unconscious at 0 HP until healed, no death saves."
            : t.label + " is dying: a death saving throw at the start of each of its turns. Damage adds failures; any healing wakes it.";
    JLabel sl = new JLabel("<html><div style='width:280px'>" + App.escapeHtml(status) + "</div></html>");
    sl.setForeground(t.dead ? App.ACCENT_HOVER : t.stable() ? FREE_COLOR : new Color(0xE0, 0xA0, 0x30));
    sl.setFont(new Font("SansSerif", Font.PLAIN, 12));
    sl.setAlignmentX(Component.LEFT_ALIGNMENT);
    App.clickable(sl, () -> App.showInfoOverlay(sl, "Death Saving Throws", "At 0 Hit Points", CombatActions.DEATH_INFO, null));
    box.add(sl);
    JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    btns.setOpaque(false);
    btns.setAlignmentX(Component.LEFT_ALIGNMENT);
    if (t.dying()) {
        JButton roll = Tokens.smallButton("Roll death save", "Roll a death saving throw now (it's rolled automatically at the start of its turn)");
        roll.addActionListener(e -> showDeathSave(t));
        btns.add(roll);
    }
    JButton edit = Tokens.smallButton(t.dead ? "Revive…" : "Adjust…", "Change the tallies, stabilize, or revive");
    edit.addActionListener(e -> showDeathSaveEditor(edit, t, after));
    btns.add(edit);
    box.add(btns);
    return box;
}

private void showDeathSaveEditor(Component anchor, Tok t, Runnable after) {
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    JPanel holder = new JPanel(new BorderLayout());
    holder.setOpaque(false);
    holder.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(holder);
    Runnable[] render = new Runnable[1];
    Runnable changed = () -> {
        persistSoon();
        refreshAll();
        if (after != null) after.run();
        render[0].run();
    };
    render[0] = () -> {
        holder.removeAll();
        JPanel col = new JPanel();
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        col.setOpaque(false);
        JLabel intro = new JLabel("<html><div style='width:400px'>" + App.escapeHtml(t.label + ": " + t.hp + " / " + t.maxHp + " HP"
                + (t.dead ? ", dead." : t.hp > 0 ? ", conscious." : t.stable() ? ", Stable." : ", dying.")) + "</div></html>");
        intro.setForeground(App.TEXT_LIGHT);
        intro.setFont(new Font("SansSerif", Font.PLAIN, 13));
        intro.setAlignmentX(Component.LEFT_ALIGNMENT);
        col.add(intro);
        col.add(Box.createRigidArea(new Dimension(0, 8)));
        col.add(deathPips(t));
        col.add(Box.createRigidArea(new Dimension(0, 6)));
        JPanel adj = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        adj.setOpaque(false);
        adj.setAlignmentX(Component.LEFT_ALIGNMENT);
        String[][] spec = {{"Success +", "s", "1"}, {"Success −", "s", "-1"}, {"Failure +", "f", "1"}, {"Failure −", "f", "-1"}};
        for (String[] sp : spec) {
            JButton b = Tokens.smallButton(sp[0], "Adjust the tally");
            b.setEnabled(t.hp <= 0 && !t.dead);
            b.addActionListener(e -> {
                int dv = Integer.parseInt(sp[2]);
                if ("s".equals(sp[1])) t.deathSuccesses = Math.max(0, Math.min(3, t.deathSuccesses + dv));
                else t.deathFailures = Math.max(0, Math.min(3, t.deathFailures + dv));
                if (t.deathSuccesses >= 3) stabilize(t, "three successes");
                if (t.deathFailures >= 3) die(t, "three death save failures");
                changed.run();
            });
            adj.add(b);
        }
        col.add(adj);
        col.add(Box.createRigidArea(new Dimension(0, 8)));
        JPanel acts = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        acts.setOpaque(false);
        acts.setAlignmentX(Component.LEFT_ALIGNMENT);
        if (t.dying()) {
            JButton st = Tokens.smallButton("Stabilize", "Mark it Stable (first aid, a Healer's Kit, Spare the Dying)");
            st.addActionListener(e -> {
                stabilize(t, "marked by the DM");
                changed.run();
            });
            acts.add(st);
            JButton kill = Tokens.smallButton("Mark dead", "It dies");
            kill.addActionListener(e -> {
                die(t, "marked by the DM");
                changed.run();
            });
            acts.add(kill);
        }
        if (t.dead) {
            JButton rev = Tokens.smallButton("Revive (1 HP)", "Brought back by a spell like Revivify: alive with 1 Hit Point");
            rev.addActionListener(e -> {
                t.dead = false;
                t.deathSuccesses = 0;
                t.deathFailures = 0;
                healTok(t, 1);
                note(t.label + " is revived with 1 Hit Point.");
                changed.run();
            });
            acts.add(rev);
        }
        col.add(acts);
        holder.add(col, BorderLayout.CENTER);
        holder.revalidate();
        holder.repaint();
    };
    render[0].run();
    App.showSheetOverlay(anchor, "Death Saves: " + t.label, body, null, this::flushPrompts);
}

// ===============================================================
// Other actions: Grapple, Shove, Help, Hide, Search, Study, Influence, Ready, Magic (rules in CombatActions.java)
// ===============================================================
private void clearReady(Tok t) {
    t.readyKind = "";
    t.readyTrigger = "";
    t.readyAttack = "";
}

// Hiding ends when it attacks, casts a spell or is found
private void endHidden(Tok t, String why) {
    CombatSpells.Effect h = CombatSpells.find(t.effects, CombatActions.HIDDEN);
    if (h == null) return;
    removeEffect(t, h);
    if (!why.isEmpty()) note(t.label + " " + why + " and is no longer hidden.");
}

private List<Tok> grappledBy(Tok grappler) {
    List<Tok> out = new ArrayList<>();
    for (Tok o : tokens) {
        for (CombatSpells.Effect e : o.effects) {
            if (CombatActions.GRAPPLED.equals(e.spell) && e.caster.equals(grappler.uid)) {
                out.add(o);
                break;
            }
        }
    }
    return out;
}

private boolean draggingExtra(Tok t) {
    for (Tok o : grappledBy(t)) if (CombatActions.dragCostsExtra(t.sizeName, o.sizeName)) return true;
    return false;
}

// The grappler moved one step: its grappled creatures come along (or the grapple breaks if one can't)
private void dragGrappled(Tok mover, int dx, int dy) {
    for (Tok o : grappledBy(mover)) {
        int nx = o.x + dx, ny = o.y + dy;
        boolean ok = fits(o, o.size, nx, ny, true);
        for (int oy = 0; ok && oy < o.size; oy++) for (int ox = 0; ok && ox < o.size; ox++) if (!passable(nx + ox, ny + oy)) ok = false;
        if (ok) {
            o.x = nx;
            o.y = ny;
        }
    }
    checkGrapples();
}

// Grapples end when the grappler is gone, down or Incapacitated, or the two are more than 5 ft. apart
private void checkGrapples() {
    for (Tok o : tokens) {
        for (CombatSpells.Effect e : new ArrayList<>(o.effects)) {
            if (!CombatActions.GRAPPLED.equals(e.spell)) continue;
            Tok g = byUid(e.caster);
            String why = g == null ? "the grappler is gone" : g.down() ? g.label + " is down"
                    : CombatConditions.incapacitated(g.conditions) ? g.label + " is Incapacitated"
                    : distanceFt(g, o) > 5 ? "they're more than 5 ft. apart" : "";
            if (why.isEmpty()) continue;
            removeEffect(o, e);
            String s = statusLabel.getText() == null ? "" : statusLabel.getText().trim();
            setStatus((s.isEmpty() ? "" : s + "  ") + o.label + " is no longer Grappled (" + why + ").");
            persistSoon();
        }
    }
}

// Grapple / Shove replace one attack of the Attack action
private void spendManeuverAttack() {
    attacksLeft = Math.max(0, attacksLeft - 1);
    if (!attackAction) {
        actionUsed = true;
        attackAction = true;
    }
}

private boolean hasFreeHand(Tok t) {
    if (!PC.equals(t.kind) || t.source == null) return true; // NPCs: assumed
    WeaponRules.Hands h = WeaponRules.hands(combatRec(t));
    if (h.twoHanded && !h.main.isEmpty()) return false;
    return h.main.isEmpty() || h.off.isEmpty();
}

// Pick a creature within 5 ft. to Grapple or Shove, then it saves (STR or DEX, whichever is better for it)
private void showManeuver(Component anchor, Tok t, boolean grapple) {
    String name = grapple ? "Grapple" : "Shove";
    int dc = CombatActions.unarmedDc(t.source, PC.equals(t.kind));
    JPanel list = new JPanel();
    list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
    list.setOpaque(false);
    Runnable[] close = new Runnable[1];
    JLabel intro = new JLabel("<html><div style='width:460px'>" + App.escapeHtml(CombatActions.info(name)) + "<br><br><span style='color:#d4af37'>"
            + App.escapeHtml(t.label) + "'s DC: " + dc + "</span> <span style='color:#aaa5a0'>(8 + STR " + signedInt(CombatSpells.abilityMod(t.source, PC.equals(t.kind), "STR"))
            + " + proficiency " + CombatActions.profBonus(t.source, PC.equals(t.kind)) + ")</span></div></html>");
    intro.setForeground(App.TEXT_LIGHT);
    intro.setFont(new Font("SansSerif", Font.PLAIN, 13));
    intro.setAlignmentX(Component.LEFT_ALIGNMENT);
    list.add(intro);
    list.add(Box.createRigidArea(new Dimension(0, 10)));
    boolean freeHand = hasFreeHand(t);
    if (grapple && !freeHand) {
        list.add(mutedHtml("<html><div style='width:460px'><span style='color:#dc3c3c'>" + App.escapeHtml(t.label)
                + " needs a free hand to grapple. " + App.escapeHtml(handsText(t)) + ".</span></div></html>"));
        JButton stow = Tokens.smallButton("Stow something (Use Item)", "Free a hand");
        stow.setAlignmentX(Component.LEFT_ALIGNMENT);
        stow.addActionListener(e -> {
            close[0].run();
            showUseItem(board, t);
        });
        list.add(stow);
        list.add(Box.createRigidArea(new Dimension(0, 8)));
    }
    boolean[] prone = {false};
    if (!grapple) {
        JPanel how = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        how.setOpaque(false);
        how.setAlignmentX(Component.LEFT_ALIGNMENT);
        JComboBox<String> mode = new JComboBox<>(new String[]{"Push 5 ft. away", "Knock Prone"});
        App.styleCombo(mode);
        mode.setFont(new Font("SansSerif", Font.PLAIN, 13));
        mode.addActionListener(e -> prone[0] = mode.getSelectedIndex() == 1);
        how.add(muted2("On a failed save:"));
        how.add(mode);
        list.add(how);
        list.add(Box.createRigidArea(new Dimension(0, 8)));
    }
    int shown = 0;
    for (Tok o : tokens) {
        if (o == t || OBJ.equals(o.kind) || distanceFt(t, o) > 5) continue;
        shown++;
        boolean already = grapple && grappledBy(t).contains(o);
        String why = !CombatActions.sizeAllows(t.sizeName, o.sizeName) ? o.sizeName + ": more than one size larger than " + t.label
                : already ? "Already grappled by " + t.label : grapple && !freeHand ? "No free hand" : "";
        String sBest = betterSave(o);
        JButton b = economyButton("<html><b>" + App.escapeHtml(o.label) + "</b> <span style='color:#aaa5a0'>· " + o.sizeName + " · " + distanceFt(t, o) + " ft."
                + (o.team == t.team && t.team >= 0 ? " · ally" : "") + " · saves with " + sBest + " " + signedInt(saveBonusOf(o, sBest)) + "</span>"
                + (why.isEmpty() ? "" : "<br><span style='color:#dc3c3c'>" + App.escapeHtml(why) + "</span>") + "</html>", ACTION_COLOR,
                name + " " + o.label + " (uses one attack)");
        b.setHorizontalAlignment(SwingConstants.LEFT);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.setMaximumSize(new Dimension(520, 56));
        b.setEnabled(why.isEmpty());
        b.addActionListener(e -> {
            close[0].run();
            doManeuver(t, o, grapple, prone[0], dc);
        });
        list.add(b);
        list.add(Box.createRigidArea(new Dimension(0, 4)));
    }
    if (shown == 0) list.add(muted("No creature within 5 ft. Move next to one first."));
    close[0] = App.showSheetOverlay(anchor, t.label + ": " + name, list, null);
}

// The save a creature picks against Grapple / Shove: Strength or Dexterity, whichever bonus is higher
private String betterSave(Tok o) {
    return saveBonusOf(o, "DEX") > saveBonusOf(o, "STR") ? "DEX" : "STR";
}

private void doManeuver(Tok t, Tok o, boolean grapple, boolean prone, int dc) {
    if (!canMainAttack()) return;
    spendManeuverAttack();
    endHidden(t, grapple ? "grappled" : "shoved");
    String ab = betterSave(o);
    SaveRoll r = rollSave(o, ab, dc, 0, false, false);
    String name = grapple ? "Grapple" : "Shove";
    persistSoon();
    refreshAll();
    showSaveList(name + ": " + o.label, t.label + (grapple ? " tries to grab " : " tries to shove ") + o.label + ". " + o.label + " makes a "
            + ab + " saving throw (its better of Strength and Dexterity) against DC " + dc + ". "
            + (grapple ? "On a failure it's Grappled." : prone ? "On a failure it falls Prone." : "On a failure it's pushed 5 ft. away."),
            Collections.singletonList(r), rows -> {
                if (rows.get(0).success) {
                    note(o.label + " resists " + t.label + "'s " + name.toLowerCase() + ".");
                    return;
                }
                if (grapple) {
                    CombatSpells.Effect e = new CombatSpells.Effect();
                    e.spell = CombatActions.GRAPPLED;
                    e.caster = t.uid;
                    e.dc = dc;
                    e.castRound = round;
                    e.conds = new ArrayList<>(Collections.singletonList("Grappled"));
                    addEffect(o, e);
                    note(o.label + " is Grappled by " + t.label + " (escape DC " + dc + ").");
                } else if (prone) {
                    if (!hasCond(o, "Prone")) o.conditions.add("Prone");
                    note(t.label + " knocks " + o.label + " Prone.");
                } else {
                    int moved = pushAway(t, o, 5, false);
                    note(moved > 0 ? t.label + " shoves " + o.label + " 5 ft. away." : o.label + " can't be pushed back (something is in the way).");
                }
            });
}

// Escape a grapple (an action): Strength (Athletics) or Dexterity (Acrobatics) against the escape DC
private void escapeGrapple(Tok t, CombatSpells.Effect e) {
    if (inCombat && t == active) {
        if (actionUsed) return;
        actionUsed = true;
        attackAction = false;
    }
    boolean pc = PC.equals(t.kind);
    String best = skillBonusOf(t, "Acrobatics") > skillBonusOf(t, "Athletics") ? "Acrobatics" : "Athletics";
    Tok g = byUid(e.caster);
    showCheck("Escape Grapple: " + t.label, t.label + " tries to break free of " + (g == null ? "the grapple" : g.label + "'s grapple") + ".",
            t, new String[]{"Athletics", "Acrobatics"}, best, e.dc, (skill, total) -> {
                if (total >= e.dc && t.effects.contains(e)) {
                    removeEffect(t, e);
                    note(t.label + " escapes the grapple (" + skill + " " + total + " vs DC " + e.dc + ").");
                } else note(t.label + " fails to escape (" + skill + " " + total + " vs DC " + e.dc + ").");
            });
}

// An ability check with a skill picker, Advantage / Disadvantage, reroll or your own total; `onDone` gets the
// skill and the total when the overlay closes (any way). dc < 0: no DC shown. Help (check) gives Advantage and is used up.
private void showCheck(String title, String intro, Tok who, String[] skills, String skill0, int dc,
                       java.util.function.BiConsumer<String, Integer> onDone) {
    boolean pc = PC.equals(who.kind);
    CombatSpells.Effect help = CombatSpells.find(who.effects, CombatActions.HELP_CHECK);
    List<String> why = new ArrayList<>();
    boolean adv = help != null, dis = false;
    if (help != null) {
        Tok h = byUid(help.caster);
        why.add((h == null ? "Help" : h.label + "'s Help") + ": Advantage (used up by this check)");
    }
    if (hasCond(who, "Poisoned")) { dis = true; why.add("Poisoned: Disadvantage on ability checks"); }
    if (hasCond(who, "Frightened")) { dis = true; why.add("Frightened: Disadvantage while the source of its fear is in sight"); }
    if (hasCond(who, "Exhaustion")) why.add("Exhaustion: subtract 2 × its Exhaustion level");
    for (CombatSpells.Effect e : who.effects) {
        if (e.feature && e.advStr && "STR".equals(CombatActions.abilityOf(skill0))) { // older saves: Rage stored on the effect
            adv = true;
            why.add(e.spell + ": Advantage on Strength checks");
            break;
        }
    }
    // class features (FeatureRuntime): Advantage, bonuses, a lowest d20 (Reliable Talent)
    boolean prof0 = pc && who.source != null && CharacterStorage.recSkillProficiencies(who.source).contains(skill0);
    FeatureRuntime.RollMods fm = FeatureRuntime.checkMods(who, CombatActions.abilityOf(skill0), skill0, prof0);
    FeatureRuntime.spendOnce(fm); // "next roll only" changes are used up by this check
    if (fm.adv) adv = true;
    if (fm.dis) dis = true;
    if (fm.noAdv) adv = false;
    why.addAll(fm.why);
    final int featFlat = fm.flat + fm.rollDice(rng), minNat = fm.min;
    int[] mode = {adv && !dis ? 1 : dis && !adv ? 2 : 0};
    int[] boost = {0}; // dice added after a failure (Bardic Inspiration, Tactical Mind)
    List<String> boostWhy = new ArrayList<>();
    Set<String> usedOnCheck = new HashSet<>(); // features already added to this check
    String[] skill = {skill0};
    int[][] d20 = {new int[0]};
    int[] natural = {0}, own = {Integer.MIN_VALUE};
    boolean[] done = {false};
    rollD20s(d20, natural, mode[0]);

    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    JLabel il = new JLabel("<html><div style='width:440px'>" + App.escapeHtml(intro) + "</div></html>");
    il.setForeground(App.TEXT_LIGHT);
    il.setFont(new Font("SansSerif", Font.PLAIN, 13));
    il.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(il);
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    JLabel res = new JLabel();
    res.setFont(new Font("SansSerif", Font.BOLD, 15));
    res.setAlignmentX(Component.LEFT_ALIGNMENT);
    final int scoreMin = fm.scoreMin;
    java.util.function.IntSupplier total = () -> Math.max(scoreMin, (own[0] != Integer.MIN_VALUE ? own[0] : Math.max(natural[0], minNat) + skillBonusOf(who, skill[0]) + featFlat) + boost[0]);
    JPanel boostRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
    boostRow.setOpaque(false);
    boostRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    Runnable[] renderRef = new Runnable[1];
    Runnable render = () -> {
        int bonus = skillBonusOf(who, skill[0]);
        StringBuilder dice = new StringBuilder();
        for (int v : d20[0]) dice.append(dice.length() == 0 ? "" : " ").append(v == natural[0] ? "[" + v + "]" : "(" + v + ")");
        int tot = total.getAsInt();
        boolean ok = dc < 0 || tot >= dc;
        String extra = boostWhy.isEmpty() ? "" : " + " + String.join(" + ", boostWhy);
        res.setText(own[0] != Integer.MIN_VALUE ? skill[0] + ": " + tot + " (your roll" + extra + ")" + (dc < 0 ? "" : " vs DC " + dc + "  →  " + (ok ? "Success" : "Failure"))
                : skill[0] + ": d20 " + dice + " " + signedInt(bonus) + extra + " = " + tot + (dc < 0 ? "" : " vs DC " + dc + "  →  " + (ok ? "Success" : "Failure")));
        res.setForeground(dc < 0 ? App.TEXT_LIGHT : ok ? FREE_COLOR : App.ACCENT_HOVER);
        // a failed check: dice from class features can still turn it around
        boostRow.removeAll();
        if (dc >= 0 && !ok) {
            for (FeatureRuntime.Held h : FeatureRuntime.held(who, "check", CombatActions.abilityOf(skill[0]), skill[0])) {
                JButton ib = economyButton("🎵 Add " + h.label + " (+" + h.count + "d" + h.sides + ")", FREE_COLOR,
                        "Roll the die and add it to this failed check (it's used up)");
                ib.addActionListener(e -> {
                    int roll = FeatureRuntime.useHeld(who, h);
                    boost[0] += roll;
                    boostWhy.add(roll + " (" + h.label + ")");
                    renderRef[0].run();
                });
                boostRow.add(ib);
            }
            // features that react to a failed check (Tactical Mind, Psi-Bolstered Knack...)
            FeatureRuntime.Event cev = new FeatureRuntime.Event(FeatureSchema.A_SKILL).by(who).timing(FeatureRuntime.T_AFTER);
            cev.kind = "check";
            cev.skill = skill[0];
            cev.ability = CombatActions.abilityOf(skill[0]);
            cev.total = tot;
            cev.dc = dc;
            cev.natural = natural[0];
            cev.hasOutcome = true;
            cev.success = false;
            cev.proficient = pc && who.source != null && CharacterStorage.recSkillProficiencies(who.source).contains(skill[0]);
            List<FeatureRuntime.Offer> offers = new ArrayList<>(FeatureRuntime.offersFor(cev));
            FeatureRuntime.Event aev = new FeatureRuntime.Event(FeatureSchema.A_CHECK).by(who).timing(FeatureRuntime.T_AFTER);
            aev.kind = "check";
            aev.skill = cev.skill;
            aev.ability = cev.ability;
            aev.total = tot;
            aev.dc = dc;
            aev.natural = natural[0];
            aev.hasOutcome = true;
            aev.proficient = cev.proficient;
            offers.addAll(FeatureRuntime.offersFor(aev));
            for (FeatureRuntime.Offer o : offers) {
                if (usedOnCheck.contains(o.a.key())) continue; // once per check
                usedOnCheck.add("seen:" + o.a.key());
                JButton tb = economyButton(o.name(), App.GOLD, o.owner.label + ": " + o.text());
                tb.addActionListener(e -> withChoices(o, () -> {
                    usedOnCheck.add(o.a.key());
                    FeatureRuntime.apply(o);
                    if (o.ev.reroll) {
                        rollD20s(d20, natural, o.ev.rerollAdv ? 1 : mode[0]);
                        boost[0] += o.ev.rerollBonus;
                    }
                    if (o.ev.setNatural > 0) natural[0] = o.ev.setNatural;
                    boost[0] += o.ev.bonus;
                    if (o.ev.bonus != 0) boostWhy.add(o.ev.bonus + " (" + o.name() + ")");
                    renderRef[0].run();
                }));
                boostRow.add(tb);
            }
        }
        boostRow.setVisible(boostRow.getComponentCount() > 0);
        boostRow.revalidate();
        boostRow.repaint();
    };
    renderRef[0] = render;
    if (skills.length > 1) {
        JPanel sr = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        sr.setOpaque(false);
        sr.setAlignmentX(Component.LEFT_ALIGNMENT);
        String[] labels = new String[skills.length];
        for (int i = 0; i < skills.length; i++) {
            labels[i] = skills[i] + " (" + CombatActions.abilityOf(skills[i]) + ") " + signedInt(skillBonusOf(who, skills[i]));
        }
        JComboBox<String> pick = new JComboBox<>(labels);
        App.styleCombo(pick);
        pick.setFont(new Font("SansSerif", Font.PLAIN, 13));
        pick.setSelectedIndex(Math.max(0, Arrays.asList(skills).indexOf(skill0)));
        pick.addActionListener(e -> {
            skill[0] = skills[Math.max(0, pick.getSelectedIndex())];
            render.run();
        });
        sr.add(muted2("Skill:"));
        sr.add(pick);
        JLabel si = new JLabel("ⓘ");
        si.setForeground(App.GOLD);
        App.clickable(si, () -> App.showInfoOverlay(si, skill[0], CombatActions.abilityOf(skill[0]) + " skill",
                GameData.SKILL_INFO.getOrDefault(skill[0], ""), null));
        sr.add(si);
        body.add(sr);
        body.add(Box.createRigidArea(new Dimension(0, 6)));
    }
    for (String w : why) body.add(muted(w));
    JPanel modeRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    modeRow.setOpaque(false);
    modeRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    String[] modeNames = {"Normal", "Advantage", "Disadvantage"};
    for (int i = 0; i < 3; i++) {
        final int m = i;
        JButton b = Tokens.smallButton(modeNames[i], i == 0 ? "Roll one d20" : i == 1 ? "Roll two d20s, keep the higher" : "Roll two d20s, keep the lower");
        b.addActionListener(e -> {
            mode[0] = m;
            own[0] = Integer.MIN_VALUE;
            rollD20s(d20, natural, mode[0]);
            render.run();
        });
        modeRow.add(b);
    }
    JButton reroll = Tokens.smallButton("Reroll", "Roll again");
    reroll.addActionListener(e -> {
        own[0] = Integer.MIN_VALUE;
        rollD20s(d20, natural, mode[0]);
        render.run();
    });
    modeRow.add(reroll);
    body.add(modeRow);
    body.add(res);
    JPanel ownRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    ownRow.setOpaque(false);
    ownRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    JSpinner sp = new JSpinner(new SpinnerNumberModel(10, -10, 60, 1));
    sp.setPreferredSize(new Dimension(60, 28));
    styleSpinner(sp);
    JButton use = Tokens.smallButton("Use my total", "Use the total you rolled at the table");
    use.addActionListener(e -> {
        commit(sp);
        own[0] = (Integer) sp.getValue();
        render.run();
    });
    ownRow.add(muted2("or my total:"));
    ownRow.add(sp);
    ownRow.add(use);
    body.add(ownRow);
    body.add(boostRow);
    render.run();
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    JButton ok = App.overlayButton("Done", true);
    Runnable[] close = new Runnable[1];
    ok.addActionListener(e -> close[0].run());
    JPanel foot = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
    foot.setOpaque(false);
    foot.setAlignmentX(Component.LEFT_ALIGNMENT);
    foot.add(ok);
    body.add(foot);
    close[0] = App.showSheetOverlay(board, title, body, ok, () -> {
        if (done[0]) return;
        done[0] = true;
        if (help != null) removeEffect(who, help);
        onDone.accept(skill[0], total.getAsInt());
        persistSoon();
        refreshAll();
        flushPrompts();
    });
}

// Enemies (not out of the fight) who can see `t` right now
private List<Tok> seenBy(Tok t) {
    List<Tok> out = new ArrayList<>();
    for (Tok o : tokens) {
        if (o == t || OBJ.equals(o.kind) || o.down() || (t.team >= 0 && o.team == t.team)) continue;
        if (CombatConditions.incapacitated(o.conditions) || hasCond(o, "Blinded")) continue;
        if (canSee(o, t)) out.add(o);
    }
    return out;
}

// Hide: an action (a Rogue's Cunning Action can use the Bonus Action), Dexterity (Stealth) against DC 15
private void doHide(Tok t) {
    String used = spendForAction(t, "Hide");
    if (used == null) return;
    hideCheck(t, used);
}

// The Hide check itself (already paid for: an action, a Bonus Action, or a class feature)
private void hideCheck(Tok t, String used) {
    List<Tok> seers = seenBy(t);
    String intro = t.label + " tries to hide (" + used + "). It needs to be Heavily Obscured or behind Three-Quarters or Total Cover, "
            + "out of every enemy's line of sight." + (seers.isEmpty() ? " No enemy can see it right now."
            : " Seen by: " + labels(seers) + ". Hiding in plain sight normally fails; the DM decides.");
    showCheck("Hide: " + t.label, intro, t, new String[]{"Stealth"}, "Stealth", CombatActions.HIDE_DC, (skill, total) -> {
        if (total < CombatActions.HIDE_DC) {
            note(t.label + " fails to hide (Stealth " + total + " vs DC " + CombatActions.HIDE_DC + ").");
            return;
        }
        CombatSpells.Effect old = CombatSpells.find(t.effects, CombatActions.HIDDEN);
        if (old != null) removeEffect(t, old);
        CombatSpells.Effect e = new CombatSpells.Effect();
        e.spell = CombatActions.HIDDEN;
        e.caster = t.uid;
        e.value = total;
        e.castRound = round;
        e.conds = new ArrayList<>(Collections.singletonList("Invisible"));
        addEffect(t, e);
        note(t.label + " is hidden (Stealth " + total + "): Invisible until it attacks, casts a spell or is found.");
    });
    persistSoon();
    refreshAll();
}

// Search: a Wisdom check; Perception finds hidden creatures in line of sight whose Stealth total it meets
private void doSearch(Tok t) {
    if (spendForAction(t, false) == null) return;
    showCheck("Search: " + t.label, t.label + " searches. Perception finds hidden creatures (in line of sight) whose Stealth total it equals or beats; "
            + "the other skills are for the DM to interpret.", t, CombatActions.SEARCH_SKILLS, "Perception", -1, (skill, total) -> {
        if (!"Perception".equals(skill)) {
            note(t.label + " searches (" + skill + " " + total + "). The DM describes what it learns.");
            return;
        }
        List<String> found = new ArrayList<>();
        for (Tok o : tokens) {
            if (o == t) continue;
            CombatSpells.Effect h = CombatSpells.find(o.effects, CombatActions.HIDDEN);
            if (h == null || lineOfSight(t, o)[0] == 1 || h.value > total) continue;
            removeEffect(o, h);
            found.add(o.label);
        }
        note(t.label + " searches (Perception " + total + "): " + (found.isEmpty() ? "finds no hidden creature." : "finds " + String.join(", ", found) + "."));
    });
    persistSoon();
    refreshAll();
}

// Study: an Intelligence check to recall lore or work something out
private void doStudy(Tok t) {
    if (spendForAction(t, false) == null) return;
    showCheck("Study: " + t.label, t.label + " studies something: a creature, a spell, an object or a clue. The DM sets the DC and says what it learns.",
            t, CombatActions.STUDY_SKILLS, "Arcana", -1,
            (skill, total) -> note(t.label + " studies (" + skill + " " + total + "). The DM describes what it recalls or works out."));
    persistSoon();
    refreshAll();
}

// Influence: pick a creature, then a Charisma (or Animal Handling) check against 15 or its Intelligence score
private void showInfluence(Component anchor, Tok t) {
    JPanel list = new JPanel();
    list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
    list.setOpaque(false);
    Runnable[] close = new Runnable[1];
    JLabel intro = new JLabel("<html><div style='width:460px'>" + App.escapeHtml(CombatActions.info("Influence")) + "</div></html>");
    intro.setForeground(App.TEXT_LIGHT);
    intro.setFont(new Font("SansSerif", Font.PLAIN, 13));
    intro.setAlignmentX(Component.LEFT_ALIGNMENT);
    list.add(intro);
    list.add(Box.createRigidArea(new Dimension(0, 10)));
    int shown = 0;
    for (Tok o : tokens) {
        if (o == t || OBJ.equals(o.kind) || o.down()) continue;
        shown++;
        int dc = CombatActions.influenceDc(o.source, PC.equals(o.kind));
        JButton b = economyButton("<html><b>" + App.escapeHtml(o.label) + "</b> <span style='color:#aaa5a0'>· " + distanceFt(t, o) + " ft. · DC " + dc
                + (o.team == t.team && t.team >= 0 ? " · ally" : "") + "</span></html>", ACTION_COLOR, "Influence " + o.label + " (action)");
        b.setHorizontalAlignment(SwingConstants.LEFT);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.setMaximumSize(new Dimension(520, 40));
        b.addActionListener(e -> {
            close[0].run();
            if (spendForAction(t, false) == null) return;
            persistSoon();
            refreshAll();
            showCheck("Influence: " + o.label, t.label + " tries to influence " + o.label + ". Pick how: Persuasion, Deception, Intimidation, "
                    + "Performance, or Animal Handling for a beast.", t, CombatActions.INFLUENCE_SKILLS, "Persuasion", dc, (skill, total) ->
                    note(total >= dc ? t.label + " influences " + o.label + " (" + skill + " " + total + " vs DC " + dc + "): it's willing; the DM decides how it acts."
                            : o.label + " isn't swayed (" + skill + " " + total + " vs DC " + dc + ")."));
        });
        list.add(b);
        list.add(Box.createRigidArea(new Dimension(0, 4)));
    }
    if (shown == 0) list.add(muted("No other creature to influence."));
    close[0] = App.showSheetOverlay(anchor, t.label + ": Influence", list, null);
}

// Help: assist an attack (enemy within 5 ft.), assist an ally's ability check, or first aid for a dying creature
private void showHelp(Component anchor, Tok t) {
    JPanel list = new JPanel();
    list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
    list.setOpaque(false);
    Runnable[] close = new Runnable[1];
    JLabel intro = new JLabel("<html><div style='width:460px'>" + App.escapeHtml(CombatActions.info("Help")) + "</div></html>");
    intro.setForeground(App.TEXT_LIGHT);
    intro.setFont(new Font("SansSerif", Font.PLAIN, 13));
    intro.setAlignmentX(Component.LEFT_ALIGNMENT);
    list.add(intro);
    list.add(Box.createRigidArea(new Dimension(0, 10)));

    list.add(sectionCaption("ASSIST AN ATTACK (an enemy within 5 ft. of " + t.label.toUpperCase() + ")"));
    int n = 0;
    for (Tok o : tokens) {
        if (o == t || OBJ.equals(o.kind) || o.down() || (t.team >= 0 && o.team == t.team) || distanceFt(t, o) > 5) continue;
        n++;
        JButton b = economyButton(o.label, ACTION_COLOR, "Your allies' next attack roll against " + o.label + " has Advantage");
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.setEnabled(t.team >= 0);
        b.addActionListener(e -> {
            close[0].run();
            if (spendForAction(t, false) == null) return;
            addEffect(o, helpEffect(t, CombatActions.HELP));
            setStatus(t.label + " Helps: the next attack roll an ally makes against " + o.label + " before " + t.label + "'s next turn has Advantage.");
            persistSoon();
            refreshAll();
        });
        list.add(b);
        list.add(Box.createRigidArea(new Dimension(0, 4)));
    }
    if (n == 0) list.add(muted("No enemy within 5 ft."));
    else if (t.team < 0) list.add(muted(t.label + " has no team, so it has no allies to help."));
    list.add(Box.createRigidArea(new Dimension(0, 8)));

    list.add(sectionCaption("ASSIST AN ABILITY CHECK (an ally)"));
    n = 0;
    for (Tok o : tokens) {
        if (o == t || OBJ.equals(o.kind) || o.down() || t.team < 0 || o.team != t.team) continue;
        n++;
        JButton b = economyButton(o.label, ACTION_COLOR, o.label + "'s next ability check before " + t.label + "'s next turn has Advantage");
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.addActionListener(e -> {
            close[0].run();
            if (spendForAction(t, false) == null) return;
            CombatSpells.Effect old = CombatSpells.find(o.effects, CombatActions.HELP_CHECK);
            if (old != null) removeEffect(o, old);
            addEffect(o, helpEffect(t, CombatActions.HELP_CHECK));
            setStatus(t.label + " Helps " + o.label + ": its next ability check has Advantage.");
            persistSoon();
            refreshAll();
        });
        list.add(b);
        list.add(Box.createRigidArea(new Dimension(0, 4)));
    }
    if (n == 0) list.add(muted("No ally on the map."));
    list.add(Box.createRigidArea(new Dimension(0, 8)));

    list.add(sectionCaption("FIRST AID (a dying creature within 5 ft.)"));
    n = 0;
    String kit = null;
    for (String item : t.items.keySet()) if (item.toLowerCase().contains("healer's kit") && t.items.get(item) > 0) kit = item;
    for (Tok o : tokens) {
        if (!o.dying() || distanceFt(t, o) > 5) continue;
        n++;
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        JButton b = economyButton("Stabilize " + o.label + " (Medicine DC 10)", ACTION_COLOR, "Help action: a Wisdom (Medicine) check; success makes it Stable");
        b.addActionListener(e -> {
            close[0].run();
            if (spendForAction(t, false) == null) return;
            persistSoon();
            refreshAll();
            showCheck("First Aid: " + o.label, t.label + " tends to " + o.label + ", who is dying at 0 Hit Points.", t, new String[]{"Medicine"}, "Medicine",
                    CombatActions.STABILIZE_DC, (skill, total) -> {
                        if (total >= CombatActions.STABILIZE_DC) stabilize(o, t.label + "'s first aid");
                        else note(t.label + "'s first aid fails (Medicine " + total + " vs DC 10).");
                    });
        });
        row.add(b);
        if (kit != null) {
            String k = kit;
            JButton kb = economyButton("Healer's Kit", ACTION_COLOR, "Utilize action: expend a use of the Healer's Kit to stabilize it, no check");
            kb.addActionListener(e -> {
                close[0].run();
                if (spendForAction(t, false) == null) return;
                int left = t.items.getOrDefault(k, 0) - 1;
                if (left <= 0) t.items.remove(k);
                else t.items.put(k, left);
                stabilize(o, t.label + "'s Healer's Kit");
                flushPrompts();
            });
            row.add(kb);
        }
        list.add(row);
        list.add(Box.createRigidArea(new Dimension(0, 4)));
    }
    if (n == 0) list.add(muted("No dying creature within 5 ft."));
    JScrollPane sp = new JScrollPane(list);
    App.applyDarkScrollBar(sp);
    sp.setBorder(null);
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    sp.setPreferredSize(new Dimension(520, Math.min(460, list.getPreferredSize().height + 12)));
    close[0] = App.showSheetOverlay(anchor, t.label + ": Help", sp, null);
}

// A Help effect from `helper` (ends at the start of the helper's next turn)
private CombatSpells.Effect helpEffect(Tok helper, String kind) {
    CombatSpells.Effect e = new CombatSpells.Effect();
    e.spell = kind;
    e.caster = helper.uid;
    e.castRound = round;
    e.casterStarts = 1;
    return e;
}

// Ready: a trigger and a response (an attack, a move, or something else) taken later with the Reaction
private void showReady(Component anchor, Tok t) {
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    Runnable[] close = new Runnable[1];
    JLabel intro = new JLabel("<html><div style='width:440px'>" + App.escapeHtml(CombatActions.info("Ready"))
            + "<br><span style='color:#aaa5a0'>Readying a spell: choose Other and name the spell. Its slot is spent now and it needs Concentration "
            + "until released; resolve it at the table when the trigger happens.</span></div></html>");
    intro.setForeground(App.TEXT_LIGHT);
    intro.setFont(new Font("SansSerif", Font.PLAIN, 13));
    intro.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(intro);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    body.add(sectionCaption("TRIGGER"));
    JTextField trig = App.overlayField("", 30);
    trig.setToolTipText("e.g. \"when an enemy comes within reach\" or \"if the door opens\"");
    trig.setAlignmentX(Component.LEFT_ALIGNMENT);
    trig.setMaximumSize(new Dimension(460, 30));
    body.add(trig);
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    body.add(sectionCaption("RESPONSE"));
    JPanel rr = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    rr.setOpaque(false);
    rr.setAlignmentX(Component.LEFT_ALIGNMENT);
    List<String> atkNames = new ArrayList<>();
    for (WeaponRules.Attack a : t.attacks) if (!a.offHand && !atkNames.contains(a.name)) atkNames.add(a.name);
    JComboBox<String> kind = new JComboBox<>(atkNames.isEmpty() ? new String[]{"Move", "Other"} : new String[]{"Attack", "Move", "Other"});
    App.styleCombo(kind);
    kind.setFont(new Font("SansSerif", Font.PLAIN, 13));
    JComboBox<String> atk = new JComboBox<>(atkNames.toArray(new String[0]));
    App.styleCombo(atk);
    atk.setFont(new Font("SansSerif", Font.PLAIN, 13));
    JTextField other = App.overlayField("", 18);
    other.setToolTipText("What it does (e.g. \"cast Magic Missile\", \"pull the lever\")");
    Runnable sync = () -> {
        Object k = kind.getSelectedItem();
        atk.setVisible("Attack".equals(k));
        other.setVisible("Other".equals(k));
        rr.revalidate();
    };
    kind.addActionListener(e -> sync.run());
    rr.add(kind);
    rr.add(atk);
    rr.add(other);
    sync.run();
    body.add(rr);
    body.add(Box.createRigidArea(new Dimension(0, 12)));
    JLabel err = new JLabel(" ");
    err.setForeground(App.ACCENT_HOVER);
    err.setFont(new Font("SansSerif", Font.PLAIN, 12));
    err.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(err);
    JButton ready = economyButton("Ready (action)", ACTION_COLOR, "Take the Ready action");
    ready.addActionListener(e -> {
        String tr = trig.getText().trim();
        if (tr.isEmpty()) {
            err.setText("Describe the trigger first.");
            return;
        }
        String k = String.valueOf(kind.getSelectedItem());
        if ("Other".equals(k) && other.getText().trim().isEmpty()) {
            err.setText("Describe what it does when the trigger happens.");
            return;
        }
        if (spendForAction(t, false) == null) return;
        t.readyKind = k;
        t.readyTrigger = tr;
        t.readyAttack = "Attack".equals(k) ? String.valueOf(atk.getSelectedItem()) : "Other".equals(k) ? other.getText().trim() : "";
        close[0].run();
        setStatus(t.label + " readies " + readyText(t) + ": " + tr + ".");
        persistSoon();
        refreshAll();
    });
    JPanel foot = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
    foot.setOpaque(false);
    foot.setAlignmentX(Component.LEFT_ALIGNMENT);
    foot.add(ready);
    body.add(foot);
    close[0] = App.showSheetOverlay(anchor, t.label + ": Ready", body, trig);
}

private static String readyText(Tok t) {
    switch (t.readyKind) {
        case "Attack": return "an attack (" + t.readyAttack + ")";
        case "Move": return "a move (up to " + t.speed + " ft.)";
        default: return "\"" + t.readyAttack + "\"";
    }
}

// Readied actions waiting for their trigger: take one (Reaction) or let it go
private void addReadiedSection() {
    List<Tok> rs = new ArrayList<>();
    for (Tok o : tokens) if (!o.readyKind.isEmpty()) rs.add(o);
    if (rs.isEmpty()) return;
    addSide(sectionCaption("READIED ACTIONS"));
    for (Tok o : rs) {
        JPanel row = new JPanel(new BorderLayout(6, 0));
        row.setOpaque(false);
        row.setMaximumSize(new Dimension(400, 60));
        JLabel l = new JLabel("<html><div style='width:180px'><b>" + App.escapeHtml(o.label) + "</b>: " + App.escapeHtml(readyText(o))
                + "<br><span style='color:#aaa5a0'>when " + App.escapeHtml(o.readyTrigger) + "</span></div></html>");
        l.setForeground(App.TEXT_LIGHT);
        l.setFont(new Font("SansSerif", Font.PLAIN, 12));
        App.clickable(l, () -> App.showInfoOverlay(l, "Readied Action", o.label, CombatActions.info("Ready"),
                Arrays.asList(App.row("Trigger", o.readyTrigger), App.row("Response", readyText(o)),
                        App.row("Reaction", o.hasReaction() ? "available" : "used / unavailable"))));
        row.add(l, BorderLayout.CENTER);
        JPanel b = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 4));
        b.setOpaque(false);
        JButton go = economyButton("⚡ Take", REACTION_COLOR, "The trigger happened: " + o.label + " uses its Reaction");
        go.setEnabled(o.hasReaction() && !animating);
        go.addActionListener(e -> triggerReady(o));
        JButton x = Tokens.smallButton("✕", "Let the readied action go");
        x.addActionListener(e -> {
            clearReady(o);
            persistSoon();
            refreshSide();
        });
        b.add(go);
        b.add(x);
        row.add(b, BorderLayout.EAST);
        addSide(row);
    }
    gap(8);
}

private void triggerReady(Tok r) {
    if (!r.hasReaction()) return;
    if ("Attack".equals(r.readyKind)) {
        WeaponRules.Attack a = null;
        for (WeaponRules.Attack x : r.attacks) if (x.name.equals(r.readyAttack) && !x.offHand) a = x;
        if (a == null && !r.attacks.isEmpty()) a = r.attacks.get(0);
        if (a == null) return;
        WeaponRules.Attack atk = a;
        JPanel list = new JPanel();
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setOpaque(false);
        Runnable[] close = new Runnable[1];
        list.add(muted(r.label + "'s readied " + atk.name + " (" + atk.reachText() + "): pick the target."));
        list.add(Box.createRigidArea(new Dimension(0, 8)));
        int n = 0;
        for (Tok o : tokens) {
            if (o == r || OBJ.equals(o.kind)) continue;
            TargetCheck tc = checkTarget(r, o, atk);
            if (!tc.ok) continue;
            n++;
            JButton b = economyButton(o.label + "  ·  " + tc.distance + " ft.", REACTION_COLOR, "Reaction: attack " + o.label);
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            b.addActionListener(e -> {
                close[0].run();
                r.reactionsUsed++;
                clearReady(r);
                tc.notes.add(0, "Readied attack (uses " + r.label + "'s Reaction).");
                persistSoon();
                showAttackRoll(board, r, o, atk, tc, true);
            });
            list.add(b);
            list.add(Box.createRigidArea(new Dimension(0, 4)));
        }
        if (n == 0) list.add(muted("No target in range or line of sight."));
        close[0] = App.showSheetOverlay(board, r.label + ": Readied Attack", list, null);
        return;
    }
    r.reactionsUsed++;
    String what = "Move".equals(r.readyKind) ? r.label + " takes its readied move: drag its token up to " + r.speed + " ft. (leaving reach can provoke)."
            : r.label + " takes its readied action: " + r.readyAttack + ".";
    clearReady(r);
    setStatus(what);
    persistSoon();
    refreshAll();
}

// Magic: cast a spell or use a magic item (potions take a Bonus Action)
private void showMagic(Component anchor, Tok t) {
    JPanel list = new JPanel();
    list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
    list.setOpaque(false);
    Runnable[] close = new Runnable[1];
    boolean myTurn = inCombat && t == active;
    JLabel intro = new JLabel("<html><div style='width:460px'>" + App.escapeHtml(CombatActions.info("Magic")) + "</div></html>");
    intro.setForeground(App.TEXT_LIGHT);
    intro.setFont(new Font("SansSerif", Font.PLAIN, 13));
    intro.setAlignmentX(Component.LEFT_ALIGNMENT);
    list.add(intro);
    list.add(Box.createRigidArea(new Dimension(0, 10)));
    if (isCaster(t)) {
        list.add(sectionCaption("SPELLS"));
        JButton cast = economyButton("✦ Cast a Spell", SPELL_COLOR, "Pick a spell, a slot and targets (its casting time decides the cost)");
        cast.setAlignmentX(Component.LEFT_ALIGNMENT);
        cast.setEnabled(myTurn);
        cast.addActionListener(e -> {
            close[0].run();
            showSpellPicker(t);
        });
        list.add(cast);
        list.add(Box.createRigidArea(new Dimension(0, 10)));
    }
    list.add(sectionCaption("MAGIC ITEMS"));
    int n = 0;
    for (Map.Entry<String, Integer> en : new ArrayList<>(t.items.entrySet())) {
        String item = en.getKey();
        if (!CombatItems.magic(item)) continue;
        n++;
        int[] potion = CombatItems.potion(item);
        boolean bonus = potion != null;
        boolean free = !myTurn || (bonus ? !bonusAttackUsed : !actionUsed);
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(520, 56));
        String desc = App.itemDescription(item);
        JLabel l = new JLabel("<html><b>" + App.escapeHtml(item) + "</b> ×" + en.getValue() + "<br><span style='color:#aaa5a0'>"
                + App.escapeHtml(bonus ? "Bonus Action · heals " + WeaponData.diceText(potion[0], potion[1], potion[2]) : "Magic action"
                + (CombatItems.consumable(item) ? " · used up" : "")) + "</span></html>");
        l.setForeground(App.TEXT_LIGHT);
        l.setFont(new Font("SansSerif", Font.PLAIN, 12));
        App.clickable(l, () -> App.showInfoOverlay(l, item, bonus ? "Potion · Bonus Action" : "Magic item · Magic action",
                desc == null || desc.isEmpty() ? "No description." : desc, null));
        row.add(l, BorderLayout.CENTER);
        JButton use = economyButton(bonus ? "Drink / Give" : "Use", bonus ? BONUS_COLOR : ACTION_COLOR,
                !free ? (bonus ? "Bonus Action already used this turn" : "Action already used this turn")
                        : bonus ? "Bonus Action: drink it, or give it to a creature within 5 ft." : "Magic action");
        use.setEnabled(free && en.getValue() > 0 && !CombatConditions.incapacitated(t.conditions) && !t.down());
        use.addActionListener(e -> {
            close[0].run();
            if (bonus) showPotion(board, t, item, potion);
            else useMagicItem(t, item);
        });
        JPanel b = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 6));
        b.setOpaque(false);
        b.add(use);
        row.add(b, BorderLayout.EAST);
        list.add(row);
        list.add(Box.createRigidArea(new Dimension(0, 4)));
    }
    if (n == 0) list.add(muted("No magic items. Potions, scrolls, wands and other magic items from Equipment show up here."));
    list.add(Box.createRigidArea(new Dimension(0, 8)));
    JButton items = Tokens.smallButton("Add or remove items (Use Item)", "This encounter's items and hands");
    items.setAlignmentX(Component.LEFT_ALIGNMENT);
    items.addActionListener(e -> {
        close[0].run();
        showUseItem(board, t);
    });
    list.add(items);
    JScrollPane sp = new JScrollPane(list);
    App.applyDarkScrollBar(sp);
    sp.setBorder(null);
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    sp.setPreferredSize(new Dimension(540, Math.min(460, list.getPreferredSize().height + 12)));
    close[0] = App.showSheetOverlay(anchor, t.label + ": Magic", sp, null);
}

private void useMagicItem(Tok t, String item) {
    if (inCombat && t == active && spendForAction(t, false) == null) return;
    boolean usedUp = CombatItems.consumable(item);
    if (usedUp) {
        int n = t.items.getOrDefault(item, 0) - 1;
        if (n <= 0) t.items.remove(item);
        else t.items.put(item, n);
    }
    setStatus(t.label + " uses " + item + (inCombat && t == active ? " (Magic action)" : "") + (usedUp ? "; it's used up." : ". The DM resolves its effect."));
    persistSoon();
    refreshAll();
}

// ===============================================================
// Detail overlays
// ===============================================================
private void showTokenDetail(Component anchor, Tok t) {
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    Runnable[] close = new Runnable[1];

    JPanel head = new JPanel(new BorderLayout(12, 0));
    head.setOpaque(false);
    head.setAlignmentX(Component.LEFT_ALIGNMENT);
    Tokens.Preview pv = new Tokens.Preview(t.style, t.label, 72, teamColor(t.team));
    pv.dimmed = t.down();
    App.clickable(pv, () -> App.showInfoOverlay(pv, "Token", t.sourceName, Tokens.INFO
            + (PC.equals(t.kind) ? "\n\nChange it on the character sheet (click the token next to the name)." : "\n\nChange it in the NPC's editor (Assets → NPCs)."), null));
    head.add(pv, BorderLayout.WEST);
    JPanel headText = new JPanel();
    headText.setLayout(new BoxLayout(headText, BoxLayout.Y_AXIS));
    headText.setOpaque(false);
    JLabel sub = new JLabel(t.subtitle.toUpperCase());
    sub.setForeground(App.TEXT_MUTED);
    sub.setFont(new Font("SansSerif", Font.BOLD, 11));
    headText.add(sub);
    headText.add(Box.createRigidArea(new Dimension(0, 4)));
    JLabel teamLbl = new JLabel("● " + teamName(t.team) + (t.team >= 0 ? " (" + teamColorName(t.team) + ")" : ""));
    teamLbl.setForeground(teamColor(t.team));
    teamLbl.setFont(new Font("SansSerif", Font.BOLD, 13));
    headText.add(teamLbl);
    headText.add(Box.createRigidArea(new Dimension(0, 4)));
    JLabel where = new JLabel("Square " + colName(t.x) + (t.y + 1) + (t.size > 1 ? " (top-left)" : "") + (t.down() ? "  •  0 HP: " + t.downWord().toUpperCase() : ""));
    where.setForeground(t.down() ? App.ACCENT_HOVER : App.TEXT_MUTED);
    where.setFont(new Font("SansSerif", Font.PLAIN, 12));
    headText.add(where);
    head.add(headText, BorderLayout.CENTER);
    body.add(head);
    body.add(Box.createRigidArea(new Dimension(0, 10)));

    // label
    JPanel labelRow = new JPanel(new BorderLayout(8, 0));
    labelRow.setOpaque(false);
    labelRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    JLabel ll = new JLabel("Label on map");
    ll.setForeground(App.TEXT_MUTED);
    ll.setFont(new Font("SansSerif", Font.PLAIN, 13));
    labelRow.add(ll, BorderLayout.WEST);
    JTextField labelField = App.overlayField(t.label, 18);
    labelField.setEditable(NPC.equals(t.kind));
    labelField.setToolTipText(NPC.equals(t.kind) ? "Rename this token (e.g. Goblin Boss)" : "Characters always show their name");
    labelField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
        void upd() {
            String s = labelField.getText().trim();
            if (s.isEmpty() || s.equals(t.label)) return;
            t.label = s;
            board.repaint();
            persistSoon();
            refreshSide();
        }
        public void insertUpdate(javax.swing.event.DocumentEvent e) { upd(); }
        public void removeUpdate(javax.swing.event.DocumentEvent e) { upd(); }
        public void changedUpdate(javax.swing.event.DocumentEvent e) { upd(); }
    });
    labelRow.add(labelField, BorderLayout.CENTER);
    body.add(labelRow);
    body.add(Box.createRigidArea(new Dimension(0, 10)));

    // stats (each opens its own explanation)
    JPanel stats = new JPanel(new GridLayout(1, 4, 6, 0));
    stats.setOpaque(false);
    stats.setAlignmentX(Component.LEFT_ALIGNMENT);
    stats.add(statTile(String.valueOf(t.ac), "AC", () -> App.showInfoOverlay(stats, "Armor Class", t.label,
            "Attacks hit this creature when the attack roll equals or beats its Armor Class.",
            Arrays.asList(App.row("AC", String.valueOf(t.ac)), App.row("From", PC.equals(t.kind) ? "Character sheet (armor + DEX)" : "NPC stat block")))));
    stats.add(statTile(signedInt(t.initBonus), "INIT", () -> App.showInfoOverlay(stats, "Initiative", t.label,
            "At the start of combat everyone rolls d20 + this bonus (the DEX modifier). Higher results act first.",
            Arrays.asList(App.row("Bonus", signedInt(t.initBonus)), App.row("Rolled this combat", inCombat ? String.valueOf(t.init) : "—")))));
    stats.add(statTile(t.speed + " ft.", "SPEED", () -> App.showInfoOverlay(stats, "Speed", t.label,
            "How far this creature can move on its turn. Each square is 5 ft. (diagonals too); Water costs double. "
                    + "Walls, closed doors and windows block movement, and enemies' spaces can't be crossed.",
            Arrays.asList(App.row("Speed", t.speed + " ft. (" + t.speed / 5 + " squares)"),
                    App.row("Left this turn", inCombat && t == active ? moveLeft + " ft." : "—")))));
    stats.add(statTile(t.sizeName, "SIZE", () -> App.showInfoOverlay(stats, "Size: " + t.sizeName, t.label,
            "Size sets how many squares a creature's token covers. Tiny, Small and Medium creatures take 1 square, "
                    + "Large 2 × 2, Huge 3 × 3 and Gargantuan 4 × 4.",
            Collections.singletonList(App.row("Footprint", footprintText(t.sizeName))))));
    body.add(stats);
    body.add(Box.createRigidArea(new Dimension(0, 10)));

    // attacks (each opens its breakdown)
    if (!t.attacks.isEmpty()) {
        body.add(sectionCaption("ATTACKS" + (t.attacksPerAction > 1 ? " (" + t.attacksPerAction + " PER ATTACK ACTION)" : "")));
        for (WeaponRules.Attack a : t.attacks) {
            JLabel al = new JLabel("<html><b>" + App.escapeHtml(a.name) + "</b>  " + WeaponRules.signed(a.toHit) + " to hit · "
                    + App.escapeHtml(a.damageText()) + " · <span style='color:#aaa5a0'>" + App.escapeHtml(a.reachText())
                    + (a.mastery.isEmpty() ? "" : " · " + a.mastery) + "</span></html>");
            al.setForeground(App.TEXT_LIGHT);
            al.setFont(new Font("SansSerif", Font.PLAIN, 12));
            al.setBorder(new EmptyBorder(2, 4, 2, 4));
            al.setAlignmentX(Component.LEFT_ALIGNMENT);
            App.clickable(al, () -> SheetWeapons.showAttackDetail(al, PC.equals(t.kind) ? t.source : null, a));
            body.add(al);
        }
        body.add(Box.createRigidArea(new Dimension(0, 10)));
    }

    // HP
    // damage modifiers (NPC traits + combat-only adjustments)
    body.add(sectionCaption("DAMAGE MODIFIERS"));
    JPanel modRow = new JPanel(new BorderLayout(8, 0));
    modRow.setOpaque(false);
    modRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    modRow.setMaximumSize(new Dimension(460, 40));
    String modSummary = DamageRules.summary(t.damageMods());
    JLabel modLbl = new JLabel("<html><div style='width:320px'>" + App.escapeHtml(modSummary.isEmpty() ? "None: takes normal damage of every type." : modSummary) + "</div></html>");
    modLbl.setForeground(modSummary.isEmpty() ? App.TEXT_MUTED : App.TEXT_LIGHT);
    modLbl.setFont(new Font("SansSerif", Font.PLAIN, 12));
    App.clickable(modLbl, () -> App.showInfoOverlay(modLbl, "Damage Modifiers", t.label,
            DamageRules.INFO + (NPC.equals(t.kind) ? "\n\nNPC traits with a Damage Vulnerability / Resistance / Immunity type set these; edit them in Assets → NPCs."
                    : "\n\nA character starts with its species' resistances (for example, a Dwarf resists Poison damage)."), null));
    modRow.add(modLbl, BorderLayout.CENTER);
    Runnable[] reopen = new Runnable[1];
    JButton modEdit = Tokens.smallButton("Adjust", "Change this token's resistances, vulnerabilities and immunities for this encounter");
    modRow.add(modEdit, BorderLayout.EAST);
    body.add(modRow);
    body.add(Box.createRigidArea(new Dimension(0, 10)));

    // light & vision
    body.add(sectionCaption("LIGHT & VISION"));
    int here = levelAt(t), dv = darkvisionOf(t);
    String lightName = carriedLightName(t);
    String visionText = "Standing in " + Lighting.NAMES[here] + "  ·  " + (dv > 0 ? "Darkvision " + dv + " ft." : "No Darkvision")
            + (lightName.isEmpty() ? "" : "  ·  Carrying: " + lightName);
    JLabel visionLbl = new JLabel("<html><div style='width:420px'>" + App.escapeHtml(visionText) + "</div></html>");
    visionLbl.setForeground(App.TEXT_LIGHT);
    visionLbl.setFont(new Font("SansSerif", Font.PLAIN, 12));
    visionLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
    List<String[]> visionRows = new ArrayList<>();
    visionRows.add(App.row("Light here", Lighting.NAMES[here]));
    visionRows.add(App.row("Darkvision", dv > 0 ? dv + " ft. (" + (PC.equals(t.kind) ? "species" : "NPC stat block") + ")" : "none"));
    int[] carried = carriedLight(t);
    if (carried != null) visionRows.add(App.row("Light carried", lightName + ": " + Lighting.heldLightText(carried)));
    App.clickable(visionLbl, () -> App.showInfoOverlay(visionLbl, "Light & Vision", t.label, Lighting.INFO[here]
            + (dv > 0 ? "\n\n" + SpeciesTraits.DARKVISION_INFO : "")
            + (PC.equals(t.kind) ? "\n\nTo carry a light, put a Torch, Lamp, Hooded Lantern or Candle in a hand with Use Item → Hands."
                    : "\n\nSet an NPC's Darkvision in its stat block (Assets → NPCs)."), visionRows));
    body.add(visionLbl);
    if (NPC.equals(t.kind)) {
        JCheckBox torchBox = new JCheckBox("Carrying a lit torch (" + Lighting.heldLightText(Lighting.TORCH_LIGHT) + ")", t.carriesTorch);
        torchBox.setOpaque(false);
        torchBox.setForeground(App.TEXT_LIGHT);
        torchBox.setFont(new Font("SansSerif", Font.PLAIN, 12));
        torchBox.setFocusPainted(false);
        torchBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        torchBox.addActionListener(e -> {
            t.carriesTorch = torchBox.isSelected();
            persistSoon();
            board.repaint();
            refreshSide();
        });
        body.add(torchBox);
    }
    body.add(Box.createRigidArea(new Dimension(0, 10)));

    // ammunition (combat-only count)
    if (!t.ammo.isEmpty()) {
        body.add(sectionCaption("AMMUNITION (THIS ENCOUNTER)"));
        JPanel ammoRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        ammoRow.setOpaque(false);
        ammoRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (String am : new ArrayList<>(t.ammo.keySet())) {
            JLabel al = new JLabel(am);
            al.setForeground(App.TEXT_LIGHT);
            al.setFont(new Font("SansSerif", Font.PLAIN, 12));
            AmmoItem item = WeaponData.findAmmo(am);
            App.clickable(al, () -> App.showInfoOverlay(al, am, "Ammunition", (item != null ? item.description() : "")
                    + "\n\nThis count is for this encounter only: it starts from " + (PC.equals(t.kind) ? "the character's Equipment" : NPC_DEFAULT_AMMO + " for NPCs")
                    + " when the token is placed and when combat starts, and using it doesn't change the character sheet.", null));
            JSpinner sp = new JSpinner(new SpinnerNumberModel((int) t.ammo.get(am), 0, 999, 1));
            sp.setPreferredSize(new Dimension(64, 28));
            styleSpinner(sp);
            sp.addChangeListener(e -> {
                t.ammo.put(am, (Integer) sp.getValue());
                persistSoon();
                refreshSide();
            });
            ammoRow.add(al);
            ammoRow.add(sp);
        }
        body.add(ammoRow);
        body.add(Box.createRigidArea(new Dimension(0, 10)));
    }
    // conditions (combat-only; any time, not just on its turn)
    JPanel condHead = new JPanel(new BorderLayout(8, 0));
    condHead.setOpaque(false);
    condHead.setAlignmentX(Component.LEFT_ALIGNMENT);
    condHead.setMaximumSize(new Dimension(460, 30));
    condHead.add(sectionCaption("CONDITIONS"), BorderLayout.WEST);
    JButton addCond = Tokens.smallButton("+ Add", "Apply a condition for this encounter");
    condHead.add(addCond, BorderLayout.EAST);
    body.add(condHead);
    if (t.conditions.isEmpty()) body.add(muted("None."));
    else body.add(conditionChips(t, true));
    body.add(Box.createRigidArea(new Dimension(0, 10)));

    // spells: Temporary Hit Points, slots left, Concentration and effects (combat-only)
    boolean slotsShown = isCaster(t);
    if (slotsShown || !t.effects.isEmpty() || !t.concentration.isEmpty() || t.tempHp > 0 || !OBJ.equals(t.kind)) {
        body.add(sectionCaption("SPELLS & TEMPORARY HIT POINTS"));
        JPanel tr = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        tr.setOpaque(false);
        tr.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel tl0 = new JLabel("Temporary HP");
        tl0.setForeground(App.TEXT_MUTED);
        tl0.setFont(new Font("SansSerif", Font.PLAIN, 12));
        App.clickable(tl0, () -> App.showInfoOverlay(tl0, "Temporary Hit Points", t.label,
                "A buffer against damage: damage comes off Temporary Hit Points first. They don't stack (you keep the higher amount), "
                        + "can't be healed, and aren't added to Hit Points. Spells like False Life, Armor of Agathys and Heroism grant them.", null));
        JSpinner tsp = new JSpinner(new SpinnerNumberModel(t.tempHp, 0, 999, 1));
        tsp.setPreferredSize(new Dimension(60, 28));
        styleSpinner(tsp);
        tsp.addChangeListener(e -> {
            t.tempHp = (Integer) tsp.getValue();
            CombatSpells.Effect aoa = CombatSpells.find(t.effects, "Armor of Agathys");
            if (aoa != null && t.tempHp <= 0) removeEffect(t, aoa);
            persistSoon();
            refreshSide();
            board.repaint();
        });
        tr.add(tl0);
        tr.add(tsp);
        body.add(tr);
        if (slotsShown) {
            JLabel sl = new JLabel("<html><div style='width:420px'>Slots left: " + App.escapeHtml(slotsText(t)) + "</div></html>");
            sl.setForeground(App.TEXT_LIGHT);
            sl.setFont(new Font("SansSerif", Font.PLAIN, 12));
            sl.setAlignmentX(Component.LEFT_ALIGNMENT);
            sl.setToolTipText("Click to adjust");
            App.clickable(sl, () -> {
                int[] max = CombatSpells.maxSlots(t.source);
                for (int i = 0; i < 10; i++) if (max[i] > 0) { showSlotEditor(sl, t, i); break; }
            });
            body.add(sl);
        }
        if (!t.concentration.isEmpty()) {
            JLabel cl = new JLabel("◆ Concentrating on " + t.concentration);
            cl.setForeground(App.GOLD);
            cl.setFont(new Font("SansSerif", Font.BOLD, 12));
            cl.setAlignmentX(Component.LEFT_ALIGNMENT);
            App.clickable(cl, () -> showConcentrationInfo(cl, t));
            body.add(cl);
        }
        if (!t.effects.isEmpty()) body.add(effectChips(t));
        body.add(Box.createRigidArea(new Dimension(0, 10)));
    }

    // reactions (tracked on every creature, any time)
    JPanel reactRow = new JPanel(new BorderLayout(8, 0));
    reactRow.setOpaque(false);
    reactRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    reactRow.setMaximumSize(new Dimension(460, 52));
    Pips rp = new Pips("REACTIONS", REACTION_COLOR, t.reactionsPerRound, Math.max(0, t.reactionsPerRound - t.reactionsUsed),
            Math.max(0, t.reactionsPerRound - t.reactionsUsed) + " of " + t.reactionsPerRound + " left");
    rp.setPreferredSize(new Dimension(130, 48));
    reactRow.add(rp, BorderLayout.WEST);
    JLabel dodgeLbl = new JLabel(t.dodging ? "Dodging: attacks against it have Disadvantage until its next turn." : "");
    dodgeLbl.setForeground(new Color(0x7C, 0xD3, 0x8A));
    dodgeLbl.setFont(new Font("SansSerif", Font.PLAIN, 12));
    reactRow.add(dodgeLbl, BorderLayout.CENTER);
    JButton reactEdit = Tokens.smallButton("Use / Restore", "Spend or restore a Reaction (works on any creature's turn)");
    reactRow.add(reactEdit, BorderLayout.EAST);
    body.add(reactRow);
    body.add(Box.createRigidArea(new Dimension(0, 10)));

    JLabel hpCap = sectionCaption("HIT POINTS");
    body.add(hpCap);
    Bar hpBar = new Bar();
    hpBar.setAlignmentX(Component.LEFT_ALIGNMENT);
    Runnable hpRefresh = () -> {
        hpBar.set(t.maxHp <= 0 ? 0 : t.hp / (double) t.maxHp, t.hp + " / " + t.maxHp + " HP" + (t.tempHp > 0 ? "  (+" + t.tempHp + " temp)" : ""), hpColor(t));
        pv.dimmed = t.down();
        pv.repaint();
        where.setText("Square " + colName(t.x) + (t.y + 1) + (t.size > 1 ? " (top-left)" : "") + (t.down() ? "  •  0 HP: " + t.downWord().toUpperCase() : ""));
        where.setForeground(t.down() ? App.ACCENT_HOVER : App.TEXT_MUTED);
    };
    hpRefresh.run();
    App.clickable(hpBar, () -> App.showInfoOverlay(hpBar, "Hit Points", t.label,
            "Damage lowers hit points; at 0 a character falls Unconscious and makes death saving throws (or dies outright if the damage left over "
                    + "equals its Hit Point maximum), and most monsters die. Healing can't go above the maximum. "
                    + "HP changes here are tracked for this map's encounter only.",
            Arrays.asList(App.row("Current", String.valueOf(t.hp)), App.row("Maximum", t.maxHp + (PC.equals(t.kind) ? " (character sheet)" : " (NPC stat block)")))));
    body.add(hpBar);
    body.add(Box.createRigidArea(new Dimension(0, 6)));
    // death saves (characters at 0 HP), rebuilt whenever HP changes here
    JPanel deathHolder = new JPanel(new BorderLayout());
    deathHolder.setOpaque(false);
    deathHolder.setAlignmentX(Component.LEFT_ALIGNMENT);
    Runnable[] deathRefresh = new Runnable[1];
    deathRefresh[0] = () -> {
        deathHolder.removeAll();
        if (PC.equals(t.kind) && t.down()) deathHolder.add(deathSavePanel(t, () -> {
            hpRefresh.run();
            deathRefresh[0].run();
            refreshSide();
            board.repaint();
        }), BorderLayout.CENTER);
        deathHolder.revalidate();
        deathHolder.repaint();
    };
    deathRefresh[0].run();
    body.add(hpControls(t, () -> {
        hpRefresh.run();
        deathRefresh[0].run();
        refreshSide();
        board.repaint();
        persistSoon();
    }));
    body.add(deathHolder);
    body.add(Box.createRigidArea(new Dimension(0, 12)));

    // team / initiative
    JPanel teamRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
    teamRow.setOpaque(false);
    teamRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    JLabel tl = new JLabel("Team");
    tl.setForeground(App.TEXT_MUTED);
    tl.setFont(new Font("SansSerif", Font.PLAIN, 13));
    teamRow.add(tl);
    JComboBox<Integer> tc = teamComboWithNone(t.team);
    tc.addActionListener(e -> {
        Object sel = tc.getSelectedItem();
        t.team = sel instanceof Integer ? (Integer) sel : -1;
        pv.outline = teamColor(t.team);
        pv.repaint();
        teamLbl.setText("● " + teamName(t.team) + (t.team >= 0 ? " (" + teamColorName(t.team) + ")" : ""));
        teamLbl.setForeground(teamColor(t.team));
        if (moveMode) computeReach();
        board.repaint();
        refreshSide();
        persistSoon();
    });
    teamRow.add(tc);
    if (inCombat) {
        JLabel il = new JLabel("   Initiative");
        il.setForeground(App.TEXT_MUTED);
        il.setFont(new Font("SansSerif", Font.PLAIN, 13));
        teamRow.add(il);
        JSpinner is = new JSpinner(new SpinnerNumberModel(t.init, -20, 60, 1));
        is.setPreferredSize(new Dimension(60, 28));
        styleSpinner(is);
        is.addChangeListener(e -> {
            t.init = (Integer) is.getValue();
            sortOrder();
            refreshAll();
            persistSoon();
        });
        teamRow.add(is);
    }
    body.add(teamRow);
    body.add(Box.createRigidArea(new Dimension(0, 14)));

    // actions
    JPanel acts = new JPanel(new BorderLayout());
    acts.setOpaque(false);
    acts.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton remove = App.overlayButton("Remove from Map", false);
    remove.setForeground(App.ACCENT_HOVER);
    remove.addActionListener(e -> App.showConfirmOverlay(remove, "Remove Token",
            "Remove " + t.label + " from the map" + (inCombat ? " and the initiative order" : "") + "? The "
                    + (PC.equals(t.kind) ? "character" : "NPC") + " itself isn't deleted.", "Remove", () -> {
                close[0].run();
                removeToken(t);
            }));
    acts.add(remove, BorderLayout.WEST);
    JPanel rb = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
    rb.setOpaque(false);
    JButton full = App.overlayButton(PC.equals(t.kind) ? "Character Summary" : "Full Stat Block", false);
    full.addActionListener(e -> showSourceDetail(full, t));
    rb.add(full);
    if (inCombat && t == active && !t.down() && moveLeft > 0) {
        JButton mv = App.overlayButton("Move", true);
        mv.addActionListener(e -> {
            close[0].run();
            setMoveMode(true);
        });
        rb.add(mv);
    }
    acts.add(rb, BorderLayout.EAST);
    body.add(acts);

    close[0] = App.showSheetOverlay(anchor, t.label, body, null);
    reopen[0] = () -> {
        close[0].run();
        refreshAll();
        showTokenDetail(anchor, t);
    };
    modEdit.addActionListener(e -> showDamageModsEditor(modEdit, t, reopen[0]));
    addCond.addActionListener(e -> showConditionPicker(addCond, t, reopen[0]));
    reactEdit.addActionListener(e -> {
        close[0].run();
        showReactionEditor(anchor, t);
    });
}

// Amount + Damage / Heal row shared by the token overlay and the Current Turn tab
private static final String UNTYPED = "Untyped";

private JPanel hpControls(Tok t, Runnable after) {
    JPanel box = new JPanel();
    box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
    box.setOpaque(false);
    box.setAlignmentX(Component.LEFT_ALIGNMENT);
    JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    row.setOpaque(false);
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    JSpinner amt = new JSpinner(new SpinnerNumberModel(1, 1, 999, 1));
    amt.setPreferredSize(new Dimension(64, 28));
    amt.setToolTipText("Amount of damage or healing");
    styleSpinner(amt);
    String[] types = new String[CustomAssets.DAMAGE_TYPES.length + 1];
    types[0] = UNTYPED;
    System.arraycopy(CustomAssets.DAMAGE_TYPES, 0, types, 1, CustomAssets.DAMAGE_TYPES.length);
    JComboBox<String> type = new JComboBox<>(types);
    App.styleCombo(type);
    type.setFont(new Font("SansSerif", Font.PLAIN, 12));
    type.setPreferredSize(new Dimension(120, 28));
    type.setToolTipText("Damage type: the creature's resistances, vulnerabilities and immunities apply");
    JButton dmg = App.overlayButton("Damage", false);
    dmg.setForeground(App.ACCENT_HOVER);
    JButton heal = App.overlayButton("Heal", false);
    heal.setForeground(new Color(0x7C, 0xD3, 0x8A));
    dmg.addActionListener(e -> {
        commit(amt);
        String dt = UNTYPED.equals(type.getSelectedItem()) ? "" : String.valueOf(type.getSelectedItem());
        int raw = (Integer) amt.getValue();
        int taken = DamageRules.apply(raw, dt, t.damageMods());
        String why = DamageRules.explain(raw, dt, t.damageMods());
        int lost = dealDamage(t, taken, null, false);
        setStatus(t.label + " takes " + taken + (dt.isEmpty() ? "" : " " + dt.toLowerCase()) + " damage" + (why.isEmpty() ? "" : " [" + why + "]")
                + (lost < taken ? " (" + (taken - lost) + " absorbed by Temporary Hit Points)" : "")
                + (t.down() ? " and is down!" : " (" + t.hp + " / " + t.maxHp + " HP)."));
        after.run();
        flushPrompts(); // Concentration save, Tasha's Hideous Laughter save...
    });
    heal.addActionListener(e -> {
        commit(amt);
        int got = healTok(t, (Integer) amt.getValue());
        setStatus(got > 0 ? t.label + " heals to " + t.hp + " / " + t.maxHp + " HP." : t.label + " regains no Hit Points.");
        after.run();
        flushPrompts();
    });
    row.add(amt);
    row.add(type);
    JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    row2.setOpaque(false);
    row2.setAlignmentX(Component.LEFT_ALIGNMENT);
    row2.add(dmg);
    row2.add(heal);
    box.add(row);
    box.add(row2);
    return box;
}

// Combat-only damage modifiers for one token: each damage type Normal / Resistant / Vulnerable / Immune.
// NPC traits set the defaults; changes here are saved with the map (never on the character sheet or the NPC).
private void showDamageModsEditor(Component anchor, Tok t, Runnable after) {
    JPanel body = new JPanel(new BorderLayout(0, 10));
    body.setOpaque(false);
    JLabel intro = new JLabel("<html><div style='width:420px'>How " + App.escapeHtml(t.label) + " takes each damage type in this encounter"
            + (NPC.equals(t.kind) ? ". Defaults come from the NPC's traits." : " (e.g. a Barbarian's Rage: Resistant to Bludgeoning, Piercing and Slashing).")
            + " Changes stay with this map, not the " + (PC.equals(t.kind) ? "character sheet." : "NPC.") + "</div></html>");
    intro.setForeground(App.TEXT_LIGHT);
    intro.setFont(new Font("SansSerif", Font.PLAIN, 12));
    App.clickable(intro, () -> App.showInfoOverlay(intro, "Damage Modifiers", "Resistance, Vulnerability, Immunity", DamageRules.INFO, null));
    body.add(intro, BorderLayout.NORTH);
    String[] levels = {"Normal", "Resistant", "Vulnerable", "Immune"};
    int[] masks = {0, DamageRules.RESIST, DamageRules.VULN, DamageRules.IMMUNE};
    JPanel grid = new JPanel(new GridLayout(0, 2, 10, 4));
    grid.setOpaque(false);
    Map<String, JComboBox<String>> combos = new LinkedHashMap<>();
    Map<String, Integer> eff = t.damageMods();
    for (String dt : CustomAssets.DAMAGE_TYPES) {
        JPanel cell = new JPanel(new BorderLayout(6, 0));
        cell.setOpaque(false);
        int source = t.sourceMods.getOrDefault(dt, 0);
        JLabel l = new JLabel(dt + (source != 0 ? " *" : ""));
        l.setForeground(App.TEXT_LIGHT);
        l.setFont(new Font("SansSerif", Font.PLAIN, 12));
        l.setPreferredSize(new Dimension(95, 24));
        if (source != 0) l.setToolTipText("NPC trait: " + DamageRules.levelName(source));
        JComboBox<String> c = new JComboBox<>(levels);
        App.styleCombo(c);
        c.setFont(new Font("SansSerif", Font.PLAIN, 12));
        int m = eff.getOrDefault(dt, 0);
        c.setSelectedIndex((m & DamageRules.IMMUNE) != 0 ? 3 : (m & DamageRules.RESIST) != 0 ? 1 : (m & DamageRules.VULN) != 0 ? 2 : 0);
        combos.put(dt, c);
        cell.add(l, BorderLayout.WEST);
        cell.add(c, BorderLayout.CENTER);
        grid.add(cell);
    }
    JPanel center = new JPanel(new BorderLayout(0, 4));
    center.setOpaque(false);
    center.add(grid, BorderLayout.CENTER);
    if (!t.sourceMods.isEmpty()) {
        JLabel star = new JLabel("* set by the NPC's traits");
        star.setForeground(App.TEXT_MUTED);
        star.setFont(new Font("SansSerif", Font.ITALIC, 11));
        center.add(star, BorderLayout.SOUTH);
    }
    body.add(center, BorderLayout.CENTER);
    Runnable[] close = new Runnable[1];
    JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
    btns.setOpaque(false);
    JButton reset = App.overlayButton("Reset to Defaults", false);
    reset.addActionListener(e -> {
        t.modOverrides.clear();
        close[0].run();
        persistSoon();
        after.run();
    });
    JButton cancel = App.overlayButton("Cancel", false);
    cancel.addActionListener(e -> close[0].run());
    JButton save = App.overlayButton("Save", true);
    save.addActionListener(e -> {
        Map<String, Integer> next = new LinkedHashMap<>();
        for (Map.Entry<String, JComboBox<String>> en : combos.entrySet()) {
            int chosen = masks[en.getValue().getSelectedIndex()];
            int src = t.sourceMods.getOrDefault(en.getKey(), 0);
            // keep the trait's exact mask (e.g. Resistant + Vulnerable) when the choice matches its main level
            if (src != 0 && DamageRules.levelName(src).startsWith(levels[en.getValue().getSelectedIndex()])) continue;
            if (chosen != src) next.put(en.getKey(), chosen);
        }
        t.modOverrides = next;
        close[0].run();
        persistSoon();
        after.run();
    });
    btns.add(reset);
    btns.add(cancel);
    btns.add(save);
    body.add(btns, BorderLayout.SOUTH);
    close[0] = App.showSheetOverlay(anchor, "Damage Modifiers: " + t.label, body, null);
}

private static void commit(JSpinner sp) {
    try {
        sp.commitEdit();
    } catch (java.text.ParseException ignored) {
        // keep the last valid value
    }
}

// The NPC's full stat block, or a summary of the character
private void showSourceDetail(Component anchor, Tok t) {
    if (NPC.equals(t.kind)) {
        Map<String, Object> a = CustomAssets.find(CustomAssets.NPCS, t.refId);
        if (a != null) AssetLibraryPanel.showDetail(anchor, CustomAssets.NPCS, a, null);
        return;
    }
    Map<?, ?> rec = t.source;
    if (rec == null) return;
    List<String[]> rows = new ArrayList<>();
    Map<String, Integer> classLevels = CharacterStorage.recClassLevels(rec);
    List<String> cls = new ArrayList<>();
    for (Map.Entry<String, Integer> en : classLevels.entrySet()) cls.add(en.getKey() + " " + en.getValue());
    rows.add(App.row("Class", cls.isEmpty() ? "—" : String.join(" / ", cls)));
    String species = CharacterStorage.recStr(rec, "species");
    rows.add(App.row("Species", species.isEmpty() ? "—" : species));
    String bg = CharacterStorage.recStr(rec, "background");
    rows.add(App.row("Background", bg.isEmpty() ? "—" : bg));
    rows.add(App.row("Armor Class", String.valueOf(t.ac)));
    rows.add(App.row("Max HP", String.valueOf(t.maxHp)));
    rows.add(App.row("Speed", t.speed + " ft."));
    Map<String, Integer> stats = CharacterStorage.recStatsMap(rec);
    StringBuilder sb = new StringBuilder();
    for (String s : GameData.STAT_ORDER) {
        int v = stats.getOrDefault(s, 10);
        sb.append(s).append(' ').append(v).append(" (").append(signedInt(GameData.abilityModifier(v))).append(")   ");
    }
    App.showInfoOverlay(anchor, t.sourceName, "Character",
            sb.toString().trim() + "\n\nOpen Characters on the main menu for the full sheet.", rows);
}

private void showMapInfo() {
    if (asset == null) return;
    int doors = 0;
    for (int[][] grid : new int[][][]{model.hEdges, model.vEdges}) {
        for (int[] row : grid) for (int v : row) if (v == MapEditorPanel.DOOR_CLOSED || v == MapEditorPanel.DOOR_OPEN) doors++;
    }
    List<String[]> rows = new ArrayList<>();
    rows.add(App.row("Size", model.width + " × " + model.height + " squares"));
    rows.add(App.row("Area", model.width * 5 + " ft. × " + model.height * 5 + " ft."));
    rows.add(App.row("Doors", String.valueOf(doors)));
    rows.add(App.row("Pins", String.valueOf(model.pins.size())));
    rows.add(App.row("Default light", Lighting.NAMES[Math.max(0, Math.min(2, model.ambient))]));
    int intact = 0;
    for (MapEditorPanel.Torch tr : model.torches) if (tr.hp > 0) intact++;
    rows.add(App.row("Mounted torches", model.torches.isEmpty() ? "none" : intact + " of " + model.torches.size() + " intact"));
    rows.add(App.row("Tokens", String.valueOf(tokens.size())));
    rows.add(App.row("Combat", inCombat ? "Round " + round : "Not started"));
    String notes = CustomAssets.str(asset, "notes");
    App.showInfoOverlay(board, CustomAssets.str(asset, "name"), "Map", notes.isEmpty() ? "No notes." : notes, rows);
}

// ===============================================================
// Class features (FeatureRuntime runs them from their schema; nothing here knows a feature by name)
//   Uses are a combat-only copy of the sheet's (Tok.featureUses, by pool key), loaded when placed and at Start Combat;
//   pools that refill every turn / round live there too. The Current Turn tab lists the features used on purpose (an
//   Active activation) as buttons coloured by what they cost. Triggered features are offered where their moment happens
//   (attack rolls, saves, checks, damage, turn boundaries, Initiative): those that cost nothing apply on their own, the
//   others are asked about. CombatPanel is the runtime's Host: the board, rolls and turn economy they act through.
// ===============================================================
private void loadFeatures(Tok t) {
    t.featuresLoaded = true;
    t.featureUses = PC.equals(t.kind) && t.source != null ? ClassFeatures.poolsLeft(t.source) : new LinkedHashMap<>();
    t.featureRolls = PC.equals(t.kind) && t.source != null ? ClassFeatures.rollsLeft(t.source, new Random()) : new LinkedHashMap<>();
    t.featurePicks.clear();
}

private static List<ClassFeatures.Active> featuresOf(Tok t) {
    return FeatureRuntime.features(t);
}

private static Color featureColor(String economy) {
    switch (economy == null ? "" : economy) {
        case FeatureSchema.E_ACTION: return ACTION_COLOR;
        case FeatureSchema.E_BONUS: return BONUS_COLOR;
        case FeatureSchema.E_REACTION: return REACTION_COLOR;
        default: return App.GOLD; // no action
    }
}

private static String featureLabel(ClassFeatures.Feature f) {
    int i = f.name.indexOf(": ");
    return i > 0 ? f.name.substring(i + 2) : f.name; // "Font of Magic: Create Spell Slot" -> "Create Spell Slot"
}

// ---------------- the runtime's host ----------------
public List<Tok> creatures() {
    List<Tok> out = new ArrayList<>();
    for (Tok t : tokens) if (!OBJ.equals(t.kind)) out.add(t);
    return out;
}

public boolean inCombat() { return inCombat; }

public int round() { return round; }

public Tok active() { return active; }

public int distance(Tok a, Tok b) { return distanceFt(a, b); }

public int cover(Tok from, Tok to) {
    int[] l = lineOfSight(from, to);
    return l[0] == 1 ? 3 : l[1] > 0 ? 1 : 0;
}

public int light(Tok t) { return levelAt(t); }

public boolean terrain(Tok t, String kind) {
    if (t.x < 0 || t.y < 0 || t.x + t.size > model.width || t.y + t.size > model.height) return false;
    if ("Difficult Terrain".equals(kind)) return difficultAt(t.x, t.y, t.size);
    if ("Underwater".equals(kind)) {
        for (int oy = 0; oy < t.size; oy++) for (int ox = 0; ox < t.size; ox++) if (model.floor[t.y + oy][t.x + ox] == 4) return true;
    }
    return false;
}

public int damage(Tok target, int amount, String type, Tok source) {
    int taken = DamageRules.apply(Math.max(0, amount), type, target.damageMods());
    pendingDamageTypes = type == null || type.isEmpty() ? new ArrayList<>() : new ArrayList<>(Collections.singletonList(type));
    try {
        return taken > 0 ? dealDamage(target, taken, source, false) : 0;
    } finally {
        pendingDamageTypes = new ArrayList<>();
    }
}

public int heal(Tok t, int amount) { return healTok(t, amount); }

public void addCondition(Tok t, String c) {
    if (hasCond(t, c)) return;
    t.conditions.add(c);
    if (CombatConditions.incapacitated(t.conditions) && !t.concentration.isEmpty()) endConcentration(t, "Incapacitated");
}

public void removeCondition(Tok t, String c) {
    t.conditions.removeIf(x -> x.equalsIgnoreCase(c));
}

public boolean hasEconomy(Tok t, String economy) {
    switch (economy == null ? "" : economy) {
        case FeatureSchema.E_REACTION: return inCombat && t.hasReaction();
        case FeatureSchema.E_BONUS: return inCombat && t == active && !bonusAttackUsed;
        case FeatureSchema.E_ACTION: return inCombat && t == active && !actionUsed;
        default: return true;
    }
}

public void spendEconomy(Tok t, String economy) {
    switch (economy == null ? "" : economy) {
        case FeatureSchema.E_REACTION: t.reactionsUsed++; break;
        case FeatureSchema.E_BONUS: bonusAttackUsed = true; break;
        case FeatureSchema.E_ACTION:
            actionUsed = true;
            attackAction = false;
            break;
        default:
    }
}

public void grant(Tok t, String what, int n, Tok toward) {
    boolean mine = inCombat && t == active;
    switch (what) {
        case FeatureSchema.V_EXTRA_ACTION:
            if (mine) {
                actionUsed = false;
                attackAction = false;
                attacksLeft = Math.max(1, t.attacksPerAction);
            }
            break;
        case "Additional Bonus Action": if (mine) bonusAttackUsed = false; break;
        case "Additional Reaction": t.reactionsUsed = Math.max(0, t.reactionsUsed - 1); break;
        case FeatureSchema.V_IMMEDIATE_ATTACK:
            if (toward != null) prompts.add(() -> reactionAttack(t, toward, n)); // an attack right now, part of the feature's use
            break;
        case FeatureSchema.V_ATTACK_ACTION:
            if (mine) t.extraAttacks += n;
            else if (toward != null) prompts.add(() -> reactionAttack(t, toward, n));
            break;
        case FeatureSchema.V_UNARMED_STRIKE:
            if (mine) t.extraStrikes += n;
            else if (toward != null) prompts.add(() -> reactionAttack(t, toward, n));
            break;
        case "Dash":
            if (mine) {
                moveLeft += t.speed;
                if (moveMode) computeReach();
            }
            t.turnActions.add("Dash");
            break;
        case "Disengage":
            if (mine) disengaged = true;
            t.turnActions.add("Disengage");
            break;
        case "Dodge":
            t.dodging = true;
            t.turnActions.add("Dodge");
            break;
        case "Hide": prompts.add(() -> hideCheck(t, "a class feature")); break;
        case FeatureSchema.V_FREE_MOVE:
            t.freeMove += n;
            if (mine) {
                moveLeft += n;
                if (moveMode) computeReach();
            } else {
                note(t.label + " can move up to " + n + " ft. now without provoking Opportunity Attacks (drag its token).");
            }
            break;
        default:
            note(t.label + ": " + FeatureRuntime.grantText(what, n) + " (apply it at the table).");
    }
}

// A reaction attack a feature grants on someone else's turn (Riposte, Retaliation): pick a weapon, then roll
// At the start of its turn a creature may change the option in force of a feature whose choice is made when used
private void repickPrompt(Tok t, ClassFeatures.Active a) {
    List<String> opts = FeatureRuntime.pickOptions(a);
    if (opts.size() < 2 || t.dead) {
        flushPrompts();
        return;
    }
    List<String> labels = new ArrayList<>();
    String cur = FeatureRuntime.picked(t, a);
    for (String o2 : opts) labels.add(o2.equalsIgnoreCase(cur) ? o2 + " (keep)" : o2);
    pickOverlay(t.label + ": " + a.f.name, "Change " + a.f.name + " at the start of the turn" + (cur.isEmpty() ? "" : " (now: " + cur + ")") + "?", labels, i -> {
        FeatureRuntime.setPick(t, a, opts.get(i));
        persistSoon();
        refreshAll();
        flushPrompts();
    });
}

private boolean featureAttack; // the next attack roll overlay is a class feature's attack (reactionAttack)

private void reactionAttack(Tok t, Tok target, int n) {
    if (t.down() || target == null || target.down() || !tokens.contains(target)) {
        flushPrompts();
        return;
    }
    List<WeaponRules.Attack> ok = new ArrayList<>();
    for (WeaponRules.Attack a : t.attacks) if (checkTarget(t, target, a).ok) ok.add(a);
    if (ok.isEmpty()) {
        note(t.label + " has no attack that reaches " + target.label + ".");
        flushPrompts();
        return;
    }
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    body.add(muted(t.label + " can attack " + target.label + " (a feature's reaction attack). Pick a weapon:"));
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    Runnable[] close = new Runnable[1];
    for (WeaponRules.Attack a : ok) {
        JButton b = App.overlayButton(a.name + " (" + WeaponRules.signed(a.toHit) + ", " + a.damageText() + ")", false);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.addActionListener(e -> {
            close[0].run();
            featureAttack = true;
            showAttackRoll(board, t, target, a, checkTarget(t, target, a), true);
        });
        body.add(b);
        body.add(Box.createRigidArea(new Dimension(0, 4)));
    }
    close[0] = App.showSheetOverlay(board, t.label + ": attack " + target.label, body, null, this::flushPrompts);
}

// Forced movement and teleports: pushes / pulls follow a straight line and stop at walls and creatures; a teleport or a
// move in any direction lets the player pick the square (the board highlights where it can go)
public void move(Tok t, Tok from, String how, int ft) {
    int steps = Math.max(0, ft / 5);
    if (steps == 0 || t == null) return;
    if (FeatureSchema.V_PUSH.equals(how) || FeatureSchema.V_PULL.equals(how)) {
        if (from == null || from == t) return;
        int dx = Integer.signum((t.x + t.size / 2) - (from.x + from.size / 2)), dy = Integer.signum((t.y + t.size / 2) - (from.y + from.size / 2));
        if (FeatureSchema.V_PULL.equals(how)) { dx = -dx; dy = -dy; }
        if (dx == 0 && dy == 0) dx = 1;
        int moved = 0;
        for (int i = 0; i < steps; i++) {
            if (FeatureSchema.V_PULL.equals(how) && distanceFt(t, from) <= 5) break;
            if (!canStep(t, t.x, t.y, dx, dy) || !fits(t, t.size, t.x + dx, t.y + dy, true)) break;
            Map<Tok, int[]> previous = positions();
            t.x += dx;
            t.y += dy;
            queueOffers(proximityOffers(previous, t));
            moved++;
        }
        if (moved > 0) note(t.label + " is " + (FeatureSchema.V_PULL.equals(how) ? "pulled " : "pushed ") + moved * 5 + " ft.");
        return;
    }
    startTeleport(t, ft);
}

// Teleport placement: squares within `ft` the creature fits in (line of sight not needed for the highlight; it's on the player)
private Tok teleporting;
private int teleportFt;

private boolean teleportOk(Tok t, int x, int y) {
    if (x + t.size > model.width || y + t.size > model.height) return false;
    return (x != t.x || y != t.y) && distanceAt(t, x, y, t.size) <= teleportFt && fits(t, t.size, x, y, true);
}

private void startTeleport(Tok t, int ft) {
    teleporting = t;
    teleportFt = ft;
    setStatus(t.label + " can move up to " + ft + " ft. (teleport): click a highlighted square, or Esc to stay.");
    board.repaint();
}

public int[] slots(Tok t) {
    if (!t.slotsLoaded) loadSlots(t);
    return t.slots;
}

public int[] maxSlots(Tok t) { return maxSlotsOf(t); }

static final String FEATURE_CAST = "★ "; // free casts a feature granted in this encounter: freeCasts key = this + spell name

public void freeCast(Tok t, String key, String spell, int n) {
    t.freeCasts.merge(FEATURE_CAST + spell, n, Integer::sum);
}

public void shape(Tok t, CombatSpells.Effect e) {
    // addEffect already re-reads the token in its form
}

public void concentrate(Tok t, String what) { startConcentration(t, what); }

public FeatureRuntime.SaveResult save(Tok who, String ability, int dc, Tok source) {
    SaveRoll r = rollSave(who, ability, dc, 0, false, false, source, "save");
    FeatureRuntime.SaveResult s = new FeatureRuntime.SaveResult();
    s.success = r.success;
    s.natural = r.natural;
    s.total = r.total;
    return s;
}

public Random rng() { return rng; }

// ---------------- offers ----------------
// Asks about each optional offer in turn (free ones were already applied by the runtime), then runs `then`
private void presentOffers(List<FeatureRuntime.Offer> offers, Runnable then) {
    if (offers == null || offers.isEmpty()) {
        if (then != null) then.run();
        return;
    }
    FeatureRuntime.Offer o = offers.get(0);
    List<FeatureRuntime.Offer> rest = new ArrayList<>(offers.subList(1, offers.size()));
    if (!stillOffered(o)) {
        presentOffers(rest, then);
        return;
    }
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    JLabel l = new JLabel("<html><div style='width:420px'><b>" + App.escapeHtml(o.owner.label) + "</b> can use <b>" + App.escapeHtml(o.name()) + "</b>"
            + (o.economy.isEmpty() ? "" : " (" + App.escapeHtml(o.economy) + ")") + offerCost(o) + ".<br><span style='color:#aaa5a0'>"
            + App.escapeHtml(CustomAssets.snippet(o.a.f.description, 260)) + "</span></div></html>");
    l.setForeground(App.TEXT_LIGHT);
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(l);
    body.add(Box.createRigidArea(new Dimension(0, 10)));
    Runnable[] close = new Runnable[1];
    boolean[] chosen = {false};
    JButton use = App.overlayButton("Use " + o.name(), true);
    JButton skip = App.overlayButton("Not now", false);
    use.addActionListener(e -> {
        chosen[0] = true;
        close[0].run();
        withChoices(o, () -> {
            FeatureRuntime.apply(o);
            persistSoon();
            refreshAll();
            presentOffers(rest, then);
        });
    });
    skip.addActionListener(e -> close[0].run());
    JPanel foot = new JPanel(new BorderLayout());
    foot.setOpaque(false);
    foot.setAlignmentX(Component.LEFT_ALIGNMENT);
    foot.add(skip, BorderLayout.WEST);
    foot.add(use, BorderLayout.EAST);
    body.add(foot);
    close[0] = App.showSheetOverlay(board, o.owner.label + ": " + o.name() + "?", body, use, () -> {
        if (!chosen[0]) presentOffers(rest, then);
    });
}

// Asks what a feature needs before it's used: which stored roll replaces the d20 (Portent), which option is in force
// (a choice made when used: Starry Form's constellation). Then runs `then`.
private void withChoices(FeatureRuntime.Offer o, Runnable then) {
    if (FeatureRuntime.usesStoredRoll(o.a) && o.stored < 0) {
        List<Integer> left = FeatureRuntime.storedRolls(o.owner, o.a);
        if (left.size() > 1) {
            List<String> labels = new ArrayList<>();
            for (int v : left) labels.add(String.valueOf(v));
            pickOverlay(o.owner.label + ": " + o.name(), "Which stored roll replaces the d20?", labels, i -> {
                o.stored = i;
                withChoices(o, then);
            });
            return;
        }
        o.stored = 0;
    }
    if (o.a.f.pickUse && o.option == null) {
        List<String> opts = FeatureRuntime.pickOptions(o.a);
        if (opts.size() > 1) {
            pickOverlay(o.owner.label + ": " + o.name(), "Choose one:", opts, i -> {
                o.option = opts.get(i);
                withChoices(o, then);
            });
            return;
        }
    }
    then.run();
}

// A small overlay of buttons; picking one closes it and passes its index on
private void pickOverlay(String title, String prompt, List<String> labels, java.util.function.IntConsumer pick) {
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    body.add(muted(prompt));
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    row.setOpaque(false);
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    Runnable[] close = new Runnable[1];
    for (int i = 0; i < labels.size(); i++) {
        int idx = i;
        JButton b = App.overlayButton(labels.get(i), true);
        b.addActionListener(e -> {
            close[0].run();
            pick.accept(idx);
        });
        row.add(b);
    }
    body.add(row);
    close[0] = App.showSheetOverlay(board, title, body, null);
}

// One total divided among creatures (targeting.split): the total is rolled now, the player sets each creature's share
private void chooseShares(Tok t, ClassFeatures.Active a, FeatureRuntime.Offer o, Runnable then) {
    List<Tok> who = o.targets != null ? new ArrayList<>(o.targets) : FeatureRuntime.candidates(t, a);
    int total = FeatureRuntime.rollSplitTotal(o);
    if (who.size() <= 1) {
        o.shares = new LinkedHashMap<>();
        for (Tok x : who) o.shares.put(x, total);
        then.run();
        return;
    }
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    body.add(muted(a.f.name + " rolled " + total + ". Divide it among the creatures:"));
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    Map<Tok, JSpinner> spins = new LinkedHashMap<>();
    JLabel left = muted("");
    Runnable sum = () -> {
        int s = 0;
        for (JSpinner sp : spins.values()) s += (Integer) sp.getValue();
        left.setText(s <= total ? (total - s) + " left to give" : "That's " + (s - total) + " more than " + total + ".");
        left.setForeground(s <= total ? App.TEXT_MUTED : App.ACCENT_HOVER);
    };
    int i = 0;
    for (Tok x : who) {
        int even = total / who.size() + (i++ < total % who.size() ? 1 : 0);
        JSpinner sp = AssetLibraryPanel.spinner(even, 0, total);
        sp.addChangeListener(e -> sum.run());
        spins.put(x, sp);
        JLabel l = new JLabel(x.label + (x == t ? " (you)" : "") + " · " + x.hp + "/" + x.maxHp + " HP");
        l.setForeground(App.TEXT_LIGHT);
        JPanel r = new JPanel(new BorderLayout(8, 0));
        r.setOpaque(false);
        r.setAlignmentX(Component.LEFT_ALIGNMENT);
        r.setMaximumSize(new Dimension(420, 34));
        r.add(l, BorderLayout.CENTER);
        r.add(sp, BorderLayout.EAST);
        body.add(r);
    }
    left.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(left);
    sum.run();
    Runnable[] close = new Runnable[1];
    JButton go = App.overlayButton("Use " + a.f.name, true);
    go.setAlignmentX(Component.LEFT_ALIGNMENT);
    go.addActionListener(e -> {
        int s = 0;
        for (JSpinner sp : spins.values()) s += (Integer) sp.getValue();
        if (s > total) return;
        o.shares = new LinkedHashMap<>();
        for (Map.Entry<Tok, JSpinner> en : spins.entrySet()) o.shares.put(en.getKey(), (Integer) en.getValue().getValue());
        close[0].run();
        then.run();
    });
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    body.add(go);
    close[0] = App.showSheetOverlay(board, a.f.name, body, go);
}

private boolean stillOffered(FeatureRuntime.Offer o) {
    if (o.applied || o.owner.dead) return false;
    if (!o.economy.isEmpty() && !hasEconomy(o.owner, o.economy)) return false;
    return FeatureRuntime.canPay(o.owner, o.a);
}

private String offerCost(FeatureRuntime.Offer o) {
    int left = FeatureRuntime.usesLeft(o.owner, o.a);
    if (left < 0) return "";
    return ", " + left + " use" + (left == 1 ? "" : "s") + " left";
}

// Queues a trigger's optional offers as a prompt (shown with the others once the current overlay closes)
private void queueOffers(List<FeatureRuntime.Offer> offers) {
    if (offers == null || offers.isEmpty()) return;
    prompts.add(() -> presentOffers(offers, this::flushPrompts));
}

// ---------------- the Current Turn tab's CLASS FEATURES block ----------------
private void addFeatureSection(Tok t, boolean incap) {
    List<ClassFeatures.Active> all = featuresOf(t);
    List<ClassFeatures.Active> usable = new ArrayList<>();
    for (ClassFeatures.Active a : all) {
        Map<String, Object> act = FeatureRuntime.activeEntry(a);
        if (act != null && !FeatureSchema.E_OUTSIDE.equals(CustomAssets.str(act, "economy"))) usable.add(a);
    }
    List<CombatSpells.Effect> sustained = new ArrayList<>(FeatureRuntime.extendable(t));
    for (CombatSpells.Effect e : t.effects) if (e.feature && e.sustain && e.caster.equals(t.uid) && !sustained.contains(e)) sustained.add(e);
    if (usable.isEmpty() && sustained.isEmpty() && formEffect(t) == null) return;
    addSide(sectionCaption("CLASS FEATURES"));
    JPanel grid = new JPanel(new GridLayout(0, 2, 6, 6));
    grid.setOpaque(false);
    for (ClassFeatures.Active a : usable) {
        String why = FeatureRuntime.blocker(t, a);
        int left = FeatureRuntime.usesLeft(t, a);
        String eco = CustomAssets.str(FeatureRuntime.activeEntry(a), "economy");
        String label = featureLabel(a.f) + (left >= 0 ? " (" + left + ")" : "");
        String what = String.join(" · ", ClassFeatures.mechanics(a.f, t.source, a.clsLevel, all, a.cls));
        JButton b = economyButton(label, featureColor(eco),
                "<html><div style='width:320px'><b>" + App.escapeHtml(a.f.name) + "</b> (" + App.escapeHtml(a.source) + ")<br>"
                        + App.escapeHtml(why.isEmpty() ? what : why) + "</div></html>");
        b.setEnabled(why.isEmpty());
        b.addActionListener(e -> useFeature(b, t, a));
        grid.add(b);
    }
    for (CombatSpells.Effect e : sustained) {
        boolean extended = t.sustained || FeatureRuntime.eventSince(t, FeatureSchema.V_EXTENDED, e) || FeatureRuntime.eventSince(t, FeatureSchema.V_ATTACKED, e)
                || FeatureRuntime.eventSince(t, FeatureSchema.V_FORCED_SAVE, e);
        JButton ext = economyButton("Extend " + e.spell, BONUS_COLOR, extended ? e.spell + " is already kept going this round (it attacked, forced a save or was extended)."
                : "Bonus Action: keep " + e.spell + " going until the end of your next turn without attacking");
        ext.setEnabled(!incap && !bonusAttackUsed && !extended && t == active);
        ext.addActionListener(ev -> {
            bonusAttackUsed = true;
            t.sustained = true;
            FeatureRuntime.count(t, FeatureSchema.V_EXTENDED);
            setStatus(t.label + " extends " + e.spell + " (Bonus Action).");
            persistSoon();
            refreshAll();
        });
        grid.add(ext);
    }
    // Wild Shape: leave the form early as a Bonus Action
    CombatSpells.Effect shapeFx = formEffect(t);
    if (shapeFx != null) {
        Map<String, Object> form = formOf(t);
        JButton leave = economyButton("Leave " + (form == null ? "form" : CustomAssets.str(form, "name")), BONUS_COLOR,
                "Bonus Action: end " + shapeFx.spell + " and return to " + t.label + "'s own form");
        leave.setEnabled(!bonusAttackUsed && t == active);
        leave.addActionListener(ev -> {
            bonusAttackUsed = true;
            removeEffect(t, shapeFx);
            setStatus(t.label + " leaves " + shapeFx.spell + " (Bonus Action).");
            persistSoon();
            refreshAll();
        });
        grid.add(leave);
    }
    grid.setMaximumSize(new Dimension(400, ((grid.getComponentCount() + 1) / 2) * 42));
    addSide(grid);
    // uses left per pool (combat copy): click to adjust
    List<String> pools = new ArrayList<>();
    for (ClassFeatures.Active a : ClassFeatures.active(t.source)) {
        if (!a.f.hasUses()) continue;
        Integer v = t.featureUses.get(a.key());
        pools.add(a.f.name + " " + (v == null ? ClassFeatures.maxUses(a, t.source) : v) + "/" + ClassFeatures.maxUses(a, t.source));
    }
    if (!pools.isEmpty()) {
        gap(4);
        JLabel pl = new JLabel("<html><div style='width:280px'>" + App.escapeHtml(String.join("   •   ", pools)) + "</div></html>");
        pl.setForeground(App.TEXT_MUTED);
        pl.setFont(new Font("SansSerif", Font.PLAIN, 12));
        pl.setToolTipText("Feature uses left in this encounter (copied from the sheet). Click to adjust.");
        App.clickable(pl, () -> showFeatureUsesEditor(pl, t));
        addSide(pl);
    }
    gap(10);
}

// Adjust a token's feature uses for this encounter (the sheet isn't changed)
private void showFeatureUsesEditor(Component anchor, Tok t) {
    List<ClassFeatures.Active> all = ClassFeatures.active(t.source);
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    body.add(muted("Uses left in this encounter. They were copied from " + t.label + "'s sheet; changes here stay in combat."));
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    Map<String, JSpinner> spins = new LinkedHashMap<>();
    for (ClassFeatures.Active a : all) {
        if (!a.f.hasUses()) continue;
        int max = ClassFeatures.maxUses(a, t.source);
        Integer cur = t.featureUses.get(a.key());
        JSpinner sp = new JSpinner(new SpinnerNumberModel(Math.min(max, cur == null ? max : cur), 0, Math.max(0, max), 1));
        sp.setPreferredSize(new Dimension(64, 28));
        styleSpinner(sp);
        JPanel r = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        r.setOpaque(false);
        r.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel l = new JLabel(a.f.name + " (max " + max + ", " + a.f.recharge + ")");
        l.setForeground(App.TEXT_LIGHT);
        r.add(l);
        r.add(sp);
        body.add(r);
        spins.put(a.key(), sp);
    }
    Runnable[] close = new Runnable[1];
    JButton ok = App.overlayButton("Save", true);
    ok.addActionListener(e -> {
        for (Map.Entry<String, JSpinner> en : spins.entrySet()) {
            commit(en.getValue());
            t.featureUses.put(en.getKey(), (Integer) en.getValue().getValue());
        }
        close[0].run();
        persistSoon();
        refreshAll();
    });
    JPanel foot = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
    foot.setOpaque(false);
    foot.setAlignmentX(Component.LEFT_ALIGNMENT);
    foot.add(ok);
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    body.add(foot);
    close[0] = App.showSheetOverlay(board, "Feature uses: " + t.label, body, ok);
}

// Using a feature: the choices it needs first (Metamagic option, slot to create / convert, form, damage type, targets,
// points to spend), then FeatureRuntime.apply
private void useFeature(Component anchor, Tok t, ClassFeatures.Active a) {
    if (animating) return;
    FeatureRuntime.Offer o = FeatureRuntime.prepare(t, a);
    if (o == null) return;
    if (ClassFeatures.C_METAMAGIC.equals(a.f.choiceKind)) {
        chooseMetamagic(t, a);
        return;
    }
    for (Map<String, Object> e : FeatureRuntime.effects(a)) {
        List<String> v = FeatureSchema.values(e);
        if (FeatureSchema.F_RESOURCE.equals(e.get("type")) && (v.contains(FeatureSchema.V_TO_SLOT) || v.contains(FeatureSchema.V_FROM_SLOT))) {
            showFontOfMagic(t, a, o, v.contains(FeatureSchema.V_TO_SLOT), e);
            return;
        }
    }
    continueUse(t, a, o);
}

private void continueUse(Tok t, ClassFeatures.Active a, FeatureRuntime.Offer o) {
    boolean shape = false;
    List<String> types = new ArrayList<>();
    for (Map<String, Object> e : FeatureRuntime.effects(a)) {
        if (FeatureSchema.F_SHAPE.equals(e.get("type"))) shape = true;
        if (FeatureSchema.F_DAMAGE.equals(e.get("type"))) for (String ty : FeatureSchema.sub(e, FeatureSchema.V_DMG_TYPE)) if (!types.contains(ty)) types.add(ty);
    }
    if (shape && o.form.isEmpty()) {
        chooseForm(t, a, id -> {
            o.form = id;
            continueUse(t, a, o);
        });
        return;
    }
    // an option chosen each time it's used (Starry Form's constellation)
    if (a.f.pickUse && o.option == null && FeatureRuntime.pickOptions(a).size() > 1) {
        withChoices(o, () -> continueUse(t, a, o));
        return;
    }
    // one total divided among the creatures it affects: picked targets first, then the shares
    if (FeatureRuntime.splits(a) && o.shares == null && (!FeatureRuntime.picksTargets(a) || o.targets != null)) {
        chooseShares(t, a, o, () -> continueUse(t, a, o));
        return;
    }
    if (types.size() > 1 && o.damageType == null) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        row.setOpaque(false);
        Runnable[] close = new Runnable[1];
        for (String ty : types) {
            JButton b = App.overlayButton(ty, true);
            b.addActionListener(e -> {
                close[0].run();
                o.damageType = ty;
                continueUse(t, a, o);
            });
            row.add(b);
        }
        JPanel body = new JPanel(new BorderLayout(0, 10));
        body.setOpaque(false);
        body.add(muted("Damage type for " + a.f.name + ":"), BorderLayout.NORTH);
        body.add(row, BorderLayout.CENTER);
        close[0] = App.showSheetOverlay(board, a.f.name, body, null);
        return;
    }
    if (FeatureRuntime.picksTargets(a) && o.targets == null) {
        pickFeatureTargets(t, a, targets -> {
            o.targets = targets;
            continueUse(t, a, o);
        });
        return;
    }
    if (CustomAssets.bool(FeatureRuntime.uses(a), "spendAny") && o.spend < 0) {
        chooseSpendAmount(t, a, o);
        return;
    }
    finishUse(o);
}

private void finishUse(FeatureRuntime.Offer o) {
    FeatureRuntime.apply(o);
    pendingForm = "";
    persistSoon();
    refreshAll();
    flushPrompts();
}

// One target: a list to click; several: checkboxes (all preselected for an area); creatures the feature can't affect are left out
private void pickFeatureTargets(Tok t, ClassFeatures.Active a, java.util.function.Consumer<List<Tok>> then) {
    List<Tok> cands = FeatureRuntime.candidates(t, a);
    int max = FeatureRuntime.maxTargets(t, a);
    boolean group = max != 1;
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    body.add(muted(cands.isEmpty() ? "No creature " + a.f.name + " can affect is in range." : group ? "Creatures it affects" + (max > 1 ? " (up to " + max + ")" : "") + ":" : "Choose a creature:"));
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    Runnable[] close = new Runnable[1];
    Map<Tok, JCheckBox> boxes = new LinkedHashMap<>();
    for (Tok o : cands) {
        JPanel r = new JPanel(new BorderLayout(8, 0));
        r.setOpaque(true);
        r.setBackground(App.SHEET_ROW_ALT);
        r.setBorder(new EmptyBorder(4, 6, 4, 6));
        r.setAlignmentX(Component.LEFT_ALIGNMENT);
        r.setMaximumSize(new Dimension(520, 44));
        r.add(new Tokens.Preview(o.style, o.label, 28, teamColor(o.team)), BorderLayout.WEST);
        JLabel l = new JLabel("<html><b>" + App.escapeHtml(o.label) + "</b>  <span style='color:#aaa5a0'>" + (o == t ? "you" : distanceFt(t, o) + " ft.")
                + " · " + o.hp + "/" + o.maxHp + " HP</span></html>");
        l.setForeground(App.TEXT_LIGHT);
        r.add(l, BorderLayout.CENTER);
        if (group) {
            JCheckBox cb = new JCheckBox("", max == 0 || boxes.size() < max);
            cb.setOpaque(false);
            boxes.put(o, cb);
            r.add(cb, BorderLayout.EAST);
        } else {
            App.clickable(r, () -> {
                close[0].run();
                then.accept(new ArrayList<>(Collections.singletonList(o)));
            });
        }
        body.add(r);
        body.add(Box.createRigidArea(new Dimension(0, 4)));
    }
    JLabel err = new JLabel(" ");
    err.setForeground(App.ACCENT_HOVER);
    err.setAlignmentX(Component.LEFT_ALIGNMENT);
    if (group) {
        body.add(err);
        JButton go = App.overlayButton("Use " + a.f.name, true);
        go.addActionListener(e -> {
            List<Tok> sel = new ArrayList<>();
            for (Map.Entry<Tok, JCheckBox> en : boxes.entrySet()) if (en.getValue().isSelected()) sel.add(en.getKey());
            if (max > 0 && sel.size() > max) {
                err.setText("Pick at most " + max + ".");
                return;
            }
            close[0].run();
            then.accept(sel);
        });
        JPanel foot = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        foot.setOpaque(false);
        foot.setAlignmentX(Component.LEFT_ALIGNMENT);
        foot.add(go);
        body.add(Box.createRigidArea(new Dimension(0, 6)));
        body.add(foot);
    }
    close[0] = App.showSheetOverlay(board, a.f.name + ": " + (group ? "targets" : "choose a target"), body, null);
}

// Pools of points (Lay on Hands): how many to spend, and whether to also end the conditions it can cure
private void chooseSpendAmount(Tok t, ClassFeatures.Active a, FeatureRuntime.Offer o) {
    int left = Math.max(0, FeatureRuntime.usesLeft(t, a));
    Tok target = o.targets == null || o.targets.isEmpty() ? t : o.targets.get(0);
    int missing = Math.max(0, target.maxHp - target.hp);
    boolean heals = false;
    List<String> curable = new ArrayList<>();
    int cureCost = 0;
    for (Map<String, Object> e : FeatureRuntime.effects(a)) {
        if (FeatureSchema.F_HEAL.equals(e.get("type"))) heals = true;
        if (FeatureSchema.F_REMOVE.equals(e.get("type"))) {
            cureCost = Math.max(cureCost, CustomAssets.intVal(e, "cost", 0));
            for (String c : FeatureSchema.values(e)) if (hasCond(target, c)) curable.add(c);
        }
    }
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    body.add(muted(a.f.name + ": " + left + " left. " + target.label + " is missing " + missing + " Hit Points."));
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    JSpinner amount = new JSpinner(new SpinnerNumberModel(Math.min(left, Math.max(missing, heals ? 1 : 0)), 0, left, 1));
    amount.setPreferredSize(new Dimension(70, 28));
    styleSpinner(amount);
    JPanel r = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    r.setOpaque(false);
    r.setAlignmentX(Component.LEFT_ALIGNMENT);
    r.add(muted2(heals ? "To spend on healing:" : "To spend:"));
    r.add(amount);
    body.add(r);
    JCheckBox cure = null;
    if (!curable.isEmpty()) {
        cure = new JCheckBox("Also end " + String.join(", ", curable) + (cureCost > 0 ? " (" + cureCost + " more each)" : ""), false);
        cure.setOpaque(false);
        cure.setForeground(App.TEXT_LIGHT);
        cure.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(cure);
    }
    JLabel err = new JLabel(" ");
    err.setForeground(App.ACCENT_HOVER);
    err.setAlignmentX(Component.LEFT_ALIGNMENT);
    body.add(err);
    Runnable[] close = new Runnable[1];
    JButton go = App.overlayButton("Use " + a.f.name, true);
    final JCheckBox cureF = cure;
    final int each = cureCost, cures = curable.size();
    go.addActionListener(e -> {
        commit(amount);
        int pts = (Integer) amount.getValue();
        boolean doCure = cureF != null && cureF.isSelected();
        if (pts + (doCure ? each * cures : 0) > left) {
            err.setText("Not enough: " + left + " left.");
            return;
        }
        if (pts <= 0 && !doCure) {
            err.setText("Spend at least 1.");
            return;
        }
        close[0].run();
        o.spend = pts;
        if (!doCure) o.skip.add(FeatureSchema.F_REMOVE);
        if (pts <= 0) o.skip.add(FeatureSchema.F_HEAL);
        finishUse(o);
    });
    JPanel foot = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
    foot.setOpaque(false);
    foot.setAlignmentX(Component.LEFT_ALIGNMENT);
    foot.add(go);
    body.add(foot);
    close[0] = App.showSheetOverlay(board, a.f.name + ": " + target.label, body, go);
}

// Wild Shape: the creature form picked when the feature is used (an NPC id; "" outside that flow)
private String pendingForm = "";

// The forms a shape feature lets `t` take: its picks on the sheet that still fit the limits at its level
private List<Map<String, Object>> knownForms(Tok t, ClassFeatures.Active a) {
    List<Map<String, Object>> out = new ArrayList<>();
    if (t.source == null) return out;
    ClassFeatures.Active chooser = a;
    if (!ClassFeatures.C_FORM.equals(a.f.choiceKind)) { // forms chosen on another feature of the class
        for (ClassFeatures.Active o : featuresOf(t)) if (o.cls.equals(a.cls) && ClassFeatures.C_FORM.equals(o.f.choiceKind)) chooser = o;
    }
    if (!ClassFeatures.C_FORM.equals(chooser.f.choiceKind)) return out;
    for (String n : ClassFeatures.choices(t.source, chooser)) {
        Map<String, Object> npc = ClassFeatures.formNpc(n);
        if (npc != null && ClassFeatures.formAllowed(chooser.f, npc, chooser.clsLevel)) out.add(npc);
    }
    return out;
}

// Pick one of the known forms (each row shows its numbers; ⓘ opens the full stat block)
private void chooseForm(Tok t, ClassFeatures.Active a, java.util.function.Consumer<String> then) {
    List<Map<String, Object>> forms = knownForms(t, a);
    if (forms.isEmpty()) {
        setStatus("Choose " + a.f.name + " forms on the character sheet first.");
        return;
    }
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    body.add(muted(t.label + " keeps its Hit Points, mental scores and proficiencies; the form gives size, Speed, AC, attacks and STR / DEX / CON."));
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    Runnable[] close = new Runnable[1];
    for (Map<String, Object> n : forms) {
        JPanel r = new JPanel(new BorderLayout(6, 0));
        r.setOpaque(false);
        r.setAlignmentX(Component.LEFT_ALIGNMENT);
        r.setMaximumSize(new Dimension(560, 58));
        JButton b = App.overlayButton("", false);
        b.setHorizontalAlignment(SwingConstants.LEFT);
        List<String> atk = new ArrayList<>();
        for (WeaponRules.Attack at : WeaponRules.npcAttacks(n)) atk.add(at.name + " " + WeaponRules.signed(at.toHit) + " (" + at.damageText() + ")");
        b.setText("<html><b>" + App.escapeHtml(CustomAssets.str(n, "name")) + "</b>  <span style='color:#aaa5a0'>" + App.escapeHtml(
                CustomAssets.str(n, "size") + " · CR " + CustomAssets.str(n, "cr") + " · AC " + CustomAssets.intVal(n, "ac", 10) + " · " + CustomAssets.str(n, "speed"))
                + "</span><br><span style='color:#d4af37'>" + App.escapeHtml(String.join(", ", atk)) + "</span></html>");
        b.addActionListener(e -> {
            close[0].run();
            then.accept(CustomAssets.str(n, "id"));
        });
        r.add(b, BorderLayout.CENTER);
        JButton info = Tokens.smallButton("i", "Full stat block");
        info.addActionListener(e -> App.showInfoOverlay(info, CustomAssets.str(n, "name"), "Creature form", CustomAssets.npcStatText(n), null));
        r.add(info, BorderLayout.EAST);
        body.add(r);
        body.add(Box.createRigidArea(new Dimension(0, 4)));
    }
    JScrollPane sp = new JScrollPane(body);
    App.applyDarkScrollBar(sp);
    sp.setBorder(null);
    sp.setOpaque(false);
    sp.getViewport().setOpaque(false);
    sp.setPreferredSize(new Dimension(600, Math.min(440, body.getPreferredSize().height + 10)));
    close[0] = App.showSheetOverlay(board, a.f.name + ": choose a form", sp, null);
}

// Metamagic: pick one of the options chosen on the sheet; its Sorcery Point cost is spent (apply its effect to the spell)
private void chooseMetamagic(Tok t, ClassFeatures.Active a) {
    int left = Math.max(0, FeatureRuntime.usesLeft(t, a));
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    body.add(muted("Spend Sorcery Points (" + left + " left) on one of your Metamagic options, then cast the spell it changes. "
            + "Its effect on the spell is applied by hand."));
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    Runnable[] close = new Runnable[1];
    for (String opt : ClassFeatures.choices(t.source, a)) {
        int cost = ClassFeatures.METAMAGIC.getOrDefault(opt, Math.max(1, a.f.cost));
        JButton b = App.overlayButton("", false);
        b.setHorizontalAlignment(SwingConstants.LEFT);
        b.setText("<html><b>" + App.escapeHtml(opt) + "</b>  <span style='color:#d4af37'>" + cost + " point" + (cost == 1 ? "" : "s") + "</span><br><span style='color:#aaa5a0'>"
                + App.escapeHtml(CustomAssets.snippet(ClassFeatures.optionInfo(ClassFeatures.C_METAMAGIC, opt), 120)) + "</span></html>");
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.setMaximumSize(new Dimension(520, 64));
        b.setEnabled(left >= cost);
        b.addActionListener(e -> {
            close[0].run();
            FeatureRuntime.spendUses(t, a, cost);
            setStatus(t.label + " uses " + opt + " (" + cost + " Sorcery Point" + (cost == 1 ? "" : "s") + ", " + FeatureRuntime.usesLeft(t, a) + " left). "
                    + ClassFeatures.optionInfo(ClassFeatures.C_METAMAGIC, opt));
            persistSoon();
            refreshAll();
        });
        body.add(b);
        body.add(Box.createRigidArea(new Dimension(0, 4)));
    }
    if (ClassFeatures.choices(t.source, a).isEmpty()) body.add(muted("Choose Metamagic options on the character sheet first."));
    close[0] = App.showSheetOverlay(board, a.f.name, body, null);
}

// Turning a pool into spell slots and back (Modify Resource: Convert Uses to a Spell Slot / Convert a Spell Slot to Uses)
private void showFontOfMagic(Tok t, ClassFeatures.Active a, FeatureRuntime.Offer o, boolean create, Map<String, Object> e) {
    List<String> pools = FeatureSchema.sub(e, FeatureSchema.V_CUSTOM_RES);
    ClassFeatures.Active pool = pools.isEmpty() ? null : FeatureRuntime.poolByName(t, pools.get(0));
    if (pool == null) {
        setStatus(a.f.name + ": no pool to convert.");
        return;
    }
    int left = FeatureRuntime.resourceLeft(t, pool.f.name);
    int max = ClassFeatures.maxUses(pool, t.source);
    slots(t);
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setOpaque(false);
    body.add(muted(create ? "Spend " + pool.f.name + " (" + left + " left) to create a spell slot. It lasts until a Long Rest (in Combat, until the fight ends)."
            : "Expend a spell slot to gain " + pool.f.name + " equal to its level (" + left + " of " + max + ")."));
    body.add(Box.createRigidArea(new Dimension(0, 8)));
    Runnable[] close = new Runnable[1];
    JPanel grid = new JPanel(new GridLayout(0, 3, 6, 6));
    grid.setOpaque(false);
    grid.setAlignmentX(Component.LEFT_ALIGNMENT);
    for (int lv = 1; lv <= (create ? 5 : 9); lv++) {
        final int level = lv;
        int cost = create ? ClassFeatures.SLOT_COST[lv] : 0;
        int minLevel = create ? new int[]{0, 2, 3, 5, 7, 9}[lv] : 0;
        boolean ok = create ? left >= cost && a.clsLevel >= minLevel : t.slots[lv - 1] > 0 && left < max;
        String text = create ? "Level " + lv + " slot (" + cost + ")" : "Level " + lv + " (" + t.slots[lv - 1] + ")";
        JButton b = economyButton(text, create ? BONUS_COLOR : App.GOLD,
                create ? (a.clsLevel < minLevel ? "Needs " + a.cls + " level " + minLevel : cost + " " + pool.f.name) : "+" + lv + " " + pool.f.name);
        b.setEnabled(ok);
        b.addActionListener(ev -> {
            close[0].run();
            o.slotLevel = level;
            finishUse(o);
        });
        grid.add(b);
    }
    body.add(grid);
    close[0] = App.showSheetOverlay(board, a.f.name, body, null);
}

// Does a class feature effect change how the creature's weapons work (FeatureRuntime.adjustAttacks reads it)?
private static boolean changesAttacks(CombatSpells.Effect e) {
    if (!e.feature) return false;
    for (Map<String, Object> m : e.fx) {
        if (FeatureSchema.F_WEAPON.equals(m.get("type"))) return true;
        if (FeatureSchema.F_STAT.equals(m.get("type")) && FeatureSchema.values(m).contains(FeatureSchema.V_REACH)) return true;
    }
    return false;
}

// The class feature that put effect `e` on a creature (looked up on its source character), or null
private ClassFeatures.Active featureOf(CombatSpells.Effect e) {
    Tok c = byUid(e.caster);
    if (c == null) return null;
    if (!e.key.isEmpty()) {
        ClassFeatures.Active a = FeatureRuntime.featureByKey(c, e.key);
        if (a != null) return a;
    }
    for (ClassFeatures.Active a : featuresOf(c)) if (a.f.name.equals(e.spell)) return a;
    return null;
}

// Older saves: an inspiration-style die stored on the effect itself (before FeatureRuntime kept schema entries)
private CombatSpells.Effect inspirationOn(Tok t) {
    for (CombatSpells.Effect e : t.effects) if (e.feature && e.inspDie > 0) return e;
    return null;
}

// ===============================================================
// Side panel
// ===============================================================
private void setTab(String t) {
    tab = t;
    refreshSide();
    SwingUtilities.invokeLater(() -> sideScroll.getVerticalScrollBar().setValue(0));
}

private void refreshSide() {
    for (Map.Entry<String, JButton> en : tabButtons.entrySet()) {
        boolean on = en.getKey().equals(tab);
        JButton b = en.getValue();
        b.setBackground(on ? App.GOLD : App.SHEET_ROW_ALT);
        b.setForeground(on ? App.SHEET_BG : App.TEXT_LIGHT);
        b.setBorder(BorderFactory.createCompoundBorder(new LineBorder(on ? App.GOLD : App.SHEET_BORDER, 1, true), new EmptyBorder(7, 6, 7, 6)));
    }
    sideContent.removeAll();
    if (inCombat) {
        switch (tab) {
            case TAB_ORDER: buildOrderTab(); break;
            case TAB_TEAMS: buildTeamsTab(); break;
            case TAB_SETTINGS: buildSettingsTab(); break;
            default: buildTurnTab();
        }
    }
    sideContent.revalidate();
    sideContent.repaint();
}

private void addSide(JComponent c) {
    c.setAlignmentX(Component.LEFT_ALIGNMENT);
    sideContent.add(c);
}

private void gap(int h) {
    sideContent.add(Box.createRigidArea(new Dimension(0, h)));
}

private void buildTurnTab() {
    if (active == null) {
        addSide(muted("No one is in the initiative order."));
        return;
    }
    Tok t = active;
    int pos = order.indexOf(t) + 1;
    addSide(sectionCaption("ROUND " + round + "  •  TURN " + pos + " OF " + order.size()));
    gap(4);

    JPanel head = new JPanel(new BorderLayout(12, 0));
    head.setOpaque(false);
    Tokens.Preview pv = new Tokens.Preview(t.style, t.label, 84, teamColor(t.team));
    pv.dimmed = t.down();
    pv.setToolTipText("Details");
    App.clickable(pv, () -> showTokenDetail(pv, t));
    head.add(pv, BorderLayout.WEST);
    JPanel col = new JPanel();
    col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
    col.setOpaque(false);
    JLabel name = new JLabel("<html>" + App.escapeHtml(t.label) + "</html>");
    name.setForeground(App.GOLD);
    name.setFont(new Font("Serif", Font.BOLD, 22));
    App.clickable(name, () -> showTokenDetail(name, t));
    col.add(name);
    col.add(Box.createRigidArea(new Dimension(0, 4)));
    JLabel badge = teamBadge(t.team);
    App.clickable(badge, () -> setTab(TAB_TEAMS));
    badge.setToolTipText("Teams");
    col.add(badge);
    col.add(Box.createRigidArea(new Dimension(0, 4)));
    JLabel ini = new JLabel("Initiative " + t.init);
    ini.setForeground(App.TEXT_MUTED);
    ini.setFont(new Font("SansSerif", Font.PLAIN, 12));
    App.clickable(ini, () -> setTab(TAB_ORDER));
    ini.setToolTipText("Initiative order");
    col.add(ini);
    for (Component c : col.getComponents()) ((JComponent) c).setAlignmentX(Component.LEFT_ALIGNMENT);
    head.add(col, BorderLayout.CENTER);
    addSide(head);
    gap(12);

    addSide(sectionCaption("HIT POINTS"));
    Bar hp = new Bar();
    hp.set(t.maxHp <= 0 ? 0 : t.hp / (double) t.maxHp, t.hp + " / " + t.maxHp + " HP" + (t.tempHp > 0 ? "  (+" + t.tempHp + " temp)" : ""), hpColor(t));
    App.clickable(hp, () -> showTokenDetail(hp, t));
    hp.setToolTipText("Details");
    addSide(hp);
    gap(6);
    addSide(hpControls(t, () -> {
        refreshSide();
        board.repaint();
        persistSoon();
    }));
    if (t.down() && PC.equals(t.kind)) {
        gap(8);
        addSide(deathSavePanel(t, () -> {
            refreshSide();
            board.repaint();
        }));
    } else if (t.down()) {
        gap(4);
        JLabel down = new JLabel("At 0 HP: " + t.label + " is down (monsters usually die at 0 HP).");
        down.setForeground(App.ACCENT_HOVER);
        down.setFont(new Font("SansSerif", Font.BOLD, 12));
        addSide(down);
    }
    gap(12);

    addSide(sectionCaption("MOVEMENT"));
    Bar mv = new Bar();
    mv.set(t.speed <= 0 ? 0 : moveLeft / (double) t.speed, moveLeft + " / " + t.speed + " ft. left", new Color(0x4F, 0x9D, 0xE8));
    App.clickable(mv, () -> App.showInfoOverlay(mv, "Movement", t.label,
            "Speed " + t.speed + " ft. per turn. Each square costs 5 ft. (diagonals too) and Water costs 10 ft. "
                    + "Walls, closed doors and windows block movement (click a door on the map to open it). "
                    + "You can pass through allies' spaces but not enemies', and can't end your move in another creature's space.",
            Arrays.asList(App.row("Speed", t.speed + " ft."), App.row("Left", moveLeft + " ft."), App.row("Size", t.sizeName + " · " + footprintText(t.sizeName)))));
    addSide(mv);
    gap(10);

    if (PC.equals(t.kind) && t.source != null) {
        addSide(sectionCaption("HANDS"));
        JLabel hl = new JLabel("<html><div style='width:280px'>" + App.escapeHtml(formOf(t) != null ? "In Wild Shape as a " + CustomAssets.str(formOf(t), "name") + ": it attacks with the form's natural weapons." : handsText(t)) + "</div></html>");
        hl.setForeground(App.TEXT_LIGHT);
        hl.setFont(new Font("SansSerif", Font.PLAIN, 13));
        hl.setToolTipText("What " + t.label + " is holding. Click to draw, swap or stow a weapon or shield.");
        App.clickable(hl, () -> showUseItem(hl, t));
        addSide(hl);
        gap(14);
    } else {
        gap(4);
    }
    // spells: slots, Concentration, ongoing spell actions and effects
    addSpellSection(t, t.down() || CombatConditions.incapacitated(t.conditions));

    // ---- turn economy: filled circle = still available, empty circle = used ----
    boolean incap = t.down() || CombatConditions.incapacitated(t.conditions);
    String incapWhy = t.down() ? "at 0 HP" : CombatConditions.incapacitatedBy(t.conditions);
    String still = CombatConditions.speedZeroBy(t.conditions);
    JPanel eco = new JPanel(new GridLayout(1, 3, 6, 0));
    eco.setOpaque(false);
    eco.setMaximumSize(new Dimension(400, 50));
    eco.add(economyPips("ACTION", ACTION_COLOR, 1, actionUsed ? 0 : 1,
            actionUsed ? (attackAction ? "Attack" + (attacksLeft > 0 ? " · " + attacksLeft + " left" : "") : "used") : "ready", () -> showEconomyInfo(t)));
    eco.add(economyPips("BONUS", BONUS_COLOR, 1, bonusAttackUsed ? 0 : 1, bonusAttackUsed ? "used" : "ready", () -> showEconomyInfo(t)));
    eco.add(economyPips("REACTION", REACTION_COLOR, t.reactionsPerRound, Math.max(0, t.reactionsPerRound - t.reactionsUsed),
            t.reactionsUsed >= t.reactionsPerRound ? "used" : "ready", () -> showReactionEditor(sideContent, t)));
    addSide(eco);
    gap(8);
    if (incap || !still.isEmpty() || disengaged || t.dodging) {
        List<String> notes = new ArrayList<>();
        if (incap) notes.add("<span style='color:#dc3c3c'>" + App.escapeHtml(t.label) + " is " + App.escapeHtml(incapWhy) + ": no actions, Bonus Actions or Reactions.</span>");
        if (!still.isEmpty()) notes.add("<span style='color:#e0a030'>" + App.escapeHtml(still) + ": Speed is 0.</span>");
        if (disengaged) notes.add("<span style='color:#7cd38a'>Disengaged: moving won't provoke opportunity attacks.</span>");
        if (t.dodging) notes.add("<span style='color:#7cd38a'>Dodging until its next turn.</span>");
        JLabel nl = new JLabel("<html><div style='width:280px'>" + String.join("<br>", notes) + "</div></html>");
        nl.setFont(new Font("SansSerif", Font.PLAIN, 12));
        addSide(nl);
        gap(8);
    }

    // movement + attack
    JPanel actions = new JPanel(new GridLayout(1, 2, 8, 0));
    actions.setOpaque(false);
    JButton move = economyButton(moveMode ? "Cancel Move" : "Move", MOVE_COLOR,
            moveLeft <= 0 ? "No movement left this turn" : !still.isEmpty() ? still + ": Speed is 0" : t.down() ? "Down creatures can't move"
                    : "Highlight the squares " + t.label + " can reach (movement, not an action)");
    move.setEnabled(moveMode || (moveLeft > 0 && !t.down() && still.isEmpty()));
    move.addActionListener(e -> {
        setMoveMode(!moveMode);
        if (!moveMode) setStatus(defaultStatus());
        refreshSide();
    });
    boolean canBonus = canBonusAttack(t) || t.extraStrikes > 0; // the Light extra attack, or granted Unarmed Strikes
    JButton attack = economyButton(targeting != null ? "Cancel Attack" : "Attack", ACTION_COLOR,
            incap ? "Can't act: " + incapWhy : !canMainAttack() && !canBonus ? (actionUsed && !attackAction ? "Action already used this turn" : "No attacks left this turn")
                    : "Action: pick a weapon, then click a target in range");
    attack.setEnabled(targeting != null || (!incap && (canMainAttack() || canBonus)));
    attack.addActionListener(e -> {
        if (targeting != null) cancelModes();
        else showAttackPicker(attack, t);
        refreshSide();
    });
    actions.add(move);
    actions.add(attack);
    actions.setMaximumSize(new Dimension(400, 36));
    addSide(actions);
    gap(6);

    // Grapple / Shove: Unarmed Strike options that replace one attack of the Attack action
    JPanel unarmed = new JPanel(new GridLayout(1, 2, 8, 0));
    unarmed.setOpaque(false);
    unarmed.setMaximumSize(new Dimension(400, 36));
    String unarmedWhy = incap ? "Can't act: " + incapWhy : !canMainAttack() ? (actionUsed && !attackAction ? "Action already used this turn" : "No attacks left this turn") : "";
    for (String m : new String[]{"Grapple", "Shove"}) {
        JButton b = economyButton(m, ACTION_COLOR, unarmedWhy.isEmpty() ? "Attack action (replaces one attack): " + CombatActions.info(m) : unarmedWhy);
        b.setEnabled(unarmedWhy.isEmpty() && targeting == null);
        b.addActionListener(e -> showManeuver(b, t, "Grapple".equals(m)));
        unarmed.add(b);
    }
    addSide(unarmed);
    gap(6);
    // grapple state: escape (grappled) or let go (grappler)
    CombatSpells.Effect grappledFx = CombatSpells.find(t.effects, CombatActions.GRAPPLED);
    List<Tok> holding = grappledBy(t);
    if (grappledFx != null || !holding.isEmpty()) {
        JPanel gr = new JPanel(new GridLayout(0, 1, 0, 6));
        gr.setOpaque(false);
        gr.setMaximumSize(new Dimension(400, 36 * (holding.size() + 1)));
        if (grappledFx != null) {
            Tok g = byUid(grappledFx.caster);
            JButton esc = economyButton("Escape Grapple (DC " + grappledFx.dc + ")", ACTION_COLOR,
                    "Action: Strength (Athletics) or Dexterity (Acrobatics) check to break free" + (g == null ? "" : " of " + g.label));
            esc.setEnabled(!incap && !actionUsed);
            esc.addActionListener(e -> escapeGrapple(t, grappledFx));
            gr.add(esc);
        }
        for (Tok o : holding) {
            JButton rel = economyButton("Release " + o.label, MOVE_COLOR, "Let go (no action needed). Moving drags " + o.label
                    + (CombatActions.dragCostsExtra(t.sizeName, o.sizeName) ? " at double movement cost." : " along at no extra cost."));
            rel.addActionListener(e -> {
                for (CombatSpells.Effect fx : new ArrayList<>(o.effects)) {
                    if (CombatActions.GRAPPLED.equals(fx.spell) && fx.caster.equals(t.uid)) removeEffect(o, fx);
                }
                if (moveMode) computeReach();
                setStatus(t.label + " releases " + o.label + ".");
                persistSoon();
                refreshAll();
            });
            gr.add(rel);
        }
        addSide(gr);
        gap(6);
    }

    // the other actions (features like Cunning Action / Step of the Wind / Patient Defense allow some as a Bonus Action)
    String dashVia = bonusAttackUsed ? null : bonusActionFeature(t, "Dash");
    String disVia = bonusAttackUsed ? null : bonusActionFeature(t, "Disengage");
    String hideVia = bonusAttackUsed ? null : bonusActionFeature(t, "Hide");
    JPanel other = new JPanel(new GridLayout(0, 2, 6, 6));
    other.setOpaque(false);
    other.setMaximumSize(new Dimension(400, 6 * 42));
    boolean dashByBonus = actionUsed && dashVia != null;
    JButton dash = economyButton("Dash", dashByBonus ? BONUS_COLOR : ACTION_COLOR, (dashByBonus ? "Bonus Action (" + dashVia + ")" : "Action")
            + ": gain extra movement equal to your Speed (" + t.speed + " ft.) this turn");
    dash.setEnabled(!incap && still.isEmpty() && (!actionUsed || dashVia != null));
    dash.addActionListener(e -> doDash(t));
    boolean disByBonus = actionUsed && disVia != null;
    JButton dis = economyButton(disengaged ? "Disengaged" : "Disengage", disByBonus ? BONUS_COLOR : ACTION_COLOR,
            (disByBonus ? "Bonus Action (" + disVia + ")" : "Action") + ": your movement doesn't provoke opportunity attacks for the rest of the turn");
    dis.setEnabled(!incap && !disengaged && (!actionUsed || disVia != null));
    dis.addActionListener(e -> doDisengage(t));
    JButton dodge = economyButton(t.dodging ? "Dodging" : "Dodge", ACTION_COLOR,
            "Action: until your next turn, attacks against you have Disadvantage and you have Advantage on DEX saves");
    dodge.setEnabled(!incap && !t.dodging && !actionUsed);
    dodge.addActionListener(e -> doDodge(t));
    int itemCount = 0, magicItems = 0;
    for (Map.Entry<String, Integer> en : t.items.entrySet()) {
        if (CombatItems.magic(en.getKey())) magicItems += en.getValue();
        else itemCount += en.getValue();
    }
    boolean canMagic = isCaster(t) || magicItems > 0;
    JButton magic = economyButton(spellTargeting != null ? "Cancel Spell" : "✦ Magic" + (magicItems > 0 ? " (" + magicItems + ")" : ""), SPELL_COLOR,
            spellTargeting != null ? "Stop casting (nothing is spent until targets are confirmed)" : incap ? "Can't act: " + incapWhy
                    : !canMagic ? t.label + " has no spells or magic items" : "Magic action: " + CombatActions.info("Magic"));
    magic.setEnabled(spellTargeting != null || (!incap && canMagic));
    magic.addActionListener(e -> {
        if (spellTargeting != null) {
            cancelModes();
            refreshAll();
        } else showMagic(magic, t);
    });
    JButton useItem = economyButton("Use Item" + (itemCount > 0 ? " (" + itemCount + ")" : ""), ACTION_COLOR,
            "Utilize action: use a nonmagical item, or draw / stow weapons and shields. Magic items are under Magic.");
    useItem.setEnabled(!incap);
    useItem.addActionListener(e -> showUseItem(useItem, t));
    boolean hideByBonus = actionUsed && hideVia != null;
    JButton hide = economyButton(CombatSpells.has(t.effects, CombatActions.HIDDEN) ? "Hide again" : "Hide", hideByBonus ? BONUS_COLOR : ACTION_COLOR,
            (hideByBonus ? "Bonus Action (" + hideVia + "): " : "Action: ") + CombatActions.info("Hide"));
    hide.setEnabled(!incap && (!actionUsed || hideVia != null));
    hide.addActionListener(e -> doHide(t));
    String actWhy = incap ? "Can't act: " + incapWhy : actionUsed ? "Action already used this turn" : "";
    JButton help = economyButton("Help", ACTION_COLOR, actWhy.isEmpty() ? "Action: " + CombatActions.info("Help") : actWhy);
    help.addActionListener(e -> showHelp(help, t));
    JButton search = economyButton("Search", ACTION_COLOR, actWhy.isEmpty() ? "Action: " + CombatActions.info("Search") : actWhy);
    search.addActionListener(e -> doSearch(t));
    JButton study = economyButton("Study", ACTION_COLOR, actWhy.isEmpty() ? "Action: " + CombatActions.info("Study") : actWhy);
    study.addActionListener(e -> doStudy(t));
    JButton influence = economyButton("Influence", ACTION_COLOR, actWhy.isEmpty() ? "Action: " + CombatActions.info("Influence") : actWhy);
    influence.addActionListener(e -> showInfluence(influence, t));
    JButton ready = economyButton(t.readyKind.isEmpty() ? "Ready" : "Readied", ACTION_COLOR, actWhy.isEmpty() ? "Action: " + CombatActions.info("Ready") : actWhy);
    ready.addActionListener(e -> showReady(ready, t));
    for (JButton b : new JButton[]{help, search, study, influence, ready}) b.setEnabled(actWhy.isEmpty());
    other.add(magic);
    other.add(useItem);
    other.add(dash);
    other.add(dis);
    other.add(dodge);
    other.add(hide);
    other.add(help);
    other.add(search);
    other.add(study);
    other.add(influence);
    other.add(ready);
    addSide(other);
    gap(10);
    addFeatureSection(t, incap); // Rage, Second Wind, Flurry of Blows... (ClassFeatures)
    addSide(economyLegend(t));
    gap(6);
    JLabel budget = new JLabel((actionUsed && !attackAction ? "Attack: action already used this turn" : "Attacks left: " + attacksLeft + " of " + t.attacksPerAction)
            + (hasOffHandAttack(t) ? "   •   Bonus attack: " + (bonusAttackUsed ? "used" : canBonus ? "ready" : "after a Light weapon attack") : ""));
    budget.setForeground(App.TEXT_MUTED);
    budget.setFont(new Font("SansSerif", Font.PLAIN, 12));
    App.clickable(budget, () -> App.showInfoOverlay(budget, "Attacks", t.label,
            "Taking the Attack action lets you make " + t.attacksPerAction + (t.attacksPerAction == 1 ? " attack" : " attacks")
                    + (t.attacksPerAction > 1 ? (PC.equals(t.kind) ? " (Extra Attack)" : " (Multiattack)") : "") + " this turn. "
                    + "Holding a Light weapon in each hand gives one extra Bonus Action attack after you attack with a Light weapon "
                    + "(no ability modifier on its damage unless you have Two-Weapon Fighting).", null));
    addSide(budget);
    gap(8);
    if (!t.ammo.isEmpty()) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> en : t.ammo.entrySet()) parts.add(en.getKey() + ": " + en.getValue());
        JLabel ammoLbl = new JLabel("Ammunition  " + String.join("   ", parts));
        ammoLbl.setForeground(App.TEXT_LIGHT);
        ammoLbl.setFont(new Font("SansSerif", Font.PLAIN, 12));
        ammoLbl.setToolTipText("Ammunition left in this encounter (click to adjust)");
        App.clickable(ammoLbl, () -> showTokenDetail(ammoLbl, t));
        addSide(ammoLbl);
        gap(8);
    }
    if (!t.conditions.isEmpty()) {
        addSide(conditionChips(t, false));
        gap(8);
    }
    addReadiedSection();
    JButton end = App.overlayButton("Skip / End Turn", false);
    end.setToolTipText("Pass to the next combatant in initiative order");
    end.addActionListener(e -> endTurn());
    end.setMaximumSize(new Dimension(400, 34));
    addSide(end);
    gap(14);

    Tok next = peekNext();
    if (next != null && next != t) {
        JPanel nr = new JPanel(new BorderLayout(8, 0));
        nr.setOpaque(false);
        nr.add(new Tokens.Preview(next.style, next.label, 26, teamColor(next.team)), BorderLayout.WEST);
        JLabel nl = new JLabel("Next up: " + next.label);
        nl.setForeground(App.TEXT_LIGHT);
        nl.setFont(new Font("SansSerif", Font.PLAIN, 13));
        nr.add(nl, BorderLayout.CENTER);
        App.clickable(nr, () -> showTokenDetail(nr, next));
        nr.setMaximumSize(new Dimension(400, 34));
        addSide(nr);
    }
}

private Tok peekNext() {
    if (order.isEmpty() || active == null) return null;
    int i = order.indexOf(active);
    for (int step = 0; step < order.size(); step++) {
        i = (i + 1) % order.size();
        Tok c = order.get(i);
        if (!skipDefeated || !c.out()) return c;
    }
    return null;
}

private void buildOrderTab() {
    JPanel head = new JPanel(new BorderLayout());
    head.setOpaque(false);
    JLabel r = new JLabel("Round " + round);
    r.setForeground(App.GOLD);
    r.setFont(new Font("Serif", Font.BOLD, 22));
    App.clickable(r, () -> App.showInfoOverlay(r, "Round " + round, "Combat round",
            "A round is about 6 seconds: everyone takes one turn in initiative order. When the last combatant ends their turn, a new round starts.", null));
    head.add(r, BorderLayout.WEST);
    JButton resort = Tokens.smallButton("Re-sort", "Sort by initiative (highest first)");
    resort.addActionListener(e -> {
        sortOrder();
        persistSoon();
        refreshAll();
    });
    head.add(resort, BorderLayout.EAST);
    head.setMaximumSize(new Dimension(400, 40));
    addSide(head);
    gap(4);
    addSide(muted("Click a number to change initiative, a name for details, or use ▲ ▼ to reorder."));
    gap(8);

    for (int i = 0; i < order.size(); i++) {
        Tok t = order.get(i);
        final int idx = i;
        boolean isActive = t == active;
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setBackground(isActive ? App.SHEET_ROW_ALT : App.SHEET_CARD);
        row.setOpaque(true);
        row.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(isActive ? App.GOLD : App.SHEET_BORDER, isActive ? 2 : 1, true),
                BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 6, 0, 0, teamColor(t.team)), new EmptyBorder(4, 8, 4, 4))));
        row.setMaximumSize(new Dimension(400, t.conditions.isEmpty() ? 46 : 62));

        JLabel init = new JLabel(String.valueOf(t.init), SwingConstants.CENTER);
        init.setForeground(App.GOLD);
        init.setFont(new Font("SansSerif", Font.BOLD, 16));
        init.setPreferredSize(new Dimension(34, 30));
        init.setToolTipText("Change initiative");
        App.clickable(init, () -> showInitEditor(init, t));
        row.add(init, BorderLayout.WEST);

        JPanel mid = new JPanel(new BorderLayout(6, 0));
        mid.setOpaque(false);
        mid.add(new Tokens.Preview(t.style, t.label, 26, teamColor(t.team)), BorderLayout.WEST);
        JLabel nm = new JLabel("<html><b>" + App.escapeHtml(t.label) + "</b>" + (isActive ? " <span style='color:#d4af37'>◀ turn</span>" : "")
                + "<br><span style='color:" + (t.down() ? "#dc3c3c" : "#aaa5a0") + "'>HP " + t.hp + " / " + t.maxHp
                + (t.down() ? " · " + t.downWord() : "") + (t.readyKind.isEmpty() ? "" : " · readied") + (t.dodging ? " · dodging" : "") + "</span>"
                + (t.conditions.isEmpty() ? "" : "<br><span style='color:#f0c060'>" + App.escapeHtml(String.join(", ", t.conditions)) + "</span>")
                + "</html>");
        nm.setForeground(t.down() ? App.TEXT_MUTED : App.TEXT_LIGHT);
        nm.setFont(new Font("SansSerif", Font.PLAIN, 12));
        mid.add(nm, BorderLayout.CENTER);
        App.clickable(mid, () -> showTokenDetail(mid, t));
        row.add(mid, BorderLayout.CENTER);

        // Reaction circle(s): filled = available; click to spend / restore, even on others' turns
        Pips rp = new Pips("R", REACTION_COLOR, t.reactionsPerRound, Math.max(0, t.reactionsPerRound - t.reactionsUsed), "");
        rp.setPreferredSize(new Dimension(Math.max(26, t.reactionsPerRound * 19 + 6), 36));
        rp.setToolTipText("Reactions: " + Math.max(0, t.reactionsPerRound - t.reactionsUsed) + " of " + t.reactionsPerRound + " left (click to use or restore)");
        App.clickable(rp, () -> showReactionEditor(rp, t));
        JPanel east = new JPanel(new BorderLayout(4, 0));
        east.setOpaque(false);
        east.add(rp, BorderLayout.WEST);

        JPanel arrows = new JPanel(new GridLayout(2, 1, 0, 2));
        arrows.setOpaque(false);
        JButton up = arrowButton("▲", "Move up");
        up.setEnabled(idx > 0);
        up.addActionListener(e -> swapOrder(idx, idx - 1));
        JButton down = arrowButton("▼", "Move down");
        down.setEnabled(idx < order.size() - 1);
        down.addActionListener(e -> swapOrder(idx, idx + 1));
        arrows.add(up);
        arrows.add(down);
        east.add(arrows, BorderLayout.EAST);
        row.add(east, BorderLayout.EAST);
        addSide(row);
        gap(5);
    }
}

private void swapOrder(int a, int b) {
    if (a < 0 || b < 0 || a >= order.size() || b >= order.size()) return;
    Collections.swap(order, a, b);
    persistSoon();
    refreshAll();
}

private void showInitEditor(Component anchor, Tok t) {
    JPanel body = new JPanel(new BorderLayout(0, 12));
    body.setOpaque(false);
    JLabel l = new JLabel("<html><div style='width:280px'>Initiative for <b>" + App.escapeHtml(t.label) + "</b> (bonus "
            + signedInt(t.initBonus) + "). The order re-sorts when you save.</div></html>");
    l.setForeground(App.TEXT_LIGHT);
    l.setFont(new Font("SansSerif", Font.PLAIN, 13));
    body.add(l, BorderLayout.NORTH);
    JPanel mid = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
    mid.setOpaque(false);
    JSpinner sp = new JSpinner(new SpinnerNumberModel(t.init, -20, 60, 1));
    sp.setPreferredSize(new Dimension(70, 30));
    styleSpinner(sp);
    JButton roll = Tokens.smallButton("🎲 Roll", "Roll d20 + " + t.initBonus);
    roll.addActionListener(e -> sp.setValue(rollD20() + t.initBonus));
    mid.add(sp);
    mid.add(roll);
    body.add(mid, BorderLayout.CENTER);
    Runnable[] close = new Runnable[1];
    JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
    btns.setOpaque(false);
    JButton cancel = App.overlayButton("Cancel", false);
    cancel.addActionListener(e -> close[0].run());
    JButton save = App.overlayButton("Save", true);
    save.addActionListener(e -> {
        commit(sp);
        t.init = (Integer) sp.getValue();
        sortOrder();
        close[0].run();
        persistSoon();
        refreshAll();
    });
    btns.add(cancel);
    btns.add(save);
    body.add(btns, BorderLayout.SOUTH);
    close[0] = App.showSheetOverlay(anchor, "Initiative", body, sp);
}

private void buildTeamsTab() {
    addSide(muted("Rename a team by typing in its box. Use a member's team box to move them; pick an unused color to start a new team."));
    gap(10);
    Map<Integer, List<Tok>> byTeam = new TreeMap<>();
    for (Tok t : order) byTeam.computeIfAbsent(t.team, k -> new ArrayList<>()).add(t);
    for (Map.Entry<Integer, List<Tok>> en : byTeam.entrySet()) {
        int team = en.getKey();
        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(App.SHEET_BG);
        card.setBorder(BorderFactory.createCompoundBorder(new LineBorder(teamColor(team), 2, true), new EmptyBorder(8, 10, 8, 10)));
        card.setMaximumSize(new Dimension(400, 1000));

        JPanel head = new JPanel(new BorderLayout(8, 0));
        head.setOpaque(false);
        JLabel sw = swatch(teamColor(team), 18, team >= 0 ? TEAM_COLOR_NAMES[team] : "No team");
        App.clickable(sw, () -> showTeamInfo(sw, team));
        head.add(sw, BorderLayout.WEST);
        if (team >= 0) {
            JTextField nf = App.overlayField(teamNames[team], 14);
            nf.setToolTipText("Team name (blank = Team " + (team + 1) + ")");
            nf.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                void upd() {
                    teamNames[team] = nf.getText().trim();
                    board.repaint();
                    persistSoon();
                }
                public void insertUpdate(javax.swing.event.DocumentEvent e) { upd(); }
                public void removeUpdate(javax.swing.event.DocumentEvent e) { upd(); }
                public void changedUpdate(javax.swing.event.DocumentEvent e) { upd(); }
            });
            head.add(nf, BorderLayout.CENTER);
        } else {
            JLabel nl = new JLabel("No team");
            nl.setForeground(App.TEXT_LIGHT);
            nl.setFont(new Font("SansSerif", Font.BOLD, 13));
            head.add(nl, BorderLayout.CENTER);
        }
        JLabel count = new JLabel(en.getValue().size() + (en.getValue().size() == 1 ? " member" : " members"));
        count.setForeground(App.TEXT_MUTED);
        count.setFont(new Font("SansSerif", Font.PLAIN, 11));
        head.add(count, BorderLayout.EAST);
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.add(head);
        card.add(Box.createRigidArea(new Dimension(0, 6)));

        for (Tok t : en.getValue()) {
            JPanel row = new JPanel(new BorderLayout(6, 0));
            row.setOpaque(false);
            row.setBorder(new EmptyBorder(2, 0, 2, 0));
            JPanel who = new JPanel(new BorderLayout(6, 0));
            who.setOpaque(false);
            who.add(new Tokens.Preview(t.style, t.label, 24, teamColor(t.team)), BorderLayout.WEST);
            JLabel nm = new JLabel(t.label + (t.down() ? " (" + t.downWord() + ")" : ""));
            nm.setForeground(t.down() ? App.TEXT_MUTED : App.TEXT_LIGHT);
            nm.setFont(new Font("SansSerif", Font.PLAIN, 12));
            who.add(nm, BorderLayout.CENTER);
            App.clickable(who, () -> showTokenDetail(who, t));
            row.add(who, BorderLayout.CENTER);
            JComboBox<Integer> tc = teamComboWithNone(t.team);
            tc.setPreferredSize(new Dimension(118, 26));
            tc.addActionListener(e -> {
                Object sel = tc.getSelectedItem();
                int nt = sel instanceof Integer ? (Integer) sel : -1;
                if (nt == t.team) return;
                t.team = nt;
                persistSoon();
                // rebuild after the combo's popup has closed
                SwingUtilities.invokeLater(this::refreshAll);
            });
            row.add(tc, BorderLayout.EAST);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            card.add(row);
        }
        addSide(card);
        gap(10);
    }
}

private void showTeamInfo(Component anchor, int team) {
    List<String[]> rows = new ArrayList<>();
    for (Tok t : tokens) if (t.team == team) rows.add(App.row(t.label, "HP " + t.hp + " / " + t.maxHp));
    App.showInfoOverlay(anchor, teamName(team), team >= 0 ? TEAM_COLOR_NAMES[team] + " team" : "Unassigned",
            "Tokens on this team are outlined in " + (team >= 0 ? TEAM_COLOR_NAMES[team].toLowerCase() : "gray")
                    + ". Teammates can move through each other's spaces; everyone else blocks movement.", rows);
}

private void buildSettingsTab() {
    addSide(sectionCaption("MAP DISPLAY"));
    gap(4);
    addSide(toggle("Show HP bars", showHp, v -> showHp = v, "Draw each token's HP bar and value above it."));
    addSide(toggle("Show names", showNames, v -> showNames = v, "Draw each token's name above it."));
    addSide(toggle("Show movement range", showRange, v -> showRange = v, "Highlight reachable squares while moving."));
    addSide(toggle("Show grid coordinates", showCoords, v -> showCoords = v, "Letters along the top and numbers down the side (A1 is the top-left square)."));
    addSide(toggle("Show lighting", showLight, v -> showLight = v, "Shade Dim and Dark squares. Light still affects attacks when hidden."));
    gap(10);
    addSide(sectionCaption("LIGHT"));
    gap(4);
    JPanel ambientRow = new JPanel(new BorderLayout(8, 0));
    ambientRow.setOpaque(false);
    ambientRow.setAlignmentX(Component.LEFT_ALIGNMENT);
    ambientRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
    JLabel ambientLbl = new JLabel("Whole map:");
    ambientLbl.setForeground(App.TEXT_LIGHT);
    ambientLbl.setFont(new Font("SansSerif", Font.PLAIN, 13));
    JComboBox<String> ambient = new JComboBox<>(Lighting.SHORT);
    App.styleCombo(ambient);
    ambient.setSelectedIndex(Math.max(0, Math.min(2, model.ambient)));
    ambient.setToolTipText("The map's default light. Squares painted in the map editor's Light layer and torches override it.");
    ambient.addActionListener(e -> {
        if (ambient.getSelectedIndex() == model.ambient) return;
        model.ambient = ambient.getSelectedIndex();
        if (asset != null) asset.put("grid", model.toJson());
        lightCache = null;
        persistNow();
        setStatus("The whole map is now " + Lighting.NAMES[model.ambient] + " by default.");
        board.repaint();
    });
    ambientRow.add(ambientLbl, BorderLayout.WEST);
    ambientRow.add(ambient, BorderLayout.CENTER);
    addSide(ambientRow);
    gap(4);
    JLabel lightRules = muted("Dim Light: Disadvantage on sight-based Perception. Darkness: creatures can't see "
            + "into it (attacks at Disadvantage, attacks against them at Advantage). Darkvision lifts it one step. Click for details.");
    App.clickable(lightRules, () -> App.showInfoOverlay(lightRules, "Light & Vision", "2024 rules",
            Lighting.INFO[0] + "\n\n" + Lighting.INFO[1] + "\n\n" + Lighting.INFO[2]
                    + "\n\nLight sources: mounted torches (placed in the map editor's Light layer) and creatures holding a Torch, Lamp, "
                    + "Hooded Lantern or Candle (Use Item → Hands; NPCs: Carry a torch in the token details). Walls and closed doors block light.",
            Arrays.asList(App.row("Torch", Lighting.heldLightText(Lighting.HELD_LIGHTS.get("Torch"))),
                    App.row("Lamp", Lighting.heldLightText(Lighting.HELD_LIGHTS.get("Lamp"))),
                    App.row("Hooded Lantern", Lighting.heldLightText(Lighting.HELD_LIGHTS.get("Hooded Lantern"))),
                    App.row("Candle", Lighting.heldLightText(Lighting.HELD_LIGHTS.get("Candle"))))));
    addSide(lightRules);
    gap(10);
    addSide(sectionCaption("TURNS"));
    gap(4);
    addSide(toggle("Skip defeated combatants", skipDefeated, v -> skipDefeated = v, "Creatures out of the fight (NPCs at 0 HP, dead or Stable characters) are skipped. Dying characters keep their turns for death saves."));
    gap(16);
    addSide(sectionCaption("ENCOUNTER"));
    gap(6);
    JButton end = App.overlayButton("End Combat", true);
    end.setBackground(App.ACCENT);
    end.setForeground(App.TEXT_LIGHT);
    end.setBorder(BorderFactory.createCompoundBorder(new LineBorder(App.ACCENT, 1, true), new EmptyBorder(7, 14, 7, 14)));
    end.addActionListener(e -> App.showConfirmOverlay(end, "End Combat",
            "End this encounter? Tokens stay where they are with their HP and teams, and the map goes back to placement mode.",
            "End Combat", this::endCombat));
    addSide(end);
    gap(6);
    addSide(muted("Tokens, HP, teams and the turn order are saved with the map, so you can leave and come back."));
}

private JCheckBox toggle(String text, boolean value, java.util.function.Consumer<Boolean> set, String tip) {
    JCheckBox cb = new JCheckBox(text, value);
    cb.setForeground(App.TEXT_LIGHT);
    cb.setBackground(App.SHEET_CARD);
    cb.setFont(new Font("SansSerif", Font.PLAIN, 13));
    cb.setFocusPainted(false);
    cb.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    cb.setToolTipText(tip);
    cb.addActionListener(e -> {
        set.accept(cb.isSelected());
        if (moveMode) computeReach();
        board.repaint();
        refreshSide();
    });
    return cb;
}

// ===============================================================
// Small UI helpers
// ===============================================================
private static JLabel sectionCaption(String text) {
    JLabel l = new JLabel(text);
    l.setForeground(App.TEXT_MUTED);
    l.setFont(new Font("SansSerif", Font.BOLD, 11));
    l.setBorder(new EmptyBorder(2, 0, 4, 0));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    return l;
}

private static JLabel muted(String text) {
    JLabel l = new JLabel("<html><div style='width:250px'>" + App.escapeHtml(text) + "</div></html>");
    l.setForeground(App.TEXT_MUTED);
    l.setFont(new Font("SansSerif", Font.PLAIN, 12));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    return l;
}

// Like muted, for text that's already HTML (escape the parts that need it yourself)
private static JLabel mutedHtml(String html) {
    JLabel l = new JLabel(html);
    l.setForeground(App.TEXT_MUTED);
    l.setFont(new Font("SansSerif", Font.PLAIN, 12));
    l.setAlignmentX(Component.LEFT_ALIGNMENT);
    return l;
}

private static JLabel swatch(Color c, int size, String tip) {
    JLabel l = new JLabel() {
        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int s = Math.min(getWidth(), getHeight()) - 2;
            g.setColor(c);
            g.fillOval((getWidth() - s) / 2, (getHeight() - s) / 2, s, s);
            g.setColor(new Color(0, 0, 0, 120));
            g.drawOval((getWidth() - s) / 2, (getHeight() - s) / 2, s, s);
            g.dispose();
        }
    };
    l.setPreferredSize(new Dimension(size + 4, size + 4));
    l.setToolTipText(tip);
    return l;
}

private JLabel teamBadge(int team) {
    JLabel l = new JLabel(teamName(team)) {
        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(teamColor(team));
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, getHeight(), getHeight());
            g.dispose();
            super.paintComponent(g0);
        }
    };
    Color c = teamColor(team);
    double lum = 0.299 * c.getRed() + 0.587 * c.getGreen() + 0.114 * c.getBlue();
    l.setForeground(lum > 150 ? App.SHEET_BG : Color.WHITE);
    l.setFont(new Font("SansSerif", Font.BOLD, 12));
    l.setBorder(new EmptyBorder(3, 10, 3, 10));
    return l;
}

private static JPanel statTile(String value, String caption, Runnable onClick) {
    JPanel p = new JPanel(new BorderLayout(0, 2));
    p.setBackground(App.SHEET_BG);
    p.setBorder(BorderFactory.createCompoundBorder(new LineBorder(App.SHEET_BORDER, 1, true), new EmptyBorder(6, 4, 6, 4)));
    JLabel v = new JLabel(value, SwingConstants.CENTER);
    v.setForeground(App.TEXT_LIGHT);
    v.setFont(new Font("SansSerif", Font.BOLD, 15));
    JLabel c = new JLabel(caption, SwingConstants.CENTER);
    c.setForeground(App.TEXT_MUTED);
    c.setFont(new Font("SansSerif", Font.BOLD, 10));
    p.add(v, BorderLayout.CENTER);
    p.add(c, BorderLayout.SOUTH);
    App.clickable(p, onClick);
    return p;
}

private static JButton arrowButton(String text, String tip) {
    JButton b = new JButton(text);
    b.setToolTipText(tip);
    b.setFont(new Font("SansSerif", Font.PLAIN, 9));
    b.setForeground(App.TEXT_MUTED);
    b.setContentAreaFilled(false);
    b.setFocusPainted(false);
    b.setBorder(new EmptyBorder(0, 6, 0, 6));
    b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    b.addMouseListener(new MouseAdapter() {
        @Override
        public void mouseEntered(MouseEvent e) { if (b.isEnabled()) b.setForeground(App.GOLD); }
        @Override
        public void mouseExited(MouseEvent e) { b.setForeground(App.TEXT_MUTED); }
    });
    return b;
}

private static void styleSpinner(JSpinner sp) {
    sp.setFont(new Font("SansSerif", Font.PLAIN, 13));
    JComponent ed = sp.getEditor();
    if (ed instanceof JSpinner.DefaultEditor) {
        JFormattedTextField tf = ((JSpinner.DefaultEditor) ed).getTextField();
        tf.setBackground(App.BG_FIELD);
        tf.setForeground(App.TEXT_LIGHT);
        tf.setCaretColor(App.TEXT_LIGHT);
    }
}

private static void hoverLabel(JLabel l, Color normal, Runnable onClick) {
    l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    l.addMouseListener(new MouseAdapter() {
        @Override
        public void mouseReleased(MouseEvent e) {
            if (App.isClickRelease(e)) onClick.run();
        }
        @Override
        public void mouseEntered(MouseEvent e) { l.setForeground(App.ACCENT_HOVER); }
        @Override
        public void mouseExited(MouseEvent e) { l.setForeground(normal); }
    });
}

// Team picker (teams 0-9). `names` (optional) are live name fields, e.g. in the setup overlay.
private JComboBox<Integer> teamCombo(int selected, JTextField[] names) {
    Integer[] items = new Integer[TEAMS];
    for (int i = 0; i < TEAMS; i++) items[i] = i;
    JComboBox<Integer> c = new JComboBox<>(items);
    c.setSelectedItem(Math.max(0, Math.min(TEAMS - 1, selected)));
    styleTeamCombo(c, names);
    return c;
}

// Team picker with "No team" (-1) first
private JComboBox<Integer> teamComboWithNone(int selected) {
    Integer[] items = new Integer[TEAMS + 1];
    items[0] = -1;
    for (int i = 0; i < TEAMS; i++) items[i + 1] = i;
    JComboBox<Integer> c = new JComboBox<>(items);
    c.setSelectedItem(Math.max(-1, Math.min(TEAMS - 1, selected)));
    styleTeamCombo(c, null);
    return c;
}

private void styleTeamCombo(JComboBox<Integer> c, JTextField[] names) {
    c.setBackground(App.BG_FIELD);
    c.setForeground(App.TEXT_LIGHT);
    c.setFont(new Font("SansSerif", Font.PLAIN, 12));
    c.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    c.setMaximumRowCount(TEAMS + 1);
    c.setPreferredSize(new Dimension(140, 28));
    c.setRenderer(new DefaultListCellRenderer() {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean sel, boolean focus) {
            JLabel l = (JLabel) super.getListCellRendererComponent(list, value, index, sel, focus);
            int team = value instanceof Integer ? (Integer) value : -1;
            String name;
            if (team >= 0 && names != null) {
                String typed = names[team].getText().trim();
                name = typed.isEmpty() ? "Team " + (team + 1) : typed;
            } else {
                name = teamName(team);
            }
            l.setText(name);
            l.setIcon(new Icon() {
                public int getIconWidth() { return 12; }
                public int getIconHeight() { return 12; }
                public void paintIcon(Component comp, Graphics g0, int x, int y) {
                    Graphics2D g = (Graphics2D) g0.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(teamColor(team));
                    g.fillOval(x, y, 12, 12);
                    g.dispose();
                }
            });
            l.setBackground(sel ? App.SHEET_HOVER : App.BG_FIELD);
            l.setForeground(App.TEXT_LIGHT);
            return l;
        }
    });
}

private static String signedInt(int n) {
    return n >= 0 ? "+" + n : String.valueOf(n);
}

private static Color hpColor(Tok t) {
    double f = t.maxHp <= 0 ? 0 : t.hp / (double) t.maxHp;
    if (f > 0.5) return new Color(0x4C, 0xAF, 0x50);
    if (f > 0.25) return new Color(0xE0, 0xA0, 0x30);
    return new Color(0xD9, 0x53, 0x4F);
}

static String colName(int x) {
    StringBuilder sb = new StringBuilder();
    int n = x + 1;
    while (n > 0) {
        int r = (n - 1) % 26;
        sb.insert(0, (char) ('A' + r));
        n = (n - 1) / 26;
    }
    return sb.toString();
}

// Scroll-pane content that always matches the viewport's width (only scrolls vertically)
private static class WidthTrackingPanel extends JPanel implements Scrollable {
    WidthTrackingPanel() {
        super(new BorderLayout());
    }
    public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
    public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 16; }
    public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return Math.max(16, r.height - 32); }
    public boolean getScrollableTracksViewportWidth() { return true; }
    public boolean getScrollableTracksViewportHeight() { return false; }
}

// Horizontal bar with centered text (HP, movement)
private static class Bar extends JComponent {
    double frac;
    String text = "";
    Color color = Color.GRAY;

    Bar() {
        setPreferredSize(new Dimension(300, 24));
        setMaximumSize(new Dimension(400, 24));
    }

    void set(double frac, String text, Color color) {
        this.frac = Math.max(0, Math.min(1, frac));
        this.text = text;
        this.color = color;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int w = getWidth(), h = getHeight();
        g.setColor(isOpaque() ? getBackground() : App.SHEET_BG);
        g.fillRoundRect(0, 0, w - 1, h - 1, 10, 10);
        g.setColor(color);
        g.fillRoundRect(0, 0, (int) Math.round((w - 1) * frac), h - 1, 10, 10);
        g.setColor(App.SHEET_BORDER);
        g.drawRoundRect(0, 0, w - 1, h - 1, 10, 10);
        g.setFont(new Font("SansSerif", Font.BOLD, 12));
        FontMetrics fm = g.getFontMetrics();
        int tx = (w - fm.stringWidth(text)) / 2, ty = (h + fm.getAscent() - fm.getDescent()) / 2;
        g.setColor(new Color(0, 0, 0, 140));
        g.drawString(text, tx + 1, ty + 1);
        g.setColor(Color.WHITE);
        g.drawString(text, tx, ty);
        g.dispose();
    }
}

// ===============================================================
// Board canvas
// ===============================================================
private class Board extends JComponent {
    double scale = 36, offX = 20, offY = 20;
    private Point pressPoint, lastPoint;
    private boolean panning, dragging;
    private Tok dragTok;
    private int grabX, grabY;           // square offset inside the dragged token
    private int ghostX = -1, ghostY = -1;
    private int hoverX = -1, hoverY = -1;
    private double hoverFx, hoverFy;

    Board() {
        setOpaque(true);
        MouseAdapter ma = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) { onPress(e); }
            @Override
            public void mouseDragged(MouseEvent e) { onDrag(e); }
            @Override
            public void mouseReleased(MouseEvent e) { onRelease(e); }
            @Override
            public void mouseMoved(MouseEvent e) { onMove(e.getPoint()); }
            @Override
            public void mouseExited(MouseEvent e) {
                hoverX = hoverY = -1;
                repaint();
            }
            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                zoomBy(Math.pow(1.12, -e.getPreciseWheelRotation()), e.getX(), e.getY());
            }
        };
        addMouseListener(ma);
        addMouseMotionListener(ma);
        addMouseWheelListener(ma);
    }

    double fx(double px) { return (px - offX) / scale; }
    double fy(double py) { return (py - offY) / scale; }

    void zoomBy(double k, double cx, double cy) {
        double ns = Math.max(8, Math.min(140, scale * k));
        k = ns / scale;
        offX = cx - (cx - offX) * k;
        offY = cy - (cy - offY) * k;
        scale = ns;
        repaint();
    }

    void fit() {
        int w = Math.max(200, getWidth()), h = Math.max(200, getHeight());
        double margin = showCoords ? 56 : 40;
        scale = Math.max(8, Math.min(80, Math.min((w - margin) / model.width, (h - margin) / model.height)));
        offX = (w - model.width * scale) / 2;
        offY = (h - model.height * scale) / 2;
        repaint();
    }

    private Tok tokenAt(int cx, int cy) {
        for (int i = tokens.size() - 1; i >= 0; i--) if (tokens.get(i).covers(cx, cy)) return tokens.get(i);
        return null;
    }

    private boolean inMap(int cx, int cy) {
        return cx >= 0 && cy >= 0 && cx < model.width && cy < model.height;
    }

    // Nearest door edge to (x, y) in square units, or null ({orientation, x, y} as in MapEditorPanel)
    private int[] doorAt(double x, double y) {
        int rx = (int) Math.round(x), ry = (int) Math.round(y);
        double dv = Math.abs(x - rx), dh = Math.abs(y - ry);
        boolean vertical = dv < dh;
        if (Math.min(dv, dh) > 0.22) return null;
        int[] e;
        if (vertical) {
            int cy = (int) Math.floor(y);
            if (rx < 0 || rx > model.width || cy < 0 || cy >= model.height) return null;
            e = new int[]{1, rx, cy};
        } else {
            int cx = (int) Math.floor(x);
            if (ry < 0 || ry > model.height || cx < 0 || cx >= model.width) return null;
            e = new int[]{0, cx, ry};
        }
        int v = model.getEdge(e);
        return v == MapEditorPanel.DOOR_CLOSED || v == MapEditorPanel.DOOR_OPEN ? e : null;
    }

    private MapEditorPanel.Pin pinAt(double x, double y) {
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y);
        MapEditorPanel.Pin p = model.pinAt(cx, cy);
        if (p == null) return null;
        double r = Math.max(0.3, 9 / scale);
        return Math.hypot(x - (p.x + 0.5), y - (p.y + 0.5)) <= r + 0.15 ? p : null;
    }

    private double drawnX(Tok t) {
        return Double.isNaN(t.drawX) ? t.x : t.drawX;
    }

    private double drawnY(Tok t) {
        return Double.isNaN(t.drawY) ? t.y : t.drawY;
    }

    private void onPress(MouseEvent e) {
        if (animating) {
            pressPoint = lastPoint = e.getPoint();
            panning = true; // the map can still be panned while a token slides
            dragTok = null;
            dragging = false;
            return;
        }
        requestFocusInWindow();
        pressPoint = lastPoint = e.getPoint();
        panning = dragging = false;
        dragTok = null;
        if (SwingUtilities.isLeftMouseButton(e) && placing == null && targeting == null && spellTargeting == null) {
            int cx = (int) Math.floor(fx(e.getX())), cy = (int) Math.floor(fy(e.getY()));
            Tok t = tokenAt(cx, cy);
            if (t != null) {
                dragTok = t;
                grabX = cx - t.x;
                grabY = cy - t.y;
                return;
            }
        }
        panning = true;
    }

    private void onDrag(MouseEvent e) {
        Point p = e.getPoint();
        if (dragTok != null) {
            if (!dragging && pressPoint.distance(p) > 4) dragging = true;
            if (dragging) {
                int cx = (int) Math.floor(fx(p.x)), cy = (int) Math.floor(fy(p.y));
                int[] a = anchorFor(dragTok.size, cx - grabX, cy - grabY);
                ghostX = a[0];
                ghostY = a[1];
                setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
                setStatus("Drop " + dragTok.label + " on square " + colName(ghostX) + (ghostY + 1)
                        + (inCombat ? " (repositioning doesn't use movement; use Move for that)" : "") + ".");
                repaint();
            }
            return;
        }
        if (panning) {
            offX += p.x - lastPoint.x;
            offY += p.y - lastPoint.y;
            lastPoint = p;
            if (pressPoint.distance(p) > 4) setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
            repaint();
        }
    }

    private void onRelease(MouseEvent e) {
        boolean wasClick = pressPoint != null && pressPoint.distance(e.getPoint()) <= 4;
        if (dragTok != null && dragging) {
            Tok t = dragTok;
            if (ghostX >= 0 && fits(t, t.size, ghostX, ghostY, false) && (ghostX != t.x || ghostY != t.y)) {
                t.x = ghostX;
                t.y = ghostY;
                if (moveMode) computeReach();
                persistSoon();
                setStatus("Moved " + t.label + " to " + colName(t.x) + (t.y + 1) + ".");
            } else if (ghostX >= 0 && (ghostX != t.x || ghostY != t.y)) {
                setStatus("That space is taken.");
            } else {
                setStatus(defaultStatus());
            }
            ghostX = ghostY = -1;
        } else if (wasClick) {
            if (SwingUtilities.isLeftMouseButton(e)) click(fx(e.getX()), fy(e.getY()));
            else if (placing != null || moveMode || targeting != null || spellTargeting != null || teleporting != null) cancelModes(); // right-click stops placing / moving / targeting
        }
        dragTok = null;
        dragging = panning = false;
        onMove(e.getPoint());
    }

    private void click(double x, double y) {
        if (animating) return; // wait for the slide (and any opportunity attack) to finish
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y);
        if (teleporting != null) { // a class feature's teleport: the picked square
            Tok tp = teleporting;
            if (inMap(cx, cy) && teleportOk(tp, cx, cy)) {
                Map<Tok, int[]> previous = positions();
                tp.x = cx;
                tp.y = cy;
                teleporting = null;
                queueOffers(proximityOffers(previous, tp));
                setStatus(tp.label + " teleports.");
                persistSoon();
                refreshAll();
                flushPrompts();
            } else setStatus("Pick a highlighted square within " + teleportFt + " ft. of " + tp.label + ", or Esc to stay.");
            return;
        }
        if (placing != null) {
            if (inMap(cx, cy)) placeAt(cx, cy);
            return;
        }
        if (spellTargeting != null) {
            spellClick(x, y, inMap(cx, cy) ? tokenAt(cx, cy) : null);
            repaint();
            return;
        }
        if (targeting != null) {
            Tok target = inMap(cx, cy) ? tokenAt(cx, cy) : null;
            if (target == null && inMap(cx, cy)) {
                MapEditorPanel.Torch tr = model.torchAt(cx, cy);
                if (tr != null && tr.hp > 0) target = torchTarget(tr);
            }
            if (target == null || target == active) {
                setStatus("Click a creature to attack with " + targeting.name + ". Right-click or Esc to cancel.");
                return;
            }
            TargetCheck tc = checkTarget(active, target, targeting);
            if (!tc.ok) {
                setStatus(target.label + ": " + tc.reason + " Pick another target, or Esc to cancel.");
                return;
            }
            WeaponRules.Attack atk = targeting;
            targeting = null;
            tc.cast = targetingCast; // True Strike: the spell is already paid for
            targetingCast = null;
            showAttackRoll(this, active, target, atk, tc, false);
            repaint();
            return;
        }
        Tok t = tokenAt(cx, cy);
        if (t != null) {
            showTokenDetail(this, t);
            return;
        }
        MapEditorPanel.Torch torch = torchAt(x, y);
        if (torch != null && !moveMode) {
            showTorchDetail(this, torch);
            return;
        }
        int[] door = doorAt(x, y);
        if (door != null) {
            int cur = model.getEdge(door);
            model.setEdge(door, cur == MapEditorPanel.DOOR_CLOSED ? MapEditorPanel.DOOR_OPEN : MapEditorPanel.DOOR_CLOSED);
            if (asset != null) asset.put("grid", model.toJson());
            if (moveMode) computeReach();
            setStatus(cur == MapEditorPanel.DOOR_CLOSED ? "Door opened." : "Door closed.");
            persistNow();
            repaint();
            return;
        }
        MapEditorPanel.Pin pin = pinAt(x, y);
        if (pin != null) {
            App.showInfoOverlay(this, pin.title.isEmpty() ? "Untitled Pin" : pin.title, "Pin • square " + colName(pin.x) + (pin.y + 1),
                    pin.notes.isEmpty() ? "No notes." : pin.notes, null);
            return;
        }
        if (moveMode) {
            int[] a = inMap(cx, cy) ? reachAnchorFor(cx, cy, x, y) : null;
            if (a != null) moveActiveTo(a[0], a[1], a[2]);
            else setStatus(active.label + " can't reach that square (" + moveLeft + " ft. left). Esc to stop moving.");
            return;
        }
        if (inMap(cx, cy)) {
            int fl = model.floor[cy][cx];
            int lv = lightLevels()[cy][cx];
            App.showInfoOverlay(this, MapEditorPanel.FLOOR_NAMES[fl], "Square " + colName(cx) + (cy + 1) + " • 5 ft. • " + Lighting.NAMES[lv],
                    MapEditorPanel.FLOOR_INFO[fl] + "\n\n" + Lighting.INFO[lv], null);
        }
    }

    // A mounted torch under the pointer (x, y in squares), or null
    private MapEditorPanel.Torch torchAt(double x, double y) {
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y);
        if (!inMap(cx, cy)) return null;
        MapEditorPanel.Torch t = model.torchAt(cx, cy);
        if (t == null) return null;
        double r = Math.max(0.3, 7 / scale);
        return Math.hypot(x - (t.x + 0.5), y - (t.y + 0.5)) <= r + 0.12 ? t : null;
    }

    private void onMove(Point p) {
        double x = fx(p.x), y = fy(p.y);
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y);
        hoverFx = x;
        hoverFy = y;
        hoverX = inMap(cx, cy) ? cx : -1;
        hoverY = inMap(cx, cy) ? cy : -1;
        if (dragging) return;
        if (placing != null) {
            setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        } else {
            boolean clickable = inMap(cx, cy) && (tokenAt(cx, cy) != null || (moveMode && reachCells.length > 0 && reachCells[cy][cx]));
            if (doorAt(x, y) != null || pinAt(x, y) != null || torchAt(x, y) != null) clickable = true;
            if (!panning) setCursor(Cursor.getPredefinedCursor(clickable ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
        }
        if (spellTargeting != null && hoverX >= 0) {
            if (spellTargeting.def.area()) {
                spellHover(x, y);
                setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
            } else {
                Tok t = tokenAt(hoverX, hoverY);
                if (t != null) {
                    String why = spellTargetProblem(spellTargeting, t);
                    setStatus(t.label + ": " + (why.isEmpty() ? "click to target with " + spellTargeting.def.name + "." : why));
                    setCursor(Cursor.getPredefinedCursor(why.isEmpty() ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                } else {
                    setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
                }
            }
        } else if (targeting != null && hoverX >= 0) {
            Tok t = tokenAt(hoverX, hoverY);
            if (t == null) {
                MapEditorPanel.Torch tr = model.torchAt(hoverX, hoverY);
                if (tr != null && tr.hp > 0) t = torchTarget(tr);
            }
            if (t != null && t != active) {
                TargetCheck tc = checkTarget(active, t, targeting);
                setStatus(t.label + ": " + tc.distance + " ft. away. " + (tc.ok ? (tc.disadvantage ? "In long range (Disadvantage). " : "In range. ")
                        + (tc.cover > 0 ? "Half cover (+2 AC). " : "") + "Click to attack." : tc.reason));
                setCursor(Cursor.getPredefinedCursor(tc.ok ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            } else {
                setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
            }
        } else if (moveMode && hoverX >= 0) {
            int[] a = reachAnchorFor(hoverX, hoverY, x, y);
            if (a != null) setStatus("Move " + active.label + " here: " + a[2] + " ft. (" + (moveLeft - a[2]) + " ft. left after).");
        } else if (!moveMode && placing == null && hoverX >= 0) {
            Tok t = tokenAt(hoverX, hoverY);
            if (t != null) setStatus(t.label + "  •  HP " + t.hp + " / " + t.maxHp + "  •  AC " + t.ac + "  •  " + teamName(t.team) + "  •  click for details, drag to move");
        }
        repaint();
    }

    // ---------------- painting ----------------
    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        MapEditorPanel.MapPainter p = new MapEditorPanel.MapPainter(model, scale, offX, offY);
        p.paintBase(g, getWidth(), getHeight());
        if (showLight) Lighting.paintOverlay(g, lightLevels(), model, scale, offX, offY, getWidth(), getHeight());
        paintZones(g);

        // reachable squares
        if (moveMode && showRange && reachCells.length == model.height) {
            for (int y = 0; y < model.height; y++) {
                for (int x = 0; x < model.width; x++) {
                    if (!reachCells[y][x]) continue;
                    Rectangle2D r = new Rectangle2D.Double(offX + x * scale + 1, offY + y * scale + 1, scale - 2, scale - 2);
                    g.setColor(REACH_FILL);
                    g.fill(r);
                    g.setColor(REACH_EDGE);
                    g.setStroke(new BasicStroke(1f));
                    g.draw(r);
                }
            }
        }

        p.paintEdges(g);
        for (MapEditorPanel.Torch tr : model.torches) Lighting.paintTorch(g, tr, scale, offX, offY, tr.x == hoverX && tr.y == hoverY);
        p.paintPins(g);
        if (showCoords) paintCoords(g);

        // tokens: defeated underneath, the active combatant on top
        List<Tok> drawOrder = new ArrayList<>(tokens);
        drawOrder.sort((a, b) -> {
            int ka = a == active ? 2 : a.down() ? 0 : 1, kb = b == active ? 2 : b.down() ? 0 : 1;
            return ka - kb;
        });
        for (Tok t : drawOrder) {
            if (dragging && t == dragTok) {
                paintToken(g, t, t.x, t.y, 0.35f);
                continue;
            }
            paintToken(g, t, drawnX(t), drawnY(t), 1f);
        }
        for (Tok t : drawOrder) if (!(dragging && t == dragTok)) paintLabels(g, t, drawnX(t), drawnY(t));

        // ghosts: drag target, placement preview, move preview
        if (targeting != null && active != null) paintTargets(g);
        if (spellTargeting != null) paintSpellTargeting(g);
        if (teleporting != null) {
            for (int ty = 0; ty < model.height; ty++) for (int tx = 0; tx < model.width; tx++) if (teleportOk(teleporting, tx, ty)) paintFootprint(g, tx, ty, teleporting.size, true);
        }

        if (dragging && dragTok != null && ghostX >= 0) {
            boolean ok = fits(dragTok, dragTok.size, ghostX, ghostY, false);
            paintFootprint(g, ghostX, ghostY, dragTok.size, ok);
            paintToken(g, dragTok, ghostX, ghostY, 0.8f);
        } else if (placing != null && hoverX >= 0) {
            int[] a = anchorFor(placing.size, hoverX, hoverY);
            boolean ok = fits(null, placing.size, a[0], a[1], false);
            paintFootprint(g, a[0], a[1], placing.size, ok);
            Tok ghost = new Tok();
            ghost.style = placing.style;
            ghost.label = placing.sourceName;
            ghost.size = placing.size;
            ghost.hp = 1;
            ghost.team = inCombat ? (PC.equals(placing.kind) ? 0 : 1) : -1;
            paintToken(g, ghost, a[0], a[1], 0.6f);
        } else if (moveMode && hoverX >= 0) {
            int[] a = reachAnchorFor(hoverX, hoverY, hoverFx, hoverFy);
            if (a != null) {
                paintFootprint(g, a[0], a[1], active.size, true);
                paintToken(g, active, a[0], a[1], 0.5f);
            }
        }

        p.paintLegend(g, getHeight());
        if (showLight && model.hasLighting()) Lighting.paintLegend(g, getWidth(), getHeight(), model.ambient);
        g.dispose();
    }

    // Targeting: ring every other creature green (in range), amber (long range: Disadvantage) or red (can't attack),
    // and draw a line with the distance to the hovered one
    private void paintTargets(Graphics2D g0) {
        Graphics2D g = (Graphics2D) g0.create();
        double ax = offX + (active.x + active.size / 2.0) * scale, ay = offY + (active.y + active.size / 2.0) * scale;
        Tok hovered = hoverX >= 0 ? tokenAt(hoverX, hoverY) : null;
        List<Tok> targets = new ArrayList<>(tokens);
        for (Tok tt : torchTargets()) {
            if (tokenAt(tt.x, tt.y) != null) continue; // a creature standing there is the target instead
            targets.add(tt);
            if (hovered == null && tt.x == hoverX && tt.y == hoverY) hovered = tt;
        }
        for (Tok t : targets) {
            if (t == active) continue;
            TargetCheck tc = checkTarget(active, t, targeting);
            Color c = !tc.ok ? new Color(230, 80, 80, 200) : tc.disadvantage ? new Color(240, 180, 60, 230) : new Color(110, 220, 130, 230);
            double s = t.size * scale, cx = offX + t.x * scale + s / 2, cy = offY + t.y * scale + s / 2, r = s / 2 * 0.98;
            g.setColor(c);
            g.setStroke(new BasicStroke(t == hovered ? 4f : 2.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f,
                    tc.ok ? null : new float[]{5f, 4f}, 0f));
            g.draw(new Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2));
            if (t == hovered) {
                g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10f, new float[]{6f, 5f}, 0f));
                g.draw(new Line2D.Double(ax, ay, cx, cy));
                String label = tc.distance + " ft." + (tc.cover > 0 ? " · half cover" : "");
                g.setFont(new Font("SansSerif", Font.BOLD, 12));
                FontMetrics fm = g.getFontMetrics();
                double mx = (ax + cx) / 2, my = (ay + cy) / 2;
                g.setColor(new Color(20, 22, 30, 220));
                g.fill(new RoundRectangle2D.Double(mx - fm.stringWidth(label) / 2.0 - 6, my - 10, fm.stringWidth(label) + 12, 20, 8, 8));
                g.setColor(c);
                g.drawString(label, (float) (mx - fm.stringWidth(label) / 2.0), (float) (my + 4));
            }
        }
        // the attacker's melee reach as a soft square
        if (targeting.melee && targeting.reach > 0) {
            int rc = targeting.reach / 5;
            Rectangle2D reachBox = new Rectangle2D.Double(offX + (active.x - rc) * scale, offY + (active.y - rc) * scale,
                    (active.size + rc * 2) * scale, (active.size + rc * 2) * scale);
            g.setColor(new Color(212, 175, 55, 28));
            g.fill(reachBox);
            g.setColor(new Color(212, 175, 55, 120));
            g.setStroke(new BasicStroke(1.5f));
            g.draw(reachBox);
        }
        g.dispose();
    }

    // Lasting spell areas: Entangle (green), Grease (amber), Fog Cloud (grey), with the spell's name
    private void paintZones(Graphics2D g0) {
        if (zones.isEmpty()) return;
        Graphics2D g = (Graphics2D) g0.create();
        for (CombatSpells.Zone z : zones) {
            Color c = "Entangle".equals(z.spell) ? new Color(70, 160, 70) : "Grease".equals(z.spell) ? new Color(190, 150, 60) : new Color(170, 175, 185);
            g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), z.obscured() ? 150 : 80));
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
            for (int k : z.cells) {
                int x = k % model.width, y = k / model.width;
                if (y >= model.height) continue;
                g.fill(new Rectangle2D.Double(offX + x * scale, offY + y * scale, scale, scale));
                if (y < minY || (y == minY && x < minX)) {
                    minX = x;
                    minY = y;
                }
            }
            if (minX != Integer.MAX_VALUE && scale >= 16) {
                g.setFont(new Font("SansSerif", Font.BOLD, 11));
                g.setColor(new Color(255, 255, 255, 200));
                g.drawString(z.spell, (float) (offX + minX * scale + 3), (float) (offY + minY * scale + 12));
            }
        }
        g.dispose();
    }

    // A spell waiting for targets: rings on creatures (green = valid, red = not, gold = picked) or the area template
    private void paintSpellTargeting(Graphics2D g0) {
        SpellCast c = spellTargeting;
        Graphics2D g = (Graphics2D) g0.create();
        if (c.def.area()) {
            if (hoverX >= 0) {
                Color fill = c.areaOk ? new Color(110, 168, 254, 70) : new Color(230, 80, 80, 60);
                Color edge = c.areaOk ? new Color(110, 168, 254, 200) : new Color(230, 80, 80, 200);
                for (int k : c.areaCells) {
                    int x = k % model.width, y = k / model.width;
                    Rectangle2D r = new Rectangle2D.Double(offX + x * scale + 1, offY + y * scale + 1, scale - 2, scale - 2);
                    g.setColor(fill);
                    g.fill(r);
                    g.setColor(edge);
                    g.setStroke(new BasicStroke(1f));
                    g.draw(r);
                }
                for (Tok o : areaTargets(c)) {
                    double s = o.size * scale, cx = offX + o.x * scale + s / 2, cy = offY + o.y * scale + s / 2, r = s / 2 * 0.98;
                    g.setColor(new Color(240, 180, 60, 230));
                    g.setStroke(new BasicStroke(3f));
                    g.draw(new Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2));
                }
            }
            if (c.def.range > 0) { // range box around the caster for placed areas
                int rc = c.def.range / 5;
                Tok t = c.caster;
                g.setColor(new Color(110, 168, 254, 110));
                g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{6f, 5f}, 0f));
                g.draw(new Rectangle2D.Double(offX + (t.x - rc) * scale, offY + (t.y - rc) * scale, (t.size + rc * 2) * scale, (t.size + rc * 2) * scale));
            }
        } else {
            for (Tok o : tokens) {
                String why = spellTargetProblem(c, o);
                boolean picked = c.picked.contains(o);
                if (o == c.caster && !why.isEmpty()) continue;
                Color col = picked ? App.GOLD : why.isEmpty() ? new Color(110, 220, 130, 230) : new Color(230, 80, 80, 170);
                double s = o.size * scale, cx = offX + o.x * scale + s / 2, cy = offY + o.y * scale + s / 2, r = s / 2 * 0.98;
                g.setColor(col);
                g.setStroke(new BasicStroke(picked ? 4.5f : 2.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f,
                        why.isEmpty() || picked ? null : new float[]{5f, 4f}, 0f));
                g.draw(new Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2));
            }
        }
        g.dispose();
    }

    private void paintFootprint(Graphics2D g, int x, int y, int size, boolean ok) {
        Rectangle2D r = new Rectangle2D.Double(offX + x * scale + 1, offY + y * scale + 1, size * scale - 2, size * scale - 2);
        g.setColor(ok ? new Color(120, 220, 140, 50) : new Color(230, 80, 80, 60));
        g.fill(r);
        g.setColor(ok ? new Color(120, 220, 140, 200) : new Color(230, 80, 80, 200));
        g.setStroke(new BasicStroke(2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{5f, 4f}, 0f));
        g.draw(r);
    }

    private void paintToken(Graphics2D g0, Tok t, double x, double y, float alpha) {
        Graphics2D g = (Graphics2D) g0.create();
        if (alpha < 1f) g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
        double s = t.size * scale;
        double cx = offX + x * scale + s / 2 + t.shakeDx, cy = offY + y * scale + s / 2;
        double r = s / 2 * 0.84;
        float ow = (float) Math.max(2.5, Math.min(8, scale * 0.1 * Math.sqrt(t.size)));
        if (t == active && inCombat && alpha >= 1f) {
            // active combatant: gold footprint + halo
            g.setColor(new Color(212, 175, 55, 45));
            g.fill(new Rectangle2D.Double(offX + x * scale + 1, offY + y * scale + 1, s - 2, s - 2));
            g.setColor(new Color(212, 175, 55, 210));
            g.setStroke(new BasicStroke(2f));
            g.draw(new Rectangle2D.Double(offX + x * scale + 1, offY + y * scale + 1, s - 2, s - 2));
            g.setStroke(new BasicStroke(ow * 0.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(new Color(212, 175, 55, 120));
            g.draw(Tokens.shape(CustomAssets.str(t.style, "shape"), cx, cy, r + ow * 1.2));
        }
        if (t.alert) {
            // waiting on its opportunity attack: red ring
            g.setColor(new Color(230, 70, 70, 200));
            g.setStroke(new BasicStroke(ow * 0.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(Tokens.shape(CustomAssets.str(t.style, "shape"), cx, cy, r + ow * 1.6));
        }
        Tokens.paint(g, t.style, t.label, cx, cy, r, teamColor(t.team), ow);
        if (t.down() && PC.equals(t.kind) && !t.dead) {
            // dying (amber) or Stable (green): dimmed, with the word across it
            Shape sh = Tokens.shape(CustomAssets.str(t.style, "shape"), cx, cy, r);
            g.setColor(new Color(15, 16, 22, 140));
            g.fill(sh);
            boolean st = t.stable();
            Color c = st ? new Color(124, 211, 138) : new Color(224, 160, 48);
            g.setColor(c);
            g.setStroke(new BasicStroke((float) Math.max(1.5, r * 0.08), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                    10f, st ? null : new float[]{(float) (r * 0.25), (float) (r * 0.18)}, 0f));
            g.draw(Tokens.shape(CustomAssets.str(t.style, "shape"), cx, cy, r + ow));
            String w = st ? "STABLE" : "DYING";
            g.setFont(new Font("SansSerif", Font.BOLD, (int) Math.max(8, r * 0.4)));
            FontMetrics fm = g.getFontMetrics();
            g.drawString(w, (float) (cx - fm.stringWidth(w) / 2.0), (float) (cy + (st ? fm.getAscent() / 2.5 : -r * 0.08)));
            if (!st) {
                // death save tallies: three green (successes) then three red (failures), filled when marked
                double d = Math.max(3, r * 0.2), gapD = d * 0.45, x0 = cx - (6 * d + 6 * gapD) / 2.0, y0 = cy + r * 0.18;
                g.setStroke(new BasicStroke((float) Math.max(1, d * 0.2)));
                for (int i = 0; i < 6; i++) {
                    boolean fail = i >= 3;
                    boolean on = fail ? i - 3 < t.deathFailures : i < t.deathSuccesses;
                    g.setColor(fail ? new Color(220, 60, 60) : new Color(124, 211, 138));
                    Ellipse2D.Double dot = new Ellipse2D.Double(x0 + i * (d + gapD) + (fail ? gapD : 0), y0, d, d);
                    if (on) g.fill(dot);
                    else g.draw(dot);
                }
            }
        } else if (t.down()) {
            Shape sh = Tokens.shape(CustomAssets.str(t.style, "shape"), cx, cy, r);
            g.setColor(new Color(15, 16, 22, 150));
            g.fill(sh);
            g.setColor(new Color(220, 60, 60, 220));
            g.setStroke(new BasicStroke((float) Math.max(2, r * 0.14), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            double k = r * 0.5;
            g.draw(new Line2D.Double(cx - k, cy - k, cx + k, cy + k));
            g.draw(new Line2D.Double(cx + k, cy - k, cx - k, cy + k));
        }
        if (alpha >= 1f && !OBJ.equals(t.kind)) paintSpellBadges(g, t, cx, cy, r, ow);
        g.dispose();
    }

    // Spell markers on a token: a red crosshair when it's marked (Hunter's Mark, Hex), a blue badge with the number
    // of spell effects on it, and a gold diamond while it concentrates
    private void paintSpellBadges(Graphics2D g, Tok t, double cx, double cy, double r, float ow) {
        if (scale < 14) return;
        boolean marked = CombatSpells.any(t.effects, e -> e.markDice > 0);
        if (marked) {
            g.setColor(new Color(235, 70, 70, 220));
            g.setStroke(new BasicStroke(Math.max(1.5f, ow * 0.5f)));
            double rr = r + ow * 1.1;
            g.draw(new Ellipse2D.Double(cx - rr, cy - rr, rr * 2, rr * 2));
            double a = rr * 0.35;
            g.draw(new Line2D.Double(cx, cy - rr - a, cx, cy - rr + a));
            g.draw(new Line2D.Double(cx, cy + rr - a, cx, cy + rr + a));
            g.draw(new Line2D.Double(cx - rr - a, cy, cx - rr + a, cy));
            g.draw(new Line2D.Double(cx + rr - a, cy, cx + rr + a, cy));
        }
        int n = t.effects.size();
        double b = Math.max(9, Math.min(16, r * 0.42));
        if (n > 0) {
            double bx = cx + r * 0.72, by = cy - r * 0.72;
            g.setColor(new Color(0x2B, 0x35, 0x52));
            g.fill(new Ellipse2D.Double(bx - b / 2, by - b / 2, b, b));
            g.setColor(SPELL_COLOR);
            g.setStroke(new BasicStroke(1.3f));
            g.draw(new Ellipse2D.Double(bx - b / 2, by - b / 2, b, b));
            g.setFont(new Font("SansSerif", Font.BOLD, (int) Math.max(8, b * 0.7)));
            FontMetrics fm = g.getFontMetrics();
            String s = n > 9 ? "9+" : String.valueOf(n);
            g.setColor(Color.WHITE);
            g.drawString(s, (float) (bx - fm.stringWidth(s) / 2.0), (float) (by + fm.getAscent() / 2.0 - 1));
        }
        if (!t.concentration.isEmpty()) {
            double dx = cx - r * 0.72, dy = cy + r * 0.72, h = b * 0.55;
            Path2D dia = new Path2D.Double();
            dia.moveTo(dx, dy - h);
            dia.lineTo(dx + h, dy);
            dia.lineTo(dx, dy + h);
            dia.lineTo(dx - h, dy);
            dia.closePath();
            g.setColor(App.GOLD);
            g.fill(dia);
            g.setColor(new Color(40, 30, 10));
            g.setStroke(new BasicStroke(1f));
            g.draw(dia);
        }
    }

    // Name and HP bar above the token
    private void paintLabels(Graphics2D g, Tok t, double x, double y) {
        boolean names = showNames && scale >= 20;
        boolean hp = showHp && scale >= 12;
        if (!names && !hp) return;
        double s = t.size * scale;
        double cx = offX + x * scale + s / 2, top = offY + y * scale + s / 2 - s / 2 * 0.84 - 3;
        Font f = new Font("SansSerif", Font.BOLD, (int) Math.max(10, Math.min(13, scale * 0.3)));
        g.setFont(f);
        FontMetrics fm = g.getFontMetrics();
        String name = t.label.length() > 22 ? t.label.substring(0, 21) + "…" : t.label;
        String hpText = t.hp + "/" + t.maxHp + (t.tempHp > 0 ? " +" + t.tempHp : "");
        Font hf = new Font("SansSerif", Font.BOLD, 10);
        FontMetrics hfm = g.getFontMetrics(hf);
        double barW = Math.max(34, Math.min(s * 0.9, 90));
        List<String> tags = new ArrayList<>(t.conditions);
        if (t.dodging) tags.add("Dodging");
        for (CombatSpells.Effect e : t.effects) if (!tags.contains(e.spell)) tags.add(e.spell);
        if (!t.concentration.isEmpty()) tags.add("◆" + t.concentration);
        String cond = tags.isEmpty() || scale < 20 ? "" : String.join(", ", tags);
        if (cond.length() > 28) cond = cond.substring(0, 27) + "…";
        double boxW = Math.max(Math.max(names ? fm.stringWidth(name) + 10 : 0, hp ? barW + hfm.stringWidth(hpText) + 14 : 0), cond.isEmpty() ? 0 : hfm.stringWidth(cond) + 10);
        double boxH = (names ? fm.getHeight() : 0) + (hp ? 10 : 0) + (cond.isEmpty() ? 0 : hfm.getHeight()) + 4;
        double bx = cx - boxW / 2, by = top - boxH;
        g.setColor(new Color(20, 22, 30, 215));
        g.fill(new RoundRectangle2D.Double(bx, by, boxW, boxH, 7, 7));
        g.setColor(t == active && inCombat ? App.GOLD : new Color(teamColor(t.team).getRed(), teamColor(t.team).getGreen(), teamColor(t.team).getBlue(), 170));
        g.setStroke(new BasicStroke(1f));
        g.draw(new RoundRectangle2D.Double(bx, by, boxW, boxH, 7, 7));
        double yy = by + 2;
        if (names) {
            g.setColor(t.down() ? App.TEXT_MUTED : App.TEXT_LIGHT);
            g.drawString(name, (float) (cx - fm.stringWidth(name) / 2.0), (float) (yy + fm.getAscent()));
            yy += fm.getHeight();
        }
        if (hp) {
            double barX = bx + 5;
            double frac = t.maxHp <= 0 ? 0 : Math.max(0, Math.min(1, t.hp / (double) t.maxHp));
            g.setColor(new Color(0, 0, 0, 160));
            g.fill(new RoundRectangle2D.Double(barX, yy + 2, barW, 6, 4, 4));
            g.setColor(hpColor(t));
            g.fill(new RoundRectangle2D.Double(barX, yy + 2, barW * frac, 6, 4, 4));
            g.setFont(hf);
            g.setColor(App.TEXT_LIGHT);
            g.drawString(hpText, (float) (barX + barW + 5), (float) (yy + 9));
            yy += 10;
        }
        if (!cond.isEmpty()) {
            g.setFont(hf);
            g.setColor(new Color(0xF0, 0xC0, 0x60));
            g.drawString(cond, (float) (cx - hfm.stringWidth(cond) / 2.0), (float) (yy + hfm.getAscent()));
        }
    }

    private void paintCoords(Graphics2D g) {
        if (scale < 12) return;
        g.setFont(new Font("SansSerif", Font.BOLD, (int) Math.max(9, Math.min(12, scale * 0.3))));
        FontMetrics fm = g.getFontMetrics();
        double colY = Math.max(fm.getAscent() + 2, offY - 5);
        double rowX = Math.max(4, offX - 6);
        boolean inside = offX - 6 < 22; // map starts at the left edge: draw row numbers just inside
        int step = scale < 18 ? 2 : 1;
        for (int x = 0; x < model.width; x += step) {
            String s = colName(x);
            double px = offX + (x + 0.5) * scale - fm.stringWidth(s) / 2.0;
            if (px < -20 || px > getWidth()) continue;
            g.setColor(new Color(0, 0, 0, 140));
            g.drawString(s, (float) px + 1, (float) colY + 1);
            g.setColor(App.GOLD);
            g.drawString(s, (float) px, (float) colY);
        }
        for (int y = 0; y < model.height; y += step) {
            String s = String.valueOf(y + 1);
            double py = offY + (y + 0.5) * scale + fm.getAscent() / 2.0 - 1;
            if (py < 0 || py > getHeight() + 20) continue;
            double px = inside ? rowX + 2 : rowX - fm.stringWidth(s);
            g.setColor(new Color(0, 0, 0, 140));
            g.drawString(s, (float) px + 1, (float) py + 1);
            g.setColor(App.GOLD);
            g.drawString(s, (float) px, (float) py);
        }
    }
}
}
