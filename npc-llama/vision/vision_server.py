#!/usr/bin/env python3
"""
Serveur local de vision continue pour npc-llama (caméra oculaire OpenGL -> flux MJPEG + perception continue).

- Reçoit le flux continu JPEG depuis les yeux du PNJ (POST /frame) : aucune capture enregistrée sur disque.
- Affiche en direct ce que voient ses yeux dans ton navigateur : http://127.0.0.1:8082/
- Analyse en continu (2 couches) :
    1. Couche instantanée (~6-10 FPS) : mouvement gauche/centre/droite, luminosité, changements visuels.
    2. Couche VLM continue (optionnelle, auto-détectée) : décrit la scène en continu sur la dernière image
       via un modèle vision local compatible OpenAI (ex: llama-server --mmproj sur port 8083)
       ou Ollama (http://127.0.0.1:11434).
"""

from __future__ import annotations

import argparse
import base64
import io
import json
import os
import threading
import time
from collections import deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib import error as urlerror
from urllib import request as urlrequest

try:
    from PIL import Image
except ImportError:
    Image = None  # type: ignore

try:
    import numpy as np
except ImportError:
    np = None  # type: ignore


HTML_PAGE = """<!doctype html>
<html lang="fr">
<head>
  <meta charset="utf-8" />
  <title>Yeux du PNJ — Vision continue (npc-llama)</title>
  <style>
    * { box-sizing: border-box; }
    body {
      margin: 0; font-family: system-ui, -apple-system, sans-serif;
      background: #0d1117; color: #e6edf3; padding: 24px;
    }
    .wrap { max-width: 980px; margin: 0 auto; }
    h1 { font-size: 18px; margin: 0 0 6px; letter-spacing: -0.02em; }
    .sub { color: #8b949e; font-size: 13px; margin-bottom: 18px; }
    .grid { display: grid; grid-template-columns: 1.4fr 1fr; gap: 18px; align-items: start; }
    .card {
      background: #161b22; border: 1px solid #30363d; border-radius: 12px;
      padding: 14px; overflow: hidden;
    }
    .feed {
      width: 100%; aspect-ratio: 4/3; background: #010409; border-radius: 8px;
      object-fit: contain; display: block; border: 1px solid #21262d;
    }
    .kv { display: grid; grid-template-columns: 110px 1fr; gap: 6px 10px; font-size: 13px; }
    .k { color: #8b949e; }
    .v { color: #f0f6fc; font-weight: 500; }
    .ok { color: #3fb950; }
    .wait { color: #d29922; }
    .scene {
      margin-top: 12px; padding: 12px; border-radius: 8px;
      background: #0d1117; border: 1px solid #30363d;
      font-size: 13px; line-height: 1.5; min-height: 74px; white-space: pre-wrap;
    }
    @media (max-width: 780px) { .grid { grid-template-columns: 1fr; } }
  </style>
</head>
<body>
  <div class="wrap">
    <h1>Vision continue des yeux du PNJ</h1>
    <div class="sub">Flux OpenGL temps réel depuis la tête du personnage — zéro raycast, zéro capture sur disque.</div>
    <div class="grid">
      <div class="card">
        <img class="feed" src="/stream.mjpg" alt="Flux caméra des yeux du PNJ" />
      </div>
      <div class="card">
        <div class="kv">
          <div class="k">État</div><div class="v" id="etat">En attente…</div>
          <div class="k">Cadence</div><div class="v" id="fps">0.0 FPS</div>
          <div class="k">Regard</div><div class="v" id="regard">—</div>
          <div class="k">Lumière</div><div class="v" id="lumiere">—</div>
          <div class="k">Mouvement</div><div class="v" id="mouv">—</div>
          <div class="k">Moteur VLM</div><div class="v" id="backend">—</div>
        </div>
        <div class="scene" id="scene">En attente d'une image…</div>
      </div>
    </div>
  </div>
  <script>
    async function maj() {
      try {
        const r = await fetch('/vision', { cache: 'no-store' });
        const d = await r.json();
        const el = document.getElementById('etat');
        el.textContent = d.connecte ? 'Connecté (flux continu)' : 'En attente de Minecraft…';
        el.className = 'v ' + (d.connecte ? 'ok' : 'wait');
        document.getElementById('fps').textContent = (d.fps || 0).toFixed(1) + ' FPS (âge ' + (d.age_ms ?? '—') + ' ms)';
        document.getElementById('regard').textContent = 'yaw ' + (d.yaw ?? 0).toFixed(1) + '° · pitch ' + (d.pitch ?? 0).toFixed(1) + '°';
        document.getElementById('lumiere').textContent = d.luminosite || '—';
        document.getElementById('mouv').textContent = d.mouvement || 'stable';
        document.getElementById('backend').textContent = d.backend || 'analyse-flux-seule';
        document.getElementById('scene').textContent = d.scene || 'Aucun VLM détecté : lance lancer_vlm_llama.bat (port 8083) ou Ollama pour décrire les images en continu.';
      } catch {}
    }
    setInterval(maj, 400);
    maj();
  </script>
</body>
</html>
"""


