# Contrats du Bus Nerveux (ZeroMQ + MsgPack)

## Transport
- Loopback TCP Windows (`127.0.0.1`) pour éviter les limitations des sockets Unix sous Windows.
- Port `5550` (`XSUB`) : les modules publient ici.
- Port `5551` (`XPUB`) : les modules s'abonnent ici.
- Port `5552` (`ROUTER`) : commandes critiques avec acquittement (shutdown, reload, tier_ack).

## Format d'un message (Multipart ZeroMQ)
1. Frame 0 : `topic` (UTF-8 bytes, ex: `b"audio.mic.raw"`)
2. Frame 1 : `payload` (dict sérialisé en `msgpack`, contenant `seq_id`, `ts_ns`, `source`, `data`)

## Règle anti-engorgement
`SNDHWM = 10` et `RCVHWM = 10` sur tous les flux 50 Hz. Une trame audio vieille de > 200 ms est jetée plutôt que de créer du retard.
