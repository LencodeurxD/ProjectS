from enum import StrEnum
from pydantic import BaseModel

SAMPLE_RATE = 16000
FRAME_MS = 20
SAMPLES_PER_FRAME = 320


class AudioChannel(StrEnum):
    USER_PRIMARY = "user_primary"
    AMBIENT_CONTEXT = "ambient_context"


class AudioFramePayload(BaseModel):
    sample_rate: int = SAMPLE_RATE
    samples: int = SAMPLES_PER_FRAME
    channel: AudioChannel = AudioChannel.USER_PRIMARY
    confidence: float = 1.0
    speaker_similarity: float = 0.0
    pcm_bytes: bytes
