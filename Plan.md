# Feature- und Erweiterungsplanung – WheelchairDriveController

> **Zweck:** Diese Datei beschreibt zukünftige Funktionen und technische Erweiterungen der Android-App. Sie ist eine eigenständige Feature-Roadmap und ergänzt keine bestehende Design- oder UI-Planung.
>
> **Arbeitsmodus:** Zunächst planen und technisch prüfen. Noch keine der nachfolgenden Funktionen gilt durch diese Datei als implementiert oder freigegeben.
>
> **Projekt:** WheelchairDriveController – experimentelle Android-App zur Steuerung eines Alber SMOOV One über Bluetooth Low Energy (BLE/GATT).

---

## 1. Verbindliche Projektgrundlagen

### 1.1 Bekannte Architektur aus dem aktuellen Repository

Die Planung muss auf der vorhandenen Implementierung aufbauen und darf keine parallele BLE- oder Steuerungsarchitektur einführen.

Bekannte Komponenten:

| Komponente | Aktuelle Verantwortung | Relevanz für Erweiterungen |
|---|---|---|
| `MainActivity.kt` | Cockpit, Setup-Assistent, Einstellungen, Navigation und UI-Callbacks | Steuerungsoberfläche, Display-Verhalten, Sprach- und Tastenbedienung, GPS-Anzeige |
| `SmoovBleController.java` | BLE/GATT, verschlüsselte Sessions, Schreibwarteschlange, Pairing und Reconnect | Bestehende SMOOV-Daten und Steuerbefehle weiterverwenden |
| `SmoovControlUnitSession.java` | CU-Session, Initialisierung, Polling und Bestätigungen | Datenverfügbarkeit und Bestätigung von Befehlen prüfen |
| `SmoovSignalService.kt` | Bereits vorhandener Foreground Service für experimentelle Signalüberwachung und Wiederverbindungsverhalten | Bestehende Service-Architektur prüfen; nicht ungeprüft einen zweiten BLE-Service aufbauen |
| `SmoovKeyStore.java` | Verschlüsselte Speicherung von Geräteadressen, Schlüsseln und Profilen | Keine Fahrten- oder Standortdaten unüberlegt in den Geräteschlüsselspeicher aufnehmen |

**Referenz-Dokumente für Implementierungsdetails:**

| Dokument | Zweck |
|---|---|
| [PROTOCOL.md](PROTOCOL.md) | BLE-Protokoll, SIDs/PIDs, Byte-Layouts, Original-App-Referenzen |
| [speedOptionPlan.md](speedOptionPlan.md) | **Speed-Option A/B (6↔10 km/h Flag + DriveModeParams bis 20 km/h)** – vollständige Implementierungsspezifikation: PacketBuilder-Methoden, Controller-API, Response-Handling, StatusCallback-Erweiterungen, UI-Kotlin, Test-Checkliste, Byte-Layouts |

Weitere bestätigte Projektmerkmale:

- Android-App mit Kotlin und Java.
- `minSdk 23`, aktuell `targetSdk 34` und `compileSdk 34`.
- BLE-Kommunikation über GATT.
- Der Controller stellt bereits Callbacks für Akkustände von Power Unit (PU) und Control Unit (CU), Geschwindigkeitswerte sowie aktuelle Geräte-/Profilwerte bereit.
- Die Cockpit-Geschwindigkeit wird bereits aus SMOOV-Daten gespeist.
- Der Akku wird in der aktuellen Activity regelmäßig abgefragt.
- Ein Foreground Service mit Typ `connectedDevice` existiert bereits für die experimentelle Signalüberwachung.

**Vor jeder Implementierung:** Aktuellen Quellcode, Ressourcen, Berechtigungen, Callback-Semantik und Tests erneut prüfen. Die obige Übersicht ist ein Architektur-Einstieg, keine vollständige Codeanalyse.

### 1.2 Sicherheitsgrundsätze – gelten für alle Features

Diese App ist experimentell und nicht sicherheitszertifiziert. Der vorhandene Kurzstopp ist ausdrücklich **kein Not-Aus**. Kein neues Feature darf den Eindruck erwecken, die App sei ein zertifiziertes Sicherheits- oder Notfallsystem.

Verbindliche Leitlinien:

1. **P0-Sicherheitsinterlock: Display aus oder Gerät gesperrt bedeutet sofortige Stopp-Anforderung.** Wird während aktiver Steuerung erkannt, dass das Display ausgeschaltet oder das Gerät gesperrt ist, muss die App unverzüglich die vorhandene Stopp-Aktion anfordern und sämtliche weiteren Fahr-/Geschwindigkeitsbefehle sperren.
2. Der Display-/Sperrzustand muss zentral und unabhängig von der sichtbaren Activity überwacht werden, soweit Android dies im zulässigen Service-Lifecycle ermöglicht.
3. Nach Display-Aus oder Sperrung darf kein Fahrbefehl mehr angenommen oder gesendet werden – ausdrücklich auch nicht über Sprachsteuerung, Lautstärketasten, verzögerte UI-Callbacks oder bereits wartende Befehle. Nur die einmalige Stopp-Anforderung und technisch notwendige Status-/Verbindungsüberwachung bleiben zulässig.
4. Die Steuerung darf erst wieder freigegeben werden, wenn das Gerät entsperrt und das Display interaktiv/eingeschaltet ist, die BLE-Verbindung und der Controllerzustand gültig sind und der Nutzer die Steuerung bewusst erneut freigibt (Re-Arm).
5. Sprachsteuerung, GPS, Karten, Fahrtenbuch und Komfortfunktionen dürfen die Stopp-Anforderung nicht blockieren oder verzögern.
6. Neue Hintergrundaufgaben dürfen keine BLE-Schreibwarteschlange blockieren und keine zeitkritischen Steuerbefehle verzögern.
7. Bei unklarem Verbindungs-, Geräte- oder Bewegungsstatus keine automatischen Fahr- oder Geschwindigkeitsbefehle auslösen.
8. Keine autonome Fahrt und keine automatische Navigation durch Ansteuerung des Motors implementieren.
9. Ein fehlgeschlagener, nicht bestätigter oder verspäteter Stopp darf niemals als erfolgreicher Stopp dargestellt werden.
10. Keine sicherheitsrelevante Funktion allein auf GPS, RSSI, Spracherkennung oder Android-Hintergrundverhalten stützen.
11. Neue Funktionen müssen einzeln deaktivierbar sein, soweit dies fachlich sinnvoll ist – der P0-Sicherheitsinterlock darf nicht durch eine Nutzereinstellung abschaltbar sein.
12. Gerätegeheimnisse, QR-Inhalte, Schlüssel, MAC-Adressen und sensible Rohdaten dürfen nicht in Logs oder öffentlichen Dokumentationen landen.

**Wichtige technische Einordnung zum Verbindungsverlust:** Nach Angabe des Nutzers besitzt der SMOOV einen eigenen automatischen Abschaltschutz: Geht die Bluetooth-Verbindung verloren bzw. wird die Verbindung/Zuordnung (Pairing) getrennt – beispielsweise weil die App beendet wird oder Bluetooth ausfällt –, schaltet der SMOOV automatisch ab und hält an. In diesem Fall ist es nicht erforderlich und auch nicht möglich, noch einen Stopp-Befehl über die bereits verlorene Verbindung zuzustellen. Die konkrete Reaktion des Geräts wird als vorhandene hardwareseitige Schutzfunktion vorausgesetzt und muss bei der praktischen Sicherheitsprüfung am realen Gerät nachvollzogen werden. Der App-seitige Interlock bleibt trotzdem notwendig: Bei Display-Aus oder Gerätesperre muss die App, solange die Verbindung besteht, sofort den regulären Stopp anfordern und alle weiteren Fahrbefehle lokal blockieren. Die App ist weiterhin kein zertifizierter Not-Aus.

**Testgrenze:** Bis zu einer gesonderten, belastbaren Sicherheitsbewertung ausschließlich auf einem gesicherten Werkstattaufbau testen. Niemals mit einer Person im Rollstuhl oder mit am Rollstuhl montiertem Antrieb testen. Physische Abschaltmöglichkeit und Trennmöglichkeit müssen erreichbar sein.

---

## 2. Priorisierung und Ausbaustufen

