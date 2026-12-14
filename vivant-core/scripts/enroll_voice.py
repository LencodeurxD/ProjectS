"""Enregistre 15 secondes de ta voix pour générer l'empreinte locuteur cible."""
from pathlib import Path
import numpy as np
import sounddevice as sd

SAMPLE_RATE = 16000
DURATION_S = 15
OUT_PATH = Path("data/user_voiceprint.npy")

def main() -> None:
    OUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    print(f"Parle naturellement pendant {DURATION_S} secondes (lecture, discussion calme + ton ferme)...")
    audio = sd.rec(int(DURATION_S * SAMPLE_RATE), samplerate=SAMPLE_RATE, channels=1, dtype="float32")
    sd.wait()
    audio = audio.squeeze()
    # Placeholder spectral signature tant que le modele ECAPA ONNX n'est pas branche
    spectrum = np.abs(np.fft.rfft(audio[:SAMPLE_RATE * 2]))
    norm = spectrum / (np.linalg.norm(spectrum) + 1e-8)
    np.save(OUT_PATH, norm[:256].astype(np.float32))
    print(f"Empreinte de calibration sauvegardee dans {OUT_PATH} ({audio.shape[0]} samples).")

if __name__ == "__main__":
    main()