class EtatVision:
    def __init__(self, vlm_url: str, vlm_model: str, ollama_url: str, ollama_model: str) -> None:
        self.lock = threading.Lock()
        self.cond = threading.Condition(self.lock)

        self.frame_jpeg: bytes | None = None
        self.frame_id: int = 0
        self.frame_ts: float = 0.0
        self.timestamps: deque[float] = deque(maxlen=24)

        self.yaw: float = 0.0
        self.pitch: float = 0.0
        self.nom: str = "PNJ"

        self.prev_grid: list[float] | None = None
        self.prev_yaw: float | None = None
        self.luminosite: str = ""
        self.mouvement: str = "stable"
        self.changement: str = ""
        self.changement_ts: float = 0.0

        self.scene: str = ""
        self.scene_ts: float = 0.0
        self.scene_frame_id: int = -1
        self.backend: str = "mouvement-seul"

        self.vlm_url = vlm_url.rstrip("/")
        self.vlm_model = vlm_model
        self.ollama_url = ollama_url.rstrip("/")
        self.ollama_model = ollama_model

    def recevoir_frame(self, jpeg: bytes, yaw: float, pitch: float, nom: str) -> None:
        maintenant = time.monotonic()
        lum, mouv, chg = self._analyser_pixels(jpeg, yaw)
        with self.cond:
            self.frame_jpeg = jpeg
            self.frame_id += 1
            self.frame_ts = maintenant
            self.timestamps.append(maintenant)
            self.yaw = yaw
            self.pitch = pitch
            self.nom = nom or self.nom
            if lum:
                self.luminosite = lum
            self.mouvement = mouv
            if chg:
                self.changement = chg
                self.changement_ts = maintenant
            self.cond.notify_all()

    def _analyser_pixels(self, jpeg: bytes, yaw: float) -> tuple[str, str, str]:
        if Image is None:
            return "", "stable (installe Pillow pour l'analyse de mouvement)", ""
        try:
            img = Image.open(io.BytesIO(jpeg)).convert("L").resize((48, 36))
            raw = list(img.getdata())
            moy = sum(raw) / max(1, len(raw))
            if moy < 38:
                lum = "très sombre / nuit"
            elif moy < 78:
                lum = "sombre / pénombre"
            elif moy < 155:
                lum = "normale"
            else:
                lum = "très lumineuse"

            tete_tournee = self.prev_yaw is not None and abs(((yaw - self.prev_yaw + 180) % 360) - 180) > 8.0
            self.prev_yaw = yaw

            if self.prev_grid is None or len(self.prev_grid) != len(raw):
                self.prev_grid = [float(v) for v in raw]
                return lum, "stable", ""

            # Découpage gauche / centre / droite du champ visuel
            w, h = 48, 36
            zones = [0.0, 0.0, 0.0]
            counts = [0, 0, 0]
            for y in range(h):
                row = y * w
                for x in range(w):
                    idx = row + x
                    diff = abs(raw[idx] - self.prev_grid[idx])
                    z = 0 if x < 16 else (1 if x < 32 else 2)
                    zones[z] += diff
                    counts[z] += 1
            self.prev_grid = [float(v) for v in raw]

            g = zones[0] / max(1, counts[0])
            c = zones[1] / max(1, counts[1])
            d = zones[2] / max(1, counts[2])
            mx = max(g, c, d)

            if tete_tournee:
                return lum, "balayage de tête", "tu viens de tourner la tête vers une nouvelle vue"
            if mx < 6.0:
                return lum, "stable", ""
            parties = []
            if g >= 9.0:
                parties.append("à gauche")
            if c >= 9.0:
                parties.append("au centre")
            if d >= 9.0:
                parties.append("à droite")
            if not parties:
                parties.append("légèrement")
            mouv = "mouvement " + ", ".join(parties)
            chg = "quelque chose a bougé " + ", ".join(parties) if mx >= 15.0 else ""
            return lum, mouv, chg
        except Exception:
            return "", "stable", ""

    def etat_json(self) -> dict[str, Any]:
        maintenant = time.monotonic()
        with self.lock:
            age_ms = int((maintenant - self.frame_ts) * 1000) if self.frame_ts > 0 else -1
            connecte = self.frame_jpeg is not None and age_ms <= 3500
            fps = 0.0
            if len(self.timestamps) >= 2:
                duree = self.timestamps[-1] - self.timestamps[0]
                if duree > 0.05:
                    fps = (len(self.timestamps) - 1) / duree
            chg = self.changement if (maintenant - self.changement_ts) <= 4.0 else ""
            scene = self.scene if (maintenant - self.scene_ts) <= 18.0 else ""
            return {
                "ok": True,
                "connecte": connecte,
                "fps": round(fps, 1),
                "age_ms": age_ms,
                "yaw": round(self.yaw, 1),
                "pitch": round(self.pitch, 1),
                "nom": self.nom,
                "luminosite": self.luminosite,
                "mouvement": self.mouvement,
                "changement": chg,
                "backend": self.backend,
                "scene": scene,
            }


