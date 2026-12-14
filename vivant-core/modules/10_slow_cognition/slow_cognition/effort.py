"""Calcul adaptatif au moment de penser : plus c'est dur, plus on réfléchit."""
from .models import ThinkingMode, ThoughtContext


def _clip(x: float, lo: float = 0.0, hi: float = 1.0) -> float:
    return max(lo, min(hi, x))


def difficulty(ctx: ThoughtContext) -> float:
    length = _clip(len(ctx.user_text) / 400.0)
    score = (
        0.35 * ctx.tension
        + 0.25 * ctx.arousal
        + 0.20 * length
        + 0.20 * ctx.inhibition_load
    )
    return _clip(score)


def compute_effort(ctx: ThoughtContext, tier2_max_passes: int = 2) -> tuple[ThinkingMode, int]:
    d = difficulty(ctx)
    if d < 0.30:
        mode, passes = ThinkingMode.LIGHT, 1
    elif d < 0.60:
        mode, passes = ThinkingMode.NORMAL, 3
    else:
        mode, passes = ThinkingMode.DEEP, 5 + round((d - 0.60) / 0.40 * 5)

    # Budget d'attention limité : saturée, l'IA réfléchit moins longtemps.
    passes = max(1, round(passes * _clip(ctx.attention_budget, 0.2, 1.0)))

    # Palier 2 (PC un peu chargé) : on ralentit le cerveau lent.
    if ctx.tier >= 2:
        passes = min(passes, tier2_max_passes)
    return mode, passes
