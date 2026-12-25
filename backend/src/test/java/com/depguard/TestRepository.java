package com.depguard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Builds a small Maven repository on disk, so the tests need no internet. */
public final class TestRepository {

    private final Path folder;

    public TestRepository(Path folder) {
        this.folder = folder;
    }

    /** Publishes a library whose pom holds the given XML after its coordinates. */
    public TestRepository publish(String coordinate, String... body) {
        String[] p = coordinate.split(":");
        String xml = "<project><modelVersion>4.0.0</modelVersion><groupId>" + p[0] + "</groupId><artifactId>" + p[1]
                + "</artifactId><version>" + p[2] + "</version>" + String.join("", body) + "</project>";
        try {
            Path artifact = folder.resolve(p[0].replace('.', '/')).resolve(p[1]);
            Files.createDirectories(artifact.resolve(p[2]));
            write(artifact.resolve(p[2]).resolve(p[1] + "-" + p[2] + ".pom"), xml);
            StringBuilder versions = new StringBuilder();
            try (var list = Files.list(artifact)) {
                list.filter(Files::isDirectory).sorted()
                        .forEach(v -> versions.append("<version>").append(v.getFileName()).append("</version>"));
            }
            write(artifact.resolve("maven-metadata.xml"), "<metadata><groupId>" + p[0] + "</groupId><artifactId>"
                    + p[1] + "</artifactId><versioning><versions>" + versions + "</versions></versioning></metadata>");
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        return this;
    }

    /** Adds a Gradle module file to a library that was published before. */
    public TestRepository module(String coordinate, String json) {
        String[] p = coordinate.split(":");
        try {
            write(folder.resolve(p[0].replace('.', '/')).resolve(p[1]).resolve(p[2]).resolve(p[1] + "-" + p[2] + ".module"), json);
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        return this;
    }

    /** Writes a file with its checksum next to it, as real repositories do. */
    private static void write(Path file, String text) throws IOException, NoSuchAlgorithmException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        Files.write(file, bytes);
        String sha1 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes));
        Files.writeString(file.resolveSibling(file.getFileName() + ".sha1"), sha1);
    }

    public static String dependencies(String... entries) {
        return "<dependencies>" + String.join("", entries) + "</dependencies>";
    }

    /** group:artifact[:version] plus any extra XML, such as a scope. */
    public static String dep(String coordinate, String... extra) {
        String[] p = coordinate.split(":");
        return "<dependency><groupId>" + p[0] + "</groupId><artifactId>" + p[1] + "</artifactId>"
                + (p.length > 2 ? "<version>" + p[2] + "</version>" : "") + String.join("", extra) + "</dependency>";
    }

    public static String managed(String... entries) {
        return "<dependencyManagement>" + dependencies(entries) + "</dependencyManagement>";
    }

    /** The libraries every test works with. */
    public static TestRepository sample(Path folder) {
        return new TestRepository(folder)
                .publish("com.acme:parent:1.0", "<packaging>pom</packaging><properties><json.version>2.1</json.version></properties>",
                        managed(dep("com.acme:json:${json.version}")))
                .publish("com.acme:bom:3.0", "<packaging>pom</packaging>",
                        managed(dep("com.acme:json:2.2"), dep("com.acme:log:1.5"), dep("com.acme:web:1.0")))
                .publish("com.acme:log:1.0")
                .publish("com.acme:log:1.5")
                .publish("com.acme:log:2.0-RC1")
                .publish("com.acme:json:2.0", dependencies(dep("com.acme:log:1.0")))
                .publish("com.acme:json:2.1", dependencies(dep("com.acme:log:1.0")))
                .publish("com.acme:json:2.2", dependencies(dep("com.acme:log:1.5")))
                .publish("com.acme:driver:1.0")
                .publish("com.acme:testkit:1.0")
                .publish("com.acme:extras:1.0")
                .publish("com.acme:web:1.0", dependencies(
                        dep("com.acme:json:2.0"),
                        dep("com.acme:log:1.5"),
                        dep("com.acme:driver:1.0", "<scope>runtime</scope>"),
                        dep("com.acme:testkit:1.0", "<scope>test</scope>"),
                        dep("com.acme:extras:1.0", "<optional>true</optional>")))
                .publish("com.acme:broken:1.0", dependencies(dep("com.acme:nowhere:9.9")));
    }
}
