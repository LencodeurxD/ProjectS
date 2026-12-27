package npcllama;

import java.io.IOException;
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

    /** Le PNJ nommé répond ; sinon c'est le plus proche. */
    private static void ecouter(ServerPlayer joueur, String texte) {
        double d = Reglages.config.distance_ecoute;
        List<NpcEntity> proches = joueur.serverLevel().getEntitiesOfClass(NpcEntity.class,
                joueur.getBoundingBox().inflate(d), n -> n.distanceToSqr(joueur) <= d * d);
        proches.stream()
                .min(Comparator.<NpcEntity, Boolean>comparing(n -> !nomme(texte, n.getName().getString()))
                        .thenComparingDouble(joueur::distanceToSqr))
                .ifPresent(n -> Cerveau.recevoir(joueur.server, n, joueur, texte));
    }

    private static boolean nomme(String texte, String nom) {
        return Pattern.compile("(?iuU)(^|\\W)" + Pattern.quote(nom) + "($|\\W)").matcher(texte).find();
    }
}
