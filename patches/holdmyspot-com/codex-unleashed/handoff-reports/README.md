# Readable handoff reports (`show_handoff_reports`)

`show-handoff-reports.patch` adds the top-level `show_handoff_reports` setting (default `false`). When enabled, each foreground compaction is preceded by one extra model request for a plain-text report of completed work, decisions, evidence and remaining work. The report is published as an ordinary agent message, so it shows in the transcript and stays in the rollout, separate from the compaction summary and the encrypted compaction state. A failed report request is logged and skipped; the compaction does not depend on it. Omitted or `false` makes no extra request. It is independent of `show_agent_messages` and `force_reasoning_summaries`.

- Tests (`core/tests/suite/compact_handoff_report.rs`): `omitted_setting_requests_no_report_and_shows_none`, `enabled_local_compaction_publishes_report_that_survives_resume`, `enabled_remote_compaction_keeps_report_apart_from_encrypted_state`; config test `show_handoff_reports_defaults_to_disabled_and_is_independent_of_reasoning_settings`.
- RED PROVEN locally: without the production change 1 of the 3 suite tests passed and 2 failed (log kept with the evidence). Green: all 3 pass, also on the combined tree with the other two patches (2026-12-19).
- Verified against a scripted mock model with a real resume of the stored rollout.
- Live check (2026-12-22, `gpt-6.2-astra`, low effort, 4 model responses): a resumed session with a low
  `model_auto_compact_token_limit` published the report before the compaction, and a later app-server `thread/resume`
  of that session returned the report. The TUI display was not viewed.
