# Library

How PiPlayer builds and keeps its music library: the library database, its sync with the platform's media index, and
the lists built on it. This is the specification of milestone M2a (features.md); each step of M2a adds its section.
The data model it implements is sketched in track-identification.md §10 (TI below).

## 1. Library database and media index sync (M2a step 1)

### 1.1 Database file

- `library.db` holds everything that can be rebuilt from the media index and the files (TI §10.1). It lives under
  `Context.getNoBackupFilesDir()`, which Auto Backup skips, and is opened with Room 3 on the SQLite bundled with the
  app (`BundledSQLiteDriver`, about 1 MB per ABI): the same version on every device, with JSON functions. On the API 30
  emulator it wrote the 20 000 rows of a table in 0.11 s instead of 2 s on the platform's SQLite, which has no JSON
  functions there and pays for every bound value, and it read them three times as fast.
- It has no migrations: when its schema version changes, Room drops every table and the next sync fills them again
  (§1.3). Its schema is not exported, as nothing outside the app reads it. The version also changes when the stored
  text changes without a change of schema, as with the search normalization in version 4 (TI §4.1, §10.1).
- Only the main process opens it (§1.5).

### 1.2 Tables in step 1

- `audio_file`: one row per audio row of the media index, with PiPlayer's own row ID, the index's ID, the volume, the
  relative path, the display name, the size, the modification time, the index generation of the last change, the MIME
  type, and the kinds the index gives it: music, podcast, audiobook, ringtone, notification sound, alarm, recording.
  Android 11 has no recording flag, so it is unknown there. Since M2b also the date the index added the file
  (`date_added`, for Recently added, §17.1).
- `media_index_entry`: the index's values for the file (title, artist, album, album artist, composer, genre, year,
  track number, length), as the index gives them. Later steps use them only until the tag pass has read the file
  (TI §7.1).
- `track_display`: what lists show and sort by: title, artist, album and length, the title key and the search text.
    - One resolver computes these values from the precedence levels of TI §7.1. The title is the first of: the file's
      tag once the tag pass has read it, the index's title until then, the file name parsed as in TI §3.3, the display
      name without its extension. The artist goes the same way, without the last step.
    - Before the read, the index's placeholder `<unknown>` and blanks count as empty. After it, an empty tag stays
      empty: the index no longer fills it, only the file name.
    - The album is the tag or, until the read, the index's value. The length is the exact one once measured (step 7),
      then the index's, then the tag reader's estimate (a length of 0 counts as none).
    - The title key is the title normalized as for search (TI §4.1). Step 11 replaced it with the collator's key of the
      title, `title_sort` (§11.1).
    - The search text joins the normalized title, all artists, album, composers, genres and display name without its
      extension with spaces, leaving out empty values, and keeps the glued forms of each field's names (TI §10.1).
      Search itself arrives in step 12; the column and its index exist now, so that
      search can be measured on the real schema early.
- Since M2b `display_genre`: each genre of a file as lists group it (§19.1), from the same resolver.
- `volume_sync_state`: per volume, the index version and generation the last sync reached.

### 1.3 Sync

- **What is read.** Every audio row of the media index on every attached external volume (the names
  `MediaStore.getExternalVolumeNames` returns), whatever its kind: later steps hide ringtones, recordings and short
  files by a setting rather than by not knowing them. Pending and trashed rows are not read, as the index leaves them
  out by default. Files that the index files as video (audio-only WebM, Matroska, 3GP) are not audio rows and stay out
  of the library; reading them would need the video permission on Android 13+ (`later`).
- **Full or incremental, per volume.** A volume gets a full sync when it has no sync state yet, when its index version
  differs from the stored one (the index was rebuilt, so its IDs and generations mean nothing any more), or when its
  generation is lower than the stored one. Otherwise it gets an incremental sync: the rows whose generation of change
  is higher than the stored generation are read and stored again.
- **Deletions.** Deleted rows leave no trace in the generations, so every sync of a volume also reads the IDs of all
  its audio rows and removes the stored files whose IDs are gone.
- **Row identity.** An incremental sync matches stored files by the index's ID. A full sync matches them by location
  (volume, relative path, display name), so that a file keeps PiPlayer's row ID across an index rebuild, which gives
  every file new IDs; unmatched stored files are removed and unmatched index rows added.
- **Generation.** The generation stored for a volume is the one read before its rows: a change that lands while the
  sync reads is read again by the next sync, never missed.
- **An index rebuilt during a sync.** The version is read again after the rows and IDs; if it changed, the volume
  keeps its files this time and the next sync, asked for at once, reads it in full.
- **Volumes that go away.** The files and the sync state of a volume that is no longer attached are removed (an
  unmounted SD card's songs disappear, as before). A volume whose version cannot be read at the moment is skipped and
  keeps its files.
- **One transaction.** Each sync writes its changes in one transaction, so a list never sees half a sync, and a sync
  that changes no file writes no file rows. A sync that fails is logged and leaves the database as it was. Rows go in
  as `INSERT OR REPLACE` of up to 2 000 rows per statement, each statement holding its rows as SQL literals (a quote
  doubled, a blob as hex, a text with a NUL character as the bytes of its UTF-8, an unpaired surrogate as U+FFFD);
  a changed file is written again under its row ID, a new one takes the next free ID. SQLite parses literals about
  three times as fast as it takes the same values out of a JSON parameter, which the writes used before. Room keeps a
  connection's last 25 prepared statements by their text, and a bulk statement's text never comes again, so one of
  32 KB or more is pushed out of that cache right after it runs; a smaller one stays, so that the other statements of
  its transaction stay prepared.
- **The first sync's budget.** The display values are resolved on all cores but one while the transaction writes the
  files, and each chunk of 2 000 is written as soon as it is resolved; the next statements are built on another thread
  while SQLite runs the one before. Into an empty library the indexes of the written tables are dropped and created
  again after the rows, inside the same transaction. Each sync logs how long it read the index and how long it wrote.
- **What the tag pass found stays.** A file stored again with the same size and modification time, also after a
  rename or an index rebuild, keeps what the tag pass found: its technical columns and `track` row, its failure, its
  content key and its count of failed reads. Its display values are resolved again, so a new name counts where the name
  is used. A change of size or modification time forgets all that, and the next pass reads the file again.
- **New display rules.** `library_meta.display_version` records the rules `track_display` was derived by. When the
  app's differ, the next sync derives every display row again from the stored values, without reading any file.
- **Journal mode.** The database is set to WAL explicitly, because the automatic choice gives a single connection on a
  device with little memory and lists would wait for writes.
- **When it runs.** In the main process only, one sync at a time, on a background thread:
    - when the process starts, if the app holds the audio permission;
    - when the permission is granted while the process runs;
    - a second after the media index reports a change to its audio rows (once for a burst of changes), from then on
      for as long as the process lives: while the screen is open and while only playback runs.
  A request that arrives during a sync starts one more sync after it; starting the library again (every new Songs
  screen does) asks for nothing. Without the permission nothing is synced: the
  index would show only the app's own files, and the deletion check would empty the library.
- **Ready.** The library is ready once a sync has finished or failed in this process, or as soon as the database
  shows that an earlier process synced it. It knows its folders only once a sync has succeeded, in this process or an
  earlier one: a failed first sync leaves it ready with no folders known.

### 1.4 Songs from the library

- The Songs screen and the playback service list the songs of the library: the files the index counts as music,
  as in M1 (playback.md §2.1). A song's URI is the index's content URI; since step 8 its ID is the file ID of
  PiPlayer (§8.4), which queue requests and the session's media IDs carry.
- Order: by the title key, compared as Unicode code points, then by the index's ID (since step 11, by the collator's key,
  §11.1). The database sorts; the list
  keeps the order it is given.
- The screen shows "Loading" until the library is ready, so a first launch never shows "No songs" while the first
  sync runs. It reads the list from the library when it starts and again after every sync that changed files and, since
  M3, after every run of the decision mirror that changed decided values (§3.5, TI §7.1; a run for the tag pass's
  batches waits for the sort after the pass); it no longer watches the media
  index itself. Before the list is first shown, the screen reads its first 50 songs on their
  own and shows them while it reads the whole list, which takes a few hundred milliseconds for 20 000 songs; the
  rows keep their places when the rest arrives.
- The list held in memory stays shared by the screen and the playback service (playback.md §2.1, §2.3); the service
  reads the library when it runs without the screen. A kept list is not handed out once a sync has changed the
  library since it was read, or since M3 a decision has changed decided values (§3.5, except a run for the tag pass's
  batches, which counts as a batch), so a tap never plays a list the
  screen no longer shows. A read while the library is not
  ready yet (the service restoring a saved queue during the first sync) waits for it, up to 30 s. Without the audio
  permission the list is empty, although the database keeps its rows.

### 1.5 Processes

- The library database, the sync and the DataStore files check, when they are first opened in a process, that it is
  the main process, and refuse to start anywhere else (playback.md §1.5).

### 1.6 Generated library

- `scripts/generate_library.py` creates a library of 20 000 short tagged files for measurements and for checks by
  hand. It is deterministic: the same arguments give the same files.
- Every file has its own audio (its own tones and noise), so that later steps can tell files apart by content. Most
  files last 31 s, longer than any short-file limit the settings may choose; 100 last 3 s. Bitrates are low (mono,
  8 kHz), so the library takes well under 1 GB.
- Formats: mostly MP3; about 200 MP3 files with variable bitrate and no frame-count header; about 200 each of FLAC,
  Ogg Vorbis and M4A (AAC); 100 Opus.
- Contents: about 400 artists with five albums of about ten tracks; Cyrillic artists, albums, titles and file names
  (with "ё"); Latin names with diacritics; names with punctuation and leading articles; sort tags on some artists and
  albums; multi-disc albums in `CD1` and `CD2` folders; compilations with an album artist and different track artists;
  titles shared by many artists; very long titles; files without any tags; files outside album folders.
- The files go to `Music/PiPlayerTest20k/` on the device as one archive that the device unpacks, and the media index
  then scans that folder. The library is kept on the owner's phone for the length of M2a and removed at its end.

### 1.7 Checks

- On the generated library, with an empty library database:
    - from the grant of the permission, which starts the first sync, to the first page of Songs: at most 3 s on the
      owner's phone and 5 s on the API 30 emulator in every pass. Since the first sync was sped up in M2b, the median
      of three warm quiet passes on the API 30 emulator is at most 4 s, which leaves a fifth of the limit for a slow
      pass; the release check of each step measures it;
    - the whole first sync: at most 10 s on both;
    - a later start with the library already synced: the first page within 1 s, without waiting for the start sync
      (the database shows that an earlier process synced it).
  Newer emulator images (API 36 and 37) take longer than the 1 s limit to show any screen at all, so there the times
  are recorded, not checked.
- Search on the real schema (TI §10.1): every query of the M0 spike's search-as-you-type set returns its first page of
  50 in title order within 50 ms (95th percentile), on both devices.
- The scroll of 20 000 songs is measured in step 2, on a release build with R8: debug builds of Compose are not
  representative.

## 2. Release build with R8 and smooth scrolling (M2a step 2)

### 2.1 Release build

- The release build runs R8: code is shrunk, optimized and obfuscated, and unused resources are removed. Classes that
  native code finds by name through JNI (the TagLib reader and its sink, the Chromaprint session, the resampler) keep
  their names and native methods through the native library's consumer rules.
- The release build stays unsigned until M5. A `benchmark` build type is the release build signed with the debug key
  and profileable from the shell, so that it can be installed and measured; it is never published. It is a package of
  its own (`io.github.lorddetson.piplayer.benchmark`): a connected run uninstalls the app it tested, with its data,
  and must leave the debug build alone.
- CI builds the release APK, so an error R8 reports while building (a missing class, an unresolved reference) shows
  up on every push. A missing keep rule for a class reached by name only fails when the app runs, which the smoke
  checks of §2.2 cover on a device.

### 2.2 Checks on the release build

- A Macrobenchmark module runs against the `benchmark` build:
    - smoke checks: the app starts, the Songs screen lists the library, a tap plays the song, and the mini player and
      Now Playing show the tapped song's title;
    - the scroll of Songs over the generated library (§1.6) with flings down and up, measured frame by frame.
- Smooth means that at most 5 % of the frames miss their display refresh during the flings, as the system counts
  janky frames (`dumpsys gfxinfo`: on Android 12 and later frames that missed their refresh, on Android 11 frames longer
  than one refresh period), on the owner's phone. Emulators draw through the host's graphics and miss most refreshes
  whatever the app does (50 to 77 % on the API 30 emulator; 71 % even with every method compiled ahead of time), so
  the scroll check runs on devices only, with the generated library on them.
- Measured on 01.11.2026 with R8: 0.04 to 0.17 % janky frames in four runs on the owner's phone (for example 7 of
  18 095); on the API 30 emulator 76.6 % without R8, 50.3 % and 58.7 % with it.
- A Baseline Profile is added only if the scroll fails this limit or the start fails the limits of §1.7. With R8 the
  scroll is well within its limit on the phone, so there is none yet; the start limits were measured on debug builds,
  which are slower than the release build, and are not measured on the release build in this step.

## 3. User data, settings, library folders and hidden files (M2a step 3)

### 3.1 User database

- `user.db` holds what the user decided; it is never rebuilt from files (TI §10.2). It lives in the app's default
  database directory, is opened with Room 3 on the bundled SQLite, and only in the main process (§1.5).
- Its schema is exported from version 1 and committed (`app/schemas/`); every later version comes with a migration and
  a test that runs it, and there is no destructive fallback. CI fails when a build changes a committed schema, so that
  a changed schema cannot keep its old version.
- Version 1 holds:
    - `library_folder_rule(volume_name, relative_path, mode)`: a folder the user included or excluded (§3.4);
    - `user_meta(id, change_counter)`: one row whose counter goes up in the same transaction as every write of user
      data, so that the library database can tell whether it still mirrors it (TI §10.3).
- Version 2 adds the track identities (§8.1), version 3 the references of own covers (§13.2), version 4 favorites,
  favorite albums, their album members and play statistics (§15.1), version 5 playlists (§16.1), version 6 the
  decisions of identification (TI §10.2) and the listening outcomes (§15.7).
- Since version 4 `user_meta` also has `rules_counter`, which goes up only with the folder rules: the sync applies the
  rules again when it changes (§3.4), so that a favorite or a play does not make the sync walk the rules and read the
  lists again. `change_counter` goes up with every write the library database mirrors (folder rules, favorites,
  favorite albums, plays, and from M3 decisions) and is what the mirror of §15.4 follows; the migration to version 4
  copies it into `rules_counter`, so that the rules already mirrored are not applied again.
- The library database keeps the values it last mirrored in `library_meta` (TI §10.1, §10.3):
  `mirrored_rules_counter`, the `rules_counter` the sync last applied the folder rules at (§3.4), and from library
  database version 13 (M3) `mirrored_change_counter`, the `change_counter` at which the decided values were last
  mirrored. Before version 13 the first was called `mirrored_user_counter`, although it held the rules counter.

### 3.2 Settings files

- Settings live in DataStore in the main process, in two files (TI §10):
    - `settings`, backed up: the theme, the hidden-file choices (§3.5), the sleep timer's last choice and, from M2b,
      the legacy encoding (`legacy_encoding`, §5.7) and, from M3, the identification and privacy settings
      (`online_lookups_enabled`, `disclosure_version`, `protected_fields`, TI §10);
    - `device_state`, not backed up: "stop after current track" (playback.md §6.4), whether the audio permission was
      denied before (playback.md §2.2) and, from M2b, the legacy encoding the library was last decoded with (§5.7).
- The three SharedPreferences files of M1 (`player`, `playback_controls`, `songs`) move into them under the same keys
  the first time each file is read, and are deleted afterwards.

### 3.3 Backup

- Both rule files (`fullBackupContent` for Android 11, `dataExtractionRules` for cloud backup and device transfer on
  Android 12 and later) include `user.db` with its WAL file, the `settings` file and the app language choice on
  Android 11 and 12. Android 13 and later retain the choice through the system's per-app language settings. Everything else
  stays out: the library database, `device_state`, the saved queue, crash reports, the copies of own covers (§13.2) and
  caches (TI §10.3).

### 3.4 Library folders

- A folder rule includes or excludes a folder of a volume with all its subfolders. The deepest rule above a file
  decides; a file under no rule is included. "Only these folders" is an excluded volume root with included folders
  inside it.
- Paths are compared as the media index gives them (`relative_path`, ending with `/`), ignoring case; the index gives
  `/` for a volume's root, which the library keeps as the empty path. A rule for a volume that is not attached, or for
  a folder that holds no audio now, is kept and shown as such.
- An explicitly included folder shows everything in it, also the kinds and short files §3.5 hides elsewhere: a user
  who includes `Recordings/Lectures/` wants to see the lectures.
- The library database mirrors the rules: every file carries the rule of its folder (none, include or exclude), set
  by each sync, so that lists filter without reading the user database. The library database keeps the user
  database's rules counter it last mirrored (§3.1, TI §10.3); a sync that finds another counter applies the rules to every
  file again. A write of the rules asks for a sync at once.

### 3.5 Hidden files

- The lists show every audio file of the index except the hidden ones, so podcasts and audiobooks are listed too.
- Hidden by default, each with its own setting:
    - system sounds: ringtones, notification sounds and alarms;
    - recordings: what the index flags as a recording; on Android 11, which has no such flag, a file under a folder
      named `Recordings` (any level, ignoring case);
    - short files: shorter than a chosen length (off, 5, 10, 15, 30 or 60 s; 10 s by default), by the length the
      index gives until the tag pass measures it. A file whose length is unknown is never short. The index estimates a
      VBR MP3 file without a frame-count header from its first frame and can make it look short (in the generated
      library 81 such files of 31 s were estimated at 8 to 9 s); M2a step 7 measures the exact length.
- A change of a hidden-file setting or of a folder rule reloads the lists at once, and a list kept for the playback
  service is not handed out after such a change, as after a sync (§1.4).
- Since M3 a decision does the same (TI §7.1 "Merged values everywhere"): after Apply, Undo, an edit or a revert, the run
  of the decision mirror that changed decided values reloads the lists at once, without waiting for a sync: the Songs
  tab, the songs of album, artist, genre and folder pages, the tabs of albums, artists, genres and folders with their
  pages' headers, the smart lists (§17.4) and playlist pages (§16.3). They show the decided title, artist and album, in
  the order and under the scroll thumb's letters those values give. A list kept for the playback service is not handed
  out after such a run either, so the service reads it again at its next request. Decision: a run that changed nothing
  (the same values again, a run at start-up with nothing new) raises no version and reloads nothing, since a read of
  20 000 songs is not free. A reload follows the rules of every read: of two reads the one that started later is kept
  (§6.4), and while the tag pass runs a song list keeps its order and changes the values in place (§5.4).
- Decision: while the tag pass runs, a run of the decision mirror made only for the files its batches read (a copy of an
  identified file appears, or a rebuilt library is read again with many decisions) reloads none of these lists, so
  nothing is grouped again under the user's finger and the pass does not compete with a read of 20 000 songs for each
  batch. Its values count as a change of rows by the pass: the song lists take them at the sort after the pass (§5.4),
  the tabs and their pages' headers at the first return after it (§6.5), as they take the batches' own values. A list
  kept for the playback service is still handed out after such a run, as after a batch. Smart lists and playlist pages,
  which read after every batch anyway, read again at once. A decision of the user during the pass (Apply, Undo, an edit,
  a revert), and a run of the mirror that also took anything else, reloads at once: the song lists keep their order and
  change the values in place (§5.4), and the tabs group again, since the user made the change.

### 3.6 Settings screen and theme

- A Settings screen, opened from the Songs screen's top bar, has two sections in M2a: Library (the hidden-file
  settings and Library folders; from M2b also the legacy tag encoding, §5.7) and Appearance (the theme). Other
  sections arrive with their milestones.
- App language offers System, English and Russian. Both translations ship with the app and can be selected offline.
  Language changes preserve the selected theme and its layouts.
- Appearance offers System (the default), Light, Dark, AMOLED, Cool graphite, Warm light, Cover Focus and Control Deck.
  System, Light and Dark use dynamic color where available. The fixed palettes show color previews. The choice is
  read before the activity draws anything and becomes the night mode of its configuration, so its window background and
  the system bars follow it from the first frame on. Android 12 and later also keep it as the app's night mode, which
  themes the splash screen; on Android 11 the starting window the system shows before the app runs follows the system.
  A new choice that changes what the screen shows creates it again, keeping its state.
- Now Playing has Standard, Minimal and Expanded layouts. Each built-in theme defines a default presentation and
  layouts for the library, Now Playing, mini player and bottom navigation. Changes are saved for the active theme.
  Minimal can reveal its secondary controls on the same screen. Expanded puts compact artwork beside the track
  information and fits more controls in the available height. See [Interface customization](interface-customization.md).
- Library folders shows each attached volume as a tree of the folders that hold audio, with each folder included,
  excluded or following its parent; rules that match none of those folders (their volume is not attached, or their
  folder holds no audio now) are listed below with a way to remove them. Until the library knows its folders (before
  a sync has succeeded, or without access to the audio files) no rule is listed so.
- A failed write of a setting or a rule, as on a full disk, is logged and changes nothing; it never ends the app.

## 4. The tag reader process `:tagger` (M2a step 4)

PiPlayer reads tags with TagLib, native code that a malformed file can crash or hang. It runs in a process of its own,
`:tagger`, so that such a file cannot stop playback or the screens (TI §7.2 step 11). This step builds the process,
the way the main process calls it and the count of failed reads; the tag pass of step 5 is its first real user.

### 4.1 The process

- `TaggerService`, declared with `android:process=":tagger"` and not exported, is a bound service with an AIDL
  interface. It refuses to start in any other process, and it opens no database and no DataStore file.
- The main process opens each file itself and hands the service a read-only `ParcelFileDescriptor`, one file per
  call, with the file's display name (TagLib picks the format by its extension). `:tagger` never resolves a URI. A
  descriptor that is not a regular file (some document providers hand out a pipe) is copied into the cache by the main
  process first, as in M0.
- `TagReader` (nativelib) refuses to read in any process whose name does not end in `:tagger`; nativelib's own
  instrumented tests read with a switch that only they can reach.
- The service closes the descriptor it was given after each call.

### 4.2 What a read returns

- TagLib's property map (keys with their lists of values), the audio properties (length, bitrate, sample rate,
  channels) and, for each embedded picture, its type, MIME type, description and size in bytes. Picture bytes never
  cross the process boundary; the files of covers arrive with step 13.
- For the tag pass, the text of ID3v1, encoding-0 ID3v2 frames and RIFF INFO with each byte at or above 0x80 marked as
  a private-use character, so that the main process decides on the encoding (TI §3.6). Any other reader gets TagLib's
  own strings; a write never sees marks.
