param(
    [Parameter(Mandatory)][string]$Adb,
    [Parameter(Mandatory)][string]$Serial,
    [Parameter(Mandatory)][ValidatePattern('^[\w.#,]+$')][string]$Classes,
    [string]$Log = 'phone-test-results.log'
)
$ErrorActionPreference = 'Stop'
$component = 'dev.mate.assistant/dev.mate.assistant.MateControls'
$selection = (& $Adb -s $Serial shell settings get secure enabled_accessibility_services) -join ''
if ($LASTEXITCODE -or ($selection.Trim() -split ':') -notcontains $component) {
    throw 'Connect the phone and enable Mate screen controls manually before testing.'
}
# Instrumentation restarts the target process. Reconnect only the already-granted service.
$reconnect = Start-Job -ArgumentList $Adb,$Serial,$component -ScriptBlock {
    param($adbPath,$device,$mate)
    Start-Sleep -Seconds 2
    $selected = ((& $adbPath -s $device shell settings get secure enabled_accessibility_services) -join '').Trim()
    if (($selected -split ':') -notcontains $mate) { return }
    $others = @($selected -split ':' | Where-Object { $_ -ne $mate }) -join ':'
    if (!$others) { $others = 'null' }
    try {
        & $adbPath -s $device shell settings put secure enabled_accessibility_services $others
        Start-Sleep -Seconds 1
    } finally {
        $current = ((& $adbPath -s $device shell settings get secure enabled_accessibility_services) -join '').Trim()
        $services = @()
        if ($current -and $current -ne 'null') { $services = @($current -split ':') }
        $restored = (@($services) + $mate | Select-Object -Unique) -join ':'
        & $adbPath -s $device shell settings put secure enabled_accessibility_services $restored
    }
}
try {
    & $Adb -s $Serial shell am instrument -w -r -e class $Classes dev.mate.assistant.test/android.test.InstrumentationTestRunner > $Log
    $result = $LASTEXITCODE
    Receive-Job $reconnect -Wait | Out-Null
    Get-Content $Log -Tail 20
    if ($result -or (Get-Content -Raw $Log) -notmatch 'OK \(\d+ tests?\)') {
        throw 'Phone tests failed or the USB session ended before a complete result was captured.'
    }
} finally {
    Remove-Job $reconnect -Force -ErrorAction SilentlyContinue
}
