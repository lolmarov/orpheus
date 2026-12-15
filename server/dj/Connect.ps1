param(
    [Parameter(Mandatory=$true)]
    [ValidatePattern('^[a-z0-9][a-z0-9.-]+$')]
    [string]$Server,
    [switch]$Check
)
$ErrorActionPreference = 'Stop'
function Invoke-OrpheusAccount {
    param([string]$Token)
    $value = ([string]$Token).Trim()
    if ($PSBoundParameters.ContainsKey('Token') -and $value -cnotmatch '\A[a-zA-Z0-9_-]{20,128}\z') { return 'INVALID' }
    $process = New-Object System.Diagnostics.Process
    $info = $process.StartInfo
    $info.FileName = "$env:SystemRoot\System32\OpenSSH\ssh.exe"
    $info.Arguments = "-T -o BatchMode=yes -o StrictHostKeyChecking=yes -o ConnectTimeout=6 -o ClearAllForwardings=yes -o ForwardAgent=no root@$Server python3 -B /opt/orpheus-dj/account.py"
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardInput = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    try {
        [void]$process.Start()
        $output = $process.StandardOutput.ReadToEndAsync()
        $errors = $process.StandardError.ReadToEndAsync()
        $process.StandardInput.WriteLine($value)
        $process.StandardInput.Close()
        if (!$process.WaitForExit(55000)) { $process.Kill(); return 'ERROR' }
        if ($process.ExitCode -ne 0) { return 'OFFLINE' }
        $status = $output.Result.Trim()
        if ($status -cin @('READY','INVALID','EMPTY','OFFLINE','ERROR')) { return $status }
        return 'ERROR'
    } catch { return 'ERROR' }
    finally { $process.Dispose() }
}
if ($Check) { Invoke-OrpheusAccount; exit }
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[System.Windows.Forms.Application]::EnableVisualStyles()
. "$PSScriptRoot\LoginForm.ps1"
Show-OrpheusLogin
