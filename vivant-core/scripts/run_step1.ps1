$ErrorActionPreference = "Stop"
Write-Host "=== Demarrage pile Etape 1 ===" -ForegroundColor Cyan
Start-Process -NoNewWindow -FilePath ".\.venv\Scripts\python.exe" -ArgumentList "-m supervisor_daemon.main"
Start-Sleep -Seconds 2
& .\.venv\Scripts\python.exe -m dev_cockpit.main
