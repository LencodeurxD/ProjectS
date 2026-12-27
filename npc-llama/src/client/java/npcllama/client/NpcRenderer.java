package npcllama.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.phys.Vec3;
import npcllama.NpcEntity;
import npcllama.NpcLlama;

/**
 * Rendu Joueur Vanilla v3.0 — compatible Fabric 1.21.1 (Mojang mappings).
 * - Utilise STRICTEMENT les animations natives PlayerModel de Minecraft (aucune animation custom).
 * - Skins PNG intégrés + externes (détection slim/wide auto même avec marge noire).
 * - Couche d'armure vanilla, offset d'accroupissement vanilla et poses d'objets vanilla.
 */
public class NpcRenderer extends HumanoidMobRenderer<NpcEntity, PlayerModel<NpcEntity>> {
    private static final Set<String> SKINS_VANILLA =
            Set.of("alex", "ari", "efe", "kai", "makena", "noor", "steve", "sunny", "zuri");
    private static final Set<String> SKINS_VANILLA_SLIM =
            Set.of("alex", "ari", "makena", "noor", "zuri");
    private static final Set<String> SKINS_INTEGRES =
            Set.of("sukuna", "gojo", "makima", "femme", "arianne");
    private static final Set<String> SKINS_INTEGRES_SLIM =
            Set.of("gojo", "makima", "femme", "arianne");

    /** Associe automatiquement un ID de PNJ à son skin personnalisé. */
    private static final Map<String, String> SKIN_PAR_PNJ = creerAssociations();

    private static final Path DOSSIER_SKINS =
            FabricLoader.getInstance().getConfigDir().resolve("npc-llama").resolve("skins");
    private static final Map<String, ResourceLocation> CACHE_EXTERNES = new HashMap<>();
    private static final Map<String, Boolean> CACHE_EXTERNES_SLIM = new HashMap<>();
    private static final Set<String> ABSENTS = ConcurrentHashMap.newKeySet();

    private final PlayerModel<NpcEntity> modeleLarge;
    private final PlayerModel<NpcEntity> modeleFin;

    public NpcRenderer(EntityRendererProvider.Context contexte) {
        this(contexte, new PlayerModel<>(contexte.bakeLayer(ModelLayers.PLAYER), false));
    }

    private NpcRenderer(EntityRendererProvider.Context contexte, PlayerModel<NpcEntity> modeleLarge) {
        super(contexte, modeleLarge, 0.5F);
        this.modeleLarge = modeleLarge;
        this.modeleFin = new PlayerModel<>(contexte.bakeLayer(ModelLayers.PLAYER_SLIM), true);
        this.modeleLarge.setAllVisible(true);
        this.modeleFin.setAllVisible(true);
        this.addLayer(new HumanoidArmorLayer<>(
                this,
                new HumanoidModel<>(contexte.bakeLayer(ModelLayers.PLAYER_INNER_ARMOR)),
                new HumanoidModel<>(contexte.bakeLayer(ModelLayers.PLAYER_OUTER_ARMOR)),
                contexte.getModelManager()
        ));
        NpcLlama.LOG.info("[PNJ-LLAMA] Rendu Joueur Vanilla v3.0 chargé ({} skins intégrés)", SKINS_INTEGRES.size());
    }

