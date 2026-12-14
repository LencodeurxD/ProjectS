# Module 08 — `fast_voice_duplex`
Système Rapide (50 Hz, budget <= 2,0 Go VRAM sur RTX 3050). Gère l'arbitrage des interruptions et relaie les transcriptions vers le cerveau lent.

## Entrée de transcription

Le service `speech_transcriber` écoute les trames flottantes normalisées sur
`audio.user.clean`, regroupe les segments jusqu'à 650 ms de silence, puis publie
`audio.transcript`. Il charge le modèle Faster-Whisper depuis le disque local sans
téléchargement automatique. Dépose le modèle CTranslate2 dans
`models_weights/faster-whisper-small-int8` et installe l'extra `asr` pour l'activer :

```powershell
.venv\Scripts\python.exe -m pip install -e ".[asr]"
```

La configuration essaie `cuda` avec `int8_float16`, puis passe automatiquement à
`cpu`/`int8` si les bibliothèques CUDA requises ne sont pas accessibles. L'ASR GPU
Windows nécessite cuBLAS pour CUDA 12 et cuDNN 9 dans `PATH`.

Le payload publié suit ce format :

```json
{
  "text": "Salut, comment ça va ?",
  "confidence": 0.96,
  "stimulus_type": "USER_UTTERANCE",
  "intensity": 0.7
}
```

Le module 08 relaie les champs vers `brain.stimulus` (`text` devient `user_text`).
`confidence` est borné entre 0 et 1 et utilisé pour signaler au Système Lent si l'entrée
est incertaine. La confiance est une estimation basée sur la probabilité de langue et
le score « no speech » de Faster-Whisper, pas une garantie de justesse du texte.

Si le paquet ou le modèle local manque, le service signale `UNAVAILABLE` dans son
heartbeat et reste désactivé sans bloquer le reste de la pile.

## Sortie vocale

Le service `speech_synthesizer` consomme `brain.intent` à partir de son seuil de
parole. Il envoie Kokoro en français (`ff_siwis`) vers `audio.ai.out` en trames
mono 16 kHz compatibles avec `audio_io_wasapi`. Les trames sont cadencées au temps
réel; un événement `YIELD` coupe la génération ou vide l'audio en attente.

Pour l'activer, installe l'extra et place le modèle ONNX et le pack de voix aux
chemins de `config/audio_config.toml`. Les fichiers sont disponibles dans les
[releases officielles de kokoro-onnx](https://github.com/thewh1teagle/kokoro-onnx/releases/tag/model-files-v1.1) :
`kokoro-v1.0.onnx` et `voices-v1.0.bin`.

```powershell
.venv\Scripts\python.exe -m pip install -e ".[tts]"
```

Le modèle Kokoro mesure environ 300 Mo (ou environ 80 Mo quantifié). `ff_siwis`
est actuellement la seule voix française du modèle; sa qualité peut être plus
limitée que celle des voix anglaises.
