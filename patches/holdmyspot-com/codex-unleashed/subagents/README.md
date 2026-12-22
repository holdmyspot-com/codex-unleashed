# Subagent picker

What `/subagents` can show and do:

- `picker_state_controls.patch`: lets the picker keep its selection and search text, and act on shortcut keys, when no row
  matches.
- `name_search.patch`: typing filters agents by name or agent path, ignoring case. As in Codex's other searchable
  lists, an approval that arrives within a second of a key press stays hidden until the list is closed.
- `status_filters.patch`: marks each agent as working, waiting for input or approval, idle, closed, in error or unknown.
  Ctrl+S chooses which statuses to show. The picker remembers the search text and that choice for each session while
  Codex runs.

- Applies to: the queue in `patches/README.md`, on the upstream tag named there.
- Prerequisites: every earlier patch in the queue.
- Patches: `picker_state_controls.patch`, `name_search.patch`, `status_filters.patch`.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `picker_state_controls.patch`: RED PROVEN (compile level: the new tests do not compile without the production change). The four agent_picker_state tests do not compile without the patch's new picker parameters and pass 4/4 with them (runs 48482972688, 48482995392).
- `name_search.patch`: RED PROVEN (local). `open_agent_picker_search_filters_case_insensitive_and_preserves_refresh_state`
  fails without the patch's production change (`filtered.contains("VIEW")`) and passes with it.
- `status_filters.patch`: RED PROVEN (compile level, local: the `agent_picker_status_filters` tests use types and events
  that only the patch adds). With the patch, all 38 `codex-tui` library tests whose names contain `agent_picker` pass
  locally with `RUST_MIN_STACK=8388608` and `WT_SESSION` unset. With `WT_SESSION` set, as Windows Terminal sets it,
  `open_agent_picker_prompts_when_subagents_disabled` run alone fails because the rendered popup differs from its
  snapshot; unsetting that one variable makes it pass.
  `agent_picker_status_filters_attached_main_agent_has_a_known_status` failed locally before the patch read the main
  agent's status from the attach response, and passes with it.
