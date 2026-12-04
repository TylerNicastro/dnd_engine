# D&D Engine

A fan-made character builder and campaign toolkit for Dungeons & Dragons 5th Edition (2024 rules), written in Java Swing. It runs as a desktop app or in the browser.

**Try it in the browser:** https://tylernicastro.github.io/dnd_engine/

## Features

- **Character creation wizard:** species, class, ability scores (point buy, rolled or custom), background, skills, languages, spells and starting equipment.
- **Character sheets:** stats, skills, spells and spell slots, equipment, coins and conditions. Click any value to see what it is and where it comes from.
- **Level up:** hit points, multiclassing, feats and epic boons, new spells and spell swaps.
- **Asset Library:** browse all built-in content and create your own homebrew items, weapons, armor, spells, spell lists, feats, species, backgrounds, classes, subclasses, conditions, NPCs and maps. Homebrew can be shared as JSON packs.
- **Class builder:** classes are pure data. Start a class from a template (Full Caster, Half Caster or Martial), then fill in tabs for its base info and starting packages (with their worth in GP), proficiencies, magic, abilities at every level 1-20 (features, ASIs, spell list unlocks, the subclass choice) and subclasses. All 13 official classes and their subclasses are built the same way, and any of them can be duplicated as a starting point.
- **Tags and content filters:** every asset has tags (source book, homebrew, spell school, level and class, plus your own). Turn a tag off to hide that content from character creation and level up, for example to run a core-rules-only campaign.
- **Maps and combat:** grid maps with walls, doors and clickable encounter pins. Place character and NPC tokens (shape, color or a custom picture; Large and bigger creatures cover more squares), assign up to 10 teams, roll initiative and run turns with movement ranges that respect walls and doors.

## Running it

### Desktop

Ready-made download: [dnd_engine-desktop.zip](https://tylernicastro.github.io/dnd_engine/download.html) (needs Java 11 or newer; see the Download page for Windows, macOS and Linux steps).

To run from source you need a JDK (version 11 or newer).

```bash
javac -encoding UTF-8 -d bin src/*.java
java -cp bin App
```

Run it from the project folder so it can find `spells.json`, `weapons.json`, `beasts.json` and `classes.json`. Characters are saved to `characters.json` and homebrew to `custom_assets.json` in the same folder.

### Browser

The web version uses [CheerpJ](https://cheerpj.com/) to run the same Java code in the browser. From the repository root:

```bash
bash web/build.sh        # rebuild the browser app from src/
cd web
python3 -m http.server 8000
```

Then open http://localhost:8000/. Re-run the build command after changing Java source; the server serves the generated `web/dnd_engine.jar`, not `src/` directly. In the browser, your data is stored locally in your browser's storage; use **Backup & Restore** on the app's main menu to export or import a JSON backup. Pushes to `main` are deployed to GitHub Pages automatically (`.github/workflows/pages.yml`).

## Project layout

| Path | What it is |
| --- | --- |
| `src/App.java` | Entry point, main window and most screens |
| `src/GameData.java`, `SpellData.java`, `FeatData.java`, `WeaponData.java` | Built-in rules data |
| `classes.json`, `src/ClassData.java` | The official classes, subclasses and spell lists (data in the class editor's format) and the class rules built from them |
| `src/ClassFeatures.java`, `FeatureEditor.java`, `ClassEditor.java`, `ClassView.java` | Modular class abilities, the class editor and the class page |
| `src/CustomAssets.java`, `AssetLibraryPanel.java` | Homebrew data and the Asset Library |
| `src/Tags.java` | Tags and content filters |
| `src/LevelUpPanel.java`, `MapEditorPanel.java` | Level up and the map editor |
| `web/` | Browser build and website |

## Copyright and Wizards of the Coast

D&D Engine is an unofficial fan project. It is not affiliated with, endorsed, sponsored or approved by Wizards of the Coast.

Dungeons & Dragons, D&D, and the names of its products, worlds and characters are trademarks of Wizards of the Coast LLC. The game rules and rules content are © Wizards of the Coast LLC.

To be clear about what this project contains: the built-in data (spells, feats, classes, species, backgrounds, conditions and equipment) is condensed, paraphrased summaries of D&D rules. Some of it is covered by the System Reference Document (SRD 5.2), which Wizards of the Coast releases under the Creative Commons Attribution 4.0 license. Some of it is not: for example, content first published in *Xanathar's Guide to Everything*, *Tasha's Cauldron of Everything*, *Mordenkainen Presents: Monsters of the Multiverse* and *Eberron: Rising from the Last War*, along with names like the Artificer, Tabaxi and Warforged. That material is included for personal, non-commercial use, and I don't claim any rights to it. If you are Wizards of the Coast and want something removed, please open an issue and it will be taken down.

The summaries are not a replacement for the books. If you play D&D, please buy the official rulebooks.

Parts of this work include material from the System Reference Document 5.2 ("SRD 5.2") by Wizards of the Coast LLC, available at https://www.dndbeyond.com/srd. The SRD 5.2 is licensed under the Creative Commons Attribution 4.0 International License, available at https://creativecommons.org/licenses/by/4.0/legalcode.

The official classes and subclasses (`classes.json`: the 2024 *Player's Handbook* classes and their subclasses, plus the Artificer and its subclasses from *Eberron: Forge of the Artificer*) are short summaries written for this app; they describe what each feature does so the app can apply it, and don't reproduce the books' text. The class and subclass spell lists name spells; spells the app doesn't have yet are listed by name only.

The built-in beasts (`beasts.json`) are full stat blocks from the SRD 5.2. Five of them (Poisonous Snake, Giant Poisonous Snake, Quipper, Sea Horse and Giant Sea Horse) use their 2014 names and stat blocks from the System Reference Document 5.1 ("SRD 5.1") by Wizards of the Coast LLC, which is also licensed under the Creative Commons Attribution 4.0 International License. The markdown was converted into the app's NPC format; attack lines have their "Hit:" label restored and dinosaurs are stored as Beasts with the role "Dinosaur".

## License

The source code is released under the [MIT License](LICENSE). The license covers the code only, not the Wizards of the Coast content described above.
