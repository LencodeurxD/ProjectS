"""Scénario du bug : l'IA répondait de nouveau, mot pour mot, à chaque changement d'émotion."""
from slow_cognition.backend import BackendResult
from slow_cognition.engine import SlowCognitionEngine
from slow_cognition.state import SlowState


class EchoBackend:
    """Comme le vrai backend : sans parole à traiter, il ne dit rien."""

    def refine(self, ctx, previous_summary, pass_index, passes_planned):
        if not ctx.user_text.strip():
            return BackendResult(summary="", certainty=0.5)
        return BackendResult(summary=f"Réponse à : {ctx.user_text}", certainty=0.9)


def _think(engine, state):
    seq = state.text_seq
    intents = list(engine.think_stream(state.to_context(), thinking_id="t"))
    state.consume_user_text(seq)
    return [i.summary for i in intents]


def test_une_phrase_n_est_repondue_qu_une_fois():
    state, engine = SlowState(), SlowCognitionEngine(EchoBackend())
    state.update("brain.stimulus", {"user_text": "Bonjour", "confidence": 0.9})
    assert _think(engine, state) == ["Réponse à : Bonjour"]

    # événements marquants ultérieurs : changement d'émotion, coupure de parole, voix tendue
    assert state.update("brain.homeostasis", {"emotion_valence": 0.9, "posture": "PASSIONATE_DEBATE"})
    assert _think(engine, state) == [""]
    assert state.update("voice.turn_state", {"state": "YIELD"})
    assert _think(engine, state) == [""]
