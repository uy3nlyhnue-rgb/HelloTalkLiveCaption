$jdkZip = "E:\cài PM\jdk17.zip"
$jdkDest = "E:\cài PM\jdk-17"
$url = "https://aka.ms/download-jdk/microsoft-jdk-17.0.10-windows-x64.zip"

if (-not (Test-Path "$jdkDest\bin\javac.exe")) {
    Write-Host "[*] Dang tai OpenJDK 17 Portable..."
    curl.exe -L -o $jdkZip $url
    Write-Host "[*] Dang giai nen OpenJDK 17 vao E:\cai PM..."
    tar.exe -xf $jdkZip -C "E:\cài PM"
    Remove-Item -Force $jdkZip -ErrorAction SilentlyContinue
    
    $extracted = Get-ChildItem "E:\cài PM" -Directory -Filter "jdk-17*" | Where-Object { $_.FullName -ne $jdkDest } | Select-Object -First 1
    if ($extracted) {
        Rename-Item -Path $extracted.FullName -NewName "jdk-17"
    }
}

if (Test-Path "$jdkDest\bin\javac.exe") {
    Write-Host "[✓] JDK 17 da san sang:"
    & "$jdkDest\bin\javac.exe" -version
} else {
    Write-Host "[!] Khong tim thay javac.exe trong $jdkDest"
}
