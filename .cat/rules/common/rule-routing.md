---
agents: ["main", "subagents"]
---
# Project Rule Routing

## Design Goals

- Route each project-specific reader decision directly to its authoritative rule before the reader takes the governed
	action.
- Keep project routes narrow enough that unrelated work does not receive policy it cannot apply.

## Guidance

When changing an API, configuration entry, file format, data structure, command, or documented procedure, or writing
documentation or a code comment that describes an earlier contract, lazy load
`${CAT_PROJECT_ROOT}/.cat/rules/include/contract-maintenance.md`.

When rebasing, editing, adding, or removing a downstream patch under `patches/`, lazy load
`${CAT_PROJECT_ROOT}/.cat/rules/include/patch-queue.md`.

When writing or editing documentation or help for an operation, command, option, or user-facing workflow, lazy load
`${CAT_PROJECT_ROOT}/.cat/rules/include/documentation/precision.md`.

Before constructing or running a Maven command in this project, lazy load
`${CAT_PROJECT_ROOT}/.cat/rules/include/build.md`, then `${CAT_PROJECT_ROOT}/.cat/rules/include/maven.md`.

Before delegating work to a subagent, starting a background command whose result will be read later, or acting on a
delegated run's reported results, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/common/delegated-work-evidence.md`.

Before dispatching or rerunning a CI workflow, a release rehearsal, or a bisect across patches, before changing a
workflow or the tooling it runs, or while waiting on a long CI run, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/common/ci-verification-efficiency.md`.

When creating or revising a Git commit message, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/commit-messages.md`.

When defining, writing, parsing, reading, or processing JSON, JSONL, or YAML that this project owns, including Markdown
frontmatter, or writing a key-value pair in project-owned Markdown, lazy load
`${CAT_PROJECT_ROOT}/.cat/rules/include/data.md`.

When writing code, a command, a hook, or a skill or rule instruction that passes an argument to a launcher, lazy
load `${CAT_PROJECT_ROOT}/.cat/rules/include/jlink-launchers/launcher-arguments.md`.

When defining, serializing, or documenting Codex-Unleashed-owned `config.toml` values, lazy load
`${CAT_PROJECT_ROOT}/.cat/rules/include/codex-configuration-values.md`.

When running local builds, tests, formatting, or packaging for this project, or creating, reusing, or cleaning build
caches and outputs, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/common/build-caches.md`.

Before classifying a test failure as upstream's, accepting it as a baseline failure, or excluding a test from a gate,
lazy load `${CAT_PLUGIN_ROOT}/rules/include/common/flaky-tests.md`.
