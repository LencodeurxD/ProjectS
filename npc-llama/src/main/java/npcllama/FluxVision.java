package npcllama;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pont asynchrone entre le flux vidéo continu de la caméra des yeux du PNJ (CameraPnj -> 127.0.0.1:8082)
 * et son cerveau (Esprit). Zéro raycast, zéro radar de blocs, zéro blocage du tick serveur.
 */
public final class FluxVision {
    public static final String URL_BASE = System.getProperty("npcllama.vision.url", "http://127.0.0.1:8082");
    private static final long INTERVALLE_POLL_MS = 350L;
    private static final long DELAI_PERIME_MS = 3_500L;

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofMillis(600))
            .build();

    private static final AtomicBoolean DEMARRE = new AtomicBoolean(false);

    private static volatile long derniereReponseMs = 0L;
    private static volatile boolean fluxConnecte = false;
    private static volatile double fps = 0.0;
    private static volatile long ageImageMs = -1L;
    private static volatile String backend = "aucun";
    private static volatile String scene = "";
    private static volatile String changement = "";
    private static volatile String mouvement = "";
    private static volatile String luminosite = "";
    private static volatile boolean logConnecte = false;

    private FluxVision() { }

    /** Démarre une seule fois l'écoute continue du flux de vision local. */
    public static void demarrer() {
        if (!DEMARRE.compareAndSet(false, true)) return;
        Thread t = new Thread(FluxVision::bouclePoll, "npcllama-flux-vision");
        t.setDaemon(true);
        t.start();
        NpcLlama.LOG.info("[camera-v6] Écoute du flux de vision continue démarrée sur {}/vision", URL_BASE);
    }

    private static void bouclePoll() {
        URI uri = URI.create(URL_BASE + "/vision");
        while (true) {
            try {
                HttpRequest req = HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofMillis(1_000))
                        .GET()
                        .build();
                HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() == 200) {
                    JsonObject o = JsonParser.parseString(resp.body()).getAsJsonObject();
                    derniereReponseMs = System.currentTimeMillis();
                    fluxConnecte = o.has("connecte") && o.get("connecte").getAsBoolean();
                    fps = o.has("fps") ? o.get("fps").getAsDouble() : 0.0;
                    ageImageMs = o.has("age_ms") ? o.get("age_ms").getAsLong() : -1L;
                    backend = lireChaine(o, "backend", "aucun");
                    scene = lireChaine(o, "scene", "");
                    changement = lireChaine(o, "changement", "");
                    mouvement = lireChaine(o, "mouvement", "");
                    luminosite = lireChaine(o, "luminosite", "");
                    if (fluxConnecte && !logConnecte) {
                        logConnecte = true;
                        NpcLlama.LOG.info("[camera-v6] Caméra oculaire connectée (aperçu live : {}/, moteur : {}).", URL_BASE, backend);
                    }
                } else {
                    fluxConnecte = false;
                }
            } catch (Exception ignored) {
                fluxConnecte = false;
            }
            try {
                Thread.sleep(INTERVALLE_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    public static boolean estActif() {
        return fluxConnecte && (System.currentTimeMillis() - derniereReponseMs) <= DELAI_PERIME_MS;
    }

    public static String resumeCourt() {
        if (!estActif()) return "hors-ligne";
        return String.format("%.1ffps/%s", fps, backend);
    }

    /** Description fidèle de ce que ses vrais yeux (caméra OpenGL continue) voient en ce moment. */
    public static String description() {
        long maintenant = System.currentTimeMillis();
        if (maintenant - derniereReponseMs > DELAI_PERIME_MS) {
            return "VISION CAMÉRA HORS LIGNE (le serveur vision_server.py n'est pas lancé sur " + URL_BASE
                    + "). N'invente rien sur le décor autour de toi : dis simplement que tu ne vois pas bien tant que ta vision n'est pas allumée.";
        }
        if (!fluxConnecte || ageImageMs > 3_500L) {
            return "VISION CAMÉRA EN ATTENTE DU FLUX (la caméra client n'envoie pas encore d'image fraîche vers " + URL_BASE + ").";
        }
        StringBuilder s = new StringBuilder();
        s.append("CE QUE TES YEUX VOIENT EN DIRECT (caméra continue ")
                .append(String.format(java.util.Locale.ROOT, "%.1f", fps)).append(" FPS");
        if (!luminosite.isBlank()) s.append(", lumière : ").append(luminosite);
        s.append(") :\n");
        if (!scene.isBlank()) {
            s.append(scene.trim());
        } else {
            s.append("Image reçue en direct, mais aucun modèle visuel VLM n'est branché sur le serveur vision (lance lancer_vlm_llama.bat ou Ollama pour lire le contenu exact de l'image).");
        }
        if (!mouvement.isBlank() && !mouvement.equalsIgnoreCase("stable")) {
            s.append("\nMouvement perçu dans l'image : ").append(mouvement);
        }
        if (!changement.isBlank()) {
            s.append("\nChangement visuel récent : ").append(changement);
        }
        return s.toString();
    }

    private static String lireChaine(JsonObject o, String cle, String defaut) {
        return o.has(cle) && o.get(cle).isJsonPrimitive() ? o.get(cle).getAsString() : defaut;
    }
}
