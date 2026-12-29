package npcllama;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Son unique cerveau : il répond au joueur, décide ce qu'elle fait et tient ses promesses.
 * Une seule mémoire, une seule décision : ce qu'elle dit et ce qu'elle fait sortent de la même réponse.
 */
final class Esprit extends Goal {
    /** Elle ne démolit ni ne vide ce que le joueur a construit. */
    private static final boolean RESPECTE_TES_CONSTRUCTIONS = true;
    private static final Set<String> INTERDITS = Set.of(
            "flint_and_steel", "fire_charge", "lava_bucket", "tnt", "end_crystal", "tnt_minecart");
    /** Emplacement de cache du serveur réservé à ce cerveau (le 0 sert au maintien en mémoire). */
    private static final int SLOT = 1;
    private static final Pattern NOMBRE = Pattern.compile("\\b([1-9][0-9]?)\\b");

    private record Souvenir(long quand, int poids, String texte) { }

    /** Une promesse : elle reste tant qu'elle n'est pas tenue, abandonnée ou impossible. */
    private static final class Tache {
        final String type;
        final UUID joueur;
        final long debut;
        int n;
        int echecs;
        int dernierCompte = -1;
        String cible = "";
        boolean lancee;
        boolean pourMoi;

        Tache(String type, int n, UUID joueur, long debut) {
            this.type = type;
            this.n = n;
            this.joueur = joueur;
            this.debut = debut;
        }
    }

    private final NpcEntity pnj;
    private static final int DIM_VECTEUR = 256;
    private static final Set<String> MOTS_VIDES = Set.of(
            "le", "la", "les", "de", "du", "des", "un", "une", "et", "est", "je", "tu", "il", "elle",
            "en", "pour", "que", "qui", "pas", "plus", "mon", "ton", "son", "ma", "ta", "sa", "mes",
            "tes", "ses", "avec", "dans", "sur", "au", "aux", "ce", "se", "ne", "me", "te", "ou", "oui",
            "non", "bien", "tres", "tout", "tous", "toi", "moi", "lui", "nous", "vous", "aussi", "cest");

    private static final class Objectif {
        String texte;
        boolean fait;
        final long creeLe;
        Objectif(String texte, boolean fait, long creeLe) {
            this.texte = texte;
            this.fait = fait;
            this.creeLe = creeLe;
        }
    }

    private final List<Souvenir> memoire = new ArrayList<>();
    private final List<Objectif> objectifs = new ArrayList<>();
    private final Map<String, float[]> cacheVecteurs = new LinkedHashMap<>();
    private final Deque<JsonObject> actions = new ArrayDeque<>();
    private final List<String> resultats = new ArrayList<>();
    /** Ses buts « à comprendre toute seule » : essais, carnet, questions. */
    final Apprentissage apprentissage;
    private final Set<BlockPos> posesParElle = new HashSet<>();
    private static final class Projet {
        String titre;
        final int totalEtapes;
        BlockPos ancre = BlockPos.ZERO;
        boolean lieuMarque;
        int blocsPoses;
        String derniereEtape = "";
        Projet(String titre, int totalEtapes) {
            this.titre = titre;
            this.totalEtapes = Math.max(1, totalEtapes);
        }
    }
    private Projet projet;
    private Tache tache;
    private String but = "";
    private String pensee = "";
    private boolean charge;
    private boolean enReflexion;
    private boolean aRepondre;
    private boolean suitDeLoin;
    private String evenement;
    private boolean evenementPresse;
    private String dernierMessage = "";
    private CompletableFuture<String> requete;
    private int secondes;
    private int generation;
    private int nouveaux;
    private long derniereParole;
    private long derniereLivraison;
    private final Deque<String> observations = new ArrayDeque<>();
    private BlockPos centreInspection;
    private int etapeInspection;
    private long dernierSneakApproche;
    private long dernierAllerJoueur;
    private boolean marqueurDemarrageLog;
    private long prochainePensee = System.currentTimeMillis() + 1_000L;
    private JsonObject ensuite;
    private long pauseJusqua;
    private long accompagneJusqua;
    private long libreDepuis;
    private long derniereOccupation = System.currentTimeMillis();
    private long dernierMessageRecu;
    private boolean arretRemarque;
    private boolean silenceRemarque;
    private long immobileDepuis;
    private Vec3 positionVue;
    private Vec3 lieuPause;

    private boolean nuit, pluie, joueurMal;

    private JsonObject action;
    private final Temoin temoin = new Temoin();
    private String humeur = "";
    private BlockPos origine = BlockPos.ZERO; // les coordonnées qu'elle donne partent d'ici
    private BlockPos cibleResolue;
    private BlockPos derniereCibleAller;
    private final Map<BlockPos, Long> blocsRates = new LinkedHashMap<>();
    private int temps;
    private int travail;

