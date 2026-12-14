"""Anneau mémoire partagée Windows/POSIX prêt pour la vision fovéale (Étape 3)."""
from multiprocessing import shared_memory
import numpy as np


class SharedFrameRing:
    def __init__(self, name: str, shape: tuple[int, ...], create: bool = False) -> None:
        nbytes = int(np.prod(shape))
        self.shape = shape
        self.shm = shared_memory.SharedMemory(name=name, create=create, size=nbytes if create else 0)
        self.array = np.ndarray(shape, dtype=np.uint8, buffer=self.shm.buf)

    def close(self, unlink: bool = False) -> None:
        self.shm.close()
        if unlink:
            self.shm.unlink()
