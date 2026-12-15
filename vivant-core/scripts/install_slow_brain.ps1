#Requires -Version 5.1
<#
.SYNOPSIS
  Installe le "cerveau lent" de vivant-core : llama.cpp (build CUDA) + un modele GGUF 4B.

.DESCRIPTION
  1. Verifie la carte NVIDIA et le pilote.
  2. Telecharge la derniere build Windows CUDA de llama.cpp dans tools\llama.cpp\
     (version CUDA choisie selon ton pilote).
  3. Telecharge le modele (Q4_K_M) dans models_weights\slow_brain.gguf, avec verification SHA-256.
  4. Ecrit config\slow_brain.json (lu par scripts\run_step1.ps1 pour demarrer le serveur tout seul).
  5. Fait un vrai test : demarre le serveur, pose une question, mesure la vitesse et la VRAM.

  Rien n'est installe en dehors du dossier vivant-core. Relancer le script est sans danger :
  ce qui est deja present et valide n'est pas retelecharge (sauf avec -Force).

.PARAMETER Modele
  qwen3-4b    (defaut) Qwen3-4B-Instruct-2507 : modele sans mode "reflexion", ~2,5 Go, bon en francais.
  qwen3.5-4b  Qwen3.5-4B, plus recent, ~3 Go. Le mode reflexion est desactive au lancement du serveur.

.PARAMETER Quant
  Quantification a telecharger (defaut Q4_K_M, le choix prevu par la feuille de route).

.PARAMETER Contexte
  Taille du contexte du serveur (defaut 2048 : les prompts du module 10 sont courts, et ca economise de la VRAM).

.PARAMETER Port
  Port local du serveur (defaut 8089, pour ne pas entrer en conflit avec un autre llama-server sur 8080).

.PARAMETER Force
  Retelecharge meme si le modele et llama.cpp sont deja la.

.PARAMETER Cuda12
  Force la build CUDA 12.x (la plus compatible) meme si ton pilote accepte CUDA 13.

.PARAMETER SansLlamaCpp
  N'installe que le modele.

.PARAMETER SansTest
  Saute le test final (demarrage du serveur + question).

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\install_slow_brain.ps1

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\install_slow_brain.ps1 -Modele qwen3.5-4b
#>
[CmdletBinding()]
param(
    [ValidateSet('qwen3-4b', 'qwen3.5-4b')]
    [string]$Modele = 'qwen3-4b',
    [string]$Quant = 'Q4_K_M',
    [int]$Contexte = 2048,
    [int]$Port = 8089,
    [switch]$Force,
    [switch]$Cuda12,
    [switch]$SansLlamaCpp,
    [switch]$SansTest
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # Invoke-WebRequest est tres lent avec la barre de progression
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }

# Budget VRAM du cerveau lent : 5,5 Go au total pour les deux systemes, moins 2,0 Go pour la voix rapide.
$BudgetVramMo = 3584

$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root
$ModelsDir  = Join-Path $Root 'models_weights'
$ToolsDir   = Join-Path $Root 'tools\llama.cpp'
$ModelPath  = Join-Path $ModelsDir 'slow_brain.gguf'
$MetaPath   = Join-Path $ModelsDir 'slow_brain.meta.json'
$ConfigPath = Join-Path $Root 'config\slow_brain.json'

# Modeles proposes. Le nom exact du fichier est lu sur Hugging Face (pas ecrit en dur ici).
$Catalogue = @{
    'qwen3-4b'   = @{
        Repo      = 'bartowski/Qwen_Qwen3-4B-Instruct-2507-GGUF'
        ExtraArgs = ''
    }
    'qwen3.5-4b' = @{
        Repo      = 'bartowski/Qwen_Qwen3.5-4B-GGUF'
        # Modele a "reflexion" par defaut : on la coupe, sinon la voix attendrait des secondes.
        ExtraArgs = '--chat-template-kwargs "{\"enable_thinking\":false}"'
    }
}

function Step([string]$m) { Write-Host ''; Write-Host ">> $m" -ForegroundColor Cyan }
function Ok([string]$m)   { Write-Host "   OK  $m" -ForegroundColor Green }
function Info([string]$m) { Write-Host "       $m" }
function Warn([string]$m) { Write-Host "   !!  $m" -ForegroundColor Yellow }

function Get-WebJson([string]$Url) {
    Invoke-RestMethod -Uri $Url -UseBasicParsing -Headers @{ 'User-Agent' = 'vivant-core-installer' }
}

