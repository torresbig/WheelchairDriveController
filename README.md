# WheelchairDriveController – Android-Steuerung für den Alber SMOOV One

Dies ist der Android-Studio-App-Teil des privaten **SMOOV One Controller**-Projekts. Die App ermöglicht es, einen Alber SMOOV One Rollstuhl-Antrieb über Bluetooth Low Energy (BLE/GATT) selbst zu steuern, auszulesen und einzurichten – als Alternative zur offiziellen Hersteller-App und der Hardware-Fernbedienung

Dies ist ein **Hobbyprojekt ohne finanzielle Absichten**. Es ist auch ein **Vibe-Coding-Projekt**: Änderungen können Fehler enthalten und den SMOOV beschädigen. Die Nutzung erfolgt auf eigene Verantwortung; die App ist kein Herstellerprodukt.

Die Idee ist einstanden, da meine Hardware-Fernbedieung des Smoovs defekt war und eine neue um die 500 Euro gekostet hätte. Das wollte ich nicht und hab die Steuerung über das Handy in Angriff genommen. 

## geplante Features / Funktionen
- optimierung der aktuellen App
- Sprachsteuerung übers Handy
- Steuerung über M5Stack Dial (ESP32-S3)
  
---
> **Wichtiger Sicherheitshinweis vorab:** Diese App ist **nicht sicherheitszertifiziert**. Der Kurzstopp ist **kein Not-Aus**. Tests nur in der Werkstatt: Der Antrieb darf nicht am Rollstuhl montiert sein und muss auf einem gesicherten Ständer stehen. Der physische Ein-/Ausschalter und lösbare Kabelverbindungen müssen erreichbar sein. Siehe die Sicherheitsregeln weiter unten.

---

## Was diese App kann

Die App stellt eine eigene BLE-Verbindung zum SMOOV One her und übernimmt dabei teilweise die Rolle der ursprünglichen Bedieneinheit (ermöglicht durch Reverse-Engineering des offiziellen Protokolls):

### Verbindung & Einrichtung (Setup-Assistent)
- **Suche nach der Power Unit (PU / Antrieb)** über BLE-Scan am Endpunkt `...:7D:F6` (Name `smoov_XXXXXXXX7DF6`).
- **QR-Code des Antriebs scannen** (22-stellige UPK) → lokaler 16-Byte AES-Key wird abgeleitet, AES-Kanal zur PU aufgebaut.
- **QR-Code der Bedieneinheit (CU / EBE) scannen** → nach einem Hinweis den Scan starten; der CU-Key wird über die bestehende PU-Verbindung an den Antrieb übertragen (SID 0x18, PID 0x10).
- Beide QR-Codes müssen dem erwarteten 22-stelligen Format entsprechen. Wird während derselben Einrichtung zweimal derselbe Code gescannt, kann der Fernbedienungs-Scan wiederholt oder die Einrichtung neu gestartet werden. Ein formal gültiger Code eines anderen Geräts lässt sich anhand des Formats allein nicht sicher erkennen. Der Vergleich funktioniert nur, solange der erste Scan in der laufenden Einrichtung vorliegt.
- **32-Endpunkt (Control Unit)** `...:82:32` (Name `O10CU_XXXXXXXX8232`) wird gesucht und die Dauersitzung aufgebaut (SRC=0x04, DST=0x00).
- Geräteadressen und AES-Keys werden **verschlüsselt im Android Keystore** (`EncryptedSharedPreferences`) gespeichert.
- Einrichtung kann jederzeit abgebrochen und erneut gestartet werden.
- Wird die Bluetooth-Verbindung während des ersten Aufbaus mit einem Fehlerstatus abgebrochen, zeigt der Assistent den Status an. Die konkrete Ursache eines gemeldeten Verbindungsproblems ist damit nicht automatisch geklärt; der angepasste Ablauf ist noch nicht am Gerät getestet.

