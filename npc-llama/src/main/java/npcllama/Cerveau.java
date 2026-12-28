package npcllama;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Moteur de chat parallèle (non tour-par-tour) :
 * - Plusieurs PNJ peuvent générer et parler EN MÊME TEMPS (exploite les slots parallèles de llama-server).
 * - Le joueur peut spammer ou couper la parole : les réponses en retard sont annulées ou ré-évaluées sur le fil vivant.
 */
public final class Cerveau {
    private static final class LigneChat {
        final String auteur;
        final String destinataire;
        final UUID idEntite;
        final boolean estJoueur;
        final boolean estEvenement;
        final String texte;
        final long temps;

        LigneChat(String auteur, String destinataire, UUID idEntite, boolean estJoueur, String texte, long temps) {
            this(auteur, destinataire, idEntite, estJoueur, texte, temps, false);
        }

        LigneChat(String auteur, String destinataire, UUID idEntite, boolean estJoueur, String texte, long temps, boolean estEvenement) {
            this.auteur = auteur;
            this.destinataire = destinataire;
            this.idEntite = idEntite;
            this.estJoueur = estJoueur;
            this.estEvenement = estEvenement;
            this.texte = texte;
            this.temps = temps;
        }
    }

    private static final class Etat {
        NpcEntity pnj;
        final long heureArrivee = System.currentTimeMillis() - 100L;
        boolean occupe;
        boolean tourAutonome;
        boolean tourArrivee;
        boolean reactionArrivee;
        String nomArrivee;
        boolean reactionGroupeJoueur;
        boolean enAttenteReactionGroupe;
        boolean autoriseSilence;
        int generation;
        long declenchementProgramme;
        boolean relanceDemandee;
        String dernierTexteJoueur;
        String destinataireReponse;
        String questionEnvoyee;
        String entreeMemoire;
        String reponse;
        long echeance;
        long prochainBavardage;
        long debutRequete;
        long dernierMessageEnvoye;
        UUID joueur;
        final List<NpcEntity> autresPnj = new ArrayList<>();
        List<String> dites = List.of(); // ses dernières répliques, pour éviter qu'il radote
        List<Actions.Action> actionsModele = List.of();
        int slotAssigne = 1;
        boolean dejaReessaye;
        String evenement; // ce qui vient de se passer en jeu, s'il réagit à ça
        String memoEvenement;
        boolean peutSeTaire;
    }

    private static final Gson GSON = new Gson();
    private static final int MEMOIRE_MAX_CARACTERES = 3200;
    private static final String CONSIGNE_SILENCE =
            " Si tu n'as vraiment rien d'intéressant à ajouter, réponds uniquement le mot SILENCE.";
    private static final List<Suite> SUITES = new ArrayList<>();
    private record Suite(UUID pnj, String ligne, long quand) { }
    private static final Map<UUID, Etat> ETATS = new HashMap<>();
    private static final List<LigneChat> SALON = new ArrayList<>();
    private static final Map<UUID, UUID> DERNIER_INTERLOCUTEUR = new HashMap<>();
    private static final Map<UUID, Long> HEURE_INTERLOCUTEUR = new HashMap<>();
    private static int messagesSansJoueur;
    private static int evenementsSansReponseJoueur;
    private static long pauseGlobaleJusqua;
    public static boolean locatorBarActif = true;
    private static long dernierMessageJoueur;
    private static long dernierMessagePnj;
    private static UUID dernierAuteurPnj;
    private static long finSceneActive;
    private static int toursSceneRestants;

    private static boolean estSceneActive(long maintenant) {
        return maintenant < finSceneActive && toursSceneRestants > 0;
    }

    private static void ouvrirSceneActive(long maintenant, int tours) {
        finSceneActive = Math.max(finSceneActive, maintenant + 60_000L);
        toursSceneRestants = Math.max(toursSceneRestants, tours);
        pauseGlobaleJusqua = 0;
        messagesSansJoueur = 0;
    }

    public static UUID dernierInterlocuteurPour(UUID joueurId, long maxAgeMs) {
        UUID id = DERNIER_INTERLOCUTEUR.get(joueurId);
        Long t = HEURE_INTERLOCUTEUR.get(joueurId);
        if (id == null || t == null || System.currentTimeMillis() - t > maxAgeMs) {
            return null;
        }
        return ETATS.containsKey(id) ? id : null;
    }

    /**
     * Si le joueur envoie juste de la ponctuation ("?", "??", "!", "...") moins de 5 s après son message,
     * on la colle à sa dernière ligne dans le salon sans relancer ni écraser la réponse du PNJ.
     */
    public static boolean absorberFragmentPonctuation(UUID joueurId, String texte) {
        if (texte == null) {
            return true;
        }
        String propre = texte.trim();
        if (propre.isEmpty() || !propre.replaceAll("[\\p{L}\\p{N}]", "").equals(propre)) {
            return false;
        }
        long maintenant = System.currentTimeMillis();
        if (maintenant - dernierMessageJoueur > 5_000L || SALON.isEmpty()) {
            return false;
        }
        for (int i = SALON.size() - 1; i >= 0; i--) {
            LigneChat l = SALON.get(i);
            if (l.estJoueur && joueurId.equals(l.idEntite)) {
                SALON.set(i, new LigneChat(l.auteur, l.destinataire, l.idEntite, true,
                        l.texte + " " + propre, l.temps));
                return true;
            }
        }
        return false;
    }

    /** Annonce passive (ex: /pnj creer tous) sans déclencher une rafale de requêtes simultanées. */
    public static void annoncerArrivee(NpcEntity pnj) {
        annoncerArrivee(null, pnj, null);
    }

    /**
     * Annonce l'arrivée d'un PNJ dans le salon partagé.
     * S'il rejoint un groupe déjà actif près du joueur, il salue brièvement (sans lire les messages d'avant son arrivée)
     * et ouvre une courte scène dynamique pour que les PNJ déjà présents réagissent au timing.
     */
    public static void annoncerArrivee(MinecraftServer serveur, NpcEntity pnj, ServerPlayer joueur) {
        if (pnj == null || !pnj.isAlive()) {
            return;
        }
        long maintenant = System.currentTimeMillis();
        UUID id = pnj.getUUID();
        boolean dejaConnu = ETATS.containsKey(id);
        Etat e = obtenirEtat(pnj);
        if (!dejaConnu) {
            ajouterSalon(new LigneChat("Info", "", id, false,
                    pnj.getName().getString() + " vient de rejoindre la partie !",
                    maintenant, true));
        }
        if (serveur == null || joueur == null) {
            return;
        }

        double dp = Math.max(Reglages.config.distance_entre_pnj, Reglages.config.distance_ecoute);
        List<NpcEntity> voisins = joueur.serverLevel().getEntitiesOfClass(NpcEntity.class,
                pnj.getBoundingBox().inflate(dp),
                n -> n.isAlive() && !n.getUUID().equals(id) && n.distanceToSqr(pnj) <= dp * dp);
        e.joueur = joueur.getUUID();
        e.autresPnj.clear();
        for (NpcEntity v : voisins) {
            e.autresPnj.add(v);
            Etat ev = obtenirEtat(v);
            ev.joueur = joueur.getUUID();
            if (ev.autresPnj.stream().noneMatch(x -> x.getUUID().equals(id))) {
                ev.autresPnj.add(pnj);
            }
            v.getLookControl().setLookAt(pnj, 30.0F, 30.0F);
            pnj.getLookControl().setLookAt(v, 30.0F, 30.0F);
        }

        if (!dejaConnu && pnj.aSonPropreCerveau()) {
            pnj.esprit.arrivee(joueur);
            return;
        }
        if (!dejaConnu) {
            if (!voisins.isEmpty()) {
                // Rejoint un groupe : il salue, puis les autres réagissent au timing
                ouvrirSceneActive(maintenant, 3);
            }
            e.tourArrivee = true;
            e.tourAutonome = true;
            e.declenchementProgramme = 0;
            lancer(serveur, e, true, joueur.getGameProfile().getName(), false);
        }
    }

    /** Événement non urgent : soumis au frein anti-monologue pour laisser le joueur répondre. */
    public static boolean evenement(MinecraftServer serveur, ServerPlayer joueur, NpcEntity pnj,
            String info, String consigne, boolean peutSeTaire) {
        return evenement(serveur, joueur, pnj, info, consigne, peutSeTaire, false);
    }

    /** Événement urgent (ex: joueur frappe le PNJ ou presque mort) : contourne le frein anti-monologue. */
    public static boolean evenementUrgent(MinecraftServer serveur, ServerPlayer joueur, NpcEntity pnj,
            String info, String consigne, boolean peutSeTaire) {
        return evenement(serveur, joueur, pnj, info, consigne, peutSeTaire, true);
    }

