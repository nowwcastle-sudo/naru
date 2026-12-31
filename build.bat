@echo off
setlocal EnableExtensions

cd /d "%~dp0"

set "MODE=%~1"
if "%MODE%"=="" set "MODE=all"
if /i not "%MODE%"=="core" if /i not "%MODE%"=="full" if /i not "%MODE%"=="all" (
    echo Usage: build.bat [core^|full^|all]
    exit /b 1
)

call :find_jdk
if errorlevel 1 exit /b 1

call :find_sdk
if errorlevel 1 exit /b 1

echo [Naru] JDK: %JDK_HOME%
echo [Naru] Build-Tools: %BT%
echo [Naru] Platform: %PLAT%

call :run_tests
if errorlevel 1 exit /b 1

if /i "%MODE%"=="core" (
    call :build_variant core
    if errorlevel 1 exit /b 1
) else if /i "%MODE%"=="full" (
    call :build_variant full
    if errorlevel 1 exit /b 1
) else (
    call :build_variant core
    if errorlevel 1 exit /b 1
    call :build_variant full
    if errorlevel 1 exit /b 1
)

echo [Naru] Build completed successfully.
exit /b 0

:find_jdk
setlocal EnableDelayedExpansion
set "FOUND_BIN="
if defined JAVA_HOME (
    if exist "%JAVA_HOME%\bin\javac.exe" if exist "%JAVA_HOME%\bin\java.exe" if exist "%JAVA_HOME%\bin\keytool.exe" if exist "%JAVA_HOME%\bin\jar.exe" (
        set "FOUND_BIN=%JAVA_HOME%\bin"
    )
)
if not defined FOUND_BIN (
    for /f "delims=" %%I in ('where javac 2^>nul') do (
        if not defined FOUND_BIN (
            set "CAND=%%~dpI"
            if "!CAND:~-1!"=="\" set "CAND=!CAND:~0,-1!"
            if exist "!CAND!\java.exe" if exist "!CAND!\keytool.exe" if exist "!CAND!\jar.exe" (
                set "FOUND_BIN=!CAND!"
            )
        )
    )
)
if not defined FOUND_BIN (
    for %%B in ("C:\Program Files\Microsoft" "C:\Program Files\Eclipse Adoptium" "C:\Program Files\Java" "C:\Program Files\BellSoft" "C:\Program Files\Zulu") do (
        if not defined FOUND_BIN if exist "%%~B" (
            for /f "delims=" %%D in ('dir /b /ad /o-n "%%~B\jdk-*" 2^>nul') do (
                if not defined FOUND_BIN (
                    set "CAND=%%~B\%%D\bin"
                    if exist "!CAND!\javac.exe" if exist "!CAND!\java.exe" if exist "!CAND!\keytool.exe" if exist "!CAND!\jar.exe" (
                        set "FOUND_BIN=!CAND!"
                    )
                )
            )
        )
    )
)
if not defined FOUND_BIN (
    echo [Naru][ERROR] JDK not found. Set JAVA_HOME to a JDK 17/21 installation.
    endlocal
    exit /b 1
)
for %%P in ("!FOUND_BIN!\..") do set "FOUND_HOME=%%~fP"
endlocal & set "JDK_BIN=%FOUND_BIN%" & set "JDK_HOME=%FOUND_HOME%"
set "JAVA_HOME=%JDK_HOME%"
set "PATH=%JDK_BIN%;%PATH%"
set "JAVAC_EXE=%JDK_BIN%\javac.exe"
set "JAVA_EXE=%JDK_BIN%\java.exe"
set "KEYTOOL_EXE=%JDK_BIN%\keytool.exe"
set "JAR_EXE=%JDK_BIN%\jar.exe"
exit /b 0