- The tags of one format fill in what another lacks: ID3v2 first, then APE, then ID3v1.
- The audio's coding (`mp3`, `aac`, `alac`, `flac`, `vorbis`, `opus`, `pcm` and so on) and, for lossless codings, its bit
  depth.
- The name of the container that holds the audio: `mpeg`, `adts`, `flac`, `mp4`, `ogg-vorbis`, `ogg-opus`, `ogg-flac`,
  `ogg-speex`, `wav`, `aiff`, `asf`, `ape`, `wavpack`, `mpc`, `tta`, `dsf`, `dsdiff`, `shorten` or `matroska`; none for
  tracker modules. TagLib opens an AAC stream without a container as an MPEG file, so `adts` comes from its audio
  properties.
- A read that TagLib cannot do returns the reason, as in M0: invalid descriptor, not a regular file, unknown format,
  read error, native error.
- The reply travels as UTF-8 JSON. It crosses inline when it is at most 120 KiB and no single string in it (a key, a
  value, a picture's MIME type, type or description) is longer than 16 KiB in UTF-8, so that each binder reply stays
  under 128 KB (the binder buffer of about 1 MB is shared by every transaction of the process). Otherwise `:tagger`
  writes the JSON to a file under the app's cache directory (`tagger/`) and only the file's path crosses; the main
  process reads the file, deletes it, and accepts only paths inside that directory. Files left there by a process that
  died are deleted when the main process next connects.

### 4.3 Calls from the main process

- One `TaggerClient` per main process makes one call at a time. It binds the service on its first call, asks it for
  its process ID, and unbinds after 30 s without calls, so that `:tagger` does not hold memory while nothing is read.
  When the service has died (a crash, a kill, or Android giving up on a process that crashed twice within a minute),
  the next call binds it again.
- Every call names the file it reads, for the count of failed reads (§4.4): a file of the library by its row ID, any
  other file (picked in the debug screen, opened from another app) by its URI, size and modification time, which the
  main process takes from the open descriptor (`fstat`).
- Before each call the count of the file is raised by one and committed. When the reply arrives, the count goes back
  to 0 (also for a reply that says TagLib could not read the file: the native code returned).
- A call that has not returned after 30 s kills `:tagger` (`Process.killProcess` with the ID it gave) and counts as a
  crash: the count stays raised. A call during which `:tagger` dies counts the same way.
- A file whose count has reached 2 is unsafe: further calls for it return "unsafe" at once, without reaching
  `:tagger`. The tag pass skips unsafe files (step 5).
- A caller that gives up during a call (its coroutine is cancelled) kills `:tagger` too, so that no native call
  outlives its caller and `:tagger` never runs two calls at once; that read proved nothing, so its count goes back to
  what it was.
- What a call returns: the reply, "crashed", "timed out" or "unsafe".

### 4.4 Where the count lives

- Library files: `audio_file.unsafe_count` in `library.db` (TI §10.1). The sync keeps it when it stores a file again
  with the same size and modification time (also when an index rebuild gives the file a new index ID), and sets it to
  0 when either changed: a changed file gets new chances. A removed file takes its count with it.
- Other files: the table `outside_file(uri, size, mtime, unsafe_count)` in `library.db`, one row per file that has a
  count above 0. A size or modification time other than the stored one counts as a new file, with a count of 0; a
  reply deletes the row.
- `library.db` is rebuildable: a rebuild forgets the counts, which costs at most two more failed reads per unsafe file.
- Decision: the main process reads and writes the counts through the library's lock, as the lists read it, so that a
  rebuild, which closes the database once the reads under way have ended, never closes it under a count. A read of an
  outside file (track details, §18.5) is not stopped by a rebuild as the tag pass is: its count waits for the rebuild
  and lands in the new database.
- The library database moves to schema version 3 (step 3 took version 2; no migration, as in §1.1: the next sync
  fills it again).

### 4.5 Crashes and the debug hooks

- A native crash in `:tagger` makes a crash report like any other (playback.md §7), with the process name
  `io.github.lorddetson.piplayer:tagger`.
- Debug builds of the native library have two test hooks, compiled only when CMake builds the `Debug` configuration:
  a file that starts with the bytes `PIPLAYER-TEST-ABORT` makes the reader call `abort()`, and one that starts with
  `PIPLAYER-TEST-HANG` makes it sleep until it is killed. Release libraries contain neither (checked by hand: the
  marker strings are absent from the release `libpiplayer_jni.so`).
- The debug screen "Identify a file" reads tags through `:tagger`; a crash, a timeout or an unsafe file shows as the
  failed tag stage, and the other stages still run.

### 4.6 Checks

JVM tests:

- the reply encoding: inline up to 120 KiB, a file above it, a file for any string over 16 KiB (measured in UTF-8),
  the round trip of every field;
- the call guard on a fake connection and fake counts: the count is raised and committed before the call, back to 0
  after a reply (also a TagLib failure), kept after a crash, kept after a timeout, which kills the process; the second
  failure makes the file unsafe and no further call reaches the connection; calls run one at a time; a cancelled call
  kills the process and leaves the count as it was; the timeout is 30 s by default.

Instrumented tests on the API 30, 36 and 37 emulators:

- tags of the M0 fixtures read through `:tagger` equal TagLib's own reading, with picture sizes and no picture bytes;
  a reply with a value over 16 KiB and one over 120 KiB in total arrive through a file, which is then gone, and the
  largest inline reply parcels to less than 128 KB;
- `TagReader` refuses to read in the main process; the service runs in `:tagger` and is not exported;
- a hanging file is killed after the timeout and counted; a second hang makes it unsafe and the third call does not
  reach `:tagger`; a good file read after the kill works (the service is bound again); one test waits the real 30 s;
- a song keeps playing while `:tagger` is killed during a read;
- the counts in `library.db`: committed before the call (visible from another connection while the call hangs),
  kept by a sync for an unchanged file and across an index rebuild, reset for a changed file; the outside table keyed
  by URI, size and modification time.

Crash tests, opt-in with `-e crashTests true` like the crash reports' end-to-end tests (Android counts repeated
crashes against the app): a file that aborts the reader is counted as a crash, a second abort makes it unsafe, a song
keeps playing meanwhile, and the crash leaves a native crash report of `:tagger`.

## 5. The tag pass (M2a step 5)

### 5.1 What it reads

- Each file of the library that no reader version has settled yet or only an older one has, except those in excluded
  folders and those marked unsafe. Hidden kinds and short files are read too, for their tags.
- A run takes its list when it starts, visible songs in list order first, then the kinds lists hide, so that the first
  screens get better first. A file that arrives later waits for the next run.

### 5.2 What it stores

- Results go into the database in batches of up to 200 files, 1 MiB of raw tags or one second, whichever comes first,
  one transaction each, while no sync runs. Everything is written where it is: a run stopped at any point loses at most
  one batch, and the next run goes on, reading nothing that was committed.
- A file the sync replaced while it was being read keeps nothing of that read, by its size and modification time. A file
  renamed meanwhile keeps the read and shows its new name where the name counts.
- A read file has `tag_pass_at`, its technical columns and a `track` row with its typed values and raw tags. Values over
  16 KiB, such as lyrics, stay out of the raw tags. Albums, artists and genres are filled from the track; those left
  without tracks go when the run ends. A file moved to another folder is read again, because its album depends on the
  folder.
- An album is one by its release ID, or else by its normalized title and album artist within a folder, plus the
  compilation flag. A last folder named like a disc (`CD1`, `Disc 2`, `Диск 1`) does not count.

### 5.3 What can go wrong

| Case | Stored | Lists show | Tried again |
|---|---|---|---|
| Read | `tag_pass_at`, reader version | Tags, then the file name | When the file or the reader version changes |
| TagLib does not know the format, or fails on it | `tag_failure` `unsupported` or `read`, reader version | Index values | When the file or the reader version changes |
| The file cannot be opened, or the device fails during the read (a full disk) | `tag_failure` `open` | Index values | In a later process |
| `:tagger` cannot be reached | Nothing, it says nothing about the file | Index values | The run waits a minute and tries the same file again |
| `:tagger` crashes or hangs | `tag_failure` `crash`, the count of §4.4 | Index values | In a later process, until the count marks it unsafe; the run waits a minute first, because Android gives up on a process that crashes twice a minute |

### 5.4 Lists during and after a pass

- A batch changes rows in place: title, artist, album and length change where they are, the order and the membership do
  not, so that nothing moves under the user's finger. The screen and the playback service share one list, so a tap plays
  what is visible.
- While the pass runs, a sync that adds or removes files keeps the order: rows stay where they are, removed ones go, and
  a new one goes after the kept row before it in title order.
- The list is sorted anew at a new entry to the screen or a start of the process, and once more at the first return from
  the background after a pass that changed rows ended, on the same song; if another pass is running by then, that sort
  waits for its end. Other returns read nothing unless the library changed. A row whose new length crosses the short-file
  limit stays until the next read of the list.
- A line over the top of the list shows the progress of a run of at least 50 files, without moving any row.

### 5.5 When it runs

- In the main process, one run at a time, on a thread of background priority: a few seconds after the process starts,
  after a sync that changed the library or its folder rules, and when asked (§5.6). It needs a library that knows its files.
- It reads while the app shows or music plays, also with the screen off and no charger; otherwise Android soon freezes the
  process, and a read frozen in the middle could count as a hang. So a library opened rarely and never played may stay unread
  for long; lists show the index's values meanwhile.
- A run waits between files when that no longer holds, and for a minute after an underrun of the audio or after a device
  has been hot (thermal status moderate or above). Nothing is cancelled for that, because cancelling a read kills `:tagger`.
- The pass takes no wake lock of its own and no WorkManager: quotas apply to that even during playback. The reads run at
  background priority too, which the binder call carries over to `:tagger`.
- Checks: a pass over the 20 000 generated files on the phone, with the FLAC album on repeat, the screen off and no
  charger: no underrun, no stall, no new audio output, and the worst lateness of the playback thread's looper compared
  with a minute of playback without the pass (`TagPassScreenOffTest`).

### 5.6 What the settings offer

- **Refresh the library**: a sync now, and a run of the pass after it, for what the sync found. Nothing else: a sync also
  runs by itself when the index reports a change (§1.3), so this is for when something seems to be missing.
- **Read all tags again**: every file is read again, those that failed before too. `tag_pass_at` stays set, so lists keep
  showing what they show until the new values land.
- **Rebuild the library**, which keeps the user data, came with step 8, because it relies on re-attachment (§8.5).

### 5.7 The legacy encoding (M2b)

- **Legacy tag encoding**, in the Library section of the settings, chooses how text in legacy fields is decoded
  (TI §3.6): Automatic, the default, or one code page. The row shows the choice; a dialog lists Automatic first and
  then the code pages the device supports, each as its script with the code page's name ("Cyrillic (KOI8-R)"), with
  a line that says which tags it is for. A choice applies when it is tapped; there is nothing to confirm, because
  choosing Automatic again undoes it.
- The choice is stored in the `settings` file under `legacy_encoding` as the code page's name in lower case; no value
  means Automatic. It goes into backups with the other settings.
- Reads after a change decode with the new setting at once. Files read before it are decoded again by the tag pass's
  thread, as part of a run: a change asks for a run, and a run that is already reading does it before its next file,
  so a choice made during the first pass of a large library shows at once and not only after the pass.
- Decoding again reads no file. It takes the files whose `tag_encoding` is set, which are exactly those whose legacy
  fields hold bytes above ASCII, decodes their stored raw tags with the new setting, and leaves a file as it is when its
  code page stays the same (files whose legacy fields are valid UTF-8, for example, or every file when the choice
  equals what the automatic mode found). Files without legacy text are never touched. Values over 16 KiB, which the raw
  tags leave out, are not decoded again; none of them is a value the lists use. They also take no part in the automatic
  mode's detection when decoding again, while a read's detection sees them, so Automatic after a manual choice may give
  a file whose long legacy value (Latin-1 lyrics, say) swayed the first read another code page; "Read all tags again"
  reads such files as the first read did. Keeping a per-file mark for this case is not worth it in M2b.
- Stored raw tags that do not decode (a damaged row) leave that file as it is, logged, and the rest goes on; nothing
  would decode them differently later, so they do not keep the change open. Any other failure of a decoding again
  leaves the run's reads going: the change stays unmarked, and the next run tries it again from where it stopped.
- `device_state` keeps the choice the stored files were last decoded with (`legacy_encoding_decoded`, no value for
  Automatic), written when a decoding again has finished. Every run compares it with the setting before it reads, so
  a change that no run could finish before the process ended is still applied, and a decoding stopped half-way goes on
  where it stopped, because the files it finished already carry the new code page. It describes the library database,
  so it is not backed up either; every library of M2a was decoded automatically, so an update to M2b starts with no
  work.
- It stores in batches like the pass (§5.2): up to 200 files a transaction, while no sync runs, asking the pass's gate
  (§5.5) before each batch as a read asks it before each file, so a hot device, an underrun or an app hidden while
  nothing plays holds it too. Each file gets its track, artists, genres and album built again as a read builds them,
  and the new `tag_encoding`. A file whose album title or album artist changes moves to another album key, as after a
  tag edit by another app.
- Lists and system surfaces get the new values as after a batch of the pass (§5.4): rows change in place, the session's
  items and the controller tree follow, albums, artists and genres group again after the run, and the list is sorted
  anew at the next point §5.4 names.
- The automatic mode's language condition is read at each decoding; a change of the device's or the app's languages
  alone does not decode the library again in M2b ("Read all tags again" does).
- Checks: the decoding again of only the affected files without a read, a wrong choice and its undoing, albums,
  artists and genres that follow the new text, a choice made while a run reads, a change no run applied before the
  process ended and a decoding stopped half-way, the gate asked before each batch, a damaged row and a failed decoding
  that leaves the reads going, the lists' batches through the runner, a choice in the settings that reaches the open
  library's pass at once; the fixtures of TI §11.2
  through the real reader; the setting and the remembered choice in their files; the setting's dialog with its labels
  and actions.

## 6. Library tabs and pages (M2a step 6)

### 6.1 Screens

- The library screen has a top bar with the app's name and actions for search, sort and the settings, then the tabs
  Songs, Albums, Artists and Folders (since M2b Songs, Albums, Artists, Playlists, Genres and Folders, §19.2), and the
  mini player at the bottom. Without the audio permission every tab and page
  shows the permission card of playback.md §2.2; access granted from any of them starts the library.
- Since M4a (PIM-18) a bottom bar with the places Library, Search and Fix runs under the top level, with the mini
  player above it. Library is the tabs and pages above; Search is the song search of §6.3 as a screen of its own,
  bound to the same song list and menu as the Songs tab, which shows the whole list until the user types and then the
  matching songs; Fix is the batch queue of track-identification.md §8. An item of the bottom bar makes its place the
  base of the back stack, popping the pages pushed over it, and takes back to the place's root when it is tapped
  again. The bar disappears under the pushed pages, Now Playing and onboarding; there the mini player keeps its place
  at the bottom edge of the window.
- A tap on an album, an artist or a folder opens its page, which comes in from the side and has its own top bar with
  back, search and sort, and the mini player.
    - **Album page:** the album's title, its artist and year, then its songs. When its songs carry more than one disc
      number, each disc starts with a header.
    - **Artist page:** the artist's albums, then all of the artist's songs, in one scroll.
    - **Folder page:** a button that plays the folder with all its subfolders (when it holds any song), the subfolders,
      then the folder's own songs.
    - A page whose search finds nothing says so under its header. Another order or search starts the list at the top.
- The Folders tab is the page of the top level: with one volume, the folders at its root and the songs right in it;
  with more, one entry per volume (the primary one named "Internal storage").
- A tap on a song plays the list it was tapped in, from that song, in the order and with the search shown (§6.4).
- The playing song is marked in every list. On Now Playing the artist and the album open their pages, as found at the
  tap. Each song row
  has a menu with "Play next" and "Add to queue" (playback.md §9.1), "Go to album", "Go to artist" (one entry per
  artist) and "Go to folder"; album, artist and folder rows and the top bars of their pages have "Play next" and "Add
  to queue". Since M2b the song menu is the track menu of playback.md §9.1, with "Details" last (§18), and a long press
  on a song row starts selecting songs (§20).
- The debug entry moves from the list into the top bar.

#### Library tab customization

The library changes are tracked by PIM-93 (tab order and visibility), PIM-94 (custom sources and rules),
PIM-95 (queue actions) and PIM-96 (folder views).

- Long press a tab to open its menu in the library. Move it to another visible position, hide it, or add a
  previously hidden tab. Apply each change as it is chosen. A short tap still selects the tab. Moving or
  restoring a tab keeps the current selection, and hiding the active tab selects the first visible tab.
- Search, Sort and Settings in the library bar have the same long-press actions. The recovery action beside
  the tabs is available while any button is hidden, including when all three buttons are hidden. A short tap
  still opens the usual action. Keep the close-search action available during a search.
- Save the order and visibility of both rows for the active theme. Themes without a saved panel start from
  the existing library tab preferences and stock buttons. Switching to a saved theme restores its own panel.
- In the library tab editor, drag a handle to reorder tabs. Each tab offers accessible move actions. Hide or restore
  built-in tabs and edit or remove custom tabs. Keep at least one tab visible. A hidden or removed active tab moves
  selection to the first visible tab. Persist order and visibility with stable tab identifiers.
- A custom tab has a name and a source. Pick a playlist, a folder or a built-in collection such as Favorites, or create
  a set of rules over track tags. Rules initially cover title, artist, album, genre, composer and year. Match all or
  any rules, and use exact or contains for text and a numeric range for year. Match the displayed metadata so local
  tag edits and identification decisions are reflected. A source whose playlist or folder goes away has an empty state
  and can be edited to select a new source.
- Folders offers level navigation and a tree with expandable rows. Identify a directory by volume and path so folders
  with the same name can expand independently. A node exposes its expanded or collapsed state and an accessible toggle.
  Preserve the selected view mode and expansion through recomposition and configuration changes.
- Song selection follows the open list. Use Add to queue to extend the current up-next run while keeping playback
  on the same song at the same position. Use Replace queue to play the first selected song in a new queue. Both
  actions use the current list order. Changing tabs or opening a different folder starts with that list's own selection
  state.

Test reorder and accessible moves, hide and restore, fallback for an invalid saved tab, custom source and tag rule
changes, folder expansion across volumes, and queue changes using a subset in non-default order. Verify a saved tab
layout after recreating the activity and confirm that a large folder tree scrolls within the library benchmarks.

### 6.2 Grouping

