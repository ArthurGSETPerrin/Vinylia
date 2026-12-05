# Vinylia TV — appli Android TV native

Remplace le navigateur (Fully Kiosk / TV Bro) sur la TV : meme ecran que la page
web, mais en natif (30 a 50 Mo de RAM au lieu de ~200 pour un Chromium), avec
le disque qui tourne, l'onde, les facts, l'ecran d'attente.

L'appli ne fait **qu'afficher** : elle se connecte au flux `/events` du serveur
Vinylia (sur le portable) et montre ce qu'il envoie. Reconnaissance, collection,
pochettes, facts, Govee restent sur le serveur. Un nouvel album n'a jamais
besoin d'une mise a jour de l'appli.

## Compiler

Prerequis (une fois) : JDK 17, Android SDK (platform 34 + build-tools 34).

```powershell
cd tv-app
.\gradlew.bat assembleRelease
```

APK produit : `app\build\outputs\apk\release\app-release.apk` (signe en debug,
suffisant pour sa propre TV).

## Installer sur la TV

Debogage sans fil active sur la TV + appairage ADB (voir `..\TV-DEBLOAT.md`).

```powershell
adb install -r app\build\outputs\apk\release\app-release.apk
adb shell am start -n fr.vinylia.tv/.MainActivity --es server http://192.168.1.115:3000
```

Le `--es server` enregistre l'adresse du serveur une fois pour toutes. On peut
aussi la changer depuis la TV : touche **Menu** ou **appui long sur OK**.

## Launcher CleanYourTV

L'appli declare une "module card" (`res/xml/module_card.xml`) : avec le launcher
CleanYourTV elle apparait comme une tuile **Vinylia** en tete de grille, apres
accord une fois sur la TV. Sans ce launcher, c'est une appli normale dans
l'accueil Google TV.

## Fichiers

- `MainActivity.kt` : ecrans idle / now playing / statuts, tailles en % de
  l'ecran (memes ratios que le CSS).
- `SseClient.kt` : flux SSE avec reconnexion + chien de garde 45 s.
- `DiscView.kt`, `WaveView.kt` : disque et onde animes (calque GPU).
- `Images.kt` : pochette sous-echantillonnee + fond "floute" 24x24.