# Builds Windows CUDA d'une release : (asset, version CUDA). Exclut les paquets cudart et, si besoin, CUDA 13.
function Get-CudaBuilds($Release, [bool]$Allow13) {
    foreach ($a in $Release.assets) {
        if ($a.name -match '^llama-.*-bin-win-cuda-(\d+(?:\.\d+)+)-x64\.zip$') {
            $cv = [version]$Matches[1]
            if ($cv.Major -ge 13 -and -not $Allow13) { continue }
            [pscustomobject]@{ Asset = $a; Cuda = $cv }
        }
    }
}

function Save-File([string]$Url, [string]$Dest) {
    $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
    if ($curl) {
        # curl.exe (fourni avec Windows 10/11) : barre de progression et reprise en cas de coupure.
        & curl.exe -L --fail --retry 5 --retry-delay 3 -C - -o $Dest $Url
        if ($LASTEXITCODE -ne 0) { throw "Telechargement echoue (curl code $LASTEXITCODE) : $Url" }
    }
    else {
        Info 'curl.exe absent : telechargement simple (sans barre de progression).'
        Invoke-WebRequest -Uri $Url -OutFile $Dest -UseBasicParsing
    }
}

function Get-VramUsedMo {
    try {
        $v = & nvidia-smi.exe --query-gpu=memory.used --format=csv,noheader,nounits | Select-Object -First 1
        return [int]($v.Trim())
    }
    catch { return -1 }
}

function Test-FreeSpace([string]$Path, [int64]$NeededBytes) {
    try {
        $drive = (Get-Item -LiteralPath $Path).PSDrive
        if ($drive -and $drive.Free -lt $NeededBytes) {
            $needGo = [math]::Round($NeededBytes / 1GB, 1)
            $freeGo = [math]::Round($drive.Free / 1GB, 1)
            throw "Espace disque insuffisant : $needGo Go necessaires, $freeGo Go libres."
        }
    }
    catch [System.Management.Automation.RuntimeException] { throw }
    catch { }   # lecteur reseau ou inconnu : on ne bloque pas
}

# ---------------------------------------------------------------- 1. Carte graphique
Step 'Verification de la carte graphique NVIDIA'
if (-not [Environment]::Is64BitOperatingSystem) { throw 'Windows 64 bits requis.' }
if (-not (Get-Command nvidia-smi.exe -ErrorAction SilentlyContinue)) {
    throw "nvidia-smi introuvable. Installe ou mets a jour le pilote NVIDIA (https://www.nvidia.com/drivers), puis relance ce script."
}
$gpuLine = & nvidia-smi.exe --query-gpu=name,driver_version,memory.total --format=csv,noheader,nounits | Select-Object -First 1
$p = $gpuLine -split ',\s*'
$GpuName = $p[0].Trim()
$Driver = [version]($p[1].Trim())
$VramTotalMo = [int]($p[2].Trim())
Ok "$GpuName, pilote $Driver, $VramTotalMo Mo de VRAM"
if ($VramTotalMo -lt 6000) { Warn 'Moins de 6 Go de VRAM : le cerveau lent et la voix rapide risquent de ne pas tenir ensemble.' }

New-Item -ItemType Directory -Force -Path $ModelsDir | Out-Null

