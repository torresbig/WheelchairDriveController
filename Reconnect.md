# Analyse: SMOOV-Reconnect und erneutes Pairing

**Status:** Analyse abgeschlossen; Reconnect-Pfad umgesetzt  
**Repository:** `torresbig/WheelchairDriveController`  
**Ziel:** Das Wiederverbinden einer bereits eingerichteten SMOOV-Anlage verstehen und einen unnötigen Pairing-/Schlüsselwiederherstellungsablauf der App verhindern.

---

## 1. Ausgangslage und reproduziertes Verhalten

Der Nutzer hat das Verhalten mit der originalen Alber-SMOOV-Fernbedienung praktisch überprüft:

- **Kaltstart:** SMOOV einschalten, anschließend die bereits bekannte Originalfernbedienung einschalten. Die Fernbedienung blinkt kurz zweimal blau; danach kommt die Verbindung zustande.
- **Kein akustisches Pairing-Signal** während dieses normalen Wiederverbindens.
- **Standby:** SMOOV befindet sich im Standby. Die bereits bekannte Fernbedienung wird erneut eingeschaltet. Die Verbindung kommt direkt zustande, ebenfalls ohne Piepen und ohne erkennbaren neuen Pairing-Vorgang.
- Die Geräte waren zuvor bereits miteinander eingerichtet.

Das gewünschte Verhalten der App ist entsprechend: Eine einmal eingerichtete Anlage soll nach Standby, nach einem Neustart des SMOOV und nach einem Neustart des Smartphones mit den gespeicherten Identitäten/Schlüsseln wieder verbunden werden. Eine erneute Schlüsselübertragung oder Neueinrichtung soll nicht routinemäßig stattfinden.

**Wichtig:** Die Beobachtung belegt das Verhalten der Originalfernbedienung, aber noch nicht die exakten internen Protokollschritte. Das zweimalige blaue Blinken ist beobachtet; seine genaue Protokollbedeutung ist noch unbekannt.

## 2. Beobachtetes Problem der App

Beim Wiederverbinden über die App tritt nach einer Verzögerung ein Timeout auf. Danach beginnt der SMOOV hörbar zu piepen bzw. zeigt einen Zustand, der wie ein Pairing-Modus wirkt.

Vor der Umsetzung hatte die bisherige Codeanalyse folgenden möglichen Ablauf:

1. Die App verbindet sich mit der Power Unit (PU).
2. Danach wird automatisch ein Control-Unit-Probe gestartet.
3. Der Probe wartet bis zu 10 Sekunden auf eine passende Antwort.
4. Bei einem Antwort-Timeout wird `onControlProbeResponseTimeout()` ausgelöst.
5. Die Activity trennt die Verbindung und startet einen Wiederverbindungsversuch.
6. Im damaligen Recovery-Pfad wurde `restoreStoredControlUnitKey()` aufgerufen.
7. Diese Methode überträgt den bereits gespeicherten Control-Unit-Key erneut über die verschlüsselte PU-Verbindung.

Relevante Stellen im aktuellen Code (Pfade/Zeilen können sich ändern):

- `androidApp/app/src/main/java/com/wheelchairdrivecontroller/MainActivity.kt`
  - `startAutomaticControlIfReady()`
  - `onControlProbeResponseTimeout()`
  - Recovery-Flag `recoveryAttempted`; der vorherige Restore-Flag-Pfad wurde entfernt
- `androidApp/app/src/main/java/com/wheelchairdrivecontroller/ble/SmoovBleController.java`
  - `startControlEndpointProbe()` bzw. Probe-Aufbau
  - `startControlProbeTimeout()`
  - `failControlProbe()` / `finishControlProbe()`
  - `restoreStoredControlUnitKey()`
  - `sendControlUnitKey(..., fromStore)`

