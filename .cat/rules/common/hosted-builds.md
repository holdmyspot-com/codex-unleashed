# Hosted Builds

When about to dispatch, push, or rerun a hosted build that runs a test that is new or changed for a platform the local
build cannot run, or a test that failed or flaked on that platform before, lazy load
`${CAT_PROJECT_ROOT}/.cat/rules/include/fragile-hosted-builds.md`.
