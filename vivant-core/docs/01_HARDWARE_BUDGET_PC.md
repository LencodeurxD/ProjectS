# Budget Matériel Calibré — Machine Cible

## Spécifications exactes
- **CPU** : Intel Core i7-12700K (8 P-cores + 4 E-cores / 20 threads)
- **RAM** : 15,77 Go (~16 Go)
- **GPU** : NVIDIA GeForce RTX 3050 (8192 MiB VRAM) — Écran 1 (1080p @ 100 Hz)
- **iGPU** : Intel UHD Graphics 770 — Écran 2 (1080p @ 60 Hz)
- **NVMe** : EDILOCA EN605 1 To

## Règles de survie pour 16 Go RAM & 8 Go VRAM
1. **Pagefile Windows** : configurer 16 Go min / 24 Go max sur le NVMe pour absorber les pics de chargement CUDA.
2. **Partitionnement GPU strict** :
   - `RTX 3050` : uniquement `08_fast_voice_duplex` (~1,5–2,0 Go) + `10_slow_cognition` (~2,5–3,0 Go) + `13_foveal_vision` (~0,3 Go à la demande). Total cible <= **5,5 Go**.
   - `Intel UHD 770` : rendu de `14_avatar_3d_godot` forcé via *Paramètres Windows > Graphiques*.
3. **Seuils du Gouverneur (`config/hardware_thresholds.toml`)** :
   - **Palier 1 (Éveil complet)** : VRAM libre > 2 500 Mo et RAM libre > 2 500 Mo.
   - **Palier 2 (En retrait)** : VRAM libre < 2 500 Mo -> pause vision & ralentissement Système Lent.
   - **Palier 3 (Sommeil profond)** : VRAM libre < 1 500 Mo (lancement jeu AAA) -> sauvegarde SQLite + arrêt processus GPU en < 2 s -> **0 Mo VRAM**.
   - **Hystérésis de réveil** : attendre 15 s continues avec VRAM libre > 4 500 Mo avant de relancer.
