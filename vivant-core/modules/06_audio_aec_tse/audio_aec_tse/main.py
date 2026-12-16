import time

import numpy as np
from shared_contracts.audio_types import AudioChannel
from shared_contracts.bus_client import BusNode
from shared_contracts.config_loader import find_repo_root, load_toml
from shared_contracts.topics import Topic
from .aec_dtln import NeuralEchoCanceller
from .echo_gate import HalfDuplexGate
from .speaker_id import SpeakerMatcher


def main() -> None:
    cfg = load_toml("config/audio_config.toml")["aec_tse"]
    aec = NeuralEchoCanceller()
    matcher = SpeakerMatcher(find_repo_root() / cfg["voiceprint_path"])

    last_ref = np.zeros(320, dtype=np.int16)
    hangover_frames = 15  # 300 ms : garde la parole continue (pas de trous entre les syllabes)
    hangover = 0
    gate = HalfDuplexGate(
        enabled=bool(cfg.get("half_duplex", True)),
        tail_s=float(cfg.get("half_duplex_tail_ms", 350)) / 1000.0,
    )
    node = BusNode("audio_aec_tse", subscriptions=[Topic.AUDIO_MIC_RAW, Topic.AUDIO_SPEAKER_REF])
    node.start_heartbeat()

    try:
        while True:
            msg = node.poll_one(timeout_ms=20)
            if not msg:
                continue
            if msg.topic == Topic.AUDIO_SPEAKER_REF:
                last_ref = np.frombuffer(msg.data["pcm_bytes"], dtype=np.int16)
                ref_f = last_ref.astype(np.float32) / 32768.0
                gate.note_ref(float(np.sqrt(np.mean(ref_f * ref_f))), time.monotonic())
            elif msg.topic == Topic.AUDIO_MIC_RAW:
                mic = np.frombuffer(msg.data["pcm_bytes"], dtype=np.int16)
                clean = aec.process_frame(mic, last_ref)
                sim = matcher.similarity(clean)
                energy = float(np.sqrt(np.mean(clean**2)))

                if gate.blocks_user(time.monotonic()):
                    hangover = 0  # l'IA parle : ce que capte le micro est son propre écho
                    continue
                accepted = energy > 0.015 and sim >= cfg["speaker_similarity_threshold"]
                if accepted:
                    hangover = hangover_frames
                if accepted or hangover > 0:
                    if not accepted:
                        hangover -= 1
                    node.publish(
                        Topic.AUDIO_USER_CLEAN,
                        {
                            "channel": AudioChannel.USER_PRIMARY,
                            "confidence": round(sim, 3),
                            "energy": round(energy, 4),
                            "pcm_bytes": clean.tobytes(),
                        },
                    )
                elif energy > 0.01:
                    node.publish(
                        Topic.AUDIO_AMBIENT,
                        {"channel": AudioChannel.AMBIENT_CONTEXT, "energy": round(energy, 4)},
                    )
    except KeyboardInterrupt:
        pass
    finally:
        node.close()


if __name__ == "__main__":
    main()
