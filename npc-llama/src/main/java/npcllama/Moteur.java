package npcllama;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

/** Démarre le moteur llama.cpp à l'ouverture du jeu s'il ne tourne pas déjà. */
public final class Moteur {
    public static void demarrer(Reglages.Config c, Path journal, Consumer<String> noter) {
        if (!c.demarrage_auto) {
            return;
        }
        // En arrière-plan pour ne pas figer le lancement du jeu
        Thread fil = new Thread(() -> {
            lancer(c, journal, noter);
            prechauffer(c, noter);
        }, "npcllama-moteur");
        fil.setDaemon(true);
        fil.start();
    }

    static void lancer(Reglages.Config c, Path journal, Consumer<String> noter) {
        if (repond(c)) {
            noter.accept("Le moteur tourne déjà.");
            return;
        }
        Path script = Path.of(c.script_demarrage);
        if (!Files.exists(script)) {
            noter.accept("Script de démarrage introuvable : " + script);
            return;
        }
        try {
            Files.createDirectories(journal.toAbsolutePath().getParent());
            Process p = new ProcessBuilder("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                    "-File", script.toString())
                    .directory(script.toAbsolutePath().getParent().toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(journal.toFile())
                    .start();
            p.getOutputStream().close(); // le script ne doit pas attendre une touche au clavier
            noter.accept("Démarrage du moteur demandé. Détails : " + journal);
        } catch (IOException e) {
            noter.accept("Impossible de lancer le moteur : " + e.getMessage());
        }
    }

    /** Attend que le modèle soit chargé, puis lui fait faire un premier calcul (le plus lent). */
    private static void prechauffer(Reglages.Config c, Consumer<String> noter) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        HttpRequest sante = HttpRequest.newBuilder(URI.create(c.adresse + "/health"))
                .timeout(Duration.ofSeconds(3)).build();
        for (int essai = 0; essai < 90; essai++) {
            try {
                if (http.send(sante, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) {
                    Llama.chauffer(c, List.of(new Llama.Message("user", "Salut")));
                    noter.accept("Modèle prêt, préchauffage lancé.");
                    return;
                }
            } catch (IOException e) {
                // le serveur n'écoute pas encore
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** Vrai dès que quelque chose répond à l'adresse, même si le modèle charge encore. */
    private static boolean repond(Reglages.Config c) {
        try {
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
                    .send(HttpRequest.newBuilder(URI.create(c.adresse + "/health"))
                            .timeout(Duration.ofSeconds(3)).build(), HttpResponse.BodyHandlers.discarding());
            return true;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        }
    }
}
