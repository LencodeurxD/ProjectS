from shared_contracts.hardware_types import HardwareTier
from hardware_governor.state_machine import GovernorStateMachine, GovernorThresholds


def test_step1_governor_protects_rtx3050():
    fsm = GovernorStateMachine(GovernorThresholds())
    tier, _ = fsm.update(vram_free_mb=1200.0, ram_avail_mb=5000.0, now_s=1.0)
    assert tier == HardwareTier.DEEP_SLEEP
