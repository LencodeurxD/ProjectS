from pathlib import Path
import tomllib
from typing import Any


def find_repo_root() -> Path:
    current = Path(__file__).resolve()
    for parent in current.parents:
        if (parent / "config" / "bus_ports.toml").exists():
            return parent
    return Path.cwd()


def load_toml(relative_path: str) -> dict[str, Any]:
    path = find_repo_root() / relative_path
    with path.open("rb") as f:
        return tomllib.load(f)
