import math

from fast_voice_duplex.pacing import FrameClock

TICK = 0.0156  # résolution de l'horloge d'attente sous Windows


def _simulate(seconds: float) -> int:
    t = [0.0]
    clock = FrameClock(0.020, now=lambda: t[0])
    frames = 0
    while t[0] < seconds:
        d = clock.delay()
        if d > 0:
            t[0] += math.ceil(d / TICK) * TICK  # l'attente dure toujours un multiple de 15,6 ms
        frames += 1
        clock.advance()
    return frames


def test_debit_de_50_trames_par_seconde_malgre_une_horloge_grossiere():
    assert _simulate(2.0) >= 98   # l'ancienne méthode (1 attente par trame) donnait ~64


def test_generation_trop_lente_ne_cree_pas_de_rafale():
    t = [0.0]
    clock = FrameClock(0.020, max_lag_s=0.1, now=lambda: t[0])
    clock.delay(); clock.advance()
    t[0] = 5.0                       # le modèle a mis 5 s à produire la suite
    assert clock.delay() == 0.0
    clock.advance()
    assert clock.delay() > 0         # on repart d'ici, pas de rattrapage de 250 trames