| Priorität | Bereich | Einordnung |
|---|---|---|
| **P0 – höchste Priorität** | **Display-/Sperrzustands-Interlock: bei Display-Aus oder Gerätesperre Stopp anfordern und alle Fahrbefehle sperren** | **Zwingende Sicherheitsanforderung; vor allen anderen Features** |
| P0 | Manuelle Bedienbarkeit und Sicherheitskonzept | Voraussetzung für alle weiteren Funktionen |
| **P1** | **Dualer Betriebsmodus: Dashboard-only oder Dashboard + App-Steuerung** | **Architekturgrundlage; Fahrtenbuch und Monitoring müssen ohne App-Fahrsteuerung nutzbar sein** |
| P1 | Display während aktiver Fahrt wach halten | Zusätzliche Prävention; ersetzt den P0-Interlock ausdrücklich nicht |
| P1 | Android-Energie- und Hintergrundverhalten / BLE-Stabilität | Grundlage für zuverlässigen Betrieb |
| P1 | Physische Lautstärketasten | Komfortfunktion mit klaren Android-Grenzen |
| P1 | Sprachsteuerung | Optionale zusätzliche Bedienmöglichkeit, sicherheitskritisch zu prüfen |
| P2 | Fahrtenbuch mit SMOOV-Daten und Akkuwerten | Eigenständiges Statistikmodul |
| P2 | Optionales GPS, Streckenaufzeichnung und Geschwindigkeitsvergleich | Erweiterung des Fahrtenbuchs und Cockpits |
| P3 | Wheelmap-/Barrierefreiheitsnavigation | Langfristige Vision, zunächst nur Informationsnavigation |
| P3 | Hinderniskarte und gemeinschaftliche Gefahrenstellen | Langfristige Erweiterung der Kartendaten |

Die Prioritäten sind eine vorgeschlagene Reihenfolge, keine bereits bestätigte Umsetzungsfreigabe. Sicherheits- und API-Prüfungen können die Reihenfolge verändern.

---

## 3. P0-Sicherheitsinterlock: Display-Aus oder Gerätesperre löst Stopp aus

<badge>HÖCHSTE PRIORITÄT – vor allen anderen neuen Features</badge>

**Ziel / verbindliche Produktanforderung:** Während der SMOOV aktiv gesteuert wird, muss das Smartphone-Display eingeschaltet und das Gerät entsperrt sowie bedienbereit sein. Sobald das Display ausgeschaltet wird oder das Smartphone in einen gesperrten Zustand wechselt, muss die App unverzüglich die vorhandene Stopp-Aktion anfordern. Danach sind sämtliche Fahr- und Geschwindigkeitsbefehle gesperrt. Der SMOOV soll dadurch zum Stillstand kommen.

Diese Anforderung gilt unabhängig davon, wodurch der Zustand ausgelöst wird: Power-Taste, automatisches Display-Timeout, manuelle Sperrung oder vergleichbarer Android-Zustandswechsel.

### Verbindliches Sollverhalten

1. **Display wird ausgeschaltet oder Gerät wird gesperrt:**
   - Sofort in einen zentralen Sicherheitszustand `SCREEN_LOCKED_STOPPED` wechseln.
   - Eine Stopp-Anforderung über den bestehenden, geprüften Steuerpfad auslösen.
   - Weitere Fahrbefehle unmittelbar blockieren.
   - Die Stopp-Anforderung hat Vorrang vor allen anderen noch nicht ausgeführten Steuerbefehlen.
2. **Befehle während der Sperre:**
   - Keine Geschwindigkeitsänderung und kein Fahrbefehl darf angenommen oder an BLE weitergegeben werden.
   - Das gilt ausdrücklich auch für Sprachbefehle („Schneller“, „Langsamer“), Lautstärketasten, verzögerte Touch-Callbacks und bereits in Warteschlangen liegende Fahrbefehle.
   - Die Sprachsteuerung darf den Interlock weder umgehen noch überstimmen.
   - Nur die Stopp-Anforderung (einmalig bzw. kontrolliert wiederholt nach definierter Fehlerstrategie) sowie notwendige Status-/Verbindungsüberwachung sind zulässig.
3. **Display wird wieder eingeschaltet und Gerät entsperrt:**
   - Die Steuerung bleibt zunächst gesperrt.
   - Erst wenn Display interaktiv/eingeschaltet, Keyguard aufgehoben, BLE-Verbindung gültig und Controllerzustand plausibel sind, darf die App eine bewusste erneute Freigabe (Re-Arm) durch den Nutzer anbieten.
   - Erst nach expliziter Reaktivierung werden Fahrbefehle wieder zugelassen.
   - Keine automatische Wiederaufnahme der vorherigen Geschwindigkeit oder des vorherigen Fahrzustands.
4. **Fehlerfall:**
   - Besteht die BLE-Verbindung noch, muss die Stopp-Anforderung über den vorhandenen Steuerpfad zugestellt und – soweit das Protokoll es ermöglicht – bestätigt werden.
   - Geht die Verbindung bereits verloren (z. B. App beendet oder Bluetooth ausgeschaltet), greift laut Nutzerangabe der automatische Abschaltschutz des SMOOV: Das Gerät schaltet ab und hält an. In diesem Fall kann und muss die App keinen Stopp-Befehl mehr über BLE senden.
   - Den Verbindungsverlust und die geräteseitige Abschaltung in der App klar unterscheiden. Die App darf eine erfolgreiche BLE-Stopp-Bestätigung nicht vortäuschen; der automatische Halt bei Verbindungsverlust ist eine separate, vom Gerät übernommene Schutzreaktion.

### Technischer Ansatz / Architekturvorgaben

- Display- und Sperrzustand über geeignete Android-Systemsignale und Zustandsabfragen überwachen (z. B. Screen-off/on sowie Keyguard-/Device-locked-Status). Die genaue API-Kombination muss anhand der unterstützten Android-Versionen und der aktuellen Ziel-SDK geprüft werden.
- Überwacher muss im Rahmen der Android-Vorgaben auch dann funktionieren, wenn die Activity nicht sichtbar ist. Prüfen, ob der vorhandene `SmoovSignalService` dafür zuständig sein kann; keine zweite BLE-Verbindung und keinen konkurrierenden Controller erzeugen.
- Einen zentralen, atomar arbeitenden Steuerungs-Gatekeeper/Zustandsautomaten einführen oder die bestehende zentrale Befehlslogik entsprechend erweitern.
- Der Gatekeeper muss vor dem Einreihen und unmittelbar vor dem tatsächlichen BLE-Schreibvorgang prüfen, ob Fahrbefehle erlaubt sind. Bereits wartende Fahrbefehle beim Eintritt in den Sperrzustand verwerfen/invalidieren.
- Die Stopp-Anforderung muss im vorhandenen BLE-Controller-/Session-Pfad priorisiert werden. Vorhandene Queue- und Acknowledgement-Semantik analysieren; keine parallelen GATT-Schreibzugriffe einführen.
- Race Conditions zwischen Screen-off-Event, Sprach-Erkennung, Touch-Eingabe und BLE-Queue gezielt verhindern.
- Re-Arm als expliziten Zustandsübergang implementieren; keine Freigabe nur aufgrund eines Screen-on-Events.
- Display-Wachhalten (Abschnitt 3.1) ist eine zusätzliche Präventionsmaßnahme. Es darf den Sicherheitsinterlock nicht ersetzen.

**Verhalten bei Verbindungsverlust:** Laut Nutzerangabe verfügt der SMOOV über einen automatischen Abschaltschutz. Wenn die App beendet wird oder Bluetooth ausfällt und dadurch die Verbindung bzw. das Pairing verloren geht, schaltet der SMOOV automatisch ab und hält an. Damit ist der Verbindungsverlust selbst durch eine geräteseitige Schutzreaktion abgedeckt. Der P0-Interlock verfolgt einen anderen Zweck: Solange die Verbindung noch besteht, muss die App beim Display-Aus oder bei Gerätesperre aktiv den Stopp anfordern und danach jeden weiteren Fahrbefehl sperren. Die Implementierung darf nicht versuchen, nach einem Disconnect über eine nicht mehr bestehende Session weiterzubefehlen oder die Steuerung automatisch wieder aufzunehmen. Die beschriebene SMOOV-Reaktion ist eine Nutzerangabe und muss im Rahmen der Geräte-/Sicherheitsprüfung praktisch bestätigt werden. Die App ist weiterhin kein zertifizierter Not-Aus.

### Akzeptanz- und Sicherheitskriterien

- Screen-off während aktiver Fahrt führt unmittelbar zum Eintritt in den Sperrzustand und zur Stopp-Anforderung.
- Gerätesperre/Keyguard während aktiver Fahrt löst dasselbe Verhalten aus, auch wenn das Display noch kurz sichtbar ist.
- Nach Auslösung werden keine weiteren Fahr-/Geschwindigkeitsbefehle gesendet – auch nicht durch Sprache, Tasten, UI oder Queue-Reste.
- Die Stopp-Anforderung wird im vorhandenen BLE-Pfad priorisiert; keine parallelen GATT-Schreibzugriffe.
- Screen-on allein hebt die Sperre nicht auf.
- Erst nach Entsperren, gültigem Verbindungs-/Controllerstatus und bewusster Nutzerfreigabe (Re-Arm) sind neue Fahrbefehle zulässig.
- Vorherige Geschwindigkeit wird niemals automatisch wiederhergestellt.
- Ein Verbindungsverlust (z. B. App beendet oder Bluetooth aus) führt gemäß dem vom Nutzer beschriebenen SMOOV-Abschaltschutz automatisch zum Halt; dieses Geräteverhalten separat am realen Gerät prüfen.
- Ein fehlgeschlagener Stopp bei weiterhin bestehender Verbindung bzw. eine fehlende Protokollbestätigung wird als nicht bestätigter Stopp behandelt.
- Automatisierte Tests decken Zustandsrennen und Queue-Invalidierung ab; Hardwaretests erfolgen zunächst ausschließlich am gesicherten Prüfaufbau.
- Ein Testprotokoll weist nach, dass keine Sprach- oder sonstigen Fahrbefehle den Sperrzustand umgehen können.

