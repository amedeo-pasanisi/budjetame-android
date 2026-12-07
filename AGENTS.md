# AGENTS.md

## Agent skills

### Issue tracker

Issues live in this repo's GitHub Issues, driven via the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Triage labels

Five canonical roles mapped to labels `needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`. See `docs/agents/triage-labels.md`.

### Domain docs

single-context: one `CONTEXT.md` and `docs/adr/` at the repo root. See `docs/agents/domain.md`.

### Changelog

Hand-authored `CHANGELOG.md` at the repo root: after every ticket whose work lands, add one `[Unreleased]` bullet. See `docs/agents/changelog.md`.

### Build and release

No CI: builds, signing, version bumps and the Play upload are manual. See `docs/build-and-release.md`.
