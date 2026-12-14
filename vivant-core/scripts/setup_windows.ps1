$ErrorActionPreference = "Stop"
Write-Host "=== Configuration environnement vivant-core (Windows 11) ===" -ForegroundColor Cyan

if (-not (Get-Command python -ErrorAction SilentlyContinue)) {
    Write-Error "Python 3.11 requis dans le PATH."
}

$pyVer = python -c "import sys; print(f'{sys.version_info.major}.{sys.version_info.minor}')"
Write-Host "Python detecte : $pyVer"

if (-not (Test-Path ".venv")) {
    python -m venv .venv
}

& .\.venv\Scripts\python.exe -m pip install --upgrade pip
& .\.venv\Scripts\pip.exe install -e ".[dev]"
& .\.venv\Scripts\pip.exe install -e "modules/00_shared_contracts"

Write-Host "Installation terminee. Lancez pytest pour verifier les contrats." -ForegroundColor Green
