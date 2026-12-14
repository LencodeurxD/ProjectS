import os
import threading
import time
from typing import Callable
import psutil
import zmq

from .config_loader import load_toml
from .envelopes import MsgEnvelope
from .topics import Topic


class BusNode:
    """Client ZeroMQ standardisé avec heartbeat automatique et reconnexion propre."""

    def __init__(self, module_name: str, subscriptions: list[str] | None = None) -> None:
        self.module_name = module_name
        cfg = load_toml("config/bus_ports.toml")["bus"]
        self.host = cfg["host"]
        self.xsub_port = cfg["xsub_port"]
        self.xpub_port = cfg["xpub_port"]
        self.hwm = cfg["hwm"]

        self.ctx = zmq.Context.instance()
        self.pub = self.ctx.socket(zmq.PUB)
        self.pub.setsockopt(zmq.SNDHWM, self.hwm)
        self.pub.setsockopt(zmq.LINGER, 0)
        self.pub.connect(f"tcp://{self.host}:{self.xsub_port}")

        self.sub = self.ctx.socket(zmq.SUB)
        self.sub.setsockopt(zmq.RCVHWM, self.hwm)
        self.sub.setsockopt(zmq.LINGER, 0)
        self.sub.connect(f"tcp://{self.host}:{self.xpub_port}")

        for prefix in subscriptions or []:
            self.sub.setsockopt_string(zmq.SUBSCRIBE, prefix)

        self._seq = 0
        self._running = True
        self._pub_lock = threading.Lock()
        self._proc = psutil.Process(os.getpid())
        self._hb_thread: threading.Thread | None = None

    def publish(self, topic: str, data: dict) -> None:
        with self._pub_lock:
            self._seq += 1
            env = MsgEnvelope(topic=topic, source=self.module_name, seq_id=self._seq, data=data)
            self.pub.send_multipart([topic.encode("utf-8"), env.pack()])

    def poll_one(self, timeout_ms: int = 20) -> MsgEnvelope | None:
        if self.sub.poll(timeout_ms, zmq.POLLIN):
            parts = self.sub.recv_multipart()
            if len(parts) >= 2:
                return MsgEnvelope.unpack(parts[-1])
        return None

    def start_heartbeat(self, state_fn: Callable[[], str] | None = None) -> None:
        def _loop() -> None:
            while self._running:
                mem_mb = self._proc.memory_info().rss / (1024 * 1024)
                cpu_pct = self._proc.cpu_percent(interval=None)
                self.publish(
                    f"{Topic.SYS_HEARTBEAT}.{self.module_name}",
                    {
                        "pid": self._proc.pid,
                        "ram_mb": round(mem_mb, 2),
                        "cpu_pct": round(cpu_pct, 1),
                        "state": state_fn() if state_fn else "RUNNING",
                    },
                )
                time.sleep(1.0)

        self._hb_thread = threading.Thread(target=_loop, daemon=True)
        self._hb_thread.start()

    def close(self) -> None:
        self._running = False
        self.pub.close()
        self.sub.close()
