# Changelog

`CHANGELOG.md` at the repo root, hand-authored in Keep-a-Changelog format,
mirroring the web repo's `CHANGELOG.md`. Bullets are user-facing prose,
never generated from commit messages.

## When to update

After every ticket whose work lands on main — the same session that closes
the ticket:

1. Add one bullet to `[Unreleased]` under the fitting group: `Added` for new
   features, `Changed` for behavior changes, `Fixed` for bug fixes,
   `Removed` otherwise.
2. Word it as feature-area prose with a bold area lead ("**Wallets** — …")
   and end with the ticket refs (`#15`, `#16`), like the web repo's
   changelog. One bullet per ticket; a feature spanning several tickets may
   share one bullet carrying all their refs.
3. Skip what a user would never notice: an internal refactor with no
   behavior change gets no bullet of its own (its ticket's bullet covers it
   if one exists).

Completion criterion: every ticket closed since the last changelog edit is
represented by exactly one bullet in the right group, and no bullet
describes work that never landed.

## Cutting a release

See the release ritual in `docs/build-and-release.md`.
