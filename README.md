# git-maven-publisher

Turns a Git repository into a Maven snapshot repository, served as static files by whatever you choose (raw.githubusercontent.com, GitHub Pages, ...).

Status: early development (0.1.0-SNAPSHOT). No release yet. Design and plan live in `docs/`.

## Build

Run `./mvnw verify`. Requires JDK 17 or newer. The default build needs no Docker. CI runs the build on JDK 17 and 21, and the invoker ITs also on Maven 3.10.0 and Maven 4.0.0-rc-7.

The project is a Maven reactor (parent `git-maven-publisher-parent`) with three modules: `core` (`git-maven-publisher-core`, publication logic), `maven-plugin` (`git-maven-publisher-maven-plugin`, packaging `maven-plugin`; the Maven invoker ITs live under `maven-plugin/src/it`) and `test-fixtures` (the test harness and golden files, never deployed). Run the build from the root.

## Publish from Maven

### Setup

Bind the `deploy` goal of the plugin to your project and skip the standard deploy plugin, so that the snapshots go to the branch only:

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>it.reactor</groupId>
  <artifactId>property-only</artifactId>
  <version>1.0-SNAPSHOT</version>

  <properties>
    <!-- the standard deploy plugin must not run next to git-maven-publisher -->
    <maven.deploy.skip>true</maven.deploy.skip>
  </properties>

  <build>
    <plugins>
      <plugin>
        <groupId>io.github.ivangsa</groupId>
        <artifactId>git-maven-publisher-maven-plugin</artifactId>
        <version>0.1.0-SNAPSHOT</version>
        <executions>
          <execution>
            <goals>
              <goal>deploy</goal>
            </goals>
          </execution>
        </executions>
      </plugin>
    </plugins>
  </build>
</project>
```

Run `mvn deploy`. The goal publishes what Maven has deployed in the build (jar, POM, sources, attached files) to `gh-pages` of the repository given by `repository`, as one commit.

### Configuration by property only

Every parameter has a user property `git-publisher.<name>`. Set them on the command line, or in `.mvn/maven.config`, and leave the plugin without a `<configuration>`:

```sh
mvn deploy -Dgit-publisher.branch=snapshots -Dgit-publisher.checksumAlgorithms=SHA-256
```

The repository is `git-publisher.repository` (required, `https` or `file` only, no credentials in the URL), for example `-Dgit-publisher.repository=https://github.com/<owner>/<snapshots-repo>.git`. The other parameters are `serverId`, `nojekyll`, `keepSnapshots` (default 3), `keepVersions`, `releaseRepository`, `checksumAlgorithms` (default `SHA-1,MD5`), `maxAttempts`, `workDirectory`, `dryRun`, `skip`, `commitAuthor` and `allowReleases` (a release version fails unless set; with it set, the release is immutable, see [Releases](#releases)).

### Reactor builds

A multi-module build makes one commit: every module that binds the goal checks in, and the last one publishes everything in one push. Use `-T` or `--fail-at-end` as usual.

- If any participating module fails, nothing is pushed.
- Success of modules built after the last participant, and of the rest of the CI pipeline, is not guaranteed. A failing module after that point leaves the publication pushed and the build failed.
- If you need "publish only when everything passed", run the publication as a separate CI stage after validation, as the workflow below does with the `publish` job.

## Publish from Gradle

The Gradle plugin `io.github.ivangsa.git-maven-publisher` is a thin wrapper over `maven-publish`: it applies `maven-publish` itself and never generates artifacts or metadata. Its settings are the `gitMavenPublisher { }` block; the parameters are the same as for Maven.

### Setup

```groovy
plugins {
    id 'java-library'
    id 'io.github.ivangsa.git-maven-publisher' version '0.1.0'
}

group = 'com.acme'
version = '1.0-SNAPSHOT'

gitMavenPublisher {
    repository = 'https://github.com/<owner>/<snapshots-repo>.git'
    branch = 'snapshots'
}

publishing {
    publications {
        maven(MavenPublication) {
            from components.java
        }
    }
}
```

Run the publication:

```sh
./gradlew publishAllPublicationsToGitPublisherRepository
```

The task publishes what the build publishes to the repository `gitPublisher`, as one commit, to `branch`. In a multi-project build, run it at the root to publish every subproject in one commit: if any publication fails, nothing is pushed. Run it in one subproject to publish only that subproject. The plugin works with the configuration cache.

A publication task that Gradle skips (`onlyIf { false }`, `enabled = false`) or that does not complete means that nothing is pushed, and the build fails naming the task: a refused push is not reported as success. This differs from Maven, where `skip=true` marks a module as not taking part. To publish only some publications, run just those tasks (or exclude a task with `-x`, which removes it from the publication).

Do not change the actions of a publication task after the task graph is ready (for example in `gradle.taskGraph.whenReady`, or from another task while the build runs): do not add, remove, replace or wrap them. The plugin records a publication as complete only when its own action runs last and directly from Gradle, so after such a change it cannot know that the task completed. Any such change, even an action that succeeds, fails the build and nothing is pushed; the log names the task. Add actions while configuring the task (`tasks.named(...) { doLast { ... } }`), which is supported.

