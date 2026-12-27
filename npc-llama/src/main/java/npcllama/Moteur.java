package npcllama;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Démarre et maintient les DEUX modèles llama.cpp chargés dès le lancement du jeu :
 * 1) Modèle PRINCIPAL (c.adresse, ex: port 8080) : pensées courtes + bouche (chat)
 * 2) MICRO-modèle RÉFLEXES (c.adresse_reflexe, ex: port 8081) : arrière-pensée constante
 *
 * Détection automatique de llama-server.exe :
 * - Vérifie c.llama_exe dans reglages.json
 * - Réutilise le processus llama-server déjà actif (port 8080) via ProcessHandle
 * - Lit l'ancien script C:\WindowsLocal\scripts\demarrer-moteur.ps1 s'il existe
 * - Cherche dans C:\WindowsLocal\ et dans le PATH
 */
public final class Moteur {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    private static final Pattern REGEX_LLAMA_EXE = Pattern.compile(
            "([A-Za-z]:\\\\[^\"'\\r\\n]*?llama-server\\.exe)", Pattern.CASE_INSENSITIVE);
    private static final long MAX_TAILLE_MICRO_OCTETS = 3_758_096_384L; // 3.5 Go

    private static volatile boolean surveillanceActive;
    private static volatile Process procPrincipal;
    private static volatile Process procReflexe;
    private static volatile boolean avertiExeIntrouvable;
    private static volatile boolean avertiModeleReflexeIntrouvable;

    public static void demarrer(Reglages.Config c, Path journal, Consumer<String> noter) {
        boolean veutPrincipal = c.demarrage_auto || c.garder_modele_charge;
        boolean veutReflexe = (c.demarrage_auto_reflexe && c.arriere_pensee_active)
                || (c.garder_modele_charge && c.arriere_pensee_active);
        if (!veutPrincipal && !veutReflexe) {
            return;
        }
        if (surveillanceActive) {
            return;
        }
        surveillanceActive = true;
        Thread fil = new Thread(() -> {
            if (c.demarrage_auto || (c.demarrage_auto_reflexe && c.arriere_pensee_active)) {
                lancerManquants(c, journal, noter, false);
            }
            // Préchauffage parallèle pour que les deux modèles soient prêts dès l'entrée dans le monde
            Thread chauffeP = new Thread(() -> prechaufferPrincipal(c, noter), "npcllama-chauffe-principal");
            chauffeP.setDaemon(true);
            chauffeP.start();

            if (c.arriere_pensee_active && c.adresse_reflexe != null && !c.adresse_reflexe.isBlank()) {
                Thread chauffeR = new Thread(() -> prechaufferReflexe(c, noter), "npcllama-chauffe-reflexe");
                chauffeR.setDaemon(true);
                chauffeR.start();
            }

            if (c.garder_modele_charge) {
                surveiller(c, journal, noter);
            }
        }, "npcllama-moteur");
        fil.setDaemon(true);
        fil.start();
    }

    /** Arrête les processus lancés directement par Java si arreter_a_la_fermeture est activé. */
    public static void arreterSiConfigure() {
        if (!Reglages.config.arreter_a_la_fermeture) {
            return;
        }
        arreterProcessus(procReflexe);
        arreterProcessus(procPrincipal);
        procReflexe = null;
        procPrincipal = null;
    }

    private static void arreterProcessus(Process p) {
        if (p != null && p.isAlive()) {
            p.descendants().forEach(ProcessHandle::destroy);
            p.destroy();
        }
    }

