# Rules on top of the ones the libraries bring with them. kotlinx.serialization, WorkManager,
# AppAuth, Ktor and SQLDelight need nothing more here.

# The source is open, so hiding names gains nothing. Readable names keep stack traces and the
# error names the app shows and logs useful without a mapping file.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# R8 can give the last parameter of these two methods one of two types, and picks between them at
# random. The release has to come out the same every time, so they keep the signatures they have.
-keepclassmembers,allowshrinking class kotlinx.coroutines.flow.FlowKt__LimitKt {
    *** *emitAbort$FlowKt__LimitKt(...);
}
