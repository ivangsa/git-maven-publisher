/*
 * Copyright (c) 2026 ZenWave's Authors and Contributors
 *
 * Licensed under the MIT License; see the LICENSE file in the project root.
 */
package io.github.ivangsa.gitpublisher.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ivangsa.gitpublisher.GitPublisher;
import io.github.ivangsa.gitpublisher.Publication;
import io.github.ivangsa.gitpublisher.PublishConfig;
import io.github.ivangsa.gitpublisher.PublishInfo;
import io.github.ivangsa.gitpublisher.PublisherLog;
import io.github.ivangsa.gitpublisher.fixtures.BareRepo;
import io.github.ivangsa.gitpublisher.fixtures.ResolverDeployer;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Artifact-level metadata must not be mistaken for an existing release directory. */
class ReleaseImmutabilityMetadataReviewTest {

    @TempDir
    Path tmp;

    @Test
    void repeatedSnapshotPublicationWithMetadataArtifactIdStillPushes() throws Exception {
        try (BareRepo remote = BareRepo.create(tmp.resolve("remote.git"))) {
            PublishConfig config = PublishConfig.of(remote.uri(), tmp.resolve("work"));
            PublishInfo info = new PublishInfo(List.of("org.maven:metadata:1.0-SNAPSHOT"), Optional.empty());
            for (int attempt = 0; attempt < 2; attempt++) {
                try (Publication publication = new GitPublisher(config, PublisherLog.silent()).checkout()) {
                    // A real native deploy changes artifact-level maven-metadata.xml on each snapshot build.
                    try (ResolverDeployer deployer = new ResolverDeployer(
                            publication.repositoryDirectory(),
                            Instant.parse("2026-12-01T00:00:00Z").plusSeconds(attempt),
                            "SHA-1",
                            "MD5")) {
                        deployer.deployJavaProject("org.maven", "metadata", "1.0-SNAPSHOT");
                    }
                    assertThat(publication.publish(info).pushed()).isTrue();
                }
            }
            assertThat(remote.readTree(PublishConfig.DEFAULT_BRANCH))
                    .containsKey("org/maven/metadata/1.0-SNAPSHOT/metadata-1.0-20261201.000001-2.jar");
        }
    }
}
