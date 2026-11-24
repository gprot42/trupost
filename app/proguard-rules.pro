# App-specific R8 rules. Libraries ship their own consumer rules.

# Jakarta Mail / Angus (core:mime) load providers and charsets reflectively.
-keep class jakarta.mail.** { *; }
-keep class jakarta.activation.** { *; }
-keep class org.eclipse.angus.** { *; }
-dontwarn java.awt.**
-dontwarn javax.naming.**
-dontwarn javax.security.sasl.**
-dontwarn javax.security.auth.callback.**
-dontwarn org.eclipse.angus.**
