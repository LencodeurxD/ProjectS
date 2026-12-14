"""Point d'extension prévu pour 10_slow_cognition."""
from shared_contracts.bus_client import BusNode


def describe() -> str:
    return "Système Lent asynchrone (2-5 Hz) via llama.cpp CUDA 3B-4B Q4_K_M + passes latentes adaptatives."
