---
agents: ["main", "subagents"]
---
# Project Rule Routing

## Design Goals

- Route each project-specific reader decision directly to its authoritative rule before the reader takes the governed
	action.
- Keep project routes narrow enough that unrelated work does not receive policy it cannot apply.

## Guidance

Read the index of each area of your next action before that action, and in it apply every route whose condition holds.

- Patches: adding, editing, porting, removing or testing a downstream patch under `patches/`, moving the queue to another
	upstream commit, changing a Cargo or Bazel module dependency, or claiming that something fails on upstream: read
	`${CAT_PROJECT_ROOT}/.cat/rules/include/rule-routing/patch-queue.md`.
- CI and remote runs: changing a workflow or the tooling it runs; dispatching, rerunning, waiting on, cancelling or
	reporting a CI, release, rehearsal or probe run; pushing a verification branch; connecting to a remote runner; any
	test, job or build that fails or hangs: read `${CAT_PROJECT_ROOT}/.cat/rules/include/rule-routing/ci-runs.md`.
- Local builds: running a build, test, formatter, packaging or Maven command on this machine, or creating or cleaning
	build caches and outputs: read `${CAT_PROJECT_ROOT}/.cat/rules/include/rule-routing/local-builds.md`.
- Git: writing a commit message or pushing to `main`: read `${CAT_PROJECT_ROOT}/.cat/rules/include/rule-routing/git.md`.
- Documentation and data: writing documentation or help; JSON, JSONL, YAML or Markdown key-value data that this project
	owns; Codex-Unleashed `config.toml` values: read `${CAT_PROJECT_ROOT}/.cat/rules/include/rule-routing/docs-and-data.md`.

Before delegating work to a subagent, starting a background command whose result will be read later, or acting on a
delegated run's reported results, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/common/delegated-work-evidence.md`.
