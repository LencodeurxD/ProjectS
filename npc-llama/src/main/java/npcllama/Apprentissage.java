package npcllama;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Elle apprend par essais. Aucune recette ici : on lui donne un but, ce qu'elle voit et ce que
 * ses essais ont donné ; elle choisit ses gestes et garde ses leçons dans un carnet.
 */
final class Apprentissage {
    private static final int SLOT = 2;
    private static final int ESSAIS_AVANT_QUESTION = 3;
    private static final int ESSAIS_MAX = 15;
    private static final List<String> GESTES = List.of("aller", "casser", "poser", "prendre", "fabriquer",
            "cuire", "attaquer", "utiliser", "deposer", "donner");

    private final Esprit esprit;
    private final NpcEntity pnj;

    private String but;
    private String genre = "";
    private UUID joueur;
    private final List<String> journal = new ArrayList<>();
    private CompletableFuture<String> requete;
    private BlockPos origine = BlockPos.ZERO;   // les x y z du plan demandé partent d'ici
    private boolean anticipe;                   // plan demandé pendant son dernier geste
    private boolean enExecution;
    private boolean dernierRate;
    private boolean questionPosee;
    private boolean attendReponse;
    private boolean reponseRecue;
    private Map<String, Integer> sacAvant = Map.of();
    private int essais;
    private int pannes;

    Apprentissage(Esprit esprit, NpcEntity pnj) {
        this.esprit = esprit;
        this.pnj = pnj;
    }

    boolean actif() { return but != null; }

    String resume() { return "tu essaies par toi-même : " + but; }

    /** Un nouveau but. Si c'est le même (ou la réponse à sa question), elle garde ce qu'elle a appris. */
    void commencer(ServerPlayer j, String nouveauGenre, String texte) {
        if (actif() && (reponseRecue || genre.equals(nouveauGenre))) return;
        arreter();
        pnj.abandonner();
        genre = nouveauGenre;
        but = texte;
        joueur = j.getUUID();
        essais = 0;
        pannes = 0;
        journal.clear();
        NpcLlama.LOG.info("[apprend] but : {}", but);
    }

    void arreter() {
        if (requete != null) requete.cancel(true);
        requete = null;
        if (but != null) esprit.viderGestes();
        but = null;
        enExecution = false;
        anticipe = false;
        questionPosee = false;
        attendReponse = false;
        reponseRecue = false;
    }

    /** Appelé environ une fois par seconde. */
    void battement(ServerPlayer j) {
        if (but == null) return;
        if (!j.getUUID().equals(joueur)) return;
        if (enExecution) {
            if (esprit.gestesRestants()) return;
            enExecution = false;
            essais++;
            if (anticipe && dernierRate) annulerRequete(); // le plan préparé ne vaut plus rien
        }
        if (essais >= ESSAIS_MAX) {
            terminer(j, false);
            return;
        }
        if (requete == null) {
            demander(j, null);
        } else if (requete.isDone()) {
            appliquer(j);
        }
    }

    /** Fin d'un geste. Retourne false si la suite du plan ne sert plus à rien. */
    boolean resultat(JsonObject geste, String fini) {
        if (but == null || !enExecution) return true;
        Map<String, Integer> apres = sac();
        String a = chaine(geste, "a");
        String ligne = decrire(geste) + " -> " + fini;
        if (!a.equals("aller")) ligne += " (" + difference(sacAvant, apres) + ")";
        sacAvant = apres;
        noter(ligne);
        NpcLlama.LOG.info("[apprend] {}", ligne);
        dernierRate = !fini.equals("fait");
        return !dernierRate;
    }

    /** Elle commence son dernier geste : elle réfléchit déjà à la suite. */
    void prevoir(JsonObject enCours) {
        if (but == null || !enExecution || requete != null) return;
        ServerPlayer j = pnj.getServer().getPlayerList().getPlayer(joueur);
        if (j != null) demander(j, enCours);
    }

    void entendu(ServerPlayer j, String texte) {
        if (but == null) return;
        String nom = j.getGameProfile().getName();
        noter(nom + " te dit : « " + texte + " »");
        reponseRecue = attendReponse; // sa réponse ne doit pas faire repartir le but à zéro
        if (attendReponse) {
            retenir("savoirs", "Pour « " + genre + " », " + nom + " m'a expliqué : " + texte, 30);
            attendReponse = false;
        }
        annulerRequete(); // le plan en préparation ne connaît pas ce message
    }

