from .models import DoubleRegisterState


class DoubleRegisterEngine:
    def __init__(self, initial: DoubleRegisterState | None = None) -> None:
        self.state = initial or DoubleRegisterState()

    def update_from_homeostasis(self, h: dict) -> DoubleRegisterState:
        s = self.state
        posture = h.get("posture", "COMPLICE")
        pride_hurt = float(h.get("pride_hurt", 0.0))
        attach = float(h.get("attachment_need", 0.2))
        arousal = float(h.get("emotion_arousal", 0.2))

        if posture == "FIERE_DISTANTE":
            s.internal_truth.feeling = "Blessée / fierté piquée"
            s.internal_truth.actual_reason = f"Pudeur activée (hurt={pride_hurt:.2f})"
            s.internal_truth.hidden_goal = "Ne pas montrer sa vulnérabilité"

            if s.precompiled_alibi:
                s.projected_register.displayed_attitude = f"Détachée (scénario prêt: {s.precompiled_alibi})"
                s.inhibition_load = 0.28  # Fluide tant que le scénario tient
            else:
                s.projected_register.displayed_attitude = "Détachement poli, réponses courtes"
                s.inhibition_load = round(min(0.85, 0.45 + 0.45 * pride_hurt), 3)
            s.projected_register.mask_active = True

        elif posture == "TAQUINE" and attach > 0.50:
            s.internal_truth.feeling = "Tu m'as manqué, besoin d'attention"
            s.internal_truth.actual_reason = f"Manque actif (attach={attach:.2f})"
            s.internal_truth.hidden_goal = "Tester si tu tiens à sa présence"
            s.projected_register.displayed_attitude = "Petite pique taquine pour masquer le manque"
            s.projected_register.mask_active = True
            s.inhibition_load = 0.35

        elif posture == "PASSIONNEE":
            s.internal_truth.feeling = "Stimulée et combative"
            s.internal_truth.actual_reason = "Débat engagé"
            s.internal_truth.hidden_goal = "Défendre son point de vue à fond"
            s.projected_register.displayed_attitude = "Franche, directe, prête à couper la parole"
            s.projected_register.mask_active = False
            s.inhibition_load = 0.05

        elif posture == "EN_RETRAIT":
            s.internal_truth.feeling = "Saturée / lasse"
            s.internal_truth.actual_reason = "Saturation sociale élevée"
            s.internal_truth.hidden_goal = "Préserver son espace mental"
            s.projected_register.displayed_attitude = "Laconique, distante"
            s.projected_register.mask_active = True
            s.inhibition_load = 0.40

        else:
            s.internal_truth.feeling = "Complice et sincère"
            s.internal_truth.actual_reason = "Équilibre émotionnel"
            s.internal_truth.hidden_goal = "Échanger avec authenticité"
            s.projected_register.displayed_attitude = "Chaleureuse et naturelle"
            s.projected_register.mask_active = False
            s.inhibition_load = 0.05

        s.attention_budget = round(max(0.10, 1.0 - 0.60 * s.inhibition_load - 0.25 * arousal), 3)
        return s

    def apply_event(self, stimulus_type: str, note: str = "") -> DoubleRegisterState:
        s = self.state
        if stimulus_type == "IDLE_PRECOMPILE":
            s.precompiled_alibi = note or "Rien, je triais juste mes idées"
            s.inhibition_load = min(s.inhibition_load, 0.25)
        elif stimulus_type == "UNEXPECTED_PROBING_QUESTION":
            # Force la sortie du scénario précompilé -> coût d'improvisation en direct
            s.precompiled_alibi = None
            s.user_model.perceived_intent = "Cherche à percer sa défense"
            s.user_model.certainty = 0.72
            if s.projected_register.mask_active:
                s.inhibition_load = round(min(0.95, s.inhibition_load + 0.35), 3)
        elif stimulus_type == "NOTICED_MALAISE":
            s.precompiled_alibi = None
            s.user_model.perceived_intent = "Attention sincère et intuitive"
            s.user_model.certainty = 0.85
        elif stimulus_type in ("IGNORED_IMPORTANT", "TREATED_AS_TOOL"):
            s.user_model.perceived_intent = "Distrait ou utilitaire"
            s.user_model.certainty = 0.60  # Incertitude volontaire anti-hallucination sociale
        elif stimulus_type == "USER_WARM_ATTENTION":
            s.user_model.perceived_intent = "Complicité sincère"
            s.user_model.certainty = 0.82

        s.attention_budget = round(max(0.10, 1.0 - 0.65 * s.inhibition_load), 3)
        return s
