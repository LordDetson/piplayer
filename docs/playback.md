# Playback

How PiPlayer plays music: the playback service, its media session and the player inside it. This is the specification
of milestone M1 (features.md); each step of M1 adds its section. Facts about Media3 refer to version 1.12.0-beta01,
the version PiPlayer builds with; sections 1 to 7 were written on 1.11.1 and their checks pass on it, on the 1.12.0
alphas and on 1.12.0-beta01.

## 1. Service and session (M1 step 1)

### 1.1 Service

- One media library service (`PlaybackService`) in the main process holds one ExoPlayer and one media library
  session. The app, the notification, the lock screen, Bluetooth devices, watches and cars all control playback
  through this session.
- The manifest declares the service as exported, with the foreground service type `mediaPlayback` and the actions
  `androidx.media3.session.MediaLibraryService` and `android.media.browse.MediaBrowserService` (browsers that still use
  the platform protocol). The app asks for `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_MEDIA_PLAYBACK`; `WAKE_LOCK`
  comes with Media3. It does not ask for `POST_NOTIFICATIONS`: media session notifications are exempt from it.
- Media3 runs the service in the foreground while the player plays, or buffers with play requested, and for up to 10
  minutes after a pause, an error or the end; after that the notification stays as an ordinary one.
- When the user swipes the app away from recents, playback goes on if it is playing, buffering or held by a short
  interruption such as a call (it then resumes when the interruption ends), and the service stays while playback is
  paused for a snippet of the review card (TI §6); otherwise playback pauses and the service stops once no other app
  is bound to it. Media3's own rule would also stop playback held by a call.
