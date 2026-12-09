# SmoovController_app – Android-Steuerung für den Alber SMOOV One

Dies ist der Android-Studio-App-Teil des privaten **SMOOV One Controller**-Projekts. Die App ermöglicht es, einen Alber SMOOV One Rollstuhl-Antrieb über Bluetooth Low Energy (BLE/GATT) selbst zu steuern, auszulesen und einzurichten – als Alternative zur offiziellen Hersteller-App.

> **Wichtiger Sicherheitshinweis vorab:** Diese App ist **nicht sicherheitszertifiziert**. Der Kurzstopp ist **kein Not-Aus**. Die Steuerung darf nur mit einem **gesicherten Antriebsrad ohne Person im Rollstuhl** getestet werden. Der Antrieb muss jederzeit über den physischen Ein-/Ausschalter und lösbare Kabelverbindungen abschaltbar sein. Siehe die Sicherheitsregeln weiter unten.

---

## Was diese App kann

Die App stellt eine eigene BLE-Verbindung zum SMOOV One her und übernimmt dabei teilweise die Rolle der ursprünglichen Bedieneinheit (ermöglicht durch Reverse-Engineering des offiziellen Protokolls):

### Verbindung & Einrichtung (Setup-Assistent)
- **Suche nach der Power Unit (PU / Antrieb)** über BLE-Scan am Endpunkt `...:7D:F6` (Name `smoov_XXXXXXXX7DF6`).
- **QR-Code des Antriebs scannen** (22-stellige UPK) → lokaler 16-Byte AES-Key wird abgeleitet, AES-Kanal zur PU aufgebaut.
- **QR-Code der Bedieneinheit (CU / EBE) scannen** → CU-Key wird über die bestehende PU-Verbindung an den Antrieb übertragen (SID 0x18, PID 0x10).
- **32-Endpunkt (Control Unit)** `...:82:32` (Name `O10CU_XXXXXXXX8232`) wird gesucht und die Dauersitzung aufgebaut (SRC=0x04, DST=0x00).
- Geräteadressen und AES-Keys werden **verschlüsselt im Android Keystore** (`EncryptedSharedPreferences`) gespeichert.
- Einrichtung kann jederzeit abgebrochen und erneut gestartet werden.

### Cockpit (Fahrsteuerung)
- **Fahrprofile:** ECO, TOUR, SPORT, MY (umschaltbar, erfordert gespeicherte vollständige Fahrwerte des Zielprofils).
- **Geschwindigkeitsschritte:** Plus/Minus-Einzelschritte (SID 0x01, PID 0xE2) mit Langdruck-Wiederholung und automatischem Aufwecken aus dem Standby.
- **Kurzstopp / Langstopp (Standby):** SID 0x01, PID 0xF2 (3-Byte-Payload, Varianten A/B aus den Original-Mitschnitten).
- **Rücklicht ein/aus**, **Signaltöne**, **Montageseite**, **Standby-/Abschaltzeiten**.
- **Akku-Anzeige:** Power Unit + Control Unit (SOC), ca. einmal pro Minute im Vordergrund aufgefrischt.
- **Geschwindigkeitsanzeige** in km/h oder mph umstellbar.
- **Fehlerstatus** des Antriebs auslesen.
- **Fahrparameter lesen:** Unterstützungsgrad, Maximalgeschwindigkeit, Abschaltwinkel, Beschleunigung (Ramp-up), Schrittweite.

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

| Aspekt | m5squared (M25 / ECS) | SmoovController_app (SMOOV One) |
|--------|----------------------|----------------------------------|
| **QR → AES-Key** | 22-stellige UPK, 64-Zeichen-Alphabet, 6-Bit-Encoding, erste 4 Bits verwerfen → 128-Bit AES-Key | Identisches Verfahren (`SmoovKeyDerivation`, Kommentar verweist auf `m25_qr_to_key.py`) |
| **Verschlüsselung** | AES-128-ECB für IV, AES-128-CBC für Payload, PKCS7-Padding, zufälliges IV pro Paket | Identisch (`SmoovEncryptor`, `SmoovDecryptor`) |
| **CRC-16** | Polynom `0x8005`, Init `0xFFFF` | Identisch (`SmoovProtocol.calculateCrc`) |
| **Byte-Stuffing** | `0xEF` → `0xEF 0xEF` | Identisch |
| **Framing** | Header `0xEF` + Länge + verschlüsseltes IV + verschlüsselte Daten + CRC | Identisch |
| **Philosophie** | "Your wheelchair, your rules" – Eigene Software statt teurer Hersteller-Fernbedienung | Eigene Android-App statt nur offizieller SMOOV-App |

