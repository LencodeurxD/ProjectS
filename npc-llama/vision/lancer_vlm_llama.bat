@echo off
chcp 65001 >nul
REM Exemple pour lancer un petit modèle vision RAPIDE en continu sur le port 8083
REM Adapte les chemins vers ton llama-server.exe et un modèle VLM léger (ex: SmolVLM2-500M, Qwen2.5-VL-3B ou Gemma 3 4B + mmproj)

set LLAMA_SERVER=llama-server.exe
set MODELE_VLM=C:\chemin\vers\SmolVLM2-500M-Video-Instruct-Q8_0.gguf
set MMPROJ=C:\chemin\vers\mmproj-SmolVLM2-500M-Video-Instruct-f16.gguf

echo Démarrage du VLM continu sur http://127.0.0.1:8083 ...
"%LLAMA_SERVER%" -m "%MODELE_VLM%" --mmproj "%MMPROJ%" --host 127.0.0.1 --port 8083 -c 2048 -ngl 99
pause
