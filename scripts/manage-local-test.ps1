param(
    [ValidateSet('Start','StartAll','Stop','Status','DeviceFault','UseKimi','UseFaultModel','Frontend','ModelFixture')]
    [string]$Action='Status',
    [string]$Device,
    [string]$Mode
)
$ErrorActionPreference='Stop'
$tipRoot=(Resolve-Path -LiteralPath (Split-Path -Parent $PSScriptRoot)).Path
$tipPython=Join-Path $env:USERPROFILE '.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe'
if (!(Test-Path -LiteralPath $tipPython)) { $tipPython=(Get-Command python).Source }
$tipTool=Join-Path $PSScriptRoot 'local-test-environment.py'
function Stop-TipOwnedService([string]$Name) {
    $tipRegistry=Join-Path $tipRoot '.local-test\processes.json'
    if (Test-Path -LiteralPath $tipRegistry) {
        $tipEntries=Get-Content -LiteralPath $tipRegistry -Raw | ConvertFrom-Json
        foreach ($tipEntry in $tipEntries.PSObject.Properties) {
            if ($Name -ne '*' -and $tipEntry.Name -ne $Name) { continue }
            $tipProcess=Get-CimInstance Win32_Process -Filter "ProcessId=$($tipEntry.Value.pid)" -ErrorAction SilentlyContinue
            if ($tipProcess -and $tipProcess.CommandLine -and $tipProcess.CommandLine.Contains($tipRoot)) {
                Stop-Process -Id $tipProcess.ProcessId -Force -ErrorAction SilentlyContinue
                Write-Output "Stopped owned service: $($tipEntry.Name)"
            }
        }
    }
    if ($Name -eq '*') {
        $managedProcs=Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='node.exe'" -ErrorAction SilentlyContinue
        foreach ($proc in $managedProcs) {
            if ($proc.CommandLine -and $proc.CommandLine.Contains($tipRoot)) {
                Stop-Process -Id $proc.ProcessId -Force -ErrorAction SilentlyContinue
                Write-Output "Stopped workspace process: PID $($proc.ProcessId)"
            }
        }
    }
}
Push-Location -LiteralPath $tipRoot
try {
    switch ($Action) {
        'Stop' { Stop-TipOwnedService '*' }
        'Status' { & $tipPython -X utf8 $tipTool status }
        'Frontend' { & $tipPython -X utf8 $tipTool frontend }
        'ModelFixture' { & $tipPython -X utf8 $tipTool model-fixture }
        'DeviceFault' { & $tipPython -X utf8 $tipTool fault $Device $Mode }
        'Start' { & $tipPython -X utf8 $tipTool backend; if ($LASTEXITCODE -eq 0) { & $tipPython -X utf8 $tipTool start } }
        'StartAll' {
            & $tipPython -X utf8 $tipTool start-all
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        }
        'UseKimi' { Stop-TipOwnedService 'backend'; & $tipPython -X utf8 $tipTool backend --provider moonshot }
        'UseFaultModel' { Stop-TipOwnedService 'backend'; & $tipPython -X utf8 $tipTool backend --provider fault }
    }
}
finally { Pop-Location }
