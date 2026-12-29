package npcllama;

import java.util.Locale;
import java.util.regex.Pattern;

/** Ses mots l'engagent : si elle annonce qu'elle vient, c'est prévu. Rien ne se déclenche à partir de TES mots. */
final class Intentions {
    private static final Pattern PROMESSE = Pattern.compile(
            "\\b(j'arrive(?! pas| plus| [àa] )|je (vais )?(essayer de )?(te |vous )?rejoindre|je te rejoins"
            + "|je (m'en )?viens(?! de| pas)|je reviens(?! pas| sur)|je vais venir)", Pattern.UNICODE_CHARACTER_CLASS);

    private Intentions() { }

    static boolean promesseDeVenir(String dire) {
        return PROMESSE.matcher(dire == null ? "" : dire.toLowerCase(Locale.ROOT).replace('’', '\'')).find();
    }
}
