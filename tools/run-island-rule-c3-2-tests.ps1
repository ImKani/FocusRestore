# SPDX-License-Identifier: GPL-3.0-only
# ImKani / FocusRestore / https://github.com/ImKani/FocusRestore
# C3-2 专项纯 JVM 测试；原 255 项仍由 D2 脚本单独运行。
$ErrorActionPreference = 'Stop'
chcp 65001 > $null
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding = [Console]::OutputEncoding
$repository = Split-Path $PSScriptRoot -Parent
$workspace = Split-Path $repository -Parent
$env:JAVA_HOME = Join-Path $workspace 'EnvTools\jdk-21.0.13+9'
$env:GRADLE_USER_HOME = Join-Path $workspace '.gradle-local'
$env:TEMP = Join-Path $env:GRADLE_USER_HOME 'tmp'
$env:TMP = $env:TEMP
$destination = Join-Path $env:GRADLE_USER_HOME 'c3-2-jvm-20261118'
New-Item -ItemType Directory -Force -Path $destination,$env:TEMP | Out-Null
$junit = Join-Path $env:GRADLE_USER_HOME 'caches\modules-2\files-2.1\junit\junit\4.13.2\8ac9e16d933b6fb43bc7f576336b8f4d7eb5ba12\junit-4.13.2.jar'
$hamcrest = Join-Path $env:GRADLE_USER_HOME 'caches\modules-2\files-2.1\org.hamcrest\hamcrest-core\1.3\42a25dc3219429f0e5d060061f71acb49bf010a0\hamcrest-core-1.3.jar'
$sources = @('IslandRule.java','MatchClause.java','ExtractSpec.java','DisplaySpec.java','IslandRulePaths.java','IslandExportJson.java','InputLimits.java','IslandRuleBudget.java','IslandRuleExtractor.java','IslandRulePostProcessor.java') | ForEach-Object {
    Join-Path $repository "app\src\main\java\io\github\imkani\focusrestore\$_"
}
$tests = Join-Path $repository 'app\src\test\java\io\github\imkani\focusrestore\IslandRulePostProcessorTest.java'
& "$env:JAVA_HOME\bin\javac.exe" '-J-Duser.language=en' '-J-Dfile.encoding=UTF-8' --release 8 -encoding UTF-8 -cp "$junit;$hamcrest" -d $destination @sources $tests
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Push-Location $repository
try {
    & "$env:JAVA_HOME\bin\java.exe" '-Dfile.encoding=UTF-8' "-Djava.io.tmpdir=$env:TEMP" -cp "$destination;$junit;$hamcrest" org.junit.runner.JUnitCore io.github.imkani.focusrestore.IslandRulePostProcessorTest
    $resultCode = $LASTEXITCODE
} finally { Pop-Location }
exit $resultCode
