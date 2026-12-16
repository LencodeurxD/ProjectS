from slow_cognition.state import SlowState


def test_phrase_deja_traitee_ne_redeclenche_pas_de_reponse():
    s = SlowState()
    s.update("brain.stimulus", {"user_text": "Bonjour", "confidence": 0.3})
    seq = s.text_seq
    s.consume_user_text(seq)
    assert s.user_text == ""
    assert s.sensory_confidence == 1.0  # sinon : « Peux-tu répéter ? » en boucle


def test_nouvelle_phrase_arrivee_pendant_la_reflexion_est_gardee():
    s = SlowState()
    s.update("brain.stimulus", {"user_text": "Salut"})
    seq = s.text_seq
    s.update("brain.stimulus", {"user_text": "Tu m'entends ?"})
    s.consume_user_text(seq)
    assert s.user_text == "Tu m'entends ?"


def test_meme_texte_redit_est_une_nouvelle_phrase():
    s = SlowState()
    s.update("brain.stimulus", {"user_text": "Oui"})
    seq = s.text_seq
    s.update("brain.stimulus", {"user_text": "Oui"})
    s.consume_user_text(seq)
    assert s.user_text == "Oui"
