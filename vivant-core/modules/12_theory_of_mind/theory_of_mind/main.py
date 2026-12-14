import time
from shared_contracts.bus_client import BusNode
from shared_contracts.config_loader import find_repo_root
from shared_contracts.topics import Topic
from .register_engine import DoubleRegisterEngine
from .store import TomStore


def main() -> None:
    store = TomStore(find_repo_root() / "data" / "tom_register.db")
    engine = DoubleRegisterEngine(store.load())

    node = BusNode(
        "theory_of_mind",
        subscriptions=[Topic.BRAIN_HOMEOSTASIS, Topic.BRAIN_STIMULUS],
    )
    node.start_heartbeat(lambda: "MASK_ON" if engine.state.projected_register.mask_active else "OPEN")

    last_emit = 0.0
    last_save = 0.0

    try:
        while True:
            msg = node.poll_one(timeout_ms=100)
            now = time.monotonic()
            changed = False

            if msg:
                if msg.topic == Topic.BRAIN_HOMEOSTASIS:
                    engine.update_from_homeostasis(msg.data)
                    changed = True
                elif msg.topic == Topic.BRAIN_STIMULUS:
                    engine.apply_event(msg.data.get("stimulus_type", ""), msg.data.get("note", ""))
                    changed = True

            if changed or (now - last_emit) >= 1.0:
                node.publish(Topic.BRAIN_TOM_STATE, engine.state.model_dump())
                last_emit = now

            if (now - last_save) >= 5.0:
                store.save(engine.state)
                last_save = now
    except KeyboardInterrupt:
        store.save(engine.state)
    finally:
        node.close()


if __name__ == "__main__":
    main()
