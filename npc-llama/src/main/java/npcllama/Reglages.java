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
        // Modèle principal : pensées courtes (tête) + bouche (chat)
        public String adresse = "http://127.0.0.1:8080";
        public String cle_api = "";

        // Micro-modèle réflexes : arrière-pensée constante ultra-rapide
        public String adresse_reflexe = "http://127.0.0.1:8081";
        public String cle_api_reflexe = "";
        public boolean arriere_pensee_active = true;
        public long arriere_pensee_ms = 250L;

        public double vitesse_ecriture = 30;
        public double attente_max_secondes = 5;
        public double distance_ecoute = 12;
        public double distance_appel = 32;
        public int echanges_en_memoire = 15;
        public int longueur_max_reponse = 220;
        public boolean reflexion = false;
        public boolean afficher_temps = true;

        // Démarrage automatique des DEUX modèles dès l'ouverture du jeu
        public boolean demarrage_auto = true;
        public boolean demarrage_auto_reflexe = true;
        public boolean arreter_a_la_fermeture = false;
        public String script_demarrage = "C:\\WindowsLocal\\scripts\\demarrer-moteurs-dual.ps1";
        public String llama_exe = "C:\\WindowsLocal\\llama-server.exe";
        public String modele_principal = "C:\\Users\\girou\\.cache\\huggingface\\hub\\models--unsloth--gemma-4-26B-A4B-it-GGUF\\snapshots\\c099eb48e663fd284577b04978a94ffccb261841\\gemma-4-26B-A4B-it-UD-Q4_K_XL.gguf";
        public String modele_reflexe = "C:\\WindowsLocal\\modeles\\qwen2.5-0.5b-instruct-q4_k_m.gguf";

        // Exclusivité du 1er PNJ pour la performance
        public boolean premier_pnj_seulement = true;
        public String pnj_principal = ""; // vide = automatiquement le 1er PNJ apparu
        public boolean afficher_pensees_actionbar = false;

        // Compréhension LLM + conscience continue
        public boolean comprehension_llm = true;
        public boolean parser_json_strict = true;
        public boolean cache_prompt = true;
        public boolean garder_modele_charge = true;
        public boolean conscience_continue = true;
        public double conscience_intervalle_secondes = 4.0;
        public double keepalive_secondes = 45.0;
        public int slot_conscience = 0;

        // Discussions naturelles entre PNJ proches
        public boolean discussion_entre_pnj = true;
        public double distance_entre_pnj = 8.0;
        public double pause_entre_pnj_secondes = 18.0;
        public double delai_react_min_secondes = 0.6;
        public double delai_react_max_secondes = 2.4;
        public double ecart_min_affichage_secondes = 2.6;
        public int tours_max_entre_pnj = 4;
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
        public Double bavard;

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
                "Tu adoptes tous les animaux et tu leur donnes un prénom. Douce et intense."));
        m.put("bruno", new Perso("Bruno", "steve",
                "Vieux mineur grognon, superstitieux et loyal. Phrases courtes."));
        m.put("nico", new Perso("Nico", "kai",
                "Vendeur louche charmeur et de mauvaise foi."));
        m.put("kim", new Perso("Kim", "sunny",
                "Speedrunneuse impatiente et compétitive."));
        m.put("gaston", new Perso("Gaston", "efe",
                "Chevalier théâtral qui a peur des araignées."));
        m.put("yvon", new Perso("Yvon", "noor",
                "Complotiste du village."));
        m.put("luna", new Perso("Luna", "ari",
                "Architecte snob au goût très sûr."));
        m.put("tibo", new Perso("Tibo", "zuri",
                "Petit chaos ambulant qui adore la TNT."));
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
        Files.writeString(dossier.resolve("reglages.json"), GSON.toJson(c), StandardCharsets.UTF_8);
        fichierReglages = dossier.resolve("reglages.json");
        config = c;
        persos = p;
    }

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
