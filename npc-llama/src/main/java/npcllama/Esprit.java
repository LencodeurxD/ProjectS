package npcllama;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;
import java.nio.file.Files;
import java.nio.file.Path;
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

        Tache(String type, int n, UUID joueur, long debut) {
            this.type = type;
            this.n = n;
            this.joueur = joueur;
            this.debut = debut;
        }
    }

    private final NpcEntity pnj;
    private final List<Souvenir> memoire = new ArrayList<>();
    private final Deque<JsonObject> actions = new ArrayDeque<>();
    private final List<String> resultats = new ArrayList<>();
    private final Set<BlockPos> posesParElle = new HashSet<>();
    private static final class Projet {
        String titre;
        final int totalEtapes;
        BlockPos ancre = BlockPos.ZERO;
        Projet(String titre, int totalEtapes) {
            this.titre = titre;
            this.totalEtapes = Math.max(1, totalEtapes);
        }
    }
    private Projet projet;
    private JsonObject planAnticipe;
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
    private CompletableFuture<HttpResponse<String>> requete;
    private int secondes;
    private int generation;
    private int nouveaux;
    private long derniereParole;
    private long derniereLivraison;
    private boolean marqueurDemarrageLog;
    private long prochainePensee = System.currentTimeMillis() + 2_500L;

    private boolean nuit, pluie, joueurMal;

    private JsonObject action;
    private BlockPos origine = BlockPos.ZERO; // les coordonnées qu'elle donne partent d'ici
    private BlockPos cibleResolue;
    private BlockPos derniereCibleAller;
    private final Map<BlockPos, Long> blocsRates = new LinkedHashMap<>();
    private int temps;
    private int travail;

    Esprit(NpcEntity pnj) {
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
        if (!(pnj.level().getNearestPlayer(pnj, 64.0) instanceof ServerPlayer j) || j.isSpectator()) return;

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

        if (enReflexion) return;
        long maintenant = System.currentTimeMillis();
        // Réflexion en avance : prépare la suite pendant le dernier geste sans figer le corps.
        boolean bientotLibre = tache == null
                && actions.size() <= 1
                && planAnticipe == null
                && pnj.disponible();
        if (aRepondre) {
            penser(j);
        } else if (evenement != null) {
            if (evenementPresse || maintenant - derniereParole > 6_000L) penser(j);
        } else if (bientotLibre && maintenant >= prochainePensee) {
            penser(j);
        }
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
        if (memoire.size() > 400) { // on oublie d'abord le moins important et le plus vieux
            memoire.subList(0, 200).stream().min(Comparator.comparingInt(Souvenir::poids)).ifPresent(memoire::remove);
        }
        nouveaux++;
        sauver();
    }

    /** Le joueur lui parle : elle répond tout de suite, sans lâcher ce qu'elle est en train de faire. */
    void entendu(ServerPlayer j, String texte) {
        vivre(j.getGameProfile().getName() + " t'a dit : « " + texte + " »", 6);
        dernierMessage = texte;
        aRepondre = true;
        // Ouïe : si le joueur lui parle depuis hors de son champ de vision, elle tourne la tête vers lui.
        pnj.getLookControl().setLookAt(j.getEyePosition());
        if (Texte.stop(texte)) {
            actions.clear();
            action = null;
            projet = null;
            planAnticipe = null;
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
                + ". Dis-lui bonjour, avec un souvenir si vous en avez.", true);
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
            Tu joues à Minecraft. Tu n'es pas une assistante : tu as tes goûts, tes humeurs et tes envies.
            Tu as UN seul esprit : ce que tu dis et ce que tu fais viennent de la même décision.
            Parle comme un joueur dans le chat : français simple (québécois compris), tutoiement, 1 ou 2 phrases courtes,
            sans liste, sans emoji, sans décrire tes actions entre astérisques.
            N'affirme jamais avoir vu ou fait une chose absente de MAINTENANT ou de tes souvenirs.
            Tu as de vrais yeux (caméra vidéo continue depuis ta tête). Pour tourner la tête et regarder ailleurs, fais {"a": "geste", "nom": "regarder_autour"}.
            Ne dis JAMAIS que le joueur mange, est content ou a reçu de la nourriture si MAINTENANT ne dit pas qu'il mange ou que tu viens de lui donner un objet.
            Ne choisis JAMAIS "nourriture" de ta propre initiative si MAINTENANT indique que le joueur n'a PAS faim.

            Réponds en JSON :
            "pensee" : ce que tu te dis, en quelques mots.
            "dire" : ce que tu dis à voix haute, ou "" si tu n'as rien à dire. Réponds toujours au joueur s'il te parle.
            "tache" : une tâche longue que ton corps fera jusqu'au bout. Si tu dis que tu vas la faire, mets-la ici.
              "aucune" (on ne change rien, ta tâche en cours continue)
              "bois", "pierre", "terre" : en ramasser "n" et les lui apporter
              "nourriture" : en trouver et la lui donner
              "suivre" (UNIQUEMENT si le joueur demande explicitement « suis-moi » / « viens avec moi »), "venir" (le rejoindre une fois), "rester" (t'arrêter ici)
              "explorer" (partir devant), "montrer" (l'emmener voir "cible" : lac, arbre, fleur, coffre ou base)
              "attaquer" (la créature "cible"), "donner" (lui remettre "cible" de ton sac, ou "tout")
              "stop" (abandonner ta tâche en cours)
            "gestes" : seulement quand "tache" est "aucune" et qu'aucune tâche n'est en cours : 0 à 4 petites
            actions à toi, dans l'ordre (positions x,y,z par rapport à toi) :
              aller (vers = nom de bloc ou "joueur", ou x,y,z), casser (x,y,z), poser (objet,x,y,z),
              utiliser (objet,x,y,z), fabriquer (objet,n), cuire (objet,n), deposer ou prendre (objet,n,x,y,z),
              ecrire (texte,x,y,z), geste (nom = saluer, rire, sauter, sautiller, accroupir, sneak_approche ou regarder_autour), attendre (s), retenir (texte).
            Si ton sac et tes cadeaux affichent « rien », n'utilise JAMAIS "tache": "donner". Pour cueillir une fleur visible (ex: blue_orchid), fais {"a": "prendre", "objet": "blue_orchid"}.
            "projet" : nom court d'un projet à toi en plusieurs étapes (ex: "coin de fleurs", "explorer la colline", "préparer une surprise").
            Fais tes affaires dans le coin et passe revoir le joueur au lieu de le suivre par défaut.
            Quand personne ne te demande rien, poursuis ton projet ou inventes-en un nouveau sans répéter les mêmes compliments ni toujours parler.
            """;

    private static final List<String> TACHES = List.of("aucune", "bois", "pierre", "terre", "nourriture", "suivre",
            "venir", "rester", "explorer", "montrer", "attaquer", "donner", "stop");

    private static JsonObject type(String nom) {
        JsonObject o = new JsonObject();
        o.addProperty("type", nom);
        return o;
    }

    private static JsonObject choix(List<String> valeurs) {
        JsonObject o = type("string");
        JsonArray a = new JsonArray();
        valeurs.forEach(a::add);
        o.add("enum", a);
        return o;
    }

    private static JsonObject objet(JsonObject proprietes, String... requis) {
        JsonObject o = type("object");
        o.add("properties", proprietes);
        JsonArray r = new JsonArray();
        for (String s : requis) r.add(s);
        o.add("required", r);
        o.addProperty("additionalProperties", false);
        return o;
    }

    /** Le serveur force la réponse à suivre cette forme : plus de JSON illisible. */
    private static JsonObject schema() {
        JsonObject g = new JsonObject();
        g.add("a", choix(List.of("aller", "casser", "poser", "utiliser", "fabriquer", "cuire", "deposer",
                "prendre", "ecrire", "geste", "attendre", "retenir")));
        for (String c : List.of("vers", "objet", "nom", "texte")) g.add(c, type("string"));
        for (String c : List.of("x", "y", "z", "n", "s")) g.add(c, type("integer"));
        JsonObject gestes = type("array");
        gestes.add("items", objet(g, "a"));
        gestes.addProperty("maxItems", 4);

        JsonObject props = new JsonObject();
        props.add("pensee", type("string"));
        props.add("dire", type("string"));
        props.add("tache", choix(TACHES));
        props.add("n", type("integer"));
        props.add("cible", type("string"));
        props.add("projet", type("string"));
        props.add("gestes", gestes);
        return objet(props, "pensee", "dire", "tache");
    }

    private void penser(ServerPlayer j) {
        if (enReflexion) return;
        charger();
        boolean repond = aRepondre;
        boolean presse = evenementPresse;
        String nom = j.getGameProfile().getName();
        String raison = repond ? nom + " vient de te parler (dernière ligne de ton journal) : réponds-lui."
                : evenement != null ? "Il vient de se passer : " + evenement
                : "Personne ne te demande rien : que veux-tu faire maintenant ?";
        evenement = null;
        evenementPresse = false;

        Reglages.Perso perso = Reglages.persos.get(pnj.getPerso());
        String systeme = "Tu es " + pnj.getName().getString() + ". " + (perso == null ? "" : perso.description)
                + "\n" + CONSIGNES;
        // L'ordre compte : ce qui change le plus est à la fin, pour que le serveur réutilise le début.
        String demande = rappeler()
                + "\n=== MAINTENANT ===\n" + percevoir(j)
                + "\nTÂCHE EN COURS : " + (tache == null ? "aucune" : decrire(tache))
                + "\nPROJET EN COURS : " + (projet == null ? "aucun" : projet.titre + " (" + (actions.size() + (action == null ? 0 : 1)) + " étape(s) restante(s))")
                + "\nDERNIERS GESTES : " + (resultats.isEmpty() ? "aucun" : String.join(" ; ", resultats))
                + "\nTON ENVIE DU MOMENT : " + (but.isEmpty() ? "à trouver" : but)
                + "\n" + raison;
        List<Llama.Message> messages = List.of(
                new Llama.Message("system", systeme),
                new Llama.Message("user", demande));

        enReflexion = true;
        int jeton = ++generation;
        MinecraftServer serveur = j.server;
        BlockPos ici = pnj.blockPosition();
        long debut = System.currentTimeMillis();
        if (repond) j.displayClientMessage(Component.literal(Texte.tapent(List.of(pnj.getName().getString()))), true);
        requete = Llama.penser(Reglages.config, messages, 350, SLOT,
                Reglages.config.parser_json_strict ? schema() : null);
        requete.whenComplete((reponse, erreur) -> serveur.execute(() -> {
            if (jeton != generation) return;
            enReflexion = false;
            prochainePensee = System.currentTimeMillis() + (aUnGeste() ? 4_000L : 6_000L);
            double duree = (System.currentTimeMillis() - debut) / 1000.0;
            if (!pnj.isAlive()) return;
            String texte = "";
            try {
                if (erreur != null) throw new IllegalStateException(erreur.toString());
                texte = Llama.contenu(reponse);
                NpcLlama.LOG.info("[cerveau] {} s : {}", duree, texte.replaceAll("\\s+", " "));
                decider(serveur, j, ici, json(texte), repond, presse);
                if (repond) aRepondre = false;
                if (nouveaux >= 25) reflechir(serveur);
            } catch (RuntimeException e) {
                NpcLlama.LOG.warn("[cerveau] pas de réponse utilisable après {} s : {}", duree, texte, e);
                if (repond) {
                    aRepondre = false;
                    j.sendSystemMessage(Component.literal(pnj.getName().getString()
                            + " n'arrive pas à répondre (vérifie que llama-server tourne)."));
                }
            }
        }));
    }

    /** Applique la décision : la parole, puis la tâche ou les gestes. */
    private void decider(MinecraftServer serveur, ServerPlayer j, BlockPos ici, JsonObject o, boolean repond, boolean presse) {
        pensee = chaine(o, "pensee");
        String dire = Llama.nettoyer(chaine(o, "dire"), pnj.getName().getString());
        if (dire.equalsIgnoreCase("SILENCE")) dire = "";
        long maintenant = System.currentTimeMillis();
        // Sans qu'on lui parle, elle ne monologue pas, ne radote pas et n'invente pas que le joueur mange.
        if (!dire.isEmpty() && !repond && hallucineNourriture(dire, j, maintenant)) {
            NpcLlama.LOG.info("[filtre] phrase hallucinée bloquée : « {} »", dire);
            dire = "";
        }
        if (!dire.isEmpty() && !repond
                && ((!presse && maintenant - derniereParole < 35_000L) || Texte.estRepetition(dire, dernieresPhrases()) || repetitionMotsCles(dire))) {
            dire = "";
        }
        if (!dire.isEmpty()) {
            Cerveau.direDirect(serveur, pnj, j, dire);
            derniereParole = maintenant;
            vivre("Tu as dit : « " + dire + " »", 3);
        }

        String quoi = chaine(o, "tache").toLowerCase(Locale.ROOT);
        String cible = chaine(o, "cible");
        int n = 0;
        try {
            if (o.has("n")) n = o.get("n").getAsInt();
        } catch (RuntimeException ignore) { }
        boolean tacheAppliquee = false;
        if (!quoi.isEmpty() && !quoi.equals("aucune")) {
            tacheAppliquee = commencer(j, quoi, n, cible, repond);
        }

        // Si une tâche démarre/tourne, gestes[] serait ignoré : on joue quand même le geste expressif (double crouch, saut, sneak, regard).
        boolean gesteDeclare = false;
        if (o.has("gestes") && o.get("gestes").isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray("gestes")) {
                if (e.isJsonObject() && "geste".equals(chaine(e.getAsJsonObject(), "a"))) {
                    gesteDeclare = true;
                    if ((tache != null || tacheAppliquee) && jouerGesteExpressif(j, chaine(e.getAsJsonObject(), "nom"))) {
                        break;
                    }
                }
            }
        }
        // Salut naturel (double crouch) quand elle répond à un bonjour proche sans autre geste prévu.
        if (!gesteDeclare && repond && !dire.isEmpty() && pnj.distanceToSqr(j) <= 12.0 * 12.0) {
            String m = dire.toLowerCase(Locale.ROOT);
            if (m.contains("salut") || m.contains("bonjour") || m.contains("coucou") || m.startsWith("yo") || m.contains("allô") || m.contains("hey")) {
                pnj.lancerGeste(NpcEntity.Geste.SALUER, j, 22);
            }
        }

        // Si la tâche a été refusée (ex: nourriture alors que joueur repu, ou suivre sans demande),
        // on conserve gestes[] pour que le PNJ agisse au lieu de rester figé !
        if (tache == null && !tacheAppliquee && o.has("gestes") && o.get("gestes").isJsonArray()) {
            if (repond) { // il lui parle : la nouvelle décision remplace les anciens gestes
                actions.clear();
                action = null;
                planAnticipe = null;
            }
            if (actions.isEmpty() && action == null) {
                resultats.clear();
                origine = ici;
                for (JsonElement e : o.getAsJsonArray("gestes")) {
                    if (actions.size() < 4 && e.isJsonObject()) actions.add(e.getAsJsonObject());
                }
                if (!actions.isEmpty()) {
                    but = pensee;
                    String nomProjet = chaine(o, "projet");
                    if (!nomProjet.isBlank()) {
                        projet = new Projet(nomProjet, actions.size());
                        projet.ancre = ici;
                    }
                }
            } else if (!repond && o.has("gestes") && o.get("gestes").isJsonArray()) {
                // Réflexion en avance : garde la suite prête sans interrompre le geste actuel.
                planAnticipe = o;
            }
        }
        sauver();
    }

    private boolean jouerGesteExpressif(ServerPlayer j, String nom) {
        if (nom == null || nom.isBlank()) return false;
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
        boolean longue = List.of("bois", "pierre", "terre", "nourriture", "attaquer").contains(quoi);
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
            case "bois", "pierre", "terre", "nourriture", "attaquer" -> {
                if (n <= 0) {
                    Matcher m = NOMBRE.matcher(repond ? dernierMessage : "");
                    n = m.find() ? Integer.parseInt(m.group(1)) : 8;
                }
                tache = new Tache(quoi, Math.min(64, n), j.getUUID(), System.currentTimeMillis());
                tache.cible = cible;
                pnj.abandonner();
                vivre("Tu as promis : " + decrire(tache) + ".", 7);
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
            case "explorer" -> pnj.explorer(j);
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
            case "pierre" -> s -> s.is(Items.COBBLESTONE) || s.is(Items.COBBLED_DEEPSLATE) || s.is(Items.STONE);
            default -> s -> s.is(Items.DIRT) || s.is(Items.GRASS_BLOCK);
        };
    }

    private boolean ramasse(String type) {
        return type.equals("bois") || type.equals("pierre") || type.equals("terre");
    }

    private String decrire(Tache t) {
        String quoi = switch (t.type) {
            case "bois" -> "lui apporter " + t.n + " bûches";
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
        if (System.currentTimeMillis() - t.debut > 600_000L) {
            echouer("tu n'as pas réussi en 10 minutes : " + decrire(t));
            return;
        }
        if (ramasse(t.type)) {
            Predicate<ItemStack> voulu = materiau(t.type);
            int compte = pnj.compter(voulu);
            if (compte >= t.n) {
                livrer(j, t, voulu);
                return;
            }
            if (pnj.corpsOccupe() || pnj.faitGeste()) return;
            if (!t.type.equals("bois") && pnj.distanceToSqr(j) > 24 * 24) { // on mine près de lui
                pnj.rejoindre(j);
                return;
            }
            if (t.lancee) t.echecs = compte > t.dernierCompte ? 0 : t.echecs + 1;
            t.dernierCompte = compte;
            if (t.echecs >= 3) {
                echouer("tu ne trouves plus de quoi " + decrire(t));
                return;
            }
            if (t.echecs > 0 && t.lancee) { // rien ici : elle va voir plus loin sans attendre le joueur à 15 blocs
                t.lancee = false;
                pnj.explorerPourTache(j);
                return;
            }
            t.lancee = true;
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
        String quoi = donnes + " " + (t.type.equals("bois") ? "bûches" : t.type.equals("pierre") ? "pierres" : "blocs de terre");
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
                .append("\n").append(FluxVision.description());
        int faim = j.getFoodData().getFoodLevel();
        s.append("\nÉtat réel du joueur : faim=").append(faim).append("/20 (")
                .append(faim >= 16 ? "n'a PAS faim" : faim <= 8 ? "a vraiment faim" : "faim normale").append("), ")
                .append(j.isUsingItem() ? "utilise/mange un objet en ce moment" : "NE MANGE PAS en ce moment");
        s.append("\nDans ton sac et tes cadeaux : ").append(pnj.inventaire());
        return s.toString();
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

    private ServerPlayer joueurTropLoin() {
        if (tache != null || aUnGeste()
                || !(pnj.level().getNearestPlayer(pnj, 64.0) instanceof ServerPlayer j) || j.isSpectator()) {
            suitDeLoin = false;
            return null;
        }
        double d = pnj.distanceToSqr(j);
        if (d > 14 * 14) suitDeLoin = true;
        else if (d < 5 * 5) suitDeLoin = false;
        return suitDeLoin ? j : null;
    }

    @Override public boolean canUse() { return pnj.disponible() && (aUnGeste() || joueurTropLoin() != null); }

    @Override public boolean canContinueToUse() { return canUse(); }

    @Override public boolean requiresUpdateEveryTick() { return true; }

    @Override public void stop() { pnj.getNavigation().stop(); }

    @Override
    public void tick() {
        if (action == null) {
            action = actions.poll();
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
            NpcLlama.LOG.info("[cerveau] {}", quoi);
            if (!fini.equals("fait")) pnj.getNavigation().stop();
            pnj.noterActivite(quoi);
            action = null;
            cibleResolue = null;
            if (actions.isEmpty()) { // gestes finis : enchaîne immédiatement sur le plan anticipé
                if (planAnticipe != null && pnj.level().getNearestPlayer(pnj, 64.0) instanceof ServerPlayer j && j.server != null) {
                    JsonObject pret = planAnticipe;
                    planAnticipe = null;
                    decider(j.server, j, pnj.blockPosition(), pret, false, false);
                } else {
                    prochainePensee = Math.min(prochainePensee, System.currentTimeMillis() + 1_500L);
                }
            }
        }
    }

    /** Retourne null tant que le geste est en cours, sinon son résultat. */
    private String executer(JsonObject a) {
        ServerLevel monde = (ServerLevel) pnj.level();
        ServerPlayer j = pnj.level().getNearestPlayer(pnj, 64.0) instanceof ServerPlayer s ? s : null;
        String geste = chaine(a, "a");
        String objet = chaine(a, "objet");
        if (!objet.isEmpty() && !objet.contains(":") && !objet.equals("vide")) objet = "minecraft:" + objet;
        int n = a.has("n") ? Math.max(1, Math.min(64, a.get("n").getAsInt())) : 1;

        BlockPos p = null;
        String vers = chaine(a, "vers");
        boolean versBloc = !vers.isEmpty() && !vers.equalsIgnoreCase("joueur");
        if (geste.equals("aller") && versBloc) {
            Matcher coord = Pattern.compile("^\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*$").matcher(vers);
            if (coord.matches()) {
                p = origine.offset(Integer.parseInt(coord.group(1)), Integer.parseInt(coord.group(2)), Integer.parseInt(coord.group(3)));
                if (p.distSqr(origine) > 32 * 32) return "trop loin";
                derniereCibleAller = p.immutable();
            } else {
                if (cibleResolue == null || monde.getBlockState(cibleResolue).isAir() || estRate(cibleResolue)) {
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
            if (p.distSqr(origine) > 32 * 32) return "trop loin";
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
                if (pnj.distanceToSqr(j) <= 9) return "fait";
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
                        case "sneak", "sneak_approche" -> pnj.lancerGeste(NpcEntity.Geste.SNEAK_APPROCHE, j, 44);
                        case "accroupir" -> pnj.setPose(Pose.CROUCHING);
                        default -> { return "geste inconnu"; }
                    }
                }
                if (nomGeste.equals("accroupir")) {
                    if (temps < 30) return null;
                    pnj.setPose(Pose.STANDING);
                    return "fait";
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
        actions.clear();
        posesParElle.clear();
        action = null;
        projet = null;
        planAnticipe = null;
        cibleResolue = null;
        derniereCibleAller = null;
        blocsRates.clear();
        but = "";
        pensee = "";
    }

    private static JsonObject json(String texte) {
        return JsonParser.parseString(texte.substring(texte.indexOf('{'), texte.lastIndexOf('}') + 1)).getAsJsonObject();
    }

    private static String chaine(JsonObject o, String cle) {
        return o.has(cle) && o.get(cle).isJsonPrimitive() ? o.get(cle).getAsString() : "";
    }

    private static double borne(double v) {
        return Math.max(0, Math.min(10, v));
    }
}
