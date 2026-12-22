# TabAudio

**EN:** Streams all audio from an Android tablet mounted in a car (e.g. a Tesla) to your phone over Wi-Fi Direct; the phone plays it to the car over its normal Bluetooth connection. Phone calls stay native on the phone and pause the tablet audio. Also: car media buttons control the tablet, song title/cover shown in the car, phone notifications (with reply) and incoming calls (answer/decline) shown on the tablet. The apps are in English; this README is mostly in Romanian.

---

Sunetul de pe o tabletă Android montată în mașină (Waze, Spotify…) ajunge la telefon prin **Wi-Fi Direct**, iar telefonul îl trimite la mașină prin Bluetooth-ul obișnuit. Apelurile rămân native pe telefon și pun pe pauză sunetul tabletei.

```
Tabletă (SIM propriu)  --Wi-Fi Direct, Opus-->  Telefon  --Bluetooth A2DP/HFP-->  Mașină
     TabAudio Tx                               TabAudio Rx
```

Wi-Fi Direct nu oferă internet: tableta rămâne pe datele ei, telefonul pe ale lui.

## Ce face

- tot sunetul tabletei (inclusiv Spotify / YouTube Music) → telefon → mașină, comprimat Opus cu redundanță, buffer adaptiv;
- butoanele media din mașină (play/pauză, următoarea, anterioara) comandă tableta; titlul și coperta apar în mașină;
- notificările aplicațiilor alese de pe telefon apar pe tabletă, cu răspuns direct;
- apelurile primite apar pe tabletă, cu Răspunde / Respinge / Închide;
- Rx pornește singur doar când telefonul se conectează la Bluetooth-ul mașinii alese;
- opțional, la pornirea tabletei: Spotify dă play și deschide ecranul melodiei.

## Cerințe

- **Tabletă:** Android 10+, cu **adb local** activ (`adb tcpip 5555` / `persist.adb.tcp.port=5555`), Wi-Fi și Locație pornite. Captura completă folosește [scrcpy-server](https://github.com/Genymobile/scrcpy) lansat prin adb-ul local al tabletei, ca utilizator `shell`.
- **Telefon:** Android 13+, Wi-Fi pornit (nu trebuie conectat la vreo rețea).

## Instalare

APK-urile sunt în [Releases](../../releases): `TabAudio-Tx` pentru tabletă, `TabAudio-Rx` pentru telefon. Cu [Obtainium](https://github.com/ImranR98/Obtainium): URL-ul repo-ului, „Filter release titles by regex” = `TabAudio-Tx` sau `TabAudio-Rx`, „Fallback to older releases” pornit.

### Telefon (Rx)

1. Instalezi Rx. Play Protect poate bloca instalarea (aplicația citește notificări): oprește temporar scanarea sau instalează cu `adb install`.
2. Accepți permisiunile, apoi **Acces la notificări** (Android 15: Setări → Aplicații → TabAudio Rx → ⋮ → „Permite setări restricționate”, dacă e cerut).
3. **Scoate din optimizarea bateriei** și **Alege mașina**.
4. Notezi **parola** generată automat: o scrii identic în Tx.

### Tabletă (Tx)

1. Instalezi Tx, scrii parola de pe telefon, bifezi „Pornește automat la boot” și apeși **Pornește**.
2. La prima conectare accepți pe tabletă „Allow USB debugging?” → „Always allow”. Prin adb, Tx își acordă singur restul permisiunilor (locație, notificări, ascultare notificări media, accesibilitate pentru Spotify).

Serviciul de accesibilitate al lui Tx e folosit doar ca să apese pe mini-playerul Spotify la pornire; poți debifa opțiunea și dezactiva serviciul.

## Securitate

- Parola (generată aleatoriu pe telefon) e și parola WPA2 a grupului Wi-Fi Direct.
- Fiecare conexiune tabletă → telefon trece printr-o provocare HMAC-SHA256 cu parola; parola nu circulă prin rețea. Pachetele de sunet care nu aparțin sesiunii autentificate sunt ignorate.
- Grupul Wi-Fi Direct există doar cât telefonul e conectat la mașină.

## Build

Android Studio sau `./gradlew assembleDebug` (JDK 17). Local, fără variabile, APK-urile se semnează cu cheia debug.

Pe GitHub Actions, fiecare push pe `main` creează release-urile `TabAudio-Rx 1.N` și `TabAudio-Tx 1.N`. Semnarea folosește cheia ta, din **Settings → Secrets and variables → Actions**:

| Secret | Conținut |
|---|---|
| `TA_KEYSTORE_B64` | fișierul keystore în base64 |
| `TA_KEYSTORE_PASS` | parola keystore-ului |
| `TA_KEY_ALIAS` | alias-ul cheii |
| `TA_KEY_PASS` | parola cheii (opțional, implicit = parola keystore-ului) |

Generarea cheii (orice JDK, inclusiv cel din Android Studio, `jbr/bin/keytool`):

```sh
keytool -genkeypair -keystore tabaudio-release.jks -alias tabaudio -keyalg RSA -keysize 4096 -validity 36500
base64 -w0 tabaudio-release.jks   # Linux/macOS
# Windows PowerShell:
# [Convert]::ToBase64String([IO.File]::ReadAllBytes("tabaudio-release.jks")) | Set-Clipboard
```

Păstrează keystore-ul și parola într-un loc sigur: fără ele, actualizările nu se mai pot instala peste versiunea existentă.

## Licență

MIT (vezi `LICENSE`). Folosește [scrcpy-server](https://github.com/Genymobile/scrcpy) (Apache-2.0, descărcat la build) și [dadb](https://github.com/mobile-dev-inc/dadb) (Apache-2.0).