### Cockpit (Fahrsteuerung)
- **Fahrprofile:** ECO, TOUR, SPORT, MY (umschaltbar, erfordert gespeicherte vollständige Fahrwerte des Zielprofils).
- **Geschwindigkeitsschritte:** Plus/Minus-Einzelschritte (SID 0x01, PID 0xE2) mit Langdruck-Wiederholung und automatischem Aufwecken aus dem Standby.
- **Kurzstopp / Langstopp (Standby):** SID 0x01, PID 0xF2 (3-Byte-Payload, Varianten A/B aus den Original-Mitschnitten).
- **Verbindung trennen / verbinden:** Die Cockpit-Schaltfläche fordert zunächst Standby an und trennt erst nach dessen Bestätigung. Danach verbinden die Schaltfläche, zweimal Plus oder langes Halten von Stopp erneut und wecken den Antrieb auf, ohne erneutes Pairing. Die bestehende 32-Sitzungsinitialisierung sendet dabei ihren ON-Schritt bereits vor dem ersten Moduslesen. Nach einem App-Neustart ist automatisches Verbinden wieder möglich.
- Der neue Trenn- und Wiederverbindungsablauf ist noch nicht am Gerät getestet; nur am gesicherten Werkstattaufbau prüfen.
- **Rücklicht ein/aus**, **Signaltöne**, **Montageseite**, **Standby-/Abschaltzeiten**.
- **Akku-Anzeige:** Power Unit + Control Unit (SOC), ca. einmal pro Minute im Vordergrund aufgefrischt.
- **32-Signal:** Die experimentelle Signalüberwachung kann in den App-Einstellungen aktiviert und deaktiviert werden; das Menü zeigt den aktuellen Zustand. Bei deaktivierter Überwachung werden keine Signalwerte abgefragt. Für die Aktivierung müssen drei selbst ermittelte Grenzen eingegeben werden: Standby < Warnung < Wiederaufnahme. Es gibt keine vorkalibrierten Grenzwerte.
- **Geschwindigkeitsanzeige** in km/h oder mph umstellbar.
- **Fehlerstatus** des Antriebs auslesen.
- **Fahrparameter lesen:** Unterstützungsgrad, Maximalgeschwindigkeit, Abschaltwinkel, Beschleunigung (Ramp-up), Schrittweite.

### Experimentelle Signalüberwachung

- Ohne vollständige gültige Grenzwerte bleibt die Überwachung aus. Gespeicherte Grenzwerte aktivieren sie nach einem Neustart nicht automatisch; die Grenzwerte müssen vorab beispielsweise mit einem separaten Bluetooth-Messwerkzeug ermittelt werden.
- Drei aufeinanderfolgende Messungen im jeweiligen Bereich lösen die Warnung, die Standby-Anforderung oder die Wiederaufnahme aus. Messungen werden ungefähr alle fünf Sekunden angefordert; nach 20 Sekunden gelten sie als veraltet. Ungültige oder fehlende Werte zählen nicht als gutes Signal. Nach Verbindungsverlust oder einer unbeantworteten RSSI-Abfrage wird zunächst passiv verbunden; vor der Probe und vor der Freigabe der 32-Sitzung sind jeweils drei frische gute Werte erforderlich.
- Ein Vordergrunddienst hält die Überwachung auch bei geschlossener Activity aufrecht. Android-Benachrichtigungen und der Ton müssen zugelassen sein; blockierte oder stumme Warnungen werden in der App angezeigt. Bei Bluetooth-Ausfall, Prozessende oder Force-Stop ist die Überwachung nicht gewährleistet. Nach einer Unterbrechung muss sie bewusst erneut aktiviert werden.
- **RSSI ist weder ein Entfernungsmaß noch ein Not-Aus.** Schwankungen, Abschirmung oder ein verlorenes Standby-Paket können die Wirkung verhindern. Die Automatik kann den Antrieb bei wieder gutem Signal **auch dann einschalten, wenn Standby nie bestätigt wurde**. Angezeigte Anforderungen sind keine Erfolgsbestätigung; bereits gestartete Bluetooth-Schreibvorgänge können nicht zurückgenommen werden.
- Manuelles Trennen oder langer Standby-Stopp beendet die Überwachung; während der signalbedingten Wiederaufnahme sperrt die App neue Geschwindigkeitsschritte. Bei fehlgeschlagener Wiederaufnahme oder unbestätigtem Zustand Gerät und Verbindung prüfen; die Verbindung kann bewusst manuell neu aufgebaut werden.
- Eine RSSI-Abfrage beginnt nur bei leerer Write-Queue. Android kann während einer noch offenen RSSI-Abfrage weitere Schreibvorgänge ausführen; deren Zusammenspiel und das zeitkritische Polling sind insbesondere auf dem verwendeten Smartphone **noch nicht am Gerät geprüft**. Keine Reaktionszeit oder zuverlässige Warnung wird garantiert.
- Die Signalüberwachung und ihre automatische Wiederaufnahme sind **nicht am Gerät getestet**. Grenzwerte und Warnungen ausschließlich am gesicherten Werkstattaufbau ermitteln und prüfen.