Besonders auffällig: `restoreStoredControlUnitKey()` ruft `sendControlUnitKey(controlProbeKey, true)` auf. `sendControlUnitKey()` setzt `pairingPhase = CONTROL_UNIT_PAIRING` und sendet ein Telegramm zur Übertragung des CU-Verschlüsselungsschlüssels.

Das ist ein **konkreter Verdacht**, aber noch kein Beweis, dass genau diese Übertragung das Piepen auslöst. Die Wireshark-Aufzeichnungen sollen den Zusammenhang bestätigen oder widerlegen.

## 3. Wichtige technische Unterscheidungen

Bitte diese Begriffe nicht vermischen:

1. **BLE-Verbindungsaufbau:** Neue GATT-Verbindung nach Einschalten oder Verbindungsverlust.
2. **BLE-Bonding / Bluetooth-Pairing:** Betriebssystemseitige Kopplung, falls vom Gerät verwendet.
3. **Anwendungsseitige SMOOV-Authentifizierung:** Authentifizierung über die im SMOOV-Protokoll verwendeten Schlüssel.
4. **Ersteinrichtung / Schlüsselübertragung:** Übertragung oder Registrierung eines PU-/CU-Schlüssels.
5. **Wiederaufnahme einer bestehenden Vertrauensbeziehung:** Erneute Verbindung mit bereits gespeicherten Schlüsseln, ohne diese erneut zu übertragen.

Eine neue BLE-Verbindung kann erforderlich sein, ohne dass ein neues Pairing oder eine erneute Schlüsselregistrierung erforderlich ist.

Die App besitzt bereits einen persistenten `SmoovKeyStore` für Geräteadressen und Schlüssel. Zu untersuchen ist, ob der normale Reconnect diese gespeicherten Daten korrekt verwendet oder unnötig in den Ersteinrichtungs-/Recovery-Pfad wechselt.

## 4. Auftrag an die Protokollanalyse-KI

Untersuche die lokal vorhandenen Wireshark-Aufzeichnungen und sonstigen Protokolldaten systematisch. Die Originalfernbedienungs-Aufzeichnungen liegen lokal auf dem Entwicklungsrechner und sind nicht Bestandteil dieses GitHub-Repositories.

### A. Aufzeichnungen zunächst inventarisieren

- Liste alle vorhandenen Capture-Dateien und Logs auf.
- Ermittle, welche Aufzeichnung zu welchem Szenario gehört.
- Suche nach Aufzeichnungen der Ersteinrichtung/Pairing-Schritte, des normalen Einschaltens, des Standby-Aufweckens und des Wiederverbindens.
- Wenn die Zuordnung unklar ist, kennzeichne sie als unbekannt. Keine Szenarien erfinden.
- Arbeite bevorzugt mit Zeitstempeln, Richtung, Quell-/Zieladresse, BLE-Handle/Characteristic, Paketlänge und dekodiertem Payload.

### B. Referenzablauf der Originalfernbedienung rekonstruieren

Untersuche mindestens diese Szenarien, sofern entsprechende Captures vorhanden sind:

1. Bereits gekoppelte Originalfernbedienung nach einem vollständigen Neustart des SMOOV einschalten.
2. Bereits gekoppelte Originalfernbedienung nach Standby einschalten.
3. Falls vorhanden: erstmalige Einrichtung bzw. echtes Pairing der Originalfernbedienung.
4. Falls vorhanden: erneute Verbindung nach Bluetooth-Unterbrechung oder Neustart der Fernbedienung.

Erstelle für jedes Szenario eine chronologische Sequenz:

- Advertising / Scan / Geräteerkennung
- Connect / Disconnect
- GATT Service Discovery
- Characteristic- und Descriptor-Erkennung
- CCCD-/Notification-Aktivierung
- MTU-Aushandlung
- erste ein- und ausgehende Anwendungs-Telegramme
- Authentifizierungs- bzw. Challenge/Response-Schritte
- Schlüsselübertragungen oder Schlüsselregistrierungen
- ACKs, Statusmeldungen und Wiederholungen
- Zeitpunkt, ab dem die Verbindung tatsächlich nutzbar ist

