# Klink

**[Download klink.apk](https://github.com/arievanoosten/klink/releases/latest/download/klink.apk)** (nieuwste versie, Android 8 of nieuwer)

Android-app die een Reolink-deurbel laat binnenkomen als een telefoongesprek: volledig scherm, direct beeld en geluid, en terugpraten.
Beeld, geluid en praten lopen rechtstreeks met de deurbel. Home Assistant wekt de telefoon en kan de deur openen. Er is geen eigen server en geen cloud.

**Status: testversie, nog niet op een telefoon met een echte deurbel getest.**

## Wat je nodig hebt

- Een Reolink-deurbel met RTSP en https ingeschakeld. Gemaakt met de D340P als uitgangspunt; andere modellen zijn niet geprobeerd.
- Home Assistant, bereikbaar via **https**, met de Reolink-integratie. De app vertrouwt ook een eigen certificaat dat je zelf op de telefoon hebt gezet.
- Wie de deur wil openen: een slot in Home Assistant dat dat kan, zoals een Nuki. Dat is niet verplicht.
- Een Android-telefoon (Android 8 of nieuwer) met de Home Assistant-app erop, ingelogd.
- Buitenshuis: een VPN naar je thuisnetwerk. Zet de poorten van de deurbel niet open naar internet.

## Koppelen

De app leidt je er in vier stappen doorheen:

1. Adres en inlog van de deurbel zelf (niet je Reolink-account).
2. Adres van Home Assistant, en inloggen als beheerder.
3. Kiezen welke deurbel en welke telefoon.
4. Toestemmingen geven en een proefoproep doen.

## Installeren en bijwerken

Download `klink.apk` met de link bovenaan en open het op je telefoon. Oudere versies staan bij [Releases](https://github.com/arievanoosten/klink/releases). Bij het openen kijkt
Klink zelf of er een nieuwere versie op GitHub staat en biedt die aan; jij bevestigt de installatie. Zelf zoeken kan bij Instellingen.
Voorlopig worden ook testversies aangeboden.

## Hoe het werkt

```
aanbellen:     deurbel → Home Assistant → Home Assistant-app op de telefoon → Klink (oproepscherm)
al het andere: Klink ⇄ deurbel, rechtstreeks
```

| Onderdeel | Hoe |
|---|---|
| Wekken | De app maakt in Home Assistant de automation `deurbel_app_<telefoon>`. Die stuurt een bericht met een geheime sleutel en de tijd; ouder dan 60 seconden wordt genegeerd |
| Beeld en geluid | RTSP over TCP, poort 554, substream in H.264 |
| Meer deuren | Elke klink is één deur met zijn eigen deurbel, slot en beelden. Home Assistant en de telefoon zijn gedeeld; elke klink heeft een eigen automation en eigen meldingen |
| Instellingen | Eerste niveau: klinken, Home Assistant, telefoon en updates. Tik op een klink voor alles van die deur |
| Extra beelden | Tot drie camera's per deur via RTSP, H.264 of H.265. Reolink, Dahua, Hikvision en Tapo hebben alleen een IP-adres nodig, andere merken een RTSP-adres. Alleen beeld: geluid en praten lopen altijd via de deurbel |
| Terugpraten | Het eigen praatkanaal van Reolink, poort 9000, omdat dat veel minder vertraging heeft. Lukt dat niet, dan het ONVIF-praatkanaal via RTSP. Alleen open tijdens een gesprek |
| Volumes | Eigen protocol van Reolink, poort 9000; lukt dat niet, dan de Reolink-API over https, poort 443. Zodra je gaat praten zet Klink het spreekvolume op jouw ingestelde stand, want veel deurbellen staan 's nachts zacht. Met **Praten testen** in de instellingen van de klink hoor je bij de deur of het werkt. Het certificaat van de deurbel wordt bij het koppelen onthouden |
| Deur openen | `lock.open` in Home Assistant, hooguit één keer per handeling en nooit vanzelf herhaald. De deurklink op het scherm moet helemaal omlaag en daar even vastgehouden worden, of je typt een code over die in beeld staat. Is de telefoon vergrendeld, dan eerst je vingerafdruk of toestelcode |
| Afsluiten en deurcontact | `lock.lock` met één tik. Met een deurcontact uit Home Assistant zie je of de deur dicht is; staat hij open, dan vraagt Klink eerst of hij toch op slot moet |
| Korte antwoorden | Uitgesproken door de Nederlandse stem op de telefoon, zonder op te nemen |
| Inloggegevens | Alleen op de telefoon, versleuteld met de Android Keystore |

## Beperkingen

- Ligt Home Assistant eruit, dan komt er geen oproep. Kijken en praten werkt dan nog wel, de deur openen niet.
- Mogelijk blijft de gong stil zolang het praatkanaal openstaat, zie [go2rtc 1860](https://github.com/AlexxIT/go2rtc/issues/1860).
- Alleen Android en alleen Nederlands.

## Bouwen

JDK 17 en de Android SDK (35) zijn nodig.

```bash
cd android
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

Voor een ondertekende release zet je `storeFile`, `storePassword`, `keyAlias` en `keyPassword` in `android/ondertekening.properties`.
Dat bestand staat in `.gitignore`.

## Lettertypen

Gabarito en Figtree, onder de SIL Open Font License 1.1. De licenties staan in `licenties/`.
