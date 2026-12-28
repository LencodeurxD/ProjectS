package npcllama.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import npcllama.NpcLlama;

public class NpcLlamaClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        EntityRendererRegistry.register(NpcLlama.PNJ, NpcRenderer::new);
        CameraPnj.init();
    }
}