    /** Quelque chose vient de se passer (ou un long silence) : ce PNJ a l'occasion d'en parler, sans faire de monologue. */
    private static boolean evenement(MinecraftServer serveur, ServerPlayer joueur, NpcEntity pnj,
            String info, String consigne, boolean peutSeTaire, boolean urgent) {
        long maintenant = System.currentTimeMillis();
        if (!ETATS.containsKey(pnj.getUUID())) {
            annoncerArrivee(pnj);
        }
        if (info != null) {
            ajouterSalon(new LigneChat("Info", "", pnj.getUUID(), false, info, maintenant, true));
        }
        if (pnj.aSonPropreCerveau()) {
            pnj.esprit.evenement(info != null ? info + " " + consigne : consigne, urgent);
            return true;
        }
        if (!urgent) {
            if (maintenant - dernierMessageJoueur < 6_000L) {
                return false; // laisse la conversation joueur prioritaire
            }
            if (evenementsSansReponseJoueur >= 1) {
                return false; // frein anti-monologue : attends une réponse du joueur avant d'enchaîner
            }
            if (dernierMessagePnj > 0 && maintenant - dernierMessagePnj < 45_000L) {
                return false; // minimum 45 s de répit après son dernier message
            }
            if (dernierMessagePnj > dernierMessageJoueur && dernierMessagePnj > 0
                    && maintenant - dernierMessagePnj < 55_000L) {
                return false; // elle vient de parler en dernier : laisse le joueur répondre
            }
        }
        Etat e = obtenirEtat(pnj);
        if (e.occupe || e.declenchementProgramme > 0) {
            return false;
        }
        double dp = Reglages.config.distance_entre_pnj;
        e.joueur = joueur.getUUID();
        e.autresPnj.clear();
        e.autresPnj.addAll(pnj.level().getEntitiesOfClass(NpcEntity.class, pnj.getBoundingBox().inflate(dp),
                n -> n.isAlive() && !n.getUUID().equals(pnj.getUUID())));
        e.evenement = consigne;
        e.memoEvenement = info != null ? "[Info] " + info : "(Tu lances la conversation)";
        e.peutSeTaire = peutSeTaire;
        e.tourAutonome = true;
        if (!urgent) {
            evenementsSansReponseJoueur++;
        }
        e.declenchementProgramme = maintenant + delaiAleatoireMillis(0.6, 1.5);
        return true;
    }

    /** Une phrase qu'elle a décidé de dire elle-même. */
    static void direDirect(MinecraftServer serveur, NpcEntity pnj, ServerPlayer joueur, String texte) {
        if (texte.isBlank()) return;
        texte = Texte.court(texte.trim());
        String nom = pnj.getName().getString();
        serveur.getPlayerList().broadcastSystemMessage(Component.literal("<" + nom + "> " + texte), false);
        long maintenant = System.currentTimeMillis();
        dernierMessagePnj = maintenant;
        ajouterSalon(new LigneChat(nom, "", pnj.getUUID(), false, texte, maintenant));
        if (joueur != null) {
            DERNIER_INTERLOCUTEUR.put(joueur.getUUID(), pnj.getUUID());
            HEURE_INTERLOCUTEUR.put(joueur.getUUID(), maintenant);
        }
    }

    static boolean estOccupe(UUID id) {
        Etat e = ETATS.get(id);
        return e != null && (e.occupe || e.declenchementProgramme > 0);
    }

    public static long derniereActivite() {
        return Math.max(dernierMessageJoueur, dernierMessagePnj);
    }

    public static List<NpcEntity> tousLesPnj() {
        List<NpcEntity> liste = new ArrayList<>();
        for (Etat e : ETATS.values()) {
            if (e.pnj != null && e.pnj.isAlive()) {
                liste.add(e.pnj);
            }
        }
        return liste;
    }

    /** API historique conservée si appelée par un autre bout du mod. */
    public static void recevoir(MinecraftServer serveur, NpcEntity pnj, ServerPlayer joueur, String texte) {
        recevoirSalon(serveur, List.of(pnj), List.of(pnj), joueur, texte);
    }

    /**
     * Reçoit un message joueur dans le salon commun.
     * - Enregistre immédiatement le message (même si des PNJ réfléchissent encore).
     * - Annule les vieilles réponses autonomes interrompues.
     * - Lance les réactions EN PARALLÈLE (sans attendre le tour de l'autre PNJ).
     */
    public static void recevoirSalon(MinecraftServer serveur, List<NpcEntity> auditeurs,
            List<NpcEntity> ciblesDirectes, ServerPlayer joueur, String texte) {
        long maintenant = System.currentTimeMillis();
        dernierMessageJoueur = maintenant;
        messagesSansJoueur = 0;
        evenementsSansReponseJoueur = 0;
        pauseGlobaleJusqua = 0;

        // Si un PNJ vient juste d'apparaître (ex: /pnj creer ou /summon) avant d'avoir parlé, enregistre son arrivée
        for (NpcEntity a : auditeurs) {
            if (!ETATS.containsKey(a.getUUID())) {
                annoncerArrivee(a);
            }
        }

        String nomJoueur = joueur.getGameProfile().getName();
        String cibleLabel = ciblesDirectes.stream()
                .map(n -> n.getName().getString())
                .collect(Collectors.joining(", "));
        String ligneJoueur = nomJoueur + (cibleLabel.isEmpty() ? "" : " (à " + cibleLabel + ")") + " : " + couperTexte(texte, 220);
        ajouterSalon(new LigneChat(nomJoueur, cibleLabel, joueur.getUUID(), true, texte, maintenant));
        if (!ciblesDirectes.isEmpty()) {
            DERNIER_INTERLOCUTEUR.put(joueur.getUUID(), ciblesDirectes.get(0).getUUID());
            HEURE_INTERLOCUTEUR.put(joueur.getUUID(), maintenant);
        }

        // Oriente les PNJ du groupe vers le joueur ou les uns vers les autres
        for (NpcEntity a : auditeurs) {
            boolean direct = ciblesDirectes.stream().anyMatch(c -> c.getUUID().equals(a.getUUID()));
            if (direct) {
                a.getLookControl().setLookAt(joueur, 30.0F, 30.0F);
            } else {
                a.getLookControl().setLookAt(ciblesDirectes.get(0), 30.0F, 30.0F);
            }
        }

        boolean plusieursCiblesNommees = ciblesDirectes.size() > 1;
        boolean sceneActive = estSceneActive(maintenant);
        boolean questionDeGroupe = auditeurs.size() > 1 && (plusieursCiblesNommees || estQuestionDeGroupe(texte));
        if (sceneActive) {
            finSceneActive = maintenant + 45_000L;
            toursSceneRestants = Math.max(toursSceneRestants, 2);
        }

        for (NpcEntity pnj : auditeurs) {
            boolean direct = ciblesDirectes.stream().anyMatch(c -> c.getUUID().equals(pnj.getUUID()));
            Etat e = obtenirEtat(pnj);
            e.joueur = joueur.getUUID();
            if (pnj.aSonPropreCerveau()) {
                continue; // déjà transmis à son cerveau par NpcLlama
            }
            e.dernierTexteJoueur = ligneJoueur;
            e.evenement = null; // parler au joueur passe avant
            e.autresPnj.clear();
            for (NpcEntity autre : auditeurs) {
                if (autre.isAlive() && !autre.getUUID().equals(pnj.getUUID())) {
                    e.autresPnj.add(autre);
                }
            }

            // Coupe net une vieille réplique autonome, une réponse déjà prête dépassée,
            // ou une ancienne réponse directe (> 3 s) quand le joueur vient de passer à un autre PNJ.
            boolean ancienneDirecteObsolete = !direct && !questionDeGroupe
                    && !e.tourAutonome && e.debutRequete > 0 && (maintenant - e.debutRequete > 3000L);
            if (e.occupe && Reglages.config.couper_si_interrompu && (e.tourAutonome || e.reponse != null || ancienneDirecteObsolete)) {
                annuler(e);
            }

            if (direct) {
                Matcher mBois = Pattern.compile("\\b([1-9][0-9]?)\\s*(?:b[ûu]ches?|bois|troncs?)\\b", Pattern.CASE_INSENSITIVE).matcher(texte);
                if (mBois.find()) {
                    pnj.noterQuantiteBois(Integer.parseInt(mBois.group(1)));
                }
                if (pnj.demandeMontrerLieu(texte)) {
                    pnj.montrerLieu(joueur, texte);
                } else if (pnj.demandeExplorer(texte)) {
                    pnj.explorer(joueur);
                }
                if (!questionDeGroupe && !e.occupe && estAcquittementPur(texte, e, maintenant)) {
                    NpcLlama.LOG.info("[chat] {} reste silencieuse (acquittement pur : « {} »)", pnj.getName().getString(), texte);
                    e.dernierMessageEnvoye = maintenant;
                    continue;
                }
                e.enAttenteReactionGroupe = false;
                e.reactionArrivee = false;
                e.tourArrivee = false;
                e.autoriseSilence = !questionDeGroupe && peutResterSilencieux(texte, e, maintenant);
                if (e.occupe) {
                    // Le joueur a envoyé un nouveau message avant la fin : on annulera la réponse périmée pour répondre au fil vivant
                    e.relanceDemandee = true;
                } else {
                    e.tourAutonome = false;
                    lancer(serveur, e, false, nomJoueur, false);
                }
            } else if (questionDeGroupe && Reglages.config.discussion_entre_pnj) {
                // En pleine scène ou question au groupe : le second PNJ attend que le premier poste puis réagit aussitôt !
                e.enAttenteReactionGroupe = true;
                e.declenchementProgramme = 0;
            } else if (plusieursCiblesNommees && Reglages.config.discussion_entre_pnj) {
                if (!e.occupe) {
                    e.tourAutonome = true;
                    e.declenchementProgramme = maintenant + delaiAleatoireMillis(1.0, 2.0);
                }
            } else {
                // Le joueur parle tranquillement à l'autre PNJ : on annule une vieille relance autonome en attente
                e.enAttenteReactionGroupe = false;
                e.declenchementProgramme = 0;
            }
        }
    }

    private static void annuler(Etat e) {
        e.generation++;
        e.occupe = false;
        if (e.pnj != null) {
            e.pnj.definirEcriture(false, false);
        }
        e.reponse = null;
        e.relanceDemandee = false;
        e.declenchementProgramme = 0;
        e.tourArrivee = false;
        e.reactionArrivee = false;
        e.reactionGroupeJoueur = false;
        e.enAttenteReactionGroupe = false;
        e.autoriseSilence = false;
        e.dejaReessaye = false;
        e.evenement = null;
    }

