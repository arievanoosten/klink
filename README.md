# Klink

**[Download klink.apk](https://github.com/arievanoosten/klink/releases/latest/download/klink.apk)** (nieuwste versie, Android 8 of nieuwer)

Android-app die een Reolink-deurbel laat binnenkomen als een telefoongesprek: volledig scherm, direct beeld en geluid, en terugpraten.
De app praat rechtstreeks met de deurbel. Home Assistant is alleen nodig om de telefoon te wekken. Er is geen eigen server en geen cloud.

**Status: testversie, nog niet op een telefoon met een echte deurbel getest.**

## Wat je nodig hebt

- Een Reolink-deurbel met RTSP en https ingeschakeld. Gemaakt met de D340P als uitgangspunt; andere modellen zijn niet geprobeerd.
- Home Assistant, bereikbaar via **https**, met de Reolink-integratie. De app vertrouwt ook een eigen certificaat dat je zelf op de telefoon hebt gezet.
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
| Terugpraten | ONVIF-praatkanaal over een tweede verbinding, alleen open tijdens een gesprek |
| Volumes | Reolink-API over https, poort 443. Het certificaat van de deurbel wordt bij het koppelen onthouden |
| Inloggegevens | Alleen op de telefoon, versleuteld met de Android Keystore |

## Beperkingen

- Ligt Home Assistant eruit, dan komt er geen oproep. Kijken en praten werkt dan nog wel.
- Mogelijk blijft de gong stil zolang het praatkanaal openstaat, zie [go2rtc 1860](https://github.com/AlexxIT/go2rtc/issues/1860).
- Alleen Android en alleen Nederlands.
- Een Nuki-slot openen vanuit het gesprek is gepland, maar zit er nog niet in.

## Bouwen

JDK 17 en de Android SDK (35) zijn nodig.

```bash
cd android
./gradlew :app:testReleaseUnitTest
./gradlew :app:assembleDebug
```

Voor een ondertekende release zet je `storeFile`, `storePassword`, `keyAlias` en `keyPassword` in `android/ondertekening.properties`.
Dat bestand staat in `.gitignore`.

## Lettertype

Overpass, Copyright 2021 The Overpass Project Authors (https://github.com/RedHatOfficial/Overpass), onder de SIL Open Font License 1.1.
