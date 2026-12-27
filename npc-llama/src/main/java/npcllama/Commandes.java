package npcllama;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.Comparator;
import java.util.function.BiConsumer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

public final class Commandes {
    public static void enregistrer(CommandDispatcher<CommandSourceStack> d) {
        d.register(Commands.literal("pnj")
                .requires(s -> s.hasPermission(2) || !s.getServer().isDedicatedServer())
                .then(Commands.literal("creer").then(Commands.literal("tous").executes(Commandes::creerTous)))
                .then(avecNom("creer", Commandes::creer))
                .then(avecNom("retirer", c -> agir(c, (pnj, j) -> {
                    Cerveau.retirer(pnj);
                    pnj.lacherSac();
                    pnj.discard();
                })))
                .then(avecNom("suivre", c -> agir(c, (pnj, j) -> pnj.suivre(j.getUUID()))))
                .then(avecNom("rester", c -> agir(c, (pnj, j) -> pnj.rester())))
                .then(avecNom("oublier", c -> agir(c, (pnj, j) -> Cerveau.oublier(j.server, pnj))))
                .then(avecNom("ou", c -> agir(c, (pnj, j) -> j.sendSystemMessage(Component.literal(pnj.resumeOrientationPourCommande(j))))))
                .then(Commands.literal("loc")
                        .then(Commands.literal("on").executes(c -> {
                            Cerveau.locatorBarActif = true;
                            return dire(c, "Locator Bar activée.");
                        }))
                        .then(Commands.literal("off").executes(c -> {
                            Cerveau.locatorBarActif = false;
                            return dire(c, "Locator Bar masquée.");
                        })))
                .then(Commands.literal("duo")
                        .then(Commands.literal("on").executes(c -> {
                            Reglages.config.discussion_entre_pnj = true;
                            return sauver(c, "Discussions simultanées entre PNJ activées.");
                        }))
                        .then(Commands.literal("off").executes(c -> {
                            Reglages.config.discussion_entre_pnj = false;
                            return sauver(c, "Discussions simultanées entre PNJ désactivées.");
                        })))
                .then(Commands.literal("calme")
                        .then(Commands.literal("on").executes(c -> {
                            Reglages.config.reactions_evenements = false;
                            Reglages.config.initiative_secondes = 0;
                            return sauver(c, "Ils ne parlent plus que si tu leur parles (ou entre eux).");
                        }))
                        .then(Commands.literal("off").executes(c -> {
                            Reglages.config.reactions_evenements = true;
                            Reglages.config.initiative_secondes = 150;
                            return sauver(c, "Ils réagissent et lancent des sujets à nouveau.");
                        })))
                .then(Commands.literal("temps")
                        .then(Commands.literal("on").executes(c -> {
                            Reglages.config.afficher_temps = true;
                            return sauver(c, "Temps de réponse affichés.");
                        }))
                        .then(Commands.literal("off").executes(c -> {
                            Reglages.config.afficher_temps = false;
                            return sauver(c, "Temps de réponse masqués.");
                        })))
                .then(Commands.literal("liste").executes(c -> dire(c, "Personnalités : " + String.join(", ", Reglages.persos.keySet()))))
                .then(Commands.literal("recharger").executes(c -> NpcLlama.recharger()
                        ? dire(c, "Réglages rechargés.")
                        : echec(c, "Erreur dans un fichier de réglages (détails dans le journal)."))));
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> avecNom(
            String mot, com.mojang.brigadier.Command<CommandSourceStack> action) {
        return Commands.literal(mot).then(Commands.argument("nom", StringArgumentType.word())
                .suggests((c, b) -> SharedSuggestionProvider.suggest(Reglages.persos.keySet(), b))
                .executes(action));
    }

    private static int creer(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        ServerPlayer j = c.getSource().getPlayerOrException();
        String id = StringArgumentType.getString(c, "nom").toLowerCase(java.util.Locale.ROOT);
        Reglages.Perso p = Reglages.persos.get(id);
        if (p == null) {
            return echec(c, "Personnalité inconnue. Essaie /pnj liste");
        }
        // Pas de clone : s'il est déjà dans le coin, on le ramène devant le joueur
        NpcEntity deja = j.serverLevel()
                .getEntitiesOfClass(NpcEntity.class, j.getBoundingBox().inflate(64), n -> n.getPerso().equals(id))
                .stream().findFirst().orElse(null);
        if (deja != null) {
            deja.suivre(null);
            placer(deja, j, 0);
            return dire(c, p.nom + " était déjà là : ramené devant toi.");
        }
        if (!apparaitre(j, id, p, 0, true)) {
            return echec(c, "Impossible de créer le PNJ.");
        }
        return dire(c, p.nom + " est là. Parle-lui dans le chat.");
    }

    /** Aligne devant le joueur tous les personnages qui ne sont pas déjà près de lui. */
    private static int creerTous(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        ServerPlayer j = c.getSource().getPlayerOrException();
        int place = -Reglages.persos.size() / 2;
        for (var e : Reglages.persos.entrySet()) {
            boolean present = !j.serverLevel().getEntitiesOfClass(NpcEntity.class, j.getBoundingBox().inflate(64),
                    n -> n.getPerso().equals(e.getKey())).isEmpty();
            if (!present) {
                apparaitre(j, e.getKey(), e.getValue(), place * 2, false);
            }
            place++;
        }
        return dire(c, "Tout le monde est là. Nomme quelqu'un pour lui parler.");
    }

    private static boolean apparaitre(ServerPlayer j, String id, Reglages.Perso p, int decalage, boolean sceneActive) {
        ServerLevel monde = j.serverLevel();
        NpcEntity pnj = NpcLlama.PNJ.create(monde);
        if (pnj == null) {
            return false;
        }
        placer(pnj, j, decalage);
        pnj.configurer(id, p);
        monde.addFreshEntity(pnj);
        if (sceneActive) {
            Cerveau.annoncerArrivee(j.server, pnj, j);
        } else {
            Cerveau.annoncerArrivee(pnj);
        }
        return true;
    }

    private static void placer(NpcEntity pnj, ServerPlayer j, int decalage) {
        ServerLevel monde = j.serverLevel();
        BlockPos devant = j.blockPosition().relative(j.getDirection(), 3)
                .relative(j.getDirection().getClockWise(), decalage);
        boolean libre = monde.getBlockState(devant).isAir() && monde.getBlockState(devant.above()).isAir();
        double x = libre ? devant.getX() + 0.5 : j.getX();
        double z = libre ? devant.getZ() + 0.5 : j.getZ();
        pnj.moveTo(x, j.getY(), z, j.getYRot() + 180, 0);
    }

    private static int sauver(CommandContext<CommandSourceStack> c, String texte) {
        try {
            Reglages.sauver();
        } catch (java.io.IOException e) {
            NpcLlama.LOG.warn("Réglages non sauvegardés", e);
        }
        return dire(c, texte);
    }

    private static int agir(CommandContext<CommandSourceStack> c, BiConsumer<NpcEntity, ServerPlayer> action)
            throws CommandSyntaxException {
        ServerPlayer j = c.getSource().getPlayerOrException();
        String nom = StringArgumentType.getString(c, "nom");
        NpcEntity pnj = Cerveau.tousLesPnj().stream()
                .filter(n -> n.getPerso().equalsIgnoreCase(nom) || n.getName().getString().equalsIgnoreCase(nom))
                .min(Comparator.comparingDouble((NpcEntity n) -> n.level() == j.level() ? j.distanceToSqr(n) : Double.MAX_VALUE))
                .orElse(null);
        if (pnj == null) {
            return echec(c, "Aucun PNJ de ce nom près de toi.");
        }
        action.accept(pnj, j);
        return dire(c, "C'est fait.");
    }

    private static int dire(CommandContext<CommandSourceStack> c, String texte) {
        c.getSource().sendSuccess(() -> Component.literal(texte), false);
        return 1;
    }

    private static int echec(CommandContext<CommandSourceStack> c, String texte) {
        c.getSource().sendFailure(Component.literal(texte));
        return 0;
    }
}
