from dataclasses import dataclass

try:
    import pynvml
    pynvml.nvmlInit()
    _HAS_NVML = True
except Exception:
    _HAS_NVML = False


@dataclass
class GpuSnapshot:
    vram_total_mb: float
    vram_free_mb: float
    gpu_util_pct: float
    temp_c: float


def read_rtx3050(device_index: int = 0) -> GpuSnapshot:
    if not _HAS_NVML:
        return GpuSnapshot(vram_total_mb=8192.0, vram_free_mb=6000.0, gpu_util_pct=0.0, temp_c=40.0)
    handle = pynvml.nvmlDeviceGetHandleByIndex(device_index)
    mem = pynvml.nvmlDeviceGetMemoryInfo(handle)
    util = pynvml.nvmlDeviceGetUtilizationRates(handle)
    temp = pynvml.nvmlDeviceGetTemperature(handle, pynvml.NVML_TEMPERATURE_GPU)
    return GpuSnapshot(
        vram_total_mb=mem.total / (1024 * 1024),
        vram_free_mb=mem.free / (1024 * 1024),
        gpu_util_pct=float(util.gpu),
        temp_c=float(temp),
    )
