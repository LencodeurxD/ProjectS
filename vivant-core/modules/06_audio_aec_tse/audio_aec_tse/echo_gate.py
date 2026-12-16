"""Demi-duplex : tant que l'IA parle (et un court instant après), le micro n'est pas écouté.

Nécessaire tant que l'annulation d'écho neuronale (DTLN) n'est pas branchée : sans cela, l'IA
s'entend elle-même, croit que tu l'interromps (coupure) et répond à sa propre voix (boucle).
"""


class HalfDuplexGate:
    def __init__(self, enabled: bool = True, tail_s: float = 0.35, ref_threshold: float = 0.003) -> None:
        self.enabled = enabled
        self.tail_s = tail_s
        self.ref_threshold = ref_threshold
        self._last_ai_audio: float | None = None

    def note_ref(self, ref_rms: float, now: float) -> None:
        """ref_rms = niveau du son réellement envoyé aux haut-parleurs."""
        if ref_rms >= self.ref_threshold:
            self._last_ai_audio = now

    def blocks_user(self, now: float) -> bool:
        if not self.enabled or self._last_ai_audio is None:
            return False
        return (now - self._last_ai_audio) < self.tail_s