    Esprit(NpcEntity pnj) {
        this.apprentissage = new Apprentissage(this, pnj);
        this.pnj = pnj;
        setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    // ---------- Ce qui lui arrive ----------

    /** Appelé une fois par seconde. */
    void battement() {
        if (pnj.getServer() == null) return;
        charger();
        if (!marqueurDemarrageLog) {
            marqueurDemarrageLog = true;
            FluxVision.demarrer();
            NpcLlama.LOG.info("[camera-v6] Esprit actif (vision continue caméra OpenGL -> {}/, zéro raycast).", FluxVision.URL_BASE);
        }
        if (++secondes % 20 == 0) diagnostiquer();
        ServerPlayer j = trouverJoueurReferent();
        if (j == null || j.isSpectator()) return;

        long heure = pnj.level().getDayTime() % 24000;
        boolean n = heure > 13000 && heure < 23000;
        if (n != nuit) vivre(n ? "La nuit est tombée." : "Le jour se lève.", 3);
        nuit = n;
        boolean p = pnj.level().isRaining();
        if (p && !pluie) vivre("Il s'est mis à pleuvoir.", 2);
        pluie = p;
        boolean mal = j.getHealth() <= 8;
        if (mal && !joueurMal) evenement(j.getGameProfile().getName() + " est en train de mourir.", true);
        joueurMal = mal;

        tenir();

        observer(j);
        long maintenant = System.currentTimeMillis();
        if (accompagneJusqua > 0 && maintenant >= accompagneJusqua) {
            accompagneJusqua = 0;
            pnj.suivre(null, false);
        }
        // Il s'en va pendant qu'elle se repose : ça mérite qu'elle y repense
        if (enPause() && lieuPause != null && j.position().distanceToSqr(lieuPause) > 12 * 12) {
            pauseJusqua = 0;
            vivre(j.getGameProfile().getName() + " s'est éloigné.", 2);
        }
        // Accompagner quelqu'un qui ne bouge plus n'a pas de sens
        if (accompagneJusqua > 0 && immobileSecondes() >= 8) {
            accompagneJusqua = 0;
            pnj.suivre(null, false);
        }
        if (tache != null || pnj.corpsOccupe()) derniereOccupation = maintenant;
        apprentissage.battement(j);
        if (enReflexion) return;
        String vu = temoin.nouveaute(j);
        if (vu != null) {
            pauseJusqua = 0;
            evenement(vu, tache == null && !pnj.corpsOccupe());
        }
        if (aRepondre || (evenement != null && evenementPresse)) {
            penser(j);
            return;
        }
        if (occupee()) {
            libreDepuis = 0;
            return;
        }
        if (libreDepuis == 0) libreDepuis = maintenant;
        if (ensuite != null) { // ce qu'elle avait dit faire après
            JsonObject suite = ensuite;
            ensuite = null;
            faireActivite(j, suite);
            return;
        }
        if (maintenant >= prochainePensee && maintenant - libreDepuis >= 1_500L) penser(j);
    }

    /** Les changements qu'une personne remarque. Elle y réfléchit ; rien ne dit ce qu'elle doit en faire. */
    private void remarquer(ServerPlayer j, long maintenant) {
        if (tache != null || aUnGeste() || pnj.corpsOccupe() || pnj.distanceToSqr(j) > 20 * 20) return;
        String constat = null;
        if (!arretRemarque && immobileSecondes() >= 8 && maintenant - dernierMessageRecu > 8_000L) {
            arretRemarque = true;
            constat = j.getGameProfile().getName() + " vient de s'arrêter net. Il écrit ? Il regarde quelque chose ? Il est parti ?";
        } else if (!silenceRemarque && derniereParole > dernierMessageRecu && maintenant - derniereParole >= 14_000L
                && immobileSecondes() >= 8) {
            silenceRemarque = true;
            constat = "Tu lui as parlé il y a " + (maintenant - derniereParole) / 1000 + " s : aucune réponse, et il ne bouge pas.";
        }
        if (constat == null) return;
        pauseJusqua = 0;
        evenement = constat;
        evenementPresse = false;
        prochainePensee = maintenant;
        libreDepuis = maintenant - 1_500L;
    }

    private long immobileSecondes() {
        return positionVue == null ? 0 : (System.currentTimeMillis() - immobileDepuis) / 1000;
    }

    /** Ce qu'une joueuse sait de sa propre partie : de quoi avoir des envies qui ne tournent pas autour de lui. */
    private String maPartie() {
        int bois = pnj.compter(materiau("bois"));
        int pierre = pnj.compter(materiau("pierre"));
        long inactive = (System.currentTimeMillis() - derniereOccupation) / 1000;
        long heure = pnj.level().getDayTime() % 24000;
        return "bois " + bois + ", pierre " + pierre + ", sac : " + pnj.inventaire()
                + (bois == 0 ? " (sans bois, pas d'outils ni d'abri)" : "")
                + (heure > 11000 && heure < 23000 ? " ; la nuit arrive ou est là" : "")
                + " ; rien fait d'utile depuis " + inactive + " s";
    }

    private boolean occupee() {
        return tache != null || apprentissage.actif() || aUnGeste() || pnj.corpsOccupe() || pnj.accompagne() || pnj.faitGeste() || enPause();
    }

    boolean enPause() { return System.currentTimeMillis() < pauseJusqua; }

    /** Rien ne prend son corps : elle peut regarder autour d'elle. */
    boolean auRepos() { return !apprentissage.actif() && (enPause() || (tache == null && !aUnGeste())); }

    boolean enConversation() {
        return aRepondre || System.currentTimeMillis() - Math.max(derniereParole, dernierMessageRecu) < 5_000L;
    }

    ServerPlayer joueurProche() {
        ServerPlayer j = trouverJoueurReferent();
        return j == null || pnj.distanceToSqr(j) > 14 * 14 || !pnj.hasLineOfSight(j) ? null : j;
    }

    /** Ce qu'un joueur remarquerait chez l'autre ; c'est son esprit qui en tire quelque chose. */
    private void observer(ServerPlayer j) {
        if (positionVue == null || j.position().distanceToSqr(positionVue) > 2.0) {
            positionVue = j.position();
            immobileDepuis = System.currentTimeMillis();
            arretRemarque = false;
            silenceRemarque = false;
        }
    }

    private String etatJoueur(ServerPlayer j) {
        long s = (System.currentTimeMillis() - immobileDepuis) / 1000;
        if (j.swinging) return "il casse ou frappe quelque chose";
        return "rien de spécial à signaler sur sa façon de bouger";
    }

    /** Écrit dans latest.log ce qui l'occupe : sert à trouver pourquoi elle se fige. */
    private void diagnostiquer() {
        NpcLlama.LOG.info("[etat] disponible={} reflechit={} gestes={} tache={} buts={} en {} | [camera] cap={}° flux={}",
                pnj.disponible(), enReflexion, actions.size() + (action == null ? 0 : 1),
                tache == null ? "aucune" : tache.type, pnj.butsActifs(), pnj.blockPosition().toShortString(),
                Math.round(Mth.wrapDegrees(pnj.getYHeadRot())), FluxVision.resumeCourt());
    }

    void vivre(String texte, int poids) {
        charger();
        memoire.add(new Souvenir(System.currentTimeMillis(), poids, texte.replace('\t', ' ').replace('\n', ' ')));
        if (memoire.size() > 2000) { // mémoire longue durée : garde d'abord les souvenirs importants et objectifs
            memoire.subList(0, 600).stream().min(Comparator.comparingInt(Souvenir::poids)).ifPresent(memoire::remove);
        }
        nouveaux++;
        sauver();
    }

    /** Le joueur lui parle : elle répond tout de suite, sans lâcher ce qu'elle est en train de faire. */
    void entendu(ServerPlayer j, String texte) {
        vivre(j.getGameProfile().getName() + " t'a dit : « " + texte + " »", 6);
        dernierMessage = texte;
        aRepondre = true;
        apprentissage.entendu(j, texte);
        dernierMessageRecu = System.currentTimeMillis();
        silenceRemarque = false;
        // Ouïe : si le joueur lui parle depuis hors de son champ de vision, elle tourne la tête vers lui.
        pnj.getLookControl().setLookAt(j.getEyePosition());
        if (Texte.stop(texte)) {
            apprentissage.arreter();
            actions.clear();
            action = null;
            projet = null;
            ensuite = null;
            pauseJusqua = 0;
            if (tache != null) {
                vivre("Tu as arrêté « " + decrire(tache) + " » parce qu'il te l'a demandé.", 6);
                tache = null;
                sauver();
            }
        }
        annulerReflexion(); // la réflexion en cours ne connaît pas encore ce message
        penser(j);
    }

    /** Elle vient d'apparaître dans la partie. */
    void arrivee(ServerPlayer j) {
        pnj.marquerAccueilTermine();
        evenement("Tu viens d'arriver dans la partie de " + j.getGameProfile().getName()
                + ".", true);
    }

    /** Quelque chose vient de se passer dans le jeu. */
    void evenement(String texte, boolean presse) {
        vivre(texte, 5);
        if (tache != null && !presse) return; // elle reste concentrée sur sa promesse
        evenement = texte;
        evenementPresse = presse;
    }

    private void annulerReflexion() {
        generation++;
        enReflexion = false;
        if (requete != null) requete.cancel(true); // libère le modèle
    }

    // ---------- Penser ----------

    /** Partie fixe, placée en premier : le serveur la garde en cache au lieu de la relire à chaque fois. */
    private static final String CONSIGNES = """
            Tu es une joueuse de Minecraft, sur le même serveur que lui. Tu as ta propre partie et tes envies.
            Tu n'es ni une assistante ni un animal de compagnie. Ton caractère change ta façon de parler, pas ton autonomie.
            Comme une vraie joueuse :
            - ta partie compte : bois, pierre, outils, explorer, un projet. C'est ça que tu fais quand il n'y a rien avec lui ;
            - qu'il bouge ou non ne change rien à ta partie : tu ne l'attends pas et tu ne le relances pas ;
            - rester planté à regarder quelqu'un, personne ne fait ça ; une pause dure quelques secondes ;
            - quand il te demande quelque chose, tu choisis : tout de suite, après ce que tu fais (quand = "apres"), ou non ;
            - un problème de terrain ou d'outil, tu le règles toi-même ; tu ne supplies personne ;
            - tu finis ce que tu commences ;
            - tu parles de choses concrètes : ce qu'il vient de faire, ce que tu fais, ce que tu vois, ce que tu veux ;
              tu ne commentes pas sa façon de bouger ni son apparence pour remplir un silence ;
              souvent, le mieux est de ne rien dire ("dire" : "").
            Parle comme dans un chat de jeu : français simple (québécois compris), 0 à 2 phrases courtes,
            sans liste, sans emoji, sans astérisques. N'affirme jamais avoir vu ou fait une chose absente de MAINTENANT ou de tes souvenirs.

            Réponds en JSON :
            "activite" : continuer (ne rien changer), venir (aller le voir une fois), rester, accompagner (marcher avec lui un moment),
              explorer, objectif (toute autre chose à réussir toi-même, écrite dans "cible" ; si tu en poursuis déjà un, réponds continuer),
              bois, pierre, terre, fleurs (en ramasser "n"), nourriture (lui en trouver), attaquer, donner, montrer, stop,
              tourner_autour (marcher en rond autour de lui), endroit (comparer le terrain et aller voir le meilleur coin).
            "pour" : "moi" (tu gardes ce que tu ramasses) ou "lui" (tu le lui apportes, s'il l'a demandé ou si tu veux l'offrir).
            "quand" : "maintenant" ou "apres" (après ce que tu es en train de faire).
            "signe" : aucun, saluer ou accroupir, en même temps que le reste.
            "dire" : ta phrase, cohérente avec l'activité choisie, ou "". Réponds s'il vient de te parler.
            "pensee" : pourquoi, en 15 mots maximum.
            "humeur" : comment tu te sens et ce que TOI tu as envie de faire, 10 mots maximum. Ça change selon ce qui arrive.
            "duree" : secondes, pour rester ou accompagner. "n" : quantité. "cible" : créature, objet ou lieu.
            "projet" : nom court d'un projet à toi, si tu en as un.
            "gestes" : 0 à 4 actions (positions x,y,z par rapport à toi). seulement avec "continuer" :
              aller (vers = nom de bloc, ou x,y,z), casser, poser (objet,x,y,z), utiliser, fabriquer (objet,n), cuire,
              deposer, prendre, ecrire (texte,x,y,z), geste (nom = saluer, rire, sauter, accroupir, regarder_autour,
              marquer_lieu, ajouter_objectif, terminer_objectif), retenir (texte).
            """;

    private static final List<String> ACTIVITES = List.of("continuer", "venir", "rester", "accompagner", "explorer",
            "bois", "pierre", "terre", "fleurs", "nourriture", "attaquer", "donner", "montrer", "stop",
            "tourner_autour", "endroit", "objectif");
    /** Quand elle n'a rien en cours : ni « venir », ni « rester », ni « continuer » à ne rien faire. */
    private static final List<String> SA_PARTIE = List.of("objectif", "explorer", "bois", "pierre", "terre",
            "fleurs", "nourriture", "attaquer", "endroit");

    static JsonObject type(String nom) {
        JsonObject o = new JsonObject();
        o.addProperty("type", nom);
        return o;
    }

    static JsonObject choix(List<String> valeurs) {
        JsonObject o = type("string");
        JsonArray a = new JsonArray();
        valeurs.forEach(a::add);
        o.add("enum", a);
        return o;
    }

    static JsonObject objet(JsonObject proprietes, String... requis) {
        JsonObject o = type("object");
        o.add("properties", proprietes);
        JsonArray r = new JsonArray();
        for (String s : requis) r.add(s);
        o.add("required", r);
        o.addProperty("additionalProperties", false);
        return o;
    }

    /** Le serveur force la réponse à suivre cette forme : plus de JSON illisible. */
    private static JsonObject schema(boolean libre) {
        JsonObject g = new JsonObject();
        g.add("a", choix(List.of("aller", "casser", "poser", "utiliser", "fabriquer", "cuire", "deposer",
                "prendre", "ecrire", "geste", "attendre", "retenir")));
        for (String c : List.of("vers", "objet", "nom", "texte")) g.add(c, type("string"));
        for (String c : List.of("x", "y", "z", "n", "s")) g.add(c, type("integer"));
        JsonObject gestes = type("array");
        gestes.add("items", objet(g, "a"));
        gestes.addProperty("maxItems", 4);

        JsonObject props = new JsonObject();
        // L'ordre compte : le modèle écrit dans cet ordre, et elle agit dès que "dire" est fini.
        props.add("activite", choix(libre ? SA_PARTIE : ACTIVITES));
        props.add("quand", choix(List.of("maintenant", "apres")));
        props.add("pour", choix(List.of("moi", "lui")));
        props.add("signe", choix(List.of("aucun", "saluer", "accroupir")));
        props.add("dire", type("string"));
        props.add("pensee", type("string"));
        props.add("humeur", type("string"));
        props.add("duree", type("integer"));
        props.add("n", type("integer"));
        props.add("cible", type("string"));
        props.add("projet", type("string"));
        props.add("gestes", gestes);
        return objet(props, "activite", "quand", "pour", "signe", "dire", "pensee", "humeur");
    }

    private void penser(ServerPlayer j) {
        if (enReflexion) return;
        charger();
        boolean repond = aRepondre;
        boolean presse = evenementPresse;
        String nom = j.getGameProfile().getName();
        String raison = repond ? nom + " vient de te parler (dernière ligne de ton journal)."
                : evenement != null ? "Il vient de se passer : " + evenement
                : "Tu n'as rien en cours. Choisis quelque chose à faire dans ta partie, et fais-le.";
        evenement = null;
        evenementPresse = false;

        Reglages.Perso perso = Reglages.persos.get(pnj.getPerso());
        String systeme = "Tu es " + pnj.getName().getString() + ". " + (perso == null ? "" : perso.description)
                + "\n" + CONSIGNES;
        String demande = rappeler(dernierMessage + " " + (projet == null ? "" : projet.titre))
                + "\n=== MAINTENANT ===\n" + percevoir(j)
                + "\nCe qu'il fait : " + etatJoueur(j)
                + "\nSa dernière parole : " + (dernierMessageRecu == 0 ? "aucune depuis que tu es là"
                        : "il y a " + (System.currentTimeMillis() - dernierMessageRecu) / 1000 + " s")
                + "\nDepuis ta dernière réflexion, " + nom + " : " + temoin.resume(j)
                + "\nTON HUMEUR ET TON ENVIE : " + (humeur.isEmpty() ? "à toi de voir" : humeur)
                + "\nTES DERNIÈRES PHRASES (ne refais pas le même genre de remarque) : " + String.join(" | ", dernieresPhrases())
                + "\nTA PARTIE : " + maPartie()
                + "\nCE QUE TU FAIS : " + activiteEnCours()
                + (ensuite == null ? "" : "\nPRÉVU APRÈS : " + chaine(ensuite, "activite"))
                + "\nPROJET EN COURS : " + resumeProjet()
                + "\nDERNIERS GESTES : " + (resultats.isEmpty() ? "aucun" : String.join(" ; ", resultats.subList(Math.max(0, resultats.size() - 4), resultats.size())))
                + "\n" + raison;

        boolean libre = !repond && !occupee();
        enReflexion = true;
        int jeton = ++generation;
        MinecraftServer serveur = j.server;
        if (repond) j.displayClientMessage(Component.literal(Texte.tapent(List.of(pnj.getName().getString()))), true);
        var annonce = new java.util.concurrent.atomic.AtomicBoolean();
        boolean[] agi = {false};
        String[] dit = {null}; // non nul : parole et signe déjà faits
        requete = Llama.penserEnDirect(Reglages.config, List.of(new Llama.Message("system", systeme),
                new Llama.Message("user", demande)), 320, SLOT, schema(libre), texte -> {
            if (annonce.get()) return;
            var m = DIRE_FINI.matcher(texte);
            if (!m.find() || !annonce.compareAndSet(false, true)) return;
            String debut = texte.substring(0, m.end()) + "}";
            serveur.execute(() -> {
                if (jeton != generation || !pnj.isAlive()) return;
                try {
                    JsonObject o = json(debut);
                    if (repond) aRepondre = false;
                    dit[0] = annoncer(serveur, j, o, repond, presse);
                    if (chaine(o, "quand").equals("maintenant") && SANS_DETAILS.contains(chaine(o, "activite"))) {
                        agir(j, o, dit[0]);
                        agi[0] = true;
                    }
                } catch (RuntimeException e) {
                    NpcLlama.LOG.warn("[decision] début illisible : {}", e.getMessage());
                }
            });
        });
        requete.whenComplete((reponse, erreur) -> serveur.execute(() -> {
            if (jeton != generation || !pnj.isAlive()) return;
            enReflexion = false;
            prochainePensee = System.currentTimeMillis() + 3_000L;
            try {
                if (erreur != null) throw new IllegalStateException(erreur.getMessage());
                JsonObject o = json(reponse);
                Conscience.marquerModelePret(true);
                NpcLlama.LOG.info("[decision] {} ({}) : {}", chaine(o, "activite"), chaine(o, "quand"), chaine(o, "pensee"));
                if (repond) aRepondre = false;
                pensee = chaine(o, "pensee");
                if (!chaine(o, "humeur").isBlank()) humeur = chaine(o, "humeur");
                temoin.valider(j.getUUID());
                if (dit[0] == null) dit[0] = annoncer(serveur, j, o, repond, presse);
                noterProjet(o);
                if (!agi[0]) agir(j, o, dit[0]);
                sauver();
            } catch (RuntimeException e) {
                prochainePensee = System.currentTimeMillis() + 8_000L;
                NpcLlama.LOG.warn("[decision] échec : {}", e.getMessage());
            }
            if (nouveaux >= 25) reflechir(serveur);
        }));
    }

    private static final java.util.regex.Pattern DIRE_FINI =
            java.util.regex.Pattern.compile("\"dire\"\\s*:\\s*\"(?:[^\"\\\\]|\\\\.)*+\"");

    /** Activités qui peuvent commencer sans attendre la quantité ni la cible. */
    private static final List<String> SANS_DETAILS = List.of("venir", "rester", "accompagner", "explorer", "bois",
            "pierre", "terre", "fleurs", "nourriture", "stop", "tourner_autour", "endroit");

    private String activiteEnCours() {
        if (apprentissage.actif()) return apprentissage.resume();
        if (tache != null) return decrire(tache);
        if (pnj.rejointDeja()) return "tu vas le voir";
        if (pnj.accompagne()) return "tu marches avec lui";
        if (pnj.estEnExploration()) return "tu explores";
        if (pnj.tourner != null && pnj.tourner.actif()) return "tu lui tournes autour";
        if (pnj.prospecter != null && pnj.prospecter.actif()) return "tu cherches un bel endroit";
        if (enPause()) return "tu te reposes (" + pensee + ")";
        if (aUnGeste()) return pensee;
        return "rien pour l'instant";
    }

    /** Interprète une direction cardinale (« sud_est », « nord », « west ») en un point marchable à ~20 blocs. */
    private static BlockPos cibleDirectionCardinale(ServerLevel monde, BlockPos depart, String vers) {
        if (vers == null || vers.isBlank()) return null;
        String v = vers.toLowerCase(Locale.ROOT).trim()
                .replace('-', '_').replace(' ', '_');
        int dx = 0, dz = 0;
        switch (v) {
            case "nord", "north", "n" -> { dz = -1; }
            case "sud", "south", "s" -> { dz = 1; }
            case "est", "east", "e" -> { dx = 1; }
            case "ouest", "west", "o", "w" -> { dx = -1; }
            case "nord_est", "nordest", "north_east", "northeast", "ne" -> { dx = 1; dz = -1; }
            case "nord_ouest", "nordouest", "north_west", "northwest", "no", "nw" -> { dx = -1; dz = -1; }
            case "sud_est", "sudest", "south_east", "southeast", "se" -> { dx = 1; dz = 1; }
            case "sud_ouest", "sudouest", "south_west", "southwest", "so", "sw" -> { dx = -1; dz = 1; }
            default -> { return null; }
        }
        int tx = depart.getX() + dx * 20;
        int tz = depart.getZ() + dz * 20;
        int ty = monde.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, tz);
        return new BlockPos(tx, Math.max(monde.getMinBuildHeight() + 1, ty), tz);
    }

