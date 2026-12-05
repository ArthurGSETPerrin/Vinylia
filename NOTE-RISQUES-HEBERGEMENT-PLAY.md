# Vinylia sur TV TCL (Android TV 14) — risques, hébergement, publication

Note rédigée le 05/12/2026 à partir de sources lues (liste en fin). Les chiffres cloud sont ceux affichés sur les pages officielles ce jour.

## 1. Risques pour la TV

**Ce qui n'est PAS risqué**
- **`adb install` d'un APK signé** : c'est une installation d'appli utilisateur, comme depuis le Play Store. Aucune écriture dans le firmware, donc aucun risque de brick. Désinstallable d'un clic.
- **Debloat `pm uninstall --user 0`** : le paquet reste dans la partition système ; seul l'utilisateur 0 ne le voit plus. Retour arrière sans reset : `adb shell cmd package install-existing <paquet>`. Un reset usine remet tout en place. Variante plus douce : `pm disable-user --user 0`.
- **Garantie légale (France/UE)** : 2 ans, présomption d'antériorité du défaut de 24 mois (C. conso L217-3 à L217-20, dir. 2019/771 art. 10-11). Rien dans la directive ni le Code n'annule la garantie parce qu'on a installé une appli. Le vendeur ne s'exonère que s'il prouve que le défaut « ne pouvait résulter que d'un acte du consommateur » (considérant 45) ou d'une mise à jour non installée (art. 7 §4). Une dalle, une alimentation ou un rétroéclairage HS n'ont aucun lien causal avec un APK.

**Ce qui mérite attention**
- **Garantie commerciale TCL** : ses conditions excluent les défauts causés par « une modification, un réglage ou toute altération du logiciel » par des personnes non autorisées, et ne couvrent pas la réinstallation de vos applis. Elle précise toutefois qu'elle « ne saurait limiter ou exclure quelque Droit du consommateur ». En pratique : **reset usine avant tout passage SAV**, et la garantie légale s'exerce contre le **vendeur** (pas TCL).
- **Debloat trop agressif** : retirer un paquet dont dépend l'accueil (launcherx, TvSettings, Play Services) donne un écran noir ou une boucle « l'accueil ne répond plus ». Ce n'est pas un brick : reset usine depuis le menu ou le recovery. 27 paquets retirés sans symptôme = OK ; garder la liste pour les réinstaller.
- **Mises à jour firmware** : aucune doc officielle. Cas documenté : la TiVo Stream 4K a désinstallé Downloader et les launchers tiers lors d'un passage Android 10 → 12. Attendez-vous à devoir refaire le debloat et la configuration après une OTA.
- **Launcher tiers (CleanYourTV, Projectivy)** : Google TV garde son launcher comme HOME ; il faut `cmd package set-home-activity` + un service d'accessibilité qui intercepte la touche Home. Sur un TCL 98C7K testé en 2026, `set-home-activity` répondait « Success » mais Home rouvrait Google TV ; une mise à jour Google TV de 2026 a aussi cassé l'override de Projectivy. Règle : **ne jamais désactiver le launcher stock** avant que le remplaçant tienne la touche Home. Pour Vinylia, un simple raccourci ou un lancement automatique suffit ; le launcher tiers est un confort, pas un prérequis.
- **Débogage sans fil laissé actif** : accès protégé par appairage (code/QR) et par le réseau local ; risque réel faible sur un Wi-Fi domestique WPA2/3. Bonne pratique : le désactiver après l'install, le réactiver à chaque mise à jour (2 clics).

## 2. Héberger le serveur ailleurs que sur le portable

Le scan doit répondre en < 5 s : toute offre gratuite qui **endort** l'instance est disqualifiée (réveil 30-60 s). Le SSE maintient une connexion ouverte 24 h/24, ce qui compte comme « actif » chez certains et consomme les heures gratuites.

| Option | Coût réel 2026 | Veille / cold start | Images | Verdict |
|---|---|---|---|---|
| **Render Free** | 0 € (750 h/mois, 0,1 CPU / 512 Mo) | Veille après 15 min sans trafic, réveil ~1 min | Disque effacé à chaque redémarrage | Non |
| **Railway Free** | 0 €, « 5 $ d'usage/mois, sans CB » (0,5 Go RAM, volume 0,5 Go) | « apps qui peuvent dormir » | Volume 0,5 Go OK pour 120 pochettes | Limite, à tester |
| **Fly.io** | 1 $ de crédit sans CB ; avec CB 5 $/mois offerts ; machine 512 Mo = 3,69 $/mois | Pas de veille si on laisse tourner | Volume payant | ~0 € avec CB, tient dans les 5 $ |
| **Oracle Always Free** | 0 € ; réduit à 2 OCPU / 12 Go ARM depuis juin 2026 | Oracle **récupère** les instances < 20 % CPU sur 7 jours : Vinylia est idle par nature | 200 Go bloc | Risqué pour un hobby |
| **Raspberry Pi 5 4 Go** | 137-159 € + ~3-5 W | Aucun | SD/SSD local | Fiable |
| **Pi Zero 2 W / vieux téléphone Android (Termux)** | 15-25 € / 0 € | Aucun | Local | Suffisant pour 120 pochettes |

