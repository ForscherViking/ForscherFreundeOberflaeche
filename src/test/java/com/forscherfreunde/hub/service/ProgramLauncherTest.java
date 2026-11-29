package com.forscherfreunde.hub.service;

import com.forscherfreunde.hub.model.Camp;
import com.forscherfreunde.hub.model.Program;
import com.forscherfreunde.hub.model.ProgramCatalog;
import com.forscherfreunde.hub.model.UserProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ProgramLauncherTest {

    private static Program paint() {
        return ProgramCatalog.load().all().stream().filter(p -> p.id().equals("paintnet")).findFirst().orElseThrow();
    }

    @Test
    void blankImagesLandInKidsFolderAndUntouchedOnesAreRemoved() throws Exception {
        UserProfile kid = new UserProfile("Malerin", Camp.STADT); // Minecraft-Profil: kein Code-Projekt
        Program paint = paint();
        Path a = ProgramLauncher.createBlankFile(paint, kid);
        Path b = ProgramLauncher.createBlankFile(paint, kid);
        assertEquals(kid.workDir().resolve("Meine Dateien").resolve("Bilder").resolve("block").resolve("mein_block_1.png"), a);
        assertEquals("mein_block_2.png", b.getFileName().toString());
        BufferedImage img = ImageIO.read(a.toFile());
        assertEquals(16, img.getWidth(), "Minecraft-Texturgröße");
        assertEquals(16, img.getHeight());
        assertTrue(img.getColorModel().hasAlpha());
        assertEquals(0, img.getRGB(5, 5) >>> 24, "transparenter Hintergrund");
        assertTrue(ProgramLauncher.recentFiles(kid, List.of(paint), 10).isEmpty(), "leere Vorlagen zählen nicht als Dateien");

        // Kind malt in Bild 2 und speichert
        Files.write(b, Files.readAllBytes(b));
        Files.setLastModifiedTime(b, FileTime.fromMillis(System.currentTimeMillis() + 5000));
        assertEquals(1, ProgramLauncher.cleanupUntouchedBlanks());
        assertFalse(Files.exists(a), "unbemaltes Bild wird weggeräumt");
        assertTrue(Files.exists(b), "bemaltes Bild bleibt");

        Files.writeString(b.resolveSibling("notizen.txt"), "x");
        List<ProgramLauncher.KidFile> files = ProgramLauncher.recentFiles(kid, List.of(paint), 10);
        assertEquals(1, files.size(), "nur Dateien mit passender Endung");
        assertEquals(b, files.get(0).path());
    }

    @Test
    void startsProgramWithFileInKidsFolder(@TempDir Path tmp) throws Exception {
        assumeTrue(!System.getProperty("os.name").toLowerCase().contains("win"));
        Path out = tmp.resolve("aufruf.txt");
        Path exe = tmp.resolve("malprogramm");
        Files.writeString(exe, "#!/bin/sh\necho \"$PWD|$1\" > '" + out + "'\n");
        Files.setPosixFilePermissions(exe, PosixFilePermissions.fromString("rwxr-xr-x"));
        Program fake = new com.google.gson.Gson().fromJson("{\"id\":\"x\",\"name\":\"Mal\",\"ordner\":\"Bilder\",\"pfade\":[\""
                + exe + "\"],\"neueDatei\":{\"name\":\"Bild\",\"endung\":\"png\",\"breite\":20,\"hoehe\":20}}", Program.class);
        UserProfile kid = new UserProfile("Starter", Camp.AI);
        assertEquals(ProgramLauncher.How.PROGRAM, ProgramLauncher.availability(fake));
        Path file = ProgramLauncher.createBlankFile(fake, kid);
        assertEquals(ProgramLauncher.How.PROGRAM, ProgramLauncher.open(fake, kid, file));
        for (int i = 0; i < 50 && !Files.exists(out); i++) TimeUnit.MILLISECONDS.sleep(100);
        String[] call = Files.readString(out).strip().split("\\|");
        assertEquals(ProgramLauncher.folder(fake, kid).toRealPath().toString(), Path.of(call[0]).toRealPath().toString(),
                "Arbeitsordner = Ordner des Kindes");
        assertEquals(file.toString(), call[1], "die neue Datei wird geöffnet");
    }

    @Test
    void namedBlankAndRename() throws Exception {
        UserProfile kid = new UserProfile("Namensgeberin", Camp.MODS);
        Program paint = paint();
        assertTrue(paint.strictNames());
        Path f = ProgramLauncher.createBlankFile(paint, kid, "rubin_schwert");
        assertEquals("rubin_schwert.png", f.getFileName().toString());
        assertThrowsMsg(() -> ProgramLauncher.createBlankFile(paint, kid, "rubin_schwert"), "schon");
        assertThrowsMsg(() -> ProgramLauncher.createBlankFile(paint, kid, "Rubin Schwert"), "Leerzeichen");

        Path renamed = ProgramLauncher.rename(paint, f, "smaragd_schwert");
        assertEquals("smaragd_schwert.png", renamed.getFileName().toString());
        assertFalse(Files.exists(f));
        assertTrue(Files.exists(renamed));
        assertThrowsMsg(() -> ProgramLauncher.rename(paint, renamed, "Smaragd"), "Kleinbuchstaben");

        Path other = ProgramLauncher.createBlankFile(paint, kid, "zweites");
        assertThrowsMsg(() -> ProgramLauncher.rename(paint, other, "smaragd_schwert"), "schon");
        assertTrue(ProgramLauncher.cleanupUntouchedBlanks() >= 1, "umbenannte, unbemalte Vorlage wird weiterhin aufgeräumt");
        assertFalse(Files.exists(renamed));
    }

    @Test
    void codeCampImagesGoStraightIntoProjectTextures() throws Exception {
        UserProfile kid = new UserProfile("Texturen", Camp.MODS);
        Path textures = kid.modulePath().resolve("src/main/resources/assets/forscherfreundemod/textures");
        Files.createDirectories(textures.resolve("block"));
        Files.writeString(kid.modulePath().resolve("src/main/resources/fabric.mod.json"), "{}");
        Program paint = paint();
        assertEquals(textures, ProgramLauncher.projectFolder(paint, kid), "* findet den Mod-Ordner");

        Program.Bildtyp item = paint.imageTypes().get(1);
        assertEquals("Item", item.name());
        assertEquals("mein_item_1", ProgramLauncher.suggestNewName(paint, kid, item));
        Path sword = ProgramLauncher.createBlankFile(paint, kid, "rubin_schwert", item);
        assertEquals(textures.resolve("item").resolve("rubin_schwert.png"), sword,
                "landet direkt im Ressourcen-Ordner des IntelliJ-Projekts (Ordner wird angelegt)");
        assertTrue(ProgramLauncher.isInProject(sword, kid));

        Path ore = ProgramLauncher.createBlankFile(paint, kid, "rubin_erz", paint.imageTypes().get(0));
        assertEquals(textures.resolve("block").resolve("rubin_erz.png"), ore);
        Files.setLastModifiedTime(sword, FileTime.fromMillis(System.currentTimeMillis() + 5000));
        Files.setLastModifiedTime(ore, FileTime.fromMillis(System.currentTimeMillis() + 6000));
        ProgramLauncher.cleanupUntouchedBlanks();
        List<ProgramLauncher.KidFile> files = ProgramLauncher.recentFiles(kid, List.of(paint), 10);
        assertEquals(List.of("rubin_erz.png", "rubin_schwert.png"),
                files.stream().map(f -> f.path().getFileName().toString()).toList());
        assertEquals(List.of("Block", "Item"), files.stream().map(ProgramLauncher.KidFile::typeName).toList());
    }

    @Test
    void projectFolderMissingFallsBackToMyFiles() {
        UserProfile kid = new UserProfile("OhneProjekt", Camp.AI);
        Program paint = paint();
        assertEquals(null, ProgramLauncher.projectFolder(paint, kid));
        assertEquals(kid.workDir().resolve("Meine Dateien/Bilder/item"),
                ProgramLauncher.targetDir(paint, kid, paint.imageTypes().get(1)));
    }

    private static void assertThrowsMsg(org.junit.jupiter.api.function.Executable ex, String part) {
        Exception e = org.junit.jupiter.api.Assertions.assertThrows(Exception.class, ex);
        assertTrue(e.getMessage().contains(part), "Meldung: " + e.getMessage());
    }

    @Test
    void notInstalledWithoutFallback() {
        Program none = new com.google.gson.Gson().fromJson(
                "{\"id\":\"y\",\"name\":\"Fehlt\",\"pfade\":[\"/gibt/es/nicht.exe\"]}", Program.class);
        assertEquals(null, ProgramLauncher.availability(none));
    }
}