    /** Elle a vu un joueur casser un bloc : elle retient avec quoi. */
    void regarder(ServerPlayer j, BlockPos pos, BlockState etat) {
        int dy = pos.getY() - j.getBlockY();
        String ou = dy < 0 ? "sous ses pieds" : dy > 1 ? "au-dessus de sa tête" : "à sa hauteur";
        ItemStack main = j.getMainHandItem();
        String outil = main.isEmpty() ? "sa main" : nomObjet(main);
        String bloc = nomBloc(etat);
        retenir("vu", j.getGameProfile().getName() + " a cassé " + bloc + " avec " + outil, 20);
        if (actif()) noter("tu as vu " + j.getGameProfile().getName() + " casser " + bloc + " " + ou);
    }

    // ---------- Réfléchir ----------

    private void demander(ServerPlayer j, JsonObject enCours) {
        origine = pnj.blockPosition().immutable();
        Reglages.Perso perso = Reglages.persos.get(pnj.getPerso());
        String nom = pnj.getName().getString();
        String systeme = "Tu es " + nom + ". " + (perso == null ? "" : perso.description) + "\n" + """
                Tu joues à Minecraft comme une vraie joueuse. Tu as un but. Personne ne te donne la méthode :
                trouve-la avec ce que tu sais du jeu, ce que tu vois, ce que tes essais ont donné et ton carnet.
                Ton corps sait faire : aller, casser, poser, prendre, fabriquer, cuire, attaquer, utiliser, deposer, donner.
                Au plus 4 gestes, dans l'ordre.
                x, y, z : position d'un bloc par rapport à toi maintenant (x vers l'est, y vers le haut, z vers le sud ;
                (0,-1,0) est le bloc sous tes pieds). objet : nom du jeu en anglais (oak_planks). vers : nom d'un bloc
                visible. cible : nom d'une créature. n : quantité. Tu ne vois pas à travers les blocs.
                Si un essai n'a rien donné, change d'approche.
                etat : essayer, reussi (seulement si ton sac ou ce que tu vois le prouve), abandonner.
                lecon : une phrase à retenir pour toujours, seulement si tes essais viennent de te l'apprendre, sinon "".
                question : à poser au joueur seulement si tu es vraiment bloquée, sinon "".
                dire : ce que tu écris dans le chat, souvent "".
                Réponds en JSON.""";
        String demande = "TON BUT : " + but
                + "\nTON CARNET : " + liste(lire("savoirs"))
                + "\nCE QUE TU AS VU FAIRE : " + liste(lire("vu"))
                + "\nTES ESSAIS (positions d'alors) : " + (journal.isEmpty() ? "aucun" : "\n" + String.join("\n", journal))
                + "\nDANS TON SAC : " + dire(sac())
                + "\nTA VIE : " + Math.round(pnj.getHealth()) + "/20"
                + "\nAUTOUR DE TOI : " + voir(origine)
                + "\n" + j.getGameProfile().getName() + " tient : "
                + (j.getMainHandItem().isEmpty() ? "rien" : nomObjet(j.getMainHandItem()))
                + (enCours == null ? "" : "\nTU ES EN TRAIN DE : " + decrire(enCours) + " (suppose que ça va réussir)");
        anticipe = enCours != null;
        requete = Llama.penserEnDirect(Reglages.config, List.of(new Llama.Message("system", systeme),
                new Llama.Message("user", demande)), 350, SLOT, schema(), texte -> { });
    }

