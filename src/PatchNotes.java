import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;

// In-app patch notes: the main menu's "Patch Notes" button opens them as an in-window overlay.
// Add new releases at the TOP of NOTES: {date, title, bullet, bullet, ...}.
class PatchNotes {

static final String[][] NOTES = {
    {"2026-12-04", "Movement & proximity triggers",
        "Combat: Move activations now fire after voluntary movement, and Proximity Change activations fire when a creature crosses the selected distance. Proximity is checked step by step, including forced movement and teleports. Conditions can check that the mover ended closer to its target."},
    {"2026-12-03", "Class features in Combat",
        "Combat now runs class and subclass abilities from their builder parts, for official and homebrew classes alike: every activation (Active, turn start / end, rolls to hit, damage, checks, saves, conditions gained or lost, Hit Point changes, deaths, spells cast, rests, signals), condition block and effect is handled generically, so a new homebrew ability works without any extra setup.",
        "Abilities that cost nothing are applied on their own; reactions and abilities with limited uses are offered at the right moment (before or after the d20, when hit, when a save fails...), with a target picker when they affect other creatures.",
        "Lasting effects (auras, marks, AC / Speed / roll changes, resistances, condition immunities, ongoing damage, saves to end) are shown on each creature and end on schedule or when their ending condition happens.",
        "Rests on the character sheet also run abilities triggered by a rest (Sorcerous Restoration, Pact Magic slots...), and the rest preview lists them.",
        "Asset Library: the ability builder has new fields: At (who the trigger is aimed at), When (a per-effect condition), a fixed save DC, what happens on a save (on a failure, on a success or either), repeat saves to end an effect, once-per-turn uses and keeping a use on a failure.",
        "Official classes: about 450 abilities were rebuilt so Combat can run them (Brutal Strike, Cunning Strike, maneuvers, Evasion, Uncanny Dodge, Stunning Strike, Channel Divinity options, Wild Shape options, auras, smites, Invocations and many more).",
        "Characters: new \"+ Level 20 Test Characters\" button adds a level 20 character for every class and subclass."},
    {"2026-12-03", "Magic editor, Settings & scrolling text",
        "Asset Library: the class Magic tab is rebuilt in cards: Casting (caster type, spellcasting ability, spellcasting focus, ritual casting, and what a Long Rest lets the character change), Spell slots, Spells per level and Spell lists.",
        "Asset Library: new Custom slot progression: set the slots of every spell level (1st to 9th) at every class level, starting from the Full, Half or Third table, and choose how its levels count when multiclassing. Pact Magic classes can have their own slot count and slot level table.",
        "Asset Library: the per-level table now sets how many cantrips and spells a character can replace at each level. Level up offers that many swaps (including none).",
        "Asset Library: spell lists moved to the Magic tab (and to each subclass's card): the list, the class level it opens at, how it's used (choose from, always prepared, Mystic Arcanum), an optional spell level cap, free casts per Long Rest and its description.",
        "Asset Library: subclasses with their own spellcasting (Eldritch Knight, Arcane Trickster) use the same Magic controls. A class's page shows its focus, ritual casting, Long Rest rule, replacements and highest spell level per level.",
        "Official classes now list their spellcasting focus and ritual casting. Paladins and Rangers replace one prepared spell after a Long Rest, as in the 2024 rules; the character sheet shows each class's rule.",
        "New Settings on the main menu: a screen width slider (from the normal middle of the screen up to the whole width), seven color themes that apply right away, and zoom buttons.",
        "Every text box scrolls with the mouse wheel up and down, and sideways with Shift + wheel, exactly to the end of its text. When a box reaches its end, the page around it keeps scrolling.",
        "Character creation and level up: long descriptions in the info panels now scroll instead of being cut off."},
    {"2026-12-02", "Feature builder & Class Resources",
        "Asset Library: the Movement / Position condition has a new Moved in a Straight Line option, with a distance.",
        "Asset Library: new Preceded By condition with its own Prior Condition and Unless Interrupted By builders.",
        "Asset Library: Roll to Hit activations can have a cost (None, Action, Bonus Action or Reaction).",
        "Asset Library: a Modify Roll / DC number or dice can now count on the roll itself, not only after a failed roll.",
        "These new parts are recorded and shown on the ability; Combat doesn't run them yet.",
        "Asset Library: the \"By class level\" table is no longer cut off.",
        "Zoom in and out of any screen with Ctrl + mouse wheel or Ctrl + plus / minus. Ctrl + 0 goes back to 100%.",
        "Asset Library: Actions Taken This Turn with Movement now shows one comparison and number (such as Movement >= 15) instead of two.",
        "Asset Library: class abilities have a new builder with one row per part: Uses (unlimited, or limited with max uses, cost per use and replenish rules such as all on a Long Rest and one on a Short Rest), Duration (with Concentration and an optional ends-early condition), Activation, Magical, Condition and Effects.",
        "Asset Library: an ability can have several activations (Active with its action cost, turn start or end, damage rolls, rolls to hit, checks, saves, conditions gained or lost, rests, movement, Hit Point changes, signals and more), each showing only the fields it needs.",
        "Asset Library: conditions are built from blocks (has a condition, equipped or wielding, proficient with, ability score, Hit Points, resources, level, creature type and size, damage type, attack or spell type, cover, light, visibility, position, distance, Advantage, terrain, rolls, actions taken) joined with AND, OR, NOT and brackets.",
        "Asset Library: effects can be listed as many times as needed: damage, healing and Temporary Hit Points, conditions, immunities, damage resistance, roll and DC bonuses, ability scores, AC, Speed, proficiencies and Expertise, senses, languages, resources, extra actions and Extra Attack, forced movement, transformations, summons, spells, weapon and spellcasting changes, marks, prevention, signals and rerolls. Each has its own who, targeting, duration, kinds and amount (numbers, dice, Proficiency Bonus, an ability modifier, class level or half class level).",
        "Asset Library: lists in the builder are compact pickers instead of long checklists. A picker left empty shows \"Select at least one.\" in red and counts as all.",
        "Asset Library: new Class Resources tab (and resources on each subclass): value or dice trackers with a maximum by level and replenish rules. Abilities spend them from their Uses row. Rages, Bardic Inspiration Dice, Channel Divinity Uses, Wild Shape Uses, Second Wind Uses, Superiority Dice, Psionic Energy Dice, Focus Points and Sorcery Points are now Class Resources, shown as trackers on the sheet.",
        "Asset Library: every official class and subclass ability, and homebrew abilities saved earlier, now use the new builder. Uses spent on saved characters carry over. Parts the rules engine doesn't run yet are kept and shown on the ability as tracked for the table.",
        "Asset Library: the Add ability menu and other pop-up panels now scroll when they're taller than the window."},
    {"2026-12-02", "Class builder, every class & subclass, spell lists",
        "Asset Library: a new class starts from a template (Full Caster, Half Caster or Martial), then opens in tabs: Base (name, description, hit die, Weapon Mastery, multiclass requirement, starting packages A, B, C... with their worth in GP), Proficiencies, Magic (Prepared, Learned or Spellbook caster; spellcasting ability; slot progression; per-level tables), Levels and Subclasses.",
        "Asset Library: the Levels tab has every level 1-20. Add any number of abilities to a level: a Feature built from parts, an ASI / Feat (or Epic Boon), a Magic List Unlock, or the Subclass Choice, which adds the Subclasses tab. Subclass abilities are each labelled with their level, and a subclass can have its own spellcasting.",
        "Asset Library: every official class (all 13, levels 1-20) and all 53 of their subclasses are now built with this same system instead of being written into the app. Click a class for its full page with tabs, or duplicate it to make your own version.",
        "Asset Library: new Lists category for spell lists (class lists, subclass lists such as Life Domain Spells or Circle of the Moon Spells, and your own). A class's Magic List Unlock ability opens a list to it: spells to choose from, always prepared, or one spell of a set level (Mystic Arcanum).",
        "Asset Library: ability parts can now give Extra Attack, a wider Critical Hit range, extra Hit Points per level, Speed, Darkvision, skill, save, tool and language proficiencies, damage resistances, extra cantrips, and options defined on the ability itself (Divine Order, Hunter's Prey, Elemental Affinity...).",
        "Level up: subclasses are offered at the class's Subclass Choice level, feats at its ASI levels, and Eldritch Knights and Arcane Tricksters get their spells. Multiclassing checks each class's ability score requirement.",
        "Character creation: class equipment shows every package with what it's worth, and Bards and Monks pick their instruments and tools from a list."},
    {"2026-11-20", "Beasts & Wild Shape",
        "Asset Library: 91 beasts from the core rules (Wolf, Brown Bear, Giant Eagle, Tyrannosaurus Rex...) are built-in NPCs with full stat blocks. Click one for its stats, or Copy to Homebrew to edit it.",
        "Combat: place beasts from the Place Token picker, which now has a search box. Their attacks, Multiattack, initiative and Darkvision come from the stat block.",
        "NPCs: new Initiative, Senses, Languages, Bonus Actions and Reactions fields.",
        "Wild Shape: pick your known forms on the Wild Shape card (four Beasts of CR 1/4 at level 2, six of CR 1/2 at level 4, eight of CR 1 with flying forms at level 8). In Combat, Wild Shape asks which form to take and swaps in its size, Speed, AC, attacks, Darkvision and Strength, Dexterity and Constitution. You keep your own Hit Points, mental scores and proficiencies, gain Temporary Hit Points equal to your Druid level, and can't cast spells. Leave the form with a Bonus Action.",
        "Asset Library: homebrew features can use the same parts: a Creature form choice (creature types, highest CR by level, when Fly Speeds are allowed) and an effect that turns the character into a chosen form."},
    {"2026-11-20", "Class features (levels 1 and 2)",
        "Character sheet: every 2024 class feature for levels 1 and 2 is a card under Features & Traits, with what it does in numbers for your character. Click a card for the full rules.",
        "Character sheet: features with uses (Rage, Second Wind, Channel Divinity, Focus Points, Lay on Hands, Sorcery Points...) show pips you can click to spend or regain. New Short Rest and Long Rest buttons recover uses and spell slots.",
        "Character sheet: pick Expertise, Fighting Styles, Metamagic, Eldritch Invocations and extra languages on their feature cards. Expertise (★) and Jack of All Trades change your skills, and Unarmored Defense, Unarmored Movement, Danger Sense, Martial Arts and Divine / Primal Order training are applied automatically.",
        "Combat: a Class Features section on the Current Turn tab: Rage (resistances, extra damage, extended by attacking), Reckless Attack, Bardic Inspiration, Divine Spark, Turn Undead, Wild Shape, Second Wind, Action Surge, Flurry of Blows, Patient Defense, Step of the Wind, Uncanny Metabolism, Lay on Hands, Innate Sorcery, Font of Magic, Metamagic and more.",
        "Combat: Sneak Attack is added to qualifying hits, Bardic Inspiration can turn a failed attack, save or check into a success, and Tactical Mind is offered on failed checks.",
        "Asset Library: homebrew class and subclass features are built from parts (activation, uses and recharge, targets and saves, healing, damage, a lasting effect, turn-economy grants, extra damage on a hit, always-on bonuses, choices) instead of text, so any built-in feature can be rebuilt. \"Copy a built-in feature…\" starts from one.",
        "Asset Library: Save Draft keeps an unfinished asset without checking it. Drafts are listed at the top of their category and aren't used anywhere until you finish them."},
    {"2026-11-20", "Death saves & more actions",
        "Combat: characters at 0 HP fall Unconscious and Prone and make death saving throws at the start of their turns. Damage at 0 HP adds failures (two on a Critical Hit), three successes make them Stable, and three failures kill them.",
        "Combat: massive damage kills outright when the damage left over at 0 HP equals the character's Hit Point maximum. Dying characters keep their turns, healing wakes them, and dead characters can be revived from their details.",
        "Combat: new actions Grapple and Shove (each replaces one attack), Help (assist an attack, assist a check, or first aid), Hide, Search, Study, Influence and Ready.",
        "Combat: casting a spell and using a magic item are now both under the Magic action. Use Item covers nonmagical items and what each hand holds."},
    {"2026-11-20", "Testing tools & cantrips",
        "Characters: new Level Down button (−) removes the last level from a class: its HP roll, any feat gained at that level (with its ability increases), and spells past the new level's limits.",
        "Characters: new Duplicate button (📋) copies a character as \"<name> (Copy)\".",
        "Characters: \"+ Add Test Characters\" adds ready-made characters for testing, including a level 20 Wizard who can cast every spell.",
        "Combat: cantrips can be cast by characters and NPCs.",
        "Asset Library: homebrew spells get Combat fields (targeting, save, dice, lasting effects), and NPCs get spell lists, slots and per-day uses.",
        "Main menu: these Patch Notes."},
    {"2026-11-19", "1st-level spells in combat",
        "Combat: level 1 spells with slots, saves, attack rolls, area shapes and lasting effects (conditions, AC / Speed changes, ongoing damage, temporary HP).",
        "Combat: Concentration, reaction spells (Shield, Hellish Rebuke) and smites.",
        "Spells without full combat rules can still be cast as tracked utility spells."},
    {"2026-11-18", "Movement, action economy & species traits",
        "Combat: tokens slide square by square, and leaving an enemy's reach prompts its opportunity attack.",
        "Combat: action, Bonus Action and Reaction tracking, plus Dash, Disengage, Dodge and the Rogue's Cunning Action.",
        "Combat: conditions affect attacks, movement and actions, and damage vulnerability / resistance / immunity is applied.",
        "Species traits (2024 PHB): trait cards on the sheet, Darkvision, damage resistances, Dwarven Toughness and Warforged AC.",
        "Light & vision: map lighting (bright / dim / dark), mounted torches and carried light sources, with Darkness affecting attacks."},
    {"2026-11-17", "Combat & weapons",
        "Combat: maps, token placement, initiative order, teams, and weapon attacks with range, line of sight and cover.",
        "Weapons (2024 PHB): Weapon Mastery, a hand system for weapons and shields, and ammunition tracking.",
        "Tokens: custom shapes, colours and pictures for characters and NPCs.",
        "Tags & content filters for homebrew and built-in content.",
        "Backup & Restore: export or import every character and all homebrew as one JSON file.",
        "Website: faster web version, documentation and search."},
    {"2026-11-16", "First release",
        "Character creation wizard using the 2024 rules: species, class, background, ability scores, equipment and spells.",
        "Level Up with hit dice, feats and multiclassing.",
        "Character sheet: customizable, with every value clickable for more detail.",
        "Asset Library: create homebrew classes, subclasses, species, spells, items, NPCs and more.",
        "Map editor for building combat maps."},
};

static void showOverlay(Component anchor) {
    JPanel body = new JPanel();
    body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
    body.setBackground(App.SHEET_CARD);
    body.setBorder(new EmptyBorder(0, 0, 0, 8));
    for (int i = 0; i < NOTES.length; i++) {
        String[] n = NOTES[i];
        JLabel head = new JLabel("<html><b>" + App.escapeHtml(n[1]) + "</b>&nbsp;&nbsp;<font color='#9AA0B4'>" + n[0] + "</font></html>");
        head.setForeground(App.GOLD);
        head.setFont(new Font("SansSerif", Font.PLAIN, 15));
        head.setBorder(new EmptyBorder(i == 0 ? 0 : 16, 0, 6, 0));
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(head);
        for (int b = 2; b < n.length; b++) {
            JLabel line = new JLabel("<html><div style='width:460px'>• " + App.escapeHtml(n[b]) + "</div></html>");
            line.setForeground(App.TEXT_LIGHT);
            line.setFont(new Font("SansSerif", Font.PLAIN, 13));
            line.setBorder(new EmptyBorder(2, 6, 2, 0));
            line.setAlignmentX(Component.LEFT_ALIGNMENT);
            body.add(line);
        }
    }
    JScrollPane scroll = new JScrollPane(body);
    App.applyDarkScrollBar(scroll);
    scroll.setBorder(null);
    scroll.getViewport().setBackground(App.SHEET_CARD);
    scroll.setPreferredSize(new Dimension(540, 460));
    scroll.getVerticalScrollBar().setUnitIncrement(16);
    App.showSheetOverlay(anchor, "Patch Notes", scroll, null);
    SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(0));
}
}
