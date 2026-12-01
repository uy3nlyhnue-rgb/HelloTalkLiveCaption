$env:JAVA_HOME = "E:\cài PM\jdk-17"
$env:ANDROID_HOME = "E:\cài PM\android-sdk"
$env:PATH = "E:\cài PM\jdk-17\bin;E:\cài PM\android-sdk\platform-tools;E:\cài PM\gradle-8.4\bin;$env:PATH"
$env:GRADLE_USER_HOME = "E:\cài PM\.gradle"

Set-Location "E:\Projects\HelloTalkLiveCaption"

Write-Host "[*] Dang bien dich lai ban cap nhat..."
& "E:\cài PM\gradle-8.4\bin\gradle.bat" assembleDebug --no-daemon

$apk = "E:\Projects\HelloTalkLiveCaption\app\build\outputs\apk\debug\app-debug.apk"
if ($LASTEXITCODE -eq 0 -and (Test-Path $apk)) {
    Write-Host "[✓] Build thanh cong!"
    & "E:\cài PM\platform-tools\adb.exe" push $apk /sdcard/Download/HelloTalkLiveCaption.apk
    Write-Host "[✓] Da cap nhat APK moi vao /sdcard/Download/HelloTalkLiveCaption.apk"
} else {
    Write-Host "[!] Build that bai!"
    exit 1
}
