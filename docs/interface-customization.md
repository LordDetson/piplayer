# Interface customization for the first release

Accepted on 20 November 2026. Tracks PIM-70 and informs PIM-71 through PIM-75. Built-in palettes and layouts are
tracked by PIM-91 and PIM-92.

## Configuration as Code

App settings, themes, layouts and gestures use declarative configuration. Portable configuration uses readable,
versioned JSON with stable identifiers. Exports should produce predictable diffs in Git. PiPlayer reads every
previously released version of the full configuration and the standalone theme package. Stable identifiers and
the meaning of values and omissions are part of the format. A format change requires a version and a migration.
Keep fixtures from earlier versions and verify their behavior on both fresh and configured installations.

Validate the file and the effective settings before preview and again before applying the import as one change.
If reading, validation or application fails, preserve the active appearance and settings. The importer reports
the failure. Undo is available after a successful application.

The standalone theme package carries palettes and layouts. Version 10 adds saved gesture assignments, recorded
paths and animation keyframes (PIM-111). The app's editor remains the ordinary way to change those values.
The full configuration adds general app settings (PIM-112). PIM-71 accepts these existing formats. PIM-113 adds
theme shapes and library row visibility to both formats.

### Portable configuration

In Settings, export a configuration to a JSON document or open one to review the changes before applying it.
The configuration contains the app language, library filters and legacy tag encoding preference, list sorting and
display modes, tag writing preferences, sleep timer defaults, playback options, and appearance. Appearance includes the eight
built-in themes' saved overrides, all saved custom themes, the active selection, and the last selected built-in
theme. Layouts carry component positions, styles, gestures, recorded paths and animation keyframes.

Version 1 uses stable identifiers for built-in choices and UUIDs for custom themes. An omitted field keeps its
current value. A theme or list entry changes only the fields that it specifies. An included panel, a canvas for a
single surface, and a gesture profile each replace that complete value. Arrays within those values preserve their
order. A JSON `null` clears a layout override or an inherited palette color. The importer validates the result with
the settings already on the device, including the gestures available on each affected panel.
The stable `now:equalizer` action opens the PiPlayer equalizer on any device. Its optional Android panel uses the audio session.

Configuration version 4 includes playback preferences for local tracks. In the Now Playing menu, Playback options
sets speed from 25 to 300 percent, pitch from -12 to +12 semitones, and silence skipping. Speed and pitch are
independent. The speed gestures change the same setting as the sheet. Defaults are 100 percent, zero semitones
and silence skipping off. The three portable fields are `playback.speedPercent`, `playback.pitchSemitones` and
`playback.skipSilence`. Omitted fields retain local choices, including when importing versions 1 through 3.
Radio starts with neutral options and the player restores local preferences on the next local track. Standard
external playback commands continue to affect the current session.

Configuration version 5 adds `playback.replayGain` with `mode` (`off`, `track`, `album`, or `automatic`),
`preampDb` (an integer from -12 to +12), and `preventClipping` (a boolean). `playback.transportFades` is a
boolean. The defaults are ReplayGain off, zero preamp, peak protection on, and fades off.
Automatic mode uses album gain when an adjacent track is from the same library album and shuffle is off.
Files without a usable gain play at their original level. With peak protection enabled, missing peak information
limits gain to the original level. Fades follow local play, pause, and seek commands. Seeking goes to the new
position immediately, and audio fades in when playback resumes. An omitted field retains its current value,
including when importing versions 1 through 4.

Configuration version 6 adds `playback.lyricsOffsetMs`, the global display delay for synchronized lyrics in
100 ms increments from -10,000 to +10,000 ms. Positive values delay the text. An omitted field retains the
current delay, including when importing versions 1 through 5. An explicit zero resets it. Full exports include
the value even when it is zero. Per-track and per-output-class offsets stay with local data. Now Playing adds
the three offsets for both highlighting and seeking to a line.

Configuration version 7 adds the active `playback.equalizer` snapshot. Full exports include
all six keys, even when the equalizer is off: `enabled`, `bassDb`, `trebleDb`, `preampDb`, `limiterEnabled`,
and `curve`. The curve has a stable `type` with its matching field:

| Curve type | Field |
| --- | --- |
| `graphicBands` | `gainsDb`, ten values from the lowest to the highest band |
| `parametric` | `filters`, ordered entries with `type` (`PK`, `LSC` or `HSC`), `frequencyHz`, `gainDb`, `q` and `enabled` |
| `graphicResponse` | `points`, entries with `frequencyHz` and `gainDb` in strictly increasing frequency order |

