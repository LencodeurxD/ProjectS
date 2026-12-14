from enum import StrEnum
from pydantic import BaseModel


class StrategicPosture(StrEnum):
    WARM_OPEN = "COMPLICE"
    PLAYFUL_TEASE = "TAQUINE"
    PASSIONATE_DEBATE = "PASSIONNEE"
    DEFENSIVE_PRIDE = "FIERE_DISTANTE"
    WITHDRAWN_COLD = "EN_RETRAIT"
    SILENT_REFLECTION = "SILENCE_REFLEXIF"


class TemperamentProfile(BaseModel):
    exclusive_attachment: float = 0.85
    emotional_pride_reserve: float = 0.80
    passion_frankness: float = 0.85
    affective_curiosity: float = 0.82
    mood_inertia_half_life_hours: float = 4.5


class HomeostasisState(BaseModel):
    emotion_valence: float = 0.15
    emotion_arousal: float = 0.25
    mood_valence: float = 0.15
    mood_tension: float = 0.10

    attachment_need: float = 0.25
    curiosity: float = 0.70
    social_saturation: float = 0.15
    pride_hurt: float = 0.0
    circadian_energy: float = 0.75

    posture: StrategicPosture = StrategicPosture.WARM_OPEN
    speech_threshold: float = 0.45
    associative_temperature: float = 0.65