## 3.1 Display während aktiver Fahrt eingeschaltet halten (Prävention)

**Ziel:** Als zusätzliche Maßnahme soll das Display während einer aktiven Fahrt nicht automatisch ausgehen. Der Nutzer soll den manuellen Stopp jederzeit unmittelbar erreichen können. Diese Funktion ist ausdrücklich nur Prävention; der P0-Sicherheitsinterlock aus Abschnitt 3 bleibt zwingend erforderlich.

### Anforderungen

- Display-Wachhalten nur aktivieren, wenn die App im Cockpit sichtbar ist und eine aktive Fahrt zuverlässig erkannt wird.
- Eine aktive Fahrt darf nicht allein aus einer bestehenden Bluetooth-Verbindung abgeleitet werden.
- Als Bewegungsindikator zunächst die tatsächlich gelieferten SMOOV-Geschwindigkeits-/Statuswerte untersuchen.
- Bei Geschwindigkeit gleich null bzw. bestätigtem Stillstand das normale Android-Verhalten wiederherstellen, sofern keine andere aktive Bedienanforderung besteht.
- Bei Verbindungsverlust, Wechsel aus dem Cockpit oder Ende der Fahrt den Wachhalte-Zustand sauber zurücksetzen.
- Keine dauerhafte Display-Aktivierung nur aufgrund einer verbundenen, aber stillstehenden Antriebseinheit.
- Manueller Stopp bleibt auf der Steuerungsoberfläche sichtbar und erreichbar.

### Technischer Ansatz

- Android `WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON` bzw. eine gleichwertige Lifecycle-sichere Lösung prüfen.
- Aktivierung und Deaktivierung zentral über den tatsächlichen UI-/Fahrzustand steuern.
- Keine unkontrollierten Änderungen an systemweiten Display-Timeout-Einstellungen.
- Lifecycle-Fälle berücksichtigen: Activity-Neustart, App-Wechsel, Rotation falls unterstützt, Disconnect und Rückkehr ins Cockpit.

### Akzeptanzkriterien

- Bei erkannter Bewegung bleibt das Display im Cockpit eingeschaltet.
- Bei Stillstand und beendeter Fahrt wird die normale Display-Timeout-Regel wieder zugelassen.
- Bei Verbindungsabbruch bleibt kein verwaister Wachhalte-Zustand aktiv.
- Der Stopp-Button wird durch die Funktion nicht verdeckt oder deaktiviert.
- Verhalten auf realen Android-Geräten prüfen.

---

## 4. Android-Energieverwaltung und stabile BLE-Verbindung

**Ziel:** Android oder herstellerspezifische Energiesparfunktionen sollen die App nicht unbemerkt beenden oder ihre notwendige Hintergrundkommunikation unerwartet einschränken.

### Anforderungen

- Prüfen, ob die App von Akkuoptimierung betroffen ist.
- In der App verständlich erklären, weshalb uneingeschränkte Hintergrundausführung für den gewünschten Betrieb relevant sein kann.
- Nutzer über einen Button zu einer geeigneten Android-Systemeinstellung führen.
- Nach Rückkehr aus den Systemeinstellungen den Status erneut prüfen und verständlich anzeigen.
- Anleitung in den Einstellungen jederzeit erneut aufrufbar machen.
- Herstellerabhängige Sonderregeln (z. B. Autostart- oder Hintergrundlimits) berücksichtigen, soweit sie zuverlässig erkannt werden können.
- Keine Systemeinstellung ohne ausdrückliche Nutzeraktion ändern.
- Wenn die Einstellung nicht verfügbar oder nicht erteilt ist, den eingeschränkten Betriebszustand klar erklären.

### Technischer Ansatz / Prüfaufgaben

1. Bestehenden `SmoovSignalService` und seine Rolle als Foreground Service analysieren.
2. Prüfen, welche BLE-Arbeit aktuell an die Activity gebunden ist und was bei App-Wechsel, Display-Aus und Prozess-Neustart passiert.
3. Prüfen, ob der bestehende Service erweitert werden kann oder ein klar abgegrenzter Verbindungsdienst nötig ist.
4. Android Foreground-Service-Regeln für `connectedDevice`, aktuelle Ziel-SDK-Version und neuere Android-Versionen prüfen.
5. Androids Akkuoptimierungsstatus über die vorgesehenen APIs prüfen; ggf. Intent zu den Systemdialogen/-einstellungen verwenden.
6. Keine pauschale Behauptung, dass das Deaktivieren der Akkuoptimierung jede Verbindung stabil hält.
7. Reconnect- und Verbindungs-Watchdog-Verhalten mit der bestehenden BLE-Implementierung abstimmen.
8. Service-Neustart, Bluetooth-Aus/Ein, Berechtigungsentzug, Prozess-Kill und manuelles Trennen testen.

### Akzeptanzkriterien

- Die App erklärt verständlich, welche Einstellung geprüft werden soll und warum.
- Systemdialog/Systemeinstellung wird nur durch Nutzeraktion geöffnet.
- Der Status wird nach Rückkehr neu bewertet.
- Ein fehlender Sonderzugriff führt zu einer verständlichen Einschränkungsmeldung, nicht zu einem Absturz.
- BLE-Wiederverbindung und bestehende Signalüberwachung funktionieren weiterhin.
- Keine doppelte Controller-Instanz und keine konkurrierenden GATT-Verbindungen entstehen.

---

## 5. Steuerung über physische Smartphone-Tasten

**Ziel:** Optionale Bedienung über Lautstärketasten, damit grundlegende Aktionen auch ohne Touch-Eingabe erreichbar sind.

### Gewünschte Belegung (Vorschlag)

- Lauter: Geschwindigkeit erhöhen.
- Leiser: Geschwindigkeit reduzieren.
- Power-Taste: nur technische Machbarkeit und Android-Grenzen dokumentieren; keine feste Funktion voraussetzen.

### Android-Einschränkungen

- Lautstärketasten lassen sich in der Regel nur dann zuverlässig innerhalb der App behandeln, wenn die Activity im Vordergrund ist und die entsprechenden Key-Events erhält.
- Verhalten bei gesperrtem Display, im Hintergrund oder bei anderen aktiven Apps ist nicht garantiert.
- Die Power-Taste ist für normale Apps nicht frei belegbar. Android reserviert sie für Systemfunktionen; eine normale App kann sie nicht als eigenen Not-Stopp umdefinieren.
- Keine Accessibility-Service- oder Geräteadministrator-Tricks als vermeintliche Lösung verwenden, ohne einen legitimen, geprüften Anwendungsfall und klare Nutzerzustimmung.

### Umsetzungsvorgaben

- Funktion über Einstellungen aktivierbar/deaktivierbar.
- Tastenbelegung und Verhalten bei kurzem/langem Drücken eindeutig festlegen.
- Keine unbeabsichtigte Mehrfachauslösung durch Key-Repeat.
- Geschwindigkeitsschritte müssen dieselben validierten Controller-Befehle wie die vorhandenen UI-Tasten verwenden.
- Tastensteuerung darf niemals den manuellen Stopp-Button ersetzen.
- Prüfen, ob Lautstärketasten während aktiver Steuerung die Medien-/Klingellautstärke beeinflussen oder bewusst abgefangen werden sollen.

### Akzeptanzkriterien

- Im Vordergrund funktionieren die aktivierten Lautstärketasten wie dokumentiert.
- Bei deaktivierter Funktion bleibt das bisherige Android-Verhalten erhalten.
- Power-Taste wird nicht als verfügbarer Not-Aus beworben.
- Steuerbefehle werden nicht doppelt ausgelöst.

---

## 6. Optionale Sprachsteuerung

**Ziel:** Die App erhält eine zuschaltbare Sprachsteuerung mit zunächst genau drei Befehlen. Sie ist eine zusätzliche Eingabemöglichkeit und niemals die einzige Möglichkeit, den Antrieb anzuhalten.

### Befehle – Standardumfang

| Sprachbefehl | Gewünschte Aktion |
|---|---|
| „Schneller“ | Einen definierten Geschwindigkeitsschritt erhöhen |
| „Langsamer“ | Einen definierten Geschwindigkeitsschritt reduzieren |
| „Stopp“ | Vorhandene Stopp-Funktion auslösen |