PROMPT_VISION = (
    "Tu es les yeux d'un personnage dans Minecraft. Décris brièvement en français (1 à 2 phrases très courtes, "
    "sans markdown ni puces) UNIQUEMENT ce que tu vois réellement sur cette image : relief, arbres, eau, "
    "herbe, fleurs, construction, coffre, animaux, créatures, joueur, nuit/jour. N'invente rien."
)


def _post_json(url: str, payload: dict[str, Any], timeout: float = 12.0) -> dict[str, Any]:
    data = json.dumps(payload).encode("utf-8")
    req = urlrequest.Request(
        url,
        data=data,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urlrequest.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def _get_ok(url: str, timeout: float = 0.8) -> bool:
    try:
        with urlrequest.urlopen(url, timeout=timeout) as resp:
            return resp.status == 200
    except Exception:
        return False


def boucle_vlm(etat: EtatVision) -> None:
    """Boucle continue asynchrone : lit sans cesse la dernière image des yeux du PNJ."""
    dernier_id = -1
    prochain_scan_backend = 0.0
    mode = "aucun"

    while True:
        maintenant = time.monotonic()
        if mode == "aucun" or maintenant >= prochain_scan_backend:
            prochain_scan_backend = maintenant + 6.0
            if _get_ok(f"{etat.vlm_url}/v1/models"):
                mode = "openai"
                with etat.lock:
                    etat.backend = f"vlm-local ({etat.vlm_url})"
            elif _get_ok(f"{etat.ollama_url}/api/tags"):
                mode = "ollama"
                with etat.lock:
                    etat.backend = f"ollama ({etat.ollama_model})"
            else:
                mode = "aucun"
                with etat.lock:
                    etat.backend = "mouvement-seul"

        with etat.lock:
            jpeg = etat.frame_jpeg
            fid = etat.frame_id

        if mode == "aucun" or jpeg is None or fid == dernier_id:
            time.sleep(0.35)
            continue

        dernier_id = fid
        b64 = base64.b64encode(jpeg).decode("ascii")
        try:
            if mode == "openai":
                payload = {
                    "model": etat.vlm_model,
                    "messages": [
                        {
                            "role": "user",
                            "content": [
                                {"type": "text", "text": PROMPT_VISION},
                                {
                                    "type": "image_url",
                                    "image_url": {"url": f"data:image/jpeg;base64,{b64}"},
                                },
                            ],
                        }
                    ],
                    "max_tokens": 90,
                    "temperature": 0.2,
                }
                res = _post_json(f"{etat.vlm_url}/v1/chat/completions", payload, timeout=15.0)
                texte = str(res["choices"][0]["message"]["content"]).strip()
            else:
                payload = {
                    "model": etat.ollama_model,
                    "stream": False,
                    "messages": [
                        {
                            "role": "user",
                            "content": PROMPT_VISION,
                            "images": [b64],
                        }
                    ],
                    "options": {"num_predict": 90, "temperature": 0.2},
                }
                res = _post_json(f"{etat.ollama_url}/api/chat", payload, timeout=20.0)
                texte = str(res["message"]["content"]).strip()

            if texte:
                with etat.lock:
                    etat.scene = " ".join(texte.split())
                    etat.scene_ts = time.monotonic()
                    etat.scene_frame_id = fid
        except (urlerror.URLError, KeyError, TimeoutError, OSError):
            mode = "aucun"
            prochain_scan_backend = time.monotonic() + 2.0
            with etat.lock:
                etat.backend = "mouvement-seul"
        time.sleep(0.1)


def creer_handler(etat: EtatVision):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:
            return

        def do_GET(self) -> None:
            if self.path == "/" or self.path.startswith("/?"):
                body = HTML_PAGE.encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return

            if self.path.startswith("/vision"):
                body = json.dumps(etat.etat_json(), ensure_ascii=False).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Cache-Control", "no-store")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return

            if self.path.startswith("/stream.mjpg"):
                self.send_response(200)
                self.send_header("Age", "0")
                self.send_header("Cache-Control", "no-cache, private")
                self.send_header("Pragma", "no-cache")
                self.send_header("Content-Type", "multipart/x-mixed-replace; boundary=frame")
                self.end_headers()
                dernier = -1
                try:
                    while True:
                        with etat.cond:
                            if etat.frame_id == dernier:
                                etat.cond.wait(timeout=1.5)
                            jpeg = etat.frame_jpeg
                            fid = etat.frame_id
                        if jpeg is None or fid == dernier:
                            continue
                        dernier = fid
                        header = (
                            b"--frame\r\n"
                            b"Content-Type: image/jpeg\r\n"
                            + f"Content-Length: {len(jpeg)}\r\n\r\n".encode("ascii")
                        )
                        self.wfile.write(header + jpeg + b"\r\n")
                        self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError, OSError):
                    return

            self.send_response(404)
            self.end_headers()

        def do_POST(self) -> None:
            if not self.path.startswith("/frame"):
                self.send_response(404)
                self.end_headers()
                return
            try:
                longueur = int(self.headers.get("Content-Length", "0"))
                if longueur <= 0 or longueur > 4_000_000:
                    self.send_response(400)
                    self.end_headers()
                    return
                jpeg = self.rfile.read(longueur)
                yaw = float(self.headers.get("X-Yaw", "0"))
                pitch = float(self.headers.get("X-Pitch", "0"))
                nom = self.headers.get("X-Nom", "PNJ")
                etat.recevoir_frame(jpeg, yaw, pitch, nom)
                self.send_response(200)
                self.send_header("Content-Length", "2")
                self.end_headers()
                self.wfile.write(b"ok")
            except Exception:
                self.send_response(400)
                self.end_headers()

    return Handler


