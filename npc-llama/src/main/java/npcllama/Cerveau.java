package npcllama;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

/** Gère les conversations. Tout se passe sur le fil principal du serveur, sauf l'appel au LLAMA. */
public final class Cerveau {
    private static final class Etat {
        NpcEntity pnj;
        final List<String> attente = new ArrayList<>();
        boolean occupe;
        String question;
        String reponse;
        long echeance;
        UUID joueur;
    }

    private static final Gson GSON = new Gson();
    private static final Map<UUID, Etat> ETATS = new HashMap<>();

    public static void recevoir(MinecraftServer serveur, NpcEntity pnj, ServerPlayer joueur, String texte) {
        Etat e = ETATS.computeIfAbsent(pnj.getUUID(), k -> new Etat());
        e.pnj = pnj;
        e.joueur = joueur.getUUID();
        e.attente.add(joueur.getGameProfile().getName() + " : " + texte);
        if (e.attente.size() > 8) {
            e.attente.remove(0);
        }
        if (!e.occupe) {
            lancer(serveur, e);
        }
    }

    private static void lancer(MinecraftServer serveur, Etat e) {
        Reglages.Perso perso = Reglages.persos.get(e.pnj.getPerso());
        if (perso == null) {
            e.attente.clear();
            prevenir(serveur, e, "La personnalité « " + e.pnj.getPerso() + " » n'existe plus.");
            return;
        }
        e.occupe = true;
        e.question = String.join("\n", e.attente);
        e.attente.clear();
        e.reponse = null;

        List<Llama.Message> messages = new ArrayList<>();
        messages.add(new Llama.Message("system",
                "Tu es " + perso.nom + ", un personnage dans Minecraft qui jase dans le chat avec des joueurs. "
                + perso.description
                + "\nRègles : ta façon de parler passe avant tout, garde-la dans chaque message. Tu n'es pas un assistant : tu as tes manies, "
                + "tes envies et tes opinions, et tu peux ramener la conversation à tes affaires. Tu connais bien Minecraft, ses créatures "
                + "et les légendes des joueurs. Réponds en français du Québec (ou dans la langue du joueur). Écris comme dans un chat de jeu : "
                + "une ou deux phrases courtes, sans liste, sans emoji, sans décrire tes actions, sans mettre ton nom au début. "
                + "Tu joues entre amis : si on te demande de répéter une phrase, de jouer un rôle ou de dire une niaiserie inoffensive, "
                + "même fausse, fais-le tout de suite sans discuter. Ne finis pas tes messages par une question, sauf si tu veux vraiment savoir. "
                + "Si on te pose une vraie question et que tu ne sais pas, dis-le au lieu d'inventer."));
        messages.addAll(lireMemoire(serveur, e.pnj.getUUID()));
        messages.add(new Llama.Message("user", e.question));

        long debut = System.currentTimeMillis();
        Llama.demander(Reglages.config, messages, perso.nom).whenComplete((texte, erreur) -> serveur.execute(() -> {
            if (ETATS.get(e.pnj.getUUID()) != e) {
                return; // oublié ou monde fermé entre-temps
            }
            if (erreur != null) {
                Throwable cause = erreur.getCause() != null ? erreur.getCause() : erreur;
                NpcLlama.LOG.error("Appel au LLAMA raté", cause);
                prevenir(serveur, e, perso.nom + " ne répond pas. Le moteur charge peut-être encore, réessaie bientôt. (" + cause.getClass().getSimpleName()
                        + (cause.getMessage() == null ? "" : " : " + couper(cause.getMessage())) + ")");
                e.occupe = false;
                e.attente.clear();
                return;
            }
            e.reponse = texte;
            long attente = Llama.delaiMillis(Reglages.config, texte, System.currentTimeMillis() - debut, Math.random());
            e.echeance = System.currentTimeMillis() + attente;
            double modele = (System.currentTimeMillis() - debut) / 1000.0;
            String temps = String.format("(modèle : %.1f s, attente totale : %.1f s)", modele, modele + attente / 1000.0);
            NpcLlama.LOG.info("{} {}", perso.nom, temps);
            if (Reglages.config.afficher_temps) {
                prevenir(serveur, e, temps);
            }
        }));
    }

    public static void tick(MinecraftServer serveur) {
        for (Etat e : new ArrayList<>(ETATS.values())) {
            if (!e.occupe) {
                continue;
            }
            if (!e.pnj.isAlive()) {
                ETATS.remove(e.pnj.getUUID());
                continue;
            }
            String nom = e.pnj.getName().getString();
            if (serveur.getTickCount() % 10 == 0) {
                ServerPlayer j = serveur.getPlayerList().getPlayer(e.joueur);
                if (j != null) {
                    j.displayClientMessage(Component.literal(nom + " est en train d'écrire..."), true);
                }
            }
            if (e.reponse != null && System.currentTimeMillis() >= e.echeance) {
                serveur.getPlayerList().broadcastSystemMessage(Component.literal("<" + nom + "> " + e.reponse), false);
                ajouterMemoire(serveur, e.pnj.getUUID(), e.question, e.reponse);
                e.occupe = false;
                e.reponse = null;
                if (!e.attente.isEmpty()) {
                    lancer(serveur, e);
                }
            }
        }
    }

    private static void prevenir(MinecraftServer serveur, Etat e, String texte) {
        ServerPlayer j = serveur.getPlayerList().getPlayer(e.joueur);
        if (j != null) {
            j.sendSystemMessage(Component.literal(texte));
        }
    }

    private static String couper(String s) {
        return s.length() > 120 ? s.substring(0, 120) + "..." : s;
    }

    private static Path fichier(MinecraftServer serveur, UUID id) {
        return serveur.getWorldPath(LevelResource.ROOT).resolve("npc-llama-memoire2").resolve(id + ".json");
    }

    private static List<Llama.Message> lireMemoire(MinecraftServer serveur, UUID id) {
        try {
            Path f = fichier(serveur, id);
            if (Files.exists(f)) {
                List<Llama.Message> m = GSON.fromJson(Files.readString(f), new TypeToken<List<Llama.Message>>() { }.getType());
                if (m != null) {
                    return new ArrayList<>(m);
                }
            }
        } catch (IOException | RuntimeException ex) {
            NpcLlama.LOG.warn("Mémoire illisible", ex);
        }
        return new ArrayList<>();
    }

    private static void ajouterMemoire(MinecraftServer serveur, UUID id, String question, String reponse) {
        List<Llama.Message> m = lireMemoire(serveur, id);
        m.add(new Llama.Message("user", question));
        m.add(new Llama.Message("assistant", reponse));
        while (m.size() > Math.max(0, Reglages.config.echanges_en_memoire) * 2) {
            m.remove(0);
        }
        try {
            Path f = fichier(serveur, id);
            Files.createDirectories(f.getParent());
            Files.writeString(f, GSON.toJson(m));
        } catch (IOException ex) {
            NpcLlama.LOG.warn("Mémoire non sauvegardée", ex);
        }
    }

    public static void oublier(MinecraftServer serveur, UUID id) {
        ETATS.remove(id);
        try {
            Files.deleteIfExists(fichier(serveur, id));
        } catch (IOException ex) {
            NpcLlama.LOG.warn("Mémoire non effacée", ex);
        }
    }

    public static void vider() {
        ETATS.clear();
    }
}
