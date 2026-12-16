"""Diagnostic de la chaîne voix : à lancer PENDANT que Vivant Core tourne (2e fenêtre PowerShell).

    .venv\\Scripts\\python.exe scripts\\diagnose_audio.py

Affiche chaque seconde où le signal passe (micro -> 06 -> transcription -> cerveau -> voix)
et s'arrête net à la première étape cassée. Ctrl+C pour quitter.
"""
import sys
import time
from collections import defaultdict
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "modules" / "00_shared_contracts"))

from shared_contracts.bus_client import BusNode  # noqa: E402


def main() -> None:
    node = BusNode("diagnose_audio", subscriptions=[""])  # tout écouter
    time.sleep(0.5)
    count: dict[str, int] = defaultdict(int)
    mic_peak = 0.0
    clean_peak = 0.0
    states: dict[str, str] = {}
    tier = "?"
    vram = "?"
    last = time.monotonic()
    print("Écoute du bus... parle normalement (Ctrl+C pour quitter)\n", flush=True)
    try:
        while True:
            msg = node.poll_one(50)
            if msg:
                t = msg.topic
                count[t] += 1
                if t == "audio.mic.raw":
                    a = np.frombuffer(msg.data["pcm_bytes"], dtype=np.int16).astype(np.float32) / 32768
                    mic_peak = max(mic_peak, float(np.sqrt(np.mean(a * a))))
                elif t == "audio.user.clean":
                    clean_peak = max(clean_peak, float(msg.data.get("energy", 0.0)))
                elif t.startswith("sys.heartbeat."):
                    states[t.split(".", 2)[2]] = str(msg.data.get("state"))
                elif t == "gov.metrics":
                    tier = str(msg.data.get("tier"))
                    vram = f"{msg.data.get('vram_free_mb')} Mo libres"
                elif t == "audio.transcript":
                    print(f'  >>> TRANSCRIPTION : "{msg.data.get("text")}" (confiance {msg.data.get("confidence")})', flush=True)
                elif t == "brain.intent":
                    print(f'  >>> INTENTION : "{msg.data.get("summary")}" (prêt {msg.data.get("speech_readiness")} / seuil {msg.data.get("speech_threshold")}, doute={msg.data.get("needs_clarification")})', flush=True)
                elif t == "voice.turn_state":
                    print(f'  >>> TOUR DE PAROLE : {msg.data.get("state")}', flush=True)
            now = time.monotonic()
            if now - last >= 1.0:
                last = now
                print(
                    f"palier={tier} ({vram}) | micro {count['audio.mic.raw']:>3}/s niveau max {mic_peak:.3f} | "
                    f"apres-filtre-06 {count['audio.user.clean']:>3}/s niveau {clean_peak:.3f} | "
                    f"voix-IA {count['audio.ai.out']:>3}/s",
                    flush=True,
                )
                count.clear()
                mic_peak = clean_peak = 0.0
                if int(now) % 5 == 0 and states:
                    keys = ("audio_io_wasapi", "audio_aec_tse", "speech_transcriber", "speech_synthesizer", "slow_cognition")
                    print("   états : " + ", ".join(f"{k}={states.get(k, 'absent')}" for k in keys), flush=True)
    except KeyboardInterrupt:
        pass
    finally:
        node.close()


if __name__ == "__main__":
    main()
