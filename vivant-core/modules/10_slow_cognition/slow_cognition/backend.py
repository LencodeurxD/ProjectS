"""Le « cerveau » qui réfléchit vraiment. Ici : une interface + un faux cerveau pour tester."""
from typing import Protocol

from pydantic import BaseModel, Field

from .models import ThoughtContext


class BackendResult(BaseModel):
    summary: str
    certainty: float
    locked_facts: list[str] = Field(default_factory=list)


class ThinkingBackend(Protocol):
    def refine(
        self, ctx: ThoughtContext, previous_summary: str, pass_index: int, passes_planned: int
    ) -> BackendResult: ...


class FakeBackend:
    """Faux cerveau : aucune IA, aucun GPU. Sert à tester toute la tuyauterie."""

    def refine(
        self, ctx: ThoughtContext, previous_summary: str, pass_index: int, passes_planned: int
    ) -> BackendResult:
        if ctx.user_text:
            summary = f"Répondre à « {ctx.user_text[:60]} » en posture {ctx.posture}"
        else:
            summary = f"Rester à l'écoute (posture {ctx.posture})"
        certainty = 0.40 + 0.12 * pass_index - 0.25 * ctx.tension
        return BackendResult(
            summary=summary,
            certainty=max(0.0, min(0.95, certainty)),
            locked_facts=list(ctx.known_facts[:pass_index]),
        )
