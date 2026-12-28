# jpm-changeset

Versions and changelogs for [jpm](https://github.com/java-package-manager/jpm) projects, the way
[changesets](https://github.com/changesets/changesets) does it for npm: each change that should be released
comes with a small file that says which modules it touches, how much (major, minor or patch) and what to write
in the changelog. Releasing applies them all at once.

```sh
jpm add github:java-package-manager/jpm-changeset   # declare it in the project (needs jpm 0.26.0 or newer)
```

## Use

```sh
jpm changeset add --module core --minor --message "Add a cache for parsed manifests."
jpm changeset status        # the pending changesets and the versions they give
jpm changeset version       # bump the versions, write CHANGELOG.md, delete the changesets
jpm changeset publish       # release what has no tag yet with jpm publish, and tag it
```

`jpm changeset` alone is `jpm changeset add`. In a terminal it asks for the modules, the bump and the
summary; in scripts, `--module` (repeatable), `--major`/`--minor`/`--patch` and `--message` say them. A
project with one module needs no `--module`. `--empty` records that a change needs no release.

A changeset is a Markdown file in `.changeset/` with a random name. Commit it with the change:

```md
---
"core": minor
"api": patch
---

Add a cache for parsed manifests.
```

## Releasing

`jpm changeset version` applies every pending changeset:

- each named module's `"version"` rises by the largest bump it has (below 1.0.0, a breaking change raises
  the minor version); only the value in `project.jsonc` changes, so comments and layout stay;
- a workspace module that depends on a released one gets a patch release that names the new version;
- modules that inherit their version from the workspace root are released together;
- each released module's `CHANGELOG.md` gets an entry at the top, grouped into major, minor and patch
  changes;
- the applied changesets are deleted.

Review and commit that, then `jpm changeset publish` runs `jpm publish --module <name>` for every module whose
version has no tag yet (only the first call builds, with jpm 0.40.0 or newer), and tags it when that succeeds: `1.3.0` in a project with one module, `core@1.3.0` in a
workspace. When `jpm publish` fails, it stops, and that module gets no tag. The tag's message is the module's name
and version, then its `CHANGELOG.md` entry, so release notes can be made from it (changeset-action does). Push
the tags with `git push --follow-tags`.

`jpm publish` is an alias that several extensions take, and each one decides what a module needs:
[maven-publish](https://github.com/java-package-manager/maven-publish) publishes modules with a `"group"` to
Maven repositories, [mc-publish](https://github.com/java-package-manager/mc-publish) publishes Minecraft plugins.
A module that none of them has anything for is not released: jpm exits 3 for it, which always means nothing to do,
and `jpm changeset publish` gives it no tag (and changeset-action no GitHub release). `--repository <name>` and `--no-wait`
are passed on to `jpm publish`. When nothing provides `jpm publish`, `jpm changeset publish` says so and only
tags.

A project whose release is its Git tag, such as a jpm extension (`jpm add` installs those from their Git
source), needs no jpm publish: `jpm changeset publish --tag-only` only tags. To make that the project's
default, so `jpm changeset publish` and changeset-action tag only, set it in
`jpm-changeset.jsonc` next to the root `project.jsonc`:

```jsonc
{ "tagOnly": true }
```

### In GitHub Actions

[changeset-action](https://github.com/java-package-manager/changeset-action) keeps a `Version <version>`
pull request with what `jpm changeset version` changes, and releases when it is merged with
`jpm changeset publish`, which runs `jpm publish --module <name>` for every released module: maven-publish
publishes the ones with a `"group"` to Maven, mc-publish publishes Minecraft plugins, both on the `publish`
alias of the extensions the project declares. No other workflow step is needed. It installs jpm when the
workflow has not (`publish: false` only tags):

```yaml
- uses: actions/checkout@v7
  with: { fetch-depth: 0 }
- uses: java-package-manager/changeset-action@v1
```

## Prereleases

`jpm changeset pre enter beta` starts prerelease mode. Each `jpm changeset version` then releases versions
like `1.4.0-beta.0`, `1.4.0-beta.1`, … (each module counts its own), always bumped from the version before
prerelease mode, and keeps the changesets; a prerelease's changelog entry lists only the changesets no earlier
prerelease had. `jpm changeset pre exit` ends it: the next `version` releases `1.4.0` with every change
since prerelease mode began, and deletes the changesets. The state is in `.changeset/pre.json`; commit it.

## Groups

In `jpm-changeset.jsonc`, next to the root `project.jsonc`:

```jsonc
{
  "fixed": [["core", "api"]],      // always released together, at one version
  "linked": [["web", "admin"]]     // the ones that are released share the highest new version
}
```

A *fixed* group releases all its modules whenever one of them changes, at the highest version among them.
A *linked* group releases only the modules that changed, but gives them the same version. A module can be in
one group only, fixed or linked.

## Settings

`jpm-changeset.jsonc`, next to the root `project.jsonc`, takes `"fixed"`, `"linked"` (see [Groups](#groups)),
`"tagOnly"` (see [Releasing](#releasing)) and `"$schema"`, nothing else. Every command checks it in full before
it does anything, and so does `jpm check`: an unknown key, a value of the wrong type, a group naming something
that is not a module of the workspace, or a module in two groups is an error with its line.

`jpm-changeset.schema.json` describes the file. jpm-changeset declares it (`"settings"` in its manifest, which
needs jpm 0.26.0; jpm 0.25.0 and older reject the manifest), so editors that ask jpm, such as
[jpm-intellij](https://github.com/java-package-manager/jpm-intellij), apply it to `jpm-changeset.jsonc` by
themselves. For other editors, add it to the file:

```jsonc
{
  "$schema": "https://github.com/java-package-manager/jpm-changeset/releases/latest/download/jpm-changeset.schema.json",
  "tagOnly": true
}
```

## Checking

`jpm changeset status --check` fails when a module changed since the base branch (`--since <ref>`, by
default `origin/main`, else `main`) and no changeset releases it, when a version changed other than by a
release, or when `jpm-changeset.jsonc` is not valid (see [Settings](#settings)). It is also the
`changeset:status` check of `jpm check`, so CI catches a pull request that forgot its changeset, changed a
version by hand or broke the settings, each problem with its file and line:

```yaml
- run: jpm check --frozen
```

A version may only change to what `jpm changeset version` makes of the changesets on the base branch, and
those changesets must be applied. That is what changeset-action's version pull request does, and running
`jpm changeset version` on a branch of your own passes too, whatever the branch is called. The changesets must be
on the base branch first: adding one and applying it in the same pull request fails. A new module can start at
any version.

## Developing

```sh
jpm check     # the checks (jpm-format's formatting and lint among them), then the tests, as CI runs them
jpm format    # format the sources with jpm-format
jpm build
JPM_EXE=jpm JPM_PROJECT_DIR=/path/to/a/project jpm start -- status
```

`jpm-changeset.schema.json` must list exactly the keys `Settings.KEYS` has, and the README's examples of
`jpm-changeset.jsonc` must be valid; a test checks both. A release is a version change in `project.jsonc` on
main: CI tags it and creates a GitHub release with `jpm-changeset.schema.json`, for its stable URL.
