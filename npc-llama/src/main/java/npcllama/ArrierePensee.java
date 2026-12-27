package npcllama;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Arrière-pensée (subconscient / réflexes) pour le 1er PNJ uniquement.
 *
 * - Utilise un MICRO-modèle ultra-rapide dédié (ex: port 8081, 0.5B–1B GGUF)
 *   pour émettre un flux constant de mots-réflexes à très haute fréquence :
 *   « bois », « bois », « arbre ? », « arbre ! », « marche », « eau ».
 * - Ne bloque jamais le thread serveur Minecraft et cède immédiatement si un appel est déjà en vol.
 * - Si le micro-modèle n'est pas encore lancé, bascule proprement sur un réflexe local immédiat
 *   pour que la conscience reste vivante sans latence ni crash.
 */
public final class ArrierePensee {

    private static final int MAX_MOTS = 28;
    private static final Deque<String> FLUX = new ArrayDeque<>();
    private static final AtomicBoolean EN_VOL = new AtomicBoolean(false);
    private static final AtomicLong DERNIER_PULSE = new AtomicLong(0);
    private static volatile String dernierMot = "";
    private static volatile boolean microModelePret;
    private static volatile UUID pnjActif;

    /** Appelé très fréquemment (tous les quelques ticks) uniquement pour le PNJ principal. */
    public static void tick(MinecraftServer serveur, NpcEntity pnjPrincipal) {
        Reglages.Config c = Reglages.config;
        if (pnjPrincipal == null || !c.arriere_pensee_active) {
            return;
        }
        pnjActif = pnjPrincipal.getUUID();
        long maintenant = System.currentTimeMillis();
        long intervalleMs = Math.max(80L, c.arriere_pensee_ms);
        if (maintenant - DERNIER_PULSE.get() < intervalleMs) {
            return;
        }
        if (!EN_VOL.compareAndSet(false, true)) {
            return; // Un réflexe est déjà en cours, on saute sans empiler
        }
        DERNIER_PULSE.set(maintenant);

        ServerPlayer joueur = serveur.getPlayerList().getPlayers().stream()
                .filter(p -> !p.isSpectator())
                .findFirst()
                .orElse(null);

        String perception = construirePerceptionMicro(pnjPrincipal, joueur);
        String reflexeLocal = calculerReflexeLocal(pnjPrincipal, joueur);

        if (c.adresse_reflexe == null || c.adresse_reflexe.isBlank()) {
            enregistrerMot(reflexeLocal);
            EN_VOL.set(false);
            return;
        }

        String systeme = "Subconscient ultra-rapide. Réponds UNIQUEMENT par 1 mot ou 2 maximum "
                + "(minuscules, ponctuation simple ? ou ! optionnelle). "
                + "Exemples : bois | arbre ? | arbre ! | marche | eau | joueur | faim ! | danger ! | calme. "
                + "Zéro phrase.";

        Llama.demanderMicro(
                c,
                List.of(
                        new Llama.Message("system", systeme),
                        new Llama.Message("user", perception + " | dernier:" + dernierMot)
                ),
                8,
                0.35
        ).whenComplete((mot, err) -> {
            EN_VOL.set(false);
            if (err != null || mot == null || mot.isBlank()) {
                microModelePret = false;
                enregistrerMot(reflexeLocal);
                return;
            }
            microModelePret = true;
            String propre = nettoyerFragment(mot);
            enregistrerMot(propre.isEmpty() ? reflexeLocal : propre);
        });
    }

    private static String construirePerceptionMicro(NpcEntity pnj, ServerPlayer joueur) {
        StringBuilder sb = new StringBuilder();
        if (pnj.isInWater()) {
            sb.append("eau ");
        }
        if (pnj.onGround() && pnj.getDeltaMovement().horizontalDistanceSqr() > 0.002) {
            sb.append("marche ");
        }
        if (joueur != null) {
            long dist = Math.round(pnj.distanceTo(joueur));
            sb.append("joueur:").append(dist).append("m ");
            if (joueur.getFoodData().getFoodLevel() <= 14 && !joueur.isCreative()) {
                sb.append("faim ");
            }
        }
        String resume = pnj.etat();
        if (resume.contains("arbre réel")) {
            sb.append("arbre ");
        }
        if (resume.contains("coupes du bois")) {
            sb.append("bois ");
        }
        if (resume.contains("combats")) {
            sb.append("danger ");
        }
        if (resume.contains("nourriture")) {
            sb.append("manger ");
        }
        return sb.length() == 0 ? "calme" : sb.toString().trim();
    }

    private static String calculerReflexeLocal(NpcEntity pnj, ServerPlayer joueur) {
        if (pnj.isInWater()) return "eau";
        String etat = pnj.etat().toLowerCase(Locale.ROOT);
        if (etat.contains("combats")) return "danger !";
        if (joueur != null && joueur.getFoodData().getFoodLevel() <= 10 && !joueur.isCreative()) return "faim !";
        if (etat.contains("nourriture")) return "baies ?";
        if (etat.contains("coupes du bois")) return "bois";
        if (etat.contains("arbre réel")) {
            return "arbre ?".equals(dernierMot) ? "arbre !" : "arbre ?";
        }
        if (pnj.getDeltaMovement().horizontalDistanceSqr() > 0.002) return "marche";
        if (joueur != null && pnj.distanceTo(joueur) <= 8) return "joueur";
        return "calme";
    }

    private static String nettoyerFragment(String brut) {
        String s = brut.replaceAll("(?s)<think>.*?</think>", " ")
                .replaceAll("[\r\n\"'«»`]+", " ")
                .replaceAll("\\s+", " ")
                .trim()
                .toLowerCase(Locale.ROOT);
        String[] parts = s.split(" ");
        if (parts.length == 0) return "";
        if (parts.length == 1) return parts[0];
        if (parts[1].equals("?") || parts[1].equals("!")) {
            return parts[0] + " " + parts[1];
        }
        return parts[0];
    }

    private static synchronized void enregistrerMot(String mot) {
        if (mot == null || mot.isBlank()) return;
        dernierMot = mot;
        FLUX.addLast(mot);
        while (FLUX.size() > MAX_MOTS) {
            FLUX.removeFirst();
        }
    }

    /** Flux brut condensé envoyé à la pensée continue et à la bouche (chat). */
    public static synchronized String fluxRecent(int maxMots) {
        if (FLUX.isEmpty()) return "";
        int taille = FLUX.size();
        int skip = Math.max(0, taille - Math.max(1, maxMots));
        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (String m : FLUX) {
            if (i++ < skip) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(m);
        }
        return sb.toString();
    }

    public static String dernierMot() {
        return dernierMot;
    }

    public static boolean estMicroModelePret() {
        return microModelePret;
    }

    public static UUID pnjActif() {
        return pnjActif;
    }

    public static synchronized void vider() {
        FLUX.clear();
        dernierMot = "";
        pnjActif = null;
        EN_VOL.set(false);
        DERNIER_PULSE.set(0);
    }

    private ArrierePensee() { }
}