    private void appliquer(ServerPlayer j) {
        boolean prepare = anticipe;
        JsonObject o;
        try {
            o = Esprit.json(requete.join());
        } catch (RuntimeException e) {
            requete = null;
            NpcLlama.LOG.warn("[apprend] réponse inutilisable", e);
            if (++pannes >= 3) arreter();
            return;
        }
        requete = null;
        anticipe = false;
        pannes = 0;
        String etat = chaine(o, "etat");
        JsonArray gestes = o.has("gestes") && o.get("gestes").isJsonArray() ? o.getAsJsonArray("gestes") : new JsonArray();
        // Un plan préparé d'avance ne peut pas juger le résultat : elle regarde d'abord.
        if (prepare && (!etat.equals("essayer") || gestes.isEmpty())) return;
        reponseRecue = false;

        String lecon = chaine(o, "lecon").trim();
        if (!lecon.isEmpty()) retenir("savoirs", lecon, 30);

        String question = chaine(o, "question").trim();
        if (!question.isEmpty() && !questionPosee && essais >= ESSAIS_AVANT_QUESTION) {
            Cerveau.direDirect(pnj.getServer(), pnj, j, question);
            noter("tu as demandé : « " + question + " »");
            questionPosee = true;
            attendReponse = true; // elle continue d'essayer en attendant
        } else {
            Cerveau.direDirect(pnj.getServer(), pnj, j, chaine(o, "dire"));
        }

        if (etat.equals("reussi") || etat.equals("abandonner")) {
            terminer(j, etat.equals("reussi"));
            return;
        }
        List<JsonObject> plan = new ArrayList<>();
        for (JsonElement e : gestes) {
            if (plan.size() >= 4 || !e.isJsonObject()) continue;
            JsonObject g = e.getAsJsonObject();
            if (g.has("x") && g.has("y") && g.has("z")) {
                BlockPos p = origine.offset(g.get("x").getAsInt(), g.get("y").getAsInt(), g.get("z").getAsInt());
                g.addProperty("_bloc", nomBloc(pnj.level().getBlockState(p)));
            }
            plan.add(g);
        }
        if (plan.isEmpty()) {
            essais++;
            noter("tu n'as proposé aucun geste");
            return;
        }
        sacAvant = sac();
        dernierRate = false;
        enExecution = true;
        esprit.lancerPlan(plan, origine);
    }

    private void terminer(ServerPlayer j, boolean reussi) {
        String quoi = but;
        NpcLlama.LOG.info("[apprend] {} : {}", reussi ? "réussi" : "abandon", quoi);
        arreter();
        esprit.evenement((reussi ? "Tu as réussi : " : "Tu n'y arrives pas pour le moment : ") + quoi, true);
    }

    private void annulerRequete() {
        if (requete != null) requete.cancel(true);
        requete = null;
        anticipe = false;
    }

    private static JsonObject schema() {
        JsonObject g = new JsonObject();
        g.add("a", Esprit.choix(GESTES));
        for (String c : List.of("vers", "objet", "cible")) g.add(c, Esprit.type("string"));
        for (String c : List.of("x", "y", "z", "n")) g.add(c, Esprit.type("integer"));
        JsonObject gestes = Esprit.type("array");
        gestes.add("items", Esprit.objet(g, "a"));
        gestes.addProperty("maxItems", 4);
        JsonObject p = new JsonObject();
        p.add("etat", Esprit.choix(List.of("essayer", "reussi", "abandonner")));
        p.add("gestes", gestes);
        p.add("lecon", Esprit.type("string"));
        p.add("question", Esprit.type("string"));
        p.add("dire", Esprit.type("string"));
        return Esprit.objet(p, "etat", "gestes", "lecon", "question", "dire");
    }

    // ---------- Voir ----------

