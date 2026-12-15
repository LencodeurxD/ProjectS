# Module 10 — Système Lent (cerveau qui réfléchit)

Le Système Lent réfléchit en arrière-plan (2 à 5 fois par seconde au maximum) et envoie
des **intentions** au Système Rapide (la voix) sur le canal `brain.intent`.

## État : Phase 1 terminée (la tuyauterie), Phase 2 codée (à valider avec un vrai serveur)

| Phase | Contenu | État |
| :--- | :--- | :--- |
| 1 | Quand penser, combien de temps penser, publier les intentions, respecter les paliers du PC. **Faux cerveau** pour tester. | Implémenté |
| 2 | Brancher un vrai modèle (`llama.cpp` CUDA, 3B–4B Q4_K_M) à la place du faux. | Codé, testé avec un faux serveur ; pas encore essayé avec un vrai `llama-server` |

## Ce que fait le module

- **Penser seulement quand il se passe quelque chose** : nouveau message de l'utilisateur,
  gros changement d'émotion, changement de posture, voix tendue, interruption. Sinon, il dort.
- **Plus c'est dur, plus il réfléchit** : 1 passe pour une discussion légère, 5 à 10 passes
  pour un débat serré. Si l'attention est saturée, il réfléchit moins longtemps.
- **Une intention après chaque passe** (`speech_readiness` de 0 à 1) : la voix peut commencer
  à parler avant la fin de la réflexion (voir `speech_threshold`).
- **Respecte le PC** : Palier 1 = jusqu'à 4 fois/s ; Palier 2 = 1 fois/s et 2 passes max ;
  Palier 3 (jeu lancé) = totalement en pause, et s'arrête même en pleine réflexion.
- **Pas d'invention** : seuls les faits déjà vérifiés (`known_facts`) peuvent être « verrouillés ».
- **Doute assumé** : si la certitude est basse ou si les sens sont flous, `needs_clarification`
  passe à vrai (l'IA demande de répéter plutôt que d'inventer).

## Canaux du bus

- Écoute : `gov.tier_change`, `brain.homeostasis`, `brain.tom_state`, `brain.stimulus`,
  `audio.prosody.in`, `voice.turn_state`
- Publie : `brain.intent` (nouveau canal ajouté dans `shared_contracts/topics.py`)

## Lancer

```powershell
.venv\Scripts\python.exe -m pytest modules/10_slow_cognition/tests
```

Par défaut, le module affiche « faux cerveau » au démarrage.

## Activer le vrai cerveau (phase 2)

Une seule commande installe tout (llama.cpp CUDA + modèle 4B Q4_K_M, avec vérification et test réel) :

```powershell
powershell -ExecutionPolicy Bypass -File scripts/install_slow_brain.ps1
```

Ensuite, `Lancer_Vivant_Core.bat` démarre `llama-server` tout seul (port 8089), passe le module 10
sur le vrai cerveau et arrête le serveur à la fermeture. Pour revenir au faux cerveau :
`set VIVANT_SLOW_BACKEND=fake` avant de lancer.

Options du script : `-Modele qwen3-4b` (défaut, sans mode « réflexion », ~2,5 Go) ou `qwen3.5-4b`
(plus récent, ~3 Go), `-Contexte`, `-Port`, `-Cuda12`, `-Force`, `-SansTest`.
Le script mesure la VRAM réellement prise par le cerveau lent et la compare au budget (3,5 Go).

À la main, sans le script : `VIVANT_SLOW_BACKEND=llama`, `VIVANT_LLAMA_URL`
(défaut `http://127.0.0.1:8080`), `VIVANT_LLAMA_MODEL`, `VIVANT_LLAMA_TIMEOUT` (secondes, défaut 20).

Points à connaître :

- Le module 08 **prononce `summary` tel quel**, une seule fois par réflexion. Le vrai backend
  écrit donc directement la phrase à dire (1 à 2 phrases, première personne), pas une description.
- Si `user_text` est vide, le modèle n'est pas appelé et `summary` reste vide (silence).
- Si le serveur est absent ou répond n'importe quoi, la certitude tombe à 0 : l'IA dit
  « Peux-tu répéter ? » au lieu d'inventer.
- Le modèle ne peut « verrouiller » que des faits de `known_facts` (il donne des numéros,
  le moteur renvoie le texte exact).
Il est inscrit dans `registry.toml` et démarré par le superviseur aux paliers 1 et 2.

## Limites connues (à traiter plus tard)

- Le module 08 relaie maintenant `audio.transcript` vers `brain.stimulus` (champ `user_text`),
  et le service `speech_transcriber` publie ces transcriptions lorsque son modèle local est disponible.
- `known_facts` est vide tant que la mémoire (module 15) n'existe pas.
- La « boucle hors-ligne » (penser entre deux conversations) n'est pas faite.