Weitere Befehle sind zunächst nicht Teil des Umfangs.

### Bedienung und Aktivierung

- Eigener gut erreichbarer Aktivieren/Deaktivieren-Button direkt in der Steuerungsoberfläche.
- Sprachsteuerung ist standardmäßig deaktiviert.
- Zusätzlich eine ausdrücklich aktivierbare Einstellung für dauerhaft aktivierte Sprachsteuerung anbieten.
- Aktivierungszustand jederzeit eindeutig anzeigen (z. B. Mikrofon-Symbol plus Text/Status).
- Berechtigung und tatsächlichen Erkennungsstatus getrennt darstellen.
- Bei fehlender Berechtigung, nicht verfügbarer Spracherkennung oder Fehlern klar informieren.
- Aktivierung darf nicht unbemerkt verloren gehen.
- Beim ersten Aktivieren Sicherheitshinweis anzeigen; in den Einstellungen erneut aufrufbar machen.

### Sicherheitshinweis – verbindlicher Inhalt

Vor der ersten Nutzung deutlich darauf hinweisen:

- Das Smartphone muss eingeschaltet und das Display aktiv bleiben.
- Das Smartphone muss jederzeit direkt bedienbar sein.
- Der manuelle Stopp-Button muss jederzeit unmittelbar erreichbar bleiben.
- Sprachsteuerung ist nur eine zusätzliche Bedienhilfe.
- Der Nutzer darf sich niemals ausschließlich auf die Spracherkennung verlassen.
- Hintergrundgeräusche, falsche Erkennung, Mikrofonprobleme, Android-Einschränkungen oder Verbindungsprobleme können die Sprachsteuerung beeinträchtigen.

### Technische Prüfaufgaben

1. Geeignete Android-Spracherkennung prüfen (z. B. `SpeechRecognizer` oder eine andere passende API).
2. Offline-Fähigkeit, Netzwerkabhängigkeit, Latenz, Gerätekompatibilität und Datenschutz untersuchen.
3. Android-Hintergrund- und Mikrofonregeln für die Ziel-SDK-Version berücksichtigen.
4. Dauerhafte Erkennung nicht als garantiert verfügbar annehmen; ggf. nur solange die App sichtbar und das Display aktiv ist.
5. Erkennungsschwelle, erlaubte Befehle und Fehlertoleranz definieren.
6. Mehrdeutige oder unvollständige Erkennung darf keinen Fahrbefehl auslösen.
7. „Stopp“ muss bei gültiger Erkennung Vorrang vor allen anderen erkannten Befehlen erhalten.
8. Doppelte Erkennung desselben Sprachereignisses verhindern.
9. Keine Sprachaufzeichnung dauerhaft speichern. Verarbeitung und Datenübertragung transparent machen.
10. Sprachverarbeitung darf keine BLE-Steuerbefehle direkt parallel versenden, sondern muss über eine kontrollierte zentrale Befehlslogik laufen.

### Kritische Sicherheitsentscheidung

Die vorhandene Stopp-Funktion ist kein zertifizierter Not-Aus. Die Sprachfunktion darf sie nicht als solchen bezeichnen. Vor Implementierung muss geklärt werden, welche vorhandene Stopp-Aktion fachlich gemeint ist, wie ihre Ausführung bestätigt wird und wie bei fehlender Bestätigung reagiert wird.

### Akzeptanzkriterien

- Nur die drei freigegebenen Befehle werden verarbeitet.
- Sprachsteuerung ist standardmäßig aus.
- Aktivierung und Deaktivierung sind jederzeit sichtbar und kontrollierbar.
- Ungültige/unsichere Erkennung löst keine Aktion aus.
- Manuelle Bedienung bleibt jederzeit möglich.
- Bei Fehlern wird die Sprachsteuerung als nicht verfügbar angezeigt, ohne die manuelle Steuerung zu beeinträchtigen.

---

## 7. Fahrtenbuch – automatische Fahrtaufzeichnung

**Ziel:** Ein eigenes Modul zeichnet einzelne Nutzungsfahrten auf und erstellt nachvollziehbare Statistiken.

### Aktivierung und Navigation

- Eigener Menüpunkt „Fahrtenbuch“.
- Fahrtenbuch in den Einstellungen vollständig aktivierbar/deaktivierbar.
- Aufzeichnung standardmäßig nicht ohne bewusste Aktivierung beginnen.
- GPS-Aufzeichnung separat und optional aktivierbar.
- Fahrtenbuch ohne GPS nutzbar.
- Bei deaktiviertem Fahrtenbuch keine neuen Fahrtdaten sammeln.
- Datenübersicht mit Einzelfahrten und aggregierten Statistiken.

### Fahrtbeginn und Fahrtende

- Fahrtbeginn/-ende anhand geeigneter SMOOV-Bewegungs-/Statusdaten erkennen.
- Eine reine BLE-Verbindung darf nicht als Fahrt gelten.
- Schwellenwerte und Mindestdauer gegen Messrauschen und kurze Geschwindigkeitsspitzen definieren.
- Kurze Stopps innerhalb einer Fahrt von einem Fahrtende unterscheiden.
- Verhalten bei Bluetooth-Abbruch, App-Neustart, Prozess-Kill und Akkuverlust festlegen.
- Unvollständige Fahrten kennzeichnen, nicht stillschweigend als vollständig speichern.

### Daten pro Fahrt

| Feld | Beschreibung |
|---|---|
| Startzeit / Endzeit | Zeitstempel der Fahrt |
| Nutzungsdauer | Gesamtdauer der Fahrt |
| Bewegungsdauer | Zeit mit erkannter Bewegung |
| Strecke | Aus SMOOV-Daten abgeleitete Strecke, falls ausreichend genaue Geschwindigkeitsdaten vorliegen |
| Durchschnittsgeschwindigkeit | Auf definierter Basis berechnen |
| Höchstgeschwindigkeit | Höchster plausibler Messwert |
| Fahrmodus / Profil | Während der Fahrt verwendete Profile; Änderungen zeitlich berücksichtigen |
| Stopps | Anzahl erkannter Stopps innerhalb der Fahrt |
| Längster Fahrabschnitt | Längster Abschnitt ohne erkannten Stopp |
| Akku PU | Ladezustand zu Beginn und Ende |
| Akku CU | Ladezustand zu Beginn und Ende, sofern vorhanden |
| Akkuverbrauch | Differenz der plausiblen Ladezustände |
| GPS-Daten | Nur bei aktivierter GPS-Aufzeichnung |
| Datenqualität | Kennzeichnung fehlender, lückenhafter oder unzuverlässiger Messwerte |

### Statistische Übersichten

- Gesamte Fahrtenanzahl.
- Gesamte Nutzungsdauer und Bewegungsdauer.
- Gesamtkilometer.
- Durchschnittliche und maximale Geschwindigkeit.
- Durchschnittliche Streckenlänge.
- Längste Fahrt und längster zusammenhängender Fahrabschnitt.
- Durchschnittliche Anzahl der Stopps.
- Verteilung der verwendeten Fahrprofile.
- Akkuverbrauch pro Fahrt und pro Kilometer, sofern Daten belastbar sind.
- Zeiträume: Woche, Monat und Jahr.
- Vergleiche zwischen Fahrprofilen und Geschwindigkeitsbereichen, sofern genügend Daten vorliegen.

### Technische Anforderungen

- Eigenständiges Modul mit klarer Trennung von UI, Datenerfassung, Berechnung und Persistenz.
- Lokale Datenbank (Room/SQLite prüfen; vorhandene Persistenz-/Dependency-Struktur vorher analysieren).
- Datenmodell versionierbar und migrationsfähig aufbauen.
- Erfasste Rohmesswerte und daraus berechnete Kennzahlen logisch trennen.
- Zeitmessung möglichst monoton und gegen Systemzeitänderungen robust gestalten.
- Keine Messwerte erfinden oder Lücken stillschweigend interpolieren.
- Export (CSV/PDF) als spätere Erweiterung vormerken, nicht als Voraussetzung für Version 1.

### Akzeptanzkriterien

- Fahrten beginnen und enden nachvollziehbar.
- Eine Verbindung im Stillstand erzeugt keine Fahrt.
- Stopps innerhalb einer Fahrt werden konsistent behandelt.
- Unvollständige Datensätze sind erkennbar.
- Deaktivierung verhindert neue Aufzeichnungen.
- Bereits gespeicherte Fahrten werden durch Deaktivierung nicht ungewollt gelöscht.

---

## 8. Akku- und Verbrauchsanalyse

**Ziel:** Akkuverhalten und Reichweite auf Basis der vom SMOOV gelieferten Werte auswerten.

### Erfassung

