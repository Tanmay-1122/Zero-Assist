param([Parameter(Mandatory)][string]$Corpus, [int]$Sensitivity = 50, [switch]$Scores)
$ErrorActionPreference = 'Stop'
$Corpus = (Resolve-Path $Corpus).Path
Push-Location "$PSScriptRoot\..\.."
try {
    $tmp = New-Item -ItemType Directory -Force -Path "$env:TEMP\opencode\zero-wake"
    $ort = "$tmp\onnxruntime-1.25.1.jar"
    $sha = '749793EBED63743FEC853D093DA7987A86EA5CD592D54FBA898CD3233100C381'
    if (!(Test-Path $ort) -or (Get-FileHash $ort).Hash -ne $sha) {
        curl.exe --retry 2 -fsSL "https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime/1.25.1/onnxruntime-1.25.1.jar" -o $ort
        if ($LASTEXITCODE) { throw 'Could not download ONNX Runtime' }
    }
    if ((Get-FileHash $ort).Hash -ne $sha) {
        throw 'Unexpected ONNX Runtime checksum'
    }
    $gradle = Get-ChildItem "$HOME\.gradle\wrapper\dists\gradle-8.10.2-bin\*\gradle-8.10.2\lib" -Directory -ErrorAction Ignore |
        Where-Object Name -EQ 'lib' | Select-Object -First 1
    if (!$gradle) { throw 'Run .\gradlew.bat --version once to install the project Gradle distribution.' }
    $cp = "$ort;$($gradle.FullName)\kotlin-stdlib-1.9.24.jar"
    $sources = 'app\src\main\java\com\zeroclaw\android\service\wake'
    java -cp "$($gradle.FullName)\*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath $cp `
        -d "$tmp\replay.jar" tools\wake\WakeReplay.kt "$sources\WakeModels.kt" "$sources\WakeFeatures.kt" `
        "$sources\WakeMatcher.kt" "$sources\SpeechSegments.kt"
    if ($LASTEXITCODE) { throw 'Replay compilation failed' }
    $options = if ($Scores) { '--scores' } else { '' }
    java -cp "$tmp\replay.jar;$cp" com.zeroclaw.android.service.wake.WakeReplayKt $Corpus $Sensitivity $options
    if ($LASTEXITCODE) { throw 'Replay failed' }
} finally {
    Pop-Location
}
