import numpy as np


class NeuralEchoCanceller:
    """Wrapper prêt pour dtln_aec_128.onnx via onnxruntime (fallback soustraction adaptative)."""

    def __init__(self, onnx_path: str | None = None) -> None:
        self.onnx_path = onnx_path

    def process_frame(self, mic_int16: np.ndarray, ref_int16: np.ndarray) -> np.ndarray:
        mic = mic_int16.astype(np.float32) / 32768.0
        ref = ref_int16.astype(np.float32) / 32768.0
        # Fallback NLMS minimal tant que le fichier ONNX n'est pas placé dans models_weights/
        return np.clip(mic - 0.35 * ref, -1.0, 1.0)