### Fahrprofil-Verwaltung (MY)
- Aktives Fahrprofil kann nach frischem Auslesen bearbeitet werden (Unterstützung, Schrittweite, Beschleunigung, Abschaltwinkel, Soft/Sport).
- Profilwechsel erfordert bestätigten Standby, gespeicherte Zielwerte und gleiche Höchstgeschwindigkeit wie das aktuelle Profil.
- Nie gelesene Profile bleiben gesperrt.

### Diagnose
- Verbindungsstatus (F6 / 32), AES-Bereitschaft, Pairing-Phasen, Telegram-IDs, SID/PID der ausgetauschten Pakete (Inhalt nicht protokolliert).
- Diagnose-Log kann kopiert werden (QR-Inhalte und Schlüssel werden niemals protokolliert).

---

## Warum die Referenz zu m5squared?

Das Krypto- und Framing-Konzept dieser App ist bewusst an das **m5squared / wheelchair.py**-Projekt angelehnt (siehe [`m5squared/`](https://github.com/roll2own/m5squared) im gleichen Monorepo):

| Aspekt | m5squared (M25 / ECS) | WheelchairDriveController (SMOOV One) |
|--------|----------------------|----------------------------------|
| **QR → AES-Key** | 22-stellige UPK, 64-Zeichen-Alphabet, 6-Bit-Encoding, erste 4 Bits verwerfen → 128-Bit AES-Key | Identisches Verfahren (`SmoovKeyDerivation`, Kommentar verweist auf `m25_qr_to_key.py`) |
| **Verschlüsselung** | AES-128-ECB für IV, AES-128-CBC für Payload, PKCS7-Padding, zufälliges IV pro Paket | Identisch (`SmoovEncryptor`, `SmoovDecryptor`) |
| **CRC-16** | Polynom `0x8005`, Init `0xFFFF` | Identisch (`SmoovProtocol.calculateCrc`) |
| **Byte-Stuffing** | `0xEF` → `0xEF 0xEF` | Identisch |
| **Framing** | Header `0xEF` + Länge + verschlüsseltes IV + verschlüsselte Daten + CRC | Identisch |
| **Philosophie** | "Your wheelchair, your rules" – Eigene Software statt teurer Hersteller-Fernbedienung | Eigene Android-App statt nur offizieller SMOOV-App |

Der Unterschied: m5squared spricht die **e-motion M25** über Bluetooth Classic SPP (RFCOMM, Kanal 6). Die WheelchairDriveController spricht den **SMOOV One** über **BLE GATT** (Transparent UART Service, Write/Notify Charakteristiken) und nutzt zusätzlich den separaten **32-Endpunkt** für die Bedieneinheits-Rolle.


---

## Architektur (kurz)

| Paket / Klasse | Aufgabe |
|----------------|---------|
| `com.wheelchairdrivecontroller.MainActivity` | Haupt-Activity, Setup-Wizard, Cockpit, Einstellungen, Verbindung, Diagnose |
| `com.wheelchairdrivecontroller.SmoovSignalService` | Experimentelle Signalüberwachung und signalbedingte Wiederverbindung im Vordergrunddienst |
| `ble.SmoovBleController` | BLE/GATT-Controller: Verbindung zu PU (F6) und CU (32), AES-Sessions, Write-Queue, Reconnect, Pairing-State-Machine |
| `ble.SmoovControlUnitSession` | Zustandsmaschine für die 32-Sitzung (nachgebaut aus echtem Fernbedienungs-Traffic): Init, Polling-Loop, ACKs, Timeouts, injizierte Fahrbefehle |
| `ble.SmoovKeyStore` | Verschlüsselter Speicher (Android Keystore / `EncryptedSharedPreferences`) für MAC-Adressen, AES-Keys, CU-Adressen und Fahrprofile; frühere persönliche Daten werden beim App-Start entfernt |
| `ble.SmoovClassicController` | Legacy Bluetooth-Classic / SPP (RFCOMM) – unverändert gelassen, Referenz / Fallback |
| `crypto.SmoovPacketBuilder` | Baut SPP-Pakete (mit/ohne Protocol-ID) für F6 und 32, inkl. F2-Stopp, E2-Speed, Pairing-Probe, ACKs |
| `crypto.SmoovEncryptor` / `SmoovDecryptor` | AES-128-CBC / ECB, IV-Verschlüsselung, CRC-16, Byte-Stuffing (analog m5squared) |
| `crypto.SmoovKeyDerivation` | 22-stellige QR-UPK → 16-Byte AES-Key |
| `crypto.SmoovProtocol` | Alle Protokoll-Konstanten (SIDs, PIDs, Enums, ACK-Codes, Telegram-IDs, CRC-Tabelle) |

**Datenfluss (vereinfacht):**
1. BLE-Connect zu Power Unit → GATT Services/Characteristics erkennen
2. QR-Scan → Key-Derivation → `SmoovEncryptor`/`SmoovDecryptor` initialisieren
3. CU-QR-Key an PU senden (SID 0x18) → Pairing-Probe am 32-Endpunkt → korreliertes ACK
4. `SmoovControlUnitSession` startet: Identität melden, Fehlerstatus, Modus, LED, CU-Akku abfragen, polling im 300-ms-Takt
5. UI injiziert Speed-Schritte oder Stopp-Befehle in die Sitzung, die zwischen den Polling-Schritten gesendet werden

---

---

## Entwicklung & Reverse-Engineering: Vorgehen und Probleme

Dieser Abschnitt dokumentiert, wie die App entstanden ist, welche Aufnahmen analysiert wurden und welche offenen Fragen und Probleme bestehen. Er ist keine Anleitung zum Nachbauen und enthält keine Gerätegeheimnisse.

### 1. Mitschnitt mit Wireshark und Sniffer-Dongle

Der Analyse-Schritt basierte auf Funkmitschnitten, die mit einem **nRF-Sniffer-Dongle** über **Wireshark** aufgezeichnet wurden. Die Captures liegen (privat, nicht im öffentlichen Repo) unter `data/wireshartk/` als PCAPNG-Dateien.

Erfasste Szenarien (Auswahl, Dateinamen laut Mapping):

| Aufnahme | Zweck | Ergebnis |
|----------|-------|----------|
| `smoov_richtige_pairingpcapng.pcapng` | Pairing-Ablauf | 650 AES-SPP-Frames, inkl. Probe-Read und anschließendem Polling |
| `1311smoov_neukopplung_mit fernbedinenung und gas geben.pcapng` | Fernbedienung + Gas | 94 AES-SPP-Frames, inkl. Initialisierung, Polling, E2 |
| `smoov_komplett_10xgas_1xstop.pcapng` | Bedienablauf | 8 AES-SPP-Frames, nur Polling/Status, Fahrbefehle nicht belegt |
| `smoov_neu_mit warten.pcapng` | Fernbedienung mit Wartephasen | 300 AES-SPP-Frames, E2, F2, Polling sichtbar |
| `smoov_nur_geräte_dann_fernbedienung.pcapng` | Geräte + Fernbedienung | Nur Advertising, keine Datenverbindung rekonstruiert |
| `smoov_nur_geräte_dann_fernbedienung_neu.pcapng` | Fernbedienung | 120 AES-SPP-Frames, inkl. Polling und F2 |
| `smoov_verbunden mit fernbedienung und fahr kommando.pcapng` | Fernbedienung + Fahrkommando | 47 AES-SPP-Frames, inkl. zweier E2 und einem F2 |
| `smoov_w_6up_w_6down_w_stop_w_1up_w_stop_w_longStop.pcapng` | Markierter Fernbedienungsablauf | 1603 AES-SPP-Frames, 13 E2, 8 F2 |
| `nur_lange_aus_um_16_51_30.pcapng` | Einschalten + ausschalten | 157 CRC-gültige Frames, zwei F2-Writes, STANDBY, Link-Ende |
| `stop_gas_stop_stopLong_einschalten_stopLong.pcapng` | Kurzstopp, Gas, Langstopp, Wiederverbindung | 840 CRC-gültige Frames auf zwei Verbindungen |
| `btsnoop_hci.log` | Handy/App ↔ SMOOV (HCI, RFCOMM/SPP) | 1576 AES-SPP-Frames |

### 2. Analysekette (Schritt für Schritt)

Die von den Captures bis zur fertigen App durchlaufenen Schritte waren:

1. **Aufzeichnung:** Funkverkehr zwischen Smartphone/App, Power Unit (F6) und Bedieneinheit (32) mit nRF-Sniffer-Dongle in Wireshark aufgezeichnet.
2. **ATT-Rekonstruktion:** Ein **nRF-Reassembler** (aus einer früheren Projektauswertung wiederverwendet) rekonstruiert ATT-Pakete aus den aufgezeichneten Funkdaten, verwirft Wiederholungen und prüft CRC, Padding und Header. Dabei wurden unter anderem die 300 Frames aus der Historie reproduziert.
3. **Entstuffung:** Byte-Stuffing (`0xEF` → `0xEF 0xEF`) wird rückgängig gemacht, um den Roh-Frame zu erhalten.
4. **CRC-Prüfung:** CRC-16 (Polynom `0x8005`, Init `0xFFFF`) wird über den destufften Frame berechnet und mit dem empfangenen CRC abgeglichen. Nur CRC-gültige Frames werden weiterverwendet.
5. **Entschlüsselung:** AES-128-ECB für den IV, dann AES-128-CBC für die Payload mit zufälligem IV pro Paket und PKCS7-Padding-Entfernung. Der Schlüssel wird aus dem 22-stelligen QR-UPK abgeleitet (analog m5squared / `m25_qr_to_key.py`).
6. **SPP-Parsing:** Aus den entschlüsselten Daten werden die SPP-Felder ausgelesen: Proto-ID, Telegram-ID, Source, Dest, Service-ID (SID), Parameter-ID (PID) und Payload.
7. **Protokoll-Mapping:** Die beobachteten SID/PID-Kombinationen und deren Semantik wurden der dekompilierten Original-App (`apk_analysis/jadx_out/`) gegenübergestellt und in `SmoovProtocol.java` und `SmoovPacketBuilder.java` nachgebaut.
8. **App-Implementierung:** BLE/GATT-Stack (`SmoovBleController`), 32-Sitzungs-Maschine (`SmoovControlUnitSession`), Verschlüsselungslayer (`SmoovEncryptor`/`SmoovDecryptor`) und UI (`MainActivity`) wurden auf Basis der reverse-engineerten Paketstruktur implementiert.


### 3. Aufgetretene Probleme und offene Fragen

Während der Analyse und Implementierung traten folgende Schwierigkeiten auf, die für das Verständnis des aktuellen Standes wichtig sind:

- **Wireshark erkennt nicht alle ATT-Daten.** In mehreren Aufnahmen werden nicht alle ATT-Datenpakete erkannt. Die erneute nRF-Rekonstruktion findet dort weitere Pakete, kann aber Lücken nicht vollständig schließen.
- **Zwei Aufnahmen liefern keine rekonstruierten ATT-Daten.** Das beweist nicht, dass sie keinen Funkverkehr enthalten, aber sie konnten nicht ausgewertet werden.
- **Zählabweichungen.** Die Anzahl rekonstruierter Frames weicht manchmal von der historischen Zählung ab (z. B. 47 Frames vs. 45 CRC-gültige Frames in einer Aufnahme). Die Ursache blieb offen.
- **Keine unabhängige End-to-End-Krypto-Validierung.** CRC-Routine und Entschlüsselung teilen sich dieselben lokalen Hilfen; sie sind daher keine unabhängige kryptografische Validierung der beobachteten Wirkung.
- **F2-Feldbedeutung ungeklärt.** Der 3-Byte-Payload des Stopp-/Standby-Kommandos (SID 0x01, PID 0xF2, Varianten A/B) wurde nur auf Gleichheit verglichen, nicht ausgegeben. Welches Byte welche Tastenkante darstellt oder ob F2 allein den Standby verursacht, ist nicht bewiesen.
- **Kein separater STANDBY-Write rekonstruiert.** In den Captures wurde nur ein `01/10`-Moduswrite (ON bei Initialisierung) gefunden, kein separater STANDBY-Write. Das spricht gegen eine nachgewiesene Standby-Abschlussfolge im Mitschnitt, beweist aber nicht das Gegenteil.
- **Timing-Probleme.** Der kurze A,A,B-Pfad der App verwendet 25 ms ACK-Abstand, die normale Session-Pause beträgt 300 ms. Ob ein kürzerer Abstand die Ursache beobachteter Fehler ist, bleibt offen.
- **LED-Null-Wert belegt keinen Standby allein.** Ein Null-Wert in der LED-Antwort belegt für sich genommen keinen Standby-Zustand.
- **Fehlerstatus nach Trennung.** Ein einzelner Fehlerread rund 143 ms nach Trennung lieferte B0; ein späterer Fehlerstatus fehlt. Der spätere Zustand nach manueller 32-Trennung ist ungeklärt.
- **Gerätegeheimnisse bleiben privat.** Echte MAC-Adressen, QR-Inhalte, Schlüssel und Klartext-Nutzdaten wurden nie ausgegeben und bleiben außerhalb dieses Repositories.

### 4. Gerätetest und Bestätigung

Der Nutzer hat direkt am Gerät bestätigt, dass die vorhandene Fahrsteuerung wie gewünscht funktioniert:

- Jeder betätigte Befehl funktioniert wie gewünscht.
- Kurzstopp hält das Rad ohne Standby an.
- Schnelles Tippen und langes Halten von Plus/Minus funktionieren.
- Langer Standby-Stopp funktioniert.
- Die Geschwindigkeit wurde laut Nutzer extern im Labor passend gemessen.

**Wichtig:** Der vereinfachte Einrichtungsassistent, die neue Wiederverbindungsbehandlung und die Signalüberwachung sind **noch nicht am echten Gerät getestet**. Neue Änderungen dürfen nicht als gerätebestätigt ausgegeben werden.
## Sicherheit & Warnhinweise (pflichtig lesen)

Die folgenden Regeln stammen aus dem Projektsicherheitsbriefing (`CLAUDE.md`) und gelten unverändert:

1. **Nur am gesicherten Werkstattaufbau testen.** Der Antrieb darf **nicht am Rollstuhl** montiert sein. Power-Knopf und lösbare Kabelverbindung müssen erreichbar sein. Der firmwareseitige Auto-Stopp bei Signalverlust ist vorhanden, aber nicht unabhängig verifiziert.
2. **Kurzstopp ist kein Not-Aus.** Keine Fahr-, Abschluss- oder Abschaltpakete raten; insbesondere keine unbeobachteten Not-Aus-Befehle senden.
3. **Keine Geheimnisse ins öffentliche Repo.** Echte MAC-Adressen, QR-Inhalte, Schlüssel oder aufgezeichnete Klartext-Nutzdaten dürfen nicht in Logs, Issues, Pull Requests oder öffentlichen Dokumenten landen. `PROTOCOL.md`, `HISTORY.md`, `SETUP.md` und `MITSCHNITT_MAPPING.md` enthalten Gerätegeheimnisse und sind aus dem öffentlichen Repo ausgeschlossen (siehe `.gitignore`).
4. **PIN-Schutz vorübergehend aus.** Ältere PIN-geschützte Daten bleiben unangetastet, werden aber nicht migriert. Beide QR-Codes müssen bei Neueinrichtung erneut gescannt werden.
5. **App ändert Gerätezustand.** Profilwechsel, Fahrparameter und Stopp-Befehle können das Fahrverhalten ändern. Änderungen am aktiven Profil können Einstellungen einer anderen App überschreiben – Wechsel nur mit Bestätigung.
6. **Nicht als gerätebestätigt ausgeben.** Der vereinfachte Einrichtungsassistent und die neue Wiederverbindungsbehandlung sind (Stand Projektbrieffing) noch nicht am echten Gerät getestet.

---

## Voraussetzungen

- Android Studio (aktuell)
- Android SDK, **minSdk 23**, **targetSdk 34**, **compileSdk 34**
- Ein Alber SMOOV One mit Power Unit und Bedieneinheit (plus beide QR-Codes)
- Bluetooth-fähiges Android-Gerät (Android 6–11 benötigt zusätzlich Standortberechtigung für BLE-Scans)

## Build & Test

Das Projekt wird aus dem Unterverzeichnis `androidApp/` gebaut.

1. **Projekt öffnen:** `androidApp/` als bestehendes Projekt in Android Studio öffnen und Gradle-Sync abwarten.
2. **`local.properties`:** Falls eine kopierte `local.properties` mit einem SDK-Pfad von einem anderen Rechner vorhanden ist, diese löschen und den lokalen Android SDK in Android Studio konfigurieren (die Datei ist maschinengebunden und wird durch `.gitignore` ausgeschlossen).
3. **Build & Tests:**
   ```sh
   cd androidApp
   ./gradlew :app:testDebugUnitTest :app:assembleDebug
   ```
4. **APK installieren:** Die gebaute Debug-APK liegt unter `app/build/outputs/apk/debug/`.

### Abhängigkeiten (aus `gradle/libs.versions.toml`)
- Android Gradle Plugin 9.4.1, Kotlin 1.9.10
- androidx.appcompat, androidx.core-ktx, androidx.activity-ktx, androidx.constraintlayout, com.google.android.material
- `androidx.security:security-crypto` (1.1.0-alpha06) für `EncryptedSharedPreferences`
- `com.journeyapps:zxing-android-embedded` (4.3.0) für QR-Scanning
- JUnit 4, Robolectric 4.15.1, Mockito 5.20.0 (Unit-Tests)
- Espresso (Instrumented Tests)

## Projektstruktur

```
androidApp/
├── app/
│   ├── src/main/
│   │   ├── java/com/wheelchairdrivecontroller/
│   │   │   ├── MainActivity.kt            # UI, Setup-Wizard, Cockpit, Einstellungen
│   │   │   ├── ble/
│   │   │   │   ├── SmoovBleController.java        # BLE/GATT, AES-Sessions, Pairing, Reconnect
│   │   │   │   ├── SmoovControlUnitSession.java   # 32-Sitzung (Init, Polling, ACKs)
│   │   │   │   ├── SmoovKeyStore.java             # Verschlüsselter Key- & Gerätespeicher
│   │   │   │   ├── SmoovClassicController.java    # Legacy Bluetooth Classic SPP
│   │   │   │   ├── SmoovPinStore.java             # PIN-Speicher (optional)
│   │   │   │   └── ...
│   │   │   └── crypto/
│   │   │       ├── SmoovPacketBuilder.java        # SPP-Paketbau (F6 + 32)
│   │   │       ├── SmoovEncryptor.java            # AES-128-CBC + ECB, IV, CRC, Stuffing
│   │   │       ├── SmoovDecryptor.java            # Gegenstück zum Encryptor
│   │   │       ├── SmoovKeyDerivation.java        # QR-UPK → 16-Byte AES-Key
│   │   │       └── SmoovProtocol.java             # Alle SID/PID/Enum/Konstanten
│   │   ├── res/                              # Layouts, Strings (de/en), Farben, Themes
│   │   └── AndroidManifest.xml
│   └── build.gradle.kts
├── gradle/libs.versions.toml
├── settings.gradle.kts
└── README.md                                 # diese Datei
```

---


## Verwandte Dokumente (im Monorepo, nicht öffentlich)

- `PROTOCOL.md` – BLE, Kryptografie, SIDs/PIDs, Original-App-Referenz
- `HISTORY.md` – Chronologisches Archiv des Projekts
- `SETUP.md` – Hardware, Pfade, App-Struktur (enthält Geheimnisse)
- `MITSCHNITT_MAPPING.md` – Privates historisches Capture-Mapping
- `m5squared/` – Python-Toolkit für Alber e-motion M25 (QR→Key, Krypto, Protokoll)

## Legal Stuff

Dies Projekt ist für dich und deinen eigenen Smoov. Mach kein scheiß damit. 

- Forschung und Schulung: JA
- Dein **EIGENEN** Smoov: JA
- Fremde Geräte: NEIN
- Kommerzielle Nutzung: NEIN

## Lizenz & Haftung

Dies ist ein privates Reverse-Engineering-/Interoperabilitätsprojekt für eigene Geräte. Es wird ohne jede Gewährleistung bereitgestellt. Die Nutzung auf Geräten, die dir nicht gehören, oder auf öffentlichen Straßen kann gegen gesetzliche Vorschriften und die Bedingungen deiner Krankenkasse/Versicherung verstoßen. Du handelst auf eigene Verantwortung.
