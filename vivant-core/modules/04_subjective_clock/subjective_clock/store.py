import sqlite3
import time
from pathlib import Path


class ClockStore:
    def __init__(self, db_path: Path) -> None:
        db_path.parent.mkdir(parents=True, exist_ok=True)
        self.conn = sqlite3.connect(db_path)
        self.conn.execute("CREATE TABLE IF NOT EXISTS clock_kv (k TEXT PRIMARY KEY, v REAL)")
        self.conn.commit()

    def get_last_seen(self) -> float:
        row = self.conn.execute("SELECT v FROM clock_kv WHERE k='last_seen'").fetchone()
        return float(row[0]) if row else time.time()

    def touch_last_seen(self) -> None:
        self.conn.execute("INSERT OR REPLACE INTO clock_kv (k, v) VALUES ('last_seen', ?)", (time.time(),))
        self.conn.commit()
