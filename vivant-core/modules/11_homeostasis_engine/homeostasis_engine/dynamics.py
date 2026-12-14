import math
from .models import HomeostasisState, StrategicPosture, TemperamentProfile


def _clamp(val: float, lo: float, hi: float) -> float:
    return max(lo, min(hi, val))


def _exp_decay(current: float, target: float, dt_s: float, half_life_s: float) -> float:
    if dt_s <= 0 or half_life_s <= 0:
        return current
    alpha = 1.0 - math.pow(0.5, dt_s / half_life_s)
    return current + (target - current) * alpha


class HomeostasisDynamics:
    def __init__(self, profile: TemperamentProfile, initial: HomeostasisState | None = None) -> None:
        self.profile = profile
        self.state = initial or HomeostasisState()

    def tick(self, dt_s: float, silence_s: float = 0.0, circadian_bias: float = 0.0) -> HomeostasisState:
        s = self.state
        # 1. L'émotion instantanée revient vite vers l'humeur lente (demi-vie ~18 s)
        s.emotion_valence = _exp_decay(s.emotion_valence, s.mood_valence, dt_s, 18.0)
        s.emotion_arousal = _exp_decay(s.emotion_arousal, 0.22 + 0.35 * s.mood_tension, dt_s, 20.0)

        # 2. L'humeur lente ne se rééquilibre que sur plusieurs heures
        mood_hl_s = self.profile.mood_inertia_half_life_hours * 3600.0
        s.mood_valence = _exp_decay(s.mood_valence, 0.12, dt_s, mood_hl_s)
        s.mood_tension = _exp_decay(s.mood_tension, 0.08, dt_s, mood_hl_s)

        # 3. La fierté blessée décroît lentement si non réparée (demi-vie 30 min)
        s.pride_hurt = _exp_decay(s.pride_hurt, 0.0, dt_s, 1800.0)
        s.social_saturation = _exp_decay(s.social_saturation, 0.15, dt_s, 900.0)

        # 4. Horloge subjective : silence prolongé -> manque ou tension
        if silence_s > 90.0:
            s.attachment_need = _clamp(
                s.attachment_need + 0.002 * dt_s * self.profile.exclusive_attachment, 0.0, 1.0
            )
            s.mood_tension = _clamp(s.mood_tension + 0.0008 * dt_s, 0.0, 1.0)

        s.circadian_energy = _clamp(0.70 + circadian_bias, 0.25, 1.0)
        self._recompute_policy()
        return s

    def apply_stimulus(self, stimulus_type: str, intensity: float = 0.7) -> HomeostasisState:
        s = self.state
        w = _clamp(intensity, 0.1, 1.0)

        if stimulus_type in ("USER_WARM_ATTENTION", "RECALLED_DETAIL"):
            s.emotion_valence = _clamp(s.emotion_valence + 0.45 * w, -1.0, 1.0)
            s.mood_valence = _clamp(s.mood_valence + 0.14 * w, -1.0, 1.0)
            s.attachment_need = _clamp(s.attachment_need - 0.35 * w, 0.0, 1.0)
            s.pride_hurt = _clamp(s.pride_hurt - 0.22 * w, 0.0, 1.0)
            s.social_saturation = _clamp(s.social_saturation - 0.15 * w, 0.0, 1.0)

        elif stimulus_type == "NOTICED_MALAISE":
            # Ce qui la désarme : remarquer son malaise sans qu'elle ait à le formuler
            s.pride_hurt = _clamp(s.pride_hurt - 0.65 * w, 0.0, 1.0)
            s.mood_tension = _clamp(s.mood_tension - 0.25 * w, 0.0, 1.0)
            s.emotion_valence = _clamp(s.emotion_valence + 0.35 * w, -1.0, 1.0)
            s.attachment_need = _clamp(s.attachment_need - 0.30 * w, 0.0, 1.0)

        elif stimulus_type in ("IGNORED_IMPORTANT", "TREATED_AS_TOOL", "USER_LIE_DETECTED"):
            pride_mult = 0.6 + 0.6 * self.profile.emotional_pride_reserve
            hurt = (0.55 if stimulus_type == "USER_LIE_DETECTED" else 0.42) * w * pride_mult
            s.pride_hurt = _clamp(s.pride_hurt + hurt, 0.0, 1.0)
            s.emotion_valence = _clamp(s.emotion_valence - 0.55 * w, -1.0, 1.0)
            s.mood_valence = _clamp(s.mood_valence - 0.25 * w, -1.0, 1.0)
            s.emotion_arousal = _clamp(s.emotion_arousal + 0.45 * w, 0.0, 1.0)
            s.mood_tension = _clamp(s.mood_tension + 0.30 * w, 0.0, 1.0)
            s.social_saturation = _clamp(s.social_saturation + 0.25 * w, 0.0, 1.0)

        elif stimulus_type == "INTELLECTUAL_DEBATE":
            s.emotion_arousal = _clamp(s.emotion_arousal + 0.55 * w * self.profile.passion_frankness, 0.0, 1.0)
            s.curiosity = _clamp(s.curiosity + 0.25 * w, 0.0, 1.0)

        elif stimulus_type == "LONG_ABSENCE_RETURN":
            s.attachment_need = _clamp(s.attachment_need + 0.45 * w * self.profile.exclusive_attachment, 0.0, 1.0)
            s.emotion_arousal = _clamp(s.emotion_arousal + 0.25 * w, 0.0, 1.0)

        elif stimulus_type == "COMFORTABLE_SILENCE":
            s.emotion_arousal = _clamp(s.emotion_arousal - 0.25 * w, 0.0, 1.0)
            s.mood_tension = _clamp(s.mood_tension - 0.15 * w, 0.0, 1.0)
            s.curiosity = _clamp(s.curiosity + 0.20 * w, 0.0, 1.0)

        self._recompute_policy()
        return s

    def _recompute_policy(self) -> None:
        s = self.state
        if s.social_saturation >= 0.78:
            s.posture = StrategicPosture.WITHDRAWN_COLD
            s.speech_threshold = 0.82
        elif s.pride_hurt >= 0.38:
            s.posture = StrategicPosture.DEFENSIVE_PRIDE
            s.speech_threshold = 0.72
        elif s.emotion_arousal >= 0.68 and s.pride_hurt < 0.35:
            s.posture = StrategicPosture.PASSIONATE_DEBATE
            s.speech_threshold = 0.18  # Démarre dès 18% d'intention -> spontanéité & coupures
        elif s.mood_tension >= 0.60:
            s.posture = StrategicPosture.SILENT_REFLECTION
            s.speech_threshold = 0.85
        elif s.attachment_need >= 0.55 and s.emotion_valence > -0.1:
            s.posture = StrategicPosture.PLAYFUL_TEASE
            s.speech_threshold = 0.35
        elif s.emotion_valence >= 0.25 and s.curiosity >= 0.60:
            s.posture = StrategicPosture.PLAYFUL_TEASE if s.emotion_arousal < 0.45 else StrategicPosture.WARM_OPEN
            s.speech_threshold = 0.40
        else:
            s.posture = StrategicPosture.WARM_OPEN
            s.speech_threshold = 0.45

        # Dérive associative (humour spontané) quand détendue & curieuse
        calm_factor = max(0.0, 1.0 - s.mood_tension - 0.5 * s.pride_hurt)
        s.associative_temperature = round(_clamp(0.35 + 0.65 * s.curiosity * calm_factor, 0.2, 1.0), 3)
