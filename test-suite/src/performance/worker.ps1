# Run just this worker on the chosen logical CPUs. Its PowerShell parent exits
# with the worker's status. Leave Gradle, the coordinator and other apps alone.
$ErrorActionPreference = 'Stop'
$process = [System.Diagnostics.Process]::GetCurrentProcess()
$mask = [long]0
foreach ($cpu in $args[0].Split(',')) {
    if ([int]$cpu -ge [IntPtr]::Size * 8) { throw "CPU $cpu exceeds the current Windows processor group" }
    $mask = $mask -bor ([long]1 -shl [int]$cpu)
}
if (($mask -band $process.ProcessorAffinity.ToInt64()) -ne $mask) {
    throw "Unavailable CPU in $($args[0])"
}
$process.ProcessorAffinity = [IntPtr]$mask
$process.Refresh()
if ($process.ProcessorAffinity.ToInt64() -ne $mask) { throw "Cannot set worker affinity" }

$command = ConvertFrom-Json -InputObject $env:VMF_WORKER_ARGS
$env:VMF_WORKER_ARGS = $null
$executable = $command[0]
$arguments = $command[1..($command.Count - 1)]
& $executable @arguments
exit $LASTEXITCODE
