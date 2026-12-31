# 手工打包安卓统一端 APK（不依赖 Android Studio / Gradle）
# 用法：pwsh -NoProfile -ExecutionPolicy Bypass -File build.ps1

$ErrorActionPreference = "Stop"

$JDK      = "C:\AndroidBuild\jdk\jdk-17.0.2"
$BT       = "C:\AndroidBuild\sdk\build-tools\android-14"
$PLATFORM = "C:\AndroidBuild\sdk\platforms\android-34-ext12\android.jar"
$PROJ     = Split-Path -Parent $MyInvocation.MyCommand.Path
$WORK     = "C:\AndroidBuild\work-unified"
$OUT      = "C:\AndroidBuild\out-unified"
$KEYSTORE = "C:\AndroidBuild\lanweb.keystore"
$VER_NAME = "2.1.0"
$VER_CODE = "38"

$env:JAVA_HOME = $JDK
$env:PATH = "$JDK\bin;$BT;$env:PATH"

Write-Host "[1/7] 同步源码到英文路径 $WORK"
if (Test-Path $WORK) { Remove-Item $WORK -Recurse -Force }
New-Item -ItemType Directory -Force -Path $WORK | Out-Null
Copy-Item "$PROJ\AndroidManifest.xml" $WORK -Force
Copy-Item "$PROJ\res" $WORK -Recurse -Force
Copy-Item "$PROJ\src" $WORK -Recurse -Force
Copy-Item "$PROJ\libs" $WORK -Recurse -Force

if (Test-Path $OUT) { Remove-Item $OUT -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$OUT\res", "$OUT\gen", "$OUT\classes", "$OUT\dex" | Out-Null

Write-Host "[2/7] aapt2 compile"
& "$BT\aapt2.exe" compile --dir "$WORK\res" -o "$OUT\res"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }

Write-Host "[3/7] aapt2 link"
$flat = Get-ChildItem "$OUT\res" -Recurse -Filter *.flat | ForEach-Object { $_.FullName }
& "$BT\aapt2.exe" link -o "$OUT\base.apk" -I $PLATFORM --manifest "$WORK\AndroidManifest.xml" `
    --java "$OUT\gen" --min-sdk-version 24 --target-sdk-version 34 `
    --version-code $VER_CODE --version-name $VER_NAME $flat
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

Write-Host "[4/7] javac"
$srcs = @()
$srcs += (Get-ChildItem "$WORK\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$srcs += (Get-ChildItem "$OUT\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
& "$JDK\bin\javac.exe" -encoding UTF-8 --release 8 -nowarn `
    -classpath "$PLATFORM;$WORK\libs\zxing-core-3.5.3.jar" `
    -d "$OUT\classes" $srcs
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

Write-Host "[5/7] d8 生成 dex"
# 合并两端后 class 数量较多，先把全部 class 打成 jar 再交给 d8，避免 Windows 命令行过长
& "$JDK\bin\jar.exe" cf "$OUT\classes.jar" -C "$OUT\classes" .
if ($LASTEXITCODE -ne 0) { throw "classes.jar 打包失败" }
& "$BT\d8.bat" --lib $PLATFORM --release --min-api 24 --output "$OUT\dex" "$OUT\classes.jar" "$WORK\libs\zxing-core-3.5.3.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

Write-Host "[6/7] 打包 dex 并 zipalign"
& "$JDK\bin\jar.exe" uf "$OUT\base.apk" -C "$OUT\dex" classes.dex
if ($LASTEXITCODE -ne 0) { throw "jar 打包失败" }
& "$BT\zipalign.exe" -f 4 "$OUT\base.apk" "$OUT\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

Write-Host "[7/7] 签名"
if (-not (Test-Path $KEYSTORE)) {
    & "$JDK\bin\keytool.exe" -genkeypair -keystore $KEYSTORE -alias lanweb -keyalg RSA -keysize 2048 `
        -validity 10000 -storepass lanweb123 -keypass lanweb123 `
        -dname "CN=LanWebDeploy Server, OU=Dev, O=Local, L=Ningbo, ST=Zhejiang, C=CN"
    if ($LASTEXITCODE -ne 0) { throw "生成签名失败" }
}
& "$BT\apksigner.bat" sign --ks $KEYSTORE --ks-pass pass:lanweb123 --key-pass pass:lanweb123 `
    --ks-key-alias lanweb --out "$OUT\final.apk" "$OUT\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "签名失败" }

& "$BT\apksigner.bat" verify --print-certs "$OUT\final.apk" | Select-Object -First 4

$target = Join-Path $PROJ ("局域网文件服务 安卓统一端 v" + $VER_NAME + ".apk")
Copy-Item "$OUT\final.apk" $target -Force
Write-Host ("完成：" + $target + "  " + [math]::Round((Get-Item $target).Length / 1KB) + " KB")