An omitted equalizer snapshot preserves the active settings. An included snapshot replaces all equalizer fields
together, appears as one item in the preview and can be undone. An equalizer edit after the preview or apply
prevents an outdated apply or undo. Named equalizer presets have their own portable files (playback.md §6.9).

The following file sets the minimum track duration to zero.

```json
{
  "version": 1,
  "library": {
    "minLengthSeconds": 0
  }
}
```

The configuration covers preferences. Music, playlists, playback state, permissions and online service consents
are managed separately. System and bundled theme fonts are portable. A custom font file remains on the device
that imported it. Import preserves a local font when the theme's font is omitted and uses the system font for a
new theme without a font setting. The separate single-theme package supports versions 1 through 12.

The complete configuration document can be up to 4 MiB. Settings checks this limit before opening the file picker
for export.

Settings shows an undo action after applying a configuration. Undo restores the imported values to their
previous state and checks for intervening edits to those values before writing.

### Custom library tabs

A custom tab has a stable ID, a name and one source. A source can be a user playlist, a folder, a built-in
smart collection or a rule set matching all or any of its tag conditions. The available tag fields are
title, artist, album, genre, composer and year. Folder sources show the songs directly in the chosen folder.
Tab definitions are shared across themes. Each theme keeps its own tab order and visibility.

Configuration version 2 adds `library.customTabs` and `library.customTabOrder`. A definition uses a
`custom-<uuid>` key. A playlist or folder definition carries a source reference and a display hint. Its
actual playlist or folder binding belongs to the installation where the user chose it. On a new installation
the tab keeps its name and place and offers to choose a source. Smart collections and rules can resolve
against the receiving library. An omitted tab stays as it was, and a configuration never changes the
playlist or files behind a tab.

PiPlayer still reads configuration version 1. The standalone theme package keeps its existing format and
carries the built-in components of a layout. Use the full PiPlayer configuration to move custom tabs and
their layout entries together.

The selection menu in an open song list can add selected tracks to the queue or replace it. Both commands
take the selected rows in visible list order. If a custom playlist has repeated files, the first selected
occurrence of each file becomes a queue item. Tapping one row to start the complete displayed playlist
preserves repeats and starts at that row. Changing tabs or opening a different folder ends the song selection.

### Folder presentation

The Folders tab offers Levels and Tree. Levels keeps the existing list or grid and opens one folder level at
a time. Tree lays out an expandable hierarchy in a single column. The expand control changes only that branch.
The folder row opens its own song list. Root songs and folder queue actions are available in both presentations.
Search shows matching paths as a list and clearing it returns to the tree at the previous expansion state.

Configuration version 3 adds `library.foldersMode` with `levels` and `tree` values. An omitted field keeps the
target's mode. PiPlayer still reads versions 1 and 2. Expanded branches are screen state and stay out of exports.

### Layouts by orientation

Each theme offers separate portrait and landscape layouts for the library workspace and its header, Now Playing,
the mini player and bottom navigation. The orientation visible when an edit starts owns that draft. Rotation
suspends it, and returning to its orientation brings it back. Done saves the draft to that same orientation.
The theme palette and font, library tab definitions and gesture assignments are shared across both orientations.

The adaptive landscape layout places the library tabs beside the list and the Now Playing artwork beside the
controls when the available area fits both. Compact windows keep controls reachable by scrolling. Each theme uses
its own landscape defaults until the user saves changes there. A protected gesture retains its stock action when
an older theme's replacement is only available in its portrait layout and the landscape surface is adaptive.

Full configuration exports use version 8. The `landscape` member of a theme layout accepts `presentation`,
`library`, `player`, `miniPlayer`, `navigation`, `canvases`, `shapes` and `libraryRows`. A patch that omits
`landscape` keeps the target's landscape overrides. An explicit `null` resets them. Earlier configuration files
apply their layout fields to portrait and keep the target's landscape settings.

Standalone theme packages use version 12. Their `landscape` object carries the saved landscape overrides using
the standalone layout fields, including `layout` and `panel`. An empty object represents the adaptive defaults.
A single-layout package from an earlier version imports its authored layout as portrait.

## Rendering model

PiPlayer renders its own Compose components. The appearance model selects app-defined component identifiers, their
order and their presentation. This model covers Now Playing, the mini player, bottom navigation and the library
workspace. Renderers keep the existing playback and navigation callbacks. Playback, settings and file operations
keep their existing permission checks.

