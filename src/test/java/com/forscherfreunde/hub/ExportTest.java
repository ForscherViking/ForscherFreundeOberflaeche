package com.forscherfreunde.hub;

import com.forscherfreunde.hub.model.Camp;
import com.forscherfreunde.hub.model.UserProfile;
import com.forscherfreunde.hub.service.ExportService;
import com.forscherfreunde.hub.service.MinecraftWorlds;
import com.forscherfreunde.hub.service.Progress;
import com.forscherfreunde.hub.service.UsbDrives;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExportTest {

    @TempDir Path stick;

    private static void write(Path p, String content) throws IOException {
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    private static Set<String> entries(Path zip) throws IOException {
        try (ZipFile z = new ZipFile(zip.toFile())) {
            Set<String> s = new TreeSet<>();
            Collections.list(z.entries()).forEach(e -> s.add(e.getName()));
            return s;
        }
    }

    @Test
    void codeCampExportsOnlyBuiltModAndOwnResources() throws IOException {
        // Vorlage auf dem Laptop
        Path tplRes = AppPaths.codeTemplates().resolve("CampMinecraftMods/src/main/resources");
        write(tplRes.resolve("assets/forscherfreundemod/textures/item/ruby.png"), "rubin-original");
        write(tplRes.resolve("assets/forscherfreundemod/textures/item/ruby_sword.png"), "schwert-original");
        write(tplRes.resolve("assets/forscherfreundemod/lang/de_de.json"), "{}");
        write(tplRes.resolve("fabric.mod.json"), "{\"id\":\"x\"}");

        UserProfile p = new UserProfile("Exporta", Camp.MODS);
        Path m = p.modulePath();
        Path res = m.resolve("src/main/resources");
        write(m.resolve("src/main/java/net/forscherfreunde/mod/TestMod.java"), "class TestMod {}");
        write(m.resolve("build.gradle"), "plugins {}");
        write(m.resolve("run/saves/Testwelt/level.dat"), "welt");
        write(res.resolve("assets/forscherfreundemod/textures/item/ruby.png"), "rubin-original");        // unverändert
        write(res.resolve("assets/forscherfreundemod/textures/item/ruby_sword.png"), "umgefaerbt");      // verändert
        write(res.resolve("assets/forscherfreundemod/textures/item/smaragd_schwert.png"), "neu");       // neu
        write(res.resolve("assets/forscherfreundemod/lang/de_de.json"), "{\"item\":\"Smaragdschwert\"}"); // verändert
        write(res.resolve("fabric.mod.json"), "{\"id\":\"x\"}");                                    // unverändert
        write(p.workDir().resolve("Meine Dateien/Bilder/skizze.png"), "bild");
        Path jar = m.resolve("build/libs/camp-minecraft-mods-1.0.0.jar");
        write(jar, "mod");
        write(m.resolve("gradle.properties"), "minecraft_version=1.20.2\nloader_version=0.14.24\nfabric_version=0.90.7+1.20.2\n");

        assertThrows(IOException.class, () -> ExportService.export(p, stick, Progress.NONE), "ohne gebaute Mod kein Export");
        Path zip = ExportService.export(p, stick, Progress.NONE, jar);
        assertTrue(zip.getFileName().toString().startsWith("Exporta - Camp Minecraft Mods - "));
        assertEquals(Set.of("LIESMICH.txt",
                "Mod/camp-minecraft-mods-1.0.0.jar",
                "Eigene Ressourcen/assets/forscherfreundemod/textures/item/ruby_sword.png",
                "Eigene Ressourcen/assets/forscherfreundemod/textures/item/smaragd_schwert.png",
                "Eigene Ressourcen/assets/forscherfreundemod/lang/de_de.json",
                "Meine Dateien/Bilder/skizze.png"), entries(zip),
                "kein Quellcode, keine Vorlage, keine Laufzeit – nur Mod und Selbstgemachtes");
        try (ZipFile z = new ZipFile(zip.toFile())) {
            String readme = new String(z.getInputStream(z.getEntry("LIESMICH.txt")).readAllBytes());
            assertTrue(readme.contains("https://fabricmc.net/use/installer/"), readme);
            assertTrue(readme.contains("https://adoptium.net/temurin/releases/?version=17"), "Java-Link");
            assertTrue(readme.contains("https://modrinth.com/mod/fabric-api/versions?g=1.20.2"), "Fabric-API-Link");
            assertTrue(readme.contains("1.20.2"));
            assertTrue(readme.contains("0.90.7+1.20.2"));
            assertTrue(readme.contains(".minecraft\\mods"));
        }
        try (var s = Files.list(zip.getParent())) {
            assertTrue(s.noneMatch(f -> f.toString().endsWith(".part")), "keine halbfertigen Dateien");
        }
        Path second = ExportService.export(p, stick, Progress.NONE, jar);
        assertNotEquals(zip, second, "vorhandene Datei wird nicht überschrieben");
        assertTrue(second.getFileName().toString().endsWith("(2).zip"));
    }

    @Test
    void minecraftWorldsIncludingCurrentStateFromRunningGame() throws IOException {
        UserProfile p = new UserProfile("Exportb", Camp.STADT);
        write(MinecraftWorlds.worldsDir(p).resolve("Burg/level.dat"), "alt");
        MinecraftWorlds.checkIn(p, Progress.NONE);
        Path saves = AppPaths.minecraftSaves();
        write(saves.resolve("Burg/level.dat"), "neu gebaut");
        write(saves.resolve("Burg/session.lock"), "gesperrt");
        write(saves.resolve("Insel/level.dat"), "insel");
        try {
            Path zip = ExportService.export(p, stick, Progress.NONE);
            assertEquals(Set.of("LIESMICH.txt", "Welten/Burg/level.dat", "Welten/Insel/level.dat"), entries(zip));
            try (ZipFile z = new ZipFile(zip.toFile())) {
                String readme = new String(z.getInputStream(z.getEntry("LIESMICH.txt")).readAllBytes());
                assertTrue(readme.contains(".minecraft\\saves"), "Anleitung für die Welten");
            }
            try (ZipFile z = new ZipFile(zip.toFile())) {
                assertEquals("neu gebaut", new String(z.getInputStream(z.getEntry("Welten/Burg/level.dat")).readAllBytes()));
            }
            assertTrue(Files.exists(saves.resolve("Insel/level.dat")), "Welten bleiben im Spiel");
        } finally {
            MinecraftWorlds.checkOut(Progress.NONE);
        }
    }

    @Test
    void javaVersionForMinecraft() {
        assertEquals("17", ExportService.javaFor("1.20.2"));
        assertEquals("21", ExportService.javaFor("1.20.5"));
        assertEquals("21", ExportService.javaFor("1.21.4"));
        assertEquals("17", ExportService.javaFor("1.18"));
    }

    @Test
    void nothingToExport() {
        UserProfile p = new UserProfile("Exportc", Camp.LABOR);
        assertThrows(IOException.class, () -> ExportService.export(p, stick, Progress.NONE));
        assertFalse(Files.exists(stick.resolve("ForscherFreunde").resolve("x")));
    }

    @Test
    void detectsConfiguredDrives() {
        String old = System.getProperty("ffhub.usbDrives");
        try {
            System.setProperty("ffhub.usbDrives", stick + ";" + stick.resolve("gibt-es-nicht"));
            List<UsbDrives.Drive> d = UsbDrives.detect();
            assertEquals(1, d.size());
            assertEquals(stick, d.get(0).root());
            assertTrue(d.get(0).freeBytes() > 0);
        } finally {
            if (old == null) System.clearProperty("ffhub.usbDrives");
            else System.setProperty("ffhub.usbDrives", old);
        }
    }
}
