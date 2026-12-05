package com.forscherfreunde.hub.model;

import com.forscherfreunde.hub.AppPaths;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Liste der Programme. Liegt als {@code shared/programme.json} im Datenordner, damit Betreuer:innen
 * Pfade und Programme ohne neue Hub-Version anpassen können. Fehlt die Datei, wird die Standardliste
 * dort angelegt. Eine Datei aus einer älteren Hub-Version wird einmalig um neue Standardfelder ergänzt
 * (siehe {@link #upgrade(String)}), damit neue Funktionen auch auf bereits eingerichteten Laptops ankommen.
 */
public final class ProgramCatalog {

    private static final Gson GSON = new Gson();

    /**
     * Stand der Standardliste. Bei jeder Änderung an {@code programme-standard.json}, die auch auf bestehende
     * Laptops soll, erhöhen (und {@code "standardStand"} dort anpassen).
     */
    static final int STANDARD_STAND = 2;

    private static final class FileFormat {
        List<Program> programme;
    }

    private final List<Program> programs;
    private final String problem;

    private ProgramCatalog(List<Program> programs, String problem) {
        this.programs = programs;
        this.problem = problem;
    }

    public static Path file() { return AppPaths.root().resolve("shared").resolve("programme.json"); }

    public static ProgramCatalog load() {
        Path file = file();
        String problem = null;
        String json = null;
        if (Files.exists(file)) {
            try {
                json = Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException e) {
                problem = "programme.json konnte nicht gelesen werden: " + e.getMessage();
            }
        }
        if (json != null) {
            String upgraded = upgrade(json);
            if (upgraded != null) {
                json = upgraded;
                try {
                    Files.copy(file, file.resolveSibling("programme.json.bak"), StandardCopyOption.REPLACE_EXISTING);
                    Files.writeString(file, upgraded, StandardCharsets.UTF_8);
                } catch (IOException ignored) {
                    // Ergänzung gilt dann nur für diesen Start
                }
            }
        }
        if (json == null) {
            json = defaults();
            if (problem == null) {
                try {
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, json, StandardCharsets.UTF_8);
                } catch (IOException ignored) {
                    // dann eben nur die eingebaute Liste
                }
            }
        }
        try {
            return new ProgramCatalog(parse(json), problem);
        } catch (JsonParseException | IllegalStateException e) {
            return new ProgramCatalog(parse(defaults()),
                    "programme.json enthält einen Fehler und wird ignoriert: " + e.getMessage());
        }
    }

    /**
     * Ergänzt eine programme.json aus einer älteren Hub-Version um neue Standardfelder. Liefert den neuen
     * Inhalt oder {@code null}, wenn nichts zu tun ist (Datei schon aktuell oder nicht lesbar).
     * <ul>
     *   <li>Programme mit derselben {@code id} wie in der Standardliste bekommen fehlende Felder
     *       (z. B. {@code bildtypen}, {@code projektOrdner}) – vorhandene Werte bleiben unangetastet.</li>
     *   <li>Eine {@code neueDatei}, die noch genau der alten Vorgabe entspricht (1280×720, weiß), wird durch die
     *       neue Vorgabe ersetzt (bei Paint.NET: 16×16, transparent). Selbst angepasste Werte bleiben.</li>
     * </ul>
     * Läuft nur einmal: danach steht {@code "standardStand"} in der Datei.
     */
    static String upgrade(String json) {
        JsonObject user;
        JsonObject std;
        try {
            JsonElement e = JsonParser.parseString(json);
            if (!e.isJsonObject()) return null;
            user = e.getAsJsonObject();
            std = JsonParser.parseString(defaults()).getAsJsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            return null;
        }
        if (stand(user) >= STANDARD_STAND) return null;

        Map<String, JsonObject> stdById = new HashMap<>();
        if (std.has("programme") && std.get("programme").isJsonArray()) {
            for (JsonElement p : std.getAsJsonArray("programme")) {
                if (p.isJsonObject() && p.getAsJsonObject().has("id")) {
                    stdById.put(p.getAsJsonObject().get("id").getAsString(), p.getAsJsonObject());
                }
            }
        }
        if (user.has("programme") && user.get("programme").isJsonArray()) {
            for (JsonElement p : user.getAsJsonArray("programme")) {
                if (!p.isJsonObject()) continue;
                JsonObject prog = p.getAsJsonObject();
                JsonElement id = prog.get("id");
                JsonObject def = id != null && id.isJsonPrimitive() ? stdById.get(id.getAsString()) : null;
                if (def == null) continue;
                if (isOldNewFileDefault(prog.get("neueDatei")) && def.has("neueDatei")) {
                    prog.add("neueDatei", def.get("neueDatei").deepCopy());
                }
                for (Map.Entry<String, JsonElement> f : def.entrySet()) {
                    if (!prog.has(f.getKey())) prog.add(f.getKey(), f.getValue().deepCopy());
                }
            }
        }
        // Hinweis und Stand vorne in der Datei halten
        JsonObject out = new JsonObject();
        if (std.has("_hinweis")) out.add("_hinweis", std.get("_hinweis"));
        out.addProperty("standardStand", STANDARD_STAND);
        for (Map.Entry<String, JsonElement> f : user.entrySet()) {
            if (!out.has(f.getKey())) out.add(f.getKey(), f.getValue());
        }
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(out);
    }

    private static int stand(JsonObject o) {
        try {
            JsonElement s = o.get("standardStand");
            return s == null || !s.isJsonPrimitive() ? 0 : s.getAsInt();
        } catch (NumberFormatException | UnsupportedOperationException e) {
            return 0;
        }
    }

    /** Alte Vorgabe bis v2.0.7: {@code {"name":"bild","endung":"png","breite":1280,"hoehe":720}}. */
    private static boolean isOldNewFileDefault(JsonElement e) {
        if (e == null || !e.isJsonObject()) return false;
        JsonObject o = e.getAsJsonObject();
        return o.size() == 4
                && "bild".equals(str(o, "name")) && "png".equals(str(o, "endung"))
                && "1280".equals(str(o, "breite")) && "720".equals(str(o, "hoehe"));
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    static List<Program> parse(String json) {
        FileFormat f = GSON.fromJson(json, FileFormat.class);
        List<Program> out = new ArrayList<>();
        if (f != null && f.programme != null) {
            for (Program p : f.programme) if (p != null && p.isValid()) out.add(p);
        }
        return out;
    }

    static String defaults() {
        try (InputStream in = ProgramCatalog.class.getResourceAsStream("/programme-standard.json")) {
            return in == null ? "{\"programme\":[]}" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "{\"programme\":[]}";
        }
    }

    public List<Program> forProfile(UserProfile p) {
        List<Program> out = new ArrayList<>();
        for (Program prog : programs) if (prog.isForCamp(p.getModuleName())) out.add(prog);
        return out;
    }

    public List<Program> all() { return List.copyOf(programs); }

    /** Fehlermeldung zur Datei oder {@code null}. */
    public String problem() { return problem; }
}