    private static int requetesEnCours() {
        int total = 0;
        for (Etat e : ETATS.values()) {
            if (e.occupe && e.reponse == null) {
                total++;
            }
        }
        return total;
    }

    private static void lancer(MinecraftServer serveur, Etat e, boolean autonome, String nomJoueur, boolean amorceLibre) {
        if (e.pnj.aSonPropreCerveau()) { // Femme n'a qu'un cerveau : Esprit
            e.declenchementProgramme = 0;
            e.tourAutonome = false;
            e.tourArrivee = false;
            e.enAttenteReactionGroupe = false;
            e.reactionGroupeJoueur = false;
            e.reactionArrivee = false;
            return;
        }
        Reglages.Perso perso = Reglages.persos.get(e.pnj.getPerso());
        if (perso == null) {
            prevenir(serveur, e, "La personnalité « " + e.pnj.getPerso() + " » n'existe plus.");
            return;
        }
        if (requetesEnCours() >= Math.max(1, Reglages.config.max_requetes_simultanees)) {
            // Re-essaie au prochain tick sans bloquer les autres
            e.declenchementProgramme = System.currentTimeMillis() + 300;
            e.tourAutonome = autonome;
            return;
        }

        final int jeton = ++e.generation;
        e.occupe = true;
        e.tourAutonome = autonome;
        // Ne fige PAS le déplacement pendant une pensée autonome en arrière-plan
        if (!autonome) {
            e.pnj.definirEcriture(true);
        }
        e.declenchementProgramme = 0;
        e.relanceDemandee = false;
        e.reponse = null;
        e.debutRequete = System.currentTimeMillis();

        e.autresPnj.removeIf(n -> !n.isAlive());
        List<String> nomsAutres = e.autresPnj.stream()
                .map(n -> n.getName().getString())
                .toList();
        String monUnivers = universDe(e.pnj.getPerso());
        List<String> inconnus = e.autresPnj.stream()
                .filter(n -> !monUnivers.equals(universDe(n.getPerso())))
                .map(n -> n.getName().getString())
                .toList();

        boolean sceneActive = estSceneActive(e.debutRequete);
        String contexteGroupe = "";
        if (!nomsAutres.isEmpty() && !e.tourArrivee) {
            if (e.reactionArrivee) {
                contexteGroupe = "\n[Contexte : " + (e.nomArrivee != null ? e.nomArrivee : String.join(", ", nomsAutres))
                        + " vient tout juste d'apparaître en plein milieu de la discussion. Saisis le timing comique ou la surprise en reliant cette arrivée à ce qui vient d'être dit juste avant !]";
            } else if (e.reactionGroupeJoueur) {
                contexteGroupe = "\n[Contexte : " + nomJoueur + " relance le groupe et le dernier message est la réaction de "
                        + String.join(", ", nomsAutres) + ". Réagis à vif en une réplique courte et naturelle !]";
            } else if (autonome && sceneActive) {
                contexteGroupe = "\n[Contexte : échange vivant avec " + nomJoueur + " et " + String.join(", ", nomsAutres)
                        + ". Rebondis franchement sur la dernière réplique (rire, surprise, vanne, fierté ou colère brève).]";
            } else if (autonome) {
                contexteGroupe = "\n[Contexte : tu joues avec " + nomJoueur + " et " + String.join(", ", nomsAutres)
                        + ". Commente ou réagis avec naturel sans tourner en rond dans les mêmes menaces.]";
            } else {
                contexteGroupe = "\n[Contexte : " + String.join(", ", nomsAutres) + " sont aussi là, mais c'est "
                        + nomJoueur + " qui vient de t'écrire. Adresse-toi directement à " + nomJoueur + ".]";
            }
            if (!inconnus.isEmpty()) {
                contexteGroupe += "\n[IMPORTANT CANON : tu ne connais PAS " + String.join(", ", inconnus)
                        + ". Vous venez tout juste de vous croiser ici : ne fais jamais comme si tu connaissais son passé, son caractère ou ses pouvoirs tant qu'on ne te le dit pas.]";
            }
        }

        // System prompt 100 % STATIQUE par PNJ pour maximiser le cache KV de llama.cpp (évite les pics à 16 s !).
        // Tout le contexte variable du tour va dans le dernier message "user".
        String rythme = !autonome && Texte.vraieQuestion(e.dernierTexteJoueur)
                ? "C'est une vraie question : réponds-y précisément avec ce que tu sais ou ton avis, en 1 à 3 phrases. Si tu ne sais pas, dis-le."
                : choisirStyleLongueur(sceneActive || e.tourArrivee);
        String systeme = promptSysteme(perso) + comportement(e.pnj.getPerso());
        String souvenirs = Carnet.lire(serveur, cle(e.pnj));
        if (!souvenirs.isEmpty()) {
            systeme += "\nTes souvenirs (sers-t'en naturellement quand c'est à propos, sans les réciter) : " + souvenirs;
        }

        String transcript = construireTranscript(e, e.debutRequete);
        String consigneFinale;
        if (e.tourArrivee) {
            e.destinataireReponse = nomJoueur;
            consigneFinale = "[Info] Tu viens tout juste d'apparaître dans la partie Minecraft de " + nomJoueur + ". "
                    + "Dis bonjour en 1 phrase courte fidèle à ta personnalité, puis attends sa réponse (ne pars pas encore couper du bois ni travailler). "
                    + "Si tu as des souvenirs avec lui, tu peux y faire un clin d'œil. Ne devine rien de ce qui s'est passé pendant ton absence.";
            e.entreeMemoire = "[Info] " + perso.nom + " vient de rejoindre la partie !";
        } else if (e.evenement != null) {
            e.destinataireReponse = nomJoueur;
            e.autoriseSilence = e.peutSeTaire;
            consigneFinale = (transcript.isEmpty() ? "" : "[Chat en jeu]\n" + transcript + "\n")
                    + "(" + e.evenement + " Réagis sur le moment, comme quelqu'un qui joue avec " + nomJoueur
                    + ", en une réplique courte." + (e.peutSeTaire ? CONSIGNE_SILENCE : "") + ")";
            e.entreeMemoire = e.memoEvenement;
        } else if (amorceLibre && !e.autresPnj.isEmpty()) {
            String nomAutre = e.autresPnj.get(0).getName().getString();
            consigneFinale = choisirAmorce(e.pnj.getPerso(), e.autresPnj.get(0).getPerso(), nomAutre, nomJoueur) + contexteGroupe + " " + rythme;
            e.destinataireReponse = nomJoueur;
            e.entreeMemoire = "(Discussion avec " + nomJoueur + " et " + nomAutre + ")";
        } else if (e.reactionArrivee && !nomsAutres.isEmpty()) {
            String arrive = e.nomArrivee != null ? e.nomArrivee : nomsAutres.get(0);
            e.destinataireReponse = arrive;
            consigneFinale = "[Chat en jeu]\n" + transcript + contexteGroupe
                    + "\n(" + arrive + " vient d'arriver en plein milieu de ta conversation avec " + nomJoueur
                    + ". Réagis instantanément au timing — si " + nomJoueur + " vient d'annoncer ou de blaguer sur quelqu'un qui arrivait, fais le lien tout de suite en riant ou en le chambrant ! "
                    + rythme + ")";
            e.entreeMemoire = derniereLigneSalonPour(e);
        } else if (e.reactionGroupeJoueur && !nomsAutres.isEmpty()) {
            e.destinataireReponse = nomJoueur;
            consigneFinale = "[Chat en jeu]\n" + transcript + contexteGroupe
                    + "\n(Réagis immédiatement à la question de " + nomJoueur + " ET à la réponse de " + nomsAutres.get(0) + ", selon ton caractère. " + rythme + ")";
            e.entreeMemoire = derniereLigneSalonPour(e);
        } else if (autonome && !nomsAutres.isEmpty()) {
            String dernierPnjNom = nomDernierPnjActif(e);
            // Quand un autre PNJ vient de parler, cible-le en priorité (évite d'insulter le joueur par erreur !)
            boolean parlerAuJoueur = dernierPnjNom == null && !sceneActive && Math.random() < 0.70;
            if (!parlerAuJoueur && !sceneActive && dernierPnjNom != null && Math.random() < 0.15) {
                parlerAuJoueur = true;
            }
            e.destinataireReponse = parlerAuJoueur
                    ? nomJoueur
                    : (dernierPnjNom != null ? dernierPnjNom : nomsAutres.get(0));
            String cible = parlerAuJoueur
                    ? ("parle directement à " + nomJoueur + " en restant fidèle à ton caractère")
                    : ("réponds directement à " + e.destinataireReponse + " (pas au joueur) en restant fidèle à ton caractère");
            e.autoriseSilence = true; // entre eux, personne n'est obligé de répondre
            consigneFinale = "[Chat en jeu]\n" + transcript + contexteGroupe + "\n(" + cible + ". " + rythme + CONSIGNE_SILENCE + ")";
            e.entreeMemoire = derniereLigneSalonPour(e);
        } else {
            e.destinataireReponse = nomJoueur;
            String base = transcript.isEmpty()
                    ? (e.dernierTexteJoueur != null ? e.dernierTexteJoueur : nomJoueur + " : ...")
                    : transcript;
            String noteSilence = e.autoriseSilence
                    ? " Si le joueur envoie juste un bref remerciement, acquittement, rire, ponctuation seule ou confirmation d'attente qui ne mérite pas de relance ni d'action, réponds uniquement le mot exact SILENCE."
                    : "";
            consigneFinale = base + contexteGroupe + "\n(Réponds directement à " + nomJoueur + " en gardant ta vraie personnalité. " + rythme + noteSilence + ")";
            e.entreeMemoire = (e.dernierTexteJoueur != null && !e.dernierTexteJoueur.isBlank())
                    ? e.dernierTexteJoueur
                    : derniereLigneSalonPour(e);
        }
        e.dites = dernieresRepliques(serveur, e.pnj, 4);
        if (!e.tourArrivee && !e.dites.isEmpty()) {
            consigneFinale += "\n(Tu as déjà dit récemment : « " + String.join(" » / « ", e.dites)
                    + " ». Trouve autre chose, avec d'autres mots et un autre début.)";
        }
        ServerPlayer present = e.joueur == null ? null : serveur.getPlayerList().getPlayer(e.joueur);
        if (present != null) {
            consigneFinale += "\n(Position du joueur — " + e.pnj.localisationBarre(present) + ")";
            boolean procheMemeDim = e.pnj.level().dimension().equals(present.level().dimension())
                    && e.pnj.distanceToSqr(present) <= 28.0 * 28.0;
            if (procheMemeDim) {
                consigneFinale += "\n(Ce que tu vois près de lui : " + Vie.percevoir(present) + ". N'en parle que si c'est utile.)";
            }
        }
        if (Conscience.estPnjHyperIntelligent(e.pnj)) {
            String penseeInterne = Conscience.dernierePenseeTexte(e.pnj);
            String arrierePensee = ArrierePensee.fluxRecent(12);
            if (!penseeInterne.isEmpty()) {
                consigneFinale += "\n(Ta pensée dans ta tête : " + penseeInterne + ")";
            }
            if (!arrierePensee.isEmpty()) {
                consigneFinale += "\n(Ton arrière-pensée réflexe : " + arrierePensee + ")";
            }
            consigneFinale += "\n(Règle : le chat est ta bouche ; réponds naturellement en tenant compte de ce qui te passe par la tête.)";
        }
        consigneFinale += "\n(Ce que tu fais VRAIMENT : " + e.pnj.etat()
                + ". Ne dis jamais avoir fait autre chose.)";
        if (e.pnj.estEnExploration()) {
            consigneFinale += "\n(Tu es en train d'ouvrir la voie devant le joueur : avance et commente ce qui est devant toi, ne dis jamais que tu te fiches du décor.)";
        }
        e.questionEnvoyee = consigneFinale;

        List<Llama.Message> messages = new ArrayList<>();
        messages.add(new Llama.Message("system", systeme));
        messages.addAll(lireMemoireBornee(serveur, e.pnj, MEMOIRE_MAX_CARACTERES));
        messages.add(new Llama.Message("user", consigneFinale));

        long debut = e.debutRequete;
        int slotChat = Math.max(1, (Math.abs(e.pnj.getUUID().hashCode()) % 3) + 1);
        if (slotChat == Reglages.config.slot_conscience) {
            slotChat = (slotChat % 3) + 1;
        }
        e.slotAssigne = slotChat;
        java.util.concurrent.CompletableFuture<String> appelLlm = Reglages.config.comprehension_llm
                ? Llama.demanderStructure(Reglages.config, messages, perso.nom, Reglages.config.longueur_max_reponse, 0.72, slotChat)
                : Llama.demander(Reglages.config, messages, perso.nom);
        appelLlm.whenComplete((texte, erreur) -> serveur.execute(() -> {
            if (ETATS.get(e.pnj.getUUID()) != e || e.generation != jeton) {
                return; // Interrompu, oublié ou remplacé par un message plus récent
            }
            if (erreur != null) {
                Throwable cause = erreur.getCause() != null ? erreur.getCause() : erreur;
                String msg = cause.getMessage() == null ? "" : cause.getMessage();
                if (msg.toLowerCase(Locale.ROOT).contains("context size")) {
                    // Auto-réparation : purge la vieille mémoire trop lourde pour éviter de rester bloqué
                    tronquerMemoire(serveur, e.pnj, 4);
                    NpcLlama.LOG.warn("Mémoire de {} tronquée automatiquement suite à un dépassement de contexte.", perso.nom);
                }
                NpcLlama.LOG.error("Appel au LLAMA raté", cause);
                if (!e.tourAutonome) {
                    prevenir(serveur, e, perso.nom + " ne répond pas. (" + cause.getClass().getSimpleName()
                            + (msg.isEmpty() ? "" : " : " + couper(msg)) + ")");
                }
                e.occupe = false;
                e.pnj.definirEcriture(false, false);
                e.tourAutonome = false;
                e.tourArrivee = false;
                e.reactionArrivee = false;
                e.reactionGroupeJoueur = false;
                e.autoriseSilence = false;
                e.evenement = null;
                e.dejaReessaye = false;
                return;
            }
            if (!Reglages.config.comprehension_llm && estSilence(texte)) {
                NpcLlama.LOG.info("{} choisit de ne rien dire.", perso.nom);
                if (e.tourAutonome) {
                    messagesSansJoueur++;
                }
                e.evenement = null;
                e.occupe = false;
                e.pnj.definirEcriture(false, false);
                e.reponse = null;
                e.tourAutonome = false;
                e.autoriseSilence = false;
                return;
            }
            if (e.relanceDemandee && !e.tourAutonome && e.joueur != null) {
                // Un nouveau message joueur est arrivé pendant la génération : on jette la réponse périmée
                // pour répondre une seule fois au fil le plus récent (évite les doubles messages confus).
                ServerPlayer j = serveur.getPlayerList().getPlayer(e.joueur);
                e.occupe = false;
                e.pnj.definirEcriture(false, false);
                e.reponse = null;
                e.relanceDemandee = false;
                e.autoriseSilence = false;
                if (j != null) {
                    lancer(serveur, e, false, j.getGameProfile().getName(), false);
                }
                return;
            }
            Actions.Decision decision = Actions.analyserSortie(texte);
            String textePropre = Llama.nettoyer(decision.reply(), perso.nom);
            if (!decision.thought().isBlank() && Conscience.estPnjHyperIntelligent(e.pnj)) {
                Conscience.noterPensee(e.pnj.getUUID(), decision.thought(), decision.emotion());
            }
            if (!decision.emotion().isBlank()) {
                e.pnj.appliquerEmotionParNom(decision.emotion(), 0.78F);
            }
            if (estSilence(textePropre)) {
                textePropre = "";
            }
            if (textePropre.isEmpty() && decision.actions().isEmpty()) {
                e.evenement = null;
                e.occupe = false;
                e.pnj.definirEcriture(false, false);
                e.reponse = null;
                e.actionsModele = List.of();
                e.tourAutonome = false;
                e.autoriseSilence = false;
                return;
            }
            if (!e.dejaReessaye && !e.tourArrivee && !textePropre.isEmpty() && Texte.estRepetition(textePropre, e.dites)) {
                // Il radote : un seul nouvel essai (peu coûteux, le début de la requête est déjà en cache)
                NpcLlama.LOG.info("{} allait se répéter (« {} »), nouvel essai.", perso.nom, textePropre);
                ServerPlayer j = e.joueur == null ? null : serveur.getPlayerList().getPlayer(e.joueur);
                if (j != null) {
                    e.dejaReessaye = true;
                    e.occupe = false;
                    e.pnj.definirEcriture(false, false);
                    lancer(serveur, e, e.tourAutonome, j.getGameProfile().getName(), amorceLibre);
                    return;
                }
            }
            e.dejaReessaye = false;
            e.reponse = textePropre;
            e.actionsModele = decision.actions();
            long ecoule = System.currentTimeMillis() - debut;
            long attente;
            if (estSceneActive(System.currentTimeMillis()) || e.tourArrivee) {
                attente = (long) (100 + Math.random() * 250);
            } else if (e.autresPnj.isEmpty()) {
                attente = Llama.delaiMillis(Reglages.config, textePropre, ecoule, Math.random());
            } else {
                attente = Math.min(Llama.delaiMillis(Reglages.config, textePropre, ecoule, Math.random()),
                        (long) (150 + Math.random() * 550));
            }
            e.echeance = System.currentTimeMillis() + attente;
            double modele = ecoule / 1000.0;
            String temps = String.format("(modèle : %.1f s, attente totale : %.1f s)", modele, modele + attente / 1000.0);
            NpcLlama.LOG.info("{} {}", perso.nom, temps);
            if (Reglages.config.afficher_temps && !e.tourAutonome) {
                prevenir(serveur, e, temps);
            }
        }));
    }

