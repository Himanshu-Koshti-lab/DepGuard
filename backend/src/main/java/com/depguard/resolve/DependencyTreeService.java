package com.depguard.resolve;

import com.depguard.repository.RepositoryCheck;
import com.depguard.repository.RepositorySetting;
import com.depguard.resolve.TreeResult.Jar;
import com.depguard.resolve.TreeResult.Node;
import java.io.File;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.maven.model.DependencyManagement;
import org.apache.maven.model.Model;
import org.apache.maven.model.Parent;
import org.apache.maven.model.io.xpp3.MavenXpp3Writer;
import org.apache.maven.repository.internal.MavenRepositorySystemUtils;
import org.eclipse.aether.AbstractRepositoryListener;
import org.eclipse.aether.DefaultRepositorySystemSession;
import org.eclipse.aether.RepositoryEvent;
import org.eclipse.aether.RepositoryException;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.collection.UnsolvableVersionConflictException;
import org.eclipse.aether.connector.basic.BasicRepositoryConnectorFactory;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.graph.DependencyNode;
import org.eclipse.aether.impl.DefaultServiceLocator;
import org.eclipse.aether.repository.LocalRepository;
import org.eclipse.aether.repository.MirrorSelector;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.repository.WorkspaceReader;
import org.eclipse.aether.repository.WorkspaceRepository;
import org.eclipse.aether.resolution.ArtifactDescriptorException;
import org.eclipse.aether.resolution.ArtifactDescriptorRequest;
import org.eclipse.aether.resolution.ArtifactDescriptorResult;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.eclipse.aether.resolution.VersionRangeRequest;
import org.eclipse.aether.resolution.VersionRangeResolutionException;
import org.eclipse.aether.resolution.VersionRangeResult;
import org.eclipse.aether.spi.connector.RepositoryConnectorFactory;
import org.eclipse.aether.spi.connector.transport.TransporterFactory;
import org.eclipse.aether.transfer.ArtifactNotFoundException;
import org.eclipse.aether.transfer.ArtifactTransferException;
import org.eclipse.aether.transfer.MetadataNotFoundException;
import org.eclipse.aether.transfer.MetadataTransferException;
import org.eclipse.aether.transport.file.FileTransporterFactory;
import org.eclipse.aether.transport.http.HttpTransporterFactory;
import org.eclipse.aether.util.graph.manager.DependencyManagerUtils;
import org.eclipse.aether.util.graph.transformer.ConflictResolver;
import org.eclipse.aether.util.repository.AuthenticationBuilder;
import org.eclipse.aether.util.repository.DefaultMirrorSelector;
import org.eclipse.aether.util.repository.JreProxySelector;
import org.eclipse.aether.util.repository.SimpleArtifactDescriptorPolicy;

/**
 * Works out which jars a dependency or a project needs, using Maven's own resolver so that versions,
 * exclusions and dependencyManagement behave as they do in a real build. Only pom files are
 * downloaded, never the jars.
 */
public class DependencyTreeService {

