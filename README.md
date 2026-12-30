# Codex Unleashed

[![License](https://img.shields.io/badge/license-source--available-590540)](LICENSE.md)
[![Public patches](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/holdmyspot-com/codex-unleashed/main/docs/badges/public-patches.json)](patches)

A patched build of [OpenAI Codex](https://github.com/openai/codex). Each release applies this repository's [patch queue](patches/README.md) to one stable upstream release.

> **Unofficial:** This distribution is not affiliated with or endorsed by OpenAI.

## Install

Linux and macOS:

```sh
curl -fsSL https://github.com/holdmyspot-com/codex-unleashed/releases/latest/download/install.sh | bash
```

Windows:

```powershell
powershell -ExecutionPolicy ByPass -c "irm https://github.com/holdmyspot-com/codex-unleashed/releases/latest/download/install.ps1 | iex"
```

To install a specific release, replace `latest/download` with `download/<tag>`, for example `https://github.com/holdmyspot-com/codex-unleashed/releases/download/rust-v0.167.0%2B1/install.sh`. Each release's notes link its upstream release and applied patches.

## macOS builds are temporarily disabled

Until GitHub resolves its macOS runner problem ([community discussion 211885](https://github.com/orgs/community/discussions/211885#discussioncomment-20363545)), this project's continuous-integration runs leave out the Intel (`x86_64-apple-darwin`) and Apple silicon (`aarch64-apple-darwin`) builds, tests and packages. Current releases therefore cover Linux and Windows only. The release workflow's default still requires all six targets, so a release with that default waits for macOS to return. We revisit this in January 2027.

The maintainer can instead run the release workflow with `release_targets` set to `linux-windows` (a scheduled run needs the `FOUR_TARGET_SCHEDULE` repository variable set to `true` as well). That release covers Linux and Windows on x64 and arm64 only. It has no macOS asset, and its notes say so. The one-line `install.sh` installer on macOS will not find a macOS package in such a release, so macOS users have no installable build from it until macOS builds return.

## Windows sandbox

If you select the Windows MXC sandbox, follow [the configuration instructions for protecting files](docs/windows-mxc-sandbox.md).

## Releases

Releases are named `<upstream version>+<build>` and tagged `rust-v<upstream version>+<build>`. The [automatic release workflow](.github/workflows/upstream-auto-release.yml) is started by a maintainer. It selects the newest stable upstream release that has not been released here, applies the patch queue, runs the lint, test and release-build gates, and publishes only when all of them pass.

To rebuild an authenticated release and compare its compressed CLI archive SHA-256, use the
[release reproduction command](docs/release-verification.md#reproduce-a-release) or the
[reproduction workflow](.github/workflows/reproduce-release.yml) on that target's native runner.

## License and support

Company-owned additions are licensed under the [HoldMySpot Source-Available License](LICENSE.md) ([HTML edition](docs/LICENSE.html)); upstream OpenAI Codex remains under its [Apache License 2.0](licenses/openai-codex/LICENSE-APACHE-2.0). Distributions must include the License Terms and the Explanation. See the [Terms of Service](docs/terms.html), [Privacy Notice](docs/privacy.html), [commercial terms](docs/COMMERCIAL_TERMS.md), [support policy](SUPPORT.md), [security policy](SECURITY.md), [code of conduct](CODE_OF_CONDUCT.md) and [maintainer guide](docs/MAINTAINER.md).
