import time
from shared_contracts.bus_client import BusNode
from shared_contracts.config_loader import find_repo_root
from shared_contracts.topics import Topic
from .circadian import circadian_energy_bias
from .store import ClockStore


def main() -> None:
    store = ClockStore(find_repo_root() / "data" / "clock.db")
    absence_on_boot_s = max(0.0, time.time() - store.get_last_seen())
    last_user_voice_ts = time.monotonic()

    node = BusNode("subjective_clock", subscriptions=[Topic.AUDIO_USER_CLEAN])
    node.start_heartbeat()

    try:
        while True:
            msg = node.poll_one(timeout_ms=200)
            if msg and msg.topic == Topic.AUDIO_USER_CLEAN:
                last_user_voice_ts = time.monotonic()
                store.touch_last_seen()

            node.publish(
                Topic.CLOCK_STATE,
                {
                    "absence_on_boot_s": round(absence_on_boot_s, 1),
                    "silence_s": round(time.monotonic() - last_user_voice_ts, 1),
                    "circadian_bias": circadian_energy_bias(),
                },
            )
            time.sleep(0.8)
    except KeyboardInterrupt:
        store.touch_last_seen()
    finally:
        node.close()


if __name__ == "__main__":
    main()
