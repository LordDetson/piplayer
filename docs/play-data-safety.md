# Google Play data handling review

This review covers the PiPlayer Play candidate built from `0fc50587`, including the on-demand Internet radio module.
The release privacy policy and Data safety form must describe the final signed Play build and its enabled services.
See [Google Play's Data safety guidance](https://support.google.com/googleplay/android-developer/answer/10787469)
and [User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311).

## Track identification and covers

- Online lookups require the identification disclosure and opt-in. The switch also controls background cover
  requests for albums on screen. Turning it off disables further online identification and cover requests.
- AcoustID lookups send Chromaprint fingerprints, track durations and the application's key. A build with an
  empty key omits this lookup. The release form must account for the configured release key. AcoustID publishes
  retention periods of 14 days for server logs and 90 days for user agents and IP addresses per application.
  PiPlayer uses AcoustID's lookup endpoint. [AcoustID privacy policy](https://acoustid.org/privacy).
- MusicBrainz lookups send metadata search terms derived from audio tags or file names, durations and MusicBrainz
  identifiers. MetaBrainz says its API logs contain IP addresses, user agents, endpoint paths and request parameters.
  [MetaBrainz privacy policy](https://metabrainz.org/privacy).
- Cover Art Archive requests include release or release-group identifiers. The image request can redirect
  to the Internet Archive. PiPlayer can cache covers and save an image on a confirmed tag edit or folder export.
  [Cover Art Archive API](https://musicbrainz.org/doc/Cover_Art_Archive/API) and
  [service terms and storage](THIRD_PARTY_SERVICES.md#cover-art-archive-and-the-internet-archive).

PiPlayer's identification and directory clients identify the app, its version and its support contact in the
User-Agent. The services also receive the source IP address in normal network traffic.

## Internet radio

- **Module installation.** The Play version requests the radio module after the user chooses **Install**. Google's
  Play Feature Delivery documentation lists device metadata and the app version for selecting a module and
  preserving it across updates and restore. Google reports encrypted data and a fixed retention period.
  [Play Feature Delivery Data safety](https://developer.android.com/guide/playcore/feature-delivery#data-safety).
- **Directory.** Search and loading more results send the entered station name, country code, language and genre,
  when present, plus pagination to a Radio Browser mirror over HTTPS. The country code is a search filter.
  [Radio Browser API](https://docs.radio-browser.info/).
- **Playback.** Selecting a station opens its stream URL in Media3. The selected stream host receives the
  connection IP address and the requested URL, including any query parameters in that URL. This also applies
  to stations the user adds manually.
- **Saved stations.** Custom station names and URLs and directory favorites are stored in the settings file.
  The file is included in Android's backup and device transfer rules. A custom URL may contain query parameters.

## Local data and user-directed transfers

- Android backup and device transfer include the user database, settings and the app language preference.
  The library index, cover cache, saved playback queue and local crash files are outside that backup allowlist.
- PiPlayer builds problem reports locally. The report shows device and app details and offers an optional
  identification trace. Users choose whether to copy the report or share a crash report with another app.
- The system file picker and Android Sharesheet let users choose where to save or send a configuration or theme.
  Local playback, tag editing and lyrics from audio tags or folder files use the library on the device.

## Release checks

- Check the signed AAB, enabled services and installed module. Verify the identification opt-in, radio offer,
  directory request, named stream provider and backup disclosures against that build.
- Confirm each recipient's treatment of query data, IP addresses, retention and deletion. The current review
  confirms AcoustID's published log periods and MetaBrainz's logged fields. Radio Browser mirror and station
  retention depend on the recipients. Use the ephemeral processing label only for flows that meet Google's
  memory-only and real-time retention criteria.
  [Google Play's collection and sharing guidance](https://support.google.com/googleplay/android-developer/answer/10787469).
- Publish the matching privacy policy inside the app and at the public URL listed in Play Console. Include the
  developer contact, handling and retention practices, and how users can request deletion where applicable.
  Recheck both the form and the policy if another network integration is added.
  [Google Play privacy policy requirements](https://support.google.com/googleplay/android-developer/answer/10144311#privacy-policy).