Der Unterschied: m5squared spricht die **e-motion M25** über Bluetooth Classic SPP (RFCOMM, Kanal 6). Die SmoovController_app spricht den **SMOOV One** über **BLE GATT** (Transparent UART Service, Write/Notify Charakteristiken) und nutzt zusätzlich den separaten **32-Endpunkt** für die Bedieneinheits-Rolle.


---

## Architektur (kurz)

| Paket / Klasse | Aufgabe |
|----------------|---------|
| `com.torres.smoovcontroller.MainActivity` | Haupt-Activity, Setup-Wizard, Cockpit, Einstellungen, Verbindung, Diagnose |
| `ble.SmoovBleController` | BLE/GATT-Controller: Verbindung zu PU (F6) und CU (32), AES-Sessions, Write-Queue, Reconnect, Pairing-State-Machine |
| `ble.SmoovControlUnitSession` | Zustandsmaschine für die 32-Sitzung (nachgebaut aus echtem Fernbedienungs-Traffic): Init, Polling-Loop, ACKs, Timeouts, injizierte Fahrbefehle |
| `ble.SmoovKeyStore` | Verschlüsselter Speicher (Android Keystore / `EncryptedSharedPreferences`) für MAC-Adressen, AES-Keys, CU-Adressen, Fahrprofile, persönliche Daten |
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

Das Projekt wird aus dem Unterverzeichnis `SmoovController_app/` gebaut.

1. **Projekt öffnen:** `SmoovController_app/` als bestehendes Projekt in Android Studio öffnen und Gradle-Sync abwarten.
2. **`local.properties`:** Falls eine kopierte `local.properties` mit einem SDK-Pfad von einem anderen Rechner vorhanden ist, diese löschen und den lokalen Android SDK in Android Studio konfigurieren (die Datei ist maschinengebunden und wird durch `.gitignore` ausgeschlossen).
3. **Build & Tests:**
   ```sh
   cd SmoovController_app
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
SmoovController_app/
├── app/
│   ├── src/main/
│   │   ├── java/com/torres/smoovcontroller/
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

## Was NICHT in dieses Repository gehört

Gemäß `.gitignore` und Sicherheitsbriefing sind folgende Dateien/Verzeichnisse **ausgeschlossen** und dürfen nicht in ein öffentliches GitHub-Repository committet werden:

- `m5squared/` – Python-Referenzprojekt (separates Repo: roll2own/m5squared)
- `SETUP.md`, `PROTOCOL.md`, `HISTORY.md`, `MITSCHNITT_MAPPING.md` – enthalten Gerätegeheimnisse
- `CLAUDE.md*` – internes Projektsicherheitsbriefing
- `data/` – Wireshark-Captures (PCAPNG), Anleitungen, Abbildungen
- `apk_analysis/` – dekompilierte Original-App
- `out/`, `build/`, `.gradle/`, `.idea/` – Build-Ausgabe und IDE-Status
- `local.properties` – maschinengebundener SDK-Pfad
- `.venv*/`, `qr_to_key.py`, `extract_f2*.py`, `/proto/`, `/src/` – lokale Analyse-Hilfen

Wenn du das Projekt auf GitHub spiegeln möchtest, committet **nur** den Inhalt von `SmoovController_app/` (ohne `build/`, `.gradle/`, `local.properties`).

## Verwandte Dokumente (im Monorepo, nicht öffentlich)

- `PROTOCOL.md` – BLE, Kryptografie, SIDs/PIDs, Original-App-Referenz
- `HISTORY.md` – Chronologisches Archiv des Projekts
- `SETUP.md` – Hardware, Pfade, App-Struktur (enthält Geheimnisse)
- `MITSCHNITT_MAPPING.md` – Privates historisches Capture-Mapping
- `m5squared/` – Python-Toolkit für Alber e-motion M25 (QR→Key, Krypto, Protokoll)

## Lizenz & Haftung

Dies ist ein privates Reverse-Engineering-/Interoperabilitätsprojekt für eigene Geräte. Es wird ohne jede Gewährleistung bereitgestellt. Die Nutzung auf Geräten, die dir nicht gehören, oder auf öffentlichen Straßen kann gegen gesetzliche Vorschriften und die Bedingungen deiner Krankenkasse/Versicherung verstoßen. Du handelst auf eigene Verantwortung.
