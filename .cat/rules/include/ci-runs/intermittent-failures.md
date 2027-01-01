# Intermittent Failures

## Design Goals

- Know whether an intermittent failure is still there, and whether our change fixes it, from a run that makes the
	failure happen every time.

## Guidance

For a failure that happens on only some runs, make a forced trigger before you keep a fix for it, call it fixed, or
decide that it is gone, such as after moving to another upstream commit. A forced trigger is a change that controls what
decides whether the failure happens, such as a delay, an order of events or requests, an input size or a resource limit,
so that the failure happens on every run. A run without one, however often it passes, shows none of those things.

When the failure takes time to appear, control the clock that the code reads instead of waiting, such as by pausing and
advancing Tokio's clock or passing a fake clock in. When the code reads a clock that you cannot control, shorten the
time limit through a setting, and when the failure depends on work that piles up over time, start the test from state
that is nearly full. Use neither to change what the fix changes.

Commit the trigger so that later runs can repeat it. For a downstream patch, put the trigger in
`.github/patch-removal/<patch path without .patch>.trigger.diff`, and beside it a `.diff` that takes the fix out, whose
header lines name the tests (`Tests:`) and text of the recorded failure (`Expect:`). The removal check applies the
trigger first. For any other fix, commit the trigger as a test, or describe in the fix's commit message how to force it.

A forced trigger proves a fix only when all of these hold:

- With the trigger and the fix, the test passes.
- With the trigger and without the fix, the test fails with the recorded failure.
- A real run can reach the forced condition, such as through a slower runner or another order of events.
- Anything the trigger holds back is released after a fixed time, so that the fixed test cannot deadlock.

When the fix only lengthens a wait, a forced delay shows only that the wait is shorter than the delay. Also record a run
in which the real work took that long.

When the trigger no longer applies, such as after moving to another upstream commit, rewrite it and run it again.

When you cannot make a trigger, report that the fix is unproven and what you tried, and record both in the patch's
README entry or the fix's commit message.
