package npcllama;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Moteur d'actions composables piloté par le LLM.
 *
 * Au lieu d'empiler une regex par situation (« j'ai faim », « bois », « terre », « rends »...),
 * le modèle comprend directement le sens du message dans son contexte et renvoie un JSON
 * structuré composé de primitives générales exécutables par NpcEntity.
 */
public final class Actions {

    /** Primitive d'action comprise par le modèle et exécutable en jeu. */
    public record Action(String type, String cible, String mode, String lieu) {
        public Action(String type) {
            this(type, "", "", "");
        }

        public boolean est(String nom) {
            return type.equalsIgnoreCase(nom);
        }

        public String cibleOuDefaut(String defaut) {
            return cible == null || cible.isBlank() ? defaut : cible;
        }

        public String modeOuDefaut(String defaut) {
            return mode == null || mode.isBlank() ? defaut : mode;
        }
    }

    /** Réponse complète du modèle : dialogue visible, pensée interne silencieuse, émotion et actions. */
    public record Decision(
            String reply,
            String thought,
            String emotion,
            List<Action> actions,
            boolean depuisJson
    ) {
        public static Decision silence() {
            return new Decision("", "", "", List.of(), false);
        }

        public boolean estSilence() {
            return (reply == null || reply.isBlank() || reply.trim().equalsIgnoreCase("SILENCE"))
                    && actions.isEmpty();
        }
    }

    /** Primitives autorisées (le LLM choisit librement la ou les primitives adaptées). */
    public static final Set<String> TYPES_CONNUS = Set.of(
            "CHERCHER_NOURRITURE",
            "COLLECTER",
            "DONNER",
            "ATTAQUER",
            "DEPLACER",
            "GUIDER",
            "CONSTRUIRE_BASE",
            "STOP",
            "GESTE"
    );

    private static final Pattern BALISE_LEGACY = Pattern.compile("\\[([A-Z_]{3,24})\\]");
    private static final Pattern BLOC_JSON = Pattern.compile("```(?:json)?\\s*(\\{[\\s\\S]*?\\})\\s*```", Pattern.CASE_INSENSITIVE);

    /** Schéma JSON compact envoyé via response_format (compatible llama-server). */
    public static JsonObject schemaJsonDecision() {
        JsonObject root = new JsonObject();
        root.addProperty("type", "object");

        JsonObject props = new JsonObject();

        JsonObject reply = new JsonObject();
        reply.addProperty("type", "string");
        props.add("reply", reply);

        JsonObject thought = new JsonObject();
        thought.addProperty("type", "string");
        props.add("thought", thought);

        JsonObject emotion = new JsonObject();
        emotion.addProperty("type", "string");
        JsonArray emEnum = new JsonArray();
        for (String e : List.of(
                "curiosite", "enthousiasme", "concentration", "fierte",
                "inquietude", "ennui", "affection", "frustration"
        )) {
            emEnum.add(e);
        }
        emotion.add("enum", emEnum);
        props.add("emotion", emotion);

        JsonObject actionItem = new JsonObject();
        actionItem.addProperty("type", "object");
        JsonObject aProps = new JsonObject();
        JsonObject aType = new JsonObject();
        aType.addProperty("type", "string");
        JsonArray tEnum = new JsonArray();
        for (String t : TYPES_CONNUS) {
            tEnum.add(t);
        }
        aType.add("enum", tEnum);
        aProps.add("type", aType);

        JsonObject str = new JsonObject();
        str.addProperty("type", "string");
        aProps.add("cible", str);
        aProps.add("mode", str.deepCopy());
        aProps.add("lieu", str.deepCopy());
        actionItem.add("properties", aProps);
        JsonArray aReq = new JsonArray();
        aReq.add("type");
        actionItem.add("required", aReq);
        actionItem.addProperty("additionalProperties", false);

        JsonObject actions = new JsonObject();
        actions.addProperty("type", "array");
        actions.add("items", actionItem);
        props.add("actions", actions);

        root.add("properties", props);
        JsonArray required = new JsonArray();
        required.add("reply");
        required.add("thought");
        required.add("actions");
        root.add("required", required);
        root.addProperty("additionalProperties", false);
        return root;
    }

