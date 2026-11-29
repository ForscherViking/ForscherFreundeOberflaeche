package com.forscherfreunde.hub.service;

import com.forscherfreunde.hub.AppPaths;
import com.forscherfreunde.hub.model.Camp;
import com.forscherfreunde.hub.model.UserProfile;

import java.io.BufferedOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Speichert das Ergebnis eines Kindes als ZIP auf einen USB-Stick.
 *
 * <ul>
 *   <li><b>Code-Camps:</b> aus rechtlichen Gründen <em>nicht</em> das Projekt mit Quellcode und Vorlage,
 *       sondern nur die gebaute, lauffähige Mod ({@link ModBuilder}), die selbst erstellten Ressourcen
 *       (alles unter {@code src/main/resources}, was nicht unverändert aus der Vorlage stammt) und
 *       „Meine Dateien“.</li>
 *   <li><b>Minecraft-Camps:</b> alle Welten des Profils und „Meine Dateien“.</li>
 * </ul>
 * Dazu kommt immer eine LIESMICH.txt mit der Anleitung für zu Hause.
 */
public final class ExportService {

    public static final String FOLDER = "ForscherFreunde";
    public static final String MOD_FOLDER = "Mod";
    public static final String RESOURCES_FOLDER = "Eigene Ressourcen";

    /** Was exportiert wird. */
    public record Plan(List<Entry> files, long bytes, int worlds, int myFiles, int ownResources) {
        public boolean isEmpty() { return files.isEmpty(); }
    }

    /** Eine Datei und ihr Name im ZIP. */
    public record Entry(Path file, String zipName) { }

    private ExportService() { }

    /** Ermittelt die zu speichernden Dateien (ohne Mod – die wird erst gebaut). */
    public static Plan plan(UserProfile p) throws IOException {
        return plan(p, null);
    }

