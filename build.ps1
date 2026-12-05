# Compile l'APK release de Vinylia TV avec le JDK et le SDK installes dans le
# dossier utilisateur (aucune installation systeme).
#   .\build.ps1          -> app\build\outputs\apk\release\app-release.apk
param([string]$Task = "assembleRelease")

$env:JAVA_HOME    = "C:\Users\p.arthur\jdk17-dl\jdk-17.0.21.1+2"
$env:ANDROID_HOME = "C:\Users\p.arthur\android-sdk"

# Sur ce PC, le client Gradle n'arrive pas a joindre son daemon en loopback.
# On lance donc Gradle DIRECTEMENT avec les options JVM exactes qu'il exige
# (celles de org.gradle.jvmargs + les --add-opens de Gradle 8.9) : comme la JVM
# courante correspond, Gradle tourne dans ce processus et ne forke rien.
$java = Join-Path $env:JAVA_HOME "bin\java.exe"
$jvm = @(
  "--add-opens=java.base/java.util=ALL-UNNAMED",
  "--add-opens=java.base/java.lang=ALL-UNNAMED",
  "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED",
  "--add-opens=java.prefs/java.util.prefs=ALL-UNNAMED",
  "--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
  "--add-exports=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED",
  "--add-opens=java.base/java.nio.charset=ALL-UNNAMED",
  "--add-opens=java.base/java.net=ALL-UNNAMED",
  "--add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED",
  "-Xmx2g", "-Dfile.encoding=UTF-8", "-Djava.net.preferIPv4Stack=true",
  "-Duser.country=FR", "-Duser.language=fr", "-Duser.variant="
)

Set-Location $PSScriptRoot
& $java @jvm -classpath "gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain $Task --no-daemon --console=plain
if ($LASTEXITCODE -eq 0) { Get-ChildItem app\build\outputs\apk\release\*.apk }