    static void lancerManquants(Reglages.Config c, Path journal, Consumer<String> noter, boolean depuisWatchdog) {
        boolean besoinPrincipal = c.demarrage_auto && !repondUrl(c.adresse);
        boolean besoinReflexe = c.demarrage_auto_reflexe && c.arriere_pensee_active
                && c.adresse_reflexe != null && !c.adresse_reflexe.isBlank()
                && !repondUrl(c.adresse_reflexe);

        if (!besoinPrincipal && !besoinReflexe) {
            if (!depuisWatchdog) {
                noter.accept("Les deux moteurs llama.cpp répondent déjà.");
            }
            return;
        }

        Path script = c.script_demarrage != null && !c.script_demarrage.isBlank()
                ? Path.of(c.script_demarrage)
                : null;
        Path dossierLogs = journal.toAbsolutePath().getParent();
        try {
            if (dossierLogs != null) {
                Files.createDirectories(dossierLogs);
            }
        } catch (IOException e) {
            noter.accept("Impossible de créer le dossier de logs : " + e.getMessage());
        }

        Path llamaExe = trouverLlamaExe(c);
        Path modeleReflexe = trouverModeleReflexe(c);

        if (script != null && Files.exists(script)) {
            String cible = besoinPrincipal && besoinReflexe ? "tout"
                    : besoinPrincipal ? "principal" : "reflexe";
            lancerViaScript(c, script, cible, llamaExe, modeleReflexe, journal, dossierLogs, noter);
            return;
        }

        // Fallback direct sans script externe : lance llama-server.exe directement depuis Java
        if (besoinReflexe) {
            if (llamaExe == null) {
                if (!avertiExeIntrouvable) {
                    avertiExeIntrouvable = true;
                    noter.accept("llama-server.exe introuvable automatiquement (config : " + c.llama_exe
                            + "). Indique son vrai chemin dans reglages.json -> \"llama_exe\" "
                            + "ou place demarrer-moteurs-dual.ps1 dans C:\\WindowsLocal\\scripts\\. "
                            + "En attendant, le réflexe local reste actif sans lag.");
                }
            } else if (modeleReflexe == null) {
                if (!avertiModeleReflexeIntrouvable) {
                    avertiModeleReflexeIntrouvable = true;
                    noter.accept("Micro-modèle GGUF introuvable (" + c.modele_reflexe
                            + "). Indique le chemin de ton petit .gguf dans reglages.json -> \"modele_reflexe\". "
                            + "En attendant, le réflexe local reste actif sans lag.");
                }
            } else {
                avertiExeIntrouvable = false;
                avertiModeleReflexeIntrouvable = false;
                procReflexe = lancerDirect(llamaExe, modeleReflexe, hostDe(c.adresse_reflexe),
                        portDe(c.adresse_reflexe, 8081),
                        List.of("-np", "1", "-c", "2048", "--cache-reuse", "128", "--load-mode", "none",
                                "-ngl", "99", "--threads", "4"),
                        dossierLogs == null ? journal : dossierLogs.resolve("npc-llama-reflexe.log"),
                        "micro-modèle réflexes", noter);
            }
        }
        if (besoinPrincipal) {
            if (llamaExe == null) {
                if (!avertiExeIntrouvable) {
                    avertiExeIntrouvable = true;
                    noter.accept("llama-server.exe introuvable automatiquement (config : " + c.llama_exe
                            + "). Indique son vrai chemin dans reglages.json -> \"llama_exe\".");
                }
            } else {
                Path modelePrincipal = c.modele_principal != null && !c.modele_principal.isBlank()
                        ? Path.of(c.modele_principal) : null;
                if (modelePrincipal == null || !Files.exists(modelePrincipal)) {
                    noter.accept("Modèle principal introuvable : " + c.modele_principal);
                } else {
                    procPrincipal = lancerDirect(llamaExe, modelePrincipal, hostDe(c.adresse),
                            portDe(c.adresse, 8080),
                            List.of("-np", "4", "-c", "16384", "--kv-unified", "--cache-reuse", "256",
                                    "--slot-prompt-similarity", "0.1",
                                    // Pas de -ngl : llama.cpp répartit lui-même entre carte graphique et RAM
                                    "--threads", "12"),
                            dossierLogs == null ? journal : dossierLogs.resolve("npc-llama-principal.log"),
                            "modèle principal", noter);
                }
            }
        }
    }

