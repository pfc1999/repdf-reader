param(
    [string]$InputDir = "",
    [string]$OutputDir = ""
)

# Windows built-in OCR (zh-Hans-CN). Used only by the offline validation
# pipeline to approximate on-device OCR geometry on the sample PDFs.
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if (-not $InputDir) { $InputDir = Join-Path $root "build\validation\pages" }
if (-not $OutputDir) { $OutputDir = Join-Path $root "build\validation\ocr" }
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null

Add-Type -AssemblyName System.Runtime.WindowsRuntime
$null = [Windows.Storage.StorageFile, Windows.Storage, ContentType = WindowsRuntime]
$null = [Windows.Storage.FileAccessMode, Windows.Storage, ContentType = WindowsRuntime]
$null = [Windows.Graphics.Imaging.BitmapDecoder, Windows.Graphics.Imaging, ContentType = WindowsRuntime]
$null = [Windows.Graphics.Imaging.SoftwareBitmap, Windows.Graphics.Imaging, ContentType = WindowsRuntime]
$null = [Windows.Media.Ocr.OcrEngine, Windows.Foundation, ContentType = WindowsRuntime]
$null = [Windows.Globalization.Language, Windows.Globalization, ContentType = WindowsRuntime]

$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq "AsTask" -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq "IAsyncOperation``1"
})[0]

function Await-WinRt($operation, [type]$resultType) {
    $asTask = $asTaskGeneric.MakeGenericMethod($resultType)
    $task = $asTask.Invoke($null, @($operation))
    $task.Wait(-1) | Out-Null
    return $task.Result
}

$language = New-Object Windows.Globalization.Language("zh-Hans-CN")
$engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage($language)
if ($null -eq $engine) {
    throw "Windows OCR engine for zh-Hans-CN is not available"
}

$files = Get-ChildItem -Path $InputDir -Filter "*.png" | Sort-Object Name
foreach ($file in $files) {
    $storageFile = Await-WinRt ([Windows.Storage.StorageFile]::GetFileFromPathAsync($file.FullName)) ([Windows.Storage.StorageFile])
    $stream = Await-WinRt ($storageFile.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
    $decoder = Await-WinRt ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
    $bitmap = Await-WinRt ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
    $ocr = Await-WinRt ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])

    $lines = @()
    foreach ($line in $ocr.Lines) {
        $words = @()
        foreach ($word in $line.Words) {
            $rect = $word.BoundingRect
            $words += @{
                text = $word.Text
                x = [double]$rect.X
                y = [double]$rect.Y
                w = [double]$rect.Width
                h = [double]$rect.Height
            }
        }
        $lines += @{ text = $line.Text; words = $words }
    }
    $result = @{
        image = $file.Name
        width = $decoder.PixelWidth
        height = $decoder.PixelHeight
        lines = $lines
    }
    $outFile = Join-Path $OutputDir ($file.BaseName + ".json")
    $result | ConvertTo-Json -Depth 8 | Set-Content -Path $outFile -Encoding UTF8
    Write-Host ("{0}: {1} lines" -f $file.BaseName, $lines.Count)
    $stream.Dispose()
}