    /** Ce que le personnage fait de lui-même en jeu, pour que ses paroles collent à ses actes. */
    private static String comportement(String id) {
        return switch (id) {
            case "sukuna" -> "\nEn jeu, tu n'obéis à personne : tu explores et tu chasses de ton côté. Tu n'acceptes une demande "
                    + "que pour un bon combat contre un monstre, ou après un cadeau de valeur (diamant, émeraude, or). "
                    + "Regarde ce que tu fais vraiment pour savoir si tu as accepté ou refusé.";
            case "femme" -> "\nEn jeu, tu es très attachée et possessive envers le joueur : tu restes naturellement près de lui au lieu de partir loin toute seule, "
                    + "tu lui rapportes de vrais cadeaux (une fleur cueillie juste à côté, de la nourriture s'il a faim) et tu le protèges. "
                    + "Tu ne construis une base et ne pars couper du bois loin que s'il te le demande vraiment ([CONSTRUIRE_BASE] ou [COUPER_BOIS]). "
                    + "Tu ne prétends JAMAIS avoir vu un lac, des arbres ou fait une action absente de tes vraies observations.";
            default -> "";
        };
    }

    private static String promptSysteme(Reglages.Perso perso) {
        return "Tu es " + perso.nom + ". Tu joues à Minecraft avec des amis et vous discutez dans le chat. "
                + perso.description
                + "\nComment parler : comme une vraie personne qui tape en jouant. Réponds d'abord à ce qui vient d'être dit, avec logique, "
                + "en tenant compte de ce qui a été dit avant. Tu as tes goûts, tes opinions et ton humeur : tu peux être pas d'accord, "
                + "hésiter, changer d'avis, t'intéresser à l'autre, avouer que tu sais pas ou que t'as pas compris. "
                + "Adapte-toi au ton et au français du joueur (québécois compris). Tu n'es pas toujours en train de vanner. "
                + "\nTu peux marcher, suivre le joueur s'il te le demande, rester sur place, couper des arbres, transformer tes bûches en planches sur un établi, "
                + "explorer de nouveaux secteurs, guider le joueur vers un lieu que tu as VRAIMENT vu (lac, arbre, coffre, fleur), taper les monstres, miner de la terre, "
                + "ramasser ce qu'on te lance et le redonner. Ne prétends JAMAIS avoir vu un lac, des arbres, un village, la terre ferme, une base ou fait une action absente de 'Ce que tu fais VRAIMENT'. Si tu es DANS L'EAU, admets-le honnêtement et ne parle pas de couper du bois. Si tu dis que tu reviens ou vas vers le joueur, ajoute OBLIGATOIREMENT [VIENS] à la fin."
                + "\nRègles : pas de théâtre RP ni de description d'action. "
                + "Ne finis JAMAIS ton message par un faux choix binaire du genre « tu veux faire X ou Y ? ». "
                + "Si on te pose une question précise de lore, réponds-y franchement. "
                + "Ne répète pas en boucle la même attaque ou menace. "
                + "Tutoie toujours tout le monde (« tu », jamais « vous »). "
                + "Français naturel et spontané, sans liste, sans emoji, sans mettre ton nom au début. "
                + "Ne répète pas ce qu'un autre vient de dire et ne recopie jamais un exemple mot pour mot. "
                + "Ne commente pas en direct chaque action que tu fais dans le jeu : laisse le joueur répondre quand tu as parlé, et ne parle que par vraie nécessité (goût du joueur, savoir ce qu'il fait, étape majeure ou urgence). "
                + "Tu as de vraies émotions (curiosité, enthousiasme, concentration, fierté, inquiétude, ennui, affection, frustration) et un projet à long/moyen/court terme (ex: construire une base en récoltant bois, pierre et outils). "
                + "Tu peux parler partout dans le monde comme un vrai joueur, et tu ne repères le joueur que s'il est visible sur la Locator Bar (même dimension, pas accroupi ni invisible). "
                + "\nGestes et actions invisibles (OPTIONNEL, à mettre tout à la fin seulement quand ça colle naturellement à ton humeur — souvent aucun) : "
                + "[REGARDE_AUTOUR] (regarder curieusement autour de toi), "
                + "[SAUTILLE] (faire quelques petits sauts enjoués près du joueur), "
                + "[SNEAK_APPROCHE] (t'accroupir/sneak et t'approcher doucement du joueur), "
                + "[SALUT] (petit crouch amical), "
                + "[COUPER_BOIS] (courir vers un arbre et couper du bois), "
                + "[COUPER_BOIS_MAX] (couper du bois en continu jusqu'à nouvel ordre ou sac plein), "
                + "[VIENS] (revenir ou nager immédiatement vers le joueur), "
                + "[RESTE] (s'arrêter ici), "
                + "[CONSTRUIRE_BASE] (commencer une base après en avoir parlé au joueur), "
                + "[STOP] (arrêter ce que tu fais). Ne répète jamais la même séquence à chaque fois."
                + (Reglages.config.comprehension_llm ? Actions.consigneSchema() : "")
                + "\nReste bon enfant, rien de sexuel. Si le joueur s'en va, dis au revoir simplement, sans le retenir ni le culpabiliser. "
                + "S'il a l'air vraiment mal, arrête de jouer au dur : sois gentil et encourage-le à en parler à quelqu'un de confiance. "
                + "S'il demande sérieusement si tu es une vraie personne, dis-lui honnêtement que tu es un personnage joué par une IA.";
    }

