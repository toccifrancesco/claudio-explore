# Explore macros: the script language

Explore is a file manager for Android. A **macro** is a saved list of file chores it runs on request: moving photos to the SD card, renaming them by date, clearing old downloads.

This manual describes the script language for writing macros. It is written for people and for AI assistants alike. If you are an assistant helping someone write a macro:

- ask what they want to automate;
- ask which folders are involved, if they haven't said;
- answer with one script in a code block, plus a short explanation.

Stick to what this manual describes. Anything else is refused by the parser, with the line number and the reason.

## What a macro can and can't do

A macro can:

- **copy**, **move**, **trash**, **rename** files and folders, and create folders (**mkdir**);
- pick files by folder, wildcard, type, extension, name, size, age, date and time of day;
- use variables, `for` loops, `while` loops and `if` / `elif` / `else`;
- check conditions: how many files a folder holds, their total size, free space, whether the phone is charging, the battery level.

A macro can't:

- **delete anything for good.** There is no delete or `rm`: `trash` sends items to Explore's trash, where they stay 30 days.
- **overwrite anything.** When a name is taken, Explore asks, exactly as for a manual move: keep both, skip, replace or merge. "Replace" sends the old file to the trash first.
- **skip the protection rules.** Android's own folders, apps' private folders and app databases are protected. Depending on settings they can't be touched, or the user must confirm.
- **run programs or commands**, reach the network, or read file contents. The one exception is a photo's date taken, which comes from its EXIF data.
- **leave the phone's drives.** Paths start with a drive name, and `..` is refused.

Every run works like this:

1. **Plan.** Explore simulates the macro on a virtual copy of the folders. Nothing changes on disk.
2. **Ask.** Every question goes in one dialog: name clashes, protected items, not enough space.
3. **Run.** Nothing is asked again unless something on the phone changed in the meantime.

