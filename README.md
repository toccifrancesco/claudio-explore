<p align="center"><img src="docs/icon.png" width="96" alt="Explore icon: a blue folder in front of a magenta one, filling the icon"></p>

# Explore

**A file manager for Android that never loses a file.** Internal storage and the
SD card show as one tree, so moving the files that pile up (WhatsApp media,
Download, Pictures…) to the card takes two taps. Every move is checked and
verified, and can be undone.

Explore is part of **claudio**, a suite of vibe-coded Android apps with a black
theme and a bold look inspired by [Teenage Engineering](https://teenage.engineering)
hardware. All claudio apps are open source and free.

**Private and offline.** Explore has no internet access. No accounts, no cloud,
no ads, no analytics. It asks for access to all files (it's a file manager) and,
if you use macros that run on their own, for notifications.

<p align="center">
  <img src="docs/screenshots/home.png" width="200" alt="Home: pins, macros and the merged folder tree">
  <img src="docs/screenshots/macro.png" width="200" alt="The macro editor, with a trigger set">
  <img src="docs/screenshots/table.png" width="200" alt="A CSV file shown as a table">
  <img src="docs/screenshots/code.png" width="200" alt="A Kotlin file with syntax colors">
</p>

## Install

Download the APK from the [latest release](../../releases/latest) and open it on
your phone (you may need to allow installs from your browser or file manager).
Android 11 or newer is required.

The release APK is signed with a debug key, so Android may show a warning, and
future versions install over it only if they are signed with the same key.

## What it does

**One tree.** A folder that exists on both sides (`Download`, `Documents`…) is one
row, marked with both side symbols: blue for internal storage, magenta for the SD
card (both colors can be changed). Folders on both sides are colored in proportion
to what each side holds, and show their size. USB drives open as their own trees.

**Moving.** Select, press `MOVE`, keep browsing and add more, then `HERE` (the open
folder, on the side you pick) or `⇄` (the same folder on the other side: the quick
way to empty a mixed folder onto the card). Name clashes ask: keep both, skip,
replace or merge, with "apply to all". Replace never destroys: the old file goes to
the trash.

**Safety first.** Everything goes through one engine:
- checks before anything changes (free space, clashes, protected folders, 4 GB on
  FAT32, files still downloading);
- moves across volumes copy to a hidden part file, sync, compare SHA-256, and only
  then delete the original;
- a journal: if the app dies mid-way, the next launch resumes or rolls back;
- undo for the last operation, and a 30-day trash on each volume;
- `Android/data`, app databases and backups and the drive roots are protected.

**Search** filters the open folder at once, then looks through every subfolder on
both sides, and inside text files, Word/ODT documents and (on Android 15 and newer)
PDFs.

**Macros** are saved file chores, listed under the pins with a ▶ button: "move
WhatsApp photos older than a month to the SD card, sorted by year". Build them
from blocks (move, copy, rename, trash, new folder; filters by type, age, size,
name; except lists; sorting into date folders) or write them in a small script
language, documented in the app and easy to hand to an AI assistant. Before
anything moves, the whole macro is simulated and every question is asked up
front. ✕ while it runs puts everything back.

A macro can also **run on its own**: when Explore opens, while charging, every day
at a set time, or when a folder holds more than N files. It never answers a
question by itself: if a name is taken or space runs short, nothing moves and a
notification asks you. Finished runs notify with a **put back** button. There's no
service running all the time, only a check about every 15 minutes.

**Text viewer.** Text, logs, code, CSV and markdown open inside Explore, at any
size up to 2 GB: lines are read from disk only when shown, so a 16 MB log of
200,000 lines opens in about a second. Line numbers, find, vim-like syntax colors,
CSV/TSV as a table with a sticky header, rendered markdown. **Open with…** hands
the file to another app.

**Editing.** Press **EDIT** to write in any of those files, up to 1 MB: text and code in
a text field, CSV/TSV cell by cell in the table, with undo and redo. Saving writes a new
file, checks it and swaps it in one step; the version before goes to the trash. Encoding
and line breaks stay as they were, and unsaved writing is still there if Android closes
the app.

**Vault.** An encrypted folder behind a password (AES-256, streaming, with Tink).
Files open in other apps by decrypting on the fly, never writing plaintext to disk.
A forgotten password can't be recovered.

**Also:** pins, recent files, stats per disk, list or grid, a scroll bar you can
drag, zip and unzip, share, new folders and new text files.

## Build from source

Requirements: JDK 17 or newer and the Android SDK (set `ANDROID_HOME`, or
`sdk.dir` in `local.properties`).

```bash
./gradlew :app:assembleDebug         # debug build
adb install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest     # the engine, macro, viewer and editor tests
```

`./gradlew :app:assembleRelease` makes a minified release build, signed with the
debug key so it can be sideloaded without a keystore.

The macro language manual is
[`app/src/main/assets/macros.md`](app/src/main/assets/macros.md).

## Project layout

```
app/           the Explore app: Kotlin, Jetpack Compose, Room, WorkManager
core/design/   the claudio design system: theme, fonts, glyphs, components
```

`core/design` is shared by every claudio app; this repository carries its own
copy so it builds on its own.

## License

Explore is released under the [MIT License](LICENSE).

It bundles two fonts under the SIL Open Font License 1.1:
[Space Mono](https://fonts.google.com/specimen/Space+Mono) and
[Doto](https://fonts.google.com/specimen/Doto). Their license files are in
[`core/design/licenses`](core/design/licenses).

Teenage Engineering is named only as a design inspiration. claudio is not
affiliated with or endorsed by Teenage Engineering.