- `track_display` also holds what groups and sorts a file: the album key, the album artist, the compilation flag, the
  year, the disc and track numbers, and the sort keys of the artist, the album and the file name (since step 11 the
  collator's keys of §11.1, with the album artist's and the title's). One resolver derives
  them with the other display values (§1.2), from the tags once the tag pass has read the file, and from the index's
  values until then, so that the first launch groups at once and is not slowed down.
    - The album key is the one the tag pass gives (§5.2): the release ID, or else the normalized album and album artist
      within a folder, a last folder named like a disc not counting, plus the compilation flag. A file without an album
      belongs to none.
    - Decided values and the album key (M3, decided in step 16). The key comes from the file's own values (its tags once
      read, the index's until then), never from the values of an identification (TI §7.1), so that identifying one
      track of a tagged album does not split it: the album keeps its key, its favorite and its own cover (§15.3), and the track keeps its
      own cover and favorite. The files that share a key from their own values are the album's group. A decided release
      MBID changes the key only when every file of the group ends up with the same release MBID, decided or from its
      tags (a decided empty value hides the tags' one); then each of them takes that release's key (`mbid:` and the
      MBID in its usual form, lower case with hyphens, as taggers write it), as if their tags carried it, and joins an
      album whose tags give that key. Otherwise the
      track stays in its group, and the release MBID is only shown (track details, the badge). A user edit (level 1) of
      the album, the album artist or the compilation flag counts as the file's own value, as an edit of its tags would
      (decided in the review of step 16): the user merges or splits albums by editing them, as before M3. A file without
      an album of its own takes its key from its decided values: the decided release MBID when there is one, otherwise the
      decided album and album artist within its folder, as above.
    - The display writer settles the groups in the transaction of every write of display rows. A write of every file
      settles them all from what it resolved. A smaller write, while some file of the library has a decided release
      MBID, settles the groups of the files it wrote with their other files and changes the key of each file whose key
      differs. Only a group that can move is read (decided in step 16c, since reading every group of a start-up mirror
      run read the whole library): for a key of an album and folder, the write first looks for one file it did not
      write whose row holds the key and that has neither a decided album nor a decided release MBID other than an
      empty one. Such a file is of the group by its own values (a file whose key comes from its decided values has a
      decided album) and ends up with no release, so the group keeps its own key; the files of a group all hold one
      key, and that file's row holds the own one, so nothing of the group is read or changed. The other groups are
      read: for a key of an album and folder, the files whose rows hold it as their own, or when none does (the
      group holds a release's key, or the write holds all of it) the files of the album folder and the folders one
      below it (more than 16 such groups read, in one statement, only the files with a decided release in those folders,
      since only they can hold a release's key that is not their own, so the cost follows the write and not the
      library); for a key of a release MBID from the tags, the files whose tags carry
      it. A file without an album of its own belongs to no group. The write reads the keys its rows held before it
      replaces them, so a group that a written file leaves (its tags now name another album) is settled in the same
      write. A group that the sync deletes a file of keeps its keys until the next write of one of its files.
    - The index gives the track number with the disc in its thousands (`2005` is disc 2, track 5); the resolver splits it.
      The year is the first four digits of the date, or else of the original date; from the index, its year.
- `display_artist` lists each artist of a file in order: all the artists of its tags once read, otherwise the displayed
  artist. An artist is one by its normalized name, which is also the key its page is found by: the key stays the same
  when the tag pass reads the file, and two artists of one name are one. Album artists and composers are not listed.
- An album shows its album artist; without one, its artist when all its songs share it (by its key, so "Queen" and
  "QUEEN" are one), otherwise "Various artists"; with no artist on any song, "Unknown artist". A compilation without an
  album artist shows "Various artists" too.
- The resolver normalizes each text once: the title and file name once per file, and the album, artists, album artist,
  composers and genres, which repeat over an album's tracks and over one track's fields, once per batch of files. With
  every text normalized again, the grouping values made a first sync of the generated library about 1.5 s slower.
- Hidden files (§3.5) count nowhere: an album, artist or folder whose songs are all hidden is not listed.
- An album's year is the earliest year of its songs. Albums sort by artist with the key of their album artist, or else
  the lowest artist key of their songs.

### 6.3 Sorting and search

| List | Sort fields | Default |
|---|---|---|
| Songs | title, artist, album, length | title |
| Albums | title, artist, year | title |
| Artists | name, number of songs (most first) | name |
| Album page | disc and track | disc and track |
| Artist page songs | album by year, title | album by year |
| Folders tab and folder pages | songs by file name or title; subfolders always by name | file name |
| Genres (M2b, §19.2) | name, number of songs (most first) | name |
| Genre page (M2b, §19.3) | artist, title, album, length | artist |

- Every list also has "Reverse order", which reverses the whole list (on a folder page, its subfolders too). Ties go by
  title, then by the index's ID, so that the order is total and the reverse exact; disc and track go by the file name
  before the title. A missing value (no length, no year, no track number) sorts last. Albums and artists tie by their
  keys.
- The choice is kept per kind of list, not per album or folder, in the settings file that is backed up (§3.2).
- Sorting compares sort keys, which come from one function. Step 6 made them the names normalized as for search (TI
  §4.1); step 11 made them locale-aware ICU keys that honour sort tags, without changing the queries (§11.1).
- The search action opens a field over the current tab or page that filters it as the user types (the list is read
  once typing pauses for a quarter of a second): songs by their search
  text (§1.2), albums by their title and artist, artists by their name, folders by their name (then any folder of the
  library that matches, with its path). The words of the query must all occur, as in §1.2. A search does not change the
  sort.
- On an artist page the artist's albums are sorted by year, then title; they are every album with a visible song of
  theirs. Its songs "by album by year" keep each album together: albums by the earliest year of the artist's songs on
  them, each by disc and track, and songs without an album last, by their own year.
- "Play all, with subfolders" plays the folder's tree with the page's sort and search, from its first song.

### 6.4 Queue requests

- A tap sends a compact request of version 2 (playback.md §2.3) that names the list, its key, the sort, the reverse
  and the search: `q2/<list>?key=<key>&sort=<field>&rev=<0|1>&q=<query>&start=<ID>&index=<row>`, the key and the query
  percent-encoded, the start the song's file ID (§8.4). The lists are `songs` (no key), `album` (its album key), `artist` (its artist key), `folder` (the
  volume, `/` and the relative path), `tree` (a folder with all its subfolders) and, since M2b, `playlist` (its
  playlist ID, with the sort `position`, §16.4), the smart lists `favorites`, `added`, `recent`, `most` (no key) and
  `missing` (the chosen reasons, §17.3), and `genre` (its genre key, `!none` for the songs without one, §19.4).
- `tree` plays the folder's own songs first, in the folder page's sort, then each subfolder in name order, in turn with
  its own songs first. "Reverse order" reverses the whole list.
- The service expands a request from the list the screen shows when it holds the start song, otherwise by reading the
  list again. The screens and the service share one kept list per request without its start, so that a tap plays
  exactly what is visible: each screen holds the list it shows and the service the list it plays, and besides those the
  last six lists read are kept. Of two reads of one list, the one that started later is kept, also when an older one
  ends after it, so the service never gets a list older than the screen's. The exception is a fresh read (the sort after
  a pass, or a new list), which ends the order that a newer read may have been merged against and so replaces that one
  too, also when it started earlier; if a sync, a change of the hidden files or a decision changed the list after the
  fresh read started, the kept list is not handed out (§1.4), so the service reads it again. A batch of the tag pass changes the rows of
  every kept list in place, and every kept list follows the rules of §5.4.
- A saved queue of an album or an artist whose key names nothing any more when it is restored (the tag pass has found a
  release ID or another album artist since) follows its saved song to that song's album or first artist, and the saved
  request takes the new key. Since M2b a genre follows the same way, to the song's first genre (§19.4).
- Requests of version 1 still name the Songs list by title, so that saved queues stay valid.

### 6.5 Routes

- Pages are found by natural keys, not by row IDs: an album by its album key, an artist by its artist key, a genre by
  its genre key (since M2b, §19.4), a folder by its volume and relative path. They survive a rebuild of the library database and a new index. A key that no longer
  names anything (the tag pass found a release ID, the folder is gone) shows that the album, artist or folder is not
  found, with the way back.
- While the tag pass runs, the lists of albums, artists and folders are not grouped again under the user's finger:
  they are read when the screen first starts, after a sync that changed the library, after a run of the decision mirror
  that changed decided values (§3.5; not one made only for a pass's batches, whose values wait like the batches'), after
  a change of the hidden files, the order or the search, and once more at the first return after a pass that changed
  rows; a return or a switch of tabs reads nothing else. The songs on pages change in place as in §5.4.

### 6.6 Checks

JVM tests: the request of version 2 for every list, keys with every kind of character, version 1 still read; the folder
level of one or more volumes with counts that include subfolders; the track number with its disc; the display values of
grouping before and after the read; kept lists per request.

Instrumented tests: on the library database, albums grouped from index values and from tags, `CD1` and `CD2` as one
album, compilations, multi-value artists, the songs of each list in every sort and its reverse, the search of each list,
hidden files left out, the `tree` order; through the service, requests of version 2 expand to the visible list; on the
screen, the tabs, the pages, a page found again after the library database is rebuilt, the sort and search controls, the
Now Playing links, the mark of the playing song and the song menu.

## 7. Content key and exact duration (M2a step 7)

The layout of the key and the rules for lengths are in TI §3.1. This step builds them behind `:tagger`.

### 7.1 What a read returns

- A read of `:tagger` (§4.2) also returns the file's content key in hex, its format token and a duration plan: the
  length to store for now, if the header gives one, and what is left to do: nothing, a check of FLAC's end, or a walk.
- The key depends on the content alone, not on the name and not on whether TagLib took the tags. A file TagLib calls
  unknown still gets a key, from its whole bytes unless its first bytes or its MPEG frames say otherwise. A read that
  failed for a reason that may pass (a read error, a native error) gives no key, and neither does an empty file.
- The walks of the formats are Kotlin, tested on the JVM against synthetic files and against the keys of an independent
  reference (`scripts/content_key_reference.py`). Only MPEG frame offsets come from TagLib.

### 7.2 The frame walk

- `audio_file.content_key`, `duration_ms` and `duration_source` hold what a read and the walks found, and the sync clears
  them when a file's size or modification time changes. The source says how far the length is settled: `header`, `walk`,
  `unknown`, or waiting with `pending-walk` (no length yet: lists show the index's) or `pending-flac-end` (the header's for
  now). A read of the same file again keeps what a walk settled. `track.track_key` is the content key and the track's
  start, `<key>:0` until CUE sheets arrive.
- `walkDuration` is a call of its own, for files whose plan asks for one, and runs last, after the tag pass, in the pass's
  order. A run the pass is asked for goes first: the walks stop between files, and what is left waits for the next run.
- The gate of the pass (§5.5) applies, but a walk may read for long, so it does not wait for the next file: 3 s after the
  gate closes it is cancelled, which kills `:tagger`, and its file comes again after the others.
- Results go in batches of at most 50 or 1 s. The list gets the new lengths in place, and no order waits for them.
- A crash or a timeout skips the file until the process starts anew or a full read is asked for, and counts as in §4.3.
- It runs in `:tagger` and not in the main process: it shares no heap with the player, and it can be ended at once by
  killing the process, as any call whose caller gives up (§4.3). Its thread runs at background priority. It goes on
  while music plays; the 0 underrun measurement of the tag pass covers it.
- It reads no sample data, only the samples' times, and takes the last time plus one frame. On the API 36 emulator
  63 MiB of raw AAC take 1.4 to 4 s.
- It counts against the file like any call of `:tagger`, with a timeout of its own, 2 minutes or 1 s per MiB,
  whichever is longer. A file the extractors cannot read has no length, which is not a failure.
- FLAC is checked instead of walked: the extractor seeks to 2 s before the STREAMINFO length and goes on to the last
  frame. Only when that frame ends more than 2 s too early is the file walked from the start.
- A WAV that is cut off comes out within a tenth of a second, the size of the extractor's samples.

### 7.3 Checks

JVM tests: the layout against reference keys, with the limits at 131 071 and 196 607 bytes; the walk of each format on
synthetic files; the bounded Ogg walk (page sizes, CRC, chains, a cut or junk at the end, bytes read); golden keys of
real files in the walked formats; the table of duration rules; the sample clock.

Instrumented tests on the emulators, through the real `:tagger`: golden keys of every format; tag edits in every
format, also by real tools (a copy with a new Xing frame, `moov` moved, comments rewritten); any file name and no name;
a file TagLib refuses; the walked length of headerless VBR and CBR MP3 and raw ADTS against the decoded length within
one frame; truncated WAV, MP4 and FLAC files; an interrupted walk.

On the phone (`TagPassScreenOffTest`, which waits for the walks too): after a pass over the 21 368 files the walks settled
19 499 lengths in 1 155 s (17 a second) with the FLAC album on repeat, the screen off and no charger: no underrun, no
stall, no new audio output, and a worst lateness of the playback thread's looper of 71 ms during the walks (116 ms during
the pass; the earlier control minute without either measured 82 ms).

## 8. Track identity and re-attachment (M2a step 8)

The rules are in TI §3.1 (re-attachment) and §10.2 (`track_identity`). This step builds them for the library; the
saved queue that refers to identities is in playback.md §4.

### 8.1 Identities

- `user.db` version 2 adds `track_identity(id, content_key, start_ms, duration_ms, recording_mbid, hint_volume_name,
  hint_relative_path, hint_display_name, hint_size, created_at, missing_since)`. The content key is a 32-byte blob and
  the recording MBID a 16-byte blob; `(content_key, start_ms)` is unique. Version 1 migrates by adding the table.
- Every file whose content key is known gets an identity, so that re-attachment runs on the whole library from the
  first day, not only once favorites arrive. 20 000 identities take about 4 MB of the backup (TI §10.2).
- A file is attached when an identity holds its key. Byte-identical audio in two places shares one identity; its hints
  name one of the places, the one it named before while that file is still there.
- `missing_since` is empty while a file holds the identity's key and is set when none does any more. An identity that
  holds no user data and has been missing for 30 days is deleted: a deleted file, an SD card left out of the phone. An
  identity that holds user data is never deleted. User data that refers to identities: a song's own cover (§13.2), a
  favorite, play events and play statistics with a play (§15), playlist entries (§16.2), decisions and `file_state` rows
  (M3, TI §10.2). Album members (§15.3) and listening outcomes (§15.7) are not user data: they never keep an identity,
  and an identity deleted after 30 days takes its listening outcomes with it in the same transaction. Decision
  (PIM-31): when steps 4 and 5 of §8.2 delete the new identity whose file a missing identity takes over, its album
  members become the missing identity's, in the same transaction, so that an album seen with that file keeps counting
  it; so do its listening outcomes (M3, PIM-89), so that listening to the file while step 4 fingerprints it neither
  blocks the takeover nor is lost.
- Decision (PIM-31): the 30-day deletion is planned on the holders read before the pass's write transaction, and an
  undo may put back the last playlist entry of such an identity meanwhile. The transaction reads the holders again and
  deletes only identities that still hold no user data.
- Decision (PIM-31): user data is written only for an identity that exists. `user.db` declares no foreign keys, so the
  writers check it themselves: each one reads the song's identity with the file's content key before its write
  transaction (a cover's copy takes seconds, a play counts minutes after the song started), and inside that transaction
  it writes for that identity while it exists, else for the identity that holds the read key now (a takeover of §8.2
  deleted the identity read and gave the file to the missing identity), else for none. With none, a favorite, a play or
  an own cover is not written and the screen says the song is not read yet, as before the tag pass reads it, and the
  copy of the cover goes; a playlist entry, added or put back by an undo with its key hint, keeps its hints without an
  identity, and the linking of a later pass (§16.2) gives it one. A removal (favorite off, own cover removed) finds its
  identity the same way.
- Decision (M3 step 16): Apply of an identification needs an identity, unlike the writers above, which write nothing
  without one: a file opened from another app and a library file the tag pass has not read have no identity yet. Apply
  makes it in the transaction that stores the decision (TI §10.2 "An identity at Apply"): an opened file gets a missing
  identity with the providing app's name and size as hints, which its decision keeps from the 30-day deletion and which
  step 1 of §8.2 attaches once the file is in the library and the tag pass has stored its key; a library file gets the
  identity that the steps of §8.2 that need neither its tags nor the attach pass give that one file, by the content key
  and the exact length that stage 0 found (M3 step 16b: the target carries the length, since the index's can be off by
  more than the 1 s of step 2).
- Attaching changes no user data, so it does not raise the user database's change counter (§3.1). Nothing is written
  into the library database: lists do not need the identity, and the two files keep no row IDs of each other (TI §10).
  Each pass asks the mirror of §15.4 for a run afterwards, because favorites and play counts follow the keys.

### 8.2 The attach pass

- One pass at a time, in the main process, on a background thread. It runs when the library starts, after a sync that
  changed files and after a run of the tag pass and its walks; requests during a pass collapse into one more pass.
- It reads the files of the library database while no sync writes, and then writes only the user database, in one
  transaction. It writes only what changed: new identities, new keys and hints, `missing_since`, deletions.
- A file is a candidate once its key is known and its length settled: a length still waiting for a walk or a check of
  FLAC's end (§7.2) could fall outside the 1 s window of steps 2 and 3. Such a file gets no identity until it settles.
- In each pass, in this order (TI §3.1):
  1. Identities whose key a file holds are attached; their hints follow the file when it moved.
  2. A missing identity takes the key of an unattached file at its hinted place (volume, relative path, display name)
     whose length is within 1 s of the identity's. The key changed in place: a gain tool rewrote the frames.
  3. A missing identity with a recording MBID takes the key of the one unattached file that carries that MBID in its
     tags, when the length is within 1 s and no other unattached file and no other missing identity has that MBID.
  4. Missing identities that hold user data try the fingerprint cache (§8.3).
  5. Missing identities that playlist entries refer to try the entries' hints (§16.2).
  6. Every unattached file left gets a new identity.

  The plan of steps 1 to 3 is written with the new identities of step 6 in one transaction; steps 4 and 5 then run in
  this order, each in a transaction of its own, and take over files that hold a new identity without user data, which is
  deleted. Decision (PIM-31): step 5 comes after step 4, as TI §3.1 orders them, so that a fingerprint, the stronger
  evidence, wins over a name and a length.
- Decision (PIM-31): steps 4 and 5 find their takeovers on what was read before they ran, and step 4 can fingerprint
  for minutes, while the user may favorite, play or add to a playlist the file's new identity. So each takeover is
  checked again inside its write transaction, against the identities and the user data of that moment: it is written
  only while the missing identity is still missing and the new identity still holds the file's key and holds no user
  data. Otherwise the new identity stays with its data and the missing one stays missing; a later pass may try again.
  The writers of user data close the other side (§8.1): one that read the new identity before the takeover's
  transaction and writes after it writes for the missing identity, which holds the file's key now.
- Decision (M3 step 16): Apply makes or moves identities too (§8.1), between the pass's read and its write. So the plan
  of steps 1 to 3 is checked again in its write transaction: an identity that changed since the plan read it keeps
  what it has now, no identity takes a key that another one holds now, and a new identity whose key an identity holds
  now is left out. The rest of the plan is written.
- Decision (M3 step 16b): until the tag pass reads a library file that Apply gave an identity, the library holds no key
  for it, and the pass sees that identity as missing. So a missing identity whose hinted place holds a file the tag pass
  has not read yet and will still read waits: `tag_pass_at` empty, `folder_rule` not excluded, `unsafe_count` below the
  limit of §4.4, and either no `tag_failure`, or one that is tried again in a later process (`open` or `crash`, stored
  with an empty `reader_version`, §5.3), or one whose `reader_version` is below the current reader's, which the tag
  pass reads again as it picks its files (a change of the legacy encoding sets every `reader_version` to 0, §5.7).
  Steps 3 to 5 do not move it, while it still counts for the uniqueness of steps 3 and 5, so that no other identity
  takes the file meanwhile. While the tag pass has not tried the file yet (no `tag_failure`), the one unattached file
  that step 3 would give the identity is also held back like a file whose length waits for a walk: it gets no new
  identity in that pass, so that step 3 can still give it to the identity once the wait ends (steps 4 and 5 take files
  over from new identities and need no hold). The next run of the tag pass tries the file, so the hold lasts until
  then at most: once the read has failed, also in a way a later process tries again, that file gets an identity of its
  own, so that a file that fails to open in every process (an index row whose file is gone, a provider that refuses
  it) never keeps another file without an identity. The identity itself keeps waiting while the tag pass tries the file
  again (§5.3 sets no limit for `open`); it holds a decision, so it is kept either way. Step 2 still runs for it, since
  it only gives it the file at its hint. Once the tag pass has read the file, or the file has left the library, the
  identity takes part as before. A file whose read failed for good (`unsupported` or `read` with the current reader,
  or marked unsafe) or that lies in an excluded folder, which the tag pass does not read, makes nothing wait. The pass
  reads the places of the waiting files, and whether the tag pass has tried each, with the keyed files, while no sync
  writes (TI §10.2 "An identity at Apply").
- Taking a key moves the identity: `content_key`, `duration_ms` and the hints become the file's, and `missing_since` is
  cleared. When two missing identities could take one file, the newest one takes it.
- The identity's recording MBID follows the file's tags while it is attached. A decided MBID of M3 will win over tags.

### 8.3 The fingerprint cache

- `library.db` gets `fingerprint(content_key, fingerprint, format, computed_at)`, the cache of TI §10.1 without the
  columns of identification: the raw items of Chromaprint as 4-byte big-endian integers and the file's format, which
  step 4 compares. Library database version 13 (M3) adds `acoustid_id` and `decoder_path`. A row whose key no file and
  no identity holds is dropped after 30 days.
- Step 4 runs only for missing identities that hold user data and whose old key has a cached fingerprint. Candidates are
  attached files of the same format, with a length within 1 s, whose identity holds no user data and is newer than the
  missing one: the file came after the identity went missing, so step 6 of the pass may already have given it a new
  identity. Candidates without a cached fingerprint are fingerprinted at background priority (the decoders of TI §3.2,
  at most 120 s of audio) and cached by their key.
- A match is a bit error rate of at most 10 % at the best offset (`FingerprintComparison`, as in M0). With exactly one
  match the missing identity takes the file's key and the new identity is deleted; with none or more it stays missing.
- Each pair of identity and file is tried once per process. The library scan never fingerprints (TI §3.1).
- In M2a nothing fills the cache, so this step finds nothing yet even for identities with an own cover (§13.2);
  identification (M3) fills the cache, and favorites (M2b) make more identities hold data.

### 8.4 File IDs

- Lists, queue requests and the session's media IDs now use PiPlayer's own file ID (`audio_file.id`) instead of the
  media index's ID. A file keeps it when the index is rebuilt (§1.3) and when the library is rebuilt (§8.5); only the
  content URI the player opens still carries the index's ID.
- A file ID is never given to another file: `library_meta.last_file_id` keeps the highest ID ever given, so a deleted
  file's ID is not used again.
- `library_meta.library_id` is a random ID made when the library database is created. A saved queue stores it, and file
  IDs saved under another library ID mean nothing (playback.md §4).

### 8.5 Rebuilding the library

- Settings, Library: **Rebuild library**, after a confirmation that says that lists empty for a moment and tags are read
  again, and that favorites and other user data stay.
- The tag pass stops, the library database is read for its files (ID, volume, relative path, display name) and its
  library ID, deleted and created anew. The first sync matches the index's rows to those files by place, as a full sync
  does (§1.3), so every file that is still there keeps its ID and a playing queue keeps playing. Then the tag pass reads
  everything and identities attach again by key as the keys come back. A library database that cannot be read is
  rebuilt with new IDs and a new library ID.
- Lists show "Loading" until the first sync has finished, as on a first launch.

### 8.6 Checks

JVM tests: the attach pass on tables of files and identities: each step of TI §3.1 and its order, another song at the
same place 3 s off is not attached, two unattached files with one MBID attach neither, a file with a pending length is
left alone, byte-identical copies share one identity and keep its hint, `missing_since` and the 30-day deletion without
user data, never with it; step 4 with fake fingerprints (one match, two matches, a different format, a length 2 s off,
an older identity, once per process).

Instrumented tests on the API 30 emulator:

- Steps 4 and 5 with a hook that writes user data between the plan and the takeover: a favorite written while step 4
  fingerprints, or a playlist entry added before step 5, keeps the new identity and leaves the missing one missing; a
  takeover moves the album members and the listening outcomes (§15.7) of the identity it replaces, and listening
  outcomes written while step 4 fingerprints do not keep the new identity.
- Writers that read the new identity while step 4 fingerprints and write after the takeover (a favorite, a play, an own
  cover, a playlist entry added and one put back by an undo) write for the missing identity that took the file; writers
  for a deleted identity whose key no identity holds write nothing, the entry keeps only its hints and the cover's copy
  goes; an identity due for the 30-day deletion that gains an entry while the pass plans is kept.

- `user.db` from version 1 to 2 with a row of version 1 (`MigrationTestHelper`), and the exported schema.
- Through the real library, the sync and the tag pass on generated files: a file moved to another folder, a renamed
  file and an index rebuild with new IDs keep their identity; a file whose audio changed at the same place keeps it; a
  moved Ogg file whose comments an external tool rewrote keeps its key and identity; a deleted file's identity goes
  missing and is deleted 30 days later; rebuilding the library keeps file IDs and identities.
- Step 4 on real fingerprints: a WAV file and a copy with one changed sample at another place (another key, nearly the
  same sound) attach to the identity of the first through a cached fingerprint, when that identity holds user data in
  the test.

## 11. Sorting, the scroll thumb and grids (M2a step 11)

### 11.1 Collation

- Lists sort with `android.icu.text.Collator` for the app's language (the first locale of the app's configuration, which
  follows the system unless the app has a language of its own): Russian puts Cyrillic before Latin and ё with е,
  English puts Latin first. The collator compares case and accents only as tie-breaks (tertiary strength), orders
  digits by their value (`Track 2` before `Track 10`) and ignores spaces and punctuation (`(I Can't Get No)
  Satisfaction` sorts under I). It is frozen once and shared by all threads.
- A sort key is the collator's key of a text as bytes, stored as a BLOB. SQLite compares BLOBs byte by byte, which is
  the collator's order, so the queries of §6.3 keep their shape. `track_display` holds `title_sort`, `artist_sort`,
  `album_sort`, `album_artist_sort` and `file_sort`, and `display_artist` holds `sort_key`. The text keys `title_key`,
  `album_title_key` and `file_key` are gone. `artist_key` stays: it is the artist's identity, the normalized name their
  page is found by (§6.2), not an order.