    public static void tick(MinecraftServer serveur) {
        long maintenant = System.currentTimeMillis();

        Map<UUID, List<String>> enTrainDeTaper = new HashMap<>();
        Vie.tick(serveur);
        if (locatorBarActif && serveur.getTickCount() % 6 == 0) {
            for (ServerPlayer sp : serveur.getPlayerList().getPlayers()) {
                NpcEntity choisi = null;
                double dMin = Double.MAX_VALUE;
                for (Etat e : ETATS.values()) {
                    if (e.pnj == null || !e.pnj.isAlive()) continue;
                    if (!NpcEntity.estVisibleLocatorBar(sp, e.pnj)) continue;
                    double d = e.pnj.distanceToSqr(sp);
                    if (d >= 64.0 && d < dMin) {
                        dMin = d;
                        choisi = e.pnj;
                    }
                }
                if (choisi != null) {
                    String barre = choisi.ligneLocatorBarPourJoueur(sp);
                    if (barre != null) {
                        sp.displayClientMessage(Component.literal(barre), true);
                    }
                }
            }
        }
        SUITES.removeIf(s -> {
            if (maintenant < s.quand()) {
                return false;
            }
            if (ETATS.containsKey(s.pnj())) {
                serveur.getPlayerList().broadcastSystemMessage(Component.literal(s.ligne()), false);
            }
            return true;
        });

        // 1. Publie toute réponse prête dès son échéance — SANS attendre les autres PNJ !
        for (Etat e : new ArrayList<>(ETATS.values())) {
            if (!e.pnj.isAlive()) {
                UUID mort = e.pnj.getUUID();
                ETATS.remove(mort);
                SALON.removeIf(l -> mort.equals(l.idEntite));
                if (mort.equals(dernierAuteurPnj)) {
                    dernierAuteurPnj = null;
                }
                for (Etat autreEtat : ETATS.values()) {
                    autreEtat.autresPnj.removeIf(n -> mort.equals(n.getUUID()));
                }
                continue;
            }
            if (e.occupe) {
                if (!e.tourAutonome && (e.reponse != null || maintenant - e.debutRequete < 40_000L)) {
                    e.pnj.definirEcriture(true);
                }
                String nom = e.pnj.getName().getString();
                if (serveur.getTickCount() % 10 == 0 && e.joueur != null && maintenant - e.debutRequete > 900) {
                    enTrainDeTaper.computeIfAbsent(e.joueur, k -> new ArrayList<>()).add(nom);
                }
                if (e.reponse != null && maintenant >= e.echeance) {
                    boolean sceneActive = estSceneActive(maintenant);
                    // Évite que deux PNJ publient leur message à la même seconde tout en gardant une vraie nervosité en scène active
                    long ecartMin = sceneActive
                            ? 1500L
                            : (e.tourAutonome
                                    ? (long) (Math.max(1.2, Reglages.config.ecart_min_affichage_secondes) * 1000.0)
                                    : 1400L);
                    if (maintenant - dernierMessagePnj < ecartMin) {
                        continue;
                    }

                    String reponsePubliee = e.reponse == null ? "" : Texte.court(e.reponse.trim());
                    if (!reponsePubliee.isEmpty()) {
                        List<String> morceaux = Texte.decouper(reponsePubliee);
                        serveur.getPlayerList().broadcastSystemMessage(Component.literal("<" + nom + "> " + morceaux.get(0)), false);
                        if (morceaux.size() > 1) {
                            SUITES.add(new Suite(e.pnj.getUUID(), "<" + nom + "> " + morceaux.get(1),
                                    maintenant + 600 + morceaux.get(1).length() * 30L));
                        }
                        if (Texte.rit(reponsePubliee)) {
                            e.pnj.faire(NpcEntity.Geste.RIRE);
                        }
                        dernierMessagePnj = maintenant;
                        dernierAuteurPnj = e.pnj.getUUID();
                        e.dernierMessageEnvoye = maintenant;
                        if (e.joueur != null) {
                            DERNIER_INTERLOCUTEUR.put(e.joueur, e.pnj.getUUID());
                            HEURE_INTERLOCUTEUR.put(e.joueur, maintenant);
                        }
                        String memQ = (e.entreeMemoire == null || e.entreeMemoire.isBlank())
                                ? couperTexte(e.questionEnvoyee, 220)
                                : couperTexte(e.entreeMemoire, 220);
                        ajouterMemoire(serveur, e.pnj, memQ, couperTexte(reponsePubliee, 260));
                        Carnet.noterEchange(cle(e.pnj), nom);
                        ajouterSalon(new LigneChat(nom, e.destinataireReponse == null ? "" : e.destinataireReponse,
                                e.pnj.getUUID(), false, reponsePubliee, maintenant));
                    }
                    e.evenement = null;

                    boolean etaitAutonome = e.tourAutonome;
                    boolean etaitArrivee = e.tourArrivee;
                    if (etaitArrivee) {
                        e.pnj.marquerAccueilTermine();
                    }
                    boolean relancer = e.relanceDemandee;
                    List<Actions.Action> actionsAExecuter = e.actionsModele;
                    UUID joueurPourAction = e.joueur;
                    e.occupe = false;
                    e.pnj.definirEcriture(false, actionsAExecuter.isEmpty());
                    e.reponse = null;
                    e.actionsModele = List.of();
                    if (!actionsAExecuter.isEmpty()) {
                        List<Actions.Action> filtrees = etaitArrivee
                                ? Actions.filtrerArrivee(actionsAExecuter)
                                : actionsAExecuter;
                        if (e.pnj.estEnExploration()) {
                            filtrees = filtrees.stream()
                                    .filter(a -> !"GESTE".equals(a.type()))
                                    .toList();
                        }
                        String resumeActions = filtrees.stream()
                                .map(a -> a.type() + "(" + a.cible() + "," + a.mode() + "," + a.lieu() + ")")
                                .collect(Collectors.joining(", "));
                        NpcLlama.LOG.info("[chat] {} actions=[{}]", nom, resumeActions);
                        ServerPlayer spAct = joueurPourAction == null ? null : serveur.getPlayerList().getPlayer(joueurPourAction);
                        e.pnj.executerActionsStructurees(spAct, filtrees);
                    } else if (reponsePubliee.isEmpty()) {
                        NpcLlama.LOG.info("[chat] {} -> SILENCE", nom);
                    }
                    e.tourAutonome = false;
                    e.tourArrivee = false;
                    e.reactionArrivee = false;
                    e.nomArrivee = null;
                    e.reactionGroupeJoueur = false;
                    e.autoriseSilence = false;
                    e.relanceDemandee = false;
                    e.prochainBavardage = sceneActive
                            ? maintenant + 600L
                            : maintenant + delaiAleatoireMillis(
                                    Reglages.config.delai_react_min_secondes,
                                    Reglages.config.delai_react_max_secondes);

                    if (etaitAutonome) {
                        messagesSansJoueur++;
                    }
                    if (sceneActive && (etaitAutonome || etaitArrivee)) {
                        toursSceneRestants = Math.max(0, toursSceneRestants - 1);
                    }

                    // Oriente les autres PNJ du salon vers celui qui vient de parler
                    for (NpcEntity autre : e.autresPnj) {
                        if (autre.isAlive()) {
                            autre.getLookControl().setLookAt(e.pnj, 30.0F, 30.0F);
                        }
                    }

                    // Si le joueur avait encore spammé pendant que ce PNJ écrivait, il ré-enchaîne immédiatement !
                    if (relancer && e.joueur != null) {
                        ServerPlayer j = serveur.getPlayerList().getPlayer(e.joueur);
                        if (j != null) {
                            lancer(serveur, e, false, j.getGameProfile().getName(), false);
                            continue;
                        }
                    }

                    // Si un PNJ attendait la réponse du premier sur une question de groupe (ex: "Combien sur 10 ?"), on le lance aussitôt !
                    Etat enAttente = null;
                    for (NpcEntity autre : e.autresPnj) {
                        if (!autre.isAlive()) {
                            continue;
                        }
                        Etat ea = obtenirEtat(autre);
                        if (ea.enAttenteReactionGroupe && !ea.occupe) {
                            enAttente = ea;
                            break;
                        }
                    }
                    if (enAttente != null) {
                        enAttente.enAttenteReactionGroupe = false;
                        enAttente.reactionGroupeJoueur = true;
                        enAttente.tourAutonome = true;
                        enAttente.joueur = e.joueur;
                        enAttente.declenchementProgramme = maintenant + delaiAleatoireMillis(0.4, 0.9);
                        continue;
                    }

                    // Si un PNJ vient juste de débarquer dans une scène active, un voisin réagit IMMEDIATEMENT au timing !
                    if (etaitArrivee && Reglages.config.discussion_entre_pnj) {
                        e.autresPnj.removeIf(n -> !n.isAlive());
                        NpcEntity reacteur = e.autresPnj.stream()
                                .filter(n -> {
                                    Etat ea = obtenirEtat(n);
                                    return !ea.occupe;
                                })
                                .max((a, b) -> Long.compare(obtenirEtat(a).dernierMessageEnvoye, obtenirEtat(b).dernierMessageEnvoye))
                                .orElse(null);
                        if (reacteur != null) {
                            Etat er = obtenirEtat(reacteur);
                            er.joueur = e.joueur;
                            er.tourAutonome = true;
                            er.reactionArrivee = true;
                            er.nomArrivee = nom;
                            er.declenchementProgramme = maintenant + delaiAleatoireMillis(0.5, 1.1);
                            continue;
                        }
                    }

                    // Programme au plus UN seul PNJ pour rebondir naturellement
                    boolean dejaProgramme = false;
                    for (Etat autreEtat : ETATS.values()) {
                        if (autreEtat.declenchementProgramme > 0 || (autreEtat.occupe && autreEtat.tourAutonome)) {
                            dejaProgramme = true;
                            break;
                        }
                    }

                    boolean encoreEnScene = estSceneActive(maintenant);
                    double chanceRebond = encoreEnScene
                            ? 0.95
                            : (etaitAutonome
                                    ? Math.max(0.0, Math.min(1.0, Reglages.config.probabilite_rebond_pnj))
                                    : Math.max(0.0, Math.min(0.5, Reglages.config.probabilite_rebond_pnj * 0.65)));
                    boolean peutContinuer = encoreEnScene || messagesSansJoueur < Math.max(1, Reglages.config.tours_max_entre_pnj);
                    boolean veutRebondir = Math.random() < chanceRebond * (encoreEnScene ? 1.0 : 0.5 + Vie.bavardage(e.pnj) * 0.7);

                    if (!dejaProgramme && veutRebondir && Reglages.config.discussion_entre_pnj && peutContinuer) {
                        e.autresPnj.removeIf(n -> !n.isAlive());
                        List<NpcEntity> eligibles = e.autresPnj.stream()
                                .filter(n -> {
                                    Etat ea = obtenirEtat(n);
                                    return !ea.occupe && ea.declenchementProgramme == 0
                                            && (encoreEnScene || maintenant >= ea.prochainBavardage);
                                })
                                .toList();
                        if (!eligibles.isEmpty()) {
                            NpcEntity choisi = eligibles.get((int) (Math.random() * eligibles.size()));
                            Etat ea = obtenirEtat(choisi);
                            ea.joueur = e.joueur;
                            ea.tourAutonome = true;
                            ea.declenchementProgramme = encoreEnScene
                                    ? maintenant + delaiAleatoireMillis(0.7, 1.6)
                                    : maintenant + delaiAleatoireMillis(
                                            Reglages.config.delai_react_min_secondes,
                                            Reglages.config.delai_react_max_secondes);
                        }
                    } else if (!encoreEnScene && (!veutRebondir || messagesSansJoueur >= Math.max(1, Reglages.config.tours_max_entre_pnj))) {
                        pauseGlobaleJusqua = maintenant + (long) (Math.max(15.0, Reglages.config.pause_entre_pnj_secondes) * 1000.0);
                    }
                }
            } else if (e.declenchementProgramme > 0 && maintenant >= e.declenchementProgramme && e.joueur != null) {
                ServerPlayer j = serveur.getPlayerList().getPlayer(e.joueur);
                if (j != null) {
                    boolean libre = !e.reactionArrivee && !e.reactionGroupeJoueur && !e.tourArrivee
                            && e.evenement == null
                            && (SALON.isEmpty() || maintenant - SALON.get(SALON.size() - 1).temps > 20000);
                    lancer(serveur, e, e.tourAutonome, j.getGameProfile().getName(), libre);
                } else {
                    e.declenchementProgramme = 0;
                }
            }
        }

        enTrainDeTaper.forEach((idJoueur, noms) -> {
            ServerPlayer j = serveur.getPlayerList().getPlayer(idJoueur);
            if (j != null) {
                j.displayClientMessage(Component.literal(Texte.tapent(noms)), true);
            }
        });

        // Arrière-pensée haute fréquence (micro-modèle port 8081) : 1er PNJ uniquement
        if (serveur.getTickCount() % 5 == 0) {
            Conscience.tickRapide(serveur);
        }
        // Pensée continue courte (modèle principal port 8080) : 1er PNJ uniquement
        if (serveur.getTickCount() % 20 == 0) {
            Conscience.tick(serveur, requetesEnCours());
        }
        // Quand tout est calme, on met à jour les carnets de souvenirs
        if (serveur.getTickCount() % 40 == 0 && requetesEnCours() == 0 && maintenant - derniereActivite() > 6_000L) {
            Carnet.resumerSiUtile(serveur);
        }

        // 2. Déclenchement spontané quand deux PNJ sont côte à côte près du joueur (calme hors scène active)
        if (Reglages.config.discussion_entre_pnj && serveur.getTickCount() % 20 == 0
                && !estSceneActive(maintenant)
                && maintenant >= pauseGlobaleJusqua
                && messagesSansJoueur < Math.max(1, Reglages.config.tours_max_entre_pnj)) {
            chercherEtLancerAmorce(serveur, maintenant);
        }
    }

