# ADR-002 : WASAPI local direct avant WebRTC

- **Statut** : Accepté (Étape 1)
- **Contexte** : Tous les modules tournent sur le même PC Windows 11. WebRTC ajoute encodage/décodage Opus + ICE/DTLS inutiles en local pur.
- **Décision** : Utiliser `sounddevice` (PortAudio WASAPI) synchronisé en local sur trames 20 ms, tout en gardant l'interface abstraite pour pouvoir greffer un pont WebRTC si un micro distant est utilisé plus tard.
