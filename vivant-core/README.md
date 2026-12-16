# vivant-core — IA Conversationnelle Vivante (Architecture Modulaire Locale)

Dépôt de référence et socle **Étape 1** conçu pour faire tourner une IA conversationnelle full-duplex, émotionnellement cohérente et autonome sur **Windows 11** avec un budget matériel strict.

## Configuration Matérielle Cible
- **OS** : Windows 11 Famille (64 bits)
- **CPU** : Intel Core i7-12700K (12 cœurs / 20 threads) — *Audio AEC/TSE, prosodie, bus IPC, rétine différentielle, UI Automation*
- **RAM** : 16 Go (pagefile NVMe conseillé : 16–24 Go)
- **GPU Dédié** : NVIDIA GeForce RTX 3050 (8 Go VRAM) — *Système Rapide + Système Lent (budget max 5,5 Go)*
- **iGPU** : Intel UHD Graphics 770 — *Rendu avatar VRM & chambre 3D (0 Mo pris sur la RTX 3050)*
- **Stockage** : SSD NVMe 1 To — *Mémoire épisodique (.opus, .webp), SQLite, index vectoriels*

> **Avancement** : voir `docs/04_AVANCEMENT.md` (ce qui est validé, ce qui reste à tester sur le PC, trou connu sur les stimuli émotionnels).

## Architecture en Dossiers (1 Module = 1 Service Autonome)

### Étape 1 — Socle Nerveux, Gouverneur & Audio (socle présent)
| Dossier | Rôle | Cible Matérielle |
| :--- | :--- | :--- |
| `modules/00_shared_contracts` | Contrats MsgPack, topics ZeroMQ, client bus réutilisable | Tous |
| `modules/01_nervous_bus` | Broker ZeroMQ `XSUB/XPUB` + `ROUTER` sur `127.0.0.1` | CPU (< 1 % ) |
| `modules/02_supervisor_daemon` | Démon maître, watchdog, Job Objects Windows, arrêt d'urgence | CPU (< 15 Mo RAM) |
| `modules/03_hardware_governor` | Sonde `pynvml` / `psutil`, détection jeux, Paliers 1 / 2 / 3 | CPU |
| `modules/04_subjective_clock` | Temps vécu, durée d'absence, cycle circadien, SQLite | CPU |
| `modules/05_audio_io_wasapi` | Flux WASAPI 20 ms synchronisé (`mic.raw` + `speaker.ref`) | CPU |
| `modules/06_audio_aec_tse` | DTLN-AEC + ECAPA-TDNN + séparation 2 canaux (Utilisateur / Ambiant) | CPU |
| `modules/07_audio_prosody` | `emotion2vec` ONNX + F0/débit -> Valence, Arousal, Tension | CPU |
| `modules/08_fast_voice_duplex` | Horloge 50 Hz, arbitrage de tour de parole, voix streaming | GPU (< 2,0 Go) |
| `modules/09_dev_cockpit` | Cockpit terminal temps réel (Textual) pour observer tout le bus | CPU |

### Étape 2 — Double Fréquence & Psychologie (en cours)
- `modules/10_slow_cognition` : moteur d'intentions avec faux cerveau, lancé par le superviseur
- `modules/11_homeostasis_engine` : humeur lente et émotion rapide, persistées en SQLite
- `modules/12_theory_of_mind` : Double Registre, persisté en SQLite
- `speech_transcriber` découpe les trames vocales nettoyées, transcrit localement en français et publie `audio.transcript`, relayé vers `brain.stimulus` par le module 08. Le modèle et l'extra Python `asr` doivent être installés séparément.
- `speech_synthesizer` consomme `brain.intent`, respecte le seuil de parole et publie des trames Kokoro sur `audio.ai.out`. Le modèle et l'extra Python `tts` doivent être installés séparément.

### Étapes 3 à 5 — Vision, Avatar & Mémoire (stubs prêts)
- `modules/13_foveal_vision` : Capture DXGI `bettercam` + rétine différentielle + fovéa
- `modules/14_avatar_3d_godot` : Avatar VRM + chambre low-poly forcée sur Intel UHD 770
- `modules/15_episodic_memory` : Traces multimodales NVMe + résonance causale
- `modules/16_pc_actions` : Windows UI Automation + `SendInput` + Playwright + KillSwitch

---

## Publier le projet sur GitHub

Double-clique sur `Publier_GitHub.bat`. Le bouton synchronise cette copie dans `ProjectS/vivant-core/`, crée un commit et pousse la branche `main`. Au premier lancement, il peut demander l'identité Git si elle n'est pas configurée; l'authentification GitHub passe par Git Credential Manager.

Le bouton ignore les fichiers exclus par `.gitignore` et refuse les fichiers individuels de plus de 50 Mo. `.venv`, les poids de modèles, les bases de données locales, les empreintes vocales, les épisodes et les fichiers `.env` restent sur le PC. `models_weights/manifest.json`, `pyproject.toml` et les README indiquent aux autres comment récupérer ou recréer ces éléments sans les stocker sur GitHub. GitHub CLI n'est pas nécessaire; Git doit être installé et authentifié.

## Démarrage rapide sur ton PC

### 1. Installer l'environnement Windows 11
```powershell
powershell -ExecutionPolicy Bypass -File scripts/setup_windows.ps1
```

### 2. Tester les contrats et le gouverneur
```powershell
.venv\Scripts\python.exe -m pytest
```

### 3. (Facultatif) Installer le vrai cerveau lent
```powershell
powershell -ExecutionPolicy Bypass -File scripts/install_slow_brain.ps1
```
Télécharge llama.cpp (CUDA) et un modèle 4B, puis teste le tout. Sans cette étape, le module 10 utilise le faux cerveau.

### 4. Lancer la pile Étape 1
```powershell
powershell -ExecutionPolicy Bypass -File scripts/run_step1.ps1
```