    /** Ermittelt die zu speichernden Dateien; {@code modJar} = gebaute Mod (nur Code-Camps). */
    public static Plan plan(UserProfile p, Path modJar) throws IOException {
        List<Entry> files = new ArrayList<>();
        long[] bytes = {0};
        int worlds = 0;
        int own = 0;
        if (p.isCodeProfile()) {
            if (modJar != null) {
                files.add(new Entry(modJar, MOD_FOLDER + "/" + modJar.getFileName()));
                bytes[0] += Files.size(modJar);
            }
            Path res = resourcesDir(p);
            for (Path f : ownResources(p)) {
                files.add(new Entry(f, RESOURCES_FOLDER + "/" + zipPath(res.relativize(f))));
                bytes[0] += Files.size(f);
                own++;
            }
        } else {
            Path source = MinecraftWorlds.worldsDir(p);
            if (Files.isDirectory(source)) {
                Files.walkFileTree(source, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                        if (a.isRegularFile() && !file.getFileName().toString().equals("session.lock")) {
                            files.add(new Entry(file, "Welten/" + zipPath(source.relativize(file))));
                            bytes[0] += a.size();
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException e) { return FileVisitResult.CONTINUE; }
                });
                try (var s = Files.list(source)) {
                    worlds = (int) s.filter(Files::isDirectory).count();
                }
            }
        }
        // Bilder, mBlock-/Blockbench-Projekte usw. aus dem Programme-Bereich
        int myFiles = 0;
        Path mine = ProgramLauncher.filesDir(p);
        if (Files.isDirectory(mine)) {
            try (var s = Files.walk(mine)) {
                for (Path f : (Iterable<Path>) s.filter(Files::isRegularFile)::iterator) {
                    files.add(new Entry(f, ProgramLauncher.FILES_FOLDER + "/" + zipPath(mine.relativize(f))));
                    bytes[0] += Files.size(f);
                    myFiles++;
                }
            }
        }
        return new Plan(files, bytes[0], worlds, myFiles, own);
    }

    static Path resourcesDir(UserProfile p) {
        return p.modulePath().resolve("src").resolve("main").resolve("resources");
    }

    /**
     * Selbst erstellte oder veränderte Ressourcen: alles unter {@code src/main/resources}, was es in der
     * Vorlage nicht gibt oder was sich vom Original unterscheidet. Fehlt die Vorlage auf dem Laptop,
     * werden nur Texturen genommen, die deutlich nach dem Anlegen des Profils entstanden sind.
     */
    public static List<Path> ownResources(UserProfile p) throws IOException {
        Path res = resourcesDir(p);
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(res)) return out;
        Path tpl = AppPaths.codeTemplates().resolve(p.getModuleName()).resolve("src").resolve("main").resolve("resources");
        List<Path> all;
        try (var s = Files.walk(res)) {
            all = s.filter(Files::isRegularFile).toList();
        }
        if (Files.isDirectory(tpl)) {
            for (Path f : all) {
                Path original = tpl.resolve(res.relativize(f).toString());
                if (Files.isRegularFile(original) && Files.size(original) == Files.size(f)
                        && Files.mismatch(original, f) == -1) {
                    continue; // unverändert aus der Vorlage
                }
                out.add(f);
            }
        } else {
            long baseline = Long.MAX_VALUE;
            for (Path f : all) baseline = Math.min(baseline, Files.getLastModifiedTime(f).toMillis());
            for (Path f : all) {
                boolean texture = zipPath(res.relativize(f)).contains("/textures/");
                if (texture && Files.getLastModifiedTime(f).toMillis() > baseline + 120_000) out.add(f);
            }
        }
        return out;
    }

    private static String zipPath(Path rel) {
        return rel.toString().replace('\\', '/');
    }

    /**
     * Schreibt das ZIP nach {@code <ziel>/ForscherFreunde/}. Erst als {@code .part}, dann geprüft
     * und umbenannt – eine fertige {@code .zip} auf dem Stick ist also immer vollständig.
     *
     * @return Pfad der fertigen ZIP-Datei
     */
    public static Path export(UserProfile p, Path targetRoot, Progress progress) throws IOException {
        return export(p, targetRoot, progress, null);
    }

    /** @param modJar gebaute Mod – bei Code-Camps Pflicht ({@link ModBuilder#build}) */
    public static Path export(UserProfile p, Path targetRoot, Progress progress, Path modJar) throws IOException {
        if (p.isCodeProfile() && (modJar == null || !Files.isRegularFile(modJar))) {
            throw new IOException("Die Mod wurde noch nicht gebaut.");
        }
        if (!p.isCodeProfile()) MinecraftWorlds.syncToProfile(p, progress);
        Plan plan = plan(p, modJar);
        if (plan.isEmpty()) {
            throw new IOException(p.isCodeProfile() ? "Es gibt noch nichts zum Speichern."
                    : "Es gibt noch keine Minecraft-Welten zum Speichern.");
        }
        long free = Files.getFileStore(targetRoot).getUsableSpace();
        if (free < plan.bytes() * 0.6 + 2_000_000) {
            throw new IOException(String.format("Auf dem USB-Stick ist nicht genug Platz (ca. %d MB nötig, %d MB frei).",
                    Math.round(plan.bytes() * 0.6 / 1e6) + 2, free / 1_000_000));
        }

        Path dir = targetRoot.resolve(FOLDER);
        Files.createDirectories(dir);
        Path zip = uniqueName(dir, baseName(p));
        Path part = zip.resolveSibling(zip.getFileName() + ".part");
        int written = 0;
        try {
            try (FileOutputStream fos = new FileOutputStream(part.toFile());
                 ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(fos, 1 << 18), StandardCharsets.UTF_8)) {
                out.setLevel(Deflater.BEST_SPEED); // schwache CPUs; Welten sind ohnehin schon komprimiert
                writeEntry(out, "LIESMICH.txt", readme(p, plan).getBytes(StandardCharsets.UTF_8));
                written++;
                long done = 0;
                byte[] buf = new byte[1 << 16];
                for (Entry entry : plan.files()) {
                    Path f = entry.file();
                    ZipEntry e = new ZipEntry(entry.zipName());
                    e.setLastModifiedTime(Files.getLastModifiedTime(f));
                    out.putNextEntry(e);
                    try (InputStream in = Files.newInputStream(f)) {
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            done += n;
                        }
                    }
                    out.closeEntry();
                    written++;
                    progress.update("Wird auf den USB-Stick geschrieben …", plan.bytes() == 0 ? -1 : done / (double) plan.bytes());
                }
                out.finish();
                out.flush();
                fos.getFD().sync(); // wirklich auf den Stick schreiben, nicht nur in den Cache
            }
            progress.update("Wird überprüft …", -1);
            try (ZipFile check = new ZipFile(part.toFile(), StandardCharsets.UTF_8)) {
                if (check.size() != written) throw new IOException("Die Datei auf dem USB-Stick ist unvollständig.");
            }
            Files.move(part, zip, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.deleteIfExists(part);
            String msg = e.getMessage() != null && e.getMessage().toLowerCase().contains("space")
                    ? "Auf dem USB-Stick ist nicht genug Platz." : e.getMessage();
            throw new IOException("Speichern auf dem USB-Stick fehlgeschlagen: " + msg
                    + "\nWurde der Stick zu früh abgezogen?", e);
        }
        return zip;
    }

    static String baseName(UserProfile p) {
        Camp c = p.module();
        String camp = c != null ? c.title() : p.getModuleName();
        String raw = p.getName() + " - " + camp + " - " + LocalDate.now();
        return raw.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
    }

    private static Path uniqueName(Path dir, String base) {
        Path p = dir.resolve(base + ".zip");
        for (int i = 2; Files.exists(p); i++) p = dir.resolve(base + " (" + i + ").zip");
        return p;
    }

    private static void writeEntry(ZipOutputStream out, String name, byte[] data) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(data);
        out.closeEntry();
    }

    /** Java-Version, die eine Minecraft-Version braucht (1.20.5+: 21, 1.18–1.20.4: 17). */
    public static String javaFor(String mcVersion) {
        try {
            String[] v = mcVersion.split("\\.");
            int minor = Integer.parseInt(v[1]);
            int patch = v.length > 2 ? Integer.parseInt(v[2].replaceAll("\\D.*", "")) : 0;
            if (minor > 20 || (minor == 20 && patch >= 5)) return "21";
            if (minor >= 18) return "17";
            return minor == 17 ? "16" : "8";
        } catch (RuntimeException e) {
            return "17";
        }
    }

    static String readme(UserProfile p, Plan plan) {
        Camp c = p.module();
        String camp = c != null ? c.title() : p.getModuleName();
        StringBuilder sb = new StringBuilder();
        sb.append("Hallo ").append(p.getName()).append("!\r\n\r\n")
          .append("Das ist dein Ergebnis aus dem ForscherFreunde-Camp \"").append(camp).append("\" vom ")
          .append(LocalDate.now()).append(".\r\n\r\n");
        if (p.isCodeProfile()) {
            java.util.Properties v = ModBuilder.versions(p.modulePath());
            String mc = v.getProperty("minecraft_version", "1.20.2").strip();
            String loader = v.getProperty("loader_version", "").strip();
            String api = v.getProperty("fabric_version", "").strip();
            String javaMajor = javaFor(mc);
            sb.append("Im Ordner \"").append(MOD_FOLDER).append("\" liegt deine fertige Mod. So spielst du sie zu Hause:\r\n\r\n")
              .append("Du brauchst: Minecraft Java Edition (Version ").append(mc).append(").\r\n\r\n")
              .append("1. Diese ZIP-Datei entpacken (Rechtsklick -> \"Alle extrahieren\").\r\n\r\n")
              .append("2. Java ").append(javaMajor).append(" installieren (wird fuer den Fabric-Installer gebraucht;\r\n")
              .append("   Minecraft selbst bringt sein eigenes Java mit):\r\n")
              .append("   https://adoptium.net/temurin/releases/?version=").append(javaMajor).append("\r\n")
              .append("   -> Windows, x64, \"JDK\", Datei mit der Endung .msi herunterladen und installieren.\r\n\r\n")
              .append("3. Fabric Loader installieren:\r\n")
              .append("   https://fabricmc.net/use/installer/\r\n")
              .append("   -> Installer herunterladen und starten, Minecraft-Version ").append(mc)
              .append(loader.isEmpty() ? "" : " und Loader-Version " + loader + " (oder neuer)")
              .append(" waehlen,\r\n      \"Installieren\" klicken.\r\n\r\n")
              .append("4. Fabric API herunterladen (die Version fuer Minecraft ").append(mc)
              .append(api.isEmpty() ? "" : ", z. B. " + api).append("):\r\n")
              .append("   https://modrinth.com/mod/fabric-api/versions?g=").append(mc).append("\r\n\r\n")
              .append("5. Windows-Taste + R druecken, %appdata%\\.minecraft\\mods eingeben, Enter.\r\n")
              .append("   (Gibt es den Ordner noch nicht, im Ordner .minecraft einen neuen Ordner \"mods\" anlegen.)\r\n\r\n")
              .append("6. Die Fabric-API-Datei und deine Mod aus dem Ordner \"").append(MOD_FOLDER)
              .append("\" in diesen mods-Ordner kopieren.\r\n\r\n")
              .append("7. Minecraft Launcher oeffnen (https://www.minecraft.net/download), das Profil\r\n")
              .append("   \"fabric-loader-").append(mc).append("\" auswaehlen und \"Spielen\" klicken.\r\n");
            if (plan != null && plan.ownResources() > 0) {
                sb.append("\r\nIm Ordner \"").append(RESOURCES_FOLDER)
                  .append("\" findest du die Bilder (Texturen) und Dateien, die du im Camp selbst gemacht hast.\r\n");
            }
            sb.append("\r\nHinweis fuer Eltern: Die Mod laeuft nur mit Fabric und der passenden Minecraft-Version.\r\n");
        } else {
            sb.append("So spielst du deine Welten zu Hause:\r\n\r\n")
              .append("Du brauchst: Minecraft Java Edition.\r\n\r\n")
              .append("1. Diese ZIP-Datei entpacken (Rechtsklick -> \"Alle extrahieren\").\r\n")
              .append("2. Windows-Taste + R druecken, %appdata%\\.minecraft\\saves eingeben, Enter.\r\n")
              .append("   (Gibt es den Ordner noch nicht, Minecraft einmal starten und wieder schliessen.)\r\n")
              .append("3. Die Ordner aus \"Welten\" in diesen saves-Ordner kopieren.\r\n")
              .append("4. Minecraft starten -> Einzelspieler: deine Welten sind da!\r\n");
        }
        if (plan == null || plan.myFiles() > 0) {
            sb.append("\r\nIm Ordner \"").append(ProgramLauncher.FILES_FOLDER)
              .append("\" findest du deine Bilder und Projekte aus Paint.NET, mBlock, Blockbench & Co.\r\n");
        }
        sb.append("\r\nViel Spass beim Weiterforschen!\r\nDein ForscherFreunde-Team\r\n");
        return sb.toString();
    }
}
