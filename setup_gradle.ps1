$url = "https://services.gradle.org/distributions/gradle-8.4-bin.zip"
$zip = "E:\cài PM\gradle-8.4.zip"
$dest = "E:\cài PM\gradle-8.4"

if (-not (Test-Path "$dest\bin\gradle.bat")) {
    Write-Host "[*] Dang tai Gradle 8.4 Portable..."
    curl.exe -L -o $zip $url
    Write-Host "[*] Dang giai nen Gradle 8.4..."
    tar.exe -xf $zip -C "E:\cài PM"
    Remove-Item -Force $zip -ErrorAction SilentlyContinue
}

if (Test-Path "$dest\bin\gradle.bat") {
    Write-Host "[✓] Gradle 8.4 da san sang tai $dest\bin\gradle.bat"
} else {
    Write-Host "[!] Khong tim thay gradle.bat"
}
