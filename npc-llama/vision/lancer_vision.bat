@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo === Serveur de vision continue npc-llama ===
echo Installation rapide de Pillow si besoin...
python -m pip install -q -r requirements.txt
echo.
echo Ouvre http://127.0.0.1:8082/ dans ton navigateur pour voir par les yeux du PNJ en direct !
echo (Pour la description continue des images, lance aussi lancer_vlm_llama.bat ou Ollama.)
echo.
python vision_server.py --port 8082
pause
