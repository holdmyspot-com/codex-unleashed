"""Writes the records of one action from a Bazel JSON execution log to a gzip file.

Usage: extract-bazel-action.py LOG MNEMONIC OUTPUT, where LOG is what `--execution_log_json_file` wrote. Two builds'
records show which input, argument or environment variable made the same action miss the remote cache.
"""
import gzip
import json
import sys


def records(lines):
    """Bazel writes pretty-printed objects back to back, so one ends at an unindented `}` or `}{`."""
    pending = []
    for line in lines:
        end = line.rstrip("\r\n")
        if end == "}{":
            yield json.loads("".join(pending) + "}")
            pending = ["{"]
        elif end == "}":
            yield json.loads("".join(pending) + "}")
            pending = []
        else:
            pending.append(line)


def main(log, mnemonic, output):
    with open(log, encoding="utf-8") as lines:
        matches = [record for record in records(lines) if record.get("mnemonic") == mnemonic]
    with gzip.open(output, "wt", encoding="utf-8") as out:
        json.dump(matches, out, indent=1, sort_keys=True)
    for record in matches:
        summary = {key: value for key, value in record.items() if key in ("digest", "runner", "cacheHit", "cacheable",
                                                                         "remoteCacheable", "remotable", "status")}
        print(f"{mnemonic}: {len(record.get('inputs', []))} inputs, {json.dumps(summary, sort_keys=True)}")
    if not matches:
        print(f"The log holds no {mnemonic} action")


if __name__ == "__main__":
    main(*sys.argv[1:])
