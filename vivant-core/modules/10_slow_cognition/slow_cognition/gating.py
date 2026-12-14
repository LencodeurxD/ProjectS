"""Quand le Système Lent a-t-il le droit de penser ? (événementiel + paliers du PC)"""
import math


class ThinkGate:
    def __init__(self, max_hz: float = 4.0, tier2_max_hz: float = 1.0) -> None:
        self.max_hz = max_hz
        self.tier2_max_hz = tier2_max_hz
        self.tier = 1

    def set_tier(self, tier: int) -> None:
        self.tier = tier

    @property
    def paused(self) -> bool:
        return self.tier >= 3  # Palier 3 : sommeil profond, on ne pense plus

    def min_interval_s(self) -> float:
        if self.paused:
            return math.inf
        hz = self.tier2_max_hz if self.tier == 2 else self.max_hz
        return 1.0 / hz

    def allow(self, now: float, last_think_ts: float, pending_event: bool) -> bool:
        if self.paused or not pending_event:
            return False  # aucun calcul à vide
        return (now - last_think_ts) >= self.min_interval_s()