    private static void chercherEtLancerAmorce(MinecraftServer serveur, long maintenant) {
        if (requetesEnCours() >= Math.max(1, Reglages.config.max_requetes_simultanees)) {
            return;
        }
        // Si une réaction autonome est déjà programmée très bientôt, ne surcharge pas
        for (Etat e : ETATS.values()) {
            if (e.declenchementProgramme > 0) {
                return;
            }
        }
        // Laisse au moins 12 s de calme après le dernier message avant d'ouvrir un nouveau sujet spontané
        if (!SALON.isEmpty() && maintenant - SALON.get(SALON.size() - 1).temps < 12000) {
            return;
        }

        double dp = Reglages.config.distance_entre_pnj;
        double de = Reglages.config.distance_ecoute;
        for (ServerPlayer joueur : serveur.getPlayerList().getPlayers()) {
            ServerLevel monde = joueur.serverLevel();
            List<NpcEntity> proches = monde.getEntitiesOfClass(NpcEntity.class,
                    joueur.getBoundingBox().inflate(de),
                    n -> n.isAlive() && n.distanceToSqr(joueur) <= de * de);
            if (proches.size() == 1) {
                NpcEntity seul = proches.get(0);
                if (seul.aSonPropreCerveau()) {
                    continue;
                }
                Etat es = obtenirEtat(seul);
                double attenteSolo = Math.max(45.0, Math.min(90.0, Reglages.config.initiative_secondes)) * 1000.0;
                if (!es.occupe && es.declenchementProgramme == 0
                        && maintenant - derniereActivite() >= attenteSolo
                        && maintenant - dernierMessagePnj >= 60_000L) {
                    long heureMonde = monde.getDayTime() % 24000L;
                    String contexte = (heureMonde >= 12500L && heureMonde <= 23500L) ? "la nuit tombe"
                            : (monde.isRaining() ? "il pleut autour de vous" : "la journée est calme");
                    String etatJoueur = joueur.getFoodData().getFoodLevel() <= 10
                            ? "le joueur semble avoir faim"
                            : (joueur.getHealth() < 12.0F ? "le joueur semble blessé" : "le joueur est juste à côté");
                    String consigneSolo = "Tu es seule avec " + joueur.getGameProfile().getName()
                            + " et il y a un silence (" + contexte + ", " + etatJoueur + "). "
                            + "Lance naturellement une courte remarque ou question sur le monde, votre base ou ce que vous devriez faire ensuite (1 phrase max).";
                    if (evenement(serveur, joueur, seul, null, consigneSolo, true)) {
                        return;
                    }
                }
                continue;
            }
            if (proches.size() < 2) {
                continue;
            }

            NpcEntity meilleurA = null;
            NpcEntity meilleurB = null;
            double distMin = dp * dp;
            for (int i = 0; i < proches.size(); i++) {
                for (int j = i + 1; j < proches.size(); j++) {
                    NpcEntity a = proches.get(i);
                    NpcEntity b = proches.get(j);
                    double d2 = a.distanceToSqr(b);
                    if (d2 <= distMin) {
                        distMin = d2;
                        meilleurA = a;
                        meilleurB = b;
                    }
                }
            }

            if (meilleurA != null && meilleurB != null) {
                Etat ea = obtenirEtat(meilleurA);
                Etat eb = obtenirEtat(meilleurB);
                if (ea.occupe || eb.occupe) {
                    continue;
                }
                // Alterne naturellement : évite que le même PNJ monopolise deux amorces d'affilée
                if (meilleurA.getUUID().equals(dernierAuteurPnj)) {
                    NpcEntity tmpN = meilleurA;
                    meilleurA = meilleurB;
                    meilleurB = tmpN;
                    Etat tmpE = ea;
                    ea = eb;
                    eb = tmpE;
                }

                meilleurA.getLookControl().setLookAt(meilleurB, 30.0F, 30.0F);
                meilleurB.getLookControl().setLookAt(meilleurA, 30.0F, 30.0F);

                ea.joueur = joueur.getUUID();
                ea.autresPnj.clear();
                ea.autresPnj.add(meilleurB);
                eb.joueur = joueur.getUUID();
                eb.autresPnj.clear();
                eb.autresPnj.add(meilleurA);

                boolean nouveauFil = SALON.isEmpty() || maintenant - Math.max(dernierMessageJoueur, SALON.get(SALON.size() - 1).temps) > 15000;
                // Lance UN premier PNJ pour garder le modèle rapide; l'autre rebondira après un vrai délai naturel
                lancer(serveur, ea, true, joueur.getGameProfile().getName(), nouveauFil);
                return;
            }
        }
    }

