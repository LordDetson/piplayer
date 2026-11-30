"""Generate synthetic ReplayGain fixtures with ffmpeg (libopus required) and AtomicParsley."""

import pathlib
import struct
import subprocess


OUT = pathlib.Path("app/src/androidTest/assets/replaygain")


def encode(name, codec, tags, *options, duration=1):
    output = OUT / name
    metadata = [part for key, value in tags.items() for part in ("-metadata", f"{key}={value}")]
    subprocess.run([
        "ffmpeg", "-y", "-v", "error", "-f", "lavfi", "-i", f"sine=frequency=1000:sample_rate=48000:duration={duration}",
        "-c:a", codec, "-fflags", "+bitexact", "-flags:a", "+bitexact", *metadata, *options, str(output),
    ], check=True)
    return output


def set_opus_head_gain(path, gain):
    data = bytearray(path.read_bytes())
    head = 27 + data[26]
    assert data[head:head + 8] == b"OpusHead"
    end = head + sum(data[27:head])
    struct.pack_into("<h", data, head + 16, gain)
    data[22:26] = bytes(4)
    checksum = 0
    for byte in data[:end]:
        checksum ^= byte << 24
        for _ in range(8):
            checksum = ((checksum << 1) ^ (0x04C11DB7 if checksum & 0x80000000 else 0)) & 0xFFFFFFFF
    struct.pack_into("<I", data, 22, checksum)
    path.write_bytes(data)


def add_apev2_tag(source, output, tags):
    items = bytearray()
    for name, value in tags.items():
        key, data = name.encode("ascii"), value.encode("utf-8")
        items += struct.pack("<II", len(data), 0) + key + b"\0" + data
    footer = b"APETAGEX" + struct.pack("<IIII", 2000, len(items) + 32, len(tags), 0) + bytes(8)
    output.write_bytes(source.read_bytes() + items + footer)


def add_mp4_track_gain(path):
    subprocess.run(["AtomicParsley", str(path), "--rDNSatom", "-6.00 dB", "name=REPLAYGAIN_TRACK_GAIN",
                    "domain=com.apple.iTunes", "--overWrite"], check=True, stdout=subprocess.DEVNULL)
    # AtomicParsley updates the version-zero movie header's modification time on each run.
    data = bytearray(path.read_bytes())
    header = data.index(b"mvhd")
    assert data[header + 4] == 0
    data[header + 12:header + 16] = data[header + 8:header + 12]
    path.write_bytes(data)


if __name__ == "__main__":
    OUT.mkdir(parents=True, exist_ok=True)
    encode("plain.flac", "flac", {})
    flac_tags = {
        "rEpLaYgAiN_TrAcK_gAiN": "-6.00 dB",
        "REPLAYGAIN_ALBUM_GAIN": "+6.00 dB",
        "REPLAYGAIN_TRACK_PEAK": "0.125",
        "REPLAYGAIN_ALBUM_PEAK": "0.75",
    }
    encode("tagged.flac", "flac", flac_tags)
    encode("short-plain.flac", "flac", {}, duration=0.125)
    encode("short-tagged.flac", "flac", flac_tags, duration=0.125)
    encode("quiet-middle.flac", "flac", {"REPLAYGAIN_TRACK_GAIN": "+12.00 dB", "REPLAYGAIN_TRACK_PEAK": "0.125"},
           "-af", "volume=if(between(t\\,0.5\\,2.5)\\,0.1\\,1):eval=frame", duration=3)
    encode("plain.opus", "libopus", {})
    set_opus_head_gain(encode("tagged.opus", "libopus", {"R128_TRACK_GAIN": "-2816"}), 768)
    plain_mp3 = encode("plain.mp3", "libmp3lame", {}, "-id3v2_version", "0", "-write_id3v1", "0")
    encode("tagged.mp3", "libmp3lame", {"REPLAYGAIN_TRACK_GAIN": "-6.00 dB"})
    add_apev2_tag(plain_mp3, OUT / "ape-tagged.mp3", {"REPLAYGAIN_TRACK_GAIN": "-6.00 dB", "REPLAYGAIN_TRACK_PEAK": "0.125"})
    encode("plain.m4a", "aac", {})
    add_mp4_track_gain(encode("tagged.m4a", "aac", {}))
