package dev.jpm.changeset;

import dev.jpm.api.client.Results;
import dev.jpm.api.json.Jsonc;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChangesetTest {
    @Test
    void bumpsVersions() {
        assertEquals("2.0.0", Bump.MAJOR.apply("1.4.2"));
        assertEquals("1.5.0", Bump.MINOR.apply("1.4.2"));
        assertEquals("1.4.3", Bump.PATCH.apply("1.4.2"));
        assertEquals("0.4.0", Bump.MAJOR.apply("0.3.9"), "below 1.0.0 a breaking change raises the minor version");
        assertEquals("1.0.1", Bump.PATCH.apply("1.0.0-SNAPSHOT"));
        assertThrows(ChangesetException.class, () -> Bump.PATCH.apply("1.0"));
        assertEquals(Bump.MAJOR, Bump.PATCH.max(Bump.MAJOR));
    }

    @Test
    void readsAndWritesChangesets() {
        Changeset c = Changeset.parse(
                "brave-cats",
                "---\n\"core\": minor\napp: patch\n'core': patch\n---\n\nAdd a cache.\n\nIt is fast.\n"
        );
        assertEquals(Map.of("core", Bump.MINOR, "app", Bump.PATCH), c.releases());
        assertEquals("Add a cache.\n\nIt is fast.", c.summary());
        assertEquals(c, Changeset.parse("brave-cats", c.format()));
        assertTrue(Changeset.parse("e", "---\n---\n\nNothing to release.\n").releases().isEmpty());
        assertThrows(ChangesetException.class, () -> Changeset.parse("x", "core: minor\n"));
        assertThrows(ChangesetException.class, () -> Changeset.parse("x", "---\ncore: huge\n---\n"));
    }

    private static Workspace workspace(Path root) throws Exception {
        Files.writeString(
                root.resolve("project.jsonc"),
                "{ \"name\": \"shop\", \"version\": \"1.0.0\", \"workspace\": [\"core\", \"api\", \"app\", \"docs\"] "
                        + "}"
        );
        for (String m : List.of("core", "api", "app", "docs")) Files.createDirectories(root.resolve(m));
        Files.writeString(root.resolve("core/project.jsonc"), "{ \"name\": \"core\", \"version\": \"1.2.0\" }");
        Files.writeString(root.resolve("api/project.jsonc"), "{ \"name\": \"api\" }");
        Files.writeString(root.resolve("app/project.jsonc"), "{ \"name\": \"app\" }");
        Files.writeString(
                root.resolve("docs/project.jsonc"),
                "{\n  // the docs site\n  \"name\": \"docs\",\n  \"version\": \"0.3.0\"\n}\n"
        );
        return Workspace.of(Results.project(project(root)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> project(Path root) {
        String load =
                """
                        { "dir": "%s", "name": "shop", "version": "1.0.0", "workspace": true, "modules": [
                          { "name": "core", "group": "g", "version": "1.2.0", "dir": "%s/core" },
                          { "name": "api", "group": "g", "version": "1.0.0", "dir": "%s/api",
                            "dependencies": [{ "key": "workspace:core", "kind": "workspace", "module": "core" }] },
                          { "name": "app", "version": "1.0.0", "dir": "%s/app",
                            "dependencies": [{ "key": "workspace:api", "kind": "workspace", "module": "api" }] },
                          { "name": "docs", "version": "0.3.0", "dir": "%s/docs" } ] }
                        """.formatted(
                        root,
                        root,
                        root,
                        root,
                        root
                );
        return (Map<String, Object>) Jsonc.parse(load);
    }

    @Test
    void readsSettingsFromItsOwnFile(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("jpm-changeset.jsonc"), """
                { "fixed": [["core", "api"]], "tagOnly": true }
                """);
        Workspace ws = workspace(root);
        assertEquals(List.of(List.of("core", "api")), ws.settings().fixed());
        assertEquals(new Main.PublishOptions(true, List.of()), Main.parsePublish(List.of(), ws.settings()));
    }

    @Test
    void checksEverySetting() {
        List<String> modules = List.of("core", "api", "web", "admin");
        Settings ok = Settings.parse("""
                {
                  "$schema": "https://example.com/jpm-changeset.schema.json",
                  "fixed": [["core", "api"]],
                  "linked": [["web", "admin"]],
                  "tagOnly": true
                }
                """, modules);
        assertEquals(List.of(), ok.problems());
        assertEquals(
                new Settings(List.of(List.of("core", "api")), List.of(List.of("web", "admin")), true, List.of()),
                ok
        );
        Settings bad = Settings.parse("""
                {
                  "fixd": [],
                  "fixed": [["core", "api"], ["api", "web"], "admin"],
                  "linked": [["core", "cli", 3]],
                  "tagOnly": "yes",
                  "$schema": 1
                }
                """, modules);
        assertEquals(
                List.of(
                        new Settings.Problem(
                                "\"fixd\" is not a setting",
                                2,
                                "the settings are \"$schema\", \"fixed\", \"linked\", \"tagOnly\""
                        ),
                        new Settings.Problem(
                                "\"api\" is in \"fixed\"[0] and in \"fixed\"[1]",
                                3,
                                "a module can be in one group only, fixed or linked"
                        ),
                        new Settings.Problem(
                                "\"fixed\" must be a list of groups, each a list of module names, such as [[\"core\", "
                                        + "\"api\"]]",
                                3,
                                null
                        ),
                        new Settings.Problem(
                                "\"core\" is in \"fixed\"[0] and in \"linked\"[0]",
                                4,
                                "a module can be in one group only, fixed or linked"
                        ),
                        new Settings.Problem(
                                "\"cli\" in \"linked\"[0] is not a module of this project",
                                4,
                                "the modules are core, api, web, admin"
                        ),
                        new Settings.Problem(
                                "\"linked\" must be a list of groups, each a list of module names, such as [[\"core\", "
                                        + "\"api\"]]",
                                4,
                                null
                        ),
                        new Settings.Problem("\"tagOnly\" must be true or false", 5, null),
                        new Settings.Problem(
                                "\"$schema\" must be a string",
                                6,
                                "the URL or path of jpm-changeset.schema.json"
                        )
                ),
                bad.problems()
        );
        assertEquals(List.of(List.of("core", "api"), List.of("web")), bad.fixed(), "what is valid is kept");
        assertThrows(ChangesetException.class, bad::valid);
        assertEquals(
                3,
                Settings.parse("{\n\n  \"tagOnly\": tru\n}", modules).problems().get(0).line(),
                "a parse error has its line"
        );
        assertEquals(1, Settings.parse("[]", modules).problems().size());
        assertEquals(Settings.none(), Settings.read(Path.of("no-such-folder"), modules));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theSchemaHasTheKeysOfTheCodeAndTheReadmesExamplesAreValid() throws Exception {
        Map<String, Object> schema =
                (Map<String, Object>) Jsonc.parse(Files.readString(Path.of("jpm-changeset.schema.json")));
        assertEquals(
                new TreeSet<>(Settings.KEYS),
                new TreeSet<>(((Map<String, Object>) schema.get("properties")).keySet())
        );
        assertFalse((Boolean) schema.get("additionalProperties"));
        String readme = Files.readString(Path.of("README.md"));
        Matcher m = Pattern.compile("```jsonc\n(.*?)```", Pattern.DOTALL).matcher(readme);
        int examples = 0;
        while (m.find()) {
            assertEquals(
                    List.of(),
                    Settings.parse(m.group(1), List.of("core", "api", "web", "admin")).problems(),
                    m.group(1)
            );
            examples++;
        }
        assertTrue(examples >= 3, "the README shows tagOnly, the groups and $schema");
    }

    @Test
    void leavesBlankLinesOfAChangeEmpty(@TempDir Path root) throws Exception {
        Plan plan = Plan.of(
                workspace(root),
                List.of(Changeset.parse(
                        "a",
                        "---\ncore: minor\n---\n\nAdd a cache\n\n- For files\n  \n- For\n  folders\n"
                ))
        );
        assertEquals(
                "## 1.3.0\n\n### Minor Changes\n\n- Add a cache\n\n  - For files\n\n  - For\n    folders\n",
                Plan.entry(plan.releases().get("core"))
        );
    }

    @Test
    void plansReleases(@TempDir Path root) throws Exception {
        Workspace ws = workspace(root);
        assertEquals(root.resolve("project.jsonc"), ws.module("api").versionFile(), "api inherits the root's version");
        Plan plan = Plan.of(
                ws,
                List.of(
                        Changeset.parse("a", "---\ncore: minor\n---\n\nAdd a cache.\n"),
                        Changeset.parse("b", "---\ncore: patch\n---\n\nFix a leak.\n")
                )
        );
        assertEquals(
                List.of("core", "api", "app"),
                List.copyOf(plan.releases().keySet()),
                "api depends on core; app shares api's version, so it is released with it"
        );
        assertEquals("1.3.0", plan.releases().get("core").newVersion());
        assertEquals("1.0.1", plan.releases().get("api").newVersion());
        assertEquals("1.0.1", plan.releases().get("app").newVersion());
        assertEquals(List.of("core@1.3.0"), plan.releases().get("api").updated());
        assertEquals(
                List.of(),
                plan.releases().get("app").updated(),
                "api shares app's version, so it is always released with it"
        );
        assertEquals(
                "## 1.3.0\n\n### Minor Changes\n\n- Add a cache.\n\n### Patch Changes\n\n- Fix a leak.\n",
                Plan.entry(plan.releases().get("core"))
        );
        assertEquals(
                "## 1.0.1\n\n### Patch Changes\n\n- Updated dependencies: core@1.3.0\n",
                Plan.entry(plan.releases().get("api"))
        );
        ChangesetException e = assertThrows(
                ChangesetException.class,
                () -> Plan.of(ws, List.of(Changeset.parse("c", "---\nweb: patch\n---\n\nx\n")))
        );
        assertTrue(e.getMessage().contains("\"web\", which is not a module"), e.getMessage());
        Plan shared = Plan.of(ws, List.of(Changeset.parse("d", "---\napp: minor\n---\n\nNew page.\n")));
        assertEquals("1.1.0", shared.releases().get("api").newVersion(), "api shares app's version file");
    }

    @Test
    void writesChangelogsAndVersions() {
        String first = Plan.prepend(null, "core", "## 1.1.0\n\n### Minor Changes\n\n- One.\n");
        assertEquals("# core\n\n## 1.1.0\n\n### Minor Changes\n\n- One.\n", first);
        String second = Plan.prepend(first, "core", "## 1.2.0\n\n### Patch Changes\n\n- Two.\n");
        assertEquals(
                "# core\n\n## 1.2.0\n\n### Patch Changes\n\n- Two.\n\n## 1.1.0\n\n### Minor Changes\n\n- One.\n",
                second
        );
        String manifest =
                "{\n  // the docs site\n  \"name\": \"docs\",\n  \"version\": \"0.3.0\", // bumped by changesets\n  "
                        + "\"java\": \"21\"\n}\n";
        assertEquals(manifest.replace("\"0.3.0\"", "\"0.4.0\""), Manifests.withVersion(manifest, "0.4.0"));
        assertThrows(ChangesetException.class, () -> Manifests.withVersion("{ \"name\": \"x\" }", "1.0.0"));
    }

    @Test
    void parsesAddOptions() {
        Main.AddOptions o =
                Main.parseAdd(List.of("--module", "core", "--module", "api", "--minor", "-m", "Add a cache."));
        assertEquals(new Main.AddOptions(List.of("core", "api"), Bump.MINOR, "Add a cache.", false), o);
        assertThrows(ChangesetException.class, () -> Main.parseAdd(List.of("--minor", "--patch")));
        assertThrows(ChangesetException.class, () -> Main.parseAdd(List.of("--empty", "--module", "core")));
        assertThrows(ChangesetException.class, () -> Main.parseAdd(List.of("--loud")));
    }

    @Test
    void findsAVersionsChanges() {
        String changelog =
                "# core\n\n## 1.3.0\n\n### Minor changes\n\n- Add a cache.\n\n## 1.2.0\n\n### Patch changes\n\n- Fix "
                        + "it.\n";
        assertEquals("### Minor changes\n\n- Add a cache.", Plan.changesOf(changelog, "1.3.0"));
        assertEquals("### Patch changes\n\n- Fix it.", Plan.changesOf(changelog, "1.2.0"));
        assertNull(Plan.changesOf(changelog, "1.1.0"));
        assertNull(Plan.changesOf(null, "1.3.0"));
    }

    @Test
    void parsesPublishOptions() {
        Settings none = Settings.none();
        assertEquals(
                new Main.PublishOptions(false, List.of("--repository", "central")),
                Main.parsePublish(List.of("--repository", "central"), none)
        );
        assertThrows(
                ChangesetException.class,
                () -> Main.parsePublish(List.of("central"), none),
                "jpm publish takes options only"
        );
        assertEquals(new Main.PublishOptions(true, List.of()), Main.parsePublish(List.of("--tag-only"), none));
        assertEquals(
                new Main.PublishOptions(true, List.of()),
                Main.parsePublish(List.of(), Settings.parse("{ \"tagOnly\": true }", List.of()))
        );
        assertEquals(
                new Main.PublishOptions(false, List.of()),
                Main.parsePublish(List.of(), Settings.parse("{ \"tagOnly\": false }", List.of()))
        );
        assertThrows(
                ChangesetException.class,
                () -> Main.parsePublish(List.of("--tag-only", "--repository", "central"), none)
        );
        assertThrows(
                ChangesetException.class,
                () -> Main.parsePublish(List.of(), Settings.parse("{ \"tagOnly\": \"yes\" }", List.of()))
        );
    }

    @Test
    void groupsReleaseTogether(@TempDir Path root) throws Exception {
        Workspace ws = workspace(root);
        Changeset core = Changeset.parse("a", "---\ncore: minor\n---\n\nAdd a cache.\n");
        Plan fixed = Plan.of(ws, List.of(core), new Plan.Options(List.of(List.of("core", "docs")), List.of(), null));
        assertEquals("1.3.0", fixed.releases().get("core").newVersion());
        assertEquals(
                "1.3.0",
                fixed.releases().get("docs").newVersion(),
                "a fixed group shares the highest version, bumped"
        );
        Changeset both = Changeset.parse("b", "---\ncore: patch\ndocs: minor\n---\n\nx\n");
        Plan linked = Plan.of(ws, List.of(both), new Plan.Options(List.of(), List.of(List.of("core", "docs")), null));
        assertEquals("1.2.1", Bump.PATCH.apply("1.2.0"));
        assertEquals("1.2.1", linked.releases().get("core").newVersion(), "core 1.2.1 is higher than docs 0.4.0");
        assertEquals("1.2.1", linked.releases().get("docs").newVersion());
        Plan alone = Plan.of(ws, List.of(core), new Plan.Options(List.of(), List.of(List.of("core", "docs")), null));
        assertTrue(!alone.releases().containsKey("docs"), "a linked group does not release members without changes");
        assertThrows(
                ChangesetException.class,
                () -> Plan.of(ws, List.of(core), new Plan.Options(List.of(List.of("core", "web")), List.of(), null))
        );
    }

    @Test
    void prereleasesCountUpAndEndInAStableVersion(@TempDir Path root) throws Exception {
        Workspace ws = workspace(root);
        Changeset one = Changeset.parse("one", "---\ncore: minor\n---\n\nAdd a cache.\n");
        Changeset two = Changeset.parse("two", "---\ncore: patch\n---\n\nFix the cache.\n");
        Map<String, String> initial = Map.of("core", "1.2.0", "api", "1.0.0", "app", "1.0.0", "docs", "0.3.0");
        Pre first = new Pre(false, "beta", initial, List.of(), Map.of());
        Plan p1 = Plan.of(ws, List.of(one), new Plan.Options(List.of(), List.of(), first));
        assertEquals("1.3.0-beta.0", p1.releases().get("core").newVersion());
        assertEquals("1.0.1-beta.0", p1.releases().get("api").newVersion());
        Pre second = new Pre(false, "beta", initial, List.of("one"), Map.of("core", 1, "api", 1, "app", 1));
        Plan p2 = Plan.of(ws, List.of(one, two), new Plan.Options(List.of(), List.of(), second));
        assertEquals(
                "1.3.0-beta.1",
                p2.releases().get("core").newVersion(),
                "still bumped from 1.2.0, the version before prerelease mode"
        );
        assertEquals(
                "## 1.3.0-beta.1\n\n### Patch Changes\n\n- Fix the cache.\n",
                Plan.entry(p2.releases().get("core")),
                "only the changesets no prerelease had yet"
        );
        Pre exit = new Pre(true, "beta", initial, List.of("one", "two"), Map.of("core", 2));
        Plan stable = Plan.of(ws, List.of(one, two), new Plan.Options(List.of(), List.of(), exit));
        assertEquals("1.3.0", stable.releases().get("core").newVersion());
        assertTrue(
                Plan.entry(stable.releases().get("core")).contains("- Add a cache.")
                        && Plan.entry(stable.releases().get("core")).contains("- Fix the cache.")
        );
    }

    @Test
    void keepsThePrereleaseState(@TempDir Path root) {
        Pre p = new Pre(false, "rc", Map.of("core", "1.2.0"), List.of("one"), Map.of("core", 2));
        p.write(root);
        assertEquals(p, Pre.read(root));
        assertNull(Pre.read(root.resolve("elsewhere")));
    }

    private static Workspace releasable(Path root, Settings settings) throws Exception {
        Git git = new Git(root);
        Path api = Files.createDirectories(root.resolve("api"));
        Path lib = Files.createDirectories(root.resolve("lib"));
        Path plugin = Files.createDirectories(root.resolve("plugin"));
        Files.writeString(root.resolve("project.jsonc"), "{ \"name\": \"root\" }\n");
        Files.writeString(plugin.resolve("CHANGELOG.md"), "# plugin\n\n## 1.1.0\n\n### Minor Changes\n\n- A command\n");
        for (String[] a : List.of(
                new String[]{"init", "-q", "-b", "main"},
                new String[]{"config", "user.name", "t"},
                new String[]{"config", "user.email", "t@example.com"},
                new String[]{"config", "commit.gpgsign", "false"},
                new String[]{"config", "tag.gpgsign", "false"},
                new String[]{"add", "-A"},
                new String[]{"commit", "-qm", "init"},
                new String[]{"tag", "-a", "api@1.0.0", "-m", "api 1.0.0"}
        )) {
            assertEquals(0, git.run(a).exit());
        }
        return new Workspace(
                root,
                List.of(
                        new Workspace.Module("api", api, "1.0.0", root.resolve("project.jsonc"), List.of()),
                        new Workspace.Module("lib", lib, "2.0.0", root.resolve("project.jsonc"), List.of()),
                        new Workspace.Module("plugin", plugin, "1.1.0", root.resolve("project.jsonc"), List.of("api"))
                ),
                settings
        );
    }

    private record FakeJpm(
            List<List<String>> calls,
            List<Boolean> built,
            int help,
            Map<String, Integer> exits
    ) implements Main.Jpm {
        FakeJpm(int help, Map<String, Integer> exits) {
            this(new ArrayList<>(), new ArrayList<>(), help, exits);
        }

        @Override
        public int run(List<String> args, boolean quiet, boolean built) {
            calls.add(args);
            this.built.add(built);
            if (args.equals(List.of("publish", "--help"))) {
                assertTrue(quiet, "the probe's output is captured");
                return help;
            }
            assertFalse(quiet, "jpm publish shows its output");
            return exits.getOrDefault(args.get(args.size() - 1), 0);
        }
    }

    @Test
    void publishRunsJpmPublishForEveryUntaggedModuleThenTagsIt(@TempDir Path root) throws Exception {
        Workspace ws = releasable(root, Settings.none());
        Git git = new Git(root);
        FakeJpm jpm = new FakeJpm(0, Map.of());
        assertEquals(0, Main.publish(ws, root, List.of("--repository", "central"), jpm));
        assertEquals(
                List.of(
                        List.of("publish", "--help"),
                        List.of("publish", "--repository", "central", "--module", "lib"),
                        List.of("publish", "--repository", "central", "--module", "plugin")
                ),
                jpm.calls(),
                "every module without a tag, with or without a group; the alias decides what each needs"
        );
        assertTrue(git.tagExists("lib@2.0.0"));
        assertTrue(git.tagExists("plugin@1.1.0"));
        assertEquals(
                "plugin 1.1.0",
                git.run("tag", "-l", "plugin@1.1.0", "--format=%(contents:subject)").out().strip()
        );
        assertTrue(git.run("tag", "-l", "plugin@1.1.0", "--format=%(contents:body)").out().contains("- A command"));
        FakeJpm again = new FakeJpm(0, Map.of());
        assertEquals(0, Main.publish(ws, root, List.of(), again));
        assertEquals(List.of(), again.calls(), "tagged versions are left alone, and jpm is not asked");
    }

    @Test
    void aModuleThatNothingPublishesIsNotTagged(@TempDir Path root) throws Exception {
        Workspace ws = releasable(root, Settings.none());
        Git git = new Git(root);
        FakeJpm jpm = new FakeJpm(0, Map.of("lib", Main.NOTHING_TO_DO));
        assertEquals(0, Main.publish(ws, root, List.of(), jpm));
        assertEquals(
                List.of(
                        List.of("publish", "--help"),
                        List.of("publish", "--module", "lib"),
                        List.of("publish", "--module", "plugin")
                ),
                jpm.calls(),
                "the rest still publish"
        );
        assertEquals(List.of(false, false, true), jpm.built(), "only the first publish builds the workspace");
        assertFalse(git.tagExists("lib@2.0.0"));
        assertTrue(git.tagExists("plugin@1.1.0"));
    }

    @Test
    void aFailingPublishStopsAndTagsNothingForIt(@TempDir Path root) throws Exception {
        Workspace ws = releasable(root, Settings.none());
        Git git = new Git(root);
        FakeJpm jpm = new FakeJpm(0, Map.of("lib", 1));
        assertThrows(ChangesetException.class, () -> Main.publish(ws, root, List.of(), jpm));
        assertEquals(List.of(List.of("publish", "--help"), List.of("publish", "--module", "lib")), jpm.calls());
        assertFalse(git.tagExists("lib@2.0.0"));
        assertFalse(git.tagExists("plugin@1.1.0"));
    }

    @Test
    void publishOnlyTagsWhenAskedOrWhenNothingProvidesJpmPublish(@TempDir Path root) throws Exception {
        Workspace ws = releasable(root.resolve("flag"), Settings.none());
        FakeJpm jpm = new FakeJpm(0, Map.of());
        assertEquals(0, Main.publish(ws, root.resolve("flag"), List.of("--tag-only"), jpm));
        assertEquals(List.of(), jpm.calls());
        assertTrue(new Git(root.resolve("flag")).tagExists("lib@2.0.0"));

        Workspace setting = releasable(root.resolve("setting"), Settings.parse("{ \"tagOnly\": true }", List.of()));
        assertEquals(0, Main.publish(setting, root.resolve("setting"), List.of(), jpm));
        assertEquals(List.of(), jpm.calls());
        assertTrue(new Git(root.resolve("setting")).tagExists("plugin@1.1.0"));

        Workspace none = releasable(root.resolve("none"), Settings.none());
        FakeJpm missing = new FakeJpm(Main.NOT_PROVIDED, Map.of());
        assertEquals(0, Main.publish(none, root.resolve("none"), List.of(), missing));
        assertEquals(List.of(List.of("publish", "--help")), missing.calls(), "asked once, then only tagged");
        assertTrue(new Git(root.resolve("none")).tagExists("lib@2.0.0"));
        assertTrue(new Git(root.resolve("none")).tagExists("plugin@1.1.0"));
    }

    @Test
    void publishNamesTheModuleInAProjectWithOne(@TempDir Path root) throws Exception {
        Workspace ws = releasable(root, Settings.none());
        Workspace one = new Workspace(root, List.of(ws.module("lib")), Settings.none());
        FakeJpm jpm = new FakeJpm(0, Map.of());
        assertEquals(0, Main.publish(one, root, List.of(), jpm));
        assertEquals(List.of("publish", "--module", "lib"), jpm.calls().get(1));
        assertTrue(new Git(root).tagExists("2.0.0"), "a project with one module tags the bare version");
    }

    private static void commit(Git git) {
        assertEquals(0, git.run("add", "-A").exit());
        assertEquals(
                0,
                git.run(
                        "-c",
                        "user.name=t",
                        "-c",
                        "user.email=t@example.com",
                        "-c",
                        "commit.gpgsign=false",
                        "commit",
                        "-qm",
                        "c"
                )
                        .exit()
        );
    }

    private static Git versioned(Path root, String changeset) throws Exception {
        workspace(root);
        Git git = new Git(root);
        assertEquals(0, git.run("init", "-q", "-b", "main").exit());
        Files.createDirectories(root.resolve(".changeset"));
        Files.writeString(root.resolve(".changeset/README.md"), "About changesets.\n");
        if (changeset != null) Files.writeString(root.resolve(".changeset/one.md"), changeset);
        commit(git);
        assertEquals(0, git.run("switch", "-q", "-c", "branch").exit());
        return git;
    }

    private static void setVersion(Path manifest, String version) throws Exception {
        Files.writeString(manifest, Manifests.withVersion(Files.readString(manifest), version));
    }

    private static Map<String, Map<String, Object>> versionChanges(Git git, Path root) {
        Workspace ws = Workspace.of(Results.project(project(root)));
        return Main.versionChanges(git, "main", ws, Changeset.readAll(root), Pre.read(root));
    }

    @Test
    void aVersionChangedByHandIsAProblem(@TempDir Path root) throws Exception {
        Git git = versioned(root, null);
        assertEquals(Map.of(), versionChanges(git, root));
        setVersion(root.resolve("docs/project.jsonc"), "0.4.0");
        Map<String, Object> p = versionChanges(git, root).get("docs");
        assertEquals(
                "the version of docs changed from 0.3.0 to 0.4.0 since main, but not by applying the changesets there",
                p.get("message")
        );
        assertEquals(Path.of("docs/project.jsonc").toString(), p.get("file"));
        assertEquals(4, p.get("line"));
        commit(git);
        assertEquals(p, versionChanges(git, root).get("docs"), "committed or not");
    }

    @Test
    void aSharedVersionChangedByHandIsOneProblem(@TempDir Path root) throws Exception {
        Git git = versioned(root, null);
        setVersion(root.resolve("project.jsonc"), "1.1.0");
        Map<String, Map<String, Object>> changes = versionChanges(git, root);
        assertEquals(List.of("api", "app"), List.copyOf(changes.keySet()));
        assertEquals("project.jsonc", changes.get("api").get("file"));
        assertNull(changes.get("app"));
    }

    @Test
    void applyingTheBasesChangesetsIsARelease(@TempDir Path root) throws Exception {
        Git git = versioned(root, "---\n\"core\": minor\n---\n\nA cache.\n");
        setVersion(root.resolve("core/project.jsonc"), "1.3.0");
        setVersion(root.resolve("project.jsonc"), "1.0.1");
        assertNotNull(
                versionChanges(git, root).get("core"),
                "the changeset is still pending, so it would be applied twice"
        );
        Files.delete(root.resolve(".changeset/one.md"));
        Map<String, Map<String, Object>> changes = versionChanges(git, root);
        assertEquals(
                List.of("core", "api", "app"),
                List.copyOf(changes.keySet()),
                "with the modules that depend on it"
        );
        assertTrue(changes.values().stream().allMatch(Objects::isNull));
        setVersion(root.resolve("core/project.jsonc"), "1.4.0");
        assertNotNull(versionChanges(git, root).get("core"), "not the version the changeset gives");
    }

    @Test
    void aReleaseStaysOneWhenTheBaseGetsMoreChangesets(@TempDir Path root) throws Exception {
        Git git = versioned(root, "---\n\"docs\": patch\n---\n\nA typo.\n");
        Files.writeString(root.resolve(".changeset/two.md"), "---\n\"docs\": minor\n---\n\nA page.\n");
        commit(git);
        assertEquals(0, git.run("branch", "-f", "main", "HEAD").exit());
        Files.delete(root.resolve(".changeset/one.md"));
        setVersion(root.resolve("docs/project.jsonc"), "0.3.1");
        assertNull(versionChanges(git, root).get("docs"));
    }

    @Test
    void aChangesetAddedAndAppliedOnTheBranchIsNotARelease(@TempDir Path root) throws Exception {
        Git git = versioned(root, null);
        Files.writeString(root.resolve(".changeset/one.md"), "---\n\"docs\": minor\n---\n\nA page.\n");
        commit(git);
        Files.delete(root.resolve(".changeset/one.md"));
        setVersion(root.resolve("docs/project.jsonc"), "0.4.0");
        assertNotNull(versionChanges(git, root).get("docs"));
    }

    @Test
    void prereleasesAreReleases(@TempDir Path root) throws Exception {
        Git git = versioned(root, "---\n\"docs\": minor\n---\n\nA page.\n");
        new Pre(false, "beta", Map.of("docs", "0.3.0"), List.of(), Map.of()).write(root);
        commit(git);
        assertEquals(0, git.run("branch", "-f", "main", "HEAD").exit());
        setVersion(root.resolve("docs/project.jsonc"), "0.4.0-beta.0");
        assertNotNull(versionChanges(git, root).get("docs"), "the prerelease state does not have the changeset");
        new Pre(false, "beta", Map.of("docs", "0.3.0"), List.of("one"), Map.of("docs", 1)).write(root);
        assertNull(versionChanges(git, root).get("docs"));
        commit(git);
        new Pre(true, "beta", Map.of("docs", "0.3.0"), List.of("one"), Map.of("docs", 1)).write(root);
        commit(git);
        assertEquals(0, git.run("branch", "-f", "main", "HEAD").exit());
        Files.delete(root.resolve(".changeset/one.md"));
        Files.delete(root.resolve(".changeset/pre.json"));
        setVersion(root.resolve("docs/project.jsonc"), "0.4.0");
        Map<String, Map<String, Object>> changes = versionChanges(git, root);
        assertTrue(changes.containsKey("docs"));
        assertNull(changes.get("docs"), "leaving prerelease mode releases the stable version");
    }

    @Test
    void readsVersions() {
        assertEquals("1.0.1", Manifests.version("{ \"version\": \"1.0.1\" }"));
        assertNull(Manifests.version("{ \"name\": \"core\" }"));
    }
}
