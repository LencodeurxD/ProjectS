# Avancement (point du 14/12/2026)

## Validé (testé ici, sans GPU ni modèle)
- 34 tests passent (contrats, gouverneur, cerveau lent, homéostasie, théorie de l'esprit).
- Boucle complète avec le faux cerveau : `audio.transcript` -> module 08 -> `brain.stimulus`
  -> modules 10/11/12 -> `brain.intent` (test : `tests/integration_step1/test_voice_to_intent_loop.py`).

## Pas encore validé (à faire sur ton PC)
1. `scripts/install_slow_brain.ps1` puis un vrai `llama-server` (module 10, phase 2).
2. Modèles Whisper (extra `asr`) et Kokoro (extra `tts`) : micro -> texte -> voix.
3. Latence réelle de bout en bout et VRAM mesurée sur la RTX 3050.

## Trou identifié : rien ne produit les stimuli émotionnels
Le module 11 sait réagir à `USER_WARM_ATTENTION`, `NOTICED_MALAISE`, `IGNORED_IMPORTANT`,
`USER_LIE_DETECTED`, etc. Mais le transcripteur n'émet que `USER_UTTERANCE`, que le module 11
ignore : l'émotion ne bouge donc qu'avec la tension vocale (prosodie) et le temps.
Il faut un « perceveur » qui déduit le type de stimulus de ce que dit l'utilisateur.
Écrire des mots-clés serait du script ; la piste cohérente avec « pas de simulation » est de
le faire évaluer par le Système Lent (le LLM) puis de renvoyer le résultat vers `brain.stimulus`.
Décision à prendre avant de coder.

## Plus tard
- `known_facts` reste vide tant que le module 15 (mémoire) n'existe pas.
- Boucle hors-ligne (penser entre deux conversations) : pas faite.
- Étapes 3 et 4 (vision, avatar, mémoire, actions PC) : stubs.

## Correctifs du premier essai vocal (14/12/2026)
- Le lanceur réutilise un `llama-server` déjà actif (un 2e serveur doublait la VRAM -> Palier 3).
- Segmenteur (module 08) : la fin de phrase n'était jamais détectée, car le module 06 ne transmet
  pas le silence ; `tick()` la détecte maintenant à l'horloge (tests ajoutés).
- Module 06 : prolongation de 300 ms après chaque trame acceptée pour ne pas trouer la parole.
- `scripts/diagnose_audio.py` : montre en direct où le signal s'arrête (micro, filtre, transcription, voix).
- Voix hachée + répétition en boucle (2e essai) : (1) l'IA s'entendait elle-même -> coupures (YIELD) et
  réponses à sa propre voix ; demi-duplex ajouté au module 06 (`half_duplex` dans `config/audio_config.toml`),
  qui désactive TEMPORAIREMENT l'interruption par la voix jusqu'à l'AEC DTLN ; (2) une phrase déjà traitée
  redéclenchait une réponse à chaque changement d'émotion : elle est désormais « consommée » (module 10) ;
  (3) cadence de la voix par échéances (module 08) au lieu d'une attente de 20 ms par trame ; (4) tampon du
  bus passé de 10 à 100 messages.