- Ladezustand der Power Unit (PU) zu Fahrtbeginn und -ende.
- Ladezustand der Control Unit (CU), sofern verfügbar und für die Auswertung sinnvoll.
- Zwischenwerte während der Fahrt in angemessenen Intervallen erfassen.
- Datenqualität und Zeitstempel speichern.
- Bestehendes Akku-Polling prüfen und nicht unnötig zusätzliche BLE-Abfragen erzeugen.

### Kennzahlen

- Verbrauch in Prozentpunkten pro Fahrt.
- Verbrauch pro Kilometer, wenn Streckenwert belastbar ist.
- Verbrauch pro Stunde Bewegungszeit.
- Verbrauch in Relation zu Fahrprofil und Geschwindigkeit.
- Langfristige Entwicklung über mehrere Fahrten.
- Optionale Reichweitenschätzung aus historischen Fahrten.

### Regeln

- PU- und CU-Akku strikt getrennt behandeln.
- Prozentdifferenz nicht mit tatsächlich verbrauchten Wattstunden gleichsetzen.
- Akkuwerte können springen, verzögert aktualisiert werden oder fehlen. Plausibilitätsprüfung und Kennzeichnung vorsehen.
- Reichweitenschätzungen als Schätzung kennzeichnen und nur bei ausreichender Datenbasis anzeigen.
- Keine Reichweitenzusage oder sicherheitsrelevante Warnung allein aus historischen Durchschnittswerten ableiten.

---

## 9. Optionales GPS-Modul

**Ziel:** GPS ergänzt das Fahrtenbuch und kann unabhängig davon für den Geschwindigkeitsvergleich in der Steuerungsoberfläche verwendet werden.

### Aktivierung und Datenschutz

- GPS ist optional und standardmäßig nicht Voraussetzung für das Fahrtenbuch.
- GPS separat in den Einstellungen aktivierbar/deaktivierbar.
- Standortberechtigung erst dann anfragen, wenn der Nutzer die GPS-Funktion bewusst einschaltet.
- Zweck der Standortverarbeitung verständlich erklären.
- GPS-Strecken nur speichern, wenn der Nutzer die Streckenaufzeichnung aktiviert hat.
- Standortdaten lokal halten, solange kein ausdrücklich gewünschter Export oder eine spätere Synchronisierung existiert.
- Löschmöglichkeit für einzelne Fahrten und alle GPS-Strecken vorsehen.
- Hintergrund-Standortberechtigung nur beantragen, falls ein klar begründeter, tatsächlich notwendiger Anwendungsfall und die Android-Richtlinien dies erlauben.

### GPS-Geschwindigkeit im Cockpit

Die bestehende SMOOV-Geschwindigkeit bleibt die primäre Anzeige.

Unterhalb der bisherigen km/h-Anzeige soll bei aktiviertem und ausreichend zuverlässigem GPS eine kleinere zweite Anzeige erscheinen:

- „GPS: x,x km/h“
- Optional darunter oder in einer Detailansicht: Differenz zur SMOOV-Anzeige.
- Ohne GPS oder ohne zuverlässigen Fix keine GPS-Zahl anzeigen; stattdessen keinen irreführenden Wert darstellen.
- GPS darf die SMOOV-Anzeige weder ersetzen noch verzögern.

### Geschwindigkeitsvergleich

- SMOOV-Geschwindigkeit und GPS-Geschwindigkeit mit Zeitstempeln erfassen.
- Einheiten vereinheitlichen.
- Nur zeitlich ausreichend nahe Messwerte vergleichen.
- GPS-Genauigkeit, Geschwindigkeitsschwankungen und schlechte Empfangslage berücksichtigen.
- Bei Stillstand und niedrigen Geschwindigkeiten besondere Filterung vorsehen.
- Differenz sowohl absolut (km/h) als auch relativ (%) berechnen, sofern sinnvoll.
- Durchschnittliche Abweichung pro Fahrt und über mehrere Fahrten auswerten.
- Ungültige GPS-Messwerte aus der Statistik ausschließen und Datenlücken sichtbar halten.

### Technische Prüfaufgaben

- Android Location APIs und Berechtigungsmodell passend zur Ziel-SDK-Version prüfen.
- GPS-/GNSS-Updates nicht häufiger als nötig anfordern.
- Akkuverbrauch messen.
- Genauigkeit, Zeitstempel und Geschwindigkeit des Location-Fixes prüfen.
- Filterung gegen GPS-Ausreißer entwickeln und mit realen Messdaten validieren.
- Prüfen, ob ein Foreground Service vom Typ `location` tatsächlich erforderlich ist; Manifest, Laufzeitberechtigungen und Android-Versionen entsprechend berücksichtigen.

### Akzeptanzkriterien

- Ohne GPS-Berechtigung funktioniert die restliche App unverändert.
- GPS kann jederzeit deaktiviert werden.
- SMOOV-Geschwindigkeit bleibt unabhängig von GPS verfügbar.
- Ungültige oder veraltete GPS-Werte werden nicht als aktuelle Geschwindigkeit ausgegeben.
- Vergleichsstatistiken berücksichtigen nur valide Messpaare.

---

## 10. GPS-Strecken auf Karten darstellen

**Ziel:** Eine aufgezeichnete Fahrt soll nachträglich auf einer Karte als Route sichtbar sein.

### Funktionsumfang

- GPS-Punkte einer Fahrt in zeitlicher Reihenfolge speichern.
- Strecke in einer Kartenansicht darstellen.
- Einzelne Fahrt aus dem Fahrtenbuch öffnen.
- Start- und Endpunkt optional anzeigen.
- Bei GPS-Lücken keine künstlich gerade Verbindung als tatsächlich gefahrene Strecke ausgeben; Lücken kenntlich machen.
- Kartenansicht ohne GPS-Daten nicht anzeigen bzw. verständlich erklären, dass keine Route aufgezeichnet wurde.
- Kartenanbieter, Nutzungsbedingungen, Offline-Verfügbarkeit, Kosten und Datenschutz vor Auswahl prüfen.

### Daten- und Datenschutzregeln

- Standortverlauf ist besonders sensibel.
- Keine automatische Veröffentlichung oder Übertragung.
- Export und Teilen nur nach expliziter Nutzeraktion.
- Einzelne GPS-Punkte und komplette Routen müssen löschbar sein.
- Aufbewahrungsdauer und Datenbankgröße berücksichtigen.

---

## 11. Langfristige Vision: Barrierefreiheitsnavigation (Wheelmap / OpenStreetMap)

**Status:** Langfristige Rechercheidee, kein Bestandteil der ersten Implementierungsphase.

**Ziel:** Der Nutzer kann nach barrierefreien Orten suchen, beispielsweise nach der nächsten rollstuhlgerechten Toilette.

### Denkbarer Ablauf

1. Nutzer startet die Funktion bewusst.
2. App ermittelt – mit Standortfreigabe – die aktuelle Position.
3. App sucht barrierefreie Ziele in der Umgebung.
4. Datenqualität und Barrierefreiheitsmerkmale werden angezeigt.
5. Nutzer wählt ein Ziel.
6. Eine geeignete Fußgänger-/Rollstuhlroute wird berechnet und als Orientierung angezeigt bzw. angesagt.

### Datenquellen prüfen

- Wheelmap und die dahinterliegenden OpenStreetMap-Daten.
- Verfügbarkeit, Lizenz, API-Zugang, Rate Limits, Datenfelder und Nutzungsbedingungen.
- Alternative oder ergänzende OpenStreetMap-Abfragen.
- Routing-Anbieter mit expliziter Rollstuhl-/Barrierefreiheitsunterstützung.
- Datenqualität und Aktualität der Toiletten-/Zugangsinformationen.

Keine API-Verfügbarkeit oder kostenlose Nutzung voraussetzen. Vor Implementierung eine aktuelle Recherche und einen technischen Prototyp durchführen.

### Harte Sicherheitsgrenze

- Navigation zunächst ausschließlich informativ: Karte, Richtung, Entfernung und Sprachausgabe.
- **Keine automatische Motorsteuerung, kein selbstständiges Beschleunigen und keine autonome Fahrt zum Ziel.**
- Die App darf keine Fahrtrichtung direkt in SMOOV-Fahrbefehle umsetzen.
- Die Navigation ersetzt keine Prüfung der tatsächlichen Wegbeschaffenheit vor Ort.

---

## 12. Langfristige Vision: Hindernis- und Gefahrenstellenkarte

**Status:** Zukunftsidee, zunächst nur Datenmodell und UX-Konzept recherchieren.

### Denkbare Funktionen

- Hindernis an aktueller GPS-Position eintragen.
- Hindernis nachträglich entlang einer aufgezeichneten Route markieren.
- Kategorien:
  - Hoher Bordstein / fehlende Absenkung
  - Schlagloch / beschädigter Weg
  - Baustelle / Sperrung
  - Zu schmaler Weg
  - Steile Rampe
  - Sonstiges Hindernis
