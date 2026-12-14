$ErrorActionPreference = "Stop"
$repoRoot = [System.IO.Path]::GetFullPath((Split-Path -Parent $PSScriptRoot))
$publishRoot = [System.IO.Path]::GetFullPath((Join-Path $repoRoot ".github-publish"))
$projectTarget = [System.IO.Path]::GetFullPath((Join-Path $publishRoot "vivant-core"))
$publishPrefix = $publishRoot.TrimEnd([System.IO.Path]::DirectorySeparatorChar) + [System.IO.Path]::DirectorySeparatorChar
if (-not $projectTarget.StartsWith($publishPrefix, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "Le dossier de publication est hors du cache prévu."
}

$remoteUrl = "https://github.com/LencodeurxD/ProjectS.git"

function Invoke-PublishGit {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$GitArgs)
    & git -C $publishRoot @GitArgs
    if ($LASTEXITCODE -ne 0) {
        throw "La commande Git a échoué : git $($GitArgs -join ' ')"
    }
}

try {
    if (-not (Get-Command git -ErrorAction SilentlyContinue)) {
        throw "Git n'est pas installé ou n'est pas dans PATH."
    }

    if (-not (Test-Path -LiteralPath (Join-Path $publishRoot ".git"))) {
        if (Test-Path -LiteralPath $publishRoot) {
            throw "Le cache .github-publish existe mais n'est pas un clone Git valide."
        }
        & git clone $remoteUrl $publishRoot
        if ($LASTEXITCODE -ne 0) {
            throw "Impossible de cloner le dépôt GitHub. Vérifie ta connexion et ton accès."
        }
    }
    else {
        $dirty = @(& git -C $publishRoot status --porcelain)
        if ($LASTEXITCODE -ne 0) {
            throw "Impossible de vérifier le clone de publication."
        }
        if ($dirty.Count -gt 0) {
            throw "Le clone de publication contient des changements non publiés; vérifie .github-publish avant de continuer."
        }
        Invoke-PublishGit pull --ff-only origin main
    }

    if (-not (Test-Path -LiteralPath $projectTarget -PathType Container)) {
        throw "Le dépôt GitHub ne contient plus le dossier attendu ProjectS/vivant-core."
    }

    $excludedDirs = @(
        (Join-Path $repoRoot ".git"),
        (Join-Path $repoRoot ".github-publish"),
        (Join-Path $repoRoot ".venv"),
        (Join-Path $repoRoot "venv"),
        (Join-Path $repoRoot "data"),
        (Join-Path $repoRoot "models_weights"),
        (Join-Path $repoRoot ".pytest_cache"),
        (Join-Path $repoRoot ".ruff_cache"),
        (Join-Path $repoRoot "vivant_core.egg-info")
    )
    $copyArgs = @($repoRoot, $projectTarget, "/MIR", "/R:2", "/W:1", "/XD") + $excludedDirs + @(
        "/NFL", "/NDL", "/NJH", "/NJS", "/NP"
    )
    & robocopy.exe @copyArgs
    $copyResult = $LASTEXITCODE
    if ($copyResult -ge 8) {
        throw "La synchronisation des fichiers a échoué (robocopy $copyResult)."
    }

    $weightsTarget = Join-Path $projectTarget "models_weights"
    New-Item -ItemType Directory -Path $weightsTarget -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path $repoRoot "models_weights\manifest.json") `
        -Destination (Join-Path $weightsTarget "manifest.json") -Force

    $authorName = & git -C $publishRoot config user.name 2>$null
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($authorName)) {
        $authorName = Read-Host "Nom à afficher comme auteur des commits"
        if ([string]::IsNullOrWhiteSpace($authorName)) {
            throw "Un nom d'auteur Git est requis pour créer le commit."
        }
        Invoke-PublishGit config user.name $authorName.Trim()
    }
    $authorEmail = & git -C $publishRoot config user.email 2>$null
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($authorEmail)) {
        $authorEmail = Read-Host "Email des commits (utilise l'adresse noreply GitHub si tu préfères)"
        if ([string]::IsNullOrWhiteSpace($authorEmail)) {
            throw "Un email d'auteur Git est requis pour créer le commit."
        }
        Invoke-PublishGit config user.email $authorEmail.Trim()
    }

    Invoke-PublishGit add --all
    $stagedFiles = @(& git -C $publishRoot diff --cached --name-only --diff-filter=ACMR)
    if ($LASTEXITCODE -ne 0) {
        throw "Impossible d'inspecter les fichiers préparés pour l'envoi."
    }
    $tooLarge = @()
    foreach ($relativePath in $stagedFiles) {
        $filePath = Join-Path $publishRoot $relativePath
        if (Test-Path -LiteralPath $filePath -PathType Leaf) {
            $file = Get-Item -LiteralPath $filePath
            if ($file.Length -gt 50MB) {
                $tooLarge += "{0} ({1:N1} Mo)" -f $relativePath, ($file.Length / 1MB)
            }
        }
    }
    if ($tooLarge.Count -gt 0) {
        Write-Host "Envoi annulé : fichiers individuels de plus de 50 Mo :" -ForegroundColor Red
        $tooLarge | ForEach-Object { Write-Host "  $_" -ForegroundColor Red }
        throw "Ces fichiers ne seront pas envoyés. Ajoute-les aux exclusions ou utilise Git LFS explicitement."
    }

    & git -C $publishRoot diff --cached --quiet
    $stagedDiff = $LASTEXITCODE
    if ($stagedDiff -eq 1) {
        $stamp = Get-Date -Format "yyyy-MM-dd HH:mm"
        Invoke-PublishGit commit -m "chore: sync vivant-core $stamp"
    }
    elseif ($stagedDiff -ne 0) {
        throw "Impossible de vérifier les changements préparés."
    }

    Invoke-PublishGit push origin main
    Write-Host "Projet synchronisé dans ProjectS/vivant-core/." -ForegroundColor Green
}
catch {
    Write-Host $_ -ForegroundColor Red
    exit 1
}
