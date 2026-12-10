# Ktor and OkHttp are compileOnly: an app ships only the client it uses, and the adapter for the other one
# (io.github.phattran1201.ktorinspector.ktor / .okhttp) is never loaded, so its missing references are expected.
-dontwarn io.ktor.**
-dontwarn okhttp3.**
-dontwarn okio.**
