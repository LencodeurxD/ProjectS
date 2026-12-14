import time
from shared_contracts.bus_client import BusNode
from shared_contracts.config_loader import load_toml
from shared_contracts.topics import Topic
from .turn_arbiter import TurnDecision, decide_on_interruption


def main() -> None:
    cfg = load_toml("config/audio_config.toml")["duplex"]
    node = BusNode(
        "fast_voice_duplex",
        subscriptions=[Topic.AUDIO_USER_CLEAN, Topic.AUDIO_PROSODY_IN, Topic.CLOCK_STATE],
    )
    state = TurnDecision.LISTENING
    node.start_heartbeat(lambda: state.value)

    ai_arousal = 0.35
    last_user_ts = 0.0

    try:
        while True:
            msg = node.poll_one(timeout_ms=20)  # Horloge 50 Hz
            now = time.monotonic()
            if msg:
                if msg.topic == Topic.AUDIO_PROSODY_IN:
                    ai_arousal = 0.7 * ai_arousal + 0.3 * float(msg.data["arousal"])
                elif msg.topic == Topic.AUDIO_USER_CLEAN:
                    last_user_ts = now
                    if state == TurnDecision.SPEAKING:
                        decision = decide_on_interruption(ai_arousal, cfg["min_interrupt_arousal"])
                        state = decision
                        if decision == TurnDecision.YIELD:
                            node.publish(Topic.AUDIO_AI_OUT, {"cancel_pending": True})
                        node.publish(Topic.VOICE_TURN_STATE, {"state": state.value, "arousal": round(ai_arousal, 2)})

            if state != TurnDecision.LISTENING and (now - last_user_ts) > 1.2:
                state = TurnDecision.LISTENING
                node.publish(Topic.VOICE_TURN_STATE, {"state": state.value, "arousal": round(ai_arousal, 2)})
    except KeyboardInterrupt:
        pass
    finally:
        node.close()


if __name__ == "__main__":
    main()
