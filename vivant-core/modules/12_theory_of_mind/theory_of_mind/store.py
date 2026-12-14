import json
import sqlite3
from pathlib import Path
from .models import DoubleRegisterState


class TomStore:
    def __init__(self, db_path: Path) -> None:
        db_path.parent.mkdir(parents=True, exist_ok=True)
        self.conn = sqlite3.connect(db_path)
        self.conn.execute("CREATE TABLE IF NOT EXISTS tom_kv (k TEXT PRIMARY KEY, v TEXT)")
        self.conn.commit()

    def load(self) -> DoubleRegisterState | None:
        row = self.conn.execute("SELECT v FROM tom_kv WHERE k='current'").fetchone()
        if not row:
            return None
        return DoubleRegisterState.model_validate(json.loads(row[0]))

    def save(self, state: DoubleRegisterState) -> None:
        self.conn.execute(
            "INSERT OR REPLACE INTO tom_kv (k, v) VALUES ('current', ?)",
            (state.model_dump_json(),),
        )
        self.conn.commit()
