# Rules on top of the ones the libraries bring with them. kotlinx.serialization, WorkManager,
# AppAuth, Ktor and SQLDelight need nothing more here.

# The source is open, so hiding names gains nothing. Readable names keep stack traces and the
# error names the app shows and logs useful without a mapping file.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