:find_sdk
setlocal EnableDelayedExpansion
set "SDK_ROOT="
if defined ANDROID_HOME if exist "%ANDROID_HOME%\platforms" set "SDK_ROOT=%ANDROID_HOME%"
if not defined SDK_ROOT if defined ANDROID_SDK_ROOT if exist "%ANDROID_SDK_ROOT%\platforms" set "SDK_ROOT=%ANDROID_SDK_ROOT%"
if not defined SDK_ROOT if defined LOCALAPPDATA if exist "%LOCALAPPDATA%\Android\Sdk\platforms" set "SDK_ROOT=%LOCALAPPDATA%\Android\Sdk"
if not defined SDK_ROOT (
    echo [Naru][ERROR] Android SDK not found. Set ANDROID_HOME or install under %%LOCALAPPDATA%%\Android\Sdk.
    endlocal
    exit /b 1
)
set "FOUND_BT="
for /f "delims=" %%D in ('dir /b /ad /o-n "!SDK_ROOT!\build-tools\36*" 2^>nul') do (
    if not defined FOUND_BT (
        set "C=!SDK_ROOT!\build-tools\%%D"
        if exist "!C!\aapt2.exe" if exist "!C!\d8.bat" if exist "!C!\zipalign.exe" if exist "!C!\apksigner.bat" if exist "!C!\core-lambda-stubs.jar" (
            set "FOUND_BT=!C!"
        )
    )
)
if not defined FOUND_BT (
    for /f "delims=" %%D in ('dir /b /ad /o-n "!SDK_ROOT!\build-tools\*" 2^>nul') do (
        if not defined FOUND_BT (
            set "C=!SDK_ROOT!\build-tools\%%D"
            if exist "!C!\aapt2.exe" if exist "!C!\d8.bat" if exist "!C!\zipalign.exe" if exist "!C!\apksigner.bat" if exist "!C!\core-lambda-stubs.jar" (
                set "FOUND_BT=!C!"
            )
        )
    )
)
set "FOUND_PLAT="
for /f "delims=" %%D in ('dir /b /ad /o-n "!SDK_ROOT!\platforms\android-36*" 2^>nul') do (
    if not defined FOUND_PLAT (
        if exist "!SDK_ROOT!\platforms\%%D\android.jar" set "FOUND_PLAT=!SDK_ROOT!\platforms\%%D\android.jar"
    )
)
if not defined FOUND_PLAT (
    for /f "delims=" %%D in ('dir /b /ad /o-n "!SDK_ROOT!\platforms\android-*" 2^>nul') do (
        if not defined FOUND_PLAT (
            if exist "!SDK_ROOT!\platforms\%%D\android.jar" set "FOUND_PLAT=!SDK_ROOT!\platforms\%%D\android.jar"
        )
    )
)
if not defined FOUND_BT (
    echo [Naru][ERROR] Valid Android build-tools not found under !SDK_ROOT!\build-tools.
    endlocal
    exit /b 1
)
if not defined FOUND_PLAT (
    echo [Naru][ERROR] Valid android.jar not found under !SDK_ROOT!\platforms.
    endlocal
    exit /b 1
)
endlocal & set "SDK_ROOT=%SDK_ROOT%" & set "BT=%FOUND_BT%" & set "PLAT=%FOUND_PLAT%"
exit /b 0

:run_tests
echo [Naru] Running pure-Java unit tests...
if exist "build\test" rmdir /s /q "build\test"
mkdir "build\test"
if errorlevel 1 exit /b 1

type nul > "build\test\sources.txt"
for %%F in (
    "src\io\github\nowwcastle\naru\MiniJson.java"
    "src\io\github\nowwcastle\naru\Crypto.java"
    "src\io\github\nowwcastle\naru\Masker.java"
    "src\io\github\nowwcastle\naru\EventRules.java"
    "src\io\github\nowwcastle\naru\DriveRules.java"
    "src\io\github\nowwcastle\naru\DriveException.java"
    "src\io\github\nowwcastle\naru\DriveClient.java"
    "src\io\github\nowwcastle\naru\OAuthPkce.java"
    "src\io\github\nowwcastle\naru\WebhookClient.java"
) do (
    if not exist "%%~F" (
        echo [Naru][ERROR] Missing pure-Java source: %%~F
        exit /b 1
    )
    call :append_source "%%~fF" "build\test\sources.txt"
)

set "TEST_COUNT=0"
for %%F in ("test\io\github\nowwcastle\naru\*Test.java") do (
    set /a TEST_COUNT+=1
    call :append_source "%%~fF" "build\test\sources.txt"
)
if "%TEST_COUNT%"=="0" (
    echo [Naru][ERROR] No unit test files found under test\io\github\nowwcastle\naru\
    exit /b 1
)

"%JAVAC_EXE%" -encoding UTF-8 -source 8 -target 8 -d "build\test" "@build\test\sources.txt"
if errorlevel 1 (
    echo [Naru][ERROR] Unit test compilation failed.
    exit /b 1
)

for %%F in ("test\io\github\nowwcastle\naru\*Test.java") do (
    "%JAVA_EXE%" -ea -cp "build\test" io.github.nowwcastle.naru.%%~nF
    if errorlevel 1 (
        echo [Naru][ERROR] Unit test failed: %%~nF
        exit /b 1
    )
)
echo [Naru] All pure-Java unit tests passed.
exit /b 0

:build_variant
set "V=%~1"
echo [Naru] Building variant: %V%

if /i "%V%"=="full" (
    set "IS_FULL=true"
) else (
    set "IS_FULL=false"
)

if not exist "manifest\AndroidManifest.%V%.xml" (
    echo [Naru][ERROR] Missing manifest\AndroidManifest.%V%.xml
    exit /b 1
)
if not exist "drive_kit\AGENTS.md" (
    echo [Naru][ERROR] Missing drive_kit\AGENTS.md
    exit /b 1
)
if not exist "drive_kit\tools\naru_read.py" (
    echo [Naru][ERROR] Missing drive_kit\tools\naru_read.py
    exit /b 1
)

