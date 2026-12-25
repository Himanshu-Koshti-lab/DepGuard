package com.depguard;

import static com.depguard.TestRepository.dep;
import static com.depguard.TestRepository.dependencies;
import static com.depguard.TestRepository.managed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.depguard.fix.FixResult.Change;
import com.depguard.fix.Level;
import com.depguard.gradle.GradleFixResult;
import com.depguard.gradle.GradleFixer;
import com.depguard.gradle.GradleProject;
import com.depguard.gradle.GradleResult;
import com.depguard.gradle.GradleResult.Classpath;
import com.depguard.gradle.GradleService;
import com.depguard.gradle.GradleVersions;
import com.depguard.resolve.DepGuardException;
import com.depguard.resolve.DependencyTreeService;
import com.depguard.resolve.TreeResult;
import com.depguard.security.VulnerabilityService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GradleTest {

    @TempDir
    Path folder;

    private FakeOsv osv;
    private GradleService gradle;
    private GradleFixer fixer;

    @BeforeEach
    void setUp() throws Exception {
        TestRepository repository = new TestRepository(folder.resolve("remote"));
        for (String v : List.of("2.14.1", "2.15.0", "2.17.1")) {
            repository.publish("org.log.lib:log-api:" + v)
                    .publish("org.log.lib:log-core:" + v, dependencies(dep("org.log.lib:log-api:" + v)))
                    .publish("org.log.lib:log-bom:" + v, "<packaging>pom</packaging>",
                            managed(dep("org.log.lib:log-api:" + v), dep("org.log.lib:log-core:" + v)));
        }
        repository.publish("org.other:lang:3.0").publish("org.other:lang:3.5").publish("org.other:lang:4.0")
                .publish("org.other:text:1.0", dependencies(dep("org.other:lang:3.0")))
                .publish("org.other:web:1.0", dependencies(dep("org.other:lang:3.5"), dep("org.other:text:1.0", "<scope>runtime</scope>")));
        for (String v : List.of("3.0.0", "3.1.0")) {
            repository.publish("org.springframework.boot:spring-boot-dependencies:" + v, "<packaging>pom</packaging>",
                            "<properties><lang.version>" + (v.equals("3.0.0") ? "3.0" : "3.5") + "</lang.version></properties>",
                            managed(dep("org.springframework.boot:boot:" + v), dep("org.other:lang:${lang.version}"), dep("org.other:text:1.0")))
                    .publish("org.springframework.boot:boot:" + v, dependencies(dep("org.other:text:1.0")));
        }
        osv = new FakeOsv()
                .vulnerable("org.log.lib:log-core", "LOG-1", "CRITICAL", "2.0", "2.15.0")
                .vulnerable("org.log.lib:log-core", "LOG-2", "HIGH", "2.0", "2.17.0")
                .vulnerable("org.other:lang", "LANG-1", "MODERATE", "0", "3.4");
        DependencyTreeService repositories =
                new DependencyTreeService("central=" + folder.resolve("remote").toUri(), folder.resolve("local"));
        gradle = new GradleService(repositories);
        fixer = new GradleFixer(gradle, repositories, new VulnerabilityService(osv.address()));
    }

    @AfterEach
    void tearDown() {
        osv.close();
    }

    private static GradleProject build(String text) {
        return new GradleProject(text, null, null);
    }

    private static List<String> files(GradleResult result, String classpath) {
        return result.classpaths().stream().filter(c -> c.key().equals(classpath)).map(Classpath::jars).findFirst().orElseThrow()
                .stream().map(j -> j.file()).toList();
    }

    private List<String> runtime(GradleProject project) {
        return files(gradle.resolve(project), "runtimeClasspath");
    }

    // ---- Trees ----

    @Test
    void letsTheNewestVersionWin() {
        GradleResult result = gradle.resolve(build("""
                dependencies {
                    implementation 'org.other:lang:3.0' // the closest one, which would win in Maven
                    implementation 'org.other:web:1.0'
                }
                """));

        assertEquals(List.of("lang-3.5.jar", "web-1.0.jar", "text-1.0.jar"), files(result, "runtimeClasspath"));
        assertEquals("""
                runtimeClasspath
                +--- org.other:lang:3.0 -> 3.5
                \\--- org.other:web:1.0
                     +--- org.other:lang:3.5 (*)
                     \\--- org.other:text:1.0
                          \\--- org.other:lang:3.0 -> 3.5 (*)
                """, result.classpaths().get(0).text());
    }

    @Test
    void keepsClasspathsApart() {
        GradleResult result = gradle.resolve(build("""
                dependencies {
                    implementation("org.other:web:1.0")
                    compileOnly("org.log.lib:log-api:2.14.1")
                    testImplementation("org.log.lib:log-core:2.17.1")
                    annotationProcessor("org.other:lang:4.0")
                }
                """));

        assertEquals(List.of("Runtime", "Compile", "Tests", "Annotation processors"), result.classpaths().stream().map(Classpath::label).toList());
        assertEquals(List.of("web-1.0.jar", "lang-3.5.jar", "text-1.0.jar"), files(result, "runtimeClasspath"));
        // What web only needs to run is not there to compile with.
        assertEquals(List.of("web-1.0.jar", "lang-3.5.jar", "log-api-2.14.1.jar"), files(result, "compileClasspath"));
        assertTrue(files(result, "testRuntimeClasspath").contains("log-core-2.17.1.jar"));
        assertEquals(List.of("lang-4.0.jar"), files(result, "annotationProcessor"));
    }

    @Test
    void readsVersionsFromWhereverTheyAreKept() {
        GradleProject project = new GradleProject("""
                val textVersion: String by project
                val api = "2.15.0"
                extra["lang.version"] = "3.5"

                dependencies {
                    implementation("org.other:text:$textVersion")
                    implementation("org.other:lang:${extra["lang.version"]}")
                    implementation("org.log.lib", "log-api", api)
                    implementation(libs.web.one)
                    runtimeOnly(libs.bundles.logging)
                }
                """, "# mine\ntextVersion = 1.0\n", """
                [versions]
                log = "2.17.1"

                [libraries]
                web-one = "org.other:web:1.0"
                log-core = { module = "org.log.lib:log-core", version.ref = "log" }

                [bundles]
                logging = [
                    "log-core",
                ]
                """);

        assertEquals(List.of("text-1.0.jar", "lang-3.5.jar", "log-api-2.17.1.jar", "web-1.0.jar", "log-core-2.17.1.jar"), runtime(project));
        assertEquals(List.of(), gradle.resolve(project).notices());
    }

    @Test
    void understandsPlatformsConstraintsExclusionsAndForce() {
        assertEquals(List.of("log-core-2.15.0.jar", "log-api-2.15.0.jar"), runtime(build("""
                dependencies {
                    implementation platform('org.log.lib:log-bom:2.15.0')
                    implementation 'org.log.lib:log-core'
                }
                """)));
        assertEquals(List.of("text-1.0.jar", "lang-3.5.jar"), runtime(build("""
                dependencies {
                    implementation 'org.other:text:1.0'
                    constraints { implementation('org.other:lang:3.5') { because 'it is safer' } }
                }
                """)));
        assertEquals(List.of("text-1.0.jar"), runtime(build("""
                dependencies {
                    implementation('org.other:text:1.0') {
                        exclude group: 'org.other', module: 'lang'
                    }
                }
                """)));
        assertEquals(List.of("web-1.0.jar", "lang-3.0.jar", "text-1.0.jar"), runtime(build("""
                configurations.all { resolutionStrategy { force 'org.other:lang:3.0' } }
                dependencies { implementation 'org.other:web:1.0' }
                """)));
    }

    @Test
    void takesVersionsFromSpringBootsPlugin() {
        String text = """
                plugins {
                    id 'java'
                    id 'org.springframework.boot' version '3.0.0'
                    id 'io.spring.dependency-management' version '1.1.0'
                }
                dependencies {
                    implementation 'org.springframework.boot:boot'
                    implementation 'org.other:web:1.0'
                }
                """;

        // Spring's plugin sets lang to 3.0, although web asks for the newer 3.5.
        assertEquals(List.of("boot-3.0.0.jar", "text-1.0.jar", "web-1.0.jar", "lang-3.0.jar"), runtime(build(text)));
        assertTrue(runtime(build("ext['lang.version'] = '4.0'\n" + text)).contains("lang-4.0.jar"));
    }

    @Test
    void readsGradleMetadata() {
        TestRepository repository = new TestRepository(folder.resolve("remote"));
        String marker = "<!-- do_not_remove: published-with-gradle-metadata -->";
        repository.publish("org.mod:lib:1.0", marker, dependencies(dep("org.other:text:1.0")));
        repository.module("org.mod:lib:1.0", """
                {"formatVersion": "1.1", "variants": [
                  {"name": "apiElements", "attributes": {"org.gradle.category": "library", "org.gradle.usage": "java-api"},
                   "files": [{"name": "lib-1.0.jar"}]},
                  {"name": "runtimeElements", "attributes": {"org.gradle.category": "library", "org.gradle.usage": "java-runtime"},
                   "dependencies": [
                     {"group": "org.log.lib", "module": "log-core", "version": {"requires": "2.14.1"}},
                     {"group": "org.log.lib", "module": "log-bom", "version": {"requires": "2.15.0"}, "attributes": {"org.gradle.category": "platform"}}],
                   "files": [{"name": "lib-1.0.jar"}]}]}
                """);

        GradleResult result = gradle.resolve(build("dependencies { implementation 'org.mod:lib:1.0' }"));

        // The platform the library brings along raises log-core, and the pom is not used.
        assertEquals(List.of("lib-1.0.jar", "log-core-2.15.0.jar", "log-api-2.15.0.jar"), files(result, "runtimeClasspath"));
        assertEquals(List.of("lib-1.0.jar"), files(result, "compileClasspath"));
    }

    @Test
    void marksALibraryThatNoRepositoryHas() {
        GradleResult result = gradle.resolve(build("dependencies { implementation 'org.other:lang:9.9'; implementation 'org.other:text:1.0' }"));

        assertEquals(List.of("org.other:lang:9.9 was not found in Maven Central, so anything it needs is not shown."), result.notices());
        List<TreeResult.Node> tree = result.classpaths().get(0).tree();
        assertEquals("missing", tree.get(0).problem());
        assertNull(tree.get(1).problem());
    }

    @Test
    void saysWhatItCannotRead() {
        GradleResult result = gradle.resolve(build("""
                dependencies {
                    implementation project(':core')
                    implementation "org.other:lang:$nowhere"
                    implementation libs.something
                    implementation 'org.other:text:1.0'
                    implementation 'org.other:web'
                }
                """));

        String all = String.join("\n", result.notices());
        assertTrue(all.contains("another project of yours"), all);
        assertTrue(all.contains("Skipped \"org.other:lang:$nowhere\""), all);
        assertTrue(all.contains("Add your libs.versions.toml"), all);
        assertTrue(all.contains("No version was found for org.other:web, so its newest release, 1.0, is used."), all);
        assertTrue(assertThrows(DepGuardException.class, () -> gradle.resolve(build("plugins { id 'java' }"))).getMessage().startsWith("No dependencies found"));
        assertTrue(assertThrows(DepGuardException.class, () -> build("<project></project>")).getMessage().contains("Maven screen"));
    }

    @Test
    void ordersVersionsLikeGradle() {
        List<String> ordered = List.of("1.0-dev", "1.0-alpha", "1.0-beta", "1.0-rc", "1.0-SNAPSHOT", "1.0-final", "1.0", "1.0.1", "1.10", "2.0");
        for (int i = 0; i + 1 < ordered.size(); i++) {
            assertTrue(GradleVersions.compare(ordered.get(i), ordered.get(i + 1)) < 0, ordered.get(i) + " and " + ordered.get(i + 1));
        }
    }

    // ---- Fixing ----

    private static final String GROOVY = """
            plugins {
                id 'java' // <- keep
            }

            dependencies {
                implementation 'org.log.lib:log-core:2.14.1' // old
                implementation 'org.other:text:1.0'
            }
            """;

    @Test
    void changesVersionsInPlaceAndAddsOnlyWhatIsMissing() {
        GradleFixResult result = fixer.fix(build(GROOVY), Level.MINOR);

        assertEquals("""
                plugins {
                    id 'java' // <- keep
                }

                dependencies {
                    implementation 'org.log.lib:log-core:2.17.1' // old
                    implementation 'org.other:text:1.0'
                    constraints {
                        implementation('org.other:lang:3.5')
                    }
                }
                """, result.files().build());
        assertEquals(List.of(new Change("version", "org.log.lib:log-core", "2.14.1", "2.17.1", "minor", null),
                new Change("added", "org.other:lang", "3.0", "3.5", "minor", null)), result.changes());
        assertEquals(3, result.before());
        assertEquals(List.of(), result.remaining());
        assertEquals(List.of("log-core-2.17.1.jar", "text-1.0.jar", "log-api-2.17.1.jar", "lang-3.5.jar").stream().sorted().toList(),
                runtime(result.files()).stream().sorted().toList());
    }

    @Test
    void staysWithinTheLimit() {
        GradleFixResult patch = fixer.fix(build(GROOVY), Level.PATCH);

        assertEquals(GROOVY, patch.files().build());
        assertEquals(List.of("limit", "limit"), patch.remaining().stream().map(l -> l.reason()).toList());
        assertEquals("minor", patch.remaining().get(0).needs());
    }

    @Test
    void changesPropertiesAndTheCatalog() {
        GradleProject project = new GradleProject("""
                dependencies {
                    implementation("org.log.lib:log-core:$logVersion")
                    implementation("org.log.lib:log-api:$logVersion")
                    implementation(libs.lang)
                }
                """, "logVersion=2.14.1\nother=1\n", """
                [versions]
                lang = "3.0" # shared
                [libraries]
                lang = { module = "org.other:lang", version.ref = "lang" }
                """);

        GradleFixResult result = fixer.fix(project, Level.MINOR);

        assertEquals(project.build(), result.files().build());
        assertEquals("logVersion=2.17.1\nother=1\n", result.files().properties());
        assertEquals(project.catalog().replace("\"3.0\"", "\"3.5\""), result.files().catalog());
        assertEquals(List.of("lang", "logVersion"), result.changes().stream().map(Change::name).sorted().toList());
    }

    @Test
    void leavesAValueAloneThatOtherThingsUse() {
        String text = """
                def shared = '3.0'
                version = shared
                dependencies {
                    implementation 'org.other:lang:' + shared
                    implementation "org.other:lang:${shared}:docs"
                }
                """;

        GradleFixResult result = fixer.fix(build(text), Level.MINOR);

        assertEquals(text.replace("lang:' + shared", "lang:' + '3.5'").replace("${shared}", "3.5"), result.files().build());
    }

    @Test
    void movesAPlatformAndSpringBootAsAWhole() {
        GradleFixResult platform = fixer.fix(build("""
                dependencies {
                    implementation(platform("org.log.lib:log-bom:2.14.1"))
                    implementation("org.log.lib:log-core")
                }
                """), Level.MINOR);
        assertTrue(platform.files().build().contains("log-bom:2.17.1"), platform.files().build());
        assertEquals("bom", platform.changes().get(0).where());

        osv.vulnerable("org.springframework.boot:boot", "BOOT-1", "HIGH", "0", "3.1.0");
        String spring = """
                plugins {
                    id("org.springframework.boot") version "3.0.0"
                    id("io.spring.dependency-management") version "1.1.0"
                }
                dependencies {
                    implementation("org.springframework.boot:boot")
                }
                """;
        GradleFixResult boot = fixer.fix(build(spring), Level.MINOR);
        // The new Spring Boot also brings a fixed lang, so nothing else has to change.
        assertEquals(spring.replace("3.0.0", "3.1.0"), boot.files().build());
        assertEquals("plugin", boot.changes().get(0).where());
    }

    @Test
    void addsToSpringsOwnBlockWhenItSetsTheVersions() {
        String spring = """
                plugins {
                    id 'org.springframework.boot' version '3.0.0'
                    id 'io.spring.dependency-management' version '1.1.0'
                }
                dependencies {
                    implementation 'org.springframework.boot:boot'
                }
                """;

        GradleFixResult result = fixer.fix(build(spring), Level.MINOR);

        // A constraint would lose against Spring's plugin.
        assertEquals(spring + """

                dependencyManagement {
                    dependencies {
                        dependency('org.other:lang:3.5')
                    }
                }
                """, result.files().build());
        assertEquals(List.of(), result.remaining());
    }

    @Test
    void saysWhenSomethingPinsAVersion() {
        String text = """
                dependencies {
                    implementation enforcedPlatform('org.pin:bom:1.0')
                    implementation 'org.other:text:1.0'
                }
                """;
        new TestRepository(folder.resolve("remote")).publish("org.pin:bom:1.0", "<packaging>pom</packaging>", managed(dep("org.other:lang:3.0")));

        GradleFixResult result = fixer.fix(build(text), Level.MAJOR);

        assertEquals(text, result.files().build());
        assertEquals("pinned", result.remaining().get(0).reason());
    }
}
