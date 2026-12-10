# Subagent picker

Controls for the subagent picker state.

- Applies to: the queue in `patches/README.md`, on the upstream tag named there.
- Prerequisites: every earlier patch in the queue.
- Patches: `picker_state_controls.patch`.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `picker_state_controls.patch`: RED PROVEN (compile level: the new tests do not compile without the production change). The four agent_picker_state tests do not compile without the patch's new picker parameters and pass 4/4 with them (runs 48482972688, 48482995392).
