# Scholar Tools Android 构建脚本（无需 Gradle，直接调用 Android SDK 命令行工具）
# 用法: 设置 ANDROID_SDK_ROOT / JAVA_HOME 后执行 powershell -ExecutionPolicy Bypass -File build.ps1
param(
    [string]$Sdk = $env:ANDROID_SDK_ROOT,
    [string]$Jdk = $env:JAVA_HOME,
    [string]$Out = ""
)

$ErrorActionPreference = "Stop"
$proj = $PSScriptRoot
if (-not $Sdk) { $Sdk = Join-Path $env:TEMP "scholar_android\sdk" }
if (-not $Jdk) { $Jdk = Join-Path $env:TEMP "scholar_android\jdk-17.0.21.1+2" }
if (-not $Out) { $Out = Join-Path (Split-Path $proj -Parent) "ScholarToolsMobile.apk" }

# aapt2 不支持中文路径，项目在非 ASCII 目录时自动复制到临时目录构建
if ($proj -match '[^\x00-\x7F]') {
    $stage = Join-Path $env:TEMP "scholar_build_stage"
    if ([string]::IsNullOrWhiteSpace($stage) -or $stage -eq [System.IO.Path]::GetPathRoot($stage)) { throw "临时目录异常" }
    if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $stage | Out-Null
    Copy-Item -LiteralPath "$proj\AndroidManifest.xml", "$proj\src", "$proj\assets", "$proj\res", "$proj\build.ps1" -Destination $stage -Recurse -Force
    if (Test-Path -LiteralPath "$proj\scholar.keystore") { Copy-Item -LiteralPath "$proj\scholar.keystore" -Destination "$stage\scholar.keystore" -Force }
    $tmpOut = Join-Path $stage "out.apk"
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $stage "build.ps1") -Sdk $Sdk -Jdk $Jdk -Out $tmpOut
    if ($LASTEXITCODE -ne 0) { throw "构建失败" }
    Copy-Item -LiteralPath $tmpOut -Destination $Out -Force
    Write-Host "已输出: $Out"
    exit 0
}

$env:JAVA_HOME = $Jdk
$env:PATH = "$Jdk\bin;$env:PATH"

$bt = Join-Path $Sdk "build-tools\35.0.0"
$aj = Join-Path $Sdk "platforms\android-34\android.jar"
$build = Join-Path $proj "build"
if (Test-Path -LiteralPath $build) { Remove-Item -LiteralPath $build -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$build\classes", "$build\dex", "$build\gen" | Out-Null

Write-Host "[1/6] 资源编译与打包 (aapt2)..."
& "$bt\aapt2.exe" compile --dir "$proj\res" -o "$build\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }
& "$bt\aapt2.exe" link -o "$build\base.apk" -I $aj `
    --manifest "$proj\AndroidManifest.xml" -A "$proj\assets" -R "$build\res.zip" `
    --java "$build\gen" `
    --min-sdk-version 26 --target-sdk-version 34 --version-code 1 --version-name 1.0
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

Write-Host "[2/6] 编译 Java..."
$srcs = @(Get-ChildItem "$proj\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$srcs += @(Get-ChildItem "$build\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
& javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $aj -d "$build\classes" @srcs
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

Write-Host "[3/6] 转换为 dex (d8)..."
& jar cf "$build\classes.jar" -C "$build\classes" .
if ($LASTEXITCODE -ne 0) { throw "jar 打包类文件失败" }
& "$bt\d8.bat" --release --min-api 26 --lib $aj --output "$build\dex" "$build\classes.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

Write-Host "[4/6] 合并 dex 到 APK..."
Copy-Item -LiteralPath "$build\base.apk" -Destination "$build\unaligned.apk" -Force
& jar uf "$build\unaligned.apk" -C "$build\dex" classes.dex
if ($LASTEXITCODE -ne 0) { throw "写入 classes.dex 失败" }

Write-Host "[5/6] 对齐 (zipalign)..."
& "$bt\zipalign.exe" -f 4 "$build\unaligned.apk" "$build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

Write-Host "[6/6] 签名 (apksigner)..."
$ks = Join-Path $proj "scholar.keystore"
if (-not (Test-Path -LiteralPath $ks)) {
    & keytool -genkeypair -keystore $ks -alias scholar -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass android -keypass android -dname "CN=Scholar Tools, O=Scholar, C=CN" -noprompt
    if ($LASTEXITCODE -ne 0) { throw "生成签名密钥失败" }
}
& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android --out "$Out" "$build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner 签名失败" }
& "$bt\apksigner.bat" verify --verbose "$Out"
if ($LASTEXITCODE -ne 0) { throw "签名校验失败" }

Write-Host "构建完成: $Out"
