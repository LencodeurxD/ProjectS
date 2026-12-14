# ADR-001 : ZeroMQ + MsgPack plutôt que HTTP/REST entre modules

- **Statut** : Accepté
- **Contexte** : L'audio full-duplex circule par tranches de 20 ms (50 Hz). HTTP/JSON ajoute ~3–15 ms de latence et une forte pression GC Python.
- **Décision** : Utiliser `pyzmq` (`XSUB/XPUB` sur `127.0.0.1`) avec `msgpack` binaire.
- **Conséquence** : Latence inter-processus < 0,3 ms et possibilité de couper/relancer n'importe quel module à chaud sans casser les autres.
