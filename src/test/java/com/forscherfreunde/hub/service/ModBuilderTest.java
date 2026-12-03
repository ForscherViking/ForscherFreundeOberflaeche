package com.forscherfreunde.hub.service;

import com.forscherfreunde.hub.model.Camp;
import com.forscherfreunde.hub.model.UserProfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ModBuilderTest {

    @TempDir Path tmp;
    private Path jdk;

    @BeforeEach
    void fakeJdk() throws Exception {
        assumeTrue(!System.getProperty("os.name").toLowerCase().contains("win"), "Test nutzt ein Shell-Skript als gradlew");
        jdk = tmp.resolve("jdk-17");
        Files.createDirectories(jdk.resolve("bin"));
        Files.writeString(jdk.resolve("bin/javac"), "");
        Files.writeString(jdk.resolve("release"), "JAVA_VERSION=\"17.0.9\"\n");
        System.setProperty("ffhub.jdk", jdk.toString());
    }

    @AfterEach
    void reset() {
        System.clearProperty("ffhub.jdk");
    }

    private UserProfile project(String name, String gradlewBody) throws Exception {
        UserProfile p = new UserProfile(name, Camp.MODS);
        Path m = p.modulePath();
        Files.createDirectories(m.resolve("gradle/wrapper"));
        Files.writeString(m.resolve("gradle/wrapper/gradle-wrapper.properties"),
                "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.3-bin.zip\n");
        Path gradlew = m.resolve("gradlew");
        Files.writeString(gradlew, "#!/bin/sh\n" + gradlewBody);
        Files.setPosixFilePermissions(gradlew, PosixFilePermissions.fromString("rwxr-xr-x"));
        return p;
    }

    @Test
    void buildsModWithMatchingJdk() throws Exception {
        UserProfile p = project("Bauerin", """
                echo "$JAVA_HOME|$*" > aufruf.txt
                echo "> Task :compileJava"
                mkdir -p build/libs
                echo mod > build/libs/camp-minecraft-mods-1.0.0.jar
                echo src > build/libs/camp-minecraft-mods-1.0.0-sources.jar
                """);
        Path jar = ModBuilder.build(p, Progress.NONE);
        assertEquals("camp-minecraft-mods-1.0.0.jar", jar.getFileName().toString(), "nicht die -sources.jar");
        String call = Files.readString(p.modulePath().resolve("aufruf.txt")).strip();
        assertTrue(call.startsWith(jdk.toString() + "|"), "JAVA_HOME = gefundenes JDK 17: " + call);
        assertTrue(call.contains("remapJar") && call.contains("--offline") && call.contains("--no-daemon"), call);
    }

    @Test
    void compileErrorIsShownKindlyAndOlderModIsOffered() throws Exception {
        UserProfile p = project("Fehlerin", """
                echo "/home/kind/CampMinecraftMods/src/main/java/net/forscherfreunde/mod/TestMod.java:44: error: ';' expected"
                echo "FAILURE: Build failed with an exception."
                exit 1
                """);
        Path old = p.modulePath().resolve("build/libs/camp-minecraft-mods-1.0.0.jar");
        Files.createDirectories(old.getParent());
        Files.writeString(old, "alte mod");
        Files.setLastModifiedTime(old, FileTime.fromMillis(System.currentTimeMillis() - 3_600_000));
        ModBuilder.BuildFailedException e = assertThrows(ModBuilder.BuildFailedException.class,
                () -> ModBuilder.build(p, Progress.NONE));
        assertTrue(e.getMessage().contains("TestMod.java, Zeile 44: ';' expected"), e.getMessage());
        assertTrue(e.getMessage().contains("IntelliJ"));
        assertEquals(old, e.existingJar(), "ältere fertige Mod wird angeboten");
    }

    @Test
    void noSuitableJdk() throws Exception {
        // zu neu für Gradle 8.3; da ffhub.jdk gesetzt ist, zählen andere installierte JDKs nicht
        // (auf den GitHub-Rechnern ist z. B. ein JDK 17 vorinstalliert)
        Files.writeString(jdk.resolve("release"), "JAVA_VERSION=\"21.0.1\"\n");
        UserProfile p = project("OhneJdk", "exit 0\n");
        ModBuilder.BuildFailedException e = assertThrows(ModBuilder.BuildFailedException.class,
                () -> ModBuilder.build(p, Progress.NONE));
        assertTrue(e.getMessage().contains("JDK 17"), e.getMessage());
    }

    @Test
    void javaRangeComesFromProject(@TempDir Path proj) throws Exception {
        Files.createDirectories(proj.resolve("gradle/wrapper"));
        Files.writeString(proj.resolve("gradle/wrapper/gradle-wrapper.properties"),
                "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.3-bin.zip\n");
        Files.writeString(proj.resolve("build.gradle"), "tasks.withType(JavaCompile).configureEach {\n\tit.options.release = 17\n}\n");
        assertEquals(17, ModBuilder.supportedJava(proj)[0]);
        assertEquals(20, ModBuilder.supportedJava(proj)[1]);
        // z. B. nach Umstieg auf Minecraft 1.21 mit Gradle 8.10
        Files.writeString(proj.resolve("build.gradle"), "it.options.release = 21");
        Files.writeString(proj.resolve("gradle/wrapper/gradle-wrapper.properties"), "gradle-8.10-bin.zip");
        assertEquals(21, ModBuilder.supportedJava(proj)[0]);
        assertEquals(23, ModBuilder.supportedJava(proj)[1]);
    }

    @Test
    void gradleJavaCompatibility() {
        assertEquals(20, ModBuilder.maxJavaForGradle(8, 3));
        assertEquals(21, ModBuilder.maxJavaForGradle(8, 5));
        assertEquals(23, ModBuilder.maxJavaForGradle(8, 10));
        assertEquals("TestMod.java, Zeile 7: cannot find symbol",
                ModBuilder.shorten("C:\\Users\\k\\src\\main\\java\\TestMod.java:7: error: cannot find symbol"));
    }
}
