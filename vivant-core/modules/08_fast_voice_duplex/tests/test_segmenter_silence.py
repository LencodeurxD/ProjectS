import numpy as np

from fast_voice_duplex.audio_segmenter import UtteranceSegmenter

LOUD = (0.1 * np.sin(np.linspace(0, 60, 320))).astype(np.float32)


def _speak(seg, seconds=1.5, t0=0.0):
    t = t0
    for _ in range(int(seconds / 0.02)):
        assert seg.process(LOUD, t) is None
        t += 0.02
    return t


def test_phrase_finie_par_horloge_sans_trame_de_silence():
    """Le module 06 ne transmet pas le silence : seule l'horloge peut finir la phrase."""
    seg = UtteranceSegmenter()
    t = _speak(seg)
    assert seg.tick(t + 0.3) is None          # trop tôt (< 0,65 s de silence)
    out = seg.tick(t + 0.7)
    assert out is not None and out.dtype == np.float32
    assert out.size >= 1.5 * 16000 * 0.9
    assert seg.tick(t + 5.0) is None          # rien n'est transcrit deux fois


def test_bruit_trop_court_ignore():
    seg = UtteranceSegmenter()
    seg.process(LOUD, 0.0)
    assert seg.tick(2.0) is None
