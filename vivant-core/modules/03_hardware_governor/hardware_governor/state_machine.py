from dataclasses import dataclass
from shared_contracts.hardware_types import HardwareTier


@dataclass
class GovernorThresholds:
    tier2_vram_free_mb: float = 2500.0
    tier3_vram_free_mb: float = 1500.0
    wakeup_vram_free_mb: float = 4500.0
    wakeup_stable_seconds: float = 15.0
    tier2_ram_avail_mb: float = 2200.0
    tier3_ram_avail_mb: float = 1200.0


class GovernorStateMachine:
    def __init__(self, thresholds: GovernorThresholds) -> None:
        self.t = thresholds
        self.tier = HardwareTier.FULL_AWAKE
        self._wakeup_ok_since: float | None = None

    def update(self, vram_free_mb: float, ram_avail_mb: float, now_s: float) -> tuple[HardwareTier, str | None]:
        # Descente immédiate en Palier 3 si saturation critique
        if vram_free_mb < self.t.tier3_vram_free_mb or ram_avail_mb < self.t.tier3_ram_avail_mb:
            self._wakeup_ok_since = None
            if self.tier != HardwareTier.DEEP_SLEEP:
                self.tier = HardwareTier.DEEP_SLEEP
                return self.tier, f"Saturation critique (VRAM libre={vram_free_mb:.0f} Mo)"
            return self.tier, None

        # Descente en Palier 2
        if vram_free_mb < self.t.tier2_vram_free_mb or ram_avail_mb < self.t.tier2_ram_avail_mb:
            self._wakeup_ok_since = None
            if self.tier == HardwareTier.FULL_AWAKE:
                self.tier = HardwareTier.STEP_BACK
                return self.tier, f"Marge réduite (VRAM libre={vram_free_mb:.0f} Mo)"
            return self.tier, None

        # Remontée avec hystérésis stricte pour éviter les yo-yos pendant les jeux
        if self.tier != HardwareTier.FULL_AWAKE and vram_free_mb >= self.t.wakeup_vram_free_mb:
            if self._wakeup_ok_since is None:
                self._wakeup_ok_since = now_s
            elif (now_s - self._wakeup_ok_since) >= self.t.wakeup_stable_seconds:
                self.tier = HardwareTier.FULL_AWAKE
                self._wakeup_ok_since = None
                return self.tier, "Ressources GPU stables — réveil complet"
        else:
            self._wakeup_ok_since = None

        return self.tier, None
