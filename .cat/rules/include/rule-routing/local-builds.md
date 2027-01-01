# Local Build Rule Routing

## Guidance

When running local builds, tests, formatting, or packaging for this project, or creating, reusing, or cleaning build
caches and outputs, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/build-caches.md`.

Before constructing or running a Maven command in this project, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/build.md`, then `${CAT_PROJECT_ROOT}/.cat/rules/include/maven.md`.
