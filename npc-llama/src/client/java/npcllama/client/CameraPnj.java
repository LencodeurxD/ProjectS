package npcllama.client;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import npcllama.FluxVision;
import npcllama.NpcEntity;
import npcllama.NpcLlama;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

/**
 * Vraie caméra OpenGL hors écran placée dans les yeux du PNJ.
 * - Rend la véritable vue 3D Minecraft depuis sa tête (sa rotation de tête tourne réellement l'image).
 * - Aucune capture disque : envoie un flux continu JPEG en mémoire vers http://127.0.0.1:8082/frame.
 * - Zéro raycast, zéro radar de blocs.
 */
public final class CameraPnj {
    private static final int LARGEUR = 320;
    private static final int HAUTEUR = 240;
    private static final float FOV_DEGRES = 75.0f;
    private static final long INTERVALLE_MS = 160L; // ~6 FPS continus sans impacter les FPS du joueur
    private static final float QUALITE_JPEG = 0.72f;

    private record ImageBrute(byte[] rgb, float yaw, float pitch, String nom) { }

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofMillis(400))
            .build();
    private static final URI URI_FRAME = URI.create(FluxVision.URL_BASE + "/frame");

    private static final AtomicReference<ImageBrute> DERNIERE_IMAGE = new AtomicReference<>();
    private static final AtomicBoolean THREAD_DEMARRE = new AtomicBoolean(false);

    private static TextureTarget cible;
    private static ByteBuffer tamponPixels;
    private static boolean enRendu = false;
    private static boolean envoiLogue = false;
    private static long prochainEnvoiMs = 0L;
    private static long prochainLogErreurMs = 0L;

    private CameraPnj() { }

    public static void init() {
        if (THREAD_DEMARRE.compareAndSet(false, true)) {
            Thread envoi = new Thread(CameraPnj::boucleEnvoi, "npcllama-camera-stream");
            envoi.setDaemon(true);
            envoi.start();
        }
        WorldRenderEvents.END.register(context -> capturer());
        NpcLlama.LOG.info("[camera-v6] Caméra oculaire OpenGL active ({}x{}, ~{} FPS -> {}/frame).",
                LARGEUR, HAUTEUR, Math.round(1000.0 / INTERVALLE_MS), FluxVision.URL_BASE);
    }

    private static void capturer() {
        if (enRendu) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null || mc.isPaused()) return;
        long maintenant = System.currentTimeMillis();
        if (maintenant < prochainEnvoiMs) return;

        NpcEntity npc = trouverPnjProche(level, mc.player);
        if (npc == null) return;
        prochainEnvoiMs = maintenant + INTERVALLE_MS;

        enRendu = true;
        Matrix4fStack pileModelView = RenderSystem.getModelViewStack();
        try {
            if (cible == null) {
                cible = new TextureTarget(LARGEUR, HAUTEUR, true, Minecraft.ON_OSX);
                tamponPixels = BufferUtils.createByteBuffer(LARGEUR * HAUTEUR * 3);
            }

            float partialTick = mc.getTimer().getGameTimeDeltaPartialTick(false);
            Camera cameraPnj = new Camera();
            cameraPnj.setup(level, npc, false, false, partialTick);

            float farPlane = Math.max(128.0f, mc.options.renderDistance().get() * 16.0f * 2.0f);
            Matrix4f projection = new Matrix4f().perspective(
                    (float) Math.toRadians(FOV_DEGRES),
                    (float) LARGEUR / (float) HAUTEUR,
                    0.05f,
                    farPlane
            );
            Quaternionf rot = cameraPnj.rotation().conjugate(new Quaternionf());
            Matrix4f frustumMatrix = new Matrix4f().rotation(rot);

            RenderSystem.backupProjectionMatrix();
            pileModelView.pushMatrix();
            pileModelView.identity();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(projection, VertexSorting.DISTANCE_TO_ORIGIN);

            cible.clear(Minecraft.ON_OSX);
            cible.bindWrite(true);

            mc.levelRenderer.renderLevel(
                    mc.getTimer(),
                    false,
                    cameraPnj,
                    mc.gameRenderer,
                    mc.gameRenderer.lightTexture(),
                    frustumMatrix,
                    projection
            );

            // Lecture directe du tampon GPU RGB (sans aucune sauvegarde sur disque)
            cible.bindWrite(true);
            tamponPixels.clear();
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glReadPixels(0, 0, LARGEUR, HAUTEUR, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, tamponPixels);

            byte[] copieRgb = new byte[LARGEUR * HAUTEUR * 3];
            tamponPixels.rewind();
            tamponPixels.get(copieRgb);

            float yaw = Mth.wrapDegrees(npc.getViewYRot(partialTick));
            float pitch = npc.getViewXRot(partialTick);
            String nom = npc.getName().getString();
            // Remplace l'image en attente par la plus récente (flux temps réel, zéro file de retard)
            DERNIERE_IMAGE.set(new ImageBrute(copieRgb, yaw, pitch, nom));
        } catch (Throwable t) {
            if (maintenant >= prochainLogErreurMs) {
                prochainLogErreurMs = maintenant + 10_000L;
                NpcLlama.LOG.warn("[camera-v6] Erreur capture caméra oculaire : {}", t.toString());
            }
        } finally {
            try {
                if (cible != null) cible.unbindWrite();
            } catch (Throwable ignored) { }
            mc.getMainRenderTarget().bindWrite(true);
            try {
                pileModelView.popMatrix();
                RenderSystem.applyModelViewMatrix();
            } catch (Throwable ignored) { }
            try {
                RenderSystem.restoreProjectionMatrix();
            } catch (Throwable ignored) { }
            enRendu = false;
        }
    }

    private static NpcEntity trouverPnjProche(ClientLevel level, Entity joueur) {
        NpcEntity meilleur = null;
        double dMin = 64.0 * 64.0;
        for (Entity e : level.entitiesForRendering()) {
            if (e instanceof NpcEntity npc && npc.isAlive()) {
                double d2 = npc.distanceToSqr(joueur);
                if (d2 < dMin) {
                    dMin = d2;
                    meilleur = npc;
                }
            }
        }
        return meilleur;
    }

    private static void boucleEnvoi() {
        BufferedImage image = new BufferedImage(LARGEUR, HAUTEUR, BufferedImage.TYPE_INT_RGB);
        int[] pixelsRgb = new int[LARGEUR * HAUTEUR];
        ByteArrayOutputStream fluxJpeg = new ByteArrayOutputStream(24_576);

        while (true) {
            ImageBrute frame = DERNIERE_IMAGE.getAndSet(null);
            if (frame == null) {
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                continue;
            }
            try {
                // Retourne verticalement l'image OpenGL (bas-gauche -> haut-gauche)
                byte[] src = frame.rgb();
                for (int y = 0; y < HAUTEUR; y++) {
                    int ligneSrc = (HAUTEUR - 1 - y) * LARGEUR * 3;
                    int ligneDst = y * LARGEUR;
                    for (int x = 0; x < LARGEUR; x++) {
                        int i = ligneSrc + x * 3;
                        int r = src[i] & 0xFF;
                        int g = src[i + 1] & 0xFF;
                        int b = src[i + 2] & 0xFF;
                        pixelsRgb[ligneDst + x] = (r << 16) | (g << 8) | b;
                    }
                }
                image.setRGB(0, 0, LARGEUR, HAUTEUR, pixelsRgb, 0, LARGEUR);

                fluxJpeg.reset();
                encoderJpeg(image, fluxJpeg);
                byte[] jpeg = fluxJpeg.toByteArray();

                HttpRequest req = HttpRequest.newBuilder(URI_FRAME)
                        .timeout(Duration.ofMillis(700))
                        .header("Content-Type", "image/jpeg")
                        .header("X-Yaw", String.format(Locale.ROOT, "%.1f", frame.yaw()))
                        .header("X-Pitch", String.format(Locale.ROOT, "%.1f", frame.pitch()))
                        .header("X-Nom", frame.nom().replaceAll("[^\\x20-\\x7E]", ""))
                        .POST(HttpRequest.BodyPublishers.ofByteArray(jpeg))
                        .build();
                HttpResponse<Void> resp = HTTP.send(req, HttpResponse.BodyHandlers.discarding());
                if (resp.statusCode() == 200 && !envoiLogue) {
                    envoiLogue = true;
                    NpcLlama.LOG.info("[camera-v6] Flux vidéo continu envoyé vers {} (regarde ses yeux en direct dans le navigateur !).", FluxVision.URL_BASE);
                }
            } catch (Exception e) {
                envoiLogue = false;
                // Le serveur vision_server.py n'est peut-être pas lancé : on réessaie tranquillement sans ralentir le jeu.
                try {
                    Thread.sleep(600L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private static void encoderJpeg(BufferedImage image, ByteArrayOutputStream out) throws Exception {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            ImageIO.write(image, "jpeg", out);
            return;
        }
        ImageWriter writer = writers.next();
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(out)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(QUALITE_JPEG);
            }
            writer.setOutput(ios);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
    }
}
