package npcllama;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Conscience continue en 3 étages — active UNIQUEMENT sur le 1er PNJ (pour la performance) :
 *
 * 1) Arrière-pensée (micro-modèle port 8081) :
 *    Flux continu ultra-rapide : « bois bois arbre ? arbre ! marche eau »
 * 2) Pensée continue (modèle principal port 8080, slot dédié) :
 *    Impulsions courtes dans la tête : « Bois. Joueur. Amour. Espoir. »
 * 3) Bouche (chat Minecraft via Cerveau.java) :
 *    Reçoit la pensée continue + l'arrière-pensée avant de parler.
 */
public final class Conscience {

    public record Pensee(String texte, String emotion, long horodatage) { }

    private static final Map<UUID, Pensee> PENSEES = new ConcurrentHashMap<>();
    private static volatile UUID pnjPrincipalId;
    private static volatile long dernierKeepAlive;
    private static volatile long dernierCycle;
    private static volatile boolean cycleEnCours;
    private static volatile boolean modelePret;

    /** Retourne vrai uniquement pour le 1er PNJ (ou celui fixé par pnj_principal dans reglages.json). */
    public static boolean estPnjHyperIntelligent(NpcEntity pnj) {
        if (pnj == null || !pnj.isAlive()) {
            return false;
        }
        Reglages.Config c = Reglages.config;
        if (!c.premier_pnj_seulement) {
            return true;
        }
        if (c.pnj_principal != null && !c.pnj_principal.isBlank()) {
            return pnj.getPerso().equalsIgnoreCase(c.pnj_principal)
                    || pnj.getName().getString().equalsIgnoreCase(c.pnj_principal);
        }
        if (pnjPrincipalId == null) {
            pnjPrincipalId = pnj.getUUID();
        }
        return pnj.getUUID().equals(pnjPrincipalId);
    }

    /** Réinitialise la désignation si le 1er PNJ quitte le monde. */
    public static void notifierRetrait(UUID id) {
        PENSEES.remove(id);
        if (id != null && id.equals(pnjPrincipalId)) {
            pnjPrincipalId = null;
            ArrierePensee.vider();
        }
    }

    /** Trouve l'unique PNJ hyper-intelligent parmi les PNJ vivants. */
    public static NpcEntity choisirPrincipal() {
        List<NpcEntity> pnjs = Cerveau.tousLesPnj();
        if (pnjs.isEmpty()) {
            pnjPrincipalId = null;
            return null;
        }
        Reglages.Config c = Reglages.config;
        if (c.pnj_principal != null && !c.pnj_principal.isBlank()) {
            for (NpcEntity p : pnjs) {
                if (p.getPerso().equalsIgnoreCase(c.pnj_principal)
                        || p.getName().getString().equalsIgnoreCase(c.pnj_principal)) {
                    pnjPrincipalId = p.getUUID();
                    return p;
                }
            }
        }
        if (pnjPrincipalId != null) {
            for (NpcEntity p : pnjs) {
                if (p.getUUID().equals(pnjPrincipalId)) {
                    return p;
                }
            }
        }
        NpcEntity premier = pnjs.get(0);
        pnjPrincipalId = premier.getUUID();
        return premier;
    }

    /** Tick haute fréquence (appelé par Cerveau.tick) : alimente l'arrière-pensée à chaque cycle. */
    public static void tickRapide(MinecraftServer serveur) {
        if (!Reglages.config.arriere_pensee_active) {
            return;
        }
        NpcEntity principal = choisirPrincipal();
        if (principal != null) {
            ArrierePensee.tick(serveur, principal);
        }
    }

    /** Appelé toutes les secondes par Cerveau.tick() pour la pensée continue (modèle principal). */
    public static void tick(MinecraftServer serveur, int requetesChatEnCours) {
        Reglages.Config c = Reglages.config;
        if (!c.garder_modele_charge && !c.conscience_continue) {
            return;
        }
        long maintenant = System.currentTimeMillis();

        // 1. Keep-alive léger : garde le modèle principal chargé et son KV-cache chaud
        long intervalleKeepAlive = Math.max(10_000L, (long) (c.keepalive_secondes * 1000.0));
        if (c.garder_modele_charge && !cycleEnCours && requetesChatEnCours == 0
                && maintenant - dernierKeepAlive >= intervalleKeepAlive) {
            dernierKeepAlive = maintenant;
            maintenirModeleChaud(c);
        }

        // La pensée est maintenant dans Esprit : plus de requêtes en boucle qui ralentissent tout.
    }

    private static void maintenirModeleChaud(Reglages.Config c) {
        Llama.pingSante(c).thenAccept(ok -> {
            modelePret = ok;
            if (ok) {
                Llama.chaufferSlot(c, c.slot_conscience, List.of(
                        new Llama.Message("system", "Conscience continue npc-llama active."),
                        new Llama.Message("user", "ok")
                ));
            }
        });
    }