Kennzeichne ausdrücklich, welche Schritte nur beim erstmaligen Pairing auftreten und welche bei jedem normalen Reconnect wiederkehren.

### C. Originalfernbedienung und App vergleichen

Vergleiche die Sequenzen der Originalfernbedienung mit den App-Captures, sofern App-Captures vorhanden sind.

Suche insbesondere nach:

- einem Telegramm zur Übertragung des Control-Unit-Keys (CU-Key),
- einem erneuten Schreiben/Registrieren des bereits bekannten Schlüssels,
- einem Pairing-Start- oder Pairing-Status-Telegramm,
- einem Probe-Telegramm, auf das die Originalfernbedienung nicht wartet oder das sie anders beantwortet,
- fehlenden oder falsch korrelierten Antworten/ACKs,
- falscher Telegramm-ID, falscher Reihenfolge oder falscher Verschlüsselung,
- falscher Geräteadresse bzw. falscher Zuordnung von PU und CU,
- unnötigen Disconnects und erneutem GATT-Aufbau,
- Zeitüberschreitungen, die durch zu frühes Senden, falsche Reihenfolge oder fehlende Notifications entstehen.

Prüfe, ob die App beim normalen Reconnect einen Ablauf ausführt, der in der Originalfernbedienung ausschließlich während der Ersteinrichtung vorkommt.

### D. Schlüssel- und Authentifizierungsablauf untersuchen

- Ermittle anhand der Protokolldaten, ob beim normalen Reconnect bereits gespeicherte Schlüssel verwendet werden.
- Prüfe, ob eine Challenge/Response-Authentifizierung stattfindet und wie sie sich von der erstmaligen Schlüsselübertragung unterscheidet.
- Unterscheide das PU-Key-Verfahren vom CU-Key-Verfahren.
- Prüfe, ob die App nach einem Timeout fälschlich annimmt, der CU-Key sei verloren oder müsse erneut übertragen werden.
- Prüfe, ob ein Probe-Timeout lediglich bedeutet, dass eine bestimmte Antwort nicht rechtzeitig empfangen wurde.
- Stelle keine Behauptungen über Schlüsselwerte oder Verschlüsselungsverfahren auf, wenn die Daten das nicht belegen.

**Sicherheit und Datenschutz:** Gib keine vollständigen geheimen Schlüssel, QR-Inhalte, Tokens oder sonstige Zugangsdaten im Bericht aus. Verwende Fingerprints oder gekürzte Kennungen, wenn eine Zuordnung notwendig ist. Original-Captures und Rohdaten nicht verändern.

### E. Zeitverhalten untersuchen

Erstelle eine Timeline mit relativen Zeitabständen:

- Zeit vom Einschalten bis zum ersten BLE-Connect
- Zeit vom Connect bis zur GATT-Bereitschaft
- Zeit bis zur ersten gültigen Anwendungsantwort
- Dauer jedes Timeouts
- Zeit bis zur erfolgreichen Steuerbereitschaft
- zusätzliche Zeit durch Disconnect/Reconnect und Schlüsselübertragung

Ermittle, ob der beobachtete App-Verzug durch den 10-Sekunden-Probe-Timeout, weitere Timeouts oder wiederholte Verbindungsversuche erklärbar ist.

### F. Konkrete Codepfade gegen die Capture-Ergebnisse prüfen

Lies den aktuellen Repository-Code und verfolge den vollständigen Ablauf vom App-Start bzw. Reconnect bis zur Steuerbereitschaft.

Prüfe insbesondere:

