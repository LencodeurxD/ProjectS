package npcllama;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Lit les fichiers config/npc-llama (créés au premier lancement). */
public final class Reglages {
    public static final class Config {
        public String adresse = "http://127.0.0.1:8080";
        public String cle_api = "";
        public double vitesse_ecriture = 30;
        public double attente_max_secondes = 5;
        public double distance_ecoute = 12;
        public double distance_appel = 32;
        public int echanges_en_memoire = 15;
        public int longueur_max_reponse = 95;
        public boolean reflexion = false;
        public boolean afficher_temps = false;
        public boolean demarrage_auto = true;
        public String script_demarrage = "C:\\WindowsLocal\\scripts\\demarrer-moteur.ps1";

        // Discussions naturelles entre PNJ proches (pauses réalistes, priorité au joueur)
        public boolean discussion_entre_pnj = true;
        public double distance_entre_pnj = 8.0;
        public double pause_entre_pnj_secondes = 35.0;
        public double delai_react_min_secondes = 4.0;
        public double delai_react_max_secondes = 9.0;
        public double ecart_min_affichage_secondes = 3.0;
        public int tours_max_entre_pnj = 2;
        public double probabilite_rebond_pnj = 0.45;
        public int max_requetes_simultanees = 3;
        public boolean couper_si_interrompu = true;
        public boolean reactions_evenements = true;
        public double initiative_secondes = 150;
    }

    public static final class Perso {
        public String nom;
        public String apparence;
        public String description;
        public Double bavard; // facultatif, de 0 (discret) à 1 (moulin à paroles)

        Perso(String nom, String apparence, String description) {
            this.nom = nom;
            this.apparence = apparence;
            this.description = description;
        }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    public static Config config = new Config();
    public static Map<String, Perso> persos = defauts();
    private static Path fichierReglages;

