package npcllama;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * Son esprit : des envies, une mémoire, un but à elle, et des gestes de base qu'elle combine librement.
 * Boucle : percevoir, se souvenir, décider, agir, constater le résultat, recommencer.
 */
final class Esprit extends Goal {
    /** Elle ne démolit ni ne vide ce que le joueur a construit. */
    private static final boolean RESPECTE_TES_CONSTRUCTIONS = true;
    private static final Set<String> INTERDITS = Set.of(
            "flint_and_steel", "fire_charge", "lava_bucket", "tnt", "end_crystal", "tnt_minecart");

    private record Souvenir(long quand, int poids, String texte) { }

    private final NpcEntity pnj;
    private final List<Souvenir> memoire = new ArrayList<>();
    private final Deque<JsonObject> actions = new ArrayDeque<>();
    private final List<String> resultats = new ArrayList<>();
    private final Set<BlockPos> posesParElle = new HashSet<>();
    private String but = "";
    private String pensee = "";
    private boolean charge;
    private boolean enReflexion;
    private CompletableFuture<HttpResponse<String>> requete;
    private int secondes;
    private int generation;
    private int nouveaux;
    private long prochainePensee = System.currentTimeMillis() + 20_000L;

    // Envies, de 0 à 10
    private double lien = 3, ennui = 3, peur = 0, curiosite = 6;
    private boolean nuit, pluie, joueurMal;

    private JsonObject action;
    private BlockPos origine = BlockPos.ZERO; // les coordonnées qu'elle donne partent d'ici
    private int temps;
    private int travail;

