"""Point d'extension prévu pour 16_pc_actions."""
from shared_contracts.bus_client import BusNode


def describe() -> str:
    return "Contrôle PC hybride (Windows UIA, SendInput, Playwright) + cohabitation curseur + coupe-circuit."