- Freitext, Foto und Zeitstempel optional ergänzen.
- Meldungen auf der Karte anzeigen.
- Meldungen als veraltet markieren oder nach einer Prüfung bestätigen.
- Später gemeinschaftliche Meldungen anderer Nutzer berücksichtigen.

### Qualitäts- und Datenschutzregeln

- Keine automatische Veröffentlichung.
- Standort und Foto nur mit ausdrücklicher Nutzeraktion speichern/teilen.
- Meldungen brauchen Zeitstempel und Status, da Hindernisse temporär sein können.
- Falsche, doppelte und veraltete Meldungen berücksichtigen.
- Keine gefährliche Umleitung automatisch empfehlen, wenn die Barrierefreiheit der Alternative nicht belastbar bekannt ist.
- Community-Funktion, Backend und Moderation sind separate spätere Entscheidungen.

---

## 13. Gemeinsame Architektur- und Implementierungsregeln

### 13.1 Steuerungslogik zentral halten

- Alle Eingabekanäle (Touch, Lautstärketasten, Sprache) müssen dieselbe zentrale Steuerungslogik verwenden.
- Keine parallelen direkten BLE-Schreibpfade aus UI-Callbacks, Sprachdiensten oder GPS-Modulen.
- Vorhandene Controller-Methoden und Schreibwarteschlange weiterverwenden.
- Stopp- und Geschwindigkeitsbefehle müssen hinsichtlich Zustand, Bereitschaft und Bestätigung geprüft werden.
- Mess-/Statistikfunktionen dürfen keine zeitkritischen Steuerbefehle blockieren.

### 13.2 Dienste und Lifecycle

- Bestehenden `SmoovSignalService` vor neuen Services vollständig analysieren.
- Keine zweite konkurrierende BLE-Verbindung erzeugen.
- Lang laufende Aufgaben nur über Android-konforme Mechanismen betreiben.
- Service-Typen und Berechtigungen passend zu tatsächlicher Funktion und Ziel-SDK deklarieren.
- Verhalten bei Activity-Neustart, Prozessbeendigung, Display-Aus, App-Wechsel, Bluetooth-Abbruch und Berechtigungsentzug testen.

### 13.3 Persistenz

- Fahrtenbuchdaten in einer dafür vorgesehenen Datenbank speichern.
- Datenbankversionen und Migrationen vorsehen.
- Rohmesswerte, berechnete Kennzahlen und GPS-Routen getrennt modellieren.
- Deaktivieren einer Funktion darf nicht unbeabsichtigt vorhandene Daten löschen.
- Lösch- und Exportfunktionen explizit und nachvollziehbar umsetzen.
- Keine sensiblen Fahrtdaten in Logcat oder Diagnose-Logs schreiben.

### 13.4 Einstellungen

Neue Einstellungen sollen verständlich gruppiert sein, beispielsweise:

- Display während der Fahrt wach halten
- Lautstärketasten-Steuerung
- Sprachsteuerung aktivieren
- Sprachsteuerung dauerhaft aktivieren (nur soweit Android dies zuverlässig erlaubt)
- Fahrtenbuch aktivieren
- GPS aktivieren
- GPS-Strecken speichern

Status, Berechtigungen und Einschränkungen müssen sichtbar sein. Nicht verfügbare Funktionen dürfen nicht als aktiv dargestellt werden.

---

## 14. Test- und Freigabeplan

Jede Funktion erhält eigene Tests und wird unabhängig von anderen Features freigegeben.

### Automatisierte Tests

- Unit-Tests für Fahrtenerkennung, Stopperkennung und Statistikberechnung.
- Tests für Akkuverbrauch und unplausible Ladezustandsänderungen.
- Tests für GPS-Filterung, veraltete Messwerte und Messwert-Paarung.
- Tests für Sprachbefehl-Mapping, ungültige Erkennung und doppelte Events.
- Tests für Tastenbelegung und Key-Repeat.
- Tests für Zustandswechsel und Lifecycle.
- Datenbanktests inklusive Migrationen.
- Regressionstests für bestehende BLE-Session, Schreibwarteschlange, Pairing, Reconnect, Profile und manuelle Steuerung.

### Manuelle Gerätetests

- Unterschiedliche Android-Versionen und Smartphone-Hersteller.
- Display-Aus und Display-Wachhalten.
- App im Hintergrund und Rückkehr ins Cockpit.
- Bluetooth-Aus/Ein und temporärer Verbindungsverlust.
- Akkuoptimierung aktiv/deaktiviert.
- Mikrofonberechtigung verweigert/erteilt.
- GPS ohne Fix, mit schlechtem Empfang und mit stabiler Position.
- Längere Aufzeichnung und unerwartetes Prozessende.
- Akkuverbrauch der neuen Funktionen.

### Freigabekriterien

- Bestehende manuelle Steuerung bleibt unverändert funktionsfähig.
- Keine Regression bei BLE-Verbindung oder Controller-Schreibwarteschlange.
- Keine neue Funktion verschleiert einen Fehler oder einen unbestätigten Befehl.
- Alle neuen Berechtigungen sind begründet und zur Laufzeit korrekt behandelt.
- Sicherheitsrelevante Tests sind dokumentiert.
- Nicht am realen Gerät verifizierte Funktionen bleiben ausdrücklich als experimentell gekennzeichnet.

---

## 15. Vorgeschlagene Umsetzungsreihenfolge

Die Reihenfolge ist ein Vorschlag. Vor Beginn jedes Arbeitspakets den aktuellen Code erneut prüfen und das konkrete Vorgehen separat festlegen.

### Phase A – P0-Sicherheitsinterlock, Stabilität und direkte Bedienbarkeit

- [ ] Dualen Betriebsmodus als Architekturgrundlage spezifizieren: Dashboard-only ohne CU-Fahrsteuerungsverbindung und Dashboard + App-Steuerung.
- [ ] Kommunikationsanalyse der originalen SMOOV-App auswerten: verfügbare Daten, Endpunkte/Services, Protokollabläufe und Abhängigkeiten vom CU-Pairing dokumentieren.
- [ ] Sicherstellen, dass Dashboard-only keinerlei Fahrbefehle senden oder die App-Steuerung versehentlich aktivieren kann.

- [ ] **P0 zuerst:** Display-off- und Gerätesperr-Erkennung technisch verifizieren und als zentralen Sicherheitszustand spezifizieren.
- [ ] **P0:** Zentralen Command-Gatekeeper implementieren: bei Screen-off/Lock Stopp anfordern und sämtliche weiteren Fahrbefehle inklusive Sprache/Tasten/Queue-Reste blockieren.
- [ ] **P0:** Re-Arm nur nach Entsperren, aktivem Display, gültigem Controller-/BLE-Zustand und bewusster Nutzerfreigabe zulassen.
- [ ] **P0:** Race-Condition-, Queue- und Fehlerfalltests sowie Prüfaufbau-Validierung durchführen.
- [ ] Bestehende Bewegungs-/Statuswerte und ihre Semantik im Controller verifizieren.
- [ ] Display-Wachhalten im Cockpit als zusätzliche Prävention implementieren.
- [ ] Android-Hintergrundverhalten und Akkuoptimierung analysieren.
- [ ] Bestehenden Foreground Service auf Erweiterbarkeit und Lifecycle prüfen.
- [ ] Verbindungs- und Reconnect-Verhalten bei Display-Aus und App-Wechsel testen.
- [ ] Lautstärketasten-Steuerung als optionale Vordergrundfunktion prüfen und ggf. implementieren.
- [ ] Power-Taste dokumentieren; keine nicht unterstützte Funktion versprechen.

### Phase B – Sprachsteuerung

- [ ] Spracherkennungs-API, Offline-Fähigkeit und Android-Beschränkungen untersuchen.
- [ ] Gemeinsame zentrale Befehlslogik für Touch, Tasten und Sprache festlegen.
- [ ] Sicherheitshinweis und Aktivierungs-UI entwerfen.
- [ ] Nur „Schneller“, „Langsamer“ und „Stopp“ implementieren.
- [ ] Fehlerfälle, Mehrfacherkennung und Befehlsbestätigung testen.
- [ ] Sprachsteuerung erst nach gesonderter Sicherheitsprüfung freigeben.

### Phase C – Fahrtenbuch ohne GPS

- [ ] Verfügbare SMOOV-Messwerte und Polling-Intervalle vollständig dokumentieren.
- [ ] Fahrtenerkennung und Stopperkennung definieren.
- [ ] Datenmodell und lokale Datenbank implementieren.
- [ ] Akku- und Profilwerte pro Fahrt erfassen.
- [ ] Einzelfahrt- und Gesamtstatistiken darstellen.
- [ ] Prozessabbrüche, Datenlücken und Migrationen testen.

### Phase D – GPS und Vergleich

