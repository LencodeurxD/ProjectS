# Module 10 — Système Lent (cerveau qui réfléchit)

Le Système Lent réfléchit en arrière-plan (2 à 5 fois par seconde au maximum) et envoie
des **intentions** au Système Rapide (la voix) sur le canal `brain.intent`.

## État : Phase 1 terminée (la tuyauterie), Phase 2 à venir (le vrai cerveau)

| Phase | Contenu | État |
| :--- | :--- | :--- |
| 1 | Quand penser, combien de temps penser, publier les intentions, respecter les paliers du PC. **Faux cerveau** pour tester. | Implémenté |
| 2 | Brancher un vrai modèle (`llama.cpp` CUDA, 3B–4B Q4_K_M) à la place du faux. | À faire |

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

Le module affiche « faux cerveau » au démarrage tant que la Phase 2 n'est pas faite.
Il est inscrit dans `registry.toml` et démarré par le superviseur aux paliers 1 et 2.

## Limites connues (à traiter plus tard)

- Le module 08 relaie maintenant `audio.transcript` vers `brain.stimulus` (champ `user_text`),
  et le service `speech_transcriber` publie ces transcriptions lorsque son modèle local est disponible.
- `known_facts` est vide tant que la mémoire (module 15) n'existe pas.
- La « boucle hors-ligne » (penser entre deux conversations) n'est pas faite.