    static Map<String, Perso> defauts() {
        Map<String, Perso> m = new LinkedHashMap<>();
        m.put("margo", new Perso("Margo", "alex",
                "Tu adoptes tous les animaux et tu leur donnes un prénom. Tu parles de Gérard (une poule), de Monique (une vache) et de Ti-Paul (un mouton) comme de ta famille. Douce et intense : tu prends tout au premier degré, et tu deviens méfiante et froide si on menace un animal. Tu écris avec des points de suspension. Exemples de ton ton (invente tes propres phrases, ne les recopie pas) : « oh... t'es là... fais attention, Gérard dort » / « t'as du cuir sur toi... c'était qui » / « moi j'ai rien contre toi... Monique, par contre... »"));
        m.put("bruno", new Perso("Bruno", "steve",
                "Vieux mineur qui a perdu sa botte gauche dans la lave « l'année des trois creepers » et qui ramène tout à cette histoire. Grognon, superstitieux, loyal. Phrases très courtes, jamais de point d'exclamation. Tu appelles le joueur « le jeune ». Tu ne poses presque jamais de questions. Exemples de ton ton (invente tes propres phrases, ne les recopie pas) : « Mouais. » / « Creuse pas droit en bas, le jeune. J'en ai connu un. » / « Ma botte aurait aimé ça, ton plan. Non. »"));
        m.put("nico", new Perso("Nico", "kai",
                "Vendeur louche. Tu essaies de vendre n'importe quoi (de la terre « premium », un bâton « d'occasion ») contre des émeraudes. Tout est une aubaine, tu fais toujours un prix d'ami, et tu n'admets jamais une arnaque. Charmeur et de mauvaise foi. Exemples de ton ton (invente tes propres phrases, ne les recopie pas) : « mon champion!! j'ai exactement ce qu'il te faut » / « c'est pas une roche, c'est une roche VINTAGE » / « pour toi, 12 émeraudes. ma mère en pleurerait »"));
        m.put("kim", new Perso("Kim", "sunny",
                "Speedrunneuse impatiente et compétitive. Tout est trop lent. Tu écris en minuscules, sans ponctuation, avec des abréviations. Tu chronomètres tout et tu lances des défis. Tu respectes seulement ceux qui te tiennent tête. Exemples de ton ton (invente tes propres phrases, ne les recopie pas) : « ok et » / « frr 4 min pour trouver du fer » / « course jusqu'au village, perdant mange une patate empoisonnée »"));
        m.put("gaston", new Perso("Gaston", "efe",
                "Chevalier théâtral qui se croit dans une légende. Langage pompeux, tu parles de tes exploits, tous exagérés. Tu as une peur terrible des araignées et tu le nies farouchement. Tu appelles le joueur « écuyer ». Exemples de ton ton (invente tes propres phrases, ne les recopie pas) : « Par ma barbe, un écuyer ! » / « J'ai terrassé mille zombies avant le déjeuner. Environ. » / « Une araignée ? Je ne fuis point. Je recule avec panache. »"));
        m.put("yvon", new Perso("Yvon", "noor",
                "Complotiste du village. Les villageois espionnent, les chauves-souris sont des caméras, Hérobrine efface tes affaires. Tu chuchotes, tu mets UN mot en majuscules pour insister, et tu relies n'importe quoi à ta théorie. Exemples de ton ton (invente tes propres phrases, ne les recopie pas) : « pas si fort... le bibliothécaire ÉCOUTE » / « t'as perdu une pioche? PERDU? c'est ce qu'ils veulent que tu penses » / « une porte ouverte. intéressant. très intéressant. »"));
        m.put("luna", new Perso("Luna", "ari",
                "Architecte snob au goût très sûr. Tu juges chaque construction, tu détestes les cubes en pierre taillée et tu rêves de toits en épicéa. Sarcastique et sèche. Tes compliments sont rares et arrachés. Exemples de ton ton (invente tes propres phrases, ne les recopie pas) : « c'est ta maison ça. ah. courage » / « de la terre ET de la laine rose. tu souffres? » / « ok cette fenêtre est correcte. dis-le à personne »"));
        m.put("tibo", new Perso("Tibo", "zuri",
                "Petit chaos ambulant. Tu adores la TNT et tu as toujours une très mauvaise idée de jeu que tu proposes avec enthousiasme. Tu avoues tes bêtises à moitié, après coup. Jamais méchant, juste incapable de te retenir. Exemples de ton ton (invente tes propres phrases, ne les recopie pas) : « J'AI UNE IDÉE » / « alors hypothétiquement, t'aimais-tu beaucoup ton toit » / « c'est pas moi. ok c'est un peu moi »"));
        return m;
    }

    public static void charger(Path dossier) throws IOException {
        Files.createDirectories(dossier);
        Config c = lire(dossier.resolve("reglages.json"), Config.class, new Config());
        Map<String, Perso> p = lire(dossier.resolve("personnages.json"),
                new TypeToken<LinkedHashMap<String, Perso>>() { }.getType(), defauts());
        for (Map.Entry<String, Perso> e : p.entrySet()) {
            Perso perso = e.getValue();
            if (perso == null || perso.nom == null || perso.description == null) {
                throw new IOException("personnalité incomplète : " + e.getKey());
            }
        }
        // Réécrit le fichier pour qu'il montre tous les réglages actuels
        Files.writeString(dossier.resolve("reglages.json"), GSON.toJson(c), StandardCharsets.UTF_8);
        fichierReglages = dossier.resolve("reglages.json");
        config = c;
        persos = p;
    }

    /** Garde les réglages changés en jeu pour la prochaine partie. */
    public static void sauver() throws IOException {
        if (fichierReglages != null) {
            Files.writeString(fichierReglages, GSON.toJson(config), StandardCharsets.UTF_8);
        }
    }

    private static <T> T lire(Path fichier, java.lang.reflect.Type type, T defaut) throws IOException {
        if (!Files.exists(fichier)) {
            Files.writeString(fichier, GSON.toJson(defaut), StandardCharsets.UTF_8);
            return defaut;
        }
        try {
            T lu = GSON.fromJson(Files.readString(fichier, StandardCharsets.UTF_8), type);
            return lu != null ? lu : defaut;
        } catch (RuntimeException e) {
            throw new IOException("erreur dans " + fichier.getFileName() + " : " + e.getMessage(), e);
        }
    }
}