Set the token as described in [Authentication](#authentication). Do not write it into the build script: a value set there is stored with the build configuration. On Gradle 8.x, prefer the environment variable to a `-P` property: Gradle stores every `-P` value in the configuration cache entry (see Authentication).

### Composite builds

With `includeBuild`, the root build and every included build publish on their own: each build has its own transaction and its own push, so one Gradle invocation can produce one commit per build, and a failed publication in an included build does not stop the root build from pushing its own. For an all-or-nothing publication, run the publication task from one build per invocation (for example, a single multi-project build instead of an included build).

### Where the plugin comes from

Releases are supported (`allowReleases`) and immutable (see [Releases](#releases)). This project's own releases go to `zenwave360/maven-releases` for now, served by GitHub Pages at https://www.zenwave360.io/maven-releases/. Maven Central comes later. The plugin is not published to the Gradle Plugin Portal.

Resolve a release of the plugin from that repository. Maven, `pluginRepositories` in the POM or in `settings.xml`:

```xml
<pluginRepositories>
  <pluginRepository>
    <id>zenwave360-maven-releases</id>
    <url>https://www.zenwave360.io/maven-releases/</url>
  </pluginRepository>
</pluginRepositories>
```

Gradle, `pluginManagement` in `settings.gradle`:

```groovy settings.gradle
pluginManagement {
    repositories {
        maven { url = uri('https://www.zenwave360.io/maven-releases/') }
        gradlePluginPortal()
    }
}
```

The same URL is a Maven repository for the published jars. Snapshots of the plugin are published to the snapshots repository of this project by the plugin itself, on every push to `develop`. To use one, add the snapshots site before the Plugin Portal in `settings.gradle`, and use the `-SNAPSHOT` version in the `plugins` block:

```groovy settings.gradle
pluginManagement {
    repositories {
        maven { url = uri('https://www.zenwave360.io/maven-snapshots/') }
        gradlePluginPortal()
    }
}
```

The snapshots repository is branch `main` of `zenwave360/maven-snapshots`, served by GitHub Pages at that URL. A new build is visible about a minute after the push.

## Releases

Set `allowReleases` (Maven property `git-publisher.allowReleases`, Gradle `gitMavenPublisher.allowReleases`) to publish a version that does not end with `-SNAPSHOT`. Without it, a release fails before checkout.

A release version is immutable, as on Maven Central. If the publish branch already has any file under `<groupPath>/<artifactId>/<version>/`, the publication fails before the commit and nothing is pushed. The error names `groupId:artifactId:version`. Publishing the same bytes again fails the same way. A new version of the same artifact is a different directory: it is published, and the artifact-level `maven-metadata.xml` is merged as usual (the new version is appended).

A Maven reactor and a Gradle multi-project build are one publication. If one of the release versions already exists, the whole publication fails and nothing is pushed.

`keepSnapshots`, `keepVersions` and `releaseRepository` apply to `-SNAPSHOT` versions only. They never delete or rewrite a release directory.

## Authentication

Tokens reach the plugin in one of three ways, in this order: the `settings.xml` server named by `serverId` (Maven), the environment variable `GIT_PUBLISHER_TOKEN`, or anonymous (only for `file` repositories). Gradle reads the environment variable, then the Gradle property `gitPublisherToken` (for example in `~/.gradle/gradle.properties`, never in the project). A token never goes into the POM or build script, into the remote URL, the Git config or a log line.

Do not pass a token with `-P` on the Gradle command line, and prefer the environment variable to `gradle.properties` when you can. On Gradle 8.x, Gradle stores every `-P` value in the configuration cache entry, whether or not the build reads it, so a token passed that way ends up in `.gradle/configuration-cache` (D-096). Gradle 9.x does not store it. If you must use `-P`, run without `--configuration-cache`.

### Self-publication with GITHUB_TOKEN

For snapshots of a project that publishes to its own repository, the workflow token is enough. It needs `contents: write`, and the job passes it as `GIT_PUBLISHER_TOKEN`. Replace `<groupId>` in the concurrency group with the groupId of the coordinates you publish (this project uses `io.github.ivangsa`); every workflow that publishes those coordinates to the same repository uses the same group:

```yaml
name: publish-snapshots

on:
  push:
    branches: [main]

permissions:
  contents: write

# Serialize every publication of the coordinates of this project, and of every other workflow that publishes them (design section 7).
concurrency:
  group: maven-snapshots-<groupId>
  cancel-in-progress: false

jobs:
  verify:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v5
        with:
          distribution: temurin
          java-version: '17'
      - run: ./mvnw -B verify

  # A separate publishing stage: runs only after the whole verify job succeeded.
  publish:
    needs: verify
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v5
        with:
          distribution: temurin
          java-version: '17'
      - name: Publish snapshots
        env:
          # Self-publication to this repository: the workflow token.
          # External users: a fine-grained PAT with Contents: write on the snapshots repository only, for example GIT_PUBLISHER_TOKEN: ${{ secrets.SNAPSHOTS_PAT }}
          GIT_PUBLISHER_TOKEN: ${{ github.token }}
        run: ./mvnw -B deploy -Dgit-publisher.repository=https://github.com/${{ github.repository }}.git -Dgit-publisher.branch=snapshots
```

This file is copied from the integration test `readme-workflow`, which builds and deploys the same project layout; the workflow itself is not run by the build and is checked as a workflow file by `actionlint` (task T50).

### External users with a fine-grained PAT

To publish to another repository, create a fine-grained personal access token from an account that can write to the snapshots repository, select that repository only, and grant `Contents: Read and write`. Give it an expiry date: the publication fails with an authentication error once the token expires, and the fix is a new token. Store it as a secret of the publishing repository and pass it as `GIT_PUBLISHER_TOKEN` (see the workflow above), or keep it in `settings.xml` with an encrypted password and select the server with `-Dgit-publisher.serverId=snapshots-server`:

```xml
<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0">
  <servers>
    <server>
      <id>snapshots-server</id>
      <!-- an encrypted token; replace it with your own -->
      <password>{RndOaLhHnTsHBKJQlvzAfZ/npMlKIHgkOePT3U8nhAnc7eISwNCPbyQUQFFjz93s}</password>
    </server>
  </servers>
</settings>
```

The password is encrypted with the master password in `~/.m2/settings-security.xml`. Maven 3.10 creates both with `mvn --encrypt-master-password` and `mvn --encrypt-password`. Maven 4 uses its own scheme (`mvn --enc`) and can still read legacy encrypted passwords. If the master password file is not at the default location, name it with `-Dsettings.security=<path>`; this plugin's own integration tests do that. The `<password>` above is an example value that those tests decrypt, not a secret: use your own.

## Serving the branch

The plugin pushes the branch and nothing else. Serving it is your job:

- **raw.githubusercontent.com**: for a public repository, the files are at `https://raw.githubusercontent.com/<owner>/<repo>/<branch>/`. Private repositories are not served anonymously this way.
- **GitHub Pages, set up by hand**: choose the branch as the Pages source. Set `-Dgit-publisher.nojekyll=true` so that Pages does not run Jekyll on the branch; the plugin then writes an empty `.nojekyll` on every publish. Pages on a private repository needs a paid plan.
- **Any static server**: serve a checkout of the branch.

The plugin does not configure Pages.

## Serialization

Publications that touch the same paths must not run at the same time. The plugin does not serialize them; the CI pipeline must:

- Serialize every coordinate that a project produces: all Maven modules of a reactor, and all publications of a Gradle build.
- Cover every workflow that can publish those coordinates, in every repository. A `concurrency` group in one repository does not protect a snapshots repository that another repository also publishes to.
- Treat shared group-level plugin metadata (the `maven-metadata.xml` of a Maven plugin groupId) as a shared path.

The workflow above does this with one `concurrency` group per snapshots repository; `cancel-in-progress: false` lets a running publication finish instead of cancelling it. When two publications still collide, the second fails with a conflict that names every conflicting path, and nothing is pushed for it.

## Retention and caches

`keepSnapshots` (default 3) keeps that many builds of each `-SNAPSHOT` directory and deletes older ones. Consumers that cache metadata for a few minutes (raw.githubusercontent.com, the Pages CDN) can read metadata that names a deleted file until the cache expires. That needs more than `keepSnapshots` publications of one snapshot inside the cache window. This is an accepted risk of the MVP: each published tree is internally consistent, and there is no grace period.

`keepVersions` (default unlimited) keeps that many `-SNAPSHOT` versions of each `groupId:artifactId` you publish and deletes the whole directories of the oldest others, ranked by their `lastUpdated`. A version published in the same run is never deleted and counts toward the limit. `releaseRepository` (Maven property `git-publisher.releaseRepository`, Gradle `releaseRepository`; off by default) deletes the `-SNAPSHOT` version `X-SNAPSHOT` once `<repository>/<groupPath>/<artifactId>/X/<artifactId>-X.pom` exists there. Set it to `central` for Maven Central, or to an `https` or `file` URL of another Maven repository (no credentials in the URL). Any doubt keeps the version: a missing file, an error, a timeout, or an HTML page (a login or landing page) all count as "not released", and a failure other than a plain 404 is logged once as a warning. Both options delete everything in that `-SNAPSHOT` version directory, including files you added there. A directory whose version is not a `-SNAPSHOT` is never deleted or rewritten.

## GitHub hosting limits

GitHub's limits are the ones of whatever serves the branch. For GitHub Pages, the published site may be no larger than 1 GB, the source repository has a recommended limit of 1 GB, the soft bandwidth limit is 100 GB per month, and there is a soft limit of 10 Pages builds per hour. Each publication is a single parentless commit, so the reachable history stays as large as the current content; unreachable objects are removed by GitHub at its own pace.

## License

MIT License, see [LICENSE](LICENSE).
