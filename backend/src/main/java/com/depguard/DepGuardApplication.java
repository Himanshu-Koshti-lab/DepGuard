package com.depguard;

import com.depguard.fix.PomFixer;
import com.depguard.gradle.GradleFixer;
import com.depguard.gradle.GradleService;
import com.depguard.repository.RepositoryCheck;
import com.depguard.repository.RepositoryStore;
import com.depguard.resolve.DependencyTreeService;
import com.depguard.search.LibrarySearch;
import com.depguard.security.VulnerabilityService;
import java.net.URI;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class DepGuardApplication {

    public static void main(String[] args) {
        SpringApplication.run(DepGuardApplication.class, args);
    }

    @Bean
    RepositoryStore repositoryStore(
            @Value("${depguard.repositories}") String builtIn, @Value("${depguard.home}") String folder) {
        return new RepositoryStore(builtIn, Path.of(folder));
    }

    @Bean
    RepositoryCheck repositoryCheck() {
        return new RepositoryCheck();
    }

    @Bean
    DependencyTreeService dependencyTreeService(
            RepositoryStore store,
            RepositoryCheck check,
            @Value("${depguard.local-repository}") String localRepository) {
        return new DependencyTreeService(store::enabled, check, Path.of(localRepository));
    }

    @Bean
    GradleService gradleService(DependencyTreeService repositories) {
        return new GradleService(repositories);
    }

    @Bean
    GradleFixer gradleFixer(
            GradleService gradle, DependencyTreeService repositories, VulnerabilityService vulnerabilities) {
        return new GradleFixer(gradle, repositories, vulnerabilities);
    }

    @Bean
    LibrarySearch librarySearch(@Value("${depguard.search-url}") String searchUrl) {
        return new LibrarySearch(URI.create(searchUrl));
    }

    @Bean
    VulnerabilityService vulnerabilityService(@Value("${depguard.vulnerability-url}") String vulnerabilityUrl) {
        return new VulnerabilityService(URI.create(vulnerabilityUrl));
    }

    @Bean
    PomFixer pomFixer(DependencyTreeService trees, VulnerabilityService vulnerabilities) {
        return new PomFixer(trees, vulnerabilities);
    }
}
