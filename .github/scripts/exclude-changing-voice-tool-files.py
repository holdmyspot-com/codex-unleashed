"""Leaves the files that differ on every runner out of upstream's Windows voice build tool inputs.

Usage: exclude-changing-voice-tool-files.py GENERATOR, where GENERATOR is upstream's
.github/scripts/voice_windows_tools.py. The Cygwin setup logs and the installer copy in the pkgconf image change between
runners, so the GStreamer build step never matched a cached result. For the BuildBuddy trial only.
"""
import pathlib
import sys

REPLACEMENTS = (
    ('"cygwin/etc/pki/ca-trust/extracted/java/cacerts"]',
     '"cygwin/etc/pki/ca-trust/extracted/java/cacerts", "cygwin/var/log/**"]'),
    ('glob(["pkgconf-image/**"], ', 'glob(["pkgconf-image/**"], exclude = ["pkgconf-image/pkgconf.msi"], '),
)


def main(generator):
    path = pathlib.Path(generator)
    text = path.read_bytes()
    for old, new in REPLACEMENTS:
        if text.count(old.encode()) != 1:
            sys.exit(f"Expected exactly one {old} in {path}")
        text = text.replace(old.encode(), new.encode())
    path.write_bytes(text)


if __name__ == "__main__":
    main(*sys.argv[1:])