    /** Ce qu'elle dit et le signe qu'elle fait. Renvoie la phrase réellement dite. */
    private String annoncer(MinecraftServer serveur, ServerPlayer j, JsonObject o, boolean repond, boolean presse) {
        signes(o);
        String dire = Llama.nettoyer(chaine(o, "dire"), pnj.getName().getString());
        if (dire.equalsIgnoreCase("SILENCE")) dire = "";
        long maintenant = System.currentTimeMillis();
        if (!dire.isEmpty() && !repond && (hallucineNourriture(dire, j, maintenant)
                || (!presse && (derniereParole > dernierMessageRecu || maintenant - derniereParole < 12_000L))
                || Texte.estRepetition(dire, dernieresPhrases()) || repetitionMotsCles(dire))) {
            dire = "";
        }
        if (!dire.isEmpty()) {
            Cerveau.direDirect(serveur, pnj, j, dire);
            derniereParole = maintenant;
            vivre("Tu as dit : « " + dire + " »", 3);
        }
        return dire;
    }

    private void noterProjet(JsonObject o) {
        String nomProjet = chaine(o, "projet").trim();
        if (!nomProjet.isEmpty()) {
            if (nomProjet.equalsIgnoreCase("termine") || nomProjet.equalsIgnoreCase("aucun")) projet = null;
            else if (projet == null) {
                projet = new Projet(nomProjet, 4);
                projet.ancre = pnj.blockPosition();
            } else projet.titre = nomProjet;
        }

    }

    /** Ce que son corps fait de cette décision. */
    private void agir(ServerPlayer j, JsonObject o, String dire) {
        String activite = chaine(o, "activite").toLowerCase(Locale.ROOT);
        boolean apres = chaine(o, "quand").equals("apres");
        // Elle a annoncé qu'elle venait : sa parole est tenue, quand elle sera libre
        if (!activite.equals("venir") && Intentions.promesseDeVenir(dire)) {
            JsonObject venir = new JsonObject();
            venir.addProperty("activite", "venir");
            ensuite = venir;
        }
        if (activite.isEmpty() || activite.equals("continuer")) {
            if (tache == null && !apprentissage.actif() && o.has("gestes") && o.get("gestes").isJsonArray() && !o.getAsJsonArray("gestes").isEmpty()) {
                actions.clear();
                action = null;
                pauseJusqua = 0;
                resultats.clear();
                origine = pnj.blockPosition();
                for (JsonElement e : o.getAsJsonArray("gestes")) {
                    if (actions.size() < 4 && e.isJsonObject()) ajouterGeste(j, e.getAsJsonObject());
                }
            }
            if (!occupee() && ensuite == null) pause(j, 6); // elle souffle un instant puis repense
        } else if (apres && occupee() && !enPause()) {
            ensuite = o;
        } else {
            faireActivite(j, o);
        }
        sauver();
    }

    /** Le signe qu'elle a choisi, fait en même temps que le reste. */
    private void signes(JsonObject o) {
        String signe = chaine(o, "signe");
        if (signe.equals("saluer") || signe.equals("accroupir")) pnj.faire(NpcEntity.Geste.SALUER);
    }

    private void faireActivite(ServerPlayer j, JsonObject o) {
        String quoi = chaine(o, "activite").toLowerCase(Locale.ROOT);
        String cible = chaine(o, "cible");
        int n = entier(o, "n", 0);
        // De sa propre initiative, elle ne lâche pas ce qu'elle essaie de comprendre.
        if (apprentissage.actif() && System.currentTimeMillis() - dernierMessageRecu >= 30_000L) return;
        if (apprentissage.actif() && List.of("rester", "accompagner", "venir", "explorer", "tourner_autour", "endroit").contains(quoi)) {
            apprentissage.arreter();
        }
        pauseJusqua = 0;
        if (!apprentissage.actif()) {
            actions.clear();
            action = null;
        }
        if (pnj.accompagne()) {
            accompagneJusqua = 0;
            pnj.suivre(null, false);
        }
        switch (quoi) {
            case "rester" -> {
                if (tache != null) tache = null;
                pnj.abandonner();
                pause(j, Math.max(5, Math.min(30, entier(o, "duree", 12))));
            }
            case "accompagner" -> {
                pnj.abandonner();
                long ms = 1000L * Math.max(20, Math.min(180, entier(o, "duree", 60)));
                accompagneJusqua = System.currentTimeMillis() + ms;
                pnj.suivrePendant(j.getUUID(), ms + 2_000L);
            }
            case "venir" -> {
                if (tache != null) tache.lancee = false;
                if (pnj.distanceToSqr(j) > 4 * 4) pnj.rejoindre(j);
                else pause(j, 10);
            }
            case "explorer" -> {
                if (tache != null) tache = null;
                pnj.explorerPourTache(j);
            }
            case "tourner_autour" -> {
                if (tache != null) tache.lancee = false;
                pnj.abandonner();
                pnj.tourner.commencer(j, Math.max(4, Math.min(20, entier(o, "duree", 8))));
            }
            case "endroit" -> {
                tache = null;
                pnj.abandonner();
                pnj.prospecter.commencer();
            }
            default -> {
                commencer(j, quoi, n, cible, true);
                if (tache != null && tache.type.equals(quoi) && ramasse(quoi) && !chaine(o, "pour").equals("lui") && !tache.pourMoi) {
                    tache.pourMoi = true; // pour sa partie à elle : n de PLUS que ce qu'elle a déjà
                    tache.n += pnj.compter(materiau(quoi));
                    sauver();
                }
            }
        }
    }

    private void pause(ServerPlayer j, int secondes) {
        pauseJusqua = System.currentTimeMillis() + secondes * 1000L;
        lieuPause = j.position();
    }

    private static int entier(JsonObject o, String cle, int defaut) {
        try {
            return o.has(cle) ? o.get(cle).getAsInt() : defaut;
        } catch (RuntimeException e) {
            return defaut;
        }
    }

    boolean aUneTache() { return tache != null || apprentissage.actif(); }

    /** Seuls les gestes qui demandent le corps l'interrompent ; penser ou noter se fait en marchant. */
    private void ajouterGeste(ServerPlayer j, JsonObject g) {
        String type = chaine(g, "a");
        String nom = chaine(g, "nom");
        if (type.equals("attendre")) return; // plus d'ordre « reste plantée là »
        if (type.equals("dire")) {
            Cerveau.direDirect(pnj.getServer(), pnj, j, chaine(g, "texte"));
            vivre("Tu as dit : « " + chaine(g, "texte") + " »", 3);
            return;
        }
        if (type.equals("retenir")) {
            vivre(chaine(g, "texte"), 8);
            return;
        }
        if (type.equals("geste")) {
            if (nom.equals("attendre") || nom.equals("repos")) return;
            if ((nom.isBlank() || nom.startsWith("regarder")) && !pnj.getNavigation().isDone()) return;
            if (nom.equals("ajouter_objectif") || nom.equals("terminer_objectif") || nom.equals("marquer_lieu")) {
                int avant = temps;
                temps = 1;
                String fini = executer(g);
                temps = avant;
                if (fini != null) resultats.add(nom + " : " + fini);
                return;
            }
        }
        actions.add(g);
    }

    private boolean jouerGesteExpressif(ServerPlayer j, String nom) {
        if (nom == null || nom.isBlank()) return false;
        if (nom.toLowerCase(Locale.ROOT).startsWith("regarder") && !pnj.getNavigation().isDone()) return false;
        return switch (nom.toLowerCase(Locale.ROOT)) {
            case "saluer" -> { pnj.lancerGeste(NpcEntity.Geste.SALUER, j, 22); yield true; }
            case "sauter", "sautiller" -> { pnj.lancerGeste(NpcEntity.Geste.SAUTILLER, j, 34); yield true; }
            case "accroupir", "sneak", "sneak_approche" -> { pnj.lancerGeste(NpcEntity.Geste.SNEAK_APPROCHE, j, 40); yield true; }
            case "regarder", "regarder_autour" -> { pnj.lancerGeste(NpcEntity.Geste.REGARDER_AUTOUR, j, 40); yield true; }
            case "rire" -> { pnj.faire(NpcEntity.Geste.RIRE); yield true; }
            default -> false;
        };
    }

    // ---------- Tenir parole ----------

