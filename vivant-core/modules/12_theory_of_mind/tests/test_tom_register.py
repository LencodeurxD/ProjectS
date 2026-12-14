from theory_of_mind.register_engine import DoubleRegisterEngine


def test_defensive_pride_creates_mask_and_inhibition_cost():
    eng = DoubleRegisterEngine()
    state = eng.update_from_homeostasis({"posture": "FIERE_DISTANTE", "pride_hurt": 0.7, "emotion_arousal": 0.4})
    assert state.projected_register.mask_active is True
    assert state.inhibition_load > 0.5
    assert state.attention_budget < 0.65


def test_precompiled_idle_alibi_reduces_cost_until_probing_question():
    eng = DoubleRegisterEngine()
    eng.apply_event("IDLE_PRECOMPILE", "Tout va bien, je lisais")
    s1 = eng.update_from_homeostasis({"posture": "FIERE_DISTANTE", "pride_hurt": 0.7, "emotion_arousal": 0.2})
    assert s1.inhibition_load < 0.35

    s2 = eng.apply_event("UNEXPECTED_PROBING_QUESTION")
    assert s2.precompiled_alibi is None
    assert s2.inhibition_load > 0.55
    assert s2.attention_budget < 0.65