# ---------------------------------------------------------------- 2. llama.cpp
$ServerExe = Join-Path $ToolsDir 'llama-server.exe'
if ($SansLlamaCpp) {
    Step 'llama.cpp : ignore (-SansLlamaCpp)'
}
else {
    Step 'Installation de llama.cpp (build Windows CUDA)'
    $versionFile = Join-Path $ToolsDir 'VERSION.txt'
    $found = Get-ChildItem -Path $ToolsDir -Filter 'llama-server.exe' -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($found -and -not $Force) {
        $ServerExe = $found.FullName
        $v = if (Test-Path $versionFile) { (Get-Content $versionFile -Raw).Trim() } else { 'version inconnue' }
        Ok "deja installe ($v). Utilise -Force pour mettre a jour."
    }
    else {
        $api = 'https://api.github.com/repos/ggml-org/llama.cpp'
        # CUDA 13.x demande un pilote recent (580+). Sinon on prend le plus recent des CUDA 12.x.
        $allow13 = ($Driver.Major -ge 580) -and -not $Cuda12

        $rel = Get-WebJson "$api/releases/latest"
        $builds = @(Get-CudaBuilds $rel $allow13)
        if ($builds.Count -eq 0) {
            # Les versions stables vX.Y.Z ne portent plus de binaires : leur fichier nightly-tag.txt
            # donne le nom de la build bNNNN qui, elle, contient les .zip.
            $pin = $rel.assets | Where-Object { $_.name -eq 'nightly-tag.txt' } | Select-Object -First 1
            if ($pin) {
                $resp = Invoke-WebRequest -Uri $pin.browser_download_url -UseBasicParsing
                $nightly = ([System.Text.Encoding]::UTF8.GetString($resp.RawContentStream.ToArray())).Trim().TrimStart([char]0xFEFF)
                if ($nightly -match '^[A-Za-z0-9._-]+$') {
                    Info "Version stable $($rel.tag_name) -> build $nightly"
                    $rel = Get-WebJson "$api/releases/tags/$nightly"
                    $builds = @(Get-CudaBuilds $rel $allow13)
                }
            }
        }
        if ($builds.Count -eq 0) {
            # Dernier recours : la premiere release recente qui porte une build Windows CUDA.
            foreach ($r in @(Get-WebJson "$api/releases?per_page=30")) {
                $cand = @(Get-CudaBuilds $r $allow13)
                if ($cand.Count -gt 0) { $rel = $r; $builds = $cand; break }
            }
        }
        if ($builds.Count -eq 0) {
            $names = ($rel.assets | ForEach-Object { $_.name }) -join "`n  "
            throw "Aucune build Windows CUDA compatible avec ton pilote $Driver trouvee (derniere release verifiee : $($rel.tag_name)). Fichiers de cette release :`n  $names`nMets a jour ton pilote NVIDIA, ou installe llama.cpp a la main dans tools\llama.cpp."
        }
        Info "Version utilisee : $($rel.tag_name)"
        $best = $builds | Sort-Object Cuda -Descending | Select-Object -First 1
        $cudaTxt = $best.Cuda.ToString()
        Ok "Build choisie : $($best.Asset.name) (CUDA $cudaTxt)"

        $cudart = $rel.assets | Where-Object { $_.name -eq "cudart-llama-bin-win-cuda-$cudaTxt-x64.zip" } | Select-Object -First 1

        Test-FreeSpace $Root ([int64]($best.Asset.size + 600MB))
        $tmp = Join-Path $env:TEMP 'vivant_llama_dl'
        New-Item -ItemType Directory -Force -Path $tmp | Out-Null
        if (Test-Path $ToolsDir) { Remove-Item -Recurse -Force $ToolsDir }
        New-Item -ItemType Directory -Force -Path $ToolsDir | Out-Null

        $zip1 = Join-Path $tmp $best.Asset.name
        Save-File $best.Asset.browser_download_url $zip1
        Expand-Archive -Path $zip1 -DestinationPath $ToolsDir -Force
        if ($cudart) {
            $zip2 = Join-Path $tmp $cudart.name
            Save-File $cudart.browser_download_url $zip2
            Expand-Archive -Path $zip2 -DestinationPath $ToolsDir -Force
        }
        else {
            Warn "Pas de paquet cudart pour CUDA $cudaTxt : on suppose que les DLL CUDA sont deja dans la build ou sur ton PC."
        }
        Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue

        $found = Get-ChildItem -Path $ToolsDir -Filter 'llama-server.exe' -Recurse | Select-Object -First 1
        if (-not $found) { throw 'llama-server.exe introuvable apres extraction.' }
        $ServerExe = $found.FullName
        "$($rel.tag_name) - $($best.Asset.name)" | Set-Content -Path $versionFile -Encoding UTF8
        $out = cmd.exe /c "`"$ServerExe`" --version 2>&1"
        if ($LASTEXITCODE -ne 0) {
            throw "llama-server ne demarre pas (code $LASTEXITCODE). Sortie :`n$($out -join "`n")`nMets a jour ton pilote NVIDIA, ou relance avec -Force -Cuda12."
        }
        Ok "llama-server pret : $(($out | Select-Object -Last 1))"
    }
}

# ---------------------------------------------------------------- 3. Modele
Step "Modele : $Modele ($Quant)"
$entry = $Catalogue[$Modele]
$hf = Get-WebJson "https://huggingface.co/api/models/$($entry.Repo)?blobs=true"
$quantRegex = '-' + [regex]::Escape($Quant) + '\.gguf$'
$cands = @($hf.siblings | Where-Object {
        $_.rfilename -match $quantRegex -and $_.rfilename -notmatch 'mmproj' -and $_.rfilename -notmatch '-\d{5}-of-\d{5}'
    })
if ($cands.Count -eq 0) {
    $all = ($hf.siblings | ForEach-Object { $_.rfilename }) -join "`n  "
    throw "Aucun fichier $Quant dans $($entry.Repo). Fichiers disponibles :`n  $all"
}
$remote = $cands[0]
$remoteName = $remote.rfilename
$remoteSize = if ($remote.lfs -and $remote.lfs.size) { [int64]$remote.lfs.size } else { [int64]$remote.size }
$remoteSha = if ($remote.lfs -and $remote.lfs.sha256) { ([string]$remote.lfs.sha256).ToLower() } else { '' }
Info "Depot : $($entry.Repo)"
Info ("Fichier : {0} ({1} Go)" -f $remoteName, [math]::Round($remoteSize / 1GB, 2))

$haveGood = $false
if ((Test-Path $ModelPath) -and (Test-Path $MetaPath) -and -not $Force) {
    try {
        $m = Get-Content $MetaPath -Raw | ConvertFrom-Json
        if ($m.repo -eq $entry.Repo -and $m.file -eq $remoteName -and $m.sha256 -eq $remoteSha -and
            (Get-Item $ModelPath).Length -eq $remoteSize) { $haveGood = $true }
    }
    catch { }
}

if ($haveGood) {
    Ok 'Modele deja installe et identique a la version en ligne.'
}
else {
    Test-FreeSpace $ModelsDir ($remoteSize + 1GB)
    $part = "$ModelPath.part"
    $url = "https://huggingface.co/$($entry.Repo)/resolve/main/$([uri]::EscapeDataString($remoteName))"
    if ($Force -and (Test-Path $part)) { Remove-Item -Force $part }
    if (-not ((Test-Path $part) -and ((Get-Item $part).Length -eq $remoteSize))) {
        Save-File $url $part
    }
    $size = (Get-Item $part).Length
    if ($size -ne $remoteSize) {
        throw "Taille inattendue ($size octets au lieu de $remoteSize). Relance le script : le telechargement reprendra."
    }
    if ($remoteSha) {
        Info 'Verification SHA-256...'
        $hash = (Get-FileHash -Algorithm SHA256 -Path $part).Hash.ToLower()
        if ($hash -ne $remoteSha) {
            Remove-Item -Force $part
            throw 'SHA-256 different de celui annonce par Hugging Face : fichier supprime. Relance le script.'
        }
        Ok 'SHA-256 verifie.'
    }
    else {
        Warn 'Hugging Face ne fournit pas de SHA-256 pour ce fichier : verification de la taille seulement.'
    }
    Move-Item -Force -Path $part -Destination $ModelPath
    @{ model_key = $Modele; repo = $entry.Repo; file = $remoteName; sha256 = $remoteSha; size = $remoteSize; installed = (Get-Date).ToString('s') } |
        ConvertTo-Json | Set-Content -Path $MetaPath -Encoding UTF8
    Ok "Modele installe : $ModelPath"
}

# ---------------------------------------------------------------- 4. Configuration
Step 'Ecriture de config\slow_brain.json'
$serverArgs = '-m "models_weights\slow_brain.gguf" -ngl 99 -c {0} -np 1 --host 127.0.0.1 --port {1} --alias slow-brain --jinja' -f $Contexte, $Port
if ($entry.ExtraArgs) { $serverArgs += ' ' + $entry.ExtraArgs }
$exeRel = $ServerExe
if ($ServerExe.StartsWith($Root, [StringComparison]::OrdinalIgnoreCase)) { $exeRel = $ServerExe.Substring($Root.Length).TrimStart('\') }
New-Item -ItemType Directory -Force -Path (Split-Path $ConfigPath) | Out-Null
@{
    model_key   = $Modele
    server_exe  = $exeRel
    model       = 'models_weights\slow_brain.gguf'
    port        = $Port
    server_args = $serverArgs
} | ConvertTo-Json | Set-Content -Path $ConfigPath -Encoding UTF8
Ok $ConfigPath

# Ces fichiers sont propres a ton PC : on ne les publie pas sur GitHub.
$gi = Join-Path $Root '.gitignore'
if (Test-Path $gi) {
    $lines = Get-Content $gi
    $add = @()
    if ($lines -notcontains 'tools/') { $add += 'tools/' }
    if ($lines -notcontains 'config/slow_brain.json') { $add += 'config/slow_brain.json' }
    if ($add.Count -gt 0) { Add-Content -Path $gi -Value (@('', '# Cerveau lent installe localement') + $add) }
}

# ---------------------------------------------------------------- 5. Test reel
if ($SansTest -or -not (Test-Path $ServerExe)) {
    Step 'Test final : ignore'
}
else {
    Step 'Test reel : demarrage du serveur et une question'
    $vramBefore = Get-VramUsedMo
    $logOut = Join-Path $env:TEMP 'vivant_llama_test.out.log'
    $logErr = Join-Path $env:TEMP 'vivant_llama_test.err.log'
    $proc = Start-Process -FilePath $ServerExe -ArgumentList $serverArgs -WorkingDirectory $Root `
        -PassThru -WindowStyle Hidden -RedirectStandardOutput $logOut -RedirectStandardError $logErr
    try {
        $base = "http://127.0.0.1:$Port"
        $ready = $false
        $t0 = Get-Date
        while (((Get-Date) - $t0).TotalSeconds -lt 180) {
            if ($proc.HasExited) { break }
            try {
                $h = Invoke-WebRequest -UseBasicParsing -Uri "$base/health" -TimeoutSec 2
                if ($h.StatusCode -eq 200) { $ready = $true; break }
            }
            catch { Start-Sleep -Milliseconds 800 }   # 503 = modele en cours de chargement
        }
        if (-not $ready) {
            $tail = if (Test-Path $logErr) { (Get-Content $logErr -Tail 15) -join "`n" } else { '(pas de journal)' }
            throw "Le serveur n'a pas demarre. Dernieres lignes du journal ($logErr) :`n$tail"
        }
        Ok ("Serveur pret en {0:N0} s" -f ((Get-Date) - $t0).TotalSeconds)

        # Meme forme de requete que le module 10 (reponse JSON contrainte par un schema).
        $payload = @{
            model           = 'slow-brain'
            messages        = @(
                @{ role = 'system'; content = 'Tu es une IA qui parle francais a voix haute. Reponds en une phrase courte, naturelle. Reponds uniquement avec un objet JSON : {"reply": "...", "certainty": 0 a 1, "used_facts": []}.' },
                @{ role = 'user'; content = "Parole de l'interlocuteur : ""Salut, ca va ? Tu as bien dormi ?""" }
            )
            temperature     = 0.5
            max_tokens      = 80
            response_format = @{
                type   = 'json_object'
                schema = @{
                    type       = 'object'
                    properties = @{
                        reply      = @{ type = 'string' }
                        certainty  = @{ type = 'number' }
                        used_facts = @{ type = 'array'; items = @{ type = 'integer' } }
                    }
                    required   = @('reply', 'certainty', 'used_facts')
                }
            }
        }
        $json = $payload | ConvertTo-Json -Depth 10 -Compress
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($json)
        $resp = Invoke-WebRequest -UseBasicParsing -Uri "$base/v1/chat/completions" -Method Post `
            -ContentType 'application/json; charset=utf-8' -Body $bytes -TimeoutSec 120
        $text = [System.Text.Encoding]::UTF8.GetString($resp.RawContentStream.ToArray())
        $j = $text | ConvertFrom-Json
        $content = $j.choices[0].message.content
        Info "Reponse brute : $content"

        $parsedOk = $false
        try { $o = $content | ConvertFrom-Json; if ($o.reply) { $parsedOk = $true } } catch { }
        if ($parsedOk) { Ok 'Le serveur respecte le schema JSON attendu par le module 10.' }
        else { Warn "Reponse hors schema JSON. Le module 10 sait extraire le JSON d'un texte, mais verifie la version de llama.cpp (-Force pour la mettre a jour)." }
        if ($content -match '<think>') { Warn 'Le modele a "reflechi" a voix haute (balise think) : choisis plutot -Modele qwen3-4b.' }

        if ($j.timings -and $j.timings.predicted_per_second) {
            $tps = [math]::Round([double]$j.timings.predicted_per_second, 1)
            Ok "Vitesse : $tps tokens/s"
        }
        $vramAfter = Get-VramUsedMo
        if ($vramBefore -ge 0 -and $vramAfter -ge 0) {
            $delta = $vramAfter - $vramBefore
            $msg = "VRAM prise par le cerveau lent : environ $delta Mo (budget : $BudgetVramMo Mo)"
            if ($delta -gt $BudgetVramMo) { Warn "$msg : trop gros. Essaie -Contexte 1536 ou une quantification plus petite (-Quant Q4_K_S)." }
            else { Ok $msg }
        }
    }
    finally {
        if ($proc -and -not $proc.HasExited) { Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue }
    }
}

# ---------------------------------------------------------------- Fin
Write-Host ''
Write-Host '=== Cerveau lent installe ===' -ForegroundColor Green
Write-Host 'Lance vivant-core comme d''habitude (Lancer_Vivant_Core.bat) : le serveur demarre tout seul'
Write-Host 'et le module 10 utilise le vrai cerveau. Pour revenir au faux cerveau :'
Write-Host '    set VIVANT_SLOW_BACKEND=fake'
