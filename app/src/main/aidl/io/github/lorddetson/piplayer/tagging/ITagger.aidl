package io.github.lorddetson.piplayer.tagging;

import io.github.lorddetson.piplayer.tagging.TaggerReply;

/** The tag reader in the `:tagger` process (docs/library.md §4.1). */
interface ITagger {

    /** The ID of the `:tagger` process, which the main process kills when a call takes too long. */
    int pid();

    /**
     * Reads the tags of [file], which the service closes; [fileName] helps TagLib pick the format. [markLegacy] leaves the
     * bytes of text in a legacy encoding for the caller to decode (TI §3.6). A write can request front covers or ID3v1 data.
     * A lyrics request returns embedded lyrics with the content identity or a read error.
     */
    TaggerReply read(in ParcelFileDescriptor file, @nullable String fileName, boolean markLegacy, boolean frontCoverData, boolean legacyId3Data, boolean lyricsData);

    /**
     * Measures the length of [file], which the service closes, in milliseconds, without decoding it; -1 when it cannot.
     * [flacEndOf] is -1 for a walk over all frames, or a FLAC header's length, which holds unless the last frame ends
     * more than 2 s before it (docs/library.md §7).
     */
    long walkDuration(in ParcelFileDescriptor file, long flacEndOf);

    /** Applies the JSON property changes to a private working copy. The service closes both descriptors. */
    boolean writeWorkingCopy(in ParcelFileDescriptor file, in ParcelFileDescriptor changes);

    /** Reports ID3v1 fields that reject the JSON values. The service closes the changes descriptor. */
    @nullable String[] previewId3v1(in byte[] tag, in ParcelFileDescriptor changes);
}
