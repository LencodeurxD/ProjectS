import time
from textual.app import App, ComposeResult
from textual.containers import Grid
from textual.widgets import Header, Footer, Input, Static
from shared_contracts.bus_client import BusNode
from shared_contracts.topics import Topic

COMMAND_MAP = {
    "/warm": ("USER_WARM_ATTENTION", 0.75, "Attention chaleureuse et sincère"),
    "/detail": ("RECALLED_DETAIL", 0.85, "Rappel d'un détail ancien"),
    "/notice": ("NOTICED_MALAISE", 0.90, "L'utilisateur remarque son malaise"),
    "/ignore": ("IGNORED_IMPORTANT", 0.80, "Sujet important ignoré"),
    "/tool": ("TREATED_AS_TOOL", 0.85, "Traitée comme un outil jetable"),
    "/lie": ("USER_LIE_DETECTED", 0.95, "Mensonge détecté"),
    "/debate": ("INTELLECTUAL_DEBATE", 0.85, "Débat passionné"),
    "/probe": ("UNEXPECTED_PROBING_QUESTION", 0.90, "Question directe sur ce qu'elle cache"),
    "/absent": ("LONG_ABSENCE_RETURN", 0.80, "Retour après une longue absence"),
    "/calm": ("COMFORTABLE_SILENCE", 0.60, "Complicité calme"),
    "/idle": ("IDLE_PRECOMPILE", 0.70, "Simulation hors-ligne d'un scénario"),
}


class VivantCockpit(App):
    CSS = """
    Screen { layout: vertical; }
    #grid { layout: grid; grid-size: 2; grid-gutter: 1; height: 1fr; padding: 1; }
    .panel { border: solid #3b82f6; padding: 1; height: 100%; }
    #stim_input { dock: bottom; margin: 0 1 1 1; border: solid #10b981; }
    """

    def compose(self) -> ComposeResult:
        yield Header(show_clock=True)
        with Grid(id="grid"):
            yield Static("En attente des modules...", id="modules", classes="panel")
            yield Static("RTX 3050 & RAM...", id="hardware", classes="panel")
            yield Static("En attente de 11_homeostasis_engine...", id="homeostasis", classes="panel")
            yield Static("En attente de 12_theory_of_mind...", id="tom", classes="panel")
        yield Input(
            placeholder="Tester le cerveau : /warm /debate /ignore /notice /lie /probe /absent /idle",
            id="stim_input",
        )
        yield Footer()

    def on_mount(self) -> None:
        self.node = BusNode(
            "dev_cockpit",
            subscriptions=[
                Topic.SYS_HEARTBEAT,
                Topic.GOV_METRICS,
                Topic.GOV_TIER_CHANGE,
                Topic.CLOCK_STATE,
                Topic.AUDIO_PROSODY_IN,
                Topic.VOICE_TURN_STATE,
                Topic.BRAIN_HOMEOSTASIS,
                Topic.BRAIN_TOM_STATE,
            ],
        )
        self.heartbeats: dict[str, dict] = {}
        self.last_clock: dict = {}
        self.set_interval(0.1, self._poll_bus)

    def on_input_submitted(self, event: Input.Submitted) -> None:
        raw = event.value.strip()
        event.input.value = ""
        if not raw:
            return
        cmd = raw.split()[0].lower()
        if cmd in COMMAND_MAP:
            stim_type, intensity, note = COMMAND_MAP[cmd]
        else:
            stim_type, intensity, note = "USER_MESSAGE", 0.5, raw
        self.node.publish(
            Topic.BRAIN_STIMULUS,
            {"stimulus_type": stim_type, "intensity": intensity, "note": note},
        )

    def _poll_bus(self) -> None:
        for _ in range(40):
            msg = self.node.poll_one(timeout_ms=0)
            if not msg:
                break
            if msg.topic.startswith(Topic.SYS_HEARTBEAT):
                self.heartbeats[msg.source] = {**msg.data, "seen": time.monotonic()}
                lines = [
                    f"{k:21s} | {v['state']:16s} | {v['ram_mb']:5.1f} Mo"
                    for k, v in sorted(self.heartbeats.items())
                ]
                self.query_one("#modules", Static).update("MODULES ACTIFS\n" + "\n".join(lines))
            elif msg.topic == Topic.GOV_METRICS:
                d = msg.data
                clk = f" | Biais circadien: {self.last_clock.get('circadian_bias', 0)}" if self.last_clock else ""
                self.query_one("#hardware", Static).update(
                    f"GOUVERNEUR RTX 3050\nPalier : {d['tier']}\n"
                    f"VRAM libre : {d['vram_free_mb']} / {d['vram_total_mb']} Mo\n"
                    f"RAM dispo : {d['ram_avail_mb']} Mo | Temp : {d['temp_c']} C{clk}"
                )
            elif msg.topic == Topic.CLOCK_STATE:
                self.last_clock = msg.data
            elif msg.topic == Topic.BRAIN_HOMEOSTASIS:
                d = msg.data
                self.query_one("#homeostasis", Static).update(
                    f"HOMEOSTASIE (Posture : {d['posture']})\n"
                    f"Emotion rapide : val={d['emotion_valence']:+.2f} | arousal={d['emotion_arousal']:.2f}\n"
                    f"Humeur lente   : val={d['mood_valence']:+.2f} | tension={d['mood_tension']:.2f}\n"
                    f"Fierte blessee : {d['pride_hurt']:.2f} | Manque : {d['attachment_need']:.2f}\n"
                    f"Saturation     : {d['social_saturation']:.2f} | Seuil parole : {d['speech_threshold']:.2f}\n"
                    f"Temp. assoc.   : {d['associative_temperature']:.2f}"
                )
            elif msg.topic == Topic.BRAIN_TOM_STATE:
                d = msg.data
                it = d["internal_truth"]
                pr = d["projected_register"]
                self.query_one("#tom", Static).update(
                    f"DOUBLE REGISTRE (ToM)\n"
                    f"[Verite interne]   {it['feeling']} ({it['actual_reason']})\n"
                    f"[Registre projete] {pr['displayed_attitude']}\n"
                    f"[Modele user]      {d['user_model']['perceived_intent']} (cert={d['user_model']['certainty']:.2f})\n"
                    f"Charge inhibition : {d['inhibition_load']:.2f} | Budget attention : {d['attention_budget']:.2f}"
                )


if __name__ == "__main__":
    VivantCockpit().run()