Song, collection, genre and playlist entry rows use a shared renderer with fixed, identified roles for artwork,
title, details and actions. Each row supplies the roles it uses. Selection and reordering controls are separate
from artwork, and the row action and its menu have independent touch and accessibility targets. The library uses
track and collection keys for row instances and stable list identifiers for its saved sort and list or grid modes.

System, Light and Dark follow system dynamic colors where available. The fixed palettes have previews in Appearance.
An existing theme selection keeps its stored identifier. Each theme keeps its own Now Playing presentation choice.

| Layout | Now Playing |
| --- | --- |
| Standard | The existing cover, track information and action placement. |
| Minimal | Cover, track, progress, previous, play or pause, and next. One control reveals or hides the secondary actions on the same screen. |
| Expanded | Smaller artwork beside track information, with track actions, playback controls and secondary controls in separate groups. Action groups wrap when space is limited. The screen scrolls at large font sizes or short window heights. |

Every built-in layout retains labeled touch targets and access to the queue, identification, track actions,
favorite, shuffle, repeat, timer and supported audio effects. The player continues to honor available Media3
commands. Controls for later M5 features join the appropriate group when their feature is implemented.

### Complete built-in themes

| Theme | Colors | Library | Now Playing | Mini player | Bottom navigation |
| --- | --- | --- | --- | --- | --- |
| System | Follows the device | Songs, Albums and Artists first. Search leads the top bar. | Standard with the stock order. | Artwork first, progress at the top. | Library, Search and Fix. |
| Light | Light | Playlists beside Songs. Search leads the top bar. | Standard with Queue first. | Track information first, progress at the top. | Search, Library and Fix. |
| Dark | Dark | Playlists after Albums. Sort leads the top bar. | Expanded with track actions first. | Play/pause beside artwork, progress at the top. | Fix, Library and Search. |
| AMOLED | Black | Folders beside Songs. Settings and Search are visible. | Minimal with Favorite first and audio information hidden. | Artwork first, progress hidden. | Library and Fix. |
| Cool graphite | Cool slate | Artists beside Songs. Settings leads the top bar. | Expanded with Queue first and Equalizer leading the extra actions. | Play/pause first, progress at the top. | Fix, Search and Library. |
| Warm light | Warm cream | Albums and Songs first. Sort leads the top bar. | Standard with Favorite and Queue first. | Track information first, progress at the bottom. | Search, Fix and Library. |
| Cover Focus | Dark plum and peach | Albums first. Search and settings are visible. | Minimal presentation with artwork and basic playback. Audio information is hidden. | Artwork first, progress at the bottom. | Library and Search. |
| Control Deck | Light mint and teal | Songs, Folders and Playlists first. Sort is the first button. | Expanded presentation with Queue beside Next. Equalizer leads the extra actions when available. | Play/pause first, progress at the top. | Library, Fix and Search. |

Choosing a built-in theme applies its palette, Now Playing presentation and all four panel layouts. Local edits
are saved for that theme. On upgrade, the previous shared presentation and tab edits are copied to the last
built-in theme that used them (or System if a theme with its own presets is selected) and to existing saved themes
that still rely on them. Existing theme-specific edits take precedence. Export includes the resulting layouts.
Theme packages imported without a presentation inherit the current presentation. Undo reselects the previous theme
and keeps subsequent edits in the imported theme.

### Inline UI edit mode

Use **UI edit mode** in the long-press menu on a library tab or toolbar action, Now Playing, the mini player, or
bottom navigation. The app keeps the existing positions and sizes when the editor opens. A selection outline,
resize handle and floating editor actions appear over the screen. Drag the selected component to a freely chosen
position, resize it with the corner handle and set inner spacing in Properties. Alignment guides appear near
panel and component edges during the drag.
Components may overlap. Layers lets users select covered components, and the layer actions change drawing order.

Add component lists the panel's built-in controls and compatible controls from other panels, such as playback,
queue, settings and navigation. The library list, the way out of Now Playing and the route back to it remain
available when controls are hidden. Done saves intentional changes in the active theme. Untouched native controls
keep their original layout. Cancel discards the draft. Reset layout restores that panel's order and visibility
from the selected theme.

Properties supports foreground and background colors and stock or imported PNG, WebP and standalone static SVG
icons on icon controls. Vector icons keep their shape when resized. The editor supports SVG paths, ordinary
shapes and grouped transforms. An icon with unsupported effects or external resources is rejected. A button can
preview and use a press, bounce or tilt animation. Text components have their own alignment setting.