- Wann wird `controlProbeKey` geladen und verwendet?
- Wann wird `startControlEndpointProbe()` aufgerufen?
- Welche Antwort erwartet der Probe genau?
- Was passiert bei CCCD-, MTU-, Write- und Response-Timeouts?
- Wann wird `onControlProbeResponseTimeout()` ausgelöst?
- Warum wird danach `restoreControlKey` aktiviert?
- Unter welchen Bedingungen sendet `restoreStoredControlUnitKey()` den Schlüssel erneut?
- Was bewirken `controlUnitKeyPending`, `controlUnitKeyAccepted` und `pendingControlUnitKeyFromStore`?
- Welche Funktion startet anschließend die Control-Unit-Session?
- Gibt es einen regulären Reconnect-Pfad, der nur gespeicherte Schlüssel verwendet und keine Schlüsselübertragung ausführt?

Verifiziere die tatsächlichen Methoden und Aufrufstellen im aktuellen Code. Verlasse dich nicht allein auf diese Beschreibung oder auf eventuell veraltete Zeilennummern.

## 5. Erwartetes Ergebnis der Analyse

Liefere einen strukturierten Bericht mit:

1. **Kurzfazit:** Was ist wahrscheinlich die Ursache der Verzögerung und des Piepsens?
2. **Referenzablauf:** Exakte, belegte Sequenz der Originalfernbedienung beim normalen Reconnect.
3. **Ersteinrichtung vs. Reconnect:** Tabelle der Telegramme/Schritte, die nur beim Pairing bzw. bei jeder Wiederverbindung auftreten.
4. **App-Ablauf:** Tatsächliche Sequenz und relevante Codepfade.
5. **Abweichungen:** Jede Abweichung zwischen Originalfernbedienung und App mit Capture-Zeitstempel und Codebeleg.
6. **Timeout-Ursache:** Welches konkrete Telegramm oder ACK fehlt, falls erkennbar?
7. **Schlüsselübertragung:** Beleg, ob die App einen vorhandenen CU-Key unnötig erneut überträgt.
8. **Änderungsvorschlag:** Minimaler, risikoarmer Vorschlag für den normalen Reconnect.
9. **Offene Fragen:** Was lässt sich aus den Captures nicht sicher ableiten?
10. **Testplan:** Wie Kaltstart, Standby, Smartphone-Neustart, Bluetooth-Ausfall und echte Neueinrichtung getrennt getestet werden sollen.

Jede wichtige Aussage muss auf konkrete Pakete, Zeitstempel, Frame-Nummern oder Code-Stellen verweisen. Wenn ein Capture fehlt oder verschlüsselte Payloads nicht dekodierbar sind, sage das ausdrücklich.

## 6. Leitplanken für die Analyse und spätere Implementierung

- **Noch keinen Code ändern.** Zuerst nur analysieren und einen Änderungsvorschlag liefern.
- Keine Protokollschritte entfernen, nur weil sie langsam wirken. Erst anhand der Originalfernbedienung belegen, ob sie beim normalen Reconnect entfallen.
- Keine Schlüsselübertragung erneut auslösen, nur weil ein einzelner Probe keine Antwort erhält.
- Ein Timeout ist zunächst ein Kommunikationsfehler, kein Beweis für verlorenes Pairing.
- Ersteinrichtung und Wiederverbindung müssen als getrennte Zustandsabläufe behandelt werden.
- Vorhandene BLE-/GATT-Architektur und Controller-Instanz beibehalten. Keine parallele BLE-Implementierung einführen.
- Keine Sicherheitsprüfungen, Authentifizierung oder ACK-Prüfungen umgehen.
- Steuerbefehle dürfen erst freigegeben werden, wenn die bestehende Authentifizierung und der reguläre Bereitschaftszustand nachweislich erreicht sind.
- Ein fehlgeschlagener Reconnect muss sicher fehlschlagen. Keine automatische Wiederherstellung einer vorherigen Geschwindigkeit.
- Die bestehende SMOOV-eigene Abschaltung bei BLE-Verbindungsverlust ist von diesem App-seitigen Reconnect-Problem getrennt zu betrachten.

## 7. Arbeitshypothese (zu bestätigen oder zu widerlegen)

