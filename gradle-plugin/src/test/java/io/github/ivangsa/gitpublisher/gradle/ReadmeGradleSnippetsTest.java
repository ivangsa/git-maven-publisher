/*
 * Copyright (c) 2026 ZenWave's Authors and Contributors
 *
 * Licensed under the MIT License; see the LICENSE file in the project root.
 */
package io.github.ivangsa.gitpublisher.gradle;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ivangsa.gitpublisher.fixtures.BareRepo;
import io.github.ivangsa.gitpublisher.fixtures.MetadataAssertions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The Gradle snippets of README.md (T44). The setup snippet must equal {@code readme/build.gradle}, the build that the
 * test runs through TestKit with the repository placeholder replaced by a bare repository. The command snippet must be
 * the task that the test runs. Nothing else in the README is copied from this build.
 */
class ReadmeGradleSnippetsTest {

    /** The README sits in the root of the repository; Gradle tests run with the module directory as working directory. */
    private static final Path README = Path.of("..", "README.md");
    private static final Path SETUP = Path.of("src/test/resources/readme/build.gradle");
    private static final Path SETTINGS = Path.of("src/test/resources/readme/settings.gradle");
    private static final Path RELEASES_SETTINGS = Path.of("src/test/resources/readme/settings-releases.gradle");
    private static final String SNAPSHOTS_SITE = "https://www.zenwave360.io/maven-snapshots/";
    private static final String REPOSITORY_PLACEHOLDER = "https://github.com/<owner>/<snapshots-repo>.git";
    private static final String BRANCH = "snapshots";

    @TempDir
    Path dir;

    @Test
    void theGroovySnippetIsTheSetupBuildThatTheTestRuns() throws IOException {
        List<String> snippets = fencedBlocks("groovy");
        assertEquals(1, snippets.size(), "one groovy block in README.md");
        assertEquals(lineFeeds(Files.readString(SETUP, UTF_8)).strip(), snippets.get(0).strip());
    }

    @Test
    void theGradleCommandSnippetIsTheTaskThatTheTestRuns() throws IOException {
        List<String> commands = gradleCommands();
        assertEquals(List.of("./gradlew publishAllPublicationsToGitPublisherRepository"), commands);
    }

    @Test
    void theSetupSnippetPublishesThroughTestKitWithTheDocumentedCommand() throws IOException {
        String command = gradleCommands().get(0);
        String task = command.substring("./gradlew ".length());
        Path project = Files.createDirectories(dir.resolve("project"));
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'readme-lib'\n");
        try (BareRepo remote = BareRepo.create(dir.resolve("remote"))) {
            String build = lineFeeds(Files.readString(SETUP, UTF_8)).replace(REPOSITORY_PLACEHOLDER, remote.uri().toString());
            Files.writeString(project.resolve("build.gradle"), build);

            BuildResult result = GradleRunner.create()
                    .withProjectDir(project.toFile())
                    .withPluginClasspath()
                    .withArguments(task, "--stacktrace")
                    .build();

            assertEquals(TaskOutcome.SUCCESS, result.task(":" + task).getOutcome(), result.getOutput());
            assertEquals(1, remote.commitCount(BRANCH), "one commit for the build");
            Path checkout = remote.checkout(BRANCH, dir.resolve("checkout"));
            MetadataAssertions.assertValidRepository(checkout);
            assertTrue(Files.exists(checkout.resolve("com/acme/readme-lib/1.0-SNAPSHOT/maven-metadata.xml")));
        }
    }

    @Test
    void thePluginManagementSnippetsAreTheSettingsFiles() throws IOException {
        List<String> snippets = fencedBlocks("groovy settings.gradle").stream().map(String::strip).toList();
        assertEquals(2, snippets.size(), "releases and snapshots settings blocks");
        assertTrue(snippets.contains(lineFeeds(Files.readString(RELEASES_SETTINGS, UTF_8)).strip()));
        // The snapshots file is the one thePluginManagementSnippetResolvesThePluginByItsIdFromTheMarker runs.
        assertTrue(snippets.contains(lineFeeds(Files.readString(SETTINGS, UTF_8)).strip()));
    }

    /**
     * The snapshots snippet resolves the plugin by its id: the settings file of the README, with the site replaced by a
     * repository holding what {@code publishAllPublicationsToCentralStagingRepository} published (the plugin jar and its
     * marker, as the snapshot publication of the workflow does), and {@code mavenLocal()} added for core (installed by
     * {@code ./mvnw install}, D-075). No plugin classpath is injected: the id resolves through the marker only.
     */
    @Test
    void thePluginManagementSnippetResolvesThePluginByItsIdFromTheMarker() throws IOException {
        String version = System.getProperty("gitMavenPublisher.version");
        Path staging = Path.of(System.getProperty("gitMavenPublisher.stagingRepository"));
        assertTrue(Files.isDirectory(staging.resolve("io/github/ivangsa/git-maven-publisher/"
                + "io.github.ivangsa.git-maven-publisher.gradle.plugin")), "the marker is in the staging repository");
        Path project = Files.createDirectories(dir.resolve("marker-project"));
        String settings = lineFeeds(Files.readString(SETTINGS, UTF_8))
                .replace(SNAPSHOTS_SITE, staging.toUri().toString())
                .replace("gradlePluginPortal()", "mavenLocal()\n        gradlePluginPortal()");
        Files.writeString(project.resolve("settings.gradle"), settings + "rootProject.name = 'marker-consumer'\n");
        Files.writeString(project.resolve("build.gradle"), "plugins {\n"
                + "    id 'io.github.ivangsa.git-maven-publisher' version '" + version + "'\n}\n"
                + "println 'EXTENSION=' + (project.extensions.findByName('gitMavenPublisher') != null)\n");

        BuildResult result = GradleRunner.create()
                .withProjectDir(project.toFile())
                .withArguments("help", "--stacktrace")
                .build();

        assertTrue(result.getOutput().contains("EXTENSION=true"), result.getOutput());
    }

    private static List<String> gradleCommands() throws IOException {
        List<String> commands = new ArrayList<>();
        for (String block : fencedBlocks("sh")) {
            if (block.strip().startsWith("./gradlew ")) {
                commands.add(block.strip());
            }
        }
        return commands;
    }

    /**
     * Line endings do not depend on the checkout: Git for Windows with {@code core.autocrlf=true} checks text files out
     * with CRLF, and the comparison must hold there too (R28, D-099).
     */
    static String lineFeeds(String text) {
        return text.replace("\r\n", "\n");
    }

    /** Text of every fenced code block with the given info string, without the fences. */
    static List<String> fencedBlocks(String language) throws IOException {
        List<String> blocks = new ArrayList<>();
        StringBuilder current = null;
        for (String line : lineFeeds(Files.readString(README, UTF_8)).split("\n", -1)) {
            if (current == null && line.equals("```" + language)) {
                current = new StringBuilder();
            } else if (current != null && line.equals("```")) {
                blocks.add(current.toString());
                current = null;
            } else if (current != null) {
                current.append(line).append('\n');
            }
        }
        return blocks;
    }
}
