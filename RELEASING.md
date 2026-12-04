Releasing
=========

1. Add the release notes under `Unreleased` in `CHANGELOG.md` and commit them.
2. From a clean, up-to-date `main`, authenticate with the GitHub CLI and run `./release.sh` for a patch release. You can also pass `--minor`, `--major`, or an explicit version.
3. At the baseline profile prompt, press Enter to run `./scripts/update-baseline-profiles.sh` on a managed device. This can take up to 15 minutes. Enter `connected` to generate profiles on a connected physical device, or `n` to keep the checked-in profiles.

The script dates the changelog entry and credits contributors since the previous stable release. It commits the release and any regenerated profiles together, tags and publishes the artifacts, then pushes the next snapshot version and the tag. It creates the GitHub Release with contributor mentions and GitHub’s generated notes, then deploys the website.
