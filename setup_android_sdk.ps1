$sdkZip = "E:\cài PM\cmdline-tools.zip"
$sdkRoot = "E:\cài PM\android-sdk"
$cmdlineLatest = "$sdkRoot\cmdline-tools\latest"
$url = "https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip"

if (-not (Test-Path "$cmdlineLatest\bin\sdkmanager.bat")) {
    Write-Host "[*] Dang tai Android SDK Command-line Tools..."
    curl.exe -L -o $sdkZip $url
    
    Write-Host "[*] Dang tao thu muc $cmdlineLatest..."
    New-Item -ItemType Directory -Force -Path "$sdkRoot\cmdline-tools" | Out-Null
    
    $tempExtract = "E:\cài PM\cmdline-temp"
    New-Item -ItemType Directory -Force -Path $tempExtract | Out-Null
    tar.exe -xf $sdkZip -C $tempExtract
    
    if (Test-Path "$tempExtract\cmdline-tools") {
        Move-Item -Path "$tempExtract\cmdline-tools" -Destination $cmdlineLatest -Force
    }
    Remove-Item -Recurse -Force $tempExtract -ErrorAction SilentlyContinue
    Remove-Item -Force $sdkZip -ErrorAction SilentlyContinue
}

$env:JAVA_HOME = "E:\cài PM\jdk-17"
$env:PATH = "E:\cài PM\jdk-17\bin;$env:PATH"

if (Test-Path "$cmdlineLatest\bin\sdkmanager.bat") {
    Write-Host "[✓] Command-line Tools da san sang!"
    Write-Host "[*] Dang cai dat platform-tools, platforms;android-34 va build-tools;34.0.0..."
    
    # Auto accept licenses
    $licensesDir = "$sdkRoot\licenses"
    New-Item -ItemType Directory -Force -Path $licensesDir | Out-Null
    Set-Content -Path "$licensesDir\android-sdk-license" -Value "24333f8a63b6825ea9c5514f83c2829b004d1fee"
    Set-Content -Path "$licensesDir\android-sdk-preview-license" -Value "84831b9409646a479e30bf4b68032e72629f914d"
    
    & "$cmdlineLatest\bin\sdkmanager.bat" --sdk_root="$sdkRoot" "platforms;android-34" "build-tools;34.0.0" "platform-tools"
} else {
    Write-Host "[!] Khong tim thay sdkmanager.bat"
}
