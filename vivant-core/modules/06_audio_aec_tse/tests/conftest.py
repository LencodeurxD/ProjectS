import sys
from pathlib import Path

HERE = Path(__file__).resolve()
sys.path.insert(0, str(HERE.parents[1]))                          # modules/06_audio_aec_tse
sys.path.insert(0, str(HERE.parents[2] / "00_shared_contracts"))  # shared_contracts
