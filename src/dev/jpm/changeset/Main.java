package dev.jpm.changeset;

import dev.jpm.api.client.JpmClient;
import dev.jpm.api.client.JpmError;
import dev.jpm.api.client.LoadOptions;
import dev.jpm.api.json.Jsonc;

import java.io.Console;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * {@code jpm changeset}: jpm runs this class with the subcommand first (the {@code "run"} of each command in
 * project.jsonc) and {@code JPM_EXE} and {@code JPM_PROJECT_DIR} set, and it reads the project from that jpm over its
 * protocol.
 */
public final class Main {
    /**
     * The version in project.jsonc, from the {@code BuildConfig} class jpm generates ({@code "defineClass"}).
     */
    static final String VERSION = BuildConfig.VERSION;

    static final String HELP = """
            jpm changeset - versions and changelogs from changeset files

            Usage:
              jpm changeset [add]     Add a changeset: the modules that changed, how much, and a summary
                --module <name>       A module that changed (repeatable); asked for when left out
                --major | --minor | --patch
                --message <text>      The summary for the changelog
                --empty               A changeset that releases nothing
              jpm changeset status    List the pending changesets and the versions they give
                --since <ref>         The branch to compare with (default: origin/main, else main)
                --check               Fail when a module changed since then has no changeset, when a
                                      version changed other than by jpm changeset version, or when
                                      jpm-changeset.jsonc is not valid
              jpm changeset version   Apply the changesets: bump versions, write CHANGELOG.md, delete them
              jpm changeset publish   Release every module whose version has no tag yet: jpm publish --module <name>
                                      (maven-publish, mc-publish, ...), then a tag; a module nothing publishes gets
                                      no tag; only tags when nothing provides jpm publish
                --tag-only            Only tag, without jpm publish (for projects released as Git tags)
                --repository <name>, --no-wait
                                      Passed on to jpm publish
              jpm changeset pre enter <tag>
                                      Prerelease mode: version releases 1.3.0-<tag>.0, .1, ... and keeps the changesets
              jpm changeset pre exit  The next version releases the stable versions and ends prerelease mode

            Settings, in jpm-changeset.jsonc next to the root project.jsonc (schema: jpm-changeset.schema.json): {
              "fixed": [["core", "api"]],    always released together, at one version
              "linked": [["web", "admin"]],  those that are released share the highest new version
              "tagOnly": true                publish only tags, as --tag-only does }
            """;

    private Main() {
    }

    static void step(String verb, String msg) {
        System.err.println(String.format("%12s", verb) + " " + msg);
    }

    static void info(String msg) {
        System.err.println(msg);
    }

    public static void main(String[] argv) {
        List<String> args = new ArrayList<>(List.of(argv));
        String cmd = args.isEmpty() || args.get(0).startsWith("-") ? "add" : args.remove(0);
        if (args.contains("--help") || args.contains("-h") || cmd.equals("help")) {
            System.out.print(HELP);
            return;
        }
        if (args.contains("--version")) {
            System.out.println("jpm-changeset " + VERSION);
            return;
        }
        Path root = Path.of(env("JPM_PROJECT_DIR", ".")).toAbsolutePath().normalize();
        try {
            int code = switch (cmd) {
                case "add" -> add(root, args);
                case "status" -> status(root, args);
                case "version" -> version(root, args);
                case "publish" -> publish(root, args);
                case "pre" -> pre(root, args);
                default -> throw new ChangesetException("unknown command \"" + cmd + "\"; see jpm changeset --help");
            };
            System.exit(code);
        } catch (ChangesetException e) {
            System.err.println("error: " + e.getMessage());
            System.exit(1);
        }
    }

    /**
     * The project's workspace; an error when its {@value Settings#FILE} is not valid.
     */
    static Workspace load(Path root) {
        Workspace ws = loadUnchecked(root);
        ws.settings().valid();
        return ws;
    }

    /**
     * The project's workspace, with the problems of its {@value Settings#FILE} for the check to report.
     */
    static Workspace loadUnchecked(Path root) {
        try (JpmClient jpm =
                JpmClient.start(List.of(env("JPM_EXE", "jpm"), "api"), root, Map.of(), "jpm-changeset", VERSION)) {
            return Workspace.of(jpm.load(root, LoadOptions.defaults()));
        } catch (JpmError e) {
            throw new ChangesetException("jpm could not load the project: " + e.getMessage());
        }
    }

