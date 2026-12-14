import zmq
from shared_contracts.config_loader import load_toml


def run_broker() -> None:
    cfg = load_toml("config/bus_ports.toml")["bus"]
    host = cfg["host"]
    xsub_port = cfg["xsub_port"]
    xpub_port = cfg["xpub_port"]

    ctx = zmq.Context.instance()
    xsub = ctx.socket(zmq.XSUB)
    xsub.setsockopt(zmq.RCVHWM, cfg["hwm"])
    xsub.bind(f"tcp://{host}:{xsub_port}")

    xpub = ctx.socket(zmq.XPUB)
    xpub.setsockopt(zmq.SNDHWM, cfg["hwm"])
    xpub.bind(f"tcp://{host}:{xpub_port}")

    print(f"[nervous_bus] XSUB=tcp://{host}:{xsub_port} <-> XPUB=tcp://{host}:{xpub_port}")
    try:
        zmq.proxy(xsub, xpub)
    except KeyboardInterrupt:
        pass
    finally:
        xsub.close()
        xpub.close()
