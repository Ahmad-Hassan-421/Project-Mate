# Run against a disposable emulator on which Mate is freshly installed.
# Verifies that a typed command works in airplane mode and that the exchange survives a process restart.
# NOTE: drives the Pulse UI by on-screen text, so it must be re-checked on-device after UI label changes.
param([Parameter(Mandatory)][string]$Adb, [Parameter(Mandatory)][string]$Serial)
$ErrorActionPreference = 'Stop'
if ($Serial -notmatch '^emulator-\d+$') { throw 'Supply a disposable emulator serial.' }

function Invoke-Device([string[]]$Arguments) {
    $result = & $Adb -s $Serial @Arguments
    if ($LASTEXITCODE) { throw "ADB command failed: $Arguments" }
    $result
}

# Matches a node by visible text, content description or Compose placeholder text.
function Find-Text([string]$Pattern) {
    for ($attempt = 0; $attempt -lt 8; $attempt++) {
        $dump = Invoke-Device @('shell', 'uiautomator', 'dump', '/data/local/tmp/mate-ui.xml')
        if (($dump -join ' ') -notmatch 'dumped to:') {
            Start-Sleep -Milliseconds 400
            continue
        }
        [xml]$tree = (Invoke-Device @('shell', 'cat', '/data/local/tmp/mate-ui.xml')) -join "`n"
        $match = $tree.SelectNodes('//node') |
            Where-Object { $_.text -match $Pattern -or $_.'content-desc' -match $Pattern } |
            Select-Object -First 1
        if ($match) { return $match }
        Start-Sleep -Milliseconds 400
    }
    throw "Missing screen text matching $Pattern"
}

function Tap-Text([string]$Pattern) {
    $node = Find-Text $Pattern
    $bounds = [regex]::Matches($node.bounds, '\d+')
    $x = [int](([int]$bounds[0].Value + [int]$bounds[2].Value) / 2)
    $y = [int](([int]$bounds[1].Value + [int]$bounds[3].Value) / 2)
    Invoke-Device @('shell', 'input', 'tap', "$x", "$y") | Out-Null
}

$package = 'dev.mate.assistant'
$original = (Invoke-Device @('shell', 'settings', 'get', 'global', 'airplane_mode_on')).Trim()
try {
    Invoke-Device @('shell', 'cmd', 'connectivity', 'airplane-mode', 'enable') | Out-Null
    Invoke-Device @('shell', 'am', 'start', '-W', '-n', "$package/.MainActivity") | Out-Null

    # First launch shows the welcome card; later launches go straight to Pulse.
    try { Tap-Text '^Start chatting$' } catch { }

    Tap-Text '^Ask Mate anything'
    Invoke-Device @('shell', 'input', 'text', 'What%stime%sis%sit') | Out-Null
    Tap-Text '^Send$'
    Find-Text '^It.s \d' | Out-Null

    # Restart the process and confirm the exchange and its completed task were persisted.
    Invoke-Device @('shell', 'am', 'force-stop', $package) | Out-Null
    Invoke-Device @('shell', 'am', 'start', '-W', '-n', "$package/.MainActivity") | Out-Null
    Tap-Text 'Pulse actions'
    Tap-Text '^History$'
    # History opens on the Saved chats tab.
    Tap-Text '^What time is it$'
    Find-Text '^It.s \d' | Out-Null
    Write-Output 'PASS: typed offline command and persisted conversation after process restart.'
} finally {
    if ($original -ne '1') { Invoke-Device @('shell', 'cmd', 'connectivity', 'airplane-mode', 'disable') | Out-Null }
}
