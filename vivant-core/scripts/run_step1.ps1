$ErrorActionPreference = "Stop"
Write-Host "=== Demarrage pile Etape 1 ===" -ForegroundColor Cyan
$env:PYTHONPATH = "modules/00_shared_contracts;modules/02_supervisor_daemon;modules/03_hardware_governor;modules/09_dev_cockpit"

# --- Cerveau lent (optionnel) : demarre seulement si scripts\install_slow_brain.ps1 a ete execute.
# Pour forcer le faux cerveau : set VIVANT_SLOW_BACKEND=fake avant de lancer.
$brainProc = $null
$brainCfgPath = "config\slow_brain.json"
if ((Test-Path $brainCfgPath) -and -not $env:VIVANT_SLOW_BACKEND) {
    $brain = Get-Content $brainCfgPath -Raw | ConvertFrom-Json
    if ((Test-Path $brain.server_exe) -and (Test-Path $brain.model)) {
        $env:VIVANT_SLOW_BACKEND = "llama"
        $env:VIVANT_LLAMA_URL = "http://127.0.0.1:$($brain.port)"
        # Un llama-server deja actif sur ce port (reste d'un lancement precedent) est reutilise :
        # en demarrer un second doublerait la VRAM prise (~2,4 Go chacun) et mettrait le PC en Palier 3.
        $alreadyUp = $false
        try {
            $h0 = Invoke-WebRequest -UseBasicParsing -Uri "$($env:VIVANT_LLAMA_URL)/health" -TimeoutSec 2
            if ($h0.StatusCode -eq 200) { $alreadyUp = $true }
        }
        catch { }
        if ($alreadyUp) {
            Write-Host "Cerveau lent deja actif sur le port $($brain.port) : on le reutilise." -ForegroundColor Green
        }
        else {
            Write-Host "Demarrage du cerveau lent (llama-server)..." -ForegroundColor Cyan
            $brainProc = Start-Process -PassThru -WindowStyle Hidden -FilePath $brain.server_exe -ArgumentList $brain.server_args
        }
        if (-not $alreadyUp) {
            Write-Host "Le cerveau lent charge en arriere-plan; l'audio demarre sans attendre." -ForegroundColor Yellow
        }
    }
    else {
        Write-Host "config\slow_brain.json present mais serveur ou modele introuvable : faux cerveau." -ForegroundColor Yellow
    }
}

$supervisor = $null
try {
    $supervisor = Start-Process -PassThru -NoNewWindow -FilePath ".\.venv\Scripts\python.exe" -ArgumentList "-m supervisor_daemon.main"
    Start-Sleep -Seconds 2
    if ($supervisor.HasExited) {
        throw "Le superviseur s'est arrêté avant le démarrage du cockpit."
    }
    & .\.venv\Scripts\python.exe -m dev_cockpit.main
}
finally {
    if ($supervisor -and -not $supervisor.HasExited) {
        # Arrêt gracieux : le superviseur ferme aussi ses processus modules.
        & .\.venv\Scripts\python.exe -c "import time; from shared_contracts.bus_client import BusNode; from shared_contracts.topics import Topic; n=BusNode('step1_launcher'); time.sleep(0.25); [(n.publish(Topic.SYS_SHUTDOWN, {'reason':'cockpit_closed'}), time.sleep(0.10)) for _ in range(3)]; time.sleep(0.25); n.close()"
        try {
            Wait-Process -Id $supervisor.Id -Timeout 10 -ErrorAction Stop
        }
        catch {
            # Repli limité à l'arbre du superviseur démarré ci-dessus.
            & taskkill.exe /PID $supervisor.Id /T /F | Out-Null
        }
    }
    # Le cerveau lent demarre avec nous, il s'arrete avec nous (par PID : on ne touche pas aux autres llama-server).
    if ($brainProc -and -not $brainProc.HasExited) {
        Stop-Process -Id $brainProc.Id -Force -ErrorAction SilentlyContinue
    }
}