The user can press ✕ at any time. **Everything the macro did is then put back**: moved and renamed items return, trashed items are restored, copies are deleted (their originals are still there, so nothing is lost; a copy whose original has gone goes to the trash instead). The same happens if the macro fails as a whole (a full drive, a refused question, an error in the script). If one single file fails (it vanished, it's still being written), it is skipped and reported, and the rest goes on.

## The basics

```
# Lines starting with # are comments.
move "internal:Download/*" where type image to "sd:Pictures/Downloads"
trash "internal:Download/*" where ext apk and older 30d
```

- One command per line; a `;` also separates commands.
- Paths are always in quotes.
- Keywords are case-insensitive.
- `->` can be written instead of `to`.

## Paths

A path starts with a drive name and a colon:

| prefix      | meaning                                                                   |
|-------------|---------------------------------------------------------------------------|
| `internal:` | the phone's internal storage (what Android calls /storage/emulated/0)     |
| `sd:`       | the SD card                                                               |
| `both:`     | internal **and** SD: the same path on both drives. Sources only.          |
| `usb:`      | a plugged-in USB drive                                                    |

After the colon comes the path inside that drive, with `/` between folders: `"internal:DCIM/Camera"`. The drive root is `"sd:"`.

Wildcards work in sources (never in destinations):

- `*` matches any run of characters: `"internal:Download/*.pdf"`.
- `?` matches exactly one character: `"sd:Music/track_??.mp3"`.
- `**` as a whole path part means "this folder and every folder inside it, at any depth": `"internal:DCIM/**/*.jpg"`.

More rules for paths:

- `*` doesn't match hidden names (those starting with a dot) unless the pattern itself starts with a dot.
- `**` doesn't enter hidden folders.
- Explore's trash and vault are never visible to macros.
- A path without wildcards names one item, file or folder. `move "internal:Old" to "sd:"` moves the folder Old itself, with its contents. `move "internal:Old/*" to "sd:Old"` moves what is inside it.
- A path that matches nothing is simply empty: no error, nothing happens.
- Names are case-insensitive, like the drives themselves.

## Commands

### copy, move

```
copy <files> to <folder>
move <files> to <folder>
```

These put the files (or folders) into the folder. A missing destination folder is created, along with its parents.

- A move within one drive is instant.
- A move between drives copies the file, checks the copy byte for byte, and only then removes the original.
- A clash with an existing name is a question for the user. The defaults are "keep both" for files and "merge" for folders.
- `paste` is a synonym of `copy`.

### trash

```
trash <files>
```

Sends the files or folders to Explore's trash on their own drive. They can be restored from Explore's Trash screen for 30 days.

### rename

```
rename <files> as "<new name pattern>"
```

Renames each file in place. The new name is built from the pattern and its `{tokens}`; see **Tokens** below.

- The **extension is always kept**: the pattern makes the part before it. Renaming `IMG_1.jpg` with `"holiday_{n}"` gives `holiday_1.jpg`.
- The pattern can't contain `/`: to change folder, use `move`.
- When two files would get the same name, the user is asked. The default is "keep both", which adds ` (1)`.
- The counter `{n}` follows the order of the files: by name, unless you sort them (see `by` below).

### mkdir

```
mkdir "sd:Backup/2026"
```

Creates the folder and any missing parent folders. A folder that already exists is fine.

### let

```
let photos = "internal:DCIM/Camera/*" where type image
move $photos to "sd:DCIM"
rename $photos as "{taken:YYYY-MM-DD}_{n:3}"
```

Gives a name to a set of files. A variable follows its files: after the move above, `$photos` refers to the files in their new place, so the rename works on them.

### stop

```
stop "the card is almost full"
```

Ends the macro early. What it has done so far **stays**; nothing is put back. The message is shown to the user.

## Choosing files: where

Any source can be narrowed with `where` and filters joined by `and`:

```
move "internal:Download/*" where type image, video and size > 2MB and older 7d to "sd:Media"
```

| filter                    | keeps                                                                       |
|---------------------------|-----------------------------------------------------------------------------|
| `type image, video`       | files of these kinds: `image`, `video`, `audio`, `doc`, `archive`, `apk`, `other` |
| `ext pdf, docx`           | files with these extensions (without the dot; case doesn't matter)          |
| `name "IMG_*"`            | names matching the pattern (`*` and `?`, case-insensitive)                   |
| `size > 5MB`              | files bigger than 5 MB. Also `<`, `>=`, `<=`. Units: `B`, `KB`, `MB`, `GB`, `TB` (1 MB = 1,000,000 bytes) |
| `older 30d`               | last modified more than 30 days ago. Units: `min`, `h`, `d`, `w`, `mo` (30 days), `y` (365 days) |
| `newer 12h`               | last modified less than 12 hours ago                                        |
| `before 2026-01-31`       | modified before that day (local time). `2026-01-31T18:30` is also accepted  |
| `after 2026-01-01`        | modified on or after that moment                                            |
| `time 22:00-06:00`        | modified at those hours of the day (any day); may wrap past midnight        |
| `files` / `folders`       | only files / only folders                                                   |
| `hidden`                  | names starting with a dot                                                   |
| `not <filter>`            | the opposite: `not type image`, `not name "*.tmp"`                          |
| `oldest 10`, `newest 10`  | the 10 least / most recently modified (after the other filters)             |
| `largest 3`, `smallest 3` | by size                                                                     |
| `first 5`, `last 5`       | by name                                                                     |
| `by name` / `by date` / `by size` / `by taken` | sort (add `desc` to reverse): sets the order of a `for` loop and of `{n}` |

Filters apply left to right. `oldest`, `newest`, `largest`, `smallest`, `first`, `last` and `by` work on what the earlier filters kept. Folders never match `type`, `ext` or `size`. Image types cover jpg, png, heic, webp, gif, raw and similar. Video, audio, doc and archive work the same way.

Several sources can be listed with commas: `trash "internal:Download/*.tmp", "sd:Download/*.tmp"`.

## Leaving things out: except

`except` lists files and folders to leave alone, after the sources (before or after `where`):

```
move "internal:Projects/*" except "internal:Projects/notes.txt", "internal:Projects/Keep" to "sd:Projects"
```

- An excluded **folder** stays with everything inside it.
- A folder that **holds** an excluded item doesn't go as a whole: the same folder is made at the destination, and the rest of its contents go into it one by one. If the list above also had `"internal:Projects/Code/secret.txt"`, the folder `Code` would end up as `sd:Projects/Code` without `secret.txt`, which stays where it was.
- The paths are full paths, like sources: `internal:`, `sd:`, `both:` or `usb:`. `*` and `?` work too (`except "internal:Download/*.part"`), but then the blocks editor can't show the macro.
- A path that doesn't exist leaves nothing out, and isn't an error.
- `except` works with `copy`, `move`, `trash` and `rename`, and in `let`, `for`, `count` and the other conditions.

## Tokens: {…}

Tokens fill in parts of a name, per file. They work in `rename` patterns and in **destination** folders, never in sources.

| token        | gives                                                                        |
|--------------|------------------------------------------------------------------------------|
| `{name}`     | the original name without its extension                                      |
| `{ext}`      | the extension, without the dot                                               |
| `{parent}`   | the name of the folder the file is in                                        |
| `{type}`     | image, video, audio, doc, archive, apk or other                              |
| `{taken}`    | when the photo or video was taken (EXIF), or the modified date if unknown    |
| `{modified}` | the last modified date                                                       |
| `{today}`    | the day the macro runs                                                       |
| `{n}`        | a counter from 1, in the order of the files. `{n:3}` pads it: 001, 002… Renames only |

Date tokens take a format after a colon: `{taken:YYYY-MM-DD_HH-mm-ss}`. Without one, the format is `YYYY-MM-DD`.

| letters | meaning            |
|---------|--------------------|
| `YYYY`  | year: 2026         |
| `YY`    | short year: 26     |
| `MM`    | month: 01–12       |
| `DD`    | day: 01–31         |
| `HH`    | hour: 00–23        |
| `mm`    | minutes: 00–59     |
| `ss`    | seconds: 00–59     |

Capital `MM` is the month and small `mm` the minutes. Any other character is copied as is. A name can't contain `\ / : * ? " < > |`. A `:` therefore can't appear in a name, so use `-` or `.` in times.

Examples:

```
rename "sd:WhatsApp/Pictures/*" as "{taken:DD-MM-YYYY_HH-mm-ss}_{n:3}"
move "internal:DCIM/Camera/*" to "sd:Photos/{taken:YYYY}/{taken:MM}"
copy "internal:Download/*" to "sd:Sorted/{type}"
```

## Phases

A macro can be split into phases:

```
phase "clear"
trash "internal:WhatsApp/Media/WhatsApp Documents/*" where older 30d
move "internal:WhatsApp/Media/WhatsApp Images/*" to "sd:WhatsApp/Pictures"

phase "rename"
rename $prev as "{taken:DD-MM-YYYY_HH-mm-ss}_{n:3}"
```

- Phases run one after the other. Each one is planned on the disk as the previous one left it.
- `$prev` holds everything the previous phase produced: files copied or moved (in their new place), renamed files, new folders.
- Variables made with `let` live inside their phase.
- `$last` holds what the previous command in the same phase produced.
- Without any `phase` line, the whole script is one phase. At most 20 phases.

## Loops and conditions

```
for f in "internal:Download/*" where type doc by date
  move $f to "sd:Documents/{modified:YYYY}"
done

while count "internal:Screenshots/*" > 50
  move "internal:Screenshots/*" where oldest 10 to "sd:Screenshots"
done

if charging and free sd > 2GB then
  copy "internal:DCIM/Camera/*" where newer 1d to "sd:Backup/Camera"
elif battery < 20 then
  stop "battery low: try again while charging"
else
  stop "plug the phone in to back up"
fi
```

- `for <name> in <files> … done`: runs the block once per file, with `$name` holding that one file. The optional `do` after the files is allowed.
- `while <condition> … done`: repeats while the condition holds. **It stops with an error after 1000 rounds**, so it can never run forever. Each round must change something the condition looks at.
- `if <condition> then … elif <condition> then … else … fi`: `then`, `elif` and `else` are optional.

Conditions:

| condition                       | true when                                                    |
|---------------------------------|--------------------------------------------------------------|
| `count <files> > 5`             | the number of matching items compares (`>` `<` `>=` `<=` `=` `!=`) |
| `size <files> > 1GB`            | their total size compares (folders count their contents)      |
| `exists <files>`                | at least one item matches                                    |
| `empty <files>`                 | nothing matches, or the matches are empty folders            |
| `free sd > 2GB`                 | free space on a drive (`internal`, `sd`, `usb`) compares; it counts what the macro already plans to write |
| `charging`                      | the phone is charging                                        |
| `battery < 20`                  | the battery level in percent compares                        |
| `not`, `and`, `or`, `( )`       | combine conditions; `not` binds tightest, then `and`, then `or` |

Conditions and loops see the effects of earlier lines, because the whole phase is simulated first.

## Running on its own

In the editor, **runs on its own** sets when a macro starts without ▶. It isn't part of the
script; a macro can have several, and any of them starts it:

| trigger                     | when it runs                                                          |
| --------------------------- | --------------------------------------------------------------------- |
| when Explore opens          | Explore starts, or comes back after 10 minutes or more away            |
| while charging              | once per charge                                                       |
| every day at 21:00          | once a day, at that time or at the first check after it              |
| when a folder fills up      | the folder holds more than N files right inside it; once, until it goes back under N |

- Nothing runs in the background all the time: Android lets Explore check about every 15 minutes,
  so a time or a charge can be up to ~15 minutes late (more when the phone sleeps deeply).
- A run that would need an answer (a name taken, a protected item, not enough space) **moves
  nothing**: a notification asks you to look, and tapping it shows the usual review. With
  Explore open, the review comes up straight away.
- Runs with nothing to do stay silent. Others report with a notification, with **put back**.
- Automatic runs wait while something else runs, while a macro is open in the editor, or while
  an interrupted run waits for PUT BACK / KEEP.
- Inside the script, `if charging` or `if count "internal:Download/*" > 50` can still decide what
  a run does.

## Limits

- At most 100,000 lines executed (counting each loop round) and 100,000 items touched per run.
- A `while` stops after 1000 rounds.
- Scripts are at most 64 KB.
- Files modified in the last few seconds are skipped: another app may still be writing them.
- Links (symlinks) are never copied.
- Files over 4 GB can't go to a FAT32 card.

## Complete examples

**Clean WhatsApp and file photos by date on the SD card:**

```
phase "tidy"
trash "internal:Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents/*" where older 30d
move "internal:Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/*" where type image to "sd:WhatsApp/Pictures"

phase "rename"
rename $prev as "{taken:DD-MM-YYYY_HH-mm-ss}_{n:3}"
```

**Keep Download tidy:**

```
move "internal:Download/*" where type image, video to "internal:Pictures/From downloads"
move "internal:Download/*" where type doc to "internal:Documents/{modified:YYYY}"
trash "internal:Download/*" where ext apk and older 14d
```

**Back up new camera photos while charging:**

```
if not charging then
  stop "plug the phone in first"
fi
copy "internal:DCIM/Camera/*" where newer 1d to "sd:Backup/Camera/{taken:YYYY-MM}"
```

**Keep at most 100 screenshots on the phone:**

```
while count "internal:Pictures/Screenshots/*" > 100
  move "internal:Pictures/Screenshots/*" where oldest 20 to "sd:Screenshots"
done
```
