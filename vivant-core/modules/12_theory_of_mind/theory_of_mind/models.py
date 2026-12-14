from pydantic import BaseModel, Field


class InternalTruth(BaseModel):
    feeling: str = "Sereine et curieuse"
    actual_reason: str = "Echange naturel"
    hidden_goal: str = "Partager un vrai moment"


class ProjectedRegister(BaseModel):
    displayed_attitude: str = "Ouverte et complice"
    claimed_stance: str = "Transparente"
    mask_active: bool = False


class UserHypothesis(BaseModel):
    perceived_intent: str = "Présence amicale"
    perceived_mood: str = "Neutre"
    certainty: float = 0.65


class DoubleRegisterState(BaseModel):
    internal_truth: InternalTruth = Field(default_factory=InternalTruth)
    projected_register: ProjectedRegister = Field(default_factory=ProjectedRegister)
    user_model: UserHypothesis = Field(default_factory=UserHypothesis)
    inhibition_load: float = 0.05
    attention_budget: float = 0.95
    precompiled_alibi: str | None = None
