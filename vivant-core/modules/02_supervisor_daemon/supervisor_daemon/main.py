import time
import tomllib
from pathlib import Path
from shared_contracts.bus_client import BusNode
from shared_contracts.config_loader import find_repo_root
from shared_contracts.hardware_types import HardwareTier
from shared_contracts.topics import Topic
from .process_mgr import ModuleProcessManager


def main() -> None:
    repo_root = find_repo_root()
    reg_path = Path(__file__).parent / "registry.toml"
    with reg_path.open("rb") as f:
        specs = tomllib.load(f)["modules"]

    mgr = ModuleProcessManager(repo_root)
    current_tier = HardwareTier.FULL_AWAKE

    # 1. Démarrage prioritaire du bus avant de s'y connecter
    bus_spec = specs[0]
    mgr.start(bus_spec["name"], bus_spec["cmd"], bus_spec["pythonpath"])
    time.sleep(0.6)

    node = BusNode(
        "supervisor_daemon",
        subscriptions=[Topic.GOV_TIER_CHANGE, Topic.SYS_HEARTBEAT, Topic.SYS_SHUTDOWN],
    )
    node.start_heartbeat(lambda: f"TIER_{current_tier.value}")

    for spec in specs[1:]:
        mgr.start(spec["name"], spec["cmd"], spec["pythonpath"])

    try:
        while True:
            msg = node.poll_one(timeout_ms=100)
            if msg and msg.topic == Topic.SYS_SHUTDOWN:
                print("[supervisor] Arrêt demandé", flush=True)
                break
            if msg and msg.topic == Topic.GOV_TIER_CHANGE:
                new_tier = HardwareTier(msg.data["tier"])
                if new_tier != current_tier:
                    current_tier = new_tier
                    for spec in specs[1:]:
                        if current_tier > spec["min_tier_to_run"]:
                            mgr.stop(spec["name"])
                        else:
                            mgr.start(spec["name"], spec["cmd"], spec["pythonpath"])
    except KeyboardInterrupt:
        pass
    finally:
        node.close()
        mgr.stop_all()


if __name__ == "__main__":
    main()
