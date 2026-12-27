package npcllama;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class NpcLlama implements ModInitializer {
    public static final String ID = "npcllama";
    public static final Logger LOG = LoggerFactory.getLogger(ID);

    public static final EntityType<NpcEntity> PNJ = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            ResourceLocation.fromNamespaceAndPath(ID, "pnj"),
            EntityType.Builder.<NpcEntity>of(NpcEntity::new, MobCategory.MISC)
                    .sized(0.6F, 1.8F).eyeHeight(1.62F).clientTrackingRange(10).build("pnj"));

    @Override
    public void onInitialize() {
        recharger();
        Moteur.demarrer(Reglages.config,
                FabricLoader.getInstance().getGameDir().resolve("logs").resolve("npc-llama-moteur.log"), LOG::info);
        FabricDefaultAttributeRegistry.register(PNJ, NpcEntity.attributs());
        CommandRegistrationCallback.EVENT.register((dispatcher, acces, environnement) -> Commandes.enregistrer(dispatcher));
        ServerTickEvents.END_SERVER_TICK.register(Cerveau::tick);
        Vie.enregistrer();
        ServerLifecycleEvents.SERVER_STOPPED.register(serveur -> Cerveau.vider());
        ServerMessageEvents.CHAT_MESSAGE.register((message, joueur, params) -> ecouter(joueur, message.signedContent()));
    }

    public static boolean recharger() {
        try {
            Reglages.charger(FabricLoader.getInstance().getConfigDir().resolve("npc-llama"));
            return true;
        } catch (IOException e) {
            LOG.error("Réglages non chargés", e);
            return false;
        }
    }

    /**
     * Envoie le message dans le salon commun en temps réel :
     * - Tous les PNJ nommés répondent en parallèle sans attendre les autres.
     * - Même sans nommer personne, si d'autres PNJ sont proches, ils entendent et peuvent parler en même temps.
     */
    private static void ecouter(ServerPlayer joueur, String texte) {
        double d = Reglages.config.distance_ecoute;
        double appel = Math.max(d, Reglages.config.distance_appel);
        List<NpcEntity> aPortee = joueur.serverLevel().getEntitiesOfClass(NpcEntity.class,
                joueur.getBoundingBox().inflate(appel), n -> n.isAlive() && n.distanceToSqr(joueur) <= appel * appel);
        List<NpcEntity> proches = aPortee.stream().filter(n -> n.distanceToSqr(joueur) <= d * d).toList();
        // Un PNJ appelé par son nom entend de plus loin que la discussion normale
        List<NpcEntity> nommes = aPortee.stream()
                .filter(n -> nomme(texte, n.getName().getString()))
                .sorted(Comparator.comparingDouble(joueur::distanceToSqr))
                .toList();
        if (proches.isEmpty() && nommes.isEmpty()) {
            return;
        }
        // Ignore un fragment de ponctuation isolé ("?", "!", "...") envoyé juste après un vrai message (< 5 s)
        // pour éviter d'écraser ou relancer inutilement une réponse déjà en cours.
        if (Cerveau.absorberFragmentPonctuation(joueur.getUUID(), texte)) {
            return;
        }

        List<NpcEntity> auditeurs = new ArrayList<>();
        if (!nommes.isEmpty()) {
            auditeurs.addAll(nommes);
        } else {
            // Priorité : regard très direct (~14° pour ne pas se tromper en groupe serré)
            // -> dernier interlocuteur très récent (12 s) -> plus proche
            NpcEntity principal = trouverParRegard(joueur, proches, 0.97);
            if (principal == null) {
                java.util.UUID dernierId = Cerveau.dernierInterlocuteurPour(joueur.getUUID(), 12_000L);
                if (dernierId != null) {
                    principal = proches.stream()
                            .filter(n -> dernierId.equals(n.getUUID()))
                            .findFirst()
                            .orElse(null);
                }
            }
            if (principal == null) {
                principal = trouverParRegard(joueur, proches, 0.91);
            }
            if (principal == null) {
                java.util.UUID dernierId = Cerveau.dernierInterlocuteurPour(joueur.getUUID(), 30_000L);
                if (dernierId != null) {
                    principal = proches.stream()
                            .filter(n -> dernierId.equals(n.getUUID()))
                            .findFirst()
                            .orElse(null);
                }
            }
            if (principal == null) {
                principal = proches.stream()
                        .min(Comparator.comparingDouble(joueur::distanceToSqr))
                        .orElse(null);
            }
            if (principal != null) {
                auditeurs.add(principal);
            }
        }

        // Ajoute jusqu'à 2 autres PNJ proches dans le salon pour qu'ils puissent réagir/couper en parallèle
        double dp = Reglages.config.distance_entre_pnj;
        if (Reglages.config.discussion_entre_pnj && !auditeurs.isEmpty()) {
            List<NpcEntity> tries = proches.stream()
                    .sorted(Comparator.comparingDouble(joueur::distanceToSqr))
                    .toList();
            for (NpcEntity candidat : tries) {
                if (auditeurs.size() >= Math.max(2, Reglages.config.max_requetes_simultanees)) {
                    break;
                }
                if (auditeurs.stream().anyMatch(a -> a.getUUID().equals(candidat.getUUID()))) {
                    continue;
                }
                boolean presDuGroupe = auditeurs.stream().anyMatch(a -> a.distanceToSqr(candidat) <= dp * dp);
                if (presDuGroupe) {
                    auditeurs.add(candidat);
                }
            }
        }

        List<NpcEntity> ciblesDirectes = !nommes.isEmpty()
                ? nommes
                : List.of(auditeurs.get(0));

        Vie.joueurAParle(joueur);
        // Des gestes et des ordres en langage normal : « suis-moi », « reste ici »
        int ordre = Texte.ordre(texte);
        List<NpcEntity> concernes = Texte.parleAuGroupe(texte) ? auditeurs : ciblesDirectes;
        boolean stop = Texte.stop(texte);
        boolean attaque = Texte.attaque(texte);
        boolean mine = Texte.mineTerre(texte);
        boolean rends = Texte.rends(texte);
        boolean demande = stop || ordre != 0 || attaque || mine || rends;
        for (NpcEntity n : concernes) {
            if (demande && n.obeit(joueur, texte, ordre, attaque, rends)) {
                if (stop || ordre != 0) {
                    n.abandonner();
                }
                if (ordre > 0) {
                    n.suivre(joueur.getUUID());
                } else if (ordre < 0) {
                    n.rester();
                }
                if (attaque) {
                    n.attaquer(joueur, texte);
                } else if (mine) {
                    n.miner(joueur);
                } else if (rends) {
                    n.rendre(joueur, texte);
                }
            }
            if (Texte.salue(texte)) {
                n.faire(NpcEntity.Geste.SALUER);
            }
        }

        Cerveau.recevoirSalon(joueur.server, auditeurs, ciblesDirectes, joueur, texte);
    }

    private static NpcEntity trouverParRegard(ServerPlayer joueur, List<NpcEntity> proches, double seuilDot) {
        Vec3 yeux = joueur.getEyePosition();
        Vec3 regard = joueur.getLookAngle();
        NpcEntity meilleur = null;
        double meilleurDot = seuilDot;
        for (NpcEntity n : proches) {
            Vec3 vers = n.position().add(0, n.getBbHeight() * 0.8, 0).subtract(yeux);
            double len = vers.length();
            if (len < 1e-4) {
                continue;
            }
            double dot = regard.dot(vers.scale(1.0 / len));
            if (dot > meilleurDot) {
                meilleurDot = dot;
                meilleur = n;
            }
        }
        return meilleur;
    }

    private static boolean nomme(String texte, String nom) {
        return Pattern.compile("(?iuU)(^|\\W)" + Pattern.quote(nom) + "($|\\W)").matcher(texte).find();
    }
}
