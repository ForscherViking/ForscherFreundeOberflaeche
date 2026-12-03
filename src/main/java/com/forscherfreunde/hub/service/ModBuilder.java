package com.forscherfreunde.hub.service;

import com.forscherfreunde.hub.model.Program;
import com.forscherfreunde.hub.model.UserProfile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Baut die fertige, lauffähige Mod eines Code-Camps ({@code gradlew remapJar}) – für den Export auf
 * USB-Stick, bei dem aus rechtlichen Gründen nicht das ganze Projekt, sondern nur die gebaute Mod
 * mitgegeben wird.
 *
 * <p>Gradle braucht ein JDK in einer Version, die zur Gradle-Version des Projekts passt (z. B. Gradle 8.3:
 * Java 17–20). Gesucht wird dort, wo IntelliJ und gängige Installer JDKs ablegen.
 */
public final class ModBuilder {

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    private static final long TIMEOUT_MINUTES = 15;
    private static final Pattern GRADLE_VERSION = Pattern.compile("gradle-(\\d+)\\.(\\d+)");
    private static final Pattern RELEASE = Pattern.compile("options\\.release\\s*=\\s*(\\d+)");
    private static final Pattern JAVA_VERSION = Pattern.compile("JAVA_VERSION=\"(\\d+)(?:\\.\\d+)*");

    /** Build fehlgeschlagen; {@link #existingJar()} ist eine ältere, schon gebaute Mod (oder {@code null}). */
    public static final class BuildFailedException extends IOException {
        private final transient Path existingJar;

        BuildFailedException(String message, Path existingJar) {
            super(message);
            this.existingJar = existingJar;
        }

        public Path existingJar() { return existingJar; }
    }

    private ModBuilder() { }

    /** Baut die Mod und liefert die fertige JAR-Datei. */
    public static Path build(UserProfile p, Progress progress) throws IOException {
        Path project = p.modulePath();
        Path gradlew = project.resolve(WINDOWS ? "gradlew.bat" : "gradlew");
        Path existing = newestJar(project);
        if (!Files.isRegularFile(gradlew)) {
            throw new BuildFailedException("Im Projekt fehlt " + gradlew.getFileName() + " – die Mod kann nicht gebaut werden.", existing);
        }
        int[] javaRange = supportedJava(project);
        Path jdk = findJdk(javaRange[0], javaRange[1]);
        if (jdk == null) {
            throw new BuildFailedException("Es wurde kein passendes Java (JDK " + javaRange[0] + "–" + javaRange[1]
                    + ") gefunden. Öffne das Projekt einmal in IntelliJ oder installiere ein JDK " + javaRange[0] + ".", existing);
        }

        long started = System.currentTimeMillis();
        progress.update("Mod wird gebaut … (das kann ein paar Minuten dauern)", -1);
        Result r = runGradle(project, gradlew, jdk, true, progress);          // zuerst ohne Internet aus dem Cache
        if (!r.ok && !r.compileError) r = runGradle(project, gradlew, jdk, false, progress); // sonst mit Internet
        Path jar = newestJar(project);
        if (r.ok && jar != null && Files.getLastModifiedTime(jar).toMillis() >= started - 2000) return jar;

        String message = r.compileError
                ? "Dein Code hat noch einen Fehler, deshalb kann die Mod nicht gebaut werden:\n\n" + r.summary
                + "\n\nBitte behebe ihn in IntelliJ und versuche es dann noch einmal."
                : "Die Mod konnte nicht gebaut werden." + (r.summary.isEmpty() ? "" : "\n\n" + r.summary);
        throw new BuildFailedException(message, existing);
    }

    private record Result(boolean ok, boolean compileError, String summary) { }

