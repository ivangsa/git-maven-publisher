/*
 * Copyright (c) 2026 ZenWave's Authors and Contributors
 *
 * Licensed under the MIT License; see the LICENSE file in the project root.
 */
package io.github.ivangsa.gitpublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import io.github.ivangsa.gitpublisher.fixtures.BareRepo;
import io.github.ivangsa.gitpublisher.fixtures.ResolverDeployer;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.eclipse.jgit.lib.ObjectId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Release versions are immutable: an existing version directory fails the whole publication before the commit (D-117). */
class ReleaseImmutabilityTest {

    private static final String BRANCH = "gh-pages";
    private static final RetryPolicy FAST = new RetryPolicy(3, Duration.ofMillis(1), Duration.ofMillis(5));

    @TempDir
    Path tmp;

    @Test
    void snapshotCoordinatesAndArtifactMetadataAreNotReleaseDirectories() {
        PublishInfo info = new PublishInfo(List.of("org.acme:lib:1.0-SNAPSHOT", "org.acme:lib:1.0"), Optional.empty());

        assertThat(ReleaseImmutability.versionDirectories(
                        info,
                        List.of(
                                "org/acme/lib/maven-metadata.xml",
                                "org/acme/lib/maven-metadata.xml.sha1",
                                "org/acme/lib/1.0-SNAPSHOT/lib-1.0-20260101.000000-1.jar",
                                "org/acme/lib/1.0/lib-1.0.pom",
                                "org/acme/lib/1.0/notes.txt")))
                .containsExactly(entry("org/acme/lib/1.0", "org.acme:lib:1.0"));
    }

    @Test
    void anArtifactFileNamesTheReleaseWhenTheCoordinateIsAbsent() {
        assertThat(ReleaseImmutability.versionDirectories(
                        new PublishInfo(List.of(), Optional.empty()),
                        List.of("io/github/ivangsa/core/0.1.0/core-0.1.0-sources.jar.sha1")))
                .containsExactly(entry("io/github/ivangsa/core/0.1.0", "io.github.ivangsa:core:0.1.0"));
        assertThat(ReleaseImmutability.versionDirectories(
                        new PublishInfo(List.of(), Optional.empty()),
                        List.of("org/acme/lib/maven-metadata.xml", "org/acme/lib/maven-metadata.xml.md5", "README.md")))
                .isEmpty();
    }

    @Test
    void republishingAReleaseFailsBeforeTheCommitAndPushesNothing() throws Exception {
        try (BareRepo remote = BareRepo.create(tmp.resolve("remote.git"))) {
            ObjectId tip;
            byte[] jar;
            try (Publication publication = new GitPublisher(config(remote.uri(), false), PublisherLog.silent()).checkout()) {
                deploy(publication.repositoryDirectory(), "org.acme", "lib", "1.0");
                PublishResult result = publication.publish(coordinate("org.acme:lib:1.0"));
                tip = result.commit();
                jar = remote.readTree(BRANCH).get("org/acme/lib/1.0/lib-1.0.jar");
            }

            RecordingLog log = new RecordingLog();
            try (Publication again = new GitPublisher(config(remote.uri(), true), log).checkout()) {
                deploy(again.repositoryDirectory(), "org.acme", "lib", "1.0");

                assertThatThrownBy(() -> again.publish(coordinate("org.acme:lib:1.0")))
                        .isInstanceOf(PublishException.class)
                        .hasMessageContaining("release org.acme:lib:1.0 already exists")
                        .hasMessageContaining("immutable")
                        .hasMessageContaining("nothing was pushed");
            }

            assertThat(log.infos).noneMatch(line -> line.contains("Dry run") || line.contains("Pushed"));
            assertThat(remote.branchTip(BRANCH)).contains(tip);
            assertThat(remote.commitCount(BRANCH)).isEqualTo(1);
            assertThat(remote.readTree(BRANCH).get("org/acme/lib/1.0/lib-1.0.jar")).isEqualTo(jar);
        }
    }

