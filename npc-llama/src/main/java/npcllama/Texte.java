package npcllama;

import java.util.List;
import java.util.Locale;

/** Petites règles sur le texte et la mémoire, sans rien de Minecraft. */
final class Texte {
    /** Assemble les lignes les plus récentes : quand ça déborde, ce sont les plus vieilles qui sautent. */
    static String dernieresLignes(List<String> lignes, int maxLignes, int maxCaracteres) {
        String resultat = "";
        for (int i = lignes.size() - 1; i >= Math.max(0, lignes.size() - maxLignes); i--) {
            String essai = resultat.isEmpty() ? lignes.get(i) : lignes.get(i) + "\n" + resultat;
            if (!resultat.isEmpty() && essai.length() > maxCaracteres) {
                break;
            }
            resultat = essai;
        }
        return resultat;
    }

    /**
     * Quand la mémoire déborde, on en enlève un gros bloc d'un coup au lieu d'un échange à chaque tour.
     * llama-server peut ainsi réutiliser son cache : si le début change à chaque requête, il relit tout.
     */
    static void elaguer(List<Llama.Message> m, int maxMessages, int maxCaracteres) {
        if (m.size() <= maxMessages && taille(m) <= maxCaracteres) {
            return;
        }
        int cibleMessages = Math.max(Math.min(2, maxMessages), maxMessages * 5 / 8);
        int cibleCaracteres = maxCaracteres * 2 / 3;
        while (!m.isEmpty() && (m.size() > cibleMessages || taille(m) > cibleCaracteres)) {
            m.remove(0);
            while (!m.isEmpty() && !"user".equals(m.get(0).role())) {
                m.remove(0);
            }
        }
    }

    private static int taille(List<Llama.Message> m) {
        return m.stream().mapToInt(x -> x.content() == null ? 0 : x.content().length()).sum();
    }

    /** Même phrase, ou même attaque (« Ferme-la, ... », « Laisse tomber, ... ») qu'une réplique récente. */
    static boolean estRepetition(String texte, List<String> recentes) {
        String entier = normaliser(texte);
        String debut = premiereProposition(texte);
        for (String ancienne : recentes) {
            if (entier.equals(normaliser(ancienne))) {
                return true;
            }
            if (debut.length() >= 7 && debut.equals(premiereProposition(ancienne))) {
                return true;
            }
        }
        return false;
    }

    private static String premiereProposition(String s) {
        String[] morceaux = s.split("[,.!?…;:]+");
        return morceaux.length == 0 ? "" : normaliser(morceaux[0]);
    }