- What a key is made from: the title's sort tag (TITLESORT), else the title; the artist's (ARTISTSORT), else the artist;
  the album's (ALBUMSORT), else the album; the album artist's (ALBUMARTISTSORT), else the album artist; the file name
  without its extension. A sort tag counts only while its field comes from the tags: before the tag pass has read the
  file the index gives no sort tags, and a value of levels 1 and 2 (M3) ignores the tag. An artist of `display_artist`
  takes ARTISTSORT when the file has exactly one artist, otherwise their name. Articles are not dropped: "The Beatles"
  sorts under B only with a sort tag such as "Beatles, The".
- Ties go as in §6.3: by the title's key, then by the index's ID. Albums by artist sort by their album artist's key,
  else the lowest artist key of their songs; artists by name by the lowest key of their rows, so that a sort tag on any
  of their files counts. Songs by album and by "album by year" sort each album by the lowest album key of its songs, so
  that songs that spell the album differently ("Greatest Hits", "Greatest hits") stay together in disc and track order.
  Subfolders sort by name with the same collator.
- The collation is named `<language tag>/<collator version>/<UCA version>/<rules version>` and stored in
  `library_meta.collation`. The tag keeps the language, script, region and a collation keyword (`-u-co-`), not the
  regional preferences that Android 14 adds to the locale (first day of the week, units), which do not change the order.
  When a sync finds another name (the app's language changed, Android brought another ICU, the rules changed), it
  derives every display row again in its transaction, as for a new display version (§6.2). A change of the app's
  language while the process runs asks for a sync at once, without a run of the tag pass. Lists sort anew when it has
  written, keeping the row at the top in view; a song list kept in its order during the tag pass (§5.4) takes the new
  order too, because it was read under another collation. A saved queue read again by its request (playback.md §4) may
  come in the new order; its current song stays.
- The keys are computed by the resolver with the other display values, off the transaction, on all cores. A frozen
  collator makes one key at a time behind a lock, so each chunk takes a thawed copy of its own, and keeps the keys of
  the texts it has seen, so an artist or an album of many songs costs one key. The keys replace three normalizations of
  step 6. `library.db` is version 9.

### 11.2 The scroll thumb

- Every list of the tabs and pages longer than five screens gets a thumb at its right edge (it goes again only below
  four, so that partly visible rows do not make it come and go). It shows while the list scrolls and hides 1.5 s after
  the last scroll or drag. Dragging it moves the list in proportion, the thumb's place being the row at the top as at
  rest, and shows a bubble with that row's section beside the thumb. The menu items "Reverse order" and "Show as grid"
  tell TalkBack whether they are on.
- Sections: the letter for orders by title, artist, album, name and file name; the year for orders by year and "album
  by year" (the album's year); the whole minute for length (`3:00`); the number of songs for "number of songs". Orders
  by disc and track have no bubble, only the thumb. A row without the value (no year, no length) shows `?`.
- Letters come from `android.icu.text.AlphabeticIndex` built on the same collator, with the letters of the app's
  languages and of English; digits, symbols and empty names go under `#`, other scripts under `…`. A row's letter is
  found from its stored key: the key's primary part (up to the first level separator, the byte 01) is compared with the
  primary keys of the runs the letters start. A letter starts a run at itself; the Latin letters of Chinese pinyin start
  a second run at the collator's own boundary among the Han characters; a bucket of other scripts starts a run at each
  script the index files into it. So the letter agrees with the order and with ICU's own index exactly, sort tags
  included, and costs nothing at the first launch. The letters are built on a background thread when the collation is
  chosen, before a list needs them. The controller tree of step 10 uses the same letters.
- Each row carries its section as text (`Song.section`, `AlbumGroup.section`, `ArtistGroup.section`,
  `FolderEntry.section`), set when the list is read. A row the tag pass changes in place keeps its section until the
  list is read again.

### 11.3 List or grid

- The sort menu on each library tab offers "Show as grid". The choice is kept per tab in the settings file that is
  backed up (§3.2). A list is the default. The albums of an artist page follow the Albums tab, and folder pages follow
  the Folders tab.
- A grid has columns at least 150 dp wide, two on a phone held upright; an artist page's albums take as many columns as
  the Albums tab. An album's tile is a square with its cover (§13.5), its title, then its artist and year; an
  artist's tile is a circle with their cover, or else their letter, their name, then the numbers of albums and songs. A tile
  has the menu of its row beside its title. Song tiles show the track's cover. Folder, genre and playlist tiles use
  the icon from their list row. The thumb works over grids too on tabs that provide it in the list view.

### 11.4 Checks

JVM tests (with ICU4J as a test dependency): letters found from keys for Cyrillic, Latin, Chinese, digits, punctuation,
both cases, equal to ICU's own index; keys from sort tags only after the read, only for a field from the tags and never
over levels 1 and 2; the artist's sort tag with one and with two artists; sections for every order; subfolders by the
collator; regional preferences keep the collation's name; a song list read under another collation takes its order.

Instrumented tests on the API 30 emulator: the platform's collator for Russian (Cyrillic first, ё with е) and English,
digits by value, punctuation ignored, letters equal to `AlphabeticIndex`'s own for a mixed set of names; the lists of
§6.3 in Russian order with sort tags after the read, albums and artists by their keys, an album spelled two ways kept
together, sections of the Songs, Albums and Artists lists; a sync under another collation writes every key again and a
sync under the same one writes none; on the screen, the thumb on a long list and over a grid shows its letter and moves
the list, no thumb on a short list, and "Show as grid" on Albums and Artists with its state for TalkBack, kept after the
activity is recreated, and followed by an artist page. The quiet timing pass keeps the first launch under 5 s and a later launch under 1 s.

## 13. Covers (M2a step 13)

Covers inside the app (part A): where a cover comes from, the user's own covers, loading and caching, the placeholder.
Covers for controllers outside PiPlayer (part B, §13.8): a content provider that serves the covers of the library tree
(playback.md §10) and of the playing song by content URI.

### 13.1 Sources and their order

- A song's cover is the first of (M3 adds steps 3 and 6, TI §5.2, §7.1):
  1. the song's own cover (§13.2);
  2. its album's own cover;
  3. its decided cover, saved in PiPlayer (TI §5.2): the cover of the cover picker (a user edit, level 1) or of an
     identification (level 2), the newest decision that is not undone winning, as for every decided field (TI §7.1).
     It is skipped when its file is gone (after a restore) or cut short, and when the decided cover is empty (no cover
     was saved with the decision), so an empty decided cover never hides the file's own picture;
  4. the picture embedded in the file, read on demand by Media3's extractors, the reader playback uses (§13.3): a front
     cover wins over other pictures, otherwise the last picture counts (playback.md §3.4). It is skipped when the tag pass
     found no picture in the file (`embedded_cover_present` is 0); an unread file is tried;
  5. `cover.jpg` in the song's actual folder when that folder has read access, followed by the system thumbnail
     (`ContentResolver.loadThumbnail` on the media index URI);
  6. the lazy Cover Art Archive cover: only while online lookups are on (TI §9) and only for a song whose release MBID is
     known, the decided one when the MusicBrainz IDs are decided (a decided field without a release counts as none),
     otherwise the tags' one of a read file; an ID that is not an MBID gives none. It is the release's front image,
     otherwise the release group's when its ID is known too (TI §5.2: the flags are not known, so the release is asked
     first). It is tried only when no step before it has a picture, so nothing local is ever replaced by it;
  7. the placeholder (§13.4).
- An album's cover is the first of: its own cover; the decided covers of its songs that are not empty, in the order of
  the songs by disc, track and file name, each tried in turn, so that one whose file is gone or cut short gives way to
  the next; the embedded picture of the representative song; `cover.jpg` from any granted folder that contains a
  member of the album, in disc, track and file name order; the representative song's system thumbnail; the lazy Cover Art
  Archive cover of the album's release, the release of its first song by disc, track and file name whose release is an
  MBID (decided or from the tags, as for a song), only while online lookups are on; the placeholder. A song's own cover stands for that song only, never for its album. Hidden files (§3.5) may
  stand for an album too: their pictures, decided covers and releases are the album's all the same. An artist's albums,
  though, are exactly those of the artist page, with its rule for hidden files. The representative song is the
  first by disc, track and file name among songs with a known picture, then among unread songs, then among the rest.
- An artist's cover is the cover of one of their albums by the album rule above without its Cover Art Archive step,
  taken in the artist page's order (the album's year, then its title, over all its songs, so that a compilation sorts by
  its own year): the first with an own cover, otherwise the first with a decided cover, otherwise the first with an
  embedded picture, otherwise the first. The facts that choose an album cannot see every picture (a decided cover whose
  file is gone, a system thumbnail from a folder image), so when the chosen album's sources give no picture, the next of
  these albums is tried in the same order (the first with a decided cover, then the first with an embedded picture,
  then the first album), each album once. Last, only while online lookups are on, comes the lazy Cover Art Archive cover
  of the first album in the page's order whose release is an MBID, so that turning online lookups on never replaces a
  local picture of another album. An artist without albums shows the cover of their first song without its own covers:
  its decided cover, its embedded picture or system thumbnail, then its lazy Cover Art Archive cover.
- Media3 reads the picture rather than `MediaMetadataRetriever`, because the platform's retriever takes the first picture
  of an MP3 even when it is a back cover, and because what lists show then matches what playback reads. The extractors
  run in Java in PiPlayer's process: a malformed file fails with an exception, not a crash.
- For artists, granted folder images follow local own, decided and embedded artwork and precede the system thumbnails.
  A missing or unreadable image lets the loader try the next source. Cover Art Archive images are saved with a decision
  (step 3) or loaded lazily (step 6, §13.3).
- A file opened from another app is not in the library: Now Playing shows the picture the player read from it, as before
  (playback.md §5.2).

### 13.2 Own covers

- The menu of a song row has "Choose cover" and, when the song has one, "Remove own cover"; the menus of an album row,
  an album tile and the album page's top bar have the same for the album. "Choose cover" opens the system photo picker
  for images; PiPlayer needs no permission for it. Where the photo picker is not available, Android shows its document
  picker instead.
- A song's own cover belongs to its track identity (§8.1), so it follows the song through renames, moves, a new media
  index and a rebuild of the library. A song gets an identity once the tag pass has read it; until then "Choose cover"
  says that the song's tags are still being read and changes nothing.
