# Starts TrustDesk with a real AI model through OpenRouter.
# Reads four settings from .env in the project folder and never prints their values.
# Usage: powershell -ExecutionPolicy Bypass -File scripts\run-real.ps1 [-Model <OpenRouter model name>]
# -Model is used instead of TRUSTDESK_AI_MODEL from .env, for this run only.

param([string]$Model)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $root '.env'

# Only these are loaded. Anything else in .env, such as a base URL, is ignored: the app already has the right one.
$allowed = 'OPENROUTER_API_KEY', 'TRUSTDESK_AI_MODEL', 'TRUSTDESK_AGENT_TOKEN', 'TRUSTDESK_MANAGER_TOKEN'

if (-not (Test-Path -LiteralPath $envFile)) {
    Write-Host 'No .env file found. Copy .env.example to .env and fill in OPENROUTER_API_KEY.'
    exit 1
}

$settings = @{}
foreach ($line in Get-Content -LiteralPath $envFile -Encoding UTF8) {
    if ($line -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=(.*)$') {
        $name = $Matches[1]
        $value = $Matches[2].Trim().Trim('"', "'").Trim()
        if ($allowed -ccontains $name -and $value) { $settings[$name] = $value }
    }
}

if (-not $settings.ContainsKey('OPENROUTER_API_KEY')) {
    Write-Host 'OPENROUTER_API_KEY is missing or blank in .env. Add it, then run this script again.'
    exit 1
}
$settings['TRUSTDESK_AI_PROVIDER'] = 'openrouter'
$fromEnv = $settings.Keys | Where-Object { $_ -ne 'TRUSTDESK_AI_PROVIDER' -and -not ($Model -and $_ -eq 'TRUSTDESK_AI_MODEL') } | Sort-Object
if ($Model) {
    $settings['TRUSTDESK_AI_MODEL'] = $Model
    Write-Host "Using the model from -Model: $Model"
}

# Set for this run only: the old values come back when the app stops
$before = @{}
foreach ($name in $settings.Keys) { $before[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
$code = 1
Push-Location -LiteralPath $root
try {
    foreach ($name in $settings.Keys) { [Environment]::SetEnvironmentVariable($name, $settings[$name], 'Process') }
    Write-Host "Starting TrustDesk with OpenRouter. Loaded from .env: $($fromEnv -join ', ')"
    & (Join-Path $root 'mvnw.cmd') spring-boot:run
    $code = $LASTEXITCODE
} finally {
    Pop-Location
    foreach ($name in $before.Keys) { [Environment]::SetEnvironmentVariable($name, $before[$name], 'Process') }
}
exit $code