    private static Map<String, String> creerAssociations() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("sukuna", "sukuna");
        m.put("gojo", "gojo");
        m.put("makima", "makima");
        m.put("femme", "femme");
        m.put("arianne", "arianne");
        return m;
    }

    @Override
    public Vec3 getRenderOffset(NpcEntity pnj, float partialTick) {
        // Offset vanilla du joueur quand il s'accroupit
        return pnj.isCrouching() ? new Vec3(0.0, -0.125, 0.0) : super.getRenderOffset(pnj, partialTick);
    }

    @Override
    public void render(
            NpcEntity pnj,
            float yaw,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource buffer,
            int packedLight
    ) {
        String skin = resoudreNomSkin(pnj);
        chargerExterne(skin);
        this.model = estSkinSlim(skin) ? this.modeleFin : this.modeleLarge;
        this.model.crouching = pnj.isCrouching();
        appliquerPosesBrasVanilla(this.model, pnj);
        super.render(pnj, yaw, partialTick, poseStack, buffer, packedLight);
    }

    private static void appliquerPosesBrasVanilla(PlayerModel<NpcEntity> modele, NpcEntity pnj) {
        ItemStack main = pnj.getMainHandItem();
        ItemStack sec = pnj.getOffhandItem();
        modele.rightArmPose = main.isEmpty() ? HumanoidModel.ArmPose.EMPTY : HumanoidModel.ArmPose.ITEM;
        modele.leftArmPose = sec.isEmpty() ? HumanoidModel.ArmPose.EMPTY : HumanoidModel.ArmPose.ITEM;

        if (pnj.isUsingItem()) {
            InteractionHand mainActive = pnj.getUsedItemHand();
            ItemStack actif = pnj.getUseItem();
            UseAnim anim = actif.getUseAnimation();
            HumanoidModel.ArmPose pose = null;
            if (anim == UseAnim.BLOCK || actif.is(Items.SHIELD)) {
                pose = HumanoidModel.ArmPose.BLOCK;
            } else if (anim == UseAnim.BOW) {
                pose = HumanoidModel.ArmPose.BOW_AND_ARROW;
            } else if (anim == UseAnim.CROSSBOW) {
                pose = HumanoidModel.ArmPose.CROSSBOW_HOLD;
            } else if (anim == UseAnim.SPYGLASS) {
                pose = HumanoidModel.ArmPose.SPYGLASS;
            } else if (anim == UseAnim.TOOT_HORN) {
                pose = HumanoidModel.ArmPose.TOOT_HORN;
            } else if (anim == UseAnim.BRUSH) {
                pose = HumanoidModel.ArmPose.BRUSH;
            }
            if (pose != null) {
                if (mainActive == InteractionHand.OFF_HAND) {
                    modele.leftArmPose = pose;
                } else {
                    modele.rightArmPose = pose;
                }
            }
        }
    }

    @Override
    public ResourceLocation getTextureLocation(NpcEntity pnj) {
        String skin = resoudreNomSkin(pnj);

        // 1. Skin externe dans config/npc-llama/skins/<skin>.png
        ResourceLocation externe = chargerExterne(skin);
        if (externe != null) {
            return externe;
        }

        // 2. Skin personnalisé intégré dans le JAR du mod
        if (SKINS_INTEGRES.contains(skin)) {
            return ResourceLocation.fromNamespaceAndPath(
                    NpcLlama.ID, "textures/entity/pnj/" + skin + ".png");
        }

        // 3. Skin Minecraft vanilla
        if (SKINS_VANILLA.contains(skin)) {
            String dossier = SKINS_VANILLA_SLIM.contains(skin) ? "slim" : "wide";
            return ResourceLocation.withDefaultNamespace(
                    "textures/entity/player/" + dossier + "/" + skin + ".png");
        }

        return ResourceLocation.withDefaultNamespace("textures/entity/player/wide/steve.png");
    }

    private static String resoudreNomSkin(NpcEntity pnj) {
        String apparence = normaliser(pnj.getApparence());
        String perso = normaliser(pnj.getPerso());

        // Priorité à l'apparence explicite si c'est un skin personnalisé ou fichier externe
        if (!apparence.isEmpty() && !SKINS_VANILLA.contains(apparence)) {
            return apparence;
        }
        // Sinon, applique l'association définie dans PNJ Llama Studio
        String associe = SKIN_PAR_PNJ.get(perso);
        if (associe != null) {
            return associe;
        }
        // Ou si l'ID du PNJ correspond directement au nom d'un skin intégré
        if (SKINS_INTEGRES.contains(perso)) {
            return perso;
        }
        return apparence.isEmpty() ? "steve" : apparence;
    }

    private static boolean estSkinSlim(String skin) {
        Boolean externeSlim = CACHE_EXTERNES_SLIM.get(skin);
        if (externeSlim != null) {
            return externeSlim;
        }
        if (SKINS_INTEGRES_SLIM.contains(skin)) {
            return true;
        }
        return SKINS_VANILLA_SLIM.contains(skin);
    }

    private static ResourceLocation chargerExterne(String skin) {
        if (skin.isEmpty() || SKINS_VANILLA.contains(skin) || ABSENTS.contains(skin)) {
            return null;
        }
        ResourceLocation deja = CACHE_EXTERNES.get(skin);
        if (deja != null) {
            return deja;
        }
        Path fichier = DOSSIER_SKINS.resolve(skin + ".png");
        if (!Files.isRegularFile(fichier)) {
            ABSENTS.add(skin);
            return null;
        }
        try (InputStream in = Files.newInputStream(fichier)) {
            NativeImage image = NativeImage.read(in);
            boolean slim = detecterSlim(image);
            DynamicTexture texture = new DynamicTexture(image);
            ResourceLocation loc = ResourceLocation.fromNamespaceAndPath(
                    NpcLlama.ID, "dynamic_skin/" + skin);
            Minecraft.getInstance().getTextureManager().register(loc, texture);
            CACHE_EXTERNES.put(skin, loc);
            CACHE_EXTERNES_SLIM.put(skin, slim);
            NpcLlama.LOG.info("Skin externe chargé ({}) : {}", slim ? "slim" : "wide", fichier);
            return loc;
        } catch (IOException | RuntimeException e) {
            NpcLlama.LOG.warn("Impossible de lire le skin {} : {}", fichier, e.getMessage());
            ABSENTS.add(skin);
            return null;
        }
    }

    /** Détecte les bras fins (3 px) y compris si la marge inutilisée est remplie en noir pur. */
    private static boolean detecterSlim(NativeImage img) {
        if (img.getWidth() != 64 || img.getHeight() != 64) {
            return false;
        }
        return !zoneColoree(img, 54, 20, 55, 31)
                && !zoneColoree(img, 46, 52, 47, 63)
                && !zoneColoree(img, 50, 16, 51, 19);
    }

    private static boolean zoneColoree(NativeImage img, int x1, int y1, int x2, int y2) {
        for (int y = y1; y <= y2; y++) {
            for (int x = x1; x <= x2; x++) {
                int abgr = img.getPixelRGBA(x, y);
                int a = (abgr >>> 24) & 0xFF;
                int b = (abgr >>> 16) & 0xFF;
                int g = (abgr >>> 8) & 0xFF;
                int r = abgr & 0xFF;
                if (a > 10 && (r != 0 || g != 0 || b != 0)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String normaliser(String brut) {
        if (brut == null) {
            return "";
        }
        return brut.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "");
    }
}