    @Test
    void aLaterReleaseIsPublishedAndThePreviousReleaseDirectoryStays() throws Exception {
        try (BareRepo remote = BareRepo.create(tmp.resolve("remote.git"))) {
            byte[] jar;
            try (Publication first = new GitPublisher(config(remote.uri(), false), PublisherLog.silent()).checkout()) {
                deploy(first.repositoryDirectory(), "org.acme", "lib", "1.0");
                first.publish(coordinate("org.acme:lib:1.0"));
                jar = remote.readTree(BRANCH).get("org/acme/lib/1.0/lib-1.0.jar");
            }
            try (Publication second = new GitPublisher(config(remote.uri(), false), PublisherLog.silent()).checkout()) {
                deploy(second.repositoryDirectory(), "org.acme", "lib", "1.1");
                PublishResult result = second.publish(coordinate("org.acme:lib:1.1"));
                assertThat(result.pushed()).isTrue();
            }

            Map<String, byte[]> tree = remote.readTree(BRANCH);
            assertThat(tree.get("org/acme/lib/1.0/lib-1.0.jar")).isEqualTo(jar);
            assertThat(tree).containsKey("org/acme/lib/1.1/lib-1.1.pom");
            assertThat(MetadataModel.read(tree.get("org/acme/lib/maven-metadata.xml")).versions())
                    .contains("1.0", "1.1");
        }
    }

    @Test
    void oneExistingReleaseFailsTheWholePublication() throws Exception {
        try (BareRepo remote = BareRepo.create(tmp.resolve("remote.git"))) {
            ObjectId tip;
            try (Publication first = new GitPublisher(config(remote.uri(), false), PublisherLog.silent()).checkout()) {
                deploy(first.repositoryDirectory(), "org.acme", "app", "1.0");
                tip = first.publish(coordinate("org.acme:app:1.0")).commit();
            }
            Map<String, byte[]> before = remote.readTree(BRANCH);

            try (Publication both = new GitPublisher(config(remote.uri(), false), PublisherLog.silent()).checkout()) {
                deploy(both.repositoryDirectory(), "org.acme", "lib", "1.0");
                deploy(both.repositoryDirectory(), "org.acme", "app", "1.0");

                assertThatThrownBy(() -> both.publish(
                                new PublishInfo(List.of("org.acme:lib:1.0", "org.acme:app:1.0"), Optional.empty())))
                        .isInstanceOf(PublishException.class)
                        .hasMessageContaining("org.acme:app:1.0")
                        .hasMessageContaining("nothing was pushed")
                        .hasMessageNotContaining("org.acme:lib:1.0");
            }

            assertThat(remote.branchTip(BRANCH)).contains(tip);
            Map<String, byte[]> after = remote.readTree(BRANCH);
            assertThat(after.keySet()).isEqualTo(before.keySet());
            after.forEach((path, bytes) -> assertThat(bytes).as(path).isEqualTo(before.get(path)));
            assertThat(after).doesNotContainKey("org/acme/lib/1.0/lib-1.0.pom");
        }
    }

    @Test
    void anyFileAlreadyInTheVersionDirectoryBlocksTheRelease() throws Exception {
        try (BareRepo remote = BareRepo.create(tmp.resolve("remote.git"))) {
            ObjectId tip = remote.commitFiles(
                    BRANCH, Map.of("org/acme/lib/1.0/notes.txt", "kept".getBytes()), "stray file");
            try (Publication publication = new GitPublisher(config(remote.uri(), false), PublisherLog.silent()).checkout()) {
                deploy(publication.repositoryDirectory(), "org.acme", "lib", "1.0");

                assertThatThrownBy(() -> publication.publish(coordinate("org.acme:lib:1.0")))
                        .isInstanceOf(PublishException.class)
                        .hasMessageContaining("org.acme:lib:1.0");
            }
            assertThat(remote.branchTip(BRANCH)).contains(tip);
            assertThat(remote.readTree(BRANCH)).containsOnlyKeys("org/acme/lib/1.0/notes.txt");
        }
    }

