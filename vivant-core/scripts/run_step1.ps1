$ErrorActionPreference = "Stop"
Write-Host "=== Demarrage pile Etape 1 ===" -ForegroundColor Cyan
$env:PYTHONPATH = "modules/00_shared_contracts;modules/02_supervisor_daemon;modules/03_hardware_governor;modules/09_dev_cockpit"
$supervisor = Start-Process -PassThru -NoNewWindow -FilePath ".\.venv\Scripts\python.exe" -ArgumentList "-m supervisor_daemon.main"

try {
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
}
