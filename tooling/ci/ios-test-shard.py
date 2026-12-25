#!/usr/bin/env python3
"""Prints the xcodebuild arguments that select one shard of the iOS tests.

Usage: ios-test-shard.py <shard> <shard count>   (shards count from 1)

SnapshotTests renders one screen after another on the main actor, so it takes
most of the suite's time. Every shard but the last runs an explicit list of its
tests. The last shard runs everything except those lists, so a test this script
does not recognize still runs there instead of being dropped.
"""

import pathlib
import re
import sys

SUITE = "SnapshotTests"
# Seconds on the macos-26 runner, only to balance shards. Unlisted tests take
# about DEFAULT. A stale number makes a shard slower, never incomplete.
DEFAULT = 3
SLOW = {
    "rolloutScreensDark": 34,
    "settingsScreens": 21,
    "cameraReviewRadial": 19,
    "cameraReviewAlternatives": 13,
    "friendHistory": 11,
    "rolloutScreensLargeText": 8,
    "search": 7,
    "sendSheetGroup": 6,
    "viewerFinishingUpdate": 6,
}
# Every suite other than SnapshotTests, all in the last shard.
OTHER_SUITES = 95


def snapshot_tests(directory: pathlib.Path) -> list[str]:
    names = []
    for path in sorted(directory.glob("*.swift")):
        declaration = None
        for line in path.read_text().splitlines():
            if match := re.match(r"(?:@.* )?(?:struct|extension|class|enum|actor) (\w+)", line):
                declaration = match[1]
            if declaration == SUITE and (match := re.match(r"  @Test func (\w+)\(\)", line)):
                names.append(match[1])
    return names


def main() -> None:
    shard, count = (int(argument) for argument in sys.argv[1:])
    if not 1 <= shard <= count:
        sys.exit(f"error: shard {shard} is not between 1 and {count}.")
    tests = snapshot_tests(pathlib.Path(__file__).parents[2] / "apps/ios/WhispTests")
    if len(tests) < count:
        sys.exit(f"error: found only {len(tests)} tests in {SUITE}. Update the patterns in {sys.argv[0]}.")

    loads = [0] * (count - 1) + [OTHER_SUITES]
    shards: list[list[str]] = [[] for _ in range(count)]
    for test in sorted(tests, key=lambda name: (-SLOW.get(name, DEFAULT), name)):
        lightest = loads.index(min(loads))
        loads[lightest] += SLOW.get(test, DEFAULT)
        shards[lightest].append(test)

    if shard < count:
        option, selected = "-only-testing", shards[shard - 1]
    else:
        option, selected = "-skip-testing", [test for tests in shards[:-1] for test in tests]
    for test in selected:
        print(f"{option}:WhispTests/{SUITE}/{test}()")


main()
