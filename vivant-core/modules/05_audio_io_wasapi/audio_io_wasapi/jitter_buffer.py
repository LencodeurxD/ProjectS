from collections import deque
import threading
import numpy as np


class OutputJitterBuffer:
    def __init__(
        self, frame_samples: int = 320, max_frames: int = 100, startup_frames: int = 5
    ) -> None:
        self.frame_samples = frame_samples
        self.startup_frames = max(1, startup_frames)
        self._q: deque[np.ndarray] = deque(maxlen=max_frames)
        self._lock = threading.Lock()
        self._primed = False

    def push(self, frame: np.ndarray) -> None:
        with self._lock:
            self._q.append(frame)

    def clear(self) -> None:
        with self._lock:
            self._q.clear()
            self._primed = False

    def pop_or_silence(self) -> np.ndarray:
        with self._lock:
            if not self._q:
                self._primed = False
                return np.zeros(self.frame_samples, dtype=np.int16)
            if not self._primed:
                if len(self._q) < self.startup_frames:
                    return np.zeros(self.frame_samples, dtype=np.int16)
                self._primed = True
            return self._q.popleft()