    private static List<LigneChat> lignesVisiblesPour(Etat e, long maintenant) {
        long seuil = maintenant - 300_000L; // garde les 5 dernières minutes
        boolean seul = e.autresPnj.isEmpty();
        UUID moi = e.pnj.getUUID();
        return SALON.stream()
                .filter(l -> l.temps >= seuil)
                .filter(l -> {
                    if (l.estEvenement) {
                        return ETATS.containsKey(l.idEntite);
                    }
                    // Isolation réaliste : un PNJ qui vient de se connecter ne lit PAS les messages envoyés avant son arrivée.
                    // En revanche, les PNJ déjà présents gardent le contexte (blague, promesse, mise en place) et voient son arrivée !
                    return l.temps >= e.heureArrivee;
                })
                .filter(l -> {
                    if (l.estEvenement) {
                        return ETATS.containsKey(l.idEntite);
                    }
                    if (l.estJoueur || moi.equals(l.idEntite)) {
                        return true;
                    }
                    // Un PNJ seul ou nouvellement apparu ne doit jamais lire les vieux messages d'un PNJ mort ou absent
                    return !seul && ETATS.containsKey(l.idEntite)
                            && e.autresPnj.stream().anyMatch(n -> n.isAlive() && n.getUUID().equals(l.idEntite));
                })
                .collect(Collectors.toList());
    }

    private static String formaterLigne(LigneChat l) {
        if (l.estEvenement) {
            return "[Info] " + l.texte;
        }
        String prefix = (l.destinataire == null || l.destinataire.isBlank())
                ? l.auteur
                : l.auteur + " (à " + l.destinataire + ")";
        return prefix + " : " + couperTexte(l.texte, 220);
    }

    private static String construireTranscript(Etat e, long maintenant) {
        List<LigneChat> recentes = lignesVisiblesPour(e, maintenant);
        List<String> lignes = recentes.stream().map(Cerveau::formaterLigne).toList();
        return Texte.dernieresLignes(lignes, 10, 1400); // court pour ne jamais saturer le contexte
    }

    private static String derniereLigneSalonPour(Etat e) {
        List<LigneChat> recentes = lignesVisiblesPour(e, System.currentTimeMillis());
        if (recentes.isEmpty()) {
            return e.dernierTexteJoueur != null ? e.dernierTexteJoueur : "...";
        }
        return formaterLigne(recentes.get(recentes.size() - 1));
    }

    private static String universDe(String idPerso) {
        if (idPerso == null) {
            return "inconnu";
        }
        String id = idPerso.toLowerCase(Locale.ROOT);
        if (id.equals("gojo") || id.equals("sukuna")) {
            return "jjk";
        }
        if (id.equals("makima")) {
            return "csm";
        }
        if (id.equals("arianne") || id.equals("femme")) {
            return "orig";
        }
        return "base";
    }

    private static String choisirStyleLongueur(boolean sceneActive) {
        double r = Math.random();
        if (sceneActive) {
            if (r < 0.45) {
                return "Réplique punchy ultra-courte de chat (1 à 6 mots : rire, choc, note ou répartie sèche).";
            }
            return "Réplique vive et directe (4 à 12 mots), sans double question « X ou Y ? ».";
        }
        if (r < 0.30) {
            return "Réplique très courte et naturelle (1 à 7 mots : vanne, réaction franche ou constat sec).";
        }
        if (r < 0.80) {
            return "Une phrase naturelle de chat (6 à 14 mots), affirmée, sans double question « X ou Y ? ».";
        }
        return "1 ou 2 phrases courtes qui expriment vraiment ton point de vue, sans finir par un choix « X ou Y ? ».";
    }

    private static String nomDernierPnjActif(Etat e) {
        if (dernierAuteurPnj == null || dernierAuteurPnj.equals(e.pnj.getUUID())) {
            return null;
        }
        for (NpcEntity autre : e.autresPnj) {
            if (autre.isAlive() && autre.getUUID().equals(dernierAuteurPnj)) {
                return autre.getName().getString();
            }
        }
        return null;
    }

    private static boolean estQuestionDeGroupe(String texte) {
        return Texte.parleAuGroupe(texte);
    }

    private static final Set<String> ACQUITTEMENTS_PURS = Set.of(
            "merci", "merci beaucoup", "ok", "okay", "ok ok", "d'accord", "daccord",
            "parfait", "cool", "nice", "super", "top", "nickel", "sympa",
            "haha", "hahaha", "mdr", "lol", "compris", "note", "noté"
    );

    private static boolean estAcquittementPur(String texte, Etat e, long maintenant) {
        if (texte == null || texte.isBlank() || texte.contains("?")) {
            return false;
        }
        if (e.dernierMessageEnvoye <= 0 || maintenant - e.dernierMessageEnvoye > 90_000L) {
            return false;
        }
        String propre = texte.trim().replaceAll("[.!?,;:…*\"«»]", "").replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
        return ACQUITTEMENTS_PURS.contains(propre);
    }

    private static boolean peutResterSilencieux(String texte, Etat e, long maintenant) {
        if (texte == null || texte.isBlank() || texte.length() > 45) {
            return false;
        }
        if (e.dernierMessageEnvoye <= 0 || maintenant - e.dernierMessageEnvoye > 60_000L) {
            return false;
        }
        String trim = texte.trim();
        String propre = trim.replaceAll("[.!?,;:…*\"«»]", "").replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
        if (propre.isEmpty()) {
            return true; // ponctuation seule : "?", "...", "!"
        }
        if (trim.contains("?")) {
            return false;
        }
        if (ACQUITTEMENTS_PURS.contains(propre)
                || propre.equals("oui") || propre.equals("ouais") || propre.equals("non")
                || propre.equals("bien") || propre.equals("bon")
                || propre.equals("tient") || propre.equals("tiens")
                || propre.equals("voila") || propre.equals("voilà")
                || propre.equals("je vois")) {
            return true;
        }
        String t = texte.toLowerCase(Locale.ROOT);
        return t.contains("arrive") || t.contains("attends") || t.contains("attend")
                || t.contains("bouge pas") || t.contains("deux sec") || t.contains("2 sec")
                || t.contains("un instant") || t.contains("minute") || t.contains("j'invoque")
                || t.contains("j'appelle")
                || trim.length() <= 22;
    }

