# Local MCP stdio oversized line

Stops reading a local MCP stdio server's output after an oversized line.

- Applies to: the queue in `patches/README.md`, on the upstream tag named there.
- Prerequisites: every earlier patch in the queue.
- Patches: `close-after-oversized-line.patch`.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `close-after-oversized-line.patch`: RED PROVEN. Upstream's version on our build server failed `local_stdio_never_delivers_data_after_an_oversized_line` and `local_stdio_refuses_legacy_pipes_after_an_oversized_line` (2 of 445 tests); with the patch all 445 passed (run 48481777412).