    @Test
    void aReleaseThatAppearsBeforeTheRetryIsNotPushed() throws Exception {
        Map<String, byte[]> files;
        try (ResolverDeployer deployer = new ResolverDeployer(tmp.resolve("seed"), "SHA-1", "MD5")) {
            deployer.deployJavaProject("org.acme", "lib", "1.0");
            files = treeFiles(tmp.resolve("seed"));
        }
        try (BareRepo remote = BareRepo.create(tmp.resolve("remote.git"))) {
            RecordingLog log = new RecordingLog();
            try (Publication publication = new GitPublisher(config(remote.uri(), false, FAST), log).checkout()) {
                writeAll(publication.repositoryDirectory(), files);
                ObjectId competing = remote.commitFiles(BRANCH, files, "same release");

                assertThatThrownBy(() -> publication.publish(coordinate("org.acme:lib:1.0")))
                        .isInstanceOf(PublishException.class)
                        .hasMessageContaining("release org.acme:lib:1.0 already exists")
                        .hasMessageNotContaining("after 3 attempts");
                assertThat(remote.branchTip(BRANCH)).contains(competing);
                assertThat(remote.commitCount(BRANCH)).isEqualTo(1);
                assertThat(log.infos).noneMatch(line -> line.contains("Pushed"));
            }
        }
    }

    @Test
    void republishingASnapshotStillPushes() throws Exception {
        try (BareRepo remote = BareRepo.create(tmp.resolve("remote.git"))) {
            try (Publication first = new GitPublisher(config(remote.uri(), false), PublisherLog.silent()).checkout()) {
                deploy(first.repositoryDirectory(), "org.acme", "lib", "1.0-SNAPSHOT");
                first.publish(coordinate("org.acme:lib:1.0-SNAPSHOT"));
            }
            try (Publication second = new GitPublisher(config(remote.uri(), false), PublisherLog.silent()).checkout()) {
                deploy(second.repositoryDirectory(), "org.acme", "lib", "1.0-SNAPSHOT");
                assertThat(second.publish(coordinate("org.acme:lib:1.0-SNAPSHOT")).pushed()).isTrue();
            }
            assertThat(remote.commitCount(BRANCH)).isEqualTo(1);
            assertThat(remote.readTree(BRANCH).keySet())
                    .anyMatch(path -> path.startsWith("org/acme/lib/1.0-SNAPSHOT/"));
        }
    }

    private PublishConfig config(URI repository, boolean dryRun) {
        return config(repository, dryRun, RetryPolicy.defaults());
    }

    private PublishConfig config(URI repository, boolean dryRun, RetryPolicy retry) {
        return new PublishConfig(
                repository,
                BRANCH,
                Credentials.none(),
                tmp.resolve("work"),
                RetentionPolicy.defaults(),
                retry,
                PublishConfig.defaultAuthor(),
                dryRun,
                false,
                PublishConfig.DEFAULT_CHECKSUMS);
    }

    private static PublishInfo coordinate(String gav) {
        return new PublishInfo(List.of(gav), Optional.empty());
    }

    private static void deploy(Path repository, String groupId, String artifactId, String version) {
        try (ResolverDeployer deployer = new ResolverDeployer(repository, "SHA-1", "MD5")) {
            deployer.deployJavaProject(groupId, artifactId, version);
        }
    }

    private static Map<String, byte[]> treeFiles(Path root) throws Exception {
        Map<String, byte[]> files = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                files.put(root.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
            }
        }
        return files;
    }

    private static void writeAll(Path root, Map<String, byte[]> files) throws Exception {
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            Path path = root.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.write(path, file.getValue());
        }
    }

    private static final class RecordingLog implements PublisherLog {
        final List<String> infos = new java.util.ArrayList<>();

        @Override
        public void info(String message) {
            infos.add(message);
        }

        @Override
        public void warn(String message) {}

        @Override
        public void debug(String message) {}
    }
}
