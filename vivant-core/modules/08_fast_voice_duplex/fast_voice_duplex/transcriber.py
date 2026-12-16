"""Service STT local : trames audio nettoyées -> transcriptions sur le bus."""

import logging
import os
import queue
import threading
import time
from pathlib import Path

import numpy as np

from shared_contracts.audio_types import SAMPLE_RATE, SAMPLES_PER_FRAME
from shared_contracts.bus_client import BusNode
from shared_contracts.config_loader import find_repo_root, load_toml
from shared_contracts.topics import Topic

from .audio_segmenter import UtteranceSegmenter

LOG = logging.getLogger("speech_transcriber")


def _load_model(model_path: Path, device: str, compute_type: str, cpu_threads: int = 0):
    if not model_path.is_dir():
        raise FileNotFoundError(
            f"Modèle absent: {model_path}. Place le modèle CTranslate2 local à cet endroit."
        )
    try:
        from faster_whisper import WhisperModel
    except ImportError as exc:
        raise RuntimeError(
            "Dépendance manquante. Installe l'extra avec: "
            'python -m pip install -e ".[asr]"'
        ) from exc
    return WhisperModel(
        str(model_path),
        device=device,
        compute_type=compute_type,
        local_files_only=True,
        cpu_threads=cpu_threads,
        num_workers=1,
    )


def _transcribe(model, audio: np.ndarray) -> dict | None:
    segments, info = model.transcribe(
        audio,
        language="fr",
        beam_size=1,
        vad_filter=True,
        condition_on_previous_text=False,
        no_speech_threshold=0.6,
    )
    parts = list(segments)
    text = " ".join(part.text.strip() for part in parts if part.text.strip()).strip()
    if not text:
        return None

    no_speech = sum(float(part.no_speech_prob) for part in parts) / len(parts)
    confidence = max(0.0, min(1.0, float(info.language_probability) * (1.0 - no_speech)))
    return {
        "text": text,
        "confidence": round(confidence, 3),
        "language": info.language,
        "duration_s": round(len(audio) / SAMPLE_RATE, 2),
        "stimulus_type": "USER_UTTERANCE",
        "intensity": 0.7,
    }


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="[speech_transcriber] %(message)s")
    cfg = load_toml("config/audio_config.toml").get("asr", {})
    node = BusNode("speech_transcriber", subscriptions=[Topic.AUDIO_USER_CLEAN])
    state = "LOADING"
    node.start_heartbeat(lambda: state)

    if not cfg.get("enabled", True):
        state = "DISABLED"
        LOG.info("Désactivé dans config/audio_config.toml")
    else:
        repo_root = find_repo_root()
        model_path = repo_root / cfg.get("model_path", "models_weights/faster-whisper-small-int8")
        device = os.environ.get("VIVANT_ASR_DEVICE", cfg.get("device", "cuda"))
        compute_type = os.environ.get(
            "VIVANT_ASR_COMPUTE_TYPE", cfg.get("compute_type", "int8_float16")
        )
        cpu_threads = int(cfg.get("cpu_threads", 8))
        try:
            model = _load_model(model_path, device, compute_type, cpu_threads)
            state = "READY"
            LOG.info("Modèle chargé (%s, %s)", device, compute_type)
        except Exception as exc:
            model = None
            state = "UNAVAILABLE"
            LOG.error("STT indisponible: %s", exc)

    utterances: queue.Queue[np.ndarray] = queue.Queue(maxsize=2)
    segmenter = UtteranceSegmenter(
        sample_rate=SAMPLE_RATE,
        frame_samples=SAMPLES_PER_FRAME,
        speech_threshold=float(cfg.get("speech_threshold", 0.015)),
        silence_seconds=float(cfg.get("silence_seconds", 0.65)),
        minimum_speech_seconds=float(cfg.get("minimum_speech_seconds", 0.25)),
        maximum_utterance_seconds=float(cfg.get("maximum_utterance_seconds", 12.0)),
        pre_roll_seconds=float(cfg.get("pre_roll_seconds", 0.20)),
    )

    def infer() -> None:
        nonlocal model, device, state
        assert model is not None
        while True:
            audio = utterances.get()
            try:
                result = _transcribe(model, audio)
                if result:
                    node.publish(Topic.AUDIO_TRANSCRIPT, result)
            except Exception as exc:
                if device == "cuda" and cfg.get("fallback_to_cpu", True):
                    LOG.warning("ASR GPU indisponible (%s); repli vers CPU int8", exc)
                    try:
                        model = _load_model(model_path, "cpu", "int8", cpu_threads)
                        device = "cpu"
                        state = "FALLBACK_CPU"
                        result = _transcribe(model, audio)
                        if result:
                            node.publish(Topic.AUDIO_TRANSCRIPT, result)
                    except Exception:
                        LOG.exception("Échec du repli ASR CPU")
                else:
                    LOG.exception("Échec de transcription d'un segment audio")
            finally:
                utterances.task_done()

    if model is not None:
        threading.Thread(target=infer, name="asr-inference", daemon=True).start()

    try:
        while True:
            msg = node.poll_one(timeout_ms=20)
            if model is not None:
                # Fin de phrase par l'horloge : aucune trame n'arrive pendant ton silence.
                ended = segmenter.tick(time.monotonic())
                if ended is not None:
                    try:
                        utterances.put_nowait(ended)
                    except queue.Full:
                        LOG.warning("File d'inférence pleine; segment ignoré pour garder la latence basse")
            if not msg or msg.topic != Topic.AUDIO_USER_CLEAN:
                continue
            if model is None:
                continue

            pcm = np.frombuffer(msg.data["pcm_bytes"], dtype=np.float32)
            utterance = segmenter.process(pcm, time.monotonic())
            if utterance is not None:
                try:
                    utterances.put_nowait(utterance)
                except queue.Full:
                    LOG.warning("File d'inférence pleine; segment ignoré pour garder la latence basse")
    except KeyboardInterrupt:
        pass
    finally:
        node.close()


if __name__ == "__main__":
    main()
