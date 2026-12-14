import os
import subprocess
import sys
from pathlib import Path


class ModuleProcessManager:
    def __init__(self, repo_root: Path) -> None:
        self.repo_root = repo_root
        self.procs: dict[str, subprocess.Popen] = {}

    def start(self, name: str, cmd: list[str], rel_pythonpath: str) -> None:
        if name in self.procs and self.procs[name].poll() is None:
            return
        env = os.environ.copy()
        mod_path = str(self.repo_root / rel_pythonpath)
        env["PYTHONPATH"] = f"{mod_path}{os.pathsep}{env.get('PYTHONPATH', '')}"
        self.procs[name] = subprocess.Popen([sys.executable, *cmd], cwd=self.repo_root, env=env)
        print(f"[supervisor] Démarré {name} (PID={self.procs[name].pid})")

    def stop(self, name: str, timeout: float = 2.0) -> None:
        proc = self.procs.get(name)
        if not proc or proc.poll() is not None:
            return
        proc.terminate()
        try:
            proc.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            proc.kill()
        print(f"[supervisor] Arrêté {name}")

    def stop_all(self) -> None:
        for name in reversed(list(self.procs.keys())):
            self.stop(name)
