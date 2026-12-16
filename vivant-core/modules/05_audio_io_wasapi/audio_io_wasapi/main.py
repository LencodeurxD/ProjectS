import time
import queue
import threading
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
    audio_frames: queue.Queue[tuple[bytes, bytes]] = queue.Queue(maxsize=10)
    stopping = threading.Event()

    def publish_audio() -> None:
        while not stopping.is_set():
            try:
                speaker_bytes, mic_bytes = audio_frames.get(timeout=0.1)
            except queue.Empty:
                continue
            try:
                node.publish(Topic.AUDIO_SPEAKER_REF, {"pcm_bytes": speaker_bytes})
                node.publish(Topic.AUDIO_MIC_RAW, {"pcm_bytes": mic_bytes})
            finally:
                audio_frames.task_done()

    publisher = threading.Thread(target=publish_audio, name="audio-bus-publisher", daemon=True)
    publisher.start()

    def audio_callback(indata: np.ndarray, outdata: np.ndarray, frames: int, time_info, status) -> None:
        speaker_frame = out_buf.pop_or_silence()
        outdata[:, 0] = speaker_frame
        mic_frame = indata[:, 0].copy()
        audio_pair = (speaker_frame.tobytes(), mic_frame.tobytes())
        try:
            audio_frames.put_nowait(audio_pair)
        except queue.Full:
            # Garde les trames les plus recentes si le bus est temporairement en retard.
            try:
                audio_frames.get_nowait()
                audio_frames.task_done()
            except queue.Empty:
                pass
            try:
                audio_frames.put_nowait(audio_pair)
            except queue.Full:
                pass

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
        stopping.set()
        publisher.join(timeout=0.5)
        node.close()


if __name__ == "__main__":
    main()