Die App könnte beim normalen Wiederverbinden zunächst einen speziellen Control-Unit-Probe ausführen. Wenn dessen erwartete Antwort ausbleibt, interpretiert die Recovery-Logik das fälschlich als Anlass, den bereits gespeicherten CU-Key erneut an die Power Unit zu übertragen. Diese Schlüsselübertragung setzt im Code den Pairing-Status und könnte den beobachteten akustischen Pairing-Modus auslösen.

Die eigentliche Ursache könnte aber auch früher liegen: falsche GATT-Reihenfolge, Notification-/CCCD-Problem, falsches Probe-Telegramm, nicht passende Antwortkorrelation oder ein Unterschied zwischen dem Kommunikationsweg der Originalfernbedienung und dem der App.

**Diese Hypothese darf nicht als Ergebnis ausgegeben werden, bevor die Wireshark-Daten sie belegen.**

---

# Ergebnis der durchgefuehrten Analyse

## Umsetzungsstatus

**Umgesetzt:** Der normale 32-Probe-Timeout in `MainActivity` startet keinen gespeicherten CU-Key-Restore mehr. Beim ersten Timeout wird die bestehende normale Reconnect-Verbindung erneut versucht; beim zweiten Timeout endet die Wiederherstellung sicher über `stopFailedRecovery()`. Die Ersteinrichtung behält den separaten QR-/Key-Übertragungspfad.

## 1. Kurzfazit

Die Arbeitshypothese ist aus Sicht des aktuellen Codes plausibel, aber aus den vorhandenen Captures **nicht eindeutig belegt**:

- Der normale Reconnect der Originalfernbedienung enthält einen Probe-Traffic auf `SID=0x18/PID=0x11`, gefolgt von einer korrelierten `SID=0x18/PID=0x12`-Antwort und einem `SID=0x18/PID=0xFF`-ACK.
- In der vorhandenen Eigenbau-App-Capture wurde keine `SID=0x18`-Übertragung rekonstruiert. Die 736 entschlüsselten Frames enthalten `SID=0x01`, `0x05`, `0x08`, `0x7F` und `0x0A`, aber keinen belegten Key-Write `SID=0x18/PID=0x10`.
- Vor der Umsetzung führte der normale 32-Probe-Timeout in `MainActivity` über `restoreControlKey` zur erneuten Übertragung des gespeicherten CU-Key. Dieser Pfad wurde aus dem normalen Reconnect entfernt.
- Eine echte Piepton-Ursache ist in den Captures nicht direkt zugeordnet. Ein 10-s-Probe-Timeout plus anschliessender Key-Write ist im Code belegt, aber der Capture-Nachweis, dass dieser Write das beobachtete Piepen ausloest, fehlt.

## 2. Capture-Inventar

Vorhanden sind 16 PCAPNG-Dateien in [data/wireshartk/](/volume3/projects/smoov/data/wireshartk/) sowie [data/btsnoop_hci.log](/volume3/projects/smoov/data/btsnoop_hci.log).

Die relevanten Zuordnungen sind:

| Datei | Zuordnung | Ergebnis |
|---|---|---|
| `1311smoov_neukopplung_mit fernbedinenung und gas geben.pcapng` | Originalfernbedienung, laut Projekthistorie | Normaler Probe/Session-Verkehr; 94 Frames in der einfachen Wireshark-Auswertung |
| `1311smoov_neukopplung_eigenerApp_fehler_am_ende.pcapng` | Eigenbau-App, laut Dateiname | 736 rekonstruierte SPP-Frames, 2 Verbindungen, 52,265 s Capture-Spanne, letzter ATT-Zeitpunkt 77,925 s relativ zur größten Verbindung; kein `SID=0x18` in der Reassembly |
| `smoov_richtige_pairingpcapng.pcapng` | Pairing, laut Dateiname | Mehrere `18/11`-Probe-Writes in drei Verbindungsphasen; die Capture-Belegung allein weist kein klares normales Reconnect ab |
| `stop/3x_connect_standby.pcapng` | Wiederverbindung/Standby | 211 AES-Frames; mehrere Initialisierungen sichtbar, ohne eindeutige Key-Transfer-Sequenz |
| `btsnoop_hci.log` | Original-App/SPP | 1576 AES-SPP-Frames; kein sicherer Nachweis, dass dieser Verkehr der App-GATT-Sitzung entsprach |

