# KeepPlus

An Android notes app in the style of Google Keep, with Obsidian-style `[[wikilinks]]` between notes.

## Linking notes

- Type `[[` and pick a note from the suggestions, or tap the `[ ]` button in the toolbar.
- `[[Title]]` links to a note. `[[Title|other words]]` shows different text.
- Tap a link to open the note. If there is no such note yet, it is created.
- Each note lists the notes that link to it.
- Renaming a note updates the links to it.

Titles match regardless of case. If two notes share a title, links go to the older one. Links also work in checklist items.

## Everything else

Text notes and checklists, pinning, colours, labels, search, archive, trash (emptied after 7 days), undo, multi-select, grid or list layout, and dark theme. Notes are stored only on the device, apart from any Android system backup.

## Build

Open the folder in Android Studio, or with the Android SDK (platform 36) installed:

```
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # tests, plus screenshots in app/build/screenshots
```

Needs Android 8.0 or later. Built with Kotlin, Jetpack Compose and Room.

## Code layout

- `text/`: link and checklist parsing, with no Android dependencies
- `data/`: the database and the repository that all writes go through
- `ui/`: the home and editor screens