    /** Instructions ajoutées au prompt système pour activer la compréhension universelle. */
    public static String consigneSchema() {
        return "\nCOMPRÉHENSION ET ACTIONS : tu comprends naturellement le français et le québécois (même implicite). "
                + "Réponds TOUJOURS par un objet JSON valide : "
                + "{\"reply\":\"ta réplique naturelle dans le chat (ou SILENCE)\","
                + "\"thought\":\"ta pensée intérieure courte (jamais affichée)\","
                + "\"emotion\":\"curiosite|enthousiasme|concentration|fierte|inquietude|ennui|affection|frustration\","
                + "\"actions\":[{\"type\":\"...\",\"cible\":\"...\",\"mode\":\"...\",\"lieu\":\"...\"}]}.\n"
                + "RÈGLE CRITIQUE : dès que ton champ reply promet une action (ex: « je vais couper du bois », « je mine de la pierre », « le voici », « j'explore »), "
                + "tu DOIS obligatoirement mettre la ou les actions correspondantes dans actions. Ne promets jamais un geste sans son entrée JSON !\n"
                + "Utilise DEPLACER mode \"suivre\" UNIQUEMENT si le joueur demande explicitement de le suivre (« suis-moi », « viens derrière moi ») ; "
                + "pour une salutation (« yo », « salut ») ou une phrase affectueuse (« rester ensemble », « à côté de toi »), ne mets jamais suivre.\n"
                + "NE COMBINE JAMAIS COLLECTER ou CHERCHER_NOURRITURE avec DEPLACER mode \"rejoindre\" dans le même tableau actions (rejoindre annulerait aussitôt la collecte).\n"
                + "Quand le joueur dit « je te suis », « montre la voie », « ouvre la voie », « va devant » ou « explore », utilise OBLIGATOIREMENT DEPLACER mode \"explorer\" "
                + "(ne remplace jamais ça par GESTE sneak_approche/regarder_autour et ne dis jamais que le décor ne t'intéresse pas).\n"
                + "Primitives disponibles dans actions (tableau vide [] uniquement si tu ne promets aucune action) :\n"
                + "- CHERCHER_NOURRITURE (mode: \"donner\" | \"garder\") : dès que le joueur a faim ou demande à manger "
                + "(sac, objets au sol, baies sucrées, carottes, patates, melons, chasse un animal).\n"
                + "- COLLECTER (cible: \"bois\"|\"terre\"|\"pierre\"|\"fleur\"|\"nourriture\", mode: \"normal\"|\"max\").\n"
                + "- DONNER (cible: nom de l'objet, \"nourriture\" ou \"tout\") : rendre/donner ce que tu as dans ton sac.\n"
                + "- ATTAQUER (cible: nom de la créature ou \"auto\").\n"
                + "- DEPLACER (mode: \"suivre\"|\"rejoindre\"|\"rester\"|\"explorer\").\n"
                + "- GUIDER (lieu: \"lac\"|\"arbre\"|\"fleur\"|\"coffre\"|\"etabli\").\n"
                + "- CONSTRUIRE_BASE : lancer ou reprendre une base.\n"
                + "- STOP : arrêter immédiatement ta tâche en cours.\n"
                + "- GESTE (mode: \"saluer\"|\"sautiller\"|\"regarder_autour\"|\"sneak_approche\").\n"
                + "Exemples exacts :\n"
                + "- « il nous faudrait du bois » -> {\"reply\":\"Je vais chercher du bois !\",\"actions\":[{\"type\":\"COLLECTER\",\"cible\":\"bois\",\"mode\":\"normal\"}]}\n"
                + "- « tu peux miner de la pierre ? » -> {\"reply\":\"J'y vais tout de suite.\",\"actions\":[{\"type\":\"COLLECTER\",\"cible\":\"pierre\",\"mode\":\"normal\"}]}\n"
                + "- « tu me le donnes ? » -> {\"reply\":\"Le voici !\",\"actions\":[{\"type\":\"DONNER\",\"cible\":\"tout\"}]}\n"
                + "- « cherche un endroit pour la base » -> {\"reply\":\"Je vais explorer les alentours.\",\"actions\":[{\"type\":\"DEPLACER\",\"mode\":\"explorer\"}]}\n"
                + "- « je te suis, montre la voie » -> {\"reply\":\"D'accord, suis-moi !\",\"actions\":[{\"type\":\"DEPLACER\",\"mode\":\"explorer\"}]}\n"
                + "- « merci » / « ok » / « cool » (si rien à ajouter) -> {\"reply\":\"SILENCE\",\"actions\":[]}\n"
                + "Combine plusieurs actions si la demande l'exige, mais n'invente jamais une action si le joueur plaisante ou refuse.";
    }

