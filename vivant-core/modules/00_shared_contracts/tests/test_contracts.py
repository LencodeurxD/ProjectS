from shared_contracts.audio_types import AudioChannel, AudioFramePayload
from shared_contracts.envelopes import MsgEnvelope
from shared_contracts.topics import Topic


def test_envelope_roundtrip_with_pcm_bytes():
    pcm = b"\x00\x01" * 320
    audio = AudioFramePayload(channel=AudioChannel.USER_PRIMARY, confidence=0.92, pcm_bytes=pcm)
    env = MsgEnvelope(topic=Topic.AUDIO_USER_CLEAN, source="test", seq_id=42, data=audio.model_dump())

    raw = env.pack()
    restored = MsgEnvelope.unpack(raw)

    assert restored.topic == Topic.AUDIO_USER_CLEAN
    assert restored.seq_id == 42
    assert restored.data["pcm_bytes"] == pcm
    assert restored.data["confidence"] == 0.92