    private static Result runGradle(Path project, Path gradlew, Path jdk, boolean offline, Progress progress)
            throws IOException {
        List<String> cmd = new ArrayList<>();
        if (WINDOWS) {
            cmd.addAll(List.of("cmd", "/c", gradlew.getFileName().toString()));
        } else {
            cmd.add(gradlew.toString());
        }
        cmd.addAll(List.of("remapJar", "--no-daemon", "--console=plain"));
        if (offline) cmd.add("--offline");
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(project.toFile()).redirectErrorStream(true);
        pb.environment().put("JAVA_HOME", jdk.toString());
        pb.environment().remove("_JAVA_OPTIONS");
        Process proc = pb.start();

        Deque<String> tail = new ArrayDeque<>();
        List<String> errors = new ArrayList<>();
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    if (tail.size() >= 40) tail.removeFirst();
                    tail.addLast(line);
                    if (line.startsWith("> Task ")) {
                        progress.update("Mod wird gebaut … " + line.substring(7).replaceFirst("^:", ""), -1);
                    }
                    if (line.contains(".java:") && line.contains("error:") && errors.size() < 3) errors.add(shorten(line));
                }
            } catch (IOException ignored) { }
        }, "ffhub-gradle-output");
        reader.setDaemon(true);
        reader.start();
        try {
            if (!proc.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                proc.destroyForcibly();
                return new Result(false, false, "Der Bau hat zu lange gedauert (über " + TIMEOUT_MINUTES + " Minuten).");
            }
            reader.join(2000);
        } catch (InterruptedException e) {
            proc.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Abgebrochen", e);
        }
        boolean ok = proc.exitValue() == 0;
        boolean compile = !errors.isEmpty();
        String summary = compile ? String.join("\n", errors) : lastMeaningful(tail);
        return new Result(ok, compile, summary);
    }

    /** „C:\...\src\main\java\net\…\TestMod.java:44: error: ';' expected“ → „TestMod.java, Zeile 44: ';' expected“. */
    static String shorten(String line) {
        Matcher m = Pattern.compile("([^\\\\/]+\\.java):(\\d+): error: (.*)").matcher(line);
        return m.find() ? m.group(1) + ", Zeile " + m.group(2) + ": " + m.group(3) : line.strip();
    }

    private static String lastMeaningful(Deque<String> tail) {
        List<String> lines = new ArrayList<>(tail);
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith("* What went wrong:") && i + 1 < lines.size()) return lines.get(i + 1).strip();
        }
        return lines.isEmpty() ? "" : lines.get(lines.size() - 1).strip();
    }

    /** Neueste fertige Mod in {@code build/libs} (ohne -sources/-dev). */
    public static Path newestJar(Path project) {
        Path libs = project.resolve("build").resolve("libs");
        if (!Files.isDirectory(libs)) return null;
        List<Path> jars = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(libs, "*.jar")) {
            for (Path j : ds) {
                String n = j.getFileName().toString();
                if (!n.endsWith("-sources.jar") && !n.endsWith("-dev.jar") && !n.endsWith("-dev-shadow.jar")) jars.add(j);
            }
        } catch (IOException e) {
            return null;
        }
        jars.sort(Comparator.comparingLong(ModBuilder::mtime).reversed());
        return jars.isEmpty() ? null : jars.get(0);
    }

    private static long mtime(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    /**
     * Passende JDK-Versionen: mindestens die Java-Version, für die das Projekt kompiliert
     * ({@code options.release = N} in build.gradle, z. B. 17 bei Minecraft 1.20.2, 21 ab 1.20.5), höchstens
     * die neueste, auf der die Gradle-Version des Projekts laufen kann.
     */
    static int[] supportedJava(Path project) {
        int min = 17;
        try {
            Matcher m = RELEASE.matcher(Files.readString(project.resolve("build.gradle")));
            if (m.find()) min = Integer.parseInt(m.group(1));
        } catch (IOException | NumberFormatException ignored) { }
        int max = 20;
        try {
            String props = Files.readString(project.resolve("gradle/wrapper/gradle-wrapper.properties"));
            Matcher m = GRADLE_VERSION.matcher(props);
            if (m.find()) max = maxJavaForGradle(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
        } catch (IOException | NumberFormatException ignored) { }
        return new int[] {min, Math.max(min, max)};
    }

    /** Laut Gradle-Kompatibilitätsmatrix: höchste Java-Version, auf der Gradle laufen kann. */
    static int maxJavaForGradle(int major, int minor) {
        int v = major * 100 + minor;
        if (v < 703) return 16;
        if (v < 805) return 20;
        if (v < 808) return 21;
        if (v < 810) return 22;
        if (v < 814) return 23;
        return 24;
    }

    /**
     * Sucht ein JDK in [min, max]; bevorzugt min (die Version, für die das Projekt gebaut wird).
     * Mit {@code -Dffhub.jdk=<Pfad>} wird nur dieses JDK verwendet (passt es nicht: keins).
     */
    static Path findJdk(int min, int max) {
        List<Path> candidates = new ArrayList<>();
        String override = System.getProperty("ffhub.jdk");
        if (override != null && !override.isBlank()) {
            // Ausdrücklich vorgegebenes JDK gilt ausschließlich – sonst würde still ein anderes gewählt.
            Path p = Paths.get(override.strip());
            int v = jdkVersion(p);
            return v >= min && v <= max ? p : null;
        }
        String javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) candidates.add(Paths.get(javaHome));
        addChildren(candidates, Paths.get(System.getProperty("user.home"), ".jdks")); // von IntelliJ geladene JDKs
        if (WINDOWS) {
            for (String vendor : new String[] {"Java", "Eclipse Adoptium", "Amazon Corretto", "Microsoft", "Zulu", "BellSoft", "Semeru"}) {
                addChildren(candidates, Paths.get(Program.expand("%ProgramFiles%"), vendor));
            }
        } else {
            addChildren(candidates, Paths.get("/usr/lib/jvm"));
        }
        Path best = null;
        int bestScore = Integer.MAX_VALUE;
        for (Path c : candidates) {
            int v = jdkVersion(c);
            if (v < min || v > max) continue;
            int score = v - min; // möglichst nah an 17
            if (score < bestScore) {
                best = c;
                bestScore = score;
            }
        }
        return best;
    }

    private static void addChildren(List<Path> out, Path dir) {
        if (!Files.isDirectory(dir)) return;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) out.add(p);
        } catch (IOException ignored) { }
    }

    /** Hauptversion eines JDK (aus der Datei {@code release}), 0 wenn es kein JDK mit javac ist. */
    static int jdkVersion(Path home) {
        Path javac = home.resolve("bin").resolve(WINDOWS ? "javac.exe" : "javac");
        Path release = home.resolve("release");
        if (!Files.isRegularFile(javac) || !Files.isRegularFile(release)) return 0;
        try {
            Matcher m = JAVA_VERSION.matcher(Files.readString(release));
            if (!m.find()) return 0;
            int v = Integer.parseInt(m.group(1));
            return v == 1 ? 8 : v;
        } catch (IOException | NumberFormatException e) {
            return 0;
        }
    }

    /** Versionen aus gradle.properties für die Anleitung (Minecraft, Fabric Loader, Fabric API). */
    public static Properties versions(Path project) {
        Properties p = new Properties();
        try (var in = Files.newInputStream(project.resolve("gradle.properties"))) {
            p.load(in);
        } catch (IOException ignored) { }
        return p;
    }
}
