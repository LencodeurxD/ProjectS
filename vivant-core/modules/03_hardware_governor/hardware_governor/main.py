import time
from shared_contracts.bus_client import BusNode
from shared_contracts.config_loader import load_toml
from shared_contracts.hardware_types import TierChangePayload
from shared_contracts.topics import Topic
from .gpu_probe import read_rtx3050
from .ram_probe import read_ram_available_mb
from .state_machine import GovernorStateMachine, GovernorThresholds


def main() -> None:
    cfg = load_toml("config/hardware_thresholds.toml")
    thresholds = GovernorThresholds(
        tier2_vram_free_mb=cfg["rtx_3050"]["tier2_vram_free_mb"],
        tier3_vram_free_mb=cfg["rtx_3050"]["tier3_vram_free_mb"],
        wakeup_vram_free_mb=cfg["rtx_3050"]["wakeup_vram_free_mb"],
        wakeup_stable_seconds=cfg["rtx_3050"]["wakeup_stable_seconds"],
        tier2_ram_avail_mb=cfg["system_ram"]["tier2_ram_avail_mb"],
        tier3_ram_avail_mb=cfg["system_ram"]["tier3_ram_avail_mb"],
    )
    fsm = GovernorStateMachine(thresholds)
    node = BusNode("hardware_governor")
    node.start_heartbeat(lambda: f"TIER_{fsm.tier.value}")

    interval = cfg["polling"]["interval_seconds"]
    try:
        while True:
            gpu = read_rtx3050()
            ram_mb = read_ram_available_mb()
            new_tier, reason = fsm.update(gpu.vram_free_mb, ram_mb, time.monotonic())

            node.publish(
                Topic.GOV_METRICS,
                {
                    "tier": int(new_tier),
                    "vram_free_mb": round(gpu.vram_free_mb, 1),
                    "vram_total_mb": round(gpu.vram_total_mb, 1),
                    "gpu_util_pct": gpu.gpu_util_pct,
                    "temp_c": gpu.temp_c,
                    "ram_avail_mb": round(ram_mb, 1),
                },
            )
            if reason:
                payload = TierChangePayload(
                    tier=new_tier,
                    vram_free_mb=gpu.vram_free_mb,
                    ram_available_mb=ram_mb,
                    reason=reason,
                )
                node.publish(Topic.GOV_TIER_CHANGE, payload.model_dump())
            time.sleep(interval)
    except KeyboardInterrupt:
        pass
    finally:
        node.close()


if __name__ == "__main__":
    main()
