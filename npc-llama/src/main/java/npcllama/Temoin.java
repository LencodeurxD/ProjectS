package npcllama;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * Ce que Femme VOIT le joueur faire : blocs cassés, objets gagnés ou disparus, cœurs perdus.
 * Des faits seulement ; ce qu'elle en pense vient de son esprit.
 */
final class Temoin {
    private static final Map<UUID, Map<String, Integer>> CASSES = new HashMap<>();

    private Map<String, Integer> sac;          // inventaire à sa dernière réflexion
    private Map<String, Integer> sacVu;        // inventaire de la réflexion en cours
    private Map<String, Integer> cassesVus = new HashMap<>();
    private float vie = -1;
    private float vieVue;
    private final Set<String> dejaVus = new HashSet<>();
    private long dernierSignal;

    static void casse(UUID joueur, String bloc) {
        CASSES.computeIfAbsent(joueur, k -> new LinkedHashMap<>()).merge(bloc, 1, Integer::sum);
    }

    private static Map<String, Integer> inventaire(ServerPlayer j) {
        Map<String, Integer> m = new LinkedHashMap<>();
        var inv = j.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack pile = inv.getItem(i);
            if (!pile.isEmpty()) m.merge(pile.getHoverName().getString(), pile.getCount(), Integer::sum);
        }
        return m;
    }

    private static String liste(Map<String, Integer> m) {
        return m.entrySet().stream().limit(6).map(e -> e.getValue() + " " + e.getKey())
                .collect(Collectors.joining(", "));
    }

    /** Résumé depuis sa dernière réflexion aboutie. */
    String resume(ServerPlayer j) {
        sacVu = inventaire(j);
        cassesVus = new LinkedHashMap<>(CASSES.getOrDefault(j.getUUID(), Map.of()));
        vieVue = j.getHealth();
        if (sac == null) {
            return sacVu.isEmpty() ? "il n'a encore rien dans son sac" : "il a déjà dans son sac : " + liste(sacVu);
        }
        Map<String, Integer> plus = new LinkedHashMap<>();
        Map<String, Integer> moins = new LinkedHashMap<>();
        sacVu.forEach((nom, n) -> {
            int d = n - sac.getOrDefault(nom, 0);
            if (d > 0) plus.put(nom, d);
        });
        sac.forEach((nom, n) -> {
            int d = n - sacVu.getOrDefault(nom, 0);
            if (d > 0) moins.put(nom, d);
        });
        StringBuilder s = new StringBuilder();
        if (!cassesVus.isEmpty()) s.append("a cassé : ").append(liste(cassesVus)).append(" ; ");
        if (!plus.isEmpty()) s.append("a obtenu : ").append(liste(plus)).append(" ; ");
        if (!moins.isEmpty()) s.append("n'a plus : ").append(liste(moins)).append(" ; ");
        if (vie > 0 && vieVue < vie - 1) s.append("a perdu de la vie ; ");
        return s.length() == 0 ? "rien de particulier" : s.toString();
    }

    /** Sa réflexion a abouti : ce qu'elle vient de voir n'est plus nouveau. */
    void valider(UUID joueur) {
        if (sacVu == null) return;
        sac = sacVu;
        vie = vieVue;
        dejaVus.addAll(sacVu.keySet());
        Map<String, Integer> reste = CASSES.get(joueur);
        if (reste != null) {
            cassesVus.forEach((nom, n) -> reste.computeIfPresent(nom, (k, v) -> v > n ? v - n : null));
        }
    }

    /** Quelque chose qui mérite d'être remarqué, ou null. Au plus une fois par 25 secondes. */
    String nouveaute(ServerPlayer j) {
        if (sac == null || System.currentTimeMillis() - dernierSignal < 25_000L) return null;
        String constat = null;
        for (String nom : inventaire(j).keySet()) {
            if (dejaVus.add(nom) && constat == null) {
                constat = j.getGameProfile().getName() + " vient d'obtenir : " + nom + ".";
            }
        }
        int casses = CASSES.getOrDefault(j.getUUID(), Map.of()).values().stream().mapToInt(Integer::intValue).sum();
        if (constat == null && casses >= 8) {
            constat = j.getGameProfile().getName() + " s'active : il a cassé " + casses + " blocs.";
        }
        if (constat != null) dernierSignal = System.currentTimeMillis();
        return constat;
    }
}
