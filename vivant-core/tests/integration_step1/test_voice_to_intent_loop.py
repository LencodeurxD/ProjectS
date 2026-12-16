"""Boucle complète avec le faux cerveau : audio.transcript -> brain.stimulus -> brain.intent.

Lance de vrais processus (bus, 08, 10, 11, 12) sur 127.0.0.1 ; aucun modèle requis.
"""
import os
import subprocess
import sys
import time
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]
MODULES = [
    ("nervous_bus.cli", "01_nervous_bus"),
    ("homeostasis_engine.main", "11_homeostasis_engine"),
    ("theory_of_mind.main", "12_theory_of_mind"),
    ("slow_cognition.main", "10_slow_cognition"),
    ("fast_voice_duplex.main", "08_fast_voice_duplex"),
]


@pytest.fixture()
def stack():
    procs = []
    for module, folder in MODULES:
        env = dict(
            os.environ,
            PYTHONPATH=os.pathsep.join(
                [str(ROOT / "modules/00_shared_contracts"), str(ROOT / "modules" / folder)]
            ),
            VIVANT_SLOW_BACKEND="fake",
        )
        procs.append(
            subprocess.Popen(
                [sys.executable, "-m", module],
                cwd=ROOT, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            )
        )
        time.sleep(0.6 if module.startswith("nervous_bus") else 0.2)
    time.sleep(1.5)  # laisse les abonnements ZeroMQ se propager
    yield
    for p in procs:
        p.terminate()
    for p in procs:
        p.wait(timeout=5)


def test_transcript_produces_intent(stack, monkeypatch):
    monkeypatch.chdir(ROOT)
    from shared_contracts.bus_client import BusNode

    node = BusNode("test_loop", subscriptions=["brain."])
    time.sleep(0.5)
    node.publish(
        "audio.transcript",
        {"text": "Salut, comment ça va ?", "confidence": 0.96,
         "stimulus_type": "USER_UTTERANCE", "intensity": 0.7},
    )
    stimulus = intent = None
    deadline = time.monotonic() + 6
    while time.monotonic() < deadline and not (stimulus and intent):
        msg = node.poll_one(100)
        if msg and msg.topic == "brain.stimulus":
            stimulus = msg
        elif msg and msg.topic == "brain.intent":
            intent = msg
    node.close()
    assert stimulus is not None, "le module 08 n'a pas relayé la transcription"
    assert stimulus.data["user_text"] == "Salut, comment ça va ?"
    assert intent is not None, "le cerveau lent n'a publié aucune intention"
    assert intent.data["speech_readiness"] >= intent.data["speech_threshold"]