    /** Trouve le vrai chemin de llama-server.exe sans obliger l'utilisateur à le deviner. */
    private static Path trouverLlamaExe(Reglages.Config c) {
        // 1) Chemin explicite de reglages.json
        if (c.llama_exe != null && !c.llama_exe.isBlank()) {
            Path p = Path.of(c.llama_exe);
            if (Files.exists(p)) {
                return p;
            }
        }
        // 2) Réutilise l'exécutable du processus llama-server déjà actif (ex: port 8080)
        try {
            Optional<String> actif = ProcessHandle.allProcesses()
                    .map(ProcessHandle::info)
                    .map(ProcessHandle.Info::command)
                    .flatMap(Optional::stream)
                    .filter(cmd -> cmd.toLowerCase(java.util.Locale.ROOT).endsWith("llama-server.exe")
                            || cmd.toLowerCase(java.util.Locale.ROOT).endsWith("/llama-server"))
                    .findFirst();
            if (actif.isPresent()) {
                Path p = Path.of(actif.get());
                if (Files.exists(p)) {
                    return p;
                }
            }
        } catch (RuntimeException ignored) {
            // accès processus restreint
        }
        // 3) Extrait le chemin depuis l'ancien script demarrer-moteur.ps1 du dépôt ProjectS
        for (String s : List.of(
                "C:\\WindowsLocal\\scripts\\demarrer-moteur.ps1",
                "C:\\WindowsLocal\\scripts\\demarrer-moteurs-dual.ps1"
        )) {
            Path script = Path.of(s);
            if (Files.exists(script)) {
                try {
                    Matcher m = REGEX_LLAMA_EXE.matcher(Files.readString(script));
                    if (m.find()) {
                        Path p = Path.of(m.group(1));
                        if (Files.exists(p)) {
                            return p;
                        }
                    }
                } catch (IOException ignored) {
                    // continue la recherche
                }
            }
        }
        // 4) Emplacements courants sous Windows
        String home = System.getProperty("user.home", "");
        for (String candidat : List.of(
                "C:\\WindowsLocal\\llama-server.exe",
                "C:\\WindowsLocal\\bin\\llama-server.exe",
                "C:\\WindowsLocal\\llama\\llama-server.exe",
                "C:\\WindowsLocal\\llama.cpp\\llama-server.exe",
                home + "\\llama.cpp\\build\\bin\\Release\\llama-server.exe",
                home + "\\Downloads\\llama\\llama-server.exe"
        )) {
            Path p = Path.of(candidat);
            if (Files.exists(p)) {
                return p;
            }
        }
        // 5) Recherche dans la variable PATH
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
                if (dir.isBlank()) continue;
                try {
                    Path p = Path.of(dir.trim(), "llama-server.exe");
                    if (Files.exists(p)) {
                        return p;
                    }
                } catch (RuntimeException ignored) {
                    // entrée PATH invalide
                }
            }
        }
        return null;
    }

    /** Trouve le petit modèle GGUF pour les réflexes (ou le plus petit < 3.5 Go dans C:\WindowsLocal\modeles). */
    private static Path trouverModeleReflexe(Reglages.Config c) {
        if (c.modele_reflexe != null && !c.modele_reflexe.isBlank()) {
            Path p = Path.of(c.modele_reflexe);
            if (Files.exists(p)) {
                return p;
            }
        }
        for (String dirStr : List.of("C:\\WindowsLocal\\modeles", "C:\\WindowsLocal\\models")) {
            Path dir = Path.of(dirStr);
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> s = Files.list(dir)) {
                Optional<Path> petit = s
                        .filter(p -> p.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".gguf"))
                        .filter(p -> tailleFichier(p) > 0 && tailleFichier(p) < MAX_TAILLE_MICRO_OCTETS)
                        .min(Comparator.comparingLong(Moteur::tailleFichier));
                if (petit.isPresent()) {
                    return petit.get();
                }
            } catch (IOException ignored) {
                // dossier inaccessible
            }
        }
        return null;
    }

    private static long tailleFichier(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    }

    private static void lancerViaScript(Reglages.Config c, Path script, String cible,
            Path llamaExe, Path modeleReflexe, Path journal, Path dossierLogs, Consumer<String> noter) {
        try {
            List<String> cmd = new ArrayList<>(List.of(
                    "powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                    "-File", script.toString(),
                    "-Cible", cible,
                    "-PortPrincipal", String.valueOf(portDe(c.adresse, 8080)),
                    "-PortReflexe", String.valueOf(portDe(c.adresse_reflexe, 8081))
            ));
            if (llamaExe != null) {
                cmd.add("-LlamaExe");
                cmd.add(llamaExe.toString());
            } else if (c.llama_exe != null && !c.llama_exe.isBlank()) {
                cmd.add("-LlamaExe");
                cmd.add(c.llama_exe);
            }
            if (c.modele_principal != null && !c.modele_principal.isBlank()) {
                cmd.add("-ModelPensee");
                cmd.add(c.modele_principal);
            }
            if (modeleReflexe != null) {
                cmd.add("-ModelReflexe");
                cmd.add(modeleReflexe.toString());
            } else if (c.modele_reflexe != null && !c.modele_reflexe.isBlank()) {
                cmd.add("-ModelReflexe");
                cmd.add(c.modele_reflexe);
            }
            if (dossierLogs != null) {
                cmd.add("-LogDir");
                cmd.add(dossierLogs.toString());
            }
            Process p = new ProcessBuilder(cmd)
                    .directory(script.toAbsolutePath().getParent().toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(journal.toFile())
                    .start();
            p.getOutputStream().close();
            noter.accept("Démarrage automatique lancé (" + cible + ") via " + script.getFileName()
                    + ". Logs : " + journal);
        } catch (IOException e) {
            noter.accept("Impossible de lancer le script dual : " + e.getMessage());
        }
    }

    private static Process lancerDirect(Path exe, Path model, String host, int port,
            List<String> extraArgs, Path logFile, String label, Consumer<String> noter) {
        try {
            List<String> cmd = new ArrayList<>(List.of(
                    exe.toString(),
                    "-m", model.toString(),
                    "--host", host,
                    "--port", String.valueOf(port)
            ));
            cmd.addAll(extraArgs);
            Process p = new ProcessBuilder(cmd)
                    .directory(exe.toAbsolutePath().getParent().toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(logFile.toFile())
                    .start();
            p.getOutputStream().close();
            noter.accept("Démarrage direct du " + label + " (" + exe.getFileName() + " / "
                    + model.getFileName() + ") sur " + host + ":" + port + " (logs : " + logFile + ")");
            return p;
        } catch (IOException e) {
            noter.accept("Impossible de lancer le " + label + " : " + e.getMessage());
            return null;
        }
    }

    private static void prechaufferPrincipal(Reglages.Config c, Consumer<String> noter) {
        for (int essai = 0; essai < 90; essai++) {
            if (repondUrl(c.adresse)) {
                Llama.chaufferSlot(c, c.slot_conscience, List.of(
                        new Llama.Message("system", "Conscience continue npc-llama active."),
                        new Llama.Message("user", "Salut")
                ));
                Conscience.marquerModelePret(true);
                noter.accept("Modèle principal prêt (" + c.adresse + ", slot #" + c.slot_conscience + ").");
                return;
            }
            dormir(2000);
        }
    }

    private static void prechaufferReflexe(Reglages.Config c, Consumer<String> noter) {
        for (int essai = 0; essai < 60; essai++) {
            if (repondUrl(c.adresse_reflexe)) {
                Llama.demanderMicro(c, List.of(
                        new Llama.Message("system", "Réponds par 1 mot bref."),
                        new Llama.Message("user", "bois")
                ), 4, 0.2).exceptionally(e -> "");
                noter.accept("Micro-modèle réflexes prêt (" + c.adresse_reflexe + ").");
                return;
            }
            dormir(1500);
        }
    }

    /** Watchdog dual : surveille indépendamment 8080 et 8081 et évite le spam si la config est absente. */
    private static void surveiller(Reglages.Config c, Path journal, Consumer<String> noter) {
        int echecsPrincipal = 0;
        int echecsReflexe = 0;
        while (!Thread.currentThread().isInterrupted()) {
            dormir(Math.max(15_000L, (long) (c.keepalive_secondes * 1000.0)));

            boolean principalOk = repondUrl(c.adresse);
            if (principalOk) {
                echecsPrincipal = 0;
                Conscience.marquerModelePret(true);
            } else {
                echecsPrincipal++;
                Conscience.marquerModelePret(false);
                if (echecsPrincipal >= 2 && c.demarrage_auto) {
                    if (!avertiExeIntrouvable) {
                        noter.accept("Modèle principal (" + c.adresse + ") muet : relance automatique.");
                    }
                    lancerManquants(c, journal, noter, true);
                    if (repondUrl(c.adresse)) {
                        prechaufferPrincipal(c, noter);
                    }
                    echecsPrincipal = 0;
                }
            }

            if (c.arriere_pensee_active && c.demarrage_auto_reflexe
                    && c.adresse_reflexe != null && !c.adresse_reflexe.isBlank()) {
                boolean reflexeOk = repondUrl(c.adresse_reflexe);
                if (reflexeOk) {
                    echecsReflexe = 0;
                    avertiExeIntrouvable = false;
                    avertiModeleReflexeIntrouvable = false;
                } else {
                    echecsReflexe++;
                    if (echecsReflexe >= 2 && !avertiExeIntrouvable && !avertiModeleReflexeIntrouvable) {
                        noter.accept("Micro-modèle réflexes (" + c.adresse_reflexe + ") muet : relance automatique.");
                        lancerManquants(c, journal, noter, true);
                        if (trouverLlamaExe(c) != null && trouverModeleReflexe(c) != null) {
                            prechaufferReflexe(c, noter);
                        }
                        echecsReflexe = 0;
                    }
                }
            }
        }
    }

    private static String hostDe(String url) {
        try {
            String h = URI.create(url).getHost();
            return (h == null || h.isBlank()) ? "127.0.0.1" : h;
        } catch (IllegalArgumentException e) {
            return "127.0.0.1";
        }
    }

    private static int portDe(String url, int defaut) {
        try {
            int p = URI.create(url).getPort();
            return p > 0 ? p : defaut;
        } catch (IllegalArgumentException e) {
            return defaut;
        }
    }

    private static void dormir(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean repondUrl(String adresse) {
        if (adresse == null || adresse.isBlank()) {
            return false;
        }
        try {
            HttpResponse<Void> r = HTTP.send(
                    HttpRequest.newBuilder(URI.create(adresse + "/health"))
                            .timeout(Duration.ofSeconds(3)).build(),
                    HttpResponse.BodyHandlers.discarding());
            return r.statusCode() == 200;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        }
    }
}
