from datetime import datetime
import math


def circadian_energy_bias(now: datetime | None = None) -> float:
    dt = now or datetime.now()
    hour = dt.hour + dt.minute / 60.0
    # Pic d'éveil vers 16h, creux vers 4h du matin -> [-0.30 .. +0.20]
    return round(0.25 * math.sin((hour - 10.0) * math.pi / 12.0) - 0.05, 3)
