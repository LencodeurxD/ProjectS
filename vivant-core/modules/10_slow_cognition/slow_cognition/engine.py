from collections.abc import Callable, Iterator

from .backend import ThinkingBackend
from .effort import compute_effort
from .models import SlowIntent, ThoughtContext

DOUBT_THRESHOLD = 0.45
BLURRY_SENSES = 0.5


class SlowCognitionEngine:
    def __init__(self, backend: ThinkingBackend) -> None:
        self.backend = backend

    def think_stream(
        self,
        ctx: ThoughtContext,
        should_continue: Callable[[], bool] = lambda: True,
        thinking_id: str = "",
    ) -> Iterator[SlowIntent]:
        """Réfléchit en plusieurs passes et publie une intention après CHAQUE passe,
        pour que le Système Rapide puisse commencer à parler avant la fin."""
        mode, planned = compute_effort(ctx)
        summary = ""
        for i in range(1, planned + 1):
            if i > 1 and not should_continue():
                break  # PC saturé (palier 3) : on s'arrête là, honnêtement incomplet
            res = self.backend.refine(ctx, summary, i, planned)
            summary = res.summary
            certainty = max(0.0, min(1.0, res.certainty))
            # Anti-confabulation : seuls les faits déjà vérifiés peuvent être « verrouillés ».
            locked = [f for f in res.locked_facts if f in ctx.known_facts]
            yield SlowIntent(
                thinking_id=thinking_id,
                summary=summary,
                speech_readiness=i / planned,
                speech_threshold=ctx.speech_threshold,
                certainty=certainty,
                passes_done=i,
                passes_planned=planned,
                complete=(i == planned),
                mode=mode,
                needs_clarification=(certainty < DOUBT_THRESHOLD
                                     or ctx.sensory_confidence < BLURRY_SENSES),
                locked_facts=locked,
            )