    Esprit(NpcEntity pnj) {
        this.pnj = pnj;
        setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    // ---------- Vie intérieure ----------

    /** Appelé une fois par seconde. */
    void battement() {
        if (pnj.getServer() == null) return;
        charger();
        if (++secondes % 20 == 0) diagnostiquer();
        if (!(pnj.level().getNearestPlayer(pnj, 64.0) instanceof ServerPlayer j) || j.isSpectator()) return;

        lien = borne(lien + (pnj.distanceToSqr(j) < 64 ? 0.01 : 0.03));
        ennui = borne(ennui + (actions.isEmpty() && action == null ? 0.05 : -0.1));
        curiosite = borne(curiosite + (pnj.getRandom().nextDouble() - 0.5) * 0.3);
        boolean danger = !pnj.level().getEntitiesOfClass(Mob.class, pnj.getBoundingBox().inflate(10),
                m -> m.isAlive() && m instanceof Enemy).isEmpty();
        peur = borne(peur + (danger ? 1.0 : -0.2));

        long heure = pnj.level().getDayTime() % 24000;
        boolean n = heure > 13000 && heure < 23000;
        if (n != nuit) vivre(n ? "La nuit est tombée." : "Le jour se lève.", 3);
        nuit = n;
        boolean p = pnj.level().isRaining();
        if (p && !pluie) vivre("Il s'est mis à pleuvoir.", 2);
        pluie = p;
        boolean mal = j.getHealth() <= 8;
        if (mal && !joueurMal) vivre(j.getGameProfile().getName() + " a failli mourir.", 7);
        joueurMal = mal;

        if (!enReflexion && actions.isEmpty() && action == null && pnj.disponible()
                && System.currentTimeMillis() >= prochainePensee) {
            penser(j);
        }
    }

    /** Écrit dans latest.log ce qui l'occupe : sert à trouver pourquoi elle se fige. */
    private void diagnostiquer() {
        NpcLlama.LOG.info("[etat] disponible={} reflechit={} gestes={} buts={} en {}", pnj.disponible(), enReflexion,
                actions.size() + (action == null ? 0 : 1), pnj.butsActifs(), pnj.blockPosition().toShortString());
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

    /** Le joueur lui parle : elle abandonne ce qu'elle faisait et repense. */
    void entendu(ServerPlayer j, String texte) {
        vivre(j.getGameProfile().getName() + " t'a dit : « " + texte + " »", 6);
        lien = 1;
        ennui = 0;
        generation++;
        actions.clear();
        action = null;
        enReflexion = false;
        if (requete != null) requete.cancel(true); // libère le modèle pour te répondre
        prochainePensee = System.currentTimeMillis() + 5_000L;
    }

    /** Partie fixe, placée en premier : le serveur la garde en cache au lieu de la relire à chaque fois. */
    private static final String CONSIGNES = """
            Tu vis dans ce monde Minecraft. Tu n'es pas une assistante : tu as tes goûts, tes humeurs et tes projets,
            qui durent d'un moment à l'autre. Tu peux préparer des surprises, poser une question sur ce que tu as vu,
            aider, bouder ou flâner. Pour fabriquer ou poser, il te faut les matériaux.
            Décide 1 à 4 gestes, dans l'ordre. Ne parle pas à chaque fois. Quand tu parles : 12 mots au plus.
            Gestes (positions x,y,z par rapport à toi) :
            {"a":"aller","x":0,"y":0,"z":0} ou {"a":"aller","vers":"joueur"}
            {"a":"casser","x":0,"y":0,"z":0}
            {"a":"poser","objet":"minecraft:id","x":0,"y":0,"z":0}
            {"a":"utiliser","objet":"minecraft:id ou vide","x":0,"y":0,"z":0}
            {"a":"fabriquer","objet":"minecraft:id","n":1}  {"a":"cuire","objet":"minecraft:id","n":1}
            {"a":"donner","objet":"minecraft:id","n":1}
            {"a":"deposer" ou "prendre","objet":"minecraft:id","n":1,"x":0,"y":0,"z":0}
            {"a":"attaquer","cible":"nom"}  {"a":"ecrire","texte":"...","x":0,"y":0,"z":0}
            {"a":"dire","texte":"..."}  {"a":"geste","nom":"saluer|rire|sauter|accroupir"}
            {"a":"attendre","s":10}  {"a":"retenir","texte":"..."}
            Réponds uniquement en JSON, très court : {"pensee":"10 mots","but":"8 mots","actions":[...]}
            """;

    private void penser(ServerPlayer j) {
        if (Cerveau.estOccupe(pnj.getUUID())) return; // le chat passe avant
        String situation = percevoir(j);
        String demande = "SOUVENIRS :\n" + rappeler(situation)
                + "\nBUT : " + (but.isEmpty() ? "aucun, à toi d'en trouver un" : but)
                + String.format(Locale.ROOT, "%nENVIES (0 à 10) : contact %.0f, ennui %.0f, peur %.0f, curiosité %.0f",
                        lien, ennui, peur, curiosite)
                + "\nPERCEPTION :\n" + situation
                + "\nDERNIERS RÉSULTATS : " + (resultats.isEmpty() ? "aucun" : String.join(" ; ", resultats));
        List<Llama.Message> messages = List.of(
                new Llama.Message("system", "Tu es " + pnj.getName().getString() + ".\n" + CONSIGNES),
                new Llama.Message("user", demande));
        enReflexion = true;
        int jeton = ++generation;
        MinecraftServer serveur = j.server;
        BlockPos ici = pnj.blockPosition();
        long debut = System.currentTimeMillis();
        requete = Llama.penser(Reglages.config, messages, 320);
        requete.whenComplete((reponse, erreur) -> serveur.execute(() -> {
            if (jeton != generation) return;
            enReflexion = false;
            prochainePensee = System.currentTimeMillis() + 3_000L + pnj.getRandom().nextInt(8_000);
            double secondes = (System.currentTimeMillis() - debut) / 1000.0;
            if (erreur != null) {
                NpcLlama.LOG.warn("[esprit] pas de réponse après {} s : {}", secondes, erreur.toString());
                return;
            }
            if (!pnj.isAlive()) return;
            String texte = "";
            try {
                texte = Llama.contenu(reponse);
                NpcLlama.LOG.info("[esprit] {} s : {}", secondes, texte.replaceAll("\\s+", " "));
                JsonObject o = json(texte);
                pensee = chaine(o, "pensee");
                but = chaine(o, "but");
                resultats.clear();
                origine = ici;
                for (JsonElement e : o.getAsJsonArray("actions")) {
                    if (actions.size() < 4) actions.add(e.getAsJsonObject());
                }
                sauver();
                if (nouveaux >= 25) reflechir(serveur);
            } catch (RuntimeException e) {
                NpcLlama.LOG.warn("[esprit] réponse illisible : {}", texte, e);
                resultats.add("ta dernière réponse n'était pas un JSON valide");
            }
        }));
    }

    /** De temps en temps, elle tire des conclusions de ce qu'elle a vécu : c'est ainsi qu'elle apprend tes goûts. */
    private void reflechir(MinecraftServer serveur) {
        nouveaux = 0;
        StringBuilder vecu = new StringBuilder();
        memoire.subList(Math.max(0, memoire.size() - 40), memoire.size()).forEach(s -> vecu.append("- ").append(s.texte()).append('\n'));
        Llama.demander(Reglages.config, List.of(new Llama.Message("user", "Voici ce que tu as vécu :\n" + vecu
                        + "\nQu'en retiens-tu ? Trois conclusions courtes (ses goûts, ce que tu ressens, tes projets), "
                        + "séparées par « ; ». N'invente rien.")), pnj.getName().getString(), 300, 0.4)
                .whenComplete((texte, erreur) -> serveur.execute(() -> {
                    if (erreur == null) vivre("Tu as compris : " + texte, 9);
                }));
    }

    private String rappeler(String situation) {
        Set<String> mots = new HashSet<>(Arrays.asList(situation.toLowerCase(Locale.ROOT).split("[^\\p{L}]+")));
        mots.removeIf(m -> m.length() < 4);
        int coupe = Math.max(0, memoire.size() - 15);
        List<Souvenir> choisis = new ArrayList<>(memoire.subList(0, coupe).stream()
                .sorted(Comparator.comparingDouble((Souvenir s) -> -(s.poids() * 2
                        + Arrays.stream(s.texte().toLowerCase(Locale.ROOT).split("[^\\p{L}]+")).filter(mots::contains).count())))
                .limit(10).toList());
        choisis.sort(Comparator.comparingLong(Souvenir::quand));
        choisis.addAll(memoire.subList(coupe, memoire.size()));
        StringBuilder s = new StringBuilder();
        for (Souvenir v : choisis) {
            long min = (System.currentTimeMillis() - v.quand()) / 60_000L;
            s.append("- (il y a ").append(min < 60 ? min + " min" : min / 60 + " h").append(") ").append(v.texte()).append('\n');
        }
        return s.length() == 0 ? "aucun, tu viens d'arriver\n" : s.toString();
    }

    private String percevoir(ServerPlayer j) {
        BlockPos moi = pnj.blockPosition();
        Map<Block, List<BlockPos>> vus = new LinkedHashMap<>();
        BlockPos.betweenClosedStream(moi.offset(-8, -3, -8), moi.offset(8, 5, 8)).map(BlockPos::immutable)
                .filter(p -> !pnj.level().getBlockState(p).isAir())
                .sorted(Comparator.comparingDouble(p -> p.distSqr(moi)))
                .forEach(p -> {
                    List<BlockPos> l = vus.computeIfAbsent(pnj.level().getBlockState(p).getBlock(), b -> new ArrayList<>());
                    if (l.size() < 3) l.add(p);
                });
        StringBuilder s = new StringBuilder(Vie.percevoir(j)).append("\nBlocs :");
        vus.entrySet().stream().limit(25).forEach(e -> {
            s.append(' ').append(BuiltInRegistries.BLOCK.getKey(e.getKey()).getPath());
            for (BlockPos p : e.getValue()) s.append(rel(p, moi));
        });
        s.append("\nÊtres :");
        pnj.level().getEntitiesOfClass(LivingEntity.class, pnj.getBoundingBox().inflate(16),
                        e -> e != pnj && e != j && e.isAlive()).stream().limit(10)
                .forEach(e -> s.append(' ').append(e.getName().getString()).append(rel(e.blockPosition(), moi)));
        s.append("\n").append(j.getGameProfile().getName()).append(" (le joueur) est en ").append(rel(j.blockPosition(), moi));
        s.append("\nDans ton sac : ").append(pnj.inventaire());
        return s.toString();
    }

    private static String rel(BlockPos p, BlockPos moi) {
        return "(" + (p.getX() - moi.getX()) + "," + (p.getY() - moi.getY()) + "," + (p.getZ() - moi.getZ()) + ")";
    }

    String pourPrompt() {
        charger();
        return (but.isEmpty() ? "" : "\nTon but à toi en ce moment : " + but)
                + (pensee.isEmpty() ? "" : "\nCe que tu avais en tête : " + pensee)
                + (memoire.isEmpty() ? "" : "\nCe que tu as vécu :\n" + rappeler(but));
    }

    boolean protege(BlockPos p) { return posesParElle.contains(p); }

    // ---------- Agir ----------

    @Override public boolean canUse() { return (action != null || !actions.isEmpty()) && pnj.disponible(); }

    @Override public boolean canContinueToUse() { return canUse(); }

    @Override public boolean requiresUpdateEveryTick() { return true; }

    @Override public void stop() { pnj.getNavigation().stop(); }

    @Override
    public void tick() {
        if (action == null) {
            action = actions.poll();
            temps = 0;
            travail = 0;
            if (action == null) return;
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
            NpcLlama.LOG.info("[esprit] {}", quoi);
            if (!fini.equals("fait")) pnj.getNavigation().stop();
            pnj.noterActivite(quoi);
            action = null;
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
        if (a.has("x")) {
            p = origine.offset(a.get("x").getAsInt(), a.get("y").getAsInt(), a.get("z").getAsInt());
            if (p.distSqr(origine) > 32 * 32) return "trop loin";
            double portee = geste.equals("aller") ? 1.8 : 4.5;
            if (pnj.getEyePosition().distanceToSqr(Vec3.atCenterOf(p)) > portee * portee
                    && pnj.position().distanceToSqr(Vec3.atBottomCenterOf(p)) > portee * portee) {
                if (temps % 20 == 1 && !pnj.marcherVers(p, 1.0, geste.equals("aller") ? 0 : 2) && temps > 100) {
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
                switch (chaine(a, "nom")) {
                    case "saluer" -> pnj.faire(NpcEntity.Geste.SALUER);
                    case "rire" -> pnj.faire(NpcEntity.Geste.RIRE);
                    case "sauter" -> pnj.getJumpControl().jump();
                    case "accroupir" -> pnj.setPose(temps < 30 ? Pose.CROUCHING : Pose.STANDING);
                    default -> { return "geste inconnu"; }
                }
                return temps >= 30 || !chaine(a, "nom").equals("accroupir") ? "fait" : null;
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
                if (etat.isAir()) return "il n'y a rien";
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

    private ItemStack prendreSi(java.util.function.Predicate<ItemStack> voulu, int n) {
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
        generation++;
        memoire.clear();
        actions.clear();
        posesParElle.clear();
        action = null;
        enReflexion = false;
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
