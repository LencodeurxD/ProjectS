"""Mémoire de travail : garde les derniers messages reçus sur le bus."""
from dataclasses import dataclass, field

from shared_contracts.topics import Topic

NOTABLE_DELTA = 0.15


@dataclass
class SlowState:
    user_text: str = ""
    valence: float = 0.15
    arousal: float = 0.25
    mood_tension: float = 0.10
    voice_tension: float = 0.0
    posture: str = "COMPLICE"
    mood_valence: float = 0.15
    curiosity: float = 0.70
    speech_threshold: float = 0.45
    mask_active: bool = False
    inhibition_load: float = 0.05
    attention_budget: float = 0.95
    sensory_confidence: float = 1.0
    tier: int = 1
    known_facts: list[str] = field(default_factory=list)
    text_seq: int = 0  # incrémenté à chaque nouvelle phrase entendue

    def consume_user_text(self, seq_at_start: int) -> None:
        """Une phrase déjà traitée ne doit plus déclencher de réponse (sinon : répétition en boucle
        à chaque changement d'émotion). Si une NOUVELLE phrase est arrivée pendant la réflexion,
        on la garde."""
        if self.text_seq == seq_at_start:
            self.user_text = ""
            self.sensory_confidence = 1.0

    def to_context(self):
        from .models import ThoughtContext

        return ThoughtContext(
            user_text=self.user_text,
            valence=self.valence,
            arousal=self.arousal,
            tension=max(self.mood_tension, self.voice_tension),
            posture=self.posture,
            mood_valence=self.mood_valence,
            curiosity=self.curiosity,
            speech_threshold=self.speech_threshold,
            mask_active=self.mask_active,
            inhibition_load=self.inhibition_load,
            attention_budget=self.attention_budget,
            sensory_confidence=self.sensory_confidence,
            tier=self.tier,
            known_facts=list(self.known_facts),
        )

    def update(self, topic: str, data: dict) -> bool:
        """Met à jour l'état. Renvoie True si l'événement est assez marquant pour penser."""
        notable = False

        if topic == Topic.BRAIN_HOMEOSTASIS:
            new_valence = float(data.get("emotion_valence", self.valence))
            new_arousal = float(data.get("emotion_arousal", self.arousal))
            new_posture = str(data.get("posture", self.posture))
            notable = (
                abs(new_valence - self.valence) >= NOTABLE_DELTA
                or abs(new_arousal - self.arousal) >= NOTABLE_DELTA
                or new_posture != self.posture
            )
            self.valence, self.arousal, self.posture = new_valence, new_arousal, new_posture
            self.mood_valence = float(data.get("mood_valence", self.mood_valence))
            self.mood_tension = float(data.get("mood_tension", self.mood_tension))
            self.curiosity = float(data.get("curiosity", self.curiosity))
            self.speech_threshold = float(data.get("speech_threshold", self.speech_threshold))

        elif topic == Topic.BRAIN_TOM_STATE:
            register = data.get("projected_register", {}) or {}
            new_mask = bool(register.get("mask_active", self.mask_active))
            notable = new_mask != self.mask_active
            self.mask_active = new_mask
            self.inhibition_load = float(data.get("inhibition_load", self.inhibition_load))
            self.attention_budget = float(data.get("attention_budget", self.attention_budget))

        elif topic == Topic.BRAIN_STIMULUS:
            text = data.get("user_text") or data.get("note") or ""
            self.user_text = str(text)
            self.text_seq += 1
            self.sensory_confidence = max(0.0, min(1.0, float(data.get("confidence", 1.0))))
            notable = True

        elif topic == Topic.AUDIO_PROSODY_IN:
            new_tension = float(data.get("tension", self.voice_tension))
            notable = new_tension >= 0.75 and self.voice_tension < 0.75
            self.voice_tension = new_tension

        elif topic == Topic.VOICE_TURN_STATE:
            notable = data.get("state") in ("YIELD", "OVERLAP")

        elif topic == Topic.GOV_TIER_CHANGE:
            self.tier = int(data.get("tier", self.tier))

        return notable
