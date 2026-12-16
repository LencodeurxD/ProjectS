import sys
from pathlib import Path

HERE = Path(__file__).resolve()
sys.path.insert(0, str(HERE.parents[1]))                          # modules/08_fast_voice_duplex
sys.path.insert(0, str(HERE.parents[2] / "00_shared_contracts"))  # shared_contracts
