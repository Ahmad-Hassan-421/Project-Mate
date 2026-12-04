# Run against a disposable emulator on which Mate is freshly installed.
param([Parameter(Mandatory)][string]$Adb, [Parameter(Mandatory)][string]$Serial)
$ErrorActionPreference = 'Stop'
if ($Serial -notmatch '^emulator-\d+$') { throw 'Supply a disposable emulator serial.' }
function Invoke-Device([string[]]$Arguments) {
    $result = & $Adb -s $Serial @Arguments
    if ($LASTEXITCODE) { throw "ADB command failed: $Arguments" }
    $result
}
function Find-Text([string]$Pattern) {
    for ($attempt = 0; $attempt -lt 8; $attempt++) {
        $dump = Invoke-Device @('shell','uiautomator','dump','/data/local/tmp/mate-ui.xml')
        if (($dump -join ' ') -notmatch 'dumped to:') {
            Start-Sleep -Milliseconds 400
            continue
        }
        [xml]$tree = (Invoke-Device @('shell','cat','/data/local/tmp/mate-ui.xml')) -join "`n"
        $match = $tree.SelectNodes('//node') | Where-Object { $_.text -match $Pattern } | Select-Object -First 1
        if ($match) { return $match }
        Start-Sleep -Milliseconds 400
    }
    throw "Missing screen text matching $Pattern"
}
function Tap-Text([string]$Pattern) {
    $node = Find-Text $Pattern
    $bounds = [regex]::Matches($node.bounds,'\d+')
    $x = [int](([int]$bounds[0].Value + [int]$bounds[2].Value) / 2)
    $y = [int](([int]$bounds[1].Value + [int]$bounds[3].Value) / 2)
    Invoke-Device @('shell','input','tap',"$x","$y") | Out-Null
}
$package = 'dev.mate.assistant'
$original = (Invoke-Device @('shell','settings','get','global','airplane_mode_on')).Trim()
try {
    Invoke-Device @('shell','cmd','connectivity','airplane-mode','enable') | Out-Null
    Invoke-Device @('shell','am','start','-W','-n',"$package/.MainActivity") | Out-Null
    Tap-Text '^Start chatting$'
    Tap-Text '^Ask Mate$'
    Invoke-Device @('shell','input','text','What%stime%sis%sit') | Out-Null
    Tap-Text '^Send$'
    Find-Text '^It.s \d' | Out-Null
    Invoke-Device @('shell','am','force-stop',$package) | Out-Null
    Invoke-Device @('shell','am','start','-W','-n',"$package/.MainActivity") | Out-Null
    Tap-Text 'Chats
    Tap-Text '^What time is it$'
    Find-Text '^It.s \d' | Out-Null
    Tap-Text 'Chats
    Find-Text '^Completed · Offline' | Out-Null
    Write-Output 'PASS: typed offline command, persisted conversation and completed task after process restart.'
} finally {
    if ($original -ne '1') { Invoke-Device @('shell','cmd','connectivity','airplane-mode','disable') | Out-Null }
}
    Tap-Text '^What time is it$'
    Find-Text '^It.s \d' | Out-Null
    Tap-Text '^Activity$'
    Find-Text '^Completed · Offline' | Out-Null
    Write-Output 'PASS: typed offline command, persisted conversation and completed task after process restart.'
} finally {
    if ($original -ne '1') { Invoke-Device @('shell','cmd','connectivity','airplane-mode','disable') | Out-Null }
}
    Tap-Text '^Activities
    Find-Text '^Completed · Offline' | Out-Null
    Write-Output 'PASS: typed offline command, persisted conversation and completed task after process restart.'
} finally {
    if ($original -ne '1') { Invoke-Device @('shell','cmd','connectivity','airplane-mode','disable') | Out-Null }
}
    Tap-Text '^What time is it$'
    Find-Text '^It.s \d' | Out-Null
    Tap-Text '^Activity$'
    Find-Text '^Completed · Offline' | Out-Null
    Write-Output 'PASS: typed offline command, persisted conversation and completed task after process restart.'
} finally {
    if ($original -ne '1') { Invoke-Device @('shell','cmd','connectivity','airplane-mode','disable') | Out-Null }
}
    Find-Text '^Completed · Offline' | Out-Null
    Write-Output 'PASS: typed offline command, persisted conversation and completed task after process restart.'
} finally {
    if ($original -ne '1') { Invoke-Device @('shell','cmd','connectivity','airplane-mode','disable') | Out-Null }
}
    Tap-Text '^What time is it$'
    Find-Text '^It.s \d' | Out-Null
    Tap-Text '^Activity$'
    Find-Text '^Completed · Offline' | Out-Null
    Write-Output 'PASS: typed offline command, persisted conversation and completed task after process restart.'
} finally {
    if ($original -ne '1') { Invoke-Device @('shell','cmd','connectivity','airplane-mode','disable') | Out-Null }
}
