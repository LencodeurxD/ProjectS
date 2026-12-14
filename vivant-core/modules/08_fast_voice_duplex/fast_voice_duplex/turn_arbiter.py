from enum import StrEnum


class TurnDecision(StrEnum):
    LISTENING = "LISTENING"
    SPEAKING = "SPEAKING"
    YIELD = "YIELD"           # Cède la parole net
    OVERLAP_PUSH = "OVERLAP"  # Hausse le ton pour terminer sa phrase par-dessus


def decide_on_interruption(ai_arousal: float, threshold: float = 0.72) -> TurnDecision:
    if ai_arousal >= threshold:
        return TurnDecision.OVERLAP_PUSH
    return TurnDecision.YIELD
