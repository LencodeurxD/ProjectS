import json
import sqlite3
from pathlib import Path
from .models import HomeostasisState


class HomeostasisStore:
    def __init__(self, db_path: Path) -> None:
        db_path.parent.mkdir(parents=True, exist_ok=True)
        self.conn = sqlite3.connect(db_path)
        self.conn.execute("CREATE TABLE IF NOT EXISTS state_kv (k TEXT PRIMARY KEY, v TEXT)")
        self.conn.commit()

    def load(self) -> HomeostasisState | None:
        row = self.conn.execute("SELECT v FROM state_kv WHERE k='current'").fetchone()
        if not row:
            return None
        return HomeostasisState.model_validate(json.loads(row[0]))

    def save(self, state: HomeostasisState) -> None:
        self.conn.execute(
            "INSERT OR REPLACE INTO state_kv (k, v) VALUES ('current', ?)",
            (state.model_dump_json(),),
        )
        self.conn.commit()