- [ ] GPS-Berechtigungen und Datenschutzkonzept festlegen.
- [ ] Optionale GPS-Geschwindigkeit im Cockpit anzeigen.
- [ ] GPS-/SMOOV-Vergleich mit Filterung implementieren.
- [ ] GPS-Strecken aufzeichnen und auf Karte darstellen.
- [ ] Akkuverbrauch und Genauigkeit im längeren Betrieb messen.

### Phase E – Langfristige Kartenfunktionen

- [ ] Wheelmap-/OpenStreetMap-Datenzugriff und Lizenzen prüfen.
- [ ] Rollstuhlgeeignete Routing-Anbieter prüfen.
- [ ] Reine Informationsnavigation prototypisch umsetzen.
- [ ] Hindernis-Datenmodell und lokale Markierungen konzipieren.
- [ ] Community-Funktion erst nach separater Produkt-, Datenschutz- und Moderationsentscheidung angehen.

---

## 16. Offene technische Fragen vor der Implementierung

Diese Fragen müssen durch Quellcodeanalyse, API-Recherche oder Tests beantwortet werden:

1. Welche Android-Systemsignale und APIs erkennen Display-off und Gerätesperre auf allen unterstützten Android-Versionen zuverlässig und rechtzeitig?
2. Wie lässt sich der Sperrzustand so überwachen, dass er nicht ausschließlich von der Activity abhängt?
3. Wie kann die bestehende BLE-Schreibwarteschlange beim Eintritt in den Sperrzustand atomar gestoppt, bereinigt und die Stopp-Anforderung priorisiert werden?
4. Welche Controller-Callbacks und Protokollwerte repräsentieren tatsächlich Geschwindigkeit, Stillstand, Bewegungszustand und Fahrmodus?
5. Ist die SMOOV-Geschwindigkeit ausreichend häufig und präzise, um daraus eine Strecke zu integrieren?
6. Welche Stopp-Aktion ist für den Sprachbefehl „Stopp“ vorgesehen und wie wird ihre Ausführung bestätigt?
7. Wie verhält sich die BLE-Verbindung aktuell, wenn die Activity nicht sichtbar ist oder das Display ausgeschaltet wird?
8. Welche Aufgaben übernimmt der bestehende `SmoovSignalService` bereits und welche Erweiterung wäre ohne konkurrierende GATT-Verbindungen möglich?
9. Welche Akkuwerte (PU/CU) sind tatsächlich verfügbar, wie häufig aktualisieren sie sich und wie stabil sind sie?
10. Kann die Android-Spracherkennung auf den Zielgeräten offline und mit vertretbarer Latenz arbeiten?
11. Welche Android-Versionen und Herstellergeräte müssen unterstützt werden?
12. Welche GPS-Genauigkeit ist bei typischer Rollstuhlgeschwindigkeit erreichbar?
13. Welcher Kartenanbieter ist technisch, lizenzrechtlich und finanziell geeignet?
14. Welche Wheelmap-/OpenStreetMap-Daten und Routing-Dienste sind zum Implementierungszeitpunkt verfügbar?
15. Welche Standort- und Mikrofonberechtigungen sind nach der dann aktuellen Ziel-SDK-Version zulässig und notwendig?

---

## 17. Arbeitsregeln für zukünftige KI-Implementierungen

Bei der Bearbeitung dieser Roadmap gelten folgende Regeln:

1. Vor Änderungen zuerst die betroffenen Dateien und vorhandenen Implementierungen lesen.
2. Bestehende Architektur, Benennungen, UI-Stil und technische Entscheidungen respektieren.
3. Keine bestehenden Funktionen entfernen oder ihr Verhalten unbemerkt ändern.
4. Vor größeren Änderungen einen konkreten Umsetzungsplan mit betroffenen Dateien, Zuständen, Risiken und Tests erstellen.
5. Java- und Kotlin-Code passend zur bestehenden Projektstruktur schreiben; keine unnötige Sprachmigration durchführen.
6. Code dokumentieren, insbesondere Zustandsautomaten, Berechnungen, Berechtigungen und sicherheitsrelevante Entscheidungen.
7. Bestehende Tests ausführen und neue Tests ergänzen.
8. Änderungen am realen SMOOV nur dann als verifiziert bezeichnen, wenn sie tatsächlich am Gerät getestet wurden.
9. Bei fehlenden Protokollinformationen keine Werte oder Befehlssemantik erfinden.
10. Nach jeder Phase README und diese Planung hinsichtlich tatsächlichem Implementierungsstatus aktualisieren.
11. Abgeschlossene Punkte erst nach Implementierung und bestandenen Tests abhaken.
12. Diese Feature-Planung nicht mit einer separaten Design-/UI-Planungsdatei vermischen.

---

## 18. Statuspflege

| Bereich | Status |
|---|---|
| **P0 Display-Aus/Gerätesperre → Stopp + vollständige Fahrbefehlssperre** | **Offen – höchste Priorität, zwingend vor anderen Features** |
| Display während aktiver Fahrt wach halten | Offen – Präventionsmaßnahme; zusätzlich zum P0-Interlock |
| Android-Energieverwaltung / BLE-Hintergrundstabilität | Offen |
| Lautstärketasten | Offen |
| Power-Taste | Technische Grenze dokumentiert; keine Umsetzung eingeplant |
| Sprachsteuerung | Offen – sicherheitskritische Prüfung erforderlich |
| Fahrtenbuch ohne GPS | Offen |
| Akku- und Verbrauchsanalyse | Offen |
| GPS-Geschwindigkeitsvergleich | Offen |
| GPS-Streckenkarte | Offen |
| Wheelmap-/Barrierefreiheitsnavigation | Langfristige Recherche |
| Hindernis- und Gefahrenstellenkarte | Langfristige Vision |

**Letzte inhaltliche Aktualisierung:** 2026-12-10  
**Dokumenttyp:** Feature-Roadmap / technische Umsetzungsplanung  
**Nicht enthalten:** Konkrete Design-Spezifikation und bereits implementierte Änderungen.


---

## 19. Dualer Betriebsmodus: Dashboard-only oder Dashboard + App-Steuerung

**Priorität: P1 – grundlegende Architekturentscheidung vor der breiten Umsetzung von Fahrtenbuch, Monitoring und Komfortfunktionen.**

### Ziel

Die App soll in zwei klar getrennten Betriebsarten nutzbar sein. Nutzer sollen selbst entscheiden können, ob sie die originale externe SMOOV-Fernbedienung weiterverwenden und die App ausschließlich als Informations-/Aufzeichnungs-Dashboard einsetzen oder zusätzlich die Fahrsteuerung über das Smartphone aktivieren möchten.

Wichtig: Im Dashboard-only-Modus wird **keine Verbindung zur Control Unit (CU) für Fahrbefehle bzw. zur Übernahme der App-Fahrsteuerung aufgebaut**. Die originale externe Fernbedienung bleibt für die Bedienung des SMOOV zuständig. Die App soll in diesem Modus Informationen und Fahrdaten auswerten, ohne selbst Fahrbefehle zu senden.

### Betriebsmodus A – Dashboard-only (ohne App-Fahrsteuerung)

- Keine Aktivierung der App-Fahrsteuerung und keine Verbindung/Session zur CU mit dem Zweck, Fahrbefehle zu senden.
- Die originale externe Fernbedienung bleibt uneingeschränkt der Bedienweg für den Nutzer.
- Informationen über den SMOOV sollen – soweit sie über die reverse-engineerte Kommunikation der originalen SMOOV-Mobility-App bzw. über die vom Gerät bereitgestellten Schnittstellen verfügbar sind – weiterhin ermittelt und angezeigt werden.
- Mögliche Datenbereiche zur Prüfung:
  - Akkustand der Antriebseinheit (PU) und, sofern ohne CU-Verbindung verfügbar, der Bedieneinheit (CU).
  - Aktuelle Geschwindigkeit, Gesamtstrecke und geschätzte Restreichweite, sofern diese Werte ohne App-Fahrsteuerungsverbindung auslesbar sind.
  - Aktueller Fahrmodus bzw. verfügbare Profil-/Statusinformationen.
  - Warnungen, Fehlercodes und Diagnoseinformationen.
  - Geräteinformationen und Firmware-/Versionsinformationen, sofern zugänglich.
  - Weitere Datenfelder, die sich aus der bereits begonnenen Protokollanalyse ergeben.
- Fahrtenbuch, GPS-Aufzeichnung, Streckenstatistik, Akku-/Verbrauchsauswertung und spätere Kartenfunktionen sollen unabhängig von der App-Fahrsteuerung verwendbar sein.
- Das Display muss für reine Aufzeichnung und Hintergrund-Monitoring nicht dauerhaft eingeschaltet bleiben. Android-Hintergrund-, Berechtigungs- und Foreground-Service-Regeln sind trotzdem einzuhalten.
- Im Dashboard-only-Modus dürfen weder Touch, Lautstärketasten, Sprache noch andere Eingabekanäle Fahrbefehle auslösen. Steuerungs-UI und Re-Arm-Funktion sind in diesem Modus nicht verfügbar.

