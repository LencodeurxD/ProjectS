import time
from shared_contracts.bus_client import BusNode
from shared_contracts.config_loader import find_repo_root, load_toml
from shared_contracts.topics import Topic
from .dynamics import HomeostasisDynamics
from .models import TemperamentProfile
from .store import HomeostasisStore


def main() -> None:
    seed = load_toml("config/personality_seed.toml")
    t = seed["temperament"]
    b = seed["baseline_homeostasis"]
    profile = TemperamentProfile(
        exclusive_attachment=t["exclusive_attachment"],
        emotional_pride_reserve=t["emotional_pride_reserve"],
        passion_frankness=t["passion_frankness"],
        affective_curiosity=t["affective_curiosity"],
        mood_inertia_half_life_hours=b["mood_inertia_half_life_hours"],
    )

    store = HomeostasisStore(find_repo_root() / "data" / "homeostasis.db")
    dyn = HomeostasisDynamics(profile, store.load())

    node = BusNode(
        "homeostasis_engine",
        subscriptions=[Topic.CLOCK_STATE, Topic.AUDIO_PROSODY_IN, Topic.BRAIN_STIMULUS],
    )
    node.start_heartbeat(lambda: dyn.state.posture.value)

    last_tick = time.monotonic()
    last_emit = 0.0
    last_save = 0.0
    silence_s = 0.0
    circadian_bias = 0.0

    try:
        while True:
            msg = node.poll_one(timeout_ms=100)
            now = time.monotonic()
            changed = False

            if msg:
                if msg.topic == Topic.CLOCK_STATE:
                    silence_s = float(msg.data.get("silence_s", 0.0))
                    circadian_bias = float(msg.data.get("circadian_bias", 0.0))
                elif msg.topic == Topic.BRAIN_STIMULUS:
                    stim = msg.data.get("stimulus_type", "")
                    intensity = float(msg.data.get("intensity", 0.7))
                    dyn.apply_stimulus(stim, intensity)
                    changed = True
                elif msg.topic == Topic.AUDIO_PROSODY_IN:
                    if float(msg.data.get("tension", 0.0)) > 0.75:
                        dyn.apply_stimulus("INTELLECTUAL_DEBATE", 0.35)
                        changed = True

            dt = now - last_tick
            if dt >= 0.2:
                dyn.tick(dt, silence_s=silence_s, circadian_bias=circadian_bias)
                last_tick = now

            if changed or (now - last_emit) >= 0.5:
                node.publish(Topic.BRAIN_HOMEOSTASIS, dyn.state.model_dump())
                last_emit = now

            if (now - last_save) >= 5.0:
                store.save(dyn.state)
                last_save = now
    except KeyboardInterrupt:
        store.save(dyn.state)
    finally:
        node.close()


if __name__ == "__main__":
    main()