    private static final Artifact PROJECT = new DefaultArtifact("depguard.local", "project", "pom", "1");
    private static final String SPRING_BOOT = "org.springframework.boot";
    private static final String SPRING_BOOT_BOM = "spring-boot-dependencies";
    private static final Pattern PACKAGING_POM = Pattern.compile("<packaging>\\s*pom\\s*</packaging>");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.\\-]+");

    private final RepositorySystem system;
    private final Supplier<List<RepositorySetting>> repositories;
    private final RepositoryCheck check;
    private final Path localRepository;

    /** @param repositories id=url pairs separated by commas, searched in that order */
    public DependencyTreeService(String repositories, Path localRepository) {
        this(fixed(RepositorySetting.parse(repositories)), new RepositoryCheck(), localRepository);
    }

    /** @param repositories asked again for each request, so changes apply right away */
    public DependencyTreeService(
            Supplier<List<RepositorySetting>> repositories, RepositoryCheck check, Path localRepository) {
        this.system = newRepositorySystem();
        this.repositories = repositories;
        this.check = check;
        this.localRepository = localRepository;
    }

    private static Supplier<List<RepositorySetting>> fixed(List<RepositorySetting> list) {
        return () -> list;
    }

    /** Lists every published version of a library. */
    public VersionList versions(String groupId, String artifactId) {
        if (!NAME.matcher(groupId).matches() || !NAME.matcher(artifactId).matches()) {
            throw DepGuardException.badInput(groupId + ":" + artifactId + " is not a valid library name.");
        }
        List<RepositorySetting> usable = usableRepositories(new ArrayList<>());
        DefaultRepositorySystemSession session = newSession(usable);
        VersionList found = versions(session, connect(session, remote(usable)), groupId, artifactId);
        if (found.versions().isEmpty()) {
            throw DepGuardException.notFound(groupId + ":" + artifactId + " was not found in " + repositoryNames() + ".");
        }
        return found;
    }

    /**
     * Opens a reader for single libraries, using the repositories that are switched on.
     *
     * @param notices filled with a sentence for each repository that can't be used right now
     */
    public LibraryReader openReader(List<String> notices) {
        List<RepositorySetting> usable = usableRepositories(notices);
        DefaultRepositorySystemSession session = newSession(usable);
        // A library that does not exist has to be told apart from one that needs nothing.
        session.setArtifactDescriptorPolicy(new SimpleArtifactDescriptorPolicy(false, true));
        List<RemoteRepository> remotes = connect(session, remote(usable));
        return new LibraryReader(
                name -> readLibrary(session, remotes, name),
                name -> versions(session, remotes, name.group(), name.artifact()),
                (bom, properties) -> managedBy(usable, bom, properties));
    }

    /**
     * Reads a bom as the parent of an empty project, because a project may replace the properties of
     * its parent. That is how Spring Boot lets people change one version, for example log4j2.version.
     */
    private List<LibraryReader.Needed> managedBy(
            List<RepositorySetting> usable, LibraryReader.Name bom, Map<String, String> properties) {
        Model model = new Model();
        model.setModelVersion("4.0.0");
        Parent parent = new Parent();
        parent.setGroupId(bom.group());
        parent.setArtifactId(bom.artifact());
        parent.setVersion(bom.version());
        parent.setRelativePath("");
        model.setParent(parent);
        model.setArtifactId("input");
        model.setPackaging("pom");
        properties.forEach(model.getProperties()::setProperty);
        Path folder = null;
        try {
            folder = Files.createTempDirectory("depguard-");
            Path pom = Files.createDirectory(folder.resolve("project")).resolve("pom.xml");
            DefaultRepositorySystemSession session = newSession(usable);
            session.setWorkspaceReader(new SinglePom(pom.toFile()));
            return readProject(session, connect(session, remote(usable)), model, pom).getManagedDependencies().stream()
                    .map(DependencyTreeService::needed).toList();
        } catch (DepGuardException e) {
            if (e.status() == 404) {
                return null;
            }
            throw e;
        } catch (IOException e) {
            throw new IllegalStateException("Could not write a temporary file", e);
        } finally {
            delete(folder);
        }
    }

    private LibraryReader.Library readLibrary(
            DefaultRepositorySystemSession session, List<RemoteRepository> remotes, LibraryReader.Name name) {
        Artifact pom = new DefaultArtifact(name.group(), name.artifact(), "pom", name.version());
        try {
            ArtifactDescriptorResult found =
                    system.readArtifactDescriptor(session, new ArtifactDescriptorRequest(pom, remotes, null));
            Artifact real = found.getArtifact();
            LibraryReader.Name movedTo = found.getRelocations().isEmpty() ? null
                    : new LibraryReader.Name(real.getGroupId(), real.getArtifactId(), real.getVersion());
            File file = system.resolveArtifact(session, new ArtifactRequest(pom, remotes, null)).getArtifact().getFile();
            String text = Files.readString(file.toPath(), java.nio.charset.StandardCharsets.ISO_8859_1);
            return new LibraryReader.Library(
                    !PACKAGING_POM.matcher(text).find(),
                    found.getDependencies().stream().map(DependencyTreeService::needed).toList(),
                    found.getManagedDependencies().stream().map(DependencyTreeService::needed).toList(),
                    movedTo,
                    text.contains("do_not_remove: published-with-gradle-metadata") ? moduleFile(session, remotes, name) : null);
        } catch (ArtifactDescriptorException | ArtifactResolutionException e) {
            DepGuardException problem = explain(e, name + " can't be read");
            if (problem.status() == 404) {
                return null;
            }
            throw problem;
        } catch (IOException e) {
            throw new IllegalStateException("The pom of " + name + " can't be read", e);
        }
    }

    /** The file Gradle publishes next to the pom. It says more than a pom can, such as aligned versions. */
    private String moduleFile(
            DefaultRepositorySystemSession session, List<RemoteRepository> remotes, LibraryReader.Name name) throws IOException {
        Artifact module = new DefaultArtifact(name.group(), name.artifact(), "module", name.version());
        try {
            return Files.readString(
                    system.resolveArtifact(session, new ArtifactRequest(module, remotes, null)).getArtifact().getFile().toPath());
        } catch (ArtifactResolutionException e) {
            return null;
        }
    }

    private static LibraryReader.Needed needed(Dependency d) {
        Artifact a = d.getArtifact();
        return new LibraryReader.Needed(
                new LibraryReader.Name(a.getGroupId(), a.getArtifactId(), a.getVersion()),
                d.getScope().isEmpty() ? "compile" : d.getScope(),
                d.isOptional(),
                a.getProperty("type", a.getExtension()),
                a.getClassifier().isEmpty() ? null : a.getClassifier(),
                d.getExclusions().stream().map(e -> new LibraryReader.Exclusion(e.getGroupId(), e.getArtifactId())).toList());
    }

    /**
     * Finds a published version to move to.
     *
     * @return the wanted version if it exists, otherwise the next finished release after it, or null
     */
    public String releaseFrom(String groupId, String artifactId, String wanted) {
        List<String> newestFirst;
        try {
            newestFirst = versions(groupId, artifactId).versions();
        } catch (DepGuardException e) {
            if (e.status() == 404) {
                return null;
            }
            throw e;
        }
        if (newestFirst.contains(wanted)) {
            return wanted;
        }
        String next = null;
        for (String version : newestFirst) {
            if (VersionOrder.compare(version, wanted) > 0 && !MavenVersions.isPreview(version)
                    && (next == null || VersionOrder.compare(version, next) < 0)) {
                next = version;
            }
        }
        return next;
    }

    /** Works out the full tree for a dependency, a list of dependencies, or a whole pom.xml. */
    public TreeResult resolve(String input) {
        InputParser.Parsed parsed = InputParser.parse(input);
        Path folder = null;
        try {
            // One level down, so a <relativePath>../pom.xml</relativePath> can't pick up a stray file.
            folder = Files.createTempDirectory("depguard-");
            Path pom = Files.createDirectory(folder.resolve("project")).resolve("pom.xml");
            return resolve(parsed, pom);
        } catch (IOException e) {
            throw new IllegalStateException("Could not write a temporary file", e);
        } finally {
            delete(folder);
        }
    }

    private TreeResult resolve(InputParser.Parsed parsed, Path pom) throws IOException {
        Set<String> missing = Collections.synchronizedSet(new LinkedHashSet<>());
        Set<String> unreadable = Collections.synchronizedSet(new LinkedHashSet<>());
        List<String> notices = new ArrayList<>(parsed.notices());
        List<RepositorySetting> usable = usableRepositories(notices);
        DefaultRepositorySystemSession session = newSession(usable);
        session.setWorkspaceReader(new SinglePom(pom.toFile()));
        session.setRepositoryListener(new AbstractRepositoryListener() {
            @Override
            public void artifactDescriptorMissing(RepositoryEvent event) {
                missing.add(key(event.getArtifact()));
            }

            @Override
            public void artifactDescriptorInvalid(RepositoryEvent event) {
                unreadable.add(key(event.getArtifact()));
            }
        });

        List<RemoteRepository> configured = connect(session, remote(usable));
        fillInMissingVersions(session, configured, parsed.model(), pom, notices);
        if (!parsed.kind().equals("project")) {
            followSpringBoot(session, configured, parsed.model(), notices);
        }
        ArtifactDescriptorResult project = readProject(session, configured, parsed.model(), pom);
        List<RemoteRepository> all = withExtra(session, configured, project.getRepositories());
        List<Dependency> direct = usableDependencies(project.getDependencies(), notices);
        if (direct.isEmpty()) {
            notices.add("There are no dependencies to show in this file.");
            return new TreeResult(parsed.title(), parsed.kind(), List.of(), List.of(), 0, notices, parsed.title() + "\n");
        }

        DependencyNode root = collect(session, all, project, direct);

        List<String> missingDirect = direct.stream()
                .map(d -> key(d.getArtifact()))
                .filter(missing::contains)
                .distinct()
                .toList();
        if (missingDirect.size() == direct.size()) {
            throw notFound(session, all, direct);
        }
        // Maven also reads versions that lose in the end. What those need would not be shown anyway.
        Set<String> used = new HashSet<>();
        collectUsed(root, used);
        Map<String, String> problems = new HashMap<>();
        missing.stream().filter(used::contains).forEach(key -> {
            problems.put(key, "missing");
            notices.add(key + " was not found in " + repositoryNames() + ", so anything it needs is not shown.");
        });
        if (!problems.isEmpty()) {
            notices.addAll(((Mirrors) session.getMirrorSelector()).leftOut());
        }
        unreadable.stream().filter(used::contains).forEach(key -> {
            problems.put(key, "unreadable");
            notices.add("The pom of " + key + " has errors, so anything it needs may be missing here.");
        });
        return describe(parsed, root, notices, problems);
    }

    /** Reads the pom with its parents, properties and imported boms applied. */
    private ArtifactDescriptorResult readProject(
            DefaultRepositorySystemSession session, List<RemoteRepository> remotes, Model model, Path pom)
            throws IOException {
        try (Writer out = Files.newBufferedWriter(pom)) {
            new MavenXpp3Writer().write(out, model);
        }
        // Libraries with a broken pom are tolerated, as in Maven, but the person's own pom is not.
        DefaultRepositorySystemSession strict = new DefaultRepositorySystemSession(session);
        strict.setArtifactDescriptorPolicy(new SimpleArtifactDescriptorPolicy(false, false));
        try {
            return system.readArtifactDescriptor(strict, new ArtifactDescriptorRequest(PROJECT, remotes, null));
        } catch (ArtifactDescriptorException e) {
            throw explain(e, "This pom.xml can't be used");
        }
    }

    /**
     * Maven refuses a dependency that has no version and none in dependencyManagement. Here the
     * newest release is used instead, and the person is told.
     */
    private void fillInMissingVersions(
            DefaultRepositorySystemSession session,
            List<RemoteRepository> remotes,
            Model model,
            Path pom,
            List<String> notices)
            throws IOException {
        List<org.apache.maven.model.Dependency> open = model.getDependencies().stream()
                .filter(d -> d.getVersion() == null || d.getVersion().isBlank())
                .filter(d -> d.getGroupId() != null && d.getArtifactId() != null)
                .toList();
        if (open.isEmpty()) {
            return;
        }
        Set<String> managed = new HashSet<>();
        if (model.getParent() != null || model.getDependencyManagement() != null) {
            Model withoutDependencies = model.clone();
            withoutDependencies.setDependencies(new ArrayList<>());
            withoutDependencies.setProfiles(new ArrayList<>());
            for (Dependency d : readProject(session, remotes, withoutDependencies, pom).getManagedDependencies()) {
                managed.add(d.getArtifact().getGroupId() + ":" + d.getArtifact().getArtifactId());
            }
        }
        for (org.apache.maven.model.Dependency d : open) {
            String name = d.getGroupId() + ":" + d.getArtifactId();
            if (managed.contains(name) || name.contains("${")) {
                continue;
            }
            String newest = versions(session, remotes, d.getGroupId(), d.getArtifactId()).suggested();
            if (newest != null) {
                d.setVersion(newest);
                notices.add("No version was given for " + name + ", so its newest release, " + newest + ", is used.");
            } else if (model.getDependencies().size() == 1) {
                throw DepGuardException.notFound(name + " was not found in " + repositoryNames() + ". Check the spelling.");
            } else {
                model.removeDependency(d);
                notices.add("Skipped " + name + " because it was not found in " + repositoryNames() + ".");
            }
        }
    }

    /**
     * A Spring Boot starter is nearly always used in a project that takes its versions from Spring
     * Boot's own list. Without that list, Maven would pick some versions no Boot project ends up with.
     */
    private void followSpringBoot(
            DefaultRepositorySystemSession session, List<RemoteRepository> remotes, Model model, List<String> notices) {
        if (model.getDependencyManagement() != null) {
            return;
        }
        String version = model.getDependencies().stream()
                .filter(d -> SPRING_BOOT.equals(d.getGroupId()) && d.getVersion() != null)
                .map(org.apache.maven.model.Dependency::getVersion)
                .findFirst()
                .orElse(null);
        if (version == null || !versions(session, remotes, SPRING_BOOT, SPRING_BOOT_BOM).versions().contains(version)) {
            return;
        }
        org.apache.maven.model.Dependency bom = new org.apache.maven.model.Dependency();
        bom.setGroupId(SPRING_BOOT);
        bom.setArtifactId(SPRING_BOOT_BOM);
        bom.setVersion(version);
        bom.setType("pom");
        bom.setScope("import");
        model.setDependencyManagement(new DependencyManagement());
        model.getDependencyManagement().addDependency(bom);
        notices.add("Versions follow Spring Boot " + version + "'s own list, as in a project that uses the Spring Boot parent.");
    }

    /** Drops entries whose version is a property that nothing defines. */
    private static List<Dependency> usableDependencies(List<Dependency> declared, List<String> notices) {
        List<Dependency> usable = new ArrayList<>();
        for (Dependency dependency : declared) {
            Artifact artifact = dependency.getArtifact();
            if (key(artifact).contains("${")) {
                notices.add("Skipped " + artifact.getGroupId() + ":" + artifact.getArtifactId() + " because "
                        + artifact.getVersion() + " is not defined in this file or its parent.");
            } else {
                usable.add(dependency);
            }
        }
        return usable;
    }

    private DependencyNode collect(
            DefaultRepositorySystemSession session,
            List<RemoteRepository> remotes,
            ArtifactDescriptorResult project,
            List<Dependency> direct) {
        CollectRequest request = new CollectRequest();
        request.setRootArtifact(PROJECT);
        request.setDependencies(direct);
        request.setManagedDependencies(project.getManagedDependencies());
        request.setRepositories(remotes);
        try {
            while (true) {
                try {
                    return system.collectDependencies(session, request).getRoot();
                } catch (RepositoryException e) {
                    // Old libraries name repositories that are long gone. The others may have all there is.
                    if (!((Mirrors) session.getMirrorSelector()).leaveOut(silentRepository(e))) {
                        throw explain(e, "The tree can't be worked out");
                    }
                }
            }
        } catch (StackOverflowError e) {
            // Maven's resolver never finishes on some circular dependencies. A real build fails as well.
            throw DepGuardException.badInput("Some libraries in this tree need each other in a circle that Maven can't "
                    + "work out. A real Maven build of it fails too.");
        }
    }

    private VersionList versions(
            DefaultRepositorySystemSession session, List<RemoteRepository> remotes, String group, String artifact) {
        VersionRangeRequest request =
                new VersionRangeRequest(new DefaultArtifact(group, artifact, "jar", "[0,)"), remotes, null);
        try {
            VersionRangeResult result = system.resolveVersionRange(session, request);
            if (result.getVersions().isEmpty()) {
                for (Exception e : result.getExceptions()) {
                    if (!(e instanceof MetadataNotFoundException)) {
                        throw explain(e, "Versions can't be looked up");
                    }
                }
            }
            return MavenVersions.toList(result.getVersions());
        } catch (VersionRangeResolutionException e) {
            throw explain(e, "Versions can't be looked up");
        }
    }

    private DepGuardException notFound(
            DefaultRepositorySystemSession session, List<RemoteRepository> remotes, List<Dependency> direct) {
        String names = direct.stream().map(d -> key(d.getArtifact())).distinct().collect(Collectors.joining(", "));
        String message = names + (direct.size() == 1 ? " was" : " were") + " not found in " + repositoryNames() + ".";
        if (direct.size() == 1) {
            Artifact a = direct.get(0).getArtifact();
            String newest = versions(session, remotes, a.getGroupId(), a.getArtifactId()).suggested();
            message += newest == null ? " Check the spelling." : " The library exists, and its newest release is " + newest + ".";
        }
        return DepGuardException.notFound(message);
    }

    // ---- Turning the resolver's graph into something the page can show ----

    private TreeResult describe(
            InputParser.Parsed parsed, DependencyNode root, List<String> notices, Map<String, String> problems) {
        List<Node> tree = new ArrayList<>();
        List<Jar> jars = new ArrayList<>();
        int[] conflicts = {0};
        Set<String> versionsInFile = parsed.model().getDependencies().stream()
                .filter(d -> d.getVersion() != null && !d.getVersion().isBlank())
                .map(d -> d.getGroupId() + ":" + d.getArtifactId())
                .collect(Collectors.toSet());
        for (DependencyNode child : root.getChildren()) {
            Artifact a = child.getArtifact();
            boolean versionLeftOut = !versionsInFile.contains(a.getGroupId() + ":" + a.getArtifactId());
            tree.add(describe(child, null, versionLeftOut, jars, conflicts, problems));
        }
        String title = parsed.title();
        if (parsed.kind().equals("dependency") && !tree.isEmpty()) {
            title = title + ":" + tree.get(0).version();
        }
        StringBuilder text = new StringBuilder(title).append('\n');
        for (int i = 0; i < tree.size(); i++) {
            print(tree.get(i), "", i == tree.size() - 1, text);
        }
        return new TreeResult(title, parsed.kind(), tree, jars, conflicts[0], notices, text.toString());
    }

    private static void collectUsed(DependencyNode node, Set<String> used) {
        for (DependencyNode child : node.getChildren()) {
            if (!(child.getData().get(ConflictResolver.NODE_DATA_WINNER) instanceof DependencyNode)) {
                used.add(key(child.getArtifact()));
            }
            collectUsed(child, used);
        }
    }

    private Node describe(
            DependencyNode node, String neededBy, boolean versionLeftOut, List<Jar> jars, int[] conflicts,
            Map<String, String> problems) {
        Artifact artifact = node.getArtifact();
        Dependency dependency = node.getDependency();
        String type = artifact.getProperty("type", artifact.getExtension());

        String status = "used";
        String usedVersion = null;
        if (node.getData().get(ConflictResolver.NODE_DATA_WINNER) instanceof DependencyNode winner) {
            boolean same = winner.getArtifact().getVersion().equals(artifact.getVersion());
            status = same ? "repeat" : "replaced";
            if (!same) {
                usedVersion = winner.getArtifact().getVersion();
                conflicts[0]++;
            }
        } else if (!artifact.getExtension().equals("pom")) {
            jars.add(new Jar(fileName(artifact), artifact.getGroupId(), artifact.getArtifactId(),
                    artifact.getVersion(), dependency.getScope(), neededBy));
        }

        String asked = DependencyManagerUtils.getPremanagedVersion(node);
        List<Node> children = new ArrayList<>();
        for (DependencyNode child : node.getChildren()) {
            children.add(describe(child, artifact.getArtifactId(), false, jars, conflicts, problems));
        }
        return new Node(artifact.getGroupId(), artifact.getArtifactId(), artifact.getVersion(),
                artifact.getClassifier().isEmpty() ? null : artifact.getClassifier(), type,
                dependency.getScope(), dependency.isOptional(), status, usedVersion,
                artifact.getVersion().equals(asked) ? null : asked, versionLeftOut,
                status.equals("used") ? problems.get(key(artifact)) : null, children);
    }

    private static void print(Node node, String indent, boolean last, StringBuilder out) {
        String line = node.groupId() + ":" + node.artifactId() + ":" + node.type()
                + (node.classifier() == null ? "" : ":" + node.classifier()) + ":" + node.version() + ":" + node.scope();
        String note = switch (node.status()) {
            case "repeat" -> " (already listed)";
            case "replaced" -> " (replaced by " + node.usedVersion() + ")";
            default -> node.managedFrom() == null ? "" : " (version set by dependencyManagement, was " + node.managedFrom() + ")";
        };
        String problem = node.problem() == null ? "" : node.problem().equals("missing")
                ? " (not found, so what it needs is not shown)" : " (its pom has errors, so something may be missing)";
        out.append(indent).append(last ? "\\- " : "+- ").append(line).append(note).append(problem).append('\n');
        for (int i = 0; i < node.children().size(); i++) {
            print(node.children().get(i), indent + (last ? "   " : "|  "), i == node.children().size() - 1, out);
        }
    }

    private static String fileName(Artifact a) {
        return a.getArtifactId() + "-" + a.getVersion()
                + (a.getClassifier().isEmpty() ? "" : "-" + a.getClassifier()) + "." + a.getExtension();
    }

    private static String key(Artifact a) {
        return a.getGroupId() + ":" + a.getArtifactId() + ":" + a.getVersion();
    }

    // ---- Problems, in words the person can act on ----

    private DepGuardException explain(Exception error, String fallback) {
        String deepest = null;
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof DepGuardException known) {
                return known;
            }
            if (t instanceof ArtifactNotFoundException missing && missing.getArtifact() != null) {
                String key = key(missing.getArtifact());
                return DepGuardException.notFound(key + " was not found in " + repositoryNames()
                        + ". If it is a parent or shared pom from your own company or project, this app can't see it.");
            }
            if (t instanceof UnsolvableVersionConflictException) {
                return DepGuardException.badInput("Two libraries insist on different versions of the same jar, so no tree is possible. " + t.getMessage());
            }
            if (refusedLogin(t) != null) {
                return DepGuardException.unavailable(refusedLogin(t)
                        + " refused the login. Check the user name and password under Repositories.", error);
            }
            if (t instanceof java.net.UnknownHostException || t instanceof java.net.ConnectException
                    || t instanceof java.net.SocketTimeoutException || t instanceof java.net.NoRouteToHostException
                    || t instanceof ArtifactTransferException
                    || t instanceof MetadataTransferException) {
                return unreachable(error);
            }
            if (t.getMessage() != null) {
                deepest = t.getMessage();
            }
        }
        return DepGuardException.badInput(fallback + (deepest == null ? "." : ". " + deepest));
    }

    private DepGuardException unreachable(Throwable cause) {
        return DepGuardException.unavailable("Couldn't reach " + repositoryNames()
                + ". Check the internet connection, or the proxy settings in the README if you are on a company network.", cause);
    }

    /** The name of the repository that answered with a refused login, or null. */
    private String refusedLogin(Throwable t) {
        RemoteRepository repository = t instanceof ArtifactTransferException a ? a.getRepository()
                : t instanceof MetadataTransferException m ? m.getRepository() : null;
        if (repository == null || t.getMessage() == null || !t.getMessage().contains("status code: 401")) {
            return null;
        }
        return repositories.get().stream().filter(r -> r.id().equals(repository.getId())).map(RepositorySetting::name)
                .findFirst().orElse(repository.getId());
    }

    /** The repository that did not answer as it should, or null when the problem is another one. */
    private static RemoteRepository silentRepository(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof ArtifactTransferException a && !(t instanceof ArtifactNotFoundException)) {
                return a.getRepository();
            }
            if (t instanceof MetadataTransferException m && !(t instanceof MetadataNotFoundException)) {
                return m.getRepository();
            }
        }
        return null;
    }

    /** The names of the repositories that are switched on, for messages. */
    public String repositoryNames() {
        List<String> names = repositories.get().stream().map(RepositorySetting::name).toList();
        return names.size() < 2
                ? names.get(0)
                : String.join(", ", names.subList(0, names.size() - 1)) + " or " + names.get(names.size() - 1);
    }

    // ---- Setting up Maven's resolver ----

    /**
     * The service locator is marked as deprecated in favour of dependency injection, but it is the
     * way to start resolver 1.9 without any, and it ships with the same Maven version used here.
     */
    @SuppressWarnings("deprecation")
    private static RepositorySystem newRepositorySystem() {
        DefaultServiceLocator locator = MavenRepositorySystemUtils.newServiceLocator();
        locator.addService(RepositoryConnectorFactory.class, BasicRepositoryConnectorFactory.class);
        locator.addService(TransporterFactory.class, FileTransporterFactory.class);
        locator.addService(TransporterFactory.class, HttpTransporterFactory.class);
        RepositorySystem system = locator.getService(RepositorySystem.class);
        if (system == null) {
            throw new IllegalStateException("Maven's resolver could not be started");
        }
        return system;
    }

    /** Leaves out repositories that can't be used right now, and says so. */
    private List<RepositorySetting> usableRepositories(List<String> notices) {
        List<RepositorySetting> wanted = repositories.get();
        List<RepositoryCheck.Status> found = check.check(wanted);
        List<RepositorySetting> usable = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < wanted.size(); i++) {
            if (found.get(i) == RepositoryCheck.Status.OK) {
                usable.add(wanted.get(i));
            } else {
                boolean login = found.get(i) == RepositoryCheck.Status.LOGIN_REFUSED;
                problems.add(found.get(i).describe(wanted.get(i)) + (login ? " You can change it under Repositories." : ""));
            }
        }
        if (usable.isEmpty()) {
            boolean silent = found.stream().allMatch(s -> s == RepositoryCheck.Status.NO_ANSWER);
            throw silent ? unreachable(null) : DepGuardException.unavailable(String.join(" ", problems), null);
        }
        problems.forEach(problem -> notices.add(problem + " It was skipped, so something may be missing here."));
        return usable;
    }

    private static List<RemoteRepository> remote(List<RepositorySetting> settings) {
        return settings.stream().map(DependencyTreeService::remote).toList();
    }

    private static RemoteRepository remote(RepositorySetting r) {
        RemoteRepository.Builder builder = new RemoteRepository.Builder(r.id(), "default", r.url());
        if (r.hasLogin()) {
            builder.setAuthentication(new AuthenticationBuilder().addUsername(r.username()).addPassword(r.password()).build());
        }
        return builder.build();
    }

    private DefaultRepositorySystemSession newSession(List<RepositorySetting> usable) {
        DefaultRepositorySystemSession session = MavenRepositorySystemUtils.newSession();
        // Poms can depend on the Java version, for example in a profile. Without this, Maven rejects them.
        session.setSystemProperties(System.getProperties());
        session.setLocalRepositoryManager(
                system.newLocalRepositoryManager(session, new LocalRepository(localRepository.toFile())));
        // Keep repeats and replaced versions in the tree instead of dropping them silently.
        session.setConfigProperty(ConflictResolver.CONFIG_PROP_VERBOSE, true);
        session.setConfigProperty(DependencyManagerUtils.CONFIG_PROP_VERBOSE, true);
        session.setConfigProperty("aether.connector.connectTimeout", 10_000);
        session.setConfigProperty("aether.connector.requestTimeout", 30_000);
        session.setProxySelector(new JreProxySelector());
        List<RemoteRepository> chosen = remote(usable);
        for (RepositorySetting r : usable) {
            // Some servers answer "not found" instead of "log in", so the login is sent right away.
            session.setConfigProperty("aether.connector.http.preemptiveAuth." + r.id(), r.hasLogin());
        }
        session.setMirrorSelector(new Mirrors(chosen));
        // A pom can name a repository of its own. It never gets a login, even if it uses a known id.
        session.setAuthenticationSelector(asked -> chosen.stream()
                .filter(r -> r.getId().equals(asked.getId()) && r.getUrl().equals(asked.getUrl()))
                .findFirst()
                .map(RemoteRepository::getAuthentication)
                .orElse(null));
        return session;
    }

    /**
     * Sends requests for a repository elsewhere. Every pom points to Maven Central without saying so. When
     * Central is switched off, those requests go to the first repository in the list instead, as with a
     * mirror in Maven's settings. The same goes for a repository that a pom names and that can't be used.
     */
    private static final class Mirrors implements MirrorSelector {

        private final List<RemoteRepository> chosen;
        private final boolean central;
        private final DefaultMirrorSelector unsafe = new DefaultMirrorSelector();
        private final Set<String> refused = Collections.synchronizedSet(new LinkedHashSet<>());
        private final Set<String> silent = Collections.synchronizedSet(new LinkedHashSet<>());

        Mirrors(List<RemoteRepository> chosen) {
            this.chosen = chosen;
            this.central = chosen.stream().anyMatch(r -> r.getId().equals(RepositorySetting.CENTRAL));
            // Same safety rule as Maven: never follow a pom to a plain http repository elsewhere.
            unsafe.add("http-blocker", "http://0.0.0.0/", "default", false, true, "external:http:*", "*");
        }

        @Override
        public RemoteRepository getMirror(RemoteRepository asked) {
            if (isChosen(asked)) {
                return null;
            }
            boolean blocked = unsafe.getMirror(asked) != null;
            if (blocked) {
                refused.add(asked.getUrl());
            }
            boolean standIn = blocked || silent.contains(asked.getUrl())
                    || !central && asked.getId().equals(RepositorySetting.CENTRAL);
            return standIn ? new RemoteRepository.Builder(chosen.get(0)).setMirroredRepositories(List.of(asked)).build() : null;
        }

        private boolean isChosen(RemoteRepository asked) {
            return chosen.stream().anyMatch(r -> r.getId().equals(asked.getId()) && r.getUrl().equals(asked.getUrl()));
        }

        /** Does without a repository from now on. Returns false if that changes nothing, or if the person chose it. */
        boolean leaveOut(RemoteRepository repository) {
            return repository != null && !isChosen(repository) && silent.add(repository.getUrl());
        }

        /** A sentence for each reason why repositories that poms name were not asked. */
        List<String> leftOut() {
            List<String> sentences = new ArrayList<>();
            if (!refused.isEmpty()) {
                sentences.add(named(refused) + " not asked, because plain http is not safe.");
            }
            if (!silent.isEmpty()) {
                sentences.add(named(silent) + " asked in vain, because there was no usable answer.");
            }
            return sentences;
        }

        private static String named(Set<String> urls) {
            String first = urls.iterator().next();
            return urls.size() == 1 ? "A pom also names the repository " + first + ". It was"
                    : "Poms also name " + urls.size() + " other repositories, such as " + first + ". They were";
        }
    }

    private List<RemoteRepository> connect(DefaultRepositorySystemSession session, List<RemoteRepository> list) {
        return system.newResolutionRepositories(session, list);
    }

    private List<RemoteRepository> withExtra(
            DefaultRepositorySystemSession session, List<RemoteRepository> configured, List<RemoteRepository> fromPom) {
        Set<String> known = configured.stream().map(RemoteRepository::getId).collect(Collectors.toSet());
        List<RemoteRepository> extra = fromPom.stream().filter(r -> known.add(r.getId())).toList();
        List<RemoteRepository> all = new ArrayList<>(configured);
        Set<String> used = configured.stream().map(RemoteRepository::getId).collect(Collectors.toSet());
        connect(session, extra).stream().filter(r -> used.add(r.getId())).forEach(all::add);
        return all;
    }

    private static void delete(Path folder) {
        if (folder == null) {
            return;
        }
        for (Path path : List.of(folder.resolve("project/pom.xml"), folder.resolve("project"), folder)) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException e) {
                path.toFile().deleteOnExit();
            }
        }
    }

    /** Hands the pasted pom to the resolver as if it were a project on disk. */
    private static final class SinglePom implements WorkspaceReader {
        private final WorkspaceRepository repository = new WorkspaceRepository("depguard");
        private final File pom;

        SinglePom(File pom) {
            this.pom = pom;
        }

        @Override
        public WorkspaceRepository getRepository() {
            return repository;
        }

        @Override
        public File findArtifact(Artifact artifact) {
            boolean isProject = artifact.getExtension().equals("pom") && key(artifact).equals(key(PROJECT));
            return isProject ? pom : null;
        }

        @Override
        public List<String> findVersions(Artifact artifact) {
            return List.of();
        }
    }
}
