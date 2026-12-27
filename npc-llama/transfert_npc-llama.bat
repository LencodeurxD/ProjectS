@echo off
setlocal
title Transfert npc-llama vers GitHub

set "SOURCE=C:\Users\girou\Desktop\npc-llama"
set "DEPOT=https://github.com/LencodeurxD/ProjectS.git"
set "TRAVAIL=%TEMP%\transfert_npc_llama_%RANDOM%%RANDOM%"

where git >nul 2>&1 || goto pasdegit
if not exist "%SOURCE%\" goto pasdedossier

echo [1/4] Recuperation du depot...
git clone --depth 1 --branch main "%DEPOT%" "%TRAVAIL%" || goto erreur

echo [2/4] Copie du dossier npc-llama...
robocopy "%SOURCE%" "%TRAVAIL%\npc-llama" /E /MAX:104857600 /XD .git .venv venv __pycache__ /XF .env *.env *.pem *.key /NFL /NDL /NJH /R:1 /W:1
if errorlevel 8 goto erreur

echo.
echo Fichiers de plus de 100 Mo NON envoyes (limite de GitHub) :
powershell -NoProfile -Command "Get-ChildItem -LiteralPath $env:SOURCE -Recurse -File -Force | Where-Object Length -gt 104857600 | ForEach-Object { '  ' + $_.FullName }"
echo.

cd /d "%TRAVAIL%" || goto erreur
git config core.longpaths true
git config user.name >nul || git config user.name "LencodeurxD"
git config user.email >nul || git config user.email "LencodeurxD@users.noreply.github.com"

echo [3/4] Preparation de l'envoi...
git add -A -- npc-llama || goto erreur
git diff --cached --quiet && goto rienafaire
git commit -q -m "Ajout du dossier npc-llama" || goto erreur

echo [4/4] Envoi sur GitHub...
git push origin main || goto erreur

echo.
echo TERMINE : https://github.com/LencodeurxD/ProjectS/tree/main/npc-llama
goto nettoyage

:rienafaire
echo Rien de nouveau a envoyer.
goto nettoyage

:pasdegit
echo Git n'est pas installe : https://git-scm.com/download/win
goto fin

:pasdedossier
echo Dossier introuvable : %SOURCE%
goto fin

:erreur
echo.
echo ERREUR : le transfert n'a pas fonctionne. Copie le message ci-dessus.

:nettoyage
cd /d "%TEMP%"
if exist "%TRAVAIL%" rmdir /s /q "%TRAVAIL%"

:fin
echo.
pause
