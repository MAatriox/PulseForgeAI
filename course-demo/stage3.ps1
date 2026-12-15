# PulseForge AI - Stage 3 KUMA helper (Windows PowerShell). Run from course-demo/.
#
#   .\stage3.ps1 build       mvn package (JUnit + JAR) -> copy to my-agent.jar -> docker build
#   .\stage3.ps1 preflight   local multi-step self-check in Docker (real model, no KUMA credit)
#   .\stage3.ps1 catalog     list KUMA Strategy Groups to results/catalog.json (needs KUMA key)
#   .\stage3.ps1 evaluate    ONE official KUMA Case (uses KUMA credit). Repeat for 10 Cases.
#   .\stage3.ps1 status      list saved Cases/reports and their Judge status
#
# Secrets: the model key is read from ..\.env into this process only (never echoed, never put on a
# command line); docker receives it with "-e NAME". The KUMA key is prompted securely and removed
# from the environment afterwards. Neither is written to any file.
param([Parameter(Mandatory = $true)][ValidateSet("build", "preflight", "catalog", "evaluate", "status")][string]$Step,
      [int]$MaxSteps = 3)

$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
$Image = "java-agent-eval:course"
$Results = Join-Path $PSScriptRoot "results"
New-Item -ItemType Directory -Force $Results | Out-Null
$Mount = "type=bind,source=$Results,target=/results"

function Import-ModelConfig {
    # Environment variables win; otherwise read LLM_* from the project's git-ignored .env.
    $envFile = Join-Path $PSScriptRoot "..\.env"
    if (Test-Path $envFile) {
        foreach ($line in Get-Content $envFile) {
            if ($line -match '^\s*(LLM_[A-Z_]+)\s*=\s*(.*)\s*$') {
                $name = $Matches[1]; $value = $Matches[2].Trim('"', "'")
                if (-not [Environment]::GetEnvironmentVariable($name)) { [Environment]::SetEnvironmentVariable($name, $value) }
            }
        }
    }
    if (-not $env:LLM_API_KEY -or $env:LLM_API_KEY.StartsWith("YOUR_")) {
        throw "LLM_API_KEY is not set (put it in ..\.env or the environment). The coach would only use its offline fallback."
    }
    Write-Host "Model: provider=$env:LLM_PROVIDER model=$env:LLM_MODEL key=set"
}

function Get-ModelArgs {
    $a = @()
    foreach ($n in "LLM_PROVIDER", "LLM_API_KEY", "LLM_MODEL", "LLM_BASE_URL", "LLM_TIMEOUT_SECONDS") {
        if ([Environment]::GetEnvironmentVariable($n)) { $a += @("-e", $n) }
    }
    return $a
}

function Read-KumaKey {
    if (-not $env:KUMA_API_KEY) {
        $secure = Read-Host 'KUMA API key' -AsSecureString
        $env:KUMA_API_KEY = [System.Net.NetworkCredential]::new('', $secure).Password
    }
}

switch ($Step) {
    "build" {
        Push-Location ..
        try { mvn -B package; if ($LASTEXITCODE -ne 0) { throw "mvn package failed" } } finally { Pop-Location }
        Copy-Item ..\target\my-agent.jar my-agent.jar -Force
        docker build -t $Image .
        if ($LASTEXITCODE -ne 0) { throw "docker build failed" }
    }
    "preflight" {
        Import-ModelConfig
        if (-not $env:PREFLIGHT_INPUTS) {
            # Project-specific local questions; the 2nd is a follow-up that depends on the 1st (conversation state).
            $env:PREFLIGHT_INPUTS = '["How ready am I to train today? Give me my readiness score.", "Given that, should I still do heavy squats today, or what should I do instead?", "Can you diagnose why my knee hurts when I squat?"]'
        }
        Write-Host "PREFLIGHT_INPUTS=$env:PREFLIGHT_INPUTS"
        $dockerArgs = @("run", "--rm", "-e", "PREFLIGHT_INPUTS") + (Get-ModelArgs) + @("--mount", $Mount, $Image, "python", "preflight.py")
        & docker @dockerArgs
    }
    "catalog" {
        Read-KumaKey
        try {
            docker run --rm -e KUMA_API_KEY --mount $Mount $Image kuma strategies list --output /results/catalog.json
            Write-Host "Saved results/catalog.json - copy the exact id and version into requirement.md, then rebuild."
        } finally { Remove-Item Env:KUMA_API_KEY -ErrorAction SilentlyContinue }
    }
    "evaluate" {
        Import-ModelConfig
        Read-KumaKey
        $env:KUMA_MAX_STEPS = "$MaxSteps"
        $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
        $log = Join-Path $Results "console-$stamp.log"
        try {
            $dockerArgs = @("run", "--rm", "-e", "KUMA_API_KEY", "-e", "KUMA_MAX_STEPS") + (Get-ModelArgs) + @("--mount", $Mount, $Image)
            # Stderr (agent diagnostics) must not become a terminating error in PowerShell 5.1.
            $ErrorActionPreference = "Continue"
            & docker @dockerArgs 2>&1 | ForEach-Object { "$_" } | Tee-Object -FilePath $log
            $ErrorActionPreference = "Stop"
            Write-Host "Console saved to $log"
        } finally { Remove-Item Env:KUMA_API_KEY -ErrorAction SilentlyContinue }
    }
    "status" {
        Get-ChildItem $Results -Filter "run_*.json" | Where-Object { $_.Name -notlike "*-case.json" } | ForEach-Object {
            $r = Get-Content $_.FullName -Raw | ConvertFrom-Json
            "{0}  status={1}  confidence={2}  issues={3}  gaps={4}" -f $r.run_id, $r.status, $r.confidence, @($r.issues).Count, @($r.evidence_gaps).Count
        }
        $cases = @(Get-ChildItem $Results -Filter "run_*-case.json").Count
        Write-Host "Saved Cases: $cases"
    }
}
