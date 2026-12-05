package com.forscherfreunde.hub.model;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProgramCatalogTest {

    @Test
    void defaultListIsValid() {
        List<Program> all = ProgramCatalog.parse(ProgramCatalog.defaults());
        assertEquals(List.of("paintnet", "blockbench", "mblock", "spike"), all.stream().map(Program::id).toList());
        Program paint = all.get(0);
        assertNotNull(paint.newFile(), "Paint.NET legt neue Bilder im Ordner des Kindes an");
        assertEquals("png", paint.newFile().endung());
        assertEquals(16, paint.newFile().breite());
        assertTrue(paint.newFile().transparent());
        assertEquals(List.of("Block", "Item"), paint.imageTypes().stream().map(Program.Bildtyp::name).toList());
        assertEquals(List.of("block", "item"), paint.imageTypes().stream().map(Program.Bildtyp::folder).toList());
        assertEquals("src/main/resources/assets/*/textures", paint.projectFolder());
        assertEquals("paintdotnet:", paint.protocol());
        assertEquals("Bilder", paint.folderName());
        assertFalse(paint.singleInstance(), "Paint.NET öffnet Dateien in der laufenden Instanz");
        Program mblock = all.get(2);
        assertTrue(mblock.singleInstance());
        assertEquals("https://ide.mblock.cc", mblock.webUrl());
        assertEquals("mBlock.exe", mblock.processName());
    }

    @Test
    void writesDefaultsOnFirstLoadAndReportsBrokenFile() throws IOException {
        Files.deleteIfExists(ProgramCatalog.file());
        ProgramCatalog c = ProgramCatalog.load();
        assertTrue(Files.exists(ProgramCatalog.file()), "Standardliste wird zum Bearbeiten abgelegt");
        assertNull(c.problem());
        assertEquals(4, c.all().size());

        Files.writeString(ProgramCatalog.file(), "{ kaputt");
        ProgramCatalog broken = ProgramCatalog.load();
        assertNotNull(broken.problem());
        assertEquals(4, broken.all().size(), "bei kaputter Datei: eingebaute Liste");
        Files.delete(ProgramCatalog.file());
    }

    private static String oldFile() throws IOException {
        try (InputStream in = ProgramCatalogTest.class.getResourceAsStream("/programme-v2.0.7.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void upgradesFileFromOlderHubVersion() throws IOException {
        // programme.json, wie v2.0.7 sie auf den Laptops angelegt hat: ohne Block/Item-Abfrage, 1280×720 weiß
        String old = oldFile();
        Program before = ProgramCatalog.parse(old).get(0);
        assertTrue(before.imageTypes().isEmpty());

        String upgraded = ProgramCatalog.upgrade(old);
        assertNotNull(upgraded, "alte Datei wird ergänzt");
        Program paint = ProgramCatalog.parse(upgraded).get(0);
        assertEquals(List.of("block", "item"), paint.imageTypes().stream().map(Program.Bildtyp::folder).toList());
        assertEquals("src/main/resources/assets/*/textures", paint.projectFolder());
        assertEquals(16, paint.newFile().breite());
        assertEquals(16, paint.newFile().hoehe());
        assertTrue(paint.newFile().transparent());
        assertNull(ProgramCatalog.upgrade(upgraded), "nur einmal");
        assertNull(ProgramCatalog.upgrade(ProgramCatalog.defaults()), "aktuelle Standardliste bleibt unverändert");
    }

    @Test
    void upgradeKeepsOwnChanges() {
        String own = """
                {"programme":[
                  {"id":"paintnet","name":"Malen","pfade":["D:/paint/paintdotnet.exe"],
                   "neueDatei":{"name":"bild","endung":"png","breite":32,"hoehe":32},"camps":["CampMinecraftMods"]},
                  {"id":"eigenes","name":"Eigenes Programm"}
                ]}""";
        List<Program> l = ProgramCatalog.parse(ProgramCatalog.upgrade(own));
        Program paint = l.get(0);
        assertEquals("Malen", paint.title());
        assertEquals(32, paint.newFile().breite(), "selbst gewählte Größe bleibt");
        assertTrue(paint.isForCamp("CampMinecraftMods"));
        assertFalse(paint.isForCamp("CampMinecraftAI"), "eigene Camp-Auswahl bleibt");
        assertEquals(2, paint.imageTypes().size(), "fehlende Block/Item-Abfrage wird ergänzt");
        assertEquals(2, l.size(), "eigene Programme bleiben, gelöschte kommen nicht zurück");
        assertEquals("Eigenes Programm", l.get(1).title());
    }

    @Test
    void loadUpgradesFileOnDiskWithBackup() throws IOException {
        Files.createDirectories(ProgramCatalog.file().getParent());
        Files.writeString(ProgramCatalog.file(), oldFile());
        ProgramCatalog c = ProgramCatalog.load();
        assertNull(c.problem());
        assertEquals(2, c.all().get(0).imageTypes().size());
        assertTrue(Files.readString(ProgramCatalog.file()).contains("\"standardStand\""));
        java.nio.file.Path bak = ProgramCatalog.file().resolveSibling("programme.json.bak");
        assertTrue(Files.exists(bak), "Sicherung der alten Datei");
        Files.delete(ProgramCatalog.file());
        Files.delete(bak);
    }

    @Test
    void filtersByCampAndSanitisesFolder() {
        List<Program> l = ProgramCatalog.parse("""
                {"programme":[
                  {"id":"a","name":"Nur Mods","camps":["CampMinecraftMods"],"ordner":"..\\\\..\\\\Windows"},
                  {"id":"b","name":"Alle"},
                  {"name":"ohne id"}
                ]}""");
        assertEquals(2, l.size(), "Einträge ohne id werden ignoriert");
        assertTrue(l.get(0).isForCamp("campminecraftmods"));
        assertFalse(l.get(0).isForCamp("CampMinecraftAI"));
        assertTrue(l.get(1).isForCamp("Zukunftslabor"));
        assertFalse(l.get(0).folderName().contains("\\\\"), "kein Ausbruch aus dem Profilordner");
        assertFalse(l.get(0).folderName().startsWith("."));
        assertEquals("Alle", l.get(1).folderName());
    }

    @Test
    void expandsEnvironmentVariables() {
        String home = System.getenv("HOME");
        if (home != null) assertEquals(home + "/x", Program.expand("%HOME%/x"));
        assertEquals("%GIBT_ES_NICHT_123%/x", Program.expand("%GIBT_ES_NICHT_123%/x"));
    }
}
