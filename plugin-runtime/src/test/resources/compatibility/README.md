# Frozen Java migration fixture / Eingefrorene Java-Migrationsvorlage

These are deliberately minimal older public signatures, not an archived released
SDK implementation. Keep them independent of current main sources. The runtime
test compiles the baseline first, then `LegacyPlugin` with only the baseline on
its classpath. Neither stage uses the current SDK to compile the plugin. Only
`compatibility/LegacyPlugin.class` enters the signed archive; baseline classes
never ship in it. The plugin class is loaded only by the actual isolated runner.
`PluginCompatibilityTest` exercises old constructors, contributions, document
read/edit descriptors and the later default event callback. The complete public
SDK signature snapshot is separately retained in the SDK test resources.

Dies sind absichtlich minimale ältere öffentliche Signaturen, keine archivierte
Implementierung eines veröffentlichten SDKs. Sie bleiben unabhängig von aktuellen
Hauptquellen. Der Runtime-Test kompiliert zuerst den Basisstand, danach
`LegacyPlugin` mit ausschließlich diesem Stand im Klassenpfad. Keine Stufe nutzt
das aktuelle SDK zur Plugin-Kompilierung. Nur `compatibility/LegacyPlugin.class`
gelangt ins signierte Archiv; Basisklassen werden nie mitgeliefert. Ausschließlich
der tatsächliche isolierte Runner lädt die Plugin-Klasse. `PluginCompatibilityTest`
prüft alte Konstruktoren, Beiträge, Deskriptoren für Lesen/Ändern und den späteren
Default-Ereignisaufruf. Der vollständige öffentliche SDK-Signaturstand bleibt
gesondert in den SDK-Testressourcen erhalten.
