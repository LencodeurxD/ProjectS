package npcllama;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Parle au serveur llama.cpp (llama-server). */
public final class Llama {
    public record Message(String role, String content) { }

    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public static CompletableFuture<String> demander(Reglages.Config c, List<Message> messages, String nom) {
        return demander(c, messages, nom, c.longueur_max_reponse, 0.8);
    }

    public static CompletableFuture<String> demander(Reglages.Config c, List<Message> messages, String nom,
            int jetons, double temperature) {
        JsonObject corps = new JsonObject();
        corps.add("messages", GSON.toJsonTree(messages));
        corps.addProperty("max_tokens", jetons);
        corps.addProperty("temperature", temperature);
        corps.add("chat_template_kwargs", GSON.toJsonTree(Map.of("enable_thinking", c.reflexion)));

        HttpRequest.Builder requete = HttpRequest.newBuilder(URI.create(c.adresse + "/v1/chat/completions"))
                .timeout(Duration.ofSeconds(120))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(corps.toString(), StandardCharsets.UTF_8));
        if (c.cle_api != null && !c.cle_api.isBlank()) {
            requete.header("Authorization", "Bearer " + c.cle_api);
        }

        return HTTP.sendAsync(requete.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(r -> {
                    if (r.statusCode() == 503) {
                        throw new IllegalStateException("le modèle charge encore, réessaie dans quelques secondes");
                    }
                    if (r.statusCode() != 200) {
                        throw new IllegalStateException("le serveur a répondu " + r.statusCode() + " : " + r.body());
                    }
                    var contenu = JsonParser.parseString(r.body()).getAsJsonObject()
                            .getAsJsonArray("choices").get(0).getAsJsonObject()
                            .getAsJsonObject("message").get("content");
                    String texte = contenu == null || contenu.isJsonNull() ? "" : nettoyer(contenu.getAsString(), nom);
                    if (texte.isEmpty()) {
                        throw new IllegalStateException("réponse vide");
                    }
                    return texte;
                });
    }

    /** Envoie une requête d'un seul jeton : le modèle se charge en mémoire et met le début en cache. */
    public static void chauffer(Reglages.Config c, List<Message> messages) {
        JsonObject corps = new JsonObject();
        corps.add("messages", GSON.toJsonTree(messages));
        corps.addProperty("max_tokens", 1);
        corps.add("chat_template_kwargs", GSON.toJsonTree(Map.of("enable_thinking", c.reflexion)));

        HttpRequest.Builder requete = HttpRequest.newBuilder(URI.create(c.adresse + "/v1/chat/completions"))
                .timeout(Duration.ofSeconds(120))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(corps.toString(), StandardCharsets.UTF_8));
        if (c.cle_api != null && !c.cle_api.isBlank()) {
            requete.header("Authorization", "Bearer " + c.cle_api);
        }
        HTTP.sendAsync(requete.build(), HttpResponse.BodyHandlers.discarding()).exceptionally(e -> null);
    }

    static String nettoyer(String texte, String nom) {
        String t = texte.replaceAll("(?s)<think>.*?</think>", " ").replaceAll("\\s+", " ").trim();
        t = t.replaceFirst("(?iu)^" + java.util.regex.Pattern.quote(nom) + "\\s*:\\s*", "");
        t = t.replaceFirst("(?iu)^<\\s*" + java.util.regex.Pattern.quote(nom) + "\\s*>\\s*", "");
        // Descriptions d'action au début ou à la fin (*sourit*) et guillemets autour de toute la réplique
        t = t.replaceAll("^\\*[^*]+\\*\\s*|\\s*\\*[^*]+\\*$", "").trim();
        if (t.length() > 1 && (t.startsWith("\"") && t.endsWith("\"") || t.startsWith("«") && t.endsWith("»"))) {
            String dedans = t.substring(1, t.length() - 1);
            if (!dedans.contains("\"") && !dedans.contains("«") && !dedans.contains("»")) {
                t = dedans.trim();
            }
        }
        // Les caractères de code couleur et de contrôle n'ont rien à faire dans le chat
        return t.replace("§", "").trim();
    }

    /** Temps qu'il reste à attendre pour que le PNJ ait l'air d'avoir tapé le message. */
    public static long delaiMillis(Reglages.Config c, String texte, long dejaEcoule, double hasard) {
        double total = 300 + texte.length() / Math.max(1, c.vitesse_ecriture) * 1000;
        total *= 0.85 + hasard * 0.3;
        total = Math.min(total, c.attente_max_secondes * 1000);
        return Math.max(300, (long) total - dejaEcoule);
    }
}
