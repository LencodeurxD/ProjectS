package npcllama;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.MinecraftServer;

/** Souvenirs à long terme : de temps en temps, le modèle résume ce qui mérite d'être retenu. */
final class Carnet {
    private static final Map<String, Integer> NOUVEAUX = new HashMap<>();
    private static final Map<String, String> NOMS = new HashMap<>();
    private static boolean enCours;
    private static int oublis;

    static String lire(MinecraftServer serveur, String cle) {
        try {
            Path f = fichier(serveur, cle);
            return Files.exists(f) ? Files.readString(f).trim() : "";
        } catch (IOException e) {
            NpcLlama.LOG.warn("Carnet illisible", e);
            return "";
        }
    }

    static void noterEchange(String cle, String nom) {
        NOUVEAUX.merge(cle, 1, Integer::sum);
        NOMS.put(cle, nom);
    }

    /** À appeler quand le modèle n'a rien d'autre à faire. */
    static void resumerSiUtile(MinecraftServer serveur) {
        if (enCours) {
            return;
        }
        String cle = NOUVEAUX.entrySet().stream().filter(e -> e.getValue() >= 4)
                .map(Map.Entry::getKey).findFirst().orElse(null);
        if (cle == null) {
            return;
        }
        NOUVEAUX.remove(cle);
        String echanges = Cerveau.echangesRecents(serveur, cle);
        if (echanges.isEmpty()) {
            return;
        }
        String ancien = lire(serveur, cle);
        String nom = NOMS.getOrDefault(cle, cle);
        List<Llama.Message> messages = List.of(
                new Llama.Message("system", "Tu tiens le carnet de souvenirs de " + nom + ", un personnage qui joue à Minecraft."),
                new Llama.Message("user", "Carnet actuel : " + (ancien.isEmpty() ? "(vide)" : ancien)
                        + "\n\nDerniers échanges (les réponses de " + nom + " sont marquées « moi ») :\n" + echanges
                        + "\n\nRéécris le carnet : au plus 10 souvenirs courts séparés par « ; ». "
                        + "Garde ce qui servira plus tard : surnom et goûts du joueur, projets en jeu, promesses, moments marquants, "
                        + "ce que " + nom + " pense des autres. Garde les anciens souvenirs encore utiles. N'invente rien. "
                        + "Réponds uniquement avec le carnet."));
        enCours = true;
        int jeton = oublis;
        Llama.demander(Reglages.config, messages, nom, 260, 0.3).whenComplete((texte, erreur) -> serveur.execute(() -> {
            enCours = false;
            if (erreur != null || jeton != oublis) {
                return;
            }
            try {
                Path f = fichier(serveur, cle);
                Files.createDirectories(f.getParent());
                Files.writeString(f, texte.length() > 900 ? texte.substring(0, 900) : texte);
            } catch (IOException e) {
                NpcLlama.LOG.warn("Carnet non sauvegardé", e);
            }
        }));
    }

    static void oublier(MinecraftServer serveur, String cle) {
        oublis++;
        NOUVEAUX.remove(cle);
        try {
            Files.deleteIfExists(fichier(serveur, cle));
        } catch (IOException e) {
            NpcLlama.LOG.warn("Carnet non effacé", e);
        }
    }

    static void vider() {
        NOUVEAUX.clear();
        NOMS.clear();
        enCours = false;
        oublis++;
    }

    private static Path fichier(MinecraftServer serveur, String cle) {
        return Cerveau.dossier(serveur).resolve(cle + ".faits.txt");
    }
}
