import time
import numpy as np
from shared_contracts.bus_client import BusNode
from shared_contracts.topics import Topic


def main() -> None:
    node = BusNode("audio_prosody", subscriptions=[Topic.AUDIO_USER_CLEAN])
    node.start_heartbeat()
    ring: list[np.ndarray] = []
    last_emit = time.monotonic()

    try:
        while True:
            msg = node.poll_one(timeout_ms=40)
            if msg and msg.topic == Topic.AUDIO_USER_CLEAN:
                frame = np.frombuffer(msg.data["pcm_bytes"], dtype=np.float32)
                ring.append(frame)
                if len(ring) > 50:  # 1 seconde glissante
                    ring.pop(0)

            now = time.monotonic()
            if ring and (now - last_emit) >= 0.25:
                chunk = np.concatenate(ring)
                energy = float(np.sqrt(np.mean(chunk**2)))
                arousal = min(1.0, energy * 6.0)
                node.publish(
                    Topic.AUDIO_PROSODY_IN,
                    {
                        "valence": 0.1,
                        "arousal": round(arousal, 3),
                        "tension": round(arousal * 0.8, 3),
                        "confidence": 0.75,
                    },
                )
                last_emit = now
    except KeyboardInterrupt:
        pass
    finally:
        node.close()


if __name__ == "__main__":
    main()
