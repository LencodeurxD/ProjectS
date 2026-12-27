package npcllama.client;

import java.util.Set;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.resources.ResourceLocation;
import npcllama.NpcEntity;

public class NpcRenderer extends HumanoidMobRenderer<NpcEntity, PlayerModel<NpcEntity>> {
    private static final Set<String> SKINS =
            Set.of("alex", "ari", "efe", "kai", "makena", "noor", "steve", "sunny", "zuri");

    public NpcRenderer(EntityRendererProvider.Context contexte) {
        super(contexte, new PlayerModel<>(contexte.bakeLayer(ModelLayers.PLAYER), false), 0.5F);
    }

    @Override
    public ResourceLocation getTextureLocation(NpcEntity pnj) {
        String skin = SKINS.contains(pnj.getApparence()) ? pnj.getApparence() : "steve";
        return ResourceLocation.withDefaultNamespace("textures/entity/player/wide/" + skin + ".png");
    }
}
