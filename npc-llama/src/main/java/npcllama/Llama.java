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

/**
 * Client HTTP multi-modèles llama.cpp :
 * - Modèle principal (c.adresse, ex: port 8080) : pensées courtes + bouche (chat JSON structuré)
 * - Micro-modèle réflexes (c.adresse_reflexe, ex: port 8081) : arrière-pensée haute fréquence
 */
public final class Llama {

    public record Message(String role, String content) { }

    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(4))
            .build();

    public static CompletableFuture<String> demander(Reglages.Config c, List<Message> messages, String nom) {
        return demander(c, messages, nom, c.longueur_max_reponse, 0.8);
    }

    public static CompletableFuture<String> demander(Reglages.Config c, List<Message> messages, String nom,
            int jetons, double temperature) {
        JsonObject corps = construireCorps(c, messages, jetons, temperature, -1, false);
        return envoyerChat(c.adresse, c.cle_api, corps, Duration.ofSeconds(120)).thenApply(contenu -> {
            Conscience.marquerModelePret(true);
            String texte = nettoyer(contenu, nom);
            if (texte.isEmpty()) {
                throw new IllegalStateException("réponse vide");
            }
            return texte;
        });
    }

    /** Requête structurée JSON (tête + bouche) avec réutilisation du KV-cache et slot dédié. */
    public static CompletableFuture<String> demanderStructure(Reglages.Config c, List<Message> messages,
            String nom, int jetons, double temperature, int idSlot) {
        JsonObject corps = construireCorps(c, messages, jetons, temperature, idSlot, c.parser_json_strict);
        return envoyerChat(c.adresse, c.cle_api, corps, Duration.ofSeconds(120)).thenApply(contenu -> {
            Conscience.marquerModelePret(true);
            String brut = contenu == null ? "" : contenu.trim();
            if (brut.isEmpty()) {
                throw new IllegalStateException("réponse vide");
            }
            return brut.replace("§", "").trim();
        });
    }

    /**
     * Requête ultra-légère vers le MICRO-modèle des réflexes (arrière-pensée, ex: port 8081).
     * Timeout court (900 ms) pour ne jamais bloquer ni accumuler de retard.
     */
    public static CompletableFuture<String> demanderMicro(Reglages.Config c, List<Message> messages,
            int jetons, double temperature) {
        JsonObject corps = new JsonObject();
        corps.add("messages", GSON.toJsonTree(messages));
        corps.addProperty("max_tokens", jetons);
        corps.addProperty("temperature", temperature);
        corps.addProperty("cache_prompt", true);
        corps.addProperty("id_slot", 0);
        return envoyerChat(c.adresse_reflexe, c.cle_api_reflexe, corps, Duration.ofMillis(900))
                .thenApply(contenu -> contenu == null ? "" : contenu.trim());
    }

    /**
     * Pensée reçue mot à mot : "progression" reçoit le texte accumulé, le résultat le texte complet.
     * Annuler le résultat coupe la connexion, et le modèle s'arrête.
     */
    static CompletableFuture<String> penserEnDirect(Reglages.Config c, List<Message> messages, int jetons,
            int slot, JsonObject schema, java.util.function.Consumer<String> progression) {
        JsonObject corps = construireCorps(c, messages, jetons, 1.0, slot, false);
        corps.addProperty("top_p", 0.95);
        corps.addProperty("stream", true);
        if (schema != null) {
            JsonObject jsonSchema = new JsonObject();
            jsonSchema.addProperty("name", "decision");
            jsonSchema.addProperty("strict", true);
            jsonSchema.add("schema", schema);
            JsonObject format = new JsonObject();
            format.addProperty("type", "json_schema");
            format.add("json_schema", jsonSchema);
            corps.add("response_format", format);
        }
        HttpRequest.Builder requete = HttpRequest.newBuilder(URI.create(c.adresse + "/v1/chat/completions"))
                .timeout(Duration.ofSeconds(120))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(corps.toString(), StandardCharsets.UTF_8));
        if (c.cle_api != null && !c.cle_api.isBlank()) {
            requete.header("Authorization", "Bearer " + c.cle_api);
        }
        CompletableFuture<String> resultat = new CompletableFuture<>();
        StringBuilder texte = new StringBuilder();
        var abonnement = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Flow.Subscription>();
        var lecteur = new java.util.concurrent.Flow.Subscriber<String>() {
            @Override public void onSubscribe(java.util.concurrent.Flow.Subscription s) {
                abonnement.set(s);
                if (resultat.isDone()) s.cancel();
                else s.request(Long.MAX_VALUE);
            }

            @Override public void onNext(String ligne) {
                if (resultat.isDone() || !ligne.startsWith("data:")) return;
                String donnees = ligne.substring(5).trim();
                if (donnees.equals("[DONE]")) return;
                try {
                    var morceau = JsonParser.parseString(donnees).getAsJsonObject().getAsJsonArray("choices")
                            .get(0).getAsJsonObject().getAsJsonObject("delta").get("content");
                    if (morceau == null || morceau.isJsonNull()) return;
                    texte.append(morceau.getAsString());
                    progression.accept(texte.toString());
                } catch (RuntimeException ignore) {
                    // ligne sans texte (début ou fin de réponse)
                }
            }

            @Override public void onError(Throwable e) { resultat.completeExceptionally(e); }

            @Override public void onComplete() { }
        };
        var envoi = HTTP.sendAsync(requete.build(), HttpResponse.BodyHandlers.fromLineSubscriber(lecteur));
        envoi.whenComplete((r, e) -> {
            if (e != null) resultat.completeExceptionally(e);
            else if (r.statusCode() != 200) resultat.completeExceptionally(new IllegalStateException("HTTP " + r.statusCode()));
            else resultat.complete(texte.toString());
        });
        resultat.orTimeout(120, java.util.concurrent.TimeUnit.SECONDS).whenComplete((r, e) -> {
            if (e == null) return;
            var s = abonnement.get();
            if (s != null) s.cancel();
            envoi.cancel(true);
        });
        return resultat;
    }

    static String contenu(HttpResponse<String> r) {
        if (r.statusCode() != 200) throw new IllegalStateException("HTTP " + r.statusCode() + " " + r.body());
        return JsonParser.parseString(r.body()).getAsJsonObject().getAsJsonArray("choices").get(0).getAsJsonObject()
                .getAsJsonObject("message").get("content").getAsString();
    }

    private static JsonObject construireCorps(Reglages.Config c, List<Message> messages,
            int jetons, double temperature, int idSlot, boolean schemaJson) {
        JsonObject corps = new JsonObject();
        corps.add("messages", GSON.toJsonTree(messages));
        corps.addProperty("max_tokens", jetons);
        corps.addProperty("temperature", temperature);
        corps.addProperty("cache_prompt", c.cache_prompt);
        if (idSlot >= 0) {
            corps.addProperty("id_slot", idSlot);
        }
        corps.add("chat_template_kwargs", GSON.toJsonTree(Map.of("enable_thinking", c.reflexion)));
        if (schemaJson) {
            JsonObject format = new JsonObject();
            format.addProperty("type", "json_schema");
            JsonObject jsonSchema = new JsonObject();
            jsonSchema.addProperty("name", "npc_decision");
            jsonSchema.addProperty("strict", true);
            jsonSchema.add("schema", Actions.schemaJsonDecision());
            format.add("json_schema", jsonSchema);
            corps.add("response_format", format);
        }
        return corps;
    }

    private static CompletableFuture<String> envoyerChat(String adresse, String cleApi,
            JsonObject corps, Duration timeout) {
        HttpRequest.Builder requete = HttpRequest.newBuilder(URI.create(adresse + "/v1/chat/completions"))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(corps.toString(), StandardCharsets.UTF_8));
        if (cleApi != null && !cleApi.isBlank()) {
            requete.header("Authorization", "Bearer " + cleApi);
        }
        return HTTP.sendAsync(requete.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(r -> {
                    if (r.statusCode() == 503) {
                        throw new IllegalStateException("le modèle charge encore");
                    }
                    if (r.statusCode() != 200) {
                        throw new IllegalStateException("HTTP " + r.statusCode());
                    }
                    var contenu = JsonParser.parseString(r.body()).getAsJsonObject()
                            .getAsJsonArray("choices").get(0).getAsJsonObject()
                            .getAsJsonObject("message").get("content");
                    return contenu == null || contenu.isJsonNull() ? "" : contenu.getAsString();
                });
    }

    /** Vérifie /health sur le modèle principal. */
    public static CompletableFuture<Boolean> pingSante(Reglages.Config c) {
        return pingUrl(c.adresse, c.cle_api);
    }

    /** Vérifie /health sur le micro-modèle réflexes. */
    public static CompletableFuture<Boolean> pingSanteReflexe(Reglages.Config c) {
        if (c.adresse_reflexe == null || c.adresse_reflexe.isBlank()) {
            return CompletableFuture.completedFuture(false);
        }
        return pingUrl(c.adresse_reflexe, c.cle_api_reflexe);
    }

    private static CompletableFuture<Boolean> pingUrl(String adresse, String cleApi) {
        HttpRequest.Builder requete = HttpRequest.newBuilder(URI.create(adresse + "/health"))
                .timeout(Duration.ofSeconds(3))
                .GET();
        if (cleApi != null && !cleApi.isBlank()) {
            requete.header("Authorization", "Bearer " + cleApi);
        }
        return HTTP.sendAsync(requete.build(), HttpResponse.BodyHandlers.discarding())
                .thenApply(r -> r.statusCode() == 200)
                .exceptionally(e -> false);
    }

    public static void chauffer(Reglages.Config c, List<Message> messages) {
        chaufferSlot(c, -1, messages);
    }

    public static void chaufferSlot(Reglages.Config c, int idSlot, List<Message> messages) {
        JsonObject corps = construireCorps(c, messages, 1, 0.0, idSlot, false);
        HttpRequest.Builder requete = HttpRequest.newBuilder(URI.create(c.adresse + "/v1/chat/completions"))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(corps.toString(), StandardCharsets.UTF_8));
        if (c.cle_api != null && !c.cle_api.isBlank()) {
            requete.header("Authorization", "Bearer " + c.cle_api);
        }
        HTTP.sendAsync(requete.build(), HttpResponse.BodyHandlers.discarding())
                .thenAccept(r -> {
                    if (r.statusCode() == 200) {
                        Conscience.marquerModelePret(true);
                    }
                })
                .exceptionally(e -> null);
    }

    static String nettoyer(String texte, String nom) {
        String t = texte.replaceAll("(?s)<think>.*?</think>", " ").replaceAll("\\s+", " ").trim();
        t = t.replaceFirst("(?iu)^" + java.util.regex.Pattern.quote(nom) + "\\s*:\\s*", "");
        t = t.replaceFirst("(?iu)^<\\s*" + java.util.regex.Pattern.quote(nom) + "\\s*>\\s*", "");
        t = t.replaceAll("^\\*[^*]+\\*\\s*|\\s*\\*[^*]+\\*$", "").trim();
        if (t.length() > 1 && (t.startsWith("\"") && t.endsWith("\"") || t.startsWith("«") && t.endsWith("»"))) {
            String dedans = t.substring(1, t.length() - 1);
            if (!dedans.contains("\"") && !dedans.contains("«") && !dedans.contains("»")) {
                t = dedans.trim();
            }
        }
        return t.replace("§", "").trim();
    }

    public static long delaiMillis(Reglages.Config c, String texte, long dejaEcoule, double hasard) {
        double total = 300 + texte.length() / Math.max(1, c.vitesse_ecriture) * 1000;
        total *= 0.85 + hasard * 0.3;
        total = Math.min(total, c.attente_max_secondes * 1000);
        return Math.max(300, (long) total - dejaEcoule);
    }
}
