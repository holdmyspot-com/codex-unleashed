"""Prints which actions took the time in a Bazel JSON trace profile (`bazel build --profile=FILE`)."""
import gzip
import json
import sys

LONGEST = 25


def seconds(event):
    return event.get("dur", 0) / 1_000_000


def phases(action, events):
    """The categories of the events that ran inside `action`, on its thread."""
    end = action["ts"] + action.get("dur", 0)
    inside = {
        event.get("cat", "")
        for event in events
        if event is not action and action["ts"] <= event["ts"] and event["ts"] + event.get("dur", 0) <= end
    }
    return ", ".join(sorted(inside - {""})) or "-"


def main(path):
    with gzip.open(path, "rt", encoding="utf-8") as stream:
        profile = json.load(stream)
    events = [event for event in profile["traceEvents"] if event.get("ph") == "X" and "ts" in event]
    threads = {}
    for event in events:
        threads.setdefault(event.get("tid"), []).append(event)
    for title, category in (("Critical path", "critical path component"), ("Longest actions", "action processing")):
        found = sorted((e for e in events if e.get("cat") == category), key=seconds, reverse=True)[:LONGEST]
        print(f"{title}:")
        if not found:
            print(f"  the profile holds no '{category}' event")
        for event in found:
            detail = ""
            if category == "action processing":
                detail = f"  [{phases(event, threads[event.get('tid')])}]"
            print(f"  {seconds(event):8.1f} s  {event.get('name', '?')}{detail}")


if __name__ == "__main__":
    main(sys.argv[1])