def main() -> None:
    parser = argparse.ArgumentParser(description="Serveur de vision continue npc-llama")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8082)
    parser.add_argument("--vlm-url", default=os.environ.get("VISION_API_URL", "http://127.0.0.1:8083"))
    parser.add_argument("--vlm-model", default=os.environ.get("VISION_MODEL", "vision-local"))
    parser.add_argument("--ollama-url", default=os.environ.get("OLLAMA_URL", "http://127.0.0.1:11434"))
    parser.add_argument("--ollama-model", default=os.environ.get("OLLAMA_VISION_MODEL", "moondream"))
    args = parser.parse_args()

    etat = EtatVision(args.vlm_url, args.vlm_model, args.ollama_url, args.ollama_model)
    threading.Thread(target=boucle_vlm, args=(etat,), daemon=True).start()

    serveur = ThreadingHTTPServer((args.host, args.port), creer_handler(etat))
    print(f"[npc-llama vision] Actif sur http://{args.host}:{args.port}/")
    print(f"[npc-llama vision] Ouvre http://{args.host}:{args.port}/ pour voir en direct par les yeux du PNJ.")
    print(f"[npc-llama vision] VLM auto-détecté sur {args.vlm_url} (llama-server --mmproj) ou Ollama ({args.ollama_model}).")
    try:
        serveur.serve_forever()
    except KeyboardInterrupt:
        print("\nArrêt propre.")


if __name__ == "__main__":
    main()
