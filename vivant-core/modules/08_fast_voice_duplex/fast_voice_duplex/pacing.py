"""Cadence des trames vocales par échéances absolues.

Sous Windows, une attente de 20 ms dure souvent ~31 ms (horloge à 15,6 ms) : à raison d'une attente
par trame, la voix sortait à ~32 trames/s au lieu de 50, le tampon se vidait et le son hachait.
Ici, on vise des instants précis ; une trame en retard est rattrapée par la suivante.
"""
import time
from collections.abc import Callable


class FrameClock:
    def __init__(self, period_s: float, max_lag_s: float = 0.10, now: Callable[[], float] = time.monotonic) -> None:
        self.period = period_s
        self.max_lag = max_lag_s
        self._now = now
        self._next: float | None = None

    def delay(self) -> float:
        t = self._now()
        if self._next is None or (t - self._next) > self.max_lag:
            self._next = t  # première trame, ou génération trop lente : on repart d'ici
        return max(0.0, self._next - t)

    def advance(self) -> None:
        assert self._next is not None
        self._next += self.period