    private String voir(BlockPos moi) {
        ServerLevel monde = (ServerLevel) pnj.level();
        Map<String, BlockPos> proches = new HashMap<>();
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-10, -4, -10), moi.offset(10, 8, 10))) {
            BlockState etat = monde.getBlockState(p);
            if (etat.isAir()) continue;
            String id = nomBloc(etat);
            BlockPos deja = proches.get(id);
            if (deja != null && deja.distSqr(moi) <= p.distSqr(moi)) continue;
            if (visible(monde, p)) proches.put(id, p.immutable());
        }
        String blocs = proches.entrySet().stream()
                .sorted(Comparator.comparingDouble(e -> e.getValue().distSqr(moi)))
                .limit(20)
                .map(e -> e.getKey() + " " + relatif(e.getValue().subtract(moi)))
                .collect(Collectors.joining(", "));

        StringBuilder colle = new StringBuilder("sous tes pieds ").append(nomBloc(monde.getBlockState(moi.below())));
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos cote = moi.relative(d);
            colle.append(" ; ").append(d.getName()).append(" : ").append(nomBloc(monde.getBlockState(cote)))
                    .append(" (tête ").append(nomBloc(monde.getBlockState(cote.above()))).append(")");
        }

        String betes = monde.getEntitiesOfClass(Mob.class, pnj.getBoundingBox().inflate(12),
                        m -> !(m instanceof NpcEntity) && pnj.hasLineOfSight(m))
                .stream().limit(6).map(m -> m.getName().getString()).collect(Collectors.joining(", "));

        return "tu vois " + blocs + "\nCollé à toi : " + colle
                + (betes.isEmpty() ? "" : "\nCréatures : " + betes);
    }

    /** Vraie ligne de vue : rien à travers les murs ni le sol. */
    private boolean visible(ServerLevel monde, BlockPos p) {
        boolean expose = false;
        for (Direction d : Direction.values()) {
            if (!monde.getBlockState(p.relative(d)).canOcclude()) { expose = true; break; }
        }
        if (!expose) return false;
        BlockHitResult hit = monde.clip(new ClipContext(pnj.getEyePosition(), Vec3.atCenterOf(p),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, pnj));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(p);
    }

    // ---------- Sac et carnet ----------

    private Map<String, Integer> sac() {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (var poche : pnj.poches()) {
            for (int i = 0; i < poche.getContainerSize(); i++) {
                ItemStack pile = poche.getItem(i);
                if (!pile.isEmpty()) m.merge(nomObjet(pile), pile.getCount(), Integer::sum);
            }
        }
        return m;
    }

    private static String difference(Map<String, Integer> avant, Map<String, Integer> apres) {
        StringBuilder s = new StringBuilder();
        apres.forEach((nom, n) -> {
            int d = n - avant.getOrDefault(nom, 0);
            if (d > 0) s.append("+").append(d).append(" ").append(nom).append(" ");
        });
        return s.length() == 0 ? "rien de nouveau dans ton sac" : s.toString().trim();
    }

    /** Le carnet est dans le dossier config : elle le garde même dans un nouveau monde. */
    private Path fichier(String sorte) {
        return FabricLoader.getInstance().getConfigDir().resolve("npc-llama").resolve("carnet")
                .resolve(pnj.getPerso() + "." + sorte + ".txt");
    }

    private List<String> lire(String sorte) {
        try {
            Path f = fichier(sorte);
            return Files.exists(f) ? new ArrayList<>(Files.readAllLines(f)) : new ArrayList<>();
        } catch (IOException e) {
            NpcLlama.LOG.warn("Carnet illisible", e);
            return new ArrayList<>();
        }
    }

    private void retenir(String sorte, String ligne, int max) {
        String propre = ligne.replace('\n', ' ').trim();
        List<String> lignes = lire(sorte);
        if (lignes.contains(propre)) return;
        lignes.add(propre);
        while (lignes.size() > max) lignes.remove(0);
        try {
            Files.createDirectories(fichier(sorte).getParent());
            Files.write(fichier(sorte), lignes);
        } catch (IOException e) {
            NpcLlama.LOG.warn("Carnet non sauvegardé", e);
        }
    }

    // ---------- Petits outils ----------

    private void noter(String ligne) {
        journal.add(ligne);
        while (journal.size() > 12) journal.remove(0);
    }

    private static String decrire(JsonObject g) {
        StringBuilder s = new StringBuilder(chaine(g, "a"));
        for (String c : List.of("_bloc", "vers", "objet", "cible")) {
            if (!chaine(g, c).isEmpty()) s.append(" ").append(chaine(g, c));
        }
        if (g.has("x")) s.append(" (").append(chaine(g, "x")).append(",").append(chaine(g, "y"))
                .append(",").append(chaine(g, "z")).append(")");
        return s.toString();
    }

    private static String chaine(JsonObject o, String cle) {
        return o.has(cle) && o.get(cle).isJsonPrimitive() ? o.get(cle).getAsString() : "";
    }

    private static String relatif(BlockPos p) {
        return "(" + p.getX() + "," + p.getY() + "," + p.getZ() + ")";
    }

    private static String nomBloc(BlockState etat) {
        return BuiltInRegistries.BLOCK.getKey(etat.getBlock()).getPath();
    }

    private static String nomObjet(ItemStack pile) {
        return BuiltInRegistries.ITEM.getKey(pile.getItem()).getPath();
    }

    private static String liste(List<String> l) {
        return l.isEmpty() ? "(vide)" : "\n- " + String.join("\n- ", l);
    }

    private static String dire(Map<String, Integer> m) {
        return m.isEmpty() ? "rien" : m.entrySet().stream()
                .map(e -> e.getValue() + " " + e.getKey()).collect(Collectors.joining(", "));
    }
}
