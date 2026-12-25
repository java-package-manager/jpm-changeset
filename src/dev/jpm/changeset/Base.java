package dev.jpm.changeset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a branch started from: the versions, changesets and prerelease state where it left its base branch. It tells a
 * release, which is what {@code jpm changeset version} makes of that state, from a version changed by hand.
 *
 * @param versions   module name to its version there; modules that did not exist there are left out
 * @param changesets the changesets that were pending there
 * @param pre        the prerelease state there, or null
 */
public record Base(Map<String, String> versions, List<Changeset> changesets, Pre pre) {
    /**
     * The versions the branch's modules have if it applied changesets of its base: module name to version, empty when it
     * applied none. Changesets the base got after the branch was versioned are still pending, and do not count.
     *
     * @param ws      the project as it is on the branch
     * @param pending the changesets that are on the branch
     * @param now     the prerelease state on the branch, or null
     */
    public Map<String, String> released(Workspace ws, List<Changeset> pending, Pre now) {
        boolean prerelease = pre != null && !pre.exiting();
        List<String> kept = pending.stream().map(Changeset::id).toList();
        List<Changeset> applied = changesets.stream()
                .filter(c -> prerelease ? now != null && now.released().contains(c.id()) : !kept.contains(c.id()))
                .toList();
        if (applied.stream().allMatch(c -> prerelease && pre.released().contains(c.id()))) return Map.of();
        List<Workspace.Module> modules = new ArrayList<>();
        for (Workspace.Module m : ws.modules())
            modules.add(new Workspace.Module(
                    m.name(),
                    m.dir(),
                    versions.getOrDefault(m.name(), m.version()),
                    m.versionFile(),
                    m.dependsOn()
            ));
        Plan plan = Plan.of(new Workspace(ws.root(), modules, ws.settings()), applied, Main.options(ws, pre));
        Map<String, String> out = new LinkedHashMap<>();
        plan.releases().forEach((name, r) -> out.put(name, r.newVersion()));
        return out;
    }
}
