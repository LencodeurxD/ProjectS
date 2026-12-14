from shared_contracts.hardware_types import HardwareTier
from hardware_governor.state_machine import GovernorStateMachine, GovernorThresholds


def test_tier3_drop_and_hysteresis_wakeup():
    fsm = GovernorStateMachine(GovernorThresholds())
    assert fsm.tier == HardwareTier.FULL_AWAKE

    # Jeu lancé -> passage immédiat en Palier 3
    tier, reason = fsm.update(vram_free_mb=1100, ram_avail_mb=6000, now_s=10.0)
    assert tier == HardwareTier.DEEP_SLEEP
    assert reason is not None

    # Jeu fermé mais < 15 s -> reste endormie (hystérésis)
    tier, _ = fsm.update(vram_free_mb=5200, ram_avail_mb=6000, now_s=12.0)
    assert tier == HardwareTier.DEEP_SLEEP

    # Après 15 s stables -> réveil
    tier, reason = fsm.update(vram_free_mb=5200, ram_avail_mb=6000, now_s=28.0)
    assert tier == HardwareTier.FULL_AWAKE
    assert reason is not None
