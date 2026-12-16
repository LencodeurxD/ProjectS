import os
import time
import uuid

from shared_contracts.bus_client import BusNode
from shared_contracts.topics import Topic

from .backend import FakeBackend
from .engine import SlowCognitionEngine
from .gating import ThinkGate
from .state import SlowState


def build_backend():
    name = os.environ.get("VIVANT_SLOW_BACKEND", "fake")
    if name == "fake":
        print("[slow_cognition] ATTENTION : faux cerveau (aucune IA réelle).", flush=True)
        return FakeBackend()
    if name in ("llama", "llama_cpp"):
        from .llama_backend import LlamaCppBackend

        backend = LlamaCppBackend.from_env()
        if backend.ping():
            print(f"[slow_cognition] Vrai cerveau : llama-server sur {backend.base_url}", flush=True)
        else:
            print(
                f"[slow_cognition] ATTENTION : llama-server ne répond pas sur {backend.base_url}. "
                "Il termine peut-être son chargement; les prochaines demandes réessaieront.",
                flush=True,
            )
        return backend
    raise ValueError(f"VIVANT_SLOW_BACKEND inconnu : {name!r} (attendu : fake ou llama)")


def main() -> None:
    gate = ThinkGate()
    state = SlowState()
    engine = SlowCognitionEngine(build_backend())

    node = BusNode(
        "slow_cognition",
        subscriptions=[
            Topic.GOV_TIER_CHANGE,
            Topic.BRAIN_HOMEOSTASIS,
            Topic.BRAIN_TOM_STATE,
            Topic.BRAIN_STIMULUS,
            Topic.AUDIO_PROSODY_IN,
            Topic.VOICE_TURN_STATE,
        ],
    )
    node.start_heartbeat(lambda: "PAUSED" if gate.paused else f"TIER{gate.tier}")

    pending = False
    last_think = 0.0

    def handle(msg) -> bool:
        notable = state.update(msg.topic, msg.data)
        gate.set_tier(state.tier)
        return notable

    def drain_bus(timeout_ms: int) -> bool:
        """Lit TOUS les messages en attente avant de décider (évite de penser sur une
        information à moitié arrivée). Renvoie True si un événement marquant est passé."""
        notable = False
        msg = node.poll_one(timeout_ms=timeout_ms)
        count = 0
        while msg and count < 500:  # garde-fou anti-boucle infinie
            notable |= handle(msg)
            count += 1
            msg = node.poll_one(timeout_ms=0)
        return notable

    def keep_going() -> bool:
        # Entre deux passes, on regarde si le PC est devenu trop chargé.
        nonlocal pending
        if drain_bus(0):
            pending = True  # un événement marquant est arrivé pendant qu'on pensait
        return not gate.paused

    try:
        while True:
            if drain_bus(50):
                pending = True

            now = time.monotonic()
            if gate.allow(now, last_think, pending):
                pending = False
                thinking_id = uuid.uuid4().hex
                seq_at_start = state.text_seq
                for intent in engine.think_stream(
                    state.to_context(), keep_going, thinking_id=thinking_id
                ):
                    node.publish(Topic.BRAIN_INTENT, intent.model_dump(mode="json"))
                state.consume_user_text(seq_at_start)  # répondu : on n'y revient pas
                last_think = time.monotonic()
    except KeyboardInterrupt:
        pass
    finally:
        node.close()


if __name__ == "__main__":
    main()