    record AddOptions(List<String> modules, Bump bump, String message, boolean empty) {
    }

    static AddOptions parseAdd(List<String> args) {
        List<String> modules = new ArrayList<>();
        Bump bump = null;
        String message = null;
        boolean empty = false;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            switch (a) {
                case "--module" -> modules.add(value(args, ++i, a));
                case "--major", "--minor", "--patch" -> {
                    Bump b = Bump.parse(a.substring(2));
                    if (bump != null && bump != b)
                        throw new ChangesetException("choose one of --major, --minor and --patch");
                    bump = b;
                }
                case "--message", "-m" -> message = value(args, ++i, a);
                case "--empty" -> empty = true;
                default -> throw new ChangesetException("unknown option " + a + "; see jpm changeset --help");
            }
        }
        if (empty && (!modules.isEmpty() || bump != null))
            throw new ChangesetException("an --empty changeset names no modules and no bump");
        return new AddOptions(modules, bump, message, empty);
    }

    private static String value(List<String> args, int i, String option) {
        if (i >= args.size()) throw new ChangesetException(option + " needs a value");
        return args.get(i);
    }

    static int add(Path root, List<String> args) {
        AddOptions o = parseAdd(args);
        Workspace ws = load(root);
        Console console = System.console();
        Map<String, Bump> releases = new LinkedHashMap<>();
        if (!o.empty()) {
            List<String> modules = new ArrayList<>(o.modules());
            if (modules.isEmpty() && ws.modules().size() == 1) modules.add(ws.modules().get(0).name());
            if (modules.isEmpty()) {
                if (console == null)
                    throw new ChangesetException("name the modules that changed with --module (" + names(ws) + ")");
                String line = console.readLine("Which modules changed? (%s, separated by spaces): ", names(ws));
                if (line != null)
                    for (String n : line.trim().split("[\\s,]+"))
                        if (!n.isBlank()) modules.add(n);
                if (modules.isEmpty()) throw new ChangesetException("no module named");
            }
            for (String m : modules) {
                if (ws.module(m) == null)
                    throw new ChangesetException("\"" + m + "\" is not a module of this project (" + names(ws) + ")");
            }
            Bump bump = o.bump();
            if (bump == null) {
                if (console == null) throw new ChangesetException("say how much with --major, --minor or --patch");
                String line = console.readLine("Major (breaking), minor (feature) or patch (fix)? [patch]: ");
                bump = line == null || line.isBlank() ? Bump.PATCH : Bump.parse(line);
            }
            for (String m : modules) releases.put(m, bump);
        }
        String message = o.message();
        if (message == null) {
            if (console == null) throw new ChangesetException("give a summary with --message");
            message = console.readLine("Summary: ");
            if (message == null || message.isBlank()) throw new ChangesetException("a changeset needs a summary");
        }
        Path dir = root.resolve(Changeset.DIR);
        String id = Changeset.newId(dir, new Random());
        Changeset c = new Changeset(id, releases, message);
        write(dir.resolve(id + ".md"), c.format());
        step(
                "Added",
                Changeset.DIR + "/" + id + ".md"
                        + (releases.isEmpty()
                                ? " (releases nothing)"
                                : " ("
                                        + String.join(
                                                ", ",
                                                releases.entrySet().stream()
                                                        .map(e -> e.getKey() + " " + e.getValue())
                                                        .toList()
                                        ) + ")")
        );
        return 0;
    }

    static Plan.Options options(Workspace ws, Pre pre) {
        return new Plan.Options(ws.settings().fixed(), ws.settings().linked(), pre);
    }

    static int pre(Path root, List<String> args) {
        if (args.isEmpty())
            throw new ChangesetException("use `jpm changeset pre enter <tag>` or `jpm changeset pre exit`");
        Pre pre = Pre.read(root);
        switch (args.get(0)) {
            case "enter" -> {
                if (args.size() != 2 || !args.get(1).matches("[0-9A-Za-z-]+"))
                    throw new ChangesetException("give the prerelease tag: `jpm changeset pre enter beta`");
                if (pre != null && !pre.exiting())
                    throw new ChangesetException(
                            "already in prerelease mode (" + pre.tag() + "); `jpm changeset pre exit` first"
                    );
                Workspace ws = load(root);
                Map<String, String> initial = new LinkedHashMap<>();
                for (Workspace.Module m : ws.modules()) initial.put(m.name(), m.version());
                new Pre(
                        false,
                        args.get(1),
                        initial,
                        pre == null ? new ArrayList<>() : new ArrayList<>(pre.released()),
                        new LinkedHashMap<>()
                )
                        .write(root);
                step(
                        "Entered",
                        "prerelease mode: `jpm changeset version` releases versions like 1.3.0-" + args.get(1) + ".0"
                );
            }
            case "exit" -> {
                if (args.size() != 1) throw new ChangesetException("`jpm changeset pre exit` takes nothing more");
                if (pre == null || pre.exiting()) throw new ChangesetException("not in prerelease mode");
                new Pre(true, pre.tag(), pre.initialVersions(), pre.released(), pre.counters()).write(root);
                step("Exiting", "prerelease mode: the next `jpm changeset version` releases the stable versions");
            }
            default -> throw new ChangesetException("unknown pre command \"" + args.get(0) + "\"; use enter or exit");
        }
        return 0;
    }

    static int status(Path root, List<String> args) {
        String since = null;
        boolean check = false;
        for (int i = 0; i < args.size(); i++) {
            switch (args.get(i)) {
                case "--since" -> since = value(args, ++i, "--since");
                case "--check" -> check = true;
                default -> throw new ChangesetException("unknown option " + args.get(i) + "; see jpm changeset --help");
            }
        }
        Workspace ws = check ? loadUnchecked(root) : load(root);
        List<Changeset> changesets = Changeset.readAll(root);
        Pre pre = Pre.read(root);
        boolean valid = ws.settings().problems().isEmpty();
        Plan plan = valid ? Plan.of(ws, changesets, options(ws, pre)) : null;
        if (pre != null)
            info(
                    pre.exiting()
                            ? "Leaving prerelease mode (" + pre.tag() + "): the next version is stable."
                            : "Prerelease mode: " + pre.tag()
            );
        if (changesets.isEmpty()) info("No changesets.");
        for (Changeset c : changesets) {
            info(Changeset.DIR + "/" + c.id() + ".md  "
                    + (c.releases().isEmpty()
                            ? "(empty)"
                            : String.join(
                                    ", ",
                                    c.releases().entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList()
                            )));
        }
        for (Plan.Release r : valid ? plan.releases().values() : List.<Plan.Release>of()) {
            step(
                    "Releases",
                    r.module().name() + " " + r.module().version() + " -> " + r.newVersion() + " (" + r.bump() + ")"
            );
        }
        if (!check) return 0;
        Git git = new Git(root);
        String base = since != null ? since : git.firstRef(List.of("origin/main", "main", "origin/master", "master"));
        if (base == null) throw new ChangesetException("no branch to compare with: pass --since <ref>");
        Set<String> covered = new LinkedHashSet<>();
        boolean anyEmpty = false;
        for (Changeset c : changesets) {
            covered.addAll(c.releases().keySet());
            anyEmpty |= c.releases().isEmpty();
        }
        Set<String> changed = new LinkedHashSet<>();
        for (Path f : git.changedSince(base)) {
            if (f.startsWith(root.resolve(Changeset.DIR)) || f.getFileName().toString().equals("CHANGELOG.md"))
                continue;
            Workspace.Module m = ws.moduleOf(f);
            if (m != null) changed.add(m.name());
        }
        String report = System.getenv("JPM_CHECK_PROBLEMS");
        boolean forJpm = report != null && !report.isBlank();
        List<Map<String, Object>> problems = new ArrayList<>();
        for (Settings.Problem s : ws.settings().problems()) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("severity", "error");
            p.put("message", s.message());
            p.put("file", Settings.FILE);
            if (s.line() != null) p.put("line", s.line());
            if (s.hint() != null) p.put("hint", s.hint());
            problems.add(p);
            if (!forJpm) System.err.println("error: " + s);
        }
        Map<String, Map<String, Object>> versions = valid ? versionChanges(git, base, ws, changesets, pre) : Map.of();
        for (Map<String, Object> p : versions.values()) {
            if (p == null) continue;
            problems.add(p);
            if (!forJpm) System.err.println("error: " + p.get("message") + "\n  hint: " + p.get("hint"));
        }
        if (!anyEmpty) {
            for (String m : changed) {
                if (covered.contains(m) || versions.containsKey(m)) continue;
                Workspace.Module mod = ws.module(m);
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("severity", "error");
                p.put("message", m + " changed since " + base + ", but no changeset releases it");
                p.put("file", root.relativize(mod.dir().resolve("project.jsonc")).toString());
                p.put(
                        "hint",
                        "add one with `jpm changeset add --module " + m
                                + "`, or `jpm changeset add --empty` when it needs no release"
                );
                problems.add(p);
                if (!forJpm) System.err.println("error: " + p.get("message") + "\n  hint: " + p.get("hint"));
            }
        }
        if (forJpm) write(Path.of(report), Jsonc.write(problems) + "\n");
        if (problems.isEmpty())
            step(
                    "Checked",
                    (changed.isEmpty() ? "nothing changed since " + base : "every changed module has a changeset")
                            + "; " + Settings.FILE + " is valid"
            );
        return problems.isEmpty() ? 0 : 1;
    }

    /**
     * The project where this branch left {@code base}.
     */
    static Base base(Git git, String base, Workspace ws) {
        Map<String, String> versions = new LinkedHashMap<>();
        String rootManifest = git.fileAtBase(base, ws.root().resolve("project.jsonc"));
        for (Workspace.Module m : ws.modules()) {
            String own = git.fileAtBase(base, m.dir().resolve("project.jsonc"));
            if (own == null) continue;
            String v = Manifests.version(own);
            if (v == null && rootManifest != null) v = Manifests.version(rootManifest);
            if (v != null) versions.put(m.name(), v);
        }
        Path dir = ws.root().resolve(Changeset.DIR);
        List<Changeset> changesets = new ArrayList<>();
        Pre pre = null;
        for (String name : git.filesAtBase(base, Changeset.DIR)) {
            if (name.equals(Pre.FILE)) pre = Pre.parse(git.fileAtBase(base, dir.resolve(name)));
            else if (Changeset.isChangeset(name))
                changesets.add(
                        Changeset.parse(name.substring(0, name.length() - 3), git.fileAtBase(base, dir.resolve(name)))
                );
        }
        return new Base(versions, changesets, pre);
    }

    /**
     * The modules whose version is not the one it was at {@code base}, each with its problem, or with null when the
     * version is what applying the base's changesets gives, as in changeset-action's version pull request. Modules that
     * share a version have one problem, at the first of them.
     */
    static Map<String, Map<String, Object>> versionChanges(
            Git git,
            String base,
            Workspace ws,
            List<Changeset> changesets,
            Pre pre
    ) {
        Base before = base(git, base, ws);
        Map<String, String> now = new LinkedHashMap<>();
        for (Workspace.Module m : ws.modules()) {
            String was = before.versions().get(m.name());
            String is = Manifests.version(read(m.versionFile()));
            if (was != null && is != null && !was.equals(is)) now.put(m.name(), is);
        }
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (now.isEmpty()) return out;
        Map<String, String> released = before.released(ws, changesets, pre);
        Set<Path> reported = new LinkedHashSet<>();
        now.forEach((name, version) -> {
            Path file = ws.module(name).versionFile();
            if (version.equals(released.get(name)) || !reported.add(file)) {
                out.put(name, null);
                return;
            }
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("severity", "error");
            p.put(
                    "message",
                    "the version of " + name + " changed from " + before.versions().get(name) + " to " + version
                            + " since " + base + ", but not by applying the changesets there"
            );
            p.put("file", ws.root().relativize(file).toString());
            p.put("line", Manifests.versionLine(read(file)));
            p.put(
                    "hint",
                    "set it back to " + before.versions().get(name)
                            + " and add a changeset with `jpm changeset add --module " + name
                            + "`; `jpm changeset version` changes versions, in a pull request of its own"
            );
            out.put(name, p);
        });
        return out;
    }

    static int version(Path root, List<String> args) {
        if (!args.isEmpty())
            throw new ChangesetException("unknown option " + args.get(0) + "; see jpm changeset --help");
        Workspace ws = load(root);
        List<Changeset> changesets = Changeset.readAll(root);
        Pre pre = Pre.read(root);
        boolean prerelease = pre != null && !pre.exiting();
        List<Changeset> fresh =
                prerelease ? changesets.stream().filter(c -> !pre.released().contains(c.id())).toList() : changesets;
        if (fresh.isEmpty() && !(pre != null && pre.exiting() && !changesets.isEmpty())) {
            info("No changesets to apply.");
            return 0;
        }
        Plan plan = Plan.of(ws, changesets, options(ws, pre));
        Set<Path> bumped = new LinkedHashSet<>();
        for (Plan.Release r : plan.releases().values()) {
            if (bumped.add(r.module().versionFile()))
                write(r.module().versionFile(), Manifests.withVersion(read(r.module().versionFile()), r.newVersion()));
            Path changelog = r.module().dir().resolve("CHANGELOG.md");
            write(
                    changelog,
                    Plan.prepend(Files.exists(changelog) ? read(changelog) : null, r.module().name(), Plan.entry(r))
            );
            step("Bumped", r.module().name() + " " + r.module().version() + " -> " + r.newVersion());
        }
        if (prerelease) {
            List<String> released = new ArrayList<>(pre.released());
            for (Changeset c : fresh) released.add(c.id());
            Map<String, Integer> counters = new LinkedHashMap<>(pre.counters());
            for (String m : plan.releases().keySet()) counters.merge(m, 1, Integer::sum);
            new Pre(false, pre.tag(), pre.initialVersions(), released, counters).write(root);
        } else {
            for (Changeset c : changesets) {
                try {
                    Files.delete(root.resolve(Changeset.DIR).resolve(c.id() + ".md"));
                } catch (IOException e) {
                    throw new ChangesetException("could not delete " + c.id() + ".md: " + e.getMessage());
                }
            }
            if (pre != null) {
                try {
                    Files.delete(root.resolve(Changeset.DIR).resolve(Pre.FILE));
                } catch (IOException e) {
                    throw new ChangesetException("could not delete " + Pre.FILE + ": " + e.getMessage());
                }
                step("Left", "prerelease mode");
            }
        }
        step(
                "Applied",
                fresh.size() + (fresh.size() == 1 ? " changeset" : " changesets")
                        + (prerelease ? " as a prerelease (kept for the stable release)" : "")
                        + "; review the changes and commit them, then run `jpm changeset publish`"
        );
        return 0;
    }

    /**
     * How {@code publish} releases.
     *
     * @param tagOnly     tag without running jpm publish: the tag is the release, as for jpm extensions
     * @param publishArgs the options passed on to jpm publish
     */
    record PublishOptions(boolean tagOnly, List<String> publishArgs) {
    }

    static PublishOptions parsePublish(List<String> args, Settings settings) {
        List<String> rest = new ArrayList<>(args);
        boolean tagOnly = rest.remove("--tag-only") | settings.valid().tagOnly();
        if (tagOnly && !rest.isEmpty())
            throw new ChangesetException("--tag-only runs no jpm publish, so it takes no jpm publish options ("
                    + String.join(" ", rest) + ")");
        if (!rest.isEmpty() && !rest.get(0).startsWith("-"))
            throw new ChangesetException("jpm publish takes options only, such as --repository " + rest.get(0));
        return new PublishOptions(tagOnly, List.copyOf(rest));
    }

    /**
     * Runs jpm for {@code publish}: the exit code of {@code jpm <args>}.
     */
    interface Jpm {
        /**
         * Runs jpm with these arguments.
         *
         * @param quiet capture the output instead of showing it
         * @param built an earlier call ran what the command requires, such as {@code jpm build}, so jpm need not
         */
        int run(List<String> args, boolean quiet, boolean built);
    }

    /**
     * The exit code {@code jpm <command> --help} gives when nothing provides the command.
     */
    static final int NOT_PROVIDED = 127;

    /**
     * The exit code jpm gives when nothing on an alias had anything to do for the call.
     */
    static final int NOTHING_TO_DO = 3;

    /**
     * Tells jpm (0.40.0 or newer; older ones ignore it) not to run what an extension's command requires.
     */
    private static final String SKIP_REQUIRES = "JPM_SKIP_REQUIRES";

    static int publish(Path root, List<String> args) {
        String exe = env("JPM_EXE", "jpm");
        return publish(load(root), root, args, (jpmArgs, quiet, built) -> {
            List<String> cmd = new ArrayList<>(List.of(exe));
            cmd.addAll(jpmArgs);
            ProcessBuilder pb = new ProcessBuilder(cmd).directory(root.toFile());
            if (quiet) pb.redirectErrorStream(true);
            else pb.inheritIO();
            if (built) pb.environment().put(SKIP_REQUIRES, "1");
            try {
                Process p = pb.start();
                if (quiet) {
                    p.getOutputStream().close();
                    p.getInputStream().readAllBytes();
                }
                return p.waitFor();
            } catch (IOException e) {
                throw new ChangesetException("could not run " + exe + ": " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ChangesetException("interrupted");
            }
        });
    }

    /**
     * Releases every module whose version has no tag yet: {@code jpm publish --module <name>} (the extensions on the
     * {@code publish} alias decide what a module needs), then a tag. A module that nothing on the alias publishes
     * (jpm exits {@value #NOTHING_TO_DO}) gets no tag. Only the first call builds, since it builds the whole workspace. Only tags with {@code --tag-only}, or when nothing provides
     * {@code jpm publish}.
     */
    static int publish(Workspace ws, Path root, List<String> args, Jpm jpm) {
        PublishOptions o = parsePublish(args, ws.settings());
        Git git = new Git(root);
        boolean tagOnly = o.tagOnly();
        boolean probed = false;
        boolean built = false;
        int published = 0;
        int skipped = 0;
        for (Workspace.Module m : ws.modules()) {
            String tag = ws.modules().size() == 1 ? m.version() : m.name() + "@" + m.version();
            if (git.tagExists(tag)) continue;
            String message = tagMessage(m);
            if (!tagOnly && !probed) {
                probed = true;
                if (jpm.run(List.of("publish", "--help"), true, false) == NOT_PROVIDED) {
                    info("nothing provides `jpm publish`; only tagging");
                    tagOnly = true;
                }
            }
            if (!tagOnly) {
                List<String> cmd = new ArrayList<>(List.of("publish"));
                cmd.addAll(o.publishArgs());
                cmd.addAll(List.of("--module", m.name()));
                step("Publishing", m.name() + " " + m.version());
                int exit = jpm.run(cmd, false, built);
                built = true;
                if (exit == NOTHING_TO_DO) {
                    info("nothing on `jpm publish` publishes " + m.name() + "; not tagged");
                    skipped++;
                    continue;
                }
                if (exit != 0)
                    throw new ChangesetException(
                            "jpm publish failed for " + m.name() + " (exit " + exit + "); nothing was tagged for it"
                    );
            }
            git.tag(tag, message);
            step("Tagged", tag);
            published++;
        }
        if (published == 0 && skipped == 0) info("Every module's version is tagged already; nothing to publish.");
        else if (published == 0) info("Nothing to publish.");
        else info("Push the tags with `git push --follow-tags`.");
        return 0;
    }

    /**
     * The message of a module's release tag: {@code <name> <version>}, then its changelog entry, for release notes.
     */
    static String tagMessage(Workspace.Module m) {
        String subject = m.name() + " " + m.version();
        Path file = m.dir().resolve("CHANGELOG.md");
        try {
            String changes = Files.exists(file) ? Plan.changesOf(Files.readString(file), m.version()) : null;
            return changes == null ? subject : subject + "\n\n" + changes + "\n";
        } catch (IOException e) {
            throw new ChangesetException("could not read " + file + ": " + e.getMessage());
        }
    }

    private static String names(Workspace ws) {
        return String.join(", ", ws.modules().stream().map(Workspace.Module::name).toList());
    }

    private static String read(Path f) {
        try {
            return Files.readString(f);
        } catch (IOException e) {
            throw new ChangesetException("could not read " + f + ": " + e.getMessage());
        }
    }

    private static void write(Path f, String text) {
        try {
            Files.createDirectories(f.toAbsolutePath().getParent());
            Files.writeString(f, text);
        } catch (IOException e) {
            throw new ChangesetException("could not write " + f + ": " + e.getMessage());
        }
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }
}
