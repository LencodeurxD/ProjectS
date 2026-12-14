# vivant-core — IA Conversationnelle Vivante (Architecture Modulaire Locale)

Dépôt de référence et socle **Étape 1** conçu pour faire tourner une IA conversationnelle full-duplex, émotionnellement cohérente et autonome sur **Windows 11** avec un budget matériel strict.

## Configuration Matérielle Cible
- **OS** : Windows 11 Famille (64 bits)
- **CPU** : Intel Core i7-12700K (12 cœurs / 20 threads) — *Audio AEC/TSE, prosodie, bus IPC, rétine différentielle, UI Automation*
- **RAM** : 16 Go (pagefile NVMe conseillé : 16–24 Go)
- **GPU Dédié** : NVIDIA GeForce RTX 3050 (8 Go VRAM) — *Système Rapide + Système Lent (budget max 5,5 Go)*
- **iGPU** : Intel UHD Graphics 770 — *Rendu avatar VRM & chambre 3D (0 Mo pris sur la RTX 3050)*
- **Stockage** : SSD NVMe 1 To — *Mémoire épisodique (.opus, .webp), SQLite, index vectoriels*

## Architecture en Dossiers (1 Module = 1 Service Autonome)

### Étape 1 — Socle Nerveux, Gouverneur & Audio Full-Duplex (Implémenté)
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

### Étapes 2 à 5 — Cerveau Lent, Homéostasie, Vision, Avatar & Mémoire (Stubs prêts)
- `modules/10_slow_cognition` : Système Lent `llama.cpp` CUDA (3B–4B Q4_K_M)
- `modules/11_homeostasis_engine` : Inférence active, humeur lente vs émotion rapide
- `modules/12_theory_of_mind` : Double Registre (Vérité Interne / Registre Projeté) & Idle Loop
- `modules/13_foveal_vision` : Capture DXGI `bettercam` + rétine différentielle + fovéa
- `modules/14_avatar_3d_godot` : Avatar VRM + chambre low-poly forcée sur Intel UHD 770
- `modules/15_episodic_memory` : Traces multimodales NVMe + résonance causale
- `modules/16_pc_actions` : Windows UI Automation + `SendInput` + Playwright + KillSwitch

---

## Démarrage Rapide sur ton PC

### 1. Mettre ce dossier sur GitHub (Recommandé via Git CLI pour garder `.github/` et `.gitignore`)
```powershell
cd C:\Dev\vivant-core
git init -b main
git add .
git commit -m "chore: initial vivant-core modular blueprint (step 1)"
gh repo create vivant-core --private --source=. --remote=origin --push
```

### 2. Installer l'environnement Windows 11
```powershell
powershell -ExecutionPolicy Bypass -File scripts/setup_windows.ps1
```

### 3. Tester les contrats et le gouverneur
```powershell
.venv\Scripts\python.exe -m pytest
```

### 4. Lancer la pile Étape 1
```powershell
powershell -ExecutionPolicy Bypass -File scripts/run_step1.ps1
```