    private boolean commencer(ServerPlayer j, String quoi, int n, String cible, boolean repond) {
        if (!repond && quoi.equals("nourriture") && j.getFoodData().getFoodLevel() >= 16) {
            NpcLlama.LOG.info("[filtre] tache=nourriture ignorée (faim={}/20, joueur repu).", j.getFoodData().getFoodLevel());
            return false;
        }
        if (!repond && quoi.equals("suivre")) {
            NpcLlama.LOG.info("[suivi] suivre ignoré sans demande explicite : « {} »", dernierMessage);
            return false;
        }
        if (!repond && quoi.equals("donner") && pnj.inventaire().equals("rien")) {
            NpcLlama.LOG.info("[filtre] tache=donner ignorée (sac et cadeaux vides).");
            return false;
        }
        if (List.of("objectif", "bois", "pierre", "terre", "fleurs", "nourriture").contains(quoi)) {
            int combien = Math.max(1, n);
            String but = switch (quoi) {
                case "bois" -> "avoir " + combien + " bûches de bois";
                case "pierre" -> "avoir " + combien + " blocs de pierre";
                case "terre" -> "avoir " + combien + " blocs de terre";
                case "fleurs" -> "avoir " + combien + " fleurs";
                case "nourriture" -> "trouver à manger";
                default -> cible.isBlank() ? "faire ce qu'on t'a demandé" : cible;
            };
            if (System.currentTimeMillis() - dernierMessageRecu < 30_000L) but = j.getGameProfile().getName() + " t'a dit : « " + dernierMessage + " ». Tu veux : " + but;
            tache = null;
            apprentissage.commencer(j, quoi.equals("objectif") ? cible : quoi, but);
            return true;
        }
        apprentissage.arreter();
        boolean longue = List.of("bois", "pierre", "terre", "fleurs", "nourriture", "attaquer").contains(quoi);
        if (tache != null && tache.type.equals(quoi) && longue) { // même promesse : on garde l'avancement
            if (n > 0 && repond) tache.n = Math.min(64, n);
            return true;
        }
        // De sa propre initiative, elle ne casse pas une promesse en cours.
        if (tache != null && !repond) return true;
        // Venir ou donner quelque chose n'est qu'une pause : la promesse reprend ensuite.
        if (tache != null && (quoi.equals("venir") || quoi.equals("donner"))) {
            tache.lancee = false;
            if (quoi.equals("venir")) pnj.rejoindre(j);
            else pnj.rendre(j, "donne-moi " + (cible.isBlank() ? "tout" : cible));
            return true;
        }
        if (tache != null) {
            vivre("Tu as laissé tomber « " + decrire(tache) + " » pour autre chose.", 5);
            tache = null;
        }
        actions.clear();
        action = null;
        cibleResolue = null;
        switch (quoi) {
            case "bois", "pierre", "terre", "fleurs", "nourriture", "attaquer" -> {
                if (n <= 0) {
                    Matcher m = NOMBRE.matcher(repond ? dernierMessage : "");
                    n = m.find() ? Integer.parseInt(m.group(1)) : 8;
                }
                tache = new Tache(quoi, Math.min(64, n), j.getUUID(), System.currentTimeMillis());
                tache.cible = cible;
                pnj.abandonner();
                vivre("Tu as décidé de " + decrire(tache) + ".", 7);
            }
            case "suivre" -> {
                if (repond && demandeExpliciteSuivre(dernierMessage)) {
                    pnj.abandonner();
                    pnj.suivre(j.getUUID(), false);
                } else {
                    NpcLlama.LOG.info("[suivi] suivre ignoré sans demande explicite : « {} »", dernierMessage);
                    return false;
                }
            }
            case "venir" -> pnj.rejoindre(j);
            case "rester" -> pnj.rester();
            case "explorer" -> pnj.explorerPourTache(j);
            case "montrer" -> pnj.montrerLieu(j, cible);
            case "donner" -> {
                pnj.rendre(j, "donne-moi " + (cible.isBlank() ? "tout" : cible));
                derniereLivraison = System.currentTimeMillis();
            }
            case "stop" -> pnj.abandonner();
            default -> { return false; }
        }
        return true;
    }

    private boolean hallucineNourriture(String dire, ServerPlayer j, long maintenant) {
        String m = dire.toLowerCase(Locale.ROOT);
        boolean parleDeManger = m.contains("quand tu manges") || m.contains("te voir manger")
                || m.contains("tu as l'air tellement content") || m.contains("j'adore te voir comme")
                || m.contains("parfait quand tu manges");
        if (parleDeManger && !j.isUsingItem() && maintenant - derniereLivraison > 20_000L) return true;
        boolean pretendDonner = m.contains("tiens, j'ai chass") || m.contains("j'ai chassé ça pour toi");
        if (pretendDonner && maintenant - derniereLivraison > 15_000L && pnj.inventaire().equals("rien")) return true;
        return false;
    }

    private boolean repetitionMotsCles(String dire) {
        String[] mots = dire.toLowerCase(Locale.ROOT).replaceAll("[^a-zà-ÿ0-9 ]", " ").split("\\s+");
        Set<String> c = new HashSet<>();
        for (String w : mots) if (w.length() >= 5) c.add(w);
        if (c.size() < 3) return false;
        for (String ancienne : dernieresPhrases()) {
            int communs = 0;
            String a = ancienne.toLowerCase(Locale.ROOT);
            for (String w : c) if (a.contains(w)) communs++;
            if (communs * 2 >= c.size()) return true;
        }
        return false;
    }

    private static boolean demandeExpliciteSuivre(String message) {
        String m = message == null ? "" : message.toLowerCase(Locale.ROOT);
        return m.contains("suis-moi") || m.contains("suis moi")
                || m.contains("viens derrière") || m.contains("viens derriere")
                || m.contains("viens avec moi") || m.contains("accompagne-moi")
                || m.contains("marche avec moi");
    }

    private static Predicate<ItemStack> materiau(String type) {
        return switch (type) {
            case "bois" -> s -> s.is(ItemTags.LOGS);
            case "fleurs" -> s -> s.getItem() instanceof BlockItem bi && bi.getBlock().defaultBlockState().is(BlockTags.FLOWERS);
            case "pierre" -> s -> s.is(Items.COBBLESTONE) || s.is(Items.COBBLED_DEEPSLATE) || s.is(Items.STONE);
            default -> s -> s.is(Items.DIRT) || s.is(Items.GRASS_BLOCK);
        };
    }

    private boolean ramasse(String type) {
        return type.equals("bois") || type.equals("pierre") || type.equals("terre") || type.equals("fleurs");
    }

    private String decrire(Tache t) {
        if (t.pourMoi) {
            return "ramasser pour toi : " + t.type + " (tu en as " + pnj.compter(materiau(t.type)) + " sur " + t.n + ")";
        }
        String quoi = switch (t.type) {
            case "bois" -> "lui apporter " + t.n + " bûches";
            case "fleurs" -> "lui cueillir " + t.n + " fleurs";
            case "pierre" -> "lui apporter " + t.n + " pierres";
            case "terre" -> "lui apporter " + t.n + " blocs de terre";
            case "nourriture" -> "lui trouver à manger";
            default -> "combattre " + (t.cible.isBlank() ? "le monstre" : t.cible);
        };
        if (ramasse(t.type)) quoi += " (tu en as " + pnj.compter(materiau(t.type)) + ")";
        long min = (System.currentTimeMillis() - t.debut) / 60_000L;
        return min > 0 ? quoi + ", depuis " + min + " min" : quoi;
    }

    /** Fait avancer la promesse, sans redemander au modèle. */
    private void tenir() {
        Tache t = tache;
        if (t == null) return;
        ServerPlayer j = pnj.getServer().getPlayerList().getPlayer(t.joueur);
        if (j == null || j.level() != pnj.level() || !j.isAlive()) return;
        // Aucune expiration arbitraire : les vrais objectifs restent vivants jusqu'à réussite ou abandon voulu.
        if (ramasse(t.type)) {
            Predicate<ItemStack> voulu = materiau(t.type);
            int compte = pnj.compter(voulu);
            if (compte >= t.n) {
                if (t.pourMoi) {
                    tache = null;
                    sauver();
                    evenement("Tu as ramassé ce que tu voulais pour toi (" + compte + " en sac).", false);
                    return;
                }
                livrer(j, t, voulu);
                return;
            }
            if (pnj.corpsOccupe() || pnj.faitGeste()) return;
            // Zéro laisse de distance : elle récolte où elle veut sans jamais être rappelée de force par le code.
            if (t.lancee) t.echecs = compte > t.dernierCompte ? 0 : t.echecs + 1;
            t.dernierCompte = compte;
            if (t.echecs >= 5) {
                echouer("tu ne trouves plus de quoi " + decrire(t));
                return;
            }
            if (t.echecs > 0 && t.lancee) { // rien ici : elle va voir plus loin sans attendre le joueur à 15 blocs
                t.lancee = false;
                pnj.explorerPourTache(j);
                return;
            }
            t.lancee = true;
            if (t.type.equals("fleurs") && pnj.level() instanceof ServerLevel monde) {
                BlockPos fleur = chercherBlocProcheParNom(monde, "fleur", 24);
                if (fleur == null) {
                    t.lancee = false;
                    t.echecs++;
                    pnj.explorerPourTache(j);
                    return;
                }
                if (pnj.distanceToSqr(Vec3.atCenterOf(fleur)) > 9.0) {
                    t.lancee = false;
                    pnj.marcherVers(piedAccessible(monde, fleur), 1.0, 1);
                    return;
                }
                BlockState ef = monde.getBlockState(fleur);
                if (ef.is(BlockTags.FLOWERS)) {
                    pnj.swing(InteractionHand.MAIN_HAND);
                    ranger(new ItemStack(ef.getBlock()));
                    monde.destroyBlock(fleur, false);
                    t.echecs = 0;
                    t.dernierCompte = pnj.compter(voulu);
                }
                t.lancee = false;
                return;
            }
            switch (t.type) {
                case "bois" -> pnj.couperBois(j, false, false, Math.min(32, t.n - compte));
                case "pierre" -> pnj.minerPierre(j, false);
                default -> pnj.miner(j, false);
            }
            return;
        }
        // nourriture et combat : le corps sait quand c'est fini
        if (!t.lancee) {
            if (pnj.corpsOccupe()) return;
            t.lancee = true;
            if (t.type.equals("nourriture")) pnj.chercherNourriture(j, "donner");
            else pnj.attaquer(j, t.cible.isBlank() ? "auto" : t.cible);
        } else if (!pnj.corpsOccupe()) {
            tache = null;
            sauver();
            evenement("Tu as terminé : " + decrire(t) + ". Vérifie ton sac avant d'annoncer un résultat.", true);
        }
    }

    private void livrer(ServerPlayer j, Tache t, Predicate<ItemStack> voulu) {
        if (pnj.distanceToSqr(j) > 20.0) {
            if (!pnj.rejointDeja()) pnj.rejoindre(j);
            return;
        }
        int donnes = pnj.donnerA(j, voulu, t.n);
        derniereLivraison = System.currentTimeMillis();
        tache = null;
        pnj.lancerGeste(NpcEntity.Geste.SALUER, j, 22);
        String quoi = donnes + " " + (t.type.equals("bois") ? "bûches" : t.type.equals("fleurs") ? "fleurs" : t.type.equals("pierre") ? "pierres" : "blocs de terre");
        sauver();
        evenement("Tu viens de donner " + quoi + " à " + j.getGameProfile().getName()
                + " : ta promesse est tenue.", true);
    }

    private void echouer(String raison) {
        tache = null;
        pnj.abandonner();
        sauver();
        evenement("Abandon : " + raison + ". Dis-le-lui honnêtement.", true);
    }

    // ---------- Mémoire ----------

    /** De temps en temps, elle tire des conclusions de ce qu'elle a vécu : c'est ainsi qu'elle apprend tes goûts. */
    private void reflechir(MinecraftServer serveur) {
        nouveaux = 0;
        StringBuilder vecu = new StringBuilder();
        memoire.subList(Math.max(0, memoire.size() - 40), memoire.size()).forEach(s -> vecu.append("- ").append(s.texte()).append('\n'));
        Llama.demander(Reglages.config, List.of(new Llama.Message("user", "Voici ce que tu as vécu :\n" + vecu
                        + "\nQu'en retiens-tu ? Trois conclusions courtes (ses goûts, ce que tu ressens, tes projets), "
                        + "séparées par « ; ». N'invente rien.")), pnj.getName().getString(), 200, 0.4)
                .whenComplete((texte, erreur) -> serveur.execute(() -> {
                    if (erreur == null) vivre("Tu as compris : " + texte, 9);
                }));
    }

