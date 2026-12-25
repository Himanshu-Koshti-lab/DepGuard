package com.depguard;

import static com.depguard.TestRepository.dep;
import static com.depguard.TestRepository.dependencies;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.depguard.repository.RepositoryCheck;
import com.depguard.repository.RepositoryCheck.Status;
import com.depguard.repository.RepositorySetting;
import com.depguard.resolve.DepGuardException;
import com.depguard.resolve.DependencyTreeService;
import com.depguard.resolve.TreeResult;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Looks jars up in a company repository next to, or instead of, Maven Central. */
class OwnRepositoryTest {

    private static final String LOGIN = "ada:secret";

    @TempDir
    Path folder;

    private final List<FakeRepository> servers = new ArrayList<>();
    private final RepositoryCheck check = new RepositoryCheck();
    private FakeRepository company;
    private FakeRepository central;

    @BeforeEach
    void start() throws Exception {
        new TestRepository(folder.resolve("company"))
                .publish("com.company:billing:1.0", dependencies(dep("com.company:core:1.0"), dep("org.open:json:1.0")))
                .publish("com.company:core:1.0");
        new TestRepository(folder.resolve("central")).publish("org.open:json:1.0").publish("org.open:json:1.1");
        company = serve("company", LOGIN, 401);
        central = serve("central", null, 0);
    }

    @AfterEach
    void stop() {
        servers.forEach(FakeRepository::close);
    }

    private FakeRepository serve(String name, String login, int refusal) throws IOException {
        FakeRepository server = new FakeRepository(folder.resolve(name), login, refusal);
        servers.add(server);
        return server;
    }

    private static RepositorySetting own(String url, String username, String password) {
        return new RepositorySetting("company", "Company Nexus", url, true, username, password);
    }

    private RepositorySetting publicOne() {
        return new RepositorySetting("central", "Maven Central", central.url(), true, null, null);
    }

    private DependencyTreeService trees(RepositorySetting... repositories) {
        return new DependencyTreeService(() -> List.of(repositories), check, folder.resolve("local"));
    }

    private static List<String> files(TreeResult result) {
        return result.jars().stream().map(j -> j.file()).toList();
    }

    @Test
    void findsPrivateAndPublicJarsTogether() {
        TreeResult result = trees(own(company.url(), "ada", "secret"), publicOne()).resolve("com.company:billing:1.0");

        assertEquals(List.of("billing-1.0.jar", "core-1.0.jar", "json-1.0.jar"), files(result));
        assertEquals(List.of(), result.notices());
    }

    @Test
    void neverSendsTheLoginToAnotherServer() {
        trees(own(company.url(), "ada", "secret"), publicOne()).resolve("com.company:billing:1.0");

        assertTrue(!company.logins.isEmpty());
        assertEquals(List.of(), central.logins);
    }

    @Test
    void keepsTheLoginFromAPomThatPretendsToBeTheCompany() throws Exception {
        FakeRepository stranger = serve("stranger", null, 0);
        String pom = "<project><modelVersion>4.0.0</modelVersion><groupId>me</groupId><artifactId>shop</artifactId><version>1</version>"
                + "<repositories><repository><id>company</id><url>" + stranger.url() + "</url></repository></repositories>"
                + dependencies(dep("com.company:core:1.0")) + "</project>";

        TreeResult result = trees(own(company.url(), "ada", "secret")).resolve(pom);

        assertEquals(List.of("core-1.0.jar"), files(result));
        assertEquals(List.of(), stranger.logins);
    }

    @Test
    void worksWithServersThatHideWhatNeedsALogin() throws Exception {
        FakeRepository hiding = serve("company", LOGIN, 404);

        TreeResult result = trees(own(hiding.url(), "ada", "secret")).resolve("com.company:core:1.0");

        assertEquals(List.of("core-1.0.jar"), files(result));
    }

    @Test
    void usesOnlyTheCompanyRepositoryWhenCentralIsOff() {
        TreeResult result = trees(own(company.url(), "ada", "secret")).resolve("com.company:billing:1.0");

        // json is only on Central. Going there anyway would find it, or fail without internet.
        assertEquals(List.of("org.open:json:1.0 was not found in Company Nexus, so anything it needs is not shown."), result.notices());
        assertEquals(List.of(), central.paths);
        assertTrue(company.paths.contains("/org/open/json/1.0/json-1.0.pom"));
    }

    @Test
    void saysWhenTheLoginIsWrongOrMissing() {
        DepGuardException wrong = assertThrows(DepGuardException.class,
                () -> trees(own(company.url(), "ada", "guess")).resolve("com.company:core:1.0"));
        DepGuardException missing = assertThrows(DepGuardException.class,
                () -> trees(own(company.url(), null, null)).versions("com.company", "core"));

        assertEquals("Company Nexus refused the login. Check the user name and password. You can change it under Repositories.", wrong.getMessage());
        assertEquals("Company Nexus needs a login. You can change it under Repositories.", missing.getMessage());
    }

    @Test
    void skipsARepositoryThatDoesNotAnswer() {
        TreeResult result = trees(own("http://127.0.0.1:1/repository/maven", "ada", "secret"), publicOne()).resolve("org.open:json:1.0");

        assertEquals(List.of("json-1.0.jar"), files(result));
        assertTrue(result.notices().get(0).startsWith("Company Nexus didn't answer."), result.notices().toString());
    }

    @Test
    void picksUpAChangedListRightAway() {
        List<RepositorySetting> list = new ArrayList<>(List.of(publicOne()));
        DependencyTreeService trees = new DependencyTreeService(() -> List.copyOf(list), check, folder.resolve("local"));
        assertThrows(DepGuardException.class, () -> trees.resolve("com.company:core:1.0"));

        list.add(0, own(company.url(), "ada", "secret"));

        assertEquals(List.of("core-1.0.jar"), files(trees.resolve("com.company:core:1.0")));
    }

    @Test
    void looksInAllRepositoriesForVersions() {
        new TestRepository(folder.resolve("company")).publish("org.open:json:1.1-company");

        assertEquals(List.of("1.1-company", "1.1", "1.0"),
                trees(own(company.url(), "ada", "secret"), publicOne()).versions("org.open", "json").versions());
    }

    @Test
    void checksARepositoryAgainWhenAsked() {
        assertEquals(Status.OK, check.checkNow(own(company.url(), "ada", "secret")));
        assertEquals(Status.LOGIN_REFUSED, check.checkNow(own(company.url(), "ada", "guess")));
        company.close();
        assertEquals(Status.NO_ANSWER, check.checkNow(own(company.url(), "ada", "secret")));
    }
}