if exist "build\%V%" rmdir /s /q "build\%V%"
mkdir "build\%V%\obj" "build\%V%\dex" "build\%V%\gen\io\github\nowwcastle\naru" "build\%V%\assets\tools"
if errorlevel 1 exit /b 1

copy /y "drive_kit\AGENTS.md" "build\%V%\assets\AGENTS.md" >nul
if errorlevel 1 exit /b 1
copy /y "drive_kit\tools\naru_read.py" "build\%V%\assets\tools\naru_read.py" >nul
if errorlevel 1 exit /b 1

set "NARU_TMP_IS_FULL=%IS_FULL%"
set "NARU_TMP_VARIANT=%V%"
set "NARU_TMP_BC_PATH=build\%V%\gen\io\github\nowwcastle\naru\BuildConfig.java"
set "NARU_TMP_MANIFEST=build\%V%\AndroidManifest.xml"
copy /y "manifest\AndroidManifest.%V%.xml" "%NARU_TMP_MANIFEST%" >nul
if errorlevel 1 (
    echo [Naru][ERROR] Failed to copy manifest for %V%.
    exit /b 1
)
powershell -NoProfile -Command "$q=[string][char]34; $bs=[string][char]92; $cr=[string][char]13; $lf=[string][char]10; $utf8=New-Object System.Text.UTF8Encoding($false); $id=[Environment]::GetEnvironmentVariable('NARU_OAUTH_CLIENT_ID'); if($null -eq $id){$id=''}; $id=$id.Trim(); $esc=$id.Replace($bs,$bs+$bs).Replace($q,$bs+$q).Replace($cr,'').Replace($lf,''); $l4=('    static final boolean IS_FULL = '+$env:NARU_TMP_IS_FULL+';'); $l5=('    static final String VARIANT = '+$q+$env:NARU_TMP_VARIANT+$q+';'); $l6=('    static final String DEFAULT_OAUTH_CLIENT_ID = '+$q+$esc+$q+';'); $lines=@('package io.github.nowwcastle.naru;','','final class BuildConfig {',$l4,$l5,$l6,'}'); [IO.File]::WriteAllLines($env:NARU_TMP_BC_PATH,$lines,$utf8); $suf='.apps.googleusercontent.com'; if($id.ToLowerInvariant().EndsWith($suf) -and $id.Length -gt $suf.Length){ $pref=$id.Substring(0,$id.Length-$suf.Length).Trim().ToLowerInvariant(); if($pref -match '^[a-z0-9.+-]+$'){ $scheme='com.googleusercontent.apps.'+$pref; $xml=[IO.File]::ReadAllText($env:NARU_TMP_MANIFEST,$utf8); if($xml -notmatch [regex]::Escape($scheme)){ $nl=[Environment]::NewLine; $marker='        </activity>'; $flt='            <intent-filter>'+$nl+'                <action android:name='+$q+'android.intent.action.VIEW'+$q+'/>'+$nl+'                <category android:name='+$q+'android.intent.category.DEFAULT'+$q+'/>'+$nl+'                <category android:name='+$q+'android.intent.category.BROWSABLE'+$q+'/>'+$nl+'                <data android:scheme='+$q+$scheme+$q+' android:path='+$q+'/oauth2redirect'+$q+'/>'+$nl+'            </intent-filter>'+$nl+$marker; $idx=$xml.IndexOf($marker); if($idx -ge 0){ $xml=$xml.Substring(0,$idx)+$flt+$xml.Substring($idx+$marker.Length); [IO.File]::WriteAllText($env:NARU_TMP_MANIFEST,$xml,$utf8) } } } }"
if errorlevel 1 (
    echo [Naru][ERROR] Failed to generate BuildConfig.java / manifest for %V%.
    exit /b 1
)

"%BT%\aapt2.exe" compile --dir res -o "build\%V%\res.zip"
if errorlevel 1 exit /b 1

"%BT%\aapt2.exe" link -o "build\%V%\base.apk" -I "%PLAT%" --manifest "%NARU_TMP_MANIFEST%" --java "build\%V%\gen" --auto-add-overlay "build\%V%\res.zip"
if errorlevel 1 exit /b 1

"%JAR_EXE%" uf "build\%V%\base.apk" -C "build\%V%" assets
if errorlevel 1 exit /b 1

type nul > "build\%V%\sources.txt"
for %%F in ("src\io\github\nowwcastle\naru\*.java") do (
    call :append_source "%%~fF" "build\%V%\sources.txt"
)
for /r "build\%V%\gen" %%F in (*.java) do (
    call :append_source "%%~fF" "build\%V%\sources.txt"
)

