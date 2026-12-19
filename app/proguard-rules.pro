# R8 rules for InkNotes release builds.

# Shrink and optimise, but keep class and member names: crash reports stay readable without a
# mapping file, and nothing that is looked up by name can break.
-dontobfuscate

# Enum constants are saved by name in notes, settings and the focus timer (valueOf / name).
-keepclassmembers enum com.inknotes.app.** {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
