package com.depguard;

import static com.depguard.TestRepository.dep;
import static com.depguard.TestRepository.dependencies;
import static com.depguard.TestRepository.managed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.depguard.resolve.DepGuardException;
import com.depguard.resolve.DependencyTreeService;
import com.depguard.resolve.TreeResult;
import com.depguard.resolve.TreeResult.Jar;
import com.depguard.resolve.TreeResult.Node;
import com.depguard.resolve.VersionList;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DependencyTreeServiceTest {

    @TempDir
    Path folder;

    private DependencyTreeService trees;

    @BeforeEach
    void publishLibraries() {
        TestRepository.sample(folder.resolve("remote"));
        trees = new DependencyTreeService("central=" + folder.resolve("remote").toUri(), folder.resolve("local"));
    }

    private static List<String> files(TreeResult result) {
        return result.jars().stream().map(Jar::file).toList();
    }

    private static String project(String... body) {
        return "<project><modelVersion>4.0.0</modelVersion><groupId>me</groupId><artifactId>shop</artifactId><version>1</version>"
                + String.join("", body) + "</project>";
    }

    @Test
    void showsEverythingBelowOneDependency() {
        TreeResult result = trees.resolve("com.acme:web:1.0");

        assertEquals("com.acme:web:1.0", result.title());
        assertEquals(List.of("web-1.0.jar", "json-2.0.jar", "log-1.5.jar", "driver-1.0.jar"), files(result));
        assertEquals("""
                com.acme:web:1.0
                \\- com.acme:web:jar:1.0:compile
                   +- com.acme:json:jar:2.0:compile
                   |  \\- com.acme:log:jar:1.0:compile (replaced by 1.5)
                   +- com.acme:log:jar:1.5:compile
                   \\- com.acme:driver:jar:1.0:runtime
                """, result.text());
    }

    @Test
    void marksTheVersionThatLost() {
        TreeResult result = trees.resolve("com.acme:web:1.0");

        Node loser = result.tree().get(0).children().get(0).children().get(0);
        assertEquals("replaced", loser.status());
        assertEquals("1.0", loser.version());
        assertEquals("1.5", loser.usedVersion());
        assertEquals(1, result.conflicts());
    }

    @Test
    void readsParentPropertiesAndManagedVersionsFromAPom() {
        TreeResult result = trees.resolve("<project><modelVersion>4.0.0</modelVersion><parent><groupId>com.acme</groupId>"
                + "<artifactId>parent</artifactId><version>1.0</version></parent><artifactId>shop</artifactId>"
                + dependencies(dep("com.acme:web:1.0"), dep("com.acme:json"), dep("com.acme:testkit:1.0", "<scope>test</scope>"))
                + "</project>");

        assertEquals("com.acme:shop", result.title());
        assertEquals("project", result.kind());
        assertTrue(files(result).contains("json-2.1.jar"), result.text());
        assertTrue(files(result).contains("testkit-1.0.jar"), result.text());
        assertEquals("test", result.jars().get(result.jars().size() - 1).scope());
        Node changed = result.tree().get(0).children().get(0);
        assertEquals("2.0", changed.managedFrom());
    }

    @Test
    void appliesAnImportedBom() {
        TreeResult result = trees.resolve(project(
                managed(dep("com.acme:bom:3.0", "<type>pom</type>", "<scope>import</scope>")),
                dependencies(dep("com.acme:web"))));

        assertEquals(List.of("web-1.0.jar", "json-2.2.jar", "log-1.5.jar", "driver-1.0.jar"), files(result));
    }

    @Test
    void readsALibraryWithAProfileForAJavaVersion() {
        new TestRepository(folder.resolve("remote")).publish("com.acme:modern:1.0",
                dependencies(dep("com.acme:json:2.2")),
                "<profiles>", profileForJava("[9,)", dep("com.acme:driver:1.0")),
                profileForJava("1.4", dep("com.acme:extras:1.0")), "</profiles>");

        TreeResult result = trees.resolve("com.acme:modern:1.0");

        assertEquals(List.of("modern-1.0.jar", "json-2.2.jar", "log-1.5.jar", "driver-1.0.jar"), files(result));
        assertEquals(List.of(), result.notices());
    }

    @Test
    void appliesAnImportedBomWithAProfileForAJavaVersion() {
        new TestRepository(folder.resolve("remote")).publish("com.acme:modern-bom:1.0", "<packaging>pom</packaging>",
                managed(dep("com.acme:json:2.2")), "<profiles>", profileForJava("[9,)"), "</profiles>");

        TreeResult result = trees.resolve(project(
                managed(dep("com.acme:modern-bom:1.0", "<type>pom</type>", "<scope>import</scope>")),
                dependencies(dep("com.acme:json"))));

        assertEquals(List.of("json-2.2.jar", "log-1.5.jar"), files(result));
    }

    private static String profileForJava(String version, String... entries) {
        return "<profile><id>java " + version + "</id><activation><jdk>" + version + "</jdk></activation>"
                + dependencies(entries) + "</profile>";
    }

    @Test
    void saysWhichVersionsAreNotInTheFileItself() {
        TreeResult result = trees.resolve(project(
                managed(dep("com.acme:web:1.0")), dependencies(dep("com.acme:web"), dep("com.acme:testkit:1.0"))));

        assertTrue(result.tree().get(0).versionLeftOut());
        assertTrue(!result.tree().get(0).children().get(0).versionLeftOut());
        assertTrue(!result.tree().get(1).versionLeftOut());
    }

    @Test
    void respectsExclusions() {
        TreeResult result = trees.resolve(dep("com.acme:web:1.0",
                "<exclusions><exclusion><groupId>com.acme</groupId><artifactId>json</artifactId></exclusion></exclusions>"));

        assertEquals(List.of("web-1.0.jar", "log-1.5.jar", "driver-1.0.jar"), files(result));
    }

    @Test
    void readsGradleLines() {
        TreeResult result = trees.resolve("""
                dependencies {
                    implementation platform('com.acme:bom:3.0')
                    implementation 'com.acme:json' // version comes from the bom
                    testImplementation("com.acme:testkit:1.0")
                    runtimeOnly group: 'com.acme', name: 'driver', version: '1.0'
                }
                """);

        assertEquals("3 dependencies", result.title());
        assertEquals(List.of("json-2.2.jar", "log-1.5.jar", "testkit-1.0.jar", "driver-1.0.jar"), files(result));
        assertEquals("test", result.jars().get(2).scope());
        assertEquals("runtime", result.jars().get(3).scope());
    }

    @Test
    void usesTheNewestFinishedReleaseWhenNoVersionIsGiven() {
        TreeResult result = trees.resolve("com.acme:log");

        assertEquals("com.acme:log:1.5", result.title());
        assertEquals(List.of("No version was given for com.acme:log, so its newest release, 1.5, is used."), result.notices());
        assertEquals(404, assertThrows(DepGuardException.class, () -> trees.resolve("com.acme:typo")).status());
    }

    @Test
    void fillsInOnlyTheVersionsNothingElseSets() {
        TreeResult result = trees.resolve(project(
                managed(dep("com.acme:json:2.0")),
                dependencies(dep("com.acme:json"), dep("com.acme:driver"), dep("com.acme:typo"))));

        assertEquals(List.of("json-2.0.jar", "log-1.0.jar", "driver-1.0.jar"), files(result));
        assertEquals(2, result.notices().size());
        assertTrue(result.notices().get(1).startsWith("Skipped com.acme:typo"), result.notices().toString());
    }

    @Test
    void skipsAVersionThatIsNotDefined() {
        TreeResult result = trees.resolve(dep("com.acme:json:${nowhere}") + dep("com.acme:driver:1.0"));

        assertEquals(List.of("driver-1.0.jar"), files(result));
        assertEquals("Skipped com.acme:json because ${nowhere} is not defined in this file or its parent.", result.notices().get(0));
    }

    @Test
    void takesVersionsFromSpringBootForAStarter() {
        String boot = "org.springframework.boot:";
        new TestRepository(folder.resolve("remote"))
                .publish(boot + "spring-boot-dependencies:4.0", "<packaging>pom</packaging>", managed(dep("com.acme:log:1.5")))
                .publish(boot + "starter:4.0", dependencies(dep("com.acme:json:2.0")));

        TreeResult result = trees.resolve(boot + "starter:4.0");

        assertEquals(List.of("starter-4.0.jar", "json-2.0.jar", "log-1.5.jar"), files(result));
        assertTrue(result.notices().get(0).startsWith("Versions follow Spring Boot 4.0's own list"), result.notices().toString());
        assertEquals("org.springframework.boot:starter:9.9 was not found in Maven Central. The library exists, and its newest release is 4.0.",
                assertThrows(DepGuardException.class, () -> trees.resolve(boot + "starter:9.9")).getMessage());
    }

    @Test
    void listsVersionsNewestFirst() {
        VersionList versions = trees.versions("com.acme", "log");

        assertEquals(List.of("2.0-RC1", "1.5", "1.0"), versions.versions());
        assertEquals("1.5", versions.suggested());
    }

    @Test
    void skipsDateStampedVersionsWhenSuggesting() {
        new TestRepository(folder.resolve("remote")).publish("org.old:io:2.21.0").publish("org.old:io:20030203.000550");

        VersionList versions = trees.versions("org.old", "io");

        assertEquals("2.21.0", versions.suggested());
        assertEquals("2.21.0", versions.versions().get(0));
    }

    @Test
    void saysWhichVersionsExistWhenTheOneAskedForDoesNot() {
        DepGuardException e = assertThrows(DepGuardException.class, () -> trees.resolve("com.acme:log:7.7"));

        assertEquals(404, e.status());
        assertEquals("com.acme:log:7.7 was not found in Maven Central. The library exists, and its newest release is 1.5.", e.getMessage());
    }

    @Test
    void reportsAMissingLibraryDeeperInTheTree() {
        TreeResult result = trees.resolve("com.acme:broken:1.0");

        assertTrue(result.notices().get(0).startsWith("com.acme:nowhere:9.9 was not found"), result.notices().toString());
    }

    /** A library whose own pom names one more repository, and that needs something no repository has. */
    private TreeResult resolveWithRepository(String url) {
        new TestRepository(folder.resolve("remote")).publish("com.acme:legacy:1.0",
                "<repositories><repository><id>old</id><url>" + url + "</url></repository></repositories>"
                        + dependencies(dep("com.acme:nowhere:9.9"), dep("com.acme:log:1.0")));
        return trees.resolve("com.acme:legacy:1.0");
    }

    @Test
    void goesOnWithoutAnUnsafeRepositoryThatALibraryNames() {
        TreeResult result = resolveWithRepository("http://old.example/repo");

        assertEquals(List.of("legacy-1.0.jar", "nowhere-9.9.jar", "log-1.0.jar"), files(result));
        assertEquals(List.of(
                "com.acme:nowhere:9.9 was not found in Maven Central, so anything it needs is not shown.",
                "A pom also names the repository http://old.example/repo. It was not asked, because plain http is not safe."), result.notices());
    }

    @Test
    void goesOnWithoutADeadRepositoryThatALibraryNames() {
        TreeResult result = resolveWithRepository("http://127.0.0.1:1/repo");

        assertEquals(List.of("legacy-1.0.jar", "nowhere-9.9.jar", "log-1.0.jar"), files(result));
        assertEquals(List.of(
                "com.acme:nowhere:9.9 was not found in Maven Central, so anything it needs is not shown.",
                "A pom also names the repository http://127.0.0.1:1/repo. It was asked in vain, because there was no usable answer."), result.notices());
    }

    @Test
    void marksTheLibraryThatIsMissing() {
        TreeResult result = trees.resolve("com.acme:broken:1.0");

        Node broken = result.tree().get(0);
        assertNull(broken.problem());
        assertEquals("missing", broken.children().get(0).problem());
        assertTrue(result.text().contains("com.acme:nowhere:jar:9.9:compile (not found, so what it needs is not shown)"), result.text());
    }

    @Test
    void saysNothingAboutAMissingVersionThatIsNotUsed() {
        new TestRepository(folder.resolve("remote")).publish("com.acme:dated:1.0", dependencies(dep("com.acme:log:0.1")));

        TreeResult result = trees.resolve(dep("com.acme:log:1.5") + dep("com.acme:dated:1.0"));

        assertEquals(List.of("log-1.5.jar", "dated-1.0.jar"), files(result));
        assertTrue(result.notices().stream().noneMatch(n -> n.contains("was not found")), result.notices().toString());
    }

    @Test
    void explainsAParentItCannotSee() {
        DepGuardException e = assertThrows(DepGuardException.class, () -> trees.resolve(
                "<project><modelVersion>4.0.0</modelVersion><parent><groupId>my.company</groupId><artifactId>base</artifactId>"
                        + "<version>5</version></parent><artifactId>x</artifactId></project>"));

        assertTrue(e.getMessage().startsWith("my.company:base:5 was not found"), e.getMessage());
    }

    @Test
    void explainsWhenTheRepositoryCannotBeReached() {
        DependencyTreeService offline = new DependencyTreeService("central=http://localhost:1/maven2", folder.resolve("empty"));

        DepGuardException e = assertThrows(DepGuardException.class, () -> offline.resolve("com.acme:web:1.0"));

        assertEquals(502, e.status());
        assertTrue(e.getMessage().startsWith("Couldn't reach Maven Central"), e.getMessage());
    }

    @Test
    void rejectsTextThatIsNotADependency() {
        assertEquals(400, assertThrows(DepGuardException.class, () -> trees.resolve("hello there")).status());
        assertEquals(400, assertThrows(DepGuardException.class, () -> trees.resolve("  ")).status());
        assertEquals(400, assertThrows(DepGuardException.class, () -> trees.resolve("<project><dependencies>")).status());
        assertEquals(400, assertThrows(DepGuardException.class, () -> trees.versions("../etc", "x")).status());
    }

    @Test
    void readsClassifiersInMavenAndGradleOrder() {
        new TestRepository(folder.resolve("remote")).publish("com.acme:native:1.0");

        assertEquals(List.of("native-1.0-linux.jar"), files(trees.resolve("com.acme:native:1.0:linux")));
        assertEquals(List.of("native-1.0-linux.jar"), files(trees.resolve("com.acme:native:jar:linux:1.0:runtime")));
        assertNull(trees.resolve("com.acme:native:1.0").tree().get(0).classifier());
    }
}
