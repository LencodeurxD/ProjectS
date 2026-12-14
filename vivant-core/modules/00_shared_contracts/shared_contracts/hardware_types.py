from enum import IntEnum
from pydantic import BaseModel


class HardwareTier(IntEnum):
    FULL_AWAKE = 1   # PC au repos / bureau : 100% des sens actifs
    STEP_BACK = 2    # Charge modérée : pause vision & ralentissement Slow Cog
    DEEP_SLEEP = 3   # Jeu AAA / saturation VRAM : 0 Mo VRAM libéré


class TierChangePayload(BaseModel):
    tier: HardwareTier
    vram_free_mb: float
    ram_available_mb: float
    reason: str
