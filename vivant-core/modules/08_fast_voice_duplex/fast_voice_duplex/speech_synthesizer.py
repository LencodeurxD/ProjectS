"""Synthèse vocale française locale, publiée en trames audio sur le bus."""

import asyncio
import logging
import queue
import threading

import numpy as np

from shared_contracts.audio_types import FRAME_MS, SAMPLE_RATE, SAMPLES_PER_FRAME
from shared_contracts.bus_client import BusNode
from shared_contracts.config_loader import find_repo_root, load_toml
from shared_contracts.topics import Topic

from .pacing import FrameClock

LOG = logging.getLogger("speech_synthesizer")


def _resample(samples: np.ndarray, source_rate: int, target_rate: int) -> np.ndarray:
    audio = np.asarray(samples, dtype=np.float32).reshape(-1)
    if source_rate == target_rate or audio.size == 0:
        return audio
    target_size = max(1, round(audio.size * target_rate / source_rate))
    old_positions = np.arange(audio.size, dtype=np.float64)
    new_positions = np.linspace(0, audio.size - 1, target_size, dtype=np.float64)
    return np.interp(new_positions, old_positions, audio).astype(np.float32)


async def _publish_stream(
    model,
    text: str,
    voice: str,
    speed: float,
    node: BusNode,
    cancel: threading.Event,
    output_lock,
    clock: FrameClock,
) -> None:
    if getattr(model, "has_timings", False):
        stream = model.create_stream(text, voice=voice, speed=speed, lang="fr-fr")
        try:
            async for samples, source_rate in stream:
                if cancel.is_set():
                    return
                await _publish_samples(samples, source_rate, node, cancel, output_lock, clock)
        finally:
            await stream.aclose()
    else:
        # Certains exports ONNX n'exposent pas encore les timings requis par create_stream.
        samples, source_rate = model.create(text, voice=voice, speed=speed, lang="fr-fr")
        if not cancel.is_set():
            await _publish_samples(samples, source_rate, node, cancel, output_lock, clock)


async def _publish_samples(
    samples: np.ndarray,
    source_rate: int,
    node: BusNode,
    cancel: threading.Event,
    output_lock,
    clock: FrameClock,
) -> None:
    pcm = np.clip(_resample(samples, source_rate, SAMPLE_RATE), -1.0, 1.0)
    pcm = (pcm * 32767.0).astype(np.int16)
    for offset in range(0, pcm.size, SAMPLES_PER_FRAME):
        delay = clock.delay()
        if delay > 0:
            if cancel.wait(delay):
                return
        elif cancel.is_set():
            return
        frame = pcm[offset:offset + SAMPLES_PER_FRAME]
        if frame.size < SAMPLES_PER_FRAME:
            frame = np.pad(frame, (0, SAMPLES_PER_FRAME - frame.size))
        with output_lock:
            if cancel.is_set():
                return
            node.publish(Topic.AUDIO_AI_OUT, {"pcm_bytes": frame.tobytes()})
        clock.advance()


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="[speech_synthesizer] %(message)s")
    cfg = load_toml("config/audio_config.toml").get("tts", {})
    node = BusNode(
        "speech_synthesizer",
        subscriptions=[Topic.BRAIN_INTENT, Topic.VOICE_TURN_STATE],
    )
    state = "LOADING"
    node.start_heartbeat(lambda: state)

    if not cfg.get("enabled", True):
        state = "DISABLED"
        model = None
        LOG.info("Désactivé dans config/audio_config.toml")
    else:
        repo_root = find_repo_root()
        model_path = repo_root / cfg.get("model_path", "models_weights/kokoro-v1.0.onnx")
        voices_path = repo_root / cfg.get("voices_path", "models_weights/voices-v1.0.bin")
        try:
            if not model_path.is_file() or not voices_path.is_file():
                raise FileNotFoundError(
                    "Modèle ou voix Kokoro absents dans models_weights/; consulte le README du module 08."
                )
            from kokoro_onnx import Kokoro

            model = Kokoro(str(model_path), str(voices_path))
            state = "READY"
            LOG.info("Modèle chargé (%s)", cfg.get("voice", "ff_siwis"))
        except Exception as exc:
            model = None
            state = "UNAVAILABLE"
            LOG.error("TTS indisponible: %s", exc)

    cancel = threading.Event()
    output_lock = threading.Lock()
    jobs: queue.Queue[tuple[str, str, float]] = queue.Queue(maxsize=1)

    def synthesize() -> None:
        assert model is not None
        while True:
            text, voice, speed = jobs.get()
            cancel.clear()
            node.publish(Topic.VOICE_TURN_STATE, {"state": "SPEAKING"})
            try:
                asyncio.run(
                    _publish_stream(model, text, voice, speed, node, cancel, output_lock, FrameClock(FRAME_MS / 1000.0))
                )
            except Exception:
                LOG.exception("Échec de synthèse vocale")
            finally:
                node.publish(Topic.VOICE_TURN_STATE, {"state": "LISTENING"})
                jobs.task_done()

    if model is not None:
        threading.Thread(target=synthesize, name="tts-inference", daemon=True).start()

    queued_thinking_ids: set[str] = set()
    try:
        while True:
            msg = node.poll_one(timeout_ms=20)
            if not msg:
                continue

            if msg.topic == Topic.VOICE_TURN_STATE:
                if msg.data.get("state") == "YIELD":
                    cancel.set()
                    with output_lock:
                        node.publish(Topic.AUDIO_AI_OUT, {"cancel_pending": True})
                    while True:
                        try:
                            jobs.get_nowait()
                            jobs.task_done()
                        except queue.Empty:
                            break
                continue

            if msg.topic != Topic.BRAIN_INTENT or model is None:
                continue

            thinking_id = str(msg.data.get("thinking_id") or f"{msg.source}:{msg.seq_id}")
            if thinking_id in queued_thinking_ids:
                continue
            readiness = float(msg.data.get("speech_readiness", 0.0))
            threshold = float(msg.data.get("speech_threshold", 0.45))
            if readiness < threshold:
                continue

            text = str(msg.data.get("summary", "")).strip()
            # Une certitude modeste ne doit pas remplacer une réponse déjà formulée par
            # la phrase fixe de clarification. Le cerveau peut répondre prudemment en
            # s'appuyant sur son résumé; le texte fixe sert uniquement de dernier recours.
            if msg.data.get("needs_clarification") and not text:
                text = str(cfg.get("clarification_text", "Je n'ai pas bien compris. Peux-tu répéter ?"))
            if not text:
                continue

            job = (
                text,
                str(cfg.get("voice", "ff_siwis")),
                float(cfg.get("speed", 1.0)),
            )
            try:
                jobs.put_nowait(job)
            except queue.Full:
                # Ne garde qu'une intention récente en attente si l'inférence est occupée.
                try:
                    jobs.get_nowait()
                    jobs.task_done()
                except queue.Empty:
                    pass
                jobs.put_nowait(job)
            queued_thinking_ids.add(thinking_id)
            if len(queued_thinking_ids) > 256:
                queued_thinking_ids.clear()
                queued_thinking_ids.add(thinking_id)
    except KeyboardInterrupt:
        cancel.set()
    finally:
        node.close()


if __name__ == "__main__":
    main()
