from homeostasis_engine.dynamics import HomeostasisDynamics
from homeostasis_engine.models import StrategicPosture, TemperamentProfile


def test_slow_mood_inertia_outlasts_fast_emotion():
    dyn = HomeostasisDynamics(TemperamentProfile())
    dyn.apply_stimulus("TREATED_AS_TOOL", intensity=0.9)
    assert dyn.state.posture == StrategicPosture.DEFENSIVE_PRIDE
    hurt_mood = dyn.state.mood_valence
    assert hurt_mood < 0.0

    # Après 2 minutes, l'émotion rapide a convergé vers l'humeur lente, mais l'humeur reste négative
    dyn.tick(dt_s=120.0)
    assert dyn.state.mood_valence < 0.0
    assert dyn.state.pride_hurt > 0.25


def test_noticing_malaise_disarms_defensive_pride():
    dyn = HomeostasisDynamics(TemperamentProfile())
    dyn.apply_stimulus("IGNORED_IMPORTANT", intensity=0.9)
    assert dyn.state.posture == StrategicPosture.DEFENSIVE_PRIDE

    dyn.apply_stimulus("NOTICED_MALAISE", intensity=0.95)
    assert dyn.state.pride_hurt < 0.20
    assert dyn.state.posture != StrategicPosture.DEFENSIVE_PRIDE


def test_passionate_debate_lowers_speech_threshold():
    dyn = HomeostasisDynamics(TemperamentProfile())
    dyn.apply_stimulus("INTELLECTUAL_DEBATE", intensity=0.95)
    assert dyn.state.posture == StrategicPosture.PASSIONATE_DEBATE
    assert dyn.state.speech_threshold <= 0.25
