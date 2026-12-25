package com.depguard;

import static com.depguard.TestRepository.dep;
import static com.depguard.TestRepository.dependencies;
import static com.depguard.TestRepository.managed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.depguard.fix.FixResult;
import com.depguard.fix.FixResult.Change;
import com.depguard.fix.Level;
import com.depguard.fix.PomFixer;
import com.depguard.resolve.DepGuardException;
import com.depguard.resolve.DependencyTreeService;
import com.depguard.security.VulnerabilityService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PomFixerTest {

    @TempDir
    Path folder;

    private FakeOsv osv;
    private DependencyTreeService trees;
    private PomFixer fixer;

    @BeforeEach
    void setUp() throws Exception {
        TestRepository repository = new TestRepository(folder.resolve("remote"));
        for (String v : List.of("2.14.1", "2.15.0", "2.17.1")) {
            repository.publish("org.log.lib:log-api:" + v)
                    .publish("org.log.lib:log-core:" + v, dependencies(dep("org.log.lib:log-api:" + v)))
                    .publish("org.log.lib:log-bom:" + v, "<packaging>pom</packaging>",
                            managed(dep("org.log.lib:log-api:" + v), dep("org.log.lib:log-core:" + v)));
        }
        repository.publish("org.other:text:1.0", dependencies(dep("org.other:lang:3.0")))
                .publish("org.other:lang:3.0").publish("org.other:lang:3.5").publish("org.other:lang:4.0")
                .publish("org.other:starter:1.0", dependencies(dep("org.log.lib:log-core:2.14.1"), dep("org.log.lib:log-api:2.14.1")));
        for (String v : List.of("3.0", "3.1")) {
            repository.publish("org.boot:boot-core:" + v)
                    .publish("org.boot:boot-parent:" + v, "<packaging>pom</packaging>",
                            managed(dep("org.boot:boot-core:" + v), dep("org.other:lang:" + (v.equals("3.0") ? "3.0" : "3.5"))));
        }
        osv = new FakeOsv()
                .vulnerable("org.log.lib:log-core", "LOG-1", "CRITICAL", "2.0", "2.15.0")
                .vulnerable("org.log.lib:log-core", "LOG-2", "HIGH", "2.0", "2.17.0")
                .vulnerable("org.other:lang", "LANG-1", "MODERATE", "0", "3.4");
        trees = new DependencyTreeService("central=" + folder.resolve("remote").toUri(), folder.resolve("local"));
        fixer = new PomFixer(trees, new VulnerabilityService(osv.address()));
    }

    @AfterEach
    void tearDown() {
        osv.close();
    }

    private List<String> jars(String pom) {
        return trees.resolve(pom).jars().stream().map(j -> j.file()).toList();
    }

    @Test
    void changesOneNumberAndLeavesTheRestOfTheFileAlone() {
        String pom = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!-- the shop -->
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>me</groupId><artifactId>shop</artifactId>
                    <version>1</version>

                    <dependencies>
                        <!-- logging, <version>2.14.1</version> on purpose -->
                        <dependency>
                            <groupId>org.log.lib</groupId>
                            <artifactId>log-core</artifactId>
                            <version>2.14.1</version> <!-- old -->
                        </dependency>
                    </dependencies>
                </project>
                """;

        FixResult result = fixer.fix(pom, Level.MAJOR);

        assertEquals(pom.replace("<version>2.14.1</version> <!-- old", "<version>2.17.1</version> <!-- old"), result.pom());
        assertEquals(List.of(new Change("version", "org.log.lib:log-core", "2.14.1", "2.17.1", "minor", null)), result.changes());
        assertEquals(2, result.before());
        assertEquals(List.of(), result.remaining());
    }

    @Test
    void addsADependencyManagementEntryForAJarThatComesInThroughAnother() {
        String pom = """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>me</groupId>
                  <artifactId>shop</artifactId>
                  <version>1</version>

                  <dependencies>
                    <dependency>
                      <groupId>org.other</groupId>
                      <artifactId>text</artifactId>
                      <version>1.0</version>
                    </dependency>
                  </dependencies>
                </project>
                """;

        FixResult result = fixer.fix(pom, Level.MAJOR);

        String added = """
                  <dependencyManagement>
                    <dependencies>
                      <dependency>
                        <groupId>org.other</groupId>
                        <artifactId>lang</artifactId>
                        <version>3.5</version>
                      </dependency>
                    </dependencies>
                  </dependencyManagement>
                """;
        assertEquals(pom.replace("  <dependencies>", added + "\n  <dependencies>"), result.pom());
        assertEquals("added", result.changes().get(0).where());
        assertEquals(List.of("text-1.0.jar", "lang-3.5.jar"), jars(result.pom()));
    }

    @Test
    void movesJarsThatAreReleasedTogether() {
        FixResult result = fixer.fix(project(dependencies(dep("org.other:starter:1.0"))), Level.MAJOR);

        assertEquals(List.of("starter-1.0.jar", "log-core-2.17.1.jar", "log-api-2.17.1.jar"), jars(result.pom()));
        assertEquals("log-core", result.changes().get(1).follows());
    }

    @Test
    void raisesARelatedVersionInTheFileBeforeAddingAnything() {
        for (String v : List.of("2.14.1", "2.17.1")) {
            new TestRepository(folder.resolve("remote"))
                    .publish("org.log.lib:log-extra:" + v, dependencies(dep("org.log.lib:log-core:" + v)));
        }
        String pom = project(dependencies(dep("org.log.lib:log-extra:2.14.1")));

        FixResult result = fixer.fix(pom, Level.MINOR);

        assertEquals(pom.replace("2.14.1", "2.17.1"), result.pom());
        assertEquals(List.of(new Change("version", "org.log.lib:log-extra", "2.14.1", "2.17.1", "minor", "log-core")), result.changes());
        assertEquals(List.of(), result.remaining());
    }

    @Test
    void changesAPropertyWhenOnlyOneFamilyUsesIt() {
        String pom = project("<properties><log.version>2.14.1</log.version></properties>",
                dependencies(dep("org.log.lib:log-core:${log.version}"), dep("org.log.lib:log-api:${log.version}")));

        FixResult result = fixer.fix(pom, Level.MAJOR);

        assertEquals(pom.replace(">2.14.1<", ">2.17.1<"), result.pom());
        assertEquals("property", result.changes().get(0).where());
        assertEquals("log.version", result.changes().get(0).name());
    }

    @Test
    void leavesASharedPropertyAlone() {
        String pom = project("<properties><all.version>3.0</all.version></properties>",
                dependencies(dep("org.other:lang:${all.version}"), dep("org.boot:boot-core:${all.version}")));

        FixResult result = fixer.fix(pom, Level.MAJOR);

        assertTrue(result.pom().contains("<all.version>3.0</all.version>"), result.pom());
        assertEquals(List.of("lang-3.5.jar", "boot-core-3.0.jar"), jars(result.pom()));
    }

    @Test
    void movesTheParentWhenTheVulnerableJarBelongsToIt() {
        osv.vulnerable("org.boot:boot-core", "BOOT-1", "HIGH", "0", "3.1");
        String pom = "<project><modelVersion>4.0.0</modelVersion><parent><groupId>org.boot</groupId><artifactId>boot-parent</artifactId>"
                + "<version>3.0</version></parent><artifactId>shop</artifactId>"
                + dependencies(dep("org.boot:boot-core"), dep("org.other:lang")) + "</project>";

        FixResult result = fixer.fix(pom, Level.MAJOR);

        // The new parent also brings a fixed lang, so nothing else has to change.
        assertEquals(pom.replace("<version>3.0</version>", "<version>3.1</version>"), result.pom());
        assertEquals("parent", result.changes().get(0).where());
        assertEquals(List.of(), result.remaining());
    }

    @Test
    void movesAnImportedBom() {
        String pom = project(managed(dep("org.log.lib:log-bom:2.14.1", "<type>pom</type><scope>import</scope>")),
                dependencies(dep("org.log.lib:log-core")));

        FixResult result = fixer.fix(pom, Level.MAJOR);

        assertEquals(pom.replace("2.14.1", "2.17.1"), result.pom());
        assertEquals("bom", result.changes().get(0).where());
        assertEquals(List.of("log-core-2.17.1.jar", "log-api-2.17.1.jar"), jars(result.pom()));
    }

    @Test
    void fixesWhatItCanAndSaysWhatIsLeft() {
        osv.vulnerable("org.log.lib:log-core", "LOG-3", "LOW", "0", null);

        FixResult result = fixer.fix(project(dependencies(dep("org.log.lib:log-core:2.14.1"))), Level.MAJOR);

        assertEquals(3, result.before());
        assertEquals(1, result.remaining().size());
        assertEquals("no-fix", result.remaining().get(0).reason());
        assertEquals("2.17.1", result.remaining().get(0).jar().version());
        assertEquals("LOG-3", result.remaining().get(0).jar().vulnerabilities().get(0).name());
        assertNull(result.remaining().get(0).to());
    }

    @Test
    void takesTheNextReleaseWhenTheFixWasNeverPublished() {
        osv.vulnerable("org.other:lang", "LANG-2", "HIGH", "0", "3.9");

        Change change = fixer.fix(project(dependencies(dep("org.other:lang:3.0"))), Level.MAJOR).changes().get(0);

        // 3.9 was never published, so the next release after it is used.
        assertEquals("4.0", change.to());
        assertEquals("major", change.level());
    }

    @Test
    void staysWithinTheSizeOfUpdateAllowed() {
        osv.vulnerable("org.other:lang", "LANG-2", "HIGH", "0", "4.0");
        String pom = project(dependencies(dep("org.other:lang:3.0"), dep("org.log.lib:log-core:2.14.1")));

        FixResult patch = fixer.fix(pom, Level.PATCH);
        FixResult minor = fixer.fix(pom, Level.MINOR);
        FixResult major = fixer.fix(pom, Level.MAJOR);

        assertEquals(pom, patch.pom());
        assertEquals(List.of("limit", "limit"), patch.remaining().stream().map(l -> l.reason()).toList());
        // 3.5 fixes one of the two problems of lang without a major step. The other one needs 4.0.
        assertEquals(List.of("lang-3.5.jar", "log-core-2.17.1.jar", "log-api-2.17.1.jar"), jars(minor.pom()));
        assertEquals(1, minor.remaining().size());
        assertEquals("limit", minor.remaining().get(0).reason());
        assertEquals("4.0", minor.remaining().get(0).to());
        assertEquals("major", minor.remaining().get(0).needs());
        assertEquals(List.of("lang-4.0.jar", "log-core-2.17.1.jar", "log-api-2.17.1.jar"), jars(major.pom()));
        assertEquals(List.of(), major.remaining());
    }

    @Test
    void holdsBackOnlyTheMoveThatMakesThingsWorse() {
        new TestRepository(folder.resolve("remote"))
                .publish("org.trap:box:1.0")
                .publish("org.trap:box:1.1", dependencies(dep("org.trap:snake:1.0")))
                .publish("org.trap:snake:1.0");
        osv.vulnerable("org.trap:box", "BOX-1", "LOW", "0", "1.1").vulnerable("org.trap:snake", "SNAKE-1", "CRITICAL", "0", null);

        FixResult result = fixer.fix(project(dependencies(dep("org.trap:box:1.0"), dep("org.other:lang:3.0"))), Level.MAJOR);

        assertEquals(List.of("box-1.0.jar", "lang-3.5.jar"), jars(result.pom()));
        assertEquals("worse", result.remaining().get(0).reason());
        assertEquals("1.1", result.remaining().get(0).to());
    }

    @Test
    void keepsTheRestOfTheTreeWithinTheLimitToo() {
        new TestRepository(folder.resolve("remote"))
                .publish("org.app:client:1.0", dependencies(dep("org.other:lang:3.5")))
                .publish("org.app:client:1.1", dependencies(dep("org.other:lang:4.0")));
        osv.vulnerable("org.app:client", "CLIENT-1", "HIGH", "0", "1.1");
        String pom = project(dependencies(dep("org.app:client:1.0"), dep("org.log.lib:log-core:2.14.1")));

        FixResult minor = fixer.fix(pom, Level.MINOR);

        // client 1.1 is a minor step itself, but it would move lang from 3.5 to 4.0.
        assertEquals(List.of("client-1.0.jar", "lang-3.5.jar", "log-core-2.17.1.jar", "log-api-2.17.1.jar"), jars(minor.pom()));
        assertEquals("side-effect", minor.remaining().get(0).reason());
        assertEquals(new Change("tree", "org.other:lang", "3.5", "4.0", "major", null), minor.remaining().get(0).also());
        assertEquals(List.of(), fixer.fix(pom, Level.MAJOR).remaining());
    }

    @Test
    void knowsHowBigAStepIs() {
        assertEquals("minor", fixer.fix(project(dependencies(dep("org.other:lang:3.0"))), Level.of(null)).limit());
        assertEquals(400, assertThrows(DepGuardException.class, () -> Level.of("huge")).status());
    }

    @Test
    void returnsACleanFileUnchanged() {
        String pom = project(dependencies(dep("org.other:lang:4.0")));

        FixResult result = fixer.fix(pom, Level.MAJOR);

        assertEquals(pom, result.pom());
        assertEquals(0, result.before());
        assertEquals(List.of(), result.changes());
    }

    @Test
    void keepsWindowsLineEndings() {
        String pom = project("\r\n  ", dependencies("\r\n    " + dep("org.other:text:1.0") + "\r\n  "), "\r\n");

        String fixed = fixer.fix(pom, Level.MAJOR).pom();

        assertTrue(!fixed.replace("\r\n", "").contains("\n"), fixed);
        assertEquals(List.of("text-1.0.jar", "lang-3.5.jar"), jars(fixed));
    }

    @Test
    void refusesWhenItCannotCheckOrHasNoWholeFile() {
        assertEquals(400, assertThrows(DepGuardException.class, () -> fixer.fix("org.other:lang:3.0", Level.MINOR)).status());
        osv.goDown();
        assertEquals(502, assertThrows(DepGuardException.class,
                () -> fixer.fix(project(dependencies(dep("org.other:lang:3.0"))), Level.MINOR)).status());
    }

    private static String project(String... body) {
        return "<project><modelVersion>4.0.0</modelVersion><groupId>me</groupId><artifactId>shop</artifactId><version>1</version>"
                + String.join("", body) + "</project>";
    }
}
