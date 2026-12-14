import time
from typing import Any
import msgpack
from pydantic import BaseModel, Field


class MsgEnvelope(BaseModel):
    topic: str
    source: str
    seq_id: int = 0
    ts_ns: int = Field(default_factory=time.monotonic_ns)
    data: dict[str, Any] = Field(default_factory=dict)

    def pack(self) -> bytes:
        return msgpack.packb(self.model_dump(), use_bin_type=True)

    @classmethod
    def unpack(cls, raw: bytes) -> "MsgEnvelope":
        decoded = msgpack.unpackb(raw, raw=False)
        return cls.model_validate(decoded)