    /**
     * Analyse une sortie brute du modèle :
     * 1) JSON strict ou bloc ```json ... ```
     * 2) Fallback automatique vers les anciennes balises [ACTION] si le serveur renvoie du texte libre
     */
    public static Decision analyserSortie(String brut) {
        if (brut == null || brut.isBlank()) {
            return Decision.silence();
        }
        String propre = brut.replaceAll("(?s)<think>.*?</think>", " ").trim();
        String candidatJson = extraireCandidatJson(propre);
        if (candidatJson != null) {
            try {
                JsonObject obj = JsonParser.parseString(candidatJson).getAsJsonObject();
                String reply = lireChaine(obj, "reply");
                String thought = lireChaine(obj, "thought");
                String emotion = lireChaine(obj, "emotion");
                List<Action> actions = new ArrayList<>();
                if (obj.has("actions") && obj.get("actions").isJsonArray()) {
                    for (JsonElement el : obj.getAsJsonArray("actions")) {
                        if (!el.isJsonObject()) continue;
                        JsonObject a = el.getAsJsonObject();
                        String type = lireChaine(a, "type").toUpperCase(Locale.ROOT).trim();
                        if (!TYPES_CONNUS.contains(type)) continue;
                        Action act = new Action(
                                type,
                                nettoyerChamp(lireChaine(a, "cible")),
                                nettoyerChamp(lireChaine(a, "mode")).toLowerCase(Locale.ROOT),
                                nettoyerChamp(lireChaine(a, "lieu")).toLowerCase(Locale.ROOT)
                        );
                        if (!actions.contains(act)) {
                            actions.add(act);
                        }
                    }
                }
                return new Decision(reply.trim(), thought.trim(), emotion.toLowerCase(Locale.ROOT).trim(),
                        List.copyOf(actions), true);
            } catch (RuntimeException ignored) {
                // Bascule proprement vers l'analyseur de balises legacy ci-dessous
            }
        }
        return analyserBalisesLegacy(propre);
    }

    private static Decision analyserBalisesLegacy(String texte) {
        List<Action> actions = new ArrayList<>();
        Matcher m = BALISE_LEGACY.matcher(texte);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String tag = m.group(1);
            Action convertie = convertirTagLegacy(tag);
            if (convertie != null) {
                if (!actions.contains(convertie)) {
                    actions.add(convertie);
                }
                m.appendReplacement(sb, "");
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        String reply = sb.toString().replaceAll("\\s{2,}", " ").trim();
        return new Decision(reply, "", "", List.copyOf(actions), false);
    }

    private static Action convertirTagLegacy(String tag) {
        return switch (tag) {
            case "STOP" -> new Action("STOP");
            case "VIENS" -> new Action("DEPLACER", "", "rejoindre", "");
            case "RESTE" -> new Action("DEPLACER", "", "rester", "");
            case "SUIS" -> new Action("DEPLACER", "", "suivre", "");
            case "COUPER_BOIS" -> new Action("COLLECTER", "bois", "normal", "");
            case "COUPER_BOIS_MAX" -> new Action("COLLECTER", "bois", "max", "");
            case "CHERCHER_NOURRITURE" -> new Action("CHERCHER_NOURRITURE", "nourriture", "donner", "");
            case "CONSTRUIRE_BASE" -> new Action("CONSTRUIRE_BASE");
            case "SALUT" -> new Action("GESTE", "", "saluer", "");
            case "SAUTILLE" -> new Action("GESTE", "", "sautiller", "");
            case "REGARDE_AUTOUR" -> new Action("GESTE", "", "regarder_autour", "");
            case "SNEAK_APPROCHE" -> new Action("GESTE", "", "sneak_approche", "");
            default -> null;
        };
    }

    private static String extraireCandidatJson(String texte) {
        Matcher bloc = BLOC_JSON.matcher(texte);
        if (bloc.find()) {
            return bloc.group(1).trim();
        }
        int debut = texte.indexOf('{');
        int fin = texte.lastIndexOf('}');
        if (debut >= 0 && fin > debut) {
            return texte.substring(debut, fin + 1).trim();
        }
        return null;
    }

    private static String lireChaine(JsonObject obj, String cle) {
        if (!obj.has(cle) || obj.get(cle).isJsonNull()) {
            return "";
        }
        try {
            return obj.get(cle).getAsString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String nettoyerChamp(String valeur) {
        return valeur == null ? "" : valeur.replace("\n", " ").trim();
    }

    /** Filtre de sécurité : empêche des actions destructives lors d'une simple salutation d'arrivée. */
    public static List<Action> filtrerArrivee(List<Action> actions) {
        return actions.stream()
                .filter(a -> !a.est("COLLECTER") && !a.est("ATTAQUER") && !a.est("CONSTRUIRE_BASE"))
                .toList();
    }

    private Actions() { }
}
