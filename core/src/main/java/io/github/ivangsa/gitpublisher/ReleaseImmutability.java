/*
 * Copyright (c) 2026 ZenWave's Authors and Contributors
 *
 * Licensed under the MIT License; see the LICENSE file in the project root.
 */
package io.github.ivangsa.gitpublisher;

import java.io.IOException;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;

/**
 * Release versions are immutable (design section 4, D-117): a non-SNAPSHOT version that already has any file on the
 * publish branch is rejected before the commit. The artifact-level {@code maven-metadata.xml} is not a version
 * directory; the native deploy still merges it.
 */
final class ReleaseImmutability {

    private static final String SNAPSHOT_SUFFIX = "-SNAPSHOT";

    private ReleaseImmutability() {}

    /**
     * @param base the commit the branch currently points at; empty when the branch does not exist
     * @param changedPaths added and modified paths of this publication (slash-separated)
     * @throws PublishException a release version directory already has a file; nothing is committed or pushed
     */
    static void rejectExisting(
            Repository repository,
            Optional<ObjectId> base,
            PublishInfo info,
            Collection<String> changedPaths,
            String branch)
            throws IOException, PublishException {
        SortedMap<String, String> releases = versionDirectories(info, changedPaths);
        if (releases.isEmpty() || base.isEmpty()) {
            return;
        }
        Set<String> existing = new TreeSet<>();
        try (RevWalk walk = new RevWalk(repository);
                TreeWalk tree = new TreeWalk(repository)) {
            tree.addTree(walk.parseCommit(base.get()).getTree());
            tree.setRecursive(true);
            while (tree.next() && existing.size() < releases.size()) {
                String path = tree.getPathString();
                for (var release : releases.entrySet()) {
                    if (path.startsWith(release.getKey() + "/")) {
                        existing.add(release.getValue());
                    }
                }
            }
        }
        if (existing.isEmpty()) {
            return;
        }
        String listed = String.join(", ", existing);
        String which = existing.size() == 1
                ? "release " + listed + " already exists"
                : "releases " + listed + " already exist";
        throw new PublishException(which + " on branch '" + branch
                + "' and releases are immutable; nothing was pushed");
    }

    /**
     * Version directory (no trailing slash) to {@code groupId:artifactId:version}. A coordinate wins over a path when
     * both name the same directory. Snapshot coordinates and artifact-level metadata are absent.
     */
    static SortedMap<String, String> versionDirectories(PublishInfo info, Collection<String> changedPaths) {
        SortedMap<String, String> directories = new TreeMap<>();
        for (String path : changedPaths) {
            addPath(directories, path);
        }
        for (String coordinate : info.coordinates()) {
            addCoordinate(directories, coordinate);
        }
        return directories;
    }

    /** An artifact file {@code <artifactId>-<version>} under {@code <groupPath>/<artifactId>/<version>/}. */
    private static void addPath(SortedMap<String, String> directories, String path) {
        int fileSlash = path.lastIndexOf('/');
        if (fileSlash <= 0) {
            return;
        }
        int versionSlash = path.lastIndexOf('/', fileSlash - 1);
        if (versionSlash <= 0) {
            return;
        }
        int artifactSlash = path.lastIndexOf('/', versionSlash - 1);
        if (artifactSlash < 0) {
            return;
        }
        String fileName = path.substring(fileSlash + 1);
        // Artifact-level metadata and its checksums (<groupPath>/<artifactId>/maven-metadata.xml*) are not a version
        // directory, even when the last two segments look like <artifactId>/<version> of artifact "maven".
        if (fileName.startsWith("maven-metadata")) {
            return;
        }
        String version = path.substring(versionSlash + 1, fileSlash);
        String artifactId = path.substring(artifactSlash + 1, versionSlash);
        String groupPath = path.substring(0, artifactSlash);
        if (version.endsWith(SNAPSHOT_SUFFIX) || !segment(version) || !segment(artifactId) || !groupPathOk(groupPath)) {
            return;
        }
        String marker = artifactId + "-" + version;
        if (!(fileName.equals(marker) || fileName.startsWith(marker + ".") || fileName.startsWith(marker + "-"))) {
            return;
        }
        directories.putIfAbsent(
                groupPath + "/" + artifactId + "/" + version, groupPath.replace('/', '.') + ":" + artifactId + ":" + version);
    }

    private static void addCoordinate(SortedMap<String, String> directories, String coordinate) {
        String[] parts = coordinate.split(":", -1);
        if (parts.length != 3) {
            return;
        }
        String groupId = parts[0];
        String artifactId = parts[1];
        String version = parts[2];
        if (version.endsWith(SNAPSHOT_SUFFIX)
                || !groupIdOk(groupId)
                || !segment(artifactId)
                || !segment(version)) {
            return;
        }
        String groupPath = groupId.replace('.', '/');
        if (!groupPathOk(groupPath)) {
            return;
        }
        directories.put(groupPath + "/" + artifactId + "/" + version, groupId + ":" + artifactId + ":" + version);
    }

    private static boolean groupIdOk(String groupId) {
        return !groupId.isEmpty()
                && !groupId.startsWith(".")
                && !groupId.endsWith(".")
                && !groupId.contains("..")
                && groupId.indexOf('/') < 0
                && groupId.indexOf('\\') < 0;
    }

    private static boolean segment(String value) {
        return !value.isEmpty()
                && !".".equals(value)
                && !"..".equals(value)
                && value.indexOf('/') < 0
                && value.indexOf('\\') < 0;
    }

    private static boolean groupPathOk(String groupPath) {
        if (groupPath.isEmpty() || groupPath.indexOf('\\') >= 0) {
            return false;
        }
        for (String part : groupPath.split("/", -1)) {
            if (!segment(part)) {
                return false;
            }
        }
        return true;
    }
}
