$env:JAVA_HOME = "E:\cài PM\jdk-17"
$env:ANDROID_HOME = "E:\cài PM\android-sdk"
$env:PATH = "E:\cài PM\jdk-17\bin;E:\cài PM\android-sdk\platform-tools;E:\cài PM\gradle-8.4\bin;$env:PATH"
$env:GRADLE_USER_HOME = "E:\cài PM\.gradle"

Set-Location "E:\Projects\HelloTalkLiveCaption"

Write-Host "[*] Dang bat dau bien dich Android APK voi Gradle 8.4 va JDK 17..."
& "E:\cài PM\gradle-8.4\bin\gradle.bat" assembleDebug --no-daemon

$apk = "E:\Projects\HelloTalkLiveCaption\app\build\outputs\apk\debug\app-debug.apk"
if (Test-Path $apk) {
    Write-Host "[✓] Bien dich APK thanh cong!"
    Write-Host "[*] Dang cai dat APK len Redmi 5 Plus qua ADB..."
    & "E:\cài PM\platform-tools\adb.exe" install -r -g $apk
    
    Write-Host "[*] Dang tu dong cap quyen SYSTEM_ALERT_WINDOW va RECORD_AUDIO..."
    & "E:\cài PM\platform-tools\adb.exe" shell "pm grant com.hellotalk.livecaption android.permission.RECORD_AUDIO"
    & "E:\cài PM\platform-tools\adb.exe" shell "appops set com.hellotalk.livecaption SYSTEM_ALERT_WINDOW allow"
    
    Write-Host "[*] Dang khoi chay ung dung tren dien thoai..."
    & "E:\cài PM\platform-tools\adb.exe" shell "am start -n com.hellotalk.livecaption/.ui.MainActivity"
    Write-Host "[✓] Da khoi chay ung dung HT Live Caption tren Redmi 5 Plus!"
} else {
    Write-Host "[!] Khong tim thay file APK tai: $apk"
}