**Sécurité** : un endpoint d'upload sur Internet doit exiger un token (header `Authorization`, facile dans Raccourcis iOS) + HTTPS + limite de taille. Sur le LAN, le besoin disparaît.

**Recommandation** : le vinyle est à la maison, la TV aussi, l'iPhone photographie dans le salon : **rester local**. Un Pi (ou un vieux téléphone) branché derrière la TV remplace le portable sans aucune exposition Internet. Pour un accès hors domicile, **Tailscale** (gratuit) plutôt qu'un port ouvert. Le cloud n'a de sens que si vous changez de domicile souvent ; alors Fly.io 512 Mo avec CB (~0 €/mois dans les 5 $ offerts).

## 3. Google Play sans payer : non

- **Compte développeur** : 25 USD, paiement unique. Vérification : pièce d'identité + téléphone + validation d'un appareil Android via l'appli Play Console ; « environ 3 jours ouvrés ».
- **Comptes personnels créés après le 13/11/2023** : test fermé avec **12 testeurs inscrits en continu pendant 14 jours**, par appli, avant la production. Tests internes : sans ce délai mais même compte à 25 $.
- **Vérification des développeurs Android** (hors Play) : en vigueur depuis le 30/09/2026 dans 4 pays, mondial « en 2027 ». Compte **« distribution limitée » gratuit, sans pièce d'identité, jusqu'à 50 appareils**. Google : « Developers and power users can still use ADB ».
- **Conclusion** : **aucun moyen 100 % gratuit** de publier sur le Play Store public en 2026 (25 $ minimum + 14 jours).

**Pour UNE TV perso, du plus simple au plus confortable :**
1. `adb install -r vinylia.apk` depuis le portable (`-r` met à jour en gardant les données).
2. **Downloader by AFTVnews** (gratuit sur Play pour Google TV) + URL de l'APK publié dans **GitHub Releases** : mise à jour depuis le canapé.
3. **Obtainium** (sideloadé, support Android TV) pointant sur le dépôt GitHub : détection et installation automatiques des nouvelles releases.
F-Droid impose un build reproductible open source : disproportionné ici.

## Sources
- Dir. 2019/771 (FR) : https://eur-lex.europa.eu/eli/dir/2019/771/oj/fra
- Garantie légale de conformité : https://www.service-public.gouv.fr/particuliers/vosdroits/F11094
- Garantie TCL (Europe, FR) : https://www.tcl.com/global/en/warranty/europe/french
- Remplacer le launcher Google TV sans root : https://mustafa.net/2026/11/01/replace-google-tv-launcher-without-root/
- Test debloat/launcher TCL 98C7K : https://hwbusters.com/software/ai-tv-debloating-tcl-98c7k-benchmarks/5/
- Mise à jour Google TV bloquant les launchers : https://android.gadgethacks.com/news/google-tv-update-blocks-third-party-launcher-workaround/
- OTA TiVo supprimant les apps sideloadées : https://www.aftvnews.com/?p=46214
- CleanYourTV : https://github.com/Gathin23/cleanyourtv
- ADB Wi-Fi 2.0 : https://android-developers.googleblog.com/2026/09/wireless-debugging-adb-wifi-2.html
- Render Free : https://render.com/docs/free — Railway : https://docs.railway.com/pricing/plans — Fly.io : https://docs.fly.io/about/pricing
- Oracle Always Free : https://docs.oracle.com/en-us/iaas/Content/FreeTier/resourceref.htm ; https://infoq.com/news/2026/07/oracle-cloud-free-tier-limits/
- Tailscale : https://tailscale.com/pricing
- Frais Play Console : https://support.google.com/googleplay/android-developer/answer/6112435?hl=fr
- 12 testeurs / 14 jours : https://support.google.com/googleplay/android-developer/answer/14151465
- Android developer verification : https://developer.android.com/developer-verification/guides
- Downloader 2.0 : https://www.aftvnews.com/downloader-2-0-released-the-biggest-update-yet-with-a-new-unified-design-full-edge-to-edge-browser-and-more/
- Obtainium : https://github.com/ImranR98/Obtainium/releases

Réserves : Railway affiche « 5 $ d'usage/mois sans CB » mais d'autres pages parlent de 1 $/mois après trial ; aucune source officielle sur le comportement des OTA TCL vis-à-vis des paquets retirés.