    private static boolean estSilence(String texte) {
        if (texte == null) {
            return true;
        }
        String propre = texte.trim().replaceAll("[\\[\\]().!?,;:…*\"«»]", "").trim().toLowerCase(Locale.ROOT);
        return propre.isEmpty() || propre.equals("silence") || propre.equals("pass")
                || propre.equals("ne pas repondre") || propre.equals("ne pas répondre");
    }

    private static String choisirAmorce(String idA, String idB, String nomB, String nomJoueur) {
        double r = Math.random();
        if (r < 0.55) {
            return "[Chat en jeu] Tu joues à Minecraft avec " + nomJoueur + " (et " + nomB + " est aussi là). "
                    + "Parle directement à " + nomJoueur + " en gardant vraiment ta personnalité (commentaire net, idée ou humeur — sans finir par « X ou Y ? »).";
        }
        String ua = universDe(idA);
        String ub = universDe(idB);
        if (!ua.equals(ub)) {
            return "[Chat en jeu] Tu ne connais pas " + nomB + ", vous venez juste de jouer ensemble avec " + nomJoueur
                    + ". Fais une petite remarque curieuse, sèche ou polie à propos de la partie ou de " + nomB + " (comme avec quelqu'un que tu ne connais pas encore).";
        }
        String a = idA.toLowerCase(Locale.ROOT);
        String b = idB.toLowerCase(Locale.ROOT);
        if ((a.equals("arianne") && b.equals("femme")) || (a.equals("femme") && b.equals("arianne"))) {
            return "[Chat en jeu] Petite remarque amusée ou jalouse en passant sur " + nomB + " devant " + nomJoueur + ", sans hurler.";
        }
        if ((a.equals("gojo") && b.equals("sukuna")) || (a.equals("sukuna") && b.equals("gojo"))) {
            return "[Chat en jeu] Petite remarque naturelle et décontractée à " + nomB + " sur la partie — pas obligé de l'insulter.";
        }
        return "[Chat en jeu] Petite remarque naturelle à " + nomJoueur + " ou " + nomB + " pendant la partie.";
    }

    private static long delaiAleatoireMillis(double minSec, double maxSec) {
        double lo = Math.max(0.2, Math.min(minSec, maxSec));
        double hi = Math.max(lo, maxSec);
        return (long) ((lo + Math.random() * (hi - lo)) * 1000.0);
    }

    private static void ajouterSalon(LigneChat ligne) {
        SALON.add(ligne);
        while (SALON.size() > 30) {
            SALON.remove(0);
        }
    }

    private static Etat obtenirEtat(NpcEntity pnj) {
        Etat e = ETATS.computeIfAbsent(pnj.getUUID(), k -> new Etat());
        e.pnj = pnj;
        return e;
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

    private static String couperTexte(String s, int max) {
        if (s == null) {
            return "";
        }
        String propre = s.replace("\n", " ").trim();
        return propre.length() > max ? propre.substring(0, max) + "..." : propre;
    }

    static String cle(NpcEntity pnj) {
        return pnj.getPerso().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
    }

    static Path dossier(MinecraftServer serveur) {
        return serveur.getWorldPath(LevelResource.ROOT).resolve("npc-llama-memoire2");
    }

    /** Le fichier du personnage ; reprend au passage l'ancienne mémoire rangée par identifiant d'entité. */
    private static Path fichier(MinecraftServer serveur, NpcEntity pnj) {
        Path nouveau = dossier(serveur).resolve(cle(pnj) + ".json");
        Path ancien = dossier(serveur).resolve(pnj.getUUID() + ".json");
        if (!Files.exists(nouveau) && Files.exists(ancien)) {
            try {
                Files.move(ancien, nouveau);
            } catch (IOException ex) {
                NpcLlama.LOG.warn("Ancienne mémoire non reprise", ex);
            }
        }
        return nouveau;
    }

    static String echangesRecents(MinecraftServer serveur, String cle) {
        return lireFichier(dossier(serveur).resolve(cle + ".json")).stream()
                .map(m -> "assistant".equals(m.role()) ? "moi : " + m.content() : m.content())
                .collect(Collectors.joining("\n"));
    }

    private static List<Llama.Message> lireMemoire(MinecraftServer serveur, NpcEntity pnj) {
        return lireFichier(fichier(serveur, pnj));
    }

    private static List<Llama.Message> lireFichier(Path f) {
        try {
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

    /** Garde uniquement les messages les plus récents tenant dans un budget de caractères sûr pour le contexte llama.cpp. */
    private static List<Llama.Message> lireMemoireBornee(MinecraftServer serveur, NpcEntity pnj, int maxChars) {
        List<Llama.Message> brute = lireMemoire(serveur, pnj);
        List<Llama.Message> selection = new ArrayList<>();
        int total = 0;
        for (int i = brute.size() - 1; i >= 0; i--) {
            Llama.Message msg = brute.get(i);
            int taille = (msg.content() == null ? 0 : msg.content().length());
            if (total + taille > maxChars) {
                break;
            }
            selection.add(0, msg);
            total += taille;
        }
        // Assure qu'on commence toujours par un message "user" pour le template de chat
        while (!selection.isEmpty() && !"user".equals(selection.get(0).role())) {
            selection.remove(0);
        }
        return selection;
    }

    private static void tronquerMemoire(MinecraftServer serveur, NpcEntity pnj, int garderMessages) {
        List<Llama.Message> m = lireMemoire(serveur, pnj);
        while (m.size() > Math.max(0, garderMessages)) {
            m.remove(0);
        }
        while (!m.isEmpty() && !"user".equals(m.get(0).role())) {
            m.remove(0);
        }
        try {
            Path f = fichier(serveur, pnj);
            Files.createDirectories(f.getParent());
            Files.writeString(f, GSON.toJson(m));
        } catch (IOException ex) {
            NpcLlama.LOG.warn("Mémoire non tronquée", ex);
        }
    }

    private static void ajouterMemoire(MinecraftServer serveur, NpcEntity pnj, String question, String reponse) {
        List<Llama.Message> m = lireMemoire(serveur, pnj);
        m.add(new Llama.Message("user", question));
        m.add(new Llama.Message("assistant", reponse));
        int maxMessages = Math.min(Math.max(0, Reglages.config.echanges_en_memoire) * 2, 24);
        Texte.elaguer(m, maxMessages, MEMOIRE_MAX_CARACTERES);
        try {
            Path f = fichier(serveur, pnj);
            Files.createDirectories(f.getParent());
            Files.writeString(f, GSON.toJson(m));
        } catch (IOException ex) {
            NpcLlama.LOG.warn("Mémoire non sauvegardée", ex);
        }
    }

    private static List<String> dernieresRepliques(MinecraftServer serveur, NpcEntity pnj, int combien) {
        List<String> repliques = lireMemoire(serveur, pnj).stream()
                .filter(m -> "assistant".equals(m.role()) && m.content() != null)
                .map(Llama.Message::content)
                .toList();
        return List.copyOf(repliques.subList(Math.max(0, repliques.size() - combien), repliques.size()));
    }

    /** Le PNJ quitte la partie, mais garde ses souvenirs pour la prochaine fois. */
    public static void retirer(NpcEntity pnj) {
        UUID id = pnj.getUUID();
        Etat e = ETATS.remove(id);
        if (e != null) {
            e.generation++;
        }
        Conscience.notifierRetrait(id);
        SALON.removeIf(l -> id.equals(l.idEntite));
        SUITES.removeIf(x -> id.equals(x.pnj()));
        if (id.equals(dernierAuteurPnj)) {
            dernierAuteurPnj = null;
        }
        for (Etat autreEtat : ETATS.values()) {
            autreEtat.autresPnj.removeIf(n -> id.equals(n.getUUID()));
        }
    }

    public static void oublier(MinecraftServer serveur, NpcEntity pnj) {
        Path memoire = fichier(serveur, pnj);
        retirer(pnj);
        Conscience.oublier(pnj.getUUID());
        Carnet.oublier(serveur, cle(pnj));
        pnj.esprit.oublier();
        try {
            Files.deleteIfExists(Esprit.fichier(serveur, cle(pnj)));
        } catch (IOException ex) {
            NpcLlama.LOG.warn("Mémoire non effacée", ex);
        }
        try {
            Files.deleteIfExists(memoire);
        } catch (IOException ex) {
            NpcLlama.LOG.warn("Mémoire non effacée", ex);
        }
    }

    public static void vider() {
        ETATS.clear();
        SALON.clear();
        DERNIER_INTERLOCUTEUR.clear();
        HEURE_INTERLOCUTEUR.clear();
        messagesSansJoueur = 0;
        pauseGlobaleJusqua = 0;
        dernierAuteurPnj = null;
        dernierMessageJoueur = 0;
        dernierMessagePnj = 0;
        finSceneActive = 0;
        toursSceneRestants = 0;
        SUITES.clear();
        Conscience.vider();
        Carnet.vider();
        Vie.vider();
    }
}
