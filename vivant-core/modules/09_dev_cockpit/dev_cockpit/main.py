import time
from textual.app import App, ComposeResult
from textual.widgets import Header, Footer, Static
from shared_contracts.bus_client import BusNode
from shared_contracts.topics import Topic


class VivantCockpit(App):
    CSS = """
    Screen { layout: grid; grid-size: 2; grid-gutter: 1; padding: 1; }
    .panel { border: solid #3b82f6; padding: 1; height: 100%; }
    """

    def compose(self) -> ComposeResult:
        yield Header(show_clock=True)
        yield Static("En attente des modules...", id="modules", classes="panel")
        yield Static("RTX 3050 & RAM...", id="hardware", classes="panel")
        yield Static("Audio & Prosodie...", id="audio", classes="panel")
        yield Static("Tour de parole & Horloge...", id="voice", classes="panel")
        yield Footer()

    def on_mount(self) -> None:
        self.node = BusNode("dev_cockpit", subscriptions=[""])
        self.heartbeats: dict[str, dict] = {}
        self.set_interval(0.1, self._poll_bus)

    def _poll_bus(self) -> None:
        for _ in range(30):
            msg = self.node.poll_one(timeout_ms=0)
            if not msg:
                break
            if msg.topic.startswith(Topic.SYS_HEARTBEAT):
                self.heartbeats[msg.source] = {**msg.data, "seen": time.monotonic()}
                lines = [
                    f"{k:22s} | {v['state']:10s} | RAM {v['ram_mb']:6.1f} Mo"
                    for k, v in sorted(self.heartbeats.items())
                ]
                self.query_one("#modules", Static).update("MODULES ACTIFS\n" + "\n".join(lines))
            elif msg.topic == Topic.GOV_METRICS:
                d = msg.data
                self.query_one("#hardware", Static).update(
                    f"GOUVERNEUR RTX 3050\nPalier : {d['tier']}\n"
                    f"VRAM libre : {d['vram_free_mb']} / {d['vram_total_mb']} Mo\n"
                    f"RAM dispo : {d['ram_avail_mb']} Mo | Temp : {d['temp_c']} C"
                )
            elif msg.topic == Topic.AUDIO_PROSODY_IN:
                d = msg.data
                self.query_one("#audio", Static).update(
                    f"PROSODIE ENTRANTE\nArousal : {d['arousal']} | Tension : {d['tension']}"
                )
            elif msg.topic == Topic.VOICE_TURN_STATE:
                d = msg.data
                self.query_one("#voice", Static).update(
                    f"SYSTEME RAPIDE\nEtat : {d['state']} | Arousal : {d['arousal']}"
                )


if __name__ == "__main__":
    VivantCockpit().run()