- Starts of the service that Media3 does not handle itself (an intent from another app that is neither a media button
  nor one of Media3's own) are made safe in step 4, together with media button starts and playback resumption.
- When the service is destroyed, it releases the session and then the player.

### 1.2 Player

- Audio attributes: usage media, content type music. The player handles audio focus itself:
    - Another player takes focus for good: playback pauses and does not resume by itself.
    - A short interruption (a transient loss: a phone call, including its ringing, or a voice assistant): playback is
      held and resumes when focus returns. A pause pressed during the interruption stays.
    - A short prompt that allows ducking (navigation, a notification sound): playback goes on at a lower volume. The
      system lowers it for prompts of other apps; for a prompt from PiPlayer's own process the player lowers it to 20%
      itself.
- Becoming noisy: when wired headphones are unplugged or a Bluetooth, USB or other external output disconnects while
  it carries the music, playback pauses (the platform's `ACTION_AUDIO_BECOMING_NOISY`).
- A partial wake lock is held while playing (including while held by a short interruption) and released on pause, at
  the end and on stop. Local files need no Wi-Fi lock.
- A file that cannot be decoded to its end (for example one cut off by an interrupted copy) plays its audio up to the
  damage. Then, depending on the device's decoder, the track ends there, or playback stops with a decoding error, and
  the audio already handed to the output (up to 0.75 s) is lost with it (the FLAC decoder of API 30 rejects a cut last
  frame; that of API 36 ends before it). From step 2 on, the queue moves on to the next track after such an error.
- FLAC frames reach the decoder whole. When STREAMINFO leaves the frame size unknown (piped encoders write it so),
  Media3 keeps the platform's default input buffer of 32 KB and drops every larger frame without an error; PiPlayer
  sizes the buffer for the largest frame the stream allows, a verbatim frame of its largest block (a side channel
  takes one bit more per sample).

### 1.3 Seeking

- MP3, by what the file offers, in this order: the table of an ID3 MLLT frame; the table of contents of a Xing or VBRI
  header; an index built while reading, when the Xing header has no table of contents or the file's length is
  unknown; otherwise the bitrate of the first frame (an Info header adds the exact length and the average bitrate).
  Constant-bitrate files without any header therefore seek exactly. Variable-bitrate files without any header, which
  encoders rarely write, get an estimated length and inexact seeks: Media3 1.9 and later build the index for them
  only when the length is unknown, and an exact map would need a scan of its own (`v1.x` if files like this turn up).
- Raw AAC (ADTS): seeking and the length are estimated from the average size of up to the first 1 000 frames.
- Raw AMR: seeking and the length follow from the size of the first frame, when the first 20 frames all have that size
  (one mode throughout). A file whose frame sizes vary (silence frames of a voice recorder, mode changes) cannot be
  seeked and has no length; reading it with an index would be `v1.x`.
- Without these settings, raw AAC and AMR files cannot be seeked at all and have no length.
- MP4 seeks through its sample table, Matroska and WebM through their cues (a file without cues, as browser
  recordings and live muxers write it, plays but cannot be seeked), FLAC through its seek table or else a binary search
  over its frames, Ogg by bisection over its pages, and WAV by its byte rate.
- Right after a seek that does not go through the index (a Xing table, a bitrate estimate), the MP3 decoder lacks the
  bit reservoir of the frames before, so the first one or two frames come out garbled (about 50 ms). Encoders use the
  reservoir at constant and variable bitrate alike. A seek through the index reads on from an earlier point and has no
  such burst. Whether it is audible is judged by ear on the phone; reading a few frames before the target would be
  `v1.x`.

### 1.4 Controllers

- Every controller may connect, browse and control playback. Media3 1.11 gives untrusted controllers (other apps that
  are not the system, hold no media control permission and have no enabled notification listener) only read access by
  default. PiPlayer grants every controller the default session and library commands and the player commands for
  playback: play and pause, seeking, skipping, the queue, shuffle and repeat, speed, the device volume. Commands that
  change how the player is set up (audio attributes and with them the handling of audio focus, the player's own volume,
  track selection, a video surface) stay with PiPlayer itself and the controllers Android trusts. A controller that
  names PiPlayer's package from another app is refused.
- Reading the library: the queue is the user's music library (§2.3), so only controllers that may read music anyway
  get the timeline and may ask for the song list: PiPlayer itself, the controllers Android trusts, and apps whose uid
  holds the audio permission (checked by uid, since a package name can be claimed). Other apps see the current song
  only. Without this, an app with no access to music
  could read the titles, artists and albums of the whole library through PiPlayer. The cover provider serves covers to
  the same callers only (library.md §13.8.3).
- What a controller may play: items from PiPlayer's own process may name a file by URI. Items from other apps may only
  name PiPlayer's own lists: the song list's compact request (§2.3) for controllers that may read the library, and
  library items by media ID from the library tree (§10). The media notification's controller runs in PiPlayer's process but
  never adds items; Media3 hands it to the session callback in place of a controller that says it is the system UI, so
  it counts as another app. Other apps never make PiPlayer open a file with PiPlayer's own permissions.
- Browsing: the library tree of §10 (since M2a step 10; until then the root was an empty folder).
- The notification is Media3's, with PiPlayer's monochrome play icon and the channel "Playback" (ID `playback`);
  tapping it opens PiPlayer.
- Playback resumption from the system media controls and from headset buttons after the service has stopped: M1
  step 4. Files opened from another app arrive through PiPlayer's own screen and the `OPEN` session command: M1 step 5.

### 1.5 Processes

- A process's role comes from its name: the package name is the main process; `:tagger` (M2a, library.md §4) runs
  native tag calls only, and TagLib refuses to read anywhere else; any other name is neither.
- Components of the main process check the role when they start and refuse to run elsewhere: the playback service,
  the library database and its sync, and DataStore (library.md §1.5); WorkManager when it arrives.
- Crash capture (§7) is the exception: it runs in every process of the app, so that a crash anywhere leaves a report.

### 1.6 Debug entry

- Debug builds have "Identify a file" on the main screen: it picks an audio file with the system picker and runs the
  M0 identification spike on it. The old "Play a file" button is gone: files from other apps now arrive through
  open-with (A5), in debug and release builds alike.

### 1.7 Checks

Instrumented tests on the API 30, 36 and 37 emulators:

- A controller plays a file from the start; playback goes on after the controller disconnects.
- Every format delivers all of a 2 s tone to the audio output, counted there (at most 0.1 s more, the padding some
  formats keep at their end): MP3 (also at 320 kbit/s), AAC in MP4, raw AAC, AMR narrowband and wideband (raw and in
  3GP), Ogg Vorbis, Opus (in Ogg and WebM), Vorbis in Matroska, FLAC (96 kHz 24-bit, 5.1, frames of 150 KB with no
  frame size in STREAMINFO) and WAV (16-bit, 24-bit, float, 11 025 Hz). A FLAC file cut off in its last frame plays
  up to the cut and ends (at least 1.9 of its 1.95 s), or stops with a decoding error (at least 1.1 s).
- While playing, the service runs in the foreground under the media notification, with PiPlayer's icon, channel and
  tap action. The service is exported, runs in the main process, and both actions find it.
- Audio focus: lost for good pauses without resuming; a short interruption holds playback, keeps the wake lock and
  resumes playback afterwards; a pause pressed during it stays; swiping the app away during it does not stop playback;
  a prompt that allows ducking keeps playback going, and from PiPlayer's own process lowers the output volume to 20%
  until it ends.
- The wake lock is held while playing and released after a pause.
- Seeks forward and back land in the right second, told by the tone that plays after the seek: MP3 with a Xing table,
  MP3 with a Xing header without a table, MP3 with constant bitrate and no header, raw AMR; raw AAC within one second.
  The test player buffers only about 1 s, so that every seek goes through the file's seek map: a seek inside the
  buffered audio is exact whatever the file offers. Lengths are checked too.
- PiPlayer and trusted controllers get every command; other apps get the playback commands without the setup ones; a
  controller naming PiPlayer's package from another app is refused; items that name files are refused from other apps
  and from the notification's controller, and items that are neither files nor compact requests (§2.3) are refused
  for everyone. The library tree has its own checks (§10.7).
- The process role from process names and the FLAC frame bound (JVM tests).

The playback tests (without the UI ones) also run on the owner's phone. By hand on the phone: the notification and
lock screen controls, playback with the screen off, a call (playback holds and resumes when it ends), a Bluetooth
disconnect (and wired headphones, if available), a navigation prompt lowering the volume, and whether a seek in an MP3
is heard as a click. The becoming-noisy broadcast is protected, so emulator tests cannot send it.

## 2. Song list and queue (M1 step 2)

### 2.1 Song list

- The main screen lists the songs of the platform's media index: the rows of `MediaStore.Audio.Media` on every attached
  external volume with `IS_MUSIC` set. Since M2a they come from the library database, which a sync keeps up to date
  with the index (library.md §1). The media index decides `IS_MUSIC` by folder alone: files under Ringtones,
  Notifications, Alarms, Podcasts, Audiobooks and Recordings (on Android 11 only once its media module is updated) are
  left out, a path with a Music folder counts even inside those, and everything else counts, voice messages in other
  folders included. Hidden folders and folders with `.nomedia` are not indexed, the songs of an unmounted SD card
  disappear, and audio-only WebM, Matroska video and 3GP files are filed as video by the index and are not listed.
- A row shows the title, the artist and the length. The index gives the file name without its extension as the title
  when the file has no title tag, `<unknown>` as the artist (shown as "Unknown artist"), the folder's name as the
  album, and no length, or 0, for files it could not read (shown as "--:--"); such rows stay in the list.
- Order: by the title normalized as for search (TI §4.1: case, diacritics outside Cyrillic, letters such as "ø" and
  "ё" folded, punctuation
  as spaces), compared by code point (digits before Latin before Cyrillic), then by the index's ID, so that the list
  and the playback service always agree.
- The list is read from the library when the screen starts and after every sync that changed it (library.md §1.4).
  The list held in memory is shared by the screen and the playback service, which run in one process, so that a tap
  does not read 20 000 rows a second time.

### 2.2 Permission

- The app asks for `READ_MEDIA_AUDIO` (API 33 and later) and `READ_EXTERNAL_STORAGE` with `maxSdkVersion` 32 (API 30
  to 32). Audio has no partial access.
- Without the permission, the list shows a short explanation and an "Allow access" button that brings up the system
  dialog. After a second denial the system no longer shows the dialog; the card then says that access is turned off
  and offers "Open settings" (the app's details screen) and "Try again". A dialog closed without an answer is no
  denial: the system explains why it asks only after a real denial, and PiPlayer remembers across launches that it
  did. The permission is checked again whenever the screen resumes, because a grant in the settings does not restart
  the app. The app never asks on its own, only on a tap: on the first launch the tap is onboarding's "Allow"
  (library.md §14.1).

### 2.3 Compact queue request

- Tapping a song plays the whole list from that song. The screen sends one media item whose media ID names the list,
  its order and the tapped song; it also carries the song's title and artist, so that the screen shows them at once.
  The UI never builds thousands of media items. M1 had one form, `q1/songs?sort=title&start=<ID>&index=<row>`, which is
  still read; since M2a step 6 a request names any list of the library with its sort, reverse and search
  (`q2/...`, library.md §6.4); since M2b also a playlist (library.md §16.4) and each smart list (library.md §17.3), whose
  songs the service reads anew for every request, and a genre (library.md §19.4). Recently played and Most played, which their own plays reorder, become
  a queue of added entries at once (§9.4), so that a restore keeps the order of the tap.
- The playback service expands the request in `onSetMediaItems`, on a background thread: it takes the shared list of
  the request's list (or reads it, if the service runs without the screen or no longer keeps it), builds one media item per song (media ID, content URI, title,
  artist, album, length, music type; no artwork and no request metadata, which would be published to other apps) and
  starts at the tapped song: at the request's row when the song stands there, which picks the tapped copy of a song
  that a playlist holds twice (M2b, library.md §16.4), else at the song's first row. If the song is gone, it starts at
  the same row, or the last one. A request whose list is empty, or that cannot be read, is refused.
- Only controllers that may read the library (§1.4) may send such a request; others are refused, because the queue
  it builds would show them the library. Every other set request follows §1.4 (files only from PiPlayer's own
  process).
- The whole queue is one player playlist (gapless, §1). The platform session (the notification, the lock screen,
  Bluetooth, cars) is not given the queue: the controller Media3 connects for the media notification gets every
  command but `GET_TIMELINE`, so the platform sees the current song, its controls and its position, but no list of
  what comes next. Media3 would otherwise publish all 20 000 items at every track change, and Bluetooth reads them
  again at every play and pause. A window of neighbouring songs can come later (`v1.x`).
- The platform session takes the commands of the notification's controller, which Media3 connects only once the
  session is added to the service; until then it has all of them. So the service adds its session as soon as it builds
  it, rather than when a controller first asks for it, and the platform session never holds the queue, not even for a
  moment (Bluetooth on Android 11 can crash on a queue that is there one moment and gone the next).
- A 20 000-song queue starts within about 1 s of the tap. Every queue item is a local file, so the player makes a
  progressive media source for it directly: Media3's default factory would first work out the kind of stream of each
  item on the main thread (a median of 1.15 s against 0.73 s for 20 000 songs on the API 30 emulator).

### 2.4 Broken files

- When a song cannot be played, playback moves on to the next one: a missing or unreadable file, a format no extractor
  recognizes or a malformed one, a decoder that fails to start or to decode, and a song with no audio track that can
  be played (no decoder for its codec, or an image with an audio name), which Media3 would otherwise play as silence.
- Problems of the device rather than the file (the audio output fails, the system takes the decoder back, the decoder
  list cannot be read, the player stops making progress) stop playback at once. A failed check inside the player counts
  as the song's: an odd file is the likelier cause. So does an audio output that cannot be set up for the file's format
  (9 channels, a rate the platform rejects), which Media3 reports under the same code as an output that fails to
  start; the cause tells them apart.
- Failures in a row are counted; a song that opens (the player gets ready) resets the count. After 5 in a row, or as
  many as the queue has songs if it has fewer, playback stops, and so it does when the failing song is the last one.
  When playback stops, the player keeps the last error and play is paused (a song with no audio leaves no error; the
  player is stopped instead, so that play prepares it, and checks it, again), and the service sends a message to its
  controllers (a non-fatal session error), which the screen shows. Pressing play again retries the song with a new
  count, so playback moves on from it if it fails again.

### 2.6 What the session shows

- The session's player shows the queue item's metadata and nothing of what the extractor finds in the stream, so that
  fields PiPlayer leaves empty show nothing, not raw tags (TI §7.1). It stays a `ForwardingPlayer` that filters both the
  value it gives and what its listeners hear, because the session keeps what it hears. A library song shows the picture
  of the cover the resolver chose (library.md §13.1, §13.6): its own or its album's cover, its decided cover, the
  embedded picture, the system thumbnail or the lazy Cover Art Archive cover, and none without one. The picture the
  extractor reads from the stream is never shown for it (M3 step 21; until then it stood in while no own cover replaced
  it). A file opened from another app keeps the stream's picture (§5.2). The playing library song also carries the
  content URI of its cover for controllers in other apps (library.md §13.8.6).
- Queue items come up to date in place, each only when what it shows differs from the library's values: title, artist,
  album, duration, and no cover of its own (a queue item never carries one, library.md §13.8.6). They keep their URI, so
  playback does not prepare again. The values are read again from the library for the items compared, not taken from a
  list a screen keeps, which a decision does not change. Each change costs every controller a new timeline, so only
  these items are compared:
  - while the tag pass lands its batches (library.md §5), the playing item and the next one;
  - at each transition, the new playing item and the new next one, so that the items the other rules leave catch up as
    they come;
  - after Apply, Undo or any other change of decided values (TI §7.1), the playing item and, in play order after it,
    at most 20 queued items of the files the change touched; the next item of another track stays as it is, also for
    gapless playback. When the touched files are not known, the playing and the next item.
- The items to compare are chosen once, before their songs are read: after the read, each is compared only if its place
  in the queue still holds the same entry, otherwise a queued item catches up at its transition, so a large queue is
  looked through once per refresh. The playing item is the exception: an edit of the queue before it (a removal, a move
  across it) changes its place without a transition, so when its place no longer holds it, it is compared at its new
  place, which the player knows without a search. The refresh stops with the service: a read still under way is dropped
  and changes no item of the released player.

### 2.5 Checks

JVM tests: the compact request's format; the order of titles; finding the start song; which errors skip, which stop,
and the count, including an audio output that rejects the file's format; when access counts as denied for good; a
slow older read of the list does not replace a newer one.

Instrumented tests on the API 30, 36 and 37 emulators, the playback ones also on the owner's phone:

- The media index source on files the test inserts into the index itself (no permission needed for own files): music
  under Music is listed with its tags, length and a playable URI; a file under Ringtones is not.
- The session callback: a compact request expands into the whole list starting at the tapped song, with the songs'
  metadata; a missing start song falls back to its row and makes the list be read again, a known one does not; a list
  that cannot be read is refused; the system and apps whose uid may read music may send compact requests, apps
  without access to music (also under the name of one that has it) and the notification's controller may not; those
  have no `GET_TIMELINE`.
- Through the service: a tapped song plays and the next one follows; the platform session shows the song but no
  queue; queues with missing files, text files named like MP3 and an image named like MP3 skip them; 5 broken songs in
  a row, a broken last song, an image as the last song and an all-broken queue with repeat stop with the message; play
  after a stop retries with a new count and moves on; a song that plays between broken ones resets the count; a
  failing audio output stops at once (on a player of the test's own).
- A 20 000-song queue from a synthetic list starts within 1 s (the median of 5 runs after one warm-up run) on the
  phone (0.57 s). The devices run one at a time, since the start is bound by the main thread. The emulators only log
  the time: the API 30 image sits at the bound even on a quiet host (0.8 to 1.2 s), and the API 37 image with 16 KB
  pages is slower throughout (1.3 to 1.9 s).
- The screen: the permission card, the denied-for-good card, the list in title order, a tap that starts playback at
  that row, and a change of the media index that makes the list be read again.

By hand on the phone: the first-use dialog, the list of the owner's own music, the notification and Bluetooth with a
large queue, and a song from an SD card if there is one.

## 3. Now Playing and mini player (M1 step 3)

### 3.1 Screens

- Two screens: the song list and Now Playing. While the queue holds a song, the list shows the mini player at its
  bottom; tapping the mini player opens Now Playing over the whole window. Back (the system button, the back gesture,
  or the collapse button at the top of Now Playing) returns to the list. Back on the list leaves the app with the
  system's back-to-home animation: PiPlayer handles back only while Now Playing is open.
- The screens are entries of a Navigation 3 back stack, which is kept across rotation and process death. Now Playing
  slides up when it opens and down when it closes.
- Predictive back: from Android 14 the back gesture moves Now Playing down with the finger and shows the list behind
  it; letting go returns to the list, cancelling keeps Now Playing. The manifest opts in with
  `enableOnBackInvokedCallback`, because targetSdk 36 makes predictive back the default only on Android 16. Android 13
  delivers back only once the gesture ends, and Android 11 and 12 have classic back.
- The song list is a screen of its own, so it reads the library again each time Now Playing closes (§2.1,
  library.md §1.4).
- Edge-to-edge: both screens draw behind the status and navigation bars and display cutouts. The list keeps its rows
  clear of the bars. On the top-level places (library.md §6.1) the mini player's background runs into the bottom bar,
  whose background reaches the bottom edge of the window and keeps its items above the navigation bar; without the bar
  (Now Playing, the pages, onboarding) the mini player's background reaches the bottom edge itself, and its content
  sits above the navigation bar. Now Playing keeps its content inside the safe drawing area, and the seek bar out of
  the side areas where the system takes the back gesture.
- One controller of the playback service serves the whole activity: the list, the mini player and Now Playing.
  Messages of the playback service (§2.4) show as a snackbar on either screen.

### 3.2 Mini player

- A bar with the cover thumbnail, the title and the artist (one line each) and a play/pause button. A thin line along
  its top edge shows how far the current song has played.
- It shows while the queue holds a song, also when playback is paused or stopped by an error, and hides when the queue
  is empty.
- Tapping the bar opens Now Playing; play/pause is a control of its own.

### 3.3 Now Playing

- From the top: a collapse button, the cover (square, as wide as the window allows), the title, the artist, the album,
  the format line (§3.5), the seek bar with the elapsed time on its left and the remaining time ("-m:ss") on its right,
  then shuffle, previous, play/pause, next and repeat. Since M2b the top row has the favorite toggle of the current song
  at its right, before the queue button (library.md §15.2); it is hidden for a file opened from another app. After the
  queue button comes "More options" with the track menu of the current song (§9.1).
- Title, artist and album are those of the queue item, that is of the media index (§2.3); the cover comes from the
  file (§3.4). No artist shows "Unknown artist", as in the list; no album shows nothing. An unknown length shows
  "--:--" and the seek bar cannot be moved.
- The seek bar follows playback smoothly. Dragging it shows the new position and seeks when the finger lifts.
- Swiping left across Now Playing skips to the next track. Swiping right opens the previous track. Both gestures
  follow the playback order and keep the current track when there is no item in that direction. The new artwork and title slide
  in when a swipe switches tracks. The seek bar, other interactive controls and the layout editor keep their own
  gestures. The animation follows the system animation scale.
- The music mood background uses a short excerpt from a readable local audio file. Its tempo and intensity set a
  soft tint and move the background gradient during the transition. Streams and unreadable files use the theme
  surface color. The Appearance switch turns this effect off. The transition follows the system animation scale.
- The content scrolls when it does not fit, in landscape or at large font scales; adaptive layouts come in M5.

### 3.4 Cover

- M1 shows the cover embedded in the file, as Media3 reads it: ID3 APIC frames in MP3 (and in raw AAC, where the
  cover appears only once playback starts), FLAC PICTURE blocks, `METADATA_BLOCK_PICTURE` comments in Ogg Vorbis and
  Opus, and `covr` in MP4. A front cover wins over other pictures; a file without a front cover shows its last picture.
  Covers in Matroska and WebM are not read.
- Since M2a step 13 the screens take a library song's cover from the cover loader (library.md §13): its own cover, its
  album's, the embedded picture (read by the same extractors), the system thumbnail, then a placeholder colored by the
  album. Only a file opened from another app still shows the picture of the session's metadata, as below.
- Queue items still carry no artwork (§2.3): the cover reaches the screens and the system only through the metadata of
  the current song.
- The app decodes the cover once per song, off the main thread, scaled down to the shorter side of the screen at most.
  The mini player shows the same picture smaller.
- A song without a cover, or with one that cannot be decoded, shows a neutral placeholder with a music note. A new song
  never shows the previous song's cover: the placeholder stands in until its own cover is read.
- The system gets the current song's title, artist, album and cover through the session: the notification, the lock
  screen, the system media controls, Bluetooth devices that support cover art, watches and cars. Media3's own loader
  scales the cover to the platform's limit for them.

### 3.5 Format line

- What the player knows of the current song's audio track, joined by " · ": the codec; the bit depth for lossless
  formats, or the average bitrate for lossy ones; the sample rate; the channel layout when it is not stereo.
  Examples: "FLAC · 24 bit · 96 kHz", "MP3 · 320 kbit/s · 44.1 kHz", "AAC · 128 kbit/s · 44.1 kHz", "Opus · 48 kHz",
  "WAV · 32 bit float · 44.1 kHz · mono", "FLAC · 16 bit · 48 kHz · 5.1".
- Codec names: FLAC, ALAC, WAV (PCM), A-law and μ-law (in WAV, counted as lossy), MP3 (and MP1, MP2), AAC with HE-AAC and HE-AAC v2 told
  by their profile, Vorbis, Opus, AMR-NB, AMR-WB; any other codec shows its media type.
- The bit depth comes from the decoder's input format; FLAC depths that format cannot name (12 or 20 bit) come from
  the file's STREAMINFO. The bitrate is the average that the file states or Media3 works out (an MP3 header or its
  first frame, the sample table of an MP4, the nominal bitrate of Vorbis), rounded to whole kbit/s. Formats without one
  (Opus, raw AAC, FLAC) show none. Nothing in an MP3 tells constant from variable bitrate, so neither is named. The
  average counts the encoder's delay and padding in: a 2 s MP3 at 320 kbit/s shows 326, a song of minutes 320.
- Units and numbers follow the app's language ("44,1 кГц" in Russian).
- The line shows once the song's tracks are known and stays empty before.

### 3.6 Shuffle, repeat and previous

- Shuffle plays the current song first and every other song of the queue once, in random order, after it:
    - Turning shuffle on keeps the current song and its position and shuffles the others after it.
    - Tapping a song while shuffle is on starts the queue with that song, the others shuffled after it.
    - Turning shuffle off goes on in list order from the current song; turning it on again makes a new order.
- The order is the player's shuffle order. A new queue gets it from the order itself (Media3 passes the start song when
  a queue is set); for shuffle turned on in the middle of a queue, the player the session wraps sets the order before
  it turns shuffle on, so that the same rule holds whichever controller turns it on: the app, the notification, the
  system, Bluetooth or another app. Controllers that may read the timeline (§1.4) see the same order.
- Songs added to the queue keep their place in the order, and the up-next run stays next when shuffle is turned on
  (§9.3).
- Repeat goes off, all, one, and round again. With repeat all, shuffle replays the same order on every lap.
- Previous goes back to the start of the song after its first 3 seconds, otherwise to the previous song: the previous
  one of the shuffle order while shuffle is on. At the first song it restarts the song, or with repeat all goes to the
  last one. The notification, the lock screen, Bluetooth and headset buttons all reach the same rule.
- Turning shuffle on or off keeps the count of broken songs (§2.4); only a new queue starts a new count.
- Turning shuffle on in a 20 000-song queue reaches the controllers within 0.25 s (the median of 5 runs: 0.1 s on
  the API 30 emulator, 0.2 s on API 36). The API 37 emulator image with 16 KB pages takes about 0.3 s; there the time
  is only logged.

### 3.7 Notification and system controls

- The media notification and the system media controls show previous, play/pause and next, then shuffle and repeat.
  The icons of these two show the current mode, dimmed when it is off, and their names say it: "Shuffle off", "Shuffle
  on", "Repeat off", "Repeat all", "Repeat one". A tap turns shuffle on or off, or moves repeat to its next mode, and
  both buttons follow changes made anywhere else.
- Up to Android 12 the expanded notification shows all five and the compact one previous, play/pause and next. From
  Android 13 the system builds its controls from the session; shuffle and repeat take the last two places of the
  expanded player.
- The system drops notification updates that come faster than five a second, as they do when playback starts, so
  the service posts the notification again a second after shuffle or repeat changes: otherwise the buttons could keep
  the old mode.
- The platform session still publishes no queue (§2.3).

### 3.8 Accessibility

- Every control has a label, and the toggles a state: play/pause is "Play" or "Pause"; "Previous" and "Next";
  "Shuffle" with the state on or off; "Repeat" with the state off, all or one and the action "Change repeat mode"; the
  collapse button "Close Now Playing"; the favorite toggle "Favorite" with the state on or off (M2b). The mini player reads its title and artist and offers "Open Now Playing" as its
  action; its play/pause button stays a control of its own.
- The seek bar is labelled "Playback position" and states the position in words ("1 minute, 2 seconds of 3 minutes, 45
  seconds"). The accessibility adjust actions move it by a twentieth of the song and seek.
- Covers are decorative and have no label. The mini player's progress line is hidden from accessibility services:
  inside the bar it would be read as a bare percentage.
- Now Playing announces itself as the pane "Now Playing", and its title is a heading.
- Every label exists in English and Russian.

### 3.9 Checks

JVM tests: the shuffle order (the start song first, every song once, next and previous as inverses, inserts, removes
and moves that keep a valid order, 20 000 songs built fast); the format line's parts for every format and the FLAC
depths from STREAMINFO; the repeat cycle.

Instrumented tests on the API 30, 36 and 37 emulators:

- The screens on a test player: Now Playing shows title, artist, album, format line, elapsed and remaining time; its
  controls call the player (play, pause, previous, next, shuffle, repeat round its cycle, a seek from the seek bar and
  from the accessibility adjust action); labels and states as in §3.8; the placeholder without a cover. The mini
  player shows title and artist, plays and pauses, opens Now Playing, and its progress line is hidden from
  accessibility services.
- Through the activity and the service: a tapped song brings up the mini player; it opens Now Playing; back returns to
  the list; a predictive back gesture in progress keeps Now Playing on screen and moved, cancelling keeps it, finishing
  returns to the list; back on the list is left to the system; the bottom bar's background reaches the bottom edge, the
  mini player's background runs into it and its controls stay above the navigation bar; a library song whose file
  carries an embedded picture shows that picture
  in the mini player and on Now Playing, taken through the cover order (library.md §13.1) from a file the library holds,
  since the session gives a library song no picture of the stream (§2.6); a file opened from another app shows the
  picture the player read from it there (§5.2).
- Through the service: covers of MP3, FLAC, Ogg Vorbis, Opus and MP4 fixtures reach a controller, a front cover wins
  over a back cover, a file without one has none, and the platform session gets title, artist and cover; the format
  line of each decoding fixture; shuffle with the start song first and every song once, turned on in the middle of the
  queue (the current song first, its position kept), turned off (list order from the current song), and repeat all
  wrapping to the first song of the order; previous before and after 3 seconds; the notification's actions and the
  platform session's custom actions for shuffle and repeat, pressed from there and following changes from the app;
  shuffle keeps the count of broken songs; turning shuffle on in a 20 000-song queue, timed.

Not run on the owner's phone in this step (the owner's decision of 20.10). By hand on the phone later: the
notification, the lock screen and the system media controls with the shuffle and repeat
buttons (are the dimmed icons readable?), the cover there and on a Bluetooth device, the predictive back gesture, the
mini player above the gesture bar and the three-button bar, TalkBack on both screens (is the seek bar's state read
too often while it plays?), and a large cover (3000x3000) in the profiler.

## 4. Queue and position after process death

### 4.1 One state file

- The queue, the current song and its position, shuffle and repeat are kept in one Preferences DataStore file,
  `files/datastore/playback_state.preferences_pb`. One snapshot is written with one `edit`, so a reader never sees half
  of a snapshot.
- A snapshot holds the optional compact library request (A2.3); the small ordered list of files opened from other apps,
  each with its URI, title, artist, album, duration and final row; the current item (a media index ID, or the URI of an
  opened file), its row and position; shuffle, repeat; and the current item's title, artist, album, duration and URI.
  The current URI is also what the system's recent media controls show. A 20 000-song library queue still stores one
  short request, not 20 000 URIs or titles (A5.3).
- The schema is version 2. A version 1 file, which held only a library queue, is read as a library-only snapshot. A
  schema that a later version does not know is ignored instead of guessed. A file that cannot be read is replaced by an
  empty one: playback still starts, only the saved state is lost.
- The file is excluded from Android backup and device transfer: media index IDs and file URIs from one device mean
  nothing on another.

### 4.2 What is saved and when

- The library part of the queue is never written: its compact request is enough to read the list again from the media
  index. A 20 000-song queue saves one short request, not 20 000 URIs or titles.
- Files opened from other apps are a small list, so each is saved whole: URI, title, artist, album, duration and its
  final row among the library songs. They are written in the same snapshot as the library request, so their order
  survives a changed library. They are not added to the media index or to any library file.
- While playing, a snapshot is written every five seconds. It is also written at once when playback pauses or stops,
  when the song changes, when the position jumps (a seek, a restart after an error), when shuffle or repeat changes, and
  when the player's timeline or the compact queue request changes.
- Snapshots are built on the main thread, where the player lives, and written off it. A snapshot equal to the last one
  handed to the store is not written again, so a pause followed by a stop does not create two identical files.
- A queue with neither a compact request nor opened files is not saved: items that a controller or a test sets directly
  never replace the last snapshot.
- The service writes the current state once more before it is destroyed, after saving on a task swipe, so the last
  seconds of playback are not lost.
- Since M2b a snapshot also carries the current playback's listened time, whether it has counted as a play and when it
  started (§11.3), under keys of their own; schema 3 stays, and a snapshot without them resumes nothing.
- A song that played to its end, so that the queue ended, is saved at position zero and without listen progress. This
  holds also after a stop that follows the end: the stop leaves the player idle with its position at the end, and
  that position must not reach the file (PIM-68). The system's recent media controls then show the song from its
  start, and a restore replays it as a new playback, as §4.3.1 does for the last song. Its listened time is not lost
  with the progress: a play that counted had it written when the queue ended (§11.2). A position just before the end,
  as the five-second save writes it, is kept as it is: whether it counts as the end, and which song follows, is decided
  at the restore (§4.3.1), when the length, the repeat mode and the order are known together.

### 4.3 Which song and position

- The saved current item is found by its media index ID when it is a library song, or by its URI when it is an opened
  file. The saved position is applied. The row is not trusted for this: songs may have been added or removed, so the ID
  or URI is what is looked up.
- If the saved item is gone, the saved row selects the item now at that row, clamped to the end of the queue, and the
  position is zero. The saved position belonged to another file, so applying it would start the new item in the middle.
  An empty queue restores nothing.
- Opened files are put back at their saved rows. If the library shrank or grew, they keep their order and move to the
  nearest free rows, so they stay where the user heard them.
- Shuffle and repeat are restored with the item. The exact random order from before the process died is not saved: the
  order is generated again with the saved item first and every other item once after it (A3.6). Turning shuffle off
  after the restore continues in list order from the saved item.

#### 4.3.1 A position at the end of the song (M2b, PIM-68)

- A saved position at the end of its song is not applied. "At the end" means at or past the song's length, or within
  its last 2 %, at most its last 5 s: 0.6 s of a 30-second song, 3.6 s of a 3-minute one, 5 s of anything from 4 min
  10 s on. Such a position leaves nothing worth hearing (the fade-out or the silence after it), and starting there
  either ends the queue at once or, with some decoders, never starts at all: on API 30 a constant-bitrate MP3 without a
  Xing or Info header sought to its very end stays buffering. The share keeps a short song from being skipped when it
  was paused shortly before its end; the 5 s cap keeps the ending of a long song playable, so one paused 10 s before
  its end, with a long fade-out still to come, resumes there.
- Instead the restore moves on as the player would have moved on when the song ended: with repeat one, the same song
  from its start; otherwise the next song of the play order (the shuffle order when it is restored exactly, §4.8; the
  list order otherwise, also when the shuffle order is generated again, which then starts with that song; the check
  against the player's length below follows the player's order instead), the first
  one after the last with repeat all. After the last song with repeat off there is none, and the restore starts that
  last song from its start. The moved start is paused or plays exactly as the restore would have (§4.4).
- The length used is the one the queue item has before the player reads the file: the library's length of the song,
  or the length read when the file was opened (§5.2). When it is not known, the saved position is applied as it is.
  A position more than 1 s past that length is applied as it is too: the player wrote it, so the file was longer than
  the library says (a file replaced by a longer one, or a variable-bitrate MP3 whose length was misjudged), and the
  position may be in the middle of the song. Up to 1 s past counts as the end, since the player's length of the same
  file differs from the library's by rounding and its estimate. The check below decides with the real length.
- Once the player knows the length of the restored item itself, the same rule is checked again against that length,
  once, also when the restore already applied it: it catches an unknown or a wrong length in the library (a file
  replaced by a shorter one, or a position left to it above). If the position is at the end, the player moves on right
  away to the song it would play next in its current order: the same song with repeat one, otherwise the next one of
  its play order with the current repeat mode. With a shuffle order generated again that is the song after it in the
  new order, which starts with the ended song, so the move stays random instead of following the list. After the last
  song with repeat off it starts that song again. So no restore stays buffering or ends at the end of a song. The check
  is dropped when a seek, another song or another queue comes first.
- A restore that moves off the end is a new playback (§11.1): of the next song, or a replay of the same one, which may
  count as a play again. The saved listen progress is not resumed: the saved playback ends at the restore, so a play
  that counted gets its saved listened time written (§11.3, M2b PIM-68). When the check against the player's length
  moves within the same item, the restored playback ends there and a new one starts.

### 4.4 Opening the app and resuming from the system

- Opening PiPlayer after process death shows the saved queue paused, at the saved item and position. The screen's
  controller sends the service a custom `RESTORE` session command after it connects. The service rebuilds the queue off
  the main thread, selects the saved start, prepares it, and stays paused. It calls pause before loading the items, so a
  leftover play-when-ready flag from the previous process cannot make the restored queue start by itself.
- Only PiPlayer's own screen may send `RESTORE`: a controller from another app and the media notification's controller
  cannot. A play request, a tapped song, a newer restore or an open from another app cancels a restore still on its
  way, so a slow restore never replaces what the user already started. If the player already has a queue, the command
  does nothing.
- Restored opened files whose temporary grant has expired are left out before the queue is built. The controllers get
  the same "files could not be opened" message as for a failed open. The rest of the queue is restored normally, and a
  file that opens but fails to decode is treated as a broken song (A2.4).
- A file opened from another app is inserted as A5.1 says. If a restore is still reading the library, the open
  supersedes it and the file starts at once; if the restore already showed the queue, the file goes right after its
  current item. The opened files are then the queue that the next launch restores.
- The system's recent media controls ask for the item to show before playback. The service gives them one item with the
  saved title, artist, album, duration and cover reference, not the queue. Its play button then asks for playback
  resumption: the service rebuilds the whole saved queue, selects the saved item and position, and lets Media3 start it.
- This is the path for the lock screen, the system media controls and a Bluetooth device's play button after Android
  killed the process. It does not publish the queue to the platform session (A2.3); only the restored current item is
  visible.

### 4.5 Headset and Bluetooth buttons after process death

- `androidx.media3.session.MediaButtonReceiver` is declared exported for `android.intent.action.MEDIA_BUTTON`. When no
  session is active after process death, the system sends a hardware key there instead of to the released session.
- On API 26 and later the receiver forwards only the first key-down of play, play/pause and the headset hook, through
  `startForegroundService`. Other keys are ignored there: a service started by a receiver must enter the foreground at
  once, and only a play command can make Media3 do that. Once the service is running, next, previous, play/pause and the
  default double tap of play/pause reach the session as usual (A3.6, A3.7).
- A forwarded play with no saved queue starts the service and then finds nothing to play. The start check of A4.6 stops
  it safely before the system's deadline instead of leaving a foreground service without a notification.
- When the process is killed while playing, the system starts the service again on its own, and a later key reaches
  that running session instead of the receiver. Playback then resumes the same way, in the foreground under its
  notification, and the platform session gets no queue (§2.3).
- The receiver is a manifest component only; the app does not register another receiver for media buttons.

### 4.6 Foreign starts of the service

- The playback service is exported because the system, Bluetooth and other controllers must reach it. Any app can also
  call `startForegroundService` on it. Android then expects a notification within five seconds and kills the process if
  there is none.
- A start is accepted as media when its action is `android.intent.action.MEDIA_BUTTON` with a key Media3 handles, when
  it carries Media3's custom notification action, or when it is Media3's own start with no action and its self-start
  extra. Media3 itself checks the value of that extra and stops a stale one.
- Anything else is foreign, and so is a media button without a handled key or with an extra of the wrong type. If the
  service is not in the foreground, it is stopped at once: the service posts a plain silent notification with the
  foreground flag, removes it, and stops itself for that start ID with `START_NOT_STICKY`. The process therefore ends
  normally instead of being killed for a missing notification.
- If the service is already in the foreground, a foreign start is passed to Media3 and otherwise ignored: playback
  must not stop because another app sent an unknown action.
- A legitimate media-button or Media3 self-start keeps the service only if playback is active or becomes active. Four
  seconds after the start, before the system's five-second deadline, a service that is still not in the foreground and
  has no active playback is stopped the same safe way. A notification action is sent with a plain `startService` and has
  no such deadline; it stops safely only if it finds no queue.

### 4.7 Checks

JVM tests: every snapshot key round-trips through Preferences, schema 1 becomes a library-only snapshot, broken and
malformed opened files are rejected, the saved song wins over the row and a missing one falls back to the row with
position zero, opened files are inserted and restored at their rows, and start intents are classified as media,
notification, self-start or foreign.

Instrumented tests on the API 30, 36 and 37 emulators:

- The state store reads back a snapshot, keeps the latest of two queued writes, clears it, reports a missing file as
  empty, and survives a new store on the same file.
- Through the service: the position is saved every five seconds while playing and at once on pause and seek; a song
  change and both modes are saved; a file set directly by a controller does not replace a saved library queue.
- Opening the app shows the saved queue paused at its song and position with repeat restored, and keeps it paused. A
  play request on an empty player rebuilds the queue and starts at the saved position. A missing saved song starts at
  its row without the old position.
- The end of a song (§4.3.1, §4.2), on the 12-second constant-bitrate MP3 without a header: a song played to its end
  and stopped is saved at zero without listen progress; a saved position at the end of the only opened file, and one
  past the end of a library song whose length is unknown (the check against the player's length), each play that song
  from its start on a system play request instead of ending (API 36) or buffering (API 30); a position at the end of a
  song with a next one opens the app paused at the start of the next song, also when that song's length is unknown
  (the check moves to the next song); a position of 5 s in the 12-second file whose library length is 2 s opens the
  app paused there. The check on a player of its own: at the end it moves to the start of the next song and stays
  paused, or replays the only song; a seek or another queue before the length is known drops it. JVM tests: the
  zone's size, the moves for repeat off, all and one, the restored shuffle order and an unknown length, a position up
  to 1 s past the length moving and one further past staying, and that a moved start resumes no playback.
- Headset next and previous move through the queue and a double tap of play/pause skips forward and keeps playing; the
  exported receiver is declared for the system's media button.
- A foreign action, a malformed media button and a play start with no saved queue stop before the system's deadline
  without killing the process; a foreign start while playing does not stop playback.
- The platform session publishes no queue (read from `dumpsys media_session`) when a queue starts from the app, when a
  media button resumes it through the receiver, and when the key reaches a service that runs without anything having
  asked Media3 for its session, as after the system restarts it; that playback runs in the foreground.

By hand on the phone later: open the app after a force stop and check the paused queue, press play from the lock screen
and a Bluetooth device, use the headset buttons after process death, and send a foreign start with `adb` while watching
that playback is unaffected.

### 4.8 Schema 3: identities, the queue file and the shuffle order (M2a step 8)

Schema 3 replaces what §4.1 to §4.3 say about media index IDs, the saved shuffle order and where the queue lives.

- **Two files.** `playback_state` keeps what changes while playing: the current item, its row and position, shuffle,
  repeat, what the system shows before the queue is read (title, artist, album, duration, URI), and the revision of
  the queue file it belongs to. It is still written every five seconds while playing and at once on the events of
  §4.2. The structure of the queue lives in `queue.bin` under the app's no-backup files and is written only when the
  structure changes: a new queue, an open from another app, shuffle turned on or off, an edit (step 9). It is written
  to a new file that then replaces the old one, so a reader never sees half of it.
- **The queue file** (format 3 since M2b, PIM-31; formats 1 and 2 are still read) holds its revision, the library ID (library.md §8.4),
  the entries added by edits, the edit journal, the up-next run (§9.4) and, while shuffle is on, the play order. The compact request and the opened files at their rows stay in
  `playback_state`, as in schema 2, because they are small.
  An entry of the queue is named by a key: a library song by its file ID, an opened file by its place in the opened
  list, an added entry by a number that the queue file hands out once.
- **The current item** is saved as a track reference, the form of a playlist entry (TI §10.2): its file ID, its
  identity when it has one, its content key, its place (volume, relative path, display name) and its length. A
  restore finds it by the file ID when the library ID is the same and that file still has the place, otherwise by the
  identity's current key, then by the saved key, then by the place with a length within 1 s; among several files with
  the key, the one at the saved place wins. Only then does the saved row count, with position zero, as in §4.3. So the
  position survives a moved or renamed album, an index rebuild and a library rebuild, also after a new app version
  whose library database starts empty, as long as the file is still at its place or its key is known again.
- **The shuffle order** is saved exactly: the keys of the queue's entries in play order, those already played
  included. A restore gives the player the same order. When the library changed meanwhile, the entries that are still
  there keep their order, the gone ones leave, and new ones (the compact request is read again, §4.2) go to random
  places after the current item, so they are still to come. When the library ID differs, file IDs mean nothing and
  the order is generated again with the current item first, as before. A current song that moved and has another file
  ID now keeps its place in the order. The library ID saved is the one the songs of the queue were read under, so a queue
  that outlived a rebuild with new IDs is not taken for a queue of the new library.
  A song that a playlist holds twice stands in the saved order under one key twice, so the keys alone do not tell
  which copy was playing. `playback_state` therefore also keeps the current item's place in the play order (key
  `play_position`, M2b, PIM-31; schema 3 stays, a snapshot without it restores as before): at a restore the current
  copy takes that place, and the other copies take the remaining places of their key in row order. So the songs before
  it stay played and those after it are still to come, and the move off the end of a song (§4.3.1) follows the same
  order. A place that names another song now (the list changed) is not trusted, and the copies take their places in
  row order. The copies other than the current one play the same file, so which of them takes which place changes
  nothing that is heard.
- **The edit journal** (filled since step 9, §9) lists the edits in the order they were made: insert entries after an entry,
  remove an entry, move an entry after another. Each edit names entries by their keys, not by rows, and keeps the row
  it was made at as a fallback, so it still applies when the compact request reads a changed list: an insert whose
  entry is gone goes to its row, a removal or a move of an entry that is gone does nothing. A song that a playlist
  holds twice (library.md §16.4) stands in the queue under one key more than once; then the rows tell its copies apart
  (M2b, PIM-31): a removal takes the copy nearest its row, a move the copy nearest the row it came from, which format 3
  records with each move, and an insert or a move after such a song goes after the copy nearest the row right before
  its own (the earlier of two as near). On an unchanged list each of these rows is exactly that copy's, so the restored
  queue is the edited one; on a changed list the nearest copy is the best guess. A move read from format 1 or 2, which
  lacks the row it came from, takes the first copy, as those versions did. Added entries carry their
  track references, so they survive a library rebuild like the current item. A journal of more than 200 edits
  is folded at the next restore (§9.4):
  the queue file then holds every library entry as an added entry, the opened files stay at their rows in
  `playback_state`, which holds no compact request any more, and the play order names the same entries under their new
  keys. From then on the queue is a fixed list that no longer follows the library.
- **Schema 2** files are still read: their compact request's start ID and the saved song ID are media index IDs, which
  a restore turns into file IDs through `audio_file.media_store_id`; the order is generated again. Schema 2 and 1
  files are rewritten as schema 3 at the next save. The queue file is written before `playback_state`, which names its
  revision; a queue file of another revision (the process died between the two writes), a damaged one or one of a
  format it does not know is ignored, and the queue starts from the snapshot's request and opened files as in schema 2.
- **Checks.** JVM tests: the queue file round trip and a damaged or unknown file; the track reference resolution in
  its order; the shuffle order restored exactly, with gone entries left out and new ones only after the current item, and
with a song twice in the queue the playing copy at its saved place, the later copy and the earlier one;
  a library ID that differs; the journal: inserts, removals and moves on an unchanged and on a changed list, a missing
  anchor falling back to the row, folding after 200 edits; schema 2 to 3. Instrumented tests on the API 30 emulator,
  through the service: a shuffled queue is restored in the same order after the process is gone, also with a song twice
in it, by rows, whichever copy was playing; the current song is
  restored after its file moved to another folder, after an index rebuild with new IDs and after a library rebuild; a
  20 000-song queue still starts within 1 s on the phone (§2.3).

## 5. Files opened from other apps

### 5.1 Opening and the queue

- PiPlayer advertises `ACTION_VIEW` for `content://` audio: `audio/*` and `application/ogg`, with the default
  category. It rejects `file://` because another app could name any file PiPlayer can read.
- The Android share target uses `ACTION_SEND` for one audio file with a `content://` URI and a read grant. It opens
  the identification review without changing the playback queue. `ACTION_SEND_MULTIPLE` is not advertised. An
  explicit `ACTION_SEND_MULTIPLE` intent still uses the playback route below.
- The activity is `singleTop`: a file manager sends a second file to the running activity through `onNewIntent`.
- URIs come from `Intent.data`, `ClipData`, `EXTRA_STREAM` and an `EXTRA_STREAM` list. Their order is kept and
  duplicates are removed. Only `content://` URIs are played.
- Files are inserted right after the current item. The first opened file becomes current and starts playing, the other
  files follow in intent order, the old current stays immediately before them, and the rest of the old queue follows.
  If the player is empty, the opened files are the whole queue.
- Opening a file while PiPlayer is in the background brings the activity forward; playback does not wait for the screen.
  The activity sends the URIs to the service with the internal `OPEN` session command, which only PiPlayer's own screen
  may send (A1.4).
- A cold open-with launch starts the files at once. If the screen's restore of the saved queue is still reading the
  library, the open supersedes it; if the restore already showed the queue, the files go right after its current item.
  The queue is then saved as usual, so the next launch restores it.
- A file that cannot be read is skipped and counted; if none can be read, the command fails and the screen shows a
  message. An opened file is never added to the music library or to the media index.

### 5.2 Tags and cover

- The service reads title, artist, album and duration with `MediaMetadataRetriever` before inserting. A missing title
  falls back to the display name without its extension, then to the URI.
- The queue item carries those tags. ExoPlayer reads the embedded cover from the file, and the screen decodes it as for
  a library song. No artwork is stored in the snapshot.
- Reading tags blocks, so it happens off the main thread. A library queue still expands on its own thread, so opening
  files does not delay the 1 s start bound of A2.3.

### 5.3 Saving and restoring opened files

- The snapshot is schema 2. It stores the optional library request, the opened files with their final rows, and the
  current item. Schema 1, which had only a library queue, migrates to an empty opened list.
- Restoring puts opened files back at their saved rows. If the library changed, they keep their order and move to the
  nearest free rows. The current opened file is found by URI; a library current item by its media index ID.
- A temporary grant ends with the process. At restore, each opened URI is checked; files that cannot be opened are left
  out, and the controllers get the "files could not be opened" message. The rest of the queue is restored. A file that
  opens but fails to decode is treated as a broken song (A2.4).
- A provider that offers a persistable grant keeps the file readable after process death. PiPlayer takes such grants
  when files are opened and releases them when the files leave the queue. A provider that offers none leaves a
  temporary grant, which lasts only while the process does.
- A 20 000-song library queue still saves one compact request plus the few opened files; the opened list is not a
  second copy of the library.

### 5.4 What other apps cannot do

- Other apps cannot send `OPEN` or `RESTORE`. They may connect and control playback as A1.4 says, but the media
  notification's controller, which runs in PiPlayer's process, cannot send them either.
- Another app cannot make PiPlayer open a file with PiPlayer's permissions: `onAddMediaItems` still accepts only
  PiPlayer's own items.
- A `file://` URI is refused even when an explicit intent carries it, and the manifest does not match it.

### 5.5 Checks

JVM tests: opened files are inserted after the current item and keep their rows when the library changes; a pure opened
queue has no gaps; a changed library restores opened files near their saved rows; the current opened file is found by
URI; schema 2 and schema 1 snapshots round-trip; malformed opened files are rejected.

Instrumented tests on the API 30, 36 and 37 emulators:

- The open-with parser reads `data`, `ClipData`, `EXTRA_STREAM` and a stream list in order, removes duplicates and
  refuses `file://`.
- The manifest advertises `ACTION_VIEW` for `content://` audio and `application/ogg`, and not for `file://` or
  non-audio content.
- Through the service: files open right after the current song and the first one plays; several files keep their
  order; a pure opened queue starts playing; unreadable files are skipped and counted; only PiPlayer's own screen may
  send `OPEN`.
- Restore puts library songs and opened files back in order, starts at the current opened file, and rebuilds them for a
  system play request. An opened file whose URI is gone is left out with a message.
- An end-to-end open-with intent through `MainActivity` with a real `content://` file inserts it after the current
  song, saves the mixed queue, and restores the pure opened queue on a system play request.

By hand on the phone later: open a file from Files while a song plays, open several files at once, open one while
PiPlayer is in the background, force stop and reopen, and open a file whose temporary grant has expired.

## 6. Sleep timer, stop after current, effects (M1 step 6)

### 6.1 Buttons

- Now Playing has a second row under its controls: the sleep timer, "Stop after current track" and the Equalizer.
  The timer button shows the time left next to its icon while a timer runs. The Equalizer button always opens
  PiPlayer's own controls (§6.9) and retains its `now:equalizer` customization identifier.

### 6.2 Setting the sleep timer

- The timer button opens a sheet: two wheels, hours (0 to 23) and minutes (0 to 59), that turn round in both
  directions; under them ready-made times as chips, from the longest to the shortest: 1:30, 1:00, 0:45, 0:30, 0:15. A
  chip sets the wheels to its time; the chip that matches the wheels is outlined. There are no seconds.
- A checkbox "Finish the current track" and a Start button, which is disabled at 0:00.
- While a timer runs, the sheet shows the time left instead of the wheels, whether it finishes the track, and a button
  that cancels it. Cancelling keeps the sheet open with the wheels, so that a new timer can be set at once; starting
  one closes the sheet. Starting a timer replaces the running one.
- The sheet keeps its last choice, hours, minutes and the checkbox, in the app's settings as soon as it changes,
  whether or not a timer was started, so that the next evening's timer is one tap away, also after the app was closed.
  The first time it shows 0:30 without the checkbox.

### 6.3 What the timer does

- The timer counts real time, also while playback is paused, and lives in the playback service: closing the screen
  does not stop it. It is lost when the process dies, and with it the playback it was meant to stop.
- Without "Finish the current track": the volume falls over the last 10 s before the time is up, smoothly in steps
  of the ear (from the player's own volume down to -50 dB), and at the time playback pauses. The queue, the song and its
  position stay, and the player's volume comes back at once, so the next play starts at full volume. The fade uses the
  player's own volume, never the device volume, and multiplies with ducking for prompts.
- With "Finish the current track": when the time is up while music plays, the song that is then playing plays to its
  end, without a fade, and playback stops on the next song, as "stop after current track" does (§6.4). A song skipped
  to by hand in the meantime is the one that finishes.
- A pause while the volume falls or while the song is being finished (by the user, a disconnected output, another
  player taking audio focus) ends the timer and restores the volume. Skipping songs does not. A call holds playback and
  so lets the timer run out, which is meant at bedtime. A timer that is up while nothing plays just ends. The pause
  for a snippet of the review card is a hold that the timer treats as playback (TI §6).
- While the music plays, the player's wake lock keeps the timer on time with the screen off and the device dozing.

### 6.4 Stop after current track

- A toggle: when the song that plays ends, playback stops and moves to the next song without playing it, paused at its
  start, so that play starts that song. The next song is the one repeat and shuffle would play: the next of the list or
  of the shuffle order, the first again with repeat all at the last song, the same song from its start with repeat one.
  After the last song with repeat off there is none, and playback stays at the end of the last song.
- Turned on, it is kept in the app's settings until it has stopped playback or is turned off: it outlasts a closed
  app and a killed process, and applies to the queue restored afterwards (§4). Like the saved queue, the setting stays
  out of backups and transfers to another device.
- It turns itself off once it has stopped playback, or when the user turns it off. Changing the song by hand (a skip,
  previous to another song, a new queue, an opened file, a broken song skipped) keeps it on: it then stops after the
  song that plays.
- It only turns on while there is a current song.

### 6.5 Who may set them

- Both are commands of PiPlayer's own screen (`SLEEP_TIMER`, `STOP_AFTER_CURRENT`), refused for other apps and for the
  media notification's controller, like `RESTORE` and `OPEN` (§4.4, §5.4). Their state goes as session extras to
  PiPlayer's own controllers only, never into the platform session that other apps read.
- The timer is not saved; "stop after current track" is saved on its own, apart from the queue (§6.4).

### 6.6 Effects

- Media3 does not announce the audio session to effect apps itself. The service announces PiPlayer's session
  (`ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` with the session ID, PiPlayer's package and the music content type) once
  the player has its session ID, and again whenever playback starts, so that an effect app that was restarted takes
  the session back. It closes the session (`ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION`) when the service is destroyed,
  not on pause, so that effects are there at once on play. The broadcasts are implicit; Android lets them through to
  effect apps in the background.
- Effects belong to the session, not to a song, so they stay across songs, gapless joins and format changes. Offload
  stays off. A multichannel file played on an external output without a mixer (HDMI, some USB) may play without them.
- "Open Android equalizer" inside PiPlayer's equalizer opens the device's panel
  (`ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL`) for PiPlayer's session. PiPlayer starts it for a result and checks
  whether the device offers a panel each time the app resumes. The manifest declares the action under `<queries>` to
  see whether a panel exists. On the owner's S24 Ultra the panel is Samsung's SoundAlive, and no app there declares a
  receiver for the session announcements (Samsung's own effects presumably apply to the whole output; to be heard on
  the phone). The emulators have AOSP's MusicFX, which opens PiPlayer's session on the announcement.

### 6.7 Accessibility

- The timer button is labelled "Sleep timer" and states the time left; the toggle "Stop after current track" with the
  state on or off; the Equalizer button "Equalizer". Each wheel is labelled "Hours" or "Minutes", states its value
  ("1 hour", "30 minutes") and can be adjusted by accessibility services; each chip reads its time in words.

### 6.8 Checks

JVM tests: the fade curve; the timer's rules on a fake clock (no change before the fade, the fade to the deadline, a
late tick after deep sleep, a pause or cancel during the fade, finish-track mode, a timer that is up while paused); when
"stop after current" turns itself off; the chips' order and matching.

Instrumented tests on the API 30, 36 and 37 emulators:

- The sheet and buttons on a test player: wheels, chips longest first, the outlined chip, Start disabled at 0:00, a
  start sends the time and the checkbox, the running timer with its time left and cancel, the toggle, and the
  labels and states. The Equalizer opens PiPlayer's controls, which share their active settings between modes.
- Through the service: a short timer fades and pauses at its time with the volume restored and the queue and position
  kept; a pause during the fade ends the timer; finish-track mode stops at the song's end on the next song; stop after current stops
  at the end of the song on the next song at its start, turns itself off, and play goes on from there; a skip keeps it
  and it stops after the song skipped to; repeat one stops on the same song; the last song stays at its end; the commands are
  refused for other apps and the notification's controller; the state reaches only PiPlayer's controllers.
- The session is announced with PiPlayer's package and session ID and closed when the service is destroyed; the
  separate Android equalizer button starts the panel intent for PiPlayer's session (intercepted).

By hand on the phone: a 5-minute timer with the screen off, the fade by ear (also during a navigation prompt and over
Bluetooth), stop after current, and opening SoundAlive from PiPlayer's equalizer.

### 6.9 PiPlayer equalizer (PIM-39)

The Equalizer opens in its simple mode on first use. Both modes control the same enable switch, preset selection,
bass and treble. Advanced mode adds preamp, clipping protection and the curve editor. The built-in curve has ten
bands at 31.25, 62.5, 125, 250, 500, 1000, 2000, 4000, 8000 and 16000 Hz. The parametric editor adds, edits,
enables and removes filters by type, frequency, and the gain and width fields that apply to that filter. Imported
octave bandwidth and shelf corner frequencies remain editable. An imported GraphicEQ response keeps each
frequency point editable. Native and Android equalizers can be active together.

PiPlayer applies its equalizer to the decoded PCM16 stream for music, radio and preview playback. The existing
decoder and sink can convert higher-precision PCM before the equalizer. Encoded passthrough keeps its direct
output path and bypasses PiPlayer's equalizer. PiPlayer bypasses filters whose calculated center frequency is at or above the stream's Nyquist frequency. GraphicEQ uses a finite filter to approximate the saved response, which smooths details narrower
than its frequency resolution.

Bass and treble each accept -15 to +15 dB. Preamp accepts -60 to +24 dB and the limiter is on by default. Curve
gain accepts -24 to +24 dB, editable frequency 10 to 24000 Hz, Q 0.1 to 20 (30 for notch filters), and octave
bandwidth 0.05 to 6. Parametric curves accept up to
128 filters. GraphicEQ sorts up to 512 distinct frequency points and interpolates linearly on a logarithmic
frequency axis. The endpoints extend to the frequency range edges at constant gain.

The file picker opens UTF-8 GraphicEQ, Equalizer APO and PiPlayer presets. GraphicEQ uses semicolon-separated
frequency and gain pairs. Equalizer APO import accepts a static chain shared by all channels. It sums preamp
lines in dB and accepts comments, numbered or unnumbered filters, and filters marked off. It supports
`PK`, `PEQ`, `Modal`, `LP`/`LPQ`, `HP`/`HPQ`, `BP`, `NO`, `AP`, and the `LS`/`LSC` and `HS`/`HSC`
shelves. The playback sample rate determines the response of filters using `BW Oct`. Shelf filters
accept Q or a slope in dB per octave. `LS` and `HS` use a corner frequency when Q or slope is specified
and a center frequency when neither is supplied. Frequencies accept a dot or comma as the decimal mark
and an optional nonbreaking space between thousands groups. For example, `20.125` and `20,125` both
represent 20.125 Hz.

Import validates the complete file before applying settings. Script directives such as `Include`, `Device`,
`Channel`, `Convolution` and coefficient-based IIR are rejected, along with mixed curve types, out-of-range
values and unsupported PiPlayer preset versions.
[Equalizer APO configuration reference](https://sourceforge.net/p/equalizerapo/wiki/Configuration%20reference/#filter)

Saved presets hold a name, stable UUID and complete equalizer snapshot independently of the current settings.
A saved preset can be selected, renamed, updated from current settings, deleted and exported from Manage saved
presets. The standalone JSON uses `format: "piplayer-equalizer"`, `version: 1` and a `preset` object with
`id`, `name` and `equalizer`. Import adds and applies a valid named preset together. An existing preset with
the same ID or name must exactly match before it can be applied without adding a copy.

## 7. Crash reports (M1 step 7)

PiPlayer keeps its own crash reports on the device and offers them for sharing on the next start. It has no crash
reporting service and sends nothing by itself: a report leaves the device only when the user shares it.

### 7.1 What is caught

- Kotlin and Java crashes, in every process of the app: PiPlayer's own handler writes the report in the crashing
  process, then hands the crash on to Android's handler, so that Android still records it and ends the process as it
  would. The handler is installed first thing in the application object, before anything else of the process runs.
- Freezes (ANRs) and native crashes (TagLib, Chromaprint, the platform's codecs), which kill the process before any
  code of the app can react: Android keeps a record of how each process ended (`ApplicationExitInfo`), and the main
  process reads it at its next start. An ANR record carries the threads' stacks as text. A native crash carries a
  tombstone from Android 12 on, which PiPlayer turns into text: the signal, the cause, the abort message and every
  thread's backtrace with file, function, offset and build ID, laid out as Android's own crash dumps are, so that the
  usual tools can symbolize it. Android 11 keeps no tombstone for apps, so there the report holds the record alone.
- Other ways a process ends (the system reclaiming memory, the user stopping the app, an update) are not crashes and
  make no report.
- Each record is reported once: the reports remember which records they have seen. Records from before the first
  start of a build with crash reports are not reported. A Java crash that the handler has written is not reported a
  second time from its record; the record's details are added to the report instead.

### 7.2 Reports

- A report is plain text: the app's version and build, the device, Android's version and build, the process, the
  time, the kind (crash, native crash, ANR), then the stack trace (with its causes) or the trace. The text stays as it
  is: messages may name files and songs, which is why the user sees the whole report before sharing it.
- An ANR trace is kept up to 4 MB, and the report says where it was cut; a tombstone larger than 8 MB is not read. A
  trace that cannot be read leaves a report with the record and the reason.
- The newest 5 reports are kept in the app's private storage; older ones are deleted. They stay out of backups and
  transfers to another device.

### 7.3 On the next start

- When there are reports the user has not seen, the app shows a dialog: "PiPlayer stopped unexpectedly last time",
  with the kind and time (or how many reports there are), and Share, Show report and Close. It appears once for those
  reports, whatever the user chooses.
- Several new reports are offered together as one text, newest first.
- Show report opens the full text on a screen of its own, selectable, with Share and Copy.
- Share opens the system share sheet with the report as a text file and, up to 32 000 characters, as text too (longer
  text is cut at a line and says so). The share sheet has no Copy button once a file is attached; the report screen's
  Copy puts up to 100 000 characters on the clipboard.

### 7.4 Checks

JVM tests: the handler writes a complete report and then hands the crash on exactly once, also when it cannot write,
and ignores a crash within the crash; the report text; which exit records make a report (kinds, seen records, the
first start, a Java crash already written); turning records into reports (a decoded tombstone, an unreadable one, an
ANR trace cut at its limit, a trace that cannot be opened, Android's record added to the handler's report); keeping
the newest 5; the tombstone decoder on hand-made tombstones; cutting the shared text; the backup exclusions.

Instrumented tests on the API 30, 36 and 37 emulators: the installed handler is in front of Android's (in the tests,
in front of the test runner's, which hands on to Android's); the dialog appears once
for new reports, and Close, Show report and Share work; the share intent carries the text and a readable file; the
report screen scrolls to the end of a long report.

End to end, run by hand with `-e crashTests true` (they crash test processes, which Android counts against the app if
repeated within minutes): a Java crash and a native crash in debug-only processes give one report each, with Android's
record; on API 31 and later the native report has the decoded tombstone, with the signal and the backtrace.

By hand on the phone: the dialog after the end-to-end crashes, and sharing a report to email, Telegram and Files.

## 8. Gapless playback (M1 step 8)

Songs of an album that run into each other play as one stream: no silence, no repeated or lost audio where one song
ends and the next begins.

### 8.1 How

- Encoders add silence: a delay at the start of a song and padding to fill its last frame. The player trims both by what
  the file says, and keeps one audio output across songs of the same sample rate and channel layout, so the joined
  audio is the original to the sample. Offload stays off (§6.6), so the player trims also with the screen off.
- Per format:
    - MP3: the LAME (Xing or Info) tag, which LAME and ffmpeg write, or iTunSMPB. An MP3 with neither gets nothing
      trimmed.
    - AAC in MP4 or M4A: iTunSMPB, as iTunes writes it, or an edit list, also the one ffmpeg writes, which ends on a
      last frame shortened to the song's end. Media3 before 1.12.0-beta01 took the padding of that layout as the
      frames' length minus the edit's end, which comes to nothing, so the rest of the last frame played (0 to 1023
      samples, up to 23 ms at each join); 1.12.0-beta01 trims it exactly (androidx/media#3489, reported by PiPlayer).
    - Raw AAC (ADTS) carries no gapless information: each join keeps the encoder's delay and padding.
    - FLAC and WAV: nothing to trim.
    - Opus in Ogg: the pre-skip, and the end of the last page.
- The last song's padding is trimmed too.
- A song with another sample rate or channel layout than the one before it gets a new audio output, which Media3 fades
  in over 20 ms: a short gap. Within an album in one format and rate this does not happen.
- Media3 1.11 shifted every join of an MP3 with a LAME tag by 529 samples and kept the end of every Opus song
  (1.12.0-alpha01 fixed both). PiPlayer uses 1.12.0-beta01 and moves to 1.12.0 once it is stable, before its first
  public release.
- The Media3 version rule: each move (an alpha, a beta, a release candidate, the stable release) is its own commit
  with an A/B run. The full instrumented suite runs on CI on API 30 and 36 with the old and the new version and is
  compared class by class, flaky reruns included; the quiet timing pass and `ScreenOffGaplessTest` (opt-in, it turns
  the screen off) run on a local emulator, their journals compared. A test that pins a Media3 behaviour (the AAC from
  ffmpeg, an in-place replacement below, the restored items of §4.4) is reviewed when it turns red, and the move stays
  out of `main` while anything regresses that PiPlayer cannot fix safely.
- Versions: M1 moved from 1.11.1 to 1.12.0-alpha01, and alpha01 to alpha02 kept the journals of `GaplessTest` and
  `ScreenOffGaplessTest` byte for byte. M2a and M2b closed on 1.12.0-alpha02. M3 step 8 (15.11.2026) moved to
  1.12.0-beta01 (of 11.11.2026). Rollback: `media3` in `gradle/libs.versions.toml` back to 1.12.0-alpha02,
  and `app/src/androidTest/assets/gapless/fixture.json` restored from commit e952e5a, which gives the ffmpeg AAC
  album back its late samples, `"late": [763, 488, 913, 921, 195]`. The fixtures are not generated again: the
  generator encodes every album anew with whatever encoders are installed and can change the reviewed files.
- The A/B of 1.12.0-beta01 (CI, API 30 and 36, 15.11.2026). On alpha02 all 986 app and 115 native tests passed, with
  no flaky rerun. With the new tests on alpha02, only the ffmpeg AAC album of `GaplessTest` failed, by 3 280 samples
  too many (the sum of its late samples), and the two new `SessionMetadataTest` tests passed. On beta01 the ffmpeg AAC
  album lines up, the new tests pass, and every other class passes as on alpha02, among them `GaplessTest`,
  `DecodingFixturesTest`, `DecodingEdgeCasesTest`, `SessionMetadataTest`, `PlayTrackerTest`, `RestoredEndCheckTest`,
  `PlatformQueueTest` and the playback service tests. One beta01 run failed once, on API 36: `TaggerCrashTest`,
  which CI runs alone with no retry, found Android's exit record of `:tagger` as `REASON_SIGNALED` instead of
  `REASON_CRASH_NATIVE` (run 43710916659). PiPlayer's own part held in that run: the read came back as a crash and
  the file was counted once as unsafe, and `CrashEndToEndTest` got its native crash report with the tombstone. The
  exit reason is what the system records for the death of `:tagger`, a process with native tag calls only and no
  Media3 in it, so the failure is counted as flaky and not as a Media3 regression. With the same tagger code and Media3,
  the test passed on both API levels in the beta01 runs before and after it (43707467930 and 43713860938), and on every alpha02 run.
  If it fails again, it is looked into on its own. One test needed a correction: `ExactDurationDeviceTest`
  compares the walk of an MP4 cut off in the middle with what the decoder makes of it, and that fixture is AAC as
  ffmpeg writes it. The decoder now also trims the padding Media3 reports (512 samples, 11 ms) from the cut end, where
  the file holds audio rather than padding: 32 ms against a tolerance of one AAC frame (24 ms). The walk did not
  change, and the test adds the trimmed padding back to the decoded length, after checking that it is at most one
  AAC frame (1 024 samples), so a wrong padding value fails instead of moving the reference. On alpha02 that padding
  should be 0; this form of the test has run on beta01 only. The runs' journals are in CI artifacts that
  need a sign-in, so the class results stand for them; `ScreenOffGaplessTest` is opt-in and does not run on CI.
  Still to do on a local emulator before the move reaches `main`: the quiet timing pass and `ScreenOffGaplessTest`
  on both versions, journals compared. The alpha02 leg runs in the rollback state above, alpha02 together with the
  `fixture.json` of e952e5a, never alpha02 with the fixtures of beta01. `ScreenOffGaplessTest` takes the albums with
  no late samples, so on alpha02 it leaves the ffmpeg AAC album out, and on beta01 it also runs that album, which has
  never played with the screen off before; its join must come out exact. The two journals are compared over the
  albums both runs share, and the ffmpeg AAC album is checked on its own.
  `ScreenOffGaplessTest` was run on the local API 30 emulator on 15.11.2026: on alpha02 in the rollback state, 4 of 4
  albums; on beta01, 5 of 5. Over the four albums both runs share, the journals agree: the same decoders, one audio
  output per album, every song change automatic, no underrun. The ffmpeg AAC album on beta01 plays the same way and
  its joins are exact. The quiet timing pass on both versions is still to run, on a quiet host.
- A queue item replaced in place with new metadata for the same file (title, artist, album, length, cover URI) is not
  prepared again: no new load, decoder or audio output, no state change, song change or jump, and the position runs
  on. `SessionMetadataTest` checks it on each version, because the refresh after a decision (track-identification.md
  §7.1) relies on it.
- After the system restarts the service with no intent and no session added yet, Media3 since 1.12.0-beta01 asks
  `onGetSession` itself, with a placeholder controller marked as crash recovery, and adds the session
  (androidx/media#3490, reported by PiPlayer). PiPlayer adds its session as soon as it builds it (§2.3), so its
  session list is never empty there and that path does not run; `onConnect` never sees the placeholder, which only
  `onGetSession` gets, and `onGetSession` returns the one session for any controller. The own early add stays:
  `PlatformQueueTest` checks the platform session's queue with it, and dropping it would need a test of a real sticky
  restart, which an instrumented test cannot cause.

### 8.2 The fixture

- One continuous 12 s piece, stereo, 16-bit, computed from a formula, so that the tests compute it too: on the left a
  slow logarithmic sweep, a steady tone and a chirp from 2 to 12 kHz each half second that pins an alignment to the
  sample; on the right a falling sweep and a low tone.
- It is split at fixed times into 5 songs, one under a second, none a whole number of any encoder's frames (576, 1024,
  1152, 960 samples) or FLAC blocks, and encoded as albums: FLAC, MP3 (LAME, variable bitrate), AAC in M4A with
  iTunSMPB and no edit list, Opus in Ogg (the piece computed at 48 kHz), and AAC as ffmpeg writes it (an edit list
  ending on a shortened last frame).
- `scripts/generate_gapless_fixtures.py` makes the albums and checks each file's gapless information against the true
  length of its song (the LAME tag, iTunSMPB, the edit list and frame table, STREAMINFO, the pre-skip and last
  granule). The files (1.5 MB) are in the repository like the other fixtures.

### 8.3 Checks

Instrumented tests on the API 30, 36 and 37 emulators and the owner's phone. Each album plays through the service's
player with its output copied after trimming:

- The left channel lines up with the piece to the sample: in windows of 4096 samples before and after every join and
  at both ends, the best match with the formula is at an offset of 0 (searched 1100 samples either way).
- The FLAC album is the piece bit for bit (MD5).
- Exactly the piece comes out, one audio output
  serves the album, and every song change is automatic. On the phone no underrun; the emulators only log underruns,
  which their host's audio causes.
- AAC from ffmpeg lines up like the others. On Media3 before 1.12.0-beta01 each join was late by exactly the rest of
  the song's last frame, and the test held that until the fix arrived.

A debug build keeps an audio journal (`files/debug/audio-journal.txt`): the decoders, each new audio output, every
song change and every underrun. Through the service with its default settings, the FLAC album plays through with
automatic song changes, no pause and one audio output. With `-e screenOff true`, the albums play through the service
with the screen off, one audio output each and no underrun on the phone.

By hand on the phone: one of the owner's albums (MP3 with a LAME tag) with the screen off and earbuds, no gap heard.

## 9. Queue editing and own shuffle (M2a step 9)

### 9.1 Adding songs

- Every song row has "Play next" and "Add to queue" in its menu, above "Go to album", "Go to artist" and "Go to folder".
  Album, artist and folder rows of the tabs and pages have a menu with the same two entries, and so has the top bar of
  an album, artist and folder page. An album adds its songs by disc and track, an artist and a folder (with all its
  subfolders, as "Play all, with subfolders") in the sort kept for that kind of list (library.md §6.3), without the
  page's search. Since M2b these menus also have "Add to playlist" right after "Add to queue", and playlist rows and
  pages have "Play next" and "Add to queue" for the playlist's available entries in order (library.md §16.3). Genre rows
  and the top bar of a genre page have "Play next", "Add to queue" and "Add to playlist" too; a genre adds its songs in
  the order kept for genre pages (library.md §19.2).
- The track menu (M2b, PIM-65; decision). Wherever a song of the library has a menu, it is one menu with its entries in
  one order:
    1. "Play next", 2. "Add to queue", 3. "Add to playlist",
    4. "Go to album", 5. "Go to artist" (one entry per artist), 6. "Go to folder",
    7. "Add to favorites" or "Remove from favorites" (library.md §15.2),
    8. "Choose cover" and, when the song has one, "Remove own cover" (library.md §13.2),
    9. "Identify" (M3, TI §6), which opens the review of the song,
    10. "Details" (library.md §18), always last of the song's entries. "Edit tags" (M4b) will go between "Identify" and
       "Details".

  Entries that need what a place does not have are left out there, and a place's own entries come after the song's:
    - Song rows of every list and page (the Songs tab and its search, album, artist and folder pages, and the lists that
      later steps add): the whole menu.
    - Rows of a playlist page: the whole menu for an available entry, then "Move up", "Move down" and "Remove from
      playlist"; an entry that is not in the library has only the last three, because it has no file to go to or describe.
    - Rows of the queue screen (§9.2): the whole menu, then "Remove from queue". A file opened from another app has
      "Identify" (from M3), "Details" (library.md §18.5) and "Remove from queue".
    - Now Playing: a "More options" button at the right of the top row, after the queue button, opens the menu of the
      current song without "Play next" and "Add to queue" (the song is the one playing) and without the favorite entry
      (the heart toggle sits beside it). A file opened from another app has "Identify" (from M3) and "Details". From M3
      the top row also has an "Identify" button for the current song or opened file (TI §1, §6).
  An entry whose song has no tags read yet stays: "Add to favorites" and "Choose cover" then say that the tags are still
  being read (library.md §13.2, §15.2), and "Details" shows what the index knows.
- "Play next" puts the songs right after the current one. "Add to queue" puts them after the current song and after
  the songs already added that come right after it: the songs added by "Play next" and "Add to queue" that have not
  played yet form an up-next run behind the current song, and "Add to queue" extends it. A song played, or passed by a
  jump to a later song, leaves the run. Without such a run "Add to queue" also goes right after the current song, so a
  song added to a 20 000-song queue plays soon rather than after the whole list.
- A song already in the queue is added again as another entry. A message says what happened: "Plays next: <title>" or
  "Added to queue: <title>" for one song, with the number of songs for more.
- With an empty player the songs become the queue, paused at the first of them: the mini player shows it and nothing
  plays until the user presses play.
- The songs are read by the service off the main thread, from the library as the request names them. Only PiPlayer's
  own screen may add songs this way, as it alone may restore the queue (§4.4).

### 9.2 The queue screen

- A "Queue" button on Now Playing opens the queue screen: every entry of the queue in the order it plays, the shuffle
  order while shuffle is on, the current song marked and shown when the screen opens. A tap plays that entry.
- Each row has a handle to drag it to another place and a menu with "Remove from queue" (since M2b after the track menu's
  entries, §9.1); a swipe to either side removes it too. TalkBack offers "Move up" and "Move down" on each row in place of the drag. A removal shows "Removed: <title>"
  with "Undo" for a few seconds; undo puts that entry back where it was, in the list and in the play order, as long as
  the queue has not changed since (another removal, an edit, a new queue, shuffle turned on or off). A newer message
  replaces the one shown. Removing the current song plays the next.
- A drag while shuffle is on changes the play order, not the list underneath: turning shuffle off afterwards goes on in
  the list's order from the current song. With shuffle off a drag moves the entry in the list.
- A tap on a song in any list still replaces the whole queue, edits included, without asking.
- Since M2b entries can be selected (library.md §20, §9.6): while selecting, rows have no handle and no "Move up" or
  "Move down" action, swiping does not remove, and a tap selects instead of playing.

### 9.3 Own shuffle order and "Play next"

- Songs added while shuffle is on go to the same place in the play order as in the list: right after the current song,
  or after the up-next run. They are not scattered.
- The up-next run stays right after the current song when shuffle is turned on: the new order is the current song, the
  run in its order, then the other songs shuffled. Turning shuffle off goes on in list order, where the run already
  follows the current song.
- A file opened from another app goes right after the current song in the play order too, before the run, and plays
  (§5.1): nothing of the order is skipped. Songs that a controller adds by itself go to random places after the current
  song and the run, never among songs already played.
- After a restore (§4.8) the order and the run are the saved ones; new songs of the compact request go to random places
  after the run.

### 9.4 What is saved

- An edited queue is the compact request (§2.3) with the edit journal and the added entries of the queue file (§4.8).
  An added entry has its own media ID, the file ID and the entry's number (`<file ID>/a<number>`), so that a song added
  twice is two entries; a song's file ID marks the playing song in the lists either way.
- The journal names entries of the library and added ones. Its rows count only those entries: files opened from other
  apps are not in it and keep their rows in `playback_state` as the queue has them now, so they are put back at the end.
  Removing or moving an opened file changes only its row.
- The queue file (format 2 on) also holds the up-next run's entries, and since format 3 (M2b, PIM-31) each move also
  keeps the row it came from among the entries the journal counts, so that a move of a song that stands twice replays
  on the right copy (§4.8). Format 1 files are still read without a run, format 1 and 2 files without those rows.
- Every edit writes the queue file and then `playback_state`; a queue of added songs only has no compact request.
- An edited queue restored under another library ID keeps its added entries, found by their track references, leaves
  out the edits that name library songs by file ID, which would now name other files, and is folded at once (below),
  so that no later save writes old file IDs under the new library ID.
- When the journal holds more than 200 edits, the next restore folds it (§4.8): the restored queue is a fixed list of
  added entries, each with the track reference the library gives its file now, and no compact request. Folding while
  the queue plays would change the media ID of every entry.
- Removing the last entry empties the queue and forgets the saved one; undoing that removal saves the queue again.

### 9.5 Checks

JVM tests: inserts after the queue advanced never land behind the current song; "Play next" and "Add to queue" places
in the list and in the play order, with and without the run; shuffle turned on keeps the run; a move in the play order;
the restored order puts new songs after the run; media IDs of added entries; the journal rows without opened files and
opened rows after inserts, removals and moves; the rebuilt queue from the request, the journal, the added entries and
the opened files equals the edited one, also on a changed list and with another library ID; folding over 200 edits;
the queue file formats 3, 2 and 1; removals, moves and inserts next to a song that stands twice, on an unchanged and a
changed list; a snapshot of added songs only; removing the only entry, and ranges across opened
files; when a restore folds; the entries of the track menu in each place (library.md §18.6).

Instrumented tests on the API 30 emulator: through the service, "Play next" and "Add to queue" with shuffle off and on,
the run kept when shuffle is turned on, removal and undo, moves with shuffle off and on, an empty player taking added
songs paused, other apps refused; an undo that names an older removal or comes after shuffle was turned on is refused;
removing the last entry forgets the saved queue and its undo saves it again; under shuffle a file opened from another
app plays right after the current song in the play order; an edited and shuffled queue restored after the process is
gone with its entries, order and run; on the library database, songs by file ID; on the screen, the song menu, the
album, artist and folder menus, the queue screen in play order with the current song, a tap, a removal with undo, a
swiped row undone that stays, a drag, and "Move up" and "Move down". An edit of a 20 000-song queue reaches the
controllers within 0.25 s (the median of 5 runs, `@TimingTest`).

### 9.6 Selected entries and selected songs (M2b, PIM-63)

- The selection menu of the queue screen (library.md §20.3) follows the row's track menu (§9.1): "Play next", "Add to
  queue", "Add to playlist", favorites and "Details", then "Remove from queue". "Play next" and "Add to queue" add the
  selected songs again, as the row's menu adds one. Decision: "Play" is not offered there, since it would replace the
  queue with a part of itself; "Remove from queue" of the others does that and can be undone.
- Keys: the screen keys an entry by its media ID and, for a media ID the queue holds more than once (a file opened
  twice, a song that stands twice in a playlist), by its copy number in the play order. When the queue changes from
  anywhere while selecting (shuffle turned on or off, a move, an insert or a removal from a controller), copy numbers
  can name other entries, so the selected entries whose media ID the queue held or holds more than once are deselected
  (decision); entries with a media ID of their own stay selected.
- "Remove from queue" of selected entries removes them all at once. The screen sends their rows in the list together
  with their media IDs; the service removes nothing when one row no longer shows its media ID (the queue changed since).
  Rows are removed as runs of neighbouring rows, from the last run to the first; each removed entry is one edit of the
  journal (§9.4), as one removal at a time would make it, and up-next entries among them leave the run. Removing more
  than 200 entries folds the journal at the next restore, as many single removals would.
- Decision: entries in more than 8 runs are not removed run by run, since every change of the list makes the player build
  its whole timeline anew, which runs out of memory on a 20 000-song queue with 1 000 runs (measured on the API 30
  emulator). Instead the entry that plays on stays in the player and the others are taken out and put back around it in
  at most four changes; the journal and the play order are the same as run by run, and the playing song goes on
  without a new playback (§11.1). Its undo puts the queue back around the entry that plays in the same way.
- Removing every entry ("Select all" with nothing deselected) empties the queue and forgets the saved one, as removing the
  last entry does, and "Undo" puts the whole queue back and saves it again.
- Removing the current song plays the next entry that stays, in the order the queue plays (the shuffle order while
  shuffle is on); playing or paused stays as it was. Decision: when no entry after it stays, the queue goes to the first
  entry that stays in that order: with repeat all or one the queue goes round and that entry plays on, playing or paused
  as it was; with repeat off it waits there paused at its start, as a queue that reached its end waits for play. Both
  ways of removing (run by run and around the playing entry) land on the same entry in the same state, and an undo
  leaves playing or paused as it is then.
- An up-next entry that becomes current by such a removal leaves the up-next run (§9.1) in both ways of removing, so the
  saved run never holds the entry that plays.
- The message says "Removed <N> songs" with "Undo". Undo puts every removed entry back where it was, in the list and in
  the play order as it was, and the current song back at its position if it was removed, as long as the queue has not
  changed since; it follows the rules of one removal (§9.2): a newer message replaces it, and an undo that does not fit
  is refused.
- "Play" of selected songs (library.md §20.3) from a library list: an "only these" selection becomes a queue of added
  entries (§9.4) with no compact request, the first current and playing; with shuffle on, the first stays first and the
  others are shuffled after it (§3.6). A whole-list selection is played as the list's compact request from its first
  song, as a tap on it plays it. An "all except" selection is played as the list's compact request starting at the first
  selected song, with the songs left out removed as edits of the journal, so its cost grows with the songs left out, not
  with the list (more than 200 of them fold at the next restore). The queue is saved and restored like any edited queue.
- "Play next" and "Add to queue" of a selection use the existing command with the selected file IDs, the list's request
  for a whole-list selection, or the request with the file IDs of the songs left out for an "all except" one; the
  entries are added entries, as adding a folder makes them.
- `PLAY_SONGS` and `REMOVE_FROM_QUEUE_ENTRIES` are commands of PiPlayer's own screen: offered only to it when it connects,
  never to Android Auto, the media notification or another app, and refused from them, as adding songs is (§9.1).

Checks. JVM tests: rows grouped into runs, from the last; the journal after removing scattered rows equals the journal of
one removal at a time, also next to opened files, a song that stands twice and up-next entries (which leave the run);
removing every row gives no queue; the rebuilt queue equals the edited one; the next entry that stays after removing the
current one, with shuffle off and on, and with none after it that stays the first that stays, paused only with repeat
off; the request with the songs left out removed rebuilds to the selected songs in
order. Instrumented tests on the emulators, through the service: scattered entries removed with shuffle off and on, the
current one among them, up-next entries among them; entries in more than 8 runs under shuffle, the playing one staying
current, and their undo with the play order; entries in more than 8 runs with the current one among them handing over to
an up-next entry, which leaves the saved run; the current last entry removed with none after it that stays, run by run and
in more than 8 runs, waiting paused on the first that stays with repeat off and playing on with repeat all; all of them, undone; undo of all, refused after another edit; a row
that no longer shows its media ID removes nothing; "Play" of only these and of all but some, with shuffle off and on,
restored after the process is gone; "Add to queue" of all but some; both commands not offered to and refused from
another controller. Timing (`@TimingTest`, median of 5, local emulator): removing 1 000 scattered entries of a
20 000-song queue reaches the controllers within 0.5 s; removing all of them but the current one and undoing that each
within 1 s.

## 10. The library tree for controllers (M2a step 10)

Controllers that browse (Android Auto, Wear, Bluetooth AVRCP browsing, the system's media browsers) see the library
through the media library service: a tree of nodes, each a folder or a song.

### 10.1 Nodes

- The root (media ID `root`) has exactly four browsable children: Songs, Albums, Artists and More. Android Auto shows
  at most four root children. Since M2b (PIM-64) More holds Playlists, Genres and Folders, in the order of the app's
  tabs (library.md §19.2); Folders kept its ID `folders` when it moved under More, since node IDs do not name their
  parent.
- What each node holds, in the order the app keeps for that kind of list (library.md §6.3), never with a search:

| Node | Media ID | Children |
|---|---|---|
| Songs | `songs` | every song, in the Songs tab's order |
| Albums | `albums` | the albums, in the Albums tab's order |
| Artists | `artists` | the artists, in the Artists tab's order |
| More | `more` | Playlists, Genres, Folders |
| Folders | `folders` | the Folders tab's top level: with one volume, the subfolders of its root, then the songs right in it; with more, one node per volume |
| Playlists | `playlists` | the smart lists Favorites, Recently added, Recently played and Most played that hold a song, then the playlists by name |
| Genres | `genres` | the genres, in the Genres tab's order, "Unknown genre" last |
| An album | `album/<album key>` | its songs, in the album page's order |
| An artist | `artist/<artist key>` | the artist's albums by year, then all their songs, in the artist page's order |
| A folder | `folder/<volume and path>` | its subfolders by name, then its own songs, in the folder page's order |
| A genre | `genre/<genre key>` | its songs, in the genre page's order |
| A playlist | `playlist/<playlist ID>` | its available entries in order, each copy of a song that stands twice as its own item |
| A smart list | `smart/<list>` (`favorites`, `added`, `recent`, `most`) | its songs, in the order kept for it |

- The keys are those of the app's pages (library.md §6.5), percent-encoded as in queue requests (library.md §6.4): an
  album by its album key, an artist by their artist key, a folder by its volume, `/` and relative path encoded as one
  key (`folder/external_primary%2FMusic%2F`). They survive a rebuild of the library database and a new media index.
  Since M2b a genre by its genre key (`genre/%21none` for the songs without one), a playlist by its ID in decimal, a
  smart list by the token of its queue requests (library.md §17.3).
- A song's media ID is the compact request (§2.3) of the list it is shown in, starting at it: the song's file ID
  (library.md §8.4), which survives a rebuild too, and its row as the fallback.
- An item has its title and the media type of what it is (a folder of titles, albums, artists or mixed, an album, an
  artist, music); an album also its artist and year, a song its artist, album and length, a volume the name the app
  gives it. Browsable nodes are folders; songs and the nodes of §10.3 that play are playable. More, Playlists and Genres
  are folders of mixed items, of playlists and of genres; a genre has the type genre, a playlist and a smart list the
  type playlist; genres, playlists and smart lists are playable. The node of the songs without a genre keeps the last
  place among the genres; the tree has no italics, so a real genre named "Unknown genre" shows the same title but sits
  among the others by name.
- No item carries artwork data. Media3 decodes it into a bitmap for every item it hands a legacy browser, and Android
  Auto warns that such bitmaps can exceed the binder's 1 MB. Songs, albums and artists carry an artwork URI instead, a
  content URI of PiPlayer's cover provider (library.md §13.8, since M2a step 13 part B), which the tree builds without
  reading anything. The tabs, buckets and folders carry none, nor do More, Playlists, Genres, genres, playlists and
  smart lists.

### 10.2 Long lists

- No node has more than 500 children, nor more than a legacy browser can take in one answer: Media3 cuts a legacy
  browser's list without a word where it reaches 256 KB in parcel form (on the API 30 emulator after 489 songs of an album
  with a long key), so the tree weighs every child from the lengths of its media ID and of the texts it shows (an upper
  bound of its parcel, checked against the platform's own media item) and keeps a node under 240 KB.
- A list of more than 500 entries, or of more weight, becomes bucket nodes, one for each section of the scroll thumb
  (library.md §11.2) in list order: the letter for orders by name, title or file name, the year, the minute or the number
  of songs for the others. A run of one section that is longer or heavier splits into parts, each as long as fits (at
  most 500), titled `A (1)`, `A (2)` and so on. The same section can start two runs (pinyin, or an artist's albums and
  songs of one year); its parts count on. A bucket never holds both albums, artists or folders and songs, so that every
  bucket of songs plays. With texts of usual length and their cover URIs a bucket of songs holds about 300 to 350 of
  them.
- A list whose entries have no section (disc and track order), or whose sections would make more than 500 buckets, splits
  into runs of rows instead, cut the same way and titled by their rows (`1-420`). The list of buckets itself is not
  weighed: it would take more than about 250 buckets with very long folder paths to fill a legacy answer.
- The Playlists node's entries and a playlist's songs have no section: past 500 entries or the weight limit they split
  into runs of rows (`1-420`). A smart list's songs split by the sections of its order like the Songs list's, and the
  three lists of 100 in their own order, which has no section, into runs of rows. Genres split by the sections of their
  order like artists.
- A bucket's media ID is its node's ID, `!` and the section (percent-encoded; empty for runs of rows), then `!` and the
  part from the second part on: `songs!A`, `songs!A!2`, `songs!!3`. It has the type of what it holds; a bucket of songs
  is playable. A bucket's place depends on the lengths of the names before it, so a change of the library may move the
  border between two parts; the section and its first part stay.
- Controllers that page get the page they ask for out of a node's children. Legacy browsers that do not page ask for
  everything at once (page 0 with the largest page size), which then fits. A node that is gone (a key that names nothing
  any more, a section that the order no longer has) is an error.

### 10.3 Playing and adding from the tree

- A song plays the list it is shown in from that song, as a tap in the app: Songs in the tab's order, an album, an
  artist's songs, a folder's own songs, and since M2b a genre's songs, a playlist from that copy of the song (its row)
  and a smart list.
- A playable node plays its list from the start: Songs, an album, an artist's songs, a folder with all its subfolders
  (as "Play all, with subfolders"), and a bucket of songs its whole list from the bucket's first song; since M2b a genre
  its songs in the genre page's order, a playlist its available entries in order and a smart list its songs in its kept
  order. Albums, Artists, Folders, More, Playlists, Genres and the buckets of albums, artists, folders, genres and
  playlists do not play.
- The list is read when the request comes, in the order the app keeps for its kind at that moment. The request
  becomes the queue's compact request, so the queue is saved and restored as one from the app's screen.
- An add from a controller (Media3 `addMediaItems`, a legacy queue add) adds songs by their media IDs: a song of the tree
  adds that song, a playable node the songs of its list (a bucket its own songs), a queue item (a file ID or an added
  entry's ID) its song. They become added entries of the queue (§9.4) at the place the controller asks for, and while
  shuffle is on at random places after the current song and the up-next run (§9.3). A set of several such items starts
  a queue of added entries.
- Search: a controller's search answers with the app's search (library.md §6.3: every word of the query, normalized as
  the library is): up to 100 artists and 100 albums whose names hold it, then up to 300 songs of the Songs list filtered by
  it, cut where a legacy answer is full (§10.2). A song found plays the filtered list from it, as the app's Songs tab
  does while searching. Genres and playlists are not search results.
- Voice: a play request with a search query and no media ID (how Media3 hands over a legacy `playFromSearch`, such as
  "play X on PiPlayer" from the Assistant) plays the best match with its list, in this order (each name as
  normalized):
    1. an artist whose name is the query plays the artist's songs;
    2. an album whose title is the query plays the album;
    3. a song whose title is the query: the Songs list filtered by the query plays from its first such song;
    4. a playlist whose name is the query plays it (since M2b, PIM-64). The four smart lists of the tree (library.md
       §17.3) answer to their names in the app's language, each only while it holds a song; a user's playlist of the
       same name comes first, since the user chose that name. A user's playlist answers only while it holds an available
       song: an empty one, or one whose songs have all left the library, would make the request fail, so the query goes
       on to a genre or the songs it finds;
    5. a genre whose name is the query plays its songs in the genre page's order (since M2b, PIM-64);
    6. else the Songs list filtered by the query plays from its first song;
    7. else the first artist, then the first album, in the orders of their tabs, whose name holds the query.

  An empty query plays every song; when nothing is found the request fails. An add with a search query adds the songs
  that the play would queue, from the match on. Since M2b a query that names a playlist or a genre and no artist, album
  or song title plays that playlist or genre, where it played the Songs list filtered by the query before (which holds
  that genre's songs, since a song's search text holds its genres, and possibly others).

### 10.4 Who may browse

- Only controllers that may read the library (§1.4: PiPlayer itself, the controllers Android trusts, and apps whose uid
  holds the audio permission) get children, items and search results, and may play or add library items. Any other
  controller gets the root, whose children are an empty list; every other node, item and search is refused with a
  permission error, and a play or add of library items fails. The media notification's controller counts as another app
  here too; Media3 also hands System UI's browsing to the callback as that controller, and serves System UI's recent root
  for playback resumption itself. The same holds for More, Playlists, Genres, genres, playlists and smart lists: a
  controller that may not read the library gets a permission error for each of them, and its play or add of a genre, a
  playlist or a smart list is refused.
- Without PiPlayer's own access to music the library lists nothing, so every list node is empty: Songs, Albums, Artists,
  Folders, Playlists and Genres. More still lists its three nodes. A node that only such a list gives (an album, an
  artist, a folder, and since M2b a genre, a playlist and a smart list) is gone, as a node whose key names nothing
  (§10.2): an error for its item and its children, and it does not play. A controller may still hold such an ID, from its
  list of recent items for instance. A playlist's name is user data, but its songs come from the library, and a node
  that plays nothing is a dead end in the car. The app's lists behave the same (library.md §16.4).

### 10.5 When the tree is read

- Nothing of the tree is read at start or in the first sync. A node is read when a controller asks for it, on a thread of
  its own, from the library as the app reads it.
- A list of songs is read as its outline: each row's file ID, section and the UTF-8 bytes of its title, artist and album,
  in the list's order, which is all that its buckets and their weights need (SQLite gives the bytes). Only the songs of
  the rows a controller is shown are read, by their file IDs. On the owner's phone reading the 20 000 songs of the
  generated library whole took about 145 ms of a cold bucket's 230 ms, building them 37 ms and weighing them 29 ms; the
  outline takes about 115 ms.
- The tree keeps the outlines and bucket layouts of its last four lists while the library's revision, the hidden files,
  the collation, the tag pass (each of its batches) and the decided values (each mirror run that changed them, TI §7.1)
  stay, and the albums, artists and folders once for each revision, hidden files, collation, decided values and order. The results of the last search are kept the same way. The tap on a song reads its
  list for the queue as the app's tap does (§2.3). The genres are kept like the artists, and a genre's outline like an
  artist's. Playlists, smart lists and the Playlists node are read anew for every browse, play and add, as the app reads
  them (library.md §16.4, §17.3): edits, plays and favorites change them without changing the library's revision, so
  they bypass the outlines kept by the revision, the hidden files, the collation and the tag pass, and their bucket
  layouts are cut anew each time and not kept, so that they never push the kept layouts of the Songs list and the lists
  browsed last out.
- The Songs root and one of its buckets on the generated library answer within 200 ms on the owner's phone, each read by
  a new tree with no list kept, as a controller's first browse after a start (the median of 5 after a warm-up,
  `@TimingTest`); the API 30 emulator keeps the earlier 300 ms. A browse in the car should feel immediate. On the phone
  the root takes about 125 ms, a bucket about 145 ms, and a bucket right after its root about 15 ms; on the emulator
  about 145 to 160 ms and 150 to 180 ms.

### 10.6 Not yet

- The content style hints of Android Auto (lists or grids, group titles in search results) are unstable Media3 API and
  wait until the covers of step 13 make grids worth having. Media focus extras of voice requests (an artist or album
  named apart from the query) are not read. A root children limit below four is not honoured.
- Songs missing information is not in the tree (library.md §17.3). Genres and playlists are not search results; media
  focus extras that name a genre or a playlist apart from the query are not read. "Unknown genre" does not answer to
  voice.

### 10.7 Checks

JVM tests: node IDs for every kind with keys of every kind of character, malformed IDs refused; buckets by section, runs
of one section split, sections that repeat, entries without a section, too many sections; pages of children, also with
the largest page size; the weight of an item and buckets cut by weight, the weight from an outline's bytes equal to the
weight from the texts; the best match of a voice query; an add at a row in the journal. Since M2b: the IDs of More,
Playlists, Genres, a genre (also `!none`), a playlist and each smart list of the tree, malformed ones refused (a playlist
ID that is not a decimal number, Songs missing information); the voice order: a query that is a genre's name and a word
in songs' search text plays the genre, one that is a song's title and a playlist's name plays the song, a user's
playlist before a smart list of its name, an empty smart list not matched.

Instrumented tests on the API 30 emulator, on a library database filled from a test index: the root and its four nodes;
the children of every node in the app's order, with every ID they give resolving to the same item; buckets on a list
longer than 500 and no node over 500 items with the largest page size; a legacy browser of the platform's protocol gets
every node whole, also one of 450 songs with long titles, and no bitmaps; the weight of an item at least its parcel;
no artwork data anywhere; a song of an album, an
artist, a folder and the Songs list plays that list from it, a node plays its list from the start; search results and
their songs playing the filtered list; a voice query playing an artist, an album and a song with its list; adds of tree
items and queue items journaled as added entries; an app without access to music gets the root and nothing more, and
cannot play or add library items. On a library database, the outline of every kind of list equal to its songs (rows,
sections, the bytes of Cyrillic, Chinese and emoji texts). On the generated library, the timing check of §10.5, on the
phone too. The cover URIs of the tree's
items have the checks of library.md §13.8.8.

Since M2b, on the API 30 emulator: the root of four with More; More's three nodes, Folders by its old ID; the genres and a
genre's songs; the Playlists node with non-empty smart lists first and the playlists by name, a first favorite showing
Favorites and the last one removed hiding it with no change of the library's revision, the node empty with no playlists
and every smart list empty; a playlist's items with a song that stands twice playing from the tapped copy; a playlist of
600 entries in runs of rows; an edited playlist seen at the next browse; a deleted playlist's node an error; a genre, a
playlist and a smart list playing and added; a controller without access refused for More, Playlists, Genres, a genre and
a playlist and for their play; every node under More within the limits, without artwork data, every ID resolving; a
voice query that names a genre or a playlist, and one that names an empty playlist or one whose songs have all left the
library playing the genre of that name. PiPlayer without music access cannot be tested through the service: revoking the
permission ends the test's own process. A tree built on a context that reports the permission denied checks it instead:
More with its three nodes, the list nodes empty, and an album, a genre (also `!none`), a playlist and a smart list gone
and not playing.

## 11. Play statistics (M2b, PIM-49)

The owner's decision of 14.11.2026: a play counts once the time actually listened reaches half of the song or 4 minutes,
whichever comes first; seeking adds nothing; songs shorter than 30 s never count. What is stored is in library.md §15.5.

### 11.1 Listened time

- The service measures it from its own player in the main process: the time that passes on the monotonic clock while
  the player is playing (`isPlaying`), so a pause, buffering, a call that holds playback, an error and the end of the
  queue add nothing. A seek adds nothing either: it jumps the position, not the clock, and the time a seek spends
  buffering does not count.
- A playback is one listening of one queue item. A new one starts at every change of the current item: the next or
  previous song, a song chosen in the queue or a list, a gapless or crossed-over transition, a repeat-one replay (so a
  song repeated three times can count three times), a repeat-all wrap. A new queue starts one too, also a queue that
  starts with the song that was playing: choosing the playing song again in a list, or Play on its album or folder, is
  a new listening from its start. A change of the queue that keeps the same entry current (an insertion, a removal
  elsewhere, shuffle, new values for the entry in place as the refresh of §2.6 brings them) does not start one. A seek
  inside the item, also "Previous" that goes back to its start, continues the same playback.
- A gapless transition is reported a moment after the audio crossed over; the moment counts for the song before.

### 11.2 When it counts

- The threshold is half of the song's length or 4 minutes, whichever is less. The length is the player's once it knows
  it, otherwise the queue item's; a song whose length is not known at all counts at 4 minutes. A song shorter than 30 s
  never counts.
- A playback counts at most once, at the moment the threshold is reached: the service checks at the time it will be
  reached while playing, and at every change of state. Only songs of the library count, by their track identity; an
  opened file or a song whose tags are not read yet is not recorded (library.md §15.5).
- When the playback ends (another item, the queue replaced, the service destroyed), its listened time is written to
  the event of a play that counted. So it is when the queue ends (the last song played to its end with repeat off,
  M2b PIM-68): nothing else may end the playback before Android ends the process, which then calls nothing of the
  service. The playback stays current there; should it go on (a play pressed after the end replays the song from its
  start), its later end writes the larger time over the first. Writing the time again never adds a play. Writes go in order on one background writer; when the service is destroyed, the
  writer finishes the writes asked for and ends.

### 11.3 Process death

- The snapshot of §4.2 carries the listened time, whether the playback counted and when it started. When the saved
  queue is restored and resumes the saved item (§4.3: found by its file or URI, at its saved position), the playback
  goes on from there: the listened time keeps growing toward the threshold, and a play that already counted does not
  count again. When the saved item is gone, a new playback starts, and so it does when the saved position was at the
  end of the song and the restore moved on to the next song or to the start of the same one (§4.3.1). The saved
  playback then ends at the restore, before the new one starts: a play that counted gets its saved listened time
  written, as at any other end (§11.2), under the song's file now, so that a process killed in the last seconds of a
  song (in the zone of §4.3.1) or with its song gone from the queue keeps that time. A saved playback that did not count
  ends without a trace, and the time written never adds a play. When the saved song's file is not known any more, or the
  saved item is an opened file, nothing is written: a file ID of another library would name another file. A song that
  played to its end is saved without progress (§4.2); its time was written when the queue ended (§11.2).
- Snapshots are written every five seconds while playing and at every pause, so a process killed while playing loses at
  most five seconds of listened time; a process killed while paused loses nothing.

### 11.4 Checks

JVM tests: the counter on a test clock: half of a 3-minute song, 4 minutes of a 20-minute one, never under 30 s, an
unknown length at 4 minutes, pauses and seeks adding nothing, once per playback, a new playback counting again, a resumed
playback going on and not counting twice; the snapshot keys; which saved playback a restore ends (a counted one of a song
whose file is known, not a resumed, an uncounted, a gone or an opened one).

Instrumented tests: the tracker on a real player with a test clock: counting while playing, pauses, a seek, a repeat-one
replay, a transition to the next song, a new queue that starts with the same song and a restore that moves from the end of
the song back to its start (§4.3.1) as new playbacks; a counted playback that ends the queue getting its listened time
there; a saved playback that a restore does not resume ending only when it counted; a change of the
queue that keeps the item and new values for the current entry in place keeping its playback.

## 12. Listening outcomes (M3, PIM-89)

The owner's decision of 16.11.2026: besides the plays that count (§11), the service records how every listening ended,
so that recommendations over the user's own library (after 1.0) have their main negative signal, the skips, and the
history starts early. It is local only: nothing of it is ever sent. What is stored is in library.md §15.7.

### 12.1 What a listening is

- A listening is a playback of §11.1, one listening of one queue item, with the listened time of §11.1: the time that
  passes while the player plays, to which pauses and seeks add nothing. A new playback starts where §11.1 says.
- When a playback of a library song ends with an outcome (§12.2), one event is written with the song's track identity,
  the time the playback started (wall clock, as for plays), the listened time, the song's length (the player's once it
  knows it, otherwise the queue item's; empty when neither is known) and the outcome.
- Only songs of the library are recorded, by their track identity, as plays are (§11.2, library.md §15.5): an opened file
  or a song whose tags are not read yet writes nothing.

### 12.2 Outcomes

- **Listened to the end**: the playback played into the end of its song. So it ends at a gapless or an ordinary
  transition to the next song, a repeat-one replay, a repeat-all wrap, the end of the queue (§11.2), and the end of a
  song that "stop after current track" stops at (§6.4). It also ends so when the user moves on (below) while the
  position is at the end of the song as §4.3.1 defines it (its last 2 %, at most its last 5 s): "Next" pressed in the
  fade-out, or a new queue chosen while the last song stays at its end after stop after current track. A seek to the end
  that lets the song end is listened to the end too, with the little listened time it has: the stored listened time and
  length tell such a playback apart.
- **Early skip**: the user moved on before the end after less than 30 s of listened time. 29.9 s is an early skip,
  30 s a late one.
- **Late skip**: the user moved on before the end after 30 s of listened time or more. The share listened is the
  listened time over the length, at most 1, and unknown when the length is; it is not stored apart, since both values
  are.
- The user moves on with "Next", "Previous" to another song, another entry chosen in the queue, a new queue of another
  song (Play on a list, an album, a folder, the library tree or a voice search) and the removal of the current entry
  from the queue. Whether the player was playing or paused at that moment does not matter.

### 12.3 What writes no outcome

- The service is destroyed (the notification swiped away while paused, a task swipe, a stop): the playback stops
  without being skipped or finished. The snapshot carries its progress (§11.3), and the restore decides (§12.5).
- A new queue that starts with the same song, as choosing the playing song again or Play on its album does: the user
  asked for that song again, so its playback before is not a skip. The new playback starts as §11.1 says. The same song
  is the same file, whatever entry of the queue plays it: a library song, an entry an edit added (§9.4) and the entries
  of a list ranked by plays (§2.3) all play their file, so Recently played chosen at the playing song, or "play
  selected songs" starting with it, writes nothing; an opened file is the same song when it is the same file opened
  again. Another entry of the same file chosen within the queue is a move, as any other entry is (§12.2).
- The queue emptied, with no item after it.
- A playback that ends after a playback error: a broken song that the service moves past (§2.4) was not skipped by the
  user. This holds as well for a song that raises no error but has no audio that can be played, which the service
  moves past or stops at by itself (§2.4), also when it was reached by a gapless transition while playing. Playing
  again after the error (a retry that plays the song) clears it; the play state the player reports at the very moment
  of the failure, before the service moves on, does not.
- A playback with no listened time: one that never played, as when the user moves on while it is still loading or
  paused at its start.
- A playback writes at most one outcome, the first. A playback that ended the queue was written as listened to the end
  there; when it goes on (play pressed after the end replays the song from its start, §11.2), nothing more is written
  for it.

### 12.4 Pause, seeking and repeat

- A pause neither ends a playback nor decides its outcome, and its time adds nothing. Moving on while paused is a skip
  by the listened time so far, or listened to the end when the position is at the end.
- A seek inside the song continues its playback and adds nothing to its listened time; "Previous" that goes back to the
  song's start does too (§11.1).
- With repeat one each replay is a new playback (§11.1), so the playback before it ends as listened to the end. "Next"
  with repeat one moves to the next song and is a skip.

### 12.5 Process death

- A restore that resumes the saved item continues its playback (§11.3), and the outcome is written when it ends, under
  the start it had before the process died.
- A restore that moves off the end of the saved song (§4.3.1: to the next song, or to the start of the same one) ends
  the saved playback as listened to the end, with its saved listened time, under the song's file now and with the length
  the snapshot saved (the queue item's when it saved none). When the check against the player's own length moves the
  resumed playback off the end (§4.3.1), the playback ends as listened to the end there, as at any end of a song.
- A saved playback whose song is gone from the queue, whose file is not known any more, or that is an opened file writes
  nothing: whether it was skipped is not known. Neither does a saved playback that no restore ends.
- As for plays, a process killed while playing loses at most five seconds of listened time.

### 12.6 Writing

- The outcome goes to the same background writer as the plays, in order, after the listened time of a play that ended at
  the same moment. The writer reads the song's identity with the file's content key and checks it in its write
  transaction, as a play does (library.md §8.1). Nothing of it is mirrored, so it does not raise the change counter.

### 12.7 Checks

JVM tests: the outcome rule: 29.9 s and 30 s of listened time at a skip, a late skip with its share (and none without a
length), listened to the end at an automatic transition, at a repeat-one replay and at the end of the queue whatever the
listened time, a move within the end of the song as listened to the end and one just before it as a skip, a new queue
of another song as a skip and of the same song or of nothing as no outcome, the same song also when the new queue's
entry is an added entry of the same file or the playing entry was one (and another file's entry, or another opened
file, a skip), a move to another entry of the same file within the queue a skip, no outcome after an error or without
listened time; which saved playback a restore finishes (one moved off the end of a song whose file is known, not a
resumed, a gone or an opened one).

Instrumented tests: the tracker on a real player with a test clock: "Next" before and after 30 s as an early and a late
skip, a transition to the next song, a repeat-one replay and the end of the queue as listened to the end, a new queue of
another song as a skip and of the same song as none, a pause and a seek adding nothing to the skip's listened time, a
release writing nothing, one outcome for a playback that ended the queue and went on, a saved playback finished at a
restore, a new queue whose first entry is an added entry of the playing file writing nothing, a playback error followed
by "Next" writing nothing and an error followed by a retry that plays writing the outcome as usual, a song without
playable audio that the service's skipper moves past (also one reached by a gapless transition) writing nothing, a
restored item that the check against the player's length moves to the next song ending as listened to the end with its
saved progress, and "stop after current track" pausing at the end of the last song followed by a new queue of another
song ending as listened to the end. Through the playback service: a library song skipped with "Next" and the next one played to the end of the
queue are written into `user.db` by their identities as an early skip and as listened to the end.