    private static void lancerPenseeCourte(MinecraftServer serveur, NpcEntity pnj, Reglages.Config c) {
        Reglages.Perso perso = Reglages.persos.get(pnj.getPerso());
        if (perso == null) {
            return;
        }
        ServerPlayer joueur = serveur.getPlayerList().getPlayers().stream()
                .filter(p -> !p.isSpectator())
                .findFirst()
                .orElse(null);

        String arriere = ArrierePensee.fluxRecent(12);
        Pensee precedente = PENSEES.get(pnj.getUUID());
        String memoirePensee = precedente == null ? "(vide)" : precedente.texte();
        String contexteJoueur = joueur == null
                ? "absent"
                : joueur.getGameProfile().getName() + " · " + Vie.percevoir(joueur)
                        + " · " + Math.round(pnj.distanceTo(joueur)) + " blocs";

        String systeme = "Tu es la pensée intérieure silencieuse de " + perso.nom
                + ". " + perso.description
                + "\nÉcris dans le champ \"thought\" UNIQUEMENT des mots-clés séparés par des points "
                + "(2 à 6 mots, jamais de longue phrase). "
                + "Exemples de rythme : \"Bois. Joueur. Amour. Espoir.\" / \"Faim. Baies. Vite.\" / \"Eau. Retour. Calme.\"."
                + "\nMets reply=\"SILENCE\" (la bouche reste fermée). "
                + "Ne remplis actions que si une action concrète s'impose vraiment (ex: CHERCHER_NOURRITURE si le joueur a faim)."
                + Actions.consigneSchema();

        String etat = "Arrière-pensée : " + (arriere.isEmpty() ? "(calme)" : arriere)
                + "\nPensée d'avant : " + memoirePensee
                + "\nJoueur : " + contexteJoueur
                + "\nÉtat réel : " + pnj.etat();

        cycleEnCours = true;
        Llama.demanderStructure(
                c,
                List.of(
                        new Llama.Message("system", systeme),
                        new Llama.Message("user", etat)
                ),
                perso.nom,
                96,
                0.7,
                c.slot_conscience
        ).whenComplete((brut, erreur) -> serveur.execute(() -> {
            cycleEnCours = false;
            if (erreur != null) {
                modelePret = false;
                return;
            }
            modelePret = true;
            Actions.Decision decision = Actions.analyserSortie(brut);
            if (!decision.thought().isBlank()) {
                noterPensee(pnj.getUUID(), decision.thought(), decision.emotion());
                if (c.afficher_pensees_actionbar && joueur != null) {
                    joueur.displayClientMessage(
                            Component.literal("§7[Tête] §f" + decision.thought()
                                    + (arriere.isEmpty() ? "" : " §8| " + ArrierePensee.dernierMot())),
                            true
                    );
                }
            }
            if (!decision.emotion().isBlank()) {
                pnj.appliquerEmotionParNom(decision.emotion(), 0.72F);
            }
            List<Actions.Action> sures = decision.actions().stream()
                    .filter(a -> a.est("CHERCHER_NOURRITURE") || a.est("DEPLACER") || a.est("GESTE") || a.est("COLLECTER"))
                    // La pensée de fond ne peut jamais ordonner de rester sur place
                    .filter(a -> !(a.est("DEPLACER") && "rester".equalsIgnoreCase(a.mode())))
                    .toList();
            if (!sures.isEmpty() && !Cerveau.estOccupe(pnj.getUUID())) {
                pnj.executerActionsStructurees(joueur, sures);
            }
        }));
    }

    public static void noterPensee(UUID pnjId, String texte, String emotion) {
        if (pnjId == null || texte == null || texte.isBlank()) {
            return;
        }
        String propre = texte.replace("\n", " ").trim();
        if (propre.length() > 140) {
            propre = propre.substring(0, 140) + "...";
        }
        PENSEES.put(pnjId, new Pensee(propre, emotion == null ? "" : emotion, System.currentTimeMillis()));
    }

    public static String dernierePenseeTexte(NpcEntity pnj) {
        Pensee p = pnj == null ? null : PENSEES.get(pnj.getUUID());
        return p == null ? "" : p.texte();
    }

    public static boolean estModelePret() {
        return modelePret;
    }

    public static void marquerModelePret(boolean pret) {
        modelePret = pret;
        dernierKeepAlive = System.currentTimeMillis();
    }

    public static void oublier(UUID pnjId) {
        notifierRetrait(pnjId);
    }

    public static void vider() {
        PENSEES.clear();
        ArrierePensee.vider();
        pnjPrincipalId = null;
        cycleEnCours = false;
        dernierCycle = 0;
        dernierKeepAlive = 0;
    }

    private Conscience() { }
}