- An album's own cover belongs to its album key (§6.2, §6.5), so it survives renamed files and a rebuild of the library.
  When the key changes (the tag pass finds a release ID, or the album's folder moves), the cover follows the album's
  tracks to the new key as §15.3 says; until it can, the reference stays stored and applies to nothing.
- PiPlayer keeps a copy of the chosen image and never changes an audio file. The image is decoded (the decoder applies
  its orientation), scaled down to at most 1500 px on its longer side and saved as JPEG at quality 92, or as PNG when it
  has transparency, under a random name in `no_backup/covers/`. A new choice replaces the old copy; "Remove own cover"
  deletes the reference and the copy. Copies that no reference names (a choice cut short by the process dying) are
  deleted the next time the covers are read.
- `user.db` version 3 adds `track_cover(identity_id, file_name, width, height, set_at)` and
  `album_cover(album_key, file_name, width, height, set_at)`, keyed by their first column. Version 2 migrates by adding
  the two tables (an automatic migration with the exported schema `3.json`).
- An identity with an own cover holds user data: it is never deleted, and step 4 of the attach pass (§8.3) tries to keep
  it on its file.
- Setting or removing a cover does not raise the change counter of §3.1: the library database mirrors nothing of it. It
  asks the mirror of §15.4 for a run, which records the album's members (§15.3).
- Backup: the references are backed up with `user.db`; the copies, in the no-backup files, are not (TI §10.3). After a
  restore a reference whose copy is missing counts as no own cover, and the next source shows: the first read of the own
  covers drops such references, so that neither the menus ("Remove own cover"), nor an artist's choice of album, nor the
  session takes them for covers.

### 13.3 Loading

- One loader in the main process serves the screens and the session. A view asks for a cover with what it shows (a
  song by file ID, an album by key, an artist by key) and the size it draws, in pixels. Everything but a memory hit runs
  off the main thread, at most four loads at a time. A row that scrolls away cancels its load: the system thumbnail
  through its cancellation signal, Media3's retrieval by closing it.
- Sizes are rounded up to steps: 96, 128, 192, 256, 384, 512, 768, 1024, 1536 and 2048 px. Decoders scale while they
  decode, so that the shorter side is at least the step (views crop to a square); a row never holds a full-size picture.
  Now Playing asks for the shorter side of the screen.
- A memory cache keeps decoded pictures, an eighth of the heap and at most 32 MB, the least recently used going first.
  It also remembers that a source had no picture. A change of own covers empties it, and the covers on screen load again,
  each keeping its picture until the new one is there. A sync that changed the library and the end of a run of the tag
  pass empty it too (not every batch, so that scrolling back during a pass finds its covers), and so does an attach pass
  that wrote identities, since an own cover follows its identity to another file (§8.2), and a change of the hidden
  files, which decide the albums of an artist (§13.1) and raise no revision; views on screen then keep what they show
  until they are drawn anew. A run of the decision mirror that changed decided values (TI §7.1) and a change of online
  lookups (on or off) empty it as well, and the covers on screen load again, as after a change of own covers: a
  decision may bring a saved cover or a release, and the gate decides the lazy Cover Art Archive step (M3).
- A disk cache keeps the pictures of steps up to 768 px, and Cover Art Archive pictures of every step (below), as JPEG at
  quality 90, and an empty file for an embedded picture
  that a file does not have, in `cache/covers/`. A missing thumbnail is not remembered on disk: an image put into the
  folder later changes neither the file's size nor its time, and a passing error of the media index must not stick. A
  missing own copy is only looked for again. The cache holds at most 100 MB, the least recently used file going first.
  It reads its folder once, each file's time once, outside its lock. Keys name the source and its state: an own cover by its copy's name; a picture of a file by the file ID, size and modification time, so that a
  changed file is read again. The cache is cleared with the app's caches and is never backed up (§3.3). A local picture
  of Now Playing's size is decoded from its source each time.
- Own covers are read from `user.db` once and kept in memory; a change replaces them and raises a version that the
  views watch.
- A saved cover (§13.1 step 3) is decoded from its file in `no_backup/saved_covers/` (TI §5.2); its key in the disk
  cache is the file's name, the SHA-256 of its bytes, so a row ID used again for other bytes never finds an old picture.
- The lazy Cover Art Archive step (§13.1 step 6, TI §5.2) loads through the app's one Cover Art Archive client, so its
  online gate on every request and redirect hop, its limiter of one request a second and its failure entries apply: a
  live entry (a 404 for 7 days, a 503 for 5 minutes and up) answers without a request, and a call the gate, a missing
  network or the provider's stop blocks sends nothing. Steps up to 256 px load `front-250` (lists and tiles), up to
  512 px `front-500`, larger ones `front-1200`, each with the fallbacks of TI §5.2 but one: for steps up to 512 px a
  thumbnail that the image host does not have (a 404 after the redirect) counts as no cover, and the original, which
  can be tens of MB, is not loaded for a row or a header; the thumbnail's 404 entry keeps that answer for its 7 days.
  Larger steps (Now Playing, the session) still fall back to the original. The step is in a cover's plan only
  while online lookups are on, and the load checks the gate again before it asks the client. A plan waits until the
  setting has been read at start (at most 5 seconds, TI §9), so that a cover planned before is not left without the
  step; for the same reason reading the setting at start does not count as turning it on. A found image is decoded
  for its step and kept in both caches under the step's key (`caa/<release>/<release group>`); a cover Cover Art
  Archive does not have is remembered in memory only, as the failure entry already keeps its 404, and a busy or
  blocked answer is not remembered at all. Unlike a local picture, a Cover Art Archive picture of a step above 768 px
  is kept on disk too (memory still keeps none above 768 px), so Now Playing (the shorter side of the screen, 1536 px
  on most phones) and the session (1024 px) load `front-1200` once per release, not at each show.
- Loads that ask Cover Art Archive for the same image at the same time share one request: the same release and release
  group at the same size (`front-250`, `front-500` or `front-1200`), whatever the step, the request and the caller
  (twelve song rows of one album and its album tile, the details' header and their probe, Now Playing and the session).
  Each load decodes the shared answer for its own step. A load that is cancelled (its row scrolls away) leaves the
  request to the others; the request is cancelled only when no load waits for it any more. A load that starts after the
  shared request has ended finds the picture in the disk cache, or the failure entry of a missing one; so that one
  coming in before the loads that waited have written the disk cache sends nothing either, the images of the latest
  requests are kept in memory as they came, at most 4 MB, the least recently used going first.
- A Cover Art Archive load holds none of the four places of the loader: the local steps of a cover run in a place, and
  the Cover Art Archive step runs after the place is given back, so the covers of other rows load from the device while
  it waits for its turn at the limiter. A row that scrolls away cancels it like any load: a wait at the limiter ends
  without using up a turn, so cancelled rows send nothing, and a request in flight is cancelled. Turning online
  lookups off cancels every Cover Art Archive load waiting or in flight at once; those loads give no cover and store
  nothing, and no further request is sent. A load ends at once even while the body of its answer is being read, and
  the request's connection is closed then, so a cancelled read neither keeps the row waiting nor counts as a failure
  that pauses the limiter for a retry.

### 13.4 Placeholder

- Without a cover, a song or an album shows a calm color made from the album name with a music note on it: the hue comes
  from a stable hash of the name (FNV-1a over the lowercase name), the saturation is low, and the color is light in the
  light theme and dark in the dark theme, with the note in a darker or lighter shade of the same hue. The note has a
  contrast of at least 3:1 against the color in both themes. The same name gives the same color everywhere; neighbouring
  tiles may share one.
- A song without an album and a file that is not in the library show the neutral placeholder of playback.md §3.4. An
  artist without a cover keeps their letter (grid) or the artist icon (list).

### 13.5 Where covers show

- Song rows, album rows and artist rows: a 48 dp picture before the text, rounded for songs and albums, round for
  artists. Album tiles: a square as wide as the tile; artist tiles: a circle. The album page's header shows the album's
  cover at 120 dp beside its title.
- The mini player and Now Playing show the current song's cover by the order of §13.1; a new song shows the placeholder
  until its own cover is loaded, never the previous one.
- Covers are decorative and have no label (playback.md §3.8).

- Album rows, tiles and pages offer **Save cover.jpg**. The app saves the album's current image as JPEG in an actual
  member folder with explicit write access from **Settings > Library folders**. With several writable folders, choose
  one. An existing `cover.jpg`, including a case variant, stays in place.

### 13.6 The session

- The session shows the current library song's cover by the order of §13.1, as JPEG bytes from the loader, and never the
  picture the player reads from the stream (TI §7.1, playback.md §2.6; M3 step 21, before which the stream's picture
  stood in while no own cover, decided cover or thumbnail replaced it). An own cover (its own or its album's), a decided
  cover (§13.1 step 3) and the embedded picture are loaded for 1024 px (a copy is at most 1500 px anyway); when the tag
  pass found no picture in the file, the system thumbnail is loaded for 512 px, so that a folder image reaches the
  notification too, and without one the lazy Cover Art Archive cover of §13.1 step 6, at that size. A song without any
  cover shows none. A file opened from another app keeps the stream's picture. The service looks again at each change of
  the current item, of own covers, of decided values and of online lookups (`SessionCovers`); a look that fails (a
  database that cannot be read) leaves the picture shown as it is.
- Folder artwork also reloads after in-app grant changes, a successful export, library changes and a return to the app.
- Since part B the playing library song's metadata also carries its cover URI (§13.8.6) next to the picture. Items of
  the queue carry no artwork.

### 13.7 Checks

JVM tests: the order of §13.1 for songs, albums and artists, with and without own covers and embedded pictures; the
size steps and the decode target of an oblong picture; the disk cache's limit, its least-recently-used order, its empty
markers and a reopened cache; the memory cache's limit by weight; the loader: the first source with a picture wins, a
disk or memory hit reads no source, a source without a picture is remembered, a change of own covers loads again, a
cancelled load stores nothing; in M3 the decided and the Cover Art Archive steps of songs, albums and artists, the album
and artist rule with decided covers and releases, no Cover Art Archive step while online lookups are off, and on the fake
Cover Art Archive through the real client: 50 album rows keep at least 1 s between requests, a Cover Art Archive load
holds no place of the loader, rows cancelled while they wait send nothing, a live failure entry sends nothing, a
missing cover is not remembered on disk, and turning online lookups off during the loads cancels them, sends nothing more
and stores nothing; song rows and an album tile of one release, a header and a single step, and Now Playing's and the
session's sizes share one request, a cancelled row leaves it to the others, and two shows of Now Playing send one
request; a row's thumbnail missing on the image host loads no original while Now Playing's falls back to it; an artist's
local pictures before the Cover Art Archive step of another album, the next album tried when the chosen one gives no
picture, and an album's next decided cover and next release that is an MBID; a call cancelled while its body is read
ends at once and pauses nothing; the details probe Cover Art Archive at the header's step; decisions and online lookups empty the memory; the placeholder's colors: the same name the same color, contrast in both themes, light
and dark lightness, spread hues.

Instrumented tests (on GitHub Actions, API 30 and 36):

- `user.db` from version 2 to 3 with an identity of version 2 (`MigrationTestHelper`), and the exported schema.
- Own covers: a chosen image is copied scaled down, a new choice replaces the copy, removing deletes it, a song's cover
  follows its identity to a moved file, a copy without a reference is cleaned up, an identity with a cover is kept.
- The sources on the cover fixtures: the embedded picture of MP3, FLAC, Ogg Vorbis, Opus and MP4, the front cover
  before a back cover, no picture in a file without one, the system thumbnail of a file in the media index, a picture
  decoded at its step and not at full size; in M3 a saved cover decoded from its file, none when its file is gone, and
  a Cover Art Archive cover from the fake Cover Art Archive.
- The library's facts in M3: a file's decided cover and release (decided before the tags, a decided field without a
  release as none), an album's decided cover and release by disc, track and file name, and which of an artist's albums
  have a decided cover or a release.
- On the screen: a song row, an album row and tile, and the album page show an own album cover; a song's own cover
  wins over its album's; the placeholder without a cover; Now Playing and the mini player show an own cover.
- Through the service: an own cover replaces the picture in the session; a library song shows the embedded picture as
  the loader reads it and never the stream's, and a file opened from another app keeps the stream's (M3).
- Through the activity and the service: a library song whose file carries an embedded picture shows it in the mini
  player and on Now Playing, and a file opened from another app shows the stream's picture there (M3).

### 13.8 Covers for controllers (part B)

Android Auto, Android Automotive, Wear and the system's media browsers load the covers of browse results themselves, by
URI. Android Auto takes `content://` and `android.resource://` URIs only and asks for no bitmaps in browse results:
many bitmaps can exceed the binder's 1 MB (playback.md §10.1). PiPlayer serves its covers through a read-only content
provider of its own, `CoverProvider`, with the sources, their order and the disk cache of part A: saved covers and,
while online lookups are on, the lazy Cover Art Archive covers too (M3), the latter within the load's time limit of
§13.8.4 and through the one limiter, so a car that pages through many albums asks Cover Art Archive no faster than
once a second.

#### 13.8.1 Which items have a cover URI

- Songs, albums and artists of the library tree, in browse results, items and search results, and the playing library
  song in the session (§13.8.6). A song's URI names the song, an album's the album and an artist's the artist; each
  serves the cover that §13.1 gives that subject in the app.
- The four tabs, the buckets and folders use the controller's navigation icons. A nearby `cover.jpg` is artwork
  for songs, albums and artists.
- Not files opened from another app: they are not in the library.

#### 13.8.2 The URI

- `content://<application ID>.covers/<kind>/<id>/<version>`, for example
  `content://io.github.lorddetson.piplayer.covers/s/1234/k3x90000`:
  - kind `s`, a song, by its file ID (§8.4), which survives a rebuild and a new media index;
  - kind `a`, an album, and `r`, an artist, by a number that the process gives each album key or artist key the first
    time it builds a URI for it. The key itself never goes into the URI: album keys hold names and folder paths, and
    they are long;
  - the version: four random characters (`0-9`, `a-z`) drawn when the process starts, then the cover generation in base
    36, at least four digits. The generation rises each time the loader's memory is emptied (§13.3): own covers
    changed, a sync changed the library, a run of the tag pass ended, an attach pass wrote identities, the hidden
    files changed, a decision changed decided values or online lookups were turned on or off (M3). A new generation keeps the URI's length, which browse items weigh, so that the borders between
    buckets do not move under a controller that pages through a node (playback.md §10.2).
- So a URI changes whenever the cover it names may have changed, and controllers that cache pictures by URI load it
  again. The tree's kept search results (playback.md §10.5) are built anew at a new generation, so that they never
  hand out an old version. One generation for all URIs, not one per item: building a URI reads nothing (a list of 20 000 songs builds
  20 000 of them), and the events that raise it are rare. A new process gives new URIs, so a change while PiPlayer was
  not running (a file edited elsewhere) cannot leave an old picture under an old URI; controllers then load each cover
  once more, from the disk cache.
- No file path, title, key or other user data goes into a URI. A song URI shows a file ID, a number that means nothing
  outside PiPlayer's databases.
- A URI is about 60 characters long; its length counts toward the weight of a browse item (playback.md §10.2). The four
  random characters make two processes give the same album and artist numbers under the same version about once in
  1.7 million starts; a controller would then show the cached picture of another album until the next change.

#### 13.8.3 Who may open a cover

- Exactly the controllers that may read the library through the session (playback.md §1.4, the rule of `GET_TIMELINE`
  and of browsing, §10.4): PiPlayer itself, the callers Android trusts for media control
  (`MediaSessionManager.isTrustedForMediaControl`: the system, holders of the media control permission, apps with an
  enabled notification listener), and apps whose uid holds the audio permission. The provider checks the caller of each
  open by its uid and pid, as the session checks a controller; a package name alone is not enough, and a caller that
  names no package (or one Android does not confirm as its own) is judged by its uid alone: the system or the media
  control permission. Anyone else gets a security error. Covers are pictures of the user's music: an app that may not
  read music must not read them through PiPlayer, just as it may not read the titles.
- Display is not reading: another app may put a cover URI into its own session or notification, and System UI, which
  may read covers, then shows that picture. The other app never gets the bytes.
- The provider is exported without a manifest permission and without URI grants:
  - Exported, because the controllers live in other apps. No platform permission is held by Android Auto, Wear and
    Android Automotive and by no other app, so a manifest permission could not draw the line; the check in code draws
    the session's line instead.
  - No URI grants (`grantUriPermissions` is false). The other way, a provider that is not exported plus a grant of each
    URI to each controller's package, needs a call to the system for every item of every page (up to 500 a node),
    leaves the grants in the system until the device restarts, cannot reach the readers of the platform session's
    metadata, whose packages PiPlayer does not know, and adds nothing: the controllers that would get grants are exactly
    those that pass the check.
- Only reading: any other mode is refused. `getType` answers `image/jpeg` for a URI of the right form without looking
  anything up or checking the caller, so it tells nothing; `query`, `insert`, `update` and `delete` do nothing.

#### 13.8.4 Serving

- An open checks the caller and the form of the URI, then returns the read end of a pipe at once: no database or file
  is read on the binder thread, so that a car asking for fifty covers cannot hold up the binder threads that the session
  needs too. The cover is looked up and written on the loader's threads (at most four loads at a time, together with
  the app's own loads, §13.3).
- The size is the 512 px step of §13.3: the shorter side 512 px, as a JPEG at quality 90. That is sharp on a car's
  tiles and its playing screen, and it is a step the disk cache keeps, so a cover that the app or a controller loaded
  before is served from `cache/covers/` without decoding; a new one is decoded from its source once and stored there.
- A song URI serves the song's current cover, whatever its version: file IDs mean the same in every process. An album or
  artist URI of another process (its four characters differ) or with a number the process never gave is not found.
- A disk hit is served as stored once it starts as a JPEG does; anything else is loaded again and replaced. A request
  that memory already knows to have no cover (§13.3) is answered at once, without a plan.
- Limits, so that a controller that scrolls fast or an app that opens thousands of URIs cannot hold PiPlayer down:
  - at most 64 covers are served at a time, each holding two descriptors, and at most 8 of them to one caller (uid), so
    that one caller that opens many and reads none cannot take the places of Android Auto, a watch or PiPlayer's own
    notification; more opens are not found;
  - when a load gets its turn (one of the four, behind the app's own loads), it first looks whether the reader is still
    there, and loads nothing for a reader that has gone;
  - a load is given up when it takes longer than 10 seconds from its turn on (the wait in line does not count);
  - a write is given up when the reader takes nothing for 10 seconds, or after 30 seconds in all;
  - a write that waits for its reader holds no thread: it looks at the pipe without waiting every 20 ms and is
    suspended in between, so that a reader that takes nothing (or shrinks its pipe) holds up no other cover;
  - waits and writes run on four threads of their own, apart from the database's;
  - whatever fails while a cover is served is logged, the reader gets an error, and the process goes on.

#### 13.8.5 Without a picture

- A subject without a picture still gets a URI: the tree builds its items without reading covers (playback.md §10.5),
  so it cannot know. Opening such a URI gives an empty pipe closed with an error, which controllers treat as a cover
  that failed to load: they show their own default. PiPlayer serves no placeholder: the colored placeholder of §13.4 is
  part of PiPlayer's own look, and in a car's grid a controller's uniform default reads better than a tile that looks
  like a cover.
- The tree does not drop the URI of a subject found without a picture later: items whose weight changed while a
  controller pages through a node could move the borders between its buckets (playback.md §10.2).

#### 13.8.6 The session

- The playing library song's metadata carries the song's cover URI next to the picture of §13.6. Android scales the
  bitmaps of the platform session's metadata down, and controllers such as Android Auto prefer a URI for the playing
  item; Media3 controllers of other apps take it from the metadata as well. The picture stays, for the notification and
  for controllers that cannot load URIs.
- The session's URI also names the picture it shows: its version ends with the CRC-32 of that picture in base 36
  (`.../s/1234/k3x90000` without a picture, `.../s/1234/k3x900001a2b3c` with one). Media3's bitmap cache matches the
  URI before the picture, so under one URI the picture loaded first (before the loader's arrived, or before a decided
  cover replaced it) would stay. Any version names the song alike (§13.8.4).
- Where the metadata has the URI and no picture (the loader's picture not there yet, or a song without one), Media3
  loads the URI itself for the notification and the platform session, inside PiPlayer, through the provider. The
  notification may then show a cover it showed nothing for before. For a song without any cover that load fails,
  quickly once memory knows (§13.8.4), and Media3 logs it.
- Only the playing item: the queue's items stay without artwork (a URI each would change every item of a queue of 20 000
  at each new generation, and no platform queue is published, playback.md §2.3).
- When own covers change, the session looks again (§13.6), and its listeners hear the new URI even when the picture
  stays the same. After other changes of the generation the playing song's URI is new at its next change; until then
  its old URI serves the current cover anyway.

#### 13.8.7 Start

- Nothing at start or in the first sync: the provider's `onCreate` does nothing, and the cover loader, the numbers of
  keys and the version come into being with the first URI or the first open.
- Android publishes content providers before the application's own start has run, so an open from a controller that
  started PiPlayer's process waits (off the binder thread, at most 10 seconds) until the application has set the library
  up.

#### 13.8.8 Checks

JVM tests: the URI of each kind and its parsing back, malformed URIs and other authorities refused, the number of a key
stable within a process and refused from another one, the version rising with the generation and keeping the length,
the length bound; the access rule (own uid, trusted, audio permission, anyone else refused); the limit of covers in
flight, in all and for one caller; the loader's encoded cover: a disk hit served without decoding or reading a source,
a disk entry that is no JPEG loaded again, a miss read once and stored, no picture, a cover memory knows to be none, a plan that fails, a
picture that cannot be encoded, a load that takes too long, the time counted from the turn on, a reader gone before
the turn; a change of the hidden files empties memory; the length of a URI known without building it, a salted song URI.

Instrumented tests (API 30 and 36): a URI from the tree opened through the content resolver as a controller does gives
a JPEG of the album's own cover at 512 px, also for its songs and its artist, and the shell (another uid) reads it as
the rule decides for it; a caller that may not read music is refused, also when it claims PiPlayer's package; a write
mode is refused; a cover without a picture fails to open; browse results of a Media3 browser and of a platform browser
carry cover URIs and no artwork data or bitmaps, and so do search results; after an own cover changes, the tree gives
a new URI that serves the new picture, and the playing song's URI changes through the service; the playing song's
session metadata carries its URI next to its picture (an added entry its song's, an opened file none), the URI changes
with the picture shown, the platform session gets the song's cover from the loader, its listeners hear a new URI, and the same
again is no news; the provider is the only exported component besides the activity, the service and Media3's; a
reader that never reads, one that reads a page now and then, and one that has gone do not keep the writer, and one that
takes nothing does not hold up a second reader on the same thread; a caller over its share of open covers is refused
while another is served; a search again after a new own cover gives the new URI; the weight of an item with a cover URI
is at least its parcel.

## 14. First launch, empty states and open-source licences (M2a step 14)

### 14.1 First launch and empty states

- **Onboarding.** On a launch without the audio permission, before onboarding is done on this device, the app shows one
  screen instead of the library: the app's name, a few lines on what PiPlayer is and why it needs access to the audio
  files (only audio files are read, also on Android 11 and 12, whose dialog asks for "photos and media"), and an
  "Allow" button that brings up the system dialog (playback.md §2.2). Whatever the answer, onboarding is
  then done and the library screen follows at once: with the permission it starts the first sync and shows its
  progress, without it the library shows its permission card. Library folders and the theme stay in Settings; onboarding
  asks nothing else. The system back gesture on the onboarding screen leaves the app, as on any first screen.
- Onboarding is done once the system dialog it opened has answered, or as soon as the app holds the permission (granted
  in the system settings, by a restore, or by a test), so a phone that already gave access never sees it. The flag
  lives in the `device_state` file (§3.2), which is not backed up: a new phone shows onboarding again, as it asks for
  the permission again.
- A file opened from another app (playback.md §5) plays without the permission. Onboarding keeps the library's mini
  player and messages for it, so Now Playing opens from there as it does over the library.
- **Empty states.** Each library tab shows one of these instead of an empty list:
    - **No permission:** the permission card of playback.md §2.2, with "Allow access", or, once the system no longer
      shows its dialog, "Open settings" (the app's details screen) and "Try again".
    - **Scanning:** while the library is not ready (§1.3: no sync has finished in this process and the database shows
      none from an earlier one) for more than half a second, "Looking for music on this device" over an indeterminate
      progress bar. A later launch finds its earlier sync as soon as its first sync starts, a moment after the screen
      appears; the half second keeps that moment from showing the scan. The tag pass that follows has its own progress line over the list
      (§5.4).
    - **No music found:** when the library is ready and the tab's list is empty without a search: a title, a line on
      where PiPlayer looks (the music files in the device's storage, minus the hidden kinds and excluded folders of §3)
      and a "Settings" button that opens PiPlayer's settings. With a search the tab says that nothing was found, as
      before.

### 14.2 The licence list

- The licence list names every component the APK contains: each module of the variant's runtime classpath (AndroidX,
  Media3, Kotlin and kotlinx, OkHttp and Okio, Guava's parts, reorderable and the rest) with its version and licence,
  and the native components of `THIRD_PARTY_NOTICES.md` (TagLib, utfcpp, Chromaprint, KissFFT, speexdsp, LLVM libc++).
- It is written while the app is built, by an own Gradle task in `buildSrc` (`collect<Variant>DependencyLicenses`), with
  no new library: the task takes the resolved runtime classpath of the variant (group, name and version of every module
  in its graph, BOMs and Kotlin Multiplatform root modules included), fetches each module's POM, and takes the
  `<licenses>` of the POM or, when it has none, of its nearest parent POM, up to four levels up (Guava's parts have
  their licence in `guava-parent`). A configuration keeps one version of each module, so parents in two versions are
  fetched separately.
- The POMs are found while Gradle plans the task graph, since a parent level is known only from the level below. So a
  configuration cache miss (a changed build script, a new worktree, every CI run) resolves the runtime classpath and the
  POMs before any task runs, and Gradle notes that the classpath was resolved during configuration time; after the
  first build the POMs come from Gradle's cache. A run that reuses the configuration cache does none of this.
- Each POM licence is mapped by its name or URL to a licence kind the build knows: Apache License 2.0, MIT and BSD
  3-Clause so far. When the name and the URL disagree (a name of another licence with an Apache URL), the licence is
  unknown. The app ships one text of each kind it uses, from `app/licenses/<SPDX id>.txt`. The MIT and BSD texts
  ask for "the above copyright notice", which a generic text cannot hold, so each module under them has its notice in
  the build script, taken from the module's own licence file (checker-qual; AndroidX's copy of Protocol Buffers).
- The build fails, naming the module, when a module has no POM licence (itself or a parent), when its licence maps to
  no kind, or when its kind needs a notice that is not given. So a new dependency cannot reach the APK unlisted: adding
  it means adding its licence kind, text or notice when the build does not know them.
- The native components come from a list in `app/build.gradle.kts` with their licences and their own licence files,
  which `:nativelib` already puts into the assets under `licenses/` (with their copyright lines). The same list names
  what Maven modules carry under a licence of their own: SQLite in `androidx.sqlite:sqlite-bundled` (public domain) and
  the Public Suffix List in OkHttp's assets (MPL 2.0), with their texts in the app's own assets. The list ships in a
  processed form, so its entry also says where its Source Code Form is (MPL 2.0 §3.2(a)).
- Output, in the variant's assets: `licenses/dependencies.json` (the modules sorted by coordinates, the native
  components, and the kinds with the asset path of their texts) and `licenses/kinds/<SPDX id>.txt`. Debug builds list
  their own runtime classpath, which has the debug-only tooling modules as well.

### 14.3 The licences screen

- Settings has an About section with the app's version and "Third-party licences". The licences screen lists the
  modules, one row each with `group:name`, version and licence, then the native components with theirs. A row opens
  the licence: the module's copyright notice when it has one, then the kind's text; for a native component, its own
  licence files one after another.
- The list and texts are read from the assets off the main thread; a missing or unreadable list shows a line that the
  list could not be read instead of failing.

### 14.4 Checks

JVM tests: onboarding shows only without the permission and before it is done; the licence list read by the app
parses, holds every module whose files the debug APK packages (a second task lists them from the packaged artifacts,
not from the graph the list walks, so that a module the walk misses fails the test; BOMs and Kotlin Multiplatform root
modules have no files, so the list may hold more), each with a known kind whose text is in the assets, each MIT or BSD
module with a notice, and every component of `THIRD_PARTY_NOTICES.md` and nothing else. A module without a known
licence or notice already fails the build at the list task.
Instrumented tests: the onboarding screen and its "Allow" button; the gate shows the library once the dialog answered,
and never with the permission; onboarding keeps the mini player of an opened file; the empty states for no permission,
scanning and no music, and "No music found" on every tab of a library with no songs; Settings opens the licences screen, which lists a Media3 module and TagLib, and opens a licence text; every
text the list names opens from the assets.

## 15. Favorites, album references and play statistics (M2b: PIM-43, PIM-66, PIM-49)

The tables are in TI §10.2 and the mirror in TI §10.1 and §10.3; how a play is counted from the player is in
playback.md §11.

### 15.1 What `user.db` version 4 adds

- `favorite(identity_id, added_at)`: a favorite song, by its track identity (§8.1).
- `favorite_album(album_key, release_mbid, added_at)`: a favorite album, by its album key (§6.2), keyed by it. An album
  with a release ID has the key `mbid:<release ID>`, and then `release_mbid` holds the same ID as a 16-byte blob; other
  albums are found by their normalized title and album artist within their folder, as the key says.
- `album_member(album_key, identity_id)`: the identities seen on an album that a favorite or an own cover refers to
  (§15.3).
- `play_event(identity_id, started_at, listened_ms)`, keyed by the identity and the start (version 6 keys it by the
  start and the identity, without row IDs, §15.7), and `play_stats(identity_id, play_count, listened_ms,
  last_played_at)` (§15.5), to which version 6 adds the folded listening outcomes (§15.7).
- `user_meta.rules_counter` (§3.1).
- Version 3 migrates by an automatic migration with the exported schema `4.json`, which then copies `change_counter`
  into `rules_counter`; a test runs it on a database of version 3 with rows.

### 15.2 Favorites

- A favorite toggle (a heart) sits on Now Playing, at the right of its top row before the queue button, and the song
  menu of every list has "Add to favorites" or "Remove from favorites". The album page's top bar has the same toggle for
  the album. Each toggle is labelled "Favorite" and states on or off (playback.md §3.8).
- A song becomes a favorite through its track identity, so it stays one through renames, moves, a new media index and a
  rebuild of the library, as an own cover does (§13.2). A song gets an identity once the tag pass has read it; until
  then the toggle says that the song's tags are still being read and changes nothing. A file opened from another app
  has no identity, and Now Playing shows no toggle for it.
- Byte-identical copies share one identity (§8.1), so they are favorites together.
- An album becomes a favorite by its album key. The Albums tab has a "Favorites" filter chip above its list or grid;
  on, the tab shows only favorite albums, with the same sort, search, list or grid. The choice lasts while the app runs
  and is not saved. With no favorite album it says "No favorite albums".
- Every change of a favorite raises the change counter of §3.1 in the same transaction, and the mirror (§15.4) brings it
  into the library database. Now Playing, the song menu and the album page read the user database itself, so they show
  a change at once; lists read the mirror.

### 15.3 When an album's key changes

The owner's decision of 14.11.2026: the album's references follow its tracks.

- An own album cover (§13.2) and a favorite album refer to an album key. The key changes when the tag pass finds a
  release ID, when the album's folder moves, or when the album or album artist tags change.
- Members: while a referenced key names an album (a file of the library database has it as its album key, hidden or
  not), every full mirror run records the identities of its files in `album_member`. Members are only added: a member
  stays when its file leaves the album, so that an album that leaves its key in steps is judged by all its tracks.
  Members of a key that nothing refers to any more go, and so do members whose identity is deleted (§8.1). Files the
  tag pass has not read yet have no identity and are no members; a reference made before the album's tags are read can
  follow only once they are.
- A move: the references of a referenced key move to the key that holds more than half of its present members, when
  that is another key. A member is present when a file of the library holds its identity's key; the album key of that
  file counts for it (an identity with copies in several albums counts for each), and a member still on the old key
  counts for the old key. Members that are gone count for nothing. So a retag that reaches most of an album's files (a
  release ID written into 11 of its 12 files) or a move of most of them to another folder takes the references along,
  also while the rest still names the old key.
- No move: while more than half of the present members are still on the old key, on a tie (half of them left behind,
  or a split into two halves), or when no key holds more than half (a split into three), the references stay where
  they are, and every later run looks again. While the old key names no album its references apply to nothing; a key
  that comes back has its references back with it.
- A merge: when several old keys move to one new key, or the new key already has references, a favorite stays one, with
  the earliest `added_at`; of the own covers the one set last (`set_at`) wins and the others are deleted with their
  copies. The members of the old keys join the new key's.
- It runs in the full mirror run of §15.4, after a sync, an attach pass or a run of the tag pass, never when a list is
  read. Moving a favorite raises the change counter; moving a cover does not, as setting one does not (§13.2).
- The covers move first, then the favorites and the members of the old keys in one transaction of the user database.
  If the cover move fails or the process dies in between, the old key keeps its members, so the next run finds the
  same move again and finishes it; a cover already moved is not moved twice.

### 15.4 The mirror

- The library database holds the mirrored user fields in two tables beside `track_display` (TI §10.1):
  `track_mirror(file_id, favorite, play_count, last_played_at)`, a row only for a file whose identity is a favorite or
  has plays, and `album_mirror(album_key)`, one row per favorite album. They are kept apart from `track_display`, which
  the sync, the tag pass and a new display version write whole, so that none of those writes has to carry the user
  fields over and the first sync does no more work than before. The library database's version goes to 10.
- A full run reads the favorites, favorite albums, plays and members of the user database, moves album references
  (§15.3), records members, and writes both tables anew in one transaction of the library database while no sync
  writes; files are matched by the content key of their identity. It runs when the library starts, after every change
  of the change counter, after every attach pass (§8.2) and after a change of the own covers; requests during a run
  collapse into one more run. It is cheap: a few thousand rows at most. It compares no counters and always runs when
  asked: before the first sync no file is known and a request does nothing, so the first full run of each process comes
  after the first attach pass, which asks for it. The flows of the user database's counters ask only when a counter
  really changes: Room reads them again on every write to `user_meta`, also when the value stays.
- A partial run after each batch of the tag pass writes the rows of the batch's files from the values of the last full
  run, so that after a rebuild or a deletion of the library database favorites and counts come back as the tag pass
  brings the keys back, not only when its run ends.
- Lists that need the fields join these tables: the Albums tab's filter (§15.2), and the smart lists Favorites, Recently
  played and Most played (§17).

### 15.5 Play statistics

- How a play is counted is in playback.md §11. A counted play writes one `play_event` row with the identity, the time
  the playback started (wall clock) and the time listened so far, and raises the change counter. When the playback ends
  its listened time is updated without raising the counter, because nothing of it is mirrored.
- A song's play count is its `play_stats.play_count` plus its events, its last played time the latest start of either.
  A `play_stats` row whose `play_count` is 0 holds only folded listening outcomes (§15.7): the plays, the lists, the
  song details and the mirror read only rows with a play.
- Events older than 90 days are folded into `play_stats` (count, listened time, latest start) by the first full mirror
  run of each process; the mirrored values do not change, so the counter does not go up.
- Plays of a file without an identity (its tags not read yet, or a file opened from another app) are not recorded.

### 15.6 Checks

JVM tests: the move, split, tie, merge, no-op and partial cases of §15.3 on tables of members and files, also a
majority that moved while the rest still names the old key and members on the old key that keep a new key from a
majority; a counter's flow asking only on a change; the counting of
playback.md §11 (half, 4 minutes, 30 s, pauses, seeks, a new playback, repeat-one, an unknown length, a resumed
playback); the listened time in the saved snapshot.

Instrumented tests on the API 30 emulator:

- `user.db` from version 3 to 4 with rows of version 3 (`MigrationTestHelper`), the counters copied.
- The mirror on the real databases: favorites, favorite albums, play counts and last played times written and cleared,
  copies of one key, a favorite that does not make the sync apply the rules again; the references of §15.3 through the
  real sync for a moved folder (move), two of three files moved with one left behind (move), a folder split in two
  (no move), two albums merged by one release ID (merge), an album left alone (no-op) and a cover move that fails
  (finished by the next run).
- Through the real library: favorites, favorite albums and play counts survive an index rebuild with new IDs and a
  deletion of the library database, coming back as the keys come back.
- The counting of playback.md §11 on a real player with a test clock, and the service's recorder writing a library
  song's play by its identity (opened files and songs without one not at all) and ending its writer when closed.
- On the screen: the toggle on Now Playing and in the song menu, on the album page, and the Favorites chip of the
  Albums tab.

### 15.7 Listening outcomes (M3, PIM-89)

How the service decides the outcome of a listening is in playback.md §12. The history is kept for recommendations over
the user's own library after 1.0; in M3 no screen shows it, and it never leaves the device.

- `user.db` version 6 adds `listen_event(started_at, identity_id, listened_ms, duration_ms, outcome)`: one row per
  listening that ended with an outcome in the last 90 days, keyed by the start (wall clock) and the identity, without row
  IDs. `listened_ms` is the listened time, `duration_ms` the song's length or empty when it was not known, and `outcome`
  1 for an early skip, 2 for a late skip and 3 for listened to the end. The key starts with the time, so rows go in at
  the end of the table and the fold takes them from its front; the table has no other index.
- Version 6 adds `early_skips`, `late_skips` and `finished` to `play_stats`, 0 for the rows already there: the
  listenings older than 90 days, folded per identity, how many ended in each outcome. An identity that has folded
  listenings but no folded play has a row with `play_count` 0, `listened_ms` 0 and no `last_played_at`, which the plays
  do not read (§15.5). The listened time of the folded listenings and their latest start are not kept: the events of 90
  days have them, and the counts are what recommendations weigh over a longer time.
- An outcome writes one row; a second outcome for the same identity and start is ignored, so a playback keeps its first
  (playback.md §12.3). The writer checks the identity in its write transaction as a play does (§8.1), and with none it
  writes nothing.
- Events older than 90 days are folded into `play_stats` in the same transaction that folds the play events (§15.5),
  by the first full mirror run of each process.
- Nothing of it is mirrored into the library database, so its writes and its fold do not raise the change counter
  (§3.1).
- Listening outcomes are not user data that keeps an identity (§8.1): with every song ever heard kept for good,
  `track_identity` and the folded counts would grow with every file the user once previewed and deleted. So the attach
  pass does not count them among the identities that hold data: an identity that only listening outcomes refer to is
  deleted after 30 days missing, as one without user data, and its events and its counts row (one with `play_count` 0)
  go in the same transaction. A row with a play keeps its identity as before.
- For the same reason they never block a takeover (§8.2 steps 4 and 5): when a missing identity takes over the file of
  a new identity, the new identity's events become the missing identity's (an event whose identity and start the
  missing identity has already is dropped) and its folded counts are added to the missing identity's, in the takeover's
  transaction.
- Version 6 also keys `play_event` by the start and the identity, without row IDs, and drops its index on the start, so
  that the play events take a third of the room they did: the fold and the writes find their rows by the start, and
  the counts per identity read the whole table, as they did before.
- Both tables are in `user.db`, which backups and transfers take whole (§3.3); the backup rules need no change.
- Size: 100 listenings a day give about 9 000 events in 90 days, about 0.24 MB; the folded counts of 15 000 identities
  add about 0.11 MB to `play_stats`, and the new key of `play_event` saves about 0.16 MB of 90 days of plays. The size
  budget of `user.db` counts them (TI §10.2).

Checks. JVM tests: the outcome rule of playback.md §12.7. Instrumented tests: `user.db` version 5 migrates to 6 with
`listen_event` empty, `play_stats` rows keeping their values with all counts 0, and `play_event` keeping its rows under
its new key without row IDs (TI §11.2); an outcome written by its identity, a second outcome of the same playback
ignored, one without an identity not written, nothing raising the change counter; the fold of events older than 90
days into the counts of `play_stats` (and of newer ones not), adding to the counts already there and making a row with
`play_count` 0 for an identity without a play, which the plays, the lists, the song details and the mirror do not read;
listening outcomes not counted among the identities that hold data; an identity with only listening outcomes deleted
after 30 days missing together with them, and a takeover moving them to the missing identity (§8.6); and the tracker
and the service of playback.md §12.7.

## 16. Playlists (M2b: PIM-31)

The tables are in TI §10.2, the re-attachment step of playlist hints in TI §3.1 and the queue request in playback.md
§2.3. The owner left the open choices to the recommendations (14.11.2026); they are marked "decision".

### 16.1 What `user.db` version 5 adds

- `playlist(id, name, created_at, updated_at)`: a playlist. Its name is trimmed and must not be blank; two playlists may
  have the same name (decision). `updated_at` changes with every change of its name or entries.
- `playlist_entry(id, playlist_id, position, identity_id, hint_volume_name, hint_relative_path, hint_display_name,
  hint_duration_ms, hint_content_key, hint_recording_mbid, hint_title, hint_artist)`: an entry. Positions run from 0
  without gaps; every change keeps them so in one transaction. The row ID keeps an entry apart from another of the same
  song: the same song may stand in one playlist more than once (decision). `hint_title` and `hint_artist` (beyond TI's
  first sketch) give an entry without a file something to show and to export.
- No foreign keys: deleting a playlist deletes its entries in the same transaction.
- Version 4 migrates by an automatic migration with the exported schema `5.json`; a test runs it on a database of
  version 4 with rows.
- Playlist writes do not raise the change counter of §3.1: nothing of a playlist is mirrored (§16.5).

### 16.2 How an entry finds its file

Decision: an entry never points at a file. It refers to a track identity (§8.1), or, while it has none, only to its hints.

- An entry made from a song of the library takes the song's identity when it has one, and in any case the file's place,
  length and content key as hints, and the identity's recording MBID. A song whose tags are not read yet has no identity;
  its entry is made with the hints alone and gets the identity later (below), so adding never waits for the tag pass.
  Such an entry keeps no length hint (decision): the index's length before the tag pass can be far off for a VBR MP3
  without a header (§3.5), so its place alone names it until it is linked.
- An entry with an identity plays the first available location of that identity (TI §3.1): the file at the identity's
  hinted place, else the one at the entry's hinted place, else the copy with the lowest file ID. Nothing weaker: while no
  file holds the identity's key, the entry is unavailable, even when another file lies at its old place.
- An entry without an identity plays the file that holds its hinted content key, else the file at its hinted place,
  whatever its length. Decision: a place names its file at any length, here, in linking and in the import (§16.6); only a
  display name and a recording MBID need the length. The length of such an entry comes from `#EXTINF` in whole seconds,
  often written by another player, or from the index before the tag pass, which can be far off for a VBR MP3 (§3.5), so
  it must not keep the file that lies exactly where the entry points from playing.
- Available means a file of the library database: the hidden kinds and short files of §3.5 play from a playlist, since
  the user put them there; files of excluded folders (§3.4) do not.
- An unavailable entry stays in its playlist in its place, shown as "Not in the library", and is skipped when the
  playlist plays. It comes back when a matching file appears:
    - by the identity's own re-attachment (key, place with length, MBID, fingerprint), which favorites share;
    - by step 5 of TI §3.1: a missing identity that entries refer to takes the key of the one new file that
      matches one of their hints by place and length, by display name (ignoring case) and length, or by recording MBID
      and length, when exactly one such file exists and no other missing identity could take it. It runs in the attach
      pass after step 4 (§8.2), so it takes over the file from the identity the pass gave it, as step 4 does: only a file
      whose identity holds no user data and was made since the missing identity went missing, which is then deleted.
      Byte-identical copies count as one file. Decision (PIM-31): a hint is matched against every copy of a key, so
      two missing identities whose hints name different copies of one key compete for it and neither takes it, and the
      copy taken over (whose place the identity's hints then name) is the one at a hinted place, else the lowest file
      ID among the copies the hints name;
    - an entry without an identity is linked by every attach pass to the identity of the file its hints name, in this
      order: the content key, the place, the place ignoring case, the display name ignoring case with the length (any
      length when the hint has none), the recording MBID with the length. A name that several files carry goes to the one whose
      folder path ends most like the hinted one, then to the lowest file ID, the rule of the import (§16.6). Linking
      writes only `identity_id`.
- Identities that entries refer to hold user data: they are never deleted (§8.1).

### 16.3 Screens

- The Playlists tab comes after Artists (§19.2). "New playlist" and "Import" appear above the manual and smart sections.
  Manual playlists appear first by default, in name order until reordered. The section menu moves either section above
  or below the other, and a playlist menu can move its row within the section. The order is saved in settings.
  The top bar's search filters the names in both sections, and its sort menu can switch between a list and a grid.
  With no manual playlists the tab says "No playlists yet".
- "New playlist" and "Rename" open a dialog with a name field; its confirm button stays off while the name is blank.
- A playlist row's menu has "Play", "Play next", "Add to queue", "Rename", "Export" and "Delete". Decision: "Delete" asks
  for a confirmation that names the playlist and says that its songs stay in the library; there is no undo.
- A tap opens the playlist page: the top bar with back, the name and a menu with "Play next", "Add to queue", "Rename",
  "Export" and "Delete"; under it the number of songs (and of those not in the library), "Play", and the entries in their
  order. A tap on an available entry plays the playlist's available entries from it; a tap on an unavailable one says that
  the song is not in the library now. Each row has a drag handle, and a menu with the track menu of its song (playback.md §9.1), then
  "Move up", "Move down" and "Remove from playlist"; "Move up" and "Move down" are also the row's accessibility actions, so TalkBack
  and switch access reorder without dragging. Decision: each goes one place from where the entry stands in the database,
  so two sent before the page shows the first move it two places; an entry at an end does not move, and only a write that
  fails says "The playlist could not be changed". Removing says so with "Undo", which puts the entry back in its place. The
  page has no sort and no search: the playlist's order is the user's. A playlist deleted while its page is open closes
  the page; a page opened for a playlist that is gone says so.
- Since M2b entries can be selected (§20): while selecting, rows have no drag handle and no "Move up" or "Move down"
  action, and the selection menu has "Remove from playlist" for the selected entries, with one "Undo" for all of them.
- "Add to playlist" is in the song menu after "Add to queue", and in the menus of album, artist and folder rows and page
  top bars. It opens a chooser with "New playlist" first and the playlists by name; the songs go to the end of the chosen
  playlist, an album's by disc and track, an artist's and a folder's (with its subfolders) in the sort kept for their kind,
  as "Add to queue" takes them (playback.md §9.1). A message says "Added to <name>", with the number for more than one song.
- The page reads its entries again when they change, after a sync that changed the library, a change of the hidden
  files, a batch of the tag pass, an attach pass and, since M3, a run of the decision mirror that changed decided values
  (§3.5), so a decision shows its title and artist on the page at once.
- A playlist of 5 000 entries scrolls and reorders without reading on the main thread: the page reads and resolves
  entries on a background thread, a drag moves the row in memory, and the move is written when it is dropped, in one
  transaction off the main thread.

### 16.4 Playing

- A playlist plays through a compact request of the list `playlist` (`q2/playlist?key=<playlist ID>&sort=position...`,
  playback.md §2.3) whose songs are its available entries in order. The request's start row picks the tapped copy of a
  song that stands more than once.
- The sort `position` belongs to playlists; a list of the library asked for it takes the order its files came into the
  library (their file IDs), so that every sort keeps an exact reverse (§6.3).
- The list of a playlist is not kept between reads (§6.4): every request reads the playlist as it is, since an edit does
  not change the library's revision.
- A saved queue of a playlist restores the playlist as it is then, like every list (playback.md §4); one deleted since
  keeps only its added and opened entries, like a list whose songs are all gone.

### 16.5 The library database

- Decision: nothing of playlists is mirrored into the library database. The playlist page and the queue resolve entries
  by content key and place against `audio_file` and `track_display`, with one query of each kind for a whole playlist (a
  JSON parameter, as the mirror of §15.4 uses), and no list of the library tabs needs playlist membership. The library
  database's version stays 10.
- So playlists survive a media index rebuild, moves and renames, a rebuild of the library and a deletion of the library
  database: their entries refer to identities and hints of the user database, which come back with the keys.

### 16.6 M3U8 import and export

- In 1.0 both go through the system file picker (TI §7.3): export with `ACTION_CREATE_DOCUMENT` (suggested name
  `<name>.m3u8`, type `audio/x-mpegurl`), import with `ACTION_OPEN_DOCUMENT` for the playlist types and the generic types
  that providers give `.m3u8` and `.m3u` files.
- Export writes UTF-8 without a byte order mark: `#EXTM3U`, then per entry `#EXTINF:<seconds>,<artist> - <title>` (the
  length rounded to the nearest second, `-1` when unknown, the title alone without an artist) and the file's path.
  Decision: paths are absolute (`/storage/emulated/0/Music/...`: the volume's directory from the system's storage
  volumes, `/storage/<volume>/` for a volume that is not attached). A document from the picker does not reliably have a
  path to be relative to, and absolute paths round-trip on the same device; relative paths are read on import. An
  unavailable entry is written from its hints: the identity's last place, else the entry's.
- Import reads UTF-8, with or without a byte order mark. A file that is not valid UTF-8 (an old `.m3u`) is decoded as
  the tags are (§5.7): in the manual legacy encoding when one is chosen, otherwise Windows-1251 for Cyrillic text under a
  Cyrillic language and Latin-1 else. The name is the `#PLAYLIST:` line, else the document's name without its extension.
- Each line that is not a comment names a file: an absolute path, a `file://` URI, a path relative to the playlist's
  folder (when the picker's document names one, as documents of the system's storage provider do), or a Windows path, of
  which only the name counts. Lines with another scheme (`http://`, streams) are dropped and counted as not found.
- A line goes to a file of the library: the same place, then the same place ignoring case, then the same display name
  ignoring case with a length within 1 s of `#EXTINF` (any length when it gives none); a name that several files carry
  goes to the one whose folder path ends most like the line's, then to the lowest file ID. A found file makes an entry as
  a song added from the library does (§16.2). Decision: a line that finds nothing is kept as an unavailable entry with
  its hints (place, name, length, title and artist from `#EXTINF`), so that the song comes back when its file appears.
- A message says how many songs were found: "Imported <name>: 12 of 15 songs found".

### 16.7 Checks

JVM tests: step 5 of re-attachment and the linking of entries without an identity (each hint, a hint that two files or
two identities match, a hint naming any copy of a key, two identities hinting different copies of one key, the copy at
the hinted place taken over, the order of the tiers, the path-suffix choice); a takeover checked again against the
identities and user data of its write transaction; the resolution of entries to files (the identity's
hinted copy first, no place guess for an entry with an identity, the hint key and then the place for one without); M3U8
parsing (byte order mark, CRLF, comments, `#EXTINF` with and without an artist or length, `#PLAYLIST`, `file://`,
Windows and relative paths, streams) and writing, the legacy decoding of a Windows-1251 `.m3u`, the paths of volumes; the
matching of lines; the queue request of the list `playlist` and the start row of a song that stands twice.

Instrumented tests on the API 30 emulator:

- `user.db` from version 4 to 5 with rows of version 4 (`MigrationTestHelper`).
- The playlists on the real user database: create, rename, delete with the entries, add with duplicates, remove and put
  back, moves with positions kept without gaps, blank names refused, no change counter raised.
- Through the real library: entries resolve after a file moves, is renamed, after an index rebuild with new IDs, after a
  rebuild of the library and after a deletion of the library database; an entry of a deleted file is unavailable and
  comes back with the file; an entry added before the tag pass read its song plays and is linked once the song has an
  identity; an imported line that found nothing comes back when its file appears; an export imported again on the same
  device gives the same songs; a legacy `.m3u` reads.
- On the screen: create, rename and delete with the confirmation; "Add to playlist" from the song menu with "New
  playlist" and from an album's menu; the page plays from an entry, moves entries with the accessibility actions, removes
  one and puts it back with "Undo", and closes when its playlist is deleted from its menu; a playlist of 5 000 entries
  scrolls to its end and moves its last entry.

## 17. Smart lists (M2b: PIM-37)

Five lists that PiPlayer fills by itself: Favorites, Recently added, Recently played, Most played and Songs missing
information. The reasons of the last one are in TI §1 ("Songs missing information and remembered decisions"), the
mirrored user fields in §15.4. The owner left the open choices to the recommendations (14.11.2026); they are marked
"decision".

### 17.1 What each list holds

Every smart list is a list of the library: it holds visible songs only (§3.5), each file once, and byte-identical copies
(§8.1) each as its own row.

- **Favorites**: the songs whose identity is a favorite (`track_mirror.favorite`, §15.2), all of them. It has the orders of
  the Songs tab (title, artist, album, length; reversible), kept for it alone, and the page's search.
- **Recently added**: decision: the newest 100 songs by the date the media index added them (`DATE_ADDED`, stored in
  `audio_file.date_added`), ties by the higher file ID. The newest 100 rather than the last 30 days, so that the list does
  not go empty in a library that has not changed for a month and never grows past a short scroll. A new media index gives
  its files new dates, so after the system rebuilds its index the list shows the files it happened to scan last.
- **Recently played**: decision: the 100 songs played last, by the latest start of a counted play (`last_played_at`), ties
  by more plays, then by the lower file ID.
- **Most played**: decision: the 100 songs with the most counted plays (`play_count`), ties by the later last play, then by
  the lower file ID. Only counted plays exist in the user database (playback.md §11.2), so a play skipped early never
  counts, here or in Recently played.
- The three lists of 100 have their own order, the sort `position` (§6.4); "Reverse order" reverses the same 100 songs, it
  does not pick the oldest or the least played. Their order is kept for each list on its own.
- **Songs missing information**: the songs whose reasons (TI §1, stored in `track_display.missing_info_reasons`) hold one
  of the reasons chosen on the page. It has the orders of the Songs tab, kept for it alone, and the page's search.
    - The tag pass's read decides the reasons. A file the pass has not tried yet has none and is not listed: the pass
      reads it soon, and until then the index fills an album without a tag with its folder's name.
    - Decision: a file the pass tried and could not read (`tag_failure` set and `tag_pass_at` not: TagLib does not know
      the format, the read failed or crashed, the file is marked unsafe, or it could not be opened or the device failed
      to read it) shows the index's values, so its reasons come from them until a read replaces them. For an unknown
      format, a failed read and an unsafe file that is for good, while the file and the reader stay the same; a crash, a
      file that could not be opened and a read the device failed (§5.3) are tried again in a later process, and the
      reasons count meanwhile, since the values shown lack what they say and the next try may fail the same way. The
      reasons are: "Title from the file name" when the index has no title or its title equals the display name without
      the extension (the level 4 case of TI §1), "No artist" when neither the index nor the file name gives one, "No album"
      when the index has none or gives the name of the file's folder, which is what it fills in for a file without an
      album tag, and always "No cover" and "No MusicBrainz ID", since no tag was read. The tag pass writes these reasons
      with the failure, and a sync that stores the file again with the same size and modification time keeps them; a
      later successful read replaces them. An album named like its folder is counted as missing on such a file; that is
      the price of judging a file whose tags cannot be read, and identification (M3) settles it.
    - Decision: the page has one filter chip per reason: "Title from the file name", "No artist", "No album", "No cover" and
      "No MusicBrainz ID". The first three are on by default; "No cover" and "No MusicBrainz ID" are off by default, as TI
      says of the MusicBrainz reason. A song is listed when it has at least one reason that is on. The choice lasts while
      the app runs and is not saved, as the Albums tab's Favorites chip (§15.2). With every chip off the list is empty and
      says so.
    - Each row shows, under its artist and length, those of its reasons that are on.
    - The reasons are judged on the merged values, as TI §1 says: an artist guessed from the file name (§1.2) is an
      artist, so it is no "No artist", while a title from the file name is a reason of its own.
    - Decision: "No cover" means no picture embedded in the file (`embedded_cover_present` from the tag pass) and no own
      cover of the song or of its album (§13.2). The probe of the album's system thumbnail that TI §1 adds (a folder image
      such as `cover.jpg`) comes later, with the batch over this list (M4a): it is a new background job of one thumbnail
      decode per album that would run after every tag pass. Until then folder images count as no cover, which is why the
      chip is off by default.
    - Keep as-is and Skip (TI §1) belong to identification: they come with M3, together with the
      `missing_info_decision` column (M2b has neither), and batches that include skipped songs come with M4a. A song
      kept as it is leaves the list and its number; a skipped song stays, with "Skipped" after its reasons in its row.
      In M3 the review of a single song makes them (TI §6, review screen A): "Identify" from the song's menu offers Keep
      as-is and Skip, with Undo until the next action, also when nothing was found.

### 17.2 Where they show

- "Smart lists" appears below the manual section by default (§16.3). Each smart list shows its number of songs and starts
  in the order of §17.1. A row can move within the section without changing how the smart list orders its songs.
  The top bar's search filters the names. For Songs missing information the number follows the chips.
- A tap opens the list's page: the top bar with back, the list's name, search and sort; under it the number of songs,
  "Play" and "Shuffle" (and for Songs missing information the chips); then the songs. Decision: while the page shows the
  first page of its list ahead of the whole list (§1.4), the number is not shown and "Shuffle" is off, since both stand
  for the whole list; "Play" works, as the first song is already there. A tap on a song plays the list as
  shown from that song. "Play" plays it from its first song, "Shuffle" turns shuffle on and plays it from a random song
  (playback.md §3.6). With no songs both are off, and the list says why: no favorites yet, nothing played yet, or nothing
  missing.
- The song rows have the song menu of every list.

### 17.3 Playing and the queue

- Each smart list is a list kind of its own in queue requests (§6.4): `favorites`, `added`, `recent`, `most` and `missing`,
  so that a tap names the list it plays. The first four have no key; `missing` has the chosen reasons as its key, a number
  from 1 to 31 (title 1, artist 2, album 4, cover 8, MusicBrainz ID 16), so that a restored queue lists the same reasons.
  A queue of Favorites, Recently added or Songs missing information is saved and restored after the process dies as that
  request, like every list (playback.md §4); a queue of Recently played or Most played becomes added entries (next item).
- Decision: Recently played and Most played change as their own queue plays: each counted play moves its song up. So
  their queue keeps the songs and order of the tap: the service makes it a queue of added entries with their track
  references (playback.md §9.4), saved in the queue file, rather than a request read again at a restore. A restore after
  the process died goes on with the songs not yet heard, and "Previous" goes back to the songs heard before. A file gone
  since is left out, as from any queue of added entries.
- The other smart lists change only by the user's own actions or the library, not by playing them, and their queues stay
  requests: a restored queue reads the list as it is then, so a favorite removed since is gone from Favorites.
- Decision: smart lists are read anew for every request and for every change and never kept between reads (§6.4), as a
  playlist's list is (§16.4): plays and favorites change them without changing the library's revision.
- Decision (PIM-64): the controller tree shows Favorites, Recently added, Recently played and Most played at the top of
  its node Playlists, in this order, each only while it holds a song (playback.md §10.1). Songs missing information stays
  out of the tree: it is a list to fix tags by, with chips the car has no room for.

### 17.4 Updates and the database

- A page and the counts read again after every sync that changed the library, after a change of the hidden files and
  after every run of the mirror (§15.4), which follows every change of favorites and plays, every attach pass (so after
  each sync and each run of the tag pass) and every change of own covers (the library asks the mirror on every new
  version of the own covers), and since M3 after every run of the decision mirror that changed decided values (§3.5),
  such as an identification or a Keep as-is that takes a song off Songs missing information. Reads run off the main
  thread. A read of the counts that fails shows no numbers and the
  next change reads them again.
- The library database's version goes to 11 (a rebuild with a new first sync, as every version does, §1.1):
  `audio_file.date_added` with an index on it, an index on `track_display.missing_info_reasons` and one on
  `track_mirror.favorite`.
- Each list's query walks an index (checked by `EXPLAIN QUERY PLAN`): Favorites starts from `track_mirror` by its
  favorite index, Recently played and Most played from `track_mirror` in the order of its index on `last_played_at` or
  `play_count`, Recently added from `audio_file` in the order of its index on `date_added`, and Songs missing information
  looks up `track_display` by its index on the reasons, one lookup for each stored set of reasons that holds a chosen one.
  The other tables are joined by their primary keys, so a list of 100 songs reads about its own rows, also in a library
  of 20 000 songs.
- The first sync reads and writes one more column (`date_added`) and builds the two new indexes of its tables after the
  rows (§1.3). Measured on the API 30 emulator with 20 000 files, whose first sync from a test index takes about 3.1 s:
  about 15 ms for each index, so about 30 ms in all, 1% of it. The index on the reasons holds only NULLs at that point;
  it is kept because Songs missing information and its count, read after every run of the mirror, would otherwise scan
  `track_display`.

### 17.5 Checks

JVM tests: the queue requests of the five lists (round trip, no key or a reasons key from 1 to 31, their default sorts);
the sets of stored reasons that hold a chosen reason.

Instrumented tests on the API 30 emulator:

- On a library database filled from a test index with the real mirror: each list's songs and order, the limit of 100 and
  its reverse, visible songs only, counts equal to the lists; the reasons of Songs missing information by chip, unread
  files left out, own covers of a song and of an album taking away "No cover", each row's reasons; the date added stored
  by the sync; the query plan of every list using its index.
- Through the service: a request of each list plays it from the tapped song, and a saved queue of a smart list comes back
  from its request after the process died; a queue of Recently played and of Most played whose current song is counted
  again before the process dies comes back with the order of the tap.
- The tag pass gives a file it could not read the reasons of its index values, and a sync that renames it keeps them.
- On the screen, the smart lists follow the manual playlists by default and show their numbers, which reflect new favorites.
  a page that plays from a row, "Play" and "Shuffle"; the chips of Songs missing information and the reasons of its rows;
  an own cover set from the app that takes a song off an open page of Songs missing information and lowers its number.

JVM tests also cover the reasons of a file the tag pass could not read, the page header (no number and no "Shuffle" on
the first page), and counts that come back after a failed read.

## 18. Track details (M2b: PIM-61)

What PiPlayer knows of one song, on a screen of its own. The track menu entry that opens it and the order of the menus
are in playback.md §9.1. The owner left the open choices to the recommendations (14.11.2026); they are marked "decision".

### 18.1 The screen

- Decision: "Details" opens a full screen route (`TrackDetailsRoute`, by file ID, or by URI for a file opened from another
  app), which comes in from the side like a page, with a top bar with back and the title "Details". From M3 the top bar
  also has an "Identify" action, which opens the review of the song or the opened file (TI §6). Not a sheet: the
  screen is long, M3 adds the source of each value and a per-field revert to it, and system back and predictive back work
  as on every page.
- Under the top bar a header shows the song's cover (§13.1, 96 dp), its title and its artist, then the sections in this
  order, each with a heading:
    1. **Song**: title, artist, album, album artist, track (with the total, "3 of 12"), disc (with the total), disc
       subtitle, date, original date, genre, composer, compilation, label, catalog number, barcode, ISRC, track gain and
       album gain (ReplayGain, with the peak).
    2. **Plays**: favorite (yes or no), play count and last played (§15.5).
    3. **File**: format (the container), codec, bitrate, sample rate, channels, bit depth (lossless codings), length,
       the media index's length, size, file name, folder, MIME type, the legacy encoding the tags were read in (§5.7),
       date added, modified, and while the tags are not read, the state of the tag pass.
    4. **Cover**: its source and its size in pixels (§18.3).
    5. **IDs**: the MusicBrainz recording, release, release group, track, artist and album artist IDs (§18.4).
- Decision: a value that is not known is left out, and so is a section left without rows; the screen never shows a list
  of "Unknown". Lists already say "Unknown artist", and M3's "Songs missing information" names what is missing. Three
  rows are values even at zero or no: the play count (0), the favorite (no) and the cover's source ("None").
- Decision: every value can be copied: a long press on its row puts the value as shown (for an ID, the bare ID) on the
  clipboard, and the row offers "Copy" to TalkBack. From Android 13 the system confirms a copy itself, so the screen
  says "Copied" only on older versions. Rows are text, not fields: selecting part of a value is not needed.
- Reading never blocks the main thread: the screen reads both databases and probes the cover on a background thread, and
  reads again after a sync that changed the library, a batch of the tag pass, an attach pass, a change that the mirror
  brings over (a favorite, a play, §15.4), a run of the decision mirror that changed decided values (TI §7.1), a change
  that loads the covers on screen again (the own covers, a decision, online lookups turned on or off, §13.3), a lazy
  Cover Art Archive load that outran the details' wait and found a picture (§18.3) and an action of the screen itself
  (§18.7), so that it follows the song while it is open. A song that left the library while its screen is open says so,
  with the way back.
- Decision: a read that fails (a database busy or failing for a moment) never says that the song left the library. The
  screen keeps the values it shows, or says "The details could not be read" when it shows none yet, and the next change
  reads again. The reads of a song of the library stop five seconds after the screen is no longer shown and start again
  when it comes back, so that it does not follow the library in the background; an opened file is read once (§18.5).
  The values kept on a failed read are the last ones the screen showed, also when the read is the first one after the
  screen comes back.
- Each row is a field with a value, kept apart from its label and its format. From M3 a row also carries the source of
  its value, whether a decision decides its field and whether the file changed it since; the header carries the
  metadata badge, and an Identification section and an Identification trace section follow the IDs (§18.7).

### 18.2 Values

- Values are merged values (TI §7.1), never raw tags, by the same precedence as `track_display`: title, artist, album,
  album artist, year, disc, track and length come from the resolver of the lists itself (`MergedValues`); the other
  fields follow the same rule per field: the file's tags once the tag pass has read the file, the media index's value
  before (composer, genre, year), and none from the file name except the title and the artist. Levels 1 and 2 (user edits
  and confirmed identifications) arrive with M3 and win there too.
- Before the tag pass has read the file the date row is the index's year, and the track and disc come from the index's
  track number, which holds the disc in its thousands.
- Lengths are shown to the millisecond (`3:25.412`, with hours when needed). The length row is the length the lists show
  (§7), with where it comes from: from the header, measured over all frames, from the header with FLAC's end not checked
  yet, from the media index, or TagLib's estimate. Decision: the media index's length gets a row of its own only when the
  length shown comes from elsewhere, so that the measured and the index's length can be compared; TagLib's estimate shows
  only when it is the length shown.
- The file name and the folder are those of `audio_file`, the folder with its volume ("Internal storage/Music/Ann/"), and
  the size in the unit that fits with the exact number of bytes. Modified is the file's modification time; date added is
  when PiPlayer first saw the song, its track identity's `created_at` (§8.1), so it survives moves, renames and a rebuild
  of the library. Decision: a song that has no identity yet (tags not read) shows no date added, rather than a time that
  would change after the tag pass.
- Plays and the favorite are read from the user database by the song's identity, not from the mirror, so that a play that
  just counted shows at once. A song without an identity has no plays and cannot be a favorite yet, so the section is left
  out.

### 18.3 Cover

- The source is the one the loader shows (§13.1). The details take the song's steps from the loader's own plan
  (`CoverPlan`, with the same index of saved covers), never from a copy of the order, and try them in that order, each
  as the loader does: the song's own
  cover and the album's own cover while their copy exists, the decided cover, shown as "Saved in PiPlayer", while its
  file is there and whole (TI §5.2), the picture embedded in the file (front cover first, as Media3 reads it), the system
  thumbnail, the lazy Cover Art Archive cover, shown as "Cover Art Archive", or "None" when only the placeholder shows
  (M3).
- The Cover Art Archive step is in the plan only while online lookups are on, as in the loader. The details ask the
  loader for that step alone at the header's size (96 dp in pixels, §18.1), so at the header's step: from its caches
  when they hold it, otherwise through the Cover Art Archive client, with its gate, limiter and failure entries
  (§13.3). Since it is the header's step and loads of the same image share one request (§13.3), opening the details
  sends at most the request the header's own cover sends, and nothing while online lookups are off; a read of the
  details while an earlier read's load still waits joins that load instead of sending another. Decision: the read
  waits for that load at most 3 seconds, and the other values wait with it, as they wait for the embedded picture's
  header; a load still waiting then (its turn at the limiter, a slow network) goes on and fills the caches, the source
  shows "None" meanwhile, and once that load finds a picture the details read again (§18.1) and find it; at most once
  per release in a process, so that a picture the caches do not keep cannot make the details read again and again. Showing the values first and the source
  later would need a second state of the screen for one row, for a wait that a cached cover never has.
- The size: for an own cover the width and height stored with it (§13.2); for a saved cover those of its `saved_cover`
  row, read from the image header when it was saved (none for WebP, TI §10.2); for an embedded picture the size of the
  picture read again from the file (only its header is decoded) and its size in bytes from the tag pass. Decision: the
  system thumbnail and the Cover Art Archive cover have no size row, because the details see only a scaled copy whose
  size says nothing about the original.
- `embedded_cover_width` and `embedded_cover_height` stay unwritten: the details read the picture when they are opened,
  and the tag pass and the first sync do no more work for it.

### 18.4 IDs

- The MusicBrainz IDs of the merged values, one row per ID (a track with two artists has two artist IDs). A tap on a row
  opens its page on musicbrainz.org (`https://musicbrainz.org/<recording|release|release-group|track|artist>/<ID>`) with
  an `ACTION_VIEW` intent; the row says "Open in MusicBrainz" to TalkBack. Without an app for the link a message says so.
  Decision: only a well-formed ID (36 characters of hex digits and hyphens) is a link; anything else that a tag holds is
  shown as text and can be copied, but opens nothing.
- The AcoustID is not stored in M2b; M3 adds its row at the end of the section, read from the decision (§18.7). ISRC is
  a value of the song section, not a link.

### 18.5 A file opened from another app

- Decision: a file opened from another app (playback.md §5) has no library row, so its details are read from the file
  itself when the screen opens: one read through `:tagger` (§4), counted against the file like any outside read (§4.4),
  gives its tags and technical data; the content provider gives its display name, size and MIME type. Values follow the
  same rule, with the file's tags as the only level and the display name as the last resort for the title. The cover is
  the picture embedded in the file. Decision: the header shows it too, read as the player reads it and decoded at the
  header's size, once per opening and with no `:tagger` call; without one the header shows the placeholder. The section of plays, the folder, date added, modified and the media index's length
  are left out; the length is TagLib's.
- When the read fails (`:tagger` crashed, timed out, the file is unsafe or can no longer be opened) the screen shows what
  the provider gives and says that the file could not be read. Decision: a file that can no longer be opened (deleted,
  its grant ended, its provider gone) costs no `:tagger` call; it is named by its provider, or by the last segment of its
  URI when the provider says nothing, has no size unless the provider gives one, and its cover is "None". It never says
  that the song is no longer in the library: it never was. A read costs at most one `:tagger` call per opening of the
  screen: the screen keeps what it read for as long as it is open, also when the app goes to the background and comes
  back, and never reads the file again. Nothing is stored, and the file is never added to the library.

### 18.6 Checks

JVM tests: the rows of a read and an unread file (the resolver's merged values, the index's values before the read and
none after, the file name as the title's last resort, media index placeholders left out), the length row with each source
and the index's length beside it, values left out when unknown and the rows kept at zero, the cover rows of each source,
the MusicBrainz links and malformed IDs, the rows of an opened file; the order of the track menu in every place; the
formats of lengths; the screen's reads: an opened file read once per opening also after the background, a song of the
library read again when shown again, a failed read keeping the values shown or saying so, a song that left the library.

Instrumented tests on the emulators: the details read from the real databases for an unread file, a read one with an
identity, a favorite, plays and date added, and each cover source (own song and album covers, saved in PiPlayer,
embedded, thumbnail, Cover Art Archive, none, with a probe for the pictures), the source always the one of the first
step of the loader's plan that has a picture, and no Cover Art Archive source while online lookups are off; a file not in the library; an opened file read through the real `:tagger` (technical data,
tags, the embedded picture's size), and one that can no longer be opened (the provider's name or the URI's last
segment, "The file could not be read"); the counts of failed reads used only inside the library's access; on the screen, "Details" from the song menu of the Songs tab, an album page, a
playlist page, a queue row and Now Playing's menu, a MusicBrainz row opening its page with `ACTION_VIEW`, a long press
copying a value, and for an opened file the embedded picture in the header and a file that can no longer be opened.

M3 (step 22, §18.7): JVM tests of the rows' sources from levels 1 to 5 with the provider of an identification, the
fields outside `track_display` from the decided values, an empty decided value, the revert and "changed in the file"
marks of a decided field only, the AcoustID row from the decision that wins the recording ID and never from the
fingerprint cache, the badge from `badge_state` with the winning identification's provider and confidence, the trace's
runs newest first with their outcomes and steps, and the screen's actions: one at a time, a read after each (also after
"Keep PiPlayer's value", which raises no version), a failed one changing nothing, a message's Undo tapped while another
action runs waiting for it, also when its caller is cancelled; a lazy Cover Art Archive load that
outran the wait and found a picture asking for a read. Compose tests on fake details: the sources under the values, the
revert with its Undo, "Keep PiPlayer's value" and "Use the file's value", "Undo identification", the reset of Keep as-is
and Skip, the trace, and the badge in the header (from tags opening the review, otherwise showing the Identification
section) and on Now Playing (from tags opening the review, otherwise the details), with their TalkBack labels.
Instrumented tests on the real databases: a song's details with an identification and an edit (values, sources and the
provider), a revert that lets the tags win again, a field flagged as changed in the file and cleared by "Keep
PiPlayer's value", which stays cleared when the tag pass compares the file again after an unrelated change, also for
the parts the lists do not show, "Undo identification", a Keep as-is and a Skip with their reset, the AcoustID row, the trace of a
song's content key and the badge state of its display row.

### 18.7 Sources, reverts and the identification (M3)

Decided in M3 step 22 by the recommendations (the owner's rule of 16.11 for M3).

- **Sources.** Each row of the Song and IDs sections says under its value where the value comes from, by the
  precedence of TI §7.1: "Edited in PiPlayer" (level 1), "Identified by MusicBrainz" (level 2, named by the provider
  stored with the decision, TI §10.2), "From the tags" (3), "From the media index" (4) or "From the file name" (5). The
  source is that of the part the row shows (the title, the artist's credit as printed, the track number, the recording
  ID, TI §10.2), from the same resolution of the parts that the lists use (`MergedValues.parts`, TI §7.1), so a row
  never shows one level's value with another's source. Levels 1 and 2 come from the song identity's decisions in the
  user database, resolved by the resolver that fills `decided_mirror` (TI §7.1), as plays are read there (§18.2), so a
  decision shows at once and the provider of each value is known. Genre, composer and the gains are not fields of the
  protected-fields list: their source is the tags once read, else the media index. The rows of plays, of the file and
  the cover's size have no source; the cover's source row has one only while the decided cover shows.
- **The fields `track_display` does not hold** (disc subtitle, date, original date, compilation, label, catalog number,
  barcode, ISRC, the totals and the IDs) come from the same parts: a decided field's values, else the tags once read,
  else the index (the year as the date). Labels, catalog numbers and ISRCs, which a decision stores as lists, are joined
  by "; ", as tags write a list. A decided compilation flag that is off shows "No", since it can be reverted; an off flag
  of the tags stays left out.
- **An empty decided value** (an edit that cleared a field, an identification whose release has no such value): when no
  lower level fills it, its row shows "Empty" with its source, the one exception to leaving unknown values out, so that
  its revert can be reached. The title and the artist are filled by the file name's guess as in the lists (TI §7.1):
  their row shows that guess with "From the file name" and still offers the revert, since the field is decided. A
  MusicBrainz IDs field decided empty shows one "Empty" row in place of the recording ID.
- **Per-field revert.** The first row of a field of the protected-fields list that a decision of level 1 or 2 decides
  offers "Revert to the file's value" (the IDs are one field, so only their first row offers it). It stores a
  `revert_field` decision for that field (TI §7.1, §10.2): the file's value wins again over every older decision, and the
  row's source follows. The screen then says "Reverted to the file's value" with Undo, which undoes that revert and
  brings the hidden values back.
- **Changed in the file.** The first row of a decided field that the tag pass flagged at this file's place for the
  decision that wins it (TI §7.1, `file_state.changed_in_file`) says "Changed in the file" and offers "Keep PiPlayer's
  value" and "Use the file's value". The first clears the flag and takes the file's present value as that place's new
  reference, taken from the same parts of the file's rows that the tag pass compares (TI §7.1); it changes no value,
  raises no counter and mirrors nothing, so the screen reads again by itself. The second
  is the per-field revert above. The details only read the flags; the comparison belongs to the tag pass.
- **Identification section**, after the IDs:
  - "Metadata": the badge's state (below);
  - while the track has an identification that is not undone, the newest by row ID, which "Undo identification" undoes
    (TI §7.1): its provider, its confidence as a percentage (a decision stores no runner-up, so no band is named), its
    reason (TI §4.1, formatted for the locale as on the review's card), when it was applied and when its values were
    fetched, and "Undo identification".
    Undoing it lets an older identification win again where no newer decision hides it; the screen says
    "Identification undone", and there is no redo (TI §7.1);
  - while the track has a Keep as-is or Skip that counts (TI §1): "Songs missing information" with "Kept as it is" or
    "Skipped", and "Reset", which undoes that decision, so an older one counts again or none does.
  Decisions belong to the song's identity: a song without one (its tags not read) offers no revert, choice, undo or
  reset, and its section shows only the badge.
- **AcoustID row.** The IDs section ends with the AcoustID track ID of the decision that wins the recording ID, when that
  decision stored one (`decision.acoustid_id`, TI §10.2), with "Identified by AcoustID" as its source. A tap opens
  `https://acoustid.org/track/<ID>` (only for a well-formed ID), which TalkBack reads as "Open in AcoustID", and a long
  press copies it. Decision: `fingerprint.acoustid_id` in the library database (TI §10.1) holds the best result of the
  last lookup as a cache for the next run, not a confirmed ID, so the details never show it: a song identified without
  the fingerprint, or only edited, has no AcoustID row.
- **Identification trace.** For a song of the library whose content key has rows in `identification_trace` (TI §10.1,
  the last three runs), a section "Identification trace" lists the runs newest first, each with its start (date and
  time), its outcome ("High confidence", "Medium confidence", "No match found", "No network" and the other outcomes of
  TI §6, with the service that left the run unavailable or stopped it), the retry time (date and time, since it may fall
  on another day) when the run reported one, and its steps in order, each with its stage, its provider, the last
  HTTP status, the number of results, the best score, its time and why it was skipped or failed. The trace holds only
  codes, numbers and times, never a file name or a message (TI §9), and the screen shows nothing else; a code this build
  does not know is shown as it is.
- **Metadata badge** (TI §6). The header shows it under the artist, from `track_display.badge_state` (TI §10.1): "From
  tags" (0), "Identified by MusicBrainz · 97% · Saved in PiPlayer" (1: the provider and confidence of the newest
  identification whose values win), "Edited · Saved in PiPlayer" (2). A tap opens the review (TI §6) while the values
  come from the file, and otherwise scrolls to the Identification section, where the result is. Now Playing shows the
  same badge for a song of the library under its album line, read for the current item's file again after a sync that
  changed the library, a batch of the tag pass (both write display rows) and every run of the decision mirror that
  changed decided values; a tap opens the review while the values come from the file, and the
  song's details otherwise. TalkBack reads "Metadata" with the state and the tap's label ("Identify" or "Show the
  identification"). A file opened from another app has no display row, so it shows no badge in M3.
- **Actions** run one at a time off the main thread: a tap while one runs does nothing. The Undo of a message, once
  tapped, is not such a tap: it waits for the action that runs, then runs, also when a newer message has replaced its
  own, so a tapped Undo is never lost. Each commits through
  `LibraryDecisions` (the user database first, then the mirror, TI §10.3), so lists, Now Playing and the session follow at
  once, and the screen reads again when it ends. One that cannot be done (the identity gone, a database error) says "The
  change could not be saved" and changes nothing: the values shown stay. A file opened from another app has none of them.

## 19. Genres and the Playlists category (M2b: PIM-64)

The Genres tab and the genre pages, the place of the Playlists tab (§16.3) among the tabs, and genres, playlists and the
smart lists (§17) in the controller tree (playback.md §10). The owner left the open choices to the recommendations
(14.11.2026); they are marked "decision".

### 19.1 The genres of a file

- A file's genres are those of its merged values (TI §7.1): every genre of its tags once the tag pass has read it
  (TagLib's values, split at ";" as the tag pass splits every list, §5.2), otherwise the media index's genre.
  Decision: the index's value is split the same way: at ";", each part trimmed, empty parts and parts that are the
  index's placeholder `<unknown>` dropped. A tagger that writes one field per format joins several genres with "; "
  (TI §7.5), and the index passes that field on as it is. A "/" never splits: "Hip-Hop/Rap" and "R&B/Soul" are one
  genre each. The tags' values are trimmed and blank ones dropped too.
- After the read the index no longer fills an empty genre, as for every field (§1.2): a file whose tags hold no genre
  has none, whatever the index says.
- A genre is one by its key, the name normalized as for search (TI §4.1), as an artist is (§6.2): "Rock" and "ROCK",
  "Hip-Hop" and "Hip Hop", "Электроника" and "электроника" are one genre. A name of punctuation alone keeps itself in
  lower case as its key. Two values of one file with the same key count once; the file keeps the order of its tags.
- A genre shows the lowest of its spellings in code point order (the artists' rule, so "Rock" before "rock").
- ID3 genre numbers: TagLib gives the names of ID3v1 genre numbers ("(17)" reads as "Rock"), so after the read such a
  genre is named. Decision: the index's value is not translated; a device whose index gives "(17)" shows that until the
  tag pass has read the file.
- `display_genre` holds them, one row per genre of a file, written by the one writer of `track_display` (TI §7.1) in the
  same transaction and chunks as `display_artist`: by the sync from the index's values, by the tag pass from the tags,
  and again whenever display rows are derived again (a new display version, another collation, text decoded again with
  another legacy encoding, §1.3, §5.7, §11.1). A file without a genre has no row.

### 19.2 The Genres tab

- Decision: the tabs are Songs, Albums, Artists, Playlists, Genres and Folders, in this order: the first three are the
  root of the controller tree and the last three its node "More" (playback.md §10.1), so the app and the car list the
  categories alike. This moves Playlists from after Folders (§16.3) and Folders to the end. The tab row scrolls (§6.1).
- Decision: the tab shown is kept by its name, not its place, so that a new tab never turns a kept choice into another
  tab after the activity is recreated.
- The Genres tab lists every genre with a visible song (§3.5), each with its number of visible songs. A song with two
  genres counts in both. The number counts song rows as the Songs tab lists them: two files with byte-identical audio
  are two songs and count twice, although they share one identity (§8.1), as in the smart lists (§17.1).
- Its orders are name (the collator of the locale, §11.1) and number of songs (most first), each reversible, kept in the
  settings file as every list's (§6.3, `genres`). Ties go by the name's sort key, then the genre's key. Decision: no
  grid, since genres have no cover (features.md lists genre images for v1.x).
- Decision: songs with no genre are one more row, "Unknown genre", always last whatever the order and its reverse, so
  that untagged songs stay reachable. Its name is shown in italics, so that a real genre named "Unknown" or "Unknown
  genre", which takes its place by name among the others, is never taken for it. Its number counts its songs as above.
  It shows whenever a visible song has no genre, also in a library without any genre, where it is the only row. It is
  not shown while a search is typed, since it has no name to match.
- The search filters genres by name (every word of the query, normalized as the library is, §6.3).
- The scroll thumb's bubble shows the letter by name and the number of songs by count (§11.2); "Unknown genre" takes the
  section of the row before it.
- A row's menu has "Play next", "Add to queue" and "Add to playlist" (playback.md §9.1), which add the genre's songs in
  the order kept for genre pages, without a search.
- With no music the tab shows the empty states of §14.1. The tab is read as the Artists tab is (§6.5): when it first
  starts, after a sync that changed the library (also one under another collation), after a run of the decision mirror
  that changed decided values (§3.5; not one made only for a pass's batches), after a change of the hidden files,
  the order or the search, and once more at the first return after a pass of the tag pass that changed rows; never for
  the batches of a pass, so that nothing is grouped again under the user's finger. A genre page's header follows the
  same rule, and its songs change in place as on every page (§5.4).

### 19.3 The genre page

- A tap on a genre opens its page, which comes in from the side: the top bar with back, the genre's name ("Unknown
  genre" in italics for the songs without one, in the top bar as in the heading above the songs, which scrolls away),
  search, sort and the menu of §19.2; under it the number of songs, "Play" and "Shuffle" as on a smart list's page
  (§17.2); then the songs.
- Decision: the page lists songs only. Browsing a genre by artist and album is the nested browsing of v1.x
  (features.md).
- Its orders are artist, title, album and length (reversible), kept in the settings file for all genre pages
  (`genre_page`). Decision: artist is the default, which keeps an artist's songs of the genre together; ties go as in
  the Songs tab (§6.3).
- A tap on a song plays the page's list from that song, in the order and with the search shown. "Play" plays it from its
  first song; "Shuffle" turns shuffle on and plays it from a random song (playback.md §3.6). Song rows have the track
  menu of every list (playback.md §9.1).
- A genre that no visible song has any more (retagged, hidden, gone) shows that the genre is not found, with the way
  back (§6.5).

### 19.4 Keys, routes and requests

- A genre page is found by the genre's key (§19.1), which survives a rebuild of the library database and a new index.
  Decision: the songs without a genre have the key `!none`, which no name gives: a key from a name is either normalized
  text, which holds no punctuation, or a name of punctuation alone, which holds no letter.
- A genre plays through a compact request of the list `genre` (§6.4): `q2/genre?key=<genre key>&sort=<field>...`, the key
  percent-encoded. Its list is kept between reads like an artist's (§6.4), since only the library's revision, the tag
  pass and the hidden files change it.
- A saved queue of a genre whose key names nothing any more when it is restored follows its saved song to that song's
  first genre (or to "Unknown genre" when it has none), as an album or an artist does (§6.4), and the saved request takes
  the new key.

### 19.5 The library database

- `display_genre(file_id, position, genre_key, name, search_text, sort_key)`, primary key `(file_id, position)`, an index
  on `genre_key`. The search text is the name normalized with its glued forms (TI §10.1); the sort key is the collator's
  key of the name (§11.1). Genres have no sort tags.
- The tables `genre` and `track_genre` of the tag pass stay as they are: they hold what the file says, while lists group
  by `display_genre`, which also holds the index's genres before the read.
- A file the index no longer lists loses its `display_genre` rows together with its other rows, in the same chunks, so
  that no row outlives its file (file IDs are never reused, §8.4).
- The library database's version goes to 12 (a rebuild with a new first sync, as every version does, §1.1).
- The first sync writes one `display_genre` row per genre of a file and, in an empty library, builds the index on
  `genre_key` after the rows, with the indexes of `audio_file`, `track_display` and `display_artist` (§1.3). The limits of
  §1.7 do not change. Decision: the generated library (§1.6) keeps its one genre per file in PIM-64, so that the release
  check's timings stay comparable with the earlier ones; a file of several genres costs one row more per genre, which the
  first sync writes in the chunks of `display_artist`. Measured on the API 30 emulator with the generated library
  (15.11.2026, not a quiet `--timing` pass): the first page of Songs after a median of 3.87 s over eight passes (3.75 to
  4.20 s), against 3.70 s over five passes (3.53 to 4.24 s) on the code before PIM-64; the sync's writing took about
  0.3 to 0.5 s more. Should the release check's median pass 4 s, `display_genre` can drop its search text and sort key,
  which belong to the genre rather than the file, and the Genres list derive them for its few rows when it reads.
- The Genres list is one grouping query over `display_genre` joined to `track_display` and `audio_file` by their keys;
  the number of "Unknown genre" one count of the visible display rows without a `display_genre` row. A genre's songs are
  the visible display rows whose file has a row of its key (by the index on `genre_key`).

### 19.6 Checks

JVM tests: the genres of merged values before and after the read (split at ";" with each part trimmed, never at "/",
blanks and placeholders dropped per part, one per key, the tags' order, nothing from the index after the read); the key
of a name and the key `!none` never given by a name; the list `genre` in queue requests (round trip, keys of every kind
of character, the key `!none`, no empty key, the default sort) and a saved genre that follows its song; the order of the
Genres list with "Unknown genre" last in both directions, its section, and none while searching; the defaults of the
orders `genres` and `genre_page` and the fallback of a stored field they do not offer.

Instrumented tests on the API 30 emulator:

- On a library database filled from a test index: genres from the index's values before the read and from the tags
  after; a song of two genres in both, counted once in each; two byte-identical files counted twice; spellings of one
  key as one genre; hidden files left out of the genres, their counts and the songs; "Unknown genre" with its count and
  songs, next to a real genre named "Unknown genre"; both orders and their reverse; the search; a genre page's songs in
  every order with its search; the outline of a genre's list equal to its songs; a key that names nothing found as gone.
- The sync and the tag pass: `display_genre` written by the first sync (with its index in place after it), by a later
  sync and by the tag pass; a file read again with fewer genres keeps no stale row; a file removed by a later sync
  leaves no row, and its genre leaves the list; genres follow the text decoded again with another legacy encoding; a
  rebuild of the library database gives the same genres.
- Through the service: a genre's request plays it from the tapped song; a saved queue of a genre whose key is gone
  follows its song.
- On the screen: the tabs in their order, the tab kept after the activity is recreated; the Genres tab with counts,
  "Unknown genre" last, the sort by songs and the search; the tab updated after the hidden files change; a genre page
  that plays from a row, "Play", "Shuffle", the menu of a genre row; a genre page found as gone; "Unknown genre" drawn in
  italics in its row, in its page's top bar and heading, and a real genre's name not.

## 20. Multi-select (M2b: PIM-63)

Several songs of one list chosen at once, for the queue, playlists and favorites. The queue screen's own part (removing
entries, the service commands) is in playback.md §9.6, the order of the track menu that selection follows in playback.md
§9.1. Identification (M3) and tag editing (M4b) add their entries to the selection menu when they land. The owner left the
open choices to the recommendations (14.11.2026); they are marked "decision".

### 20.1 Where songs can be selected

- Decision: the song rows of every song list: the Songs tab (also while its search is open), album, artist, genre and
  folder pages, the songs the Folders tab shows itself (a volume's root shown as the tab, also with a search, §6.1), the
  smart list pages (§17.2), the playlist page (§16.3) and the queue screen (playback.md §9.2). A page selects only its
  songs. Album groups on an artist page, disc headers, "Play all, with subfolders", chips and page header buttons remain
  outside song selection.
- In addition, a long press selects a manual playlist, smart list, folder or artist from the open collection list. A tap
  toggles a collection in that selection. The actions can add its songs to the queue or replace the queue. Selected
  collections are expanded in display order with each collection's own track order, and folders include descendants.
  If a track is present more than once in the result, PiPlayer keeps its first occurrence. Adding preserves the existing
  queue. Song selection and folder selection are independent, and entering either clears the other.
- Now Playing, the mini player and the controller tree (playback.md §10, Android Auto) have no selection. Nothing that a
  controller sees changes: no node, no command available to it, no item of the tree (§20.7).

### 20.2 Selection mode

1. A long press on a song row starts selection with that row selected. Decision: no drag to select a range in M2b.
2. While selecting, a tap on a song row selects or deselects it, and so does a long press; nothing plays. Deselecting the
   last selected row ends selection.
3. Each song row shows a check box before its cover; the row's menu button is hidden. On the playlist page and the queue
   screen the drag handles are hidden, the queue's swipe to remove is off, and the rows drop their accessibility actions
   "Move up" and "Move down": rows do not move while selected (decision).
4. The playing song keeps its mark. Unavailable entries of a playlist ("Not in the library") and files opened from
   another app in the queue can be selected.
5. The top bar becomes the selection bar: a close button ("Cancel selection"), the title "<N> selected", "Select all"
   and a "More options" menu with the actions of §20.3. Search and sort are not offered while selecting; a search typed
   before stays applied, and the search field comes back with its text when selection ends (decision). On the library
   screen the tab row stays under the selection bar. Decision: when every song the list shows is selected, "Select all"
   becomes "Deselect all", which deselects everything and so ends selection.
6. "Select all" selects every song the list shows now, with its search and, on Songs missing information, its chips.
   Decision: it selects the list, not a copy of its rows: a song that joins the list while all is selected (a sync, the
   tag pass, a chip turned on) is selected too, and a song deselected after "Select all" stays deselected.
7. The title counts the selected songs that the list shows. A selected song that leaves the list (deleted, hidden, a chip
   turned off) leaves the selection; selection ends when nothing selected is left. A deselected song that leaves the list
   leaves the exceptions of "Select all" too, so the selection is the whole list again.
8. This is judged only against a loaded list: while a list is loading, asks for the permission, shows its first page
   ahead of the whole list (§1.4), or still shows the result of an older search or other chips than the ones now chosen,
   selected songs are kept and the count waits. On the queue screen it is judged only once the saved queue is restored
   (playback.md §4.4). Decision: before the first loaded list (after a restore, §20.5, or a long press on a first page),
   an "only these" selection counts its keys, an "all except" one has no count yet and the title reads "Selected", and a
   tap on a row of an "all except" selection deselects it without ending selection, since what is left cannot be told
   yet; the first loaded list judges it as above. "Select all" there selects the list that loads first, also when it
   replaces a restored selection: it is the person's own choice, so it is not dropped as an "all except" of other chips
   (§20.5).
9. Song selection belongs to the open list. Switching tabs or opening a different folder ends that selection.
   The mini player and other header items (an album on an artist page, "Play", "Shuffle", the chips) work as usual.
   Returning from a page opened through another header item restores that list's selection.
10. Accessibility: a song row says that it is selected or not and has the role of a check box while selecting; outside
    selection its long press is labelled "Select" and it offers "Select" as an accessibility action, so TalkBack and
    switch access reach selection without a long press. The selection bar's title is a polite live region, so the count
    is read when it changes. Every control of the bar has a label.

### 20.3 Actions

The selection menu has the entries of the track menu (playback.md §9.1) that make sense for many songs, in its order,
with "Play" first, then the entries of the place:

| Entry | Songs tab, album, artist, genre, folder and smart list pages | Playlist page | Queue screen |
|---|---|---|---|
| Play | yes | yes | no |
| Play next | yes | yes | yes |
| Add to queue | yes | yes | yes |
| Add to playlist | yes | yes | yes |
| Add to favorites or Remove from favorites | yes | yes | yes |
| Details | exactly one song selected | exactly one available entry selected | exactly one entry selected |
| Remove from playlist | no | yes | no |
| Remove from queue | no | no | yes |

- The songs go in the order the list shows them, not in the order they were selected (decision): an album page's
  selection goes by disc and track, the queue's in the order the screen shows (playback.md §9.2).
- **Play** replaces the queue with the selected songs and plays the first of them; with shuffle on the first stays first
  and the others follow in a shuffled order, as a tap plays a list (playback.md §3.6). Decision: it plays only the
  selected songs, not the list from the first of them. On the queue screen it is not offered (playback.md §9.6).
- **Play next** and **Add to queue** add the selected songs as the song menu adds one (playback.md §9.1), with the message
  for the number of songs. On the queue screen they add the selected songs once more, as the row's menu does.
- **Add to playlist** opens the playlist chooser of §16.3 ("New playlist" first). The songs go to the end of the chosen
  playlist in the order above; the same playlist the page shows may be chosen, since a song may stand twice (§16.1).
  Cancelling the chooser (or the name dialog of a new playlist) keeps the selection.
- **Add to favorites** or **Remove from favorites** (decision): when the menu opens, the app reads, off the main thread,
  the identities of the selected songs and which of them are favorites, from the user database itself as the song menu
  does (§15.2), in chunks and not one song at a time. Until that read ends the entry is shown disabled. A song whose
  tags are not read yet has no identity and does not count. The entry is "Add to favorites" when at least one counted
  song is not a favorite, otherwise "Remove from favorites"; when no selected song has an identity, it is disabled and
  says that the tags are still being read. The write is one transaction of the user database that checks each identity
  again (§8.1) and raises the change counter once when anything changed (§3.1, §15.2); songs without an identity are
  skipped, and the message says how many changed and how many are still being read. Decision: a song that already was
  what the entry makes it (a favorite added again) did not change and is not counted; a song selected twice (a playlist
  or the queue may hold it twice) counts once; a song whose identity went between the read and the write is counted as
  still being read, as the song menu says of one (§15.2). Both counts are of the selected files, not of identities: two
  selected byte-identical copies share one identity (§8.1), and when it changes the message counts two songs.
- **Details** (§18) opens the details of the one selected song (on the queue screen also of a file opened from another
  app, §18.5). Decision: it is not offered for more than one song, and "Go to album", "Go to artist", "Go to folder",
  "Choose cover" and "Remove own cover" are not in the selection menu at all: each names one song's place or picture,
  and the row's own menu has them.
- **Remove from playlist** removes the selected entries (only those entries: another copy of the same song stays) in one
  transaction that closes the gaps (§16.1), and says "Removed <N> songs from the playlist" with "Undo", which puts each
  entry back at its position. An entry not in the library can be removed. Both close and open the gaps in one pass over
  each playlist: every entry that stays moves once, not once per entry removed or put back, so that 1 000 entries of a
  20 000-entry playlist go back within a second (decision).
- **Remove from queue**: playback.md §9.6.
- Unavailable entries of a playlist and files opened from another app in the queue are skipped by the actions that need a
  library song (play, add, playlist, favorites); decision: when the selection holds no library song, those entries are
  left out of the menu, as the track menu leaves out what a place cannot do (playback.md §9.1). The message counts only
  the songs that were added or changed.
- Every action ends selection, "Details" too (decision). "Select all" and the chooser's cancel do not.

### 20.4 Back

- While selecting, the system back gesture and the back button end selection and do nothing else: the page stays. On the
  library screen, the root of the app, back ends selection and the app stays.
- The next back closes the page as before; on the library screen it leaves the app as before.
- The close button of the selection bar does the same as the first back.

### 20.5 Rotation and process death

- The selection lives with the list's state holder, so it survives a rotation and any other change of configuration
  whatever its size.
- Decision: it is also saved for process death when its saved form is small: whether it is "all except" (§20.2, 6) or
  "only these", at most 1 000 keys (file IDs on library lists, entry IDs on the playlist page, the queue screen's keys of
  playback.md §9.6), and for "all except" the list it was made on (its search and chips). A larger selection is not
  saved, and the app comes back without one: nothing of the library changes by losing it.
- After a restore, "only these" keeps the keys the loaded list still shows (§20.2, 8); with none left, selection is over.
  "All except" comes back only when the list comes back with the same search and chips; otherwise it is dropped, so that
  an action never covers songs the person did not see selected (the chips of Songs missing information are not saved
  and come back at their default).
- On the queue screen a restored selection is checked against the restored queue as a selection is after a change of
  the play order (playback.md §9.6).

### 20.6 Large selections

- On a library list (every place but the playlist page and the queue), a selection of the whole list ("Select all" with
  nothing deselected) is sent as the list itself (its compact request, §6.4). An "all except" selection is sent as the
  list plus the file IDs of the songs left out; decision: no rows are needed, since a library list never holds a song
  twice, and a song left out that is no longer in the list is ignored. Only an "only these" selection is sent as file IDs
  in the list's order. So the size of what is sent grows with the rows the person tapped, not with the list.
- Decision: the playlist page and the queue screen send the file IDs of the selected songs in their order, since they
  hold their entries themselves and may hold a song twice; a whole playlist is sent as the playlist.
- The cost of what is made of it is in playback.md §9.6: "Play" of an "all except" selection is the list's request with
  the songs left out removed as journal edits; "Play next" and "Add to queue" add entries as adding a folder does.
- Writes run off the main thread, in one transaction per action: favorites, playlist entries added or removed.

### 20.7 What does not change

- Android Auto and other controllers: the tree, its nodes and the commands offered to a controller stay as they are. The
  new service commands of playback.md §9.6 are PiPlayer's own, offered only to PiPlayer's own screen and refused to any
  other controller, like "Add to queue".
- `user.db` stays at version 5 and the library database at version 12: selection is screen state. Nothing runs at
  start-up or in the first sync.

### 20.8 Checks

JVM tests: the selection model (toggle, "Select all" as all except, the count against the shown keys, keys that leave
the list, deselected keys that leave the list making it the whole list again, the order of the selected songs in the
list's order, the count and taps before the first loaded list, whole-list and everything-shown detection, the saved form
with its list and its 1 000-key limit, a restore that drops missing keys and an "all except" made on other chips); the
queue's keys of media IDs held more than once dropped after a change of the queue; the entries of the selection menu in
each place and for one or several songs, favorites shown as "Add" while one counted song is not a favorite, "Remove"
while all counted ones are, disabled while read or with none counted, the message's counts of changed and still unread
songs, Details only for one, the song entries left out without a library song; the queue removal of a set of rows
(playback.md §9.6).

Instrumented tests on the emulators:

- On a song row: a long press starts selection, a tap toggles, the check box, the menu button hidden, the semantics of a
  selected row and the "Select" accessibility action; disc headers and header items not selectable; the selection bar
  with its count, "Select all" and "Deselect all" and the live region, and "Selected" while the count waits.
- On the screen: the Songs tab selection with the bar, its count and "Select all"; back ends selection and stays on an
  album page and on the library screen, the next back leaves the page or the app; the close button; a tab switch ends
  selection; the search text comes back after selection; "Play", "Play next" and "Add to queue" of a selection in the
  list's order through the real service; "Add to playlist" to an existing playlist; favorites added and removed for
  several songs, unread songs skipped; "Details" of one song; on the playlist page, removal of entries with a duplicate
  copy and an unavailable entry, then "Undo", and the drag handles and move actions gone while selecting; on the queue
  screen, removal of scattered entries with "Undo", no swipe and no "Play" while selecting.
- Process death: a list holder built again from its saved state brings the selection back; more than 1 000 keys are not
  saved; an "all except" made on another list (other chips or another search, which name the list alike) is dropped.
- The user database: several favorites in one transaction that raises the change counter once, unread and gone
  identities skipped, favorites already set and songs given twice not counted as changed; playlist entries removed and
  put back in one transaction each, put back where one at a time would put them (JVM: the plan of shifts, each entry
  that stays moved once); track references read in chunks equal to the one-by-one read.
- Through the service: playback.md §9.6.
- Timing (`@TimingTest`, median of 5, local emulator): 1 000 scattered entries put back into a 20 000-entry playlist
  within 1 s.