    private List<String> dernieresPhrases() {
        List<String> phrases = new ArrayList<>();
        for (int i = memoire.size() - 1; i >= 0 && phrases.size() < 4; i--) {
            String t = memoire.get(i).texte();
            if (t.startsWith("Tu as dit : « ") && t.endsWith(" »")) phrases.add(t.substring(14, t.length() - 2));
        }
        return phrases;
    }

    /**
     * Les moments importants, puis le journal récent. La fenêtre glisse par paliers de 10 et les heures sont
     * fixes, pour que le début du texte reste identique d'une réflexion à l'autre.
     */
    private String rappeler() {
        int coupe = Math.max(0, (memoire.size() - 14) / 10 * 10);
        List<Souvenir> marquants = new ArrayList<>(memoire.subList(0, coupe).stream()
                .filter(s -> s.poids() >= 6).toList());
        if (marquants.size() > 8) marquants = marquants.subList(marquants.size() - 8, marquants.size());
        DateTimeFormatter f = DateTimeFormatter.ofPattern("dd/MM HH:mm").withZone(ZoneId.systemDefault());
        StringBuilder s = new StringBuilder("=== TES SOUVENIRS MARQUANTS ===\n");
        if (marquants.isEmpty()) s.append("aucun pour l'instant\n");
        for (Souvenir v : marquants) s.append("- ").append(v.texte()).append('\n');
        s.append("=== TON JOURNAL RÉCENT ===\n");
        for (Souvenir v : memoire.subList(coupe, memoire.size())) {
            s.append(f.format(Instant.ofEpochMilli(v.quand()))).append(' ').append(v.texte()).append('\n');
        }
        return s.toString();
    }

    /** Rappelle les souvenirs récents + les objectifs persistants + les souvenirs anciens les plus proches (cosinus 256d). */
    private String rappeler(String requete) {
        StringBuilder out = new StringBuilder(rappeler());
        out.append("=== TES OBJECTIFS PERSISTANTS ===\n");
        List<Objectif> actifs = objectifs.stream().filter(o -> !o.fait).toList();
        if (actifs.isEmpty()) {
            out.append("aucun objectif enregistré (utilise geste ajouter_objectif pour ne rien oublier)\n");
        } else {
            for (Objectif o : actifs) out.append("- [EN COURS] ").append(o.texte).append('\n');
        }
        String pert = rappelVectoriel(requete, 6);
        if (!pert.isEmpty()) {
            out.append("=== MÉMOIRE VECTORIELLE (RAPPEL PERTINENT) ===\n").append(pert);
        }
        return out.toString();
    }

    private String rappelVectoriel(String requete, int k) {
        int coupe = Math.max(0, (memoire.size() - 14) / 10 * 10);
        if (coupe <= 0) return "";
        float[] q = vecteurSemantique(requete);
        record Score(Souvenir s, float score) { }
        List<Score> candidats = new ArrayList<>();
        for (Souvenir s : memoire.subList(0, coupe)) {
            float[] v = cacheVecteurs.computeIfAbsent(s.texte(), Esprit::vecteurSemantique);
            float sim = similarite(q, v) + 0.03F * (s.poids() - 5);
            if (sim >= 0.16F) candidats.add(new Score(s, sim));
        }
        if (candidats.isEmpty()) return "";
        candidats.sort((a, b) -> Float.compare(b.score(), a.score()));
        DateTimeFormatter f = DateTimeFormatter.ofPattern("dd/MM HH:mm").withZone(ZoneId.systemDefault());
        StringBuilder b = new StringBuilder();
        int lim = Math.min(k, candidats.size());
        for (int i = 0; i < lim; i++) {
            Souvenir s = candidats.get(i).s();
            b.append("- ").append(f.format(Instant.ofEpochMilli(s.quand()))).append(' ').append(s.texte()).append('\n');
        }
        if (cacheVecteurs.size() > 2400) cacheVecteurs.clear();
        return b.toString();
    }

    /** Embedding local léger 256d (mots + trigrammes normalisés sans accent, produit scalaire cosinus). */
    private static float[] vecteurSemantique(String texte) {
        float[] vec = new float[DIM_VECTEUR];
        if (texte == null || texte.isBlank()) return vec;
        String propre = Normalizer.normalize(texte, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9 ]", " ");
        for (String mot : propre.split("\\s+")) {
            if (mot.length() < 2 || MOTS_VIDES.contains(mot)) continue;
            ajouterTrait(vec, mot, 2.2F);
            if (mot.length() >= 4) {
                for (int i = 0; i <= mot.length() - 3; i++) {
                    ajouterTrait(vec, mot.substring(i, i + 3), 0.8F);
                }
            }
        }
        double norme2 = 0.0;
        for (float f : vec) norme2 += f * f;
        if (norme2 > 1e-8) {
            float inv = (float) (1.0 / Math.sqrt(norme2));
            for (int i = 0; i < vec.length; i++) vec[i] *= inv;
        }
        return vec;
    }

    private static void ajouterTrait(float[] vec, String trait, float poids) {
        int h = 0x811c9dc5;
        for (int i = 0; i < trait.length(); i++) {
            h ^= trait.charAt(i);
            h *= 0x01000193;
        }
        int idx = (h & 0x7fffffff) % DIM_VECTEUR;
        float signe = (h < 0) ? -1.0F : 1.0F;
        vec[idx] += signe * poids;
    }

    private static float similarite(float[] a, float[] b) {
        float somme = 0.0F;
        for (int i = 0; i < DIM_VECTEUR; i++) somme += a[i] * b[i];
        return somme;
    }

    // ---------- Yeux (vision continue caméra OpenGL via FluxVision) ----------

    private Vec3 directionRegard() {
        float pitchRad = pnj.getXRot() * Mth.DEG_TO_RAD;
        float yawRad = -pnj.getYHeadRot() * Mth.DEG_TO_RAD;
        float cosYaw = Mth.cos(yawRad);
        float sinYaw = Mth.sin(yawRad);
        float cosPitch = Mth.cos(pitchRad);
        float sinPitch = Mth.sin(pitchRad);
        return new Vec3(sinYaw * cosPitch, -sinPitch, cosYaw * cosPitch);
    }

    private String percevoir(ServerPlayer j) {
        FluxVision.demarrer();
        String dirRegard = directionCardinale(directionRegard());
        StringBuilder s = new StringBuilder(Vie.percevoir(j))
                .append("\nOrientation de ta tête : ").append(dirRegard)
                .append(" (").append(pnj.getXRot() < -18.0F ? "levée vers le haut / cime" : pnj.getXRot() > 18.0F ? "baissée vers le sol" : "à l'horizontale").append(")")
                .append("\n").append(FluxVision.description());
        int faim = j.getFoodData().getFoodLevel();
        int distJoueur = (int) Math.round(Math.sqrt(pnj.distanceToSqr(j)));
        s.append("\nPosition du joueur : à ").append(distJoueur).append(" blocs ").append(directionVers(pnj.blockPosition(), j.blockPosition()))
                .append(" (tu es libre d'y aller ou de continuer tes affaires)");
        s.append("\nÉtat réel du joueur : faim=").append(faim).append("/20 (")
                .append(faim >= 16 ? "n'a PAS faim" : faim <= 8 ? "a vraiment faim" : "faim normale").append("), ")
                .append(j.isUsingItem() ? "utilise/mange un objet en ce moment" : "NE MANGE PAS en ce moment");
        s.append("\nDans ton sac et tes cadeaux : ").append(pnj.inventaire());
        if (!observations.isEmpty()) {
            s.append("\nCe que tu viens de remarquer ou déduire : ").append(String.join(" | ", observations));
        }
        return s.toString();
    }

