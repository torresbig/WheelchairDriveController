# Analyse: SMOOV-Reconnect und erneutes Pairing

**Status:** Analyseauftrag / noch keine Codeänderung  
**Repository:** `torresbig/WheelchairDriveController`  
**Ziel:** Das Wiederverbinden einer bereits eingerichteten SMOOV-Anlage verstehen und den unnötigen Pairing-/Schlüsselwiederherstellungsablauf der App identifizieren.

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

Die bisherige Codeanalyse hat folgenden möglichen Ablauf gefunden:

1. Die App verbindet sich mit der Power Unit (PU).
2. Danach wird automatisch ein Control-Unit-Probe gestartet.
3. Der Probe wartet bis zu 10 Sekunden auf eine passende Antwort.
4. Bei einem Antwort-Timeout wird `onControlProbeResponseTimeout()` ausgelöst.
5. Die Activity trennt die Verbindung und startet einen Wiederverbindungsversuch.
6. Im Recovery-Pfad wird `restoreStoredControlUnitKey()` aufgerufen.
7. Diese Methode überträgt den bereits gespeicherten Control-Unit-Key erneut über die verschlüsselte PU-Verbindung.

Relevante Stellen im aktuellen Code (Pfade/Zeilen können sich ändern):

- `androidApp/app/src/main/java/com/wheelchairdrivecontroller/MainActivity.kt`
  - `startAutomaticControlIfReady()`
  - `onControlProbeResponseTimeout()`
  - Recovery-Flags `restoreControlKey` und `recoveryAttempted`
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
