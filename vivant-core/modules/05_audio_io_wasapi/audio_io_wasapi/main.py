import time
import numpy as np
import sounddevice as sd
from shared_contracts.audio_types import FRAME_MS, SAMPLE_RATE, SAMPLES_PER_FRAME
from shared_contracts.bus_client import BusNode
from shared_contracts.topics import Topic
from .jitter_buffer import OutputJitterBuffer


def main() -> None:
    out_buf = OutputJitterBuffer(SAMPLES_PER_FRAME)
    node = BusNode("audio_io_wasapi", subscriptions=[Topic.AUDIO_AI_OUT])
    node.start_heartbeat()

    def audio_callback(indata: np.ndarray, outdata: np.ndarray, frames: int, time_info, status) -> None:
        speaker_frame = out_buf.pop_or_silence()
        outdata[:, 0] = speaker_frame
        mic_frame = indata[:, 0].copy()

        node.publish(Topic.AUDIO_SPEAKER_REF, {"pcm_bytes": speaker_frame.tobytes()})
        node.publish(Topic.AUDIO_MIC_RAW, {"pcm_bytes": mic_frame.tobytes()})

    try:
        with sd.Stream(
            samplerate=SAMPLE_RATE,
            blocksize=SAMPLES_PER_FRAME,
            channels=1,
            dtype="int16",
            latency=FRAME_MS / 1000.0,
            callback=audio_callback,
        ):
            while True:
                msg = node.poll_one(timeout_ms=10)
                if msg and msg.topic == Topic.AUDIO_AI_OUT:
                    if msg.data.get("cancel_pending"):
                        out_buf.clear()
                    elif msg.data.get("pcm_bytes"):
                        arr = np.frombuffer(msg.data["pcm_bytes"], dtype=np.int16)
                        out_buf.push(arr)
    except KeyboardInterrupt:
        pass
    finally:
        node.close()


if __name__ == "__main__":
    main()
