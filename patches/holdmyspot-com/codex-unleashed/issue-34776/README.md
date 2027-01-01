# Responsive startup and resume

- Issue: [openai/codex#34776](https://github.com/openai/codex/issues/34776)
- Applies to: upstream `openai/codex` tag `rust-v0.180.0`, commit `cc8ab2ea5654c15673ca3095fee461c88429a0c3`.
- Prerequisites: none. The two patches apply independently.

## Single startup skills refresh

[avoid-duplicate-startup-skills-refresh.patch](avoid-duplicate-startup-skills-refresh.patch)

### Intent

The TUI starts a background skills refresh at startup, then the first session configuration for the same directory issues a second, blocking request for the same metadata. The patch records the startup refresh's directory so that first configuration reuses it. Later configurations, other directories and explicit user refreshes still request fresh metadata, and a failed background refresh still reaches the normal error display. Skill mentions work whether the metadata arrives before or after the session configuration.

### Verification

From the patched upstream checkout root:

```sh
cd codex-rs && cargo nextest run -p codex-tui -E 'test(startup_skills_refresh_)'
just fmt-check
```

## Background skill warmup on resume

[background-session-skill-warmup.patch](background-session-skill-warmup.patch)

### Intent

Session startup, resume and fork wait for plugin and skill discovery before the conversation accepts input. The patch moves that discovery into a background task the session owns, so a restored conversation is available while it runs. The first execution context waits for the warmup before its normal discovery, and history restoration no longer scans skills. Cancelling a waiting request leaves the warmup for the next one, a failed warmup still lets execution discover skills, and dropping the session aborts unfinished work. Plugin setup that hooks and MCP need stays synchronous.

A cold client resume registers skill watches after the resume response and its restored-state notifications, then invalidates cached metadata and sends a refresh notification so changes made before the watches were ready reach the client. Only the active listener generation can install those watches; a closed or replaced listener discards them. New sessions and forks keep registering watches before their responses.

### Verification

From the patched upstream checkout root:

```sh
cd codex-rs && cargo nextest run -p codex-core -p codex-app-server -E 'test(resume_warmup_tests) | test(late_skill_watches_) | test(cold_resume_refreshes_skill_metadata_after_watches_are_ready) | test(production_turn_warns_and_omits_unreadable_host_skill)'
just fmt-check
```

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `avoid-duplicate-startup-skills-refresh.patch`: RED PROVEN. Both startup_skills_refresh_ tests fail without the production change and pass with it (run 48494063798).
- `background-session-skill-warmup.patch`: RED PROVEN (compile level: the new tests do not compile without the production change). The warmup tests fail to compile without the production change and pass 10/10 with it (run 48482766849).