"%JAVAC_EXE%" -encoding UTF-8 -source 8 -target 8 -bootclasspath "%PLAT%;%BT%\core-lambda-stubs.jar" -d "build\%V%\obj" "@build\%V%\sources.txt"
if errorlevel 1 (
    echo [Naru][ERROR] Java compilation failed for %V%.
    exit /b 1
)

"%JAR_EXE%" cf "build\%V%\classes.jar" -C "build\%V%\obj" .
if errorlevel 1 exit /b 1

call "%BT%\d8.bat" --lib "%PLAT%" --min-api 29 --output "build\%V%\dex" "build\%V%\classes.jar"
if errorlevel 1 exit /b 1

pushd "build\%V%\dex"
for %%F in (classes*.dex) do (
    "%JAR_EXE%" uf "..\base.apk" "%%~nxF"
    if errorlevel 1 (
        popd
        exit /b 1
    )
)
popd

"%BT%\zipalign.exe" -f 4 "build\%V%\base.apk" "build\%V%\aligned.apk"
if errorlevel 1 exit /b 1

set "KS_FILE=build\dev.keystore"
set "KS_ALIAS=narudev"
set "KS_PASS_ARG=env:NARU_DEV_KS_PASS"
set "KEY_PASS_ARG=env:NARU_DEV_KS_PASS"

if not defined NARU_KEYSTORE goto :use_dev_ks
if not exist "%NARU_KEYSTORE%" (
    echo [Naru][ERROR] NARU_KEYSTORE does not exist: %NARU_KEYSTORE%
    exit /b 1
)
if not defined NARU_KS_PASS (
    echo [Naru][ERROR] NARU_KS_PASS must be set when NARU_KEYSTORE is specified.
    exit /b 1
)
set "KS_FILE=%NARU_KEYSTORE%"
set "KS_PASS_ARG=env:NARU_KS_PASS"
if defined NARU_KEY_ALIAS set "KS_ALIAS=%NARU_KEY_ALIAS%"
if defined NARU_KEY_PASS (
    set "KEY_PASS_ARG=env:NARU_KEY_PASS"
) else (
    set "KEY_PASS_ARG=env:NARU_KS_PASS"
)
goto :do_sign

:use_dev_ks
set "NARU_DEV_KS_PASS=android"
if not exist "build\dev.keystore" (
    echo [Naru] Generating build\dev.keystore...
    "%KEYTOOL_EXE%" -genkeypair -noprompt -keystore "build\dev.keystore" -storepass android -alias narudev -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Naru Dev, O=Naru, C=US"
    if errorlevel 1 (
        set "NARU_DEV_KS_PASS="
        exit /b 1
    )
)

:do_sign
set "OUT_APK=build\naru-%V%.apk"
call "%BT%\apksigner.bat" sign --ks "%KS_FILE%" --ks-pass "%KS_PASS_ARG%" --ks-key-alias "%KS_ALIAS%" --key-pass "%KEY_PASS_ARG%" --out "%OUT_APK%" "build\%V%\aligned.apk"
set "SIGN_RC=%ERRORLEVEL%"
set "NARU_DEV_KS_PASS="
if not "%SIGN_RC%"=="0" exit /b %SIGN_RC%

call "%BT%\apksigner.bat" verify --print-certs "%OUT_APK%"
if errorlevel 1 exit /b 1

echo [Naru] Permissions for %OUT_APK%:
"%BT%\aapt2.exe" dump permissions "%OUT_APK%" > "build\%V%\permissions.txt"
if errorlevel 1 exit /b 1
type "build\%V%\permissions.txt"

findstr /c:"MANAGE_EXTERNAL_STORAGE" "build\%V%\permissions.txt" >nul
if not errorlevel 1 (
    echo [Naru][ERROR] Forbidden permission MANAGE_EXTERNAL_STORAGE found in %OUT_APK%!
    exit /b 1
)

if /i "%V%"=="core" (
    findstr /c:"RECEIVE_SMS" "build\%V%\permissions.txt" >nul
    if not errorlevel 1 (
        echo [Naru][ERROR] Forbidden permission RECEIVE_SMS found in core APK!
        exit /b 1
    )
) else (
    findstr /c:"RECEIVE_SMS" "build\%V%\permissions.txt" >nul
    if errorlevel 1 (
        echo [Naru][ERROR] Expected permission RECEIVE_SMS missing in full APK!
        exit /b 1
    )
)

echo [Naru] Built %OUT_APK% successfully.
exit /b 0

:append_source
set "SRC_PATH=%~1"
set "SRC_LIST=%~2"
set "SRC_PATH=%SRC_PATH:\=/%"
echo "%SRC_PATH%">>"%SRC_LIST%"
exit /b 0
