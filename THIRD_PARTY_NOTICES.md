# Third-party notices

PiPlayer includes the following third-party software. Their sources are part of this repository as git submodules
under `third_party/`, pinned to the release tags named below.

## TagLib 2.3.2

- Source: https://github.com/taglib/taglib, tag `v2.3.2` (submodule `third_party/taglib`).
- Authors: Scott Wheeler, Lukas Lalinsky, Tsuda Kageyu, Stephen F. Booth, Urs Fleisch and the other contributors
  listed in its `AUTHORS` file.
- License: TagLib is offered under the GNU Lesser General Public License version 2.1 or the Mozilla Public License
  version 1.1. PiPlayer uses it under the **GNU LGPL version 2.1**; the full text is in
  `third_party/taglib/COPYING.LGPL`.
- PiPlayer ships TagLib unmodified, as the separate shared library `libtag.so`. Its complete source is in this
  repository at the tag above, and PiPlayer's own build files show how it is built.

## utfcpp

- Source: https://github.com/nemtrif/utfcpp, the commit pinned by TagLib 2.3.2 (`third_party/taglib/3rdparty/utfcpp`).
- Copyright 2006 Nemanja Trifunovic.
- License: Boost Software License 1.0 (`third_party/taglib/3rdparty/utfcpp/LICENSE`).

## Chromaprint 1.6.2

- Source: https://github.com/acoustid/chromaprint, tag `v1.6.2` (submodule `third_party/chromaprint`).
- Copyright 2010-2016 Lukas Lalinsky.
- License: MIT (`third_party/chromaprint/LICENSE.md`). PiPlayer builds Chromaprint without its FFmpeg-derived
  resampler (LGPL), so only the MIT-licensed code and KissFFT are included.

## KissFFT (bundled with Chromaprint)

- Copyright 2003-2010 Mark Borgerding. All rights reserved.
- License: BSD 3-Clause (`third_party/chromaprint/src/3rdparty/kissfft/COPYING`).

## speexdsp 1.2.1 (resampler only)

- Source: https://gitlab.xiph.org/xiph/speexdsp (mirror https://github.com/xiph/speexdsp), tag `SpeexDSP-1.2.1`
  (submodule `third_party/speexdsp`). PiPlayer compiles only `libspeexdsp/resample.c` with its headers `arch.h` and
  `speex_resampler.h`, unmodified, and links it statically into PiPlayer's JNI library.
- Copyright 2007-2008 Jean-Marc Valin, 2008 Thorvald Natvig (resample.c), 2003 and 2007 Jean-Marc Valin (headers);
  the repository's other copyright holders are listed in its `COPYING`.
- License: BSD 3-Clause. The repository's `COPYING` and the notices of the three files used
  (`nativelib/licenses/speexdsp-resampler-NOTICE.txt`) ship in the app.

## LLVM libc++ and libc++abi

- Shipped as `libc++_shared.so` from the Android NDK 30.0.16248370, because several native libraries share the C++
  runtime.
- License: Apache License 2.0 with LLVM Exceptions; older parts are dual licensed under the University of Illinois
  "BSD-Like" license and the MIT license. The full text is in `nativelib/licenses/libc++-LICENSE.txt`.

## SQLite (in androidx.sqlite:sqlite-bundled)

- The AndroidX library `androidx.sqlite:sqlite-bundled` (Apache License 2.0, listed with the other Maven modules on
  the app's licences screen) compiles the SQLite library into the app; PiPlayer's library database uses it.
- License: SQLite is in the public domain (https://sqlite.org/copyright.html). The app carries a short statement as
  `licenses/sqlite-public-domain.txt`.

## Public Suffix List (in OkHttp)

- OkHttp (Apache License 2.0) ships the Public Suffix List as the data file `PublicSuffixDatabase.list` in its Android
  library, which ends up in the APK's assets. Source: https://publicsuffix.org/list/.
- License: Mozilla Public License 2.0; the full text is in `licenses/publicsuffix-MPL-2.0.txt`. The file in the APK is
  a processed form of the list, so `licenses/publicsuffix-source.txt` says where its Source Code Form is
  (https://publicsuffix.org/list/, as carried by OkHttp 5.5.0), as the licence's section 3.2(a) asks.

## Inter 4.001

- Shipped as the unmodified upright variable TrueType font from the pinned [Google Fonts source](https://github.com/google/fonts/tree/5026800714d07231937d92eb4cceabf06e05d74e/ofl/inter).
- License: SIL Open Font License 1.1. The app carries the original notice and text in `licenses/inter-OFL.txt`.

## PT Serif 1.000W OFL

- Shipped as the unmodified Regular and Bold TrueType fonts from the pinned [Google Fonts source](https://github.com/google/fonts/tree/5026800714d07231937d92eb4cceabf06e05d74e/ofl/ptserif).
- License: SIL Open Font License 1.1. The app carries the original notice and text in `licenses/pt-serif-OFL.txt`.

## IBM Plex Mono 2.3

- Shipped as the unmodified Regular, Medium, SemiBold and Bold TrueType fonts from the pinned [Google Fonts source](https://github.com/google/fonts/tree/5026800714d07231937d92eb4cceabf06e05d74e/ofl/ibmplexmono).
- License: SIL Open Font License 1.1. The app carries the original notice and text in `licenses/ibm-plex-mono-OFL.txt`.

The app carries all of these texts in its assets under `licenses/`. The Maven modules of the runtime classpath, with their
licences, are listed on the app's licences screen (docs/library.md §14.2).

## Test recordings and fonts (not shipped)

The fingerprint tests download freely licensed recordings at test time; they are not stored in this repository.
`nativelib/fingerprint-samples.json` lists each one with its source and license:

- J. S. Bach, Goldberg Variations: Aria da Capo e Fine, and The Art of Fugue: Contrapunctus 1, performed by
  Kimiko Ishizaka, released as CC0 1.0.
- E. Grieg, Peer Gynt Suite No. 1: Morning Mood, and W. A. Mozart, Le nozze di Figaro: Overture, performed by the
  Musopen Symphony Orchestra, public domain.
- J. Strauss I, Radetzky March, performed by "The President's Own" United States Marine Band, public domain as a
  work of the U.S. federal government.

The Android test APK carries the unmodified IBM Plex Mono Regular TrueType font from the Google Fonts source above and
the unmodified Regular OpenType CFF font (2.005) from the pinned [IBM Plex source](https://github.com/IBM/plex/tree/ba3013d72a8419a22c758cc51c44e04ac7ea565b/packages/plex-mono/fonts/complete/otf).
The test assets in `app/src/androidTest/assets/fonts/` include the exact SIL Open Font License 1.1 notice and text for each fixture.