Drag the pencil handle to move the editor's command ring over the screen. Tap the handle to collapse or expand
the ring. Swipe along its arc to rotate commands into the foreground. Every ring button has the same visual size.
They float above the layout and occupy no space within the panel. Use Group to select several
components and confirm the selection. Drag any member to move the group, or drag a corner or edge of the group
outline to scale its components and spacing together. Editor options can dissolve the selected group.

The snap button toggles alignment with panel guides and neighboring components. In Editor options, choose whether
components can overlap or should move neighbors aside. In the second mode, a drag or resize that runs out of room
keeps the last position without overlaps. The active theme stores these choices separately for each panel.

A version 8 theme package transfers groups, snap and placement options, and text alignment with existing layout
overrides. Version 7 packages retain native overrides. Version 6 packages retain their saved positions. Earlier
versions keep their existing fields.

Long press a library tab, toolbar action, mini player control or navigation button and choose Edit the library
screen. The toolbar, tab strip, tab content, mini player and navigation bar share one movable, resizable canvas.
The active theme stores this canvas for the library screen. Set the tab strip to horizontal or vertical in its
properties. A tab or navigation button can show its icon and label, its icon only, or its label only. Icon-only
controls keep their accessible names. Theme package version 9 transfers the library canvas and label choices.

The title, album and artist can be positioned and styled independently in Now Playing and the mini player.
Now Playing also offers individual blocks for the codec, bitrate, bit depth, sample rate and channel count.
Saved themes with the earlier combined blocks retain those blocks until they are changed or reset.

## Imported themes

The Appearance screen opens the theme editor at the current palette. Its quick controls set the accent,
background and panel colors. The editor previews each change and offers automatic text colors or a manual
text color. Automatic mode derives a readable foreground for each surface. The editor shows low contrast
in manual mode. Saving makes a named theme, and canceling restores the appearance from before editing.

The editor also previews the selected font in English and Russian with the system's font scale. It offers the
system font, bundled fonts with Cyrillic coverage, and local TrueType or OpenType files (TTF or OTF). Import uses
the system file picker and keeps a validated copy in app storage. A failed import leaves the previous font selected.
The theme saves its font and palette together and keeps its own Now Playing layout.
These controls are tracked by PIM-97 and PIM-98.

Both release builds use the same data package format for sharing themes and supported layouts (PIM-72). In
Appearance, **Share theme package** sends a JSON attachment through the Android Sharesheet. **Export theme
package** opens the system save dialog, and **Import theme package** opens the system file picker for local files,
including files downloaded from the forum. The versioned JSON contains the theme model and supported, size-limited
inline icons. The model refers to app-defined components and bundled assets by known identifiers. The standalone
theme package carries no separate attachments or font selections. Font selections are part of full configuration
export. The importer validates the package and the resulting model. A rejected package leaves the active theme,
layouts and other preferences intact. Applying a package retains the previous appearance for undo. At render time,
an already saved theme that can no longer be displayed uses the standard presentation.

Save [the Forest example](examples/forest-theme.json) as a JSON file and open it with **Import theme package**.
It uses the same palette in both orientations, with Minimal Now Playing in portrait and Expanded Now Playing in
landscape. The example uses version 12 and refers to built-in assets only.

A shared data package carries declarative settings and assets. The forum build's executable plugins are tracked
by PIM-101. Their format and permissions are decided independently.

### Shapes and library rows

The theme editor previews independent surface and artwork shapes. Surface presets apply to Material surfaces.
Artwork presets apply to covers on library list rows, Now Playing and the mini player, including both covers
during a Now Playing gesture. Grid tiles keep their own presentation. The presets for surfaces are
`stock`, `square` and `rounded`. Artwork also supports `circle`. Stock keeps the usual shape on each surface.

Each theme can hide artwork, artist, duration, year, album count and track count where they appear in library
list rows. Titles, playback state, missing information and Skip, unavailable notices, folder search paths and
row actions remain available. The editor previews the choices with sample rows and saves a separate named
theme. Cancel leaves the source theme as it was.

Standalone theme package version 11 accepts the two optional units shown below. An omitted unit uses stock in
the imported theme, including in versions 1 through 10. Existing rules for inheriting omitted layouts still
apply. Unknown shape and row identifiers and duplicate entries in `hidden` invalidate the file.

```json
{
  "version": 11,
  "name": "Clear Lines",
  "base": "graphite",
  "shapes": { "surface": "square", "artwork": "circle" },
  "libraryRows": { "hidden": ["artist", "duration"] }
}
```