Zwei weitere Aufnahmen enthalten laut bestehendem Mapping keine rekonstruierten Datenverbindungen. Fehlende Extraktion beweist nicht fehlenden Funkverkehr.

## 3. Referenzablauf der Originalfernbedienung

Für die originale Reconnect-Capture `1311smoov_neukopplung_mit fernbedinenung und gas geben.pcapng` wurde mit der aktuellen lokalen AES-Reassembly rekonstruiert:

1. Mehrere GATT-Verbindungen werden erkannt.
2. Bei der größten für diese Aufnahme ausgewerteten Verbindung ist 0,900 s nach Capture-Relativzeit die MTU-Anfrage `92` sichtbar.
3. Das Device antwortet mit MTU `160`.
4. Bei 1,050 s wird `TID=0x80, SRC=0x04, DST=0x00, SID=0x18, PID=0x11` mit dem CU-Key verschlüsselt gesendet.
5. Bei 1,125 s folgt der GATT-Write-Callback; eine 32-Antwort ist in dieser Auswertung nicht rekonstruiert.
6. Weitere Verbindungssequenzen zeigen dieselbe Probe mit neuen TIDs (`0x80` bzw. `0x81`).

In einer anderen Reconnect-/Session-Capture, die denselben Header nutzt, ist zusätzlich belegt:

| Relative Zeit | Ereignis |
|---|---|
| 36,366 s | `18/11`-Probe `TID=0x80` |
| 36,421 s | MTU/Framing ist bereits vorbereitet |
| 37,121 s | `18/11`-Probe `TID=0x80` |
| 37,197 s | `18/12`-Antwort mit 16 Nutzdatenbytes |
| 37,271 s | `18/FF`-ACK mit 1 Nutzdatenbyte |

Das ist ein belegter normaler Fernbedienungs-Reconnect-Probe. Die vorhandenen Daten belegen keinen erneuten `18/10`-CU-Key-Write für diesen Ablauf.

## 4. Ersteinrichtung vs. normaler Reconnect

| Schritt | Ersteinrichtung | Normaler Reconnect |
|---|---|---|
| BLE-Connect/GATT | Ja | Ja |
| Service-/Characteristic-Erkennung | Ja | Ja |
| CCCD und Notifications | Voraussichtlich je Sitzung | Voraussichtlich je GATT-Sitzung |
| MTU-Aushandlung | Ja | Ja |
| `SID=0x18/PID=0x11`-Probe | Laut vorhandenen Pairing-Captures | Belegt in Reconnect-Captures |
| `SID=0x18/PID=0x12`-Antwort | Nicht klar in jedem Capture | Belegt |
| `SID=0x18/PID=0xFF`-ACK | Nicht separat belegt | Belegt |
| `SID=0x18/PID=0x10`-Key-Write | Im Code Teil der Ersteinrichtung; belegt in HCI/SPP-Evidenz | In Original-Reconnect-Captures nicht gefunden |
| Neudeklarierung/QR-Einrichtung | Nur Ersteinrichtung | Nicht nachgewiesen |

Die Tabelle unterscheidet Belege von Code-Hypothesen. Ein fehlender Header in einer rekonstruierten Capture ist kein Beweis gegen einen einzelnen verschlüsselten oder nicht rekonstruierten ATT-Frame.

## 5. Tatsächlicher App-Ablauf

Der normale App-Pfad ist:

