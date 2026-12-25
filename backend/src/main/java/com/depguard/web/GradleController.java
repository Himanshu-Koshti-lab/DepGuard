package com.depguard.web;

import com.depguard.fix.Level;
import com.depguard.gradle.GradleFixResult;
import com.depguard.gradle.GradleFixer;
import com.depguard.gradle.GradleProject;
import com.depguard.gradle.GradleResult;
import com.depguard.gradle.GradleService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/gradle")
public class GradleController {

    /**
     * @param build      build.gradle or build.gradle.kts
     * @param properties gradle.properties, may be left out
     * @param catalog    libs.versions.toml, may be left out
     * @param limit      only for fixing: patch, minor or major. Minor if left out
     */
    public record GradleRequest(String build, String properties, String catalog, String limit) {
        GradleProject project() {
            return new GradleProject(build, properties, catalog);
        }
    }

    private final GradleService gradle;
    private final GradleFixer fixer;

    public GradleController(GradleService gradle, GradleFixer fixer) {
        this.gradle = gradle;
        this.fixer = fixer;
    }

    /** Works out the tree of each classpath of a Gradle project. */
    @PostMapping("/tree")
    public GradleResult tree(@RequestBody GradleRequest request) {
        return gradle.resolve(request.project());
    }

    /** Returns the project's files with versions changed so that known vulnerabilities go away. */
    @PostMapping("/fix")
    public GradleFixResult fix(@RequestBody GradleRequest request) {
        return fixer.fix(request.project(), Level.of(request.limit()));
    }
}
