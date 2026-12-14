from shared_contracts.topics import Topic
from slow_cognition.backend import FakeBackend
from slow_cognition.effort import compute_effort
from slow_cognition.engine import SlowCognitionEngine
from slow_cognition.gating import ThinkGate
from slow_cognition.models import ThinkingMode, ThoughtContext
from slow_cognition.state import SlowState


def heated() -> ThoughtContext:
    return ThoughtContext(
        user_text="x" * 300, arousal=0.9, tension=0.8, inhibition_load=0.3, attention_budget=1.0
    )


# ---------- effort adaptatif ----------

def test_calm_exchange_is_one_light_pass():
    mode, passes = compute_effort(ThoughtContext())
    assert mode == ThinkingMode.LIGHT and passes == 1


def test_heated_debate_thinks_5_to_10_passes():
    mode, passes = compute_effort(heated())
    assert mode == ThinkingMode.DEEP
    assert 5 <= passes <= 10


def test_saturated_attention_thinks_less():
    full = compute_effort(heated())[1]
    tired = compute_effort(heated().model_copy(update={"attention_budget": 0.5}))[1]
    assert tired < full


def test_tier2_caps_passes():
    _, passes = compute_effort(heated().model_copy(update={"tier": 2}))
    assert passes <= 2


# ---------- porte de réflexion ----------

def test_no_event_means_no_thinking():
    assert ThinkGate().allow(now=10.0, last_think_ts=0.0, pending_event=False) is False


def test_tier1_up_to_4hz_tier2_slower_tier3_paused():
    g = ThinkGate()
    assert g.allow(now=0.30, last_think_ts=0.0, pending_event=True) is True   # > 0,25 s
    assert g.allow(now=0.10, last_think_ts=0.0, pending_event=True) is False  # trop tôt
    g.set_tier(2)
    assert g.allow(now=0.30, last_think_ts=0.0, pending_event=True) is False  # 1 Hz max
    assert g.allow(now=1.10, last_think_ts=0.0, pending_event=True) is True
    g.set_tier(3)
    assert g.paused is True
    assert g.allow(now=999.0, last_think_ts=0.0, pending_event=True) is False


# ---------- moteur ----------

def test_intent_grows_pass_by_pass_until_complete():
    intents = list(SlowCognitionEngine(FakeBackend()).think_stream(heated()))
    readiness = [i.speech_readiness for i in intents]
    assert readiness == sorted(readiness)
    assert intents[-1].complete is True and intents[-1].speech_readiness == 1.0
    assert all(not i.complete for i in intents[:-1])


def test_stops_early_if_pc_gets_saturated():
    calls = {"n": 0}

    def keep_going() -> bool:
        calls["n"] += 1
        return calls["n"] < 2  # autorise une seule passe de plus

    intents = list(SlowCognitionEngine(FakeBackend()).think_stream(heated(), keep_going))
    assert len(intents) == 2
    assert intents[-1].complete is False  # honnêtement incomplet


def test_never_locks_facts_it_was_not_given():
    class Inventor(FakeBackend):
        def refine(self, ctx, prev, i, n):
            r = super().refine(ctx, prev, i, n)
            r.locked_facts = ["Tu es né en 1990", "Tu aimes le café"]
            return r

    ctx = ThoughtContext(user_text="salut", known_facts=["Tu aimes le café"])
    last = list(SlowCognitionEngine(Inventor()).think_stream(ctx))[-1]
    assert last.locked_facts == ["Tu aimes le café"]  # l'invention est filtrée


def test_blurry_senses_trigger_clarification_request():
    ctx = ThoughtContext(user_text="quoi ?", sensory_confidence=0.3)
    last = list(SlowCognitionEngine(FakeBackend()).think_stream(ctx))[-1]
    assert last.needs_clarification is True


def test_confident_calm_exchange_needs_no_clarification():
    last = list(SlowCognitionEngine(FakeBackend()).think_stream(ThoughtContext()))[-1]
    assert last.needs_clarification is False


# ---------- mémoire de travail ----------

def test_new_user_text_is_notable():
    s = SlowState()
    assert s.update(Topic.BRAIN_STIMULUS, {"user_text": "Salut"}) is True
    assert s.to_context().user_text == "Salut"


def test_small_emotion_drift_is_not_notable_but_big_one_is():
    s = SlowState()
    assert s.update(Topic.BRAIN_HOMEOSTASIS, {"emotion_arousal": 0.30}) is False
    assert s.update(Topic.BRAIN_HOMEOSTASIS, {"emotion_arousal": 0.80}) is True


def test_posture_change_is_notable():
    s = SlowState()
    assert s.update(Topic.BRAIN_HOMEOSTASIS, {"posture": "FIERE_DISTANTE"}) is True


def test_tier_message_updates_tier_without_triggering_thought():
    s = SlowState()
    assert s.update(Topic.GOV_TIER_CHANGE, {"tier": 3}) is False
    assert s.tier == 3


def test_interruption_is_notable():
    s = SlowState()
    assert s.update(Topic.VOICE_TURN_STATE, {"state": "YIELD"}) is True
    assert s.update(Topic.VOICE_TURN_STATE, {"state": "LISTENING"}) is False