    private static String normaliser(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private static boolean contient(String texte, String motif) {
        return texte != null && java.util.regex.Pattern.compile("(?iuU)" + motif).matcher(texte).find();
    }

    /** 1 : « suis-moi » ; -1 : « reste ici » ; 0 : pas un ordre. */
    static int ordre(String t) {
        if (contient(t, "\\b(reste[zr]? (l[àa]|ici)|bouge[zr]? (pas|plus)|arr[êe]te de me suivre|(me suis|suis[- ]moi) (pas|plus))\\b")) {
            return -1;
        }
        if (contient(t, "\\b(suis[- ]moi(?![- ]m[êe]me)|suivez[- ]moi|viens (ici|avec|par ici)|venez (ici|avec|par ici)|ram[èe]ne[- ]toi)\\b")
                || contient(t, "^\\W*((bon|ben|alors)\\W+)?(tu viens|viens)\\s*[?!.]*\\s*$")) {
            return 1;
        }
        return 0;
    }

    /** Rappel ponctuel sans laisse permanente : « reviens », « rejoins-moi », « tu t'éloignes ». */
    static boolean rappelle(String t) {
        return contient(t, "\\b(reviens|revenez|rejoins?[- ]moi|rejoignez[- ]moi|viens vers moi|viens pr[èe]s de moi|tu t['’][ée]loign|tu pars|arr[êe]te de partir|sort[s]? de l['’]eau|dans l['’]oc[ée]an)\\b");
    }

    /** « arrête », « laisse tomber » : on abandonne la tâche en cours. */
    static boolean stop(String t) {
        return contient(t, "\\b(arr[êe]te[zr]?|stop|laisse[zr]? (tomber|[çc]a|faire)|oublie[zr]? [çc]a)\\b");
    }

    /** « tue-le », « attaque le cochon ». Une question générale (« tu peux tuer des mobs ? ») n'est pas un ordre. */
    static boolean attaque(String t) {
        if (contient(t, "\\b(tue[zr]?|attaque[zr]?|tape[zr]?|bute[zr]?) pas\\b|\\bne? (le |la |les )?(tue|attaque|tape|bute)")
                || contient(t, "\\b(me|te|[çc]a|qui|on|il|elle|je) (tue|attaque|tape|bute)\\b")) {
            return false;
        }
        String cible = "([- ](le|la|les|ce|cet|cette|ces|un|une)\\b| l')";
        // À l'impératif, ou demandé poliment ; « je vais tuer le dragon » n'est pas un ordre
        return contient(t, "\\b(tue|tuez|attaque|attaquez|tape|tapez|bute|butez)" + cible)
                || contient(t, "\\b(tu peux|peux[- ]tu|tu veux|va|vas) (tuer|attaquer|taper|buter)" + cible);
    }

    /** Réponse du modèle nettoyée de ses balises d'action internes invisibles ([SAUTILLE], [COUPER_BOIS], etc.). */
    record SortieModele(String texte, List<String> actions) { }

    private static final java.util.regex.Pattern BALISE_ACTION =
            java.util.regex.Pattern.compile("\\[([A-Z_]{3,24})\\]");

    private static final java.util.Set<String> ACTIONS_CONNUES = java.util.Set.of(
            "REGARDE_AUTOUR", "SAUTILLE", "SNEAK_APPROCHE", "SALUT",
            "COUPER_BOIS", "COUPER_BOIS_MAX", "STOP",
            "VIENS", "RESTE", "CONSTRUIRE_BASE"
    );

    static SortieModele extraireActions(String brut) {
        if (brut == null || brut.isBlank()) {
            return new SortieModele("", List.of());
        }
        List<String> actions = new java.util.ArrayList<>();
        java.util.regex.Matcher m = BALISE_ACTION.matcher(brut);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String tag = m.group(1);
            if (ACTIONS_CONNUES.contains(tag)) {
                if (!actions.contains(tag)) {
                    actions.add(tag);
                }
                m.appendReplacement(sb, "");
            } else {
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        String propre = sb.toString().replaceAll("\\s{2,}", " ").trim();
        return new SortieModele(propre, List.copyOf(actions));
    }

    /** « mine de la terre », « va chercher de la terre », « tu peux miner de la terre ? ». */
    static boolean mineTerre(String t) {
        if (contient(t, "\\b(mine[zr]?|creuse[zr]?) pas\\b|\\barr[êe]te[zr]? de (miner|creuser)")) {
            return false;
        }
        return contient(t, "\\b(mine[zrs]?|creuse[zrs]?|ramasse[zr]?|va chercher|allez chercher)\\b[^.!?]{0,20}\\b(terre|dirt)\\b");
    }

    /** « tu peux miner du bois », « coupe des arbres », « va chercher du bois ». */
    static boolean mineBois(String t) {
        if (contient(t, "\\b(mine[zr]?|coupe[zr]?|casse[zr]?|va chercher) pas\\b|\\barr[êe]te[zr]? de (miner|couper)")) {
            return false;
        }
        return contient(t, "\\b(mine[zrs]?|coupe[zrs]?|casse[zrs]?|prends?|ramasse[zr]?|va chercher|allez chercher|r[ée]colte[zr]?|b[ûu]che[zr]?)\\b[^.!?]{0,25}\\b(bois|arbre[s]?|b[ûu]che[s]?|tronc[s]?|log[s]?)\\b");
    }

    /** « mine en le plus possible », « autant que tu peux », « un max », « continue ». */
    static boolean mineMaximum(String t) {
        if (contient(t, "\\barr[êe]te[zr]?\\b|\\bstop\\b")) {
            return false;
        }
        return contient(t, "\\b(le plus possible|autant que tu peux|un max|au max|maximum|plein de|sans t['’]arr[êe]ter|en continu|jusqu['’][àa] (ce que )?(ton sac|l['’]inventaire) soit plein)\\b")
                || contient(t, "^\\W*(mine[zr]?|coupe[zr]?)[- ]?(en|les)?\\s+(le plus possible|un max|plein|tout)\\W*$");
    }

    /** « rends-moi mes diamants », « donne-moi la terre ». */
    static boolean rends(String t) {
        return contient(t, "\\b(rends?|rendez|redonne[zs]?|donne[zs]?)[- ](moi|nous)\\b")
                && !contient(t, "\\b(rends?|redonne|donne)[- ](moi|nous) (pas|rien)\\b");
    }

    static boolean salue(String t) {
        return contient(t, "^\\W*(salut|yo|all[ôo]|bonjour|coucou|hey|bye|bonne nuit|[àa] plus)\\b");
    }

    static boolean parleAuGroupe(String t) {
        return contient(t, "\\b(vous|les gars|les filles|tout le monde|guys|les deux|la gang|suivez|venez|restez)\\b");
    }

    static boolean vraieQuestion(String t) {
        return contient(t, "\\b(pourquoi|comment|explique|c'est quoi|qu'est[- ]ce|[àa] ton avis|tu (en )?penses)\\b")
                || t != null && t.length() > 70 && t.contains("?");
    }

    static boolean rit(String t) {
        return contient(t, "\\b(mdr|ptdr|lol|(ha){2,}h?|(ah){2,})\\b");
    }

    /** Deux phrases un peu longues partent comme deux messages, comme quelqu'un qui tape. */
    static List<String> decouper(String t) {
        if (t.length() > 70) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?<![.])[.!?]\\s+").matcher(t);
            while (m.find()) {
                if (m.end() >= 20 && t.length() - m.end() >= 20) {
                    return List.of(t.substring(0, m.end()).trim(), t.substring(m.end()).trim());
                }
            }
        }
        return List.of(t);
    }

    static String tapent(List<String> noms) {
        if (noms.size() == 1) {
            return noms.get(0) + " tape...";
        }
        return String.join(", ", noms.subList(0, noms.size() - 1)) + " et " + noms.get(noms.size() - 1) + " tapent...";
    }

    /** Une seule phrase de chat, 90 caractères au plus. */
    static String court(String t) {
        String p = t.split("(?<=[.!?…])\\s+(?=\\p{Lu})")[0];
        if (p.length() <= 90) return p;
        int coupe = p.lastIndexOf(' ', 88);
        return p.substring(0, coupe > 0 ? coupe : 88) + "…";
    }
}
