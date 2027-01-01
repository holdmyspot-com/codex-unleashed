# Documentation and Data Rule Routing

## Guidance

When writing or editing documentation or help for an operation, command, option, or user-facing workflow, lazy load
`${CAT_PROJECT_ROOT}/.cat/rules/include/documentation/precision.md`.

When defining, writing, parsing, reading, or processing JSON, JSONL, or YAML that this project owns, including Markdown
frontmatter, or writing a key-value pair in project-owned Markdown, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/data.md`.

When defining, serializing, or documenting Codex-Unleashed-owned `config.toml` values, lazy load
`${CAT_PROJECT_ROOT}/.cat/rules/include/codex-configuration-values.md`.
