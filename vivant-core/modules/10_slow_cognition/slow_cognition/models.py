from enum import StrEnum

from pydantic import BaseModel, Field


class ThinkingMode(StrEnum):
    LIGHT = "LEGERE"      # échange léger : 1 passe
    NORMAL = "NORMALE"    # échange ordinaire : quelques passes
    DEEP = "PROFONDE"     # débat serré / sujet grave : 5 à 10 passes


class ThoughtContext(BaseModel):
    """Photo de tout ce que le Système Lent sait à l'instant où il réfléchit."""

    user_text: str = ""
    valence: float = 0.15
    arousal: float = 0.25
    tension: float = 0.10
    posture: str = "COMPLICE"
    mood_valence: float = 0.15
    curiosity: float = 0.70
    speech_threshold: float = 0.45
    mask_active: bool = False
    inhibition_load: float = 0.05
    attention_budget: float = 0.95
    sensory_confidence: float = 1.0  # 1.0 = entendu / vu nettement, bas = flou ou bruit
    tier: int = 1
    known_facts: list[str] = Field(default_factory=list)  # faits vérifiés (mémoire, plus tard)


class SlowIntent(BaseModel):
    """Intention envoyée au Système Rapide (topic brain.intent)."""

    thinking_id: str = ""
    summary: str
    speech_readiness: float = Field(ge=0.0, le=1.0)  # part de l'intention prête
    speech_threshold: float = 0.45
    certainty: float = Field(ge=0.0, le=1.0)
    passes_done: int
    passes_planned: int
    complete: bool
    mode: ThinkingMode
    needs_clarification: bool = False
    locked_facts: list[str] = Field(default_factory=list)
