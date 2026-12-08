# Protokoll

Kostenlose, vollständig offline laufende Aufnahme-App für Interviews, Meetings
und Gespräche auf dem Pixel 8a (kein Abo, keine Cloud):

- **a) Transkription**: Vosk Spracherkennung, komplett auf dem Gerät
  (Deutsch `vosk-model-small-de-0.15`, Englisch `vosk-model-small-en-us-0.15`,
  wird beim ersten Start pro Sprache einmalig heruntergeladen).
- **b) Sprecher-Trennung (Diarisierung)**: Heuristik auf dem Gerät
  (Tonhöhe/Autokorrelation + Energie-Schwellwert), bis zu 3 Sprecher (SP1-SP3).
- **c) Schriftliches Protokoll**: Zeitstempel-Transkript, speicherbar als
  Markdown nach `Download/Protokoll/`.
- **d) Zusammenfassung & Aufgaben pro Sprecher**: On-device Gemma über
  LiteRT-LM (`litertlm-android`). Ohne LLM läuft ein einfacher
  Schlüsselwort-Modus als Fallback.
