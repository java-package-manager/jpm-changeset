package dev.jpm.changeset;

import dev.jpm.api.json.Jsonc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The settings in {@value #FILE}, next to the root project.jsonc, checked in full: every key known, every value of the
 * right type, every group naming modules of the workspace, and no module in more than one group. Whatever is wrong is
 * in {@link #problems()}, with its line; the other fields then hold what was valid.
 *
 * @param fixed    groups of modules that always release together, at one version
 * @param linked   groups whose released members share the highest new version among them
 * @param tagOnly  {@code publish} only tags, as {@code --tag-only} does
 * @param problems what is wrong with the file, in the order of the file
 */
public record Settings(List<List<String>> fixed, List<List<String>> linked, boolean tagOnly, List<Problem> problems) {
    /**
     * The settings file, in the project's root folder.
     */
    public static final String FILE = "jpm-changeset.jsonc";

    /**
     * The keys the file may have; {@code jpm-changeset.schema.json} lists the same ones.
     */
    public static final List<String> KEYS = List.of("$schema", "fixed", "linked", "tagOnly");

    /**
     * Something wrong with the file.
     *
     * @param message what is wrong
     * @param line    the 1-based line, or null when it is about the whole file
     * @param hint    how to fix it, or null
     */
    public record Problem(String message, Integer line, String hint) {
        /**
         * The problem as one line, such as {@code jpm-changeset.jsonc:3: ...}.
         */
        @Override
        public String toString() {
            return FILE + (line == null ? "" : ":" + line) + ": " + message + (hint == null ? "" : " (" + hint + ")");
        }
    }

    /**
     * No settings: what a project without {@value #FILE} has.
     */
    public static Settings none() {
        return new Settings(List.of(), List.of(), false, List.of());
    }

    /**
     * The settings in {@code root}'s {@value #FILE}, checked against these modules; {@link #none()} when there is no
     * such file.
     */
    public static Settings read(Path root, Collection<String> modules) {
        Path file = root.resolve(FILE);
        if (!Files.isRegularFile(file)) return none();
        try {
            return parse(Files.readString(file), modules);
        } catch (IOException e) {
            return new Settings(
                    List.of(),
                    List.of(),
                    false,
                    List.of(new Problem("cannot be read: " + e.getMessage(), null, null))
            );
        }
    }

    /**
     * The settings in this text, checked against these modules.
     */
    public static Settings parse(String src, Collection<String> modules) {
        List<Problem> problems = new ArrayList<>();
        Jsonc.Node root;
        try {
            root = Jsonc.parseNode(src);
        } catch (Jsonc.ParseException e) {
            problems.add(new Problem(e.getMessage(), e.line, null));
            return new Settings(List.of(), List.of(), false, problems);
        }
        if (!root.isObject()) {
            problems.add(
                    new Problem("must be an object, such as { \"tagOnly\": true }", Jsonc.lineOf(src, root.start), null)
            );
            return new Settings(List.of(), List.of(), false, problems);
        }
        List<List<String>> fixed = List.of();
        List<List<String>> linked = List.of();
        boolean tagOnly = false;
        Map<String, String> groupOf = new LinkedHashMap<>();
        for (Jsonc.Member m : root.members.values()) {
            int line = Jsonc.lineOf(src, m.keyStart);
            switch (m.key) {
                case "$schema" -> {
                    if (!m.value.isString())
                        problems.add(new Problem(
                                "\"$schema\" must be a string",
                                line,
                                "the URL or path of jpm-changeset.schema.json"
                        ));
                }
                case "fixed", "linked" -> {
                    List<List<String>> groups = groups(src, m, modules, groupOf, problems);
                    if (m.key.equals("fixed")) fixed = groups;
                    else linked = groups;
                }
                case "tagOnly" -> {
                    if (m.value.value instanceof Boolean b) tagOnly = b;
                    else problems.add(new Problem("\"tagOnly\" must be true or false", line, null));
                }
                default -> problems.add(new Problem(
                        "\"" + m.key + "\" is not a setting",
                        line,
                        "the settings are " + String.join(", ", KEYS.stream().map(k -> "\"" + k + "\"").toList())
                ));
            }
        }
        return new Settings(fixed, linked, tagOnly, List.copyOf(problems));
    }

    private static List<List<String>> groups(
            String src,
            Jsonc.Member m,
            Collection<String> modules,
            Map<String, String> groupOf,
            List<Problem> problems
    ) {
        String shape = "\"" + m.key
                + "\" must be a list of groups, each a list of module names, such as [[\"core\", \"api\"]]";
        if (!m.value.isArray()) {
            problems.add(new Problem(shape, Jsonc.lineOf(src, m.keyStart), null));
            return List.of();
        }
        List<List<String>> out = new ArrayList<>();
        for (int i = 0; i < m.value.items.size(); i++) {
            Jsonc.Node g = m.value.items.get(i);
            String where = "\"" + m.key + "\"[" + i + "]";
            if (!g.isArray()) {
                problems.add(new Problem(shape, Jsonc.lineOf(src, g.start), null));
                continue;
            }
            List<String> names = new ArrayList<>();
            for (Jsonc.Node n : g.items) {
                int line = Jsonc.lineOf(src, n.start);
                if (!n.isString()) {
                    problems.add(new Problem(shape, line, null));
                    continue;
                }
                String name = (String) n.value;
                if (!modules.contains(name)) {
                    problems.add(new Problem(
                            "\"" + name + "\" in " + where + " is not a module of this project",
                            line,
                            "the modules are " + String.join(", ", modules)
                    ));
                    continue;
                }
                String first = groupOf.putIfAbsent(name, where);
                if (first != null) {
                    problems.add(new Problem(
                            "\"" + name + "\" is in " + first + " and in " + where,
                            line,
                            "a module can be in one group only, fixed or linked"
                    ));
                    continue;
                }
                names.add(name);
            }
            out.add(List.copyOf(names));
        }
        return List.copyOf(out);
    }

    /**
     * These settings, or an error that lists every problem: how the commands other than the check fail.
     */
    public Settings valid() {
        if (problems.isEmpty()) return this;
        throw new ChangesetException(
                FILE + " is not valid:\n  " + String.join("\n  ", problems.stream().map(Problem::toString).toList())
        );
    }
}
