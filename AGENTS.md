# AGENTS.md

Facts for AI agents working on jpm-changeset. jpm's own rules are in
[jpm's AGENTS.md](https://github.com/java-package-manager/jpm/blob/main/AGENTS.md).

| What | Command |
|---|---|
| Checks (jpm-format's formatting and lint among them), then the tests, as CI runs them | `jpm check` |
| Test | `jpm test` |
| Format | `jpm format` |
| Build | `jpm build` |
| Run on a project | `JPM_EXE=jpm JPM_PROJECT_DIR=<project> jpm start -- <command>` |

- `src/dev/jpm/changeset/Main.java`: the commands. `Changeset`: the files. `Plan`: what a release bumps and
  writes. `Workspace`: the modules, read from jpm (`JpmClient`, `jpm api`). `Manifests`: the version edit.
- No dependencies besides jpm's client (`dev.jpm:jpm-api`); no `//` or `/* */` comments in sources and tests (jpm-format's `NonJavadocComment`, part of `jpm check`).
- It never reads what a manifest means: modules, versions and dependencies come from jpm. It only finds and
  replaces the `"version"` value it bumps.
- `Settings`: `jpm-changeset.jsonc`, checked in full in one place. A new key goes into `Settings.KEYS`,
  `jpm-changeset.schema.json` and the README; a test checks all three.
- Do not push, tag, or file issues without being asked.
