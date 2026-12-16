from audio_aec_tse.echo_gate import HalfDuplexGate


def test_micro_ignore_pendant_que_l_ia_parle_et_un_court_instant_apres():
    g = HalfDuplexGate(enabled=True, tail_s=0.35)
    assert not g.blocks_user(0.0)            # rien n'a encore été joué
    g.note_ref(0.08, 1.0)                    # l'IA parle
    assert g.blocks_user(1.1)
    assert g.blocks_user(1.3)                # pause entre deux mots : toujours bloqué
    assert not g.blocks_user(1.5)            # > 350 ms de silence côté haut-parleur


def test_silence_haut_parleur_ne_bloque_pas():
    g = HalfDuplexGate()
    g.note_ref(0.0, 1.0)
    assert not g.blocks_user(1.01)


def test_desactivable():
    g = HalfDuplexGate(enabled=False)
    g.note_ref(0.5, 1.0)
    assert not g.blocks_user(1.0)