1. Beim Entsperren lädt `MainActivity` die gespeicherte PU-/CU-Verbindung und setzt `storedSetupReady`, wenn beide Schlüssel und die gespeicherte CU-Adresse vorhanden sind: [MainActivity.kt](/volume3/projects/smoov/androidApp/app/src/main/java/com/wheelchairdrivecontroller/MainActivity.kt:842).
2. `connectPowerUnit()` lädt den gespeicherten CU-Key und PU-Key sowie die CU-Adresse. Bei `freshSetup=true` werden beide nicht geladen: [SmoovBleController.java](/volume3/projects/smoov/androidApp/app/src/main/java/com/wheelchairdrivecontroller/ble/SmoovBleController.java:700).
3. Nach AES-Bereitschaft wird die 32-Endpunkt-GATT-Verbindung geöffnet und der automatische 32-Probe gestartet: [SmoovBleController.java](/volume3/projects/smoov/androidApp/app/src/main/java/com/wheelchairdrivecontroller/ble/SmoovBleController.java:830).
4. `startControlEndpointProbe()` aktiviert Notifications, fordert MTU `92` und sendet danach den Probe-Frame `TID=0x80, SID=0x18, PID=0x11`: [SmoovBleController.java](/volume3/projects/smoov/androidApp/app/src/main/java/com/wheelchairdrivecontroller/ble/SmoovBleController.java:866), [SmoovBleController.java](/volume3/projects/smoov/androidApp/app/src/main/java/com/wheelchairdrivecontroller/ble/SmoovBleController.java:893), [SmoovPacketBuilder.java](/volume3/projects/smoov/androidApp/app/src/main/java/com/wheelchairdrivecontroller/crypto/SmoovPacketBuilder.java:206).
5. Nach erfolgreichem Probe-Write wechselt der Zustand nach `WAIT_RESPONSE` und ein 10-s-Timeout wird gestartet: [SmoovBleController.java](/volume3/projects/smoov/androidApp/app/src/main/java/com/wheelchairdrivecontroller/ble/SmoovBleController.java:2602), [SmoovBleController.java](/volume3/projects/smoov/androidApp/app/src/main/java/com/wheelchairdrivecontroller/ble/SmoovBleController.java:1028).
6. Nur für `WAIT_RESPONSE` ruft der Timeout `onControlProbeResponseTimeout()` auf: [SmoovBleController.java](/volume3/projects/smoov/androidApp/app/src/main/java/com/wheelchairdrivecontroller/ble/SmoovBleController.java:1031).
7. Beim ersten `onControlProbeResponseTimeout()` trennt `MainActivity` und startet einen normalen Reconnect: [MainActivity.kt](/volume3/projects/smoov/androidApp/app/src/main/java/com/wheelchairdrivecontroller/MainActivity.kt:1158).
8. Beim zweiten Timeout endet der Recovery sicher über `stopFailedRecovery()`; es wird keine gespeicherte CU-Key-Übertragung ausgelöst.
9. Nach erfolgreicher neuer 32-Verbindung startet `startAutomaticControlIfReady()` die normale Control-Unit-Sitzung.
10. `restoreStoredControlUnitKey()` bleibt als bestehende Controller-Methode vorhanden, wird aber nicht mehr vom normalen Reconnect-Pfad aufgerufen.

## 6. Abweichungen und konkrete Timeout-Ursache

Das 10-s-Timeout `WAIT_RESPONSE` bezeichnet weiterhin einen fehlenden Anwendungsantwort-ACK oder Kommunikationsfehler. Der erste Timeout führt jetzt nur zu einem normalen Reconnect. Ein zweiter Timeout beendet den Recovery-Pfad sicher.

Die vorhandene App-Capture enthält keinen 18/10-Key-Write. Der neue Unit-Test in [MainActivityDiagnosticsTest.java](/volume3/projects/smoov/androidApp/app/src/test/java/com/wheelchairdrivecontroller/MainActivityDiagnosticsTest.java:1462) prüft, dass auch zwei aufeinanderfolgende Probe-Timeouts keinen `restoreStoredControlUnitKey()`-Aufruf auslösen.

