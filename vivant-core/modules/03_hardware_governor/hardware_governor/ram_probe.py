import psutil


def read_ram_available_mb() -> float:
    return psutil.virtual_memory().available / (1024 * 1024)
