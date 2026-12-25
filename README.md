# KeepPlus

An Android notes app in the style of Google Keep, with Obsidian-style `[[wikilinks]]` between notes and sync through plain Markdown files.

## Linking notes

- Type `[[` and pick a note from the suggestions, or tap the `[ ]` button in the toolbar.
- `[[Title]]` links to a note. `[[Title|other words]]` shows different text.
- Tap a link to open the note. If there is no such note yet, it is created.
- Each note lists the notes that link to it.
- Renaming a note updates the links to it.

Titles match regardless of case. If two notes share a title, links go to the older one. Links also work in checklist items.

## Everything else

Text notes and checklists, images, drawings, voice notes, reminders (once or repeating), pinning, colours, labels, search, archive, trash (emptied after 7 days), undo, multi-select, grid or list layout, and dark theme.

## Syncing between devices

KeepPlus has no server. In **Sync and backup**, choose a folder; every note is kept there as a Markdown file. An app such as Syncthing or Nextcloud copies the folder between devices, and KeepPlus uses the same folder on each. While the app is open it checks every 30 seconds; otherwise about every 30 minutes.

- If a note changed on two devices, the newer text stays and the older is kept as a separate "(conflict)" note.
- Deleting a note, or its file, puts it in the trash on your other devices. An edit made elsewhere wins over a deletion.
- `keepplus-folder.json` shows that the folder is really there. If it is missing, nothing is synced or deleted.
- Files directly in the folder are synced, not those in subfolders. Files over 1 MB are skipped.

## Sharing with other people

Share a folder with people in your sync app and add it under **Shared with other people**. Then use Share on a note to put it there. Everyone with the folder can read, change and delete the note. Pins, archiving and reminders stay private to each person.

## Backup and import

**Back up to Markdown** writes one ZIP of all notes outside the trash, with their attachments. **Import Markdown** takes such a ZIP, single `.md` files, or a zipped Obsidian vault. It never overwrites a note: if one has changed since the backup, the old version is added as "(imported)".

## File format

```
---
keepplus-id: 4f0c...
created: 2026-12-25T10:00:00Z
updated: 2026-12-25T10:05:00Z
labels: ["Travel"]
color: mint
checklist: true
reminder: 2026-12-26T08:00:00Z
repeat: weekly
---
- [ ] Passport
- [x] Book [[Hotel]]

![[attachments/kp-....jpg]]
```

`title` is added when the title can't be the file name. Front matter from other apps is kept. Drawings are SVG and voice notes are M4A. Attachments always go at the end of a note.

## Build

Open the folder in Android Studio, or with the Android SDK (platform 36) installed:

```
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # tests, plus screenshots in app/build/screenshots
```

Needs Android 8.0 or later. Built with Kotlin, Jetpack Compose and Room.

## Code layout

- `text/`: links, checklists, drawings and the Markdown format, with no Android dependencies
- `data/`: the database and the repository that all writes go through
- `sync/`: folder sync, backup and import
- `reminders/`, `media/`: alarms and notifications, voice recording
- `ui/`: the screens