Full configuration version 4 accepts the same units in each built-in override and saved theme layout. The
units replace their full value. An omitted unit preserves the current value, or uses stock for a new theme.
A JSON `null` resets that unit to stock. Omitted presets inside a supplied `shapes` object use `stock`.
The supported row role IDs are `artwork`, `artist`, `duration`, `year`, `album_count` and `track_count`.

### Theme package version 1

Open a UTF-8 JSON file of at most 32 KiB from the Appearance settings. Preview shows the named palette and
its layout selection. Confirm to save and select the theme or cancel to keep the active appearance. Undo is
available during the current visit to Settings and preserves later independent changes. The system save dialog
exports the current palette and layout as `PiPlayer-theme.json`.

```json
{
  "version": 1,
  "name": "Forest",
  "base": "graphite",
  "palette": { "accentRgb": 7847843, "backgroundRgb": 1055274 },
  "layout": "minimal"
}
```

- `name` is nonblank, at most 80 UTF-16 code units, and contains no control characters.
- `base` is one of `system`, `light`, `dark`, `amoled`, `graphite`, `warm_light`, `cover_focus` or `control_deck`.
- `palette` is optional. The `accentRgb`, `backgroundRgb`, `surfaceRgb` and `textRgb` values are integers from
  0 to 16777215. Missing colors inherit from the base palette. `automaticText` defaults to `true`. Set it to
  `false` to use a supplied `textRgb`.
- `layout` is `standard`, `minimal` or `expanded`. Omit it to preserve the current layout.
- Version 1 accepts the fields above. Font files, images and other assets require a separately specified version.

### Theme package version 2

Version 2 adds a `panel` object. It stores the library toolbar and tab strip for the chosen theme. Each field is a
comma-separated list of stable component IDs. Hidden items keep their places in the saved order. All toolbar
buttons may be hidden. At least one tab must stay visible. A package with unknown or duplicated IDs is invalid.

```json
{
  "version": 2,
  "name": "Library focus",
  "base": "graphite",
  "panel": {
    "tabOrder": "songs,artists,albums,playlists,genres,folders",
    "hiddenTabs": "genres",
    "buttonOrder": "sort,search,settings",
    "hiddenButtons": "settings"
  }
}
```

Export includes the current library panel. Import and activate a named theme in one write. Version 1 packages
remain supported and carry over the current panel on import. Each saved theme can be reselected in Appearance.

The app shares its validated model with the local integration from PIM-73 and PIM-74. Applying a model requires the
customization permission and uses the same validator as the manual editor. The catalog distributes the same format.

### Now Playing component layout

Long press a component on Now Playing to move it, hide it or restore another component. Move artwork, track
information, audio details and progress within the content section. Move buttons within or between the top,
playback and extra control rows. Keep the back control and the restore action available even if the panel is empty.
Short taps and progress drags keep their playback behavior. A layout edit writes display preferences for the active
theme, and a theme switch restores that theme's component layout. The basic Standard, Minimal and Expanded
layout choices continue to control the size and presentation of components.

Theme package version 3 adds a `player` object with five comma-separated lists of stable component IDs. `top`,
`content`, `controls` and `extras` place each component exactly once. `hidden` lists components that are currently
hidden, in their saved positions. Button IDs may be placed in any button row. Content IDs may appear only in
`content`. Unknown or repeated IDs invalidate the package. Versions 1 and 2 preserve the active component layout
when they are imported. Version 3 can include the library `panel` object from version 2.

### Mini player component layout

Long press the artwork, track information or play/pause button to move, hide or restore components. Long press
the progress strip to move it to the top or bottom edge, hide it or restore another component. A plus button
returns hidden components, including when the whole panel is hidden. A tap on the bar opens Now Playing and a
tap on the play/pause button controls playback. Each theme stores the order, hidden components and progress edge.

Theme package version 4 adds a `miniPlayer` object with `order`, `hidden` and `progress`. `order` contains
`cover`, `track_info` and `play_pause` exactly once. `hidden` may also contain `progress`. Both lists use comma
separators. `progress` is `top` or `bottom`. Versions 1 through 3 import with the current mini player layout.

### Bottom navigation layout

Long press Library, Search or Fix to reorder the bottom bar, hide a button or restore a hidden button. A plus
button also opens the restore menu when any button is hidden. Keep at least one destination visible. Editing the
bar keeps the current page open and changes only the menu. A notification can still open Fix while its button is hidden.

Theme package version 5 adds a `navigation` object with `order` and `hidden`. Both use comma-separated IDs.
`order` lists `library`, `search` and `fix` exactly once. `hidden` may list up to two of them. Versions 1 through 4
import with the current bottom navigation layout.
