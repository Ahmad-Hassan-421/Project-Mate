param([Parameter(Mandatory)][string]$Adb, [Parameter(Mandatory)][string]$Serial)
$ErrorActionPreference = 'Stop'
function Voice-Log {
    (& $Adb -s $Serial logcat -d -s MateVoice) -join "`n"
}
function Count-Event([string]$Pattern) { ((Voice-Log) -split "`n" | Where-Object { $_ -match $Pattern } | Select-Object -Last 1) }
function Wait-Event([string]$Pattern, [string]$Before) {
    for ($attempt = 0; $attempt -lt 40; $attempt++) {
        $latest = Count-Event $Pattern
        if ($latest -and $latest -ne $Before) { return }
        Start-Sleep -Seconds 1
    }
    throw "Acoustic test could not confirm $Pattern"
}
function Say-Fixture([string]$Name) {
    $player = [System.Media.SoundPlayer]::new((Join-Path $PWD "downloads/acoustic-$Name.wav"))
    try { $player.PlaySync() } finally { $player.Dispose() }
}
$wake = Count-Event 'Bro wake phrase detected'
$ready = Count-Event 'Command microphone ready'
$battery = Count-Event 'Executing command: BATTERY'
$time = Count-Event 'Executing command: TIME'
$wakeReady = '(Quiet wake|Background wake) microphone ready'
$idle = Count-Event $wakeReady
try {
    Wait-Event $wakeReady $idle
    Say-Fixture 'bro'
    Wait-Event 'Bro wake phrase detected' $wake
    Wait-Event 'Command microphone ready' $ready
    $ready = Count-Event 'Command microphone ready'
    Say-Fixture 'battery'
    Wait-Event 'Executing command: BATTERY' $battery
    Wait-Event 'Command microphone ready' $ready
    Say-Fixture 'time'
    Wait-Event 'Executing command: TIME' $time
    'PASS: phone microphone recognized Bro followed by battery and time commands.'
} finally {
    # The phone-side AcousticVoiceTest owns the service lifecycle.
}
