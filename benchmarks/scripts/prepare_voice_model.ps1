# Run with PowerShell from any directory. The APK bundles all files in voice-assets.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$folder = Join-Path $root 'captures/voice-assets'
$target = Join-Path $folder 'voice_en.onnx'
$expected = 'ce2c5db3fb2c438f1d58de35577c951bc27ea0d41ef74968de4a480a1a59e39b'
$url = 'https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/wespeaker_en_voxceleb_resnet34_LM.onnx'
New-Item -ItemType Directory -Force -Path $folder | Out-Null
if (Get-ChildItem -LiteralPath $folder -Force | Where-Object { $_.Name -ne 'voice_en.onnx' }) {
    throw 'Unexpected files in voice-assets. Inspect this folder before packaging.'
}
if (!(Test-Path -LiteralPath $target)) {
    $download = Join-Path $root ('captures/model-' + [guid]::NewGuid() + '.tmp')
    try {
        Invoke-WebRequest -Uri $url -OutFile $download -UseBasicParsing
        if ((Get-FileHash -LiteralPath $download -Algorithm SHA256).Hash -ne $expected) {
            throw 'Unexpected speaker model checksum.'
        }
        Move-Item -LiteralPath $download -Destination $target
    } finally {
        if (Test-Path -LiteralPath $download) { Remove-Item -LiteralPath $download }
    }
}
if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -ne $expected) {
    throw 'The existing voice model failed verification. Inspect it before rebuilding.'
}
Write-Output "Verified $target"
