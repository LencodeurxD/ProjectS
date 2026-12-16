from collections import deque

import numpy as np


class UtteranceSegmenter:
    """Découpe les trames PCM normalisées en tours de parole avec VAD énergétique."""

    def __init__(
        self,
        sample_rate: int = 16_000,
        frame_samples: int = 320,
        speech_threshold: float = 0.015,
        silence_seconds: float = 0.65,
        minimum_speech_seconds: float = 0.25,
        maximum_utterance_seconds: float = 12.0,
        pre_roll_seconds: float = 0.20,
    ) -> None:
        self.sample_rate = sample_rate
        self.frame_samples = frame_samples
        self.speech_threshold = speech_threshold
        self.silence_seconds = silence_seconds
        self.minimum_speech_frames = max(
            1, round(minimum_speech_seconds * sample_rate / frame_samples)
        )
        self.maximum_frames = max(1, round(maximum_utterance_seconds * sample_rate / frame_samples))
        self.pre_roll: deque[np.ndarray] = deque(
            maxlen=max(1, round(pre_roll_seconds * sample_rate / frame_samples))
        )
        self.frames: list[np.ndarray] = []
        self.speech_frames = 0
        self.last_speech_at: float | None = None

    def process(self, frame: np.ndarray, now: float) -> np.ndarray | None:
        samples = np.asarray(frame, dtype=np.float32).reshape(-1)
        if samples.size == 0:
            return None

        is_speech = float(np.sqrt(np.mean(np.square(samples)))) >= self.speech_threshold
        if is_speech:
            if not self.frames:
                self.frames.extend(self.pre_roll)
                self.speech_frames = 0
            self.frames.append(samples.copy())
            self.speech_frames += 1
            self.last_speech_at = now
        elif self.frames:
            self.frames.append(samples.copy())

        if self.frames and len(self.frames) >= self.maximum_frames:
            return self._finish()

        if (
            self.frames
            and self.last_speech_at is not None
            and now - self.last_speech_at >= self.silence_seconds
        ):
            return self._finish()

        if not self.frames:
            self.pre_roll.append(samples.copy())
        return None

    def tick(self, now: float) -> np.ndarray | None:
        """À appeler régulièrement, même sans nouvelle trame : le module 06 ne transmet pas les
        trames silencieuses, donc la fin de phrase ne peut être détectée que par l'horloge."""
        if (
            self.frames
            and self.last_speech_at is not None
            and now - self.last_speech_at >= self.silence_seconds
        ):
            return self._finish()
        return None

    def _finish(self) -> np.ndarray | None:
        frames = self.frames
        speech_frames = self.speech_frames
        self.frames = []
        self.speech_frames = 0
        self.last_speech_at = None
        self.pre_roll.clear()
        if speech_frames < self.minimum_speech_frames:
            return None
        return np.concatenate(frames).astype(np.float32, copy=False)
