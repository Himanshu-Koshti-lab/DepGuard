package com.depguard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.depguard.repository.RepositorySetting;
import com.depguard.repository.RepositoryStore;
import com.depguard.repository.RepositoryStore.Edit;
import com.depguard.repository.RepositoryStore.View;
import com.depguard.resolve.DepGuardException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RepositoryStoreTest {

    private static final String BUILT_IN = "central=https://repo.maven.apache.org/maven2,google=https://maven.google.com";
    private static final Edit CENTRAL = new Edit("central", null, null, true, null, null);
    private static final Edit CENTRAL_OFF = new Edit("central", null, null, false, null, null);
    private static final Edit NEXUS =
            new Edit(null, "Company Nexus", " https://nexus.example.com/repository/maven-public/ ", true, "ada", "secret");

    @TempDir
    Path folder;

    private RepositoryStore open() {
        return new RepositoryStore(BUILT_IN, folder);
    }

    private static String problem(RepositoryStore store, Edit edit) {
        return assertThrows(DepGuardException.class, () -> store.replace(List.of(edit, CENTRAL))).getMessage();
    }

    @Test
    void startsWithTheBuiltInOnes() {
        assertEquals(List.of("Maven Central", "Google's Maven repository"), open().all().stream().map(View::name).toList());
    }

    @Test
    void remembersTheListAfterARestart() {
        open().replace(List.of(NEXUS, CENTRAL_OFF));

        RepositoryStore store = open();

        assertEquals(new View("company-nexus", "Company Nexus", "https://nexus.example.com/repository/maven-public", true, false, "ada", true),
                store.all().get(0));
        // Built-in ones that were left out are kept, but off.
        assertEquals(List.of("company-nexus", "central", "google"), store.all().stream().map(View::id).toList());
        assertEquals(List.of("company-nexus"), store.enabled().stream().map(RepositorySetting::id).toList());
        assertEquals("secret", store.enabled().get(0).password());
    }

    @Test
    void bringsAlongTheListFromJarTree() throws Exception {
        Path before = folder.resolve(".jar-tree");
        Path after = folder.resolve(".depguard");
        new RepositoryStore(BUILT_IN, before).replace(List.of(NEXUS, CENTRAL_OFF));

        RepositoryStore store = new RepositoryStore(BUILT_IN, after);

        assertEquals(List.of("company-nexus"), store.enabled().stream().map(RepositorySetting::id).toList());
        assertEquals("secret", store.enabled().get(0).password());
        // The password must not stay behind in a second file.
        assertFalse(Files.exists(before.resolve("repositories.json")));
        assertTrue(Files.exists(after.resolve("repositories.json")));
    }

    @Test
    void prefersItsOwnListToTheOneFromJarTree() {
        new RepositoryStore(BUILT_IN, folder.resolve(".depguard")).replace(List.of(CENTRAL));
        new RepositoryStore(BUILT_IN, folder.resolve(".jar-tree")).replace(List.of(NEXUS, CENTRAL_OFF));

        RepositoryStore store = new RepositoryStore(BUILT_IN, folder.resolve(".depguard"));

        assertEquals(List.of("central"), store.enabled().stream().map(RepositorySetting::id).toList());
    }

    @Test
    void keepsThePasswordToItself() throws Exception {
        RepositoryStore store = open();
        store.replace(List.of(NEXUS, CENTRAL));

        assertTrue(!store.all().toString().contains("secret"));
        assertTrue(!store.enabled().toString().contains("secret"));
        if (folder.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(folder.resolve("repositories.json"))));
        }
    }

    @Test
    void usesASavedPasswordOnlyForTheSameServer() {
        RepositoryStore store = open();
        store.replace(List.of(NEXUS, CENTRAL));

        store.replace(List.of(new Edit("company-nexus", "Nexus", "https://nexus.example.com/repository/other", true, "ada", null), CENTRAL));
        assertEquals("secret", store.enabled().get(0).password());

        assertTrue(problem(store, new Edit("company-nexus", "Nexus", "https://evil.example.com/x", true, "ada", null)).startsWith("Enter the password again"));
        assertTrue(problem(store, new Edit("company-nexus", "Nexus", "http://nexus.example.com/x", true, "ada", null)).startsWith("Enter the password again"));
        assertEquals("secret", store.enabled().get(0).password());
    }

    @Test
    void forgetsTheLoginWhenTheUserNameIsRemoved() {
        RepositoryStore store = open();
        store.replace(List.of(NEXUS, CENTRAL));

        store.replace(List.of(new Edit("company-nexus", "Nexus", "https://nexus.example.com/x", true, "", null), CENTRAL));

        assertTrue(!store.enabled().get(0).hasLogin());
        assertEquals(false, store.all().get(0).hasPassword());
    }

    @Test
    void explainsWhatIsWrongWithAnAddress() {
        RepositoryStore store = open();

        assertTrue(problem(store, new Edit(null, "", "https://a.b/c", true, null, null)).contains("name"));
        assertTrue(problem(store, new Edit(null, "N", "nexus.example.com/repository", true, null, null)).contains("https://"));
        assertTrue(problem(store, new Edit(null, "N", "file:///etc", true, null, null)).contains("https://"));
        assertTrue(problem(store, new Edit(null, "N", "https://ada:secret@nexus.example.com/x", true, null, null)).contains("own fields"));
        assertTrue(problem(store, new Edit(null, "N", "https://nexus.example.com/#browse/browse:maven", true, null, null)).contains("web page"));
    }

    @Test
    void needsAtLeastOneRepository() {
        assertEquals(400, assertThrows(DepGuardException.class, () -> open().replace(List.of(CENTRAL_OFF))).status());
    }

    @Test
    void givesEachNewRepositoryItsOwnId() {
        Edit second = new Edit(null, "Company Nexus", "https://other.example.com/x", true, null, null);
        Edit fake = new Edit(null, "Central", "https://third.example.com/x", true, null, null);

        assertEquals(List.of("company-nexus", "company-nexus-2", "central-2", "central", "google"),
                open().replace(List.of(NEXUS, second, fake, CENTRAL)).stream().map(View::id).toList());
    }

    @Test
    void startsFreshWhenTheFileIsDamaged() throws Exception {
        Files.writeString(folder.resolve("repositories.json"), "{ not json");

        assertEquals(2, open().all().size());
        assertTrue(Files.exists(folder.resolve("repositories.damaged.json")));
    }
}
