from collections import deque
import threading
import numpy as np


class OutputJitterBuffer:
    def __init__(self, frame_samples: int = 320, max_frames: int = 100) -> None:
        self.frame_samples = frame_samples
        self._q: deque[np.ndarray] = deque(maxlen=max_frames)
        self._lock = threading.Lock()

    def push(self, frame: np.ndarray) -> None:
        with self._lock:
            self._q.append(frame)

    def clear(self) -> None:
        with self._lock:
            self._q.clear()

    def pop_or_silence(self) -> np.ndarray:
        with self._lock:
            if self._q:
                return self._q.popleft()
        return np.zeros(self.frame_samples, dtype=np.int16)
