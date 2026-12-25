package com.depguard.web;

import com.depguard.fix.FixResult;
import com.depguard.fix.Level;
import com.depguard.fix.PomFixer;
import com.depguard.resolve.DependencyTreeService;
import com.depguard.resolve.TreeResult;
import com.depguard.resolve.VersionList;
import com.depguard.search.LibrarySearch;
import com.depguard.search.SearchResult;
import com.depguard.security.VulnerabilityReport;
import com.depguard.security.VulnerabilityReport.JarName;
import com.depguard.security.VulnerabilityService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class DepGuardController {

    public record TreeRequest(String input) {}

    /** @param limit the largest step a version may take: patch, minor or major. Minor if left out. */
    public record FixRequest(String input, String limit) {}

    public record CheckRequest(List<JarName> jars) {}

    private final DependencyTreeService trees;
    private final LibrarySearch search;
    private final VulnerabilityService vulnerabilities;
    private final PomFixer fixer;

    public DepGuardController(
            DependencyTreeService trees,
            LibrarySearch search,
            VulnerabilityService vulnerabilities,
            PomFixer fixer) {
        this.trees = trees;
        this.search = search;
        this.vulnerabilities = vulnerabilities;
        this.fixer = fixer;
    }

    /** Finds libraries by name, for example "spring web". */
    @GetMapping("/search")
    public SearchResult search(@RequestParam("q") String query) {
        return search.search(query);
    }

    /** Lists every published version of one library, newest first. */
    @GetMapping("/versions")
    public VersionList versions(
            @RequestParam("group") String groupId, @RequestParam("artifact") String artifactId) {
        return trees.versions(groupId, artifactId);
    }

    /** Works out the full tree for a dependency, a list of dependencies, or a whole pom.xml. */
    @PostMapping("/tree")
    public TreeResult tree(@RequestBody TreeRequest request) {
        return trees.resolve(request.input());
    }

    /** Looks up the known vulnerabilities of each jar. */
    @PostMapping("/vulnerabilities")
    public VulnerabilityReport vulnerabilities(@RequestBody CheckRequest request) {
        return vulnerabilities.check(request.jars());
    }

    /** Returns a whole pom.xml with its versions changed so that known vulnerabilities go away. */
    @PostMapping("/fix")
    public FixResult fix(@RequestBody FixRequest request) {
        return fixer.fix(request.input(), Level.of(request.limit()));
    }
}