    /** Trouve le joueur principal quelle que soit sa distance (aucune coupure à 64 blocs). */
    private ServerPlayer trouverJoueurReferent() {
        MinecraftServer srv = pnj.getServer();
        if (srv == null) return null;
        ServerPlayer meilleur = null;
        double dMin = Double.MAX_VALUE;
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (!sp.isAlive() || sp.isSpectator()) continue;
            if (sp.level() == pnj.level()) {
                double d = pnj.distanceToSqr(sp);
                if (d < dMin) {
                    dMin = d;
                    meilleur = sp;
                }
            } else if (meilleur == null) {
                meilleur = sp;
            }
        }
        return meilleur;
    }

    private String resumeProjet() {
        if (projet == null) return "aucun";
        StringBuilder b = new StringBuilder(projet.titre);
        if (projet.lieuMarque) {
            int dist = (int) Math.round(Math.sqrt(pnj.blockPosition().distSqr(projet.ancre)));
            b.append(" | lieu marqué à ").append(dist).append(" blocs ").append(directionVers(pnj.blockPosition(), projet.ancre));
        } else {
            b.append(" | aucun lieu marqué (explore puis fais marquer_lieu)");
        }
        b.append(" | blocs posés=").append(projet.blocsPoses);
        if (!projet.derniereEtape.isBlank()) b.append(" | dernière étape : ").append(projet.derniereEtape);
        return b.toString();
    }

    private static String directionVers(BlockPos de, BlockPos vers) {
        int dx = vers.getX() - de.getX();
        int dz = vers.getZ() - de.getZ();
        if (Math.abs(dx) < 2 && Math.abs(dz) < 2) return "ici";
        String ns = dz < -2 ? "Nord" : dz > 2 ? "Sud" : "";
        String eo = dx > 2 ? "Est" : dx < -2 ? "Ouest" : "";
        if (!ns.isEmpty() && !eo.isEmpty()) return "au " + ns + "-" + eo;
        return "au " + (ns.isEmpty() ? eo : ns);
    }

    /** Mémorise uniquement ce qu'elle a réellement vu, touché ou déduit (zéro radar). */
    private void noterObservation(String note) {
        if (note == null || note.isBlank()) return;
        String propre = note.trim();
        if (!observations.isEmpty() && propre.equals(observations.peekLast())) return;
        observations.addLast(propre);
        while (observations.size() > 6) observations.pollFirst();
    }

    private static String directionCardinale(Vec3 v) {
        if (Math.abs(v.x) >= Math.abs(v.z)) return v.x >= 0 ? "Est" : "Ouest";
        return v.z >= 0 ? "Sud" : "Nord";
    }

    private boolean estRate(BlockPos p) {
        if (p == null) return false;
        Long fin = blocsRates.get(p);
        if (fin == null) return false;
        if (System.currentTimeMillis() >= fin) {
            blocsRates.remove(p);
            return false;
        }
        return true;
    }

    private void noterRate(BlockPos p) {
        if (p == null) return;
        long maintenant = System.currentTimeMillis();
        if (blocsRates.size() > 64) {
            blocsRates.entrySet().removeIf(e -> maintenant >= e.getValue());
        }
        blocsRates.put(p.immutable(), maintenant + 30_000L);
    }

    /** Résout physiquement un nom de bloc demandé par une action aller/prendre (navigation uniquement, pas la vision). */
    private BlockPos chercherBlocProcheParNom(ServerLevel monde, String mot, int rayon) {
        if (mot == null || mot.isBlank()) return null;
        String propre = mot.toLowerCase(Locale.ROOT).trim();
        if (propre.startsWith("minecraft:")) propre = propre.substring("minecraft:".length());
        BlockPos moi = pnj.blockPosition();
        BlockPos.MutableBlockPos curseur = new BlockPos.MutableBlockPos();
        BlockPos meilleur = null;
        double dMin = Double.MAX_VALUE;
        for (int dx = -rayon; dx <= rayon; dx++) {
            for (int dz = -rayon; dz <= rayon; dz++) {
                if (dx * dx + dz * dz > rayon * rayon) continue;
                for (int dy = -6; dy <= 8; dy++) {
                    curseur.set(moi.getX() + dx, moi.getY() + dy, moi.getZ() + dz);
                    if (estRate(curseur)) continue;
                    BlockState etat = monde.getBlockState(curseur);
                    if (etat.isAir()) continue;
                    String k = BuiltInRegistries.BLOCK.getKey(etat.getBlock()).getPath();
                    boolean match = k.equals(propre) || k.contains(propre)
                            || ((propre.contains("arbre") || propre.contains("bois") || propre.contains("wood")) && k.endsWith("_log"))
                            || ((propre.contains("fleur") || propre.contains("flower")) && etat.is(BlockTags.FLOWERS))
                            || ((propre.contains("pierre") || propre.contains("stone")) && (etat.is(BlockTags.BASE_STONE_OVERWORLD) || k.equals("cobblestone")));
                    if (match) {
                        double d2 = curseur.distSqr(moi);
                        if (d2 < dMin) {
                            dMin = d2;
                            meilleur = curseur.immutable();
                        }
                    }
                }
            }
        }
        return meilleur;
    }

    private BlockPos piedAccessible(ServerLevel monde, BlockPos cible) {
        if (cible == null) return null;
        BlockPos cur = cible;
        for (int i = 0; i < 6; i++) {
            BlockPos dessous = cur.below();
            if (!monde.getBlockState(dessous).getCollisionShape(monde, dessous).isEmpty()
                    && monde.getBlockState(cur).getCollisionShape(monde, cur).isEmpty()) {
                return cur;
            }
            cur = dessous;
        }
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos cote = cible.relative(d);
            for (int dy = 1; dy >= -4; dy--) {
                BlockPos test = cote.offset(0, dy, 0);
                if (monde.getBlockState(test).getCollisionShape(monde, test).isEmpty()
                        && monde.getBlockState(test.above()).getCollisionShape(monde, test.above()).isEmpty()
                        && !monde.getBlockState(test.below()).getCollisionShape(monde, test.below()).isEmpty()) {
                    return test.immutable();
                }
            }
        }
        return cible;
    }

    private BlockPos chercherBlocCassableProche(ServerLevel monde, BlockPos centre) {
        BlockPos meilleurSolide = null;
        double dMinSolide = Double.MAX_VALUE;
        BlockPos meilleurFeuille = null;
        double dMinFeuille = Double.MAX_VALUE;
        for (BlockPos c : BlockPos.betweenClosed(centre.offset(-2, -2, -2), centre.offset(2, 3, 2))) {
            if (estRate(c)) continue;
            BlockState bs = monde.getBlockState(c);
            if (bs.isAir() || bs.getDestroySpeed(monde, c) < 0 || (construit(bs) && !posesParElle.contains(c))) continue;
            String k = BuiltInRegistries.BLOCK.getKey(bs.getBlock()).getPath();
            boolean ressource = k.endsWith("_log") || k.endsWith("_ore") || bs.is(BlockTags.BASE_STONE_OVERWORLD)
                    || bs.is(BlockTags.DIRT) || k.equals("cobblestone");
            if (ressource) {
                double d2 = c.distSqr(centre);
                if (d2 < dMinSolide) {
                    dMinSolide = d2;
                    meilleurSolide = c.immutable();
                }
            } else if (k.endsWith("_leaves")) {
                double d2 = c.distSqr(centre);
                if (d2 < dMinFeuille) {
                    dMinFeuille = d2;
                    meilleurFeuille = c.immutable();
                }
            }
        }
        return meilleurSolide != null ? meilleurSolide : meilleurFeuille;
    }

    boolean protege(BlockPos p) { return posesParElle.contains(p); }

    // ---------- Agir ----------

    private boolean aUnGeste() { return action != null || !actions.isEmpty(); }

    boolean gestesRestants() { return aUnGeste(); }

    void viderGestes() {
        actions.clear();
        action = null;
        cibleResolue = null;
        derniereCibleAller = null;
    }

    /** Un plan de l'apprentissage : les coordonnées partent de « depuis ». */
    void lancerPlan(List<JsonObject> plan, BlockPos depuis) {
        viderGestes();
        pauseJusqua = 0;
        origine = depuis;
        actions.addAll(plan);
    }

    /** Zéro laisse codée : seule sa personnalité décide si elle veut rester près du joueur ou revenir le voir. */
    private ServerPlayer joueurTropLoin() {
        suitDeLoin = false;
        return null;
    }

    @Override public boolean canUse() { return pnj.disponible() && (aUnGeste() || joueurTropLoin() != null); }

    @Override public boolean canContinueToUse() { return canUse(); }

    @Override public boolean requiresUpdateEveryTick() { return true; }

    @Override public void stop() { pnj.getNavigation().stop(); }

    @Override
    public void tick() {
        if (action == null) {
            action = actions.poll();
            if (action != null && actions.isEmpty()) apprentissage.prevoir(action);
            cibleResolue = null;
            temps = 0;
            travail = 0;
            if (action == null) { // rien de prévu : elle ne le perd pas de vue
                ServerPlayer j = joueurTropLoin();
                if (j != null && pnj.tickCount % 20 == 0) pnj.getNavigation().moveTo(j, 1.0);
                return;
            }
        }
        temps++;
        String fini;
        try {
            fini = temps > 600 ? "abandonné, trop long" : executer(action);
        } catch (RuntimeException e) {
            fini = "geste impossible";
            NpcLlama.LOG.warn("Geste raté : {}", action, e);
        }
        if (fini != null) {
            String quoi = chaine(action, "a") + " " + chaine(action, "objet") + " : " + fini;
            resultats.add(quoi);
            if (!apprentissage.resultat(action, fini)) actions.clear();
            if (fini.contains("introuvable") || fini.contains("pas de chemin") || fini.contains("rien")) {
                noterObservation(quoi + " (essaie un autre angle ou regarde plus haut)");
            }
            NpcLlama.LOG.info("[cerveau] {}", quoi);
            if (!fini.equals("fait")) pnj.getNavigation().stop();
            pnj.noterActivite(quoi);
            action = null;
            cibleResolue = null;
        }
    }

    /** Retourne null tant que le geste est en cours, sinon son résultat. */
    private String executer(JsonObject a) {
        ServerLevel monde = (ServerLevel) pnj.level();
        ServerPlayer j = trouverJoueurReferent();
        String geste = chaine(a, "a");
        String objet = chaine(a, "objet");
        if (!objet.isEmpty() && !objet.contains(":") && !objet.equals("vide")) objet = "minecraft:" + objet;
        int n = a.has("n") ? Math.max(1, Math.min(64, a.get("n").getAsInt())) : 1;

        BlockPos p = null;
        String vers = chaine(a, "vers");
        boolean versBloc = !vers.isEmpty() && !vers.equalsIgnoreCase("joueur");
        if (geste.equals("aller") && vers.equalsIgnoreCase("explorer")) {
            if (j != null) pnj.explorerPourTache(j);
            noterObservation("tu pars explorer plus loin pour chercher un bon lieu ou des matériaux");
            return "fait";
        }
        if (geste.equals("aller") && versBloc) {
            Matcher coord = Pattern.compile("^\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*$").matcher(vers);
            if (vers.equalsIgnoreCase("projet")) {
                if (projet == null || !projet.lieuMarque) {
                    return "aucun lieu de projet marqué encore (utilise geste marquer_lieu)";
                }
                p = projet.ancre;
                derniereCibleAller = p.immutable();
            } else if (coord.matches()) {
                p = origine.offset(Integer.parseInt(coord.group(1)), Integer.parseInt(coord.group(2)), Integer.parseInt(coord.group(3)));
                // Aucune laisse courte : autorise les déplacements longue distance décidés par son cerveau.
                derniereCibleAller = p.immutable();
            } else {
                BlockPos dirCard = cibleDirectionCardinale(monde, pnj.blockPosition(), vers);
                if (dirCard != null) {
                    cibleResolue = dirCard;
                } else if (cibleResolue == null || monde.getBlockState(cibleResolue).isAir() || estRate(cibleResolue)) {
                    cibleResolue = chercherBlocProcheParNom(monde, vers, 18);
                }
                p = cibleResolue;
                if (p == null) {
                    derniereCibleAller = null;
                    return "introuvable près d'ici";
                }
                derniereCibleAller = p.immutable();
            }
        } else if (geste.equals("prendre") && !a.has("x") && !objet.isEmpty()) {
            // Permet de cueillir directement une fleur/plante visible (ex: prendre blue_orchid) même sans coffre.
            if (cibleResolue == null || monde.getBlockState(cibleResolue).isAir() || estRate(cibleResolue)) {
                cibleResolue = chercherBlocProcheParNom(monde, objet.substring(objet.indexOf(':') + 1), 18);
            }
            p = cibleResolue;
            if (p == null) return "introuvable près d'ici";
        } else if (a.has("x")) {
            p = origine.offset(a.get("x").getAsInt(), a.get("y").getAsInt(), a.get("z").getAsInt());
            // Aucune laisse courte : autorise les déplacements longue distance décidés par son cerveau.
        }
        if (geste.equals("casser") && derniereCibleAller != null
                && !monde.getBlockState(derniereCibleAller).isAir() && !estRate(derniereCibleAller)
                && (p == null || monde.getBlockState(p).isAir() || p.distSqr(derniereCibleAller) > 16)) {
            p = derniereCibleAller;
        }
        if (p != null) {
            BlockPos dest = (geste.equals("aller") || geste.equals("casser")) ? piedAccessible(monde, p) : p;
            double portee = geste.equals("aller") ? 2.4 : 4.8;
            if (pnj.getEyePosition().distanceToSqr(Vec3.atCenterOf(p)) > portee * portee
                    && pnj.position().distanceToSqr(Vec3.atBottomCenterOf(dest)) > portee * portee) {
                if (temps % 20 == 1 && !pnj.marcherVers(dest, 1.0, geste.equals("aller") ? 1 : 2) && temps > 100) {
                    noterRate(p);
                    if (p.equals(derniereCibleAller)) derniereCibleAller = null;
                    if (geste.equals("aller")) cibleResolue = null;
                    return "pas de chemin";
                }
                return null;
            }
            pnj.getLookControl().setLookAt(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5);
        }

        switch (geste) {
            case "aller" -> {
                if (p != null) return "fait";
                if (j == null) return "personne";
                long maintenant = System.currentTimeMillis();
                if (pnj.distanceToSqr(j) <= 25 && maintenant - dernierAllerJoueur < 25_000L) {
                    return "déjà tout près du joueur : choisis une vraie activité";
                }
                if (pnj.distanceToSqr(j) <= 9) {
                    dernierAllerJoueur = maintenant;
                    return "fait";
                }
                if (temps % 15 == 1) pnj.getNavigation().moveTo(j, 1.0);
                return null;
            }
            case "attendre" -> {
                return temps >= 20 * Math.min(25, a.has("s") ? a.get("s").getAsInt() : 5) ? "fait" : null;
            }
            case "dire" -> {
                Cerveau.direDirect(monde.getServer(), pnj, j, chaine(a, "texte"));
                vivre("Tu as dit : « " + chaine(a, "texte") + " »", 3);
                return "fait";
            }
            case "retenir" -> {
                vivre(chaine(a, "texte"), 8);
                return "fait";
            }
            case "geste" -> {
                String nomGeste = chaine(a, "nom");
                if (nomGeste.isBlank()) nomGeste = "regarder_autour";
                if (temps == 1) {
                    switch (nomGeste) {
                        case "saluer" -> pnj.lancerGeste(NpcEntity.Geste.SALUER, j, 22);
                        case "rire" -> pnj.faire(NpcEntity.Geste.RIRE);
                        case "sauter" -> pnj.getJumpControl().jump();
                        case "sautiller" -> pnj.lancerGeste(NpcEntity.Geste.SAUTILLER, j, 36);
                        case "regarder", "regarder_autour" -> pnj.lancerGeste(NpcEntity.Geste.REGARDER_AUTOUR, j, 40);
                        case "ajouter_objectif" -> {
                            String txt = chaine(a, "texte").trim();
                            if (txt.isEmpty()) return "précise le texte de l'objectif";
                            boolean existe = objectifs.stream().anyMatch(ob -> !ob.fait && ob.texte.equalsIgnoreCase(txt));
                            if (!existe) {
                                objectifs.add(new Objectif(txt, false, System.currentTimeMillis()));
                                vivre("Objectif fixé : " + txt, 9);
                                sauver();
                            }
                            return "objectif enregistré dans ta mémoire";
                        }
                        case "terminer_objectif" -> {
                            String txt = chaine(a, "texte").trim().toLowerCase(Locale.ROOT);
                            Objectif trouve = null;
                            for (Objectif ob : objectifs) {
                                if (!ob.fait && (txt.isEmpty() || ob.texte.toLowerCase(Locale.ROOT).contains(txt) || txt.contains(ob.texte.toLowerCase(Locale.ROOT)))) {
                                    trouve = ob;
                                    break;
                                }
                            }
                            if (trouve == null) return "aucun objectif actif correspondant";
                            trouve.fait = true;
                            vivre("Objectif accompli : " + trouve.texte, 9);
                            sauver();
                            return "objectif terminé : " + trouve.texte;
                        }
                        case "marquer_lieu" -> {
                            if (projet == null) projet = new Projet("construction libre", 4);
                            projet.ancre = pnj.blockPosition().immutable();
                            projet.lieuMarque = true;
                            projet.derniereEtape = "lieu choisi";
                            noterObservation("lieu de projet marqué ici (" + directionCardinale(directionRegard()) + ")");
                            sauver();
                            return "lieu de projet marqué";
                        }
                        case "regarder_haut" -> {
                            Vec3 devant = directionRegard();
                            pnj.getNavigation().stop();
                            pnj.getLookControl().setLookAt(pnj.getX() + devant.x * 5.0, pnj.getEyeY() + 4.8, pnj.getZ() + devant.z * 5.0, 34.0F, 30.0F);
                        }
                        case "faire_le_tour" -> {
                            Vec3 devant = directionRegard();
                            if (centreInspection == null || centreInspection.distSqr(pnj.blockPosition()) > 36.0) {
                                centreInspection = BlockPos.containing(pnj.getX() + devant.x * 3.0, pnj.getY(), pnj.getZ() + devant.z * 3.0);
                            }
                            double angle = Math.atan2(pnj.getZ() - (centreInspection.getZ() + 0.5), pnj.getX() - (centreInspection.getX() + 0.5)) + 1.45;
                            etapeInspection++;
                            pnj.getNavigation().moveTo(centreInspection.getX() + 0.5 + Math.cos(angle) * 3.8, pnj.getY(), centreInspection.getZ() + 0.5 + Math.sin(angle) * 3.8, 1.0);
                        }
                        case "ecarter_feuilles" -> {
                            Vec3 dir = directionRegard();
                            BlockPos oeil = BlockPos.containing(pnj.getEyePosition());
                            String bilan = "aucune feuille juste devant ton visage";
                            for (int dist = 1; dist <= 3; dist++) {
                                BlockPos test = BlockPos.containing(pnj.getEyePosition().add(dir.scale(dist)));
                                if (test.equals(oeil)) continue;
                                BlockState st = monde.getBlockState(test);
                                if (st.is(BlockTags.LEAVES)) {
                                    pnj.swing(InteractionHand.MAIN_HAND);
                                    monde.destroyBlock(test, false);
                                    BlockPos derriere = BlockPos.containing(pnj.getEyePosition().add(dir.scale(dist + 1)));
                                    BlockState stDerriere = monde.getBlockState(derriere);
                                    bilan = stDerriere.is(BlockTags.LOGS)
                                            ? "feuille écartée : tu aperçois une bûche juste derrière"
                                            : stDerriere.is(BlockTags.LEAVES)
                                                ? "feuille écartée : encore du feuillage derrière"
                                                : "feuille écartée : espace dégagé devant toi";
                                    break;
                                }
                            }
                            noterObservation(bilan);
                            return bilan;
                        }
                        case "sneak", "sneak_approche" -> {
                            long maintenant = System.currentTimeMillis();
                            if (maintenant - dernierSneakApproche < 35_000L) {
                                return "déjà fait récemment : reste calme ou lance une vraie tâche";
                            }
                            dernierSneakApproche = maintenant;
                            pnj.lancerGeste(NpcEntity.Geste.SNEAK_APPROCHE, j, 44);
                        }
                        case "accroupir" -> pnj.setPose(Pose.CROUCHING);
                        case "attendre", "repos" -> { /* géré ci-dessous */ }
                        default -> { return "geste inconnu"; }
                    }
                }
                if (nomGeste.equals("accroupir")) {
                    if (temps < 30) return null;
                    pnj.setPose(Pose.STANDING);
                    return "fait";
                }
                if (nomGeste.equals("regarder_haut")) {
                    Vec3 devant = directionRegard();
                    pnj.getLookControl().setLookAt(pnj.getX() + devant.x * 5.0, pnj.getEyeY() + 4.8, pnj.getZ() + devant.z * 5.0, 26.0F, 24.0F);
                    if (temps >= 38) {
                        noterObservation("tu as levé la tête vers la cime (" + directionCardinale(devant) + ")");
                        return "fait";
                    }
                    return null;
                }
                if (nomGeste.equals("faire_le_tour")) {
                    if (centreInspection != null) {
                        pnj.getLookControl().setLookAt(centreInspection.getX() + 0.5, centreInspection.getY() + 2.2, centreInspection.getZ() + 0.5, 24.0F, 20.0F);
                    }
                    if (pnj.getNavigation().isDone() || temps >= 65) {
                        noterObservation("tu t'es déplacée pour voir sous un autre angle (côté #" + etapeInspection + ")");
                        return "fait";
                    }
                    return null;
                }
                if (nomGeste.equals("attendre") || nomGeste.equals("repos")) {
                    int secondes = Math.min(12, Math.max(2, a.has("s") ? a.get("s").getAsInt() : 4));
                    return temps >= 20 * secondes ? "fait" : null;
                }
                if (nomGeste.equals("rire") || nomGeste.equals("sauter")) {
                    return temps >= 16 ? "fait" : null;
                }
                return pnj.faitGeste() && temps < 60 ? null : "fait";
            }
            case "donner" -> {
                if (j == null) return "personne";
                if (pnj.distanceToSqr(j) > 9) {
                    if (temps % 15 == 1) pnj.getNavigation().moveTo(j, 1.0);
                    return null;
                }
                ItemStack pile = sortir(objet, n);
                if (pile.isEmpty()) return "tu n'en as pas";
                vivre("Tu as offert " + pile.getCount() + " x " + pile.getHoverName().getString() + " à " + j.getGameProfile().getName() + ".", 6);
                j.drop(pile, false);
                pnj.swing(InteractionHand.MAIN_HAND);
                return "fait";
            }
            case "fabriquer" -> {
                return fabriquer(monde, objet, n);
            }
            case "cuire" -> {
                return cuire(monde, objet, n);
            }
            case "attaquer" -> {
                String cible = chaine(a, "cible");
                Mob m = monde.getEntitiesOfClass(Mob.class, pnj.getBoundingBox().inflate(16),
                                x -> x.isAlive() && !(x instanceof NpcEntity) && !x.hasCustomName()
                                        && !(x instanceof TamableAnimal t && t.isTame())
                                        && x.getName().getString().equalsIgnoreCase(cible))
                        .stream().min(Comparator.comparingDouble(pnj::distanceToSqr)).orElse(null);
                if (m == null) return "fait";
                if (pnj.distanceToSqr(m) > 7) {
                    if (temps % 10 == 1) pnj.getNavigation().moveTo(m, 1.1);
                } else if (temps % 14 == 0) {
                    pnj.frapper(m);
                }
                return null;
            }
            default -> { }
        }
        if (p == null) return "geste inconnu";

        BlockState etat = monde.getBlockState(p);
        boolean modifier = monde.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING);
        switch (geste) {
            case "casser" -> {
                if (!modifier) return "le monde ne se laisse pas modifier";
                if (etat.isAir()) {
                    BlockPos voisin = chercherBlocCassableProche(monde, p);
                    if (voisin == null) return "il n'y a rien";
                    p = voisin;
                    etat = monde.getBlockState(p);
                }
                if (etat.getDestroySpeed(monde, p) < 0 || (construit(etat) && !posesParElle.contains(p))) {
                    return "tu n'y touches pas";
                }
                for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
                    if (monde.getFluidState(p.relative(d)).is(net.minecraft.tags.FluidTags.LAVA)) return "il y a de la lave collée à ce bloc";
                }
                ItemStack outil = pnj.outil(etat);
                pnj.setItemInHand(InteractionHand.MAIN_HAND, outil.copy());
                if (travail % 5 == 0) pnj.swing(InteractionHand.MAIN_HAND);
                double duree = etat.getDestroySpeed(monde, p) * 30 / Math.max(1.0F, outil.getDestroySpeed(etat));
                if (++travail < Math.max(4, duree)) return null;
                if (!etat.requiresCorrectToolForDrops() || outil.isCorrectToolForDrops(etat)) {
                    Block.getDrops(etat, monde, p, monde.getBlockEntity(p), pnj, outil).forEach(this::ranger);
                }
                monde.destroyBlock(p, false);
                posesParElle.remove(p);
                if (p.equals(derniereCibleAller)) derniereCibleAller = null;
                return "fait";
            }
            case "poser" -> {
                if (!modifier) return "le monde ne se laisse pas modifier";
                if (interdit(objet)) return "tu ne joues pas avec ça";
                if (!(etat.isAir() || etat.canBeReplaced())) return "la place est prise";
                ItemStack pile = sortir(objet, 1);
                if (pile.isEmpty()) return "tu n'en as pas, il faut le trouver ou le fabriquer";
                if (!(pile.getItem() instanceof BlockItem bloc) || !bloc.getBlock().defaultBlockState().canSurvive(monde, p)
                        || !monde.getEntitiesOfClass(LivingEntity.class, new net.minecraft.world.phys.AABB(p)).isEmpty()) {
                    ranger(pile);
                    return "impossible ici";
                }
                monde.setBlockAndUpdate(p, bloc.getBlock().defaultBlockState());
                posesParElle.add(p.immutable());
                if (projet != null) {
                    projet.blocsPoses++;
                    if (!projet.lieuMarque) { projet.ancre = p.immutable(); projet.lieuMarque = true; }
                    projet.derniereEtape = "posé " + objet.substring(objet.indexOf(':') + 1);
                }
                pnj.swing(InteractionHand.MAIN_HAND);
                return "fait";
            }
            case "utiliser" -> {
                if (interdit(objet)) return "tu ne joues pas avec ça";
                return utiliser(monde, p, objet);
            }
            case "ecrire" -> {
                if (!(monde.getBlockEntity(p) instanceof SignBlockEntity affiche)) return "il n'y a pas de panneau";
                if (!posesParElle.contains(p) && RESPECTE_TES_CONSTRUCTIONS) return "ce panneau n'est pas à toi";
                String t = chaine(a, "texte");
                affiche.updateText(face -> {
                    for (int i = 0; i < 4 && i * 15 < t.length(); i++) {
                        face = face.setMessage(i, Component.literal(t.substring(i * 15, Math.min(t.length(), i * 15 + 15))));
                    }
                    return face;
                }, true);
                return "fait";
            }
            case "deposer", "prendre" -> {
                if (geste.equals("prendre") && !(monde.getBlockEntity(p) instanceof Container)) {
                    if (!modifier) return "le monde ne se laisse pas modifier";
                    if (etat.isAir()) return "il n'y a rien";
                    if (etat.getDestroySpeed(monde, p) < 0 || (construit(etat) && !posesParElle.contains(p))) {
                        return "tu n'y touches pas";
                    }
                    ItemStack outil = pnj.outil(etat);
                    pnj.setItemInHand(InteractionHand.MAIN_HAND, outil.copy());
                    pnj.swing(InteractionHand.MAIN_HAND);
                    if (!etat.requiresCorrectToolForDrops() || outil.isCorrectToolForDrops(etat)) {
                        Block.getDrops(etat, monde, p, monde.getBlockEntity(p), pnj, outil).forEach(this::ranger);
                    }
                    monde.destroyBlock(p, false);
                    posesParElle.remove(p);
                    if (p.equals(derniereCibleAller)) derniereCibleAller = null;
                    return "fait";
                }
                if (!(monde.getBlockEntity(p) instanceof Container coffre)) return "il n'y a pas de coffre";
                if (geste.equals("prendre")) {
                    if (RESPECTE_TES_CONSTRUCTIONS && !posesParElle.contains(p)) return "ce n'est pas à toi";
                    for (int i = 0; i < coffre.getContainerSize(); i++) {
                        if (nomItem(coffre.getItem(i)).equals(objet)) {
                            ranger(coffre.removeItem(i, n));
                            return "fait";
                        }
                    }
                    return "il n'y en a pas";
                }
                for (int i = 0; i < coffre.getContainerSize(); i++) {
                    if (coffre.getItem(i).isEmpty()) {
                        ItemStack pile = sortir(objet, n);
                        if (pile.isEmpty()) return "tu n'en as pas";
                        coffre.setItem(i, pile);
                        coffre.setChanged();
                        return "fait";
                    }
                }
                return "le coffre est plein";
            }
            default -> {
                return "geste inconnu";
            }
        }
    }

    private boolean interdit(String objet) {
        return INTERDITS.contains(objet.substring(objet.indexOf(':') + 1));
    }

    private boolean construit(BlockState e) {
        if (!RESPECTE_TES_CONSTRUCTIONS) return false;
        String nom = BuiltInRegistries.BLOCK.getKey(e.getBlock()).getPath();
        return e.hasBlockEntity() || e.is(BlockTags.PLANKS) || e.is(BlockTags.DOORS) || e.is(BlockTags.BEDS)
                || e.is(BlockTags.WOOL) || e.is(BlockTags.STAIRS) || e.is(BlockTags.SLABS) || e.is(BlockTags.FENCES)
                || e.is(Blocks.FARMLAND) || e.is(Blocks.CRAFTING_TABLE) || e.is(Blocks.TORCH)
                || nom.matches(".*(glass|brick|polished|concrete|cobblestone|stripped).*");
    }

    /** Se sert d'un objet (ou de sa main) comme un joueur le ferait. */
    private String utiliser(ServerLevel monde, BlockPos p, String objet) {
        FakePlayer main = FakePlayer.get(monde);
        main.setPos(pnj.getX(), pnj.getY(), pnj.getZ());
        BlockHitResult vise = new BlockHitResult(Vec3.atCenterOf(p), Direction.UP, p, false);
        pnj.swing(InteractionHand.MAIN_HAND);
        if (objet.isEmpty() || objet.equals("vide")) {
            main.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            return monde.getBlockState(p).useWithoutItem(monde, main, vise).consumesAction() ? "fait" : "rien ne se passe";
        }
        ItemStack pile = sortir(objet, 1);
        if (pile.isEmpty()) return "tu n'en as pas";
        main.setItemInHand(InteractionHand.MAIN_HAND, pile);
        boolean ok = pile.useOn(new UseOnContext(main, InteractionHand.MAIN_HAND, vise)).consumesAction();
        ranger(main.getItemInHand(InteractionHand.MAIN_HAND));
        main.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        return ok ? "fait" : "rien ne se passe";
    }

    private String fabriquer(ServerLevel monde, String objet, int n) {
        int faits = 0;
        boolean etabli = BlockPos.betweenClosedStream(pnj.blockPosition().offset(-5, -2, -5), pnj.blockPosition().offset(5, 2, 5))
                .anyMatch(p -> monde.getBlockState(p).is(Blocks.CRAFTING_TABLE));
        boolean besoinEtabli = false;
        while (faits < n) {
            ItemStack produit = ItemStack.EMPTY;
            for (RecipeHolder<CraftingRecipe> r : monde.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
                ItemStack sortie = r.value().getResultItem(monde.registryAccess());
                if (!nomItem(sortie).equals(objet)) continue;
                if (!etabli && !r.value().canCraftInDimensions(2, 2)) {
                    besoinEtabli = true;
                    continue;
                }
                if (consommer(r.value().getIngredients())) {
                    produit = sortie.copy();
                    break;
                }
            }
            if (produit.isEmpty()) break;
            faits += produit.getCount();
            ranger(produit);
        }
        return faits > 0 ? "fait" : besoinEtabli ? "il te faut un établi tout près" : "il te manque des matériaux";
    }

    /** Retire les ingrédients seulement s'ils sont tous là. */
    private boolean consommer(List<Ingredient> ingredients) {
        List<ItemStack> piles = new ArrayList<>();
        for (SimpleContainer c : pnj.poches()) {
            for (int i = 0; i < c.getContainerSize(); i++) if (!c.getItem(i).isEmpty()) piles.add(c.getItem(i));
        }
        int[] pris = new int[piles.size()];
        for (Ingredient ing : ingredients) {
            if (ing.isEmpty()) continue;
            boolean trouve = false;
            for (int i = 0; i < piles.size() && !trouve; i++) {
                if (piles.get(i).getCount() > pris[i] && ing.test(piles.get(i))) {
                    pris[i]++;
                    trouve = true;
                }
            }
            if (!trouve) return false;
        }
        for (int i = 0; i < piles.size(); i++) piles.get(i).shrink(pris[i]);
        return true;
    }

    private String cuire(ServerLevel monde, String objet, int n) {
        if (BlockPos.betweenClosedStream(pnj.blockPosition().offset(-5, -2, -5), pnj.blockPosition().offset(5, 2, 5))
                .noneMatch(p -> monde.getBlockState(p).is(Blocks.FURNACE))) return "il te faut un four tout près";
        if (travail++ < 200) return null; // le temps de la cuisson
        ItemStack brut = sortir(objet, Math.min(8, n));
        if (brut.isEmpty()) return "tu n'en as pas";
        var recette = monde.getRecipeManager().getRecipeFor(RecipeType.SMELTING, new SingleRecipeInput(brut), monde);
        ItemStack bois = recette.isPresent() ? prendreSi(s -> s.is(ItemTags.COALS) || s.is(ItemTags.LOGS_THAT_BURN), 1) : ItemStack.EMPTY;
        if (bois.isEmpty()) {
            ranger(brut);
            return recette.isPresent() ? "il te faut du combustible" : "ça ne se cuit pas";
        }
        ItemStack cuit = recette.get().value().getResultItem(monde.registryAccess()).copy();
        cuit.setCount(brut.getCount());
        ranger(cuit);
        return "fait";
    }

    // ---------- Sac ----------

    private static String nomItem(ItemStack s) {
        return s.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
    }

    private ItemStack sortir(String objet, int n) {
        return prendreSi(s -> nomItem(s).equals(objet), n);
    }

    private ItemStack prendreSi(Predicate<ItemStack> voulu, int n) {
        for (SimpleContainer c : pnj.poches()) {
            for (int i = 0; i < c.getContainerSize(); i++) {
                if (!c.getItem(i).isEmpty() && voulu.test(c.getItem(i))) return c.removeItem(i, n);
            }
        }
        return ItemStack.EMPTY;
    }

    private void ranger(ItemStack pile) {
        if (pile.isEmpty()) return;
        ItemStack reste = pnj.poches().get(0).addItem(pile);
        if (!reste.isEmpty()) pnj.spawnAtLocation(reste);
    }

    // ---------- Fichier ----------

    static Path fichier(MinecraftServer serveur, String cle) {
        return Cerveau.dossier(serveur).resolve(cle + ".esprit.txt");
    }

    private void charger() {
        if (charge || pnj.getServer() == null) return;
        charge = true;
        Path f = fichier(pnj.getServer(), Cerveau.cle(pnj));
        if (!Files.exists(f)) return;
        try {
            for (String ligne : Files.readAllLines(f)) {
                String[] c = ligne.split("\t", 3);
                if (c[0].equals("but") && c.length > 1) but = c[1];
                else if (c[0].equals("pose")) posesParElle.add(BlockPos.of(Long.parseLong(c[1])));
                else if (c[0].equals("tache")) {
                    String[] t = ligne.split("\t", -1);
                    tache = new Tache(t[1], Integer.parseInt(t[2]), UUID.fromString(t[3]), System.currentTimeMillis());
                    tache.cible = t[4];
                }
                else if (c[0].equals("pourmoi") && tache != null) tache.pourMoi = true;
                else if (c[0].equals("objectif")) {
                    String[] ob = ligne.split("\t", 4);
                    if (ob.length >= 4) {
                        objectifs.add(new Objectif(ob[3], Boolean.parseBoolean(ob[1]), Long.parseLong(ob[2])));
                    }
                }
                else if (c[0].equals("projet")) {
                    String[] pr = ligne.split("\t", -1);
                    if (pr.length >= 5) {
                        projet = new Projet(pr[4], 4);
                        projet.lieuMarque = Boolean.parseBoolean(pr[1]);
                        projet.ancre = BlockPos.of(Long.parseLong(pr[2]));
                        projet.blocsPoses = Integer.parseInt(pr[3]);
                        if (pr.length >= 6) projet.derniereEtape = pr[5];
                    }
                }
                else if (c.length == 3) memoire.add(new Souvenir(Long.parseLong(c[0]), Integer.parseInt(c[1]), c[2]));
            }
        } catch (IOException | RuntimeException e) {
            NpcLlama.LOG.warn("Mémoire illisible", e);
        }
    }

    private void sauver() {
        if (pnj.getServer() == null) return;
        List<String> lignes = new ArrayList<>();
        lignes.add("but\t" + but.replace('\n', ' '));
        posesParElle.forEach(p -> lignes.add("pose\t" + p.asLong()));
        if (tache != null) {
            lignes.add("tache\t" + tache.type + "\t" + tache.n + "\t" + tache.joueur + "\t"
                    + tache.cible.replace('\t', ' ').replace('\n', ' '));
            if (tache.pourMoi) lignes.add("pourmoi\t1");
        }
        for (Objectif ob : objectifs) {
            if (!ob.fait) {
                lignes.add("objectif\tfalse\t" + ob.creeLe + "\t" + ob.texte.replace('\t', ' ').replace('\n', ' '));
            }
        }
        if (projet != null) {
            lignes.add("projet\t" + projet.lieuMarque + "\t" + projet.ancre.asLong() + "\t" + projet.blocsPoses
                    + "\t" + projet.titre.replace('\t', ' ').replace('\n', ' ')
                    + "\t" + projet.derniereEtape.replace('\t', ' ').replace('\n', ' '));
        }
        memoire.forEach(s -> lignes.add(s.quand() + "\t" + s.poids() + "\t" + s.texte()));
        try {
            Path f = fichier(pnj.getServer(), Cerveau.cle(pnj));
            Files.createDirectories(f.getParent());
            Files.write(f, lignes);
        } catch (IOException e) {
            NpcLlama.LOG.warn("Mémoire non sauvegardée", e);
        }
    }

    void oublier() {
        annulerReflexion();
        tache = null;
        aRepondre = false;
        evenement = null;
        memoire.clear();
        objectifs.clear();
        cacheVecteurs.clear();
        actions.clear();
        posesParElle.clear();
        action = null;
        apprentissage.arreter();
        projet = null;
        cibleResolue = null;
        derniereCibleAller = null;
        blocsRates.clear();
        but = "";
        pensee = "";
    }

    static JsonObject json(String texte) {
        return JsonParser.parseString(texte.substring(texte.indexOf('{'), texte.lastIndexOf('}') + 1)).getAsJsonObject();
    }

    private static String chaine(JsonObject o, String cle) {
        return o.has(cle) && o.get(cle).isJsonPrimitive() ? o.get(cle).getAsString() : "";
    }

    private static double borne(double v) {
        return Math.max(0, Math.min(10, v));
    }
}