**Wichtige Abgrenzung:** „Ohne Verbindung zur CU für Fahrbefehle“ bedeutet nicht automatisch, dass sämtliche SMOOV-Informationen ohne irgendeine BLE-Verbindung oder ohne Kommunikation mit der Antriebseinheit auslesbar sind. Die tatsächliche Datenquelle und die benötigten BLE-Dienste/Charakteristiken müssen anhand der Reverse-Engineering-Ergebnisse und durch Tests am Gerät festgestellt werden. Die App soll keine Steuerungs-Session nur deshalb aufbauen, um Daten zu erhalten, wenn diese Daten über einen separaten, nicht steuernden Kommunikationsweg verfügbar sind.

### Betriebsmodus B – Dashboard + App-Steuerung

- Bestehende App-Steuerung und vorhandene BLE-/GATT-Architektur bleiben verfügbar.
- Die App darf die für die Fahrsteuerung notwendige Verbindung zur CU nur in diesem Modus aktivieren.
- Alle bisherigen Sicherheitsvorgaben gelten, insbesondere der P0-Interlock bei Display-Aus/Gerätesperre.
- Die originale Fernbedienung und deren Verhalten dürfen nicht ungeprüft verändert oder als parallel garantiert angenommen werden. Koexistenz und Umschaltverhalten müssen anhand des SMOOV-Systems geprüft werden.
- Wechsel in diesen Modus erfordert eine bewusste Nutzeraktion und eine kontrollierte Initialisierung der Steuerungsverbindung.
- Nach einem Wechsel aus dem Steuerungsmodus in Dashboard-only müssen Fahrbefehle sofort gesperrt und die Steuerungs-Session kontrolliert beendet werden. Keine automatische Wiederaufnahme einer vorherigen Geschwindigkeit.

### Ersteinrichtung und spätere Änderung

Beim ersten Start bzw. bei der Ersteinrichtung soll die App verständlich fragen, wie sie verwendet werden soll:

1. **Nur Dashboard:** originale SMOOV-Fernbedienung weiterverwenden; App zeigt Informationen an und zeichnet Fahrten auf.
2. **Dashboard + App-Steuerung:** Informationen und Fahrtenbuch nutzen und zusätzlich den SMOOV über das Smartphone steuern.

Die Auswahl muss später in den Einstellungen jederzeit änderbar sein. Ein Moduswechsel darf nicht unbemerkt während einer aktiven Fahrt erfolgen. Vor einem Wechsel aus dem Steuerungsmodus muss ein sicherer Stillstand bzw. ein kontrollierter Stopp hergestellt und bestätigt sein. Bei unklarem Zustand darf der Wechsel nicht als erfolgreich angezeigt werden.

### Reverse-Engineering- und Analyseaufgaben

Die vorhandene Analyse der originalen SMOOV-Mobility-App und der BLE-Kommunikation ist eine zentrale Grundlage. Vor Implementierung muss systematisch dokumentiert werden:

- Welche Daten die originale App ausliest und welche sie nur lokal berechnet oder aus GPS bezieht.
- Welche Daten direkt von der Antriebseinheit (PU) kommen und welche von der Control Unit (CU).
- Welche BLE-Verbindungen, Services, Characteristics, Nachrichten und Session-/Pairing-Schritte für reine Statusabfragen erforderlich sind.
- Ob Statusabfragen ohne CU-Pairing bzw. ohne eine steuerungsfähige CU-Session möglich sind.
- Ob die originale App eine getrennte Monitoring-Kommunikation nutzt oder ob bestimmte Informationen nur über eine gemeinsame Session verfügbar sind.
- Welche Nachrichten ausschließlich lesend sind und welche Seiteneffekte oder Steuerungsfunktionen auslösen können.
- Welche Werte periodisch aktualisiert werden und welche nur auf Anfrage verfügbar sind.
- Wie sich Monitoring verhält, wenn die originale Fernbedienung aktiv genutzt wird.
- Welche Daten bei ausgeschaltetem Display und im Android-Hintergrund zuverlässig verfügbar bleiben.

Die bereits reverse-engineerten Abläufe, PCAP-/Wireshark-Analysen, Pairing-Schritte und lokal vorhandenen Notizen sind auszuwerten. Keine Protokollsemantik, Datenquelle oder CU-Unabhängigkeit ohne Beleg annehmen.

### Architekturvorgaben

- Betriebsmodus als zentralen, persistent gespeicherten App-Modus modellieren, z. B. `DASHBOARD_ONLY` und `DASHBOARD_WITH_CONTROL`.
- Monitoring, Fahrtenbuch/GPS und Fahrsteuerung logisch voneinander trennen.
- Einen zentralen Capability-/Command-Gatekeeper vorsehen: Im Modus `DASHBOARD_ONLY` sind sämtliche Fahrbefehle technisch gesperrt – nicht nur die entsprechenden UI-Elemente ausgeblendet.
- Bestehenden `SmoovBleController`, `SmoovControlUnitSession` und `SmoovSignalService` zuerst analysieren und nach Möglichkeit erweitern. Keine parallelen Controller oder konkurrierenden GATT-Verbindungen einführen.
- Falls die Protokollanalyse eine getrennte reine Monitoring-Verbindung bestätigt, diese klar von der Steuerungs-Session abgrenzen und nur die nachgewiesenen lesenden Funktionen implementieren.
- Falls einzelne Informationen zwingend eine CU-Verbindung erfordern, diese Daten im Dashboard-only-Modus als nicht verfügbar kennzeichnen, statt heimlich den Steuerungsmodus zu aktivieren.
- Fahrtenbuch und GPS-Aufzeichnung dürfen keine aktive App-Fahrsteuerung voraussetzen. Datenquellen müssen mit Herkunft, Zeitstempel und Qualitätsstatus gespeichert werden.
- Im Dashboard-only-Modus ist kein Display-Wachhalten erforderlich. Eine Hintergrundaufzeichnung muss dennoch Android-konform und mit sichtbarem Status/Berechtigungen umgesetzt werden.
- Der P0-Sicherheitsinterlock für Display-Aus/Gerätesperre gilt für den Steuerungsmodus. Im Dashboard-only-Modus existieren keine App-Fahrbefehle, die ausgelöst werden könnten; die App darf durch Monitoring-Ereignisse keine Steuerung aktivieren.

### Akzeptanzkriterien

- Bei der Ersteinrichtung kann der Nutzer zwischen beiden Modi wählen.
- Der Modus wird gespeichert und in den Einstellungen angezeigt/änderbar gemacht.
- Dashboard-only baut keine steuerungsfähige CU-Session auf und sendet unter keinen Umständen Fahrbefehle.
- Die originale externe Fernbedienung kann im Dashboard-only-Modus weiterhin wie vorgesehen genutzt werden.
- Alle nachweislich ohne App-Fahrsteuerung verfügbaren Informationen werden angezeigt; nicht verfügbare Felder werden eindeutig gekennzeichnet.
- Fahrtenbuch und optionale GPS-Aufzeichnung funktionieren ohne App-Fahrsteuerung.
- Display-Wachhalten wird im Dashboard-only-Modus nicht aktiviert.
- Der Wechsel zwischen den Modi ist nur in einem sicheren, kontrollierten Zustand möglich.
- Der Wechsel zurück zur App-Steuerung stellt keine vorherige Geschwindigkeit automatisch wieder her.
- Regressionstests belegen, dass die bestehende Steuerung im Modus Dashboard + App-Steuerung erhalten bleibt.

### Offene Fragen

1. Welche der in der originalen SMOOV-App sichtbaren Werte lassen sich tatsächlich ohne CU-Verbindung auslesen?
2. Ist dafür eine reine BLE-Verbindung zur PU ausreichend oder existiert ein anderer Datenpfad?
3. Welche Teile der bisherigen verschlüsselten Session und des Pairings sind für lesende Statusabfragen zwingend?
4. Kann die originale Fernbedienung gleichzeitig aktiv bleiben, während die App reine Monitoring-Daten ausliest?
5. Welche Daten liefert das Gerät selbst und welche berechnet die originale App (z. B. GPS-basierte Tourwerte oder Reichweitenschätzungen)?
6. Welche Android-Service-/BLE-Laufzeit ist für Hintergrund-Monitoring bei ausgeschaltetem Display erforderlich?

**Einordnung:** Die vom Nutzer bereits durchgeführte Reverse-Engineering-Arbeit ist ausdrücklich als vorhandene Wissensbasis zu verwenden. Die Datenverfügbarkeit ohne CU-Fahrsteuerungsverbindung ist eine gezielte Analyseaufgabe – keine pauschale technische Einschränkung und auch keine bereits bewiesene Eigenschaft.