## 7. Beleg zur erneuten Schlüsselübertragung

Der Beleg ist zweigeteilt:

- **Vorheriger Codebeleg:** Definitiv. Der alte normale 32-Probe-Timeout aktivierte `restoreStoredControlUnitKey()` und übergab den vorhandenen CU-Key über `18/10` erneut.
- **Umgesetzter Stand:** Der normale Reconnect-Pfad ruft diese Methode nicht mehr auf.
- **Capturebeleg:** Nicht eindeutig. Die 736-Frame-App-Capture hat keinen rekonstruierten `SID=0x18/PID=0x10`. In der Original-Remote-Reconnect-Capture wurde ebenfalls kein solcher Key-Write gefunden.
- **Zuordnungsgrenze:** Die App-Capture beginnt in der vorhandenen Reassembly mit laufender Polling-Sitzung. Ein früherer 18/10-/18/11-Ablauf kann am Capture-Anfang oder durch ein Rekonstruktionsloch fehlen.

## 8. Umgesetzter minimaler, risikoarmer Änderungspfad

1. Beim normalen Reconnect wird ein gespeicherter `controlProbeKey` nur geladen, nicht automatisch über `18/10` erneut übertragen.
2. `onControlProbeResponseTimeout()` unterscheidet neues Setup weiterhin vom bestehenden Setup. Bestehende Verbindungen werden normal reconnectet.
3. Ein gespeicherter CU-Key wird nicht nach einem Kommunikations-/ACK-Timeout wieder übertragen.
4. `controlProbeResponseTimeout` wird nicht als verlorenes Pairing behandelt.
5. Der bestehende 32-Probe und seine Korrelation bleiben unverändert.
6. Beim zweiten Timeout stoppt `stopFailedRecovery()` den Reconnect-Pfad ohne automatische Geschwindigkeitswiederherstellung.

## 9. Offene Fragen

- Welche konkrete `SID=0x18/PID=0x12`-Payload und TID-Korrelation ist in allen normalen Reconnect-Phasen erwartbar?
- War der 32-Probe bei der App-Capture überhaupt versendet und fehlt nur in der Rekonstruktion?
- Enthalten die fehlenden Rohdaten einen `18/10`-Write oder einen korrelierten Fehler-ACK?
- Ist das beobachtete Piepen durch `18/10`, durch einen fehlgeschlagenen 32-Probe oder durch einen anderen Pairing-Status ausgelöst?
- Wie reagiert der Antrieb auf einen erneut gesendeten gespeicherten CU-Key mit denselben Daten?

## 10. Testplan

- **Kaltstart Originalfernbedienung:** Neues Capture mit Zeitstempel, MTU, CCCD, `18/11`, `18/12`, `18/FF` und ohne `18/10`.
- **Standby Originalfernbedienung:** Capture vom Standby-Aufwachen, getrennt vom Einschalt-Reconnect.
- **Smartphone-Neustart App:** Erst PU-Verbindung, dann gespeicherten CU-Key laden; prüfen, ob `18/10` wirklich nicht gesendet wird.
- **Bluetooth-Ausfall App:** Reconnect nach Trennung ohne timeoutbehaftete Pairing-Ereignisse.
- **App 32-Probe-Timeout:** Gezielt mit 10-s-Zeitachse Capture aufnehmen und prüfen, ob der Timeout in `18/10`, neuen Disconnect oder Reconnect mündet.
- **Echte Neueinrichtung:** Separates Capture mit QR-Scan und erstem `18/10`-Write; dieses Szenario darf nicht mit normalem Reconnect vermischt werden.
- **Sicherheitsmessung:** Nur gesicherter Werkstattaufbau, Geräte- und Antriebstaster erreichbar; keine unbeobachteten Fahr-/Abschaltbefehle.
