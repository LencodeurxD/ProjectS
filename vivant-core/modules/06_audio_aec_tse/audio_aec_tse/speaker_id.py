from pathlib import Path
import numpy as np


class SpeakerMatcher:
    def __init__(self, voiceprint_path: Path) -> None:
        self.ref_vec: np.ndarray | None = None
        if voiceprint_path.exists():
            self.ref_vec = np.load(voiceprint_path)

    def similarity(self, frame_f32: np.ndarray) -> float:
        if self.ref_vec is None or np.max(np.abs(frame_f32)) < 0.01:
            return 0.0
        # Score rapide (à remplacer par l'inférence ECAPA-TDNN ONNX sur fenêtre glissante 1s)
        rms = float(np.sqrt(np.mean(frame_f32**2)))
        return min(1.0, 0.4 + rms * 2.5)
